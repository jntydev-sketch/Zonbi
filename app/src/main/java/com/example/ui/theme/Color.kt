package com.example.ui.theme

import androidx.compose.ui.graphics.Color

open class GoonyThemePalette(
    open val name: String,
    open val bg: Color,
    open val surface: Color,
    open val cardBg: Color,
    open val textPrimary: Color,
    open val textSecondary: Color,
    open val textMuted: Color,
    open val border: Color,
    open val skeletonBg: Color,
    open val dialogBg: Color = bg
) {
    class Dynamic(
        override val name: String,
        override val bg: Color,
        override val surface: Color,
        override val cardBg: Color,
        override val textPrimary: Color,
        override val textSecondary: Color,
        override val textMuted: Color,
        override val border: Color,
        override val skeletonBg: Color,
        override val dialogBg: Color = bg
    ) : GoonyThemePalette(name, bg, surface, cardBg, textPrimary, textSecondary, textMuted, border, skeletonBg, dialogBg)

    // Default tinted Dark surface scale (background tinted from default seed, content1 elevated)
    object Dark : GoonyThemePalette(
        name = "Dark",
        bg = DefaultDarkTokens.background,
        surface = DefaultDarkTokens.background,
        cardBg = DefaultDarkTokens.content1,
        textPrimary = DefaultDarkTokens.foreground,
        textSecondary = DefaultDarkTokens.mutedForeground,
        textMuted = DefaultDarkTokens.neutral.getValue(400),
        border = DefaultDarkTokens.border,
        skeletonBg = DefaultDarkTokens.content2,
        dialogBg = DefaultDarkTokens.content1
    )

    // Kept for backward compatibility with existing saved preferences & pure-black callers
    object Amoled : GoonyThemePalette(
        name = "Amoled",
        bg = FloridColorEngine.DarkBackground,
        surface = FloridColorEngine.DarkBackground,
        cardBg = FloridColorEngine.NeutralDark.getValue(50),
        textPrimary = FloridColorEngine.DarkForeground,
        textSecondary = FloridColorEngine.NeutralDark.getValue(500),
        textMuted = FloridColorEngine.NeutralDark.getValue(400),
        border = FloridColorEngine.NeutralDark.getValue(200),
        skeletonBg = FloridColorEngine.NeutralDark.getValue(100),
        dialogBg = FloridColorEngine.NeutralDark.getValue(50)
    )

    // Default tinted Light surface scale (soft tinted canvas with crisp elevated cards)
    object Light : GoonyThemePalette(
        name = "Light",
        bg = DefaultLightTokens.background,
        surface = DefaultLightTokens.background,
        cardBg = DefaultLightTokens.content1,
        textPrimary = DefaultLightTokens.foreground,
        textSecondary = DefaultLightTokens.mutedForeground,
        textMuted = DefaultLightTokens.neutral.getValue(400),
        border = DefaultLightTokens.border,
        skeletonBg = DefaultLightTokens.content2,
        dialogBg = DefaultLightTokens.content1
    )

    companion object {
        private val DefaultDarkTokens: FloridColors = FloridColorEngine.fromSeed(
            seedColor = Color(0xFFF33333),
            isDark = true,
            tintStrength = SurfaceTintStrength.DEFAULT
        )
        private val DefaultLightTokens: FloridColors = FloridColorEngine.fromSeed(
            seedColor = Color(0xFFF33333),
            isDark = false,
            tintStrength = SurfaceTintStrength.DEFAULT
        )

        fun fromName(name: String, systemIsDark: Boolean = true): GoonyThemePalette {
            return when (name.lowercase()) {
                "amoled" -> Amoled
                "light" -> Light
                "system" -> if (systemIsDark) Dark else Light
                else -> Dark
            }
        }
    }
}
