package com.example.psbill.modules.stock

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.psbill.ui.theme.AjiriwaColors
import org.json.JSONArray
import org.json.JSONObject

private fun n(v: Double): String = when {
    v.isNaN() -> "0"
    v % 1.0 == 0.0 -> "%,.0f".format(v)
    else -> "%,.1f".format(v)
}

private fun JSONObject.d(k: String): Double = optDouble(k).let { if (it.isNaN()) 0.0 else it }

private fun list(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }

private fun dayLabel(day: String): String = runCatching {
    val d = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(day)!!
    java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.US).format(d)
}.getOrDefault(day)

/**
 * Daily flow (owner 2026-12-12, server meter_flow.day_report, GET /stock/<pid>/flow/days): per Nairobi day every item
 * that moved, in the order of the day - start, restocked, packed here (made from parts) / bought ready-made, into packs,
 * sold, thrown / washed, counts, end. Water: what the meter counted vs the litres the orders took. Money only for the
 * owner (with_money); attendants see the counts.
 */
@Composable
internal fun DayFlowDialog(api: StockCalls, onDismiss: () -> Unit) {
    var days by remember { mutableIntStateOf(7) }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(days) {
        loading = true
        runCatching { api.get("/flow/days?days=$days") }
            .onSuccess { data = it; error = null }
            .onFailure { error = it.message ?: "Could not load the daily flow" }
        loading = false
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = AjiriwaColors.Canvas) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Daily flow", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = AjiriwaColors.TextPrimary, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
                Text(
                    "Each day: what was in stock, what came in, what was packed, sold or thrown, and what was left.",
                    color = AjiriwaColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp),
                )
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(7, 14, 30).forEach { d -> FilterChip(selected = days == d, onClick = { days = d }, label = { Text("$d days") }) }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = AjiriwaColors.Primary)
                error?.let { Text(it, color = AjiriwaColors.Danger, modifier = Modifier.padding(16.dp)) }
                val r = data
                val rows = list(r?.optJSONArray("days"))
                val water = r?.optJSONObject("water")
                val withMoney = r?.optBoolean("with_money") == true
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (rows.isEmpty() && !loading && error == null) item {
                        Text("No stock moved in these days.", color = AjiriwaColors.TextSecondary)
                    }
                    items(rows, key = { it.optString("day") }) { day -> DayCard(day, water, withMoney) }
                }
            }
        }
    }
}

@Composable
private fun DayCard(day: JSONObject, waterItem: JSONObject?, withMoney: Boolean) {
    val all = list(day.optJSONArray("items"))
    val waterId = waterItem?.optString("id")
    val moved = all.filter { it.optInt("movements") > 0 || it.optString("item_id") == waterId }
        .sortedBy { if (it.optString("kind") == "water") 0 else 1 }
    val still = all.size - moved.size
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(AjiriwaColors.Surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(dayLabel(day.optString("day")), fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary, fontSize = 16.sp)
        day.optJSONObject("water")?.let { WaterBox(it, waterItem?.optString("unit").orEmpty().ifBlank { "L" }) }
        if (withMoney) day.optJSONObject("money")?.let { MoneyBox(it) }
        if (moved.isEmpty()) Text("Nothing moved.", color = AjiriwaColors.TextMuted, fontSize = 13.sp)
        moved.forEach { ItemFlow(it) }
        if (still > 0) Text("$still more item${if (still == 1) "" else "s"} in stock did not move.", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
    }
}

@Composable
private fun line(label: String, value: String, color: Color = AjiriwaColors.TextPrimary, bold: Boolean = false) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = AjiriwaColors.TextMuted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, color = color, fontSize = 13.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
    }
}

@Composable
private fun ItemFlow(it: JSONObject) {
    val u = it.optString("unit")
    val kind = when (it.optString("kind")) { "packed" -> " · packed"; "supplies" -> " · supplies"; else -> "" }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AjiriwaColors.SurfaceAlt).padding(10.dp)) {
        Text(it.optString("name") + kind, fontWeight = FontWeight.SemiBold, color = AjiriwaColors.TextPrimary, fontSize = 14.sp)
        line("Start", "${n(it.d("opening"))} $u")
        listOf(
            "+ Restocked" to it.d("restocked"),
            "+ Packed here" to it.d("packed_here"),
            "+ Bought ready-made" to it.d("restocked_ready"),
            "- Into packs" to -it.d("into_packs"),
            "- Sold" to -it.d("sold"),
            "- Thrown / washed" to -it.d("thrown"),
        ).forEach { (label, v) -> if (v != 0.0) line(label, "${if (v > 0) "+" else "-"}${n(kotlin.math.abs(v))} $u", if (v > 0) AjiriwaColors.Success else AjiriwaColors.TextPrimary) }
        val c = it.d("counts")
        if (c != 0.0) line("± Counts", "${if (c > 0) "+" else "-"}${n(kotlin.math.abs(c))} $u", AjiriwaColors.Warning)
        line("End", "${n(it.d("closing"))} $u", AjiriwaColors.Primary, bold = true)
    }
}

@Composable
private fun WaterBox(w: JSONObject, u: String) {
    val metered = w.d("metered")
    val gap = w.d("gap")
    val ok = kotlin.math.abs(gap) <= maxOf(20.0, metered * 0.03)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AjiriwaColors.PrimaryContainer).padding(10.dp)) {
        Text("Water", fontWeight = FontWeight.SemiBold, color = AjiriwaColors.OnPrimaryContainer, fontSize = 14.sp)
        line("Meter counted" + if (w.optBoolean("estimated")) " (shared by time)" else "", "${n(metered)} $u")
        line("Orders took", "${n(w.d("sold"))} $u")
        if (w.d("packed") != 0.0) line("Packed", "${n(w.d("packed"))} $u")
        if (w.d("thrown") != 0.0) line("Thrown / washed", "${n(w.d("thrown"))} $u")
        line("Gap", "${if (gap > 0) "+" else ""}${n(gap)} $u", if (ok) AjiriwaColors.Success else AjiriwaColors.Danger, bold = true)
        val readings = w.optInt("readings")
        Text(
            if (readings == 0) "No meter reading that day." else "$readings reading${if (readings == 1) "" else "s"} that day.",
            color = AjiriwaColors.TextMuted, fontSize = 12.sp,
        )
        if (!w.isNull("value") && w.d("value") != 0.0) Text("Meter worth about KES ${n(w.d("value"))}", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
    }
}

@Composable
private fun MoneyBox(m: JSONObject) {
    val gap = m.d("gap")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AjiriwaColors.SurfaceAlt).padding(10.dp)) {
        Text("Money", fontWeight = FontWeight.SemiBold, color = AjiriwaColors.TextPrimary, fontSize = 14.sp)
        if (m.d("mpesa_total") != 0.0) line("M-Pesa", "KES ${n(m.d("mpesa_total"))}")
        if (m.d("bank_total") != 0.0) line("Bank", "KES ${n(m.d("bank_total"))}")
        if (m.d("cash_total") != 0.0) line("Cash", "KES ${n(m.d("cash_total"))}")
        line("Money in", "KES ${n(m.d("money_in"))}", bold = true)
        line("Orders made", "KES ${n(m.d("orders_total"))}")
        line("Difference", "${if (gap > 0) "+" else ""}KES ${n(gap)}", if (gap < 0) AjiriwaColors.Danger else AjiriwaColors.Success, bold = true)
    }
}
