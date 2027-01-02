package com.example.psbill.modules.stock

import androidx.compose.foundation.verticalScroll
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.core.FeatureModule
import com.example.psbill.core.ModuleContext
import com.example.psbill.core.NavModule
import com.example.psbill.ui.theme.AjiriwaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/**
 * Stock levels & flow for attendants: every item has storage → ready-to-sell
 * (raw → purified water, store → shelf). Record restocks, meter readings,
 * sales, losses, backwash and stock takes; the office sees the full report.
 */
object StockFeature : FeatureModule() {
    override val slug = "stock"
    override val nav = NavModule("stock", "Tanks & filters", Icons.AutoMirrored.Filled.List, listOf("inventory"), order = 15)

    private val http by lazy { com.example.psbill.core.ActivityLog.client }

    private class Api(val ctx: ModuleContext) {
        private val base get() = "${ctx.baseUrl}/api/v1/stock/${ctx.partnerId}"
        private val json = "application/json; charset=utf-8".toMediaType()
        suspend fun call(req: Request.Builder): JSONObject = withContext(Dispatchers.IO) {
            http.newCall(req.headers(ctx.headers()).build()).execute().use { r ->
                val body = JSONObject(r.body?.string().orEmpty().ifBlank { "{}" })
                if (r.code == 409 && body.optString("code") == "CONFIRM_NEEDED") throw ConfirmNeeded(body)
                if (!r.isSuccessful) throw IOException(body.optString("error").ifBlank {
                    body.optJSONArray("errors")?.optJSONObject(0)?.optString("error").orEmpty()
                }.ifBlank { if (r.code == 403) "Only the business owner can do this." else "Request failed (${r.code})" })
                body
            }
        }
        suspend fun items() = call(Request.Builder().url("$base/items"))
        /** Readings saved after the last one was marked wrong (owner 2026-12-12): the owner balances them. */
        suspend fun meterGaps() = call(Request.Builder().url("$base/meter-gaps"))
        suspend fun balanceGap(id: String, body: JSONObject) =
            call(Request.Builder().url("$base/meter-readings/$id/balance").post(body.toString().toRequestBody(json)))
        /** Businesses under this account (Water, Cyber, Stationery…). */
        suspend fun units() = call(Request.Builder().url("${ctx.baseUrl}/api/v1/business-units/${ctx.partnerId}"))
        suspend fun movements() = call(Request.Builder().url("$base/movements?limit=40"))
        suspend fun flow(days: Int): JSONObject {
            val to = com.example.psbill.ui.components.Fmt.today()   // the shop's day, whatever the phone's time zone
            val from = com.example.psbill.ui.components.Fmt.shiftDay(to, -(days - 1))
            return call(Request.Builder().url("$base/reports/flow?from=$from&to=$to"))
        }
        /** Today's meter reading + cash count (server daily_check.py); a reading saved here unlocks the app too. */
        suspend fun tally(days: Int = 60) = call(Request.Builder().url("$base/tally?days=$days"))
        suspend fun tallyFix(dryRun: Boolean) = post("/tally/fix", JSONObject().put("dry_run", dryRun))
        suspend fun daily() = call(Request.Builder().url("$base/daily-check"))
        /** Bundles: how many the parts make now (server stock_bundles.levels). */
        suspend fun bundles() = call(Request.Builder().url("$base/bundles"))
        suspend fun meter(itemId: String, reading: String, aiReadId: String? = null) = post("/daily-check", JSONObject().put("readings", JSONArray().put(
            JSONObject().put("item_id", itemId).put("reading", reading).put("client_ref", "app:${UUID.randomUUID()}")
                .apply { aiReadId?.takeIf { it.isNotBlank() }?.let { put("ai_read_id", it) } })))
        private val board get() = "${ctx.baseUrl}/api/v1/water-board/${ctx.partnerId}"
        suspend fun filters() = call(Request.Builder().url("$board/filters"))
        suspend fun filterChanged() = call(Request.Builder().url("$board/filters/change").post("{}".toRequestBody(json)))
        /** Photos of both filters BEFORE the change (as they are) and AFTER it (owner 2026-12-12); the AI checks the
         *  first filter's dirt, that the second moved to the first place and a new one went second. */
        suspend fun filterPhotos(before: java.io.File?, after: java.io.File?) = call(Request.Builder().url("$board/filters/photos")
            .post(MultipartBody.Builder().setType(MultipartBody.FORM).apply {
                val jpeg = "image/jpeg".toMediaType()
                before?.let { addFormDataPart("before", it.name, it.asRequestBody(jpeg)) }
                after?.let { addFormDataPart("after", it.name, it.asRequestBody(jpeg)) }
            }.build()))
        suspend fun filterChecks() = call(Request.Builder().url("$board/filters/photos"))
        /** 'Not now' on the filter pop-up (24 h, 3 times per change; the alert stays). */
        suspend fun filterSnooze() = call(Request.Builder().url("$board/filters/snooze").post("{}".toRequestBody(json)))
        suspend fun get(path: String) = call(Request.Builder().url("$base$path"))
        suspend fun post(path: String, body: JSONObject) = call(Request.Builder().url("$base$path").post(body.toString().toRequestBody(json)))
        suspend fun put(path: String, body: JSONObject) = call(Request.Builder().url("$base$path").put(body.toString().toRequestBody(json)))
    }

    /** The morning meter reading + cash count lock (DailyCheckGate.kt). */
    @Composable
    override fun Gate(ctx: ModuleContext) {
        DailyCheckGate(ctx)
        FilterReminder(remember(ctx.server, ctx.partnerId) { Api(ctx) })
    }

    /** Owner 2026-12-12: when the filter change is due, a pop-up on opening the app - change now (the guided
     *  before / after photos) or 'Not now' (24 h, 3 times per change; then it shows each time the app opens). */
    @Composable
    private fun FilterReminder(api: Api) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var f by remember { mutableStateOf<JSONObject?>(null) }
        var closed by remember { mutableStateOf(false) }      // this time the app is open
        var changing by remember { mutableStateOf(false) }
        var tick by remember { mutableIntStateOf(0) }
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
        DisposableEffect(lifecycle) {
            val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
                if (e == androidx.lifecycle.Lifecycle.Event.ON_START) { tick++; closed = false }
            }
            lifecycle.lifecycle.addObserver(obs)
            onDispose { lifecycle.lifecycle.removeObserver(obs) }
        }
        LaunchedEffect(tick) {
            while (true) {
                runCatching { api.filters() }.onSuccess { f = it }
                kotlinx.coroutines.delay(30 * 60_000L)
            }
        }
        if (changing) { FilterPhotosDialog(api, onChanged = { f = it }) { changing = false; closed = true }; return }
        val s = f ?: return
        if (closed || s.optBoolean("no_filters") || !s.optBoolean("started") || !s.optBoolean("overdue")) return
        val sn = s.optJSONObject("snooze")
        if (sn?.optString("snoozed_until")?.let { it.isNotBlank() && it != "null" } == true) return
        AlertDialog(
            onDismissRequest = { closed = true },
            title = { Text("Time to change the filters") },
            text = {
                Text((s.optString("message").takeIf { it.isNotBlank() && it != "null" }?.let { "$it\n\n" } ?: "") +
                    "Throw away the first filter (raw water side), move the second to the first place, put a new filter second. " +
                    "Take a photo before and after.", color = AjiriwaColors.TextSecondary, fontSize = 14.sp)
            },
            confirmButton = { Button(onClick = { changing = true }) { Text("Change now") } },
            dismissButton = {
                if (sn?.optBoolean("can_snooze") == true) TextButton(onClick = {
                    closed = true
                    scope.launch {
                        runCatching { api.filterSnooze() }.onSuccess { f = it }
                            .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                    }
                }) { Text("Not now (${sn.optInt("minutes", 1440) / 60} h, ${sn.optInt("max") - sn.optInt("used")} left)") }
                else TextButton(onClick = { closed = true }) { Text("Later") }
            },
        )
    }

    @Composable
    override fun Content(ctx: ModuleContext) {
        val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
        var tab by remember { mutableIntStateOf(0) }
        var items by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
        var reload by remember { mutableIntStateOf(0) }
        var error by remember { mutableStateOf<String?>(null) }
        var loading by remember { mutableStateOf(true) }
        var action by remember { mutableStateOf<Pair<JSONObject, String>?>(null) }
        var units by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
        var unit by remember { mutableStateOf("") } // "" all, "-" not assigned
        var bundles by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
        var restockBundle by remember { mutableStateOf<JSONObject?>(null) }
        var packBundle by remember { mutableStateOf<JSONObject?>(null) }
        var restockAll by remember { mutableStateOf(false) }
        var countAll by remember { mutableStateOf(false) }
        var dayFlow by remember { mutableStateOf(false) }
        val calls = remember(api) { StockCalls(get = { api.get(it) }, post = { path, body -> api.post(path, body) }) }

        LaunchedEffect(Unit) {
            runCatching { api.units() }.onSuccess { r ->
                units = r.optJSONArray("items").let { a -> if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) } }
            }
        }
        LaunchedEffect(reload) {
            loading = true
            runCatching { api.items() }.onSuccess { r ->
                items = r.optJSONArray("items").let { a -> if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) } }
                error = null
            }.onFailure { error = it.message ?: "Could not load the tanks" }
            loading = false
            runCatching { api.bundles() }.onSuccess { r ->
                bundles = r.optJSONArray("bundles").let { a -> if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) } }
            }
        }

        Column(Modifier.fillMaxSize()) {
            TabRow(selectedTabIndex = tab, containerColor = AjiriwaColors.Canvas, contentColor = AjiriwaColors.Primary) {
                (if (ctx.isAttendant) listOf("Tanks", "Activity") else listOf("Tanks", "Activity", "Report", "Tally")).forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
            }
            // a thin line while loading: the page stays usable (owner 2026-12-07: a slow phone looked blank)
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = AjiriwaColors.Primary)
            error?.let {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(it, color = AjiriwaColors.Danger, modifier = Modifier.weight(1f))
                    TextButton(onClick = { reload++ }) { Text("Retry") }
                }
            }
            when (tab) {
                0 -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (ctx.isWater) item(key = "ice_plan") { com.example.psbill.ui.screens.IcePlanHint(ctx) }
                    // meter reading first (owner 2026-11-26), then the filter turn, then the tanks
                    item(key = "today_meter") {
                        TodayMeterCard(api, reload) { _ -> com.example.psbill.core.OpenRequests.meter.value = true }
                    }
                    if (ctx.staffRole == "owner") item(key = "meter_gaps") { MeterGapsCard(api, reload) }
                    if (items.any { it.optString("kind") == "BULK" }) item(key = "filters") { FilterCard(api) }
                    item(key = "restock_all") {
                        OutlinedButton(onClick = { restockAll = true }, modifier = Modifier.fillMaxWidth()) { Text("Restock by product") }
                    }
                    if (items.isNotEmpty()) item(key = "count_all") {
                        OutlinedButton(onClick = { countAll = true }, modifier = Modifier.fillMaxWidth()) { Text("Stock take - count everything") }
                    }
                    if (items.isNotEmpty()) item(key = "day_flow") {
                        OutlinedButton(onClick = { dayFlow = true }, modifier = Modifier.fillMaxWidth()) { Text("Daily flow - start, in, packed, sold, end") }
                    }
                    if (units.isNotEmpty()) item {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = unit == "", onClick = { unit = "" }, label = { Text("All") })
                            units.forEach { u ->
                                FilterChip(selected = unit == u.optString("id"), onClick = { unit = u.optString("id") }, label = { Text(u.optString("name")) })
                            }
                            FilterChip(selected = unit == "-", onClick = { unit = "-" }, label = { Text("Not assigned") })
                        }
                    }
                    val shown = items.filter { i ->
                        val u = i.optString("business_unit_id").takeIf { it.isNotBlank() && it != "null" }
                        when (unit) { "" -> true; "-" -> u == null; else -> u == unit }
                    }
                    if (shown.isEmpty() && loading) item {
                        Text("Loading the tanks...", color = AjiriwaColors.TextSecondary)
                    } else if (shown.isEmpty() && error == null) item {
                        Text("No stock items here yet — add them on the web dashboard (Inventory → Levels & flow).", color = AjiriwaColors.TextSecondary)
                    }
                    items(shown, key = { it.getString("id") }) { item -> LevelCard(item, ctx.isAttendant) { a -> action = item to a } }
                    if (bundles.isNotEmpty()) item(key = "bundles_title") {
                        Text("Bundles", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary, modifier = Modifier.padding(top = 8.dp))
                    }
                    items(bundles, key = { "bundle_" + it.optString("id") }) { b -> BundleCard(b, onPack = { packBundle = b }) { restockBundle = b } }
                }
                1 -> Activity(api, reload, canReverse = !ctx.isAttendant) { reload++ }
                2 -> Report(api, reload)
                3 -> Tally(api, reload) { reload++ }
            }
        }

        if (dayFlow) DayFlowDialog(calls, onDismiss = { dayFlow = false })
        if (countAll) StockTakeAllDialog(calls, items, onDone = { countAll = false; reload++ }, onDismiss = { countAll = false })
        if (restockAll) RestockProductsDialog(calls, ctx.isAttendant, onDone = { restockAll = false; reload++ }, onDismiss = { restockAll = false })
        packBundle?.let { b ->
            PackBundleDialog(calls, b.optString("id"), b.optString("name"), onDone = { packBundle = null; reload++ }, onDismiss = { packBundle = null })
        }
        restockBundle?.let { b ->
            BundleRestockDialog(api, b, onDone = { restockBundle = null; reload++ }, onDismiss = { restockBundle = null })
        }
        action?.let { (item, a) ->
            if (a == "RESTOCK_ONE") RestockOneDialog(api, item, items, onDone = { action = null; reload++ }, onDismiss = { action = null })
            else if (a == "METER_PICTURE") androidx.compose.ui.window.Dialog(onDismissRequest = { action = null },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
                val context = LocalContext.current
                MeterDesignPicker(ctx, item, onPicked = { name ->
                    Toast.makeText(context, "Saved: $name", Toast.LENGTH_SHORT).show(); action = null; reload++
                }, onClose = { action = null })
            }
            else if (a == "TANKS") TanksDialog(api, item, onDone = { action = null; reload++ }, onDismiss = { action = null })
            else ActionDialog(api, item, a, onDone = { action = null; reload++ }, onDismiss = { action = null })
        }
    }

    /** A bundle (refill + bottle + seal) has no stock of its own: how many the parts make now and which runs out first. */
    @Composable
    private fun BundleCard(b: JSONObject, onPack: () -> Unit, onRestock: () -> Unit) {
        val parts = b.optJSONArray("parts") ?: JSONArray()
        val make = if (b.isNull("can_make")) null else b.optInt("can_make")
        val counted = (0 until parts.length()).any { parts.getJSONObject(it).optBoolean("counted") }
        Card(colors = CardDefaults.cardColors(containerColor = AjiriwaColors.Surface), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(b.optString("name"), fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary)
                        Text("Bundle - stock comes from its parts", fontSize = 11.sp, color = AjiriwaColors.TextMuted)
                    }
                    Text(if (make == null) "No links" else "Can make $make", fontWeight = FontWeight.Bold,
                        color = if (make != null && make <= 5) AjiriwaColors.Warning else AjiriwaColors.Success)
                }
                if (make != null && b.optString("limited_by").isNotBlank() && b.optString("limited_by") != "null")
                    Text("Runs out first: ${b.optString("limited_by")}", fontSize = 12.sp, color = AjiriwaColors.TextSecondary)
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    Row {
                        Text("${bfmt(p.optDouble("per_bundle"))} ${p.optString("unit")} ${p.optString("item")}", fontSize = 12.sp,
                            color = AjiriwaColors.TextSecondary, modifier = Modifier.weight(1f))
                        Text("${bfmt(p.optDouble("level"))} · makes ${if (p.isNull("can_make")) "-" else p.optInt("can_make")}",
                            fontSize = 12.sp, color = AjiriwaColors.TextSecondary)
                    }
                }
                val packed = b.optDouble("packed", 0.0)
                if (packed > 0) Text("Packed, ready to sell: ${bfmt(packed)}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    color = AjiriwaColors.Success)
                Row {
                    if (make != null) TextButton(onClick = onPack) { Text("Pack") }
                    if (counted) TextButton(onClick = onRestock) { Text("Restock parts") }
                }
            }
        }
    }

    private fun bfmt(v: Double): String = if (v.isNaN()) "-" else if (v % 1.0 == 0.0) v.toLong().toString() else String.format(java.util.Locale.US, "%.2f", v)

    /** Packed bundles that came in: adds the bundle's counted parts (bottles, caps, seals) - never tank water. */
    @Composable
    private fun BundleRestockDialog(api: Api, b: JSONObject, onDone: () -> Unit, onDismiss: () -> Unit) {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        var qty by remember { mutableStateOf("") }
        var cost by remember { mutableStateOf("") }
        var preview by remember { mutableStateOf<String?>(null) }
        var saving by remember { mutableStateOf(false) }
        val ref = remember { "app:bundle:${UUID.randomUUID()}" }
        fun body(dry: Boolean) = JSONObject().put("dry_run", dry).put("client_ref", ref).put("lines", JSONArray().put(
            JSONObject().put("product_id", b.optString("id")).put("quantity", qty.trim()).apply { if (cost.isNotBlank()) put("unit_cost", cost.trim()) }))
        fun describe(r: JSONObject): String {
            val t = r.optJSONArray("totals") ?: JSONArray()
            val adds = (0 until t.length()).joinToString(", ") { val x = t.getJSONObject(it); "+${bfmt(x.optDouble("quantity"))} ${x.optString("unit")} ${x.optString("item")}" }
            val skipped = (r.optJSONArray("skipped")?.length() ?: 0) > 0
            // owner 2026-12-12: bought ready-made -> its packed stock, our water + bottles stay
            val rm = r.optJSONArray("ready_made") ?: JSONArray()
            val ready = (0 until rm.length()).joinToString(", ") { val x = rm.getJSONObject(it); "+${bfmt(x.optDouble("quantity"))} ${x.optString("item")} (${bfmt(x.optDouble("from"))} → ${bfmt(x.optDouble("to"))})" }
            if (ready.isNotBlank()) return "Adds $ready, bought ready-made. Our water and empty bottles stay as they are."
            return (if (adds.isBlank()) "Nothing to add." else "Adds $adds.") + (if (skipped) " Tank water is not added here - it comes in through the tank delivery." else "")
        }
        LaunchedEffect(qty, cost) {
            preview = null
            if ((qty.toDoubleOrNull() ?: 0.0) > 0) {
                kotlinx.coroutines.delay(400)
                preview = runCatching { describe(api.post("/restock-products", body(true))) }.getOrElse { it.message }
            }
        }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Restock ${b.optString("name")}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(qty, { qty = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("Packed bundles that came in") }, singleLine = true)
                    OutlinedTextField(cost, { cost = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("Cost each (optional)") }, singleLine = true)
                    preview?.let { Text(it, fontSize = 13.sp, color = AjiriwaColors.TextSecondary) }
                }
            },
            confirmButton = {
                TextButton(enabled = !saving && (qty.toDoubleOrNull() ?: 0.0) > 0, onClick = {
                    saving = true
                    scope.launch {
                        runCatching { api.post("/restock-products", body(false)) }
                            .onSuccess { android.widget.Toast.makeText(context, describe(it), android.widget.Toast.LENGTH_LONG).show(); onDone() }
                            .onFailure { android.widget.Toast.makeText(context, it.message ?: "Could not save", android.widget.Toast.LENGTH_LONG).show() }
                        saving = false
                    }
                }) { Text(if (saving) "Saving..." else "Save") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
        )
    }

    /**
     * Restock ONE product of a family (bottles: "Empty bottle 20L"; gas: "6kg cylinder"). A product that already has its
     * own count gets the bottles that arrived; one that does not first gets its own count (POST .../items/<id>/split
     * with product_ids = [it]), then the arrivals. Whole numbers only. Orders take them off when delivered / paid.
     */
    @Composable
    private fun RestockOneDialog(api: Api, family: JSONObject, items: List<JSONObject>, onDone: () -> Unit, onDismiss: () -> Unit) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var products by remember { mutableStateOf<List<JSONObject>?>(null) }
        var pick by remember { mutableStateOf<JSONObject?>(null) }
        var count by remember { mutableStateOf("") }
        var arrived by remember { mutableStateOf("") }
        var saving by remember { mutableStateOf(false) }
        LaunchedEffect(family.optString("id")) {
            products = runCatching {
                val a = api.get("/items/${family.optString("id")}/split").optJSONArray("products") ?: JSONArray()
                (0 until a.length()).map { a.getJSONObject(it) }
            }.getOrElse { emptyList() }
        }
        val own = pick?.let { p -> items.firstOrNull { it.optString("product_id") == p.optString("id") } }
        fun whole(v: String) = v.isEmpty() || v.all { it.isDigit() }
        val ok = pick != null && whole(count) && whole(arrived) && (if (own != null) (arrived.toIntOrNull() ?: 0) > 0 else count.isNotEmpty())
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Restock one product") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        products == null -> CircularProgressIndicator()
                        products!!.isEmpty() -> Text("No products sell from ${family.optString("name")} yet.", fontSize = 13.sp)
                        else -> {
                            Text("Which one?", fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                products!!.forEach { p ->
                                    FilterChip(selected = pick?.optString("id") == p.optString("id"), onClick = { pick = p },
                                        label = { Text(p.optString("name")) })
                                }
                            }
                        }
                    }
                    pick?.let { p ->
                        if (own != null) {
                            Text("${p.optString("name")} has ${fmt(own.optDouble("storage_qty", 0.0) + own.optDouble("ready_qty", 0.0))} now.", fontSize = 13.sp)
                        } else {
                            Text("${p.optString("name")} is counted on its own from now on. How many whole ones are in the shop now?", fontSize = 13.sp)
                            OutlinedTextField(count, { count = it.filter { c -> c.isDigit() } }, label = { Text("In the shop now") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                        }
                        OutlinedTextField(arrived, { arrived = it.filter { c -> c.isDigit() } }, label = { Text("Just arrived") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = ok && !saving, onClick = {
                    val p = pick ?: return@TextButton
                    saving = true
                    scope.launch {
                        runCatching {
                            var target = own?.optString("id")
                            if (target == null) {
                                val res = api.post("/items/${family.optString("id")}/split", JSONObject()
                                    .put("product_ids", JSONArray().put(p.optString("id")))
                                    .put("openings", JSONObject().put(p.optString("id"), JSONObject().put("storage", count))))
                                val a = res.optJSONArray("items") ?: JSONArray()
                                target = (0 until a.length()).map { a.getJSONObject(it) }
                                    .firstOrNull { it.optString("product_id") == p.optString("id") }?.optString("id")
                            }
                            val n = arrived.toIntOrNull() ?: 0
                            if (n > 0 && target != null) api.post("/items/$target/movements", JSONObject().put("type", "RESTOCK")
                                .put("quantity", n).put("bucket", "storage").put("note", "Restocked ${p.optString("name")}")
                                .put("client_ref", "app:${UUID.randomUUID()}"))
                        }.onSuccess {
                            Toast.makeText(context, "${p.optString("name")} saved", Toast.LENGTH_SHORT).show(); onDone()
                        }.onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                        saving = false
                    }
                }) { Text(if (saving) "Saving…" else "Save") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
    }

    private fun fmt(v: Double) = if (v % 1.0 == 0.0) "%,.0f".format(v) else "%,.2f".format(v)

    @Composable
    private fun Gauge(label: String, value: Double, pct: Double?, unit: String, color: Color, modifier: Modifier) {
        val fill = ((pct ?: if (value > 0) 100.0 else 0.0) / 100.0).coerceIn(0.0, 1.0).toFloat()
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.height(96.dp).width(78.dp).clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.SurfaceAlt)
                    .border(1.dp, AjiriwaColors.Border, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.BottomCenter,
            ) {
                if (value < 0) {   // less than nothing in the books: red, never drawn as an empty tank (owner 2026-12-07)
                    Box(Modifier.fillMaxSize().background(AjiriwaColors.Danger.copy(alpha = 0.15f)).border(2.dp, AjiriwaColors.Danger, RoundedCornerShape(12.dp)))
                    Text("Below 0", color = AjiriwaColors.Danger, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
                } else {
                    Box(Modifier.fillMaxWidth().fillMaxHeight(fill).background(color))
                    pct?.let { Text(if (it > 150) "Over" else "${it.toInt()}%", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center)) }
                }
            }
            Text("${fmt(value)} $unit", color = if (value < 0) AjiriwaColors.Danger else AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(label, color = AjiriwaColors.TextMuted, fontSize = 11.sp, maxLines = 1)
            if (value < 0) Text("Count it or record the delivery", color = AjiriwaColors.Danger, fontSize = 10.sp, maxLines = 2)
            else if ((pct ?: 0.0) > 150) Text("More than it holds - fix the size", color = AjiriwaColors.Warning, fontSize = 10.sp, maxLines = 2)
        }
    }

    /**
     * Reading entry that looks like a water meter: black wheels (whole m³) and red
     * wheels (100 L / 10 L / 1 L). Starts at the last reading — roll the wheels that moved.
     */
    @Composable
    private fun MeterFace(last: Double?, red: Int, unit: String, allowSame: Boolean = false, onChange: (String) -> Unit) {
        val black = maxOf(5, (last ?: 0.0).toLong().toString().length)
        val start = remember(last, red) {
            val scaled = Math.round((last ?: 0.0) * Math.pow(10.0, red.toDouble()))
            scaled.toString().padStart(black + red, '0').takeLast(black + red).map { it - '0' }
        }
        var digits by remember(last, red) { mutableStateOf(start) }
        LaunchedEffect(digits) {
            val s = digits.joinToString("")
            val whole = s.take(black).toLong().toString()
            val reading = if (red > 0) "$whole.${s.drop(black)}" else whole
            // a fresh start is a first reading: the dials as they are count too (never compared with the old one)
            onChange(if (digits == start && !allowSame) "" else reading)
        }
        fun bump(i: Int, by: Int) { digits = digits.mapIndexed { j, d -> if (j == i) ((d + by) % 10 + 10) % 10 else d } }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(36.dp))
                .background(Brush.radialGradient(listOf(Color(0xFF60A5FA), Color(0xFF1E3A8A))))
                .padding(10.dp),
        ) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(AjiriwaColors.TextPrimary).padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(if (unit == "m3") "m³" else unit.uppercase(), color = AjiriwaColors.Border, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                Row(
                    Modifier.padding(top = 4.dp).clip(RoundedCornerShape(6.dp)).background(AjiriwaColors.TextSecondary)
                        .horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    digits.forEachIndexed { i, d ->
                        val isRed = i >= black
                        if (i == black && red > 0) Text(".", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = AjiriwaColors.SurfaceAlt)
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 1.dp)) {
                            Text("▲", color = AjiriwaColors.Border, fontSize = 14.sp, modifier = Modifier.clickable { bump(i, 1) }.padding(4.dp))
                            Box(
                                Modifier.width(30.dp).height(42.dp).clip(RoundedCornerShape(4.dp))
                                    .background(
                                        Brush.verticalGradient(
                                            if (isRed) listOf(AjiriwaColors.ErrorContainer, AjiriwaColors.Danger, AjiriwaColors.ErrorContainer)
                                            else listOf(AjiriwaColors.OnPrimary, Color(0xFF262626), AjiriwaColors.OnPrimary)
                                        )
                                    )
                                    .clickable { bump(i, 1) },
                                contentAlignment = Alignment.Center,
                            ) { Text("$d", color = AjiriwaColors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace) }
                            Text("▼", color = AjiriwaColors.Border, fontSize = 14.sp, modifier = Modifier.clickable { bump(i, -1) }.padding(4.dp))
                            Text(if (isRed && unit == "m3") listOf("100L", "10L", "1L", "0.1L").getOrElse(i - black) { "" } else "",
                                fontSize = 8.sp, color = AjiriwaColors.Danger)
                        }
                    }
                }
                Text("Tap ▲ ▼ to match the meter", color = AjiriwaColors.TextMuted, fontSize = 10.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }

    /** Is today's meter reading in? Tap a meter to read it (same as the morning lock). */
    @Composable
    private fun TodayMeterCard(api: Api, reload: Int, onRead: (String) -> Unit) {
        var st by remember { mutableStateOf<JSONObject?>(null) }
        LaunchedEffect(reload) { st = runCatching { api.daily() }.getOrNull() }
        val s = st ?: return
        if (!s.optBoolean("required")) return
        val meters = s.optJSONArray("meters").let { a -> if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) } }
        val due = meters.count { !it.optBoolean("done") }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(if (due > 0) AjiriwaColors.Warning.copy(alpha = 0.12f) else AjiriwaColors.Surface).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Today's meter reading", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            meters.forEach { m ->
                val done = m.optBoolean("done")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(m.optString("name"), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 2)
                        Text(
                            if (done) "Read: ${m.optString("reading")} · ${fmt(m.optDouble("litres", 0.0))} ${m.optString("unit")}" else "Not read yet today",
                            color = if (done) AjiriwaColors.TextMuted else AjiriwaColors.Warning, fontSize = 12.sp,
                        )
                    }
                    if (done) OutlinedButton(onClick = { onRead(m.optString("item_id")) }) { Text("Read again") }
                    else Button(onClick = { onRead(m.optString("item_id")) }) { Text("Read now") }
                }
            }
            s.optJSONObject("cash")?.takeIf { it.optBoolean("blocking") }?.let {
                Text("Cash count for ${it.optString("day")} is still missing: the app asks for it at closing.", color = AjiriwaColors.Warning, fontSize = 12.sp)
            }
        }
    }

    /** Two filters in turn: tap when the turn is done (server water_board.record_filter_change, debounced 10 min). */
    /** Owner 2026-12-12: readings the attendant saved after marking the last one wrong. Nothing was balanced: the
     *  owner fixes the last reading (both photos shown) or keeps both, and decides whether the water moves. */
    @Composable
    private fun MeterGapsCard(api: Api, reload: Int) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var gaps by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
        var tick by remember { mutableIntStateOf(0) }
        var open by remember { mutableStateOf<JSONObject?>(null) }
        LaunchedEffect(reload, tick) {
            runCatching { api.meterGaps() }.onSuccess { r ->
                val a = r.optJSONArray("items"); gaps = if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }
            }
        }
        if (gaps.isEmpty()) return
        fun lit(g: JSONObject): String {
            val v = g.optDouble("gap_litres"); if (v.isNaN()) return "-"
            return (if (v > 0) "+" else "") + "%,.0f".format(v) + " " + g.optString("unit", "L").ifBlank { "L" }
        }
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF7ED))) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Gaps to balance (${gaps.size})", fontWeight = FontWeight.SemiBold, color = Color(0xFF9A3412))
                Text("The attendant said the last reading was wrong and saved theirs as it is. Nothing was balanced.",
                    fontSize = 12.sp, color = AjiriwaColors.TextSecondary)
                gaps.forEach { g ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${g.optString("item_name")}: ${g.optJSONObject("previous")?.optDouble("reading")?.let { num(it) } ?: "-"} -> ${num(g.optDouble("reading"))}",
                                fontSize = 14.sp)
                            Text(lit(g) + "  " + g.optString("taken_at").take(16).replace("T", " "), fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                        }
                        Button(onClick = { open = g }) { Text("Balance") }
                    }
                }
            }
        }
        open?.let { g ->
            val prev = g.optJSONObject("previous")
            var fix by remember(g) { mutableStateOf(true) }
            var value by remember(g) { mutableStateOf(prev?.optDouble("ai_reading")?.takeIf { !it.isNaN() }?.let { num(it) } ?: "") }
            var move by remember(g) { mutableStateOf(true) }
            var busy by remember(g) { mutableStateOf(false) }
            var err by remember(g) { mutableStateOf<String?>(null) }
            AlertDialog(
                onDismissRequest = { if (!busy) open = null },
                title = { Text("Balance - ${g.optString("item_name")}") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(g.optString("text"), fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Last" to prev?.optString("photo_url"), "This" to g.optString("photo_url")).forEach { (label, url) ->
                                Column(Modifier.weight(1f)) {
                                    Text(label + " reading", fontSize = 11.sp, color = AjiriwaColors.TextMuted)
                                    if (!url.isNullOrBlank() && url != "null") coil.compose.AsyncImage(model = url, contentDescription = label,
                                        modifier = Modifier.fillMaxWidth().height(90.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                    else Text("No photo", fontSize = 11.sp, color = AjiriwaColors.TextMuted)
                                }
                            }
                        }
                        prev?.optDouble("ai_reading")?.takeIf { !it.isNaN() }?.let { Text("The last photo shows ${num(it)}", fontSize = 12.sp) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = fix, onClick = { fix = true; move = true }, label = { Text("Fix the last reading") })
                            FilterChip(selected = !fix, onClick = { fix = false; move = false }, label = { Text("Keep both") })
                        }
                        if (fix) OutlinedTextField(value, { value = it }, singleLine = true,
                            label = { Text("The last reading should be (at most ${num(g.optDouble("reading"))})") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = move, onCheckedChange = { move = it })
                            Spacer(Modifier.width(8.dp))
                            Text(if (fix) "Count the water between the readings in the tanks" else "Move the ${lit(g)} in the tanks", fontSize = 13.sp)
                        }
                        err?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 13.sp) }
                    }
                },
                confirmButton = {
                    Button(enabled = !busy && (!fix || value.isNotBlank()), onClick = {
                        busy = true
                        scope.launch {
                            val body = JSONObject().put("action", if (fix) "fix_previous" else "accept").put("move_water", move)
                            if (fix) body.put("reading", value)
                            runCatching { api.balanceGap(g.getString("id"), body) }
                                .onSuccess { Toast.makeText(context, "Balanced", Toast.LENGTH_SHORT).show(); open = null; tick++ }
                                .onFailure { err = it.message }
                            busy = false
                        }
                    }) { Text(if (busy) "Saving..." else "Balance") }
                },
                dismissButton = { TextButton(enabled = !busy, onClick = { open = null }) { Text("Cancel") } },
            )
        }
    }

    @Composable
    private fun FilterCard(api: Api) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var f by remember { mutableStateOf<JSONObject?>(null) }
        var ask by remember { mutableStateOf(false) }
        var saving by remember { mutableStateOf(false) }
        // filter photos (owner 2026-12-12): after the change, a photo of the filter taken out and of the new one
        var photosOpen by remember { mutableStateOf(false) }
        var checks by remember { mutableStateOf<JSONObject?>(null) }
        var history by remember { mutableStateOf(false) }   // every change + its orders, km, owner recall
        LaunchedEffect(Unit) { f = runCatching { api.filters() }.getOrNull() }
        LaunchedEffect(photosOpen) { if (!photosOpen) checks = runCatching { api.filterChecks() }.getOrNull() }
        val s = f ?: return
        if (s.optBoolean("no_filters")) return          // water bought purified: no filters to change
        val overdue = s.optBoolean("overdue")
        val hours = s.optDouble("due_in_hours")
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(if (overdue) AjiriwaColors.Danger.copy(alpha = 0.10f) else AjiriwaColors.Surface).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Filters", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(
                when {
                    !s.optBoolean("started") -> "No filter change recorded yet. Tap below the next time you change them."
                    overdue -> "Change is due now (every ${s.optInt("every_days")} days)."
                    !hours.isNaN() -> "Next change in ${if (hours >= 48) "${(hours / 24).toInt()} days" else "${hours.toInt()} hours"} (every ${s.optInt("every_days")} days)."
                    else -> "Every ${s.optInt("every_days")} days."
                },
                color = if (overdue) AjiriwaColors.Danger else AjiriwaColors.TextSecondary, fontSize = 13.sp,
            )
            s.optString("last_change").takeIf { it.length >= 16 }?.let {
                Text("Last change ${com.example.psbill.ui.components.Fmt.dateTime(it)}", color = AjiriwaColors.TextMuted, fontSize = 11.sp)
            }
            checks?.optJSONArray("checks")?.optJSONObject(0)?.let { c ->
                val flag = c.optBoolean("flag")
                Text("Last filter photos: " + (c.optString("text").takeIf { it.isNotBlank() && it != "null" } ?: when (c.optString("status")) {
                    "PENDING" -> "the AI is checking them"; "PHOTOS" -> "saved"; else -> c.optString("status").lowercase() }),
                    color = if (flag) AjiriwaColors.Danger else AjiriwaColors.TextSecondary, fontSize = 12.sp,
                    fontWeight = if (flag) FontWeight.SemiBold else FontWeight.Normal)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { photosOpen = true }, enabled = !saving) { Text(if (saving) "Saving…" else "Change filters") }
                TextButton(onClick = { ask = true }, enabled = !saving) { Text("Already changed") }
            }
            if (s.optBoolean("started")) TextButton(onClick = { history = true }) { Text("Filter history: orders and km") }
        }
        if (history) com.example.psbill.ui.FilterHistoryDialog(api.ctx.baseUrl, api.ctx.headers, api.ctx.partnerId) { history = false }
        if (photosOpen) FilterPhotosDialog(api, onChanged = { f = it }) { photosOpen = false }
        if (ask) AlertDialog(
            onDismissRequest = { ask = false },
            title = { Text("Filter changed?") },
            text = { Text("The first filter came out, the second moved up and a new one went in second.") },
            confirmButton = {
                TextButton(onClick = {
                    ask = false; saving = true
                    scope.launch {
                        runCatching { api.filterChanged() }.onSuccess { f = it
                            Toast.makeText(context, "Filter change saved", Toast.LENGTH_SHORT).show() }
                            .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                        saving = false
                    }
                }) { Text("Yes, changed") }
            },
            dismissButton = { TextButton(onClick = { ask = false }) { Text("Cancel") } },
        )
    }

    /** Guided filter change (owner 2026-12-12): 1. photo of both filters as they are, 2. change them (first out, second
     *  moves to the first place, new one second) = the change is recorded, 3. photo after; both photos go to the AI. */
    @Composable
    private fun FilterPhotosDialog(api: Api, onChanged: (JSONObject) -> Unit, onDone: () -> Unit) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var before by remember { mutableStateOf<MeterShot?>(null) }
        var after by remember { mutableStateOf<MeterShot?>(null) }
        var changed by remember { mutableStateOf(false) }
        var camera by remember { mutableStateOf<String?>(null) }   // "before" | "after"
        var busy by remember { mutableStateOf(false) }
        if (camera != null) {
            MeterScanner(if (camera == "before") "both filters before the change" else "both filters after the change", hint = null, onShot = { shot ->
                if (camera == "before") before = shot else after = shot
                camera = null
            }, onClose = { camera = null })
            return
        }
        @Composable
        fun shotRow(label: String, shot: MeterShot?, enabled: Boolean, key: String) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (shot != null) coil.compose.AsyncImage(model = shot.photo, contentDescription = label,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)))
                Text(label, modifier = Modifier.weight(1f), color = if (enabled) AjiriwaColors.TextPrimary else AjiriwaColors.TextMuted)
                OutlinedButton(onClick = { camera = key }, enabled = enabled) { Text(if (shot != null) "Retake" else "Take") }
            }
        }
        AlertDialog(
            onDismissRequest = onDone,
            title = { Text("Change the filters") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("1. Photo of both filters as they are now, before you touch them.", color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                    shotRow("Before the change", before, !changed, "before")
                    Text("2. Throw away the FIRST filter (raw water side), move the SECOND one to the first place, put a NEW filter second.",
                        color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                    if (!changed) Button(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            runCatching { api.filterChanged() }.onSuccess { onChanged(it); changed = true }
                                .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                            busy = false
                        }
                    }) { Text(if (before == null) "Changed (no photo before)" else "I changed them") }
                    else Text("Change saved.", color = AjiriwaColors.Success, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("3. Photo of both filters after the change. The AI checks the first filter was dirty, the second moved to the first place and the new one is really new.",
                        color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                    shotRow("After the change", after, changed, "after")
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && changed && (before != null || after != null), onClick = {
                    busy = true
                    scope.launch {
                        runCatching { api.filterPhotos(before?.photo, after?.photo) }
                            .onSuccess { Toast.makeText(context, it.optString("message", "Photos saved"), Toast.LENGTH_LONG).show(); onDone() }
                            .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                        busy = false
                    }
                }) { Text(if (busy) "Sending…" else "Send photos") }
            },
            dismissButton = { TextButton(onClick = onDone) { Text(if (changed) "Skip photos" else "Cancel") } },
        )
    }

    @Composable
    private fun LevelCard(item: JSONObject, attendant: Boolean, onAction: (String) -> Unit) {
        val unit = item.optString("unit")
        val bulk = item.optString("kind") == "BULK"
        val flags = item.optJSONArray("flags")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AjiriwaColors.Surface).padding(14.dp)) {
            Text(item.optString("name"), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            if (item.optBoolean("meter_enabled")) Text(
                "Meter${item.optString("meter_number").takeIf { it.isNotBlank() && it != "null" }?.let { " $it" } ?: ""} · last ${fmt(item.optDouble("last_meter_reading", 0.0))} ${item.optString("meter_unit").takeIf { it != "null" } ?: ""}" +
                    (item.optString("last_meter_at").takeIf { it.length >= 16 }?.let { " · ${com.example.psbill.ui.components.Fmt.dateTime(it)}" } ?: ""),
                color = AjiriwaColors.TextMuted, fontSize = 11.sp,
            )
            // one tank (water bought purified, DISPENSE): no second tank to draw
            val oneTank = bulk && !item.optBoolean("has_ready_tank", true)
            if (oneTank) Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.Center) {
                Gauge(item.optString("storage_label"), item.optDouble("storage_qty", 0.0), item.optDouble("storage_pct").takeIf { !it.isNaN() }, unit,
                    Color(0xFF0EA5E9), Modifier.fillMaxWidth(0.6f))
            } else Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Gauge(item.optString("storage_label"), item.optDouble("storage_qty", 0.0), item.optDouble("storage_pct").takeIf { !it.isNaN() }, unit, AjiriwaColors.TextMuted, Modifier.weight(1f))
                Text("→", color = AjiriwaColors.TextMuted, fontSize = 22.sp)
                Gauge(item.optString("ready_label"), item.optDouble("ready_qty", 0.0), item.optDouble("ready_pct").takeIf { !it.isNaN() }, unit,
                    if (bulk) Color(0xFF0EA5E9) else AjiriwaColors.Success, Modifier.weight(1f))
            }
            if ("METER_READING_NEEDED" in flags) {
                val awaiting = item.optDouble("awaiting_meter_qty", 0.0)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AjiriwaColors.Warning.copy(alpha = 0.15f))
                        .clickable { onAction("METER") }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (awaiting > 0) "${fmt(awaiting)} $unit sold beyond the last meter reading — tap to enter the new reading"
                        else "Meter reading due — tap to enter it",
                        color = AjiriwaColors.Warning, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            flags.filter { it != "METER_READING_NEEDED" }.forEach { f ->
                Text(
                    when (f) {
                        "COUNT_NEEDED" -> "Count needed — sold more than recorded (use Edit levels)"
                        "REORDER" -> "Reorder — storage low"
                        "SENSOR_MISMATCH" -> "A sensor reads differently from the books — check and count"
                        else -> "Low ready stock"
                    },
                    color = AjiriwaColors.Warning, fontSize = 12.sp,
                )
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (item.optBoolean("meter_enabled")) AssistChip(onClick = { com.example.psbill.core.OpenRequests.meter.value = true },
                    label = { Text("Read the meter", fontWeight = FontWeight.Bold) })
                AssistChip(onClick = { onAction("RESTOCK") }, label = { Text("Restock") })
                // bottles / gas: restock or count one product (size) on its own (owner 2026-12-06); water stays whole
                if (item.optBoolean("can_split") && !attendant) AssistChip(onClick = { onAction("RESTOCK_ONE") }, label = { Text("Restock one product") })
                AssistChip(onClick = { onAction("TRANSFER") }, label = { Text(item.optString("transfer_label")) })
                AssistChip(onClick = { onAction("SALE") }, label = { Text("Sale") })
                AssistChip(onClick = { onAction("WASTE") }, label = { Text("Loss / spoiled") })
                if (bulk) AssistChip(onClick = { onAction("BACKWASH") }, label = { Text("Backwash") })
                if (item.optBoolean("meter_enabled")) AssistChip(onClick = { onAction("RECYCLE") }, label = { Text("Recycle (not clean)") })
                if (!attendant) AssistChip(onClick = { onAction("EDIT") }, label = { Text("Edit levels") })
                AssistChip(onClick = { onAction("STOCK_TAKE") }, label = { Text("Stock take") })
                if (!attendant && bulk) AssistChip(onClick = { onAction("FRESH_START") }, label = { Text("Start fresh") })
                // owner 2026-12-13 (Fortress Water): a shop with one tank never sees a purified tank
                if (!attendant && isWaterTank(item)) AssistChip(onClick = { onAction("TANKS") },
                    label = { Text(if (oneTank) "Tanks: one" else "Tanks: two") })
                // which meter the shop has, picked by picture: the reading screen is drawn like it (owner only)
                if (!attendant && item.optBoolean("meter_enabled") && isWaterTank(item)) AssistChip(onClick = { onAction("METER_PICTURE") },
                    label = { Text("Meter picture") })
            }
        }
    }

    /**
     * One tank or two (server stock_ledger.set_mode, PUT .../items/<id> {meter_mode}): TWO = raw tank -> filters ->
     * purified tank (PURIFY); ONE = one tank the water goes from straight to the customers (DISPENSE). Going to one
     * tank, what the books held in the purified tank joins the one tank, so the levels stay whole.
     */
    @Composable
    private fun TanksDialog(api: Api, item: JSONObject, onDone: () -> Unit, onDismiss: () -> Unit) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val now = if (item.optString("meter_mode").uppercase() == "DISPENSE") "DISPENSE" else "PURIFY"
        var pick by remember { mutableStateOf(now) }
        var saving by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("How many tanks? — ${item.optString("name")}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("DISPENSE" to ("One tank" to "The water goes from this one tank straight to the customers. No purified tank is shown."),
                        "PURIFY" to ("Two tanks" to "Raw water tank -> filters -> purified tank, then to the customers.")).forEach { (m, t) ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { pick = m }.padding(6.dp), verticalAlignment = Alignment.Top) {
                            RadioButton(selected = pick == m, onClick = { pick = m })
                            Column {
                                Text(t.first, fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary)
                                Text(t.second, fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                            }
                        }
                    }
                    if (pick == "DISPENSE" && now != "DISPENSE" && item.optDouble("ready_qty", 0.0) != 0.0)
                        Text("The ${fmt(item.optDouble("ready_qty"))} ${item.optString("unit")} in ${item.optString("ready_label")} joins ${item.optString("storage_label")}.",
                            fontSize = 12.sp, color = AjiriwaColors.Warning)
                }
            },
            confirmButton = {
                TextButton(enabled = !saving && pick != now, onClick = {
                    saving = true
                    scope.launch {
                        runCatching { api.put("/items/${item.getString("id")}", JSONObject().put("meter_mode", pick)) }
                            .onSuccess { Toast.makeText(context, if (pick == "DISPENSE") "One tank now" else "Two tanks now", Toast.LENGTH_SHORT).show(); onDone() }
                            .onFailure { saving = false; Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
    }

    /**
     * One meter reading, photo first (owner 2026-12-13, every meter reading): the camera guides the zoom and shows the
     * numbers it sees, the photo's reading fills the box, the attendant types any correction (faster than the wheels,
     * which stay one tap away). What is typed is saved; the photo goes with it and the AI checks it for the owner.
     */
    @Composable
    private fun PhotoReading(item: JSONObject, value: String, onValue: (String) -> Unit, photoRead: JSONObject?, photoBusy: Boolean,
                             photoNote: String?, faceDecimals: Int?, mu: String, allowSame: Boolean = false,
                             refusal: JSONObject? = null, ctx: com.example.psbill.core.ModuleContext? = null, onTake: () -> Unit) {
        var wheels by remember(item.optString("id")) { mutableStateOf(false) }
        OutlinedButton(onClick = onTake, enabled = !photoBusy, modifier = Modifier.fillMaxWidth()) {
            Text(if (photoBusy) "Reading the photo..." else if (photoRead != null) "Take the photo again" else "Take a photo of the meter")
        }
        photoNote?.let { Text(it, fontSize = 12.sp, color = if (photoRead != null) AjiriwaColors.TextSecondary else AjiriwaColors.Danger) }
        if (refusal != null && ctx != null) BuyAiChecks(ctx, refusal)
        photoRead?.optDouble("reading")?.takeIf { !it.isNaN() }?.let {
            Text("The photo shows ${fmt(it)}. Check every number against the meter and correct it below.", fontSize = 12.sp, color = AjiriwaColors.TextSecondary)
            MeterLayoutRead(it, MeterHint.of(item))
        }
        OutlinedTextField(value, { v -> onValue(v.replace(',', '.').filter { it.isDigit() || it == '.' }) },
            label = { Text("Meter now shows ($mu)") }, singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 20.sp, fontWeight = FontWeight.Bold),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
        if (faceDecimals != null) {
            TextButton(onClick = { wheels = !wheels }) { Text(if (wheels) "Hide the wheels" else "Set it with the wheels instead") }
            if (wheels) MeterFace(value.toDoubleOrNull() ?: item.optDouble("last_meter_reading").takeIf { !it.isNaN() }, faceDecimals, mu,
                allowSame = allowSame) { onValue(it) }
        }
    }

    @Composable
    private fun ActionDialog(api: Api, item: JSONObject, action: String, onDone: () -> Unit, onDismiss: () -> Unit) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var confirm by remember { mutableStateOf<ConfirmAsk?>(null) }   // the last edit, to resend with confirm: true
        var asked by remember { mutableStateOf<ConfirmNeeded?>(null) }
        asked?.let { c ->
            ConfirmDialog(c, onCancel = { asked = null }) {
                asked = null
                scope.launch {
                    runCatching { confirm!!.send(true) }
                        .onSuccess { r -> savedNote(r)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }; onDone() }
                        .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                }
            }
        }
        val unit = item.optString("unit")
        fun v(k: String) = item.optDouble(k).takeIf { !it.isNaN() }?.let { fmt(it).replace(",", "") } ?: ""
        var amount by remember { mutableStateOf(if (action == "EDIT") v("storage_qty") else "") }
        // one tank (server has_ready_tank false, Tanks: one): no purified tank to fill in, count or start from
        val oneTank = item.optString("kind") == "BULK" && !item.optBoolean("has_ready_tank", true)
        var amount2 by remember { mutableStateOf(if (action == "EDIT" && !oneTank) v("ready_qty") else "") }
        var cap1 by remember { mutableStateOf(v("storage_capacity")) }
        var cap2 by remember { mutableStateOf(if (oneTank) "" else v("ready_capacity")) }
        var note by remember { mutableStateOf("") }
        // owner 2026-12-12: every fresh start has a reason (server stock_ledger.FRESH_REASONS), shown on its reading
        var freshReason by remember { mutableStateOf("") }
        var reading by remember { mutableStateOf("") }
        // Start fresh photo (owner 2026-12-13): the meter scanner reads it, the reading fills in, the photo is kept
        var camera by remember { mutableStateOf(false) }
        var photoRead by remember { mutableStateOf<JSONObject?>(null) }    // meter-read answer {read_id, reading, ...}
        var photoBusy by remember { mutableStateOf(false) }
        var photoNote by remember { mutableStateOf<String?>(null) }
        var photoErr by remember { mutableStateOf<JSONObject?>(null) }
        var reason by remember { mutableStateOf(if (item.optString("kind") == "BULK") "LEAK" else "SPOILED") }
        var bucket by remember { mutableStateOf(if (action in listOf("RESTOCK", "BACKWASH")) "storage" else "ready") }
        var saving by remember { mutableStateOf(false) }
        if (camera) {
            MeterScanner(item.optString("name"), onShot = { shot ->
                camera = false; photoBusy = true; photoNote = null
                scope.launch {
                    val r = runCatching { aiMeterRead(api.ctx, item.getString("id"), shot, fresh = action == "FRESH_START") }
                        .getOrElse { JSONObject().put("error", it.message ?: "No connection") }
                    photoBusy = false
                    photoNote = freshPhotoNote(r)
                    photoErr = r.takeIf { it.has("error") }
                    if (!r.has("error") && r.optString("read_id").isNotBlank()) {
                        photoRead = r
                        r.optDouble("reading").takeIf { !it.isNaN() }?.let { v ->
                            val t = java.math.BigDecimal(v).stripTrailingZeros().toPlainString()
                            if (action == "FRESH_START") reading = t else amount = t
                        }
                    }
                }
            }, onClose = { camera = false })
            return
        }
        val title = when (action) {
            "RESTOCK" -> "Restock"; "METER" -> "Meter reading"; "TRANSFER" -> item.optString("transfer_label")
            "SALE" -> "Sale"; "WASTE" -> "Loss / spoiled"; "BACKWASH" -> "Backwash"; "EDIT" -> "Edit levels"
            "RECYCLE" -> "Recycle water"; "FRESH_START" -> "Start fresh"; else -> "Stock take"
        }
        val num = KeyboardOptions(keyboardType = KeyboardType.Decimal)
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("$title — ${item.optString("name")}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${item.optString("storage_label")}: ${fmt(item.optDouble("storage_qty"))} $unit" +
                        (if (oneTank) "" else " · ${item.optString("ready_label")}: ${fmt(item.optDouble("ready_qty"))} $unit"), fontSize = 12.sp)
                    when (action) {
                        "METER" -> {
                            val mu = item.optString("meter_unit").takeIf { it != "null" } ?: ""
                            val decimals = item.optInt("meter_decimals", -1).takeIf { !item.isNull("meter_decimals") && it >= 0 }
                            val faceDecimals = decimals ?: if (mu == "m3") 1 else null
                            PhotoReading(item, amount, { amount = it }, photoRead, photoBusy, photoNote, faceDecimals, mu, refusal = photoErr, ctx = api.ctx) { camera = true }
                            if (faceDecimals != null) {
                                val step = item.optDouble("meter_step")
                                if (!step.isNaN()) Text("Each red step = ${fmt(step)} $unit", fontSize = 11.sp, color = AjiriwaColors.TextMuted)
                            } else {
                            }
                            val last = item.optDouble("last_meter_reading")
                            val awaiting = item.optDouble("awaiting_meter_qty", 0.0)
                            if (!last.isNaN()) Text("Last reading ${fmt(last)} $mu", fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                            if (awaiting > 0) Text("${fmt(awaiting)} $unit was sold beyond the last reading — this reading settles it.", fontSize = 12.sp, color = AjiriwaColors.Warning)
                            amount.toDoubleOrNull()?.let { r ->
                                if (!last.isNaN()) {
                                    var d = r - last
                                    val roll = item.optDouble("meter_rollover")
                                    if (d < 0 && !roll.isNaN() && roll > 0) d = roll - last + r
                                    val pumped = d * item.optDouble("meter_factor", 1.0)
                                    Text(
                                        when {
                                            d <= 0 -> "The reading must be higher than the last one"
                                            awaiting <= 0 -> "${fmt(pumped)} $unit pumped → ${item.optString("ready_label")}"
                                            pumped >= awaiting -> "${fmt(pumped)} $unit pumped: ${fmt(awaiting)} $unit settles sales, ${fmt(pumped - awaiting)} $unit added"
                                            else -> "${fmt(pumped)} $unit pumped — ${fmt(awaiting - pumped)} $unit less than was sold; you'll be asked to count"
                                        },
                                        fontSize = 12.sp, color = if (d > 0) AjiriwaColors.TextPrimary else AjiriwaColors.Danger,
                                    )
                                }
                            }
                        }
                        "RECYCLE" -> {
                            // owner 2026-11-29: pumped through the meter but not clean enough -> back to the raw tank
                            Text("The water went through the meter but is not clean enough. Enter the meter reading now: the litres it shows go back from ${item.optString("ready_label")} to ${item.optString("storage_label")} to be purified again.", fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                            val mu = item.optString("meter_unit").takeIf { it != "null" } ?: ""
                            val decimals = item.optInt("meter_decimals", -1).takeIf { !item.isNull("meter_decimals") && it >= 0 }
                            val faceDecimals = decimals ?: if (mu == "m3") 1 else null
                            PhotoReading(item, amount, { amount = it }, photoRead, photoBusy, photoNote, faceDecimals, mu, refusal = photoErr, ctx = api.ctx) { camera = true }
                            val last = item.optDouble("last_meter_reading")
                            amount.toDoubleOrNull()?.let { r ->
                                if (!last.isNaN()) {
                                    val d = (r - last) * item.optDouble("meter_factor", 1.0)
                                    Text(if (d > 0) "The meter shows ${fmt(d)} $unit since the last reading" else "The reading must be higher than the last one",
                                        fontSize = 12.sp, color = if (d > 0) AjiriwaColors.TextPrimary else AjiriwaColors.Danger)
                                }
                            }
                            OutlinedTextField(amount2, { amount2 = it }, label = { Text("Litres to recycle (empty = all)") }, keyboardOptions = num, singleLine = true)
                        }
                        "EDIT" -> {
                            Text("Set the levels as they are now — the change is kept in the history.", fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                            OutlinedTextField(amount, { amount = it }, label = { Text("${item.optString("storage_label")} ($unit)") }, keyboardOptions = num, singleLine = true)
                            OutlinedTextField(cap1, { cap1 = it }, label = { Text("${item.optString("storage_label")} capacity") }, keyboardOptions = num, singleLine = true)
                            if (!oneTank) OutlinedTextField(amount2, { amount2 = it }, label = { Text("${item.optString("ready_label")} ($unit)") }, keyboardOptions = num, singleLine = true)
                            if (!oneTank) OutlinedTextField(cap2, { cap2 = it }, label = { Text("${item.optString("ready_label")} capacity") }, keyboardOptions = num, singleLine = true)
                        }
                        "FRESH_START" -> {
                            // owner 2026-12-07: a milestone - measured levels + today's meter reading start the books again
                            Text("Why start fresh?", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("wrong_readings" to "Wrong readings", "meter_replaced" to "Meter replaced", "levels_wrong" to "Levels wrong",
                                    "tanks_cleaned" to "Tanks cleaned", "new_setup" to "New setup", "other" to "Other").forEach { (k, l) ->
                                    FilterChip(selected = freshReason == k, onClick = { freshReason = k }, label = { Text(l) })
                                }
                            }
                            if (freshReason == "other") Text("Write the reason in the note.", fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                            Text("Measure the tanks and read the meter now. These become the new starting point: nothing before " +
                                "today counts as missing or as water from nowhere, and every reading from now is checked against the orders.",
                                fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                            OutlinedTextField(cap1, { cap1 = it }, label = { Text("${item.optString("storage_label")} size ($unit)") }, keyboardOptions = num, singleLine = true)
                            if (!oneTank) OutlinedTextField(cap2, { cap2 = it }, label = { Text("${item.optString("ready_label")} size ($unit)") }, keyboardOptions = num, singleLine = true)
                            OutlinedTextField(amount, { amount = it }, label = { Text("In ${item.optString("storage_label")} now ($unit)") }, keyboardOptions = num, singleLine = true)
                            if (!oneTank) OutlinedTextField(amount2, { amount2 = it }, label = { Text("In ${item.optString("ready_label")} now ($unit)") }, keyboardOptions = num, singleLine = true)
                            if (item.optBoolean("meter_enabled")) {
                                val mu = item.optString("meter_unit").takeIf { it != "null" } ?: ""
                                val decimals = item.optInt("meter_decimals", -1).takeIf { !item.isNull("meter_decimals") && it >= 0 }
                                val faceDecimals = decimals ?: if (mu == "m3") 1 else null
                                Text("Meter reading now", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                PhotoReading(item, reading, { reading = it }, photoRead, photoBusy, photoNote, faceDecimals, mu, allowSame = true, refusal = photoErr, ctx = api.ctx) { camera = true }
                            }
                        }
                        "STOCK_TAKE" -> {
                            OutlinedTextField(amount, { amount = it }, label = { Text("${item.optString("storage_label")} counted") }, keyboardOptions = num, singleLine = true)
                            if (!oneTank) OutlinedTextField(amount2, { amount2 = it }, label = { Text("${item.optString("ready_label")} counted") }, keyboardOptions = num, singleLine = true)
                        }
                        else -> {
                            OutlinedTextField(amount, { amount = it }, label = { Text("Quantity ($unit)") }, keyboardOptions = num, singleLine = true)
                            if (action == "TRANSFER" && item.optBoolean("meter_enabled")) {
                                Text("The next meter reading counts this, so it is never moved twice. Still read the meter every day.", fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                            }
                        }
                    }
                    if (action in listOf("WASTE", "BACKWASH")) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = bucket == "storage", onClick = { bucket = "storage" }, label = { Text(item.optString("storage_label")) })
                        FilterChip(selected = bucket == "ready", onClick = { bucket = "ready" }, label = { Text(item.optString("ready_label")) })
                    }
                    if (action == "WASTE") Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("SPOILED", "DAMAGED", "EXPIRED", "LEAK", "THEFT", "OTHER").forEach { r ->
                            FilterChip(selected = reason == r, onClick = { reason = r }, label = { Text(r.lowercase().replaceFirstChar(Char::uppercase)) })
                        }
                    }
                    OutlinedTextField(note, { note = it }, label = { Text("Note (optional)") })
                }
            },
            confirmButton = {
                TextButton(enabled = !saving && (if (action == "FRESH_START") amount.isNotBlank() && (!item.optBoolean("meter_enabled") || reading.isNotBlank())
                        && freshReason.isNotBlank() && (freshReason != "other" || note.isNotBlank())
                        else amount.isNotBlank() || (action in listOf("STOCK_TAKE", "EDIT") && amount2.isNotBlank())), onClick = {
                    saving = true
                    scope.launch {
                        val id = item.getString("id")
                        runCatching {
                            when (action) {
                                "METER" -> api.meter(id, amount, photoRead?.optString("read_id")).let { r ->   // through the daily check, so it unlocks the app too
                                    r.optJSONArray("results")?.optJSONObject(0)?.let { JSONObject().put("message", it.optString("message")) } ?: r
                                }
                                "EDIT" -> JSONObject().apply {
                                    amount.toDoubleOrNull()?.let { put("storage", it) }; amount2.toDoubleOrNull()?.let { put("ready", it) }
                                    put("storage_capacity", cap1.toDoubleOrNull() ?: JSONObject.NULL); put("ready_capacity", cap2.toDoubleOrNull() ?: JSONObject.NULL)
                                    put("note", note)
                                }.let { b -> confirm = ConfirmAsk { yes -> api.put("/items/$id/levels", b.apply { if (yes) put("confirm", true) }) }; confirm!!.send(false) }
                                "FRESH_START" -> api.post("/items/$id/fresh-start", JSONObject().apply {
                                    put("storage", amount); if (amount2.isNotBlank()) put("ready", amount2)
                                    if (reading.isNotBlank()) put("reading", reading)
                                    if (cap1.isNotBlank()) put("storage_capacity", cap1); if (cap2.isNotBlank()) put("ready_capacity", cap2)
                                    put("note", note); put("reason", freshReason)
                                    photoRead?.optString("read_id")?.takeIf { it.isNotBlank() }?.let { put("ai_read_id", it) }   // the photo stays with the reading
                                }).also { r ->
                                    r.put("message", "Started fresh: ${fmt(r.optDouble("storage"))} $unit in storage, ${fmt(r.optDouble("ready"))} $unit ready" +
                                        (if (r.isNull("reading")) "" else ", meter at ${fmt(r.optDouble("reading"))}") + ". Counting from now.")
                                }
                                "RECYCLE" -> api.post("/items/$id/recycle", JSONObject().apply {
                                    put("reading", amount.toDouble()); amount2.toDoubleOrNull()?.let { put("litres", it) }
                                    photoRead?.optString("read_id")?.takeIf { it.isNotBlank() }?.let { put("ai_read_id", it) }   // the photo goes on the reading
                                    put("note", note); put("client_ref", "app:${UUID.randomUUID()}")
                                })
                                "STOCK_TAKE" -> JSONObject().apply {
                                    amount.toDoubleOrNull()?.let { put("storage", it) }; amount2.toDoubleOrNull()?.let { put("ready", it) }; put("note", note)
                                }.let { b -> confirm = ConfirmAsk { yes -> api.post("/items/$id/stock-take", b.apply { if (yes) put("confirm", true) }) }; confirm!!.send(false) }
                                else -> api.post("/items/$id/movements", JSONObject().apply {
                                    put("type", action); put("quantity", amount.toDouble()); put("bucket", bucket); put("reason", reason)
                                    put("note", note); put("client_ref", "app:${UUID.randomUUID()}")
                                })
                            }
                        }.onSuccess { r ->
                            savedNote(r)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                            onDone()
                        }.onFailure { e -> if (e is ConfirmNeeded) asked = e else Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() }
                        saving = false
                    }
                }) { Text(if (saving) "Saving…" else "Save") }
            },
            dismissButton = {
                Row {
                    if (action == "FRESH_START" && item.optBoolean("meter_enabled")) TextButton(enabled = !saving && amount.isNotBlank() && freshReason.isNotBlank() && (freshReason != "other" || note.isNotBlank()), onClick = {
                        // owner 2026-12-12: the tank levels are set now; the attendant's next reading starts the meter
                        saving = true
                        scope.launch {
                            runCatching { api.post("/items/${item.getString("id")}/fresh-start", JSONObject().put("next_reading", true).put("note", note).put("reason", freshReason)
                                .put("storage", amount).apply {
                                    if (amount2.isNotBlank()) put("ready", amount2)
                                    if (cap1.isNotBlank()) put("storage_capacity", cap1); if (cap2.isNotBlank()) put("ready_capacity", cap2)
                                }) }
                                .onSuccess {
                                    Toast.makeText(context, "Tanks set now. The next meter reading starts the meter again; the one after it is checked against the orders.", Toast.LENGTH_LONG).show()
                                    onDone()
                                }.onFailure { e -> Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() }
                            saving = false
                        }
                    }) { Text("At next reading") }
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }
            },
        )
    }

    @Composable
    private fun Activity(api: Api, reload: Int, canReverse: Boolean, onChanged: () -> Unit) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
        var reverseAsk by remember { mutableStateOf<Pair<String, ConfirmNeeded>?>(null) }
        reverseAsk?.let { (id, c) ->
            ConfirmDialog(c, onCancel = { reverseAsk = null }) {
                reverseAsk = null
                scope.launch {
                    runCatching { api.post("/movements/$id/void", JSONObject().put("confirm", true)) }
                        .onSuccess { r -> savedNote(r)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }; onChanged() }
                        .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                }
            }
        }
        LaunchedEffect(reload) {
            rows = runCatching { api.movements().optJSONArray("items") ?: JSONArray() }.getOrElse { JSONArray() }.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(rows, key = { it.getString("id") }) { m ->
                val voided = m.optBoolean("voided")
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AjiriwaColors.Surface).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${m.optString("item_name")} · ${typeLabel(m.optString("type"))}${if (voided) " (reversed)" else ""}",
                            color = if (voided) AjiriwaColors.TextMuted else AjiriwaColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("${fmt(m.optDouble("quantity"))} ${m.optString("unit")} · ${com.example.psbill.ui.components.Fmt.dateTime(m.optString("created_at"))} · ${m.optString("recorded_by_name", "")}",
                            color = AjiriwaColors.TextMuted, fontSize = 11.sp)
                        m.optString("note").takeIf { it.isNotBlank() && it != "null" }?.let { Text(it, color = AjiriwaColors.TextSecondary, fontSize = 11.sp) }
                    }
                    if (canReverse && !voided && m.optString("type") != "VOID") TextButton(onClick = {
                        scope.launch {
                            val id = m.getString("id")
                            runCatching { api.post("/movements/$id/void", JSONObject()) }
                                .onSuccess { r -> savedNote(r)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }; onChanged() }
                                .onFailure { e -> if (e is ConfirmNeeded) reverseAsk = id to e else Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() }
                        }
                    }) { Text("Reverse", color = AjiriwaColors.Danger, fontSize = 12.sp) }
                }
            }
        }
    }

    private fun typeLabel(t: String) = when (t) {
        "RESTOCK" -> "Restock"; "TRANSFER" -> "Processed / moved"; "SALE" -> "Sale"; "WASTE" -> "Loss"
        "BACKWASH" -> "Backwash"; "RECYCLE" -> "Recycled"; "ADJUSTMENT" -> "Adjustment"; "RETURN" -> "Returned"; "VOID" -> "Reversal"; else -> t
    }

    @Composable
    private fun Report(api: Api, reload: Int) {
        var days by remember { mutableIntStateOf(7) }
        var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
        LaunchedEffect(days, reload) {
            rows = runCatching { api.flow(days).optJSONArray("items") ?: JSONArray() }.getOrElse { JSONArray() }.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1 to "Today", 7 to "7 days", 30 to "30 days").forEach { (d, l) -> FilterChip(selected = days == d, onClick = { days = d }, label = { Text(l) }) }
                }
            }
            items(rows) { r ->
                val it = r.getJSONObject("item")
                val u = it.optString("unit")
                fun agg(k: String) = r.optJSONObject(k)
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.Surface).padding(12.dp)) {
                    Text(it.optString("name"), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold)
                    listOf(
                        "Restocked" to agg("restocked"), "Processed / moved" to agg("transferred"), "Sold" to agg("sold"),
                        "Lost" to agg("wasted"), "Backwash" to agg("backwash"),
                    ).forEach { (label, a) ->
                        if (a != null && a.optDouble("qty") > 0) Row(Modifier.fillMaxWidth()) {
                            Text(label, color = AjiriwaColors.TextMuted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Text("${fmt(a.optDouble("qty"))} $u · ${a.optInt("count")}×", color = AjiriwaColors.TextPrimary, fontSize = 13.sp)
                        }
                    }
                    val variance = r.optDouble("stock_take_variance")
                    if (variance != 0.0) Text("Stock-take variance: ${fmt(variance)} $u", color = if (variance < 0) AjiriwaColors.Danger else AjiriwaColors.Success, fontSize = 12.sp)
                    val c = r.getJSONObject("closing")
                    Text("Now: ${fmt(c.optDouble("storage"))} + ${fmt(c.optDouble("ready"))} $u", color = AjiriwaColors.Primary, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }

    /**
     * Tally (owner): tank levels vs the stock records over 60 days (GET .../tally): how often a tank went below zero,
     * readings lower than the one before, saved levels off the records, plain-word problems per item.
     * "Correct levels" first lists the changes (tally/fix dry_run), then makes them after the owner confirms.
     */
    @Composable
    private fun Tally(api: Api, reload: Int, onFixed: () -> Unit) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var days by remember { mutableIntStateOf(60) }
        var data by remember { mutableStateOf<JSONObject?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var plan by remember { mutableStateOf<List<JSONObject>?>(null) }
        var busy by remember { mutableStateOf(false) }
        var again by remember { mutableIntStateOf(0) }
        LaunchedEffect(days, reload, again) {
            runCatching { api.tally(days) }.onSuccess { data = it; error = null }.onFailure { error = it.message }
        }
        fun pct(v: Double) = if (v.isNaN()) "0%" else "${fmt(v)}%"
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(7 to "7 days", 30 to "30 days", 60 to "60 days").forEach { (d, l) -> FilterChip(selected = days == d, onClick = { days = d }, label = { Text(l) }) }
                }
            }
            error?.let { e -> item { Text(e, color = AjiriwaColors.Danger) } }
            val d = data ?: run { if (error == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }; return@LazyColumn }
            val sm = d.optJSONObject("summary") ?: JSONObject()
            item {
                val ok = sm.optBoolean("ok")
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(if (ok) AjiriwaColors.Success.copy(alpha = 0.10f) else AjiriwaColors.Warning.copy(alpha = 0.10f)).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (ok) "Levels match the records" else "Levels need a look", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary)
                    Text("${pct(sm.optDouble("negative_pct"))} of values were below zero (${sm.optInt("negative")} of ${sm.optInt("checked")} checked)",
                        fontSize = 13.sp, color = AjiriwaColors.TextSecondary)
                    Text("${sm.optInt("readings_went_back")} meter readings went back · ${sm.optInt("negative_now")} tanks below zero now · ${sm.optInt("drift")} off the records",
                        fontSize = 13.sp, color = AjiriwaColors.TextSecondary)
                    Button(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            runCatching { api.tallyFix(dryRun = true) }
                                .onSuccess { r -> plan = r.optJSONArray("changes").let { a -> if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) } } }
                                .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                            busy = false
                        }
                    }, modifier = Modifier.padding(top = 6.dp)) { Text(if (busy) "Checking…" else "Correct levels") }
                }
            }
            val items = d.optJSONArray("items").let { a -> if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) } }
            items(items, key = { it.optString("item_id") }) { it0 ->
                val u = it0.optString("unit", "L")
                val lv = it0.optJSONObject("levels") ?: JSONObject()
                val mv = it0.optJSONObject("movements") ?: JSONObject()
                val rd = it0.optJSONObject("readings") ?: JSONObject()
                val pr = it0.optJSONObject("periods") ?: JSONObject()
                val dy = it0.optJSONObject("days") ?: JSONObject()
                val negNow = (lv.optJSONArray("negative_now")?.length() ?: 0) > 0 || lv.optBoolean("negative_now")
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.Surface)
                    .border(1.dp, if (negNow) AjiriwaColors.Danger else AjiriwaColors.Border, RoundedCornerShape(12.dp)).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(it0.optString("name"), fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary)
                    @Composable fun line(k: String, v: String, warn: Boolean = false) = Row(Modifier.fillMaxWidth()) {
                        Text(k, fontSize = 12.sp, color = AjiriwaColors.TextMuted, modifier = Modifier.weight(1f))
                        Text(v, fontSize = 12.sp, color = if (warn) AjiriwaColors.Danger else AjiriwaColors.TextPrimary, fontWeight = if (warn) FontWeight.Bold else FontWeight.Normal)
                    }
                    fun capPct(k: String) = lv.optDouble(k).takeIf { !it.isNaN() }?.let { " (${fmt(it)}% full)" } ?: ""
                    line("Storage now", "${fmt(lv.optDouble("storage"))} $u${capPct("storage_pct")}", lv.optDouble("storage") < 0)
                    line("Ready now", "${fmt(lv.optDouble("ready"))} $u${capPct("ready_pct")}", lv.optDouble("ready") < 0)
                    if (lv.optBoolean("has_drift")) {
                        val dr = lv.optJSONObject("drift")
                        line("Records say", "${fmt(lv.optDouble("ledger_storage"))} + ${fmt(lv.optDouble("ledger_ready"))} $u (off by ${fmt(dr?.optDouble("storage") ?: 0.0)} / ${fmt(dr?.optDouble("ready") ?: 0.0)})", true)
                    }
                    line("Below zero", "${mv.optInt("negative")} of ${mv.optInt("count")} movements (${pct(mv.optDouble("negative_pct"))})" +
                        (mv.optDouble("deepest").takeIf { !it.isNaN() }?.let { " · deepest ${fmt(it)} $u" } ?: ""), mv.optInt("negative") > 0)
                    mv.optJSONObject("went_negative_by")?.let { w ->
                        val why = w.keys().asSequence().map { k -> "${typeLabel(k)} x${w.optInt(k)}" }.joinToString(", ")
                        if (why.isNotBlank()) line("Pushed below zero by", why)
                    }
                    line("Readings went back", "${rd.optInt("went_back")} of ${rd.optInt("count")} (${pct(rd.optDouble("went_back_pct"))})", rd.optInt("went_back") > 0)
                    line("Periods sold more than the meter", "${pr.optInt("negative_unaccounted")} of ${pr.optInt("count")} (${pct(pr.optDouble("negative_unaccounted_pct"))})", pr.optInt("negative_unaccounted") > 0)
                    val negDays = dy.optJSONArray("negative_sold_days")?.length() ?: dy.optInt("negative_sold_days")
                    line("Days with less than zero sold", "$negDays of ${dy.optInt("count")}", negDays > 0)
                    rd.optJSONArray("went_back_rows")?.let { a ->
                        (0 until minOf(a.length(), 3)).forEach { i -> a.optJSONObject(i)?.let { r ->
                            Text("Reading ${fmt(r.optDouble("reading"))} after ${fmt(r.optDouble("previous"))} · ${com.example.psbill.ui.components.Fmt.dateTime(r.optString("at"))}",
                                fontSize = 11.sp, color = AjiriwaColors.TextMuted)
                        } }
                    }
                    it0.optJSONArray("problems")?.let { a -> (0 until a.length()).forEach { i ->
                        Text("• " + a.optString(i), fontSize = 12.sp, color = AjiriwaColors.Warning)
                    } }
                }
            }
        }
        plan?.let { changes ->
            AlertDialog(
                onDismissRequest = { plan = null },
                containerColor = AjiriwaColors.Surface,
                title = { Text("Correct levels", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (changes.isEmpty()) Text("Nothing to correct: every level matches the records.", color = AjiriwaColors.TextSecondary)
                        else {
                            Text("These saved levels will change (meter readings are never changed):", fontSize = 13.sp, color = AjiriwaColors.TextSecondary)
                            changes.forEach { c ->
                                val why = if (c.optString("action") == "NEGATIVE_RESET") "below zero, set to 0 - count it" else "back to the records"
                                Text("${c.optString("item")} · ${c.optString("bucket")}: ${fmt(c.optDouble("from"))} → ${fmt(c.optDouble("to"))} ($why)",
                                    fontSize = 13.sp, color = AjiriwaColors.TextPrimary)
                            }
                        }
                    }
                },
                confirmButton = {
                    if (changes.isNotEmpty()) TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            runCatching { api.tallyFix(dryRun = false) }
                                .onSuccess { r ->
                                    Toast.makeText(context, "${r.optJSONArray("changes")?.length() ?: 0} levels corrected", Toast.LENGTH_LONG).show()
                                    plan = null; again++; onFixed()
                                }
                                .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                            busy = false
                        }
                    }) { Text("Correct ${changes.size}", fontWeight = FontWeight.Bold) }
                },
                dismissButton = { TextButton(onClick = { plan = null }) { Text(if (changes.isEmpty()) "Close" else "Cancel") } },
            )
        }
    }
}

private fun num(d: Double): String = if (d.isNaN()) "-" else if (d % 1.0 == 0.0) "%.0f".format(d) else d.toBigDecimal().stripTrailingZeros().toPlainString()

/** A litre BULK item (water): the tanks switch applies. Pure (tested). */
internal fun isWaterTank(item: JSONObject): Boolean =
    item.optString("kind") == "BULK" && (item.optString("category").equals("water", true) || item.optString("unit").equals("L", true))

/** What the Start fresh photo gave, in plain words (meter-read answer). Pure (tested). */
internal fun freshPhotoNote(r: JSONObject): String {
    if (r.has("error")) return when (r.optString("code")) {
        "NO_TOKENS", "PLAN_NEEDED" -> "The free AI checks are used up. Type the reading by hand, or buy AI checks below."
        "AI_UNAVAILABLE" -> "The photo could not be read now. Set the reading by hand."
        else -> r.optString("error").ifBlank { "The photo could not be read. Set the reading by hand." }
    }
    val v = r.optDouble("reading")
    if (v.isNaN()) return "The photo is kept, but the number could not be read. Set the reading by hand."
    val n = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
    return "The photo shows $n. Check it below and correct it if a digit is wrong; the photo is kept with the reading."
}

