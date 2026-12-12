package com.example.psbill.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors

/** Business dashboard (GET /api/v1/shop/analytics/dashboard): orders, revenue, buyers, recent orders. Same window as
 *  the web dashboard's default (today - 7 days .. today, Nairobi days) and the same `cards` numbers, so the two agree. */
@Composable
fun DashboardScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val (from, to) = remember { webWindow() }
    val res = rememberResource(api, "/api/v1/shop/analytics/dashboard?start_date=$from&end_date=$to")
    ResourceList(res) { a0 ->
        val a = a0.obj("cards") ?: a0   // totals live under "cards" (reading the top level showed nothing)
        val recent = a0.arr("recent_orders")
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${Fmt.day(from)} - ${Fmt.day(to)}", style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.TextSecondary)
                KpiRow {
                    KpiCard("Orders", Fmt.num(a.d("total_orders")), Modifier.weight(1f).fillMaxHeight(), hint = "not cancelled", icon = Icons.Filled.ShoppingCart, onClick = { ctx.navigateTo("orders") })
                    KpiCard("Sales", Fmt.kesShort(a.d("total_revenue")), Modifier.weight(1f).fillMaxHeight(),
                        hint = a.d("paid_revenue")?.let { "not cancelled · paid ${Fmt.kesShort(it)}" } ?: "not cancelled",
                        icon = Icons.Filled.Payments, accent = AjiriwaColors.Success)
                }
                KpiRow {
                    KpiCard("Customers", Fmt.num(a.d("total_customers")), Modifier.weight(1f).fillMaxHeight(), hint = "people who bought",
                        icon = Icons.Filled.People, accent = AjiriwaColors.Series[2], onClick = { ctx.navigateTo("customers") })
                    KpiCard("Pending", Fmt.num(recent.count { it.s("status").equals("PENDING", true) }.toDouble()), Modifier.weight(1f).fillMaxHeight(),
                        hint = "in recent orders", icon = Icons.Filled.Schedule, accent = AjiriwaColors.Warning)
                }
            }
        }
        item { SectionHeader("Recent orders", action = "All", onAction = { ctx.navigateTo("orders") }) }
        if (recent.isEmpty()) item { EmptyNote("No orders yet", "New orders show here.") }
        else item {
            AppCard(padding = 0.dp) {
                recent.forEachIndexed { i, o ->
                    val st = o.s("status", "PENDING").uppercase()
                    ListRow(o.s("whatsapp_name").ifBlank { o.s("user_phone", "Customer") }, subtitle = "#" + o.s("id").takeLast(6).uppercase(),
                        trailing = {
                            Column(horizontalAlignment = Alignment.End) {
                                Text(Fmt.kes(o.d("amount") ?: o.d("total_amount")), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                                Tag(st.lowercase().replaceFirstChar { it.uppercase() }, when (st) {
                                    "DELIVERED", "COMPLETED" -> AjiriwaColors.Success; "CANCELLED" -> AjiriwaColors.Danger; "PENDING" -> AjiriwaColors.Warning
                                    else -> AjiriwaColors.Primary })
                            }
                        })
                    if (i < recent.size - 1) RowDivider()
                }
            }
        }
    }
}

/** The web dashboard's default range: dayjs().subtract(7, 'day') .. today, as Nairobi dates. */
private fun webWindow(): Pair<String, String> {
    val z = java.time.ZoneId.of("Africa/Nairobi")
    val today = java.time.LocalDate.now(z)
    return today.minusDays(7).toString() to today.toString()
}
