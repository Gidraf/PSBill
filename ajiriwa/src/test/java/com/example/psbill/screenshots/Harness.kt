package com.example.psbill.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.psbill.core.ActivityLog
import com.example.psbill.core.ModuleContext
import com.example.psbill.ui.theme.AjiriwaTheme
import com.example.psbill.ui.theme.ThemePrefs
import com.github.takahirom.roborazzi.captureRoboImage
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** Where the pictures go: ajiriwa/screenshots/<light|dark>/<name>.png */
const val OUT = "screenshots"

/** "phone" = what the screen shows, "full" = the whole page on one tall picture. */
var FRAME = "phone"

/** Every API call answered from [Fixtures] (longest matching path prefix wins). */
fun fakeServer() {
    ActivityLog.testClient = OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        val path = req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")
        val body = Fixtures.answer(req.method, path)
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
            .code(if (body == null) 404 else 200).message("OK")
            .body((body ?: """{"error":"not in sample data"}""").toResponseBody("application/json".toMediaType()))
            .build()
    }.build()
}

fun ctx(owner: Boolean = true, water: Boolean = true, navigate: (String) -> Unit = {}) = ModuleContext(
    server = "api.example.test",
    headers = { Headers.headersOf("Authorization", "Bearer x") },
    partnerId = "p1",
    userJson = """{"id":"u1","name":"Grace Wanjiku","email":"grace@example.com","staff_role":"${if (owner) "owner" else "attendant"}","permissions":[]}""",
    isAdmin = false,
    canSendSms = true,
    printerIp = "",
    onPrinterIpChange = {},
    navigateTo = navigate,
    staffRole = if (owner) "owner" else "attendant",
    modules = setOf("orders", "customers", "stock", "sms", "whatsapp", "water"),
    isWater = water,
)

/** Draws [content] once, then runs [steps]: each snap() saves the screen in light and dark. */
fun ComposeContentTestRule.shots(content: @Composable () -> Unit, steps: Shots.() -> Unit) {
    val app = org.robolectric.RuntimeEnvironment.getApplication()
    ThemePrefs.set(app, "light")
    setContent { AjiriwaTheme { androidx.compose.material3.Surface(color = com.example.psbill.ui.theme.AjiriwaColors.Canvas) { content() } } }
    settle()
    Shots(this, app).steps()
    ThemePrefs.set(app, "light")
}

class Shots(private val rule: ComposeContentTestRule, private val app: android.app.Application) {
    fun snap(name: String) {
        for (mode in listOf("light", "dark")) {
            ThemePrefs.set(app, mode)
            rule.settle()
            rule.onRoot().captureRoboImage("$OUT/$FRAME/$mode/$name.png")
        }
        ThemePrefs.set(app, "light")
        rule.settle()
    }
    /** Taps the first thing showing [text] (a tab, a row). */
    fun tap(text: String, substring: Boolean = false) {
        val node = rule.onAllNodesWithText(text, substring = substring, useUnmergedTree = true)[0]
        runCatching { node.performScrollTo() }   // chips past the screen edge sit in a scrolling row
        rule.settle()
        node.performClick()
        rule.settle()
    }
    fun back() { androidx.test.espresso.Espresso.pressBackUnconditionally(); rule.settle() }
}

fun ComposeContentTestRule.shoot(name: String, content: @Composable () -> Unit) = shots(content) { snap(name) }

/** Lets the fake answers land (they come back on IO threads) and animations finish. */
fun ComposeContentTestRule.settle() {
    repeat(4) {
        mainClock.advanceTimeBy(1_500)
        waitForIdle()
        Thread.sleep(250)
    }
}
