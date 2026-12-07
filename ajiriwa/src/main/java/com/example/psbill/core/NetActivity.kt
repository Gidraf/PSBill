package com.example.psbill.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Interceptor

/**
 * How many screen requests are on the way (owner 2026-12-07: "a loader on every network request, not annoying and
 * not a blocker"). The shell draws a thin line under the top bar while this is above zero for a moment; nothing is
 * blocked. Background traffic (heartbeat, SMS / call / GPS uploads, alert polls) is not counted, so a phone that
 * uploads all day does not show a line all day.
 */
object NetActivity {
    private val _busy = MutableStateFlow(0)
    val busy: StateFlow<Int> = _busy

    private val BACKGROUND = listOf(
        "/heartbeat", "/api/v1/mobile/", "/kiosk/sms/", "/kiosk/gateway/", "/kiosk/ws", "/delivery/location",
        "/delivery/call-logs", "/staff-alerts/state", "/events?", "/app-update", "/activity",
    )

    fun counts(path: String): Boolean = BACKGROUND.none { path.contains(it) }

    val interceptor = Interceptor { chain ->
        val req = chain.request()
        val path = req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")
        if (!counts(path)) return@Interceptor chain.proceed(req)
        _busy.value = _busy.value + 1
        try { chain.proceed(req) } finally { _busy.value = (_busy.value - 1).coerceAtLeast(0) }
    }
}
