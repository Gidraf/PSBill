package com.example.psbill

import com.example.psbill.ui.components.ProductPics
import com.example.psbill.ui.components.Weather
import com.example.psbill.ui.screens.tracking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Product pictures + families, the weather icons and one order's tracking line (pure parts). */
@RunWith(RobolectricTestRunner::class)   // org.json is Android's
@Config(sdk = [34])
class ProductsWeatherTrackingTest {
    @Test fun pictureLinkFallsBackToCdnLists() {
        assertEquals("https://x/a.webp", ProductPics.urlOf(JSONObject("""{"image_url": "https://x/a.webp"}""")))
        assertEquals("https://cdn/b.jpg", ProductPics.urlOf(JSONObject("""{"image_url": null, "image_cdn_urls": ["", "https://cdn/b.jpg"]}""")))
        assertEquals("https://c/d.png", ProductPics.urlOf(JSONObject("""{"image_url": "", "additional_image_cdn_urls": ["https://c/d.png"]}""")))
        assertNull(ProductPics.urlOf(JSONObject("""{"image_url": "minio-key-only", "additional_image_cdn_urls": false}""")))
    }

    @Test fun productsGroupByFamilyOtherLast() {
        val body = """{"data": [{"id": "f1", "name": "Water", "child_products": [{"id": "a"}]}, {"id": "f2", "name": "Gas", "child_products": []}]}"""
        val fams = ProductPics.familiesFrom(body)
        val ids = ProductPics.familyIdsFrom(body)
        val prods = listOf(JSONObject("""{"id": "a"}"""), JSONObject("""{"id": "b", "parent_product_id": "f2"}"""), JSONObject("""{"id": "c"}"""))
        val g = ProductPics.grouped(prods, fams, ids)
        assertEquals(listOf("Gas", "Water", "Other products"), g.map { it.first })
        assertEquals(listOf("c"), g.last().second.map { it.optString("id") })
        // no families at all: one plain list
        assertEquals(listOf("Products"), ProductPics.grouped(prods.take(1), emptyMap()).map { it.first })
    }

    @Test fun weatherIconsMatchTheWeb() {
        assertEquals("☀️", Weather.icon(0, null))
        assertEquals("⛈️", Weather.icon(95, 10.0))
        assertEquals("🌧️", Weather.icon(null, 3.0))
        assertEquals("26°", Weather.deg(25.6))
        assertEquals("--", Weather.deg(null))
    }

    @Test fun trackingShowsOnlyThisOrdersMovement() {
        val t = tracking(JSONObject("""{"status": "PENDING", "destination": {"name": "Home", "lat": -1.28, "lng": 36.79},
            "rider": {"name": "Brian"}, "session": {"status": "active", "total_distance_km": 2.4,
            "route_geometry": [[-1.29, 36.78], [-1.288, 36.785]]}, "latest_location": {"latitude": -1.288, "longitude": 36.785},
            "transit_duration_mins": 9}"""))
        assertEquals(2, t.route.size)
        assertEquals(listOf("Home", "Brian"), t.pins.map { it.title })
        assertEquals("On the way · Brian · 2.4 km · 9 min", t.summary)
        val none = tracking(JSONObject("""{"status": "PENDING", "destination": null, "session": null}"""))
        assertTrue(none.route.isEmpty() && none.pins.isEmpty())
        assertEquals("Not started", none.summary)
    }
}
