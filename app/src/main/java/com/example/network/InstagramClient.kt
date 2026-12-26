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
    private const val BOOTSTRAP_CACHE_TTL_MS = 15_000L

    private val requestMutex = Mutex()
    @Volatile
    private var lastRequestAtMs: Long = 0L

    private val fallbackDeviceId: String by lazy { UUID.randomUUID().toString() }
    private val clientSessionId: String by lazy { UUID.randomUUID().toString() }

    @Volatile
    private var cachedBootstrapUserId: String = ""
    @Volatile
    private var cachedBootstrap: InstagramHomeBootstrapData? = null

    private val emptyFormBody = "".toRequestBody("application/x-www-form-urlencoded".toMediaType())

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
        val infoUrl = "$BASE_URL/api/v1/users/${URLEncoder.encode(session.dsUserId, "UTF-8")}/info/"
        return when (val infoRes = executeJsonGet(infoUrl, session)) {
            is InstagramApiResult.Success -> {
                val userObj = infoRes.data.optJSONObject("user")
                    ?: return InstagramApiResult.Error("Could not read account profile.")
                InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
            }
            is InstagramApiResult.AuthRequired -> infoRes
            is InstagramApiResult.ChallengeRequired -> infoRes
            is InstagramApiResult.RateLimited -> infoRes
            is InstagramApiResult.Error -> {
                val fallbackUrl = "$BASE_URL/api/v1/accounts/current_user/?edit=true"
                when (val fb = executeJsonGet(fallbackUrl, session)) {
                    is InstagramApiResult.Success -> {
                        val userObj = fb.data.optJSONObject("user")
                            ?: return InstagramApiResult.Error(infoRes.message)
                        InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
                    }
                    is InstagramApiResult.AuthRequired -> fb
                    is InstagramApiResult.ChallengeRequired -> fb
                    is InstagramApiResult.RateLimited -> fb
                    is InstagramApiResult.Error -> infoRes
                }
            }
        }
    }

    suspend fun fetchTimelineFeed(
        session: InstagramSession,
        maxId: String? = null
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)

        // 1) Primary REST v1 timeline POST with proper JSON array feed_view_info & device params
        val postUrl = "$BASE_URL/api/v1/feed/timeline/"
        val reason = if (maxId.isNullOrBlank()) "cold_start_fetch" else "pagination"
        val deviceId = activeSession.igDid.ifBlank { fallbackDeviceId }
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
            if (!maxId.isNullOrBlank()) {
                append("&max_id=").append(URLEncoder.encode(maxId, "UTF-8"))
            }
        }
        val postBody = formBodyStr.toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val postRes = executeJsonPost(postUrl, activeSession, body = postBody)

        if (postRes is InstagramApiResult.AuthRequired ||
            postRes is InstagramApiResult.ChallengeRequired ||
            postRes is InstagramApiResult.RateLimited
        ) {
            return postRes
        }

        if (postRes is InstagramApiResult.Success) {
            val page = InstagramWebParser.extractFeedPageFromJson(postRes.data)
            if (page.items.isNotEmpty()) {
                return InstagramApiResult.Success(page)
            }
        }

        // 2) Web SSR Relay + GraphQL fallback (never call invalid GET /api/v1/feed/timeline/)
        val bootstrapResult = fetchHomePageBootstrap(
            activeSession,
            forceRefresh = !maxId.isNullOrBlank() || getFreshBootstrap(activeSession.dsUserId) == null
        )
        when (bootstrapResult) {
            is BootstrapFetchResult.AuthRequired -> return InstagramApiResult.AuthRequired(bootstrapResult.message)
            is BootstrapFetchResult.ChallengeRequired -> return InstagramApiResult.ChallengeRequired(challengeUrl = bootstrapResult.challengeUrl)
            is BootstrapFetchResult.RateLimited -> return InstagramApiResult.RateLimited(bootstrapResult.message)
            is BootstrapFetchResult.Ready -> {
                val bootData = bootstrapResult.data
                val updatedSession = bootstrapResult.session
                if (maxId.isNullOrBlank() && bootData.ssrFeedPage != null && bootData.ssrFeedPage.items.isNotEmpty()) {
                    return InstagramApiResult.Success(bootData.ssrFeedPage)
                }
                val docId = if (maxId.isNullOrBlank()) {
                    bootData.feedTimelineDocId
                } else {
                    bootData.feedPaginationDocId.ifBlank { bootData.feedTimelineDocId }
                }
                if (docId.isNotBlank()) {
                    val friendlyName = if (maxId.isNullOrBlank()) {
                        "PolarisFeedTimelineRootV2Query"
                    } else {
                        "PolarisFeedTimelinePaginationQuery"
                    }
                    val variablesJson = JSONObject().apply {
                        put("after", maxId ?: JSONObject.NULL)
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
                    }.toString()
                    val gqlRes = executeGraphQlPost(updatedSession, docId, friendlyName, variablesJson)
                    when (gqlRes) {
                        is InstagramApiResult.AuthRequired,
                        is InstagramApiResult.ChallengeRequired,
                        is InstagramApiResult.RateLimited -> return gqlRes
                        is InstagramApiResult.Success -> {
                            val gqlPage = InstagramWebParser.extractFeedPageFromJson(gqlRes.data)
                            if (gqlPage.items.isNotEmpty() || InstagramWebParser.hasRecognizedFeedContainer(gqlRes.data)) {
                                return InstagramApiResult.Success(gqlPage)
                            }
                        }
                        is InstagramApiResult.Error -> Unit
                    }
                }
                if (maxId.isNullOrBlank() && bootData.ssrFeedPage != null) {
                    return InstagramApiResult.Success(bootData.ssrFeedPage)
                }
            }
            is BootstrapFetchResult.Error -> Unit
        }

        // Only return empty success if server explicitly returned a recognized feed container with 0 items
        if (postRes is InstagramApiResult.Success && InstagramWebParser.hasRecognizedFeedContainer(postRes.data)) {
            return InstagramApiResult.Success(InstagramWebParser.extractFeedPageFromJson(postRes.data))
        }
        return when (postRes) {
            is InstagramApiResult.Error -> postRes
            else -> InstagramApiResult.Error("Could not parse home feed response from Instagram.")
        }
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
        val activeSession = ensureWebSessionReady(session)
        val url = "$BASE_URL/api/v1/media/${URLEncoder.encode(numericId, "UTF-8")}/info/"
        return when (val res = executeJsonGet(url, activeSession)) {
            is InstagramApiResult.Success -> {
                val items = res.data.optJSONArray("items")
                val obj = items?.optJSONObject(0)
                val post = obj?.let(InstagramWebParser::parsePost)
                if (post != null) InstagramApiResult.Success(post)
                else InstagramApiResult.Error("Media details unavailable.")
            }
            is InstagramApiResult.AuthRequired -> res
            is InstagramApiResult.ChallengeRequired -> res
            is InstagramApiResult.RateLimited -> res
            is InstagramApiResult.Error -> res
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
        return when (val res = executeJsonGet(url, activeSession)) {
            is InstagramApiResult.Success -> {
                val posts = mutableListOf<InstagramPost>()
                val arr = res.data.optJSONArray("items")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val entry = arr.optJSONObject(i) ?: continue
                        val media = entry.optJSONObject("media") ?: entry
                        InstagramWebParser.parsePost(media)?.copy(hasSaved = true)?.let(posts::add)
                    }
                }
                val nextMaxId = res.data.takeIf { !it.isNull("next_max_id") }
                    ?.optString("next_max_id")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                val moreAvailable = res.data.optBoolean("more_available", nextMaxId != null)
                InstagramApiResult.Success(
                    InstagramPagedResult(
                        items = posts.distinctBy { it.id },
                        nextMaxId = nextMaxId,
                        moreAvailable = moreAvailable && nextMaxId != null
                    )
                )
            }
            is InstagramApiResult.AuthRequired -> res
            is InstagramApiResult.ChallengeRequired -> res
            is InstagramApiResult.RateLimited -> res
            is InstagramApiResult.Error -> res
        }
    }

    suspend fun fetchUserProfile(
        session: InstagramSession,
        username: String
    ): InstagramApiResult<InstagramProfilePayload> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val cleanUsername = username.trim().removePrefix("@").lowercase(Locale.US)
        if (cleanUsername.isBlank()) {
            return InstagramApiResult.Error("Invalid username.")
        }
        val url = "$BASE_URL/api/v1/users/web_profile_info/?username=${URLEncoder.encode(cleanUsername, "UTF-8")}"
        return when (val res = executeJsonGet(url, session, referer = "$BASE_URL/$cleanUsername/")) {
            is InstagramApiResult.Success -> {
                val userObj = res.data.optJSONObject("data")?.optJSONObject("user")
                    ?: return InstagramApiResult.Error("Account @$cleanUsername was not found.")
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

                if (posts.isEmpty() && user.id.isNotBlank() && !user.isPrivate && user.postCount > 0) {
                    val v1 = fetchUserPosts(session, user.id, null, user.username)
                    if (v1 is InstagramApiResult.Success) {
                        return InstagramApiResult.Success(
                            InstagramProfilePayload(
                                user = user,
                                posts = v1.data.items,
                                nextMaxId = v1.data.nextMaxId,
                                moreAvailable = v1.data.moreAvailable
                            )
                        )
                    }
                }

                InstagramApiResult.Success(
                    InstagramProfilePayload(
                        user = user,
                        posts = posts.distinctBy { it.id },
                        nextMaxId = if (hasNext) endCursor else null,
                        moreAvailable = hasNext && endCursor != null
                    )
                )
            }
            is InstagramApiResult.AuthRequired -> res
            is InstagramApiResult.ChallengeRequired -> res
            is InstagramApiResult.RateLimited -> res
            is InstagramApiResult.Error -> res
        }
    }

    suspend fun fetchUserPosts(
        session: InstagramSession,
        userId: String,
        maxId: String? = null,
        refererUsername: String = ""
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val url = buildString {
            append("$BASE_URL/api/v1/feed/user/${URLEncoder.encode(userId, "UTF-8")}/?count=18")
            if (!maxId.isNullOrBlank()) {
                append("&max_id=")
                append(URLEncoder.encode(maxId, "UTF-8"))
            }
        }
        val referer = if (refererUsername.isNotBlank()) "$BASE_URL/$refererUsername/" else "$BASE_URL/"
        return when (val res = executeJsonGet(url, session, referer = referer)) {
            is InstagramApiResult.Success -> {
                val posts = mutableListOf<InstagramPost>()
                val items = res.data.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val obj = items.optJSONObject(i) ?: continue
                        InstagramWebParser.parsePost(obj)?.let(posts::add)
                    }
                }
                val nextMaxId = res.data.optString("next_max_id").takeIf { it.isNotBlank() && it != "null" }
                val moreAvailable = res.data.optBoolean("more_available", nextMaxId != null)
                InstagramApiResult.Success(
                    InstagramPagedResult(
                        items = posts.distinctBy { it.id },
                        nextMaxId = nextMaxId,
                        moreAvailable = moreAvailable && nextMaxId != null
                    )
                )
            }
            is InstagramApiResult.AuthRequired -> res
            is InstagramApiResult.ChallengeRequired -> res
            is InstagramApiResult.RateLimited -> res
            is InstagramApiResult.Error -> res
        }
    }

    suspend fun toggleSavePost(
        session: InstagramSession,
        mediaId: String,
        shouldSave: Boolean
    ): InstagramApiResult<Boolean> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val numericId = mediaId.substringBefore('_').trim()
        if (numericId.isBlank()) return InstagramApiResult.Error("Invalid post ID.")
        val action = if (shouldSave) "save" else "unsave"
        val url = "$BASE_URL/api/v1/web/save/$numericId/$action/"
        return when (val res = executeJsonPost(url, session)) {
            is InstagramApiResult.Success -> {
                val ok = res.data.optString("status").equals("ok", ignoreCase = true)
                if (ok) InstagramApiResult.Success(shouldSave)
                else InstagramApiResult.Error("Could not update bookmark on Instagram.")
            }
            is InstagramApiResult.AuthRequired -> res
            is InstagramApiResult.ChallengeRequired -> res
            is InstagramApiResult.RateLimited -> res
            is InstagramApiResult.Error -> res
        }
    }

    fun extractUsernameFromUrlOrHandle(input: String): String {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.contains("instagram.com", ignoreCase = true) || trimmed.contains("instagr.am", ignoreCase = true)) {
            val afterDomain = trimmed
                .substringAfter("instagram.com/", "")
                .ifBlank { trimmed.substringAfter("instagr.am/", "") }
            val segment = afterDomain.substringBefore('?').substringBefore('#').trim('/').substringBefore('/')
            if (segment.lowercase(Locale.US) in setOf("p", "reel", "reels", "stories", "explore", "accounts", "tv")) {
                return ""
            }
            return segment.removePrefix("@").trim()
        }
        return trimmed.removePrefix("@").substringBefore(' ').trim()
    }

    private fun getFreshBootstrap(dsUserId: String): InstagramHomeBootstrapData? {
        val cached = cachedBootstrap ?: return null
        if (cachedBootstrapUserId != dsUserId) return null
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
            requestMutex.withLock {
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

                        InstagramSessionStore.mergeResponseMetadata(
                            setCookieHeaders = setCookies,
                            wwwClaimHeader = claimHeader ?: parsed.wwwClaim,
                            ajaxRolloutHash = parsed.ajaxRolloutHash,
                            fbDtsg = parsed.fbDtsg,
                            lsdToken = parsed.lsdToken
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
                        wwwClaimHeader = response.header("x-ig-set-www-claim")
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
        variablesJson: String
    ): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
        val formStr = buildString {
            append("__a=1&__req=1")
            append("&__user=").append(URLEncoder.encode(session.dsUserId.ifBlank { "0" }, "UTF-8"))
            if (session.fbDtsg.isNotBlank()) {
                append("&fb_dtsg=").append(URLEncoder.encode(session.fbDtsg, "UTF-8"))
            }
            if (session.lsdToken.isNotBlank()) {
                append("&lsd=").append(URLEncoder.encode(session.lsdToken, "UTF-8"))
            }
            append("&fb_api_caller_class=RelayModern")
            append("&fb_api_req_friendly_name=").append(URLEncoder.encode(friendlyName, "UTF-8"))
            append("&variables=").append(URLEncoder.encode(variablesJson, "UTF-8"))
            append("&doc_id=").append(URLEncoder.encode(docId, "UTF-8"))
        }
        val body = formStr.toRequestBody("application/x-www-form-urlencoded".toMediaType())
        requestMutex.withLock {
            throttleIfNeeded()
            runCatching {
                val request = buildAuthenticatedRequest(
                    url = "$BASE_URL/graphql/query",
                    session = session,
                    referer = "$BASE_URL/",
                    isPost = true,
                    friendlyName = friendlyName
                ).post(body).build()
                NetworkClient.mediaHttpClient.newCall(request).execute().use { response ->
                    InstagramSessionStore.mergeResponseMetadata(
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

    private suspend fun executeJsonGet(
        url: String,
        session: InstagramSession,
        referer: String = "$BASE_URL/"
    ): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
        requestMutex.withLock {
            throttleIfNeeded()
            runCatching {
                val request = buildAuthenticatedRequest(url, session, referer, isPost = false).get().build()
                NetworkClient.mediaHttpClient.newCall(request).execute().use { response ->
                    InstagramSessionStore.mergeResponseMetadata(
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

    private suspend fun executeJsonPost(
        url: String,
        session: InstagramSession,
        referer: String = "$BASE_URL/",
        body: okhttp3.RequestBody = emptyFormBody
    ): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
        requestMutex.withLock {
            throttleIfNeeded()
            runCatching {
                val request = buildAuthenticatedRequest(url, session, referer, isPost = true)
                    .post(body)
                    .build()
                NetworkClient.mediaHttpClient.newCall(request).execute().use { response ->
                    InstagramSessionStore.mergeResponseMetadata(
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

    private suspend fun throttleIfNeeded() {
        val elapsed = System.currentTimeMillis() - lastRequestAtMs
        if (lastRequestAtMs > 0L && elapsed in 0 until MIN_REQUEST_INTERVAL_MS) {
            delay(MIN_REQUEST_INTERVAL_MS - elapsed)
        }
        lastRequestAtMs = System.currentTimeMillis()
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
        return Request.Builder()
            .url(url)
            .header("User-Agent", effectiveUa)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,image/apng,*/*;q=0.8")
            .header("Accept-Language", buildAcceptLanguage())
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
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
        val trimmed = body.trim()
        if (trimmed.isEmpty() || !trimmed.startsWith("{")) {
            return when (statusCode) {
                401, 403 -> InstagramApiResult.AuthRequired()
                404 -> InstagramApiResult.Error("Content not found on Instagram.")
                else -> InstagramApiResult.Error("Unexpected response from Instagram (HTTP $statusCode).")
            }
        }
        val json = runCatching { JSONObject(trimmed) }.getOrNull()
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
}
