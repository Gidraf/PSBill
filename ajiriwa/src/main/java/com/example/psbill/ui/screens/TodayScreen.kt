package com.example.psbill.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Space
import org.json.JSONObject

/**
 * Today (owner home of a water shop) = the web's Today glance: GET /api/v1/water-board/<pid>/home
 * (sales vs forecast, tanks, filters, meter, buyers, deliveries, alerts, customers, prediction) and
 * GET .../trends for the 14-day money / litres charts. Every block may be null (server could not build it).
 */
@Composable
fun TodayScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val home = rememberResource(api, "/api/v1/water-board/${ctx.partnerId}/home")
    val trends = rememberResource(api, "/api/v1/water-board/${ctx.partnerId}/trends", home.data)
    val week = rememberResource(api, "/api/v1/water-board/${ctx.partnerId}/week", home.data)
    ResourceList(home) { h ->
        val alerts = h.arr("alerts")
        if (alerts.isNotEmpty()) item(key = "alerts") {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                alerts.take(4).forEach { a ->
                    val tone = when (a.s("severity").uppercase()) { "CRITICAL", "HIGH", "ERROR" -> Tone.Bad; "INFO", "LOW" -> Tone.Info; else -> Tone.Warn }
                    val target = when (a.s("tab")) { "daily", "stock", "filters" -> "stock"; "customers", "routes", "sales" -> "board"; "messages" -> "sms"; else -> null }
                    Banner(a.s("title") + if (a.i("count") > 1) " (${a.i("count")})" else "", a.s("message").takeIf { it.isNotBlank() }, tone,
                        a.s("action").takeIf { it.isNotBlank() && target != null }, target?.let { t -> { ctx.navigateTo(t) } })
                }
            }
        }
        week.data?.arr("days")?.takeIf { it.isNotEmpty() }?.let { days -> item(key = "weather") { WeatherWeekCard(days, onClick = { ctx.navigateTo("board") }) } }
        h.obj("sales")?.let { s -> item(key = "sales") { SalesHero(s) } }
        h.obj("buyers")?.let { b -> h.obj("deliveries").let { d -> item(key = "kpis") { BuyersDeliveries(ctx, b, d) } } }
        val tanks = h.arr("tanks")
        if (tanks.isNotEmpty()) item(key = "tanks") { TanksCard(ctx, tanks, h.obj("filters"), h.obj("meter")) }
        trends.data?.let { t -> item(key = "trends") { TrendsCard(t) } }
        h.obj("prediction")?.let { p -> item(key = "prediction") { PredictionCard(p) } }
        h.obj("customers")?.let { c -> item(key = "customers") { CustomersCard(ctx, c) } }
    }
}

@Composable
private fun SalesHero(s: JSONObject) {
    val state = s.s("state")
    val (label, tone) = when (state) {
        "ahead" -> "Ahead of a normal day" to Tone.Good
        "on_track" -> "On track" to Tone.Info
        "behind" -> "Behind a normal day" to Tone.Warn
        else -> "Learning your normal day" to Tone.Info
    }
    AppCard {
        Text("Sales today", style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.TextSecondary)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(Fmt.kes(s.d("today")), style = MaterialTheme.typography.displaySmall.merge(com.example.psbill.ui.theme.Num), color = AjiriwaColors.TextPrimary)
            Spacer(Modifier.width(Space.sm))
            Tag(label, toneColor(tone), Modifier.padding(bottom = 6.dp))
        }
        val fc = s.d("forecast")
        if (fc != null && fc > 0) {
            Spacer(Modifier.height(Space.sm))
            ProgressLine(((s.d("today") ?: 0.0) / fc).toFloat(), toneColor(tone))
            Spacer(Modifier.height(Space.xs))
            Text("Expected about ${Fmt.kes(fc)} by closing" + (s.d("pct")?.let { " · ${Fmt.pct(it)} so far" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        }
        Spacer(Modifier.height(Space.md))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            Mini("Orders", Fmt.num(s.d("orders")))
            Mini("M-Pesa", Fmt.kesShort(s.d("mpesa_today")))
            s.d("litres_today")?.let { Mini("Litres", Fmt.litres(it)) }
            Mini("This week", Fmt.kesShort(s.d("week")))
        }
    }
}

@Composable
private fun Mini(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleSmall.merge(com.example.psbill.ui.theme.Num), color = AjiriwaColors.TextPrimary)
        Text(label, style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
    }
}

@Composable
private fun BuyersDeliveries(ctx: ModuleContext, b: JSONObject, d: JSONObject?) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
        KpiRow {
            KpiCard("Expected buyers", "${b.i("bought")}/${b.i("predicted")}", Modifier.weight(1f).fillMaxHeight(),
                hint = if (b.i("not_yet") > 0) "${b.i("not_yet")} not yet" else "all came", icon = Icons.Filled.People,
                accent = AjiriwaColors.Series[0], onClick = { ctx.navigateTo("board") })
            KpiCard("Open deliveries", Fmt.num(d.d("open") ?: 0.0), Modifier.weight(1f).fillMaxHeight(),
                hint = d?.d("oldest_hours")?.let { "oldest ${Fmt.num(it)} h" + if (d.i("unpaid") > 0) " · ${d.i("unpaid")} unpaid" else "" } ?: "none waiting",
                hintColor = if ((d?.d("oldest_hours") ?: 0.0) > 3) AjiriwaColors.Warning else AjiriwaColors.TextSecondary,
                icon = Icons.Filled.LocalShipping, accent = AjiriwaColors.Series[3], onClick = { ctx.navigateTo("orders") })
        }
        val top = b.arr("top")
        if (top.isNotEmpty()) AppCard(padding = 0.dp) {
            SectionHeader("Likely to buy today", Modifier.padding(horizontal = Space.lg), action = "All", onAction = { ctx.navigateTo("board") })
            top.take(5).forEach { p ->
                ListRow(p.s("name"), leading = { Avatar(p.s("name"), size = 36.dp) }, trailing = {
                    if (p.b("bought")) Tag("Bought", AjiriwaColors.Success) else Text(Fmt.pct(p.d("chance")), color = AjiriwaColors.TextSecondary)
                })
            }
        }
    }
}

@Composable
private fun TanksCard(ctx: ModuleContext, tanks: List<JSONObject>, filters: JSONObject?, meter: JSONObject?) {
    AppCard(onClick = { ctx.navigateTo("stock") }) {
        SectionHeader("Tanks & water")
        tanks.forEach { t ->
            if (tanks.size > 1) Text(t.s("name"), style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.TextSecondary)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf("storage", "purified").forEach { side ->
                    val x = t.obj(side)
                    val pct = x.d("pct")
                    TankGauge(pct?.let { (it / 100).toFloat() }, x.s("label").ifBlank { side.replaceFirstChar { it.uppercase() } },
                        Fmt.litres(x.d("qty"), t.s("unit", "L")), x.b("low"), negative = (x.d("qty") ?: 0.0) < 0)
                }
            }
            listOf("storage", "purified").mapNotNull { t.obj(it).s("check").takeIf { c -> c.isNotBlank() } }.forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.Warning)
            }
            Spacer(Modifier.height(Space.sm))
        }
        filters?.let { f ->
            val st = f.s("status")
            val tone = when (st) { "overdue" -> Tone.Bad; "due_soon" -> Tone.Warn; "ok" -> Tone.Good; else -> Tone.Info }
            KeyValue("Filters", when (st) {
                "overdue" -> "Change now"; "due_soon" -> f.d("due_in_hours")?.let { "Due in ${Fmt.num(it)} h" } ?: "Due soon"
                "ok" -> "Next ${Fmt.day(f.s("next_due"))}"; else -> "Not started"
            }, toneColor(tone))
        }
        meter?.takeIf { it.b("has_meter") }?.let { m ->
            KeyValue("Meter", if (m.b("due")) "Reading due" else m.d("last_read_hours_ago")?.let { "Read ${Fmt.num(it)} h ago" } ?: "—",
                if (m.b("due")) AjiriwaColors.Warning else AjiriwaColors.TextPrimary)
            m.obj("yesterday")?.let { y ->
                if (y.b("pending")) KeyValue("Yesterday", "waiting for today's reading")
                else KeyValue("Yesterday", "${Fmt.litres(y.d("purified"))} purified · ${Fmt.litres(y.d("sold"))} sold",
                    if ((y.d("gap") ?: 0.0) > 50) AjiriwaColors.Warning else AjiriwaColors.TextPrimary)
            }
            m.obj("consistency")?.takeIf { !it.b("ok") }?.let { c ->
                c.arr("issues").firstOrNull()?.let { Text(it.s("message"), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.Warning) }
            }
        }
    }
}

@Composable
private fun TrendsCard(t: JSONObject) {
    var metric by remember { mutableStateOf("money") }
    val days = t.arr("days")
    AppCard {
        SectionHeader("Last ${days.size} days")
        ChipTabs(listOf("money" to "Money", "litres" to "Litres", "buyers" to "Buyers"), metric, { metric = it }, Modifier.offset(x = (-16).dp))
        val pts = days.map { d ->
            when (metric) {
                "litres" -> ChartPoint(Fmt.dayShort(d.s("date")).take(2), d.d("litres_sold") ?: 0.0, d.d("litres_purified"))
                "buyers" -> ChartPoint(Fmt.dayShort(d.s("date")).take(2), d.d("buyers") ?: 0.0, d.d("new_buyers"))
                else -> ChartPoint(Fmt.dayShort(d.s("date")).take(2), d.d("money") ?: 0.0, d.d("forecast"))
            }
        }
        BarChart(pts, format = { if (metric == "money") Fmt.kesShort(it) else Fmt.num(it) })
        Spacer(Modifier.height(Space.sm))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            when (metric) {
                "litres" -> { LegendDot(AjiriwaColors.Series[0], "Sold"); LegendDot(AjiriwaColors.Series[3], "Purified") }
                "buyers" -> { LegendDot(AjiriwaColors.Series[0], "Buyers"); LegendDot(AjiriwaColors.Series[3], "New") }
                else -> { LegendDot(AjiriwaColors.Series[0], "Sales"); LegendDot(AjiriwaColors.Series[3], "Expected") }
            }
        }
    }
}

@Composable
private fun PredictionCard(p: JSONObject) {
    val (label, tone) = when (p.s("state")) {
        "on_track" -> "On track" to Tone.Good; "improving" -> "Improving" to Tone.Info
        "needs_work" -> "Needs more data" to Tone.Warn; else -> "Learning" to Tone.Info
    }
    AppCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Predictions", style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary, modifier = Modifier.weight(1f))
            Tag(label, toneColor(tone))
        }
        Text(p.s("message"), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        Spacer(Modifier.height(Space.md))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.xl), verticalAlignment = Alignment.CenterVertically) {
            Ring(p.d("week_hit_pct")?.let { (it / 100).toFloat() }, color = AjiriwaColors.Series[0])
            Column(Modifier.weight(1f)) {
                Text("Came within 3 days of our guess", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                Text("Target ${Fmt.pct(p.d("week_target_pct"))}", style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
            }
            Ring(p.d("day_within_pct")?.let { (it / 100).toFloat() }, color = AjiriwaColors.Series[1])
        }
        p.strings("advice").take(2).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary) }
    }
}

@Composable
private fun CustomersCard(ctx: ModuleContext, c: JSONObject) {
    AppCard(onClick = { ctx.navigateTo("customers") }) {
        SectionHeader("Customers")
        KeyValue("People who bought", Fmt.num(c.d("buyers")))
        KeyValue("Came back (repeat)", Fmt.num(c.d("repeat_buyers")))
        KeyValue("Bought in the last 30 days", Fmt.num(c.d("bought_last_30_days")))
        if (c.i("unsaved_contacts") > 0) KeyValue("Not saved on the shop phone", Fmt.num(c.d("unsaved_contacts")), AjiriwaColors.Warning)
    }
}
