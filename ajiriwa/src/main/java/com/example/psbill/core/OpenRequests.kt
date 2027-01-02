package com.example.psbill.core

import kotlinx.coroutines.flow.MutableStateFlow

/** Things a notification asked the app to open, read by the screen that shows them (modules may be left out). */
object OpenRequests {
    /** SMS conversation (phone number / sender) to open in Messages: address to draft text. */
    val smsThread = MutableStateFlow<Pair<String, String>?>(null)
    /** Order id to open in Orders. */
    val order = MutableStateFlow<String?>(null)
    /** WhatsApp inbox chat (customer id) to open. */
    val waChat = MutableStateFlow<String?>(null)
    /** Open the meter reading screen now (owner 2026-12-07: read the meter at any time - Tanks button, alert, notification). */
    val meter = MutableStateFlow(false)
    /** Open Orders on "To finish" (orders waiting for products or to be closed; the "Close N open orders" alert). */
    val toFinish = MutableStateFlow(false)
}
