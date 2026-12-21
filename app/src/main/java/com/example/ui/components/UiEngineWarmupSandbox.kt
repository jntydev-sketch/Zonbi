package com.example.ui.components

import android.content.Context
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.Coil
import com.example.AppMemoryGuard
import com.example.data.local.entity.SettingsEntity
import com.example.network.NetworkClient
import com.example.ui.components.glass.MochyFrostGrainBrush
import com.example.ui.theme.LexendFontFamily
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.AppIconStyle
import com.example.ui.theme.icons.AppIcons
import com.example.ui.theme.icons.LocalAppIconStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

private val STARTUP_CORE_ICON_ROLES = listOf(
    AppIconRole.HOME,
    AppIconRole.DIRECTORY,
    AppIconRole.ONLYHAVEN,
    AppIconRole.BOOK_OPEN,
    AppIconRole.SETTINGS,
    AppIconRole.SEARCH,
    AppIconRole.SORT,
    AppIconRole.NOTIFICATION,
    AppIconRole.BOOKMARK,
    AppIconRole.HISTORY,
    AppIconRole.IMAGE,
    AppIconRole.PLAY,
    AppIconRole.MORE_VERT,
    AppIconRole.BACK,
    AppIconRole.HEART,
    AppIconRole.ADD,
    AppIconRole.CLOSE,
    AppIconRole.CHECK,
    AppIconRole.ACTOR,
    AppIconRole.STUDIO,
    AppIconRole.REFRESH,
    AppIconRole.DOWNLOAD_LIST,
    AppIconRole.FIRE
)

private val STARTUP_FONT_WEIGHTS = listOf(
    FontWeight.Normal,
    FontWeight.Medium,
    FontWeight.SemiBold
)

private const val STARTUP_WARMUP_GLYPH_SAMPLE = "Goony 0123456789"

/**
 * Startup UI warmup bridge executed under the opaque cold-start splash curtain.
 *
 * Strictly yields the first two VSYNC frames BEFORE doing any background or GPU warmup work
 * so the splash emblem always renders immediately with zero black/stalled frame:
 * 1. Updates [AppMotion] on the main thread.
 * 2. Pre-builds core [AppIconRole] descriptors first, then remaining icons and lightweight
 *    singletons (OkHttp clients, Coil ImageLoader, Jsoup, shader/blur metadata) on [Dispatchers.Default].
 * 3. Warms primary `LexendFontFamily` weights via `TextMeasurer` (ASCII/digits only to avoid
 *    blocking Frame 0 on system fallback font loading).
 * 4. Runs a single, safe, lightweight gradient/border/grain draw pass AFTER frame 2 — deliberately
 *    avoiding Frame 0 `Haze` self-blur, `RenderEffect`, `CompositingStrategy.Offscreen` + `DstIn`/`DstOut`,
 *    and `ShimmerBrush` infinite transitions that can freeze or black-screen HWUI/emulators.
 */
@Composable
fun UiEngineWarmupSandbox(
    settings: SettingsEntity,
    isReducedMotion: Boolean = false,
    onProgressUpdate: (Float, String) -> Unit = { _, _ -> },
    onWarmupComplete: () -> Unit
) {
    val context = LocalContext.current
    val activeIconStyle = LocalAppIconStyle.current
    val textMeasurer = rememberTextMeasurer()
    val latestOnProgress by rememberUpdatedState(onProgressUpdate)
    val latestOnComplete by rememberUpdatedState(onWarmupComplete)
    val isMemoryConstrained = remember { AppMemoryGuard.isMemoryConstrained.value }
    val shouldRunGpuWarmup = !isReducedMotion && !isMemoryConstrained
    var renderGpuWarmup by remember { mutableStateOf(false) }

    if (renderGpuWarmup) {
        UnderCurtainSafeShaderWarmupNode()
    }

    LaunchedEffect(Unit) {
        // Yield 2 VSYNC frames FIRST so the splash emblem paints cleanly before any warmup runs
        withFrameNanos { }
        withFrameNanos { }

        AppMotion.updateDurationMs(settings.animationDurationMs)

        // Stage 1: Build core icons + lightweight singletons + off-thread grain tile off the main thread
        withContext(Dispatchers.Default) {
            prewarmCoreAppIcons(activeIconStyle)
            prewarmLightweightLibraries(
                context = context,
                allowShaderPrebuild = shouldRunGpuWarmup
            )
            if (!isMemoryConstrained) {
                prewarmAllAppIcons(activeIconStyle)
            }
        }
        latestOnProgress(0.62f, "")

        // Stage 2: Lightweight Lexend glyph shaping for core weights (no heavy fallback scripts)
        runCatching {
            for (weight in STARTUP_FONT_WEIGHTS) {
                textMeasurer.measure(
                    text = STARTUP_WARMUP_GLYPH_SAMPLE,
                    style = TextStyle(
                        fontFamily = LexendFontFamily,
                        fontWeight = weight,
                        fontSize = 14.sp
                    )
                )
            }
        }
        latestOnProgress(0.78f, "")

        // Stage 3: Safe 1-frame shader draw pass AFTER the emblem is already smoothly displayed
        if (shouldRunGpuWarmup) {
            renderGpuWarmup = true
            withFrameNanos { }
            renderGpuWarmup = false
        }

        // Allow 1 final VSYNC frame for composed shell layout settlement
        withFrameNanos { }
        latestOnProgress(0.92f, "")
        latestOnComplete()
    }
}

@Composable
private fun UnderCurtainSafeShaderWarmupNode() {
    val grainBrush = remember { runCatching { MochyFrostGrainBrush }.getOrNull() }
    val linearBrush = remember {
        Brush.linearGradient(
            colors = listOf(Color(0xFF4F6BFF), Color.White, Color.Transparent)
        )
    }
    val radialBrush = remember {
        Brush.radialGradient(
            colors = listOf(Color.White, Color(0xFF4F6BFF), Color.Transparent)
        )
    }
    val pillShape = remember { RoundedCornerShape(12.dp) }

    Box(
        modifier = Modifier
            .size(32.dp)
            .clipToBounds()
            .graphicsLayer { alpha = 0.01f }
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .background(linearBrush)
                .clip(pillShape)
                .cardEdgeEffect(enabled = true, cornerRadiusDp = 12f)
                .vaultDialogTopGlow(baseColor = Color.White, cornerRadius = 12.dp)
        )
        Canvas(modifier = Modifier.size(32.dp)) {
            drawRoundRect(
                brush = radialBrush,
                size = Size(size.width, size.height),
                cornerRadius = CornerRadius(8f, 8f)
            )
            if (grainBrush != null) {
                drawRect(brush = grainBrush, alpha = 0.08f)
            }
        }
    }
}

internal fun prewarmCoreAppIcons(style: AppIconStyle): Int {
    var count = 0
    for (role in STARTUP_CORE_ICON_ROLES) {
        AppIcons.resolve(role = role, style = style, isActive = false)
        AppIcons.resolve(role = role, style = style, isActive = true)
        count += 2
    }
    return count
}

/**
 * Pre-builds all [AppIconRole] lazy vector descriptors (both inactive and active variants)
 * for the active icon style off the main thread so no tab, dialog, or menu stutters on first open.
 */
internal fun prewarmAllAppIcons(style: AppIconStyle): Int {
    var count = 0
    for (role in AppIconRole.entries) {
        AppIcons.resolve(role = role, style = style, isActive = false)
        AppIcons.resolve(role = role, style = style, isActive = true)
        count += 2
    }
    return count
}

/**
 * Initializes lightweight in-memory singletons and class metadata without firing network calls,
 * spawning WebView processes, or loading heavy ML Kit native OCR models.
 */
internal fun prewarmLightweightLibraries(
    context: Context,
    allowShaderPrebuild: Boolean
) {
    runCatching {
        NetworkClient.okHttpClient
        NetworkClient.graphqlClient
        NetworkClient.apiClient
    }
    runCatching {
        Coil.imageLoader(context.applicationContext)
    }
    runCatching {
        Class.forName(Jsoup::class.java.name)
        Class.forName(StudioLogoContrastAnalyzer::class.java.name)
    }
    if (allowShaderPrebuild) {
        runCatching { MochyFrostGrainBrush }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { HeroWipeBlurCache.get(18f) }
        }
    }
}
