package com.example.psbill.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Radius
import com.example.psbill.ui.theme.Space
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URLEncoder

/**
 * WhatsApp inbox, like the web (/api/v1/whatsapp/<pid>/inbox): chats filtered all / unread / not replied /
 * waiting on AGREE, a thread with the bot's and the team's replies, typing a reply, pausing the bot on a chat.
 */
@Composable
fun InboxScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    var filter by rememberSaveable { mutableStateOf("all") }
    var q by rememberSaveable { mutableStateOf("") }
    var chat by rememberSaveable { mutableStateOf<String?>(null) }
    val base = "/api/v1/whatsapp/${ctx.partnerId}/inbox"
    val list = rememberResource(api, "$base?filter=$filter" + if (q.isNotBlank()) "&q=" + URLEncoder.encode(q, "UTF-8") else "")
    if (chat != null) {
        BackHandler { chat = null; list.reload() }
        ThreadView(api, base, chat!!) { chat = null; list.reload() }
        return
    }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.sm),
            placeholder = { Text("Search name or number") }, leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true,
            shape = RoundedCornerShape(Radius.lg))
        val c = list.data.obj("counts")
        ChipTabs(listOf("all" to "All", "unread" to "Unread (${c.i("unread")})", "not_replied" to "Not replied (${c.i("not_replied")})",
            "consent" to "Waiting AGREE (${c.i("consent")})"), filter, { filter = it })
        Box(Modifier.weight(1f)) {
            ResourceList(list, spacing = 0.dp, contentPadding = PaddingValues(bottom = Space.xxxl)) { d ->
                val chats = d.arr("chats")
                if (chats.isEmpty()) item { EmptyNote("No chats here") }
                items(chats, key = { it.s("id") }) { ch ->
                    val last = ch.obj("last_message")
                    ListRow(ch.s("name").ifBlank { ch.s("number").ifBlank { "WhatsApp user" } },
                        subtitle = (if (last.s("direction") == "outbound") "You: " else "") + last.s("text").ifBlank { last.s("file") },
                        leading = { Avatar(ch.s("name").ifBlank { ch.s("number") }, size = 44.dp, color = AjiriwaColors.Secondary) },
                        trailing = {
                            Column(horizontalAlignment = Alignment.End) {
                                Text(Fmt.ago(ch.s("last_at")), style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
                                Spacer(Modifier.height(4.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (ch.b("bot_paused")) Icon(Icons.Filled.PauseCircle, "Bot paused", tint = AjiriwaColors.Warning, modifier = Modifier.size(18.dp))
                                    if (ch.i("unread") > 0) Box(Modifier.clip(CircleShape).background(AjiriwaColors.Success).padding(horizontal = 7.dp, vertical = 2.dp)) {
                                        Text("${ch.i("unread")}", color = Color.White, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }, onClick = { chat = ch.s("id") })
                    RowDivider(72.dp)
                }
            }
        }
    }
}

@Composable
private fun ThreadView(api: Api, base: String, chatId: String, onBack: () -> Unit) {
    val res = rememberResource(api, "$base/$chatId")
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val state = rememberLazyListState()
    val cust = res.data.obj("customer")
    val msgs = res.data.arr("messages").sortedBy { it.s("at") }
    LaunchedEffect(chatId) { runCatching { api.post("$base/$chatId/read") } }
    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) state.scrollToItem(msgs.size - 1) }
    fun act(path: String, body: JSONObject = JSONObject()) = scope.launch {
        busy = true
        runCatching { api.post("$base/$chatId/$path", body) }.onSuccess { res.reload() }
            .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
        busy = false
    }
    Column(Modifier.fillMaxSize()) {
        Surface(color = AjiriwaColors.Surface) {
            Row(Modifier.fillMaxWidth().padding(Space.sm), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = AjiriwaColors.TextPrimary) }
                Avatar(cust.s("name").ifBlank { cust.s("number") }, size = 36.dp, color = AjiriwaColors.Secondary)
                Spacer(Modifier.width(Space.sm))
                Column(Modifier.weight(1f)) {
                    Text(cust.s("name").ifBlank { cust.s("number").ifBlank { "WhatsApp user" } }, style = MaterialTheme.typography.titleSmall,
                        color = AjiriwaColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (cust.b("bot_paused")) "Bot paused – you answer" else "Bot answers", style = MaterialTheme.typography.labelSmall,
                        color = if (cust.b("bot_paused")) AjiriwaColors.Warning else AjiriwaColors.TextMuted)
                }
                if (cust.b("bot_paused")) TextButton(onClick = { act("resume") }, enabled = !busy) { Text("Resume bot") }
                else TextButton(onClick = { act("pause", JSONObject().put("hours", 12)) }, enabled = !busy) { Text("Pause bot") }
            }
        }
        if (cust.b("opted_out")) Box(Modifier.padding(Space.md)) { Banner("This customer opted out", "Messages to them are not sent.", Tone.Warn) }
        Box(Modifier.weight(1f)) {
            if (res.data == null) { if (res.loading) SkeletonScreen(0, 6) else ErrorState(res.error ?: "", res.reload) }
            else LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(Space.md), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(msgs, key = { it.s("id") }) { m -> Bubble(m) }
            }
        }
        Surface(color = AjiriwaColors.Surface) {
            Row(Modifier.fillMaxWidth().padding(Space.sm), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Reply on WhatsApp") }, maxLines = 4,
                    shape = RoundedCornerShape(Radius.xl))
                Spacer(Modifier.width(Space.sm))
                FilledIconButton(onClick = {
                    val t = text.trim(); if (t.isEmpty()) return@FilledIconButton
                    scope.launch {
                        busy = true
                        runCatching { api.post("$base/$chatId/reply", JSONObject().put("text", t)) }
                            .onSuccess { text = ""; res.reload() }.onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                        busy = false
                    }
                }, enabled = !busy && text.isNotBlank(), modifier = Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
            }
        }
    }
}

@Composable
private fun Bubble(m: JSONObject) {
    val out = m.s("direction") == "outbound"
    val color = when {
        !out -> AjiriwaColors.Surface
        m.s("by") == "team" -> AjiriwaColors.PrimaryContainer
        else -> AjiriwaColors.SecondaryContainer
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (out) Arrangement.End else Arrangement.Start) {
        Surface(color = color, shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = if (out) 16.dp else 4.dp, bottomEnd = if (out) 4.dp else 16.dp),
            modifier = Modifier.widthIn(max = 300.dp)) {
            Column(Modifier.padding(horizontal = Space.md, vertical = Space.sm)) {
                m.obj("file")?.let { f -> Text("📎 " + f.s("label").ifBlank { f.s("file_name") }, style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.Primary) }
                if (m.s("text").isNotBlank()) Text(m.s("text"), style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextPrimary)
                Text(listOfNotNull(Fmt.dateTime(m.s("at")), when (m.s("by")) { "bot" -> "bot"; "team" -> m.s("sent_by").ifBlank { "team" }; "auto" -> "auto"; else -> null },
                    m.s("status").takeIf { out && it.isNotBlank() }?.lowercase()).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall, color = if (m.s("error").isNotBlank()) AjiriwaColors.Danger else AjiriwaColors.TextMuted)
            }
        }
    }
}
