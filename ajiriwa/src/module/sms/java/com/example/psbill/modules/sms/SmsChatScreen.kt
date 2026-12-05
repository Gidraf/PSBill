package com.example.psbill.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.ui.theme.AjiriwaColors
import org.json.JSONObject

import androidx.compose.foundation.lazy.rememberLazyListState

@Composable
fun SmsChatScreen(
    sender: String,
    messages: List<JSONObject>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Queue a reply to [sender]; call the callback with true once accepted. Null hides the reply bar. */
    onSend: ((text: String, done: (Boolean) -> Unit) -> Unit)? = null,
    /** Text to start with (another app asked to send it). */
    draft: String = "",
) {
    var reply by remember(sender, draft) { mutableStateOf(draft) }
    var sending by remember { mutableStateOf(false) }
    var conversationTab by remember { mutableStateOf("ALL") } // ALL, CHATS, CALLS
    val listState = rememberLazyListState()

    // Deduplicate and sort chronologically
    val dedupedMessages = remember(messages) {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<JSONObject>()
        for (m in messages) {
            val bodyText = m.optString("body").ifBlank { m.optString("text") }
            // Extract M-Pesa txid if present
            val txidMatch = Regex("""\b([A-Z0-9]{10})\b""").find(bodyText)?.groupValues?.get(1)
            val key = txidMatch ?: m.optString("id").ifBlank { bodyText.take(40) }

            if (key.isNotBlank()) {
                if (seen.add(key)) {
                    result.add(m)
                }
            } else {
                result.add(m)
            }
        }
        result
    }

    val chatMessages = remember(dedupedMessages) {
        dedupedMessages.filter { !(it.optBoolean("is_call", false) || it.optString("direction") == "CALL" || it.has("call_type")) }
    }
    val callLogs = remember(dedupedMessages) {
        dedupedMessages.filter { it.optBoolean("is_call", false) || it.optString("direction") == "CALL" || it.has("call_type") }
    }
    val filteredMessages = remember(dedupedMessages, conversationTab) {
        when (conversationTab) {
            "CHATS" -> chatMessages
            "CALLS" -> callLogs
            else -> dedupedMessages
        }
    }

    LaunchedEffect(filteredMessages.size, conversationTab) {
        if (filteredMessages.isNotEmpty()) {
            listState.scrollToItem(filteredMessages.size - 1)
        }
    }

    Column(modifier.fillMaxSize().background(AjiriwaColors.Surface)) {
        // Chat Header
        Surface(
            color = AjiriwaColors.Surface,
            shadowElevation = 4.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = AjiriwaColors.Primary)
                    }
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(sender, color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text("${messages.size} total items", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                // Conversation Sub-Tabs
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        "ALL" to "All (${messages.size})",
                        "CHATS" to "💬 Chats (${chatMessages.size})",
                        "CALLS" to "📞 Call Logs (${callLogs.size})"
                    ).forEach { (key, label) ->
                        val sel = conversationTab == key
                        Surface(
                            color = if (sel) AjiriwaColors.SecondaryContainer else AjiriwaColors.SurfaceAlt,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.clickable { conversationTab = key }
                        ) {
                            Text(
                                label,
                                color = if (sel) AjiriwaColors.OnSecondaryContainer else AjiriwaColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }


        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(filteredMessages) { msg ->
                val isCall = msg.optBoolean("is_call", false) || msg.optString("direction") == "CALL" || msg.has("call_type")
                val body = msg.optString("body").ifBlank { msg.optString("text") }
                val date = msg.optLong("date", 0L)
                val timestampStr = msg.optString("timestamp")
                val receivedAt = msg.optString("received_at")
                val isMpesa = msg.optBoolean("is_mpesa", false)
                val mpesaAmt = msg.optDouble("mpesa_amount", 0.0)

                val dateStr = when {
                    date > 0 -> java.text.SimpleDateFormat("MMM dd, HH:mm", java.util.Locale.US).format(java.util.Date(date))
                    timestampStr.isNotBlank() -> timestampStr.take(16).replace("T", " ")
                    receivedAt.isNotBlank() -> receivedAt.take(16).replace("T", " ")
                    else -> ""
                }

                if (isCall) {
                    val callType = msg.optString("call_type", "INCOMING").uppercase()
                    val duration = msg.optInt("duration_seconds", 0)
                    val durText = if (duration > 60) "${duration / 60}m ${duration % 60}s" else if (duration > 0) "${duration}s" else ""

                    val (icon, label, color) = when (callType) {
                        "INCOMING" -> Triple("📥 📞", "Incoming Call${if (durText.isNotBlank()) " ($durText)" else ""}", AjiriwaColors.Success)
                        "OUTGOING" -> Triple("📤 📞", "Outgoing Call${if (durText.isNotBlank()) " ($durText)" else ""}", AjiriwaColors.Primary)
                        "MISSED" -> Triple("❌ 📞", "Missed Call", AjiriwaColors.Danger)
                        "REJECTED" -> Triple("🚫 📞", "Rejected Call", AjiriwaColors.Warning)
                        else -> Triple("📞", "Call Log${if (durText.isNotBlank()) " ($durText)" else ""}", AjiriwaColors.Primary)
                    }

                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Surface(
                            color = color.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.padding(vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(icon, fontSize = 12.sp)
                                Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                if (dateStr.isNotBlank()) {
                                    Text("• $dateStr", color = AjiriwaColors.TextSecondary, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                } else {
                    val isOutbound = msg.optString("direction") == "OUTBOUND"
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (isOutbound) Alignment.End else Alignment.Start
                    ) {
                        Surface(
                            color = if (isOutbound) AjiriwaColors.Primary.copy(alpha = 0.2f) else AjiriwaColors.SurfaceHigh,
                            shape = if (isOutbound) RoundedCornerShape(12.dp, 12.dp, 0.dp, 12.dp) else RoundedCornerShape(12.dp, 12.dp, 12.dp, 0.dp),
                            modifier = Modifier.widthIn(max = 300.dp)
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                if (isMpesa) {
                                    Surface(
                                        color = AjiriwaColors.Success.copy(alpha = 0.2f),
                                        shape = RoundedCornerShape(4.dp),
                                        modifier = Modifier.padding(bottom = 4.dp)
                                    ) {
                                        Text(
                                            "M-PESA ${if (mpesaAmt > 0) "KSh %.0f".format(mpesaAmt) else ""}".trim(),
                                            color = AjiriwaColors.Success,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(body, color = AjiriwaColors.TextPrimary, fontSize = 14.sp)
                            }
                        }
                        Text(
                            dateStr,
                            color = AjiriwaColors.TextSecondary,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp)
                        )
                    }
                }
            }
        }

        // Reply bar: sits under the list; the app root pads for the keyboard (edge-to-edge
        // safeDrawing), so it stays visible while typing and the list above shrinks and scrolls.
        if (onSend != null) {
            Surface(color = AjiriwaColors.SurfaceAlt, modifier = Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = reply,
                        onValueChange = { reply = it },
                        placeholder = { Text("Reply by SMS...", color = AjiriwaColors.TextMuted) },
                        modifier = Modifier.weight(1f).heightIn(max = 140.dp),
                        maxLines = 5,
                        shape = RoundedCornerShape(18.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AjiriwaColors.Primary,
                            unfocusedBorderColor = AjiriwaColors.Border,
                            focusedTextColor = AjiriwaColors.TextPrimary,
                            unfocusedTextColor = AjiriwaColors.TextPrimary
                        )
                    )
                    Button(
                        onClick = {
                            val text = reply.trim()
                            if (text.isNotEmpty()) {
                                sending = true
                                onSend(text) { ok -> sending = false; if (ok) reply = "" }
                            }
                        },
                        enabled = !sending && reply.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.Primary),
                        modifier = Modifier.padding(bottom = 4.dp)
                    ) {
                        if (sending) CircularProgressIndicator(Modifier.size(16.dp), color = AjiriwaColors.OnPrimary, strokeWidth = 2.dp)
                        else Text("Send", color = AjiriwaColors.OnPrimary, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
