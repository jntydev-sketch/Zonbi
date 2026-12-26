package com.example.ui.components.glass

import android.graphics.BlurMaskFilter
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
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
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.RouteLayer
import com.example.ui.ScreenState
import com.example.ui.components.SafeScreenBackHandler
import com.example.ui.screens.LocalHazeState
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalFloridColors
import com.example.ui.theme.LocalVaultPalette
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeChild
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Immutable
data class RadialNavDestination(
    val id: String,
    @param:StringRes val labelRes: Int,
    val targetScreen: ScreenState,
    val iconRole: AppIconRole? = null,
    @param:DrawableRes val drawableRes: Int? = null,
    val badgeCount: Int = 0,
    val badgeIsError: Boolean = false,
    val showDot: Boolean = false
)

/**
 * Inner fixed arc: the 4 most frequently used screens (Home, Directory, Downloads, Settings).
 */
fun buildRadialPrimaryDestinations(
    activeDownloadsCount: Int = 0
): List<RadialNavDestination> = listOf(
    RadialNavDestination(
        id = "home",
        labelRes = R.string.nav_home,
        targetScreen = ScreenState.Home,
        iconRole = AppIconRole.HOME
    ),
    RadialNavDestination(
        id = "actor_studio",
        labelRes = R.string.nav_directory,
        targetScreen = ScreenState.ActorStudio,
        iconRole = AppIconRole.DIRECTORY
    ),
    RadialNavDestination(
        id = "downloads",
        labelRes = R.string.nav_downloads,
        targetScreen = ScreenState.Downloads,
        iconRole = AppIconRole.DOWNLOAD,
        badgeCount = activeDownloadsCount
    ),
    RadialNavDestination(
        id = "settings",
        labelRes = R.string.nav_settings,
        targetScreen = ScreenState.Settings,
        iconRole = AppIconRole.SETTINGS
    )
)

/**
 * Outer scrollable arc: remaining app screens not kept in their original headers.
 * Home keeps Notifications/History/Saved, Onlyhaven keeps Saved, and Kanime keeps K-History/K-Saved.
 */
fun buildRadialSecondaryDestinations(
    isInstagramLoggedIn: Boolean = false
): List<RadialNavDestination> = listOf(
    RadialNavDestination(
        id = "onlyhaven",
        labelRes = R.string.nav_onlyhaven,
        targetScreen = ScreenState.Onlyhaven,
        iconRole = AppIconRole.ONLYHAVEN
    ),
    RadialNavDestination(
        id = "kanime",
        labelRes = R.string.nav_kanime,
        targetScreen = ScreenState.Kanime,
        iconRole = AppIconRole.FIRE
    ),
    RadialNavDestination(
        id = "instagram",
        labelRes = R.string.nav_instagram,
        targetScreen = ScreenState.Instagram,
        drawableRes = R.drawable.ic_instagram,
        showDot = isInstagramLoggedIn
    ),
    RadialNavDestination(
        id = "pawchive",
        labelRes = R.string.nav_pawchive,
        targetScreen = ScreenState.Pawchive,
        iconRole = AppIconRole.PAW
    ),
    RadialNavDestination(
        id = "ekentai",
        labelRes = R.string.nav_ekentai,
        targetScreen = ScreenState.EKentai,
        iconRole = AppIconRole.EKENTAI
    ),
    RadialNavDestination(
        id = "manhwa",
        labelRes = R.string.nav_manhwa,
        targetScreen = ScreenState.Manhwa,
        iconRole = AppIconRole.BOOK_OPEN
    )
)

private const val TriggerSizeDp = 56f
private const val TriggerStartPaddingDp = 16f
private const val TriggerBottomPaddingDp = 14f
private const val InnerCircleSizeDp = 44f
private const val OuterCircleSizeDp = 48f
private const val ItemLabelGapDp = 2.5f
private const val InnerArcBandWidthDp = 80f
private const val OuterArcBandWidthDp = 88f
private const val ArcStartAngleDeg = -80f
private const val ArcEndAngleDeg = -10f
private const val VisibleArcSpanDeg = ArcEndAngleDeg - ArcStartAngleDeg // 70 deg symmetric around -45°
private const val ArcEndCapPaddingDeg = 5f
private const val FullRibbonSweepDeg = VisibleArcSpanDeg + ArcEndCapPaddingDeg * 2f

private val CoreTabIds = setOf("home", "actor_studio", "onlyhaven", "kanime", "settings")

private fun createArcRibbonShape(
    centerX: Float,
    centerY: Float,
    radius: Float,
    bandWidth: Float,
    startAngleDeg: Float,
    sweepAngleDeg: Float
): Shape = GenericShape { _, _ ->
    if (radius > 1f && bandWidth > 1f && sweepAngleDeg > 0.5f) {
        val strokePath = AndroidPath().apply {
            addArc(
                RectF(
                    centerX - radius,
                    centerY - radius,
                    centerX + radius,
                    centerY + radius
                ),
                startAngleDeg,
                sweepAngleDeg
            )
        }
        val strokePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            style = AndroidPaint.Style.STROKE
            strokeWidth = bandWidth
            strokeCap = AndroidPaint.Cap.ROUND
            strokeJoin = AndroidPaint.Join.ROUND
        }
        val fillPath = AndroidPath()
        strokePaint.getFillPath(strokePath, fillPath)
        addPath(fillPath.asComposePath())
    }
}

private fun isPointInRibbon(
    x: Float,
    y: Float,
    anchorX: Float,
    anchorY: Float,
    radius: Float,
    halfBand: Float,
    startDeg: Float,
    endDeg: Float
): Boolean {
    val dx = x - anchorX
    val dy = y - anchorY
    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
    if (dist < radius - halfBand || dist > radius + halfBand) return false
    val angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    return angleDeg in (startDeg - 8f)..(endDeg + 8f)
}

/**
 * Bottom-left floating 3-line circular button that expands with a soft spring transition
 * into two concentric quarter-circle arcs:
 * - Inner small fixed arc: the 4 most-used screens (Home, Directory, Downloads, Settings).
 * - Outer larger scrollable arc: all remaining screens.
 */
@Composable
fun RadialArcNavigation(
    selectedTabId: String,
    currentScreen: ScreenState,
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
    val onAccentColor = remember(accent) {
        if (accent.luminance() > 0.55f) Color.Black else Color.White
    }
    val hazeState = LocalHazeState.current
    val isLight = !florid.isDark
    val pureBlack = !isLight && palette.bg == Color.Black
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val parentLayoutDirection = LocalLayoutDirection.current

    val primaryDestinations = remember(activeDownloadsCount) {
        buildRadialPrimaryDestinations(activeDownloadsCount = activeDownloadsCount)
    }
    val secondaryDestinations = remember(isInstagramLoggedIn) {
        buildRadialSecondaryDestinations(isInstagramLoggedIn = isInstagramLoggedIn)
    }

    var isExpanded by remember { mutableStateOf(false) }
    val expandProgress = remember { Animatable(0f) }
    var scrollOffsetDeg by remember { mutableFloatStateOf(0f) }
    var activeFlingJob by remember { mutableStateOf<Job?>(null) }
    var lastHapticSlot by remember { mutableIntStateOf(0) }
    var angularVelocityDegPerSec by remember { mutableFloatStateOf(0f) }
    var lastDragTimeNanos by remember { mutableStateOf(0L) }

    val openCd = stringResource(R.string.radial_nav_open_cd)
    val closeCd = stringResource(R.string.radial_nav_close_cd)

    val currentOnNavigate by rememberUpdatedState(onNavigate)
    val currentOnReselect by rememberUpdatedState(onReselectTab)
    val currentScreenState by rememberUpdatedState(currentScreen)

    LaunchedEffect(isExpanded) {
        if (isExpanded) {
            expandProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.72f,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
        } else {
            activeFlingJob?.cancel()
            activeFlingJob = null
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

    // Unified surface tones across pure-black, dark, and light themes
    val ribbonBaseColor = when {
        pureBlack -> Color(0xFF141418)
        isLight -> colorScheme.surfaceContainerHigh
        else -> colorScheme.surfaceContainer
    }
    val triggerBaseColor = when {
        pureBlack -> Color(0xFF1A1A20)
        isLight -> colorScheme.surface
        else -> colorScheme.surfaceContainerHigh
    }
    val unselectedCircleColor = when {
        pureBlack -> Color(0xFF22222A)
        isLight -> colorScheme.surface
        else -> colorScheme.surfaceContainerHighest
    }
    val useHaze = hazeState != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val ribbonSurfaceColor = ribbonBaseColor.copy(alpha = if (useHaze) 0.72f else 0.92f)
    val triggerSurfaceColor = triggerBaseColor.copy(alpha = if (useHaze) 0.80f else 0.96f)
    val ribbonBlurDp = 20.dp
    val ribbonHazeStyle = remember(ribbonBaseColor, isLight) {
        HazeStyle(
            backgroundColor = ribbonBaseColor,
            tint = HazeTint(ribbonBaseColor.copy(alpha = if (isLight) 0.74f else 0.70f)),
            blurRadius = ribbonBlurDp,
            noiseFactor = 0f
        )
    }
    val triggerHazeStyle = remember(triggerBaseColor, isLight) {
        HazeStyle(
            backgroundColor = triggerBaseColor,
            tint = HazeTint(triggerBaseColor.copy(alpha = if (isLight) 0.82f else 0.78f)),
            blurRadius = 18.dp,
            noiseFactor = 0f
        )
    }

    val softShadowColor = Color.Black.copy(alpha = if (isLight) 0.14f else 0.44f)
    val totalBadgeCount = activeDownloadsCount
    val ribbonShadowPaint = remember {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            style = AndroidPaint.Style.STROKE
            strokeCap = AndroidPaint.Cap.ROUND
            strokeJoin = AndroidPaint.Join.ROUND
        }
    }

    // Always anchor on the bottom-left corner regardless of RTL/LTR locale; restore parent direction inside labels.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
        ) {
            val rawProgress = expandProgress.value
            val clampedProgress = rawProgress.coerceIn(0f, 1f)
            val showOverlay = isExpanded || rawProgress > 0.01f

            // Dim scrim that dismisses the arcs on tap
            if (showOverlay) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.36f * clampedProgress))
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
                val triggerRadiusDp = (TriggerSizeDp / 2f).dp
                // Keep outer ribbon band + 14dp Gaussian shadow + gentle spring overshoot cleanly inside all edges
                val edgeSafetyMarginDp = 58f
                val maxAvailableW = maxW - (TriggerStartPaddingDp + TriggerSizeDp / 2f + edgeSafetyMarginDp).dp
                val maxAvailableH = maxH - (TriggerBottomPaddingDp + TriggerSizeDp / 2f + 86f).dp
                val outerArcRadiusDp = minOf(maxAvailableW, maxAvailableH, 232.dp)
                    .coerceAtLeast(156.dp)

                val bandScale = ((outerArcRadiusDp.value - 156f) / (232f - 156f)).coerceIn(0.84f, 1f)
                val innerBandDp = (InnerArcBandWidthDp * bandScale).coerceAtLeast(72f).dp
                val outerBandDp = (OuterArcBandWidthDp * bandScale).coerceAtLeast(78f).dp
                val minRibbonGapDp = if (outerArcRadiusDp >= 216.dp) 12.dp else 10.dp
                val innerArcRadiusDp = (
                    outerArcRadiusDp - (outerBandDp + innerBandDp) / 2f - minRibbonGapDp
                ).coerceAtLeast(triggerRadiusDp + innerBandDp / 2f + 8.dp)

                val triggerRadiusPx = with(density) { triggerRadiusDp.toPx() }
                val anchorXPx = with(density) { TriggerStartPaddingDp.dp.toPx() } + triggerRadiusPx
                val outerArcRadiusPx = with(density) { outerArcRadiusDp.toPx() }
                val innerArcRadiusPx = with(density) { innerArcRadiusDp.toPx() }
                val innerBandWidthPx = with(density) { innerBandDp.toPx() }
                val outerBandWidthPx = with(density) { outerBandDp.toPx() }
                val dragThresholdRadiusPx = (innerArcRadiusPx + outerArcRadiusPx) * 0.5f

                // Dynamic angular spacing prevents item overlap on narrow screens
                val minOuterChordPx = with(density) { 70.dp.toPx() }
                val outerAngleStepDeg = remember(outerArcRadiusPx, minOuterChordPx) {
                    Math.toDegrees((minOuterChordPx / outerArcRadiusPx).toDouble()).toFloat()
                        .coerceIn(21f, 29f)
                }
                val maxScrollDeg = remember(secondaryDestinations.size, outerAngleStepDeg) {
                    ((secondaryDestinations.size - 1) * outerAngleStepDeg - VisibleArcSpanDeg)
                        .coerceAtLeast(0f)
                }

                // Keep scrollOffsetDeg strictly valid on orientation / split-screen resize
                LaunchedEffect(maxScrollDeg) {
                    scrollOffsetDeg = scrollOffsetDeg.coerceIn(0f, maxScrollDeg)
                }

                // Auto-scroll outer arc when opening if the active screen lives outside the visible window
                LaunchedEffect(isExpanded, maxScrollDeg, outerAngleStepDeg) {
                    if (isExpanded && maxScrollDeg > 0f) {
                        val activeIndex = secondaryDestinations.indexOfFirst { it.targetScreen == currentScreenState }
                        if (activeIndex >= 0) {
                            val itemAngle = ArcStartAngleDeg + activeIndex * outerAngleStepDeg - scrollOffsetDeg
                            val safeMin = ArcStartAngleDeg + 2f
                            val safeMax = ArcEndAngleDeg - 2f
                            if (itemAngle < safeMin || itemAngle > safeMax) {
                                val targetOffset = (activeIndex * outerAngleStepDeg - VisibleArcSpanDeg * 0.5f)
                                    .coerceIn(0f, maxScrollDeg)
                                val anim = Animatable(scrollOffsetDeg)
                                activeFlingJob?.cancel()
                                activeFlingJob = scope.launch {
                                    anim.animateTo(
                                        targetValue = targetOffset,
                                        animationSpec = spring(
                                            dampingRatio = 0.86f,
                                            stiffness = Spring.StiffnessMediumLow
                                        )
                                    ) {
                                        scrollOffsetDeg = value
                                    }
                                }
                            }
                        }
                    }
                }

                // Evenly space the 4 inner primary buttons along the full visible arc span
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
                                Modifier
                                    .pointerInput(
                                        innerArcRadiusPx,
                                        outerArcRadiusPx,
                                        innerBandWidthPx,
                                        outerBandWidthPx,
                                        anchorXPx,
                                        containerHeightPx
                                    ) {
                                        // Absorb taps landing on empty space inside either ribbon so menu stays open
                                        detectTapGestures { offset ->
                                            val anchorYPx = containerHeightPx -
                                                with(density) { TriggerBottomPaddingDp.dp.toPx() } -
                                                triggerRadiusPx
                                            val inInner = isPointInRibbon(
                                                x = offset.x,
                                                y = offset.y,
                                                anchorX = anchorXPx,
                                                anchorY = anchorYPx,
                                                radius = innerArcRadiusPx,
                                                halfBand = innerBandWidthPx * 0.5f,
                                                startDeg = ArcStartAngleDeg,
                                                endDeg = ArcEndAngleDeg
                                            )
                                            val inOuter = isPointInRibbon(
                                                x = offset.x,
                                                y = offset.y,
                                                anchorX = anchorXPx,
                                                anchorY = anchorYPx,
                                                radius = outerArcRadiusPx,
                                                halfBand = outerBandWidthPx * 0.5f,
                                                startDeg = ArcStartAngleDeg,
                                                endDeg = ArcEndAngleDeg
                                            )
                                            if (!inInner && !inOuter) {
                                                isExpanded = false
                                            }
                                        }
                                    }
                                    .pointerInput(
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
                                                activeFlingJob?.cancel()
                                                activeFlingJob = null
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

                                                if (maxScrollDeg > 0f && distFromAnchor > dragThresholdRadiusPx) {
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

                                                    val scrollDelta = -deltaDeg
                                                    val rawNext = scrollOffsetDeg + scrollDelta
                                                    val dampedNext = when {
                                                        rawNext < 0f -> rawNext * 0.35f
                                                        rawNext > maxScrollDeg -> maxScrollDeg + (rawNext - maxScrollDeg) * 0.35f
                                                        else -> rawNext
                                                    }
                                                    val clampedSoft = dampedNext.coerceIn(-18f, maxScrollDeg + 18f)
                                                    val instVel = scrollDelta / dtSec
                                                    angularVelocityDegPerSec =
                                                        angularVelocityDegPerSec * 0.6f + instVel * 0.4f

                                                    // Update synchronously so haptic slot & render match immediately
                                                    scrollOffsetDeg = clampedSoft

                                                    val slot = ((scrollOffsetDeg + outerAngleStepDeg * 0.5f) / outerAngleStepDeg)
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
                                                val startOffset = scrollOffsetDeg
                                                activeFlingJob?.cancel()
                                                activeFlingJob = scope.launch {
                                                    val anim = Animatable(startOffset)
                                                    if (startOffset < 0f || startOffset > maxScrollDeg) {
                                                        anim.animateTo(
                                                            targetValue = startOffset.coerceIn(0f, maxScrollDeg),
                                                            animationSpec = spring(
                                                                dampingRatio = 0.78f,
                                                                stiffness = Spring.StiffnessMedium
                                                            )
                                                        ) {
                                                            scrollOffsetDeg = value
                                                        }
                                                    } else if (abs(vel) > 30f) {
                                                        val decay = exponentialDecay<Float>(frictionMultiplier = 2.1f)
                                                        val projected = decay.calculateTargetValue(startOffset, vel)
                                                        val clampedTarget = projected.coerceIn(0f, maxScrollDeg)
                                                        anim.animateTo(
                                                            targetValue = clampedTarget,
                                                            initialVelocity = vel,
                                                            animationSpec = spring(
                                                                dampingRatio = 0.88f,
                                                                stiffness = Spring.StiffnessMediumLow
                                                            )
                                                        ) {
                                                            scrollOffsetDeg = value
                                                        }
                                                    }
                                                }
                                            },
                                            onDragCancel = {
                                                val startOffset = scrollOffsetDeg
                                                activeFlingJob?.cancel()
                                                activeFlingJob = scope.launch {
                                                    val anim = Animatable(startOffset)
                                                    anim.animateTo(
                                                        targetValue = startOffset.coerceIn(0f, maxScrollDeg),
                                                        animationSpec = spring(
                                                            dampingRatio = 0.82f,
                                                            stiffness = Spring.StiffnessMedium
                                                        )
                                                    ) {
                                                        scrollOffsetDeg = value
                                                    }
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
                        // Track expandProgress naturally (settles smoothly to 1.0f with zero snap)
                        val innerRadiusProgress = rawProgress.coerceIn(0f, 1.06f)
                        val outerRadiusProgress = ((rawProgress - 0.04f) / 0.96f).coerceIn(0f, 1.06f)
                        val innerAlphaProgress = (rawProgress * 1.2f).coerceIn(0f, 1f)
                        val outerAlphaProgress = ((rawProgress - 0.04f) / 0.88f).coerceIn(0f, 1f)

                        val animatedInnerRadiusPx = (triggerRadiusPx + (innerArcRadiusPx - triggerRadiusPx) * innerRadiusProgress)
                            .coerceAtLeast(triggerRadiusPx * 0.8f)
                        val animatedOuterRadiusPx = (triggerRadiusPx + (outerArcRadiusPx - triggerRadiusPx) * outerRadiusProgress)
                            .coerceAtLeast(triggerRadiusPx * 0.8f)

                        val minBandPx = TriggerSizeDp * density.density * 0.42f
                        val animatedInnerBandPx = (minBandPx + (innerBandWidthPx - minBandPx) * innerRadiusProgress)
                            .coerceAtLeast(minBandPx)
                        val animatedOuterBandPx = (minBandPx + (outerBandWidthPx - minBandPx) * outerRadiusProgress)
                            .coerceAtLeast(minBandPx)

                        val scrollFrac = if (maxScrollDeg > 0f) {
                            (scrollOffsetDeg / maxScrollDeg).coerceIn(0f, 1f)
                        } else {
                            0f
                        }

                        val sweepStart = ArcStartAngleDeg - ArcEndCapPaddingDeg

                        // 1) True Gaussian-blurred soft shadows behind both full-span ribbons
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = (rawProgress * 1.15f).coerceIn(0f, 1f) }
                        ) {
                            val blurPx = 14.dp.toPx()
                            val shadowDy = 5.dp.toPx()
                            val outerShadowRect = RectF(
                                anchorXPx - animatedOuterRadiusPx,
                                anchorYPx - animatedOuterRadiusPx + shadowDy,
                                anchorXPx + animatedOuterRadiusPx,
                                anchorYPx + animatedOuterRadiusPx + shadowDy
                            )
                            val innerShadowRect = RectF(
                                anchorXPx - animatedInnerRadiusPx,
                                anchorYPx - animatedInnerRadiusPx + shadowDy * 0.8f,
                                anchorXPx + animatedInnerRadiusPx,
                                anchorYPx + animatedInnerRadiusPx + shadowDy * 0.8f
                            )
                            drawIntoCanvas { canvas ->
                                val native = canvas.nativeCanvas
                                ribbonShadowPaint.maskFilter = BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
                                if (outerAlphaProgress > 0.02f) {
                                    ribbonShadowPaint.color = softShadowColor
                                        .copy(alpha = softShadowColor.alpha * outerAlphaProgress)
                                        .toArgb()
                                    ribbonShadowPaint.strokeWidth = animatedOuterBandPx
                                    native.drawArc(
                                        outerShadowRect,
                                        sweepStart,
                                        FullRibbonSweepDeg,
                                        false,
                                        ribbonShadowPaint
                                    )
                                }
                                if (innerAlphaProgress > 0.02f) {
                                    ribbonShadowPaint.color = softShadowColor
                                        .copy(alpha = softShadowColor.alpha * 0.9f * innerAlphaProgress)
                                        .toArgb()
                                    ribbonShadowPaint.strokeWidth = animatedInnerBandPx
                                    native.drawArc(
                                        innerShadowRect,
                                        sweepStart,
                                        FullRibbonSweepDeg,
                                        false,
                                        ribbonShadowPaint
                                    )
                                }
                                ribbonShadowPaint.maskFilter = null
                            }
                        }

                        // 2) Curved frosted glass ribbons (live Haze blur on Android 12+, tinted fallback below)
                        val outerRibbonShape = remember(anchorXPx, anchorYPx, animatedOuterRadiusPx, animatedOuterBandPx) {
                            createArcRibbonShape(
                                centerX = anchorXPx,
                                centerY = anchorYPx,
                                radius = animatedOuterRadiusPx,
                                bandWidth = animatedOuterBandPx,
                                startAngleDeg = sweepStart,
                                sweepAngleDeg = FullRibbonSweepDeg
                            )
                        }
                        val innerRibbonShape = remember(anchorXPx, anchorYPx, animatedInnerRadiusPx, animatedInnerBandPx) {
                            createArcRibbonShape(
                                centerX = anchorXPx,
                                centerY = anchorYPx,
                                radius = animatedInnerRadiusPx,
                                bandWidth = animatedInnerBandPx,
                                startAngleDeg = sweepStart,
                                sweepAngleDeg = FullRibbonSweepDeg
                            )
                        }

                        if (hazeState != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = outerAlphaProgress }
                                    .hazeChild(
                                        state = hazeState,
                                        shape = outerRibbonShape,
                                        style = ribbonHazeStyle
                                    )
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = innerAlphaProgress }
                                    .hazeChild(
                                        state = hazeState,
                                        shape = innerRibbonShape,
                                        style = ribbonHazeStyle
                                    )
                            )
                        } else {
                            Canvas(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = clampedProgress }
                            ) {
                                val center = Offset(anchorXPx, anchorYPx)
                                val outerTopLeft = Offset(
                                    center.x - animatedOuterRadiusPx,
                                    center.y - animatedOuterRadiusPx
                                )
                                val outerSize = androidx.compose.ui.geometry.Size(
                                    animatedOuterRadiusPx * 2f,
                                    animatedOuterRadiusPx * 2f
                                )
                                drawArc(
                                    color = ribbonSurfaceColor.copy(alpha = ribbonSurfaceColor.alpha * outerAlphaProgress),
                                    startAngle = sweepStart,
                                    sweepAngle = FullRibbonSweepDeg,
                                    useCenter = false,
                                    topLeft = outerTopLeft,
                                    size = outerSize,
                                    style = Stroke(width = animatedOuterBandPx, cap = StrokeCap.Round)
                                )
                                val innerTopLeft = Offset(
                                    center.x - animatedInnerRadiusPx,
                                    center.y - animatedInnerRadiusPx
                                )
                                val innerSize = androidx.compose.ui.geometry.Size(
                                    animatedInnerRadiusPx * 2f,
                                    animatedInnerRadiusPx * 2f
                                )
                                drawArc(
                                    color = ribbonSurfaceColor.copy(alpha = ribbonSurfaceColor.alpha * innerAlphaProgress),
                                    startAngle = sweepStart,
                                    sweepAngle = FullRibbonSweepDeg,
                                    useCenter = false,
                                    topLeft = innerTopLeft,
                                    size = innerSize,
                                    style = Stroke(width = animatedInnerBandPx, cap = StrokeCap.Round)
                                )
                            }
                        }

                        // 3) Curved scroll-progress indicator hugging the inner rim of the outer scrollable arc
                        if (maxScrollDeg > 0f && outerAlphaProgress > 0.35f) {
                            Canvas(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = clampedProgress }
                            ) {
                                val center = Offset(anchorXPx, anchorYPx)
                                val outerInnerRim = animatedOuterRadiusPx - animatedOuterBandPx * 0.5f
                                val rimRadius = (outerInnerRim - 5.dp.toPx()).coerceAtLeast(10f)
                                val rimTopLeft = Offset(center.x - rimRadius, center.y - rimRadius)
                                val rimSize = androidx.compose.ui.geometry.Size(rimRadius * 2f, rimRadius * 2f)
                                val trackStart = ArcStartAngleDeg + 10f
                                val trackSweep = VisibleArcSpanDeg - 20f
                                val totalSpan = ((secondaryDestinations.size - 1) * outerAngleStepDeg)
                                    .coerceAtLeast(VisibleArcSpanDeg)
                                val thumbSweep = (trackSweep * (VisibleArcSpanDeg / totalSpan))
                                    .coerceIn(14f, trackSweep)
                                val thumbStart = trackStart + (trackSweep - thumbSweep) * scrollFrac
                                val indicatorAlpha = ((outerAlphaProgress - 0.35f) / 0.65f).coerceIn(0f, 1f)

                                drawArc(
                                    color = colorScheme.onSurface.copy(alpha = 0.18f * indicatorAlpha),
                                    startAngle = trackStart,
                                    sweepAngle = trackSweep,
                                    useCenter = false,
                                    topLeft = rimTopLeft,
                                    size = rimSize,
                                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                                )
                                drawArc(
                                    color = accent.copy(alpha = 0.94f * indicatorAlpha),
                                    startAngle = thumbStart,
                                    sweepAngle = thumbSweep,
                                    useCenter = false,
                                    topLeft = rimTopLeft,
                                    size = rimSize,
                                    style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                                )
                            }
                        }

                        // Exact optical item height so touch box + gap + label center cleanly on each arc midline
                        val innerHitHeightPx = with(density) { maxOf(InnerCircleSizeDp, 48f).dp.toPx() }
                        val outerHitHeightPx = with(density) { maxOf(OuterCircleSizeDp, 48f).dp.toPx() }
                        val innerLabelGapDp = (ItemLabelGapDp - (maxOf(InnerCircleSizeDp, 48f) - InnerCircleSizeDp) * 0.5f)
                            .coerceAtLeast(0.5f)
                        val outerLabelGapDp = ItemLabelGapDp
                        val innerLabelGapPx = with(density) { innerLabelGapDp.dp.toPx() }
                        val outerLabelGapPx = with(density) { outerLabelGapDp.dp.toPx() }
                        val innerLabelHeightPx = with(density) { 11.5.sp.toPx() }
                        val outerLabelHeightPx = with(density) { 12.sp.toPx() }
                        val innerTotalHeightHalf = (innerHitHeightPx + innerLabelGapPx + innerLabelHeightPx) * 0.5f
                        val outerTotalHeightHalf = (outerHitHeightPx + outerLabelGapPx + outerLabelHeightPx) * 0.5f

                        // 4) Inner arc buttons: 4 most-used screens (fixed, always visible)
                        val innerSlotWidthDp = 64.dp
                        val innerSlotHalfW = with(density) { (innerSlotWidthDp / 2f).toPx() }
                        val innerInteractive = innerAlphaProgress >= 0.3f
                        primaryDestinations.forEachIndexed { index, item ->
                            val angleDeg = ArcStartAngleDeg + (index * innerAngleStepDeg)
                            val rad = angleDeg * (PI / 180.0)
                            val itemCenterX = anchorXPx + (cos(rad) * animatedInnerRadiusPx).toFloat()
                            val itemCenterY = anchorYPx + (sin(rad) * animatedInnerRadiusPx).toFloat()

                            val isSelected = currentScreen == item.targetScreen ||
                                (item.id in CoreTabIds &&
                                    item.id.equals(selectedTabId, ignoreCase = true) &&
                                    currentScreen.routePolicy.layer != RouteLayer.SECONDARY)

                            val scale = (0.42f + 0.58f * innerRadiusProgress).coerceIn(0.35f, 1.06f)
                            RadialArcItemButton(
                                item = item,
                                isSelected = isSelected,
                                enabled = innerInteractive,
                                accent = accent,
                                onAccent = onAccentColor,
                                unselectedCircleBg = unselectedCircleColor,
                                isLight = isLight,
                                layoutDirection = parentLayoutDirection,
                                circleSize = InnerCircleSizeDp.dp,
                                slotWidth = innerSlotWidthDp,
                                labelGap = innerLabelGapDp.dp,
                                iconSize = 19.5.dp,
                                labelFontSize = 9.2.sp,
                                labelLineHeight = 11.5.sp,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    isExpanded = false
                                    if (isSelected && item.id in CoreTabIds && item.targetScreen == currentScreen) {
                                        currentOnReselect(item.id)
                                    } else {
                                        currentOnNavigate(item.targetScreen)
                                    }
                                },
                                modifier = Modifier
                                    .offset {
                                        IntOffset(
                                            x = (itemCenterX - innerSlotHalfW).roundToInt(),
                                            y = (itemCenterY - innerTotalHeightHalf).roundToInt()
                                        )
                                    }
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                        alpha = innerAlphaProgress
                                    }
                            )
                        }

                        // 5) Outer scrollable arc buttons: remaining screens
                        val outerSlotWidthDp = 76.dp
                        val outerSlotHalfW = with(density) { (outerSlotWidthDp / 2f).toPx() }
                        secondaryDestinations.forEachIndexed { index, item ->
                            val angleDeg = ArcStartAngleDeg + (index * outerAngleStepDeg) - scrollOffsetDeg
                            val minVis = ArcStartAngleDeg - 16f
                            val maxVis = ArcEndAngleDeg + 16f
                            if (angleDeg in minVis..maxVis) {
                                val edgeFadeLeft = ((angleDeg - minVis) / 14f).coerceIn(0f, 1f)
                                val edgeFadeRight = ((maxVis - angleDeg) / 14f).coerceIn(0f, 1f)
                                val edgeFactor = minOf(edgeFadeLeft, edgeFadeRight)

                                val rad = angleDeg * (PI / 180.0)
                                val itemCenterX = anchorXPx + (cos(rad) * animatedOuterRadiusPx).toFloat()
                                val itemCenterY = anchorYPx + (sin(rad) * animatedOuterRadiusPx).toFloat()

                                val isSelected = currentScreen == item.targetScreen ||
                                    (item.id in setOf("onlyhaven", "kanime") &&
                                        item.id.equals(selectedTabId, ignoreCase = true) &&
                                        currentScreen.routePolicy.layer != RouteLayer.SECONDARY)

                                val scale = ((0.42f + 0.58f * outerRadiusProgress) * (0.65f + 0.35f * edgeFactor))
                                    .coerceIn(0.3f, 1.06f)
                                val itemAlpha = (outerAlphaProgress * edgeFactor).coerceIn(0f, 1f)
                                val itemInteractive = itemAlpha >= 0.3f

                                RadialArcItemButton(
                                    item = item,
                                    isSelected = isSelected,
                                    enabled = itemInteractive,
                                    accent = accent,
                                    onAccent = onAccentColor,
                                    unselectedCircleBg = unselectedCircleColor,
                                    isLight = isLight,
                                    layoutDirection = parentLayoutDirection,
                                    circleSize = OuterCircleSizeDp.dp,
                                    slotWidth = outerSlotWidthDp,
                                    labelGap = outerLabelGapDp.dp,
                                    iconSize = 21.5.dp,
                                    labelFontSize = 9.5.sp,
                                    labelLineHeight = 12.sp,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        isExpanded = false
                                        if (isSelected && item.id in CoreTabIds && item.targetScreen == currentScreen) {
                                            currentOnReselect(item.id)
                                        } else {
                                            currentOnNavigate(item.targetScreen)
                                        }
                                    },
                                    modifier = Modifier
                                        .offset {
                                            IntOffset(
                                                x = (itemCenterX - outerSlotHalfW).roundToInt(),
                                                y = (itemCenterY - outerTotalHeightHalf).roundToInt()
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

                    // Bottom-left circular trigger button with single ultra-soft neutral shadow, optional Haze blur & 3-line -> X morph
                    val triggerShadowColor = Color.Black.copy(alpha = if (isLight) 0.18f else 0.50f)
                    val triggerFeedbackScale = if (rawProgress in 0.001f..0.999f) {
                        (1f + (rawProgress - clampedProgress) * 0.45f).coerceIn(0.97f, 1.03f)
                    } else {
                        1f
                    }
                    val triggerBgModifier = if (!isExpanded && hazeState != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Modifier.hazeChild(
                            state = hazeState,
                            shape = CircleShape,
                            style = triggerHazeStyle
                        )
                    } else {
                        Modifier.background(if (isExpanded) accent else triggerSurfaceColor)
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = TriggerStartPaddingDp.dp, bottom = TriggerBottomPaddingDp.dp)
                            .size(TriggerSizeDp.dp)
                            .graphicsLayer {
                                scaleX = triggerFeedbackScale
                                scaleY = triggerFeedbackScale
                            }
                            .drawBehind {
                                val r = size.minDimension / 2f
                                val sc = Offset(center.x, center.y + 4.dp.toPx())
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        0.0f to triggerShadowColor,
                                        0.48f to triggerShadowColor.copy(alpha = triggerShadowColor.alpha * 0.55f),
                                        0.76f to triggerShadowColor.copy(alpha = triggerShadowColor.alpha * 0.20f),
                                        1.0f to Color.Transparent,
                                        center = sc,
                                        radius = r * 1.46f
                                    ),
                                    radius = r * 1.46f,
                                    center = sc
                                )
                            }
                            .clip(CircleShape)
                            .then(triggerBgModifier)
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
                        val iconTint = if (isExpanded) onAccentColor else colorScheme.onSurface

                        // Morphing 3-line hamburger icon -> balanced X matching the 3-line visual box
                        Canvas(modifier = Modifier.size(22.dp)) {
                            val w = size.width
                            val h = size.height
                            val cx = w / 2f
                            val cy = h / 2f
                            val stroke = 2.3.dp.toPx()
                            val gap = 6.0.dp.toPx()
                            val lineHalf = w * 0.38f
                            val xHalf = gap * 0.96f
                            val p = clampedProgress

                            val xStart = (cx - lineHalf) + (lineHalf - xHalf) * p
                            val xEnd = (cx + lineHalf) - (lineHalf - xHalf) * p

                            val topStartY = (cy - gap) + (gap - xHalf) * p
                            val topEndY = (cy - gap) + (gap + xHalf) * p
                            drawLine(
                                color = iconTint,
                                start = Offset(xStart, topStartY),
                                end = Offset(xEnd, topEndY),
                                strokeWidth = stroke,
                                cap = StrokeCap.Round
                            )

                            val midAlpha = (1f - p * 1.85f).coerceIn(0f, 1f)
                            if (midAlpha > 0.01f) {
                                val midHalf = lineHalf * (1f - p * 0.65f)
                                drawLine(
                                    color = iconTint.copy(alpha = midAlpha),
                                    start = Offset(cx - midHalf, cy),
                                    end = Offset(cx + midHalf, cy),
                                    strokeWidth = stroke,
                                    cap = StrokeCap.Round
                                )
                            }

                            val botStartY = (cy + gap) + (-gap + xHalf) * p
                            val botEndY = (cy + gap) + (-gap - xHalf) * p
                            drawLine(
                                color = iconTint,
                                start = Offset(xStart, botStartY),
                                end = Offset(xEnd, botEndY),
                                strokeWidth = stroke,
                                cap = StrokeCap.Round
                            )
                        }

                        // Compact alert dot on collapsed circle when downloads are active
                        if (!isExpanded && totalBadgeCount > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 10.dp, end = 10.dp)
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(triggerBaseColor)
                                    .padding(1.5.dp)
                                    .clip(CircleShape)
                                    .background(accent)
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
    enabled: Boolean,
    accent: Color,
    onAccent: Color,
    unselectedCircleBg: Color,
    isLight: Boolean,
    layoutDirection: LayoutDirection,
    circleSize: Dp,
    slotWidth: Dp,
    labelGap: Dp,
    iconSize: Dp,
    labelFontSize: TextUnit,
    labelLineHeight: TextUnit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val label = stringResource(id = item.labelRes)
    val circleBg = if (isSelected) accent else unselectedCircleBg
    val iconTint = if (isSelected) onAccent else colorScheme.onSurface
    // Neutral soft shadow only — no colored glow on selected items (color fill indicates selection).
    val softShadowColor = Color.Black.copy(alpha = if (isLight) 0.16f else 0.46f)
    val badgeBg = if (item.badgeIsError) colorScheme.error else accent
    val badgeFg = if (item.badgeIsError) colorScheme.onError else onAccent
    val interactionSource = remember { MutableInteractionSource() }

    CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
        Column(
            modifier = modifier.widthIn(min = slotWidth, max = slotWidth),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable(
                        enabled = enabled,
                        role = Role.Button,
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick
                    )
                    .testTag("radial_nav_item_${item.id}"),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier.size(circleSize),
                    contentAlignment = Alignment.Center
                ) {
                    // Borderless circle with single multi-stop soft shadow; ripple strictly bounded inside the circle
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawBehind {
                                val r = size.minDimension / 2f
                                val sc = Offset(center.x, center.y + 3.5.dp.toPx())
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        0.0f to softShadowColor,
                                        0.50f to softShadowColor.copy(alpha = softShadowColor.alpha * 0.52f),
                                        0.78f to softShadowColor.copy(alpha = softShadowColor.alpha * 0.18f),
                                        1.0f to Color.Transparent,
                                        center = sc,
                                        radius = r * 1.44f
                                    ),
                                    radius = r * 1.44f,
                                    center = sc
                                )
                            }
                            .clip(CircleShape)
                            .background(circleBg)
                            .indication(
                                interactionSource = interactionSource,
                                indication = ripple(bounded = true)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            item.drawableRes != null -> {
                                Icon(
                                    painter = painterResource(id = item.drawableRes),
                                    contentDescription = label,
                                    tint = iconTint,
                                    modifier = Modifier.size(iconSize)
                                )
                            }
                            item.iconRole != null -> {
                                Icon(
                                    imageVector = appIcon(item.iconRole, isActive = isSelected || item.badgeCount > 0),
                                    contentDescription = label,
                                    tint = iconTint,
                                    modifier = Modifier.size(iconSize)
                                )
                            }
                        }
                    }

                    // Count badge for active Downloads (no hard border)
                    if (item.badgeCount > 0) {
                        val badgeText = if (item.badgeCount > 99) "99+" else item.badgeCount.toString()
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 3.dp, y = (-2).dp)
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
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else if (item.showDot) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = (-1).dp, y = 2.dp)
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(accent)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(labelGap))

            // Quiet clickable label forwards taps to the same action while keeping ripple inside the circle only
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = labelFontSize,
                    lineHeight = labelLineHeight,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                ),
                color = if (isSelected) accent else colorScheme.onSurface,
                softWrap = false,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick
                )
            )
        }
    }
}
