package com.example.ui.screens.instagram

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.network.InstagramClient
import com.example.network.InstagramPost
import com.example.network.InstagramStoryReel
import com.example.ui.MainViewModel
import com.example.ui.components.GroupedCard
import com.example.ui.components.HeaderActionIconButton
import com.example.ui.components.SafeScreenBackHandler
import com.example.ui.components.SettingsCircleIconButton
import com.example.ui.components.SettingsColors
import com.example.ui.components.SettingsSectionHeader
import com.example.ui.components.SettingsTokens
import com.example.ui.components.rememberSettingsColors
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.appHeaderBackground
import com.example.ui.theme.appInnerSurfaceBackground
import com.example.ui.theme.appScaffoldContainerColor
import com.example.ui.theme.appScreenBackground
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import kotlin.math.abs

@Composable
internal fun rememberInstagramViewModel(): InstagramViewModel {
    val context = LocalContext.current
    val owner = remember(context) { context.findComponentActivity() }
    return if (owner != null) {
        viewModel(viewModelStoreOwner = owner)
    } else {
        viewModel()
    }
}

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstagramScreen(
    mainViewModel: MainViewModel,
    onOpenProfile: (String) -> Unit,
    onOpenSaved: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val igViewModel = rememberInstagramViewModel()
    val state by igViewModel.hubState.collectAsStateWithLifecycle()
    val appSettings by mainViewModel.settings.collectAsStateWithLifecycle()
    val colors = rememberSettingsColors()
    val accent = LocalAccentColor.current

    var showLoginSheet by rememberSaveable { mutableStateOf(false) }
    var loginInitialUrl by rememberSaveable { mutableStateOf(InstagramClient.LOGIN_URL) }
    var showAccountSheet by rememberSaveable { mutableStateOf(false) }
    var showLookupSheet by rememberSaveable { mutableStateOf(false) }
    var activePostViewerId by rememberSaveable { mutableStateOf<String?>(null) }

    val activePostViewer: InstagramPost? = remember(activePostViewerId, state.feedPosts, state.savedPosts) {
        val targetId = activePostViewerId ?: return@remember null
        state.feedPosts.firstOrNull { it.id == targetId }
            ?: state.savedPosts.firstOrNull { it.id == targetId }
    }

    SafeScreenBackHandler(
        enabled = activePostViewer == null && state.activeStoryReel == null && !showLoginSheet,
        onBack = onBack
    )

    LaunchedEffect(state.session.isLoggedIn) {
        if (state.session.isLoggedIn) {
            igViewModel.ensureInitialLoad()
        }
    }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val subtitleText = when {
        state.session.isLoggedIn && state.session.username.isNotBlank() -> "@${state.session.username}"
        state.session.isLoggedIn -> "Web session active"
        else -> "Sign in via Web"
    }

    val allowInlineVideo = activePostViewer == null &&
        state.activeStoryReel == null &&
        !showLoginSheet &&
        !showAccountSheet &&
        !showLookupSheet

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize().appScreenBackground(colors.background),
            containerColor = appScaffoldContainerColor(colors.background),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .appInnerSurfaceBackground(colors.background)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .appHeaderBackground(colors.background)
                            .padding(top = statusTop)
                    ) {
                        val isRadialNavEnabled = com.example.ui.screens.LocalIsRadialNavEnabled.current
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                                .height(SettingsTokens.TopBarHeight)
                                .align(Alignment.Center)
                                .padding(horizontal = 10.dp)
                        ) {
                            if (!isRadialNavEnabled) {
                                SettingsCircleIconButton(
                                    icon = appIcon(AppIconRole.BACK),
                                    contentDescription = "Back",
                                    onClick = onBack,
                                    colors = colors,
                                    modifier = Modifier.testTag("instagram_back_button")
                                )
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(
                                        start = if (isRadialNavEnabled) 8.dp else 10.dp,
                                        end = 6.dp
                                    )
                            ) {
                                Text(
                                    text = stringResource(R.string.instagram_title),
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 18.sp
                                    ),
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = subtitleText,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    color = if (state.session.isLoggedIn) accent else colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            HeaderActionIconButton(
                                onClick = onOpenSaved,
                                containerColor = colors.buttonContainer,
                                colors = colors,
                                modifier = Modifier.testTag("instagram_header_saved_button")
                            ) { iconSize, _ ->
                                Icon(
                                    imageVector = appIcon(AppIconRole.BOOKMARK),
                                    contentDescription = stringResource(R.string.instagram_open_saved_cd),
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(iconSize)
                                )
                            }
                            HeaderActionIconButton(
                                onClick = { showLookupSheet = true },
                                containerColor = colors.buttonContainer,
                                colors = colors,
                                modifier = Modifier.testTag("instagram_lookup_profile_button")
                            ) { iconSize, _ ->
                                Icon(
                                    imageVector = appIcon(AppIconRole.SEARCH),
                                    contentDescription = stringResource(R.string.instagram_search_profile_cd),
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(iconSize)
                                )
                            }
                            HeaderActionIconButton(
                                onClick = { showAccountSheet = true },
                                containerColor = colors.buttonContainer,
                                colors = colors,
                                modifier = Modifier.testTag("instagram_account_button"),
                                overlay = if (state.session.isLoggedIn) {
                                    { circles ->
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .offset(
                                                    x = if (circles) (-8).dp else (-10).dp,
                                                    y = if (circles) 8.dp else 10.dp
                                                )
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(accent)
                                        )
                                    }
                                } else null
                            ) { iconSize, _ ->
                                Icon(
                                    imageVector = appIcon(AppIconRole.ACTOR),
                                    contentDescription = stringResource(R.string.instagram_account_cd),
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(iconSize)
                                )
                            }
                        }
                    }
                }
            }
        ) { paddingValues ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = paddingValues.calculateTopPadding())
                    .navigationBarsPadding()
                    .clipToBounds()
            ) {
                if (!state.session.isLoggedIn) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = SettingsTokens.PageGutter, vertical = 28.dp),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        InstagramNoticeCard(
                            title = "Connect Instagram",
                            subtitle = "Sign in through Instagram Web to browse your Feed, Stories, Actor Profiles, and account Bookmarks (Saved). Cookies stay encrypted on this device only.",
                            actionLabel = stringResource(R.string.instagram_sign_in_web),
                            onAction = {
                                loginInitialUrl = InstagramClient.LOGIN_URL
                                showLoginSheet = true
                            },
                            colors = colors,
                            useInstagramIcon = true,
                            modifier = Modifier.widthIn(max = 520.dp)
                        )
                    }
                } else {
                    InstagramFeedTabContent(
                        state = state,
                        colors = colors,
                        accent = accent,
                        blurCovers = appSettings.blurCovers,
                        allowInlineVideo = allowInlineVideo,
                        onRefresh = { igViewModel.refreshFeedAndStories(force = true) },
                        onRetryStories = { igViewModel.refreshStoriesOnly() },
                        onLoadMore = { igViewModel.loadMoreFeed() },
                        onOpenStory = { reel -> igViewModel.openStoryForUser(reel.user, reel) },
                        onOpenProfile = onOpenProfile,
                        onOpenPost = { activePostViewerId = it.id },
                        onToggleBookmark = { igViewModel.toggleBookmark(it) },
                        onUpgradeMedia = { igViewModel.upgradePostMediaIfNeeded(it) },
                        onReAuth = {
                            loginInitialUrl = state.feedIssue.challengeUrl.ifBlank { InstagramClient.LOGIN_URL }
                            showLoginSheet = true
                        }
                    )
                }
            }
        }

        if (activePostViewer != null) {
            LaunchedEffect(activePostViewer.id) {
                igViewModel.upgradePostMediaIfNeeded(activePostViewer)
            }
            InstagramPostDetailViewer(
                post = activePostViewer,
                session = state.session,
                colors = colors,
                accent = accent,
                blurCovers = appSettings.blurCovers,
                isTogglingBookmark = activePostViewer.id in state.togglingSaveIds,
                onOpenProfile = { username ->
                    activePostViewerId = null
                    onOpenProfile(username)
                },
                onToggleBookmark = { igViewModel.toggleBookmark(it) },
                onDismiss = { activePostViewerId = null }
            )
        }

        val storyReel = state.activeStoryReel
        if (storyReel != null) {
            InstagramStoryViewer(
                reel = storyReel,
                items = state.activeStoryItems,
                isLoading = state.isLoadingStoryItems,
                errorMessage = state.storyError,
                session = state.session,
                colors = colors,
                blurCovers = appSettings.blurCovers,
                onRetry = { igViewModel.retryActiveStory() },
                onNextReel = { igViewModel.openNextStoryReel() },
                onUpgradeStoryMedia = { userId, item -> igViewModel.upgradeStoryMediaIfNeeded(userId, item) },
                onOpenProfile = { username ->
                    igViewModel.dismissStoryViewer()
                    onOpenProfile(username)
                },
                onDismiss = { igViewModel.dismissStoryViewer() }
            )
        }

        if (showLoginSheet) {
            InstagramLoginSheet(
                colors = colors,
                initialUrl = loginInitialUrl,
                onSessionCaptured = { captured ->
                    showLoginSheet = false
                    loginInitialUrl = InstagramClient.LOGIN_URL
                    igViewModel.onWebSessionCaptured(captured)
                },
                onDismiss = {
                    showLoginSheet = false
                    loginInitialUrl = InstagramClient.LOGIN_URL
                }
            )
        }
    }

    if (showAccountSheet) {
        InstagramAccountSheet(
            session = state.session,
            colors = colors,
            onSignInWeb = {
                loginInitialUrl = InstagramClient.LOGIN_URL
                showLoginSheet = true
            },
            onOpenOwnProfile = onOpenProfile,
            onSignOut = { igViewModel.signOut() },
            onDismiss = { showAccountSheet = false }
        )
    }

    if (showLookupSheet) {
        InstagramProfileLookupSheet(
            colors = colors,
            onOpenUsername = onOpenProfile,
            onDismiss = { showLookupSheet = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstagramSavedScreen(
    mainViewModel: MainViewModel,
    onOpenProfile: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val igViewModel = rememberInstagramViewModel()
    val state by igViewModel.hubState.collectAsStateWithLifecycle()
    val appSettings by mainViewModel.settings.collectAsStateWithLifecycle()
    val colors = rememberSettingsColors()
    val accent = LocalAccentColor.current

    var showLoginSheet by rememberSaveable { mutableStateOf(false) }
    var loginInitialUrl by rememberSaveable { mutableStateOf(InstagramClient.LOGIN_URL) }
    var activePostViewerId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastOpenedPostSnapshot by remember { mutableStateOf<InstagramPost?>(null) }

    val activePostViewer: InstagramPost? = remember(activePostViewerId, state.savedPosts, state.feedPosts, lastOpenedPostSnapshot) {
        val targetId = activePostViewerId ?: return@remember null
        state.savedPosts.firstOrNull { it.id == targetId }
            ?: state.feedPosts.firstOrNull { it.id == targetId }
            ?: lastOpenedPostSnapshot?.takeIf { it.id == targetId }
    }

    LaunchedEffect(activePostViewer?.id, activePostViewer?.hasSaved, activePostViewer?.mediaItems) {
        if (activePostViewer != null) {
            lastOpenedPostSnapshot = activePostViewer
        }
    }

    SafeScreenBackHandler(
        enabled = activePostViewer == null && !showLoginSheet,
        onBack = onBack
    )

    LaunchedEffect(state.session.isLoggedIn) {
        if (state.session.isLoggedIn) {
            igViewModel.ensureSavedLoaded()
        }
    }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val subtitleText = if (state.session.isLoggedIn && state.session.username.isNotBlank()) {
        "@${state.session.username}"
    } else {
        "Instagram Bookmarks"
    }

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize().appScreenBackground(colors.background),
            containerColor = appScaffoldContainerColor(colors.background),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .appHeaderBackground(colors.background)
                        .padding(top = statusTop)
                ) {
                    val isRadialNavEnabled = com.example.ui.screens.LocalIsRadialNavEnabled.current
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                            .height(SettingsTokens.TopBarHeight)
                            .align(Alignment.Center)
                            .padding(horizontal = 10.dp)
                    ) {
                        if (!isRadialNavEnabled) {
                            SettingsCircleIconButton(
                                icon = appIcon(AppIconRole.BACK),
                                contentDescription = "Back",
                                onClick = onBack,
                                colors = colors,
                                modifier = Modifier.testTag("instagram_saved_back_button")
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 10.dp, end = 6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.instagram_saved_title),
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp
                                ),
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = subtitleText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = if (state.session.isLoggedIn) accent else colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        HeaderActionIconButton(
                            onClick = { igViewModel.refreshSaved(force = true) },
                            containerColor = colors.buttonContainer,
                            colors = colors,
                            modifier = Modifier.testTag("instagram_saved_refresh_button")
                        ) { iconSize, _ ->
                            Icon(
                                imageVector = appIcon(AppIconRole.REFRESH),
                                contentDescription = "Refresh saved posts",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(iconSize)
                            )
                        }
                    }
                }
            }
        ) { paddingValues ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = paddingValues.calculateTopPadding())
                    .navigationBarsPadding()
                    .clipToBounds()
            ) {
                if (!state.session.isLoggedIn) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = SettingsTokens.PageGutter, vertical = 28.dp),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        InstagramNoticeCard(
                            title = "Connect Instagram",
                            subtitle = "Sign in through Instagram Web to view your saved bookmarks.",
                            actionLabel = stringResource(R.string.instagram_sign_in_web),
                            onAction = {
                                loginInitialUrl = InstagramClient.LOGIN_URL
                                showLoginSheet = true
                            },
                            colors = colors,
                            useInstagramIcon = true,
                            modifier = Modifier.widthIn(max = 520.dp)
                        )
                    }
                } else {
                    InstagramSavedTabContent(
                        state = state,
                        colors = colors,
                        blurCovers = appSettings.blurCovers,
                        onRefresh = { igViewModel.refreshSaved(force = true) },
                        onLoadMore = { igViewModel.loadMoreSaved() },
                        onOpenPost = {
                            lastOpenedPostSnapshot = it
                            activePostViewerId = it.id
                        },
                        onReAuth = {
                            loginInitialUrl = state.savedIssue.challengeUrl.ifBlank { InstagramClient.LOGIN_URL }
                            showLoginSheet = true
                        }
                    )
                }
            }
        }

        if (activePostViewer != null) {
            LaunchedEffect(activePostViewer.id) {
                igViewModel.upgradePostMediaIfNeeded(activePostViewer)
            }
            InstagramPostDetailViewer(
                post = activePostViewer,
                session = state.session,
                colors = colors,
                accent = accent,
                blurCovers = appSettings.blurCovers,
                isTogglingBookmark = activePostViewer.id in state.togglingSaveIds,
                onOpenProfile = { username ->
                    activePostViewerId = null
                    lastOpenedPostSnapshot = null
                    onOpenProfile(username)
                },
                onToggleBookmark = { toggled ->
                    lastOpenedPostSnapshot = toggled.copy(hasSaved = !toggled.hasSaved)
                    igViewModel.toggleBookmark(toggled)
                },
                onDismiss = {
                    activePostViewerId = null
                    lastOpenedPostSnapshot = null
                }
            )
        }

        if (showLoginSheet) {
            InstagramLoginSheet(
                colors = colors,
                initialUrl = loginInitialUrl,
                onSessionCaptured = { captured ->
                    showLoginSheet = false
                    loginInitialUrl = InstagramClient.LOGIN_URL
                    igViewModel.onWebSessionCaptured(captured, refreshFeed = false)
                    igViewModel.refreshSaved(force = true)
                },
                onDismiss = {
                    showLoginSheet = false
                    loginInitialUrl = InstagramClient.LOGIN_URL
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InstagramFeedTabContent(
    state: InstagramHubUiState,
    colors: SettingsColors,
    accent: Color,
    blurCovers: Boolean,
    allowInlineVideo: Boolean,
    onRefresh: () -> Unit,
    onRetryStories: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenStory: (InstagramStoryReel) -> Unit,
    onOpenProfile: (String) -> Unit,
    onOpenPost: (InstagramPost) -> Unit,
    onToggleBookmark: (InstagramPost) -> Unit,
    onUpgradeMedia: (InstagramPost) -> Unit,
    onReAuth: () -> Unit
) {
    val listState = rememberLazyListState()
    val pullState = rememberPullToRefreshState()
    var isFeedMuted by rememberSaveable { mutableStateOf(true) }

    val shouldLoadMore by remember {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = listState.layoutInfo.totalItemsCount
            total > 0 && lastVisible >= (total - 4).coerceAtLeast(0)
        }
    }
    LaunchedEffect(
        shouldLoadMore,
        state.feedMoreAvailable,
        state.isFeedLoadingMore,
        state.isFeedLoading,
        state.feedPosts.size,
        state.feedNextMaxId,
        state.feedIssue.kind
    ) {
        if (shouldLoadMore &&
            state.feedMoreAvailable &&
            !state.isFeedLoadingMore &&
            !state.isFeedLoading &&
            state.feedIssue.kind == InstagramIssueKind.NONE
        ) {
            onLoadMore()
        }
    }

    // Track single centered visible video post for smooth inline original-quality playback
    val activeInlineVideoPostId by remember(allowInlineVideo, state.feedPosts) {
        derivedStateOf {
            if (!allowInlineVideo) return@derivedStateOf null
            val layout = listState.layoutInfo
            val viewportCenter = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
            val videoPostIds = state.feedPosts
                .asSequence()
                .filter { p -> p.mediaItems.any { it.isVideo } }
                .map { it.id }
                .toHashSet()
            if (videoPostIds.isEmpty()) return@derivedStateOf null
            layout.visibleItemsInfo
                .asSequence()
                .mapNotNull { info ->
                    val id = info.key as? String ?: return@mapNotNull null
                    if (id !in videoPostIds) return@mapNotNull null
                    val itemCenter = info.offset + info.size / 2
                    id to abs(itemCenter - viewportCenter)
                }
                .minByOrNull { it.second }
                ?.first
        }
    }

    PullToRefreshBox(
        state = pullState,
        isRefreshing = state.isFeedLoading && state.feedPosts.isNotEmpty(),
        onRefresh = onRefresh,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = state.isFeedLoading && state.feedPosts.isNotEmpty(),
                containerColor = colors.cardContainer,
                color = colors.textPrimary,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        },
        modifier = Modifier.fillMaxSize()
    ) {
        val isRadialNavEnabled = com.example.ui.screens.LocalIsRadialNavEnabled.current
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                top = 6.dp,
                bottom = if (isRadialNavEnabled) 84.dp else 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxSize().testTag("instagram_feed_list")
        ) {
            if (state.storyReels.isNotEmpty()) {
                item(key = "stories_tray") {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 4.dp)
                    ) {
                        SettingsSectionHeader(text = "Stories")
                        GroupedCard(
                            colors = colors,
                            contentPadding = PaddingValues(vertical = 8.dp)
                        ) {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(state.storyReels, key = { it.user.id }) { reel ->
                                    InstagramStoryTrayItem(
                                        reel = reel,
                                        colors = colors,
                                        blurImages = blurCovers,
                                        onClick = { onOpenStory(reel) }
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (state.isStoriesLoading) {
                item(key = "stories_loading") {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 4.dp)
                    ) {
                        SettingsSectionHeader(text = "Stories")
                        GroupedCard(
                            colors = colors,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = accent,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(R.string.instagram_loading_stories),
                                    color = colors.textSecondary,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }
                }
            } else if (!state.storiesError.isNullOrBlank()) {
                val hidingRedundantAuthGate = state.feedPosts.isEmpty() && (
                    state.feedIssue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                        state.feedIssue.kind == InstagramIssueKind.CHALLENGE_REQUIRED
                    )
                if (!hidingRedundantAuthGate) {
                    item(key = "stories_error") {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 4.dp)
                        ) {
                            SettingsSectionHeader(text = "Stories")
                            GroupedCard(
                                colors = colors,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = appIcon(AppIconRole.WARNING),
                                        contentDescription = null,
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Stories unavailable",
                                            color = colors.textPrimary,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = state.storiesError.orEmpty(),
                                            color = colors.textSecondary,
                                            fontSize = 12.sp,
                                            lineHeight = 16.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Button(
                                        onClick = onRetryStories,
                                        shape = CircleShape,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = colors.buttonContainer,
                                            contentColor = colors.textPrimary
                                        ),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("instagram_stories_retry_button")
                                    ) {
                                        Text(
                                            text = "Retry",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (state.feedIssue.kind != InstagramIssueKind.NONE && state.feedPosts.isEmpty()) {
                item(key = "feed_issue") {
                    val needsAuth = state.feedIssue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                        state.feedIssue.kind == InstagramIssueKind.CHALLENGE_REQUIRED
                    Box(modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 8.dp)) {
                        InstagramNoticeCard(
                            title = when (state.feedIssue.kind) {
                                InstagramIssueKind.AUTH_REQUIRED -> "Session Expired"
                                InstagramIssueKind.CHALLENGE_REQUIRED -> "Verification Required"
                                InstagramIssueKind.RATE_LIMITED -> "Rate Limited"
                                else -> "Could Not Load Feed"
                            },
                            subtitle = state.feedIssue.message,
                            actionLabel = if (needsAuth) stringResource(R.string.instagram_sign_in_web) else "Retry",
                            onAction = if (needsAuth) onReAuth else onRefresh,
                            colors = colors
                        )
                    }
                }
            } else if (state.isFeedLoading && state.feedPosts.isEmpty()) {
                item(key = "feed_loading") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = accent)
                    }
                }
            } else if (state.feedPosts.isEmpty()) {
                item(key = "feed_empty") {
                    Box(modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 8.dp)) {
                        InstagramNoticeCard(
                            title = "Feed is Empty",
                            subtitle = "Follow accounts on Instagram or pull down to refresh.",
                            actionLabel = "Refresh",
                            onAction = onRefresh,
                            colors = colors,
                            useInstagramIcon = true
                        )
                    }
                }
            } else {
                items(state.feedPosts, key = { it.id }) { post ->
                    InstagramPostCard(
                        post = post,
                        userAgent = state.session.userAgent,
                        colors = colors,
                        accent = accent,
                        blurCovers = blurCovers,
                        isTogglingBookmark = post.id in state.togglingSaveIds,
                        isInlineVideoActive = post.id == activeInlineVideoPostId,
                        isMuted = isFeedMuted,
                        onToggleMute = { isFeedMuted = !isFeedMuted },
                        onOpenProfile = onOpenProfile,
                        onOpenMedia = onOpenPost,
                        onToggleBookmark = onToggleBookmark,
                        onUpgradeMedia = onUpgradeMedia
                    )
                }
            }

            if (state.isFeedLoadingMore) {
                item(key = "feed_loading_more") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = accent, modifier = Modifier.size(24.dp), strokeWidth = 2.4.dp)
                    }
                }
            } else if (state.feedPosts.isNotEmpty() && state.feedIssue.kind != InstagramIssueKind.NONE) {
                item(key = "feed_pagination_error") {
                    val needsAuth = state.feedIssue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                        state.feedIssue.kind == InstagramIssueKind.CHALLENGE_REQUIRED
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = SettingsTokens.PageGutter, vertical = 10.dp)
                    ) {
                        GroupedCard(
                            colors = colors,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = state.feedIssue.message.ifBlank { "Could not load more posts." },
                                    color = colors.textSecondary,
                                    fontSize = 12.5.sp,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = if (needsAuth) onReAuth else onLoadMore,
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.buttonContainer,
                                        contentColor = colors.textPrimary
                                    ),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("instagram_feed_retry_more_button")
                                ) {
                                    Text(
                                        text = if (needsAuth) stringResource(R.string.instagram_sign_in_web) else "Retry",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (state.feedPosts.isNotEmpty() && state.feedMoreAvailable) {
                item(key = "feed_load_more_footer") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Button(
                            onClick = onLoadMore,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.buttonContainer,
                                contentColor = colors.textPrimary
                            ),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("instagram_feed_load_more_button")
                        ) {
                            Text(
                                text = "Load more posts",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InstagramSavedTabContent(
    state: InstagramHubUiState,
    colors: SettingsColors,
    blurCovers: Boolean,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenPost: (InstagramPost) -> Unit,
    onReAuth: () -> Unit
) {
    val listState = rememberLazyListState()
    val pullState = rememberPullToRefreshState()
    val rows = remember(state.savedPosts) { state.savedPosts.chunked(3) }

    val shouldLoadMore by remember {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = listState.layoutInfo.totalItemsCount
            total > 0 && lastVisible >= total - 2
        }
    }
    LaunchedEffect(
        shouldLoadMore,
        state.savedMoreAvailable,
        state.isSavedLoadingMore,
        state.isSavedLoading,
        state.savedPosts.size,
        state.savedNextMaxId,
        state.savedIssue.kind
    ) {
        if (shouldLoadMore &&
            state.savedMoreAvailable &&
            !state.isSavedLoadingMore &&
            !state.isSavedLoading &&
            state.savedIssue.kind == InstagramIssueKind.NONE
        ) {
            onLoadMore()
        }
    }

    PullToRefreshBox(
        state = pullState,
        isRefreshing = state.isSavedLoading && state.savedPosts.isNotEmpty(),
        onRefresh = onRefresh,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = state.isSavedLoading && state.savedPosts.isNotEmpty(),
                containerColor = colors.cardContainer,
                color = colors.textPrimary,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        },
        modifier = Modifier.fillMaxSize()
    ) {
        val isRadialNavEnabled = com.example.ui.screens.LocalIsRadialNavEnabled.current
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = SettingsTokens.PageGutter,
                end = SettingsTokens.PageGutter,
                top = 6.dp,
                bottom = if (isRadialNavEnabled) 84.dp else 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxSize().testTag("instagram_saved_list")
        ) {
            if (state.savedIssue.kind != InstagramIssueKind.NONE && state.savedPosts.isEmpty()) {
                item(key = "saved_issue") {
                    val needsAuth = state.savedIssue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                        state.savedIssue.kind == InstagramIssueKind.CHALLENGE_REQUIRED
                    InstagramNoticeCard(
                        title = when (state.savedIssue.kind) {
                            InstagramIssueKind.AUTH_REQUIRED -> "Session Expired"
                            InstagramIssueKind.CHALLENGE_REQUIRED -> "Verification Required"
                            InstagramIssueKind.RATE_LIMITED -> "Rate Limited"
                            else -> "Could Not Load Bookmarks"
                        },
                        subtitle = state.savedIssue.message,
                        actionLabel = if (needsAuth) stringResource(R.string.instagram_sign_in_web) else stringResource(R.string.instagram_retry),
                        onAction = if (needsAuth) onReAuth else onRefresh,
                        colors = colors
                    )
                }
            } else if (state.isSavedLoading && state.savedPosts.isEmpty()) {
                item(key = "saved_loading") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = colors.textPrimary)
                    }
                }
            } else if (rows.isEmpty()) {
                item(key = "saved_empty") {
                    InstagramNoticeCard(
                        title = stringResource(R.string.instagram_saved_empty_title),
                        subtitle = stringResource(R.string.instagram_saved_empty_hint),
                        actionLabel = "Refresh",
                        onAction = onRefresh,
                        colors = colors,
                        useInstagramIcon = true
                    )
                }
            } else {
                items(rows.size, key = { rows[it].first().id }) { rowIndex ->
                    val rowItems = rows[rowIndex]
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowItems.forEach { post ->
                            InstagramGridTile(
                                post = post,
                                colors = colors,
                                blurCovers = blurCovers,
                                onClick = { onOpenPost(post) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(3 - rowItems.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            if (state.isSavedLoadingMore) {
                item(key = "saved_loading_more") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = colors.textPrimary, modifier = Modifier.size(24.dp), strokeWidth = 2.4.dp)
                    }
                }
            } else if (state.savedPosts.isNotEmpty() && state.savedIssue.kind != InstagramIssueKind.NONE) {
                item(key = "saved_pagination_error") {
                    val needsAuth = state.savedIssue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                        state.savedIssue.kind == InstagramIssueKind.CHALLENGE_REQUIRED
                    GroupedCard(
                        colors = colors,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = state.savedIssue.message.ifBlank { "Could not load more posts." },
                                color = colors.textSecondary,
                                fontSize = 12.5.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = if (needsAuth) onReAuth else onLoadMore,
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.buttonContainer,
                                    contentColor = colors.textPrimary
                                ),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("instagram_saved_retry_more_button")
                            ) {
                                Text(
                                    text = if (needsAuth) stringResource(R.string.instagram_sign_in_web) else stringResource(R.string.instagram_retry),
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            } else if (state.savedPosts.isNotEmpty() && state.savedMoreAvailable) {
                item(key = "saved_load_more_footer") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Button(
                            onClick = onLoadMore,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.buttonContainer,
                                contentColor = colors.textPrimary
                            ),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("instagram_saved_load_more_button")
                        ) {
                            Text(
                                text = stringResource(R.string.instagram_load_more),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}
