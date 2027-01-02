package com.example.psbill.screenshots

import androidx.compose.material3.Surface
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import com.example.psbill.core.Api
import com.example.psbill.core.rememberResource
import com.example.psbill.ui.screens.*
import com.example.psbill.ui.theme.AjiriwaColors
import org.json.JSONObject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Reports (day, week, an older server's week) and Ice & cooler boxes: whole pages on a tall phone, first screens on a small one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WeeklyReportShots {
    @get:Rule val rule = createComposeRule()
    private fun file(name: String) = javaClass.getResource("/$name")!!.readText()
    private fun report(name: String) = Fixtures.first("/api/v1/stock/p1/reports/weekly", file(name))
    @Before fun setUp() {
        FRAME = "phone"; fakeServer()
        Fixtures.first("/api/v1/ice/p1", file("ice.json")); Fixtures.first("/api/v1/ice/p1/places/x", file("ice_place.json"))
    }
    @Config(sdk = [34], qualifiers = "w360dp-h3000dp-xhdpi")
    @Test fun day() { report("day_report.json"); rule.shoot("95-day-report") { ReportsScreen(ctx()) } }
    @Config(sdk = [34], qualifiers = "w360dp-h4200dp-xhdpi")
    @Test fun week() { report("period_report.json"); rule.shots({ ReportsScreen(ctx()) }) { tap("Week"); tap("Wed 30 Dec", substring = true); snap("96-week-report") } }
    @Config(sdk = [34], qualifiers = "w360dp-h3300dp-xhdpi")
    @Test fun olderServer() { report("weekly_report.json"); rule.shots({ ReportsScreen(ctx()) }) { tap("Week"); snap("97-weekly-report") } }
    @Config(sdk = [34], qualifiers = "w360dp-h740dp-xxhdpi")
    @Test fun small() { report("day_report.json"); rule.shoot("98-day-report-small") { ReportsScreen(ctx()) } }

    @Config(sdk = [34], qualifiers = "w360dp-h2400dp-xhdpi")
    @Test fun ice() = rule.shoot("100-ice") { IceScreen(ctx()) }
    @Config(sdk = [34], qualifiers = "w360dp-h740dp-xxhdpi")
    @Test fun iceStart() { Fixtures.first("/api/v1/ice/p1", """{"set_up":false}"""); rule.shoot("101-ice-start") { IceScreen(ctx()) } }
    @Config(sdk = [34], qualifiers = "w360dp-h740dp-xxhdpi")
    @Test fun iceDelivery() = rule.shots({
        val o = JSONObject(file("ice.json")); val box = o.getJSONArray("boxes").getJSONObject(0)
        Surface(color = AjiriwaColors.Surface) { FormBody(dropForm(o, box, box.getJSONObject("at")) {}) {} }
    }) { rule.onNodeWithText("Bags still in the box").performTextInput("3"); snap("102-ice-delivery") }
    @Config(sdk = [34], qualifiers = "w360dp-h900dp-xxhdpi")
    @Test fun iceSendOut() = rule.shoot("104-ice-send-out") {
        val o = JSONObject(file("ice.json"))
        Surface(color = AjiriwaColors.Surface) { FormBody(placeForm(o, o.getJSONArray("boxes").getJSONObject(2), owner = false) {}) {} }
    }
    @Config(sdk = [34], qualifiers = "w360dp-h740dp-xxhdpi")
    @Test fun iceSmall() = rule.shoot("105-ice-small-attendant") { IceScreen(ctx(owner = false)) }
    @Config(sdk = [34], qualifiers = "w360dp-h740dp-xxhdpi")
    @Test fun icePlace() = rule.shoot("103-ice-place") {
        Surface(color = AjiriwaColors.Surface) { PlaceDetail(rememberResource(Api(ctx()), "/api/v1/ice/p1/places/x")) }
    }
}
