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
}
