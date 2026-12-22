package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.local.entity.SettingsEntity
import com.example.ui.components.AppMotion
import com.example.ui.components.UiEngineWarmupSandbox
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.appScreenBackground
import com.example.ui.theme.LocalVaultPalette

private val BrandCobaltGlow = Color(0xFF4F6BFF)

private data class SplashMetrics(
    val iconSize: Dp,
    val cornerRadius: Dp,
    val haloRadiusMultiplier: Float,
    val barGap: Dp,
    val progressWidth: Dp,
    val progressHeight: Dp,
    val labelGap: Dp,
    val labelSize: TextUnit
)

/**
 * Clean, centered startup screen matching the minimal reference layout:
 * - Centered rounded app icon with a tight, subtle radial halo directly behind it.
 * - Sleek horizontal pill progress bar centered underneath the icon.
 * - Single muted stage status label directly underneath the progress bar.
 *
 * Guarantees:
 * - Immediately visible on Frame 0 (no empty dark/black launch delay).
 * - Preserves `UiEngineWarmupSandbox`, zero-leak passcode gating, warm-start 0ms bypass,
 *   reduced-motion support, and zero recompositions per frame during transitions.
 */
@Composable
fun LoadingScreen(
    progress: Float,
    stageLabel: String,
    settings: SettingsEntity,
    modifier: Modifier = Modifier,
    showSplashVisuals: Boolean = true,
    isReducedMotion: Boolean = false,
    isBlockingInput: Boolean = true,
    exitProgressProvider: () -> Float = { 0f },
    onWarmupProgress: (Float, String) -> Unit = { _, _ -> },
    onWarmupComplete: () -> Unit = {}
) {
    val palette = LocalVaultPalette.current
    val accent = LocalAccentColor.current
    val bgLuminance = remember(palette.bg) { palette.bg.luminance() }
    val isLight = bgLuminance > 0.45f
    val isAmoled = bgLuminance < 0.005f

    val haloColor = remember(accent, isLight) {
        lerp(BrandCobaltGlow, if (isLight) accent else Color.White, 0.28f)
    }

    // Intercept Back only while startup is actively gating content; release immediately as exit starts
    BackHandler(enabled = isBlockingInput) {}

    val inputGuardModifier = if (isBlockingInput) {
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                }
            }
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("loading_screen_root")
            .then(inputGuardModifier)
    ) {
        // Warmup bridge (icons, lightweight singletons, fonts, and safe post-frame shader pass)
        if (isBlockingInput && showSplashVisuals) {
            UiEngineWarmupSandbox(
                settings = settings,
                isReducedMotion = isReducedMotion,
                onProgressUpdate = onWarmupProgress,
                onWarmupComplete = onWarmupComplete
            )
        }

        // Fast-path solid curtain for warm start / Activity recreation (zero splash replay)
        if (!showSplashVisuals) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = (1f - exitProgressProvider()).coerceIn(0f, 1f)
                    }
                    .appScreenBackground(palette.bg)
            )
            return@Box
        }

        val emblemScale = remember { Animatable(if (isReducedMotion) 1f else 0.96f) }
        LaunchedEffect(isReducedMotion) {
            if (!isReducedMotion) {
                emblemScale.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = 340f
                    )
                )
            }
        }

        val animatedProgressState = animateFloatAsState(
            targetValue = progress.coerceIn(0.06f, 1f),
            animationSpec = tween(
                durationMillis = if (isReducedMotion) 1 else 220,
                easing = AppMotion.SmoothEaseOut
            ),
            label = "splash_progress_fill"
        )

        val resolvedStageText = stageLabel.ifBlank {
            stringResource(R.string.loading_stage_preparing)
        }

        val trackColor = if (isLight) {
            Color.Black.copy(alpha = 0.10f)
        } else {
            Color.White.copy(alpha = 0.16f)
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val exitP = exitProgressProvider().coerceIn(0f, 1f)
                    val curtainFade = ((exitP - 0.10f) / 0.90f).coerceIn(0f, 1f)
                    alpha = 1f - curtainFade
                }
                .drawBehind {
                    drawRect(color = palette.bg)
                }
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 32.dp)
        ) {
            val metrics = remember(maxWidth, maxHeight) {
                when {
                    maxHeight < 520.dp -> SplashMetrics(
                        iconSize = 72.dp,
                        cornerRadius = 17.dp,
                        haloRadiusMultiplier = 1.05f,
                        barGap = 22.dp,
                        progressWidth = 180.dp,
                        progressHeight = 3.5.dp,
                        labelGap = 10.dp,
                        labelSize = 13.sp
                    )
                    maxWidth >= 600.dp && maxHeight >= 700.dp -> SplashMetrics(
                        iconSize = 108.dp,
                        cornerRadius = 25.dp,
                        haloRadiusMultiplier = 1.15f,
                        barGap = 34.dp,
                        progressWidth = 264.dp,
                        progressHeight = 4.5.dp,
                        labelGap = 16.dp,
                        labelSize = 15.sp
                    )
                    else -> SplashMetrics(
                        iconSize = 92.dp,
                        cornerRadius = 21.dp,
                        haloRadiusMultiplier = 1.12f,
                        barGap = 30.dp,
                        progressWidth = 224.dp,
                        progressHeight = 4.dp,
                        labelGap = 14.dp,
                        labelSize = 14.5.sp
                    )
                }
            }

            val density = LocalDensity.current
            val targetIconPx = with(density) { metrics.iconSize.roundToPx() }
            val exitShiftPx = with(density) { 8.dp.toPx() }

            val fullIconBitmap = rememberDownsampledIconBitmap(
                resId = R.drawable.ic_app_icon_full,
                targetPx = targetIconPx,
                opaqueRgb565 = false
            )

            // Centered cluster: rounded app icon with tight soft halo + progress bar + stage label
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val exitP = exitProgressProvider().coerceIn(0f, 1f)
                        val s = 1f + (0.04f * exitP)
                        scaleX = s
                        scaleY = s
                        translationY = -exitShiftPx * exitP
                        alpha = (1f - exitP * 1.35f).coerceIn(0f, 1f)
                    }
            ) {
                val iconShape = RoundedCornerShape(metrics.cornerRadius)

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(metrics.iconSize)
                        .testTag("splash_emblem")
                        .graphicsLayer {
                            val s = emblemScale.value
                            scaleX = s
                            scaleY = s
                        }
                        .drawBehind {
                            val haloRadius = size.maxDimension * metrics.haloRadiusMultiplier
                            val center = Offset(size.width * 0.5f, size.height * 0.5f)
                            val peakAlpha = when {
                                isLight -> 0.16f
                                isAmoled -> 0.22f
                                else -> 0.20f
                            }
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colorStops = arrayOf(
                                        0.0f to haloColor.copy(alpha = peakAlpha),
                                        0.48f to haloColor.copy(alpha = peakAlpha * 0.45f),
                                        0.78f to haloColor.copy(alpha = peakAlpha * 0.10f),
                                        1.0f to Color.Transparent
                                    ),
                                    center = center,
                                    radius = haloRadius
                                ),
                                radius = haloRadius,
                                center = center
                            )
                        }
                        .clip(iconShape)
                        .background(BrandCobaltGlow)
                ) {
                    if (fullIconBitmap != null) {
                        Image(
                            bitmap = fullIconBitmap,
                            contentDescription = stringResource(R.string.loading_logo_content_description),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Image(
                            painter = painterResource(id = R.drawable.ic_app_icon_full),
                            contentDescription = stringResource(R.string.loading_logo_content_description),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                Spacer(modifier = Modifier.height(metrics.barGap))

                Canvas(
                    modifier = Modifier
                        .width(metrics.progressWidth)
                        .height(metrics.progressHeight)
                        .clip(CircleShape)
                        .testTag("loading_progress_bar")
                ) {
                    val radius = CornerRadius(size.height / 2f, size.height / 2f)
                    drawRoundRect(color = trackColor, cornerRadius = radius)
                    val fillW = (size.width * animatedProgressState.value).coerceIn(size.height, size.width)
                    drawRoundRect(
                        color = accent,
                        size = Size(fillW, size.height),
                        cornerRadius = radius
                    )
                }

                Spacer(modifier = Modifier.height(metrics.labelGap))

                AnimatedContent(
                    targetState = resolvedStageText,
                    transitionSpec = {
                        fadeIn(tween(if (isReducedMotion) 1 else 160)) togetherWith
                            fadeOut(tween(if (isReducedMotion) 1 else 120))
                    },
                    label = "loading_stage_label_transition"
                ) { labelText ->
                    Text(
                        text = labelText,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = metrics.labelSize,
                            lineHeight = (metrics.labelSize.value + 4f).sp,
                            fontWeight = FontWeight.Normal,
                            letterSpacing = 0.15.sp
                        ),
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("loading_stage_label")
                    )
                }
            }
        }
    }
}

/**
 * Decodes a `drawable-nodpi` bitmap downsampled to the smallest power-of-two factor covering
 * [targetPx], avoiding multi-megabyte full-resolution allocations during splash.
 */
@Composable
private fun rememberDownsampledIconBitmap(
    @DrawableRes resId: Int,
    targetPx: Int,
    opaqueRgb565: Boolean
): ImageBitmap? {
    val context = LocalContext.current
    val safeTarget = targetPx.coerceIn(64, 512)
    return remember(resId, safeTarget, opaqueRgb565) {
        runCatching {
            val resources = context.resources
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeResource(resources, resId, bounds)
            val srcMin = minOf(bounds.outWidth, bounds.outHeight)
            if (srcMin <= 0) return@runCatching null
            var sampleSize = 1
            while ((srcMin / (sampleSize * 2)) >= safeTarget) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = if (opaqueRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                inScaled = false
            }
            BitmapFactory.decodeResource(resources, resId, decodeOpts)?.asImageBitmap()
        }.getOrNull()
    }
}
