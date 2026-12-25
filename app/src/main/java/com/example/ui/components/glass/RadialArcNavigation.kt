package com.example.ui.components.glass

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.ScreenState
import com.example.ui.components.SafeScreenBackHandler
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalFloridColors
import com.example.ui.theme.LocalVaultPalette
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.launch

@Immutable
data class RadialNavDestination(
    val id: String,
    val label: String,
    val targetScreen: ScreenState,
    val iconRole: AppIconRole? = null,
    @param:DrawableRes val drawableRes: Int? = null,
    val badgeCount: Int = 0,
    val badgeIsError: Boolean = false,
    val showDot: Boolean = false
)

/**
 * Inner fixed arc: the 4 most frequently used screens.
 */
fun buildRadialPrimaryDestinations(): List<RadialNavDestination> = listOf(
    RadialNavDestination(
        id = "home",
        label = "Home",
        targetScreen = ScreenState.Home,
        iconRole = AppIconRole.HOME
    ),
    RadialNavDestination(
        id = "actor_studio",
        label = "Directory",
        targetScreen = ScreenState.ActorStudio,
        iconRole = AppIconRole.DIRECTORY
    ),
    RadialNavDestination(
        id = "saved",
        label = "Saved",
        targetScreen = ScreenState.Saved,
        iconRole = AppIconRole.BOOKMARK
    ),
    RadialNavDestination(
        id = "settings",
        label = "Settings",
        targetScreen = ScreenState.Settings,
        iconRole = AppIconRole.SETTINGS
    )
)

/**
 * Outer scrollable arc: all remaining app screens.
 * Note: Kanime History and Kanime Saved intentionally remain in Kanime's original header.
 */
fun buildRadialSecondaryDestinations(
    unreadNotificationsCount: Int,
    activeDownloadsCount: Int,
    isInstagramLoggedIn: Boolean
): List<RadialNavDestination> = listOf(
    RadialNavDestination(
        id = "onlyhaven",
        label = "Onlyhaven",
        targetScreen = ScreenState.Onlyhaven,
        iconRole = AppIconRole.ONLYHAVEN
    ),
    RadialNavDestination(
        id = "kanime",
        label = "Kanime",
        targetScreen = ScreenState.Kanime,
        iconRole = AppIconRole.FIRE
    ),
    RadialNavDestination(
        id = "notifications",
        label = "Alerts",
        targetScreen = ScreenState.Notifications,
        iconRole = AppIconRole.NOTIFICATION,
        badgeCount = unreadNotificationsCount,
        badgeIsError = true
    ),
    RadialNavDestination(
        id = "downloads",
        label = "Downloads",
        targetScreen = ScreenState.Downloads,
        iconRole = AppIconRole.DOWNLOAD,
        badgeCount = activeDownloadsCount
    ),
    RadialNavDestination(
        id = "history",
        label = "History",
        targetScreen = ScreenState.History,
        iconRole = AppIconRole.HISTORY
    ),
    RadialNavDestination(
        id = "instagram",
        label = "Instagram",
        targetScreen = ScreenState.Instagram,
        drawableRes = R.drawable.ic_instagram,
        showDot = isInstagramLoggedIn
    ),
    RadialNavDestination(
        id = "pawchive",
        label = "Pawchive",
        targetScreen = ScreenState.Pawchive,
        iconRole = AppIconRole.PAW
    ),
    RadialNavDestination(
        id = "onlyhaven_saved",
        label = "OH Saved",
        targetScreen = ScreenState.OnlyhavenSavedCreators,
        iconRole = AppIconRole.BOOKMARK
    ),
    RadialNavDestination(
        id = "ekentai",
        label = "E-Kentai",
        targetScreen = ScreenState.EKentai,
        iconRole = AppIconRole.EKENTAI
    ),
    RadialNavDestination(
        id = "manhwa",
        label = "Manhwa",
        targetScreen = ScreenState.Manhwa,
        iconRole = AppIconRole.BOOK_OPEN
    )
)

private const val TriggerSizeDp = 56f
private const val TriggerStartPaddingDp = 16f
private const val TriggerBottomPaddingDp = 14f
private const val InnerItemCircleSizeDp = 44f
private const val OuterItemCircleSizeDp = 48f
private const val InnerArcBandWidthDp = 76f
private const val OuterArcBandWidthDp = 86f
private const val ArcStartAngleDeg = -86f
private const val ArcEndAngleDeg = -4f
private const val VisibleArcSpanDeg = ArcEndAngleDeg - ArcStartAngleDeg // 82 deg

/**
 * Bottom-left floating 3-line circular button that expands with a spring transition
 * into two concentric quarter-circle arcs:
 * - Inner small fixed arc: the 4 most-used screens (Home, Directory, Saved, Settings).
 * - Outer larger scrollable arc: all remaining screens.
 */
@Composable
fun RadialArcNavigation(
    selectedTabId: String,
    currentScreen: ScreenState,
    unreadNotificationsCount: Int,
    activeDownloadsCount: Int,
    isInstagramLoggedIn: Boolean,
    onNavigate: (ScreenState) -> Unit,
    onReselectTab: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalVaultPalette.current
    val florid = LocalFloridColors.current
    val colorScheme = MaterialTheme.colorScheme
    val accent = LocalAccentColor.current
    val isLight = !florid.isDark
    val pureBlack = !isLight && palette.bg == Color.Black
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val primaryDestinations = remember { buildRadialPrimaryDestinations() }
    val secondaryDestinations = remember(
        unreadNotificationsCount,
        activeDownloadsCount,
        isInstagramLoggedIn
    ) {
        buildRadialSecondaryDestinations(
            unreadNotificationsCount = unreadNotificationsCount,
            activeDownloadsCount = activeDownloadsCount,
            isInstagramLoggedIn = isInstagramLoggedIn
        )
    }

    var isExpanded by remember { mutableStateOf(false) }
    val expandProgress = remember { Animatable(0f) }
    val scrollOffsetDeg = remember { Animatable(0f) }
    var lastHapticSlot by remember { mutableIntStateOf(0) }
    var angularVelocityDegPerSec by remember { mutableFloatStateOf(0f) }
    var lastDragTimeNanos by remember { mutableStateOf(0L) }

    val openCd = stringResource(R.string.radial_nav_open_cd)
    val closeCd = stringResource(R.string.radial_nav_close_cd)

    val currentOnNavigate by rememberUpdatedState(onNavigate)
    val currentOnReselect by rememberUpdatedState(onReselectTab)

    LaunchedEffect(isExpanded) {
        if (isExpanded) {
            expandProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.78f,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
        } else {
            expandProgress.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 0.92f,
                    stiffness = Spring.StiffnessMedium
                )
            )
        }
    }

    SafeScreenBackHandler(enabled = isExpanded) {
        isExpanded = false
    }

    val surfaceBase = when {
        pureBlack -> Color(0xFF141418).copy(alpha = 0.92f)
        isLight -> colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)
        else -> colorScheme.surfaceContainer.copy(alpha = 0.93f)
    }
    val triggerBg = when {
        pureBlack -> Color(0xFF18181D).copy(alpha = 0.96f)
        else -> colorScheme.surfaceContainerHigh
    }
    val softRibbonShadowColor = Color.Black.copy(alpha = if (isLight) 0.14f else 0.44f)
    val totalBadgeCount = unreadNotificationsCount + activeDownloadsCount

    // Always anchor on the bottom-left corner regardless of RTL/LTR locale.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
        ) {
            val progress = expandProgress.value
            val showOverlay = isExpanded || progress > 0.01f

            // Dim scrim that dismisses the arcs on tap
            if (showOverlay) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = (0.36f * progress).coerceIn(0f, 0.36f)))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { isExpanded = false }
                        )
                        .testTag("radial_nav_scrim")
                )
            }

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val maxW = maxWidth
                val maxH = maxHeight
                val maxAvailableW = maxW - (TriggerStartPaddingDp + TriggerSizeDp / 2f + 46f).dp
                val maxAvailableH = maxH - (TriggerBottomPaddingDp + TriggerSizeDp / 2f + 76f).dp
                val outerArcRadiusDp = minOf(maxAvailableW, maxAvailableH, 244.dp).coerceAtLeast(196.dp)
                val innerArcRadiusDp = (outerArcRadiusDp * 0.56f).coerceIn(108.dp, 138.dp)

                val triggerRadiusPx = with(density) { (TriggerSizeDp / 2f).dp.toPx() }
                val anchorXPx = with(density) { TriggerStartPaddingDp.dp.toPx() } + triggerRadiusPx
                val outerArcRadiusPx = with(density) { outerArcRadiusDp.toPx() }
                val innerArcRadiusPx = with(density) { innerArcRadiusDp.toPx() }
                val innerBandWidthPx = with(density) { InnerArcBandWidthDp.dp.toPx() }
                val outerBandWidthPx = with(density) { OuterArcBandWidthDp.dp.toPx() }
                val dragThresholdRadiusPx = (innerArcRadiusPx + outerArcRadiusPx) * 0.5f

                // Dynamic angular spacing prevents overlap on narrow screens
                val minOuterChordPx = with(density) { 68.dp.toPx() }
                val outerAngleStepDeg = remember(outerArcRadiusPx, minOuterChordPx) {
                    Math.toDegrees((minOuterChordPx / outerArcRadiusPx).toDouble()).toFloat()
                        .coerceIn(20.5f, 27f)
                }
                val maxScrollDeg = remember(secondaryDestinations.size, outerAngleStepDeg) {
                    ((secondaryDestinations.size - 1) * outerAngleStepDeg - VisibleArcSpanDeg).coerceAtLeast(0f)
                }

                // Evenly space the 4 inner primary buttons along the full arc span
                val innerAngleStepDeg = remember(primaryDestinations.size) {
                    if (primaryDestinations.size > 1) {
                        VisibleArcSpanDeg / (primaryDestinations.size - 1)
                    } else {
                        0f
                    }
                }

                var containerHeightPx by remember { mutableFloatStateOf(0f) }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { containerHeightPx = it.height.toFloat() }
                        .then(
                            if (isExpanded) {
                                Modifier.pointerInput(
                                    maxScrollDeg,
                                    outerAngleStepDeg,
                                    anchorXPx,
                                    containerHeightPx,
                                    dragThresholdRadiusPx
                                ) {
                                    detectDragGestures(
                                        onDragStart = {
                                            angularVelocityDegPerSec = 0f
                                            lastDragTimeNanos = System.nanoTime()
                                            scope.launch { scrollOffsetDeg.stop() }
                                        },
                                        onDrag = { change, dragAmount ->
                                            val anchorYPx = containerHeightPx -
                                                with(density) { TriggerBottomPaddingDp.dp.toPx() } -
                                                triggerRadiusPx
                                            val curr = change.position
                                            val prev = curr - dragAmount
                                            val distFromAnchor = hypot(
                                                (curr.x - anchorXPx).toDouble(),
                                                (curr.y - anchorYPx).toDouble()
                                            ).toFloat()

                                            // Rotate when dragging on/near the outer scrollable arc
                                            if (distFromAnchor > dragThresholdRadiusPx) {
                                                change.consume()
                                                val prevAngle = atan2(prev.y - anchorYPx, prev.x - anchorXPx)
                                                val currAngle = atan2(curr.y - anchorYPx, curr.x - anchorXPx)
                                                var deltaDeg = Math.toDegrees((currAngle - prevAngle).toDouble()).toFloat()
                                                if (deltaDeg > 180f) deltaDeg -= 360f
                                                if (deltaDeg < -180f) deltaDeg += 360f

                                                val nowNanos = System.nanoTime()
                                                val dtSec = ((nowNanos - lastDragTimeNanos) / 1_000_000_000f)
                                                    .coerceIn(0.004f, 0.1f)
                                                lastDragTimeNanos = nowNanos

                                                // Dragging counter-clockwise pulls higher-index items into view
                                                val scrollDelta = -deltaDeg
                                                val rawNext = scrollOffsetDeg.value + scrollDelta
                                                val dampedNext = when {
                                                    rawNext < 0f -> rawNext * 0.35f
                                                    rawNext > maxScrollDeg -> maxScrollDeg + (rawNext - maxScrollDeg) * 0.35f
                                                    else -> rawNext
                                                }
                                                val clampedSoft = dampedNext.coerceIn(-18f, maxScrollDeg + 18f)
                                                val instVel = scrollDelta / dtSec
                                                angularVelocityDegPerSec =
                                                    angularVelocityDegPerSec * 0.6f + instVel * 0.4f

                                                scope.launch { scrollOffsetDeg.snapTo(clampedSoft) }

                                                val slot = ((scrollOffsetDeg.value + outerAngleStepDeg * 0.5f) / outerAngleStepDeg)
                                                    .toInt()
                                                    .coerceIn(0, secondaryDestinations.lastIndex)
                                                if (slot != lastHapticSlot) {
                                                    lastHapticSlot = slot
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                }
                                            }
                                        },
                                        onDragEnd = {
                                            val vel = angularVelocityDegPerSec.coerceIn(-650f, 650f)
                                            scope.launch {
                                                val curr = scrollOffsetDeg.value
                                                if (curr < 0f || curr > maxScrollDeg) {
                                                    scrollOffsetDeg.animateTo(
                                                        targetValue = curr.coerceIn(0f, maxScrollDeg),
                                                        animationSpec = spring(
                                                            dampingRatio = 0.78f,
                                                            stiffness = Spring.StiffnessMedium
                                                        )
                                                    )
                                                } else if (abs(vel) > 30f) {
                                                    val decay = exponentialDecay<Float>(frictionMultiplier = 2.1f)
                                                    val projected = decay.calculateTargetValue(curr, vel)
                                                    val clampedTarget = projected.coerceIn(0f, maxScrollDeg)
                                                    scrollOffsetDeg.animateTo(
                                                        targetValue = clampedTarget,
                                                        initialVelocity = vel,
                                                        animationSpec = spring(
                                                            dampingRatio = 0.88f,
                                                            stiffness = Spring.StiffnessMediumLow
                                                        )
                                                    )
                                                }
                                            }
                                        },
                                        onDragCancel = {
                                            scope.launch {
                                                scrollOffsetDeg.animateTo(
                                                    targetValue = scrollOffsetDeg.value.coerceIn(0f, maxScrollDeg),
                                                    animationSpec = spring(
                                                        dampingRatio = 0.82f,
                                                        stiffness = Spring.StiffnessMedium
                                                    )
                                                )
                                            }
                                        }
                                    )
                                }
                            } else {
                                Modifier
                            }
                        )
                ) {
                    val anchorYPx = (containerHeightPx -
                        with(density) { TriggerBottomPaddingDp.dp.toPx() } -
                        triggerRadiusPx).coerceAtLeast(0f)

                    if (showOverlay && containerHeightPx > 0f) {
                        val innerProgress = (progress * 1.12f).coerceIn(0f, 1f)
                        val outerProgress = ((progress - 0.08f) / 0.92f).coerceIn(0f, 1f)
                        val animatedInnerRadiusPx = triggerRadiusPx + (innerArcRadiusPx - triggerRadiusPx) * innerProgress
                        val animatedOuterRadiusPx = triggerRadiusPx + (outerArcRadiusPx - triggerRadiusPx) * outerProgress
                        val animatedInnerBandPx = (TriggerSizeDp * density.density * 0.35f) +
                            (innerBandWidthPx - TriggerSizeDp * density.density * 0.35f) * innerProgress
                        val animatedOuterBandPx = (TriggerSizeDp * density.density * 0.35f) +
                            (outerBandWidthPx - TriggerSizeDp * density.density * 0.35f) * outerProgress

                        val scrollFrac = if (maxScrollDeg > 0f) {
                            (scrollOffsetDeg.value / maxScrollDeg).coerceIn(0f, 1f)
                        } else {
                            0f
                        }

                        // Dual concentric translucent frosted arcs with soft shadows (no hard borders)
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = (progress * 1.15f).coerceIn(0f, 1f)
                                }
                        ) {
                            val center = Offset(anchorXPx, anchorYPx)
                            val sweepStart = ArcStartAngleDeg - 4f

                            // 1) Outer larger arc ribbon
                            val outerSweep = (VisibleArcSpanDeg + 8f) * outerProgress
                            val outerTopLeft = Offset(
                                center.x - animatedOuterRadiusPx,
                                center.y - animatedOuterRadiusPx
                            )
                            val outerSize = Size(animatedOuterRadiusPx * 2f, animatedOuterRadiusPx * 2f)

                            if (outerSweep > 1f) {
                                // Layered soft diffused shadow
                                drawArc(
                                    color = softRibbonShadowColor.copy(alpha = softRibbonShadowColor.alpha * 0.45f),
                                    startAngle = sweepStart,
                                    sweepAngle = outerSweep,
                                    useCenter = false,
                                    topLeft = Offset(outerTopLeft.x, outerTopLeft.y + 8f),
                                    size = outerSize,
                                    style = Stroke(width = animatedOuterBandPx + 14f, cap = StrokeCap.Round)
                                )
                                drawArc(
                                    color = softRibbonShadowColor.copy(alpha = softRibbonShadowColor.alpha * 0.85f),
                                    startAngle = sweepStart,
                                    sweepAngle = outerSweep,
                                    useCenter = false,
                                    topLeft = Offset(outerTopLeft.x, outerTopLeft.y + 5f),
                                    size = outerSize,
                                    style = Stroke(width = animatedOuterBandPx + 4f, cap = StrokeCap.Round)
                                )
                                drawArc(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            surfaceBase.copy(alpha = surfaceBase.alpha * 0.96f),
                                            surfaceBase
                                        ),
                                        center = center,
                                        radius = animatedOuterRadiusPx + animatedOuterBandPx
                                    ),
                                    startAngle = sweepStart,
                                    sweepAngle = outerSweep,
                                    useCenter = false,
                                    topLeft = outerTopLeft,
                                    size = outerSize,
                                    style = Stroke(width = animatedOuterBandPx, cap = StrokeCap.Round)
                                )
                            }

                            // Curved scroll-progress track & thumb nestled neatly along the inner rim of the outer arc
                            if (maxScrollDeg > 0f && outerProgress > 0.35f) {
                                val rimRadius = (animatedOuterRadiusPx - animatedOuterBandPx * 0.5f - 9f * density.density)
                                    .coerceAtLeast(animatedInnerRadiusPx + animatedInnerBandPx * 0.5f + 6f * density.density)
                                val rimTopLeft = Offset(center.x - rimRadius, center.y - rimRadius)
                                val rimSize = Size(rimRadius * 2f, rimRadius * 2f)
                                val trackStart = ArcStartAngleDeg + 14f
                                val trackSweep = VisibleArcSpanDeg - 28f
                                val totalSpan = (secondaryDestinations.size - 1) * outerAngleStepDeg
                                val thumbSweep = (trackSweep * (VisibleArcSpanDeg / totalSpan))
                                    .coerceIn(14f, trackSweep * 0.65f)
                                val thumbStart = trackStart + (trackSweep - thumbSweep) * scrollFrac
                                val indicatorAlpha = ((outerProgress - 0.35f) / 0.65f).coerceIn(0f, 1f)

                                drawArc(
                                    color = colorScheme.onSurface.copy(alpha = 0.16f * indicatorAlpha),
                                    startAngle = trackStart,
                                    sweepAngle = trackSweep,
                                    useCenter = false,
                                    topLeft = rimTopLeft,
                                    size = rimSize,
                                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                                )
                                drawArc(
                                    color = accent.copy(alpha = 0.92f * indicatorAlpha),
                                    startAngle = thumbStart,
                                    sweepAngle = thumbSweep,
                                    useCenter = false,
                                    topLeft = rimTopLeft,
                                    size = rimSize,
                                    style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                                )
                            }

                            // 2) Inner smaller arc ribbon (4 most-used screens)
                            val innerSweep = (VisibleArcSpanDeg + 8f) * innerProgress
                            val innerTopLeft = Offset(
                                center.x - animatedInnerRadiusPx,
                                center.y - animatedInnerRadiusPx
                            )
                            val innerSize = Size(animatedInnerRadiusPx * 2f, animatedInnerRadiusPx * 2f)

                            if (innerSweep > 1f) {
                                drawArc(
                                    color = softRibbonShadowColor.copy(alpha = softRibbonShadowColor.alpha * 0.4f),
                                    startAngle = sweepStart,
                                    sweepAngle = innerSweep,
                                    useCenter = false,
                                    topLeft = Offset(innerTopLeft.x, innerTopLeft.y + 7f),
                                    size = innerSize,
                                    style = Stroke(width = animatedInnerBandPx + 12f, cap = StrokeCap.Round)
                                )
                                drawArc(
                                    color = softRibbonShadowColor.copy(alpha = softRibbonShadowColor.alpha * 0.78f),
                                    startAngle = sweepStart,
                                    sweepAngle = innerSweep,
                                    useCenter = false,
                                    topLeft = Offset(innerTopLeft.x, innerTopLeft.y + 4f),
                                    size = innerSize,
                                    style = Stroke(width = animatedInnerBandPx + 3f, cap = StrokeCap.Round)
                                )
                                drawArc(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            surfaceBase.copy(alpha = surfaceBase.alpha * 0.98f),
                                            surfaceBase
                                        ),
                                        center = center,
                                        radius = animatedInnerRadiusPx + animatedInnerBandPx
                                    ),
                                    startAngle = sweepStart,
                                    sweepAngle = innerSweep,
                                    useCenter = false,
                                    topLeft = innerTopLeft,
                                    size = innerSize,
                                    style = Stroke(width = animatedInnerBandPx, cap = StrokeCap.Round)
                                )
                            }
                        }

                        // Inner arc buttons: 4 most-used screens (fixed, always visible)
                        val innerSlotHalfW = with(density) { 29.dp.toPx() }
                        val innerCircleHalf = with(density) { (InnerItemCircleSizeDp / 2f).dp.toPx() }
                        primaryDestinations.forEachIndexed { index, item ->
                            val angleDeg = ArcStartAngleDeg + (index * innerAngleStepDeg)
                            val rad = angleDeg * (PI / 180.0)
                            val itemCenterX = anchorXPx + (cos(rad) * animatedInnerRadiusPx).toFloat()
                            val itemCenterY = anchorYPx + (sin(rad) * animatedInnerRadiusPx).toFloat()

                            val isSelected = currentScreen == item.targetScreen ||
                                (item.id != "saved" && item.id.equals(selectedTabId, ignoreCase = true) && currentScreen.routePolicy.layer != com.example.ui.RouteLayer.SECONDARY)

                            val scale = 0.4f + 0.6f * innerProgress
                            RadialArcItemButton(
                                item = item,
                                isSelected = isSelected,
                                accent = accent,
                                isLight = isLight,
                                circleSize = InnerItemCircleSizeDp.dp,
                                slotWidth = 58.dp,
                                iconSize = 20.dp,
                                labelFontSize = 8.8.sp,
                                onClick = {
                                    if (innerProgress < 0.3f) return@RadialArcItemButton
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    isExpanded = false
                                    val coreTabIds = setOf("home", "actor_studio", "onlyhaven", "kanime", "settings")
                                    if (isSelected && item.id in coreTabIds && item.targetScreen == currentScreen) {
                                        currentOnReselect(item.id)
                                    } else {
                                        currentOnNavigate(item.targetScreen)
                                    }
                                },
                                modifier = Modifier
                                    .offset {
                                        IntOffset(
                                            x = (itemCenterX - innerSlotHalfW).roundToInt(),
                                            y = (itemCenterY - innerCircleHalf).roundToInt()
                                        )
                                    }
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                        alpha = innerProgress
                                    }
                            )
                        }

                        // Outer scrollable arc buttons: all remaining screens
                        val outerSlotHalfW = with(density) { 34.dp.toPx() }
                        val outerCircleHalf = with(density) { (OuterItemCircleSizeDp / 2f).dp.toPx() }
                        secondaryDestinations.forEachIndexed { index, item ->
                            val angleDeg = ArcStartAngleDeg + (index * outerAngleStepDeg) - scrollOffsetDeg.value
                            val minVis = ArcStartAngleDeg - 18f
                            val maxVis = ArcEndAngleDeg + 18f
                            if (angleDeg in minVis..maxVis) {
                                val edgeFadeLeft = ((angleDeg - minVis) / 16f).coerceIn(0f, 1f)
                                val edgeFadeRight = ((maxVis - angleDeg) / 16f).coerceIn(0f, 1f)
                                val edgeFactor = minOf(edgeFadeLeft, edgeFadeRight)

                                val rad = angleDeg * (PI / 180.0)
                                val itemCenterX = anchorXPx + (cos(rad) * animatedOuterRadiusPx).toFloat()
                                val itemCenterY = anchorYPx + (sin(rad) * animatedOuterRadiusPx).toFloat()

                                val isSelected = currentScreen == item.targetScreen ||
                                    (item.id in setOf("onlyhaven", "kanime") && item.id.equals(selectedTabId, ignoreCase = true) && currentScreen.routePolicy.layer != com.example.ui.RouteLayer.SECONDARY)

                                val scale = (0.4f + 0.6f * outerProgress) * (0.65f + 0.35f * edgeFactor)
                                val itemAlpha = (outerProgress * edgeFactor).coerceIn(0f, 1f)

                                RadialArcItemButton(
                                    item = item,
                                    isSelected = isSelected,
                                    accent = accent,
                                    isLight = isLight,
                                    circleSize = OuterItemCircleSizeDp.dp,
                                    slotWidth = 68.dp,
                                    iconSize = 21.5.dp,
                                    labelFontSize = 9.5.sp,
                                    onClick = {
                                        if (itemAlpha < 0.3f) return@RadialArcItemButton
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        isExpanded = false
                                        val coreTabIds = setOf("home", "actor_studio", "onlyhaven", "kanime", "settings")
                                        if (isSelected && item.id in coreTabIds && item.targetScreen == currentScreen) {
                                            currentOnReselect(item.id)
                                        } else {
                                            currentOnNavigate(item.targetScreen)
                                        }
                                    },
                                    modifier = Modifier
                                        .offset {
                                            IntOffset(
                                                x = (itemCenterX - outerSlotHalfW).roundToInt(),
                                                y = (itemCenterY - outerCircleHalf).roundToInt()
                                            )
                                        }
                                        .graphicsLayer {
                                            scaleX = scale
                                            scaleY = scale
                                            alpha = itemAlpha
                                        }
                                )
                            }
                        }
                    }

                    // Bottom-left circular trigger button with soft shadow (no border) and 3-line -> X morph
                    val triggerHaloColor = if (isExpanded) {
                        accent.copy(alpha = if (isLight) 0.34f else 0.42f)
                    } else {
                        Color.Black.copy(alpha = if (isLight) 0.16f else 0.50f)
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = TriggerStartPaddingDp.dp, bottom = TriggerBottomPaddingDp.dp)
                            .size(TriggerSizeDp.dp)
                            .drawBehind {
                                val r = size.minDimension / 2f
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(triggerHaloColor, Color.Transparent),
                                        center = Offset(center.x, center.y + 4.dp.toPx()),
                                        radius = r * 1.48f
                                    ),
                                    radius = r * 1.48f,
                                    center = Offset(center.x, center.y + 4.dp.toPx())
                                )
                            }
                            .shadow(
                                elevation = 10.dp,
                                shape = CircleShape,
                                ambientColor = triggerHaloColor,
                                spotColor = triggerHaloColor
                            )
                            .clip(CircleShape)
                            .background(if (isExpanded) accent else triggerBg)
                            .clickable(
                                role = Role.Button,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = ripple(bounded = true, radius = 28.dp),
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    isExpanded = !isExpanded
                                }
                            )
                            .semantics {
                                contentDescription = if (isExpanded) closeCd else openCd
                            }
                            .testTag("radial_nav_trigger_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        val iconTint = if (isExpanded) {
                            colorScheme.onPrimary
                        } else {
                            colorScheme.onSurface
                        }

                        // Morphing 3-line hamburger icon -> X
                        Canvas(modifier = Modifier.size(22.dp)) {
                            val w = size.width
                            val h = size.height
                            val stroke = 2.4.dp.toPx()
                            val gap = 6.2.dp.toPx()
                            val centerY = h / 2f
                            val leftX = w * 0.08f
                            val rightX = w * 0.92f
                            val p = progress.coerceIn(0f, 1f)

                            val topYLeft = (centerY - gap) + gap * p - (w * 0.32f) * p
                            val topYRight = (centerY - gap) + gap * p + (w * 0.32f) * p
                            val topXInset = (w * 0.08f) * p
                            drawLine(
                                color = iconTint,
                                start = Offset(leftX + topXInset, topYLeft),
                                end = Offset(rightX - topXInset, topYRight),
                                strokeWidth = stroke,
                                cap = StrokeCap.Round
                            )

                            val midAlpha = (1f - p * 1.8f).coerceIn(0f, 1f)
                            if (midAlpha > 0.01f) {
                                val midHalf = ((rightX - leftX) * 0.44f) * (1f - p * 0.65f)
                                drawLine(
                                    color = iconTint.copy(alpha = midAlpha),
                                    start = Offset(w / 2f - midHalf, centerY),
                                    end = Offset(w / 2f + midHalf, centerY),
                                    strokeWidth = stroke,
                                    cap = StrokeCap.Round
                                )
                            }

                            val botYLeft = (centerY + gap) - gap * p + (w * 0.32f) * p
                            val botYRight = (centerY + gap) - gap * p - (w * 0.32f) * p
                            drawLine(
                                color = iconTint,
                                start = Offset(leftX + topXInset, botYLeft),
                                end = Offset(rightX - topXInset, botYRight),
                                strokeWidth = stroke,
                                cap = StrokeCap.Round
                            )
                        }

                        // Compact alert dot on collapsed circle when notifications/downloads are active
                        if (!isExpanded && totalBadgeCount > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 10.dp, end = 10.dp)
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(triggerBg)
                                    .padding(1.5.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (unreadNotificationsCount > 0) colorScheme.error else accent
                                    )
                                    .testTag("radial_nav_trigger_badge")
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RadialArcItemButton(
    item: RadialNavDestination,
    isSelected: Boolean,
    accent: Color,
    isLight: Boolean,
    circleSize: Dp,
    slotWidth: Dp,
    iconSize: Dp,
    labelFontSize: androidx.compose.ui.unit.TextUnit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val circleBg = if (isSelected) {
        accent
    } else if (isLight) {
        colorScheme.surface
    } else {
        colorScheme.surfaceContainerHighest
    }
    val iconTint = if (isSelected) {
        colorScheme.onPrimary
    } else {
        colorScheme.onSurface
    }
    val softShadowColor = when {
        isSelected -> accent.copy(alpha = if (isLight) 0.40f else 0.48f)
        isLight -> Color.Black.copy(alpha = 0.16f)
        else -> Color.Black.copy(alpha = 0.48f)
    }
    val badgeBg = if (item.badgeIsError) colorScheme.error else accent
    val badgeFg = if (item.badgeIsError) colorScheme.onError else colorScheme.onPrimary

    Column(
        modifier = modifier
            .widthIn(min = slotWidth, max = slotWidth)
            .clickable(
                role = Role.Button,
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = false, radius = circleSize * 0.65f),
                onClick = onClick
            )
            .testTag("radial_nav_item_${item.id}"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier.size(circleSize),
            contentAlignment = Alignment.Center
        ) {
            // Borderless circle with diffused soft ambient shadow
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val r = size.minDimension / 2f
                        val shadowCenter = Offset(center.x, center.y + 3.5.dp.toPx())
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(softShadowColor, Color.Transparent),
                                center = shadowCenter,
                                radius = r * 1.46f
                            ),
                            radius = r * 1.46f,
                            center = shadowCenter
                        )
                    }
                    .shadow(
                        elevation = if (isSelected) 10.dp else 7.dp,
                        shape = CircleShape,
                        ambientColor = softShadowColor,
                        spotColor = softShadowColor
                    )
                    .clip(CircleShape)
                    .background(circleBg),
                contentAlignment = Alignment.Center
            ) {
                when {
                    item.drawableRes != null -> {
                        Icon(
                            painter = painterResource(id = item.drawableRes),
                            contentDescription = item.label,
                            tint = iconTint,
                            modifier = Modifier.size(iconSize)
                        )
                    }
                    item.iconRole != null -> {
                        Icon(
                            imageVector = appIcon(item.iconRole, isActive = isSelected || item.badgeCount > 0),
                            contentDescription = item.label,
                            tint = iconTint,
                            modifier = Modifier.size(iconSize)
                        )
                    }
                }
            }

            // Count badge for Alerts / Downloads (no hard border)
            if (item.badgeCount > 0) {
                val badgeText = if (item.badgeCount > 99) "99+" else item.badgeCount.toString()
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 3.dp, y = (-2).dp)
                        .shadow(4.dp, CircleShape)
                        .clip(CircleShape)
                        .background(badgeBg)
                        .padding(horizontal = 4.5.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = badgeText,
                        color = badgeFg,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 11.sp,
                        maxLines = 1
                    )
                }
            } else if (item.showDot) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-1).dp, y = 2.dp)
                        .size(8.dp)
                        .shadow(3.dp, CircleShape)
                        .clip(CircleShape)
                        .background(accent)
                )
            }
        }

        Spacer(modifier = Modifier.height(3.dp))

        Text(
            text = item.label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = labelFontSize,
                lineHeight = 11.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
            ),
            color = if (isSelected) accent else colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}
