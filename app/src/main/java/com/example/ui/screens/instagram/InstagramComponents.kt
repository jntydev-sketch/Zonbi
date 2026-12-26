package com.example.ui.screens.instagram

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.decode.DataSource
import coil.request.ImageRequest
import coil.size.Precision
import com.example.R
import com.example.network.InstagramClient
import com.example.network.InstagramPost
import com.example.network.InstagramSession
import com.example.network.InstagramStoryReel
import com.example.ui.components.GroupedCard
import com.example.ui.components.SettingsBottomSheetOptionRow
import com.example.ui.components.SettingsColors
import com.example.ui.components.SettingsDivider
import com.example.ui.components.SettingsModalBottomSheet
import com.example.ui.components.SettingsSectionHeader
import com.example.ui.components.rememberSceneCoverRevealAlphaState
import com.example.ui.components.sharedShimmerBackground
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.ui.theme.privacyImageBlur
import java.util.Locale
import java.util.concurrent.TimeUnit

private val StoryRingGradient = Brush.linearGradient(
    colors = listOf(
        Color(0xFFF58529),
        Color(0xFFDD2A7B),
        Color(0xFF8134AF)
    )
)

@Composable
internal fun InstagramAvatarWithRing(
    imageUrl: String,
    fallbackText: String,
    size: Dp,
    hasActiveStory: Boolean,
    hasUnseenStory: Boolean,
    colors: SettingsColors,
    blurImages: Boolean,
    modifier: Modifier = Modifier
) {
    val outerModifier = when {
        hasActiveStory && hasUnseenStory -> modifier
            .size(size)
            .clip(CircleShape)
            .background(StoryRingGradient)
            .padding(2.5.dp)
        hasActiveStory -> modifier
            .size(size)
            .clip(CircleShape)
            .border(1.8.dp, colors.divider, CircleShape)
            .padding(2.5.dp)
        else -> modifier
            .size(size)
            .clip(CircleShape)
            .border(1.dp, colors.divider, CircleShape)
    }

    Box(
        modifier = outerModifier,
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(colors.buttonContainer)
                .border(
                    width = if (hasActiveStory) 1.5.dp else 0.dp,
                    color = if (hasActiveStory) colors.background else Color.Transparent,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            if (imageUrl.isNotBlank()) {
                val ctx = LocalContext.current
                AsyncImage(
                    model = remember(imageUrl) {
                        ImageRequest.Builder(ctx)
                            .data(imageUrl)
                            .crossfade(160)
                            .build()
                    },
                    contentDescription = fallbackText,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .privacyImageBlur(enabled = blurImages)
                )
            } else {
                Text(
                    text = fallbackText.trim().take(1).uppercase(Locale.US).ifEmpty { "?" },
                    color = colors.textSecondary,
                    fontSize = (size.value * 0.34f).sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
internal fun InstagramStoryTrayItem(
    reel: InstagramStoryReel,
    colors: SettingsColors,
    blurImages: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .width(74.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 2.dp)
            .testTag("instagram_story_${reel.user.username}"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        InstagramAvatarWithRing(
            imageUrl = reel.user.profilePicUrl,
            fallbackText = reel.user.username,
            size = 62.dp,
            hasActiveStory = true,
            hasUnseenStory = reel.hasUnseen,
            colors = colors,
            blurImages = blurImages
        )
        Text(
            text = reel.user.username,
            color = if (reel.hasUnseen) colors.textPrimary else colors.textSecondary,
            fontSize = 11.5.sp,
            fontWeight = if (reel.hasUnseen) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun InstagramVideoScrubBar(
    positionMs: Long,
    durationMs: Long,
    isScrubbing: Boolean,
    scrubFraction: Float,
    onScrubStart: (Float) -> Unit,
    onScrubChange: (Float) -> Unit,
    onScrubFinish: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeFraction = if (isScrubbing) {
        scrubFraction.coerceIn(0f, 1f)
    } else if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val barHeight by animateDpAsState(
        targetValue = if (isScrubbing) 4.dp else 2.5.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy),
        label = "ig_scrub_height"
    )
    var dragFraction by remember { mutableFloatStateOf(activeFraction) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .pointerInput(durationMs) {
                if (durationMs <= 0L) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val width = size.width.coerceAtLeast(1)
                        val startFrac = (offset.x / width.toFloat()).coerceIn(0f, 1f)
                        dragFraction = startFrac
                        onScrubStart(startFrac)
                    },
                    onDragEnd = {
                        onScrubFinish((dragFraction * durationMs).toLong().coerceIn(0L, durationMs))
                    },
                    onDragCancel = {
                        onScrubFinish((dragFraction * durationMs).toLong().coerceIn(0L, durationMs))
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        val width = size.width.coerceAtLeast(1)
                        val next = (dragFraction + dragAmount / width.toFloat()).coerceIn(0f, 1f)
                        dragFraction = next
                        onScrubChange(next)
                    }
                )
            }
    ) {
        AnimatedVisibility(
            visible = isScrubbing && durationMs > 0L,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(bottom = 6.dp)
        ) {
            val previewMs = (activeFraction * durationMs).toLong()
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "${formatInstagramDuration(previewMs)} / ${formatInstagramDuration(durationMs)}",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .height(barHeight)
                .background(Color.White.copy(alpha = 0.28f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(activeFraction)
                    .background(Color.White)
            )
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun InstagramPostCard(
    post: InstagramPost,
    userAgent: String,
    colors: SettingsColors,
    accent: Color,
    blurCovers: Boolean,
    isTogglingBookmark: Boolean,
    isMuted: Boolean,
    onToggleMute: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onOpenMedia: (InstagramPost) -> Unit,
    onToggleBookmark: (InstagramPost) -> Unit,
    onUpgradeMedia: (InstagramPost) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isBetaPrivacy = LocalBetaTestPrivacy.current
    val shouldBlur = blurCovers || isBetaPrivacy
    val ctx = LocalContext.current
    val pagerState = rememberPagerState(pageCount = { post.mediaItems.size.coerceAtLeast(1) })
    val targetAspect = post.mediaItems.getOrNull(pagerState.currentPage)?.aspectRatio
        ?: post.mediaItems.firstOrNull()?.aspectRatio
        ?: 1f
    val activeAspect by animateFloatAsState(targetValue = targetAspect, label = "post_aspect")
    var captionExpanded by remember(post.id) { mutableStateOf(false) }
    var captionOverflowed by remember(post.id) { mutableStateOf(false) }
    var isVideoStarted by remember(post.id, pagerState.currentPage) { mutableStateOf(false) }
    var isVideoPaused by remember(post.id, pagerState.currentPage) { mutableStateOf(true) }
    var videoReady by remember(post.id, pagerState.currentPage) { mutableStateOf(false) }
    var videoPosMs by remember(post.id, pagerState.currentPage) { mutableLongStateOf(0L) }
    var videoDurMs by remember(post.id, pagerState.currentPage) { mutableLongStateOf(0L) }
    var seekRequestMs by remember(post.id, pagerState.currentPage) { mutableStateOf<Long?>(null) }
    var isScrubbing by remember(post.id, pagerState.currentPage) { mutableStateOf(false) }
    var scrubFraction by remember(post.id, pagerState.currentPage) { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.background)
            .testTag("instagram_post_card_${post.id}")
    ) {
        // Author header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable {
                    val target = post.owner.username.ifBlank { post.owner.id }
                    if (target.isNotBlank()) onOpenProfile(target)
                }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            InstagramAvatarWithRing(
                imageUrl = post.owner.profilePicUrl,
                fallbackText = post.owner.username,
                size = 38.dp,
                hasActiveStory = post.owner.hasActiveStory,
                hasUnseenStory = post.owner.hasActiveStory,
                colors = colors,
                blurImages = shouldBlur
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = post.owner.username,
                        color = colors.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (post.owner.isVerified) {
                        Icon(
                            imageVector = appIcon(AppIconRole.VERIFIED),
                            contentDescription = stringResource(R.string.instagram_verified_cd),
                            tint = accent,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                val timeLabel = remember(post.takenAtSeconds) {
                    formatInstagramRelativeTime(post.takenAtSeconds)
                }
                if (timeLabel.isNotEmpty()) {
                    Text(
                        text = timeLabel,
                        color = colors.textSecondary,
                        fontSize = 11.5.sp
                    )
                }
            }
        }

        // Full-bleed edge-to-edge media pager (zero side gaps, NO autoplay)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(activeAspect)
                .background(Color.Black)
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { pageIndex ->
                val item = post.mediaItems.getOrNull(pageIndex) ?: return@HorizontalPager
                val hasPlayableVideo = item.isVideo &&
                    (item.videoUrl.isNotBlank() || item.dashManifest.isNotBlank())
                val showVideoSurface = hasPlayableVideo &&
                    isVideoStarted &&
                    pagerState.currentPage == pageIndex

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            if (hasPlayableVideo) {
                                if (!isVideoStarted) {
                                    isVideoStarted = true
                                    isVideoPaused = false
                                    if (post.mediaItems.any { it.isVideo && it.dashManifest.isBlank() }) {
                                        onUpgradeMedia(post)
                                    }
                                } else {
                                    isVideoPaused = !isVideoPaused
                                }
                            } else {
                                onOpenMedia(post)
                            }
                        }
                ) {
                    var imageFailed by remember(item.imageUrl) { mutableStateOf(false) }
                    var imageLoaded by remember(item.imageUrl) { mutableStateOf(false) }
                    var wasMemHit by remember(item.imageUrl) { mutableStateOf(false) }
                    val imageAlphaState = rememberSceneCoverRevealAlphaState(
                        isImageLoaded = imageLoaded,
                        isImageError = imageFailed,
                        wasMemoryCacheHit = wasMemHit,
                        label = "ig_feed_img_alpha"
                    )
                    val showThumbShimmer by remember(item.imageUrl) {
                        derivedStateOf { imageAlphaState.value < 0.99f }
                    }

                    // Keep thumbnail visible until video is ready (zero black flash)
                    if (item.imageUrl.isNotBlank() && !imageFailed) {
                        if (showThumbShimmer && !showVideoSurface) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = 1f - imageAlphaState.value }
                                    .sharedShimmerBackground()
                            )
                        }
                        AsyncImage(
                            model = remember(item.imageUrl, ctx) {
                                ImageRequest.Builder(ctx)
                                    .data(item.imageUrl)
                                    .size(1080, 1350)
                                    .precision(Precision.INEXACT)
                                    .allowHardware(true)
                                    .crossfade(false)
                                    .build()
                            },
                            onSuccess = { state ->
                                if (state.result.dataSource == DataSource.MEMORY_CACHE) {
                                    wasMemHit = true
                                }
                                imageLoaded = true
                            },
                            onError = {
                                imageLoaded = true
                                imageFailed = true
                            },
                            contentDescription = post.caption.take(80).ifBlank { post.owner.username },
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = if (showVideoSurface && videoReady) 0f else imageAlphaState.value
                                }
                                .privacyImageBlur(enabled = shouldBlur)
                        )
                    } else if (!showVideoSurface) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(colors.buttonContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = appIcon(AppIconRole.GALLERY),
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }

                    if (showVideoSurface) {
                        InstagramExoVideoSurface(
                            videoUrl = item.videoUrl,
                            dashManifest = item.dashManifest,
                            userAgent = userAgent,
                            isMuted = isMuted,
                            isPaused = isVideoPaused,
                            blur = shouldBlur,
                            loopVideo = true,
                            seekToRequestMs = seekRequestMs,
                            onSeekApplied = { seekRequestMs = null },
                            onPlaybackStateChanged = { ready, _, _, posMs, durMs ->
                                if (ready) videoReady = true
                                if (!isScrubbing) {
                                    videoPosMs = posMs
                                    videoDurMs = durMs
                                }
                            },
                            resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (hasPlayableVideo && (!isVideoStarted || isVideoPaused)) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.56f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = appIcon(AppIconRole.PLAY),
                                contentDescription = stringResource(R.string.instagram_play_video_cd),
                                tint = Color.White,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }

                    if (showVideoSurface) {
                        IconButton(
                            onClick = onToggleMute,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 6.dp, bottom = 14.dp)
                                .testTag("instagram_inline_mute_${post.id}")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.6f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = appIcon(
                                        if (isMuted) AppIconRole.VOLUME_MUTE else AppIconRole.VOLUME_UP
                                    ),
                                    contentDescription = stringResource(
                                        if (isMuted) R.string.instagram_unmute_cd else R.string.instagram_mute_audio_cd
                                    ),
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        InstagramVideoScrubBar(
                            positionMs = videoPosMs,
                            durationMs = videoDurMs,
                            isScrubbing = isScrubbing,
                            scrubFraction = scrubFraction,
                            onScrubStart = { frac ->
                                isScrubbing = true
                                scrubFraction = frac
                            },
                            onScrubChange = { frac ->
                                scrubFraction = frac
                            },
                            onScrubFinish = { targetMs ->
                                seekRequestMs = targetMs
                                videoPosMs = targetMs
                                isScrubbing = false
                            },
                            modifier = Modifier.align(Alignment.BottomCenter)
                        )
                    }
                }
            }

            if (post.isCarousel) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "${pagerState.currentPage + 1}/${post.mediaItems.size}",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Bottom bar: Heart + Likes, Comment + Comments, Share + Shares, and Saved bookmark button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .clickable { onOpenMedia(post) }
                    .padding(horizontal = 4.dp, vertical = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = appIcon(AppIconRole.HEART, isActive = post.hasLiked),
                        contentDescription = stringResource(R.string.instagram_likes_cd),
                        tint = if (post.hasLiked) Color(0xFFFF3040) else colors.textPrimary,
                        modifier = Modifier.size(21.dp)
                    )
                    Text(
                        text = if (post.likeCountDisabled) {
                            stringResource(R.string.instagram_likes_hidden)
                        } else {
                            formatCompactCount(post.likeCount)
                        },
                        color = if (post.likeCountDisabled) colors.textSecondary else colors.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = if (post.likeCountDisabled) FontWeight.Normal else FontWeight.SemiBold
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_comment),
                        contentDescription = stringResource(R.string.instagram_comments_cd),
                        tint = colors.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = formatCompactCount(post.commentCount),
                        color = colors.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = post.code.isNotBlank()) {
                            shareInstagramPost(ctx, post)
                        }
                        .testTag("instagram_share_${post.id}")
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_share),
                        contentDescription = stringResource(R.string.instagram_shares_cd),
                        tint = colors.textPrimary,
                        modifier = Modifier.size(19.dp)
                    )
                    Text(
                        text = formatCompactCount(post.shareCount),
                        color = colors.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            IconButton(
                onClick = { onToggleBookmark(post) },
                enabled = !isTogglingBookmark,
                modifier = Modifier.testTag("instagram_bookmark_${post.id}")
            ) {
                if (isTogglingBookmark) {
                    CircularProgressIndicator(
                        color = accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Icon(
                        imageVector = appIcon(AppIconRole.BOOKMARK, isActive = post.hasSaved),
                        contentDescription = stringResource(R.string.instagram_bookmark_cd),
                        tint = if (post.hasSaved) accent else colors.textPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        if (post.caption.isNotBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(
                        animationSpec = spring(
                            stiffness = Spring.StiffnessMediumLow,
                            dampingRatio = Spring.DampingRatioNoBouncy
                        )
                    )
                    .clickable(enabled = captionOverflowed || captionExpanded) {
                        captionExpanded = !captionExpanded
                    }
                    .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
            ) {
                Text(
                    text = post.caption,
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    maxLines = if (captionExpanded) Int.MAX_VALUE else 4,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { layout ->
                        if (!captionExpanded && layout.hasVisualOverflow) {
                            captionOverflowed = true
                        }
                    }
                )
                if (captionOverflowed) {
                    Text(
                        text = stringResource(
                            if (captionExpanded) R.string.instagram_caption_less else R.string.instagram_caption_more
                        ),
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        } else {
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun InstagramMediaBadgeIcon(
    imageVector: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    padding: Dp = 6.dp
) {
    Box(
        modifier = modifier
            .padding(padding)
            .size(24.dp)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.45f),
                            Color.Black.copy(alpha = 0.16f),
                            Color.Transparent
                        ),
                        center = Offset(size.width / 2f, size.height / 2f + 1.5f),
                        radius = size.minDimension * 0.65f
                    )
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = null,
            tint = Color.Black.copy(alpha = 0.55f),
            modifier = Modifier
                .offset(x = 0.5.dp, y = 1.25.dp)
                .size(20.dp)
        )
        Icon(
            imageVector = imageVector,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
internal fun InstagramGridSkeletonTile(
    staggerIndex: Int,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(4f / 5f)
            .clip(RoundedCornerShape(3.dp))
            .sharedShimmerBackground(staggerIndex = staggerIndex)
    )
}

@Composable
internal fun InstagramGridTile(
    post: InstagramPost,
    colors: SettingsColors,
    blurCovers: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isBetaPrivacy = LocalBetaTestPrivacy.current
    val ctx = LocalContext.current
    val thumbUrl = post.coverUrl
    val thumbRequest = remember(thumbUrl, ctx) {
        ImageRequest.Builder(ctx)
            .data(thumbUrl)
            .size(380, 475)
            .precision(Precision.INEXACT)
            .allowHardware(true)
            .crossfade(false)
            .build()
    }
    var isLoaded by remember(thumbUrl) { mutableStateOf(false) }
    var isError by remember(thumbUrl) { mutableStateOf(false) }
    var wasMemoryCacheHit by remember(thumbUrl) { mutableStateOf(false) }
    val imageAlphaState = rememberSceneCoverRevealAlphaState(
        isImageLoaded = isLoaded,
        isImageError = isError,
        wasMemoryCacheHit = wasMemoryCacheHit,
        label = "ig_grid_cell_img_alpha"
    )
    val showShimmer by remember(thumbUrl) {
        derivedStateOf { imageAlphaState.value < 0.99f }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(4f / 5f)
            .clip(RoundedCornerShape(3.dp))
            .background(colors.cardContainer)
            .clickable(onClick = onClick)
            .testTag("instagram_grid_tile_${post.id}")
    ) {
        if (showShimmer && !isError && thumbUrl.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 1f - imageAlphaState.value }
                    .sharedShimmerBackground()
            )
        }
        if (thumbUrl.isNotBlank() && !isError) {
            AsyncImage(
                model = thumbRequest,
                onSuccess = { state ->
                    if (state.result.dataSource == DataSource.MEMORY_CACHE) {
                        wasMemoryCacheHit = true
                    }
                    isLoaded = true
                    isError = false
                },
                onError = {
                    isLoaded = true
                    isError = true
                },
                contentDescription = post.caption.take(60).ifBlank { post.owner.username },
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = imageAlphaState.value }
                    .privacyImageBlur(enabled = blurCovers || isBetaPrivacy)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.cardContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = appIcon(AppIconRole.GALLERY),
                    contentDescription = null,
                    tint = colors.textSecondary.copy(alpha = 0.45f),
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        if (post.isCarousel || post.isVideo || post.isReel) {
            val badgeRole = when {
                post.isCarousel -> AppIconRole.CAROUSEL
                post.isReel -> AppIconRole.VIDEO_LIBRARY
                else -> AppIconRole.VIDEOCAM
            }
            val badgeCd = when {
                post.isCarousel -> R.string.instagram_carousel_tile_cd
                post.isReel -> R.string.instagram_reel_tile_cd
                else -> R.string.instagram_video_tile_cd
            }
            InstagramMediaBadgeIcon(
                imageVector = appIcon(badgeRole, isActive = true),
                contentDescription = stringResource(badgeCd),
                modifier = Modifier.align(Alignment.TopEnd)
            )
        }
    }
}

@Composable
internal fun InstagramNoticeCard(
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
    colors: SettingsColors,
    useInstagramIcon: Boolean = false,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    GroupedCard(
        modifier = modifier.fillMaxWidth(),
        colors = colors,
        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 26.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(colors.buttonContainer),
                contentAlignment = Alignment.Center
            ) {
                if (useInstagramIcon) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_instagram),
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(28.dp)
                    )
                } else {
                    Icon(
                        imageVector = appIcon(AppIconRole.WARNING),
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
            Text(
                text = title,
                color = colors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                color = colors.textSecondary,
                fontSize = 13.sp,
                lineHeight = 18.5.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!secondaryActionLabel.isNullOrBlank() && onSecondaryAction != null) {
                    Button(
                        onClick = onSecondaryAction,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.buttonContainer,
                            contentColor = colors.textPrimary
                        ),
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text(secondaryActionLabel, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                    }
                }
                Button(
                    onClick = onAction,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primaryButtonBg,
                        contentColor = colors.primaryButtonText
                    ),
                    modifier = Modifier.height(48.dp).testTag("instagram_notice_primary_button")
                ) {
                    Text(actionLabel, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                }
            }
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun InstagramProfileLookupSheet(
    colors: SettingsColors,
    onOpenUsername: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var input by remember { mutableStateOf("") }
    val (cleanUsername, validationStatus) = remember(input) {
        InstagramClient.validateProfileInput(input)
    }
    val errorText = when (validationStatus) {
        InstagramClient.ProfileInputValidation.MEDIA_URL -> stringResource(R.string.instagram_lookup_invalid_media)
        InstagramClient.ProfileInputValidation.INVALID_CHARS -> stringResource(R.string.instagram_lookup_invalid_chars)
        else -> null
    }

    SettingsModalBottomSheet(
        title = stringResource(R.string.instagram_lookup_title),
        subtitle = stringResource(R.string.instagram_lookup_hint),
        onDismissRequest = onDismiss,
        colors = colors
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            singleLine = true,
            isError = errorText != null,
            supportingText = errorText?.let { msg ->
                { Text(text = msg, color = colors.danger, fontSize = 11.5.sp) }
            },
            placeholder = { Text(stringResource(R.string.instagram_lookup_placeholder), color = colors.textSecondary) },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary,
                focusedBorderColor = colors.textPrimary,
                unfocusedBorderColor = colors.divider,
                focusedContainerColor = colors.buttonContainer,
                unfocusedContainerColor = colors.buttonContainer
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(
                onGo = {
                    if (cleanUsername.isNotBlank()) {
                        onOpenUsername(cleanUsername)
                        onDismiss()
                    }
                }
            ),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().testTag("instagram_profile_lookup_input")
        )
        Spacer(modifier = Modifier.height(14.dp))
        Button(
            onClick = {
                if (cleanUsername.isNotBlank()) {
                    onOpenUsername(cleanUsername)
                    onDismiss()
                }
            },
            enabled = cleanUsername.isNotBlank(),
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.primaryButtonBg,
                contentColor = colors.primaryButtonText
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("instagram_profile_lookup_go_button")
        ) {
            Text(
                text = if (cleanUsername.isNotBlank()) "Open @$cleanUsername" else stringResource(R.string.instagram_lookup_open),
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun InstagramAccountSheet(
    session: InstagramSession,
    colors: SettingsColors,
    onSignInWeb: () -> Unit,
    onOpenOwnProfile: (String) -> Unit,
    onSignOut: () -> Unit,
    onDismiss: () -> Unit
) {
    val isBetaPrivacy = LocalBetaTestPrivacy.current
    var showSignOutConfirm by remember { mutableStateOf(false) }
    val savedAgeLabel = remember(session.savedAtMs) {
        if (session.savedAtMs > 0L) formatInstagramRelativeTime(session.savedAtMs / 1000L) else ""
    }

    SettingsModalBottomSheet(
        title = stringResource(R.string.instagram_account_title),
        subtitle = if (session.isLoggedIn) {
            if (session.username.isNotBlank()) "@${session.username}" else stringResource(R.string.instagram_session_active)
        } else {
            "Not signed in"
        },
        onDismissRequest = onDismiss,
        colors = colors
    ) {
        if (session.isLoggedIn) {
            GroupedCard(
                colors = colors,
                contentPadding = PaddingValues(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    InstagramAvatarWithRing(
                        imageUrl = session.profilePicUrl,
                        fallbackText = session.username.ifBlank { session.dsUserId },
                        size = 48.dp,
                        hasActiveStory = false,
                        hasUnseenStory = false,
                        colors = colors,
                        blurImages = isBetaPrivacy
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = session.fullName.ifBlank {
                                if (session.username.isNotBlank()) "@${session.username}" else stringResource(R.string.instagram_session_active)
                            },
                            color = colors.textPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                if (session.username.isNotBlank()) append("@${session.username}")
                                if (savedAgeLabel.isNotBlank()) {
                                    if (isNotEmpty()) append(" • ")
                                    append(stringResource(R.string.instagram_session_saved_fmt, savedAgeLabel))
                                } else if (isEmpty()) {
                                    append(stringResource(R.string.instagram_session_active))
                                }
                            },
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        SettingsSectionHeader(text = "Account")
        GroupedCard(colors = colors) {
            if (session.isLoggedIn) {
                val ownTarget = session.username.ifBlank { session.dsUserId.ifBlank { "me" } }
                SettingsBottomSheetOptionRow(
                    title = stringResource(R.string.instagram_view_my_profile),
                    subtitle = if (session.username.isNotBlank()) "@${session.username}" else "View your Instagram profile",
                    iconRole = AppIconRole.ACTOR,
                    onClick = {
                        onDismiss()
                        onOpenOwnProfile(ownTarget)
                    },
                    colors = colors
                )
                SettingsDivider(colors = colors)
            }
            SettingsBottomSheetOptionRow(
                title = if (session.isLoggedIn) stringResource(R.string.instagram_refresh_session) else stringResource(R.string.instagram_sign_in_web),
                subtitle = "Opens instagram.com in WebView to capture session cookies securely",
                iconRole = AppIconRole.LANGUAGE_WEB,
                onClick = {
                    onDismiss()
                    onSignInWeb()
                },
                colors = colors
            )
            if (session.isLoggedIn) {
                SettingsDivider(colors = colors)
                SettingsBottomSheetOptionRow(
                    title = stringResource(R.string.instagram_sign_out),
                    subtitle = "Clears encrypted cookies from this device and cloud sync",
                    iconRole = AppIconRole.DELETE,
                    danger = true,
                    onClick = { showSignOutConfirm = true },
                    colors = colors
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = stringResource(R.string.instagram_account_local_note),
            color = colors.textSecondary,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Spacer(modifier = Modifier.height(8.dp))
    }

    if (showSignOutConfirm) {
        AlertDialog(
            onDismissRequest = { showSignOutConfirm = false },
            containerColor = colors.sheetBackground,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text(stringResource(R.string.instagram_sign_out_confirm_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.instagram_sign_out_confirm_body)) },
            dismissButton = {
                TextButton(onClick = { showSignOutConfirm = false }) {
                    Text(stringResource(R.string.instagram_cancel), color = colors.textSecondary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSignOutConfirm = false
                        onDismiss()
                        onSignOut()
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.danger,
                        contentColor = Color.White
                    )
                ) {
                    Text(stringResource(R.string.instagram_sign_out), fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

internal fun formatCompactCount(count: Long): String {
    return when {
        count >= 1_000_000L -> String.format(Locale.US, "%.1fM", count / 1_000_000.0).replace(".0M", "M")
        count >= 10_000L -> String.format(Locale.US, "%.1fK", count / 1_000.0).replace(".0K", "K")
        count >= 1_000L -> String.format(Locale.US, "%,d", count)
        else -> count.toString()
    }
}

internal fun formatInstagramRelativeTime(takenAtSeconds: Long): String {
    if (takenAtSeconds <= 0L) return ""
    val diffMs = (System.currentTimeMillis() - (takenAtSeconds * 1000L)).coerceAtLeast(0L)
    val mins = TimeUnit.MILLISECONDS.toMinutes(diffMs)
    val hours = TimeUnit.MILLISECONDS.toHours(diffMs)
    val days = TimeUnit.MILLISECONDS.toDays(diffMs)
    return when {
        mins < 1 -> "Just now"
        mins < 60 -> "${mins}m"
        hours < 24 -> "${hours}h"
        days < 7 -> "${days}d"
        else -> "${days / 7}w"
    }
}

internal fun formatInstagramDuration(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

internal fun shareInstagramPost(context: Context, post: InstagramPost) {
    if (post.code.isBlank()) return
    val url = if (post.isReel) {
        "${InstagramClient.BASE_URL}/reel/${post.code}/"
    } else {
        "${InstagramClient.BASE_URL}/p/${post.code}/"
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, null))
    }
}
