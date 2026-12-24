package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.MainViewModel
import com.example.ui.ScreenState
import com.example.ui.components.AppTophead
import com.example.ui.components.NavIconType
import com.example.ui.components.rememberSharedShimmerPhaseProvider
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.appScaffoldContainerColor
import com.example.ui.theme.appScreenBackground
import com.example.ui.theme.LocalVaultPalette

/**
 * Full 2-column grid view for Home Search Scene results (StashDB 16:9 or JAVStash 545:366),
 * mirroring Actor.kt's 2-column grid layout, card overlay interactions, and infinite scroll.
 */
@Composable
fun HomeSearchScenesScreen(
    viewModel: MainViewModel,
    query: String,
    isJavStash: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalVaultPalette.current
    val accent = LocalAccentColor.current
    val focusManager = LocalFocusManager.current
    val navBottomInset = LocalNavBarBottomInset.current

    val stashScenes by viewModel.homeSearchScenes.collectAsStateWithLifecycle()
    val javScenes by viewModel.homeSearchJavScenes.collectAsStateWithLifecycle()
    val stashTotalCount by viewModel.homeSearchScenesTotalCount.collectAsStateWithLifecycle()
    val javTotalCount by viewModel.homeSearchJavScenesTotalCount.collectAsStateWithLifecycle()
    val isSearchLoading by viewModel.isHomeSearchLoading.collectAsStateWithLifecycle()

    val isStashLoadingMore by viewModel.isHomeSearchScenesLoadingMore.collectAsStateWithLifecycle()
    val stashCanLoadMore by viewModel.homeSearchScenesCanLoadMore.collectAsStateWithLifecycle()
    val stashLoadMoreError by viewModel.homeSearchScenesLoadMoreError.collectAsStateWithLifecycle()
    val isJavLoadingMore by viewModel.isHomeSearchJavScenesLoadingMore.collectAsStateWithLifecycle()
    val javCanLoadMore by viewModel.homeSearchJavScenesCanLoadMore.collectAsStateWithLifecycle()
    val javLoadMoreError by viewModel.homeSearchJavScenesLoadMoreError.collectAsStateWithLifecycle()

    val rawScenes = if (isJavStash) javScenes else stashScenes
    val totalCount = if (isJavStash) javTotalCount else stashTotalCount
    val isLoadingMore = if (isJavStash) isJavLoadingMore else isStashLoadingMore
    val canLoadMore = if (isJavStash) javCanLoadMore else stashCanLoadMore
    val loadMoreError = if (isJavStash) javLoadMoreError else stashLoadMoreError

    val filterKey = remember(query, isJavStash) {
        "search_scenes_grid_${if (isJavStash) "jav" else "stash"}_${query.trim().lowercase()}"
    }
    var localFilterQuery by rememberSaveable(filterKey) { mutableStateOf("") }
    var isFilterExpanded by rememberSaveable(filterKey) { mutableStateOf(false) }

    val displayedScenes = remember(rawScenes, localFilterQuery) {
        val filter = localFilterQuery.trim().lowercase()
        if (filter.isEmpty()) {
            rawScenes
        } else {
            rawScenes.filter { scene ->
                scene.title.contains(filter, ignoreCase = true) ||
                    (scene.code?.contains(filter, ignoreCase = true) == true) ||
                    (scene.studioName?.contains(filter, ignoreCase = true) == true) ||
                    scene.femalePerformers.any { it.name.contains(filter, ignoreCase = true) }
            }
        }
    }

    val gridState = com.example.ui.components.rememberRestorableLazyGridState(
        scrollKey = filterKey,
        viewModel = viewModel,
        itemCount = displayedScenes.size,
        isLoading = isSearchLoading,
        isSearchActive = localFilterQuery.isNotBlank()
    )

    LaunchedEffect(gridState.isScrollInProgress) {
        if (gridState.isScrollInProgress) {
            focusManager.clearFocus()
        }
    }

    com.example.ui.components.SafeScreenBackHandler {
        com.example.ui.components.handleScreenBack(
            hasActiveOverlay = false,
            onDismissOverlay = {},
            isSearchExpanded = isFilterExpanded,
            searchQuery = localFilterQuery,
            onClearSearch = { localFilterQuery = "" },
            onCollapseSearch = { isFilterExpanded = false },
            clearSearchOnHeaderBack = false,
            onExitScreen = onBack
        )
    }

    val shouldTriggerLoadMore by remember(
        gridState,
        displayedScenes.size,
        canLoadMore,
        loadMoreError,
        isSearchLoading,
        isLoadingMore,
        localFilterQuery
    ) {
        derivedStateOf {
            if (!canLoadMore ||
                loadMoreError != null ||
                isSearchLoading ||
                isLoadingMore ||
                displayedScenes.isEmpty() ||
                localFilterQuery.isNotBlank()
            ) {
                false
            } else {
                val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= (displayedScenes.size - 4).coerceAtLeast(0)
            }
        }
    }

    LaunchedEffect(shouldTriggerLoadMore) {
        if (shouldTriggerLoadMore) {
            viewModel.loadMoreHomeSearchScenes(isJav = isJavStash)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize().appScreenBackground(palette.bg),
        containerColor = appScaffoldContainerColor(palette.bg),
        contentWindowInsets = WindowInsets.statusBars,
        topBar = {
            AppTophead(
                title = if (isJavStash) {
                    stringResource(R.string.home_search_scenes_title_jav)
                } else {
                    stringResource(R.string.home_search_scenes_title_stash)
                },
                navIconType = NavIconType.BACK,
                onNavClick = {
                    com.example.ui.components.handleScreenBack(
                        hasActiveOverlay = false,
                        onDismissOverlay = {},
                        isSearchExpanded = isFilterExpanded,
                        searchQuery = localFilterQuery,
                        onClearSearch = { localFilterQuery = "" },
                        onCollapseSearch = { isFilterExpanded = false },
                        clearSearchOnHeaderBack = true,
                        onExitScreen = onBack
                    )
                },
                searchQuery = localFilterQuery,
                onSearchQueryChange = { localFilterQuery = it },
                isSearchExpanded = isFilterExpanded,
                onSearchExpandedChange = { isFilterExpanded = it },
                searchPlaceholder = stringResource(R.string.home_search_scenes_filter_placeholder),
                searchTestTag = "home_search_scenes_filter_input",
                onSearchSubmit = { focusManager.clearFocus() },
                showBorder = false,
                actions = {
                    com.example.ui.components.TopheadSearchActionButton(
                        isExpanded = isFilterExpanded,
                        onToggle = {
                            if (isFilterExpanded) {
                                isFilterExpanded = false
                                localFilterQuery = ""
                            } else {
                                isFilterExpanded = true
                            }
                        },
                        contentDescription = stringResource(R.string.home_search_scenes_filter_cd),
                        testTag = "home_search_scenes_filter_button"
                    )
                }
            )
        }
    ) { paddingValues ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = paddingValues.calculateTopPadding())
        ) {
            val gridColumns = when {
                maxWidth >= 840.dp -> 4
                maxWidth >= 600.dp -> 3
                else -> 2
            }

            when {
                isSearchLoading && displayedScenes.isEmpty() -> {
                    val sharedPhaseProvider = rememberSharedShimmerPhaseProvider(active = true)
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridColumns),
                        userScrollEnabled = false,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("home_search_scenes_skeleton_grid"),
                        contentPadding = PaddingValues(
                            start = 14.dp,
                            end = 14.dp,
                            top = 8.dp,
                            bottom = navBottomInset
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        items(gridColumns * 3, key = { "search_grid_init_skel_$it" }) {
                            CompactCatalogLinkCardSkeleton(
                                isJavStash = isJavStash,
                                phaseProvider = sharedPhaseProvider,
                                cardIndex = it,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                displayedScenes.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(
                                start = 28.dp,
                                end = 28.dp,
                                top = 56.dp,
                                bottom = navBottomInset
                            ),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = if (localFilterQuery.isNotBlank()) {
                                    stringResource(R.string.home_search_scenes_empty_filtered, localFilterQuery)
                                } else {
                                    stringResource(R.string.home_search_scenes_empty, query)
                                },
                                color = palette.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center
                            )
                            if (localFilterQuery.isNotBlank()) {
                                TextButton(
                                    onClick = { localFilterQuery = "" },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text(
                                        text = stringResource(R.string.home_search_scenes_clear_filter),
                                        color = accent,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    val loadingMorePhaseProvider = rememberSharedShimmerPhaseProvider(active = isLoadingMore)
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(gridColumns),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("home_search_scenes_grid"),
                        contentPadding = PaddingValues(
                            start = 14.dp,
                            end = 14.dp,
                            top = 8.dp,
                            bottom = navBottomInset
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        item(
                            key = "search_scenes_summary_header",
                            span = { GridItemSpan(maxLineSpan) }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(palette.cardBg.copy(alpha = 0.72f))
                                    .border(1.dp, palette.border.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.home_search_scenes_summary_query, query),
                                    color = palette.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                val headerScenesCount = if (localFilterQuery.isBlank() && totalCount > 0) totalCount else displayedScenes.size
                                Text(
                                    text = stringResource(
                                        R.string.home_search_scenes_summary_count,
                                        headerScenesCount
                                    ),
                                    color = palette.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        items(displayedScenes, key = { it.id }) { scene ->
                            CompactCatalogLinkCard(
                                scene = scene,
                                onActorClick = { perf ->
                                    if (perf != null) {
                                        viewModel.openHomeCatalogActor(scene, perf)
                                    }
                                },
                                onStudioClick = {
                                    viewModel.openHomeCatalogStudio(scene)
                                },
                                onCardClick = {
                                    viewModel.navigateTo(ScreenState.StashSceneDetails(scene))
                                },
                                onRequestSexMexCoverRefresh = viewModel::requestSexMexCoverRefresh,
                                onRequestPornhubCoverRefresh = viewModel::requestPornhubCoverRefresh,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (isLoadingMore) {
                            item(
                                key = "search_grid_loading_more_footer",
                                span = { GridItemSpan(maxLineSpan) }
                            ) {
                                PaginationLoadingMoreBanner(
                                    modifier = Modifier.testTag("home_search_scenes_loading_more_indicator")
                                )
                            }

                            items(gridColumns, key = { "search_grid_more_skel_$it" }) {
                                CompactCatalogLinkCardSkeleton(
                                    isJavStash = isJavStash,
                                    phaseProvider = loadingMorePhaseProvider,
                                    cardIndex = it,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        } else if (loadMoreError != null && localFilterQuery.isBlank()) {
                            item(
                                key = "search_grid_load_more_error",
                                span = { GridItemSpan(maxLineSpan) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(palette.cardBg)
                                        .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = loadMoreError,
                                        color = palette.textSecondary,
                                        fontSize = 12.5.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    TextButton(
                                        onClick = { viewModel.loadMoreHomeSearchScenes(isJav = isJavStash) },
                                        colors = ButtonDefaults.textButtonColors(contentColor = accent),
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("home_search_scenes_load_more_retry_button")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.home_search_retry),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.5.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
