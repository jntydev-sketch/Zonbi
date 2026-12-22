package com.example.ui.theme

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Controls how strongly the selected accent seed tints backgrounds, cards,
 * and neutral text across Dark and Light modes.
 */
enum class SurfaceTintStrength(
    val id: String,
    val label: String,
    val darkScale: Float,
    val lightScale: Float,
    val pureBase: Boolean
) {
    PURE(
        id = "pure",
        label = "Pure",
        darkScale = 0f,
        lightScale = 0f,
        pureBase = true
    ),
    SUBTLE(
        id = "subtle",
        label = "Subtle",
        darkScale = 0.60f,
        lightScale = 0.55f,
        pureBase = false
    ),
    BALANCED(
        id = "balanced",
        label = "Balanced",
        darkScale = 1.0f,
        lightScale = 1.0f,
        pureBase = false
    ),
    RICH(
        id = "rich",
        label = "Rich",
        darkScale = 1.45f,
        lightScale = 1.35f,
        pureBase = false
    );

    companion object {
        val DEFAULT: SurfaceTintStrength = BALANCED

        fun fromId(id: String?): SurfaceTintStrength {
            val clean = id?.trim().orEmpty()
            return entries.firstOrNull { it.id.equals(clean, ignoreCase = true) } ?: DEFAULT
        }
    }
}

/**
 * Lightweight, zero-migration preference holder synced with `startup_prefs_v1`
 * so the tint strength is available synchronously on Frame 0 and reacts immediately
 * across the entire app without a database schema bump.
 */
object ThemeTintPreferences {
    private const val PREFS_NAME = "startup_prefs_v1"
    private const val KEY_TINT_STRENGTH = "surface_tint_strength"
    private const val KEY_DOMINANT_COLOR_ACCENT = "dominant_color_accent_enabled"

    private val _tintStrength = MutableStateFlow(SurfaceTintStrength.DEFAULT)
    val tintStrength: StateFlow<SurfaceTintStrength> = _tintStrength.asStateFlow()

    private val _dominantColorAccentEnabled = MutableStateFlow(false)
    val dominantColorAccentEnabled: StateFlow<Boolean> = _dominantColorAccentEnabled.asStateFlow()

    @Volatile
    private var hydrated = false

    fun hydrate(context: Context) {
        if (hydrated) return
        hydrated = true
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _tintStrength.value = SurfaceTintStrength.fromId(prefs.getString(KEY_TINT_STRENGTH, null))
            _dominantColorAccentEnabled.value = prefs.getBoolean(KEY_DOMINANT_COLOR_ACCENT, false)
        }
    }

    fun setTintStrength(context: Context, strength: SurfaceTintStrength) {
        _tintStrength.value = strength
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_TINT_STRENGTH, strength.id)
                .apply()
        }
    }

    fun setDominantColorAccentEnabled(context: Context, enabled: Boolean) {
        _dominantColorAccentEnabled.value = enabled
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_DOMINANT_COLOR_ACCENT, enabled)
                .apply()
        }
    }

    internal fun setForTesting(strength: SurfaceTintStrength) {
        _tintStrength.value = strength
        hydrated = true
    }

    internal fun setDominantColorAccentForTesting(enabled: Boolean) {
        _dominantColorAccentEnabled.value = enabled
        hydrated = true
    }
}

/**
 * HSL representation used to build perceptually balanced Material 3 Expressive /
 * Florid tonal palettes directly from a single seed colour.
 */
@Immutable
data class FloridHsl(
    val h: Float, // 0..360
    val s: Float, // 0..1
    val l: Float  // 0..1
) {
    fun toColor(alpha: Float = 1f): Color {
        val c = (1f - abs(2f * l - 1f)) * s
        val hPrime = ((h % 360f) + 360f) % 360f / 60f
        val x = c * (1f - abs(hPrime % 2f - 1f))
        val (r1, g1, b1) = when {
            hPrime < 1f -> Triple(c, x, 0f)
            hPrime < 2f -> Triple(x, c, 0f)
            hPrime < 3f -> Triple(0f, c, x)
            hPrime < 4f -> Triple(0f, x, c)
            hPrime < 5f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val m = l - c / 2f
        return Color(
            red = (r1 + m).coerceIn(0f, 1f),
            green = (g1 + m).coerceIn(0f, 1f),
            blue = (b1 + m).coerceIn(0f, 1f),
            alpha = alpha.coerceIn(0f, 1f)
        )
    }

    companion object {
        fun fromColor(color: Color): FloridHsl {
            val r = color.red.coerceIn(0f, 1f)
            val g = color.green.coerceIn(0f, 1f)
            val b = color.blue.coerceIn(0f, 1f)
            val cMax = max(r, max(g, b))
            val cMin = min(r, min(g, b))
            val delta = cMax - cMin
            val l = (cMax + cMin) / 2f
            if (delta == 0f) {
                return FloridHsl(h = 0f, s = 0f, l = l)
            }
            val s = (delta / (1f - abs(2f * l - 1f))).coerceIn(0f, 1f)
            val hRaw = when (cMax) {
                r -> ((g - b) / delta) % 6f
                g -> ((b - r) / delta) + 2f
                else -> ((r - g) / delta) + 4f
            }
            val h = ((hRaw * 60f) + 360f) % 360f
            return FloridHsl(h = h, s = s, l = l)
        }
    }
}

/**
 * One accent colour and its accessible derived Material 3 Expressive tonal variants:
 * - Dark mode: luminous pastel `base` (L ≈ 0.82), deep accent-tinted `onBase` (L ≈ 0.22),
 *   rich solid tonal `soft` / `primaryContainer` (L ≈ 0.315), pastel `onSoft` matching `base`.
 * - Light mode: rich saturated `base`, crisp tinted near-white `onBase`,
 *   airy pastel `soft` / `primaryContainer` (L ≈ 0.90), deep accent `onSoft` (L ≈ 0.22).
 */
@Immutable
data class FloridColorRole(
    val base: Color,
    val onBase: Color,
    val soft: Color,
    val onSoft: Color,
    val shades: Map<Int, Color>
) {
    fun shade(step: Int): Color = shades[step] ?: base

    companion object {
        private val ShadeLightnessSteps = linkedMapOf(
            50 to 0.96f,
            100 to 0.91f,
            200 to 0.82f,
            300 to 0.72f,
            400 to 0.62f,
            500 to 0.52f,
            600 to 0.42f,
            700 to 0.32f,
            800 to 0.22f,
            900 to 0.14f
        )

        fun fromColor(
            base: Color,
            isDark: Boolean,
            containerSatScale: Float = 1f,
            useMutedContainer: Boolean = false
        ): FloridColorRole {
            val hsl = FloridHsl.fromColor(base)
            val shades = ShadeLightnessSteps.mapValues { (step, lightness) ->
                val adjustedSat = if (step <= 100 || step >= 800) {
                    (hsl.s * 0.9f).coerceIn(0f, 1f)
                } else {
                    hsl.s
                }
                hsl.copy(s = adjustedSat, l = lightness).toColor()
            }

            val seedStrength = (hsl.s / 0.5f).coerceIn(0f, 1f)
            fun contrastRatio(a: Color, b: Color): Float {
                val la = a.luminance()
                val lb = b.luminance()
                return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
            }
            val darkInk = FloridHsl(
                h = hsl.h,
                s = (if (isDark) 0.50f else 0.48f) * seedStrength,
                l = if (isDark) 0.21f else 0.12f
            ).toColor()
            val lightInk = if (isDark) {
                FloridHsl(h = hsl.h, s = (0.18f * seedStrength).coerceIn(0f, 0.22f), l = 0.96f).toColor()
            } else {
                Color(0xFFFFFFFF)
            }
            val darkContrast = contrastRatio(darkInk, base)
            val lightContrast = contrastRatio(lightInk, base)
            val onBase = when {
                darkContrast >= lightContrast && darkContrast >= 4.5f -> darkInk
                lightContrast > darkContrast && lightContrast >= 4.5f -> lightInk
                darkContrast >= lightContrast -> {
                    val deeperInk = FloridHsl(
                        h = hsl.h,
                        s = (0.42f * seedStrength).coerceIn(0f, 0.48f),
                        l = 0.05f
                    ).toColor()
                    if (contrastRatio(deeperInk, base) >= 4.5f) deeperInk else Color(0xFF000000)
                }
                else -> Color(0xFFFFFFFF)
            }

            val soft = if (isDark) {
                val targetSat = if (useMutedContainer) {
                    (0.22f * containerSatScale * seedStrength).coerceIn(0f, 0.28f)
                } else {
                    (0.40f * containerSatScale * seedStrength).coerceIn(0f, 0.46f)
                }
                val targetLight = if (useMutedContainer) 0.295f else 0.315f
                FloridHsl(h = hsl.h, s = targetSat, l = targetLight).toColor()
            } else {
                val targetSat = if (useMutedContainer) {
                    (0.26f * containerSatScale * seedStrength).coerceIn(0f, 0.34f)
                } else {
                    (0.58f * containerSatScale * seedStrength).coerceIn(0f, 0.68f)
                }
                val targetLight = if (useMutedContainer) 0.90f else 0.895f
                FloridHsl(h = hsl.h, s = targetSat, l = targetLight).toColor()
            }

            val onSoft = if (isDark) {
                if (useMutedContainer) {
                    FloridHsl(h = hsl.h, s = (0.28f * seedStrength).coerceIn(0f, 0.36f), l = 0.905f).toColor()
                } else {
                    base
                }
            } else {
                FloridHsl(
                    h = hsl.h,
                    s = (if (useMutedContainer) 0.32f else 0.54f) * seedStrength,
                    l = 0.21f
                ).toColor()
            }

            return FloridColorRole(
                base = base,
                onBase = onBase,
                soft = soft,
                onSoft = onSoft,
                shades = shades
            )
        }
    }
}

/**
 * Full colour token set for one brightness mode.
 */
@Immutable
data class FloridColors(
    val isDark: Boolean,
    val background: Color,
    val backgroundSubtle: Color,
    val backgroundMuted: Color,
    val backgroundStrong: Color,
    val foreground: Color,
    val content1: Color,
    val content2: Color,
    val content3: Color,
    val content4: Color,
    val border: Color,
    val borderStrong: Color,
    val mutedForeground: Color,
    val overlay: Color,
    val shadow: Color,
    val neutral: Map<Int, Color>,
    val primary: FloridColorRole,
    val secondary: FloridColorRole,
    val tertiary: FloridColorRole,
    val success: FloridColorRole,
    val warning: FloridColorRole,
    val danger: FloridColorRole,
    val tintStrength: SurfaceTintStrength = SurfaceTintStrength.DEFAULT,
    val isDominantAccent: Boolean = false,
    val headerColor: Color = background,
    val dominantTopBackdrop: Color = background,
    val dominantMidBackdrop: Color = background,
    val dominantBottomBackdrop: Color = background,
    val dominantPlayButton: Color = primary.base,
    val onDominantPlayButton: Color = primary.onBase
) {
    /** [background] nudged toward [foreground] by [amount] (0f..1f). */
    fun backgroundAt(amount: Float): Color =
        lerp(background, foreground, amount.coerceIn(0f, 1f))
}

object FloridColorEngine {
    const val DARK_MIN_LIGHTNESS = 0.80f
    const val DARK_SOFT_ALPHA = 0.32f
    const val LIGHT_SOFT_ALPHA = 0.14f

    val NeutralLight: Map<Int, Color> = linkedMapOf(
        50 to Color(0xFFFAFAFA),
        100 to Color(0xFFF4F4F5),
        200 to Color(0xFFE4E4E7),
        300 to Color(0xFFD4D4D8),
        400 to Color(0xFFA1A1AA),
        500 to Color(0xFF71717A),
        600 to Color(0xFF52525B),
        700 to Color(0xFF3F3F46),
        800 to Color(0xFF27272A),
        900 to Color(0xFF18181B)
    )

    val NeutralDark: Map<Int, Color> = linkedMapOf(
        50 to Color(0xFF18181B),
        100 to Color(0xFF27272A),
        200 to Color(0xFF3F3F46),
        300 to Color(0xFF52525B),
        400 to Color(0xFF71717A),
        500 to Color(0xFFA1A1AA),
        600 to Color(0xFFD4D4D8),
        700 to Color(0xFFE4E4E7),
        800 to Color(0xFFF4F4F5),
        900 to Color(0xFFFAFAFA)
    )

    val DarkBackground = Color(0xFF000000)
    val LightBackground = Color(0xFFFFFFFF)
    val DarkForeground = Color(0xFFECEDEE)
    val LightForeground = Color(0xFF11181C)

    // Fixed semantic status colours
    val SuccessColor = Color(0xFF17C964)
    val WarningColor = Color(0xFFF5A524)
    val DangerColor = Color(0xFFF31260)

    /**
     * Perceptual hue balancer calibrated directly against the Florid reference
     * dark themes (Pink #150C0F/#22191A/#713243, Purple #120D11/#1F1A20/#5F3769,
     * Red #140C0A/#231918/#72342F).
     */
    private fun hueSurfaceFactor(rawHue: Float): Float {
        val h = ((rawHue % 360f) + 360f) % 360f
        return when {
            h < 25f -> 1.02f        // Red / Coral
            h < 50f -> 0.88f        // Orange / Amber
            h < 95f -> 0.72f        // Yellow / Chartreuse
            h < 155f -> 0.90f       // Green
            h < 195f -> 0.94f       // Teal / Cyan
            h < 260f -> 0.96f       // Blue / Indigo
            h < 318f -> 0.70f       // Purple / Violet (matches #120D11 / #1F1A20 calm plum)
            else -> 0.94f           // Pink / Rose (matches #150C0F / #22191A)
        }
    }

    private fun huePrimaryDarkSat(rawHue: Float, seedSat: Float): Float {
        val h = ((rawHue % 360f) + 360f) % 360f
        val cap = when {
            h < 25f -> 0.96f        // Soft coral-red (#FFB5AC)
            h < 50f -> 0.92f        // Soft peach-amber
            h < 155f -> 0.62f       // Soft mint-emerald
            h < 195f -> 0.64f       // Soft aqua-teal
            h < 260f -> 0.88f       // Soft periwinkle-blue
            h < 318f -> 0.64f       // Soft lavender-purple (#E8B5EE)
            else -> 0.96f           // Soft blossom-pink (#FFB0C3)
        }
        return min(seedSat, cap).coerceIn(0f, 1f)
    }

    private fun hueContainerSatFactor(rawHue: Float): Float {
        val h = ((rawHue % 360f) + 360f) % 360f
        return when {
            h < 25f -> 1.04f        // Red badge (#72342F)
            h < 50f -> 0.92f
            h < 155f -> 0.88f
            h < 195f -> 0.90f
            h < 260f -> 0.96f
            h < 318f -> 0.80f       // Purple badge (#5F3769)
            else -> 0.98f           // Pink badge (#713243)
        }
    }

    private fun tintedColor(
        hue: Float,
        sat: Float,
        lightness: Float
    ): Color = FloridHsl(
        h = hue,
        s = sat.coerceIn(0f, 1f),
        l = lightness.coerceIn(0f, 1f)
    ).toColor()

    private fun buildTintedNeutralScale(
        seedHsl: FloridHsl,
        isDark: Boolean,
        strength: SurfaceTintStrength
    ): Map<Int, Color> {
        if (strength.pureBase) {
            return if (isDark) NeutralDark else NeutralLight
        }
        val seedChrominance = (seedHsl.s / 0.65f).coerceIn(0f, 1f)
        val hueFactor = hueSurfaceFactor(seedHsl.h)
        val scale = if (isDark) strength.darkScale else strength.lightScale

        // Key reference insight: cards are intentionally CALMER (lower saturation)
        // and gently lifted in lightness above the tinted background canvas.
        return if (isDark) {
            val cardSat = (0.16f * hueFactor * seedChrominance * scale).coerceIn(0f, 0.28f)
            linkedMapOf(
                50 to tintedColor(seedHsl.h, cardSat, 0.116f),              // Cards (content1: #231918 / #22191A / #1F1A20)
                100 to tintedColor(seedHsl.h, cardSat * 1.08f, 0.165f),     // Buttons / fields / sheet cards (content2)
                200 to tintedColor(seedHsl.h, cardSat * 0.92f, 0.220f),     // Subtle dividers / content3
                300 to tintedColor(seedHsl.h, cardSat * 0.82f, 0.305f),     // Strong surface / content4
                400 to tintedColor(seedHsl.h, cardSat * 0.50f, 0.505f),     // Chevron / muted icons
                500 to tintedColor(seedHsl.h, (0.08f * seedChrominance * scale).coerceIn(0f, 0.14f), 0.625f), // Secondary text (#A69796 / #A5989A / #A49CA4)
                600 to tintedColor(seedHsl.h, cardSat * 0.45f, 0.770f),
                700 to tintedColor(seedHsl.h, cardSat * 0.38f, 0.850f),
                800 to tintedColor(seedHsl.h, cardSat * 0.32f, 0.905f),
                900 to tintedColor(seedHsl.h, cardSat * 0.26f, 0.950f)
            )
        } else {
            val cardSat = (0.16f * hueFactor * seedChrominance * scale).coerceIn(0f, 0.26f)
            linkedMapOf(
                50 to tintedColor(seedHsl.h, cardSat * 0.90f, 0.985f),      // Calm elevated card (content1)
                100 to tintedColor(seedHsl.h, cardSat * 1.35f, 0.930f),     // Buttons / fields (content2)
                200 to tintedColor(seedHsl.h, cardSat * 1.05f, 0.875f),     // Dividers / content3
                300 to tintedColor(seedHsl.h, cardSat * 0.85f, 0.805f),     // Strong surface / content4
                400 to tintedColor(seedHsl.h, cardSat * 0.50f, 0.555f),     // Chevron / muted icons
                500 to tintedColor(seedHsl.h, (0.09f * seedChrominance * scale).coerceIn(0f, 0.15f), 0.405f), // Secondary text
                600 to tintedColor(seedHsl.h, cardSat * 0.42f, 0.305f),
                700 to tintedColor(seedHsl.h, cardSat * 0.36f, 0.215f),
                800 to tintedColor(seedHsl.h, cardSat * 0.32f, 0.145f),
                900 to tintedColor(seedHsl.h, cardSat * 0.28f, 0.095f)
            )
        }
    }

    /**
     * Generates the complete [FloridColors] token set from [seedColor], [isDark],
     * and [tintStrength], matching the reference Florid / Material 3 Expressive
     * dark-surface balance: deep tinted background, calmer borderless tonal cards,
     * luminous pastel primary accent, and rich solid tonal icon containers.
     */
    fun fromSeed(
        seedColor: Color,
        isDark: Boolean,
        tintStrength: SurfaceTintStrength = SurfaceTintStrength.DEFAULT
    ): FloridColors {
        val seedHsl = FloridHsl.fromColor(seedColor)
        val neutral = buildTintedNeutralScale(seedHsl = seedHsl, isDark = isDark, strength = tintStrength)

        val seedChrominance = (seedHsl.s / 0.65f).coerceIn(0f, 1f)
        val hueFactor = hueSurfaceFactor(seedHsl.h)
        val scale = if (isDark) tintStrength.darkScale else tintStrength.lightScale

        val background: Color
        val foreground: Color
        if (tintStrength.pureBase) {
            background = if (isDark) DarkBackground else LightBackground
            foreground = if (isDark) DarkForeground else LightForeground
        } else {
            // Background sits slightly richer in hue than the calmer cards on top of it
            val bgSat = (if (isDark) 0.28f else 0.34f) * hueFactor * seedChrominance * scale
            val fgSat = (if (isDark) 0.22f else 0.16f) * hueFactor * seedChrominance * scale.coerceAtMost(1.1f)
            background = tintedColor(
                hue = seedHsl.h,
                sat = bgSat.coerceIn(0f, 0.42f),
                lightness = if (isDark) 0.060f else 0.955f
            )
            foreground = tintedColor(
                hue = seedHsl.h,
                sat = fgSat.coerceIn(0f, 0.30f),
                lightness = if (isDark) 0.895f else 0.105f
            )
        }

        val containerSatScale = hueContainerSatFactor(seedHsl.h)

        val primaryColor = if (isDark) {
            FloridHsl(
                h = seedHsl.h,
                s = huePrimaryDarkSat(seedHsl.h, seedHsl.s),
                l = if (seedHsl.l < 0.82f) 0.82f else seedHsl.l.coerceAtMost(0.86f)
            ).toColor()
        } else {
            val lightL = seedHsl.l.coerceIn(0.32f, 0.46f)
            seedHsl.copy(l = lightL).toColor()
        }

        val secondaryColor = if (isDark) {
            FloridHsl(
                h = seedHsl.h,
                s = (seedHsl.s * 0.42f).coerceIn(0f, 0.45f),
                l = 0.78f
            ).toColor()
        } else {
            FloridHsl(
                h = seedHsl.h,
                s = (seedHsl.s * 0.42f).coerceIn(0f, 0.45f),
                l = 0.44f
            ).toColor()
        }

        val tertiaryColor = if (isDark) {
            FloridHsl(
                h = (seedHsl.h + 60f) % 360f,
                s = (seedHsl.s * 0.72f).coerceIn(0f, 0.75f),
                l = 0.80f
            ).toColor()
        } else {
            FloridHsl(
                h = (seedHsl.h + 60f) % 360f,
                s = (seedHsl.s * 0.72f).coerceIn(0f, 0.75f),
                l = 0.42f
            ).toColor()
        }

        fun role(color: Color, muted: Boolean = false): FloridColorRole =
            FloridColorRole.fromColor(
                base = color,
                isDark = isDark,
                containerSatScale = containerSatScale,
                useMutedContainer = muted
            )

        fun backgroundStep(lightAmount: Float, darkAmount: Float): Color =
            lerp(background, foreground, if (isDark) darkAmount else lightAmount)

        return FloridColors(
            isDark = isDark,
            background = background,
            backgroundSubtle = if (!isDark && !tintStrength.pureBase) {
                lerp(background, neutral.getValue(50), 0.45f)
            } else {
                backgroundStep(0.02f, 0.04f)
            },
            backgroundMuted = if (!isDark && !tintStrength.pureBase) {
                lerp(background, neutral.getValue(100), 0.50f)
            } else {
                backgroundStep(0.04f, 0.07f)
            },
            backgroundStrong = if (!isDark && !tintStrength.pureBase) {
                lerp(background, neutral.getValue(200), 0.55f)
            } else {
                backgroundStep(0.07f, 0.11f)
            },
            foreground = foreground,
            content1 = neutral.getValue(50),
            content2 = neutral.getValue(100),
            content3 = neutral.getValue(200),
            content4 = neutral.getValue(300),
            border = neutral.getValue(200),
            borderStrong = neutral.getValue(300),
            mutedForeground = neutral.getValue(500),
            overlay = Color(0x80000000),
            shadow = Color(0xFF000000),
            neutral = neutral,
            primary = role(primaryColor, muted = false),
            secondary = role(secondaryColor, muted = true),
            tertiary = role(tertiaryColor, muted = true),
            success = role(SuccessColor, muted = false),
            warning = role(WarningColor, muted = false),
            danger = role(DangerColor, muted = false),
            tintStrength = tintStrength,
            isDominantAccent = false,
            headerColor = background,
            dominantTopBackdrop = background,
            dominantMidBackdrop = background,
            dominantBottomBackdrop = background,
            dominantPlayButton = role(primaryColor, muted = false).base,
            onDominantPlayButton = role(primaryColor, muted = false).onBase
        )
    }

    /** Pure-Kotlin RGB → HSV returning `(hue 0..360, sat 0..1, val 0..1)`. */
    private fun rgbToHsv(color: Color): Triple<Float, Float, Float> {
        val r = color.red.coerceIn(0f, 1f)
        val g = color.green.coerceIn(0f, 1f)
        val b = color.blue.coerceIn(0f, 1f)
        val cMax = max(r, max(g, b))
        val cMin = min(r, min(g, b))
        val delta = cMax - cMin
        val hue = if (delta == 0f) {
            0f
        } else {
            val hRaw = when (cMax) {
                r -> ((g - b) / delta) % 6f
                g -> ((b - r) / delta) + 2f
                else -> ((r - g) / delta) + 4f
            }
            ((hRaw * 60f) + 360f) % 360f
        }
        val sat = if (cMax == 0f) 0f else (delta / cMax).coerceIn(0f, 1f)
        return Triple(hue, sat, cMax)
    }

    /** Pure-Kotlin HSV → [Color]. */
    private fun hsvToColor(hue: Float, sat: Float, value: Float): Color {
        val s = sat.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val c = v * s
        val hPrime = (((hue % 360f) + 360f) % 360f) / 60f
        val x = c * (1f - abs(hPrime % 2f - 1f))
        val (r1, g1, b1) = when {
            hPrime < 1f -> Triple(c, x, 0f)
            hPrime < 2f -> Triple(x, c, 0f)
            hPrime < 3f -> Triple(0f, c, x)
            hPrime < 4f -> Triple(0f, x, c)
            hPrime < 5f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val m = v - c
        return Color(
            red = (r1 + m).coerceIn(0f, 1f),
            green = (g1 + m).coerceIn(0f, 1f),
            blue = (b1 + m).coerceIn(0f, 1f),
            alpha = 1f
        )
    }

    /**
     * Generates a full app-wide [FloridColors] token set using the exact Dominant Color
     * palette balance driven by the user's selected Colour accent [seedColor].
     */
    fun fromDominantAccent(
        seedColor: Color,
        isDark: Boolean
    ): FloridColors {
        val seedHsl = FloridHsl.fromColor(seedColor)
        val (hue, rawSat, _) = rgbToHsv(seedColor)
        val containerSatScale = hueContainerSatFactor(hue)

        val playSat = rawSat.coerceIn(0.32f, 0.85f)
        val playVal = if (isDark) 0.62f else 0.56f
        val playButtonColor = hsvToColor(hue, playSat, playVal)
        val onPlayButtonColor = if (playButtonColor.luminance() > 0.42f) Color(0xFF141418) else Color.White

        val primaryColor = if (isDark) {
            FloridHsl(
                h = seedHsl.h,
                s = huePrimaryDarkSat(seedHsl.h, seedHsl.s),
                l = if (seedHsl.l < 0.82f) 0.82f else seedHsl.l.coerceAtMost(0.86f)
            ).toColor()
        } else {
            seedHsl.copy(l = seedHsl.l.coerceIn(0.32f, 0.46f)).toColor()
        }
        val secondaryColor = if (isDark) {
            FloridHsl(h = seedHsl.h, s = (seedHsl.s * 0.42f).coerceIn(0f, 0.45f), l = 0.78f).toColor()
        } else {
            FloridHsl(h = seedHsl.h, s = (seedHsl.s * 0.42f).coerceIn(0f, 0.45f), l = 0.44f).toColor()
        }
        val tertiaryColor = if (isDark) {
            FloridHsl(h = (seedHsl.h + 60f) % 360f, s = (seedHsl.s * 0.72f).coerceIn(0f, 0.75f), l = 0.80f).toColor()
        } else {
            FloridHsl(h = (seedHsl.h + 60f) % 360f, s = (seedHsl.s * 0.72f).coerceIn(0f, 0.75f), l = 0.42f).toColor()
        }

        fun role(color: Color, muted: Boolean = false): FloridColorRole =
            FloridColorRole.fromColor(
                base = color,
                isDark = isDark,
                containerSatScale = containerSatScale,
                useMutedContainer = muted
            )

        return if (isDark) {
            val richSat = rawSat.coerceIn(0.24f, 0.68f)
            val headerTone = hsvToColor(hue, richSat * 0.92f, 0.30f)
            val topTone = hsvToColor(hue, richSat, 0.35f)
            val midTone = hsvToColor(hue, richSat * 0.85f, 0.20f)
            val bottomTone = hsvToColor(hue, richSat * 0.65f, 0.11f)
            val cardTone = hsvToColor(hue, richSat * 0.62f, 0.19f)
            val chipTone = hsvToColor(hue, richSat * 0.56f, 0.27f)
            val content3Tone = hsvToColor(hue, richSat * 0.50f, 0.34f)
            val content4Tone = hsvToColor(hue, richSat * 0.44f, 0.42f)
            val borderTone = hsvToColor(hue, richSat * 0.48f, 0.30f)
            val borderStrongTone = hsvToColor(hue, richSat * 0.45f, 0.40f)
            val fg = Color(0xFFF6F7FA)
            val mutedFg = lerp(fg, midTone, 0.28f)
            val iconMuted = lerp(fg, midTone, 0.40f)

            val neutral = linkedMapOf(
                50 to cardTone,
                100 to chipTone,
                200 to borderTone,
                300 to borderStrongTone,
                400 to iconMuted,
                500 to mutedFg,
                600 to lerp(fg, midTone, 0.16f),
                700 to lerp(fg, midTone, 0.10f),
                800 to lerp(fg, midTone, 0.05f),
                900 to fg
            )

            FloridColors(
                isDark = true,
                background = bottomTone,
                backgroundSubtle = lerp(bottomTone, midTone, 0.40f),
                backgroundMuted = midTone,
                backgroundStrong = headerTone,
                foreground = fg,
                content1 = cardTone,
                content2 = chipTone,
                content3 = content3Tone,
                content4 = content4Tone,
                border = borderTone,
                borderStrong = borderStrongTone,
                mutedForeground = mutedFg,
                overlay = Color(0x80000000),
                shadow = Color(0xFF000000),
                neutral = neutral,
                primary = role(primaryColor, muted = false),
                secondary = role(secondaryColor, muted = true),
                tertiary = role(tertiaryColor, muted = true),
                success = role(SuccessColor, muted = false),
                warning = role(WarningColor, muted = false),
                danger = role(DangerColor, muted = false),
                tintStrength = SurfaceTintStrength.RICH,
                isDominantAccent = true,
                headerColor = headerTone,
                dominantTopBackdrop = topTone,
                dominantMidBackdrop = midTone,
                dominantBottomBackdrop = bottomTone,
                dominantPlayButton = playButtonColor,
                onDominantPlayButton = onPlayButtonColor
            )
        } else {
            val softSat = rawSat.coerceIn(0.10f, 0.36f)
            val headerTone = lerp(LightBackground, hsvToColor(hue, softSat * 0.92f, 0.90f), 0.72f)
            val topTone = lerp(LightBackground, hsvToColor(hue, softSat, 0.87f), 0.78f)
            val midTone = lerp(LightBackground, hsvToColor(hue, softSat * 0.65f, 0.94f), 0.48f)
            val bgTone = lerp(LightBackground, hsvToColor(hue, softSat * 0.65f, 0.94f), 0.52f)
            val cardTone = lerp(Color.White, hsvToColor(hue, softSat * 0.45f, 0.99f), 0.62f)
            val chipTone = lerp(LightBackground, hsvToColor(hue, softSat * 0.72f, 0.93f), 0.72f)
            val content3Tone = hsvToColor(hue, softSat * 0.65f, 0.87f)
            val content4Tone = hsvToColor(hue, softSat * 0.58f, 0.80f)
            val borderTone = hsvToColor(hue, softSat * 0.48f, 0.84f)
            val borderStrongTone = hsvToColor(hue, softSat * 0.45f, 0.72f)
            val fg = LightForeground
            val mutedFg = hsvToColor(hue, softSat * 0.36f, 0.38f)
            val iconMuted = hsvToColor(hue, softSat * 0.30f, 0.50f)

            val neutral = linkedMapOf(
                50 to cardTone,
                100 to chipTone,
                200 to borderTone,
                300 to borderStrongTone,
                400 to iconMuted,
                500 to mutedFg,
                600 to hsvToColor(hue, softSat * 0.32f, 0.28f),
                700 to hsvToColor(hue, softSat * 0.28f, 0.20f),
                800 to hsvToColor(hue, softSat * 0.24f, 0.14f),
                900 to fg
            )

            FloridColors(
                isDark = false,
                background = bgTone,
                backgroundSubtle = lerp(bgTone, cardTone, 0.45f),
                backgroundMuted = chipTone,
                backgroundStrong = headerTone,
                foreground = fg,
                content1 = cardTone,
                content2 = chipTone,
                content3 = content3Tone,
                content4 = content4Tone,
                border = borderTone,
                borderStrong = borderStrongTone,
                mutedForeground = mutedFg,
                overlay = Color(0x80000000),
                shadow = Color(0xFF000000),
                neutral = neutral,
                primary = role(primaryColor, muted = false),
                secondary = role(secondaryColor, muted = true),
                tertiary = role(tertiaryColor, muted = true),
                success = role(SuccessColor, muted = false),
                warning = role(WarningColor, muted = false),
                danger = role(DangerColor, muted = false),
                tintStrength = SurfaceTintStrength.RICH,
                isDominantAccent = true,
                headerColor = headerTone,
                dominantTopBackdrop = topTone,
                dominantMidBackdrop = midTone,
                dominantBottomBackdrop = LightBackground,
                dominantPlayButton = playButtonColor,
                onDominantPlayButton = onPlayButtonColor
            )
        }
    }
}
