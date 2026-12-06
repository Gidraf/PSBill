package com.example.psbill.ui.screens

import android.widget.Toast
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
import okhttp3.Headers
import org.json.JSONArray
import org.json.JSONObject

/**
 * Walk-in sale for the attendant: pick the products and how they paid. A walk-in is saved PAID (taken at the shop,
 * never "On my way"); cash gets its own CASH-xxxx receipt number, M-Pesa / bank / card need the reference so the
 * payment is never counted twice. Backend: POST /api/v1/shop/orders/cash-sale (cash_sale.record, order_kinds).
 */
@Composable
fun CashSaleDialog(base: String, headers: () -> Headers, onClose: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    var products by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var qty by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var received by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var method by remember { mutableStateOf("CASH") }
    var ref by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        orderCall(base, headers(), "/api/v1/shop/orders/cash-sale/options", "GET", null) { ok, text, code ->
            loading = false
            if (ok) runCatching {
                val arr = JSONObject(text).optJSONArray("products") ?: JSONArray()
                products = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            } else problem = orderErrorText(text, code)
        }
    }
    val total = products.sumOf { (qty[it.optString("id")] ?: 0) * it.optDouble("price", 0.0) }
    val cash = received.trim().toDoubleOrNull()
    val short = method == "CASH" && cash != null && cash + 0.01 < total
    val needRef = method != "CASH" && ref.isBlank()
    val methods = listOf("CASH" to "Cash", "MPESA" to "M-Pesa", "BANK" to "Bank", "CARD" to "Card")

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        containerColor = AjiriwaColors.Surface,
        title = { Text("Walk-in sale", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (loading) CircularProgressIndicator(color = AjiriwaColors.Primary)
                problem?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 13.sp) }
                if (!loading && products.isEmpty() && problem == null)
                    Text("No products with a price.", color = AjiriwaColors.TextMuted, fontSize = 13.sp)
                products.forEach { p ->
                    val id = p.optString("id")
                    val q = qty[id] ?: 0
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        com.example.psbill.ui.components.ProductThumb(p, 36.dp)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.optString("name"), color = AjiriwaColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("KSh ${"%.0f".format(p.optDouble("price", 0.0))}", color = AjiriwaColors.TextMuted, fontSize = 11.sp)
                        }
                        TextButton(enabled = q > 0, onClick = { qty = qty + (id to (q - 1).coerceAtLeast(0)) }) { Text("−") }
                        Text("$q", color = AjiriwaColors.TextPrimary)
                        TextButton(onClick = { qty = qty + (id to q + 1) }) { Text("+") }
                    }
                }
                Text("Total KSh ${"%.0f".format(total)}", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold)
                Text("Paid how", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    methods.forEach { (code, label) ->
                        FilterChip(selected = method == code, onClick = { method = code }, label = { Text(label, fontSize = 12.sp) })
                    }
                }
                if (method == "CASH") {
                    OutlinedTextField(value = received, onValueChange = { received = it.filter { c -> c.isDigit() || c == '.' } },
                        singleLine = true, label = { Text("Cash received (optional)") }, modifier = Modifier.fillMaxWidth(),
                        supportingText = { Text("A cash receipt number is made for you", fontSize = 11.sp) })
                } else {
                    OutlinedTextField(value = ref, onValueChange = { ref = it.uppercase().filter { c -> !c.isWhitespace() } },
                        singleLine = true, isError = needRef, modifier = Modifier.fillMaxWidth(),
                        label = { Text(when (method) { "MPESA" -> "M-Pesa code"; "BANK" -> "Bank reference"; else -> "Card slip / reference" }) },
                        supportingText = { Text(if (needRef) "Type the reference of this payment" else "Saved on the order", fontSize = 11.sp) })
                }
                if (method == "CASH" && cash != null) Text(
                    if (short) "Short by KSh ${"%.0f".format(total - cash)}" else "Change KSh ${"%.0f".format(cash - total)}",
                    color = if (short) AjiriwaColors.Danger else AjiriwaColors.Success, fontSize = 13.sp)
            }
        },
        confirmButton = {
            Button(enabled = !busy && total > 0 && !short && !needRef, onClick = {
                busy = true; problem = null
                val items = JSONArray()
                qty.filterValues { it > 0 }.forEach { (id, q) -> items.put(JSONObject().put("product_id", id).put("quantity", q)) }
                val body = JSONObject().put("items", items).put("payment_method", method).put("delivered", false).apply {
                    if (method == "CASH" && cash != null) put("received", cash)
                    if (method != "CASH") put("payment_ref", ref.trim())
                }
                orderCall(base, headers(), "/api/v1/shop/orders/cash-sale", "POST", body) { ok, text, code ->
                    busy = false
                    if (ok) {
                        val msg = runCatching { JSONObject(text).optString("message") }.getOrNull().orEmpty()
                        Toast.makeText(context, msg.ifBlank { "Sale saved as paid" }, Toast.LENGTH_SHORT).show()
                        onDone()
                    } else problem = orderErrorText(text, code)
                }
            }, colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.Success)) {
                Text(if (busy) "Saving..." else when (method) { "CASH" -> "Paid cash"; "MPESA" -> "Paid M-Pesa"; "BANK" -> "Paid bank"; else -> "Paid card" } +
                    if (total > 0) " KSh ${"%.0f".format(total)}" else "")
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Close", color = AjiriwaColors.TextSecondary) } },
    )
}
