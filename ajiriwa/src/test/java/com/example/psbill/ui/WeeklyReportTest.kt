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

    @Test fun `a day is one day and a month runs to its last day`() {
        assertEquals("2027-01-01" to "2027-01-01", periodRange("day", 0, day(2027, 1, 1, 1)))
        assertEquals("2026-12-31" to "2026-12-31", periodRange("day", 1, day(2027, 1, 1)))
        assertEquals("2026-12-01" to "2026-12-31", periodRange("month", 1, day(2027, 1, 31)))
        assertEquals("2027-02-01" to "2027-02-28", periodRange("month", 1, day(2027, 3, 31)))
        assertEquals("2026-12-28" to "2027-01-03", periodRange("week", 0, day(2027, 1, 1)))
    }

    @Test fun `a quiet day reads start, sold, left`() {
        val s = JSONObject("""{"kind":"packed","unit":"pcs","opening":12,"restocked":0,"restocked_ready":0,"packed_here":0,"sold":5,"into_packs":0,"thrown":0,"counts":0,"other_day":0,"closing":7}""")
        assertEquals(listOf("Start" to 12.0, "Sold" to -5.0, "Left" to 7.0), itemSteps(s))
        val none = JSONObject("""{"kind":"packed","opening":12,"sold":0,"closing":12}""")
        assertEquals(listOf("Start", "Sold", "Left"), itemSteps(none).map { it.first })
        assertEquals("0.0", itemSteps(none)[1].second.toString())      // never "-0"
        val bottles = JSONObject("""{"kind":"goods","opening":40,"sold":0,"into_packs":10,"closing":30}""")
        assertEquals(listOf("Start", "Into packs", "Left"), itemSteps(bottles).map { it.first })
    }

    @Test fun `every item of the server's week and day adds up, and starts where the day before ended`() {
        val week = JSONObject(javaClass.getResource("/period_report.json")!!.readText())
        var left = emptyMap<String, Double>()
        val days = week.getJSONArray("days")
        for (i in 0 until days.length()) {
            val rows = days.getJSONObject(i).getJSONArray("stock")
            val now = HashMap<String, Double>()
            for (k in 0 until rows.length()) rows.getJSONObject(k).let { r ->
                val steps = itemSteps(r)
                assertEquals(r.getString("name"), r.getDouble("closing"), steps.dropLast(1).sumOf { it.second }, 0.11)
                left[r.getString("item_id")]?.let { assertEquals(r.getString("name"), it, steps.first().second, 0.05) }
                now[r.getString("item_id")] = steps.last().second
            }
            left = now
        }
        val w = week.getJSONObject("water")
        assertEquals(w.getDouble("closing"), waterSteps(w).dropLast(1).sumOf { it.second }, 0.11)
        assertEquals(-95.0, waterSteps(w).first { it.first == "Frozen into ice" }.second, 0.01)
    }

    @Test fun `packed sales say how they were paid, an older server says nothing`() {
        assertEquals("M-Pesa 3,600 · Cash 450 · No payment found 600",
            paidLine(JSONObject("""{"money":4650,"mpesa":3600,"bank":0,"cash":450,"unlinked":600}""")))
        assertEquals("", paidLine(JSONObject("""{"name":"Bottles"}""")))
    }

    @Test fun `the comparison is a sentence, and silent without an earlier period`() {
        fun m(pct: String, before: Int) = JSONObject("""{"compare":{"label":"last Friday","previous":$before,"change_pct":$pct}}""")
        assertEquals("12% more than last Friday (KES 3,000)", compareLine(m("12", 3000)))
        assertEquals("8% less than last Friday (KES 3,000)", compareLine(m("-8", 3000)))
        assertEquals("Last Friday: KES 3,000", compareLine(m("null", 3000)))
        assertEquals(null, compareLine(m("null", 0)))
        assertEquals("36% less than the week before (KES 35,795)", compareLine(JSONObject("""{"previous_sales":35795,"change_pct":-36}""")))
    }
}
