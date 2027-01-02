package com.example.psbill.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

/**
 * The key that opens this person's mailbox on the server (CVPAP mailbox.py). The server keeps the mailbox sign-in locked and
 * only this phone has the key; the password itself is never kept anywhere. In noBackupFilesDir: never part of a phone backup.
 */
object MailKey {
    private fun file(c: Context) = File(c.noBackupFilesDir, "mail_key")
    fun read(c: Context): String = runCatching { file(c).readText().trim() }.getOrDefault("")
    fun save(c: Context, key: String?) {
        runCatching { if (key.isNullOrBlank() || key == "null") file(c).delete() else file(c).writeText(key) }
    }
}

/** Work email calls. Answers are never cached on the phone (ApiCache is not used): mail is private. */
class MailApi(private val ctx: ModuleContext, private val app: Context) {
    /** attachments travel both ways: more time than the other screens */
    private val http by lazy { ActivityLog.client.newBuilder().readTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(120, java.util.concurrent.TimeUnit.SECONDS).build() }

    private fun request(path: String) = Request.Builder().url("${ctx.baseUrl}/api/v1/mail/$path").headers(ctx.headers())
        .header("X-Mail-Key", MailKey.read(app))

    private suspend fun <T> call(b: Request.Builder, read: (okhttp3.Response) -> T): T = withContext(Dispatchers.IO) {
        http.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) {
                val text = r.body?.string().orEmpty()
                throw ApiException(Api.errorText(text, r.code), r.code, runCatching { JSONObject(text).optString("code") }.getOrDefault(""))
            }
            read(r)
        }
    }

    suspend fun get(path: String, vararg q: Pair<String, Any?>): JSONObject {
        val query = q.filter { it.second != null && it.second != "" }.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second.toString(), "UTF-8")}" }
        return call(request(if (query.isEmpty()) path else "$path?$query")) { Api.parse(it.body?.string().orEmpty()) }
    }

    suspend fun post(path: String, body: JSONObject = JSONObject()): JSONObject =
        call(request(path).post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))) { Api.parse(it.body?.string().orEmpty()) }

    suspend fun open(password: String, address: String?) {
        val r = post("open", JSONObject().put("password", password).apply { if (!address.isNullOrBlank()) put("address", address) })
        MailKey.save(app, r.optString("key"))
    }

    suspend fun close() {
        runCatching { post("close") }
        MailKey.save(app, null)
    }

    suspend fun send(mail: JSONObject, files: List<Pair<String, ByteArray>>): JSONObject {
        if (files.isEmpty()) return post("send", mail)
        val mb = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("data", mail.toString())
        files.forEach { (name, bytes) -> mb.addFormDataPart("files", name, bytes.toRequestBody("application/octet-stream".toMediaType())) }
        return call(request("send").post(mb.build())) { Api.parse(it.body?.string().orEmpty()) }
    }

    /** One attachment into the app's own cache; the caller opens or shares it. */
    suspend fun file(folder: String, uid: Int, n: Int, name: String): File = call(
        request("file?folder=${URLEncoder.encode(folder, "UTF-8")}&uid=$uid&n=$n")) { r ->
        val dir = File(app.cacheDir, "reports/mail").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
        File(dir, safeName(name)).also { out -> r.body!!.byteStream().use { i -> out.outputStream().use { i.copyTo(it) } } }
    }

    companion object {
        /** A sender chooses the name: only letters, digits and . _ - stay, so it can never point outside the folder. */
        fun safeName(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "-").trimStart('.', '-').takeLast(80).ifBlank { "file" }

        /** The page a mail is shown in: no scripts run (WebView JavaScript is off too), pictures only when the server left them in. */
        fun page(html: String): String = "<!doctype html><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data: https:; style-src 'unsafe-inline'\">" +
            "<meta name=\"referrer\" content=\"no-referrer\"><style>body{font:16px/1.5 sans-serif;color:#1c2024;background:#fff;margin:12px;" +
            "overflow-wrap:anywhere}img{max-width:100%;height:auto}table{max-width:100%}blockquote{margin:8px 0;padding-left:12px;" +
            "border-left:3px solid #d5dae0}pre{white-space:pre-wrap}</style>$html"
    }
}
