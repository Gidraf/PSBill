package com.example.psbill.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject

/**
 * The two location questions (server: app/services/location_prompts.py), asked only on the attendant (business)
 * phone that maps places - never in the owner app, which has no location:
 *  - "Are you back at the shop?" after the phone rested near the shop: yes marks the shop's spot.
 *  - "You stopped here for 6 min. Was it for Jane?" after a delivery stop: confirming marks that customer's house.
 * Asked by the heartbeat every few minutes (GET /branches/<pid>/prompts with the last fix); a new question pops a
 * notification and shows a sheet in the app. Every text says we use the answer to learn; "Not now" is always there.
 */
object LocationQuestions {
    private const val CHANNEL = "location_questions"
    private const val EVERY_MS = 3 * 60_000L
    @Volatile private var lastPoll = 0L
    private val asked = HashSet<String>()

    fun enabledHere(context: Context): Boolean = !AppVariant.isOwner && Branches.buildHasLocation(context)

    fun key(q: JSONObject): String = q.optString("kind") + "|" + q.optString("arrived") + "|" +
        (if (q.optString("kind") == "shop") (System.currentTimeMillis() / (6 * 3600_000L)).toString() else "")

    /** Called from the heartbeat (background thread). Returns the open questions (empty when none / off). */
    fun poll(context: Context, force: Boolean = false): List<JSONObject>? {
        if (!enabledHere(context) || !DeviceIdentity.signedIn(context)) return emptyList()
        val now = System.currentTimeMillis()
        if (!force && now - lastPoll < EVERY_MS) return null      // null = keep what we have
        lastPoll = now
        val pid = DeviceIdentity.partnerId(context)
        val fix = LocationOutbox.last(context)
        val q = if (fix != null && fix.has("lat")) "?lat=${fix.optDouble("lat")}&lng=${fix.optDouble("lng")}" else ""
        val r = runCatching { PhoneApi.request(context, "/api/v1/branches/$pid/prompts$q") }.getOrNull() ?: return null
        val a = r.optJSONArray("items") ?: r.optJSONArray("prompts") ?: return emptyList()
        val items = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        items.firstOrNull { synchronized(asked) { asked.add(key(it)) } }?.let { runCatching { notify(context, it) } }
        return items
    }

    /** POST the answer; returns the server's thank-you text. Blocking - call off the main thread. */
    fun answer(context: Context, q: JSONObject, answer: String, customerId: String? = null, orderId: String? = null): String {
        val pid = DeviceIdentity.partnerId(context)
        val body = JSONObject().put("kind", q.optString("kind")).put("answer", answer)
        val fix = LocationOutbox.last(context)
        val lat = if (q.has("lat")) q.optDouble("lat") else fix?.optDouble("lat")
        val lng = if (q.has("lng")) q.optDouble("lng") else fix?.optDouble("lng")
        if (lat != null && !lat.isNaN()) body.put("lat", lat)
        if (lng != null && !lng.isNaN()) body.put("lng", lng)
        if (q.optString("kind") == "stop") {
            body.put("arrived", q.optString("arrived")).put("left", q.optString("left"))
            q.optJSONObject("suggestion")?.optString("customer_id")?.takeIf { it.isNotBlank() }
                ?.let { body.put("suggested_customer_id", it) }
        }
        customerId?.let { body.put("customer_id", it) }
        orderId?.takeIf { it.isNotBlank() && it != "null" }?.let { body.put("order_id", it) }
        val r = PhoneApi.request(context, "/api/v1/branches/$pid/prompts/answer", body)
        DeviceAgent.dropPrompt(q)
        return r.optString("message").ifBlank { "Thanks." }
    }

    /** Customers of this business by name, house or number (for "Which customer was it?"). */
    fun search(context: Context, text: String): List<JSONObject> {
        val pid = DeviceIdentity.partnerId(context)
        val q = java.net.URLEncoder.encode(text.trim(), "UTF-8")
        val r = runCatching { PhoneApi.request(context, "/api/v1/branches/$pid/prompts/customers?q=$q") }.getOrNull() ?: return emptyList()
        val a = r.optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    private fun notify(context: Context, q: JSONObject) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Location questions", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Back at the shop? Which customer was that stop? Your answers teach the app where places are."
                })
            }
        }
        val open = Intent().setClassName(context.packageName, "com.example.psbill.MainActivity")
            .putExtra("location_question", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(context, 7301, open,
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
        val title = if (q.optString("kind") == "shop") "Back at the shop?" else "Who was that stop?"
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle(title)
            .setContentText(q.optString("text"))
            .setStyle(NotificationCompat.BigTextStyle().bigText(q.optString("text")))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(7301, n) }
    }
}
