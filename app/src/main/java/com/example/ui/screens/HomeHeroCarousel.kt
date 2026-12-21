package com.example.ui.screens

import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.decode.DataSource
import coil.request.ImageRequest
import coil.size.Precision
import com.example.AppMemoryGuard
import com.example.GoonyApplication
import com.example.R
import com.example.data.local.entity.StudioLogoConfig
import com.example.data.local.entity.defaultStudioLogoConfigFor
import com.example.data.local.entity.normalizeStudioConfigKey
import com.example.data.util.HeroModePolicy
import com.example.data.util.HeroSlideItem
import com.example.network.PornhubScraper
import com.example.network.StashDbApiService
import com.example.network.StashScene
import com.example.network.XhamsterCatalogScraper
import com.example.ui.components.AppMotion
import com.example.ui.components.HERO_PAGE_MEDIA_TRAVEL
import com.example.ui.components.HERO_WIPE_CURVE_TRANSITION_MS
import com.example.ui.components.HERO_WIPE_SLIDE_MILLIS
import com.example.ui.components.HeroPageWipe
import com.example.ui.components.HeroWipeBlurCache
import com.example.ui.components.HeroWipeSlideEasing
import com.example.ui.components.SettingsTokens
import com.example.ui.components.heroOffsetOf
import com.example.ui.components.heroPageTextDrift
import com.example.ui.components.rememberSceneCoverRevealState
import com.example.ui.components.sharedShimmerBackground
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.LocalVaultPalette
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.ui.theme.privacyImageBlur
import com.example.util.PornhubCoverCache
import com.example.util.SexMexCoverCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private const val HERO_ASPECT_RATIO = 16f / 9f
private val HERO_CARD_STAGE_CORNER_RADIUS = 20.dp
private val HERO_CARD_STAGE_MAX_WIDTH = 840.dp
private const val HERO_MAX_VISIBLE_DOTS = 7

private enum class HeroContentState {
    LOADING,
    READY,
    ERROR
}

@Composable
fun HomeHeroSection(
    slides: List<HeroSlideItem>,
    isLoading: Boolean,
    isAutoScrollEnabled: Boolean,
    phaseProvider: () -> Float,
    onOpenSceneDetails: (StashScene) -> Unit,
    onRetry: () -> Unit,
    onRequestSexMexCoverRefresh: ((StashScene) -> Unit)? = null,
    onRequestPornhubCoverRefresh: ((StashScene) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val contentState = when {
        slides.isNotEmpty() -> HeroContentState.READY
        isLoading -> HeroContentState.LOADING
        else -> HeroContentState.ERROR
    }

    HeroFrameContainer(
        modifier = modifier.testTag("home_hero_section")
    ) { shape ->
        Crossfade(
            targetState = contentState,
            animationSpec = AppMotion.DefaultFloatSpec,
            label = "home_hero_content_crossfade",
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
        ) { state ->
            when (state) {
                HeroContentState.LOADING -> {
                    HomeHeroSkeletonContent(phaseProvider = phaseProvider)
                }
                HeroContentState.READY -> {
                    HomeHeroPagerContent(
                        slides = slides,
                        isAutoScrollEnabled = isAutoScrollEnabled,
                        onOpenSceneDetails = onOpenSceneDetails,
                        onRequestSexMexCoverRefresh = onRequestSexMexCoverRefresh,
                        onRequestPornhubCoverRefresh = onRequestPornhubCoverRefresh
                    )
                }
                HeroContentState.ERROR -> {
                    HomeHeroErrorContent(onRetry = onRetry)
                }
            }
        }
    }
}

@Composable
fun HomeHeroSkeleton(
    phaseProvider: () -> Float,
    modifier: Modifier = Modifier
) {
    HeroFrameContainer(
        modifier = modifier.testTag("home_hero_skeleton")
    ) {
        HomeHeroSkeletonContent(phaseProvider = phaseProvider)
    }
}

@Composable
private fun HeroFrameContainer(
    modifier: Modifier = Modifier,
    content: @Composable (shape: Shape) -> Unit
) {
    val themeBg = MaterialTheme.colorScheme.background
    val shape = remember { RoundedCornerShape(HERO_CARD_STAGE_CORNER_RADIUS) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = SettingsTokens.PageGutter),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = HERO_CARD_STAGE_MAX_WIDTH)
                .aspectRatio(HERO_ASPECT_RATIO)
                .clip(shape)
                .clipToBounds()
                .background(themeBg)
                .testTag("home_hero_frame_card")
        ) {
            content(shape)
        }
    }
}

@Composable
private fun HomeHeroSkeletonContent(
    phaseProvider: () -> Float
) {
    val themeBg = MaterialTheme.colorScheme.background
    val isLightTheme = themeBg.luminance() > 0.5f
    val (baseColor, highlightColor) = rememberHomeShimmerColors()
    val overlayBase = if (isLightTheme) {
        Color.Black.copy(alpha = 0.12f)
    } else {
        Color.White.copy(alpha = 0.16f)
    }
    val overlayHighlight = if (isLightTheme) {
        Color.Black.copy(alpha = 0.22f)
    } else {
        Color.White.copy(alpha = 0.30f)
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .homeShimmerBackground(
                    phaseProvider = phaseProvider,
                    staggerIndex = 0,
                    baseColor = baseColor,
                    highlightColor = highlightColor
                )
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, bottom = 16.dp)
                    .width(120.dp)
                    .height(26.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .homeShimmerBackground(
                        phaseProvider = phaseProvider,
                        staggerIndex = 1,
                        baseColor = overlayBase,
                        highlightColor = overlayHighlight
                    )
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp)
                    .width(46.dp)
                    .height(11.dp)
                    .clip(CircleShape)
                    .homeShimmerBackground(
                        phaseProvider = phaseProvider,
                        staggerIndex = 2,
                        baseColor = overlayBase,
                        highlightColor = overlayHighlight
                    )
            )
        }
    }
}

@Composable
private fun HomeHeroErrorContent(
    onRetry: () -> Unit
) {
    val palette = LocalVaultPalette.current
    val haptic = LocalHapticFeedback.current
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val retryBg = if (isLight) Color(0xFF1C1C1E) else Color.White
    val retryFg = if (isLight) Color.White else Color(0xFF111214)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = appIcon(AppIconRole.NO_SIGNAL),
            contentDescription = null,
            tint = palette.textSecondary.copy(alpha = 0.72f),
            modifier = Modifier.size(30.dp)
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = stringResource(R.string.hero_mode_error_load_failed),
            color = palette.textSecondary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(12.dp))
        val interactionSource = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(bounded = false, radius = 40.dp),
                    role = Role.Button,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onRetry()
                    }
                )
                .testTag("hero_retry_button"),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier
                    .height(34.dp)
                    .clip(CircleShape)
                    .background(retryBg)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = appIcon(AppIconRole.REFRESH),
                    contentDescription = null,
                    tint = retryFg,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = stringResource(R.string.hero_mode_retry),
                    color = retryFg,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun HomeHeroPagerContent(
    slides: List<HeroSlideItem>,
    isAutoScrollEnabled: Boolean,
    onOpenSceneDetails: (StashScene) -> Unit,
    onRequestSexMexCoverRefresh: ((StashScene) -> Unit)?,
    onRequestPornhubCoverRefresh: ((StashScene) -> Unit)?
) {
    val slideCount = slides.size
    if (slideCount == 0) return

    val useInfiniteLoop = slideCount > 1
    val lifecycleOwner = LocalLifecycleOwner.current
    var isLifecycleResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isLifecycleResumed = true
                Lifecycle.Event.ON_PAUSE -> isLifecycleResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    key(useInfiniteLoop) {
        val virtualCount = if (useInfiniteLoop) Int.MAX_VALUE else 1
        val initialPage = remember(slideCount, useInfiniteLoop) {
            if (useInfiniteLoop) {
                val midpoint = Int.MAX_VALUE / 2
                midpoint - (midpoint % slideCount)
            } else {
                0
            }
        }
        val pagerState = rememberPagerState(
            initialPage = initialPage,
            pageCount = { virtualCount }
        )
        val isDragged by pagerState.interactionSource.collectIsDraggedAsState()
        val isPressed by pagerState.interactionSource.collectIsPressedAsState()
        val activeIndex by remember(pagerState, slideCount) {
            derivedStateOf {
                if (slideCount <= 0) 0 else ((pagerState.currentPage % slideCount) + slideCount) % slideCount
            }
        }

        val canAutoScroll = isAutoScrollEnabled &&
            isLifecycleResumed &&
            useInfiniteLoop &&
            !isDragged &&
            !isPressed

        val density = LocalDensity.current
        val isInspection = LocalInspectionMode.current
        val isMemoryConstrained by AppMemoryGuard.isMemoryConstrained.collectAsStateWithLifecycle()
        val transitionBlurEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !isInspection &&
            !isMemoryConstrained
        val lowQualityBlur = isMemoryConstrained || HeroWipeBlurCache.defaultLowQuality
        var indicatorsWidthPx by remember { mutableIntStateOf(0) }
        val logoEndClearance = remember(indicatorsWidthPx, density, slideCount) {
            if (slideCount <= 1) {
                16.dp
            } else if (indicatorsWidthPx > 0) {
                with(density) { indicatorsWidthPx.toDp() } + 28.dp
            } else {
                104.dp
            }
        }

        val slideIds = remember(slides) { slides.map { it.scene.id } }
        var lastVisibleSceneId by remember { mutableStateOf(slides.firstOrNull()?.scene?.id) }
        LaunchedEffect(pagerState, slideIds) {
            snapshotFlow { pagerState.currentPage to pagerState.isScrollInProgress }.collect { (page, scrolling) ->
                if (!scrolling && slideIds.isNotEmpty()) {
                    val idx = ((page % slideIds.size) + slideIds.size) % slideIds.size
                    lastVisibleSceneId = slideIds[idx]
                }
            }
        }
        LaunchedEffect(slideIds) {
            if (!useInfiniteLoop || pagerState.isScrollInProgress) return@LaunchedEffect
            val targetId = lastVisibleSceneId ?: return@LaunchedEffect
            val newCount = slideIds.size
            if (newCount <= 0) return@LaunchedEffect
            val currentIdx = ((pagerState.currentPage % newCount) + newCount) % newCount
            if (slideIds[currentIdx] != targetId) {
                val desiredIdx = slideIds.indexOf(targetId)
                if (desiredIdx >= 0) {
                    val forward = (desiredIdx - currentIdx + newCount) % newCount
                    val backward = forward - newCount
                    val delta = if (abs(backward) < forward) backward else forward
                    val targetPage = (pagerState.currentPage + delta).coerceIn(0, virtualCount - 1)
                    pagerState.scrollToPage(targetPage)
                }
            }
        }

        // Swiping bows the wipe edge into an arc; auto-advance keeps it straight.
        // Held as State so animating the curve never recomposes the pager root.
        var userSwipe by remember { mutableStateOf(false) }
        LaunchedEffect(pagerState, isDragged) {
            if (isDragged) {
                userSwipe = true
            }
            snapshotFlow { pagerState.isScrollInProgress }.collect { inProgress ->
                if (!inProgress && !isDragged) {
                    userSwipe = false
                }
            }
        }
        val wipeCurveState = animateFloatAsState(
            targetValue = if (userSwipe) 1f else 0f,
            animationSpec = tween(durationMillis = HERO_WIPE_CURVE_TRANSITION_MS),
            label = "hero_wipe_curve"
        )

        LaunchedEffect(pagerState, canAutoScroll, slideCount) {
            if (!canAutoScroll) return@LaunchedEffect
            while (isActive) {
                delay(HeroModePolicy.AUTO_SCROLL_INTERVAL_MS)
                if (!pagerState.isScrollInProgress && isActive) {
                    val targetPage = pagerState.currentPage + 1
                    if (targetPage >= virtualCount) break
                    try {
                        pagerState.animateScrollToPage(
                            page = targetPage,
                            animationSpec = tween(
                                durationMillis = HERO_WIPE_SLIDE_MILLIS,
                                easing = HeroWipeSlideEasing
                            )
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Interrupted by user gesture or layout pass; resume on next cycle.
                    }
                }
            }
        }

        val flingBehavior = PagerDefaults.flingBehavior(
            state = pagerState,
            pagerSnapDistance = PagerSnapDistance.atMost(1)
        )

        val themeBg = MaterialTheme.colorScheme.background
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(themeBg)
                .graphicsLayer { clip = true }
        ) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = useInfiniteLoop,
                beyondViewportPageCount = if (useInfiniteLoop) 1 else 0,
                flingBehavior = flingBehavior,
                key = { page ->
                    val idx = ((page % slideCount) + slideCount) % slideCount
                    "${page}_${slides[idx].scene.id}"
                },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("home_hero_pager")
            ) { page ->
                val actualIndex = ((page % slideCount) + slideCount) % slideCount
                val slide = slides.getOrNull(actualIndex) ?: return@HorizontalPager
                val isCurrentPage = page == pagerState.currentPage
                HeroSlidePage(
                    slide = slide,
                    isCurrentPage = isCurrentPage,
                    isScrollInProgress = pagerState.isScrollInProgress,
                    transitionBlurEnabled = transitionBlurEnabled,
                    lowQualityBlur = lowQualityBlur,
                    logoEndClearance = logoEndClearance,
                    pageOffsetProvider = { pagerState.heroOffsetOf(page) },
                    wipeCurveProvider = { wipeCurveState.value },
                    onOpenSceneDetails = { onOpenSceneDetails(slide.scene) },
                    onRequestSexMexCoverRefresh = onRequestSexMexCoverRefresh,
                    onRequestPornhubCoverRefresh = onRequestPornhubCoverRefresh
                )
            }

            if (slideCount > 1) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        HeroPageIndicators(
                            count = slideCount,
                            activeIndex = activeIndex,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 16.dp, bottom = 16.dp)
                                .onSizeChanged { measured ->
                                    if (measured.width > 0 && measured.width != indicatorsWidthPx) {
                                        indicatorsWidthPx = measured.width
                                    }
                                }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroSlidePage(
    slide: HeroSlideItem,
    isCurrentPage: Boolean,
    isScrollInProgress: Boolean,
    transitionBlurEnabled: Boolean,
    lowQualityBlur: Boolean,
    logoEndClearance: Dp,
    pageOffsetProvider: () -> Float,
    wipeCurveProvider: () -> Float,
    onOpenSceneDetails: () -> Unit,
    onRequestSexMexCoverRefresh: ((StashScene) -> Unit)?,
    onRequestPornhubCoverRefresh: ((StashScene) -> Unit)?
) {
    val scene = slide.scene
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val layoutSign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val palette = LocalVaultPalette.current
    val isBetaTest = LocalBetaTestPrivacy.current
    val landscapeLogoState = LocalLandscapeLogoState.current
    val pornhubHdCoverState = LocalPornhubHdCoverState.current

    val isSexMexCard = remember(scene.id, scene.studioId, scene.studioName) {
        SexMexCoverCache.isSexMexScene(scene)
    }
    val isPornhubCard = remember(scene.id, scene.studioId, scene.studioName) {
        PornhubCoverCache.isPornhubScene(scene)
    }
    val resolvedHdPornhubCover = remember(
        isPornhubCard,
        pornhubHdCoverState.hdCoversByViewKey,
        scene.id,
        scene.studioUrl,
        scene.sceneUrls
    ) {
        if (isPornhubCard) pornhubHdCoverState.resolveHdCover(scene) else null
    }
    var localCoverFile by remember(scene.id, isSexMexCard, isPornhubCard) {
        mutableStateOf(
            when {
                isSexMexCard -> SexMexCoverCache.getCachedCoverFileInMemory(context, scene.id)
                isPornhubCard -> PornhubCoverCache.getCachedCoverFileInMemory(context, scene.id)
                else -> null
            }
        )
    }
    LaunchedEffect(scene.id, isSexMexCard, isPornhubCard) {
        if (localCoverFile == null && (isSexMexCard || isPornhubCard)) {
            localCoverFile = when {
                isSexMexCard -> SexMexCoverCache.resolveCachedCoverFile(context, scene.id)
                isPornhubCard -> PornhubCoverCache.resolveCachedCoverFile(context, scene.id)
                else -> null
            }
        }
    }

    val scenePrimaryCoverUrl = scene.coverUrl?.trim().orEmpty()
    val primaryCoverUrl = resolvedHdPornhubCover?.takeIf { it.isNotBlank() } ?: scenePrimaryCoverUrl
    val fallbackCoverUrl = remember(primaryCoverUrl, scenePrimaryCoverUrl, scene.fallbackCoverUrl) {
        listOfNotNull(
            scenePrimaryCoverUrl.takeIf { it.isNotEmpty() && it != primaryCoverUrl },
            scene.fallbackCoverUrl?.trim()?.takeIf { it.isNotEmpty() && it != primaryCoverUrl }
        ).firstOrNull().orEmpty()
    }
    var useFallbackCover by remember(scene.id, primaryCoverUrl, fallbackCoverUrl) {
        mutableStateOf(false)
    }
    var useLocalCache by remember(scene.id, primaryCoverUrl) {
        mutableStateOf((isSexMexCard || isPornhubCard) && primaryCoverUrl.isEmpty() && localCoverFile != null)
    }
    var triggeredRefresh by remember(scene.id, isSexMexCard, isPornhubCard, scenePrimaryCoverUrl) {
        mutableStateOf(false)
    }
    var hasCompletedInitialLoad by remember(scene.id) { mutableStateOf(false) }

    val effectiveCoverUrl = if (useFallbackCover && fallbackCoverUrl.isNotEmpty()) {
        fallbackCoverUrl
    } else {
        primaryCoverUrl.ifEmpty { fallbackCoverUrl }
    }
    val effectiveCoverData: Any? = when {
        useLocalCache && localCoverFile != null -> localCoverFile
        effectiveCoverUrl.isNotEmpty() -> effectiveCoverUrl
        (isSexMexCard || isPornhubCard) && localCoverFile != null -> localCoverFile
        else -> null
    }
    val effectiveCoverKey = remember(effectiveCoverData, localCoverFile?.lastModified()) {
        when (effectiveCoverData) {
            is java.io.File -> "hero_file:${effectiveCoverData.absolutePath}:${effectiveCoverData.lastModified()}"
            is String -> "hero_url:$effectiveCoverData"
            else -> ""
        }
    }
    var isImageLoaded by remember(effectiveCoverKey) { mutableStateOf(false) }
    var isImageError by remember(effectiveCoverKey) { mutableStateOf(false) }
    var wasMemoryCacheHit by remember(effectiveCoverKey) { mutableStateOf(false) }

    val effectivePornhubRefresh = onRequestPornhubCoverRefresh ?: pornhubHdCoverState.onRequestHdCover
    LaunchedEffect(scene.id, isSexMexCard, isPornhubCard, primaryCoverUrl, resolvedHdPornhubCover) {
        if (primaryCoverUrl.isEmpty() && !triggeredRefresh) {
            if (isSexMexCard && onRequestSexMexCoverRefresh != null) {
                triggeredRefresh = true
                onRequestSexMexCoverRefresh(scene)
            } else if (isPornhubCard && effectivePornhubRefresh != null) {
                triggeredRefresh = true
                effectivePornhubRefresh(scene)
            }
        } else if (isPornhubCard && resolvedHdPornhubCover == null && effectivePornhubRefresh != null && !triggeredRefresh) {
            delay(120L)
            triggeredRefresh = true
            effectivePornhubRefresh(scene)
        }
    }

    val coverReveal = rememberSceneCoverRevealState(
        isImageLoaded = isImageLoaded,
        isImageError = isImageError,
        wasMemoryCacheHit = wasMemoryCacheHit || hasCompletedInitialLoad,
        label = "hero_cover_reveal"
    )

    val displayTitle = remember(scene.isJavStash, scene.code, scene.title, scene.rawTitle) {
        if (scene.isJavStash) {
            StashDbApiService.extractStrictJavCode(scene)
                ?: StashDbApiService.extractJavCode(scene.code, scene.title)?.takeIf { it.isNotBlank() }
                ?: scene.title
        } else {
            scene.title
        }
    }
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
    val studioKey = remember(rawStudioName) { normalizeStudioConfigKey(rawStudioName) }
    val parentKey = remember(scene.parentStudioName) { normalizeStudioConfigKey(scene.parentStudioName.orEmpty()) }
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
        scene.studioId,
        landscapeLogoState.studioLogosByName,
        studioKey,
        parentKey,
        rawStudioName,
        isParentCustomized
    ) {
        val isPh = rawStudioName.equals("PornHub", ignoreCase = true) ||
            scene.studioId.equals("pornhub", ignoreCase = true)
        val isXh = rawStudioName.equals("xHamster", ignoreCase = true) ||
            scene.studioId.equals("xhamster", ignoreCase = true)
        val platformLogo = when {
            isPh -> PornhubScraper.PORNHUB_LANDSCAPE_LOGO_URL
            isXh -> XhamsterCatalogScraper.XHAMSTER_LOGO_URL
            else -> null
        }
        if (isParentCustomized) {
            landscapeLogoState.studioLogosByName[parentKey]
                ?: StashDbApiService.getCachedStudioLogo(scene.parentStudioName.orEmpty())
                ?: scene.studioLogo?.trim()?.takeIf { it.isNotEmpty() }
                ?: landscapeLogoState.studioLogosByName[studioKey]
                ?: StashDbApiService.getCachedStudioLogo(rawStudioName)
                ?: platformLogo
        } else {
            scene.studioLogo?.trim()?.takeIf { it.isNotEmpty() }
                ?: landscapeLogoState.studioLogosByName[studioKey]
                ?: landscapeLogoState.studioLogosByName[parentKey]
                ?: StashDbApiService.getCachedStudioLogo(rawStudioName)
                ?: platformLogo
        }
    }
    var fetchedStudioLogoUrl by remember(rawStudioName, immediateLogoUrl) { mutableStateOf<String?>(null) }
    LaunchedEffect(rawStudioName, scene.studioId, immediateLogoUrl, isParentCustomized) {
        val isPlatform = rawStudioName.equals("PornHub", ignoreCase = true) ||
            scene.studioId.equals("pornhub", ignoreCase = true) ||
            rawStudioName.equals("xHamster", ignoreCase = true) ||
            scene.studioId.equals("xhamster", ignoreCase = true)
        if (!isPlatform && immediateLogoUrl.isNullOrBlank() && rawStudioName.isNotBlank()) {
            val lookupName = if (isParentCustomized && !scene.parentStudioName.isNullOrBlank()) {
                scene.parentStudioName
            } else {
                rawStudioName
            }
            fetchedStudioLogoUrl = StashDbApiService.resolveStudioLogoFromStashDb(
                studioName = lookupName,
                apiKey = if (scene.isJavStash) landscapeLogoState.javstashApiKey else landscapeLogoState.stashDbApiKey,
                isJavStash = scene.isJavStash
            )
        }
    }

    val effectiveLogoUrl = immediateLogoUrl ?: fetchedStudioLogoUrl
    val fallbackLogoRes = if (effectiveLogoUrl.isNullOrBlank() && rawStudioName.equals("SexMex", ignoreCase = true)) {
        R.drawable.ic_sexmex
    } else {
        null
    }
    val fallbackLabel = rawStudioName.ifBlank { slide.catalogTitle }
    val slideDescription = stringResource(R.string.hero_mode_slide_content_description, displayTitle)

    val themeBg = MaterialTheme.colorScheme.background

    HeroPageWipe(
        pageOffset = pageOffsetProvider,
        curve = wipeCurveProvider,
        blurEnabled = transitionBlurEnabled,
        lowQualityBlur = lowQualityBlur,
        layoutSign = layoutSign,
        modifier = if (isCurrentPage) {
            Modifier
                .semantics { contentDescription = slideDescription }
                .clickable(
                    enabled = !isScrollInProgress,
                    role = Role.Button,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOpenSceneDetails()
                    }
                )
                .testTag("home_hero_slide_${scene.id}")
        } else {
            Modifier
        }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(themeBg)
        )
        if (coverReveal.alpha < 0.99f && effectiveCoverData != null && !isImageError) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = (1f - coverReveal.alpha).coerceIn(0f, 1f) }
                    .background(palette.cardBg)
                    .sharedShimmerBackground(active = true)
            )
        }

        if (effectiveCoverData != null && !isImageError) {
            val targetWidthPx = remember(density) {
                with(density) { 460.dp.roundToPx() }.coerceIn(960, 1440)
            }
            val targetHeightPx = remember(targetWidthPx) {
                (targetWidthPx * 9f / 16f).roundToInt()
            }
            val coverRequest = remember(context, effectiveCoverKey, targetWidthPx, targetHeightPx) {
                ImageRequest.Builder(context)
                    .data(effectiveCoverData)
                    .crossfade(false)
                    .size(targetWidthPx, targetHeightPx)
                    .precision(Precision.INEXACT)
                    .allowHardware(true)
                    .memoryCacheKey(effectiveCoverKey)
                    .diskCacheKey(if (effectiveCoverData is String) effectiveCoverData else effectiveCoverKey)
                    .build()
            }
            AsyncImage(
                model = coverRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                onSuccess = { state ->
                    if (state.result.dataSource == DataSource.MEMORY_CACHE) {
                        wasMemoryCacheHit = true
                    }
                    hasCompletedInitialLoad = true
                    isImageLoaded = true
                    isImageError = false
                    if (effectiveCoverData is String && (isSexMexCard || isPornhubCard)) {
                        val appCtx = context.applicationContext
                        if (isSexMexCard && localCoverFile == null &&
                            SexMexCoverCache.getCachedCoverFileInMemory(appCtx, scene.id) == null
                        ) {
                            GoonyApplication.appScope.launch {
                                SexMexCoverCache.cacheCoverFromUrl(appCtx, scene.id, effectiveCoverData)
                            }
                        } else if (isPornhubCard && resolvedHdPornhubCover != null &&
                            effectiveCoverData == resolvedHdPornhubCover
                        ) {
                            GoonyApplication.appScope.launch {
                                PornhubCoverCache.cacheCoverFromUrl(
                                    context = appCtx,
                                    sceneId = scene.id,
                                    coverUrl = effectiveCoverData,
                                    forceOverwrite = true
                                )
                            }
                        }
                    }
                },
                onError = {
                    if (!useFallbackCover && fallbackCoverUrl.isNotEmpty() && fallbackCoverUrl != effectiveCoverUrl) {
                        useFallbackCover = true
                        isImageLoaded = false
                        isImageError = false
                    } else if ((isSexMexCard || isPornhubCard) && !useLocalCache && localCoverFile != null) {
                        useLocalCache = true
                        isImageLoaded = false
                        isImageError = false
                    } else {
                        isImageLoaded = true
                        isImageError = true
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val d = pageOffsetProvider().coerceIn(-1f, 1f)
                        val transitionScale = 1f + (2f * HERO_PAGE_MEDIA_TRAVEL) * abs(d)
                        alpha = coverReveal.alpha
                        scaleX = coverReveal.scale * transitionScale
                        scaleY = coverReveal.scale * transitionScale
                        translationX = d * size.width * HERO_PAGE_MEDIA_TRAVEL * layoutSign
                        transformOrigin = TransformOrigin.Center
                    }
                    .privacyImageBlur(isBetaTest)
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = appIcon(AppIconRole.IMAGE),
                    contentDescription = null,
                    tint = palette.textSecondary.copy(alpha = 0.35f),
                    modifier = Modifier.size(40.dp)
                )
            }
        }

        // Light, soft bottom gradient mask inside the 16:9 frame; upper 68% stays 100% untouched
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.00f to Color.Transparent,
                            0.68f to Color.Transparent,
                            0.79f to Color.Black.copy(alpha = 0.14f),
                            0.90f to Color.Black.copy(alpha = 0.34f),
                            1.00f to Color.Black.copy(alpha = 0.54f)
                        )
                    )
                )
        )

        // Foreground logo overlay drifts further than the cover and clears by halfway so slides never collide
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .heroPageTextDrift(pageOffsetProvider, layoutSign)
            ) {
                // Bottom-left: Studio logo anchored on the exact same 16.dp margin/baseline regardless of LTR/RTL
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp, end = logoEndClearance, bottom = 16.dp),
                    contentAlignment = Alignment.BottomStart
                ) {
                    HeroStudioLogo(
                        logoUrl = effectiveLogoUrl,
                        fallbackDrawableRes = fallbackLogoRes,
                        fallbackLabel = fallbackLabel,
                        config = logoConfig
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroStudioLogo(
    logoUrl: String?,
    fallbackDrawableRes: Int?,
    fallbackLabel: String,
    config: StudioLogoConfig
) {
    val context = LocalContext.current
    val cleanUrl = logoUrl?.trim().orEmpty()
    val shadowIntensity = config.shadowIntensity.coerceIn(0.42f, 1f)
    val shadowStep = (shadowIntensity * 100f).toInt()
    val scaleFactor = config.scale.coerceIn(0.78f, 1.22f)

    var primaryFailed by remember(cleanUrl) { mutableStateOf(false) }
    var activeFailed by remember(cleanUrl, fallbackDrawableRes) { mutableStateOf(false) }

    val activeModel: Any? = when {
        cleanUrl.isNotEmpty() && !primaryFailed -> cleanUrl
        fallbackDrawableRes != null -> fallbackDrawableRes
        else -> null
    }
    val modelKey = when (activeModel) {
        is String -> activeModel
        is Int -> "res_$activeModel"
        else -> ""
    }

    val logoRequest = remember(context, modelKey, shadowStep) {
        if (activeModel == null) {
            null
        } else {
            ImageRequest.Builder(context)
                .data(activeModel)
                .crossfade(false)
                .size(480, 220)
                .precision(Precision.INEXACT)
                .allowHardware(false)
                .memoryCacheKey("hero_studio_logo_${modelKey}_s$shadowStep")
                .diskCacheKey("studio_logo_$modelKey")
                .transformations(StudioLogoShadowTransformation(shadowIntensity))
                .build()
        }
    }

    val painter = rememberAsyncImagePainter(
        model = logoRequest,
        onError = {
            if (cleanUrl.isNotEmpty() && !primaryFailed) {
                primaryFailed = true
            } else {
                activeFailed = true
            }
        }
    )

    val painterState = painter.state
    if (activeModel != null && !activeFailed && painterState is AsyncImagePainter.State.Success) {
        val intrinsic = painter.intrinsicSize
        val targetMaxHeightDp = (34.dp * scaleFactor).coerceIn(24.dp, 42.dp)
        val targetMaxWidthDp = (172.dp * scaleFactor).coerceIn(132.dp, 208.dp)

        val aspect = remember(intrinsic) {
            val rawW = if (intrinsic.width.isFinite() && intrinsic.width > 0f) intrinsic.width else 240f
            val rawH = if (intrinsic.height.isFinite() && intrinsic.height > 0f) intrinsic.height else 100f
            val unpaddedH = (rawH / (1f + 2f * STUDIO_LOGO_BLEED_HEIGHT_FRACTION)).coerceAtLeast(1f)
            val bleedSrc = unpaddedH * STUDIO_LOGO_BLEED_HEIGHT_FRACTION
            val unpaddedW = (rawW - 2f * bleedSrc).coerceAtLeast(1f)
            (unpaddedW / unpaddedH).coerceIn(0.45f, 5.5f)
        }

        Image(
            painter = painter,
            contentDescription = fallbackLabel.ifBlank { null },
            contentScale = ContentScale.Fit,
            modifier = Modifier.layout { measurable, constraints ->
                val maxH = targetMaxHeightDp.toPx()
                val desiredMaxW = targetMaxWidthDp.toPx()
                val effectiveMaxW = if (constraints.hasBoundedWidth && constraints.maxWidth > 0) {
                    minOf(desiredMaxW, constraints.maxWidth.toFloat())
                } else {
                    desiredMaxW
                }
                var fittedH = maxH
                var fittedW = fittedH * aspect
                if (fittedW > effectiveMaxW) {
                    fittedW = effectiveMaxW
                    fittedH = fittedW / aspect
                }
                val wInt = fittedW.roundToInt().coerceAtLeast(1)
                val hInt = fittedH.roundToInt().coerceAtLeast(1)
                val bleedPx = (hInt * STUDIO_LOGO_BLEED_HEIGHT_FRACTION).roundToInt()
                val totalW = (wInt + bleedPx * 2).coerceAtLeast(1)
                val totalH = (hInt + bleedPx * 2).coerceAtLeast(1)
                val placeable = measurable.measure(Constraints.fixed(totalW, totalH))
                layout(wInt, hInt) {
                    // Cancel the symmetric transparent shadow bleed added by StudioLogoShadowTransformation
                    // so the visible logo bounds align exactly with the container's bottom-left edge.
                    placeable.place(-bleedPx, -bleedPx)
                }
            }
        )
    } else if (fallbackLabel.isNotBlank()) {
        Text(
            text = fallbackLabel.uppercase(),
            color = Color.White,
            fontSize = 15.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.8.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                shadow = Shadow(
                    color = Color.Black.copy(alpha = 0.78f),
                    offset = Offset(0f, 2f),
                    blurRadius = 8f
                )
            ),
            modifier = Modifier
                .widthIn(max = 210.dp)
                .heightIn(min = 20.dp)
        )
    }
}

@Composable
private fun HeroPageIndicators(
    count: Int,
    activeIndex: Int,
    modifier: Modifier = Modifier
) {
    val visibleRange = remember(count, activeIndex) {
        if (count <= HERO_MAX_VISIBLE_DOTS) {
            0 until count
        } else {
            val half = HERO_MAX_VISIBLE_DOTS / 2
            val maxStart = count - HERO_MAX_VISIBLE_DOTS
            val start = (activeIndex - half).coerceIn(0, maxStart)
            start until (start + HERO_MAX_VISIBLE_DOTS)
        }
    }
    val indicatorDesc = stringResource(
        R.string.hero_mode_page_indicator_description,
        activeIndex + 1,
        count
    )

    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.28f))
            .padding(horizontal = 7.dp, vertical = 3.dp)
            .semantics(mergeDescendants = true) { contentDescription = indicatorDesc }
            .testTag("home_hero_indicators"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (index in visibleRange) {
            key(index) {
                val isSelected = index == activeIndex
                val isEdgeOverflow = count > HERO_MAX_VISIBLE_DOTS &&
                    ((index == visibleRange.first && visibleRange.first > 0) ||
                        (index == visibleRange.last && visibleRange.last < count - 1))
                val targetWidth = when {
                    isSelected -> 16.dp
                    isEdgeOverflow -> 4.dp
                    else -> 5.dp
                }
                val targetHeight = if (isEdgeOverflow) 4.dp else 5.dp
                val animatedWidth by animateDpAsState(
                    targetValue = targetWidth,
                    animationSpec = AppMotion.DefaultDpSpec,
                    label = "hero_dot_width_$index"
                )
                Box(
                    modifier = Modifier
                        .size(width = animatedWidth, height = targetHeight)
                        .clip(CircleShape)
                        .background(
                            if (isSelected) Color.White else Color.White.copy(alpha = if (isEdgeOverflow) 0.35f else 0.52f)
                        )
                )
            }
        }
    }
}
