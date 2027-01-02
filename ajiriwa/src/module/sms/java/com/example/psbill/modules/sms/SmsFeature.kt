package com.example.psbill.modules.sms

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.psbill.SmsDispatcherService
import com.example.psbill.core.FeatureModule
import com.example.psbill.core.ModuleContext
import com.example.psbill.core.NavModule
import com.example.psbill.ui.screens.SmsEngineScreen
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

object SmsFeature : FeatureModule() {
    override val slug = "sms"
    override val nav = NavModule("sms", "Messages", Icons.Filled.Sms, order = 30)
    override val syncStreams get() = SmsSync.streams
    override val restoreWriters get() = SmsRestore.writers

    private val http by lazy { com.example.psbill.core.ActivityLog.client }

    @Composable
    override fun Content(ctx: ModuleContext) {
        val prompt = rememberSmsPermissionPrompt()
        var engine by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        if (engine) {
            androidx.activity.compose.BackHandler { engine = false }
            Column(Modifier.fillMaxSize()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { engine = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to messages") }
                    Text("SMS engine & sync", style = MaterialTheme.typography.titleMedium)
                }
                SmsEngineScreen(
                    server = ctx.server,
                    headers = ctx.headers,
                    isAdmin = ctx.isAdmin,
                    onRequestPermissions = prompt,
                )
            }
        } else MessagesScreen(ctx, askPermissions = prompt, openEngine = { engine = true })
    }

    /** Ask for SMS permissions / default-SMS role once per sign-in and keep the engine running. */
    @Composable
    override fun SessionEffects(ctx: ModuleContext) {
        val context = LocalContext.current
        val prompt = rememberSmsPermissionPrompt()
        val use = com.example.psbill.core.AppFeatures.now
        LaunchedEffect(ctx.partnerId, use.sms, use.contacts) {
            com.example.psbill.core.AppFeatures.awaitKnown(context, ctx.partnerId)
            val now = com.example.psbill.core.AppFeatures.now
            if (now.sms || now.contacts) prompt()
            if (now.sms) startEngine(context) else onLogout(context)     // off: the SMS engine stops
        }
    }

    @Composable
    override fun TopBarAction(ctx: ModuleContext) {
        if (!ctx.canSendSms || !com.example.psbill.core.AppFeatures.now.sms) return
        var open by remember { mutableStateOf(false) }
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.Sms, "Send an SMS", tint = com.example.psbill.ui.theme.AjiriwaColors.Primary)
        }
        if (open) SmsComposeDialog(ctx) { open = false }
    }

    override fun onLogout(context: Context) {
        runCatching { context.stopService(Intent(context, SmsDispatcherService::class.java)) }
    }

    fun startEngine(context: Context) {
        val canSend = ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        if (!canSend || !com.example.psbill.core.AppFeatures.now.sms) {
            Log.w("SmsFeature", "SEND_SMS not granted yet; engine starts once permissions are granted")
            return
        }
        try {
            ContextCompat.startForegroundService(context, Intent(context, SmsDispatcherService::class.java))
        } catch (e: Exception) {
            Log.e("SmsFeature", "Failed to start SmsDispatcherService: ${e.message}")
        }
    }

    private val requiredPermissions: Array<String>
        get() = buildList {
            add(Manifest.permission.READ_SMS)
            add(Manifest.permission.RECEIVE_SMS)
            add(Manifest.permission.SEND_SMS)
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.READ_CALL_LOG)
            add(Manifest.permission.READ_PHONE_STATE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()

    @Composable
    fun rememberSmsPermissionPrompt(): () -> Unit {
        val context = LocalContext.current
        val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
        // the default-SMS-app request comes after the explainer and Android's prompts, never before
        val askRole: () -> Unit = remember(context) { { requestSmsRole(context, roleLauncher) } }
        // explained first (PermissionExplainer.kt): what SMS / call log / contacts are for + a business-only phone
        val ask = com.example.psbill.ui.rememberExplainedPermissions { granted ->
            if (com.example.psbill.core.AppFeatures.now.sms && (Manifest.permission.SEND_SMS in granted ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED)
            ) {
                startEngine(context)
                askRole()
            }
        }
        return remember(context) {
            { ask(requiredPermissions) }
        }
    }

    private fun requestSmsRole(
        context: Context,
        roleLauncher: androidx.activity.result.ActivityResultLauncher<Intent>,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_SMS) && !roleManager.isRoleHeld(RoleManager.ROLE_SMS)) {
                runCatching { roleLauncher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)) }
            }
        } else if (Telephony.Sms.getDefaultSmsPackage(context) != context.packageName) {
            runCatching {
                context.startActivity(Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                    putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }
    }

    @Composable
    private fun SmsComposeDialog(ctx: ModuleContext, onDismiss: () -> Unit) {
        val context = LocalContext.current
        var smsPhone by remember { mutableStateOf("") }
        var smsMessage by remember { mutableStateOf("") }
        var isSending by remember { mutableStateOf(false) }
        val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = com.example.psbill.ui.theme.AjiriwaColors.Surface,
            title = { Text("Send SMS", fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = smsPhone,
                        onValueChange = { smsPhone = it },
                        label = { Text("Phone Number (+254...)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                    )
                    OutlinedTextField(
                        value = smsMessage,
                        onValueChange = { smsMessage = it },
                        label = { Text("Message") },
                        modifier = Modifier.fillMaxWidth().height(100.dp),
                        maxLines = 5,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val parts = if (smsMessage.isEmpty()) 0 else (smsMessage.length + 152) / 153
                        Text("${smsMessage.length} chars · ${maxOf(parts, if (smsMessage.length <= 160 && smsMessage.isNotEmpty()) 1 else parts)} SMS", color = Color.Gray, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (smsPhone.isBlank() || smsMessage.isBlank()) {
                            Toast.makeText(context, "Phone and message are required", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        isSending = true
                        val payload = JSONObject().apply {
                            put("message", smsMessage.trim())
                            put("phone_numbers", JSONArray().apply { put(smsPhone.trim()) })
                        }
                        val req = Request.Builder()
                            .url("${ctx.baseUrl}/api/v1/kiosk/sms/send")
                            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                            .headers(ctx.headers())
                            .build()
                        http.newCall(req).enqueue(object : Callback {
                            override fun onFailure(call: Call, e: IOException) {
                                mainHandler.post {
                                    isSending = false
                                    Toast.makeText(context, "Failed: ${e.message}", Toast.LENGTH_SHORT).show()
                                }
                            }
                            override fun onResponse(call: Call, response: Response) {
                                val ok = response.isSuccessful
                                val code = response.code
                                response.close()
                                mainHandler.post {
                                    isSending = false
                                    if (ok) {
                                        Toast.makeText(context, "SMS queued", Toast.LENGTH_SHORT).show()
                                        onDismiss()
                                    } else {
                                        Toast.makeText(context, "Failed ($code)", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        })
                    },
                    enabled = !isSending,
                    colors = ButtonDefaults.buttonColors(containerColor = com.example.psbill.ui.theme.AjiriwaColors.Primary)
                ) {
                    if (isSending) CircularProgressIndicator(color = com.example.psbill.ui.theme.AjiriwaColors.OnPrimary, modifier = Modifier.size(16.dp))
                    else Text("Send", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
        )
    }
}
