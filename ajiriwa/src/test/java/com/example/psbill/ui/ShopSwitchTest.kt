package com.example.psbill.ui

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.psbill.core.ActivityLog
import com.example.psbill.core.ModuleContext
import com.example.psbill.screenshots.ctx
import com.example.psbill.ui.theme.AjiriwaTheme
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/** More -> Switch shop: only for a login with two or more shops / business lines to switch between. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp-xxhdpi")
class ShopSwitchTest {
    @get:Rule val rule = createComposeRule()
    private val asked = AtomicInteger()
    private var state: ShopsState? = null
    @After fun tearDown() { ActivityLog.testClient = null }

    private fun load(who: String, body: String) {
        ActivityLog.testClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build().also { asked.incrementAndGet() }
        }.build()
        val c: ModuleContext = ctx().let { it.copyFor(who) }
        rule.setContent { AjiriwaTheme { state = rememberShops(c); androidx.compose.material3.Text(state?.currentName ?: "nothing") } }
        rule.waitUntil(8_000) { asked.get() > 0 }
        Thread.sleep(300); rule.waitForIdle()
    }
    private fun ModuleContext.copyFor(who: String) = ModuleContext(server = server, headers = headers, partnerId = partnerId,
        userJson = """{"id":"$who"}""", isAdmin = isAdmin, canSendSms = canSendSms, printerIp = printerIp, onPrinterIpChange = {},
        navigateTo = {}, staffRole = staffRole, modules = modules, isWater = isWater)

    @Test fun two_shops_are_listed_with_all_first() {
        load("a", """{"items":[{"id":"b1","name":"Kilimani"},{"id":"b2","name":"Ngong Rd"}],"can_pick_all":true,"is_owner":true}""")
        assertEquals(listOf("" to "All shops", "b1" to "Kilimani", "b2" to "Ngong Rd"), state!!.options.map { it.id to it.name })
        assertEquals("All shops", state!!.currentName)
    }
    @Test fun one_shop_with_a_second_business_line_can_switch() {
        load("b", """{"items":[{"id":"b1","name":"Kilimani"}],"businesses":[{"id":"u2","name":"Gas"}],"can_pick_all":true}""")
        assertEquals(listOf("All shops", "Kilimani", "Gas"), state!!.options.map { it.name })
    }
    @Test fun one_shop_sees_no_list() {
        load("c", """{"items":[{"id":"b1","name":"Kilimani"}],"can_pick_all":true}""")
        assertNull(state)
    }
    @Test fun staff_locked_to_some_shops_never_read_all_shops() {
        load("d", """{"items":[{"id":"b1","name":"Kilimani"},{"id":"b2","name":"Ngong Rd"}],"locked":["b1","b2"],"can_pick_all":false}""")
        assertEquals("All my shops", state!!.options.first().name)
    }
    @Test fun more_lists_the_shops_and_picks_one() {
        var got: String? = null
        val shops = ShopsState(listOf(ShopOption("", "All shops"), ShopOption("b1", "Kilimani")), "", "All shops") { got = it }
        ActivityLog.testClient = OkHttpClient()
        rule.setContent { AjiriwaTheme { AppShell("Maji Safi", "Owner", emptyList(), emptyList(), MORE_KEY, {}, {}, shops = shops) {} } }
        rule.waitUntil(8_000) { rule.onAllNodes(hasText("Switch shop")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Kilimani").performClick()
        assertEquals("b1", got)
    }
}
