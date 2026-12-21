package com.example.ui.theme.icons

import com.example.data.local.entity.SettingsEntity
import com.example.ui.components.glass.LiquidGlassNavItem
import com.example.ui.components.settingsColorsFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AppIconsTest {

    @Test
    fun `default settings iconStyle is OUTLINE`() {
        val defaultSettings = SettingsEntity()
        assertEquals("OUTLINE", defaultSettings.iconStyle)
        assertEquals(AppIconStyle.OUTLINE, AppIconStyle.fromName(defaultSettings.iconStyle))
    }

    @Test
    fun `fromName parses all styles case-insensitively and falls back to OUTLINE`() {
        assertEquals(AppIconStyle.OUTLINE, AppIconStyle.fromName("OUTLINE"))
        assertEquals(AppIconStyle.OUTLINE, AppIconStyle.fromName("outline"))
        assertEquals(AppIconStyle.BROKEN, AppIconStyle.fromName("broken"))
        assertEquals(AppIconStyle.OUTLINE, AppIconStyle.fromName("Solid"))
        assertEquals(AppIconStyle.OUTLINE, AppIconStyle.fromName(null))
        assertEquals(AppIconStyle.OUTLINE, AppIconStyle.fromName("invalid_style"))
    }

    @Test
    fun `resolve maps every role in every style without throwing`() {
        AppIconRole.entries.forEach { role ->
            AppIconStyle.entries.forEach { style ->
                val inactiveVector = AppIcons.resolve(role = role, style = style, isActive = false)
                val activeVector = AppIcons.resolve(role = role, style = style, isActive = true)
                assertNotNull("Inactive icon should exist for $role / $style", inactiveVector)
                assertNotNull("Active icon should exist for $role / $style", activeVector)
            }
        }
    }

    @Test
    fun `active icons resolve to SOLID variant even when OUTLINE or BROKEN is selected`() {
        val sampleActiveRoles = listOf(
            AppIconRole.HOME,
            AppIconRole.STUDIO,
            AppIconRole.VR,
            AppIconRole.HEART,
            AppIconRole.BOOKMARK,
            AppIconRole.NOTIFICATION,
            AppIconRole.SETTINGS,
            AppIconRole.PLAY,
            AppIconRole.ONLYHAVEN,
            AppIconRole.CLOSE,
            AppIconRole.FIRE
        )

        sampleActiveRoles.forEach { role ->
            val solidVector = AppIcons.resolve(role = role, style = AppIconStyle.SOLID, isActive = false)
            val activeFromOutline = AppIcons.resolve(role = role, style = AppIconStyle.OUTLINE, isActive = true)
            val activeFromBroken = AppIcons.resolve(role = role, style = AppIconStyle.BROKEN, isActive = true)
            val outlineInactive = AppIcons.resolve(role = role, style = AppIconStyle.OUTLINE, isActive = false)
            val brokenInactive = AppIcons.resolve(role = role, style = AppIconStyle.BROKEN, isActive = false)

            assertEquals("Active OUTLINE should match SOLID for $role", solidVector, activeFromOutline)
            assertEquals("Active BROKEN should match SOLID for $role", solidVector, activeFromBroken)
            assertNotEquals("Inactive OUTLINE and SOLID vectors should differ for $role", outlineInactive, solidVector)
            assertNotEquals("Inactive BROKEN and SOLID vectors should differ for $role", brokenInactive, solidVector)
            assertNotEquals("Inactive OUTLINE and BROKEN vectors should differ for $role", outlineInactive, brokenInactive)
        }
    }

    @Test
    fun `onlyhaven navigation item uses ONLYHAVEN icon role with uniform 24x24 scaling`() {
        val onlyhavenItem = LiquidGlassNavItem.defaultNavItems.first { it.id == "onlyhaven" }
        assertEquals(AppIconRole.ONLYHAVEN, onlyhavenItem.iconRole)
        assertNull(onlyhavenItem.brandIconRes)
        assertEquals(1.0f, onlyhavenItem.iconOpticalWidthScale, 0f)
        assertEquals(1.0f, onlyhavenItem.iconOpticalHeightScale, 0f)
    }

    @Test
    fun `kanime navigation item uses FIRE icon role with uniform 24x24 scaling`() {
        val kanimeItem = LiquidGlassNavItem.defaultNavItems.first { it.id == "kanime" }
        assertEquals(AppIconRole.FIRE, kanimeItem.iconRole)
        assertNull(kanimeItem.brandIconRes)
        assertEquals(1.0f, kanimeItem.iconOpticalWidthScale, 0f)
        assertEquals(1.0f, kanimeItem.iconOpticalHeightScale, 0f)
    }

    @Test
    fun `bottom sheet surface colors stay distinct from screen backgrounds across all themes`() {
        val light = settingsColorsFor(isLight = true, isAmoled = false)
        val amoled = settingsColorsFor(isLight = false, isAmoled = true)
        val dark = settingsColorsFor(isLight = false, isAmoled = false)

        listOf("Light" to light, "AMOLED" to amoled, "Dark" to dark).forEach { (name, colors) ->
            assertNotEquals("$name sheetBackground must differ from theme background", colors.background, colors.sheetBackground)
            assertNotEquals("$name sheetCardContainer must differ from sheetBackground", colors.sheetBackground, colors.sheetCardContainer)
            assertNotEquals("$name sheetButtonContainer must differ from sheetBackground", colors.sheetBackground, colors.sheetButtonContainer)
        }
        assertEquals(3, setOf(light.sheetBackground, amoled.sheetBackground, dark.sheetBackground).size)
    }
}
