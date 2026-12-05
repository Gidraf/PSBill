package com.example.psbill.modules.sms

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.example.psbill.core.Api
import com.example.psbill.core.ApiException
import com.example.psbill.core.arr
import com.example.psbill.core.d
import com.example.psbill.core.s
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** One conversation in the list. [key] is the last 9 digits of the number (or the sender name for M-PESA etc.). */
data class MsgThread(
    val key: String,
    val address: String,
    val name: String,
    val snippet: String,
    val at: Long,
    val unread: Int,
    val lastOut: Boolean,
    val count: Int,
    val customerId: String? = null,
)

/** One SMS or call inside a conversation. */
data class Msg(
    val id: String,
    val address: String,
    val body: String,
    val at: Long,
    val out: Boolean,
    /** server status (PENDING, SENT, FAILED ...) or phone box (sent, queued, failed) */
    val status: String = "",
    val call: Boolean = false,
    /** INCOMING, OUTGOING, MISSED, REJECTED */
    val callType: String = "",
    val seconds: Int = 0,
    val sending: Boolean = false,
)

/** A call log row for the Calls tab. */
data class CallRow(val id: String, val number: String, val name: String, val type: String, val at: Long, val seconds: Int, val sim: String = "")

/** Phone numbers in Kenya are compared on their last 9 digits; names (M-PESA, Safaricom) on themselves. */
fun numberKey(raw: String): String {
    val digits = raw.filter { it.isDigit() }
    return if (digits.length >= 7) digits.takeLast(9) else raw.trim().uppercase()
}

/** "0712 345 678" from 2547..., else as given. */
fun prettyNumber(raw: String): String {
    val d = raw.filter { it.isDigit() }
    val local = when {
        d.length == 12 && d.startsWith("254") -> "0" + d.substring(3)
        d.length == 9 && (d.startsWith("7") || d.startsWith("1")) -> "0$d"
        else -> return raw
    }
    return if (local.length == 10) "${local.substring(0, 4)} ${local.substring(4, 7)} ${local.substring(7)}" else local
}

fun isMoneySender(address: String) = address.contains("MPESA", true) || address.contains("M-PESA", true) ||
    address.equals("Safaricom", true) || address.contains("BANK", true) || address.contains("EQUITY", true) || address.contains("KCB", true)

/** Where the conversations come from: the phone itself (attendant phone with SMS access) or the server copy. */
interface MessageSource {
    val label: String
    suspend fun threads(query: String = ""): List<MsgThread>
    suspend fun messages(address: String): List<Msg>
    suspend fun calls(): List<CallRow>
    suspend fun markRead(address: String) {}
}

object Perm {
    fun has(c: Context, p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED
    fun readSms(c: Context) = has(c, Manifest.permission.READ_SMS)
    fun sendSms(c: Context) = has(c, Manifest.permission.SEND_SMS)
    fun calls(c: Context) = has(c, Manifest.permission.READ_CALL_LOG)
    fun contacts(c: Context) = has(c, Manifest.permission.READ_CONTACTS)
    fun isDefaultSms(c: Context) = runCatching { Telephony.Sms.getDefaultSmsPackage(c) == c.packageName }.getOrDefault(false)
}

/** Contact names from the phone book, cached for the session. */
object ContactNames {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun of(c: Context, number: String): String? {
        if (number.isBlank() || !Perm.contacts(c)) return null
        val k = numberKey(number)
        cache[k]?.let { return it.ifEmpty { null } }
        val name = runCatching {
            c.contentResolver.query(
                Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null,
            )?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        cache[k] = name.orEmpty()
        return name
    }
}

/** The phone's own SMS store + call log (as fast as the stock Messages app, works offline). */
class DeviceSource(private val c: Context) : MessageSource {
    override val label = "This phone"
    private val sms = Uri.parse("content://sms")

    override suspend fun threads(query: String): List<MsgThread> = withContext(Dispatchers.IO) {
        if (!Perm.readSms(c)) return@withContext emptyList()
        val byKey = LinkedHashMap<String, MsgThread>()
        val q = query.trim()
        c.contentResolver.query(sms, arrayOf("_id", "address", "body", "date", "type", "read"), null, null, "date DESC LIMIT 4000")?.use { cur ->
            while (cur.moveToNext()) {
                val addr = cur.getString(1) ?: continue
                val body = cur.getString(2).orEmpty()
                val k = numberKey(addr)
                val prev = byKey[k]
                val unread = if (cur.getInt(5) == 0 && cur.getInt(4) == 1) 1 else 0
                if (prev == null) {
                    byKey[k] = MsgThread(k, addr, "", body, cur.getLong(3), unread, cur.getInt(4) != 1, 1)
                } else byKey[k] = prev.copy(unread = prev.unread + unread, count = prev.count + 1)
            }
        }
        byKey.values.map { it.copy(name = ContactNames.of(c, it.address) ?: prettyNumber(it.address)) }
            .filter { q.isEmpty() || it.name.contains(q, true) || it.address.contains(q) || it.snippet.contains(q, true) }
    }

    override suspend fun messages(address: String): List<Msg> = withContext(Dispatchers.IO) {
        val k = numberKey(address)
        val out = ArrayList<Msg>()
        if (Perm.readSms(c)) {
            // address formats differ (07.., +2547.., 2547..): match on the last digits, then confirm
            val like = if (k.all { it.isDigit() }) "%$k" else address
            c.contentResolver.query(sms, arrayOf("_id", "address", "body", "date", "type", "status"),
                "address LIKE ?", arrayOf(like), "date ASC")?.use { cur ->
                while (cur.moveToNext()) {
                    val a = cur.getString(1) ?: continue
                    if (numberKey(a) != k) continue
                    val type = cur.getInt(4)
                    out += Msg("p" + cur.getLong(0), a, cur.getString(2).orEmpty(), cur.getLong(3), type != 1,
                        status = when (type) { 4, 6 -> "queued"; 5 -> "failed"; 2 -> "sent"; else -> "" })
                }
            }
        }
        if (Perm.calls(c)) calls(k, 200).forEach { r ->
            out += Msg("c" + r.id, r.number, "", r.at, r.type == "OUTGOING", call = true, callType = r.type, seconds = r.seconds)
        }
        out.sortedBy { it.at }
    }

    override suspend fun calls(): List<CallRow> = withContext(Dispatchers.IO) { calls(null, 300) }

    private fun calls(key: String?, limit: Int): List<CallRow> {
        if (!Perm.calls(c)) return emptyList()
        val rows = ArrayList<CallRow>()
        val sel = if (key != null && key.all { it.isDigit() }) "${CallLog.Calls.NUMBER} LIKE ?" else null
        val args = if (sel != null) arrayOf("%$key") else null
        runCatching {
            c.contentResolver.query(CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                sel, args, "${CallLog.Calls.DATE} DESC")?.use { cur ->
                while (cur.moveToNext() && rows.size < limit) {
                    val num = cur.getString(1).orEmpty()
                    val type = when (cur.getInt(3)) {
                        CallLog.Calls.OUTGOING_TYPE -> "OUTGOING"; CallLog.Calls.MISSED_TYPE -> "MISSED"
                        CallLog.Calls.REJECTED_TYPE -> "REJECTED"; CallLog.Calls.BLOCKED_TYPE -> "REJECTED"; else -> "INCOMING"
                    }
                    rows += CallRow(cur.getLong(0).toString(), num, cur.getString(2)?.takeIf { it.isNotBlank() } ?: ContactNames.of(c, num) ?: prettyNumber(num),
                        type, cur.getLong(4), cur.getInt(5))
                }
            }
        }
        return rows
    }

    /** Only the default SMS app may write the read flag. */
    override suspend fun markRead(address: String) {
        if (!Perm.isDefaultSms(c)) return
        withContext(Dispatchers.IO) {
            val k = numberKey(address)
            runCatching {
                c.contentResolver.update(Uri.parse("content://sms/inbox"), ContentValues().apply { put("read", 1); put("seen", 1) },
                    "read = 0 AND address LIKE ?", arrayOf(if (k.all { it.isDigit() }) "%$k" else address))
                c.contentResolver.notifyChange(sms, null)
            }
        }
    }
}

/** The server's copy of the business phones' SMS + calls (owner phones, or before SMS access is given). */
class ServerSource(private val api: Api) : MessageSource {
    override val label = "Business phones"
    private fun base(stream: String) = "/api/v1/mobile/${api.pid}/data/$stream"

    override suspend fun threads(query: String): List<MsgThread> {
        val q = if (query.isBlank()) "" else "&q=" + Uri.encode(query.trim())
        val r = api.get("${base("sms")}?group_by=phone&sort=newest&limit=150$q")
        return r.arr("groups").map { g ->
            val phone = g.s("phone").ifBlank { g.s("key") }
            MsgThread(numberKey(phone), phone, g.s("label").ifBlank { prettyNumber(phone) }.let { if (it == phone) prettyNumber(phone) else it },
                "${g.optInt("count")} messages", iso(g.s("last_at")), 0, g.optInt("out") > 0 && g.optInt("in") == 0, g.optInt("count"))
        }
    }

    override suspend fun messages(address: String): List<Msg> {
        val sms = api.get("${base("sms")}?group_key=phone&group=${Uri.encode(address)}&sort=oldest&limit=200").arr("items").map {
            Msg(it.s("id"), it.s("phone"), it.s("body"), iso(it.s("at")), it.s("type") == "out", status = it.s("status"))
        }
        val calls = runCatching {
            api.get("${base("calls")}?group_key=phone&group=${Uri.encode(address)}&sort=oldest&limit=100").arr("items").map {
                Msg(it.s("id"), it.s("phone"), "", iso(it.s("at")), it.s("type") == "OUTGOING", call = true,
                    callType = it.s("type").uppercase(), seconds = (it.d("amount") ?: 0.0).toInt())
            }
        }.getOrDefault(emptyList())
        return (sms + calls).sortedBy { it.at }
    }

    override suspend fun calls(): List<CallRow> = api.get("${base("calls")}?sort=newest&limit=200").arr("items").map {
        CallRow(it.s("id"), it.s("phone"), it.s("name").ifBlank { prettyNumber(it.s("phone")) }.let { n -> if (n == it.s("phone")) prettyNumber(n) else n },
            it.s("type").uppercase(), iso(it.s("at")), (it.d("amount") ?: 0.0).toInt(), it.s("status"))
    }

    companion object {
        fun iso(s: String): Long {
            if (s.isBlank()) return 0
            for (p in listOf("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'", "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ss")) {
                runCatching {
                    return SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s)!!.time
                }
            }
            return 0
        }
    }
}

/** Send one SMS: through the server's queue (so the owner sees it in the SMS engine); offline -> straight from the SIM. */
object SmsSend {
    suspend fun send(c: Context, api: Api, number: String, text: String): String {
        val body = JSONObject().put("recipient_phone", number).put("message_text", text)
        return try {
            api.post("/api/v1/kiosk/sms/send", body)
            "queued"
        } catch (e: ApiException) {
            throw e
        } catch (e: java.io.IOException) {
            if (!Perm.sendSms(c)) throw e
            direct(c, number, text)
            "sent"
        }
    }

    fun direct(c: Context, number: String, text: String) {
        val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) c.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
        val parts = sms.divideMessage(text)
        if (parts.size > 1) sms.sendMultipartTextMessage(number, null, parts, null, null)
        else sms.sendTextMessage(number, null, text, null, null)
        if (Perm.isDefaultSms(c)) runCatching {
            c.contentResolver.insert(Uri.parse("content://sms/sent"), ContentValues().apply {
                put("address", number); put("body", text); put("date", System.currentTimeMillis()); put("read", 1); put("type", 2)
            })
            c.contentResolver.notifyChange(Uri.parse("content://sms"), null)
        }
    }
}
