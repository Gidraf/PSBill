package com.example.psbill.modules.stock

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeterScannerTest {
    @Test fun drum_letters_read_as_digits() {
        assertEquals("00283", meterDigits("OO283"))
        assertEquals("2941", meterDigits("29 4l"))
        assertNull(meterDigits("m3"))          // too short
        assertNull(meterDigits("ZENNER"))      // a word, not a reading
    }

    @Test fun digits_fit_the_meter_design() {
        assertEquals(BigDecimal("283.2941"), meterValue("002832941", 5, 4))
        assertEquals(BigDecimal("12345"), meterValue("12345", 5, 0))
        assertNull(meterValue("0028329", 5, 4))   // a digit missed: never guess
    }

    @Test fun window_maps_onto_the_stored_photo() {
        val up = RectF(0.1f, 0.2f, 0.5f, 0.3f)
        assertRect(RectF(0.1f, 0.2f, 0.5f, 0.3f), uprightToRaw(up, 0))
        // phone held upright: the JPEG is stored sideways (EXIF 90): a box near the top is near the raw right edge
        assertRect(RectF(0.2f, 0.5f, 0.3f, 0.9f), uprightToRaw(up, 90))
        assertRect(RectF(0.5f, 0.7f, 0.9f, 0.8f), uprightToRaw(up, 180))
        assertRect(RectF(0.7f, 0.1f, 0.8f, 0.5f), uprightToRaw(up, 270))
    }

    @Test fun crop_keeps_the_dials_below_and_stays_in_the_picture() {
        val c = cropAround(RectF(0.2f, 0.3f, 0.8f, 0.4f))
        assertRect(RectF(0.092f, 0.22f, 0.908f, 0.62f), c)
        assertRect(RectF(0f, 0f, 1f, 1f), cropAround(RectF(0f, 0f, 1f, 0.9f)))
    }

    private fun assertRect(want: RectF, got: RectF) {
        listOf(want.left to got.left, want.top to got.top, want.right to got.right, want.bottom to got.bottom)
            .forEach { (w, g) -> assertEquals(w, g, 0.001f) }
    }

    // owner 2026-12-13: the camera took a wrong value - a read is only sure after many frames agree and it fits
    private val drum = MeterHint(whole = 5, frac = 4, last = 283.1, factor = 1000.0)

    @Test fun a_read_must_fit_the_meter() {
        assertEquals(true, fitsMeter("002832941", drum))
        assertEquals(false, fitsMeter("00283294", drum))          // a digit missed
        assertEquals(false, fitsMeter("002802941", drum))         // lower than the last reading
        assertEquals(false, fitsMeter("009832941", drum))         // 700 m3 in one go: a misread
        assertEquals(true, fitsMeter("12345", MeterHint()))       // nothing known: any 4+ digits
    }

    @Test fun frames_vote_per_digit() {
        val (win, share) = voteReads(listOf("002832941", "002832941", "008832941", "002832941", "00283294"))!!
        assertEquals("002832941", win)
        assertEquals(0.6f, share, 0.001f)
    }

    @Test fun sure_only_with_enough_agreeing_frames_close_up() {
        val good = List(6) { "002832941" }
        assertEquals("002832941", sureRead(good, drum, closeEnough = true))
        assertNull(sureRead(good.take(5), drum, closeEnough = true))           // too few frames
        assertNull(sureRead(good, drum, closeEnough = false))                  // too far: zoom in first
        assertNull(sureRead(listOf("002832941", "002832947", "002832941", "002832947", "002832941", "002832947"), drum, true))
        assertNull(sureRead(good, drum.copy(autoRead = false), true))           // pointer dials: always the AI
    }

    @Test fun zoom_advice() {
        assertEquals("in", zoomAdvice(RectF(0.4f, 0.3f, 0.6f, 0.4f)))
        assertEquals("ok", zoomAdvice(RectF(0.15f, 0.3f, 0.85f, 0.4f)))
        assertEquals("out", zoomAdvice(RectF(0.0f, 0.3f, 0.85f, 0.4f)))
        assertEquals("in", zoomAdvice(null))
    }

    @Test fun black_and_red_drums_join_into_one_window() {
        val parts = listOf(
            DigitPart("00283", RectF(0.20f, 0.30f, 0.50f, 0.40f)),
            DigitPart("2941", RectF(0.53f, 0.31f, 0.78f, 0.41f)),
            DigitPart("20230817", RectF(0.10f, 0.70f, 0.60f, 0.75f)),    // the serial number lower down
        )
        val f = pickWindow(parts, drum)!!
        assertEquals("002832941", f.digits)
        assertEquals(showRead(f.digits, drum), "00283.2941")
    }

    @Test fun a_rolling_drum_reads_the_lower_number() {
        // the last red drum turning between 1 and 2: frames flip between both - it reads 1 and the frames agree
        val reads = listOf("002832941", "002832942", "002832941", "002832942", "002832941", "002832942")
        val (win, share) = voteReads(reads)!!
        assertEquals("002832941", win)
        assertEquals(1f, share, 0.001f)
        assertEquals("002832949", voteReads(listOf("002832949", "002832940", "002832949", "002832940"))!!.first)   // 9 into 0 = 9
    }

    @Test fun only_numbers_inside_the_frame_are_read() {
        // owner 2026-12-13: the camera read the number on the cover - anything outside the frame is ignored
        val parts = listOf(
            DigitPart("12345678", RectF(0.20f, 0.10f, 0.80f, 0.18f)),     // the cover / a label above the window
            DigitPart("00283", RectF(0.20f, 0.36f, 0.50f, 0.44f)),
            DigitPart("2941", RectF(0.53f, 0.36f, 0.78f, 0.44f)),
            DigitPart("002832941", RectF(0.20f, 0.60f, 0.80f, 0.68f)),    // even a number that fits, below the frame
        )
        assertEquals("002832941", pickWindow(parts, drum)!!.digits)
        assertEquals(true, inGuide(RectF(0.20f, 0.36f, 0.50f, 0.44f)))
        assertEquals(false, inGuide(RectF(0.20f, 0.45f, 0.50f, 0.60f)))      // mostly below the frame
        assertNull(pickWindow(listOf(parts[0], parts[3]), drum))              // nothing inside: no reading
        val c = cropTight(RectF(0.20f, 0.36f, 0.78f, 0.44f))
        assertEquals(true, c.top >= GUIDE.top - 0.021f && c.bottom <= GUIDE.bottom + 0.021f)
    }

    @Test fun a_reading_is_drawn_like_the_meter() {
        // owner 2026-12-13, Aurora: 0.0174 next to a meter showing 00174 must look plainly wrong
        assertEquals("00174" to "4392", meterLayout(174.4392, 5, 4))
        assertEquals("00000" to "0174", meterLayout(0.0174, 5, 4))
        assertEquals("000274" to "35", meterLayout(274.359, 6, 2))
        assertNull(meterLayout(12.5, 0, 0))
        assertNull(meterLayout(null, 5, 4))
    }
}
