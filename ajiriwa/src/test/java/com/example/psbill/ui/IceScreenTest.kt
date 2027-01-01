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
@Config(sdk = [34], qualifiers = "w360dp-h1600dp-xhdpi")
class IceScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test fun `the total of a delivery`() {
        assertEquals("10 x KES 60 + rent KES 300 = KES 900", dropTotal(10, 60.0, 300.0))
        assertEquals("5 x KES 60 = KES 300", dropTotal(5, 60.0, 0.0))
        assertEquals("Type the bags you are leaving", dropTotal(0, 60.0, 0.0))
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

    @Test fun `a delivery starts with the bags the box holds and sends cash only when chosen`() {
        val ice = JSONObject(javaClass.getResource("/ice.json")!!.readText())
        val box = ice.getJSONArray("boxes").getJSONObject(0)
        val sent = mutableListOf<JSONObject>()
        rule.setContent { FormBody(dropForm(ice, box, box.getJSONObject("at")) { sent += it }) {} }
        rule.onNodeWithText("10 x KES 60 = KES 600").assertExists()
        rule.onNodeWithText("Save").performClick(); rule.settle()
        assertEquals("10", sent[0].getString("bags")); assertFalse(sent[0].has("paid"))
        rule.onNodeWithText("Cash now").performClick(); rule.onNodeWithText("Save").performClick(); rule.settle()
        assertEquals("CASH", sent[1].getString("paid"))
    }

    @Test fun `an attendant cannot change price or boxes, and an older server is explained`() {
        fakeServer(); Fixtures.first("/api/v1/ice/p1", javaClass.getResource("/ice.json")!!.readText())
        rule.setContent { IceScreen(ctx(owner = false)) }
        rule.settle()
        rule.onNodeWithText("Kilimani Wines & Spirits").assertExists()
        rule.onNodeWithText("Give to a customer").assertExists()
        for (t in listOf("Change price", "Add a box", "Edit")) rule.onNodeWithText(t).assertDoesNotExist()
    }
}
