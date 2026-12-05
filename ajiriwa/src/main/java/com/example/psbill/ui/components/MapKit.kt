package com.example.psbill.ui.components

import android.content.Context
import android.graphics.Color as AColor
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.osmdroid.config.Configuration
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.Polygon

/** A place on the map: a customer, a stop, the shop. */
data class MapPin(val lat: Double, val lng: Double, val title: String, val color: Color, val subtitle: String? = null, val big: Boolean = false)

/**
 * OSM tile servers answer 403 ("Access blocked") to a missing or generic user agent, and `load()` resets the agent
 * from saved prefs, so the agent is set AFTER loading: the app's own name + version + contact site.
 */
/**
 * Map tiles: CARTO's free OpenStreetMap basemap (no key, app use allowed). OpenStreetMap's own volunteer servers
 * blocked the app with 403 "Access blocked" tiles (2026-12-06). A new source name = a fresh tile cache, so blocked
 * tiles saved on the phone are never shown again.
 */
val AjiriwaTiles = org.osmdroid.tileprovider.tilesource.XYTileSource(
    "CartoVoyager", 0, 19, 256, ".png",
    arrayOf("https://a.basemaps.cartocdn.com/rastertiles/voyager/", "https://b.basemaps.cartocdn.com/rastertiles/voyager/",
        "https://c.basemaps.cartocdn.com/rastertiles/voyager/", "https://d.basemaps.cartocdn.com/rastertiles/voyager/"),
    "© OpenStreetMap contributors © CARTO",
)

/** Attribution in the corner (required by OpenStreetMap + CARTO). */
fun MapView.withAttribution(): MapView = apply {
    overlays.add(org.osmdroid.views.overlay.CopyrightOverlay(context).apply { setAlignBottom(true); setAlignRight(true) })
}

fun initMaps(context: Context) {
    Configuration.getInstance().apply {
        load(context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "1"
        userAgentValue = "Ajiriwa/$version (Android; +https://ajiriwa.gidraf.dev)"
        additionalHttpRequestProperties["Referer"] = "https://ajiriwa.gidraf.dev/"
    }
}

/**
 * OpenStreetMap with coloured pins and an optional walked path (no API key; pinch to zoom, tap a pin for its name).
 * Fits everything on screen; a single pin zooms to street level.
 */
@Composable
fun PinsMap(pins: List<MapPin>, modifier: Modifier = Modifier, path: List<Pair<Double, Double>> = emptyList(), pathColor: Color = Color(0xFF2563EB),
            onPin: ((MapPin) -> Unit)? = null) {
    val context = LocalContext.current
    val map = remember {
        initMaps(context)
        MapView(context).apply {
            setTileSource(AjiriwaTiles)
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(14.0)
        }
    }
    DisposableEffect(map) {
        map.onResume()
        onDispose { map.onPause(); map.onDetach() }
    }
    AndroidView(factory = { map }, modifier = modifier, update = { mv ->
        mv.overlays.clear(); mv.withAttribution()
        if (path.size > 1) mv.overlays.add(Polyline(mv).apply {
            setPoints(path.map { GeoPoint(it.first, it.second) })
            outlinePaint.color = pathColor.toArgb()
            outlinePaint.strokeWidth = 10f
            outlinePaint.strokeCap = Paint.Cap.ROUND
        })
        for (p in pins) {
            // a coloured dot (circle polygon) reads better than the stock marker at shop zoom levels
            val r = if (p.big) 22.0 else 14.0
            mv.overlays.add(Polygon(mv).apply {
                points = Polygon.pointsAsCircle(GeoPoint(p.lat, p.lng), r)
                fillPaint.color = p.color.copy(alpha = 0.85f).toArgb()
                outlinePaint.color = AColor.WHITE
                outlinePaint.strokeWidth = 4f
                title = p.title
                snippet = p.subtitle
                setOnClickListener { _, _, _ -> onPin?.invoke(p); showInfoWindow(); true }
            })
            if (p.big) mv.overlays.add(Marker(mv).apply {
                position = GeoPoint(p.lat, p.lng); title = p.title; snippet = p.subtitle
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            })
        }
        val pts = pins.map { GeoPoint(it.lat, it.lng) } + path.map { GeoPoint(it.first, it.second) }
        mv.post {
            when {
                pts.size > 1 -> runCatching { mv.zoomToBoundingBox(BoundingBox.fromGeoPoints(pts).increaseByScale(1.4f), false) }
                pts.size == 1 -> { mv.controller.setZoom(17.0); mv.controller.setCenter(pts[0]) }
                else -> { mv.controller.setZoom(12.0); mv.controller.setCenter(GeoPoint(-1.2921, 36.8219)) }
            }
        }
        mv.invalidate()
    })
}
