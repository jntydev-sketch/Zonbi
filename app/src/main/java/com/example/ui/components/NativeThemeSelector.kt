package com.example.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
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
 * Mode selector matching Florid's theme modes (System, Light, Dark) inside the
 * flat matte grouped radio-check card style.
 */
@Composable
fun NativeThemeSelector(
    selectedTheme: String,
    onSelectTheme: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    val haptic = LocalHapticFeedback.current

    val options = listOf(
        ThemeModeOption(id = "System", title = stringResource(id = R.string.theme_mode_system)),
        ThemeModeOption(id = "Light", title = stringResource(id = R.string.theme_mode_light)),
        ThemeModeOption(id = "Dark", title = stringResource(id = R.string.theme_mode_dark))
    )

    // Treat legacy "Amoled" saved preference as Dark since Florid Dark is pure #000000.
    val normalizedSelected = if (selectedTheme.equals("Amoled", ignoreCase = true)) {
        "Dark"
    } else {
        selectedTheme
    }

    Column(modifier = modifier.fillMaxWidth()) {
        SettingsSectionHeader(text = stringResource(id = R.string.theme_mode_section))
        GroupedCard {
            options.forEachIndexed { index, option ->
                if (index > 0) {
                    SettingsDivider()
                }
                val isSelected = normalizedSelected.equals(option.id, ignoreCase = true)
                SettingsRadioRow(
                    title = option.title,
                    selected = isSelected,
                    colors = settingsColors,
                    onClick = {
                        if (!isSelected) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectTheme(option.id)
                        }
                    },
                    modifier = Modifier.testTag("theme_mode_${option.id.lowercase()}")
                )
            }
        }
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
