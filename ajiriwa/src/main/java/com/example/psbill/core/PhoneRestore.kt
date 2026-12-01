package com.example.psbill.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Something the user must do before a restore stream can write: allow a permission, or make this app the
 * default SMS app for a moment (Android lets only the default SMS app write messages).
 */
data class RestoreBlocker(val kind: String, val message: String, val permissions: List<String> = emptyList()) {
    companion object {
        const val PERMISSION = "permission"
        const val SMS_APP = "sms_app"
    }
}

/**
 * Writes one kind of server data back onto the phone (contacts, SMS, M-Pesa, calls). Feature modules contribute
 * writers through [FeatureModule.restoreWriters] (the SMS module: the attendant build's sensitive permissions).
 * [write] must skip what the phone already has, so a restore can be run again and never makes duplicates.
 */
interface RestoreWriter {
    val key: String
    val label: String
    fun blocker(context: Context): RestoreBlocker?

    /** Writes one page (oldest first). Returns written to skipped. Blocking; throws on failure. */
    fun write(context: Context, items: List<JSONObject>): Pair<Int, Int>
}

data class RestoreUi(
    val requestId: String? = null,
    val streams: Map<String, JSONObject> = emptyMap(),
    val blockers: List<RestoreBlocker> = emptyList(),
    val running: Boolean = false,
    val finished: Boolean = false,
    val error: String? = null,
)

/**
 * Runs a RESTORE request from the server (owner pressed "Restore to this phone" on the web or in the app):
 * pages through GET /api/v1/mobile/<pid>/restore/<stream>?cursor=, writes each page, keeps the cursor in prefs so
 * it carries on after a restart, and reports PROGRESS / DONE / FAILED with per-stream counts. A stream that needs
 * the user (permission, default SMS app) waits: the user gets a notification that opens [RestoreActivity]; the
 * other streams go on. Things written here are uploaded again only by the normal incremental sync, and the server
 * keeps one row per message / call / contact (phone_dedupe), so nothing comes back as new.
 */
object PhoneRestore {
    private const val TAG = "PhoneRestore"
    private const val PREF = "restore_state"
    private const val CHANNEL = "restore"
    private const val NOTIFY_ID = 4711
    private const val NOTIFY_EVERY_MS = 30 * 60_000L
    private val lock = Any()

    private val _ui = MutableStateFlow(RestoreUi())
    val ui: StateFlow<RestoreUi> = _ui

    fun writers(): List<RestoreWriter> = CompiledModules.features.flatMap { it.restoreWriters }
    fun supported(): Boolean = writers().isNotEmpty()

    private fun load(context: Context): JSONObject =
        runCatching { JSONObject(DeviceIdentity.prefs(context).getString(PREF, "{}") ?: "{}") }.getOrElse { JSONObject() }

    private fun save(context: Context, s: JSONObject) = DeviceIdentity.prefs(context).edit().putString(PREF, s.toString()).apply()

    /** The request kept on the phone (the server may hand out a normal sync first). */
    fun saved(context: Context): JSONObject? = load(context).optJSONObject("request")

    fun blockers(context: Context): List<RestoreBlocker> {
        val st = load(context)
        val req = st.optJSONObject("request") ?: return emptyList()
        val streams = st.optJSONObject("streams") ?: JSONObject()
        return writersFor(req).filter { streams.optJSONObject(it.key)?.optString("state") != "done" }
            .mapNotNull { it.blocker(context) }.distinctBy { it.kind + it.permissions.joinToString() }
    }

    private fun writersFor(req: JSONObject): List<RestoreWriter> {
        val wanted = req.optJSONArray("streams")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        return writers().filter { it.key in wanted }
    }

    private fun publish(context: Context, running: Boolean, finished: Boolean = false, error: String? = null) {
        val st = load(context)
        val streams = st.optJSONObject("streams") ?: JSONObject()
        _ui.value = RestoreUi(
            requestId = st.optJSONObject("request")?.optString("id"),
            streams = streams.keys().asSequence().associateWith { streams.optJSONObject(it) ?: JSONObject() },
            blockers = blockers(context), running = running, finished = finished, error = error,
        )
    }

    private fun result(streams: JSONObject): JSONObject = JSONObject().apply {
        streams.keys().forEach { k ->
            val s = streams.optJSONObject(k) ?: return@forEach
            put(k, JSONObject().apply {
                listOf("total", "written", "skipped").forEach { f -> put(f, s.optInt(f)) }
                put("state", s.optString("state", "waiting"))
                s.optString("message").takeIf { it.isNotBlank() }?.let { put("message", it) }
            })
        }
    }

    /** Called by [DeviceAgent] for a request with reason RESTORE. Blocking. */
    fun run(context: Context, req: JSONObject, ack: (String, JSONObject?, String?) -> Unit) = synchronized(lock) {
        val id = req.optString("id")
        var st = load(context)
        if (st.optJSONObject("request")?.optString("id") != id) {
            st = JSONObject().put("request", req).put("streams", JSONObject())
            save(context, st)
            ack("ACCEPTED", null, null)
        }
        val streams = st.optJSONObject("streams") ?: JSONObject().also { st.put("streams", it) }
        val todo = writersFor(req)
        val asked = req.optJSONArray("streams")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        asked.filter { k -> todo.none { it.key == k } }.forEach { k ->
            streams.put(k, (streams.optJSONObject(k) ?: JSONObject()).put("state", "not_supported")
                .put("message", "This app version cannot restore $k"))
        }
        // nothing changed since the last try and the user still has to act: stay quiet (the heartbeat repeats it)
        val open = todo.filter { streams.optJSONObject(it.key)?.optString("state") != "done" }
        val blocked = open.filter { it.blocker(context) != null }
        if (open.isNotEmpty() && blocked.size == open.size &&
            System.currentTimeMillis() - st.optLong("notified_at") < NOTIFY_EVERY_MS) {
            publish(context, running = false)
            return@synchronized
        }

        publish(context, running = true)
        val errors = mutableListOf<String>()
        for (w in open) {
            val s = streams.optJSONObject(w.key) ?: JSONObject().also { streams.put(w.key, it) }
            val b = w.blocker(context)
            if (b != null) {
                s.put("state", "waiting").put("message", b.message)
                continue
            }
            try {
                s.put("state", "running").remove("message")
                while (true) {
                    val cur = s.optString("cursor").takeIf { it.isNotBlank() && it != "null" }
                    val path = "/api/v1/mobile/${DeviceIdentity.partnerId(context)}/restore/${w.key}?limit=300" +
                        (cur?.let { "&cursor=" + URLEncoder.encode(it, "UTF-8") } ?: "")
                    val page = PhoneApi.request(context, path)
                    if (page.has("total")) s.put("total", page.optInt("total"))
                    val items = page.optJSONArray("items")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()
                    val (wr, sk) = if (items.isEmpty()) 0 to 0 else w.write(context, items)
                    s.put("written", s.optInt("written") + wr).put("skipped", s.optInt("skipped") + sk)
                    val next = page.optString("next_cursor").takeIf { it.isNotBlank() && it != "null" }
                    if (page.optBoolean("done", true) || next == null) {
                        s.put("state", "done").remove("cursor")
                        save(context, st); publish(context, running = true)
                        break
                    }
                    s.put("cursor", next)
                    save(context, st); publish(context, running = true)
                    ack("PROGRESS", result(streams), null)
                }
            } catch (e: Exception) {
                Log.w(TAG, "restore ${w.key}: ${e.message}")
                s.put("state", "failed").put("message", e.message ?: "failed")
                errors += "${w.label}: ${e.message}"
            }
            save(context, st)
        }

        val waiting = todo.filter { streams.optJSONObject(it.key)?.optString("state") == "waiting" }
        when {
            waiting.isNotEmpty() -> {
                val msg = waiting.mapNotNull { streams.optJSONObject(it.key)?.optString("message") }.distinct().joinToString("; ")
                ack("PROGRESS", result(streams), "Waiting on the phone: $msg")
                st.put("notified_at", System.currentTimeMillis())
                save(context, st)
                notifyUser(context, msg)
                publish(context, running = false)
            }
            errors.isNotEmpty() -> {
                ack("FAILED", result(streams), errors.joinToString("; "))
                finish(context, error = errors.joinToString("; "))
            }
            else -> {
                ack("DONE", result(streams), null)
                finish(context)
            }
        }
    }

    private fun finish(context: Context, error: String? = null) {
        publish(context, running = false, finished = true, error = error)
        val last = load(context)
        save(context, JSONObject().put("last", last))
        runCatching { NotificationManagerCompat.from(context).cancel(NOTIFY_ID) }
    }

    /** The user fixed what was blocking (permission / SMS app): carry on now. */
    fun resume(context: Context) {
        val req = saved(context) ?: return
        val st = load(context)
        st.put("notified_at", 0L)
        save(context, st)
        DeviceAgent.runInBackground { DeviceAgent.runRestore(context.applicationContext, req) }
    }

    /** Was the app the default SMS app before the restore asked for it (to offer switching back)? */
    fun rememberSmsApp(context: Context) {
        val cur = runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()
        val st = load(context)
        if (!st.has("previous_sms_app")) {
            st.put("previous_sms_app", cur ?: "")
            save(context, st)
        }
    }

    fun previousSmsApp(context: Context): String? {
        val st = load(context)
        val p = st.optString("previous_sms_app").ifBlank { st.optJSONObject("last")?.optString("previous_sms_app").orEmpty() }
        return p.takeIf { it.isNotBlank() && it != context.packageName }
    }

    fun forgetPreviousSmsApp(context: Context) {
        val st = load(context)
        st.remove("previous_sms_app")
        st.optJSONObject("last")?.remove("previous_sms_app")
        save(context, st)
    }

    private fun notifyUser(context: Context, msg: String) {
        if (Build.VERSION.SDK_INT >= 26) {
            context.getSystemService(NotificationManager::class.java)?.let { nm ->
                if (nm.getNotificationChannel(CHANNEL) == null) {
                    nm.createNotificationChannel(NotificationChannel(CHANNEL, "Restore data", NotificationManager.IMPORTANCE_HIGH))
                }
            }
        }
        val pi = PendingIntent.getActivity(context, NOTIFY_ID, Intent(context, RestoreActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Restore your business data")
            .setContentText(msg)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$msg. Tap to continue."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFY_ID, n) }
    }

    fun refresh(context: Context) = publish(context, running = _ui.value.running, finished = _ui.value.finished, error = _ui.value.error)

    /** For the heartbeat: what this phone can do. */
    fun capabilities(context: Context): JSONObject = JSONObject().apply {
        put("restore", supported())
        put("sms_app", runCatching { Telephony.Sms.getDefaultSmsPackage(context) == context.packageName }.getOrDefault(false))
    }
}
