package com.example.psbill

import android.app.ApplicationExitInfo
import com.example.psbill.core.AppHealth
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppHealthTest {
    @Test fun exitReasonsHavePlainNames() {
        assertEquals("anr", AppHealth.reasonName(ApplicationExitInfo.REASON_ANR))
        assertEquals("crash_native", AppHealth.reasonName(ApplicationExitInfo.REASON_CRASH_NATIVE))
        assertEquals("killed_by_system", AppHealth.reasonName(ApplicationExitInfo.REASON_SIGNALED))
        assertEquals("force_stopped", AppHealth.reasonName(ApplicationExitInfo.REASON_USER_STOPPED))
    }

    @Test fun anrTraceKeepsTheMainThread() {
        val t = "----- pid 1 -----\n\"Signal Catcher\" daemon\n  at x\n\n\"main\" prio=5 tid=1 Blocked\n  at com.example.psbill.A.b(A.kt:3)\n\n\"other\"\n"
        val m = AppHealth.mainThread(t)
        assertTrue(m.startsWith("\"main\""))
        assertTrue(m.contains("A.kt:3"))
        assertTrue(!m.contains("other"))
    }

    @Test fun onlySettingsCountAsChanges() {
        val old = JSONObject().put("default_sms", true).put("ram_free_mb", 900).put("battery_optimized", false)
        val now = JSONObject().put("default_sms", false).put("ram_free_mb", 300).put("battery_optimized", false)
        val c = AppHealth.changes(old, now)
        assertEquals(1, c.length())
        assertEquals("default_sms", c.getJSONObject(0).getString("key"))
        assertEquals(0, AppHealth.changes(null, now).length())   // first start: nothing to compare with
    }
}
