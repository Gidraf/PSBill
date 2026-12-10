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
 *  found) and the digits the phone read on it (only shown to the attendant and kept for audits). */
internal data class MeterShot(val photo: File, val crop: File?, val read: String?)

/** One frame's find: the number window as a fraction of the upright frame + its digits. */
internal data class MeterFind(val box: RectF, val digits: String)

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
 * Full-screen meter camera, like the QR scanner: the phone looks for the meter's number window (ML Kit text
 * recognition, on the phone), draws a box round it, focuses there and takes the photo by itself once the same digits
 * are seen steadily (sharp, not moving). "Take photo" works any time (dark meter, scratched glass). The photo is
 * kept as taken; a crop of the window is cut from the FULL-resolution picture for the server's photo check.
 */
@Composable
internal fun MeterScanner(name: String, onShot: (MeterShot) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    BackHandler(enabled = true) { onClose() }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }

    var find by remember { mutableStateOf<MeterFind?>(null) }
    var steady by remember { mutableIntStateOf(0) }
    var frameAspect by remember { mutableFloatStateOf(3f / 4f) }   // upright analysis frame width / height
    var torch by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val camera = remember { mutableStateOf<Camera?>(null) }
    val capture = remember { mutableStateOf<ImageCapture?>(null) }
    val analysisExec = remember { Executors.newSingleThreadExecutor() }
    val recognizer = remember { runCatching { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }.getOrNull() }
    val taken = remember { AtomicBoolean(false) }
    DisposableEffect(Unit) {
        onDispose {
            analysisExec.shutdown()
            runCatching { recognizer?.close() }
        }
    }

    fun shoot(box: RectF?, read: String?) {
        val ic = capture.value ?: return
        if (!taken.compareAndSet(false, true)) return
        busy = true
        val dir = File(context.cacheDir, "meter_photos").apply { mkdirs() }
        val stamp = System.currentTimeMillis()
        val photo = File(dir, "meter_$stamp.jpg")
        ic.takePicture(ImageCapture.OutputFileOptions.Builder(photo).build(), analysisExec,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(out: ImageCapture.OutputFileResults) {
                    val crop = box?.let { runCatching { cutCrop(photo, cropAround(it), File(dir, "meter_${stamp}_crop.jpg")) }
                        .onFailure { e -> Log.w(TAG, "crop: ${e.message}") }.getOrNull() }
                    ContextCompat.getMainExecutor(context).execute { busy = false; onShot(MeterShot(photo, crop, read)) }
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
                val future = ProcessCameraProvider.getInstance(ctx)
                future.addListener({
                    val provider = future.get()
                    // one 4:3 shape for preview, analysis and photo, so a box found in analysis is the same place
                    // on the photo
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
                        if (media == null || taken.get()) { proxy.close(); return@setAnalyzer }
                        val rot = proxy.imageInfo.rotationDegrees
                        val uw = (if (rot % 180 == 0) proxy.width else proxy.height).toFloat()
                        val uh = (if (rot % 180 == 0) proxy.height else proxy.width).toFloat()
                        recognizer.process(InputImage.fromMediaImage(media, rot))
                            .addOnSuccessListener(analysisExec) { text ->
                                val f = bestFind(text, uw, uh)
                                ContextCompat.getMainExecutor(ctx).execute {
                                    frameAspect = uw / uh
                                    val prev = find
                                    steady = if (f != null && prev != null && f.digits == prev.digits &&
                                        abs(f.box.centerX() - prev.box.centerX()) < 0.03f &&
                                        abs(f.box.centerY() - prev.box.centerY()) < 0.03f) steady + 1 else 0
                                    if (f != null && (prev == null || steady == 1)) camera.value?.let { cam -> focusOn(cam, view, f.box, uw / uh) }
                                    find = f
                                    if (f != null && f.digits.length >= 4 && steady >= STEADY_FRAMES) shoot(f.box, f.digits)
                                }
                            }
                            .addOnCompleteListener(analysisExec) { proxy.close() }
                    }
                    try {
                        provider.unbindAll()
                        camera.value = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, ic, analysis)
                    } catch (e: Exception) {
                        Log.e(TAG, "camera", e)
                        error = "The camera could not start"
                    }
                }, ContextCompat.getMainExecutor(ctx))
                view
            })
            // the guide frame + the number window the phone found
            Canvas(Modifier.fillMaxSize()) {
                val guideW = size.width * 0.84f
                val guideH = guideW * 0.32f
                val gx = (size.width - guideW) / 2
                val gy = size.height * 0.36f - guideH / 2
                drawRoundRect(Color.White.copy(alpha = 0.8f), Offset(gx, gy), Size(guideW, guideH), CornerRadius(18f),
                    style = Stroke(4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(24f, 16f))))
                find?.let { f ->
                    // FILL_CENTER: the frame is scaled to cover the view and centred
                    val scale = max(size.width / frameAspect, size.height)
                    val fw = frameAspect * scale
                    val ox = (size.width - fw) / 2
                    val oy = (size.height - scale) / 2
                    val ok = steady >= 1
                    drawRoundRect(if (ok) Color(0xFF22C55E) else Color(0xFFFACC15),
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

        Column(Modifier.fillMaxWidth().align(Alignment.TopCenter).systemBarsPadding().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Photo: $name", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = onClose) { Text("Close", color = Color.White) }
            }
            Text(
                when {
                    busy -> "Saving the photo..."
                    find == null -> "Put the meter's numbers inside the frame. The photo is taken by itself."
                    steady < STEADY_FRAMES -> "Hold still..."
                    else -> "Got it"
                }, color = Color.White, fontSize = 14.sp,
            )
            find?.let {
                Text("Seen: ${it.digits}", color = Color(0xFFBBF7D0), fontFamily = FontFamily.Monospace, fontSize = 20.sp,
                    modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x99000000)).padding(8.dp, 4.dp))
            }
            error?.let { Text(it, color = Color(0xFFFCA5A5), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
        }

        Row(Modifier.fillMaxWidth().align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = {
                torch = !torch
                camera.value?.cameraControl?.enableTorch(torch)
            }) { Text(if (torch) "Light off" else "Light", color = Color.White) }
            Button(
                onClick = { shoot(find?.box, find?.digits) }, enabled = granted && !busy,
                shape = CircleShape, modifier = Modifier.size(78.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White),
            ) { Text("Take", color = Color.Black, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(72.dp))
        }
    }
}

@androidx.annotation.OptIn(ExperimentalGetImage::class)
private fun mediaOf(proxy: androidx.camera.core.ImageProxy) = proxy.image

/** The line with the most digits, nearest the guide frame: the meter's number window. */
private fun bestFind(text: com.google.mlkit.vision.text.Text, uw: Float, uh: Float): MeterFind? {
    var best: MeterFind? = null
    var bestScore = 0f
    for (block in text.textBlocks) for (line in block.lines) {
        val parts = line.elements.mapNotNull { e -> meterDigits(e.text)?.let { d -> e.boundingBox?.let { b -> d to b } } }
        if (parts.isEmpty()) continue
        val digits = parts.joinToString("") { it.first }
        if (digits.length < 3) continue
        val r = Rect(parts.first().second).apply { parts.forEach { union(it.second) } }
        val box = RectF(r.left / uw, r.top / uh, r.right / uw, r.bottom / uh)
        val nearGuide = 1f - minOf(1f, abs(box.centerY() - 0.36f) * 2f)
        val score = digits.length + nearGuide * 3f
        if (score > bestScore) { bestScore = score; best = MeterFind(box, digits) }
    }
    return best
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
