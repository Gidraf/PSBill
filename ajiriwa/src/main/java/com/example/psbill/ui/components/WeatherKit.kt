package com.example.psbill.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.core.*
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Radius
import com.example.psbill.ui.theme.Space
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Weather + the week ahead, the same as the web's Today tile (today-glance.tsx WeatherTile): today's icon, high / low,
 * forecast text, the effect on sales (busier / quieter x factor), holiday and expected buyers; then the next 6 days.
 * Data: GET /api/v1/water-board/<pid>/week -> days[] {date, weekday, weather {code, tmax, tmin, rain_mm, text},
 * factor, holiday, expected_buyers}.
 */
object Weather {
    /** WMO weather code -> emoji (same mapping as the web's weatherIcon). */
    fun icon(code: Int?, rain: Double?): String = when {
        code == null -> if ((rain ?: 0.0) >= 1) "🌧️" else "⛅"
        code == 0 -> "☀️"
        code <= 3 -> "⛅"
        code == 45 || code == 48 -> "🌫️"
        code >= 95 -> "⛈️"
        code >= 80 -> "🌦️"
        code >= 51 -> "🌧️"
        else -> "☁️"
    }

    fun deg(v: Double?): String = v?.let { "${it.roundToInt()}°" } ?: "--"

    /** factor -> words + colour, as the web: above 1.04 busier, below 0.96 quieter. */
    @Composable
    fun effect(f: Double?): Pair<String, Color> {
        val x = f ?: 1.0
        return when {
            x > 1.04 -> "Busier x${"%.2f".format(x)}" to AjiriwaColors.Success
            x < 0.96 -> "Quieter x${"%.2f".format(x)}" to AjiriwaColors.Warning
            else -> "Ordinary day" to AjiriwaColors.TextSecondary
        }
    }

    fun code(w: JSONObject?): Int? = w?.takeIf { it.has("code") && !it.isNull("code") }?.optInt("code")
}

@Composable
fun WeatherWeekCard(days: List<JSONObject>, onClick: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    if (days.isEmpty()) return
    val t = days[0]
    val w = t.obj("weather")
    val (effText, effColor) = Weather.effect(t.d("factor"))
    AppCard(modifier, onClick = onClick) {
        Text("Weather & the week ahead", style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.TextSecondary)
        Spacer(Modifier.height(Space.sm))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Weather.icon(Weather.code(w), w.d("rain_mm")), fontSize = 40.sp)
            Spacer(Modifier.width(Space.md))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(Weather.deg(w.d("tmax")), style = MaterialTheme.typography.headlineSmall, color = AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold)
                    Text(" / ${Weather.deg(w.d("tmin"))}", style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextSecondary)
                }
                Text(w.s("text").ifBlank { "No forecast" } + (w.d("rain_mm")?.takeIf { it > 0 }?.let { " · ${Fmt.num(it)} mm rain" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
                Text(effText + (t.s("holiday").takeIf { it.isNotBlank() }?.let { " - $it" } ?: "") + " · ~${Fmt.num(t.d("expected_buyers")?.roundToInt()?.toDouble())} buyers",
                    style = MaterialTheme.typography.bodySmall, color = effColor, fontWeight = FontWeight.SemiBold)
            }
        }
        val rest = days.drop(1).take(6)
        if (rest.isNotEmpty()) {
            Spacer(Modifier.height(Space.md))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                rest.forEach { d ->
                    val dw = d.obj("weather")
                    val (_, c) = Weather.effect(d.d("factor"))
                    Column(Modifier.width(64.dp).background(AjiriwaColors.SurfaceAlt, RoundedCornerShape(Radius.md)).padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(d.s("weekday").ifBlank { Fmt.day(d.s("date")).take(3) }, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = AjiriwaColors.TextPrimary)
                        Text(Weather.icon(Weather.code(dw), dw.d("rain_mm")), fontSize = 22.sp)
                        Text(Weather.deg(dw.d("tmax")) + (dw.d("rain_mm")?.takeIf { it > 0 }?.let { " · ${Fmt.num(it)}mm" } ?: ""),
                            fontSize = 10.sp, color = AjiriwaColors.TextSecondary, textAlign = TextAlign.Center)
                        Text("~${Fmt.num(d.d("expected_buyers")?.roundToInt()?.toDouble())}" + if (d.s("holiday").isNotBlank()) " · hol" else "",
                            fontSize = 10.sp, color = c, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
