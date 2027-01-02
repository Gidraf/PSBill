package com.example.psbill.screenshots

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import com.example.psbill.core.AppFeatures
import com.example.psbill.core.DeviceIdentity
import com.example.psbill.modules.customers.CustomersFeature
import com.example.psbill.modules.orders.OrdersFeature
import com.example.psbill.ui.DeviceSyncScreen
import com.example.psbill.ui.screens.BoardScreen
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app of a business that switched SMS, contacts and location off: every screen opens, without those parts. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class BasicAppShots {
    @get:Rule val rule = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun use(json: String) {
        DeviceIdentity.prefs(context).edit().putString("agent_settings", json).commit()
        AppFeatures.load(context)
    }

    @Before fun setUp() { FRAME = "basic"; fakeServer(); use("""{"features":{"sms":false,"contacts":false,"location":false}}""") }
    @After fun tearDown() = use("{}")

    private fun gone(vararg words: String) = words.forEach { rule.onAllNodesWithText(it, substring = true).assertCountEquals(0) }

    @Test fun phone() = rule.shots({ DeviceSyncScreen(ctx(owner = false)) }) {
        snap("b1-this-phone"); gone("Movement", "Track movement", "Call logs", "last synced")
    }

    @Test fun board() = rule.shots({ BoardScreen(ctx()) }) { snap("b2-board"); gone("Routes", "Calls") }

    @Test fun orders() = rule.shots({ OrdersFeature.Content(ctx()) }) {
        tap("Mary Achieng"); snap("b3-order"); gone("Send receipt by SMS", "Track this delivery")
    }

    @Test fun customer() = rule.shots({ CustomersFeature.Content(ctx()) }) {
        snap("b4-customers"); gone("SMS"); tap("Mary Achieng"); snap("b5-customer"); gone("Directions")
    }
}
