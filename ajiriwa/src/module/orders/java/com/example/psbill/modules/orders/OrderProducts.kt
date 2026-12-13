package com.example.psbill.ui.screens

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
import com.example.psbill.ui.components.ProductThumb
import com.example.psbill.ui.theme.AjiriwaColors
import okhttp3.Headers
import org.json.JSONArray
import org.json.JSONObject

/**
 * No products, no delivery and no "paid" (server order_items_predict.needs_products, owner 2026-11-22 / 2026-12-13):
 * Delivered / Mark as paid on an order without products answer 409 NEEDS_PRODUCTS {candidates, merge, message}.
 * The app then opens this picker - the shop's products + bundles (same list as the web order edit, /products
 * ?with_bundles=1), filled in with the predicted basket - saves them with PUT /shop/orders/<id>/items (the web's
 * path: amount, stock check, learning) and runs the action again. Before 2026-12-13 the app showed the 409 as an
 * error, so money-only M-Pesa orders could not be completed on the phone (Fortress Water).
 */
internal data class PickProduct(val id: String, val name: String, val price: Double, val bundle: Boolean, val raw: JSONObject)

/** /products?with_bundles=1 reply -> sellable products A-Z (no deleted, no houses). Pure (tested). */
internal fun pickerProducts(body: String?): List<PickProduct> = runCatching {
    val t = body.orEmpty().trimStart()
    val arr = if (t.startsWith("[")) JSONArray(t) else JSONObject(t.ifBlank { "{}" }).let {
        it.optJSONArray("data") ?: it.optJSONArray("products") ?: it.optJSONArray("items") ?: JSONArray()
    }
    (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        .filter { !it.optBoolean("is_deleted") && it.optString("vertical_type").uppercase() != "HOUSING" && it.optString("id").isNotBlank() }
        .map { p ->
            val price = listOf("price", "selling_price").map { k -> p.optString(k).replace(",", "").toDoubleOrNull() }.firstOrNull { it != null } ?: 0.0
            PickProduct(p.optString("id"), p.optString("name").ifBlank { "Product" }, price,
                p.optBoolean("is_bundle") || p.optBoolean("is_combination"), p)
        }
        .distinctBy { it.id }
        .sortedBy { it.name.lowercase() }
}.getOrDefault(emptyList())

/** A NEEDS_PRODUCTS / predicted-items body -> product id -> quantity of its best guess (empty when none). Pure. */
internal fun predictedQty(body: JSONObject?): Map<String, Int> {
    val c = body?.optJSONArray("candidates")?.optJSONObject(0) ?: return emptyMap()
    val lines = c.optJSONArray("lines") ?: return emptyMap()
    return (0 until lines.length()).mapNotNull { lines.optJSONObject(it) }
        .mapNotNull { l -> l.optString("product_id").takeIf { it.isNotBlank() }?.let { it to l.optInt("quantity", 1).coerceAtLeast(1) } }
        .toMap()
}

/** True when a reply is the server's "add the products first". */
internal fun isNeedsProducts(code: Int, body: String): Boolean =
    code == 409 && runCatching { JSONObject(body).optString("code") == "NEEDS_PRODUCTS" }.getOrDefault(false)

/** "Matches what they paid" / "KSh 20 more than paid" / "Paid KSh 300". Pure. */
internal fun paidLine(total: Double, paid: Double, picked: Boolean): String {
    if (!picked) return if (paid > 0) "Paid KSh ${"%,.0f".format(paid)}" else "Pick the products"
    val diff = Math.round((total - paid) * 100) / 100.0
    return when {
        paid <= 0 -> "Total KSh ${"%,.0f".format(total)}"
        diff == 0.0 -> "KSh ${"%,.0f".format(total)} - matches what they paid"
        diff > 0 -> "KSh ${"%,.0f".format(total)} - KSh ${"%,.0f".format(diff)} more than paid"
        else -> "KSh ${"%,.0f".format(total)} - KSh ${"%,.0f".format(-diff)} less than paid"
    }
}

/**
 * Pick the products of [orderId] (+/- per product, search, predicted basket first), save them, then [onSaved]
 * (the Delivered / Mark as paid that asked for them). [hint] = the 409 body when there is one (saves a call).
 * [start] = the order's current lines (product id -> qty) when editing products of an order that has some.
 */
@Composable
fun OrderProductsDialog(base: String, headers: () -> Headers, orderId: String, action: String,
                        hint: JSONObject? = null, start: Map<String, Int> = emptyMap(),
                        onClose: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    var products by remember(orderId) { mutableStateOf<List<PickProduct>?>(null) }
    var predicted by remember(orderId) { mutableStateOf(hint) }
    var qty by remember(orderId) { mutableStateOf(start.ifEmpty { predictedQty(hint) }) }
    var search by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(orderId) {
        orderCall(base, headers(), "/api/v1/products?page=1&per_page=1000&with_bundles=1", "GET", null) { ok, text, code ->
            if (ok) products = pickerProducts(text) else problem = orderErrorText(text, code)
        }
        orderCall(base, headers(), "/api/v1/shop/orders/$orderId/predicted-items", "GET", null) { ok, text, _ ->
            if (!ok) return@orderCall
            val j = runCatching { JSONObject(text) }.getOrNull() ?: return@orderCall
            predicted = j
            if (qty.isEmpty()) qty = predictedQty(j)
        }
    }
    val list = products.orEmpty()
    val paid = predicted?.optDouble("amount", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
    val picked = list.filter { (qty[it.id] ?: 0) > 0 }
    val total = picked.sumOf { (qty[it.id] ?: 0) * it.price }
    val merge = predicted?.optJSONObject("merge")
    fun bump(id: String, d: Int) { qty = (qty + (id to ((qty[id] ?: 0) + d).coerceAtLeast(0))).filterValues { it > 0 } }

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        containerColor = AjiriwaColors.Surface,
        title = { Text("Add the products", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Order #${orderId.takeLast(6).uppercase()}: pick what the customer took before it is $action.",
                    color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                if (merge != null) {
                    val ids = merge.optJSONArray("orders")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("id") } }.orEmpty()
                    Surface(color = AjiriwaColors.Warning.copy(alpha = 0.15f), shape = MaterialTheme.shapes.small) {
                        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${merge.optString("name").ifBlank { "This customer" }} paid more than once " +
                                "(KSh ${"%,.0f".format(merge.optDouble("total", 0.0))} in all). Merge the orders first.",
                                color = AjiriwaColors.TextPrimary, fontSize = 12.sp)
                            if (ids.size > 1) TextButton(enabled = !busy, onClick = {
                                busy = true
                                orderCall(base, headers(), "/api/v1/shop/orders/merge", "POST",
                                    JSONObject().put("order_ids", JSONArray(ids))) { ok, text, code ->
                                    busy = false
                                    if (!ok) { problem = orderErrorText(text, code); return@orderCall }
                                    Toast.makeText(context, runCatching { JSONObject(text).optString("message") }.getOrNull()
                                        ?.ifBlank { null } ?: "Orders merged", Toast.LENGTH_LONG).show()
                                    onClose()   // the merged order is a new row: the list reloads and the attendant opens it
                                    onSaved()
                                }
                            }) { Text("Merge ${ids.size} orders") }
                        }
                    }
                }
                Text(paidLine(total, paid, picked.isNotEmpty()), fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    color = if (picked.isNotEmpty() && paid > 0 && Math.abs(total - paid) < 0.5) AjiriwaColors.Success else AjiriwaColors.TextPrimary)
                if (predicted?.optJSONArray("candidates")?.length() ?: 0 > 0 && start.isEmpty()) {
                    val c = predicted!!.optJSONArray("candidates")!!
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (0 until minOf(3, c.length())).mapNotNull { c.optJSONObject(it) }.forEach { cand ->
                            AssistChip(onClick = { qty = predictedQty(JSONObject().put("candidates", JSONArray().put(cand))) },
                                label = { Text(cand.optString("label").ifBlank { "Guess" }, fontSize = 11.sp, maxLines = 1) })
                        }
                    }
                }
                OutlinedTextField(value = search, onValueChange = { search = it }, singleLine = true,
                    label = { Text("Search products") }, modifier = Modifier.fillMaxWidth())
                when {
                    products == null && problem == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    list.isEmpty() -> Text("No products in the catalogue yet. The owner adds them under Products.",
                        color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                }
                // picked ones first, then the rest (filtered by the search)
                val shown = list.filter { search.isBlank() || it.name.contains(search, true) }.sortedBy { if ((qty[it.id] ?: 0) > 0) 0 else 1 }
                shown.take(80).forEach { p ->
                    val q = qty[p.id] ?: 0
                    Row(Modifier.fillMaxWidth().clickable { bump(p.id, 1) }, verticalAlignment = Alignment.CenterVertically) {
                        ProductThumb(p.raw, 36.dp)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name + if (p.bundle) "  (bundle)" else "", color = AjiriwaColors.TextPrimary, fontSize = 13.sp,
                                fontWeight = if (q > 0) FontWeight.Bold else FontWeight.Normal)
                            Text("KSh ${"%,.0f".format(p.price)}", color = AjiriwaColors.TextMuted, fontSize = 11.sp)
                        }
                        if (q > 0) {
                            TextButton(onClick = { bump(p.id, -1) }, contentPadding = PaddingValues(0.dp)) { Text("−", fontSize = 18.sp) }
                            Text("$q", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold)
                        }
                        TextButton(onClick = { bump(p.id, 1) }, contentPadding = PaddingValues(0.dp)) { Text("+", fontSize = 18.sp) }
                    }
                }
                problem?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && picked.isNotEmpty(), onClick = {
                busy = true; problem = null
                val items = JSONArray().apply { picked.forEach { put(JSONObject().put("product_id", it.id).put("quantity", qty[it.id])) } }
                orderCall(base, headers(), "/api/v1/shop/orders/$orderId/items", "PUT",
                    JSONObject().put("items", items).put("reason", "Products added before $action")) { ok, text, code ->
                    busy = false
                    if (!ok) { problem = orderErrorText(text, code); return@orderCall }
                    onSaved()
                }
            }) { Text(if (busy) "Saving..." else "Save and continue") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Cancel") } },
    )
}
