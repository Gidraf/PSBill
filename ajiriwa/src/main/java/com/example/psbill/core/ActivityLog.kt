package com.example.psbill.core

import android.content.Context
import android.util.Log
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Everything done on this phone (screens opened, orders, payments, stock, SMS, app launches…),
 * kept in a file outbox so it survives being offline / restarts, and uploaded to
 * /api/v1/mobile/activity by the agent heartbeat or when the network comes back.
 */
object ActivityLog {
    private const val TAG = "ActivityLog"
    private const val FILE = "activity_outbox.json"
    private const val MAX = 10_000
    private val lock = Any()
    private val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    @Volatile private var app: Context? = null

    fun init(context: Context) {
        if (app == null) app = context.applicationContext
        Branches.init(context)
        installCrashHandler()
        runCatching { AppHealth.start(context) }
    }

    /** The last events of this run, in memory, for a crash report (what the person did just before). */
    private val recent = ArrayDeque<JSONObject>()

    private fun remember(ev: JSONObject) = synchronized(recent) {
        recent.addLast(JSONObject().put("action", ev.optString("action")).put("screen", ev.optString("screen"))
            .put("at", ev.optString("at")).apply { ev.optJSONObject("detail")?.optString("path")?.takeIf { it.isNotBlank() }?.let { put("path", it) } })
        while (recent.size > 30) recent.removeFirst()
    }

    private fun recentJson() = synchronized(recent) { JSONArray().also { a -> recent.forEach { a.put(it) } } }

    // ── errors: every failed server call and every crash, with what build it was (owner 2026-12-08: the apps are
    // built per business - white label, owner / attendant, modules - so errors are read per app on the server,
    // GET /api/v1/admin/app-errors) ──────────────────────────────────────────
    @Volatile private var crashInstalled = false

    /** Which build this is: version, variant, brand, modules. Added to every error. */
    fun build(context: Context): JSONObject = JSONObject().apply {
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            put("version", info.versionName ?: "")
            put("code", if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode
                        else @Suppress("DEPRECATION") info.versionCode.toLong())
        }
        put("package", context.packageName)
        runCatching { put("variant", AppVariant.name) }
        runCatching { put("modules", CompiledModules.featureKeys.sorted().joinToString(",")) }
        runCatching { com.example.psbill.ui.theme.BrandPrefs.name.takeIf { it.isNotBlank() }?.let { put("brand", it) } }
        put("android", android.os.Build.VERSION.SDK_INT)
        put("model", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".take(60))
    }

    /** An error worth seeing on the server (a failed save, a screen that could not load ...). Never throws. */
    fun error(where: String, message: String?, throwable: Throwable? = null, detail: JSONObject? = null, context: Context? = null) {
        val ctx = context?.applicationContext ?: app ?: return
        runCatching {
            val d = (detail ?: JSONObject()).apply {
                put("kind", "error")
                put("where", where.take(80))
                put("message", (message ?: throwable?.message ?: "").take(1000))
                throwable?.let { put("type", it.javaClass.name); put("stack", Log.getStackTraceString(it).take(4000)) }
                put("build", build(ctx))
            }
            log("app_error", screen = where.take(60), detail = d, context = ctx)
        }
    }

    private fun installCrashHandler() {
        if (crashInstalled) return
        crashInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            // written to the outbox before the app dies; uploaded with the next flush after it restarts
            runCatching {
                val ctx = app
                if (ctx != null) log("app_crash", detail = JSONObject().apply {
                    put("kind", "crash")
                    put("thread", thread.name.take(60))
                    put("type", e.javaClass.name)
                    put("message", (e.message ?: "").take(1000))
                    put("stack", Log.getStackTraceString(e).take(6000))
                    AppHealth.screen?.let { put("where", it) }
                    put("memory", AppHealth.memory(ctx))
                    put("uptime_s", (System.currentTimeMillis() - AppHealth.startedAt) / 1000)
                    put("recent", recentJson())
                    put("build", build(ctx))
                }, context = ctx)
            }
            previous?.uncaughtException(thread, e)
        }
    }

    val stream = object : SyncStream {
        override val key = "activity"
        override val label = "Activity log"
        override fun pending(context: Context) = size(context)
        override fun sync(context: Context, full: Boolean) = flush(context)
    }

    private fun load(context: Context): JSONArray = try {
        val f = context.getFileStreamPath(FILE)
        if (f.exists()) JSONArray(f.readText()) else JSONArray()
    } catch (_: Exception) { JSONArray() }

    private fun save(context: Context, a: JSONArray) {
        runCatching { context.openFileOutput(FILE, Context.MODE_PRIVATE).use { it.write(a.toString().toByteArray()) } }
    }

    /** Record one operation. Never throws; works before sign-in (uploaded once signed in). */
    fun log(action: String, screen: String? = null, detail: JSONObject? = null, context: Context? = null) {
        val ctx = context?.applicationContext ?: app ?: return
        runCatching {
            val ev = JSONObject().apply {
                put("action", action.take(60))
                screen?.let { put("screen", it.take(60)) }
                // every event carries this run's session: crash-free sessions + journeys on the server
                put("detail", (detail ?: JSONObject()).apply { if (!has("session")) put("session", AppHealth.session) })
                put("at", iso.format(Date()))
                put("client_ref", UUID.randomUUID().toString())
            }
            remember(ev)
            synchronized(lock) {
                val a = load(ctx)
                a.put(ev)
                val trimmed = if (a.length() > MAX) JSONArray().also { t -> for (i in a.length() - MAX until a.length()) t.put(a.get(i)) } else a
                save(ctx, trimmed)
            }
        }.onFailure { Log.w(TAG, "log failed: ${it.message}") }
    }

    fun size(context: Context): Int = synchronized(lock) { load(context).length() }

    /** Upload everything queued (200 per request); returns events sent. Throws if the server can't be reached. */
    fun flush(context: Context): Int {
        if (!DeviceIdentity.signedIn(context)) return 0
        var sent = 0
        while (true) {
            val batch = synchronized(lock) {
                val a = load(context)
                JSONArray().also { b -> for (i in 0 until minOf(200, a.length())) b.put(a.get(i)) }
            }
            if (batch.length() == 0) return sent
            PhoneApi.request(context, "/api/v1/mobile/activity", JSONObject().put("events", batch))
            synchronized(lock) {
                val a = load(context)
                val rest = JSONArray()
                for (i in batch.length() until a.length()) rest.put(a.get(i))
                save(context, rest)
            }
            sent += batch.length()
        }
    }

    // ── automatic logging of write calls made by any screen ─────────────────
    /** Background / agent traffic that is not an operator action. */
    private val SKIP = listOf(
        "/mobile/heartbeat", "/mobile/activity", "/mobile/ack", "/delivery/location", "/gateway/",
        "/sms/inbound", "/sms/history", "/sms/sent", "/sms/expired", "/calls/upload", "/call-logs",
        "/contacts/sync", "/mpesa/upload", "/kiosk/heartbeat", "/sms/claim", "/sms/ack", "/auth/refresh",
    )

    private val NAMES = listOf(
        Regex("/shop/orders/[^/]+/payment") to "order_payment",
        Regex("/shop/orders/[^/]+/items") to "order_items_edit",
        Regex("/shop/orders/[^/]+/reschedule") to "order_reschedule",
        Regex("/shop/orders/[^/]+/(status|cancel|deliver)") to "order_status",
        Regex("/orders?/[^/]+/(send-receipt|receipt)") to "order_receipt",
        Regex("/(shop/)?orders?(/create|/manual)?$") to "order_create",
        Regex("/stock/[^/]+/(readings|meter)") to "meter_reading",
        Regex("/stock/[^/]+/(movements|restock|transfer|waste|adjust|levels)") to "stock_movement",
        Regex("/stock/") to "stock_change",
        Regex("/sms/send|/send_sms|/send-sms") to "sms_send",
        Regex("/marketing") to "marketing",
        Regex("/kiosk/wifi-pass|/wifi") to "wifi",
        Regex("/kiosk/sms/|/kiosk/gateway|/kiosk/calls|/kiosk/contacts") to "sms_gateway",   // the phone's SMS engine, not the arcade
        Regex("/kiosk/") to "arcade",
        Regex("/customers?/") to "customer_change",
        Regex("/products?/|/catalogue") to "product_change",
        Regex("/properties") to "property_change",
        Regex("/print") to "printing",
        Regex("/auth/login") to "login",
    )

    private fun nameFor(method: String, path: String): String =
        NAMES.firstOrNull { it.first.containsMatchIn(path) }?.second ?: "${method.lowercase()}_request"

    /** A failed call (4xx / 5xx) of any method, with the server's own error text. 401 is a sign-in matter, skipped. */
    private fun logFailure(method: String, path: String, res: Response?, e: Throwable?, ms: Long) {
        val ctx = app ?: return
        // 101 = a websocket upgraded (success); 1xx are never errors
        if (res != null && (res.isSuccessful || res.code == 401 || res.code == 304 || res.code in 100..199)) return
        if (res == null && e == null) return
        runCatching {
            val body = res?.let { r -> runCatching { r.peekBody(4096).string() }.getOrNull() }
            val msg = body?.let { b -> runCatching { JSONObject(b).let { j -> j.optString("error").ifBlank { j.optString("message") } } }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: b.take(300) }
            log("app_error", detail = JSONObject().apply {
                put("kind", if (res == null) "network" else "http")
                put("method", method)
                put("path", path.take(160))
                put("status", res?.code ?: 0)
                put("message", (msg ?: e?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "").take(1000))
                runCatching { body?.let { JSONObject(it).optString("code").takeIf { c -> c.isNotBlank() }?.let { c -> put("code", c) } } }
                put("ms", ms)
                put("build", build(ctx))
            }, context = ctx)
        }
    }

    /** A call that worked but took long (> 5 s): what makes screens feel slow. */
    const val SLOW_MS = 5_000L

    private fun slow(method: String, path: String, status: Int, ms: Long) {
        if (ms < SLOW_MS || path.contains("/ws/")) return
        log("slow_call", screen = AppHealth.screen, detail = JSONObject().put("kind", "slow").put("method", method)
            .put("path", path.take(160)).put("status", status).put("ms", ms))
    }

    /**
     * How long a screen takes to show its data: from opening it until the reads it started in its first 1.5 s
     * have all come back ("screen_load" {ms, calls, failed}). A screen that loads nothing logs nothing.
     */
    object ScreenLoad {
        private var screen: String? = null
        private var openedAt = 0L
        private var inflight = 0
        private var calls = 0
        private var failed = 0
        private var done = true

        @Synchronized fun opened(key: String) {
            screen = key; openedAt = System.currentTimeMillis(); inflight = 0; calls = 0; failed = 0; done = false
            AppHealth.screen = key
        }

        @Synchronized fun started(now: Long): Boolean {
            if (done || now - openedAt > 1_500) return false
            inflight++; calls++
            return true
        }

        @Synchronized fun finished(ok: Boolean) {
            if (done) return
            inflight--
            if (!ok) failed++
            if (inflight > 0) return
            done = true
            val ms = System.currentTimeMillis() - openedAt
            log("screen_load", screen = screen, detail = JSONObject().put("ms", ms).put("calls", calls).put("failed", failed))
        }
    }

    /** The person left a screen: how long they stayed on it. */
    fun screenTime(key: String, ms: Long) {
        if (ms < 300) return
        log("screen_time", screen = key, detail = JSONObject().put("ms", ms))
    }

    private val interceptor = Interceptor { chain ->
        val req = chain.request()
        val method = req.method
        val path = req.url.encodedPath
        val write = method != "GET" && method != "HEAD"
        if (SKIP.any { path.contains(it) }) return@Interceptor chain.proceed(req)
        if (!write) {
            val t0 = System.currentTimeMillis()
            val counted = ScreenLoad.started(t0)
            var r: Response? = null
            try {
                r = chain.proceed(req)   // offline is normal on a phone: only errors the server gave are kept for reads
                return@Interceptor r
            } finally {
                val ms = System.currentTimeMillis() - t0
                if (r != null) logFailure(method, path, r, null, ms)
                if (r != null && r.isSuccessful) slow(method, path, r.code, ms)
                if (counted) ScreenLoad.finished(r?.isSuccessful == true)
            }
        }
        val started = System.currentTimeMillis()
        var res: Response? = null
        var failure: Throwable? = null
        try {
            res = chain.proceed(req)
            return@Interceptor res
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            logFailure(method, path, res, failure, System.currentTimeMillis() - started)
            if (res?.isSuccessful == true) slow(method, path, res.code, System.currentTimeMillis() - started)
            log(nameFor(method, path), detail = JSONObject().apply {
                put("method", method)
                put("path", path.take(160))
                put("status", res?.code ?: 0)
                put("ok", res?.isSuccessful == true)
                if (res == null) put("offline", true)
                put("ms", System.currentTimeMillis() - started)
            })
        }
    }

    private val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            // screens load their parts in parallel: keep warm connections for all of them (no new TLS handshake each)
            .connectionPool(okhttp3.ConnectionPool(12, 5, TimeUnit.MINUTES))
            .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 12 })
            .addInterceptor(NetActivity.interceptor)
            .addInterceptor(Branches.interceptor)
            .addInterceptor(interceptor)
            .build()
    }

    /** The shared HTTP client: every write call made through it is logged. */
    val client: OkHttpClient get() = testClient ?: base

    /** Screenshot tests only: answers every call with sample data (never set in the app). */
    @androidx.annotation.VisibleForTesting
    var testClient: OkHttpClient? = null

    /** Builder sharing the pool + logging, for screens needing other timeouts. */
    fun builder(): OkHttpClient.Builder = client.newBuilder()
}
