package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.entity.SettingsEntity
import com.example.ui.SettingsSection
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.appScreenBackground
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.AppIconStyle
import com.example.ui.theme.icons.appIcon
import kotlin.math.roundToInt

@Composable
fun SettingsDisplayHub(
    currentSettings: SettingsEntity,
    onNavigateTo: (SettingsSection) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "App-Wide")
            GroupedCard {
                SettingsRow(
                    title = "Theme & Colors",
                    iconRole = AppIconRole.BRUSH_ADJUST,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.DISPLAY_THEME_COLORS) },
                    modifier = Modifier.testTag("settings_display_theme_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Navigation & Motion",
                    iconRole = AppIconRole.TUNE,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.DISPLAY_NAVIGATION_MOTION) },
                    modifier = Modifier.testTag("settings_display_navigation_row")
                )
            }
        }

        Column {
            SettingsSectionHeader(text = "Screens & Interfaces")
            GroupedCard {
                SettingsRow(
                    title = "Home Screen",
                    iconRole = AppIconRole.HOME,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.DISPLAY_HOME) },
                    modifier = Modifier.testTag("settings_display_home_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Scene Details",
                    iconRole = AppIconRole.MOVIE,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.DISPLAY_SCENE_DETAILS) },
                    modifier = Modifier.testTag("settings_display_scene_details_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Video Player",
                    iconRole = AppIconRole.VIDEOCAM,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.DISPLAY_VIDEO_PLAYER) },
                    modifier = Modifier.testTag("settings_display_video_player_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Directory",
                    iconRole = AppIconRole.DIRECTORY,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.DISPLAY_DIRECTORY) },
                    modifier = Modifier.testTag("settings_display_directory_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Kanime",
                    iconRole = AppIconRole.PLAY,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.DISPLAY_KANIME) },
                    modifier = Modifier.testTag("settings_display_kanime_row")
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsDisplayThemeColorsPage(
    themeName: String,
    onThemeChange: (String) -> Unit,
    accentHex: String,
    onAccentChange: (String) -> Unit,
    iconStyle: String,
    onIconStyleChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    var showIconStyleDialog by remember { mutableStateOf(false) }
    val parsedIconStyleEnum = AppIconStyle.fromName(iconStyle)
    val activeIconStyleEnum = if (parsedIconStyleEnum == AppIconStyle.SOLID) {
        AppIconStyle.OUTLINE
    } else {
        parsedIconStyleEnum
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    remember(context) {
        com.example.ui.theme.ThemeTintPreferences.hydrate(context)
        true
    }
    val tintStrength by com.example.ui.theme.ThemeTintPreferences.tintStrength.collectAsState()
    val dominantColorAccentEnabled by com.example.ui.theme.ThemeTintPreferences.dominantColorAccentEnabled.collectAsState()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        ThemeSurfacePreviewCard(
            tintStrength = tintStrength,
            settingsColors = settingsColors
        )

        NativeThemeSelector(
            selectedTheme = themeName,
            onSelectTheme = onThemeChange
        )

        ColorPalettePicker(
            selectedId = accentHex,
            onSelectPalette = onAccentChange
        )

        SettingsExpandableVisibility(
            visible = !dominantColorAccentEnabled,
            label = "surface_tint_expand"
        ) {
            SurfaceTintStrengthSelector(
                selectedStrength = tintStrength,
                settingsColors = settingsColors,
                onSelectStrength = { strength ->
                    if (tintStrength != strength) {
                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        com.example.ui.theme.ThemeTintPreferences.setTintStrength(context, strength)
                    }
                }
            )
        }

        if (dominantColorAccentEnabled) {
            SettingsFooterCaption(
                text = stringResource(id = R.string.dominant_color_accent_tint_note),
                modifier = Modifier.padding(top = 0.dp)
            )
        }

        Column {
            SettingsSectionHeader(text = "Iconography")
            GroupedCard {
                SettingsRow(
                    title = stringResource(id = R.string.settings_icon_style_title),
                    subtitle = "Choose outline or broken icon stroke style across the app",
                    trailing = {
                        SettingsValueChevron(
                            value = activeIconStyleEnum.label,
                            colors = settingsColors
                        )
                    },
                    onClick = { showIconStyleDialog = true },
                    modifier = Modifier.testTag("settings_icon_style_row")
                )
            }
        }
    }

    if (showIconStyleDialog) {
        SettingsModalBottomSheet(
            title = stringResource(id = R.string.settings_icon_style_title),
            subtitle = "Choose the icon library style across the app",
            onDismissRequest = { showIconStyleDialog = false },
            colors = settingsColors,
            modifier = Modifier.testTag("icon_style_picker_dialog")
        ) {
            val animatedDismiss = LocalBottomSheetDismiss.current ?: { showIconStyleDialog = false }
            IconStyleSelector(
                selectedStyle = iconStyle,
                onSelectStyle = { selected ->
                    onIconStyleChange(selected)
                    animatedDismiss()
                }
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = animatedDismiss,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = settingsColors.buttonContainer,
                    contentColor = settingsColors.textPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(
                    text = "Done",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.5.sp
                )
            }
        }
    }
}

@Composable
fun SettingsDisplayNavigationMotionPage(
    showHeaderIconCircles: Boolean,
    onShowHeaderIconCirclesChange: (Boolean) -> Unit,
    animationDurationMs: Int,
    onAnimationDurationMsChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    val accent = LocalAccentColor.current
    val clampedAnimationMs = animationDurationMs.coerceIn(AppMotion.MinDurationMs, AppMotion.MaxDurationMs)
    var draftAnimationMs by remember(clampedAnimationMs) { mutableStateOf(clampedAnimationMs) }
    val isDefaultAnimationMs = draftAnimationMs == AppMotion.DefaultNormalDurationMs

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        // 1. Navigation Bar Style
        Column {
            SettingsSectionHeader(text = stringResource(id = R.string.nav_bar_style_section))
            GroupedCard {
                SettingsRow(
                    title = stringResource(id = R.string.nav_bar_style_mochy_title),
                    subtitle = stringResource(id = R.string.nav_bar_style_mochy_subtitle),
                    trailing = {
                        SettingsRadioIndicator(
                            selected = true,
                            colors = settingsColors
                        )
                    },
                    modifier = Modifier.testTag("navbar_style_mochy_frosted_row")
                )
            }
            SettingsFooterCaption(
                text = stringResource(id = R.string.nav_bar_style_mochy_fixed_note)
            )
        }

        // 2. Top Bar
        Column {
            SettingsSectionHeader(text = "Top Bar")
            GroupedCard {
                SettingsRow(
                    title = "Header Icon Circles",
                    subtitle = "Show circular backgrounds behind top bar icons across all screens",
                    trailing = {
                        AppSwitch(
                            checked = showHeaderIconCircles,
                            onCheckedChange = onShowHeaderIconCirclesChange,
                            modifier = Modifier.testTag("header_icon_circles_switch")
                        )
                    },
                    onClick = { onShowHeaderIconCirclesChange(!showHeaderIconCircles) },
                    modifier = Modifier.testTag("settings_header_icon_circles_row")
                )
            }
        }

        // 3. Animation & Transition Speed
        Column {
            SettingsSectionHeader(text = "Animation & Transitions")
            GroupedCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Animation & Transition Speed",
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = 16.sp,
                                    lineHeight = 21.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = settingsColors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (isDefaultAnimationMs) {
                                    "Default normal speed (${AppMotion.DefaultNormalDurationMs} ms)"
                                } else {
                                    "Custom transition duration"
                                },
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp
                                ),
                                color = settingsColors.textSecondary
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!isDefaultAnimationMs) {
                                Box(
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(CircleShape)
                                        .background(settingsColors.buttonContainer)
                                        .clickable {
                                            draftAnimationMs = AppMotion.DefaultNormalDurationMs
                                            AppMotion.updateDurationMs(AppMotion.DefaultNormalDurationMs)
                                            onAnimationDurationMsChange(AppMotion.DefaultNormalDurationMs)
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                        .testTag("animation_speed_reset_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Reset",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.sp
                                        ),
                                        color = settingsColors.textPrimary
                                    )
                                }
                            }

                            Text(
                                text = "$draftAnimationMs ms",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.5.sp
                                ),
                                color = accent,
                                modifier = Modifier.testTag("animation_speed_ms_value")
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp)
                    ) {
                        SmoothFluidSlider(
                            value = draftAnimationMs.toFloat(),
                            onValueChange = { rawValue ->
                                val roundedMs = ((rawValue.roundToInt() + 5) / 10 * 10)
                                    .coerceIn(AppMotion.MinDurationMs, AppMotion.MaxDurationMs)
                                draftAnimationMs = roundedMs
                                AppMotion.updateDurationMs(roundedMs)
                            },
                            onValueChangeFinished = {
                                if (draftAnimationMs != clampedAnimationMs) {
                                    onAnimationDurationMsChange(draftAnimationMs)
                                }
                            },
                            valueRange = AppMotion.MinDurationMs.toFloat()..AppMotion.MaxDurationMs.toFloat(),
                            activeColor = accent,
                            inactiveTrackColor = settingsColors.divider.copy(alpha = 0.25f),
                            trackHeight = 7.dp,
                            thumbDiameter = 18.dp,
                            expandedThumbDiameter = 22.dp,
                            testTag = "animation_speed_ms_slider",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${AppMotion.MinDurationMs} ms",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = settingsColors.textSecondary
                        )
                        Text(
                            text = "${AppMotion.DefaultNormalDurationMs} ms (Default)",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.sp,
                                fontWeight = if (isDefaultAnimationMs) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = if (isDefaultAnimationMs) settingsColors.textPrimary else settingsColors.textSecondary
                        )
                        Text(
                            text = "${AppMotion.MaxDurationMs} ms",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = settingsColors.textSecondary
                        )
                    }
                }
            }
            SettingsFooterCaption(
                text = "Controls the global animation and screen transition duration in milliseconds across the entire app."
            )
        }
    }
}

@Composable
fun SettingsDisplayHomePage(
    hideHomeCatalogSortLabels: Boolean,
    onHideHomeCatalogSortLabelsChange: (Boolean) -> Unit,
    adaptiveCoverAspectRatio: Boolean,
    onAdaptiveCoverAspectRatioChange: (Boolean) -> Unit,
    edgeEffectEnabled: Boolean,
    onEdgeEffectEnabledChange: (Boolean) -> Unit,
    showSceneDurationBadge: Boolean,
    onShowSceneDurationBadgeChange: (Boolean) -> Unit,
    heroModeEnabled: Boolean = false,
    heroCatalogCount: Int = 0,
    onOpenHeroMode: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        if (onOpenHeroMode != null) {
            Column {
                SettingsSectionHeader(text = stringResource(id = R.string.hero_mode_section_home_banner))
                val isHeroOn = heroModeEnabled && heroCatalogCount >= com.example.data.util.HeroModePolicy.MIN_CATALOGUES
                GroupedCard {
                    SettingsRow(
                        title = stringResource(id = R.string.hero_mode_title),
                        iconRole = AppIconRole.CAROUSEL,
                        trailing = {
                            SettingsValueChevron(
                                value = stringResource(
                                    id = if (isHeroOn) R.string.hero_mode_status_on else R.string.hero_mode_status_off
                                ),
                                colors = settingsColors
                            )
                        },
                        onClick = onOpenHeroMode,
                        modifier = Modifier.testTag("settings_display_home_hero_mode_row")
                    )
                }
            }
        }

        Column {
            SettingsSectionHeader(text = "Catalogue Headers")
            GroupedCard {
                SettingsRow(
                    title = "Hide Sort Labels on Home",
                    subtitle = "Hide \"Latest\", \"Trending\", and sort labels from catalogue titles on Home",
                    trailing = {
                        AppSwitch(
                            checked = hideHomeCatalogSortLabels,
                            onCheckedChange = onHideHomeCatalogSortLabelsChange,
                            modifier = Modifier.testTag("hide_home_sort_labels_switch")
                        )
                    },
                    onClick = { onHideHomeCatalogSortLabelsChange(!hideHomeCatalogSortLabels) },
                    modifier = Modifier.testTag("hide_home_sort_labels_row")
                )
            }
        }

        Column {
            SettingsSectionHeader(text = "Scene Cards")
            GroupedCard {
                SettingsRow(
                    title = "Adaptive Cover Aspect Ratio",
                    subtitle = "Match cover images' natural dimensions and smoothly transition to 16:9 during video playback",
                    trailing = {
                        AppSwitch(
                            checked = adaptiveCoverAspectRatio,
                            onCheckedChange = onAdaptiveCoverAspectRatioChange,
                            modifier = Modifier.testTag("adaptive_cover_aspect_ratio_switch")
                        )
                    },
                    onClick = { onAdaptiveCoverAspectRatioChange(!adaptiveCoverAspectRatio) }
                )

                SettingsDivider()

                SettingsRow(
                    title = "Edge Effect",
                    subtitle = "Add a soft, thin edge frame around cards",
                    trailing = {
                        AppSwitch(
                            checked = edgeEffectEnabled,
                            onCheckedChange = onEdgeEffectEnabledChange,
                            modifier = Modifier.testTag("edge_effect_switch")
                        )
                    },
                    onClick = { onEdgeEffectEnabledChange(!edgeEffectEnabled) }
                )

                SettingsDivider()

                SettingsRow(
                    title = stringResource(id = R.string.settings_scene_duration_badge_title),
                    subtitle = stringResource(id = R.string.settings_scene_duration_badge_subtitle),
                    trailing = {
                        AppSwitch(
                            checked = showSceneDurationBadge,
                            onCheckedChange = onShowSceneDurationBadgeChange,
                            modifier = Modifier.testTag("scene_duration_badge_switch")
                        )
                    },
                    onClick = { onShowSceneDurationBadgeChange(!showSceneDurationBadge) },
                    modifier = Modifier.testTag("settings_scene_duration_badge_row")
                )
            }
        }
    }
}

@Composable
fun SettingsDisplaySceneDetailsPage(
    logoOnDetails: Boolean,
    onLogoOnDetailsChange: (Boolean) -> Unit,
    showSavedPerformerHeartBadge: Boolean,
    onShowSavedPerformerHeartBadgeChange: (Boolean) -> Unit,
    sceneDetailsDominantColor: Boolean,
    onSceneDetailsDominantColorChange: (Boolean) -> Unit,
    highQualityJavPhotoset: Boolean,
    onHighQualityJavPhotosetChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Cover & Badges")
            GroupedCard {
                SettingsRow(
                    title = stringResource(id = R.string.settings_logo_on_details_title),
                    subtitle = stringResource(id = R.string.settings_logo_on_details_subtitle),
                    trailing = {
                        AppSwitch(
                            checked = logoOnDetails,
                            onCheckedChange = onLogoOnDetailsChange,
                            modifier = Modifier.testTag("logo_on_details_switch")
                        )
                    },
                    onClick = { onLogoOnDetailsChange(!logoOnDetails) },
                    modifier = Modifier.testTag("settings_logo_on_details_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Saved Performer Heart Badge",
                    subtitle = "Show a heart badge on performer circles in Scene Details when saved in favorites",
                    trailing = {
                        AppSwitch(
                            checked = showSavedPerformerHeartBadge,
                            onCheckedChange = onShowSavedPerformerHeartBadgeChange,
                            modifier = Modifier.testTag("saved_performer_heart_badge_switch")
                        )
                    },
                    onClick = { onShowSavedPerformerHeartBadgeChange(!showSavedPerformerHeartBadge) },
                    modifier = Modifier.testTag("settings_saved_performer_heart_badge_row")
                )

                val context = LocalContext.current
                androidx.compose.runtime.LaunchedEffect(context) {
                    com.example.ui.components.SceneDetailsCardStylePreferences.hydrate(context)
                }
                val stageCardsEnabled by com.example.ui.components.SceneDetailsCardStylePreferences.stageCardsEnabled
                    .collectAsStateWithLifecycle()
                val dominantColorSource by com.example.ui.components.SceneDetailsCardStylePreferences.dominantColorSource
                    .collectAsStateWithLifecycle()
                val keepStageCardWhilePlaying by com.example.ui.components.SceneDetailsCardStylePreferences.keepStageCardWhilePlaying
                    .collectAsStateWithLifecycle()
                val dominantPlayButtonEnabled by com.example.ui.components.SceneDetailsCardStylePreferences.dominantPlayButtonEnabled
                    .collectAsStateWithLifecycle()
                val hidePlayButton by com.example.ui.components.SceneDetailsCardStylePreferences.hidePlayButton
                    .collectAsStateWithLifecycle()

                SettingsDivider()

                SettingsRow(
                    title = stringResource(id = R.string.settings_scene_details_hide_play_button_title),
                    subtitle = stringResource(id = R.string.settings_scene_details_hide_play_button_subtitle),
                    trailing = {
                        AppSwitch(
                            checked = hidePlayButton,
                            onCheckedChange = { next ->
                                com.example.ui.components.SceneDetailsCardStylePreferences
                                    .setHidePlayButton(context, next)
                            },
                            modifier = Modifier.testTag("scene_details_hide_play_button_switch")
                        )
                    },
                    onClick = {
                        com.example.ui.components.SceneDetailsCardStylePreferences
                            .setHidePlayButton(context, !hidePlayButton)
                    },
                    modifier = Modifier.testTag("settings_scene_details_hide_play_button_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = stringResource(id = R.string.settings_scene_details_dominant_color_title),
                    subtitle = stringResource(id = R.string.settings_scene_details_dominant_color_subtitle),
                    trailing = {
                        AppSwitch(
                            checked = sceneDetailsDominantColor,
                            onCheckedChange = onSceneDetailsDominantColorChange,
                            modifier = Modifier.testTag("scene_details_dominant_color_switch")
                        )
                    },
                    onClick = { onSceneDetailsDominantColorChange(!sceneDetailsDominantColor) },
                    modifier = Modifier.testTag("settings_scene_details_dominant_color_row")
                )

                SettingsExpandableVisibility(
                    visible = sceneDetailsDominantColor,
                    label = "scene_details_stage_cards_expand"
                ) {
                    Column {
                        SettingsDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = SettingsTokens.RowHorizontalPadding, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(id = R.string.settings_scene_details_dominant_source_title),
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = rememberSettingsColors().textPrimary
                                )
                                Text(
                                    text = stringResource(id = R.string.settings_scene_details_dominant_source_subtitle),
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                    color = rememberSettingsColors().textSecondary
                                )
                            }
                            val settingsColors = rememberSettingsColors()
                            val colorScheme = MaterialTheme.colorScheme
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(CircleShape)
                                    .background(settingsColors.buttonContainer)
                                    .padding(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                com.example.ui.components.DominantColorSource.entries.forEach { source ->
                                    val isSelected = dominantColorSource == source
                                    val pillBg by androidx.compose.animation.animateColorAsState(
                                        targetValue = if (isSelected) colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent,
                                        animationSpec = AppMotion.DefaultColorSpec,
                                        label = "dominant_source_pill_bg_${source.id}"
                                    )
                                    val pillText by androidx.compose.animation.animateColorAsState(
                                        targetValue = if (isSelected) colorScheme.onPrimary else settingsColors.textSecondary,
                                        animationSpec = AppMotion.DefaultColorSpec,
                                        label = "dominant_source_pill_text_${source.id}"
                                    )
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 40.dp)
                                            .clip(CircleShape)
                                            .background(pillBg)
                                            .clickable {
                                                com.example.ui.components.SceneDetailsCardStylePreferences
                                                    .setDominantColorSource(context, source)
                                            }
                                            .padding(horizontal = 12.dp, vertical = 8.dp)
                                            .testTag("dominant_source_option_${source.id}"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = stringResource(
                                                id = when (source) {
                                                    com.example.ui.components.DominantColorSource.POSTER ->
                                                        R.string.settings_scene_details_dominant_source_poster
                                                    com.example.ui.components.DominantColorSource.STUDIO_LOGO ->
                                                        R.string.settings_scene_details_dominant_source_studio_logo
                                                }
                                            ),
                                            color = pillText,
                                            fontSize = 13.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }

                        SettingsDivider()
                        SettingsRow(
                            title = stringResource(id = R.string.settings_scene_details_stage_cards_title),
                            subtitle = stringResource(id = R.string.settings_scene_details_stage_cards_subtitle),
                            trailing = {
                                AppSwitch(
                                    checked = stageCardsEnabled,
                                    onCheckedChange = { next ->
                                        com.example.ui.components.SceneDetailsCardStylePreferences
                                            .setStageCardsEnabled(context, next)
                                    },
                                    modifier = Modifier.testTag("scene_details_stage_cards_switch")
                                )
                            },
                            onClick = {
                                com.example.ui.components.SceneDetailsCardStylePreferences
                                    .setStageCardsEnabled(context, !stageCardsEnabled)
                            },
                            modifier = Modifier.testTag("settings_scene_details_stage_cards_row")
                        )

                        SettingsDivider()
                        SettingsRow(
                            title = stringResource(id = R.string.settings_scene_details_keep_card_playing_title),
                            subtitle = stringResource(id = R.string.settings_scene_details_keep_card_playing_subtitle),
                            trailing = {
                                AppSwitch(
                                    checked = keepStageCardWhilePlaying,
                                    onCheckedChange = { next ->
                                        com.example.ui.components.SceneDetailsCardStylePreferences
                                            .setKeepStageCardWhilePlaying(context, next)
                                    },
                                    modifier = Modifier.testTag("scene_details_keep_card_playing_switch")
                                )
                            },
                            onClick = {
                                com.example.ui.components.SceneDetailsCardStylePreferences
                                    .setKeepStageCardWhilePlaying(context, !keepStageCardWhilePlaying)
                            },
                            modifier = Modifier.testTag("settings_scene_details_keep_card_playing_row")
                        )

                        SettingsDivider()
                        SettingsRow(
                            title = stringResource(id = R.string.settings_scene_details_dominant_play_button_title),
                            subtitle = stringResource(id = R.string.settings_scene_details_dominant_play_button_subtitle),
                            trailing = {
                                AppSwitch(
                                    checked = dominantPlayButtonEnabled,
                                    onCheckedChange = { next ->
                                        com.example.ui.components.SceneDetailsCardStylePreferences
                                            .setDominantPlayButtonEnabled(context, next)
                                    },
                                    modifier = Modifier.testTag("scene_details_dominant_play_button_switch")
                                )
                            },
                            onClick = {
                                com.example.ui.components.SceneDetailsCardStylePreferences
                                    .setDominantPlayButtonEnabled(context, !dominantPlayButtonEnabled)
                            },
                            modifier = Modifier.testTag("settings_scene_details_dominant_play_button_row")
                        )
                    }
                }
            }
            val globalAccentCtx = LocalContext.current
            remember(globalAccentCtx) {
                com.example.ui.theme.ThemeTintPreferences.hydrate(globalAccentCtx)
                true
            }
            val globalDominantAccent by com.example.ui.theme.ThemeTintPreferences.dominantColorAccentEnabled
                .collectAsStateWithLifecycle()
            if (globalDominantAccent) {
                SettingsFooterCaption(
                    text = stringResource(id = R.string.dominant_color_accent_scene_note)
                )
            }
        }

        Column {
            SettingsSectionHeader(text = "Photoset & Gallery")
            GroupedCard {
                SettingsRow(
                    title = "High Quality JAV Photoset",
                    subtitle = "Load original full-resolution DMM photos directly in Scene Details and Photoset",
                    trailing = {
                        AppSwitch(
                            checked = highQualityJavPhotoset,
                            onCheckedChange = onHighQualityJavPhotosetChange,
                            modifier = Modifier.testTag("high_quality_jav_photoset_switch")
                        )
                    },
                    onClick = { onHighQualityJavPhotosetChange(!highQualityJavPhotoset) }
                )
            }
        }
    }
}

@Composable
fun SettingsDisplayVideoPlayerPage(
    enableVideoPlayerGestures: Boolean,
    onEnableVideoPlayerGesturesChange: (Boolean) -> Unit,
    lockInlinePlayerPortrait: Boolean,
    onLockInlinePlayerPortraitChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Controls & Orientation")
            GroupedCard {
                SettingsRow(
                    title = "Player Gestures",
                    subtitle = "Control volume and brightness via vertical swipes in the video overlay player",
                    trailing = {
                        AppSwitch(
                            checked = enableVideoPlayerGestures,
                            onCheckedChange = onEnableVideoPlayerGesturesChange,
                            modifier = Modifier.testTag("player_gestures_switch")
                        )
                    },
                    onClick = { onEnableVideoPlayerGesturesChange(!enableVideoPlayerGestures) }
                )

                SettingsDivider()

                SettingsRow(
                    title = "Lock Card Player Orientation",
                    subtitle = "Keep portrait lock during inline card playback while allowing fullscreen landscape",
                    trailing = {
                        AppSwitch(
                            checked = lockInlinePlayerPortrait,
                            onCheckedChange = onLockInlinePlayerPortraitChange,
                            modifier = Modifier.testTag("lock_inline_player_portrait_switch")
                        )
                    },
                    onClick = { onLockInlinePlayerPortraitChange(!lockInlinePlayerPortrait) }
                )
            }
        }
    }
}

@Composable
fun SettingsDisplayDirectoryPage(
    showManagementCards: Boolean,
    onShowManagementCardsChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Actors & Studios")
            GroupedCard {
                SettingsRow(
                    title = "Cards Layout",
                    subtitle = "Display cards for Actors and Studios management",
                    trailing = {
                        AppSwitch(
                            checked = showManagementCards,
                            onCheckedChange = onShowManagementCardsChange,
                            modifier = Modifier.testTag("cards_management_switch")
                        )
                    },
                    onClick = { onShowManagementCardsChange(!showManagementCards) }
                )
            }
        }
    }
}

@Composable
fun SettingsDisplayKanimePage(
    showKanimeCatalogIcons: Boolean,
    onShowKanimeCatalogIconsChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Catalogues")
            GroupedCard {
                SettingsRow(
                    title = stringResource(id = R.string.settings_kanime_catalog_icons_title),
                    subtitle = stringResource(id = R.string.settings_kanime_catalog_icons_subtitle),
                    trailing = {
                        AppSwitch(
                            checked = showKanimeCatalogIcons,
                            onCheckedChange = onShowKanimeCatalogIconsChange,
                            modifier = Modifier.testTag("kanime_catalog_icons_switch")
                        )
                    },
                    onClick = { onShowKanimeCatalogIconsChange(!showKanimeCatalogIcons) },
                    modifier = Modifier.testTag("settings_kanime_catalog_icons_row")
                )
            }
        }
    }
}

@Composable
private fun ThemeSurfacePreviewCard(
    tintStrength: com.example.ui.theme.SurfaceTintStrength,
    settingsColors: SettingsColors,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val outerShape = androidx.compose.foundation.shape.RoundedCornerShape(SettingsTokens.CardRadius)
    val innerShape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)

    val florid = com.example.ui.theme.LocalFloridColors.current

    Column(modifier = modifier.fillMaxWidth()) {
        SettingsSectionHeader(text = stringResource(id = R.string.theme_preview_section))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(outerShape)
                .appScreenBackground(settingsColors.background)
                .testTag("theme_live_preview_card")
        ) {
            if (florid.isDominantAccent) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(florid.headerColor)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(id = R.string.dominant_color_accent_title),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp
                        ),
                        color = florid.foreground.copy(alpha = 0.90f),
                        maxLines = 1
                    )
                }
            }
            Box(modifier = Modifier.padding(14.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(innerShape)
                        .background(settingsColors.cardContainer)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f).padding(end = 10.dp)
                        ) {
                            Icon(
                                imageVector = appIcon(AppIconRole.BRUSH_ADJUST),
                                contentDescription = null,
                                tint = settingsColors.textPrimary,
                                modifier = Modifier.size(SettingsTokens.IconSize)
                            )
                            Column {
                                Text(
                                    text = stringResource(id = R.string.theme_preview_title),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = settingsColors.textPrimary
                                )
                                Text(
                                    text = if (florid.isDominantAccent) {
                                        "Dominant Accent"
                                    } else {
                                        "${stringResource(id = R.string.theme_preview_subtitle)} · ${tintStrength.label}"
                                    },
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 12.5.sp
                                    ),
                                    color = settingsColors.textSecondary
                                )
                            }
                        }

                        AppSwitch(
                            checked = true,
                            onCheckedChange = null,
                            enabled = true
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PreviewToneChip(
                            label = stringResource(id = R.string.theme_preview_chip_bg),
                            swatchColor = if (florid.isDominantAccent) florid.headerColor else settingsColors.background,
                            textColor = if (florid.isDominantAccent) florid.foreground else settingsColors.textSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        PreviewToneChip(
                            label = stringResource(id = R.string.theme_preview_chip_card),
                            swatchColor = settingsColors.buttonContainer,
                            textColor = settingsColors.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        PreviewToneChip(
                            label = stringResource(id = R.string.theme_preview_chip_accent),
                            swatchColor = colorScheme.primary,
                            textColor = colorScheme.onPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewToneChip(
    label: String,
    swatchColor: androidx.compose.ui.graphics.Color,
    textColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(CircleShape)
            .background(swatchColor),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = textColor,
            maxLines = 1
        )
    }
}

@Composable
private fun SurfaceTintStrengthSelector(
    selectedStrength: com.example.ui.theme.SurfaceTintStrength,
    settingsColors: SettingsColors,
    onSelectStrength: (com.example.ui.theme.SurfaceTintStrength) -> Unit,
    modifier: Modifier = Modifier
) {
    val options = com.example.ui.theme.SurfaceTintStrength.entries
    val selectedIndex = options.indexOf(selectedStrength).coerceAtLeast(0)

    Column(modifier = modifier.fillMaxWidth()) {
        SettingsSectionHeader(text = stringResource(id = R.string.surface_tint_section))
        SlidingCapsuleTextBar(
            labels = remember(options) { options.map { it.label } },
            selectedIndex = selectedIndex,
            onSelectIndex = { index ->
                options.getOrNull(index)?.let(onSelectStrength)
            },
            colors = settingsColors,
            testTagPrefix = "surface_tint"
        )
        SettingsFooterCaption(text = stringResource(id = R.string.surface_tint_caption))
    }
}

