package com.example.psbill.modules.stock

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

/** A meter photo from the scanner: the whole picture as taken, a close crop of the number window (when it was
 *  found) and the digits the phone read on it. `sure` = the same digits were seen frame after frame, close enough
 *  and fitting the meter: only then is the phone's read sent to the server (else the server / the AI reads it). */
/** `manual` = taken in Manual mode (the attendant zoomed and shot it themselves): the AI reads it. */
internal data class MeterShot(val photo: File, val crop: File?, val read: String?, val sure: Boolean = false, val manual: Boolean = false)

/** One frame's find: the number window as a fraction of the upright frame + its digits. */
internal data class MeterFind(val box: RectF, val digits: String)

/** What the scanner knows about the meter (server meter_designs.spec + the last reading): how many black (whole) and
 *  red (decimal) digits it shows, the last reading, and whether its numbers can be read from a photo at all
 *  (pointer dials cannot: those always go to the AI). whole = 0 = not known. */
internal data class MeterHint(val whole: Int = 0, val frac: Int = 0, val last: Double? = null, val autoRead: Boolean = true,
                              val factor: Double = 0.0) {
    val digits get() = whole + frac
    companion object {
        /** From a daily-check meter row {design {whole, frac, auto_read, factor}, last_reading}. */
        fun of(m: org.json.JSONObject?, last: Double? = null): MeterHint {
            val d = m?.optJSONObject("design") ?: return MeterHint(last = last)
            return MeterHint(d.optInt("whole"), d.optInt("frac"), last, d.optBoolean("auto_read", true), d.optDouble("factor", 0.0))
        }
    }
}

/** Pure: the digits as a reading of this meter (the point put back), null when the count does not fit. */
internal fun hintValue(d: String, h: MeterHint): Double? =
    if (h.whole > 0) meterValue(d, h.whole, h.frac)?.toDouble() else d.toBigDecimalOrNull()?.toDouble()

/** Pure: could these digits be this meter's reading? The right number of digits (when the design is known), not
 *  lower than the last reading and not more than ~2 days of pumping above it (150,000 L). A read that does not fit
 *  is never "sure": the photo then goes to the server and the AI. */
internal fun fitsMeter(d: String, h: MeterHint): Boolean {
    if (d.length < 4 || d.any { !it.isDigit() }) return false
    if (h.digits > 0 && d.length != h.digits) return false
    val v = hintValue(d, h) ?: return false
    val last = h.last ?: return true
    if (v < last - 1e-9) return false
    val litres = (v - last) * (if (h.factor > 0) h.factor else 1.0)
    return h.factor <= 0 || litres <= 150_000.0
}

/** Pure: the reads of the last frames -> the digits most frames agree on (per position, among reads of the most
 *  common length) and the share of frames that read exactly that. A ROLLING drum (caught between two numbers, half
 *  of one at the top and half of the next below) flips between two neighbouring digits from frame to frame: the
 *  LOWER one counts (9 rolling into 0 = 9), and frames with either of the two agree. null when nothing to vote on. */
internal fun voteReads(reads: List<String>): Pair<String, Float>? {
    if (reads.isEmpty()) return null
    val len = reads.groupingBy { it.length }.eachCount().maxByOrNull { it.value }!!.key
    val same = reads.filter { it.length == len }
    val ok = Array(len) { mutableSetOf<Char>() }
    val win = (0 until len).map { i ->
        val counts = same.groupingBy { it[i] }.eachCount().entries.sortedByDescending { it.value }
        val a = counts[0]
        val b = counts.getOrNull(1)
        val rolling = b != null && b.value * 4 >= same.size && (a.value + b.value) * 10 >= same.size * 7 &&
            ((a.key - '0' + 1) % 10 == b.key - '0' || (b.key - '0' + 1) % 10 == a.key - '0')
        if (rolling) {
            ok[i] += a.key; ok[i] += b.key
            val lower = if ((a.key - '0' + 1) % 10 == b.key - '0') a.key else b.key
            lower
        } else { ok[i] += a.key; a.key }
    }.joinToString("")
    return win to reads.count { r -> r.length == len && r.indices.all { r[it] in ok[it] } }.toFloat() / reads.size
}

/** Frames looked at, and how many must agree, before a read counts as sure. */
internal const val VOTE_FRAMES = 10
internal const val SURE_FRAMES = 6

/** Pure: the read that counts as sure, or null: enough frames, most of them the same digits, close enough
 *  (zoomed in), and digits that fit the meter. */
internal fun sureRead(reads: List<String>, h: MeterHint, closeEnough: Boolean): String? {
    if (!h.autoRead || !closeEnough || reads.size < SURE_FRAMES) return null
    val (win, share) = voteReads(reads) ?: return null
    return win.takeIf { share >= 0.6f && fitsMeter(it, h) }
}

/** Pure: "in" when the number window is too small to read every digit, "out" when it is cut at the frame's edge,
 *  else "ok". Box = fractions of the upright frame. */
internal fun zoomAdvice(box: RectF?): String = when {
    box == null -> "in"
    box.width() < 0.42f -> "in"
    // at the frame's edge: a number may be cut off (and only what is inside the frame is read)
    box.left < GUIDE.left + 0.01f || box.right > GUIDE.right - 0.01f -> "out"
    else -> "ok"
}

/** Pure: digits shown with the point where the meter has it ("002832941" -> "00283.2941"). */
internal fun showRead(d: String, h: MeterHint): String =
    if (h.whole > 0 && h.frac > 0 && d.length == h.digits) d.take(h.whole) + "." + d.drop(h.whole) else d

/** Pure: a reading as the meter shows it - the black (whole) digits padded to the meter's drums, then the red
 *  (decimal) digits: 174.4392 on 5 + 4 -> ("00174", "4392"). Null when the layout is not known. owner 2026-12-13:
 *  "0.0174" next to a meter showing 00174 now looks plainly wrong ("00000" / "0174"). */
internal fun meterLayout(value: Double?, whole: Int, frac: Int): Pair<String, String>? {
    if (value == null || value.isNaN() || value < 0 || whole <= 0) return null
    val v = java.math.BigDecimal(value.toString()).setScale(frac.coerceAtLeast(0), java.math.RoundingMode.DOWN)
    val w = v.toBigInteger().toString().padStart(whole, '0')
    val f = if (frac > 0) v.remainder(java.math.BigDecimal.ONE).movePointRight(frac).toBigInteger().toString().padStart(frac, '0') else ""
    return w to f
}

/** The reading drawn like the meter: black boxes for the whole numbers, red for the decimals. */
@Composable
internal fun MeterLayoutRead(value: Double?, hint: MeterHint, label: String = "As on the meter:") {
    val (w, f) = meterLayout(value, hint.whole, hint.frac) ?: return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontSize = 12.sp, color = Color(0xFF6B7280), modifier = Modifier.padding(end = 6.dp))
        w.forEach { c -> Text(c.toString(), color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
            fontSize = 17.sp, modifier = Modifier.clip(RoundedCornerShape(3.dp)).background(Color(0xFF111827)).padding(horizontal = 5.dp, vertical = 1.dp)) }
        if (f.isNotEmpty()) Spacer(Modifier.width(6.dp))
        f.forEach { c -> Text(c.toString(), color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
            fontSize = 17.sp, modifier = Modifier.clip(RoundedCornerShape(3.dp)).background(Color(0xFFDC2626)).padding(horizontal = 5.dp, vertical = 1.dp)) }
    }
}

/** Pure: letters OCR confuses with digits on meter drums -> digits; null when it is not mostly digits. */
internal fun meterDigits(text: String): String? {
    val mapped = text.map {
        when (it) { 'O', 'o', 'D', 'Q' -> '0'; 'I', 'l', 'i', '|', '!' -> '1'; 'Z', 'z' -> '2'; 'S', 's' -> '5'
            'B' -> '8'; 'G', 'b' -> '6'; 'g', 'q' -> '9'; else -> it }
    }.joinToString("").filter { !it.isWhitespace() }
    val digits = mapped.filter { it.isDigit() }
    return digits.takeIf { it.length >= 3 && digits.length * 10 >= mapped.length * 7 }
}

/** Pure: "002832941" with 5 whole + 4 fraction digits -> 283.2941 (null when the count does not fit the design). */
internal fun meterValue(read: String?, whole: Int, frac: Int): java.math.BigDecimal? {
    val d = read?.filter { it.isDigit() } ?: return null
    if (whole <= 0 || d.length != whole + frac) return null
    return runCatching { java.math.BigDecimal(if (frac > 0) d.take(whole) + "." + d.drop(whole) else d) }.getOrNull()
}

/** Pure: the upright-frame rect (fractions) -> the stored JPEG's own pixel orientation (EXIF rotation `deg`). */
internal fun uprightToRaw(r: RectF, deg: Int): RectF = when ((deg % 360 + 360) % 360) {
    90 -> RectF(r.top, 1f - r.right, r.bottom, 1f - r.left)
    180 -> RectF(1f - r.right, 1f - r.bottom, 1f - r.left, 1f - r.top)
    270 -> RectF(1f - r.bottom, r.left, 1f - r.top, r.right)
    else -> RectF(r)
}

/** The frame drawn on the screen, as fractions of the upright camera frame (owner 2026-12-13: only the numbers inside
 *  it are read - never the numbers on the cover, the body or a label around the meter). Wide and low, like a
 *  meter's number window. */
internal val GUIDE = RectF(0.06f, 0.30f, 0.94f, 0.50f)

/** Pure: is this word inside the frame (at least 70% of it)? */
internal fun inGuide(box: RectF, guide: RectF = GUIDE): Boolean {
    val ix = minOf(box.right, guide.right) - maxOf(box.left, guide.left)
    val iy = minOf(box.bottom, guide.bottom) - maxOf(box.top, guide.top)
    if (ix <= 0f || iy <= 0f) return false
    val area = box.width() * box.height()
    return area > 0f && ix * iy >= area * 0.7f
}

/** Pure: the crop sent with the photo for meters with a row of numbers: the number window and a little around it,
 *  kept inside the frame, so no other number on the meter is in it. */
internal fun cropTight(box: RectF, guide: RectF = GUIDE): RectF {
    val w = box.width(); val h = box.height()
    return RectF(maxOf(box.left - w * 0.06f, guide.left - 0.02f, 0f), maxOf(box.top - h * 0.35f, guide.top - 0.02f, 0f),
        minOf(box.right + w * 0.06f, guide.right + 0.02f, 1f), minOf(box.bottom + h * 0.35f, guide.bottom + 0.02f, 1f))
}

/** Pure: grow the number window to take the whole face around it (dial meters keep the red dials below it). */
internal fun cropAround(box: RectF): RectF {
    val w = box.width()
    val h = box.height()
    return RectF((box.left - w * 0.18f).coerceAtLeast(0f), (box.top - h * 0.8f).coerceAtLeast(0f),
        (box.right + w * 0.18f).coerceAtMost(1f), (box.bottom + h * 2.2f).coerceAtMost(1f))
}

private const val TAG = "MeterScanner"
private const val STEADY_FRAMES = 3

/**
 * Full-screen meter camera (owner 2026-12-13: the camera read the wrong value). The phone looks for the meter's
 * number window (ML Kit text recognition, on the phone), draws a box round it, focuses there and tells the attendant
 * to ZOOM IN until the digits fill the frame (it zooms in by itself too; pinch, + / - and the slider work). A read
 * only counts as SURE when most of the last frames saw the same digits, the window is big enough and the digits fit
 * the meter (right number of digits, not below the last reading). The ATTENDANT presses Take: a sure read goes with
 * the photo; otherwise the photo goes without it and the server / the AI reads it. The reading can always be typed.
 * hint = null: a plain photo (filters), no reading.
 */
@Composable
internal fun MeterScanner(name: String, hint: MeterHint? = MeterHint(), onShot: (MeterShot) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    BackHandler(enabled = true) { onClose() }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }

    val reading = hint != null
    // owner 2026-12-13: the attendant picks AUTO (the phone reads the numbers when it is sure, nothing zooms by itself)
    // or MANUAL (zoom yourself until the photo is clear, take it, the AI reads it). Remembered on the phone.
    val prefs = remember { context.getSharedPreferences("meter_scanner", android.content.Context.MODE_PRIVATE) }
    val canAuto = reading && (hint?.autoRead ?: false)
    var manual by remember { mutableStateOf(!canAuto || prefs.getString("mode", "auto") == "manual") }
    val manualNow = remember { AtomicBoolean(manual) }
    fun pickMode(m: Boolean) { manual = m; manualNow.set(m); prefs.edit().putString("mode", if (m) "manual" else "auto").apply() }
    var find by remember { mutableStateOf<MeterFind?>(null) }
    var steady by remember { mutableIntStateOf(0) }
    val reads = remember { ArrayDeque<String>() }          // the last VOTE_FRAMES frames' digits
    var sure by remember { mutableStateOf<String?>(null) }
    var seen by remember { mutableIntStateOf(0) }           // frames read so far (for "reading 3/6")
    var zoom by remember { mutableFloatStateOf(0f) }        // linear zoom 0..1
    var touchedZoomAt by remember { mutableLongStateOf(0L) }
    var frameAspect by remember { mutableFloatStateOf(3f / 4f) }   // upright analysis frame width / height
    var torch by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val camera = remember { mutableStateOf<Camera?>(null) }
    val capture = remember { mutableStateOf<ImageCapture?>(null) }
    val analysisPool = remember { Executors.newSingleThreadExecutor() }
    // ML Kit may hand back a result after the camera screen closed: run it only while the pool is open (2026-12-12
    // crash: RejectedExecutionException from a terminated pool)
    val analysisExec = remember { java.util.concurrent.Executor { r -> if (!analysisPool.isShutdown) runCatching { analysisPool.execute(r) } } }
    val recognizer = remember { if (!reading) null else runCatching { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }.getOrNull() }
    val taken = remember { AtomicBoolean(false) }
    DisposableEffect(Unit) {
        onDispose {
            analysisPool.shutdown()
            runCatching { recognizer?.close() }
        }
    }
    fun setZoom(z: Float, byHand: Boolean) {
        zoom = z.coerceIn(0f, 1f)
        if (byHand) touchedZoomAt = System.currentTimeMillis()
        camera.value?.cameraControl?.setLinearZoom(zoom)
    }

    fun shoot(box: RectF?, read: String?, isSure: Boolean) {
        val ic = capture.value ?: return
        if (!taken.compareAndSet(false, true)) return
        busy = true
        val dir = File(context.cacheDir, "meter_photos").apply { mkdirs() }
        val stamp = System.currentTimeMillis()
        val photo = File(dir, "meter_$stamp.jpg")
        ic.takePicture(ImageCapture.OutputFileOptions.Builder(photo).build(), analysisExec,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(out: ImageCapture.OutputFileResults) {
                    // Manual: the photo as it is (no crop); Auto: the number window it read, for the server's check
                    val area = if (manualNow.get()) null else box?.let { if (hint != null && hint.autoRead) cropTight(it) else cropAround(it) }
                        ?: if (hint != null && hint.autoRead) GUIDE else null
                    val crop = area?.let { runCatching { cutCrop(photo, it, File(dir, "meter_${stamp}_crop.jpg")) }
                        .onFailure { e -> Log.w(TAG, "crop: ${e.message}") }.getOrNull() }
                    ContextCompat.getMainExecutor(context).execute { busy = false; onShot(MeterShot(photo, crop, read, isSure, manual = manualNow.get())) }
                }

                override fun onError(e: ImageCaptureException) {
                    taken.set(false)
                    ContextCompat.getMainExecutor(context).execute { busy = false; error = "Could not take the photo - try again" }
                }
            })
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
                val view = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
                // pinch to zoom
                val pinch = android.view.ScaleGestureDetector(ctx, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                        setZoom(zoom + (d.scaleFactor - 1f) * 0.6f, byHand = true); return true
                    }
                })
                view.setOnTouchListener { v, e -> pinch.onTouchEvent(e); if (e.action == android.view.MotionEvent.ACTION_UP) v.performClick(); true }
                val future = ProcessCameraProvider.getInstance(ctx)
                future.addListener({
                    val provider = future.get()
                    // one 4:3 shape for preview, analysis and photo, so a box found in analysis is the same place
                    // on the photo (zoom crops all three alike)
                    val shape = ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
                    val preview = Preview.Builder().setResolutionSelector(shape).build()
                        .also { it.setSurfaceProvider(view.surfaceProvider) }
                    val ic = ImageCapture.Builder().setResolutionSelector(shape)
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
                    capture.value = ic
                    val analysis = ImageAnalysis.Builder().setResolutionSelector(shape)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    if (recognizer != null) analysis.setAnalyzer(analysisExec) { proxy ->
                        val media = mediaOf(proxy)
                        if (media == null || taken.get() || manualNow.get()) { proxy.close(); return@setAnalyzer }
                        val rot = proxy.imageInfo.rotationDegrees
                        val uw = (if (rot % 180 == 0) proxy.width else proxy.height).toFloat()
                        val uh = (if (rot % 180 == 0) proxy.height else proxy.width).toFloat()
                        recognizer.process(InputImage.fromMediaImage(media, rot))
                            .addOnSuccessListener(analysisExec) { text ->
                                val f = bestFind(text, uw, uh, hint ?: MeterHint())
                                ContextCompat.getMainExecutor(ctx).execute {
                                    frameAspect = uw / uh
                                    val prev = find
                                    steady = if (f != null && prev != null && f.digits == prev.digits &&
                                        abs(f.box.centerX() - prev.box.centerX()) < 0.03f &&
                                        abs(f.box.centerY() - prev.box.centerY()) < 0.03f) steady + 1 else 0
                                    if (f != null && (prev == null || steady == 1)) camera.value?.let { cam -> focusOn(cam, view, f.box, uw / uh) }
                                    find = f
                                    if (f != null) {
                                        reads.addLast(f.digits); seen++
                                        while (reads.size > VOTE_FRAMES) reads.removeFirst()
                                    } else if (reads.isNotEmpty()) reads.removeFirst()   // lost it: old reads fade out
                                    val h = hint ?: MeterHint()
                                    sure = sureRead(reads.toList(), h, zoomAdvice(f?.box) == "ok")
                                    // nothing zooms by itself (owner 2026-12-13: the photo stays as the attendant
                                    // frames it); the text above says when to zoom in or out
                                }
                            }
                            .addOnCompleteListener(analysisExec) { proxy.close() }
                    }
                    try {
                        provider.unbindAll()
                        camera.value = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, ic, analysis)
                        camera.value?.cameraControl?.setLinearZoom(zoom)
                    } catch (e: Exception) {
                        Log.e(TAG, "camera", e)
                        error = "The camera could not start"
                    }
                }, ContextCompat.getMainExecutor(ctx))
                view
            })
            // the guide frame + the number window the phone found (green = sure)
            Canvas(Modifier.fillMaxSize()) {
                // FILL_CENTER: the frame is scaled to cover the view and centred
                val scale = max(size.width / frameAspect, size.height)
                val fw = frameAspect * scale
                val ox = (size.width - fw) / 2
                val oy = (size.height - scale) / 2
                if (reading && !manual) {
                    // everything outside the frame is dimmed: only the numbers inside it are read
                    val gx = ox + GUIDE.left * fw; val gy = oy + GUIDE.top * scale
                    val gw = GUIDE.width() * fw; val gh = GUIDE.height() * scale
                    val dim = Color.Black.copy(alpha = 0.45f)
                    drawRect(dim, Offset(0f, 0f), Size(size.width, gy))
                    drawRect(dim, Offset(0f, gy + gh), Size(size.width, size.height - gy - gh))
                    drawRect(dim, Offset(0f, gy), Size(gx, gh))
                    drawRect(dim, Offset(gx + gw, gy), Size(size.width - gx - gw, gh))
                    drawRoundRect(Color.White.copy(alpha = 0.9f), Offset(gx, gy), Size(gw, gh), CornerRadius(18f),
                        style = Stroke(4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(24f, 16f))))
                }
                if (!manual) find?.let { f ->
                    drawRoundRect(if (sure != null) Color(0xFF22C55E) else Color(0xFFFACC15),
                        Offset(ox + f.box.left * fw, oy + f.box.top * scale),
                        Size(f.box.width() * fw, f.box.height() * scale), CornerRadius(12f), style = Stroke(7f))
                }
            }
        } else {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Allow the camera to photograph the meter", color = Color.White, fontSize = 16.sp)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { ask.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
            }
        }

        val h = hint ?: MeterHint()
        val advice = zoomAdvice(find?.box)
        Column(Modifier.fillMaxWidth().align(Alignment.TopCenter).systemBarsPadding().padding(16.dp)
            .clip(RoundedCornerShape(12.dp)).background(Color(0x88000000)).padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Photo: $name", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = onClose) { Text("Close", color = Color.White) }
            }
            if (canAuto) Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(false to "Auto read", true to "Manual photo").forEach { (m, label) ->
                    val on = manual == m
                    OutlinedButton(onClick = { pickMode(m); reads.clear(); sure = null; find = null },
                        colors = ButtonDefaults.outlinedButtonColors(containerColor = if (on) Color.White else Color.Transparent),
                        modifier = Modifier.weight(1f)) {
                        Text(label, color = if (on) Color.Black else Color.White, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
            Text(
                when {
                    busy -> "Saving the photo..."
                    !reading -> "Fit it in the frame and press Take."
                    manual -> "Zoom in yourself (pinch or the slider) until YOU can clearly see every number" +
                        (if (h.autoRead) "" else " and the red dials") + ", hold still and take the photo. The AI reads it; you can correct it."
                    !h.autoRead -> "Zoom in until the meter face (numbers and red dials) fills the screen, then press Take. The AI reads this meter."
                    sure != null -> "Check these numbers against the meter. If they match, take the photo."
                    find == null -> "Put ONLY the meter's number window in the frame (not the cover or labels) and zoom in until it fills it."
                    advice == "in" -> "Zoom in closer - the numbers are too small to be sure."
                    advice == "out" -> "Zoom out a little - every number must be inside the frame."
                    else -> "Hold still... reading (${minOf(reads.size, SURE_FRAMES)}/$SURE_FRAMES)"
                }, color = if (sure != null) Color(0xFF86EFAC) else Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            )
            if (reading && h.autoRead && !manual) (sure ?: find?.digits)?.let { d ->
                Text((if (sure != null) "Reads: " else "Seeing: ") + showRead(d, h), color = if (sure != null) Color(0xFFBBF7D0) else Color(0xFFFDE68A),
                    fontFamily = FontFamily.Monospace, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x99000000)).padding(8.dp, 4.dp))
            }
            if (reading && h.autoRead && !manual && sure == null && seen > 0)
                Text("Not sure yet? You can still press Take: the photo is then read on the server (AI if needed), and you can type the reading.",
                    color = Color(0xFFE5E7EB), fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            error?.let { Text(it, color = Color(0xFFFCA5A5), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
        }

        Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 16.dp)) {
            // zoom: - [slider] +
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(24.dp)).background(Color(0x88000000)).padding(horizontal = 6.dp)) {
                TextButton(onClick = { setZoom(zoom - 0.1f, byHand = true) }) { Text("-", color = Color.White, fontSize = 22.sp) }
                Slider(value = zoom, onValueChange = { setZoom(it, byHand = true) }, modifier = Modifier.weight(1f))
                TextButton(onClick = { setZoom(zoom + 0.1f, byHand = true) }) { Text("+", color = Color.White, fontSize = 22.sp) }
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = {
                    torch = !torch
                    camera.value?.cameraControl?.enableTorch(torch)
                }) { Text(if (torch) "Light off" else "Light", color = Color.White) }
                // the attendant looks at the numbers shown above and the meter, and takes the photo when they agree
                val shown = sure ?: find?.digits
                Button(
                    onClick = { if (manual) shoot(null, null, false) else { val s = sure; shoot(find?.box, s, s != null) } },
                    enabled = granted && !busy,
                    shape = RoundedCornerShape(28.dp), modifier = Modifier.weight(1f).height(60.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = if (sure != null && !manual) Color(0xFF22C55E) else Color.White),
                ) {
                    Text(when {
                        !reading || !h.autoRead || manual -> "Take photo"
                        shown != null -> "Numbers match the meter - take photo"
                        else -> "Take photo anyway"
                    }, color = if (sure != null && !manual) Color.White else Color.Black, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        }
    }
}

@androidx.annotation.OptIn(ExperimentalGetImage::class)
private fun mediaOf(proxy: androidx.camera.core.ImageProxy) = proxy.image

/** One run of digit words on a row: what it reads and where. */
internal data class DigitPart(val digits: String, val box: RectF)

/**
 * Pure: the digit words of a frame -> rows of words side by side (black drums and red drums are often separate
 * words, even separate lines) -> the row that is most likely the meter's number window: the right number of digits
 * and a reading that follows the last one first, then the most digits nearest the guide frame.
 */
internal fun pickWindow(all: List<DigitPart>, h: MeterHint, guide: RectF = GUIDE): MeterFind? {
    val parts = all.filter { inGuide(it.box, guide) }      // only what is inside the frame on the screen
    if (parts.isEmpty()) return null
    val rows = mutableListOf<MutableList<DigitPart>>()
    for (p in parts.sortedBy { it.box.left }) {
        val row = rows.firstOrNull { r ->
            val last = r.last().box
            val hgt = maxOf(last.height(), p.box.height())
            abs(last.centerY() - p.box.centerY()) < hgt * 0.5f && p.box.left - last.right < hgt * 1.6f
        }
        if (row != null) row.add(p) else rows.add(mutableListOf(p))
    }
    var best: MeterFind? = null
    var bestScore = Float.NEGATIVE_INFINITY
    for (r in rows) {
        val digits = r.joinToString("") { it.digits }
        if (digits.length < 3) continue
        val box = RectF(r.first().box).apply { r.forEach { union(it.box) } }
        val nearGuide = 1f - minOf(1f, abs(box.centerY() - guide.centerY()) * 2f)
        var score = digits.length + nearGuide * 3f
        if (h.digits > 0) score += if (digits.length == h.digits) 12f else -abs(digits.length - h.digits) * 2f
        if (fitsMeter(digits, h)) score += 10f
        if (score > bestScore) { bestScore = score; best = MeterFind(box, digits) }
    }
    return best
}

private fun bestFind(text: com.google.mlkit.vision.text.Text, uw: Float, uh: Float, h: MeterHint): MeterFind? {
    val parts = mutableListOf<DigitPart>()
    for (block in text.textBlocks) for (line in block.lines) for (e in line.elements) {
        val d = meterDigits(e.text) ?: e.text.filter { it.isDigit() }.takeIf { it.isNotEmpty() && it.length == e.text.trim().length }
        val b = e.boundingBox ?: continue
        if (d != null) parts += DigitPart(d, RectF(b.left / uw, b.top / uh, b.right / uw, b.bottom / uh))
    }
    return pickWindow(parts, h)
}

private fun focusOn(cam: Camera, view: PreviewView, box: RectF, frameAspect: Float) {
    runCatching {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (w <= 0 || h <= 0) return
        val scale = max(w / frameAspect, h)
        val fw = frameAspect * scale
        val x = (w - fw) / 2 + box.centerX() * fw
        val y = (h - scale) / 2 + box.centerY() * scale
        val point = view.meteringPointFactory.createPoint(x, y)
        cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).build())
    }
}

/** Cut `upright` (fractions of the upright picture) out of the full-resolution JPEG, turned upright, as a JPEG. */
private fun cutCrop(photo: File, upright: RectF, out: File): File? {
    val deg = when (ExifInterface(photo.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }
    @Suppress("DEPRECATION")
    val decoder = BitmapRegionDecoder.newInstance(photo.absolutePath, false) ?: return null
    try {
        val raw = uprightToRaw(upright, deg)
        val w = decoder.width
        val h = decoder.height
        val rect = Rect((raw.left * w).toInt(), (raw.top * h).toInt(), (raw.right * w).toInt(), (raw.bottom * h).toInt())
        if (rect.width() < 16 || rect.height() < 16) return null
        var bmp: Bitmap = decoder.decodeRegion(rect, null) ?: return null
        if (deg != 0) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg.toFloat()) }, true)
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        return out
    } finally {
        decoder.recycle()
    }
}
