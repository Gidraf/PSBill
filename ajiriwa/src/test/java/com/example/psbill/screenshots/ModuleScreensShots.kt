package com.example.psbill.screenshots

import androidx.compose.ui.test.junit4.createComposeRule
import com.example.psbill.modules.customers.CustomersFeature
import com.example.psbill.modules.dashboard.DashboardFeature
import com.example.psbill.modules.orders.OrdersFeature
import com.example.psbill.modules.sms.SmsFeature
import com.example.psbill.modules.stock.StockFeature
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

abstract class ModuleScreens(private val frame: String) {
    @get:Rule val rule = createComposeRule()
    @Before fun setUp() { FRAME = frame; fakeServer() }

    @Test fun catalogue() = rule.shoot("19-catalogue") { com.example.psbill.modules.catalogue.CatalogueFeature.Content(ctx()) }

    @Test fun dashboard() = rule.shoot("10-dashboard") { DashboardFeature.Content(ctx(water = false)) }

    @Test fun orders() = rule.shots({ OrdersFeature.Content(ctx()) }) {
        snap("11-orders")
        tap("Mary Achieng"); snap("12-order-detail")
    }

    @Test fun customers() = rule.shots({ CustomersFeature.Content(ctx()) }) {
        snap("13-customers")
        tap("Mary Achieng"); snap("14-customer-page")
    }

    @Test fun stock() = rule.shots({ StockFeature.Content(ctx()) }) {
        snap("15-tanks")
        tap("Activity"); snap("16-tanks-activity")
        tap("Report"); snap("17-tanks-report")
        tap("Tally"); snap("17b-tanks-tally")
    }

    @Test fun stockAttendant() = rule.shoot("18-tanks-attendant") { StockFeature.Content(ctx(owner = false)) }

    @Test fun messages() = rule.shots({ SmsFeature.Content(ctx()) }) {
        snap("30-messages-chats")
        tap("Mary Achieng"); snap("31-messages-thread")
    }

    @Test fun messagesCalls() = rule.shots({ SmsFeature.Content(ctx()) }) {
        tap("Calls"); snap("32-messages-calls")
        tap("Sent by the system"); snap("33-messages-system-queue")
    }
}

/** Phone-sized pictures (what fits on a 411 x 891 dp screen). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ModuleScreensPhone : ModuleScreens("phone")

/** The whole page on one tall picture (for design tools). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp-xxhdpi")
class ModuleScreensFull : ModuleScreens("full")
