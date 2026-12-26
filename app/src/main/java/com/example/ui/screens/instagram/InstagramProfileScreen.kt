package com.example.ui.screens.instagram

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.network.InstagramPost
import com.example.ui.MainViewModel
import com.example.ui.components.GroupedCard
import com.example.ui.components.HeaderActionIconButton
import com.example.ui.components.SafeScreenBackHandler
import com.example.ui.components.SettingsCircleIconButton
import com.example.ui.components.SettingsTokens
import com.example.ui.components.SlidingCapsuleTabBar
import com.example.ui.components.rememberSettingsColors
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.appHeaderBackground
import com.example.ui.theme.appScaffoldContainerColor
import com.example.ui.theme.appScreenBackground
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstagramProfileScreen(
    username: String,
    mainViewModel: MainViewModel,
    onOpenProfile: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val igViewModel = rememberInstagramViewModel()
    val hubState by igViewModel.hubState.collectAsStateWithLifecycle()
    val profileMap by igViewModel.profileStates.collectAsStateWithLifecycle()
    val appSettings by mainViewModel.settings.collectAsStateWithLifecycle()
    val colors = rememberSettingsColors()
    val accent = LocalAccentColor.current
    val isBetaPrivacy = LocalBetaTestPrivacy.current

    val profileKey = remember(username) { username.trim().removePrefix("@").lowercase(Locale.US) }
    val profileState = profileMap[profileKey] ?: InstagramProfileUiState(username = profileKey)

    var selectedTabIndex by rememberSaveable(profileKey) { mutableIntStateOf(0) }
    var activePostViewerId by rememberSaveable(profileKey) { mutableStateOf<String?>(null) }
    var showLoginSheet by rememberSaveable { mutableStateOf(false) }

    val displayedPosts = remember(profileState.posts, selectedTabIndex) {
        if (selectedTabIndex == 1) profileState.posts.filter { it.isReel || it.isVideo }
        else profileState.posts
    }
    val rows = remember(displayedPosts) { displayedPosts.chunked(3) }

    val activePostViewer: InstagramPost? = remember(activePostViewerId, profileState.posts) {
        val targetId = activePostViewerId ?: return@remember null
        profileState.posts.firstOrNull { it.id == targetId }
    }

    SafeScreenBackHandler(
        enabled = activePostViewer == null && hubState.activeStoryReel == null && !showLoginSheet,
        onBack = onBack
    )

    LaunchedEffect(profileKey, hubState.session.isLoggedIn) {
        igViewModel.loadProfile(profileKey, force = false)
    }

    val listState = rememberLazyListState()
    val pullState = rememberPullToRefreshState()

    val shouldLoadMore by remember {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = listState.layoutInfo.totalItemsCount
            total > 0 && lastVisible >= total - 2
        }
    }
    LaunchedEffect(
        shouldLoadMore,
        profileState.moreAvailable,
        profileState.isLoadingMore,
        profileState.isLoading,
        profileState.posts.size,
        profileState.nextMaxId,
        profileState.issue.kind
    ) {
        if (shouldLoadMore &&
            profileState.moreAvailable &&
            !profileState.isLoadingMore &&
            !profileState.isLoading &&
            profileState.issue.kind == InstagramIssueKind.NONE
        ) {
            igViewModel.loadMoreProfilePosts(profileKey)
        }
    }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val headerTitle = profileState.user?.username?.takeIf { it.isNotBlank() }?.let { "@$it" }
        ?: when {
            profileKey.isBlank() || profileKey == "me" || profileKey.all { it.isDigit() } -> "Profile"
            else -> "@$profileKey"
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                            .height(SettingsTokens.TopBarHeight)
                            .align(Alignment.Center)
                            .padding(horizontal = 10.dp)
                    ) {
                        SettingsCircleIconButton(
                            icon = appIcon(AppIconRole.BACK),
                            contentDescription = "Back",
                            onClick = onBack,
                            colors = colors,
                            modifier = Modifier.testTag("instagram_profile_back_button")
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = headerTitle,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.5.sp
                                ),
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (profileState.user?.isVerified == true) {
                                Icon(
                                    imageVector = appIcon(AppIconRole.VERIFIED),
                                    contentDescription = stringResource(R.string.instagram_verified_cd),
                                    tint = accent,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        HeaderActionIconButton(
                            onClick = { igViewModel.loadProfile(profileKey, force = true) },
                            containerColor = colors.buttonContainer,
                            colors = colors,
                            modifier = Modifier.testTag("instagram_profile_refresh_button")
                        ) { iconSize, _ ->
                            Icon(
                                imageVector = appIcon(AppIconRole.REFRESH),
                                contentDescription = "Refresh profile",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(iconSize)
                            )
                        }
                    }
                }
            }
        ) { paddingValues ->
            PullToRefreshBox(
                state = pullState,
                isRefreshing = profileState.isLoading && profileState.user != null,
                onRefresh = { igViewModel.loadProfile(profileKey, force = true) },
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        state = pullState,
                        isRefreshing = profileState.isLoading && profileState.user != null,
                        containerColor = colors.cardContainer,
                        color = colors.textPrimary,
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = paddingValues.calculateTopPadding())
                    .navigationBarsPadding()
                    .clipToBounds()
            ) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(
                        start = SettingsTokens.PageGutter,
                        end = SettingsTokens.PageGutter,
                        top = 6.dp,
                        bottom = 28.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize().testTag("instagram_profile_list")
                ) {
                    val user = profileState.user
                    if (user != null) {
                        item(key = "profile_header") {
                            GroupedCard(
                                colors = colors,
                                contentPadding = PaddingValues(16.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier.clickable {
                                                igViewModel.openStoryForUser(user)
                                            }
                                        ) {
                                            InstagramAvatarWithRing(
                                                imageUrl = user.profilePicUrl,
                                                fallbackText = user.username,
                                                size = 76.dp,
                                                hasActiveStory = user.hasActiveStory,
                                                hasUnseenStory = user.hasActiveStory,
                                                colors = colors,
                                                blurImages = appSettings.blurCovers || isBetaPrivacy
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            horizontalArrangement = Arrangement.SpaceEvenly
                                        ) {
                                            ProfileStatColumn(formatCompactCount(user.postCount.toLong()), "Posts", colors)
                                            ProfileStatColumn(formatCompactCount(user.followerCount), "Followers", colors)
                                            ProfileStatColumn(formatCompactCount(user.followingCount), "Following", colors)
                                        }
                                    }

                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        if (user.fullName.isNotBlank()) {
                                            Text(
                                                text = user.fullName,
                                                color = colors.textPrimary,
                                                fontSize = 14.5.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                        if (user.biography.isNotBlank()) {
                                            Text(
                                                text = user.biography,
                                                color = colors.textPrimary,
                                                fontSize = 13.sp,
                                                lineHeight = 18.sp
                                            )
                                        }
                                        if (user.externalUrl.isNotBlank()) {
                                            Text(
                                                text = user.externalUrl.removePrefix("https://").removePrefix("http://"),
                                                color = accent,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.clickable {
                                                    runCatching {
                                                        context.startActivity(
                                                            Intent(Intent.ACTION_VIEW, Uri.parse(user.externalUrl))
                                                        )
                                                    }.onFailure {
                                                        Toast.makeText(context, "Cannot open link", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        item(key = "profile_tabs") {
                            SlidingCapsuleTabBar(
                                tabs = remember {
                                    listOf(
                                        "Posts" to AppIconRole.GALLERY,
                                        "Reels" to AppIconRole.VIDEO_LIBRARY
                                    )
                                },
                                selectedIndex = selectedTabIndex,
                                onSelectTab = { selectedTabIndex = it },
                                colors = colors,
                                testTagPrefix = "instagram_profile_tab",
                                contentPadding = PaddingValues(vertical = 2.dp)
                            )
                        }
                    }

                    if (profileState.issue.kind != InstagramIssueKind.NONE && profileState.user == null) {
                        item(key = "profile_issue") {
                            val needsAuth = profileState.issue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                                profileState.issue.kind == InstagramIssueKind.CHALLENGE_REQUIRED
                            InstagramNoticeCard(
                                title = when (profileState.issue.kind) {
                                    InstagramIssueKind.AUTH_REQUIRED -> "Sign In Required"
                                    InstagramIssueKind.CHALLENGE_REQUIRED -> "Verification Required"
                                    InstagramIssueKind.RATE_LIMITED -> "Rate Limited"
                                    else -> "Profile Unavailable"
                                },
                                subtitle = profileState.issue.message,
                                actionLabel = if (needsAuth) stringResource(R.string.instagram_sign_in_web) else "Retry",
                                onAction = if (needsAuth) {
                                    { showLoginSheet = true }
                                } else {
                                    { igViewModel.loadProfile(profileKey, force = true) }
                                },
                                colors = colors
                            )
                        }
                    } else if (profileState.isLoading && profileState.user == null) {
                        item(key = "profile_loading") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 56.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = accent)
                            }
                        }
                    } else if (user != null && user.isPrivate && rows.isEmpty()) {
                        item(key = "profile_private") {
                            InstagramNoticeCard(
                                title = "This Account is Private",
                                subtitle = "Follow @$profileKey on Instagram to see their posts.",
                                actionLabel = "Refresh",
                                onAction = { igViewModel.loadProfile(profileKey, force = true) },
                                colors = colors,
                                useInstagramIcon = true
                            )
                        }
                    } else if (user != null && rows.isEmpty()) {
                        item(key = "profile_empty") {
                            InstagramNoticeCard(
                                title = if (selectedTabIndex == 1) "No Reels Loaded" else "No Posts Yet",
                                subtitle = if (selectedTabIndex == 1) {
                                    "Scroll down in Posts to load more videos, or refresh."
                                } else {
                                    "No posts were returned for @$profileKey."
                                },
                                actionLabel = "Refresh",
                                onAction = { igViewModel.loadProfile(profileKey, force = true) },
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
                                        blurCovers = appSettings.blurCovers,
                                        onClick = { activePostViewerId = post.id },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                repeat(3 - rowItems.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }

                    if (profileState.isLoadingMore) {
                        item(key = "profile_loading_more") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = accent, modifier = Modifier.size(24.dp), strokeWidth = 2.4.dp)
                            }
                        }
                    } else if (user != null && profileState.issue.kind != InstagramIssueKind.NONE) {
                        item(key = "profile_pagination_error") {
                            val needsAuth = profileState.issue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                                profileState.issue.kind == InstagramIssueKind.CHALLENGE_REQUIRED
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
                                        text = profileState.issue.message.ifBlank { "Could not load more posts." },
                                        color = colors.textSecondary,
                                        fontSize = 12.5.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    androidx.compose.material3.Button(
                                        onClick = if (needsAuth) {
                                            { showLoginSheet = true }
                                        } else {
                                            { igViewModel.loadMoreProfilePosts(profileKey) }
                                        },
                                        shape = androidx.compose.foundation.shape.CircleShape,
                                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                            containerColor = colors.buttonContainer,
                                            contentColor = colors.textPrimary
                                        ),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("instagram_profile_retry_more_button")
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
                    } else if (user != null && profileState.moreAvailable) {
                        item(key = "profile_load_more_footer") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                androidx.compose.material3.Button(
                                    onClick = { igViewModel.loadMoreProfilePosts(profileKey) },
                                    shape = androidx.compose.foundation.shape.CircleShape,
                                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                        containerColor = colors.buttonContainer,
                                        contentColor = colors.textPrimary
                                    ),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("instagram_profile_load_more_button")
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

        if (activePostViewer != null) {
            LaunchedEffect(activePostViewer.id) {
                igViewModel.upgradePostMediaIfNeeded(activePostViewer)
            }
            InstagramPostDetailViewer(
                post = activePostViewer,
                session = hubState.session,
                colors = colors,
                accent = accent,
                blurCovers = appSettings.blurCovers,
                isTogglingBookmark = activePostViewer.id in hubState.togglingSaveIds,
                onOpenProfile = { nextUsername ->
                    activePostViewerId = null
                    if (!nextUsername.equals(profileKey, ignoreCase = true)) {
                        onOpenProfile(nextUsername)
                    }
                },
                onToggleBookmark = { igViewModel.toggleBookmark(it) },
                onDismiss = { activePostViewerId = null }
            )
        }

        val storyReel = hubState.activeStoryReel
        if (storyReel != null) {
            InstagramStoryViewer(
                reel = storyReel,
                items = hubState.activeStoryItems,
                isLoading = hubState.isLoadingStoryItems,
                errorMessage = hubState.storyError,
                session = hubState.session,
                colors = colors,
                blurCovers = appSettings.blurCovers,
                onOpenProfile = { nextUsername ->
                    igViewModel.dismissStoryViewer()
                    if (!nextUsername.equals(profileKey, ignoreCase = true)) {
                        onOpenProfile(nextUsername)
                    }
                },
                onDismiss = { igViewModel.dismissStoryViewer() }
            )
        }

        if (showLoginSheet) {
            InstagramLoginSheet(
                colors = colors,
                initialUrl = profileState.issue.challengeUrl.ifBlank { com.example.network.InstagramClient.LOGIN_URL },
                onSessionCaptured = { captured ->
                    showLoginSheet = false
                    igViewModel.onWebSessionCaptured(captured)
                    igViewModel.loadProfile(profileKey, force = true)
                },
                onDismiss = { showLoginSheet = false }
            )
        }
    }
}

@Composable
private fun ProfileStatColumn(
    value: String,
    label: String,
    colors: com.example.ui.components.SettingsColors
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 11.5.sp
        )
    }
}
