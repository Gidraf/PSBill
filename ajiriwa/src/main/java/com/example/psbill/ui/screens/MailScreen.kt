package com.example.psbill.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Radius
import com.example.psbill.ui.theme.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

/** What a new mail starts with. */
internal class Draft(val mode: String = "new", val to: String = "", val cc: String = "", val subject: String = "", val folder: String? = null,
                     val uid: Int? = null, val about: String? = null)

private fun person(p: JSONObject?): String = p.s("name").ifBlank { p.s("email") }
private fun line(p: JSONObject): String = if (p.s("name").isBlank()) p.s("email") else "\"${p.s("name").replace("\"", "")}\" <${p.s("email")}>"
private fun lines(a: List<JSONObject>) = a.joinToString(", ") { line(it) }
internal fun withPrefix(prefix: String, subject: String) = if (subject.startsWith(prefix, ignoreCase = true)) subject else "$prefix $subject"

/**
 * Work email of the person signed in to the app, and only theirs (server: CVPAP mailbox.py). Staff whose login has a work
 * address are let in by the sign-in itself; everybody else types the mailbox password once.
 */
@Composable
fun MailScreen(ctx: ModuleContext) {
    val app = LocalContext.current.applicationContext
    val api = remember(ctx.server, ctx.partnerId) { MailApi(ctx, app) }
    val scope = rememberCoroutineScope()
    var me by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(tick) {
        try { me = api.get("me"); error = null } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message }
    }
    val m = me
    when {
        m == null && error != null -> ErrorState(error!!) { error = null; tick++ }
        m == null -> SkeletonScreen(kpis = 0)
        m.b("open") -> Mailbox(api, m, onSignIn = { tick++ }, onClose = { scope.launch { api.close(); tick++ } })
        m.s("reason").isNotBlank() -> EmptyNote("No work email yet", m.s("reason"), Icons.Filled.Email)
        else -> OpenMailbox(api, m) { tick++ }
    }
}

@Composable
private fun OpenMailbox(api: MailApi, me: JSONObject, onOpen: () -> Unit) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(me.s("address")) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val types = me.b("can_type_address")
    val go = {
        if (!busy && password.isNotBlank()) {
            busy = true; error = null
            scope.launch {
                try { api.open(password, if (types) address.trim() else null); password = ""; onOpen() }
                catch (e: Exception) { error = e.message } finally { busy = false }
            }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        AppCard {
            Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                SectionHeader("Open your mailbox", subtitle = if (types) "Type your own address and its password." else "${me.s("address")} uses the same password as your login.")
                if (types) OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("Your address") }, singleLine = true,
                    placeholder = { Text("you@${me.strings("domains").firstOrNull() ?: ""}") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Mailbox password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { go() }))
                error?.let { Banner("Could not open it", it, Tone.Bad) }
                PrimaryButton("Open", go, enabled = password.isNotBlank(), busy = busy)
                Text("It stays open on this phone until you close the mailbox, sign out, or do not use it for 7 days.",
                    style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
            }
        }
    }
}

@Composable
private fun Mailbox(api: MailApi, me: JSONObject, onSignIn: () -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var folders by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var folder by remember { mutableStateOf("inbox") }
    var typed by remember { mutableStateOf("") }
    var q by remember { mutableStateOf("") }
    var unread by remember { mutableStateOf(false) }
    var mails by remember { mutableStateOf<List<JSONObject>?>(null) }
    var next by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<Int?>(null) }
    var draft by remember { mutableStateOf<Draft?>(null) }
    /** the server names a folder by its own id (INBOX), we start with its role (inbox) */
    val here = folders.firstOrNull { it.s("id") == folder || it.s("role") == folder }
    fun failed(e: Exception) { if (e is ApiException && e.reason == "MAIL_SIGN_IN") onSignIn() else error = e.message ?: "Mail is not available right now" }

    LaunchedEffect(folder, q, unread, tick) {
        loading = true
        try {
            val r = api.get("list", "folder" to folder, "q" to q, "unread" to if (unread) 1 else null)
            mails = r.arr("mails"); next = r.d("next")?.toInt(); error = null
            folders = api.get("folders").arr("folders")
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { failed(e) } finally { loading = false }
    }
    draft?.let { d ->
        BackHandler { draft = null }
        Compose(api, me, d, onBack = { draft = null }, onSent = { draft = null; open = null; note = it; tick++ }, onSignIn = onSignIn)
        return
    }
    open?.let { uid ->
        BackHandler { open = null }
        Reader(api, me, folder, uid, onBack = { open = null }, onWrite = { draft = it }, onChanged = { open = null; tick++ }, onFail = ::failed,
            inTrash = here.s("role") == "trash")
        return
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(start = Space.lg, end = Space.sm), verticalAlignment = Alignment.CenterVertically) {
                Text(me.s("address"), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextSecondary)
                TextButton(onClick = onClose) { Text("Close mailbox") }
            }
            OutlinedTextField(typed, { typed = it; if (it.isBlank()) q = "" }, Modifier.fillMaxWidth().padding(horizontal = Space.lg),
                placeholder = { Text("Search mail") }, leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true, shape = RoundedCornerShape(Radius.lg),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { q = typed.trim() }))
            ChipTabs((folders.ifEmpty { listOf(JSONObject().put("id", "inbox").put("name", "Inbox")) })
                .map { f -> f.s("id") to f.s("name") + if (f.i("unread") > 0) " (${f.i("unread")})" else "" } + ("__unread" to "Only unread"),
                if (unread) "__unread" else here.s("id", folder), { if (it == "__unread") unread = true else { unread = false; folder = it } })
            note?.let { Box(Modifier.padding(horizontal = Space.lg, vertical = Space.xs)) { Banner(it, tone = Tone.Good, action = "OK", onAction = { note = null }) } }
            error?.let { Box(Modifier.padding(horizontal = Space.lg, vertical = Space.xs)) { Banner("Mail problem", it, Tone.Bad, "Retry") { tick++ } } }
            val rows = mails
            if (rows == null) { if (error == null) SkeletonScreen(kpis = 0) } else RefreshBox(loading, { tick++ }, Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                    if (rows.isEmpty()) item { EmptyNote(if (q.isNotBlank()) "Nothing found" else "No mail here", icon = Icons.Filled.Email) }
                    items(rows, key = { it.i("uid") }) { r ->
                        val sent = here.s("role") in setOf("sent", "drafts")
                        val who = if (sent) "To " + r.arr("to").joinToString(", ") { person(it) } else person(r.obj("from"))
                        val fresh = !r.b("seen")
                        ListRow(who.ifBlank { "(nobody)" }, subtitle = r.s("subject").ifBlank { "(no subject)" },
                            leading = { Avatar(who, color = if (fresh) AjiriwaColors.Primary else AjiriwaColors.TextMuted) },
                            trailing = {
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(Fmt.ago(r.s("date")), style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
                                    Row {
                                        if (r.b("answered")) Icon(Icons.AutoMirrored.Filled.Reply, "Answered", Modifier.size(16.dp), tint = AjiriwaColors.TextMuted)
                                        if (r.b("files")) Icon(Icons.Filled.AttachFile, "Has files", Modifier.size(16.dp), tint = AjiriwaColors.TextMuted)
                                        if (fresh) Tag("New")
                                    }
                                }
                            }, onClick = { open = r.i("uid") })
                        RowDivider(72.dp)
                    }
                    if (next != null) item {
                        TextButton(onClick = {
                            scope.launch {
                                try {
                                    val r = api.get("list", "folder" to folder, "before" to next, "q" to q, "unread" to if (unread) 1 else null)
                                    mails = (mails.orEmpty() + r.arr("mails")).distinctBy { it.i("uid") }; next = r.d("next")?.toInt()
                                } catch (e: Exception) { failed(e) }
                            }
                        }, modifier = Modifier.fillMaxWidth()) { Text("Show older") }
                    }
                }
            }
        }
        ExtendedFloatingActionButton(onClick = { draft = Draft() }, modifier = Modifier.align(Alignment.BottomEnd).padding(Space.lg),
            icon = { Icon(Icons.Filled.Edit, null) }, text = { Text("New mail") }, containerColor = AjiriwaColors.PrimaryContainer, contentColor = AjiriwaColors.OnPrimaryContainer)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Reader(api: MailApi, me: JSONObject, folder: String, uid: Int, onBack: () -> Unit, onWrite: (Draft) -> Unit, onChanged: () -> Unit,
                   onFail: (Exception) -> Unit, inTrash: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mail by remember { mutableStateOf<JSONObject?>(null) }
    var pictures by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var getting by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(uid, pictures) {
        try { mail = api.get("read", "folder" to folder, "uid" to uid, "pictures" to if (pictures) 1 else null); error = null }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { if (e is ApiException && e.reason == "MAIL_SIGN_IN") onFail(e) else error = e.message }
    }
    fun change(action: String) {
        busy = true
        scope.launch {
            try { api.post("change", JSONObject().put("folder", folder).put("uids", org.json.JSONArray().put(uid)).put("action", action)); onChanged() }
            catch (e: Exception) { error = e.message } finally { busy = false }
        }
    }
    val x = mail
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = Space.xxxl)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to the list") }
            Spacer(Modifier.weight(1f))
            if (x != null) {
                IconButton(onClick = { change("unread") }, enabled = !busy) { Icon(Icons.Filled.MarkEmailUnread, "Mark as not read") }
                if (!inTrash) IconButton(onClick = { change("trash") }, enabled = !busy) { Icon(Icons.Filled.Delete, "Move to the bin") }
            }
        }
        error?.let { Box(Modifier.padding(horizontal = Space.lg)) { Banner("Mail problem", it, Tone.Bad) } }
        if (x == null) { if (error == null) SkeletonScreen(kpis = 0, rows = 3); return@Column }
        Column(Modifier.padding(horizontal = Space.lg), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            Text(x.s("subject").ifBlank { "(no subject)" }, style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(person(x.obj("from")))
                Spacer(Modifier.width(Space.md))
                Column {
                    Text(person(x.obj("from")), fontWeight = FontWeight.SemiBold, color = AjiriwaColors.TextPrimary)
                    // always the real address: a name alone can pretend to be somebody
                    Text(x.obj("from").s("email"), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    Text("To ${x.arr("to").joinToString(", ") { person(it) }} - ${Fmt.dateTime(x.s("date"))}", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    if (x.arr("cc").isNotEmpty()) Text("Copy to ${x.arr("cc").joinToString(", ") { person(it) }}", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                }
            }
            x.arr("files").forEach { f ->
                OutlinedButton(enabled = getting == null, onClick = {
                    getting = f.i("n")
                    scope.launch {
                        try {
                            if (f.s("name").substringAfterLast('.').lowercase() in setOf("apk", "apks", "xapk")) throw IllegalStateException("Apps are never opened from a mail.")
                            val file = api.file(folder, uid, f.i("n"), f.s("name"))
                            open(context, file, MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream")
                        } catch (e: Exception) { error = e.message } finally { getting = null }
                    }
                }) {
                    if (getting == f.i("n")) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Icon(Icons.Filled.AttachFile, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(Space.xs)); Text("${f.s("name")} (${maxOf(1, f.i("size") / 1024)} KB)")
                }
            }
            if (x.i("pictures_hidden") > 0) Banner("Pictures are hidden", "Showing them tells the sender that you opened this mail.", action = "Show", onAction = { pictures = true })
        }
        Spacer(Modifier.height(Space.sm))
        if (x.s("html").isNotBlank()) MailBody(x.s("html"), pictures)
        else Text(x.s("text"), Modifier.padding(Space.lg), color = AjiriwaColors.TextPrimary)
        FlowRow(Modifier.padding(Space.lg), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            val about = "${Fmt.dateTime(x.s("date"))}, ${person(x.obj("from"))}"
            val to = lines(x.arr("reply_to").ifEmpty { listOfNotNull(x.obj("from")) })
            Button(onClick = { onWrite(Draft("reply", to, "", withPrefix("Re:", x.s("subject")), folder, uid, about)) }) { Text("Reply") }
            if (x.arr("reply_all_cc").isNotEmpty()) OutlinedButton(onClick = {
                onWrite(Draft("reply", to, lines(x.arr("reply_all_cc")), withPrefix("Re:", x.s("subject")), folder, uid, about)) }) { Text("Reply all") }
            OutlinedButton(onClick = { onWrite(Draft("forward", "", "", withPrefix("Fwd:", x.s("subject")), folder, uid, about)) }) { Text("Forward") }
        }
    }
}

/** The mail's own page: our server cleaned it; here no JavaScript, no files, no network unless pictures were asked for. */
@Composable
private fun MailBody(html: String, pictures: Boolean) {
    if (LocalInspectionMode.current) return
    AndroidView(modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp), factory = { c ->
        WebView(c).apply {
            settings.javaScriptEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            isVerticalScrollBarEnabled = false
            webViewClient = object : WebViewClient() {
                // a tapped link opens in the phone's browser, never inside the app
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url
                    if (request.hasGesture() && u.scheme in setOf("http", "https", "mailto", "tel"))
                        runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    return true
                }
            }
        }
    }, update = { w ->
        w.settings.blockNetworkLoads = !pictures
        val key = "$pictures${html.hashCode()}"
        if (w.tag != key) { w.tag = key; w.loadDataWithBaseURL(null, MailApi.page(html), "text/html", "utf-8", null) }
    }, onRelease = { it.destroy() })
}

private class Picked(val name: String, val bytes: ByteArray)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Compose(api: MailApi, me: JSONObject, d: Draft, onBack: () -> Unit, onSent: (String) -> Unit, onSignIn: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var to by remember { mutableStateOf(d.to) }
    var cc by remember { mutableStateOf(d.cc) }
    var subject by remember { mutableStateOf(d.subject) }
    var text by remember { mutableStateOf("") }
    val senders = remember { (listOf(me.s("address")) + me.strings("senders")).distinct() }
    var from by remember { mutableStateOf(senders.first()) }
    val files = remember { mutableStateListOf<Picked>() }
    val key = remember { UUID.randomUUID().toString() }          // the same mail is never sent twice, also after a lost answer
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        scope.launch {
            try {
                uris.forEach { u ->
                    val p = withContext(Dispatchers.IO) { Picked(nameOf(context, u), context.contentResolver.openInputStream(u)!!.use { it.readBytes() }) }
                    if (files.sumOf { it.bytes.size } + p.bytes.size > MAX_FILES) error = "The files are too big: at most 15 MB together." else files.add(p)
                }
            } catch (e: Exception) { error = "This file could not be read." }
        }
    }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Filled.Close, "Leave this mail") }
            Text(when (d.mode) { "reply" -> "Reply"; "forward" -> "Forward"; else -> "New mail" }, style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary)
        }
        if (senders.size > 1) {
            Text("From", style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.TextSecondary)
            senders.forEach { a -> Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(a == from, { from = a }); Text(a, color = AjiriwaColors.TextPrimary) } }
        } else Text("From ${senders.first()}", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        OutlinedTextField(to, { to = it }, Modifier.fillMaxWidth(), label = { Text("To") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        OutlinedTextField(cc, { cc = it }, Modifier.fillMaxWidth(), label = { Text("Copy to") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        OutlinedTextField(subject, { subject = it }, Modifier.fillMaxWidth(), label = { Text("Subject") })
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 200.dp), label = { Text("Your message") })
        if (d.about != null) Text(if (d.mode == "forward") "The mail of ${d.about} and its files go with it." else "The mail of ${d.about} is added under your answer.",
            style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        files.forEach { f -> ListRow(f.name, subtitle = "${maxOf(1, f.bytes.size / 1024)} KB", trailing = { IconButton(onClick = { files.remove(f) }) { Icon(Icons.Filled.Close, "Take ${f.name} out") } }) }
        OutlinedButton(onClick = { pick.launch("*/*") }) { Icon(Icons.Filled.AttachFile, null); Spacer(Modifier.width(Space.xs)); Text("Add a file") }
        error?.let { Banner("Not sent", it, Tone.Bad) }
        PrimaryButton("Send", icon = Icons.AutoMirrored.Filled.Send, enabled = to.isNotBlank(), busy = busy, onClick = {
            busy = true; error = null
            scope.launch {
                try {
                    val body = JSONObject().put("to", to).put("cc", cc).put("bcc", "").put("subject", subject).put("text", text).put("mode", d.mode)
                        .put("from", from).put("key", key)
                    d.folder?.let { body.put("folder", it) }; d.uid?.let { body.put("uid", it) }
                    val r = api.send(body, files.map { it.name to it.bytes })
                    val no = r.strings("refused")
                    onSent(if (no.isEmpty()) "Sent" else "Sent, but not to ${no.joinToString(", ")}: the address was refused.")
                } catch (e: Exception) {
                    if (e is ApiException && e.reason == "MAIL_SIGN_IN") onSignIn() else error = e.message ?: "No connection. Try again: it is never sent twice."
                } finally { busy = false }
            }
        })
    }
}

private const val MAX_FILES = 15 * 1024 * 1024

private fun nameOf(c: android.content.Context, u: Uri): String = runCatching {
    c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
}.getOrNull() ?: "file"
