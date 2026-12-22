package com.example.ui

import androidx.compose.ui.graphics.Color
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
import kotlin.math.max
import kotlin.math.min

class FloridColorSystemTest {

    private fun contrastRatio(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
    }

    private fun rgbChroma(color: Color): Float =
        max(color.red, max(color.green, color.blue)) - min(color.red, min(color.green, color.blue))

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
    fun pureModePreservesExactPureNeutrals() {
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
    fun darkModeMatchesReferenceExpressiveBalance() {
        val pink = FloridColorEngine.fromSeed(Color(0xFFE43676), isDark = true)
        val purple = FloridColorEngine.fromSeed(Color(0xFF8E24AA), isDark = true)
        val red = FloridColorEngine.fromSeed(Color(0xFFF33333), isDark = true)

        listOf("Pink" to pink, "Purple" to purple, "Red" to red).forEach { (name, tokens) ->
            // Deep tinted background with calmer elevated card (no neon surfaces)
            val bgHsl = FloridHsl.fromColor(tokens.background)
            val cardHsl = FloridHsl.fromColor(tokens.content1)
            val badgeHsl = FloridHsl.fromColor(tokens.primary.soft)
            val primaryHsl = FloridHsl.fromColor(tokens.primary.base)

            assertTrue("$name bg lightness too bright: ${bgHsl.l}", bgHsl.l in 0.04f..0.08f)
            assertTrue("$name card lightness expected ~0.116: ${cardHsl.l}", cardHsl.l in 0.095f..0.14f)
            assertTrue("$name card should be calmer (lower sat) than bg", cardHsl.s <= bgHsl.s + 0.02f)
            assertTrue("$name primary should be luminous pastel: ${primaryHsl.l}", primaryHsl.l >= 0.78f)
            assertTrue("$name icon badge should be rich solid tonal (~0.315): ${badgeHsl.l}", badgeHsl.l in 0.27f..0.37f)
            assertEquals("$name dark onSoft should match primary glyph", tokens.primary.base, tokens.primary.onSoft)
            assertTrue("$name primaryContainer glyph contrast >= 4.5", contrastRatio(tokens.primary.onSoft, tokens.primary.soft) >= 4.5f)
            assertTrue("$name onPrimary contrast >= 4.5", contrastRatio(tokens.primary.onBase, tokens.primary.base) >= 4.5f)
            assertTrue("$name dark elevation climbs bg < content1 < content2 < content3",
                tokens.background.luminance() < tokens.content1.luminance() &&
                    tokens.content1.luminance() < tokens.content2.luminance() &&
                    tokens.content2.luminance() < tokens.content3.luminance()
            )
        }
    }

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

                assertEquals(0f, rgbChroma(pure.background), 0.001f)

                listOf(subtle, balanced, rich).forEach { tokens ->
                    val primaryContrast = contrastRatio(tokens.foreground, tokens.content1)
                    val secondaryContrast = contrastRatio(tokens.mutedForeground, tokens.content1)
                    val onPrimaryContrast = contrastRatio(tokens.primary.onBase, tokens.primary.base)
                    val onBadgeContrast = contrastRatio(tokens.primary.onSoft, tokens.primary.soft)
                    assertTrue(
                        "${preset.name} (${tokens.tintStrength}, isDark=$isDark) primary contrast too low: $primaryContrast",
                        primaryContrast >= 7.0f
                    )
                    assertTrue(
                        "${preset.name} (${tokens.tintStrength}, isDark=$isDark) secondary contrast too low: $secondaryContrast",
                        secondaryContrast >= 4.5f
                    )
                    assertTrue(
                        "${preset.name} (${tokens.tintStrength}, isDark=$isDark) onPrimary contrast too low: $onPrimaryContrast",
                        onPrimaryContrast >= 4.5f
                    )
                    assertTrue(
                        "${preset.name} (${tokens.tintStrength}, isDark=$isDark) badge contrast too low: $onBadgeContrast",
                        onBadgeContrast >= 4.0f
                    )
                }
            }
        }
    }

    @Test
    fun goonyThemePaletteResolvesFloridModes() {
        assertNotEquals(Color(0xFF000000), GoonyThemePalette.Dark.bg)
        assertEquals(Color(0xFF000000), GoonyThemePalette.Amoled.bg)
        assertNotEquals(Color(0xFFFFFFFF), GoonyThemePalette.Light.bg)
        assertEquals(GoonyThemePalette.Dark, GoonyThemePalette.fromName("System", systemIsDark = true))
        assertEquals(GoonyThemePalette.Light, GoonyThemePalette.fromName("System", systemIsDark = false))
        assertEquals(GoonyThemePalette.Amoled, GoonyThemePalette.fromName("Amoled", systemIsDark = true))
    }

    @Test
    fun dominantColorAccentMaintainsReadableContrastAndMatchesMode() {
        MaterialYouColorPresets.FloridColorsList.forEach { preset ->
            listOf(true, false).forEach { isDark ->
                val dom = FloridColorEngine.fromDominantAccent(preset.seedColor, isDark = isDark)
                assertTrue("${preset.name} isDark=$isDark should set isDominantAccent=true", dom.isDominantAccent)

                val fgOnCard = contrastRatio(dom.foreground, dom.content1)
                val mutedOnCard = contrastRatio(dom.mutedForeground, dom.content1)
                val onPrimary = contrastRatio(dom.primary.onBase, dom.primary.base)
                assertTrue("${preset.name} (isDark=$isDark) fg/card contrast too low: $fgOnCard", fgOnCard >= 7.0f)
                assertTrue("${preset.name} (isDark=$isDark) muted/card contrast too low: $mutedOnCard", mutedOnCard >= 4.0f)
                assertTrue("${preset.name} (isDark=$isDark) onPrimary contrast too low: $onPrimary", onPrimary >= 4.5f)
                if (isDark) {
                    assertTrue(
                        "${preset.name} dark elevation climbs bg < content1 < content2",
                        dom.background.luminance() < dom.content1.luminance() &&
                            dom.content1.luminance() < dom.content2.luminance()
                    )
                    assertTrue(
                        "${preset.name} dark dominant top backdrop should be brighter than bottom",
                        dom.dominantTopBackdrop.luminance() > dom.dominantBottomBackdrop.luminance()
                    )
                }
            }
        }
    }
}
