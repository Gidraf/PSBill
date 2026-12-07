package com.example.psbill.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.ui.components.ProductThumb
import com.example.psbill.ui.theme.AjiriwaColors
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException

/*
 * Owner catalogue on the phone (owner 2026-12-07: shops use the app far more than the web). Same endpoints as the web
 * catalogue: products (/api/v1/products), families + bundles (/api/v1/products/parent-products, is_combination +
 * combination_items), product -> family (parent-products/<id>/children) and Link to stock
 * (/api/v1/stock/<pid>/restock-products + link-products). Owner only: the server's staff_fence answers 403 OWNER_ONLY.
 */

private val CJSON = "application/json; charset=utf-8".toMediaType()
private val cMain = Handler(Looper.getMainLooper())

internal fun cCall(url: String, headers: Headers, method: String, body: JSONObject?, done: (Boolean, String, Int) -> Unit) {
    val b = Request.Builder().url(url).headers(headers)
    when (method) {
        "GET" -> b.get()
        "DELETE" -> if (body == null) b.delete() else b.delete(body.toString().toRequestBody(CJSON))
        else -> b.method(method, (body ?: JSONObject()).toString().toRequestBody(CJSON))
    }
    com.example.psbill.core.ActivityLog.client.newCall(b.build()).enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { cMain.post { done(false, "No connection: ${e.message}", 0) } }
        override fun onResponse(call: Call, response: Response) {
            val t = response.body?.string().orEmpty(); val ok = response.isSuccessful; val c = response.code
            response.close(); cMain.post { done(ok, t, c) }
        }
    })
}

/** The server's words: {error} / {message} / {errors: {field: [..]}}; 403 = owner only. */
internal fun cError(text: String, code: Int): String {
    val o = runCatching { JSONObject(text) }.getOrNull()
    if (code == 403 || o?.optString("code") == "OWNER_ONLY") return "Only the business owner can do this."
    val errs = o?.optJSONObject("errors")?.let { e ->
        e.keys().asSequence().mapNotNull { k -> e.optJSONArray(k)?.optString(0)?.takeIf { it.isNotBlank() } ?: e.optString(k).takeIf { it.isNotBlank() } }
            .joinToString(" ")
    }
    return o?.optString("error")?.takeIf { it.isNotBlank() } ?: errs?.takeIf { it.isNotBlank() }
        ?: o?.optString("message")?.takeIf { it.isNotBlank() } ?: if (code == 0) text else "Not saved ($code)"
}

internal fun cList(text: String, vararg keys: String): List<JSONObject> = runCatching {
    val root = JSONObject(text)
    val a = keys.firstNotNullOfOrNull { root.optJSONArray(it) } ?: JSONArray()
    (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}.getOrDefault(emptyList())

internal fun cNum(v: Double): String = if (v.isNaN()) "" else if (v % 1.0 == 0.0) v.toLong().toString() else String.format(java.util.Locale.US, "%.2f", v)
private fun cPrice(p: JSONObject): Double =
    (p.optString("price").ifBlank { p.optString("selling_price") }).replace(",", "").toDoubleOrNull() ?: 0.0
/** "20L refill" -> 20 L, "500ml water" -> 0.5 L, "6kg gas" -> 6 kg, "24 x 500ml" -> 12 L (same as the web). */
internal fun guessHolds(name: String): Pair<Double, String>? {
    val text = name.lowercase().replace(",", ".")
    val m = Regex("""(\d+(?:\.\d+)?)\s*(ml|l|lt|ltr|ltrs|litres?|liters?|kg|kgs|g)\b""").find(text) ?: return null
    var v = m.groupValues[1].toDoubleOrNull() ?: return null
    val u = m.groupValues[2]
    val unit = when { u == "ml" -> { v /= 1000; "L" }; u.startsWith("kg") -> "kg"; u == "g" -> { v /= 1000; "kg" }; else -> "L" }
    Regex("""(\d+)\s*[x*]\s*$""").find(text.substring(0, m.range.first))?.groupValues?.get(1)?.toIntOrNull()
        ?.takeIf { it > 1 }?.let { v *= it }
    return Math.round(v * 1000) / 1000.0 to unit
}

/** Names that never hold water / gas (empty bottle, delivery ...): no amount needed. */
internal val NO_AMOUNT = Regex("""\b(empty|dispenser|delivery|tap|cap|caps|handle|stand|pump|deposit)\b""", RegexOption.IGNORE_CASE)

/** What a product still misses for the stock to count right: "family" / "amount" / null (fine). */
internal fun missingHolds(p: JSONObject): String? {
    if (NO_AMOUNT.containsMatchIn(p.optString("name"))) return null
    val fam = p.optString("parent_product_id").takeIf { it.isNotBlank() && it != "null" }
    val q = p.optJSONObject("holds")?.let { if (it.isNull("quantity")) null else it.optDouble("quantity") }
    return when { fam == null && q == null -> "family"; q == null || q.isNaN() -> "amount"; else -> null }
}

private fun s(o: JSONObject, k: String) = o.optString(k).takeIf { it.isNotBlank() && it != "null" } ?: ""

/** A picked photo -> JPEG (longest side 1280) as base64 for `image_string` (the server makes the WebP). */
private fun pictureBase64(context: android.content.Context, uri: Uri): Pair<String, Bitmap>? = runCatching {
    val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1280) sample *= 2
    val bmp0 = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val scale = 1280f / maxOf(bmp0.width, bmp0.height)
    val bmp = if (scale < 1f) Bitmap.createScaledBitmap(bmp0, (bmp0.width * scale).toInt(), (bmp0.height * scale).toInt(), true) else bmp0
    val out = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
    "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP) to bmp
}.getOrNull()

/** A choice list: a button showing the current pick, a menu of options. */
@Composable
internal fun CPicker(label: String, current: String, options: List<Pair<String, String>>, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth()) {
                Text(label, fontSize = 10.sp, color = AjiriwaColors.TextMuted)
                Text(options.firstOrNull { it.first == current }?.second ?: "Choose", color = AjiriwaColors.TextPrimary, fontSize = 14.sp)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onPick(id) }) }
        }
    }
}

@Composable
private fun Problem(msg: String?, onDismiss: () -> Unit) {
    msg ?: return
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Not saved") }, text = { Text(msg) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } })
}

// ---------------------------------------------------------------- products

/**
 * New / edit a product: name, price, family, description, picture, shown to customers or hidden. The family is set
 * through parent-products/<id>/children (like the web's Families). Delete = soft delete on the server.
 */
@Composable
fun ProductEditDialog(base: String, headers: () -> Headers, product: JSONObject?, families: List<JSONObject>,
                      onDone: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val id = product?.let { s(it, "id") } ?: ""
    val oldFamily = product?.let { s(it, "parent_product_id") } ?: ""
    var name by remember { mutableStateOf(product?.optString("name").orEmpty()) }
    var price by remember { mutableStateOf(product?.let { cNum(cPrice(it)) }.orEmpty()) }
    var desc by remember { mutableStateOf(product?.let { s(it, "description") }.orEmpty()) }
    var family by remember { mutableStateOf(oldFamily) }
    var hidden by remember { mutableStateOf(product?.optBoolean("is_hidden") ?: false) }
    val oldHolds = product?.optJSONObject("holds")
    var holdsQty by remember { mutableStateOf(oldHolds?.takeIf { !it.isNull("quantity") }?.optDouble("quantity")?.let { cNum(it) }.orEmpty()) }
    var holdsUnit by remember { mutableStateOf(oldHolds?.let { s(it, "unit") }?.ifBlank { null }
        ?: guessHolds(product?.optString("name").orEmpty())?.second ?: "L") }
    var picture by remember { mutableStateOf<Pair<String, Bitmap>?>(null) }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var askDelete by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        picture = pictureBase64(context, uri) ?: run { Toast.makeText(context, "Could not read that picture", Toast.LENGTH_SHORT).show(); null }
    }


    fun save() {
        val p = price.replace(",", "").toDoubleOrNull()
        if (name.isBlank()) { problem = "Give the product a name."; return }
        if (p == null || p < 0) { problem = "Type the price in shillings."; return }
        saving = true
        val body = JSONObject().put("name", name.trim()).put("price", cNum(p)).put("description", desc.trim()).put("is_hidden", hidden)
        picture?.let { body.put("image_string", it.first) }
        // family + how much one sale holds = its stock link (server: product_holds), so every sale takes that much
        if (family != oldFamily || id.isBlank()) body.put("parent_product_id", family)
        val q = holdsQty.replace(",", "").toDoubleOrNull()
        if (family.isNotBlank() && holdsQty.isNotBlank()) {
            if (q == null || q < 0) { saving = false; problem = "Type how much one sale holds, e.g. 20."; return }
            body.put("holds_quantity", cNum(q)).put("holds_unit", holdsUnit)
        }
        val url = if (id.isBlank()) "$base/api/v1/products" else "$base/api/v1/products/$id"
        cCall(url, headers(), if (id.isBlank()) "POST" else "PUT", body) { ok, t, c ->
            if (!ok) { saving = false; problem = cError(t, c); return@cCall }
            val pid = id.ifBlank { runCatching { JSONObject(t).optJSONObject("data")?.optString("id") }.getOrNull().orEmpty() }
            val finish = { saving = false; Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show(); onDone() }
            finish()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        containerColor = AjiriwaColors.Surface,
        title = { Text(if (id.isBlank()) "New product" else "Edit product", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val pic = picture
                    if (pic != null) androidx.compose.foundation.Image(pic.second.asImageBitmap(), "Picture",
                        Modifier.size(72.dp), contentScale = ContentScale.Crop)
                    else if (product != null) ProductThumb(product, 72.dp)
                    else Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) { Text("No picture", fontSize = 11.sp, color = AjiriwaColors.TextMuted) }
                    Spacer(Modifier.width(12.dp))
                    OutlinedButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                        Text(if (picture != null || (product != null && s(product, "image_url").isNotBlank())) "Change picture" else "Add picture")
                    }
                }
                OutlinedTextField(name, { name = it }, label = { Text("Name (e.g. 20L refill)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(price, { v -> price = v.filter { it.isDigit() || it == '.' } }, label = { Text("Price (KSh)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                CPicker("Family (groups it in reports)", family,
                    listOf("" to "No family") + families.map { s(it, "id") to it.optString("name") }, {
                        family = it
                        if (holdsQty.isBlank()) guessHolds(name)?.let { g -> holdsQty = cNum(g.first); holdsUnit = g.second }
                    }, Modifier.fillMaxWidth())
                if (family.isNotBlank()) {
                    val guess = guessHolds(name)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(holdsQty, { v -> holdsQty = v.filter { it.isDigit() || it == '.' } },
                            label = { Text("Holds per sale") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        CPicker("Unit", holdsUnit, listOf("L", "kg", "pcs", "m3", "g", "ml").map { it to it }, { holdsUnit = it }, Modifier.width(110.dp))
                    }
                    when {
                        NO_AMOUNT.containsMatchIn(name) -> Text("Empty bottles and delivery hold no water: leave it empty or 0.",
                            fontSize = 12.sp, color = AjiriwaColors.TextMuted)
                        holdsQty.isBlank() -> Text("How much one sale takes from the family's stock (a 20L refill = 20 L). " +
                            "Without it the sale takes nothing and the meter shows the water as missing.",
                            fontSize = 12.sp, color = AjiriwaColors.Warning)
                        guess != null && holdsQty.toDoubleOrNull()?.let { kotlin.math.abs(it - guess.first) > 0.001 } == true ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("The name says ${cNum(guess.first)} ${guess.second}.", fontSize = 12.sp, color = AjiriwaColors.Warning,
                                    modifier = Modifier.weight(1f))
                                TextButton(onClick = { holdsQty = cNum(guess.first); holdsUnit = guess.second }) { Text("Use ${cNum(guess.first)}") }
                            }
                        else -> {}
                    }
                } else if (name.isNotBlank() && !NO_AMOUNT.containsMatchIn(name))
                    Text("Pick its family (Water, Gas ...) so its sales take stock.", fontSize = 12.sp, color = AjiriwaColors.Warning)
                OutlinedTextField(desc, { desc = it }, label = { Text("Description (optional)") }, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = !hidden, onCheckedChange = { hidden = !it })
                    Spacer(Modifier.width(8.dp))
                    Text(if (hidden) "Hidden from customers" else "Customers can order it", color = AjiriwaColors.TextPrimary, fontSize = 13.sp)
                }
                if (id.isNotBlank()) TextButton(onClick = { askDelete = true }) { Text("Delete product", color = AjiriwaColors.Danger) }
            }
        },
        confirmButton = { Button(enabled = !saving, onClick = { save() }) { Text(if (saving) "Saving..." else "Save") } },
        dismissButton = { TextButton(enabled = !saving, onClick = onClose) { Text("Cancel") } },
    )
    if (askDelete) AlertDialog(
        onDismissRequest = { askDelete = false },
        title = { Text("Delete ${product?.optString("name")}?") },
        text = { Text("Customers can no longer order it. Past orders keep it.") },
        confirmButton = {
            TextButton(onClick = {
                askDelete = false; saving = true
                cCall("$base/api/v1/products/$id", headers(), "DELETE", null) { ok, t, c ->
                    saving = false
                    if (ok) { Toast.makeText(context, "Deleted", Toast.LENGTH_SHORT).show(); onDone() } else problem = cError(t, c)
                }
            }) { Text("Delete", color = AjiriwaColors.Danger) }
        },
        dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Cancel") } },
    )
    Problem(problem) { problem = null }
}

// ---------------------------------------------------------------- families

/** Families (parent products that are not bundles): Water, Bottles, Gas ... New, rename, delete. */
@Composable
fun FamiliesDialog(base: String, headers: () -> Headers, families: List<JSONObject>, products: List<JSONObject>,
                   onChanged: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var newName by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    var editName by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var askDelete by remember { mutableStateOf<JSONObject?>(null) }
    fun count(f: JSONObject) = products.count { s(it, "parent_product_id") == s(f, "id") }
        .let { n -> maxOf(n, f.optJSONArray("child_products")?.length() ?: 0) }

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = AjiriwaColors.Surface,
        title = { Text("Families", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("A family groups products for stock and accounting: Water holds 5L, 10L and 20L refills.",
                    color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(newName, { newName = it }, label = { Text("New family") }, singleLine = true, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Button(enabled = !busy && newName.isNotBlank(), onClick = {
                        busy = true
                        cCall("$base/api/v1/products/parent-products", headers(), "POST",
                            JSONObject().put("name", newName.trim()).put("is_combination", false)) { ok, t, c ->
                            busy = false
                            if (ok) { newName = ""; Toast.makeText(context, "Family added", Toast.LENGTH_SHORT).show(); onChanged() } else problem = cError(t, c)
                        }
                    }) { Text("Add") }
                }
                if (families.isEmpty()) Text("No families yet.", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                families.forEach { f ->
                    if (editing?.let { s(it, "id") } == s(f, "id")) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(editName, { editName = it }, singleLine = true, modifier = Modifier.weight(1f))
                            TextButton(enabled = !busy && editName.isNotBlank(), onClick = {
                                busy = true
                                cCall("$base/api/v1/products/parent-products/${s(f, "id")}", headers(), "PUT",
                                    JSONObject().put("name", editName.trim())) { ok, t, c ->
                                    busy = false
                                    if (ok) { editing = null; onChanged() } else problem = cError(t, c)
                                }
                            }) { Text("Save") }
                        }
                    } else Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable { editing = f; editName = f.optString("name") }) {
                            Text(f.optString("name"), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                            Text("${count(f)} products · tap to rename", color = AjiriwaColors.TextMuted, fontSize = 11.sp)
                        }
                        TextButton(onClick = { askDelete = f }) { Text("Delete", color = AjiriwaColors.Danger, fontSize = 12.sp) }
                    }
                    HorizontalDivider(color = AjiriwaColors.Border)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
    askDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { askDelete = null },
            title = { Text("Delete the family ${f.optString("name")}?") },
            text = { Text("Its products stay, without a family. Stock items are not touched.") },
            confirmButton = {
                TextButton(onClick = {
                    askDelete = null
                    cCall("$base/api/v1/products/parent-products/${s(f, "id")}", headers(), "DELETE", null) { ok, t, c ->
                        if (ok) onChanged() else problem = cError(t, c)
                    }
                }) { Text("Delete", color = AjiriwaColors.Danger) }
            },
            dismissButton = { TextButton(onClick = { askDelete = null }) { Text("Cancel") } },
        )
    }
    Problem(problem) { problem = null }
}

// ---------------------------------------------------------------- bundles

private data class BLine(val type: String, val id: String, val name: String, val qty: Double, val price: Double)

/**
 * New / edit a bundle (parent product with is_combination): products or families x quantity, sold at one price
 * (default = the parts' prices added up, like the web). Supply lines (seals, caps, promo extras) are kept as they are;
 * they are edited in Bundles & supplies. Packed stock is the Tanks screen's Pack.
 */
@Composable
fun BundleFormDialog(base: String, headers: () -> Headers, bundle: JSONObject?, products: List<JSONObject>,
                     families: List<JSONObject>, onDone: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val id = bundle?.let { s(it, "id") } ?: ""
    val all = remember(bundle) {
        val a = bundle?.optJSONArray("combination_items") ?: JSONArray()
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }
    val supplies = all.filter { it.optString("type").uppercase() == "SUPPLY" }
    val byId = remember(products) { products.associateBy { s(it, "id") } }
    val famById = remember(families) { families.associateBy { s(it, "id") } }
    var name by remember { mutableStateOf(bundle?.optString("name").orEmpty()) }
    var desc by remember { mutableStateOf(bundle?.let { s(it, "description") }.orEmpty()) }
    var lines by remember(bundle) {
        mutableStateOf(all.filter { it.optString("type").uppercase() != "SUPPLY" }.map { x ->
            val t = x.optString("type").uppercase().ifBlank { "PRODUCT" }
            val xid = s(x, "id")
            val nm = if (t == "PARENT") famById[xid]?.optString("name") ?: "Family" else byId[xid]?.optString("name") ?: "Product"
            val pr = x.optDouble("selling_price").takeIf { !it.isNaN() && it > 0 }
                ?: (if (t == "PARENT") famById[xid]?.optDouble("selling_price") else byId[xid]?.let { cPrice(it) })?.takeIf { !it.isNaN() } ?: 0.0
            BLine(t, xid, nm, x.optDouble("quantity", 1.0), pr)
        })
    }
    val sum = lines.sumOf { it.qty * it.price }
    var price by remember { mutableStateOf(bundle?.optDouble("selling_price")?.takeIf { !it.isNaN() && it > 0 }?.let { cNum(it) } ?: "") }
    var picking by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var askDelete by remember { mutableStateOf(false) }

    fun items(): JSONArray = JSONArray().apply {
        lines.forEach {
            put(JSONObject().put("type", it.type).put("id", it.id).put("quantity", it.qty)
                .put("selling_price", it.price).put("buying_price", 0))
        }
        supplies.forEach { put(it) }
    }

    fun save() {
        if (name.isBlank()) { problem = "Give the bundle a name."; return }
        if (lines.isEmpty()) { problem = "Add at least one product to the bundle."; return }
        val want = price.replace(",", "").toDoubleOrNull() ?: sum
        saving = true
        val body = JSONObject().put("name", name.trim()).put("description", desc.trim()).put("is_combination", true)
            .put("combination_items", items()).put("selling_price", want)
        val done = { saving = false; Toast.makeText(context, "Bundle saved", Toast.LENGTH_SHORT).show(); onDone() }
        if (id.isNotBlank()) cCall("$base/api/v1/products/parent-products/$id", headers(), "PUT", body) { ok, t, c ->
            if (ok) done() else { saving = false; problem = cError(t, c) }
        } else cCall("$base/api/v1/products/parent-products", headers(), "POST", body) { ok, t, c ->
            if (!ok) { saving = false; problem = cError(t, c); return@cCall }
            // the server prices a new bundle as its parts added up; a typed price is set right after
            val newId = runCatching { JSONObject(t).optString("id") }.getOrNull().orEmpty()
            if (newId.isBlank() || kotlin.math.abs(want - sum) < 0.005 || want <= 0) done()
            else cCall("$base/api/v1/products/parent-products/$newId", headers(), "PUT", JSONObject().put("selling_price", want)) { ok2, t2, c2 ->
                if (ok2) done() else { saving = false; problem = "Bundle made, but its price was not set: " + cError(t2, c2) }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        containerColor = AjiriwaColors.Surface,
        title = { Text(if (id.isBlank()) "New bundle" else "Edit bundle", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Sold as one product, e.g. 20L new bottle = 1 bottle + 1 x 20L refill.", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                OutlinedTextField(name, { name = it }, label = { Text("Bundle name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("In the bundle", color = AjiriwaColors.TextSecondary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                if (lines.isEmpty()) Text("Nothing yet.", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                lines.forEachIndexed { i, l ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(l.name + if (l.type == "PARENT") " (family)" else "", color = AjiriwaColors.TextPrimary, fontSize = 13.sp)
                            Text("KSh ${cNum(l.price)} each", color = AjiriwaColors.TextMuted, fontSize = 11.sp)
                        }
                        TextButton(onClick = { lines = lines.mapIndexed { j, x -> if (j == i) x.copy(qty = x.qty - 1) else x }.filter { it.qty > 0 } }) { Text("-") }
                        Text(cNum(l.qty), color = AjiriwaColors.TextPrimary)
                        TextButton(onClick = { lines = lines.mapIndexed { j, x -> if (j == i) x.copy(qty = x.qty + 1) else x } }) { Text("+") }
                    }
                }
                if (picking) {
                    val taken = lines.map { it.type + it.id }.toSet()
                    products.filter { "PRODUCT" + s(it, "id") !in taken }.forEach { p ->
                        Text("${p.optString("name")} · KSh ${cNum(cPrice(p))}", color = AjiriwaColors.Primary, fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().clickable {
                                lines = lines + BLine("PRODUCT", s(p, "id"), p.optString("name"), 1.0, cPrice(p)); picking = false
                            }.padding(vertical = 6.dp))
                    }
                    families.filter { "PARENT" + s(it, "id") !in taken && s(it, "id") != id }.forEach { f ->
                        Text("${f.optString("name")} (family)", color = AjiriwaColors.Primary, fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().clickable {
                                lines = lines + BLine("PARENT", s(f, "id"), f.optString("name"), 1.0,
                                    f.optDouble("selling_price").takeIf { !it.isNaN() } ?: 0.0); picking = false
                            }.padding(vertical = 6.dp))
                    }
                    TextButton(onClick = { picking = false }) { Text("Cancel") }
                } else OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text("Add product") }
                if (supplies.isNotEmpty()) Text("+ ${supplies.size} supplies (change them in Bundles & supplies)",
                    color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                OutlinedTextField(price, { v -> price = v.filter { it.isDigit() || it == '.' } },
                    label = { Text("Bundle price (KSh)") }, placeholder = { Text(cNum(sum)) }, singleLine = true,
                    supportingText = { Text("Parts add up to KSh ${cNum(sum)}. Empty = that.") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(desc, { desc = it }, label = { Text("Description (optional)") }, modifier = Modifier.fillMaxWidth())
                if (id.isNotBlank()) TextButton(onClick = { askDelete = true }) { Text("Delete bundle", color = AjiriwaColors.Danger) }
            }
        },
        confirmButton = { Button(enabled = !saving, onClick = { save() }) { Text(if (saving) "Saving..." else "Save bundle") } },
        dismissButton = { TextButton(enabled = !saving, onClick = onClose) { Text("Cancel") } },
    )
    if (askDelete) AlertDialog(
        onDismissRequest = { askDelete = false },
        title = { Text("Delete the bundle $name?") },
        text = { Text("Its parts stay as products. Past orders keep it.") },
        confirmButton = {
            TextButton(onClick = {
                askDelete = false; saving = true
                cCall("$base/api/v1/products/parent-products/$id", headers(), "DELETE", null) { ok, t, c ->
                    saving = false
                    if (ok) onDone() else problem = cError(t, c)
                }
            }) { Text("Delete", color = AjiriwaColors.Danger) }
        },
        dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Cancel") } },
    )
    Problem(problem) { problem = null }
}

// ---------------------------------------------------------------- link to stock

private const val NEW_ITEM = "__new__"
private data class LinkRow(val item: String, val qty: String, val newName: String, val newUnit: String)

/**
 * Link products to stock (same as the web's dialog): every product with no stock link gets the stock item it takes
 * when sold (the suggested one filled in) and how much, or a NEW stock item - which also becomes its family.
 * GET /stock/<pid>/restock-products (`linked: false`, `suggest`, `items`) -> POST /stock/<pid>/link-products.
 */
@Composable
fun LinkToStockDialog(base: String, partnerId: String, headers: () -> Headers, onDone: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var unlinked by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var items by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var rows by remember { mutableStateOf<Map<String, LinkRow>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var q by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    val stock = "$base/api/v1/stock/$partnerId"

    LaunchedEffect(reload) {
        loading = true
        cCall("$stock/restock-products", headers(), "GET", null) { ok, t, c ->
            loading = false
            if (!ok) { problem = cError(t, c); return@cCall }
            unlinked = cList(t, "products").filter { !it.optBoolean("linked", true) }
            items = cList(t, "items")
        }
    }
    fun rowOf(p: JSONObject): LinkRow = rows[s(p, "id")] ?: p.optJSONObject("suggest").let { sg ->
        LinkRow(sg?.let { s(it, "item_id") } ?: "", sg?.optDouble("quantity")?.takeIf { !it.isNaN() }?.let { cNum(it) } ?: "1", "", "pcs")
    }
    fun setRow(p: JSONObject, r: LinkRow) { rows = rows + (s(p, "id") to r) }

    fun save() {
        val links = JSONArray()
        unlinked.forEach { p ->
            val r = rowOf(p)
            if (r.item.isBlank() || (r.item == NEW_ITEM && r.newName.isBlank())) return@forEach
            val qty = r.qty.toDoubleOrNull() ?: 1.0
            val o = JSONObject().put("product_id", s(p, "id")).put("quantity", qty)
            if (r.item == NEW_ITEM) o.put("new_item", JSONObject().put("name", r.newName.trim()).put("unit", r.newUnit.ifBlank { "pcs" }))
            else o.put("item_id", r.item)
            links.put(o)
        }
        if (links.length() == 0) { problem = "Pick a stock item for at least one product."; return }
        saving = true
        cCall("$stock/link-products", headers(), "POST", JSONObject().put("links", links)) { ok, t, c ->
            saving = false
            if (!ok) { problem = cError(t, c); return@cCall }
            val r = runCatching { JSONObject(t) }.getOrNull()
            val made = cList(t, "items_created").map { it.optString("name") }
            Toast.makeText(context, "Linked ${r?.optJSONArray("linked")?.length() ?: 0} product(s)" +
                (if (made.isNotEmpty()) ", made ${made.joinToString()}" else ""), Toast.LENGTH_LONG).show()
            rows = emptyMap(); reload++; onDone()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        containerColor = AjiriwaColors.Surface,
        title = { Text("Link products to stock", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Pick the stock item each product takes when sold (20L refill takes 20 L of Water). No item yet? " +
                    "Choose New stock item: it becomes the product's family too, so reports group it.",
                    color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                if (loading) CircularProgressIndicator(color = AjiriwaColors.PrimaryAccent)
                else if (unlinked.isEmpty()) Text("Every product is linked to stock.", color = AjiriwaColors.Success, fontWeight = FontWeight.SemiBold)
                if (unlinked.size > 6) OutlinedTextField(q, { q = it }, label = { Text("Search products") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                val opts = listOf("" to "Not now") + items.map { s(it, "id") to "${it.optString("name")} (${it.optString("unit")})" } +
                    listOf(NEW_ITEM to "+ New stock item")
                unlinked.filter { q.isBlank() || it.optString("name").contains(q.trim(), ignoreCase = true) }.forEach { p ->
                    val r = rowOf(p)
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(p.optString("name"), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CPicker("Takes", r.item, opts, { v ->
                                setRow(p, r.copy(item = v, newName = if (v == NEW_ITEM && r.newName.isBlank()) p.optString("name") else r.newName))
                            }, Modifier.weight(1f))
                            Spacer(Modifier.width(8.dp))
                            OutlinedTextField(r.qty, { v -> setRow(p, r.copy(qty = v.filter { it.isDigit() || it == '.' })) },
                                label = { Text("Per sale") }, singleLine = true, modifier = Modifier.width(96.dp),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        }
                        if (r.item == NEW_ITEM) Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(r.newName, { setRow(p, r.copy(newName = it)) }, label = { Text("New item name") },
                                singleLine = true, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(8.dp))
                            OutlinedTextField(r.newUnit, { setRow(p, r.copy(newUnit = it)) }, label = { Text("Unit") },
                                singleLine = true, modifier = Modifier.width(80.dp))
                        }
                    }
                    HorizontalDivider(color = AjiriwaColors.Border)
                }
            }
        },
        confirmButton = { Button(enabled = !saving && unlinked.isNotEmpty(), onClick = { save() }) { Text(if (saving) "Saving..." else "Save links") } },
        dismissButton = { TextButton(enabled = !saving, onClick = onClose) { Text("Close") } },
    )
    Problem(problem) { problem = null }
}
