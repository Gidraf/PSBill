package com.example.psbill.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Ajiriwa "Tide" design system (2026-12-01).
 *
 * One palette for the whole app, in a light and a dark version. Screens read colours through
 * [AjiriwaColors] (backed by snapshot state, so a theme switch recomposes every screen, also code
 * outside composables) or MaterialTheme.colorScheme. Spacing comes from [Space], corners from [Radius].
 *
 * Deep ocean blue = the brand and every primary action; teal = water / secondary; emerald, amber and
 * red only ever mean good, needs attention and wrong. Numbers use tabular figures ([Num]).
 */
class AjiriwaPalette(
    val dark: Boolean,
    val canvas: Color, val surface: Color, val surfaceAlt: Color, val surfaceHigh: Color, val surfaceHighest: Color,
    val border: Color, val borderVariant: Color,
    val primary: Color, val primaryAccent: Color, val primaryDim: Color, val primaryContainer: Color,
    val onPrimaryContainer: Color, val onPrimary: Color,
    val secondary: Color, val secondaryContainer: Color, val onSecondaryContainer: Color, val tertiary: Color,
    val success: Color, val warning: Color, val danger: Color, val errorContainer: Color, val onErrorContainer: Color,
    val textPrimary: Color, val textSecondary: Color, val textMuted: Color,
)

val DarkPalette = AjiriwaPalette(
    dark = true,
    canvas = Color(0xFF0A1120), surface = Color(0xFF111A2C), surfaceAlt = Color(0xFF162136),
    surfaceHigh = Color(0xFF1C2840), surfaceHighest = Color(0xFF243250),
    border = Color(0xFF26334B), borderVariant = Color(0xFF1C2740),
    primary = Color(0xFF8AB8FF), primaryAccent = Color(0xFF3B82F6), primaryDim = Color(0xFF2563EB),
    primaryContainer = Color(0xFF15305C), onPrimaryContainer = Color(0xFFD7E6FF), onPrimary = Color(0xFF06204A),
    secondary = Color(0xFF5FE3CF), secondaryContainer = Color(0xFF0F3B3A), onSecondaryContainer = Color(0xFFB8F5EA),
    tertiary = Color(0xFFC3B6FD),
    success = Color(0xFF34D399), warning = Color(0xFFFBBF24), danger = Color(0xFFF87171),
    errorContainer = Color(0xFF4A1518), onErrorContainer = Color(0xFFFFDAD6),
    textPrimary = Color(0xFFE7EDF7), textSecondary = Color(0xFFA9B5C8), textMuted = Color(0xFF6E7C93),
)

val LightPalette = AjiriwaPalette(
    dark = false,
    canvas = Color(0xFFF4F6FA), surface = Color(0xFFFFFFFF), surfaceAlt = Color(0xFFF0F3F8),
    surfaceHigh = Color(0xFFE7ECF4), surfaceHighest = Color(0xFFDCE3EE),
    border = Color(0xFFD9E0EA), borderVariant = Color(0xFFE7ECF3),
    primary = Color(0xFF1B5FD0), primaryAccent = Color(0xFF2563EB), primaryDim = Color(0xFF1D4ED8),
    primaryContainer = Color(0xFFDCE8FF), onPrimaryContainer = Color(0xFF0B2A63), onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFF0E8A7C), secondaryContainer = Color(0xFFD3F3ED), onSecondaryContainer = Color(0xFF07413A),
    tertiary = Color(0xFF6A58CF),
    success = Color(0xFF059669), warning = Color(0xFFB45309), danger = Color(0xFFDC2626),
    errorContainer = Color(0xFFFDE3E3), onErrorContainer = Color(0xFF7F1D1D),
    textPrimary = Color(0xFF0E1726), textSecondary = Color(0xFF4A5871), textMuted = Color(0xFF8592A8),
)

/** Colour tokens. Names kept from the first design so every existing screen follows the theme. */
object AjiriwaColors {
    var palette: AjiriwaPalette by mutableStateOf(DarkPalette)
        internal set
    val isDark get() = palette.dark
    val Canvas get() = palette.canvas
    val Surface get() = palette.surface
    val SurfaceAlt get() = palette.surfaceAlt
    val SurfaceHigh get() = palette.surfaceHigh
    val SurfaceHighest get() = palette.surfaceHighest
    val Border get() = palette.border
    val BorderVariant get() = palette.borderVariant
    val Primary get() = palette.primary
    val PrimaryAccent get() = palette.primaryAccent
    val PrimaryDim get() = palette.primaryDim
    val PrimaryContainer get() = palette.primaryContainer
    val OnPrimaryContainer get() = palette.onPrimaryContainer
    val Secondary get() = palette.secondary
    val SecondaryContainer get() = palette.secondaryContainer
    val OnSecondaryContainer get() = palette.onSecondaryContainer
    val Tertiary get() = palette.tertiary
    val Success get() = palette.success
    val Warning get() = palette.warning
    val Danger get() = palette.danger
    val ErrorContainer get() = palette.errorContainer
    val OnErrorContainer get() = palette.onErrorContainer
    val TextPrimary get() = palette.textPrimary
    val TextSecondary get() = palette.textSecondary
    val TextMuted get() = palette.textMuted
    val OnPrimary get() = palette.onPrimary
    /** Chart series, in order: blue, teal, violet, amber, rose. */
    val Series: List<Color> get() = if (palette.dark) listOf(Color(0xFF6EA8FF), Color(0xFF4FD8C4), Color(0xFFB5A4FF), Color(0xFFF7B955), Color(0xFFF28BA8))
        else listOf(Color(0xFF2563EB), Color(0xFF0E9F8E), Color(0xFF7C5CE0), Color(0xFFD97706), Color(0xFFDB2777))
}

/** 4-point spacing scale. */
object Space {
    val xxs = 2.dp; val xs = 4.dp; val sm = 8.dp; val md = 12.dp; val lg = 16.dp; val xl = 20.dp; val xxl = 24.dp; val xxxl = 32.dp
    /** Smallest touch target (Material: 48dp). */
    val touch = 48.dp
}

object Radius {
    val sm = 8.dp; val md = 12.dp; val lg = 16.dp; val xl = 22.dp
}

/** Theme choice, kept on the phone ("system" follows Android). */
object ThemePrefs {
    private const val PREFS = "AjiriwaUi"
    var mode by mutableStateOf("system")
        private set
    fun load(context: Context) {
        mode = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("theme", "system") ?: "system"
    }
    fun set(context: Context, value: String) {
        mode = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("theme", value).apply()
    }
}

private val Sans = FontFamily.SansSerif

/** Tabular figures: amounts and litres line up in lists and do not jump while they count. */
val Num = TextStyle(fontFeatureSettings = "tnum")

private val AppTypography = Typography(
    displayLarge = TextStyle(fontFamily = Sans, fontSize = 44.sp, fontWeight = FontWeight.Bold, lineHeight = 52.sp, letterSpacing = (-0.5).sp),
    displaySmall = TextStyle(fontFamily = Sans, fontSize = 32.sp, fontWeight = FontWeight.Bold, lineHeight = 38.sp, letterSpacing = (-0.4).sp),
    headlineLarge = TextStyle(fontFamily = Sans, fontSize = 28.sp, fontWeight = FontWeight.SemiBold, lineHeight = 36.sp, letterSpacing = (-0.3).sp),
    headlineMedium = TextStyle(fontFamily = Sans, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, lineHeight = 32.sp, letterSpacing = (-0.2).sp),
    headlineSmall = TextStyle(fontFamily = Sans, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp),
    titleLarge = TextStyle(fontFamily = Sans, fontSize = 18.sp, fontWeight = FontWeight.Bold, lineHeight = 24.sp),
    titleMedium = TextStyle(fontFamily = Sans, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = Sans, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = Sans, fontSize = 16.sp, fontWeight = FontWeight.Normal, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = Sans, fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = Sans, fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 16.sp),
    labelLarge = TextStyle(fontFamily = Sans, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = Sans, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = Sans, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, lineHeight = 14.sp, letterSpacing = 0.4.sp),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(Radius.sm), medium = RoundedCornerShape(Radius.md),
    large = RoundedCornerShape(Radius.lg), extraLarge = RoundedCornerShape(Radius.xl),
)

private fun scheme(p: AjiriwaPalette) = if (p.dark) darkColorScheme(
    primary = p.primary, onPrimary = p.onPrimary, primaryContainer = p.primaryContainer, onPrimaryContainer = p.onPrimaryContainer,
    secondary = p.secondary, onSecondary = Color(0xFF00201C), secondaryContainer = p.secondaryContainer, onSecondaryContainer = p.onSecondaryContainer,
    tertiary = p.tertiary, background = p.canvas, onBackground = p.textPrimary, surface = p.surface, onSurface = p.textPrimary,
    surfaceVariant = p.surfaceAlt, onSurfaceVariant = p.textSecondary, surfaceTint = p.primary,
    error = p.danger, errorContainer = p.errorContainer, onErrorContainer = p.onErrorContainer,
    outline = p.border, outlineVariant = p.borderVariant,
) else lightColorScheme(
    primary = p.primary, onPrimary = p.onPrimary, primaryContainer = p.primaryContainer, onPrimaryContainer = p.onPrimaryContainer,
    secondary = p.secondary, onSecondary = Color.White, secondaryContainer = p.secondaryContainer, onSecondaryContainer = p.onSecondaryContainer,
    tertiary = p.tertiary, background = p.canvas, onBackground = p.textPrimary, surface = p.surface, onSurface = p.textPrimary,
    surfaceVariant = p.surfaceAlt, onSurfaceVariant = p.textSecondary, surfaceTint = p.primary,
    error = p.danger, errorContainer = p.errorContainer, onErrorContainer = p.onErrorContainer,
    outline = p.border, outlineVariant = p.borderVariant,
)

val LocalDarkTheme = staticCompositionLocalOf { true }

@Composable
fun AjiriwaTheme(content: @Composable () -> Unit) {
    val dark = when (ThemePrefs.mode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val palette = if (dark) DarkPalette else LightPalette
    // set before any child reads a colour, so the first frame already has the right one
    if (AjiriwaColors.palette !== palette) AjiriwaColors.palette = palette
    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) androidx.compose.runtime.SideEffect {
        (view.context as? android.app.Activity)?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    CompositionLocalProvider(LocalDarkTheme provides dark) {
        MaterialTheme(colorScheme = scheme(palette), typography = AppTypography, shapes = AppShapes, content = content)
    }
}
