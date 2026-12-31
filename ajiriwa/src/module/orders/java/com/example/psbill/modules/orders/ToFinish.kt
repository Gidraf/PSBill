package com.example.psbill.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.core.ApiCache
import com.example.psbill.core.Branches
import com.example.psbill.core.ModuleContext
import com.example.psbill.ui.components.AppCard
import com.example.psbill.ui.components.Banner
import com.example.psbill.ui.components.ErrorState
import com.example.psbill.ui.components.Fmt
import com.example.psbill.ui.components.RefreshBox
import com.example.psbill.ui.components.SectionHeader
import com.example.psbill.ui.components.Tone
import com.example.psbill.ui.theme.AjiriwaColors
import org.json.JSONArray
import org.json.JSONObject

private const val PAGE = 200
private const val MAX_PAGES = 5

/**
 * Orders waiting for the attendant: payments the system turned into orders without products (each with the server's
 * guess of the products, saved with one tap when it costs exactly what was paid) and orders left open for over
 * [OLD_AFTER_HOURS] hours. Saving products never tells the customer; Delivered sends the thank-you SMS, so an old order
 * asks first.
 */
@Composable
fun ToFinishScreen(ctx: ModuleContext) {
    val context = LocalContext.current
    val app = context.applicationContext
    val base = ctx.baseUrl
    val path = { page: Int -> ordersPath(page, PAGE, OPEN_STATUSES) }
    val cacheKey = "finish|${ctx.partnerId}|${Branches.current}"
    val had = remember(cacheKey) { ApiCache.read(app, cacheKey) }
    var orders by remember(cacheKey) { mutableStateOf(had?.first?.let(::ordersOf)) }
    var at by remember(cacheKey) { mutableStateOf(had?.second) }
    var loading by remember { mutableStateOf(true) }
    var pulled by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var missed by remember { mutableStateOf(false) }             // more open orders than MAX_PAGES holds
    var guesses by remember { mutableStateOf<Map<String, List<Guess>>>(emptyMap()) }
    var busy by remember { mutableStateOf(setOf<String>()) }
    var problems by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var choose by remember { mutableStateOf<String?>(null) }
    var manage by remember { mutableStateOf<Pair<JSONObject, Int>?>(null) }
    var confirm by remember { mutableStateOf<Pair<JSONObject, () -> Unit>?>(null) }
    var run by remember { mutableIntStateOf(0) }

    fun load() {
        val mine = ++run
        loading = true
        fun page(n: Int, got: List<JSONObject>) {
            orderCall(base, ctx.headers(), path(n), "GET", null) { ok, text, code ->
                if (mine != run) return@orderCall
                val root = if (ok) runCatching { JSONObject(text) }.getOrNull() else null
                if (root == null) { loading = false; pulled = false; error = netProblem(orderErrorText(text, code), code); return@orderCall }
                val all = (got + ordersOf(root)).distinctBy { it.optString("id") }
                val pages = root.optInt("pages", 1)
                if (n < pages && n < MAX_PAGES) { page(n + 1, all); return@orderCall }
                orders = all; missed = pages > MAX_PAGES; loading = false; pulled = false; error = null; at = System.currentTimeMillis()
                val kept = JSONObject().put("orders", JSONArray().apply { all.forEach { put(it) } })
                ApiCache.write(app, cacheKey, kept.toString(), kept)
            }
        }
        page(1, emptyList())
    }
    LaunchedEffect(cacheKey) { load() }

    fun work(id: String, on: Boolean) { busy = if (on) busy + id else busy - id }
    fun fail(id: String, text: String, code: Int) { problems = problems + (id to netProblem(orderErrorText(text, code), code)) }
    fun deliver(o: JSONObject) {
        val id = o.optString("id")
        val go = {
            work(id, true); problems = problems - id
            orderCall(base, ctx.headers(), "/api/v1/shop/orders/$id/status", "PATCH", JSONObject().put("status", "DELIVERED")) { ok, text, code ->
                work(id, false)
                when {
                    ok -> { orders = orders?.filter { it.optString("id") != id }; Toast.makeText(context, "Delivered", Toast.LENGTH_SHORT).show(); load() }
                    isNeedsProducts(code, text) -> choose = id
                    else -> fail(id, text, code)
                }
            }
        }
        // the SMS says "thank you" for something bought long ago: let the attendant decide
        if (olderThan(o, OLD_AFTER_HOURS) && hasRealCustomer(o.optString("user_phone"))) confirm = o to go else go()
    }
    fun saveProducts(o: JSONObject, g: Guess) {
        val id = o.optString("id")
        work(id, true); problems = problems - id
        val items = JSONArray().apply { g.lines.forEach { (p, q) -> put(JSONObject().put("product_id", p).put("quantity", q)) } }
        orderCall(base, ctx.headers(), "/api/v1/shop/orders/$id/items", "PUT",
            JSONObject().put("items", items).put("reason", "Products added after payment")) { ok, text, code ->
            work(id, false)
            if (!ok) { fail(id, text, code); return@orderCall }
            Toast.makeText(context, "Products saved", Toast.LENGTH_SHORT).show()
            load()
        }
    }

    val (need, close) = remember(orders) { toFinish(orders.orEmpty()) }
    RefreshBox(loading && pulled, { pulled = true; load() }, Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (orders == null) {
                item { if (error != null) ErrorState(error!!) { load() } else LinearProgressIndicator(Modifier.fillMaxWidth()) }
                return@LazyColumn
            }
            error?.let { e -> item(key = "offline") { Banner(e, "This list is from ${at?.let { Fmt.agoMillis(it) } ?: "before"}.", Tone.Warn, "Retry") { load() } } }
            if (need.isEmpty() && close.isEmpty()) item(key = "done") {
                Banner("Nothing to finish", "Every order has its products and none is left open.", Tone.Good)
            }
            if (need.isNotEmpty()) item(key = "h1") {
                SectionHeader("What did they take? (${need.size}${if (missed) "+" else ""})", subtitle = "Money came in, the products are missing. Saving sends no SMS.")
            }
            items(need, key = { "n" + it.optString("id") }) { o ->
                val id = o.optString("id")
                LaunchedEffect(id) {   // only rows on the screen ask for their guess
                    if (id !in guesses) orderCall(base, ctx.headers(), "/api/v1/shop/orders/$id/predicted-items", "GET", null) { ok, text, _ ->
                        if (ok) guesses = guesses + (id to guessesOf(runCatching { JSONObject(text) }.getOrNull()))
                    }
                }
                NeedRow(o, guesses[id], id in busy, problems[id], onSave = { saveProducts(o, it) }, onChoose = { choose = id })
            }
            if (close.isNotEmpty()) item(key = "h2") {
                SectionHeader("Still open (${close.size}${if (missed) "+" else ""})", subtitle = "Open for more than $OLD_AFTER_HOURS hours. Were they delivered?")
            }
            items(close, key = { "o" + it.optString("id") }) { o ->
                val id = o.optString("id")
                AppCard(padding = 12.dp) {
                    Head(o)
                    Text(orderLines(orderItems(o)).joinToString(", "), color = AjiriwaColors.TextPrimary, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    problems[id]?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 13.sp) }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val unpaid = o.optString("status").uppercase() == "DELIVERED AWAITING PAYMENTS"
                        Button(enabled = id !in busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            onClick = { if (unpaid) manage = o to 1 else deliver(o) }) { Text(if (unpaid) "Mark as paid" else "Delivered") }
                        OutlinedButton(enabled = id !in busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            onClick = { manage = o to if (unpaid) 0 else 3 }) { Text(if (unpaid) "Open" else "Cancel order") }
                    }
                }
            }
            if (missed) item(key = "missed") { Text("Only the newest ${PAGE * MAX_PAGES} are shown. Finish some and the rest appear.", color = AjiriwaColors.TextSecondary, fontSize = 13.sp) }
        }
    }

    choose?.let { id ->
        OrderProductsDialog(base, { ctx.headers() }, id, "completed", onClose = { choose = null }, onSaved = { next ->
            choose = null
            val o = orders?.firstOrNull { it.optString("id") == id } ?: JSONObject().put("id", id)
            when (next) { "delivered" -> deliver(o); "paid" -> manage = o to 1 }
            load()
        })
    }
    manage?.let { (o, tab) -> OrderManageDialog(base, { ctx.headers() }, o, onClose = { manage = null }, onChanged = { load() }, startTab = tab) }
    confirm?.let { (o, go) ->
        AlertDialog(
            onDismissRequest = { confirm = null }, containerColor = AjiriwaColors.Surface,
            title = { Text("Mark delivered now?") },
            text = { Text("This order is from ${orderTime(orderCreated(o))}. ${orderCustomer(o)} may get a thank-you SMS now.") },
            confirmButton = { Button(onClick = { confirm = null; go() }) { Text("Mark delivered") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Not now") } },
        )
    }
}

@Composable
private fun Head(o: JSONObject) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(orderCustomer(o), Modifier.weight(1f), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(8.dp))
        Text(Fmt.kes(orderAmount(o)), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
    MoneyLine(o)
}

@Composable
private fun NeedRow(o: JSONObject, guesses: List<Guess>?, busy: Boolean, problem: String?, onSave: (Guess) -> Unit, onChoose: () -> Unit) {
    val fit = guesses?.firstOrNull { it.fits(orderAmount(o)) }
    AppCard(padding = 12.dp) {
        Head(o)
        Spacer(Modifier.height(6.dp))
        Text(when {
            guesses == null -> "Looking for what they usually take..."
            fit != null -> "Probably ${fit.text}"
            else -> "No guess fits this amount"
        }, color = if (fit != null) AjiriwaColors.TextPrimary else AjiriwaColors.TextSecondary, fontSize = 15.sp,
            fontWeight = if (fit != null) FontWeight.SemiBold else FontWeight.Normal)
        problem?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 13.sp) }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (fit != null) Button(enabled = !busy, onClick = { onSave(fit) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text(if (busy) "Saving..." else "Yes, save")
            }
            OutlinedButton(enabled = !busy, onClick = onChoose, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text(if (fit != null) "Something else" else "Choose products")
            }
        }
    }
}
