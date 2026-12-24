package com.example.ui.screens

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.data.local.entity.defaultStudioLogoConfigFor
import com.example.data.local.entity.normalizeStudioConfigKey
import com.example.data.util.SceneDurationOverlayPolicy
import com.example.data.util.SceneReleasePolicy
import com.example.network.CoverImageResolver
import com.example.network.PornhubScraper
import com.example.network.StashDbApiService
import com.example.network.StashScene
import com.example.network.VideoResolvers
import com.example.network.XhamsterCatalogScraper
import com.example.network.isPornhubCatalogScene
import com.example.network.isXhamsterCatalogScene
import com.example.ui.MainViewModel
import com.example.ui.ScreenState
import com.example.ui.components.AppMotion
import com.example.ui.components.GroupedCard
import com.example.ui.components.LocalBottomSheetDismiss
import com.example.ui.components.LocalSavedSceneLookup
import com.example.ui.components.SavedSceneBookmarkBadge
import com.example.ui.components.ScrollToTopButton
import com.example.ui.components.scrollToTopAndReset
import com.example.ui.components.SettingsBottomSheetOptionRow
import com.example.ui.components.SettingsCircleIconButton
import com.example.ui.components.SettingsColors
import com.example.ui.components.SettingsConfirmBottomSheet
import com.example.ui.components.SettingsDivider
import com.example.ui.components.SettingsModalBottomSheet
import com.example.ui.components.SettingsSectionHeader
import com.example.ui.components.SettingsTokens
import com.example.ui.components.ShimmerBrush
import com.example.ui.components.TopheadInlineSearchFocusEffect
import com.example.ui.components.TopheadInlineSearchRow
import com.example.ui.components.formatDisplayDate
import com.example.ui.components.rememberRestorableLazyListState
import com.example.ui.components.rememberSceneCoverRevealAlpha
import com.example.ui.components.rememberSettingsColors
import com.example.ui.components.topheadInlineSearchTransitionSpec
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.appHeaderBackground
import com.example.ui.theme.appScaffoldContainerColor
import com.example.ui.theme.appScreenBackground
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.ui.theme.privacyImageBlur
import com.example.util.PornhubCoverCache
import com.example.util.SexMexCoverCache
import java.io.File
import java.util.Locale
import kotlinx.coroutines.launch

enum class HistorySceneSortOption(
    val displayName: String,
    @StringRes val displayNameRes: Int,
    @StringRes val subtitleRes: Int,
    val iconRole: AppIconRole
) {
    RECENTLY_WATCHED(
        "Recently Watched",
        R.string.history_sort_recently_watched,
        R.string.history_sort_recently_watched_sub,
        AppIconRole.HISTORY
    ),
    JAV_ONLY(
        "JAV Only",
        R.string.history_sort_jav_only,
        R.string.history_sort_jav_only_sub,
        AppIconRole.SUBTITLE_CAT
    ),
    SEXMEX(
        "SexMex",
        R.string.history_sort_sexmex,
        R.string.history_sort_sexmex_sub,
        AppIconRole.STUDIO
    ),
    PORNHUB(
        "Pornhub",
        R.string.history_sort_pornhub,
        R.string.history_sort_pornhub_sub,
        AppIconRole.VIDEOCAM
    ),
    XHAMSTER(
        "Xhamster",
        R.string.history_sort_xhamster,
        R.string.history_sort_xhamster_sub,
        AppIconRole.VIDEO_LIBRARY
    ),
    RELEASE_DATE_NEWEST(
        "Release Date (Newest)",
        R.string.history_sort_release_newest,
        R.string.history_sort_release_newest_sub,
        AppIconRole.CALENDAR
    ),
    RELEASE_DATE_OLDEST(
        "Release Date (Oldest)",
        R.string.history_sort_release_oldest,
        R.string.history_sort_release_oldest_sub,
        AppIconRole.CALENDAR
    ),
    TITLE_AZ(
        "Title (A - Z)",
        R.string.history_sort_title_az,
        R.string.history_sort_title_az_sub,
        AppIconRole.SORT
    ),
    TITLE_ZA(
        "Title (Z - A)",
        R.string.history_sort_title_za,
        R.string.history_sort_title_za_sub,
        AppIconRole.SORT
    ),
    DURATION(
        "Duration",
        R.string.history_sort_duration,
        R.string.history_sort_duration_sub,
        AppIconRole.MOVIE
    )
}

internal object HistorySceneSortEngine {
    private data class SortKeyHolder(
        val index: Int,
        val scene: StashScene,
        val keyLong: Long = 0L,
        val keyText: String = "",
        val bucket: Int = 0,
        val hasValue: Boolean = false
    )

    fun resolveDisplayedCardTitle(scene: StashScene): String {
        val isJav = SavedSceneSortEngine.isStrictJavScene(scene)
        return if (isJav) {
            StashDbApiService.extractStrictJavCode(scene)
                ?: StashDbApiService.extractJavCode(scene.code, scene.title)?.takeIf { it.isNotBlank() }
                ?: scene.title
        } else {
            scene.title
        }
    }

    fun sortAndFilterHistoryScenes(
        historyScenes: List<StashScene>,
        sortOption: HistorySceneSortOption,
        searchQuery: String = "",
        blockMalePerformers: Boolean = false
    ): List<StashScene> {
        val distinctScenes = historyScenes
            .filter { it.id.trim().isNotEmpty() }
            .distinctBy { it.id.trim().lowercase(Locale.US) }

        val q = searchQuery.trim()
        val searchFiltered = if (q.isEmpty()) {
            distinctScenes
        } else {
            distinctScenes.filter { scene ->
                val searchablePerformers = if (blockMalePerformers) {
                    scene.femalePerformers
                } else {
                    scene.allPerformers.ifEmpty { scene.femalePerformers }
                }
                val displayedTitle = resolveDisplayedCardTitle(scene)
                scene.title.contains(q, ignoreCase = true) ||
                    displayedTitle.contains(q, ignoreCase = true) ||
                    scene.rawTitle?.contains(q, ignoreCase = true) == true ||
                    scene.code?.contains(q, ignoreCase = true) == true ||
                    scene.studioName?.contains(q, ignoreCase = true) == true ||
                    scene.parentStudioName?.contains(q, ignoreCase = true) == true ||
                    searchablePerformers.any { it.name.contains(q, ignoreCase = true) }
            }
        }

        return when (sortOption) {
            HistorySceneSortOption.RECENTLY_WATCHED -> searchFiltered
            HistorySceneSortOption.JAV_ONLY -> searchFiltered.filter { SavedSceneSortEngine.isStrictJavScene(it) }
            HistorySceneSortOption.SEXMEX -> searchFiltered.filter { SavedSceneSortEngine.isSexMexSavedScene(it) }
            HistorySceneSortOption.PORNHUB -> searchFiltered.filter { SavedSceneSortEngine.isPornhubSavedScene(it) }
            HistorySceneSortOption.XHAMSTER -> searchFiltered.filter { SavedSceneSortEngine.isXhamsterSavedScene(it) }
            HistorySceneSortOption.RELEASE_DATE_NEWEST -> {
                val todayDateKey = SceneReleasePolicy.currentLocalDateKey(SavedSceneSortEngine.UTC_TIME_ZONE)
                searchFiltered
                    .mapIndexed { index, scene ->
                        val dateMillis = SavedSceneSortEngine.resolveReleaseDateMillis(scene)
                        val dateKey = SceneReleasePolicy.parseDateKey(scene.date)
                            ?: dateMillis?.let { SceneReleasePolicy.currentLocalDateKey(SavedSceneSortEngine.UTC_TIME_ZONE, it) }
                        val bucket = when {
                            dateKey == null -> 2
                            dateKey > todayDateKey -> 1
                            else -> 0
                        }
                        SortKeyHolder(
                            index = index,
                            scene = scene,
                            keyLong = dateMillis ?: 0L,
                            bucket = bucket,
                            hasValue = dateMillis != null
                        )
                    }
                    .sortedWith { a, b ->
                        when {
                            a.bucket != b.bucket -> a.bucket.compareTo(b.bucket)
                            a.bucket == 0 && a.hasValue && b.hasValue && a.keyLong != b.keyLong -> b.keyLong.compareTo(a.keyLong)
                            a.bucket == 1 && a.hasValue && b.hasValue && a.keyLong != b.keyLong -> a.keyLong.compareTo(b.keyLong)
                            else -> a.index.compareTo(b.index)
                        }
                    }
                    .map { it.scene }
            }
            HistorySceneSortOption.RELEASE_DATE_OLDEST -> searchFiltered
                .mapIndexed { index, scene ->
                    val dateMillis = SavedSceneSortEngine.resolveReleaseDateMillis(scene)
                    SortKeyHolder(
                        index = index,
                        scene = scene,
                        keyLong = dateMillis ?: 0L,
                        hasValue = dateMillis != null
                    )
                }
                .sortedWith { a, b ->
                    when {
                        !a.hasValue && !b.hasValue -> a.index.compareTo(b.index)
                        !a.hasValue -> 1
                        !b.hasValue -> -1
                        a.keyLong != b.keyLong -> a.keyLong.compareTo(b.keyLong)
                        else -> a.index.compareTo(b.index)
                    }
                }
                .map { it.scene }
            HistorySceneSortOption.TITLE_AZ -> searchFiltered
                .mapIndexed { index, scene ->
                    SortKeyHolder(
                        index = index,
                        scene = scene,
                        keyText = SavedSceneSortEngine.normalizeTitleSortKey(resolveDisplayedCardTitle(scene))
                    )
                }
                .sortedWith { a, b ->
                    when {
                        a.keyText.isEmpty() && b.keyText.isEmpty() -> a.index.compareTo(b.index)
                        a.keyText.isEmpty() -> 1
                        b.keyText.isEmpty() -> -1
                        else -> {
                            val cmp = SavedSceneSortEngine.compareNaturalStrings(a.keyText, b.keyText)
                            if (cmp != 0) cmp else a.index.compareTo(b.index)
                        }
                    }
                }
                .map { it.scene }
            HistorySceneSortOption.TITLE_ZA -> searchFiltered
                .mapIndexed { index, scene ->
                    SortKeyHolder(
                        index = index,
                        scene = scene,
                        keyText = SavedSceneSortEngine.normalizeTitleSortKey(resolveDisplayedCardTitle(scene))
                    )
                }
                .sortedWith { a, b ->
                    when {
                        a.keyText.isEmpty() && b.keyText.isEmpty() -> a.index.compareTo(b.index)
                        a.keyText.isEmpty() -> 1
                        b.keyText.isEmpty() -> -1
                        else -> {
                            val cmp = SavedSceneSortEngine.compareNaturalStrings(b.keyText, a.keyText)
                            if (cmp != 0) cmp else a.index.compareTo(b.index)
                        }
                    }
                }
                .map { it.scene }
            HistorySceneSortOption.DURATION -> searchFiltered
                .mapIndexed { index, scene ->
                    val dur = scene.durationSeconds?.takeIf { it > 0 }
                    SortKeyHolder(
                        index = index,
                        scene = scene,
                        keyLong = dur?.toLong() ?: 0L,
                        hasValue = dur != null
                    )
                }
                .sortedWith { a, b ->
                    when {
                        !a.hasValue && !b.hasValue -> a.index.compareTo(b.index)
                        !a.hasValue -> 1
                        !b.hasValue -> -1
                        a.keyLong != b.keyLong -> b.keyLong.compareTo(a.keyLong)
                        else -> a.index.compareTo(b.index)
                    }
                }
                .map { it.scene }
        }
    }
}

/**
 * Dedicated Watch History screen redesigned in the flat matte Settings language:
 * - Centered header with circular flat controls and expandable capsule search
 * - Virtualized grouped-card layout with smooth shrink-and-fade collapse on delete
 * - Borderless scene covers with responsive height (no text clipping at larger font scales)
 * - Long-press Quick Actions integration (Save, Download, Studio Logo, Block Studio)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    val accent = LocalAccentColor.current
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val appContext = context.applicationContext
    val haptic = LocalHapticFeedback.current
    val isBetaTest = LocalBetaTestPrivacy.current
    val navBarBottomInset = LocalNavBarBottomInset.current
    val coroutineScope = rememberCoroutineScope()

    val historyScenes by viewModel.historyScenes.collectAsStateWithLifecycle()
    val pendingDeleteKeys by viewModel.pendingHistoryDeleteIds.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var isSearchExpanded by rememberSaveable { mutableStateOf(searchQuery.isNotEmpty()) }
    var currentSort by rememberSaveable { mutableStateOf(HistorySceneSortOption.RECENTLY_WATCHED) }
    var showSortSheet by rememberSaveable { mutableStateOf(false) }
    var showClearConfirmDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.hydrateHistoryScenesIfNeeded()
    }

    val requestAnimatedDelete: (String) -> Unit = { sceneId ->
        val normalized = sceneId.trim().lowercase(Locale.US)
        if (normalized.isNotEmpty() && normalized !in pendingDeleteKeys) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            viewModel.requestAnimatedDeleteFromHistory(sceneId)
        }
    }

    val activeSortedScenes = remember(historyScenes, searchQuery, currentSort, settings.blockMalePerformers) {
        HistorySceneSortEngine.sortAndFilterHistoryScenes(
            historyScenes = historyScenes,
            sortOption = currentSort,
            searchQuery = searchQuery,
            blockMalePerformers = settings.blockMalePerformers
        )
    }
    val cachedModeScenes = remember { mutableStateMapOf<HistorySceneSortOption, List<StashScene>>() }
    SideEffect {
        cachedModeScenes[currentSort] = activeSortedScenes
    }

    val activeVisibleCount = remember(activeSortedScenes, pendingDeleteKeys) {
        activeSortedScenes.count { it.id.trim().lowercase(Locale.US) !in pendingDeleteKeys }
    }
    val totalHistoryCount = remember(historyScenes, pendingDeleteKeys) {
        historyScenes.count {
            val key = it.id.trim().lowercase(Locale.US)
            key.isNotEmpty() && key !in pendingDeleteKeys
        }
    }

    val activeSortLabel = stringResource(currentSort.displayNameRes)
    val headerSubtitle = when {
        currentSort != HistorySceneSortOption.RECENTLY_WATCHED -> {
            if (activeVisibleCount == 1) {
                stringResource(R.string.history_screen_filter_count_single, activeSortLabel)
            } else {
                stringResource(R.string.history_screen_filter_count_plural, activeSortLabel, activeVisibleCount)
            }
        }
        searchQuery.isNotBlank() -> {
            if (activeVisibleCount == 1) {
                stringResource(R.string.history_screen_count_single)
            } else {
                stringResource(R.string.history_screen_count_plural, activeVisibleCount)
            }
        }
        else -> {
            if (totalHistoryCount == 1) {
                stringResource(R.string.history_screen_count_single)
            } else {
                stringResource(R.string.history_screen_count_plural, totalHistoryCount)
            }
        }
    }

    com.example.ui.components.SafeScreenBackHandler {
        com.example.ui.components.handleScreenBack(
            isSearchExpanded = isSearchExpanded,
            searchQuery = searchQuery,
            onClearSearch = { searchQuery = "" },
            onCollapseSearch = {
                isSearchExpanded = false
                focusManager.clearFocus()
            },
            clearSearchOnHeaderBack = false,
            onExitScreen = onBack
        )
    }

    val statusBarTopPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    if (showClearConfirmDialog) {
        val clearedMsg = stringResource(R.string.history_cleared_toast)
        val clearFailedMsg = stringResource(R.string.history_clear_failed_toast)
        SettingsConfirmBottomSheet(
            title = stringResource(R.string.history_clear_dialog_title),
            subtitle = stringResource(R.string.history_clear_dialog_subtitle),
            message = stringResource(R.string.history_clear_dialog_message),
            confirmLabel = stringResource(R.string.history_clear_dialog_confirm),
            cancelLabel = stringResource(R.string.history_clear_dialog_cancel),
            isDanger = true,
            dismissOnConfirm = true,
            iconRole = AppIconRole.DELETE,
            cancelTestTag = "cancel_clear_history_button",
            confirmTestTag = "confirm_clear_history_button",
            onConfirm = {
                viewModel.clearWatchHistory { committed ->
                    Toast.makeText(
                        appContext,
                        if (committed) clearedMsg else clearFailedMsg,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            onDismissRequest = { showClearConfirmDialog = false }
        )
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .appScreenBackground(settingsColors.background)
            .testTag("history_screen"),
        containerColor = appScaffoldContainerColor(settingsColors.background),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            HistorySettingsTopBar(
                subtitle = headerSubtitle,
                statusBarTopPadding = statusBarTopPadding,
                isSortActive = currentSort != HistorySceneSortOption.RECENTLY_WATCHED,
                activeSortLabel = activeSortLabel,
                isSearchExpanded = isSearchExpanded,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                onBack = {
                    com.example.ui.components.handleScreenBack(
                        isSearchExpanded = isSearchExpanded,
                        searchQuery = searchQuery,
                        onClearSearch = { searchQuery = "" },
                        onCollapseSearch = {
                            isSearchExpanded = false
                            focusManager.clearFocus()
                        },
                        clearSearchOnHeaderBack = true,
                        onExitScreen = onBack
                    )
                },
                onOpenSort = { showSortSheet = true },
                onToggleSearch = {
                    if (isSearchExpanded) {
                        isSearchExpanded = false
                        searchQuery = ""
                        focusManager.clearFocus()
                    } else {
                        isSearchExpanded = true
                    }
                },
                colors = settingsColors,
                accent = accent
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = paddingValues.calculateTopPadding())
        ) {

            AnimatedContent(
                targetState = currentSort,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                transitionSpec = {
                    (
                        AppMotion.DefaultFadeIn +
                            scaleIn(
                                initialScale = 0.98f,
                                animationSpec = AppMotion.DefaultFloatSpec
                            )
                        ) togetherWith (
                        AppMotion.DefaultFadeOut +
                            scaleOut(
                                targetScale = 0.985f,
                                animationSpec = AppMotion.DefaultFloatSpec
                            )
                        ) using SizeTransform(clip = false)
                },
                label = "history_scenes_mode_transition"
            ) { activeSortMode ->
                val modeScenes = if (activeSortMode == currentSort) {
                    activeSortedScenes
                } else {
                    cachedModeScenes[activeSortMode] ?: activeSortedScenes
                }

                val visibleModeScenes = remember(modeScenes, pendingDeleteKeys) {
                    modeScenes.filter { it.id.trim().lowercase(Locale.US) !in pendingDeleteKeys }
                }
                val firstVisibleKey = visibleModeScenes.firstOrNull()?.id?.trim()?.lowercase(Locale.US)
                val lastVisibleKey = visibleModeScenes.lastOrNull()?.id?.trim()?.lowercase(Locale.US)

                if (modeScenes.isEmpty()) {
                    HistoryEmptyStateCard(
                        searchQuery = searchQuery,
                        activeSortMode = activeSortMode,
                        navBarBottomInset = navBarBottomInset,
                        colors = settingsColors,
                        onClearSearch = { searchQuery = "" },
                        onResetSort = { currentSort = HistorySceneSortOption.RECENTLY_WATCHED }
                    )
                } else {
                    val modeScrollKey = remember(activeSortMode) {
                        "history_scenes_list_${activeSortMode.name}"
                    }
                    val modeListState = rememberRestorableLazyListState(
                        scrollKey = modeScrollKey,
                        viewModel = viewModel,
                        itemCount = modeScenes.size + 1,
                        isSearchActive = searchQuery.isNotBlank()
                    )
                    LaunchedEffect(modeListState.isScrollInProgress) {
                        if (modeListState.isScrollInProgress) {
                            focusManager.clearFocus()
                        }
                    }
                    val showScrollToTop by remember {
                        derivedStateOf {
                            modeListState.firstVisibleItemIndex > 4 ||
                                (modeListState.firstVisibleItemIndex > 0 && modeListState.firstVisibleItemScrollOffset > 120)
                        }
                    }
                    val isListFiltered = searchQuery.isNotBlank() || activeSortMode != HistorySceneSortOption.RECENTLY_WATCHED
                    val sectionLabel = stringResource(activeSortMode.displayNameRes)
                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = modeListState,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("history_scenes_list"),
                            contentPadding = PaddingValues(top = 6.dp, bottom = navBarBottomInset + 24.dp)
                        ) {
                            item(key = "history_section_header_${activeSortMode.name}") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = SettingsTokens.PageGutter),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    SettingsSectionHeader(
                                        text = "$sectionLabel (${visibleModeScenes.size})",
                                        modifier = Modifier.weight(1f)
                                    )

                                    if (historyScenes.isNotEmpty()) {
                                        Box(
                                            modifier = Modifier
                                                .padding(bottom = 4.dp)
                                                .defaultMinSize(minHeight = 48.dp)
                                                .clickable(
                                                    role = Role.Button,
                                                    onClick = { showClearConfirmDialog = true }
                                                )
                                                .testTag("history_screen_clear_button"),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(settingsColors.cardContainer)
                                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Icon(
                                                    imageVector = appIcon(AppIconRole.DELETE),
                                                    contentDescription = stringResource(R.string.history_clear_all_cd),
                                                    tint = settingsColors.danger,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                                Text(
                                                    text = stringResource(
                                                        if (isListFiltered) R.string.history_clear_all_filtered_button
                                                        else R.string.history_clear_all_button
                                                    ),
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = settingsColors.danger,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            itemsIndexed(
                                items = modeScenes,
                                key = { index, scene ->
                                    scene.id.trim().lowercase(Locale.US).ifBlank { "history_row_$index" }
                                }
                            ) { index, scene ->
                                val sceneKey = scene.id.trim().lowercase(Locale.US)
                                val isRowVisible = sceneKey !in pendingDeleteKeys
                                val isFirstVisible = sceneKey == firstVisibleKey || (firstVisibleKey == null && index == 0)
                                val isLastVisible = sceneKey == lastVisibleKey || (lastVisibleKey == null && index == modeScenes.lastIndex)

                                val topCornerRadius by animateDpAsState(
                                    targetValue = if (isFirstVisible) SettingsTokens.CardRadius else 0.dp,
                                    animationSpec = AppMotion.DefaultDpSpec,
                                    label = "history_card_top_radius_$sceneKey"
                                )
                                val bottomCornerRadius by animateDpAsState(
                                    targetValue = if (isLastVisible) SettingsTokens.CardRadius else 0.dp,
                                    animationSpec = AppMotion.DefaultDpSpec,
                                    label = "history_card_bottom_radius_$sceneKey"
                                )

                                val rowShape = RoundedCornerShape(
                                    topStart = topCornerRadius,
                                    topEnd = topCornerRadius,
                                    bottomStart = bottomCornerRadius,
                                    bottomEnd = bottomCornerRadius
                                )

                                androidx.compose.animation.AnimatedVisibility(
                                    visible = isRowVisible,
                                    enter = EnterTransition.None,
                                    exit = shrinkVertically(
                                        animationSpec = AppMotion.DefaultIntSizeSpec,
                                        shrinkTowards = Alignment.Top
                                    ) + AppMotion.defaultScaleFadeOut(0.96f),
                                    label = "history_row_collapse_$sceneKey"
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = SettingsTokens.PageGutter)
                                            .clip(rowShape)
                                            .background(settingsColors.cardContainer)
                                    ) {
                                        androidx.compose.animation.AnimatedVisibility(
                                            visible = !isFirstVisible,
                                            enter = fadeIn(AppMotion.DefaultFloatSpec),
                                            exit = fadeOut(AppMotion.DefaultFloatSpec)
                                        ) {
                                            SettingsDivider(colors = settingsColors)
                                        }

                                        HistorySceneListRow(
                                            scene = scene,
                                            isJav = SavedSceneSortEngine.isStrictJavScene(scene),
                                            blockMalePerformers = settings.blockMalePerformers,
                                            isBetaTest = isBetaTest,
                                            colors = settingsColors,
                                            onClick = {
                                                viewModel.navigateTo(ScreenState.StashSceneDetails(scene))
                                            },
                                            onRemoveClick = {
                                                requestAnimatedDelete(scene.id)
                                            },
                                            onRequestSexMexCoverRefresh = {
                                                viewModel.requestSexMexCoverRefresh(it)
                                            },
                                            onRequestPornhubCoverRefresh = {
                                                viewModel.requestPornhubCoverRefresh(it)
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        ScrollToTopButton(
                            visible = showScrollToTop && activeSortMode == currentSort,
                            onClick = {
                                coroutineScope.launch {
                                    modeListState.scrollToTopAndReset(modeScrollKey, viewModel)
                                }
                            },
                            modifier = Modifier.align(Alignment.BottomEnd),
                            size = 42.dp,
                            bottomPadding = navBarBottomInset + 16.dp,
                            endPadding = 18.dp
                        )
                    }
                }
            }
        }
    }

    if (showSortSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        SettingsModalBottomSheet(
            title = stringResource(R.string.history_sort_sheet_title),
            onDismissRequest = { showSortSheet = false },
            sheetState = sheetState,
            colors = settingsColors,
            trailingAction = if (currentSort != HistorySceneSortOption.RECENTLY_WATCHED) {
                {
                    val animatedDismiss = LocalBottomSheetDismiss.current ?: { showSortSheet = false }
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 48.dp)
                            .clip(CircleShape)
                            .testTag("history_sort_reset_button")
                            .clickable(role = Role.Button) {
                                currentSort = HistorySceneSortOption.RECENTLY_WATCHED
                                animatedDismiss()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .height(36.dp)
                                .clip(CircleShape)
                                .background(settingsColors.buttonContainer)
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.history_sort_reset),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accent
                            )
                        }
                    }
                }
            } else {
                null
            },
            modifier = Modifier.testTag("history_sort_bottom_sheet")
        ) {
            val animatedDismiss = LocalBottomSheetDismiss.current ?: { showSortSheet = false }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                GroupedCard(colors = settingsColors) {
                    HistorySceneSortOption.entries.forEachIndexed { index, mode ->
                        if (index > 0) {
                            SettingsDivider(colors = settingsColors)
                        }
                        val isSelected = currentSort == mode
                        SettingsBottomSheetOptionRow(
                            title = stringResource(mode.displayNameRes),
                            iconRole = mode.iconRole,
                            selected = isSelected,
                            colors = settingsColors,
                            modifier = Modifier.testTag("history_sort_option_${mode.name.lowercase(Locale.US)}"),
                            onClick = {
                                if (currentSort != mode) {
                                    currentSort = mode
                                }
                                animatedDismiss()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistorySettingsTopBar(
    subtitle: String,
    statusBarTopPadding: Dp,
    isSortActive: Boolean,
    activeSortLabel: String,
    isSearchExpanded: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onBack: () -> Unit,
    onOpenSort: () -> Unit,
    onToggleSearch: () -> Unit,
    colors: SettingsColors,
    accent: Color
) {
    val totalHeight = statusBarTopPadding + SettingsTokens.TopBarHeight
    val focusRequester = remember { FocusRequester() }

    TopheadInlineSearchFocusEffect(
        isSearchActive = isSearchExpanded,
        focusRequester = focusRequester
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(totalHeight)
            .appHeaderBackground(colors.background)
            .clipToBounds()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = statusBarTopPadding)
                .height(SettingsTokens.TopBarHeight)
        ) {
            AnimatedContent(
                targetState = isSearchExpanded,
                transitionSpec = topheadInlineSearchTransitionSpec(),
                label = "history_topbar_inline_search",
                modifier = Modifier.fillMaxSize()
            ) { searching ->
                if (searching) {
                    TopheadInlineSearchRow(
                        searchQuery = searchQuery,
                        onSearchQueryChange = onSearchQueryChange,
                        onCloseSearch = onToggleSearch,
                        placeholder = stringResource(R.string.history_screen_search_placeholder),
                        focusRequester = focusRequester,
                        searchInputTestTag = "history_screen_search_input",
                        closeSearchTestTag = "history_screen_search_button",
                        clearSearchTestTag = "history_screen_search_input_clear",
                        colors = colors
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Left: Back circular button
                        SettingsCircleIconButton(
                            icon = appIcon(AppIconRole.BACK),
                            contentDescription = stringResource(R.string.history_screen_back_cd),
                            onClick = onBack,
                            colors = colors,
                            modifier = Modifier.testTag("back_button")
                        )

                        // Left-aligned title + live count / active filter subtitle
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 10.dp, end = 8.dp),
                            horizontalAlignment = Alignment.Start,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = stringResource(R.string.history_screen_title),
                                fontSize = 18.sp,
                                lineHeight = 21.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = subtitle,
                                fontSize = 11.5.sp,
                                lineHeight = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Right: Sort & Search circular controls
                        val sortButtonCd = if (isSortActive) {
                            stringResource(R.string.history_screen_sort_active_cd, activeSortLabel)
                        } else {
                            stringResource(R.string.history_screen_sort_cd)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.semantics {
                                    if (isSortActive) {
                                        stateDescription = activeSortLabel
                                    }
                                }
                            ) {
                                SettingsCircleIconButton(
                                    icon = appIcon(AppIconRole.SORT),
                                    contentDescription = sortButtonCd,
                                    onClick = onOpenSort,
                                    colors = colors,
                                    modifier = Modifier.testTag("history_screen_sort_button")
                                )
                                if (isSortActive) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(top = 7.dp, end = 7.dp)
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(accent)
                                            .border(1.5.dp, colors.background, CircleShape)
                                    )
                                }
                            }

                            SettingsCircleIconButton(
                                icon = appIcon(AppIconRole.SEARCH),
                                contentDescription = stringResource(R.string.history_screen_search_cd),
                                onClick = onToggleSearch,
                                colors = colors,
                                modifier = Modifier.testTag("history_screen_search_button")
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryEmptyStateCard(
    searchQuery: String,
    activeSortMode: HistorySceneSortOption,
    navBarBottomInset: Dp,
    colors: SettingsColors,
    onClearSearch: () -> Unit,
    onResetSort: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = 28.dp,
                end = 28.dp,
                top = 56.dp,
                bottom = navBarBottomInset + 24.dp
            ),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(60.dp)
                    .clip(CircleShape)
                    .background(colors.buttonContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = appIcon(
                        when (activeSortMode) {
                            HistorySceneSortOption.JAV_ONLY -> AppIconRole.SUBTITLE_CAT
                            HistorySceneSortOption.SEXMEX -> AppIconRole.STUDIO
                            HistorySceneSortOption.PORNHUB -> AppIconRole.VIDEOCAM
                            HistorySceneSortOption.XHAMSTER -> AppIconRole.VIDEO_LIBRARY
                            else -> AppIconRole.HISTORY
                        }
                    ),
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(28.dp)
                )
            }

            Text(
                text = when {
                    searchQuery.isNotBlank() -> stringResource(R.string.history_empty_search, searchQuery)
                    activeSortMode == HistorySceneSortOption.JAV_ONLY -> stringResource(R.string.history_empty_jav)
                    activeSortMode == HistorySceneSortOption.SEXMEX -> stringResource(R.string.history_empty_sexmex)
                    activeSortMode == HistorySceneSortOption.PORNHUB -> stringResource(R.string.history_empty_pornhub)
                    activeSortMode == HistorySceneSortOption.XHAMSTER -> stringResource(R.string.history_empty_xhamster)
                    else -> stringResource(R.string.history_empty_all)
                },
                color = colors.textPrimary,
                fontSize = 16.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Text(
                text = when {
                    searchQuery.isNotBlank() -> stringResource(R.string.history_empty_search_hint)
                    activeSortMode == HistorySceneSortOption.JAV_ONLY -> stringResource(R.string.history_empty_jav_hint)
                    activeSortMode == HistorySceneSortOption.SEXMEX -> stringResource(R.string.history_empty_sexmex_hint)
                    activeSortMode == HistorySceneSortOption.PORNHUB -> stringResource(R.string.history_empty_pornhub_hint)
                    activeSortMode == HistorySceneSortOption.XHAMSTER -> stringResource(R.string.history_empty_xhamster_hint)
                    else -> stringResource(R.string.history_empty_all_hint)
                },
                color = colors.textSecondary,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center
            )

            when {
                searchQuery.isNotBlank() -> {
                    Spacer(modifier = Modifier.height(2.dp))
                    Button(
                        onClick = onClearSearch,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.primaryButtonBg,
                            contentColor = colors.primaryButtonText
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        modifier = Modifier.testTag("history_empty_clear_search_button")
                    ) {
                        Text(
                            text = stringResource(R.string.history_empty_clear_search),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                activeSortMode != HistorySceneSortOption.RECENTLY_WATCHED -> {
                    Spacer(modifier = Modifier.height(2.dp))
                    Button(
                        onClick = onResetSort,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.primaryButtonBg,
                            contentColor = colors.primaryButtonText
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        modifier = Modifier.testTag("history_empty_reset_filter_button")
                    ) {
                        Text(
                            text = stringResource(R.string.history_empty_show_all),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistorySceneListRow(
    scene: StashScene,
    isJav: Boolean,
    blockMalePerformers: Boolean,
    isBetaTest: Boolean,
    colors: SettingsColors,
    onClick: () -> Unit,
    onRemoveClick: () -> Unit,
    onRequestSexMexCoverRefresh: ((StashScene) -> Unit)? = null,
    onRequestPornhubCoverRefresh: ((StashScene) -> Unit)? = null
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val landscapeLogoState = LocalLandscapeLogoState.current

    val coverAspectRatio = if (isJav) {
        StashDbApiService.JAVSTASH_COVER_ASPECT_RATIO
    } else {
        16f / 9f
    }
    val thumbnailWidth = 134.dp
    val thumbnailHeight = if (isJav) {
        thumbnailWidth * (366f / 545f)
    } else {
        thumbnailWidth * (9f / 16f)
    }

    val displayTitle = remember(scene.id, isJav, scene.code, scene.title, scene.rawTitle) {
        if (isJav) {
            StashDbApiService.extractStrictJavCode(scene)
                ?: StashDbApiService.extractJavCode(scene.code, scene.title)?.takeIf { it.isNotBlank() }
                ?: scene.title
        } else {
            scene.title
        }
    }

    val performersList = remember(scene.id, scene.femalePerformers, scene.allPerformers, blockMalePerformers) {
        val raw = if (blockMalePerformers) {
            scene.femalePerformers
        } else {
            scene.allPerformers.ifEmpty { scene.femalePerformers }
        }
        raw.map { cleanPerformerName(it.name).trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
    val primaryPerformer = performersList.firstOrNull().orEmpty()
    val remainingPerformersCount = (performersList.size - 1).coerceAtLeast(0)

    val rawStudioName = remember(scene.studioName, scene.parentStudioName, scene.studioId, scene.id) {
        scene.studioName?.trim().orEmpty()
            .ifEmpty { scene.parentStudioName?.trim().orEmpty() }
            .ifEmpty {
                if (scene.studioId.equals("sexmex", ignoreCase = true) ||
                    scene.id.contains("sexmex", ignoreCase = true)
                ) {
                    "SexMex"
                } else {
                    ""
                }
            }
    }
    val parentStudioName = scene.parentStudioName?.trim().orEmpty()
    val studioId = scene.studioId?.trim().orEmpty()
    val studioKey = remember(rawStudioName) { normalizeStudioConfigKey(rawStudioName) }
    val parentKey = remember(parentStudioName) { normalizeStudioConfigKey(parentStudioName) }
    val isParentCustomized = remember(landscapeLogoState.configs, studioKey, parentKey) {
        !landscapeLogoState.configs.containsKey(studioKey) &&
            parentKey.isNotEmpty() &&
            landscapeLogoState.configs.containsKey(parentKey)
    }
    val logoConfig = remember(landscapeLogoState.configs, studioKey, parentKey) {
        landscapeLogoState.configs[studioKey]
            ?: landscapeLogoState.configs[parentKey]
            ?: defaultStudioLogoConfigFor(studioKey)
    }
    val immediateLogoUrl = remember(
        scene.studioLogo,
        studioId,
        landscapeLogoState.studioLogosByName,
        studioKey,
        parentKey,
        rawStudioName,
        parentStudioName,
        isParentCustomized,
        scene.id,
        scene.studioUrl,
        scene.sceneUrls
    ) {
        val isPornhubLogoCard = rawStudioName.equals("PornHub", ignoreCase = true) ||
            studioId.equals("pornhub", ignoreCase = true) ||
            isPornhubCatalogScene(scene)
        val isXhamsterLogoCard = rawStudioName.equals("xHamster", ignoreCase = true) ||
            studioId.equals("xhamster", ignoreCase = true) ||
            isXhamsterCatalogScene(scene)
        val directFallbackLogo = when {
            isPornhubLogoCard -> PornhubScraper.PORNHUB_LANDSCAPE_LOGO_URL
            isXhamsterLogoCard -> XhamsterCatalogScraper.XHAMSTER_LOGO_URL
            else -> null
        }
        val sceneStudioLogo = scene.studioLogo?.trim()?.takeIf { it.isNotEmpty() }
        if (isParentCustomized) {
            landscapeLogoState.studioLogosByName[parentKey]
                ?: StashDbApiService.getCachedStudioLogo(parentStudioName)
                ?: sceneStudioLogo
                ?: landscapeLogoState.studioLogosByName[studioKey]
                ?: StashDbApiService.getCachedStudioLogo(rawStudioName)
                ?: directFallbackLogo
        } else {
            sceneStudioLogo
                ?: landscapeLogoState.studioLogosByName[studioKey]
                ?: landscapeLogoState.studioLogosByName[parentKey]
                ?: StashDbApiService.getCachedStudioLogo(rawStudioName)
                ?: directFallbackLogo
        }
    }
    var fetchedStudioLogoUrl by remember(rawStudioName, immediateLogoUrl) {
        mutableStateOf<String?>(null)
    }
    val effectiveLogoUrl = immediateLogoUrl ?: fetchedStudioLogoUrl

    val durationBadgeText = remember(
        scene.id,
        scene.durationSeconds,
        scene.date,
        scene.studioId,
        scene.studioName,
        scene.studioUrl,
        scene.sceneUrls,
        scene.isJavStash,
        landscapeLogoState.showSceneDurationBadge,
        landscapeLogoState.manualUnlinkedSceneIds
    ) {
        SceneDurationOverlayPolicy.resolveBadgeText(
            scene = scene,
            enabled = landscapeLogoState.showSceneDurationBadge,
            manualUnlinkedSceneIds = landscapeLogoState.manualUnlinkedSceneIds
        )
    }

    val metadataText = remember(rawStudioName, scene.date, durationBadgeText) {
        val parts = mutableListOf<String>()
        if (rawStudioName.isNotEmpty()) {
            parts.add(rawStudioName)
        }
        val cleanDate = scene.date?.trim().orEmpty()
        val shouldHidePureDurationDate = durationBadgeText != null &&
            SceneDurationOverlayPolicy.isPureDurationString(cleanDate)
        if (cleanDate.isNotEmpty() && !shouldHidePureDurationDate) {
            val formattedDate = StashDbApiService.parseDateToMillis(cleanDate)
                ?.let { formatDisplayDate(it).ifBlank { cleanDate } }
                ?: cleanDate
            parts.add(formattedDate)
        }
        parts.joinToString(" • ")
    }

    val isSexMex = remember(scene.id, scene.studioId, scene.studioName, scene.studioUrl, scene.sceneUrls) {
        SexMexCoverCache.isSexMexScene(scene)
    }
    val isPornhub = remember(scene.id, scene.studioId, scene.studioName, scene.studioUrl, scene.sceneUrls) {
        PornhubCoverCache.isPornhubScene(scene)
    }
    val pornhubHdCoverState = LocalPornhubHdCoverState.current
    val resolvedHdPornhubCover = remember(
        isPornhub,
        pornhubHdCoverState.hdCoversByViewKey,
        scene.id,
        scene.studioUrl,
        scene.sceneUrls
    ) {
        if (isPornhub) pornhubHdCoverState.resolveHdCover(scene) else null
    }
    val effectivePornhubRefreshCallback = onRequestPornhubCoverRefresh ?: pornhubHdCoverState.onRequestHdCover

    var localCoverFile by remember(scene.id, isSexMex, isPornhub, scene.coverUrl, resolvedHdPornhubCover) {
        mutableStateOf(
            when {
                isSexMex -> SexMexCoverCache.getCachedCoverFileInMemory(context, scene.id)
                isPornhub -> PornhubCoverCache.getCachedCoverFileInMemory(context, scene.id)
                else -> null
            }
        )
    }
    LaunchedEffect(scene.id, isSexMex, isPornhub) {
        if (localCoverFile == null && (isSexMex || isPornhub)) {
            localCoverFile = when {
                isSexMex -> SexMexCoverCache.resolveCachedCoverFile(context, scene.id)
                isPornhub -> PornhubCoverCache.resolveCachedCoverFile(context, scene.id)
                else -> null
            }
        }
    }

    val candidateUrls = remember(resolvedHdPornhubCover, scene.coverUrl, scene.fallbackCoverUrl) {
        CoverImageResolver.buildCoverFallbackChain(
            primaryUrl = resolvedHdPornhubCover?.takeIf { it.isNotBlank() } ?: scene.coverUrl,
            fallbackUrl = if (!resolvedHdPornhubCover.isNullOrBlank() && resolvedHdPornhubCover != scene.coverUrl) {
                scene.coverUrl
            } else {
                scene.fallbackCoverUrl
            }
        )
    }

    var candidateIndex by remember(scene.id, resolvedHdPornhubCover, scene.coverUrl) { mutableIntStateOf(0) }
    var triggeredRefresh by remember(scene.id, scene.coverUrl, resolvedHdPornhubCover) { mutableStateOf(false) }

    val activeNetworkUrl = candidateUrls.getOrNull(candidateIndex)
        ?: (resolvedHdPornhubCover ?: scene.coverUrl)?.trim().orEmpty()

    val effectiveCoverData: Any? = when {
        !resolvedHdPornhubCover.isNullOrBlank() && activeNetworkUrl.isNotBlank() -> activeNetworkUrl
        localCoverFile != null -> localCoverFile
        activeNetworkUrl.isNotBlank() -> activeNetworkUrl
        else -> null
    }

    val stableCacheKey = remember(scene.id, effectiveCoverData, localCoverFile?.lastModified()) {
        when (effectiveCoverData) {
            is File -> "file:${effectiveCoverData.absolutePath}:${effectiveCoverData.lastModified()}"
            is String -> when {
                isPornhub -> "ph_cover:$effectiveCoverData"
                isSexMex -> "sm_cover:${scene.id.trim().lowercase(Locale.US)}:$effectiveCoverData"
                else -> effectiveCoverData
            }
            else -> ""
        }
    }

    LaunchedEffect(scene.id, isSexMex, isPornhub, scene.coverUrl, localCoverFile, resolvedHdPornhubCover) {
        if (localCoverFile == null && scene.coverUrl.isNullOrBlank() && !triggeredRefresh) {
            triggeredRefresh = true
            if (isSexMex) {
                onRequestSexMexCoverRefresh?.invoke(scene)
            } else if (isPornhub) {
                effectivePornhubRefreshCallback?.invoke(scene)
            }
        } else if (isPornhub && resolvedHdPornhubCover == null && !triggeredRefresh && effectivePornhubRefreshCallback != null) {
            kotlinx.coroutines.delay(200L)
            triggeredRefresh = true
            effectivePornhubRefreshCallback.invoke(scene)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = thumbnailHeight + 24.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    val actionHandler = landscapeLogoState.onRequestSceneCardActions
                    if (actionHandler != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        val targetStudioName = if (isParentCustomized && parentStudioName.isNotBlank()) {
                            parentStudioName
                        } else {
                            rawStudioName
                        }
                        val cardCoverStr = (effectiveCoverData as? String)
                            ?: localCoverFile?.absolutePath
                            ?: activeNetworkUrl.ifBlank { null }
                        actionHandler.invoke(
                            SceneCardQuickActionRequest(
                                scene = scene,
                                studioId = scene.studioId,
                                studioName = rawStudioName,
                                logoStudioName = targetStudioName,
                                logoUrl = effectiveLogoUrl,
                                coverUrl = cardCoverStr,
                                isJavStash = isJav,
                                cardAspectRatio = coverAspectRatio
                            )
                        )
                    }
                }
            )
            .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp)
            .testTag("history_item_row_${scene.id}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // LEFT: Clean borderless Scene Cover with exact aspect ratio & smooth shimmer reveal
        Box(
            modifier = Modifier
                .width(thumbnailWidth)
                .height(thumbnailHeight)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.fieldContainer)
        ) {
            var hasLoadedOnce by remember(scene.id) { mutableStateOf(false) }
            var isCoverLoaded by remember(stableCacheKey) { mutableStateOf(effectiveCoverData == null) }
            var isCoverError by remember(stableCacheKey) { mutableStateOf(false) }
            var wasMemoryCacheHit by remember(stableCacheKey) { mutableStateOf(false) }

            val coverImageAlpha = rememberSceneCoverRevealAlpha(
                isImageLoaded = isCoverLoaded,
                isImageError = isCoverError,
                wasMemoryCacheHit = wasMemoryCacheHit || hasLoadedOnce,
                label = "history_cover_alpha"
            )

            if (coverImageAlpha < 0.99f && !hasLoadedOnce && effectiveCoverData != null && !isCoverError) {
                val shimmerBrush = ShimmerBrush(targetValue = 900f)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 1f - coverImageAlpha }
                        .background(colors.fieldContainer)
                        .background(shimmerBrush)
                )
            }

            if (effectiveCoverData != null && !isCoverError) {
                val imgRequest = remember(effectiveCoverData, stableCacheKey, context, isJav) {
                    ImageRequest.Builder(context)
                        .data(effectiveCoverData)
                        .size(if (isJav) 552 else 520, if (isJav) 372 else 292)
                        .crossfade(false)
                        .allowHardware(true)
                        .memoryCacheKey(stableCacheKey.ifBlank { null })
                        .diskCacheKey(stableCacheKey.ifBlank { null })
                        .build()
                }
                AsyncImage(
                    model = imgRequest,
                    contentDescription = displayTitle,
                    contentScale = ContentScale.Crop,
                    onSuccess = { state ->
                        if (state.result.dataSource == coil.decode.DataSource.MEMORY_CACHE) {
                            wasMemoryCacheHit = true
                        }
                        hasLoadedOnce = true
                        isCoverLoaded = true
                        isCoverError = false
                        if (effectiveCoverData is String) {
                            val appCtx = context.applicationContext
                            val urlToCache = effectiveCoverData
                            if (isSexMex && localCoverFile == null) {
                                com.example.GoonyApplication.appScope.launch {
                                    runCatching {
                                        SexMexCoverCache.cacheCoverFromUrl(appCtx, scene.id, urlToCache)
                                    }
                                }
                            } else if (isPornhub && resolvedHdPornhubCover != null && urlToCache == resolvedHdPornhubCover) {
                                com.example.GoonyApplication.appScope.launch {
                                    runCatching {
                                        PornhubCoverCache.cacheCoverFromUrl(
                                            context = appCtx,
                                            sceneId = scene.id,
                                            coverUrl = urlToCache,
                                            forceOverwrite = true
                                        )
                                    }
                                }
                            }
                        }
                    },
                    onError = {
                        if (candidateIndex < candidateUrls.lastIndex) {
                            candidateIndex++
                            isCoverLoaded = false
                            isCoverError = false
                        } else if (localCoverFile != null && effectiveCoverData != localCoverFile) {
                            isCoverLoaded = false
                            isCoverError = false
                        } else {
                            if (!triggeredRefresh) {
                                triggeredRefresh = true
                                if (isSexMex) {
                                    onRequestSexMexCoverRefresh?.invoke(scene)
                                } else if (isPornhub) {
                                    effectivePornhubRefreshCallback?.invoke(scene)
                                }
                            }
                            isCoverLoaded = true
                            isCoverError = true
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = coverImageAlpha }
                        .privacyImageBlur(isBetaTest)
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = appIcon(AppIconRole.MOVIE),
                        contentDescription = null,
                        tint = colors.textSecondary.copy(alpha = 0.55f),
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            val isLogoFeatureActiveForHistory = landscapeLogoState.isEnabledForScene(isJav) && logoConfig.enabled && rawStudioName.isNotBlank()

            // Studio Logo on Landscape Card (reuses exact per-studio config)
            if (isLogoFeatureActiveForHistory) {
                val cardTransitionSettledState = com.example.ui.components.LocalScreenTransitionSettledState.current
                LaunchedEffect(rawStudioName, studioId, immediateLogoUrl, isParentCustomized) {
                    val isDirectPlatformCard = rawStudioName.equals("PornHub", ignoreCase = true) ||
                        studioId.equals("pornhub", ignoreCase = true) ||
                        rawStudioName.equals("xHamster", ignoreCase = true) ||
                        studioId.equals("xhamster", ignoreCase = true)
                    if (!isDirectPlatformCard && immediateLogoUrl.isNullOrBlank()) {
                        com.example.ui.components.awaitScreenTransitionSettled(cardTransitionSettledState)
                        val lookupName = if (isParentCustomized && parentStudioName.isNotBlank()) {
                            parentStudioName
                        } else {
                            rawStudioName
                        }
                        fetchedStudioLogoUrl = StashDbApiService.resolveStudioLogoFromStashDb(
                            studioName = lookupName,
                            apiKey = if (isJav) landscapeLogoState.javstashApiKey else landscapeLogoState.stashDbApiKey,
                            isJavStash = isJav
                        )
                    }
                }

                val fallbackRes = if (effectiveLogoUrl.isNullOrBlank() && rawStudioName.equals("SexMex", ignoreCase = true)) {
                    R.drawable.ic_sexmex
                } else {
                    null
                }
                val logoAlpha by animateFloatAsState(
                    targetValue = if (isCoverLoaded) 1f else 0f,
                    animationSpec = AppMotion.DefaultFloatSpec,
                    label = "history_card_studio_logo_alpha"
                )

                LandscapeCardStudioLogoBadge(
                    studioLogoUrl = effectiveLogoUrl,
                    fallbackDrawableRes = fallbackRes,
                    studioName = rawStudioName,
                    config = logoConfig,
                    alphaMultiplier = logoAlpha,
                    modifier = Modifier.fillMaxSize()
                )
            }

            val savedSceneLookup = LocalSavedSceneLookup.current
            val isSceneSaved = remember(
                savedSceneLookup,
                scene.id,
                scene.title,
                scene.code,
                scene.studioId,
                scene.date
            ) {
                savedSceneLookup.isSaved(scene)
            }
            if (isSceneSaved) {
                val badgeAlpha = if (effectiveCoverData == null || isCoverError) 1f else coverImageAlpha
                SavedSceneBookmarkBadge(
                    sceneId = scene.id,
                    alphaMultiplier = badgeAlpha,
                    compact = true
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        // MIDDLE: Responsive metadata stack (never clips at larger font scales)
        Column(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = thumbnailHeight),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = displayTitle,
                    color = colors.textPrimary,
                    fontSize = if (isJav) 14.5.sp else 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = if (isJav) 18.5.sp else 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .testTag("history_item_title_${scene.id}")
                )

                if (!durationBadgeText.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = durationBadgeText,
                            color = colors.textSecondary.copy(alpha = 0.86f),
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .testTag("history_item_duration_${scene.id}")
                        )
                    }
                }
            }

            if (primaryPerformer.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = primaryPerformer,
                        color = colors.textSecondary,
                        fontSize = if (isJav) 12.5.sp else 12.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .testTag("history_item_performer_${scene.id}")
                    )

                    if (remainingPerformersCount > 0) {
                        Text(
                            text = "+$remainingPerformersCount",
                            color = colors.textSecondary,
                            fontSize = 11.5.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }

            if (metadataText.isNotEmpty()) {
                Text(
                    text = metadataText,
                    color = colors.textSecondary.copy(alpha = 0.86f),
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("history_item_meta_${scene.id}")
                )
            }
        }

        // FAR RIGHT: Matte circular quick-remove button (48.dp minimum touch target)
        Box(
            modifier = Modifier
                .size(48.dp)
                .clickable(
                    role = Role.Button,
                    onClick = onRemoveClick
                )
                .testTag("history_remove_item_${scene.id}"),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(colors.buttonContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = appIcon(AppIconRole.DELETE),
                    contentDescription = stringResource(R.string.history_remove_item_cd, displayTitle),
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
