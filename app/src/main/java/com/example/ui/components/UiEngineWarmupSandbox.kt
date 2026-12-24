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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.Coil
import com.example.AppMemoryGuard
import com.example.R
import com.example.data.local.entity.SettingsEntity
import com.example.network.NetworkClient
import com.example.ui.components.glass.MochyFrostGrainBrush
import com.example.ui.theme.LexendFontFamily
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.AppIconStyle
import com.example.ui.theme.icons.AppIcons
import com.example.ui.theme.icons.LocalAppIconStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
 * Yields two VSYNC frames BEFORE doing any background or GPU warmup work so the splash emblem
 * always renders immediately with zero black/stalled frame:
 * 1. Updates [AppMotion] using the latest emitted settings after frame 2.
 * 2. Pre-builds icons once (all icons when healthy, core subset when memory-constrained)
 *    plus lightweight singletons (`okHttpClient`, Coil `ImageLoader`).
 * 3. Warms primary `LexendFontFamily` weights via `TextMeasurer` (ASCII/digits only).
 * 4. Runs a 2-frame lightweight gradient/border/grain draw pass on the UI thread using the
 *    active theme accent — no dead edge-effect modifier, no off-thread Bitmap/RenderEffect creation.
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
    val accent = LocalAccentColor.current
    val textMeasurer = rememberTextMeasurer()
    val latestOnProgress by rememberUpdatedState(onProgressUpdate)
    val latestOnComplete by rememberUpdatedState(onWarmupComplete)
    val latestSettings by rememberUpdatedState(settings)
    val latestIconStyle by rememberUpdatedState(activeIconStyle)
    val isMemoryConstrained by AppMemoryGuard.isMemoryConstrained.collectAsStateWithLifecycle()
    val shouldRunGpuWarmup = !isReducedMotion && !isMemoryConstrained
    var renderGpuWarmup by remember { mutableStateOf(false) }

    if (renderGpuWarmup) {
        UnderCurtainSafeShaderWarmupNode(accentColor = accent)
    }

    LaunchedEffect(Unit) {
        // Yield 2 VSYNC frames FIRST so the splash emblem paints cleanly before any warmup runs
        withFrameNanos { }
        withFrameNanos { }

        val resolvedSettings = latestSettings
        val resolvedIconStyle = latestIconStyle
        val stageUiLabel = context.getString(R.string.loading_stage_ui)
        val stageAssetsLabel = context.getString(R.string.loading_stage_assets)
        val stageShadersLabel = context.getString(R.string.loading_stage_shaders)

        AppMotion.updateDurationMs(resolvedSettings.animationDurationMs)
        latestOnProgress(0.58f, stageUiLabel)

        // Stage 1: Build icons ONCE (avoid duplicating core icons inside all icons) + lightweight singletons
        withContext(Dispatchers.Default) {
            if (AppMemoryGuard.isMemoryConstrained.value) {
                prewarmCoreAppIcons(resolvedIconStyle)
            } else {
                prewarmAllAppIcons(resolvedIconStyle)
            }
            prewarmLightweightLibraries(
                context = context,
                allowShaderPrebuild = false
            )
        }
        latestOnProgress(0.68f, stageAssetsLabel)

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
        latestOnProgress(0.80f, stageShadersLabel)

        // Stage 3: Safe 2-frame shader/blur warmup on UI thread so HWUI flushes compiled shaders cleanly
        if (shouldRunGpuWarmup && !AppMemoryGuard.isMemoryConstrained.value) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { HeroWipeBlurCache.get(18f) }
            }
            renderGpuWarmup = true
            withFrameNanos { }
            withFrameNanos { }
            renderGpuWarmup = false
        }

        // Allow 1 final VSYNC frame for composed shell layout settlement
        withFrameNanos { }
        latestOnProgress(0.92f, stageShadersLabel)
        latestOnComplete()
    }
}

@Composable
private fun UnderCurtainSafeShaderWarmupNode(accentColor: Color) {
    val grainBrush = remember { runCatching { MochyFrostGrainBrush }.getOrNull() }
    val linearBrush = remember(accentColor) {
        Brush.linearGradient(
            colors = listOf(accentColor, Color.White, Color.Transparent)
        )
    }
    val radialBrush = remember(accentColor) {
        Brush.radialGradient(
            colors = listOf(Color.White, accentColor, Color.Transparent)
        )
    }

    Box(
        modifier = Modifier
            .size(48.dp)
            .graphicsLayer { alpha = 0.02f }
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(linearBrush)
                .clip(RoundedCornerShape(16.dp))
                .vaultDialogTopGlow(baseColor = Color.White, cornerRadius = 16.dp)
        )
        Canvas(modifier = Modifier.size(48.dp)) {
            drawRoundRect(
                brush = radialBrush,
                size = Size(size.width, size.height),
                cornerRadius = CornerRadius(12f, 12f)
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
 * Initializes strictly lightweight in-memory singletons needed right away without firing
 * network calls, spawning WebView processes, or eagerly initializing unused libraries.
 */
internal fun prewarmLightweightLibraries(
    context: Context,
    allowShaderPrebuild: Boolean
) {
    runCatching {
        NetworkClient.okHttpClient
        NetworkClient.graphqlClient
    }
    runCatching {
        Coil.imageLoader(context.applicationContext)
    }
    if (allowShaderPrebuild) {
        runCatching { MochyFrostGrainBrush }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { HeroWipeBlurCache.get(18f) }
        }
    }
}
