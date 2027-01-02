package com.example.psbill

import com.example.psbill.core.AppFeatures
import com.example.psbill.core.AppFeatures.Use
import com.example.psbill.core.AppModules
import com.example.psbill.core.AppUpdater
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The owner's switches for SMS, contacts and location (AppFeatures, owner 2027-01-02). */
@RunWith(RobolectricTestRunner::class)   // org.json is Android's
@Config(sdk = [34])
class AppFeaturesTest {
    private fun settings(json: String) = JSONObject(json)

    @Test fun everythingIsOnUntilTheServerSaysOff() {
        assertEquals(Use(), AppFeatures.from(JSONObject(), emptySet()))                     // an older server
        assertEquals(Use(sms = false), AppFeatures.from(settings("""{"features":{"sms":false,"contacts":true}}"""), emptySet()))
        assertTrue(AppFeatures.from(settings("""{"features":{"sms":false,"contacts":false,"location":false}}"""), emptySet()).basic)
    }

    @Test fun aBuildWithoutLocationNeverUsesIt() =
        assertEquals(Use(location = false), AppFeatures.from(settings("""{"features":{"location":true}}"""), setOf("no_location")))

    @Test fun permissionsFollowTheSwitches() {
        val basic = Use(sms = false, contacts = false, location = false)
        for (p in listOf("READ_SMS", "SEND_SMS", "READ_CONTACTS", "READ_CALL_LOG", "ACCESS_FINE_LOCATION", "READ_PHONE_STATE")) {
            assertFalse(p, AppFeatures.allows(basic, "android.permission.$p"))
            assertTrue(p, AppFeatures.allows(Use(), "android.permission.$p"))
        }
        assertTrue(AppFeatures.allows(basic, "android.permission.CAMERA"))                  // the meter photo stays
        assertTrue(AppFeatures.allows(basic, "android.permission.POST_NOTIFICATIONS"))
        assertTrue(AppFeatures.allows(Use(contacts = false), "android.permission.READ_PHONE_STATE"))
    }

    @Test fun messagesScreenGoesWithSms() {
        val mods = setOf("orders", "inventory", "customers")
        fun keys(use: Use) = AppModules.partnerVisible(mods, true, false, use).map { it.key }
        assertFalse("sms" in keys(Use(sms = false)))
        assertEquals(keys(Use()) - "sms", keys(Use(sms = false)))
    }

    @Test fun sameVersionIsInstalledOnlyWhenItsLimitsDiffer() {
        assertFalse(AppUpdater.otherLimits(null, emptySet()))                               // an older server says nothing
        assertFalse(AppUpdater.otherLimits(JSONArray(), emptySet()))
        assertTrue(AppUpdater.otherLimits(JSONArray(listOf("no_sms")), emptySet()))
        assertFalse(AppUpdater.otherLimits(JSONArray(listOf("no_sms")), setOf("no_sms")))
    }
}
