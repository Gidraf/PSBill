package com.example.psbill.ui.screens

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.psbill.ui.components.Fmt
import com.example.psbill.ui.components.PillChip
import com.example.psbill.ui.components.PrimaryButton
import com.example.psbill.ui.theme.AjiriwaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Headers
import org.json.JSONObject

/** What the opened order can do; the list screen runs the calls. deliver / processing get method, code, M-Pesa text. */
internal class OrderActions(
    val close: () -> Unit, val onMyWay: () -> Unit,
    val deliver: (String, String, String) -> Unit, val processing: (String, String, String) -> Unit,
    val addProducts: () -> Unit, val manage: (Int) -> Unit, val smsReceipt: () -> Unit,
    val link: () -> Unit, val requestMpesa: () -> Unit,
)

/** The one thing to do next with an order. Pure (tested). */
internal enum class NextStep(val label: String) {
    ADD_PRODUCTS("Add products"), DELIVER("Mark delivered"), GET_PAID("Mark as paid"), NONE("")
}

internal fun nextStep(o: JSONObject): NextStep = when (o.optString("status").trim().uppercase().ifEmpty { "PENDING" }) {
    "PENDING", "PROCESSING" -> if (noProducts(o)) NextStep.ADD_PRODUCTS else NextStep.DELIVER
    "ON_MY_WAY", "PAYMENT_RECEIVED" -> NextStep.DELIVER
    "DELIVERED AWAITING PAYMENTS" -> NextStep.GET_PAID
    else -> NextStep.NONE
}

/** The delivery GPS session ends when the server has accepted Delivered. */
internal fun stopTracking(context: Context) {
    runCatching {
        context.startService(Intent(context, com.example.psbill.DeliveryTrackingService::class.java).apply {
            action = com.example.psbill.DeliveryTrackingService.ACTION_STOP_DELIVERY
        })
    }
}

/** An opened order: what they took first, one button for the next step, everything else under More. */
@Composable
internal fun OrderDetailDialog(base: String, headers: () -> Headers, partnerId: String, order: JSONObject,
                               omwAt: String?, omwBusy: Boolean, act: OrderActions) {
    val context = LocalContext.current
    val id = order.optString("id")
    val status = order.optString("status", "PENDING")
    val customer = orderCustomer(order)
    val phone = order.optString("user_phone").takeIf { it != "null" }.orEmpty()
    val amount = order.optString("amount").ifBlank { order.optString("total_amount", "0") }
    val meta = order.optJSONObject("order_metadata")
    val next = nextStep(order)
    val lines = orderLines(orderItems(order))
    var more by remember(id) { mutableStateOf(false) }
    var payOpen by remember(id) { mutableStateOf(false) }
    var tracking by remember(id) { mutableStateOf(false) }
    fun first(vararg keys: String) = keys.map { order.optString(it) }.firstOrNull { it.isNotBlank() && it != "null" }.orEmpty()
    var method by remember(id) { mutableStateOf(first("payment_method").ifBlank { "CASH" }) }
    var code by remember(id) { mutableStateOf(first("mpesa_receipt", "transactionId")) }
    var details by remember(id) { mutableStateOf(first("mpesa_details")) }

    AlertDialog(
        onDismissRequest = act.close,
        containerColor = AjiriwaColors.Surface,
        title = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(customer, Modifier.weight(1f), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 19.sp, maxLines = 2)
                    PillChip(statusWord(status), statusChipColor(status), showDot = false)
                }
                Text("Order #${id.takeLast(6).uppercase()}", color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(color = AjiriwaColors.SurfaceAlt, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (lines.isEmpty()) Text("No products yet", color = AjiriwaColors.Warning, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        lines.forEach { Text(it, color = AjiriwaColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                        Text(Fmt.kes(orderAmount(order)), color = AjiriwaColors.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        MoneyLine(order)
                    }
                }
                when (next) {
                    NextStep.ADD_PRODUCTS -> PrimaryButton(next.label, act.addProducts)
                    NextStep.DELIVER -> PrimaryButton(next.label, { act.deliver(method, code, details) })
                    NextStep.GET_PAID -> PrimaryButton(next.label, { act.manage(1) })
                    NextStep.NONE -> {}
                }
                if (omwShow(order, omwAt)) OnMyWayButton(omwAt, omwBusy, onClick = act.onMyWay, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp))

                val notes = (order.optString("notes").takeIf { it.isNotBlank() && it != "null" } ?: meta?.optString("notes"))
                    ?.takeIf { it.isNotBlank() && it != "null" && it != "Manual Order" }
                if (notes != null) Text(notes, color = AjiriwaColors.TextSecondary, fontSize = 14.sp)
                if (com.example.psbill.core.AppFeatures.now.location) order.optJSONObject("location_details")?.let { loc ->
                    val lat = loc.optDouble("lat", 0.0).takeIf { !it.isNaN() } ?: 0.0
                    val lng = loc.optDouble("lng", 0.0).takeIf { !it.isNaN() } ?: 0.0
                    val name = listOf("name", "address").map { loc.optString(it) }.firstOrNull { it.isNotBlank() && it != "null" } ?: "Map pin"
                    ActionLine(Icons.Filled.LocationOn, name, "Map") {
                        val uri = loc.optString("maps_url").takeIf { it.startsWith("http") }
                            ?: if (lat != 0.0) "geo:$lat,$lng?q=$lat,$lng" else "https://maps.google.com/?q=${Uri.encode(name)}"
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
                            .onFailure { Toast.makeText(context, "No map app on this phone", Toast.LENGTH_SHORT).show() }
                    }
                }
                if (hasRealCustomer(phone)) ActionLine(Icons.Filled.Call, "+" + phone.filter { it.isDigit() }, "Call") {
                    runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:+" + phone.filter { it.isDigit() }))) }
                }

                TextButton(onClick = { more = !more }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (more) "Less" else "More"); Icon(if (more) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
                }
                if (more) {
                    val open = next != NextStep.NONE
                    if (open && autoMpesaCode(order) == null) {
                        MoreButton("Paid how: " + if (method == "MPESA") "M-Pesa $code" else method.lowercase().replaceFirstChar { it.uppercase() }) { payOpen = !payOpen }
                        if (payOpen) PaymentChoice(base, headers, partnerId, amount, phone, method, code, details,
                            onMethod = { method = it }, onCode = { code = it }, onDetails = { details = it })
                    }
                    if (open && next != NextStep.ADD_PRODUCTS) MoreButton("Change products") { act.manage(0) }
                    if (open && next != NextStep.GET_PAID) MoreButton("Mark as paid") { act.manage(1) }
                    if (open) MoreButton("Ask for M-Pesa payment", act.requestMpesa)
                    if (status.uppercase() == "PENDING") MoreButton("Mark processing") { act.processing(method, code, details) }
                    if (!hasRealCustomer(phone)) MoreButton("Link to a saved contact", act.link)
                    if (open) MoreButton("Change delivery time") { act.manage(2) }
                    if (com.example.psbill.core.AppFeatures.now.location) MoreButton(if (tracking) "Hide delivery map" else "Track this delivery") { tracking = !tracking }
                    if (tracking && com.example.psbill.core.AppFeatures.now.location) OrderTrackingMap(base, headers, id, height = 220)
                    if (com.example.psbill.core.AppFeatures.now.sms) MoreButton("Send receipt by SMS", act.smsReceipt)
                    MoreButton("Print receipt") {
                        com.example.psbill.core.AndroidPrintHelper.printOrderReceipt(context = context, orderId = id, customer = customer,
                            amount = amount, status = status, paymentMethod = method, mpesaCode = code)
                    }
                    if (open) MoreButton("Cancel this order", danger = true) { act.manage(3) }
                }
            }
        },
        confirmButton = { TextButton(onClick = act.close) { Text("Close", color = AjiriwaColors.TextSecondary) } },
    )
}

@Composable
private fun ActionLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = AjiriwaColors.Primary, modifier = Modifier.size(20.dp))
        Text(text, Modifier.weight(1f), color = AjiriwaColors.TextPrimary, fontSize = 14.sp, maxLines = 2)
        Text(action, color = AjiriwaColors.Primary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun MoreButton(label: String, onClick: () -> Unit) = MoreButton(label, danger = false, onClick = onClick)

@Composable
private fun MoreButton(label: String, danger: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
        Text(label, color = if (danger) AjiriwaColors.Danger else AjiriwaColors.TextPrimary, fontSize = 14.sp)
    }
}

/** Cash or M-Pesa with its code; recent M-Pesa messages of the right amount or number are offered. */
@Composable
private fun PaymentChoice(base: String, headers: () -> Headers, partnerId: String, amount: String, phone: String,
                          method: String, code: String, details: String,
                          onMethod: (String) -> Unit, onCode: (String) -> Unit, onDetails: (String) -> Unit) {
    val context = LocalContext.current
    // This phone's own M-Pesa SMS (attendant build); the owner build (no SMS permission, personal phone)
    // shows the M-Pesa messages the attendant phones uploaded to the server instead.
    val options by produceState(initialValue = emptyList<MpesaOption>(), amount, phone) {
        value = withContext(Dispatchers.IO) {
            if (!com.example.psbill.core.AppFeatures.now.sms) emptyList()      // typed by hand: no messages to pick from
            else if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED)
                fetchDeviceMpesaSms(context, amount, phone)
            else fetchServerMpesa(com.example.psbill.core.ActivityLog.client, base, headers(), partnerId, amount, phone)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("CASH" to "Cash", "MPESA" to "M-Pesa").forEach { (k, label) ->
            FilterChip(selected = method == k, onClick = { onMethod(k) }, label = { Text(label) }, modifier = Modifier.weight(1f))
        }
    }
    if (method != "MPESA") return
    OutlinedTextField(value = code, onValueChange = { onCode(it.uppercase().trim()) }, label = { Text("M-Pesa code") },
        modifier = Modifier.fillMaxWidth(), singleLine = true)
    options.sortedByDescending { it.isMatch }.take(3).forEach { opt ->
        Surface(color = if (opt.isMatch) AjiriwaColors.Success.copy(alpha = 0.15f) else AjiriwaColors.SurfaceAlt, shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().clickable { if (opt.txCode.isNotBlank()) onCode(opt.txCode); onDetails(opt.fullBody) }) {
            Column(Modifier.padding(10.dp)) {
                Text(opt.txCode.ifBlank { "M-Pesa SMS" } + if (opt.isMatch) " · fits this order" else "", fontWeight = FontWeight.Bold,
                    fontSize = 13.sp, color = AjiriwaColors.TextPrimary)
                Text(opt.fullBody.take(80), fontSize = 12.sp, color = AjiriwaColors.TextSecondary, maxLines = 2)
            }
        }
    }
    if (details.isNotBlank()) Text("M-Pesa message added", color = AjiriwaColors.Success, fontSize = 12.sp)
}
