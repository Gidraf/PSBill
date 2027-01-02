package com.example.psbill.ui.screens

import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

// ── Reports & downloads (GET /api/v1/stock/<pid>/reports/sales/export, CVPAP sales_export.py) ──────────────────

/** The sales report as a file (owner 2026-12-12): Excel (orders, payments, expenses + an Analytics sheet with VAT,
 *  TOT and net already worked out), a PDF summary or CSV orders, for the shop picked in the top bar (X-Branch-Id is
 *  added by the branch interceptor). Downloaded to the app's cache, then opened or shared (WhatsApp, email, Drive). */
@Composable
fun ReportsScreen(ctx: ModuleContext) {
    var tab by rememberSaveable { mutableStateOf("day") }
    Column(Modifier.fillMaxSize()) {
        ChipTabs(listOf("day" to "Day", "week" to "Week", "month" to "Month", "sales" to "Sales download", "email" to "By email"), tab, { tab = it })
        if (tab == "email") ReportByEmail(ctx)
        else if (tab != "sales") androidx.compose.runtime.key(tab) { PeriodReport(ctx, tab) }
        else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
            SalesDownloadCard(ctx)
        }
    }
}

private val WEEKDAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

/** The weekly report by email: day, time, from which address, to whom, and a test now (server: CVPAP report_mail.py). */
@Composable
private fun ReportByEmail(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { com.example.psbill.core.Api(ctx) }
    val scope = rememberCoroutineScope()
    val path = "/api/v1/mail-reports/${ctx.partnerId}"
    var d by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var emails by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    fun go(fn: suspend () -> Unit) {
        busy = true; error = null; note = null
        scope.launch { try { fn() } catch (e: Exception) { error = e.message ?: "Not saved" } finally { busy = false } }
    }
    fun show(x: JSONObject) { d = x; emails = x.strings("emails").joinToString(", ") }
    fun save(k: String, v: Any) = go { show(api.put(path, JSONObject().put(k, v))); note = "Saved" }
    LaunchedEffect(path) { go { show(api.get(path)) } }
    val x = d ?: run { if (error != null) ErrorState(error!!) { go { show(api.get(path)) } } else SkeletonScreen(kpis = 0); return }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        @Composable fun Line(label: String, k: String) = Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = AjiriwaColors.TextPrimary); Switch(x.b(k), { save(k, it) }, enabled = !busy)
        }
        Line("Send the weekly report by email", "weekly_enabled")
        Choice("Day", WEEKDAYS.mapIndexed { i, n -> i to n }, x.i("weekday"), !busy) { save("weekday", it) }
        Choice("Time", (0..23).map { it to "%02d:00".format(it) }, x.i("hour"), !busy) { save("hour", it) }
        Choice("From", listOf("" to "Ajiriwa's address") + x.strings("senders").map { it to it }, x.s("from_address"), !busy) { save("from_address", it) }
        if (x.strings("senders").isEmpty()) Text("Your own address shows here once your domain is ready.", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        Line("Add the sales report (PDF and Excel)", "attach_sales")
        SectionHeader("People who get it")
        val ids = x.strings("user_ids")
        x.arr("people").forEach { p ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(p.s("id") in ids, { on -> save("user_ids", org.json.JSONArray(if (on) ids + p.s("id") else ids - p.s("id"))) }, enabled = !busy)
                Text("${p.s("name")} (${p.s("email")})", color = AjiriwaColors.TextPrimary)
            }
        }
        OutlinedTextField(emails, { emails = it }, Modifier.fillMaxWidth(), label = { Text("Other emails, with a comma between") })
        OutlinedButton(onClick = { save("emails", org.json.JSONArray(emails.split(",").map { it.trim() }.filter { it.isNotEmpty() })) }, enabled = !busy) { Text("Save the emails") }
        Text("Goes to: ${x.strings("recipients").joinToString(", ").ifBlank { "nobody yet" }}", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        SectionHeader("Try it")
        OutlinedTextField(to, { to = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Send a test to") }, singleLine = true)
        error?.let { Banner("Problem", it, Tone.Bad) }
        note?.let { Banner(it, tone = Tone.Good) }
        PrimaryButton("Send a test now", enabled = to.contains("@"), busy = busy, onClick = {
            go {
                val r = api.post("$path/test", JSONObject().put("to", to))
                if (r.i("sent") < 1) throw IllegalStateException("The test could not be sent.")
                note = "Test sent. Look in the inbox of $to, and in Spam."
            }
        })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Choice(label: String, options: List<Pair<T, String>>, value: T, enabled: Boolean, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { if (enabled) open = it }) {
        OutlinedTextField(options.firstOrNull { it.first == value }?.second ?: options.first().second, {}, Modifier.fillMaxWidth().menuAnchor(), readOnly = true, enabled = enabled,
            label = { Text(label) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) })
        ExposedDropdownMenu(open, { open = false }) {
            options.forEach { (k, t) -> DropdownMenuItem(text = { Text(t) }, onClick = { open = false; if (k != value) onPick(k) }) }
        }
    }
}

internal val NAIROBI: TimeZone = TimeZone.getTimeZone("Africa/Nairobi")
internal fun ymd(c: Calendar): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = NAIROBI }.format(c.time)
internal fun nowNairobi(): Calendar = Calendar.getInstance(NAIROBI)

/** (from, to) Nairobi days, both included, for a preset key. */
internal fun presetRange(key: String): Pair<String, String> {
    val to = nowNairobi()
    val from = nowNairobi()
    when (key) {
        "today" -> Unit
        "yesterday" -> { to.add(Calendar.DAY_OF_YEAR, -1); from.add(Calendar.DAY_OF_YEAR, -1) }
        "7d" -> from.add(Calendar.DAY_OF_YEAR, -6)
        "month" -> from.set(Calendar.DAY_OF_MONTH, 1)
        "last_month" -> {
            from.add(Calendar.MONTH, -1); from.set(Calendar.DAY_OF_MONTH, 1)
            to.set(Calendar.DAY_OF_MONTH, 1); to.add(Calendar.DAY_OF_YEAR, -1)
        }
        "year" -> from.set(Calendar.DAY_OF_YEAR, 1)
    }
    return ymd(from) to ymd(to)
}

internal data class Fmt3(val key: String, val label: String, val mime: String, val hint: String)

internal val FORMATS = listOf(
    Fmt3("xlsx", "Excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "Orders, payments, expenses + Analytics: VAT, TOT, net, per day and product. Change a rate, it recalculates."),
    Fmt3("pdf", "PDF", "application/pdf", "A short summary to print or send"),
    Fmt3("csv", "CSV", "text/csv", "Plain order rows for any other program"),
)

@Composable
fun SalesDownloadCard(ctx: ModuleContext) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preset by rememberSaveable { mutableStateOf("7d") }
    var from by rememberSaveable { mutableStateOf(presetRange("7d").first) }
    var to by rememberSaveable { mutableStateOf(presetRange("7d").second) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var last by remember { mutableStateOf<Pair<File, String>?>(null) }

    fun pick(current: String, onPicked: (String) -> Unit) {
        val c = nowNairobi()
        runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = NAIROBI }.parse(current) }.getOrNull()?.let { c.time = it }
        DatePickerDialog(context, { _, y, m, d ->
            onPicked(String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d))
            preset = "custom"
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }

    AppCard {
        SectionHeader("Download sales report", subtitle = "Same numbers as the web: cancelled, failed and 'Before joining' orders are listed but not counted.")
        ChipTabs(listOf("today" to "Today", "yesterday" to "Yesterday", "7d" to "7 days", "month" to "This month",
            "last_month" to "Last month", "year" to "This year"), preset, { k ->
            preset = k; val r = presetRange(k); from = r.first; to = r.second
        })
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { pick(from) { from = it } }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.DateRange, null); Spacer(Modifier.width(Space.xs)); Text("From $from")
            }
            OutlinedButton(onClick = { pick(to) { to = it } }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.DateRange, null); Spacer(Modifier.width(Space.xs)); Text("To $to")
            }
        }
        Spacer(Modifier.height(Space.sm))
        FORMATS.forEach { f ->
            Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(f.label, style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                    Text(f.hint, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                }
                Spacer(Modifier.width(Space.sm))
                Button(enabled = busy == null, onClick = {
                    busy = f.key; error = null
                    scope.launch {
                        try {
                            val file = downloadReport(context, ctx, from, to, f.key)
                            last = file to f.mime
                            share(context, file, f.mime)
                        } catch (e: Exception) {
                            error = e.message ?: "Could not download the report"
                        } finally { busy = null }
                    }
                }) {
                    if (busy == f.key) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = Space.xxs, color = AjiriwaColors.TextPrimary)
                    else { Icon(Icons.Filled.Download, null); Spacer(Modifier.width(Space.xs)); Text("Get") }
                }
            }
        }
        error?.let { Spacer(Modifier.height(Space.sm)); Banner("Download failed", it, Tone.Bad) }
        last?.let { (file, mime) ->
            Spacer(Modifier.height(Space.sm))
            Banner("Saved ${file.name}", "Open it, or share it to WhatsApp, email or Drive.", Tone.Good)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), modifier = Modifier.padding(top = Space.sm)) {
                OutlinedButton(onClick = { open(context, file, mime) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null); Spacer(Modifier.width(Space.xs)); Text("Open")
                }
                OutlinedButton(onClick = { share(context, file, mime) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.Share, null); Spacer(Modifier.width(Space.xs)); Text("Share")
                }
            }
        }
    }
}

/** [kind] = sales | weekly (both have /reports/<kind>/export on the server). */
internal suspend fun downloadReport(context: Context, ctx: ModuleContext, from: String, to: String, fmt: String, kind: String = "sales"): File =
    withContext(Dispatchers.IO) {
        val url = "${ctx.baseUrl}/api/v1/stock/${ctx.partnerId}/reports/$kind/export?from=$from&to=$to&format=$fmt"
        val client = ActivityLog.client.newBuilder().readTimeout(120, TimeUnit.SECONDS).callTimeout(150, TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url(url).headers(ctx.headers()).build()).execute().use { r ->
            if (!r.isSuccessful) {
                val text = r.body?.string().orEmpty()
                val msg = runCatching { JSONObject(text).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
                throw IllegalStateException(when (r.code) { 403 -> "Only the owner can download this report."; else -> msg ?: "Could not make the report (${r.code})" })
            }
            val name = (r.header("X-Filename") ?: "$kind-$from-to-$to.$fmt").replace(Regex("[^A-Za-z0-9._-]"), "-")
            val dir = File(context.cacheDir, "reports").apply { mkdirs() }
            dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 7L * 86_400_000 }?.forEach { it.delete() }
            val out = File(dir, name)
            r.body?.byteStream()?.use { input -> out.outputStream().use { input.copyTo(it) } } ?: throw IllegalStateException("Empty file")
            out
        }
    }

private fun uriOf(context: Context, file: File) = FileProvider.getUriForFile(context, "${context.packageName}.reports", file)

internal fun share(context: Context, file: File, mime: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uriOf(context, file))
        putExtra(Intent.EXTRA_SUBJECT, file.nameWithoutExtension.replace('-', ' '))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "Share the report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

internal fun open(context: Context, file: File, mime: String) {
    val view = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uriOf(context, file), mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(view) }.onFailure {
        Toast.makeText(context, "No app on this phone opens this file - use Share", Toast.LENGTH_LONG).show()
    }
}
