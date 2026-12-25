package com.example.ui.screens.instagram

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.network.InstagramClient
import com.example.network.InstagramPost
import com.example.network.InstagramSession
import com.example.network.InstagramSessionStore
import com.example.network.InstagramStoryItem
import com.example.network.InstagramStoryReel
import com.example.network.NetworkClient
import com.example.ui.components.OkHttpMediaDataSource
import com.example.ui.components.SafeScreenBackHandler
import com.example.ui.components.SettingsCircleIconButton
import com.example.ui.components.SettingsColors
import com.example.ui.components.SettingsModalBottomSheet
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.ui.theme.privacyImageBlur
import kotlinx.coroutines.delay

private const val INSTAGRAM_DESKTOP_USER_AGENT =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun InstagramLoginSheet(
    colors: SettingsColors,
    onSessionCaptured: (InstagramSession) -> Unit,
    onDismiss: () -> Unit
) {
    SafeScreenBackHandler(onBack = onDismiss)

    val context = LocalContext.current
    val latestOnCaptured by rememberUpdatedState(onSessionCaptured)
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var defaultMobileUa by remember { mutableStateOf("") }
    var isDisposed by remember { mutableStateOf(false) }
    var autoCompleted by remember { mutableStateOf(false) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var useDesktopMode by remember { mutableStateOf(false) }
    var currentUrl by remember { mutableStateOf(InstagramClient.LOGIN_URL) }
    var showCookieDialog by remember { mutableStateOf(false) }
    var cookieInput by remember { mutableStateOf("") }
    var cookieError by remember { mutableStateOf<String?>(null) }

    fun readAllInstagramCookies(cm: CookieManager): String {
        val primary = cm.getCookie(InstagramClient.BASE_URL).orEmpty()
        if (primary.contains("sessionid=")) return primary
        val alt = cm.getCookie("https://instagram.com").orEmpty()
        return when {
            alt.contains("sessionid=") -> alt
            primary.isNotBlank() -> primary
            else -> alt
        }
    }

    fun tryCapture(view: WebView?, manual: Boolean = false) {
        if (isDisposed) return
        val cm = CookieManager.getInstance()
        runCatching { cm.flush() }
        val cookies = readAllInstagramCookies(cm)
        val ua = view?.settings?.userAgentString
        val saved = InstagramSessionStore.saveWebViewCookies(context, cookies, ua)
        if (saved != null && (!autoCompleted || manual)) {
            autoCompleted = true
            latestOnCaptured(saved)
        }
    }

    fun applyModeAndReload(view: WebView?, desktop: Boolean) {
        useDesktopMode = desktop
        val wv = view ?: return
        pageError = null
        loadProgress = 10
        // Use the WebView's genuine unmodified UA in Mobile mode so Sec-CH-UA / GPU / platform
        // stay consistent and do not trigger reCAPTCHA Enterprise fingerprint mismatches.
        wv.settings.userAgentString = if (desktop) {
            INSTAGRAM_DESKTOP_USER_AGENT
        } else {
            defaultMobileUa.ifBlank { wv.settings.userAgentString }
        }
        wv.loadUrl(InstagramClient.LOGIN_URL)
    }

    DisposableEffect(Unit) {
        onDispose {
            isDisposed = true
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.webViewClient = WebViewClient()
                    wv.webChromeClient = null
                    wv.removeAllViews()
                    wv.destroy()
                }
            }
            webViewRef = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // Top header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsCircleIconButton(
                icon = appIcon(AppIconRole.CLOSE),
                contentDescription = stringResource(R.string.instagram_close_viewer_cd),
                onClick = onDismiss,
                colors = colors,
                modifier = Modifier.testTag("instagram_login_close_button")
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.instagram_sign_in_web),
                    color = colors.textPrimary,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (useDesktopMode) "Desktop view • instagram.com" else "Mobile view • instagram.com",
                    color = colors.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = { applyModeAndReload(webViewRef, !useDesktopMode) },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.buttonContainer,
                    contentColor = colors.textPrimary
                ),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("instagram_login_toggle_mode_button")
            ) {
                Text(
                    text = if (useDesktopMode) "Mobile" else "Desktop",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            SettingsCircleIconButton(
                icon = appIcon(AppIconRole.REFRESH),
                contentDescription = "Reload login page",
                onClick = {
                    pageError = null
                    webViewRef?.reload()
                },
                colors = colors
            )
        }

        // Loading progress bar
        if (loadProgress in 1..99) {
            androidx.compose.material3.LinearProgressIndicator(
                progress = { (loadProgress / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp),
                color = colors.textPrimary,
                trackColor = colors.buttonContainer
            )
        }

        if (!pageError.isNullOrBlank()) {
            Text(
                text = pageError.orEmpty(),
                color = colors.danger,
                fontSize = 12.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }

        // Full-height WebView container
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.White)
        ) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)

                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)

                        defaultMobileUa = settings.userAgentString.orEmpty()
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.javaScriptCanOpenWindowsAutomatically = true
                        settings.setSupportMultipleWindows(false)
                        settings.loadsImagesAutomatically = true
                        settings.blockNetworkImage = false
                        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
                        // Keep the genuine unmodified WebView User-Agent in Mobile mode to avoid
                        // Sec-CH-UA / WebGL / platform mismatch loops in reCAPTCHA Enterprise.
                        if (useDesktopMode) {
                            settings.userAgentString = INSTAGRAM_DESKTOP_USER_AGENT
                        }

                        setOnTouchListener { v, _ ->
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            false
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                if (!isDisposed) {
                                    loadProgress = newProgress
                                }
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                if (isDisposed) return true
                                val nextUrl = request?.url?.toString().orEmpty()
                                if (nextUrl.startsWith("http://") || nextUrl.startsWith("https://")) {
                                    if (request?.isForMainFrame != false) {
                                        currentUrl = nextUrl
                                        pageError = null
                                    }
                                    return false
                                }
                                // Block intent://, instagram://, fb:// app handoff links that freeze WebView
                                return true
                            }

                            override fun doUpdateVisitedHistory(
                                view: WebView?,
                                url: String?,
                                isReload: Boolean
                            ) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                if (isDisposed || url.isNullOrBlank() || url == "about:blank") return
                                currentUrl = url
                                if (!url.contains("/accounts/login", ignoreCase = true) &&
                                    !url.contains("/challenge", ignoreCase = true)
                                ) {
                                    tryCapture(view, manual = false)
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                if (isDisposed || url.isNullOrBlank() || url == "about:blank") return
                                pageError = null
                                currentUrl = url
                                runCatching { CookieManager.getInstance().flush() }
                                if (!url.contains("/accounts/login", ignoreCase = true) &&
                                    !url.contains("/challenge", ignoreCase = true)
                                ) {
                                    tryCapture(view, manual = false)
                                }
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                super.onReceivedError(view, request, error)
                                if (!isDisposed && request?.isForMainFrame == true) {
                                    pageError = error?.description?.toString()?.takeIf { it.isNotBlank() }
                                }
                            }
                        }

                        requestFocus()
                        loadUrl(InstagramClient.LOGIN_URL)
                        webViewRef = this
                    }
                },
                onRelease = { wv ->
                    runCatching {
                        wv.stopLoading()
                        wv.webViewClient = WebViewClient()
                        wv.webChromeClient = null
                        wv.removeAllViews()
                        wv.destroy()
                    }
                    webViewRef = null
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Bottom actions: Paste Cookie (bypasses reCAPTCHA) + Save & Continue
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = {
                    cookieError = null
                    showCookieDialog = true
                },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.buttonContainer,
                    contentColor = colors.textPrimary
                ),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("instagram_login_paste_cookie_button")
            ) {
                Text("Cookie", fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            Button(
                onClick = { tryCapture(webViewRef, manual = true) },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primaryButtonBg,
                    contentColor = colors.primaryButtonText
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("instagram_login_save_button")
            ) {
                Text(stringResource(R.string.instagram_save_continue), fontWeight = FontWeight.Bold)
            }
        }
    }

    if (showCookieDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showCookieDialog = false },
            containerColor = colors.sheetBackground,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = {
                Text(
                    text = "Paste Instagram Cookie",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Sign in once in Chrome or another browser, then paste your sessionid value or full Cookie header to bypass reCAPTCHA completely. Saved encrypted locally on this device.",
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        color = colors.textSecondary
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = cookieInput,
                        onValueChange = {
                            cookieInput = it
                            cookieError = null
                        },
                        placeholder = {
                            Text(
                                text = "sessionid=... or full Cookie header",
                                color = colors.textSecondary,
                                fontSize = 12.5.sp
                            )
                        },
                        singleLine = false,
                        maxLines = 4,
                        isError = !cookieError.isNullOrBlank(),
                        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary,
                            focusedBorderColor = colors.textPrimary,
                            unfocusedBorderColor = colors.divider,
                            focusedContainerColor = colors.buttonContainer,
                            unfocusedContainerColor = colors.buttonContainer
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("instagram_cookie_input")
                    )
                    if (!cookieError.isNullOrBlank()) {
                        Text(
                            text = cookieError.orEmpty(),
                            color = colors.danger,
                            fontSize = 11.5.sp
                        )
                    }
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { showCookieDialog = false }
                ) {
                    Text("Cancel", color = colors.textSecondary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val saved = InstagramSessionStore.saveManualSession(
                            context = context,
                            rawInput = cookieInput,
                            userAgent = defaultMobileUa.ifBlank { null }
                        )
                        if (saved != null) {
                            showCookieDialog = false
                            autoCompleted = true
                            latestOnCaptured(saved)
                        } else {
                            cookieError = "Invalid cookie. Paste a valid sessionid value or full Cookie header."
                        }
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primaryButtonBg,
                        contentColor = colors.primaryButtonText
                    ),
                    modifier = Modifier.testTag("instagram_cookie_save_confirm_button")
                ) {
                    Text("Save", fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
internal fun InstagramStoryViewer(
    reel: InstagramStoryReel,
    items: List<InstagramStoryItem>,
    isLoading: Boolean,
    errorMessage: String?,
    session: InstagramSession,
    colors: SettingsColors,
    blurCovers: Boolean,
    onOpenProfile: (String) -> Unit,
    onDismiss: () -> Unit
) {
    SafeScreenBackHandler(onBack = onDismiss)
    val isBetaPrivacy = LocalBetaTestPrivacy.current
    val shouldBlur = blurCovers || isBetaPrivacy
    var currentIndex by remember(reel.user.id, items.size) { mutableIntStateOf(0) }
    var progress by remember(currentIndex, reel.user.id) { mutableFloatStateOf(0f) }
    var isPaused by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }

    val activeItem = items.getOrNull(currentIndex)
    val durationMs = ((activeItem?.videoDurationSeconds ?: 5f) * 1000f).toLong().coerceIn(3000L, 60000L)

    LaunchedEffect(activeItem?.id, isPaused, isLoading) {
        if (activeItem == null || isLoading) return@LaunchedEffect
        val tickMs = 50L
        while (progress < 1f) {
            if (!isPaused) {
                delay(tickMs)
                progress = (progress + tickMs.toFloat() / durationMs.toFloat()).coerceAtMost(1f)
            } else {
                delay(tickMs)
            }
        }
        if (currentIndex < items.lastIndex) {
            currentIndex += 1
            progress = 0f
        } else {
            onDismiss()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        when {
            isLoading -> {
                CircularProgressIndicator(
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
            activeItem == null -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = errorMessage ?: "No stories available.",
                        color = Color.White,
                        fontSize = 14.sp
                    )
                    Button(onClick = onDismiss, shape = CircleShape) {
                        Text("Close")
                    }
                }
            }
            else -> {
                if (activeItem.isVideo && activeItem.videoUrl.isNotBlank()) {
                    InstagramExoVideoSurface(
                        videoUrl = activeItem.videoUrl,
                        userAgent = session.userAgent,
                        isMuted = isMuted,
                        isPaused = isPaused,
                        blur = shouldBlur,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(activeItem.imageUrl)
                            .crossfade(140)
                            .build(),
                        contentDescription = reel.user.username,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .privacyImageBlur(enabled = shouldBlur)
                    )
                }

                // Tap zones: left = previous, right = next, hold = pause
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(items.size, currentIndex) {
                            detectTapGestures(
                                onPress = {
                                    isPaused = true
                                    tryAwaitRelease()
                                    isPaused = false
                                },
                                onTap = { offset ->
                                    if (offset.x < size.width * 0.35f) {
                                        if (currentIndex > 0) {
                                            currentIndex -= 1
                                            progress = 0f
                                        } else {
                                            progress = 0f
                                        }
                                    } else {
                                        if (currentIndex < items.lastIndex) {
                                            currentIndex += 1
                                            progress = 0f
                                        } else {
                                            onDismiss()
                                        }
                                    }
                                }
                            )
                        }
                ) {
                    Spacer(modifier = Modifier.weight(1f).fillMaxHeight())
                }
            }
        }

        // Top progress bars + user header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (items.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items.forEachIndexed { idx, _ ->
                        val barProgress = when {
                            idx < currentIndex -> 1f
                            idx == currentIndex -> progress
                            else -> 0f
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(2.5.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.32f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(barProgress)
                                    .background(Color.White)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            onDismiss()
                            onOpenProfile(reel.user.username)
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    InstagramAvatarWithRing(
                        imageUrl = reel.user.profilePicUrl,
                        fallbackText = reel.user.username,
                        size = 34.dp,
                        hasActiveStory = false,
                        hasUnseenStory = false,
                        colors = colors,
                        blurImages = shouldBlur
                    )
                    Text(
                        text = reel.user.username,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    activeItem?.let {
                        Text(
                            text = formatInstagramRelativeTime(it.takenAtSeconds),
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 12.sp
                        )
                    }
                }
                if (activeItem?.isVideo == true) {
                    IconButton(onClick = { isMuted = !isMuted }) {
                        Icon(
                            imageVector = appIcon(if (isMuted) AppIconRole.VOLUME_MUTE else AppIconRole.VOLUME_UP),
                            contentDescription = stringResource(R.string.instagram_mute_cd),
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("instagram_story_close_button")
                ) {
                    Icon(
                        imageVector = appIcon(AppIconRole.CLOSE),
                        contentDescription = stringResource(R.string.instagram_close_viewer_cd),
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun InstagramPostDetailViewer(
    post: InstagramPost,
    session: InstagramSession,
    colors: SettingsColors,
    accent: Color,
    blurCovers: Boolean,
    isTogglingBookmark: Boolean,
    onOpenProfile: (String) -> Unit,
    onToggleBookmark: (InstagramPost) -> Unit,
    onDismiss: () -> Unit
) {
    SafeScreenBackHandler(onBack = onDismiss)
    val isBetaPrivacy = LocalBetaTestPrivacy.current
    val shouldBlur = blurCovers || isBetaPrivacy
    val pagerState = rememberPagerState(pageCount = { post.mediaItems.size.coerceAtLeast(1) })
    var isMuted by remember { mutableStateOf(false) }
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = statusTop + 6.dp, start = 10.dp, end = 10.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsCircleIconButton(
                icon = appIcon(AppIconRole.BACK),
                contentDescription = stringResource(R.string.instagram_close_viewer_cd),
                onClick = onDismiss,
                colors = colors,
                modifier = Modifier.testTag("instagram_post_viewer_back")
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable {
                        onDismiss()
                        onOpenProfile(post.owner.username)
                    }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InstagramAvatarWithRing(
                    imageUrl = post.owner.profilePicUrl,
                    fallbackText = post.owner.username,
                    size = 34.dp,
                    hasActiveStory = false,
                    hasUnseenStory = false,
                    colors = colors,
                    blurImages = shouldBlur
                )
                Text(
                    text = post.owner.username,
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (post.mediaItems.getOrNull(pagerState.currentPage)?.isVideo == true) {
                IconButton(onClick = { isMuted = !isMuted }) {
                    Icon(
                        imageVector = appIcon(if (isMuted) AppIconRole.VOLUME_MUTE else AppIconRole.VOLUME_UP),
                        contentDescription = stringResource(R.string.instagram_mute_cd),
                        tint = colors.textPrimary,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
            IconButton(
                onClick = { onToggleBookmark(post) },
                enabled = !isTogglingBookmark
            ) {
                if (isTogglingBookmark) {
                    CircularProgressIndicator(
                        color = accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Icon(
                        imageVector = appIcon(AppIconRole.BOOKMARK),
                        contentDescription = stringResource(R.string.instagram_bookmark_cd),
                        tint = if (post.hasSaved) accent else colors.textSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            val firstAspect = post.mediaItems.firstOrNull()?.aspectRatio ?: 1f
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(firstAspect)
                    .background(Color.Black)
            ) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize()
                ) { idx ->
                    val item = post.mediaItems.getOrNull(idx) ?: return@HorizontalPager
                    if (item.isVideo && item.videoUrl.isNotBlank() && pagerState.currentPage == idx) {
                        InstagramExoVideoSurface(
                            videoUrl = item.videoUrl,
                            userAgent = session.userAgent,
                            isMuted = isMuted,
                            isPaused = false,
                            blur = shouldBlur,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data(item.imageUrl)
                                .crossfade(160)
                                .build(),
                            contentDescription = post.caption.take(80).ifBlank { post.owner.username },
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .privacyImageBlur(enabled = shouldBlur)
                        )
                    }
                }
                if (post.isCarousel) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "${pagerState.currentPage + 1}/${post.mediaItems.size}",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (post.likeCount > 0L) {
                        Text(
                            text = "${formatCompactCount(post.likeCount)} likes",
                            color = colors.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (post.commentCount > 0L) {
                        Text(
                            text = "${formatCompactCount(post.commentCount)} comments",
                            color = colors.textSecondary,
                            fontSize = 13.sp
                        )
                    }
                    val timeLabel = formatInstagramRelativeTime(post.takenAtSeconds)
                    if (timeLabel.isNotEmpty()) {
                        Text(
                            text = timeLabel,
                            color = colors.textSecondary,
                            fontSize = 12.5.sp
                        )
                    }
                }
                if (post.caption.isNotBlank()) {
                    Text(
                        text = post.caption,
                        color = colors.textPrimary,
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    )
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun InstagramExoVideoSurface(
    videoUrl: String,
    userAgent: String,
    isMuted: Boolean,
    isPaused: Boolean,
    blur: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val player = remember(videoUrl, userAgent) {
        val dataSourceFactory = OkHttpMediaDataSource.Factory(NetworkClient.mediaHttpClient)
            .setUserAgent(userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT })
            .setDefaultRequestProperties(
                mapOf(
                    "Referer" to "${InstagramClient.BASE_URL}/",
                    "Origin" to InstagramClient.BASE_URL
                )
            )
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                setMediaItem(MediaItem.fromUri(videoUrl))
                prepare()
                playWhenReady = true
            }
    }

    LaunchedEffect(player, isMuted) {
        player.volume = if (isMuted) 0f else 1f
    }
    LaunchedEffect(player, isPaused) {
        player.playWhenReady = !isPaused
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }

    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                this.player = player
            }
        },
        update = { it.player = player },
        modifier = modifier.privacyImageBlur(enabled = blur)
    )
}
