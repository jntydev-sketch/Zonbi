package com.example.ui.components.glass

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.ui.screens.LocalHazeState
import com.example.ui.theme.LocalVaultPalette
import com.example.ui.theme.icons.appIcon
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeChild
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Random
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt

// Verbatim port of Mochy-Music's AppNavigationBar, NavPill, FrostedChromeGlass, Press3D,
// TouchFeedback (pressBounce / RemoteFocus), and SmoothFrames from github.com/realidkroo/Mochy-Music.

private val MochyNavBarHeight = 64.dp
private val MochyNavBarShape = RoundedCornerShape(50)
private const val MochyUnlitIconAlpha = 0.7f

private val MochyNavHighlightInset = 8.dp
private val MochyNavHighlightGap = 4.dp
private val MochyNavRowPadding = MochyNavHighlightInset - MochyNavHighlightGap / 2

private val MochyNavHighlightLead = spring<Float>(dampingRatio = 0.82f, stiffness = 700f)
private val MochyNavHighlightTrail = spring<Float>(dampingRatio = 0.82f, stiffness = 320f)
private val MochyPillRise = spring<Float>(dampingRatio = 0.55f, stiffness = 420f)
private val MochyPillSettle = spring<Float>(dampingRatio = 0.7f, stiffness = 300f)
private const val MochyTapSettleMs = 450L

private val MochyGlassChromeColor = Color(0xFF131313)
private const val MochyGlassChromeBlurRadiusPx = 48f
private const val MochyFrostTintAlpha = 0.78f
private const val MochyChromeOutlineWidthPx = 2f
private val MochyChromeOutlineColor = Color.White.copy(alpha = 0.05f)
private val MochyChromeOutlineStroke = Stroke(MochyChromeOutlineWidthPx)
private val MochyChromeHighlightColor = Color.White.copy(alpha = 0.1f)
private val MochyChromeShadowRadius = 6.3.dp
private val MochyChromeShadowSpread = 2.dp
private val MochyChromeShadowColor = Color.Black.copy(alpha = 0.12f)

private const val MochyFrostGrainAlpha = 0.035f
private const val MochyFrostGrainTileSize = 64

private const val MochyMaxFrameNanos = 25_000_000L

private val MochyTiltSpring = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 420f,
)

private val MochyRemoteFocusCorner = 20.dp
private val MochyRemoteFocusStroke = 2.dp

internal val MochyFrostGrainBrush: ShaderBrush by lazy {
    val random = Random(0x6A55)
    val pixels = IntArray(MochyFrostGrainTileSize * MochyFrostGrainTileSize) {
        val alpha = random.nextInt(256) shl 24
        if (random.nextBoolean()) alpha or 0xFFFFFF else alpha
    }
    val tile = Bitmap.createBitmap(
        pixels,
        MochyFrostGrainTileSize,
        MochyFrostGrainTileSize,
        Bitmap.Config.ARGB_8888,
    )
    ShaderBrush(ImageShader(tile.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
}

private class MochyCappedFrameClock(private val real: MonotonicFrameClock) : MonotonicFrameClock {
    private var lastReal = 0L
    private var shown = 0L

    override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
        real.withFrameNanos { now ->
            shown = if (lastReal == 0L) now else shown + (now - lastReal).coerceIn(0L, MochyMaxFrameNanos)
            lastReal = now
            onFrame(shown)
        }
}

private suspend fun <T> mochySmoothFrames(block: suspend CoroutineScope.() -> T): T {
    val real = coroutineContext[MonotonicFrameClock] ?: return coroutineScope(block)
    return withContext(MochyCappedFrameClock(real), block)
}

@Stable
private class MochyNavPillState(initial: Int) {
    val start = Animatable(initial.coerceAtLeast(0).toFloat())
    val end = Animatable(initial.coerceAtLeast(0).toFloat())
    val shown = Animatable(if (initial >= 0) 1f else 0f)
    val lift = Animatable(0f)

    fun rect(rowSize: Size, tabCount: Int, density: Density): Rect? {
        if (tabCount == 0 || shown.value <= 0f) return null
        val slot = rowSize.width / tabCount
        val halfGap = with(density) { MochyNavHighlightGap.toPx() } / 2f
        val inset = with(density) { MochyNavHighlightInset.toPx() }
        return Rect(start.value * slot + halfGap, inset, (end.value + 1f) * slot - halfGap, rowSize.height - inset)
    }

    suspend fun moveTo(target: Float) = mochySmoothFrames {
        val movingRight = target > (start.value + end.value) / 2f
        launch { start.animateTo(target, if (movingRight) MochyNavHighlightTrail else MochyNavHighlightLead) }
        end.animateTo(target, if (movingRight) MochyNavHighlightLead else MochyNavHighlightTrail)
    }
}

@Composable
private fun rememberMochyNavPill(selectedIndex: Int): MochyNavPillState {
    val pill = remember { MochyNavPillState(selectedIndex) }
    LaunchedEffect(selectedIndex) {
        if (selectedIndex < 0) {
            mochySmoothFrames { pill.shown.animateTo(0f, tween(200)) }
            return@LaunchedEffect
        }
        val target = selectedIndex.toFloat()
        if (pill.shown.value == 0f) {
            pill.start.snapTo(target)
            pill.end.snapTo(target)
        }
        launch { mochySmoothFrames { pill.shown.animateTo(1f, tween(200)) } }
        pill.moveTo(target)
    }
    return pill
}

private fun Modifier.mochyNavHighlight(
    pill: MochyNavPillState,
    tabCount: Int,
    highlightColor: Color = MochyChromeHighlightColor,
): Modifier = drawBehind {
    val rect = pill.rect(size, tabCount, this) ?: return@drawBehind
    val lift = pill.lift.value
    val grow = lift * 3.dp.toPx()
    val corner = rect.height / 2f + grow
    val baseAlpha = highlightColor.alpha
    drawRoundRect(
        color = highlightColor.copy(alpha = (baseAlpha * (1f + 0.35f * lift)).coerceAtMost(0.45f)),
        topLeft = Offset(rect.left - grow, rect.top - grow),
        size = Size(rect.width + grow * 2f, rect.height + grow * 2f),
        cornerRadius = CornerRadius(corner),
        alpha = pill.shown.value,
    )
}

private fun Modifier.mochyNavPillGesture(
    pill: MochyNavPillState,
    tabCount: Int,
    selectedIndex: () -> Int,
    haptic: HapticFeedback,
    onPick: (Int) -> Unit,
): Modifier = pointerInput(pill, tabCount, haptic) {
    if (tabCount == 0) return@pointerInput
    coroutineScope {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val slot = size.width.toFloat() / tabCount
            fun tabAt(x: Float) = (x / slot - 0.5f).coerceIn(0f, tabCount - 1f)
            launch { mochySmoothFrames { pill.lift.animateTo(1f, MochyPillRise) } }
            launch { pill.moveTo(tabAt(down.position.x)) }
            var dragging = false
            var travel = 0f
            var x = down.position.x
            var hoveredTab = tabAt(x).roundToInt()
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                travel += change.positionChange().x
                x = change.position.x
                if (!dragging && abs(travel) > viewConfiguration.touchSlop) {
                    dragging = true
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                if (dragging) {
                    change.consume()
                    val pos = tabAt(x)
                    val over = pos.roundToInt()
                    if (over != hoveredTab) {
                        hoveredTab = over
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    launch { pill.moveTo(pos) }
                }
            }
            launch { mochySmoothFrames { pill.lift.animateTo(0f, MochyPillSettle) } }
            val target = tabAt(x).roundToInt()
            launch { pill.moveTo(target.toFloat()) }
            if (dragging) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onPick(target)
            } else {
                launch {
                    delay(MochyTapSettleMs)
                    val lit = selectedIndex()
                    if (lit >= 0 && lit != target) pill.moveTo(lit.toFloat())
                }
            }
        }
    }
}

@Composable
private fun Modifier.mochyNavPillDrag(
    pill: MochyNavPillState,
    tabCount: Int,
    selectedIndex: Int,
    onPick: (Int) -> Unit,
): Modifier {
    val lit by rememberUpdatedState(selectedIndex)
    val pick by rememberUpdatedState(onPick)
    val haptic = LocalHapticFeedback.current
    return mochyNavPillGesture(pill, tabCount, { lit }, haptic) { pick(it) }
}

private fun Modifier.mochyPress3D(
    maxTilt: Float = 7f,
    pressedScale: Float = 0.97f,
    origin: TransformOrigin = TransformOrigin.Center,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    val press = remember { Animatable(0f) }
    var normalized by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    this
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val down = awaitPointerEvent(PointerEventPass.Initial)
                        .changes.firstOrNull { it.pressed } ?: continue

                    val bounds = this.size
                    if (bounds.width > 0 && bounds.height > 0) {
                        val p = down.position
                        normalized = Offset(
                            x = ((p.x / bounds.width) * 2f - 1f).coerceIn(-1f, 1f),
                            y = ((p.y / bounds.height) * 2f - 1f).coerceIn(-1f, 1f),
                        )
                        size = bounds
                    }
                    scope.launch { press.animateTo(1f, MochyTiltSpring) }

                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.none { it.pressed }) break
                    }
                    scope.launch { press.animateTo(0f, MochyTiltSpring) }
                }
            }
        }
        .graphicsLayer {
            val t = press.value
            if (t > 0f) {
                val s = 1f - (1f - pressedScale) * t
                scaleX = s
                scaleY = s
                rotationX = -normalized.y * maxTilt * t
                rotationY = normalized.x * maxTilt * t
                cameraDistance = (size.width.takeIf { it > 0 }?.toFloat() ?: 1000f) * 3f
                transformOrigin = origin
            }
        }
}

private object MochyRemoteFocus : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        MochyRemoteFocusNode(interactionSource)

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = javaClass.hashCode()
}

private class MochyRemoteFocusNode(
    private val interactionSource: InteractionSource,
) : Modifier.Node(), DrawModifierNode {
    private val strength = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                val target = when (interaction) {
                    is FocusInteraction.Focus -> 1f
                    is FocusInteraction.Unfocus -> 0f
                    else -> return@collect
                }
                launch { strength.animateTo(target, tween(if (target > 0f) 120 else 200)) }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val s = strength.value
        if (s <= 0f) return
        val corner = CornerRadius(minOf(size.minDimension / 2f, MochyRemoteFocusCorner.toPx()))
        drawRoundRect(color = Color.White.copy(alpha = 0.16f * s), cornerRadius = corner)
        val stroke = MochyRemoteFocusStroke.toPx()
        drawRoundRect(
            color = Color.White.copy(alpha = 0.85f * s),
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = corner,
            style = Stroke(stroke),
        )
    }
}

@Composable
private fun Modifier.mochyPressBounce(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.88f,
): Modifier {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(interactionSource, pressedScale) {
        var pressed = 0
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    pressed++
                    launch { scale.animateTo(pressedScale, spring(dampingRatio = 1f, stiffness = 1600f)) }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    pressed = (pressed - 1).coerceAtLeast(0)
                    if (pressed == 0) {
                        launch {
                            if (scale.value > pressedScale + 0.03f) scale.animateTo(pressedScale, tween(70))
                            scale.animateTo(1f, spring(dampingRatio = 0.38f, stiffness = 520f))
                        }
                    }
                }
            }
        }
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

private fun DrawScope.drawMochyChromeShadow() {
    val radiusPx = MochyChromeShadowRadius.toPx()
    val spreadPx = MochyChromeShadowSpread.toPx()
    if (radiusPx <= 0f) return
    val left = -spreadPx
    val top = -spreadPx
    val right = size.width + spreadPx
    val bottom = size.height + spreadPx
    val corner = (bottom - top) / 2f
    val shadowColor = MochyChromeShadowColor.toArgb()
    drawIntoCanvas { canvas ->
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = shadowColor
            maskFilter = BlurMaskFilter(radiusPx, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.nativeCanvas.drawRoundRect(left, top, right, bottom, corner, corner, paint)
    }
}

private fun DrawScope.drawMochyChromeOutline(
    topLeft: Offset,
    size: Size,
    cornerRadius: Float,
    alpha: Float = 1f,
    outlineColor: Color = MochyChromeOutlineColor,
) {
    val width = MochyChromeOutlineWidthPx
    val half = width / 2f
    drawRoundRect(
        color = outlineColor,
        topLeft = Offset(topLeft.x + half, topLeft.y + half),
        size = Size(size.width - width, size.height - width),
        cornerRadius = CornerRadius((cornerRadius - half).coerceAtLeast(0f)),
        style = MochyChromeOutlineStroke,
        alpha = alpha,
    )
}

@Composable
private fun MochyFrostedChromeGlass(
    pureBlack: Boolean,
    isLight: Boolean,
    surfaceColor: Color,
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
) {
    val color = when {
        isLight -> surfaceColor
        pureBlack -> Color.Black
        else -> surfaceColor
    }
    val density = LocalDensity.current
    val blurRadiusDp = remember(density) { with(density) { MochyGlassChromeBlurRadiusPx.toDp() } }
    val grainOverlay = Modifier.drawWithContent {
        drawContent()
        drawRect(brush = MochyFrostGrainBrush, alpha = MochyFrostGrainAlpha)
    }

    if (hazeState != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val hazeStyle = remember(color, blurRadiusDp) {
            HazeStyle(
                backgroundColor = color,
                tint = HazeTint(color = color.copy(alpha = MochyFrostTintAlpha)),
                blurRadius = blurRadiusDp,
                noiseFactor = 0f,
            )
        }
        Box(
            modifier = modifier
                .then(grainOverlay)
                .hazeChild(
                    state = hazeState,
                    shape = MochyNavBarShape,
                    style = hazeStyle,
                )
        )
    } else {
        Box(
            modifier = modifier
                .then(grainOverlay)
                .background(color.copy(alpha = MochyFrostTintAlpha))
        )
    }
}

/**
 * Floating frosted pill navigation bar ported directly from realidkroo/Mochy-Music,
 * hosting the app's 5 navigation tabs with exact geometry, grain tint, hairline border,
 * asymmetric stretch pill, drag gesture, 3D press tilt, and tab bounce physics.
 */
@Composable
fun MochyNavigationBar(
    items: List<LiquidGlassNavItem> = LiquidGlassNavItem.defaultNavItems,
    selectedId: String,
    onItemSelected: (LiquidGlassNavItem) -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = LocalHazeState.current,
    onItemReselected: ((LiquidGlassNavItem) -> Unit)? = null,
) {
    val palette = LocalVaultPalette.current
    val florid = com.example.ui.theme.LocalFloridColors.current
    val colorScheme = androidx.compose.material3.MaterialTheme.colorScheme
    val isLight = !florid.isDark
    val pureBlack = !isLight && palette.bg == Color.Black
    val chromeOutlineColor = if (isLight) {
        colorScheme.outlineVariant
    } else if (pureBlack) {
        MochyChromeOutlineColor
    } else {
        colorScheme.outlineVariant.copy(alpha = 0.65f)
    }
    val pillHighlightColor = colorScheme.primary.copy(alpha = if (isLight) 0.16f else 0.22f)
    val selectedIndex by remember(selectedId, items) {
        derivedStateOf {
            items.indexOfFirst { it.id.equals(selectedId, ignoreCase = true) }
        }
    }
    val tabCount = items.size
    val pill = rememberMochyNavPill(selectedIndex)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 24.dp, vertical = 8.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        // Lock inner layout to LTR so pointer x-coordinate slot math always matches visual tab order.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Box(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .height(MochyNavBarHeight)
                    .mochyPress3D(maxTilt = 4f, pressedScale = 0.985f)
                    .drawBehind { drawMochyChromeShadow() }
                    .clip(MochyNavBarShape)
                    .drawWithContent {
                        drawContent()
                        drawMochyChromeOutline(
                            Offset.Zero,
                            size,
                            cornerRadius = size.height / 2f,
                            outlineColor = chromeOutlineColor,
                        )
                    }
            ) {
                MochyFrostedChromeGlass(
                    pureBlack = pureBlack,
                    isLight = isLight,
                    surfaceColor = if (isLight) colorScheme.surfaceContainerHigh else colorScheme.surfaceContainer,
                    hazeState = hazeState,
                    modifier = Modifier.fillMaxSize(),
                )

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = MochyNavRowPadding)
                        .mochyNavHighlight(pill, tabCount, highlightColor = pillHighlightColor)
                        .mochyNavPillDrag(pill, tabCount, selectedIndex) { index ->
                            items.getOrNull(index)?.let { item ->
                                if (index == selectedIndex) {
                                    onItemReselected?.invoke(item)
                                } else {
                                    onItemSelected(item)
                                }
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items.forEach { item ->
                        val isSelected = item.id.equals(selectedId, ignoreCase = true)
                        MochyNavTab(
                            item = item,
                            isSelected = isSelected,
                            onClick = {
                                if (isSelected) {
                                    onItemReselected?.invoke(item)
                                } else {
                                    onItemSelected(item)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.MochyNavTab(
    item: LiquidGlassNavItem,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val lit = animateFloatAsState(
        targetValue = if (isSelected) 1f else 0f,
        animationSpec = tween(200),
        label = "mochy_nav_tab_lit",
    )
    val titleText = if (item.titleRes != 0) stringResource(id = item.titleRes) else item.title
    val baseIconSize = if (item.id == "home") 22.dp else 24.dp
    val iconWidth = baseIconSize * item.iconOpticalWidthScale
    val iconHeight = baseIconSize * item.iconOpticalHeightScale

    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .semantics {
                role = Role.Tab
                selected = isSelected
                contentDescription = titleText
            }
            .testTag("nav_item_${item.id}")
            .mochyPressBounce(interactionSource, pressedScale = 0.85f)
            .clickable(
                interactionSource = interactionSource,
                indication = MochyRemoteFocus,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        val brandRes = item.brandIconRes
        val iconRole = item.iconRole
        val colorScheme = androidx.compose.material3.MaterialTheme.colorScheme
        val activeTint = colorScheme.primary
        val inactiveTint = colorScheme.onSurfaceVariant
        val brandTint = androidx.compose.animation.animateColorAsState(
            targetValue = if (isSelected) activeTint else inactiveTint,
            animationSpec = tween(200),
            label = "mochy_nav_brand_tint",
        ).value
        if (brandRes != null) {
            Icon(
                painter = painterResource(id = brandRes),
                contentDescription = null,
                tint = brandTint,
                modifier = Modifier
                    .size(width = iconWidth, height = iconHeight)
                    .graphicsLayer {
                        val value = lit.value
                        alpha = MochyUnlitIconAlpha + (1f - MochyUnlitIconAlpha) * value
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
            )
        } else if (iconRole != null) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = appIcon(iconRole, isActive = false),
                    contentDescription = null,
                    tint = inactiveTint,
                    modifier = Modifier
                        .size(width = iconWidth, height = iconHeight)
                        .graphicsLayer {
                            alpha = MochyUnlitIconAlpha * (1f - lit.value)
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        },
                )
                Icon(
                    imageVector = appIcon(iconRole, isActive = true),
                    contentDescription = null,
                    tint = activeTint,
                    modifier = Modifier
                        .size(width = iconWidth, height = iconHeight)
                        .graphicsLayer {
                            alpha = lit.value
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        },
                )
            }
        }
    }
}
