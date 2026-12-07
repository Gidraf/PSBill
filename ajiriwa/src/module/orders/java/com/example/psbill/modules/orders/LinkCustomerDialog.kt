package com.example.psbill.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

/** A real Kenyan mobile on the order? Then the thank-you SMS, receipt and points already reach someone. */
fun hasRealCustomer(phone: String?): Boolean {
    val d = (phone ?: "").filter { it.isDigit() }
    return Regex("^(?:254|0)?(?:7|1)\\d{8}$").matches(d)
}

/**
 * Asked when an order without a real number is marked delivered / paid: pick the customer (search by name,
 * house or number) or type their number + name. onDone(null) = just mark it, no link.
 * The server links it (`customer_id`, or `customer_phone` + `customer_name`) before the status SMS goes.
 */
@Composable
fun LinkCustomerDialog(
    client: OkHttpClient,
    base: String,
    headers: () -> Headers,
    partnerId: String,
    statusLabel: String,          // "" = link only (no status change)
    orderId: String? = null,      // suggestions that fit the order's M-Pesa name + hidden digits
    onDismiss: () -> Unit,
    onDone: (JSONObject?) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var picked by remember { mutableStateOf<JSONObject?>(null) }
    var phone by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var suggested by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var forName by remember { mutableStateOf("") }
    var loadingSug by remember { mutableStateOf(orderId != null) }
    val linkOnly = statusLabel.isBlank()

    LaunchedEffect(orderId) {
        if (orderId.isNullOrBlank()) { loadingSug = false; return@LaunchedEffect }
        val res = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url("$base/api/v1/shop/orders/$orderId/link-customer").headers(headers()).get().build()
                client.newCall(req).execute().use { r -> if (r.isSuccessful) JSONObject(r.body?.string().orEmpty()) else null }
            }.getOrNull()
        }
        loadingSug = false
        if (res != null) {
            val arr = res.optJSONArray("suggestions")
            suggested = if (arr == null) emptyList() else (0 until arr.length()).map { arr.getJSONObject(it) }
            forName = res.optString("name").takeIf { it != "null" }.orEmpty() +
                (res.optString("masked").takeIf { it.isNotBlank() && it != "null" }?.let { " ($it)" } ?: "")
            if (res.optBoolean("sure") && suggested.isNotEmpty()) picked = suggested[0]
        }
    }

    LaunchedEffect(search) {
        if (search.trim().length < 2 || partnerId.isBlank()) { results = emptyList(); return@LaunchedEffect }
        delay(300)
        results = withContext(Dispatchers.IO) {
            runCatching {
                val q = URLEncoder.encode(search.trim(), "UTF-8")
                val req = Request.Builder().url("$base/api/v1/customers/$partnerId/profiles?search=$q&limit=8")
                    .headers(headers()).get().build()
                client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@use emptyList()
                    val arr = JSONObject(r.body?.string().orEmpty()).optJSONArray("items") ?: return@use emptyList()
                    (0 until arr.length()).map { arr.getJSONObject(it) }.filter { hasRealCustomer(it.optString("phone")) }
                }
            }.getOrDefault(emptyList())
        }
    }

    fun label(c: JSONObject): String {
        if (c.has("why")) return "${c.optString("name")}  ${c.optString("phone")}"
        val real = listOf(c.optString("first_name"), c.optString("last_name")).filter { it.isNotBlank() && it != "null" }
            .joinToString(" ")
        val nm = real.ifBlank { c.optString("contact_name").takeIf { it != "null" }.orEmpty() }.ifBlank { "Customer" }
        return "$nm  ${c.optString("phone_display").takeIf { it != "null" } ?: c.optString("phone")}"
    }

    val canLink = picked != null || (hasRealCustomer(phone) && name.isNotBlank())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (linkOnly) "Link to a saved contact" else "Link the customer?", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("This order has no customer number. Link it so they get the thank-you SMS, the receipt and their points.",
                    fontSize = 13.sp)
                if (orderId != null) {
                    Text(if (forName.isNotBlank()) "Contacts that match $forName" else "Contacts that match this order",
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    if (loadingSug) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if (suggested.isEmpty()) Text("No saved contact fits - search below or type the number.", fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    suggested.forEach { c ->
                        val on = picked?.optString("id") == c.optString("id")
                        Column(Modifier.fillMaxWidth().clickable { picked = c }.padding(vertical = 6.dp)) {
                            Text(label(c), fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                                color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            val why = c.optString("why")
                            if (why.isNotBlank()) Text(why, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                OutlinedTextField(value = search, onValueChange = { search = it; picked = null },
                    label = { Text("Search name, house or number") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (results.isNotEmpty()) {
                    LazyColumn(Modifier.heightIn(max = 180.dp)) {
                        items(results) { c ->
                            val on = picked?.optString("id") == c.optString("id")
                            Text(label(c), fontSize = 13.sp,
                                fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                                color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.fillMaxWidth().clickable { picked = c }.padding(vertical = 8.dp))
                        }
                    }
                }
                if (picked == null) {
                    Text("Or a new customer:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(value = phone, onValueChange = { phone = it }, label = { Text("Phone (07...)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            TextButton(enabled = canLink, onClick = {
                val p = picked
                onDone(if (p != null) JSONObject().put("customer_id", p.optString("id"))
                       else JSONObject().put("customer_phone", phone.trim()).put("customer_name", name.trim()))
            }) { Text(when { linkOnly -> "Link"; picked != null -> "Link and mark $statusLabel"; else -> "Save and mark $statusLabel" }) }
        },
        dismissButton = {
            if (linkOnly) TextButton(onClick = onDismiss) { Text("Cancel") }
            else TextButton(onClick = { onDone(null) }) { Text("Just mark $statusLabel") }
        },
    )
}
