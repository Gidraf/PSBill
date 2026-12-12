package com.example.psbill.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import org.json.JSONObject

/**
 * All shops (owner): every shop side by side, each number its own (server GET /api/v1/branches/<pid>/overview,
 * same as the web's All shops page): orders, tanks, weather at the shop, delivery km, filters, meter, SMS phone,
 * feedback and customers drifting away. Reads only the server - the owner app asks for no permission.
 */
@Composable
fun AllShopsScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val res = rememberResource(api, "/api/v1/branches/${ctx.partnerId}/overview")
    ResourceList(res) { d ->
        val t = d.obj("totals")
        if (!d.b("has_branches")) item {
            Banner("One shop so far", "Add branches on the web (Staff logins -> Branches) to compare shops here.", Tone.Info)
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                KpiRow {
                    KpiCard("Orders today", Fmt.num(t.d("orders")), Modifier.weight(1f).fillMaxHeight(),
                        hint = Fmt.kes(t.d("amount")), icon = Icons.Filled.ShoppingCart)
                    KpiCard("To deliver", Fmt.num(t.d("open_orders")), Modifier.weight(1f).fillMaxHeight(),
                        hint = "${Fmt.num(t.d("km"), 1)} km driven", icon = Icons.Filled.LocalShipping, accent = AjiriwaColors.Series[2])
                }
                KpiRow {
                    KpiCard("Meters due", Fmt.num(t.d("meters_due")), Modifier.weight(1f).fillMaxHeight(),
                        hint = "SMS ${Fmt.num(t.d("sms_sent"))} sent", icon = Icons.Filled.Speed,
                        accent = if (t.i("meters_due") > 0) AjiriwaColors.Warning else AjiriwaColors.Success)
                    KpiCard("Drifting away", Fmt.num(t.d("lapsing")), Modifier.weight(1f).fillMaxHeight(),
                        hint = "rating ${t.d("feedback_avg")?.let { Fmt.num(it, 1) } ?: "-"}", icon = Icons.Filled.People)
                }
            }
        }
        d.arr("shops").forEach { c -> item(key = c.s("id").ifBlank { "all" }) { ShopCardView(c) } }
    }
}

@Composable
private fun ShopCardView(c: JSONObject) {
    AppCard {
        Text(c.s("name"), style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold)
        if (c.s("address").isNotBlank()) Text(c.s("address"), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        Spacer(Modifier.height(8.dp))
        val o = c.obj("orders")
        KeyValue("Orders today", if (o == null) "-" else "${Fmt.num(o.d("orders"))} · ${Fmt.kes(o.d("amount"))}" +
            (if (o.i("open") > 0) " · ${o.i("open")} to deliver" else ""))
        c.arr("tanks").forEach { tank ->
            listOf("storage", "purified").mapNotNull { tank.obj(it) }.filter { !it.b("none") }.forEach { s ->
                KeyValue(s.s("label"), "${Fmt.num(s.d("qty"))} L" + (s.d("pct")?.let { " (${Fmt.num(it)}%)" } ?: ""),
                    valueColor = if (s.b("low")) AjiriwaColors.Danger else AjiriwaColors.TextPrimary)
            }
        }
        val w = c.obj("weather")
        KeyValue("Weather", w?.s("text")?.ifBlank { null } ?: w?.d("tmax")?.let { "${Fmt.num(it)} C" } ?: "-")
        KeyValue("Deliveries", c.obj("delivery_km")?.let { "${Fmt.num(it.d("km"), 1)} km today" } ?: "-")
        val f = c.obj("filters")
        KeyValue("Filters", when {
            f == null -> "-"
            f.b("no_filters") -> "No filters"
            f.s("status") in setOf("due", "late") -> "Change due"
            f.d("due_in_hours") != null -> "OK, next in ${Fmt.num((f.d("due_in_hours") ?: 0.0) / 24)} days"
            else -> f.s("status")
        }, valueColor = if (f?.s("status") in setOf("due", "late")) AjiriwaColors.Warning else AjiriwaColors.TextPrimary)
        val m = c.obj("meter")
        KeyValue("Meter", when {
            m == null -> "-"
            m.i("meters") == 0 -> "No meter"
            m.i("due") > 0 -> "${m.i("due")} due · last ${Fmt.ago(m.s("last_at"))}"
            else -> "Read ${Fmt.ago(m.s("last_at"))}"
        }, valueColor = if ((m?.i("due") ?: 0) > 0) AjiriwaColors.Warning else AjiriwaColors.TextPrimary)
        val sms = c.obj("sms")
        KeyValue("SMS phone", if (sms == null) "-" else (if (sms.b("connected")) "Online" else "Offline") +
            " · ${sms.i("sent_today")} sent" + (if (sms.i("failed_today") > 0) ", ${sms.i("failed_today")} failed" else ""),
            valueColor = if (sms != null && !sms.b("connected")) AjiriwaColors.Danger else AjiriwaColors.TextPrimary)
        val fb = c.obj("feedback")
        KeyValue("Feedback", if (fb == null || fb.i("rated") == 0) "No ratings yet" else
            "${Fmt.num(fb.d("avg_rating"), 1)} / 5 from ${fb.i("rated")}" + (if (fb.i("negative") > 0) " · ${fb.i("negative")} unhappy" else ""))
        val ch = c.obj("churn")
        KeyValue("Customers", if (ch == null) "-" else "${ch.i("due_today")} expected · ${ch.i("waiting")} late · ${ch.i("lapsing")} 30+ days away")
    }
}
