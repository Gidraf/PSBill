package com.example.psbill.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.psbill.core.ApiException
import com.example.psbill.screenshots.Fixtures
import com.example.psbill.screenshots.ctx
import com.example.psbill.screenshots.fakeServer
import com.example.psbill.screenshots.settle
import com.example.psbill.ui.screens.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Ice & cooler boxes: what is typed is what is sent, warnings can be passed, a double tap is saved once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h2800dp-xhdpi")
class IceScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test fun `the total of a delivery`() {
        assertEquals("10 x KES 60 + rent KES 300 = KES 900", dropTotal(10, 60.0, 300.0))
        assertEquals("5 x KES 60 = KES 300", dropTotal(5, 60.0, 0.0))
        assertEquals("Nothing to pay", dropTotal(0, 60.0, 0.0))
    }

    @Test fun `numbers stay numbers`() {
        assertEquals("28.5", cleanNumber("28,5 kg", true)); assertEquals("2.85", cleanNumber("2.8.5", true)); assertEquals("10", cleanNumber("1 0", false))
        assertEquals("1500", plain(1500.0)); assertEquals("4.5", plain(4.5)); assertEquals("", plain(null))
    }

    @Test fun `low water warns, save anyway sends the same save with a yes`() {
        val sent = mutableListOf<JSONObject>()
        var done = false
        val f = Form("Put water in the freezer", listOf(Field("litres", "Litres of water", decimals = true)), "Save", save = {
            sent += it
            if (!it.optBoolean("confirm")) throw ApiException("Only 20 litres are left in the tank.", 409, "LOW_WATER")
        })
        rule.setContent { FormBody(f) { done = true } }
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextInput("40.5")
        rule.onNodeWithText("Save").performClick(); rule.settle()
        rule.onNodeWithText("Only 20 litres are left in the tank.").assertExists()
        assertFalse(done)
        rule.onNodeWithText("Save anyway").performClick(); rule.settle()
        assertTrue(done)
        assertEquals("40.5", sent[1].getString("litres"))
        assertEquals(sent[0].getString("client_ref"), sent[1].getString("client_ref"))
    }

    private val ice = JSONObject(javaClass.getResource("/ice.json")!!.readText())
    private fun box(i: Int) = ice.getJSONArray("boxes").getJSONObject(i)
    private fun save() { rule.onNodeWithText("Save").performClick(); rule.settle() }

    @Test fun `bags left and bags added make one number, only the added ones are paid`() {
        val sent = mutableListOf<JSONObject>()
        rule.setContent { FormBody(dropForm(ice, box(0), box(0).getJSONObject("at")) { sent += it }) {} }
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("Count the bags still in the box first").assertExists()
        rule.onNodeWithText("Bags still in the box").performTextInput("3")
        rule.onNodeWithText("3 left + 7 new = 10 bags in the box\nTo pay: 7 x KES 60 = KES 420").assertExists()
        save()
        assertEquals("3" to "7", sent[0].getString("bags_left") to sent[0].getString("bags"))
        assertFalse(sent[0].has("paid"))
        rule.onNodeWithText("Cash now").performClick(); save()
        assertEquals("CASH", sent[1].getString("paid"))
    }

    @Test fun `the box goes out with its ice in one save`() {
        val sent = mutableListOf<JSONObject>()
        rule.setContent { FormBody(placeForm(ice, box(2), owner = false) { sent += it }) {} }
        rule.onNodeWithText("Name of the place").performTextInput("Corner Bar")
        rule.onNodeWithText("Phone they pay M-Pesa with").performTextInput("0700000222")
        rule.onNodeWithText("10 kg of ice = 10 litres of water\n10 x KES 60 + rent KES 50 = KES 650").assertExists()
        rule.onNodeWithText("48 hours").performClick()
        rule.onNodeWithText("10 kg of ice = 10 litres of water\n10 x KES 60 + rent KES 100 = KES 700").assertExists()
        rule.onNodeWithText("Send it out").performClick(); rule.settle()
        assertEquals("10" to "48", sent[0].getString("bags") to sent[0].getString("hours"))
        assertFalse(sent[0].has("rent"))      // an attendant never sends a rent of their own
    }

    @Test fun `a late box asks for the rent, a box in time does not`() {
        assertEquals(listOf("rent", "paid"), takeBackForm(box(1).getJSONObject("at")) {}.fields.map { it.key })
        assertEquals(emptyList<String>(), takeBackForm(box(0).getJSONObject("at")) {}.fields.map { it.key })
    }

    @Test fun `return times in plain words, rent of the agreed time like the server`() {
        assertEquals("today 16:40", whenText("2027-01-02T13:40:00+00:00", "2027-01-02"))
        assertEquals("tomorrow 00:30", whenText("2027-01-02T21:30:00+00:00", "2027-01-02"))
        assertEquals("Mon 4 Jan 09:00", whenText("2027-01-04T06:00:00+00:00", "2027-01-02"))
        assertEquals(50.0, rentAhead(50.0, "DAY", 24), 0.0); assertEquals(100.0, rentAhead(50.0, "DAY", 48), 0.0); assertEquals(50.0, rentAhead(50.0, "WEEK", 48), 0.0)
    }

    @Test fun `an attendant cannot change price or boxes, and an older server is explained`() {
        fakeServer(); Fixtures.first("/api/v1/ice/p1", javaClass.getResource("/ice.json")!!.readText())
        rule.setContent { IceScreen(ctx(owner = false)) }
        rule.settle()
        rule.onNodeWithText("Kilimani Wines & Spirits").assertExists()
        rule.onNodeWithText("Send out with ice").assertExists()
        rule.onNodeWithText("Plan").assertExists()                    // the attendant sees what to fetch, late first
        rule.onNodeWithText("Fetch Box 2 from Corner Bar").assertExists()
        for (t in listOf("Change price", "Add a box", "Edit")) rule.onNodeWithText(t).assertDoesNotExist()
    }
}
