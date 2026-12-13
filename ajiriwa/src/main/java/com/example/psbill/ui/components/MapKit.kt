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
 * Map tiles, best first:
 * 1. OUR OWN tiles (owner 2026-12-13): GET /api/v1/app-brand "tile_server" = Kenya raster tiles from our server
 *    (api.ajiriwa.gidraf.dev/tiles/app/...). nginx serves them only to a signed-in app: we send this login's JWT as
 *    "Authorization: Bearer", and ONLY while our tiles are the source (never to CARTO / MapTiler). No key needed.
 * 2. With a key set on the server (env MAPTILER_API_KEY -> "maps"): MapTiler's streets map.
 * 3. CARTO's free OpenStreetMap basemap (Voyager, or Dark Matter in dark mode); also whenever the server says our
 *    tileserver is down (tile_server null). OpenStreetMap's own servers blocked the app with 403 (2026-12-06).
 * Each style has its own source name = its own tile cache.
 */
object MapTiles {
    private const val PREFS = "AjiriwaMaps"
    @Volatile private var light: String = ""
    @Volatile private var dark: String = ""
    @Volatile private var attribution: String = ""
    @Volatile private var maxZoom: Int = 20
    @Volatile private var tileSize: Int = 256
    @Volatile private var ownLight: String = ""
    @Volatile private var ownDark: String = ""
    @Volatile private var ownAttribution: String = ""
    @Volatile private var ownMaxZoom: Int = 19
    @Volatile private var token: () -> String = { "" }

    fun load(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        light = p.getString("light", "") ?: ""; dark = p.getString("dark", "") ?: ""
        attribution = p.getString("attribution", "") ?: ""; maxZoom = p.getInt("max_zoom", 20); tileSize = p.getInt("tile_size", 256)
        ownLight = p.getString("own_light", "") ?: ""; ownDark = p.getString("own_dark", "") ?: ""
        ownAttribution = p.getString("own_attribution", "") ?: ""; ownMaxZoom = p.getInt("own_max_zoom", 19)
        val app = context.applicationContext
        token = { com.example.psbill.core.DeviceIdentity.token(app) }
    }

    /** The "tile_server" object of /api/v1/app-brand: our own tiles, null while our tileserver is down. */
    fun saveOwn(context: Context, own: org.json.JSONObject?) {
        val ok = own != null && own.optString("auth") == "bearer"
        ownLight = if (ok) own!!.optString("tiles").takeIf { it.startsWith("https://") } ?: "" else ""
        ownDark = if (ok) own!!.optString("dark_tiles").takeIf { it.startsWith("https://") } ?: "" else ""
        ownAttribution = own?.optString("attribution").orEmpty()
        ownMaxZoom = own?.optInt("max_zoom", 19) ?: 19
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("own_light", ownLight)
            .putString("own_dark", ownDark).putString("own_attribution", ownAttribution).putInt("own_max_zoom", ownMaxZoom).apply()
    }

    /** The "maps" object of /api/v1/app-brand (null / no tiles = the free basemap). */
    fun save(context: Context, maps: org.json.JSONObject?) {
        light = maps?.optString("tiles").orEmpty().takeIf { it.startsWith("https://") } ?: ""
        dark = maps?.optString("dark_tiles").orEmpty().takeIf { it.startsWith("https://") } ?: ""
        attribution = maps?.optString("attribution").orEmpty()
        maxZoom = maps?.optInt("max_zoom", 20) ?: 20
        tileSize = maps?.optInt("tile_size", 256) ?: 256
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("light", light).putString("dark", dark)
            .putString("attribution", attribution).putInt("max_zoom", maxZoom).putInt("tile_size", tileSize).apply()
    }

    val keyed get() = light.isNotBlank()

    /** A template like https://api.maptiler.com/maps/streets-v2/256/{z}/{x}/{y}@2x.png?key=... */
    private class Template(name: String, private val template: String, max: Int, size: Int, copy: String) :
        org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase(name, 0, max, size, "", arrayOf(template), copy) {
        override fun getTileURLString(index: Long): String = template
            .replace("{z}", org.osmdroid.util.MapTileIndex.getZoom(index).toString())
            .replace("{x}", org.osmdroid.util.MapTileIndex.getX(index).toString())
            .replace("{y}", org.osmdroid.util.MapTileIndex.getY(index).toString())
    }

    private fun carto(style: String, name: String) = org.osmdroid.tileprovider.tilesource.XYTileSource(
        name, 0, 19, 256, ".png",
        arrayOf("a", "b", "c", "d").map { "https://$it.basemaps.cartocdn.com/rastertiles/$style/" }.toTypedArray(),
        "© OpenStreetMap contributors © CARTO",
    )

    /** osmdroid sends the same extra headers to every tile server: the login only while our tiles are the source. */
    private fun bearer(on: Boolean) {
        val headers = Configuration.getInstance().additionalHttpRequestProperties
        val t = if (on) token() else ""
        if (t.isNotBlank()) headers["Authorization"] = "Bearer $t" else headers.remove("Authorization")
    }

    fun source(darkMode: Boolean): org.osmdroid.tileprovider.tilesource.ITileSource {
        val own = if (darkMode && ownDark.isNotBlank()) ownDark else ownLight
        bearer(own.isNotBlank())
        if (own.isNotBlank()) {
            // light and dark are separate caches; the URL holds no secret (the login goes in the header)
            val name = "Ajiriwa" + Integer.toHexString(own.hashCode())
            return Template(name, own, ownMaxZoom, 256, ownAttribution.ifBlank { "© OpenMapTiles © OpenStreetMap contributors" })
        }
        val t = if (darkMode && dark.isNotBlank()) dark else light
        if (t.isNotBlank()) {
            val name = "Keyed" + Integer.toHexString(t.substringBefore("?").hashCode())
            return Template(name, t, maxZoom, tileSize, attribution.ifBlank { "© MapTiler © OpenStreetMap contributors" })
        }
        return if (darkMode) carto("dark_all", "CartoDark") else carto("voyager", "CartoVoyager")
    }
}

/** The tiles for the current theme (ours when the server has them up, else keyed MapTiler, else CARTO). */
val AjiriwaTiles: org.osmdroid.tileprovider.tilesource.ITileSource
    get() = MapTiles.source(com.example.psbill.ui.theme.AjiriwaColors.isDark)

/** Attribution in the corner (required by OpenStreetMap, OpenMapTiles and CARTO). */
fun MapView.withAttribution(): MapView = apply {
    overlays.add(org.osmdroid.views.overlay.CopyrightOverlay(context).apply { setAlignBottom(true); setAlignRight(true) })
}

/**
 * OSM tile servers answer 403 ("Access blocked") to a missing or generic user agent, and `load()` resets the agent
 * from saved prefs, so the agent is set AFTER loading: the app's own name + version + contact site.
 */
fun initMaps(context: Context) {
    MapTiles.load(context)
    Configuration.getInstance().apply {
        load(context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "1"
        userAgentValue = "Ajiriwa/$version (Android; +https://ajiriwa.gidraf.dev)"
        additionalHttpRequestProperties["Referer"] = "https://ajiriwa.gidraf.dev/"
    }
}

/** One route on the map (a trip, an order's delivery): its line, colour, name and its numbered stops. */
data class MapRoute(val id: String, val points: List<Pair<Double, Double>>, val color: Color, val label: String = "",
                    val stops: List<MapPin> = emptyList())

/**
 * OpenStreetMap with coloured pins and an optional walked path (no API key; pinch to zoom, tap a pin for its name).
 * Fits everything on screen; a single pin zooms to street level.
 */
@Composable
fun PinsMap(pins: List<MapPin>, modifier: Modifier = Modifier, path: List<Pair<Double, Double>> = emptyList(), pathColor: Color = Color(0xFF2563EB),
            onPin: ((MapPin) -> Unit)? = null) {
    RoutesMap(if (path.size > 1) listOf(MapRoute("path", path, pathColor)) else emptyList(), pins, modifier, onPin = onPin)
}

/**
 * Several routes on one map with "focus one route": tap a route's line (or pass [focus] from a list row) and that route
 * becomes thick and bright with its stops numbered 1, 2, 3 ..., every other route and pin fades right back, and the
 * map zooms to it. Tap it again, or tap an empty part of the map, to show all again ([onFocus] gets null).
 */
@Composable
fun RoutesMap(routes: List<MapRoute>, pins: List<MapPin>, modifier: Modifier = Modifier, focus: String? = null,
              onFocus: ((String?) -> Unit)? = null, onPin: ((MapPin) -> Unit)? = null) {
    val context = LocalContext.current
    val map = remember {
        initMaps(context)
        MapView(context).apply {
            setTileSource(AjiriwaTiles)
            isTilesScaledToDpi = true
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(14.0)
        }
    }
    DisposableEffect(map) {
        map.onResume()
        onDispose { map.onPause(); map.onDetach() }
    }
    val chosen = routes.firstOrNull { it.id == focus }
    AndroidView(factory = { map }, modifier = modifier, update = { mv ->
        mv.overlays.clear()
        // bottom layer: a tap on empty map clears the focus
        if (onFocus != null) mv.overlays.add(org.osmdroid.views.overlay.MapEventsOverlay(object : org.osmdroid.events.MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean { if (focus != null) { onFocus(null); return true }; return false }
            override fun longPressHelper(p: GeoPoint?): Boolean = false
        }))
        mv.withAttribution()
        // faded routes first, the chosen one last (on top)
        for (r in routes.sortedBy { it.id == focus }) {
            if (r.points.size < 2) continue
            val dim = chosen != null && r.id != chosen.id
            mv.overlays.add(Polyline(mv).apply {
                setPoints(r.points.map { GeoPoint(it.first, it.second) })
                outlinePaint.color = r.color.copy(alpha = if (dim) 0.18f else 1f).toArgb()
                outlinePaint.strokeWidth = when { r.id == chosen?.id -> 18f; dim -> 6f; else -> 10f }
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                title = r.label
                if (onFocus != null) setOnClickListener { _, _, _ -> onFocus(if (focus == r.id) null else r.id); true }
            })
        }
        for (p in pins) {
            // a coloured dot (circle polygon) reads better than the stock marker at shop zoom levels
            val dim = chosen != null
            val r = if (p.big) 22.0 else 14.0
            mv.overlays.add(Polygon(mv).apply {
                points = Polygon.pointsAsCircle(GeoPoint(p.lat, p.lng), r)
                fillPaint.color = p.color.copy(alpha = if (dim) 0.2f else 0.85f).toArgb()
                outlinePaint.color = if (dim) AColor.argb(60, 255, 255, 255) else AColor.WHITE
                outlinePaint.strokeWidth = 4f
                title = p.title
                snippet = p.subtitle
                setOnClickListener { _, _, _ -> onPin?.invoke(p); showInfoWindow(); true }
            })
            if (p.big && !dim) mv.overlays.add(Marker(mv).apply {
                position = GeoPoint(p.lat, p.lng); title = p.title; snippet = p.subtitle
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            })
        }
        chosen?.stops?.forEachIndexed { i, st ->
            mv.overlays.add(Marker(mv).apply {
                position = GeoPoint(st.lat, st.lng); title = "${i + 1}. ${st.title}"; snippet = st.subtitle
                icon = numberedDot(mv.context, i + 1, chosen.color.toArgb())
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            })
        }
        val pts = if (chosen != null) chosen.points.map { GeoPoint(it.first, it.second) } + chosen.stops.map { GeoPoint(it.lat, it.lng) }
                  else pins.map { GeoPoint(it.lat, it.lng) } + routes.flatMap { r -> r.points.map { GeoPoint(it.first, it.second) } }
        mv.post {
            when {
                pts.size > 1 -> runCatching { mv.zoomToBoundingBox(BoundingBox.fromGeoPoints(pts).increaseByScale(1.4f), chosen != null) }
                pts.size == 1 -> { mv.controller.setZoom(17.0); mv.controller.setCenter(pts[0]) }
                else -> { mv.controller.setZoom(12.0); mv.controller.setCenter(GeoPoint(-1.2921, 36.8219)) }
            }
        }
        mv.invalidate()
    })
}

/** A filled circle with a white number: the stops of the chosen route, in the order they were visited. */
private fun numberedDot(context: Context, n: Int, color: Int): android.graphics.drawable.Drawable {
    val dp = context.resources.displayMetrics.density
    val size = (26 * dp).toInt()
    val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = AColor.WHITE; style = Paint.Style.STROKE; strokeWidth = 2.5f * dp }
    c.drawCircle(size / 2f, size / 2f, size / 2f - 2 * dp, fill)
    c.drawCircle(size / 2f, size / 2f, size / 2f - 2 * dp, ring)
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = AColor.WHITE; textSize = (if (n > 9) 11 else 13) * dp; textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    c.drawText(n.toString(), size / 2f, size / 2f - (text.descent() + text.ascent()) / 2, text)
    return android.graphics.drawable.BitmapDrawable(context.resources, bmp)
}
