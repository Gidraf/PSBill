package com.example.psbill.core

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * One way to call the CVPAP API from the new screens: JSON in, JSON out, the server's own words on errors
 * ("Only the business owner can do this." for 403 OWNER_ONLY), through the logged OkHttp client.
 */
/** [reason] = the server's own code word for the refusal ("LOW_WATER"), so a form can offer "Save anyway". */
class ApiException(message: String, val code: Int, val reason: String = "") : IOException(message)

class Api(private val ctx: ModuleContext) {
    private val http get() = ActivityLog.client
    private val json = "application/json; charset=utf-8".toMediaType()
    val pid get() = ctx.partnerId

    private fun url(path: String) = if (path.startsWith("http")) path else ctx.baseUrl + path

    suspend fun raw(path: String, method: String = "GET", body: JSONObject? = null): String = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url(path)).headers(ctx.headers())
        val rb = (body ?: JSONObject()).toString().toRequestBody(json)
        when (method) {
            "POST" -> b.post(rb); "PUT" -> b.put(rb); "PATCH" -> b.patch(rb); "DELETE" -> b.delete(rb)
        }
        http.newCall(b.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ApiException(errorText(text, r.code), r.code, runCatching { JSONObject(text).optString("code") }.getOrDefault(""))
            text
        }
    }

    /** multipart POST: one file + text fields (WhatsApp files, photos, logos). */
    suspend fun upload(path: String, bytes: ByteArray, fileName: String, mime: String, fields: Map<String, String> = emptyMap(),
                       fileField: String = "file"): JSONObject = withContext(Dispatchers.IO) {
        val mb = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart(fileField, fileName, bytes.toRequestBody(mime.toMediaType()))
        fields.forEach { (k, v) -> mb.addFormDataPart(k, v) }
        val req = Request.Builder().url(url(path)).headers(ctx.headers()).post(mb.build()).build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ApiException(errorText(text, r.code), r.code)
            parse(text)
        }
    }

    /** Authorization headers for image loaders (Coil) of protected files. */
    fun authHeaders(): okhttp3.Headers = ctx.headers()
    fun absolute(path: String) = url(path)

    suspend fun get(path: String): JSONObject = parse(raw(path))
    suspend fun post(path: String, body: JSONObject = JSONObject()): JSONObject = parse(raw(path, "POST", body))
    suspend fun put(path: String, body: JSONObject): JSONObject = parse(raw(path, "PUT", body))
    suspend fun patch(path: String, body: JSONObject): JSONObject = parse(raw(path, "PATCH", body))
    suspend fun delete(path: String, body: JSONObject? = null): JSONObject = parse(raw(path, "DELETE", body))

    companion object {
        fun parse(text: String): JSONObject {
            val t = text.trim()
            if (t.isEmpty()) return JSONObject()
            return if (t.startsWith("[")) JSONObject().put("data", JSONArray(t)) else JSONObject(t)
        }

        fun errorText(body: String, code: Int): String {
            val o = runCatching { JSONObject(body) }.getOrNull()
            val msg = o?.let {
                it.optString("message").takeIf { m -> m.isNotBlank() && m != "null" && !it.has("error") }
                    ?: it.optString("error").takeIf { m -> m.isNotBlank() && m != "null" && m != "OWNER_ONLY" }
                    ?: it.optJSONArray("errors")?.let { a -> a.optJSONObject(0)?.optString("error") ?: a.optString(0) }
            }
            return when {
                code == 403 -> msg ?: "Only the business owner can do this."
                code == 401 -> "Your sign-in has run out. Sign in again."
                !msg.isNullOrBlank() -> msg
                code >= 500 -> "The server had a problem ($code). Try again in a minute."
                else -> "Request failed ($code)"
            }
        }
    }
}

/** Last good answer per screen, kept on the phone so screens open instantly and still show something offline. */
object ApiCache {
    /** In memory too: going back to a screen draws its last answer in the first frame, no disk read. */
    private val mem = object : LinkedHashMap<String, Pair<JSONObject, Long>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<JSONObject, Long>>?) = size > 60
    }

    private fun file(context: Context, key: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, "api").apply { mkdirs() }, "$h.json")
    }

    fun read(context: Context, key: String): Pair<JSONObject, Long>? {
        synchronized(mem) { mem[key] }?.let { return it }
        return runCatching {
            val f = file(context, key)
            if (!f.exists()) null else (Api.parse(f.readText()) to f.lastModified()).also { synchronized(mem) { mem[key] = it } }
        }.getOrNull()
    }

    fun write(context: Context, key: String, body: String, parsed: JSONObject? = null) {
        parsed?.let { synchronized(mem) { mem[key] = it to System.currentTimeMillis() } }
        runCatching { file(context, key).writeText(body) }
    }

    /** Signing out removes every cached answer (another login must never see them). */
    fun clear(context: Context) {
        synchronized(mem) { mem.clear() }
        runCatching { File(context.cacheDir, "api").deleteRecursively() }
    }
}

/** A screen's data: what we have (fresh or cached), whether it is loading, the error, and how to reload. */
class Resource(
    val data: JSONObject?,
    val loading: Boolean,
    val error: String?,
    /** epoch ms of the cached copy shown while offline, null when [data] is fresh */
    val cachedAt: Long?,
    val reload: () -> Unit,
    /** true after a pull to refresh until it finished; a background refresh of a cached answer shows no spinner */
    val pulled: Boolean = false,
) {
    val refreshing get() = loading && data != null && pulled
    val firstLoad get() = loading && data == null
}

/**
 * Load [path] (GET), showing the cached copy first. Changes to [path] or [key] load again; [Resource.reload]
 * does too (pull to refresh). Pass path = null to wait (e.g. no partner yet).
 */
@Composable
fun rememberResource(api: Api, path: String?, vararg key: Any?): Resource {
    val context = LocalContext.current.applicationContext
    // per picked business: a cached copy of another shop must never show (Branches = X-Branch-Id)
    val cacheKey = path?.let { "${api.pid}|${Branches.current}|$it" }
    // the last answer is read while the screen is first drawn, so it shows at once (no skeleton flash)
    val first = remember(cacheKey) { cacheKey?.let { ApiCache.read(context, it) } }
    var data by remember(cacheKey) { mutableStateOf(first?.first) }
    var cachedAt by remember(cacheKey) { mutableStateOf(first?.second) }
    var loading by remember(cacheKey) { mutableStateOf(path != null) }
    var error by remember(cacheKey) { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(cacheKey, tick, *key) {
        if (path == null || cacheKey == null) return@LaunchedEffect
        loading = true
        try {
            val text = api.raw(path)
            val parsed = withContext(Dispatchers.Default) { Api.parse(text) }
            data = parsed
            cachedAt = null
            error = null
            withContext(Dispatchers.IO) { ApiCache.write(context, cacheKey, text, parsed) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not load"
        } finally {
            loading = false
            pulled = false
        }
    }
    return Resource(data, loading, error, cachedAt, { pulled = true; tick++ }, pulled)
}

/** Several resources as one: pull to refresh reloads them all; loading while any loads. */
fun Resource.with(vararg others: Resource): Resource =
    Resource(data, loading || others.any { it.loading }, error, cachedAt, { reload(); others.forEach { it.reload() } },
        pulled || others.any { it.pulled })

/** JSON helpers used by the screens. */
fun JSONObject?.s(k: String, def: String = ""): String = if (this == null || isNull(k)) def else optString(k, def)
fun JSONObject?.d(k: String): Double? = if (this == null || isNull(k) || !has(k)) null else optDouble(k).takeIf { !it.isNaN() }
fun JSONObject?.i(k: String, def: Int = 0): Int = if (this == null || isNull(k)) def else optInt(k, def)
fun JSONObject?.b(k: String): Boolean = this != null && !isNull(k) && optBoolean(k, false)
fun JSONObject?.obj(k: String): JSONObject? = if (this == null || isNull(k)) null else optJSONObject(k)
fun JSONObject?.arr(k: String): List<JSONObject> {
    val a = if (this == null || isNull(k)) null else optJSONArray(k)
    return if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}
fun JSONObject?.strings(k: String): List<String> {
    val a = if (this == null || isNull(k)) null else optJSONArray(k)
    return if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }
}
