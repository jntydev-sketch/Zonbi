package com.example.ui.screens.instagram

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.draw.clip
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
import com.example.network.InstagramClient
import com.example.network.InstagramPost
import com.example.ui.MainViewModel
import com.example.ui.components.GroupedCard
import com.example.ui.components.SafeScreenBackHandler
import com.example.ui.components.SettingsCircleIconButton
import com.example.ui.components.SettingsColors
import com.example.ui.components.SettingsTokens
import com.example.ui.components.SlidingCapsuleTabBar
import com.example.ui.components.rememberSettingsColors
import com.example.ui.components.sharedShimmerBackground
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

    val rawKey = remember(username) { username.trim().removePrefix("@").lowercase(Locale.US) }
    val profileKey = remember(rawKey, hubState.session.dsUserId, hubState.session.username) {
        igViewModel.resolveProfileStateKey(rawKey).ifBlank { rawKey }
    }
    val profileState = profileMap[profileKey] ?: profileMap[rawKey] ?: InstagramProfileUiState(username = profileKey)

    var selectedTabIndex by rememberSaveable(profileKey) { mutableIntStateOf(0) }
    var activePostViewerId by rememberSaveable(profileKey) { mutableStateOf<String?>(null) }
    var showLoginSheet by rememberSaveable { mutableStateOf(false) }

    val displayedPosts = remember(profileState.posts, profileState.reels, selectedTabIndex) {
        if (selectedTabIndex == 1) profileState.reels else profileState.posts
    }

    val activePostViewer: InstagramPost? = remember(activePostViewerId, profileState.posts, profileState.reels) {
        val targetId = activePostViewerId ?: return@remember null
        profileState.posts.firstOrNull { it.id == targetId }
            ?: profileState.reels.firstOrNull { it.id == targetId }
    }

    SafeScreenBackHandler(
        enabled = activePostViewer == null && hubState.activeStoryReel == null && !showLoginSheet,
        onBack = onBack
    )

    LaunchedEffect(profileKey, hubState.session.isLoggedIn) {
        igViewModel.loadProfile(profileKey, force = false)
    }

    LaunchedEffect(profileKey, selectedTabIndex, profileState.user?.id, hubState.session.isLoggedIn) {
        if (selectedTabIndex == 1 && profileState.user != null && hubState.session.isLoggedIn) {
            igViewModel.loadProfileReels(profileKey, force = false)
        }
    }

    val gridState = rememberLazyGridState()
    val pullState = rememberPullToRefreshState()

    val shouldLoadMore by remember {
        derivedStateOf {
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = gridState.layoutInfo.totalItemsCount
            total > 0 && lastVisible >= (total - 6).coerceAtLeast(0)
        }
    }
    LaunchedEffect(
        shouldLoadMore,
        selectedTabIndex,
        profileState.moreAvailable,
        profileState.isLoadingMore,
        profileState.isLoading,
        profileState.posts.size,
        profileState.nextMaxId,
        profileState.reelsMoreAvailable,
        profileState.isReelsLoadingMore,
        profileState.isReelsLoading,
        profileState.reels.size,
        profileState.reelsNextMaxId,
        profileState.issue.kind,
        profileState.reelsError
    ) {
        if (!shouldLoadMore) return@LaunchedEffect
        if (selectedTabIndex == 0 &&
            profileState.moreAvailable &&
            !profileState.isLoadingMore &&
            !profileState.isLoading &&
            profileState.issue.kind == InstagramIssueKind.NONE
        ) {
            igViewModel.loadMoreProfilePosts(profileKey)
        } else if (selectedTabIndex == 1 &&
            profileState.reelsMoreAvailable &&
            !profileState.isReelsLoadingMore &&
            !profileState.isReelsLoading &&
            profileState.reelsError.isNullOrBlank()
        ) {
            igViewModel.loadMoreProfileReels(profileKey)
        }
    }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val isRadialNavEnabled = com.example.ui.screens.LocalIsRadialNavEnabled.current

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
                        if (!isRadialNavEnabled) {
                            SettingsCircleIconButton(
                                icon = appIcon(AppIconRole.BACK),
                                contentDescription = "Back",
                                onClick = onBack,
                                colors = colors,
                                modifier = Modifier.testTag("instagram_profile_back_button")
                            )
                        }
                        Text(
                            text = "Profile",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp
                            ),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 10.dp)
                        )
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
                val user = profileState.user
                val isInitialSkeleton = profileState.isLoading && user == null
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    state = gridState,
                    contentPadding = PaddingValues(
                        start = 2.dp,
                        end = 2.dp,
                        top = 4.dp,
                        bottom = if (isRadialNavEnabled) 84.dp else 28.dp
                    ),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxSize().testTag("instagram_profile_list")
                ) {
                    if (user != null) {
                        // Clean bare profile header (NO card container), smooth height transitions
                        item(
                            key = "profile_header",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "profile_header"
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateContentSize(
                                        animationSpec = spring(
                                            stiffness = Spring.StiffnessMediumLow,
                                            dampingRatio = Spring.DampingRatioNoBouncy
                                        )
                                    )
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    Box(
                                        modifier = if (user.hasActiveStory) {
                                            Modifier.clickable { igViewModel.openStoryForUser(user) }
                                        } else {
                                            Modifier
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
                                        ProfileStatColumn(
                                            if (user.countsKnown) formatCompactCount(user.postCount.toLong()) else "—",
                                            stringResource(R.string.instagram_posts_label),
                                            colors
                                        )
                                        ProfileStatColumn(
                                            if (user.countsKnown) formatCompactCount(user.followerCount) else "—",
                                            stringResource(R.string.instagram_followers_label),
                                            colors
                                        )
                                        ProfileStatColumn(
                                            if (user.countsKnown) formatCompactCount(user.followingCount) else "—",
                                            stringResource(R.string.instagram_following_label),
                                            colors
                                        )
                                    }
                                }

                                Column(
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    // Always display BOTH Display Name (fullName) AND @username
                                    val displayName = user.fullName.trim()
                                    if (displayName.isNotBlank()) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                text = displayName,
                                                color = colors.textPrimary,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (user.isVerified) {
                                                Icon(
                                                    imageVector = appIcon(AppIconRole.VERIFIED),
                                                    contentDescription = stringResource(R.string.instagram_verified_cd),
                                                    tint = accent,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                            }
                                        }
                                    }
                                    val handleText = user.username.ifBlank { profileKey }
                                    if (handleText.isNotBlank()) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                text = "@$handleText",
                                                color = if (displayName.isNotBlank()) colors.textSecondary else colors.textPrimary,
                                                fontSize = if (displayName.isNotBlank()) 13.sp else 15.sp,
                                                fontWeight = if (displayName.isNotBlank()) FontWeight.Medium else FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (displayName.isBlank() && user.isVerified) {
                                                Icon(
                                                    imageVector = appIcon(AppIconRole.VERIFIED),
                                                    contentDescription = stringResource(R.string.instagram_verified_cd),
                                                    tint = accent,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                            }
                                        }
                                    }
                                    if (user.biography.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = user.biography,
                                            color = colors.textPrimary,
                                            fontSize = 13.sp,
                                            lineHeight = 18.sp
                                        )
                                    }
                                    val safeExternalUrl = remember(user.externalUrl) {
                                        val raw = user.externalUrl.trim()
                                        if (raw.startsWith("https://", true) || raw.startsWith("http://", true)) raw else ""
                                    }
                                    if (safeExternalUrl.isNotBlank()) {
                                        Box(
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .clickable {
                                                    runCatching {
                                                        context.startActivity(
                                                            Intent(Intent.ACTION_VIEW, Uri.parse(safeExternalUrl))
                                                        )
                                                    }.onFailure {
                                                        Toast.makeText(context, "Cannot open link", Toast.LENGTH_SHORT).show()
                                                    }
                                                },
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            Text(
                                                text = safeExternalUrl.removePrefix("https://").removePrefix("http://"),
                                                color = accent,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        item(
                            key = "profile_tabs",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "profile_tabs"
                        ) {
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
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    } else if (isInitialSkeleton) {
                        // Position-stable skeleton header matching exact profile layout geometry
                        item(
                            key = "profile_skeleton_header",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "skeleton_header"
                        ) {
                            InstagramProfileSkeletonHeader()
                        }
                    }

                    val cannotViewPrivate = user != null &&
                        user.isPrivate &&
                        user.id != hubState.session.dsUserId &&
                        !user.isFollowedByViewer
                    if (profileState.issue.kind != InstagramIssueKind.NONE && profileState.user == null) {
                        item(
                            key = "profile_issue",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "notice"
                        ) {
                            val needsAuth = profileState.issue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                                profileState.issue.kind == InstagramIssueKind.CHALLENGE_REQUIRED
                            Box(modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 12.dp)) {
                                InstagramNoticeCard(
                                    title = when (profileState.issue.kind) {
                                        InstagramIssueKind.AUTH_REQUIRED -> "Sign In Required"
                                        InstagramIssueKind.CHALLENGE_REQUIRED -> "Verification Required"
                                        InstagramIssueKind.RATE_LIMITED -> "Rate Limited"
                                        else -> "Profile Unavailable"
                                    },
                                    subtitle = profileState.issue.message,
                                    actionLabel = if (needsAuth) stringResource(R.string.instagram_sign_in_web) else stringResource(R.string.instagram_retry),
                                    onAction = if (needsAuth) {
                                        { showLoginSheet = true }
                                    } else {
                                        { igViewModel.loadProfile(profileKey, force = true) }
                                    },
                                    colors = colors
                                )
                            }
                        }
                    } else if (isInitialSkeleton) {
                        items(
                            count = 12,
                            key = { "profile_skeleton_tile_$it" },
                            contentType = { "skeleton_tile" }
                        ) { idx ->
                            InstagramGridSkeletonTile(staggerIndex = idx)
                        }
                    } else if (cannotViewPrivate && displayedPosts.isEmpty()) {
                        item(
                            key = "profile_private",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "notice"
                        ) {
                            Box(modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 12.dp)) {
                                InstagramNoticeCard(
                                    title = stringResource(R.string.instagram_private_account),
                                    subtitle = stringResource(R.string.instagram_private_account_hint),
                                    actionLabel = "Refresh",
                                    onAction = { igViewModel.loadProfile(profileKey, force = true) },
                                    colors = colors,
                                    useInstagramIcon = true
                                )
                            }
                        }
                    } else if (selectedTabIndex == 1 && profileState.isReelsLoading && displayedPosts.isEmpty()) {
                        items(
                            count = 12,
                            key = { "reels_skeleton_tile_$it" },
                            contentType = { "skeleton_tile" }
                        ) { idx ->
                            InstagramGridSkeletonTile(staggerIndex = idx)
                        }
                    } else if (selectedTabIndex == 1 && !profileState.reelsError.isNullOrBlank() && displayedPosts.isEmpty()) {
                        item(
                            key = "profile_reels_error",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "notice"
                        ) {
                            Box(modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 12.dp)) {
                                InstagramNoticeCard(
                                    title = stringResource(R.string.instagram_reels_load_failed),
                                    subtitle = profileState.reelsError.orEmpty(),
                                    actionLabel = stringResource(R.string.instagram_retry),
                                    onAction = { igViewModel.loadProfileReels(profileKey, force = true) },
                                    colors = colors
                                )
                            }
                        }
                    } else if (selectedTabIndex == 0 && !profileState.postsError.isNullOrBlank() && displayedPosts.isEmpty()) {
                        item(
                            key = "profile_posts_error",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "notice"
                        ) {
                            Box(modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 12.dp)) {
                                InstagramNoticeCard(
                                    title = stringResource(R.string.instagram_posts_load_failed),
                                    subtitle = profileState.postsError.orEmpty(),
                                    actionLabel = stringResource(R.string.instagram_retry),
                                    onAction = { igViewModel.loadProfile(profileKey, force = true) },
                                    colors = colors
                                )
                            }
                        }
                    } else if (user != null && displayedPosts.isEmpty()) {
                        item(
                            key = "profile_empty",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "notice"
                        ) {
                            Box(modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 12.dp)) {
                                InstagramNoticeCard(
                                    title = if (selectedTabIndex == 1) stringResource(R.string.instagram_no_reels_yet) else stringResource(R.string.instagram_no_posts_yet),
                                    subtitle = if (selectedTabIndex == 1) {
                                        "No reels were returned for @${user.username.ifBlank { profileKey }}."
                                    } else {
                                        "No posts were returned for @${user.username.ifBlank { profileKey }}."
                                    },
                                    actionLabel = "Refresh",
                                    onAction = {
                                        if (selectedTabIndex == 1) igViewModel.loadProfileReels(profileKey, force = true)
                                        else igViewModel.loadProfile(profileKey, force = true)
                                    },
                                    colors = colors,
                                    useInstagramIcon = true
                                )
                            }
                        }
                    } else {
                        items(
                            items = displayedPosts,
                            key = { "${selectedTabIndex}_${it.id}" },
                            contentType = { "profile_grid_tile" }
                        ) { post ->
                            InstagramGridTile(
                                post = post,
                                colors = colors,
                                blurCovers = appSettings.blurCovers,
                                onClick = { activePostViewerId = post.id }
                            )
                        }
                    }

                    val activeLoadingMore = if (selectedTabIndex == 1) profileState.isReelsLoadingMore else profileState.isLoadingMore
                    val activeMoreAvailable = if (selectedTabIndex == 1) profileState.reelsMoreAvailable else profileState.moreAvailable
                    if (activeLoadingMore) {
                        items(
                            count = 3,
                            key = { "profile_more_skeleton_$it" },
                            contentType = { "skeleton_tile" }
                        ) { idx ->
                            InstagramGridSkeletonTile(staggerIndex = idx)
                        }
                    } else if (selectedTabIndex == 0 && user != null && profileState.issue.kind != InstagramIssueKind.NONE) {
                        item(
                            key = "profile_pagination_error",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "footer"
                        ) {
                            val needsAuth = profileState.issue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                                profileState.issue.kind == InstagramIssueKind.CHALLENGE_REQUIRED
                            Box(modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 10.dp)) {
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
                                        Button(
                                            onClick = if (needsAuth) {
                                                { showLoginSheet = true }
                                            } else {
                                                { igViewModel.loadMoreProfilePosts(profileKey) }
                                            },
                                            shape = CircleShape,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = colors.buttonContainer,
                                                contentColor = colors.textPrimary
                                            ),
                                            modifier = Modifier
                                                .height(48.dp)
                                                .testTag("instagram_profile_retry_more_button")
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
                        }
                    } else if (selectedTabIndex == 1 && user != null && !profileState.reelsError.isNullOrBlank() && displayedPosts.isNotEmpty()) {
                        item(
                            key = "profile_reels_pagination_error",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "footer"
                        ) {
                            Box(modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 10.dp)) {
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
                                            text = profileState.reelsError.orEmpty(),
                                            color = colors.textSecondary,
                                            fontSize = 12.5.sp,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Button(
                                            onClick = { igViewModel.loadMoreProfileReels(profileKey) },
                                            shape = CircleShape,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = colors.buttonContainer,
                                                contentColor = colors.textPrimary
                                            ),
                                            modifier = Modifier.height(48.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.instagram_retry),
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else if (user != null && activeMoreAvailable) {
                        item(
                            key = "profile_load_more_footer",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "footer"
                        ) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Button(
                                    onClick = {
                                        if (selectedTabIndex == 1) igViewModel.loadMoreProfileReels(profileKey)
                                        else igViewModel.loadMoreProfilePosts(profileKey)
                                    },
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.buttonContainer,
                                        contentColor = colors.textPrimary
                                    ),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("instagram_profile_load_more_button")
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
                onUpgradeMedia = { igViewModel.upgradePostMediaIfNeeded(it) },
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
                onRetry = { igViewModel.retryActiveStory() },
                onNextReel = { igViewModel.openNextStoryReel() },
                onUpgradeStoryMedia = { userId, item -> igViewModel.upgradeStoryMediaIfNeeded(userId, item) },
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
                initialUrl = profileState.issue.challengeUrl.ifBlank { InstagramClient.LOGIN_URL },
                onSessionCaptured = { captured ->
                    showLoginSheet = false
                    igViewModel.onWebSessionCaptured(captured, refreshFeed = false)
                    igViewModel.loadProfile(profileKey, force = true)
                },
                onDismiss = { showLoginSheet = false }
            )
        }
    }
}

@Composable
private fun InstagramProfileSkeletonHeader() {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(CircleShape)
                    .sharedShimmerBackground(staggerIndex = 0)
            )
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                repeat(3) { idx ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(38.dp)
                                .height(16.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .sharedShimmerBackground(staggerIndex = idx + 1)
                        )
                        Box(
                            modifier = Modifier
                                .width(52.dp)
                                .height(11.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .sharedShimmerBackground(staggerIndex = idx + 1)
                        )
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(
                modifier = Modifier
                    .width(136.dp)
                    .height(15.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .sharedShimmerBackground(staggerIndex = 1)
            )
            Box(
                modifier = Modifier
                    .width(104.dp)
                    .height(12.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .sharedShimmerBackground(staggerIndex = 2)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.88f)
                    .height(12.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .sharedShimmerBackground(staggerIndex = 3)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.62f)
                    .height(12.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .sharedShimmerBackground(staggerIndex = 4)
            )
        }
        // Matching tab bar placeholder
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 4.dp)
                .height(44.dp)
                .clip(CircleShape)
                .sharedShimmerBackground(staggerIndex = 2)
        )
    }
}

@Composable
private fun ProfileStatColumn(
    value: String,
    label: String,
    colors: SettingsColors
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
