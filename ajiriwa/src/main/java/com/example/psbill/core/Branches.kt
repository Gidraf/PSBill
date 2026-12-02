package com.example.psbill.core

import android.content.Context
import android.content.pm.PackageManager
import okhttp3.Interceptor

/**
 * Shop branches (server: app/services/branches.py). The branch an owner picked in the top bar is sent on every API
 * call as X-Branch-Id, so every screen shows that branch's numbers; empty = all branches (one-shop businesses never
 * change). Branch staff are locked to their branch by the server whatever is sent.
 */
object Branches {
    private const val PREFS = "AttenderPrefs"
    @Volatile var current: String = ""
        private set

    private fun key(partnerId: String) = "branch_id:$partnerId"

    fun init(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pid = p.getString("partner_id", "") ?: ""
        current = if (pid.isBlank()) "" else p.getString(key(pid), "") ?: ""
    }

    fun set(context: Context, partnerId: String, branchId: String) {
        current = branchId
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (branchId.isBlank()) remove(key(partnerId)) else putString(key(partnerId), branchId)
        }.apply()
    }

    val interceptor = Interceptor { chain ->
        val req = chain.request()
        val b = current
        if (b.isBlank() || req.header("X-Branch-Id") != null || !req.url.encodedPath.startsWith("/api/")) {
            chain.proceed(req)
        } else {
            chain.proceed(req.newBuilder().header("X-Branch-Id", b).build())
        }
    }

    /** True only in a build that declares location (the attendant app). The owner app never asks for location. */
    fun buildHasLocation(context: Context): Boolean = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions?.contains(android.Manifest.permission.ACCESS_FINE_LOCATION) == true
    }.getOrDefault(false)
}
