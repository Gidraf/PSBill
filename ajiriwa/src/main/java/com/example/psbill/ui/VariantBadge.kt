package com.example.psbill.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.core.AppVariant

/** Top-bar mark of which APK this is: OWNER (personal phone, reads nothing from the phone) or
 *  ATTENDANT (business phone: SMS, calls, contacts, location). Matches the launcher name. */
@Composable
fun VariantBadge() {
    val owner = AppVariant.isOwner
    Text(
        text = if (owner) "OWNER" else "ATTENDANT",
        color = Color.White,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(end = 6.dp)
            .background(if (owner) Color(0xFF7E57C2) else Color(0xFF00897B), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
