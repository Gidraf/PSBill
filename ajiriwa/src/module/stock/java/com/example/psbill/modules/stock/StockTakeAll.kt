package com.example.psbill.modules.stock

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.ui.theme.AjiriwaColors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.json.JSONObject

private fun q(v: Double): String = if (v.isNaN()) "0" else if (v % 1.0 == 0.0) v.toLong().toString() else String.format(java.util.Locale.US, "%.2f", v)

/**
 * Stock take of every item at once (owner 2026-12-07): type what you counted in each place (empty = not counted);
 * each counted item goes to POST /items/<id>/stock-take. An item whose count needs a yes (409 CONFIRM_NEEDED with
 * the consequences) stops and asks; Save anyway resends with confirm: true, Cancel skips that item.
 */
@Composable
internal fun StockTakeAllDialog(api: StockCalls, items: List<JSONObject>, onDone: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var counts by remember { mutableStateOf<Map<String, Pair<String, String>>>(emptyMap()) }
    var note by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Pair<String, ConfirmNeeded>?>(null) }
    var answer by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val num = KeyboardOptions(keyboardType = KeyboardType.Decimal)
    fun clean(v: String) = v.filter { it.isDigit() || it == '.' }

    fun save() {
        val todo = items.mapNotNull { it ->
            val (a, b) = counts[it.optString("id")] ?: return@mapNotNull null
            if (a.toDoubleOrNull() == null && b.toDoubleOrNull() == null) null else Triple(it, a.toDoubleOrNull(), b.toDoubleOrNull())
        }
        if (todo.isEmpty()) { Toast.makeText(context, "Type at least one count", Toast.LENGTH_SHORT).show(); return }
        saving = true
        scope.launch {
            var saved = 0; var skipped = 0; val failed = mutableListOf<String>(); val failedIds = mutableSetOf<String>()
            for ((item, st, rd) in todo) {
                val body = JSONObject().apply { st?.let { put("storage", it) }; rd?.let { put("ready", it) }; put("note", note) }
                val path = "/items/${item.optString("id")}/stock-take"
                val r = runCatching { api.post(path, body) }
                val e = r.exceptionOrNull()
                if (e is ConfirmNeeded) {
                    val wait = CompletableDeferred<Boolean>()
                    answer = wait; asking = item.optString("name") to e
                    val yes = wait.await()
                    asking = null; answer = null
                    if (!yes) { skipped++; continue }
                    runCatching { api.post(path, body.put("confirm", true)) }
                        .onSuccess { saved++ }.onFailure { failed += "${item.optString("name")}: ${it.message}"; failedIds += item.optString("id") }
                } else if (e != null) { failed += "${item.optString("name")}: ${e.message}"; failedIds += item.optString("id") }
                else saved++
            }
            saving = false
            val msg = buildString {
                append("Counted $saved item(s)")
                if (skipped > 0) append(", skipped $skipped")
                if (failed.isNotEmpty()) append("\nNot saved: ").append(failed.joinToString("; "))
            }
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            if (failed.isEmpty()) onDone() else counts = counts.filterKeys { it in failedIds }   // only what still needs saving
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        containerColor = AjiriwaColors.Surface,
        title = { Text("Stock take - count everything", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Type what you counted. Leave a box empty if you did not count it. Differences are kept as stock-take variance.",
                    color = AjiriwaColors.TextSecondary, fontSize = 12.sp)
                if (items.isEmpty()) Text("No stock items yet.", color = AjiriwaColors.TextMuted)
                items.forEach { it ->
                    val id = it.optString("id")
                    val unit = it.optString("unit")
                    val (a, b) = counts[id] ?: ("" to "")
                    Text(it.optString("name"), color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                    Text("Books: ${it.optString("storage_label")} ${q(it.optDouble("storage_qty"))} $unit · " +
                        "${it.optString("ready_label")} ${q(it.optDouble("ready_qty"))} $unit", color = AjiriwaColors.TextMuted, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(a, { v -> counts = counts + (id to (clean(v) to b)) }, label = { Text(it.optString("storage_label")) },
                            singleLine = true, keyboardOptions = num, modifier = Modifier.weight(1f))
                        OutlinedTextField(b, { v -> counts = counts + (id to (a to clean(v))) }, label = { Text(it.optString("ready_label")) },
                            singleLine = true, keyboardOptions = num, modifier = Modifier.weight(1f))
                    }
                    HorizontalDivider(color = AjiriwaColors.Border)
                }
                OutlinedTextField(note, { note = it }, label = { Text("Note (optional)") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { Button(enabled = !saving, onClick = { save() }) { Text(if (saving) "Saving..." else "Save counts") } },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") } },
    )
    asking?.let { (name, c) ->
        ConfirmDialog(confirmNamed(name, c), onCancel = { answer?.complete(false) }) { answer?.complete(true) }
    }
}

/** The same question with the item's name in front, so the owner knows which count it is about. */
private fun confirmNamed(name: String, c: ConfirmNeeded): ConfirmNeeded {
    val body = JSONObject().put("error", "$name: ${c.message.orEmpty()}")
        .put("consequences", org.json.JSONArray().apply { c.consequences.forEach { put(JSONObject().put("level", it.level).put("text", it.text)) } })
    return ConfirmNeeded(body)
}
