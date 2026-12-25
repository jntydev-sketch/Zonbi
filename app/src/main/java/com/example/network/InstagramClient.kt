package com.example.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/**
 * Unofficial Web-session client for Instagram's internal web JSON endpoints.
 * Uses throttled sequential requests with the authenticated WebView cookies and User-Agent.
 */
object InstagramClient {
    const val BASE_URL = "https://www.instagram.com"
    const val LOGIN_URL = "https://www.instagram.com/accounts/login/"
    private const val IG_WEB_APP_ID = "936619743392459"
    private const val IG_ASBD_ID = "129477"
    private const val MIN_REQUEST_INTERVAL_MS = 450L

    private val requestMutex = Mutex()
    @Volatile
    private var lastRequestAtMs: Long = 0L

    private val emptyFormBody = "".toRequestBody("application/x-www-form-urlencoded".toMediaType())

    /**
     * Verifies a captured cookie session live against Instagram before persisting or closing login.
     * Falls back to checking the stories tray if the user-info endpoint returns a non-auth error.
     */
    suspend fun verifySession(session: InstagramSession): InstagramApiResult<InstagramUser> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired("Missing sessionid or user ID.")
        return when (val me = fetchCurrentUser(session)) {
            is InstagramApiResult.Success -> me
            is InstagramApiResult.AuthRequired -> me
            is InstagramApiResult.ChallengeRequired -> me
            is InstagramApiResult.RateLimited -> me
            is InstagramApiResult.Error -> {
                // Confirm cookie validity via stories tray in case profile info endpoint is temporarily restricted
                when (val tray = fetchStoriesTray(session)) {
                    is InstagramApiResult.Success -> {
                        InstagramApiResult.Success(
                            InstagramUser(
                                id = session.dsUserId,
                                username = session.username,
                                fullName = session.fullName,
                                profilePicUrl = session.profilePicUrl
                            )
                        )
                    }
                    is InstagramApiResult.AuthRequired -> tray
                    is InstagramApiResult.ChallengeRequired -> tray
                    is InstagramApiResult.RateLimited -> tray
                    is InstagramApiResult.Error -> me
                }
            }
        }
    }

    suspend fun fetchCurrentUser(session: InstagramSession): InstagramApiResult<InstagramUser> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val infoUrl = "$BASE_URL/api/v1/users/${URLEncoder.encode(session.dsUserId, "UTF-8")}/info/"
        return when (val infoRes = executeJsonGet(infoUrl, session)) {
            is InstagramApiResult.Success -> {
                val userObj = infoRes.data.optJSONObject("user")
                    ?: return InstagramApiResult.Error("Could not read account profile.")
                InstagramApiResult.Success(parseUser(userObj))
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
                        InstagramApiResult.Success(parseUser(userObj))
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
        val url = buildString {
            append("$BASE_URL/api/v1/feed/timeline/")
            if (!maxId.isNullOrBlank()) {
                append("?max_id=")
                append(URLEncoder.encode(maxId, "UTF-8"))
            }
        }
        val firstAttempt = executeJsonGet(url, session)
        val res = if (firstAttempt is InstagramApiResult.Error) {
            val formBodyStr = buildString {
                append("reason=cold_start_fetch&is_async_ads_in_headload_enabled=0&is_async_ads_double_request=0")
                if (!maxId.isNullOrBlank()) {
                    append("&max_id=")
                    append(URLEncoder.encode(maxId, "UTF-8"))
                }
            }
            val body = formBodyStr.toRequestBody("application/x-www-form-urlencoded".toMediaType())
            executeJsonPost(url, session, body = body)
        } else {
            firstAttempt
        }
        return when (res) {
            is InstagramApiResult.Success -> {
                val posts = mutableListOf<InstagramPost>()
                val feedItems = res.data.optJSONArray("feed_items")
                if (feedItems != null) {
                    for (i in 0 until feedItems.length()) {
                        val media = feedItems.optJSONObject(i)?.optJSONObject("media_or_ad") ?: continue
                        if (media.has("injected") || media.optString("ad_action").isNotBlank()) continue
                        parsePost(media)?.let(posts::add)
                    }
                }
                if (posts.isEmpty()) {
                    val items = res.data.optJSONArray("items")
                    if (items != null) {
                        for (i in 0 until items.length()) {
                            val media = items.optJSONObject(i) ?: continue
                            parsePost(media)?.let(posts::add)
                        }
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

    suspend fun fetchStoriesTray(
        session: InstagramSession
    ): InstagramApiResult<List<InstagramStoryReel>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val url = "$BASE_URL/api/v1/feed/reels_tray/"
        return when (val res = executeJsonGet(url, session)) {
            is InstagramApiResult.Success -> {
                val reels = mutableListOf<InstagramStoryReel>()
                val trayArr = res.data.optJSONArray("tray")
                if (trayArr != null) {
                    for (i in 0 until trayArr.length()) {
                        val obj = trayArr.optJSONObject(i) ?: continue
                        parseStoryReel(obj)?.let(reels::add)
                    }
                }
                val sorted = reels.sortedWith(
                    compareByDescending<InstagramStoryReel> { it.hasUnseen }
                        .thenByDescending { it.latestReelMedia }
                )
                InstagramApiResult.Success(sorted)
            }
            is InstagramApiResult.AuthRequired -> res
            is InstagramApiResult.ChallengeRequired -> res
            is InstagramApiResult.RateLimited -> res
            is InstagramApiResult.Error -> res
        }
    }

    suspend fun fetchStoryReelMedia(
        session: InstagramSession,
        userId: String
    ): InstagramApiResult<List<InstagramStoryItem>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val encodedId = URLEncoder.encode(userId, "UTF-8")
        val url = "$BASE_URL/api/v1/feed/reels_media/?reel_ids=$encodedId"
        return when (val res = executeJsonGet(url, session)) {
            is InstagramApiResult.Success -> {
                val items = mutableListOf<InstagramStoryItem>()
                val reelsMedia = res.data.optJSONArray("reels_media")
                if (reelsMedia != null && reelsMedia.length() > 0) {
                    val reelObj = reelsMedia.optJSONObject(0)
                    parseStoryItems(reelObj?.optJSONArray("items"), items)
                }
                if (items.isEmpty()) {
                    val reelsMap = res.data.optJSONObject("reels")
                    val reelObj = reelsMap?.optJSONObject(userId)
                    parseStoryItems(reelObj?.optJSONArray("items"), items)
                }
                InstagramApiResult.Success(items)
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
        val url = buildString {
            append("$BASE_URL/api/v1/feed/saved/posts/")
            if (!maxId.isNullOrBlank()) {
                append("?max_id=")
                append(URLEncoder.encode(maxId, "UTF-8"))
            }
        }
        return when (val res = executeJsonGet(url, session)) {
            is InstagramApiResult.Success -> {
                val posts = mutableListOf<InstagramPost>()
                val arr = res.data.optJSONArray("items")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val entry = arr.optJSONObject(i) ?: continue
                        val media = entry.optJSONObject("media") ?: entry
                        parsePost(media)?.copy(hasSaved = true)?.let(posts::add)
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
                val user = parseGraphUser(userObj)
                val timeline = userObj.optJSONObject("edge_owner_to_timeline_media")
                val edges = timeline?.optJSONArray("edges")
                val posts = mutableListOf<InstagramPost>()
                if (edges != null) {
                    for (i in 0 until edges.length()) {
                        val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                        parseGraphNodePost(node, user)?.let(posts::add)
                    }
                }
                val pageInfo = timeline?.optJSONObject("page_info")
                val hasNext = pageInfo?.optBoolean("has_next_page", false) == true
                val endCursor = pageInfo?.optString("end_cursor")?.takeIf { it.isNotBlank() && it != "null" }

                // If web_profile_info returned empty posts for a public/followed account, try v1 user feed once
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
                        parsePost(obj)?.let(posts::add)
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

    private fun buildAuthenticatedRequest(
        url: String,
        session: InstagramSession,
        referer: String,
        isPost: Boolean
    ): Request.Builder {
        val effectiveUa = session.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }
        val chromeMajor = Regex("""Chrome/(\d+)""").find(effectiveUa)?.groupValues?.getOrNull(1) ?: "131"
        val isAndroid = effectiveUa.contains("Android", ignoreCase = true)
        val platform = when {
            isAndroid -> "\"Android\""
            effectiveUa.contains("Mac OS X", ignoreCase = true) -> "\"macOS\""
            effectiveUa.contains("Linux", ignoreCase = true) -> "\"Linux\""
            else -> "\"Windows\""
        }
        return Request.Builder()
            .url(url)
            .header("User-Agent", effectiveUa)
            .header("Accept", "*/*")
            .header("Accept-Language", buildAcceptLanguage())
            .header("X-IG-App-ID", IG_WEB_APP_ID)
            .header("X-ASBD-ID", IG_ASBD_ID)
            .header("X-IG-WWW-Claim", session.wwwClaim.ifBlank { "0" })
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", referer)
            .header("Sec-Fetch-Site", "same-origin")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Ch-Ua", "\"Chromium\";v=\"$chromeMajor\", \"Not;A=Brand\";v=\"24\", \"Google Chrome\";v=\"$chromeMajor\"")
            .header("Sec-Ch-Ua-Mobile", if (isAndroid) "?1" else "?0")
            .header("Sec-Ch-Ua-Platform", platform)
            .header("Cookie", session.buildCookieHeader())
            .apply {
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

    private fun parseUser(obj: JSONObject): InstagramUser {
        return InstagramUser(
            id = obj.optString("pk").ifBlank { obj.optString("id") },
            username = obj.optString("username"),
            fullName = obj.optString("full_name"),
            profilePicUrl = obj.optJSONObject("hd_profile_pic_url_info")?.optString("url")
                .orEmpty()
                .ifBlank { obj.optString("profile_pic_url") },
            isVerified = obj.optBoolean("is_verified", false),
            isPrivate = obj.optBoolean("is_private", false),
            biography = obj.optString("biography"),
            externalUrl = obj.optString("external_url"),
            postCount = obj.optInt("media_count", 0),
            followerCount = obj.optLong("follower_count", 0L),
            followingCount = obj.optLong("following_count", 0L),
            hasActiveStory = obj.optLong("latest_reel_media", 0L) > 0L
        )
    }

    private fun parseGraphUser(obj: JSONObject): InstagramUser {
        return InstagramUser(
            id = obj.optString("id"),
            username = obj.optString("username"),
            fullName = obj.optString("full_name"),
            profilePicUrl = obj.optString("profile_pic_url_hd").ifBlank { obj.optString("profile_pic_url") },
            isVerified = obj.optBoolean("is_verified", false),
            isPrivate = obj.optBoolean("is_private", false),
            biography = obj.optString("biography"),
            externalUrl = obj.optString("external_url"),
            postCount = obj.optJSONObject("edge_owner_to_timeline_media")?.optInt("count", 0) ?: 0,
            followerCount = obj.optJSONObject("edge_followed_by")?.optLong("count", 0L) ?: 0L,
            followingCount = obj.optJSONObject("edge_follow")?.optLong("count", 0L) ?: 0L
        )
    }

    private fun parsePost(obj: JSONObject): InstagramPost? {
        val id = obj.optString("id").ifBlank { obj.optString("pk") }
        if (id.isBlank()) return null
        val userObj = obj.optJSONObject("user") ?: obj.optJSONObject("owner") ?: return null
        val owner = parseUser(userObj)
        val mediaItems = mutableListOf<InstagramMediaItem>()
        val carousel = obj.optJSONArray("carousel_media")
        if (carousel != null && carousel.length() > 0) {
            for (i in 0 until carousel.length()) {
                val c = carousel.optJSONObject(i) ?: continue
                parseMediaItem(c)?.let(mediaItems::add)
            }
        } else {
            parseMediaItem(obj)?.let(mediaItems::add)
        }
        if (mediaItems.isEmpty()) return null
        val captionObj = obj.optJSONObject("caption")
        val captionText = captionObj?.optString("text").orEmpty()
        return InstagramPost(
            id = id,
            code = obj.optString("code"),
            owner = owner,
            caption = captionText,
            takenAtSeconds = obj.optLong("taken_at", 0L),
            likeCount = obj.optLong("like_count", 0L),
            commentCount = obj.optLong("comment_count", 0L),
            mediaItems = mediaItems,
            hasLiked = obj.optBoolean("has_liked", false),
            hasSaved = obj.optBoolean("has_viewer_saved", false),
            productType = obj.optString("product_type")
        )
    }

    private fun parseMediaItem(obj: JSONObject): InstagramMediaItem? {
        val id = obj.optString("id").ifBlank { obj.optString("pk") }
        val isVideo = obj.optInt("media_type", 1) == 2 || obj.has("video_versions")
        val candidates = obj.optJSONObject("image_versions2")?.optJSONArray("candidates")
        val (bestImage, imgW, imgH) = pickBestImageCandidate(candidates)
        val bestVideo = pickBestVideoVersion(obj.optJSONArray("video_versions"))
        if (bestImage.isBlank() && bestVideo.isBlank()) return null
        val origW = obj.optInt("original_width", imgW).coerceAtLeast(1)
        val origH = obj.optInt("original_height", imgH).coerceAtLeast(1)
        return InstagramMediaItem(
            id = id,
            code = obj.optString("code"),
            isVideo = isVideo && bestVideo.isNotBlank(),
            imageUrl = bestImage,
            videoUrl = bestVideo,
            width = origW,
            height = origH
        )
    }

    private fun parseGraphNodePost(node: JSONObject, owner: InstagramUser): InstagramPost? {
        val id = node.optString("id")
        if (id.isBlank()) return null
        val mediaItems = mutableListOf<InstagramMediaItem>()
        val sidecar = node.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
        if (sidecar != null && sidecar.length() > 0) {
            for (i in 0 until sidecar.length()) {
                val child = sidecar.optJSONObject(i)?.optJSONObject("node") ?: continue
                parseGraphMediaNode(child)?.let(mediaItems::add)
            }
        } else {
            parseGraphMediaNode(node)?.let(mediaItems::add)
        }
        if (mediaItems.isEmpty()) return null
        val caption = node.optJSONObject("edge_media_to_caption")
            ?.optJSONArray("edges")
            ?.optJSONObject(0)
            ?.optJSONObject("node")
            ?.optString("text")
            .orEmpty()
        return InstagramPost(
            id = id,
            code = node.optString("shortcode"),
            owner = owner,
            caption = caption,
            takenAtSeconds = node.optLong("taken_at_timestamp", 0L),
            likeCount = node.optJSONObject("edge_liked_by")?.optLong("count", 0L)
                ?: node.optJSONObject("edge_media_preview_like")?.optLong("count", 0L)
                ?: 0L,
            commentCount = node.optJSONObject("edge_media_to_comment")?.optLong("count", 0L) ?: 0L,
            mediaItems = mediaItems,
            hasSaved = node.optBoolean("viewer_has_saved", false),
            productType = node.optString("product_type")
        )
    }

    private fun parseGraphMediaNode(node: JSONObject): InstagramMediaItem? {
        val isVideo = node.optBoolean("is_video", false)
        val imageUrl = node.optString("display_url").ifBlank { node.optString("thumbnail_src") }
        val videoUrl = node.optString("video_url")
        if (imageUrl.isBlank() && videoUrl.isBlank()) return null
        val dims = node.optJSONObject("dimensions")
        val w = dims?.optInt("width", 1)?.coerceAtLeast(1) ?: 1
        val h = dims?.optInt("height", 1)?.coerceAtLeast(1) ?: 1
        return InstagramMediaItem(
            id = node.optString("id"),
            code = node.optString("shortcode"),
            isVideo = isVideo && videoUrl.isNotBlank(),
            imageUrl = imageUrl,
            videoUrl = videoUrl,
            width = w,
            height = h
        )
    }

    private fun parseStoryReel(obj: JSONObject): InstagramStoryReel? {
        val userObj = obj.optJSONObject("user") ?: return null
        val user = parseUser(userObj)
        if (user.id.isBlank()) return null
        val items = mutableListOf<InstagramStoryItem>()
        parseStoryItems(obj.optJSONArray("items"), items)
        return InstagramStoryReel(
            user = user,
            items = items,
            latestReelMedia = obj.optLong("latest_reel_media", 0L),
            seen = obj.optLong("seen", 0L)
        )
    }

    private fun parseStoryItems(arr: JSONArray?, out: MutableList<InstagramStoryItem>) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").ifBlank { obj.optString("pk") }
            val candidates = obj.optJSONObject("image_versions2")?.optJSONArray("candidates")
            val (bestImage, _, _) = pickBestImageCandidate(candidates)
            val bestVideo = pickBestVideoVersion(obj.optJSONArray("video_versions"))
            if (bestImage.isBlank() && bestVideo.isBlank()) continue
            val isVideo = obj.optInt("media_type", 1) == 2 && bestVideo.isNotBlank()
            out.add(
                InstagramStoryItem(
                    id = id,
                    isVideo = isVideo,
                    imageUrl = bestImage,
                    videoUrl = bestVideo,
                    takenAtSeconds = obj.optLong("taken_at", 0L),
                    expiringAtSeconds = obj.optLong("expiring_at", 0L),
                    videoDurationSeconds = obj.optDouble("video_duration", 5.0).toFloat().coerceIn(3f, 60f)
                )
            )
        }
    }

    private fun pickBestImageCandidate(candidates: JSONArray?): Triple<String, Int, Int> {
        if (candidates == null || candidates.length() == 0) return Triple("", 1, 1)
        var bestUrl = ""
        var bestW = 1
        var bestH = 1
        var bestScore = Int.MIN_VALUE
        for (i in 0 until candidates.length()) {
            val c = candidates.optJSONObject(i) ?: continue
            val url = c.optString("url").trim()
            if (url.isBlank()) continue
            val w = c.optInt("width", 1).coerceAtLeast(1)
            val h = c.optInt("height", 1).coerceAtLeast(1)
            // Prefer crisp ~1080px width without over-fetching gigantic assets
            val score = if (w <= 1280) w else 1280 - (w - 1280) / 4
            if (score > bestScore) {
                bestScore = score
                bestUrl = url
                bestW = w
                bestH = h
            }
        }
        return Triple(bestUrl, bestW, bestH)
    }

    private fun pickBestVideoVersion(versions: JSONArray?): String {
        if (versions == null || versions.length() == 0) return ""
        var bestUrl = ""
        var bestW = -1
        for (i in 0 until versions.length()) {
            val v = versions.optJSONObject(i) ?: continue
            val url = v.optString("url").trim()
            if (url.isBlank()) continue
            val w = v.optInt("width", 0)
            if (w > bestW) {
                bestW = w
                bestUrl = url
            }
        }
        return bestUrl
    }
}
