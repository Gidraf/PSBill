package com.example.psbill.screenshots

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.example.psbill.core.ActivityLog
import com.example.psbill.modules.orders.OrdersFeature
import com.example.psbill.modules.stock.StockFeature
import com.example.psbill.ui.screens.TodayScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.UnknownHostException

/** The shop attendant's order work on a small, cheap phone (360 x 640 dp), and what a lost connection looks like. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class OrderFlowShots {
    @get:Rule val rule = createComposeRule()
    private var offline = false
    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())   // "GET /path?query" / "POST /path {body}"
    private var slow: (String) -> Long = { 0 }
    private var reply: (String, String) -> Pair<Int, String>? = { _, _ -> null }

    private fun ago(hours: Double) = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
        .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(System.currentTimeMillis() - (hours * 3_600_000).toLong()))
    private val refill = """[{"product_id":"pr1","product_name":"20L refill","quantity":2,"unit_price":100,"total":200}]"""
    private fun order(id: String, name: String, amount: Int, status: String, hours: Double, items: String = "[]", more: String = "") =
        """{"id":"$id","partner_id":"p1","status":"$status","amount":"$amount","whatsapp_name":"$name","user_phone":"254700000000","createdAt":"${ago(hours)}","item":$items$more}"""

    @Before fun setUp() {
        FRAME = "small"; fakeServer()
        com.example.psbill.core.ApiCache.clear(org.robolectric.RuntimeEnvironment.getApplication())
        val mpesa = ""","auto_mpesa_code":"UKJ0000XYZ","payment_method":"MPESA" """
        Fixtures.first("/api/v1/shop/orders", """{"total":6,"pages":1,"orders":[
            ${order("o0", "Mary Achieng", 200, "PENDING", 0.2, refill, ""","location_details":{"lat":-1.29,"lng":36.78,"name":"Kilimani, blue gate"}""")},
            ${order("o1", "Peter Otieno", 200, "PENDING", 1.0, "[]", mpesa)},
            ${order("o2", "Faith Njeri", 60, "PENDING", 30.0, "[]", mpesa)},
            ${order("o3", "Kevin Mutua", 200, "PENDING", 40.0, refill, mpesa)},
            ${order("o4", "Halima Abdi", 200, "DELIVERED", 50.0, refill, mpesa)},
            ${order("o5", "John Kamau", 200, "CANCELLED", 60.0, refill)}]}""")
        for (id in listOf("o1", "o2")) Fixtures.first("/api/v1/shop/orders/$id/predicted-items",
            """{"amount":200,"candidates":[{"label":"Their usual","total":200,"lines":[{"product_id":"pr1","name":"20L refill","quantity":2,"unit_price":100}]}]}""")
        Fixtures.first("/api/v1/shop/orders/cash-sale/options", """{"products":[],"usual":{"items":$refill,"amount":200},"open_orders":[]}""")
        Fixtures.first("/api/v1/all-whatsapp-users", """{"results":[
            {"id":"c0","whatsappName":"Mary Achieng","whatsappNumber":"254700000000"},
            {"id":"c1","whatsappName":"Peter Otieno","whatsappNumber":"254700000001"},
            {"id":"c2","whatsappName":"Faith Njeri","whatsappNumber":"254700000002"}]}""")
        val answers = ActivityLog.testClient!!
        ActivityLog.testClient = answers.newBuilder().apply {
            interceptors().add(0, okhttp3.Interceptor { c ->
                val r = c.request()
                val url = r.url.encodedPath + (r.url.encodedQuery?.let { "?$it" } ?: "")
                val body = r.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
                sent += "${r.method} $url $body".trim()
                if (offline) throw UnknownHostException("Unable to resolve host \"api.example.test\"")
                val mine = reply(r.method, url)
                Thread.sleep(slow(url))
                if (mine == null) c.proceed(r) else okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1).code(mine.first).message("x")
                    .body(okhttp3.ResponseBody.Companion.run { mine.second.toResponseBody(null) }).build()
            })
        }.build()
    }

    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun orders(steps: Shots.() -> Unit) = rule.shots({ OrdersFeature.Content(ctx(owner = false)) }, steps)

    // not pictured: Add products and Cash sale (a dialog with a text box never gets idle in Robolectric)
    @Test fun list() = orders {
        snap("40-orders")
        assertTrue(shown("2 × 20L refill")); assertTrue(shown("No products yet"))
        tap("Mary Achieng"); snap("41-order-detail")
        assertTrue(shown("Mark delivered"))
    }
    @Test fun todayAsksForTodayAndLateAnswersAreDropped() = orders {
        val today = com.example.psbill.ui.components.Fmt.today()
        val one = """{"total":1,"pages":1,"orders":[${order("t1", "Today Customer", 100, "PENDING", 0.0, refill)}]}"""
        // the older "yesterday" answer comes back after "today" was tapped
        reply = { _, u -> if ("start_date=$today" in u) 200 to one else null }
        slow = { u -> if ("start_date=" in u && "start_date=$today" !in u) 3_000 else 0 }
        val chip = { t: String -> rule.onNodeWithText(t, useUnmergedTree = true).performScrollTo().performClick() }
        chip("Yesterday"); rule.waitForIdle(); chip("Today")
        rule.settle(); Thread.sleep(3_200); rule.settle()
        assertTrue(sent.toString(), sent.any { "start_date=$today&end_date=$today" in it })
        assertTrue("today's order shows", shown("Today Customer")); assertFalse("no other day's order", shown("Halima Abdi"))
        snap("42-orders-today")
    }
    @Test fun offlineKeepsTheOrders() = orders {
        offline = true
        rule.onNodeWithContentDescription("Refresh").performClick(); rule.settle()
        assertTrue(shown("No internet connection")); assertTrue(shown("Mary Achieng"))
        snap("43-orders-offline")
    }
    @Test fun serverErrorIsNotAnEmptyList() = orders {
        reply = { _, u -> if ("start_date" in u) 500 to "<html>oops</html>" else null }
        tap("Today")
        assertTrue(shown("The server had a problem")); assertFalse(shown("No orders"))
    }
    @Test fun oneTapSavesTheGuess() = orders {
        tap("To finish"); snap("44-to-finish")
        assertTrue(shown("Probably 2 × 20L refill")); assertTrue("60 paid, 200 guessed: no one tap", shown("No guess fits this amount"))
        tap("Yes, save")
        assertTrue(sent.toString(), sent.any { it.startsWith("PUT /api/v1/shop/orders/o1/items") && "\"product_id\":\"pr1\",\"quantity\":2" in it })
        assertFalse("products alone never mark it delivered (no late SMS)", sent.any { "/status" in it })
    }
    @Test fun deliveringAnOldOrderAsksFirst() = orders {
        tap("To finish"); rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Kevin Mutua")); rule.settle()
        rule.onNodeWithText("Delivered").performClick(); rule.settle()
        assertTrue(shown("may get a thank-you SMS")); assertFalse(sent.any { "/status" in it })
        tap("Mark delivered")
        assertTrue(sent.any { it.startsWith("PATCH /api/v1/shop/orders/o3/status") && "DELIVERED" in it })
    }
    @Test fun newOrderIsThreeTaps() = orders {
        reply = { m, u -> if (m == "POST" && u.endsWith("/orders/manual")) 201 to """{"order_id":"n1"}""" else null }
        tap("New order"); snap("45-new-order-1")
        tap("Mary Achieng"); snap("46-new-order-2")
        assertTrue(shown("what they took last time")); assertTrue(shown("Save order · KES 200"))
        tap("Save order", substring = true)
        val post = sent.filter { it.startsWith("POST /api/v1/shop/orders/manual") }
        assertEquals(1, post.size); assertTrue(post[0], "\"customer_id\":\"c0\"" in post[0] && "\"quantity\":2" in post[0])
        assertTrue("back on the list", shown("To finish"))
    }
    @Test fun newOrderIsKeptWhenTheInternetDrops() = orders {
        tap("New order"); tap("Mary Achieng"); offline = true
        tap("Save order", substring = true)
        assertTrue(shown("Your order is still here")); assertTrue(shown("Save order · KES 200"))
        snap("47-new-order-offline")
    }
    @Test fun tanks() = rule.shoot("49-tanks") { StockFeature.Content(ctx(owner = false)) }
    @Test fun today() = rule.shoot("50-today") { TodayScreen(ctx()) }
}
