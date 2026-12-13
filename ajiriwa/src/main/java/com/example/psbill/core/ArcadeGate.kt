package com.example.psbill.core

import org.json.JSONObject

/**
 * The ONE arcade switch (owner 2026-12-13: "scan and link ... and the functionality of arcade should never appear
 * on shop/gas apps ... no matter the case"). Arcade = the Playgate screens, the top-bar Scan / Link (link a TV),
 * the kiosk socket + device polling and the "Arcade attendant" label. Every one of them asks [allowed]; nav drops
 * every key in [KEYS] unless it is true, so a new arcade screen only has to put its key here.
 *
 * Only a game lounge passes: the server says so in GET /partners/<id>/modules `arcade_business` (CVPAP
 * arcade_guard: never for shop, gas, water, stationery, salon ...). Until the server has answered, the last answer
 * saved on the phone is used, and with none the app starts WITHOUT arcade. A water shop never gets it. Roles
 * (owner, admin, attendant) never add it.
 */
object ArcadeGate {
    /** Server module slugs that open the arcade. */
    val MODULES = setOf("kiosk", "gaming_kiosk")
    /** Nav keys that are arcade screens. */
    val KEYS = setOf("kiosk")
    const val PREF = "arcade_business"

    /** Pure. [arcadeBusiness] = the server's answer (null: an older server that does not send it). */
    fun allowed(compiled: Boolean, arcadeBusiness: Boolean?, modules: Set<String>, isWater: Boolean): Boolean {
        if (!compiled || isWater) return false
        if (arcadeBusiness != null) return arcadeBusiness
        return modules.any { it in MODULES }
    }

    fun allowed(arcadeBusiness: Boolean?, modules: Set<String>, isWater: Boolean): Boolean =
        allowed(CompiledModules.has("arcade"), arcadeBusiness, modules, isWater)

    /** `arcade_business` from the modules response, null when the server did not send it. */
    fun parse(body: String?): Boolean? {
        val obj = runCatching { JSONObject(body ?: return null) }.getOrNull() ?: return null
        return if (obj.has("arcade_business") && !obj.isNull("arcade_business")) obj.optBoolean("arcade_business") else null
    }

    /** Pure: the nav without arcade screens unless allowed. */
    fun <T> filterNav(items: List<T>, allowed: Boolean, key: (T) -> String): List<T> =
        if (allowed) items else items.filter { key(it) !in KEYS }
}
