package com.example.psbill.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingFlat
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Radius
import com.example.psbill.ui.theme.Space
import org.json.JSONObject

/**
 * One customer: who they are, call / message / WhatsApp, and what we learned (buying more or less, the next
 * expected day, usual amount and day, favourite, the house we learned from the delivery phone) -
 * GET /api/v1/water-board/<pid>/customers/<cid>/insight (any login of the business).
 */
@Composable
internal fun CustomerDetail(ctx: ModuleContext, c: JSONObject, onEdit: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val id = c.s("id")
    val name = c.s("full_name").ifBlank { c.s("contact_name").ifBlank { c.s("phone_display").ifBlank { c.s("phone").ifBlank { "Customer" } } } }
    val phone = c.s("phone")
    val insight = rememberResource(api, if (id.isBlank()) null else "/api/v1/water-board/${ctx.partnerId}/customers/$id/insight")
    val house = listOf(c.s("house_name"), c.s("house_number")).filter { it.isNotBlank() }.joinToString(", ")

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.xs, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = AjiriwaColors.TextPrimary) }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onEdit) { Icon(Icons.Filled.Edit, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Edit") }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Space.lg, end = Space.lg, bottom = Space.xxxl),
            verticalArrangement = Arrangement.spacedBy(Space.md)) {
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Avatar(name, size = 84.dp, color = AjiriwaColors.Primary)
                    Spacer(Modifier.height(Space.md))
                    Text(name, style = MaterialTheme.typography.headlineSmall, color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    val line2 = listOf(c.s("phone_display").ifBlank { phone }, c.s("nickname").takeIf { it.isNotBlank() }?.let { "\"$it\"" }.orEmpty())
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    if (line2.isNotBlank()) Text(line2, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextSecondary)
                    if (house.isNotBlank() || c.s("location_text").isNotBlank())
                        Text(listOf(house, c.s("location_text")).filter { it.isNotBlank() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted, textAlign = TextAlign.Center)
                }
            }
            if (phone.isNotBlank()) item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    QuickAction(Icons.Filled.Call, "Call", Modifier.weight(1f)) {
                        runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))) }
                    }
                    QuickAction(Icons.Filled.Sms, "Message", Modifier.weight(1f)) {
                        // our own Messages screen when it is in this build, else the phone's SMS app
                        if (CompiledModules.featureKeys.contains("sms") && com.example.psbill.core.AppFeatures.now.sms) { OpenRequests.smsThread.value = phone to ""; ctx.navigateTo("sms") }
                        else runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$phone"))) }
                    }
                    QuickAction(Icons.Filled.Chat, "WhatsApp", Modifier.weight(1f)) {
                        val d = phone.filter { it.isDigit() }.let { if (it.startsWith("0")) "254" + it.drop(1) else it }
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$d"))) }
                    }
                    val lat = c.s("location_lat"); val lng = c.s("location_lng")
                    if (com.example.psbill.core.AppFeatures.now.location) QuickAction(Icons.Filled.Directions, "Directions", Modifier.weight(1f), enabled = lat.isNotBlank() || insight.data.obj("location") != null) {
                        val l = insight.data.obj("location")
                        val (a, b) = if (lat.isNotBlank()) lat to lng else (l.d("lat")?.toString().orEmpty() to l.d("lng")?.toString().orEmpty())
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$a,$b"))) }
                            .onFailure { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$a,$b?q=$a,$b"))) } }
                    }
                }
            }
            val d = insight.data
            when {
                d == null && insight.loading -> item { SkeletonScreen(kpis = 2, rows = 2) }
                d == null && insight.error != null -> item { Banner("Could not load what we learned", insight.error, Tone.Warn, "Retry", insight.reload) }
                d != null -> {
                    item { TrendCard(d.obj("trend")) }
                    val preds = d.arr("prediction")
                    if (preds.isNotEmpty()) item { NextCard(preds) }
                    d.obj("profile")?.let { p -> item { ProfileCard(p) } }
                    if (com.example.psbill.core.AppFeatures.now.location) d.obj("location")?.let { l -> item { HouseCard(l, name) } }
                    if (d.obj("trend") == null && preds.isEmpty() && d.obj("profile") == null && d.obj("location") == null)
                        item { EmptyNote("Nothing learned yet", "After a few purchases we show how often they buy, the next day and their house.", Icons.Filled.Insights) }
                }
            }
            if (id.isNotBlank()) item {
                AppCard { SectionHeader("Their rating"); com.example.psbill.ui.FeedbackRating(ctx.baseUrl, ctx.headers, ctx.partnerId, customerId = id) }
            }
        }
    }
}

@Composable
private fun QuickAction(icon: ImageVector, label: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, modifier = modifier.height(72.dp), shape = RoundedCornerShape(Radius.lg),
        color = AjiriwaColors.PrimaryContainer.copy(alpha = if (enabled) 1f else 0.4f)) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, null, tint = AjiriwaColors.OnPrimaryContainer)
            Spacer(Modifier.height(4.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.OnPrimaryContainer)
        }
    }
}

private fun trendLook(t: String): Triple<ImageVector, Color, String> = when (t) {
    "up" -> Triple(Icons.AutoMirrored.Filled.TrendingUp, AjiriwaColors.Success, "Buying more")
    "down" -> Triple(Icons.AutoMirrored.Filled.TrendingDown, AjiriwaColors.Warning, "Buying less")
    "stopped" -> Triple(Icons.AutoMirrored.Filled.TrendingDown, AjiriwaColors.Danger, "Stopped buying")
    "new" -> Triple(Icons.Filled.FiberNew, AjiriwaColors.Primary, "New customer")
    "steady" -> Triple(Icons.AutoMirrored.Filled.TrendingFlat, AjiriwaColors.Primary, "Steady")
    else -> Triple(Icons.Filled.Remove, AjiriwaColors.TextMuted, "No purchases yet")
}

@Composable
private fun TrendCard(t: JSONObject?) {
    t ?: return
    val (icon, color, label) = trendLook(t.s("trend"))
    AppCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(Radius.md)), contentAlignment = Alignment.Center) {
                Surface(color = color.copy(alpha = 0.14f), modifier = Modifier.fillMaxSize()) {}
                Icon(icon, null, tint = color)
            }
            Spacer(Modifier.width(Space.md))
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary)
                val ch = t.d("change_pct")
                Text("${t.i("recent")} purchases in the last 30 days, ${t.i("before")} the 30 before" +
                    (ch?.let { " (${if (it >= 0) "+" else ""}${Fmt.pct(it)})" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
            }
        }
        val buckets = t.arr("buckets")
        if (buckets.isNotEmpty()) {
            Spacer(Modifier.height(Space.md))
            BarChart(buckets.map { b -> ChartPoint(Fmt.day(b.s("to")).substringAfter(' '), b.optDouble("amount", 0.0)) }, height = 120.dp)
            Text("Money spent per 30 days · ${t.i("total")} purchases since ${Fmt.day(t.s("first"))}",
                style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
        }
    }
}

@Composable
private fun NextCard(preds: List<JSONObject>) = AppCard {
    SectionHeader("Next purchase")
    preds.forEach { p ->
        val st = p.s("status")
        val (tone, word) = when (st) {
            "due_today" -> AjiriwaColors.Warning to "Due today"; "due_tomorrow" -> AjiriwaColors.Primary to "Due tomorrow"
            "overdue" -> AjiriwaColors.Danger to "Late"; "lapsed" -> AjiriwaColors.TextMuted to "Gone quiet"; else -> AjiriwaColors.Success to "Coming up"
        }
        Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${p.s("family").replaceFirstChar { it.uppercase() }} · ${Fmt.day(p.s("next_date"))}", style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                Text(listOfNotNull(p.d("gap_days")?.let { "every ${Fmt.num(it)} days" }, "${p.i("visits")} visits",
                    p.s("last_visit").takeIf { it.isNotBlank() }?.let { "last ${Fmt.day(it)}" }, p.s("weekday_habit").takeIf { it.isNotBlank() && it != "null" }?.let { "usually $it" })
                    .joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
            }
            Column(horizontalAlignment = Alignment.End) {
                Tag(word, tone)
                p.d("confidence")?.let { Text("${Fmt.pct(if (it <= 1) it * 100 else it)} sure", style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted) }
            }
        }
    }
}

@Composable
private fun ProfileCard(p: JSONObject) = AppCard {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SectionHeader("What we know") }
        p.d("known_pct")?.let { Ring((it / 100).toFloat(), size = 44.dp, center = Fmt.pct(it)) }
    }
    p.s("real_name").takeIf { it.isNotBlank() }?.let { KeyValue("Name from M-Pesa", it) }
    p.s("favourite").takeIf { it.isNotBlank() && it != "null" }?.let { KeyValue("Favourite", it) }
    p.d("usual_amount")?.let { KeyValue("Usual amount", Fmt.kes(it)) }
    p.s("usual_weekday").takeIf { it.isNotBlank() && it != "null" }?.let { KeyValue("Usual day", it) }
    p.d("usual_hour")?.let { KeyValue("Usual time", "%02d:00".format(it.toInt())) }
    p.d("every_days")?.let { KeyValue("Buys every", "${Fmt.num(it)} days") }
    p.obj("cash")?.s("text")?.takeIf { it.isNotBlank() }?.let { KeyValue("Money pattern", it) }
    p.d("months")?.let { KeyValue("Customer for", "${Fmt.num(it)} months") }
    val missing = p.strings("missing")
    if (missing.isNotEmpty()) Text("Still learning: " + missing.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted)
}

@Composable
private fun HouseCard(l: JSONObject, name: String) {
    val lat = l.d("lat"); val lng = l.d("lng")
    AppCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { SectionHeader("Their house", subtitle = "Learned from the delivery phone's stops") }
            Tag(if (l.b("saved")) "Sure" else "${l.i("confidence_pct")}% sure", if (l.b("saved")) AjiriwaColors.Success else AjiriwaColors.Warning)
        }
        if (lat != null && lng != null) {
            PinsMap(listOf(MapPin(lat, lng, name, AjiriwaColors.Primary, big = true)),
                Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(Radius.md)))
            Spacer(Modifier.height(Space.sm))
        }
        l.d("eta_minutes")?.let { KeyValue("From the shop", "${Fmt.num(it)} min") }
        l.d("stop_minutes")?.let { KeyValue("Usual stop", "${Fmt.num(it)} min") }
        KeyValue("Days seen there", "${l.i("days_hit")} of ${l.i("days")}")
        l.obj("bottle")?.let { b -> b.s("mode").takeIf { it.isNotBlank() && it != "null" }?.let {
            KeyValue("Bottle", if (it == "own") "Their own bottle (we pick it up)" else "Ours (we bring it full)")
        } }
    }
}
