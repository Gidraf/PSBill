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
 * Attendant alerts from the server (buy SMS bundle, read the meter, pump water,
 * restock…) shown as phone notifications. A server repeat (times_notified went up)
 * notifies again; resolved alerts are cleared.
 */
object StaffAlertNotifier {
    const val CHANNEL = "attendant_alerts"
    const val EXTRA_OPEN = "open_screen"
    private const val SEEN = "alerts_seen"

    /** Which app screen fixes this alert. */
    fun screenFor(kind: String?): String = when (kind) {
        "SMS_UNSENT" -> "sms"
        "EQUIPMENT_SERVICE" -> "equipment"
        "VALUE_PLAN_DELIVER", "BAD_FEEDBACK", "OPEN_WATER_ORDERS" -> "orders"
        "VALUE_APPROVE", "VALUE_REPLY", "VALUE_REWARD", "VALUE_PLAN_SIGNED", "SAVE_CONTACTS" -> "customers"
        "WATER_FILTER_DUE", "WATER_BALANCE", "DAILY_METER", "METER_READING_NEEDED" -> "stock"
        else -> if (kind?.startsWith("WA_") == true) "inbox" else "stock"
    }

    private fun channel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Attendant alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Things to do now: buy SMS bundle, read the meter, pump water, restock"
            })
        }
    }

    fun onAlerts(context: Context, alerts: List<JSONObject>) {
        val prefs = DeviceIdentity.prefs(context)
        val seen = runCatching { JSONObject(prefs.getString(SEEN, "{}") ?: "{}") }.getOrElse { JSONObject() }
        val now = JSONObject()
        val nmc = NotificationManagerCompat.from(context)
        channel(context)
        for (a in alerts) {
            val id = a.optString("id")
            if (id.isBlank()) continue
            val times = a.optInt("times_notified", 1)
            now.put(id, times)
            if (seen.has(id) && seen.optInt(id) >= times) continue
            // explicit + CLEAR_TOP|SINGLE_TOP: a running app gets onNewIntent (the launcher intent only brought the
            // task to the front and dropped the extra, so taps never opened the screen)
            val open: Intent? = Intent().setClassName(context.packageName, "com.example.psbill.MainActivity")
                .putExtra(EXTRA_OPEN, screenFor(a.optString("kind")))
                .putExtra("open_meter", a.optString("kind") in setOf("DAILY_METER", "METER_READING", "METER_READING_NEEDED"))
                .putExtra("to_finish", a.optString("kind") == "OPEN_WATER_ORDERS")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = open?.let {
                PendingIntent.getActivity(context, id.hashCode(), it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(a.optString("title"))
                .setContentText(a.optString("message"))
                .setStyle(NotificationCompat.BigTextStyle().bigText(a.optString("message")))
                .setPriority(if (a.optString("severity") == "CRITICAL") NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .apply { pi?.let { setContentIntent(it) } }
                .build()
            runCatching { nmc.notify(id.hashCode(), n) }
            ActivityLog.log("alert_shown", detail = JSONObject().put("kind", a.optString("kind")).put("title", a.optString("title")), context = context)
        }
        // Resolved on the server: take the notification down.
        seen.keys().forEach { old -> if (!now.has(old)) runCatching { nmc.cancel(old.hashCode()) } }
        prefs.edit().putString(SEEN, now.toString()).apply()
    }
}
