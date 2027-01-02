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

/** The day, week (Monday to Sunday) or calendar month [back] steps before today, first and last day both included. */
internal fun periodRange(kind: String, back: Int, today: Calendar = nowNairobi()): Pair<String, String> = when (kind) {
    "day" -> (today.clone() as Calendar).run { add(Calendar.DAY_OF_YEAR, -back); ymd(this) to ymd(this) }
    "month" -> (today.clone() as Calendar).run {
        set(Calendar.DAY_OF_MONTH, 1); add(Calendar.MONTH, -back)
        val from = ymd(this)
        set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
        from to ymd(this)
    }
    else -> weekRange(back, today)
}

internal fun periodTitle(kind: String, back: Int): String = when (kind) {
    "day" -> when (back) { 0 -> "Today so far"; 1 -> "Yesterday"; else -> "$back days ago" }
    "month" -> when (back) { 0 -> "This month so far"; 1 -> "Last month"; else -> "$back months ago" }
    else -> when (back) { 0 -> "This week so far"; 1 -> "Last week"; else -> "$back weeks ago" }
}

/** "12% more than last Friday": only finished days are compared (server: weekly_flow.compare_range). Null = nothing to say. */
internal fun compareLine(m: JSONObject?): String? {
    val c = m.obj("compare")
    val pct = if (c == null) m.d("change_pct") else c.d("change_pct")
    val than = c.s("label", "the week before")
    val before = (if (c == null) m.d("previous_sales") else c.d("previous")) ?: 0.0
    return when {
        before <= 0.0 -> null
        pct == null -> "${than.replaceFirstChar { it.uppercase() }}: ${Fmt.kes(before)}"
        pct == 0.0 -> "The same as $than"
        else -> "${Fmt.num(abs(pct))}% ${if (pct > 0) "more" else "less"} than $than (${Fmt.kes(before)})"
    }
}

/** The tank's walk as signed steps, zero steps left out: (label, litres). The start and the end always show. */
internal fun waterSteps(w: JSONObject?, other: String = "Orders of another week"): List<Pair<String, Double>> {
    fun v(k: String) = w.d(k) ?: 0.0
    val steps = listOf("Restocked" to v("restocked"), "Sold" to -v("sold"), "Packed into bottles" to v("into_ice") - v("into_packs"),
        "Frozen into ice" to -v("into_ice"), "Thrown or backwash" to -v("thrown"), "Tank counts" to v("counts"), other to v("other_week"))
    return listOf("At the start" to v("opening")) + steps.filter { abs(it.second) >= 1 } + ("At the end" to v("closing"))
}

/**
 * One stock item from start to left. Start, Left and (water, packed) Sold always show; what came in, was packed, thrown or corrected
 * only when it happened - so a day without a restock or packing reads just start, sold, left.
 */
internal fun itemSteps(s: JSONObject): List<Pair<String, Double>> {
    fun v(k: String) = s.d(k) ?: 0.0
    val water = s.s("kind") == "water"
    val sells = water || s.s("kind") == "packed"      // bottles, seals and packing bags are used, hardly ever sold alone
    val made = if (s.s("unit") == "kg") "Made" else "Packed"
    val steps = listOf("Restocked" to v("restocked") + v("restocked_ready"), made to v("packed_here"), "Sold" to -v("sold"),
        (if (water) "Into bottles" else "Into packs") to v("into_ice") - v("into_packs"), "Into ice" to -v("into_ice"),
        "Thrown" to -v("thrown"), "Counted" to v("counts") + v("other_day") + v("other_week"))
    return listOf("Start" to v("opening")) + steps.filter { (it.first == "Sold" && sells) || abs(it.second) >= 0.05 }.map { it.first to it.second + 0.0 } + ("Left" to v("closing"))
}

/** "M-Pesa 150 · Cash 50 · No payment found 20"; "" when the server sends no payment split. */
internal fun paidLine(s: JSONObject?): String = listOf("mpesa" to "M-Pesa", "bank" to "Bank", "cash" to "Cash", "unlinked" to "No payment found")
    .mapNotNull { (k, label) -> s.d(k)?.takeIf { it >= 1 }?.let { "$label ${Fmt.num(it)}" } }.joinToString(" · ")

internal fun signed(v: Double): String = (if (v > 0) "+" else "") + Fmt.litres(v)

/**
 * The owner's day, week or month (GET /api/v1/stock/<pid>/reports/weekly, CVPAP weekly_flow.py), in the order an owner
 * asks: how much did we sell, what needs checking, how was it paid, what is left, then every tank and product from start
 * to left - and the same report as PDF, Excel or CSV.
 */
@Composable
fun PeriodReport(ctx: ModuleContext, kind: String) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    var back by rememberSaveable(kind) { mutableIntStateOf(0) }
    val (from, to) = remember(kind, back) { periodRange(kind, back) }
    val res = rememberResource(api, "/api/v1/stock/${ctx.partnerId}/reports/weekly?from=$from&to=$to")
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.sm), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { back++ }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "The $kind before") }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(periodTitle(kind, back), style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary)
                Text(if (from == to) Fmt.day(from) else "${Fmt.day(from)} to ${Fmt.day(to)}", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
            }
            IconButton(onClick = { back-- }, enabled = back > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "The $kind after") }
        }
        ResourceList(res) { d ->
            sections(ctx, kind, d)
            item(key = "files") { WeekFiles(ctx, d.s("from", from), d.s("to", to)) }
        }
    }
}

private fun LazyListScope.sections(ctx: ModuleContext, kind: String, d: JSONObject) {
    val water = d.obj("water")
    val money = d.obj("money")
    val days = d.arr("days")
    val none = "None recorded " + if (kind == "day") "on this day" else "this $kind"
    item(key = "sales") { SalesCard(money, days, kind) }
    val notes = d.arr("notes")
    if (notes.isNotEmpty()) item(key = "notes") {
        var all by rememberSaveable { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            SectionHeader("To check")
            (if (all) notes else notes.take(3)).forEach { Banner(it.s("text"), tone = if (it.s("tone") == "bad") Tone.Bad else Tone.Warn) }
            if (notes.size > 3) TextButton(onClick = { all = !all }) { Text(if (all) "Show less" else "Show all ${notes.size}") }
        }
    }
    item(key = "money") { MoneyReceived(money) }
    if (((money.d("expenses") ?: 0.0) + (money.d("supplies") ?: 0.0)) > 0) item(key = "left") { WhatIsLeft(money) }
    if (water != null) item(key = "water") { WaterWalk(water, if (kind == "day") "Orders of another day" else "Orders of another $kind") }
    val rows = (if (kind == "day") days.firstOrNull().arr("stock").ifEmpty { d.arr("stock") } else d.arr("stock")).filter { it.s("kind") != "water" }
    if (rows.isNotEmpty()) item(key = "stock") { StockCard(rows) }
    d.obj("ice")?.let { i -> item(key = "ice") { IceCard(i) { ctx.navigateTo("ice") } } }
    if (kind != "day" && days.isNotEmpty()) item(key = "days") { DayByDay(days, water != null, kind) }
    if (d.arr("products").isNotEmpty()) item(key = "products") { Products(d.arr("products"), d.arr("bundles")) }
    item(key = "restocks") { Restocks(d.arr("restocks"), none) }
    d.obj("meter")?.let { m -> item(key = "meter") { MeterProgress(m, water, days) } }
    d.obj("filters")?.let { f -> item(key = "filters") { Filters(f) } }
    item(key = "expenses") { Expenses(d.obj("expenses"), money, none) }
}

@Composable
private fun SalesCard(m: JSONObject?, days: List<JSONObject>, kind: String) = AppCard {
    Text("Sales", style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextSecondary)
    Text(Fmt.kes(m.d("sales")), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary)
    compareLine(m)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextPrimary) }
    val today = m.obj("compare")?.let { c -> c.s("now_to").isNotBlank() && days.lastOrNull().s("day") > c.s("now_to") } == true
    Text("${m.i("orders")} orders" + if (today) ". The comparison leaves today out until it is over." else "",
        style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
    if (days.size > 1) {
        Spacer(Modifier.height(Space.sm))
        BarChart(days.map { ChartPoint(dayLabel(it.s("day"), kind), (it.d("sales") ?: 0.0).coerceAtLeast(0.0)) }, height = 110.dp)
    }
}

private fun dayLabel(iso: String, kind: String) = if (kind == "month") iso.takeLast(2).trimStart('0') else Fmt.dayShort(iso)

@Composable
private fun MoneyReceived(m: JSONObject?) = AppCard {
    SectionHeader("Money received")
    KeyValue("M-Pesa", Fmt.kes(m.d("mpesa")))
    if ((m.d("bank") ?: 0.0) > 0) KeyValue("Bank", Fmt.kes(m.d("bank")))
    KeyValue("Cash", Fmt.kes(m.d("cash")))
    RowDivider(0.dp)
    KeyValue("Total", Fmt.kes(m.d("money_in")), strong = true)
    val gap = (m.d("sales") ?: 0.0) - (m.d("money_in") ?: 0.0)
    if (abs(gap) >= 1) Text(if (gap > 0) "${Fmt.kes(gap)} of the sales has no payment yet." else "${Fmt.kes(-gap)} more came in than was sold: older orders being paid, or sales not recorded.",
        style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
}

@Composable
private fun WhatIsLeft(m: JSONObject?) = AppCard {
    val left = m.d("left") ?: 0.0
    SectionHeader("What is left")
    KeyValue("Sales", Fmt.kes(m.d("sales")))
    KeyValue("Expenses", "- " + Fmt.kes(m.d("expenses")))
    (m.d("supplies") ?: 0.0).takeIf { it > 0 }?.let { KeyValue("Bundle supplies used", "- " + Fmt.kes(it)) }
    RowDivider(0.dp)
    KeyValue("Left", Fmt.kes(left), strong = true, valueColor = if (left < 0) AjiriwaColors.Danger else AjiriwaColors.Success)
}

/** Packed water, ice, bottles: each from start to left, and how its money came in. */
@Composable
private fun StockCard(rows: List<JSONObject>) = AppCard {
    SectionHeader("Packed water and other stock", subtitle = "From what you started with to what is left")
    rows.forEachIndexed { i, s ->
        if (i > 0) RowDivider(0.dp)
        StockRow(s)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StockRow(s: JSONObject) = Column(Modifier.fillMaxWidth().padding(vertical = Space.sm)) {
    val unit = s.s("unit").takeIf { it.isNotBlank() && it != "pcs" }
    Text(s.s("name").removeSuffix(" (packed)") + (if (s.s("kind") == "packed") ", packed" else "") + (unit?.let { " ($it)" } ?: ""),
        style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
    val steps = itemSteps(s)
    FlowRow(Modifier.fillMaxWidth().padding(top = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        steps.forEachIndexed { i, (label, v) ->
            val end = i == 0 || i == steps.lastIndex
            Column {
                Text(if (end || v == 0.0) num(v) else (if (v > 0) "+" else "") + num(v), style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (end) FontWeight.Bold else FontWeight.Medium,
                    color = when { end && v < 0 -> AjiriwaColors.Danger; !end && v > 0 -> AjiriwaColors.Success; else -> AjiriwaColors.TextPrimary })
                Text(label, style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextSecondary)
            }
        }
    }
    val paid = paidLine(s)
    if (paid.isNotBlank()) Text("${Fmt.kes(s.d("money"))}: $paid", Modifier.padding(top = Space.xs), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
}

@Composable
private fun IceCard(i: JSONObject, open: () -> Unit) = AppCard {
    SectionHeader("Ice", action = "Open", onAction = open)
    (i.d("litres") ?: 0.0).takeIf { it > 0 }?.let { KeyValue("Water frozen", Fmt.litres(it)) }
    (i.d("kg") ?: 0.0).takeIf { it > 0 }?.let { KeyValue("Ice made", "${num(it)} kg") }
    KeyValue("Bags sent in cooler boxes", num(i.d("bags_sent")))
    (i.d("kg_sent") ?: 0.0).takeIf { it > 0 }?.let { Text(iceWater(it), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary) }
    (i.d("rent") ?: 0.0).takeIf { it > 0 }?.let { KeyValue("Box rent charged", Fmt.kes(it)) }
    (i.d("not_paid") ?: 0.0).takeIf { it > 0 }?.let { KeyValue("Ice and rent not paid yet", Fmt.kes(it), valueColor = AjiriwaColors.Warning) }
    KeyValue("Boxes at customers now", num(i.d("boxes_out")))
    i.arr("boxes").forEach { b ->
        RowDivider(0.dp)
        val rent = (b.d("rent") ?: 0.0).takeIf { it > 0 }?.let { ", rent ${Fmt.kes(it)}" } ?: ""
        Line("${b.s("place")} (${b.s("box")})", "${b.i("bags")} bags, ${num(b.d("kg"))} kg = ${num(b.d("litres"))} L$rent\n" + when {
            b.s("returned_at").isNotBlank() -> "Box came back ${whenText(b.s("returned_at"))}"
            b.b("late") -> "LATE: was due back ${whenText(b.s("due_back_at"))}"
            else -> "Box back by ${whenText(b.s("due_back_at"))}"
        }, Fmt.kes(b.d("amount")), if ((b.d("not_paid") ?: 0.0) >= 1) "${num(b.d("not_paid"))} not paid" else "Paid")
    }
}

@Composable
private fun WaterWalk(w: JSONObject, other: String) = AppCard {
    SectionHeader("Water in the tanks", subtitle = "What came in, what went out, what is left")
    val steps = waterSteps(w, other)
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
private fun DayByDay(days: List<JSONObject>, water: Boolean, kind: String) {
    var all by rememberSaveable { mutableStateOf(false) }
    var show by rememberSaveable { mutableStateOf(if (water) "sold" else "sales") }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    AppCard {
        SectionHeader("Day by day", subtitle = "Tap a day to see more")
        ChipTabs(listOfNotNull(("sold" to "Litres sold").takeIf { water }, "sales" to "Sales", "expenses" to "Expenses"), show, { show = it })
        BarChart(days.map { ChartPoint(dayLabel(it.s("day"), kind), (it.d(show) ?: 0.0).coerceAtLeast(0.0)) }, height = 120.dp,
            color = if (show == "expenses") AjiriwaColors.Warning else if (show == "sold") AjiriwaColors.Secondary else AjiriwaColors.Series[0])
        Spacer(Modifier.height(Space.sm))
        (if (all || days.size <= 7) days else days.takeLast(7)).forEach { d ->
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
                    paidLine(d).takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary) }
                    KeyValue("Expenses", Fmt.kes(d.d("expenses")))
                    d.arr("stock").filter { it.s("kind") != "water" }.forEach { RowDivider(0.dp); StockRow(it) }
                }
            }
            RowDivider(0.dp)
        }
        if (days.size > 7) TextButton(onClick = { all = !all }) { Text(if (all) "Show the last 7 days" else "Show all ${days.size} days") }
    }
}

@Composable
private fun Restocks(rows: List<JSONObject>, none: String) = AppCard {
    SectionHeader("Restocks", subtitle = if (rows.isEmpty()) none else null)
    LongList(rows) { r ->
        Line(r.s("item"), listOf("${Fmt.day(r.s("day"))} ${r.s("time")}", r.s("supplier")).filter { it.isNotBlank() }.joinToString(" · "),
            qty(r.d("qty"), r.s("unit")), r.d("cost")?.let { Fmt.kes(it) } ?: if (r.b("in_expenses")) "in expenses" else "no price")
    }
}

@Composable
private fun MeterProgress(m: JSONObject, water: JSONObject?, days: List<JSONObject>) = AppCard {
    SectionHeader("Meter", subtitle = "Read on ${m.i("days_read")} of ${m.i("days")} days")
    if (days.size in 2..7) Row(Modifier.fillMaxWidth().padding(vertical = Space.sm), horizontalArrangement = Arrangement.SpaceBetween) {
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
private fun Filters(f: JSONObject) = AppCard {
    val changes = f.arr("changes")
    SectionHeader("Filter changes", subtitle = listOfNotNull("${changes.size} recorded",
        f.i("expected").takeIf { it > 0 }?.let { "about $it expected" }).joinToString(", "))
    changes.forEach { Line(Fmt.day(it.s("day")), it.s("note"), it.s("time"), null) }
    if (f.s("next_due").isNotBlank()) KeyValue(if (f.b("overdue")) "Was due" else "Next due", Fmt.day(f.s("next_due")),
        valueColor = if (f.b("overdue")) AjiriwaColors.Danger else AjiriwaColors.TextPrimary)
}

@Composable
private fun Expenses(e: JSONObject?, money: JSONObject?, none: String) {
    val total = e.d("total") ?: 0.0
    var rows by rememberSaveable { mutableStateOf(false) }
    AppCard {
        SectionHeader("Expenses", subtitle = if (total == 0.0) none else Fmt.kes(total),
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
private fun Products(rows: List<JSONObject>, bundles: List<JSONObject>) = AppCard {
    SectionHeader("Sold most")
    LongList(rows) { p -> Line(p.s("name"), paidLine(p).ifBlank { p.s("family") }, Fmt.kes(p.d("money")), "${Fmt.num(p.d("qty"))} sold") }
    bundles.forEach { b -> Line(b.s("name"), "Bundle", Fmt.kes(b.d("money")), "${Fmt.num(b.d("qty"))} sold") }
}

/** The same report as a file. */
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
