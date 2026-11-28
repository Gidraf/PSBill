package com.example.psbill

import com.example.psbill.RemoteControl.Launcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Normal TV" (owner 2026-11-28): the pure decisions behind pausing / resuming PSBill. */
class RemoteControlTest {
    private val own = "com.example.psbill"

    @Test fun picksTheTvsOwnLauncherNeverPsbillOrFallbackHome() {
        val list = listOf(
            Launcher(own, "com.example.psbill.HomeAlias", false, 0),
            Launcher("com.android.tv.settings", "com.android.tv.settings.FallbackHome", true, -1000),
            Launcher("com.thirdparty.launcher", "x.Home", false, 10),
            Launcher("com.google.android.tvlauncher", "com.google.android.tvlauncher.MainActivity", true, 0),
        )
        assertEquals("com.google.android.tvlauncher", RemoteControl.pickTvLauncher(list, own)?.pkg)
        assertEquals("com.thirdparty.launcher", RemoteControl.pickTvLauncher(list.take(3), own)?.pkg)
        assertNull(RemoteControl.pickTvLauncher(list.take(2), own))
    }

    @Test fun serverPauseIsIgnoredWhileAResumeOnTheTvIsPending() {
        val now = 1_000_000_000L
        assertTrue(RemoteControl.effectivePaused(true, false, 0L, now))
        assertFalse(RemoteControl.effectivePaused(false, false, 0L, now))
        // opened on the TV a minute ago, server not told yet: stays resumed
        assertFalse(RemoteControl.effectivePaused(true, false, now - 60_000, now))
        // the server never took the resume: after the window the pause wins again
        assertTrue(RemoteControl.effectivePaused(true, false, now - RemoteControl.RESUME_PENDING_MS, now))
        // removal always wins
        assertTrue(RemoteControl.effectivePaused(false, true, now - 60_000, now))
    }

    @Test fun onlyAnAppMenuLaunchCountsAsOpenedByAPerson() {
        assertTrue(RemoteControl.isMenuLaunch("android.intent.action.MAIN",
            setOf("android.intent.category.LEANBACK_LAUNCHER")))
        assertTrue(RemoteControl.isMenuLaunch("android.intent.action.MAIN", setOf("android.intent.category.LAUNCHER")))
        assertFalse(RemoteControl.isMenuLaunch("android.intent.action.MAIN", setOf("android.intent.category.HOME")))
        assertFalse(RemoteControl.isMenuLaunch(null, null))   // started by PSBill itself (service, boot)
    }
}
