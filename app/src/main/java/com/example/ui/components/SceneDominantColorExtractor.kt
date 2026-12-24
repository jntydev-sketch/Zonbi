package com.example.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import com.example.ui.theme.VaultPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Harmonized, high-contrast dominant color palette derived from a scene cover image.
 * Drives both the Scene Details full-screen gradient backdrop and the top header bar.
 */
@Immutable
data class SceneDominantPalette(
    val headerColor: Color,
    val topBackdropColor: Color,
    val midBackdropColor: Color,
    val bottomBackdropColor: Color,
    val surfacePillColor: Color,
    val onContainerColor: Color,
    val onContainerSecondaryColor: Color,
    val isExtracted: Boolean,
    val cardColor: Color = surfacePillColor,
    val chipColor: Color = surfacePillColor,
    val playButtonColor: Color = Color.Black.copy(alpha = 0.55f),
    val onPlayButtonColor: Color = Color.White
)

/**
 * Source image used to extract the dominant color in Scene Details.
 */
enum class DominantColorSource(val id: String, val label: String) {
    POSTER("poster", "Poster"),
    STUDIO_LOGO("studio_logo", "Studio Logo");

    companion object {
        val DEFAULT: DominantColorSource = POSTER

        fun fromId(raw: String?): DominantColorSource {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull { it.id.equals(clean, ignoreCase = true) } ?: DEFAULT
        }
    }
}

/**
 * Lightweight, zero-migration preference holder synced with `startup_prefs_v1`
 * for the Scene Details sub-options under Dominant Color Background.
 */
object SceneDetailsCardStylePreferences {
    private const val PREFS_NAME = "startup_prefs_v1"
    private const val KEY_STAGE_CARDS_ENABLED = "scene_details_stage_cards_style"
    private const val KEY_DOMINANT_COLOR_SOURCE = "scene_details_dominant_color_source"
    private const val KEY_KEEP_STAGE_CARD_PLAYING = "scene_details_keep_stage_card_playing"
    private const val KEY_HIDE_PLAY_BUTTON = "scene_details_hide_play_button"

    private val _stageCardsEnabled = kotlinx.coroutines.flow.MutableStateFlow(false)
    val stageCardsEnabled: kotlinx.coroutines.flow.StateFlow<Boolean> = _stageCardsEnabled

    private val _dominantColorSource = kotlinx.coroutines.flow.MutableStateFlow(DominantColorSource.DEFAULT)
    val dominantColorSource: kotlinx.coroutines.flow.StateFlow<DominantColorSource> = _dominantColorSource

    private val _keepStageCardWhilePlaying = kotlinx.coroutines.flow.MutableStateFlow(false)
    val keepStageCardWhilePlaying: kotlinx.coroutines.flow.StateFlow<Boolean> = _keepStageCardWhilePlaying

    private val _hidePlayButton = kotlinx.coroutines.flow.MutableStateFlow(false)
    val hidePlayButton: kotlinx.coroutines.flow.StateFlow<Boolean> = _hidePlayButton

    @Volatile
    private var hydrated = false

    fun hydrate(context: Context) {
        if (hydrated) return
        synchronized(this) {
            if (hydrated) return
            runCatching {
                val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                _stageCardsEnabled.value = prefs.getBoolean(KEY_STAGE_CARDS_ENABLED, false)
                _dominantColorSource.value = DominantColorSource.fromId(
                    prefs.getString(KEY_DOMINANT_COLOR_SOURCE, null)
                )
                _keepStageCardWhilePlaying.value = prefs.getBoolean(KEY_KEEP_STAGE_CARD_PLAYING, false)
                _hidePlayButton.value = prefs.getBoolean(KEY_HIDE_PLAY_BUTTON, false)
                hydrated = true
            }
        }
    }

    fun setStageCardsEnabled(context: Context, enabled: Boolean) {
        _stageCardsEnabled.value = enabled
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_STAGE_CARDS_ENABLED, enabled)
                .apply()
        }
    }

    fun setDominantColorSource(context: Context, source: DominantColorSource) {
        _dominantColorSource.value = source
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_DOMINANT_COLOR_SOURCE, source.id)
                .apply()
        }
    }

    fun setKeepStageCardWhilePlaying(context: Context, enabled: Boolean) {
        _keepStageCardWhilePlaying.value = enabled
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_KEEP_STAGE_CARD_PLAYING, enabled)
                .apply()
        }
    }

    fun setHidePlayButton(context: Context, hidden: Boolean) {
        _hidePlayButton.value = hidden
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_HIDE_PLAY_BUTTON, hidden)
                .apply()
        }
    }
}

/**
 * Shared visual tokens replicating the Kentai Episode "Tap to play" stage card style:
 * vertical translucent scrim over the dominant backdrop, crisp subtle hairline rim,
 * and dark translucent pill chips.
 */
object SceneStageCardTokens {
    val CornerRadius = androidx.compose.ui.unit.Dp(20f)
    val BorderWidth = androidx.compose.ui.unit.Dp(1f)

    fun cardBrush(isLight: Boolean): androidx.compose.ui.graphics.Brush =
        if (isLight) {
            androidx.compose.ui.graphics.Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.64f),
                    Color.White.copy(alpha = 0.50f),
                    Color.White.copy(alpha = 0.42f)
                )
            )
        } else {
            androidx.compose.ui.graphics.Brush.verticalGradient(
                colors = listOf(
                    Color.Black.copy(alpha = 0.24f),
                    Color.Black.copy(alpha = 0.38f),
                    Color.Black.copy(alpha = 0.62f)
                )
            )
        }

    fun heroScrimBrush(): androidx.compose.ui.graphics.Brush =
        androidx.compose.ui.graphics.Brush.verticalGradient(
            colors = listOf(
                Color.Black.copy(alpha = 0.18f),
                Color.Black.copy(alpha = 0.36f),
                Color.Black.copy(alpha = 0.72f)
            )
        )

    fun photosetScrimBrush(): androidx.compose.ui.graphics.Brush =
        androidx.compose.ui.graphics.Brush.verticalGradient(
            colors = listOf(
                Color.Black.copy(alpha = 0.10f),
                Color.Black.copy(alpha = 0.22f),
                Color.Black.copy(alpha = 0.56f)
            )
        )

    fun borderColor(isLight: Boolean): Color =
        if (isLight) Color.Black.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.18f)

    fun pillBackgroundColor(isLight: Boolean): Color =
        if (isLight) Color.White.copy(alpha = 0.72f) else Color.Black.copy(alpha = 0.52f)

    fun pillBorderColor(isLight: Boolean): Color =
        if (isLight) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.18f)

    fun bottomFadeColor(isLight: Boolean): Color =
        if (isLight) Color.White.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.68f)
}

/**
 * Lightweight, dependency-free dominant color extractor inspired by perceptual palette quantization.
 * - Decodes at most 48x48 pixels off the main thread from Coil's existing cache.
 * - Deduplicates concurrent extractions for the same URL.
 * - Caches raw extracted ARGB colors in an in-memory [LruCache] so re-opening scenes is instant.
 * - Adapts brightness/saturation cleanly for Dark, AMOLED, and Light themes to preserve legibility.
 */
object SceneDominantColorExtractor {

    private const val SAMPLE_SIZE_PX = 48
    private const val HUE_BINS = 24
    private const val SAT_BINS = 3
    private const val VAL_BINS = 3
    private const val BUCKET_COUNT = HUE_BINS * SAT_BINS * VAL_BINS

    private const val FAILED_URL_TTL_MS = 5 * 60 * 1000L
    private const val MAX_FAILED_CACHE_SIZE = 128

    private class InFlightExtraction(
        val deferred: Deferred<Int?>
    ) {
        val refCount = AtomicInteger(0)
    }

    private val rawColorCache = LruCache<String, Int>(128)
    private val failedUrlTimestamps = ConcurrentHashMap<String, Long>()
    private val inFlightTasks = ConcurrentHashMap<String, InFlightExtraction>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun getCachedColor(url: String): Color? {
        val clean = url.trim()
        if (clean.isEmpty()) return null
        return rawColorCache.get(clean)?.let { Color(it) }
    }

    fun clearMemoryCache() {
        rawColorCache.evictAll()
        failedUrlTimestamps.clear()
    }

    private fun isRecentlyFailed(url: String): Boolean {
        val ts = failedUrlTimestamps[url] ?: return false
        return if (System.currentTimeMillis() - ts < FAILED_URL_TTL_MS) {
            true
        } else {
            failedUrlTimestamps.remove(url, ts)
            false
        }
    }

    private fun recordFailedUrl(url: String) {
        if (failedUrlTimestamps.size >= MAX_FAILED_CACHE_SIZE) {
            val now = System.currentTimeMillis()
            failedUrlTimestamps.entries.removeIf { now - it.value >= FAILED_URL_TTL_MS }
            if (failedUrlTimestamps.size >= MAX_FAILED_CACHE_SIZE) {
                failedUrlTimestamps.clear()
            }
        }
        failedUrlTimestamps[url] = System.currentTimeMillis()
    }

    suspend fun extractColorFromUrl(
        context: Context,
        primaryUrl: String,
        fallbackUrl: String? = null
    ): Color? {
        val candidates = listOfNotNull(
            primaryUrl.trim().takeIf { it.isNotEmpty() },
            fallbackUrl?.trim()?.takeIf { it.isNotEmpty() && it != primaryUrl.trim() }
        )
        if (candidates.isEmpty()) return null

        for (url in candidates) {
            rawColorCache.get(url)?.let { return Color(it) }
            if (isRecentlyFailed(url)) continue
            val result = extractSingleUrl(context.applicationContext, url)
            if (result != null) {
                return Color(result)
            }
        }
        return null
    }

    private suspend fun extractSingleUrl(appContext: Context, url: String): Int? {
        rawColorCache.get(url)?.let { return it }
        if (isRecentlyFailed(url)) return null

        val task = inFlightTasks.compute(url) { _, existing ->
            if (existing != null && existing.deferred.isActive) {
                existing.refCount.incrementAndGet()
                existing
            } else {
                val created = InFlightExtraction(
                    scope.async(start = CoroutineStart.LAZY) {
                        try {
                            val request = ImageRequest.Builder(appContext)
                                .data(url)
                                .size(SAMPLE_SIZE_PX, SAMPLE_SIZE_PX)
                                .precision(Precision.INEXACT)
                                .allowHardware(false)
                                .allowRgb565(false)
                                .memoryCachePolicy(CachePolicy.ENABLED)
                                .diskCachePolicy(CachePolicy.ENABLED)
                                .build()

                            val result = appContext.imageLoader.execute(request)
                            if (result is SuccessResult) {
                                val drawable = result.drawable
                                val bitmap = runCatching {
                                    drawable.toBitmap(
                                        width = drawable.intrinsicWidth.coerceIn(1, SAMPLE_SIZE_PX),
                                        height = drawable.intrinsicHeight.coerceIn(1, SAMPLE_SIZE_PX),
                                        config = Bitmap.Config.ARGB_8888
                                    )
                                }.getOrNull()
                                val extracted = bitmap?.let { extractDominantColorFromBitmap(it) }
                                if (extracted != null) {
                                    rawColorCache.put(url, extracted)
                                    failedUrlTimestamps.remove(url)
                                    extracted
                                } else {
                                    recordFailedUrl(url)
                                    null
                                }
                            } else {
                                recordFailedUrl(url)
                                null
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            recordFailedUrl(url)
                            null
                        } finally {
                            inFlightTasks.remove(url)
                        }
                    }
                )
                created.refCount.incrementAndGet()
                created
            }
        } ?: return null

        task.deferred.start()
        var released = false
        return try {
            withContext(Dispatchers.IO) { task.deferred.await() }
        } catch (ce: CancellationException) {
            if (!released) {
                released = true
                if (task.refCount.decrementAndGet() <= 0) {
                    task.deferred.cancel()
                    inFlightTasks.remove(url, task)
                }
            }
            throw ce
        } finally {
            if (!released) {
                released = true
                task.refCount.decrementAndGet()
            }
        }
    }

    /**
     * Quantizes visible pixels into HSV buckets, favoring chromatic, well-exposed colors near
     * the interior of the frame over black letterboxing, blown highlights, or muddy grays.
     */
    internal fun extractDominantColorFromBitmap(bitmap: Bitmap): Int? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val bucketWeight = FloatArray(BUCKET_COUNT)
        val bucketRed = DoubleArray(BUCKET_COUNT)
        val bucketGreen = DoubleArray(BUCKET_COUNT)
        val bucketBlue = DoubleArray(BUCKET_COUNT)

        val hsv = FloatArray(3)
        var fallbackRed = 0.0
        var fallbackGreen = 0.0
        var fallbackBlue = 0.0
        var fallbackWeight = 0.0

        val centerX = (width - 1) * 0.5f
        val centerY = (height - 1) * 0.45f
        val maxDistX = centerX.coerceAtLeast(1f)
        val maxDistY = ((height - 1) * 0.55f).coerceAtLeast(1f)

        for (y in 0 until height) {
            val dy = abs(y - centerY) / maxDistY
            for (x in 0 until width) {
                val pixel = pixels[y * width + x]
                val alpha = (pixel ushr 24) and 0xFF
                if (alpha < 180) continue

                val r = (pixel ushr 16) and 0xFF
                val g = (pixel ushr 8) and 0xFF
                val b = pixel and 0xFF

                android.graphics.Color.RGBToHSV(r, g, b, hsv)
                val hue = hsv[0]
                val sat = hsv[1]
                val value = hsv[2]

                // Always track a gentle fallback average in case the cover is monochrome/B&W.
                if (value in 0.08f..0.94f) {
                    val fw = 0.5 + value * 0.5
                    fallbackRed += r * fw
                    fallbackGreen += g * fw
                    fallbackBlue += b * fw
                    fallbackWeight += fw
                }

                // Skip extreme blacks, pure whites, and colorless grays when scoring dominant hue.
                if (value < 0.09f || (value > 0.96f && sat < 0.14f) || sat < 0.10f) continue

                val dx = abs(x - centerX) / maxDistX
                val centerBias = (1.18f - 0.35f * (dx * dx + dy * dy).coerceIn(0f, 1.5f)).coerceAtLeast(0.65f)

                val satBoost = when {
                    sat < 0.22f -> 0.45f
                    sat < 0.78f -> 0.95f + (sat - 0.22f) * 0.95f
                    else -> 1.45f
                }
                val valBoost = when {
                    value < 0.22f -> 0.55f
                    value <= 0.85f -> 1.0f + (1f - abs(value - 0.52f) / 0.34f).coerceIn(0f, 1f) * 0.4f
                    else -> 0.72f
                }
                val weight = centerBias * satBoost * valBoost

                val hBin = ((hue / 360f) * HUE_BINS).toInt().coerceIn(0, HUE_BINS - 1)
                val sBin = (sat * SAT_BINS).toInt().coerceIn(0, SAT_BINS - 1)
                val vBin = (value * VAL_BINS).toInt().coerceIn(0, VAL_BINS - 1)
                val bucket = (hBin * SAT_BINS + sBin) * VAL_BINS + vBin

                bucketWeight[bucket] += weight
                bucketRed[bucket] += r * weight
                bucketGreen[bucket] += g * weight
                bucketBlue[bucket] += b * weight
            }
        }

        var bestBucket = -1
        var bestScore = 0f
        for (i in 0 until BUCKET_COUNT) {
            if (bucketWeight[i] > bestScore) {
                bestScore = bucketWeight[i]
                bestBucket = i
            }
        }

        return if (bestBucket >= 0 && bestScore > 0f) {
            val w = bucketWeight[bestBucket].toDouble()
            val r = (bucketRed[bestBucket] / w).toInt().coerceIn(0, 255)
            val g = (bucketGreen[bestBucket] / w).toInt().coerceIn(0, 255)
            val b = (bucketBlue[bestBucket] / w).toInt().coerceIn(0, 255)
            android.graphics.Color.rgb(r, g, b)
        } else if (fallbackWeight > 0.0) {
            val r = (fallbackRed / fallbackWeight).toInt().coerceIn(0, 255)
            val g = (fallbackGreen / fallbackWeight).toInt().coerceIn(0, 255)
            val b = (fallbackBlue / fallbackWeight).toInt().coerceIn(0, 255)
            android.graphics.Color.rgb(r, g, b)
        } else {
            null
        }
    }

    /**
     * Shapes a raw dominant color into a balanced, contrast-safe atmospheric backdrop
     * + top header palette matching either Dark/AMOLED or Light theme.
     */
    fun buildPalette(
        rawColor: Color,
        themePalette: VaultPalette
    ): SceneDominantPalette {
        val isLight = themePalette.bg.luminance() > 0.5f
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(rawColor.toArgb(), hsv)
        val hue = hsv[0]
        val rawSat = hsv[1]

        val playSat = rawSat.coerceIn(0.32f, 0.85f)
        val playVal = if (isLight) 0.56f else 0.62f
        val playBtn = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, playSat, playVal)))
        val onPlayBtn = if (playBtn.luminance() > 0.42f) Color(0xFF141418) else Color.White

        return if (isLight) {
            val softSat = rawSat.coerceIn(0.10f, 0.36f)
            val headerTint = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, softSat * 0.92f, 0.90f)))
            val topTint = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, softSat, 0.87f)))
            val midTint = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, softSat * 0.65f, 0.94f)))
            val cardTint = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, softSat * 0.45f, 0.99f)))
            val chipTint = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, softSat * 0.72f, 0.93f)))
            SceneDominantPalette(
                headerColor = lerp(themePalette.surface, headerTint, 0.72f),
                topBackdropColor = lerp(themePalette.bg, topTint, 0.78f),
                midBackdropColor = lerp(themePalette.bg, midTint, 0.48f),
                bottomBackdropColor = themePalette.bg,
                surfacePillColor = Color.Black.copy(alpha = 0.055f),
                onContainerColor = themePalette.textPrimary,
                onContainerSecondaryColor = themePalette.textSecondary,
                isExtracted = true,
                cardColor = lerp(Color.White, cardTint, 0.62f),
                chipColor = lerp(themePalette.surface, chipTint, 0.72f),
                playButtonColor = playBtn,
                onPlayButtonColor = onPlayBtn
            )
        } else {
            // Preserve the cover's mood while clamping value & saturation so white text stays crisp.
            val richSat = rawSat.coerceIn(0.24f, 0.68f)
            val headerTone = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, richSat * 0.92f, 0.30f)))
            val topTone = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, richSat, 0.35f)))
            val midTone = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, richSat * 0.85f, 0.20f)))
            val bottomTone = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, richSat * 0.65f, 0.11f)))
            val cardTone = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, richSat * 0.62f, 0.19f)))
            val chipTone = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, richSat * 0.56f, 0.27f)))
            SceneDominantPalette(
                headerColor = headerTone,
                topBackdropColor = topTone,
                midBackdropColor = midTone,
                bottomBackdropColor = lerp(bottomTone, themePalette.bg, 0.35f),
                surfacePillColor = Color.White.copy(alpha = 0.085f),
                onContainerColor = Color(0xFFF6F7FA),
                onContainerSecondaryColor = Color.White.copy(alpha = 0.72f),
                isExtracted = true,
                cardColor = cardTone,
                chipColor = chipTone,
                playButtonColor = playBtn,
                onPlayButtonColor = onPlayBtn
            )
        }
    }
}

/**
 * Remembers and smoothly animates the dominant color backdrop palette for a scene cover URL.
 * When [enabled] is false or before extraction completes, seamlessly uses [themePalette] defaults.
 */
@Composable
fun rememberSceneDominantPalette(
    coverUrl: String?,
    fallbackCoverUrl: String? = null,
    enabled: Boolean,
    themePalette: VaultPalette,
    fallbackPalette: SceneDominantPalette? = null
): SceneDominantPalette {
    val context = LocalContext.current
    val cleanPrimary = coverUrl?.trim().orEmpty()
    val cleanFallback = fallbackCoverUrl?.trim().orEmpty()

    var rawColor by remember(cleanPrimary, cleanFallback, enabled) {
        mutableStateOf(
            if (enabled) {
                SceneDominantColorExtractor.getCachedColor(cleanPrimary)
                    ?: SceneDominantColorExtractor.getCachedColor(cleanFallback)
            } else {
                null
            }
        )
    }

    LaunchedEffect(cleanPrimary, cleanFallback, enabled) {
        if (!enabled) {
            rawColor = null
            return@LaunchedEffect
        }
        val cached = SceneDominantColorExtractor.getCachedColor(cleanPrimary)
            ?: SceneDominantColorExtractor.getCachedColor(cleanFallback)
        if (cached != null) {
            rawColor = cached
            return@LaunchedEffect
        }
        val extracted = SceneDominantColorExtractor.extractColorFromUrl(
            context = context,
            primaryUrl = cleanPrimary,
            fallbackUrl = cleanFallback
        )
        if (extracted != null) {
            rawColor = extracted
        }
    }

    val target = remember(enabled, rawColor, themePalette, fallbackPalette) {
        val extracted = if (enabled) rawColor else null
        when {
            extracted != null -> SceneDominantColorExtractor.buildPalette(extracted, themePalette)
            fallbackPalette != null -> fallbackPalette
            else -> SceneDominantPalette(
                headerColor = themePalette.surface,
                topBackdropColor = themePalette.bg,
                midBackdropColor = themePalette.bg,
                bottomBackdropColor = themePalette.bg,
                surfacePillColor = themePalette.surface.copy(alpha = 0.4f),
                onContainerColor = themePalette.textPrimary,
                onContainerSecondaryColor = themePalette.textSecondary,
                isExtracted = false,
                cardColor = themePalette.cardBg,
                chipColor = themePalette.surface,
                playButtonColor = Color.Black.copy(alpha = 0.55f),
                onPlayButtonColor = Color.White
            )
        }
    }

    if (!enabled) {
        return target
    }

    val colorSpec = remember {
        tween<Color>(durationMillis = 520, easing = AppMotion.SmoothEaseOut)
    }
    val headerColor by animateColorAsState(target.headerColor, colorSpec, label = "dominant_header_color")
    val topColor by animateColorAsState(target.topBackdropColor, colorSpec, label = "dominant_top_color")
    val midColor by animateColorAsState(target.midBackdropColor, colorSpec, label = "dominant_mid_color")
    val bottomColor by animateColorAsState(target.bottomBackdropColor, colorSpec, label = "dominant_bottom_color")
    val surfacePillColor by animateColorAsState(target.surfacePillColor, colorSpec, label = "dominant_pill_color")
    val onContainerColor by animateColorAsState(target.onContainerColor, colorSpec, label = "dominant_on_container")
    val onSecondaryColor by animateColorAsState(target.onContainerSecondaryColor, colorSpec, label = "dominant_on_secondary")
    val cardColor by animateColorAsState(target.cardColor, colorSpec, label = "dominant_card_color")
    val chipColor by animateColorAsState(target.chipColor, colorSpec, label = "dominant_chip_color")
    val playButtonColor by animateColorAsState(target.playButtonColor, colorSpec, label = "dominant_play_button_color")
    val onPlayButtonColor by animateColorAsState(target.onPlayButtonColor, colorSpec, label = "dominant_on_play_button_color")

    return SceneDominantPalette(
        headerColor = headerColor,
        topBackdropColor = topColor,
        midBackdropColor = midColor,
        bottomBackdropColor = bottomColor,
        surfacePillColor = surfacePillColor,
        onContainerColor = onContainerColor,
        onContainerSecondaryColor = onSecondaryColor,
        isExtracted = target.isExtracted,
        cardColor = cardColor,
        chipColor = chipColor,
        playButtonColor = playButtonColor,
        onPlayButtonColor = onPlayButtonColor
    )
}
