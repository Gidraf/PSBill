package com.example.psbill.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import java.util.Locale
import java.util.TimeZone

/*
 * Customer feedback (server: app/services/customer_feedback.py, /api/v1/feedback/<pid>): ratings from the /f/ link in
 * the delivered SMS, SMS / WhatsApp replies after a delivery, and feedback typed by staff. The server scopes it:
 * owners see everything, attendants only the feedback on their own deliveries. Lives in core so the Orders and
 * Customers modules can both show a rating.
 */

private val JSON_MT = "application/json; charset=utf-8".toMediaType()
private val main = Handler(Looper.getMainLooper())

private fun call(base: String, headers: Headers, path: String, body: JSONObject?, done: (Boolean, JSONObject, String) -> Unit) {
    val b = Request.Builder().url("$base$path").headers(headers)
    if (body == null) b.get() else b.post(body.toString().toRequestBody(JSON_MT))
    com.example.psbill.core.ActivityLog.client.newCall(b.build()).enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { main.post { done(false, JSONObject(), "No connection") } }
        override fun onResponse(call: Call, response: Response) {
            val text = response.body?.string().orEmpty()
            val ok = response.isSuccessful
            val code = response.code
            response.close()
            val j = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
            main.post { done(ok, j, if (ok) "" else j.optString("error").ifBlank { "Could not load ($code)" }) }
        }
    })
}

private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
private fun JSONObject.s(k: String): String = if (isNull(k)) "" else optString(k, "")

/** "2026-12-01T07:42:10+00:00" -> "1 Dec 10:42" (Nairobi). java.util: the app runs from Android 5. */
internal fun feedbackWhen(iso: String): String = runCatching {
    val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    SimpleDateFormat("d MMM HH:mm", Locale.ENGLISH).apply { timeZone = TimeZone.getTimeZone("Africa/Nairobi") }
        .format(utc.parse(iso.take(19))!!)
}.getOrDefault("")

internal fun stars(rating: Int): String = "★".repeat(rating.coerceIn(0, 5)) + "☆".repeat(5 - rating.coerceIn(0, 5))

private val SOURCE = mapOf("link" to "Rating link", "sms" to "SMS reply", "whatsapp" to "WhatsApp", "staff" to "Typed by staff")
private val TOPIC = mapOf("quality" to "Water quality", "late" to "Late", "quantity" to "Quantity",
    "container" to "Bottle", "service" to "Service")

private fun toneOf(f: JSONObject): Color = when {
    f.optBoolean("bad") -> AjiriwaColors.Danger
    f.s("sentiment") == "positive" -> AjiriwaColors.Success
    else -> AjiriwaColors.TextSecondary
}

/** The Feedback tab: summary + list, "To handle" first; tap Handled after calling the customer back. */
@Composable
fun FeedbackScreen(base: String, headers: () -> Headers, partnerId: String, modifier: Modifier = Modifier) {
    var state by remember { mutableStateOf("open") }   // open | "" (all)
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var handling by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(partnerId, state, reload) {
        if (partnerId.isBlank()) return@LaunchedEffect
        loading = true
        call(base, headers(), "/api/v1/feedback/$partnerId?days=90" + (if (state.isNotBlank()) "&state=$state" else ""), null) { ok, j, err ->
            loading = false
            if (ok) { data = j; error = null } else error = err
        }
    }
    val items = data?.optJSONArray("items").objects()
    val sum = data?.optJSONObject("summary")
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (data?.s("scope") == "own") "Feedback on your deliveries" else "Customer feedback",
                    fontWeight = FontWeight.Bold, fontSize = 16.sp, color = AjiriwaColors.TextPrimary, modifier = Modifier.weight(1f))
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }
        sum?.let { s ->
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val avg = if (s.isNull("avg_rating")) null else s.optDouble("avg_rating")
                    Box2("Average (90 days)", avg?.let { "%.1f ★".format(it) } ?: "-", Modifier.weight(1f))
                    Box2("Rated", s.optInt("rated").toString(), Modifier.weight(1f))
                    Box2("To handle", s.optInt("open").toString(), Modifier.weight(1f), warn = s.optInt("open") > 0)
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = state == "open", onClick = { state = "open" }, label = { Text("To handle") })
                FilterChip(selected = state == "", onClick = { state = "" }, label = { Text("All") })
            }
        }
        error?.let { item { Text(it, color = AjiriwaColors.Danger) } }
        if (data != null && items.isEmpty()) item {
            Text(if (state == "open") "Nothing to handle. Bad ratings and complaints show here." else "No feedback yet.",
                color = AjiriwaColors.TextSecondary)
        }
        items(items, key = { it.s("id") }) { f -> FeedbackCard(f, onHandle = { handling = f }) }
    }
    handling?.let { f ->
        HandleDialog(f, onClose = { handling = null }) { note, undo, done ->
            call(base, headers(), "/api/v1/feedback/$partnerId/${f.s("id")}/handled",
                JSONObject().put("note", note).put("undo", undo)) { ok, _, err ->
                done(if (ok) null else err)
                if (ok) { handling = null; reload++ }
            }
        }
    }
}

@Composable
private fun Box2(label: String, value: String, modifier: Modifier = Modifier, warn: Boolean = false) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.Surface).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, fontSize = 11.sp, color = AjiriwaColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = if (warn) AjiriwaColors.Warning else AjiriwaColors.TextPrimary)
    }
}

@Composable
private fun FeedbackCard(f: JSONObject, onHandle: (() -> Unit)?) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.Surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(f.s("customer_name").ifBlank { "Customer" }, fontWeight = FontWeight.SemiBold, color = AjiriwaColors.TextPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (!f.isNull("rating")) Text(stars(f.optInt("rating")), color = Color(0xFFF5A623), fontSize = 14.sp)
        }
        val text = f.s("text")
        if (text.isNotBlank()) Text(text, color = toneOf(f), fontSize = 14.sp)
        val topics = f.optJSONArray("topics").let { a -> if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) } }
        val meta = listOfNotNull(
            feedbackWhen(f.s("created_at")).ifBlank { null },
            SOURCE[f.s("source")],
            f.s("order_no").ifBlank { null }?.let { "Order #$it" },
            f.s("staff_name").ifBlank { null }?.let { "by $it" },
        ) + topics.mapNotNull { TOPIC[it] }
        Text(meta.joinToString(" · "), fontSize = 12.sp, color = AjiriwaColors.TextMuted)
        if (f.optBoolean("handled")) {
            Text("Handled" + f.s("handled_by_name").ifBlank { null }?.let { " by $it" }.orEmpty()
                + f.s("handled_note").ifBlank { null }?.let { ": $it" }.orEmpty(), fontSize = 12.sp, color = AjiriwaColors.Success)
        }
        if (onHandle != null && (f.optBoolean("bad") || f.optBoolean("handled"))) {
            TextButton(onClick = onHandle, contentPadding = PaddingValues(0.dp)) {
                Text(if (f.optBoolean("handled")) "Undo handled" else "Mark handled")
            }
        }
    }
}

@Composable
private fun HandleDialog(f: JSONObject, onClose: () -> Unit, save: (String, Boolean, (String?) -> Unit) -> Unit) {
    val undo = f.optBoolean("handled")
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = AjiriwaColors.Surface,
        title = { Text(if (undo) "Undo handled?" else "Mark handled", color = AjiriwaColors.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!undo) {
                    Text("Call the customer back first. What did you do?", color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                    OutlinedTextField(value = note, onValueChange = { note = it.take(300) }, label = { Text("Note (optional)") },
                        modifier = Modifier.fillMaxWidth())
                }
                err?.let { Text(it, color = AjiriwaColors.Danger, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                save(note.trim(), undo) { e -> busy = false; err = e }
            }) { Text(if (undo) "Undo" else "Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close", color = AjiriwaColors.TextSecondary) } },
    )
}

/**
 * The rating of one order or one customer (order dialog, customer page): average + the latest few.
 * `orderId` or `customerId`; nothing is drawn when there is no feedback.
 */
@Composable
fun FeedbackRating(base: String, headers: () -> Headers, partnerId: String, orderId: String? = null, customerId: String? = null) {
    var data by remember { mutableStateOf<JSONObject?>(null) }
    val path = when {
        partnerId.isBlank() -> null
        !orderId.isNullOrBlank() -> "/api/v1/feedback/$partnerId/orders/$orderId"
        !customerId.isNullOrBlank() -> "/api/v1/feedback/$partnerId/customers/$customerId"
        else -> null
    }
    LaunchedEffect(path) {
        if (path != null) call(base, headers(), path, null) { ok, j, _ -> if (ok) data = j }
    }
    val d = data ?: return
    val items = d.optJSONArray("items").objects()
    if (items.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AjiriwaColors.SurfaceAlt).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val avg = if (d.isNull("avg_rating")) null else d.optDouble("avg_rating")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Customer feedback", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = AjiriwaColors.TextPrimary,
                modifier = Modifier.weight(1f))
            if (avg != null) Text("%.1f ★".format(avg) + if (d.optInt("rated") > 1) " (${d.optInt("rated")})" else "",
                color = Color(0xFFF5A623), fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
        if (d.optInt("open") > 0) Text("${d.optInt("open")} to handle - see Orders > Feedback", color = AjiriwaColors.Warning, fontSize = 12.sp)
        items.take(3).forEach { FeedbackCard(it, onHandle = null) }
    }
}
