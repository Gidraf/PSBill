package com.example.psbill.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.psbill.core.Resource
import com.example.psbill.ui.theme.AjiriwaColors
import com.example.psbill.ui.theme.Num
import com.example.psbill.ui.theme.Radius
import com.example.psbill.ui.theme.Space
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/*
 * Ajiriwa component kit (design system, 2026-12-01). Every new screen is built only from these, so the
 * app looks like one product: cards, KPI tiles, list rows, chips, banners, charts, gauges, skeletons,
 * error / empty / offline states and pull to refresh.
 */

// ── formatting ──────────────────────────────────────────────────────────────

object Fmt {
    private val EAT = TimeZone.getTimeZone("Africa/Nairobi")
    fun kes(v: Double?): String = if (v == null) "—" else "KES " + "%,.0f".format(Locale.US, v)
    fun kesShort(v: Double?): String = when {
        v == null -> "—"
        kotlin.math.abs(v) >= 1_000_000 -> "KES " + "%.1fM".format(Locale.US, v / 1_000_000)
        kotlin.math.abs(v) >= 10_000 -> "KES " + "%.1fk".format(Locale.US, v / 1000)
        else -> kes(v)
    }
    fun num(v: Double?, decimals: Int = 0): String = if (v == null) "—" else "%,.${decimals}f".format(Locale.US, v)
    fun litres(v: Double?, unit: String = "L"): String =
        if (v == null) "—" else "%,.${if (kotlin.math.abs(v) < 10 && v % 1 != 0.0) 1 else 0}f".format(Locale.US, v) + " $unit"
    fun pct(v: Double?): String = if (v == null) "—" else "%.0f%%".format(Locale.US, v)

    private fun parse(iso: String?): java.util.Date? {
        if (iso.isNullOrBlank() || iso == "null") return null
        val s = iso.trim()
        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ss.SSSSSSXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSSSS", "yyyy-MM-dd'T'HH:mm:ss.SSS", "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd")
        for (p in patterns) {
            val f = SimpleDateFormat(p, Locale.US)
            // naive server times are UTC, plain dates are Nairobi days
            f.timeZone = if (p == "yyyy-MM-dd") EAT else TimeZone.getTimeZone("UTC")
            f.isLenient = false
            runCatching { return f.parse(s) }
        }
        return null
    }

    private fun out(p: String, d: java.util.Date) = SimpleDateFormat(p, Locale.ENGLISH).apply { timeZone = EAT }.format(d)
    fun clock(iso: String?): String = parse(iso)?.let { out("HH:mm", it) } ?: "—"
    fun day(iso: String?): String = parse(iso)?.let { out("EEE d MMM", it) } ?: (iso ?: "—")
    fun dayShort(iso: String?): String = parse(iso)?.let { out("EEE", it) } ?: (iso ?: "")
    fun dateTime(iso: String?): String = parse(iso)?.let { out("d MMM, HH:mm", it) } ?: "—"
    fun ago(iso: String?): String {
        val d = parse(iso) ?: return "—"
        val mins = (System.currentTimeMillis() - d.time) / 60_000
        return when {
            mins < 1 -> "just now"
            mins < 60 -> "${mins} min ago"
            mins < 60 * 24 -> "${mins / 60} h ago"
            mins < 60 * 24 * 7 -> "${mins / 1440} d ago"
            else -> out("d MMM", d)
        }
    }
    fun agoMillis(ms: Long): String = ago(SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms)))
    fun today(): String = out("yyyy-MM-dd", java.util.Date())
    /** The Nairobi day of a server time ("2026-12-31T22:30:00" UTC -> "2027-01-01"); null when it is not a time. */
    fun dayIso(iso: String?): String? = parse(iso)?.let { out("yyyy-MM-dd", it) }
    fun millis(iso: String?): Long? = parse(iso)?.time
    fun shiftDay(iso: String, days: Int): String {
        val d = parse(iso) ?: return iso
        return out("yyyy-MM-dd", java.util.Date(d.time + days * 86_400_000L))
    }
}

// ── surfaces ────────────────────────────────────────────────────────────────

/** The one card: surface, hairline border, 16dp corners, optional tap with ripple. */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    padding: Dp = Space.lg,
    container: Color = AjiriwaColors.Surface,
    border: Color = AjiriwaColors.Border,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(Radius.lg)
    val inner: @Composable () -> Unit = { Column(Modifier.padding(padding).animateContentSize(), content = content) }
    if (onClick != null) Surface(onClick = onClick, modifier = modifier.fillMaxWidth(), shape = shape, color = container,
        border = BorderStroke(1.dp, border), content = inner)
    else Surface(modifier = modifier.fillMaxWidth(), shape = shape, color = container, border = BorderStroke(1.dp, border), content = inner)
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, subtitle: String? = null, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = Space.sm, bottom = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
        }
        if (action != null && onAction != null) TextButton(onClick = onAction) { Text(action) }
    }
}

/** A KPI tile: label, big tabular value, a hint, optional icon / accent / tap. */
@Composable
fun KpiCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    icon: ImageVector? = null,
    accent: Color = AjiriwaColors.Primary,
    hintColor: Color = AjiriwaColors.TextSecondary,
    onClick: (() -> Unit)? = null,
) {
    AppCard(modifier, onClick = onClick, padding = Space.md + Space.xxs) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Box(Modifier.size(28.dp).clip(RoundedCornerShape(Radius.sm)).background(accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = accent, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(Space.sm))
            }
            Text(label, style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(Space.sm))
        Text(value, style = MaterialTheme.typography.headlineSmall.merge(Num), fontWeight = FontWeight.Bold, color = AjiriwaColors.TextPrimary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = hintColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Two KPI tiles side by side (the grid unit on a phone). */
@Composable
fun KpiRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Space.md), content = content)
}

@Composable
fun Avatar(name: String, modifier: Modifier = Modifier, size: Dp = 40.dp, color: Color = AjiriwaColors.Primary) {
    val initials = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() && it.first().isLetterOrDigit() }.take(2)
        .joinToString("") { it.first().uppercase() }.ifEmpty { "?" }
    Box(modifier.size(size).clip(CircleShape).background(color.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        Text(initials, color = color, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.36f).sp)
    }
}

/** A list row: leading slot, title, up to two lines, trailing slot; at least 56dp tall. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    meta: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    chevron: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = Space.lg, vertical = Space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) { leading(); Spacer(Modifier.width(Space.md)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (meta != null) Text(meta, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) { Spacer(Modifier.width(Space.sm)); trailing() }
        if (chevron) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = AjiriwaColors.TextMuted)
    }
}

@Composable
fun RowDivider(inset: Dp = Space.lg) = HorizontalDivider(Modifier.padding(start = inset), color = AjiriwaColors.BorderVariant)

/** A small coloured label ("Paid", "Overdue"). */
@Composable
fun Tag(text: String, color: Color = AjiriwaColors.Primary, modifier: Modifier = Modifier) {
    Text(text, modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp),
        color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1)
}

/** Label + value on one line (detail sheets). */
@Composable
fun KeyValue(label: String, value: String, valueColor: Color = AjiriwaColors.TextPrimary, strong: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextSecondary)
        Spacer(Modifier.width(Space.md))
        Text(value, style = MaterialTheme.typography.bodyMedium.merge(Num), color = valueColor, textAlign = TextAlign.End,
            fontWeight = if (strong) FontWeight.Bold else FontWeight.Medium)
    }
}

enum class Tone { Info, Good, Warn, Bad }

fun toneColor(t: Tone): Color = when (t) {
    Tone.Info -> AjiriwaColors.Primary; Tone.Good -> AjiriwaColors.Success; Tone.Warn -> AjiriwaColors.Warning; Tone.Bad -> AjiriwaColors.Danger
}

/** A coloured notice with an optional action. */
@Composable
fun Banner(title: String, message: String? = null, tone: Tone = Tone.Info, action: String? = null, onAction: (() -> Unit)? = null) {
    val c = toneColor(tone)
    Surface(shape = RoundedCornerShape(Radius.md), color = c.copy(alpha = 0.10f), border = BorderStroke(1.dp, c.copy(alpha = 0.30f)), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(Space.md), verticalAlignment = Alignment.CenterVertically) {
            Icon(when (tone) { Tone.Bad -> Icons.Filled.ErrorOutline; Tone.Warn -> Icons.Filled.WarningAmber; else -> Icons.Filled.Info }, null, tint = c, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(Space.md))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = AjiriwaColors.TextPrimary)
                if (!message.isNullOrBlank()) Text(message, style = MaterialTheme.typography.bodySmall, color = AjiriwaColors.TextSecondary)
            }
            if (action != null && onAction != null) TextButton(onClick = onAction) { Text(action, color = c) }
        }
    }
}

/** Horizontal chips (tabs inside a screen). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChipTabs(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.lg, vertical = Space.sm),
        horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        options.forEach { (key, label) ->
            FilterChip(
                selected = key == selected, onClick = { onSelect(key) }, label = { Text(label) },
                shape = RoundedCornerShape(50),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = AjiriwaColors.Surface, labelColor = AjiriwaColors.TextSecondary,
                    selectedContainerColor = AjiriwaColors.PrimaryContainer, selectedLabelColor = AjiriwaColors.OnPrimaryContainer,
                ),
                border = FilterChipDefaults.filterChipBorder(enabled = true, selected = key == selected,
                    borderColor = AjiriwaColors.Border, selectedBorderColor = AjiriwaColors.PrimaryContainer),
                modifier = Modifier.heightIn(min = 40.dp),
            )
        }
    }
}

// ── states ──────────────────────────────────────────────────────────────────

@Composable
fun shimmerBrush(): Brush {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(0f, 1000f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "x")
    val base = AjiriwaColors.SurfaceHigh
    return Brush.linearGradient(listOf(base, AjiriwaColors.SurfaceHighest, base), start = Offset(x - 300f, 0f), end = Offset(x, 0f))
}

@Composable
fun SkeletonBox(modifier: Modifier = Modifier, height: Dp = 16.dp) {
    Box(modifier.height(height).clip(RoundedCornerShape(Radius.sm)).background(shimmerBrush()))
}

/** Placeholder for a loading screen: KPI tiles and list rows in the screen's shape. */
@Composable
fun SkeletonScreen(kpis: Int = 4, rows: Int = 5) {
    Column(Modifier.fillMaxWidth().padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        (0 until kpis / 2).forEach { _ ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                SkeletonBox(Modifier.weight(1f), 92.dp); SkeletonBox(Modifier.weight(1f), 92.dp)
            }
        }
        SkeletonBox(Modifier.fillMaxWidth(0.4f), 18.dp)
        repeat(rows) { SkeletonBox(Modifier.fillMaxWidth(), 56.dp) }
    }
}

@Composable
fun ErrorState(message: String, onRetry: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(Space.xxxl), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Filled.CloudOff, null, tint = AjiriwaColors.TextMuted, modifier = Modifier.size(44.dp))
        Spacer(Modifier.height(Space.md))
        Text("Could not load", style = MaterialTheme.typography.titleMedium, color = AjiriwaColors.TextPrimary)
        Spacer(Modifier.height(Space.xs))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = AjiriwaColors.TextSecondary, textAlign = TextAlign.Center)
        if (onRetry != null) {
            Spacer(Modifier.height(Space.lg))
            FilledTonalButton(onClick = onRetry, modifier = Modifier.heightIn(min = Space.touch)) { Text("Try again") }
        }
    }
}

@Composable
fun EmptyNote(title: String, message: String? = null, icon: ImageVector = Icons.Filled.Info) =
    EmptyState(icon = icon, title = title, message = message ?: "")

/** "Offline – showing what we had at 10:42" over cached data. */
@Composable
fun OfflineNote(res: Resource) {
    if (res.cachedAt != null && res.error != null) {
        Banner("Offline – showing what we had ${Fmt.agoMillis(res.cachedAt)}", res.error, Tone.Warn, "Retry", res.reload)
    } else if (res.error != null && res.data != null) {
        Banner("Could not refresh", res.error, Tone.Warn, "Retry", res.reload)
    }
}

/**
 * A screen body for one [Resource]: skeleton on the first load, error with retry, otherwise a lazy list
 * with pull to refresh and the offline note on top.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResourceList(
    res: Resource,
    modifier: Modifier = Modifier,
    skeleton: @Composable () -> Unit = { SkeletonScreen() },
    contentPadding: PaddingValues = PaddingValues(start = Space.lg, end = Space.lg, top = Space.md, bottom = Space.xxxl),
    spacing: Dp = Space.md,
    content: LazyListScope.(JSONObject) -> Unit,
) {
    when {
        res.data == null && res.loading -> skeleton()
        res.data == null -> ErrorState(res.error ?: "Nothing to show", res.reload)
        else -> RefreshBox(res.refreshing, res.reload, modifier) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(spacing)) {
                if (res.error != null) item(key = "__offline") { OfflineNote(res) }
                content(res.data)
            }
        }
    }
}

/** Pull to refresh around any scrolling content. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefreshBox(refreshing: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier.fillMaxSize()) { content() }
}

// ── gauges + charts ─────────────────────────────────────────────────────────

/** A rounded progress line; [fraction] 0..1. */
@Composable
fun ProgressLine(fraction: Float, color: Color = AjiriwaColors.Primary, modifier: Modifier = Modifier, height: Dp = 8.dp) {
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(700), label = "progress")
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50)).background(AjiriwaColors.SurfaceHigh)) {
        Box(Modifier.fillMaxWidth(f).fillMaxHeight().clip(RoundedCornerShape(50)).background(color))
    }
}

/** A tank seen from the side: the water level fills it, with the % on top. */
@Composable
fun TankGauge(fraction: Float?, label: String, value: String, low: Boolean = false, modifier: Modifier = Modifier,
              negative: Boolean = false) {
    // negative = the books show less than nothing (owner 2026-12-07: "show the minus value on the tank"): the tank is
    // drawn red with "Below 0", so it is never mistaken for an empty tank
    val color = if (negative) AjiriwaColors.Danger else if (low) AjiriwaColors.Warning else AjiriwaColors.Secondary
    val f by animateFloatAsState((fraction ?: 0f).coerceIn(0f, 1f), tween(900), label = "tank")
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.width(64.dp).height(96.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                val r = CornerRadius(14.dp.toPx())
                drawRoundRect(if (negative) AjiriwaColors.Danger.copy(alpha = 0.15f) else AjiriwaColors.SurfaceHigh, cornerRadius = r)
                val h = if (negative) 0f else size.height * f
                if (h > 0) {
                    val top = size.height - h
                    drawRoundRect(Brush.verticalGradient(listOf(color.copy(alpha = 0.65f), color), startY = top, endY = size.height),
                        topLeft = Offset(0f, top), size = Size(size.width, h), cornerRadius = r)
                }
                drawRoundRect(if (negative) AjiriwaColors.Danger else AjiriwaColors.Border, cornerRadius = r,
                    style = Stroke((if (negative) 2 else 1).dp.toPx()))
            }
            Text(if (negative) "Below 0" else if (fraction == null) "—" else if (fraction > 1.5f) "Over" else "${(fraction * 100).toInt()}%",
                Modifier.align(Alignment.Center),
                style = MaterialTheme.typography.titleSmall.merge(Num),
                color = if (negative) AjiriwaColors.Danger else AjiriwaColors.TextPrimary, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(Space.xs))
        Text(label, style = MaterialTheme.typography.labelMedium, color = AjiriwaColors.TextSecondary, maxLines = 1)
        Text(value, style = MaterialTheme.typography.bodySmall.merge(Num),
            color = if (negative) AjiriwaColors.Danger else AjiriwaColors.TextPrimary,
            fontWeight = if (negative) FontWeight.Bold else null, maxLines = 1)
    }
}

/** A ring with a % inside. */
@Composable
fun Ring(fraction: Float?, modifier: Modifier = Modifier, size: Dp = 64.dp, color: Color = AjiriwaColors.Primary, center: String? = null) {
    val f by animateFloatAsState((fraction ?: 0f).coerceIn(0f, 1f), tween(900), label = "ring")
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 7.dp.toPx()
            drawArc(AjiriwaColors.SurfaceHigh, 0f, 360f, false, topLeft = Offset(w / 2, w / 2), size = Size(this.size.width - w, this.size.height - w), style = Stroke(w))
            drawArc(color, -90f, 360f * f, false, topLeft = Offset(w / 2, w / 2), size = Size(this.size.width - w, this.size.height - w), style = Stroke(w, cap = StrokeCap.Round))
        }
        Text(center ?: (if (fraction == null) "—" else "${(fraction * 100).toInt()}%"), style = MaterialTheme.typography.labelLarge.merge(Num),
            color = AjiriwaColors.TextPrimary)
    }
}

data class ChartPoint(val label: String, val value: Double, val second: Double? = null)

/**
 * Bars per day (value) with an optional dashed-line second series (e.g. forecast). Labels under every
 * bar when they fit, the top value on the left.
 */
@Composable
fun BarChart(points: List<ChartPoint>, modifier: Modifier = Modifier, height: Dp = 160.dp,
             color: Color = AjiriwaColors.Series[0], secondColor: Color = AjiriwaColors.Series[3], format: (Double) -> String = { Fmt.num(it) }) {
    if (points.isEmpty()) { Text("No data yet", color = AjiriwaColors.TextMuted, style = MaterialTheme.typography.bodySmall); return }
    val max = (points.maxOf { maxOf(it.value, it.second ?: 0.0) }).takeIf { it > 0 } ?: 1.0
    val grow by animateFloatAsState(1f, tween(800), label = "bars")
    val labelEvery = ((points.size + 7) / 8).coerceAtLeast(1)
    Column(modifier) {
        Text(format(max), style = MaterialTheme.typography.labelSmall.merge(Num), color = AjiriwaColors.TextMuted)
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val n = points.size
            val slot = size.width / n
            val bw = (slot * 0.62f).coerceAtMost(28.dp.toPx())
            for (g in 1..3) {
                val y = size.height * g / 4f
                drawLine(AjiriwaColors.BorderVariant, Offset(0f, y), Offset(size.width, y), 1f)
            }
            points.forEachIndexed { i, p ->
                val h = (p.value / max * size.height * grow).toFloat()
                val x = i * slot + (slot - bw) / 2
                drawRoundRect(color, topLeft = Offset(x, size.height - h), size = Size(bw, h), cornerRadius = CornerRadius(4.dp.toPx()))
            }
            val seconds = points.mapIndexedNotNull { i, p -> p.second?.let { i to it } }
            if (seconds.size > 1) {
                val path = Path()
                seconds.forEachIndexed { k, (i, v) ->
                    val x = i * slot + slot / 2; val y = (size.height - v / max * size.height).toFloat()
                    if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, secondColor, style = Stroke(2.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f))))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            points.forEachIndexed { i, p ->
                Text(if (i % labelEvery == 0) p.label else "", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                    color = AjiriwaColors.TextMuted, textAlign = TextAlign.Center, maxLines = 1)
            }
        }
    }
}

/** A line with a soft fill (trends: % over nights). */
@Composable
fun LineChart(points: List<ChartPoint>, modifier: Modifier = Modifier, height: Dp = 140.dp, color: Color = AjiriwaColors.Series[1],
              maxValue: Double? = null, target: Double? = null, format: (Double) -> String = { Fmt.num(it) }) {
    if (points.size < 2) { Text("Not enough days yet", color = AjiriwaColors.TextMuted, style = MaterialTheme.typography.bodySmall); return }
    val max = maxValue ?: (points.maxOf { it.value }.takeIf { it > 0 } ?: 1.0)
    Column(modifier) {
        Text(format(max), style = MaterialTheme.typography.labelSmall.merge(Num), color = AjiriwaColors.TextMuted)
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val stepX = size.width / (points.size - 1)
            fun y(v: Double) = (size.height - (v / max).coerceIn(0.0, 1.0) * size.height).toFloat()
            if (target != null) drawLine(AjiriwaColors.Warning.copy(alpha = 0.7f), Offset(0f, y(target)), Offset(size.width, y(target)), 2f,
                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
            val line = Path(); val fill = Path()
            points.forEachIndexed { i, p ->
                val x = i * stepX; val yy = y(p.value)
                if (i == 0) { line.moveTo(x, yy); fill.moveTo(x, size.height); fill.lineTo(x, yy) } else { line.lineTo(x, yy); fill.lineTo(x, yy) }
            }
            fill.lineTo(size.width, size.height); fill.close()
            drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.28f), Color.Transparent)))
            drawPath(line, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
            drawCircle(color, 4.dp.toPx(), Offset((points.size - 1) * stepX, y(points.last().value)))
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(points.first().label, style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
            Text(points.last().label, style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextMuted)
        }
    }
}

/** A legend dot + label. */
@Composable
fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = AjiriwaColors.TextSecondary)
    }
}

/** Big primary action, full width, 52dp tall. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, icon: ImageVector? = null) {
    Button(onClick = onClick, enabled = enabled && !busy, modifier = modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(Radius.md),
        colors = ButtonDefaults.buttonColors(containerColor = AjiriwaColors.PrimaryAccent, contentColor = Color.White)) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
        else {
            if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(Space.sm)) }
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}
