package com.example.psbill.modules.stock

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.psbill.core.ActivityLog
import com.example.psbill.core.ModuleContext
import com.example.psbill.ui.theme.AjiriwaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Meter check (server: app/services/daily_check.py). A meter is due 24 h after its last reading; while one is due
 * the whole app is covered by this screen. The meter is drawn like the real one: black drums =
 * whole m3, four red dials x0.1 / x0.01 / x0.001 / x0.0001 m3 (100 L, 10 L, 1 L, 0.1 L): tap the number the red
 * needle points at, or turn the needle / roll a drum with a finger. Turning carries like the real meter
 * (MeterWheels): a dial passing 9 -> 0 moves the next bigger wheel on by one, and back. The reading shown is always
 * exactly the wheels. Litres since the last reading are worked out as they turn the dials. Attendants are locked (owner 2026-11-26;
 * "Not now" 2 h, 3 a day since 2026-12-12); owners / admins never are (a reminder bar). Tank levels are the owner's.
 * Cash is OPTIONAL and separate (owner 2026-11-27): after closing time (or for a worked day never counted) a small bar
 * offers "Count cash" with the system's estimate (orders, M-Pesa, water metered); the meter screen never asks for cash.
 */
private object DailyApi {
    private val json = "application/json; charset=utf-8".toMediaType()
    private val http get() = ActivityLog.client

    suspend fun call(ctx: ModuleContext, req: Request.Builder): JSONObject = withContext(Dispatchers.IO) {
        http.newCall(req.headers(ctx.headers()).build()).execute().use { r ->
            val body = runCatching { JSONObject(r.body?.string().orEmpty().ifBlank { "{}" }) }.getOrElse { JSONObject() }
            if (!r.isSuccessful && body.optJSONArray("errors") == null) throw IOException(body.optString("error").ifBlank { "Something went wrong. Please try again." })
            body
        }
    }

    fun url(ctx: ModuleContext) = "${ctx.baseUrl}/api/v1/stock/${ctx.partnerId}/daily-check"
    suspend fun status(ctx: ModuleContext) = call(ctx, Request.Builder().url(url(ctx)))
    suspend fun send(ctx: ModuleContext, body: JSONObject) = call(ctx, Request.Builder().url(url(ctx)).post(body.toString().toRequestBody(json)))
    /** 'Not now' (owner 2026-12-12): the server puts the lock off (2 h, 3 times a day) -> the new status. */
    suspend fun snooze(ctx: ModuleContext) = call(ctx, Request.Builder().url(url(ctx) + "/snooze").post("{}".toRequestBody(json)))

    /** The readings + the meter photos: `data` (the same JSON), `photo_<item>` as taken, `crop_<item>` the window. */
    suspend fun sendWithPhotos(ctx: ModuleContext, body: JSONObject, shots: Map<String, MeterShot>) = call(ctx,
        Request.Builder().url(url(ctx)).post(MultipartBody.Builder().setType(MultipartBody.FORM).apply {
            addFormDataPart("data", body.toString())
            val jpeg = "image/jpeg".toMediaType()
            shots.forEach { (id, shot) ->
                addFormDataPart("photo_$id", shot.photo.name, shot.photo.asRequestBody(jpeg))
                shot.crop?.takeIf { it.exists() }?.let { addFormDataPart("crop_$id", it.name, it.asRequestBody(jpeg)) }
            }
        }.build()))
}

/** Photo first (owner 2026-12-12): the AI reads the meter from the photo -> {read_id, reading, range, ...};
 *  on refusal {error, code} with code NO_TOKENS / AI_UNAVAILABLE / ... (then the dials are set by hand). */
internal suspend fun aiMeterRead(ctx: ModuleContext, itemId: String, shot: MeterShot, useAi: Boolean = false, fresh: Boolean = false): JSONObject = withContext(Dispatchers.IO) {
    val jpeg = "image/jpeg".toMediaType()
    val body = MultipartBody.Builder().setType(MultipartBody.FORM).apply {
        addFormDataPart("item_id", itemId)
        // the phone's own read (ML Kit) is tried first by the server, only when the scanner was SURE of it (owner
        // 2026-12-13: a wrong camera read was taken); else the server's own reader and then the AI read the photo
        if (shot.sure) shot.read?.takeIf { it.isNotBlank() }?.let { addFormDataPart("app_read", it) }
        if (useAi || shot.manual) addFormDataPart("use_ai", "1")   // Manual photo: the AI reads it
        if (fresh) addFormDataPart("fresh", "1")   // Start fresh: a first reading, never kept above the old one
        addFormDataPart("photo", shot.photo.name, shot.photo.asRequestBody(jpeg))
        shot.crop?.takeIf { it.exists() }?.let { addFormDataPart("crop", it.name, it.asRequestBody(jpeg)) }
    }.build()
    val req = Request.Builder().url("${ctx.baseUrl}/api/v1/stock/${ctx.partnerId}/meter-read").post(body).headers(ctx.headers()).build()
    ActivityLog.client.newCall(req).execute().use { r ->
        val o = runCatching { JSONObject(r.body?.string().orEmpty().ifBlank { "{}" }) }.getOrElse { JSONObject() }
        if (!r.isSuccessful && !o.has("error")) o.put("error", "Something went wrong. Please try again.")
        o
    }
}

/** Buy AI meter checks (owner 2026-12-13: KES 30 each once the free ones are used up) -> the payment page link. */
internal suspend fun buyAiChecks(ctx: ModuleContext, checks: Int): JSONObject = withContext(Dispatchers.IO) {
    val body = JSONObject().put("checks", checks).toString().toRequestBody("application/json".toMediaType())
    val req = Request.Builder().url("${ctx.baseUrl}/api/v1/stock/${ctx.partnerId}/ai-checks/buy").post(body).headers(ctx.headers()).build()
    ActivityLog.client.newCall(req).execute().use { r ->
        val o = runCatching { JSONObject(r.body?.string().orEmpty().ifBlank { "{}" }) }.getOrElse { JSONObject() }
        if (!r.isSuccessful && !o.has("error")) o.put("error", "Something went wrong. Please try again.")
        o
    }
}

/** When the free AI checks are used up (NO_TOKENS + `buy`): buy some on the payment page, or see the plan. Typing the
 *  reading stays free. */
@Composable
internal fun BuyAiChecks(ctx: ModuleContext, err: JSONObject) {
    val buy = err.optJSONObject("buy") ?: err.optJSONObject("billing")?.optJSONObject("buy") ?: return
    if (err.optString("code") != "NO_TOKENS") return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Buy AI checks (KES ${buy.optInt("kes_per_check", 30)} each) - the AI reads the photo and checks it:",
            color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val packs = buy.optJSONArray("packs") ?: JSONArray()
            for (i in 0 until packs.length()) {
                val p = packs.getJSONObject(i)
                OutlinedButton(enabled = !busy, onClick = {
                    busy = true; msg = null
                    scope.launch {
                        val r = runCatching { buyAiChecks(ctx, p.optInt("checks")) }
                            .getOrElse { JSONObject().put("error", it.message ?: "No internet") }
                        busy = false
                        val url = r.optString("url")
                        if (url.startsWith("http")) {
                            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                            msg = "Pay on the page that opened, then come back and take the photo again."
                        } else msg = r.optString("error").ifBlank { "Could not open the payment page" }
                    }
                }) { Text("${p.optString("label")}: KES ${p.optInt("kes")}", fontSize = 13.sp) }
            }
        }
        buy.optJSONObject("plan")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
            Text("Or the plan: $it (ask the owner).", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
        }
        msg?.let { Text(it, color = AjiriwaColors.Primary, fontSize = 12.sp) }
    }
}

private const val PREFS = "daily_check"
private const val PENDING = "pending_reading"   // a reading saved on the phone while the server was not reachable

@Composable
internal fun DailyCheckGate(ctx: ModuleContext) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE) }
    // the last answer is kept, so a phone that is offline (or just opened) stays locked instead of letting work start
    var status by remember { mutableStateOf(prefs.getString("status", null)?.let { runCatching { JSONObject(it) }.getOrNull() }) }
    var fresh by remember { mutableStateOf(false) }
    var netError by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var cashOpen by remember { mutableStateOf(false) }
    var reminderHiddenUntil by remember { mutableLongStateOf(0L) }
    val scope = rememberCoroutineScope()
    // offline 'Not now': the server cannot be asked, so the phone itself lets work go on 30 min, 3 times a day
    val today = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) }
    var localUntil by remember { mutableLongStateOf(prefs.getLong("local_snooze_until", 0L)) }
    val localUsed = if (prefs.getString("local_snooze_day", "") == today) prefs.getInt("local_snooze_count", 0) else 0
    fun keep(j: JSONObject) { status = j; fresh = true; netError = null; prefs.edit().putString("status", j.toString()).apply() }

    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_START) tick++ }
        lifecycle.lifecycle.addObserver(obs)
        onDispose { lifecycle.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(tick, ctx.partnerId) {
        while (true) {
            // a reading saved on the phone while the server could not be reached goes first (owner 2026-12-12, Aurora)
            prefs.getString(PENDING, null)?.let { raw ->
                runCatching { DailyApi.send(ctx, JSONObject(raw)) }.onSuccess { r ->
                    prefs.edit().remove(PENDING).apply()
                    val errs = r.optJSONArray("errors").objects()
                    if (errs.isNotEmpty()) {
                        ActivityLog.error("daily_check_offline", errs.joinToString(" | ") { it.optString("error") }, context = context)
                        android.widget.Toast.makeText(context, "The meter reading saved offline was not accepted: " +
                            errs.joinToString("; ") { it.optString("error") } + ". Read it again.", android.widget.Toast.LENGTH_LONG).show()
                    } else ActivityLog.log("daily_check_offline_sent", context = context)
                }
            }
            runCatching { DailyApi.status(ctx) }.onSuccess { keep(it) }.onFailure { netError = it.message }
            // a locked screen asks more often (another phone may have done it); offline retries every 15 s
            delay(when { !fresh -> 15_000L; status?.optBoolean("blocking") == true -> 60_000L; else -> 5 * 60_000L })
        }
    }
    val s = status ?: return
    // read the meter at any time (Tanks button, the alert bar, a notification): all meters, closable
    val meterAsked by com.example.psbill.core.OpenRequests.meter.collectAsState()
    if (meterAsked && s.optJSONArray("meters").objects().isNotEmpty() && !s.optBoolean("blocking")) {
        DailyCheckScreen(ctx, s, cashOnly = false, allMeters = true,
            onSaved = { keep(it); com.example.psbill.core.OpenRequests.meter.value = false },
            onClose = { com.example.psbill.core.OpenRequests.meter.value = false })
        return
    }
    if (!s.optBoolean("required")) return
    // owner 2026-11-26: never tolerant, no skip. While the server has not answered, a kept answer whose meter has come
    // due (24 h after its last reading, by the phone clock) locks too; a fresh answer wins over a wrong phone clock.
    // owner 2026-12-12: an owner's / admin's app is never locked by the meter (server can_skip)
    val dueByClock = !fresh && !s.optBoolean("can_skip") && s.optJSONArray("meters").objects().any { m ->
        isoMillis(m.optString("next_due"))?.let { it <= System.currentTimeMillis() } ?: false
    }
    val localSnoozed = localUntil > System.currentTimeMillis()
    if (s.optBoolean("blocking") || (dueByClock && !localSnoozed)) {
        // no answer from the server: the attendant still reads the meter; it is kept on the phone and sent later
        if (!fresh && s.optJSONArray("meters").objects().isNotEmpty()) DailyCheckScreen(ctx, s, cashOnly = false, allMeters = true,
            onSaved = { keep(it); fresh = false },
            onClose = if (localUsed < 3) ({
                localUntil = System.currentTimeMillis() + 30 * 60_000L
                prefs.edit().putLong("local_snooze_until", localUntil).putString("local_snooze_day", today)
                    .putInt("local_snooze_count", localUsed + 1).apply()
                ActivityLog.error("meter_snooze_offline", "Meter reading put off offline (${localUsed + 1} of 3)", context = context)
            }) else null, notNowLabel = "Not now (30 min, offline)")
        else if (!fresh) WaitingForCheck(netError, onNotNow = if (localUsed < 3) ({
            localUntil = System.currentTimeMillis() + 30 * 60_000L
            prefs.edit().putLong("local_snooze_until", localUntil).putString("local_snooze_day", today)
                .putInt("local_snooze_count", localUsed + 1).apply()
            ActivityLog.error("meter_snooze_offline", "Meter reading put off offline (${localUsed + 1} of 3)", context = context)
        }) else null) { tick++ }
        else {
            val snooze = s.optJSONObject("snooze")
            DailyCheckScreen(ctx, s, cashOnly = false, onSaved = { keep(it) },
                onClose = if (s.optBoolean("can_snooze")) ({
                    scope.launch {
                        runCatching { DailyApi.snooze(ctx) }.onSuccess { keep(it) }.onFailure {
                            android.widget.Toast.makeText(context, it.message ?: "Could not put it off", android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                    Unit
                }) else null,
                notNowLabel = snooze?.let { "Not now (${it.optInt("minutes", 120) / 60} h, ${it.optInt("max") - it.optInt("used")} left today)" })
        }
        return
    }
    // put off: the meter is still due - a reminder stays on screen until it is read
    if (s.optBoolean("meter_due") || (dueByClock && localSnoozed)) {
        Box(Modifier.fillMaxSize().navigationBarsPadding().padding(12.dp), contentAlignment = Alignment.TopCenter) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().clip(RoundedCornerShape(14.dp)).background(Color(0xFFB45309)).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(s.optString("reminder").takeIf { it.isNotBlank() && it != "null" && s.optBoolean("meter_due") }
                    ?: "Read the meter as soon as you can", color = Color.White, fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp, modifier = Modifier.weight(1f))
                Button(onClick = { com.example.psbill.core.OpenRequests.meter.value = true }) { Text("Read now") }
            }
        }
    }
    val cash = s.optJSONObject("cash")
    if (cash != null && cashOpen) {
        DailyCheckScreen(ctx, s, cashOnly = true, onSaved = { keep(it); cashOpen = false }, onClose = { cashOpen = false })
        return
    }
    val skipped = prefs.getString("cash_skipped", null)
    if (cash != null && cash.optString("day") != skipped && System.currentTimeMillis() > reminderHiddenUntil) {
        val exp = cash.optJSONObject("estimate")?.optDouble("expected")?.takeIf { !it.isNaN() }
        Box(Modifier.fillMaxSize().navigationBarsPadding().padding(12.dp), contentAlignment = Alignment.BottomCenter) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF1E3A8A)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Count the cash (optional)", color = Color.White, fontWeight = FontWeight.SemiBold)
                    if (exp != null) Text("System expects about ${money(exp)}", color = Color(0xFFBFDBFE), fontSize = 12.sp)
                }
                TextButton(onClick = {
                    reminderHiddenUntil = System.currentTimeMillis() + 60 * 60_000L
                    prefs.edit().putString("cash_skipped", cash.optString("day")).apply()
                }) { Text("Skip", color = Color(0xFFBFDBFE)) }
                Button(onClick = { cashOpen = true }) { Text("Count") }
            }
        }
    }
}

/** "2026-11-27T06:00:00.123+00:00" -> epoch ms (server times are UTC; java.util for Android 5). */
private fun isoMillis(iso: String?): Long? = runCatching {
    if (iso.isNullOrBlank() || iso.length < 19) return null
    java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
        .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(iso.substring(0, 19))!!.time
}.getOrNull()

/** Locked, but the server could not be asked yet (offline, or the first minute of a new day). */
@Composable
private fun WaitingForCheck(error: String?, onNotNow: (() -> Unit)? = null, retry: () -> Unit) {
    BackHandler(enabled = true) {}
    Box(
        Modifier.fillMaxSize().background(AjiriwaColors.Canvas)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.systemBarsPadding().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("💧", fontSize = 48.sp)
            Text("Meter check", color = AjiriwaColors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text("Read the water meter before you start. The app opens once it is saved.",
                color = AjiriwaColors.TextSecondary, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (error != null) Text("No connection: turn on data or WiFi.", color = AjiriwaColors.Danger, fontSize = 13.sp)
            else CircularProgressIndicator(Modifier.size(28.dp))
            Button(onClick = retry, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Try again", fontSize = 16.sp) }
            // no connection: work may go on for 30 min (3 times a day), the reading waits
            if (error != null && onNotNow != null) TextButton(onClick = onNotNow) { Text("Not now (30 min)") }
        }
    }
}

private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

private fun money(v: Double) = "KES " + "%,.0f".format(v)

private fun niceDay(iso: String): String = runCatching {
    // java.util, not java.time: java.time needs Android 8+ and the app runs from Android 5
    val d = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(iso)!!
    java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.ENGLISH).format(d)
}.getOrDefault(iso)

@Composable
private fun DailyCheckScreen(
    ctx: ModuleContext, status: JSONObject, cashOnly: Boolean,
    onSaved: (JSONObject) -> Unit, onClose: (() -> Unit)?, allMeters: Boolean = false, notNowLabel: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Back never uses a 'Not now' of the lock (it counts); it closes only screens opened by hand
    BackHandler(enabled = true) { if (notNowLabel == null) onClose?.invoke() }
    val meters = remember(status) { status.optJSONArray("meters").objects().filter { !cashOnly && (allMeters || it.optBoolean("due", !it.optBoolean("done"))) } }
    val cash = if (cashOnly) status.optJSONObject("cash") else null
    val est = cash?.optJSONObject("estimate")
    // keyed by the day, not the status object: the status refreshes every minute while the attendant is typing
    val dayKey = status.optString("day")
    // the form lives outside the screen (MeterForm): a redraw or a closed screen no longer loses an AI read
    remember(dayKey) { MeterForm.forDay(dayKey); dayKey }
    val readings = MeterForm.readings
    val notMoved = MeterForm.notMoved
    var cashText by remember(dayKey) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }
    // meters the server asked to check (CHECK_READING): the attendant confirms instead of sending it again and again
    // (2026-12-08 Fortress: the meter kept turning between tries, so every try was a new number and was refused)
    var asked by remember { mutableStateOf<Map<String, String?>>(emptyMap()) }
    // only the number the server asked about is confirmed; a new number is checked again
    val toConfirm = asked.filter { (id, r) -> readings[id] == r }.keys
    // meter photos (owner 2026-12-10): the scanner's photo per meter; required by the business, for a reading that
    // starts the books again, or when the server says the reading does not add up (PHOTO_NEEDED)
    val photoMode = status.optString("photo_mode", "ask")
    val shots = MeterForm.shots
    var photoAsked by remember(dayKey) { mutableStateOf<Set<String>>(emptySet()) }
    var scanning by remember { mutableStateOf<JSONObject?>(null) }
    // photo first (owner 2026-12-12): the AI's read per meter ({read_id, reading, range} or {error, code}); while one
    // is running the dials wait; with a read, the reading must stay inside its range and is saved with ai_read_id
    val aiOn = !cashOnly && photoMode != "off" && status.optJSONObject("ai") != null
    val aiReads = MeterForm.aiReads
    var aiBusy by MeterForm.aiBusy
    fun aiRange(id: String) = aiReads[id]?.optJSONObject("range")
    fun aiId(id: String) = aiReads[id]?.optString("read_id")?.takeIf { it.isNotBlank() && aiReads[id]?.has("error") != true }
    fun needsPhoto(m: JSONObject) = photoMode != "off" &&
        (photoMode == "required" || m.optBoolean("starts_books") || m.optString("item_id") in photoAsked)

    fun last(m: JSONObject) = m.optDouble("last_reading").takeIf { !it.isNaN() }
    // a reading lower than the last one is never sent (the server refuses it too, unless the meter rolled over)
    val lower = meters.filter { m ->
        val r = readings[m.getString("item_id")]?.toBigDecimalOrNull()
        val l = last(m)?.toBigDecimal()
        r != null && l != null && r < l && m.optDouble("rollover").isNaN()
    }
    val missing = meters.filter { m ->
        val r = readings[m.getString("item_id")]?.toBigDecimalOrNull()
        val l = last(m)?.toBigDecimal()
        r == null || (l != null && r.compareTo(l) == 0 && notMoved[m.getString("item_id")] != true)
    }
    val cashMissing = cashOnly && cashText.toDoubleOrNull() == null
    val noPhoto = meters.filter { needsPhoto(it) && shots[it.getString("item_id")] == null }
    // owner 2026-12-08: the first reading / a fresh start sets where the tank books start - the attendant checks the
    // water in the tank(s) with it (the system may say 10,000 L when there is far less); after that only the owner
    val levels = remember(dayKey) { mutableStateMapOf<String, Pair<String, String>>() }
    val levelOk = remember(dayKey) { mutableStateMapOf<String, Boolean>() }
    fun levelOf(m: JSONObject) = m.optJSONObject("confirm_level")
    val noLevel = meters.filter { levelOf(it) != null && levelOk[it.getString("item_id")] != true }
    // photo first: a meter whose photo is not read yet waits; a reading outside the AI's range is not sent
    val noAi = if (aiOn) meters.filter { m -> val id = m.getString("item_id"); aiReads[id] == null } else emptyList()
    val outOfRange = meters.filter { m ->
        val id = m.getString("item_id"); val rg = aiRange(id); val v = readings[id]?.toDoubleOrNull()
        aiId(id) != null && rg != null && v != null && (v < rg.optDouble("min") - 1e-9 || v > rg.optDouble("max") + 1e-9)
    }
    // owner 2026-12-12: a reading below the last one, or outside the photo's range, can still be saved on purpose:
    // 'the last reading was wrong - save mine' (the owner balances the gap) / 'save what the photo shows'
    val readyBase = missing.isEmpty() && !cashMissing && noPhoto.isEmpty() && noLevel.isEmpty() && noAi.isEmpty() &&
        aiBusy == null
    val ready = readyBase && lower.isEmpty()

    Box(
        Modifier.fillMaxSize().background(AjiriwaColors.Canvas)
            // swallow every touch: nothing under this screen can be used
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        // edge-to-edge app: keep the title off the status bar, Save above the nav bar and the cash box above the keyboard
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(if (cashOnly) "Count the cash" else "Meter check", color = AjiriwaColors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                if (cashOnly) "Optional: count the notes and coins in the drawer. The system already estimates it."
                else "Read the water meter${if (meters.size > 1) "s" else ""} - it is asked every 24 hours. " +
                    "The app opens as soon as the reading is saved.",
                color = AjiriwaColors.TextSecondary, fontSize = 14.sp,
            )
            meters.forEach { m ->
                val id = m.getString("item_id")
                if (aiOn) {
                    AiReadCard(m, shots[id], aiReads[id], aiBusy == id, readings[id], onTake = { scanning = m }, ctx = ctx,
                        onUseAi = shots[id]?.let { shot -> {
                            aiBusy = id
                            MeterForm.scope.launch {
                                val r = runCatching { aiMeterRead(ctx, id, shot, useAi = true) }
                                    .getOrElse { JSONObject().put("error", it.message ?: "No internet").put("code", "NETWORK") }
                                // a refused AI read keeps the free one (with its guide) and shows why
                                aiReads[id] = if (r.has("error") && aiReads[id]?.has("error") == false)
                                    JSONObject(aiReads[id].toString()).put("ai_error", r.optString("error"))
                                        .put("ai_refusal", r) else r
                                aiBusy = null
                            }
                        } })
                    // owner 2026-12-13: what the photo shows fills the box; the attendant corrects it by typing
                    LaunchedEffect(aiReads[id]?.optString("read_id")) {
                        aiReads[id]?.optDouble("reading")?.takeIf { !it.isNaN() && aiId(id) != null }?.let { readings[id] = num(it) }
                    }
                    if (aiReads[id] != null) ReadingEntry(m, readings[id], aiReads[id]?.optDouble("reading")?.takeIf { !it.isNaN() },
                        notMoved = notMoved[id] == true, onNotMoved = { notMoved[id] = it }) { readings[id] = it }
                } else {
                    ReadingEntry(m, readings[id], meterValue(shots[id]?.read, m.optJSONObject("design")?.optInt("whole") ?: 0,
                        m.optJSONObject("design")?.optInt("frac") ?: 0)?.toDouble(),
                        notMoved = notMoved[id] == true, onNotMoved = { notMoved[id] = it }) { readings[id] = it }
                    if (photoMode != "off") MeterPhotoRow(m, shots[id], readings[id], needsPhoto(m), id in photoAsked) { scanning = m }
                }
                levelOf(m)?.let { lv ->
                    val cur = levels[id] ?: (num(lv.optDouble("storage")) to num(lv.optDouble("ready")))
                    TankLevelCard(lv, cur.first, cur.second, levelOk[id] == true,
                        onChange = { st, rd -> levels[id] = st to rd; levelOk[id] = false },
                        onOk = { levelOk[id] = it })
                }
            }
            if (cash != null) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AjiriwaColors.Surface).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Cash for ${niceDay(cash.optString("day"))}", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    val expected = est?.optDouble("expected")?.takeIf { !it.isNaN() }
                    if (expected != null) {
                        Text("System expects about ${money(expected)}", color = AjiriwaColors.Primary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        val parts = buildList {
                            est.optDouble("sales").takeIf { !it.isNaN() && it > 0 }?.let { add("orders ${money(it)}") }
                            est.optDouble("water_value").takeIf { !it.isNaN() }?.let { v ->
                                add("water ${"%,.0f".format(est.optDouble("litres") - est.optDouble("washing_litres", 0.0))} L = ${money(v)}")
                            }
                            est.optDouble("cash_on_orders").takeIf { !it.isNaN() && it > 0 }?.let { add("cash on orders ${money(it)}") }
                        }
                        if (parts.isNotEmpty()) Text(parts.joinToString(" · ") + " minus M-Pesa/bank", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                        Text(if (est.optString("confidence") == "good") "Orders and water agree" else "Rough estimate",
                            color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                    } else Text("Count all the notes and coins in the drawer.", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                    OutlinedTextField(cashText, { v -> cashText = v.filter { it.isDigit() || it == '.' } },
                        label = { Text("Cash counted (KES)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                    val mi = cash.optDouble("money_in", 0.0)
                    if (mi > 0) Text("M-Pesa / bank received that day (from SMS): ${money(mi)}", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                    cashText.toDoubleOrNull()?.let { c ->
                        Text("Total taken: ${money(c + mi)}", color = AjiriwaColors.Primary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        val expected = est?.optDouble("expected")?.takeIf { !it.isNaN() }
                        if (expected != null && kotlin.math.abs(c - expected) > maxOf(50.0, expected * 0.03)) Text(
                            "${money(kotlin.math.abs(c - expected))} ${if (c > expected) "more" else "less"} than the system expects",
                            color = AjiriwaColors.Danger, fontSize = 12.sp)
                    }
                }
            }
            errors.forEach { Text(it, color = AjiriwaColors.Danger, fontSize = 13.sp) }
            fun save(confirm: Set<String>, lastWrong: Set<String> = emptySet(), usePhoto: Set<String> = emptySet()) {
                    saving = true
                    MeterForm.scope.launch {   // a save is never cut off by the screen closing
                        val body = JSONObject()
                        if (!cashOnly) body.put("readings", JSONArray().apply {
                            meters.forEach { m ->
                                val id = m.getString("item_id")
                                val row = JSONObject().put("item_id", id).put("reading", readings[id])
                                    .apply { aiId(id)?.let { put("ai_read_id", it) } }
                                    .put("confirm", id in confirm).put("app_read", shots[id]?.read ?: JSONObject.NULL)
                                    .put("last_wrong", id in lastWrong).put("use_photo", id in usePhoto)
                                    .put("client_ref", "daily:${status.optString("day")}:$id:${UUID.randomUUID()}")
                                levelOf(m)?.let { lv ->
                                    val cur = levels[id]
                                    row.put("levels", if (cur == null) JSONObject().put("ok", true) else JSONObject()
                                        .put("storage", cur.first.ifBlank { JSONObject.NULL })
                                        .put("ready", if (lv.optBoolean("one_tank")) JSONObject.NULL else cur.second.ifBlank { JSONObject.NULL }))
                                }
                                put(row)
                            }
                        })
                        if (cashOnly && cash != null && cashText.isNotBlank()) body.put("cash", JSONObject().put("day", cash.optString("day")).put("amount", cashText))
                        // this app takes meter photos: a reading that does not add up is saved with one, not confirmed
                        if (!cashOnly) body.put("can_photo", true).put("can_level", true)
                        // a meter read by the AI already gave its photo to the server (ai_read_id)
                        val withPhotos = shots.filterKeys { id -> meters.any { it.getString("item_id") == id } && aiId(id) == null }
                        runCatching { if (withPhotos.isEmpty()) DailyApi.send(ctx, body) else DailyApi.sendWithPhotos(ctx, body, withPhotos) }.onSuccess { r ->
                            val errs = r.optJSONArray("errors").objects()
                            errors = errs.map { e -> (e.optString("name").takeIf { it.isNotBlank() }?.let { "$it: " } ?: "") + e.optString("error") }
                            // a refused reading comes back as 200 + errors: kept as an app error (read on the server)
                            if (errs.isNotEmpty()) ActivityLog.error("daily_check", errors.joinToString(" | "),
                                detail = JSONObject().put("readings", JSONObject(readings.toMap())).put("confirm", JSONArray(confirm.toList())), context = context)
                            // a used / expired AI read: take the photo again
                            errs.filter { it.optString("code") in setOf("READ_USED", "READ_EXPIRED", "READ_NOT_FOUND") }
                                .forEach { e -> aiReads.remove(e.optString("item_id")); shots.remove(e.optString("item_id")) }
                            asked = errs.filter { it.optString("code") == "CHECK_READING" }.associate { it.optString("item_id") to readings[it.optString("item_id")] }
                            photoAsked = photoAsked + errs.filter { it.optString("code") in setOf("PHOTO_NEEDED", "PHOTO_REQUIRED") }
                                .map { it.optString("item_id") }
                            r.optJSONArray("results").objects().mapNotNull { it.optString("message").takeIf { m -> m.isNotBlank() } }
                                .joinToString("\n").takeIf { it.isNotBlank() }?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                            ActivityLog.log("daily_check_saved", detail = JSONObject().put("day", status.optString("day")), context = context)
                            if (errs.isEmpty()) MeterForm.clear()
                            r.optJSONObject("status")?.let(onSaved)
                        }.onFailure {
                            // server not reachable (no internet, timeout, 502 during a restart): keep the reading on the
                            // phone and let work go on; the gate sends it as soon as the server answers
                            val network = it.javaClass != IOException::class.java || (it.message ?: "").startsWith("Request failed (5")
                            if (network && !cashOnly) {
                                val now = System.currentTimeMillis()
                                val iso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
                                    .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                                val rows = body.optJSONArray("readings").objects()
                                rows.forEach { row -> row.put("read_at", iso.format(java.util.Date(now))); row.remove("ai_read_id") }
                                body.put("readings", JSONArray(rows))
                                context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit()
                                    .putString(PENDING, body.toString()).apply()
                                ActivityLog.error("daily_check", "Saved on the phone (server not reachable): ${it.message}", it, context = context)
                                Toast.makeText(context, "No connection to the server: the reading is kept on the phone and sent " +
                                    "as soon as the internet is back.", Toast.LENGTH_LONG).show()
                                val local = JSONObject(status.toString()).put("blocking", false).put("meter_due", false)
                                local.put("meters", JSONArray(local.optJSONArray("meters").objects().map { m ->
                                    val every = m.optInt("every_hours", 24).coerceAtLeast(1)
                                    m.put("last_at", iso.format(java.util.Date(now)))
                                        .put("next_due", iso.format(java.util.Date(now + every * 3_600_000L)))
                                        .put("due", false).put("done", true)
                                }))
                                MeterForm.clear()
                                onSaved(local)
                            } else {
                                errors = listOf(it.message ?: "Could not save. Check the internet and try again.")
                                ActivityLog.error("daily_check", it.message, it, context = context)
                            }
                        }
                        saving = false
                    }
            }
            if (!cashOnly && readyBase && outOfRange.isNotEmpty()) {
                val shown = outOfRange.joinToString { m -> num(aiReads[m.getString("item_id")]?.optDouble("reading") ?: Double.NaN) }
                OutlinedButton(
                    enabled = !saving, modifier = Modifier.fillMaxWidth().height(52.dp),
                    onClick = { save(emptySet(), usePhoto = outOfRange.map { it.getString("item_id") }.toSet()) },
                ) { Text("Save what the photo shows ($shown)", fontSize = 15.sp) }
                Text("Or save what you typed: the owner sees the photo and what it shows next to your reading.",
                    color = AjiriwaColors.TextMuted, fontSize = 12.sp)
            }
            if (!cashOnly && readyBase && outOfRange.isEmpty() && lower.isNotEmpty()) {
                Button(
                    enabled = !saving, modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB45309)),
                    onClick = { save(toConfirm, lastWrong = lower.map { it.getString("item_id") }.toSet()) },
                ) { Text(if (saving) "Saving..." else "The last reading was wrong - save mine", fontSize = 15.sp) }
                Text("Your reading is saved as it is. The owner sees the difference and balances it.",
                    color = AjiriwaColors.TextMuted, fontSize = 12.sp)
            }
            if (toConfirm.isNotEmpty() && !cashOnly) {
                Button(
                    enabled = ready && !saving, modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB45309)),
                    onClick = { save(toConfirm) },
                ) { Text(if (saving) "Saving..." else "I checked: the reading is right - save it", fontSize = 15.sp) }
            }
            Button(
                enabled = ready && !saving, modifier = Modifier.fillMaxWidth().height(52.dp),
                onClick = { save(emptySet()) },
            ) { Text(if (saving) "Saving..." else if (cashOnly) "Save cash count" else "Save and continue", fontSize = 16.sp) }
            if (!ready) Text(
                when {
                    lower.isNotEmpty() -> "${lower.joinToString { it.optString("name") }}: the reading is lower than the last one. Check every number - if the last one was wrong, save yours above."
                    missing.isNotEmpty() -> "Set the meter for ${missing.joinToString { it.optString("name") }}."
                    aiBusy != null -> "Reading the meter photo..."
                    noAi.isNotEmpty() -> "Take a photo of the meter for ${noAi.joinToString { it.optString("name") }} first."
                    outOfRange.isNotEmpty() -> outOfRange.joinToString(" ") { m -> val rg = aiRange(m.getString("item_id"))
                        "${m.optString("name")}: keep the reading between ${num(rg!!.optDouble("min"))} and ${num(rg.optDouble("max"))} (what the photo shows), or retake the photo." }
                    noLevel.isNotEmpty() -> "Check the water in the tank for ${noLevel.joinToString { it.optString("name") }}."
                    noPhoto.isNotEmpty() -> "Take a photo of the meter for ${noPhoto.joinToString { it.optString("name") }}."
                    else -> "Enter the cash counted."
                }, color = AjiriwaColors.TextMuted, fontSize = 12.sp,
            )
            if (onClose != null) TextButton(onClick = onClose, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(notNowLabel ?: "Not now") }
        }
        scanning?.let { m ->
            MeterScanner(m.optString("name"), hint = MeterHint.of(m, m.optDouble("last_reading").takeIf { !it.isNaN() }), onShot = { shot ->
                val id = m.getString("item_id")
                shots[id] = shot
                scanning = null
                if (aiOn) {
                    aiReads.remove(id)
                    aiBusy = id
                    MeterForm.scope.launch {
                        val r = runCatching { aiMeterRead(ctx, id, shot, useAi = false) }
                            .getOrElse { JSONObject().put("error", it.message ?: "No internet").put("code", "NETWORK") }
                        if (r.has("error")) ActivityLog.error("meter_read", r.optString("error"),
                            detail = JSONObject().put("code", r.optString("code")), context = context)
                        aiReads[id] = r
                        aiBusy = null
                    }
                }
            }, onClose = { scanning = null })
        }
    }
}

/**
 * The meter reading as a number to TYPE (owner 2026-12-13: faster than turning the wheels). It starts with what the
 * photo shows (`suggested`); the attendant checks it against the meter and corrects any number. The wheels are still
 * there for whoever prefers them.
 */
@Composable
private fun ReadingEntry(m: JSONObject, value: String?, suggested: Double?, notMoved: Boolean, onNotMoved: (Boolean) -> Unit,
                         onChange: (String) -> Unit) {
    val unit = m.optString("meter_unit").takeIf { it.isNotBlank() && it != "null" } ?: "m3"
    val last = m.optDouble("last_reading").takeIf { !it.isNaN() }
    var wheels by remember(m.optString("item_id")) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AjiriwaColors.Surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${m.optString("name")}  -  the reading ($unit)", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        if (suggested != null) Text("The photo shows ${num(suggested)}. Check every number against the meter and correct it if needed.",
            color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
        OutlinedTextField(value.orEmpty(), { v -> onChange(v.replace(',', '.').filter { it.isDigit() || it == '.' }) },
            label = { Text("Meter reading ($unit)") }, singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 22.sp, fontWeight = FontWeight.Bold),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
        // the number drawn like the meter: a decimal point in the wrong place shows at once (owner 2026-12-13)
        MeterLayoutRead(value?.toDoubleOrNull(), MeterHint.of(m), "Check against the meter:")
        if (last != null) {
            Text("Last reading ${num(last)} $unit" + (value?.toDoubleOrNull()?.let { v ->
                val f = m.optDouble("factor").takeIf { !it.isNaN() && it > 0 } ?: if (unit.lowercase() in listOf("m3", "m³")) 1000.0 else 1.0
                if (v >= last) "  -  ${"%,.0f".format((v - last) * f)} L since" else "" } ?: ""),
                color = AjiriwaColors.TextMuted, fontSize = 12.sp)
            if (value?.toBigDecimalOrNull()?.compareTo(last.toBigDecimal()) == 0)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { onNotMoved(!notMoved) }) {
                    Checkbox(checked = notMoved, onCheckedChange = onNotMoved)
                    Text("The meter has not moved", color = AjiriwaColors.TextPrimary, fontSize = 14.sp)
                }
        }
        TextButton(onClick = { wheels = !wheels }) { Text(if (wheels) "Hide the wheels" else "Set it with the wheels instead") }
    }
    if (wheels) MeterCard(m, onReading = onChange, notMoved = notMoved, onNotMoved = onNotMoved,
        start = value?.toDoubleOrNull() ?: suggested)
}

private fun num(d: Double): String = if (d.isNaN()) "" else if (d % 1.0 == 0.0) "%.0f".format(d) else d.toString()

/** Photo first: take the photo, then what the AI read, the photo, and the range the reading may be corrected in. */
@Composable
private fun AiReadCard(m: JSONObject, shot: MeterShot?, ai: JSONObject?, busy: Boolean, reading: String?, onTake: () -> Unit,
                       onUseAi: (() -> Unit)? = null, ctx: ModuleContext? = null) {
    val readBy = ai?.optString("read_by").orEmpty()
    val unit = m.optString("meter_unit").takeIf { it.isNotBlank() && it != "null" } ?: "m3"
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AjiriwaColors.Surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(m.optString("name") + "  -  1. Photo of the meter", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (shot != null) coil.compose.AsyncImage(model = shot.crop ?: shot.photo, contentDescription = "Meter photo",
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(width = 140.dp, height = 84.dp).clip(RoundedCornerShape(10.dp)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when {
                    busy -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Reading the meter...", color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                    }
                    shot == null -> Text("Take the photo first: the app reads the meter from it.", color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                    ai == null -> Text("Photo taken", color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                    ai.has("error") -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(ai.optString("error") + " Type the reading below.", color = Color(0xFFB45309), fontSize = 13.sp)
                        if (ctx != null) BuyAiChecks(ctx, ai)
                    }
                    ai.isNull("reading") -> Text("The photo could not be read. Retake it closer, or set the dials by hand.", color = Color(0xFFB45309), fontSize = 13.sp)
                    else -> {
                        Text((if (readBy == "phone" || readBy == "ocr") "Read for free: " else "Read by the AI: ") +
                            "${num(ai.optDouble("reading"))} $unit", color = AjiriwaColors.Primary,
                            fontWeight = FontWeight.Bold, fontSize = 16.sp, fontFamily = FontFamily.Monospace)
                        MeterLayoutRead(ai.optDouble("reading"), MeterHint.of(m))
                        ai.optJSONObject("range")?.let { rg ->
                            Text("You can correct it between ${num(rg.optDouble("min"))} and ${num(rg.optDouble("max"))}",
                                color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                        }
                        val c = ai.optDouble("confidence")
                        if (!c.isNaN()) Text(if (c >= 0.8) "Sure of it" else if (c >= 0.5) "Fairly sure - check the last digits" else "Not sure - check every number",
                            color = if (c >= 0.8) AjiriwaColors.TextMuted else Color(0xFFB45309), fontSize = 12.sp)
                        val r = reading?.toDoubleOrNull()
                        if (r != null && kotlin.math.abs(r - ai.optDouble("reading")) > 1e-9)
                            Text("You changed it to ${num(r)}", color = AjiriwaColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            OutlinedButton(onClick = onTake, enabled = !busy) { Text(if (shot != null) "Retake" else "Take photo") }
        }
        if (ai != null && !ai.has("error") && !ai.isNull("reading"))
            Text("2. Check the dials below match the photo, correct the last digits if needed, then save.",
                color = AjiriwaColors.TextMuted, fontSize = 12.sp)
        ai?.optString("ai_error")?.takeIf { it.isNotBlank() }?.let { Text(it, color = Color(0xFFB45309), fontSize = 12.sp) }
        ai?.optJSONObject("ai_refusal")?.let { if (ctx != null) BuyAiChecks(ctx, it) }
        // read for free (phone / our server): "Use AI" when the free read is wrong (costs check tokens)
        if (ai != null && onUseAi != null && !busy && (readBy == "phone" || readBy == "ocr" || ai.isNull("reading")) && !ai.has("ai_error"))
            TextButton(onClick = onUseAi) { Text("Wrong? Use AI (costs check tokens)") }
        // how to keep readings free (server meter_designs.free_guide)
        ai?.optJSONObject("guide")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
            Text(it, color = AjiriwaColors.TextMuted, fontSize = 11.sp)
        }
    }
}

/** The tank levels the books start from (first reading / start fresh): shown as the system holds them, editable,
 *  and saved only once the attendant says they checked the tank. */
@Composable
private fun TankLevelCard(lv: JSONObject, storage: String, ready: String, ok: Boolean,
                          onChange: (String, String) -> Unit, onOk: (Boolean) -> Unit) {
    val unit = lv.optString("unit").takeIf { it.isNotBlank() && it != "null" } ?: "L"
    val one = lv.optBoolean("one_tank")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(AjiriwaColors.Surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Water in the tank${if (one) "" else "s"} now", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text(lv.optString("text").ifBlank { "This reading starts the meter's books. Check the water in the tank before saving." },
            color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
        @Composable fun field(label: String, value: String, cap: Double, set: (String) -> Unit) {
            val v = value.toDoubleOrNull()
            OutlinedTextField(value, { t -> set(t.filter { it.isDigit() || it == '.' }) },
                label = { Text(label + (if (!cap.isNaN()) " (holds ${num(cap)} $unit)" else "")) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            if (v != null && !cap.isNaN() && v > cap * 1.05) Text("More than the tank holds", color = AjiriwaColors.Danger, fontSize = 12.sp)
            else if (v != null && !cap.isNaN() && cap > 0 && v >= cap) Text("Is the tank really full? Look inside before saving.",
                color = Color(0xFFB45309), fontSize = 12.sp)
        }
        field(if (one) "Water in the tank ($unit)" else "Storage / raw tank ($unit)", storage, lv.optDouble("storage_capacity")) { onChange(it, ready) }
        if (!one) field("Purified tank ($unit)", ready, lv.optDouble("ready_capacity")) { onChange(storage, it) }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { onOk(!ok) }) {
            Checkbox(checked = ok, onCheckedChange = onOk)
            Text("I looked at the tank${if (one) "" else "s"}: these are right", color = AjiriwaColors.TextPrimary, fontSize = 14.sp)
        }
    }
}

/** The meter's photo: take / retake, the picture, and what the camera read next to the reading set on the dials. */
@Composable
private fun MeterPhotoRow(m: JSONObject, shot: MeterShot?, reading: String?, required: Boolean, asked: Boolean, onTake: () -> Unit) {
    val design = m.optJSONObject("design")
    val seen = meterValue(shot?.read, design?.optInt("whole") ?: 0, design?.optInt("frac") ?: 0)
    val set = reading?.toBigDecimalOrNull()
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(AjiriwaColors.Surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (asked) Text("This reading does not add up. Look at the numbers again; if it is right, take a photo of the meter to save it.",
            color = AjiriwaColors.Danger, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (shot != null) coil.compose.AsyncImage(model = shot.crop ?: shot.photo, contentDescription = "Meter photo",
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(width = 120.dp, height = 72.dp).clip(RoundedCornerShape(10.dp)))
            Column(Modifier.weight(1f)) {
                Text(if (shot != null) "Meter photo taken" else if (required) "Meter photo (needed)" else "Meter photo",
                    color = if (shot == null && required) AjiriwaColors.Danger else AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                if (shot?.read != null) Text("Camera read: ${seen?.toPlainString() ?: shot.read}", color = AjiriwaColors.TextSecondary,
                    fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
            OutlinedButton(onClick = onTake) { Text(if (shot != null) "Retake" else "Take photo") }
        }
        if (seen != null && set != null && seen.compareTo(set) != 0) Text(
            "The camera read ${seen.toPlainString()} but the dials say ${set.toPlainString()}. Check every number.",
            color = Color(0xFFB45309), fontSize = 12.sp)
    }
}

/** The dials of one meter, plus what the reading means in litres. */
@Composable
private fun MeterCard(m: JSONObject, onReading: (String) -> Unit, notMoved: Boolean, onNotMoved: (Boolean) -> Unit,
                      start: Double? = null) {
    val unit = m.optString("meter_unit").takeIf { it.isNotBlank() && it != "null" } ?: "m3"
    val cubic = unit.lowercase() in listOf("m3", "m³")
    val dialCount = when {
        cubic -> 4
        !m.isNull("decimals") -> m.optInt("decimals").coerceIn(0, 4)
        else -> 0
    }
    val last = m.optDouble("last_reading").takeIf { !it.isNaN() }
    // no picture from the server (old answer kept offline): m3 = the standard 5 black + 4 red, litres = litre counter
    val design = m.optJSONObject("design") ?: JSONObject(
        if (cubic) """{"key":"drum_4","unit":"m3","whole":5,"frac":4,"whole_kind":"drum","frac_kind":"roller","body":"black",
            "frac_labels":["100 L","10 L","1 L","0.1 L"],"how":"Copy the numbers left to right: the 5 black ones are m3, then the 4 red ones."}"""
        else """{"key":"litre_counter","unit":"L","whole":6,"frac":1,"whole_kind":"roller","frac_kind":"roller","body":"plastic",
            "frac_labels":["0.1 L"],"how":"Read the total litres counter: black numbers are litres, the red one is 0.1 L."}""")
    if (design.length() > 0) { DesignMeterCard(m, design, last, onReading, notMoved, onNotMoved, start); return }
    val key = m.optString("item_id") + "|" + m.optString("last_reading") + "|" + start
    val lastBd = remember(key) { BigDecimal.valueOf(start ?: last ?: 0.0) }
    val drumCount = maxOf(4, lastBd.toBigInteger().toString().length)
    // one number for all the wheels (MeterWheels): turning carries, tapping a number sets that wheel only
    var digits by remember(key) { mutableStateOf(MeterWheels.digitsOf(lastBd, drumCount, dialCount)) }
    val reading = remember(digits) { MeterWheels.value(digits, drumCount) }
    LaunchedEffect(reading) { onReading(reading.toPlainString()) }
    val factor = m.optDouble("factor", 1.0)
    val litres = last?.let { (reading - BigDecimal.valueOf(it)).toDouble() * factor }
    val itemUnit = m.optString("unit").ifBlank { "L" }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AjiriwaColors.Surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(m.optString("name") + (m.optString("meter_number").takeIf { it.isNotBlank() && it != "null" }?.let { "  -  meter $it" } ?: ""),
            color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text("Make the picture look exactly like your meter.", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
        // the meter face: dark rim, white dial
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Color(0xFF111827)).padding(10.dp)
                .clip(RoundedCornerShape(22.dp)).background(Color(0xFFF8FAFC)).padding(vertical = 12.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { BoxWithConstraints(Modifier.fillMaxWidth()) {
            // sized from the width: two dials need 244dp at full size, a 320dp phone leaves ~224dp here
            val dialSize = minOf(116.dp, (maxWidth - 12.dp) / 2)
            val drumWidth = minOf(36.dp, (maxWidth - 40.dp) / drumCount.coerceAtLeast(1) - 4.dp).coerceAtLeast(22.dp)
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("1. Black numbers (whole m³)", color = Color(0xFF334155), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Row(Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFFCBD5E1)).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                (0 until drumCount).forEach { i ->
                    Drum(digits[i], drumWidth) { by -> digits = MeterWheels.step(digits, i, by) }
                }
                Text(" m³", color = Color(0xFF0F172A), fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            if (dialCount > 0) {
                Text("2. Red needles: tap the number each needle points at", color = Color(0xFF334155), fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                Text("Or turn a needle with your finger: past 9 the next dial moves on, like the real meter.",
                    color = Color(0xFF64748B), fontSize = 11.sp)
                val labels = listOf("x0.1  (100 L)", "x0.01  (10 L)", "x0.001  (1 L)", "x0.0001  (0.1 L)")
                (0 until dialCount).chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { k ->
                            Dial(digits[drumCount + k], if (cubic) labels[k] else "decimal ${k + 1}", dialSize,
                                onTurn = { by -> digits = MeterWheels.step(digits, drumCount + k, by) },
                            ) { v -> digits = MeterWheels.set(digits, drumCount + k, v) }
                        }
                    }
                }
            }
        } } }
        Text("Reading: ${reading.toPlainString()} $unit", color = AjiriwaColors.TextPrimary, fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold, fontSize = 16.sp)
        if (last == null) {
            Text("First reading for this meter: it is the starting point.", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
        } else {
            val lastAt = m.optString("last_at").takeIf { it.length >= 16 }?.take(16)?.replace('T', ' ') ?: ""
            Text("Last reading ${BigDecimal.valueOf(last).stripTrailingZeros().toPlainString()} $unit $lastAt",
                color = AjiriwaColors.TextMuted, fontSize = 12.sp)
            val l = litres ?: 0.0
            when {
                l < 0 -> Text("Lower than the last reading - check every number again.", color = AjiriwaColors.Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                l == 0.0 -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = notMoved, onCheckedChange = onNotMoved)
                    Text("The meter has not moved since the last reading", color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                }
                else -> Text("= ${"%,.1f".format(l)} $itemUnit since the last reading", color = Color(0xFF0369A1),
                    fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            OrdersHint(litres, m.optJSONObject("check"), itemUnit, unit)
        }
    }
}

@Composable
private fun Drum(d: Int, width: androidx.compose.ui.unit.Dp = 36.dp, face: DrumFace = DrumFace.BLACK, bump: (Int) -> Unit) {
    // roll it with a finger: up = the next number, one number per ~2/3 of the drum's height (carries like ▲ / ▼)
    val stepPx = with(LocalDensity.current) { (width * 8 / 9).toPx() }
    val spin = remember(stepPx) { MeterWheels.Spin(stepPx) }
    val bumpNow by rememberUpdatedState(bump)
    // the arrows are exactly as wide as the drum, so 9+ drums still fit a small phone (2026-12-07: the arrows
    // made every column ~30 dp and the 9th digit of the standard meter fell off the card)
    val arrow = (16 * (width.value / 36f).coerceIn(0.75f, 1f)).sp
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 1.dp)) {
        Text("▲", color = Color(0xFF475569), fontSize = arrow, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.width(width).clickable { bump(1) }.padding(vertical = 6.dp))
        Box(
            Modifier.width(width).height(width * 4 / 3).clip(RoundedCornerShape(4.dp))
                .background(face.brush)
                .pointerInput(stepPx) {
                    detectDragGestures(onDragStart = { spin.reset() }) { change, drag ->
                        change.consume()
                        spin.add(-drag.y).takeIf { it != 0 }?.let { bumpNow(it) }
                    }
                }
                .clickable { bump(1) },
            contentAlignment = Alignment.Center,
        ) { Text("$d", color = face.text, fontSize = (28 * width.value / 36).sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace) }
        Text("▼", color = Color(0xFF475569), fontSize = arrow, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.width(width).clickable { bump(-1) }.padding(vertical = 6.dp))
    }
}

/** One small red-needle dial, 0 at the top, numbers clockwise like the real meter. */
@Composable
private fun Dial(value: Int, label: String, size: androidx.compose.ui.unit.Dp = 116.dp, onTurn: (Int) -> Unit = {},
                 onPick: (Int) -> Unit) {
    val k = size.value / 116f   // everything inside scales with the dial
    val spin = remember { MeterWheels.Spin(36f) }
    val turnNow by rememberUpdatedState(onTurn)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size).clip(CircleShape).background(Color.White).border(2.dp, Color(0xFF94A3B8), CircleShape)
            // turn the needle round with a finger: every 36 degrees is one number, clockwise up, and a full turn
            // moves the next bigger wheel on by one (MeterWheels.step carries)
            .pointerInput(Unit) {
                var angle = 0f
                fun at(p: Offset) = MeterWheels.clockAngle(p.x - this.size.width / 2f, p.y - this.size.height / 2f)
                detectDragGestures(onDragStart = { p -> spin.reset(); angle = at(p) }) { change, _ ->
                    change.consume()
                    val now = at(change.position)
                    val steps = spin.add(MeterWheels.angleDelta(angle, now))
                    angle = now
                    if (steps != 0) turnNow(steps)
                }
            }) {
            Canvas(Modifier.fillMaxSize()) {
                val c = Offset(this.size.width / 2, this.size.height / 2)
                val a = (value / 10.0) * 2 * PI - PI / 2
                val len = this.size.minDimension * 0.27f
                drawLine(Color(0xFFDC2626), c, Offset(c.x + (cos(a) * len).toFloat(), c.y + (sin(a) * len).toFloat()),
                    strokeWidth = 9f, cap = StrokeCap.Round)
                drawCircle(Color(0xFFDC2626), radius = 11f, center = c)
            }
            (0..9).forEach { n ->
                val a = (n / 10.0) * 2 * PI - PI / 2
                val r = 41.0 * k
                val picked = n == value
                Box(
                    Modifier.align(Alignment.Center).offset((cos(a) * r).dp, (sin(a) * r).dp).size((26 * k).coerceAtLeast(22f).dp).clip(CircleShape)
                        .background(if (picked) Color(0xFFFEE2E2) else Color.Transparent)
                        .clickable { onPick(n) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("$n", color = if (picked) Color(0xFFB91C1C) else Color(0xFF0F172A),
                        fontWeight = if (picked) FontWeight.ExtraBold else FontWeight.Medium, fontSize = (14 * k).coerceAtLeast(11f).sp)
                }
            }
        }
        Text(label, color = Color(0xFFB91C1C), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            modifier = Modifier.padding(top = 2.dp).widthIn(max = size + 8.dp))
    }
}


/** Colours of one number wheel: black drum, red roller, or a digit on a grey LCD screen. */
internal enum class DrumFace(val brush: Brush, val text: Color) {
    BLACK(Brush.verticalGradient(listOf(Color.Black, Color(0xFF262626), Color.Black)), Color.White),
    RED(Brush.verticalGradient(listOf(Color(0xFF7F1D1D), Color(0xFFC81E1E), Color(0xFF7F1D1D))), Color.White),
    LCD(Brush.verticalGradient(listOf(Color(0xFFB7C4A1), Color(0xFFB7C4A1))), Color(0xFF111827)),
}

/**
 * What the orders paid / delivered / packed since the last reading say (server meter_check.limits, owner
 * 2026-12-07): a suggested range for the reading, and a warning when the litres are further than the margin (litres,
 * not a percentage) from what the orders took - the server holds such a reading once.
 */
@Composable
private fun OrdersHint(litres: Double?, check: JSONObject?, unit: String, meterUnit: String) {
    if (check == null || !check.has("orders_litres")) return
    val sold = check.optDouble("orders_litres", Double.NaN)
    val margin = check.optDouble("margin_litres", Double.NaN)
    if (sold.isNaN() || margin.isNaN()) return
    val lo = check.optDouble("expected_min", Double.NaN)
    val hi = check.optDouble("expected_max", Double.NaN)
    val range = if (!lo.isNaN() && !hi.isNaN())
        " The reading should be about ${BigDecimal.valueOf(lo).stripTrailingZeros().toPlainString()} to " +
            "${BigDecimal.valueOf(hi).stripTrailingZeros().toPlainString()} $meterUnit." else ""
    Text("Orders since the last reading took about ${"%,.0f".format(sold)} $unit (allowed difference ${"%,.0f".format(margin)} $unit).$range",
        color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
    val l = litres ?: return
    if (l <= 0) return
    val diff = l - sold
    if (kotlin.math.abs(diff) > margin) {
        Text(
            if (diff > 0) "This reading is ${"%,.0f".format(diff)} $unit MORE than the orders took. Check every number again" +
                " - a red dial read one place off is the usual mistake. If it is right, save it twice."
            else "This reading is ${"%,.0f".format(-diff)} $unit LESS than the orders took. Check the numbers - or water left" +
                " without passing the meter. If it is right, save it twice.",
            color = Color(0xFFB45309), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    } else {
        Text("Fits the orders.", color = Color(0xFF15803D), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Why the litres look impossible (same rule as the server's meter_check.implausible), else null. */
private fun impossibleReason(litres: Double, lastAt: String?, check: JSONObject?): String? {
    if (check == null) return null
    val min = check.optDouble("min_allowed", 500.0)
    if (litres <= min) return null
    val at = isoMillis(lastAt) ?: return null
    val hours = maxOf((System.currentTimeMillis() - at) / 3_600_000.0, 0.25)
    val mph = check.optDouble("max_per_hour", 3000.0)
    if (mph > 0 && litres / hours > mph) return "That is ${"%,.0f".format(litres / hours)} L an hour - more than the pump can give."
    val typical = check.optDouble("typical_day").takeIf { !it.isNaN() && it > 0 } ?: return null
    val allowed = maxOf(min, check.optDouble("jump_factor", 3.0) * typical * maxOf(1.0, hours / 24))
    return if (litres > allowed) "This shop usually uses about ${"%,.0f".format(typical)} L a day." else null
}

/**
 * The meter drawn like the design the owner picked (server meter_designs.spec): black drums / rollers for the whole
 * units, then red dials, red rollers or digits on a screen. Same wheels (MeterWheels) as the old dial screen.
 */
@Composable
private fun DesignMeterCard(m: JSONObject, d: JSONObject, last: Double?, onReading: (String) -> Unit,
                            notMoved: Boolean, onNotMoved: (Boolean) -> Unit, start: Double? = null) {
    val whole = d.optInt("whole", 5)
    val frac = d.optInt("frac", 0)
    val fracKind = d.optString("frac_kind")
    val lcd = d.optString("body") == "lcd"
    val unit = d.optString("unit", "m3")
    val unitLabel = if (unit == "m3") "m³" else "L"
    val labels = d.optJSONArray("frac_labels")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
    val key = m.optString("item_id") + "|" + m.optString("last_reading") + "|" + d.optString("key") + "|" + start
    val lastBd = remember(key) { BigDecimal.valueOf(start ?: last ?: 0.0) }
    var digits by remember(key) { mutableStateOf(MeterWheels.digitsOf(lastBd, whole, frac)) }
    val reading = remember(digits) { MeterWheels.value(digits, whole) }
    LaunchedEffect(reading) { onReading(reading.toPlainString()) }
    val litres = last?.let { (reading - BigDecimal.valueOf(it)).toDouble() * m.optDouble("factor", 1.0) }
    val itemUnit = m.optString("unit").ifBlank { "L" }
    val rim = when (d.optString("body")) {
        "brass" -> Color(0xFF8A6423); "blue" -> Color(0xFF1E3A8A); "black" -> Color(0xFF111827); else -> Color(0xFF334155)
    }
    val inWindow = if (fracKind == "dial") whole else whole + frac

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AjiriwaColors.Surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(m.optString("name") + (m.optString("meter_number").takeIf { it.isNotBlank() && it != "null" }?.let { "  -  meter $it" } ?: ""),
            color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text(d.optString("how"), color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(if (fracKind == "dial") 120.dp else 28.dp)).background(rim).padding(10.dp)
                .clip(RoundedCornerShape(if (fracKind == "dial") 110.dp else 22.dp))
                .background(if (lcd) Color(0xFFE5E7EB) else Color(0xFFF8FAFC)).padding(vertical = 16.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { BoxWithConstraints(Modifier.fillMaxWidth()) {
            // every digit must be visible: the drums share the width (2 dp gap each, row padding, LCD dot + unit)
            val extra = 12.dp + if (lcd) 44.dp else 0.dp
            val drumWidth = minOf(40.dp, (maxWidth - extra) / inWindow.coerceAtLeast(1) - 2.dp).coerceAtLeast(18.dp)
            val dialSize = minOf(116.dp, (maxWidth - 12.dp) / 2)
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (lcd) "TOTAL" else if (unit == "L") "LITRES" else "m³", color = Color(0xFF475569), fontSize = 12.sp,
                    fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()).clip(RoundedCornerShape(6.dp)).background(if (lcd) Color(0xFFB7C4A1) else Color(0xFFCBD5E1))
                    .then(if (lcd) Modifier.border(3.dp, Color(0xFF4B5563), RoundedCornerShape(6.dp)) else Modifier)
                    .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    (0 until inWindow).forEach { i ->
                        if (lcd && i == whole) Text(".", color = Color(0xFF111827), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        val face = when { lcd -> DrumFace.LCD; i >= whole -> DrumFace.RED; else -> DrumFace.BLACK }
                        Drum(digits[i], drumWidth, face) { by -> digits = MeterWheels.step(digits, i, by) }
                    }
                    if (lcd) Text(" $unitLabel", color = Color(0xFF0F172A), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
                if (fracKind != "dial" && frac > 0 && labels.isNotEmpty()) Text(
                    (if (lcd) "after the dot: " else "red: ") + labels.joinToString(" · "),
                    color = if (lcd) Color(0xFF334155) else Color(0xFFB91C1C), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                if (fracKind == "dial") {
                    Text("Red needles: tap the number each needle has just passed", color = Color(0xFF334155), fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                    (0 until frac).chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            row.forEach { k ->
                                Dial(digits[whole + k], labels.getOrElse(k) { "decimal ${k + 1}" }, dialSize,
                                    onTurn = { by -> digits = MeterWheels.step(digits, whole + k, by) },
                                ) { v -> digits = MeterWheels.set(digits, whole + k, v) }
                            }
                        }
                    }
                }
            }
        } }
        Text("Tap ▲ / ▼ (or roll a number with your finger) until the picture matches the meter.",
            color = AjiriwaColors.TextMuted, fontSize = 12.sp)
        Text("Reading: ${reading.toPlainString()} $unitLabel", color = AjiriwaColors.TextPrimary, fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold, fontSize = 16.sp)
        if (last == null) {
            Text("First reading for this meter: it is the starting point.", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
        } else {
            val lastAt = m.optString("last_at").takeIf { it.length >= 16 }?.take(16)?.replace('T', ' ') ?: ""
            Text("Last reading ${BigDecimal.valueOf(last).stripTrailingZeros().toPlainString()} $unitLabel $lastAt",
                color = AjiriwaColors.TextMuted, fontSize = 12.sp)
            val l = litres ?: 0.0
            when {
                l < 0 -> Text("Lower than the last reading - check every number again.", color = AjiriwaColors.Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                l == 0.0 -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = notMoved, onCheckedChange = onNotMoved)
                    Text("The meter has not moved since the last reading", color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                }
                else -> {
                    Text("= ${"%,.1f".format(l)} $itemUnit since the last reading", color = Color(0xFF0369A1),
                        fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    impossibleReason(l, m.optString("last_at"), m.optJSONObject("check"))?.let { why ->
                        Text("${"%,.0f".format(l)} $itemUnit looks too much. $why Check every number again" +
                            (if (fracKind == "dial") " - each red dial is ten times smaller than the one before" else "") +
                            ". If it is right, save it and tap \"the reading is right\".",
                            color = Color(0xFFB45309), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            OrdersHint(litres, m.optJSONObject("check"), itemUnit, unitLabel)
        }
    }
}

/**
 * The meter form of the day, kept outside the composition, and a scope that outlives it (2026-12-13 Aurora: the gate
 * redrew while the AI read the photo - "The coroutine scope left the composition" - and the read was lost; the
 * attendant had to take the photo again). A new day starts an empty form.
 */
internal object MeterForm {
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
    private var day: String? = null
    val readings = mutableStateMapOf<String, String>()
    val notMoved = mutableStateMapOf<String, Boolean>()
    val shots = mutableStateMapOf<String, MeterShot>()
    val aiReads = mutableStateMapOf<String, JSONObject>()
    val aiBusy = mutableStateOf<String?>(null)

    fun forDay(d: String) {
        if (d == day) return
        day = d
        readings.clear(); notMoved.clear(); shots.clear(); aiReads.clear(); aiBusy.value = null
    }

    /** After a successful save: the next opening starts clean. */
    fun clear() { readings.clear(); notMoved.clear(); shots.clear(); aiReads.clear(); aiBusy.value = null; day = null }
}
