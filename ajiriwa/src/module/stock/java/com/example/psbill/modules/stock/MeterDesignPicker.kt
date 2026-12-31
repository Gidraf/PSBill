package com.example.psbill.modules.stock

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.core.ActivityLog
import com.example.psbill.core.ModuleContext
import com.example.psbill.ui.theme.AjiriwaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private suspend fun designCall(ctx: ModuleContext, req: Request.Builder): JSONObject = withContext(Dispatchers.IO) {
    ActivityLog.client.newCall(req.headers(ctx.headers()).build()).execute().use { r ->
        val body = runCatching { JSONObject(r.body?.string().orEmpty().ifBlank { "{}" }) }.getOrElse { JSONObject() }
        if (!r.isSuccessful) throw IOException(body.optString("error").ifBlank { "Something went wrong. Please try again." })
        body
    }
}

/** "m3" or "L": what a meter counts in, however the server wrote it. */
internal fun meterUnitOf(unit: String?): String =
    if (unit?.trim()?.lowercase() in setOf("m3", "m\u00b3")) "m3" else "L"

/** True when picking a design in [designUnit] would change what an already read meter counts in: the next reading
 *  could then not be compared with the last one, so the owner is asked first. */
internal fun changesMeterUnit(item: JSONObject, designUnit: String?): Boolean =
    !item.isNull("last_meter_reading") && meterUnitOf(item.optString("meter_unit")) != meterUnitOf(designUnit)

/**
 * "Which meter do you have?" (owner only, Tanks -> Meter picture): every design from GET /api/v1/stock/meter-designs
 * drawn with sample numbers. Picking one saves `meter_design` on the item; the server then sets the meter's unit,
 * decimals and rollover from it, and the reading screen is drawn like that meter.
 */
@Composable
internal fun MeterDesignPicker(ctx: ModuleContext, item: JSONObject, onPicked: (String) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val itemId = item.getString("id")
    val current = item.optString("meter_design").takeIf { it.isNotBlank() && it != "null" }
    var designs by remember(itemId) { mutableStateOf<List<JSONObject>?>(null) }
    var loadFailed by remember(itemId) { mutableStateOf(false) }
    var saving by remember(itemId) { mutableStateOf<String?>(null) }
    var error by remember(itemId) { mutableStateOf<String?>(null) }
    var confirm by remember(itemId) { mutableStateOf<JSONObject?>(null) }
    var attempt by remember(itemId) { mutableIntStateOf(0) }

    LaunchedEffect(itemId, attempt) {
        loadFailed = false
        val unit = item.optString("unit").takeIf { it.isNotBlank() && it != "null" } ?: "L"
        runCatching {
            designCall(ctx, Request.Builder().url("${ctx.baseUrl}/api/v1/stock/meter-designs?unit=" + java.net.URLEncoder.encode(unit, "UTF-8")))
        }.onSuccess { r ->
            val a = r.optJSONArray("designs")
            designs = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.filter { it.optString("key").isNotBlank() }
        }.onFailure { loadFailed = true }
    }

    fun save(d: JSONObject) {
        if (saving != null) return
        saving = d.getString("key")
        error = null
        scope.launch {
            runCatching {
                designCall(ctx, Request.Builder().url("${ctx.baseUrl}/api/v1/stock/${ctx.partnerId}/items/$itemId")
                    .put(JSONObject().put("meter_design", d.getString("key")).toString().toRequestBody("application/json; charset=utf-8".toMediaType())))
            }.onSuccess { onPicked(d.optString("name")) }
                .onFailure { error = it.message?.takeIf { m -> m.isNotBlank() } ?: "Could not save. Check the internet and try again." }
            saving = null
        }
    }

    Column(Modifier.fillMaxSize().background(AjiriwaColors.Canvas)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Which meter do you have?", Modifier.weight(1f), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            TextButton(onClick = onClose, enabled = saving == null) { Text("Close") }
        }
        Text("Tap the picture that looks like your meter. The reading screen will then look just like it.",
            Modifier.padding(horizontal = 16.dp), color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
        error?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = AjiriwaColors.Danger, fontSize = 13.sp) }
        val list = designs
        when {
            loadFailed -> Column(Modifier.padding(16.dp)) {
                Text("Could not load the meter pictures. Check the internet.", color = AjiriwaColors.Danger, fontSize = 14.sp)
                TextButton(onClick = { attempt++ }) { Text("Try again") }
            }
            list == null -> CircularProgressIndicator(Modifier.padding(32.dp).size(28.dp).align(Alignment.CenterHorizontally))
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(list, key = { it.getString("key") }) { d ->
                    val key = d.getString("key")
                    val picked = key == current
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(AjiriwaColors.Surface)
                            .border(2.dp, if (picked || saving == key) AjiriwaColors.Primary else AjiriwaColors.Border, RoundedCornerShape(14.dp))
                            .clickable(enabled = saving == null) {
                                when {
                                    picked -> onClose()
                                    changesMeterUnit(item, d.optString("unit")) -> confirm = d
                                    else -> save(d)
                                }
                            }.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MeterDesignPicture(d)
                        Text(d.optString("name"), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        d.optString("seen").takeIf { it.isNotBlank() && it != "null" }?.let { Text(it, color = AjiriwaColors.TextSecondary, fontSize = 12.sp) }
                        if (saving == key) Text("Saving...", color = AjiriwaColors.Primary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        else if (picked) Text("Your meter now", color = AjiriwaColors.Primary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    confirm?.let { d ->
        fun words(u: String) = if (u == "m3") "cubic metres (m\u00b3)" else "litres"
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("This meter counts in ${words(meterUnitOf(d.optString("unit")))}") },
            text = {
                Text("Your readings so far are in ${words(meterUnitOf(item.optString("meter_unit")))}. If you change it, the next reading cannot be " +
                    "compared with the last one. Change it only if this really is your meter, then use \"Start fresh\" on the tank.")
            },
            confirmButton = { TextButton(onClick = { confirm = null; save(d) }) { Text("Yes, change it") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

/** A small, still picture of one meter design with sample numbers (the same colours as the reading screen). */
@Composable
private fun MeterDesignPicture(d: JSONObject) {
    val whole = d.optInt("whole", 5).coerceIn(1, 8)
    val frac = d.optInt("frac", 0).coerceIn(0, 4)
    val dials = d.optString("frac_kind") == "dial"
    val lcd = d.optString("body") == "lcd"
    val digits = ("1234".padStart(whole, '0').takeLast(whole) + "5678".take(frac)).map { it - '0' }
    val rim = when (d.optString("body")) {
        "brass" -> Color(0xFF8A6423); "blue" -> Color(0xFF1E3A8A); "black" -> Color(0xFF111827); else -> Color(0xFF334155)
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(rim).padding(6.dp)
            .clip(RoundedCornerShape(14.dp)).background(if (lcd) Color(0xFFE5E7EB) else Color(0xFFF8FAFC)).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.clip(RoundedCornerShape(4.dp)).background(if (lcd) Color(0xFFB7C4A1) else Color(0xFFCBD5E1)).padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            (0 until if (dials) whole else whole + frac).forEach { i ->
                if (lcd && i == whole) Text(".", color = Color(0xFF111827), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                val face = when { lcd -> DrumFace.LCD; i >= whole -> DrumFace.RED; else -> DrumFace.BLACK }
                Box(Modifier.width(20.dp).height(28.dp).clip(RoundedCornerShape(3.dp)).background(face.brush), contentAlignment = Alignment.Center) {
                    Text("${digits[i]}", color = face.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
            }
            Text(if (meterUnitOf(d.optString("unit")) == "m3") " m\u00b3 " else " L ", color = Color(0xFF0F172A), fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
        if (dials && frac > 0) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            (0 until frac).forEach { k -> SampleDial(digits[whole + k]) }
        }
    }
}

@Composable
private fun SampleDial(value: Int) = Canvas(Modifier.size(44.dp).clip(CircleShape).background(Color.White).border(2.dp, Color(0xFF94A3B8), CircleShape)) {
    val c = Offset(size.width / 2, size.height / 2)
    fun at(n: Int, r: Float) = ((n / 10.0) * 2 * PI - PI / 2).let { a -> Offset(c.x + (cos(a) * r).toFloat(), c.y + (sin(a) * r).toFloat()) }
    (0..9).forEach { drawLine(Color(0xFF475569), at(it, size.minDimension * 0.36f), at(it, size.minDimension * 0.43f), strokeWidth = 2.dp.toPx()) }
    drawLine(Color(0xFFDC2626), c, at(value, size.minDimension * 0.30f), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
    drawCircle(Color(0xFFDC2626), radius = 3.dp.toPx(), center = c)
}
