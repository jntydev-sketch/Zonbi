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
import com.example.network.StashDbApiService
import com.example.network.StashPerformer
import com.example.util.CentralCacheRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern
import kotlin.coroutines.resume

/**
 * Unified, fast torrent search tool for xxxclub.to (western) and sukebei.nyaa.si (JAV).
 * Includes shared WarmWebView + OkHttp + Cloudflare bypass transport with AbortController cancellation.
 */
object Xxxclub {

    private const val BASE_URL = "https://xxxclub.to"
    private const val CF_PREFS_NAME = "xxxclub_cf_session_v1"
    private const val KEY_SOLVED_UA = "solved_user_agent"
    private const val KEY_SOLVED_AT_MS = "solved_at_ms"
    private const val PERSISTED_SESSION_MAX_AGE_MS = 12L * 60L * 60L * 1000L
    private const val WARM_WEBVIEW_IDLE_TIMEOUT_MS = 3L * 60L * 1000L
    private const val WEBVIEW_CHALLENGE_TIMEOUT_MS = 17_000L

    private const val CATEGORY_1080 = "2"
    private const val CATEGORY_2160 = "4"
    private const val CATEGORY_VR = "6"

    private val JAV_PATTERN = Pattern.compile("([a-zA-Z0-9]{2,6}-\\d{2,6})")
    private val HTTP_URL_PATTERN = Pattern.compile("(?i)^https?://.*")
    private val PUNCTUATION_PATTERN = Pattern.compile("[,.'’\\-]+")
    private val JAV_CLEANUP_REGEX = Regex("[-_\\s]")
    private val TITLE_CLEANUP_REGEX = Regex("(?i)\\s*-\\s*XXXCLUB.*")
    private val DETAIL_MAGNET_PATTERN = Pattern.compile("magnet:\\?xt=urn:btih:[^\"'\\s<>]+", Pattern.CASE_INSENSITIVE)
    private val DETAIL_QUALITY_PATTERN = Pattern.compile("(?i)(\\d{3,4}p|4K|8K|2160p|FHD)")

    private val SD_WORD_PATTERN = Pattern.compile("\\bsd\\b")
    private val FHD_WORD_PATTERN = Pattern.compile("\\bfhd\\b")
    private val NON_ALNUM_SPACE_REGEX = Regex("[^a-zA-Z0-9\\s]+")
    private val NON_ALNUM_REGEX = Regex("[^a-zA-Z0-9]+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val SCORELAND_REGEX = Regex("(?i)\\bscore\\s*land\\b")
    private val ISO_DATE_PREFIX_REGEX = Regex("^(\\d{4})[-./](\\d{1,2})[-./](\\d{1,2})")
    private val SHORT_DATE_REGEX = Regex("^(\\d{2})\\s+(\\d{2})\\s+(\\d{2})$")
    private val CAT_LINK_ID_REGEX = Regex("/(?:torrents/search|category|browse|cat)/(\\d+)(?:/|\\?|$)")
    private val CAT_1080_REGEX = Regex("(?i)(1080p?\\s*/\\s*full\\s*hd|full\\s*hd\\s*/\\s*1080p?)")
    private val CAT_2160_REGEX = Regex("(?i)(2160p?\\s*/\\s*uhd\\s*/\\s*4k|2160p?\\s*/\\s*4k|4k\\s*/\\s*uhd|uhd\\s*/\\s*4k)")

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

    // -------------------------------------------------------------------------
    // Session & Network Transport (Cloudflare / WarmWebView / OkHttp)
    // -------------------------------------------------------------------------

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

    private fun sanitizeWebViewUserAgent(rawUa: String?): String? {
        val trimmed = rawUa?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return trimmed
            .replace("; wv)", ")", ignoreCase = true)
            .replace("; wv;", ";", ignoreCase = true)
            .replace("Version/4.0 ", "", ignoreCase = true)
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    fun effectiveUserAgent(): String = webViewSolvedUserAgent ?: NetworkClient.DEFAULT_BROWSER_UA

    private fun getHostSemaphore(host: String): Semaphore =
        hostSemaphores.getOrPut(host) { Semaphore(4) }

    internal fun encodePathQuery(query: String): String =
        URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")

    internal fun unescapeHtmlEntities(raw: String): String =
        raw.replace("&amp;", "&").replace("&#38;", "&").replace("&quot;", "\"").trim()

    internal fun resolveXxxclubUrl(href: String): String {
        val clean = href.trim()
        return when {
            clean.startsWith("http://", ignoreCase = true) ||
                clean.startsWith("https://", ignoreCase = true) -> clean
            clean.startsWith("//") -> "https:$clean"
            clean.startsWith("/") -> "$BASE_URL$clean"
            else -> "$BASE_URL/$clean"
        }
    }

    private fun isXxxclubUrl(urlStr: String): Boolean {
        val host = urlStr.toHttpUrlOrNull()?.host?.lowercase(Locale.US)
            ?: return urlStr.contains("xxxclub", ignoreCase = true)
        return host == "xxxclub.to" || host.endsWith(".xxxclub.to")
    }

    private fun hasValidXxxclubDocument(html: String): Boolean {
        if (html.isBlank()) return false
        val lower = html.lowercase(Locale.US)
        return lower.contains("ul class=\"tsearch\"") ||
            lower.contains("class=\"tsearch\"") ||
            lower.contains("/torrents/details/") ||
            lower.contains("/torrents/search/") ||
            lower.contains("magnet:?xt=urn:btih:") ||
            (lower.contains("xxxclub") && lower.contains("<table"))
    }

    private fun isCloudflareChallengeHtml(html: String): Boolean {
        if (html.isBlank()) return false
        val lower = html.lowercase(Locale.US)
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

    private fun isInteractiveTurnstileHtml(html: String): Boolean {
        if (!isCloudflareChallengeHtml(html)) return false
        val lower = html.lowercase(Locale.US)
        return lower.contains("cf-turnstile") ||
            lower.contains("cf-chl-widget") ||
            lower.contains("challenges.cloudflare.com/turnstile") ||
            lower.contains("verify you are human")
    }

    private fun isCloudflareBlocked(
        responseCode: Int,
        cfMitigatedHeader: String?,
        body: String
    ): Boolean {
        if (cfMitigatedHeader?.equals("challenge", ignoreCase = true) == true) return true
        if (isCloudflareChallengeHtml(body)) return true
        val sample = if (body.length > 16_384) body.substring(0, 16_384) else body
        val lower = sample.lowercase(Locale.US)
        return (responseCode == 403 || responseCode == 503) &&
            (lower.contains("cloudflare") || lower.contains("cf-ray"))
    }

    private fun buildHtmlRequest(urlStr: String): Request {
        val httpUrl = urlStr.toHttpUrlOrNull()
        val referer = if (httpUrl != null) "${httpUrl.scheme}://${httpUrl.host}/" else "$BASE_URL/"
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
                if (isXxxclubUrl(loadedUrl)) cookieManager.getCookie("$BASE_URL/") else null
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
        if (!cleanUa.isNullOrBlank()) webViewSolvedUserAgent = cleanUa
        val solvedAt = System.currentTimeMillis()
        lastWebViewSessionSolvedAtMs = solvedAt
        lastHeadlessCfFailureAtMs = 0L
        appContext?.let { ctx ->
            runCatching {
                val editor = ctx.getSharedPreferences(CF_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_SOLVED_AT_MS, solvedAt)
                if (!cleanUa.isNullOrBlank()) editor.putString(KEY_SOLVED_UA, cleanUa)
                editor.apply()
            }
        }
        syncWebViewCookiesToOkHttp(url)
    }

    private fun restorePersistedSessionIfNeeded(context: Context) {
        if (!sessionRestoreAttempted.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        if (appContext == null) appContext = appCtx
        var savedAt = 0L
        runCatching {
            val prefs = appCtx.getSharedPreferences(CF_PREFS_NAME, Context.MODE_PRIVATE)
            val savedUa = sanitizeWebViewUserAgent(prefs.getString(KEY_SOLVED_UA, null))
            savedAt = prefs.getLong(KEY_SOLVED_AT_MS, 0L)
            if (!savedUa.isNullOrBlank() && webViewSolvedUserAgent == null) {
                webViewSolvedUserAgent = savedUa
            }
        }
        val hasClearanceOnDisk = syncWebViewCookiesToOkHttp("$BASE_URL/")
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

    private fun isWarmSessionActive(): Boolean {
        val solvedAt = lastWebViewSessionSolvedAtMs
        return solvedAt > 0L && (System.currentTimeMillis() - solvedAt) < PERSISTED_SESSION_MAX_AGE_MS
    }

    private fun scheduleWarmWebViewIdleEviction() {
        warmWebViewIdleJob?.cancel()
        warmWebViewIdleJob = scraperScope.launch {
            delay(WARM_WEBVIEW_IDLE_TIMEOUT_MS)
            if (warmBridgeCallbacks.isEmpty()) destroyWarmWebViewAsync()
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
            if (host != null) runCatching { (host.parent as? ViewGroup)?.removeView(host) }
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
                    sanitizeWebViewUserAgent(settings.userAgentString)?.let { settings.userAgentString = it }

                    wv.addJavascriptInterface(WarmNetBridge(), "__TorrentNetBridge")
                    wv.webChromeClient = WebChromeClient()
                    handler.postDelayed(timeoutRunnable, 9_000L)

                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                            if (completed || view == null || loadedUrl == "about:blank") return
                            val title = runCatching { view.title.orEmpty() }.getOrDefault("")
                            if (title.contains("Just a moment", ignoreCase = true) ||
                                title.contains("Attention Required", ignoreCase = true)
                            ) return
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
    ): Pair<Int, String>? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        if (!isXxxclubUrl(url)) return null
        val originBase = "${parsed.scheme}://${parsed.host}"
        val wv = ensureWarmWebView(originBase, context) ?: return null

        val reqId = "tor_${warmReqCounter.incrementAndGet()}"
        val deferred = CompletableDeferred<Pair<Int, String>>()
        warmBridgeCallbacks[reqId] = deferred

        val js = """
            (function() {
                window.__torrentAbortControllers = window.__torrentAbortControllers || {};
                var ctrl = (typeof AbortController !== 'undefined') ? new AbortController() : null;
                if (ctrl) window.__torrentAbortControllers[${JSONObject.quote(reqId)}] = ctrl;
                var opts = {
                    method: 'GET',
                    credentials: 'include',
                    redirect: 'follow'
                };
                if (ctrl) opts.signal = ctrl.signal;
                fetch(${JSONObject.quote(url)}, opts).then(function(r) {
                    return r.text().then(function(t) {
                        if (window.__torrentAbortControllers) delete window.__torrentAbortControllers[${JSONObject.quote(reqId)}];
                        window.__TorrentNetBridge.onFetchResult(${JSONObject.quote(reqId)}, r.status, t || '');
                    });
                }).catch(function() {
                    if (window.__torrentAbortControllers) delete window.__torrentAbortControllers[${JSONObject.quote(reqId)}];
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
            if (!deferred.isCompleted) {
                val abortJs = """
                    (function() {
                        var map = window.__torrentAbortControllers;
                        if (map && map[${JSONObject.quote(reqId)}]) {
                            try { map[${JSONObject.quote(reqId)}].abort(); } catch (e) {}
                            delete map[${JSONObject.quote(reqId)}];
                        }
                    })();
                """.trimIndent()
                Handler(Looper.getMainLooper()).post {
                    runCatching { wv.evaluateJavascript(abortJs, null) }
                }
            }
        }

        val status = result?.first ?: 0
        val body = result?.second.orEmpty()
        if (status in 200..299 && body.isNotBlank() && !isCloudflareChallengeHtml(body)) {
            return status to body
        }
        if (status == 404 || status == 410) {
            return status to ""
        }
        if (isCloudflareChallengeHtml(body) ||
            ((status == 403 || status == 503) && body.contains("cloudflare", ignoreCase = true))
        ) {
            invalidateExpiredSession()
        }
        return null
    }

    private fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return if (raw.startsWith("\"") && raw.endsWith("\"")) {
            runCatching { JSONTokener(raw).nextValue().toString() }.getOrDefault(raw)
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
        if (context != null) initialize(context)
        val host = urlStr.toHttpUrlOrNull()?.host ?: "default"
        val isXxxclub = isXxxclubUrl(urlStr)

        if (isXxxclub && context != null && isWarmSessionActive()) {
            val warmRes = fetchViaWarmWebView(urlStr, context, timeoutMs = timeoutMs.coerceAtLeast(5_000L))
            if (warmRes != null) {
                lastHeadlessCfFailureAtMs = 0L
                return@withContext warmRes.second
            }
            if (!currentCoroutineContext().isActive) throw CancellationException()
        }

        val sem = getHostSemaphore(host)
        var httpFailure: Exception? = null
        var definitiveEmpty = false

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
                    if (!blocked && (code == 404 || code == 410)) {
                        definitiveEmpty = true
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
                    if (attempt == 0 && e is IOException) {
                        delay(250L)
                        continue
                    }
                    break
                }
            }
            resultHtml
        }

        if (definitiveEmpty) return@withContext ""
        if (directBody != null) return@withContext directBody

        val errMsg = httpFailure?.message.orEmpty()
        val isCfOrChallenge = errMsg.contains("Cloudflare", ignoreCase = true) ||
            errMsg.contains("HTTP 403", ignoreCase = true) ||
            errMsg.contains("HTTP 503", ignoreCase = true)
        val shouldTryWebView = context != null && (
            isCfOrChallenge || (isXxxclub && !errMsg.startsWith("HTTP 4") && !errMsg.startsWith("HTTP 5"))
            )

        if (shouldTryWebView && context != null) {
            if (isXxxclub) {
                val solvedHtml = cfBypassMutex.withLock {
                    if (!currentCoroutineContext().isActive) throw CancellationException()
                    if (isWarmSessionActive()) {
                        val warmRes = fetchViaWarmWebView(urlStr, context, timeoutMs = timeoutMs.coerceAtLeast(5_000L))
                        if (warmRes != null) {
                            lastHeadlessCfFailureAtMs = 0L
                            return@withLock warmRes.second
                        }
                        if (!currentCoroutineContext().isActive) throw CancellationException()
                    }
                    val now = System.currentTimeMillis()
                    val recentlyFailedCf = (now - lastHeadlessCfFailureAtMs) < 12_000L &&
                        lastWebViewSessionSolvedAtMs < lastHeadlessCfFailureAtMs
                    if (recentlyFailedCf) return@withLock ""

                    val loaded = fetchHtmlWithWebView(urlStr, context)
                    if (!currentCoroutineContext().isActive) throw CancellationException()
                    if (loaded.isNotBlank() && !isCloudflareChallengeHtml(loaded)) {
                        lastHeadlessCfFailureAtMs = 0L
                        loaded
                    } else {
                        lastHeadlessCfFailureAtMs = System.currentTimeMillis()
                        ""
                    }
                }
                if (solvedHtml.isNotBlank()) return@withContext solvedHtml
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
                            runCatching { (hostContainer.parent as? ViewGroup)?.removeView(hostContainer) }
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
                                        if (isInteractiveTurnstileHtml(probeHtml) || attempt >= 20) {
                                            isCompleted = true
                                            handler.removeCallbacks(timeoutRunnable)
                                            safeCleanupWebView()
                                            if (continuation.isActive) continuation.resume("")
                                        } else {
                                            handler.postDelayed(
                                                { extractReadyDom(view, loadedUrl, attempt + 1, generation) },
                                                750L
                                            )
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
                                    if ((attempt >= 14 && isInteractiveTurnstileHtml(rawHtml)) || attempt >= 20) {
                                        isCompleted = true
                                        handler.removeCallbacks(timeoutRunnable)
                                        safeCleanupWebView()
                                        if (continuation.isActive) continuation.resume("")
                                    } else {
                                        handler.postDelayed(
                                            { extractReadyDom(view, loadedUrl, attempt + 1, generation) },
                                            750L
                                        )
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
                        sanitizeWebViewUserAgent(settings.userAgentString)?.let { settings.userAgentString = it }

                        webView.webChromeClient = WebChromeClient()
                        handler.postDelayed(timeoutRunnable, WEBVIEW_CHALLENGE_TIMEOUT_MS)

                        webView.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                                if (isCompleted || isDestroyed || loadedUrl == "about:blank") return
                                extractReadyDom(view, loadedUrl, 0, ++pollGeneration)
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
                                ) return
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
                                if (continuation.isActive) continuation.resume("")
                                return true
                            }
                        }

                        continuation.invokeOnCancellation {
                            isCompleted = true
                            handler.removeCallbacksAndMessages(null)
                            handler.post { safeCleanupWebView() }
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

    // -------------------------------------------------------------------------
    // Direct Extract & JAV Torrent (Sukebei — preserved verbatim)
    // -------------------------------------------------------------------------

    suspend fun directExtract(url: String, context: Context? = null): TorrentSearchResult? {
        val detailUrl = url.trim()
        if (!detailUrl.contains("xxxclub.to/torrents/details/", ignoreCase = true)) return null
        return try {
            val html = fetchHtml(detailUrl, timeoutMs = 10_000L, context = context)
            val parsed = parseXxxclubDetail(html, detailUrl) ?: return null
            if (parsed.hasResult) parsed.copy(sourceSite = "xxxclub.to (Direct Extract)") else null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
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
        val quality = if (qMatcher.find()) qMatcher.group(1)?.lowercase(Locale.US) ?: "1080p" else "1080p"
        val lowerTitle = titleText.lowercase(Locale.US)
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

    private data class SukebeiRow(val title: String, val magnet: String, val viewUrl: String)

    fun parseSukebei(html: String, javCode: String): TorrentSearchResult {
        val doc = Jsoup.parse(html)
        val rows = doc.select("tr")
        val normalizedJav = javCode.lowercase(Locale.US).replace(JAV_CLEANUP_REGEX, "")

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

            val normTitle = title.lowercase(Locale.US).replace(JAV_CLEANUP_REGEX, "")
            if (!normTitle.contains(normalizedJav)) continue

            val upperTitle = title.uppercase(Locale.US)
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

    // -------------------------------------------------------------------------
    // xxxclub.kt Fast Western Search (Single Query + Multi-Actor + Category)
    // -------------------------------------------------------------------------

    fun cleanTitle(title: String?): String {
        if (title.isNullOrBlank()) return ""
        val trimmed = title.trim()
        if (HTTP_URL_PATTERN.matcher(trimmed).matches()) return ""
        val noPunct = PUNCTUATION_PATTERN.matcher(trimmed).replaceAll(" ")
        return noPunct.replace(WHITESPACE_REGEX, " ").trim()
    }

    fun extractJavCode(title: String?): String? {
        if (title.isNullOrBlank()) return null
        val matcher = JAV_PATTERN.matcher(title)
        return if (matcher.find()) matcher.group(1)?.uppercase(Locale.US) else null
    }

    fun hasJavCode(title: String?): Boolean = extractJavCode(title) != null

    fun isReadyForWesternSearch(title: String?): Boolean = !hasJavCode(title)

    fun extractAllowedPerformers(
        performers: List<StashPerformer>,
        blockMalePerformers: Boolean
    ): List<String> {
        return performers
            .filter { StashDbApiService.isPerformerAllowed(it, blockMalePerformers) }
            .map { it.name.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun formatSceneDate(assignedDateMs: Long?): String {
        if (assignedDateMs == null || assignedDateMs <= 0L) return ""
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.time = Date(assignedDateMs)
        return String.format(
            Locale.US,
            "%02d %02d %02d",
            cal.get(Calendar.YEAR) % 100,
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    fun formatSceneDateFromString(rawDate: String?): String {
        val trimmed = rawDate?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        if (SHORT_DATE_REGEX.matchEntire(trimmed) != null) return trimmed

        val isoMatch = ISO_DATE_PREFIX_REGEX.find(trimmed)
        if (isoMatch != null) {
            val year = isoMatch.groupValues[1].toIntOrNull()
            val month = isoMatch.groupValues[2].toIntOrNull()
            val day = isoMatch.groupValues[3].toIntOrNull()
            if (year != null && month in 1..12 && day in 1..31) {
                return String.format(Locale.US, "%02d %02d %02d", year % 100, month, day)
            }
        }

        val parsedMs = StashDbApiService.parseDateToMillis(trimmed)
        if (parsedMs != null && parsedMs > 0L) return formatSceneDate(parsedMs)

        return runCatching {
            val parser = SimpleDateFormat("yy MM dd", Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("UTC")
            }
            parser.parse(trimmed)?.let { formatSceneDate(it.time) }.orEmpty()
        }.getOrDefault("")
    }

    fun normalizeStudioName(rawStudio: String?): String {
        val trimmed = rawStudio?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""

        val lower = trimmed.lowercase(Locale.US)
        if (lower.contains("scoreland") || lower.contains("score land")) return "PornMegaLoad"

        val compactLower = lower.replace(NON_ALNUM_REGEX, "")
        if (compactLower == "housewife1on1") return "Housewife on1"

        val expanded = trimmed.replace("&", "and")
        val noPunct = NON_ALNUM_SPACE_REGEX.replace(expanded, "")
        return WHITESPACE_REGEX.replace(noPunct, "").trim()
    }

    private fun buildDateMatchTokens(dateStr: String): Set<String> {
        val parts = dateStr.trim().split(WHITESPACE_REGEX)
        if (parts.size != 3) return emptySet()
        val yy = parts[0]
        val mm = parts[1]
        val dd = parts[2]
        if (yy.length != 2 || mm.length != 2 || dd.length != 2) return emptySet()
        val yyyy = if ((yy.toIntOrNull() ?: 0) >= 70) "19$yy" else "20$yy"
        return linkedSetOf(
            "$yy $mm $dd",
            "$yy.$mm.$dd",
            "$yy-$mm-$dd",
            "$yy/$mm/$dd",
            "$yyyy $mm $dd",
            "$yyyy.$mm.$dd",
            "$yyyy-$mm-$dd",
            "$yyyy/$mm/$dd"
        )
    }

    private fun replaceScorelandToken(text: String): String =
        SCORELAND_REGEX.replace(text, "PornMegaLoad")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

    fun buildFastQueries(
        title: String?,
        actors: List<String>,
        studios: List<String>,
        dateStr: String
    ): List<String> {
        val cleanActors = actors.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val rawStudio = studios.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val effectiveRawStudio = if (rawStudio.isBlank() &&
            !title.isNullOrBlank() &&
            SCORELAND_REGEX.containsMatchIn(title)
        ) {
            "Scoreland"
        } else {
            rawStudio
        }
        val normStudio = normalizeStudioName(effectiveRawStudio)
        val firstActor = cleanActors.firstOrNull().orEmpty()

        val singleQuery = replaceScorelandToken(
            listOf(normStudio, dateStr, firstActor)
                .filter { it.isNotBlank() }
                .joinToString(" ")
        )
        return if (singleQuery.isNotBlank()) listOf(singleQuery) else emptyList()
    }

    private fun countMatchedActors(
        lowerTitle: String,
        matchedDateToken: String?,
        actors: List<String>
    ): Int {
        if (actors.isEmpty()) return 0

        val postDateRaw = if (!matchedDateToken.isNullOrBlank()) {
            val idx = lowerTitle.indexOf(matchedDateToken)
            if (idx >= 0) lowerTitle.substring(idx + matchedDateToken.length).trim() else ""
        } else {
            lowerTitle
        }
        val targetSegment = postDateRaw.ifBlank { lowerTitle }
        val targetCompact = targetSegment.replace(NON_ALNUM_REGEX, "")
        val targetTokens = NON_ALNUM_SPACE_REGEX.replace(targetSegment, " ")
            .split(WHITESPACE_REGEX)
            .filter { it.isNotBlank() }
            .toSet()

        var matchedCount = 0
        for (rawActor in actors.distinct()) {
            val cleaned = rawActor.lowercase(Locale.US).trim()
            if (cleaned.isEmpty()) continue
            val actorCompact = cleaned.replace(NON_ALNUM_REGEX, "")
            val actorTokens = NON_ALNUM_SPACE_REGEX.replace(cleaned, " ")
                .split(WHITESPACE_REGEX)
                .filter { it.length >= 2 }

            val matched = when {
                actorTokens.size >= 2 -> {
                    (actorCompact.length >= 4 && targetCompact.contains(actorCompact)) ||
                        actorTokens.all { it in targetTokens }
                }
                actorCompact.length >= 4 -> actorCompact in targetTokens
                else -> false
            }
            if (matched) matchedCount++
        }
        return matchedCount
    }

    private fun parseCandidates(
        html: String,
        dateTokens: Set<String>,
        normStudio: String,
        actors: List<String>,
        sourceCategory: String = ""
    ): List<TorrentCandidate> {
        if (html.isBlank()) return emptyList()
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

        val studioCompact = normStudio.lowercase(Locale.US).replace(NON_ALNUM_REGEX, "")
        val cleanActors = actors.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val candidates = mutableListOf<TorrentCandidate>()

        for (row in rows) {
            val titleElem = row.select("a[href^=\"/torrents/details/\"], a[href*=\"/torrents/details/\"]").first()
                ?: continue
            val rawTitle = titleElem.text().ifBlank { titleElem.attr("title") }.trim()
            val href = titleElem.attr("href").trim()
            if (rawTitle.isBlank() || href.isBlank()) continue

            val lowerTitle = rawTitle.lowercase(Locale.US)
            if (lowerTitle.contains("vp9")) continue
            if (lowerTitle.contains("480p") || lowerTitle.contains("720p") ||
                lowerTitle.contains(" sd ") || lowerTitle.contains("-sd") ||
                SD_WORD_PATTERN.matcher(lowerTitle).find()
            ) continue

            val matchedDateToken = if (dateTokens.isNotEmpty()) {
                dateTokens.firstOrNull { lowerTitle.contains(it) } ?: continue
            } else null

            val categoryElems = row.select(
                "[class*=\"cat\"], [class*=\"category\"], a[href*=\"/category/\"], a[href*=\"/browse/\"], a[href*=\"/torrents/search/\"], td.cat, span.cat, img[alt], img[title]"
            )
            val rowCatIds = categoryElems.mapNotNull { elem ->
                CAT_LINK_ID_REGEX.find(elem.attr("href").lowercase(Locale.US))?.groupValues?.getOrNull(1)
            }.toSet()
            val rowCategoryText = buildString {
                categoryElems.forEach { elem ->
                    elem.text().takeIf { it.isNotBlank() }?.let { append(' ').append(it) }
                    elem.attr("alt").takeIf { it.isNotBlank() }?.let { append(' ').append(it) }
                    elem.attr("title").takeIf { it.isNotBlank() }?.let { append(' ').append(it) }
                }
                append(' ').append(row.text())
            }.lowercase(Locale.US)

            val isCat1080 = sourceCategory == CATEGORY_1080 ||
                CATEGORY_1080 in rowCatIds ||
                CAT_1080_REGEX.containsMatchIn(rowCategoryText)
            val isCat2160 = sourceCategory == CATEGORY_2160 ||
                CATEGORY_2160 in rowCatIds ||
                CAT_2160_REGEX.containsMatchIn(rowCategoryText)
            val isCatVr = sourceCategory == CATEGORY_VR || CATEGORY_VR in rowCatIds

            val titleIsVr = lowerTitle.contains("vr") || lowerTitle.contains("virtualreality") ||
                lowerTitle.contains("vr180") || lowerTitle.contains("vr360") ||
                lowerTitle.contains("sbs") || lowerTitle.contains("sidebyside") ||
                lowerTitle.contains("4096p") || lowerTitle.contains("3600p") || lowerTitle.contains("5400p")
            val titleIs4k = lowerTitle.contains("2160p") || lowerTitle.contains("2160") ||
                lowerTitle.contains("4k") || lowerTitle.contains("uhd")
            val titleIs1080p = lowerTitle.contains("1080p") || lowerTitle.contains("fullhd") ||
                lowerTitle.contains("full hd") || lowerTitle.contains("full.hd") ||
                lowerTitle.contains("full-hd") || FHD_WORD_PATTERN.matcher(lowerTitle).find() ||
                lowerTitle.contains("1080")

            val isVr = titleIsVr || (!titleIs4k && !titleIs1080p && isCatVr)
            val is4k = titleIs4k || (!titleIs1080p && !titleIsVr && isCat2160)
            val is1080p = titleIs1080p || (!titleIs4k && !titleIsVr && isCat1080)
            if (!is4k && !is1080p && !isVr) continue

            val titleCompact = lowerTitle.replace(NON_ALNUM_REGEX, "")
            val studioMatched = studioCompact.isNotEmpty() && titleCompact.contains(studioCompact)
            val matchedActorCount = countMatchedActors(lowerTitle, matchedDateToken, cleanActors)
            val actorMatched = matchedActorCount > 0

            if (cleanActors.isNotEmpty()) {
                if (!actorMatched) continue
            } else if (studioCompact.isNotEmpty() && !studioMatched) {
                continue
            }

            val embeddedMagnet = row.select("a[href^=\"magnet:\"]").first()
                ?.attr("href")
                ?.let(::unescapeHtmlEntities)
                ?.takeIf { MagnetUtils.isValidMagnetUri(it) }

            val score = (if (studioMatched) 50 else 0) +
                (if (actorMatched) 50 + ((matchedActorCount - 1) * 15) else 0) +
                (if (dateTokens.isNotEmpty()) 20 else 0) +
                (if (embeddedMagnet != null) 15 else 0) +
                (if (is1080p) 8 else 0) +
                (if (is4k) 6 else 0) +
                (if (isVr) 4 else 0)

            candidates.add(
                TorrentCandidate(
                    title = rawTitle,
                    detailUrl = resolveXxxclubUrl(href),
                    embeddedMagnet = embeddedMagnet,
                    score = score,
                    is4k = is4k,
                    is1080p = is1080p,
                    isVr = isVr
                )
            )
        }

        return candidates.sortedByDescending { it.score }
    }

    private suspend fun buildResultFromCandidates(
        candidates: List<TorrentCandidate>,
        matchedQuery: String,
        context: Context?
    ): TorrentSearchResult? {
        if (candidates.isEmpty()) return null

        var magnet1080p: String? = null
        var url1080p: String? = null
        var magnet2160p: String? = null
        var url2160p: String? = null
        var magnetVR: String? = null
        var urlVR: String? = null

        for (cand in candidates.filter { !it.embeddedMagnet.isNullOrBlank() }) {
            if (cand.isVr && magnetVR == null) {
                magnetVR = cand.embeddedMagnet
                urlVR = cand.detailUrl
            } else if (cand.is4k && !cand.isVr && magnet2160p == null) {
                magnet2160p = cand.embeddedMagnet
                url2160p = cand.detailUrl
            } else if (cand.is1080p && !cand.isVr && magnet1080p == null) {
                magnet1080p = cand.embeddedMagnet
                url1080p = cand.detailUrl
            }
        }

        val targets = mutableListOf<TorrentCandidate>()
        if (magnet1080p == null) {
            candidates.firstOrNull { it.is1080p && !it.isVr && it.embeddedMagnet.isNullOrBlank() }
                ?.let { targets.add(it) }
        }
        if (magnet2160p == null) {
            candidates.firstOrNull { it.is4k && !it.isVr && it.embeddedMagnet.isNullOrBlank() && it !in targets }
                ?.let { targets.add(it) }
        }
        if (magnet1080p == null && magnet2160p == null && magnetVR == null && targets.isEmpty()) {
            candidates.firstOrNull { it.isVr && it.embeddedMagnet.isNullOrBlank() }
                ?.let { targets.add(it) }
        }

        if (targets.isNotEmpty()) {
            val fetchedResults = coroutineScope {
                targets.map { cand ->
                    async(Dispatchers.IO) {
                        val detailHtml = fetchHtml(cand.detailUrl, timeoutMs = 8_000L, context = context)
                        Triple(cand, detailHtml, parseXxxclubDetail(detailHtml, cand.detailUrl))
                    }
                }.awaitAll()
            }

            for ((cand, detailHtml, parsed) in fetchedResults) {
                if (parsed == null || !parsed.hasResult) continue
                val extractedMagnet = parsed.magnet2160p?.takeIf { it.isNotBlank() }
                    ?: parsed.magnet1080p?.takeIf { it.isNotBlank() }
                    ?: parsed.magnetVR?.takeIf { it.isNotBlank() }
                    ?: continue

                val (detailHasCat2160, detailHasCat1080) = if (!cand.isVr && !cand.is4k && !cand.is1080p) {
                    extractDetailCategoryQuality(detailHtml)
                } else false to false

                when {
                    cand.isVr && magnetVR == null -> {
                        magnetVR = extractedMagnet
                        urlVR = cand.detailUrl
                    }
                    cand.is4k && magnet2160p == null -> {
                        magnet2160p = extractedMagnet
                        url2160p = cand.detailUrl
                    }
                    cand.is1080p && magnet1080p == null -> {
                        magnet1080p = extractedMagnet
                        url1080p = cand.detailUrl
                    }
                    (!parsed.magnet2160p.isNullOrBlank() || detailHasCat2160) && magnet2160p == null -> {
                        magnet2160p = extractedMagnet
                        url2160p = cand.detailUrl
                    }
                    (!parsed.magnet1080p.isNullOrBlank() || detailHasCat1080) && magnet1080p == null -> {
                        magnet1080p = extractedMagnet
                        url1080p = cand.detailUrl
                    }
                    !parsed.magnetVR.isNullOrBlank() && magnetVR == null -> {
                        magnetVR = extractedMagnet
                        urlVR = cand.detailUrl
                    }
                }
            }
        }

        val combined = TorrentSearchResult(
            magnet1080p = magnet1080p,
            url1080p = url1080p,
            magnet2160p = magnet2160p,
            url2160p = url2160p,
            magnetVR = magnetVR,
            urlVR = urlVR,
            sourceSite = "xxxclub.to (Fast)",
            matchedQuery = matchedQuery
        )
        return combined.takeIf { it.hasResult }
    }

    private fun extractDetailCategoryQuality(detailHtml: String): Pair<Boolean, Boolean> {
        if (detailHtml.isBlank()) return false to false
        val doc = Jsoup.parse(detailHtml)
        doc.select("nav, header, footer, select, option, menu").remove()
        val categoryText = buildString {
            doc.select("tr, li, p, div, span").forEach { elem ->
                val own = elem.ownText()
                if (own.contains("category", ignoreCase = true) ||
                    CAT_1080_REGEX.containsMatchIn(own) ||
                    CAT_2160_REGEX.containsMatchIn(own)
                ) {
                    append(' ').append(elem.text())
                }
            }
        }
        return CAT_2160_REGEX.containsMatchIn(categoryText) to CAT_1080_REGEX.containsMatchIn(categoryText)
    }

    suspend fun search(
        title: String?,
        actors: List<String>,
        studios: List<String>,
        assignedDateMs: Long?,
        context: Context? = null
    ): TorrentSearchResult? = withContext(Dispatchers.IO) {
        if (hasJavCode(title)) return@withContext null

        val dateStr = formatSceneDate(assignedDateMs)
        val dateTokens = buildDateMatchTokens(dateStr)

        val rawStudio = studios.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val effectiveStudio = if (rawStudio.isBlank() &&
            !title.isNullOrBlank() &&
            SCORELAND_REGEX.containsMatchIn(title)
        ) {
            "Scoreland"
        } else {
            rawStudio
        }
        val normStudio = normalizeStudioName(effectiveStudio)
        val queries = buildFastQueries(
            title = title,
            actors = actors,
            studios = studios,
            dateStr = dateStr
        )
        if (queries.isEmpty()) return@withContext null

        try {
            val query = queries.first()
            val encoded = encodePathQuery(query)
            val allUrl = "$BASE_URL/torrents/search/all/$encoded/"
            val allHtml = fetchHtml(allUrl, timeoutMs = 6_000L, context = context)
            if (allHtml.isBlank()) return@withContext null

            val candidates = parseCandidates(
                html = allHtml,
                dateTokens = dateTokens,
                normStudio = normStudio,
                actors = actors,
                sourceCategory = "all"
            )
            buildResultFromCandidates(candidates, query, context)?.takeIf { it.hasResult }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }
}
