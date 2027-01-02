package com.example.psbill.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Space
import com.example.psbill.ui.theme.Radius
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The web's water board tabs on the phone (GET /api/v1/water-board/<pid>[?date=]): who is due today and
 * marking them, the route walked, sales, the week ahead, what the model learned, calls by hour, meter
 * readings and my deliveries. Attendants get the same tabs as on the web (no Predictions / Meter readings).
 */
@Composable
fun BoardScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    var tab by rememberSaveable { mutableStateOf("customers") }
    var date by rememberSaveable { mutableStateOf(Fmt.today()) }
    val past = date != Fmt.today()
    val tabs = buildList {
        add("customers" to "Customers"); add("mine" to "My deliveries")
        if (com.example.psbill.core.AppFeatures.now.location) add("routes" to "Routes")
        if (!past) { add("sales" to "Sales"); add("week" to "Week") }
        if (com.example.psbill.core.AppFeatures.now.contacts) add("calls" to "Calls")
        if (ctx.isOwner) { add("model" to "Predictions"); add("meters" to "Meter readings") }
    }
    if (tabs.none { it.first == tab }) tab = "customers"
    val board = rememberResource(api, "/api/v1/water-board/${ctx.partnerId}" + if (past) "?date=$date" else "")
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.sm), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { date = Fmt.shiftDay(date, -1) }) { Icon(Icons.Filled.ChevronLeft, "Day before", tint = AjiriwaColors.TextSecondary) }
            Text(if (past) Fmt.day(date) else "Today · ${Fmt.day(date)}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                color = AjiriwaColors.TextPrimary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            IconButton(onClick = { date = Fmt.shiftDay(date, 1) }, enabled = past) {
                Icon(Icons.Filled.ChevronRight, "Next day", tint = if (past) AjiriwaColors.TextSecondary else AjiriwaColors.BorderVariant)
            }
        }
        ChipTabs(tabs, tab, { tab = it })
        Box(Modifier.weight(1f)) {
            when (tab) {
                "customers" -> DueTab(ctx, api, board)
                "mine" -> MyDeliveriesTab(api, date)
                "routes" -> RoutesTab(board)
                "sales" -> SalesTab(ctx, board)
                "week" -> WeekTab(api)
                "calls" -> CallsTab(board)
                "model" -> ModelTab(api, board)
                "meters" -> MeterReadingsScreen(ctx)
            }
        }
    }
}

private fun chanceTone(p: JSONObject) = when {
    p.b("confirmed") || p.b("bought_today") -> AjiriwaColors.Success
    (p.d("chance") ?: 0.0) >= 60 -> AjiriwaColors.Primary
    (p.d("chance") ?: 0.0) >= 30 -> AjiriwaColors.Warning
    else -> AjiriwaColors.TextMuted
}

@Composable
private fun DueTab(ctx: ModuleContext, api: Api, board: Resource) {
    var list by rememberSaveable { mutableStateOf("due") }
    var open by remember { mutableStateOf<JSONObject?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    ResourceList(board) { b ->
        val t = b.obj("today")
        val c = t.obj("counts")
        item(key = "kpi") {
            KpiRow {
                KpiCard("Bought / expected", "${c.i("confirmed", c.i("bought"))}/${c.i("due")}", Modifier.weight(1f).fillMaxHeight(),
                    hint = t.obj("day")?.let { d -> d.obj("weather")?.s("text")?.takeIf { it.isNotBlank() } } ?: "today's plan", icon = Icons.Filled.People)
                KpiCard("Late", Fmt.num(c.d("waiting")), Modifier.weight(1f).fillMaxHeight(), hint = "${c.i("lapsed")} quiet ${t.i("lapsed_after_days", 30)}+ days",
                    icon = Icons.Filled.Schedule, accent = AjiriwaColors.Warning)
            }
        }
        item(key = "lists") {
            ChipTabs(listOf("due" to "Today's plan (${c.i("due")})", "waiting" to "Late (${c.i("waiting")})", "lapsed" to "Quiet (${c.i("lapsed")})"),
                list, { list = it }, Modifier.offset(x = (-16).dp))
        }
        val people = t.arr(list)
        if (people.isEmpty()) item { EmptyNote("No one here", if (list == "due") "Nobody is expected today yet." else null) }
        item(key = "people-$list") {
            AppCard(padding = 0.dp) {
                people.forEachIndexed { i, p ->
                    val sub = when (list) {
                        "due" -> listOfNotNull(p.s("family").takeIf { it.isNotBlank() }, p.s("slot_label").takeIf { it.isNotBlank() },
                            p.s("mark").takeIf { it.isNotBlank() }?.let { "marked ${it.lowercase().replace('_', ' ')}" }).joinToString(" · ")
                        "waiting" -> "expected ${Fmt.day(p.s("expected"))} · ${p.i("days_late")} days late"
                        else -> "last ${Fmt.day(p.s("last_visit"))} · ${p.i("days_idle")} days"
                    }
                    ListRow(p.s("name"), subtitle = sub.ifBlank { null }, leading = { Avatar(p.s("name"), size = 38.dp, color = chanceTone(p)) },
                        trailing = {
                            when {
                                p.b("confirmed") || p.b("bought_today") -> Tag("Bought", AjiriwaColors.Success)
                                list == "due" -> Text(Fmt.pct(p.d("chance")), style = MaterialTheme.typography.titleSmall, color = chanceTone(p))
                                else -> {}
                            }
                        }, onClick = { open = p })
                    if (i < people.size - 1) RowDivider(66.dp)
                }
            }
        }
    }
    open?.let { p ->
        ModalBottomSheetPerson(p, onDismiss = { open = null }, onCall = { ph ->
            context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$ph")))
        }, onMark = { state ->
            scope.launch {
                runCatching {
                    api.post("/api/v1/water-board/${ctx.partnerId}/marks", JSONObject().put("key", p.s("key")).put("family", p.s("family")).put("state", state))
                }.onSuccess { open = null; board.reload() }.onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
            }
        })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModalBottomSheetPerson(p: JSONObject, onDismiss: () -> Unit, onCall: (String) -> Unit, onMark: (String) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = AjiriwaColors.Surface) {
        Column(Modifier.padding(horizontal = Space.lg).padding(bottom = Space.xxxl)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(p.s("name"), size = 48.dp, color = chanceTone(p))
                Spacer(Modifier.width(Space.md))
                Column(Modifier.weight(1f)) {
                    Text(p.s("name"), style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary)
                    Text(listOfNotNull(p.s("family").takeIf { it.isNotBlank() }, "${p.i("visits")} visits").joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                }
            }
            Spacer(Modifier.height(Space.md))
            p.d("chance")?.let { KeyValue("Chance today", Fmt.pct(it), chanceTone(p), strong = true) }
            p.d("gap_days")?.let { KeyValue("Usually every", "${Fmt.num(it)} days") }
            p.s("confidence").takeIf { it.isNotBlank() }?.let { KeyValue("Confidence", it) }
            p.s("why_not").takeIf { it.isNotBlank() }?.let { KeyValue("Not on the plan", it) }
            p.s("slot_label").takeIf { it.isNotBlank() }?.let { KeyValue("Pickup booked", it) }
            val signs = p.arr("signs")
            if (signs.isNotEmpty()) KeyValue("Signs today", signs.joinToString(", ") { it.s("sign").replace('_', ' ') + " " + Fmt.clock(it.s("at")) })
            Spacer(Modifier.height(Space.lg))
            val phone = p.s("phone")
            if (phone.isNotBlank()) OutlinedButton(onClick = { onCall(phone) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(Icons.Filled.Call, null); Spacer(Modifier.width(Space.sm)); Text("Call $phone")
            }
            if (p.has("chance")) {
                Spacer(Modifier.height(Space.sm))
                PrimaryButton("Bought today", { onMark("BOUGHT") }, icon = Icons.Filled.CheckCircle)
                Spacer(Modifier.height(Space.sm))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    OutlinedButton(onClick = { onMark("NOT_HOME") }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Not home") }
                    OutlinedButton(onClick = { onMark("SKIP") }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Skip today") }
                }
            }
        }
    }
}

@Composable
private fun MyDeliveriesTab(api: Api, date: String) {
    val res = rememberResource(api, "/api/v1/water-board/${api.pid}/my-deliveries?date=$date")
    ResourceList(res) { d ->
        item {
            KpiRow {
                KpiCard("Delivered", Fmt.num(d.d("count")), Modifier.weight(1f).fillMaxHeight(), hint = Fmt.kes(d.d("amount")), icon = Icons.Filled.LocalShipping)
                KpiCard("Cash in hand", Fmt.kes(d.d("cash")), Modifier.weight(1f).fillMaxHeight(),
                    hint = if (d.i("unpaid") > 0) "${d.i("unpaid")} not paid yet" else "all paid", icon = Icons.Filled.Payments, accent = AjiriwaColors.Success,
                    hintColor = if (d.i("unpaid") > 0) AjiriwaColors.Warning else AjiriwaColors.TextSecondary)
            }
        }
        val orders = d.arr("orders")
        if (orders.isEmpty()) item { EmptyNote("Nothing delivered yet", "Orders you mark delivered show here.") }
        items(orders, key = { it.s("id") }) { o ->
            AppCard(padding = 0.dp) {
                ListRow(o.s("customer").ifBlank { "Walk-in" }, subtitle = o.arr("items").joinToString(", ") { "${it.s("quantity")} × ${it.s("name")}" }.ifBlank { null },
                    meta = Fmt.clock(o.s("at")), trailing = {
                        Column(horizontalAlignment = Alignment.End) {
                            Text(Fmt.kes(o.d("amount")), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                            Tag(if (o.b("cash")) "Cash" else if (o.b("paid")) "Paid" else "Unpaid", if (o.b("paid") || o.b("cash")) AjiriwaColors.Success else AjiriwaColors.Warning)
                        }
                    })
            }
        }
    }
}

@Composable
private fun RoutesTab(board: Resource) {
    // "focus one route": the chosen trip (map line or trip card) is bright with numbered stops, the rest fade
    var focus by rememberSaveable { mutableStateOf<String?>(null) }
    ResourceList(board) { b ->
        val r = b.obj("route")
        val map = b.obj("map")
        item {
            KpiRow {
                KpiCard("Distance", r.d("km")?.let { "${Fmt.num(it, 1)} km" } ?: "—", Modifier.weight(1f).fillMaxHeight(),
                    hint = map.d("plan_km")?.let { "best order ${Fmt.num(it, 1)} km" }, icon = Icons.Filled.Route)
                KpiCard("Stops", Fmt.num(r.d("stops")), Modifier.weight(1f).fillMaxHeight(),
                    hint = r.d("moving_minutes")?.let { "${Fmt.num(it)} min moving" }, icon = Icons.Filled.Place, accent = AjiriwaColors.Series[1])
            }
        }
        val path = r?.optJSONArray("path")
        if ((path != null && path.length() > 1) || map.arr("pins").isNotEmpty())
            item { AppCard { SectionHeader("The day on the map", action = if (focus != null) "Show all" else null, onAction = { focus = null })
                RoutePlot(path, map, focus) { focus = it } } }
        val tips = map.strings("tips")
        if (tips.isNotEmpty()) item { Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) { tips.forEach { Banner(it, tone = Tone.Info) } } }
        val trips = map.arr("trips")
        if (trips.isNotEmpty()) item { SectionHeader("Trips") }
        items(trips) { t ->
            val id = "trip-${t.i("n")}"
            val color = tripColor(t.i("n"))
            AppCard(onClick = { focus = if (focus == id) null else id },
                border = if (focus == id) color else AjiriwaColors.Border,
                container = if (focus == id) color.copy(alpha = 0.08f) else AjiriwaColors.Surface) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(color, RoundedCornerShape(5.dp)))
                    Spacer(Modifier.width(Space.sm))
                    Text(if (focus == id) "Showing this trip · tap to show all" else "Tap to show only this trip",
                        style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
                }
                Text("Trip ${t.i("n")} · ${Fmt.clock(t.s("left"))} – ${if (t.b("returned")) Fmt.clock(t.s("back")) else "out"}",
                    style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                Text("${Fmt.num(t.d("km"), 1)} km · ${t.i("customers")} customers · ${t.strings("stops").size} stops",
                    style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
            }
        }
        val stops = map.arr("stops")
        if (stops.isNotEmpty()) {
            item { SectionHeader("Stops") }
            item {
                AppCard(padding = 0.dp) {
                    stops.forEachIndexed { i, s ->
                        val at = s.obj("at")
                        val who = when { at.b("shop") -> "Shop"; at.s("name").isNotBlank() -> at.s("name"); else -> "Unknown place" }
                        ListRow(who, subtitle = "${Fmt.clock(s.s("arrived"))} – ${Fmt.clock(s.s("left"))} · ${Fmt.num(s.d("minutes"))} min",
                            trailing = { if (s.b("longer_than_usual")) Tag("Long", AjiriwaColors.Warning) })
                        if (i < stops.size - 1) RowDivider()
                    }
                }
            }
        }
        if (r == null && trips.isEmpty()) item { EmptyNote("No route yet", "The delivery phone's GPS shows here once it moves.") }
    }
}

/** The day on a real map (OpenStreetMap): the walked path, the shop, today's stops and the customers due. */
@Composable
private fun RoutePlot(path: org.json.JSONArray?, map: JSONObject?, focus: String? = null, onFocus: (String?) -> Unit = {}) {
    val pts = if (path == null) emptyList() else (0 until path.length()).mapNotNull { path.optJSONArray(it)?.let { a -> a.optDouble(0) to a.optDouble(1) } }
    // one line per trip (shop -> stops -> shop), each with its own colour and its stops in visiting order
    val stopsByN = map.arr("stops").associateBy { it.i("n") }
    val routes = map.arr("trips").mapNotNull { t ->
        val line = t.optJSONArray("path")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONArray(it)?.let { p -> p.optDouble(0) to p.optDouble(1) } } }.orEmpty()
        if (line.size < 2) return@mapNotNull null
        val stops = (t.optJSONArray("stops")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty()).mapNotNull { n ->
            val st = stopsByN[n] ?: return@mapNotNull null
            val la = st.d("lat") ?: st.obj("at").d("lat"); val ln = st.d("lng") ?: st.obj("at").d("lng")
            if (la == null || ln == null) null else MapPin(la, ln, if (st.obj("at").b("shop")) "Shop" else st.obj("at").s("name").ifBlank { "Stop" },
                tripColor(t.i("n")), "${Fmt.clock(st.s("arrived"))} · ${Fmt.num(st.d("minutes"))} min")
        }
        MapRoute("trip-${t.i("n")}", line, tripColor(t.i("n")), "Trip ${t.i("n")}", stops)
    }.ifEmpty { if (pts.size > 1) listOf(MapRoute("day", pts, AjiriwaColors.Series[0], "The day")) else emptyList() }
    val dueC = AjiriwaColors.Warning; val stopC = AjiriwaColors.Series[2]; val shopC = AjiriwaColors.Success
    val pins = buildList {
        map.arr("pins").forEach { p ->
            val la = p.d("lat"); val ln = p.d("lng")
            if (la != null && ln != null) add(MapPin(la, ln, p.s("name").ifBlank { "Customer" }, if (p.b("confirmed")) AjiriwaColors.Primary else dueC,
                if (p.b("confirmed")) "Bought today" else p.d("chance")?.let { c -> "${Fmt.pct(c)} chance today" }))
        }
        map.arr("stops").forEach { st ->
            val la = st.d("lat") ?: st.obj("at").d("lat"); val ln = st.d("lng") ?: st.obj("at").d("lng")
            if (la != null && ln != null && !st.obj("at").b("shop")) add(MapPin(la, ln, st.obj("at").s("name").ifBlank { "Stop" }, stopC,
                "${Fmt.clock(st.s("arrived"))} · ${Fmt.num(st.d("minutes"))} min"))
        }
        map.obj("shop")?.let { sh -> sh.d("lat")?.let { la -> sh.d("lng")?.let { ln -> add(MapPin(la, ln, "Shop", shopC, big = true)) } } }
    }
    var full by remember { mutableStateOf(false) }
    RoutesMap(routes, pins, Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(Radius.md)), focus, onFocus)
    Row(Modifier.fillMaxWidth().padding(top = Space.sm), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
            LegendDot(AjiriwaColors.Series[0], if (routes.size > 1) "Trips" else "Walked"); LegendDot(dueC, "Due"); LegendDot(AjiriwaColors.Primary, "Bought"); LegendDot(stopC, "Stops"); LegendDot(shopC, "Shop")
        }
        TextButton(onClick = { full = true }) { Text("Full map") }
    }
    if (full) androidx.compose.ui.window.Dialog(onDismissRequest = { full = false },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(AjiriwaColors.Canvas)) {
            RoutesMap(routes, pins, Modifier.fillMaxSize(), focus, onFocus)
            if (focus != null) FilledTonalButton(onClick = { onFocus(null) }, modifier = Modifier.align(Alignment.TopStart).padding(Space.lg)) { Text("Show all") }
            FilledIconButton(onClick = { full = false }, modifier = Modifier.align(Alignment.TopEnd).padding(Space.lg)) {
                Icon(Icons.Filled.Close, "Close map")
            }
        }
    }
}

/** Trip n's colour (the same on the map line and its card). */
@Composable
private fun tripColor(n: Int): Color = AjiriwaColors.Series[(n - 1).coerceAtLeast(0) % AjiriwaColors.Series.size]

@Composable
private fun SalesTab(ctx: ModuleContext, board: Resource) {
    var showOpen by rememberSaveable { mutableStateOf(false) }
    ResourceList(board) { b ->
        val s = b.obj("sales")
        if (s == null) { item { EmptyNote("No sales yet") }; return@ResourceList }
        val today = s.obj("today"); val week = s.obj("week")
        item {
            KpiRow {
                KpiCard("Today", Fmt.kes(today.d("amount")), Modifier.weight(1f).fillMaxHeight(), hint = "${today.i("orders")} orders · M-Pesa ${Fmt.kesShort(today.d("mpesa_amount"))}", icon = Icons.Filled.Today)
                KpiCard("Last 7 days", Fmt.kes(week.d("amount")), Modifier.weight(1f).fillMaxHeight(), hint = "avg ${Fmt.kesShort(week.d("avg_per_day"))}/day", icon = Icons.Filled.DateRange, accent = AjiriwaColors.Series[1])
            }
        }
        item {
            AppCard {
                SectionHeader("Per day")
                BarChart(s.arr("days").reversed().map { ChartPoint(Fmt.dayShort(it.s("date")).take(2), it.d("delivered_amount") ?: 0.0, it.d("mpesa_amount")) },
                    format = { Fmt.kesShort(it) })
                Row(horizontalArrangement = Arrangement.spacedBy(Space.lg)) { LegendDot(AjiriwaColors.Series[0], "Delivered"); LegendDot(AjiriwaColors.Series[3], "M-Pesa in") }
                week.s("best_day").takeIf { it.isNotBlank() }?.let { KeyValue("Best day", Fmt.day(it)) }
            }
        }
        if (ctx.isOwner) item {
            ListRow("Download sales report", subtitle = "Excel with taxes worked out, PDF or CSV",
                onClick = { ctx.navigateTo("reports") }, trailing = { Icon(Icons.Filled.Download, null, tint = AjiriwaColors.TextSecondary) })
        }
        val open = s.arr("open_orders")
        if (open.isNotEmpty()) {
            // collapsed (owner 2026-12-12: no long cards on Today): the count, tap Show for the list
            item { SectionHeader("Waiting for delivery (${s.i("open_count")})", action = if (showOpen) "Hide" else "Show", onAction = { showOpen = !showOpen }) }
            if (showOpen) item {
                AppCard(padding = 0.dp) {
                    open.forEachIndexed { i, o ->
                        ListRow(o.s("name"), subtitle = "${Fmt.num(o.d("hours_waiting"))} h waiting" + if (o.b("needs_items")) " · add the products" else "",
                            trailing = { Column(horizontalAlignment = Alignment.End) {
                                Text(Fmt.kes(o.d("amount")), color = AjiriwaColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                                if (o.b("paid")) Tag("Paid", AjiriwaColors.Success)
                            } })
                        if (i < open.size - 1) RowDivider()
                    }
                }
            }
            if (showOpen) item { TextButton(onClick = { ctx.navigateTo("orders") }) { Text("All orders") } }
        }
    }
}

@Composable
private fun WeekTab(api: Api) {
    val res = rememberResource(api, "/api/v1/water-board/${api.pid}/week")
    var openDay by remember { mutableStateOf<String?>(null) }
    ResourceList(res) { w ->
        item(key = "weather") { WeatherWeekCard(w.arr("days")) }
        items(w.arr("days"), key = { it.s("date") }) { d ->
            AppCard(onClick = { openDay = if (openDay == d.s("date")) null else d.s("date") }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(Fmt.day(d.s("date")), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                        Text(listOfNotNull(d.obj("weather")?.s("text")?.takeIf { it.isNotBlank() }, d.s("holiday").takeIf { it.isNotBlank() },
                            d.strings("why").firstOrNull()).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${Fmt.num(d.d("expected_buyers"))} buyers", style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                        Text("${Fmt.num(d.d("expected_calls"))} calls", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted)
                    }
                }
                if (openDay == d.s("date")) {
                    Spacer(Modifier.height(Space.sm))
                    d.arr("people").take(15).forEach { p -> KeyValue(p.s("name") + if (p.b("late")) " (late)" else "", Fmt.pct(p.d("chance"))) }
                }
            }
        }
    }
}

@Composable
private fun CallsTab(board: Resource) {
    ResourceList(board) { b ->
        val c = b.obj("calls")
        if (c == null) { item { EmptyNote("No call data", "Calls come from the shop phone's call log.") }; return@ResourceList }
        item {
            KpiRow {
                KpiCard("Calls today", Fmt.num(c.d("actual_total")), Modifier.weight(1f).fillMaxHeight(), icon = Icons.Filled.Call)
                KpiCard("Usual", Fmt.num(c.d("expected_total"), 0), Modifier.weight(1f).fillMaxHeight(), hint = "same weekday, ${c.i("weeks")} weeks",
                    icon = Icons.Filled.History, accent = AjiriwaColors.Series[2])
            }
        }
        item {
            AppCard {
                SectionHeader("Incoming calls by hour")
                BarChart(c.arr("hours").filter { it.i("hour") in 6..21 }.map { ChartPoint("${it.i("hour")}", it.d("actual") ?: 0.0, it.d("expected")) })
                Row(horizontalArrangement = Arrangement.spacedBy(Space.lg)) { LegendDot(AjiriwaColors.Series[0], "Today"); LegendDot(AjiriwaColors.Series[3], "Usual") }
            }
        }
    }
}

@Composable
private fun ModelTab(api: Api, board: Resource) {
    val progress = rememberResource(api, "/api/v1/water-board/${api.pid}/progress")
    val misses = rememberResource(api, "/api/v1/water-board/${api.pid}/misses?days=14")
    ResourceList(board) { b ->
        val l = b.obj("learning")
        item {
            KpiRow {
                KpiCard("Within 3 days", Fmt.pct(l.d("week_hit_pct")), Modifier.weight(1f).fillMaxHeight(), hint = "target ${Fmt.pct(l.d("week_target_pct") ?: 80.0)}", icon = Icons.Filled.TrackChanges)
                KpiCard("Within a day", Fmt.pct(l.d("within_1_pct")), Modifier.weight(1f).fillMaxHeight(), hint = l.s("trained_at").takeIf { it.isNotBlank() }?.let { "learned ${Fmt.ago(it)}" },
                    icon = Icons.Filled.Psychology, accent = AjiriwaColors.Series[2])
            }
        }
        l?.s("ready_rule")?.takeIf { it.isNotBlank() }?.let { item { Banner(if (l.b("ready_to_send")) "Ready to send messages" else "Not sending yet", it, if (l.b("ready_to_send")) Tone.Good else Tone.Info) } }
        progress.data?.let { p ->
            val nights = p.arr("nights")
            item {
                AppCard {
                    SectionHeader("Learning, night by night", subtitle = "day ${p.i("day")} of ${p.i("of_days")}")
                    LineChart(nights.mapNotNull { n -> n.d("within_1_pct")?.let { ChartPoint(Fmt.day(n.s("date")), it) } }, maxValue = 100.0,
                        target = p.d("target_pct"), format = { Fmt.pct(it) })
                    p.obj("now")?.let { h -> KeyValue("Houses sure", "${h.i("houses_sure")} · learning ${h.i("houses_learning")}") }
                }
            }
        }
        l?.obj("accuracy")?.arr("bands")?.takeIf { it.isNotEmpty() }?.let { bands ->
            item {
                AppCard {
                    SectionHeader("Did they come?", subtitle = "by how sure we were")
                    bands.forEach { bd -> KeyValue(bd.s("band"), "${bd.i("came")}/${bd.i("predicted")} · ${Fmt.pct(bd.d("came_pct"))}") }
                }
            }
        }
        misses.data?.let { m ->
            val c = m.obj("counts")
            item {
                AppCard {
                    SectionHeader("Misses (14 days)")
                    KeyValue("Bought, not on the plan", Fmt.num(c.d("unpredicted")))
                    KeyValue("Planned, did not come", Fmt.num(c.d("no_show")))
                    KeyValue("Now learned", "${c.i("learned")}/${c.i("with_visit")}", AjiriwaColors.Success)
                }
            }
        }
    }
}
