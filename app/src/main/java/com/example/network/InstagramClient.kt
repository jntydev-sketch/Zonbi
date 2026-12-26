package com.example.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Unofficial Web-session client for Instagram's internal web JSON/GraphQL/SSR endpoints.
 * Uses throttled sequential requests with the authenticated WebView cookies and User-Agent.
 */
object InstagramClient {
    const val BASE_URL = "https://www.instagram.com"
    const val LOGIN_URL = "https://www.instagram.com/accounts/login/"
    private const val IG_WEB_APP_ID = "936619743392459"
    private const val IG_ASBD_ID = "129477"
    private const val MIN_REQUEST_INTERVAL_MS = 450L
    const val CACHE_TTL_MS = 60L * 60L * 1000L
    private const val BOOTSTRAP_CACHE_TTL_MS = 15_000L
    private const val DOC_IDS_CACHE_TTL_MS = CACHE_TTL_MS
    private const val MAX_BUNDLE_SCAN_COUNT = 10

    private val requestMutex = Mutex()
    private val highPriorityMutex = Mutex()
    private val bootstrapMutex = Mutex()
    private val bundleScanMutex = Mutex()
    @Volatile
    private var lastRequestAtMs: Long = 0L
    @Volatile
    private var lastHighPriorityAtMs: Long = 0L

    private val fallbackDeviceId: String by lazy { UUID.randomUUID().toString() }
    private val clientSessionId: String by lazy { UUID.randomUUID().toString() }

    @Volatile
    private var cachedBootstrapUserId: String = ""
    @Volatile
    private var cachedBootstrap: InstagramHomeBootstrapData? = null
    @Volatile
    private var cachedDocIds: InstagramDiscoveredDocIds = InstagramDiscoveredDocIds()
    @Volatile
    private var cachedDocIdsAtMs: Long = 0L
    @Volatile
    private var cachedDocIdsUserId: String = ""
    @Volatile
    private var cachedBridgeStories: List<InstagramStoryReel>? = null
    @Volatile
    private var cachedBridgeStoriesUserId: String = ""
    @Volatile
    private var cachedBridgeStoriesAtMs: Long = 0L
    @Volatile
    private var lastCacheResetAtMs: Long = System.currentTimeMillis()
    private val bridgePageSeq = java.util.concurrent.atomic.AtomicLong(1L)

    private val emptyFormBody = "".toRequestBody("application/x-www-form-urlencoded".toMediaType())

    fun evictExpiredCacheIfNeeded(nowMs: Long = System.currentTimeMillis()): Boolean {
        val ctx = InstagramSessionStore.getAppContext()
        val persistedExpired = ctx != null && InstagramSessionStore.isCacheExpired(ctx, nowMs)
        val memoryExpired = (nowMs - lastCacheResetAtMs) >= CACHE_TTL_MS
        if (persistedExpired || memoryExpired) {
            clearCache(nowMs)
            return true
        }
        return false
    }

    fun clearCache(nowMs: Long = System.currentTimeMillis()) {
        cachedBootstrapUserId = ""
        cachedBootstrap = null
        cachedDocIds = InstagramDiscoveredDocIds()
        cachedDocIdsAtMs = 0L
        cachedDocIdsUserId = ""
        cachedBridgeStories = null
        cachedBridgeStoriesUserId = ""
        cachedBridgeStoriesAtMs = 0L
        lastCacheResetAtMs = nowMs
        InstagramWebBridge.destroy()
    }

    internal fun getCachedBridgeStories(dsUserId: String): List<InstagramStoryReel>? {
        if (dsUserId.isBlank() || cachedBridgeStoriesUserId != dsUserId) return null
        if (System.currentTimeMillis() - cachedBridgeStoriesAtMs > BRIDGE_STORIES_CACHE_TTL_MS) return null
        return cachedBridgeStories?.takeIf { it.isNotEmpty() }
    }

    private fun storeBridgeStories(dsUserId: String, reels: List<InstagramStoryReel>) {
        if (dsUserId.isBlank() || reels.isEmpty()) return
        cachedBridgeStoriesUserId = dsUserId
        cachedBridgeStories = sortStoryReels(reels)
        cachedBridgeStoriesAtMs = System.currentTimeMillis()
    }

    private fun tagBridgeCursor(rawCursor: String?, moreAvailable: Boolean): Pair<String?, Boolean> {
        if (!moreAvailable) return null to false
        val clean = rawCursor?.trim()?.takeIf { it.isNotBlank() && it != "null" }
        val cursor = if (clean != null) {
            if (clean.startsWith(WB_CURSOR_PREFIX)) clean else "$WB_CURSOR_PREFIX$clean"
        } else {
            "${WB_CURSOR_PREFIX}scroll_${bridgePageSeq.getAndIncrement()}"
        }
        return cursor to true
    }

    private fun parseBridgeJsonResult(res: InstagramWebBridge.SameOriginFetchResult): InstagramApiResult<JSONObject> {
        if (res.status <= 0) {
            return InstagramApiResult.Error(res.error.ifBlank { "Instagram Web request failed." })
        }
        return parseHttpResponse(res.status, res.body, res.url)
    }

    private suspend fun bridgeGetJson(url: String, session: InstagramSession): InstagramApiResult<JSONObject>? {
        val ctx = InstagramSessionStore.getAppContext() ?: return null
        val res = InstagramWebBridge.sameOriginFetch(ctx, session, url, method = "GET")
        return parseBridgeJsonResult(res)
    }

    private suspend fun bridgePostJson(
        url: String,
        session: InstagramSession,
        formBody: String? = null
    ): InstagramApiResult<JSONObject>? {
        val ctx = InstagramSessionStore.getAppContext() ?: return null
        val res = InstagramWebBridge.sameOriginFetch(ctx, session, url, method = "POST", formBody = formBody)
        return parseBridgeJsonResult(res)
    }

    private fun getCachedDocIds(dsUserId: String): InstagramDiscoveredDocIds {
        if (cachedDocIdsUserId != dsUserId ||
            System.currentTimeMillis() - cachedDocIdsAtMs > DOC_IDS_CACHE_TTL_MS
        ) {
            return InstagramDiscoveredDocIds()
        }
        return cachedDocIds
    }

    private fun mergeCachedDocIds(dsUserId: String, discovered: InstagramDiscoveredDocIds): InstagramDiscoveredDocIds {
        val base = getCachedDocIds(dsUserId)
        val merged = discovered.mergeWith(base)
        cachedDocIdsUserId = dsUserId
        cachedDocIds = merged
        cachedDocIdsAtMs = System.currentTimeMillis()
        return merged
    }

    private fun invalidateDocIdIfQueryError(dsUserId: String, message: String, isFeed: Boolean = false, isProfilePosts: Boolean = false, isProfilePage: Boolean = false) {
        val lower = message.lowercase(Locale.US)
        if (lower.contains("persisted") || lower.contains("doc_id") || lower.contains("query") || lower.contains("invalid")) {
            val cur = getCachedDocIds(dsUserId)
            cachedDocIds = cur.copy(
                feedTimeline = if (isFeed) "" else cur.feedTimeline,
                feedPagination = if (isFeed) "" else cur.feedPagination,
                profilePosts = if (isProfilePosts) "" else cur.profilePosts,
                profilePage = if (isProfilePage) "" else cur.profilePage
            )
        }
    }

    private suspend fun discoverDocIdsFromHtmlAndBundles(
        html: String,
        session: InstagramSession,
        needFeed: Boolean = false,
        needProfilePosts: Boolean = false,
        needProfilePage: Boolean = false
    ): InstagramDiscoveredDocIds {
        var current = mergeCachedDocIds(
            session.dsUserId,
            InstagramWebParser.extractDocIdsFromText(html)
        )
        val isSatisfied = (!needFeed || current.hasFeedPagination) &&
            (!needProfilePosts || current.hasProfilePosts) &&
            (!needProfilePage || current.hasProfilePage)
        if (isSatisfied || html.isBlank()) return current

        val bundleUrls = InstagramWebParser.extractScriptBundleUrls(html, MAX_BUNDLE_SCAN_COUNT)
        if (bundleUrls.isEmpty()) return current

        return withContext(Dispatchers.IO) {
            bundleScanMutex.withLock {
                current = getCachedDocIds(session.dsUserId)
                val stillNeed = (needFeed && !current.hasFeedPagination) ||
                    (needProfilePosts && !current.hasProfilePosts) ||
                    (needProfilePage && !current.hasProfilePage)
                if (!stillNeed) return@withLock current

                val effectiveUa = session.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }
                for (bundleUrl in bundleUrls) {
                    val found = runCatching {
                        val req = Request.Builder()
                            .url(bundleUrl)
                            .header("User-Agent", effectiveUa)
                            .header("Accept", "*/*")
                            .header("Referer", "$BASE_URL/")
                            .get()
                            .build()
                        NetworkClient.mediaHttpClient.newCall(req).execute().use { resp ->
                            if (resp.code !in 200..299) return@use null
                            val js = resp.body?.string().orEmpty()
                            if (js.contains("PolarisFeedTimeline") ||
                                js.contains("PolarisProfilePosts") ||
                                js.contains("PolarisProfilePageContent") ||
                                js.contains("PolarisStoriesV3")
                            ) {
                                InstagramWebParser.extractDocIdsFromText(js)
                            } else null
                        }
                    }.getOrNull()
                    if (found != null) {
                        current = mergeCachedDocIds(session.dsUserId, current.mergeWith(found))
                        val nowDone = (!needFeed || current.hasFeedPagination) &&
                            (!needProfilePosts || current.hasProfilePosts) &&
                            (!needProfilePage || current.hasProfilePage)
                        if (nowDone) break
                    }
                }
                current
            }
        }
    }

    private sealed class BootstrapFetchResult {
        data class Ready(val data: InstagramHomeBootstrapData, val session: InstagramSession) : BootstrapFetchResult()
        data class AuthRequired(val message: String) : BootstrapFetchResult()
        data class ChallengeRequired(val challengeUrl: String) : BootstrapFetchResult()
        data class RateLimited(val message: String) : BootstrapFetchResult()
        data class Error(val message: String) : BootstrapFetchResult()
    }

    /**
     * Verifies a captured cookie session live against Instagram before persisting or closing login,
     * returning both the user profile and the session enriched with response headers (`csrftoken`, `wwwClaim`).
     */
    suspend fun verifySessionWithMetadata(
        session: InstagramSession
    ): InstagramApiResult<Pair<InstagramUser, InstagramSession>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired("Missing sessionid or user ID.")
        var enrichedSession = session

        suspend fun trackedGet(url: String): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
            requestMutex.withLock {
                throttleIfNeeded()
                runCatching {
                    val request = buildAuthenticatedRequest(url, enrichedSession, "$BASE_URL/", isPost = false).get().build()
                    NetworkClient.mediaHttpClient.newCall(request).execute().use { response ->
                        enrichedSession = InstagramSessionStore.applyMetadataToSession(
                            base = enrichedSession,
                            setCookieHeaders = response.headers("Set-Cookie"),
                            wwwClaimHeader = response.header("x-ig-set-www-claim")
                        )
                        parseHttpResponse(response.code, response.body?.string().orEmpty(), response.request.url.toString())
                    }
                }.getOrElse { e ->
                    InstagramApiResult.Error(e.message ?: "Network error while contacting Instagram.")
                }
            }
        }

        val infoUrl = "$BASE_URL/api/v1/users/${URLEncoder.encode(session.dsUserId, "UTF-8")}/info/"
        val infoRes = trackedGet(infoUrl)
        val userRes: InstagramApiResult<InstagramUser> = when (infoRes) {
            is InstagramApiResult.Success -> {
                val userObj = infoRes.data.optJSONObject("user")
                if (userObj != null) InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
                else InstagramApiResult.Error("Could not read account profile.")
            }
            is InstagramApiResult.AuthRequired -> infoRes
            is InstagramApiResult.ChallengeRequired -> infoRes
            is InstagramApiResult.RateLimited -> infoRes
            is InstagramApiResult.Error -> {
                val fallbackUrl = "$BASE_URL/api/v1/accounts/current_user/?edit=true"
                when (val fb = trackedGet(fallbackUrl)) {
                    is InstagramApiResult.Success -> {
                        val userObj = fb.data.optJSONObject("user")
                        if (userObj != null) InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
                        else InstagramApiResult.Error(infoRes.message)
                    }
                    is InstagramApiResult.AuthRequired -> fb
                    is InstagramApiResult.ChallengeRequired -> fb
                    is InstagramApiResult.RateLimited -> fb
                    is InstagramApiResult.Error -> infoRes
                }
            }
        }

        if (userRes is InstagramApiResult.Success) {
            return InstagramApiResult.Success(userRes.data to enrichedSession)
        }
        if (userRes is InstagramApiResult.AuthRequired ||
            userRes is InstagramApiResult.ChallengeRequired ||
            userRes is InstagramApiResult.RateLimited
        ) {
            return userRes
        }

        // Confirm cookie validity via stories tray in case profile info endpoint is temporarily restricted
        return when (val trayRes = trackedGet("$BASE_URL/api/v1/feed/reels_tray/")) {
            is InstagramApiResult.Success -> {
                InstagramApiResult.Success(
                    InstagramUser(
                        id = enrichedSession.dsUserId,
                        username = enrichedSession.username,
                        fullName = enrichedSession.fullName,
                        profilePicUrl = enrichedSession.profilePicUrl
                    ) to enrichedSession
                )
            }
            is InstagramApiResult.AuthRequired -> trayRes
            is InstagramApiResult.ChallengeRequired -> trayRes
            is InstagramApiResult.RateLimited -> trayRes
            is InstagramApiResult.Error -> userRes as InstagramApiResult.Error
        }
    }

    suspend fun verifySession(session: InstagramSession): InstagramApiResult<InstagramUser> {
        return when (val res = verifySessionWithMetadata(session)) {
            is InstagramApiResult.Success -> InstagramApiResult.Success(res.data.first)
            is InstagramApiResult.AuthRequired -> res
            is InstagramApiResult.ChallengeRequired -> res
            is InstagramApiResult.RateLimited -> res
            is InstagramApiResult.Error -> res
        }
    }

    suspend fun fetchCurrentUser(session: InstagramSession): InstagramApiResult<InstagramUser> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val infoUrl = "$BASE_URL/api/v1/users/${URLEncoder.encode(activeSession.dsUserId, "UTF-8")}/info/"
        val fallbackUrl = "$BASE_URL/api/v1/accounts/current_user/?edit=true"
        val infoRes = executeJsonGet(infoUrl, activeSession)
        when (infoRes) {
            is InstagramApiResult.Success -> {
                val userObj = infoRes.data.optJSONObject("user")
                if (userObj != null) return InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
            }
            is InstagramApiResult.AuthRequired -> return infoRes
            is InstagramApiResult.ChallengeRequired -> return infoRes
            is InstagramApiResult.RateLimited -> return infoRes
            is InstagramApiResult.Error -> Unit
        }
        val fb = executeJsonGet(fallbackUrl, activeSession)
        when (fb) {
            is InstagramApiResult.Success -> {
                val userObj = fb.data.optJSONObject("user")
                if (userObj != null) return InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
            }
            is InstagramApiResult.AuthRequired -> return fb
            is InstagramApiResult.ChallengeRequired -> return fb
            is InstagramApiResult.RateLimited -> return fb
            is InstagramApiResult.Error -> Unit
        }
        // Fallback via authenticated WebView Same-Origin fetch
        for (bridgeUrl in listOf(infoUrl, fallbackUrl)) {
            val br = bridgeGetJson(bridgeUrl, activeSession) ?: break
            if (br is InstagramApiResult.Success) {
                val userObj = br.data.optJSONObject("user")
                if (userObj != null) return InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
            }
            if (br is InstagramApiResult.AuthRequired || br is InstagramApiResult.ChallengeRequired) {
                return br
            }
        }
        return (infoRes as? InstagramApiResult.Error)
            ?: (fb as? InstagramApiResult.Error)
            ?: InstagramApiResult.Error("Could not read account profile.")
    }

    private const val GQL_CURSOR_PREFIX = "gql:"
    private const val WB_CURSOR_PREFIX = "wb:"
    private const val BRIDGE_STORIES_CACHE_TTL_MS = 20_000L
    private const val INITIAL_FEED_TARGET_POSTS = 10
    private const val MAX_INITIAL_AUTO_PAGES = 3
    private const val MAX_EMPTY_SKIP_PAGES = 2

    suspend fun fetchTimelineFeed(
        session: InstagramSession,
        maxId: String? = null,
        existingIds: Set<String> = emptySet()
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val appCtx = InstagramSessionStore.getAppContext()

        // Route WebView-bridge cursors directly to the warm WebView scroll/template paginator
        if (maxId?.startsWith(WB_CURSOR_PREFIX) == true) {
            if (appCtx == null) {
                return InstagramApiResult.Error("Could not load more feed posts from Instagram.")
            }
            val rawHint = maxId.removePrefix(WB_CURSOR_PREFIX).takeIf { it.isNotBlank() && it != "null" }
            val bridgeRes = InstagramWebBridge.loadMoreHomeFeed(
                context = appCtx,
                session = activeSession,
                existingIds = existingIds,
                cursorHint = rawHint
            )
            if (bridgeRes.authRequired) {
                return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
            }
            if (bridgeRes.challengeUrl.isNotBlank()) {
                return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
            }
            if (bridgeRes.stories.isNotEmpty()) {
                storeBridgeStories(activeSession.dsUserId, bridgeRes.stories)
            }
            val (nextTag, more) = tagBridgeCursor(bridgeRes.nextMaxId, bridgeRes.moreAvailable)
            return InstagramApiResult.Success(
                InstagramPagedResult(
                    items = bridgeRes.posts,
                    nextMaxId = nextTag,
                    moreAvailable = more
                )
            )
        }

        val firstPageRes = fetchSingleTimelinePage(activeSession, maxId)
        val collected = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var hasMore = false
        var hardFailure: InstagramApiResult<InstagramPagedResult<InstagramPost>>? = null

        if (firstPageRes is InstagramApiResult.Success) {
            firstPageRes.data.items.forEach { collected[it.id] = it }
            nextCursor = firstPageRes.data.nextMaxId
            hasMore = firstPageRes.data.moreAvailable && !nextCursor.isNullOrBlank()
            val seenCursors = mutableSetOf<String>()
            if (!maxId.isNullOrBlank()) seenCursors.add(maxId)

            val maxExtraPages = if (maxId.isNullOrBlank()) MAX_INITIAL_AUTO_PAGES else MAX_EMPTY_SKIP_PAGES
            var extraFetched = 0
            while (hasMore && !nextCursor.isNullOrBlank() && extraFetched < maxExtraPages) {
                val needMore = if (maxId.isNullOrBlank()) {
                    collected.size < INITIAL_FEED_TARGET_POSTS
                } else {
                    collected.isEmpty()
                }
                if (!needMore) break
                if (!seenCursors.add(nextCursor)) {
                    hasMore = false
                    nextCursor = null
                    break
                }
                extraFetched += 1
                val latestSession = InstagramSessionStore.session.value
                    .takeIf { it.isLoggedIn && it.sessionId == activeSession.sessionId } ?: activeSession
                val nextRes = fetchSingleTimelinePage(latestSession, nextCursor)
                if (nextRes is InstagramApiResult.Success) {
                    nextRes.data.items.forEach { collected[it.id] = it }
                    val candidateCursor = nextRes.data.nextMaxId
                    if (candidateCursor.isNullOrBlank() || candidateCursor == nextCursor || candidateCursor in seenCursors) {
                        nextCursor = null
                        hasMore = false
                    } else {
                        nextCursor = candidateCursor
                        hasMore = nextRes.data.moreAvailable
                    }
                } else {
                    break
                }
            }
        } else if (firstPageRes is InstagramApiResult.AuthRequired ||
            firstPageRes is InstagramApiResult.ChallengeRequired ||
            firstPageRes is InstagramApiResult.RateLimited
        ) {
            return firstPageRes
        } else {
            hardFailure = firstPageRes
        }

        // Definitive WebView bridge fallback:
        // - On initial load: if OkHttp failed OR only returned 0..3 SSR posts
        // - On pagination: if OkHttp/GraphQL failed OR returned 0 items
        val shouldUseBridge = appCtx != null && if (maxId.isNullOrBlank()) {
            hardFailure != null || collected.size < 4
        } else {
            hardFailure != null || collected.isEmpty()
        }

        if (shouldUseBridge && appCtx != null) {
            if (maxId.isNullOrBlank()) {
                val bridgeRes = InstagramWebBridge.fetchHomeFeedAndStories(
                    context = appCtx,
                    session = activeSession,
                    targetPosts = INITIAL_FEED_TARGET_POSTS
                )
                if (bridgeRes.authRequired) {
                    return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
                }
                if (bridgeRes.challengeUrl.isNotBlank()) {
                    return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
                }
                if (bridgeRes.stories.isNotEmpty()) {
                    storeBridgeStories(activeSession.dsUserId, bridgeRes.stories)
                }
                bridgeRes.currentUser?.let { cu ->
                    if (cu.username.isNotBlank()) {
                        InstagramSessionStore.updateAccountIdentity(
                            context = appCtx,
                            username = cu.username,
                            fullName = cu.fullName,
                            profilePicUrl = cu.profilePicUrl
                        )
                    }
                }
                if (bridgeRes.posts.isNotEmpty()) {
                    val merged = LinkedHashMap<String, InstagramPost>()
                    collected.values.forEach { merged[it.id] = it }
                    bridgeRes.posts.forEach { merged[it.id] = it }
                    val (nextTag, more) = tagBridgeCursor(
                        bridgeRes.nextMaxId,
                        bridgeRes.moreAvailable || merged.isNotEmpty()
                    )
                    return InstagramApiResult.Success(
                        InstagramPagedResult(
                            items = merged.values.toList(),
                            nextMaxId = nextTag,
                            moreAvailable = more
                        )
                    )
                }
            } else {
                val rawHint = maxId.removePrefix(GQL_CURSOR_PREFIX).takeIf { it.isNotBlank() && it != "null" }
                val bridgeRes = InstagramWebBridge.loadMoreHomeFeed(
                    context = appCtx,
                    session = activeSession,
                    existingIds = existingIds,
                    cursorHint = rawHint
                )
                if (bridgeRes.authRequired) {
                    return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
                }
                if (bridgeRes.challengeUrl.isNotBlank()) {
                    return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
                }
                if (bridgeRes.stories.isNotEmpty()) {
                    storeBridgeStories(activeSession.dsUserId, bridgeRes.stories)
                }
                if (bridgeRes.posts.isNotEmpty() || bridgeRes.moreAvailable) {
                    val (nextTag, more) = tagBridgeCursor(bridgeRes.nextMaxId, bridgeRes.moreAvailable)
                    return InstagramApiResult.Success(
                        InstagramPagedResult(
                            items = bridgeRes.posts,
                            nextMaxId = nextTag,
                            moreAvailable = more
                        )
                    )
                }
            }
        }

        if (collected.isEmpty() && hardFailure != null) {
            return hardFailure
        }

        return InstagramApiResult.Success(
            InstagramPagedResult(
                items = collected.values.toList(),
                nextMaxId = if (hasMore) nextCursor else null,
                moreAvailable = hasMore && !nextCursor.isNullOrBlank()
            )
        )
    }

    private suspend fun fetchSingleTimelinePage(
        activeSession: InstagramSession,
        maxId: String?
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        val isGqlCursor = maxId?.startsWith(GQL_CURSOR_PREFIX) == true
        val rawCursor = if (isGqlCursor) maxId?.removePrefix(GQL_CURSOR_PREFIX) else maxId
        val deviceId = activeSession.igDid.ifBlank { fallbackDeviceId }

        // If cursor came from GraphQL, go straight to GraphQL pagination instead of hitting REST with a wrong cursor
        var restRes: InstagramApiResult<JSONObject>? = null
        if (!isGqlCursor) {
            val postUrl = "$BASE_URL/api/v1/feed/timeline/"
            val reason = if (rawCursor.isNullOrBlank()) "cold_start_fetch" else "pagination"
            val tzOffsetSeconds = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000
            val formBodyStr = buildString {
                append("is_async_ads_in_headload_enabled=0")
                append("&is_async_ads_double_request=0")
                append("&is_async_ads_rti=0")
                append("&rti_delivery_backend=0")
                append("&reason=").append(reason)
                append("&is_pull_to_refresh=0")
                append("&feed_view_info=").append(URLEncoder.encode("[]", "UTF-8"))
                append("&timezone_offset=").append(tzOffsetSeconds)
                append("&device_id=").append(URLEncoder.encode(deviceId, "UTF-8"))
                append("&_uuid=").append(URLEncoder.encode(deviceId, "UTF-8"))
                append("&client_session_id=").append(URLEncoder.encode(clientSessionId, "UTF-8"))
                if (!rawCursor.isNullOrBlank()) {
                    append("&max_id=").append(URLEncoder.encode(rawCursor, "UTF-8"))
                }
            }
            val postBody = formBodyStr.toRequestBody("application/x-www-form-urlencoded".toMediaType())
            val postRes = executeJsonPost(postUrl, activeSession, body = postBody)
            restRes = postRes

            if (postRes is InstagramApiResult.AuthRequired ||
                postRes is InstagramApiResult.ChallengeRequired ||
                postRes is InstagramApiResult.RateLimited
            ) {
                return postRes
            }

            if (postRes is InstagramApiResult.Success) {
                val page = InstagramWebParser.extractFeedPageFromJson(postRes.data)
                if (page.items.isNotEmpty() || (!rawCursor.isNullOrBlank() && page.moreAvailable && !page.nextMaxId.isNullOrBlank())) {
                    return InstagramApiResult.Success(page)
                }
            }
        }

        // 2) Web SSR Relay + GraphQL fallback
        val cachedIdsBefore = getCachedDocIds(activeSession.dsUserId)
        val cachedBoot = getFreshBootstrap(activeSession.dsUserId)
        var lastGqlError: InstagramApiResult.Error? = null

        // Fast path for GraphQL pagination when doc_id is already cached (avoids refetching HTML every 15s)
        if (isGqlCursor && !rawCursor.isNullOrBlank() && cachedIdsBefore.hasFeedPagination && activeSession.lsdToken.isNotBlank()) {
            val fastDocId = cachedIdsBefore.feedPagination.ifBlank { cachedIdsBefore.feedTimeline }
            val fastGqlRes = executeFeedGraphQl(activeSession, fastDocId, rawCursor, deviceId)
            when (fastGqlRes) {
                is InstagramApiResult.AuthRequired,
                is InstagramApiResult.ChallengeRequired,
                is InstagramApiResult.RateLimited -> return fastGqlRes
                is InstagramApiResult.Success -> {
                    val gqlPage = InstagramWebParser.extractFeedPageFromJson(fastGqlRes.data)
                    if (gqlPage.items.isNotEmpty() || InstagramWebParser.hasRecognizedFeedContainer(fastGqlRes.data)) {
                        return InstagramApiResult.Success(tagGraphQlCursor(gqlPage))
                    }
                }
                is InstagramApiResult.Error -> {
                    invalidateDocIdIfQueryError(activeSession.dsUserId, fastGqlRes.message, isFeed = true)
                    lastGqlError = fastGqlRes
                }
            }
        }

        val needForceRefresh = cachedBoot == null ||
            (rawCursor.isNullOrBlank() && cachedBoot.ssrFeedPage?.items.isNullOrEmpty() && !cachedIdsBefore.hasFeedPagination)
        val bootstrapResult = fetchHomePageBootstrap(
            activeSession,
            forceRefresh = needForceRefresh
        )
        when (bootstrapResult) {
            is BootstrapFetchResult.AuthRequired -> return InstagramApiResult.AuthRequired(bootstrapResult.message)
            is BootstrapFetchResult.ChallengeRequired -> return InstagramApiResult.ChallengeRequired(challengeUrl = bootstrapResult.challengeUrl)
            is BootstrapFetchResult.RateLimited -> return InstagramApiResult.RateLimited(bootstrapResult.message)
            is BootstrapFetchResult.Ready -> {
                val bootData = bootstrapResult.data
                val updatedSession = bootstrapResult.session
                if (rawCursor.isNullOrBlank() && bootData.ssrFeedPage != null && bootData.ssrFeedPage.items.isNotEmpty()) {
                    return InstagramApiResult.Success(tagGraphQlCursor(bootData.ssrFeedPage))
                }
                var docIds = getCachedDocIds(updatedSession.dsUserId)
                if (!docIds.hasFeedPagination && bootData.html.isNotBlank()) {
                    docIds = discoverDocIdsFromHtmlAndBundles(
                        html = bootData.html,
                        session = updatedSession,
                        needFeed = true
                    )
                }
                val docId = if (rawCursor.isNullOrBlank()) {
                    docIds.feedTimeline.ifBlank { bootData.feedTimelineDocId }
                } else {
                    docIds.feedPagination.ifBlank { docIds.feedTimeline }.ifBlank {
                        bootData.feedPaginationDocId.ifBlank { bootData.feedTimelineDocId }
                    }
                }
                if (docId.isNotBlank() && (rawCursor.isNullOrBlank() || isGqlCursor)) {
                    val gqlRes = executeFeedGraphQl(updatedSession, docId, rawCursor, deviceId)
                    when (gqlRes) {
                        is InstagramApiResult.AuthRequired,
                        is InstagramApiResult.ChallengeRequired,
                        is InstagramApiResult.RateLimited -> return gqlRes
                        is InstagramApiResult.Success -> {
                            val gqlPage = InstagramWebParser.extractFeedPageFromJson(gqlRes.data)
                            if (gqlPage.items.isNotEmpty() || InstagramWebParser.hasRecognizedFeedContainer(gqlRes.data)) {
                                return InstagramApiResult.Success(tagGraphQlCursor(gqlPage))
                            }
                        }
                        is InstagramApiResult.Error -> {
                            invalidateDocIdIfQueryError(updatedSession.dsUserId, gqlRes.message, isFeed = true)
                            lastGqlError = gqlRes
                        }
                    }
                }
                if (rawCursor.isNullOrBlank() && bootData.ssrFeedPage != null) {
                    return InstagramApiResult.Success(tagGraphQlCursor(bootData.ssrFeedPage))
                }
            }
            is BootstrapFetchResult.Error -> Unit
        }

        // Only return empty success if server explicitly returned a recognized feed container with 0 items
        if (restRes is InstagramApiResult.Success && InstagramWebParser.hasRecognizedFeedContainer(restRes.data)) {
            return InstagramApiResult.Success(InstagramWebParser.extractFeedPageFromJson(restRes.data))
        }
        return when {
            lastGqlError != null -> lastGqlError
            restRes is InstagramApiResult.Error -> restRes
            else -> InstagramApiResult.Error("Could not load more feed posts from Instagram.")
        }
    }

    private suspend fun executeFeedGraphQl(
        session: InstagramSession,
        docId: String,
        rawCursor: String?,
        deviceId: String
    ): InstagramApiResult<JSONObject> {
        val friendlyName = if (rawCursor.isNullOrBlank()) {
            "PolarisFeedTimelineRootV2Query"
        } else {
            "PolarisFeedTimelinePaginationQuery"
        }
        val variablesJson = JSONObject().apply {
            put("after", rawCursor ?: JSONObject.NULL)
            put("before", JSONObject.NULL)
            put("first", 12)
            put("last", JSONObject.NULL)
            put(
                "data",
                JSONObject().apply {
                    put("device_id", "web_${deviceId.take(12)}")
                    put("is_async_ads_double_request", "0")
                    put("is_async_ads_in_headload_enabled", "0")
                    put("is_async_ads_rti", "0")
                    put("rti_delivery_backend", "0")
                }
            )
            put("__relay_internal__pv__PolarisIsLoggedInrelayprovider", true)
            put("__relay_internal__pv__PolarisFeedShareMenurelayprovider", false)
        }.toString()
        return executeGraphQlPost(session, docId, friendlyName, variablesJson)
    }

    private fun tagGraphQlCursor(page: InstagramPagedResult<InstagramPost>): InstagramPagedResult<InstagramPost> {
        val raw = page.nextMaxId?.takeIf { it.isNotBlank() && it != "null" } ?: return page
        val tagged = if (raw.startsWith(GQL_CURSOR_PREFIX)) raw else "$GQL_CURSOR_PREFIX$raw"
        return page.copy(nextMaxId = tagged)
    }

    suspend fun fetchStoriesTray(
        session: InstagramSession
    ): InstagramApiResult<List<InstagramStoryReel>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)

        val primaryUrl = "$BASE_URL/api/v1/feed/reels_tray/"
        val firstRes = executeJsonGet(primaryUrl, activeSession)
        if (firstRes is InstagramApiResult.AuthRequired ||
            firstRes is InstagramApiResult.ChallengeRequired ||
            firstRes is InstagramApiResult.RateLimited
        ) {
            return firstRes
        }
        if (firstRes is InstagramApiResult.Success) {
            val reels = InstagramWebParser.extractStoryReels(firstRes.data)
            if (reels.isNotEmpty()) {
                return InstagramApiResult.Success(sortStoryReels(reels))
            }
        }

        val latestSession = InstagramSessionStore.session.value
            .takeIf { it.isLoggedIn && it.sessionId == activeSession.sessionId } ?: activeSession
        val secondRes = executeJsonGet("$BASE_URL/api/v1/feed/reels_tray/?reason=pull_to_refresh", latestSession)
        if (secondRes is InstagramApiResult.AuthRequired ||
            secondRes is InstagramApiResult.ChallengeRequired ||
            secondRes is InstagramApiResult.RateLimited
        ) {
            return secondRes
        }
        if (secondRes is InstagramApiResult.Success) {
            val reels = InstagramWebParser.extractStoryReels(secondRes.data)
            if (reels.isNotEmpty()) {
                return InstagramApiResult.Success(sortStoryReels(reels))
            }
        }

        // Web SSR Relay + GraphQL fallback
        when (val bootstrapResult = fetchHomePageBootstrap(latestSession, forceRefresh = getFreshBootstrap(latestSession.dsUserId) == null)) {
            is BootstrapFetchResult.AuthRequired -> return InstagramApiResult.AuthRequired(bootstrapResult.message)
            is BootstrapFetchResult.ChallengeRequired -> return InstagramApiResult.ChallengeRequired(challengeUrl = bootstrapResult.challengeUrl)
            is BootstrapFetchResult.RateLimited -> return InstagramApiResult.RateLimited(bootstrapResult.message)
            is BootstrapFetchResult.Ready -> {
                val bootData = bootstrapResult.data
                if (!bootData.ssrStoryReels.isNullOrEmpty()) {
                    return InstagramApiResult.Success(sortStoryReels(bootData.ssrStoryReels))
                }
                if (bootData.storiesTrayDocId.isNotBlank()) {
                    val gqlRes = executeGraphQlPost(
                        session = bootstrapResult.session,
                        docId = bootData.storiesTrayDocId,
                        friendlyName = "PolarisStoriesV3TrayContainerQuery",
                        variablesJson = """{"data":{"is_following_feed":false}}"""
                    )
                    when (gqlRes) {
                        is InstagramApiResult.AuthRequired,
                        is InstagramApiResult.ChallengeRequired,
                        is InstagramApiResult.RateLimited -> return gqlRes
                        is InstagramApiResult.Success -> {
                            val reels = InstagramWebParser.extractStoryReels(gqlRes.data)
                            if (reels.isNotEmpty() || InstagramWebParser.hasRecognizedStoryTrayContainer(gqlRes.data)) {
                                return InstagramApiResult.Success(sortStoryReels(reels))
                            }
                        }
                        is InstagramApiResult.Error -> Unit
                    }
                }
                if (bootData.ssrStoryReels != null) {
                    return InstagramApiResult.Success(emptyList())
                }
            }
            is BootstrapFetchResult.Error -> Unit
        }

        getCachedBridgeStories(activeSession.dsUserId)?.let { cached ->
            return InstagramApiResult.Success(cached)
        }

        // Same-Origin WebView bridge fallback for Stories tray
        when (val bridgeRes = bridgeGetJson(primaryUrl, latestSession)) {
            is InstagramApiResult.Success -> {
                val reels = InstagramWebParser.extractStoryReels(bridgeRes.data)
                if (reels.isNotEmpty()) {
                    val sorted = sortStoryReels(reels)
                    storeBridgeStories(latestSession.dsUserId, sorted)
                    return InstagramApiResult.Success(sorted)
                }
            }
            is InstagramApiResult.AuthRequired -> return bridgeRes
            is InstagramApiResult.ChallengeRequired -> return bridgeRes
            else -> Unit
        }

        if (secondRes is InstagramApiResult.Success && InstagramWebParser.hasRecognizedStoryTrayContainer(secondRes.data)) {
            return InstagramApiResult.Success(emptyList())
        }
        if (firstRes is InstagramApiResult.Success && InstagramWebParser.hasRecognizedStoryTrayContainer(firstRes.data)) {
            return InstagramApiResult.Success(emptyList())
        }
        return when {
            firstRes is InstagramApiResult.Error -> firstRes
            secondRes is InstagramApiResult.Error -> secondRes
            else -> InstagramApiResult.Error("Could not load Stories tray from Instagram.")
        }
    }

    private fun sortStoryReels(reels: List<InstagramStoryReel>): List<InstagramStoryReel> {
        return reels.sortedWith(
            compareByDescending<InstagramStoryReel> { it.hasUnseen }
                .thenByDescending { it.latestReelMedia }
        )
    }

    suspend fun fetchStoryReelMedia(
        session: InstagramSession,
        userId: String,
        username: String = ""
    ): InstagramApiResult<List<InstagramStoryItem>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val encodedId = URLEncoder.encode(userId, "UTF-8")

        val url = "$BASE_URL/api/v1/feed/reels_media/?reel_ids=$encodedId"
        val res = executeJsonGet(url, activeSession)
        val primaryItems = (res as? InstagramApiResult.Success)
            ?.let { InstagramWebParser.extractStoryItemsFromPayload(it.data, userId) }
            .orEmpty()
        if (res is InstagramApiResult.Success && primaryItems.isNotEmpty()) {
            return InstagramApiResult.Success(primaryItems)
        }
        if (res is InstagramApiResult.AuthRequired ||
            res is InstagramApiResult.ChallengeRequired ||
            res is InstagramApiResult.RateLimited
        ) {
            return res
        }

        // Fallback 1: user story REST endpoint
        val fallbackUrl = "$BASE_URL/api/v1/feed/user/$encodedId/story/"
        val fbRes = executeJsonGet(fallbackUrl, activeSession)
        val fbItems = (fbRes as? InstagramApiResult.Success)
            ?.let { InstagramWebParser.extractStoryItemsFromPayload(it.data, userId) }
            .orEmpty()
        if (fbRes is InstagramApiResult.Success && fbItems.isNotEmpty()) {
            return InstagramApiResult.Success(fbItems)
        }
        if (fbRes is InstagramApiResult.AuthRequired ||
            fbRes is InstagramApiResult.ChallengeRequired ||
            fbRes is InstagramApiResult.RateLimited
        ) {
            return fbRes
        }

        // Fallback 2: GraphQL reels media query if doc_id was discovered
        val cachedDocId = getFreshBootstrap(activeSession.dsUserId)?.storiesMediaDocId.orEmpty()
        if (cachedDocId.isNotBlank()) {
            val vars = JSONObject().apply {
                put("reel_ids_arr", org.json.JSONArray().put(userId))
            }.toString()
            val gqlRes = executeGraphQlPost(activeSession, cachedDocId, "PolarisStoriesV3ReelPageGalleryQuery", vars)
            if (gqlRes is InstagramApiResult.Success) {
                val gqlItems = InstagramWebParser.extractStoryItemsFromPayload(gqlRes.data, userId)
                if (gqlItems.isNotEmpty()) return InstagramApiResult.Success(gqlItems)
            }
        }

        // Fallback 3: Web SSR story page (/stories/<username>/)
        if (username.isNotBlank()) {
            val storyUrl = "$BASE_URL/stories/${URLEncoder.encode(username, "UTF-8")}/"
            val htmlRes = fetchHtmlWithSession(storyUrl, activeSession)
            if (htmlRes is InstagramApiResult.Success) {
                val parsed = InstagramWebParser.parseHtmlBootstrap(htmlRes.data, targetStoryUserId = userId)
                if (!parsed.ssrStoryItems.isNullOrEmpty()) {
                    return InstagramApiResult.Success(parsed.ssrStoryItems)
                }
            }
        }

        // Fallback 4: Same-Origin WebView fetch for Story media
        for (bridgeUrl in listOf(url, fallbackUrl)) {
            val br = bridgeGetJson(bridgeUrl, activeSession) ?: break
            if (br is InstagramApiResult.Success) {
                val bItems = InstagramWebParser.extractStoryItemsFromPayload(br.data, userId)
                if (bItems.isNotEmpty()) return InstagramApiResult.Success(bItems)
            }
            if (br is InstagramApiResult.AuthRequired || br is InstagramApiResult.ChallengeRequired) return br
        }

        return when {
            res is InstagramApiResult.Success -> InstagramApiResult.Success(primaryItems)
            fbRes is InstagramApiResult.Success -> InstagramApiResult.Success(fbItems)
            res is InstagramApiResult.Error -> res
            else -> fbRes as? InstagramApiResult.Error ?: InstagramApiResult.Error("Stories unavailable.")
        }
    }

    suspend fun fetchMediaInfo(
        session: InstagramSession,
        mediaId: String
    ): InstagramApiResult<InstagramPost> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val numericId = mediaId.substringBefore('_').trim()
        if (numericId.isBlank()) return InstagramApiResult.Error("Invalid media ID.")
        val activeSession = if (session.csrfToken.isNotBlank()) session else ensureWebSessionReady(session)
        val url = "$BASE_URL/api/v1/media/${URLEncoder.encode(numericId, "UTF-8")}/info/"
        val res = executeJsonGet(url, activeSession, highPriority = true)
        when (res) {
            is InstagramApiResult.Success -> {
                val items = res.data.optJSONArray("items")
                val obj = items?.optJSONObject(0)
                val post = obj?.let(InstagramWebParser::parsePost)
                if (post != null) return InstagramApiResult.Success(post)
            }
            is InstagramApiResult.AuthRequired -> return res
            is InstagramApiResult.ChallengeRequired -> return res
            is InstagramApiResult.RateLimited -> return res
            is InstagramApiResult.Error -> Unit
        }
        // Same-Origin WebView fallback preserves full original-quality video_dash_manifest
        return when (val br = bridgeGetJson(url, activeSession)) {
            is InstagramApiResult.Success -> {
                val items = br.data.optJSONArray("items")
                val obj = items?.optJSONObject(0)
                val post = obj?.let(InstagramWebParser::parsePost)
                if (post != null) InstagramApiResult.Success(post)
                else InstagramApiResult.Error("Media details unavailable.")
            }
            is InstagramApiResult.AuthRequired -> br
            is InstagramApiResult.ChallengeRequired -> br
            is InstagramApiResult.RateLimited -> br
            is InstagramApiResult.Error -> br
            null -> (res as? InstagramApiResult.Error) ?: InstagramApiResult.Error("Media details unavailable.")
        }
    }

    suspend fun fetchSavedPosts(
        session: InstagramSession,
        maxId: String? = null
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val url = buildString {
            append("$BASE_URL/api/v1/feed/saved/posts/")
            if (!maxId.isNullOrBlank()) {
                append("?max_id=")
                append(URLEncoder.encode(maxId, "UTF-8"))
            }
        }
        val rawRes = executeJsonGet(url, activeSession)
        val effectiveRes = if (rawRes is InstagramApiResult.Error) {
            bridgeGetJson(url, activeSession) ?: rawRes
        } else {
            rawRes
        }
        return when (effectiveRes) {
            is InstagramApiResult.Success -> {
                val posts = mutableListOf<InstagramPost>()
                val arr = effectiveRes.data.optJSONArray("items")
                    ?: effectiveRes.data.optJSONObject("data")?.optJSONArray("items")
                    ?: effectiveRes.data.optJSONArray("feed_items")
                    ?: effectiveRes.data.optJSONObject("data")?.optJSONArray("feed_items")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val entry = arr.optJSONObject(i) ?: continue
                        val media = entry.optJSONObject("media")
                            ?: entry.optJSONObject("media_or_ad")
                            ?: entry
                        InstagramWebParser.parsePost(media)?.copy(hasSaved = true)?.let(posts::add)
                    }
                } else {
                    posts.addAll(InstagramWebParser.extractFeedPosts(effectiveRes.data).map { it.copy(hasSaved = true) })
                }
                val dataObj = effectiveRes.data.optJSONObject("data")
                val nextMaxId = effectiveRes.data.takeIf { !it.isNull("next_max_id") }
                    ?.optString("next_max_id")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: dataObj?.takeIf { !it.isNull("next_max_id") }
                        ?.optString("next_max_id")
                        ?.takeIf { it.isNotBlank() && it != "null" }
                val moreAvailable = when {
                    effectiveRes.data.has("more_available") && !effectiveRes.data.isNull("more_available") ->
                        effectiveRes.data.optBoolean("more_available", nextMaxId != null)
                    dataObj != null && dataObj.has("more_available") && !dataObj.isNull("more_available") ->
                        dataObj.optBoolean("more_available", nextMaxId != null)
                    else -> nextMaxId != null
                }
                InstagramApiResult.Success(
                    InstagramPagedResult(
                        items = posts.distinctBy { it.id },
                        nextMaxId = nextMaxId,
                        moreAvailable = moreAvailable && nextMaxId != null
                    )
                )
            }
            is InstagramApiResult.AuthRequired -> effectiveRes
            is InstagramApiResult.ChallengeRequired -> effectiveRes
            is InstagramApiResult.RateLimited -> effectiveRes
            is InstagramApiResult.Error -> effectiveRes
        }
    }

    suspend fun fetchUserProfile(
        session: InstagramSession,
        username: String
    ): InstagramApiResult<InstagramProfilePayload> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val cleanInput = username.trim().removePrefix("@")
        val cleanUsername = cleanInput.lowercase(Locale.US)
        if (cleanUsername.isBlank()) {
            return InstagramApiResult.Error("Invalid username.")
        }
        val activeSession = ensureWebSessionReady(session)

        val isOwnProfile = cleanUsername == "me" ||
            cleanUsername == activeSession.dsUserId ||
            (activeSession.username.isNotBlank() && cleanUsername == activeSession.username.lowercase(Locale.US))
        val isNumericId = cleanUsername.all { it.isDigit() } && cleanUsername.length >= 4

        var lastAuthIssue: InstagramApiResult.AuthRequired? = null
        var lastRateLimitIssue: InstagramApiResult.RateLimited? = null
        var lastError: InstagramApiResult.Error? = null

        fun canViewPosts(user: InstagramUser): Boolean {
            return user.id.isNotBlank() &&
                (!user.isPrivate || user.id == activeSession.dsUserId || user.isFollowedByViewer)
        }

        fun mergeProfileUsers(base: InstagramUser?, incoming: InstagramUser?): InstagramUser? {
            if (base == null) return incoming
            if (incoming == null) return base
            return InstagramUser(
                id = incoming.id.ifBlank { base.id },
                username = incoming.username.ifBlank { base.username },
                fullName = incoming.fullName.ifBlank { base.fullName },
                profilePicUrl = incoming.profilePicUrl.ifBlank { base.profilePicUrl },
                isVerified = incoming.isVerified || base.isVerified,
                isPrivate = if (incoming.countsKnown) incoming.isPrivate else base.isPrivate,
                biography = incoming.biography.ifBlank { base.biography },
                externalUrl = incoming.externalUrl.ifBlank { base.externalUrl },
                postCount = if (incoming.countsKnown) incoming.postCount else base.postCount,
                followerCount = if (incoming.countsKnown) incoming.followerCount else base.followerCount,
                followingCount = if (incoming.countsKnown) incoming.followingCount else base.followingCount,
                hasActiveStory = incoming.hasActiveStory || base.hasActiveStory,
                isFollowedByViewer = incoming.isFollowedByViewer || base.isFollowedByViewer,
                countsKnown = incoming.countsKnown || base.countsKnown
            )
        }

        suspend fun tryBridgeProfile(
            targetName: String,
            existingUser: InstagramUser? = null
        ): InstagramApiResult<InstagramProfilePayload>? {
            val ctx = InstagramSessionStore.getAppContext() ?: return null
            if (targetName.isBlank()) return null
            val bridgeRes = InstagramWebBridge.fetchProfileWithPosts(
                context = ctx,
                session = activeSession,
                username = targetName
            )
            if (bridgeRes.authRequired) {
                return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
            }
            if (bridgeRes.challengeUrl.isNotBlank()) {
                return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
            }
            val mergedUser = mergeProfileUsers(existingUser, bridgeRes.user)
            if (mergedUser != null && (bridgeRes.posts.isNotEmpty() || existingUser == null || mergedUser.countsKnown || mergedUser.biography.isNotBlank())) {
                val (nextTag, more) = tagBridgeCursor(bridgeRes.nextMaxId, bridgeRes.moreAvailable)
                val finalPosts = bridgeRes.posts.map { p ->
                    if (p.owner.username.isBlank() || p.owner.id.isBlank()) {
                        p.copy(owner = mergeProfileUsers(p.owner, mergedUser) ?: mergedUser)
                    } else p
                }
                return InstagramApiResult.Success(
                    InstagramProfilePayload(
                        user = mergedUser,
                        posts = finalPosts,
                        nextMaxId = nextTag,
                        moreAvailable = more
                    )
                )
            }
            return null
        }

        suspend fun buildPayloadFromUser(user: InstagramUser, profileHtml: String = ""): InstagramProfilePayload {
            if (!canViewPosts(user)) {
                return InstagramProfilePayload(user = user, posts = emptyList())
            }
            val postsRes = fetchUserPosts(
                session = activeSession,
                userId = user.id,
                maxId = null,
                refererUsername = user.username,
                fallbackOwner = user,
                profileHtmlHint = profileHtml
            )
            val basePayload = when (postsRes) {
                is InstagramApiResult.Success -> InstagramProfilePayload(
                    user = user,
                    posts = postsRes.data.items,
                    nextMaxId = postsRes.data.nextMaxId,
                    moreAvailable = postsRes.data.moreAvailable
                )
                is InstagramApiResult.AuthRequired -> InstagramProfilePayload(
                    user = user,
                    posts = emptyList(),
                    postsError = postsRes.message
                )
                is InstagramApiResult.ChallengeRequired -> InstagramProfilePayload(
                    user = user,
                    posts = emptyList(),
                    postsError = postsRes.message
                )
                is InstagramApiResult.RateLimited -> InstagramProfilePayload(
                    user = user,
                    posts = emptyList(),
                    postsError = postsRes.message
                )
                is InstagramApiResult.Error -> InstagramProfilePayload(
                    user = user,
                    posts = emptyList(),
                    postsError = postsRes.message
                )
            }
            if (basePayload.posts.isEmpty() && user.username.isNotBlank() && (!user.countsKnown || user.postCount > 0)) {
                val br = tryBridgeProfile(user.username, user)
                if (br is InstagramApiResult.Success && (br.data.posts.isNotEmpty() || br.data.user.biography.isNotBlank())) {
                    return br.data
                }
            }
            return basePayload
        }

        // 0) Direct user-id path (own profile or numeric user ID)
        val directUserId = when {
            isOwnProfile -> activeSession.dsUserId
            isNumericId -> cleanUsername
            else -> ""
        }
        if (directUserId.isNotBlank()) {
            val infoUrl = "$BASE_URL/api/v1/users/${URLEncoder.encode(directUserId, "UTF-8")}/info/"
            when (val infoRes = executeJsonGet(infoUrl, activeSession)) {
                is InstagramApiResult.ChallengeRequired -> return infoRes
                is InstagramApiResult.AuthRequired -> lastAuthIssue = infoRes
                is InstagramApiResult.RateLimited -> lastRateLimitIssue = infoRes
                is InstagramApiResult.Error -> lastError = infoRes
                is InstagramApiResult.Success -> {
                    val userObj = infoRes.data.optJSONObject("user")
                    if (userObj != null) {
                        val user = InstagramWebParser.parseUser(userObj)
                        return InstagramApiResult.Success(buildPayloadFromUser(user))
                    }
                }
            }
        }

        // If looking up "me" and info endpoint failed, try current_user
        if (isOwnProfile) {
            when (val meRes = fetchCurrentUser(activeSession)) {
                is InstagramApiResult.ChallengeRequired -> return meRes
                is InstagramApiResult.AuthRequired -> lastAuthIssue = meRes
                is InstagramApiResult.RateLimited -> lastRateLimitIssue = meRes
                is InstagramApiResult.Error -> lastError = meRes
                is InstagramApiResult.Success -> {
                    return InstagramApiResult.Success(buildPayloadFromUser(meRes.data))
                }
            }
        }

        val lookupName = if (isOwnProfile) activeSession.username.lowercase(Locale.US) else cleanUsername
        if (lookupName.isNotBlank() && !isNumericId) {
            val encodedName = URLEncoder.encode(lookupName, "UTF-8")
            val profileReferer = "$BASE_URL/$lookupName/"

            // 1) Primary web_profile_info endpoint
            val webUrl = "$BASE_URL/api/v1/users/web_profile_info/?username=$encodedName"
            when (val res = executeJsonGet(webUrl, activeSession, referer = profileReferer)) {
                is InstagramApiResult.ChallengeRequired -> return res
                is InstagramApiResult.AuthRequired -> lastAuthIssue = res
                is InstagramApiResult.RateLimited -> lastRateLimitIssue = res
                is InstagramApiResult.Error -> lastError = res
                is InstagramApiResult.Success -> {
                    val userObj = res.data.optJSONObject("data")?.optJSONObject("user")
                    if (userObj != null) {
                        val user = InstagramWebParser.parseGraphUser(userObj)
                        val timeline = userObj.optJSONObject("edge_owner_to_timeline_media")
                        val edges = timeline?.optJSONArray("edges")
                        val posts = mutableListOf<InstagramPost>()
                        if (edges != null) {
                            for (i in 0 until edges.length()) {
                                val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                                InstagramWebParser.parseGraphNodePost(node, user)?.let(posts::add)
                            }
                        }
                        val pageInfo = timeline?.optJSONObject("page_info")
                        val hasNext = pageInfo?.optBoolean("has_next_page", false) == true
                        val endCursor = pageInfo?.optString("end_cursor")?.takeIf { it.isNotBlank() && it != "null" }

                        if (posts.isEmpty() && canViewPosts(user) && (!user.countsKnown || user.postCount > 0)) {
                            return InstagramApiResult.Success(buildPayloadFromUser(user))
                        }

                        val taggedCursor = endCursor?.let { if (it.startsWith(GQL_CURSOR_PREFIX)) it else "$GQL_CURSOR_PREFIX$it" }
                        return InstagramApiResult.Success(
                            InstagramProfilePayload(
                                user = user,
                                posts = posts.distinctBy { it.id },
                                nextMaxId = if (hasNext) taggedCursor else null,
                                moreAvailable = hasNext && taggedCursor != null
                            )
                        )
                    } else {
                        lastError = InstagramApiResult.Error("Account @$lookupName was not found.")
                    }
                }
            }

            // 2) Fallback: REST v1 usernameinfo endpoint
            val usernameInfoUrl = "$BASE_URL/api/v1/users/$encodedName/usernameinfo/"
            when (val infoRes = executeJsonGet(usernameInfoUrl, activeSession, referer = profileReferer)) {
                is InstagramApiResult.ChallengeRequired -> return infoRes
                is InstagramApiResult.AuthRequired -> lastAuthIssue = infoRes
                is InstagramApiResult.RateLimited -> lastRateLimitIssue = infoRes
                is InstagramApiResult.Error -> if (lastError == null) lastError = infoRes
                is InstagramApiResult.Success -> {
                    val userObj = infoRes.data.optJSONObject("user")
                    if (userObj != null) {
                        val user = InstagramWebParser.parseUser(userObj)
                        return InstagramApiResult.Success(buildPayloadFromUser(user))
                    }
                }
            }

            // 3) Fallback: web topsearch exact username match -> user info + feed
            val searchUrl = "$BASE_URL/api/v1/web/search/topsearch/?context=blended&query=$encodedName&rank_token=0.5&include_reel=true"
            when (val searchRes = executeJsonGet(searchUrl, activeSession, referer = "$BASE_URL/")) {
                is InstagramApiResult.ChallengeRequired -> return searchRes
                is InstagramApiResult.AuthRequired -> if (lastAuthIssue == null) lastAuthIssue = searchRes
                is InstagramApiResult.RateLimited -> if (lastRateLimitIssue == null) lastRateLimitIssue = searchRes
                is InstagramApiResult.Error -> Unit
                is InstagramApiResult.Success -> {
                    val usersArr = searchRes.data.optJSONArray("users")
                    var matchedUser: InstagramUser? = null
                    if (usersArr != null) {
                        for (i in 0 until usersArr.length()) {
                            val uObj = usersArr.optJSONObject(i)?.optJSONObject("user") ?: continue
                            val u = InstagramWebParser.parseUser(uObj)
                            if (u.username.equals(lookupName, ignoreCase = true)) {
                                matchedUser = u
                                break
                            }
                        }
                    }
                    if (matchedUser != null) {
                        val enriched = if (matchedUser.id.isNotBlank()) {
                            val detailRes = executeJsonGet(
                                "$BASE_URL/api/v1/users/${URLEncoder.encode(matchedUser.id, "UTF-8")}/info/",
                                activeSession,
                                referer = profileReferer
                            )
                            if (detailRes is InstagramApiResult.Success) {
                                detailRes.data.optJSONObject("user")?.let(InstagramWebParser::parseUser) ?: matchedUser
                            } else {
                                matchedUser
                            }
                        } else {
                            matchedUser
                        }
                        return InstagramApiResult.Success(buildPayloadFromUser(enriched))
                    }
                }
            }

            // 4) Fallback: Web SSR HTML profile page + GraphQL profile info discovery
            when (val htmlRes = fetchHtmlWithSession(profileReferer, activeSession)) {
                is InstagramApiResult.ChallengeRequired -> return htmlRes
                is InstagramApiResult.AuthRequired -> if (lastAuthIssue == null) lastAuthIssue = htmlRes
                is InstagramApiResult.RateLimited -> if (lastRateLimitIssue == null) lastRateLimitIssue = htmlRes
                is InstagramApiResult.Error -> Unit
                is InstagramApiResult.Success -> {
                    val html = htmlRes.data
                    val discoveredIds = mergeCachedDocIds(
                        activeSession.dsUserId,
                        InstagramWebParser.extractDocIdsFromText(html)
                    )
                    val parsed = InstagramWebParser.parseProfileFromHtml(
                        html = html,
                        targetUsername = lookupName,
                        viewerUserId = activeSession.dsUserId
                    )
                    if (parsed != null) {
                        var resolvedUser = parsed.user
                        // Enrich missing bio/counts via GraphQL PolarisProfilePageContentQuery if available
                        if (!resolvedUser.countsKnown && resolvedUser.id.isNotBlank()) {
                            val pageDocIds = if (discoveredIds.hasProfilePage) discoveredIds else {
                                discoverDocIdsFromHtmlAndBundles(html, activeSession, needProfilePage = true)
                            }
                            if (pageDocIds.hasProfilePage) {
                                val vars = JSONObject().apply {
                                    put("id", resolvedUser.id)
                                    put("render_surface", "PROFILE")
                                }.toString()
                                val gqlProfileRes = executeGraphQlPost(
                                    activeSession,
                                    pageDocIds.profilePage,
                                    "PolarisProfilePageContentQuery",
                                    vars,
                                    referer = profileReferer
                                )
                                if (gqlProfileRes is InstagramApiResult.Success) {
                                    val userNode = gqlProfileRes.data.optJSONObject("data")?.optJSONObject("user")
                                    if (userNode != null) {
                                        val enriched = InstagramWebParser.parseUser(userNode)
                                        if (enriched.id.isNotBlank() || enriched.username.isNotBlank()) {
                                            resolvedUser = enriched.copy(
                                                id = enriched.id.ifBlank { resolvedUser.id },
                                                username = enriched.username.ifBlank { resolvedUser.username },
                                                profilePicUrl = enriched.profilePicUrl.ifBlank { resolvedUser.profilePicUrl }
                                            )
                                        }
                                    }
                                } else if (gqlProfileRes is InstagramApiResult.Error) {
                                    invalidateDocIdIfQueryError(activeSession.dsUserId, gqlProfileRes.message, isProfilePage = true)
                                }
                            }
                        }

                        if (parsed.posts.isEmpty() && canViewPosts(resolvedUser)) {
                            return InstagramApiResult.Success(buildPayloadFromUser(resolvedUser, profileHtml = html))
                        }
                        val taggedCursor = parsed.nextMaxId?.takeIf { it.isNotBlank() && it != "null" }?.let {
                            if (it.startsWith(GQL_CURSOR_PREFIX)) it else "$GQL_CURSOR_PREFIX$it"
                        }
                        return InstagramApiResult.Success(
                            parsed.copy(
                                user = resolvedUser,
                                nextMaxId = taggedCursor,
                                moreAvailable = parsed.moreAvailable && taggedCursor != null
                            )
                        )
                    }
                }
            }

            // 5) Definitive fallback: authenticated Chromium WebView bridge
            tryBridgeProfile(lookupName)?.let { return it }
        }

        return lastRateLimitIssue ?: lastError ?: lastAuthIssue ?: InstagramApiResult.Error("Account @$cleanUsername could not be loaded.")
    }

    suspend fun fetchUserPosts(
        session: InstagramSession,
        userId: String,
        maxId: String? = null,
        refererUsername: String = "",
        fallbackOwner: InstagramUser? = null,
        profileHtmlHint: String = "",
        existingIds: Set<String> = emptySet()
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val appCtx = InstagramSessionStore.getAppContext()
        val cleanRefererUser = refererUsername.trim().removePrefix("@").lowercase(Locale.US)
        val referer = if (cleanRefererUser.isNotBlank()) "$BASE_URL/$cleanRefererUser/" else "$BASE_URL/"

        // Route WebView-bridge cursors directly to the warm profile WebView paginator
        if (maxId?.startsWith(WB_CURSOR_PREFIX) == true) {
            if (appCtx == null || cleanRefererUser.isBlank()) {
                return InstagramApiResult.Error("Could not load more posts for this profile.")
            }
            val rawCursor = maxId.removePrefix(WB_CURSOR_PREFIX).takeIf { it.isNotBlank() && it != "null" }
            val bridgeRes = InstagramWebBridge.loadMoreProfilePosts(
                context = appCtx,
                session = activeSession,
                username = cleanRefererUser,
                fallbackOwner = fallbackOwner,
                cursor = rawCursor,
                existingIds = existingIds
            )
            if (bridgeRes.authRequired) {
                return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
            }
            if (bridgeRes.challengeUrl.isNotBlank()) {
                return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
            }
            val (nextTag, more) = tagBridgeCursor(bridgeRes.nextMaxId, bridgeRes.moreAvailable)
            return InstagramApiResult.Success(
                InstagramPagedResult(
                    items = bridgeRes.posts,
                    nextMaxId = nextTag,
                    moreAvailable = more
                )
            )
        }

        fun parseUserPostsResponse(json: JSONObject): InstagramPagedResult<InstagramPost> {
            val posts = mutableListOf<InstagramPost>()
            val items = json.optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val obj = items.optJSONObject(i) ?: continue
                    InstagramWebParser.parsePost(obj, fallbackOwner)?.let(posts::add)
                }
            }
            val nextMaxId = json.takeIf { !it.isNull("next_max_id") }
                ?.optString("next_max_id")
                ?.takeIf { it.isNotBlank() && it != "null" }
            val moreAvailable = json.optBoolean("more_available", nextMaxId != null)
            return InstagramPagedResult(
                items = posts.distinctBy { it.id },
                nextMaxId = nextMaxId,
                moreAvailable = moreAvailable && nextMaxId != null
            )
        }

        val isGqlCursor = maxId?.startsWith(GQL_CURSOR_PREFIX) == true
        val rawCursor = if (isGqlCursor) maxId?.removePrefix(GQL_CURSOR_PREFIX) else maxId

        // 1) GraphQL PolarisProfilePostsQuery (works for BOTH initial load and GraphQL pagination!)
        if (cleanRefererUser.isNotBlank() && (rawCursor.isNullOrBlank() || isGqlCursor)) {
            var docIds = getCachedDocIds(activeSession.dsUserId)
            if (!docIds.hasProfilePosts) {
                val htmlForScan = profileHtmlHint.ifBlank {
                    (fetchHtmlWithSession(referer, activeSession) as? InstagramApiResult.Success)?.data.orEmpty()
                }
                if (htmlForScan.isNotBlank()) {
                    docIds = discoverDocIdsFromHtmlAndBundles(
                        html = htmlForScan,
                        session = activeSession,
                        needProfilePosts = true
                    )
                }
            }
            if (docIds.hasProfilePosts) {
                val vars = JSONObject().apply {
                    put("after", rawCursor ?: JSONObject.NULL)
                    put("before", JSONObject.NULL)
                    put("first", 12)
                    put("last", JSONObject.NULL)
                    put("username", cleanRefererUser)
                    put(
                        "data",
                        JSONObject().apply {
                            put("count", 12)
                            put("include_reel_media_seen_timestamp", true)
                            put("include_relationship_info", true)
                            put("latest_besties_reel_media", true)
                            put("latest_reel_media", true)
                        }
                    )
                    put("__relay_internal__pv__PolarisIsLoggedInrelayprovider", true)
                    put("__relay_internal__pv__PolarisFeedShareMenurelayprovider", false)
                }.toString()
                val gqlRes = executeGraphQlPost(
                    activeSession,
                    docIds.profilePosts,
                    "PolarisProfilePostsQuery",
                    vars,
                    referer = referer
                )
                when (gqlRes) {
                    is InstagramApiResult.ChallengeRequired,
                    is InstagramApiResult.RateLimited -> return gqlRes
                    is InstagramApiResult.Success -> {
                        val page = InstagramWebParser.extractFeedPageFromJson(gqlRes.data, fallbackOwner)
                        if (page.items.isNotEmpty() ||
                            (InstagramWebParser.hasRecognizedFeedContainer(gqlRes.data) && !page.moreAvailable)
                        ) {
                            return InstagramApiResult.Success(tagGraphQlCursor(page))
                        }
                    }
                    is InstagramApiResult.Error -> {
                        invalidateDocIdIfQueryError(activeSession.dsUserId, gqlRes.message, isProfilePosts = true)
                    }
                    is InstagramApiResult.AuthRequired -> Unit
                }
            }
        }

        // 2) REST username-based endpoint (safe even if numeric userId was fallback-extracted)
        var lastErrorRes: InstagramApiResult<InstagramPagedResult<InstagramPost>>? = null
        if (cleanRefererUser.isNotBlank()) {
            val unameUrl = buildString {
                append("$BASE_URL/api/v1/feed/user/${URLEncoder.encode(cleanRefererUser, "UTF-8")}/username/?count=")
                append(if (isGqlCursor) 30 else 18)
                if (!isGqlCursor && !rawCursor.isNullOrBlank()) {
                    append("&max_id=")
                    append(URLEncoder.encode(rawCursor, "UTF-8"))
                }
            }
            val unameRes = executeJsonGet(unameUrl, activeSession, referer = referer)
            when (unameRes) {
                is InstagramApiResult.ChallengeRequired,
                is InstagramApiResult.RateLimited -> return unameRes
                is InstagramApiResult.Success -> {
                    val parsed = parseUserPostsResponse(unameRes.data)
                    if (parsed.items.isNotEmpty()) return InstagramApiResult.Success(parsed)
                    lastErrorRes = InstagramApiResult.Success(parsed)
                }
                is InstagramApiResult.AuthRequired -> lastErrorRes = unameRes
                is InstagramApiResult.Error -> lastErrorRes = unameRes
            }
        }

        // 3) REST user-id endpoint
        if (userId.isNotBlank()) {
            val url = buildString {
                append("$BASE_URL/api/v1/feed/user/${URLEncoder.encode(userId, "UTF-8")}/?count=")
                append(if (isGqlCursor) 30 else 18)
                if (!isGqlCursor && !rawCursor.isNullOrBlank()) {
                    append("&max_id=")
                    append(URLEncoder.encode(rawCursor, "UTF-8"))
                }
            }
            val res = executeJsonGet(url, activeSession, referer = referer)
            when (res) {
                is InstagramApiResult.ChallengeRequired,
                is InstagramApiResult.RateLimited -> return res
                is InstagramApiResult.Success -> return InstagramApiResult.Success(parseUserPostsResponse(res.data))
                is InstagramApiResult.AuthRequired -> return res
                is InstagramApiResult.Error -> {
                    if (lastErrorRes !is InstagramApiResult.Success) {
                        lastErrorRes = res
                    }
                }
            }
        }

        // 4) Definitive fallback: authenticated Chromium WebView bridge
        if (appCtx != null && cleanRefererUser.isNotBlank()) {
            val bridgeRes = if (rawCursor.isNullOrBlank()) {
                InstagramWebBridge.fetchProfileWithPosts(
                    context = appCtx,
                    session = activeSession,
                    username = cleanRefererUser
                )
            } else {
                InstagramWebBridge.loadMoreProfilePosts(
                    context = appCtx,
                    session = activeSession,
                    username = cleanRefererUser,
                    fallbackOwner = fallbackOwner,
                    cursor = rawCursor,
                    existingIds = existingIds
                )
            }
            if (bridgeRes.authRequired) {
                return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
            }
            if (bridgeRes.challengeUrl.isNotBlank()) {
                return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
            }
            if (bridgeRes.posts.isNotEmpty()) {
                val (nextTag, more) = tagBridgeCursor(bridgeRes.nextMaxId, bridgeRes.moreAvailable)
                return InstagramApiResult.Success(
                    InstagramPagedResult(
                        items = bridgeRes.posts,
                        nextMaxId = nextTag,
                        moreAvailable = more
                    )
                )
            }
        }

        return lastErrorRes ?: InstagramApiResult.Error("Could not load posts for this profile.")
    }

    suspend fun fetchUserReels(
        session: InstagramSession,
        userId: String,
        maxId: String? = null,
        refererUsername: String = "",
        fallbackOwner: InstagramUser? = null
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val cleanRefererUser = refererUsername.trim().removePrefix("@").lowercase(Locale.US)
        val referer = if (cleanRefererUser.isNotBlank()) "$BASE_URL/$cleanRefererUser/reels/" else "$BASE_URL/"
        val formBodyStr = buildString {
            append("target_user_id=").append(URLEncoder.encode(userId, "UTF-8"))
            append("&page_size=12")
            append("&include_feed_video=true")
            if (!maxId.isNullOrBlank()) {
                append("&max_id=").append(URLEncoder.encode(maxId, "UTF-8"))
            }
        }
        val body = formBodyStr.toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val res = executeJsonPost("$BASE_URL/api/v1/clips/user/", activeSession, referer = referer, body = body)
        when (res) {
            is InstagramApiResult.Success -> {
                val posts = mutableListOf<InstagramPost>()
                val items = res.data.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val entry = items.optJSONObject(i) ?: continue
                        val media = entry.optJSONObject("media") ?: entry
                        InstagramWebParser.parsePost(media, fallbackOwner)?.let { p ->
                            posts.add(if (p.productType.isBlank()) p.copy(productType = "clips") else p)
                        }
                    }
                }
                val pagingInfo = res.data.optJSONObject("paging_info")
                val nextMaxId = pagingInfo?.takeIf { !it.isNull("max_id") }
                    ?.optString("max_id")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: res.data.takeIf { !it.isNull("next_max_id") }
                        ?.optString("next_max_id")
                        ?.takeIf { it.isNotBlank() && it != "null" }
                val moreAvailable = pagingInfo?.optBoolean("more_available", nextMaxId != null)
                    ?: res.data.optBoolean("more_available", nextMaxId != null)
                return InstagramApiResult.Success(
                    InstagramPagedResult(
                        items = posts.distinctBy { it.id },
                        nextMaxId = nextMaxId,
                        moreAvailable = moreAvailable && nextMaxId != null
                    )
                )
            }
            is InstagramApiResult.AuthRequired -> return res
            is InstagramApiResult.ChallengeRequired -> return res
            is InstagramApiResult.RateLimited -> return res
            is InstagramApiResult.Error -> Unit
        }
        // Fallback: WebView bridge navigates to /<username>/reels/ and captures live clips JSON
        val appCtx = InstagramSessionStore.getAppContext()
        if (appCtx != null && cleanRefererUser.isNotBlank() && maxId.isNullOrBlank()) {
            val brReels = InstagramWebBridge.fetchProfileReels(appCtx, activeSession, cleanRefererUser, fallbackOwner)
            if (brReels != null && brReels.items.isNotEmpty()) {
                return InstagramApiResult.Success(brReels)
            }
        }
        return res as InstagramApiResult.Error
    }

    suspend fun toggleSavePost(
        session: InstagramSession,
        mediaId: String,
        shouldSave: Boolean,
        postCode: String = ""
    ): InstagramApiResult<Boolean> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val numericId = mediaId.substringBefore('_').trim()
        if (numericId.isBlank()) return InstagramApiResult.Error("Invalid post ID.")
        val activeSession = ensureWebSessionReady(session)
        val action = if (shouldSave) "save" else "unsave"
        val cleanCode = postCode.trim()
        val referer = if (cleanCode.isNotBlank()) "$BASE_URL/p/$cleanCode/" else "$BASE_URL/"
        val candidateUrls = listOf(
            "$BASE_URL/api/v1/web/save/$numericId/$action/",
            "$BASE_URL/api/v1/media/$numericId/$action/"
        )
        var lastError: InstagramApiResult<JSONObject>? = null
        for (url in candidateUrls) {
            val rawRes = executeJsonPost(url, activeSession, referer = referer, highPriority = true)
            val effectiveRes = if (rawRes is InstagramApiResult.Error) {
                bridgePostJson(url, activeSession) ?: rawRes
            } else {
                rawRes
            }
            when (effectiveRes) {
                is InstagramApiResult.Success -> {
                    val ok = effectiveRes.data.optString("status").equals("ok", ignoreCase = true)
                    if (ok) return InstagramApiResult.Success(shouldSave)
                    lastError = effectiveRes
                }
                is InstagramApiResult.AuthRequired,
                is InstagramApiResult.ChallengeRequired,
                is InstagramApiResult.RateLimited -> {
                    return effectiveRes
                }
                is InstagramApiResult.Error -> {
                    lastError = effectiveRes
                }
            }
        }
        return when (val err = lastError) {
            is InstagramApiResult.Error -> err
            else -> InstagramApiResult.Error("Could not update bookmark on Instagram.")
        }
    }

    enum class ProfileInputValidation { VALID, EMPTY, MEDIA_URL, INVALID_CHARS }

    fun validateProfileInput(input: String): Pair<String, ProfileInputValidation> {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return "" to ProfileInputValidation.EMPTY
        if (trimmed.contains("instagram.com", ignoreCase = true) || trimmed.contains("instagr.am", ignoreCase = true)) {
            val afterDomain = trimmed
                .substringAfter("instagram.com/", "")
                .ifBlank { trimmed.substringAfter("instagr.am/", "") }
            val segment = afterDomain.substringBefore('?').substringBefore('#').trim('/').substringBefore('/')
            if (segment.lowercase(Locale.US) in setOf("p", "reel", "reels", "stories", "explore", "accounts", "tv", "direct")) {
                return "" to ProfileInputValidation.MEDIA_URL
            }
            val cleaned = segment.removePrefix("@").trim()
            if (cleaned.isBlank()) return "" to ProfileInputValidation.EMPTY
            return if (USERNAME_REGEX.matches(cleaned)) {
                cleaned to ProfileInputValidation.VALID
            } else {
                "" to ProfileInputValidation.INVALID_CHARS
            }
        }
        val candidate = trimmed
            .removePrefix("@")
            .substringBefore(' ')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore('/')
            .trim()
        if (candidate.isBlank()) return "" to ProfileInputValidation.EMPTY
        return if (USERNAME_REGEX.matches(candidate)) {
            candidate to ProfileInputValidation.VALID
        } else {
            "" to ProfileInputValidation.INVALID_CHARS
        }
    }

    private val USERNAME_REGEX = Regex("^[A-Za-z0-9._]{1,30}$")

    fun extractUsernameFromUrlOrHandle(input: String): String {
        val (username, status) = validateProfileInput(input)
        return if (status == ProfileInputValidation.VALID) username else ""
    }

    private fun getFreshBootstrap(dsUserId: String): InstagramHomeBootstrapData? {
        val cached = cachedBootstrap ?: return null
        if (cachedBootstrapUserId != dsUserId) {
            cachedBootstrapUserId = ""
            cachedBootstrap = null
            return null
        }
        if (System.currentTimeMillis() - cached.fetchedAtMs > BOOTSTRAP_CACHE_TTL_MS) return null
        return cached
    }

    private suspend fun ensureWebSessionReady(session: InstagramSession): InstagramSession {
        if (session.csrfToken.isNotBlank() &&
            session.wwwClaim.isNotBlank() &&
            session.ajaxRolloutHash.isNotBlank()
        ) {
            return session
        }

        if (session.csrfToken.isBlank() || session.wwwClaim.isBlank()) {
            executeJsonGet("$BASE_URL/api/v1/accounts/current_user/?edit=true", session)
        }

        val afterCurrent = InstagramSessionStore.session.value
            .takeIf { it.isLoggedIn && it.sessionId == session.sessionId } ?: session

        if (afterCurrent.csrfToken.isNotBlank() &&
            afterCurrent.wwwClaim.isNotBlank() &&
            afterCurrent.ajaxRolloutHash.isNotBlank()
        ) {
            return afterCurrent
        }

        return when (val boot = fetchHomePageBootstrap(afterCurrent, forceRefresh = false)) {
            is BootstrapFetchResult.Ready -> boot.session
            else -> {
                val latest = InstagramSessionStore.session.value
                if (latest.isLoggedIn && latest.sessionId == session.sessionId) latest else afterCurrent
            }
        }
    }

    private suspend fun fetchHomePageBootstrap(
        session: InstagramSession,
        forceRefresh: Boolean
    ): BootstrapFetchResult {
        if (!forceRefresh) {
            val cached = getFreshBootstrap(session.dsUserId)
            if (cached != null) {
                return BootstrapFetchResult.Ready(cached, session)
            }
        }

        return withContext(Dispatchers.IO) {
            bootstrapMutex.withLock {
                if (!forceRefresh) {
                    val cached = getFreshBootstrap(session.dsUserId)
                    if (cached != null) {
                        return@withLock BootstrapFetchResult.Ready(cached, session)
                    }
                }
                throttleIfNeeded()
                runCatching {
                    val req = buildDocumentRequest("$BASE_URL/", session).get().build()
                    NetworkClient.mediaHttpClient.newCall(req).execute().use { response ->
                        val finalUrl = response.request.url.toString()
                        val setCookies = response.headers("Set-Cookie")
                        val claimHeader = response.header("x-ig-set-www-claim")
                        val html = response.body?.string().orEmpty()

                        if (finalUrl.contains("/accounts/login", ignoreCase = true)) {
                            return@use BootstrapFetchResult.AuthRequired("Session expired. Please sign in again.")
                        }
                        if (finalUrl.contains("/challenge", ignoreCase = true) ||
                            finalUrl.contains("/checkpoint", ignoreCase = true)
                        ) {
                            return@use BootstrapFetchResult.ChallengeRequired(finalUrl)
                        }
                        if (response.code == 429) {
                            return@use BootstrapFetchResult.RateLimited("Instagram rate limit reached. Please wait a moment before retrying.")
                        }
                        if (response.code !in 200..299) {
                            return@use BootstrapFetchResult.Error("Instagram web request failed (HTTP ${response.code}).")
                        }

                        val parsed = InstagramWebParser.parseHtmlBootstrap(html)
                        cachedBootstrapUserId = session.dsUserId
                        cachedBootstrap = parsed
                        mergeCachedDocIds(
                            session.dsUserId,
                            InstagramDiscoveredDocIds(
                                feedTimeline = parsed.feedTimelineDocId,
                                feedPagination = parsed.feedPaginationDocId,
                                storiesTray = parsed.storiesTrayDocId,
                                storiesMedia = parsed.storiesMediaDocId,
                                profilePage = parsed.profilePageDocId,
                                profilePosts = parsed.profilePostsDocId
                            )
                        )

                        InstagramSessionStore.mergeResponseMetadata(
                            setCookieHeaders = setCookies,
                            wwwClaimHeader = claimHeader ?: parsed.wwwClaim,
                            ajaxRolloutHash = parsed.ajaxRolloutHash,
                            fbDtsg = parsed.fbDtsg,
                            lsdToken = parsed.lsdToken,
                            expectedSessionId = session.sessionId,
                            expectedDsUserId = session.dsUserId
                        )
                        val updatedSession = InstagramSessionStore.session.value
                            .takeIf { it.isLoggedIn && it.sessionId == session.sessionId }
                            ?: InstagramSessionStore.applyMetadataToSession(
                                base = session,
                                setCookieHeaders = setCookies,
                                wwwClaimHeader = claimHeader ?: parsed.wwwClaim,
                                ajaxRolloutHash = parsed.ajaxRolloutHash,
                                fbDtsg = parsed.fbDtsg,
                                lsdToken = parsed.lsdToken
                            )

                        BootstrapFetchResult.Ready(parsed, updatedSession)
                    }
                }.getOrElse { e ->
                    BootstrapFetchResult.Error(e.message ?: "Network error while contacting Instagram.")
                }
            }
        }
    }

    private suspend fun fetchHtmlWithSession(
        url: String,
        session: InstagramSession
    ): InstagramApiResult<String> = withContext(Dispatchers.IO) {
        requestMutex.withLock {
            throttleIfNeeded()
            runCatching {
                val req = buildDocumentRequest(url, session).get().build()
                NetworkClient.mediaHttpClient.newCall(req).execute().use { response ->
                    val finalUrl = response.request.url.toString()
                    InstagramSessionStore.mergeResponseMetadata(
                        setCookieHeaders = response.headers("Set-Cookie"),
                        wwwClaimHeader = response.header("x-ig-set-www-claim"),
                        expectedSessionId = session.sessionId,
                        expectedDsUserId = session.dsUserId
                    )
                    if (finalUrl.contains("/accounts/login", ignoreCase = true)) {
                        return@use InstagramApiResult.AuthRequired()
                    }
                    if (finalUrl.contains("/challenge", ignoreCase = true) ||
                        finalUrl.contains("/checkpoint", ignoreCase = true)
                    ) {
                        return@use InstagramApiResult.ChallengeRequired(challengeUrl = finalUrl)
                    }
                    if (response.code == 429) return@use InstagramApiResult.RateLimited()
                    if (response.code !in 200..299) {
                        return@use InstagramApiResult.Error("HTTP ${response.code}")
                    }
                    InstagramApiResult.Success(response.body?.string().orEmpty())
                }
            }.getOrElse { e ->
                InstagramApiResult.Error(e.message ?: "Network error.")
            }
        }
    }

    private suspend fun executeGraphQlPost(
        session: InstagramSession,
        docId: String,
        friendlyName: String,
        variablesJson: String,
        referer: String = "$BASE_URL/"
    ): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
        val formStr = buildString {
            append("__a=1&__req=1")
            append("&__user=").append(URLEncoder.encode(session.dsUserId.ifBlank { "0" }, "UTF-8"))
            if (session.dsUserId.isNotBlank()) {
                append("&av=").append(URLEncoder.encode(session.dsUserId, "UTF-8"))
            }
            if (session.fbDtsg.isNotBlank()) {
                append("&fb_dtsg=").append(URLEncoder.encode(session.fbDtsg, "UTF-8"))
            }
            if (session.lsdToken.isNotBlank()) {
                append("&lsd=").append(URLEncoder.encode(session.lsdToken, "UTF-8"))
            }
            append("&fb_api_caller_class=RelayModern")
            append("&fb_api_req_friendly_name=").append(URLEncoder.encode(friendlyName, "UTF-8"))
            append("&variables=").append(URLEncoder.encode(variablesJson, "UTF-8"))
            append("&server_timestamps=true")
            append("&doc_id=").append(URLEncoder.encode(docId, "UTF-8"))
        }
        val body = formStr.toRequestBody("application/x-www-form-urlencoded".toMediaType())

        suspend fun postTo(endpoint: String): InstagramApiResult<JSONObject> = requestMutex.withLock {
            throttleIfNeeded()
            runCatching {
                val request = buildAuthenticatedRequest(
                    url = endpoint,
                    session = session,
                    referer = referer,
                    isPost = true,
                    friendlyName = friendlyName
                ).post(body).build()
                NetworkClient.mediaHttpClient.newCall(request).execute().use { response ->
                    InstagramSessionStore.mergeResponseMetadata(
                        setCookieHeaders = response.headers("Set-Cookie"),
                        wwwClaimHeader = response.header("x-ig-set-www-claim"),
                        expectedSessionId = session.sessionId,
                        expectedDsUserId = session.dsUserId
                    )
                    val parsed = parseHttpResponse(
                        response.code,
                        response.body?.string().orEmpty(),
                        response.request.url.toString()
                    )
                    if (parsed is InstagramApiResult.Success) {
                        val hasData = parsed.data.optJSONObject("data") != null
                        val errorsArr = parsed.data.optJSONArray("errors")
                        if (!hasData && errorsArr != null && errorsArr.length() > 0) {
                            val errMsg = errorsArr.optJSONObject(0)?.optString("message").orEmpty()
                                .ifBlank { "Instagram GraphQL query failed." }
                            return@use InstagramApiResult.Error(errMsg)
                        }
                    }
                    parsed
                }
            }.getOrElse { e ->
                InstagramApiResult.Error(e.message ?: "Network error while contacting Instagram.")
            }
        }

        val primary = postTo("$BASE_URL/graphql/query")
        if (primary is InstagramApiResult.Success ||
            primary is InstagramApiResult.AuthRequired ||
            primary is InstagramApiResult.ChallengeRequired ||
            primary is InstagramApiResult.RateLimited
        ) {
            return@withContext primary
        }
        val secondary = postTo("$BASE_URL/api/graphql")
        if (secondary is InstagramApiResult.Error) primary else secondary
    }

    private suspend fun executeJsonGet(
        url: String,
        session: InstagramSession,
        referer: String = "$BASE_URL/",
        highPriority: Boolean = false
    ): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
        val mutex = if (highPriority) highPriorityMutex else requestMutex
        mutex.withLock {
            if (highPriority) throttleHighPriorityIfNeeded() else throttleIfNeeded()
            runCatching {
                val request = buildAuthenticatedRequest(url, session, referer, isPost = false).get().build()
                NetworkClient.mediaHttpClient.newCall(request).execute().use { response ->
                    InstagramSessionStore.mergeResponseMetadata(
                        setCookieHeaders = response.headers("Set-Cookie"),
                        wwwClaimHeader = response.header("x-ig-set-www-claim"),
                        expectedSessionId = session.sessionId,
                        expectedDsUserId = session.dsUserId
                    )
                    parseHttpResponse(response.code, response.body?.string().orEmpty(), response.request.url.toString())
                }
            }.getOrElse { e ->
                InstagramApiResult.Error(e.message ?: "Network error while contacting Instagram.")
            }
        }
    }

    private suspend fun executeJsonPost(
        url: String,
        session: InstagramSession,
        referer: String = "$BASE_URL/",
        body: okhttp3.RequestBody = emptyFormBody,
        highPriority: Boolean = false
    ): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
        val mutex = if (highPriority) highPriorityMutex else requestMutex
        mutex.withLock {
            if (highPriority) throttleHighPriorityIfNeeded() else throttleIfNeeded()
            runCatching {
                val request = buildAuthenticatedRequest(url, session, referer, isPost = true)
                    .post(body)
                    .build()
                NetworkClient.mediaHttpClient.newCall(request).execute().use { response ->
                    InstagramSessionStore.mergeResponseMetadata(
                        setCookieHeaders = response.headers("Set-Cookie"),
                        wwwClaimHeader = response.header("x-ig-set-www-claim"),
                        expectedSessionId = session.sessionId,
                        expectedDsUserId = session.dsUserId
                    )
                    parseHttpResponse(response.code, response.body?.string().orEmpty(), response.request.url.toString())
                }
            }.getOrElse { e ->
                InstagramApiResult.Error(e.message ?: "Network error while contacting Instagram.")
            }
        }
    }

    private suspend fun throttleIfNeeded() {
        val elapsed = System.currentTimeMillis() - lastRequestAtMs
        if (lastRequestAtMs > 0L && elapsed in 0 until MIN_REQUEST_INTERVAL_MS) {
            delay(MIN_REQUEST_INTERVAL_MS - elapsed)
        }
        lastRequestAtMs = System.currentTimeMillis()
    }

    private suspend fun throttleHighPriorityIfNeeded() {
        val elapsed = System.currentTimeMillis() - lastHighPriorityAtMs
        if (lastHighPriorityAtMs > 0L && elapsed in 0 until 120L) {
            delay(120L - elapsed)
        }
        lastHighPriorityAtMs = System.currentTimeMillis()
    }

    private fun buildAcceptLanguage(): String {
        val locale = Locale.getDefault()
        val lang = locale.language.ifBlank { "en" }
        val tag = locale.toLanguageTag().ifBlank { "en-US" }
        return if (lang.equals("en", ignoreCase = true)) {
            "$tag,en;q=0.9"
        } else {
            "$tag,$lang;q=0.9,en-US;q=0.8,en;q=0.7"
        }
    }

    private fun resolveClientHints(effectiveUa: String): Triple<String, String, String> {
        val chromeMajor = Regex("""Chrome/(\d+)""").find(effectiveUa)?.groupValues?.getOrNull(1) ?: "131"
        val isAndroid = effectiveUa.contains("Android", ignoreCase = true)
        val platform = when {
            isAndroid -> "\"Android\""
            effectiveUa.contains("Mac OS X", ignoreCase = true) -> "\"macOS\""
            effectiveUa.contains("Linux", ignoreCase = true) -> "\"Linux\""
            else -> "\"Windows\""
        }
        val secChUa = "\"Chromium\";v=\"$chromeMajor\", \"Not;A=Brand\";v=\"24\", \"Google Chrome\";v=\"$chromeMajor\""
        val mobile = if (isAndroid) "?1" else "?0"
        return Triple(secChUa, mobile, platform)
    }

    private fun buildDocumentRequest(
        url: String,
        session: InstagramSession
    ): Request.Builder {
        val effectiveUa = session.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }
        val (secChUa, mobile, platform) = resolveClientHints(effectiveUa)
        val fetchSite = if (session.csrfToken.isNotBlank() && session.wwwClaim.isNotBlank()) "same-origin" else "none"
        return Request.Builder()
            .url(url)
            .header("User-Agent", effectiveUa)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,image/apng,*/*;q=0.8")
            .header("Accept-Language", buildAcceptLanguage())
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", fetchSite)
            .header("Sec-Fetch-User", "?1")
            .header("Upgrade-Insecure-Requests", "1")
            .header("Sec-Ch-Ua", secChUa)
            .header("Sec-Ch-Ua-Mobile", mobile)
            .header("Sec-Ch-Ua-Platform", platform)
            .header("Cookie", session.buildCookieHeader())
    }

    private fun buildAuthenticatedRequest(
        url: String,
        session: InstagramSession,
        referer: String,
        isPost: Boolean,
        friendlyName: String = ""
    ): Request.Builder {
        val effectiveUa = session.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }
        val (secChUa, mobile, platform) = resolveClientHints(effectiveUa)
        return Request.Builder()
            .url(url)
            .header("User-Agent", effectiveUa)
            .header("Accept", "*/*")
            .header("Accept-Language", buildAcceptLanguage())
            .header("X-IG-App-ID", IG_WEB_APP_ID)
            .header("X-ASBD-ID", IG_ASBD_ID)
            .header("X-IG-WWW-Claim", session.wwwClaim.ifBlank { "0" })
            .header("X-Instagram-AJAX", session.ajaxRolloutHash.ifBlank { "1" })
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", referer)
            .header("Sec-Fetch-Site", "same-origin")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Ch-Ua", secChUa)
            .header("Sec-Ch-Ua-Mobile", mobile)
            .header("Sec-Ch-Ua-Platform", platform)
            .header("Cookie", session.buildCookieHeader())
            .apply {
                if (session.igDid.isNotBlank()) {
                    header("X-Web-Device-Id", session.igDid)
                }
                if (session.lsdToken.isNotBlank()) {
                    header("X-FB-LSD", session.lsdToken)
                }
                if (friendlyName.isNotBlank()) {
                    header("X-FB-Friendly-Name", friendlyName)
                }
                if (isPost) {
                    header("Origin", BASE_URL)
                }
                if (session.csrfToken.isNotBlank()) {
                    header("X-CSRFToken", session.csrfToken)
                }
            }
    }

    private fun parseHttpResponse(
        statusCode: Int,
        body: String,
        finalUrl: String
    ): InstagramApiResult<JSONObject> {
        if (finalUrl.contains("/accounts/login", ignoreCase = true)) {
            return InstagramApiResult.AuthRequired()
        }
        if (finalUrl.contains("/challenge", ignoreCase = true) || finalUrl.contains("/checkpoint", ignoreCase = true)) {
            return InstagramApiResult.ChallengeRequired(challengeUrl = finalUrl)
        }
        if (statusCode == 429) {
            return InstagramApiResult.RateLimited()
        }
        var normalized = body.trim()
        if (normalized.startsWith("for (;;);")) {
            normalized = normalized.removePrefix("for (;;);").trim()
        }
        if (normalized.isEmpty() || !normalized.startsWith("{")) {
            return when (statusCode) {
                401, 403 -> InstagramApiResult.AuthRequired()
                404 -> InstagramApiResult.Error("Content not found on Instagram.")
                else -> InstagramApiResult.Error("Unexpected response from Instagram (HTTP $statusCode).")
            }
        }
        val json = runCatching { JSONObject(normalized) }.getOrNull()
            ?: parseNdjsonResponse(normalized)
            ?: return InstagramApiResult.Error("Could not parse Instagram response.")
        val message = json.optString("message").lowercase(Locale.US)
        if (message.contains("challenge_required") || message.contains("checkpoint_required") || json.optBoolean("checkpoint", false)) {
            val rawChallengeUrl = json.optString("checkpoint_url")
                .ifBlank { json.optJSONObject("challenge")?.optString("url").orEmpty() }
            val resolvedUrl = when {
                rawChallengeUrl.startsWith("http://") || rawChallengeUrl.startsWith("https://") -> rawChallengeUrl
                rawChallengeUrl.startsWith("/") -> "$BASE_URL$rawChallengeUrl"
                else -> ""
            }
            return InstagramApiResult.ChallengeRequired(challengeUrl = resolvedUrl)
        }
        if (message.contains("login_required") || json.optBoolean("require_login", false)) {
            return InstagramApiResult.AuthRequired()
        }
        if (message.contains("please wait a few minutes") || message.contains("rate limit")) {
            return InstagramApiResult.RateLimited()
        }
        if (statusCode == 401 || statusCode == 403) {
            return InstagramApiResult.AuthRequired(
                json.optString("message").ifBlank { "Session expired. Please sign in again." }
            )
        }
        if (statusCode !in 200..299) {
            return InstagramApiResult.Error(
                json.optString("message").ifBlank { "Instagram request failed (HTTP $statusCode)." }
            )
        }
        return InstagramApiResult.Success(json)
    }

    private fun parseNdjsonResponse(normalized: String): JSONObject? {
        val objects = mutableListOf<JSONObject>()
        normalized.lineSequence().forEach { line ->
            val t = line.trim().removePrefix("for (;;);").trim()
            if (t.startsWith("{")) {
                runCatching { JSONObject(t) }.getOrNull()?.let(objects::add)
            }
        }
        if (objects.isEmpty()) return null
        if (objects.size == 1) return objects[0]
        // Merge streamed Relay/GraphQL JSON chunks, preferring objects containing data/feed fields
        val merged = JSONObject()
        val mergedData = JSONObject()
        var hasData = false
        for (obj in objects) {
            val dataObj = obj.optJSONObject("data")
            if (dataObj != null) {
                hasData = true
                val keys = dataObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (!mergedData.has(k) || mergedData.isNull(k)) {
                        mergedData.put(k, dataObj.opt(k))
                    }
                }
            }
            val topKeys = obj.keys()
            while (topKeys.hasNext()) {
                val k = topKeys.next()
                if (k == "data") continue
                if (!merged.has(k) || merged.isNull(k)) {
                    merged.put(k, obj.opt(k))
                }
            }
        }
        if (hasData) {
            merged.put("data", mergedData)
        }
        return merged
    }
}
