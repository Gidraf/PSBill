package com.example.psbill.screenshots

import androidx.compose.ui.test.junit4.createComposeRule
import com.example.psbill.ui.screens.*
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Pictures of every screen, light + dark, from sample data. Run: ./gradlew :ajiriwa:testDebugUnitTest -Pscreens */
abstract class OwnerScreens(private val frame: String) {
    @get:Rule val rule = createComposeRule()
    @Before fun setUp() { FRAME = frame; fakeServer() }

    @Test fun today() = rule.shoot("01-today") { TodayScreen(ctx()) }

    @Test fun board() = rule.shots({ BoardScreen(ctx()) }) {
        snap("02-board-customers")
        tap("My deliveries"); snap("03-board-my-deliveries")
        tap("Routes"); snap("04-board-routes")
        tap("Tap to show only this trip"); snap("04b-board-route-focused")
        tap("Sales"); snap("05-board-sales")
        tap("Week"); snap("06-board-week")
        tap("Calls"); snap("07-board-calls")
        tap("Predictions"); snap("08-board-predictions")
    }

    @Test fun orderTracking() = rule.shoot("12b-order-tracking") {
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp)) {
            OrderTrackingMap("https://api.test", { okhttp3.Headers.headersOf() }, "o0", height = 320)
        }
    }

    @Test fun meterReadings() = rule.shoot("09-meter-readings") { MeterReadingsScreen(ctx()) }

    @Test fun inbox() = rule.shots({ InboxScreen(ctx()) }) {
        snap("20-whatsapp-inbox")
        tap("Mary Achieng"); snap("21-whatsapp-chat")
    }

    @Test fun usage() = rule.shoot("40-usage") { UsageScreen(ctx()) }
    @Test fun staff() = rule.shoot("41-staff") { StaffScreen(ctx()) }
    @Test fun billing() = rule.shoot("42-billing") { BillingScreen(ctx()) }
    @Test fun settings() = rule.shoot("43-business-settings") { BusinessSettingsScreen(ctx()) }
    @Test fun businesses() = rule.shoot("44-businesses") { BusinessesScreen(ctx()) }
    @Test fun photos() = rule.shoot("45-logo-photos") { BusinessPhotosScreen(ctx()) }
    @Test fun roles() = rule.shoot("46-roles") { RolesScreen(ctx()) }
    @Test fun waterSetup() = rule.shoot("47-shop-setup") { WaterSetupScreen(ctx()) }
    @Test fun attendantSeesNoOwnerScreen() = rule.shoot("48-roles-as-attendant") { RolesScreen(ctx(owner = false)) }
}

/** Phone-sized pictures (what fits on a 411 x 891 dp screen). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class OwnerScreensPhone : OwnerScreens("phone")

/** The whole page on one tall picture (for design tools). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp-xxhdpi")
class OwnerScreensFull : OwnerScreens("full")
