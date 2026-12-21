package com.example.ui.theme

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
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
 * borders, and neutral text across Dark and Light modes.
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
        darkScale = 0.58f,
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
        darkScale = 1.42f,
        lightScale = 1.38f,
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

    private val _tintStrength = MutableStateFlow(SurfaceTintStrength.DEFAULT)
    val tintStrength: StateFlow<SurfaceTintStrength> = _tintStrength.asStateFlow()

    @Volatile
    private var hydrated = false

    fun hydrate(context: Context) {
        if (hydrated) return
        hydrated = true
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _tintStrength.value = SurfaceTintStrength.fromId(prefs.getString(KEY_TINT_STRENGTH, null))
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

    internal fun setForTesting(strength: SurfaceTintStrength) {
        _tintStrength.value = strength
        hydrated = true
    }
}

/**
 * Pure-Kotlin port of Hornbill's `HColors` / `HColorRole` colour system extended
 * with perceptually balanced accent-tinted neutral surfaces (`background`,
 * `content1..4`, `border`, `borderStrong`, `foreground`, `mutedForeground`).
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
 * One accent colour and its accessible derived variants, mirroring Hornbill's `HColorRole`.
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
            background: Color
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
            val onBase = if (base.luminance() > 0.45f) Color(0xFF000000) else Color(0xFFFFFFFF)
            val soft = base.copy(alpha = if (isDark) 0.22f else 0.14f).compositeOver(background)
            val onSoft = if (isDark) shades.getValue(300) else shades.getValue(700)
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
 * Full colour token set for one brightness mode, mirroring Hornbill's `HColors`.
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
    val tintStrength: SurfaceTintStrength = SurfaceTintStrength.DEFAULT
) {
    /** [background] nudged toward [foreground] by [amount] (0f..1f). */
    fun backgroundAt(amount: Float): Color =
        lerp(background, foreground, amount.coerceIn(0f, 1f))
}

object FloridColorEngine {
    const val DARK_MIN_LIGHTNESS = 0.66f
    const val DARK_SOFT_ALPHA = 0.22f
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

    // Fixed semantic status colours matching Hornbill
    val SuccessColor = Color(0xFF17C964)
    val WarningColor = Color(0xFFF5A524)
    val DangerColor = Color(0xFFF31260)

    /**
     * Perceptual hue saturation balancer: warm reds/oranges/yellows read strongly
     * even at low saturation, whereas cool blues/indigos/purples look clean and
     * refined with slightly richer surface tinting.
     */
    private fun hueSaturationFactor(rawHue: Float): Float {
        val h = ((rawHue % 360f) + 360f) % 360f
        return when {
            h < 25f -> 0.84f        // Red
            h < 50f -> 0.78f        // Orange
            h < 95f -> 0.68f        // Yellow / Chartreuse (avoid olive/mud)
            h < 155f -> 0.90f       // Green
            h < 195f -> 0.94f       // Teal / Cyan
            h < 265f -> 1.06f       // Blue / Indigo
            h < 315f -> 0.98f       // Purple / Violet
            else -> 0.86f           // Pink / Rose
        }
    }

    private fun tintedNeutralColor(
        hue: Float,
        baseSat: Float,
        satMultiplier: Float,
        lightness: Float
    ): Color = FloridHsl(
        h = hue,
        s = (baseSat * satMultiplier).coerceIn(0f, 0.50f),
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
        val hueFactor = hueSaturationFactor(seedHsl.h)
        val scale = if (isDark) strength.darkScale else strength.lightScale
        val baseSat = (if (isDark) 0.28f else 0.30f) * hueFactor * seedChrominance * scale

        return if (isDark) {
            linkedMapOf(
                50 to tintedNeutralColor(seedHsl.h, baseSat, 1.04f, 0.105f),  // Cards (content1)
                100 to tintedNeutralColor(seedHsl.h, baseSat, 0.92f, 0.152f), // Buttons/Fields/Sheet cards (content2)
                200 to tintedNeutralColor(seedHsl.h, baseSat, 0.78f, 0.215f), // Border / content3
                300 to tintedNeutralColor(seedHsl.h, baseSat, 0.66f, 0.305f), // Border strong / content4
                400 to tintedNeutralColor(seedHsl.h, baseSat, 0.44f, 0.510f), // Muted text / chevron
                500 to tintedNeutralColor(seedHsl.h, baseSat, 0.38f, 0.665f), // Secondary text
                600 to tintedNeutralColor(seedHsl.h, baseSat, 0.28f, 0.805f),
                700 to tintedNeutralColor(seedHsl.h, baseSat, 0.22f, 0.875f),
                800 to tintedNeutralColor(seedHsl.h, baseSat, 0.18f, 0.925f),
                900 to tintedNeutralColor(seedHsl.h, baseSat, 0.14f, 0.960f)
            )
        } else {
            // In light mode, cards (50) stay noticeably brighter than the tinted background canvas
            // while holding enough lightness headroom for visible accent tinting in 8-bit sRGB.
            linkedMapOf(
                50 to tintedNeutralColor(seedHsl.h, baseSat, 0.95f, 0.978f),  // Elevated cards (content1)
                100 to tintedNeutralColor(seedHsl.h, baseSat, 1.05f, 0.916f), // Buttons/Fields (content2)
                200 to tintedNeutralColor(seedHsl.h, baseSat, 0.85f, 0.860f), // Border / content3
                300 to tintedNeutralColor(seedHsl.h, baseSat, 0.68f, 0.792f), // Border strong / content4
                400 to tintedNeutralColor(seedHsl.h, baseSat, 0.44f, 0.555f), // Chevron / muted icon
                500 to tintedNeutralColor(seedHsl.h, baseSat, 0.40f, 0.410f), // Secondary text
                600 to tintedNeutralColor(seedHsl.h, baseSat, 0.34f, 0.305f),
                700 to tintedNeutralColor(seedHsl.h, baseSat, 0.30f, 0.215f),
                800 to tintedNeutralColor(seedHsl.h, baseSat, 0.28f, 0.145f),
                900 to tintedNeutralColor(seedHsl.h, baseSat, 0.26f, 0.095f)
            )
        }
    }

    /**
     * Generates the complete [FloridColors] token set from [seedColor], [isDark],
     * and [tintStrength]. Defaults to [SurfaceTintStrength.BALANCED] so the accent
     * visibly and cohesively shapes backgrounds, cards, sheets, and borders.
     */
    fun fromSeed(
        seedColor: Color,
        isDark: Boolean,
        tintStrength: SurfaceTintStrength = SurfaceTintStrength.DEFAULT
    ): FloridColors {
        val seedHsl = FloridHsl.fromColor(seedColor)
        val neutral = buildTintedNeutralScale(seedHsl = seedHsl, isDark = isDark, strength = tintStrength)

        val background: Color
        val foreground: Color
        if (tintStrength.pureBase) {
            background = if (isDark) DarkBackground else LightBackground
            foreground = if (isDark) DarkForeground else LightForeground
        } else {
            val seedChrominance = (seedHsl.s / 0.65f).coerceIn(0f, 1f)
            val hueFactor = hueSaturationFactor(seedHsl.h)
            val scale = if (isDark) tintStrength.darkScale else tintStrength.lightScale
            val bgSat = (if (isDark) 0.28f else 0.38f) * hueFactor * seedChrominance * scale
            val fgSat = 0.12f * hueFactor * seedChrominance * scale.coerceAtMost(1.1f)
            background = tintedNeutralColor(
                hue = seedHsl.h,
                baseSat = bgSat,
                satMultiplier = 1f,
                lightness = if (isDark) 0.052f else 0.948f
            )
            foreground = tintedNeutralColor(
                hue = seedHsl.h,
                baseSat = fgSat,
                satMultiplier = 1f,
                lightness = if (isDark) 0.935f else 0.095f
            )
        }

        fun tune(hsl: FloridHsl): Color {
            val tuned = if (isDark && hsl.l < DARK_MIN_LIGHTNESS) {
                hsl.copy(l = DARK_MIN_LIGHTNESS)
            } else {
                hsl
            }
            return tuned.toColor()
        }

        val primary = if (isDark) tune(seedHsl) else seedColor
        val secondary = tune(seedHsl.copy(s = (seedHsl.s * 0.45f).coerceIn(0f, 1f)))
        val tertiary = tune(
            seedHsl.copy(
                h = (seedHsl.h + 60f) % 360f,
                s = (seedHsl.s * 0.8f).coerceIn(0f, 1f)
            )
        )

        fun role(color: Color): FloridColorRole =
            FloridColorRole.fromColor(base = color, isDark = isDark, background = background)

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
            primary = role(primary),
            secondary = role(secondary),
            tertiary = role(tertiary),
            success = role(SuccessColor),
            warning = role(WarningColor),
            danger = role(DangerColor),
            tintStrength = tintStrength
        )
    }
}
