package com.docworkspace.app.ui

import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One palette for both themes. Every value is chosen for a specific job:
 * canvas and surface separate without heavy shadows, ink drives primary
 * actions, amber is the brand highlight and the attention colour, and the
 * semantic tones keep their own hue so status never relies on colour alone.
 */
@Immutable
data class DocPalette(
    val background: Color,
    val elevated: Color,
    val subtle: Color,
    val inset: Color,
    val foreground: Color,
    val muted: Color,
    val faint: Color,
    val border: Color,
    val borderStrong: Color,
    val ink: Color,
    val onInk: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val amber: Color,
    val amberSoft: Color,
    val danger: Color,
    val dangerSoft: Color,
    val warning: Color,
    val warningSoft: Color,
    val success: Color,
    val successSoft: Color,
    val info: Color,
    val infoSoft: Color,
) {
    val isDark: Boolean get() = background.luminance() < 0.35f
}

private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue

private val LightPalette = DocPalette(
    // A cool paper canvas; cards are pure white so they read as physical sheets
    // without needing heavy shadow. Hairlines stay a full step lighter than the
    // fill so grouping comes from space, not from drawn boxes.
    background = Color(0xFFF7F8FA),
    elevated = Color(0xFFFFFFFF),
    subtle = Color(0xFFF2F4F8),
    inset = Color(0xFFEDF0F5),
    foreground = Color(0xFF0B1220),
    muted = Color(0xFF56606F),
    // 12.5sp metadata must clear 4.5:1 on paper and on a raised card.
    faint = Color(0xFF69727F),
    border = Color(0xFFE8EBF1),
    borderStrong = Color(0xFFD4DAE4),
    ink = Color(0xFF0C1424),
    onInk = Color(0xFFFFFFFF),
    accent = Color(0xFF1E44A8),
    accentSoft = Color(0xFFECF0FB),
    onAccent = Color(0xFFFFFFFF),
    amber = Color(0xFFB06A12),
    amberSoft = Color(0xFFFCF0DE),
    danger = Color(0xFFC0362B),
    dangerSoft = Color(0xFFFCECEA),
    warning = Color(0xFF9A5B08),
    warningSoft = Color(0xFFFBF1DF),
    success = Color(0xFF0C6B4C),
    successSoft = Color(0xFFE7F5EF),
    info = Color(0xFF1B5199),
    infoSoft = Color(0xFFEAF2FC),
)

private val DarkPalette = DocPalette(
    // Ink-black canvas, not navy-black: raised surfaces lift by lightness, so
    // the page can go almost to black without the cards looking washed out.
    background = Color(0xFF0A0D14),
    elevated = Color(0xFF141823),
    subtle = Color(0xFF1B202C),
    inset = Color(0xFF070A10),
    foreground = Color(0xFFF1F4F9),
    muted = Color(0xFFA6B0C0),
    faint = Color(0xFF97A2B4),
    border = Color(0xFF242A37),
    borderStrong = Color(0xFF343C4D),
    ink = Color(0xFFEDF2FA),
    onInk = Color(0xFF0A0E16),
    accent = Color(0xFF9FB8FF),
    accentSoft = Color(0xFF1C2540),
    onAccent = Color(0xFF0A0E16),
    amber = Color(0xFFF2BC77),
    amberSoft = Color(0xFF2C2418),
    danger = Color(0xFFF6968D),
    dangerSoft = Color(0xFF2F1B1A),
    warning = Color(0xFFF0C684),
    warningSoft = Color(0xFF2B2418),
    success = Color(0xFF82DFB7),
    successSoft = Color(0xFF152B24),
    info = Color(0xFFA2C7F6),
    infoSoft = Color(0xFF16253A),
)

private val LocalPalette = staticCompositionLocalOf { LightPalette }
private val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * Reads the current palette inside composition. Existing call sites keep using
 * `DocColors.Foreground` and automatically follow the active theme.
 */
object DocColors {
    val Background: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.background
    val Elevated: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.elevated
    val Subtle: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.subtle
    val Inset: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.inset
    val Foreground: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.foreground
    val Muted: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.muted
    val Faint: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.faint
    val Border: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.border
    val BorderStrong: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.borderStrong
    val Ink: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ink
    val OnInk: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.onInk
    val Accent: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.accent
    val AccentSoft: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.accentSoft
    val OnAccent: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.onAccent
    val Amber: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.amber
    val AmberSoft: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.amberSoft
    val Danger: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.danger
    val DangerSoft: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.dangerSoft
    val Warning: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.warning
    val WarningSoft: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.warningSoft
    val Success: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.success
    val SuccessSoft: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.successSoft
    val Info: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.info
    val InfoSoft: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.infoSoft

    @Composable
    @ReadOnlyComposable
    fun palette(): DocPalette = LocalPalette.current
}

/** True when the system asks for no motion. Drives every transition in the app. */
object DocMotionSettings {
    val reduceMotion: Boolean @Composable @ReadOnlyComposable get() = LocalReduceMotion.current
}

/** Shared motion values: short, physical, and identical across every surface. */
object DocMotion {
    const val FAST = 120
    const val MEDIUM = 200
    const val SLOW = 280
    const val PAGE = 260

    /** Enter/settle curve, matching the Windows `--motion-ease` intent. */
    val EASE = FastOutSlowInEasing

    /**
     * Press release. A spring, not a tween: a finger lifting off a surface has
     * mass, and the settle is what makes a press feel physical instead of
     * merely coloured. Damping is high enough that it never bounces twice.
     */
    val PRESS_SPRING = spring<Float>(dampingRatio = 0.72f, stiffness = 900f)

    @Composable
    fun duration(base: Int): Int = if (DocMotionSettings.reduceMotion) 0 else base
}

/**
 * The spacing scale, on the same 2px base as the Windows custom properties.
 * Screens use a step, never a one-off dp value.
 */
object DocSpacing {
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 6.dp
    val md = 8.dp
    val lg = 12.dp
    val xl = 16.dp
    val xxl = 20.dp
    val xxxl = 24.dp
    val section = 32.dp
    val huge = 44.dp
}

object DocRadii {
    val xs = 6.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 26.dp
    val pill = 999.dp
}

object DocSizes {
    val touch = 48.dp
    val iconSm = 14.dp
    val icon = 20.dp
    val iconLg = 22.dp
    val row = 56.dp
    val brandMark = 38.dp
    val rail = 92.dp
    val primaryButton = 50.dp
}

object DocElevation {
    /** Hairline card: the browser and list groups. */
    val card = 4.dp
    /** Floating panel: the tab bar, the share-sync sheet cards. */
    val float = 14.dp
    /** Sheet and modal layer. */
    val sheet = 28.dp
}

/**
 * Optical detail shared by every style: Android's default font padding adds
 * uneven space above capitals, which makes a heading feel mis-aligned with the
 * card edge it sits on. Trimming it is what gives the type a designed look
 * rather than a compiled one.
 */
private val TrimPadding = PlatformTextStyle(includeFontPadding = false)

private fun docStyle(
    weight: FontWeight,
    size: Float,
    lineHeight: Float,
    tracking: Float = 0f,
) = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    letterSpacing = tracking.sp,
    platformStyle = TrimPadding,
)

private val DocTypography = Typography(
    // Three display steps: the greeting on Home, a sheet title, and a large
    // number (files to download, storage used). Tracking tightens as size grows
    // so big type holds together instead of drifting apart.
    displayLarge = docStyle(FontWeight.SemiBold, 34f, 40f, -1.1f),
    displayMedium = docStyle(FontWeight.SemiBold, 29f, 35f, -0.9f),
    displaySmall = docStyle(FontWeight.SemiBold, 25f, 31f, -0.6f),
    headlineLarge = docStyle(FontWeight.SemiBold, 23f, 29f, -0.5f),
    headlineMedium = docStyle(FontWeight.SemiBold, 21f, 27f, -0.4f),
    headlineSmall = docStyle(FontWeight.SemiBold, 19f, 25f, -0.3f),
    titleLarge = docStyle(FontWeight.SemiBold, 17f, 23f, -0.15f),
    titleMedium = docStyle(FontWeight.Medium, 15f, 21f, -0.05f),
    titleSmall = docStyle(FontWeight.SemiBold, 14f, 19f, -0.05f),
    bodyLarge = docStyle(FontWeight.Normal, 15f, 23f),
    bodyMedium = docStyle(FontWeight.Normal, 13.5f, 20f),
    bodySmall = docStyle(FontWeight.Normal, 12.5f, 18f),
    labelLarge = docStyle(FontWeight.SemiBold, 14f, 18f),
    labelMedium = docStyle(FontWeight.Medium, 12f, 16f, 0.1f),
    labelSmall = docStyle(FontWeight.Medium, 11f, 15f, 0.2f),
)

private fun scheme(p: DocPalette) = lightColorScheme(
    primary = p.ink,
    onPrimary = p.onInk,
    primaryContainer = p.accentSoft,
    onPrimaryContainer = p.foreground,
    secondary = p.muted,
    onSecondary = p.elevated,
    tertiary = p.amber,
    background = p.background,
    onBackground = p.foreground,
    surface = p.elevated,
    onSurface = p.foreground,
    surfaceVariant = p.subtle,
    onSurfaceVariant = p.muted,
    outline = p.borderStrong,
    outlineVariant = p.border,
    error = p.danger,
    onError = Color.White,
)

private fun darkScheme(p: DocPalette) = darkColorScheme(
    primary = p.ink,
    onPrimary = p.onInk,
    primaryContainer = p.accentSoft,
    onPrimaryContainer = p.foreground,
    secondary = p.muted,
    onSecondary = p.elevated,
    tertiary = p.amber,
    background = p.background,
    onBackground = p.foreground,
    surface = p.elevated,
    onSurface = p.foreground,
    surfaceVariant = p.subtle,
    onSurfaceVariant = p.muted,
    outline = p.borderStrong,
    outlineVariant = p.border,
    error = p.danger,
    onError = Color.White,
)

/** Minimum comfortable touch target used by every custom control. */
val TouchTarget = DocSizes.touch

@Composable
fun DocTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    // Respect "Remove animations" in Accessibility settings.
    val animatorScale = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE)
    }.getOrDefault(1f)
    val palette = if (dark) DarkPalette else LightPalette
    CompositionLocalProvider(
        LocalPalette provides palette,
        LocalReduceMotion provides (animatorScale == 0f),
    ) {
        MaterialTheme(
            colorScheme = if (dark) darkScheme(palette) else scheme(palette),
            typography = DocTypography,
            content = content,
        )
    }
}
