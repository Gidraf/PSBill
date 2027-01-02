package com.example.psbill.core

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * What this business lets its phone app use (owner 2027-01-02: "make the app work with all / some / minimal
 * functions"). The owner's three switches arrive in every heartbeat (`settings.features`); all are on until told
 * otherwise. Off = its screens are hidden and the permission is never asked for. A build made after a switch went
 * off also lacks the permission itself ([CompiledModules.limits]: no_sms, no_contacts, no_location).
 */
object AppFeatures {
    data class Use(val sms: Boolean = true, val contacts: Boolean = true, val location: Boolean = true) {
        /** Nothing is read from the phone: staff type everything in. */
        val basic: Boolean get() = !sms && !contacts && !location
    }

    /** Compose state: screens redraw the moment a switch changes. */
    var now by mutableStateOf(Use())
        private set

    fun from(settings: JSONObject, limits: Set<String>): Use {
        val f = settings.optJSONObject("features")
        fun on(key: String) = (f?.optBoolean(key, true) ?: true) && "no_$key" !in limits
        return Use(on("sms"), on("contacts"), on("location"))
    }

    /** Read what the server last said (app start, and after every heartbeat). */
    fun load(context: Context) {
        now = from(DeviceAgent.settings(context), CompiledModules.limits)
    }

    private val PERMISSIONS = mapOf(
        "sms" to setOf("READ_SMS", "RECEIVE_SMS", "SEND_SMS", "WRITE_SMS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH"),
        "contacts" to setOf("READ_CONTACTS", "WRITE_CONTACTS", "READ_CALL_LOG", "WRITE_CALL_LOG"),
        "location" to setOf("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION"),
    )

    /** May the app ask for / use this Android permission? */
    fun allows(use: Use, permission: String): Boolean {
        val p = permission.removePrefix("android.permission.")
        return when {
            p in PERMISSIONS.getValue("sms") -> use.sms
            p in PERMISSIONS.getValue("contacts") -> use.contacts
            p in PERMISSIONS.getValue("location") -> use.location
            p == "READ_PHONE_STATE" -> use.sms || use.contacts   // picks the SIM for SMS, and goes with the call log
            else -> true
        }
    }

    /** The sign-in prompts wait for this business's first heartbeat, so a shop that switched SMS off is never asked. */
    suspend fun awaitKnown(context: Context, partnerId: String) {
        repeat(40) {
            if (DeviceIdentity.prefs(context).getString(FOR, null) == partnerId) { load(context); return }
            delay(500)
        }
    }

    internal const val FOR = "agent_settings_for"
}
