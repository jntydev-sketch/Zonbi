package com.example.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.BitmapFactory
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import coil.annotation.ExperimentalCoilApi
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.size.Precision
import com.example.R
import com.example.data.util.ActorPhotoFraming
import com.example.downloads.DownloadStorage
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.ui.theme.privacyImageBlur
import com.example.util.ProfileImageOptimizer
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeChild
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Defines which circular image representation [ProfilePicturePreviewModal] renders.
 */
@Immutable
sealed interface ProfilePreviewImage {
    @Immutable
    data class Actor(
        val rawUrl: String,
        val posX: Float = ActorPhotoFraming.DEFAULT_POS_X,
        val posY: Float = ActorPhotoFraming.DEFAULT_POS_Y,
        val zoom: Float = ActorPhotoFraming.DEFAULT_ZOOM
    ) : ProfilePreviewImage

    @Immutable
    data class StudioLogo(
        val logoUrl: String,
        val backgroundColor: Color,
        val fallbackDrawableRes: Int? = null,
        val fallbackInitials: String = "S",
        val borderColor: Color = Color.White.copy(alpha = 0.28f)
    ) : ProfilePreviewImage
}

/**
 * Contextual action button displayed beneath the expanded profile circle.
 */
@Immutable
data class ProfilePreviewAction(
    val label: String,
    val icon: AppIconRole,
    val isActive: Boolean = false,
    val activeContainerColor: Color? = null,
    val activeContentColor: Color? = null,
    val dismissOnClick: Boolean = true,
    val testTag: String,
    val onClick: () -> Unit
)

@Immutable
private data class CachedPreviewFileMeta(
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val fileSizeBytes: Long = 0L,
    val isCroppedLocal: Boolean = false
)

@Immutable
private data class ResolvedPreviewMediaInfo(
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val fileSizeBytes: Long = 0L,
    val isCroppedLocal: Boolean = false
) {
    val hasAnyInfo: Boolean
        get() = (widthPx > 0 && heightPx > 0) || fileSizeBytes > 0L
}

private data class CachedMemoryLookupResult(
    val memoryKey: String?,
    val widthPx: Int = 0,
    val heightPx: Int = 0
)

private val PreviewHeartRose = Color(0xFFF43F5E)

private const val PREVIEW_ENTER_ALPHA_MS = 200
private const val PREVIEW_EXIT_DURATION_MS = 165
private const val PREVIEW_INITIAL_SCALE = 0.84f
private const val PREVIEW_DISMISS_TARGET_SCALE = 0.84f

@Stable
class ProfilePreviewEntryState(
    val id: Long,
    displayName: String,
    image: ProfilePreviewImage,
    actions: List<ProfilePreviewAction>,
    onDismiss: () -> Unit,
    showImageSizeBadge: Boolean
) {
    var displayName by mutableStateOf(displayName)
    var image by mutableStateOf(image)
    var actions by mutableStateOf(actions)
    var onDismiss by mutableStateOf(onDismiss)
    var showImageSizeBadge by mutableStateOf(showImageSizeBadge)
}

@Stable
class ProfilePreviewHostState {
    internal val entries = mutableStateListOf<ProfilePreviewEntryState>()
    private var nextId = 0L

    val hasActiveEntries: Boolean
        get() = entries.isNotEmpty()

    internal fun nextEntryId(): Long = ++nextId

    internal fun register(entry: ProfilePreviewEntryState) {
        if (entries.none { it.id == entry.id }) {
            entries.add(entry)
        }
    }

    internal fun unregister(id: Long) {
        entries.removeAll { it.id == id }
    }
}

val LocalProfilePreviewHost = compositionLocalOf<ProfilePreviewHostState?> { null }

@Composable
fun rememberProfilePreviewHostState(): ProfilePreviewHostState = remember { ProfilePreviewHostState() }

/**
 * Full-bleed in-window host mounted inside [com.example.MainActivity] so expanded profile
 * picture previews open and close in the exact Activity window with zero Dialog window creation,
 * zero status/nav bar seam, and smooth interpolated Haze frosted backdrop blur.
 */
@Composable
fun ProfilePreviewOverlayHost(
    hostState: ProfilePreviewHostState,
    blurHazeState: HazeState? = null,
    modifier: Modifier = Modifier
) {
    if (hostState.entries.isEmpty()) return
    Box(modifier = modifier.fillMaxSize()) {
        hostState.entries.forEach { entry ->
            key(entry.id) {
                ProfilePicturePreviewOverlayContent(
                    displayName = entry.displayName,
                    image = entry.image,
                    actions = entry.actions,
                    onDismiss = entry.onDismiss,
                    showImageSizeBadge = entry.showImageSizeBadge,
                    blurHazeState = blurHazeState,
                    isDialogFallback = false
                )
            }
        }
    }
}

/**
 * Instagram-style expanded profile picture preview modal with instant Frame-0 cached bitmap
 * continuity, zero-jump badge layout slot, smooth spring open & symmetric ease-out / swipe-to-dismiss
 * close, and same-window hardware frosted backdrop blur (with edge-to-edge Dialog fallback).
 */
@Composable
fun ProfilePicturePreviewModal(
    displayName: String,
    image: ProfilePreviewImage,
    actions: List<ProfilePreviewAction>,
    onDismiss: () -> Unit,
    showImageSizeBadge: Boolean = true
) {
    val hostState = LocalProfilePreviewHost.current
    if (hostState != null) {
        val entry = remember(hostState) {
            ProfilePreviewEntryState(
                id = hostState.nextEntryId(),
                displayName = displayName,
                image = image,
                actions = actions,
                onDismiss = onDismiss,
                showImageSizeBadge = showImageSizeBadge
            )
        }
        SideEffect {
            entry.displayName = displayName
            entry.image = image
            entry.actions = actions
            entry.onDismiss = onDismiss
            entry.showImageSizeBadge = showImageSizeBadge
        }
        DisposableEffect(hostState, entry) {
            hostState.register(entry)
            onDispose {
                hostState.unregister(entry.id)
            }
        }
    } else {
        ProfilePicturePreviewOverlayContent(
            displayName = displayName,
            image = image,
            actions = actions,
            onDismiss = onDismiss,
            showImageSizeBadge = showImageSizeBadge,
            blurHazeState = null,
            isDialogFallback = true
        )
    }
}

@OptIn(ExperimentalCoilApi::class)
@Composable
private fun ProfilePicturePreviewOverlayContent(
    displayName: String,
    image: ProfilePreviewImage,
    actions: List<ProfilePreviewAction>,
    onDismiss: () -> Unit,
    showImageSizeBadge: Boolean,
    blurHazeState: HazeState?,
    isDialogFallback: Boolean
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val isBetaTest = LocalBetaTestPrivacy.current
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    val openCloseProgress = remember { Animatable(0f) }
    val circleScale = remember { Animatable(PREVIEW_INITIAL_SCALE) }
    var rawDragOffsetY by remember { mutableFloatStateOf(0f) }
    val dragSettleOffsetY = remember { Animatable(0f) }
    var isDismissing by remember { mutableStateOf(false) }

    val dismissThresholdPx = remember(density) { with(density) { 110.dp.toPx() } }
    val exitGlideDistancePx = remember(density) { with(density) { 260.dp.toPx() } }

    fun currentDragOffsetY(): Float = rawDragOffsetY + dragSettleOffsetY.value

    LaunchedEffect(Unit) {
        launch {
            openCloseProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = PREVIEW_ENTER_ALPHA_MS,
                    easing = AppMotion.SmoothEaseOut
                )
            )
        }
        launch {
            circleScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.85f,
                    stiffness = 560f
                )
            )
        }
    }

    fun triggerDismiss(
        swipeDirection: Float = 0f,
        afterDismiss: (() -> Unit)? = null
    ) {
        if (isDismissing) return
        isDismissing = true
        val startOffset = currentDragOffsetY()
        rawDragOffsetY = 0f
        coroutineScope.launch {
            dragSettleOffsetY.snapTo(startOffset)
            val animSpec = tween<Float>(
                durationMillis = PREVIEW_EXIT_DURATION_MS,
                easing = AppMotion.SmoothEaseOut
            )
            val targetOffset = if (swipeDirection != 0f) {
                startOffset + (swipeDirection * exitGlideDistancePx)
            } else {
                0f
            }
            val j1 = launch {
                openCloseProgress.animateTo(targetValue = 0f, animationSpec = animSpec)
            }
            val j2 = launch {
                circleScale.animateTo(
                    targetValue = PREVIEW_DISMISS_TARGET_SCALE,
                    animationSpec = animSpec
                )
            }
            val j3 = if (abs(startOffset - targetOffset) > 0.5f) {
                launch {
                    dragSettleOffsetY.animateTo(targetValue = targetOffset, animationSpec = animSpec)
                }
            } else {
                null
            }
            j1.join()
            j2.join()
            j3?.join()
            latestOnDismiss()
            afterDismiss?.invoke()
        }
    }

    val settleAfterDrag: (Float) -> Unit = remember(dismissThresholdPx) {
        { velocityY ->
            if (!isDismissing) {
                val offset = currentDragOffsetY()
                val shouldDismiss = abs(offset) > dismissThresholdPx || abs(velocityY) > 900f
                if (shouldDismiss) {
                    val dir = when {
                        abs(velocityY) > 120f -> if (velocityY >= 0f) 1f else -1f
                        offset >= 0f -> 1f
                        else -> -1f
                    }
                    triggerDismiss(swipeDirection = dir)
                } else {
                    rawDragOffsetY = 0f
                    coroutineScope.launch {
                        dragSettleOffsetY.snapTo(offset)
                        dragSettleOffsetY.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(
                                dampingRatio = 0.82f,
                                stiffness = 580f
                            )
                        )
                    }
                }
            }
        }
    }

    val draggableState = rememberDraggableState { delta ->
        if (!isDismissing) {
            rawDragOffsetY += delta
        }
    }

    // Synchronous Frame-0 RAM cache lookup so already-visible avatars render immediately with zero shimmer
    val initialMemHit = remember(image, context) {
        when (image) {
            is ProfilePreviewImage.Actor -> findExistingActorMemoryCache(
                context = context,
                rawUrl = image.rawUrl,
                posX = image.posX,
                posY = image.posY,
                zoom = image.zoom
            )
            is ProfilePreviewImage.StudioLogo -> findExistingStudioMemoryCache(
                context = context,
                logoUrl = image.logoUrl
            )
        }
    }

    var intrinsicDimensions by remember(image) {
        mutableStateOf(
            if (initialMemHit.widthPx > 0 && initialMemHit.heightPx > 0) {
                initialMemHit.widthPx to initialMemHit.heightPx
            } else {
                0 to 0
            }
        )
    }
    var cachedFileMeta by remember(image) { mutableStateOf(CachedPreviewFileMeta()) }

    LaunchedEffect(image, showImageSizeBadge) {
        if (!showImageSizeBadge) return@LaunchedEffect
        val meta = withContext(Dispatchers.IO) {
            when (image) {
                is ProfilePreviewImage.Actor -> {
                    val cleanUrl = image.rawUrl.trim()
                    val croppedFile = if (cleanUrl.isNotEmpty()) {
                        ProfileImageOptimizer.getCachedActorFile(
                            context = context,
                            rawUrl = cleanUrl,
                            posX = image.posX,
                            posY = image.posY,
                            zoom = image.zoom
                        )
                    } else null

                    if (croppedFile != null && croppedFile.exists() && croppedFile.length() > 0L) {
                        val bounds = readImageBounds(croppedFile.absolutePath)
                        CachedPreviewFileMeta(
                            widthPx = bounds.first,
                            heightPx = bounds.second,
                            fileSizeBytes = croppedFile.length(),
                            isCroppedLocal = true
                        )
                    } else {
                        val cachedSize = if (cleanUrl.isNotEmpty()) {
                            readCoilDiskCacheSize(context, cleanUrl)
                        } else 0L
                        CachedPreviewFileMeta(
                            widthPx = 0,
                            heightPx = 0,
                            fileSizeBytes = cachedSize,
                            isCroppedLocal = false
                        )
                    }
                }

                is ProfilePreviewImage.StudioLogo -> {
                    val cleanUrl = image.logoUrl.trim()
                    var width = 0
                    var height = 0
                    var sizeBytes = 0L
                    if (cleanUrl.isNotEmpty()) {
                        val snapshot = runCatching {
                            context.imageLoader.diskCache?.openSnapshot(cleanUrl)
                        }.getOrNull()
                        if (snapshot != null) {
                            snapshot.use { snap ->
                                val file = snap.data.toFile()
                                if (file.exists() && file.length() > 0L) {
                                    sizeBytes = file.length()
                                    val bounds = readImageBounds(file.absolutePath)
                                    width = bounds.first
                                    height = bounds.second
                                }
                            }
                        }
                    }
                    CachedPreviewFileMeta(
                        widthPx = width,
                        heightPx = height,
                        fileSizeBytes = sizeBytes,
                        isCroppedLocal = false
                    )
                }
            }
        }
        cachedFileMeta = meta
    }

    val resolvedMediaInfo = remember(cachedFileMeta, intrinsicDimensions) {
        ResolvedPreviewMediaInfo(
            widthPx = cachedFileMeta.widthPx.takeIf { it > 0 } ?: intrinsicDimensions.first,
            heightPx = cachedFileMeta.heightPx.takeIf { it > 0 } ?: intrinsicDimensions.second,
            fileSizeBytes = cachedFileMeta.fileSizeBytes,
            isCroppedLocal = cachedFileMeta.isCroppedLocal
        )
    }

    val badgeAlpha by animateFloatAsState(
        targetValue = if (showImageSizeBadge && resolvedMediaInfo.hasAnyInfo) 1f else 0f,
        animationSpec = tween(durationMillis = 160, easing = AppMotion.SmoothEaseOut),
        label = "preview_size_badge_alpha"
    )

    val useInWindowHaze = !isDialogFallback &&
        blurHazeState != null &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val baseScrimAlpha = if (useInWindowHaze) 0.54f else 0.80f
    val scrimBrush = remember(baseScrimAlpha) {
        Brush.radialGradient(
            colors = listOf(
                Color.Black.copy(alpha = (baseScrimAlpha - 0.08f).coerceAtLeast(0.32f)),
                Color.Black.copy(alpha = (baseScrimAlpha + 0.14f).coerceAtMost(0.92f))
            )
        )
    }
    val hazeStyle = remember {
        HazeStyle(
            backgroundColor = Color.Transparent,
            tint = HazeTint(Color.Transparent),
            blurRadius = 20.dp,
            noiseFactor = 0f
        )
    }

    val computeBackdropAlpha: () -> Float = remember {
        {
            val p = openCloseProgress.value
            val dragFade = (1f - (abs(currentDragOffsetY()) / (dismissThresholdPx * 2.2f)) * 0.7f)
                .coerceIn(0f, 1f)
            (p * dragFade).coerceIn(0f, 1f)
        }
    }
    val computeControlsAlpha: () -> Float = remember {
        {
            val p = openCloseProgress.value
            val dragFade = (1f - (abs(currentDragOffsetY()) / (dismissThresholdPx * 0.9f)))
                .coerceIn(0f, 1f)
            (p * dragFade).coerceIn(0f, 1f)
        }
    }
    val computeCircleScale: () -> Float = remember {
        {
            val dragShrink = (1f - (abs(currentDragOffsetY()) / (dismissThresholdPx * 1.6f)) * 0.14f)
                .coerceIn(0.84f, 1f)
            (circleScale.value * dragShrink).coerceIn(0.76f, 1.06f)
        }
    }
    val computeCircleAlpha: () -> Float = remember {
        {
            val p = openCloseProgress.value
            val dragFade = (1f - (abs(currentDragOffsetY()) / (dismissThresholdPx * 2.8f)) * 0.45f)
                .coerceIn(0f, 1f)
            (p * dragFade).coerceIn(0f, 1f)
        }
    }

    val body: @Composable () -> Unit = {
        val view = LocalView.current

        // Intercept system/gesture Back consistently during open, idle, and closing frames
        BackHandler(enabled = true) {
            triggerDismiss()
        }

        // Keep status & navigation bar icons crisp white above the dark backdrop, then restore seamlessly
        if (!isDialogFallback) {
            DisposableEffect(view) {
                val window = findComponentActivityWindow(view)
                val controller = window?.let { WindowCompat.getInsetsController(it, view) }
                val prevLightStatus = controller?.isAppearanceLightStatusBars
                val prevLightNav = controller?.isAppearanceLightNavigationBars
                if (controller != null) {
                    controller.isAppearanceLightStatusBars = false
                    controller.isAppearanceLightNavigationBars = false
                }
                onDispose {
                    if (controller != null) {
                        if (prevLightStatus != null) {
                            controller.isAppearanceLightStatusBars = prevLightStatus
                        }
                        if (prevLightNav != null) {
                            controller.isAppearanceLightNavigationBars = prevLightNav
                        }
                    }
                }
            }
        }

        val backdropInteraction = remember { MutableInteractionSource() }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .draggable(
                    state = draggableState,
                    orientation = Orientation.Vertical,
                    enabled = !isDismissing,
                    onDragStopped = { velocity -> settleAfterDrag(velocity) }
                )
                .testTag("profile_picture_preview_modal"),
            contentAlignment = Alignment.Center
        ) {
            // Static-radius GPU Haze layer animated strictly via graphicsLayer alpha (zero blur-shader churn)
            if (useInWindowHaze && blurHazeState != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .graphicsLayer { alpha = computeBackdropAlpha() }
                        .hazeChild(
                            state = blurHazeState,
                            style = hazeStyle
                        )
                )
            }

            // Full-bleed frosted radial scrim drawn directly on GPU with cached Brush
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = backdropInteraction,
                        indication = null,
                        enabled = !isDismissing,
                        onClick = { triggerDismiss() }
                    )
                    .drawBehind {
                        val a = computeBackdropAlpha()
                        if (a > 0.001f) {
                            drawRect(brush = scrimBrush, alpha = a)
                        }
                    }
            )

            val compactVertical = maxHeight < 500.dp
            val circleSize = minOf(
                maxWidth - 72.dp,
                maxHeight * if (compactVertical) 0.38f else 0.42f,
                286.dp
            ).coerceAtLeast(if (compactVertical) 136.dp else 180.dp)
            val titleBottomGap = if (compactVertical) 10.dp else 18.dp
            val badgeTopGap = if (compactVertical) 10.dp else 14.dp
            val actionsTopGap = if (compactVertical) 14.dp else 22.dp

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .widthIn(max = 420.dp)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                if (displayName.isNotBlank()) {
                    Text(
                        text = displayName,
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = LocalTextStyle.current.merge(
                            TextStyle(
                                shadow = Shadow(
                                    color = Color.Black.copy(alpha = 0.55f),
                                    offset = Offset(0f, 2f),
                                    blurRadius = 10f
                                )
                            )
                        ),
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .graphicsLayer {
                                val a = computeControlsAlpha()
                                alpha = a
                                translationY = -(1f - a) * 14f
                            }
                            .testTag("profile_picture_preview_title")
                    )
                    Spacer(modifier = Modifier.height(titleBottomGap))
                }

                // Expanded Circular Avatar (absorbs taps so tapping the circle itself doesn't dismiss)
                Box(
                    modifier = Modifier
                        .size(circleSize)
                        .testTag("profile_picture_preview_image")
                        .graphicsLayer {
                            val s = computeCircleScale()
                            scaleX = s
                            scaleY = s
                            translationY = currentDragOffsetY() * 0.85f
                            alpha = computeCircleAlpha()
                            transformOrigin = TransformOrigin.Center
                        }
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    when (image) {
                        is ProfilePreviewImage.Actor -> {
                            ExpandedActorCircleContent(
                                image = image,
                                displayName = displayName,
                                placeholderMemKey = initialMemHit.memoryKey,
                                isBetaTest = isBetaTest,
                                onDimensionsResolved = { w, h ->
                                    if (w > 0 && h > 0 && intrinsicDimensions != (w to h)) {
                                        intrinsicDimensions = w to h
                                    }
                                }
                            )
                        }

                        is ProfilePreviewImage.StudioLogo -> {
                            ExpandedStudioCircleContent(
                                image = image,
                                displayName = displayName,
                                placeholderMemKey = initialMemHit.memoryKey,
                                isBetaTest = isBetaTest,
                                onDimensionsResolved = { w, h ->
                                    if (w > 0 && h > 0 && intrinsicDimensions != (w to h)) {
                                        intrinsicDimensions = w to h
                                    }
                                }
                            )
                        }
                    }
                }

                // Fixed-height badge slot prevents the avatar & buttons from shifting vertically mid-open
                if (showImageSizeBadge) {
                    Spacer(modifier = Modifier.height(badgeTopGap))
                    Box(
                        modifier = Modifier
                            .height(28.dp)
                            .graphicsLayer {
                                alpha = computeControlsAlpha() * badgeAlpha
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (resolvedMediaInfo.hasAnyInfo) {
                            ProfileImageSizeBadge(info = resolvedMediaInfo)
                        }
                    }
                }

                if (actions.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(actionsTopGap))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                val a = computeControlsAlpha()
                                alpha = a
                                translationY = (1f - a) * 20f
                            },
                        horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.Top
                    ) {
                        actions.forEach { action ->
                            ProfilePreviewActionButton(
                                action = action,
                                enabled = !isDismissing,
                                onInvoke = {
                                    if (isDismissing) return@ProfilePreviewActionButton
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (action.dismissOnClick) {
                                        triggerDismiss(afterDismiss = action.onClick)
                                    } else {
                                        action.onClick()
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (isDialogFallback) {
        Dialog(
            onDismissRequest = { triggerDismiss() },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnBackPress = true,
                dismissOnClickOutside = false
            )
        ) {
            val view = LocalView.current
            SideEffect {
                (view.parent as? DialogWindowProvider)?.window?.let { window ->
                    WindowCompat.setDecorFitsSystemWindows(window, false)
                    window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
                    window.decorView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    window.decorView.setPadding(0, 0, 0, 0)
                    window.decorView.findViewById<View>(android.R.id.content)?.setPadding(0, 0, 0, 0)
                    window.setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT
                    )
                    window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    @Suppress("DEPRECATION")
                    window.clearFlags(
                        WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                            WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
                    )
                    @Suppress("DEPRECATION")
                    window.addFlags(
                        WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                            WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR
                    )
                    window.setDimAmount(0f)
                    window.setWindowAnimations(0)
                    @Suppress("DEPRECATION")
                    window.statusBarColor = android.graphics.Color.TRANSPARENT
                    @Suppress("DEPRECATION")
                    window.navigationBarColor = android.graphics.Color.TRANSPARENT
                    window.attributes = window.attributes.apply {
                        width = WindowManager.LayoutParams.MATCH_PARENT
                        height = WindowManager.LayoutParams.MATCH_PARENT
                        gravity = Gravity.FILL
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            layoutInDisplayCutoutMode =
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                                } else {
                                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                                }
                        }
                    }
                    WindowCompat.getInsetsController(window, view).apply {
                        isAppearanceLightStatusBars = false
                        isAppearanceLightNavigationBars = false
                    }
                }
            }
            body()
        }
    } else {
        body()
    }
}

@Composable
private fun ExpandedActorCircleContent(
    image: ProfilePreviewImage.Actor,
    displayName: String,
    placeholderMemKey: String?,
    isBetaTest: Boolean,
    onDimensionsResolved: (Int, Int) -> Unit
) {
    val context = LocalContext.current
    val cleanUrl = image.rawUrl.trim()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF1A1A1E)),
        contentAlignment = Alignment.Center
    ) {
        if (cleanUrl.isNotEmpty()) {
            val actorMediaVersion by ProfileImageOptimizer.actorMediaVersion.collectAsState()
            val actorDisplay = remember(cleanUrl, image.posX, image.posY, image.zoom, placeholderMemKey, actorMediaVersion, context) {
                ProfileImageOptimizer.resolveActorDisplay(
                    context = context,
                    rawUrl = cleanUrl,
                    posX = image.posX,
                    posY = image.posY,
                    zoom = image.zoom,
                    sizePx = 1024,
                    crossfadeMs = if (placeholderMemKey != null) 0 else 140,
                    memoryKeySuffix = "preview_1024",
                    placeholderMemoryCacheKey = placeholderMemKey
                )
            }
            val painter = rememberAsyncImagePainter(model = actorDisplay.request)
            val state = painter.state
            val isError = state is AsyncImagePainter.State.Error
            val isLoading = state is AsyncImagePainter.State.Loading

            LaunchedEffect(state) {
                if (state is AsyncImagePainter.State.Success) {
                    val d = state.result.drawable
                    if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                        onDimensionsResolved(d.intrinsicWidth, d.intrinsicHeight)
                    }
                }
            }

            if (isLoading && placeholderMemKey == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = 0.06f))
                        .sharedShimmerBackground()
                )
            }

            if (!isError) {
                Image(
                    painter = painter,
                    contentDescription = displayName,
                    contentScale = ContentScale.Crop,
                    alignment = BiasAlignment(actorDisplay.biasX, actorDisplay.biasY),
                    modifier = Modifier
                        .fillMaxSize()
                        .privacyImageBlur(isBetaTest)
                        .applyActorZoomAndPan(actorDisplay.zoom, actorDisplay.biasX, actorDisplay.biasY)
                )
                if (isBetaTest && (!isLoading || placeholderMemKey != null)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(PrivacyScrim)
                    )
                }
            } else {
                Icon(
                    imageVector = appIcon(AppIconRole.ACTOR),
                    contentDescription = displayName,
                    tint = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.size(72.dp)
                )
            }
        } else {
            Icon(
                imageVector = appIcon(AppIconRole.ACTOR),
                contentDescription = displayName,
                tint = Color.White.copy(alpha = 0.55f),
                modifier = Modifier.size(72.dp)
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(1.75.dp, Color.White.copy(alpha = 0.30f), CircleShape)
        )
    }
}

@OptIn(ExperimentalCoilApi::class)
@Composable
private fun ExpandedStudioCircleContent(
    image: ProfilePreviewImage.StudioLogo,
    displayName: String,
    placeholderMemKey: String?,
    isBetaTest: Boolean,
    onDimensionsResolved: (Int, Int) -> Unit
) {
    val context = LocalContext.current
    val cleanUrl = image.logoUrl.trim()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(image.backgroundColor),
        contentAlignment = Alignment.Center
    ) {
        when {
            cleanUrl.isNotEmpty() -> {
                val request = remember(cleanUrl, placeholderMemKey, context) {
                    ImageRequest.Builder(context)
                        .data(cleanUrl)
                        .size(1024, 1024)
                        .precision(Precision.INEXACT)
                        .allowHardware(true)
                        .memoryCacheKey("${cleanUrl}_preview_1024")
                        .diskCacheKey(cleanUrl)
                        .apply {
                            if (!placeholderMemKey.isNullOrBlank()) {
                                placeholderMemoryCacheKey(MemoryCache.Key(placeholderMemKey))
                                crossfade(false)
                            } else {
                                crossfade(140)
                            }
                        }
                        .build()
                }
                val painter = rememberAsyncImagePainter(model = request)
                val state = painter.state
                val isError = state is AsyncImagePainter.State.Error
                val isLoading = state is AsyncImagePainter.State.Loading

                LaunchedEffect(state) {
                    if (state is AsyncImagePainter.State.Success) {
                        val d = state.result.drawable
                        if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                            onDimensionsResolved(d.intrinsicWidth, d.intrinsicHeight)
                        }
                    }
                }

                if (isLoading && placeholderMemKey == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.White.copy(alpha = 0.06f))
                            .sharedShimmerBackground()
                    )
                }

                if (!isError) {
                    Image(
                        painter = painter,
                        contentDescription = displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp)
                            .privacyImageBlur(isBetaTest)
                    )
                    if (isBetaTest && (!isLoading || placeholderMemKey != null)) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(PrivacyScrim)
                        )
                    }
                } else if (image.fallbackDrawableRes != null) {
                    Image(
                        painter = painterResource(id = image.fallbackDrawableRes),
                        contentDescription = displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp)
                            .privacyImageBlur(isBetaTest)
                    )
                } else {
                    Text(
                        text = image.fallbackInitials,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 56.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            image.fallbackDrawableRes != null -> {
                Image(
                    painter = painterResource(id = image.fallbackDrawableRes),
                    contentDescription = displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp)
                        .privacyImageBlur(isBetaTest)
                )
            }

            else -> {
                Icon(
                    imageVector = appIcon(AppIconRole.STUDIO),
                    contentDescription = displayName,
                    tint = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.size(72.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(2.dp, image.borderColor, CircleShape)
        )
    }
}

@Composable
private fun ProfileImageSizeBadge(info: ResolvedPreviewMediaInfo) {
    val label = buildString {
        if (info.isCroppedLocal) {
            append(stringResource(R.string.profile_preview_cropped_label))
        }
        if (info.widthPx > 0 && info.heightPx > 0) {
            if (isNotEmpty()) append(" • ")
            append("${info.widthPx} × ${info.heightPx}")
        }
        if (info.fileSizeBytes > 0L) {
            if (isNotEmpty()) append(" • ")
            append(DownloadStorage.formatBytes(info.fileSizeBytes))
        }
    }
    if (label.isEmpty()) return

    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.14f))
            .border(0.8.dp, Color.White.copy(alpha = 0.20f), CircleShape)
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .testTag("profile_picture_preview_size_badge"),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.92f),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
        )
    }
}

@Composable
private fun ProfilePreviewActionButton(
    action: ProfilePreviewAction,
    enabled: Boolean,
    onInvoke: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.91f else 1f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 700f),
        label = "preview_action_press_scale"
    )

    val targetContainer = when {
        action.isActive -> action.activeContainerColor ?: if (action.icon == AppIconRole.HEART) {
            PreviewHeartRose
        } else {
            Color.White
        }
        else -> Color.White.copy(alpha = 0.16f)
    }
    val targetContent = when {
        action.isActive -> action.activeContentColor ?: if (action.icon == AppIconRole.HEART) {
            Color.White
        } else {
            Color.Black
        }
        else -> Color.White
    }
    val animatedContainer by animateColorAsState(
        targetValue = targetContainer,
        animationSpec = tween(durationMillis = 160, easing = AppMotion.SmoothEaseOut),
        label = "preview_action_container"
    )
    val animatedContent by animateColorAsState(
        targetValue = targetContent,
        animationSpec = tween(durationMillis = 160, easing = AppMotion.SmoothEaseOut),
        label = "preview_action_content"
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .widthIn(min = 68.dp, max = 92.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
    ) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(52.dp)
                .clip(CircleShape)
                .background(animatedContainer)
                .border(
                    width = 1.dp,
                    color = if (action.isActive) Color.Transparent else Color.White.copy(alpha = 0.24f),
                    shape = CircleShape
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(color = Color.White),
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onInvoke
                )
                .testTag(action.testTag),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = appIcon(action.icon, isActive = action.isActive),
                contentDescription = action.label,
                tint = animatedContent,
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = action.label,
            color = Color.White.copy(alpha = 0.94f),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = LocalTextStyle.current.merge(
                TextStyle(
                    shadow = Shadow(
                        color = Color.Black.copy(alpha = 0.45f),
                        offset = Offset(0f, 1f),
                        blurRadius = 6f
                    )
                )
            )
        )
    }
}

private fun findExistingActorMemoryCache(
    context: Context,
    rawUrl: String,
    posX: Float,
    posY: Float,
    zoom: Float
): CachedMemoryLookupResult {
    val cleanUrl = rawUrl.trim()
    if (cleanUrl.isEmpty()) return CachedMemoryLookupResult(null)
    val memoryCache = runCatching { context.imageLoader.memoryCache }.getOrNull()
        ?: return CachedMemoryLookupResult(null)

    val croppedFile = ProfileImageOptimizer.getCachedActorFile(
        context = context,
        rawUrl = cleanUrl,
        posX = posX,
        posY = posY,
        zoom = zoom
    )
    val candidates = buildList {
        if (croppedFile != null) {
            val filePrefix = "${croppedFile.absolutePath}_${croppedFile.length()}"
            add("${filePrefix}_preview_1024")
            add("${filePrefix}_256")
            add("${filePrefix}_scene_details")
            add("${filePrefix}_200")
            add("${filePrefix}_")
        }
        add("${cleanUrl}_preview_1024")
        add("${cleanUrl}_256")
        add("${cleanUrl}_scene_details")
        add("${cleanUrl}_200")
        add(cleanUrl)
    }
    return lookupFirstMemoryHit(memoryCache, candidates)
}

private fun findExistingStudioMemoryCache(
    context: Context,
    logoUrl: String
): CachedMemoryLookupResult {
    val cleanUrl = logoUrl.trim()
    if (cleanUrl.isEmpty()) return CachedMemoryLookupResult(null)
    val memoryCache = runCatching { context.imageLoader.memoryCache }.getOrNull()
        ?: return CachedMemoryLookupResult(null)
    val candidates = listOf(
        "${cleanUrl}_preview_1024",
        "${cleanUrl}_256",
        cleanUrl
    )
    return lookupFirstMemoryHit(memoryCache, candidates)
}

private fun lookupFirstMemoryHit(
    memoryCache: MemoryCache,
    candidateKeys: List<String>
): CachedMemoryLookupResult {
    for (candidate in candidateKeys) {
        val hit = memoryCache[MemoryCache.Key(candidate)]
        if (hit != null) {
            val bmp = hit.bitmap
            return CachedMemoryLookupResult(
                memoryKey = candidate,
                widthPx = bmp.width.coerceAtLeast(0),
                heightPx = bmp.height.coerceAtLeast(0)
            )
        }
    }
    return CachedMemoryLookupResult(null)
}

private fun findComponentActivityWindow(view: View): Window? {
    var ctx: Context? = view.context
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx.window
        ctx = ctx.baseContext
    }
    return null
}

private fun readImageBounds(filePath: String): Pair<Int, Int> {
    return runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(filePath, opts)
        opts.outWidth.coerceAtLeast(0) to opts.outHeight.coerceAtLeast(0)
    }.getOrDefault(0 to 0)
}

@OptIn(ExperimentalCoilApi::class)
private fun readCoilDiskCacheSize(context: Context, key: String): Long {
    return runCatching {
        context.imageLoader.diskCache?.openSnapshot(key)?.use { snapshot ->
            val file = snapshot.data.toFile()
            if (file.exists()) file.length() else 0L
        } ?: 0L
    }.getOrDefault(0L)
}
