package com.example.psbill.ui.screens

import androidx.compose.foundation.clickable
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
 * the plan (boxes to fetch, ice to check), the freezer, then the cooler boxes and where each one is.
 * The normal way: water is sealed in the 1 kg bags FIRST and then frozen, so a power cut loses nothing - the bags
 * freeze again. A box goes out together with its ice, for 24 hours (48 at most).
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
    return if (parts.isEmpty()) "Nothing to pay" else parts.joinToString(" + ") + " = ${Fmt.kes(bags * price + rent)}"
}

/** The rent of the time agreed (server: ice.rent_ahead): 48 hours at KES 50 a day = 100. */
internal fun rentAhead(rent: Double, every: String, hours: Int): Double = if (every == "DAY") rent * ((hours + 23) / 24) else rent

/** "10 kg of ice = 10 litres of water": a bag is 1 kg, and 1 kg of ice is 1 litre. */
internal fun iceWater(kg: Double?): String = "${n(kg)} kg of ice = ${n(kg)} litres of water"

/** "today 16:40", "tomorrow 09:00", "Mon 4 Jan 09:00" */
internal fun whenText(iso: String, today: String = Fmt.today()): String = when (val d = Fmt.dayIso(iso)) {
    null -> "—"
    today -> "today"
    Fmt.shiftDay(today, 1) -> "tomorrow"
    Fmt.shiftDay(today, -1) -> "yesterday"
    else -> Fmt.day(d)
} + " " + Fmt.clock(iso)

/** One input of a [FormSheet]; [options] makes it a choice of chips. */
internal data class Field(val key: String, val label: String, val initial: String = "", val number: Boolean = true, val decimals: Boolean = false,
                          val hint: String? = null, val options: List<Pair<String, String>> = emptyList(), val needed: Boolean = true)

internal class Form(val title: String, val fields: List<Field>, val button: String, val about: String? = null,
                   val live: ((Map<String, String>) -> String?)? = null,
                   /** after [key] was typed: other fields that follow from it (bags left -> bags to add) */
                   val follow: ((key: String, values: Map<String, String>) -> Map<String, String>)? = null, val save: suspend (JSONObject) -> Unit)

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
        val fix: suspend (String, JSONObject) -> Unit = { id, body -> api.post("$base/batches/$id/done", body) }
        if (o.arr("plan").isNotEmpty()) item(key = "plan") {
            PlanCard(o.arr("plan"), openPlace = { place = it }, check = { id -> o.arr("freezing").firstOrNull { it.s("id") == id }?.let { form = readyForm(it, fix) } })
        }
        freezer(o, open = { form = it }, send = ::send, fix = fix, undo = { api.delete("$base/batches/$it") }, reload = res.reload)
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
    place?.let { id -> PlaceSheet(api, base, id, onChanged = res.reload) { back -> place = null; if (back != null) form = takeBackForm(back, send("/places/$id/return")) } }
}

/** What to do next, late things first. The attendant works down this list. */
@Composable
internal fun PlanCard(plan: List<JSONObject>, openPlace: (String) -> Unit, check: (String) -> Unit) = AppCard {
    SectionHeader("Plan")
    plan.forEachIndexed { i, p ->
        if (i > 0) RowDivider(0.dp)
        val tap: (() -> Unit)? = when (p.s("kind")) { "COLLECT" -> { { openPlace(p.s("placement_id")) } }; "CHECK" -> { { check(p.s("batch_id")) } }; else -> null }
        val (title, sub) = planText(p)
        Row((if (tap != null) Modifier.clickable(onClick = tap) else Modifier).fillMaxWidth().heightIn(min = Space.touch).padding(vertical = Space.sm), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = if (p.b("late")) AjiriwaColors.Danger else AjiriwaColors.TextSecondary)
            }
            if (p.b("late")) Tag(if (p.s("kind") == "COLLECT") "Late" else "Now", AjiriwaColors.Danger)
        }
    }
}

internal fun planText(p: JSONObject): Pair<String, String> = when (p.s("kind")) {
    "COLLECT" -> "Fetch ${p.s("box")} from ${p.s("place")}" to (if (p.b("late")) "Was due back " else "Back by ") + whenText(p.s("at"))
    "CHECK" -> "Check the ice: " + (if (p.i("bags") > 0) "${p.i("bags")} bags" else "${n(p.d("litres"))} litres") to "Freezing since ${whenText(p.s("at"))}"
    "PACK" -> "Pack ${n(p.d("kg"))} kg of loose ice" to "Into 1 kg bags"
    else -> "Buy packing bags" to (if (p.i("bags") <= 0) "None left" else "Only ${p.i("bags")} left")
}

/** On the attendant's first page: the boxes to fetch today, hidden while there is no ice or nothing is out. */
@Composable
fun IcePlanHint(ctx: ModuleContext) {
    val api = remember(ctx.server, ctx.partnerId) { Api(ctx) }
    val res = rememberResource(api, "/api/v1/ice/${ctx.partnerId}")
    val next = res.data.arr("plan").filter { it.s("kind") == "COLLECT" }
    if (next.isEmpty()) return
    val (title, sub) = planText(next.first())
    Banner(title, sub + if (next.size > 1) ", and ${next.size - 1} more" else "", if (next.first().b("late")) Tone.Bad else Tone.Info, "Ice plan") { ctx.navigateTo("ice") }
}

@Composable
private fun NotSetUp(owner: Boolean, start: () -> Unit) = AppCard {
    Text("Ice cubes", style = MaterialTheme.typography.titleLarge, color = AjiriwaColors.TextPrimary)
    Spacer(Modifier.height(Space.sm))
    Text("Follow the ice from the water tank to the customer: water sealed in 1 kg bags, frozen, and the cooler box each bag went out in.",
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

@OptIn(ExperimentalLayoutApi::class)
private fun LazyListScope.freezer(o: JSONObject, open: (Form) -> Unit, send: (String) -> (suspend (JSONObject) -> Unit),
                                  fix: suspend (String, JSONObject) -> Unit, undo: suspend (String) -> Unit, reload: () -> Unit) {
    val fz = o.obj("freezer")
    val bags = o.i("packing_bags")
    val loose = fz.d("loose_kg") ?: 0.0
    item(key = "freezer") {
        AppCard {
            SectionHeader("In the freezer", subtitle = iceWater(fz.d("total_kg")))
            Row(Modifier.fillMaxWidth().padding(vertical = Space.sm)) {
                listOfNotNull(n(fz.d("bags")) to "1 kg bags ready", ("${fz.i("refreezing")}" to "freezing again").takeIf { fz.i("refreezing") > 0 },
                    ("${n(loose)} kg" to "loose ice").takeIf { loose > 0 }, "$bags" to "empty bags left").forEach { (v, l) ->
                    Column(Modifier.weight(1f)) {
                        Text(v, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary)
                        Text(l, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    }
                }
            }
            val water = o.obj("water")
            val have = if (water != null) "${water.s("name")} has ${Fmt.litres(water.d("litres"))}. " else ""
            PrimaryButton("Fill bags and freeze", icon = Icons.Filled.WaterDrop, enabled = bags > 0, onClick = { open(bagsForm(have, bags, send("/batches"))) })
            if (loose >= 1 && bags > 0) {
                Spacer(Modifier.height(Space.sm))
                OutlinedButton(modifier = Modifier.fillMaxWidth().heightIn(min = Space.touch), onClick = {
                    open(Form("Pack loose ice", listOf(Field("bags", "How many 1 kg bags", minOf(loose.toInt(), bags).toString())), "Save",
                        about = "You can pack up to ${minOf(loose.toInt(), bags)} now.", save = send("/pack"),
                        live = { v -> v["bags"]?.toIntOrNull()?.let { "Takes $it kg of loose ice and $it empty bags" } }))
                }) { Text("Pack loose ice") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                TextButton(onClick = {
                    open(Form("Empty bags bought", listOf(Field("count", "How many bags"),
                        Field("cost", "What you paid for all of them (KES)", needed = false)), "Save", save = send("/bags")))
                }) { Text("Bags bought") }
                if (fz.i("bags") > 0) TextButton(onClick = {
                    open(Form("The power went off", listOf(Field("bags", "Bags that melted", "${fz.i("bags")}")), "Freeze them again",
                        about = "The water is still in the sealed bags. Keep the freezer closed and they freeze again. Nothing is lost, and they cannot be sent until they are hard.",
                        save = send("/refreeze")))
                }) { Text("Power went off") }
                TextButton(onClick = {
                    open(Form("Ice thrown away", listOf(Field("bags", "1 kg bags", needed = false), Field("kg", "Loose ice in kg", decimals = true, needed = false)),
                        "Save", about = "Only ice you cannot freeze again, like burst bags.", save = send("/melted")))
                }) { Text("Thrown away") }
                TextButton(onClick = {
                    open(Form("Freeze loose ice", listOf(Field("litres", "Litres of water", decimals = true)), "Save",
                        about = have + "For trays or a tub. Bags are safer: if the power goes off the water stays inside.", save = send("/batches")))
                }) { Text("Freeze without bags") }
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
                        Text(batchName(b), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                        Text((if (b.b("refreeze")) "Again after a power cut, " else "Put in ") + Fmt.ago(b.s("started_at")), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    }
                    FilledTonalButton(onClick = { open(readyForm(b, fix)) }, modifier = Modifier.heightIn(min = Space.touch)) { Text("It is ready") }
                }
            }
        }
    }
    val ready = o.arr("ready")
    if (ready.isNotEmpty()) item(key = "ready") { MadeLately(ready, open = { open(readyForm(it, fix)) }, undo = undo, reload = reload) }
}

private fun batchName(b: JSONObject) = if (b.i("bags") > 0) "${b.i("bags")} bags" + (if (b.b("refreeze")) "" else " (${n(b.d("litres"))} litres)") else "${n(b.d("litres"))} litres, loose"

internal fun bagsForm(have: String, empty: Int, save: suspend (JSONObject) -> Unit) = Form("Fill bags and freeze", listOf(
    Field("bags", "How many 1 kg bags", hint = "You have $empty empty bags")), "Save",
    about = have + "Put 1 litre of water in each bag, seal it, then freeze it.",
    live = { v -> v["bags"]?.toIntOrNull()?.takeIf { it > 0 }?.let { "$it litres of water + $it bags = $it kg of ice" } }, save = save)

private fun readyForm(b: JSONObject, fix: suspend (String, JSONObject) -> Unit): Form = if (b.i("bags") > 0) Form("Is the ice hard?",
    listOf(Field("bags", "Good bags", "${if (b.s("status") == "READY") b.i("bags_ready") else b.i("bags")}")), "Save",
    about = "${b.i("bags")} bags went in. Take off any that burst.",
    live = { v -> v["bags"]?.toIntOrNull()?.let { b.i("bags") - it }?.takeIf { it > 0 }?.let { "$it burst" } },
    save = { fix(b.s("id"), it) })
else Form("Weigh the ice",
    listOf(Field("kg", "Kilos of ice", plain(b.d("kg")), decimals = true)), "Save",
    about = "From ${n(b.d("litres"))} litres of water.",
    live = { v ->
        v["kg"]?.toDoubleOrNull()?.let { kg ->
            val lost = (b.d("litres") ?: 0.0) - kg
            if (lost >= 0.1) "${n(lost)} litres did not become ice (spilled, melted or left in the trays)" else null
        }
    },
    save = { fix(b.s("id"), it) })

private fun madeName(b: JSONObject) = if (b.i("bags") > 0) "${b.i("bags_ready")} good bags of ${b.i("bags")}" + (if (b.b("refreeze")) ", frozen again" else "")
    else "${n(b.d("kg"))} kg from ${n(b.d("litres"))} litres"

@Composable
private fun MadeLately(rows: List<JSONObject>, open: (JSONObject) -> Unit, undo: suspend (String) -> Unit, reload: () -> Unit) {
    var picked by remember { mutableStateOf<JSONObject?>(null) }
    AppCard {
        SectionHeader("Ice made lately", subtitle = "Tap one to correct it")
        rows.forEach { b ->
            ListRow(title = madeName(b), subtitle = Fmt.dateTime(b.s("done_at")), onClick = { picked = b })
        }
    }
    picked?.let { b ->
        Ask(madeName(b), if (b.b("refreeze")) "Count the good bags again, or undo it." else "Correct it, or undo it: the water goes back to the tank.",
            yes = "Correct it", no = "Undo", onYes = { picked = null; open(b) }, onNo = { undo(b.s("id")); reload() }) { picked = null }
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
                    else if (at == null) Tag("With you", AjiriwaColors.Success) else if (at.b("late")) Tag("Late", AjiriwaColors.Danger) else Tag("At a customer", AjiriwaColors.Primary)
                }
                if (at != null) {
                    val t = at.obj("totals")
                    KeyValue("In the box", "${at.i("in_box")} bags", strong = true)
                    Text(iceWater(at.i("in_box").toDouble()), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    if (at.s("due_back_at").isNotBlank()) KeyValue(if (at.b("late")) "Was due back" else "Box back by", whenText(at.s("due_back_at")), valueColor = if (at.b("late")) AjiriwaColors.Danger else AjiriwaColors.TextPrimary)
                    KeyValue("Rent", rentText(at.d("rent"), at.s("rent_every")).removePrefix("Rent "))
                    at.obj("rent_due").d("due")?.takeIf { it >= 1 }?.let { KeyValue("Rent not charged yet", Fmt.kes(it), valueColor = AjiriwaColors.Warning) }
                    (t.d("unlinked") ?: 0.0).takeIf { it >= 1 }?.let { KeyValue("Not paid yet", Fmt.kes(it), valueColor = AjiriwaColors.Warning, strong = true) }
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), modifier = Modifier.padding(top = Space.sm)) {
                        OutlinedButton(onClick = { open(takeBackForm(at, send("/places/${at.s("id")}/return"))) }, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("Take box back") }
                        PrimaryButton("Add ice", modifier = Modifier.weight(1f), onClick = { open(dropForm(o, b, at, send("/places/${at.s("id")}/drops"))) })
                    }
                } else {
                    Text(rentText(b.d("rent"), b.s("rent_every")), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), modifier = Modifier.padding(top = Space.sm)) {
                        if (b.s("status") == "ACTIVE") OutlinedButton(onClick = { open(placeForm(o, b, owner, send("/boxes/${b.s("id")}/place"))) }, modifier = Modifier.weight(1f).heightIn(min = Space.touch)) { Text("Send out with ice") }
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
    Field("rent_every", "Rent is paid", b.s("rent_every", "DAY"), options = EVERY),
    if (b != null) Field("status", "The box is", b.s("status", "ACTIVE"), options = listOf("ACTIVE" to "In use", "LOST" to "Lost", "RETIRED" to "Broken or sold")) else null), "Save", save = save,
    about = if (b == null) "If you leave the bags empty we start with 5 for 4.5 litres and 10 for 10 litres." else null)

private val HOURS = listOf("24" to "24 hours", "48" to "48 hours")
private val PAY = listOf("" to "M-Pesa or later", "CASH" to "Cash now")

/** The box and its ice go out as one thing: one save, one order. */
internal fun placeForm(o: JSONObject, b: JSONObject, owner: Boolean, save: suspend (JSONObject) -> Unit): Form {
    val ready = o.obj("freezer").i("bags")
    val price = o.d("price") ?: 0.0
    return Form("Send out ${b.s("name")} with ice", listOfNotNull(
        Field("place", "Name of the place", number = false, hint = "Like Kilimani Wines & Spirits"),
        Field("phone", "Phone they pay M-Pesa with"),
        Field("bags", "1 kg bags in the box", minOf(ready, b.i("bags_fit")).coerceAtLeast(0).toString(), hint = "$ready ready in the freezer, the box holds ${b.i("bags_fit")}"),
        Field("hours", "Box comes back after", "24", options = HOURS),
        if (owner) Field("rent", "Rent (KES)", plain(b.d("rent")), needed = false) else null,
        if (owner) Field("rent_every", "Rent is paid", b.s("rent_every", "DAY"), options = EVERY) else null,
        Field("paid", "How they pay", "", options = PAY)),
        "Send it out", about = if (owner) null else rentText(b.d("rent"), b.s("rent_every")), save = save,
        live = { v ->
            val bags = v["bags"]?.toIntOrNull() ?: 0
            val rent = rentAhead(v["rent"]?.toDoubleOrNull() ?: b.d("rent") ?: 0.0, v["rent_every"] ?: b.s("rent_every", "DAY"), v["hours"]?.toIntOrNull() ?: 24)
            if (bags <= 0) "Type the bags that go in the box" else iceWater(bags.toDouble()) + "\n" + dropTotal(bags, price, rent)
        })
}

/** More ice in a box that is out: what is still inside + what is added = what is in the box now; only the added bags are paid. */
internal fun dropForm(o: JSONObject, box: JSONObject, at: JSONObject, save: suspend (JSONObject) -> Unit): Form {
    val ready = o.obj("freezer").i("bags")
    val fit = box.i("bags_fit")
    val had = at.i("in_box")
    val due = at.obj("rent_due").d("due") ?: 0.0
    fun add(left: Int) = minOf(ready, fit - left).coerceAtLeast(0)
    return Form("Add ice at ${at.s("place")}", listOfNotNull(
        if (had > 0) Field("bags_left", "Bags still in the box", hint = "You left $had last time") else null,
        Field("bags", "Bags you are adding", if (had > 0) "" else add(0).toString(), hint = "$ready ready in the freezer"),
        Field("hours", "Box comes back after", "${at.i("return_hours", 24)}", options = HOURS),
        if (due >= 1) Field("rent", "Rent not charged yet (KES)", plain(due), needed = false) else null,
        Field("paid", "How they pay", "", options = PAY)),
        "Save", save = save,
        follow = { key, v -> if (key == "bags_left") v[key]?.toIntOrNull()?.let { mapOf("bags" to add(it).toString()) } ?: emptyMap() else emptyMap() },
        live = { v ->
            val left = v["bags_left"]?.toIntOrNull() ?: 0
            val bags = v["bags"]?.toIntOrNull()
            if (bags == null) "Count the bags still in the box first"
            else (if (had > 0) "$left left + $bags new = ${left + bags} bags in the box" else "$bags bags in the box") +
                "\nTo pay: " + dropTotal(bags, o.d("price") ?: 0.0, v["rent"]?.toDoubleOrNull() ?: 0.0)
        })
}

internal fun takeBackForm(at: JSONObject, save: suspend (JSONObject) -> Unit): Form {
    val due = at.obj("rent_due").d("due") ?: 0.0
    return Form("Take the box back from ${at.s("place")}", if (due < 1) emptyList() else listOf(
        Field("rent", "Rent not charged yet (KES)", plain(due), hint = "They kept the box longer. Type 0 to let it go.", needed = false),
        Field("paid", "How they pay", "", options = PAY)),
        "The box is back", about = "What they still owe stays on their orders.", save = save)
}

/** One box at one place: money, every delivery, take the box back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaceSheet(api: Api, base: String, id: String, onChanged: () -> Unit, onClose: (JSONObject?) -> Unit) {
    val res = rememberResource(api, "$base/places/$id")
    var wrong by remember { mutableStateOf<JSONObject?>(null) }
    ModalBottomSheet(onDismissRequest = { onClose(null) }, containerColor = AjiriwaColors.Surface) { PlaceDetail(res, onBack = { onClose(res.data) }, onUndo = { wrong = it }) }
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
        KeyValue("Bags sent", "${t.i("bags")}")
        Text(iceWater(t.d("kg")), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        if (p.s("returned_at").isNotBlank()) KeyValue("Box came back", whenText(p.s("returned_at")))
        else if (p.s("due_back_at").isNotBlank()) KeyValue(if (p.b("late")) "Was due back" else "Box back by", whenText(p.s("due_back_at")), valueColor = if (p.b("late")) AjiriwaColors.Danger else AjiriwaColors.TextPrimary)
        KeyValue("Ice and rent charged", Fmt.kes(t.d("amount")))
        paidLine(t).takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary) }
        KeyValue(rentText(p.d("rent"), p.s("rent_every")), p.obj("rent_due").d("due")?.takeIf { it >= 1 }?.let { "${Fmt.kes(it)} not charged yet" } ?: "up to date")
        SectionHeader("Deliveries", subtitle = if (p.arr("drops").isEmpty()) "None yet" else null)
        p.arr("drops").forEach { d ->
            val open = (d.d("unlinked") ?: 0.0) >= 1
            Row(Modifier.fillMaxWidth().padding(vertical = Space.sm), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(listOfNotNull("${d.i("bags")} bags added".takeIf { d.i("bags") > 0 }, (d.d("rent") ?: 0.0).takeIf { it > 0 }?.let { "rent ${Fmt.kes(it)}" }).joinToString(" + "),
                        style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextPrimary)
                    Text(listOfNotNull(Fmt.dateTime(d.s("at")), d.d("bags_left")?.let { "${n(it)} still inside" }).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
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
            } else OutlinedTextField(values[x.key].orEmpty(), { v ->
                values[x.key] = if (x.number) cleanNumber(v, x.decimals) else v; anyway = false
                f.follow?.invoke(x.key, values)?.let { values.putAll(it) }
            },
                label = { Text(x.label) }, supportingText = x.hint?.let { { Text(it) } }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = when { !x.number -> KeyboardType.Text; x.decimals -> KeyboardType.Decimal; else -> KeyboardType.Number }))
        }
        f.live?.invoke(values)?.let {
            Surface(color = AjiriwaColors.PrimaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                Text(it, Modifier.padding(Space.md), style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.OnPrimaryContainer)
            }
        }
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
