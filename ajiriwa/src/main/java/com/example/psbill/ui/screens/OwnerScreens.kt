package com.example.psbill.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Space
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// ── Usage & airtime (GET /api/v1/mobile/<pid>/usage) ────────────────────────

/** Running costs read from the phones' SMS: electricity tokens, airtime, bundles, internet, SMS + call minutes. */
@Composable
fun UsageScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    var period by rememberSaveable { mutableStateOf("day") }
    val res = rememberResource(api, "/api/v1/mobile/${ctx.partnerId}/usage?period=$period")
    Column(Modifier.fillMaxSize()) {
        ChipTabs(listOf("day" to "Per day", "week" to "Per week", "month" to "Per month"), period, { period = it })
        Box(Modifier.weight(1f)) {
            ResourceList(res) { u ->
                val t = u.obj("totals")
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                        KpiRow {
                            KpiCard("Electricity", Fmt.kes(t.obj("electricity").d("spent")), Modifier.weight(1f).fillMaxHeight(),
                                hint = "${Fmt.num(t.obj("electricity").d("kwh"), 1)} kWh", icon = Icons.Filled.Bolt, accent = AjiriwaColors.Series[3])
                            KpiCard("Airtime", Fmt.kes(t.obj("airtime").d("bought")), Modifier.weight(1f).fillMaxHeight(),
                                hint = u.obj("balances")?.obj("airtime")?.let { "balance ${Fmt.kes(it.d("kes"))}" }, icon = Icons.Filled.PhoneAndroid)
                        }
                        KpiRow {
                            KpiCard("Bundles", Fmt.kes(t.obj("bundles").d("spent")), Modifier.weight(1f).fillMaxHeight(),
                                hint = "${Fmt.num(t.obj("bundles").d("data_mb"))} MB · ${Fmt.num(t.obj("bundles").d("sms"))} SMS", icon = Icons.Filled.Wifi, accent = AjiriwaColors.Series[1])
                            KpiCard("SMS sent", Fmt.num(t.obj("sms").d("sent")), Modifier.weight(1f).fillMaxHeight(),
                                hint = "${t.obj("sms").i("failed")} failed · ${t.obj("calls").i("out_minutes")} call min", icon = Icons.Filled.Sms, accent = AjiriwaColors.Series[2])
                        }
                    }
                }
                val buckets = u.arr("buckets")
                if (buckets.isNotEmpty()) item {
                    AppCard {
                        SectionHeader("Spending", subtitle = "electricity + airtime + bundles + internet")
                        BarChart(buckets.takeLast(14).map { b ->
                            val spent = (b.obj("electricity").d("spent") ?: 0.0) + (b.obj("airtime").d("bought") ?: 0.0) +
                                (b.obj("bundles").d("spent") ?: 0.0) + (b.obj("internet").d("spent") ?: 0.0)
                            ChartPoint(b.s("key").takeLast(5), spent)
                        }, format = { Fmt.kesShort(it) })
                    }
                }
                val meters = u.arr("meters")
                if (meters.isNotEmpty()) item {
                    AppCard {
                        SectionHeader("Electricity meters")
                        meters.forEach { m -> KeyValue(m.s("meter").ifBlank { "Meter" }, "${Fmt.kes(m.d("spent"))} · ${Fmt.num(m.d("kwh"), 1)} kWh" +
                            (m.d("kes_per_kwh")?.let { " · ${Fmt.num(it, 1)}/kWh" } ?: "")) }
                    }
                }
                val tokens = u.arr("recent_tokens")
                if (tokens.isNotEmpty()) item {
                    AppCard {
                        SectionHeader("Recent tokens")
                        tokens.take(8).forEach { k -> KeyValue("${Fmt.dateTime(k.s("at"))}  ${k.s("token")}", "${Fmt.num(k.d("kwh"), 1)} kWh · ${Fmt.kes(k.d("amount"))}") }
                    }
                }
                val m = t.obj("money")
                item {
                    AppCard {
                        SectionHeader("Money on the phone (M-Pesa)")
                        KeyValue("Received", Fmt.kes(m.d("received")), AjiriwaColors.Success)
                        KeyValue("Paid out", Fmt.kes(m.d("paid")))
                        KeyValue("Sent", Fmt.kes(m.d("sent")))
                        KeyValue("Withdrawn", Fmt.kes(m.d("withdrawn")))
                    }
                }
            }
        }
    }
}

// ── Staff logins (/api/v1/partner-setup/<pid>/water/staff, owner) ─────────────

@Composable
fun StaffScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val res = rememberResource(api, "/api/v1/partner-setup/${ctx.partnerId}/water/staff")
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<JSONObject?>(null) }
    ResourceList(res) { r ->
        val d = r.obj("data") ?: r
        item { Banner("Attendants sell, deliver and read the meter", "They do not see money reports, prices, staff or settings.", Tone.Info) }
        val list = d.arr("attendants")
        item {
            AppCard(padding = 0.dp) {
                SectionHeader("Attendants (${list.size})", Modifier.padding(horizontal = Space.lg), action = "Add", onAction = { adding = true })
                if (list.isEmpty()) Text("No attendants yet.", Modifier.padding(Space.lg), color = AjiriwaColors.TextSecondary)
                list.forEachIndexed { i, u ->
                    ListRow(u.s("name").ifBlank { u.s("username") }, subtitle = "@${u.s("username")}", meta = u.s("email").takeIf { !it.endsWith(".local") },
                        leading = { Avatar(u.s("name").ifBlank { u.s("username") }) })
                    if (i < list.size - 1) RowDivider(68.dp)
                }
            }
        }
        result?.let { out ->
            item {
                AppCard {
                    SectionHeader("Send them their link")
                    Text(out.s("share_text"), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    Spacer(Modifier.height(Space.md))
                    out.s("wa_link").takeIf { it.isNotBlank() }?.let { wa ->
                        PrimaryButton("Send on WhatsApp", { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(wa))) }, icon = Icons.Filled.Send)
                    }
                    TextButton(onClick = {
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, out.s("share_text")), "Share"))
                    }) { Text("Share another way") }
                }
            }
        }
    }
    if (adding) AlertDialog(
        onDismissRequest = { adding = false },
        title = { Text("Add an attendant") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(phone, { phone = it }, label = { Text("Phone (07…)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
                OutlinedTextField(email, { email = it }, label = { Text("Email (optional)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && name.isNotBlank() && phone.isNotBlank(), onClick = {
                scope.launch {
                    busy = true
                    runCatching { api.post("/api/v1/partner-setup/${ctx.partnerId}/water/staff", JSONObject().put("name", name).put("phone", phone).put("email", email)) }
                        .onSuccess { r -> result = r.obj("data") ?: r; adding = false; name = ""; phone = ""; email = ""; res.reload() }
                        .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                    busy = false
                }
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } },
    )
}

// ── Billing & tokens (/api/v1/billing/wallet, /invoices) ────────────────────

@Composable
fun BillingScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val wallet = rememberResource(api, "/api/v1/billing/wallet")
    val invoices = rememberResource(api, "/api/v1/billing/invoices")
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var topup by remember { mutableStateOf(false) }
    var amount by remember { mutableStateOf("100") }
    var phone by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    ResourceList(wallet) { r ->
        val w = r.obj("wallet")
        val perKsh = r.obj("rate")?.d("tokens_per_ksh") ?: 10.0
        item {
            AppCard {
                Text("Token balance", style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.TextSecondary)
                Text(Fmt.num(w.d("token_balance")), style = MaterialTheme.typography.displaySmall, color = AjiriwaColors.TextPrimary)
                Text("≈ ${Fmt.kes((w.d("token_balance") ?: 0.0) / perKsh)} · KES 1 = ${Fmt.num(perKsh)} tokens",
                    style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                Spacer(Modifier.height(Space.md))
                PrimaryButton("Top up with M-Pesa", { topup = true }, icon = Icons.Filled.Add)
            }
        }
        w?.obj("psbill")?.let { pb ->
            item {
                AppCard {
                    SectionHeader("Monthly plan")
                    pb.d("total")?.let { KeyValue("Next invoice", Fmt.kes(it), strong = true) }
                    pb.d("unpaid_total")?.takeIf { it > 0 }?.let { KeyValue("Unpaid", Fmt.kes(it), AjiriwaColors.Danger) }
                }
            }
        }
        val inv = invoices.data.arr("data")
        if (inv.isNotEmpty()) {
            item { SectionHeader("Invoices") }
            item {
                AppCard(padding = 0.dp) {
                    inv.forEachIndexed { i, v ->
                        val st = v.s("status")
                        ListRow(v.s("invoice_number").ifBlank { Fmt.day(v.s("period_start")) }, subtitle = Fmt.day(v.s("period_start")),
                            trailing = { Column(horizontalAlignment = Alignment.End) {
                                Text(Fmt.kes(v.d("total_amount")), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                                Tag(st, when { st == "PAID" -> AjiriwaColors.Success; v.b("overdue") -> AjiriwaColors.Danger; else -> AjiriwaColors.Warning })
                            } })
                        if (i < inv.size - 1) RowDivider()
                    }
                }
            }
        }
        val usage = r.arr("recent_usage")
        if (usage.isNotEmpty()) {
            item { SectionHeader("Recent token use") }
            item {
                AppCard(padding = 0.dp) {
                    usage.forEachIndexed { i, u ->
                        ListRow(u.s("item_name").ifBlank { u.s("usage_type").replace('_', ' ') }, meta = Fmt.dateTime(u.s("created_at")),
                            trailing = { Text(Fmt.num(u.d("amount")), color = if ((u.d("amount") ?: 0.0) < 0) AjiriwaColors.Danger else AjiriwaColors.Success) })
                        if (i < usage.size - 1) RowDivider()
                    }
                }
            }
        }
    }
    if (topup) AlertDialog(
        onDismissRequest = { topup = false },
        title = { Text("Top up tokens") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                Text("An M-Pesa prompt comes to this number. You enter your PIN on the phone.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(amount, { amount = it.filter(Char::isDigit) }, label = { Text("Amount (KES, from 50)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(phone, { phone = it }, label = { Text("M-Pesa number (2547…)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (amount.toIntOrNull() ?: 0) >= 50 && phone.length >= 10, onClick = {
                scope.launch {
                    busy = true
                    val p = phone.filter(Char::isDigit).let { if (it.startsWith("0")) "254" + it.drop(1) else it }
                    runCatching { api.post("/api/v1/billing/topup", JSONObject().put("amount_kes", amount.toInt()).put("phone", p)) }
                        .onSuccess { Toast.makeText(context, "Check the phone for the M-Pesa prompt", Toast.LENGTH_LONG).show(); topup = false; wallet.reload() }
                        .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                    busy = false
                }
            }) { Text("Send prompt") }
        },
        dismissButton = { TextButton(onClick = { topup = false }) { Text("Cancel") } },
    )
}

// ── Business settings (schema-driven, /api/v1/business-config/<pid>) ─────────

/**
 * The web's Settings hub: every section of the server's SCHEMA with its fields. Switches, numbers, text,
 * message templates, times and choices are edited here (PUT {changes}); lists and service tables are shown
 * read-only (edit them on the web).
 */
@Composable
fun BusinessSettingsScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val res = rememberResource(api, "/api/v1/business-config/${ctx.partnerId}")
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var q by rememberSaveable { mutableStateOf("") }
    var openSection by rememberSaveable { mutableStateOf<String?>(null) }
    var config by remember(res.data) { mutableStateOf(res.data.obj("config") ?: JSONObject()) }
    fun valueAt(path: String): Any? {
        var cur: Any? = config
        for (k in path.split('.')) cur = (cur as? JSONObject)?.opt(k)
        return cur
    }
    fun save(path: String, v: Any) = scope.launch {
        runCatching { api.put("/api/v1/business-config/${ctx.partnerId}", JSONObject().put("changes", JSONObject().put(path, v))) }
            .onSuccess { r -> r.obj("config")?.let { config = it }; Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
    }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.sm),
            placeholder = { Text("Search settings") }, leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true)
        Box(Modifier.weight(1f)) {
            ResourceList(res) { d ->
                val schema = d.optJSONArray("schema") ?: JSONArray()
                val sections = (0 until schema.length()).mapNotNull { schema.optJSONObject(it) }
                sections.forEach { sec ->
                    val fields = sec.arr("fields").filter { f ->
                        q.isBlank() || listOf(f.s("label"), f.s("keywords"), f.s("help"), sec.s("title")).any { it.contains(q, true) }
                    }
                    if (fields.isEmpty()) return@forEach
                    val expanded = q.isNotBlank() || openSection == sec.s("key")
                    item(key = sec.s("key")) {
                        AppCard(onClick = { openSection = if (openSection == sec.s("key")) null else sec.s("key") }) {
                            Text(sec.s("title"), style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary)
                            Text(sec.s("description"), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                            if (expanded) {
                                Spacer(Modifier.height(Space.sm))
                                fields.forEach { f -> SettingField(f, valueAt(f.s("path")), ctx.isOwner) { v -> save(f.s("path"), v) }; HorizontalDivider(color = AjiriwaColors.BorderVariant) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingField(f: JSONObject, value: Any?, canEdit: Boolean, onSave: (Any) -> Unit) {
    val label = f.s("label"); val help = f.s("help")
    Column(Modifier.fillMaxWidth().padding(vertical = Space.sm)) {
        when (f.s("type")) {
            "bool" -> Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextPrimary)
                    if (help.isNotBlank()) Text(help, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted)
                }
                Switch(checked = value == true, onCheckedChange = { onSave(it) }, enabled = canEdit)
            }
            "select" -> {
                Text(label, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextPrimary)
                val opts = f.optJSONArray("options") ?: JSONArray()
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    (0 until opts.length()).mapNotNull { opts.optJSONArray(it) }.forEach { o ->
                        val v = o.opt(0)
                        FilterChip(selected = value?.toString() == v?.toString(), enabled = canEdit, onClick = { onSave(v ?: "") }, label = { Text(o.optString(1)) })
                    }
                }
            }
            "int", "text", "template", "time" -> {
                var text by remember(value) { mutableStateOf(value?.takeIf { it != JSONObject.NULL }?.toString() ?: "") }
                val multi = f.s("type") == "template"
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(label) }, enabled = canEdit,
                    singleLine = !multi, minLines = if (multi) 3 else 1,
                    supportingText = if (help.isNotBlank()) ({ Text(help) }) else null,
                    keyboardOptions = KeyboardOptions(keyboardType = if (f.s("type") == "int") KeyboardType.Number else KeyboardType.Text),
                    trailingIcon = {
                        if (text != (value?.takeIf { it != JSONObject.NULL }?.toString() ?: "")) IconButton(onClick = {
                            onSave(if (f.s("type") == "int") (text.toIntOrNull() ?: 0) else text)
                        }) { Icon(Icons.Filled.Check, "Save", tint = AjiriwaColors.Primary) }
                    })
            }
            else -> {
                Text(label, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextPrimary)
                Text(when (value) { is JSONArray -> "${value.length()} items – edit on the web"; null, JSONObject.NULL -> "—"; else -> value.toString().take(120) },
                    style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted)
            }
        }
    }
}
