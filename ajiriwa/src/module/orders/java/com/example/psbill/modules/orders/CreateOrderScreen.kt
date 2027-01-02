package com.example.psbill.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.psbill.ui.components.AppCard
import com.example.psbill.ui.components.Avatar
import com.example.psbill.ui.components.Banner
import com.example.psbill.ui.components.Fmt
import com.example.psbill.ui.components.PrimaryButton
import com.example.psbill.ui.components.ProductThumb
import com.example.psbill.ui.components.Tone
import com.example.psbill.ui.theme.AjiriwaColors
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.delay
import okhttp3.Headers
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** The reply of /all-whatsapp-users -> customers. Pure (tested). */
internal fun customersOf(body: String): List<JSONObject> = runCatching {
    val root = JSONObject(body)
    val arr = listOf("results", "whatsapp_users", "data", "items").firstNotNullOfOrNull { root.optJSONArray(it) } ?: JSONArray()
    (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { it.optString("id").isNotBlank() }
}.getOrDefault(emptyList())

/** cash-sale/options?customer_id= -> product or bundle id -> quantity of what they bought last. Pure (tested). */
internal fun usualQty(options: JSONObject): Map<String, Int> = currentQty(options.optJSONObject("usual")?.optJSONArray("items"))

/**
 * POST /shop/orders/manual body. The pin goes as location_name + lat + lng, the only names the server reads (it was sent
 * as location_details and lost). A place without a pin goes in the notes only: with no lat/lng the server would look for
 * a saved place without coordinates and link the customer to whichever it finds. Pure (tested).
 */
internal fun newOrderBody(customerId: String, qty: Map<String, Int>, place: String, pin: Pair<Double, Double>?, payRef: String): JSONObject = JSONObject().apply {
    put("customer_id", customerId); put("customerId", customerId)   // older servers read only the second
    put("items", JSONArray().apply { qty.filterValues { it > 0 }.forEach { (id, q) -> put(JSONObject().put("product_id", id).put("quantity", q)) } })
    if (place.isNotBlank()) put("notes", place.trim())
    val ref = payRef.trim().uppercase()
    put("payment_method", if (ref.isEmpty()) "CASH" else if (Regex("^[A-Z0-9]{10}$").matches(ref)) "MPESA" else "OTHER")
    if (ref.isNotEmpty()) put("payment_ref", ref)
    if (pin != null) { put("location_name", place.trim().ifBlank { "Customer's place" }); put("lat", pin.first); put("lng", pin.second) }
}

/**
 * New order on one page: pick the customer, their last order is already filled in, Save. Place and payment code are
 * optional and folded away. Walk-ins use Cash sale.
 */
@Composable
fun CreateOrderScreen(
    base: String, headers: () -> Headers, partnerId: String,
    onOrderCreated: () -> Unit, onOpenOrder: (String) -> Unit, onCashSale: () -> Unit, onBack: () -> Unit,
) {
    val context = LocalContext.current
    var customer by remember { mutableStateOf<JSONObject?>(null) }
    var search by remember { mutableStateOf("") }
    var customers by remember { mutableStateOf<List<JSONObject>?>(null) }
    var customerProblem by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }

    var products by remember { mutableStateOf<List<PickProduct>?>(null) }
    var productProblem by remember { mutableStateOf<String?>(null) }
    var productSearch by remember { mutableStateOf("") }
    var qty by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var touched by remember { mutableStateOf(false) }              // the attendant changed the basket: never overwrite it
    var usual by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var openOrder by remember { mutableStateOf<JSONObject?>(null) }  // the server takes one open order per customer

    var more by remember { mutableStateOf(false) }
    var place by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var locating by remember { mutableStateOf(false) }
    var payRef by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = !saving, onBack = onBack)

    fun loadProducts() {
        productProblem = null
        orderCall(base, headers(), "/api/v1/products?page=1&per_page=1000&with_bundles=1", "GET", null) { ok, text, code ->
            if (ok) products = pickerProducts(text).filter { it.price > 0 } else productProblem = netProblem(orderErrorText(text, code), code)
        }
    }
    LaunchedEffect(Unit) { loadProducts() }

    var searchNo by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(search, retry) {
        val q = search.trim()
        if (q.length == 1) return@LaunchedEffect
        if (q.isNotEmpty()) delay(300)
        val mine = ++searchNo
        val path = "/api/v1/all-whatsapp-users?page=1&limit=20" + if (q.isEmpty()) "" else "&q=" + URLEncoder.encode(q, "UTF-8")
        orderCall(base, headers(), path, "GET", null) { ok, text, code ->
            if (mine != searchNo) return@orderCall
            customerProblem = if (ok) null else netProblem(orderErrorText(text, code), code)
            if (ok) customers = customersOf(text)
        }
    }

    // what they usually take + whether they already have an open order
    val customerId = customer?.optString("id").orEmpty()
    LaunchedEffect(customerId) {
        usual = emptyMap(); openOrder = null
        if (!touched) qty = emptyMap()
        if (customerId.isBlank()) return@LaunchedEffect
        orderCall(base, headers(), "/api/v1/shop/orders/cash-sale/options?customer_id=" + URLEncoder.encode(customerId, "UTF-8"), "GET", null) { ok, text, _ ->
            if (!ok || customer?.optString("id") != customerId) return@orderCall
            val j = runCatching { JSONObject(text) }.getOrNull() ?: return@orderCall
            usual = usualQty(j)
            openOrder = j.optJSONArray("open_orders")?.optJSONObject(0)
            if (!touched) qty = usual
        }
    }

    val list = products.orEmpty()
    val picked = list.filter { (qty[it.id] ?: 0) > 0 }
    val total = picked.sumOf { (qty[it.id] ?: 0) * it.price }
    val showingUsual = usual.isNotEmpty() && qty == usual
    fun bump(id: String, d: Int) { touched = true; qty = (qty + (id to ((qty[id] ?: 0) + d).coerceAtLeast(0))).filterValues { it > 0 } }

    fun save() {
        saving = true; problem = null
        // only products still in the catalogue: an old usual line that was removed must not be sent
        val body = newOrderBody(customerId, picked.associate { it.id to (qty[it.id] ?: 0) }, place, pin, payRef)
        orderCall(base, headers(), "/api/v1/shop/orders/manual", "POST", body) { ok, text, code ->
            saving = false
            if (ok) {
                Toast.makeText(context, "Order saved for ${nameOf(customer ?: JSONObject())}", Toast.LENGTH_LONG).show()
                onOrderCreated()
            } else problem = if (code == 0) "No internet connection. Your order is still here: tap Save again when the internet is back. " +
                "If it was saved the first time, you will be told the customer already has an active order."
                else netProblem(orderErrorText(text, code), code)
        }
    }

    val findPlace = {
        locating = true
        currentPin(context) { found ->
            locating = false
            if (found != null) pin = found else Toast.makeText(context, "No location yet. Turn on location and try outside.", Toast.LENGTH_LONG).show()
        }
    }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        if (got.values.any { it }) findPlace() else Toast.makeText(context, "Allow location to save the pin", Toast.LENGTH_LONG).show()
    }
    // the owner build does not declare location: no pin button there
    val canPin = remember { com.example.psbill.core.AppVariant.onlyDeclared(context, listOf(Manifest.permission.ACCESS_FINE_LOCATION)).isNotEmpty() }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, enabled = !saving) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = AjiriwaColors.TextPrimary) }
            Text("New order", Modifier.weight(1f), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            TextButton(onClick = onCashSale) { Text("Walk-in? Cash sale") }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val c = customer
            if (c == null) {
                item(key = "find") {
                    OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Customer name or phone") }, leadingIcon = { Icon(Icons.Default.Search, null) })
                }
                item(key = "add") {
                    OutlinedButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("+ New customer") }
                }
                customerProblem?.let { p -> item(key = "cproblem") { Banner(p, "The customers could not be loaded.", Tone.Warn, "Retry") { retry++ } } }
                when {
                    customers == null && customerProblem == null -> item(key = "cload") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    customers?.isEmpty() == true -> item(key = "none") {
                        Text("No customer found. Tap New customer to add them.", color = AjiriwaColors.TextSecondary, fontSize = 14.sp)
                    }
                }
                items(customers.orEmpty(), key = { "c" + it.optString("id") }) { cust ->
                    AppCard(onClick = { customer = cust; search = "" }, padding = 10.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Avatar(nameOf(cust), size = 36.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(nameOf(cust), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(numberOf(cust), color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                            }
                        }
                    }
                }
            } else {
                item(key = "who") {
                    AppCard(padding = 10.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Avatar(nameOf(c), size = 36.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(nameOf(c), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(numberOf(c), color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                            }
                            TextButton(enabled = !saving, onClick = { customer = null }) { Text("Change") }
                        }
                    }
                }
                openOrder?.let { o ->
                    item(key = "openorder") {
                        Banner("Already has an open order", "${Fmt.kes(o.optDouble("amount", 0.0))}, ${orderTime(o.optString("created_at"))}. Finish it before making another.",
                            Tone.Warn, "Open it") { onOpenOrder(o.optString("id")) }
                    }
                }
                if (showingUsual) item(key = "usual") {
                    Text("Filled in with what they took last time. Change it if needed.", color = AjiriwaColors.Success, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                productProblem?.let { p -> item(key = "pproblem") { Banner(p, "The products could not be loaded.", Tone.Warn, "Retry") { loadProducts() } } }
                if (products == null && productProblem == null) item(key = "pload") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (products?.isEmpty() == true) item(key = "noproducts") { Text("No products with a price yet. The owner adds them under Products.", color = AjiriwaColors.TextSecondary) }
                if (list.size > 6) item(key = "psearch") {
                    OutlinedTextField(productSearch, { productSearch = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Search products") }, leadingIcon = { Icon(Icons.Default.Search, null) })
                }
                // the usual products stay on top; rows do not jump while tapping +
                val shown = list.filter { productSearch.isBlank() || it.name.contains(productSearch.trim(), true) }
                    .sortedBy { if (it.id in usual) 0 else 1 }
                items(shown, key = { "p" + it.id }) { p -> ProductRow(p, qty[p.id] ?: 0) { d -> bump(p.id, d) } }
                item(key = "more") {
                    TextButton(onClick = { more = !more }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(if (more) "Hide place and payment code" else "Add place or payment code (optional)")
                    }
                    if (more) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(place, { place = it.take(200) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Place, e.g. gate or landmark") })
                        if (canPin) OutlinedButton(enabled = !locating, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                            val granted = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                                .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
                            if (granted) findPlace() else askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        }) {
                            Icon(Icons.Default.LocationOn, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                            Text(if (locating) "Finding this place..." else if (pin != null) "Pin saved. Pin again" else "Pin this place (I am here)")
                        }
                        OutlinedTextField(payRef, { v -> payRef = v.uppercase().filter { !it.isWhitespace() }.take(40) }, Modifier.fillMaxWidth(),
                            singleLine = true, label = { Text("Already paid? M-Pesa or bank code") })
                    }
                }
            }
        }
        if (customer != null) Surface(color = AjiriwaColors.Surface, shadowElevation = 8.dp) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                problem?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 14.sp) }
                PrimaryButton(if (picked.isEmpty()) "Pick the products" else "Save order · ${Fmt.kes(total)}", ::save, enabled = picked.isNotEmpty(), busy = saving)
            }
        }
    }

    if (adding) NewCustomerDialog(base, headers, partnerId, search.trim(), onClose = { adding = false }) { customer = it; adding = false; search = "" }
}

/** Product with - / + ; big targets, the whole row adds one. */
@Composable
private fun ProductRow(p: PickProduct, q: Int, onBump: (Int) -> Unit) {
    Surface(onClick = { onBump(1) }, color = if (q > 0) AjiriwaColors.Primary.copy(alpha = 0.10f) else AjiriwaColors.Surface, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 10.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
            ProductThumb(p.raw, 40.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(p.name, color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(Fmt.kes(p.price) + if (p.bundle) " · bundle" else "", color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
            }
            if (q > 0) {
                TextButton(onClick = { onBump(-1) }, modifier = Modifier.size(48.dp).semantics { contentDescription = "One less ${p.name}" }, contentPadding = PaddingValues(0.dp)) { Text("−", fontSize = 24.sp) }
                Text("$q", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            TextButton(onClick = { onBump(1) }, modifier = Modifier.size(48.dp).semantics { contentDescription = "Add ${p.name}" }, contentPadding = PaddingValues(0.dp)) { Text("+", fontSize = 24.sp) }
        }
    }
}

/** Name + phone -> POST /customers/<partner>/profiles (an existing number gives back that customer). */
@Composable
private fun NewCustomerDialog(base: String, headers: () -> Headers, partnerId: String, typed: String, onClose: () -> Unit, onSaved: (JSONObject) -> Unit) {
    val context = LocalContext.current
    val typedPhone = typed.count { it.isDigit() } >= 4
    var name by remember { mutableStateOf(if (typedPhone) "" else typed) }
    var phone by remember { mutableStateOf(if (typedPhone) typed else "") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        containerColor = AjiriwaColors.Surface,
        title = { Text("New customer") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name") })
                OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Phone (optional), e.g. 0712 345 678") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone))
                problem?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && (if (phone.isBlank()) name.isNotBlank() else phone.count { it.isDigit() } >= 9), onClick = {
                busy = true; problem = null
                val pid = partnerId.ifBlank { com.example.psbill.core.DeviceIdentity.partnerId(context) }
                val body = JSONObject()
                if (phone.isNotBlank()) body.put("phone", phone.trim())
                if (name.isNotBlank()) body.put("name", name.trim()).put("full_name", name.trim())
                orderCall(base, headers(), "/api/v1/customers/$pid/profiles", "POST", body) { ok, text, code ->
                    busy = false
                    val j = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
                    val cust = j.optJSONObject("data") ?: j
                    if (!ok || cust.optString("id").isBlank()) { problem = netProblem(orderErrorText(text, code), code); return@orderCall }
                    val shown = listOf("full_name", "contact_name").map { cust.optString(it) }.firstOrNull { it.isNotBlank() && it != "null" } ?: name.trim().ifBlank { "Customer" }
                    val number = cust.optString("phone").takeIf { it.isNotBlank() && it != "null" } ?: phone.trim()
                    onSaved(cust.put("whatsappName", shown).put("whatsappNumber", number))
                }
            }) { Text(if (busy) "Saving..." else "Save customer") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Cancel") } },
    )
}

/** Where the phone is now (a fresh fix, else the last known one); null when there is none. Permission already given. */
@SuppressLint("MissingPermission")
private fun currentPin(context: Context, done: (Pair<Double, Double>?) -> Unit) {
    runCatching {
        LocationServices.getFusedLocationProviderClient(context).getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
            .addOnSuccessListener { loc -> done(loc?.let { it.latitude to it.longitude }) }
            .addOnFailureListener { done(null) }
    }.onFailure { done(null) }
}

private fun JSONObject.word(vararg keys: String): String =
    keys.map { optString(it).trim() }.firstOrNull { it.isNotEmpty() && it != "null" }.orEmpty()

private fun nameOf(c: JSONObject): String = c.word("whatsappName", "whatsapp_name", "user_name", "name", "full_name").ifEmpty { "Customer" }

private fun numberOf(c: JSONObject): String = c.word("whatsappNumber", "phone_number", "user_phone", "phonenumber", "phone").substringBefore("@")

/** Server error → text for the attendant (stock guard lists each product that would go negative). */
internal fun orderErrorText(body: String, code: Int): String = runCatching {
    val j = JSONObject(body)
    val head = j.optString("message").ifBlank { j.optString("error") }.ifBlank { "Failed (HTTP $code)" }
    val probs = j.optJSONArray("problems")
    if (probs == null || probs.length() == 0) head
    else head + "\n\n" + (0 until probs.length()).mapNotNull { probs.optJSONObject(it)?.optString("message")?.takeIf { m -> m.isNotBlank() } }
        .joinToString("\n") { "• $it" }
}.getOrElse { "Failed (HTTP $code)" }
