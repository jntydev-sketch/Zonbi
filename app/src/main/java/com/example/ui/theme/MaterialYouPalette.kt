package com.example.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Florid Theme Color Preset
 * Exact 8 accent seed colours from https://github.com/Nandanrmenon/florid
 * (`lib/constants.dart` + `lib/providers/settings_provider.dart`),
 * plus `system_dynamic` for Android 12+ Material You dynamic colour.
 *
 * Full light/dark colour roles (`primary`, `secondary`, `tertiary`, `soft`, `onSoft`,
 * `shades`, neutral surfaces) are derived dynamically via [FloridColorEngine]
 * matching Hornbill's `HColors` / `HColorRole` system.
 */
data class MaterialThemePalette(
    val id: String,
    val name: String,
    val seedHex: String,
    val seedColor: Color
) {
    private val lightColors: FloridColors by lazy(LazyThreadSafetyMode.PUBLICATION) {
        FloridColorEngine.fromSeed(seedColor = seedColor, isDark = false)
    }
    private val darkColors: FloridColors by lazy(LazyThreadSafetyMode.PUBLICATION) {
        FloridColorEngine.fromSeed(seedColor = seedColor, isDark = true)
    }

    val lightPrimary: Color get() = lightColors.primary.base
    val lightSecondary: Color get() = lightColors.secondary.base
    val lightTertiary: Color get() = lightColors.tertiary.base
    val lightContainer: Color get() = lightColors.primary.soft

    val darkPrimary: Color get() = darkColors.primary.base
    val darkSecondary: Color get() = darkColors.secondary.base
    val darkTertiary: Color get() = darkColors.tertiary.base
    val darkContainer: Color get() = darkColors.primary.soft

    fun colorsFor(isDark: Boolean): FloridColors = if (isDark) darkColors else lightColors

    fun colorsFor(isDark: Boolean, tintStrength: SurfaceTintStrength): FloridColors =
        if (tintStrength == SurfaceTintStrength.DEFAULT) {
            colorsFor(isDark)
        } else {
            FloridColorEngine.fromSeed(seedColor = seedColor, isDark = isDark, tintStrength = tintStrength)
        }
}

object MaterialYouColorPresets {
    const val SYSTEM_DYNAMIC_ID = "system_dynamic"
    const val DEFAULT_ID = "florid_red"
    const val DEFAULT_SEED_HEX = "#F33333"

    /**
     * Exact 8 Florid accent colours from `SettingsProvider.themeColors` (in exact order).
     */
    val FloridColorsList: List<MaterialThemePalette> = listOf(
        MaterialThemePalette(
            id = DEFAULT_ID,
            name = "Florid Red",
            seedHex = "#F33333",
            seedColor = Color(0xFFF33333)
        ),
        MaterialThemePalette(
            id = "florid_blue",
            name = "Blue",
            seedHex = "#0063F7",
            seedColor = Color(0xFF0063F7)
        ),
        MaterialThemePalette(
            id = "florid_green",
            name = "Green",
            seedHex = "#0F9D58",
            seedColor = Color(0xFF0F9D58)
        ),
        MaterialThemePalette(
            id = "florid_purple",
            name = "Purple",
            seedHex = "#8E24AA",
            seedColor = Color(0xFF8E24AA)
        ),
        MaterialThemePalette(
            id = "florid_orange",
            name = "Orange",
            seedHex = "#FB8C00",
            seedColor = Color(0xFFFB8C00)
        ),
        MaterialThemePalette(
            id = "florid_pink",
            name = "Pink",
            seedHex = "#E43676",
            seedColor = Color(0xFFE43676)
        ),
        MaterialThemePalette(
            id = "florid_teal",
            name = "Teal",
            seedHex = "#00BFA5",
            seedColor = Color(0xFF00BFA5)
        ),
        MaterialThemePalette(
            id = "florid_indigo",
            name = "Indigo",
            seedHex = "#4D45EE",
            seedColor = Color(0xFF4D45EE)
        )
    )

    val DynamicPreset = MaterialThemePalette(
        id = SYSTEM_DYNAMIC_ID,
        name = "Dynamic (System)",
        seedHex = DEFAULT_SEED_HEX,
        seedColor = Color(0xFFF33333)
    )

    val Presets: List<MaterialThemePalette> = listOf(DynamicPreset) + FloridColorsList

    /**
     * Resolves a preset by ID or hex code.
     * Any legacy saved ID (e.g. `solarized_dark`, `tokyo_night`, etc.) safely falls back
     * to [DEFAULT_ID] (Florid Red `#F33333`).
     */
    fun getPreset(idOrHex: String): MaterialThemePalette {
        val normalized = idOrHex.trim()
        return Presets.find {
            it.id.equals(normalized, ignoreCase = true) ||
                it.seedHex.equals(normalized, ignoreCase = true)
        } ?: FloridColorsList.first()
    }

    /** Returns the non-dynamic Florid preset matching [idOrHex], falling back to Florid Red. */
    fun getAccentPreset(idOrHex: String): MaterialThemePalette {
        val normalized = idOrHex.trim()
        return FloridColorsList.find {
            it.id.equals(normalized, ignoreCase = true) ||
                it.seedHex.equals(normalized, ignoreCase = true)
        } ?: FloridColorsList.first()
    }
}
