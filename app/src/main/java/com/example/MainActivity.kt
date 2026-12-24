package com.example

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.ImageLoader
import com.example.ui.MainViewModel
import com.example.ui.ScreenState
import com.example.ui.components.AppLockScreen
import com.example.ui.components.AppMotion
import com.example.ui.components.LocalBottomSheetHost
import com.example.ui.components.LocalProfilePreviewHost
import com.example.ui.components.ProfilePreviewOverlayHost
import com.example.ui.components.UnifiedBottomSheetHost
import com.example.ui.components.rememberBottomSheetHostState
import com.example.ui.components.rememberProfilePreviewHostState
import com.example.ui.screens.LoadingScreen
import com.example.ui.screens.MainAppShell
import com.example.ui.theme.GoonyTheme
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.haze
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private data class StartupRenderSlice(
    val progress: Float,
    val stageLabel: String,
    val showSplashVisuals: Boolean,
    val isReducedMotion: Boolean
)

enum class AppRootState {
    LOCKED,
    AUTHENTICATED
}

class MainActivity : ComponentActivity() {
    private val currentIntentState = mutableStateOf<android.content.Intent?>(null)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        currentIntentState.value = intent
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Suppress the animated splash whenever the Activity is recreated from saved state
        if (savedInstanceState != null) {
            com.example.ui.startup.StartupSessionCoordinator.suppressForRecreation()
        }
        val cachedWindowTheme = com.example.ui.startup.StartupSessionCoordinator.resolveCachedWindowTheme(this)
        val animatorScale = com.example.ui.startup.StartupSessionCoordinator.resolveAnimatorDurationScale(this)

        super.onCreate(savedInstanceState)
        currentIntentState.value = intent

        // Match window background to the user's cached palette before Compose draws Frame 0
        window.setBackgroundDrawable(ColorDrawable(cachedWindowTheme.backgroundColorInt))

        // On Android 12+, dismiss the OS splash immediately on first frame so the animated Compose
        // splash takes over seamlessly without a competing fade or double-icon jump.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                splashScreen.setOnExitAnimationListener { splashScreenView ->
                    splashScreenView.setBackgroundColor(cachedWindowTheme.backgroundColorInt)
                    splashScreenView.remove()
                }
            }
        }

        // Pure Transparent Edge-To-Edge matching the cached Light/Dark/Amoled theme contrast
        val initialBarStyle = if (cachedWindowTheme.isLight) {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        } else {
            SystemBarStyle.dark(Color.TRANSPARENT)
        }
        enableEdgeToEdge(
            statusBarStyle = initialBarStyle,
            navigationBarStyle = initialBarStyle
        )

        // Disable system-enforced scrim / contrast behind Status Bar & Navigation Bar on Android 10 (Q) and newer
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        setContent {
            val viewModel: MainViewModel = viewModel()
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val latestIntent by currentIntentState

            val activityLifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(activityLifecycleOwner, viewModel) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_START -> {
                            AppMemoryGuard.onForegroundResumed()
                            viewModel.setAppInForeground(true)
                        }
                        Lifecycle.Event.ON_STOP -> {
                            viewModel.setAppInForeground(false)
                            if (!isChangingConfigurations) {
                                viewModel.flushPendingCloudSyncOnBackground()
                            }
                            val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode
                            viewModel.lockAppOnBackground(
                                isInPipMode = inPip,
                                isChangingConfigurations = isChangingConfigurations
                            )
                        }
                        else -> Unit
                    }
                }
                activityLifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    activityLifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            val initialWarmup = viewModel.startupWarmupState.value
            val startupRenderState by remember(viewModel) {
                viewModel.startupWarmupState
                    .map {
                        StartupRenderSlice(
                            progress = it.progress,
                            stageLabel = it.stageLabel,
                            showSplashVisuals = it.showSplashVisuals,
                            isReducedMotion = it.isReducedMotion
                        )
                    }
                    .distinctUntilChanged()
            }.collectAsStateWithLifecycle(
                initialValue = StartupRenderSlice(
                    progress = initialWarmup.progress,
                    stageLabel = initialWarmup.stageLabel,
                    showSplashVisuals = initialWarmup.showSplashVisuals,
                    isReducedMotion = initialWarmup.isReducedMotion
                )
            )
            val isAppResourcesLoadingState = viewModel.isAppResourcesLoading.collectAsStateWithLifecycle()
            val isAppResourcesLoading = isAppResourcesLoadingState.value
            val isBackendWarmupReady by viewModel.isBackendWarmupReady.collectAsStateWithLifecycle()
            val isAppLocked by viewModel.isAppLocked.collectAsStateWithLifecycle()

            // Keep system bar icon contrast and window background synced with runtime tinted theme modes
            val systemIsDark = androidx.compose.foundation.isSystemInDarkTheme()
            val isAmoledTheme = settings.currentTheme.equals("amoled", ignoreCase = true)
            val isLightTheme = when (settings.currentTheme.lowercase()) {
                "light" -> true
                "system" -> !systemIsDark
                else -> false
            }
            remember(this) {
                com.example.ui.theme.ThemeTintPreferences.hydrate(this)
                true
            }
            val surfaceTintStrength by com.example.ui.theme.ThemeTintPreferences.tintStrength.collectAsStateWithLifecycle()
            LaunchedEffect(settings.currentTheme, settings.accentColorHex, isLightTheme, isAmoledTheme, surfaceTintStrength) {
                val isSystemDynamic = settings.accentColorHex.equals(
                    com.example.ui.theme.MaterialYouColorPresets.SYSTEM_DYNAMIC_ID,
                    ignoreCase = true
                )
                val seedColor = if (isSystemDynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val dynamicScheme = if (isLightTheme) {
                        androidx.compose.material3.dynamicLightColorScheme(this@MainActivity)
                    } else {
                        androidx.compose.material3.dynamicDarkColorScheme(this@MainActivity)
                    }
                    dynamicScheme.primary
                } else {
                    com.example.ui.theme.MaterialYouColorPresets.getAccentPreset(settings.accentColorHex).seedColor
                }
                val resolvedTint = if (isAmoledTheme) {
                    com.example.ui.theme.SurfaceTintStrength.PURE
                } else {
                    surfaceTintStrength
                }
                val resolvedBg = com.example.ui.theme.FloridColorEngine.fromSeed(
                    seedColor = seedColor,
                    isDark = !isLightTheme,
                    tintStrength = resolvedTint
                ).background
                val bgInt = androidx.compose.ui.graphics.Color(
                    resolvedBg.red,
                    resolvedBg.green,
                    resolvedBg.blue,
                    1f
                ).let {
                    android.graphics.Color.rgb(
                        (it.red * 255f + 0.5f).toInt().coerceIn(0, 255),
                        (it.green * 255f + 0.5f).toInt().coerceIn(0, 255),
                        (it.blue * 255f + 0.5f).toInt().coerceIn(0, 255)
                    )
                }
                window.setBackgroundDrawable(ColorDrawable(bgInt))
                com.example.ui.startup.StartupSessionCoordinator.saveWindowBackgroundColor(this@MainActivity, bgInt)
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = isLightTheme
                    isAppearanceLightNavigationBars = isLightTheme
                }
            }

            // Gate deep-link / notification navigation until LoadingScreen is dismissed and unlocked
            LaunchedEffect(latestIntent, isAppResourcesLoading, isAppLocked) {
                if (isAppResourcesLoading || isAppLocked) return@LaunchedEffect
                val activeIntent = latestIntent ?: return@LaunchedEffect
                val startScreen = activeIntent.getStringExtra("start_screen")
                if (startScreen == "settings") {
                    val startSection = activeIntent.getStringExtra("start_section")
                    viewModel.prepareExternalNavigation()
                    viewModel.requestSettingsSection(startSection)
                    viewModel.navigateTo(ScreenState.Settings)
                    activeIntent.removeExtra("start_screen")
                    activeIntent.removeExtra("start_section")
                }
                val openInbox = activeIntent.getBooleanExtra(
                    com.example.data.util.SceneNotificationHelper.EXTRA_OPEN_NOTIFICATIONS_INBOX,
                    false
                )
                val notifId = activeIntent.getStringExtra(com.example.data.util.SceneNotificationHelper.EXTRA_NOTIFICATION_ID)
                val notifSceneId = activeIntent.getStringExtra(com.example.data.util.SceneNotificationHelper.EXTRA_NOTIFICATION_SCENE_ID)
                if (openInbox || !notifId.isNullOrBlank() || !notifSceneId.isNullOrBlank()) {
                    viewModel.handleNotificationIntent(
                        notificationId = notifId,
                        sceneId = notifSceneId,
                        openInbox = openInbox
                    )
                    activeIntent.removeExtra(com.example.data.util.SceneNotificationHelper.EXTRA_OPEN_NOTIFICATIONS_INBOX)
                    activeIntent.removeExtra(com.example.data.util.SceneNotificationHelper.EXTRA_NOTIFICATION_ID)
                    activeIntent.removeExtra(com.example.data.util.SceneNotificationHelper.EXTRA_NOTIFICATION_SCENE_ID)
                }
            }

            // Synchronized zero-recomposition exit choreography driven by a single State<Float>:
            // read strictly inside graphicsLayer/Canvas draw scopes so neither MainActivity nor
            // LoadingScreen recomposes per frame during the reveal.
            val splashExitDurationMs = remember(
                settings.animationDurationMs,
                animatorScale,
                startupRenderState.showSplashVisuals
            ) {
                com.example.ui.startup.StartupSessionCoordinator.computeSplashExitDurationMs(
                    appMotionDurationMs = settings.animationDurationMs,
                    animatorScale = animatorScale,
                    showSplashVisuals = startupRenderState.showSplashVisuals
                )
            }
            val revealProgressState = animateFloatAsState(
                targetValue = if (isAppResourcesLoading) 0f else 1f,
                animationSpec = if (splashExitDurationMs <= 0) {
                    snap()
                } else {
                    tween(durationMillis = splashExitDurationMs, easing = AppMotion.SmoothEaseOut)
                },
                label = "startup_shell_reveal"
            )
            val showSplashOverlay by remember(isAppResourcesLoadingState, revealProgressState) {
                derivedStateOf {
                    isAppResourcesLoadingState.value || revealProgressState.value < 0.998f
                }
            }

            val bottomSheetHostState = rememberBottomSheetHostState()
            val profilePreviewHostState = rememberProfilePreviewHostState()
            val previewBackdropHazeState = androidx.compose.runtime.remember { HazeState() }
            val hasActiveProfilePreview = profilePreviewHostState.hasActiveEntries
            GoonyTheme(
                paletteName = settings.currentTheme,
                accentColorHex = settings.accentColorHex,
                betaTestPrivacy = settings.betaTestPrivacy,
                iconStyle = settings.iconStyle,
                showHeaderIconCircles = settings.showHeaderIconCircles,
                animateThemeChanges = !isAppResourcesLoading
            ) {
                CompositionLocalProvider(
                    LocalBottomSheetHost provides bottomSheetHostState,
                    LocalProfilePreviewHost provides profilePreviewHostState
                ) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.fillMaxSize()) {
                        // Layer 0: Once backend & security passcode verification are complete (isBackendWarmupReady),
                        // pre-compose the verified destination (AppLockScreen or MainAppShell) UNDERNEATH the
                        // opaque LoadingScreen curtain so all 5 tabs complete layout & GPU draw passes before reveal.
                        // Zero-Leak Security Guarantee: MainAppShell is NEVER composed while isAppLocked is true
                        // or before the security gate finishes.
                        if (isBackendWarmupReady || !isAppResourcesLoading) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(
                                        if (isAppResourcesLoading) {
                                            Modifier
                                                .clearAndSetSemantics {}
                                                .focusProperties { canFocus = false }
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .then(
                                        if (hasActiveProfilePreview && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                            Modifier.haze(state = previewBackdropHazeState)
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .graphicsLayer {
                                        val p = revealProgressState.value
                                        if (p < 0.999f && startupRenderState.showSplashVisuals) {
                                            val s = 0.985f + (0.015f * p)
                                            scaleX = s
                                            scaleY = s
                                        }
                                    }
                            ) {
                                AnimatedContent(
                                    targetState = if (isAppLocked) AppRootState.LOCKED else AppRootState.AUTHENTICATED,
                                    transitionSpec = {
                                        if (initialState == AppRootState.LOCKED && targetState == AppRootState.AUTHENTICATED) {
                                            (AppMotion.DefaultFadeIn +
                                                scaleIn(initialScale = 0.96f, animationSpec = AppMotion.DefaultFloatSpec))
                                                .togetherWith(
                                                    AppMotion.DefaultFadeOut +
                                                        scaleOut(targetScale = 1.04f, animationSpec = AppMotion.DefaultFloatSpec)
                                                )
                                        } else {
                                            AppMotion.DefaultFadeIn togetherWith AppMotion.DefaultFadeOut
                                        }
                                    },
                                    label = "RootSecurityTransition"
                                ) { state ->
                                    when (state) {
                                        AppRootState.LOCKED -> {
                                            AppLockScreen(
                                                onUnlock = { pin ->
                                                    viewModel.unlockApp(pin)
                                                }
                                            )
                                        }
                                        AppRootState.AUTHENTICATED -> {
                                            MainAppShell(viewModel = viewModel)
                                        }
                                    }
                                }
                            }
                        }

                        // Layer 1: One-shot cold-start splash overlay (or silent solid curtain on warm
                        // start / recreation). Unmounts immediately once revealProgressState reaches 1f.
                        if (showSplashOverlay) {
                            LoadingScreen(
                                progress = startupRenderState.progress,
                                stageLabel = startupRenderState.stageLabel,
                                settings = settings,
                                showSplashVisuals = startupRenderState.showSplashVisuals,
                                isReducedMotion = startupRenderState.isReducedMotion,
                                isBlockingInput = isAppResourcesLoading,
                                isLightTheme = isLightTheme,
                                isAmoledTheme = isAmoledTheme,
                                exitProgressProvider = { revealProgressState.value },
                                onWarmupProgress = viewModel::updateWarmupProgress,
                                onWarmupComplete = viewModel::markUiEngineWarmupComplete
                            )
                        }

                        // Layer 1.5: In-window full-bleed Profile Picture Preview host (zero dialog-window flicker)
                        ProfilePreviewOverlayHost(
                            hostState = profilePreviewHostState,
                            blurHazeState = previewBackdropHazeState
                        )

                        // Layer 2: Unified edge-to-edge Bottom Sheet overlay host
                        UnifiedBottomSheetHost(hostState = bottomSheetHostState)
                    }
                }
            }
            }
        }
    }
}

/**
 * Custom Coil Decoder.Factory that intercepts ISOBMFF (HEIF / HEIC / AVIF) streams before
 * Coil's default BitmapFactoryDecoder runs with `inSampleSize > 1`.
 *
 * In Android's Skia (`SkHeifCodec::onGetScaledDimensions`), passing `inSampleSize > 1`
 * invokes `HeifDecoderImpl::getSize()`, which is unimplemented in AOSP's `libheif` and
 * logs `E/HeifDecoderImpl: getSize: not supported!`. By decoding ISOBMFF streams with
 * `inSampleSize = 1` and `inScaled = false` and scaling the resulting Bitmap in Kotlin,
 * `HeifDecoderImpl::getSize()` is never called.
 */
internal class HeifAvifGuardDecoderFactory : coil.decode.Decoder.Factory {
    override fun create(
        result: coil.fetch.SourceResult,
        options: coil.request.Options,
        imageLoader: ImageLoader
    ): coil.decode.Decoder? {
        val mime = result.mimeType?.lowercase().orEmpty()
        val isHeifOrAvifMime = mime.contains("heif") || mime.contains("heic") || mime.contains("avif")
        if (!isHeifOrAvifMime && !isIsoBmffContainer(result.source.source())) {
            return null
        }
        return coil.decode.Decoder {
            val reqWidth = options.size.width.pxOrElseSafe(MAX_FALLBACK_DIM)
            val reqHeight = options.size.height.pxOrElseSafe(MAX_FALLBACK_DIM)
            val maxW = reqWidth.coerceIn(1, MAX_DECODE_DIM)
            val maxH = reqHeight.coerceIn(1, MAX_DECODE_DIM)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val file = result.source.file().toFile()
                val source = android.graphics.ImageDecoder.createSource(file)
                var wasSampled = false
                val bitmap = android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val srcW = info.size.width.coerceAtLeast(1)
                    val srcH = info.size.height.coerceAtLeast(1)
                    if (srcW > maxW || srcH > maxH) {
                        val scale = minOf(maxW.toFloat() / srcW.toFloat(), maxH.toFloat() / srcH.toFloat())
                        val dstW = (srcW * scale).toInt().coerceAtLeast(1)
                        val dstH = (srcH * scale).toInt().coerceAtLeast(1)
                        decoder.setTargetSize(dstW, dstH)
                        wasSampled = true
                    }
                    decoder.allocator = if (options.config == android.graphics.Bitmap.Config.HARDWARE) {
                        android.graphics.ImageDecoder.ALLOCATOR_HARDWARE
                    } else {
                        android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    if (options.allowRgb565) {
                        decoder.memorySizePolicy = android.graphics.ImageDecoder.MEMORY_POLICY_LOW_RAM
                    }
                }
                return@Decoder coil.decode.DecodeResult(
                    drawable = android.graphics.drawable.BitmapDrawable(options.context.resources, bitmap),
                    isSampled = wasSampled
                )
            }

            // API 24-27 fallback: 2-pass decode with bounded sample size and post-scale
            val bytes = result.source.source().use { it.readByteArray() }
            val boundsOpts = android.graphics.BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
            val srcW = boundsOpts.outWidth.coerceAtLeast(1)
            val srcH = boundsOpts.outHeight.coerceAtLeast(1)
            val decodeOpts = android.graphics.BitmapFactory.Options().apply {
                // Keep inSampleSize = 1 to avoid AOSP libheif getSize() error, use RGB_565 when allowed
                inSampleSize = 1
                inScaled = false
                inPreferredConfig = if (options.allowRgb565) {
                    android.graphics.Bitmap.Config.RGB_565
                } else {
                    android.graphics.Bitmap.Config.ARGB_8888
                }
            }
            val rawBitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
                ?: android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)

            val finalBitmap: android.graphics.Bitmap
            val sampled: Boolean
            if (srcW > maxW || srcH > maxH) {
                val scale = minOf(maxW.toFloat() / srcW.toFloat(), maxH.toFloat() / srcH.toFloat())
                val dstW = (srcW * scale).toInt().coerceAtLeast(1)
                val dstH = (srcH * scale).toInt().coerceAtLeast(1)
                finalBitmap = android.graphics.Bitmap.createScaledBitmap(rawBitmap, dstW, dstH, true)
                if (finalBitmap !== rawBitmap) {
                    rawBitmap.recycle()
                }
                sampled = true
            } else {
                finalBitmap = rawBitmap
                sampled = false
            }

            coil.decode.DecodeResult(
                drawable = android.graphics.drawable.BitmapDrawable(options.context.resources, finalBitmap),
                isSampled = sampled
            )
        }
    }

    private fun coil.size.Dimension.pxOrElseSafe(fallback: Int): Int {
        return (this as? coil.size.Dimension.Pixels)?.px ?: fallback
    }

    private fun isIsoBmffContainer(source: okio.BufferedSource): Boolean {
        return try {
            val peek = source.peek()
            if (!peek.request(12)) return false
            val header = peek.readByteArray(12)
            // Bytes 4..7 == 'f', 't', 'y', 'p'
            header[4] == 'f'.code.toByte() &&
                header[5] == 't'.code.toByte() &&
                header[6] == 'y'.code.toByte() &&
                header[7] == 'p'.code.toByte()
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val MAX_FALLBACK_DIM = 1440
        private const val MAX_DECODE_DIM = 2048
    }
}
