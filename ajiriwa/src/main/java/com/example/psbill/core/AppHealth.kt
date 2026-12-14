package com.example.psbill.core

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Telephony
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * App health (owner 2026-12-14: "logs all the crashes if it ever crashed or not responding or even user experience
 * and let me know where I can improve the journey"). Everything goes into the ActivityLog outbox (uploaded by the
 * heartbeat, idempotent on client_ref) and is read on the server by app_health.py (super-admin "App health" page):
 *  - app_exit: why the LAST runs of the app ended (Android 11+ keeps it): ANR (with the main thread's trace), crash,
 *    native crash, low memory, killed by the system / battery manager, user force-stopped. Each reported once.
 *  - app_freeze: the main thread blocked > 5 s (the screen froze; ANR comes at ~5-10 s), with its stack.
 *  - app_state: default SMS app, SMS role, permissions, battery optimisation, background restriction, standby bucket;
 *    on every start and in the heartbeat, with `changed` [{key, from, to}] when something moved since last time
 *    (e.g. an attendant switched the default SMS app back after a crash).
 * Every event carries `session` (one per process start), so the server counts crash-free sessions and journeys.
 */
object AppHealth {
    /** One app run (process): every logged event carries it. */
    val session: String = UUID.randomUUID().toString()
    val startedAt: Long = System.currentTimeMillis()

    private const val PREFS = "app_health"
    private val started = AtomicBoolean(false)

    /** The screen in front (set by the shell), for crash reports and slow-screen timing. */
    @Volatile var screen: String? = null

    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        Thread({
            runCatching { reportExits(app) }
            runCatching { checkState(app, "start") }
            // crashes from the last run go up now, not at the next heartbeat
            runCatching { if (DeviceIdentity.signedIn(app)) ActivityLog.flush(app) }
        }, "app-health").apply { isDaemon = true }.start()
        startWatchdog()
    }

    // ── why the last runs ended ──────────────────────────────────────────────
    fun reasonName(r: Int): String = when (r) {
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash_native"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resources"
        ApplicationExitInfo.REASON_SIGNALED -> "killed_by_system"
        ApplicationExitInfo.REASON_USER_STOPPED -> "force_stopped"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user_removed"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency_died"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission_changed"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "init_failure"
        ApplicationExitInfo.REASON_EXIT_SELF -> "exit_self"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> "unknown_$r"
    }

    /** Ordinary ends that are not problems (the app closed itself, or was updated). */
    private val QUIET = setOf("exit_self", "user_removed", "other")

    private fun reportExits(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong("last_exit_ts", 0L)
        val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 20)
        var newest = seen
        for (e in exits.sortedBy { it.timestamp }) {
            if (e.timestamp <= seen) continue
            newest = maxOf(newest, e.timestamp)
            val reason = reasonName(e.reason)
            // a plain update / self exit of a background process is noise; keep the ones that mean something
            if (reason in QUIET && e.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE) continue
            val d = JSONObject().apply {
                put("kind", reason)
                put("reason", reason)
                put("description", (e.description ?: "").take(500))
                put("process", (e.processName ?: "").take(80))
                put("importance", importanceName(e.importance))
                put("pss_kb", e.pss); put("rss_kb", e.rss)
                put("status", e.status)
                put("exited_at", java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
                    .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(e.timestamp)))
                if (e.reason == ApplicationExitInfo.REASON_ANR) anrTrace(e)?.let { put("stack", it) }
                put("build", ActivityLog.build(context))
            }
            ActivityLog.log("app_exit", detail = d, context = context)
        }
        if (newest > seen) prefs.edit().putLong("last_exit_ts", newest).apply()
    }

    private fun importanceName(i: Int) = when {
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "foreground"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "foreground_service"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "visible"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> "service"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "cached"
        else -> "gone"
    }

    /** The main thread's part of an ANR trace (the whole trace is several 100 KB). */
    @androidx.annotation.RequiresApi(30)
    private fun anrTrace(e: ApplicationExitInfo): String? = runCatching {
        val text = e.traceInputStream?.use { s -> s.bufferedReader().readText() } ?: return null
        mainThread(text)
    }.getOrNull()

    /** Pure: the `"main"` thread block of an ANR trace, else the start of the trace. */
    fun mainThread(trace: String): String {
        val i = trace.indexOf("\"main\"")
        if (i < 0) return trace.take(6000)
        val end = trace.indexOf("\n\n", i).let { if (it < 0) trace.length else it }
        return trace.substring(i, end).take(6000)
    }

    // ── a frozen screen ──────────────────────────────────────────────────────
    const val FREEZE_MS = 5_000L
    private val lastTick = AtomicLong(System.currentTimeMillis())

    private fun startWatchdog() {
        val main = Handler(Looper.getMainLooper())
        Thread({
            var reported = false
            var frozenSince = 0L
            var stack: String? = null
            while (true) {
                val posted = System.currentTimeMillis()
                main.post { lastTick.set(System.currentTimeMillis()) }
                try { Thread.sleep(1_000) } catch (_: InterruptedException) { return@Thread }
                // the whole process was paused (cached-app freezer, deep sleep): not a frozen screen
                if (System.currentTimeMillis() - posted > 3_000) { reported = false; stack = null; lastTick.set(System.currentTimeMillis()); continue }
                val late = System.currentTimeMillis() - lastTick.get()
                if (late >= FREEZE_MS && lastTick.get() < posted) {
                    if (!reported) {
                        reported = true
                        frozenSince = lastTick.get()
                        stack = Looper.getMainLooper().thread.stackTrace.joinToString("\n") { "\tat $it" }.take(6000)
                    }
                } else if (reported) {
                    // it came back: one event with how long it was stuck and where
                    val ms = lastTick.get() - frozenSince
                    runCatching {
                        ActivityLog.log("app_freeze", screen = screen, detail = JSONObject().apply {
                            put("kind", "freeze")
                            put("ms", ms)
                            put("message", "The screen froze for ${ms / 1000} s")
                            stack?.let { put("stack", it) }
                            screen?.let { put("where", it) }
                        })
                    }
                    reported = false; stack = null
                }
            }
        }, "freeze-watchdog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    // ── what the phone allows the app ────────────────────────────────────────
    fun state(context: Context): JSONObject = JSONObject().apply {
        val pkg = context.packageName
        runCatching { put("default_sms", Telephony.Sms.getDefaultSmsPackage(context) == pkg) }
        runCatching { Telephony.Sms.getDefaultSmsPackage(context)?.let { put("default_sms_app", it.take(80)) } }
        if (Build.VERSION.SDK_INT >= 29) runCatching {
            val rm = context.getSystemService(android.app.role.RoleManager::class.java)
            put("sms_role", rm?.isRoleHeld(android.app.role.RoleManager.ROLE_SMS) == true)
            put("home_role", rm?.isRoleHeld(android.app.role.RoleManager.ROLE_HOME) == true)
        }
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            put("battery_optimized", Build.VERSION.SDK_INT >= 23 && !pm.isIgnoringBatteryOptimizations(pkg))
            put("power_save", pm.isPowerSaveMode)
        }
        if (Build.VERSION.SDK_INT >= 28) runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            put("background_restricted", am.isBackgroundRestricted)
            val us = context.getSystemService(Context.USAGE_STATS_SERVICE) as android.app.usage.UsageStatsManager
            put("standby_bucket", when (us.appStandbyBucket) {
                android.app.usage.UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "active"
                android.app.usage.UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "working_set"
                android.app.usage.UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "frequent"
                android.app.usage.UsageStatsManager.STANDBY_BUCKET_RARE -> "rare"
                45 -> "restricted"
                else -> "other"
            })
        }
        runCatching { put("notifications_on", androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()) }
        runCatching { DeviceAgent.permissions(context).let { p -> p.keys().forEach { k -> put("perm_$k", p.get(k)) } } }
        runCatching {
            val mi = ActivityManager.MemoryInfo()
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
            put("ram_free_mb", mi.availMem / 1_048_576); put("low_ram", mi.lowMemory)
        }
    }

    /** Values that are measurements, not settings: never reported as "changed". */
    private val MEASURES = setOf("ram_free_mb", "low_ram", "power_save", "standby_bucket")

    /** Pure: what moved between two state snapshots (settings only). */
    fun changes(old: JSONObject?, now: JSONObject): JSONArray {
        val out = JSONArray()
        if (old == null) return out
        now.keys().forEach { k ->
            if (k in MEASURES) return@forEach
            val a = old.opt(k); val b = now.opt(k)
            if (a != null && b != null && a.toString() != b.toString())
                out.put(JSONObject().put("key", k).put("from", a).put("to", b))
        }
        return out
    }

    /** Snapshot now; logs `app_state` on start, and from the heartbeat only when something changed. */
    fun checkState(context: Context, why: String): JSONObject {
        val now = state(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = prefs.getString("state", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val changed = changes(old, now)
        if (why == "start" || changed.length() > 0) {
            ActivityLog.log("app_state", detail = JSONObject().put("kind", "state").put("why", why)
                .put("state", now).put("changed", changed), context = context)
        }
        prefs.edit().putString("state", now.toString()).apply()
        return now
    }

    /** Free memory for a crash report. */
    fun memory(context: Context?): JSONObject = JSONObject().apply {
        val rt = Runtime.getRuntime()
        put("heap_used_mb", (rt.totalMemory() - rt.freeMemory()) / 1_048_576)
        put("heap_max_mb", rt.maxMemory() / 1_048_576)
        runCatching {
            val mi = ActivityManager.MemoryInfo()
            (context?.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
            put("ram_free_mb", mi.availMem / 1_048_576); put("low_ram", mi.lowMemory)
        }
    }
}
