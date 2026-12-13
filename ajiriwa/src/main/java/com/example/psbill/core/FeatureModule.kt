package com.example.psbill.core

import android.content.Context
import androidx.compose.runtime.Composable
import okhttp3.Headers

/**
 * Everything a feature module needs from the app shell. Modules never reach
 * into MainActivity directly, so any of them can be left out of a build.
 */
class ModuleContext(
    /** API host, e.g. "api.ajiriwa.gidraf.dev" (no scheme). */
    val server: String,
    val headers: () -> Headers,
    val partnerId: String,
    val userJson: String,
    val isAdmin: Boolean,
    val canSendSms: Boolean,
    val printerIp: String,
    val onPrinterIpChange: (String) -> Unit,
    /** Switch the drawer to another module by its nav key. */
    val navigateTo: (String) -> Unit,
    /** "owner" or "attendant" (server: access.staff_role). Attendants get no owner actions; the server refuses them anyway. */
    val staffRole: String = "owner",
    /** The partner's enabled server modules (GET /partners/<id>/modules, like the web sidebar). */
    val modules: Set<String> = emptySet(),
    /** A water refill shop (GET /water-setup/<id> is_water): the web shows its water menu. */
    val isWater: Boolean = false,
    /** [ArcadeGate.allowed]: a game lounge. Any arcade button or screen in a module must check this. */
    val arcade: Boolean = false,
) {
    val baseUrl: String get() = "https://$server"
    val isAttendant: Boolean get() = staffRole == "attendant"
    /** Owner screens (money, prices, staff, settings). The server's staff_fence is the real guard. */
    val isOwner: Boolean get() = isAdmin || staffRole != "attendant"
    fun hasPermission(name: String): Boolean = Permissions.hasPermission(userJson, name)
}

/**
 * A selectable, compile-time module. Each module lives in
 * `src/module/<slug>/` and exposes `com.example.psbill.modules.<slug>.<Slug>Feature`.
 * Which modules are compiled is decided by `modules.properties` at the repo
 * root; the build generates [CompiledModules] listing only those.
 */
abstract class FeatureModule {
    /** Module slug as used in modules.properties (e.g. "sms", "properties"). */
    abstract val slug: String
    abstract val nav: NavModule

    @Composable
    abstract fun Content(ctx: ModuleContext)

    /** Composed for as long as a user is signed in (start services, ask permissions). */
    @Composable
    open fun SessionEffects(ctx: ModuleContext) {}

    /** Drawn over the whole app while signed in: a full-screen lock (e.g. the daily meter reading) or nothing. */
    @Composable
    open fun Gate(ctx: ModuleContext) {}

    /** Optional button in the top app bar. */
    @Composable
    open fun TopBarAction(ctx: ModuleContext) {}

    /** Called when the user signs out. */
    open fun onLogout(context: Context) {}

    /** Phone data this module can upload on request (SMS, calls, contacts…); see [DeviceAgent]. */
    open val syncStreams: List<SyncStream> get() = emptyList()

    /** Server data this module can write back onto the phone (restore after a lost / new phone); see [PhoneRestore]. */
    open val restoreWriters: List<RestoreWriter> get() = emptyList()
}

/** Nav keys served by compiled feature modules. */
val CompiledModules.featureKeys: Set<String>
    get() = features.mapTo(mutableSetOf()) { it.nav.key }

/** The compiled feature module that owns a nav key, if any. */
fun CompiledModules.feature(navKey: String): FeatureModule? = features.firstOrNull { it.nav.key == navKey }
