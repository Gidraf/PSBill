package com.example.psbill.ui.screens

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import okhttp3.Headers
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/*
 * The attendant's "On my way" (server: app/services/order_on_way.py). One tap: the order goes ON_MY_WAY and the
 * customer gets ONE SMS from the shop phone with who is coming, the ETA and a link showing this phone on a map.
 * A second tap sends nothing, so the button turns into "Sent 10:42".
 */

private val CLOSED = setOf("DELIVERED", "COMPLETED", "DELIVERED AWAITING PAYMENTS", "CANCELLED", "CANCELED", "FAILED", "REJECTED")

/** Can the button be used on an order in this status? */
internal fun omwOpen(status: String?): Boolean = (status ?: "").trim().uppercase() !in CLOSED

/** A walk-in sale (paid and taken at the shop, server order_kinds.is_walk_in): never delivered, no "On my way". */
internal fun isWalkIn(order: JSONObject): Boolean {
    val meta = order.optJSONObject("order_metadata") ?: order.optJSONObject("metadata")
    return meta?.optBoolean("walk_in", false) == true || order.optBoolean("walk_in", false)
}

/** Show the button for this order: open (or already sent) and not a walk-in. */
internal fun omwShow(order: JSONObject, sentAt: String?): Boolean =
    !isWalkIn(order) && (omwOpen(order.optString("status")) || sentAt != null)

/** When On my way was sent for this order (ISO, UTC), from the order JSON or a My deliveries row. */
internal fun omwSentAt(order: JSONObject): String? {
    fun clean(s: String?) = s?.takeIf { it.isNotBlank() && it != "null" }
    val meta = order.optJSONObject("order_metadata") ?: order.optJSONObject("metadata")
    return clean(meta?.optJSONObject("on_my_way")?.optString("at")) ?: clean(order.optString("on_my_way_at"))
}

/** "2026-12-01T07:42:10.123+00:00" -> "10:42" (Nairobi). java.util on purpose: the app runs from Android 5. */
internal fun omwClock(iso: String): String = runCatching {
    val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    SimpleDateFormat("HH:mm", Locale.ENGLISH).apply { timeZone = TimeZone.getTimeZone("Africa/Nairobi") }
        .format(utc.parse(iso.take(19))!!)
}.getOrDefault("")

/** POST the button, then keep this phone's GPS going for the tracking page. `done` runs on the main thread. */
internal fun sendOnMyWay(
    context: Context, base: String, headers: Headers, partnerId: String, orderId: String,
    done: (ok: Boolean, sentAt: String?, message: String) -> Unit,
) {
    if (partnerId.isBlank()) { done(false, null, "Business not known - sign out and in again"); return }
    orderCall(base, headers, "/api/v1/orders/$partnerId/$orderId/on-my-way", "POST", JSONObject()) { ok, text, code ->
        if (!ok) {
            done(false, null, orderErrorText(text, code))
        } else {
            val j = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
            startTracking(context, orderId)
            val at = j.optString("at").takeIf { it.isNotBlank() && it != "null" }
            done(true, at, j.optString("message").ifBlank { "On my way - the customer got an SMS with the tracking link" })
        }
    }
}

/** The tracking page shows this phone: start the GPS service (its delivery-session start sends no second SMS). */
private fun startTracking(context: Context, orderId: String) {
    val granted = listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    if (!granted) return
    runCatching {
        val intent = Intent(context, com.example.psbill.DeliveryTrackingService::class.java).apply {
            action = com.example.psbill.DeliveryTrackingService.ACTION_START_DELIVERY
            putExtra("order_id", orderId)
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) context.startForegroundService(intent)
        else context.startService(intent)
    }
}

@Composable
internal fun OnMyWayButton(sentAt: String?, busy: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val sent = sentAt != null
    Button(
        onClick = onClick,
        enabled = !sent && !busy,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0288D1), contentColor = Color.White),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
        else Text(if (sent) "Sent ${omwClock(sentAt!!)}" else "On my way", fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}
