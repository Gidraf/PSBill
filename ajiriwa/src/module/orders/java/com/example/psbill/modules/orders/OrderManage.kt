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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

private val JSON = "application/json; charset=utf-8".toMediaType()
private val main = Handler(Looper.getMainLooper())

/** Small async JSON call with the result (ok, body) delivered on the main thread. */
internal fun orderCall(base: String, headers: Headers, path: String, method: String, body: JSONObject?, done: (Boolean, String, Int) -> Unit) {
    val b = Request.Builder().url("$base$path").headers(headers)
    when (method) {
        "GET" -> b.get()
        else -> b.method(method, (body ?: JSONObject()).toString().toRequestBody(JSON))
    }
    com.example.psbill.core.ActivityLog.client.newCall(b.build()).enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { main.post { done(false, "No connection: ${e.message}", 0) } }
        override fun onResponse(call: Call, response: Response) {
            val text = response.body?.string().orEmpty()
            val ok = response.isSuccessful
            val code = response.code
            response.close()
            main.post { done(ok, text, code) }
        }
    })
}

/** Same codes as the backend's cash_sale.CANCEL_REASONS (OTHER needs a note). */
internal val CANCEL_REASONS = listOf(
    "CUSTOMER_CHANGED_MIND" to "Customer changed their mind",
    "NOT_HOME" to "Customer not home / not reachable",
    "DUPLICATE" to "Duplicate order",
    "WRONG_ORDER" to "Wrong products or amount",
    "OUT_OF_STOCK" to "Out of stock",
    "PAID_ON_ANOTHER" to "Paid on another order",
    "TEST" to "Test order",
    "OTHER" to "Other (write why)",
)

private data class Line(val productId: String, val name: String, val qty: Int, val price: Double)

/**
 * Everything the web order drawer does: items (edit with reason, stock-checked),
 * record payment (cash / M-Pesa code), reschedule delivery, cancel.
 */
@Composable
fun OrderManageDialog(base: String, headers: () -> Headers, order: JSONObject, onClose: () -> Unit, onChanged: () -> Unit,
                      startTab: Int = 0) {
    val context = LocalContext.current
    val orderId = order.optString("id")
    var tab by remember { mutableIntStateOf(startTab) }
    var detail by remember { mutableStateOf<JSONObject?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var cancelReason by remember { mutableStateOf("") }
    var cancelNote by remember { mutableStateOf("") }
    // 409 NEEDS_PRODUCTS (Mark as paid / Paid cash on an order without products): the 409 body + what to run after
    var productsAsk by remember { mutableStateOf<Pair<JSONObject?, () -> Unit>?>(null) }
    var pickList by remember { mutableStateOf(false) }   // Items tab: choose from the whole catalogue (+ bundles)

    fun reload() = orderCall(base, headers(), "/api/v1/shop/orders/$orderId", "GET", null) { ok, text, code ->
        if (ok) detail = runCatching { JSONObject(text) }.getOrNull()?.let { it.optJSONObject("order") ?: it }
        else problem = orderErrorText(text, code)
    }
    LaunchedEffect(orderId) { reload() }
    val d = detail ?: order
    val status = d.optString("status", "PENDING").uppercase()
    val editable = status == "PENDING" || status == "PROCESSING"

    fun done(ok: Boolean, text: String, code: Int, msg: String, retry: (() -> Unit)? = null) {
        busy = false
        if (ok) { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show(); reload(); onChanged() }
        else if (retry != null && isNeedsProducts(code, text)) productsAsk = runCatching { JSONObject(text) }.getOrNull() to retry
        else problem = orderErrorText(text, code)
    }
    fun paidCash() {
        busy = true
        orderCall(base, headers(), "/api/v1/shop/orders/cash-sale", "POST",
            JSONObject().put("order_id", orderId)) { ok, t, c -> done(ok, t, c, "Paid cash, delivered", ::paidCash) }
    }
    fun markDelivered() {
        busy = true
        orderCall(base, headers(), "/api/v1/shop/orders/$orderId/status", "POST", JSONObject().put("status", "DELIVERED")) { ok, t, c ->
            done(ok, t, c, "Marked delivered", ::markDelivered)
        }
    }
    fun markPaid(method: String, amount: Double, codeTxt: String) {
        busy = true
        orderCall(base, headers(), "/api/v1/shop/orders/$orderId/payment", "POST", JSONObject().apply {
            put("method", method); put("amount", amount)
            if (codeTxt.isNotBlank()) put("transaction_code", codeTxt.trim().uppercase())
        }) { ok, t, c -> done(ok, t, c, "Marked as paid") { markPaid(method, amount, codeTxt) } }
    }
    // after the product picker (owner 2026-12-13): the order is read again so the products show, then what was picked
    fun afterProducts(next: String, then: (() -> Unit)? = null) {
        Toast.makeText(context, "Products saved", Toast.LENGTH_SHORT).show()
        tab = 0; reload(); onChanged()
        val auto = autoMpesaCode(d)
        when (next) {
            // paid by M-Pesa from the SMS: marked paid with that code at once; else the payment form
            "paid" -> if (then != null) then() else if (auto != null)
                markPaid("MPESA", orderBalance(d).takeIf { it > 0 } ?: d.optDouble("amount", 0.0), auto) else tab = 1
            "delivered" -> markDelivered()
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = AjiriwaColors.Surface,
        title = { Text("Manage order #${orderId.takeLast(6).uppercase()}", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp, containerColor = AjiriwaColors.Surface) {
                    listOf("Items", "Payment", "Schedule", "Cancel", "Rider pay").forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t, fontSize = 12.sp) }) }
                }
                Text("Status: $status · KSh ${d.optString("amount")}", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                bundleSuppliesText(d.optJSONArray("item"))?.let {
                    Text(it, color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                }
                riderPayOf(d)?.let { rp ->
                    Text("Rider paid KSh ${"%.0f".format(rp.optDouble("amount", 0.0))}" +
                        (rp.optString("rider_name").takeIf { it.isNotBlank() && it != "null" }?.let { " to $it" } ?: ""),
                        color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                }
                // the customer's rating of this order (link / SMS / WhatsApp reply), drawn only when there is one
                com.example.psbill.ui.FeedbackRating(base, headers, d.optString("partner_id"), orderId = orderId)
                // map of where the water went + the owner's recall for its filter window (water shops; nothing otherwise)
                com.example.psbill.ui.OrderWhereSection(base, headers, d.optString("partner_id"), orderId)
                if (editable) {
                    // One tap: the customer paid this order in cash -> paid + delivered (cash_sale with order_id);
                    // without products the picker opens first (409 NEEDS_PRODUCTS), then it runs again
                    val auto = autoMpesaCode(d)
                    Button(enabled = !busy, onClick = {
                        val go: () -> Unit = if (auto != null) ::markDelivered else ::paidCash
                        if ((d.optJSONArray("item")?.length() ?: 0) == 0) productsAsk = null to go else go()
                    }, colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.Success), modifier = Modifier.fillMaxWidth()) {
                        // an order paid by M-Pesa (found from the SMS) is never turned into cash
                        Text(if (auto != null) "Paid by M-Pesa ($auto) - deliver" else "Paid cash - deliver")
                    }
                }
                when (tab) {
                    0 -> {
                        if (editable) Button(enabled = !busy, onClick = { pickList = true }, modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.Primary)) {
                            Text(if ((d.optJSONArray("item")?.length() ?: 0) == 0) "Add the products" else "Choose products from the list")
                        }
                        ItemsEditor(base, headers, d, editable, busy) { items, reason ->
                            busy = true
                            orderCall(base, headers(), "/api/v1/shop/orders/$orderId/items", "PUT",
                                JSONObject().put("items", items).put("reason", reason)) { ok, t, c -> done(ok, t, c, "Items updated") }
                        }
                    }
                    1 -> PaymentForm(d, busy) { method, amount, codeTxt -> markPaid(method, amount, codeTxt) }
                    2 -> RescheduleForm(d, busy) { iso ->
                        busy = true
                        orderCall(base, headers(), "/api/v1/shop/orders/$orderId/reschedule", "PATCH",
                            JSONObject().put("scheduled_delivery_date", iso)) { ok, t, c -> done(ok, t, c, "Delivery rescheduled") }
                    }
                    3 -> {
                        Text("Cancelling returns the stock taken by this order and tells the customer if status SMS are on.",
                            color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                        Text("Why is it cancelled?", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        CANCEL_REASONS.forEach { (code, label) ->
                            Row(Modifier.fillMaxWidth().clickable { cancelReason = code }, verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = cancelReason == code, onClick = { cancelReason = code })
                                Text(label, color = AjiriwaColors.TextPrimary, fontSize = 13.sp)
                            }
                        }
                        OutlinedTextField(value = cancelNote, onValueChange = { cancelNote = it.take(300) },
                            label = { Text(if (cancelReason == "OTHER") "Write why (required)" else "Note (optional)") },
                            modifier = Modifier.fillMaxWidth())
                        val reasonOk = cancelReason.isNotBlank() && (cancelReason != "OTHER" || cancelNote.trim().length >= 3)
                        Button(enabled = editable && !busy && reasonOk, onClick = {
                            busy = true
                            orderCall(base, headers(), "/api/v1/shop/orders/$orderId/status", "PATCH",
                                JSONObject().put("status", "CANCELLED").put("cancel_reason", cancelReason).apply {
                                    if (cancelNote.isNotBlank()) put("cancel_note", cancelNote.trim())
                                }) { ok, t, c -> done(ok, t, c, "Order cancelled") }
                        }, colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.Danger), modifier = Modifier.fillMaxWidth()) {
                            Text("Cancel this order")
                        }
                        if (!editable) Text("Only pending or processing orders can be cancelled.", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                    }
                    4 -> RiderPayForm(riderPayOf(d), busy, save = { body ->
                        busy = true
                        orderCall(base, headers(), "/api/v1/shop/orders/$orderId/rider-pay", "PUT", body) { ok, t, c -> done(ok, t, c, "Rider pay saved") }
                    }, remove = {
                        busy = true
                        orderCall(base, headers(), "/api/v1/shop/orders/$orderId/rider-pay", "DELETE", null) { ok, t, c -> done(ok, t, c, "Rider pay removed") }
                    })
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", color = AjiriwaColors.TextSecondary) } },
    )
    if (pickList) {
        OrderProductsDialog(base, headers, orderId, "saved", start = currentQty(d.optJSONArray("item")), onClose = { pickList = false },
            onSaved = { next -> pickList = false; afterProducts(next) })
    }
    productsAsk?.let { (hint, then) ->
        OrderProductsDialog(base, headers, orderId, "marked paid", hint = hint, onClose = { productsAsk = null },
            onSaved = { next -> productsAsk = null; afterProducts(next, then) })
    }
    problem?.let { msg ->
        AlertDialog(
            onDismissRequest = { problem = null },
            title = { Text("Not saved") },
            text = { Text(msg, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { problem = null }) { Text("OK") } },
        )
    }
}

@Composable
private fun ItemsEditor(base: String, headers: () -> Headers, order: JSONObject, editable: Boolean, busy: Boolean, save: (JSONArray, String) -> Unit) {
    val start = remember(order.optString("id"), order.optString("amount")) {
        val arr = order.optJSONArray("item") ?: JSONArray()
        // parts of a bundle (bundle_id on the line) fold back into one bundle row; the server expands it again
        val seen = mutableSetOf<String>()
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull {
            val bid = it.optString("bundle_id")
            if (bid.isNotBlank() && bid != "null") {
                if (!seen.add(bid + "|" + it.optString("bundle_line"))) null
                else Line(bid, it.optString("bundle_name").ifBlank { "Bundle" }, it.optInt("bundle_qty", 1),
                    it.optDouble("bundle_unit_price", 0.0).takeIf { p -> !p.isNaN() } ?: 0.0)
            } else Line(it.optString("product_id"), it.optString("product_name", it.optString("name")), it.optInt("quantity", 1), it.optDouble("unit_price", 0.0).takeIf { p -> !p.isNaN() } ?: 0.0)
        }
    }
    var lines by remember(start) { mutableStateOf(start) }
    var reason by remember { mutableStateOf("") }
    var products by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    LaunchedEffect(editable) {
        if (editable) orderCall(base, headers(), "/api/v1/products?limit=200&with_bundles=1", "GET", null) { ok, text, _ ->
            if (ok) runCatching {
                val root = if (text.trimStart().startsWith("[")) JSONObject().put("products", JSONArray(text)) else JSONObject(text)
                val arr = root.optJSONArray("products") ?: root.optJSONArray("data") ?: root.optJSONArray("items") ?: JSONArray()
                products = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            }
        }
    }
    lines.forEachIndexed { i, l ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(l.name.ifBlank { "Product" }, color = AjiriwaColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                if (l.price > 0) Text("KSh ${"%.0f".format(l.price)} each", color = AjiriwaColors.TextMuted, fontSize = 11.sp)
            }
            if (editable) {
                TextButton(onClick = { lines = lines.mapIndexed { j, x -> if (j == i) x.copy(qty = (x.qty - 1).coerceAtLeast(0)) else x }.filter { it.qty > 0 } }) { Text("−") }
                Text("${l.qty}", color = AjiriwaColors.TextPrimary)
                TextButton(onClick = { lines = lines.mapIndexed { j, x -> if (j == i) x.copy(qty = x.qty + 1) else x } }) { Text("+") }
            } else Text("× ${l.qty}", color = AjiriwaColors.TextPrimary)
        }
    }
    if (!editable) { Text("Delivered / cancelled orders can't be edited.", color = AjiriwaColors.TextMuted, fontSize = 12.sp); return }
    OutlinedTextField(value = search, onValueChange = { search = it }, singleLine = true, label = { Text("Add a product") }, modifier = Modifier.fillMaxWidth())
    if (search.isNotBlank()) {
        products.filter { it.optString("name").contains(search, true) }.take(6).forEach { p ->
            Text(p.optString("name"), color = AjiriwaColors.Primary, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().clickable {
                val id = p.optString("id")
                lines = if (lines.any { it.productId == id }) lines.map { if (it.productId == id) it.copy(qty = it.qty + 1) else it }
                else lines + Line(id, p.optString("name"), 1, p.optDouble("price", 0.0).takeIf { v -> !v.isNaN() } ?: 0.0)
                search = ""
            }.padding(vertical = 6.dp))
        }
    }
    OutlinedTextField(value = reason, onValueChange = { reason = it }, label = { Text("Reason for the change (required)") }, modifier = Modifier.fillMaxWidth())
    Button(enabled = !busy && reason.isNotBlank() && lines.isNotEmpty() && lines != start, modifier = Modifier.fillMaxWidth(), onClick = {
        save(JSONArray().apply { lines.forEach { put(JSONObject().put("product_id", it.productId).put("quantity", it.qty)) } }, reason.trim())
    }) { Text("Save items") }
}

/** The order's lines as product (or bundle) id -> quantity; a bundle's parts fold back into the bundle. Pure. */
internal fun currentQty(items: JSONArray?): Map<String, Int> {
    if (items == null) return emptyMap()
    val out = linkedMapOf<String, Int>()
    val seen = mutableSetOf<String>()
    for (i in 0 until items.length()) {
        val it = items.optJSONObject(i) ?: continue
        val bid = it.optString("bundle_id")
        if (bid.isNotBlank() && bid != "null") {
            if (seen.add(bid + "|" + it.optString("bundle_line"))) out[bid] = (out[bid] ?: 0) + it.optInt("bundle_qty", 1)
        } else it.optString("product_id").takeIf { p -> p.isNotBlank() }?.let { p -> out[p] = (out[p] ?: 0) + it.optInt("quantity", 1) }
    }
    return out
}

/** What is still owed: amount - paid (order_metadata.paid_total / transactionResponse.total_paid). Pure (tested). */
internal fun orderBalance(order: JSONObject): Double {
    val amount = order.optString("amount").replace(",", "").toDoubleOrNull() ?: 0.0
    val meta = order.optJSONObject("order_metadata") ?: order.optJSONObject("metadata")
    val tr = order.optJSONObject("transactionResponse")
    val paid = maxOf(meta?.optDouble("paid_total", 0.0)?.takeIf { !it.isNaN() } ?: 0.0,
        tr?.optDouble("total_paid", 0.0)?.takeIf { !it.isNaN() } ?: 0.0)
    return maxOf(0.0, Math.round((amount - paid) * 100) / 100.0)
}

/** Mark as paid: Cash / M-Pesa (code, matched with the SMS) / Other, the amount still owed filled in. */
@Composable
private fun PaymentForm(order: JSONObject, busy: Boolean, save: (String, Double, String) -> Unit) {
    val balance = orderBalance(order)
    val auto = autoMpesaCode(order)
    var amount by remember(balance) { mutableStateOf(if (balance > 0) "%.0f".format(balance) else order.optString("amount")) }
    if (auto != null) {
        // found from the M-Pesa SMS (owner 2026-12-13): it is M-Pesa with this code - never cash, nothing to type
        Text("Paid by M-Pesa: $auto", color = AjiriwaColors.Success, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text(if (balance > 0) "Still to pay: KSh ${"%,.0f".format(balance)}" else "Fully paid",
            color = if (balance > 0) AjiriwaColors.TextPrimary else AjiriwaColors.Success, fontSize = 13.sp)
        Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
            save("MPESA", amount.toDoubleOrNull()?.takeIf { it > 0 } ?: order.optDouble("amount", 0.0), auto)
        }) { Text("Mark as paid (M-Pesa $auto)") }
        return
    }
    var method by remember { mutableStateOf(order.optString("payment_method").uppercase().takeIf { it in listOf("CASH", "MPESA", "OTHER") } ?: "CASH") }
    var code by remember { mutableStateOf("") }
    val codes = (order.optJSONObject("order_metadata")?.optJSONArray("mpesa_codes"))?.let { a -> (0 until a.length()).map { a.optString(it) } }
        .orEmpty().filter { it.isNotBlank() && it != "null" && !it.startsWith("CASH-") } +
        listOfNotNull(order.optString("mpesa_receipt").takeIf { it.isNotBlank() && it != "null" })
    if (codes.isNotEmpty()) Text("M-Pesa on this order: ${codes.distinct().joinToString(", ")}", color = AjiriwaColors.Success, fontSize = 13.sp)
    Text(if (balance > 0) "Still to pay: KSh ${"%,.0f".format(balance)}" else "Fully paid",
        color = if (balance > 0) AjiriwaColors.TextPrimary else AjiriwaColors.Success, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("CASH" to "Cash", "MPESA" to "M-Pesa", "OTHER" to "Other").forEach { (m, label) ->
            FilterChip(selected = method == m, onClick = { method = m }, label = { Text(label) })
        }
    }
    OutlinedTextField(value = amount, onValueChange = { amount = it.filter { c -> c.isDigit() || c == '.' } }, singleLine = true,
        label = { Text("Amount (KSh)") }, modifier = Modifier.fillMaxWidth())
    if (method != "CASH") OutlinedTextField(value = code, onValueChange = { code = it.uppercase().filter { c -> c.isLetterOrDigit() || c == '-' }.take(20) },
        singleLine = true, label = { Text(if (method == "MPESA") "M-Pesa code" else "Reference (optional)") }, modifier = Modifier.fillMaxWidth())
    val amt = amount.toDoubleOrNull()
    Button(enabled = !busy && amt != null && amt > 0 && (method != "MPESA" || code.length >= 8), modifier = Modifier.fillMaxWidth(),
        onClick = { save(method, amt ?: 0.0, code) }) { Text("Mark as paid") }
    Text("Orders without products ask for the products first, like delivering.", color = AjiriwaColors.TextMuted, fontSize = 11.sp)
}

@Composable
private fun RescheduleForm(order: JSONObject, busy: Boolean, save: (String) -> Unit) {
    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }
    val initial = remember {
        Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 10); set(Calendar.MINUTE, 0) }.time
    }
    var text by remember { mutableStateOf(fmt.format(initial)) }
    order.optString("scheduled_delivery_date").takeIf { it.isNotBlank() && it != "null" }?.let {
        Text("Currently: ${it.take(16).replace('T', ' ')} UTC", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Today 5pm" to (0 to 17), "Tomorrow 10am" to (1 to 10), "In 2 days" to (2 to 10)).forEach { (label, v) ->
            AssistChip(onClick = {
                text = fmt.format(Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, v.first); set(Calendar.HOUR_OF_DAY, v.second); set(Calendar.MINUTE, 0) }.time)
            }, label = { Text(label, fontSize = 11.sp) })
        }
    }
    OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, label = { Text("Deliver at (YYYY-MM-DD HH:mm)") }, modifier = Modifier.fillMaxWidth())
    val parsed = runCatching { fmt.parse(text) }.getOrNull()
    Button(enabled = !busy && parsed != null, modifier = Modifier.fillMaxWidth(), onClick = {
        // phone local time → ISO with offset; the server stores UTC
        val off = java.util.TimeZone.getDefault().getOffset(parsed!!.time) / 60_000
        val sign = if (off < 0) "-" else "+"
        save(SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(parsed) + "%s%02d:%02d".format(sign, Math.abs(off) / 60, Math.abs(off) % 60))
    }) { Text("Reschedule delivery") }
}

/** The order's rider pay (order_metadata.rider_pay, backend rider_pay.py), or null. */
internal fun riderPayOf(order: JSONObject): JSONObject? =
    (order.optJSONObject("order_metadata") ?: order.optJSONObject("metadata"))?.optJSONObject("rider_pay")

/** "Given with the bundle: 2 pcs Seal, 1 pcs Cupcake" from the lines' bundle_supplies (no price, a cost), or null. */
internal fun bundleSuppliesText(items: JSONArray?): String? {
    if (items == null) return null
    val seen = mutableSetOf<String>()
    val sum = linkedMapOf<String, Triple<String, String, Double>>()
    for (i in 0 until items.length()) {
        val ln = items.optJSONObject(i) ?: continue
        val sup = ln.optJSONArray("bundle_supplies") ?: continue
        if (!seen.add(ln.optString("bundle_id") + "|" + ln.optString("bundle_line"))) continue
        val bq = ln.optDouble("bundle_qty", 1.0).takeIf { !it.isNaN() } ?: 1.0
        for (j in 0 until sup.length()) {
            val x = sup.optJSONObject(j) ?: continue
            val id = x.optString("item_id")
            val prev = sum[id]
            val q = (x.optDouble("quantity", 0.0).takeIf { !it.isNaN() } ?: 0.0) * bq
            sum[id] = Triple(x.optString("name"), x.optString("unit", "pcs"), (prev?.third ?: 0.0) + q)
        }
    }
    if (sum.isEmpty()) return null
    return "Given with the bundle: " + sum.values.joinToString(", ") { "${"%.0f".format(it.third)} ${it.second} ${it.first}" }
}

/** Pay for delivery: amount, rider, cash or M-Pesa + code. Saved as one expense for the order; Remove voids it. */
@Composable
private fun RiderPayForm(current: JSONObject?, busy: Boolean, save: (JSONObject) -> Unit, remove: () -> Unit) {
    fun s(k: String) = current?.optString(k)?.takeIf { it.isNotBlank() && it != "null" } ?: ""
    var amount by remember(current) { mutableStateOf(current?.optDouble("amount")?.takeIf { !it.isNaN() }?.let { "%.0f".format(it) } ?: "") }
    var name by remember(current) { mutableStateOf(s("rider_name")) }
    var phone by remember(current) { mutableStateOf(s("rider_phone")) }
    var method by remember(current) { mutableStateOf(s("method").ifBlank { "CASH" }) }
    var code by remember(current) { mutableStateOf(s("ref")) }
    Text("What the rider was paid for this delivery. It is saved as an expense for the order.",
        color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
    OutlinedTextField(value = amount, onValueChange = { amount = it.filter { c -> c.isDigit() || c == '.' } }, singleLine = true,
        label = { Text("Amount (KSh)") }, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = name, onValueChange = { name = it.take(120) }, singleLine = true, label = { Text("Rider name") }, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = phone, onValueChange = { phone = it.take(20) }, singleLine = true, label = { Text("Rider phone") }, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("CASH", "MPESA").forEach { m -> FilterChip(selected = method == m, onClick = { method = m }, label = { Text(if (m == "MPESA") "M-Pesa" else "Cash") }) }
    }
    if (method == "MPESA") OutlinedTextField(value = code, onValueChange = { code = it.uppercase().take(12) }, singleLine = true,
        label = { Text("M-Pesa code (optional)") }, modifier = Modifier.fillMaxWidth())
    val amt = amount.toDoubleOrNull()
    Button(enabled = !busy && amt != null && amt > 0, modifier = Modifier.fillMaxWidth(), onClick = {
        save(JSONObject().apply {
            put("amount", amt); put("method", method)
            if (name.isNotBlank()) put("rider_name", name.trim())
            if (phone.isNotBlank()) put("rider_phone", phone.trim())
            if (method == "MPESA" && code.isNotBlank()) put("ref", code.trim())
        })
    }) { Text(if (current == null) "Save rider pay" else "Update rider pay") }
    if (current != null) OutlinedButton(enabled = !busy, onClick = remove, modifier = Modifier.fillMaxWidth()) {
        Text("Remove rider pay", color = AjiriwaColors.Danger)
    }
}

/**
 * The M-Pesa code the server found for this order from the SMS (owner 2026-12-13): such an order is M-Pesa and never
 * cash, and nobody types its code. Server field `auto_mpesa_code` (order_kinds.auto_mpesa_code), else the same rule
 * on order_metadata for older servers. Pure (tested).
 */
internal fun autoMpesaCode(order: JSONObject): String? {
    order.optString("auto_mpesa_code").takeIf { it.isNotBlank() && it != "null" }?.let { return it.uppercase() }
    val m = order.optJSONObject("order_metadata") ?: return null
    m.optJSONObject("mpesa")?.optString("txid")?.takeIf { it.isNotBlank() && it != "null" }?.let { return it.uppercase() }
    val tx = order.optString("transactionId").takeIf { it != "null" }.orEmpty().trim().uppercase()
    if (m.optString("source").startsWith("mpesa") && tx.isNotBlank() && !tx.startsWith("CASH-")) return tx
    val pays = m.optJSONArray("payments") ?: return null
    for (i in 0 until pays.length()) {
        val p = pays.optJSONObject(i) ?: continue
        val code = p.optString("txid").takeIf { it != "null" }.orEmpty().trim().uppercase()
        val ch = p.optString("channel").takeIf { it.isNotBlank() && it != "null" }?.lowercase() ?: "mpesa"
        if (code.isNotBlank() && !code.startsWith("CASH-") && p.optString("matched_by") != "staff payment" && ch in setOf("mpesa", "bank")) return code
    }
    return null
}

