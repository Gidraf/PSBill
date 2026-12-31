package com.example.psbill.screenshots

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.example.psbill.core.ActivityLog
import com.example.psbill.modules.orders.OrdersFeature
import com.example.psbill.modules.stock.StockFeature
import com.example.psbill.ui.screens.TodayScreen
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.UnknownHostException

/** The shop attendant's order work on a small, cheap phone (360 x 640 dp), and what a lost connection looks like. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class OrderFlowShots {
    @get:Rule val rule = createComposeRule()
    private var offline = false

    @Before fun setUp() {
        FRAME = "small"; fakeServer()
        Fixtures.first("/api/v1/all-whatsapp-users", """{"results":[
            {"id":"c0","whatsappName":"Mary Achieng","whatsappNumber":"254700000000"},
            {"id":"c1","whatsappName":"Peter Otieno","whatsappNumber":"254700000001"},
            {"id":"c2","whatsappName":"Faith Njeri","whatsappNumber":"254700000002"}]}""")
        val answers = ActivityLog.testClient!!
        ActivityLog.testClient = answers.newBuilder().apply {
            interceptors().add(0, okhttp3.Interceptor { c -> if (offline) throw UnknownHostException("Unable to resolve host \"api.example.test\"") else c.proceed(c.request()) })
        }.build()
    }

    // not pictured: Add products and Cash sale (a dialog with a text box never gets idle in Robolectric)
    @Test fun orders() = rule.shots({ OrdersFeature.Content(ctx(owner = false)) }) {
        snap("40-orders")
        tap("Mary Achieng"); snap("41-order-detail")
    }
    @Test fun ordersOffline() = rule.shots({ OrdersFeature.Content(ctx(owner = false)) }) {
        offline = true
        rule.onNodeWithContentDescription("Refresh").performClick(); rule.settle()
        snap("43-orders-offline")
    }
    @Test fun newOrder() = rule.shots({ OrdersFeature.Content(ctx(owner = false)) }) {
        tap("Create order"); snap("45-new-order-1")
        tap("Mary Achieng"); snap("46-new-order-2")
        tap("Next: Select", substring = true); snap("47-new-order-3")
        rule.onAllNodesAdd(); tap("3. Checkout"); snap("48-new-order-4")
    }
    @Test fun tanks() = rule.shoot("49-tanks") { StockFeature.Content(ctx(owner = false)) }
    @Test fun today() = rule.shoot("50-today") { TodayScreen(ctx()) }
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesAdd() {
    onAllNodes(androidx.compose.ui.test.hasContentDescription("Add"))[0].performClick(); settle()
}
