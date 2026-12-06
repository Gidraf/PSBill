package com.example.psbill.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.ui.components.MapPin
import com.example.psbill.ui.components.MapRoute
import com.example.psbill.ui.components.RoutesMap
import com.example.psbill.ui.theme.AjiriwaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.Request
import org.json.JSONObject

/**
 * One order's delivery on the map, the same data as the web's order tracking (rider-tracking-map.tsx):
 * GET /api/v1/delivery/orders/<id>/tracking -> session {status, route_geometry [[lat,lng]], total_distance_km,
 * avg_speed_kmh}, latest_location {latitude, longitude}, destination {lat, lng, name}, rider {name},
 * transit_duration_mins. Only THIS order's movement is drawn (its own route, bright, nothing else on the map).
 * Refreshes every 10 s while the delivery is on the way.
 */
@Composable
fun OrderTrackingMap(base: String, headers: () -> Headers, orderId: String, modifier: Modifier = Modifier, height: Int = 240) {
    var data by remember(orderId) { mutableStateOf<JSONObject?>(null) }
    var error by remember(orderId) { mutableStateOf<String?>(null) }
    LaunchedEffect(orderId) {
        while (true) {
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val req = Request.Builder().url("$base/api/v1/delivery/orders/$orderId/tracking").headers(headers()).build()
                    com.example.psbill.core.ActivityLog.client.newCall(req).execute().use { resp ->
                        val b = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) throw java.io.IOException(if (resp.code == 404) "No tracking for this order" else "Could not load tracking (${resp.code})")
                        JSONObject(b.ifBlank { "{}" })
                    }
                }
            }
            r.onSuccess { data = it; error = null }.onFailure { if (data == null) error = it.message }
            val active = data?.optJSONObject("session")?.optString("status") == "active"
            if (!active) break
            delay(10_000)
        }
    }
    val d = data
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when {
            error != null -> Text(error!!, color = AjiriwaColors.TextMuted, fontSize = 12.sp)
            d == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> {
                val t = tracking(d)
                if (t.route.size < 2 && t.pins.isEmpty()) {
                    Text("No movement recorded for this order yet. It shows once the delivery starts (Start delivery / On my way).",
                        color = AjiriwaColors.TextMuted, fontSize = 12.sp)
                } else {
                    RoutesMap(if (t.route.size > 1) listOf(MapRoute("order", t.route, AjiriwaColors.Success, "This delivery")) else emptyList(),
                        t.pins, Modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(12.dp)))
                }
                Text(t.summary, color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
            }
        }
    }
}

internal data class TrackingView(val route: List<Pair<Double, Double>>, val pins: List<MapPin>, val summary: String)

/** The tracking reply -> the line, the rider + the customer's place, and one line of words. Pure (tested). */
internal fun tracking(d: JSONObject): TrackingView {
    val s = d.optJSONObject("session")
    val geo = s?.optJSONArray("route_geometry")
    val route = if (geo == null) emptyList() else (0 until geo.length()).mapNotNull { i ->
        geo.optJSONArray(i)?.let { a -> a.optDouble(0).takeIf { !it.isNaN() }?.let { la -> a.optDouble(1).takeIf { !it.isNaN() }?.let { la to it } } }
    }
    val pins = buildList {
        d.optJSONObject("destination")?.let { dest ->
            val la = dest.optDouble("lat"); val ln = dest.optDouble("lng")
            if (!la.isNaN() && !ln.isNaN()) add(MapPin(la, ln, dest.optString("name").ifBlank { "Customer" }, Color(0xFFEF4444), "Delivery place", big = true))
        }
        val last = d.optJSONObject("latest_location")
        val la = last?.optDouble("latitude") ?: Double.NaN; val ln = last?.optDouble("longitude") ?: Double.NaN
        when {
            !la.isNaN() && !ln.isNaN() -> add(MapPin(la, ln, d.optJSONObject("rider")?.optString("name").orEmpty().ifBlank { "Rider" }, Color(0xFF10B981), "Last seen here"))
            route.isNotEmpty() -> add(MapPin(route.last().first, route.last().second, "Rider", Color(0xFF10B981), "Last seen here"))
        }
    }
    val status = s?.optString("status").orEmpty()
    val words = buildList {
        add(when { d.optString("status").uppercase().startsWith("DELIVERED") || status == "completed" -> "Delivered"
                   status == "active" -> "On the way"; else -> "Not started" })
        d.optJSONObject("rider")?.optString("name")?.takeIf { it.isNotBlank() && s != null }?.let { add(it) }
        s?.optDouble("total_distance_km")?.takeIf { !it.isNaN() && it > 0 }?.let { add("%.1f km".format(it)) }
        d.optDouble("transit_duration_mins").takeIf { !it.isNaN() && it > 0 }?.let { add("${it.toInt()} min") }
    }
    return TrackingView(route, pins, words.joinToString(" · "))
}
