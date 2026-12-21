package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

data class SceneCoverRevealState(
    val alpha: Float,
    val scale: Float
)

/**
 * Unified GPU-friendly cover reveal state providing smooth fade + subtle zoom-in settle
 * from the shimmer placeholder. Starts from 0f using [Animatable] so images always animate
 * cleanly on reveal — even when served instantaneously from Coil's memory cache.
 */
@Composable
fun rememberSceneCoverRevealState(
    isImageLoaded: Boolean,
    isImageError: Boolean = false,
    wasMemoryCacheHit: Boolean = false,
    @Suppress("UNUSED_PARAMETER") label: String = "scene_cover_reveal"
): SceneCoverRevealState {
    val isVisible = isImageLoaded && !isImageError
    val startScale = if (wasMemoryCacheHit) 0.975f else 0.962f
    val alphaAnim = remember { Animatable(0f) }
    val scaleAnim = remember { Animatable(startScale) }

    LaunchedEffect(isVisible) {
        if (isVisible) {
            val spec = if (wasMemoryCacheHit) {
                tween<Float>(
                    durationMillis = AppMotion.DefaultDurationMs.coerceAtMost(280),
                    easing = AppMotion.SmoothEaseOut
                )
            } else {
                AppMotion.DefaultFloatSpec
            }
            coroutineScope {
                launch { alphaAnim.animateTo(1f, animationSpec = spec) }
                launch { scaleAnim.animateTo(1f, animationSpec = spec) }
            }
        } else {
            alphaAnim.snapTo(0f)
            scaleAnim.snapTo(startScale)
        }
    }
    return SceneCoverRevealState(alpha = alphaAnim.value, scale = scaleAnim.value)
}

/**
 * State-backed reveal alpha so callers can read [State.value] strictly inside `Modifier.graphicsLayer`
 * without recomposing surrounding card/row trees on animation frames. Always animates from 0f -> 1f
 * even on memory-cache hits.
 */
@Composable
fun rememberSceneCoverRevealAlphaState(
    isImageLoaded: Boolean,
    isImageError: Boolean = false,
    wasMemoryCacheHit: Boolean = false,
    @Suppress("UNUSED_PARAMETER") label: String = "scene_cover_reveal_alpha"
): State<Float> {
    val isVisible = isImageLoaded && !isImageError
    val alphaAnim = remember { Animatable(0f) }

    LaunchedEffect(isVisible) {
        if (isVisible) {
            val spec = if (wasMemoryCacheHit) {
                tween<Float>(
                    durationMillis = AppMotion.DefaultDurationMs.coerceAtMost(280),
                    easing = AppMotion.SmoothEaseOut
                )
            } else {
                AppMotion.DefaultFloatSpec
            }
            alphaAnim.animateTo(1f, animationSpec = spec)
        } else {
            alphaAnim.snapTo(0f)
        }
    }
    return alphaAnim.asState()
}

/**
 * Unified cover reveal alpha that dissolves smoothly over its skeleton shimmer layer,
 * always animating from 0f -> 1f even when the image is already cached in memory.
 */
@Composable
fun rememberSceneCoverRevealAlpha(
    isImageLoaded: Boolean,
    isImageError: Boolean = false,
    wasMemoryCacheHit: Boolean = false,
    label: String = "scene_cover_reveal_alpha"
): Float {
    return rememberSceneCoverRevealAlphaState(
        isImageLoaded = isImageLoaded,
        isImageError = isImageError,
        wasMemoryCacheHit = wasMemoryCacheHit,
        label = label
    ).value
}

/**
 * Adaptive Skeleton Modifier tuned for Dark, AMOLED, and Light themes
 */
@Composable
fun Modifier.adaptiveSkeleton(
    shape: Shape = RoundedCornerShape(8.dp),
    enabled: Boolean = true
): Modifier {
    val cardColor = MaterialTheme.colorScheme.surfaceContainer
    val skeletonColor = MaterialTheme.colorScheme.surfaceContainerHigh
    if (!enabled) {
        return this
            .clip(shape)
            .background(cardColor)
    }
    val transition = rememberInfiniteTransition(label = "adaptive_skeleton_anim")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "skeleton_alpha"
    )
    return this
        .clip(shape)
        .background(skeletonColor.copy(alpha = alpha))
}
