package com.example.psbill.modules.sms

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.psbill.core.Api
import com.example.psbill.core.ModuleContext
import com.example.psbill.core.arr
import com.example.psbill.core.rememberResource
import com.example.psbill.core.s
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Radius
import com.example.psbill.ui.theme.Space
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale


private val dayFmt get() = SimpleDateFormat("EEE d MMM", Locale.US)
private val clockFmt get() = SimpleDateFormat("HH:mm", Locale.US)

fun shortTime(ms: Long): String {
    if (ms <= 0) return ""
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = ms }
    return when {
        now.get(Calendar.YEAR) == then.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR) -> clockFmt.format(then.time)
        System.currentTimeMillis() - ms < 6L * 86_400_000 -> SimpleDateFormat("EEE", Locale.US).format(then.time)
        now.get(Calendar.YEAR) == then.get(Calendar.YEAR) -> SimpleDateFormat("d MMM", Locale.US).format(then.time)
        else -> SimpleDateFormat("d/M/yy", Locale.US).format(then.time)
    }
}

fun dayLabel(ms: Long): String {
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = ms }
    val diff = now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR)
    return if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR) && diff == 0) "Today"
    else if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR) && diff == 1) "Yesterday"
    else dayFmt.format(then.time)
}

fun duration(s: Int): String = if (s < 60) "${s}s" else "${s / 60}:${"%02d".format(s % 60)}"

/** Reload when the phone's SMS store or call log changes (new message, sent, read on another screen). */
@Composable
private fun PhoneChanges(onChange: () -> Unit) {
    val c = LocalContext.current
    val latest by rememberUpdatedState(onChange)
    DisposableEffect(Unit) {
        val obs = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(selfChange: Boolean) = latest() }
        runCatching { c.contentResolver.registerContentObserver(Uri.parse("content://sms"), true, obs) }
        runCatching { c.contentResolver.registerContentObserver(android.provider.CallLog.Calls.CONTENT_URI, true, obs) }
        onDispose { runCatching { c.contentResolver.unregisterContentObserver(obs) } }
    }
}

/**
 * Messages: the business phone's SMS and calls as a modern messenger (chats, calls, the gateway's sent queue),
 * readable on the phone itself or, without SMS access (owner phones), from the server copy.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessagesScreen(ctx: ModuleContext, askPermissions: () -> Unit, openEngine: () -> Unit) {
    val c = LocalContext.current
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    var phoneAccess by remember { mutableStateOf(Perm.readSms(c)) }
    var useServer by rememberSaveable { mutableStateOf(false) }
    val source: MessageSource = remember(phoneAccess, useServer) { if (phoneAccess && !useServer) DeviceSource(c) else ServerSource(api) }
    var tab by rememberSaveable { mutableStateOf("chats") }
    var open by remember { mutableStateOf<Pair<String, String>?>(null) }   // address, draft
    var newMsg by remember { mutableStateOf(false) }

    // a notification tap / "send SMS" from another app opens that chat
    val ask by com.example.psbill.core.OpenRequests.smsThread.collectAsState()
    LaunchedEffect(ask) { ask?.let { open = it; com.example.psbill.core.OpenRequests.smsThread.value = null } }
    val compose by com.example.psbill.SmsCompose.pending.collectAsState()
    LaunchedEffect(compose) {
        compose?.let { (n, b) -> if (n.isNotBlank()) open = n to b else newMsg = true; com.example.psbill.SmsCompose.pending.value = null }
    }
    LaunchedEffect(Unit) { phoneAccess = Perm.readSms(c) }

    AnimatedContent(open, transitionSpec = {
        if (targetState != null) (slideInHorizontally { it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 6 } + fadeOut())
        else (slideInHorizontally { -it / 6 } + fadeIn()) togetherWith (slideOutHorizontally { it / 3 } + fadeOut())
    }, label = "messages") { thread ->
        if (thread != null) {
            BackHandler { open = null }
            ThreadScreen(ctx, api, source, thread.first, thread.second, onBack = { open = null })
        } else Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = Space.lg, end = Space.sm, top = Space.sm), verticalAlignment = Alignment.CenterVertically) {
                ChipTabs(listOf("chats" to "Chats", "calls" to "Calls", "queue" to "Sent by the system"), tab, { tab = it }, Modifier.weight(1f))
                IconButton(onClick = openEngine) { Icon(Icons.Filled.Tune, "SMS engine settings", tint = AjiriwaColors.TextSecondary) }
            }
            if (phoneAccess && ctx.isOwner && tab != "queue") Row(Modifier.padding(horizontal = Space.lg, vertical = Space.xs)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(!useServer, { useServer = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("This phone") }
                    SegmentedButton(useServer, { useServer = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("All business phones") }
                }
            }
            if (!phoneAccess && !ctx.isOwner) Box(Modifier.padding(horizontal = Space.lg, vertical = Space.xs)) {
                Banner("Allow SMS access", "See and answer this phone's messages here.", Tone.Warn, "Allow", askPermissions)
            } else if (phoneAccess && !Perm.isDefaultSms(c) && !useServer) Box(Modifier.padding(horizontal = Space.lg, vertical = Space.xs)) {
                Banner("Make Ajiriwa your SMS app", "New messages then ring here and open the chat when tapped.", Tone.Info, "Set", askPermissions)
            }
            Box(Modifier.weight(1f)) {
                when (tab) {
                    "chats" -> ChatList(source, onOpen = { open = it to "" })
                    "calls" -> CallList(source, onOpen = { open = it to "" })
                    else -> QueueList(api)
                }
                if (tab == "chats" && ctx.canSendSms) ExtendedFloatingActionButton(
                    onClick = { newMsg = true },
                    icon = { Icon(Icons.Filled.Edit, null) }, text = { Text("New message") },
                    containerColor = AjiriwaColors.Primary, contentColor = AjiriwaColors.OnPrimary,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(Space.lg),
                )
            }
        }
    }
    if (newMsg) NewMessageSheet(source, onDismiss = { newMsg = false }, onPick = { newMsg = false; open = it to "" })
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ChatList(source: MessageSource, onOpen: (String) -> Unit) {
    val c = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var threads by remember(source) { mutableStateOf<List<MsgThread>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<MsgThread?>(null) }
    if (source is DeviceSource) PhoneChanges { tick++ }
    LaunchedEffect(source, query, tick) {
        loading = true
        runCatching { source.threads(query) }.onSuccess { threads = it; error = null }.onFailure { error = it.message }
        loading = false
    }
    Column(Modifier.fillMaxSize()) {
        SearchField(query, { query = it }, "Search messages and people")
        val list = threads
        when {
            list == null && error != null -> ErrorState(error!!) { tick++ }
            list == null -> SkeletonScreen(kpis = 0, rows = 8)
            list.isEmpty() -> EmptyNote(if (query.isBlank()) "No messages yet" else "Nothing matches \"$query\"", null, Icons.Filled.Forum)
            else -> RefreshBox(loading && threads != null, { tick++ }) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                    items(list, key = { it.key }) { t ->
                        ThreadRow(t, Modifier.animateItem().combinedClickable(onClick = { onOpen(t.address) }, onLongClick = { menu = t }))
                    }
                }
            }
        }
    }
    menu?.let { t ->
        ModalBottomSheet(onDismissRequest = { menu = null }, containerColor = AjiriwaColors.Surface) {
            Text(t.name, style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary, modifier = Modifier.padding(horizontal = Space.xl))
            Text(prettyNumber(t.address), color = AjiriwaColors.TextSecondary, modifier = Modifier.padding(horizontal = Space.xl))
            Spacer(Modifier.height(Space.md))
            SheetAction(Icons.Filled.Call, "Call") { dial(c, t.address); menu = null }
            SheetAction(Icons.Filled.ContentCopy, "Copy number") { copy(c, t.address); menu = null }
            SheetAction(Icons.AutoMirrored.Filled.Send, "Open chat") { onOpen(t.address); menu = null }
            Spacer(Modifier.height(Space.xxxl))
        }
    }
}

@Composable
private fun ThreadRow(t: MsgThread, modifier: Modifier) {
    val money = isMoneySender(t.address)
    Row(modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = Space.lg, vertical = Space.sm), verticalAlignment = Alignment.CenterVertically) {
        if (money) Box(Modifier.size(48.dp).clip(CircleShape).background(AjiriwaColors.Success.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Payments, null, tint = AjiriwaColors.Success)
        } else Avatar(t.name, size = 48.dp, color = avatarColor(t.key))
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (t.unread > 0) FontWeight.Bold else FontWeight.SemiBold, color = AjiriwaColors.TextPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(shortTime(t.at), style = MaterialTheme.typography.labelSmall,
                    color = if (t.unread > 0) AjiriwaColors.Primary else AjiriwaColors.TextMuted)
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text((if (t.lastOut) "You: " else "") + t.snippet.replace('\n', ' '), Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (t.unread > 0) AjiriwaColors.TextPrimary else AjiriwaColors.TextSecondary,
                    fontWeight = if (t.unread > 0) FontWeight.Medium else FontWeight.Normal)
                if (t.unread > 0) {
                    Spacer(Modifier.width(Space.sm))
                    Box(Modifier.clip(CircleShape).background(AjiriwaColors.Primary).padding(horizontal = 7.dp, vertical = 2.dp)) {
                        Text("${t.unread}", color = AjiriwaColors.OnPrimary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

fun avatarColor(key: String): Color = AjiriwaColors.Series[(key.hashCode() and 0x7fffffff) % AjiriwaColors.Series.size]

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, hint: String) {
    TextField(value, onChange, Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.sm),
        placeholder = { Text(hint) }, singleLine = true, shape = RoundedCornerShape(28.dp),
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = { if (value.isNotEmpty()) IconButton({ onChange("") }) { Icon(Icons.Filled.Close, "Clear") } },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = AjiriwaColors.SurfaceHigh, unfocusedContainerColor = AjiriwaColors.SurfaceHigh,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ))
}

@Composable
private fun SheetAction(icon: ImageVector, label: String, onClick: () -> Unit) =
    ListRow(label, leading = { Icon(icon, null, tint = AjiriwaColors.Primary) }, onClick = onClick)

fun dial(c: Context, number: String) = runCatching {
    c.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

fun copy(c: Context, text: String) {
    (c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("text", text))
    Toast.makeText(c, "Copied", Toast.LENGTH_SHORT).show()
}

// ── calls ──────────────────────────────────────────────────────────────────

@Composable
private fun CallList(source: MessageSource, onOpen: (String) -> Unit) {
    val c = LocalContext.current
    var calls by remember(source) { mutableStateOf<List<CallRow>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var filter by rememberSaveable { mutableStateOf("all") }
    var tick by remember { mutableIntStateOf(0) }
    if (source is DeviceSource) PhoneChanges { tick++ }
    LaunchedEffect(source, tick) { runCatching { source.calls() }.onSuccess { calls = it; error = null }.onFailure { error = it.message } }
    val list = calls
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = Space.lg, vertical = Space.sm)) {
            ChipTabs(listOf("all" to "All", "MISSED" to "Missed", "INCOMING" to "Incoming", "OUTGOING" to "Outgoing"), filter, { filter = it })
        }
        when {
            list == null && error != null -> ErrorState(error!!) { tick++ }
            list == null -> SkeletonScreen(kpis = 0, rows = 8)
            else -> {
                val shown = list.filter { filter == "all" || it.type == filter || (filter == "MISSED" && it.type == "REJECTED") }
                if (shown.isEmpty()) EmptyNote("No calls", null, Icons.Filled.Call)
                else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xxxl)) {
                    var last = ""
                    shown.forEach { r ->
                        val day = dayLabel(r.at)
                        if (day != last) { last = day; item(key = "d$day") { DayHeader(day) } }
                        item(key = "c" + r.id) { CallItem(r, onCall = { dial(c, r.number) }, onOpen = { onOpen(r.number) }) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayHeader(day: String) = Text(day.uppercase(), style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.TextMuted,
    modifier = Modifier.padding(start = Space.lg, top = Space.lg, bottom = Space.xs))

fun callLook(type: String): Triple<ImageVector, Color, String> = when (type) {
    "OUTGOING" -> Triple(Icons.AutoMirrored.Filled.CallMade, AjiriwaColors.Primary, "Outgoing")
    "MISSED" -> Triple(Icons.AutoMirrored.Filled.CallMissed, AjiriwaColors.Danger, "Missed")
    "REJECTED" -> Triple(Icons.Filled.CallEnd, AjiriwaColors.Danger, "Declined")
    else -> Triple(Icons.AutoMirrored.Filled.CallReceived, AjiriwaColors.Success, "Incoming")
}

@Composable
private fun CallItem(r: CallRow, onCall: () -> Unit, onOpen: () -> Unit) {
    val (icon, color, label) = callLook(r.type)
    ListRow(
        r.name,
        subtitle = "$label · ${clockFmt.format(r.at)}" + (if (r.seconds > 0) " · ${duration(r.seconds)}" else ""),
        leading = { Avatar(r.name, size = 44.dp, color = avatarColor(numberKey(r.number))) },
        trailing = {
            Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
            IconButton(onClick = onCall) { Icon(Icons.Filled.Call, "Call ${r.name}", tint = AjiriwaColors.Primary) }
        },
        onClick = onOpen,
    )
}

// ── sent by the system (gateway queue) ─────────────────────────────────────

@Composable
private fun QueueList(api: Api) {
    var status by rememberSaveable { mutableStateOf("") }
    val res = rememberResource(api, "/api/v1/kiosk/sms/queue?page=1&limit=60" + (if (status.isNotBlank()) "&status=$status" else ""))
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = Space.lg, vertical = Space.sm)) {
            ChipTabs(listOf("" to "All", "PENDING" to "Waiting", "SENT" to "Sent", "FAILED" to "Failed", "SCHEDULED" to "Scheduled", "CANCELLED" to "Not sent"),
                status, { status = it })
        }
        Box(Modifier.weight(1f)) {
            ResourceList(res) { r ->
                val rows = r.arr("items")
                if (rows.isEmpty()) item { EmptyNote("Nothing here", "Receipts, reminders and replies the system sends from this phone show here.") }
                items(rows, key = { it.s("id") }) { m ->
                    val st = m.s("status").uppercase()
                    AppCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(prettyNumber(m.s("recipient_phone")), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                            Tag(statusWord(st), statusColor(st))
                        }
                        Spacer(Modifier.height(Space.xs))
                        Text(m.s("message_text"), style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(Space.xs))
                        Text(listOfNotNull(Fmt.dateTime(m.s("sent_at").ifBlank { m.s("created_at") }), m.s("triggered_by").takeIf { it.isNotBlank() }).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
                        m.s("last_error").takeIf { it.isNotBlank() && st != "SENT" }?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.Danger)
                        }
                    }
                }
            }
        }
    }
}

fun statusWord(st: String) = when (st) {
    "PENDING", "PROCESSING" -> "Waiting"; "SENT", "DELIVERED" -> "Sent"; "FAILED", "EXPIRED" -> "Failed"
    "CANCELLED" -> "Not sent"; "SCHEDULED", "REVIEW", "AWAITING_APPROVAL" -> "Scheduled"; else -> st.lowercase().replaceFirstChar { it.uppercase() }
}

fun statusColor(st: String) = when (st) {
    "SENT", "DELIVERED" -> AjiriwaColors.Success; "FAILED", "EXPIRED" -> AjiriwaColors.Danger
    "CANCELLED" -> AjiriwaColors.TextMuted; else -> AjiriwaColors.Warning
}

// ── new message ────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewMessageSheet(source: MessageSource, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var number by remember { mutableStateOf("") }
    var people by remember { mutableStateOf<List<MsgThread>>(emptyList()) }
    LaunchedEffect(number) { people = runCatching { source.threads(number) }.getOrDefault(emptyList()).filter { !isMoneySender(it.address) }.take(30) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = AjiriwaColors.Surface, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text("New message", style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary, modifier = Modifier.padding(horizontal = Space.xl))
        OutlinedTextField(number, { number = it }, Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.md),
            label = { Text("Name or phone number") }, singleLine = true, shape = RoundedCornerShape(Radius.md),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
            trailingIcon = {
                val digits = number.filter { it.isDigit() }
                if (digits.length >= 9) IconButton({ onPick(number.trim()) }) { Icon(Icons.AutoMirrored.Filled.Send, "Write to $number", tint = AjiriwaColors.Primary) }
            })
        val digits = number.filter { it.isDigit() }
        if (digits.length >= 9) ListRow("Write to ${prettyNumber(number.trim())}", leading = { Icon(Icons.Filled.Edit, null, tint = AjiriwaColors.Primary) },
            onClick = { onPick(number.trim()) })
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
            items(people, key = { it.key }) { t ->
                ListRow(t.name, subtitle = prettyNumber(t.address), leading = { Avatar(t.name, size = 40.dp, color = avatarColor(t.key)) }, onClick = { onPick(t.address) })
            }
        }
        Spacer(Modifier.height(Space.xxxl))
    }
}

// ── one conversation ──────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ThreadScreen(ctx: ModuleContext, api: Api, source: MessageSource, address: String, draft: String, onBack: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val name = remember(address) { ContactNames.of(c, address) ?: prettyNumber(address) }
    var msgs by remember(address, source) { mutableStateOf<List<Msg>?>(null) }
    var pending by remember(address) { mutableStateOf<List<Msg>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var text by remember(address) { mutableStateOf(draft) }
    var sending by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    if (source is DeviceSource) PhoneChanges { tick++ }
    LaunchedEffect(address, source, tick) {
        runCatching { source.messages(address) }.onSuccess { list ->
            msgs = list; error = null
            // the sent copy reached the phone's sent box: drop the "sending" bubble
            pending = pending.filter { p -> list.none { it.out && it.body == p.body && it.at >= p.at - 60_000 } }
        }.onFailure { error = it.message }
    }
    LaunchedEffect(address) { source.markRead(address); SmsNotify.cancel(c, address) }
    val all = (msgs.orEmpty() + pending)
    LaunchedEffect(all.size) { if (all.isNotEmpty()) listState.animateScrollToItem(0) }

    Column(Modifier.fillMaxSize().background(AjiriwaColors.Canvas)) {
        Surface(color = AjiriwaColors.Surface, shadowElevation = 1.dp) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.xs, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = AjiriwaColors.TextPrimary) }
                Avatar(name, size = 40.dp, color = avatarColor(numberKey(address)))
                Spacer(Modifier.width(Space.md))
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (name != prettyNumber(address)) Text(prettyNumber(address), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                }
                if (!isMoneySender(address)) IconButton(onClick = { dial(c, address) }) { Icon(Icons.Filled.Call, "Call", tint = AjiriwaColors.Primary) }
                IconButton(onClick = { copy(c, address) }) { Icon(Icons.Filled.ContentCopy, "Copy number", tint = AjiriwaColors.TextSecondary) }
            }
        }
        Box(Modifier.weight(1f)) {
            when {
                msgs == null && error != null -> ErrorState(error!!) { tick++ }
                msgs == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                all.isEmpty() -> EmptyNote("Say hello", "Your first message to $name starts the chat.", Icons.Filled.Forum)
                else -> {
                    // newest first + reverseLayout: opens at the bottom like every messenger
                    val rows = remember(all) { buildRows(all.sortedBy { it.at }).asReversed() }
                    LazyColumn(Modifier.fillMaxSize(), state = listState, reverseLayout = true,
                        contentPadding = PaddingValues(horizontal = Space.md, vertical = Space.md), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        items(rows, key = { it.key }) { row ->
                            when (row) {
                                is Row_.Day -> DayChip(row.label)
                                is Row_.Item -> if (row.m.call) CallPill(row.m) else Bubble(row.m, row.first, Modifier.combinedClickable(onClick = {}, onLongClick = { copy(c, row.m.body) }))
                            }
                        }
                    }
                }
            }
        }
        if (ctx.canSendSms && !isMoneySender(address)) Composer(text, { text = it }, sending) {
            val body = text.trim()
            if (body.isEmpty()) return@Composer
            sending = true
            val p = Msg("tmp" + System.nanoTime(), address, body, System.currentTimeMillis(), true, sending = true)
            pending = pending + p
            text = ""
            scope.launch {
                runCatching { SmsSend.send(c, api, address, body) }
                    .onSuccess { st -> if (st == "sent") tick++ }
                    .onFailure { e ->
                        pending = pending - p
                        text = body
                        Toast.makeText(c, e.message ?: "Not sent", Toast.LENGTH_LONG).show()
                    }
                sending = false
            }
        } else if (isMoneySender(address)) Text("You cannot reply to this sender.", Modifier.fillMaxWidth().padding(Space.lg),
            color = AjiriwaColors.TextMuted, style = MaterialTheme.typography.bodySmall)
    }
}

private sealed class Row_(val key: String) {
    class Day(val label: String) : Row_("d$label")
    class Item(val m: Msg, val first: Boolean) : Row_(m.id)
}

private fun buildRows(sorted: List<Msg>): List<Row_> {
    val out = ArrayList<Row_>()
    var lastDay = ""
    var prev: Msg? = null
    for (m in sorted) {
        val d = dayLabel(m.at)
        if (d != lastDay) { out += Row_.Day(d); lastDay = d; prev = null }
        val first = prev == null || prev.out != m.out || prev.call || m.at - prev.at > 5 * 60_000
        out += Row_.Item(m, first)
        prev = m
    }
    return out
}

@Composable
private fun DayChip(label: String) = Box(Modifier.fillMaxWidth().padding(vertical = Space.sm), contentAlignment = Alignment.Center) {
    Text(label, Modifier.clip(RoundedCornerShape(12.dp)).background(AjiriwaColors.SurfaceHigh).padding(horizontal = 12.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextSecondary)
}

private val moneyRx = Regex("""(?i)(ksh|kes)\s?([0-9,]+(\.[0-9]{1,2})?)""")

@Composable
private fun Bubble(m: Msg, first: Boolean, modifier: Modifier) {
    val out = m.out
    val bg = if (out) AjiriwaColors.Primary else AjiriwaColors.Surface
    val fg = if (out) AjiriwaColors.OnPrimary else AjiriwaColors.TextPrimary
    val shape = RoundedCornerShape(
        topStart = 18.dp, topEnd = 18.dp,
        bottomStart = if (!out && first) 4.dp else 18.dp, bottomEnd = if (out && first) 4.dp else 18.dp,
    )
    Row(Modifier.fillMaxWidth().padding(top = if (first) 6.dp else 0.dp), horizontalArrangement = if (out) Arrangement.End else Arrangement.Start) {
        Column(horizontalAlignment = if (out) Alignment.End else Alignment.Start, modifier = Modifier.widthIn(max = 300.dp)) {
            Surface(shape = shape, color = bg, border = if (out) null else androidx.compose.foundation.BorderStroke(1.dp, AjiriwaColors.BorderVariant), modifier = modifier) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) {
                    moneyRx.find(m.body)?.takeIf { m.body.contains("Confirmed", true) }?.let { mt ->
                        Text("KES ${mt.groupValues[2]}", color = if (out) fg else AjiriwaColors.Success, fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium)
                    }
                    Text(m.body, color = fg, style = MaterialTheme.typography.bodyLarge)
                }
            }
            Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (m.sending) "Sending…" else clockFmt.format(m.at), style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
                if (out) {
                    Spacer(Modifier.width(3.dp))
                    val st = m.status.uppercase()
                    val (ic, col) = when {
                        m.sending || st in setOf("QUEUED", "PENDING", "PROCESSING") -> Icons.Filled.Schedule to AjiriwaColors.TextMuted
                        st in setOf("FAILED", "EXPIRED", "CANCELLED") -> Icons.Filled.ErrorOutline to AjiriwaColors.Danger
                        else -> Icons.Filled.Done to AjiriwaColors.TextMuted
                    }
                    Icon(ic, null, tint = col, modifier = Modifier.size(13.dp))
                }
            }
        }
    }
}

@Composable
private fun CallPill(m: Msg) {
    val (icon, color, label) = callLook(m.callType)
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.clip(RoundedCornerShape(16.dp)).background(color.copy(alpha = 0.10f)).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = color, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("$label call · ${clockFmt.format(m.at)}" + (if (m.seconds > 0) " · ${duration(m.seconds)}" else ""),
                style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}

@Composable
private fun Composer(text: String, onText: (String) -> Unit, sending: Boolean, onSend: () -> Unit) {
    Surface(color = AjiriwaColors.Surface, shadowElevation = 6.dp) {
        Row(Modifier.fillMaxWidth().padding(Space.sm).imePadding(), verticalAlignment = Alignment.Bottom) {
            TextField(text, onText, Modifier.weight(1f), placeholder = { Text("Text message") }, maxLines = 6,
                shape = RoundedCornerShape(24.dp),
                supportingText = if (text.length > 60) ({
                    val parts = if (text.length <= 160) 1 else (text.length + 152) / 153
                    Text("${text.length} · $parts SMS", style = MaterialTheme.typography.labelSmall)
                }) else null,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = AjiriwaColors.SurfaceHigh, unfocusedContainerColor = AjiriwaColors.SurfaceHigh,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ))
            Spacer(Modifier.width(Space.sm))
            FilledIconButton(onClick = onSend, enabled = text.isNotBlank() && !sending, modifier = Modifier.size(52.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = AjiriwaColors.Primary, contentColor = AjiriwaColors.OnPrimary)) {
                if (sending) CircularProgressIndicator(Modifier.size(20.dp), color = AjiriwaColors.OnPrimary, strokeWidth = 2.dp)
                else Icon(Icons.AutoMirrored.Filled.Send, "Send")
            }
        }
    }
}
