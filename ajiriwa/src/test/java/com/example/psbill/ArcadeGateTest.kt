package com.example.psbill

import com.example.psbill.core.ArcadeGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArcadeGateTest {
    private val arcadeMods = setOf("orders", "gaming_kiosk", "kiosk")

    @Test fun shopGasWaterNeverGetArcade() {
        assertFalse(ArcadeGate.allowed(true, false, arcadeMods, isWater = false))   // server: not a lounge
        assertFalse(ArcadeGate.allowed(true, true, arcadeMods, isWater = true))     // water shop
        assertFalse(ArcadeGate.allowed(true, null, setOf("orders"), isWater = false))
    }

    @Test fun loungeGetsArcade() {
        assertTrue(ArcadeGate.allowed(true, true, setOf("orders"), isWater = false))
        assertTrue(ArcadeGate.allowed(true, null, setOf("gaming_kiosk"), isWater = false))
        assertFalse(ArcadeGate.allowed(false, true, arcadeMods, isWater = false))   // not compiled
    }

    @Test fun navDropsArcadeScreens() {   // ArcadeGate.parse uses org.json, which plain JVM tests do not have
        assertEquals(listOf("orders"), ArcadeGate.filterNav(listOf("orders", "kiosk"), false) { it })
        assertEquals(listOf("orders", "kiosk"), ArcadeGate.filterNav(listOf("orders", "kiosk"), true) { it })
    }
}
