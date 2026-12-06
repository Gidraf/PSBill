package com.example.psbill.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.ui.theme.AjiriwaColors
import org.json.JSONArray
import org.json.JSONObject

/**
 * Product pictures + families, shared by the catalogue, New order and the walk-in sale.
 * The server serves every product picture through its public route (`/api/v1/wifi/portal/media/product/...`),
 * so the link opens without a login.
 */
object ProductPics {
    /** The product's picture link: image_url, else the first CDN / extra picture; null when it has none. */
    fun urlOf(p: JSONObject): String? {
        p.optString("image_url").takeIf { it.startsWith("http") }?.let { return it }
        for (key in listOf("image_cdn_urls", "additional_image_cdn_urls")) {
            val arr = p.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.startsWith("http") }?.let { return it }
        }
        return null
    }

    /** product id -> family name, from `/api/v1/products/parent-products` (each family lists its products). */
    fun familiesFrom(body: String?): Map<String, String> {
        val out = mutableMapOf<String, String>()
        runCatching {
            val root = JSONObject(body ?: "{}")
            val arr = root.optJSONArray("data") ?: root.optJSONArray("items") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val fam = arr.optJSONObject(i) ?: continue
                val name = fam.optString("name").ifBlank { continue }
                val kids = fam.optJSONArray("child_products") ?: continue
                for (k in 0 until kids.length()) kids.optJSONObject(k)?.optString("id")?.takeIf { it.isNotBlank() }?.let { out[it] = name }
            }
        }
        return out
    }

    /** Products grouped by family (families A-Z, "Other products" last); a product's own parent_product_id wins. */
    fun grouped(products: List<JSONObject>, families: Map<String, String>, familyIds: Map<String, String> = emptyMap()): List<Pair<String, List<JSONObject>>> {
        fun famOf(p: JSONObject): String? =
            p.optString("parent_product_id").takeIf { it.isNotBlank() && it != "null" }?.let { familyIds[it] } ?: families[p.optString("id")]
        val byFam = products.groupBy { famOf(it) }
        return byFam.filterKeys { it != null }.map { (k, v) -> k!! to v }.sortedBy { it.first.lowercase() } +
            (byFam[null]?.let { listOf((if (byFam.size > 1) "Other products" else "Products") to it) } ?: emptyList())
    }

    /** family id -> name, from the same response (for products that carry parent_product_id). */
    fun familyIdsFrom(body: String?): Map<String, String> = runCatching {
        val root = JSONObject(body ?: "{}")
        val arr = root.optJSONArray("data") ?: root.optJSONArray("items") ?: JSONArray()
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { it.optString("id").isNotBlank() && it.optString("name").isNotBlank() }
            .associate { it.optString("id") to it.optString("name") }
    }.getOrDefault(emptyMap())
}

/** A product's picture in a rounded square; its first letter on a tinted square while there is none (or it fails). */
@Composable
fun ProductThumb(p: JSONObject, size: Dp = 48.dp, modifier: Modifier = Modifier) {
    val url = ProductPics.urlOf(p)
    val name = p.optString("name").ifBlank { p.optString("product_name") }
    val shape = RoundedCornerShape(size / 5)
    Box(modifier.size(size).clip(shape).background(AjiriwaColors.Primary.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
        Text((name.split(" ").firstOrNull { w -> w.firstOrNull()?.isLetter() == true } ?: name).trim().take(1).uppercase().ifBlank { "•" }, color = AjiriwaColors.Primary, fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.4f).sp)
        if (url != null) coil.compose.AsyncImage(url, name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
