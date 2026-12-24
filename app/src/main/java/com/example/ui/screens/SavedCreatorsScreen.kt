package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.network.OnlyhavenCreator
import com.example.network.OnlyhavenSavedPost
import com.example.ui.MainViewModel
import com.example.ui.ScreenState
import com.example.ui.components.AppMotion
import com.example.ui.components.ElasticTabHorizontalPager
import com.example.ui.components.GroupedCard
import com.example.ui.components.LocalBottomSheetDismiss
import com.example.ui.components.OnlyhavenMediaGridItem
import com.example.ui.components.OnlyhavenModelRow
import com.example.ui.components.OnlyhavenPreviewOverlay
import com.example.ui.components.ScrollToTopButton
import com.example.ui.components.SettingsBottomSheetOptionRow
import com.example.ui.components.SettingsDivider
import com.example.ui.components.SettingsModalBottomSheet
import com.example.ui.components.SettingsSectionHeader
import com.example.ui.components.SettingsTokens
import com.example.ui.components.SlidingCapsuleTabBar
import com.example.ui.components.rememberRestorableLazyGridState
import com.example.ui.components.rememberRestorableLazyListState
import com.example.ui.components.rememberSettingsColors
import com.example.ui.components.rememberSyncedTabPagerState
import com.example.ui.components.scrollToTopAndReset
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.appInnerSurfaceBackground
import com.example.ui.theme.appScaffoldContainerColor
import com.example.ui.theme.appScreenBackground
import com.example.ui.theme.LocalVaultPalette
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import kotlinx.coroutines.launch

enum class SavedSortOption(val label: String) {
    RECENTLY_ADDED("Recently Added"),
    OLDEST_ADDED("Oldest Added"),
    NAME_ASC("Name (A–Z)"),
    NAME_DESC("Name (Z–A)"),
    MOST_POSTS("Most Posts")
}

internal fun filterAndSortSavedCreators(
    creators: List<OnlyhavenCreator>,
    searchQuery: String,
    sortOption: SavedSortOption
): List<OnlyhavenCreator> {
    val q = searchQuery.trim()
    val base = if (q.isEmpty()) {
        creators
    } else {
        creators.filter {
            it.name.contains(q, ignoreCase = true) ||
                it.displayName.contains(q, ignoreCase = true) ||
                it.service.contains(q, ignoreCase = true)
        }
    }
    return when (sortOption) {
        SavedSortOption.RECENTLY_ADDED -> base.sortedByDescending { it.savedAt }
        SavedSortOption.OLDEST_ADDED -> base.sortedBy { it.savedAt }
        SavedSortOption.NAME_ASC -> base.sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName.ifBlank { it.name } }
        )
        SavedSortOption.NAME_DESC -> base.sortedWith(
            compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.displayName.ifBlank { it.name } }
        )
        SavedSortOption.MOST_POSTS -> base.sortedByDescending { it.postCount }
    }
}

internal fun filterAndSortSavedPosts(
    posts: List<OnlyhavenSavedPost>,
    searchQuery: String,
    sortOption: SavedSortOption,
    predicate: ((OnlyhavenSavedPost) -> Boolean)? = null
): List<OnlyhavenSavedPost> {
    val q = searchQuery.trim()
    val base = posts.filter { post ->
        (predicate == null || predicate(post)) && (
            q.isEmpty() ||
                post.creatorName.contains(q, ignoreCase = true) ||
                post.creatorDisplayName.contains(q, ignoreCase = true) ||
                post.creatorService.contains(q, ignoreCase = true) ||
                post.mediaItem.postCaption.orEmpty().contains(q, ignoreCase = true) ||
                post.mediaItem.originalFilename.contains(q, ignoreCase = true)
            )
    }
    return when (sortOption) {
        SavedSortOption.RECENTLY_ADDED -> base.sortedByDescending { it.savedAt }
        SavedSortOption.OLDEST_ADDED -> base.sortedBy { it.savedAt }
        SavedSortOption.NAME_ASC -> base.sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER) { it.creatorDisplayName.ifBlank { it.creatorName } }
        )
        SavedSortOption.NAME_DESC -> base.sortedWith(
            compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.creatorDisplayName.ifBlank { it.creatorName } }
        )
        SavedSortOption.MOST_POSTS -> base.sortedByDescending { it.mediaItem.totalAttachmentsCount }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedCreatorsScreen(
    viewModel: MainViewModel
) {
    val palette = LocalVaultPalette.current
    val accent = LocalAccentColor.current
    val settingsColors = rememberSettingsColors()
    val coroutineScope = rememberCoroutineScope()

    val allSavedCreators by viewModel.savedOnlyhavenCreators.collectAsStateWithLifecycle()
    val allSavedPosts by viewModel.savedOnlyhavenPosts.collectAsStateWithLifecycle()
    val savedCreators = remember(allSavedCreators) {
        allSavedCreators.filterNot { com.example.network.PawchiveScraper.isPawchiveCreator(it) }
    }
    val savedPosts = remember(allSavedPosts) {
        allSavedPosts.filterNot { com.example.network.PawchiveScraper.isPawchiveSavedPost(it) }
    }
    val currentSort by viewModel.savedSortOption.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Model, 1 = Image, 2 = Video
    val (pagerState, selectSavedTab) = rememberSyncedTabPagerState(
        selectedTab = selectedTab,
        pageCount = 3,
        onTabSelected = { selectedTab = it }
    )
    val displayTab = if (pagerState.isScrollInProgress) pagerState.targetPage else selectedTab
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var isSearchExpanded by rememberSaveable { mutableStateOf(searchQuery.isNotEmpty()) }
    var showSortSheet by rememberSaveable { mutableStateOf(false) }

    val filteredCreators = remember(savedCreators, searchQuery, currentSort) {
        filterAndSortSavedCreators(
            creators = savedCreators,
            searchQuery = searchQuery,
            sortOption = currentSort
        )
    }

    val filteredImages = remember(savedPosts, searchQuery, currentSort) {
        filterAndSortSavedPosts(
            posts = savedPosts,
            searchQuery = searchQuery,
            sortOption = currentSort
        ) { post ->
            val attachments = post.mediaItem.postAttachments.ifEmpty { listOf(post.mediaItem) }
            attachments.any { it.kind == "image" || it.kind == "gif" }
        }
    }

    val filteredVideos = remember(savedPosts, searchQuery, currentSort) {
        filterAndSortSavedPosts(
            posts = savedPosts,
            searchQuery = searchQuery,
            sortOption = currentSort
        ) { post ->
            val attachments = post.mediaItem.postAttachments.ifEmpty { listOf(post.mediaItem) }
            attachments.any { it.kind == "video" }
        }
    }

    val isSearching = searchQuery.isNotBlank()
    val creatorsScrollKey = remember(currentSort) {
        "onlyhaven_saved_models_${currentSort.name}"
    }
    val creatorsListState = rememberRestorableLazyListState(
        scrollKey = creatorsScrollKey,
        viewModel = viewModel,
        itemCount = if (filteredCreators.isEmpty()) 0 else filteredCreators.size + 1,
        isSearchActive = isSearching
    )
    val imagesScrollKey = remember(currentSort) {
        "onlyhaven_saved_images_${currentSort.name}"
    }
    val imagesGridState = rememberRestorableLazyGridState(
        scrollKey = imagesScrollKey,
        viewModel = viewModel,
        itemCount = if (filteredImages.isEmpty()) 0 else filteredImages.size + 1,
        isSearchActive = isSearching
    )
    val videosScrollKey = remember(currentSort) {
        "onlyhaven_saved_videos_${currentSort.name}"
    }
    val videosGridState = rememberRestorableLazyGridState(
        scrollKey = videosScrollKey,
        viewModel = viewModel,
        itemCount = if (filteredVideos.isEmpty()) 0 else filteredVideos.size + 1,
        isSearchActive = isSearching
    )

    var selectedPreviewPost by remember { mutableStateOf<OnlyhavenSavedPost?>(null) }
    var selectedPreviewTab by remember { mutableIntStateOf(0) }
    var lastPreviewCreator by remember { mutableStateOf<OnlyhavenCreator?>(null) }

    val activePreviewCreator = remember(selectedPreviewPost, savedCreators) {
        val post = selectedPreviewPost ?: return@remember null
        savedCreators.find {
            it.service.equals(post.creatorService, ignoreCase = true) &&
                it.id.equals(post.creatorId, ignoreCase = true)
        } ?: OnlyhavenCreator(
            id = post.creatorId,
            name = post.creatorName,
            displayName = post.creatorDisplayName.ifBlank { post.creatorName },
            service = post.creatorService,
            profileUrl = "",
            avatarUrl = post.creatorAvatarUrl,
            headerUrl = ""
        )
    }
    LaunchedEffect(activePreviewCreator) {
        if (activePreviewCreator != null) {
            lastPreviewCreator = activePreviewCreator
        }
    }

    com.example.ui.components.SafeScreenBackHandler {
        com.example.ui.components.handleScreenBack(
            hasActiveOverlay = selectedPreviewPost != null,
            onDismissOverlay = { selectedPreviewPost = null },
            isSearchExpanded = isSearchExpanded,
            searchQuery = searchQuery,
            onClearSearch = { searchQuery = "" },
            onCollapseSearch = { isSearchExpanded = false },
            clearSearchOnHeaderBack = true,
            onExitScreen = { viewModel.navigateBack() }
        )
    }

    val statusBarTopPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(modifier = Modifier.fillMaxSize().appScreenBackground(settingsColors.background)) {
        Scaffold(
            containerColor = appScaffoldContainerColor(settingsColors.background),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                val searchPlaceholder = when (displayTab) {
                    0 -> "Search saved creators..."
                    1 -> "Search saved images..."
                    else -> "Search saved videos..."
                }
                OnlyhavenSettingsTopBar(
                    title = "Saved",
                    statusBarTopPadding = statusBarTopPadding,
                    isSearchExpanded = isSearchExpanded,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    onToggleSearch = {
                        if (isSearchExpanded) {
                            searchQuery = ""
                            isSearchExpanded = false
                        } else {
                            isSearchExpanded = true
                        }
                    },
                    onOpenSort = { showSortSheet = true },
                    hasActiveFilterDot = currentSort != SavedSortOption.RECENTLY_ADDED,
                    onBack = {
                        com.example.ui.components.handleScreenBack(
                            hasActiveOverlay = selectedPreviewPost != null,
                            onDismissOverlay = { selectedPreviewPost = null },
                            isSearchExpanded = isSearchExpanded,
                            searchQuery = searchQuery,
                            onClearSearch = { searchQuery = "" },
                            onCollapseSearch = { isSearchExpanded = false },
                            clearSearchOnHeaderBack = true,
                            onExitScreen = { viewModel.navigateBack() }
                        )
                    },
                    searchPlaceholder = searchPlaceholder,
                    searchToggleTestTag = "saved_onlyhaven_search_toggle_button",
                    searchInputTestTag = "saved_onlyhaven_search_input",
                    colors = settingsColors
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .appInnerSurfaceBackground(settingsColors.background)
                    .padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                SlidingCapsuleTabBar(
                    tabs = remember {
                        listOf(
                            "Creator" to AppIconRole.ACTOR,
                            "Image" to AppIconRole.GALLERY,
                            "Video" to AppIconRole.VIDEOCAM
                        )
                    },
                    selectedIndex = displayTab,
                    onSelectTab = selectSavedTab,
                    colors = settingsColors,
                    testTagPrefix = "saved_tab",
                    pagerState = pagerState
                )

                // Tab Content Area
                Box(modifier = Modifier.fillMaxSize()) {
                    ElasticTabHorizontalPager(
                        state = pagerState,
                        pageCount = 3,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("saved_onlyhaven_pager")
                    ) { tab ->
                        when (tab) {
                            0 -> {
                                if (filteredCreators.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = SettingsTokens.PageGutter, vertical = 20.dp),
                                        contentAlignment = Alignment.TopCenter
                                    ) {
                                        DirectoryEmptyStateCard(
                                            icon = appIcon(AppIconRole.HEART),
                                            title = if (searchQuery.isNotBlank()) "No matching saved creators" else "No saved creators yet",
                                            subtitle = if (searchQuery.isNotBlank()) {
                                                "Try searching with a different creator name or handle."
                                            } else {
                                                "Tap the heart button on any Onlyhaven creator to save them here."
                                            },
                                            colors = settingsColors,
                                            modifier = Modifier
                                                .widthIn(max = 600.dp)
                                                .testTag("saved_creators_empty_card")
                                        )
                                    }
                                } else {
                                    LazyColumn(
                                        state = creatorsListState,
                                        contentPadding = PaddingValues(
                                            start = SettingsTokens.PageGutter,
                                            end = SettingsTokens.PageGutter,
                                            top = 4.dp,
                                            bottom = navBarBottomPadding + 16.dp
                                        ),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .testTag("saved_creators_list")
                                    ) {
                                        item(key = "saved_models_header") {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .widthIn(max = 600.dp)
                                            ) {
                                                SettingsSectionHeader(
                                                    text = "Saved Creators (${filteredCreators.size}) · ${currentSort.label}"
                                                )
                                            }
                                        }

                                        itemsIndexed(
                                            items = filteredCreators,
                                            key = { idx, creator ->
                                                val s = creator.service.trim().lowercase(java.util.Locale.US)
                                                val id = creator.id.trim().lowercase(java.util.Locale.US)
                                                if (id.isNotEmpty()) "saved_${s}_$id" else "saved_${s}_idx_$idx"
                                            },
                                            contentType = { _, _ -> "onlyhaven_saved_creator_row" }
                                        ) { index, creator ->
                                            OnlyhavenModelRow(
                                                creator = creator,
                                                palette = palette,
                                                accent = accent,
                                                circleBorderColor = settingsColors.divider,
                                                isSaved = true,
                                                onToggleSave = { viewModel.toggleSaveOnlyhavenCreator(creator) },
                                                onClick = { viewModel.navigateTo(ScreenState.OnlyhavenCreatorDetails(creator)) },
                                                itemShape = directoryGroupedItemShape(index, filteredCreators.size),
                                                colors = settingsColors,
                                                showDivider = index < filteredCreators.lastIndex,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .widthIn(max = 600.dp)
                                                    .animateItem(
                                                        fadeInSpec = AppMotion.DefaultFloatSpec,
                                                        placementSpec = AppMotion.DefaultIntOffsetSpec,
                                                        fadeOutSpec = AppMotion.DefaultFloatSpec
                                                    )
                                            )
                                        }
                                    }
                                }
                            }

                            1 -> {
                                if (filteredImages.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = SettingsTokens.PageGutter, vertical = 20.dp),
                                        contentAlignment = Alignment.TopCenter
                                    ) {
                                        DirectoryEmptyStateCard(
                                            icon = appIcon(AppIconRole.GALLERY),
                                            title = if (searchQuery.isNotBlank()) "No matching saved images" else "No saved images yet",
                                            subtitle = if (searchQuery.isNotBlank()) {
                                                "Try a different search query."
                                            } else {
                                                "Images you save from creator profiles will appear here."
                                            },
                                            colors = settingsColors,
                                            modifier = Modifier
                                                .widthIn(max = 600.dp)
                                                .testTag("saved_images_empty_card")
                                        )
                                    }
                                } else {
                                    LazyVerticalGrid(
                                        state = imagesGridState,
                                        columns = GridCells.Fixed(3),
                                        contentPadding = PaddingValues(
                                            top = 4.dp,
                                            bottom = navBarBottomPadding + 16.dp
                                        ),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .testTag("saved_images_grid")
                                    ) {
                                        item(
                                            key = "saved_images_header",
                                            span = { GridItemSpan(maxLineSpan) }
                                        ) {
                                            val sortLabel = if (currentSort == SavedSortOption.MOST_POSTS) "Most Attachments" else currentSort.label
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = SettingsTokens.PageGutter)
                                            ) {
                                                SettingsSectionHeader(
                                                    text = "Saved Images (${filteredImages.size}) · $sortLabel"
                                                )
                                            }
                                        }
                                        itemsIndexed(
                                            items = filteredImages,
                                            key = { idx, item -> "saved_img_${item.creatorService.lowercase(java.util.Locale.US)}_${item.id.lowercase(java.util.Locale.US)}_${idx}" },
                                            contentType = { _, _ -> "onlyhaven_saved_image_cell" }
                                        ) { _, savedPost ->
                                            val attachments = savedPost.mediaItem.postAttachments.ifEmpty {
                                                listOf(savedPost.mediaItem)
                                            }
                                            val targetImg = attachments.firstOrNull {
                                                it.kind == "image" || it.kind == "gif"
                                            } ?: savedPost.mediaItem

                                            OnlyhavenMediaGridItem(
                                                mediaItem = savedPost.mediaItem,
                                                targetAttachment = targetImg,
                                                palette = palette,
                                                onClick = {
                                                    selectedPreviewTab = 1
                                                    selectedPreviewPost = savedPost
                                                },
                                                modifier = Modifier.testTag("saved_image_cell_${savedPost.id}")
                                            )
                                        }
                                    }
                                }
                            }

                            2 -> {
                                if (filteredVideos.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = SettingsTokens.PageGutter, vertical = 20.dp),
                                        contentAlignment = Alignment.TopCenter
                                    ) {
                                        DirectoryEmptyStateCard(
                                            icon = appIcon(AppIconRole.VIDEOCAM),
                                            title = if (searchQuery.isNotBlank()) "No matching saved videos" else "No saved videos yet",
                                            subtitle = if (searchQuery.isNotBlank()) {
                                                "Try a different search query."
                                            } else {
                                                "Videos you save from creator profiles will appear here."
                                            },
                                            colors = settingsColors,
                                            modifier = Modifier
                                                .widthIn(max = 600.dp)
                                                .testTag("saved_videos_empty_card")
                                        )
                                    }
                                } else {
                                    LazyVerticalGrid(
                                        state = videosGridState,
                                        columns = GridCells.Fixed(3),
                                        contentPadding = PaddingValues(
                                            top = 4.dp,
                                            bottom = navBarBottomPadding + 16.dp
                                        ),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .testTag("saved_videos_grid")
                                    ) {
                                        item(
                                            key = "saved_videos_header",
                                            span = { GridItemSpan(maxLineSpan) }
                                        ) {
                                            val sortLabel = if (currentSort == SavedSortOption.MOST_POSTS) "Most Attachments" else currentSort.label
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = SettingsTokens.PageGutter)
                                            ) {
                                                SettingsSectionHeader(
                                                    text = "Saved Videos (${filteredVideos.size}) · $sortLabel"
                                                )
                                            }
                                        }
                                        itemsIndexed(
                                            items = filteredVideos,
                                            key = { idx, item -> "saved_vid_${item.creatorService.lowercase(java.util.Locale.US)}_${item.id.lowercase(java.util.Locale.US)}_${idx}" },
                                            contentType = { _, _ -> "onlyhaven_saved_video_cell" }
                                        ) { _, savedPost ->
                                            val attachments = savedPost.mediaItem.postAttachments.ifEmpty {
                                                listOf(savedPost.mediaItem)
                                            }
                                            val targetVid = attachments.firstOrNull {
                                                it.kind == "video"
                                            } ?: savedPost.mediaItem

                                            OnlyhavenMediaGridItem(
                                                mediaItem = savedPost.mediaItem,
                                                targetAttachment = targetVid,
                                                palette = palette,
                                                onClick = {
                                                    selectedPreviewTab = 2
                                                    selectedPreviewPost = savedPost
                                                },
                                                modifier = Modifier.testTag("saved_video_cell_${savedPost.id}")
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val showScrollToTop by remember {
                        derivedStateOf {
                            val currentTab = if (pagerState.isScrollInProgress) pagerState.targetPage else pagerState.currentPage
                            when (currentTab) {
                                0 -> creatorsListState.firstVisibleItemIndex > 2 ||
                                    (creatorsListState.firstVisibleItemIndex > 0 && creatorsListState.firstVisibleItemScrollOffset > 80)
                                1 -> imagesGridState.firstVisibleItemIndex > 5
                                else -> videosGridState.firstVisibleItemIndex > 5
                            }
                        }
                    }

                    ScrollToTopButton(
                        visible = showScrollToTop,
                        onClick = {
                            coroutineScope.launch {
                                when (pagerState.currentPage) {
                                    0 -> creatorsListState.scrollToTopAndReset(creatorsScrollKey, viewModel)
                                    1 -> imagesGridState.scrollToTopAndReset(imagesScrollKey, viewModel)
                                    else -> videosGridState.scrollToTopAndReset(videosScrollKey, viewModel)
                                }
                            }
                        },
                        modifier = Modifier.align(Alignment.BottomEnd),
                        size = 42.dp,
                        bottomPadding = navBarBottomPadding + 20.dp,
                        endPadding = 18.dp
                    )
                }
            }
        }

        val previewCreator = activePreviewCreator
            ?: lastPreviewCreator
            ?: OnlyhavenCreator(
                id = "",
                name = "",
                displayName = "",
                service = "onlyfans",
                profileUrl = "",
                avatarUrl = "",
                headerUrl = ""
            )
        val previewMedia = selectedPreviewPost?.mediaItem
        val initialAttachmentIndex = remember(previewMedia, selectedPreviewTab) {
            val postItem = previewMedia ?: return@remember 0
            val postAttachments = postItem.postAttachments.ifEmpty { listOf(postItem) }
            when (selectedPreviewTab) {
                1 -> postAttachments.indexOfFirst { it.kind == "image" || it.kind == "gif" }.coerceAtLeast(0)
                2 -> postAttachments.indexOfFirst { it.kind == "video" }.coerceAtLeast(0)
                else -> 0
            }
        }
        OnlyhavenPreviewOverlay(
            parentPost = previewMedia,
            creator = previewCreator,
            initialIndex = initialAttachmentIndex,
            onDismiss = { selectedPreviewPost = null },
            viewModel = viewModel,
            onCreatorClick = if (previewCreator.id.isNotBlank() || previewCreator.name.isNotBlank()) {
                { targetCreator ->
                    selectedPreviewPost = null
                    viewModel.navigateTo(ScreenState.OnlyhavenCreatorDetails(targetCreator))
                }
            } else null
        )

        if (showSortSheet) {
            val sortSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            SettingsModalBottomSheet(
                title = "Sort Saved",
                onDismissRequest = { showSortSheet = false },
                sheetState = sortSheetState,
                colors = settingsColors,
                trailingAction = if (currentSort != SavedSortOption.RECENTLY_ADDED) {
                    {
                        val animatedDismiss = LocalBottomSheetDismiss.current ?: { showSortSheet = false }
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(CircleShape)
                                .clickable {
                                    viewModel.savedSortOption.value = SavedSortOption.RECENTLY_ADDED
                                    animatedDismiss()
                                }
                                .testTag("saved_onlyhaven_sort_reset_button"),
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
                                    text = "Reset",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accent
                                )
                            }
                        }
                    }
                } else null,
                modifier = Modifier.testTag("saved_onlyhaven_sort_bottom_sheet")
            ) {
                val animatedDismiss = LocalBottomSheetDismiss.current ?: { showSortSheet = false }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    GroupedCard(colors = settingsColors) {
                        SavedSortOption.entries.forEachIndexed { index, option ->
                            if (index > 0) {
                                SettingsDivider(colors = settingsColors)
                            }
                            val optionLabel = if (option == SavedSortOption.MOST_POSTS && displayTab > 0) {
                                "Most Attachments"
                            } else {
                                option.label
                            }
                            SettingsBottomSheetOptionRow(
                                title = optionLabel,
                                selected = currentSort == option,
                                colors = settingsColors,
                                modifier = Modifier.testTag("saved_sort_option_${option.name.lowercase(java.util.Locale.US)}"),
                                onClick = {
                                    viewModel.savedSortOption.value = option
                                    animatedDismiss()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
