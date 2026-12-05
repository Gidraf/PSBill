package com.example.psbill.ui.screens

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

    Column(Modifier.fillMaxSize()) {
        ChipTabs(listOf("today" to "Today", "yesterday" to "Yesterday", "7" to "7 days", "30" to "30 days"), period, { period = it })
        if (items.size > 1) {
            ChipTabs(items.map { it.s("id") to it.s("name") }, picked, { picked = it })
        }
        Box(Modifier.weight(1f)) {
            if (list.data != null && items.isEmpty()) {
                EmptyNote("No shops or business lines yet", "Add them on the web: Staff logins -> Branches.")
            } else ResourceList(detail) { d ->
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
