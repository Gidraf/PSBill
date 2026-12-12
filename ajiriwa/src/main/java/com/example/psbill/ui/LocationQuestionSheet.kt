package com.example.psbill.ui

import android.widget.Toast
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
import com.example.psbill.core.DeviceAgent
import com.example.psbill.core.LocationQuestions
import com.example.psbill.ui.theme.AjiriwaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The location question of the moment as a bottom sheet (attendant phone only): "Back at the shop?" or "Who was
 * that stop?". The attendant can always say Not now; the server's text says why we ask (we learn from it).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationQuestionSheet() {
    val context = LocalContext.current
    if (!remember { LocationQuestions.enabledHere(context) }) return
    val agent by DeviceAgent.state.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { DeviceAgent.refreshPrompts(context) } } }
    var skipped by remember { mutableStateOf(setOf<String>()) }
    val q = agent.prompts.firstOrNull { LocationQuestions.key(it) !in skipped } ?: return
    val k = LocationQuestions.key(q)
    var busy by remember(k) { mutableStateOf(false) }
    var picking by remember(k) { mutableStateOf(q.optJSONObject("suggestion") == null) }
    var search by remember(k) { mutableStateOf("") }
    var hits by remember(k) { mutableStateOf<List<JSONObject>>(emptyList()) }
    LaunchedEffect(k, search) {
        if (search.trim().length < 2) { hits = emptyList(); return@LaunchedEffect }
        delay(300)
        hits = withContext(Dispatchers.IO) { LocationQuestions.search(context, search) }
    }
    fun send(answer: String, customerId: String? = null, orderId: String? = null) {
        busy = true
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching { LocationQuestions.answer(context, q, answer, customerId, orderId) }.getOrElse { "Could not save: ${it.message}" }
            }
            busy = false
            if (answer == "later") skipped = skipped + k
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }
    ModalBottomSheet(onDismissRequest = { skipped = skipped + k }, containerColor = AjiriwaColors.SurfaceAlt) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val shop = q.optString("kind") == "shop"
            Text(if (shop) "Back at the shop?" else "Who was that stop?", color = AjiriwaColors.TextPrimary,
                fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text(q.optString("text"), color = AjiriwaColors.TextSecondary, fontSize = 14.sp)
            if (shop) {
                Button(onClick = { send("yes") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Yes, I am at the shop") }
                OutlinedButton(onClick = { send("no") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("No, I am somewhere else") }
                TextButton(onClick = { send("later") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Not now") }
            } else {
                val sug = q.optJSONObject("suggestion")
                if (sug != null && !picking) {
                    Button(onClick = { send("customer", sug.optString("customer_id"), sug.optString("order_id")) }, enabled = !busy,
                        modifier = Modifier.fillMaxWidth()) { Text("Yes, ${sug.optString("name")}") }
                    reasons(sug)?.let { Text(it, color = AjiriwaColors.TextMuted, fontSize = 12.sp) }
                    OutlinedButton(onClick = { picking = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("No, someone else") }
                } else {
                    val cands = q.optJSONArray("candidates")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()
                    if (cands.isNotEmpty()) Text("Customers around that time:", color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                    cands.forEach { c ->
                        OutlinedButton(onClick = { send("customer", c.optString("customer_id"), c.optString("order_id")) }, enabled = !busy,
                            modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(c.optString("name"))
                                reasons(c)?.let { Text(it, fontSize = 11.sp, color = AjiriwaColors.TextMuted) }
                            }
                        }
                    }
                    OutlinedTextField(value = search, onValueChange = { search = it }, singleLine = true,
                        label = { Text("Someone else? Name, house or number") }, modifier = Modifier.fillMaxWidth())
                    hits.forEach { h ->
                        TextButton(onClick = { send("customer", h.optString("customer_id")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("${h.optString("name")}${h.optString("house_name").takeIf { it.isNotBlank() && it != "null" }?.let { " ($it)" } ?: ""} ${h.optString("phone")}")
                        }
                    }
                }
                OutlinedButton(onClick = { send("not_customer") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Not a customer") }
                TextButton(onClick = { send("later") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Not now") }
            }
        }
    }
}

private fun reasons(c: JSONObject): String? {
    val a = c.optJSONArray("reasons") ?: return null
    val list = (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
    return if (list.isEmpty()) null else list.joinToString(" · ")
}
