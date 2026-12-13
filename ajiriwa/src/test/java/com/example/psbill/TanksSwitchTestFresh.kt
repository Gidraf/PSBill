package com.example.psbill

import com.example.psbill.modules.stock.freshPhotoNote
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Start fresh photo (owner 2026-12-13): what the attendant / owner is told after the meter photo. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FreshPhotoNoteTest {
    @Test fun readPhoto() {
        assertTrue(freshPhotoNote(JSONObject().put("read_id", "r1").put("reading", 12.3)).startsWith("The photo shows 12.3"))
        assertTrue(freshPhotoNote(JSONObject().put("read_id", "r1").put("reading", 120.0)).startsWith("The photo shows 120."))
    }
    @Test fun unreadableOrRefused() {
        assertTrue(freshPhotoNote(JSONObject().put("read_id", "r1")).contains("could not be read"))
        assertTrue(freshPhotoNote(JSONObject().put("error", "x").put("code", "NO_TOKENS")).contains("by hand"))
    }
}
