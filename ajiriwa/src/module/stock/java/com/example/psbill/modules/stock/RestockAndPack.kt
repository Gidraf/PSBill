package com.example.psbill.modules.stock

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.ui.theme.AjiriwaColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Server calls the two dialogs need (StockFeature.Api, which is private there). */
internal class StockCalls(val get: suspend (String) -> JSONObject, val post: suspend (String, JSONObject) -> JSONObject)

private fun objs(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
private fun n(v: Double): String = if (v.isNaN()) "-" else if (v % 1.0 == 0.0) v.toLong().toString() else String.format(java.util.Locale.US, "%.2f", v)
private fun num(s: String) = s.filter { it.isDigit() || it == '.' }

/**
 * Restock by product (owner 2026-12-06: "not all the products are shown"): EVERY product of the business, linked ones
 * first. Type how many came in; the server works out the stock each one adds (dry run) and saves one restock per stock
 * item. A product not linked yet shows a "Uses" picker (its likely stock item preselected): the owner links it while
 * restocking. Bundles have their own Pack button on the Tanks screen.
 */
@Composable
internal fun RestockProductsDialog(api: StockCalls, isAttendant: Boolean, onDone: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var products by remember { mutableStateOf<List<JSONObject>?>(null) }
    var stockItems by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    val qty = remember { mutableStateMapOf<String, String>() }
    val link = remember { mutableStateMapOf<String, Pair<String, String>>() }   // product -> (item id, per one)
    var q by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<String?>(null) }
    val ref = remember { "app:rp:${UUID.randomUUID()}" }

    LaunchedEffect(Unit) {
        runCatching { api.get("/restock-products") }.onSuccess { r ->
            products = objs(r.optJSONArray("products"))
            stockItems = objs(r.optJSONArray("items"))
            products!!.filter { !it.optBoolean("linked", true) }.forEach { p ->
                p.optJSONObject("suggest")?.let { s -> link[p.optString("id")] = s.optString("item_id") to n(s.optDouble("quantity", 1.0)) }
            }
        }.onFailure { products = emptyList(); preview = it.message }
    }

    fun lines(): JSONArray = JSONArray().apply {
        qty.filter { (it.value.toDoubleOrNull() ?: 0.0) > 0 }.forEach { (id, v) ->
            val p = products?.firstOrNull { it.optString("id") == id }
            val o = JSONObject().put("product_id", id).put("quantity", v)
            if (p != null && !p.optBoolean("linked", true) && !isAttendant) link[id]?.takeIf { it.first.isNotBlank() }?.let {
                o.put("item_id", it.first).put("per_unit", it.second.ifBlank { "1" })
            }
            put(o)
        }
    }
    fun describe(r: JSONObject): String {
        val t = objs(r.optJSONArray("totals")).joinToString("\n") {
            "+${n(it.optDouble("quantity"))} ${it.optString("unit")} ${it.optString("item")}  (${n(it.optDouble("from"))} → ${n(it.optDouble("to"))})"
        }
        val un = objs(r.optJSONArray("unlinked")).joinToString(", ") { it.optString("name") }
        // owner 2026-12-12: bottled water bought ready-made -> its packed stock; refills -> restock the tank
        val rm = objs(r.optJSONArray("ready_made")).joinToString("\n") {
            "+${n(it.optDouble("quantity"))} ${it.optString("item")} ready-made (${n(it.optDouble("from"))} → ${n(it.optDouble("to"))})"
        }
        val refills = objs(r.optJSONArray("skipped")).filter { it.has("reason") }.joinToString(", ") { it.optString("name") }
        return (listOf(t, rm).filter { it.isNotBlank() }.joinToString("\n").ifBlank { "Nothing to add yet." }) +
            (if (rm.isNotBlank()) "\nOur water and empty bottles stay as they are." else "") +
            (if (refills.isNotBlank()) "\nRefills are not restocked as products ($refills): restock the water tank." else "") +
            (if (un.isNotBlank()) "\nNot linked, nothing added: $un" else "")
    }
    val key = qty.entries.joinToString { "${it.key}=${it.value}" } + link.entries.joinToString { "${it.key}=${it.value}" }
    LaunchedEffect(key) {
        if (lines().length() == 0) { preview = null; return@LaunchedEffect }
        delay(400)
        preview = runCatching { describe(api.post("/restock-products", JSONObject().put("dry_run", true).put("lines", lines()))) }
            .getOrElse { it.message }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restock by product") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(q, { q = it }, label = { Text("Find a product") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                when {
                    products == null -> CircularProgressIndicator()
                    products!!.isEmpty() -> Text("No products yet - add them under Products.", fontSize = 13.sp)
                }
                products.orEmpty().filter { q.isBlank() || it.optString("name").contains(q, true) }.forEach { p ->
                    val id = p.optString("id")
                    val linked = p.optBoolean("linked", true)
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(p.optString("name"), fontWeight = FontWeight.SemiBold, color = AjiriwaColors.TextPrimary, fontSize = 14.sp)
                                val parts = objs(p.optJSONArray("parts"))
                                Text(if (linked) "Adds " + parts.joinToString(" + ") { "${n(it.optDouble("quantity"))} ${it.optString("unit")} ${it.optString("item")}" }
                                     else "Not linked to stock", fontSize = 11.sp,
                                    color = if (linked) AjiriwaColors.TextMuted else AjiriwaColors.Warning)
                            }
                            TextButton(onClick = { qty[id] = n(maxOf(0.0, (qty[id]?.toDoubleOrNull() ?: 0.0) - 1)) }) { Text("−") }
                            OutlinedTextField(qty[id] ?: "", { qty[id] = num(it) }, singleLine = true, modifier = Modifier.width(70.dp),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                            TextButton(onClick = { qty[id] = n((qty[id]?.toDoubleOrNull() ?: 0.0) + 1) }) { Text("+") }
                        }
                        if (!linked) {
                            if (isAttendant) Text("Ask the owner to link it to stock first.", fontSize = 11.sp, color = AjiriwaColors.TextMuted)
                            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                val cur = link[id]
                                val name = stockItems.firstOrNull { it.optString("id") == cur?.first }?.optString("name")
                                OutlinedButton(onClick = { picking = id }, modifier = Modifier.weight(1f)) {
                                    Text("Uses: " + (name ?: "pick stock"), fontSize = 12.sp)
                                }
                                OutlinedTextField(cur?.second ?: "1", { link[id] = (cur?.first ?: "") to num(it) }, label = { Text("per one") },
                                    singleLine = true, modifier = Modifier.width(90.dp),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                            }
                        }
                    }
                    HorizontalDivider(color = AjiriwaColors.Border)
                }
                preview?.let {
                    Text("What will be added", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = AjiriwaColors.TextSecondary)
                    Text(it, fontSize = 13.sp, color = AjiriwaColors.TextPrimary)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && lines().length() > 0, onClick = {
                saving = true
                scope.launch {
                    runCatching { api.post("/restock-products", JSONObject().put("dry_run", false).put("client_ref", ref).put("lines", lines())) }
                        .onSuccess { Toast.makeText(context, "Saved.\n" + describe(it), Toast.LENGTH_LONG).show(); onDone() }
                        .onFailure { Toast.makeText(context, it.message ?: "Could not save", Toast.LENGTH_LONG).show() }
                    saving = false
                }
            }) { Text(if (saving) "Saving..." else "Save restock") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
    picking?.let { pid ->
        AlertDialog(onDismissRequest = { picking = null }, title = { Text("One of these uses") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    stockItems.forEach { it2 ->
                        Text("${it2.optString("name")} (${it2.optString("unit")})", color = AjiriwaColors.Primary,
                            modifier = Modifier.fillMaxWidth().clickable {
                                link[pid] = it2.optString("id") to (link[pid]?.second ?: "1"); picking = null
                            }.padding(vertical = 10.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picking = null }) { Text("Cancel") } })
    }
}

/**
 * Pack a bundle ahead (fill + seal 500 x "1L water + seal"): its parts - water (the meter counts it like a sale), the
 * empty bottles, the seals - leave their stock now and the bundle's packed count goes up. A sale then takes only the
 * packed bundle; fewer packed than sold -> the rest is packed at the sale. Server: POST /stock/<pid>/packs.
 */
@Composable
internal fun PackBundleDialog(api: StockCalls, targetId: String, name: String, onDone: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var qty by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<JSONObject?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val ref = remember { "app:pack:${UUID.randomUUID()}" }
    LaunchedEffect(qty) {
        preview = null; problem = null
        if ((qty.toIntOrNull() ?: 0) <= 0) return@LaunchedEffect
        delay(350)
        runCatching { api.post("/packs", JSONObject().put("target_id", targetId).put("quantity", qty).put("preview", true)) }
            .onSuccess { preview = it }.onFailure { problem = it.message }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pack $name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("The water, bottles and seals leave their stock now; a sale then takes only the packed bundle.",
                    fontSize = 12.sp, color = AjiriwaColors.TextSecondary)
                OutlinedTextField(qty, { qty = it.filter { c -> c.isDigit() } }, label = { Text("How many packed") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                problem?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 12.sp) }
                preview?.let { p ->
                    objs(p.optJSONArray("parts")).forEach { x ->
                        Row {
                            Text("−${n(x.optDouble("quantity"))} ${x.optString("unit")} ${x.optString("item")}", fontSize = 13.sp,
                                modifier = Modifier.weight(1f), color = AjiriwaColors.TextPrimary)
                            Text("${n(x.optDouble("from"))} → ${n(x.optDouble("to"))}", fontSize = 13.sp,
                                color = if (x.optDouble("short", 0.0) > 0) AjiriwaColors.Warning else AjiriwaColors.TextSecondary)
                        }
                    }
                    if ((p.optJSONArray("short")?.length() ?: 0) > 0)
                        Text("Some parts are short in the records - count them after packing.", fontSize = 12.sp, color = AjiriwaColors.Warning)
                    Text("Packed: ${n(p.optDouble("packed_now"))} → ${n(p.optDouble("packed_after"))}", fontWeight = FontWeight.Bold,
                        color = AjiriwaColors.TextPrimary)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && preview != null, onClick = {
                saving = true
                scope.launch {
                    runCatching { api.post("/packs", JSONObject().put("target_id", targetId).put("quantity", qty).put("client_ref", ref)) }
                        .onSuccess { Toast.makeText(context, "Packed $qty x $name", Toast.LENGTH_LONG).show(); onDone() }
                        .onFailure { Toast.makeText(context, it.message ?: "Could not pack", Toast.LENGTH_LONG).show() }
                    saving = false
                }
            }) { Text(if (saving) "Packing..." else "Pack") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
