package com.example.psbill.ui

import com.example.psbill.ui.screens.*
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

/** The week picked on the weekly report, and the tank's walk through it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WeeklyReportTest {
    private fun day(y: Int, m: Int, d: Int, h: Int = 12) = Calendar.getInstance(NAIROBI).apply { clear(); set(y, m - 1, d, h, 0) }

    @Test fun `a week is Monday to Sunday, also over the new year`() {
        assertEquals("2026-12-28" to "2027-01-03", weekRange(0, day(2027, 1, 1)))
        assertEquals("2026-12-21" to "2026-12-27", weekRange(1, day(2027, 1, 1)))
    }

    @Test fun `Monday starts its own week and Sunday ends it`() {
        assertEquals("2026-12-21" to "2026-12-27", weekRange(0, day(2026, 12, 21, 0)))
        assertEquals("2026-12-21" to "2026-12-27", weekRange(0, day(2026, 12, 27, 23)))
    }

    @Test fun `the steps add up from the start to the end`() {
        val w = JSONObject("""{"opening":1595,"restocked":2640,"sold":2288,"into_packs":20,"thrown":250,"counts":-900,"other_week":20,"closing":797}""")
        val steps = waterSteps(w)
        assertEquals(797.0, steps.dropLast(1).sumOf { it.second }, 0.01)
        assertEquals("At the end" to 797.0, steps.last())
    }

    @Test fun `steps where nothing happened are left out`() {
        assertEquals(listOf("At the start", "Sold", "At the end"),
            waterSteps(JSONObject("""{"opening":100,"sold":40,"closing":60}""")).map { it.first })
    }
}
