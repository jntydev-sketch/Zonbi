package com.example.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.entity.SettingsEntity
import com.example.data.local.entity.parseCustomCatalogNames
import com.example.data.util.HeroModePolicy
import com.example.ui.MainViewModel
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon

private const val HERO_SEARCH_FILTER_THRESHOLD = 8

@Composable
fun SettingsHeroModePage(
    viewModel: MainViewModel,
    currentSettings: SettingsEntity,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val settingsColors = rememberSettingsColors()
    val accent = LocalAccentColor.current

    val allActors by viewModel.allActors.collectAsStateWithLifecycle()
    val allStudios by viewModel.allStudios.collectAsStateWithLifecycle()
    val customPornhubCatalogues by viewModel.customPornhubCatalogues.collectAsStateWithLifecycle()
    val customXhamsterCatalogues by viewModel.customXhamsterCatalogues.collectAsStateWithLifecycle()
    val deletedCatalogIds by viewModel.deletedCatalogIds.collectAsStateWithLifecycle()

    val customCatalogNames = remember(currentSettings.customCatalogNamesJson) {
        parseCustomCatalogNames(currentSettings.customCatalogNamesJson)
    }

    val availableCatalogs = remember(
        allActors,
        allStudios,
        customPornhubCatalogues,
        customXhamsterCatalogues,
        deletedCatalogIds,
        currentSettings.catalogOrder,
        customCatalogNames
    ) {
        HeroModePolicy.buildAvailableCatalogOptions(
            allActors = allActors,
            allStudios = allStudios,
            customPornhubCatalogues = customPornhubCatalogues,
            customXhamsterCatalogues = customXhamsterCatalogues,
            deletedCatalogIds = deletedCatalogIds,
            catalogOrder = currentSettings.catalogOrder,
            customCatalogNames = customCatalogNames
        )
    }
    val validAvailableIds = remember(availableCatalogs) {
        availableCatalogs.mapTo(HashSet(availableCatalogs.size)) { it.id }
    }
    val selectedIds = remember(currentSettings.heroCatalogIds, validAvailableIds) {
        HeroModePolicy.sanitizeSelectedCatalogIds(currentSettings.heroCatalogIds, validAvailableIds)
    }
    val selectedSet = remember(selectedIds) { selectedIds.toHashSet() }
    val selectedCount = selectedIds.size
    val meetsMinimum = selectedCount >= HeroModePolicy.MIN_CATALOGUES
    val isEnabled = currentSettings.heroModeEnabled && meetsMinimum

    var searchQuery by rememberSaveable { mutableStateOf("") }
    val filteredCatalogs = remember(availableCatalogs, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            availableCatalogs
        } else {
            availableCatalogs.filter {
                it.displayTitle.contains(q, ignoreCase = true) ||
                    it.subtitle.contains(q, ignoreCase = true) ||
                    it.badge.contains(q, ignoreCase = true)
            }
        }
    }

    val needMinToast = stringResource(R.string.hero_mode_toast_need_min, HeroModePolicy.MIN_CATALOGUES)
    val keepMinToast = stringResource(R.string.hero_mode_toast_keep_min, HeroModePolicy.MIN_CATALOGUES)

    val handleToggleEnabled: (Boolean) -> Unit = { targetEnabled ->
        if (targetEnabled && !meetsMinimum) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            Toast.makeText(context, needMinToast, Toast.LENGTH_SHORT).show()
        } else {
            val changed = viewModel.setHeroModeEnabled(targetEnabled, validAvailableIds)
            if (targetEnabled && !changed) {
                Toast.makeText(context, needMinToast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val handleToggleCatalog: (String) -> Unit = { catalogId ->
        val updated = viewModel.toggleHeroCatalogSelection(catalogId, validAvailableIds)
        if (!updated) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            Toast.makeText(context, keepMinToast, Toast.LENGTH_SHORT).show()
        } else {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        // 1. Master Hero Mode Toggle
        GroupedCard {
            SettingsRow(
                title = stringResource(R.string.hero_mode_title),
                iconRole = AppIconRole.CAROUSEL,
                trailing = {
                    AppSwitch(
                        checked = isEnabled,
                        onCheckedChange = handleToggleEnabled,
                        modifier = Modifier.testTag("hero_mode_enable_switch")
                    )
                },
                onClick = { handleToggleEnabled(!isEnabled) },
                modifier = Modifier.testTag("hero_mode_enable_row")
            )
        }

        // 2. Catalogue Picker (Minimum 3) — Card Style is always the default and sole layout
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsSectionHeader(
                    text = stringResource(R.string.hero_mode_section_catalogues),
                    modifier = Modifier
                        .weight(1f)
                        .padding(bottom = 0.dp)
                )
                val badgeBg by animateColorAsState(
                    targetValue = if (meetsMinimum) {
                        accent.copy(alpha = if (settingsColors.isLight) 0.14f else 0.22f)
                    } else {
                        settingsColors.buttonContainer
                    },
                    animationSpec = AppMotion.DefaultColorSpec,
                    label = "hero_count_badge_bg"
                )
                val badgeTextColor by animateColorAsState(
                    targetValue = if (meetsMinimum) {
                        if (settingsColors.isLight) accent else Color.White
                    } else {
                        settingsColors.textSecondary
                    },
                    animationSpec = AppMotion.DefaultColorSpec,
                    label = "hero_count_badge_text"
                )
                val countLabel = if (meetsMinimum) {
                    stringResource(R.string.hero_mode_count_selected, selectedCount)
                } else {
                    stringResource(
                        R.string.hero_mode_count_min_progress,
                        selectedCount,
                        HeroModePolicy.MIN_CATALOGUES
                    )
                }
                Box(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .clip(CircleShape)
                        .background(badgeBg)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .testTag("hero_mode_selected_count_badge")
                ) {
                    Text(
                        text = countLabel,
                        color = badgeTextColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }

            SettingsExpandableVisibility(
                visible = availableCatalogs.size > HERO_SEARCH_FILTER_THRESHOLD,
                label = "hero_mode_search_expand"
            ) {
                SettingsCapsuleTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = stringResource(R.string.hero_mode_search_placeholder),
                    colors = settingsColors,
                    leadingIcon = {
                        Icon(
                            imageVector = appIcon(AppIconRole.SEARCH),
                            contentDescription = null,
                            tint = settingsColors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = {
                        AnimatedVisibility(
                            visible = searchQuery.isNotEmpty(),
                            enter = AppMotion.defaultScaleFadeIn(0.8f),
                            exit = AppMotion.defaultScaleFadeOut(0.8f),
                            label = "hero_mode_search_clear_visibility"
                        ) {
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) { searchQuery = "" }
                                    .testTag("hero_mode_search_clear_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = appIcon(AppIconRole.CANCEL_CLOSE),
                                    contentDescription = stringResource(R.string.hero_mode_clear_search),
                                    tint = settingsColors.textSecondary,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .testTag("hero_mode_search_input")
                )
            }

            SettingsExpandableVisibility(
                visible = availableCatalogs.size < HeroModePolicy.MIN_CATALOGUES,
                label = "hero_mode_min_warning_expand"
            ) {
                GroupedCard(
                    modifier = Modifier.padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = SettingsTokens.RowHorizontalPadding,
                                vertical = SettingsTokens.RowVerticalPadding
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = appIcon(AppIconRole.WARNING),
                            contentDescription = null,
                            tint = settingsColors.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource(
                                R.string.hero_mode_not_enough_catalogues,
                                HeroModePolicy.MIN_CATALOGUES
                            ),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 13.5.sp,
                                lineHeight = 18.sp
                            ),
                            color = settingsColors.textSecondary
                        )
                    }
                }
            }

            val showFilteredEmpty = filteredCatalogs.isEmpty() && searchQuery.isNotBlank()
            AnimatedContent(
                targetState = when {
                    filteredCatalogs.isNotEmpty() -> 1
                    showFilteredEmpty -> 2
                    else -> 0
                },
                transitionSpec = {
                    (AppMotion.DefaultFadeIn togetherWith AppMotion.DefaultFadeOut) using SizeTransform(
                        clip = true,
                        sizeAnimationSpec = { _, _ -> AppMotion.DefaultIntSizeSpec }
                    )
                },
                label = "hero_catalogs_content_swap"
            ) { state ->
                when (state) {
                    1 -> GroupedCard {
                        filteredCatalogs.forEachIndexed { index, option ->
                            val isSelected = option.id in selectedSet
                            SettingsRow(
                                title = option.displayTitle,
                                subtitle = option.subtitle,
                                trailing = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(settingsColors.buttonContainer)
                                                .padding(horizontal = 8.dp, vertical = 3.dp)
                                        ) {
                                            Text(
                                                text = option.badge,
                                                color = settingsColors.textSecondary,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1
                                            )
                                        }
                                        SettingsRadioIndicator(
                                            selected = isSelected,
                                            colors = settingsColors
                                        )
                                    }
                                },
                                onClick = { handleToggleCatalog(option.id) },
                                modifier = Modifier.testTag("hero_catalog_row_${option.id}")
                            )
                            if (index < filteredCatalogs.lastIndex) {
                                SettingsDivider()
                            }
                        }
                    }
                    2 -> GroupedCard {
                        Text(
                            text = stringResource(R.string.hero_mode_empty_filtered, searchQuery.trim()),
                            color = settingsColors.textSecondary,
                            fontSize = 14.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = SettingsTokens.RowHorizontalPadding,
                                    vertical = 20.dp
                                )
                        )
                    }
                }
            }
        }
    }
}
