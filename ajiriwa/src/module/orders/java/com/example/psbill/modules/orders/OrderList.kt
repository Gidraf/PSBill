package com.example.psbill.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.ui.components.AppCard
import com.example.psbill.ui.components.Fmt
import com.example.psbill.ui.components.PillChip
import com.example.psbill.ui.theme.AjiriwaColors
import org.json.JSONObject

/** The order list's row and filters. */

internal fun statusWord(status: String): String = when (status.uppercase()) {
    "ON_MY_WAY" -> "On my way"
    "DELIVERED AWAITING PAYMENTS" -> "Not paid yet"
    "PAYMENT_RECEIVED" -> "Paid"
    "CANCELLED", "CANCELED" -> "Cancelled"
    else -> status.ifBlank { "PENDING" }.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
}

internal fun statusChipColor(status: String): Color = when (status.uppercase()) {
    "DELIVERED", "COMPLETED", "PAID", "PAYMENT_RECEIVED" -> AjiriwaColors.Success
    "PENDING", "DELIVERED AWAITING PAYMENTS" -> AjiriwaColors.Warning
    "PROCESSING", "AWAITING_DELIVERY", "ON_MY_WAY" -> AjiriwaColors.PrimaryAccent
    "CANCELLED", "CANCELED", "FAILED" -> AjiriwaColors.Danger
    else -> AjiriwaColors.TextSecondary
}

/** One order: who and how much, what they took, when and whether it is paid. */
@Composable
internal fun OrderRow(order: JSONObject, onTap: () -> Unit, onMyWay: (@Composable () -> Unit)? = null) {
    val status = order.optString("status", "PENDING")
    val lines = orderLines(orderItems(order))
    val closed = status.uppercase() in setOf("CANCELLED", "CANCELED", "FAILED")
    AppCard(onClick = onTap, padding = 12.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(orderCustomer(order), Modifier.weight(1f), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold,
                fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(8.dp))
            Text(Fmt.kes(orderAmount(order)), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
        Spacer(Modifier.height(3.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (lines.isEmpty()) (if (closed) "No products" else "No products yet") else lines.joinToString(", "), Modifier.weight(1f),
                color = if (lines.isEmpty() && !closed) AjiriwaColors.Warning else AjiriwaColors.TextSecondary,
                fontWeight = if (lines.isEmpty() && !closed) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(8.dp))
            PillChip(statusWord(status), statusChipColor(status), showDot = false)
        }
        Spacer(Modifier.height(3.dp))
        MoneyLine(order)
        if (onMyWay != null) { Spacer(Modifier.height(8.dp)); onMyWay() }
    }
}

/** "Today 14:05 · Paid M-Pesa" */
@Composable
internal fun MoneyLine(order: JSONObject) {
    val paid = paidState(order)
    val time = orderTime(orderCreated(order))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(time + if (time.isNotEmpty() && paid != null) " · " else "", color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
        if (paid != null) Text(paid.first, color = if (paid.second) AjiriwaColors.Success else AjiriwaColors.Danger, fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Day chips (Today first: it is asked for the most) with the status beside them; From / To only for picked days. */
@Composable
internal fun OrderFilters(
    preset: String, from: String?, to: String?, onPreset: (String) -> Unit, onFrom: () -> Unit, onTo: () -> Unit,
    statuses: List<Pair<String, String>>, status: String, onStatus: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            FilterChip(selected = status.isNotBlank(), onClick = { open = true },
                label = { Text(if (status.isBlank()) "Status" else statuses.firstOrNull { it.first == status }?.second ?: "Status") },
                trailingIcon = { Icon(Icons.Filled.ArrowDropDown, "Choose status", Modifier.size(18.dp)) })
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                statuses.forEach { (value, label) -> DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onStatus(value) }) }
            }
        }
        listOf("" to "Any day", "today" to "Today", "yesterday" to "Yesterday", "week" to "7 days", "month" to "30 days", "custom" to "Pick a day")
            .forEach { (v, label) -> FilterChip(selected = preset == v, onClick = { onPreset(v) }, label = { Text(label) }) }
    }
    if (preset == "custom") Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onFrom, modifier = Modifier.weight(1f)) { Text("From ${from?.let { Fmt.day(it) } ?: "..."}", fontSize = 13.sp, maxLines = 1) }
        OutlinedButton(onClick = onTo, modifier = Modifier.weight(1f)) { Text("To ${to?.let { Fmt.day(it) } ?: "..."}", fontSize = 13.sp, maxLines = 1) }
    }
}

/** A calendar that opens on [day] (else on the shop's today) and gives back exactly the day that was tapped. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DayPicker(day: String?, ok: String, onClose: () -> Unit, onPick: (String) -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = pickerMillis(day ?: Fmt.today()))
    DatePickerDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(enabled = state.selectedDateMillis != null, onClick = {
            state.selectedDateMillis?.let { onPick(pickedDay(it)) }; onClose()
        }) { Text(ok) } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    ) { DatePicker(state = state) }
}

/** Why the list is empty, in words that name the filter. */
internal fun emptyOrdersText(preset: String, status: String, search: String): String {
    val what = if (status.isBlank() || status == "All") "No orders" else "No \"$status\" orders"
    val whenText = when (preset) { "today" -> " today yet"; "yesterday" -> " yesterday"; "week" -> " in the last 7 days"; "month" -> " in the last 30 days"; "custom" -> " on these days"; else -> "" }
    return what + (if (search.isNotBlank()) " for \"${search.trim()}\"" else "") + whenText + "."
}
