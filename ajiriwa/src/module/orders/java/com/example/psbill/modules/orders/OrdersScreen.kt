package com.example.psbill.ui.screens

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.core.DeviceAgent
import com.example.psbill.ui.components.EmptyState
import com.example.psbill.ui.components.Fmt
import com.example.psbill.ui.components.GlassCard
import com.example.psbill.ui.components.PillChip
import com.example.psbill.ui.components.SectionTitle
import com.example.psbill.ui.theme.AjiriwaColors
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private val JSON_MT = "application/json; charset=utf-8".toMediaType()
private const val TAG = "OrdersScreen"

/**
 * OrdersScreen — Primary agent screen.
 *
 * Full-featured order management:
 * - Paginated order list (20 per page), status chip filter
 * - Pull-to-refresh (auto-polls every 20s)
 * - Mark order as DELIVERED/PROCESSING (captures device GPS in same PATCH)
 * - STK Push: request M-Pesa payment via POST /api/v1/shop/orders/<id>/checkout-stk
 * - Send Receipt via SMS: POST /api/v1/shop/orders/<id>/send-receipt
 * - Location pin: tap to open Google Maps directions to delivery address
 * - Order detail bottom sheet: line items, customer info, delivery notes
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrdersScreen(server: String, headers: () -> Headers, modifier: Modifier = Modifier, partnerId: String = "") {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val client = remember { com.example.psbill.core.ActivityLog.client }
    val base = remember(server) { "https://${server.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')}" }
    val isCompact = config.screenWidthDp < 600

    // ── State ─────────────────────────────────────────────────────────────────
    var orders by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var total by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableIntStateOf(1) }
    val perPage = 20
    var statusFilter by remember { mutableStateOf("") } // "" = ALL
    var search by remember { mutableStateOf("") }
    var datePreset by remember { mutableStateOf("") } // "" = any day, today, yesterday, week, month, custom
    var startDate by remember { mutableStateOf<String?>(null) } // yyyy-MM-dd
    var endDate by remember { mutableStateOf<String?>(null) }   // yyyy-MM-dd
    var showStartDatePicker by remember { mutableStateOf(false) }
    var showEndDatePicker by remember { mutableStateOf(false) }
    var notificationsOpen by remember { mutableStateOf(false) }
    var notificationQueue by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var notificationLoading by remember { mutableStateOf(false) }
    var notificationError by remember { mutableStateOf<String?>(null) }
    val agent by DeviceAgent.state.collectAsState()
    val alertItems = remember(agent.alerts) {
        agent.alerts.sortedBy(::alertSeverityRank)
    }

    var loadedAt by remember { mutableStateOf<Long?>(null) }   // when the shown list came from the server
    var shownKey by remember { mutableStateOf("") }             // the view (filter + page) the shown list belongs to
    var asked by remember { mutableIntStateOf(0) }              // number of the newest request; older answers are dropped

    // ── Load Orders ───────────────────────────────────────────────────────────
    var selectedOrder by remember { mutableStateOf<JSONObject?>(null) }    // detail sheet
    var manageOrder by remember { mutableStateOf<JSONObject?>(null) }
    var manageTab by remember { mutableIntStateOf(0) }
    // reopen = an order id: once the list is back, its actions sheet opens again with the fresh order (owner 2026-12-13)
    fun load(pg: Int = page, reopen: String? = null) {
        // "today" is worked out on every load, so an app left open past midnight moves to the new day
        val days = if (datePreset == "custom") Days(startDate, endDate) else presetDays(datePreset)
        val path = ordersPath(pg, perPage, statusFilter, days, search)
        // owner 2026-12-13 (orders slow to load): the last list for this view shows at once, the server answer replaces it
        val cacheKey = "orders|$partnerId|${com.example.psbill.core.Branches.current}|$path"
        val appCtx = context.applicationContext
        val mine = ++asked
        loading = true
        if (cacheKey != shownKey) {   // another filter: never leave the previous filter's orders under it
            val had = com.example.psbill.core.ApiCache.read(appCtx, cacheKey)
            orders = had?.first?.let(::ordersOf) ?: emptyList()
            total = had?.first?.optInt("total", 0) ?: 0
            loadedAt = had?.second
            shownKey = cacheKey; error = null
        }
        orderCall(base, headers(), path, "GET", null) { ok, body, code ->
            if (mine != asked) return@orderCall   // a slower answer to an older filter
            loading = false
            val root = if (ok) runCatching { JSONObject(body) }.getOrNull() else null
            if (root == null) {   // the orders stay on the screen; the line above them says they are not fresh
                error = if (ok) "The server's answer could not be read" else netProblem(orderErrorText(body, code), code)
                return@orderCall
            }
            com.example.psbill.core.ApiCache.write(appCtx, cacheKey, body, root)
            val list = ordersOf(root)
            orders = list; total = root.optInt("total", 0); error = null; loadedAt = System.currentTimeMillis()
            selectedOrder?.let { open -> list.firstOrNull { it.optString("id") == open.optString("id") }?.let { selectedOrder = it } }
            if (reopen != null) list.firstOrNull { it.optString("id") == reopen }
                ?.let { selectedOrder = it } ?: run { manageTab = 0; manageOrder = JSONObject().put("id", reopen) }
        }
    }

    var stkOrder by remember { mutableStateOf<JSONObject?>(null) }
    var linkOnly by remember { mutableStateOf<JSONObject?>(null) }      // "Link to a saved contact" (no status change)
    var linkAsk by remember { mutableStateOf<List<String>?>(null) }      // [orderId, method, code, details] awaiting a customer link         // STK push modal
    var stkPhone by remember { mutableStateOf("") }
    var showCreateOrderScreen by remember { mutableStateOf(false) }
    // "Add the products" before Delivered / Paid (server 409 NEEDS_PRODUCTS): order id, the 409 body, the retry
    var productsAsk by remember { mutableStateOf<Triple<String, JSONObject?, () -> Unit>?>(null) }
    var showCashSale by remember { mutableStateOf(false) }
    // "On my way": sent times this session (the list reloads after) + the ones being sent
    var omwSent by remember { mutableStateOf(mapOf<String, String>()) }
    var omwBusy by remember { mutableStateOf(setOf<String>()) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun omwAt(o: JSONObject): String? = omwSent[o.optString("id")] ?: omwSentAt(o)
    fun onMyWay(o: JSONObject) {
        val id = o.optString("id")
        omwBusy = omwBusy + id
        sendOnMyWay(context, base, headers(), partnerId.ifBlank { o.optString("partner_id") }, id) { ok, at, msg ->
            omwBusy = omwBusy - id
            if (ok) {
                omwSent = omwSent + (id to (at ?: java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
                    .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date())))
                selectedOrder = null
                load()
            }
            scope.launch { snack.showSnackbar(msg) }
        }
    }

    fun loadNotificationQueue() {
        notificationLoading = true
        notificationError = null
        val url = "$base/api/v1/kiosk/sms/queue?limit=100"
        client.newCall(Request.Builder().url(url).headers(headers()).build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    notificationLoading = false
                    notificationError = e.message ?: "Network error"
                }
            }

            override fun onResponse(call: Call, response: Response) {
                val body = response.body?.string().orEmpty()
                response.close()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    notificationLoading = false
                    runCatching {
                        val root = JSONObject(body)
                        val arr = root.optJSONArray("items") ?: JSONArray()
                        notificationQueue = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                    }.recoverCatching {
                        val arr = JSONArray(body)
                        notificationQueue = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                    }.onFailure { notificationError = "Couldn't read SMS queue" }
                }
            }
        })
    }

    // an order asked for from outside (notification, Today)
    val wanted by com.example.psbill.core.OpenRequests.order.collectAsState()
    LaunchedEffect(wanted) {
        wanted?.let { manageTab = 0; manageOrder = JSONObject().put("id", it); com.example.psbill.core.OpenRequests.order.value = null }
    }

    if (showCreateOrderScreen) {
        CreateOrderScreen(
            base = base, headers = headers, partnerId = partnerId,
            onOrderCreated = { showCreateOrderScreen = false; datePreset = ""; statusFilter = ""; search = ""; page = 1; load(1) },
            onOpenOrder = { id -> showCreateOrderScreen = false; manageTab = 0; manageOrder = JSONObject().put("id", id) },
            onCashSale = { showCreateOrderScreen = false; showCashSale = true },
            onBack = { showCreateOrderScreen = false }
        )
        return
    }

    val statusOptions = listOf(
        "" to "All",
        OPEN_STATUSES to "Open",
        "PENDING" to "Pending",
        "PROCESSING" to "Processing",
        "ON_MY_WAY" to "On my way",
        "PAID" to "Paid (walk-in)",
        "DELIVERED" to "Delivered",
        "CANCELLED" to "Cancelled",
    )

    LaunchedEffect(page, statusFilter, datePreset, startDate, endDate) { load() }
    // typing a search reloads after a pause; not on the first draw (the line above already loads: it loaded twice)
    var searched by remember { mutableStateOf(search) }
    LaunchedEffect(search) {
        if (search == searched) return@LaunchedEffect
        kotlinx.coroutines.delay(500); searched = search; page = 1; load(1)
    }
    LaunchedEffect(notificationsOpen) {
        if (notificationsOpen) loadNotificationQueue()
    }

    // Auto-poll every 20 seconds (same as web)
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(20_000)
            load()
        }
    }

    // ── STK Push ──────────────────────────────────────────────────────────────
    fun triggerStk(orderId: String, phone: String) {
        val payload = JSONObject().apply {
            put("mpesa_number", phone)
        }
        val req = Request.Builder()
            .url("$base/api/v1/shop/orders/$orderId/checkout-stk")
            .post(payload.toString().toRequestBody(JSON_MT))
            .headers(headers())
            .build()
        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(context, "STK Push failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
            override fun onResponse(call: Call, response: Response) {
                response.close()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (response.isSuccessful) {
                        Toast.makeText(context, "✅ STK Push sent! Customer will receive M-Pesa prompt.", Toast.LENGTH_LONG).show()
                        stkOrder = null; stkPhone = ""
                    } else {
                        Toast.makeText(context, "STK Push failed (${response.code})", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
    }

    // ── Update Status ─────────────────────────────────────────────────────────
    fun updateStatus(
        orderId: String,
        status: String,
        paymentMethod: String = "CASH",
        mpesaCode: String = "",
        mpesaDetails: String = "",
        link: JSONObject? = null,
        after: (() -> Unit)? = null
    ) {
        val payload = JSONObject().apply {
            put("status", status)
            link?.keys()?.forEach { k -> put(k, link.get(k)) }
            put("payment_method", paymentMethod)
            if (mpesaCode.isNotBlank()) put("mpesa_receipt", mpesaCode)
            if (mpesaDetails.isNotBlank()) put("mpesa_details", mpesaDetails)
        }
        val req = Request.Builder()
            .url("$base/api/v1/shop/orders/$orderId/status")
            .patch(payload.toString().toRequestBody(JSON_MT))
            .headers(headers())
            .build()
        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(context, "No internet connection. The order was not changed; try again.", Toast.LENGTH_LONG).show()
                }
            }
            override fun onResponse(call: Call, response: Response) {
                val text = response.body?.string().orEmpty()
                val ok = response.isSuccessful
                val code = response.code
                response.close()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!ok && isNeedsProducts(code, text)) {
                        // no products yet: pick them (predicted basket filled in), then the same status again
                        productsAsk = Triple(orderId, runCatching { JSONObject(text) }.getOrNull()) {
                            updateStatus(orderId, status, paymentMethod, mpesaCode, mpesaDetails, link)
                        }
                    } else if (!ok) {   // the order stays open so it can be tried again
                        Toast.makeText(context, netProblem(orderErrorText(text, code), code), Toast.LENGTH_LONG).show()
                        load()
                        return@post
                    } else {
                        if (status == "DELIVERED") stopTracking(context)
                        Toast.makeText(context, if (status == "DELIVERED") "Delivered" else "Order updated", Toast.LENGTH_SHORT).show()
                    }
                    selectedOrder = null
                    if (ok && after != null) after() else load()
                }
            }
        })
    }


    // Delivered with no real number on the order -> ask to link the customer first (thank-you SMS + points)
    // no products: the server answers 409 NEEDS_PRODUCTS and updateStatus opens the product picker, then retries
    fun deliver(order: JSONObject, paymentMethod: String, mpesaCode: String, mpesaDetails: String) {
        val phone = order.optString("user_phone").ifBlank { order.optString("phone") }
        if (hasRealCustomer(phone)) updateStatus(order.optString("id"), "DELIVERED", paymentMethod, mpesaCode, mpesaDetails)
        else linkAsk = listOf(order.optString("id"), paymentMethod, mpesaCode, mpesaDetails)
    }
    linkAsk?.let { a ->
        LinkCustomerDialog(client, base, headers, partnerId.ifBlank { selectedOrder?.optString("partner_id").orEmpty() },
            "delivered", onDismiss = { linkAsk = null }) { link ->
            linkAsk = null
            updateStatus(a[0], "DELIVERED", a[1], a[2], a[3], link)
        }
    }

    linkOnly?.let { o ->
        LinkCustomerDialog(client, base, headers, partnerId.ifBlank { o.optString("partner_id") }, "",
            orderId = o.optString("id"), onDismiss = { linkOnly = null }) { link ->
            linkOnly = null
            if (link == null) return@LinkCustomerDialog
            val req = Request.Builder().url("$base/api/v1/shop/orders/${o.optString("id")}/link-customer")
                .post(link.toString().toRequestBody(JSON_MT)).headers(headers()).build()
            client.newCall(req).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        Toast.makeText(context, "No connection: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
                override fun onResponse(call: Call, response: Response) {
                    val text = response.body?.string().orEmpty()
                    val ok = response.isSuccessful
                    val code = response.code
                    response.close()
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        Toast.makeText(context, if (ok) "Customer linked" else orderErrorText(text, code), Toast.LENGTH_LONG).show()
                        if (ok) { selectedOrder = null; load() }
                    }
                }
            })
        }
    }

    // ── Send Receipt via SMS ──────────────────────────────────────────────────
    fun sendReceiptSms(orderId: String) {
        val payload = JSONObject().apply {
            put("format", "normal")
            put("channels", JSONArray().apply { put("sms") })
        }
        val req = Request.Builder()
            .url("$base/api/v1/shop/orders/$orderId/send-receipt")
            .post(payload.toString().toRequestBody(JSON_MT))
            .headers(headers())
            .build()
        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(context, "Failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
            override fun onResponse(call: Call, response: Response) {
                val text = response.body?.string().orEmpty()
                val ok = response.isSuccessful
                val code = response.code
                response.close()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(context, if (ok) "Receipt sent by SMS" else "Receipt not sent: " + netProblem(orderErrorText(text, code), code), Toast.LENGTH_LONG).show()
                }
            }
        })
    }

    // ── STK Push Modal ────────────────────────────────────────────────────────
    stkOrder?.let { order ->
        val orderId = order.optString("id")
        val customerPhone = order.optString("user_phone").ifBlank { order.optString("phone", "") }
        LaunchedEffect(orderId) { if (stkPhone.isBlank()) stkPhone = customerPhone }

        AlertDialog(
            onDismissRequest = { stkOrder = null; stkPhone = "" },
            containerColor = AjiriwaColors.Surface,
            title = { Text("Request M-Pesa Payment", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val amount = order.optString("amount").ifBlank { order.optString("total_amount", "—") }
                    Text("Order #${orderId.takeLast(6).uppercase()} • KSh $amount", color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                    Text("An M-Pesa STK Push will be sent to the customer's phone.", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                    OutlinedTextField(
                        value = stkPhone,
                        onValueChange = { stkPhone = it },
                        label = { Text("Customer M-Pesa Number (07...)", color = AjiriwaColors.TextSecondary) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AjiriwaColors.Primary,
                            focusedTextColor = AjiriwaColors.TextPrimary,
                            unfocusedTextColor = AjiriwaColors.TextPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { if (stkPhone.isNotBlank()) triggerStk(orderId, stkPhone) },
                    colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.Success)
                ) { Text("Send STK Push", color = AjiriwaColors.OnPrimary, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { stkOrder = null; stkPhone = "" }) {
                    Text("Cancel", color = AjiriwaColors.TextSecondary)
                }
            }
        )
    }

    // ── Order Detail (OrderDetail.kt) ─────────────────────────────────────────
    selectedOrder?.let { order ->
        val id = order.optString("id")
        OrderDetailDialog(base, headers, partnerId, order, omwAt(order), id in omwBusy, OrderActions(
            close = { selectedOrder = null },
            onMyWay = { onMyWay(order) },
            deliver = { m, c, d -> deliver(order, m, c, d) },
            processing = { m, c, d -> updateStatus(id, "PROCESSING", m, c, d) },
            addProducts = { productsAsk = Triple(id, null) { load() }; selectedOrder = null },
            manage = { tab -> manageTab = tab; manageOrder = order; selectedOrder = null },
            smsReceipt = { sendReceiptSms(id) },
            link = { linkOnly = order; selectedOrder = null },
            requestMpesa = { stkOrder = order; selectedOrder = null },
        ))
    }

    if (showCashSale) CashSaleDialog(base, headers, onClose = { showCashSale = false }, onDone = { showCashSale = false; load() })
    productsAsk?.let { (oid, hint, retry) ->
        OrderProductsDialog(base, headers, oid, "completed", hint = hint, onClose = { productsAsk = null },
            onSaved = { next ->
                productsAsk = null
                // owner 2026-12-13: then the order opens again so the saved products (and status) show
                val open = { tab: Int -> manageTab = tab; manageOrder = orders.firstOrNull { it.optString("id") == oid } ?: JSONObject().put("id", oid) }
                when (next) {
                    // back to the order's actions (On my way, Mark delivered ...) with the saved products
                    "delivered" -> updateStatus(oid, "DELIVERED", after = { load(reopen = oid) })
                    "paid" -> { load(); open(1) }         // the payment form: cash / M-Pesa / other, balance filled in
                    "merged" -> load()                    // the kept order may be another row: the list shows it
                    else -> load(reopen = oid)
                }
            })
    }
    manageOrder?.let { o ->
        OrderManageDialog(base, headers, o, onClose = { manageOrder = null }, onChanged = { load() }, startTab = manageTab)
    }

    // one day is picked first (From = To); To then makes it a longer period
    if (showStartDatePicker) DayPicker(startDate, "Show this day", onClose = { showStartDatePicker = false }) { d ->
        if (datePreset != "custom" || endDate == startDate || (endDate ?: d) < d) endDate = d
        startDate = d; datePreset = "custom"; page = 1
    }
    if (showEndDatePicker) DayPicker(endDate, "Up to this day", onClose = { showEndDatePicker = false }) { d ->
        if ((startDate ?: d) > d) startDate = d
        endDate = d; datePreset = "custom"; page = 1
    }

    if (notificationsOpen) {
        val problematicQueue = remember(notificationQueue) {
            notificationQueue.filter {
                val s = it.optString("status").uppercase()
                s == "FAILED" || s == "EXPIRED" || s == "PENDING"
            }
        }
        ModalBottomSheet(onDismissRequest = { notificationsOpen = false }, containerColor = AjiriwaColors.Surface) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Notifications", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = { loadNotificationQueue() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh notifications", tint = AjiriwaColors.Primary)
                    }
                }
                Text("Alerts and SMS delivery issues for orders.", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                if (notificationLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                notificationError?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 12.sp) }

                if (alertItems.isNotEmpty()) {
                    Text("Staff alerts", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    alertItems.take(10).forEach { alert ->
                        Surface(
                            color = AjiriwaColors.SurfaceAlt,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(alert.optString("title").ifBlank { "Alert" }, color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                alert.optString("message").takeIf { it.isNotBlank() }?.let {
                                    Text(it, color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }

                Text("SMS queue issues", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                if (problematicQueue.isEmpty()) {
                    Text("No pending/failed SMS queue issue found.", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                } else {
                    problematicQueue.take(20).forEach { msg ->
                        val status = msg.optString("status", "UNKNOWN").uppercase()
                        val statusColor = when (status) {
                            "FAILED", "EXPIRED" -> AjiriwaColors.Danger
                            "PENDING" -> AjiriwaColors.Warning
                            else -> AjiriwaColors.TextMuted
                        }
                        Surface(color = AjiriwaColors.SurfaceAlt, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text(msg.optString("recipient_phone").ifBlank { "Unknown recipient" }, color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                    Text(status, color = statusColor, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                }
                                Text(msg.optString("message_text").ifBlank { "(No message body)" }, color = AjiriwaColors.TextSecondary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Text("Open the SMS module to retry failed/expired messages.", color = AjiriwaColors.TextMuted, fontSize = 11.sp)
                }
            }
        }
    }

    // ── Main UI ───────────────────────────────────────────────────────────────
    val alertBadgeCount = alertItems.size
    val rootPadding = if (isCompact) 10.dp else 16.dp
    // Owner 2026-12-06: while scrolling through the orders only the list shows; Cash sale, Create order, the filters
    // and search come back at the top and at the end of the list.
    val listState = rememberLazyListState()
    val chromeHidden by remember {
        derivedStateOf {
            (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 150) && listState.canScrollForward
        }
    }
    Box(modifier.fillMaxSize()) {
    Column(modifier.fillMaxSize().padding(rootPadding)) {
        if (isCompact) {
            AnimatedVisibility(visible = !chromeHidden) {   // only the orders show while scrolling (owner 2026-12-07)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Orders", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(if (total == 1) "1 order" else "$total orders", color = AjiriwaColors.TextSecondary, fontSize = 11.sp)
                }
                IconButton(onClick = { notificationsOpen = true }) {
                    BadgedBox(
                        badge = {
                            if (alertBadgeCount > 0) Badge { Text("${alertBadgeCount.coerceAtMost(99)}") }
                        }
                    ) {
                        Icon(Icons.Filled.Notifications, contentDescription = "Notifications", tint = AjiriwaColors.PrimaryAccent)
                    }
                }
                IconButton(onClick = { load() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = AjiriwaColors.PrimaryAccent)
                }
            }
            }
            AnimatedVisibility(visible = !chromeHidden) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { showCashSale = true },
                    colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.Success),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) { Text("Cash sale", fontSize = 14.sp, color = AjiriwaColors.OnPrimary, fontWeight = FontWeight.Bold) }
                Button(
                    onClick = { showCreateOrderScreen = true },
                    colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.PrimaryAccent),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) { Text("New order", fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.Bold) }
            }
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionTitle("Order Items & Ledger", "$total total orders • Order dispatch & payment ledger.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { showCashSale = true },
                        colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.Success),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Cash sale", color = AjiriwaColors.OnPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Button(
                        onClick = { showCreateOrderScreen = true },
                        colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.PrimaryAccent),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("+ New order", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    IconButton(onClick = { notificationsOpen = true }) {
                        BadgedBox(
                            badge = {
                                if (alertBadgeCount > 0) Badge { Text("${alertBadgeCount.coerceAtMost(99)}") }
                            }
                        ) {
                            Icon(Icons.Filled.Notifications, contentDescription = "Notifications", tint = AjiriwaColors.PrimaryAccent)
                        }
                    }
                    IconButton(onClick = { load() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = AjiriwaColors.PrimaryAccent)
                    }
                }
            }
        }
        AnimatedVisibility(visible = !chromeHidden) {
        Column {
        Spacer(Modifier.height(if (isCompact) 6.dp else 10.dp))

        OrderFilters(
            datePreset, startDate, endDate,
            onPreset = { p -> if (p == "custom") showStartDatePicker = true else { datePreset = p; page = 1 } },
            onFrom = { showStartDatePicker = true }, onTo = { showEndDatePicker = true },
            statusOptions, statusFilter, onStatus = { statusFilter = it; page = 1 },
        )

        OutlinedTextField(
            value = search, onValueChange = { search = it }, singleLine = true,
            label = { Text("Search customer name") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        )

        }
        }

        Spacer(Modifier.height(8.dp))

        // Content
        when {
            loading && orders.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AjiriwaColors.Primary)
            }
            orders.isEmpty() && error != null -> com.example.psbill.ui.components.ErrorState(error!!) { load() }
            orders.isEmpty() -> EmptyState(Icons.Filled.ShoppingCart, "No orders",
                emptyOrdersText(datePreset, statusOptions.firstOrNull { it.first == statusFilter }?.second.orEmpty(), search))
            else -> {
                error?.let { why ->
                    com.example.psbill.ui.components.Banner(why, "These are the orders from ${loadedAt?.let { Fmt.agoMillis(it) } ?: "before"}.",
                        com.example.psbill.ui.components.Tone.Warn, "Retry") { load() }
                    Spacer(Modifier.height(8.dp))
                }
                LazyColumn(
                    Modifier.weight(1f),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = if (isCompact) 4.dp else 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 10.dp)
                ) {
                    items(orders, key = { it.optString("id") }) { order ->
                        val showOmw = omwShow(order, omwAt(order))
                        OrderRow(order, onTap = { selectedOrder = order }, onMyWay = if (!showOmw) null else {
                            { OnMyWayButton(omwAt(order), order.optString("id") in omwBusy, onClick = { onMyWay(order) },
                                modifier = Modifier.fillMaxWidth()) }
                        })
                    }
                }

                // Pagination
                if (total > perPage) {
                    val totalPages = (total + perPage - 1) / perPage
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { if (page > 1) page-- }, enabled = page > 1) {
                            Text("← Prev", color = if (page > 1) AjiriwaColors.Primary else AjiriwaColors.TextSecondary)
                        }
                        Text("Page $page / $totalPages", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                        TextButton(onClick = { if (page < totalPages) page++ }, enabled = page < totalPages) {
                            Text("Next →", color = if (page < totalPages) AjiriwaColors.Primary else AjiriwaColors.TextSecondary)
                        }
                    }
                }
            }
        }
    }
    SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }
}

private fun alertSeverityRank(a: JSONObject) = when (a.optString("severity")) {
    "CRITICAL" -> 0
    "WARNING" -> 1
    else -> 2
}

data class MpesaOption(
    val txCode: String,
    val amount: String,
    val sender: String,
    val fullBody: String,
    val isMatch: Boolean
)

fun fetchDeviceMpesaSms(context: Context, orderAmount: String, customerPhone: String): List<MpesaOption> {
    val list = mutableListOf<MpesaOption>()
    try {
        val uri = Uri.parse("content://sms/inbox")
        val cursor = context.contentResolver.query(
            uri,
            arrayOf("address", "body", "date"),
            "address LIKE ? OR body LIKE ?",
            arrayOf("%MPESA%", "%Ksh%"),
            "date DESC"
        )
        val cleanOrderAmt = orderAmount.replace(",", "").toDoubleOrNull() ?: -1.0
        val cleanPhone = customerPhone.replace("+", "").takeLast(9)

        cursor?.use {
            val bodyIdx = it.getColumnIndex("body")
            val addrIdx = it.getColumnIndex("address")
            var count = 0
            while (it.moveToNext() && count < 15) {
                count++
                val body = if (bodyIdx != -1) it.getString(bodyIdx) else ""
                val addr = if (addrIdx != -1) it.getString(addrIdx) else "MPESA"

                if (body.contains("Confirmed", ignoreCase = true) || body.contains("Ksh", ignoreCase = true) || addr.contains("MPESA", ignoreCase = true)) {
                    val pattern = java.util.regex.Pattern.compile("([A-Z0-9]{10})\\s+Confirmed\\.\\s+Ksh([0-9\\.,]+)", java.util.regex.Pattern.CASE_INSENSITIVE)
                    val matcher = pattern.matcher(body)
                    var code = ""
                    var amtStr = ""
                    if (matcher.find()) {
                        code = matcher.group(1) ?: ""
                        amtStr = matcher.group(2) ?: ""
                    }
                    val numAmt = amtStr.replace(",", "").toDoubleOrNull() ?: -1.0
                    val isAmtMatch = cleanOrderAmt > 0 && Math.abs(cleanOrderAmt - numAmt) < 0.01
                    val isPhoneMatch = cleanPhone.isNotBlank() && body.contains(cleanPhone)
                    val isMatch = isAmtMatch || isPhoneMatch

                    list.add(MpesaOption(code, amtStr, addr, body, isMatch))
                }
            }
        }
    } catch (e: Exception) {
        e.printStackTrace()
    }
    return list
}

/** M-Pesa payments the business phones uploaded (GET /api/v1/mobile/<pid>/data/mpesa), newest first. */
fun fetchServerMpesa(client: OkHttpClient, base: String, headers: Headers, partnerId: String,
                     orderAmount: String, customerPhone: String): List<MpesaOption> {
    if (partnerId.isBlank()) return emptyList()
    return try {
        val req = Request.Builder().url("$base/api/v1/mobile/$partnerId/data/mpesa?type=RECEIVED&limit=15&sort=newest")
            .headers(headers).get().build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return emptyList()
            val items = org.json.JSONObject(r.body?.string().orEmpty()).optJSONArray("items") ?: return emptyList()
            val cleanOrderAmt = orderAmount.replace(",", "").toDoubleOrNull() ?: -1.0
            val cleanPhone = customerPhone.replace("+", "").takeLast(9)
            (0 until items.length()).mapNotNull { i ->
                val o = items.optJSONObject(i) ?: return@mapNotNull null
                val code = o.optString("status").takeIf { s -> s != "null" }.orEmpty()
                val amt = o.optDouble("amount", -1.0)
                val body = o.optString("body").takeIf { s -> s != "null" }.orEmpty()
                val phone = o.optString("phone").takeIf { s -> s != "null" }.orEmpty()
                val isMatch = (cleanOrderAmt > 0 && Math.abs(cleanOrderAmt - amt) < 0.01) ||
                    (cleanPhone.isNotBlank() && phone.takeLast(9) == cleanPhone)
                MpesaOption(code, if (amt >= 0) String.format(java.util.Locale.US, "%.2f", amt) else "",
                    o.optString("name").ifBlank { "M-PESA" }, body, isMatch)
            }
        }
    } catch (e: Exception) {
        emptyList()
    }
}
