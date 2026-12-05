package com.example.psbill.modules.sms

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import org.json.JSONArray
import org.json.JSONObject

/**
 * New-SMS notifications like a real messenger: one per conversation (messages stack in it), tapping opens THAT chat
 * in the app, Reply sends from the notification, Mark as read clears it.
 */
object SmsNotify {
    private const val CHANNEL = "sms_messages_v2"
    const val EXTRA_THREAD = "sms_thread"
    const val ACTION_REPLY = "com.example.psbill.SMS_REPLY"
    const val ACTION_READ = "com.example.psbill.SMS_READ"
    const val KEY_TEXT = "reply_text"
    private const val PREFS = "SmsNotify"

    fun id(address: String) = 0x5000000 + (numberKey(address).hashCode() and 0xffffff)

    private fun channel(c: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "New SMS from customers and M-PESA"
                enableVibration(true)
            })
    }

    /** Intent that opens the app straight on this conversation. */
    fun openIntent(c: Context, address: String): PendingIntent {
        val i = Intent().setClassName(c.packageName, "com.example.psbill.MainActivity")
            .putExtra("open_screen", "sms").putExtra(EXTRA_THREAD, address)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(c, id(address), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun show(c: Context, address: String, body: String, at: Long = System.currentTimeMillis()) {
        runCatching {
            channel(c)
            val name = ContactNames.of(c, address) ?: prettyNumber(address)
            // the conversation's unread lines so far (kept until opened / read)
            val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val k = numberKey(address)
            val lines = runCatching { JSONArray(prefs.getString(k, "[]")) }.getOrDefault(JSONArray())
            lines.put(JSONObject().put("t", body).put("at", at))
            while (lines.length() > 8) lines.remove(0)
            prefs.edit().putString(k, lines.toString()).apply()

            val sender = Person.Builder().setName(name).setKey(k).build()
            val me = Person.Builder().setName("You").build()
            val style = NotificationCompat.MessagingStyle(me)
            for (i in 0 until lines.length()) lines.optJSONObject(i)?.let { style.addMessage(it.optString("t"), it.optLong("at"), sender) }

            val b = NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(name)
                .setContentText(body)
                .setStyle(style)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openIntent(c, address))
                .setNumber(lines.length())
                .addAction(NotificationCompat.Action.Builder(0, "Mark as read", action(c, ACTION_READ, address, false)).build())
            if (Perm.sendSms(c) && !isMoneySender(address)) b.addAction(
                NotificationCompat.Action.Builder(0, "Reply", action(c, ACTION_REPLY, address, true))
                    .addRemoteInput(RemoteInput.Builder(KEY_TEXT).setLabel("Reply to $name").build())
                    .setAllowGeneratedReplies(true).build())
            NotificationManagerCompat.from(c).notify(id(address), b.build())
        }
    }

    private fun action(c: Context, act: String, address: String, mutable: Boolean): PendingIntent {
        val i = Intent(act).setClassName(c.packageName, SmsActionReceiver::class.java.name).putExtra(EXTRA_THREAD, address)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (mutable && Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE)
        return PendingIntent.getBroadcast(c, id(address) + act.hashCode(), i, flags)
    }

    fun cancel(c: Context, address: String) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(numberKey(address)).apply()
        runCatching { NotificationManagerCompat.from(c).cancel(id(address)) }
    }
}

/** Reply / Mark as read buttons on a message notification. */
class SmsActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val address = intent.getStringExtra(SmsNotify.EXTRA_THREAD) ?: return
        when (intent.action) {
            SmsNotify.ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(SmsNotify.KEY_TEXT)?.toString()?.trim()
                if (!text.isNullOrEmpty()) runCatching {
                    SmsSend.direct(c, address, text)
                    com.example.psbill.core.ActivityLog.log("sms_notification_reply", context = c)
                }
                markRead(c, address)
            }
            SmsNotify.ACTION_READ -> markRead(c, address)
        }
        SmsNotify.cancel(c, address)
    }

    private fun markRead(c: Context, address: String) {
        if (!Perm.isDefaultSms(c)) return
        val k = numberKey(address)
        runCatching {
            c.contentResolver.update(Uri.parse("content://sms/inbox"), ContentValues().apply { put("read", 1); put("seen", 1) },
                "read = 0 AND address LIKE ?", arrayOf(if (k.all { it.isDigit() }) "%$k" else address))
            c.contentResolver.notifyChange(Uri.parse("content://sms"), null)
        }
    }
}
