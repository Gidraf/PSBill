package com.example.psbill

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val shouldStartKiosk = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"

        if (!shouldStartKiosk) return

        val serviceIntent = Intent(context, KioskService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(serviceIntent)
        } else {
            context.startService(serviceIntent)
        }

        // Paused by the owner ("Normal TV"): the TV starts on its own launcher (pinned by setHome), no
        // PSBill screen; the service keeps syncing so "Resume PSBill" still works.
        if (RemoteControl.isPaused(context) && !RemoteControl.isRemoving(context)) {
            RemoteControl.setHome(context, false)
            return
        }

        // Bring kiosk UI back immediately after boot/reboot/package-restart.
        val mainIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        context.startActivity(mainIntent)
    }
}
