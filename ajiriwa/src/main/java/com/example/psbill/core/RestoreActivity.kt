package com.example.psbill.core

import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Opened from the "Restore your business data" notification (or This phone -> Restore): shows how far the restore
 * got and walks the user through what Android needs first - allow Contacts / Call log, and for SMS make Ajiriwa
 * the SMS app for a moment (only the default SMS app may write messages), then offers to switch back.
 */
class RestoreActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PhoneRestore.refresh(this)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { RestoreScreen(onClose = { finish() }) } } }
    }

    override fun onResume() {
        super.onResume()
        PhoneRestore.refresh(this)
    }
}

private val NAMES = mapOf("contacts" to "Contacts", "sms" to "SMS", "mpesa" to "M-Pesa SMS", "calls" to "Call history")

private fun stateText(s: String) = when (s) {
    "done" -> "done"
    "running" -> "restoring…"
    "waiting" -> "waiting for you"
    "failed" -> "failed"
    "not_supported" -> "not in this app"
    else -> "waiting"
}

@Composable
private fun RestoreScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val ui by PhoneRestore.ui.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val blockers = remember(ui, tick) { PhoneRestore.blockers(context) }
    val isSmsApp = remember(ui, tick) { runCatching { Telephony.Sms.getDefaultSmsPackage(context) == context.packageName }.getOrDefault(false) }
    val previous = remember(ui, tick) { PhoneRestore.previousSmsApp(context) }

    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        tick++
        PhoneRestore.resume(context)
    }
    val role = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        tick++
        PhoneRestore.resume(context)
    }

    fun askSmsApp() {
        PhoneRestore.rememberSmsApp(context)
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS) && !rm.isRoleHeld(RoleManager.ROLE_SMS)) {
                runCatching { role.launch(rm.createRequestRoleIntent(RoleManager.ROLE_SMS)) }
            }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                role.launch(Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
                    .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, context.packageName))
            }
        }
    }

    fun switchBack(pkg: String) {
        if (Build.VERSION.SDK_INT >= 29) {
            // Android 10+ lets only the user pick another SMS app: open Default apps
            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                context.startActivity(Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
                    .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, pkg))
            }
        }
        PhoneRestore.forgetPreviousSmsApp(context)
        tick++
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Restore business data", fontWeight = FontWeight.Bold, fontSize = 22.sp)
        Text("The owner asked to put the business's contacts, messages and calls from the server back on this phone. " +
            "Nothing already on the phone is copied twice.", fontSize = 14.sp)

        if (ui.requestId == null && !ui.finished) {
            Text("No restore is waiting on this phone.", fontSize = 14.sp)
        }
        ui.streams.forEach { (k, s) ->
            val total = s.optInt("total")
            val done = s.optInt("written") + s.optInt("skipped")
            Column {
                Text("${NAMES[k] ?: k}: ${stateText(s.optString("state"))}", fontWeight = FontWeight.SemiBold)
                Text(buildString {
                    append("${s.optInt("written")} restored")
                    if (s.optInt("skipped") > 0) append(", ${s.optInt("skipped")} already on the phone")
                    if (total > 0) append(" of $total")
                }, fontSize = 13.sp)
                if (total > 0 && s.optString("state") != "done") {
                    LinearProgressIndicator(progress = { (done.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                }
                s.optString("message").takeIf { it.isNotBlank() && s.optString("state") != "done" }?.let { Text(it, fontSize = 12.sp) }
            }
        }
        if (ui.running) LinearProgressIndicator(Modifier.fillMaxWidth())

        blockers.filter { it.kind == RestoreBlocker.PERMISSION }.flatMap { it.permissions }.distinct().takeIf { it.isNotEmpty() }?.let { p ->
            Card { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Allow access", fontWeight = FontWeight.Bold)
                Text("Android asks before an app may add contacts or call history. These stay on this phone; they are " +
                    "the business's own records from the server.", fontSize = 13.sp)
                Button(onClick = { perms.launch(p.toTypedArray()) }) { Text("Allow") }
            } }
        }
        if (blockers.any { it.kind == RestoreBlocker.SMS_APP }) {
            Card { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Make Ajiriwa the SMS app for a moment", fontWeight = FontWeight.Bold)
                Text("Android lets only the phone's SMS app add messages. Choose Ajiriwa on the next screen; the SMS are " +
                    "restored, then you can switch back to your usual SMS app here. No message is sent.", fontSize = 13.sp)
                Button(onClick = { askSmsApp() }) { Text("Make Ajiriwa the SMS app") }
                TextButton(onClick = onClose) { Text("Not now (SMS wait, the rest goes on)") }
            } }
        }
        if (previous != null && isSmsApp && blockers.none { it.kind == RestoreBlocker.SMS_APP } &&
            ui.streams.filterKeys { it == "sms" || it == "mpesa" }.values.all { it.optString("state") == "done" } &&
            ui.streams.keys.any { it == "sms" || it == "mpesa" }) {
            Card { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("SMS restored", fontWeight = FontWeight.Bold)
                Text(if (Build.VERSION.SDK_INT >= 29) "To use your usual SMS app again, open Default apps -> SMS app and pick it." +
                    " The business SMS keep working either way." else "Switch back to your usual SMS app.", fontSize = 13.sp)
                OutlinedButton(onClick = { switchBack(previous) }) { Text("Switch back") }
            } }
        }
        ui.error?.let { Text("Some data could not be restored: $it", fontSize = 13.sp) }
        if (ui.finished && ui.error == null) Text("All done.", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ui.requestId != null && !ui.running) OutlinedButton(onClick = { PhoneRestore.resume(context) }) { Text("Try again") }
            TextButton(onClick = onClose) { Text("Close") }
        }
    }
}
