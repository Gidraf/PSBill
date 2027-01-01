package com.example.psbill.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.psbill.core.*
import com.example.psbill.ui.components.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Space
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

/*
 * Ice & cooler boxes (server: app/services/ice.py, /api/v1/ice/<pid>). One screen from top to bottom like the work:
 * freezer (water in, ice out, bags packed), what is freezing now, then the cooler boxes and where each one is.
 * A delivery to a box is a normal order on the shop's name, so their M-Pesa settles it. Only the owner changes the
 * price, the boxes and an agreed rent (the server refuses attendants).
 */

internal val RENT_WORDS = mapOf("ONCE" to "once", "DAY" to "a day", "WEEK" to "a week", "MONTH" to "a month")

internal fun rentText(rent: Double?, every: String): String = if ((rent ?: 0.0) <= 0) "No rent" else "Rent ${Fmt.kes(rent)} ${RENT_WORDS[every] ?: ""}".trim()

private fun n(v: Double?) = Fmt.num(v, if (v != null && v % 1 != 0.0) 1 else 0)

/** A number put into a field: no thousands comma, which would read as a decimal point once edited. */
internal fun plain(v: Double?): String = when { v == null -> ""; v % 1.0 == 0.0 -> v.toLong().toString(); else -> v.toString() }

/** "10 x KES 60 + rent KES 50 = KES 650" */
internal fun dropTotal(bags: Int, price: Double, rent: Double): String {
    val parts = listOfNotNull("$bags x ${Fmt.kes(price)}".takeIf { bags > 0 }, "rent ${Fmt.kes(rent)}".takeIf { rent > 0 })
    return if (parts.isEmpty()) "Type the bags you are leaving" else parts.joinToString(" + ") + " = ${Fmt.kes(bags * price + rent)}"
}

/** One input of a [FormSheet]; [options] makes it a choice of chips. */
internal data class Field(val key: String, val label: String, val initial: String = "", val number: Boolean = true, val decimals: Boolean = false,
                          val hint: String? = null, val options: List<Pair<String, String>> = emptyList(), val needed: Boolean = true)

internal class Form(val title: String, val fields: List<Field>, val button: String, val about: String? = null,
                   val live: ((Map<String, String>) -> String?)? = null, val save: suspend (JSONObject) -> Unit)

@Composable
fun IceScreen(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val base = "/api/v1/ice/${ctx.partnerId}"
    val res = rememberResource(api, base)
    var form by remember { mutableStateOf<Form?>(null) }
    var place by remember { mutableStateOf<String?>(null) }
    val owner = ctx.isOwner

    fun send(path: String): suspend (JSONObject) -> Unit = { body -> api.post(base + path, body) }

    val d = res.data
    if (d == null && res.error != null && !res.loading) {
        // an older server has no ice pages yet
        if (res.error.contains("404")) EmptyNote("Ice is not ready on the server yet. It opens here by itself once it is.") else ErrorState(res.error, res.reload)
        return
    }
    ResourceList(res) { o ->
        if (!o.b("set_up")) {
            item { NotSetUp(owner) { form = setUpForm(send("/setup")) } }
            return@ResourceList
        }
        freezer(o, open = { form = it }, send = ::send,
            fix = { id, kg -> api.post("$base/batches/$id/done", JSONObject().put("kg", kg)) }, undo = { api.delete("$base/batches/$it") }, reload = res.reload)
        boxes(o, owner, openPlace = { place = it }, open = { form = it }, send = ::send,
            edit = { id -> { body -> api.patch("$base/boxes/$id", body) } })
        if (owner) item(key = "price") {
            AppCard {
                KeyValue("Price of one bag to shops", Fmt.kes(o.d("price")), strong = true)
                Text("Shops sell it on at their own price.", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                TextButton(onClick = {
                    form = Form("Price to shops", listOf(Field("price", "Price of one 1 kg bag (KES)", plain(o.d("price")))), "Save price", save = send("/setup"))
                }) { Text("Change price") }
            }
        }
    }
    form?.let { f -> FormSheet(f, onDone = { form = null; res.reload() }, onDismiss = { form = null }) }
    place?.let { id -> PlaceSheet(api, base, id, onChanged = res.reload) { place = null } }
}

@Composable
private fun NotSetUp(owner: Boolean, start: () -> Unit) = AppCard {
    Text("Ice cubes", style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary)
    Spacer(Modifier.height(Space.sm))
    Text("Follow the ice from the water tank to the customer: litres into the freezer, kilos out, 1 kg bags packed, and the cooler box each bag went to.",
        style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextSecondary)
    Spacer(Modifier.height(Space.lg))
    if (owner) PrimaryButton("Start selling ice", onClick = start)
    else Banner("The owner sets the price first", "Ask the owner to open this page and start it.")
}

private fun setUpForm(save: suspend (JSONObject) -> Unit) = Form("Start selling ice", listOf(
    Field("price", "Price of one 1 kg bag to shops (KES)"),
    Field("bags_now", "Empty packing bags you have now", hint = "0 if you have none yet", needed = false),
    Field("bag_cost", "Cost of one packing bag (KES)", decimals = true, hint = "Leave empty if you do not know", needed = false)),
    "Start", about = "This adds Ice cubes 1 kg to your products. Shops can sell it on at their own price.", save = save)

private fun ref() = "app:ice:${UUID.randomUUID()}"

private fun LazyListScope.freezer(o: JSONObject, open: (Form) -> Unit, send: (String) -> (suspend (JSONObject) -> Unit),
                                  fix: suspend (String, String) -> Unit, undo: suspend (String) -> Unit, reload: () -> Unit) {
    val fz = o.obj("freezer")
    val bags = o.i("packing_bags")
    val loose = fz.d("loose_kg") ?: 0.0
    item(key = "freezer") {
        AppCard {
            SectionHeader("In the freezer", subtitle = "${n(fz.d("total_kg"))} kg of ice")
            Row(Modifier.fillMaxWidth().padding(vertical = Space.sm)) {
                listOf(n(fz.d("bags")) to "1 kg bags ready", "${n(loose)} kg" to "loose ice", "$bags" to "packing bags left").forEach { (v, l) ->
                    Column(Modifier.weight(1f)) {
                        Text(v, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary)
                        Text(l, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    }
                }
            }
            if (bags < 20) { Banner(if (bags <= 0) "No packing bags left" else "Only $bags packing bags left", tone = Tone.Warn); Spacer(Modifier.height(Space.sm)) }
            val water = o.obj("water")
            PrimaryButton("Put water in the freezer", icon = Icons.Filled.WaterDrop, onClick = {
                open(Form("Put water in the freezer", listOf(Field("litres", "Litres of water", decimals = true)), "Save",
                    about = (if (water != null) "${water.s("name")} has ${Fmt.litres(water.d("litres"))}. " else "") + "The litres leave the tank now. 1 litre makes about 1 kg of ice.",
                    save = send("/batches")))
            })
            Spacer(Modifier.height(Space.sm))
            OutlinedButton(modifier = Modifier.fillMaxWidth().heightIn(min = Space.touch), enabled = loose >= 1 && bags > 0, onClick = {
                open(Form("Pack 1 kg bags", listOf(Field("bags", "How many bags", minOf(loose.toInt(), bags).toString())), "Save",
                    about = "You can pack up to ${minOf(loose.toInt(), bags)} now.", save = send("/pack"),
                    live = { v -> v["bags"]?.toIntOrNull()?.let { "Takes $it kg of loose ice and $it packing bags" } }))
            }) { Text("Pack 1 kg bags") }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                TextButton(onClick = {
                    open(Form("Packing bags bought", listOf(Field("count", "How many bags"),
                        Field("cost", "What you paid for all of them (KES)", needed = false)), "Save", save = send("/bags")))
                }) { Text("Bags bought") }
                TextButton(onClick = {
                    open(Form("Ice that melted", listOf(Field("bags", "1 kg bags", needed = false), Field("kg", "Loose ice in kg", decimals = true, needed = false)),
                        "Save", save = send("/melted")))
                }) { Text("Ice melted") }
            }
        }
    }
    val now = o.arr("freezing")
    if (now.isNotEmpty()) item(key = "freezing") {
        AppCard {
            SectionHeader("Freezing now")
            now.forEach { b ->
                Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${n(b.d("litres"))} litres", style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                        Text("Put in ${Fmt.ago(b.s("started_at"))}", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    }
                    FilledTonalButton(onClick = { open(readyForm(b, fix)) }, modifier = Modifier.heightIn(min = Space.touch)) { Text("It is ready") }
                }
            }
        }
    }
    val ready = o.arr("ready")
    if (ready.isNotEmpty()) item(key = "ready") { MadeLately(ready, open = { open(readyForm(it, fix)) }, undo = undo, reload = reload) }
}

private fun readyForm(b: JSONObject, fix: suspend (String, String) -> Unit) = Form("Weigh the ice",
    listOf(Field("kg", "Kilos of ice", plain(b.d("kg")), decimals = true)), "Save",
    about = "From ${n(b.d("litres"))} litres of water.",
    live = { v ->
        v["kg"]?.toDoubleOrNull()?.let { kg ->
            val lost = (b.d("litres") ?: 0.0) - kg
            if (lost >= 0.1) "${n(lost)} litres did not become ice (spilled, melted or left in the trays)" else null
        }
    },
    save = { fix(b.s("id"), it.getString("kg")) })

@Composable
private fun MadeLately(rows: List<JSONObject>, open: (JSONObject) -> Unit, undo: suspend (String) -> Unit, reload: () -> Unit) {
    var picked by remember { mutableStateOf<JSONObject?>(null) }
    AppCard {
        SectionHeader("Ice made lately", subtitle = "Tap one to correct it")
        rows.forEach { b ->
            ListRow(title = "${n(b.d("kg"))} kg from ${n(b.d("litres"))} litres", subtitle = Fmt.dateTime(b.s("done_at")), onClick = { picked = b })
        }
    }
    picked?.let { b ->
        Ask("${n(b.d("kg"))} kg from ${n(b.d("litres"))} litres", "Weigh it again, or undo it: the water goes back to the tank.",
            yes = "Weigh again", no = "Undo", onYes = { picked = null; open(b) }, onNo = { undo(b.s("id")); reload() }) { picked = null }
    }
}

private fun LazyListScope.boxes(o: JSONObject, owner: Boolean, openPlace: (String) -> Unit, open: (Form) -> Unit,
                                send: (String) -> (suspend (JSONObject) -> Unit), edit: (String) -> (suspend (JSONObject) -> Unit)) {
    val boxes = o.arr("boxes")
    item(key = "boxes") {
        val out = boxes.count { it.obj("at") != null }
        SectionHeader("Cooler boxes", subtitle = if (boxes.isEmpty()) "None yet" else "$out of ${boxes.size} at customers",
            action = if (owner) "Add a box" else null, onAction = { open(boxForm(null, send("/boxes"))) })
    }
    boxes.forEach { b ->
        item(key = "box_" + b.s("id")) {
            val at = b.obj("at")
            AppCard(onClick = at?.let { { openPlace(it.s("id")) } }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(at?.s("place") ?: b.s("name"), style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary)
                        Text((if (at != null) b.s("name") + " · " else "") + "${n(b.d("litres"))} litres, holds ${b.i("bags_fit")} bags",
                            style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    }
                    if (b.s("status") == "LOST") Tag("Lost", AjiriwaColors.Danger)
                    else if (at == null) Tag("With you", AjiriwaColors.Success) else Tag("Out since ${Fmt.day(at.s("out_at"))}", AjiriwaColors.Primary)
                }
                if (at != null) {
                    val t = at.obj("totals")
                    val last = at.obj("last_drop")
                    KeyValue("Bags sent", "${t.i("bags")}")
                    if (last != null) KeyValue("Last time", "${last.i("bags")} bags, ${Fmt.ago(last.s("at"))}")
                    (t.d("unlinked") ?: 0.0).takeIf { it >= 1 }?.let { KeyValue("Not paid yet", Fmt.kes(it), valueColor = AjiriwaColors.Warning, strong = true) }
                    at.obj("rent_due").d("due")?.takeIf { it >= 1 }?.let { KeyValue("Rent to charge", Fmt.kes(it)) }
                    Spacer(Modifier.height(Space.sm))
                    PrimaryButton("Leave ice here", onClick = { open(dropForm(o, b, at, send("/places/${at.s("id")}/drops"))) })
                } else {
                    Text(rentText(b.d("rent"), b.s("rent_every")), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), modifier = Modifier.padding(top = Space.sm)) {
                        if (b.s("status") == "ACTIVE") OutlinedButton(onClick = { open(placeForm(b, owner, send("/boxes/${b.s("id")}/place"))) }, modifier = Modifier.weight(1f).heightIn(min = Space.touch)) { Text("Give to a customer") }
                        if (owner) TextButton(onClick = { open(boxForm(b, edit(b.s("id")))) }) { Text("Edit") }
                    }
                }
            }
        }
    }
}

private val EVERY = listOf("DAY" to "A day", "WEEK" to "A week", "MONTH" to "A month", "ONCE" to "Once")

private fun boxForm(b: JSONObject?, save: suspend (JSONObject) -> Unit) = Form(if (b == null) "Add a cooler box" else "Edit ${b.s("name")}", listOfNotNull(
    Field("name", "Name or number on the box", b.s("name"), number = false, hint = "Like Box 1", needed = false),
    Field("litres", "Size in litres", if (b == null) "10" else plain(b.d("litres")), decimals = true),
    Field("bags_fit", "1 kg bags it holds", b?.i("bags_fit")?.toString() ?: "", hint = "Fill the box once and count them", needed = b != null),
    Field("rent", "Rent (KES)", plain(b.d("rent")), hint = "0 if you lend it free", needed = false),
    Field("rent_every", "Rent is paid", b.s("rent_every", "WEEK"), options = EVERY),
    if (b != null) Field("status", "The box is", b.s("status", "ACTIVE"), options = listOf("ACTIVE" to "In use", "LOST" to "Lost", "RETIRED" to "Broken or sold")) else null), "Save", save = save,
    about = if (b == null) "If you leave the bags empty we start with 5 for 4.5 litres and 10 for 10 litres." else null)

private fun placeForm(b: JSONObject, owner: Boolean, save: suspend (JSONObject) -> Unit) = Form("Give ${b.s("name")} to a customer", listOfNotNull(
    Field("place", "Name of the place", number = false, hint = "Like Kilimani Wines & Spirits"),
    Field("phone", "Phone they pay M-Pesa with", hint = "So their payment is matched by itself"),
    if (owner) Field("rent", "Rent (KES)", plain(b.d("rent")), needed = false) else null,
    if (owner) Field("rent_every", "Rent is paid", b.s("rent_every", "WEEK"), options = EVERY) else null),
    "Save", about = if (owner) null else rentText(b.d("rent"), b.s("rent_every")), save = save)

internal fun dropForm(o: JSONObject, box: JSONObject, at: JSONObject, save: suspend (JSONObject) -> Unit): Form {
    val ready = o.obj("freezer").i("bags")
    val due = at.obj("rent_due").d("due") ?: 0.0
    return Form("Leave ice at ${at.s("place")}", listOfNotNull(
        Field("bags_left", "Bags still in the box", hint = "What they have not sold yet", needed = false),
        Field("bags", "1 kg bags you are leaving", minOf(ready, box.i("bags_fit")).coerceAtLeast(0).toString()),
        if (due >= 1) Field("rent", "Rent to charge now (KES)", plain(due), needed = false) else null,
        Field("paid", "How they pay", "", options = listOf("" to "M-Pesa or later", "CASH" to "Cash now"))),
        "Save", about = "$ready bags ready in the freezer. ${box.s("name")} holds ${box.i("bags_fit")}.", save = save,
        live = { v -> dropTotal(v["bags"]?.toIntOrNull() ?: 0, o.d("price") ?: 0.0, v["rent"]?.toDoubleOrNull() ?: 0.0) })
}

/** One box at one place: money, every delivery, take the box back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaceSheet(api: Api, base: String, id: String, onChanged: () -> Unit, onDismiss: () -> Unit) {
    val res = rememberResource(api, "$base/places/$id")
    var back by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf<JSONObject?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = AjiriwaColors.Surface) { PlaceDetail(res, onBack = { back = true }, onUndo = { wrong = it }) }
    if (back) Ask("Take the box back?", "The box is with you again. What they owe stays on their orders.", yes = "Take it back",
        onYes = { api.post("$base/places/$id/return"); onChanged(); onDismiss() }) { back = false }
    wrong?.let { w ->
        Ask("Undo this delivery?", "${w.i("bags")} bags go back to the freezer and the order is cancelled.", yes = "Undo it",
            onYes = { api.delete("$base/drops/${w.s("id")}"); res.reload(); onChanged() }) { wrong = null }
    }
}

@Composable
internal fun PlaceDetail(res: Resource, onBack: () -> Unit = {}, onUndo: (JSONObject) -> Unit = {}) {
    val p = res.data
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = Space.lg, end = Space.lg, bottom = Space.xxxl)) {
        if (p == null) { if (res.error != null) ErrorState(res.error, res.reload) else SkeletonScreen(kpis = 0, rows = 4); return@Column }
        val t = p.obj("totals")
        Text(p.s("place"), style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary)
        Text("${p.s("phone")} · since ${Fmt.day(p.s("out_at"))}", style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        Spacer(Modifier.height(Space.sm))
        KeyValue("Bags sent", "${t.i("bags")} (${n(t.d("kg"))} kg, ${t.i("bags")} packing bags)")
        KeyValue("Ice and rent charged", Fmt.kes(t.d("amount")))
        paidLine(t).takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary) }
        KeyValue(rentText(p.d("rent"), p.s("rent_every")), p.obj("rent_due").d("due")?.takeIf { it >= 1 }?.let { "${Fmt.kes(it)} to charge" } ?: "up to date")
        SectionHeader("Deliveries", subtitle = if (p.arr("drops").isEmpty()) "None yet" else null)
        p.arr("drops").forEach { d ->
            val open = (d.d("unlinked") ?: 0.0) >= 1
            Row(Modifier.fillMaxWidth().padding(vertical = Space.sm), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(listOfNotNull("${d.i("bags")} bags".takeIf { d.i("bags") > 0 }, (d.d("rent") ?: 0.0).takeIf { it > 0 }?.let { "rent ${Fmt.kes(it)}" }).joinToString(" + "),
                        style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextPrimary)
                    Text(listOfNotNull(Fmt.dateTime(d.s("at")), d.d("bags_left")?.let { "${n(it)} were left" }).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(Fmt.kes(d.d("amount")), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = AjiriwaColors.TextPrimary)
                    Text(if (open) "Not paid yet" else if (d.s("mpesa_code").isNotBlank()) "M-Pesa ${d.s("mpesa_code")}" else paidLine(d).substringBefore(" "),
                        style = MaterialTheme.typography.bodySmall, color = if (open) AjiriwaColors.Warning else AjiriwaColors.Success)
                    if (open && (d.d("unlinked") ?: 0.0) >= (d.d("amount") ?: 0.0)) TextButton(onClick = { onUndo(d) }) { Text("Undo") }
                }
            }
            RowDivider(0.dp)
        }
        if (p.s("returned_at").isBlank()) { Spacer(Modifier.height(Space.lg)); OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth().heightIn(min = Space.touch)) { Text("Take the box back") } }
    }
}

/** A question with one or two answers that talk to the server; the error stays on screen. */
@Composable
private fun Ask(title: String, text: String, yes: String, no: String? = null, onYes: suspend () -> Unit, onNo: suspend () -> Unit = {}, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun run(what: suspend () -> Unit) {
        busy = true; error = null
        scope.launch {
            try { what(); onDismiss() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Could not save" } finally { busy = false }
        }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = { Column { Text(text); error?.let { Text(it, color = AjiriwaColors.Danger, modifier = Modifier.padding(top = Space.sm)) } } },
        confirmButton = { TextButton(enabled = !busy, onClick = { run(onYes) }) { Text(yes) } },
        dismissButton = { Row { if (no != null) TextButton(enabled = !busy, onClick = { run(onNo) }) { Text(no) }; TextButton(onClick = onDismiss) { Text("Close") } } })
}

/** What is typed is kept clean: digits, and one decimal point where kilos or litres need it. */
internal fun cleanNumber(v: String, decimals: Boolean): String {
    val s = v.replace(',', '.').filter { it.isDigit() || (decimals && it == '.') }
    val dot = s.indexOf('.')
    return if (dot < 0) s else s.take(dot + 1) + s.drop(dot + 1).replace(".", "")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FormSheet(f: Form, onDone: () -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = AjiriwaColors.Surface) { FormBody(f, onDone) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FormBody(f: Form, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val values = remember(f) { mutableStateMapOf<String, String>().apply { f.fields.forEach { put(it.key, it.initial) } } }
    var busy by remember(f) { mutableStateOf(false) }
    var error by remember(f) { mutableStateOf<String?>(null) }
    var anyway by remember(f) { mutableStateOf(false) }      // the server asked "are you sure?"
    val ref = remember(f) { ref() }                          // the same tap sent twice is saved once
    Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(start = Space.lg, end = Space.lg, bottom = Space.xxxl),
        verticalArrangement = Arrangement.spacedBy(Space.md)) {
        Text(f.title, style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary)
        f.about?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextSecondary) }
        f.fields.forEach { x ->
            if (x.options.isNotEmpty()) Column {
                Text(x.label, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextSecondary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    x.options.forEach { (k, l) -> FilterChip(selected = values[x.key] == k, onClick = { values[x.key] = k }, label = { Text(l) }, modifier = Modifier.heightIn(min = 40.dp)) }
                }
            } else OutlinedTextField(values[x.key].orEmpty(), { v -> values[x.key] = if (x.number) cleanNumber(v, x.decimals) else v; anyway = false },
                label = { Text(x.label) }, supportingText = x.hint?.let { { Text(it) } }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = when { !x.number -> KeyboardType.Text; x.decimals -> KeyboardType.Decimal; else -> KeyboardType.Number }))
        }
        f.live?.invoke(values)?.let { Text(it, style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary) }
        error?.let { Banner(it, tone = if (anyway) Tone.Warn else Tone.Bad) }
        PrimaryButton(if (anyway) "Save anyway" else f.button, busy = busy, enabled = f.fields.all { !it.needed || it.options.isNotEmpty() || values[it.key].orEmpty().isNotBlank() }, onClick = {
            busy = true; error = null
            scope.launch {
                val body = JSONObject().put("client_ref", ref)
                f.fields.forEach { x -> values[x.key]?.trim()?.takeIf { it.isNotBlank() }?.let { body.put(x.key, it) } }
                if (anyway) body.put("confirm", true)
                try { f.save(body); android.widget.Toast.makeText(context, "Saved", android.widget.Toast.LENGTH_SHORT).show(); onDone() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    anyway = (e as? ApiException)?.reason in listOf("LOW_WATER", "TOO_MANY_BAGS")
                    error = e.message ?: "Could not save. Check the internet and try again."
                } finally { busy = false }
            }
        })
    }
}
