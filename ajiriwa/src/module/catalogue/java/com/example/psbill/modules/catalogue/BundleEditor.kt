package com.example.psbill.ui.screens

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.ui.theme.AjiriwaColors
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private val BJSON = "application/json; charset=utf-8".toMediaType()
private val bMain = Handler(Looper.getMainLooper())

private fun bCall(url: String, headers: Headers, method: String, body: JSONObject?, done: (Boolean, String, Int) -> Unit) {
    val b = Request.Builder().url(url).headers(headers)
    if (method == "GET") b.get() else b.method(method, (body ?: JSONObject()).toString().toRequestBody(BJSON))
    com.example.psbill.core.ActivityLog.client.newCall(b.build()).enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { bMain.post { done(false, "No connection: ${e.message}", 0) } }
        override fun onResponse(call: Call, response: Response) {
            val t = response.body?.string().orEmpty(); val ok = response.isSuccessful; val c = response.code
            response.close(); bMain.post { done(ok, t, c) }
        }
    })
}

private fun arr(text: String, vararg keys: String): List<JSONObject> = runCatching {
    val root = JSONObject(text)
    val a = keys.firstNotNullOfOrNull { root.optJSONArray(it) } ?: JSONArray()
    (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}.getOrDefault(emptyList())

/**
 * Bundles (catalogue Parent products with is_combination): see what each holds and add SUPPLIES - seals, non-spill
 * caps, stickers, promo coffee / airtime / cupcakes. A supply is a stock item with a quantity and no price: it leaves
 * stock with the order and counts as a cost of the sale (backend bundles.py). Same as the web's bundle editor.
 */
@Composable
fun BundlesDialog(base: String, headers: () -> Headers, onClose: () -> Unit) {
    val context = LocalContext.current
    var bundles by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var products by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var supplies by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var open by remember { mutableStateOf<JSONObject?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        bCall("$base/api/v1/products/parent-products?per_page=200", headers(), "GET", null) { ok, t, c ->
            if (ok) bundles = arr(t, "data").filter { it.optBoolean("is_combination") } else problem = "Could not load bundles ($c)"
        }
        bCall("$base/api/v1/products?per_page=500", headers(), "GET", null) { ok, t, _ ->
            if (ok) products = arr(t, "data", "products").associate { it.optString("id") to it.optString("name") }
        }
        bCall("$base/api/v1/products/bundle-supplies", headers(), "GET", null) { ok, t, _ -> if (ok) supplies = arr(t, "items") }
    }

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = AjiriwaColors.Surface,
        title = { Text(open?.optString("name") ?: "Bundles", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val b = open
                if (b == null) {
                    if (bundles.isEmpty()) Text("No bundles yet. Make one on the web: Catalogue -> Parent products & bundles.",
                        color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                    bundles.forEach { x ->
                        val items = x.optJSONArray("combination_items") ?: JSONArray()
                        val nSup = (0 until items.length()).count { items.optJSONObject(it)?.optString("type")?.uppercase() == "SUPPLY" }
                        Column(Modifier.fillMaxWidth().clickable { open = x }.padding(vertical = 8.dp)) {
                            Text(x.optString("name"), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                            Text("KSh ${x.optString("selling_price")} · ${items.length() - nSup} items" +
                                (if (nSup > 0) " + $nSup supplies" else ""), color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                        }
                        HorizontalDivider(color = AjiriwaColors.Border)
                    }
                } else {
                    BundleSuppliesEditor(b, products, supplies, onBack = { open = null },
                        addSupply = { name, unit, cat, done ->   // owner 2026-12-12: utility / supply made here
                            bCall("$base/api/v1/products/bundle-supplies", headers(), "POST",
                                JSONObject().put("name", name).put("unit", unit).put("category", cat)) { ok, t, c ->
                                if (ok) runCatching { JSONObject(t).getJSONObject("item") }.getOrNull()?.let { row ->
                                    supplies = supplies.filter { it.optString("id") != row.optString("id") } + row
                                    done(row)
                                } else problem = runCatching { JSONObject(t).optString("error") }.getOrNull()?.ifBlank { null }
                                    ?: if (c == 403) "Only the owner can add supplies." else "Not added ($c)"
                            }
                        }) { newItems ->
                        bCall("$base/api/v1/products/parent-products/${b.optString("id")}", headers(), "PUT",
                            JSONObject().put("combination_items", newItems)) { ok, t, c ->
                            if (ok) { Toast.makeText(context, "Bundle saved", Toast.LENGTH_SHORT).show(); open = null; reload++ }
                            else problem = runCatching { JSONObject(t).let { it.optString("error").ifBlank { it.optString("message") } } }
                                .getOrNull()?.ifBlank { null } ?: if (c == 403) "Only the owner can change bundles." else "Not saved ($c)"
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", color = AjiriwaColors.TextSecondary) } },
    )
    problem?.let { msg ->
        AlertDialog(onDismissRequest = { problem = null }, title = { Text("Bundles") }, text = { Text(msg) },
            confirmButton = { TextButton(onClick = { problem = null }) { Text("OK") } })
    }
}

private data class SupLine(val id: String, val name: String, val unit: String, val qty: Double)

@Composable
private fun BundleSuppliesEditor(bundle: JSONObject, products: Map<String, String>, options: List<JSONObject>,
                                 onBack: () -> Unit,
                                 addSupply: (String, String, String, (JSONObject) -> Unit) -> Unit,
                                 save: (JSONArray) -> Unit) {
    val all = remember(bundle) {
        val a = bundle.optJSONArray("combination_items") ?: JSONArray()
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }
    val others = all.filter { it.optString("type").uppercase() != "SUPPLY" }
    var lines by remember(bundle) {
        mutableStateOf(all.filter { it.optString("type").uppercase() == "SUPPLY" }.map { x ->
            val o = options.firstOrNull { it.optString("id") == x.optString("id") }
            SupLine(x.optString("id"), x.optString("name").ifBlank { o?.optString("name") ?: "Supply" },
                x.optString("unit").ifBlank { o?.optString("unit") ?: "pcs" }, x.optDouble("quantity", 1.0))
        })
    }
    var picking by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newUnit by remember { mutableStateOf("pcs") }
    var newCat by remember { mutableStateOf("utility") }
    Text("In the bundle", color = AjiriwaColors.TextSecondary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    others.forEach { x ->
        val name = if (x.optString("type").uppercase() == "PARENT") "Bundle" else products[x.optString("id")] ?: "Product"
        Text("${"%.0f".format(x.optDouble("quantity", 1.0))} x $name", color = AjiriwaColors.TextPrimary, fontSize = 13.sp)
    }
    Spacer(Modifier.height(4.dp))
    Text("Supplies given with it (no price, a cost of the sale)", color = AjiriwaColors.TextSecondary,
        fontWeight = FontWeight.Bold, fontSize = 13.sp)
    if (lines.isEmpty()) Text("None yet: seals, caps, stickers, promo extras.", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
    lines.forEachIndexed { i, l ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("${l.name} (${l.unit})", color = AjiriwaColors.TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { lines = lines.mapIndexed { j, x -> if (j == i) x.copy(qty = x.qty - 1) else x }.filter { it.qty > 0 } }) { Text("−") }
            Text("%.0f".format(l.qty), color = AjiriwaColors.TextPrimary)
            TextButton(onClick = { lines = lines.mapIndexed { j, x -> if (j == i) x.copy(qty = x.qty + 1) else x } }) { Text("+") }
        }
    }
    if (picking) {
        if (options.isEmpty()) Text("No stock items to give yet: add them under Stock (category supplies or promo).",
            color = AjiriwaColors.TextMuted, fontSize = 12.sp)
        options.filter { o -> lines.none { it.id == o.optString("id") } }.forEach { o ->
            Text("${o.optString("name")} (${o.optString("unit")})", color = AjiriwaColors.Primary, fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth().clickable {
                    lines = lines + SupLine(o.optString("id"), o.optString("name"), o.optString("unit", "pcs"), 1.0)
                    picking = false
                }.padding(vertical = 6.dp))
        }
        Text("Or a new utility / supply", color = AjiriwaColors.TextSecondary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        OutlinedTextField(newName, { newName = it }, label = { Text("Name (e.g. Electricity, Seal)") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(newUnit, { newUnit = it }, label = { Text("Unit") }, singleLine = true, modifier = Modifier.width(90.dp))
            listOf("utility" to "Utility", "supplies" to "Supply", "promo" to "Promo").forEach { (k, l) ->
                FilterChip(selected = newCat == k, onClick = { newCat = k }, label = { Text(l, fontSize = 11.sp) })
            }
        }
        OutlinedButton(enabled = newName.isNotBlank(), onClick = {
            addSupply(newName.trim(), newUnit.trim().ifBlank { "pcs" }, newCat) { row ->
                lines = lines + SupLine(row.optString("id"), row.optString("name"), row.optString("unit", "pcs"), 1.0)
                newName = ""; picking = false
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Add and link") }
    } else OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text("Add supply / utility / extra") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onBack) { Text("Back") }
        Button(onClick = {
            save(JSONArray().apply {
                others.forEach { put(it) }
                lines.forEach { put(JSONObject().put("type", "SUPPLY").put("id", it.id).put("quantity", it.qty)) }
            })
        }, modifier = Modifier.weight(1f)) { Text("Save bundle") }
    }
}
