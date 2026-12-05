package com.example.psbill.ui

import com.example.psbill.ui.theme.AjiriwaColors
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

private val autoHttp by lazy { com.example.psbill.core.ActivityLog.client }

private data class AutoFeature(
    val key: String, val label: String, val sends: String, val mode: String, val modes: List<String>,
    val ownerSet: Boolean, val state: String, val line: String,
)

/**
 * Automatic features (owner 2026-12-01): things that start by themselves once the system has learned enough.
 * Same data as the dashboard Settings -> Automatic features (GET /api/v1/business-config/<pid>/automatic);
 * the owner sets each to Automatic / On / Off (PUT .../automatic/<key>). Attendants only read.
 */
@Composable
fun AutomaticFeaturesCard(server: String, partnerId: String, headers: () -> Headers, owner: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val base = remember(server) { "https://${server.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')}" }
    var items by remember { mutableStateOf<List<AutoFeature>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun parse(body: String): List<AutoFeature> {
        val arr = JSONObject(body).optJSONArray("features") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val ms = o.optJSONArray("modes")
            AutoFeature(
                o.optString("key"), o.optString("label"), o.optString("sends"), o.optString("mode"),
                if (ms == null) emptyList() else (0 until ms.length()).map { ms.getString(it) },
                o.optBoolean("owner_set"), o.optString("state"), o.optString("line"),
            )
        }
    }

    suspend fun load() {
        if (partnerId.isBlank()) return
        val got = withContext(Dispatchers.IO) {
            runCatching {
                autoHttp.newCall(Request.Builder().url("$base/api/v1/business-config/$partnerId/automatic").headers(headers()).build())
                    .execute().use { r -> if (r.isSuccessful) parse(r.body?.string().orEmpty()) else null }
            }.getOrNull()
        }
        if (got == null) error = "Could not load" else { items = got; error = null }
    }

    LaunchedEffect(partnerId, server) { load() }

    fun set(f: AutoFeature, mode: String) {
        if (busy) return
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val body = JSONObject().put("mode", mode).toString().toRequestBody("application/json".toMediaType())
                    autoHttp.newCall(
                        Request.Builder().url("$base/api/v1/business-config/$partnerId/automatic/${f.key}").headers(headers()).put(body).build()
                    ).execute().use { r -> if (r.isSuccessful) parse(r.body?.string().orEmpty()) else null }
                }.getOrNull()
            }
            if (ok != null) items = ok else Toast.makeText(context, "Could not save", Toast.LENGTH_SHORT).show()
            busy = false
        }
    }

    Card(colors = CardDefaults.cardColors(containerColor = AjiriwaColors.Surface), shape = RoundedCornerShape(12.dp)) {
        Column(modifier = Modifier.padding(16.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Automatic features", color = AjiriwaColors.Primary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text("On by default; each starts only when the system is sure. Automatic = wait until sure, On = now, Off = never.",
                color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
            error?.let { Text(it, color = Color(0xFFFF5252), fontSize = 12.sp) }
            items.forEach { f ->
                val shown = if (f.mode == "auto" && "auto" !in f.modes) "on" else f.mode
                val stateColor = when (f.state) { "active" -> AjiriwaColors.Primary; "waiting" -> AjiriwaColors.Warning; else -> AjiriwaColors.TextSecondary }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(f.label + if (!f.ownerSet) "  (default)" else "", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("Sends: ${f.sends}", color = AjiriwaColors.TextSecondary, fontSize = 11.sp)
                    Text(f.line, color = stateColor, fontSize = 12.sp)
                    if (owner) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            f.modes.forEach { m ->
                                FilterChip(
                                    selected = shown == m,
                                    onClick = { if (shown != m) set(f, m) },
                                    enabled = !busy,
                                    label = { Text(when (m) { "auto" -> "Automatic"; "on" -> "On"; else -> "Off" }, fontSize = 12.sp) },
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(color = Color(0xFF243049))
            }
        }
    }
}
