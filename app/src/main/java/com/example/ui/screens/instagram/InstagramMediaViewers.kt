package com.example.ui.screens.instagram

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Message
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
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
import androidx.compose.ui.platform.LocalClipboardManager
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

import androidx.compose.runtime.rememberCoroutineScope
import com.example.network.InstagramApiResult
import kotlinx.coroutines.launch

private fun isInstagramAuthGateUrl(url: String): Boolean {
    val lower = url.lowercase()
    return lower.contains("/accounts/login") ||
        lower.contains("/accounts/emailsignup") ||
        lower.contains("/challenge") ||
        lower.contains("/checkpoint") ||
        lower.contains("/two_factor") ||
        lower.contains("/consent") ||
        lower.contains("/auth_platform") ||
        lower.contains("recaptcha")
}

private fun destroyWebViewSafely(wv: WebView?) {
    wv ?: return
    runCatching {
        wv.stopLoading()
        wv.webViewClient = WebViewClient()
        wv.webChromeClient = null
        wv.removeAllViews()
        wv.destroy()
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun InstagramLoginSheet(
    colors: SettingsColors,
    initialUrl: String = InstagramClient.LOGIN_URL,
    onSessionCaptured: (InstagramSession) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val latestOnCaptured by rememberUpdatedState(onSessionCaptured)

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var popupWebView by remember { mutableStateOf<WebView?>(null) }
    var defaultMobileUa by remember { mutableStateOf("") }
    var isDisposed by remember { mutableStateOf(false) }
    var autoCompleted by remember { mutableStateOf(false) }
    var isVerifying by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var currentUrl by remember { mutableStateOf(initialUrl.ifBlank { InstagramClient.LOGIN_URL }) }
    var initialSessionId by remember {
        mutableStateOf(
            runCatching {
                InstagramSessionStore.readMergedWebViewCookies(CookieManager.getInstance())["sessionid"].orEmpty()
            }.getOrDefault("")
        )
    }
    var rejectedSessionId by remember { mutableStateOf("") }
    var wasOnChallengePage by remember { mutableStateOf(false) }
    var showCookieDialog by remember { mutableStateOf(false) }
    var cookieInput by remember { mutableStateOf("") }
    var cookieError by remember { mutableStateOf<String?>(null) }

    SafeScreenBackHandler(onBack = {
        val activePopup = popupWebView
        if (activePopup != null) {
            destroyWebViewSafely(activePopup)
            popupWebView = null
        } else {
            onDismiss()
        }
    })

    fun decodeJsCookieString(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isBlank() || trimmed == "null") return ""
        return runCatching {
            org.json.JSONArray("[$trimmed]").optString(0).orEmpty()
        }.getOrElse { trimmed.trim('"') }
    }

    fun verifyAndCommit(
        candidate: InstagramSession,
        fromManualAction: Boolean,
        fromCookieDialog: Boolean = false
    ) {
        if (isDisposed || isVerifying) return
        isVerifying = true
        statusIsError = false
        statusMessage = "Verifying Instagram session..."
        scope.launch {
            when (val res = InstagramClient.verifySession(candidate)) {
                is InstagramApiResult.Success -> {
                    if (isDisposed) return@launch
                    val enriched = candidate.copy(
                        username = res.data.username.ifBlank { candidate.username },
                        fullName = res.data.fullName.ifBlank { candidate.fullName },
                        profilePicUrl = res.data.profilePicUrl.ifBlank { candidate.profilePicUrl }
                    )
                    InstagramSessionStore.commitSession(context, enriched)
                    runCatching { CookieManager.getInstance().flush() }
                    isVerifying = false
                    autoCompleted = true
                    showCookieDialog = false
                    Toast.makeText(
                        context,
                        if (enriched.username.isNotBlank()) "Signed in as @${enriched.username}" else "Instagram session saved",
                        Toast.LENGTH_SHORT
                    ).show()
                    latestOnCaptured(enriched)
                }
                is InstagramApiResult.AuthRequired -> {
                    if (isDisposed) return@launch
                    isVerifying = false
                    rejectedSessionId = candidate.sessionId
                    val msg = "Session was rejected or expired. Sign in again or tap Reset to clear old cookies."
                    if (fromCookieDialog) {
                        cookieError = msg
                    } else {
                        statusIsError = true
                        statusMessage = msg
                    }
                    if (fromManualAction && !fromCookieDialog) {
                        Toast.makeText(context, "Session expired — please finish signing in", Toast.LENGTH_SHORT).show()
                    }
                }
                is InstagramApiResult.ChallengeRequired -> {
                    if (isDisposed) return@launch
                    isVerifying = false
                    rejectedSessionId = candidate.sessionId
                    val msg = "Instagram requested security verification. Complete the check in the browser window below."
                    if (fromCookieDialog) {
                        cookieError = msg
                    } else {
                        statusIsError = true
                        statusMessage = msg
                    }
                    if (res.challengeUrl.isNotBlank() && !fromCookieDialog) {
                        webViewRef?.loadUrl(res.challengeUrl)
                    }
                }
                is InstagramApiResult.RateLimited,
                is InstagramApiResult.Error -> {
                    if (isDisposed) return@launch
                    // Keep valid captured session if verification only hit a transient blip/rate limit
                    InstagramSessionStore.commitSession(context, candidate)
                    runCatching { CookieManager.getInstance().flush() }
                    isVerifying = false
                    autoCompleted = true
                    showCookieDialog = false
                    Toast.makeText(
                        context,
                        "Session saved (could not verify right now — pull to refresh)",
                        Toast.LENGTH_SHORT
                    ).show()
                    latestOnCaptured(candidate)
                }
            }
        }
    }

    fun inspectCookiesAndCapture(view: WebView?, manual: Boolean) {
        if (isDisposed || isVerifying || (autoCompleted && !manual)) return
        val cm = CookieManager.getInstance()
        runCatching { cm.flush() }

        val finalizeWithJs: (String) -> Unit = { jsCookies ->
            if (!isDisposed && !isVerifying && (!autoCompleted || manual)) {
                val merged = InstagramSessionStore.readMergedWebViewCookies(cm, jsCookies)
                val sessionId = merged["sessionid"].orEmpty().trim()
                val ua = view?.settings?.userAgentString ?: defaultMobileUa.ifBlank { null }

                if (sessionId.isBlank()) {
                    if (manual) {
                        val found = merged.keys.take(4).joinToString(", ")
                        statusIsError = true
                        statusMessage = if (found.isNotBlank()) {
                            "Waiting for login cookie (sessionid). Found: $found. Finish signing in or paste Cookie."
                        } else {
                            "No Instagram cookies found yet. Finish signing in or paste Cookie."
                        }
                    }
                } else if (!manual && (sessionId == initialSessionId || sessionId == rejectedSessionId)) {
                    // Never auto-capture a stale/rejected session left over in CookieManager
                } else {
                    val candidate = InstagramSessionStore.buildSessionCandidateFromCookies(context, merged, ua)
                    if (candidate != null) {
                        verifyAndCommit(candidate, fromManualAction = manual)
                    } else if (manual) {
                        statusIsError = true
                        statusMessage = "Found sessionid but could not extract user ID. Try pasting the full Cookie header."
                    }
                }
            }
        }

        if (view != null) {
            runCatching {
                view.evaluateJavascript("document.cookie") { raw ->
                    finalizeWithJs(decodeJsCookieString(raw))
                }
            }.onFailure {
                finalizeWithJs("")
            }
        } else {
            finalizeWithJs("")
        }
    }

    fun resetWebViewAndCookies() {
        val wv = webViewRef ?: return
        destroyWebViewSafely(popupWebView)
        popupWebView = null
        statusIsError = false
        statusMessage = "Cookies cleared — sign in fresh."
        initialSessionId = ""
        rejectedSessionId = ""
        autoCompleted = false
        isVerifying = false
        loadProgress = 10
        runCatching {
            InstagramSessionStore.clearAllInstagramWebCookies(CookieManager.getInstance())
            WebStorage.getInstance().deleteAllData()
            wv.clearCache(true)
            wv.clearFormData()
            wv.clearHistory()
        }
        wv.loadUrl(InstagramClient.LOGIN_URL)
    }

    // Poll cookies periodically to catch SPA logins (history.replaceState) that skip onPageFinished
    LaunchedEffect(webViewRef, autoCompleted, isVerifying) {
        if (autoCompleted || isVerifying) return@LaunchedEffect
        while (!isDisposed && !autoCompleted && !isVerifying) {
            delay(900L)
            val wv = webViewRef
            if (wv != null && !isInstagramAuthGateUrl(currentUrl)) {
                inspectCookiesAndCapture(wv, manual = false)
            } else if (wv != null) {
                // Even if URL is still on /accounts/onetap/ or similar, capture a strictly NEW sessionid
                val cm = CookieManager.getInstance()
                val liveSessionId = runCatching {
                    InstagramSessionStore.readMergedWebViewCookies(cm)["sessionid"].orEmpty()
                }.getOrDefault("")
                if (liveSessionId.isNotBlank() &&
                    liveSessionId != initialSessionId &&
                    liveSessionId != rejectedSessionId &&
                    !currentUrl.lowercase().contains("/challenge") &&
                    !currentUrl.lowercase().contains("/checkpoint") &&
                    !currentUrl.lowercase().contains("/two_factor") &&
                    !currentUrl.lowercase().contains("/consent")
                ) {
                    inspectCookiesAndCapture(wv, manual = false)
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            isDisposed = true
            destroyWebViewSafely(popupWebView)
            popupWebView = null
            destroyWebViewSafely(webViewRef)
            webViewRef = null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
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
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SettingsCircleIconButton(
                    icon = appIcon(AppIconRole.CLOSE),
                    contentDescription = stringResource(R.string.instagram_close_viewer_cd),
                    onClick = onDismiss,
                    colors = colors,
                    modifier = Modifier.testTag("instagram_login_close_button")
                )
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        text = stringResource(R.string.instagram_sign_in_web),
                        color = colors.textPrimary,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isVerifying) "Verifying session..." else "Native mobile WebView • instagram.com",
                        color = colors.textSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                SettingsCircleIconButton(
                    icon = appIcon(AppIconRole.DELETE),
                    contentDescription = "Clear cookies and reset login",
                    onClick = { resetWebViewAndCookies() },
                    colors = colors,
                    modifier = Modifier.testTag("instagram_login_reset_button")
                )
                SettingsCircleIconButton(
                    icon = appIcon(AppIconRole.OPEN_IN_NEW),
                    contentDescription = "Open Instagram login in browser",
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl.ifBlank { InstagramClient.LOGIN_URL }))
                            )
                        }.onFailure {
                            Toast.makeText(context, "No browser app available", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = colors,
                    modifier = Modifier.testTag("instagram_login_open_browser_button")
                )
                SettingsCircleIconButton(
                    icon = appIcon(AppIconRole.REFRESH),
                    contentDescription = "Reload login page",
                    onClick = {
                        statusMessage = null
                        statusIsError = false
                        webViewRef?.reload()
                    },
                    colors = colors
                )
            }

            // Loading progress bar
            if (loadProgress in 1..99 || isVerifying) {
                if (isVerifying) {
                    androidx.compose.material3.LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                        color = colors.textPrimary,
                        trackColor = colors.buttonContainer
                    )
                } else {
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { (loadProgress / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                        color = colors.textPrimary,
                        trackColor = colors.buttonContainer
                    )
                }
            }

            // Clear status / error banner (never fail silently)
            if (!statusMessage.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (statusIsError) colors.danger.copy(alpha = 0.14f)
                            else colors.buttonContainer
                        )
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isVerifying) {
                        CircularProgressIndicator(
                            color = colors.textPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Text(
                        text = statusMessage.orEmpty(),
                        color = if (statusIsError) colors.danger else colors.textPrimary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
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

                            // Always keep genuine unmodified mobile WebView UA so Sec-CH-UA / WebGL /
                            // platform / touch capabilities stay consistent and avoid reCAPTCHA loops.
                            defaultMobileUa = settings.userAgentString.orEmpty()
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            settings.setSupportMultipleWindows(true)
                            settings.loadsImagesAutomatically = true
                            settings.blockNetworkImage = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            settings.mediaPlaybackRequiresUserGesture = false
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.cacheMode = WebSettings.LOAD_DEFAULT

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

                                override fun onCreateWindow(
                                    view: WebView?,
                                    isDialog: Boolean,
                                    isUserGesture: Boolean,
                                    resultMsg: Message?
                                ): Boolean {
                                    if (isDisposed || resultMsg == null) return false
                                    val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                                    val newPopup = WebView(ctx).apply {
                                        setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
                                        val popupCm = CookieManager.getInstance()
                                        popupCm.setAcceptCookie(true)
                                        popupCm.setAcceptThirdPartyCookies(this, true)
                                        settings.javaScriptEnabled = true
                                        settings.domStorageEnabled = true
                                        settings.databaseEnabled = true
                                        settings.useWideViewPort = true
                                        settings.loadWithOverviewMode = true
                                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(
                                                v: WebView?,
                                                request: WebResourceRequest?
                                            ): Boolean {
                                                val u = request?.url?.toString().orEmpty()
                                                return !(u.startsWith("http://") || u.startsWith("https://"))
                                            }

                                            override fun onPageFinished(v: WebView?, url: String?) {
                                                super.onPageFinished(v, url)
                                                runCatching { CookieManager.getInstance().flush() }
                                            }
                                        }
                                        webChromeClient = object : WebChromeClient() {
                                            override fun onCloseWindow(window: WebView?) {
                                                destroyWebViewSafely(window)
                                                if (popupWebView === window) popupWebView = null
                                                inspectCookiesAndCapture(webViewRef, manual = false)
                                            }
                                        }
                                    }
                                    destroyWebViewSafely(popupWebView)
                                    popupWebView = newPopup
                                    transport.webView = newPopup
                                    resultMsg.sendToTarget()
                                    return true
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
                                            if (statusIsError) {
                                                statusMessage = null
                                                statusIsError = false
                                            }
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
                                    val lower = url.lowercase()
                                    if (lower.contains("/challenge") || lower.contains("/checkpoint")) {
                                        wasOnChallengePage = true
                                    } else if (!isInstagramAuthGateUrl(url)) {
                                        if (wasOnChallengePage) {
                                            wasOnChallengePage = false
                                            rejectedSessionId = ""
                                            initialSessionId = ""
                                        }
                                        inspectCookiesAndCapture(view, manual = false)
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    if (isDisposed || url.isNullOrBlank() || url == "about:blank") return
                                    currentUrl = url
                                    runCatching { CookieManager.getInstance().flush() }
                                    val lower = url.lowercase()
                                    if (lower.contains("/challenge") || lower.contains("/checkpoint")) {
                                        wasOnChallengePage = true
                                    } else if (!isInstagramAuthGateUrl(url)) {
                                        if (wasOnChallengePage) {
                                            wasOnChallengePage = false
                                            rejectedSessionId = ""
                                            initialSessionId = ""
                                        }
                                        inspectCookiesAndCapture(view, manual = false)
                                    }
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?
                                ) {
                                    super.onReceivedError(view, request, error)
                                    if (!isDisposed && request?.isForMainFrame == true) {
                                        statusIsError = true
                                        statusMessage = error?.description?.toString()?.takeIf { it.isNotBlank() }
                                            ?: "Network error loading Instagram."
                                    }
                                }
                            }

                            requestFocus()
                            loadUrl(initialUrl.ifBlank { InstagramClient.LOGIN_URL })
                            webViewRef = this
                        }
                    },
                    onRelease = { wv ->
                        destroyWebViewSafely(wv)
                        if (webViewRef === wv) webViewRef = null
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Bottom actions: Paste Cookie (supports header, sessionid, JSON, Netscape) + Save & Continue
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
                    enabled = !isVerifying,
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
                    onClick = { inspectCookiesAndCapture(webViewRef, manual = true) },
                    enabled = !isVerifying,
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
                    if (isVerifying) {
                        CircularProgressIndicator(
                            color = colors.primaryButtonText,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                    } else {
                        Text(stringResource(R.string.instagram_save_continue), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // In-sheet popup overlay for Meta 2FA / reCAPTCHA / Accounts Center popups
        val activePopup = popupWebView
        if (activePopup != null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.background)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SettingsCircleIconButton(
                        icon = appIcon(AppIconRole.CLOSE),
                        contentDescription = "Close verification popup",
                        onClick = {
                            destroyWebViewSafely(activePopup)
                            popupWebView = null
                            inspectCookiesAndCapture(webViewRef, manual = false)
                        },
                        colors = colors
                    )
                    Text(
                        text = "Verification Window",
                        color = colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(Color.White)
                ) {
                    androidx.compose.runtime.key(activePopup) {
                        AndroidView(
                            factory = { activePopup },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }

    if (showCookieDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { if (!isVerifying) showCookieDialog = false },
            containerColor = colors.sheetBackground,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = {
                Text(
                    text = "Import Instagram Cookie",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Sign in using Chrome or Firefox, then paste your sessionid, full Cookie header, Cookie-Editor JSON, or Netscape cookies.txt. The session is verified live and encrypted locally on this device.",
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
                                text = "sessionid=..., Cookie header, or JSON",
                                color = colors.textSecondary,
                                fontSize = 12.5.sp
                            )
                        },
                        singleLine = false,
                        maxLines = 4,
                        isError = !cookieError.isNullOrBlank(),
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    val pasted = clipboard.getText()?.text.orEmpty()
                                    if (pasted.isNotBlank()) {
                                        cookieInput = pasted
                                        cookieError = null
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = appIcon(AppIconRole.PASTE),
                                    contentDescription = "Paste from clipboard",
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        },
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
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp
                        )
                    }
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    enabled = !isVerifying,
                    onClick = { showCookieDialog = false }
                ) {
                    Text("Cancel", color = colors.textSecondary)
                }
            },
            confirmButton = {
                Button(
                    enabled = !isVerifying && cookieInput.isNotBlank(),
                    onClick = {
                        val candidate = InstagramSessionStore.buildManualSessionCandidate(
                            context = context,
                            rawInput = cookieInput,
                            userAgent = defaultMobileUa.ifBlank { null }
                        )
                        if (candidate != null) {
                            cookieError = null
                            verifyAndCommit(candidate, fromManualAction = true, fromCookieDialog = true)
                        } else {
                            cookieError = "Could not find a valid sessionid. Paste a sessionid value, Cookie header, JSON export, or cookies.txt."
                        }
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primaryButtonBg,
                        contentColor = colors.primaryButtonText
                    ),
                    modifier = Modifier.testTag("instagram_cookie_save_confirm_button")
                ) {
                    if (isVerifying) {
                        CircularProgressIndicator(
                            color = colors.primaryButtonText,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Text("Verify & Save", fontWeight = FontWeight.Bold)
                    }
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
