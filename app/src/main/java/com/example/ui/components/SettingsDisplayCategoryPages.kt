package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.entity.NavBarStyle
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
                    title = "Appearance",
                    iconRole = AppIconRole.SETTINGS_DISPLAY,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.DISPLAY_THEME_COLORS) },
                    modifier = Modifier.testTag("settings_display_theme_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Motion & Chrome",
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
                    title = "Home & Cards",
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
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current

    val isAmoledMode = themeName.equals("Amoled", ignoreCase = true)

    Column(
        modifier = modifier
    ) {
        NativeThemeSelector(
            selectedTheme = themeName,
            onSelectTheme = onThemeChange
        )

        Spacer(modifier = Modifier.height(SettingsTokens.GroupSpacing))

        ColorPalettePicker(
            selectedId = accentHex,
            onSelectPalette = onAccentChange
        )

        // Top spacing lives INSIDE the animated block so hiding Surface tint in Amoled mode
        // never leaves a doubled 32dp gap or snaps by 16dp.
        SettingsExpandableVisibility(
            visible = !isAmoledMode,
            label = "surface_tint_expand"
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(SettingsTokens.GroupSpacing))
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
        }

        Spacer(modifier = Modifier.height(SettingsTokens.GroupSpacing))

        Column {
            SettingsSectionHeader(text = "Iconography")
            GroupedCard {
                SettingsRow(
                    title = stringResource(id = R.string.settings_icon_style_title),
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
    navBarStyle: String = NavBarStyle.MOCHY_FROSTED.id,
    onNavBarStyleChange: (String) -> Unit = {},
    showHeaderIconCircles: Boolean,
    onShowHeaderIconCirclesChange: (Boolean) -> Unit,
    animationDurationMs: Int,
    onAnimationDurationMsChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    val accent = LocalAccentColor.current
    val activeNavBarStyle = NavBarStyle.fromId(navBarStyle)
    val clampedAnimationMs = animationDurationMs.coerceIn(AppMotion.MinDurationMs, AppMotion.MaxDurationMs)
    var draftAnimationMs by remember(clampedAnimationMs) { mutableStateOf(clampedAnimationMs) }
    val isDefaultAnimationMs = draftAnimationMs == AppMotion.DefaultNormalDurationMs

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        // 0. Navigation Style
        Column {
            SettingsSectionHeader(text = "Navigation")
            GroupedCard {
                SettingsRow(
                    title = NavBarStyle.MOCHY_FROSTED.label,
                    subtitle = "Default floating bottom pill navigation bar",
                    trailing = {
                        SettingsRadioIndicator(
                            selected = activeNavBarStyle == NavBarStyle.MOCHY_FROSTED,
                            colors = settingsColors
                        )
                    },
                    onClick = { onNavBarStyleChange(NavBarStyle.MOCHY_FROSTED.id) },
                    modifier = Modifier.testTag("settings_nav_style_mochy_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = NavBarStyle.RADIAL_ARC.label,
                    subtitle = "Bottom-left expanding dual-arc menu with quick tabs and scrollable screens",
                    trailing = {
                        SettingsRadioIndicator(
                            selected = activeNavBarStyle == NavBarStyle.RADIAL_ARC,
                            colors = settingsColors
                        )
                    },
                    onClick = { onNavBarStyleChange(NavBarStyle.RADIAL_ARC.id) },
                    modifier = Modifier.testTag("settings_nav_style_radial_row")
                )
            }
        }

        // 1. Top Bar
        Column {
            SettingsSectionHeader(text = "Top Bar")
            GroupedCard {
                SettingsRow(
                    title = "Header Icon Circles",
                    subtitle = "Show a circular layer behind top bar icons while keeping icon sizes unchanged",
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
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AnimatedVisibility(
                                visible = !isDefaultAnimationMs,
                                enter = AppMotion.DefaultFadeIn + expandHorizontally(
                                    animationSpec = AppMotion.DefaultIntSizeSpec,
                                    expandFrom = Alignment.End
                                ),
                                exit = AppMotion.DefaultFadeOut + shrinkHorizontally(
                                    animationSpec = AppMotion.DefaultIntSizeSpec,
                                    shrinkTowards = Alignment.End
                                ),
                                label = "animation_speed_reset_visibility"
                            ) {
                                Box(
                                    modifier = Modifier
                                        .padding(end = 6.dp)
                                        .minimumInteractiveComponentSize()
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) {
                                            draftAnimationMs = AppMotion.DefaultNormalDurationMs
                                            AppMotion.updateDurationMs(AppMotion.DefaultNormalDurationMs)
                                            onAnimationDurationMsChange(AppMotion.DefaultNormalDurationMs)
                                        }
                                        .testTag("animation_speed_reset_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(settingsColors.buttonContainer)
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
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
    }
}

@Composable
fun SettingsDisplaySceneDetailsPage(
    sceneDetailsDominantColor: Boolean,
    onSceneDetailsDominantColorChange: (Boolean) -> Unit,
    highQualityJavPhotoset: Boolean,
    onHighQualityJavPhotosetChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settingsColors = rememberSettingsColors()
    LaunchedEffect(context) {
        com.example.ui.components.SceneDetailsCardStylePreferences.hydrate(context)
    }
    val stageCardsEnabled by com.example.ui.components.SceneDetailsCardStylePreferences.stageCardsEnabled
        .collectAsStateWithLifecycle()
    val dominantColorSource by com.example.ui.components.SceneDetailsCardStylePreferences.dominantColorSource
        .collectAsStateWithLifecycle()
    val keepStageCardWhilePlaying by com.example.ui.components.SceneDetailsCardStylePreferences.keepStageCardWhilePlaying
        .collectAsStateWithLifecycle()
    val hidePlayButton by com.example.ui.components.SceneDetailsCardStylePreferences.hidePlayButton
        .collectAsStateWithLifecycle()

    val sourceOptions = com.example.ui.components.DominantColorSource.entries
    val posterLabel = stringResource(id = R.string.settings_scene_details_dominant_source_poster)
    val studioLogoLabel = stringResource(id = R.string.settings_scene_details_dominant_source_studio_logo)
    val sourceTabs = remember(posterLabel, studioLogoLabel) {
        sourceOptions.map { source ->
            when (source) {
                com.example.ui.components.DominantColorSource.POSTER -> posterLabel to AppIconRole.IMAGE
                com.example.ui.components.DominantColorSource.STUDIO_LOGO -> studioLogoLabel to AppIconRole.STUDIO
            }
        }
    }
    val selectedSourceIndex = sourceOptions.indexOf(dominantColorSource).coerceAtLeast(0)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Cover & Badges")
            GroupedCard(colors = settingsColors) {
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

                SettingsDivider(colors = settingsColors)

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
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsDivider(colors = settingsColors)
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
                                        fontSize = 16.sp,
                                        lineHeight = 21.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = settingsColors.textPrimary
                                )
                                Text(
                                    text = stringResource(id = R.string.settings_scene_details_dominant_source_subtitle),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp
                                    ),
                                    color = settingsColors.textSecondary
                                )
                            }
                            SlidingCapsuleTabBar(
                                tabs = sourceTabs,
                                selectedIndex = selectedSourceIndex,
                                onSelectTab = { index ->
                                    sourceOptions.getOrNull(index)?.let { source ->
                                        com.example.ui.components.SceneDetailsCardStylePreferences
                                            .setDominantColorSource(context, source)
                                    }
                                },
                                colors = settingsColors,
                                testTagPrefix = "dominant_source_option",
                                containerColor = settingsColors.background,
                                pillColor = if (settingsColors.isLight) settingsColors.cardContainer else settingsColors.buttonContainer,
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                                testTagForIndex = { idx, _ ->
                                    "dominant_source_option_${sourceOptions[idx].id}"
                                }
                            )
                        }

                        SettingsDivider(colors = settingsColors)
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

                        SettingsDivider(colors = settingsColors)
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
                    }
                }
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

