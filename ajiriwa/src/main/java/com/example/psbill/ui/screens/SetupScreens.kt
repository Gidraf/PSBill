package com.example.psbill.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Radius
import com.example.psbill.ui.theme.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private suspend fun readPicked(c: android.content.Context, uri: Uri): Triple<ByteArray, String, String> = withContext(Dispatchers.IO) {
    val cr = c.contentResolver
    val bytes = cr.openInputStream(uri)!!.use { it.readBytes() }
    val name = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "photo.jpg"
    Triple(bytes, name, cr.getType(uri) ?: "image/jpeg")
}

@Composable
private fun NotOwner() = EmptyNote("Only the business owner can change this", "Ask the owner to open it on their phone.", Icons.Filled.Lock)

// ── logo + photos (Settings -> Logo and photos on the web) ─────────────────

/** GET/POST/DELETE /api/v1/settings/images: the logo on receipts and the shop's photos (owner changes them). */
@Composable
fun BusinessPhotosScreen(ctx: ModuleContext) {
    val c = LocalContext.current
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val res = rememberResource(api, "/api/v1/settings/images")
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf("logo") }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    fun run(block: suspend () -> Unit) = scope.launch {
        busy = true
        runCatching { block() }.onSuccess { res.reload() }.onFailure { Toast.makeText(c, it.message, Toast.LENGTH_LONG).show() }
        busy = false
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        run {
            val (bytes, name, mime) = readPicked(c, uri)
            if (target == "logo") api.upload("/api/v1/settings/images/logo", bytes, name, mime)
            else api.upload("/api/v1/settings/images/photos", bytes, name, mime, mapOf("kind" to "shop"))
        }
    }
    ResourceList(res) { d ->
        item {
            AppCard {
                SectionHeader("Logo", subtitle = "On receipts, the WhatsApp catalogue and your shop page")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(Modifier.size(96.dp), shape = RoundedCornerShape(Radius.lg), color = AjiriwaColors.SurfaceHigh) {
                        val url = d.s("logo_url")
                        if (url.isNotBlank()) coil.compose.AsyncImage(api.absolute(url), "Logo", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        else Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Storefront, null, tint = AjiriwaColors.TextMuted, modifier = Modifier.size(40.dp)) }
                    }
                    Spacer(Modifier.width(Space.lg))
                    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        PrimaryButton(if (d.s("logo_url").isBlank()) "Add logo" else "Change logo", { target = "logo"; pick.launch("image/*") },
                            enabled = ctx.isOwner && !busy, busy = busy && target == "logo", icon = Icons.Filled.Upload)
                        if (d.s("logo_url").isNotBlank() && ctx.isOwner) TextButton(onClick = { run { api.delete("/api/v1/settings/images/logo") } }) {
                            Text("Remove", color = AjiriwaColors.Danger)
                        }
                    }
                }
            }
        }
        val photos = d.arr("photos")
        item {
            SectionHeader("Photos (${photos.size}/${d.i("max_photos", 12)})", subtitle = "The shop, the water, the delivery bike. Shown to customers.",
                action = if (ctx.isOwner && photos.size < d.i("max_photos", 12)) "Add photo" else null, onAction = { target = "photo"; pick.launch("image/*") })
        }
        if (photos.isEmpty()) item { EmptyNote("No photos yet", "Customers trust a shop they can see.", Icons.Filled.PhotoLibrary) }
        else item {
            LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxWidth().heightIn(max = 2000.dp), userScrollEnabled = false,
                horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                items(photos, key = { it.s("id") }) { p ->
                    Surface(onClick = { if (ctx.isOwner) editing = p }, shape = RoundedCornerShape(Radius.lg), color = AjiriwaColors.Surface) {
                        Column {
                            coil.compose.AsyncImage(api.absolute(p.s("url")), p.s("caption"), Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(Radius.lg)),
                                contentScale = ContentScale.Crop)
                            Text(p.s("caption").ifBlank { p.s("kind_label") }, Modifier.padding(Space.sm), style = MaterialTheme.typography.labelMedium,
                                color = AjiriwaColors.TextSecondary, maxLines = 1)
                        }
                    }
                }
            }
        }
        if (!ctx.isOwner) item { NotOwner() }
    }
    editing?.let { p ->
        var caption by remember(p) { mutableStateOf(p.s("caption")) }
        var kind by remember(p) { mutableStateOf(p.s("kind")) }
        AlertDialog(onDismissRequest = { editing = null }, containerColor = AjiriwaColors.Surface,
            title = { Text("Photo") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                    OutlinedTextField(caption, { caption = it }, label = { Text("Caption") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    val kinds = res.data.arr("kinds")
                    if (kinds.isNotEmpty()) ChipTabs(kinds.map { it.s("key") to it.s("label") }, kind, { kind = it })
                }
            },
            confirmButton = { TextButton(onClick = { editing = null; run { api.put("/api/v1/settings/images/photos/${p.s("id")}", JSONObject().put("caption", caption).put("kind", kind)) } }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editing = null; run { api.delete("/api/v1/settings/images/photos/${p.s("id")}") } }) { Text("Delete", color = AjiriwaColors.Danger) } })
    }
}

// ── roles ─────────────────────────────────────────────────────────────────

/**
 * Roles of this business (GET/POST/PUT/DELETE /api/v1/role): who has which role, add / rename / remove a role.
 * Owner = Admin/Owner/Manager role (access.is_owner); everyone else is treated as an attendant by the server.
 */
@Composable
fun RolesScreen(ctx: ModuleContext) {
    val c = LocalContext.current
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val res = rememberResource(api, "/api/v1/role")
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf<String?>(null) }
    var edit by remember { mutableStateOf<JSONObject?>(null) }
    var adding by remember { mutableStateOf(false) }
    if (!ctx.isOwner) { NotOwner(); return }
    open?.let { id ->
        BackHandler { open = null }
        RoleDetail(api, id) { open = null; res.reload() }
        return
    }
    Box(Modifier.fillMaxSize()) {
        ResourceList(res) { d ->
            item {
                Banner("Owner roles", "Admin, Owner and Manager see money, prices, staff and settings. Every other role works as an attendant: orders, customers, deliveries, the meter.", Tone.Info)
            }
            val roles = d.arr("result")
            items(roles, key = { it.s("id") }) { r ->
                val owner = Regex("(?i)admin|owner|manager").containsMatchIn(r.s("name"))
                AppCard(onClick = { open = r.s("id") }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (owner) Icons.Filled.AdminPanelSettings else Icons.Filled.Badge, null, tint = if (owner) AjiriwaColors.Primary else AjiriwaColors.Secondary)
                        Spacer(Modifier.width(Space.md))
                        Column(Modifier.weight(1f)) {
                            Text(r.s("name"), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                            if (r.s("description").isNotBlank()) Text(r.s("description"), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary, maxLines = 2)
                        }
                        Tag(if (owner) "Owner" else "Attendant", if (owner) AjiriwaColors.Primary else AjiriwaColors.Secondary)
                    }
                }
            }
            item { Spacer(Modifier.height(72.dp)) }
        }
        ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("New role") },
            containerColor = AjiriwaColors.Primary, contentColor = AjiriwaColors.OnPrimary, modifier = Modifier.align(Alignment.BottomEnd).padding(Space.lg))
    }
    if (adding || edit != null) {
        val r = edit
        var name by remember(r) { mutableStateOf(r?.s("name").orEmpty()) }
        var desc by remember(r) { mutableStateOf(r?.s("description").orEmpty()) }
        AlertDialog(onDismissRequest = { adding = false; edit = null }, containerColor = AjiriwaColors.Surface,
            title = { Text(if (r == null) "New role" else "Edit role") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(desc, { desc = it }, label = { Text("What this person does") }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    scope.launch {
                        val body = JSONObject().put("name", name.trim()).put("description", desc.trim())
                        runCatching { if (r == null) api.post("/api/v1/role", body) else api.put("/api/v1/role/${r.s("id")}", body) }
                            .onSuccess { adding = false; edit = null; res.reload() }
                            .onFailure { Toast.makeText(c, it.message, Toast.LENGTH_LONG).show() }
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { adding = false; edit = null }) { Text("Cancel") } })
    }
}

@Composable
private fun RoleDetail(api: Api, id: String, onBack: () -> Unit) {
    val c = LocalContext.current
    val res = rememberResource(api, "/api/v1/role/$id")
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(res.data.s("name").ifBlank { "Role" }, style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary, modifier = Modifier.weight(1f))
            if (res.data.s("name") != "Admin") IconButton(onClick = { confirm = true }) { Icon(Icons.Filled.Delete, "Delete role", tint = AjiriwaColors.Danger) }
        }
        ResourceList(res) { d ->
            if (d.s("description").isNotBlank()) item { Text(d.s("description"), color = AjiriwaColors.TextSecondary) }
            val users = d.arr("users")
            item { SectionHeader("People (${users.size})") }
            if (users.isEmpty()) item { EmptyNote("Nobody has this role yet") }
            items(users, key = { it.s("id") }) { u ->
                AppCard(padding = 0.dp) {
                    ListRow(listOf(u.s("first_name"), u.s("last_name")).filter { it.isNotBlank() }.joinToString(" ").ifBlank { u.s("username").ifBlank { u.s("email") } },
                        subtitle = u.s("email").takeIf { !it.endsWith(".local") } ?: u.s("phone"), leading = { Avatar(u.s("first_name").ifBlank { u.s("email") }, size = 40.dp) })
                }
            }
            val perms = d.arr("permissions")
            item { SectionHeader("Permissions (${perms.size})", subtitle = "Fine-grained permissions are edited on the web dashboard.") }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, containerColor = AjiriwaColors.Surface,
        title = { Text("Delete this role?") }, text = { Text("People with it lose its access.") },
        confirmButton = { TextButton(onClick = { confirm = false; scope.launch {
            runCatching { api.delete("/api/v1/role/$id") }.onSuccess { onBack() }.onFailure { Toast.makeText(c, it.message, Toast.LENGTH_LONG).show() }
        } }) { Text("Delete", color = AjiriwaColors.Danger) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

// ── water shop setup wizard (GET/PUT /api/v1/partner-setup/<pid>/water[/<step>]) ──

@Composable
fun WaterSetupScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val base = "/api/v1/partner-setup/${ctx.partnerId}/water"
    val res = rememberResource(api, base)
    var step by remember { mutableStateOf<String?>(null) }
    if (!ctx.isOwner) { NotOwner(); return }
    val st = res.data.obj("data")
    step?.let { k ->
        BackHandler { step = null }
        if (st != null) StepEditor(ctx, api, base, k, st, onDone = { step = null; res.reload() })
        return
    }
    ResourceList(res) { r ->
        val d = r.obj("data") ?: return@ResourceList
        item {
            AppCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Ring(d.i("percent") / 100f, size = 64.dp, center = "${d.i("percent")}%")
                    Spacer(Modifier.width(Space.lg))
                    Column(Modifier.weight(1f)) {
                        Text(if (d.b("ready")) "Your shop is ready" else "Set up your shop", style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary)
                        Text("${d.i("done")} of ${d.i("total")} steps done", color = AjiriwaColors.TextSecondary)
                    }
                }
            }
        }
        items(d.arr("steps"), key = { it.s("key") }) { s ->
            val done = s.b("done")
            AppCard(onClick = { step = s.s("key") }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
                        tint = if (done) AjiriwaColors.Success else if (s.s("key") == d.s("next")) AjiriwaColors.Primary else AjiriwaColors.TextMuted)
                    Spacer(Modifier.width(Space.md))
                    Column(Modifier.weight(1f)) {
                        Text(s.s("title"), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                        Text(s.s("detail").ifBlank { s.s("help") }, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary, maxLines = 2)
                    }
                    if (s.b("optional") && !done) Tag("Optional", AjiriwaColors.TextMuted)
                    else if (s.s("key") == d.s("next")) Tag("Next", AjiriwaColors.Primary)
                }
            }
        }
    }
}

@Composable
private fun StepEditor(ctx: ModuleContext, api: Api, base: String, key: String, st: JSONObject, onDone: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val meta = st.arr("steps").firstOrNull { it.s("key") == key }
    fun save(body: JSONObject, path: String = "$base/$key", method: String = "PUT") = scope.launch {
        busy = true; error = null
        runCatching { if (method == "PUT") api.put(path, body) else api.post(path, body) }
            .onSuccess { Toast.makeText(c, "Saved", Toast.LENGTH_SHORT).show(); onDone() }
            .onFailure { error = it.message }
        busy = false
    }
    fun confirmStep() = save(JSONObject().put("key", key).put("done", true), "$base/step", "POST")

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(meta.s("title"), style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary)
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
            item { Text(meta.s("help"), color = AjiriwaColors.TextSecondary) }
            error?.let { e -> item { Banner(e, tone = Tone.Bad) } }
            when (key) {
                "profile" -> item {
                    val p = st.obj("profile")
                    var name by remember { mutableStateOf(p.s("business_name")) }
                    var addr by remember { mutableStateOf(p.s("address")) }
                    var desc by remember { mutableStateOf(p.s("description")) }
                    var gmap by remember { mutableStateOf(p.s("google_maps_url")) }
                    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                        Field("Shop name", name) { name = it }
                        Field("Where is the shop (e.g. Mwihoko, next to Naivas)", addr) { addr = it }
                        Field("About the shop", desc, single = false) { desc = it }
                        Field("Google Maps link (optional)", gmap) { gmap = it }
                        PrimaryButton("Save", { save(JSONObject().put("business_name", name).put("address", addr).put("description", desc).put("google_maps_url", gmap)) }, Modifier.fillMaxWidth(), busy = busy)
                    }
                }
                "setup" -> {
                    val cur = st.obj("setup").s("setup")
                    items(st.obj("setup").arr("choices")) { ch ->
                        AppCard(onClick = { save(JSONObject().put("setup", ch.s("key"))) },
                            border = if (cur == ch.s("key")) AjiriwaColors.Primary else AjiriwaColors.Border) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(cur == ch.s("key"), onClick = { save(JSONObject().put("setup", ch.s("key"))) })
                                Column {
                                    Text(ch.s("title"), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                                    Text(ch.s("detail"), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                                }
                            }
                        }
                    }
                }
                "hours" -> item {
                    val h = st.obj("hours")
                    val days = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
                    val state = remember { mutableStateMapOf<String, Triple<Boolean, String, String>>().apply {
                        days.forEach { d -> val x = h.obj(d); put(d, Triple(x.b("enabled"), x.s("open", "07:00"), x.s("close", "19:00"))) } } }
                    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        days.forEach { d ->
                            val (on, o, cl) = state[d]!!
                            AppCard(padding = Space.md) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(d.replaceFirstChar { it.uppercase() }, Modifier.weight(1f), color = AjiriwaColors.TextPrimary)
                                    Switch(on, { state[d] = Triple(it, o, cl) })
                                }
                                if (on) Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                                    OutlinedTextField(o, { state[d] = Triple(on, it, cl) }, Modifier.weight(1f), label = { Text("Opens") }, singleLine = true)
                                    OutlinedTextField(cl, { state[d] = Triple(on, o, it) }, Modifier.weight(1f), label = { Text("Closes") }, singleLine = true)
                                }
                            }
                        }
                        PrimaryButton("Save hours", {
                            val body = JSONObject(); days.forEach { d -> val (on, o, cl) = state[d]!!; body.put(d, JSONObject().put("enabled", on).put("open", o).put("close", cl)) }
                            save(JSONObject().put("hours", body))
                        }, Modifier.fillMaxWidth(), busy = busy)
                    }
                }
                "payment" -> item { PaymentEditor(st.obj("payment"), busy) { methods -> save(JSONObject().put("methods", methods)) } }
                "delivery" -> item {
                    val dl = st.obj("delivery")
                    var on by remember { mutableStateOf(dl == null || dl.b("delivers")) }
                    var areas by remember { mutableStateOf(dl.s("areas")) }
                    var note by remember { mutableStateOf(dl.s("note")) }
                    var fee by remember { mutableStateOf(dl.d("fee")?.let { Fmt.num(it) }?.replace(",", "") ?: "") }
                    var free by remember { mutableStateOf(dl.i("free_from").takeIf { it > 0 }?.toString() ?: "") }
                    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("We deliver", Modifier.weight(1f), color = AjiriwaColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                            Switch(on, { on = it })
                        }
                        if (on) {
                            Field("Areas (e.g. Mwihoko, Kahawa Sukari)", areas) { areas = it }
                            Field("Delivery fee (KES, empty = free)", fee, KeyboardType.Number) { fee = it }
                            Field("Free delivery from how many bottles (0 = never)", free, KeyboardType.Number) { free = it }
                            Field("Note for customers (optional)", note) { note = it }
                        }
                        PrimaryButton("Save", { save(JSONObject().put("delivers", on).put("areas", areas).put("note", note).put("fee", fee).put("free_from", free.toIntOrNull() ?: 0)) },
                            Modifier.fillMaxWidth(), busy = busy)
                    }
                }
                "products" -> item { ProductsEditor(st.obj("products"), busy) { items -> save(JSONObject().put("items", items)) } }
                "treatment" -> item {
                    var t by remember { mutableStateOf(st.s("treatment")) }
                    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                        Field("e.g. Reverse osmosis, UV and ozone; tested every month", t, single = false) { t = it }
                        PrimaryButton("Save", { save(JSONObject().put("treatment", t)) }, Modifier.fillMaxWidth(), busy = busy)
                    }
                }
                "app" -> item {
                    val a = st.obj("app")
                    var ok by remember { mutableStateOf(false) }
                    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        SectionHeader("What the app asks for")
                        a.arr("permissions").forEach { p ->
                            Text(p.s("name"), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                            Text(p.s("why"), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                        }
                        SectionHeader("How we use your data")
                        a.strings("data_use").forEach { Text("• $it", color = AjiriwaColors.TextSecondary, style = MaterialTheme.typography.bodyMedium) }
                        a.arr("devices").takeIf { it.isNotEmpty() }?.let { devs -> SectionHeader("Phones signed in"); devs.forEach { dv -> Text("• " + dv.s("name") + (if (dv.strings("missing").isNotEmpty()) " (missing: ${dv.strings("missing").joinToString()})" else ""), color = AjiriwaColors.TextPrimary) } }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(ok, { ok = it }); Text("I read this", color = AjiriwaColors.TextPrimary)
                        }
                        PrimaryButton("Agree", { save(JSONObject().put("accept", true), "$base/app/accept", "POST") }, Modifier.fillMaxWidth(), enabled = ok, busy = busy)
                    }
                }
                "staff" -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                        st.obj("staff").arr("attendants").forEach { u -> AppCard(padding = 0.dp) { ListRow(u.s("name").ifBlank { u.s("username") }, subtitle = u.s("phone"), leading = { Avatar(u.s("name"), size = 40.dp) }) } }
                        PrimaryButton("Invite an attendant", { ctx.navigateTo("staff") }, Modifier.fillMaxWidth(), icon = Icons.Filled.PersonAdd)
                        TextButton(onClick = { confirmStep() }) { Text("I have no attendant now - mark done") }
                    }
                }
                else -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                        if (key == "whatsapp") Text("Linking WhatsApp shows a QR code on the web dashboard; scan it with WhatsApp Business on the shop phone. Then mark it done here.",
                            color = AjiriwaColors.TextSecondary)
                        PrimaryButton("Mark as done", { confirmStep() }, Modifier.fillMaxWidth(), busy = busy, icon = Icons.Filled.Check)
                    }
                }
            }
            item { Spacer(Modifier.height(Space.xxxl)) }
        }
    }
}

@Composable
private fun Field(label: String, v: String, kb: KeyboardType = KeyboardType.Text, single: Boolean = true, on: (String) -> Unit) =
    OutlinedTextField(v, on, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = single, minLines = if (single) 1 else 3,
        keyboardOptions = KeyboardOptions(keyboardType = kb), shape = RoundedCornerShape(Radius.md))

@Composable
private fun PaymentEditor(p: JSONObject?, busy: Boolean, onSave: (JSONArray) -> Unit) {
    val methods = remember { mutableStateListOf<JSONObject>().apply { addAll(p.arr("methods")) } }
    val types = p.arr("types").map { it.s("type") to it.s("title") }.ifEmpty { listOf("TILL" to "Buy Goods till", "PAYBILL" to "Pay Bill", "POCHI" to "Pochi la Biashara", "SEND_MONEY" to "Send Money", "BANK" to "Bank") }
    var adding by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        methods.forEachIndexed { i, m ->
            AppCard(padding = Space.md) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (m.s("type") == "BANK") Icons.Filled.AccountBalance else Icons.Filled.PhoneAndroid, null, tint = AjiriwaColors.Primary)
                    Spacer(Modifier.width(Space.md))
                    Column(Modifier.weight(1f)) {
                        Text(types.firstOrNull { it.first == m.s("type") }?.second ?: m.s("type"), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                        Text(listOf(m.s("bank"), m.s("number"), m.s("account"), m.s("name")).filter { it.isNotBlank() }.joinToString(" · "), color = AjiriwaColors.TextSecondary,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton(onClick = { methods.removeAt(i) }) { Icon(Icons.Filled.Delete, "Remove", tint = AjiriwaColors.Danger) }
                }
            }
        }
        val left = types.filter { t -> methods.none { it.s("type") == t.first } }
        if (left.isNotEmpty()) {
            Text("Add a way to pay", style = MaterialTheme.typography.labelLarge, color = AjiriwaColors.TextSecondary)
            ChipTabs(left, adding ?: "", { adding = it })
        }
        adding?.let { t ->
            var number by remember(t) { mutableStateOf("") }
            var name by remember(t) { mutableStateOf("") }
            var account by remember(t) { mutableStateOf("") }
            var bank by remember(t) { mutableStateOf("") }
            AppCard {
                if (t == "BANK") Field("Bank", bank) { bank = it }
                Field(if (t == "BANK") "Account number" else if (t == "TILL") "Till number" else if (t == "PAYBILL") "Pay Bill number" else "Phone number", number,
                    if (t == "BANK") KeyboardType.Text else KeyboardType.Number) { number = it }
                if (t == "PAYBILL") Field("Account", account) { account = it }
                Field(if (t == "BANK") "Account name" else "Name customers see", name) { name = it }
                Spacer(Modifier.height(Space.sm))
                PrimaryButton("Add", {
                    methods.add(JSONObject().put("type", t).put("number", number).put("name", name).put("account", account).put("bank", bank)); adding = null
                }, Modifier.fillMaxWidth(), enabled = number.isNotBlank())
            }
        }
        PrimaryButton("Save", { onSave(JSONArray().apply { methods.forEach { put(it) } }) }, Modifier.fillMaxWidth(), enabled = methods.isNotEmpty(), busy = busy)
    }
}

@Composable
private fun ProductsEditor(p: JSONObject?, busy: Boolean, onSave: (JSONArray) -> Unit) {
    val have = p.arr("have")
    val presets = p.arr("presets")
    val prices = remember { mutableStateMapOf<String, String>().apply {
        presets.forEach { pr -> have.firstOrNull { it.s("name").equals(pr.s("name"), true) }?.let { h -> put(pr.s("key"), h.s("price")) } }
    } }
    var showAll by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        Text("Type a price for what you sell; leave the rest empty.", color = AjiriwaColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
        presets.filter { showAll || it.b("common") || prices.containsKey(it.s("key")) }.groupBy { it.s("kind_label") }.forEach { (kind, rows) ->
            SectionHeader(kind)
            rows.forEach { pr ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(pr.s("name"), Modifier.weight(1f), color = AjiriwaColors.TextPrimary)
                    OutlinedTextField(prices[pr.s("key")].orEmpty(), { v -> if (v.isBlank()) prices.remove(pr.s("key")) else prices[pr.s("key")] = v.filter { it.isDigit() || it == '.' } },
                        Modifier.width(120.dp), placeholder = { Text("KES") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            }
        }
        if (!showAll) TextButton(onClick = { showAll = true }) { Text("Show every size") }
        PrimaryButton("Save ${prices.size} products", {
            onSave(JSONArray().apply { prices.forEach { (k, v) -> put(JSONObject().put("key", k).put("price", v)) } })
        }, Modifier.fillMaxWidth(), enabled = prices.isNotEmpty(), busy = busy)
    }
}
