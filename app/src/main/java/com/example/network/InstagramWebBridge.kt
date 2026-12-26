package com.example.network

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * Warm headless Chromium WebView bridge for Instagram Web.
 *
 * Why this exists: Instagram's edge WAF frequently rejects direct OkHttp calls to
 * `/api/v1/users/web_profile_info/`, `/api/v1/feed/user/`, and `/api/v1/feed/timeline/`
 * with HTTP 404 or empty payloads, and rotates GraphQL `doc_id`s inside dynamic JS bundles.
 * Running inside the authenticated WebView (with real Chromium TLS/HTTP2, live cookies,
 * and an injected fetch/XHR spy) captures Instagram's own genuine responses, live `doc_id`s,
 * and executes Same-Origin `fetch()` or native scroll pagination reliably.
 */
internal object InstagramWebBridge {
    private const val BASE_URL = "https://www.instagram.com"
    private const val JS_BRIDGE_NAME = "__IgWebBridge"
    private const val IDLE_DESTROY_MS = 3L * 60L * 1000L
    private const val DESKTOP_FALLBACK_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val bridgeMutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val fetchCounter = AtomicInteger(1)

    @Volatile
    private var webView: WebView? = null
    @Volatile
    private var currentLoadedUserId: String = ""
    @Volatile
    private var currentPageKind: String = "" // "home", "profile:<username>", "reels:<username>", "other"
    @Volatile
    private var idleRunnable: Runnable? = null

    private data class CapturedPayload(
        val url: String,
        val status: Int,
        val body: String,
        val requestBody: String,
        val friendlyName: String,
        val timestampMs: Long = System.currentTimeMillis()
    )

    data class SameOriginFetchResult(
        val status: Int,
        val url: String,
        val body: String,
        val error: String = ""
    )

    data class HomeCaptureResult(
        val posts: List<InstagramPost> = emptyList(),
        val nextMaxId: String? = null,
        val moreAvailable: Boolean = false,
        val stories: List<InstagramStoryReel> = emptyList(),
        val currentUser: InstagramUser? = null,
        val authRequired: Boolean = false,
        val challengeUrl: String = "",
        val error: String? = null
    )

    data class ProfileCaptureResult(
        val user: InstagramUser? = null,
        val posts: List<InstagramPost> = emptyList(),
        val nextMaxId: String? = null,
        val moreAvailable: Boolean = false,
        val authRequired: Boolean = false,
        val challengeUrl: String = "",
        val error: String? = null
    )

    private val capturedPayloads = CopyOnWriteArrayList<CapturedPayload>()
    private val pendingFetches = ConcurrentHashMap<String, (SameOriginFetchResult) -> Unit>()

    @Volatile
    private var lastFeedScrollCount = 0
    @Volatile
    private var lastProfileScrollCount = 0
    @Volatile
    private var lastCapturedHeaders: Map<String, String> = emptyMap()

    /**
     * Captured live request metadata so pagination can replay the exact request shape
     * Instagram Web just used (with its live `doc_id` and variables).
     */
    private data class CapturedGraphTemplate(
        val url: String,
        val friendlyName: String,
        val formBody: String,
        val headers: Map<String, String>
    )

    @Volatile
    private var feedTimelineTemplate: CapturedGraphTemplate? = null
    @Volatile
    private var feedPaginationTemplate: CapturedGraphTemplate? = null
    @Volatile
    private var profilePostsTemplate: CapturedGraphTemplate? = null
    @Volatile
    private var profileReelsTemplate: CapturedGraphTemplate? = null

    private const val SPY_INSTALL_JS = """
(function() {
  if (window.__igSpyInstalled) return;
  window.__igSpyInstalled = true;
  window.__igCapturedHeaders = window.__igCapturedHeaders || {};

  function shouldCaptureUrl(u) {
    if (!u || typeof u !== 'string') return false;
    var l = u.toLowerCase();
    return l.indexOf('/graphql/query') >= 0 ||
      l.indexOf('/api/graphql') >= 0 ||
      l.indexOf('/api/v1/feed/') >= 0 ||
      l.indexOf('/api/v1/users/web_profile_info') >= 0 ||
      l.indexOf('/api/v1/users/') >= 0 ||
      l.indexOf('/api/v1/clips/user') >= 0 ||
      l.indexOf('/api/v1/accounts/current_user') >= 0;
  }

  function recordHeaders(h) {
    try {
      if (!h) return;
      var interested = ['x-ig-app-id','x-asbd-id','x-csrftoken','x-fb-lsd','x-instagram-ajax','x-ig-www-claim','x-web-device-id','x-fb-friendly-name'];
      if (typeof h.forEach === 'function') {
        h.forEach(function(v, k) {
          var lk = String(k || '').toLowerCase();
          if (interested.indexOf(lk) >= 0 && v) window.__igCapturedHeaders[lk] = String(v);
        });
      } else if (typeof h === 'object') {
        Object.keys(h).forEach(function(k) {
          var lk = String(k || '').toLowerCase();
          if (interested.indexOf(lk) >= 0 && h[k]) window.__igCapturedHeaders[lk] = String(h[k]);
        });
      }
    } catch (e) {}
  }

  function headerValue(h, target) {
    try {
      if (!h) return '';
      var t = target.toLowerCase();
      if (typeof h.get === 'function') {
        return h.get(target) || h.get(t) || '';
      }
      var keys = Object.keys(h);
      for (var i = 0; i < keys.length; i++) {
        if (keys[i].toLowerCase() === t) return String(h[keys[i]] || '');
      }
    } catch (e) {}
    return '';
  }

  function extractReqBody(body) {
    try {
      if (!body) return '';
      if (typeof body === 'string') return body;
      if (typeof URLSearchParams !== 'undefined' && body instanceof URLSearchParams) return body.toString();
      if (typeof FormData !== 'undefined' && body instanceof FormData) {
        var parts = [];
        body.forEach(function(v, k) { parts.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(v))); });
        return parts.join('&');
      }
    } catch (e) {}
    return '';
  }

  function emitCapture(url, status, text, reqBody, friendlyName) {
    try {
      if (window.__IgWebBridge && typeof window.__IgWebBridge.onCaptured === 'function') {
        if (text && text.length > 2) {
          window.__IgWebBridge.onCaptured(
            String(url || ''),
            Number(status || 0),
            String(text),
            String(reqBody || ''),
            String(friendlyName || ''),
            JSON.stringify(window.__igCapturedHeaders || {})
          );
        }
      }
    } catch (e) {}
  }

  function pauseVideos() {
    try {
      var vids = document.querySelectorAll('video');
      for (var i = 0; i < vids.length; i++) {
        vids[i].muted = true;
        if (!vids[i].paused) vids[i].pause();
      }
    } catch (e) {}
  }
  setInterval(pauseVideos, 1500);

  // Hook window.fetch
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function(input, init) {
      var url = '';
      var reqBody = '';
      var friendlyName = '';
      try {
        url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
        var headers = (init && init.headers) || (input && input.headers) || null;
        recordHeaders(headers);
        friendlyName = headerValue(headers, 'x-fb-friendly-name');
        reqBody = extractReqBody(init && init.body);
      } catch (e) {}
      var p = origFetch.apply(this, arguments);
      if (shouldCaptureUrl(url)) {
        p.then(function(resp) {
          try {
            var clone = resp.clone();
            clone.text().then(function(txt) {
              emitCapture(resp.url || url, resp.status, txt, reqBody, friendlyName);
            }).catch(function(){});
          } catch (e) {}
        }).catch(function(){});
      }
      return p;
    };
  }

  // Hook XMLHttpRequest
  var OrigXHR = window.XMLHttpRequest;
  if (OrigXHR) {
    var origOpen = OrigXHR.prototype.open;
    var origSetHeader = OrigXHR.prototype.setRequestHeader;
    var origSend = OrigXHR.prototype.send;

    OrigXHR.prototype.open = function(method, url) {
      this.__igUrl = String(url || '');
      this.__igHeaders = {};
      return origOpen.apply(this, arguments);
    };
    OrigXHR.prototype.setRequestHeader = function(name, value) {
      try {
        if (this.__igHeaders) this.__igHeaders[String(name).toLowerCase()] = String(value);
        var obj = {};
        obj[String(name).toLowerCase()] = String(value);
        recordHeaders(obj);
      } catch (e) {}
      return origSetHeader.apply(this, arguments);
    };
    OrigXHR.prototype.send = function(body) {
      var self = this;
      try {
        var reqBody = extractReqBody(body);
        var u = self.__igUrl || '';
        var fn = (self.__igHeaders && self.__igHeaders['x-fb-friendly-name']) || '';
        if (shouldCaptureUrl(u)) {
          self.addEventListener('load', function() {
            try {
              var txt = (self.responseType === '' || self.responseType === 'text') ? self.responseText : '';
              emitCapture(self.responseURL || u, self.status, txt, reqBody, fn);
            } catch (e) {}
          });
        }
      } catch (e) {}
      return origSend.apply(this, arguments);
    };
  }
})();
"""

    private class BridgeJsInterface {
        @JavascriptInterface
        fun onCaptured(
            url: String,
            status: Int,
            body: String,
            reqBody: String,
            friendlyName: String,
            headersJson: String
        ) {
            if (body.isBlank() || status <= 0) return
            val parsedHeaders = runCatching {
                val obj = JSONObject(headersJson)
                val map = linkedMapOf<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k)
                    if (v.isNotBlank()) map[k] = v
                }
                map
            }.getOrDefault(emptyMap())
            if (parsedHeaders.isNotEmpty()) {
                lastCapturedHeaders = lastCapturedHeaders + parsedHeaders
                // Sync fresh CSRF / claim tokens into InstagramSessionStore
                val claim = parsedHeaders["x-ig-www-claim"]
                val ajax = parsedHeaders["x-instagram-ajax"]
                val lsd = parsedHeaders["x-fb-lsd"]
                val csrf = parsedHeaders["csrftoken"] ?: parsedHeaders["x-csrftoken"]
                val setCookie = if (!csrf.isNullOrBlank()) listOf("csrftoken=$csrf") else emptyList()
                val curSession = InstagramSessionStore.session.value
                if (curSession.isLoggedIn) {
                    InstagramSessionStore.mergeResponseMetadata(
                        setCookieHeaders = setCookie,
                        wwwClaimHeader = claim,
                        ajaxRolloutHash = ajax,
                        lsdToken = lsd,
                        expectedSessionId = curSession.sessionId,
                        expectedDsUserId = curSession.dsUserId
                    )
                }
            }

            val payload = CapturedPayload(
                url = url,
                status = status,
                body = body,
                requestBody = reqBody,
                friendlyName = friendlyName
            )
            capturedPayloads.add(payload)
            if (capturedPayloads.size > 80) {
                while (capturedPayloads.size > 60) {
                    runCatching { capturedPayloads.removeAt(0) }
                }
            }

            val lowerUrl = url.lowercase(Locale.US)
            val lowerFn = friendlyName.lowercase(Locale.US)
            val bodyHasTimeline = body.contains("xdt_api__v1__feed__timeline__connection") ||
                lowerUrl.contains("/api/v1/feed/timeline")
            val bodyHasProfilePosts = body.contains("xdt_api__v1__feed__user_timeline_graphql_connection") ||
                lowerFn.contains("polarisprofileposts")
            val bodyHasProfileReels = lowerUrl.contains("/api/v1/clips/user") ||
                lowerFn.contains("polarisprofilereels") ||
                body.contains("xdt_api__v1__clips__user__connection_v2")

            if (reqBody.isNotBlank() && (lowerUrl.contains("graphql") || lowerUrl.contains("/api/v1/feed/timeline") || lowerUrl.contains("/api/v1/clips/user"))) {
                val tpl = CapturedGraphTemplate(
                    url = url,
                    friendlyName = friendlyName,
                    formBody = reqBody,
                    headers = parsedHeaders
                )
                when {
                    lowerFn.contains("feedtimelinepagination") -> feedPaginationTemplate = tpl
                    lowerFn.contains("feedtimeline") || bodyHasTimeline -> {
                        if (reqBody.contains("after") && !reqBody.contains("after%22%3Anull")) {
                            feedPaginationTemplate = tpl
                        } else {
                            feedTimelineTemplate = tpl
                        }
                    }
                    bodyHasProfilePosts -> profilePostsTemplate = tpl
                    bodyHasProfileReels -> profileReelsTemplate = tpl
                }
            }
        }

        @JavascriptInterface
        fun onFetchResult(requestId: String, status: Int, url: String, body: String, error: String) {
            val cb = pendingFetches.remove(requestId) ?: return
            cb(SameOriginFetchResult(status = status, url = url, body = body, error = error))
        }
    }

    fun destroy() {
        mainHandler.post {
            idleRunnable?.let { mainHandler.removeCallbacks(it) }
            idleRunnable = null
            destroyWebViewNow()
        }
        clearState()
    }

    private fun clearState() {
        capturedPayloads.clear()
        feedTimelineTemplate = null
        feedPaginationTemplate = null
        profilePostsTemplate = null
        profileReelsTemplate = null
        lastCapturedHeaders = emptyMap()
        currentLoadedUserId = ""
        currentPageKind = ""
        lastFeedScrollCount = 0
        lastProfileScrollCount = 0
        pendingFetches.values.forEach { cb ->
            runCatching { cb(SameOriginFetchResult(0, "", "", "Bridge destroyed")) }
        }
        pendingFetches.clear()
    }

    private fun scheduleIdleDestroy() {
        mainHandler.post {
            idleRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable {
                destroyWebViewNow()
                currentPageKind = ""
            }
            idleRunnable = r
            mainHandler.postDelayed(r, IDLE_DESTROY_MS)
        }
    }

    private fun destroyWebViewNow() {
        val wv = webView ?: return
        webView = null
        runCatching { wv.stopLoading() }
        runCatching {
            wv.webViewClient = WebViewClient()
            wv.webChromeClient = null
            wv.removeJavascriptInterface(JS_BRIDGE_NAME)
            wv.removeAllViews()
            wv.destroy()
        }
    }

    private fun syncSessionCookies(session: InstagramSession) {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            val cookieHeader = session.buildCookieHeader()
            if (cookieHeader.isNotBlank()) {
                val pairs = cookieHeader.split(';')
                for (pair in pairs) {
                    val idx = pair.indexOf('=')
                    if (idx <= 0) continue
                    val name = pair.substring(0, idx).trim()
                    val value = pair.substring(idx + 1).trim()
                    if (name.isEmpty() || value.isEmpty()) continue
                    val encoded = "$name=$value; Path=/; Domain=.instagram.com; Secure"
                    cm.setCookie("https://www.instagram.com", encoded)
                    cm.setCookie("https://instagram.com", encoded)
                }
                cm.flush()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun ensureWebView(
        context: Context,
        session: InstagramSession,
        useDesktopUa: Boolean = false
    ): WebView? = withContext(Dispatchers.Main) {
        val existing = webView
        if (existing != null && currentLoadedUserId == session.dsUserId) {
            scheduleIdleDestroy()
            return@withContext existing
        }
        if (existing != null) {
            destroyWebViewNow()
            clearState()
        }
        try {
            syncSessionCookies(session)
            val wv = WebView(context.applicationContext)
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(wv, true)
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                loadsImagesAutomatically = false
                blockNetworkImage = true
                mediaPlaybackRequiresUserGesture = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = if (useDesktopUa) {
                    DESKTOP_FALLBACK_UA
                } else {
                    session.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }
                }
            }
            wv.addJavascriptInterface(BridgeJsInterface(), JS_BRIDGE_NAME)
            wv.webChromeClient = WebChromeClient()
            wv.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    view?.evaluateJavascript(SPY_INSTALL_JS, null)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    view?.evaluateJavascript(SPY_INSTALL_JS, null)
                }
            }
            // Give the headless WebView a realistic phone viewport so IntersectionObserver
            // and infinite-scroll triggers fire natively!
            wv.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(2400, android.view.View.MeasureSpec.EXACTLY)
            )
            wv.layout(0, 0, 1080, 2400)
            webView = wv
            currentLoadedUserId = session.dsUserId
            scheduleIdleDestroy()
            wv
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun navigateAndWait(
        wv: WebView,
        url: String,
        pageKind: String,
        timeoutMs: Long,
        isSatisfied: () -> Boolean
    ): String {
        withContext(Dispatchers.Main) {
            currentPageKind = pageKind
            wv.evaluateJavascript(SPY_INSTALL_JS, null)
            wv.loadUrl(url)
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        var injectedAgain = false
        while (System.currentTimeMillis() < deadline) {
            delay(400L)
            val currentUrl = withContext(Dispatchers.Main) { runCatching { wv.url.orEmpty() }.getOrDefault("") }
            if (currentUrl.contains("/accounts/login", ignoreCase = true) ||
                currentUrl.contains("/challenge", ignoreCase = true) ||
                currentUrl.contains("/checkpoint", ignoreCase = true)
            ) {
                return currentUrl
            }
            if (!injectedAgain && System.currentTimeMillis() > deadline - (timeoutMs - 1500L)) {
                injectedAgain = true
                withContext(Dispatchers.Main) { wv.evaluateJavascript(SPY_INSTALL_JS, null) }
            }
            if (isSatisfied()) {
                // Give parallel requests (e.g. stories + posts or bio + grid) a brief moment to land
                delay(700L)
                break
            }
        }
        return withContext(Dispatchers.Main) { runCatching { wv.url.orEmpty() }.getOrDefault("") }
    }

    private suspend fun readCurrentHtml(wv: WebView): String = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            wv.evaluateJavascript(
                "(function(){ return document.documentElement ? document.documentElement.outerHTML : ''; })();"
            ) { jsonStr ->
                if (cont.isActive) {
                    cont.resume(decodeJsString(jsonStr))
                }
            }
        }
    }

    private suspend fun scrollWebView(wv: WebView, scrollIndex: Int) {
        withContext(Dispatchers.Main) {
            val yExpr = "(document.body ? document.body.scrollHeight : 3000) + ${(scrollIndex + 1) * 1800}"
            wv.evaluateJavascript(
                """
                (function() {
                  try {
                    window.scrollTo(0, $yExpr);
                    var main = document.querySelector('main');
                    if (main && main.scrollHeight > main.clientHeight) {
                      main.scrollTop = main.scrollHeight;
                    }
                    window.dispatchEvent(new Event('scroll'));
                  } catch (e) {}
                })();
                """.trimIndent(),
                null
            )
        }
    }

    private fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching {
            org.json.JSONTokener(raw).nextValue() as? String ?: ""
        }.getOrDefault("")
    }

    private fun parseJsonBodySafe(body: String): JSONObject? {
        var norm = body.trim()
        if (norm.startsWith("for (;;);")) {
            norm = norm.removePrefix("for (;;);").trim()
        }
        if (!norm.startsWith("{")) {
            // Try NDJSON merge
            val objects = mutableListOf<JSONObject>()
            norm.lineSequence().forEach { line ->
                val t = line.trim().removePrefix("for (;;);").trim()
                if (t.startsWith("{")) {
                    runCatching { JSONObject(t) }.getOrNull()?.let(objects::add)
                }
            }
            if (objects.isEmpty()) return null
            if (objects.size == 1) return objects[0]
            val merged = JSONObject()
            val mergedData = JSONObject()
            var hasData = false
            for (o in objects) {
                val d = o.optJSONObject("data")
                if (d != null) {
                    hasData = true
                    val ks = d.keys()
                    while (ks.hasNext()) {
                        val k = ks.next()
                        if (!mergedData.has(k) || mergedData.isNull(k)) mergedData.put(k, d.opt(k))
                    }
                }
                val tk = o.keys()
                while (tk.hasNext()) {
                    val k = tk.next()
                    if (k != "data" && (!merged.has(k) || merged.isNull(k))) merged.put(k, o.opt(k))
                }
            }
            if (hasData) merged.put("data", mergedData)
            return merged
        }
        return runCatching { JSONObject(norm) }.getOrNull() ?: run {
            val objects = mutableListOf<JSONObject>()
            norm.lineSequence().forEach { line ->
                val t = line.trim().removePrefix("for (;;);").trim()
                if (t.startsWith("{")) {
                    runCatching { JSONObject(t) }.getOrNull()?.let(objects::add)
                }
            }
            objects.firstOrNull { it.has("data") || it.has("feed_items") || it.has("items") } ?: objects.firstOrNull()
        }
    }

    private fun extractFromPayloadsForHome(
        payloads: List<CapturedPayload>
    ): Triple<List<InstagramPost>, Pair<String?, Boolean>, Pair<List<InstagramStoryReel>, InstagramUser?>> {
        val posts = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var moreAvailable = false
        val stories = LinkedHashMap<String, InstagramStoryReel>()
        var currentUser: InstagramUser? = null

        for (p in payloads) {
            if (p.status !in 200..299) continue
            val json = parseJsonBodySafe(p.body) ?: continue
            val lowerUrl = p.url.lowercase(Locale.US)

            if (lowerUrl.contains("/accounts/current_user") || (currentUser == null && lowerUrl.contains("/api/v1/users/"))) {
                val uObj = json.optJSONObject("user")
                if (uObj != null) {
                    val parsed = InstagramWebParser.parseUser(uObj)
                    if (parsed.username.isNotBlank()) currentUser = parsed
                }
            }

            if (lowerUrl.contains("/reels_tray") || p.body.contains("xdt_api__v1__feed__reels_tray")) {
                InstagramWebParser.extractStoryReels(json).forEach { stories[it.user.id] = it }
            }

            if (lowerUrl.contains("/feed/timeline") ||
                p.body.contains("xdt_api__v1__feed__timeline__connection") ||
                p.body.contains("\"feed_items\"")
            ) {
                val page = InstagramWebParser.extractFeedPageFromJson(json)
                page.items.forEach { posts[it.id] = it }
                if (!page.nextMaxId.isNullOrBlank()) {
                    nextCursor = page.nextMaxId
                    moreAvailable = page.moreAvailable
                }
            }
        }
        return Triple(posts.values.toList(), (nextCursor to moreAvailable), (stories.values.toList() to currentUser))
    }

    private fun extractFromPayloadsForProfile(
        payloads: List<CapturedPayload>,
        targetUsername: String,
        viewerUserId: String
    ): ProfileCaptureResult {
        val targetLower = targetUsername.trim().removePrefix("@").lowercase(Locale.US)
        var resolvedUser: InstagramUser? = null
        val posts = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var moreAvailable = false

        for (p in payloads) {
            if (p.status !in 200..299) continue
            val json = parseJsonBodySafe(p.body) ?: continue
            val lowerUrl = p.url.lowercase(Locale.US)

            // 1) web_profile_info
            val webProfileUser = json.optJSONObject("data")?.optJSONObject("user")
                ?.takeIf { it.has("edge_owner_to_timeline_media") || it.has("edge_followed_by") }
            if (webProfileUser != null) {
                val u = InstagramWebParser.parseGraphUser(webProfileUser)
                if (u.username.equals(targetLower, true) || resolvedUser == null) {
                    resolvedUser = mergeBetterUser(resolvedUser, u)
                    val tl = webProfileUser.optJSONObject("edge_owner_to_timeline_media")
                    val edges = tl?.optJSONArray("edges")
                    if (edges != null) {
                        for (i in 0 until edges.length()) {
                            val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                            InstagramWebParser.parseGraphNodePost(node, resolvedUser!!)?.let { posts[it.id] = it }
                        }
                        val pi = tl.optJSONObject("page_info")
                        val c = pi?.takeIf { !it.isNull("end_cursor") }?.optString("end_cursor")?.takeIf { it.isNotBlank() && it != "null" }
                        if (c != null) {
                            nextCursor = c
                            moreAvailable = pi.optBoolean("has_next_page", true)
                        }
                    }
                }
            }

            // 2) PolarisProfilePageContentQuery / REST user info
            val dataUser = json.optJSONObject("data")?.optJSONObject("user")
                ?: json.optJSONObject("user")
            if (dataUser != null && (dataUser.has("follower_count") || dataUser.has("media_count") || dataUser.has("biography") || dataUser.has("full_name"))) {
                val u = InstagramWebParser.parseUser(dataUser)
                val matchesTarget = targetLower.isBlank() ||
                    u.username.equals(targetLower, true) ||
                    (u.id.isNotBlank() && u.id != viewerUserId && lowerUrl.contains("graphql") && p.friendlyName.contains("Profile", true))
                if (matchesTarget) {
                    resolvedUser = mergeBetterUser(resolvedUser, u)
                }
            }

            // 3) PolarisProfilePostsQuery / xdt_api__v1__feed__user_timeline_graphql_connection / REST /api/v1/feed/user/
            val hasUserPosts = p.body.contains("xdt_api__v1__feed__user_timeline_graphql_connection") ||
                lowerUrl.contains("/api/v1/feed/user/")
            if (hasUserPosts) {
                val page = InstagramWebParser.extractFeedPageFromJson(json, fallbackOwner = resolvedUser)
                page.items.forEach { posts[it.id] = it }
                if (!page.nextMaxId.isNullOrBlank()) {
                    nextCursor = page.nextMaxId
                    moreAvailable = page.moreAvailable
                }
            }
        }
        val finalOwner = resolvedUser
        val finalPosts = if (finalOwner != null) {
            posts.values.map { post ->
                if (post.owner.username.isBlank() || post.owner.id.isBlank()) {
                    post.copy(owner = mergeBetterUser(post.owner, finalOwner))
                } else post
            }
        } else {
            posts.values.toList()
        }
        return ProfileCaptureResult(
            user = finalOwner,
            posts = finalPosts,
            nextMaxId = nextCursor,
            moreAvailable = moreAvailable
        )
    }

    private fun mergeBetterUser(existing: InstagramUser?, incoming: InstagramUser): InstagramUser {
        if (existing == null) return incoming
        return InstagramUser(
            id = incoming.id.ifBlank { existing.id },
            username = incoming.username.ifBlank { existing.username },
            fullName = incoming.fullName.ifBlank { existing.fullName },
            profilePicUrl = incoming.profilePicUrl.ifBlank { existing.profilePicUrl },
            isVerified = incoming.isVerified || existing.isVerified,
            isPrivate = if (incoming.countsKnown) incoming.isPrivate else existing.isPrivate,
            biography = incoming.biography.ifBlank { existing.biography },
            externalUrl = incoming.externalUrl.ifBlank { existing.externalUrl },
            postCount = if (incoming.countsKnown) incoming.postCount else existing.postCount,
            followerCount = if (incoming.countsKnown) incoming.followerCount else existing.followerCount,
            followingCount = if (incoming.countsKnown) incoming.followingCount else existing.followingCount,
            hasActiveStory = incoming.hasActiveStory || existing.hasActiveStory,
            isFollowedByViewer = incoming.isFollowedByViewer || existing.isFollowedByViewer,
            countsKnown = incoming.countsKnown || existing.countsKnown
        )
    }

    suspend fun fetchHomeFeedAndStories(
        context: Context,
        session: InstagramSession,
        targetPosts: Int = 8
    ): HomeCaptureResult = bridgeMutex.withLock {
        val wv = ensureWebView(context, session) ?: return@withLock HomeCaptureResult(
            error = "Could not initialize Instagram Web engine."
        )
        capturedPayloads.clear()
        lastFeedScrollCount = 0

        val startTime = System.currentTimeMillis()
        val finalUrl = navigateAndWait(
            wv = wv,
            url = "$BASE_URL/",
            pageKind = "home",
            timeoutMs = 14_000L,
            isSatisfied = {
                val snap = capturedPayloads.toList()
                val (posts, _, extras) = extractFromPayloadsForHome(snap)
                posts.size >= 4 || (posts.isNotEmpty() && extras.first.isNotEmpty())
            }
        )
        if (finalUrl.contains("/accounts/login", ignoreCase = true)) {
            return@withLock HomeCaptureResult(authRequired = true, error = "Session expired. Please sign in again.")
        }
        if (finalUrl.contains("/challenge", ignoreCase = true) || finalUrl.contains("/checkpoint", ignoreCase = true)) {
            return@withLock HomeCaptureResult(challengeUrl = finalUrl, error = "Instagram requested verification.")
        }

        // Parse SSR HTML from the live loaded document too
        val html = readCurrentHtml(wv)
        val boot = InstagramWebParser.parseHtmlBootstrap(html)
        if (boot.ajaxRolloutHash.isNotBlank() || boot.fbDtsg.isNotBlank() || boot.lsdToken.isNotBlank()) {
            InstagramSessionStore.mergeResponseMetadata(
                setCookieHeaders = emptyList(),
                wwwClaimHeader = boot.wwwClaim.takeIf { it.isNotBlank() },
                ajaxRolloutHash = boot.ajaxRolloutHash,
                fbDtsg = boot.fbDtsg,
                lsdToken = boot.lsdToken,
                expectedSessionId = session.sessionId,
                expectedDsUserId = session.dsUserId
            )
        }

        val combinedPosts = LinkedHashMap<String, InstagramPost>()
        val combinedStories = LinkedHashMap<String, InstagramStoryReel>()
        var nextCursor: String? = null
        var moreAvailable = false
        var currentUser: InstagramUser? = null

        boot.ssrFeedPage?.items?.forEach { combinedPosts[it.id] = it }
        if (!boot.ssrFeedPage?.nextMaxId.isNullOrBlank()) {
            nextCursor = boot.ssrFeedPage?.nextMaxId
            moreAvailable = boot.ssrFeedPage?.moreAvailable == true
        }
        boot.ssrStoryReels?.forEach { combinedStories[it.user.id] = it }

        val (capPosts, capPage, capExtras) = extractFromPayloadsForHome(capturedPayloads.toList())
        capPosts.forEach { combinedPosts[it.id] = it }
        if (!capPage.first.isNullOrBlank()) {
            nextCursor = capPage.first
            moreAvailable = capPage.second
        }
        capExtras.first.forEach { combinedStories[it.user.id] = it }
        currentUser = capExtras.second

        // If we still have only 1–4 posts, let Instagram's OWN infinite scroll pull page 2 naturally!
        var scrollAttempts = 0
        while (combinedPosts.size < targetPosts && scrollAttempts < 3 && (System.currentTimeMillis() - startTime) < 22_000L) {
            val beforeCount = capturedPayloads.size
            scrollWebView(wv, scrollAttempts)
            lastFeedScrollCount = scrollAttempts + 1
            scrollAttempts += 1
            val waitDeadline = System.currentTimeMillis() + 4_500L
            while (System.currentTimeMillis() < waitDeadline) {
                delay(350L)
                if (capturedPayloads.size > beforeCount) {
                    delay(450L)
                    val (newPosts, newPage, newExtras) = extractFromPayloadsForHome(capturedPayloads.toList())
                    newPosts.forEach { combinedPosts[it.id] = it }
                    if (!newPage.first.isNullOrBlank()) {
                        nextCursor = newPage.first
                        moreAvailable = newPage.second
                    }
                    newExtras.first.forEach { combinedStories[it.user.id] = it }
                    if (currentUser == null) currentUser = newExtras.second
                    break
                }
            }
        }

        // Also detect viewer's username from SSR HTML when current_user didn't fire
        if (currentUser == null && session.dsUserId.isNotBlank()) {
            val viewerMatch = Regex(
                """"id"\s*:\s*"${Regex.escape(session.dsUserId)}"\s*,\s*"username"\s*:\s*"([^"]+)""""
            ).find(html)?.groupValues?.getOrNull(1)
                ?: Regex(
                    """"username"\s*:\s*"([^"]+)"\s*,\s*"id"\s*:\s*"${Regex.escape(session.dsUserId)}""""
                ).find(html)?.groupValues?.getOrNull(1)
            if (!viewerMatch.isNullOrBlank()) {
                currentUser = InstagramUser(id = session.dsUserId, username = viewerMatch)
            }
        }

        scheduleIdleDestroy()
        HomeCaptureResult(
            posts = combinedPosts.values.toList(),
            nextMaxId = nextCursor,
            moreAvailable = moreAvailable || combinedPosts.isNotEmpty(),
            stories = combinedStories.values.toList(),
            currentUser = currentUser,
            error = if (combinedPosts.isEmpty()) "No feed posts loaded from Instagram Web." else null
        )
    }

    suspend fun loadMoreHomeFeed(
        context: Context,
        session: InstagramSession,
        existingIds: Set<String> = emptySet(),
        cursorHint: String? = null
    ): HomeCaptureResult = bridgeMutex.withLock {
        val wv = ensureWebView(context, session) ?: return@withLock HomeCaptureResult(
            error = "Could not initialize Instagram Web engine."
        )
        if (currentPageKind != "home") {
            capturedPayloads.clear()
            lastFeedScrollCount = 0
            val url = navigateAndWait(
                wv = wv,
                url = "$BASE_URL/",
                pageKind = "home",
                timeoutMs = 10_000L,
                isSatisfied = {
                    extractFromPayloadsForHome(capturedPayloads.toList()).first.isNotEmpty()
                }
            )
            if (url.contains("/accounts/login", ignoreCase = true)) {
                return@withLock HomeCaptureResult(authRequired = true, error = "Session expired. Please sign in again.")
            }
        }

        val collectedNew = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var moreAvailable = false
        val stories = LinkedHashMap<String, InstagramStoryReel>()

        // Strategy 1: Native scroll inside the warm Instagram home WebView (up to 3 scrolls)
        for (attempt in 0 until 3) {
            val beforeIdx = capturedPayloads.size
            scrollWebView(wv, lastFeedScrollCount + attempt)
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                delay(350L)
                if (capturedPayloads.size > beforeIdx) {
                    delay(450L)
                    val slice = capturedPayloads.toList().drop(beforeIdx)
                    val (newPosts, newPage, newExtras) = extractFromPayloadsForHome(slice)
                    newPosts.forEach { p ->
                        if (p.id !in existingIds) collectedNew[p.id] = p
                    }
                    if (!newPage.first.isNullOrBlank()) {
                        nextCursor = newPage.first
                        moreAvailable = newPage.second
                    }
                    newExtras.first.forEach { stories[it.user.id] = it }
                    if (collectedNew.isNotEmpty()) break
                }
            }
            lastFeedScrollCount += 1
            if (collectedNew.isNotEmpty()) break
        }

        // Strategy 2: Replay captured live template with Same-Origin fetch() if scroll didn't yield new posts
        val tpl = feedPaginationTemplate ?: feedTimelineTemplate
        if (collectedNew.isEmpty() && tpl != null && !cursorHint.isNullOrBlank() && !cursorHint.startsWith("scroll_")) {
            val patchedBody = patchFormBodyCursor(tpl.formBody, cursorHint)
            val fetchRes = executeSameOriginFetchInternal(
                wv = wv,
                url = tpl.url,
                method = "POST",
                formBody = patchedBody,
                headers = tpl.headers
            )
            if (fetchRes.status in 200..299 && fetchRes.body.isNotBlank()) {
                val json = parseJsonBodySafe(fetchRes.body)
                if (json != null) {
                    val page = InstagramWebParser.extractFeedPageFromJson(json)
                    page.items.forEach { p ->
                        if (p.id !in existingIds) collectedNew[p.id] = p
                    }
                    if (!page.nextMaxId.isNullOrBlank()) {
                        nextCursor = page.nextMaxId
                        moreAvailable = page.moreAvailable
                    }
                }
            }
        }

        scheduleIdleDestroy()
        HomeCaptureResult(
            posts = collectedNew.values.toList(),
            nextMaxId = nextCursor,
            moreAvailable = moreAvailable || collectedNew.isNotEmpty(),
            stories = stories.values.toList(),
            error = null
        )
    }

    suspend fun fetchProfileWithPosts(
        context: Context,
        session: InstagramSession,
        username: String
    ): ProfileCaptureResult = bridgeMutex.withLock {
        val targetLower = username.trim().removePrefix("@").lowercase(Locale.US)
        if (targetLower.isBlank()) return@withLock ProfileCaptureResult(error = "Invalid username.")

        val wv = ensureWebView(context, session) ?: return@withLock ProfileCaptureResult(
            error = "Could not initialize Instagram Web engine."
        )
        capturedPayloads.clear()
        lastProfileScrollCount = 0
        profilePostsTemplate = null

        val profileUrl = "$BASE_URL/$targetLower/"
        val finalUrl = navigateAndWait(
            wv = wv,
            url = profileUrl,
            pageKind = "profile:$targetLower",
            timeoutMs = 15_000L,
            isSatisfied = {
                val res = extractFromPayloadsForProfile(capturedPayloads.toList(), targetLower, session.dsUserId)
                res.posts.isNotEmpty() || (res.user?.isPrivate == true && res.user.countsKnown && !res.user.isFollowedByViewer)
            }
        )
        if (finalUrl.contains("/accounts/login", ignoreCase = true)) {
            return@withLock ProfileCaptureResult(authRequired = true, error = "Session expired. Please sign in again.")
        }
        if (finalUrl.contains("/challenge", ignoreCase = true) || finalUrl.contains("/checkpoint", ignoreCase = true)) {
            return@withLock ProfileCaptureResult(challengeUrl = finalUrl, error = "Instagram requested verification.")
        }

        // Scroll slightly once if user loaded but posts grid hasn't triggered yet
        var res = extractFromPayloadsForProfile(capturedPayloads.toList(), targetLower, session.dsUserId)
        val html = readCurrentHtml(wv)
        val htmlPayload = InstagramWebParser.parseProfileFromHtml(html, targetLower, viewerUserId = session.dsUserId)
        var resolvedUser = when {
            res.user != null && htmlPayload?.user != null -> mergeBetterUser(htmlPayload.user, res.user)
            res.user != null -> res.user
            else -> htmlPayload?.user
        }

        val combinedPosts = LinkedHashMap<String, InstagramPost>()
        htmlPayload?.posts?.forEach { combinedPosts[it.id] = it }
        res.posts.forEach { combinedPosts[it.id] = it }
        var nextCursor = res.nextMaxId ?: htmlPayload?.nextMaxId
        var moreAvailable = res.moreAvailable || (htmlPayload?.moreAvailable == true)

        if (combinedPosts.size < 12 && (resolvedUser == null || !resolvedUser.isPrivate || resolvedUser.isFollowedByViewer)) {
            val beforeIdx = capturedPayloads.size
            scrollWebView(wv, 0)
            lastProfileScrollCount = 1
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                delay(350L)
                if (capturedPayloads.size > beforeIdx) {
                    delay(500L)
                    res = extractFromPayloadsForProfile(capturedPayloads.toList(), targetLower, session.dsUserId)
                    res.user?.let { resolvedUser = mergeBetterUser(resolvedUser, it) }
                    res.posts.forEach { combinedPosts[it.id] = it }
                    if (!res.nextMaxId.isNullOrBlank()) {
                        nextCursor = res.nextMaxId
                        moreAvailable = res.moreAvailable
                    }
                    if (combinedPosts.isNotEmpty()) break
                }
            }
        }

        // Last-resort: if Instagram SSR rendered post thumbnails in DOM (<a href="/p/CODE/"><img></a>)
        // without returning JSON in this WebView load, fetch each visible shortcode's info via Same-Origin fetch!
        if (combinedPosts.isEmpty() && (resolvedUser == null || !resolvedUser.isPrivate || resolvedUser.isFollowedByViewer)) {
            val linksAndImgs = extractDomPostShortcodes(wv, targetLower)
            for ((code, _) in linksAndImgs.take(9)) {
                val mediaId = shortcodeToMediaId(code) ?: continue
                val infoRes = executeSameOriginFetchInternal(
                    wv = wv,
                    url = "$BASE_URL/api/v1/media/$mediaId/info/",
                    method = "GET",
                    formBody = null,
                    headers = mapOf("x-ig-app-id" to "936619743392459")
                )
                if (infoRes.status in 200..299 && infoRes.body.isNotBlank()) {
                    val json = parseJsonBodySafe(infoRes.body)
                    val first = json?.optJSONArray("items")?.optJSONObject(0)
                    val post = first?.let { InstagramWebParser.parsePost(it, resolvedUser) }
                    if (post != null) {
                        combinedPosts[post.id] = post
                    }
                }
            }
        }

        // Final fallback for counts if user is known but still missing bio/counts: call Same-Origin web_profile_info
        if (resolvedUser == null || !resolvedUser.countsKnown || resolvedUser?.biography.isNullOrBlank()) {
            val wpiRes = executeSameOriginFetchInternal(
                wv = wv,
                url = "$BASE_URL/api/v1/users/web_profile_info/?username=$targetLower",
                method = "GET",
                formBody = null,
                headers = mapOf("x-ig-app-id" to "936619743392459")
            )
            if (wpiRes.status in 200..299 && wpiRes.body.isNotBlank()) {
                val json = parseJsonBodySafe(wpiRes.body)
                val userObj = json?.optJSONObject("data")?.optJSONObject("user")
                if (userObj != null) {
                    val u = InstagramWebParser.parseGraphUser(userObj)
                    resolvedUser = mergeBetterUser(resolvedUser, u)
                    if (combinedPosts.isEmpty()) {
                        val edges = userObj.optJSONObject("edge_owner_to_timeline_media")?.optJSONArray("edges")
                        if (edges != null) {
                            for (i in 0 until edges.length()) {
                                val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                                InstagramWebParser.parseGraphNodePost(node, resolvedUser!!)?.let { combinedPosts[it.id] = it }
                            }
                            val pi = userObj.optJSONObject("edge_owner_to_timeline_media")?.optJSONObject("page_info")
                            val c = pi?.takeIf { !it.isNull("end_cursor") }?.optString("end_cursor")?.takeIf { it.isNotBlank() && it != "null" }
                            if (c != null) {
                                nextCursor = c
                                moreAvailable = pi.optBoolean("has_next_page", true)
                            }
                        }
                    }
                }
            }
        }

        val hasMorePosts = moreAvailable ||
            (combinedPosts.isNotEmpty() && resolvedUser != null && resolvedUser.countsKnown && resolvedUser.postCount > combinedPosts.size)
        scheduleIdleDestroy()
        ProfileCaptureResult(
            user = resolvedUser,
            posts = combinedPosts.values.toList(),
            nextMaxId = nextCursor,
            moreAvailable = hasMorePosts,
            error = if (resolvedUser == null) "Profile @$targetLower could not be loaded." else null
        )
    }

    suspend fun loadMoreProfilePosts(
        context: Context,
        session: InstagramSession,
        username: String,
        fallbackOwner: InstagramUser?,
        cursor: String?,
        existingIds: Set<String>
    ): ProfileCaptureResult = bridgeMutex.withLock {
        val targetLower = username.trim().removePrefix("@").lowercase(Locale.US)
        val wv = ensureWebView(context, session) ?: return@withLock ProfileCaptureResult(
            error = "Could not initialize Instagram Web engine."
        )
        if (currentPageKind != "profile:$targetLower") {
            capturedPayloads.clear()
            lastProfileScrollCount = 0
            navigateAndWait(
                wv = wv,
                url = "$BASE_URL/$targetLower/",
                pageKind = "profile:$targetLower",
                timeoutMs = 10_000L,
                isSatisfied = {
                    extractFromPayloadsForProfile(capturedPayloads.toList(), targetLower, session.dsUserId).posts.isNotEmpty()
                }
            )
        }

        val collectedNew = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var moreAvailable = false

        // Strategy 1: Native scroll on the warm profile WebView
        for (attempt in 0 until 2) {
            val beforeIdx = capturedPayloads.size
            scrollWebView(wv, lastProfileScrollCount + attempt)
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                delay(350L)
                if (capturedPayloads.size > beforeIdx) {
                    delay(450L)
                    val slice = capturedPayloads.toList().drop(beforeIdx)
                    val pRes = extractFromPayloadsForProfile(slice, targetLower, session.dsUserId)
                    pRes.posts.forEach { p ->
                        if (p.id !in existingIds) collectedNew[p.id] = p
                    }
                    if (!pRes.nextMaxId.isNullOrBlank()) {
                        nextCursor = pRes.nextMaxId
                        moreAvailable = pRes.moreAvailable
                    }
                    if (collectedNew.isNotEmpty()) break
                }
            }
            lastProfileScrollCount += 1
            if (collectedNew.isNotEmpty()) break
        }

        // Strategy 2: Replay captured live PolarisProfilePostsQuery template via Same-Origin fetch
        val tpl = profilePostsTemplate
        if (collectedNew.isEmpty() && tpl != null && !cursor.isNullOrBlank() && !cursor.startsWith("scroll_")) {
            val patchedBody = patchFormBodyCursor(tpl.formBody, cursor)
            val fetchRes = executeSameOriginFetchInternal(
                wv = wv,
                url = tpl.url,
                method = "POST",
                formBody = patchedBody,
                headers = tpl.headers
            )
            if (fetchRes.status in 200..299 && fetchRes.body.isNotBlank()) {
                val json = parseJsonBodySafe(fetchRes.body)
                if (json != null) {
                    val page = InstagramWebParser.extractFeedPageFromJson(json, fallbackOwner)
                    page.items.forEach { p ->
                        if (p.id !in existingIds) collectedNew[p.id] = p
                    }
                    if (!page.nextMaxId.isNullOrBlank()) {
                        nextCursor = page.nextMaxId
                        moreAvailable = page.moreAvailable
                    }
                }
            }
        }

        // Strategy 3: DOM shortcode fallback for any newly rendered grid items not yet in existingIds
        if (collectedNew.isEmpty()) {
            val linksAndImgs = extractDomPostShortcodes(wv, targetLower)
            val existingNumericIds = existingIds.map { it.substringBefore('_') }.toSet()
            val candidateCodes = linksAndImgs.map { it.first }.filter { code ->
                val mid = shortcodeToMediaId(code)
                mid != null && mid !in existingNumericIds
            }.take(9)
            for (code in candidateCodes) {
                val mediaId = shortcodeToMediaId(code) ?: continue
                val infoRes = executeSameOriginFetchInternal(
                    wv = wv,
                    url = "$BASE_URL/api/v1/media/$mediaId/info/",
                    method = "GET",
                    formBody = null,
                    headers = mapOf("x-ig-app-id" to "936619743392459")
                )
                if (infoRes.status in 200..299 && infoRes.body.isNotBlank()) {
                    val json = parseJsonBodySafe(infoRes.body)
                    val first = json?.optJSONArray("items")?.optJSONObject(0)
                    val post = first?.let { InstagramWebParser.parsePost(it, fallbackOwner) }
                    if (post != null && post.id !in existingIds) {
                        collectedNew[post.id] = post
                    }
                }
            }
        }

        val hasMoreAfterPage = moreAvailable || collectedNew.isNotEmpty()
        scheduleIdleDestroy()
        ProfileCaptureResult(
            user = fallbackOwner,
            posts = collectedNew.values.toList(),
            nextMaxId = nextCursor,
            moreAvailable = hasMoreAfterPage
        )
    }

    suspend fun fetchProfileReels(
        context: Context,
        session: InstagramSession,
        username: String,
        fallbackOwner: InstagramUser?
    ): InstagramPagedResult<InstagramPost>? = bridgeMutex.withLock {
        val targetLower = username.trim().removePrefix("@").lowercase(Locale.US)
        val wv = ensureWebView(context, session) ?: return@withLock null
        capturedPayloads.clear()
        navigateAndWait(
            wv = wv,
            url = "$BASE_URL/$targetLower/reels/",
            pageKind = "reels:$targetLower",
            timeoutMs = 12_000L,
            isSatisfied = {
                capturedPayloads.any { p ->
                    val lu = p.url.lowercase(Locale.US)
                    p.status in 200..299 && (lu.contains("/clips/user") || p.body.contains("xdt_api__v1__clips__user__connection_v2"))
                }
            }
        )
        val posts = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var moreAvailable = false
        for (p in capturedPayloads.toList()) {
            if (p.status !in 200..299) continue
            val json = parseJsonBodySafe(p.body) ?: continue
            val itemsArr = json.optJSONArray("items")
            if (itemsArr != null) {
                for (i in 0 until itemsArr.length()) {
                    val entry = itemsArr.optJSONObject(i) ?: continue
                    val media = entry.optJSONObject("media") ?: entry
                    InstagramWebParser.parsePost(media, fallbackOwner)?.let { post ->
                        val tagged = if (post.productType.isBlank()) post.copy(productType = "clips") else post
                        posts[tagged.id] = tagged
                    }
                }
                val pi = json.optJSONObject("paging_info")
                val c = pi?.takeIf { !it.isNull("max_id") }?.optString("max_id")?.takeIf { it.isNotBlank() && it != "null" }
                if (c != null) {
                    nextCursor = c
                    moreAvailable = pi.optBoolean("more_available", true)
                }
            } else {
                val page = InstagramWebParser.extractFeedPageFromJson(json, fallbackOwner)
                page.items.forEach { posts[it.id] = it }
                if (!page.nextMaxId.isNullOrBlank()) {
                    nextCursor = page.nextMaxId
                    moreAvailable = page.moreAvailable
                }
            }
        }
        scheduleIdleDestroy()
        if (posts.isEmpty()) null else InstagramPagedResult(
            items = posts.values.toList(),
            nextMaxId = nextCursor,
            moreAvailable = moreAvailable && !nextCursor.isNullOrBlank()
        )
    }

    suspend fun sameOriginFetch(
        context: Context,
        session: InstagramSession,
        url: String,
        method: String = "GET",
        formBody: String? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): SameOriginFetchResult = bridgeMutex.withLock {
        val wv = ensureWebView(context, session) ?: return@withLock SameOriginFetchResult(0, url, "", "WebView unavailable")
        val curUrl = withContext(Dispatchers.Main) { runCatching { wv.url.orEmpty() }.getOrDefault("") }
        if (!curUrl.contains("instagram.com", ignoreCase = true)) {
            navigateAndWait(
                wv = wv,
                url = "$BASE_URL/",
                pageKind = "home",
                timeoutMs = 8_000L,
                isSatisfied = { capturedPayloads.isNotEmpty() }
            )
        }
        val result = executeSameOriginFetchInternal(wv, url, method, formBody, extraHeaders)
        scheduleIdleDestroy()
        result
    }

    private suspend fun executeSameOriginFetchInternal(
        wv: WebView,
        url: String,
        method: String,
        formBody: String?,
        headers: Map<String, String>
    ): SameOriginFetchResult = suspendCancellableCoroutine { cont ->
        val reqId = "ig_f_${fetchCounter.getAndIncrement()}"
        val timeoutRunnable = Runnable {
            val cb = pendingFetches.remove(reqId)
            cb?.invoke(SameOriginFetchResult(0, url, "", "Timeout"))
        }
        pendingFetches[reqId] = { res ->
            mainHandler.removeCallbacks(timeoutRunnable)
            if (cont.isActive) cont.resume(res)
        }
        cont.invokeOnCancellation {
            mainHandler.removeCallbacks(timeoutRunnable)
            pendingFetches.remove(reqId)
        }
        mainHandler.postDelayed(timeoutRunnable, 12_000L)

        val headersJsonObj = JSONObject()
        lastCapturedHeaders.forEach { (k, v) ->
            if (k != "x-fb-friendly-name" && v.isNotBlank()) headersJsonObj.put(k, v)
        }
        headers.forEach { (k, v) ->
            if (v.isNotBlank()) headersJsonObj.put(k.lowercase(Locale.US), v)
        }
        if (!headersJsonObj.has("x-ig-app-id")) headersJsonObj.put("x-ig-app-id", "936619743392459")
        if (!headersJsonObj.has("x-requested-with")) headersJsonObj.put("x-requested-with", "XMLHttpRequest")
        if (method.equals("POST", true) && !headersJsonObj.has("content-type")) {
            headersJsonObj.put("content-type", "application/x-www-form-urlencoded")
        }

        val jsUrl = JSONObject.quote(url)
        val jsMethod = JSONObject.quote(method)
        val jsBody = if (formBody != null) JSONObject.quote(formBody) else "null"
        val jsHeaders = headersJsonObj.toString()

        val js = """
            (function() {
              try {
                var h = $jsHeaders;
                // Always attach live csrftoken cookie if missing
                if (!h['x-csrftoken']) {
                  var m = document.cookie.match(/(?:^|;\s*)csrftoken=([^;]+)/);
                  if (m && m[1]) h['x-csrftoken'] = decodeURIComponent(m[1]);
                }
                if (window.__igCapturedHeaders) {
                  Object.keys(window.__igCapturedHeaders).forEach(function(k) {
                    if (!h[k] && k !== 'x-fb-friendly-name') h[k] = window.__igCapturedHeaders[k];
                  });
                }
                var opts = { method: $jsMethod, credentials: 'include', headers: h };
                var b = $jsBody;
                if (b !== null && $jsMethod === 'POST') opts.body = b;
                fetch($jsUrl, opts).then(function(r) {
                  r.text().then(function(t) {
                    window.$JS_BRIDGE_NAME.onFetchResult('$reqId', r.status, r.url || $jsUrl, t || '', '');
                  }).catch(function(e) {
                    window.$JS_BRIDGE_NAME.onFetchResult('$reqId', r.status, r.url || $jsUrl, '', String(e));
                  });
                }).catch(function(e) {
                  window.$JS_BRIDGE_NAME.onFetchResult('$reqId', 0, $jsUrl, '', String(e));
                });
              } catch (e) {
                window.$JS_BRIDGE_NAME.onFetchResult('$reqId', 0, $jsUrl, '', String(e));
              }
            })();
        """.trimIndent()

        mainHandler.post {
            wv.evaluateJavascript(js, null)
        }
    }

    private suspend fun extractDomPostShortcodes(
        wv: WebView,
        username: String
    ): List<Pair<String, String>> = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val u = JSONObject.quote(username.lowercase(Locale.US))
            val js = """
                (function() {
                  var out = [];
                  var seen = {};
                  var links = document.querySelectorAll('a[href*="/p/"], a[href*="/reel/"]');
                  for (var i = 0; i < links.length; i++) {
                    var href = links[i].getAttribute('href') || '';
                    var m = href.match(/\/(?:p|reel)\/([A-Za-z0-9_-]{5,20})/);
                    if (!m || !m[1] || seen[m[1]]) continue;
                    seen[m[1]] = true;
                    var img = links[i].querySelector('img');
                    var src = img ? (img.getAttribute('src') || '') : '';
                    out.push(m[1] + '|' + src);
                  }
                  return out.join('\n');
                })();
            """.trimIndent()
            wv.evaluateJavascript(js) { raw ->
                val decoded = decodeJsString(raw)
                val list = decoded.lineSequence()
                    .mapNotNull { line ->
                        val parts = line.split('|', limit = 2)
                        val code = parts.getOrNull(0)?.trim().orEmpty()
                        if (code.length >= 5) code to parts.getOrNull(1).orEmpty() else null
                    }
                    .toList()
                if (cont.isActive) cont.resume(list)
            }
        }
    }

    private fun patchFormBodyCursor(formBody: String, newCursor: String): String {
        val parts = formBody.split('&').map { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@map pair
            val k = pair.substring(0, idx)
            val v = pair.substring(idx + 1)
            when (k) {
                "variables" -> {
                    val decoded = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
                    val obj = runCatching { JSONObject(decoded) }.getOrNull()
                    if (obj != null) {
                        obj.put("after", newCursor)
                        "variables=" + java.net.URLEncoder.encode(obj.toString(), "UTF-8")
                    } else pair
                }
                "max_id" -> "max_id=" + java.net.URLEncoder.encode(newCursor, "UTF-8")
                else -> pair
            }
        }
        val joined = parts.joinToString("&")
        return if (!joined.contains("max_id=") && !joined.contains("variables=")) {
            "$joined&max_id=${java.net.URLEncoder.encode(newCursor, "UTF-8")}"
        } else {
            joined
        }
    }

    private fun shortcodeToMediaId(shortcode: String): String? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        var id = java.math.BigInteger.ZERO
        val base = java.math.BigInteger.valueOf(64)
        for (ch in shortcode) {
            val idx = alphabet.indexOf(ch)
            if (idx < 0) return null
            id = id.multiply(base).add(java.math.BigInteger.valueOf(idx.toLong()))
        }
        return if (id > java.math.BigInteger.ZERO) id.toString() else null
    }
}
