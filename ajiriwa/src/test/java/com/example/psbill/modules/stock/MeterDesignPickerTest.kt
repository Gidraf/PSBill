package com.example.psbill.modules.stock

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.psbill.core.ActivityLog
import com.example.psbill.screenshots.ctx
import com.example.psbill.ui.theme.AjiriwaTheme
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** Tanks -> Meter picture: the right design is saved, and one that changes the meter's unit always asks first. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp-xxhdpi")
class MeterDesignPickerTest {
    @get:Rule val rule = createComposeRule()
    private val puts = CopyOnWriteArrayList<Pair<String, String>>()
    private var saveCode = 200
    private var picked: String? = null

    private val designs = """{"designs":[
        {"key":"drum_4","name":"Standard","unit":"m3","whole":5,"frac":4,"frac_kind":"roller","body":"black"},
        {"key":"dial_4","name":"Red dials","unit":"m3","whole":5,"frac":4,"frac_kind":"dial","body":"brass"},
        {"key":"litre_counter","name":"Litre counter","unit":"L","whole":6,"frac":1,"frac_kind":"roller","body":"plastic"}]}"""

    @Before fun setUp() {
        ActivityLog.testClient = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val put = r.method == "PUT"
            if (put) puts += r.url.encodedPath to okio.Buffer().also { r.body!!.writeTo(it) }.readUtf8()
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(if (put) saveCode else 200).message("x")
                .body((if (put) "{}" else designs).toResponseBody("application/json".toMediaType())).build()
        }.build()
    }
    @After fun tearDown() { ActivityLog.testClient = null }

    private fun item(unit: String = "m\u00b3", read: Boolean = true) = JSONObject()
        .put("id", "w1").put("unit", "L").put("meter_unit", unit).put("meter_design", "drum_4")
        .put("last_meter_reading", if (read) 1234.5 else JSONObject.NULL)

    private fun wait(what: () -> Boolean) = rule.waitUntil(8_000) { what() }
    private fun shows(text: String) = rule.onAllNodes(androidx.compose.ui.test.hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun show(i: JSONObject) {
        rule.setContent { AjiriwaTheme { MeterDesignPicker(ctx(), i, onPicked = { picked = it }, onClose = {}) } }
        wait { shows("Red dials") }
    }

    @Test fun same_unit_is_saved_at_once() {
        show(item())
        rule.onNodeWithText("Your meter now").assertIsDisplayed()
        rule.onNodeWithText("Red dials").performClick()
        wait { picked != null }
        assertEquals(listOf("/api/v1/stock/p1/items/w1" to """{"meter_design":"dial_4"}"""), puts.toList())
        assertEquals("Red dials", picked)
    }

    @Test fun another_unit_asks_first() {
        show(item())
        rule.onNodeWithText("Litre counter").performClick()
        wait { shows("Your readings so far are in cubic metres") }
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        assertTrue(puts.isEmpty())
        rule.onNodeWithText("Litre counter").performClick()
        wait { shows("Yes, change it") }
        rule.onNodeWithText("Yes, change it").performClick()
        wait { picked != null }
        assertEquals("""{"meter_design":"litre_counter"}""", puts.single().second)
    }

    @Test fun a_failed_save_says_so_in_plain_words() {
        saveCode = 500
        show(item())
        rule.onNodeWithText("Red dials").performClick()
        wait { shows("Something went wrong. Please try again.") }
        assertNull(picked)
    }

    @Test fun unit_change_rule() {
        assertFalse(changesMeterUnit(item("m3"), "m3"))
        assertFalse(changesMeterUnit(item("m\u00b3"), "m3"))
        assertFalse(changesMeterUnit(item("L"), "L"))
        assertTrue(changesMeterUnit(item("L"), "m3"))
        assertFalse("a meter never read has nothing to compare", changesMeterUnit(item("L", read = false), "m3"))
    }
}
