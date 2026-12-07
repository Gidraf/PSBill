package com.example.psbill.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.ui.components.EmptyState
import com.example.psbill.ui.components.GlassCard
import com.example.psbill.ui.components.PillChip
import com.example.psbill.ui.components.ProductPics
import com.example.psbill.ui.components.ProductThumb
import com.example.psbill.ui.components.SectionTitle
import com.example.psbill.ui.components.StatTile
import com.example.psbill.ui.theme.AjiriwaColors
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Obsidian Kinetic Product Catalogue (`catalogue_inventory_hub`):):
 * Search bar, Stat metrics, Bento glass cards, Live/Disabled pill chips & KSh monospaced pricing.
 */
@Composable
fun CatalogueScreen(server: String, headers: () -> Headers, modifier: Modifier = Modifier,
                    partnerId: String = "", owner: Boolean = false) {
    val client = remember { com.example.psbill.core.ActivityLog.client }
    var products by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var families by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var familyIds by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var parents by remember { mutableStateOf<List<JSONObject>>(emptyList()) }   // families + bundles (owner editors)
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    var newProduct by remember { mutableStateOf(false) }
    var familiesOpen by remember { mutableStateOf(false) }
    var bundleEdit by remember { mutableStateOf<JSONObject?>(null) }
    var newBundle by remember { mutableStateOf(false) }
    var linkOpen by remember { mutableStateOf(false) }
    val base = "https://" + server.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')

    fun load() {
        loading = true; error = null
        val base = "https://" + server.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
        // families (water, bottles, gas ...): each lists its products; an attendant without access just sees one list
        client.newCall(Request.Builder().url("$base/api/v1/products/parent-products?per_page=200").headers(headers()).build())
            .enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {}
                override fun onResponse(call: Call, response: Response) {
                    val b = response.body?.string()
                    if (response.isSuccessful) {
                        families = ProductPics.familiesFrom(b); familyIds = ProductPics.familyIdsFrom(b)
                        parents = cList(b.orEmpty(), "data")
                    }
                }
            })
        val req = Request.Builder().url("$base/api/v1/products?per_page=500").headers(headers()).build()
        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { loading = false; error = e.message ?: "Network error" }
            override fun onResponse(call: Call, response: Response) {
                val body = response.body?.string()
                val list = mutableListOf<JSONObject>()
                runCatching {
                    val root = JSONObject(body ?: "{}")
                    val arr = root.optJSONArray("data") ?: root.optJSONArray("products") ?: JSONArray()
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { list.add(it) }
                }.onFailure {
                    runCatching { val a = JSONArray(body); for (i in 0 until a.length()) a.optJSONObject(i)?.let { list.add(it) } }
                }
                loading = false; products = list
            }
        })
    }

    LaunchedEffect(server) { load() }

    val filteredProducts = remember(products, searchQuery) {
        if (searchQuery.isBlank()) products
        else products.filter {
            it.optString("name").contains(searchQuery, ignoreCase = true) ||
            it.optString("description").contains(searchQuery, ignoreCase = true)
        }
    }

    Column(modifier.fillMaxSize().padding(16.dp)) {
        SectionTitle("Products", "Pictures, prices and families of what you sell.")
        var bundlesOpen by remember { mutableStateOf(false) }
        // owner set-up (owner 2026-12-07): the same as the web catalogue; attendants only look (server: OWNER_ONLY)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (owner) {
                Button(onClick = { newProduct = true }) { Text("New product") }
                OutlinedButton(onClick = { familiesOpen = true }) { Text("Families") }
                OutlinedButton(onClick = { newBundle = true }) { Text("New bundle") }
                if (partnerId.isNotBlank()) OutlinedButton(onClick = { linkOpen = true }) { Text("Link to stock") }
            }
            OutlinedButton(onClick = { bundlesOpen = true }) { Text("Bundles & supplies") }
        }
        if (bundlesOpen) BundlesDialog(base, headers, onClose = { bundlesOpen = false })
        val familyList = parents.filter { !it.optBoolean("is_combination") }
        val bundleList = parents.filter { it.optBoolean("is_combination") }
        if (newProduct || editing != null) ProductEditDialog(base, headers, editing, familyList,
            onDone = { newProduct = false; editing = null; load() }, onClose = { newProduct = false; editing = null })
        if (familiesOpen) FamiliesDialog(base, headers, familyList, products, onChanged = { load() }, onClose = { familiesOpen = false })
        if (newBundle || bundleEdit != null) BundleFormDialog(base, headers, bundleEdit, products, familyList,
            onDone = { newBundle = false; bundleEdit = null; load() }, onClose = { newBundle = false; bundleEdit = null })
        if (linkOpen) LinkToStockDialog(base, partnerId, headers, onDone = { load() }, onClose = { linkOpen = false })
        Spacer(Modifier.height(12.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile("TOTAL ITEMS", products.size.toString(), accent = AjiriwaColors.Primary, modifier = Modifier.weight(1f))
            StatTile("LIVE ACTIVE", products.count { !it.optBoolean("is_hidden", false) }.toString(), accent = AjiriwaColors.Success, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(14.dp))

        // Search Bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search inventory...", color = AjiriwaColors.TextMuted) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = AjiriwaColors.Primary) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = AjiriwaColors.Canvas,
                unfocusedContainerColor = AjiriwaColors.Canvas,
                focusedBorderColor = AjiriwaColors.PrimaryAccent,
                unfocusedBorderColor = AjiriwaColors.Border,
                focusedTextColor = AjiriwaColors.TextPrimary,
                unfocusedTextColor = AjiriwaColors.TextPrimary,
            ),
            shape = RoundedCornerShape(10.dp)
        )
        Spacer(Modifier.height(14.dp))

        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = AjiriwaColors.PrimaryAccent) }
            error != null -> EmptyState(Icons.AutoMirrored.Filled.List, "Couldn't load products", error!!)
            filteredProducts.isEmpty() -> EmptyState(Icons.AutoMirrored.Filled.List, "No products found", "No items match '$searchQuery'")
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val missing = products.filter { !it.optBoolean("is_hidden", false) && missingHolds(it) != null }
                if (missing.isNotEmpty() && searchQuery.isBlank()) item(key = "holds-alert") {
                    GlassCard(borderColor = AjiriwaColors.Warning) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${missing.size} products don't say how much they hold", color = AjiriwaColors.Warning,
                                fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text("Their sales take no water / gas from the stock, so the meter and the tanks don't add up." +
                                (if (owner) " Tap one to set its family and amount." else " Ask the owner to set them."),
                                color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                            missing.take(8).forEach { p ->
                                val what = if (missingHolds(p) == "family") "no family, no amount" else "no amount"
                                val g = guessHolds(p.optString("name"))
                                Row(Modifier.fillMaxWidth().then(if (owner) Modifier.clickable { editing = p } else Modifier).padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text(p.optString("name"), color = AjiriwaColors.TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                    Text(what + (g?.let { " · name says ${cNum(it.first)} ${it.second}" } ?: ""),
                                        color = AjiriwaColors.TextMuted, fontSize = 11.sp)
                                }
                            }
                            if (missing.size > 8) Text("and ${missing.size - 8} more (marked below)", color = AjiriwaColors.TextMuted, fontSize = 11.sp)
                        }
                    }
                }
                val shownBundles = bundleList.filter { searchQuery.isBlank() || it.optString("name").contains(searchQuery, ignoreCase = true) }
                if (shownBundles.isNotEmpty()) {
                    item(key = "bundles-title") {
                        Text("Bundles · ${shownBundles.size}", color = AjiriwaColors.TextSecondary, fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                    items(shownBundles, key = { "bundle-" + it.optString("id") }) { b ->
                        val n = b.optJSONArray("combination_items")?.let { a ->
                            (0 until a.length()).count { a.optJSONObject(it)?.optString("type")?.uppercase() != "SUPPLY" } } ?: 0
                        GlassCard(modifier = if (owner) Modifier.clickable { bundleEdit = b } else Modifier) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(b.optString("name"), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    Text("$n items in the bundle", color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                                }
                                Text("KSh ${cNum(b.optDouble("selling_price", 0.0))}", color = AjiriwaColors.Primary,
                                    fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }
                ProductPics.grouped(filteredProducts, families, familyIds).forEach { (family, list) ->
                    item(key = "fam-$family") {
                        Text("$family · ${list.size}", color = AjiriwaColors.TextSecondary, fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                    items(list, key = { it.optString("id") }) { p -> ProductBentoCard(p, onEdit = if (owner) ({ editing = p }) else null) }
                }
            }
        }
    }
}

@Composable
private fun ProductBentoCard(p: JSONObject, onEdit: (() -> Unit)? = null) {
    val name = p.optString("name").ifBlank { "Product" }
    val price = p.optString("price").ifBlank { p.optString("selling_price", "0") }
    val currency = p.optString("currency", "KSh")
    val hidden = p.optBoolean("is_hidden", false)
    val desc = p.optString("description", "")

    GlassCard(
        modifier = if (onEdit != null) Modifier.clickable { onEdit() } else Modifier,
        borderColor = if (hidden) AjiriwaColors.Border else AjiriwaColors.BorderVariant,
        backgroundColor = AjiriwaColors.Surface.copy(alpha = 0.7f)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            ProductThumb(p, 64.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PillChip(
                        text = if (hidden) "Disabled" else "Live",
                        color = if (hidden) AjiriwaColors.Danger else AjiriwaColors.Success,
                        showDot = true
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(name, color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                val holds = p.optJSONObject("holds")
                val fam = holds?.optString("family")?.takeIf { it.isNotBlank() && it != "null" }
                val q = holds?.takeIf { !it.isNull("quantity") }?.optDouble("quantity")
                val unit = holds?.optString("unit")?.takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                when (missingHolds(p)) {
                    "family" -> Text("No family, no amount: its sales take no stock", color = AjiriwaColors.Warning, fontSize = 12.sp)
                    "amount" -> Text("${fam ?: "Family"} · how much it holds is not set", color = AjiriwaColors.Warning, fontSize = 12.sp)
                    else -> if (q != null) {
                        val per = price.toDoubleOrNull()?.takeIf { q > 0 }?.let { " · KSh ${cNum(it / q)}/$unit" }.orEmpty()
                        Text("${fam ?: "Stock"} · holds ${cNum(q)} $unit$per", color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                    } else if (fam != null) Text(fam, color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                }
                if (desc.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(desc.take(90), color = AjiriwaColors.TextSecondary, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    "$currency $price",
                    color = if (hidden) AjiriwaColors.TextMuted else AjiriwaColors.Primary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    fontFamily = FontFamily.Monospace
                )
                if (onEdit != null) Spacer(Modifier.height(8.dp))
                if (onEdit != null) Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(AjiriwaColors.SurfaceAlt)
                        .border(1.dp, AjiriwaColors.Border, RoundedCornerShape(8.dp))
                        .padding(6.dp)
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = "Edit", tint = AjiriwaColors.TextSecondary, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

