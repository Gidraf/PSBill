package com.example.psbill

import com.example.psbill.ui.components.Fmt
import com.example.psbill.ui.screens.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

/** The order list's days, search and row words, and what To finish and New order send. */
@RunWith(RobolectricTestRunner::class)   // org.json is Android's
@Config(sdk = [34])
class OrderQueryTest {
    private val zone = TimeZone.getDefault()
    @After fun back() = TimeZone.setDefault(zone)
    private fun inZones(run: () -> Unit) = listOf("Africa/Nairobi", "UTC", "America/New_York", "Asia/Tokyo").forEach {
        TimeZone.setDefault(TimeZone.getTimeZone(it)); run()
    }

    @Test fun todaySendsBothEnds() {
        assertEquals("/api/v1/shop/orders?page=1&per_page=20&tz=Africa/Nairobi&start_date=2027-01-01&end_date=2027-01-01",
            ordersPath(1, 20, days = presetDays("today", "2027-01-01")))
        assertEquals(Days("2026-12-31", "2026-12-31"), presetDays("yesterday", "2027-01-01"))
        assertEquals(Days("2026-12-26", "2027-01-01"), presetDays("week", "2027-01-01"))
        assertEquals(Days("2026-12-03", "2027-01-01"), presetDays("month", "2027-01-01"))
        assertEquals(Days(), presetDays(""))
    }

    /** The old calendar opened on the day before in Nairobi, and OK then saved yesterday. */
    @Test fun calendarKeepsTheDayInEveryZone() = inZones {
        for (d in listOf("2027-01-01", "2026-12-31", "2026-02-28")) assertEquals(d, pickedDay(pickerMillis(d)!!))
        assertEquals(0L, pickerMillis("2027-01-01")!! % 86_400_000L)
        assertNull(pickerMillis("rubbish"))
    }

    @Test fun todayIsNairobisDayInEveryZone() = inZones {
        // 21:30 UTC on 31 December is already 1 January at the shop
        assertEquals("2027-01-01", Fmt.dayIso("2026-12-31T21:30:00"))
        assertEquals("2026-12-31", Fmt.dayIso("2026-12-31T20:59:59.123456"))
        assertEquals("Today 00:30", orderTime("2026-12-31T21:30:00", "2027-01-01"))
        assertEquals("Yesterday 23:59", orderTime("2026-12-31T20:59:59.123456", "2027-01-01"))
        assertEquals("", orderTime("null", "2027-01-01"))
    }

    @Test fun backwardsDaysAreSwappedAndTextIsEncoded() {
        val p = ordersPath(2, 20, OPEN_STATUSES, Days("2027-01-05", "2027-01-01"), "Mary & Co")
        assertTrue(p, p.contains("&start_date=2027-01-01&end_date=2027-01-05"))
        assertTrue(p, p.contains("&name=Mary+%26+Co"))
        assertTrue(p, p.contains("DELIVERED+AWAITING+PAYMENTS"))
        assertTrue(ordersPath(1, 20, search = "cmj60plti000009ldtdyy27yq").contains("&order_id=cmj60"))
        assertTrue("a name with a number is still a name", ordersPath(1, 20, search = "Block4B").contains("&name=Block4B"))
    }

    @Test fun rowWords() {
        val o = JSONObject("""{"status":"PENDING","amount":"300","item":[{"product_name":"20L refill","quantity":2},{"product_name":"Tap","quantity":1.5}]}""")
        assertEquals(listOf("2 × 20L refill", "1.5 × Tap"), orderLines(orderItems(o)))
        assertEquals("Not paid" to false, paidState(o))
        assertEquals("Paid M-Pesa" to true, paidState(JSONObject("""{"status":"PENDING","amount":"300","auto_mpesa_code":"UKJ1"}""")))
        assertEquals("KES 200 still to pay" to false, paidState(JSONObject("""{"status":"PENDING","amount":"300","order_metadata":{"paid_total":100}}""")))
        assertNull("no proof: say nothing", paidState(JSONObject("""{"status":"DELIVERED","amount":"300"}""")))
        assertEquals(listOf("2 × Family pack"), orderLines(org.json.JSONArray("""[{"bundle_id":"b","bundle_name":"Family pack","bundle_qty":2,"product_id":"p1"},{"bundle_id":"b","bundle_name":"Family pack","bundle_qty":2,"product_id":"p2"}]""")))
        assertTrue(noProducts(JSONObject("""{"item":null}"""))); assertTrue(noProducts(JSONObject("""{"item":[]}""")))
    }

    @Test fun nextStepOfAnOrder() {
        fun s(st: String, items: String = """[{"product_id":"p"}]""") = nextStep(JSONObject("""{"status":"$st","item":$items}"""))
        assertEquals(NextStep.ADD_PRODUCTS, s("PENDING", "[]"))
        assertEquals(NextStep.DELIVER, s("PROCESSING")); assertEquals(NextStep.DELIVER, s("ON_MY_WAY"))
        assertEquals(NextStep.GET_PAID, s("DELIVERED AWAITING PAYMENTS"))
        assertEquals(NextStep.NONE, s("DELIVERED")); assertEquals(NextStep.NONE, s("PAID")); assertEquals(NextStep.NONE, s("CANCELLED"))
    }

    @Test fun toFinishSplitsAndKeepsFreshOrdersOut() {
        val now = Fmt.millis("2027-01-01T12:00:00")!!
        fun o(id: String, at: String, st: String, items: String) = JSONObject("""{"id":"$id","createdAt":"$at","status":"$st","item":$items}""")
        val (need, close) = toFinish(listOf(
            o("a", "2027-01-01T11:59:00", "PENDING", "[]"), o("b", "2026-12-20T08:00:00", "PENDING", "[]"),
            o("x", "2026-12-20T08:00:00", "DELIVERED", """[{"product_id":"p"}]"""), o("y", "2026-12-20T08:00:00", "CANCELLED", "[]"),
            o("c", "2026-12-31T08:00:00", "PENDING", """[{"product_id":"p"}]"""), o("d", "2027-01-01T11:00:00", "PENDING", """[{"product_id":"p"}]""")), now)
        assertEquals(listOf("a", "b"), need.map { it.optString("id") })
        assertEquals(listOf("c"), close.map { it.optString("id") })
    }

    @Test fun onlyAGuessThatCostsWhatWasPaidIsOneTap() {
        val g = guessesOf(JSONObject("""{"candidates":[{"label":"Usual","total":200,"lines":[{"product_id":"p1","name":"20L refill","quantity":2}]},{"lines":[]}]}"""))
        assertEquals(1, g.size); assertEquals("2 × 20L refill", g[0].text)
        assertTrue(g[0].fits(200.0)); assertFalse(g[0].fits(180.0)); assertFalse(g[0].fits(0.0))
    }

    @Test fun newOrderSendsThePinTheServerReads() {
        val b = newOrderBody("c1", mapOf("p1" to 2, "p2" to 0), " Blue gate ", -1.29 to 36.78, "ukj12345ab")
        assertEquals("c1", b.getString("customer_id")); assertEquals(1, b.getJSONArray("items").length())
        assertEquals("Blue gate", b.getString("location_name")); assertEquals(-1.29, b.getDouble("lat"), 0.0); assertEquals(36.78, b.getDouble("lng"), 0.0)
        assertEquals("MPESA", b.getString("payment_method")); assertEquals("UKJ12345AB", b.getString("payment_ref"))
        val noPin = newOrderBody("c1", mapOf("p1" to 1), "Blue gate", null, "")
        assertFalse("a place without a pin must not link a saved place", noPin.has("location_name"))
        assertEquals("Blue gate", noPin.getString("notes")); assertEquals("CASH", noPin.getString("payment_method"))
    }

    @Test fun usualBasketCountsABundleOnce() {
        assertEquals(mapOf("p1" to 2), usualQty(JSONObject("""{"usual":{"items":[{"product_id":"p1","quantity":2}]}}""")))
        assertTrue(usualQty(JSONObject("""{"usual":null}""")).isEmpty())
    }
}
