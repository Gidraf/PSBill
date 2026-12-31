package com.example.psbill.screenshots

import androidx.compose.ui.test.junit4.createComposeRule
import com.example.psbill.ui.screens.ReportsScreen
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Reports -> Weekly report: a tall phone shows the whole page, a small one its first screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WeeklyReportShots {
    @get:Rule val rule = createComposeRule()
    @Before fun setUp() {
        FRAME = "phone"; fakeServer()
        Fixtures.first("/api/v1/stock/p1/reports/weekly", javaClass.getResource("/weekly_report.json")!!.readText())
    }
    @Config(sdk = [34], qualifiers = "w360dp-h3300dp-xhdpi")
    @Test fun whole() = rule.shoot("97-weekly-report") { ReportsScreen(ctx()) }
    @Config(sdk = [34], qualifiers = "w360dp-h740dp-xxhdpi")
    @Test fun small() = rule.shoot("98-weekly-report-small") { ReportsScreen(ctx()) }
}
