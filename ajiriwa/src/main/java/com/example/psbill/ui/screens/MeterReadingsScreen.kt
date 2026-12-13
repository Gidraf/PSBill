package com.example.psbill.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Space
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Meter readings as transactions (GET /api/v1/stock/<pid>/meter-readings?days=30, owner): each reading with the
 * litres the meter counted, what was sold, the water / money gaps; tap one for its orders, M-Pesa and cash
 * (GET .../meter-readings/<id>).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeterReadingsScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    var archived by remember { mutableStateOf(false) }   // readings before the tank's fresh start (audits)
    val res = rememberResource(api, "/api/v1/stock/${ctx.partnerId}/meter-readings?days=30" + if (archived) "&archived=1" else "")
    var open by remember { mutableStateOf<String?>(null) }
    var fix by remember { mutableStateOf<String?>(null) }   // owner: correct a reading (MeterFix.kt)
    var showOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val links = rememberResource(api, "/api/v1/stock/${ctx.partnerId}/water-links")
    ResourceList(res) { r ->
        val unit = r.obj("item").s("unit", "L")
        r.s("message").takeIf { it.isNotBlank() }?.let { item { Banner(it) } }
        val freshAt = r.s("fresh_start_at").takeIf { it.isNotBlank() && it != "null" }
        if (archived) item {
            val hist = r.arr("fresh_starts").reversed()
            Banner("Archived readings (audit)",
                "Before the fresh start" + (freshAt?.let { " on ${Fmt.dateTime(it)}" } ?: "") + ", as they were. Not counted in the current accuracy." +
                    hist.joinToString("") { h ->
                        val b = h.obj("before")
                        "\n${Fmt.dateTime(h.s("at"))}: storage ${b?.d("storage")?.let { Fmt.num(it) } ?: "-"} -> ${Fmt.num(h.d("storage"))} $unit, " +
                            "ready ${b?.d("ready")?.let { Fmt.num(it) } ?: "-"} -> ${Fmt.num(h.d("ready"))} $unit" +
                            (h.d("reading")?.let { ", meter ${b?.d("reading")?.let { x -> Fmt.num(x, 4) } ?: "-"} -> ${Fmt.num(it, 4)}" } ?: "") +
                            (h.s("reason_label").takeIf { it.isNotBlank() && it != "null" }?.let { " · why: $it" } ?: "") +
                            (h.s("note").takeIf { it.isNotBlank() && it != "null" }?.let { " ($it)" } ?: "")
                    },
                Tone.Warn, action = "Back to current") { archived = false }
        } else if (freshAt != null) item {
            // owner 2026-12-12: every fresh start has a reason; the readings before it stay in the list (greyed)
            val why = r.arr("fresh_starts").lastOrNull()?.s("reason_label")?.takeIf { it.isNotBlank() && it != "null" }
            Banner("Counting from the fresh start on ${Fmt.dateTime(freshAt)}" + (why?.let { " · $it" } ?: ""),
                "Readings before it stay below (greyed), not counted in the accuracy.", Tone.Info, action = "Archived readings") { archived = true }
        }
        // water products that take no water: the meter shows their water as unaccounted (owner 2026-12-06)
        val bad = links.data?.let { it.arr("missing") + it.arr("wrong") }.orEmpty()
        if (bad.isNotEmpty()) item {
            Banner("${bad.size} product(s) sell water the stock does not see",
                bad.take(3).joinToString("; ") { "${it.s("name")}: should take ${Fmt.num(it.d("litres"))} $unit" },
                Tone.Bad, action = if (ctx.isAttendant) null else "Link the water") {
                scope.launch {
                    runCatching { api.post("/api/v1/stock/${ctx.partnerId}/water-links") }
                        .onSuccess { links.reload(); res.reload(); android.widget.Toast.makeText(context, "Linked", android.widget.Toast.LENGTH_SHORT).show() }
                        .onFailure { android.widget.Toast.makeText(context, it.message, android.widget.Toast.LENGTH_LONG).show() }
                }
            }
        }
        // orders still open: no water leaves until they are delivered / paid; close or cancel them
        r.obj("open")?.takeIf { it.i("count") > 0 }?.let { o ->
            item {
                Banner("${o.i("count")} open order(s) · ${Fmt.litres(o.d("litres"), unit)} · ${Fmt.kes(o.d("amount"))}",
                    "Water leaves the tank only when an order is delivered or paid. Deliver, add the products or cancel them." +
                        (if (o.i("auto") > 0) " ${o.i("auto")} came from M-Pesa." else "") +
                        (if (o.i("old") > 0) " ${o.i("old")} are older than 12 hours." else ""),
                    if (o.i("old") > 0) Tone.Warn else Tone.Info, action = if (showOpen) "Hide" else "Show them") { showOpen = !showOpen }
            }
            if (showOpen) items(o.arr("orders"), key = { "open-" + it.s("id") }) { x ->
                AppCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("#${x.s("no")} · ${x.s("customer").ifBlank { "No name" }}", style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                            Text(x.s("items").ifBlank { "No products yet" } + " · " + Fmt.dateTime(x.s("t")),
                                style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(Fmt.kes(x.d("amount")), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                            Tag(if (x.b("no_products")) "Add products" else "Deliver or cancel", if (x.b("no_products")) AjiriwaColors.Warning else AjiriwaColors.Primary)
                        }
                    }
                    if (x.b("auto")) Text("From M-Pesa" + (if (x.b("learned_items")) " · their usual order" else ""), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted)
                }
            }
            item {
                TextButton(onClick = {
                    scope.launch {
                        runCatching { api.post("/api/v1/stock/${ctx.partnerId}/meter-readings/reconcile") }
                            .onSuccess { res.reload(); android.widget.Toast.makeText(context, "${it.i("orders")} orders checked, ${it.i("moved")} corrected", android.widget.Toast.LENGTH_LONG).show() }
                            .onFailure { android.widget.Toast.makeText(context, it.message, android.widget.Toast.LENGTH_LONG).show() }
                    }
                }) { Text("Check orders against the stock") }
            }
        }
        r.obj("summary")?.let { s ->
            item {
                KpiRow {
                    KpiCard("Metered", Fmt.litres(s.d("metered_litres"), unit), Modifier.weight(1f).fillMaxHeight(), icon = Icons.Filled.Speed,
                        hint = s.d("sold_litres")?.let { "sold ${Fmt.litres(it, unit)}" })
                    val gap = s.d("unaccounted_litres")
                    KpiCard("Not sold", Fmt.litres(gap, unit), Modifier.weight(1f).fillMaxHeight(), icon = Icons.Filled.WaterDrop,
                        accent = if ((gap ?: 0.0) > 0) AjiriwaColors.Warning else AjiriwaColors.Success,
                        hint = s.d("money_gap")?.let { "money difference ${Fmt.kes(it)}" })
                }
            }
        }
        // owner 2026-12-13: every reading's photo check, for the owner and those given the permission (the server
        // leaves `checks` out for everyone else)
        r.optJSONObject("checks")?.let { c ->
            val red = c.optInt("red"); val amber = c.optInt("amber"); val green = c.optInt("green")
            if (red + amber + green > 0) item {
                Banner("Photo checks: $green correct · $amber to look at · $red need attention",
                    if (red > 0) "Red: the photo shows another reading than the one saved. Open the reading, look at the photo and correct it."
                    else if (amber > 0) "Amber: still being checked, no photo, the photo could not be read, or changed by the attendant."
                    else "Every photo shows the reading that was saved.",
                    if (red > 0) Tone.Bad else if (amber > 0) Tone.Warn else Tone.Good)
            }
        }
        val periods = r.arr("periods")
        if (periods.isEmpty()) item { EmptyNote("No readings yet", "Readings from the daily meter check show here.") }
        items(periods, key = { it.s("id") }) { p ->
            val gap = p.d("unaccounted_litres")
            val fresh = p.s("fresh_start").takeIf { it.isNotBlank() && it != "null" }
            AppCard(onClick = { if (!p.b("baseline")) open = p.s("id") },
                modifier = if (p.b("archived") && !archived) Modifier.alpha(0.55f) else Modifier) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${p.d("prev_reading")?.let { Fmt.num(it, 2) } ?: "—"} → ${Fmt.num(p.d("reading"), 2)}",
                            style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                        Text(Fmt.dateTime(p.s("taken_at")) + (p.s("recorded_by_name").takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    }
                    when {
                        fresh != null -> Tag("Started fresh", AjiriwaColors.Primary)
                        p.b("archived") && p.b("baseline") -> Tag("Archived · first", AjiriwaColors.TextMuted)
                        p.b("baseline") -> Tag(if (freshAt != null && !archived) "Fresh start" else "First reading", AjiriwaColors.TextMuted)
                        gap == null -> {}
                        kotlin.math.abs(gap) < 1 || p.b("water_ok") -> Tag("Balanced", AjiriwaColors.Success)
                        gap > 0 -> Tag("${Fmt.litres(gap, unit)} not sold", AjiriwaColors.Danger)
                        else -> Tag("${Fmt.litres(-gap, unit)} over", AjiriwaColors.Warning)
                    }
                }
                fresh?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.Primary) }
                p.optJSONObject("check")?.let { c -> MeterCheckLine(c) }
                // photo first (owner 2026-12-12): what the AI read, the photo, what was saved, the range allowed
                val ai = p.optJSONObject("ai_read")
                if (ai != null || p.s("photo_url").isNotBlank()) {
                    Spacer(Modifier.height(Space.xs))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        Column(Modifier.weight(1f)) {
                            ai?.d("ai_reading")?.let { Text("AI read ${Fmt.num(it, 4)}", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary) }
                            ai?.d("final_reading")?.let { f ->
                                Text(if (ai.b("edited")) "Edited to ${Fmt.num(f, 4)}" else "Saved as read",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (ai.b("edited")) AjiriwaColors.Warning else AjiriwaColors.Success)
                            }
                            ai?.optJSONObject("range")?.let { rg ->
                                Text("Allowed ${Fmt.num(rg.d("min"), 4)} – ${Fmt.num(rg.d("max"), 4)}",
                                    style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted)
                            }
                            if (ai == null && p.s("ai_status").isNotBlank()) Text("Photo check: ${p.s("ai_status")}",
                                style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted)
                        }
                        p.s("photo_url").takeIf { it.isNotBlank() }?.let { url ->
                            coil.compose.AsyncImage(model = url, contentDescription = "Meter photo",
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.size(width = 96.dp, height = 60.dp)
                                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)))
                        }
                    }
                }
                if (p.i("open_count") > 0) Text("${p.i("open_count")} still open (${Fmt.litres(p.d("open_litres"), unit)})",
                    style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.Warning)
                if (!p.b("baseline")) {
                    Spacer(Modifier.height(Space.xs))
                    Text("${Fmt.litres(p.d("metered_litres"), unit)} metered · ${Fmt.litres(p.d("sold_litres"), unit)} sold · ${p.i("orders_count")} orders · money in ${Fmt.kes(p.d("money_in"))}",
                        style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted)
                }
            }
        }
    }
    open?.let { id ->
        ModalBottomSheet(onDismissRequest = { open = null }, containerColor = AjiriwaColors.Surface) {
            val p = rememberResource(api, "/api/v1/stock/${ctx.partnerId}/meter-readings/$id")
            val d = p.data
            if (d == null) Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                if (p.loading) CircularProgressIndicator() else Text(p.error ?: "", color = AjiriwaColors.Danger)
            } else LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(Space.lg)) {
                if (!ctx.isAttendant) item {
                    OutlinedButton(onClick = { fix = id; open = null }, modifier = Modifier.fillMaxWidth()) {
                        Text("Correct this reading")
                    }
                    Spacer(Modifier.height(Space.md))
                }
                item { PeriodDetail(d) }
            }
        }
    }
    fix?.let { id -> MeterFixSheet(ctx, id, onDone = { res.reload() }, onDismiss = { fix = null }) }
}

@Composable
private fun PeriodDetail(p: JSONObject) {
    val unit = p.s("unit", "L")
    Text("Reading ${Fmt.num(p.d("prev_reading"), 2)} → ${Fmt.num(p.d("reading"), 2)}", style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary)
    Text("${Fmt.dateTime(p.s("prev_at"))} → ${Fmt.dateTime(p.s("taken_at"))}" + (p.d("hours")?.let { " · ${Fmt.num(it)} h" } ?: ""),
        style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
    Spacer(Modifier.height(Space.md))
    p.arr("checks").forEach { c -> Banner(c.s("text"), tone = if (c.s("level") == "warning") Tone.Warn else Tone.Info); Spacer(Modifier.height(Space.sm)) }
    SectionHeader("Water")
    KeyValue("Meter counted", Fmt.litres(p.d("metered_litres"), unit))
    KeyValue("Sold on orders", Fmt.litres(p.d("sold_litres"), unit))
    p.d("returned_litres")?.takeIf { it > 0 }?.let { KeyValue("Recycled", Fmt.litres(it, unit)) }
    p.d("thrown_litres")?.takeIf { it > 0 }?.let { KeyValue("Thrown away", Fmt.litres(it, unit)) }
    val gap = p.d("unaccounted_litres")
    KeyValue("Not accounted for", Fmt.litres(gap, unit), if ((gap ?: 0.0) > 1) AjiriwaColors.Danger else AjiriwaColors.Success, strong = true)
    SectionHeader("Money")
    KeyValue("Expected for the water", Fmt.kes(p.d("expected_money")))
    KeyValue("Orders", "${p.i("orders_count")} · ${Fmt.kes(p.d("orders_total"))}")
    KeyValue("M-Pesa", "${p.i("mpesa_count")} · ${Fmt.kes(p.d("mpesa_total"))}")
    KeyValue("Cash", Fmt.kes(p.d("cash_total")))
    KeyValue("Unpaid", Fmt.kes(p.d("unpaid_total")))
    val mg = p.d("money_gap")
    KeyValue("Money difference", Fmt.kes(mg), if ((mg ?: 0.0) < 0) AjiriwaColors.Danger else AjiriwaColors.Success, strong = true)
    // every list starts collapsed (owner 2026-12-12): the count, tap to see the rows
    val orders = p.arr("orders")
    Collapsed("Orders", orders.size) {
        orders.forEach { o ->
            KeyValue("${Fmt.clock(o.s("t"))}  ${o.s("customer").ifBlank { "#" + o.s("no") }}" + (o.s("items").takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                Fmt.kes(o.d("amount")), if (o.b("cancelled")) AjiriwaColors.TextMuted else AjiriwaColors.TextPrimary)
        }
    }
    val opn = p.arr("open_orders")
    Collapsed("Still open", opn.size) {
        opn.forEach { o -> KeyValue("#${o.s("no")} ${o.s("customer")}" + (if (o.b("no_products")) " · no products" else " · ${Fmt.litres(o.d("litres"), unit)}"),
            Fmt.kes(o.d("amount")), AjiriwaColors.Warning) }
    }
    val dups = p.arr("duplicates")
    Collapsed("Same sale twice?", dups.size) {
        dups.forEach { d -> KeyValue("#${d.s("no")} = #${d.s("same_as")} · ${d.s("customer")}", Fmt.kes(d.d("amount")), AjiriwaColors.Warning) }
    }
    val pays = p.arr("payments")
    Collapsed("M-Pesa", pays.size) {
        pays.forEach { m -> KeyValue("${Fmt.clock(m.s("t"))}  ${m.s("party")}", Fmt.kes(m.d("amount")),
            if (m.s("order_id").isBlank()) AjiriwaColors.Warning else AjiriwaColors.TextPrimary) }
    }
    Spacer(Modifier.height(Space.xxxl))
}

/** A section that shows only "Title (n)" until tapped. */
@Composable
private fun Collapsed(title: String, count: Int, rows: @Composable () -> Unit) {
    if (count == 0) return
    var open by remember(title) { mutableStateOf(false) }
    SectionHeader("$title ($count)", action = if (open) "Hide" else "Show", onAction = { open = !open })
    if (open) rows()
}

/** One reading's photo check (server meter_photos.photo_check): green correct, amber look at it, red needs attention. */
@Composable
internal fun MeterCheckLine(c: org.json.JSONObject) {
    val color = when (c.optString("level")) {
        "green" -> AjiriwaColors.Success
        "red" -> AjiriwaColors.Danger
        else -> AjiriwaColors.Warning
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm),
        modifier = Modifier.padding(top = Space.xs)) {
        Tag(c.optString("label"), color)
        Text(c.optString("text"), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary,
            modifier = Modifier.weight(1f))
    }
}

