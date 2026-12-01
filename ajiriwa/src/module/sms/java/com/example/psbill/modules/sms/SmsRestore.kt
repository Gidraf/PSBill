package com.example.psbill.modules.sms

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.example.psbill.core.RestoreBlocker
import com.example.psbill.core.RestoreWriter
import org.json.JSONObject

/**
 * Writes the business's data from the server back onto this phone (see core/PhoneRestore.kt). Each writer skips
 * what the phone already has, with the same keys the server uses (phone_dedupe.py): a contact by the last 9 digits
 * of its number, a call by number + start second + type, an SMS by number + text within 3 minutes. So a restore
 * can be run twice, and the normal sync uploading these rows again finds them already on the server.
 */
object SmsRestore {
    private const val SMS_WINDOW_MS = 3 * 60_000L

    private fun granted(c: Context, p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED

    private fun need(c: Context, msg: String, vararg perms: String): RestoreBlocker? {
        val missing = perms.filterNot { granted(c, it) }
        return if (missing.isEmpty()) null else RestoreBlocker(RestoreBlocker.PERMISSION, msg, missing)
    }

    fun digits9(phone: String?): String {
        val d = phone.orEmpty().filter { it.isDigit() }
        return if (d.length >= 9) d.takeLast(9) else d
    }

    /** "254712345678" -> "+254712345678" so the phone shows and dials it right; anything else unchanged. */
    private fun dialable(phone: String): String {
        val d = phone.filter { it.isDigit() }
        return if (d.length == 12 && d.startsWith("254") && !phone.startsWith("+")) "+$d" else phone
    }

    // ── contacts ─────────────────────────────────────────────────────────────
    private val contacts = object : RestoreWriter {
        override val key = "contacts"
        override val label = "Contacts"

        override fun blocker(context: Context) =
            need(context, "Allow Contacts to restore them", Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

        private fun existing(context: Context): MutableSet<String> {
            val out = mutableSetOf<String>()
            context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                while (c.moveToNext()) digits9(c.getString(0)).takeIf { it.isNotEmpty() }?.let { out += it }
            }
            return out
        }

        override fun write(context: Context, items: List<JSONObject>): Pair<Int, Int> {
            val have = existing(context)
            var written = 0
            var skipped = 0
            val ops = ArrayList<ContentProviderOperation>()
            fun flush() {
                if (ops.isEmpty()) return
                context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
                ops.clear()
            }
            for (it in items) {
                val phone = it.optString("phone")
                val d9 = digits9(phone)
                if (d9.length < 9 || d9 in have) { skipped++; continue }
                have += d9
                val name = it.optString("name").trim().takeIf { n -> n.isNotBlank() && n != "null" } ?: phone
                val back = ops.size
                ops += ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build()
                ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, back)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name).build()
                ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, back)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, dialable(phone))
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE).build()
                it.optString("nickname").takeIf { n -> n.isNotBlank() && n != "null" }?.let { nick ->
                    ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, back)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Nickname.NAME, nick).build()
                }
                written++
                if (ops.size >= 400) flush()   // a batch stays well under the provider's operation limit
            }
            flush()
            return written to skipped
        }
    }

    // ── call history ─────────────────────────────────────────────────────────
    private val calls = object : RestoreWriter {
        override val key = "calls"
        override val label = "Calls"

        override fun blocker(context: Context) =
            need(context, "Allow Call log to restore the call history", Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG)

        private fun type(t: String) = when (t.uppercase()) {
            "OUTGOING" -> CallLog.Calls.OUTGOING_TYPE
            "MISSED" -> CallLog.Calls.MISSED_TYPE
            "REJECTED" -> CallLog.Calls.REJECTED_TYPE
            else -> CallLog.Calls.INCOMING_TYPE
        }

        override fun write(context: Context, items: List<JSONObject>): Pair<Int, Int> {
            val ats = items.map { it.optLong("at") }.filter { it > 0 }
            if (ats.isEmpty()) return 0 to items.size
            val have = mutableSetOf<String>()
            context.contentResolver.query(CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE),
                "${CallLog.Calls.DATE} >= ? AND ${CallLog.Calls.DATE} <= ?",
                arrayOf((ats.min() - 1000).toString(), (ats.max() + 1000).toString()), null)?.use { c ->
                while (c.moveToNext()) have += "${digits9(c.getString(0))}|${c.getLong(1) / 1000}|${c.getInt(2)}"
            }
            val rows = mutableListOf<ContentValues>()
            var skipped = 0
            for (it in items) {
                val num = it.optString("number")
                val at = it.optLong("at")
                val t = type(it.optString("type"))
                val k = "${digits9(num)}|${at / 1000}|$t"
                if (num.isBlank() || at <= 0 || k in have) { skipped++; continue }
                have += k
                rows += ContentValues().apply {
                    put(CallLog.Calls.NUMBER, num)
                    put(CallLog.Calls.DATE, at)
                    put(CallLog.Calls.DURATION, it.optLong("duration_seconds"))
                    put(CallLog.Calls.TYPE, t)
                    put(CallLog.Calls.NEW, 0)
                    put(CallLog.Calls.IS_READ, 1)
                    it.optString("name").takeIf { n -> n.isNotBlank() && n != "null" }?.let { n -> put(CallLog.Calls.CACHED_NAME, n) }
                }
            }
            if (rows.isNotEmpty()) context.contentResolver.bulkInsert(CallLog.Calls.CONTENT_URI, rows.toTypedArray())
            return rows.size to skipped
        }
    }

    // ── SMS + M-Pesa (inbox and sent box) ────────────────────────────────────
    private class SmsWriter(override val key: String, override val label: String) : RestoreWriter {
        override fun blocker(context: Context): RestoreBlocker? {
            need(context, "Allow SMS to restore messages", Manifest.permission.READ_SMS)?.let { return it }
            val isDefault = runCatching { Telephony.Sms.getDefaultSmsPackage(context) == context.packageName }.getOrDefault(false)
            return if (isDefault) null else RestoreBlocker(RestoreBlocker.SMS_APP, "Make Ajiriwa the SMS app for a moment to restore $label")
        }

        private fun addr(a: String?) = digits9(a).takeIf { it.length == 9 } ?: a.orEmpty().trim().uppercase()

        override fun write(context: Context, items: List<JSONObject>): Pair<Int, Int> {
            blocker(context)?.let { throw IllegalStateException(it.message) }   // the user switched the SMS app back mid-way
            val ats = items.map { it.optLong("at") }.filter { it > 0 }
            if (ats.isEmpty()) return 0 to items.size
            // what the phone already holds around these messages: (number, text) -> dates
            val have = mutableMapOf<String, MutableList<Long>>()
            context.contentResolver.query(Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.DATE} >= ? AND ${Telephony.Sms.DATE} <= ?",
                arrayOf((ats.min() - SMS_WINDOW_MS).toString(), (ats.max() + SMS_WINDOW_MS).toString()), null)?.use { c ->
                while (c.moveToNext()) {
                    have.getOrPut("${addr(c.getString(0))}|${c.getString(1).orEmpty().trim()}") { mutableListOf() } += c.getLong(2)
                }
            }
            var written = 0
            var skipped = 0
            for (it in items) {
                val address = it.optString("address")
                val body = it.optString("body")
                val at = it.optLong("at")
                if (address.isBlank() || body.isBlank() || at <= 0) { skipped++; continue }
                val k = "${addr(address)}|${body.trim()}"
                val dates = have.getOrPut(k) { mutableListOf() }
                if (dates.any { d -> kotlin.math.abs(d - at) <= SMS_WINDOW_MS }) { skipped++; continue }
                val sent = it.optString("box") == "sent"
                val uri = if (sent) Telephony.Sms.Sent.CONTENT_URI else Telephony.Sms.Inbox.CONTENT_URI
                context.contentResolver.insert(uri, ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, address)
                    put(Telephony.Sms.BODY, body)
                    put(Telephony.Sms.DATE, at)
                    put(Telephony.Sms.DATE_SENT, at)
                    put(Telephony.Sms.READ, 1)
                    put(Telephony.Sms.SEEN, 1)
                    put(Telephony.Sms.TYPE, if (sent) Telephony.Sms.MESSAGE_TYPE_SENT else Telephony.Sms.MESSAGE_TYPE_INBOX)
                }) ?: throw IllegalStateException("The phone refused to save the SMS (is Ajiriwa still the SMS app?)")
                dates += at
                written++
            }
            return written to skipped
        }
    }

    val writers: List<RestoreWriter> = listOf(contacts, SmsWriter("sms", "SMS"), SmsWriter("mpesa", "M-Pesa SMS"), calls)
}
