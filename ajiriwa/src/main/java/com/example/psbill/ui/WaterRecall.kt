package com.example.psbill.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.psbill.ui.components.Fmt
import com.example.psbill.ui.components.MapPin
import com.example.psbill.ui.components.PinsMap
import com.example.psbill.ui.theme.AjiriwaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/*
 * Filter changes, the orders behind each one, where an order went, and the owner's recall SMS (owner 2026-12-12).
 * Server: app/services/filter_recall.py via /api/v1/water-board/<pid>/filters/windows | /<id>/window | /<id>/recall and
 * /orders/<id>/location. Only the owner's login gets `can_recall`; the server refuses everyone else (staff_fence).
 */

private suspend fun wbCall(base: String, headers: Headers, path: String, body: JSONObject? = null): JSONObject =
    withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$base/api/v1/water-board$path").headers(headers)
        if (body != null) req.post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        com.example.psbill.core.ActivityLog.client.newCall(req.build()).execute().use { r ->
            val j = runCatching { JSONObject(r.body?.string().orEmpty().ifBlank { "{}" }) }.getOrElse { JSONObject() }
            if (!r.isSuccessful) throw IOException(j.optString("error").ifBlank { "Request failed (${r.code})" })
            j
        }
    }

private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
private fun JSONObject.str(k: String) = optString(k).takeIf { it.isNotBlank() && it != "null" }

/** Where the water of one order went: learned house (sure / a guess), saved map point, the phone at delivery. */
@Composable
fun OrderWhereSection(base: String, headers: () -> Headers, partnerId: String, orderId: String) {
    if (partnerId.isBlank() || orderId.isBlank()) return
    var loc by remember(orderId) { mutableStateOf<JSONObject?>(null) }
    var recall by remember { mutableStateOf(false) }
    LaunchedEffect(orderId) { loc = runCatching { wbCall(base, headers(), "/$partnerId/orders/$orderId/location") }.getOrNull() }
    val l = loc ?: return
    val house = l.optJSONObject("house")
    val saved = l.optJSONObject("saved")
    val del = l.optJSONObject("delivery")
    val pins = if (!com.example.psbill.core.AppFeatures.now.location) emptyList() else buildList {
        house?.let { add(MapPin(it.optDouble("lat"), it.optDouble("lng"),
            if (it.optBoolean("sure")) "House (learned)" else "House - a guess (${it.optInt("confidence")}%)",
            if (it.optBoolean("sure")) AjiriwaColors.Success else AjiriwaColors.Warning, big = true)) }
        saved?.let { add(MapPin(it.optDouble("lat"), it.optDouble("lng"), "Saved map point", Color(0xFF0EA5E9))) }
        del?.let { add(MapPin(it.optDouble("lat"), it.optDouble("lng"), "Phone at delivery", Color(0xFF7C3AED))) }
    }
    val canRecall = l.optBoolean("can_recall") && l.str("filter_change_id") != null
    if (pins.isEmpty() && !canRecall) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Where the water went", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        if (pins.isNotEmpty()) {
            val track = l.optJSONArray("track").objs().map { it.optDouble("lat") to it.optDouble("lng") }
            PinsMap(pins, Modifier.fillMaxWidth().height(200.dp), path = track, pathColor = Color(0xFF7C3AED))
        }
        l.str("note")?.let {
            Text(it, color = if (house != null && !house.optBoolean("sure")) AjiriwaColors.Warning else AjiriwaColors.TextSecondary, fontSize = 12.sp)
        }
        if (canRecall) OutlinedButton(onClick = { recall = true }, colors = ButtonDefaults.outlinedButtonColors(contentColor = AjiriwaColors.Danger)) {
            Text("Recall water from this filter window…")
        }
    }
    if (recall) RecallDialog(base, headers, partnerId, l.optString("filter_change_id")) { recall = false }
}

/** Every filter change; tap one for the orders that went out with those filters, the km, and (owner) the recall. */
@Composable
fun FilterHistoryDialog(base: String, headers: () -> Headers, partnerId: String, onClose: () -> Unit) {
    var list by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<String?>(null) }
    var order by remember { mutableStateOf<JSONObject?>(null) }
    var recall by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        runCatching { wbCall(base, headers(), "/$partnerId/filters/windows") }.onSuccess { list = it }.onFailure { error = it.message }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = AjiriwaColors.Surface) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Filter changes", Modifier.weight(1f), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Text("Tap a change for the orders that went out with those filters and the km walked.",
                    color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                error?.let { Text(it, color = AjiriwaColors.Danger) }
                val rows = list?.optJSONArray("windows").objs()
                if (list == null && error == null) CircularProgressIndicator()
                if (list != null && rows.isEmpty()) Text("No filter change recorded yet.", color = AjiriwaColors.TextSecondary)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(rows, key = { it.optString("id") }) { w ->
                        val id = w.optString("id")
                        Column(Modifier.fillMaxWidth().clickable { open = if (open == id) null else id }.padding(vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(Fmt.dateTime(w.optString("changed_at")) + (w.str("changed_by")?.let { " · $it" } ?: ""),
                                        color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Text((if (w.optBoolean("running")) "Filters in now" else "Until ${Fmt.dateTime(w.optString("to"))}") +
                                        " · ${w.optDouble("days")} days", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                                }
                                Text("${w.optInt("order_count")} orders ${if (open == id) "▲" else "▼"}", color = AjiriwaColors.Primary, fontSize = 13.sp)
                            }
                            if (open == id) WindowOrders(base, headers, partnerId, id, onOrder = { order = it }, onRecall = { recall = id })
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
    order?.let { o ->
        AlertDialog(onDismissRequest = { order = null }, containerColor = AjiriwaColors.Surface,
            title = { Text((o.str("customer") ?: "Order") + " · " + Fmt.dateTime(o.optString("at"))) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(listOfNotNull(o.str("items"), o.optString("status").lowercase(), o.str("served_by")?.let { "by $it" }).joinToString(" · "),
                    color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                OrderWhereSection(base, headers, partnerId, o.optString("id"))
            } },
            confirmButton = { TextButton(onClick = { order = null }) { Text("Close") } })
    }
    recall?.let { RecallDialog(base, headers, partnerId, it) { recall = null } }
}

@Composable
private fun WindowOrders(base: String, headers: () -> Headers, partnerId: String, changeId: String,
                         onOrder: (JSONObject) -> Unit, onRecall: () -> Unit) {
    var w by remember(changeId) { mutableStateOf<JSONObject?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(changeId) {
        runCatching { wbCall(base, headers(), "/$partnerId/filters/$changeId/window") }.onSuccess { w = it }.onFailure { err = it.message }
    }
    val d = w ?: run { err?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 12.sp) } ?: LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${d.optInt("water_orders")} water orders · ${"%.1f".format(d.optDouble("km", 0.0))} km walked", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
        d.optJSONArray("attendants").objs().forEach { a ->
            Text("  ${a.optString("name")}: ${"%.1f".format(a.optDouble("km", 0.0))} km", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
        }
        d.optJSONArray("recalls").objs().forEach { r ->
            Text("Recall sent ${Fmt.dateTime(r.optString("created_at"))} to ${r.optInt("queued")} customers", color = AjiriwaColors.Warning, fontSize = 12.sp)
        }
        d.optJSONArray("orders").objs().forEach { o ->
            Row(Modifier.fillMaxWidth().clickable { onOrder(o) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${Fmt.clock(o.optString("at"))}  ${o.str("customer") ?: "Walk-in"}", color = if (o.optBoolean("water")) AjiriwaColors.TextPrimary else AjiriwaColors.TextMuted, fontSize = 13.sp)
                    Text(listOfNotNull(Fmt.day(o.optString("at")), o.str("items"), o.str("served_by"), o.optDouble("km").takeIf { !it.isNaN() }?.let { "%.1f km".format(it) })
                        .joinToString(" · "), color = AjiriwaColors.TextMuted, fontSize = 11.sp)
                }
                Text(o.optString("status").lowercase(), color = if (o.optBoolean("water_left")) AjiriwaColors.Success else AjiriwaColors.Warning, fontSize = 11.sp)
            }
        }
        if (d.optJSONArray("orders").objs().isEmpty()) Text("No orders while these filters were in.", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
        if (d.optBoolean("can_recall") && d.optInt("water_orders") > 0) {
            OutlinedButton(onClick = onRecall, colors = ButtonDefaults.outlinedButtonColors(contentColor = AjiriwaColors.Danger)) { Text("Recall SMS…") }
        }
    }
}

/** Owner-only recall: read the list, edit the text, tick "I checked", type RECALL. One SMS per number, once per key. */
@Composable
fun RecallDialog(base: String, headers: () -> Headers, partnerId: String, changeId: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val key = remember { "app-" + UUID.randomUUID().toString().take(18) }
    var pv by remember { mutableStateOf<JSONObject?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    var checked by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun load() = scope.launch {
        runCatching { wbCall(base, headers(), "/$partnerId/filters/$changeId/recall") }
            .onSuccess { pv = it; if (message.isBlank()) message = it.optString("message") }.onFailure { err = it.message }
    }
    LaunchedEffect(changeId) { load() }
    val p = pv
    val word = p?.optString("confirm_word")?.ifBlank { "RECALL" } ?: "RECALL"
    val count = p?.optInt("count") ?: 0
    val again = (p?.optJSONArray("already")?.length() ?: 0) > 0
    AlertDialog(onDismissRequest = { if (!busy) onClose() }, containerColor = AjiriwaColors.Surface,
        title = { Text("Recall SMS to customers", color = AjiriwaColors.Danger, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (p == null) { err?.let { Text(it, color = AjiriwaColors.Danger) } ?: CircularProgressIndicator(); return@Column }
                Text("Goes from your shop phone to every customer below. It cannot be taken back. Water bought " +
                    "${Fmt.dateTime(p.optString("from"))} - ${if (p.optBoolean("running")) "now" else Fmt.dateTime(p.optString("to"))}.",
                    color = AjiriwaColors.Warning, fontSize = 13.sp)
                if (again) Text("A recall was already sent for this window. Sending again texts the same people again.",
                    color = AjiriwaColors.Danger, fontSize = 12.sp)
                OutlinedTextField(value = message, onValueChange = { message = it.take(p.optInt("max_length", 480)) },
                    label = { Text("Message") }, minLines = 3, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text("${message.length}/${p.optInt("max_length", 480)}") })
                Text("$count customer${if (count == 1) "" else "s"} will get it" +
                    (p.optInt("no_phone").takeIf { it > 0 }?.let { " ($it without a number)" } ?: ""),
                    color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                p.optJSONArray("recipients").objs().forEach { r ->
                    Text("${r.str("name") ?: "Customer"} · ${r.optString("phone")} · ${r.optInt("orders")} orders", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { checked = !checked }) {
                    Checkbox(checked = checked, onCheckedChange = { checked = it })
                    Text("I checked the message and the list", fontSize = 13.sp, color = AjiriwaColors.TextPrimary)
                }
                OutlinedTextField(value = typed, onValueChange = { typed = it.take(20) }, label = { Text("Type $word to send") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                err?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(enabled = p != null && count > 0 && checked && message.isNotBlank() && typed.trim().equals(word, true) && !busy,
                colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.Danger), onClick = {
                    busy = true; err = null
                    scope.launch {
                        runCatching {
                            wbCall(base, headers(), "/$partnerId/filters/$changeId/recall", JSONObject().put("message", message)
                                .put("key", key).put("confirm", typed.trim()).put("count", count).put("again", again))
                        }.onSuccess {
                            Toast.makeText(context, if (it.optBoolean("duplicate")) "This recall was already sent"
                                else "Recall SMS queued to ${it.optInt("queued")} customers", Toast.LENGTH_LONG).show()
                            onClose()
                        }.onFailure { err = it.message; load() }
                        busy = false
                    }
                }) { Text(if (busy) "Sending…" else "Send to $count") }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Cancel") } })
}
