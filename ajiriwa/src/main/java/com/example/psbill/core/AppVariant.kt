package com.example.psbill.core

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Who this APK is for (owner 2026-12-01), from `-Pajiriwa.variant` at build time:
 *  - attendant: the business phone - SMS gateway, M-Pesa capture, call log, contacts, location tracking.
 *  - owner: owners' / admins' PERSONAL phones - the same screens and analytics (all from the server,
 *    uploaded by the attendant phones), but no sensitive Android permission in the manifest at all.
 *
 * Code that asks for a permission goes through [declared] / [onlyDeclared]: in the owner build the
 * permission is not in the manifest, so we never show a prompt or a button that could not work.
 */
object AppVariant {
    const val OWNER = "owner"
    const val ATTENDANT = "attendant"

    val name: String get() = CompiledModules.VARIANT.ifEmpty { ATTENDANT }
    val isOwner: Boolean get() = name == OWNER

    private var cache: Set<String>? = null

    /** Permissions this APK's manifest asks for (read once). */
    fun requested(context: Context): Set<String> = cache ?: runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33)
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions?.toSet().orEmpty()
    }.getOrDefault(emptySet()).also { if (it.isNotEmpty()) cache = it }

    fun declared(context: Context, permission: String): Boolean =
        permission in requested(context) && AppFeatures.allows(AppFeatures.now, permission)

    fun onlyDeclared(context: Context, permissions: Collection<String>): List<String> {
        val have = requested(context)
        // empty = could not read the package: keep the old behaviour (ask) rather than ask nothing
        return (if (have.isEmpty()) permissions.toList() else permissions.filter { it in have })
            .filter { AppFeatures.allows(AppFeatures.now, it) }     // what the business switched off is never asked for
    }

    /** This APK can use location (attendant builds) and the business has it on. */
    fun canUseLocation(context: Context): Boolean =
        declared(context, android.Manifest.permission.ACCESS_FINE_LOCATION) ||
            declared(context, android.Manifest.permission.ACCESS_COARSE_LOCATION)
}
