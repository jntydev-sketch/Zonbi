package com.example.ui.components

import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal val HeroWipeSlideEasing = CubicBezierEasing(0.32f, 0f, 0.15f, 1f)
internal const val HERO_WIPE_SLIDE_MILLIS = 1150
internal const val HERO_WIPE_CURVE_TRANSITION_MS = 260

internal const val HERO_PAGE_MEDIA_TRAVEL = 0.18f
private const val HERO_PAGE_TEXT_TRAVEL = 0.42f
private const val HERO_PAGE_WIPE_FEATHER = 0.55f
private const val HERO_PAGE_WIPE_TRAIL = 0.25f
private val HeroPageSwitchBlur = 18.dp
private const val HERO_PAGE_WIPE_CURVE_REACH = 0.6f
private const val HERO_PAGE_WIPE_FLAT = 0.04f
private const val HERO_PAGE_WIPE_SETTLED = 0.001f
private const val HERO_PAGE_WIPE_HIDDEN = 0.999f

// 6-stop smoothstep curve (3t^2 - 2t^3) so the wipe edge has no hard crease where it meets solid fill.
private val HeroFeatherEase = floatArrayOf(0f, 0.104f, 0.352f, 0.648f, 0.896f, 1f)

/** Signed distance of [page] from the settled position: 0 on screen, +1 one page ahead. */
internal fun PagerState.heroOffsetOf(page: Int): Float =
    (page - currentPage) - currentPageOffsetFraction

/**
 * Feathered wipe transition with optional swipe-driven arc curvature and downscaled motion blur.
 * At rest the page draws directly with no offscreen layer; while transitioning it records into a
 * [GraphicsLayer] and renders a sibling masked and blurred pass.
 */
@Composable
internal fun HeroPageWipe(
    pageOffset: () -> Float,
    curve: () -> Float,
    blurEnabled: Boolean,
    lowQualityBlur: Boolean,
    layoutSign: Float,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val blurPx = if (blurEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        with(LocalDensity.current) { HeroPageSwitchBlur.toPx() }
    } else {
        0f
    }
    val pageLayer = rememberGraphicsLayer()
    val sourceEdge = remember { HeroPageWipeEdge() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val d = pageOffset()
                translationX = -d * size.width * layoutSign
                alpha = if (abs(d) >= HERO_PAGE_WIPE_HIDDEN) 0f else 1f
            }
            .then(modifier)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .drawWithContent {
                    if (size.width >= 1f && size.height >= 1f &&
                        sourceEdge.update(pageOffset(), size, curve(), blurPx)
                    ) {
                        pageLayer.record { this@drawWithContent.drawContent() }
                    } else {
                        drawContent()
                    }
                },
            content = content
        )
        HeroPageWipeCopy(
            pageLayer = pageLayer,
            pageOffset = pageOffset,
            curve = curve,
            blurPx = blurPx,
            lowQualityBlur = lowQualityBlur
        )
    }
}

/**
 * Foreground overlay drift (logo and action button) moving further than the media and fading out
 * before the midpoint so outgoing and incoming overlays never collide.
 */
internal fun Modifier.heroPageTextDrift(
    pageOffset: () -> Float,
    layoutSign: Float
): Modifier = graphicsLayer {
    val d = pageOffset()
    translationX = d * size.width * (HERO_PAGE_TEXT_TRAVEL + HERO_PAGE_MEDIA_TRAVEL) * layoutSign
    alpha = (1f - abs(d) * 1.9f).coerceIn(0f, 1f)
}

/** Tactile squish-and-rebound spring used on the Hero action pill without shrinking its touch target. */
@Composable
internal fun Modifier.heroPressBounce(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.88f
): Modifier {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(interactionSource, pressedScale) {
        var pressed = 0
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    pressed++
                    launch {
                        scale.animateTo(
                            targetValue = pressedScale,
                            animationSpec = spring(dampingRatio = 1f, stiffness = 1600f)
                        )
                    }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    pressed = (pressed - 1).coerceAtLeast(0)
                    if (pressed == 0) {
                        launch {
                            if (scale.value > pressedScale + 0.03f) {
                                scale.animateTo(pressedScale, tween(durationMillis = 70))
                            }
                            scale.animateTo(
                                targetValue = 1f,
                                animationSpec = spring(dampingRatio = 0.38f, stiffness = 520f)
                            )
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

private class HeroPageWipeEdge {
    var incoming = false
    var centerX = 0f
    var centerY = 0f
    var inner = 0f
    var outer = 0f
    var blur = 0f

    fun update(d: Float, size: Size, curve: Float, blurPx: Float): Boolean {
        val a = abs(d)
        if (a < HERO_PAGE_WIPE_SETTLED || a >= HERO_PAGE_WIPE_HIDDEN) return false
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return false

        val feather = w * HERO_PAGE_WIPE_FEATHER
        // Both pages in a pair agree on progress [0..1] regardless of swipe direction.
        val progress = if (d > 0f) 1f - d else -d
        val off = w * HERO_PAGE_WIPE_CURVE_REACH / curve.coerceIn(HERO_PAGE_WIPE_FLAT, 1f)
        centerX = w + off
        centerY = h / 2f

        val from = off - feather
        val to = hypot(centerX, centerY)
        val r = from + (to - from) * progress
        incoming = d > 0f
        if (incoming) {
            inner = r
            outer = r + feather
        } else {
            inner = r - feather * HERO_PAGE_WIPE_TRAIL
            outer = inner + feather
        }
        if (outer <= 0f) return false
        blur = a * blurPx

        val erases = if (incoming) inner < to else outer > off
        return erases || blur > 0.5f
    }
}

private class HeroWipeFullSize {
    var width = 0
    var height = 0
}

@Composable
private fun HeroPageWipeCopy(
    pageLayer: GraphicsLayer,
    pageOffset: () -> Float,
    curve: () -> Float,
    blurPx: Float,
    lowQualityBlur: Boolean
) {
    val edge = remember { HeroPageWipeEdge() }
    val full = remember { HeroWipeFullSize() }
    val currentPageOffset by rememberUpdatedState(pageOffset)
    val currentCurve by rememberUpdatedState(curve)
    val currentBlurPx by rememberUpdatedState(blurPx)

    val downscale by remember(lowQualityBlur) {
        derivedStateOf {
            val a = abs(currentPageOffset())
            val radius = if (a < HERO_PAGE_WIPE_SETTLED || a >= HERO_PAGE_WIPE_HIDDEN) {
                0f
            } else {
                HeroWipeBlurCache.effectiveRadius(a * currentBlurPx)
            }
            heroWipeBlurDownscale(radius, lowQualityBlur)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        Canvas(
            modifier = Modifier
                .heroWipeDownscaledLayout({ downscale }, full)
                .graphicsLayer {
                    val k = downscale.toFloat()
                    scaleX = k
                    scaleY = k
                    transformOrigin = TransformOrigin(0f, 0f)
                    val a = abs(currentPageOffset())
                    val active = a in HERO_PAGE_WIPE_SETTLED..HERO_PAGE_WIPE_HIDDEN
                    val effective = if (active) HeroWipeBlurCache.effectiveRadius(a * currentBlurPx) else 0f
                    renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && effective > 0.5f) {
                        HeroWipeBlurCache.get(effective / k, Shader.TileMode.CLAMP)
                    } else {
                        null
                    }
                    compositingStrategy = if (active) {
                        CompositingStrategy.Offscreen
                    } else {
                        CompositingStrategy.Auto
                    }
                    clip = true
                }
        ) {
            if (full.width <= 0 || full.height <= 0) return@Canvas
            if (pageLayer.size.width <= 0 || pageLayer.size.height <= 0) return@Canvas
            val fullSize = Size(full.width.toFloat(), full.height.toFloat())
            val k = downscale.toFloat()
            scale(1f / k, 1f / k, pivot = Offset.Zero) {
                if (!edge.update(currentPageOffset(), fullSize, currentCurve(), currentBlurPx)) {
                    return@scale
                }
                val w = fullSize.width
                val h = fullSize.height
                val halfH = h / 2f
                fun fullyInside(radius: Float): Float =
                    if (radius > halfH) min(w, edge.centerX - sqrt(radius * radius - halfH * halfH)) else w

                val left: Float
                val right: Float
                val maskLeft: Float
                val maskRight: Float
                if (edge.incoming) {
                    left = (edge.centerX - edge.outer).coerceAtLeast(0f)
                    right = w
                    maskLeft = left
                    maskRight = fullyInside(edge.inner)
                } else {
                    left = 0f
                    right = fullyInside(edge.inner)
                    maskLeft = (edge.centerX - edge.outer).coerceAtLeast(0f)
                    maskRight = right
                }
                if (right <= left) return@scale

                clipRect(left, 0f, right, h) { drawLayer(pageLayer) }
                if (maskRight > maskLeft) {
                    val center = Offset(edge.centerX, edge.centerY)
                    val stops = if (edge.incoming) {
                        heroFeatherStops(edge.inner / edge.outer, inside = Color.Transparent, outside = Color.Black)
                    } else {
                        heroFeatherStops(edge.inner / edge.outer, inside = Color.Black, outside = Color.Transparent)
                    }
                    drawRect(
                        brush = Brush.radialGradient(*stops, center = center, radius = edge.outer),
                        topLeft = Offset(maskLeft, 0f),
                        size = Size(maskRight - maskLeft, h),
                        blendMode = BlendMode.DstOut
                    )
                }
            }
        }
    }
}

private fun Modifier.heroWipeDownscaledLayout(
    downscale: () -> Int,
    full: HeroWipeFullSize
): Modifier = layout { measurable, constraints ->
    val k = downscale().coerceAtLeast(1)
    val fullWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
    val fullHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else 0
    full.width = fullWidth
    full.height = fullHeight
    val scaledWidth = if (fullWidth > 0) (fullWidth + k - 1) / k else 0
    val scaledHeight = if (fullHeight > 0) (fullHeight + k - 1) / k else 0
    val placeable = measurable.measure(Constraints.fixed(scaledWidth, scaledHeight))
    layout(fullWidth, fullHeight) { placeable.place(0, 0) }
}

private fun heroFeatherStops(start: Float, inside: Color, outside: Color): Array<Pair<Float, Color>> {
    val s = start.coerceIn(0f, 0.999f)
    return Array(HeroFeatherEase.size) { i ->
        val t = i / (HeroFeatherEase.size - 1f)
        (s + (1f - s) * t) to lerp(inside, outside, HeroFeatherEase[i])
    }
}

private fun heroWipeBlurDownscale(effectiveRadius: Float, low: Boolean): Int = when {
    effectiveRadius >= 64f -> 4
    low && effectiveRadius >= 32f -> 4
    effectiveRadius >= 16f -> 2
    low && effectiveRadius >= 2f -> 2
    else -> 1
}

internal object HeroWipeBlurCache {
    private val cache = ConcurrentHashMap<Int, RenderEffect>()
    private val strongSocPrefixes = listOf(
        "sm8350", "sm8450", "sm8475", "sm8550", "sm8635", "sm8650", "sm8750",
        "mt6983", "mt6985", "mt6989", "mt6991"
    )

    val defaultLowQuality: Boolean by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@lazy true
        val soc = Build.SOC_MODEL.lowercase(Locale.ROOT)
        val strong = Build.VERSION.MEDIA_PERFORMANCE_CLASS >= Build.VERSION_CODES.S ||
            strongSocPrefixes.any { soc.startsWith(it) }
        !strong
    }

    fun effectiveRadius(radius: Float): Float =
        if (Build.VERSION.SDK_INT <= 34) radius.coerceAtMost(54f) else radius

    fun get(radius: Float, tileMode: Shader.TileMode = Shader.TileMode.CLAMP): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || radius <= 0.5f) return null
        val clamped = effectiveRadius(radius)
        val quant = when {
            clamped <= 16f -> 0.5f
            clamped <= 32f -> 1.0f
            clamped <= 64f -> 2.0f
            else -> 4.0f
        }
        val step = (clamped / quant).roundToInt().coerceAtLeast(1)
        val key = (step * 100) + (quant * 10).toInt() + tileMode.ordinal
        return cache.computeIfAbsent(key) {
            val r = step * quant
            android.graphics.RenderEffect
                .createBlurEffect(r, r, tileMode)
                .asComposeRenderEffect()
        }
    }
}
