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

/** Business dashboard (GET /api/v1/shop/analytics/dashboard): orders, revenue, buyers, recent orders. */
@Composable
fun DashboardScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val res = rememberResource(api, "/api/v1/shop/analytics/dashboard")
    ResourceList(res) { a ->
        val recent = a.arr("recent_orders")
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                KpiRow {
                    KpiCard("Orders", Fmt.num(a.d("total_orders")), Modifier.weight(1f).fillMaxHeight(), icon = Icons.Filled.ShoppingCart, onClick = { ctx.navigateTo("orders") })
                    KpiCard("Revenue", Fmt.kesShort(a.d("total_revenue")), Modifier.weight(1f).fillMaxHeight(), icon = Icons.Filled.Payments, accent = AjiriwaColors.Success)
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
