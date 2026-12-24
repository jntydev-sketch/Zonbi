package com.example.network

import android.util.Log
import com.example.util.BoundedTtlCache
import com.example.util.CentralCacheRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class OnlyhavenCreator(
    val id: String,
    val name: String,
    val displayName: String,
    val service: String,
    val profileUrl: String,
    val avatarUrl: String,
    val headerUrl: String,
    val postCount: Int = 0,
    val videoCount: Int = 0,
    val imageCount: Int = 0,
    val favoritedCount: Int = 0,
    val savedAt: Long = System.currentTimeMillis(),
    val gender: String = ""
)

data class OnlyhavenMediaItem(
    val id: String,
    val sha256: String,
    val kind: String, // "image", "gif", or "video"
    val mimeType: String,
    val originalFilename: String,
    val width: Int,
    val height: Int,
    val durationMs: Long?,
    val thumbnailUrl: String,
    val originalUrl: String,
    val postCaption: String? = null,
    val postId: String = "",
    val publishedAt: Long = 0L,
    val postAttachments: List<OnlyhavenMediaItem> = emptyList()
) {
    val isMultiMedia: Boolean get() = postAttachments.size > 1
    val totalAttachmentsCount: Int get() = if (postAttachments.isNotEmpty()) postAttachments.size else 1
}

data class OnlyhavenSavedPost(
    val id: String,
    val mediaItem: OnlyhavenMediaItem,
    val creatorId: String = "",
    val creatorName: String = "",
    val creatorDisplayName: String = "",
    val creatorService: String = "",
    val creatorAvatarUrl: String = "",
    val savedAt: Long = System.currentTimeMillis()
)

enum class OnlyhavenSortMode(val apiValue: String, val displayName: String) {
    POPULARITY("bookmarked", "Popularity"),
    DATE_INDEXED("indexed", "Date Indexed"),
    DATE_UPDATED("updated", "Date Updated"),
    ALPHABETICAL("name", "Alphabetical"),
    BY_SERVICE("service", "By Service"),
    DM_COUNT("dm_count", "DM Count"),
    POST_COUNT("post_count", "Post Count")
}

enum class OnlyhavenCreatorPostSortMode(val apiValue: String, val displayName: String) {
    BEST_MATCH("relevance", "Best match"),
    MOST_RECENT("recent", "Most recent"),
    OLDEST("oldest", "Oldest"),
    IMPORT_DATE("imported", "Import date"),
    MOST_POPULAR("popular", "Most popular"),
    MOST_ATTACHMENTS("attachments", "Most attachments"),
    VIDEO_LENGTH("videos", "Video length")
}

enum class OnlyhavenDisplayMode(val apiValue: String, val displayName: String) {
    COLLAGES("collages", "Collages"),
    SEPARATE("separate", "Separate")
}

enum class OnlyhavenServiceFilter(val apiValue: String, val displayName: String) {
    ALL("", "All Services"),
    ONLYFANS("onlyfans", "OnlyFans"),
    FANSLY("fansly", "Fansly"),
    CANDFANS("candfans", "CandFans")
}

enum class OnlyhavenGenderFilter(val apiValue: String, val displayName: String) {
    WOMAN("woman", "Woman"),
    ALL("all", "All"),
    MAN("man", "Man"),
    TRANS("trans", "Trans"),
    COUPLE("couple", "Couple"),
    OTHER("other", "Other")
}

enum class OnlyhavenPostMediaFilter(val apiValue: String, val displayName: String) {
    ALL("", "All Media"),
    IMAGES("image", "Images"),
    VIDEOS("video", "Videos"),
    GIFS("gif", "GIFs")
}

data class OnlyhavenGlobalPost(
    val mediaItem: OnlyhavenMediaItem,
    val creatorId: String,
    val creatorName: String,
    val creatorDisplayName: String,
    val creatorService: String,
    val creatorAvatarUrl: String,
    val creatorProfileUrl: String
) {
    val postId: String get() = mediaItem.postId.ifEmpty { mediaItem.id }
    val attachmentCount: Int get() = mediaItem.totalAttachmentsCount

    fun toCreator(): OnlyhavenCreator {
        val safeService = creatorService.trim().ifBlank { "onlyfans" }
        val safeName = creatorName.ifBlank { creatorDisplayName.ifBlank { creatorId } }
        val normalizedAvatar = OnlyhavenScraper.normalizeMediaUrl(creatorAvatarUrl)
        val versionSuffix = normalizedAvatar.substringAfter("?v=", "").takeIf { it.isNotEmpty() }?.let { "?v=$it" }.orEmpty()
        return OnlyhavenCreator(
            id = creatorId,
            name = safeName,
            displayName = creatorDisplayName.ifBlank { safeName },
            service = safeService,
            profileUrl = creatorProfileUrl.ifBlank {
                if (creatorId.isNotBlank()) "https://cum.st/creators/$safeService/$creatorId?display=collages" else ""
            },
            avatarUrl = normalizedAvatar,
            headerUrl = if (creatorId.isNotBlank()) {
                "https://img.cum.st/creator/$safeService/$creatorId/header.webp$versionSuffix"
            } else ""
        )
    }
}

object OnlyhavenScraper {
    private const val TAG = "OnlyhavenScraper"
    private const val API_BASE = "https://cum.st/api/v1/creators"
    private const val POSTS_API = "https://cum.st/api/v1/posts"
    private const val WEB_BASE = "https://cum.st"
    private const val IMG_BASE = "https://img.cum.st"
    private const val MEDIA_BASE = "https://cdn.cum.st/media"
    const val DEFAULT_GENDER = "woman"

    private val scraperScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val creatorsCache = BoundedTtlCache<String, List<OnlyhavenCreator>>(
        maxEntries = 32,
        ttlMs = 5L * 60L * 1000L
    )
    private val postsCache = BoundedTtlCache<String, List<OnlyhavenGlobalPost>>(
        maxEntries = 32,
        ttlMs = 3L * 60L * 1000L
    )
    private val creatorMediaCache = BoundedTtlCache<String, List<OnlyhavenMediaItem>>(
        maxEntries = 48,
        ttlMs = 5L * 60L * 1000L
    )

    private class InFlightRequest<T>(
        val deferred: Deferred<T>,
        val waiters: AtomicInteger = AtomicInteger(0)
    )

    private val postsPageCache = BoundedTtlCache<String, Pair<List<OnlyhavenGlobalPost>, Boolean>>(
        maxEntries = 32,
        ttlMs = 3L * 60L * 1000L
    )

    private val inFlightCreators = ConcurrentHashMap<String, InFlightRequest<List<OnlyhavenCreator>>>()
    private val inFlightPosts = ConcurrentHashMap<String, InFlightRequest<Pair<List<OnlyhavenGlobalPost>, Boolean>>>()
    private val inFlightCreatorMedia = ConcurrentHashMap<String, InFlightRequest<List<OnlyhavenMediaItem>>>()

    private val isoDateFormatters: ThreadLocal<List<SimpleDateFormat>> = ThreadLocal.withInitial {
        listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd"
        ).map { pattern ->
            SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
        }
    }

    init {
        CentralCacheRegistry.registerClearable {
            clearMemoryCache()
        }
    }

    fun clearMemoryCache() {
        creatorsCache.clear()
        postsCache.clear()
        postsPageCache.clear()
        creatorMediaCache.clear()
    }

    private suspend fun <T> coalesceInFlight(
        map: ConcurrentHashMap<String, InFlightRequest<T>>,
        key: String,
        block: suspend () -> T
    ): T {
        while (true) {
            val existing = map[key]
            if (existing != null && existing.deferred.isActive) {
                existing.waiters.incrementAndGet()
                return try {
                    existing.deferred.await()
                } catch (ce: CancellationException) {
                    if (existing.waiters.decrementAndGet() <= 0) {
                        if (map.remove(key, existing)) {
                            existing.deferred.cancel()
                        }
                    }
                    throw ce
                } finally {
                    if (existing.waiters.get() > 0) {
                        existing.waiters.decrementAndGet()
                    }
                }
            }
            val deferred = scraperScope.async { block() }
            val created = InFlightRequest(deferred, AtomicInteger(1))
            val prev = map.putIfAbsent(key, created)
            if (prev != null && prev.deferred.isActive) {
                deferred.cancel()
                continue
            }
            if (prev != null) {
                map.replace(key, prev, created)
            }
            deferred.invokeOnCompletion {
                map.remove(key, created)
            }
            return try {
                deferred.await()
            } catch (ce: CancellationException) {
                if (created.waiters.decrementAndGet() <= 0) {
                    if (map.remove(key, created)) {
                        deferred.cancel()
                    }
                }
                throw ce
            } finally {
                if (created.waiters.get() > 0) {
                    created.waiters.decrementAndGet()
                }
            }
        }
    }

    fun normalizeMediaUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.contains("e1.cum.st", ignoreCase = true)) {
            trimmed.replace("e1.cum.st", "cdn.cum.st", ignoreCase = true)
        } else {
            trimmed
        }
    }

    private fun JSONObject?.optCleanString(key: String, fallback: String = ""): String {
        if (this == null || !has(key) || isNull(key)) return fallback
        val value = optString(key, fallback)
        return if (value.equals("null", ignoreCase = true)) fallback else value
    }

    internal fun buildCreatorsUrl(
        page: Int = 1,
        limit: Int = 50,
        query: String = "",
        sort: String = "bookmarked",
        gender: String = DEFAULT_GENDER,
        service: String = ""
    ): String {
        val cleanQuery = query.trim()
        val offset = (page - 1).coerceAtLeast(0) * limit
        val urlBuilder = StringBuilder(API_BASE)
        urlBuilder.append("?o=").append(offset)
        urlBuilder.append("&n=").append(limit)
        val cleanGender = gender.trim().lowercase(Locale.US)
        if (cleanGender.isNotEmpty() && cleanGender != "all") {
            urlBuilder.append("&gender=").append(URLEncoder.encode(cleanGender, "UTF-8"))
        }
        val cleanService = service.trim().lowercase(Locale.US)
        if (cleanService.isNotEmpty() && cleanService != "all") {
            urlBuilder.append("&service=").append(URLEncoder.encode(cleanService, "UTF-8"))
        }
        if (sort.isNotBlank()) {
            urlBuilder.append("&sort=").append(URLEncoder.encode(sort.trim(), "UTF-8"))
        }
        if (cleanQuery.isNotEmpty()) {
            urlBuilder.append("&q=").append(URLEncoder.encode(cleanQuery, "UTF-8"))
        }
        return urlBuilder.toString()
    }

    internal fun buildPostsUrl(
        page: Int = 1,
        limit: Int = 40,
        query: String = "",
        sort: String = OnlyhavenCreatorPostSortMode.MOST_RECENT.apiValue,
        service: String = "",
        gender: String = DEFAULT_GENDER,
        media: String = ""
    ): String {
        val cleanQuery = query.trim()
        val offset = (page - 1).coerceAtLeast(0) * limit
        val urlBuilder = StringBuilder(POSTS_API)
        urlBuilder.append("?o=").append(offset)
        urlBuilder.append("&n=").append(limit)
        urlBuilder.append("&compact=1")
        val cleanSort = sort.trim().ifEmpty { OnlyhavenCreatorPostSortMode.MOST_RECENT.apiValue }
        urlBuilder.append("&sort=").append(URLEncoder.encode(cleanSort, "UTF-8"))
        val cleanService = service.trim().lowercase(Locale.US)
        if (cleanService.isNotEmpty() && cleanService != "all") {
            urlBuilder.append("&service=").append(URLEncoder.encode(cleanService, "UTF-8"))
        }
        val cleanGender = gender.trim().lowercase(Locale.US)
        if (cleanGender.isNotEmpty() && cleanGender != "all") {
            urlBuilder.append("&gender=").append(URLEncoder.encode(cleanGender, "UTF-8"))
        }
        val cleanMedia = media.trim().lowercase(Locale.US)
        if (cleanMedia.isNotEmpty() && cleanMedia != "all") {
            urlBuilder.append("&media=").append(URLEncoder.encode(cleanMedia, "UTF-8"))
        }
        if (cleanQuery.isNotEmpty()) {
            urlBuilder.append("&q=").append(URLEncoder.encode(cleanQuery, "UTF-8"))
        }
        return urlBuilder.toString()
    }

    private fun encodePathSegment(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    internal fun buildCreatorPostsUrl(
        service: String,
        creatorId: String,
        page: Int = 1,
        limit: Int = 40,
        sort: String = OnlyhavenCreatorPostSortMode.MOST_RECENT.apiValue
    ): String {
        val offset = (page - 1).coerceAtLeast(0) * limit
        val cleanService = service.trim().lowercase(Locale.US).ifEmpty { "onlyfans" }
        val cleanId = creatorId.trim()
        val cleanSort = sort.trim().ifEmpty { OnlyhavenCreatorPostSortMode.MOST_RECENT.apiValue }
        val encodedService = encodePathSegment(cleanService)
        val encodedId = encodePathSegment(cleanId)
        return "$WEB_BASE/api/v1/$encodedService/user/$encodedId/posts?o=$offset&n=$limit&compact=1&sort=${URLEncoder.encode(cleanSort, "UTF-8")}"
    }

    suspend fun getCreators(
        page: Int = 1,
        query: String = "",
        sort: String = "bookmarked",
        gender: String = DEFAULT_GENDER,
        service: String = ""
    ): List<OnlyhavenCreator> {
        val requestUrl = buildCreatorsUrl(
            page = page,
            limit = 50,
            query = query,
            sort = sort,
            gender = gender,
            service = service
        )
        creatorsCache.get(requestUrl)?.let { return it }

        return coalesceInFlight(inFlightCreators, requestUrl) {
            creatorsCache.get(requestUrl)?.let { return@coalesceInFlight it }

            Log.d(TAG, "Fetching Onlyhaven API: $requestUrl")
            val referer = if (gender.equals(DEFAULT_GENDER, ignoreCase = true)) {
                "$WEB_BASE/creators?cgender=woman"
            } else {
                "$WEB_BASE/creators"
            }
            val headers = mapOf(
                "Accept" to "application/json",
                "Referer" to referer
            )

            val jsonStr = NetworkClient.getHtml(requestUrl, headers)
            if (jsonStr.isBlank()) {
                throw IllegalStateException("Empty response from Onlyhaven server")
            }

            val jsonObject = JSONObject(jsonStr)
            val creatorsArray = jsonObject.optJSONArray("creators")
                ?: throw IllegalStateException("Unexpected response from Onlyhaven server")
            val creators = ArrayList<OnlyhavenCreator>(creatorsArray.length())

            for (i in 0 until creatorsArray.length()) {
                val item = creatorsArray.optJSONObject(i) ?: continue
                val id = item.optCleanString("id").trim()
                if (id.isEmpty()) continue
                val name = item.optCleanString("name").trim()
                val displayName = item.optCleanString("displayName", name).ifBlank { name }
                val itemService = item.optCleanString("service", "onlyfans").trim().ifEmpty { "onlyfans" }
                val updated = item.optLong("updated", 0L)
                val postCount = item.optInt("postCount", 0).coerceAtLeast(0)
                val videoCount = item.optInt("videoCount", 0).coerceAtLeast(0)
                val imageCount = item.optInt("imageCount", 0).coerceAtLeast(0)
                val favoritedCount = item.optInt(
                    "favoritedCount",
                    item.optInt("favorites", item.optInt("bookmarked", 0))
                ).coerceAtLeast(0)
                val itemGender = item.optCleanString("gender").trim()

                val profileUrl = "$WEB_BASE/creators/$itemService/$id?display=collages"
                val avatarUrl = if (updated > 0) {
                    "$IMG_BASE/creator/$itemService/$id/avatar.webp?v=$updated"
                } else {
                    "$IMG_BASE/creator/$itemService/$id/avatar.webp"
                }
                val headerUrl = if (updated > 0) {
                    "$IMG_BASE/creator/$itemService/$id/header.webp?v=$updated"
                } else {
                    "$IMG_BASE/creator/$itemService/$id/header.webp"
                }

                creators.add(
                    OnlyhavenCreator(
                        id = id,
                        name = name,
                        displayName = displayName,
                        service = itemService,
                        profileUrl = profileUrl,
                        avatarUrl = avatarUrl,
                        headerUrl = headerUrl,
                        postCount = postCount,
                        videoCount = videoCount,
                        imageCount = imageCount,
                        favoritedCount = favoritedCount,
                        gender = itemGender
                    )
                )
            }
            if (creators.isNotEmpty()) {
                creatorsCache.put(requestUrl, creators)
            }
            creators
        }
    }

    suspend fun getGlobalPosts(
        page: Int = 1,
        limit: Int = 40,
        query: String = "",
        sort: String = OnlyhavenCreatorPostSortMode.MOST_RECENT.apiValue,
        service: String = "",
        gender: String = DEFAULT_GENDER,
        media: String = ""
    ): List<OnlyhavenGlobalPost> {
        return getGlobalPostsPage(
            page = page,
            limit = limit,
            query = query,
            sort = sort,
            service = service,
            gender = gender,
            media = media
        ).first
    }

    /**
     * Returns `(filteredPosts, hasRawServerItems)` so callers can keep paginating
     * when client-side media refinement filters out every item in a non-empty server page.
     */
    suspend fun getGlobalPostsPage(
        page: Int = 1,
        limit: Int = 40,
        query: String = "",
        sort: String = OnlyhavenCreatorPostSortMode.MOST_RECENT.apiValue,
        service: String = "",
        gender: String = DEFAULT_GENDER,
        media: String = ""
    ): Pair<List<OnlyhavenGlobalPost>, Boolean> {
        val requestUrl = buildPostsUrl(
            page = page,
            limit = limit,
            query = query,
            sort = sort,
            service = service,
            gender = gender,
            media = media
        )
        postsPageCache.get(requestUrl)?.let { return it }

        return coalesceInFlight(inFlightPosts, requestUrl) {
            postsPageCache.get(requestUrl)?.let { return@coalesceInFlight it }

            Log.d(TAG, "Fetching Onlyhaven global posts API: $requestUrl")
            val headers = mapOf(
                "Accept" to "application/json",
                "Referer" to "$WEB_BASE/posts"
            )
            val jsonStr = NetworkClient.getHtml(requestUrl, headers)
            if (jsonStr.isBlank()) {
                throw IllegalStateException("Empty response from Onlyhaven server")
            }

            val jsonObject = JSONObject(jsonStr)
            val postsArray = jsonObject.optJSONArray("posts")
                ?: throw IllegalStateException("Unexpected response from Onlyhaven server")
            val hasRawItems = postsArray.length() > 0
            val cleanMedia = media.trim().lowercase(Locale.US)
            val results = ArrayList<OnlyhavenGlobalPost>(postsArray.length())

            for (i in 0 until postsArray.length()) {
                val postObj = postsArray.optJSONObject(i) ?: continue
                val parsed = parseGlobalPostObject(postObj) ?: continue
                val matched = when (cleanMedia) {
                    "video" -> {
                        val atts = parsed.mediaItem.postAttachments.ifEmpty { listOf(parsed.mediaItem) }
                        val firstVid = atts.firstOrNull { it.kind.equals("video", ignoreCase = true) }
                        firstVid?.let { cover ->
                            parsed.copy(mediaItem = cover.copy(postAttachments = atts))
                        }
                    }
                    "gif" -> {
                        val atts = parsed.mediaItem.postAttachments.ifEmpty { listOf(parsed.mediaItem) }
                        val firstGif = atts.firstOrNull {
                            it.kind.equals("gif", ignoreCase = true) ||
                                it.mimeType.contains("gif", ignoreCase = true) ||
                                it.originalFilename.endsWith(".gif", ignoreCase = true)
                        }
                        firstGif?.let { cover ->
                            parsed.copy(mediaItem = cover.copy(postAttachments = atts))
                        }
                    }
                    "image" -> {
                        val atts = parsed.mediaItem.postAttachments.ifEmpty { listOf(parsed.mediaItem) }
                        val firstImg = atts.firstOrNull { it.kind.equals("image", ignoreCase = true) }
                        firstImg?.let { cover ->
                            parsed.copy(mediaItem = cover.copy(postAttachments = atts))
                        }
                    }
                    else -> parsed
                }
                if (matched != null) {
                    results.add(matched)
                }
            }
            val pageResult = results to hasRawItems
            if (results.isNotEmpty()) {
                postsCache.put(requestUrl, results)
                postsPageCache.put(requestUrl, pageResult)
            }
            pageResult
        }
    }

    internal fun parseGlobalPostObject(post: JSONObject): OnlyhavenGlobalPost? {
        val mediaItem = parsePostObject(post) ?: return null
        val creatorObj = post.optJSONObject("creator")
        val service = creatorObj.optCleanString("service").takeIf { it.isNotBlank() }
            ?: post.optCleanString("service").takeIf { it.isNotBlank() }
            ?: post.optCleanString("creatorService").takeIf { it.isNotBlank() }
            ?: "onlyfans"
        val creatorId = creatorObj.optCleanString("id").takeIf { it.isNotBlank() }
            ?: post.optCleanString("creatorId").takeIf { it.isNotBlank() }
            ?: post.optCleanString("creator_id").takeIf { it.isNotBlank() }
            ?: post.optCleanString("user").takeIf { it.isNotBlank() }
            ?: ""
        val creatorName = creatorObj.optCleanString("name").takeIf { it.isNotBlank() }
            ?: post.optCleanString("creatorName").takeIf { it.isNotBlank() }
            ?: post.optCleanString("creator_name").takeIf { it.isNotBlank() }
            ?: post.optCleanString("username").takeIf { it.isNotBlank() }
            ?: creatorId
        val creatorDisplayName = creatorObj.optCleanString("displayName").takeIf { it.isNotBlank() }
            ?: creatorObj.optCleanString("display_name").takeIf { it.isNotBlank() }
            ?: post.optCleanString("creatorDisplayName").takeIf { it.isNotBlank() }
            ?: post.optCleanString("displayName").takeIf { it.isNotBlank() }
            ?: creatorName
        val updated = creatorObj?.optLong("updated", 0L) ?: 0L
        val avatarUrl = if (creatorId.isNotBlank()) {
            if (updated > 0L) {
                "$IMG_BASE/creator/$service/$creatorId/avatar.webp?v=$updated"
            } else {
                "$IMG_BASE/creator/$service/$creatorId/avatar.webp"
            }
        } else ""
        val profileUrl = if (creatorId.isNotBlank()) {
            "$WEB_BASE/creators/$service/$creatorId?display=collages"
        } else ""

        return OnlyhavenGlobalPost(
            mediaItem = mediaItem,
            creatorId = creatorId,
            creatorName = creatorName,
            creatorDisplayName = creatorDisplayName,
            creatorService = service,
            creatorAvatarUrl = avatarUrl,
            creatorProfileUrl = profileUrl
        )
    }

    suspend fun getCreatorMedia(
        service: String = "onlyfans",
        creatorId: String = "",
        creatorName: String = "",
        page: Int = 1,
        limit: Int = 40,
        sort: String = OnlyhavenCreatorPostSortMode.MOST_RECENT.apiValue,
        profileUrl: String = ""
    ): List<OnlyhavenMediaItem> {
        if (profileUrl.contains("pawchive.pw", ignoreCase = true) ||
            PawchiveScraper.isPawchiveService(service)
        ) {
            return PawchiveScraper.getCreatorMedia(
                service = service,
                creatorId = creatorId,
                page = page
            )
        }
        val offset = (page - 1).coerceAtLeast(0) * limit
        val cleanService = service.trim().lowercase(Locale.US).ifEmpty { "onlyfans" }
        val cleanId = creatorId.trim()
        val cleanName = creatorName.trim()
        val cleanSort = sort.trim().ifEmpty { OnlyhavenCreatorPostSortMode.MOST_RECENT.apiValue }
        val cacheKey = "$cleanService|$cleanId|${cleanName.lowercase(Locale.US)}|$page|$limit|$cleanSort"

        creatorMediaCache.get(cacheKey)?.let { return it }

        return coalesceInFlight(inFlightCreatorMedia, cacheKey) {
            creatorMediaCache.get(cacheKey)?.let { return@coalesceInFlight it }

            val directUrl = if (cleanId.isNotEmpty()) {
                buildCreatorPostsUrl(
                    service = cleanService,
                    creatorId = cleanId,
                    page = page,
                    limit = limit,
                    sort = cleanSort
                )
            } else null

            val headers = mapOf(
                "Accept" to "application/json",
                "Referer" to "$WEB_BASE/creators"
            )

            var directError: Exception? = null
            var jsonStr = ""
            var usedFallbackSearch = false

            if (directUrl != null) {
                Log.d(TAG, "Fetching creator posts by ID: $directUrl")
                jsonStr = try {
                    NetworkClient.getHtml(directUrl, headers)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    directError = e
                    Log.w(TAG, "Direct creator posts call failed: ${e.message}")
                    ""
                }
            }

            if (jsonStr.isBlank() && directError != null && cleanName.isNotEmpty()) {
                usedFallbackSearch = true
                val serviceParam = if (cleanService.isNotEmpty() && cleanService != "all") {
                    "&service=${URLEncoder.encode(cleanService, "UTF-8")}"
                } else ""
                val searchUrl = "$POSTS_API?q=${URLEncoder.encode(cleanName, "UTF-8")}$serviceParam&o=$offset&n=$limit&compact=1&sort=${URLEncoder.encode(cleanSort, "UTF-8")}"
                Log.d(TAG, "Fetching creator posts fallback: $searchUrl")
                jsonStr = try {
                    NetworkClient.getHtml(searchUrl, headers)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    throw directError
                }
            } else if (jsonStr.isBlank() && directError != null) {
                throw directError
            } else if (directUrl == null && cleanName.isNotEmpty()) {
                usedFallbackSearch = true
                val serviceParam = if (cleanService.isNotEmpty() && cleanService != "all") {
                    "&service=${URLEncoder.encode(cleanService, "UTF-8")}"
                } else ""
                val searchUrl = "$POSTS_API?q=${URLEncoder.encode(cleanName, "UTF-8")}$serviceParam&o=$offset&n=$limit&compact=1&sort=${URLEncoder.encode(cleanSort, "UTF-8")}"
                Log.d(TAG, "Fetching creator posts by name: $searchUrl")
                jsonStr = NetworkClient.getHtml(searchUrl, headers)
            }

            if (jsonStr.isBlank()) {
                throw IllegalStateException("Empty response from Onlyhaven server")
            }

            val jsonObject = JSONObject(jsonStr)
            val postsArray = jsonObject.optJSONArray("posts")
                ?: throw IllegalStateException("Unexpected response from Onlyhaven server")
            val items = ArrayList<OnlyhavenMediaItem>(postsArray.length())

            for (i in 0 until postsArray.length()) {
                val post = postsArray.optJSONObject(i) ?: continue
                if (usedFallbackSearch) {
                    val creatorObj = post.optJSONObject("creator")
                    val postService = (creatorObj.optCleanString("service").ifBlank {
                        post.optCleanString("service").ifBlank { post.optCleanString("creatorService") }
                    }).trim().lowercase(Locale.US)
                    if (postService.isNotEmpty() && cleanService.isNotEmpty() && postService != cleanService) {
                        continue
                    }
                    val postCreatorId = (creatorObj.optCleanString("id").ifBlank {
                        post.optCleanString("creatorId").ifBlank {
                            post.optCleanString("creator_id").ifBlank { post.optCleanString("user") }
                        }
                    }).trim()
                    val postCreatorName = (creatorObj.optCleanString("name").ifBlank {
                        post.optCleanString("creatorName").ifBlank {
                            post.optCleanString("creator_name").ifBlank { post.optCleanString("username") }
                        }
                    }).trim()
                    val matchesId = cleanId.isNotEmpty() && postCreatorId.equals(cleanId, ignoreCase = true)
                    val matchesExactName = cleanId.isEmpty() && cleanName.isNotEmpty() &&
                        postCreatorName.equals(cleanName, ignoreCase = true)
                    if (!matchesId && !matchesExactName) {
                        continue
                    }
                }
                parsePostObject(post)?.let { items.add(it) }
            }
            if (items.isNotEmpty()) {
                creatorMediaCache.put(cacheKey, items)
            }
            items
        }
    }

    internal fun parseTimestampMillis(post: JSONObject): Long {
        val candidateKeys = listOf("published", "publishedAt", "added", "createdAt", "imported")
        for (key in candidateKeys) {
            if (!post.has(key) || post.isNull(key)) continue
            val raw = post.opt(key)
            when (raw) {
                is Number -> {
                    val value = raw.toLong()
                    if (value > 0L) {
                        // Unix epoch seconds (< 10^11) -> convert to millis
                        return if (value < 100_000_000_000L) value * 1000L else value
                    }
                }
                is String -> {
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) continue
                    trimmed.toLongOrNull()?.let { numeric ->
                        if (numeric > 0L) {
                            return if (numeric < 100_000_000_000L) numeric * 1000L else numeric
                        }
                    }
                    parseIsoDateMillis(trimmed)?.let { if (it > 0L) return it }
                }
            }
        }
        return 0L
    }

    private fun parseIsoDateMillis(value: String): Long? {
        val formatters = isoDateFormatters.get() ?: return null
        for (sdf in formatters) {
            try {
                val parsed = sdf.parse(value)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return null
    }

    internal fun parsePostObject(post: JSONObject): OnlyhavenMediaItem? {
        val postId = post.optCleanString("id")
        val caption = post.optCleanString("captionText").takeIf { it.isNotBlank() }
        val publishedAtMillis = parseTimestampMillis(post)
        val attachments = post.optJSONArray("attachments") ?: return null
        val postMediaList = mutableListOf<OnlyhavenMediaItem>()

        for (j in 0 until attachments.length()) {
            val att = attachments.optJSONObject(j) ?: continue
            val isLocked = att.optBoolean("locked", false)
            if (isLocked) continue

            val sha256 = att.optCleanString("sha256")
            if (sha256.isEmpty()) continue

            val attId = att.optCleanString("id").ifEmpty { "${postId}_$j" }
            val rawKind = att.optCleanString("kind").trim().lowercase(Locale.US)
            val rawMime = att.optCleanString("mimeType").trim()
            val originalFilename = att.optCleanString("originalFilename")
            val kind = when {
                rawKind == "video" || rawMime.startsWith("video/", ignoreCase = true) ||
                    originalFilename.endsWith(".mp4", ignoreCase = true) ||
                    originalFilename.endsWith(".webm", ignoreCase = true) ||
                    originalFilename.endsWith(".mov", ignoreCase = true) ||
                    originalFilename.endsWith(".m4v", ignoreCase = true) -> "video"
                rawKind == "gif" || rawMime.contains("gif", ignoreCase = true) ||
                    originalFilename.endsWith(".gif", ignoreCase = true) -> "gif"
                rawKind.isNotEmpty() -> rawKind
                else -> "image"
            }
            val mimeType = rawMime.ifEmpty {
                when (kind) {
                    "video" -> "video/mp4"
                    "gif" -> "image/gif"
                    else -> "image/jpeg"
                }
            }
            val width = att.optInt("width", 0).coerceAtLeast(0)
            val height = att.optInt("height", 0).coerceAtLeast(0)
            val durationMs = if (att.has("durationMs") && !att.isNull("durationMs")) {
                att.optLong("durationMs").takeIf { it > 0L }
            } else null

            val explicitThumb = att.optCleanString("thumbnailUrl")
                .ifBlank { att.optCleanString("thumbnail") }
                .trim()
            val thumbUrl = normalizeMediaUrl(
                explicitThumb.ifBlank { "$IMG_BASE/thumbnail/$sha256/preview.webp" }
            )
            val ext = when {
                mimeType.contains("png", ignoreCase = true) || originalFilename.endsWith(".png", ignoreCase = true) -> "png"
                mimeType.contains("webp", ignoreCase = true) || originalFilename.endsWith(".webp", ignoreCase = true) -> "webp"
                mimeType.contains("gif", ignoreCase = true) || originalFilename.endsWith(".gif", ignoreCase = true) -> "gif"
                else -> "jpg"
            }
            val variantName = run {
                val varArr = if (att.has("variants") && !att.isNull("variants")) att.optJSONArray("variants") else null
                if (varArr != null && varArr.length() > 0) {
                    val candidates = buildList {
                        for (k in 0 until varArr.length()) {
                            val entry = varArr.opt(k)
                            val candidate = when (entry) {
                                is JSONObject -> entry.optCleanString("name").ifBlank { entry.optCleanString("filename") }
                                is String -> entry.trim().takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()
                                else -> ""
                            }.trim()
                            if (candidate.isNotEmpty()) add(candidate)
                        }
                    }
                    if (kind == "video") {
                        val videoExts = listOf(".mp4", ".webm", ".mov", ".m4v", ".mkv", ".m3u8")
                        val imageExts = listOf(".jpg", ".jpeg", ".png", ".webp", ".gif")
                        fun isVideoCandidate(name: String): Boolean {
                            val cleanPath = name.substringBefore('?').lowercase(Locale.US)
                            return videoExts.any { cleanPath.endsWith(it) }
                        }
                        fun isImageCandidate(name: String): Boolean {
                            val cleanPath = name.substringBefore('?').lowercase(Locale.US)
                            return imageExts.any { cleanPath.endsWith(it) }
                        }
                        candidates.firstOrNull { it.startsWith("original", ignoreCase = true) && isVideoCandidate(it) }
                            ?: candidates.firstOrNull { isVideoCandidate(it) }
                            ?: candidates.firstOrNull { it.startsWith("original", ignoreCase = true) && !isImageCandidate(it) }
                            ?: ""
                    } else {
                        candidates.firstOrNull { it.startsWith("original", ignoreCase = true) }
                            ?: candidates.firstOrNull().orEmpty()
                    }
                } else ""
            }

            val rawOrigUrl = when {
                variantName.startsWith("http://", ignoreCase = true) || variantName.startsWith("https://", ignoreCase = true) -> variantName
                variantName.isNotBlank() -> "$MEDIA_BASE/$sha256/${variantName.trimStart('/')}"
                kind == "video" -> "$MEDIA_BASE/$sha256/original.mp4"
                else -> "$MEDIA_BASE/$sha256/original.$ext"
            }
            val origUrl = normalizeMediaUrl(rawOrigUrl)

            postMediaList.add(
                OnlyhavenMediaItem(
                    id = attId,
                    sha256 = sha256,
                    kind = kind,
                    mimeType = mimeType,
                    originalFilename = originalFilename,
                    width = width,
                    height = height,
                    durationMs = durationMs,
                    thumbnailUrl = thumbUrl,
                    originalUrl = origUrl,
                    postCaption = caption,
                    postId = postId,
                    publishedAt = publishedAtMillis
                )
            )
        }

        if (postMediaList.isEmpty()) return null
        val cover = postMediaList.first()
        return cover.copy(postAttachments = postMediaList)
    }
}
