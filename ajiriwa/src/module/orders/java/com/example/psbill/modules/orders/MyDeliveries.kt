package com.example.psbill.modules.orders

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.core.ModuleContext
import com.example.psbill.ui.screens.OnMyWayButton
import com.example.psbill.ui.screens.sendOnMyWay
import com.example.psbill.ui.theme.AjiriwaColors
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

// java.util on purpose: the java-time API needs Android 8+ and the app runs from Android 5
private val EAT: TimeZone = TimeZone.getTimeZone("Africa/Nairobi")
private fun fmtIn(p: String) = SimpleDateFormat(p, Locale.ENGLISH).apply { timeZone = EAT }
private fun todayIso(): String = fmtIn("yyyy-MM-dd").format(Calendar.getInstance(EAT).time)
private fun shiftIso(iso: String, days: Int): String {
    val f = fmtIn("yyyy-MM-dd")
    val c = Calendar.getInstance(EAT).apply { time = f.parse(iso)!!; add(Calendar.DAY_OF_YEAR, days) }
    return f.format(c.time)
}
private fun clock(at: String): String = runCatching {
    // "2026-11-26T08:00:00.123456+00:00" -> 11:00 Nairobi
    val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    fmtIn("HH:mm").format(utc.parse(at.take(19))!!)
}.getOrDefault("")

/** What this login delivered on a day (server: water-board my-deliveries; stamped on delivery and cash sales). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MyDeliveries(ctx: ModuleContext) {
    var day by remember { mutableStateOf(todayIso()) }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(setOf<String>()) }
    val context = LocalContext.current
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(day, ctx.partnerId, reload) {
        loading = true
        runCatching {
            withContext(Dispatchers.IO) {
                val req = Request.Builder().url("${ctx.baseUrl}/api/v1/water-board/${ctx.partnerId}/my-deliveries?date=$day")
                    .headers(ctx.headers()).build()
                com.example.psbill.core.ActivityLog.client.newCall(req).execute().use { r ->
                    val b = JSONObject(r.body?.string().orEmpty().ifBlank { "{}" })
                    if (!r.isSuccessful) throw java.io.IOException(b.optString("error").ifBlank { "Could not load (${r.code})" })
                    b
                }
            }
        }.onSuccess { data = it; error = null }.onFailure { error = it.message }
        loading = false
    }
    fun kes(v: Double) = "KES " + "%,.0f".format(v)
    val orders = data?.optJSONArray("orders").let { a -> if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) } }
    // today's open orders of this login: "On my way" sends the customer one SMS with the tracking link
    val open = data?.optJSONArray("open").let { a -> if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) } }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { day = shiftIso(day, -1) }) { Text("◀") }
                Text(
                    if (day == todayIso()) "Today" else fmtIn("EEE d MMM").format(fmtIn("yyyy-MM-dd").parse(day)!!),
                    fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f), color = AjiriwaColors.TextPrimary,
                )
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                TextButton(onClick = { day = shiftIso(day, 1) }, enabled = day < todayIso()) { Text("▶") }
            }
        }
        error?.let { item { Text(it, color = AjiriwaColors.Danger) } }
        data?.let { d ->
            item {
                // wraps onto two lines on narrow phones instead of squeezing
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stat("Delivered", d.optInt("count").toString())
                    Stat("Worth", kes(d.optDouble("amount", 0.0)))
                    Stat("Cash", kes(d.optDouble("cash", 0.0)))
                    Stat("Not paid", kes(d.optDouble("unpaid", 0.0)), warn = d.optDouble("unpaid", 0.0) > 0)
                    if (d.optDouble("rider_pay", 0.0) > 0) Stat("Rider pay", kes(d.optDouble("rider_pay", 0.0)))
                }
            }
            if (open.isNotEmpty()) item {
                Text("To deliver", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary)
            }
        }
        items(open, key = { "open-" + it.optString("id") }) { o ->
            val id = o.optString("id")
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.Surface).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(o.optString("customer"), fontWeight = FontWeight.SemiBold, color = AjiriwaColors.TextPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(kes(o.optDouble("amount", 0.0)), fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary)
                }
                val what = o.optJSONArray("items").let { a ->
                    if (a == null) "" else (0 until a.length()).joinToString(", ") { i -> a.getJSONObject(i).let { "${it.opt("quantity") ?: 1} x ${it.optString("name")}" } }
                }
                if (what.isNotBlank()) Text(what, fontSize = 12.sp, color = AjiriwaColors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                var mapOpen by remember(id) { mutableStateOf(false) }
                if (com.example.psbill.core.AppFeatures.now.location) TextButton(onClick = { mapOpen = !mapOpen }, contentPadding = PaddingValues(0.dp)) {
                    Text(if (mapOpen) "Hide map" else "Track on the map", fontSize = 12.sp)
                }
                if (mapOpen) com.example.psbill.ui.screens.OrderTrackingMap(ctx.baseUrl, { ctx.headers() }, id, height = 220)
                OnMyWayButton(
                    o.optString("on_my_way_at").takeIf { it.isNotBlank() && it != "null" }, id in busy,
                    onClick = {
                        busy = busy + id
                        sendOnMyWay(context, ctx.baseUrl, ctx.headers(), ctx.partnerId, id) { ok, _, msg ->
                            busy = busy - id
                            if (ok) reload++
                            scope.launch { snack.showSnackbar(msg) }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        data?.let { d ->
            if (orders.isEmpty()) item { Text("Nothing delivered by you on this day.", color = AjiriwaColors.TextSecondary) }
        }
        items(orders, key = { it.optString("id") }) { o ->
            val at = clock(o.optString("at"))
            val what = o.optJSONArray("items").let { a ->
                if (a == null) "" else (0 until a.length()).joinToString(", ") { i -> a.getJSONObject(i).let { "${it.opt("quantity") ?: 1} x ${it.optString("name")}" } }
            }
            val paid = o.optBoolean("paid")
            var mapOpen by remember(o.optString("id")) { mutableStateOf(false) }
            var riderOpen by remember(o.optString("id")) { mutableStateOf(false) }
            val rider = o.optJSONObject("rider_pay")
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.Surface).clickable { mapOpen = !mapOpen }) {
            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("$at  ${o.optString("customer")}", fontWeight = FontWeight.SemiBold, color = AjiriwaColors.TextPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (what.isNotBlank()) Text(what, fontSize = 12.sp, color = AjiriwaColors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(kes(o.optDouble("amount", 0.0)), fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary)
                    Text(if (o.optBoolean("cash")) "Cash" else if (paid) "Paid" else "Not paid", fontSize = 12.sp,
                        color = if (paid) AjiriwaColors.Success else AjiriwaColors.Warning)
                }
            }
            // pay for delivery: what the rider was paid (saved as an expense for the order)
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(rider?.let { "Rider paid " + kes(it.optDouble("amount", 0.0)) } ?: "No rider pay recorded",
                    fontSize = 12.sp, color = AjiriwaColors.TextMuted, modifier = Modifier.weight(1f))
                TextButton(onClick = { riderOpen = true }, contentPadding = PaddingValues(0.dp)) {
                    Text(if (rider == null) "Record rider pay" else "Change", fontSize = 12.sp)
                }
            }
            if (riderOpen) com.example.psbill.ui.screens.OrderManageDialog(ctx.baseUrl, { ctx.headers() }, o,
                onClose = { riderOpen = false }, onChanged = { reload++ }, startTab = 4)
            // tap a delivery: only its own route on the map
            if (mapOpen && com.example.psbill.core.AppFeatures.now.location) com.example.psbill.ui.screens.OrderTrackingMap(ctx.baseUrl, { ctx.headers() }, o.optString("id"),
                Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), height = 200)
            }
        }
    }
    SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }
}

@Composable
private fun Stat(label: String, value: String, warn: Boolean = false) {
    Column(Modifier.clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.Surface).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, fontSize = 11.sp, color = AjiriwaColors.TextMuted)
        Text(value, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = if (warn) AjiriwaColors.Warning else AjiriwaColors.TextPrimary)
    }
}
