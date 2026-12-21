package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal val HORIZONTAL_EDGE_FADE_WIDTH: Dp = 28.dp

/**
 * Smoothstep alpha curve matching [TopEdgeGradientBlurOverlay] so chip edges dissolve cleanly
 * without any abrupt crease where the fade meets solid content.
 */
private val EdgeMaskStops = floatArrayOf(0.00f, 0.22f, 0.48f, 0.74f, 0.90f, 1.00f)
private val EdgeMaskEase = floatArrayOf(0.00f, 0.12f, 0.42f, 0.74f, 0.92f, 1.00f)

/**
 * Applies a scroll-aware horizontal Gradient Mask (true alpha `DstIn` feather) on both sides
 * of a scrollable chip/filter bar (`LazyRow`).
 *
 * - Background-agnostic: works identically over Dark, AMOLED, Light, or translucent glass surfaces.
 * - Scroll-aware: hides the start fade when scrolled to the very beginning and hides the end fade
 *   when scrolled to the very end so edge chips remain razor-sharp at rest.
 * - RTL-safe: mirrors start/end automatically based on [LayoutDirection].
 * - Zero overhead at rest: disables offscreen compositing when neither edge needs fading.
 */
@Composable
internal fun Modifier.horizontalEdgeFadeMask(
    listState: LazyListState,
    fadeWidth: Dp = HORIZONTAL_EDGE_FADE_WIDTH
): Modifier {
    val canScrollStart by remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    val canScrollEnd by remember(listState) {
        derivedStateOf { listState.canScrollForward }
    }
    val startStrength by animateFloatAsState(
        targetValue = if (canScrollStart) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "horizontal_edge_fade_start"
    )
    val endStrength by animateFloatAsState(
        targetValue = if (canScrollEnd) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "horizontal_edge_fade_end"
    )

    val useOffscreen = startStrength > 0.004f || endStrength > 0.004f
    return this
        .graphicsLayer {
            compositingStrategy = if (useOffscreen) {
                CompositingStrategy.Offscreen
            } else {
                CompositingStrategy.Auto
            }
        }
        .drawWithContent {
            drawContent()
            if (!useOffscreen) return@drawWithContent

            val edgePx = fadeWidth.toPx().coerceAtMost(size.width * 0.35f)
            if (edgePx <= 1f) return@drawWithContent

            val isRtl = layoutDirection == LayoutDirection.Rtl
            val leftStrength = if (isRtl) endStrength else startStrength
            val rightStrength = if (isRtl) startStrength else endStrength

            if (leftStrength > 0.004f) {
                val leftStops = Array(EdgeMaskStops.size) { i ->
                    val alpha = 1f - leftStrength * (1f - EdgeMaskEase[i])
                    EdgeMaskStops[i] to Color.Black.copy(alpha = alpha)
                }
                drawRect(
                    brush = Brush.horizontalGradient(
                        colorStops = leftStops,
                        startX = 0f,
                        endX = edgePx
                    ),
                    topLeft = Offset.Zero,
                    size = Size(edgePx, size.height),
                    blendMode = BlendMode.DstIn
                )
            }

            if (rightStrength > 0.004f) {
                val rightStartX = (size.width - edgePx).coerceAtLeast(0f)
                val rightStops = Array(EdgeMaskStops.size) { i ->
                    val t = EdgeMaskStops[i]
                    val ease = EdgeMaskEase[EdgeMaskStops.lastIndex - i]
                    val alpha = 1f - rightStrength * (1f - ease)
                    t to Color.Black.copy(alpha = alpha)
                }
                drawRect(
                    brush = Brush.horizontalGradient(
                        colorStops = rightStops,
                        startX = rightStartX,
                        endX = size.width
                    ),
                    topLeft = Offset(rightStartX, 0f),
                    size = Size(size.width - rightStartX, size.height),
                    blendMode = BlendMode.DstIn
                )
            }
        }
}
