package com.example.psbill

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/*
 * Remote pause / removal of PSBill, set by the owner from the dashboard or the staff app
 * (server: app/services/screen_remote.py). Every sync reply carries
 *   "remote": {"paused": bool, "remove": bool, "message": "..."}
 *
 * Paused ("Normal TV", owner 2026-11-28): PSBill STOPS and hands the TV back to its own launcher.
 * letGo(): lock task ends for good (device owner: the lock-task allow-list is emptied, which ends lock
 * task in whatever task holds it - stopLockTask() from another activity did not, so the TV's settings and
 * apps could not open), every PSBill activity is finished, .HomeAlias is disabled, PSBill's pinned Home is
 * cleared and the TV's stock launcher is pinned instead (device owner) and opened. No lock screen, no
 * watchdog, no console cover, no overlays (KioskService checks isPaused). A reboot stays on the stock
 * launcher (BootCompletedReceiver). KioskService keeps syncing in the background.
 * PSBill takes the TV again when "Resume PSBill" comes from the dashboard / staff app (comeBack), or when
 * someone opens PSBill from the TV's app menu (resumeOnTv: MainActivity, then ack "resumed" ends the pause
 * on the server; while that ack is pending a sync saying "paused" is ignored).
 * Remove: as paused, then PSBill clears its device-owner rights, tells the server
 * ("removing", which unlinks the screen and stops billing it) and opens the uninstall prompt.
 * Both are kept in plain prefs so they survive a reboot and an unlinked (tokenless) app.
 */
object RemoteControl {
    private const val TAG = "RemoteControl"
    private const val PREFS = "KioskPrefs"
    private const val KEY_PAUSED = "remote_paused"
    private const val KEY_REMOVE = "remote_remove"
    private const val KEY_MESSAGE = "remote_message"
    private const val KEY_ACKED = "remote_acked_state"
    private const val KEY_RESUME_SINCE = "remote_resumed_on_tv_at"   // opened on the TV, server not told yet
    private const val KEY_HOME_STATE = "remote_home_state"           // "on" | "off": what setHome last applied
    private const val KEY_TV_LAUNCHER = "remote_tv_launcher_pkg"     // stock launcher pinned while paused
    /** How long a resume made on the TV wins over a server that still says "paused". */
    const val RESUME_PENDING_MS = 10 * 60_000L

    data class Launcher(val pkg: String, val cls: String, val system: Boolean, val priority: Int)

    /** The TV's own launcher: not PSBill, not the Settings "FallbackHome"; system first, then priority. */
    fun pickTvLauncher(candidates: List<Launcher>, ownPkg: String): Launcher? =
        candidates.filter { it.pkg != ownPkg && !it.cls.endsWith("FallbackHome") }
            .sortedWith(compareByDescending<Launcher> { it.system }.thenByDescending { it.priority })
            .firstOrNull()

    /** Server pause, unless someone resumed on the TV within RESUME_PENDING_MS (removal always wins). */
    fun effectivePaused(serverPaused: Boolean, remove: Boolean, resumedOnTvAt: Long, now: Long): Boolean =
        remove || (serverPaused && !(resumedOnTvAt > 0 && now - resumedOnTvAt in 0 until RESUME_PENDING_MS))

    /** Opened by a person from the TV's app menu (not by PSBill itself). */
    fun isMenuLaunch(action: String?, categories: Set<String>?): Boolean =
        action == Intent.ACTION_MAIN && categories != null &&
            (categories.contains("android.intent.category.LEANBACK_LAUNCHER") ||
             categories.contains(Intent.CATEGORY_LAUNCHER))

    private val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()

    fun isPaused(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PAUSED, false)

    fun isRemoving(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_REMOVE, false)

    fun message(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MESSAGE, "") ?: ""

    /**
     * Apply the server's remote state from a sync reply. Returns true while PSBill must stay out
     * of the way (paused or removing): the caller then skips its lock/unlock handling.
     */
    fun onSync(ctx: Context, data: JSONObject, deviceId: String, baseUrl: String, token: String,
               fingerprint: String): Boolean {
        val remote = data.optJSONObject("remote") ?: return isPaused(ctx)
        val remove = remote.optBoolean("remove", false)
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val resumedAt = prefs.getLong(KEY_RESUME_SINCE, 0L)
        val serverPaused = remote.optBoolean("paused", false)
        val paused = effectivePaused(serverPaused, remove, resumedAt, System.currentTimeMillis())
        if (resumedAt > 0 && (!serverPaused || remove)) prefs.edit().remove(KEY_RESUME_SINCE).apply()
        val wasPaused = prefs.getBoolean(KEY_PAUSED, false)
        val wasRemoving = prefs.getBoolean(KEY_REMOVE, false)
        prefs.edit().putBoolean(KEY_PAUSED, paused).putBoolean(KEY_REMOVE, remove)
            .putString(KEY_MESSAGE, remote.optString("message", "")).apply()
        val state = when {
            remove -> "removing"
            paused -> "paused"
            else -> "running"
        }
        setHome(ctx, !paused)   // every sync: an app update or reboot cannot leave it wrong
        when {
            remove && !wasRemoving -> {
                letGo(ctx)
                startRemoval(ctx)
            }
            paused && !wasPaused -> letGo(ctx)
            !paused && wasPaused -> comeBack(ctx)
        }
        if (deviceId.isNotEmpty() && token.isNotEmpty()) {
            if (serverPaused && !paused) {
                ack(ctx, baseUrl, deviceId, token, fingerprint, "resumed")   // opened on the TV: end the pause
            } else if (prefs.getString(KEY_ACKED, "") != state) {
                ack(ctx, baseUrl, deviceId, token, fingerprint, state)
            }
        }
        return paused
    }

    /**
     * Someone opened PSBill from the TV's app menu while it was paused: PSBill takes the TV again now
     * (Home, then the caller's normal start = lock screen + lock task + watchdog); the next sync tells
     * the server ("resumed"). Not while removing. Returns true when it resumed.
     */
    fun resumeOnTv(ctx: Context): Boolean {
        if (!isPaused(ctx) || isRemoving(ctx)) return false
        Log.i(TAG, "PSBill opened on the TV while paused: taking the screen again")
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_PAUSED, false).putLong(KEY_RESUME_SINCE, System.currentTimeMillis())
            .remove(KEY_ACKED).apply()
        setHome(ctx, true)
        return true
    }

    /** A PSBill activity came up while paused (not opened by a person): get out of the way again. */
    fun leave(ctx: Context) {
        if (isRemoving(ctx)) openPausedPage(ctx) else openTvHome(ctx)
    }

    /** Stop PSBill on the screen and hand the TV to its own launcher (see the header). */
    private fun letGo(ctx: Context) {
        Log.i(TAG, "PSBill paused by the owner: handing the TV back to its own launcher")
        endLockTask(ctx)
        ctx.sendBroadcast(Intent("com.example.psbill.ACTION_UNLOCK").setPackage(ctx.packageName))
        if (ConsoleOffActivity.isOpen()) ConsoleOffActivity.close()
        PausedActivity.closeIfOpen()
        finishAllActivities(ctx)
        setHome(ctx, false)
        if (isRemoving(ctx)) openPausedPage(ctx) else openTvHome(ctx)
    }

    /** Device owner: an empty allow-list ends lock task in any task (LockActivity sets it again on resume). */
    private fun endLockTask(ctx: Context) {
        try {
            val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            if (dpm.isDeviceOwnerApp(ctx.packageName)) {
                dpm.setLockTaskPackages(ComponentName(ctx, AdminReceiver::class.java), arrayOf())
            }
        } catch (e: Exception) {
            Log.e(TAG, "could not end lock task: ${e.message}")
        }
    }

    private fun finishAllActivities(ctx: Context) {
        try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            am.appTasks.forEach { t -> try { t.finishAndRemoveTask() } catch (_: Exception) {} }
        } catch (e: Exception) {
            Log.w(TAG, "could not finish PSBill tasks: ${e.message}")
        }
    }

    /** The TV's stock launcher, found while .HomeAlias is disabled (needs the HOME <queries> entry). */
    private fun tvLauncher(ctx: Context): ComponentName? {
        return try {
            val pm = ctx.packageManager
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val list = pm.queryIntentActivities(home, 0).map {
                val ai = it.activityInfo
                Launcher(ai.packageName, ai.name,
                    (ai.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0, it.priority)
            }
            pickTvLauncher(list, ctx.packageName)?.let { ComponentName(it.pkg, it.cls) }
        } catch (e: Exception) {
            Log.w(TAG, "no tv launcher: ${e.message}")
            null
        }
    }

    private fun homeAlias(ctx: Context) = ComponentName(ctx, "com.example.psbill.HomeAlias")

    /**
     * PSBill is the Home app (on) or not (off: the TV's own launcher is Home). As device owner PSBill
     * pins .HomeAlias when on, and pins the stock launcher when off (so HOME and a reboot never ask).
     */
    fun setHome(ctx: Context, on: Boolean) {
        val pm = ctx.packageManager
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val want = if (on) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                   else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val tag = if (on) "on" else "off"
        try {
            if (pm.getComponentEnabledSetting(homeAlias(ctx)) == want && prefs.getString(KEY_HOME_STATE, "") == tag) return
            pm.setComponentEnabledSetting(homeAlias(ctx), want, android.content.pm.PackageManager.DONT_KILL_APP)
            val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = ComponentName(ctx, AdminReceiver::class.java)
            val edit = prefs.edit().putString(KEY_HOME_STATE, tag)
            if (dpm.isDeviceOwnerApp(ctx.packageName)) {
                val f = android.content.IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT)
                }
                dpm.clearPackagePersistentPreferredActivities(admin, ctx.packageName)
                prefs.getString(KEY_TV_LAUNCHER, null)?.let {
                    try { dpm.clearPackagePersistentPreferredActivities(admin, it) } catch (_: Exception) {}
                }
                edit.remove(KEY_TV_LAUNCHER)
                if (on) {
                    dpm.addPersistentPreferredActivity(admin, f, homeAlias(ctx))
                } else {
                    tvLauncher(ctx)?.let {
                        dpm.addPersistentPreferredActivity(admin, f, it)
                        edit.putString(KEY_TV_LAUNCHER, it.packageName)
                    }
                }
            }
            edit.apply()
            Log.i(TAG, "PSBill home $tag")
        } catch (e: Exception) {
            Log.e(TAG, "setHome($on) failed: ${e.message}")
        }
    }

    /** The TV's own home screen (PSBill is not Home while paused). */
    private fun openTvHome(ctx: Context) {
        try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            tvLauncher(ctx)?.let { home.component = it }
            ctx.startActivity(home)
        } catch (e: Exception) {
            Log.e(TAG, "tv home failed: ${e.message}")
            openPausedPage(ctx)
        }
    }

    private fun comeBack(ctx: Context) {
        Log.i(TAG, "PSBill resumed: back to the lock screen")
        setHome(ctx, true)
        PausedActivity.closeIfOpen()
        try {
            ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.e(TAG, "relaunch failed: ${e.message}")
        }
    }

    fun openPausedPage(ctx: Context) {
        try {
            ctx.startActivity(Intent(ctx, PausedActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (e: Exception) {
            Log.e(TAG, "paused page failed: ${e.message}")
        }
    }

    /** Give up device-owner rights (a device owner cannot be uninstalled), then ask to uninstall. */
    fun startRemoval(ctx: Context) {
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(ctx, AdminReceiver::class.java)
        try {
            if (dpm.isDeviceOwnerApp(ctx.packageName)) {
                try { dpm.setLockTaskPackages(admin, arrayOf()) } catch (_: Exception) {}
                @Suppress("DEPRECATION")
                dpm.clearDeviceOwnerApp(ctx.packageName)
            }
            if (dpm.isAdminActive(admin)) dpm.removeActiveAdmin(admin)
        } catch (e: Exception) {
            Log.e(TAG, "could not clear device owner: ${e.message}")
        }
        openUninstall(ctx)
    }

    fun openUninstall(ctx: Context) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.e(TAG, "uninstall prompt failed: ${e.message}")
            openPausedPage(ctx)
        }
    }

    private fun ack(ctx: Context, baseUrl: String, deviceId: String, token: String, fingerprint: String,
                    state: String) {
        Thread {
            try {
                val body = JSONObject().put("state", state).toString()
                    .toRequestBody("application/json".toMediaType())
                val req = Request.Builder().url("$baseUrl/api/v1/kiosk/devices/$deviceId/remote-ack")
                    .header("Authorization", "Bearer $token").header("X-Device-Fingerprint", fingerprint)
                    .post(body).build()
                http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putString(KEY_ACKED, if (state == "resumed") "running" else state).apply()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "remote ack failed: ${e.message}")
            }
        }.start()
    }
}
