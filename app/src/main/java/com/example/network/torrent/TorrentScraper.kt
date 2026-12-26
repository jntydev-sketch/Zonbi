package com.example.network.torrent

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.example.network.NetworkClient
import com.example.util.CentralCacheRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern
import kotlin.coroutines.resume
import kotlin.random.Random

object TorrentScraper {

    private const val XXXCLUB_BASE_URL = "https://xxxclub.to"
    private const val CF_PREFS_NAME = "xxxclub_cf_session_v1"
    private const val KEY_SOLVED_UA = "solved_user_agent"
    private const val KEY_SOLVED_AT_MS = "solved_at_ms"
    private const val PERSISTED_SESSION_MAX_AGE_MS = 12L * 60L * 60L * 1000L
    private const val WARM_WEBVIEW_IDLE_TIMEOUT_MS = 3L * 60L * 1000L
    private const val WEBVIEW_CHALLENGE_TIMEOUT_MS = 17_000L

    private val SD_PATTERN = Pattern.compile("\\bsd\\b")
    private val FHD_WORD_PATTERN = Pattern.compile("\\bfhd\\b")
    private val DETAIL_MAGNET_PATTERN = Pattern.compile("magnet:\\?xt=urn:btih:[^\"'\\s<>]+", Pattern.CASE_INSENSITIVE)
    private val DETAIL_QUALITY_PATTERN = Pattern.compile("(?i)(\\d{3,4}p|4K|8K|2160p|FHD)")
    private val JAV_CLEANUP_REGEX = Regex("[-_\\s]")
    private val TITLE_CLEANUP_REGEX = Regex("(?i)\\s*-\\s*XXXCLUB.*")
    private val ISO_DATE_REGEX = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val hostSemaphores = ConcurrentHashMap<String, Semaphore>()
    private val webViewSemaphore = Semaphore(1)
    private val cfBypassMutex = Mutex()
    private val warmWebViewMutex = Mutex()
    private val scraperScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val activityCallbackRegistered = AtomicBoolean(false)
    private val sessionRestoreAttempted = AtomicBoolean(false)
    private val warmReqCounter = AtomicInteger(0)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeActivityRef: WeakReference<Activity>? = null

    @Volatile
    private var webViewSolvedUserAgent: String? = null

    @Volatile
    private var lastWebViewSessionSolvedAtMs: Long = 0L

    @Volatile
    private var lastHeadlessCfFailureAtMs: Long = 0L

    @Volatile
    private var warmWebView: WebView? = null

    @Volatile
    private var warmWebViewOrigin: String = ""

    @Volatile
    private var warmWebViewIdleJob: Job? = null

    private val warmBridgeCallbacks = ConcurrentHashMap<String, CompletableDeferred<Pair<Int, String>>>()

    private class WarmNetBridge {
        @JavascriptInterface
        fun onFetchResult(reqId: String, status: Int, body: String) {
            warmBridgeCallbacks.remove(reqId)?.complete(status to body)
        }
    }

    init {
        CentralCacheRegistry.register { keepRatio ->
            if (keepRatio <= 0.50f) {
                destroyWarmWebViewAsync()
            }
        }
    }

    fun initialize(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        val app = appCtx as? Application
        if (app != null && activityCallbackRegistered.compareAndSet(false, true)) {
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    activeActivityRef = WeakReference(activity)
                }

                override fun onActivityStarted(activity: Activity) {
                    activeActivityRef = WeakReference(activity)
                }

                override fun onActivityResumed(activity: Activity) {
                    activeActivityRef = WeakReference(activity)
                }

                override fun onActivityPaused(activity: Activity) {}
                override fun onActivityStopped(activity: Activity) {}
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

                override fun onActivityDestroyed(activity: Activity) {
                    if (activeActivityRef?.get() === activity) {
                        activeActivityRef = null
                    }
                }
            })
        }
        if (context is Activity) {
            activeActivityRef = WeakReference(context)
        }
        restorePersistedSessionIfNeeded(appCtx)
    }

    private fun getLiveActivity(): Activity? =
        activeActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

    internal fun sanitizeWebViewUserAgent(rawUa: String?): String? {
        val trimmed = rawUa?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return trimmed
            .replace("; wv)", ")", ignoreCase = true)
            .replace("; wv;", ";", ignoreCase = true)
            .replace("Version/4.0 ", "", ignoreCase = true)
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    fun effectiveUserAgent(): String = webViewSolvedUserAgent ?: NetworkClient.DEFAULT_BROWSER_UA

    private fun getHostSemaphore(host: String): Semaphore {
        return hostSemaphores.getOrPut(host) { Semaphore(4) }
    }

    internal fun encodePathQuery(query: String): String {
        return URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
    }

    internal fun unescapeHtmlEntities(raw: String): String {
        return raw
            .replace("&amp;", "&")
            .replace("&#38;", "&")
            .replace("&quot;", "\"")
            .trim()
    }

    internal fun resolveXxxclubUrl(href: String): String {
        val clean = href.trim()
        return when {
            clean.startsWith("http://", ignoreCase = true) ||
                clean.startsWith("https://", ignoreCase = true) -> clean
            clean.startsWith("//") -> "https:$clean"
            clean.startsWith("/") -> "$XXXCLUB_BASE_URL$clean"
            else -> "$XXXCLUB_BASE_URL/$clean"
        }
    }

    internal fun isXxxclubUrl(urlStr: String): Boolean {
        val host = urlStr.toHttpUrlOrNull()?.host?.lowercase() ?: return urlStr.contains("xxxclub", ignoreCase = true)
        return host == "xxxclub.to" || host.endsWith(".xxxclub.to")
    }

    internal fun hasValidXxxclubDocument(html: String): Boolean {
        if (html.isBlank()) return false
        val lower = html.lowercase()
        return lower.contains("ul class=\"tsearch\"") ||
            lower.contains("class=\"tsearch\"") ||
            lower.contains("/torrents/details/") ||
            lower.contains("/torrents/search/") ||
            lower.contains("magnet:?xt=urn:btih:") ||
            (lower.contains("xxxclub") && lower.contains("<table"))
    }

    internal fun isCloudflareChallengeHtml(html: String): Boolean {
        if (html.isBlank()) return false
        val lower = html.lowercase()
        val isInterstitialTitle = (lower.contains("<title") && lower.contains("just a moment")) ||
            lower.contains("attention required! | cloudflare")
        if (isInterstitialTitle) return true

        if (hasValidXxxclubDocument(html)) return false

        return lower.contains("cf-browser-verification") ||
            lower.contains("cf-turnstile") ||
            lower.contains("cf-chl-widget") ||
            lower.contains("challenge-running") ||
            lower.contains("challenge-form") ||
            lower.contains("challenge-stage") ||
            lower.contains("turnstile-wrapper") ||
            lower.contains("cdn-cgi/challenge-platform") ||
            lower.contains("_cf_chl_opt") ||
            lower.contains("challenges.cloudflare.com") ||
            lower.contains("checking if the site connection is secure") ||
            lower.contains("enable javascript and cookies to continue") ||
            lower.contains("verify you are human")
    }

    internal fun isInteractiveTurnstileHtml(html: String): Boolean {
        if (!isCloudflareChallengeHtml(html)) return false
        val lower = html.lowercase()
        return lower.contains("cf-turnstile") ||
            lower.contains("cf-chl-widget") ||
            lower.contains("challenges.cloudflare.com/turnstile") ||
            lower.contains("verify you are human")
    }

    internal fun isCloudflareBlocked(
        responseCode: Int,
        cfMitigatedHeader: String?,
        body: String
    ): Boolean {
        if (cfMitigatedHeader?.equals("challenge", ignoreCase = true) == true) return true
        if (isCloudflareChallengeHtml(body)) return true
        val sample = if (body.length > 16_384) body.substring(0, 16_384) else body
        val lower = sample.lowercase()
        return (responseCode == 403 || responseCode == 503) &&
            (lower.contains("cloudflare") || lower.contains("cf-ray"))
    }

    private fun buildHtmlRequest(urlStr: String): Request {
        val httpUrl = urlStr.toHttpUrlOrNull()
        val referer = if (httpUrl != null) "${httpUrl.scheme}://${httpUrl.host}/" else "$XXXCLUB_BASE_URL/"
        return Request.Builder()
            .url(urlStr)
            .header("User-Agent", effectiveUserAgent())
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,image/apng,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Referer", referer)
            .header("Cache-Control", "no-cache")
            .header("Pragma", "no-cache")
            .build()
    }

    private fun executeOkHttpFetch(urlStr: String, timeoutMs: Long): Triple<Int, String?, String> {
        val client = NetworkClient.okHttpClient.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()

        client.newCall(buildHtmlRequest(urlStr)).execute().use { response ->
            val body = response.body?.string().orEmpty()
            return Triple(response.code, response.header("cf-mitigated"), body)
        }
    }

    private fun syncWebViewCookiesToOkHttp(loadedUrl: String): Boolean {
        var foundClearance = false
        try {
            val cookieManager = CookieManager.getInstance()
            cookieManager.flush()
            val parsedUrl = loadedUrl.toHttpUrlOrNull() ?: return false
            val host = parsedUrl.host
            val rootUrl = "${parsedUrl.scheme}://$host/"

            val rawCookieStrings = listOfNotNull(
                cookieManager.getCookie(loadedUrl),
                cookieManager.getCookie(rootUrl),
                if (isXxxclubUrl(loadedUrl)) cookieManager.getCookie("$XXXCLUB_BASE_URL/") else null
            ).filter { it.isNotBlank() }.distinct()

            for (cookieHeader in rawCookieStrings) {
                if (cookieHeader.contains("cf_clearance=", ignoreCase = true)) {
                    foundClearance = true
                }
                val okCookies = mutableListOf<Cookie>()
                for (part in cookieHeader.split(";")) {
                    val trimmed = part.trim()
                    if (trimmed.isEmpty()) continue
                    Cookie.parse(parsedUrl, trimmed)?.let { okCookies.add(it) }
                    val eqIdx = trimmed.indexOf('=')
                    if (eqIdx > 0) {
                        val name = trimmed.substring(0, eqIdx).trim()
                        val value = trimmed.substring(eqIdx + 1).trim()
                        if (name.isNotEmpty() && value.isNotEmpty()) {
                            NetworkClient.seedCookie(rootUrl, name, value, host)
                        }
                    }
                }
                if (okCookies.isNotEmpty()) {
                    NetworkClient.okHttpClient.cookieJar.saveFromResponse(parsedUrl, okCookies)
                }
            }
        } catch (_: Throwable) {}
        return foundClearance
    }

    private fun saveWebViewSession(url: String, userAgent: String?) {
        val cleanUa = sanitizeWebViewUserAgent(userAgent)
        if (!cleanUa.isNullOrBlank()) {
            webViewSolvedUserAgent = cleanUa
        }
        val solvedAt = System.currentTimeMillis()
        lastWebViewSessionSolvedAtMs = solvedAt
        lastHeadlessCfFailureAtMs = 0L
        appContext?.let { ctx ->
            runCatching {
                val prefs = ctx.getSharedPreferences(CF_PREFS_NAME, Context.MODE_PRIVATE)
                val editor = prefs.edit().putLong(KEY_SOLVED_AT_MS, solvedAt)
                if (!cleanUa.isNullOrBlank()) {
                    editor.putString(KEY_SOLVED_UA, cleanUa)
                }
                editor.apply()
            }
        }
        syncWebViewCookiesToOkHttp(url)
    }

    private fun restorePersistedSessionIfNeeded(context: Context) {
        if (!sessionRestoreAttempted.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        if (appContext == null) {
            appContext = appCtx
        }
        var savedAt = 0L
        runCatching {
            val prefs = appCtx.getSharedPreferences(CF_PREFS_NAME, Context.MODE_PRIVATE)
            val savedUa = sanitizeWebViewUserAgent(prefs.getString(KEY_SOLVED_UA, null))
            savedAt = prefs.getLong(KEY_SOLVED_AT_MS, 0L)
            if (!savedUa.isNullOrBlank() && webViewSolvedUserAgent == null) {
                webViewSolvedUserAgent = savedUa
            }
        }
        val hasClearanceOnDisk = syncWebViewCookiesToOkHttp("$XXXCLUB_BASE_URL/")
        if (hasClearanceOnDisk) {
            val now = System.currentTimeMillis()
            val isFresh = savedAt > 0L && (now - savedAt) < PERSISTED_SESSION_MAX_AGE_MS
            lastWebViewSessionSolvedAtMs = if (isFresh) savedAt else (now - 60_000L)
        } else {
            lastWebViewSessionSolvedAtMs = 0L
        }
    }

    private fun invalidateExpiredSession() {
        lastWebViewSessionSolvedAtMs = 0L
        appContext?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(CF_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_SOLVED_AT_MS)
                    .apply()
            }
        }
        destroyWarmWebViewAsync()
    }

    internal fun isWarmSessionActive(): Boolean {
        val solvedAt = lastWebViewSessionSolvedAtMs
        return solvedAt > 0L && (System.currentTimeMillis() - solvedAt) < PERSISTED_SESSION_MAX_AGE_MS
    }

    private fun scheduleWarmWebViewIdleEviction() {
        warmWebViewIdleJob?.cancel()
        warmWebViewIdleJob = scraperScope.launch {
            delay(WARM_WEBVIEW_IDLE_TIMEOUT_MS)
            if (warmBridgeCallbacks.isEmpty()) {
                destroyWarmWebViewAsync()
            }
        }
    }

    private fun destroyWarmWebViewAsync() {
        warmWebViewIdleJob?.cancel()
        warmWebViewIdleJob = null
        val existing = warmWebView
        warmWebView = null
        warmWebViewOrigin = ""
        warmBridgeCallbacks.values.forEach { it.cancel() }
        warmBridgeCallbacks.clear()
        if (existing != null) {
            Handler(Looper.getMainLooper()).post {
                runCatching { existing.stopLoading() }
                runCatching {
                    existing.webViewClient = WebViewClient()
                    existing.webChromeClient = null
                    existing.removeJavascriptInterface("__TorrentNetBridge")
                    existing.removeAllViews()
                    (existing.parent as? ViewGroup)?.removeView(existing)
                    existing.destroy()
                }
            }
        }
    }

    private fun promoteToWarmWebView(
        webView: WebView,
        host: FrameLayout?,
        resolvedUrl: String
    ): Boolean {
        val parsed = resolvedUrl.toHttpUrlOrNull() ?: return false
        val targetOrigin = "${parsed.scheme}://${parsed.host}"
        if (!isXxxclubUrl(resolvedUrl)) return false

        return runCatching {
            runCatching { (webView.parent as? ViewGroup)?.removeView(webView) }
            if (host != null) {
                runCatching { (host.parent as? ViewGroup)?.removeView(host) }
            }
            webView.webChromeClient = null
            webView.settings.loadsImagesAutomatically = false
            webView.settings.blockNetworkImage = true
            runCatching { webView.removeJavascriptInterface("__TorrentNetBridge") }
            webView.addJavascriptInterface(WarmNetBridge(), "__TorrentNetBridge")
            webView.webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    destroyWarmWebViewAsync()
                    return true
                }
            }
            val previousWarm = warmWebView
            warmWebView = webView
            warmWebViewOrigin = targetOrigin
            scheduleWarmWebViewIdleEviction()
            if (previousWarm != null && previousWarm !== webView) {
                runCatching {
                    previousWarm.stopLoading()
                    previousWarm.webViewClient = WebViewClient()
                    previousWarm.webChromeClient = null
                    previousWarm.removeJavascriptInterface("__TorrentNetBridge")
                    previousWarm.removeAllViews()
                    previousWarm.destroy()
                }
            }
            true
        }.getOrDefault(false)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun ensureWarmWebView(
        originBase: String,
        context: Context
    ): WebView? = warmWebViewMutex.withLock {
        val current = warmWebView
        if (current != null && warmWebViewOrigin.equals(originBase, ignoreCase = true)) {
            scheduleWarmWebViewIdleEviction()
            return@withLock current
        }

        val ready = withContext(Dispatchers.Main) {
            if (warmWebView != null) {
                runCatching {
                    warmWebView?.stopLoading()
                    warmWebView?.webViewClient = WebViewClient()
                    warmWebView?.webChromeClient = null
                    warmWebView?.removeJavascriptInterface("__TorrentNetBridge")
                    warmWebView?.removeAllViews()
                    warmWebView?.destroy()
                }
                warmWebView = null
                warmWebViewOrigin = ""
            }
            suspendCancellableCoroutine<WebView?> { continuation ->
                var wvRef: WebView? = null
                var completed = false
                val handler = Handler(Looper.getMainLooper())

                fun destroyTemp(view: WebView?) {
                    if (view == null) return
                    runCatching { view.stopLoading() }
                    runCatching {
                        view.webViewClient = WebViewClient()
                        view.webChromeClient = null
                        view.removeJavascriptInterface("__TorrentNetBridge")
                        view.removeAllViews()
                        view.destroy()
                    }
                }

                val timeoutRunnable = Runnable {
                    if (!completed) {
                        completed = true
                        handler.removeCallbacksAndMessages(null)
                        destroyTemp(wvRef)
                        wvRef = null
                        if (continuation.isActive) continuation.resume(null)
                    }
                }

                try {
                    val wv = WebView(context.applicationContext)
                    wvRef = wv
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(wv, true)

                    val settings = wv.settings
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.loadsImagesAutomatically = false
                    settings.blockNetworkImage = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    sanitizeWebViewUserAgent(settings.userAgentString)?.let { cleanUa ->
                        settings.userAgentString = cleanUa
                    }

                    wv.addJavascriptInterface(WarmNetBridge(), "__TorrentNetBridge")
                    wv.webChromeClient = WebChromeClient()

                    handler.postDelayed(timeoutRunnable, 9_000L)

                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                            if (completed || view == null || loadedUrl == "about:blank") return
                            val title = runCatching { view.title.orEmpty() }.getOrDefault("")
                            if (title.contains("Just a moment", ignoreCase = true) ||
                                title.contains("Attention Required", ignoreCase = true)
                            ) {
                                return
                            }
                            view.evaluateJavascript(
                                "(function(){ return document.documentElement ? document.documentElement.outerHTML : ''; })();"
                            ) { htmlJson ->
                                if (completed) return@evaluateJavascript
                                val rawHtml = decodeJsString(htmlJson)
                                if (rawHtml.isNotBlank() && !isCloudflareChallengeHtml(rawHtml)) {
                                    completed = true
                                    handler.removeCallbacksAndMessages(null)
                                    warmWebView = view
                                    warmWebViewOrigin = originBase
                                    scheduleWarmWebViewIdleEviction()
                                    saveWebViewSession(
                                        loadedUrl ?: originBase,
                                        runCatching { view.settings.userAgentString }.getOrNull()
                                    )
                                    if (continuation.isActive) continuation.resume(view)
                                } else if (isCloudflareChallengeHtml(rawHtml)) {
                                    invalidateExpiredSession()
                                    completed = true
                                    handler.removeCallbacksAndMessages(null)
                                    destroyTemp(view)
                                    wvRef = null
                                    if (continuation.isActive) continuation.resume(null)
                                }
                            }
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?
                        ): Boolean {
                            if (!completed) {
                                completed = true
                                handler.removeCallbacksAndMessages(null)
                                wvRef = null
                                if (continuation.isActive) continuation.resume(null)
                            }
                            destroyWarmWebViewAsync()
                            return true
                        }
                    }

                    continuation.invokeOnCancellation {
                        handler.post {
                            if (!completed) {
                                completed = true
                                handler.removeCallbacksAndMessages(null)
                                destroyTemp(wvRef)
                                wvRef = null
                            }
                        }
                    }

                    wv.loadUrl("${originBase.trimEnd('/')}/")
                } catch (_: Throwable) {
                    handler.removeCallbacksAndMessages(null)
                    destroyTemp(wvRef)
                    wvRef = null
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }
        ready
    }

    private suspend fun fetchViaWarmWebView(
        url: String,
        context: Context,
        timeoutMs: Long = 10_000L
    ): String? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        if (!isXxxclubUrl(url)) return null
        val originBase = "${parsed.scheme}://${parsed.host}"
        val wv = ensureWarmWebView(originBase, context) ?: return null

        val reqId = "tor_${warmReqCounter.incrementAndGet()}"
        val deferred = CompletableDeferred<Pair<Int, String>>()
        warmBridgeCallbacks[reqId] = deferred

        val js = """
            (function() {
                fetch(${JSONObject.quote(url)}, {
                    method: 'GET',
                    credentials: 'include',
                    redirect: 'follow'
                }).then(function(r) {
                    return r.text().then(function(t) {
                        window.__TorrentNetBridge.onFetchResult(${JSONObject.quote(reqId)}, r.status, t || '');
                    });
                }).catch(function() {
                    window.__TorrentNetBridge.onFetchResult(${JSONObject.quote(reqId)}, 0, '');
                });
            })();
        """.trimIndent()

        val result = try {
            withContext(Dispatchers.Main) {
                runCatching {
                    wv.evaluateJavascript(js, null)
                }.onFailure {
                    warmBridgeCallbacks.remove(reqId)?.complete(0 to "")
                }
            }
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            warmBridgeCallbacks.remove(reqId)
        }

        val status = result?.first ?: 0
        val body = result?.second.orEmpty()
        if (status in 200..299 && body.isNotBlank() && !isCloudflareChallengeHtml(body)) {
            return body
        }
        if (status == 403 || status == 503 || isCloudflareChallengeHtml(body)) {
            invalidateExpiredSession()
        }
        return null
    }

    private fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return if (raw.startsWith("\"") && raw.endsWith("\"")) {
            runCatching {
                org.json.JSONTokener(raw).nextValue().toString()
            }.getOrDefault(raw)
        } else {
            raw
        }
    }

    private fun looksLikeLoadedDocument(html: String): Boolean {
        if (html.isBlank() || isCloudflareChallengeHtml(html)) return false
        if (hasValidXxxclubDocument(html)) return true
        return html.length > 400 && html.contains("<body", ignoreCase = true)
    }

    suspend fun fetchHtml(
        urlStr: String,
        timeoutMs: Long = 10_000L,
        context: Context? = null
    ): String = withContext(Dispatchers.IO) {
        if (context != null) {
            initialize(context)
        }
        val host = urlStr.toHttpUrlOrNull()?.host ?: "default"
        val isXxxclub = isXxxclubUrl(urlStr)

        // Fast path: if xxxclub has an active WarmWebView session, execute same-origin fetch()
        // inside Chromium so TLS JA3/HTTP2 fingerprint + cf_clearance + User-Agent match 100%.
        if (isXxxclub && context != null && isWarmSessionActive()) {
            val warmHtml = fetchViaWarmWebView(urlStr, context, timeoutMs = timeoutMs.coerceAtLeast(9_000L))
            if (!warmHtml.isNullOrBlank()) {
                lastHeadlessCfFailureAtMs = 0L
                return@withContext warmHtml
            }
        }

        val sem = getHostSemaphore(host)
        var httpFailure: Exception? = null

        val directBody = sem.withPermit {
            var resultHtml: String? = null
            for (attempt in 0..1) {
                try {
                    val (code, cfMitigated, body) = executeOkHttpFetch(urlStr, timeoutMs)
                    val blocked = isCloudflareBlocked(code, cfMitigated, body)
                    if (code in 200..299 && !blocked) {
                        resultHtml = body
                        break
                    }
                    httpFailure = if (blocked) {
                        Exception("Cloudflare verification active on $host (HTTP $code)")
                    } else {
                        Exception("HTTP $code from $host")
                    }
                    break
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    httpFailure = e
                    val isRetryableIo = attempt == 0 && e is IOException
                    if (isRetryableIo) {
                        delay(250L)
                        continue
                    }
                    break
                }
            }
            resultHtml
        }

        if (directBody != null) {
            return@withContext directBody
        }

        // Fallback via WarmWebView / Window-attached WebView when Cloudflare or 403/503 blocks OkHttp
        val errMsg = httpFailure?.message.orEmpty()
        val shouldTryWebView = context != null && (
            errMsg.contains("Cloudflare", ignoreCase = true) ||
                errMsg.contains("HTTP 403", ignoreCase = true) ||
                errMsg.contains("HTTP 503", ignoreCase = true) ||
                isXxxclub
            )

        if (shouldTryWebView && context != null) {
            if (isXxxclub) {
                val solvedHtml = cfBypassMutex.withLock {
                    if (isWarmSessionActive()) {
                        val warmHtml = fetchViaWarmWebView(urlStr, context, timeoutMs = timeoutMs.coerceAtLeast(10_000L))
                        if (!warmHtml.isNullOrBlank()) {
                            lastHeadlessCfFailureAtMs = 0L
                            return@withLock warmHtml
                        }
                    }

                    val now = System.currentTimeMillis()
                    val recentlyFailedCf = (now - lastHeadlessCfFailureAtMs) < 12_000L &&
                        lastWebViewSessionSolvedAtMs < lastHeadlessCfFailureAtMs
                    if (recentlyFailedCf) {
                        return@withLock ""
                    }

                    val loaded = fetchHtmlWithWebView(urlStr, context)
                    if (loaded.isNotBlank() && !isCloudflareChallengeHtml(loaded)) {
                        lastHeadlessCfFailureAtMs = 0L
                        loaded
                    } else {
                        lastHeadlessCfFailureAtMs = System.currentTimeMillis()
                        ""
                    }
                }
                if (solvedHtml.isNotBlank()) {
                    return@withContext solvedHtml
                }
            } else {
                val loaded = fetchHtmlWithWebView(urlStr, context)
                if (loaded.isNotBlank() && !isCloudflareChallengeHtml(loaded)) {
                    return@withContext loaded
                }
            }
        }

        throw Exception("Failed to fetch $host page ($urlStr): ${httpFailure?.message ?: "Cloudflare verification required"}")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun fetchHtmlWithWebView(url: String, context: Context): String =
        webViewSemaphore.withPermit {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    var webViewRef: WebView? = null
                    var hostContainerRef: FrameLayout? = null
                    var isDestroyed = false
                    var isCompleted = false
                    var pollGeneration = 0
                    val handler = Handler(Looper.getMainLooper())

                    fun safeCleanupWebView() {
                        if (isDestroyed) return
                        isDestroyed = true
                        handler.removeCallbacksAndMessages(null)
                        val wv = webViewRef
                        webViewRef = null
                        val hostContainer = hostContainerRef
                        hostContainerRef = null
                        if (wv != null) {
                            runCatching { wv.stopLoading() }
                            runCatching {
                                wv.webViewClient = WebViewClient()
                                wv.webChromeClient = null
                                wv.removeJavascriptInterface("__TorrentNetBridge")
                                wv.removeAllViews()
                                (wv.parent as? ViewGroup)?.removeView(wv)
                                wv.destroy()
                            }
                        }
                        if (hostContainer != null) {
                            runCatching {
                                (hostContainer.parent as? ViewGroup)?.removeView(hostContainer)
                            }
                        }
                    }

                    val timeoutRunnable = Runnable {
                        if (!isCompleted) {
                            isCompleted = true
                            safeCleanupWebView()
                            if (continuation.isActive) continuation.resume("")
                        }
                    }

                    fun extractReadyDom(view: WebView?, loadedUrl: String?, attempt: Int, generation: Int) {
                        if (isCompleted || isDestroyed || view == null || generation != pollGeneration) return
                        val title = runCatching { view.title.orEmpty() }.getOrDefault("")
                        if (title.contains("Just a moment", ignoreCase = true) ||
                            title.contains("cf-browser-verification", ignoreCase = true) ||
                            title.contains("Attention Required", ignoreCase = true)
                        ) {
                            if (attempt >= 14) {
                                runCatching {
                                    view.evaluateJavascript(
                                        "(function() { return document.documentElement ? document.documentElement.outerHTML : ''; })();"
                                    ) { htmlJson ->
                                        if (isCompleted || isDestroyed || generation != pollGeneration) return@evaluateJavascript
                                        val probeHtml = decodeJsString(htmlJson)
                                        if (isInteractiveTurnstileHtml(probeHtml)) {
                                            isCompleted = true
                                            handler.removeCallbacks(timeoutRunnable)
                                            safeCleanupWebView()
                                            if (continuation.isActive) continuation.resume("")
                                        } else if (attempt < 20) {
                                            handler.postDelayed(
                                                { extractReadyDom(view, loadedUrl, attempt + 1, generation) },
                                                750L
                                            )
                                        } else {
                                            isCompleted = true
                                            handler.removeCallbacks(timeoutRunnable)
                                            safeCleanupWebView()
                                            if (continuation.isActive) continuation.resume("")
                                        }
                                    }
                                }.onFailure {
                                    if (attempt < 20) {
                                        handler.postDelayed(
                                            { extractReadyDom(view, loadedUrl, attempt + 1, generation) },
                                            750L
                                        )
                                    }
                                }
                            } else {
                                handler.postDelayed(
                                    { extractReadyDom(view, loadedUrl, attempt + 1, generation) },
                                    750L
                                )
                            }
                            return
                        }

                        runCatching {
                            view.evaluateJavascript(
                                "(function() { return document.documentElement ? document.documentElement.outerHTML : ''; })();"
                            ) { htmlJson ->
                                if (isCompleted || isDestroyed || generation != pollGeneration) return@evaluateJavascript
                                val rawHtml = decodeJsString(htmlJson)

                                if (!looksLikeLoadedDocument(rawHtml)) {
                                    if (attempt >= 14 && isInteractiveTurnstileHtml(rawHtml)) {
                                        isCompleted = true
                                        handler.removeCallbacks(timeoutRunnable)
                                        safeCleanupWebView()
                                        if (continuation.isActive) continuation.resume("")
                                        return@evaluateJavascript
                                    }
                                    if (attempt < 20) {
                                        handler.postDelayed(
                                            { extractReadyDom(view, loadedUrl, attempt + 1, generation) },
                                            750L
                                        )
                                    } else {
                                        isCompleted = true
                                        handler.removeCallbacks(timeoutRunnable)
                                        safeCleanupWebView()
                                        if (continuation.isActive) continuation.resume("")
                                    }
                                    return@evaluateJavascript
                                }

                                isCompleted = true
                                handler.removeCallbacks(timeoutRunnable)

                                val nativeUa = runCatching { view.settings.userAgentString }.getOrNull()
                                val resolvedUrl = loadedUrl ?: url
                                val promoted = promoteToWarmWebView(view, hostContainerRef, resolvedUrl)
                                if (promoted) {
                                    webViewRef = null
                                    hostContainerRef = null
                                } else {
                                    safeCleanupWebView()
                                }
                                saveWebViewSession(resolvedUrl, nativeUa)

                                if (continuation.isActive) continuation.resume(rawHtml)
                            }
                        }.onFailure {
                            if (!isCompleted) {
                                isCompleted = true
                                handler.removeCallbacks(timeoutRunnable)
                                safeCleanupWebView()
                                if (continuation.isActive) continuation.resume("")
                            }
                        }
                    }

                    try {
                        val webView = WebView(context.applicationContext)
                        webViewRef = webView

                        val liveActivity = getLiveActivity()
                        val contentRoot = liveActivity?.findViewById<ViewGroup>(android.R.id.content)
                        val decorGroup = liveActivity?.window?.decorView as? ViewGroup
                        if (contentRoot != null && contentRoot.childCount > 0) {
                            val host = FrameLayout(context.applicationContext).apply {
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                alpha = 1.0f
                                translationX = 0f
                                isFocusable = false
                                isFocusableInTouchMode = false
                                isClickable = false
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            }
                            webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                            host.addView(
                                webView,
                                FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            )
                            contentRoot.addView(host, 0)
                            hostContainerRef = host
                        } else if (decorGroup != null) {
                            val host = FrameLayout(context.applicationContext).apply {
                                layoutParams = ViewGroup.LayoutParams(1080, 1920)
                                translationX = -2000f
                                alpha = 1.0f
                                isFocusable = false
                                isFocusableInTouchMode = false
                                isClickable = false
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            }
                            webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                            host.addView(webView, ViewGroup.LayoutParams(1080, 1920))
                            decorGroup.addView(host)
                            hostContainerRef = host
                        } else {
                            webView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                            webView.measure(
                                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
                            )
                            webView.layout(0, 0, 1080, 1920)
                        }

                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(webView, true)

                        val settings: WebSettings = webView.settings
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.loadsImagesAutomatically = true
                        settings.blockNetworkImage = false
                        settings.mediaPlaybackRequiresUserGesture = true
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        // Keep real Android WebView UA (only strip "; wv") so Chromium TLS + JS signals match
                        sanitizeWebViewUserAgent(settings.userAgentString)?.let { cleanUa ->
                            settings.userAgentString = cleanUa
                        }

                        webView.webChromeClient = WebChromeClient()

                        handler.postDelayed(timeoutRunnable, WEBVIEW_CHALLENGE_TIMEOUT_MS)

                        webView.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                                if (isCompleted || isDestroyed) return
                                if (loadedUrl == "about:blank") return
                                val gen = ++pollGeneration
                                extractReadyDom(view, loadedUrl, 0, gen)
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                val errCode = error?.errorCode ?: 0
                                if (request?.isForMainFrame == true &&
                                    errCode != ERROR_CONNECT &&
                                    errCode != ERROR_HOST_LOOKUP &&
                                    errCode != ERROR_TIMEOUT &&
                                    errCode != ERROR_FAILED_SSL_HANDSHAKE
                                ) {
                                    return
                                }
                                if (request?.isForMainFrame == true && !isCompleted) {
                                    isCompleted = true
                                    handler.removeCallbacks(timeoutRunnable)
                                    safeCleanupWebView()
                                    if (continuation.isActive) continuation.resume("")
                                }
                            }

                            @SuppressLint("WebViewClientOnReceivedSslError")
                            override fun onReceivedSslError(
                                view: WebView?,
                                handlerSsl: SslErrorHandler?,
                                error: SslError?
                            ) {
                                handlerSsl?.cancel()
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                isCompleted = true
                                handler.removeCallbacks(timeoutRunnable)
                                safeCleanupWebView()
                                if (continuation.isActive) {
                                    continuation.resume("")
                                }
                                return true
                            }
                        }

                        continuation.invokeOnCancellation {
                            isCompleted = true
                            handler.removeCallbacksAndMessages(null)
                            handler.post {
                                safeCleanupWebView()
                            }
                        }

                        webView.loadUrl(url)
                    } catch (_: Throwable) {
                        isCompleted = true
                        handler.removeCallbacksAndMessages(null)
                        safeCleanupWebView()
                        if (continuation.isActive) continuation.resume("")
                    }
                }
            }
        }

    suspend fun directExtract(url: String, context: Context? = null): TorrentSearchResult? {
        val detailUrl = url.trim()
        if (!detailUrl.contains("xxxclub.to/torrents/details/", ignoreCase = true)) return null
        return try {
            val html = fetchHtml(detailUrl, timeoutMs = 10_000L, context = context)
            val parsed = parseXxxclubDetail(html, detailUrl) ?: return null
            if (parsed.hasResult) {
                parsed.copy(sourceSite = "xxxclub.to (Direct Extract)")
            } else null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    fun parseSukebei(html: String, javCode: String): TorrentSearchResult {
        val doc = Jsoup.parse(html)
        val rows = doc.select("tr")
        val normalizedJav = javCode.lowercase().replace(JAV_CLEANUP_REGEX, "")

        var fallbackRow: SukebeiRow? = null
        var k4Row: SukebeiRow? = null
        var fhd1080Row: SukebeiRow? = null
        var hdBareRow: SukebeiRow? = null

        for (tr in rows) {
            val titleElem = tr.select("td[colspan=\"2\"] a:not(.comments)").first()
                ?: tr.select("td a[title]").first()
                ?: continue

            val title = titleElem.text().ifBlank { titleElem.attr("title") }.trim()
            val magnetElem = tr.select("td a[href^=\"magnet:\"]").first() ?: continue
            val magnet = unescapeHtmlEntities(magnetElem.attr("href"))
            val viewHref = titleElem.attr("href")
            val viewUrl = if (viewHref.startsWith("http")) viewHref else "https://sukebei.nyaa.si$viewHref"

            if (title.isBlank() || magnet.isBlank()) continue
            if (!MagnetUtils.isValidMagnetUri(magnet)) continue

            val normTitle = title.lowercase().replace(JAV_CLEANUP_REGEX, "")
            if (!normTitle.contains(normalizedJav)) continue

            val upperTitle = title.uppercase()
            if (upperTitle.contains("VP9")) continue

            val row = SukebeiRow(title, magnet, viewUrl)
            if (fallbackRow == null) fallbackRow = row

            if (k4Row == null && (upperTitle.contains("4K") || upperTitle.contains("2160P"))) {
                k4Row = row
            }

            if (upperTitle.contains("FHD") || upperTitle.contains("1080P")) {
                if (fhd1080Row == null) fhd1080Row = row
            } else if (hdBareRow == null && upperTitle.contains("HD")) {
                hdBareRow = row
            }
        }

        val hdRow = fhd1080Row ?: hdBareRow ?: fallbackRow

        return TorrentSearchResult(
            magnet1080p = hdRow?.magnet,
            url1080p = hdRow?.viewUrl,
            magnet2160p = k4Row?.magnet,
            url2160p = k4Row?.viewUrl,
            sourceSite = "sukebei.nyaa.si"
        )
    }

    private data class SukebeiRow(val title: String, val magnet: String, val viewUrl: String)

    suspend fun searchSukebei(javCode: String, context: Context? = null): TorrentSearchResult {
        val encodedQuery = URLEncoder.encode(javCode.trim(), "UTF-8")
        val url = "https://sukebei.nyaa.si/?f=0&c=0_0&q=$encodedQuery&s=downloads&o=desc"
        return try {
            val html = fetchHtml(url, timeoutMs = 10_000L, context = context)
            parseSukebei(html, javCode)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            throw Exception("Sukebei blocked the request (Cloudflare) or failed: ${e.message}")
        }
    }

    fun parseXxxclubList(
        html: String,
        query: String,
        datePatterns: Set<String>,
        studios: List<String>,
        actors: List<String>
    ): List<TorrentCandidate> {
        return parseXxxclubListInternal(
            html = html,
            query = query,
            datePatterns = datePatterns,
            studios = studios,
            actors = actors,
            requireStrongDualAnchorWhenDateless = false
        )
    }

    private fun parseXxxclubListInternal(
        html: String,
        query: String,
        datePatterns: Set<String>,
        studios: List<String>,
        actors: List<String>,
        requireStrongDualAnchorWhenDateless: Boolean
    ): List<TorrentCandidate> {
        val doc = Jsoup.parse(html)
        val primaryRows = doc.select("ul.tsearch > li")
        val rows = when {
            primaryRows.isNotEmpty() -> primaryRows
            else -> {
                val secondary = doc.select("table.table tbody tr, div.tsearch-item, div.torrent-item")
                if (secondary.isNotEmpty()) {
                    secondary
                } else {
                    doc.select("a[href*=\"/torrents/details/\"]")
                        .mapNotNull { it.closest("li, tr, div") }
                        .distinct()
                }
            }
        }

        val candidates = mutableListOf<TorrentCandidate>()

        for (li in rows) {
            val titleElem = li.select("a[href^=\"/torrents/details/\"], a[href*=\"/torrents/details/\"]").first() ?: continue
            val title = titleElem.text().ifBlank { titleElem.attr("title") }.trim()
            val href = titleElem.attr("href").trim()
            if (title.isBlank() || href.isBlank()) continue
            val absoluteUrl = resolveXxxclubUrl(href)

            val magnetElem = li.select("a[href^=\"magnet:\"]").first()
            val rawEmbeddedMagnet = magnetElem?.attr("href")?.let(::unescapeHtmlEntities)?.ifBlank { null }
            val embeddedMagnet = rawEmbeddedMagnet?.takeIf { MagnetUtils.isValidMagnetUri(it) }

            val lowerTitle = title.lowercase()

            if (lowerTitle.contains("vp9")) continue

            if (datePatterns.isNotEmpty() && !DatePatterns.matchesAnyDatePattern(title, datePatterns)) {
                continue
            }

            if (lowerTitle.contains("480p") || lowerTitle.contains("720p") ||
                lowerTitle.contains(" sd ") || lowerTitle.contains("-sd") ||
                SD_PATTERN.matcher(lowerTitle).find()
            ) {
                continue
            }

            val isVr = lowerTitle.contains("vr") || lowerTitle.contains("virtualreality") ||
                lowerTitle.contains("vr180") || lowerTitle.contains("vr360") ||
                lowerTitle.contains("sbs") || lowerTitle.contains("sidebyside") ||
                lowerTitle.contains("4096p") || lowerTitle.contains("3600p") || lowerTitle.contains("5400p")
            val is4k = lowerTitle.contains("2160p") || lowerTitle.contains("4k") || lowerTitle.contains("uhd")
            val is1080p = lowerTitle.contains("1080p") || lowerTitle.contains("fullhd") ||
                lowerTitle.contains("full hd") || lowerTitle.contains("full.hd") ||
                lowerTitle.contains("full-hd") || FHD_WORD_PATTERN.matcher(lowerTitle).find() ||
                lowerTitle.contains("1080")

            if (!is4k && !is1080p && !isVr) continue

            val anchorResult = AnchorMatcher.checkAnchors(title, studios, actors, query)
            if (!anchorResult.isMatch) continue

            val score = AnchorMatcher.calculateScore(title, query, anchorResult.studioMatched, anchorResult.actorMatched)

            if (requireStrongDualAnchorWhenDateless) {
                val strongEnough = when {
                    studios.isNotEmpty() && actors.isNotEmpty() ->
                        anchorResult.studioMatched && anchorResult.actorMatched
                    actors.isNotEmpty() -> anchorResult.actorMatched && score >= 17
                    studios.isNotEmpty() -> anchorResult.studioMatched && score >= 17
                    else -> score >= 4
                }
                if (!strongEnough) continue
            }

            candidates.add(
                TorrentCandidate(
                    title = title,
                    detailUrl = absoluteUrl,
                    embeddedMagnet = embeddedMagnet,
                    score = score,
                    is4k = is4k,
                    is1080p = is1080p,
                    isVr = isVr
                )
            )
        }

        return candidates
    }

    fun findNextPageUrl(html: String): String? {
        val doc = Jsoup.parse(html)
        val links = doc.select("a")

        for (a in links) {
            val text = a.text().trim().lowercase()
            val titleAttr = a.attr("title").trim()
            val style = a.attr("style").lowercase()

            val isNextText = text.contains("next page") || text == "next" || titleAttr.equals("Next Page", ignoreCase = true)
            if (!isNextText) continue

            if (style.contains("-9999px") || style.contains("display:none") || style.contains("visibility:hidden")) {
                continue
            }

            val href = a.attr("href").trim()
            if (href.isNotBlank()) {
                return resolveXxxclubUrl(href)
            }
        }
        return null
    }

    fun parseXxxclubDetail(html: String, detailUrl: String): TorrentSearchResult? {
        var magnet: String? = null
        val matcher = DETAIL_MAGNET_PATTERN.matcher(html)
        while (matcher.find()) {
            val candidate = matcher.group(0)?.let(::unescapeHtmlEntities)
            if (candidate != null && MagnetUtils.isValidMagnetUri(candidate)) {
                magnet = candidate
                break
            }
        }

        val doc = Jsoup.parse(html)
        if (magnet == null) {
            for (elem in doc.select("a[href^=\"magnet:\"]")) {
                val candidate = unescapeHtmlEntities(elem.attr("href"))
                if (MagnetUtils.isValidMagnetUri(candidate)) {
                    magnet = candidate
                    break
                }
            }
        }
        if (magnet == null) return null

        val titleText = doc.title().replace(TITLE_CLEANUP_REGEX, "").ifBlank {
            doc.select("h1").text()
        }

        val qMatcher = DETAIL_QUALITY_PATTERN.matcher(titleText)
        val quality = if (qMatcher.find()) qMatcher.group(1)?.lowercase() ?: "1080p" else "1080p"
        val lowerTitle = titleText.lowercase()
        val isVr = quality.contains("vr") || lowerTitle.contains("vr") || lowerTitle.contains("virtualreality") ||
            lowerTitle.contains("vr180") || lowerTitle.contains("vr360") || lowerTitle.contains("sidebyside") ||
            lowerTitle.contains("sbs") || lowerTitle.contains("4096p") || lowerTitle.contains("3600p")
        val is4k = quality.contains("2160p") || quality.contains("4k") || quality.contains("8k")

        return when {
            isVr -> TorrentSearchResult(magnetVR = magnet, urlVR = detailUrl, sourceSite = "xxxclub.to")
            is4k -> TorrentSearchResult(magnet2160p = magnet, url2160p = detailUrl, sourceSite = "xxxclub.to")
            else -> TorrentSearchResult(magnet1080p = magnet, url1080p = detailUrl, sourceSite = "xxxclub.to")
        }
    }

    data class QueryCandidates(
        var best1080: TorrentCandidate? = null,
        var best4k: TorrentCandidate? = null,
        var bestVr: TorrentCandidate? = null,
        var fallback: TorrentCandidate? = null
    ) {
        private val ranked1080 = mutableListOf<TorrentCandidate>()
        private val ranked4k = mutableListOf<TorrentCandidate>()
        private val rankedVr = mutableListOf<TorrentCandidate>()

        fun topCandidates1080(): List<TorrentCandidate> =
            if (ranked1080.isNotEmpty()) ranked1080 else listOfNotNull(best1080)

        fun topCandidates4k(): List<TorrentCandidate> =
            if (ranked4k.isNotEmpty()) ranked4k else listOfNotNull(best4k)

        fun topCandidatesVr(): List<TorrentCandidate> =
            if (rankedVr.isNotEmpty()) rankedVr else listOfNotNull(bestVr)

        private fun insertRanked(list: MutableList<TorrentCandidate>, candidate: TorrentCandidate) {
            val existingIdx = list.indexOfFirst { it.detailUrl == candidate.detailUrl }
            if (existingIdx >= 0) {
                if (candidate.score > list[existingIdx].score ||
                    (candidate.embeddedMagnet != null && list[existingIdx].embeddedMagnet == null)
                ) {
                    list[existingIdx] = candidate
                }
            } else {
                list.add(candidate)
            }
            list.sortWith(
                compareByDescending<TorrentCandidate> { it.score }
                    .thenByDescending { it.embeddedMagnet != null }
            )
            if (list.size > 3) {
                list.subList(3, list.size).clear()
            }
        }

        fun evaluate(candidates: List<TorrentCandidate>) {
            for (c in candidates) {
                if (fallback == null || c.score > fallback!!.score) {
                    fallback = c
                }
                if (c.isVr) {
                    insertRanked(rankedVr, c)
                    bestVr = rankedVr.firstOrNull()
                }
                if (c.is4k) {
                    insertRanked(ranked4k, c)
                    best4k = ranked4k.firstOrNull()
                }
                if (c.is1080p) {
                    insertRanked(ranked1080, c)
                    best1080 = ranked1080.firstOrNull()
                }
            }
        }

        fun finalizeCandidates() {
            if (best1080 == null && best4k == null && bestVr == null && fallback != null) {
                if (fallback!!.isVr) {
                    insertRanked(rankedVr, fallback!!)
                    bestVr = fallback
                } else if (fallback!!.is4k) {
                    insertRanked(ranked4k, fallback!!)
                    best4k = fallback
                } else {
                    insertRanked(ranked1080, fallback!!)
                    best1080 = fallback
                }
            }
        }
    }

    private data class CachedSearchPage(
        val query: String,
        val html: String
    )

    private data class SearchOutcome(
        val candidates: QueryCandidates,
        val hadSuccessfulResponse: Boolean,
        val lastError: Exception?
    )

    suspend fun searchSingleQuery(
        query: String,
        datePatterns: Set<String>,
        studios: List<String>,
        actors: List<String>,
        context: Context? = null
    ): QueryCandidates {
        return searchSingleQueryInternal(
            query = query,
            datePatterns = datePatterns,
            studios = studios,
            actors = actors,
            context = context,
            cachedPages = null
        ).candidates
    }

    private suspend fun searchSingleQueryInternal(
        query: String,
        datePatterns: Set<String>,
        studios: List<String>,
        actors: List<String>,
        context: Context?,
        cachedPages: MutableList<CachedSearchPage>?
    ): SearchOutcome = coroutineScope {
        val encodedQ = encodePathQuery(query)
        val qc = QueryCandidates()
        var hadSuccessfulResponse = false
        var lastError: Exception? = null

        suspend fun fetchSearchPage(url: String): String {
            return try {
                val html = fetchHtml(url, timeoutMs = 10_000L, context = context)
                if (html.isNotBlank() && !isCloudflareChallengeHtml(html)) {
                    hadSuccessfulResponse = true
                    cachedPages?.add(CachedSearchPage(query, html))
                    html
                } else {
                    ""
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                lastError = e
                ""
            }
        }

        // Warm Cloudflare session on 1 request first before firing parallel category requests
        val cat2Html = if (!isWarmSessionActive()) {
            fetchSearchPage("$XXXCLUB_BASE_URL/torrents/search/2/$encodedQ")
        } else {
            ""
        }

        val cat2Deferred = if (cat2Html.isNotBlank() || !isWarmSessionActive()) null else async {
            fetchSearchPage("$XXXCLUB_BASE_URL/torrents/search/2/$encodedQ")
        }
        val cat4Deferred = async { fetchSearchPage("$XXXCLUB_BASE_URL/torrents/search/4/$encodedQ") }
        val cat6Deferred = async { fetchSearchPage("$XXXCLUB_BASE_URL/torrents/search/6/$encodedQ") }

        val finalCat2Html = cat2Deferred?.await() ?: cat2Html
        val cat4Html = cat4Deferred.await()
        val cat6Html = cat6Deferred.await()

        if (finalCat2Html.isNotBlank()) {
            qc.evaluate(parseXxxclubList(finalCat2Html, query, datePatterns, studios, actors))
        }
        if (cat4Html.isNotBlank()) {
            qc.evaluate(parseXxxclubList(cat4Html, query, datePatterns, studios, actors))
        }
        if (cat6Html.isNotBlank()) {
            qc.evaluate(parseXxxclubList(cat6Html, query, datePatterns, studios, actors))
        }

        val next2Url = if (qc.best1080 == null && finalCat2Html.isNotBlank()) findNextPageUrl(finalCat2Html) else null
        val next4Url = if (qc.best4k == null && cat4Html.isNotBlank()) findNextPageUrl(cat4Html) else null
        val next6Url = if (qc.bestVr == null && cat6Html.isNotBlank()) findNextPageUrl(cat6Html) else null

        if (next2Url != null || next4Url != null || next6Url != null) {
            val next2Def = async { if (next2Url != null) fetchSearchPage(next2Url) else "" }
            val next4Def = async { if (next4Url != null) fetchSearchPage(next4Url) else "" }
            val next6Def = async { if (next6Url != null) fetchSearchPage(next6Url) else "" }

            val next2Html = next2Def.await()
            val next4Html = next4Def.await()
            val next6Html = next6Def.await()
            if (next2Html.isNotBlank()) {
                qc.evaluate(parseXxxclubList(next2Html, query, datePatterns, studios, actors))
            }
            if (next4Html.isNotBlank()) {
                qc.evaluate(parseXxxclubList(next4Html, query, datePatterns, studios, actors))
            }
            if (next6Html.isNotBlank()) {
                qc.evaluate(parseXxxclubList(next6Html, query, datePatterns, studios, actors))
            }
        }

        if (qc.best1080 == null || qc.best4k == null || qc.bestVr == null) {
            val allHtml = fetchSearchPage("$XXXCLUB_BASE_URL/torrents/search/all/$encodedQ")
            if (allHtml.isNotBlank()) {
                qc.evaluate(parseXxxclubList(allHtml, query, datePatterns, studios, actors))

                if (qc.best1080 == null || qc.best4k == null || qc.bestVr == null) {
                    val allNextUrl = findNextPageUrl(allHtml)
                    if (allNextUrl != null) {
                        val allNextHtml = fetchSearchPage(allNextUrl)
                        if (allNextHtml.isNotBlank()) {
                            qc.evaluate(parseXxxclubList(allNextHtml, query, datePatterns, studios, actors))
                        }
                    }
                }
            }
        }

        qc.finalizeCandidates()
        SearchOutcome(
            candidates = qc,
            hadSuccessfulResponse = hadSuccessfulResponse,
            lastError = lastError
        )
    }

    private suspend fun resolveCandidatesToResult(
        matchedQuery: String,
        qc: QueryCandidates,
        context: Context?
    ): TorrentSearchResult? = coroutineScope {
        val top1080 = qc.topCandidates1080()
        val top4k = qc.topCandidates4k()
        val topVr = qc.topCandidatesVr()

        if (top1080.isEmpty() && top4k.isEmpty() && topVr.isEmpty()) return@coroutineScope null

        val primaryUrlsNeeded = listOfNotNull(
            top1080.firstOrNull()?.takeIf { it.embeddedMagnet == null }?.detailUrl,
            top4k.firstOrNull()?.takeIf { it.embeddedMagnet == null }?.detailUrl,
            topVr.firstOrNull()?.takeIf { it.embeddedMagnet == null }?.detailUrl
        ).distinct()

        val detailCache = ConcurrentHashMap<String, TorrentSearchResult>()

        if (primaryUrlsNeeded.isNotEmpty()) {
            primaryUrlsNeeded.map { url ->
                async {
                    try {
                        val html = fetchHtml(url, timeoutMs = 10_000L, context = context)
                        parseXxxclubDetail(html, url)?.let { detailCache[url] = it }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                    }
                }
            }.awaitAll()
        }

        suspend fun resolveQuality(
            candidates: List<TorrentCandidate>,
            extractor: (TorrentSearchResult) -> String?
        ): Pair<String?, String?> {
            for (cand in candidates) {
                val embedded = cand.embeddedMagnet?.takeIf { MagnetUtils.isValidMagnetUri(it) }
                if (embedded != null) {
                    return embedded to cand.detailUrl
                }
                val cachedDetail = detailCache[cand.detailUrl]
                    ?: try {
                        val html = fetchHtml(cand.detailUrl, timeoutMs = 10_000L, context = context)
                        parseXxxclubDetail(html, cand.detailUrl)?.also { detailCache[cand.detailUrl] = it }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        null
                    }
                val magnet = cachedDetail?.let(extractor)?.takeIf { MagnetUtils.isValidMagnetUri(it) }
                if (magnet != null) {
                    return magnet to cand.detailUrl
                }
            }
            return null to candidates.firstOrNull()?.detailUrl
        }

        val (mag1080, url1080) = resolveQuality(top1080) {
            it.magnet1080p ?: it.magnetVR ?: it.magnet2160p
        }
        val (mag4k, url4k) = resolveQuality(top4k) {
            it.magnet2160p
        }
        val (magVr, urlVr) = resolveQuality(topVr) {
            it.magnetVR ?: it.magnet2160p
        }

        if (MagnetUtils.isValidMagnetUri(mag1080) ||
            MagnetUtils.isValidMagnetUri(mag4k) ||
            MagnetUtils.isValidMagnetUri(magVr)
        ) {
            TorrentSearchResult(
                magnet1080p = mag1080?.takeIf { MagnetUtils.isValidMagnetUri(it) },
                url1080p = url1080,
                magnet2160p = mag4k?.takeIf { MagnetUtils.isValidMagnetUri(it) },
                url2160p = url4k,
                magnetVR = magVr?.takeIf { MagnetUtils.isValidMagnetUri(it) },
                urlVR = urlVr,
                sourceSite = "xxxclub.to",
                matchedQuery = matchedQuery
            )
        } else {
            null
        }
    }

    suspend fun executeQueriesLoop(
        queries: List<String>,
        datePatterns: Set<String>,
        studios: List<String>,
        actors: List<String>,
        context: Context? = null
    ): TorrentSearchResult? = coroutineScope {
        if (context != null) {
            initialize(context)
        }
        val cachedPages = java.util.Collections.synchronizedList(mutableListOf<CachedSearchPage>())
        var anySuccessfulHtml = false
        var lastFailure: Exception? = null
        var consecutiveFullFailures = 0

        var index = 0
        while (index < queries.size) {
            ensureActive()
            // On cold start (before WarmWebView session is active), test 1 query at a time
            // to avoid triggering Cloudflare rate limits with 6 simultaneous cold requests.
            val batchSize = if (isWarmSessionActive()) 2 else 1
            val batch = queries.subList(index, minOf(index + batchSize, queries.size))
            index += batch.size

            val outcomes = batch.map { q ->
                async {
                    ensureActive()
                    try {
                        val outcome = searchSingleQueryInternal(
                            query = q,
                            datePatterns = datePatterns,
                            studios = studios,
                            actors = actors,
                            context = context,
                            cachedPages = cachedPages
                        )
                        q to outcome
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        q to SearchOutcome(QueryCandidates(), hadSuccessfulResponse = false, lastError = e)
                    }
                }
            }.awaitAll()

            for ((query, outcome) in outcomes) {
                ensureActive()
                if (outcome.hadSuccessfulResponse) {
                    anySuccessfulHtml = true
                    consecutiveFullFailures = 0
                } else if (outcome.lastError != null) {
                    lastFailure = outcome.lastError
                    consecutiveFullFailures++
                }

                val resolved = resolveCandidatesToResult(query, outcome.candidates, context)
                if (resolved != null && resolved.hasResult) {
                    return@coroutineScope resolved
                }
            }

            // Fail fast instead of hammering 15+ queries if xxxclub.to is completely unreachable or blocked
            if (!anySuccessfulHtml && consecutiveFullFailures >= 2 && lastFailure != null) {
                throw lastFailure!!
            }

            delay(Random.nextLong(100, 260))
        }

        if (!anySuccessfulHtml && lastFailure != null) {
            throw lastFailure!!
        }

        if (datePatterns.isNotEmpty() && cachedPages.isNotEmpty()) {
            val canonicalDate = datePatterns.firstOrNull { ISO_DATE_REGEX.matches(it) }
            val adjacentPatterns = if (canonicalDate != null) {
                DatePatterns.generateAdjacentDayPatterns(date = canonicalDate)
            } else {
                emptySet()
            }

            if (adjacentPatterns.isNotEmpty()) {
                val adjQc = QueryCandidates()
                var adjMatchedQuery: String? = null
                for (page in cachedPages) {
                    val found = parseXxxclubList(page.html, page.query, adjacentPatterns, studios, actors)
                    if (found.isNotEmpty()) {
                        adjQc.evaluate(found)
                        if (adjMatchedQuery == null) adjMatchedQuery = page.query
                    }
                }
                adjQc.finalizeCandidates()
                if (adjMatchedQuery != null) {
                    val resolvedAdj = resolveCandidatesToResult(adjMatchedQuery, adjQc, context)
                    if (resolvedAdj != null && resolvedAdj.hasResult) {
                        return@coroutineScope resolvedAdj
                    }
                }
            }

            val datelessQc = QueryCandidates()
            var datelessMatchedQuery: String? = null
            for (page in cachedPages) {
                val found = parseXxxclubListInternal(
                    html = page.html,
                    query = page.query,
                    datePatterns = emptySet(),
                    studios = studios,
                    actors = actors,
                    requireStrongDualAnchorWhenDateless = true
                )
                if (found.isNotEmpty()) {
                    datelessQc.evaluate(found)
                    if (datelessMatchedQuery == null) datelessMatchedQuery = page.query
                }
            }
            datelessQc.finalizeCandidates()
            if (datelessMatchedQuery != null) {
                val resolvedDateless = resolveCandidatesToResult(datelessMatchedQuery, datelessQc, context)
                if (resolvedDateless != null && resolvedDateless.hasResult) {
                    return@coroutineScope resolvedDateless
                }
            }
        }

        null
    }
}
