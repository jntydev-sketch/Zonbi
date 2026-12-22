package com.example.ui.components

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.MaterialYouColorPresets
import com.example.ui.theme.ThemeTintPreferences

/**
 * Colour accent picker combining:
 * - Florid's Dynamic Color (Material You) toggle card for Android 12+
 * - Our app's original horizontal circular swatch bar style (concentric outer ring
 *   in the swatch color separated by a clean cardContainer gap ring) displaying the
 *   exact 8 Florid accent colours
 */
@Composable
fun ColorPalettePicker(
    selectedId: String,
    onSelectPalette: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    remember(context) {
        ThemeTintPreferences.hydrate(context)
        true
    }
    val dominantColorAccentEnabled by ThemeTintPreferences.dominantColorAccentEnabled.collectAsStateWithLifecycle()
    val dynamicColorSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val isDynamicSelected = dynamicColorSupported &&
        selectedId.equals(MaterialYouColorPresets.SYSTEM_DYNAMIC_ID, ignoreCase = true)

    var lastStaticId by remember {
        mutableStateOf(
            if (selectedId.equals(MaterialYouColorPresets.SYSTEM_DYNAMIC_ID, ignoreCase = true)) {
                MaterialYouColorPresets.DEFAULT_ID
            } else {
                MaterialYouColorPresets.getAccentPreset(selectedId).id
            }
        )
    }
    if (!selectedId.equals(MaterialYouColorPresets.SYSTEM_DYNAMIC_ID, ignoreCase = true)) {
        val resolvedStatic = MaterialYouColorPresets.getAccentPreset(selectedId).id
        if (lastStaticId != resolvedStatic) {
            lastStaticId = resolvedStatic
        }
    }

    val presets = MaterialYouColorPresets.FloridColorsList
    val activeStaticPreset = remember(selectedId, lastStaticId) {
        MaterialYouColorPresets.getAccentPreset(
            if (selectedId.equals(MaterialYouColorPresets.SYSTEM_DYNAMIC_ID, ignoreCase = true)) {
                lastStaticId
            } else {
                selectedId
            }
        )
    }
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        // 1. Dynamic Color (Material You) toggle matching Florid
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsSectionHeader(text = stringResource(id = R.string.dynamic_color_section))
            GroupedCard {
                if (dynamicColorSupported) {
                    SettingsRow(
                        title = stringResource(id = R.string.dynamic_color_title),
                        subtitle = stringResource(id = R.string.dynamic_color_subtitle),
                        trailing = {
                            AppSwitch(
                                checked = isDynamicSelected,
                                onCheckedChange = { enabled ->
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectPalette(
                                        if (enabled) MaterialYouColorPresets.SYSTEM_DYNAMIC_ID
                                        else lastStaticId
                                    )
                                },
                                modifier = Modifier.testTag("dynamic_color_switch")
                            )
                        },
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectPalette(
                                if (!isDynamicSelected) MaterialYouColorPresets.SYSTEM_DYNAMIC_ID
                                else lastStaticId
                            )
                        },
                        modifier = Modifier.testTag("dynamic_color_row")
                    )
                } else {
                    SettingsRow(
                        title = stringResource(id = R.string.dynamic_color_unsupported_title),
                        subtitle = stringResource(id = R.string.dynamic_color_unsupported_subtitle),
                        modifier = Modifier.testTag("dynamic_color_unsupported_row")
                    )
                }
            }
        }

        // 2. Original horizontal circular swatch bar populated with Florid's 8 exact colours
        AnimatedVisibility(
            visible = !isDynamicSelected,
            enter = fadeIn(tween(260)) + expandVertically(tween(260)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200))
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                SettingsSectionHeader(text = stringResource(id = R.string.colour_accent_section))

                GroupedCard(animateSize = false) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(scrollState)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        presets.forEach { colorPalette ->
                            val isSelected = activeStaticPreset.id == colorPalette.id
                            val swatchColor = if (settingsColors.isLight) {
                                colorPalette.lightPrimary
                            } else {
                                colorPalette.darkPrimary
                            }

                            ColourAccentSwatchItem(
                                name = colorPalette.name,
                                swatchColor = swatchColor,
                                cardBgColor = settingsColors.cardContainer,
                                isSelected = isSelected,
                                onClick = {
                                    if (!isSelected) {
                                        lastStaticId = colorPalette.id
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelectPalette(colorPalette.id)
                                    }
                                },
                                modifier = Modifier.testTag("palette_item_${colorPalette.id}")
                            )
                        }
                    }
                }
            }
        }

        // 3. Dominant Color Accent toggle (applies Dominant Color palette across the entire app using the active accent)
        GroupedCard(colors = settingsColors) {
            SettingsRow(
                title = stringResource(id = R.string.dominant_color_accent_title),
                subtitle = stringResource(id = R.string.dominant_color_accent_subtitle),
                trailing = {
                    AppSwitch(
                        checked = dominantColorAccentEnabled,
                        onCheckedChange = { enabled ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            ThemeTintPreferences.setDominantColorAccentEnabled(context, enabled)
                        },
                        modifier = Modifier.testTag("dominant_color_accent_switch")
                    )
                },
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    ThemeTintPreferences.setDominantColorAccentEnabled(context, !dominantColorAccentEnabled)
                },
                modifier = Modifier.testTag("dominant_color_accent_row")
            )
        }
    }
}

@Composable
private fun ColourAccentSwatchItem(
    name: String,
    swatchColor: Color,
    cardBgColor: Color,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ringAlpha by animateFloatAsState(
        targetValue = if (isSelected) 1f else 0f,
        animationSpec = SettingsMotion.MicroSpringFloat,
        label = "colour_accent_ring_alpha"
    )
    val innerSize by animateDpAsState(
        targetValue = if (isSelected) 34.dp else 44.dp,
        animationSpec = AppMotion.DefaultDpSpec,
        label = "colour_accent_inner_size"
    )

    Box(
        modifier = modifier
            .size(48.dp)
            .semantics {
                contentDescription = name
                selected = isSelected
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.RadioButton,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        // Outer concentric selection ring in the exact swatch color
        if (ringAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .graphicsLayer { alpha = ringAlpha }
                    .border(
                        width = 2.5.dp,
                        color = swatchColor,
                        shape = CircleShape
                    )
            )
        }

        // Inner gap ring (cardContainer) + crisp solid swatch circle
        Box(
            modifier = Modifier
                .size(if (isSelected) 39.dp else 44.dp)
                .clip(CircleShape)
                .background(if (isSelected) cardBgColor else Color.Transparent),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(innerSize)
                    .clip(CircleShape)
                    .background(swatchColor)
            )
        }
    }
}
