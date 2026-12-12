package com.example.psbill.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Space
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Correct a meter reading (owner 2026-12-12, backend meter_correct.py): pick what the PHOTO or the ORDERS say, or type
 * it; the reading before it (with its own photo value) can be corrected instead; the missing litres of the period the
 * reading closes and the one after it, now and after the change. GET|POST /api/v1/stock/<pid>/meter-readings/<id>/correct.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MeterFixSheet(ctx: ModuleContext, readingId: String, onDone: () -> Unit, onDismiss: () -> Unit) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    var id by remember { mutableStateOf(readingId) }
    var base by remember { mutableStateOf<JSONObject?>(null) }
    var preview by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var value by remember(id) { mutableStateOf("") }
    var source by remember(id) { mutableStateOf("typed") }
    var note by remember(id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var done by remember(id) { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val path = "/api/v1/stock/${ctx.partnerId}/meter-readings/$id/correct"

    LaunchedEffect(id, tick) {
        base = null; error = null
        runCatching { api.get(path) }.onSuccess { base = it }.onFailure { error = it.message }
    }
    LaunchedEffect(id, value) {
        preview = null
        val v = value.trim()
        if (v.isEmpty()) return@LaunchedEffect
        delay(450)
        runCatching { api.get("$path?value=" + java.net.URLEncoder.encode(v, "UTF-8")) }
            .onSuccess { preview = it; error = null }.onFailure { error = it.message }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = AjiriwaColors.Surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Space.lg)) {
            Text("Correct this reading", style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary)
            val b = base
            if (b == null) {
                Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                    if (error != null) Text(error ?: "", color = AjiriwaColors.Danger) else CircularProgressIndicator()
                }
                return@Column
            }
            val item = b.obj("item")
            val unit = item.s("unit", "L")
            val mu = item.s("meter_unit")
            val r = b.obj("reading")
            Text("${item.s("name")} · ${Fmt.dateTime(r.s("taken_at"))} · saved as ${Fmt.num(r.d("reading"), 4)} $mu" +
                (r.d("corrected_from")?.let { " (typed ${Fmt.num(it, 4)})" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
            done?.let { Spacer(Modifier.height(Space.sm)); Banner(it, tone = Tone.Good) }

            SectionHeader("What it could be")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                b.arr("options").forEach { o ->
                    val v = o.d("reading") ?: return@forEach
                    val label = when (o.s("source")) { "photo" -> "Photo"; "orders" -> "Orders"; else -> "As typed" } +
                        ": ${Fmt.num(v, 4)}" + (o.d("confidence")?.let { " (${(it * 100).toInt()}%)" } ?: "")
                    FilterChip(selected = source == o.s("source") && value == v.toString(),
                        onClick = { value = v.toString(); source = o.s("source") }, label = { Text(label) })
                }
            }
            Text(b.arr("options").joinToString(" · ") { it.s("note") }, style = MaterialTheme.typography.bodySmall,
                color = AjiriwaColors.TextMuted)

            b.obj("previous")?.let { p ->
                Spacer(Modifier.height(Space.sm))
                val photo = p.d("photo_reading")
                val per = p.obj("period")
                Banner("Previous reading ${Fmt.num(p.d("reading"), 4)} (${Fmt.dateTime(p.s("taken_at"))})",
                    (if (photo != null) "Its photo shows ${Fmt.num(photo, 4)}. " else "No photo value. ") +
                        (per?.let { "Its period: ${missing(it, unit)}. " } ?: "") +
                        "If that one was wrong, correct it first - this reading then adds up by itself.",
                    if (photo != null && photo != p.d("reading")) Tone.Warn else Tone.Info,
                    action = "Correct that one") { id = p.s("id") }
            }

            Spacer(Modifier.height(Space.md))
            OutlinedTextField(value = value, onValueChange = { value = it; source = "typed" }, singleLine = true,
                label = { Text("Correct reading" + if (mu.isNotBlank()) " ($mu)" else "") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = note, onValueChange = { note = it }, singleLine = true,
                label = { Text("Why (optional)") }, modifier = Modifier.fillMaxWidth())
            if (error != null && value.isNotBlank()) Text(error ?: "", color = AjiriwaColors.Danger, style = MaterialTheme.typography.bodySmall)

            val pv = preview
            // owner 2026-12-12: a value that makes a period go backwards is not refused - saved anyway, the gap is
            // kept for Gaps to balance (nothing is balanced automatically)
            val gaps = pv?.arr("gaps").orEmpty()
            if (gaps.isNotEmpty()) Text(gaps.joinToString("; ") { it.s("text") } +
                ". You can still save it: the gap (" + gaps.joinToString { Fmt.litres(it.d("litres") ?: 0.0, unit) } +
                ") is kept under Gaps to balance.", color = Color(0xFF9A3412), style = MaterialTheme.typography.bodySmall)
            SectionHeader(if (pv != null) "Missing litres with ${Fmt.num(pv.d("value"), 4)}" else "Missing litres now")
            val effect = (pv ?: b).arr("effect")
            if (effect.isEmpty()) Text("The first reading has no period before it.", color = AjiriwaColors.TextMuted)
            effect.forEach { e ->
                val now = e.obj("before")
                val after = e.obj("after")
                val shown = if (pv != null) after ?: now else now
                AppCard {
                    Text("${Fmt.num(shown.d("prev_reading"), 4)} → ${Fmt.num(shown.d("reading"), 4)}",
                        style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                    Text("${Fmt.dateTime(shown.s("from"))} → ${Fmt.dateTime(shown.s("to"))}",
                        style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted)
                    KeyValue("Meter counted", Fmt.litres(shown.d("metered"), unit))
                    KeyValue("Orders took", Fmt.litres(shown.d("taken"), unit))
                    KeyValue("Now", missing(now, unit))
                    if (pv != null) KeyValue("After", missing(after, unit), strong = true)
                }
                Spacer(Modifier.height(Space.sm))
            }
            Text("A reading ends one period and starts the next, so moving it shifts water between the two." +
                (if (b.b("latest")) " This is the latest reading: the tanks are corrected by the difference too."
                else " The tanks do not change (the reading after it stays the same).") +
                (pv?.d("ledger_litres")?.takeIf { it != 0.0 }?.let { " Tanks: ${if (it > 0) "+" else ""}${Fmt.litres(it, unit)}." } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted)

            Spacer(Modifier.height(Space.md))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                OutlinedButton(onClick = onDismiss) { Text("Close") }
                Button(enabled = pv != null && !busy && value.isNotBlank(), onClick = {
                    busy = true
                    scope.launch {
                        runCatching {
                            api.post(path, JSONObject().put("reading", value.trim()).put("source", source)
                                .put("note", note).put("confirm", true).put("allow_gap", gaps.isNotEmpty()))
                        }.onSuccess { res ->
                            val c = res.obj("corrected")
                            done = "Reading changed ${Fmt.num(c.d("from"), 4)} → ${Fmt.num(c.d("to"), 4)}" +
                                (c.obj("ledger")?.d("litres")?.let { "; the tanks moved ${Fmt.litres(it, unit)}" } ?: "") + "."
                            value = ""; tick++; onDone()
                        }.onFailure { error = it.message }
                        busy = false
                    }
                }) { Text(if (busy) "Saving…" else if (gaps.isNotEmpty()) "Save anyway (keep the gap)" else "Save the correct reading") }
            }
            Spacer(Modifier.height(Space.xxxl))
        }
    }
}

private fun missing(p: JSONObject?, unit: String): String {
    if (p == null) return "—"
    val m = p.d("missing") ?: return "meter went back"
    val met = p.d("metered") ?: 0.0
    return when {
        kotlin.math.abs(m) <= maxOf(20.0, met * 0.03) -> "adds up (${Fmt.litres(m, unit)})"
        m > 0 -> "${Fmt.litres(m, unit)} missing"
        else -> "${Fmt.litres(-m, unit)} sold over the meter"
    }
}
