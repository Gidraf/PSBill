package com.example.psbill.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.core.ModuleContext
import com.example.psbill.ui.theme.AjiriwaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/*
 * Equipment (server: app/services/equipment.py, /api/v1/equipment/<pid>): machines, pumps, UV / RO units, bikes,
 * fridges with their service plan. Overdue first, like the web page. Anyone logs a service (with the receipt photo);
 * only the owner adds equipment or changes a plan (the server refuses attendants: 403 OWNER_ONLY).
 * The EQUIPMENT_SERVICE staff alert (heartbeat notification) opens this screen.
 */

private val JSON_MT = "application/json; charset=utf-8".toMediaType()

private class EquipmentApi(val ctx: ModuleContext) {
    private val base get() = "${ctx.baseUrl}/api/v1/equipment/${ctx.partnerId}"
    private val http get() = com.example.psbill.core.ActivityLog.client

    suspend fun call(req: Request.Builder): JSONObject = withContext(Dispatchers.IO) {
        http.newCall(req.headers(ctx.headers()).build()).execute().use { r ->
            val body = runCatching { JSONObject(r.body?.string().orEmpty().ifBlank { "{}" }) }.getOrDefault(JSONObject())
            if (!r.isSuccessful) throw IOException(body.optString("error").ifBlank {
                if (r.code == 403) "Only the business owner can do this." else "Request failed (${r.code})"
            })
            body
        }
    }

    suspend fun list() = call(Request.Builder().url(base))
    suspend fun detail(id: String) = call(Request.Builder().url("$base/$id"))
    suspend fun create(body: JSONObject) = call(Request.Builder().url(base).post(body.toString().toRequestBody(JSON_MT)))
    suspend fun update(id: String, body: JSONObject) =
        call(Request.Builder().url("$base/$id").patch(body.toString().toRequestBody(JSON_MT)))
    suspend fun odometer(id: String, km: Double) =
        call(Request.Builder().url("$base/$id/odometer").post(JSONObject().put("km", km).toString().toRequestBody(JSON_MT)))

    suspend fun logService(id: String, fields: Map<String, String>, receipt: ByteArray?) = run {
        val mb = MultipartBody.Builder().setType(MultipartBody.FORM)
        fields.forEach { (k, v) -> if (v.isNotBlank()) mb.addFormDataPart(k, v) }
        if (receipt != null) mb.addFormDataPart("receipt", "receipt.jpg", receipt.toRequestBody("image/jpeg".toMediaType()))
        call(Request.Builder().url("$base/$id/services").post(mb.build()))
    }
}

private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
private fun JSONObject.s(k: String): String = if (isNull(k)) "" else optString(k, "")
private fun JSONObject.d(k: String): Double? = if (isNull(k) || !has(k)) null else optDouble(k).takeIf { !it.isNaN() }
private fun num(v: Double?): String = v?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: ""
private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("Africa/Nairobi") }.format(Date())

private fun statusColor(st: String): Color = when (st) {
    "OVERDUE" -> AjiriwaColors.Danger
    "DUE" -> AjiriwaColors.Warning
    "OK" -> AjiriwaColors.Success
    else -> AjiriwaColors.TextMuted
}

private fun statusLabel(due: JSONObject?): String {
    val st = due?.s("status").orEmpty()
    return when (st) {
        "OVERDUE", "DUE" -> due!!.s("message")
        "OK" -> "OK"
        "NO_PLAN" -> "No plan"
        "RETIRED" -> "Retired"
        else -> st
    }
}

@Composable
private fun StatusPill(due: JSONObject?) {
    val c = statusColor(due?.s("status").orEmpty())
    Text(statusLabel(due), color = c, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(c.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 3.dp))
}

@Composable
fun EquipmentScreen(ctx: ModuleContext) {
    val api = remember(ctx.partnerId) { EquipmentApi(ctx) }
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf("") }
    var openId by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<JSONObject?>(null) }   // JSONObject() = new
    var logging by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(ctx.partnerId, reload) {
        if (ctx.partnerId.isBlank()) return@LaunchedEffect
        loading = true
        try { data = api.list(); error = null } catch (e: Exception) { error = e.message ?: "Could not load" }
        loading = false
    }
    val canEdit = data?.optBoolean("can_edit") == true
    val counts = data?.optJSONObject("counts")
    val items = data?.optJSONArray("items").objs().filter { filter.isBlank() || it.optJSONObject("due")?.s("status") == filter }

    openId?.let { id ->
        EquipmentDetail(api, id, canEdit, reloadKey = reload,
            onBack = { openId = null }, onEdit = { editing = it }, onLog = { logging = it })
    } ?: LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Machines, pumps, bikes and their next service", color = AjiriwaColors.TextSecondary, fontSize = 13.sp,
                    modifier = Modifier.weight(1f))
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                if (canEdit) TextButton(onClick = { editing = JSONObject() }) { Text("Add") }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("OVERDUE" to "Overdue", "DUE" to "Due soon", "OK" to "OK", "NO_PLAN" to "No plan").forEach { (k, label) ->
                    FilterChip(selected = filter == k, onClick = { filter = if (filter == k) "" else k },
                        label = { Text("$label ${counts?.optInt(k) ?: 0}") })
                }
            }
        }
        error?.let { item { Text(it, color = AjiriwaColors.Danger) } }
        if (data != null && items.isEmpty()) item {
            Text(if (data?.optJSONArray("items")?.length() == 0)
                "No equipment yet." + (if (canEdit) " Tap Add for each machine, pump, UV / RO unit, bike or fridge and how often it is serviced: you get an alert like the meter reading when a service is due." else " The owner adds it.")
            else "Nothing with this filter.", color = AjiriwaColors.TextSecondary)
        }
        items(items, key = { it.s("id") }) { e ->
            val due = e.optJSONObject("due")
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.Surface)
                    .clickable { openId = e.s("id") }.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.s("name"), fontWeight = FontWeight.SemiBold, color = AjiriwaColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(e.s("kind_label"), e.s("branch_name").ifBlank { null }, due?.s("plan_text")?.ifBlank { null })
                            .joinToString(" · "), fontSize = 12.sp, color = AjiriwaColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    StatusPill(due)
                }
                val last = e.optJSONObject("last_service")
                Text(if (last != null) "Last service ${last.s("service_date")}: ${last.s("work_done")}" else "No service logged yet",
                    fontSize = 12.sp, color = AjiriwaColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (e.s("status") != "RETIRED") TextButton(onClick = { logging = e }, contentPadding = PaddingValues(0.dp)) { Text("Log a service") }
            }
        }
    }

    editing?.let { e ->
        EquipmentForm(e, data?.optJSONArray("kinds").objs(), onClose = { editing = null }) { body, done ->
            scope.launch {
                try {
                    val r = if (e.s("id").isBlank()) api.create(body) else api.update(e.s("id"), body)
                    editing = null; reload++; openId = r.s("id")
                    done(null)
                } catch (ex: Exception) { done(ex.message ?: "Could not save") }
            }
        }
    }
    logging?.let { e ->
        ServiceDialog(e, onClose = { logging = null }) { fields, receipt, done ->
            scope.launch {
                try {
                    api.logService(e.s("id"), fields, receipt)
                    logging = null; reload++
                    done(null)
                } catch (ex: Exception) { done(ex.message ?: "Could not save") }
            }
        }
    }
}

@Composable
private fun EquipmentDetail(api: EquipmentApi, id: String, canEdit: Boolean, reloadKey: Int, onBack: () -> Unit,
                            onEdit: (JSONObject) -> Unit, onLog: (JSONObject) -> Unit) {
    var d by remember { mutableStateOf<JSONObject?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var odo by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    androidx.activity.compose.BackHandler(onBack = onBack)
    LaunchedEffect(id, reloadKey, tick) {
        try { d = api.detail(id); err = null } catch (e: Exception) { err = e.message }
    }
    val x = d
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) { Text("< All equipment") } }
        err?.let { item { Text(it, color = AjiriwaColors.Danger) } }
        if (x == null) { item { CircularProgressIndicator(Modifier.size(24.dp)) }; return@LazyColumn }
        val due = x.optJSONObject("due")
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.Surface).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(x.s("name"), fontWeight = FontWeight.Bold, fontSize = 17.sp, color = AjiriwaColors.TextPrimary, modifier = Modifier.weight(1f))
                    StatusPill(due)
                }
                Text(listOfNotNull(x.s("kind_label"), x.s("branch_name").ifBlank { null }).joinToString(" · "), fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                val plan = due?.s("plan_text").orEmpty()
                Text("Plan: " + plan.ifBlank { "none" } + (due?.s("due_date")?.ifBlank { null }?.let { " · next $it" } ?: "")
                    + (due?.d("km_left")?.let { " · ${num(it)} km left" } ?: ""), fontSize = 13.sp, color = AjiriwaColors.TextPrimary)
                x.optJSONObject("plan")?.s("service_note")?.ifBlank { null }?.let { Text("Service: $it", fontSize = 13.sp, color = AjiriwaColors.TextSecondary) }
                Text("Bought ${x.s("purchase_date").ifBlank { "-" }}" + (x.d("cost")?.let { " · KES ${num(it)}" } ?: "")
                    + x.s("serial").ifBlank { null }?.let { " · $it" }.orEmpty(), fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                x.s("rider_name").ifBlank { null }?.let { Text("Km from $it's phone (GPS)", fontSize = 12.sp, color = AjiriwaColors.TextMuted) }
                x.d("odometer_km")?.let { Text("Odometer ${num(it)} km", fontSize = 12.sp, color = AjiriwaColors.TextMuted) }
                x.s("notes").ifBlank { null }?.let { Text(it, fontSize = 12.sp, color = AjiriwaColors.TextSecondary) }
                Text("Spent on services: KES ${num(x.d("total_service_cost") ?: 0.0)}", fontSize = 12.sp, color = AjiriwaColors.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (x.s("status") != "RETIRED") Button(onClick = { onLog(x) }) { Text("Log a service") }
                    if (canEdit) OutlinedButton(onClick = { onEdit(x) }) { Text("Edit / plan") }
                }
            }
        }
        if (x.s("kind") == "BIKE" || x.s("kind") == "VEHICLE") item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(odo, { odo = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("Odometer now (km)") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                TextButton(enabled = odo.toDoubleOrNull() != null, onClick = {
                    scope.launch {
                        try { api.odometer(id, odo.toDouble()); odo = ""; tick++ } catch (e: Exception) {
                            Toast.makeText(context, e.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }) { Text("Save") }
            }
        }
        item { Text("Service history", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary) }
        val services = x.optJSONArray("services").objs()
        if (services.isEmpty()) item { Text("No service logged yet.", color = AjiriwaColors.TextSecondary) }
        items(services, key = { it.s("id") }) { s ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.Surface).padding(12.dp)) {
                Row {
                    Text(s.s("service_date"), fontWeight = FontWeight.SemiBold, color = AjiriwaColors.TextPrimary, modifier = Modifier.weight(1f))
                    s.d("cost")?.let { Text("KES ${num(it)}", color = AjiriwaColors.TextPrimary) }
                }
                Text(s.s("work_done"), fontSize = 13.sp, color = AjiriwaColors.TextSecondary)
                Text(listOfNotNull(s.s("done_by").ifBlank { null }?.let { "by $it" }, s.d("odometer_km")?.let { "${num(it)} km" },
                    if (s.s("expense_id").isNotBlank()) "in expenses" else null, if (s.optBoolean("has_receipt")) "receipt" else null,
                    s.s("created_by_name").ifBlank { null }?.let { "logged by $it" }).joinToString(" · "),
                    fontSize = 12.sp, color = AjiriwaColors.TextMuted)
            }
        }
    }
}

@Composable
private fun ServiceDialog(e: JSONObject, onClose: () -> Unit, save: (Map<String, String>, ByteArray?, (String?) -> Unit) -> Unit) {
    val context = LocalContext.current
    val bike = e.s("kind") == "BIKE" || e.s("kind") == "VEHICLE" || e.optJSONObject("plan")?.d("service_every_km") != null
    var day by remember { mutableStateOf(today()) }
    var work by remember { mutableStateOf(e.optJSONObject("plan")?.s("service_note").orEmpty()) }
    var cost by remember { mutableStateOf("") }
    var by by remember { mutableStateOf("") }
    var odo by remember { mutableStateOf("") }
    var toExpense by remember { mutableStateOf(true) }
    var receipt by remember { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { receipt = it }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = AjiriwaColors.Surface,
        title = { Text("Service: ${e.s("name")}", color = AjiriwaColors.TextPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(day, { day = it.take(10) }, label = { Text("Date (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(work, { work = it.take(500) }, label = { Text("What was done") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(cost, { cost = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("Cost (KES)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(by, { by = it.take(120) }, label = { Text("Done by (garage / technician)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (bike) OutlinedTextField(odo, { odo = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("Odometer (km)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(toExpense, { toExpense = it })
                    Text("Add the cost to expenses", color = AjiriwaColors.TextPrimary, fontSize = 13.sp)
                }
                TextButton(onClick = { pick.launch("image/*") }) { Text(if (receipt != null) "Receipt photo added" else "Add receipt photo") }
                err?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && work.isNotBlank(), onClick = {
                busy = true
                val bytes = receipt?.let { u -> runCatching { context.contentResolver.openInputStream(u)?.use { it.readBytes() } }.getOrNull() }
                save(mapOf("service_date" to day, "work_done" to work.trim(), "cost" to cost, "done_by" to by.trim(),
                    "odometer_km" to odo, "to_expense" to toExpense.toString()), bytes) { msg -> busy = false; err = msg }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close", color = AjiriwaColors.TextSecondary) } },
    )
}

/** Owner: add / edit a machine and its service plan (the web page has every field). */
@Composable
private fun EquipmentForm(e: JSONObject, kinds: List<JSONObject>, onClose: () -> Unit, save: (JSONObject, (String?) -> Unit) -> Unit) {
    val plan = e.optJSONObject("plan") ?: JSONObject()
    var name by remember { mutableStateOf(e.s("name")) }
    var kind by remember { mutableStateOf(e.s("kind").ifBlank { "MACHINE" }) }
    var bought by remember { mutableStateOf(e.s("purchase_date")) }
    var cost by remember { mutableStateOf(num(e.d("cost"))) }
    var serial by remember { mutableStateOf(e.s("serial")) }
    var months by remember { mutableStateOf(num(plan.d("service_every_months"))) }
    var days by remember { mutableStateOf(num(plan.d("service_every_days"))) }
    var km by remember { mutableStateOf(num(plan.d("service_every_km"))) }
    var note by remember { mutableStateOf(plan.s("service_note")) }
    var retired by remember { mutableStateOf(e.s("status") == "RETIRED") }
    var kindOpen by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val digits = { s: String -> s.filter { c -> c.isDigit() || c == '.' } }
    fun n(s: String): Any = s.toDoubleOrNull() ?: JSONObject.NULL
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = AjiriwaColors.Surface,
        title = { Text(if (e.s("id").isBlank()) "Add equipment" else "Edit ${e.s("name")}", color = AjiriwaColors.TextPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(200) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Box {
                    OutlinedButton(onClick = { kindOpen = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Type: " + (kinds.firstOrNull { it.s("value") == kind }?.s("label") ?: kind))
                    }
                    DropdownMenu(kindOpen, { kindOpen = false }) {
                        kinds.forEach { k -> DropdownMenuItem(text = { Text(k.s("label")) }, onClick = { kind = k.s("value"); kindOpen = false }) }
                    }
                }
                OutlinedTextField(bought, { bought = it.take(10) }, label = { Text("Bought on (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(cost, { cost = digits(it) }, label = { Text("Cost (KES)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(serial, { serial = it.take(120) }, label = { Text("Serial / plate") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Service plan (whichever comes first)", fontWeight = FontWeight.SemiBold, color = AjiriwaColors.TextPrimary, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(months, { months = it.filter(Char::isDigit) }, label = { Text("Months") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                    OutlinedTextField(days, { days = it.filter(Char::isDigit) }, label = { Text("Days") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                    if (kind == "BIKE" || kind == "VEHICLE") OutlinedTextField(km, { km = digits(it) }, label = { Text("Km") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                }
                OutlinedTextField(note, { note = it.take(500) }, label = { Text("What the service is") }, modifier = Modifier.fillMaxWidth())
                if (e.s("id").isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(retired, { retired = it })
                    Text("Retired (no longer used)", color = AjiriwaColors.TextPrimary, fontSize = 13.sp)
                }
                err?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && name.isNotBlank(), onClick = {
                busy = true
                val body = JSONObject().put("name", name.trim()).put("kind", kind)
                    .put("purchase_date", bought.ifBlank { JSONObject.NULL }).put("cost", n(cost))
                    .put("serial", serial.ifBlank { JSONObject.NULL }).put("service_every_months", n(months))
                    .put("service_every_days", n(days)).put("service_every_km", n(km))
                    .put("service_note", note.ifBlank { JSONObject.NULL })
                if (e.s("id").isNotBlank()) body.put("status", if (retired) "RETIRED" else "ACTIVE")
                save(body) { msg -> busy = false; err = msg }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close", color = AjiriwaColors.TextSecondary) } },
    )
}
