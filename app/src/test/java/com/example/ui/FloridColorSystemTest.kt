package com.example.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.example.ui.theme.FloridColorEngine
import com.example.ui.theme.FloridHsl
import com.example.ui.theme.GoonyThemePalette
import com.example.ui.theme.MaterialYouColorPresets
import com.example.ui.theme.SurfaceTintStrength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class FloridColorSystemTest {

    private fun contrastRatio(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
    }

    @Test
    fun presetsContainExactEightFloridColors() {
        val expectedHexes = listOf(
            "#F33333",
            "#0063F7",
            "#0F9D58",
            "#8E24AA",
            "#FB8C00",
            "#E43676",
            "#00BFA5",
            "#4D45EE"
        )
        assertEquals(8, MaterialYouColorPresets.FloridColorsList.size)
        assertEquals(expectedHexes, MaterialYouColorPresets.FloridColorsList.map { it.seedHex })
        assertEquals("florid_red", MaterialYouColorPresets.DEFAULT_ID)
        assertEquals(Color(0xFFF33333), MaterialYouColorPresets.FloridColorsList.first().seedColor)
    }

    @Test
    fun legacyPresetIdsFallBackToFloridRed() {
        assertEquals("florid_red", MaterialYouColorPresets.getPreset("solarized_dark").id)
        assertEquals("florid_red", MaterialYouColorPresets.getPreset("tokyo_night").id)
        assertEquals("florid_red", MaterialYouColorPresets.getPreset("unknown_id").id)
        assertEquals("florid_blue", MaterialYouColorPresets.getPreset("#0063F7").id)
        assertEquals(MaterialYouColorPresets.SYSTEM_DYNAMIC_ID, MaterialYouColorPresets.getPreset("system_dynamic").id)
    }

    @Test
    fun pureModePreservesExactHornbillNeutrals() {
        val seed = Color(0xFF0063F7)
        val pureDark = FloridColorEngine.fromSeed(seed, isDark = true, tintStrength = SurfaceTintStrength.PURE)
        val pureLight = FloridColorEngine.fromSeed(seed, isDark = false, tintStrength = SurfaceTintStrength.PURE)

        assertEquals(Color(0xFF000000), pureDark.background)
        assertEquals(Color(0xFFECEDEE), pureDark.foreground)
        assertEquals(Color(0xFFFFFFFF), pureLight.background)
        assertEquals(Color(0xFF11181C), pureLight.foreground)
        assertEquals(Color(0xFF18181B), pureDark.content1)
        assertEquals(Color(0xFFFAFAFA), pureLight.content1)
    }

    @Test
    fun defaultModeTintsBackgroundsAndCardsWithAccentHierarchy() {
        val seed = Color(0xFF0063F7) // Blue
        val dark = FloridColorEngine.fromSeed(seedColor = seed, isDark = true)
        val light = FloridColorEngine.fromSeed(seedColor = seed, isDark = false)

        // Default surfaces carry genuine accent tint (no longer flat black/white or flat zinc gray)
        assertNotEquals(Color(0xFF000000), dark.background)
        assertNotEquals(Color(0xFF18181B), dark.content1)
        assertNotEquals(Color(0xFFFFFFFF), light.background)
        assertNotEquals(Color(0xFFFAFAFA), light.content1)

        // Blue tint dominates the blue channel on both background and card surfaces
        assertTrue("Expected dark background blue > red", dark.background.blue > dark.background.red)
        assertTrue("Expected dark card blue > red", dark.content1.blue > dark.content1.red)
        assertTrue("Expected light background blue > red", light.background.blue > light.background.red)

        // Dark mode tonal elevation climbs strictly: background < content1 < content2 < content3
        assertTrue(dark.background.luminance() < dark.content1.luminance())
        assertTrue(dark.content1.luminance() < dark.content2.luminance())
        assertTrue(dark.content2.luminance() < dark.content3.luminance())

        // Light mode separates cards cleanly above the soft tinted background canvas
        assertTrue(light.content1.luminance() > light.background.luminance())
        assertTrue(light.background.luminance() > light.content2.luminance())

        // Fixed status colours stay intact
        assertEquals(Color(0xFF17C964), dark.success.base)
        assertEquals(Color(0xFFF5A524), dark.warning.base)
        assertEquals(Color(0xFFF31260), dark.danger.base)

        // Dark mode lifts primary lightness to at least 0.66
        val darkPrimaryHsl = FloridHsl.fromColor(dark.primary.base)
        assertTrue("Expected dark primary lightness >= 0.65, got ${darkPrimaryHsl.l}", darkPrimaryHsl.l >= 0.65f)
        assertEquals(seed, light.primary.base)

        // Secondary reduces saturation to ~45%; tertiary rotates hue by +60 deg & sat ~80%
        val seedHsl = FloridHsl.fromColor(seed)
        val lightSecondaryHsl = FloridHsl.fromColor(light.secondary.base)
        val lightTertiaryHsl = FloridHsl.fromColor(light.tertiary.base)
        assertTrue(abs(lightSecondaryHsl.s - seedHsl.s * 0.45f) < 0.03f)
        val hueDiff = ((lightTertiaryHsl.h - seedHsl.h) + 360f) % 360f
        assertTrue("Expected tertiary hue offset ~60 deg, got $hueDiff", abs(hueDiff - 60f) < 3f)
        assertTrue(abs(lightTertiaryHsl.s - seedHsl.s * 0.8f) < 0.03f)

        // Soft tint alpha blend composites over tinted background
        val expectedDarkSoft = dark.primary.base.copy(alpha = 0.22f).compositeOver(dark.background)
        val expectedLightSoft = light.primary.base.copy(alpha = 0.14f).compositeOver(light.background)
        assertEquals(expectedDarkSoft, dark.primary.soft)
        assertEquals(expectedLightSoft, light.primary.soft)

        // Full 50..900 shade scale exists
        assertEquals(setOf(50, 100, 200, 300, 400, 500, 600, 700, 800, 900), dark.primary.shades.keys)
        assertEquals(dark.primary.shade(300), dark.primary.onSoft)
        assertEquals(light.primary.shade(700), light.primary.onSoft)

        // onBase contrast rule (luminance > 0.45 -> black else white)
        val expectedOnLightPrimary = if (light.primary.base.luminance() > 0.45f) Color(0xFF000000) else Color(0xFFFFFFFF)
        assertEquals(expectedOnLightPrimary, light.primary.onBase)
    }

    private fun rgbChroma(color: Color): Float =
        max(color.red, max(color.green, color.blue)) - min(color.red, min(color.green, color.blue))

    @Test
    fun allPresetsMaintainReadableContrastAndDistinctTintStrengths() {
        MaterialYouColorPresets.FloridColorsList.forEach { preset ->
            listOf(true, false).forEach { isDark ->
                val pure = FloridColorEngine.fromSeed(preset.seedColor, isDark, SurfaceTintStrength.PURE)
                val subtle = FloridColorEngine.fromSeed(preset.seedColor, isDark, SurfaceTintStrength.SUBTLE)
                val balanced = FloridColorEngine.fromSeed(preset.seedColor, isDark, SurfaceTintStrength.BALANCED)
                val rich = FloridColorEngine.fromSeed(preset.seedColor, isDark, SurfaceTintStrength.RICH)

                val subtleBgChroma = rgbChroma(subtle.background)
                val balancedBgChroma = rgbChroma(balanced.background)
                val richBgChroma = rgbChroma(rich.background)
                assertTrue("${preset.name} (isDark=$isDark): expected balanced bg chroma > subtle", balancedBgChroma > subtleBgChroma)
                assertTrue("${preset.name} (isDark=$isDark): expected rich bg chroma > balanced", richBgChroma > balancedBgChroma)

                val subtleCardChroma = rgbChroma(if (isDark) subtle.content1 else subtle.content2)
                val balancedCardChroma = rgbChroma(if (isDark) balanced.content1 else balanced.content2)
                val richCardChroma = rgbChroma(if (isDark) rich.content1 else rich.content2)
                assertTrue("${preset.name} (isDark=$isDark): expected balanced card chroma > subtle", balancedCardChroma > subtleCardChroma)
                assertTrue("${preset.name} (isDark=$isDark): expected rich card chroma > balanced", richCardChroma > balancedCardChroma)
                assertEquals(0f, rgbChroma(pure.background), 0.001f)

                listOf(subtle, balanced, rich).forEach { tokens ->
                    val primaryContrast = contrastRatio(tokens.foreground, tokens.cardColorOrBg())
                    val secondaryContrast = contrastRatio(tokens.mutedForeground, tokens.content1)
                    assertTrue(
                        "${preset.name} (${tokens.tintStrength}, isDark=$isDark) primary contrast too low: $primaryContrast",
                        primaryContrast >= 7.0f
                    )
                    assertTrue(
                        "${preset.name} (${tokens.tintStrength}, isDark=$isDark) secondary contrast too low: $secondaryContrast",
                        secondaryContrast >= 4.5f
                    )
                }
            }
        }
    }

    private fun com.example.ui.theme.FloridColors.cardColorOrBg(): Color = content1

    @Test
    fun goonyThemePaletteResolvesFloridModes() {
        assertNotEquals(Color(0xFF000000), GoonyThemePalette.Dark.bg)
        assertEquals(Color(0xFF000000), GoonyThemePalette.Amoled.bg)
        assertNotEquals(Color(0xFFFFFFFF), GoonyThemePalette.Light.bg)
        assertEquals(GoonyThemePalette.Dark, GoonyThemePalette.fromName("System", systemIsDark = true))
        assertEquals(GoonyThemePalette.Light, GoonyThemePalette.fromName("System", systemIsDark = false))
        assertEquals(GoonyThemePalette.Amoled, GoonyThemePalette.fromName("Amoled", systemIsDark = true))
    }
}
