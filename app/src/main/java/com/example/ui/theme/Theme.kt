package com.example.ui.theme

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.components.AppMotion

val LocalGoonyPalette = compositionLocalOf<GoonyThemePalette> { GoonyThemePalette.Dark }
val LocalVaultPalette = LocalGoonyPalette
typealias VaultPalette = GoonyThemePalette
val LocalFloridColors = compositionLocalOf<FloridColors> {
    FloridColorEngine.fromSeed(
        seedColor = Color(0xFFF33333),
        isDark = true
    )
}
val LocalAccentColor = compositionLocalOf {
    FloridColorEngine.fromSeed(Color(0xFFF33333), isDark = true).primary.base
}
val LocalBetaTestPrivacy = compositionLocalOf { false }
val LocalShowHeaderIconCircles = compositionLocalOf { false }

fun Modifier.privacyImageBlur(enabled: Boolean, radius: Dp = 80.dp): Modifier {
    return if (enabled) {
        this.blur(radius = radius, edgeTreatment = BlurredEdgeTreatment.Rectangle)
    } else {
        this
    }
}

fun parseHexColor(hex: String, fallback: Color = Color(0xFFF33333)): Color {
    return try {
        val clean = hex.removePrefix("#")
        val colorInt = clean.toLong(16)
        if (clean.length == 6) {
            Color(0xFF000000 or colorInt)
        } else if (clean.length == 8) {
            Color(colorInt)
        } else {
            fallback
        }
    } catch (_: Exception) {
        fallback
    }
}

@Composable
fun GoonyTheme(
    paletteName: String = "Dark",
    accentColorHex: String = MaterialYouColorPresets.DEFAULT_ID,
    betaTestPrivacy: Boolean = false,
    iconStyle: String = "OUTLINE",
    showHeaderIconCircles: Boolean = false,
    tintStrengthOverride: SurfaceTintStrength? = null,
    dominantColorAccentOverride: Boolean? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    remember(context) {
        ThemeTintPreferences.hydrate(context)
        true
    }
    val persistedTintStrength by ThemeTintPreferences.tintStrength.collectAsState()
    val persistedDominantAccent by ThemeTintPreferences.dominantColorAccentEnabled.collectAsState()
    val effectiveTintStrength = tintStrengthOverride ?: persistedTintStrength
    val effectiveDominantAccent = dominantColorAccentOverride ?: persistedDominantAccent

    val systemIsDark = isSystemInDarkTheme()
    val targetPalette = GoonyThemePalette.fromName(paletteName, systemIsDark = systemIsDark)
    val isLight = targetPalette is GoonyThemePalette.Light
    val isAmoled = targetPalette is GoonyThemePalette.Amoled
    val isDark = !isLight
    val isSystemDynamic = accentColorHex.equals(MaterialYouColorPresets.SYSTEM_DYNAMIC_ID, ignoreCase = true)

    // Match Florid's main.dart pipeline:
    // Resolve the seed from Material You dynamicColor (Android 12+) when enabled,
    // otherwise from the selected Florid preset, then generate full tinted surface & accent roles.
    val resolvedSeed = remember(context, isSystemDynamic, isDark, accentColorHex) {
        if (isSystemDynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val dynamicScheme = if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            dynamicScheme.primary
        } else {
            MaterialYouColorPresets.getAccentPreset(accentColorHex).seedColor
        }
    }

    val resolvedTintStrength = if (isAmoled) SurfaceTintStrength.PURE else effectiveTintStrength
    val floridColors = remember(resolvedSeed, isDark, resolvedTintStrength, effectiveDominantAccent) {
        if (effectiveDominantAccent) {
            FloridColorEngine.fromDominantAccent(
                seedColor = resolvedSeed,
                isDark = isDark
            )
        } else {
            FloridColorEngine.fromSeed(
                seedColor = resolvedSeed,
                isDark = isDark,
                tintStrength = resolvedTintStrength
            )
        }
    }

    // Unified SmoothEaseOut theme color animation spec
    val animSpec = AppMotion.DefaultColorSpec

    // Animate surface/neutral palette tokens
    val animatedBg by animateColorAsState(floridColors.background, animSpec, label = "theme_bg")
    val animatedBgSubtle by animateColorAsState(floridColors.backgroundSubtle, animSpec, label = "theme_bgSubtle")
    val animatedBgMuted by animateColorAsState(floridColors.backgroundMuted, animSpec, label = "theme_bgMuted")
    val animatedBgStrong by animateColorAsState(floridColors.backgroundStrong, animSpec, label = "theme_bgStrong")
    val animatedSurface by animateColorAsState(floridColors.background, animSpec, label = "theme_surface")
    val animatedCardBg by animateColorAsState(floridColors.content1, animSpec, label = "theme_cardBg")
    val animatedContent2 by animateColorAsState(floridColors.content2, animSpec, label = "theme_content2")
    val animatedContent3 by animateColorAsState(floridColors.content3, animSpec, label = "theme_content3")
    val animatedContent4 by animateColorAsState(floridColors.content4, animSpec, label = "theme_content4")
    val animatedTextPrimary by animateColorAsState(floridColors.foreground, animSpec, label = "theme_textPrimary")
    val animatedTextSecondary by animateColorAsState(floridColors.mutedForeground, animSpec, label = "theme_textSecondary")
    val animatedTextMuted by animateColorAsState(floridColors.neutral.getValue(400), animSpec, label = "theme_textMuted")
    val animatedBorder by animateColorAsState(floridColors.border, animSpec, label = "theme_border")
    val animatedBorderStrong by animateColorAsState(floridColors.borderStrong, animSpec, label = "theme_borderStrong")
    val animatedHeaderColor by animateColorAsState(floridColors.headerColor, animSpec, label = "theme_headerColor")
    val animatedDominantTop by animateColorAsState(floridColors.dominantTopBackdrop, animSpec, label = "theme_domTop")
    val animatedDominantMid by animateColorAsState(floridColors.dominantMidBackdrop, animSpec, label = "theme_domMid")
    val animatedDominantBottom by animateColorAsState(floridColors.dominantBottomBackdrop, animSpec, label = "theme_domBottom")
    val animatedDominantPlay by animateColorAsState(floridColors.dominantPlayButton, animSpec, label = "theme_domPlay")
    val animatedOnDominantPlay by animateColorAsState(floridColors.onDominantPlayButton, animSpec, label = "theme_onDomPlay")

    val animatedPalette = remember(
        targetPalette.name,
        animatedBg,
        animatedSurface,
        animatedCardBg,
        animatedTextPrimary,
        animatedTextSecondary,
        animatedTextMuted,
        animatedBorder,
        animatedContent2
    ) {
        GoonyThemePalette.Dynamic(
            name = targetPalette.name,
            bg = animatedBg,
            surface = animatedSurface,
            cardBg = animatedCardBg,
            textPrimary = animatedTextPrimary,
            textSecondary = animatedTextSecondary,
            textMuted = animatedTextMuted,
            border = animatedBorder,
            skeletonBg = animatedContent2,
            dialogBg = animatedCardBg
        )
    }

    // Animate derived Florid/Hornbill accent roles
    val animatedPrimary by animateColorAsState(floridColors.primary.base, animSpec, label = "cs_primary")
    val animatedOnPrimary by animateColorAsState(floridColors.primary.onBase, animSpec, label = "cs_onPrimary")
    val animatedPrimaryContainer by animateColorAsState(floridColors.primary.soft, animSpec, label = "cs_primaryContainer")
    val animatedOnPrimaryContainer by animateColorAsState(floridColors.primary.onSoft, animSpec, label = "cs_onPrimaryContainer")

    val animatedSecondary by animateColorAsState(floridColors.secondary.base, animSpec, label = "cs_secondary")
    val animatedOnSecondary by animateColorAsState(floridColors.secondary.onBase, animSpec, label = "cs_onSecondary")
    val animatedSecondaryContainer by animateColorAsState(floridColors.secondary.soft, animSpec, label = "cs_secondaryContainer")
    val animatedOnSecondaryContainer by animateColorAsState(floridColors.secondary.onSoft, animSpec, label = "cs_onSecondaryContainer")

    val animatedTertiary by animateColorAsState(floridColors.tertiary.base, animSpec, label = "cs_tertiary")
    val animatedOnTertiary by animateColorAsState(floridColors.tertiary.onBase, animSpec, label = "cs_onTertiary")
    val animatedTertiaryContainer by animateColorAsState(floridColors.tertiary.soft, animSpec, label = "cs_tertiaryContainer")
    val animatedOnTertiaryContainer by animateColorAsState(floridColors.tertiary.onSoft, animSpec, label = "cs_onTertiaryContainer")

    val animatedError by animateColorAsState(floridColors.danger.base, animSpec, label = "cs_error")
    val animatedOnError by animateColorAsState(floridColors.danger.onBase, animSpec, label = "cs_onError")
    val animatedErrorContainer by animateColorAsState(floridColors.danger.soft, animSpec, label = "cs_errorContainer")
    val animatedOnErrorContainer by animateColorAsState(floridColors.danger.onSoft, animSpec, label = "cs_onErrorContainer")

    val colorScheme = if (isLight) {
        lightColorScheme(
            primary = animatedPrimary,
            onPrimary = animatedOnPrimary,
            primaryContainer = animatedPrimaryContainer,
            onPrimaryContainer = animatedOnPrimaryContainer,
            secondary = animatedSecondary,
            onSecondary = animatedOnSecondary,
            secondaryContainer = animatedSecondaryContainer,
            onSecondaryContainer = animatedOnSecondaryContainer,
            tertiary = animatedTertiary,
            onTertiary = animatedOnTertiary,
            tertiaryContainer = animatedTertiaryContainer,
            onTertiaryContainer = animatedOnTertiaryContainer,
            background = animatedBg,
            onBackground = animatedTextPrimary,
            surface = animatedSurface,
            onSurface = animatedTextPrimary,
            surfaceVariant = animatedContent2,
            onSurfaceVariant = animatedTextSecondary,
            surfaceContainerLowest = animatedBg,
            surfaceContainerLow = animatedBgSubtle,
            surfaceContainer = animatedCardBg,
            surfaceContainerHigh = animatedContent2,
            surfaceContainerHighest = animatedContent3,
            outline = animatedBorderStrong,
            outlineVariant = animatedBorder,
            error = animatedError,
            onError = animatedOnError,
            errorContainer = animatedErrorContainer,
            onErrorContainer = animatedOnErrorContainer
        )
    } else {
        darkColorScheme(
            primary = animatedPrimary,
            onPrimary = animatedOnPrimary,
            primaryContainer = animatedPrimaryContainer,
            onPrimaryContainer = animatedOnPrimaryContainer,
            secondary = animatedSecondary,
            onSecondary = animatedOnSecondary,
            secondaryContainer = animatedSecondaryContainer,
            onSecondaryContainer = animatedOnSecondaryContainer,
            tertiary = animatedTertiary,
            onTertiary = animatedOnTertiary,
            tertiaryContainer = animatedTertiaryContainer,
            onTertiaryContainer = animatedOnTertiaryContainer,
            background = animatedBg,
            onBackground = animatedTextPrimary,
            surface = animatedSurface,
            onSurface = animatedTextPrimary,
            surfaceVariant = animatedContent2,
            onSurfaceVariant = animatedTextSecondary,
            surfaceContainerLowest = animatedBg,
            surfaceContainerLow = animatedBgSubtle,
            surfaceContainer = animatedCardBg,
            surfaceContainerHigh = animatedContent2,
            surfaceContainerHighest = animatedContent3,
            outline = animatedBorderStrong,
            outlineVariant = animatedBorder,
            error = animatedError,
            onError = animatedOnError,
            errorContainer = animatedErrorContainer,
            onErrorContainer = animatedOnErrorContainer
        )
    }

    val activeAccent = colorScheme.primary
    val resolvedIconStyle = com.example.ui.theme.icons.AppIconStyle.fromName(iconStyle)

    val animatedFloridColors = remember(
        floridColors,
        animatedBg,
        animatedBgSubtle,
        animatedBgMuted,
        animatedBgStrong,
        animatedCardBg,
        animatedContent2,
        animatedContent3,
        animatedContent4,
        animatedTextPrimary,
        animatedTextSecondary,
        animatedBorder,
        animatedBorderStrong,
        animatedHeaderColor,
        animatedDominantTop,
        animatedDominantMid,
        animatedDominantBottom,
        animatedDominantPlay,
        animatedOnDominantPlay,
        animatedPrimary,
        animatedOnPrimary,
        animatedPrimaryContainer,
        animatedOnPrimaryContainer,
        animatedSecondary,
        animatedOnSecondary,
        animatedSecondaryContainer,
        animatedOnSecondaryContainer,
        animatedTertiary,
        animatedOnTertiary,
        animatedTertiaryContainer,
        animatedOnTertiaryContainer,
        animatedError,
        animatedOnError,
        animatedErrorContainer,
        animatedOnErrorContainer
    ) {
        floridColors.copy(
            background = animatedBg,
            backgroundSubtle = animatedBgSubtle,
            backgroundMuted = animatedBgMuted,
            backgroundStrong = animatedBgStrong,
            foreground = animatedTextPrimary,
            content1 = animatedCardBg,
            content2 = animatedContent2,
            content3 = animatedContent3,
            content4 = animatedContent4,
            border = animatedBorder,
            borderStrong = animatedBorderStrong,
            mutedForeground = animatedTextSecondary,
            headerColor = animatedHeaderColor,
            dominantTopBackdrop = animatedDominantTop,
            dominantMidBackdrop = animatedDominantMid,
            dominantBottomBackdrop = animatedDominantBottom,
            dominantPlayButton = animatedDominantPlay,
            onDominantPlayButton = animatedOnDominantPlay,
            primary = floridColors.primary.copy(
                base = animatedPrimary,
                onBase = animatedOnPrimary,
                soft = animatedPrimaryContainer,
                onSoft = animatedOnPrimaryContainer
            ),
            secondary = floridColors.secondary.copy(
                base = animatedSecondary,
                onBase = animatedOnSecondary,
                soft = animatedSecondaryContainer,
                onSoft = animatedOnSecondaryContainer
            ),
            tertiary = floridColors.tertiary.copy(
                base = animatedTertiary,
                onBase = animatedOnTertiary,
                soft = animatedTertiaryContainer,
                onSoft = animatedOnTertiaryContainer
            ),
            danger = floridColors.danger.copy(
                base = animatedError,
                onBase = animatedOnError,
                soft = animatedErrorContainer,
                onSoft = animatedOnErrorContainer
            )
        )
    }

    CompositionLocalProvider(
        LocalGoonyPalette provides animatedPalette,
        LocalFloridColors provides animatedFloridColors,
        LocalAccentColor provides activeAccent,
        LocalBetaTestPrivacy provides betaTestPrivacy,
        LocalShowHeaderIconCircles provides showHeaderIconCircles,
        com.example.ui.theme.icons.LocalAppIconStyle provides resolvedIconStyle
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}

// Backward-compatible alias for existing components
@Composable
fun GVJVaultTheme(
    paletteName: String = "Dark",
    accentColorHex: String = MaterialYouColorPresets.DEFAULT_ID,
    betaTestPrivacy: Boolean = false,
    iconStyle: String = "OUTLINE",
    showHeaderIconCircles: Boolean = false,
    content: @Composable () -> Unit
) = GoonyTheme(
    paletteName = paletteName,
    accentColorHex = accentColorHex,
    betaTestPrivacy = betaTestPrivacy,
    iconStyle = iconStyle,
    showHeaderIconCircles = showHeaderIconCircles,
    content = content
)

object GoonyScrims {
    val Overlay = Color.Black.copy(alpha = 0.65f)
    val Privacy = Color.Black.copy(alpha = 0.75f)
}

val VaultScrims = GoonyScrims

/**
 * Exact Scene Details-style vertical Dominant Color gradient brush derived from the
 * active Colour accent palette.
 */
fun FloridColors.dominantBackdropBrush(): Brush =
    Brush.verticalGradient(
        0.0f to dominantTopBackdrop,
        0.42f to dominantMidBackdrop,
        1.0f to dominantBottomBackdrop
    )

/**
 * Applies the active screen backdrop: the full-screen Dominant Color Accent
 * vertical gradient when enabled, or the flat [fallback] color otherwise.
 */
@Composable
fun Modifier.appScreenBackground(fallback: Color): Modifier {
    val florid = LocalFloridColors.current
    return if (florid.isDominantAccent) {
        val brush = remember(
            florid.dominantTopBackdrop,
            florid.dominantMidBackdrop,
            florid.dominantBottomBackdrop
        ) {
            florid.dominantBackdropBrush()
        }
        this.background(brush)
    } else {
        this.background(fallback)
    }
}

/**
 * Applies the active top bar header color: [FloridColors.headerColor] when
 * Dominant Color Accent is enabled, or [fallback] otherwise.
 */
@Composable
fun Modifier.appHeaderBackground(fallback: Color): Modifier {
    val florid = LocalFloridColors.current
    return this.background(if (florid.isDominantAccent) florid.headerColor else fallback)
}

/**
 * Returns [Color.Transparent] when Dominant Color Accent is enabled so a
 * [androidx.compose.material3.Scaffold] lets [appScreenBackground] shine through.
 */
@Composable
fun appScaffoldContainerColor(fallback: Color): Color =
    if (LocalFloridColors.current.isDominantAccent) Color.Transparent else fallback

/**
 * Leaves inner wrappers transparent while Dominant Color Accent is enabled so
 * the full-screen gradient drawn on the parent screen flows seamlessly top-to-bottom.
 */
@Composable
fun Modifier.appInnerSurfaceBackground(fallback: Color): Modifier =
    if (LocalFloridColors.current.isDominantAccent) this else this.background(fallback)
