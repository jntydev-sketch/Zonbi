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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import coil.size.Precision
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.network.InstagramApiResult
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
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope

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

private const val INSTAGRAM_DESKTOP_USER_AGENT =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private fun resolveLoginEntryUrl(rawInitialUrl: String): String {
    val trimmed = rawInitialUrl.trim()
    return when {
        trimmed.isBlank() || trimmed == InstagramClient.LOGIN_URL ->
            "${InstagramClient.LOGIN_URL}?next=%2F"
        else -> trimmed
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
    var isDesktopMode by remember { mutableStateOf(false) }
    var isDisposed by remember { mutableStateOf(false) }
    var autoCompleted by remember { mutableStateOf(false) }
    var isVerifying by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var pageFinishTick by remember { mutableIntStateOf(0) }
    var autoSplashRecoveryCount by remember { mutableIntStateOf(0) }
    var currentUrl by remember { mutableStateOf(resolveLoginEntryUrl(initialUrl)) }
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
    var pendingUnverifiedCandidate by remember { mutableStateOf<InstagramSession?>(null) }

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
            when (val res = InstagramClient.verifySessionWithMetadata(candidate)) {
                is InstagramApiResult.Success -> {
                    if (isDisposed) return@launch
                    val (verifiedUser, updatedSession) = res.data
                    val enriched = updatedSession.copy(
                        username = verifiedUser.username.ifBlank { updatedSession.username },
                        fullName = verifiedUser.fullName.ifBlank { updatedSession.fullName },
                        profilePicUrl = verifiedUser.profilePicUrl.ifBlank { updatedSession.profilePicUrl }
                    )
                    InstagramSessionStore.commitSession(context, enriched)
                    runCatching { CookieManager.getInstance().flush() }
                    isVerifying = false
                    autoCompleted = true
                    showCookieDialog = false
                    pendingUnverifiedCandidate = null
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
                    pendingUnverifiedCandidate = null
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
                    pendingUnverifiedCandidate = null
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
                    isVerifying = false
                    pendingUnverifiedCandidate = candidate
                    val detail = when (res) {
                        is InstagramApiResult.RateLimited -> res.message
                        is InstagramApiResult.Error -> res.message
                        else -> "Could not verify session right now."
                    }
                    val msg = "$detail Tap Save anyway only if you know this session is signed in."
                    if (fromCookieDialog) {
                        cookieError = msg
                    } else {
                        statusIsError = true
                        statusMessage = msg
                    }
                }
            }
        }
    }

    fun inspectCookiesAndCapture(view: WebView?, manual: Boolean) {
        if (isDisposed || isVerifying || (autoCompleted && !manual)) return
        val cm = CookieManager.getInstance()
        runCatching { cm.flush() }

        val finalizeWithJsPayload: (String, String, String, String, String) -> Unit =
            { jsCookies, jsClaim, jsRollout, jsDtsg, jsLsd ->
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
                        val candidate = InstagramSessionStore.buildSessionCandidateFromCookies(
                            context = context,
                            cookieMap = merged,
                            userAgent = ua,
                            extraWwwClaim = jsClaim,
                            ajaxRolloutHash = jsRollout,
                            fbDtsg = jsDtsg,
                            lsdToken = jsLsd
                        )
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
                view.evaluateJavascript(
                    """
                    (function(){
                      try {
                        var claim = '';
                        try { claim = sessionStorage.getItem('www-claim-v2') || localStorage.getItem('www-claim-v2') || ''; } catch(e){}
                        var html = (document.documentElement && document.documentElement.innerHTML) ? document.documentElement.innerHTML : '';
                        var revMatch = html.match(/"server_revision"\s*:\s*(\d+)/) || html.match(/"rollout_hash"\s*:\s*"([^"]+)"/);
                        var dtsgMatch = html.match(/"DTSGInitialData"\s*,\s*\[\]\s*,\s*\{\s*"token"\s*:\s*"([^"]+)"/) || html.match(/"dtsg"\s*:\s*\{\s*"token"\s*:\s*"([^"]+)"/);
                        var lsdMatch = html.match(/"LSD"\s*,\s*\[\]\s*,\s*\{\s*"token"\s*:\s*"([^"]+)"/);
                        return JSON.stringify({
                          cookie: document.cookie || '',
                          claim: claim || '',
                          rev: revMatch ? revMatch[1] : '',
                          dtsg: dtsgMatch ? dtsgMatch[1] : '',
                          lsd: lsdMatch ? lsdMatch[1] : ''
                        });
                      } catch (e) {
                        return JSON.stringify({cookie: document.cookie || ''});
                      }
                    })();
                    """.trimIndent()
                ) { raw ->
                    val decoded = decodeJsCookieString(raw)
                    val obj = runCatching { org.json.JSONObject(decoded) }.getOrNull()
                    if (obj != null) {
                        finalizeWithJsPayload(
                            obj.optString("cookie"),
                            obj.optString("claim"),
                            obj.optString("rev"),
                            obj.optString("dtsg"),
                            obj.optString("lsd")
                        )
                    } else {
                        finalizeWithJsPayload(decoded, "", "", "", "")
                    }
                }
            }.onFailure {
                finalizeWithJsPayload("", "", "", "", "")
            }
        } else {
            finalizeWithJsPayload("", "", "", "", "")
        }
    }

    fun unregisterServiceWorkersAndReload(wv: WebView, targetUrl: String) {
        runCatching {
            wv.evaluateJavascript(
                "(function(){try{if(navigator.serviceWorker){navigator.serviceWorker.getRegistrations().then(function(rs){rs.forEach(function(r){r.unregister();});});}}catch(e){}})();"
            ) {
                if (!isDisposed) {
                    runCatching { wv.clearCache(true) }
                    wv.loadUrl(targetUrl)
                }
            }
        }.onFailure {
            if (!isDisposed) wv.loadUrl(targetUrl)
        }
    }

    fun switchUserAgentMode(useDesktop: Boolean) {
        val wv = webViewRef ?: return
        isDesktopMode = useDesktop
        autoSplashRecoveryCount = 0
        statusMessage = if (useDesktop) {
            "Switched to Desktop Chrome view."
        } else {
            "Switched to Mobile Chrome view."
        }
        statusIsError = false
        val targetUa = if (useDesktop) {
            INSTAGRAM_DESKTOP_USER_AGENT
        } else {
            defaultMobileUa.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }
        }
        runCatching {
            wv.stopLoading()
            wv.settings.userAgentString = targetUa
            wv.clearCache(true)
        }
        unregisterServiceWorkersAndReload(wv, resolveLoginEntryUrl(initialUrl))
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
        autoSplashRecoveryCount = 0
        loadProgress = 10
        runCatching {
            InstagramSessionStore.clearAllInstagramWebCookies(CookieManager.getInstance())
            WebStorage.getInstance().deleteAllData()
            wv.clearCache(true)
            wv.clearFormData()
            wv.clearHistory()
        }
        unregisterServiceWorkersAndReload(wv, resolveLoginEntryUrl(initialUrl))
    }

    // Watchdog: detect if Instagram's Comet JS splash overlay gets stuck without rendering login inputs
    LaunchedEffect(webViewRef, pageFinishTick, isDesktopMode) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (pageFinishTick == 0 || isDisposed || autoCompleted || isVerifying) return@LaunchedEffect
        val lower = currentUrl.lowercase()
        if (!lower.contains("instagram.com")) return@LaunchedEffect
        if (lower.contains("/challenge") || lower.contains("/checkpoint") || lower.contains("recaptcha")) return@LaunchedEffect

        // Give slow connections breathing room (2.5s) before checking splash overlay
        delay(2500L)
        if (isDisposed || autoCompleted || isVerifying) return@LaunchedEffect
        wv.evaluateJavascript(
            """
            (function(){
              var inp = document.querySelector('input[name="username"],input[name="email"],input[name="pass"],input[type="password"],input[type="text"]');
              var splash = document.getElementById('splash-screen');
              var splashVisible = !!(splash && getComputedStyle(splash).display !== 'none' && getComputedStyle(splash).visibility !== 'hidden');
              if (inp && splashVisible && splash) {
                splash.style.display = 'none';
                splashVisible = false;
              }
              var hasRecaptcha = !!document.querySelector('iframe[src*="recaptcha"],#recaptcha');
              var bodyLen = (document.body && document.body.innerText) ? document.body.innerText.trim().length : 0;
              return JSON.stringify({hasInput: !!inp, splashVisible: splashVisible, hasRecaptcha: hasRecaptcha, bodyLen: bodyLen});
            })();
            """.trimIndent()
        ) { raw ->
            if (isDisposed || autoCompleted) return@evaluateJavascript
            val parsed = runCatching {
                val cleaned = decodeJsCookieString(raw)
                org.json.JSONObject(cleaned)
            }.getOrNull() ?: return@evaluateJavascript
            if (parsed.optBoolean("hasInput") || parsed.optBoolean("hasRecaptcha")) {
                return@evaluateJavascript
            }
            // Wait a bit more for React hydration before intervening
            scope.launch {
                delay(4500L)
                if (isDisposed || autoCompleted || isVerifying) return@launch
                wv.evaluateJavascript(
                    """
                    (function(){
                      var inp = document.querySelector('input[name="username"],input[name="email"],input[name="pass"],input[type="password"],input[type="text"]');
                      var splash = document.getElementById('splash-screen');
                      var splashVisible = !!(splash && getComputedStyle(splash).display !== 'none' && getComputedStyle(splash).visibility !== 'hidden');
                      if (inp && splashVisible && splash) {
                        splash.style.display = 'none';
                        return 'mounted';
                      }
                      if (inp) return 'mounted';
                      var hasRecaptcha = !!document.querySelector('iframe[src*="recaptcha"],#recaptcha');
                      if (hasRecaptcha) return 'recaptcha';
                      var bodyLen = (document.body && document.body.innerText) ? document.body.innerText.trim().length : 0;
                      return (splashVisible || bodyLen < 25) ? 'stuck' : 'other';
                    })();
                    """.trimIndent()
                ) { stateRaw ->
                    if (isDisposed || autoCompleted) return@evaluateJavascript
                    val state = decodeJsCookieString(stateRaw)
                    if (state == "stuck") {
                        if (autoSplashRecoveryCount == 0) {
                            autoSplashRecoveryCount = 1
                            statusIsError = false
                            statusMessage = "Refreshing Instagram login form..."
                            unregisterServiceWorkersAndReload(wv, "${InstagramClient.LOGIN_URL}?next=%2F")
                        } else if (!isDesktopMode && autoSplashRecoveryCount == 1) {
                            autoSplashRecoveryCount = 2
                            switchUserAgentMode(true)
                        } else {
                            statusIsError = true
                            statusMessage = "Login form did not render. Tap Mobile/Desktop, Reload, or Cookie below."
                        }
                    }
                }
            }
        }
    }

    // Poll cookies periodically to catch SPA logins (history.replaceState) that skip onPageFinished
    LaunchedEffect(webViewRef, autoCompleted, isVerifying, pageFinishTick) {
        if (autoCompleted || isVerifying) return@LaunchedEffect
        while (!isDisposed && !autoCompleted && !isVerifying) {
            delay(1100L)
            val wv = webViewRef ?: continue
            val lower = currentUrl.lowercase()
            if (lower.contains("/challenge") ||
                lower.contains("/checkpoint") ||
                lower.contains("/two_factor") ||
                lower.contains("/consent")
            ) {
                continue
            }
            if (!isInstagramAuthGateUrl(currentUrl)) {
                inspectCookiesAndCapture(wv, manual = false)
            } else {
                val cm = CookieManager.getInstance()
                val liveSessionId = runCatching {
                    InstagramSessionStore.readMergedWebViewCookies(cm)["sessionid"].orEmpty()
                }.getOrDefault("")
                if (liveSessionId.isNotBlank() &&
                    liveSessionId != initialSessionId &&
                    liveSessionId != rejectedSessionId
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
            // Clean 2-row header: Row 1 gives title/subtitle full breathing room
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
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
                        text = when {
                            isVerifying -> "Verifying session..."
                            isDesktopMode -> "Desktop Chrome • instagram.com"
                            else -> "Mobile Chrome • instagram.com"
                        },
                        color = colors.textSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                SettingsCircleIconButton(
                    icon = appIcon(AppIconRole.REFRESH),
                    contentDescription = "Reload login page",
                    onClick = {
                        statusMessage = null
                        statusIsError = false
                        pendingUnverifiedCandidate = null
                        autoSplashRecoveryCount = 0
                        webViewRef?.reload()
                    },
                    colors = colors
                )
            }
            // Slim utility toolbar row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                androidx.compose.material3.Surface(
                    onClick = { switchUserAgentMode(!isDesktopMode) },
                    shape = CircleShape,
                    color = colors.buttonContainer,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .height(34.dp)
                        .testTag("instagram_login_ua_toggle")
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isDesktopMode) "Mobile" else "Desktop",
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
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
            }

            // Loading progress bar
            if (loadProgress in 1..99 || isVerifying) {
                if (isVerifying) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                        color = colors.textPrimary,
                        trackColor = colors.buttonContainer
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { (loadProgress / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                        color = colors.textPrimary,
                        trackColor = colors.buttonContainer
                    )
                }
            }

            // Dismissible status / error banner with optional "Save anyway" for transient verification failures
            if (!statusMessage.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (statusIsError) colors.danger.copy(alpha = 0.14f)
                            else colors.buttonContainer
                        )
                        .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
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
                        val pending = pendingUnverifiedCandidate
                        if (pending != null && !isVerifying) {
                            TextButton(
                                onClick = {
                                    InstagramSessionStore.commitSession(context, pending)
                                    runCatching { CookieManager.getInstance().flush() }
                                    pendingUnverifiedCandidate = null
                                    autoCompleted = true
                                    latestOnCaptured(pending)
                                }
                            ) {
                                Text(
                                    text = stringResource(R.string.instagram_save_anyway),
                                    color = colors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        if (!isVerifying) {
                            IconButton(
                                onClick = {
                                    statusMessage = null
                                    statusIsError = false
                                    pendingUnverifiedCandidate = null
                                }
                            ) {
                                Icon(
                                    imageVector = appIcon(AppIconRole.CLOSE),
                                    contentDescription = stringResource(R.string.instagram_dismiss_cd),
                                    tint = if (statusIsError) colors.danger else colors.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Full-height WebView container
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(colors.background)
            ) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            isFocusable = true
                            isFocusableInTouchMode = true

                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)

                            // Strip Android "; wv" & "Version/x.x" markers so Meta's Comet JS renders
                            // login inputs instead of stalling on the WebView splash gate, while
                            // preserving the device's genuine Chrome major version & platform.
                            val sanitizedMobile = InstagramSessionStore.sanitizeWebViewUserAgent(
                                settings.userAgentString
                            ) ?: InstagramSession.DEFAULT_WEB_USER_AGENT
                            defaultMobileUa = sanitizedMobile
                            settings.userAgentString = sanitizedMobile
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
                            settings.textZoom = 100
                            settings.allowContentAccess = true
                            settings.cacheMode = WebSettings.LOAD_DEFAULT

                            setOnTouchListener { v, event ->
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                                if (event.action == android.view.MotionEvent.ACTION_UP) {
                                    v.requestFocusFromTouch()
                                }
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
                                    if (isDisposed || !isUserGesture || resultMsg == null) return false
                                    val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                                    val parentUa = view?.settings?.userAgentString ?: defaultMobileUa
                                    val newPopup = WebView(ctx).apply {
                                        isFocusable = true
                                        isFocusableInTouchMode = true
                                        val popupCm = CookieManager.getInstance()
                                        popupCm.setAcceptCookie(true)
                                        popupCm.setAcceptThirdPartyCookies(this, true)
                                        if (parentUa.isNotBlank()) {
                                            settings.userAgentString = parentUa
                                        }
                                        settings.javaScriptEnabled = true
                                        settings.domStorageEnabled = true
                                        settings.databaseEnabled = true
                                        settings.useWideViewPort = true
                                        settings.loadWithOverviewMode = true
                                        settings.setSupportZoom(true)
                                        settings.builtInZoomControls = true
                                        settings.displayZoomControls = false
                                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(
                                                v: WebView?,
                                                request: WebResourceRequest?
                                            ): Boolean {
                                                val u = request?.url?.toString().orEmpty()
                                                return !(u.startsWith("http://") || u.startsWith("https://"))
                                            }

                                            override fun doUpdateVisitedHistory(
                                                v: WebView?,
                                                url: String?,
                                                isReload: Boolean
                                            ) {
                                                super.doUpdateVisitedHistory(v, url, isReload)
                                                if (!url.isNullOrBlank() && !isInstagramAuthGateUrl(url)) {
                                                    runCatching { CookieManager.getInstance().flush() }
                                                    inspectCookiesAndCapture(webViewRef, manual = false)
                                                }
                                            }

                                            override fun onPageFinished(v: WebView?, url: String?) {
                                                super.onPageFinished(v, url)
                                                runCatching { CookieManager.getInstance().flush() }
                                                if (!url.isNullOrBlank() && !isInstagramAuthGateUrl(url)) {
                                                    inspectCookiesAndCapture(webViewRef, manual = false)
                                                }
                                            }

                                            override fun onReceivedError(
                                                v: WebView?,
                                                request: WebResourceRequest?,
                                                error: WebResourceError?
                                            ) {
                                                super.onReceivedError(v, request, error)
                                                if (!isDisposed && request?.isForMainFrame == true) {
                                                    statusIsError = true
                                                    statusMessage = error?.description?.toString()?.takeIf { it.isNotBlank() }
                                                        ?: "Verification window network error."
                                                }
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
                                    pageFinishTick += 1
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
                            loadUrl(resolveLoginEntryUrl(initialUrl))
                            webViewRef = this
                        }
                    },
                    onRelease = { wv ->
                        if (webViewRef === wv) {
                            destroyWebViewSafely(wv)
                            webViewRef = null
                        }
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
                        .background(colors.background)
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
                        val pending = pendingUnverifiedCandidate
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = cookieError.orEmpty(),
                                color = colors.danger,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                                modifier = Modifier.weight(1f)
                            )
                            if (pending != null && !isVerifying) {
                                TextButton(
                                    onClick = {
                                        InstagramSessionStore.commitSession(context, pending)
                                        runCatching { CookieManager.getInstance().flush() }
                                        pendingUnverifiedCandidate = null
                                        showCookieDialog = false
                                        autoCompleted = true
                                        latestOnCaptured(pending)
                                    }
                                ) {
                                    Text(
                                        text = stringResource(R.string.instagram_save_anyway),
                                        color = colors.textPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isVerifying,
                    onClick = {
                        pendingUnverifiedCandidate = null
                        showCookieDialog = false
                    }
                ) {
                    Text("Cancel", color = colors.textSecondary)
                }
            },
            confirmButton = {
                Button(
                    enabled = !isVerifying && cookieInput.isNotBlank(),
                    onClick = {
                        val activeUa = if (isDesktopMode) {
                            INSTAGRAM_DESKTOP_USER_AGENT
                        } else {
                            defaultMobileUa.ifBlank { null }
                        }
                        val candidate = InstagramSessionStore.buildManualSessionCandidate(
                            context = context,
                            rawInput = cookieInput,
                            userAgent = activeUa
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
private fun StoryProgressBars(
    totalCount: Int,
    currentIndex: Int,
    activeItemId: String,
    isVideo: Boolean,
    videoProgress: Float,
    durationMs: Long,
    isPaused: Boolean,
    isActive: Boolean,
    onAdvance: () -> Unit,
    modifier: Modifier = Modifier
) {
    var imageProgress by remember(activeItemId, currentIndex) { mutableFloatStateOf(0f) }
    val latestOnAdvance by rememberUpdatedState(onAdvance)

    LaunchedEffect(activeItemId, currentIndex, isVideo, isPaused, isActive, durationMs) {
        if (!isActive || isVideo) return@LaunchedEffect
        val tickMs = 50L
        while (imageProgress < 1f) {
            delay(tickMs)
            if (!isPaused) {
                imageProgress = (imageProgress + tickMs.toFloat() / durationMs.toFloat()).coerceAtMost(1f)
            }
        }
        latestOnAdvance()
    }

    val activeBarProgress = if (isVideo) videoProgress else imageProgress
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        repeat(totalCount) { idx ->
            val barProgress = when {
                idx < currentIndex -> 1f
                idx == currentIndex -> activeBarProgress.coerceIn(0f, 1f)
                else -> 0f
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(2.5.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.34f))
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

@Composable
internal fun InstagramStoryViewer(
    reel: InstagramStoryReel,
    items: List<InstagramStoryItem>,
    isLoading: Boolean,
    errorMessage: String?,
    session: InstagramSession,
    colors: SettingsColors,
    blurCovers: Boolean,
    onRetry: () -> Unit = {},
    onNextReel: (() -> Boolean)? = null,
    onUpgradeStoryMedia: ((String, InstagramStoryItem) -> Unit)? = null,
    onOpenProfile: (String) -> Unit,
    onDismiss: () -> Unit
) {
    SafeScreenBackHandler(onBack = onDismiss)
    val context = LocalContext.current
    val isBetaPrivacy = LocalBetaTestPrivacy.current
    val shouldBlur = blurCovers || isBetaPrivacy
    var rawIndex by remember(reel.user.id) { mutableIntStateOf(0) }
    val currentIndex = if (items.isNotEmpty()) rawIndex.coerceIn(0, items.lastIndex) else 0
    var isPaused by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var videoProgress by remember(reel.user.id, currentIndex) { mutableFloatStateOf(0f) }
    var videoReady by remember(reel.user.id, currentIndex) { mutableStateOf(false) }
    var videoBuffering by remember(reel.user.id, currentIndex) { mutableStateOf(false) }
    var totalDragY by remember { mutableFloatStateOf(0f) }
    var entered by remember(reel.user.id) { mutableStateOf(false) }
    LaunchedEffect(reel.user.id) { entered = true }
    val viewerScale by animateFloatAsState(
        targetValue = when {
            !entered -> 0.94f
            isPaused -> 0.985f
            else -> 1f
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioLowBouncy),
        label = "story_viewer_scale"
    )
    val viewerAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "story_viewer_alpha"
    )
    val chromeAlpha by animateFloatAsState(
        targetValue = if (isPaused) 0.55f else 1f,
        label = "story_chrome_alpha"
    )

    val activeItem = items.getOrNull(currentIndex)
    val isVideoItem = activeItem?.isVideo == true &&
        (activeItem.videoUrl.isNotBlank() || activeItem.dashManifest.isNotBlank())
    val durationMs = ((activeItem?.videoDurationSeconds ?: 5f) * 1000f).toLong().coerceIn(3000L, 60000L)

    LaunchedEffect(activeItem?.id, reel.user.id) {
        if (activeItem != null && activeItem.isVideo && activeItem.dashManifest.isBlank()) {
            onUpgradeStoryMedia?.invoke(reel.user.id, activeItem)
        }
    }

    val advanceStory: () -> Unit = {
        if (currentIndex < items.lastIndex) {
            rawIndex = currentIndex + 1
            videoProgress = 0f
            videoReady = false
        } else {
            val moved = onNextReel?.invoke() ?: false
            if (!moved) onDismiss()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .graphicsLayer {
                scaleX = viewerScale
                scaleY = viewerScale
                alpha = viewerAlpha
            }
            .pointerInput(onDismiss) {
                detectVerticalDragGestures(
                    onDragStart = { totalDragY = 0f },
                    onDragEnd = {
                        if (totalDragY > 180f) onDismiss()
                        totalDragY = 0f
                    },
                    onDragCancel = { totalDragY = 0f },
                    onVerticalDrag = { _, dragAmount ->
                        if (dragAmount > 0f) totalDragY += dragAmount
                    }
                )
            }
    ) {
        when {
            isLoading -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .animateContentSize(
                            animationSpec = spring(
                                stiffness = Spring.StiffnessMediumLow,
                                dampingRatio = Spring.DampingRatioNoBouncy
                            )
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(color = Color.White)
                    Text(
                        text = stringResource(R.string.instagram_story_loading),
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 13.sp
                    )
                }
            }
            activeItem == null -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .animateContentSize(
                            animationSpec = spring(
                                stiffness = Spring.StiffnessMediumLow,
                                dampingRatio = Spring.DampingRatioNoBouncy
                            )
                        )
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = errorMessage ?: stringResource(R.string.instagram_story_unavailable),
                        color = Color.White,
                        fontSize = 14.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onRetry,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White,
                                contentColor = Color.Black
                            ),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text(stringResource(R.string.instagram_retry), fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = onDismiss,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White.copy(alpha = 0.2f),
                                contentColor = Color.White
                            ),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text("Close")
                        }
                    }
                }
            }
            else -> {
                AnimatedContent(
                    targetState = activeItem,
                    transitionSpec = {
                        (fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) +
                            scaleIn(initialScale = 0.97f, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)))
                            .togetherWith(
                                fadeOut(spring(stiffness = Spring.StiffnessMedium)) +
                                    scaleOut(targetScale = 1.02f)
                            )
                    },
                    label = "story_item_transition",
                    modifier = Modifier.fillMaxSize()
                ) { item ->
                    val itemIsVideo = item.isVideo &&
                        (item.videoUrl.isNotBlank() || item.dashManifest.isNotBlank())
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (itemIsVideo) {
                            InstagramExoVideoSurface(
                                videoUrl = item.videoUrl,
                                dashManifest = item.dashManifest,
                                userAgent = session.userAgent,
                                isMuted = isMuted,
                                isPaused = isPaused,
                                blur = shouldBlur,
                                loopVideo = false,
                                onPlaybackStateChanged = { isReady, isBuffering, isEnded, currentPosMs, durMs ->
                                    videoReady = isReady
                                    videoBuffering = isBuffering
                                    if (durMs > 0L) {
                                        videoProgress = (currentPosMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
                                    }
                                    if (isEnded && !isPaused) {
                                        advanceStory()
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            var storyImgFailed by remember(item.imageUrl) { mutableStateOf(false) }
                            if (!storyImgFailed && item.imageUrl.isNotBlank()) {
                                AsyncImage(
                                    model = remember(item.imageUrl) {
                                        ImageRequest.Builder(context)
                                            .data(item.imageUrl)
                                            .crossfade(140)
                                            .build()
                                    },
                                    onError = { storyImgFailed = true },
                                    contentDescription = reel.user.username,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .privacyImageBlur(enabled = shouldBlur)
                                )
                            } else {
                                Column(
                                    modifier = Modifier.align(Alignment.Center),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = appIcon(AppIconRole.GALLERY),
                                        contentDescription = null,
                                        tint = Color.White.copy(alpha = 0.6f),
                                        modifier = Modifier.size(36.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.instagram_story_unavailable),
                                        color = Color.White.copy(alpha = 0.8f),
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }
                    }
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
                                            rawIndex = currentIndex - 1
                                        }
                                        videoProgress = 0f
                                        videoReady = false
                                    } else {
                                        advanceStory()
                                    }
                                }
                            )
                        }
                ) {
                    Spacer(modifier = Modifier.weight(1f).fillMaxHeight())
                }
            }
        }

        // Top dark gradient scrim + isolated progress bars + user header
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .graphicsLayer { alpha = chromeAlpha }
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.68f),
                            Color.Black.copy(alpha = 0.28f),
                            Color.Transparent
                        )
                    )
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(
                        animationSpec = spring(
                            stiffness = Spring.StiffnessMediumLow,
                            dampingRatio = Spring.DampingRatioNoBouncy
                        )
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (items.isNotEmpty() && activeItem != null) {
                    StoryProgressBars(
                        totalCount = items.size,
                        currentIndex = currentIndex,
                        activeItemId = activeItem.id,
                        isVideo = isVideoItem,
                        videoProgress = videoProgress,
                        durationMs = durationMs,
                        isPaused = isPaused || (isVideoItem && (!videoReady || videoBuffering)),
                        isActive = !isLoading,
                        onAdvance = advanceStory
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .clickable {
                                val target = reel.user.username.ifBlank { reel.user.id }
                                if (target.isNotBlank()) {
                                    onDismiss()
                                    onOpenProfile(target)
                                }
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
                            val timeLabel = remember(it.takenAtSeconds) {
                                formatInstagramRelativeTime(it.takenAtSeconds)
                            }
                            if (timeLabel.isNotBlank()) {
                                Text(
                                    text = timeLabel,
                                    color = Color.White.copy(alpha = 0.78f),
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                    if (isVideoItem) {
                        IconButton(onClick = { isMuted = !isMuted }) {
                            Icon(
                                imageVector = appIcon(if (isMuted) AppIconRole.VOLUME_MUTE else AppIconRole.VOLUME_UP),
                                contentDescription = stringResource(
                                    if (isMuted) R.string.instagram_unmute_cd else R.string.instagram_mute_audio_cd
                                ),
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
    onUpgradeMedia: (InstagramPost) -> Unit = {},
    onDismiss: () -> Unit
) {
    SafeScreenBackHandler(onBack = onDismiss)
    val context = LocalContext.current
    val isBetaPrivacy = LocalBetaTestPrivacy.current
    val shouldBlur = blurCovers || isBetaPrivacy
    val pagerState = rememberPagerState(pageCount = { post.mediaItems.size.coerceAtLeast(1) })
    var isMuted by remember { mutableStateOf(false) }
    var isVideoStarted by remember(post.id, pagerState.currentPage) { mutableStateOf(false) }
    var isPaused by remember(post.id, pagerState.currentPage) { mutableStateOf(true) }
    var videoReady by remember(post.id, pagerState.currentPage) { mutableStateOf(false) }
    var videoPosMs by remember(post.id, pagerState.currentPage) { mutableLongStateOf(0L) }
    var videoDurMs by remember(post.id, pagerState.currentPage) { mutableLongStateOf(0L) }
    var seekRequestMs by remember(post.id, pagerState.currentPage) { mutableStateOf<Long?>(null) }
    var isScrubbing by remember(post.id, pagerState.currentPage) { mutableStateOf(false) }
    var scrubFraction by remember(post.id, pagerState.currentPage) { mutableFloatStateOf(0f) }
    var captionExpanded by remember(post.id) { mutableStateOf(false) }
    var captionOverflowed by remember(post.id) { mutableStateOf(false) }
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .navigationBarsPadding()
    ) {
        // Minimal top back bar matching Feed navigation aesthetic
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = statusTop + 6.dp, start = 10.dp, end = 10.dp, bottom = 4.dp),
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
            Text(
                text = if (post.isReel) stringResource(R.string.instagram_tab_reels) else stringResource(R.string.instagram_tab_posts),
                color = colors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            // Author header styled identically to Feed post card
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable {
                        val target = post.owner.username.ifBlank { post.owner.id }
                        if (target.isNotBlank()) {
                            onDismiss()
                            onOpenProfile(target)
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                InstagramAvatarWithRing(
                    imageUrl = post.owner.profilePicUrl,
                    fallbackText = post.owner.username,
                    size = 38.dp,
                    hasActiveStory = post.owner.hasActiveStory,
                    hasUnseenStory = post.owner.hasActiveStory,
                    colors = colors,
                    blurImages = shouldBlur
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = post.owner.username,
                            color = colors.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (post.owner.isVerified) {
                            Icon(
                                imageVector = appIcon(AppIconRole.VERIFIED),
                                contentDescription = stringResource(R.string.instagram_verified_cd),
                                tint = accent,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                    val timeLabel = remember(post.takenAtSeconds) {
                        formatInstagramRelativeTime(post.takenAtSeconds)
                    }
                    if (timeLabel.isNotEmpty()) {
                        Text(
                            text = timeLabel,
                            color = colors.textSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }

            // Full-bleed edge-to-edge media matching Feed (NO autoplay, thumbnail first, thin bottom scrub bar)
            val currentItem = post.mediaItems.getOrNull(pagerState.currentPage)
            val targetAspect = currentItem?.aspectRatio ?: post.mediaItems.firstOrNull()?.aspectRatio ?: 1f
            val activeAspect by animateFloatAsState(targetValue = targetAspect, label = "viewer_aspect")
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(activeAspect)
                    .background(Color.Black)
            ) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize()
                ) { idx ->
                    val item = post.mediaItems.getOrNull(idx) ?: return@HorizontalPager
                    val hasPlayableVideo = item.isVideo &&
                        (item.videoUrl.isNotBlank() || item.dashManifest.isNotBlank())
                    val showVideoSurface = hasPlayableVideo &&
                        isVideoStarted &&
                        pagerState.currentPage == idx

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                if (hasPlayableVideo) {
                                    if (!isVideoStarted) {
                                        isVideoStarted = true
                                        isPaused = false
                                        if (post.mediaItems.any { it.isVideo && it.dashManifest.isBlank() }) {
                                            onUpgradeMedia(post)
                                        }
                                    } else {
                                        isPaused = !isPaused
                                    }
                                }
                            }
                    ) {
                        var imgFailed by remember(item.imageUrl) { mutableStateOf(false) }
                        if (!imgFailed && item.imageUrl.isNotBlank()) {
                            AsyncImage(
                                model = remember(item.imageUrl, context) {
                                    ImageRequest.Builder(context)
                                        .data(item.imageUrl)
                                        .size(1080, 1350)
                                        .precision(Precision.INEXACT)
                                        .allowHardware(true)
                                        .crossfade(false)
                                        .build()
                                },
                                onError = { imgFailed = true },
                                contentDescription = post.caption.take(80).ifBlank { post.owner.username },
                                contentScale = ContentScale.FillWidth,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        alpha = if (showVideoSurface && videoReady) 0f else 1f
                                    }
                                    .privacyImageBlur(enabled = shouldBlur)
                            )
                        } else if (!showVideoSurface) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(colors.buttonContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = appIcon(AppIconRole.GALLERY),
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(36.dp)
                                )
                            }
                        }

                        if (showVideoSurface) {
                            InstagramExoVideoSurface(
                                videoUrl = item.videoUrl,
                                dashManifest = item.dashManifest,
                                userAgent = session.userAgent,
                                isMuted = isMuted,
                                isPaused = isPaused,
                                blur = shouldBlur,
                                loopVideo = true,
                                seekToRequestMs = seekRequestMs,
                                onSeekApplied = { seekRequestMs = null },
                                onPlaybackStateChanged = { ready, _, _, posMs, durMs ->
                                    if (ready) videoReady = true
                                    if (!isScrubbing) {
                                        videoPosMs = posMs
                                        videoDurMs = durMs
                                    }
                                },
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        if (hasPlayableVideo && (!isVideoStarted || isPaused)) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.56f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = appIcon(AppIconRole.PLAY),
                                    contentDescription = stringResource(R.string.instagram_play_video_cd),
                                    tint = Color.White,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        }

                        if (showVideoSurface) {
                            IconButton(
                                onClick = { isMuted = !isMuted },
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 6.dp, bottom = 14.dp)
                                    .testTag("instagram_viewer_mute_${post.id}")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.6f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = appIcon(
                                            if (isMuted) AppIconRole.VOLUME_MUTE else AppIconRole.VOLUME_UP
                                        ),
                                        contentDescription = stringResource(
                                            if (isMuted) R.string.instagram_unmute_cd else R.string.instagram_mute_audio_cd
                                        ),
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }

                            InstagramVideoScrubBar(
                                positionMs = videoPosMs,
                                durationMs = videoDurMs,
                                isScrubbing = isScrubbing,
                                scrubFraction = scrubFraction,
                                onScrubStart = { frac ->
                                    isScrubbing = true
                                    scrubFraction = frac
                                },
                                onScrubChange = { frac ->
                                    scrubFraction = frac
                                },
                                onScrubFinish = { targetMs ->
                                    seekRequestMs = targetMs
                                    videoPosMs = targetMs
                                    isScrubbing = false
                                },
                                modifier = Modifier.align(Alignment.BottomCenter)
                            )
                        }
                    }
                }
                if (post.isCarousel) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "${pagerState.currentPage + 1}/${post.mediaItems.size}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // Engagement row matching Feed card: Heart + Likes, Comment + Comments, Share + Shares, Bookmark
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp, vertical = 8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = appIcon(AppIconRole.HEART, isActive = post.hasLiked),
                            contentDescription = stringResource(R.string.instagram_likes_cd),
                            tint = if (post.hasLiked) Color(0xFFFF3040) else colors.textPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                        Text(
                            text = if (post.likeCountDisabled) {
                                stringResource(R.string.instagram_likes_hidden)
                            } else {
                                formatCompactCount(post.likeCount)
                            },
                            color = if (post.likeCountDisabled) colors.textSecondary else colors.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = if (post.likeCountDisabled) FontWeight.Normal else FontWeight.SemiBold
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_comment),
                            contentDescription = stringResource(R.string.instagram_comments_cd),
                            tint = colors.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = formatCompactCount(post.commentCount),
                            color = colors.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = post.code.isNotBlank()) {
                                shareInstagramPost(context, post)
                            }
                            .testTag("instagram_viewer_share_${post.id}")
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_share),
                            contentDescription = stringResource(R.string.instagram_shares_cd),
                            tint = colors.textPrimary,
                            modifier = Modifier.size(19.dp)
                        )
                        Text(
                            text = formatCompactCount(post.shareCount),
                            color = colors.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                IconButton(
                    onClick = { onToggleBookmark(post) },
                    enabled = !isTogglingBookmark,
                    modifier = Modifier.testTag("instagram_viewer_bookmark_${post.id}")
                ) {
                    if (isTogglingBookmark) {
                        CircularProgressIndicator(
                            color = accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                    } else {
                        Icon(
                            imageVector = appIcon(AppIconRole.BOOKMARK, isActive = post.hasSaved),
                            contentDescription = stringResource(R.string.instagram_bookmark_cd),
                            tint = if (post.hasSaved) accent else colors.textPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            if (post.caption.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize(
                            animationSpec = spring(
                                stiffness = Spring.StiffnessMediumLow,
                                dampingRatio = Spring.DampingRatioNoBouncy
                            )
                        )
                        .clickable(enabled = captionOverflowed || captionExpanded) {
                            captionExpanded = !captionExpanded
                        }
                        .padding(start = 14.dp, end = 14.dp, bottom = 20.dp)
                ) {
                    SelectionContainer {
                        Text(
                            text = post.caption,
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            maxLines = if (captionExpanded) Int.MAX_VALUE else 4,
                            overflow = TextOverflow.Ellipsis,
                            onTextLayout = { layout ->
                                if (!captionExpanded && layout.hasVisualOverflow) {
                                    captionOverflowed = true
                                }
                            }
                        )
                    }
                    if (captionOverflowed) {
                        Text(
                            text = stringResource(
                                if (captionExpanded) R.string.instagram_caption_less else R.string.instagram_caption_more
                            ),
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@UnstableApi
private class InMemoryDashDataSourceFactory(
    private val dashManifestXml: String,
    private val httpFactory: DataSource.Factory
) : DataSource.Factory {
    override fun createDataSource(): DataSource {
        val manifestBytes = dashManifestXml.toByteArray(Charsets.UTF_8)
        val httpDelegate = httpFactory.createDataSource()
        val memDelegate = ByteArrayDataSource(manifestBytes)
        return object : DataSource {
            private var active: DataSource = httpDelegate

            override fun addTransferListener(transferListener: TransferListener) {
                memDelegate.addTransferListener(transferListener)
                httpDelegate.addTransferListener(transferListener)
            }

            override fun open(dataSpec: DataSpec): Long {
                active = if (dataSpec.uri.scheme.equals("memdash", ignoreCase = true)) {
                    memDelegate
                } else {
                    httpDelegate
                }
                return active.open(dataSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                return active.read(buffer, offset, length)
            }

            override fun getUri(): Uri? = active.uri

            override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders

            override fun close() {
                active.close()
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun InstagramExoVideoSurface(
    videoUrl: String,
    dashManifest: String = "",
    userAgent: String,
    isMuted: Boolean,
    isPaused: Boolean,
    blur: Boolean,
    loopVideo: Boolean = true,
    seekToRequestMs: Long? = null,
    onSeekApplied: (() -> Unit)? = null,
    onPlaybackStateChanged: ((isReady: Boolean, isBuffering: Boolean, isEnded: Boolean, currentPosMs: Long, durationMs: Long) -> Unit)? = null,
    resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val latestIsPaused by rememberUpdatedState(isPaused)
    val latestOnPlayback by rememberUpdatedState(onPlaybackStateChanged)
    val latestOnSeekApplied by rememberUpdatedState(onSeekApplied)

    var isBuffering by remember { mutableStateOf(true) }
    var isReady by remember { mutableStateOf(false) }
    var playbackFailed by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }
    var fellBackToProgressive by remember { mutableStateOf(false) }
    var lastLoadedSignature by remember { mutableStateOf("") }

    val httpFactory = remember(userAgent) {
        OkHttpMediaDataSource.Factory(NetworkClient.mediaHttpClient)
            .setUserAgent(userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT })
            .setDefaultRequestProperties(
                mapOf(
                    "Referer" to "${InstagramClient.BASE_URL}/",
                    "Origin" to InstagramClient.BASE_URL
                )
            )
    }

    val player = remember(userAgent) {
        val trackSelector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setForceHighestSupportedBitrate(true)
                .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                .setMaxVideoBitrate(Int.MAX_VALUE)
                .setMinVideoBitrate(0)
                .setAllowVideoMixedMimeTypeAdaptiveness(true)
                .setAllowAudioMixedMimeTypeAdaptiveness(true)
                .build()
        }
        ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .build()
            .apply {
                videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
            }
    }

    val latestVideoUrl by rememberUpdatedState(videoUrl)
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                isReady = playbackState == Player.STATE_READY
                val ended = playbackState == Player.STATE_ENDED
                if (isReady) playbackFailed = false
                latestOnPlayback?.invoke(
                    isReady,
                    isBuffering,
                    ended,
                    player.currentPosition.coerceAtLeast(0L),
                    player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                val progUrl = latestVideoUrl
                if (!fellBackToProgressive && progUrl.isNotBlank()) {
                    fellBackToProgressive = true
                    playbackFailed = false
                    val savedPos = player.currentPosition.coerceAtLeast(0L)
                    val progSource = ProgressiveMediaSource.Factory(httpFactory)
                        .createMediaSource(MediaItem.fromUri(progUrl))
                    player.setMediaSource(progSource)
                    if (savedPos > 0L) player.seekTo(savedPos)
                    player.prepare()
                    player.playWhenReady = !latestIsPaused
                } else {
                    isBuffering = false
                    playbackFailed = true
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    // Load or seamlessly upgrade to original-quality DASH without losing playback position
    LaunchedEffect(player, dashManifest, videoUrl, retryTick) {
        val hasDash = dashManifest.contains("<MPD", ignoreCase = true)
        val signature = "${if (hasDash) "dash:${dashManifest.hashCode()}" else "prog:$videoUrl"}#$retryTick"
        if (signature == lastLoadedSignature) return@LaunchedEffect

        val upgradingSamePlayer = lastLoadedSignature.isNotBlank() && hasDash && !lastLoadedSignature.startsWith("dash:")
        val savedPos = if (upgradingSamePlayer) player.currentPosition.coerceAtLeast(0L) else 0L
        lastLoadedSignature = signature
        fellBackToProgressive = false
        playbackFailed = false
        isBuffering = true

        if (hasDash) {
            val dashFactory = DashMediaSource.Factory(
                InMemoryDashDataSourceFactory(dashManifest, httpFactory)
            )
            val dashItem = MediaItem.Builder()
                .setUri("memdash://manifest.mpd")
                .setMimeType(MimeTypes.APPLICATION_MPD)
                .build()
            player.setMediaSource(dashFactory.createMediaSource(dashItem))
        } else if (videoUrl.isNotBlank()) {
            val progSource = ProgressiveMediaSource.Factory(httpFactory)
                .createMediaSource(MediaItem.fromUri(videoUrl))
            player.setMediaSource(progSource)
        } else {
            isBuffering = false
            playbackFailed = true
            return@LaunchedEffect
        }
        if (savedPos > 0L) player.seekTo(savedPos)
        player.prepare()
        player.playWhenReady = !latestIsPaused
    }

    LaunchedEffect(player, loopVideo) {
        player.repeatMode = if (loopVideo) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }
    LaunchedEffect(player, isMuted) {
        player.volume = if (isMuted) 0f else 1f
    }
    LaunchedEffect(player, isPaused) {
        player.playWhenReady = !isPaused
    }
    LaunchedEffect(player, seekToRequestMs) {
        val target = seekToRequestMs ?: return@LaunchedEffect
        player.seekTo(target.coerceAtLeast(0L))
        latestOnSeekApplied?.invoke()
    }
    LaunchedEffect(player, onPlaybackStateChanged != null) {
        if (onPlaybackStateChanged == null) return@LaunchedEffect
        while (true) {
            delay(100L)
            val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
            latestOnPlayback?.invoke(
                player.playbackState == Player.STATE_READY,
                player.playbackState == Player.STATE_BUFFERING,
                player.playbackState == Player.STATE_ENDED,
                player.currentPosition.coerceAtLeast(0L),
                dur
            )
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    this.resizeMode = resizeMode
                    this.player = player
                }
            },
            update = {
                it.resizeMode = resizeMode
                it.player = player
            },
            modifier = Modifier.fillMaxSize().privacyImageBlur(enabled = blur)
        )
        if (isBuffering && !playbackFailed) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.4.dp,
                modifier = Modifier.size(30.dp).align(Alignment.Center)
            )
        } else if (playbackFailed) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.instagram_playback_error),
                    color = Color.White,
                    fontSize = 12.5.sp
                )
                Button(
                    onClick = { retryTick += 1 },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black
                    ),
                    modifier = Modifier.height(48.dp)
                ) {
                    Text(stringResource(R.string.instagram_retry), fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                }
            }
        }
    }
}
