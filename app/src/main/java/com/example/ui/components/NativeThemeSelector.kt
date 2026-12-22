package com.example.ui.components

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.example.R
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.AppIconStyle
import com.example.ui.theme.icons.AppIcons

private data class ThemeModeOption(
    val id: String,
    val title: String
)

/**
 * Mode selector (`Light | Dark | Amoled`) using the same elastic sliding capsule
 * switcher as Surface tint.
 */
@Composable
fun NativeThemeSelector(
    selectedTheme: String,
    onSelectTheme: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    val systemIsDark = isSystemInDarkTheme()

    val lightLabel = stringResource(id = R.string.theme_mode_light)
    val darkLabel = stringResource(id = R.string.theme_mode_dark)
    val amoledLabel = stringResource(id = R.string.theme_mode_amoled)

    val options = remember(lightLabel, darkLabel, amoledLabel) {
        listOf(
            ThemeModeOption(id = "Light", title = lightLabel),
            ThemeModeOption(id = "Dark", title = darkLabel),
            ThemeModeOption(id = "Amoled", title = amoledLabel)
        )
    }

    val normalizedSelected = when {
        selectedTheme.equals("System", ignoreCase = true) -> if (systemIsDark) "Dark" else "Light"
        selectedTheme.equals("Light", ignoreCase = true) -> "Light"
        selectedTheme.equals("Amoled", ignoreCase = true) -> "Amoled"
        else -> "Dark"
    }
    val selectedIndex = options.indexOfFirst {
        it.id.equals(normalizedSelected, ignoreCase = true)
    }.coerceAtLeast(1)

    Column(modifier = modifier.fillMaxWidth()) {
        SettingsSectionHeader(text = stringResource(id = R.string.theme_mode_section))
        SlidingCapsuleTextBar(
            labels = remember(options) { options.map { it.title } },
            selectedIndex = selectedIndex,
            onSelectIndex = { index ->
                options.getOrNull(index)?.let { option ->
                    if (!normalizedSelected.equals(option.id, ignoreCase = true)) {
                        onSelectTheme(option.id)
                    }
                }
            },
            colors = settingsColors,
            testTagPrefix = "theme_mode"
        )
    }
}

/**
 * Icon style selector aligned with the same flat matte SettingsRadioRow design language.
 */
@Composable
fun IconStyleSelector(
    selectedStyle: String,
    onSelectStyle: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    val haptic = LocalHapticFeedback.current
    val activeEnum = AppIconStyle.fromName(selectedStyle)
    val styleOptions = AppIconStyle.entries.filter { it != AppIconStyle.SOLID }

    GroupedCard(modifier = modifier.fillMaxWidth()) {
        styleOptions.forEachIndexed { index, styleOption ->
            if (index > 0) {
                SettingsDivider()
            }
            val isSelected = activeEnum == styleOption
            val labelRes = when (styleOption) {
                AppIconStyle.OUTLINE -> R.string.icon_style_outline
                AppIconStyle.BROKEN -> R.string.icon_style_broken
                AppIconStyle.SOLID -> R.string.icon_style_outline
            }
            SettingsRadioRow(
                title = stringResource(id = labelRes),
                selected = isSelected,
                leadingIcon = AppIcons.resolve(AppIconRole.HOME, styleOption, isActive = false),
                colors = settingsColors,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelectStyle(styleOption.id)
                },
                modifier = Modifier.testTag("icon_style_${styleOption.id.lowercase()}")
            )
        }
    }
}
