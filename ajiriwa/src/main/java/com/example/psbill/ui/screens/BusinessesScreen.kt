package com.example.psbill.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Space
import org.json.JSONObject

/**
 * Businesses (= the web's Phones & Sync -> By business): pick a shop branch or business line and see its phones,
 * attendants and SMS / calls per phone. Server: GET /api/v1/mobile/<pid>/businesses[/<id>]?from=&to= (Nairobi days),
 * which uses the same branch rule as the top-bar picker, so the numbers equal the web's for the same business + days.
 * M-Pesa only comes back for owners.
 */
@Composable
fun BusinessesScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    var period by rememberSaveable { mutableStateOf("today") }
    val (from, to) = remember(period) { range(period) }
    val list = rememberResource(api, "/api/v1/mobile/${ctx.partnerId}/businesses?from=$from&to=$to")
    val items = list.data.arr("items")
    var picked by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(items.map { it.s("id") }) {
        if (items.isNotEmpty() && items.none { it.s("id") == picked }) {
            picked = items.firstOrNull { it.s("id") == Branches.current }?.s("id") ?: items[0].s("id")
        }
    }
    val detail = rememberResource(api, picked.ifBlank { null }?.let {
        "/api/v1/mobile/${ctx.partnerId}/businesses/$it?from=$from&to=$to" })
    // the attendants' phones' own records for the picked shop (branch_id wins over the top-bar X-Branch-Id)
    var stream by rememberSaveable { mutableStateOf("sms") }
    var device by rememberSaveable { mutableStateOf<String?>(null) }
    var deviceName by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(picked, stream, period) { device = null }
    val owner = detail.data.obj("totals")?.has("mpesa") == true
    val streams = buildList {
        add("sms" to "SMS"); add("calls" to "Calls"); if (owner) add("mpesa" to "M-Pesa"); add("usage" to "Usage"); add("contacts" to "Contacts")
    }
    val days = if (stream == "contacts") "" else "&from=$from&to=$to"
    val byPhone = rememberResource(api, picked.ifBlank { null }?.let {
        "/api/v1/mobile/${ctx.partnerId}/data/$stream?group_by=device&branch_id=$it$days" })
    val records = rememberResource(api, if (picked.isBlank() || device == null) null else
        "/api/v1/mobile/${ctx.partnerId}/data/$stream?group_key=device&group=${java.net.URLEncoder.encode(device, "UTF-8")}" +
            "&branch_id=$picked&limit=60&sort=newest$days")

    Column(Modifier.fillMaxSize()) {
        ChipTabs(listOf("today" to "Today", "yesterday" to "Yesterday", "7" to "7 days", "30" to "30 days"), period, { period = it })
        if (items.size > 1) {
            ChipTabs(items.map { it.s("id") to it.s("name") }, picked, { picked = it })
        }
        Box(Modifier.weight(1f)) {
            if (list.data != null && items.isEmpty()) {
                EmptyNote("No shops or business lines yet", "Add them on the web: Staff logins -> Branches.")
            } else ResourceList(detail.with(byPhone)) { d ->
                val t = d.obj("totals")
                val owner = t?.has("mpesa") == true
                val phones = d.arr("phones")
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (d.b("shared_phones")) Banner("${d.s("name")} shares every phone",
                            "It has no phone of its own, so these are the whole business's SMS and calls.", Tone.Info)
                        KpiRow {
                            KpiCard("SMS", Fmt.num(t.d("sms")), Modifier.weight(1f).fillMaxHeight(),
                                hint = "${Fmt.num(t.d("sms_in"))} in · ${Fmt.num(t.d("sms_out"))} out", icon = Icons.Filled.Sms)
                            KpiCard("Calls", Fmt.num(t.d("calls")), Modifier.weight(1f).fillMaxHeight(),
                                hint = "${Fmt.num(t.d("calls_in"))} in · ${Fmt.num(t.d("missed"))} missed", icon = Icons.Filled.Call,
                                accent = AjiriwaColors.Series[2])
                        }
                        KpiRow {
                            KpiCard("Phones", Fmt.num(phones.count { it.s("id").isNotBlank() }.toDouble()), Modifier.weight(1f).fillMaxHeight(),
                                hint = "${phones.count { it.b("online") }} online", icon = Icons.Filled.PhoneAndroid)
                            if (owner) KpiCard("M-Pesa in", Fmt.kesShort(t.d("mpesa_received")), Modifier.weight(1f).fillMaxHeight(),
                                hint = "${Fmt.num(t.d("mpesa"))} M-Pesa SMS", icon = Icons.Filled.Payments, accent = AjiriwaColors.Success)
                            else KpiCard("Attendants", Fmt.num(d.arr("staff").size.toDouble()), Modifier.weight(1f).fillMaxHeight(),
                                icon = Icons.Filled.Group)
                        }
                    }
                }
                item { SectionHeader("Phones", subtitle = "SMS and calls from each phone") }
                item {
                    AppCard(padding = 0.dp) {
                        if (phones.isEmpty()) EmptyNote("No phones in ${d.s("name")} yet")
                        phones.forEachIndexed { i, p -> PhoneRow(p, owner); if (i < phones.size - 1) RowDivider() }
                    }
                }
                item { SectionHeader("Attendants") }
                item {
                    val staff = d.arr("staff")
                    AppCard(padding = 0.dp) {
                        if (staff.isEmpty()) EmptyNote("No attendants in ${d.s("name")} yet", "Add them on the web: Staff logins -> Branches.")
                        staff.forEachIndexed { i, s ->
                            ListRow(s.s("name"), subtitle = s.s("email"), leading = { Avatar(s.s("name")) })
                            if (i < staff.size - 1) RowDivider()
                        }
                    }
                }
                item(key = "data-head") { SectionHeader("Phone records", subtitle = "What each attendant's phone uploaded") }
                item(key = "data-tabs") { ChipTabs(streams, stream, { stream = it }, Modifier.offset(x = (-16).dp)) }
                item(key = "data-phones") {
                    PhoneRecords(stream, byPhone, device, deviceName, records,
                        onPick = { k, n -> if (device == k) device = null else { device = k; deviceName = n } })
                }
                item {
                    Text("${Fmt.day(d.s("from"))}${if (d.s("from") != d.s("to")) " - " + Fmt.day(d.s("to")) else ""} · same as the web",
                        style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun PhoneRow(p: JSONObject, owner: Boolean) {
    val c = p.obj("counts")
    val who = if (p.s("id").isBlank()) "Sent by the system" else p.s("admin_name").ifBlank { "nobody signed in" }
    ListRow(p.s("name"), subtitle = who,
        meta = "SMS ${Fmt.num(c.d("sms_in"))} in · ${Fmt.num(c.d("sms_out"))} out   Calls ${Fmt.num(c.d("calls_in"))} in · " +
            "${Fmt.num(c.d("calls_out"))} out · ${Fmt.num(c.d("missed"))} missed",
        leading = { Icon(Icons.Filled.PhoneAndroid, null, tint = if (p.b("online")) AjiriwaColors.Success else AjiriwaColors.TextSecondary) },
        trailing = if (owner && c.d("mpesa_received") != null) ({
            Column(horizontalAlignment = Alignment.End) {
                Text(Fmt.kesShort(c.d("mpesa_received")), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                Text("M-Pesa", style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextSecondary)
            }
        }) else null)
}

/** Nairobi days, like the web's period buttons. */
private fun range(period: String): Pair<String, String> {
    val today = java.time.LocalDate.now(java.time.ZoneId.of("Africa/Nairobi"))
    return when (period) {
        "yesterday" -> today.minusDays(1).toString() to today.minusDays(1).toString()
        "7" -> today.minusDays(6).toString() to today.toString()
        "30" -> today.minusDays(29).toString() to today.toString()
        else -> today.toString() to today.toString()
    }
}

private fun streamWord(stream: String) = when (stream) {
    "sms" -> "SMS"; "calls" -> "calls"; "mpesa" -> "M-Pesa messages"; "usage" -> "usage records"; else -> "contacts"
}

/** Per phone: how many SMS / calls / M-Pesa / usage / contacts it uploaded; tap a phone for its latest records. */
@Composable
private fun PhoneRecords(stream: String, byPhone: Resource, device: String?, deviceName: String, records: Resource,
                         onPick: (String, String) -> Unit) {
    val groups = byPhone.data.arr("groups")
    val money = stream == "mpesa" || stream == "usage"
    AppCard(padding = 0.dp) {
        when {
            byPhone.data == null && byPhone.loading -> Box(Modifier.fillMaxWidth().padding(Space.lg), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            byPhone.data == null -> EmptyNote("Could not load", byPhone.error)
            groups.isEmpty() -> EmptyNote("No ${streamWord(stream)} from this shop's phones in these days")
            else -> {
                val t = byPhone.data.obj("totals")
                Text("${Fmt.num(t.d("count"))} ${streamWord(stream)}" + if (money) " · ${Fmt.kes(t.d("amount"))}" else "",
                    Modifier.padding(horizontal = Space.lg, vertical = Space.md),
                    style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.TextSecondary)
                groups.forEachIndexed { i, g ->
                    val key = g.s("key"); val open = device == key
                    ListRow(g.s("label").ifBlank { "Not from a phone" },
                        subtitle = buildString {
                            append("${Fmt.num(g.d("count"))}")
                            if (stream == "sms" || stream == "calls" || stream == "mpesa") append(" · ${g.i("in")} in · ${g.i("out")} out")
                            g.s("last_at").takeIf { it.isNotBlank() }?.let { append(" · last ${Fmt.ago(it)}") }
                        },
                        leading = { Icon(Icons.Filled.PhoneAndroid, null, tint = if (open) AjiriwaColors.Primary else AjiriwaColors.TextSecondary) },
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (money) Text(Fmt.kesShort(g.d("amount")), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                                Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = AjiriwaColors.TextMuted)
                            }
                        },
                        onClick = { onPick(key, g.s("label")) })
                    if (open) RecordList(stream, records, deviceName)
                    if (i < groups.size - 1) RowDivider()
                }
            }
        }
    }
}

@Composable
private fun RecordList(stream: String, records: Resource, deviceName: String) {
    val items = records.data.arr("items")
    Column(Modifier.fillMaxWidth().background(AjiriwaColors.SurfaceAlt).padding(vertical = Space.xs)) {
        when {
            records.data == null && records.loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(Space.lg))
            records.data == null -> Text(records.error ?: "Could not load", Modifier.padding(Space.lg), color = AjiriwaColors.Danger)
            items.isEmpty() -> Text("Nothing from $deviceName", Modifier.padding(Space.lg), color = AjiriwaColors.TextSecondary)
            else -> items.forEach { r -> RecordRow(stream, r) }
        }
        val total = records.data.i("total")
        if (total > items.size) Text("Latest ${items.size} of ${Fmt.num(total.toDouble())} · the web lists them all",
            Modifier.padding(horizontal = Space.lg, vertical = Space.sm), style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
    }
}

@Composable
private fun RecordRow(stream: String, r: JSONObject) {
    val type = r.s("type")
    val (icon, tint) = when (stream) {
        "sms" -> (if (type == "in") Icons.Filled.CallReceived else Icons.Filled.CallMade) to
            (if (type == "in") AjiriwaColors.Secondary else AjiriwaColors.Primary)
        "calls" -> when (type.uppercase()) {
            "MISSED", "REJECTED" -> Icons.Filled.PhoneMissed to AjiriwaColors.Danger
            "OUTGOING" -> Icons.Filled.CallMade to AjiriwaColors.Primary
            else -> Icons.Filled.CallReceived to AjiriwaColors.Secondary
        }
        "mpesa" -> Icons.Filled.Payments to (if (type == "RECEIVED") AjiriwaColors.Success else AjiriwaColors.Warning)
        "usage" -> Icons.Filled.Bolt to AjiriwaColors.Warning
        else -> Icons.Filled.Person to AjiriwaColors.TextSecondary
    }
    val sub = when (stream) {
        "calls" -> "${type.lowercase().replaceFirstChar { it.uppercase() }} · ${r.d("amount")?.let { secs(it) } ?: "0 s"}"
        "contacts" -> r.s("phone") + if (type == "customer") " · customer" else ""
        else -> r.s("body").replace('\n', ' ').take(140)
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.sm), verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp).padding(top = 2.dp))
        Spacer(Modifier.width(Space.sm))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r.s("name").ifBlank { r.s("phone") }, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextPrimary,
                    maxLines = 1, modifier = Modifier.weight(1f))
                if ((stream == "mpesa" || stream == "usage") && r.d("amount") != null)
                    Text(Fmt.kes(r.d("amount")), style = MaterialTheme.typography.titleSmall, color = tint)
            }
            if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary, maxLines = 3)
            Text(Fmt.dateTime(r.s("at")), style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
        }
    }
}

private fun secs(s: Double): String = if (s < 60) "${s.toInt()} s" else "${(s / 60).toInt()} min ${(s % 60).toInt()} s"
