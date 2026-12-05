package com.example.psbill.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
    val asked by OpenRequests.waChat.collectAsState()
    LaunchedEffect(asked) { asked?.let { chat = it; OpenRequests.waChat.value = null } }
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
                var more by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.Filled.MoreVert, "More", tint = AjiriwaColors.TextSecondary) }
                    DropdownMenu(more, { more = false }) {
                        DropdownMenuItem(text = { Text("Bot answers their last messages again") }, leadingIcon = { Icon(Icons.Filled.Replay, null) },
                            onClick = { more = false; act("replay") })
                        DropdownMenuItem(text = { Text("Pause bot until I resume") }, leadingIcon = { Icon(Icons.Filled.PauseCircle, null) },
                            onClick = { more = false; act("pause", JSONObject().put("hours", 0)) })
                    }
                }
            }
        }
        if (cust.b("opted_out")) Box(Modifier.padding(Space.md)) { Banner("This customer opted out", "Messages to them are not sent.", Tone.Warn) }
        Box(Modifier.weight(1f)) {
            if (res.data == null) { if (res.loading) SkeletonScreen(0, 6) else ErrorState(res.error ?: "", res.reload) }
            else LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(Space.md), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(msgs, key = { it.s("id") }) { m -> Bubble(m, api, base) }
            }
        }
        val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
            uri ?: return@rememberLauncherForActivityResult
            scope.launch {
                busy = true
                runCatching {
                    val cr = context.contentResolver
                    val mime = cr.getType(uri) ?: "application/octet-stream"
                    val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { cr.openInputStream(uri)!!.use { it.readBytes() } }
                    if (bytes.size > 16 * 1024 * 1024) throw IllegalArgumentException("The file is over 16 MB")
                    val nameCol = cr.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                    api.upload("$base/$chatId/reply", bytes, nameCol ?: "file", mime, mapOf("text" to text.trim()))
                }.onSuccess { text = ""; res.reload() }.onFailure { Toast.makeText(context, it.message ?: "Not sent", Toast.LENGTH_LONG).show() }
                busy = false
            }
        }
        Surface(color = AjiriwaColors.Surface, shadowElevation = 6.dp) {
            Row(Modifier.fillMaxWidth().padding(Space.sm).imePadding(), verticalAlignment = Alignment.Bottom) {
                IconButton(onClick = { pick.launch("*/*") }, enabled = !busy && !cust.b("opted_out")) {
                    Icon(Icons.Filled.AttachFile, "Send a photo or file", tint = AjiriwaColors.TextSecondary)
                }
                TextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Reply on WhatsApp") }, maxLines = 5,
                    shape = RoundedCornerShape(24.dp),
                    colors = TextFieldDefaults.colors(focusedContainerColor = AjiriwaColors.SurfaceHigh, unfocusedContainerColor = AjiriwaColors.SurfaceHigh,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
                Spacer(Modifier.width(Space.sm))
                FilledIconButton(onClick = {
                    val t = text.trim(); if (t.isEmpty()) return@FilledIconButton
                    scope.launch {
                        busy = true
                        runCatching { api.post("$base/$chatId/reply", JSONObject().put("text", t)) }
                            .onSuccess { text = ""; res.reload() }.onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                        busy = false
                    }
                }, enabled = !busy && text.isNotBlank(), modifier = Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFF25D366), contentColor = Color.White)) {
                    if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                    else Icon(Icons.AutoMirrored.Filled.Send, "Send")
                }
            }
        }
    }
}

@Composable
private fun Bubble(m: JSONObject, api: Api, base: String) {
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
                m.obj("file")?.let { f -> WaFile(f, m.s("id"), api, base) }
                if (m.s("text").isNotBlank()) Text(m.s("text"), style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextPrimary)
                Text(listOfNotNull(Fmt.dateTime(m.s("at")), when (m.s("by")) { "bot" -> "bot"; "team" -> m.s("sent_by").ifBlank { "team" }; "auto" -> "auto"; else -> null },
                    m.s("status").takeIf { out && it.isNotBlank() }?.lowercase()).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall, color = if (m.s("error").isNotBlank()) AjiriwaColors.Danger else AjiriwaColors.TextMuted)
            }
        }
    }
}

/** A photo is shown in the bubble (loaded with the login), other files as a named chip; tap a photo for full screen. */
@Composable
private fun WaFile(f: JSONObject, messageId: String, api: Api, base: String) {
    val context = LocalContext.current
    val url = api.absolute("$base/messages/$messageId/file")
    var full by remember { mutableStateOf(false) }
    if (f.s("kind") == "image" || f.s("mimetype").startsWith("image/")) {
        val req = remember(url) {
            coil.request.ImageRequest.Builder(context).data(url).headers(api.authHeaders()).crossfade(true).build()
        }
        coil.compose.AsyncImage(req, f.s("label").ifBlank { "Photo" },
            Modifier.widthIn(max = 260.dp).heightIn(max = 300.dp).clip(RoundedCornerShape(12.dp))
                .clickableNoRipple { full = true },
            contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        if (full) androidx.compose.ui.window.Dialog({ full = false }, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black).clickableNoRipple { full = false }, contentAlignment = Alignment.Center) {
                coil.compose.AsyncImage(req, null, Modifier.fillMaxWidth(), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
            }
        }
        Spacer(Modifier.height(4.dp))
    } else Row(Modifier.clip(RoundedCornerShape(10.dp)).background(AjiriwaColors.SurfaceHigh).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(when (f.s("kind")) { "audio" -> Icons.Filled.Mic; "video" -> Icons.Filled.Movie; else -> Icons.Filled.Description }, null,
            tint = AjiriwaColors.Primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(f.s("file_name").ifBlank { f.s("label").ifBlank { "File" } }, style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.TextPrimary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun Modifier.clickableNoRipple(onClick: () -> Unit) = this.then(
    Modifier.clickable(interactionSource = null, indication = null, onClick = onClick))
