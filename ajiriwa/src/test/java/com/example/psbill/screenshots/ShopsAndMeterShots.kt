package com.example.psbill.screenshots

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.psbill.core.NavModule
import com.example.psbill.modules.stock.MeterDesignPicker
import com.example.psbill.ui.*
import org.json.JSONObject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** More -> Switch shop, and Tanks -> Meter picture, on a small phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xxhdpi")
class ShopsAndMeterShots {
    @get:Rule val rule = createComposeRule()
    @Before fun setUp() {
        FRAME = "phone"; fakeServer()
        Fixtures.first("/api/v1/stock/meter-designs", """{"designs":[
            {"key":"drum_4","name":"Black numbers + 4 red numbers (standard)","seen":"The usual water meter: one window with black numbers for m3, then 4 red numbers for the litres.","unit":"m3","whole":5,"frac":4,"frac_kind":"roller","body":"black"},
            {"key":"dial_4","name":"Black numbers + 4 red dials","seen":"Most house and shop meters from the water company (brass or blue body, small round red dials).","unit":"m3","whole":5,"frac":4,"frac_kind":"dial","body":"brass"},
            {"key":"litre_counter","name":"Litre counter on the dispenser","seen":"Flow meters on the filling tap that count litres, not m3.","unit":"L","whole":6,"frac":1,"frac_kind":"roller","body":"plastic"},
            {"key":"digital_lcd","name":"Digital screen (prepaid / smart meter)","seen":"Meters with a small grey screen.","unit":"m3","whole":5,"frac":3,"frac_kind":"lcd","body":"lcd"}]}""")
    }
    @Test fun more() = rule.shoot("95-more-switch-shop") {
        AppShell("Maji Safi Refill", "Owner", listOf(NavModule("today", "Today", Icons.Filled.Home), NavModule("x", "Reports & downloads", Icons.Filled.Home)),
            listOf("today"), MORE_KEY, {}, {},
            shops = ShopsState(listOf(ShopOption("", "All shops"), ShopOption("b1", "Maji Safi Kilimani"), ShopOption("b2", "Maji Safi Ngong Rd")), "b1", "Maji Safi Kilimani") {}) {}
    }
    @Test fun picker() = rule.shoot("96-meter-picture") {
        MeterDesignPicker(ctx(), JSONObject("""{"id":"w1","unit":"L","meter_unit":"m3","meter_design":"drum_4","last_meter_reading":1234.5}"""), {}, {})
    }
}
