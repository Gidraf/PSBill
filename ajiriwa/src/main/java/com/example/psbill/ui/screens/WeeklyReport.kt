package com.example.psbill.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Space
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.abs

/** Monday to Sunday (Nairobi days), [back] weeks before the week of [today]. */
internal fun weekRange(back: Int, today: Calendar = nowNairobi()): Pair<String, String> {
    val c = today.clone() as Calendar
    c.add(Calendar.DAY_OF_YEAR, -((c.get(Calendar.DAY_OF_WEEK) + 5) % 7) - 7 * back)
    val from = ymd(c)
    c.add(Calendar.DAY_OF_YEAR, 6)
    return from to ymd(c)
}

/** The tank's week as signed steps, zero steps left out: (label, litres). The start and the end always show. */
internal fun waterSteps(w: JSONObject?, other: String = "Orders of another week"): List<Pair<String, Double>> {
    fun v(k: String) = w.d(k) ?: 0.0
    val steps = listOf("Restocked" to v("restocked"), "Sold" to -v("sold"), "Packed into bottles" to -v("into_packs"),
        "Thrown or backwash" to -v("thrown"), "Tank counts" to v("counts"), other to v("other_week"))
    return listOf("At the start" to v("opening")) + steps.filter { abs(it.second) >= 1 } + ("At the end" to v("closing"))
}

internal fun signed(v: Double): String = (if (v > 0) "+" else "") + Fmt.litres(v)

/**
 * The owner's week on the phone (GET /api/v1/stock/<pid>/reports/weekly, CVPAP weekly_flow.py): money, the tanks from
 * Monday to Sunday, restocks, the meter, packed goods, filters, expenses - then the same week as PDF, Excel or CSV.
 */
@Composable
fun WeeklyReport(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    var back by rememberSaveable { mutableIntStateOf(0) }
    val (from, to) = remember(back) { weekRange(back) }
    val res = rememberResource(api, "/api/v1/stock/${ctx.partnerId}/reports/weekly?from=$from&to=$to")
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.sm), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { back++ }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Week before") }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(when (back) { 0 -> "This week so far"; 1 -> "Last week"; else -> "$back weeks ago" },
                    style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary)
                Text("${Fmt.day(from)} to ${Fmt.day(to)}", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
            }
            IconButton(onClick = { back-- }, enabled = back > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Week after") }
        }
        ResourceList(res) { d ->
            weekSections(d)
            item(key = "files") { WeekFiles(ctx, d.s("from", from), d.s("to", to)) }
        }
    }
}

private fun LazyListScope.weekSections(d: JSONObject) {
    val water = d.obj("water")
    item(key = "kpis") { WeekKpis(d.obj("money"), water) }
    val notes = d.arr("notes")
    if (notes.isNotEmpty()) item(key = "notes") {
        Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            SectionHeader("To check")
            notes.forEach { Banner(it.s("text"), tone = if (it.s("tone") == "bad") Tone.Bad else Tone.Warn) }
        }
    }
    if (water != null) item(key = "water") { WaterWalk(water) }
    item(key = "days") { DayByDay(d.arr("days"), water != null) }
    item(key = "restocks") { Restocks(d.arr("restocks")) }
    d.obj("meter")?.let { m -> item(key = "meter") { MeterProgress(m, water, d.arr("days")) } }
    if (d.arr("packed").isNotEmpty() || d.arr("bundles").isNotEmpty()) item(key = "packed") { Packed(d.arr("packed"), d.arr("bundles")) }
    d.obj("filters")?.let { f -> item(key = "filters") { Filters(f) } }
    item(key = "expenses") { Expenses(d.obj("expenses"), d.obj("money")) }
    if (d.arr("products").isNotEmpty()) item(key = "products") { Products(d.arr("products")) }
    val other = d.arr("stock").filter { it.s("kind") == "goods" || it.s("kind") == "supplies" }
    if (other.isNotEmpty()) item(key = "stock") { OtherStock(other) }
}

@Composable
private fun WeekKpis(m: JSONObject?, water: JSONObject?) {
    val change = m.d("change_pct")
    val left = m.d("left") ?: 0.0
    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
        KpiRow {
            KpiCard("Sales", Fmt.kes(m.d("sales")), Modifier.weight(1f).fillMaxHeight(), icon = Icons.Filled.ShoppingCart,
                hint = if (change == null) "${m.i("orders")} orders" else "${if (change > 0) "+" else ""}${Fmt.num(change)}% on the week before",
                hintColor = if ((change ?: 0.0) < 0) AjiriwaColors.Danger else AjiriwaColors.TextSecondary)
            if (water != null) KpiCard("Water sold", Fmt.litres(water.d("sold")), Modifier.weight(1f).fillMaxHeight(), icon = Icons.Filled.WaterDrop,
                hint = "${m.i("orders")} orders", accent = AjiriwaColors.Secondary)
            else KpiCard("Orders", Fmt.num(m.d("orders")), Modifier.weight(1f).fillMaxHeight(), icon = Icons.Filled.Receipt)
        }
        KpiRow {
            KpiCard("Money received", Fmt.kes(m.d("money_in")), Modifier.weight(1f).fillMaxHeight(), icon = Icons.Filled.Payments,
                hint = "Cash ${Fmt.kes(m.d("cash"))}", accent = AjiriwaColors.Success)
            KpiCard("Left", Fmt.kes(left), Modifier.weight(1f).fillMaxHeight(), icon = Icons.Filled.Savings,
                hint = "after ${Fmt.kes((m.d("expenses") ?: 0.0) + (m.d("supplies") ?: 0.0))} spent",
                accent = if (left < 0) AjiriwaColors.Danger else AjiriwaColors.Success)
        }
    }
}

@Composable
private fun WaterWalk(w: JSONObject) = AppCard {
    SectionHeader("Water in the tanks", subtitle = "What came in, what went out, what is left")
    val steps = waterSteps(w)
    steps.forEachIndexed { i, (label, v) ->
        val end = i == 0 || i == steps.lastIndex
        if (i == steps.lastIndex) RowDivider(0.dp)
        KeyValue(label, if (end) Fmt.litres(v) else signed(v), strong = end,
            valueColor = when { end && v < 0 -> AjiriwaColors.Danger; !end && v > 0 -> AjiriwaColors.Success; else -> AjiriwaColors.TextPrimary })
    }
    w.d("capacity")?.takeIf { it > 0 }?.let { cap ->
        val f = ((w.d("closing") ?: 0.0) / cap).toFloat()
        Spacer(Modifier.height(Space.sm))
        ProgressLine(f, if (f < 0.2f) AjiriwaColors.Warning else AjiriwaColors.Secondary)
        Text("Tanks hold ${Fmt.litres(cap)}", Modifier.padding(top = Space.xs), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
    }
}

/** One chart (pick what it shows) and one row per day; tap a day for its details. */
@Composable
private fun DayByDay(days: List<JSONObject>, water: Boolean) {
    var show by rememberSaveable { mutableStateOf(if (water) "sold" else "sales") }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    AppCard {
        SectionHeader("Day by day", subtitle = "Tap a day to see more")
        ChipTabs(listOfNotNull(("sold" to "Litres sold").takeIf { water }, "sales" to "Sales", "expenses" to "Expenses"), show, { show = it })
        BarChart(days.map { ChartPoint(Fmt.dayShort(it.s("day")), (it.d(show) ?: 0.0).coerceAtLeast(0.0)) }, height = 120.dp,
            color = if (show == "expenses") AjiriwaColors.Warning else if (show == "sold") AjiriwaColors.Secondary else AjiriwaColors.Series[0])
        Spacer(Modifier.height(Space.sm))
        days.forEach { d ->
            val key = d.s("day")
            Column(Modifier.fillMaxWidth().clickable { open = if (open == key) null else key }.padding(vertical = Space.md)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(Fmt.day(key), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                    if (water) Text(Fmt.litres(d.d("sold")), Modifier.width(76.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextSecondary)
                    Text(Fmt.kes(d.d("sales")), Modifier.width(96.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium, color = AjiriwaColors.TextPrimary)
                    Icon(if (open == key) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = AjiriwaColors.TextMuted)
                }
                if (open == key) Column(Modifier.padding(top = Space.sm)) {
                    if (water) {
                        val steps = waterSteps(d, "Orders of another day")
                        steps.forEachIndexed { i, (label, v) -> KeyValue(label, if (i == 0 || i == steps.lastIndex) Fmt.litres(v) else signed(v)) }
                        d.d("metered")?.let { KeyValue("Meter shows", (if (d.b("metered_estimated")) "about " else "") + Fmt.litres(it)) }
                    }
                    KeyValue("Money received", Fmt.kes(d.d("money_in")))
                    KeyValue("Expenses", Fmt.kes(d.d("expenses")))
                }
            }
            RowDivider(0.dp)
        }
    }
}

@Composable
private fun Restocks(rows: List<JSONObject>) = AppCard {
    SectionHeader("Restocks", subtitle = if (rows.isEmpty()) "None recorded this week" else null)
    LongList(rows) { r ->
        Line(r.s("item"), listOf("${Fmt.day(r.s("day"))} ${r.s("time")}", r.s("supplier")).filter { it.isNotBlank() }.joinToString(" · "),
            qty(r.d("qty"), r.s("unit")), r.d("cost")?.let { Fmt.kes(it) } ?: if (r.b("in_expenses")) "in expenses" else "no price")
    }
}

@Composable
private fun MeterProgress(m: JSONObject, water: JSONObject?, days: List<JSONObject>) = AppCard {
    SectionHeader("Meter", subtitle = "Read on ${m.i("days_read")} of ${m.i("days")} days")
    Row(Modifier.fillMaxWidth().padding(vertical = Space.sm), horizontalArrangement = Arrangement.SpaceBetween) {
        days.forEach { d ->
            val read = d.i("readings") > 0
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(if (read) AjiriwaColors.Success.copy(alpha = 0.18f) else AjiriwaColors.SurfaceHigh), contentAlignment = Alignment.Center) {
                    Icon(if (read) Icons.Filled.Check else Icons.Filled.Remove, if (read) "Read" else "Not read",
                        tint = if (read) AjiriwaColors.Success else AjiriwaColors.TextMuted, modifier = Modifier.size(16.dp))
                }
                Text(Fmt.dayShort(d.s("day")), style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextSecondary)
            }
        }
    }
    water.d("metered")?.let { KeyValue("Meter shows", Fmt.litres(it)) }
    water.d("metered_gap")?.let { gap ->
        KeyValue(if (gap >= 0) "Not sold, packed or thrown" else "Sold beyond the meter", Fmt.litres(abs(gap)), strong = true)
    }
    LongList(m.arr("readings").reversed()) { r ->
        val unit = if (r.s("meter_unit").lowercase() in listOf("m3", "m³")) " m³" else ""
        Line("${Fmt.num(r.d("reading"), if (unit.isEmpty()) 0 else 3)}$unit", "${Fmt.day(r.s("day"))} ${r.s("time")}",
            r.d("litres")?.let { "+" + Fmt.litres(it) } ?: "first reading",
            when (r.s("photo_check")) { "match" -> "photo agrees"; "mismatch" -> "photo differs"; else -> if (r.b("photo")) "has photo" else "no photo" })
    }
}

@Composable
private fun Packed(packed: List<JSONObject>, bundles: List<JSONObject>) = AppCard {
    SectionHeader("Packed and bundles")
    packed.forEach { p ->
        Line(p.s("name"), "Packed ${Fmt.num((p.d("packed_here") ?: 0.0) + (p.d("restocked_ready") ?: 0.0))} · ${Fmt.num(p.d("closing"))} left",
            "${Fmt.num(p.d("sold"))} sold", null)
    }
    bundles.forEach { b -> Line(b.s("name"), "Bundle", "${Fmt.num(b.d("qty"))} sold", Fmt.kes(b.d("money"))) }
}

@Composable
private fun Filters(f: JSONObject) = AppCard {
    val changes = f.arr("changes")
    SectionHeader("Filter changes", subtitle = listOfNotNull("${changes.size} recorded",
        f.i("expected").takeIf { it > 0 }?.let { "about $it expected" }).joinToString(", "))
    changes.forEach { Line(Fmt.day(it.s("day")), it.s("note"), it.s("time"), null) }
    if (f.s("next_due").isNotBlank()) KeyValue(if (f.b("overdue")) "Was due" else "Next due", Fmt.day(f.s("next_due")),
        valueColor = if (f.b("overdue")) AjiriwaColors.Danger else AjiriwaColors.TextPrimary)
}

@Composable
private fun Expenses(e: JSONObject?, money: JSONObject?) {
    val total = e.d("total") ?: 0.0
    var rows by rememberSaveable { mutableStateOf(false) }
    AppCard {
        SectionHeader("Expenses", subtitle = if (total == 0.0) "None recorded this week" else Fmt.kes(total),
            action = if (total == 0.0) null else if (rows) "By type" else "One by one", onAction = { rows = !rows })
        if (rows) LongList(e.arr("rows")) { r ->
            Line(r.s("description").ifBlank { r.s("category") }, listOf(Fmt.day(r.s("day")), r.s("category"), r.s("payee")).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                Fmt.kes(r.d("amount")), null)
        } else e.arr("categories").forEach { c ->
            KeyValue(c.s("category"), Fmt.kes(c.d("amount")))
            ProgressLine(((c.d("amount") ?: 0.0) / total).toFloat(), AjiriwaColors.Warning, height = 6.dp)
            Spacer(Modifier.height(Space.sm))
        }
        (money.d("supplies") ?: 0.0).takeIf { it > 0 }?.let { KeyValue("Bundle supplies used", Fmt.kes(it)) }
    }
}

@Composable
private fun Products(rows: List<JSONObject>) = AppCard {
    SectionHeader("Products sold")
    LongList(rows) { p -> Line(p.s("name"), p.s("family"), Fmt.kes(p.d("money")), "${Fmt.num(p.d("qty"))} sold") }
}

@Composable
private fun OtherStock(rows: List<JSONObject>) = AppCard {
    SectionHeader("Other stock", subtitle = "Start of the week to the end")
    LongList(rows) { s ->
        val parts = listOf("restocked" to "in", "sold" to "sold", "into_packs" to "used in packs", "thrown" to "thrown")
            .mapNotNull { (k, l) -> s.d(k)?.takeIf { it != 0.0 }?.let { "${num(it)} $l" } }
        Line(s.s("name"), parts.joinToString(" · ").ifBlank { "No movement" }, "${num(s.d("opening"))} → ${num(s.d("closing"))}", s.s("unit"))
    }
}

/** The same week as a file. */
@Composable
private fun WeekFiles(ctx: ModuleContext, from: String, to: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    AppCard {
        SectionHeader("Download this report", subtitle = "Everything above, to print, send or keep")
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            listOf("pdf", "xlsx", "csv").mapNotNull { k -> FORMATS.firstOrNull { it.key == k } }.forEach { f ->
                OutlinedButton(enabled = busy == null, modifier = Modifier.weight(1f).heightIn(min = Space.touch), onClick = {
                    busy = f.key; error = null
                    scope.launch {
                        try { share(context, downloadReport(context, ctx, from, to, f.key, "weekly"), f.mime) }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { error = e.message ?: "Could not download the report" }
                        finally { busy = null }
                    }
                }) { if (busy == f.key) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = Space.xxs) else Text(f.label) }
            }
        }
        error?.let { Spacer(Modifier.height(Space.sm)); Banner("Download failed", it, Tone.Bad) }
    }
}

private fun num(v: Double?) = Fmt.num(v, if (v != null && v % 1 != 0.0) 1 else 0)
private fun qty(v: Double?, unit: String) = "${num(v)} $unit"

/** The first five rows, the rest behind "Show all". */
@Composable
private fun LongList(rows: List<JSONObject>, row: @Composable (JSONObject) -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    (if (all) rows else rows.take(5)).forEach { row(it) }
    if (rows.size > 5) TextButton(onClick = { all = !all }) { Text(if (all) "Show less" else "Show all ${rows.size}") }
}

@Composable
private fun Line(title: String, sub: String, value: String, hint: String?) {
    Row(Modifier.fillMaxWidth().padding(vertical = Space.sm), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextPrimary)
            if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        }
        Spacer(Modifier.width(Space.md))
        Column(horizontalAlignment = Alignment.End) {
            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = AjiriwaColors.TextPrimary)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        }
    }
}
