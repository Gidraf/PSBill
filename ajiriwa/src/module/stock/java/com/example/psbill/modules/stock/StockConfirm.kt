package com.example.psbill.modules.stock

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.ui.theme.AjiriwaColors
import org.json.JSONObject
import java.io.IOException

/**
 * Stock edits that explain what they do (server `stock_ledger.edit_consequences` / `void_consequences`):
 * Stock take, Edit levels and Reverse answer 409 {code: "CONFIRM_NEEDED", error, consequences: [{level, text}]}
 * until they are sent again with confirm: true. Successful replies may carry warn-level consequences as a note.
 */
internal data class Consequence(val level: String, val text: String)

internal fun consequencesOf(body: JSONObject?): List<Consequence> {
    val a = body?.optJSONArray("consequences") ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { c ->
        c.optString("text").takeIf { it.isNotBlank() }?.let { Consequence(c.optString("level").ifBlank { "warn" }, it) }
    }
}

/** The 409 CONFIRM_NEEDED answer. */
internal class ConfirmNeeded(body: JSONObject) : IOException(body.optString("error").ifBlank { "Please confirm this change" }) {
    val consequences = consequencesOf(body)
}

/** One edit that can be sent again with confirm: true. */
internal class ConfirmAsk(val send: suspend (confirm: Boolean) -> JSONObject)

/** A saved edit's message + its warnings, for a toast; null when there is nothing to say. */
internal fun savedNote(r: JSONObject): String? {
    val parts = listOfNotNull(r.optString("message").takeIf { it.isNotBlank() && it != "null" }) + consequencesOf(r).map { it.text }
    return parts.joinToString("\n").takeIf { it.isNotBlank() }
}

/** "This change will ...": every consequence (confirm ones first), Save anyway / Cancel. */
@Composable
internal fun ConfirmDialog(c: ConfirmNeeded, onCancel: () -> Unit, onSave: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = AjiriwaColors.Surface,
        title = { Text("Check before saving", fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(c.message.orEmpty(), color = AjiriwaColors.TextSecondary, fontSize = 13.sp)
                c.consequences.sortedBy { if (it.level == "confirm") 0 else 1 }.forEach { q ->
                    Row(verticalAlignment = Alignment.Top) {
                        Text(if (q.level == "confirm") "!" else "i", fontWeight = FontWeight.Bold, fontSize = 13.sp,
                            color = if (q.level == "confirm") AjiriwaColors.Danger else AjiriwaColors.Warning, modifier = Modifier.width(16.dp))
                        Text(q.text, color = AjiriwaColors.TextPrimary, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onSave) { Text("Save anyway", color = AjiriwaColors.Danger, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
