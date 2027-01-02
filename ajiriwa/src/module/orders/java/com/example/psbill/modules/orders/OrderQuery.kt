package com.example.psbill.ui.screens

import com.example.psbill.ui.components.Fmt
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * What the order list asks the server for, and how one order reads on a row. Pure (OrderQueryTest).
 * Days are always the shop's day (Nairobi), never the phone's time zone: the server turns start_date / end_date
 * (both included) into Nairobi days, so "Today" here and "Today" on the server are the same day.
 */
internal data class Days(val from: String? = null, val to: String? = null)

/** "today" | "yesterday" | "week" | "month" -> its days, both ends sent; anything else = any day. */
internal fun presetDays(preset: String, today: String = Fmt.today()): Days = when (preset) {
    "today" -> Days(today, today)
    "yesterday" -> Fmt.shiftDay(today, -1).let { Days(it, it) }
    "week" -> Days(Fmt.shiftDay(today, -6), today)
    "month" -> Days(Fmt.shiftDay(today, -29), today)
    else -> Days()
}

private fun utcDay() = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC"); isLenient = false }

/**
 * The calendar (Material DatePicker) works in UTC midnights. Read in the phone's zone a chosen day opened on the day
 * before (Nairobi midnight = 21:00 UTC yesterday), and OK then saved yesterday.
 */
internal fun pickerMillis(day: String?): Long? = day?.let { runCatching { utcDay().parse(it)?.time }.getOrNull() }
internal fun pickedDay(ms: Long): String = utcDay().format(Date(ms))

/** Statuses of an order that is not finished yet. */
internal const val OPEN_STATUSES = "PENDING,PROCESSING,PAYMENT_RECEIVED,ON_MY_WAY,DELIVERED AWAITING PAYMENTS"

internal fun ordersPath(page: Int, perPage: Int, status: String = "", days: Days = Days(), search: String = ""): String = buildString {
    fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
    append("/api/v1/shop/orders?page=$page&per_page=$perPage&tz=Africa/Nairobi")
    if (status.isNotBlank()) append("&status=${enc(status)}")
    val (a, b) = if (days.from != null && days.to != null && days.from > days.to) days.to to days.from else days.from to days.to
    if (a != null) append("&start_date=$a")
    if (b != null) append("&end_date=$b")
    val q = search.trim()
    // the server matches a whole order id only (25 letters + digits); everything else is a customer name
    if (q.length >= 20 && q.none { it.isWhitespace() } && q.any { it.isDigit() }) append("&order_id=${enc(q)}")
    else if (q.isNotBlank()) append("&name=${enc(q)}")
}

/** An order list answer -> its orders. */
internal fun ordersOf(root: JSONObject): List<JSONObject> =
    (root.optJSONArray("orders") ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }

private fun JSONObject.text(k: String): String = optString(k).trim().takeIf { it != "null" }.orEmpty()

internal fun orderItems(o: JSONObject): JSONArray? = (o.optJSONArray("item") ?: o.optJSONArray("items"))?.takeIf { it.length() > 0 }
internal fun noProducts(o: JSONObject): Boolean = orderItems(o) == null

/** Order lines -> "2 x 20L refill" (a bundle once, by its own name). */
internal fun orderLines(items: JSONArray?): List<String> {
    if (items == null) return emptyList()
    val seen = mutableSetOf<String>()
    return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.mapNotNull { l ->
        val bundle = l.text("bundle_name")
        if (bundle.isNotEmpty()) {
            if (!seen.add(l.text("bundle_id") + "|" + l.text("bundle_line"))) return@mapNotNull null
            return@mapNotNull "${l.optInt("bundle_qty", 1)} × $bundle"
        }
        val name = l.text("product_name").ifEmpty { l.text("name") }.ifEmpty { "Product" }
        val q = l.optDouble("quantity", 1.0).takeIf { !it.isNaN() } ?: 1.0
        "${if (q % 1 == 0.0) q.toInt().toString() else q.toString()} × $name"
    }
}

internal fun orderAmount(o: JSONObject): Double =
    o.text("amount").ifEmpty { o.text("total_amount") }.replace(",", "").toDoubleOrNull() ?: 0.0

internal fun orderCustomer(o: JSONObject): String = o.text("whatsapp_name").ifEmpty { o.text("user_phone") }.ifEmpty { "Customer" }

private val CANCELLED_ORDER = setOf("CANCELLED", "CANCELED", "FAILED", "REJECTED")

/** What the order itself proves about the money -> text and "is it paid"; null when it says nothing. */
internal fun paidState(o: JSONObject): Pair<String, Boolean>? {
    val status = o.text("status").uppercase()
    if (status in CANCELLED_ORDER) return null
    val meta = o.optJSONObject("order_metadata")
    val paid = meta?.optDouble("paid_total", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
    val owed = orderBalance(o)
    if (paid > 0 && owed > 0) return "${Fmt.kes(owed)} still to pay" to false
    if (autoMpesaCode(o) != null) return "Paid M-Pesa" to true
    val tx = o.text("transactionId")
    if (paid > 0 || tx.startsWith("CASH-") || status == "PAID") return when (o.text("payment_method").uppercase()) {
        "MPESA" -> "Paid M-Pesa"; "BANK" -> "Paid bank"; "CARD" -> "Paid card"; "CASH" -> "Paid cash"; else -> "Paid"
    } to true
    if (status == "DELIVERED" || status == "COMPLETED") return null      // older orders carry no proof either way
    if (tx.isNotEmpty()) return "Ref $tx" to true
    return "Not paid" to false
}

/** "Today 14:05" / "Yesterday 09:10" / "12 Dec, 08:00" (Nairobi; the server's times are UTC). */
internal fun orderTime(iso: String?, today: String = Fmt.today()): String {
    val clean = iso?.takeIf { it.isNotBlank() && it != "null" } ?: return ""
    return when (Fmt.dayIso(clean)) {
        null -> ""
        today -> "Today ${Fmt.clock(clean)}"
        Fmt.shiftDay(today, -1) -> "Yesterday ${Fmt.clock(clean)}"
        else -> Fmt.dateTime(clean)
    }
}

internal fun orderCreated(o: JSONObject): String = o.text("createdAt").ifEmpty { o.text("created_at") }

/** Plain words for a failed call: nobody at the counter knows what "Unable to resolve host" is. */
internal fun netProblem(message: String?, code: Int = 0): String = when {
    code == 0 -> "No internet connection"
    code == 401 -> "You were signed out. Sign in again."
    code >= 500 -> "The server had a problem. Try again in a minute."
    else -> message?.ifBlank { null } ?: "Failed (HTTP $code)"
}

// ── To finish ───────────────────────────────────────────────────────────────

/** The server asks about an open order after this many hours (meter_periods.OPEN_AFTER_HOURS). */
internal const val OLD_AFTER_HOURS = 12

/** Open orders -> (money without products, with products but open too long). Only PENDING / PROCESSING take products. */
internal fun toFinish(orders: List<JSONObject>, now: Long = System.currentTimeMillis()): Pair<List<JSONObject>, List<JSONObject>> {
    val need = orders.filter { noProducts(it) && it.text("status").uppercase().ifEmpty { "PENDING" } in setOf("PENDING", "PROCESSING") }
    val open = OPEN_STATUSES.split(",")
    return need to orders.filter { it.text("status").uppercase() in open && !noProducts(it) && olderThan(it, OLD_AFTER_HOURS, now) }
}

internal fun olderThan(o: JSONObject, hours: Int, now: Long = System.currentTimeMillis()): Boolean =
    Fmt.millis(orderCreated(o))?.let { now - it >= hours * 3_600_000L } ?: false

/** One guess from predicted-items. */
internal data class Guess(val label: String, val lines: List<Pair<String, Int>>, val text: String, val total: Double)

internal fun guessesOf(body: JSONObject?): List<Guess> {
    val a = body?.optJSONArray("candidates") ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { c ->
        val ls = c.optJSONArray("lines") ?: return@mapNotNull null
        val lines = (0 until ls.length()).mapNotNull { ls.optJSONObject(it) }
            .mapNotNull { l -> l.text("product_id").ifEmpty { null }?.let { it to l.optInt("quantity", 1).coerceAtLeast(1) } }
        if (lines.isEmpty()) null else Guess(c.text("label").ifEmpty { "Guess" }, lines, orderLines(ls).joinToString(", "),
            c.optDouble("total", 0.0).takeIf { !it.isNaN() } ?: 0.0)
    }
}

/** Saved with one tap only when it costs exactly what was paid: saving products sets the order's amount to their total. */
internal fun Guess.fits(paid: Double): Boolean = paid > 0 && Math.abs(total - paid) < 0.5
