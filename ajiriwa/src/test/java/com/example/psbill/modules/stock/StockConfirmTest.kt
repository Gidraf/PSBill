package com.example.psbill.modules.stock

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 409 CONFIRM_NEEDED answers and the warnings on saved stock edits. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StockConfirmTest {
    @Test fun confirmNeededCarriesEveryConsequence() {
        val c = ConfirmNeeded(JSONObject("""{"code": "CONFIRM_NEEDED", "error": "This changes a metered tank",
            "consequences": [{"level": "warn", "text": "Above capacity"}, {"level": "confirm", "text": "No delivery recorded"}, {"text": ""}]}"""))
        assertEquals("This changes a metered tank", c.message)
        assertEquals(listOf("warn", "confirm"), c.consequences.map { it.level })
    }

    @Test fun savedNoteJoinsMessageAndWarnings() {
        assertEquals("Saved\nHourly check takes it again", savedNote(JSONObject("""{"message": "Saved", "consequences": [{"level": "warn", "text": "Hourly check takes it again"}]}""")))
        assertNull(savedNote(JSONObject("""{"ok": true}""")))
    }
}
