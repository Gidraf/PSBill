package com.example.psbill.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The shop's own website (web: Website). Products: two switches each, on the website and out of stock. Look and words, the
 * delivery fee by distance (the WhatsApp bot uses the same), and the team. The owner prepares all of it here; only Ajiriwa
 * opens the website and sets up the domain (web, super-admin). Server: partner_site.py, sale_flags.py, staff_photos.py.
 */
@Composable
fun WebsiteScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    var tab by rememberSaveable { mutableStateOf("products") }
    Column(Modifier.fillMaxSize()) {
        ChipTabs(listOf("products" to "Products", "looks" to "Look and words", "delivery" to "Delivery", "team" to "Team"), tab, { tab = it })
        when (tab) {
            "looks" -> Looks(api)
            "delivery" -> DeliveryFee(api)
            "team" -> Team(api)
            else -> SaleSwitches(api)
        }
    }
}

private fun browse(c: android.content.Context, url: String) {
    runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
private fun SaleSwitches(api: Api) {
    val scope = rememberCoroutineScope()
    val site = rememberResource(api, "/api/v1/website/${api.pid}")
    val res = rememberResource(api, "/api/v1/sale-flags/${api.pid}")
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    fun flip(x: JSONObject, key: String, v: Boolean) {
        busy = x.s("id"); error = null
        scope.launch {
            try { api.put("/api/v1/sale-flags/${api.pid}/${x.s("id")}", JSONObject().put(key, v)); res.reload() }
            catch (e: Exception) { error = e.message ?: "Not saved" } finally { busy = null }
        }
    }
    ResourceList(res) { d ->
        site.data?.let { s ->
            item {
                val open = s.b("enabled")
                Banner(if (open) "Your website is open" else "Your website is not open yet",
                    if (open) s.s("url") else "Prepare everything now. Ajiriwa opens it with you when your domain is ready.",
                    if (open) Tone.Good else Tone.Info, if (open) "Open" else "Preview") { browse(context, if (open) s.s("url") else s.s("preview")) }
            }
        }
        error?.let { item { Banner("Not saved", it, Tone.Bad) } }
        val rows = d.arr("items")
        item {
            Text("Out of stock: customers see it in grey and nobody can order it on the website, on WhatsApp or on the WiFi page until you switch it off.",
                style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        }
        if (rows.isEmpty()) item { EmptyNote("No products yet", "Add them under Catalogue.") }
        items(rows, key = { it.s("id") }) { x ->
            val hidden = x.s("note").isNotBlank()
            AppCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(x.s("name"), style = MaterialTheme.typography.titleSmall, color = if (hidden) AjiriwaColors.TextMuted else AjiriwaColors.TextPrimary)
                        Text(listOfNotNull(x.d("price")?.let { Fmt.kes(it) }, "Bundle".takeIf { x.b("bundle") }, x.s("note").ifBlank { null }).joinToString(" - "),
                            style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                        if (x.s("out_because").isNotBlank() && !x.b("out_of_stock")) Text("${x.s("out_because")}, so this cannot be ordered",
                            style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.Warning)
                    }
                    if (busy == x.s("id")) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
                SwitchLine("On the website", x.b("website") && !hidden, enabled = !hidden && busy == null) { flip(x, "website", it) }
                SwitchLine("Out of stock", x.b("out_of_stock"), enabled = busy == null, warn = true) { flip(x, "out_of_stock", it) }
            }
        }
    }
}

@Composable
private fun SwitchLine(label: String, on: Boolean, enabled: Boolean = true, warn: Boolean = false, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Space.touch), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextPrimary)
        Switch(on, onChange, enabled = enabled, colors = if (warn) SwitchDefaults.colors(checkedTrackColor = AjiriwaColors.Warning) else SwitchDefaults.colors())
    }
}

private val DESIGN_WORDS = mapOf("clean" to ("Clean" to "White, calm, products first"), "photo" to ("Photo" to "Your shop photo on top"),
    "dark" to ("Dark" to "Dark page, bright buttons"))

@Composable
private fun Looks(api: Api) {
    val res = rememberResource(api, "/api/v1/website/${api.pid}")
    val d = res.data ?: run { if (res.error != null) ErrorState(res.error, res.reload) else SkeletonScreen(kpis = 0); return }
    // a cached copy is for reading: typing into it and saving would put old words back over newer ones
    key(res.cachedAt == null) { LooksForm(api, d, ready = res.cachedAt == null && !res.loading, reload = res.reload, error = res.error) }
}

@Composable
private fun LooksForm(api: Api, d: JSONObject, ready: Boolean, reload: () -> Unit, error: String?) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var design by remember { mutableStateOf(d.s("design").ifBlank { "clean" }) }
    var headline by remember { mutableStateOf(d.s("headline")) }
    var about by remember { mutableStateOf(d.s("about")) }
    val faqs = remember { mutableStateListOf<Pair<String, String>>().apply { addAll(d.arr("faqs").map { it.s("q") to it.s("a") }) } }
    var title by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    fun go(done: String, fn: suspend () -> Unit) {
        busy = true; note = null
        scope.launch {
            try { fn(); note = true to done; reload() } catch (e: Exception) { note = false to (e.message ?: "Not saved") } finally { busy = false }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) go("Document added") {
            val cr = context.contentResolver
            val mime = cr.getType(uri) ?: "application/pdf"
            val bytes = withContext(Dispatchers.IO) { cr.openInputStream(uri)!!.use { it.readBytes() } }
            val name = title.trim().ifBlank { "Document" }
            api.upload("/api/v1/website/${api.pid}/documents", bytes, "document", mime, mapOf("title" to name))
            title = ""
        }
    }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        if (!ready) Banner(if (error == null) "Loading the latest..." else "You are offline", error ?: "You can change it in a moment.", Tone.Warn, if (error == null) null else "Retry", reload)
        SectionHeader("Design", subtitle = "Your name, logo, colour and photos come from Logo & photos and Business settings.")
        DESIGN_WORDS.forEach { (k, w) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(design == k, { design = k })
                Column { Text(w.first, color = AjiriwaColors.TextPrimary); Text(w.second, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary) }
            }
        }
        OutlinedButton(onClick = { browse(context, d.s("preview")) }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, null); Spacer(Modifier.width(Space.xs)); Text("See a preview") }
        SectionHeader("Words")
        OutlinedTextField(headline, { if (it.length <= 90) headline = it }, Modifier.fillMaxWidth(), label = { Text("Headline") }, placeholder = { Text("Clean water, delivered to your door") })
        OutlinedTextField(about, { if (it.length <= 1500) about = it }, Modifier.fillMaxWidth(), label = { Text("About the shop") }, minLines = 4)
        SectionHeader("Questions customers ask", subtitle = "Delivery, payment, hours and treatment are answered from your settings already.")
        faqs.forEachIndexed { i, f ->
            Row {
                Column(Modifier.weight(1f)) {
                    OutlinedTextField(f.first, { faqs[i] = it to f.second }, Modifier.fillMaxWidth(), label = { Text("Question") })
                    OutlinedTextField(f.second, { faqs[i] = f.first to it }, Modifier.fillMaxWidth(), label = { Text("Answer") })
                }
                IconButton(onClick = { faqs.removeAt(i) }) { Icon(Icons.Filled.Delete, "Remove this question") }
            }
        }
        if (faqs.size < 20) TextButton(onClick = { faqs.add("" to "") }) { Text("Add a question") }
        note?.let { (ok, t) -> Banner(t, tone = if (ok) Tone.Good else Tone.Bad) }
        PrimaryButton("Save", enabled = ready, busy = busy, onClick = {
            go("Saved") {
                api.put("/api/v1/website/${api.pid}", JSONObject().put("design", design).put("headline", headline).put("about", about)
                    .put("faqs", JSONArray(faqs.map { JSONObject().put("q", it.first).put("a", it.second) })))
            }
        })
        SectionHeader("Documents", subtitle = "Permits, water test results: PDF or picture. Everybody who opens the website can read them.")
        d.arr("documents").forEach { x ->
            var ask by remember { mutableStateOf(false) }
            ListRow(x.s("title"), trailing = { IconButton(onClick = { ask = true }, enabled = !busy) { Icon(Icons.Filled.Delete, "Remove ${x.s("title")}") } })
            if (ask) AlertDialog(onDismissRequest = { ask = false }, title = { Text("Remove ${x.s("title")}?") }, text = { Text("It leaves the website at once.") },
                confirmButton = { TextButton(onClick = { ask = false; go("Removed") { api.delete("/api/v1/website/${api.pid}/documents/${x.s("id")}") } }) { Text("Remove") } },
                dismissButton = { TextButton(onClick = { ask = false }) { Text("Keep") } })
        }
        OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Name of the document") }, singleLine = true)
        OutlinedButton(onClick = { pick.launch("*/*") }, enabled = !busy && title.isNotBlank()) { Icon(Icons.Filled.AttachFile, null); Spacer(Modifier.width(Space.xs)); Text("Choose the file") }
    }
}

@Composable
private fun DeliveryFee(api: Api) {
    val res = rememberResource(api, "/api/v1/business-config/${api.pid}")
    val all = res.data ?: run { if (res.error != null) ErrorState(res.error, res.reload) else SkeletonScreen(kpis = 0); return }
    val d = (all.obj("config") ?: all).obj("delivery")
    val scope = rememberCoroutineScope()
    fun show(k: String) = d.d(k)?.takeIf { it > 0 }?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: ""
    val fresh = res.cachedAt == null && !res.loading
    key(fresh) {
        var normal by remember { mutableStateOf(show("normal_km")) }
        var extra by remember { mutableStateOf(show("extra_per_km")) }
        var max by remember { mutableStateOf(show("max_km")) }
        var busy by remember { mutableStateOf(false) }
        var note by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
            if (!fresh && res.error != null) Banner("You are offline", res.error, Tone.Warn, "Retry", res.reload)
            Text("The website and the WhatsApp bot both use this. Leave all empty to charge everybody the same fee.",
                style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextSecondary)
            @Composable fun Num(label: String, unit: String, help: String, v: String, set: (String) -> Unit) =
                OutlinedTextField(v, { t -> set(t.filter { it.isDigit() || it == '.' }.take(6)) }, Modifier.fillMaxWidth(), label = { Text(label) }, suffix = { Text(unit) },
                    supportingText = { Text(help) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            Num("Normal distance", "km", "Inside this distance customers pay your normal delivery fee.", normal) { normal = it }
            Num("For each km after that", "KES", "Added for every km past the normal distance. The customer must agree first.", extra) { extra = it }
            Num("Furthest you go", "km", "Further than this we take no delivery order, they can pick up or call.", max) { max = it }
            note?.let { (ok, t) -> Banner(t, tone = if (ok) Tone.Good else Tone.Bad) }
            PrimaryButton("Save", enabled = fresh || note?.first == true, busy = busy, onClick = {
                busy = true; note = null
                scope.launch {
                    try {
                        api.put("/api/v1/business-config/${api.pid}", JSONObject().put("changes", JSONObject().put("delivery.normal_km", normal.toDoubleOrNull() ?: 0.0)
                            .put("delivery.extra_per_km", extra.toDoubleOrNull() ?: 0.0).put("delivery.max_km", max.toDoubleOrNull() ?: 0.0)))
                        note = true to "Saved"
                    } catch (e: Exception) { note = false to (e.message ?: "Not saved") } finally { busy = false }
                }
            })
        }
    }
}

@Composable
private fun Team(api: Api) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val base = "/api/v1/staff-accounts/${api.pid}"
    val people = rememberResource(api, base)
    val photos = rememberResource(api, "$base/photos")
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var forWhom by remember { mutableStateOf<String?>(null) }
    var agree by remember { mutableStateOf<JSONObject?>(null) }
    var link by remember { mutableStateOf<JSONObject?>(null) }
    fun go(fn: suspend () -> Unit) {
        busy = true; error = null
        scope.launch { try { fn(); photos.reload(); people.reload() } catch (e: Exception) { error = e.message ?: "Not saved" } finally { busy = false } }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val who = forWhom
        if (uri != null && who != null) go {
            val cr = context.contentResolver
            val bytes = withContext(Dispatchers.IO) { cr.openInputStream(uri)!!.use { it.readBytes() } }
            api.upload("$base/$who/photo", bytes, "photo.jpg", cr.getType(uri) ?: "image/jpeg")
        }
    }
    ResourceList(people) { d ->
        item { Text("Add a photo of each person. Customers see the photo, first name and role on your website and WiFi page, only when you switch it on.",
            style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary) }
        error?.let { item { Banner("Not saved", it, Tone.Bad) } }
        items(d.arr("people").filter { it.s("status") == "ACTIVE" }, key = { it.s("id") }) { p ->
            val ph = photos.data.arr("photos").firstOrNull { it.s("user_id") == p.s("id") }
            AppCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(p.s("name")); Spacer(Modifier.width(Space.md))
                    Column(Modifier.weight(1f)) {
                        Text(p.s("name"), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                        Text(p.s("mailbox").ifBlank { p.s("login") }, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    }
                    Tag(p.s("role").replaceFirstChar { it.uppercase() })
                }
                if (ph.b("has_photo")) SwitchLine(if (ph.b("hidden_by_self")) "They chose to stay hidden" else "Show on the website", ph.b("visible"),
                    enabled = !busy && !ph.b("hidden_by_self")) { v ->
                    if (v && !ph.b("agreed")) agree = p else go { api.put("$base/${p.s("id")}/photo", JSONObject().put("visible", v)) }
                }
                Row {
                    TextButton(enabled = !busy, onClick = { forWhom = p.s("id"); pick.launch("image/*") }) { Text(if (ph.b("has_photo")) "Change photo" else "Add photo") }
                    TextButton(enabled = !busy, onClick = { go { link = api.post("$base/${p.s("id")}/invite", JSONObject().put("channels", JSONArray())) } }) { Text("Password link") }
                }
            }
        }
        item { Text("New people, work emails and switching somebody off: on the web, Website -> People and emails.", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary) }
    }
    agree?.let { p ->
        AlertDialog(onDismissRequest = { agree = null }, title = { Text("Did ${p.s("name")} agree?") },
            text = { Text("Everybody will see their photo, first name and role. Ask them first. They can hide themself at any time.") },
            confirmButton = { TextButton(onClick = { agree = null; go { api.put("$base/${p.s("id")}/photo", JSONObject().put("visible", true).put("agreed", true)) } }) { Text("They said yes") } },
            dismissButton = { TextButton(onClick = { agree = null }) { Text("Not yet") } })
    }
    link?.let { l ->
        AlertDialog(onDismissRequest = { link = null }, title = { Text("Set-password link") },
            text = { Text("Send it to the person. It works once, for 3 days. They choose their own password.") },
            confirmButton = { TextButton(onClick = {
                link = null
                runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, l.s("text")), "Send the link")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }) { Text("Send") } },
            dismissButton = { TextButton(onClick = { link = null }) { Text("Close") } })
    }
}
