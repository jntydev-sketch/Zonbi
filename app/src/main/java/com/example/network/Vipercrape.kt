package com.example.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.FormBody
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.IOException
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min

data class ViperPhotosetItem(
    val thumbnailUrl: String,
    val originalUrl: String
)

data class ViperPhotosetResult(
    val images: List<String>,
    val thumbnails: List<String>,
    val items: List<ViperPhotosetItem>,
    val threadUrl: String,
    val matchedThreadTitle: String
)

internal data class JavTrailersPageData(
    val videoId: String,
    val pageUrl: String,
    val html: String,
    val photosetItems: List<ViperPhotosetItem>,
    val dmmCids: List<String>,
    val hasTrailerSignal: Boolean,
    val cachedAtMs: Long = System.currentTimeMillis()
)

/**
 * Vipercrape: High-speed ViperGirls (`viper.to`) Photoset Extractor.
 * Searches directly inside the official Photo Sets forums:
 *   - 304: Hardcore Photo Sets (+ 238: Hardcore Photo Sets Archive)
 *   - 305: Lesbian Photo Sets  (+ 239: Lesbian Photo Sets Archive)
 * using vBulletin 4's `vBForum:Post` (`contenttypeid=1`) forum-scoped search without per-user restrictions.
 */
object Vipercrape {
    private const val VIPER_PRIMARY_BASE_URL = "https://viper.to"
    private const val VIPER_MIRROR_BASE_URL = "https://vipergirls.to"
    private val VIPER_BASE_URLS = listOf(VIPER_PRIMARY_BASE_URL, VIPER_MIRROR_BASE_URL)
    @Volatile
    private var activeViperBaseUrl: String = VIPER_PRIMARY_BASE_URL
    private val VIPER_UA = NetworkClient.DEFAULT_BROWSER_UA

    // Forum IDs for Hardcore Photo Sets and Lesbian Photo Sets (plus their official archives)
    private val PHOTOSET_FORUM_IDS = listOf(
        "304", // Hardcore Photo Sets
        "305", // Lesbian Photo Sets
        "238", // Hardcore Photo Sets (Archive)
        "239"  // Lesbian Photo Sets (Archive)
    )

    private const val MAX_MEMORY_CACHE_ENTRIES = 160
    private const val QUERY_CACHE_TTL_MS = 15 * 60 * 1000L

    private data class CachedForumHits(
        val hits: List<ForumThreadHit>,
        val cachedAtMs: Long = System.currentTimeMillis()
    )

    private val resultCache = ConcurrentHashMap<String, ViperPhotosetResult>()
    private val queryHitsCache = ConcurrentHashMap<String, CachedForumHits>()
    private val javTrailersPageCache = ConcurrentHashMap<String, JavTrailersPageData>()
    private val inFlightJavTrailersPages = HashMap<String, Deferred<JavTrailersPageData?>>()
    private val javTrailersFetchLock = Any()
    private val javTrailersScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeSearchLock = Any()
    private var activeSceneId: String? = null
    private var activeSceneKey: String? = null
    private var activeJob: Job? = null
    private val inFlightViperSearches = ConcurrentHashMap<String, Deferred<ViperPhotosetResult?>>()
    private val searchRateMutex = Mutex()
    @Volatile
    private var lastSearchTimestampMs: Long = 0L
    @Volatile
    private var effectiveFloodIntervalMs: Long = 3200L

    private val viperDispatcher: Dispatcher by lazy {
        Dispatcher().apply {
            maxRequests = 24
            maxRequestsPerHost = 12
        }
    }

    private val noRedirectClient by lazy {
        NetworkClient.okHttpClient.newBuilder()
            .dispatcher(viperDispatcher)
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(16, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val isolatedGetClient by lazy {
        NetworkClient.okHttpClient.newBuilder()
            .dispatcher(viperDispatcher)
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(16, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun prewarmConnection() {
        try {
            val req = Request.Builder()
                .url(activeViperBaseUrl)
                .head()
                .header("User-Agent", VIPER_UA)
                .build()
            isolatedGetClient.newCall(req).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) = Unit
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    response.close()
                }
            })
        } catch (_: Exception) {
        }
    }

    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "from", "her", "his", "all", "out", "you",
        "was", "were", "our", "a", "an", "to", "in", "on", "at", "of", "by", "is", "it", "its",
        "into", "up", "their", "lets", "let", "s", "how", "much", "can", "must", "also",
        "she", "him", "they", "them", "has", "had", "have", "been", "will", "would", "could", "should",
        "some", "over", "than", "what", "when", "where", "why", "who", "this", "that", "get", "gets", "got"
    )

    private val MONTHS_FULL = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )
    private val MONTHS_SHORT = listOf(
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    )

    /**
     * Converts an original full-resolution ViperGirls image host URL into its lightweight thumbnail URL.
     */
    fun getThumbnailUrl(originalUrl: String): String {
        val url = normalizeImageHostUrl(originalUrl)
        if (url.isEmpty()) return url

        if (url.contains("vipr.im/i/", ignoreCase = true)) {
            return url.replace(Regex("vipr\\.im/i/", RegexOption.IGNORE_CASE), "vipr.im/th/")
        }

        if (url.contains("imx.to/", ignoreCase = true)) {
            return url
                .replace(Regex("(//[^/]*imx\\.to)/(u/)?i/", RegexOption.IGNORE_CASE), "$1/$2t/")
        }

        if (url.contains("pixhost.", ignoreCase = true)) {
            return url
                .replace(Regex("//img(\\d+)\\.pixhost\\.(to|icu|cc|org)/images/", RegexOption.IGNORE_CASE), "//t$1.pixhost.$2/thumbs/")
        }

        if (url.contains("imgbox.com/", ignoreCase = true)) {
            return url
                .replace(Regex("//images(\\d*)\\.imgbox\\.com/", RegexOption.IGNORE_CASE), "//thumbs$1.imgbox.com/")
                .replace("_o.", "_t.")
        }

        if (url.contains("turboimagehost.com/p/", ignoreCase = true)) {
            return url.replace(Regex("turboimagehost\\.com/p/", RegexOption.IGNORE_CASE), "turboimagehost.com/t/")
        }

        if (url.contains("i.postimg.cc/", ignoreCase = true)) {
            return url.replace(Regex("//i\\.postimg\\.cc/", RegexOption.IGNORE_CASE), "//t.postimg.cc/")
        }

        if (url.contains("acidimg.cc/upload/big/", ignoreCase = true)) {
            return url.replace(Regex("acidimg\\.cc/upload/big/", RegexOption.IGNORE_CASE), "acidimg.cc/upload/small/")
        }

        if (url.contains("pics.dmm.co.jp/", ignoreCase = true)) {
            return url.replace(Regex("jp-(\\d+)\\.jpg$", RegexOption.IGNORE_CASE), "-$1.jpg")
        }

        return url
    }

    /**
     * Converts a ViperGirls or DMM thumbnail URL into its full-resolution original HD image URL.
     */
    fun getOriginalUrl(thumbnailUrl: String): String {
        val url = normalizeImageHostUrl(thumbnailUrl)
        if (url.isEmpty()) return url

        if (url.contains("vipr.im/th/", ignoreCase = true)) {
            return url.replace(Regex("vipr\\.im/th/", RegexOption.IGNORE_CASE), "vipr.im/i/")
        }

        if (url.contains("imx.to/", ignoreCase = true)) {
            return url
                .replace(Regex("(//[^/]*imx\\.to)/(u/)?t/", RegexOption.IGNORE_CASE), "$1/$2i/")
        }

        if (url.contains("pixhost.", ignoreCase = true)) {
            return url
                .replace(Regex("//t(\\d+)\\.pixhost\\.(to|icu|cc|org)/thumbs/", RegexOption.IGNORE_CASE), "//img$1.pixhost.$2/images/")
        }

        if (url.contains("imgbox.com/", ignoreCase = true)) {
            return url
                .replace(Regex("//thumbs(\\d*)\\.imgbox\\.com/", RegexOption.IGNORE_CASE), "//images$1.imgbox.com/")
                .replace("_t.", "_o.")
        }

        if (url.contains("turboimagehost.com/t/", ignoreCase = true)) {
            return url.replace(Regex("turboimagehost\\.com/t/", RegexOption.IGNORE_CASE), "turboimagehost.com/p/")
        }

        if (url.contains("t.postimg.cc/", ignoreCase = true)) {
            return url.replace(Regex("//t\\.postimg\\.cc/", RegexOption.IGNORE_CASE), "//i.postimg.cc/")
        }

        if (url.contains("acidimg.cc/upload/small/", ignoreCase = true)) {
            return url.replace(Regex("acidimg\\.cc/upload/small/", RegexOption.IGNORE_CASE), "acidimg.cc/upload/big/")
        }

        if (url.contains("pics.dmm.co.jp/", ignoreCase = true)) {
            return url.replace(Regex("(?<!jp)-(\\d+)\\.jpg$", RegexOption.IGNORE_CASE), "jp-$1.jpg")
        }

        return url
    }

    private fun normalizeImageHostUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val withScheme = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
        if (withScheme.startsWith("http://", ignoreCase = true)) {
            val lower = withScheme.lowercase(Locale.US)
            val supportsHttps = lower.contains("imx.to/") ||
                lower.contains("vipr.im/") ||
                lower.contains("pixhost.") ||
                lower.contains("imgbox.com/") ||
                lower.contains("postimg.cc/") ||
                lower.contains("turboimagehost.com/") ||
                lower.contains("acidimg.cc/") ||
                lower.contains("pics.dmm.co.jp/")
            if (supportsHttps) {
                return "https://" + withScheme.substring(7)
            }
        }
        return withScheme
    }

    private fun foldDiacritics(input: String): String {
        if (input.isEmpty()) return ""
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
    }

    private fun cleanActorInputName(name: String): String {
        return foldDiacritics(name)
            .replace(Regex("\\s*\\([^)]*\\)"), "")
            .replace(Regex("\\s*\\[[^]]*\\]"), "")
            .trim()
    }

    private fun extractTargetPerformers(scene: StashScene): List<StashPerformer> {
        val combined = (scene.femalePerformers + scene.allPerformers)
            .filter { it.name.isNotBlank() }
            .distinctBy { cleanActorInputName(it.name).lowercase(Locale.US) }

        val explicitFemales = combined.filter { it.gender.equals("FEMALE", ignoreCase = true) }
        if (explicitFemales.isNotEmpty()) return explicitFemales

        val nonMales = combined.filter {
            !it.gender.equals("MALE", ignoreCase = true) &&
                !it.gender.equals("TRANSGENDER_MALE", ignoreCase = true)
        }
        return if (nonMales.isNotEmpty()) nonMales else combined
    }

    private fun buildCacheKey(scene: StashScene): String {
        val performers = extractTargetPerformers(scene)
            .map { cleanActorInputName(it.name).lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .joinToString(",")
        val codePart = scene.code?.trim()?.lowercase(Locale.US).orEmpty()
        return "${scene.id.trim()}|$codePart|${scene.title.trim().lowercase(Locale.US)}|${scene.studioName?.trim()?.lowercase(Locale.US).orEmpty()}|${scene.date?.trim().orEmpty()}|$performers"
    }

    fun applyJavPhotosetQuality(
        result: ViperPhotosetResult,
        preferOriginalDirect: Boolean
    ): ViperPhotosetResult {
        if (!preferOriginalDirect) return result
        val upgradedItems = result.items.map { item ->
            val directOriginal = getOriginalUrl(item.originalUrl.ifBlank { item.thumbnailUrl })
            item.copy(
                thumbnailUrl = directOriginal,
                originalUrl = directOriginal
            )
        }
        return result.copy(
            items = upgradedItems,
            images = upgradedItems.map { it.originalUrl },
            thumbnails = upgradedItems.map { it.thumbnailUrl }
        )
    }

    fun getCachedPhotosetForScene(
        scene: StashScene,
        preferOriginalDirect: Boolean = false
    ): ViperPhotosetResult? {
        val cached = resultCache[buildCacheKey(scene)] ?: resultCache[scene.id.trim()] ?: return null
        return if (preferOriginalDirect && StashDbApiService.isJavScene(scene)) {
            applyJavPhotosetQuality(cached, preferOriginalDirect = true)
        } else {
            cached
        }
    }

    /**
     * Clears cached ViperGirls/JavTrailers photoset entries referencing any of the given
     * performer names so renaming an actor immediately takes effect on subsequent lookups.
     */
    fun invalidateCacheForActorNames(vararg names: String) {
        val needles = names
            .map { cleanActorInputName(it).lowercase(Locale.US) }
            .filter { it.length >= 2 }
            .toSet()
        if (needles.isEmpty()) return

        val removedResults = HashSet<ViperPhotosetResult>()
        val removedIds = HashSet<String>()
        resultCache.entries.removeIf { (key, value) ->
            val performersPart = key.substringAfterLast('|', missingDelimiterValue = "")
            val hit = performersPart.split(',').any { it in needles }
            if (hit) {
                removedResults.add(value)
                val sceneIdPart = key.substringBefore('|').trim()
                if (sceneIdPart.isNotEmpty()) removedIds.add(sceneIdPart)
            }
            hit
        }
        if (removedResults.isNotEmpty() || removedIds.isNotEmpty()) {
            resultCache.entries.removeIf { (key, value) ->
                key in removedIds || value in removedResults
            }
        }
        queryHitsCache.entries.removeIf { (queryKey, _) ->
            val qLower = queryKey.lowercase(Locale.US)
            needles.any { qLower.contains(it) }
        }
    }

    suspend fun extractPhotosetForScene(
        scene: StashScene,
        preferOriginalDirect: Boolean = false
    ): ViperPhotosetResult? = withContext(Dispatchers.IO) {
        val key = buildCacheKey(scene)
        val trimmedId = scene.id.trim()
        val isJav = StashDbApiService.isJavScene(scene)
        resultCache[key]?.let { cached ->
            return@withContext if (isJav) applyJavPhotosetQuality(cached, preferOriginalDirect) else cached
        }
        if (trimmedId.isNotEmpty()) {
            resultCache[trimmedId]?.let { cached ->
                return@withContext if (isJav) applyJavPhotosetQuality(cached, preferOriginalDirect) else cached
            }
        }

        // Coalesce concurrent requests for the exact same scene instead of racing or cancelling each other.
        inFlightViperSearches[key]?.takeIf { it.isActive }?.let { existingDeferred ->
            val shared = existingDeferred.await()
            return@withContext if (shared != null && isJav) {
                applyJavPhotosetQuality(shared, preferOriginalDirect)
            } else {
                shared
            }
        }

        val currentJob = currentCoroutineContext()[Job]
        val jobToCancel = synchronized(activeSearchLock) {
            val prevJob = activeJob
            val isDifferentScene = prevJob != null &&
                prevJob !== currentJob &&
                (activeSceneKey != key || (trimmedId.isNotEmpty() && activeSceneId != trimmedId))
            activeSceneId = trimmedId
            activeSceneKey = key
            activeJob = currentJob
            if (isDifferentScene) prevJob else null
        }

        if (jobToCancel != null && jobToCancel.isActive) {
            jobToCancel.cancel(CancellationException("Superseded by scene $trimmedId"))
            withTimeoutOrNull(350L) {
                jobToCancel.cancelAndJoin()
            }
        }

        val searchDeferred = javTrailersScope.async {
            // Strict routing: JAV scenes (from JAVStash or StashDB) use JavTrailers + DMM ONLY and never touch ViperGirls
            val extracted = if (isJav) {
                extractJavTrailersPhotosetForScene(
                    scene = scene,
                    preferOriginalDirect = preferOriginalDirect
                )
            } else {
                val performers = extractTargetPerformers(scene)
                val actorNames = performers
                    .map { cleanActorInputName(it.name) }
                    .filter { it.isNotBlank() }

                val studioName = scene.studioName?.takeIf { it.isNotBlank() }
                    ?: scene.parentStudioName?.takeIf { it.isNotBlank() }
                    ?: ""
                val parentStudioName = scene.parentStudioName?.takeIf { it.isNotBlank() }.orEmpty()

                val directViperUrls = scene.sceneUrls.mapNotNull { u ->
                    val raw = u.url.trim()
                    if (raw.contains("viper.to/threads/", ignoreCase = true) ||
                        raw.contains("vipergirls.to/threads/", ignoreCase = true)
                    ) {
                        val normalizedBase = activeViperBaseUrl
                        raw.replace(Regex("https?://(?:www\\.)?(?:viper|vipergirls)\\.to", RegexOption.IGNORE_CASE), normalizedBase)
                    } else {
                        null
                    }
                }.distinct()

                if (directViperUrls.isNotEmpty()) {
                    coroutineScope {
                        directViperUrls.take(2).map { directUrl ->
                            async { extractFromDirectThreadUrl(directUrl) }
                        }.awaitAll().firstOrNull { it != null && it.items.isNotEmpty() }
                    } ?: searchAndExtractInPhotoSetForums(
                        title = scene.title,
                        actors = actorNames,
                        studio = studioName,
                        date = scene.date.orEmpty(),
                        parentStudio = parentStudioName
                    )
                } else {
                    searchAndExtractInPhotoSetForums(
                        title = scene.title,
                        actors = actorNames,
                        studio = studioName,
                        date = scene.date.orEmpty(),
                        parentStudio = parentStudioName
                    )
                }
            }

            if (extracted != null && extracted.items.isNotEmpty()) {
                if (resultCache.size >= MAX_MEMORY_CACHE_ENTRIES) {
                    resultCache.clear()
                }
                resultCache[key] = extracted
                if (trimmedId.isNotEmpty()) {
                    resultCache[trimmedId] = extracted
                }
                extracted
            } else {
                null
            }
        }
        inFlightViperSearches[key] = searchDeferred

        try {
            val result = searchDeferred.await()
            if (result != null && isJav) {
                applyJavPhotosetQuality(result, preferOriginalDirect)
            } else {
                result
            }
        } catch (ce: CancellationException) {
            searchDeferred.cancel(ce)
            throw ce
        } catch (_: Exception) {
            null
        } finally {
            inFlightViperSearches.remove(key, searchDeferred)
            synchronized(activeSearchLock) {
                if (activeJob === currentJob) {
                    activeJob = null
                    activeSceneKey = null
                    activeSceneId = null
                }
            }
        }
    }

    private val JAV_STANDARD_CODE_PARTS_REGEX = Regex("""^(\d*[A-Za-z]+)-?(\d+[A-Za-z]?)$""")
    private val JAVTRAILERS_VIDEO_URL_REGEX = Regex("""javtrailers\.com/video/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val DMM_GALLERY_STRICT_REGEX = Regex(
        """https://pics\.dmm\.co\.jp/(?:digital/video|mono/movie/adult)/([a-z0-9_]+)/\1-(?:jp-)?\d+\.jpg""",
        RegexOption.IGNORE_CASE
    )
    private val DMM_GALLERY_FALLBACK_REGEX = Regex(
        """https://pics\.dmm\.co\.jp/(?:digital/video|mono/movie/adult)/[a-z0-9_]+/[a-z0-9_]+-(?:jp-)?\d+\.jpg""",
        RegexOption.IGNORE_CASE
    )
    private val DMM_CID_FROM_HTML_REGEX = Regex(
        """(?:pics\.dmm\.co\.jp/(?:digital/video|mono/movie/adult)|litevideo/freepv/[a-z0-9]/[a-z0-9]+)/([a-z0-9_]+)/""",
        RegexOption.IGNORE_CASE
    )
    private val DMM_IMAGE_NUM_SUFFIX_REGEX = Regex("""-(\d+)\.jpg$""", RegexOption.IGNORE_CASE)

    internal fun buildJavTrailersLookupCandidates(scene: StashScene): Pair<List<String>, List<String>> {
        val javCode = StashDbApiService.extractStrictJavCode(scene)
            ?: if (scene.isJavStash) StashDbApiService.extractJavCode(scene.code, scene.title) else null

        val possibleIds = LinkedHashSet<String>()
        val dmmPrimaryCandidates = LinkedHashSet<String>()

        // 1. Direct javtrailers.com/video/{id} links in scene URLs if present
        val allSceneUrls = scene.sceneUrls.map { it.url } + listOfNotNull(scene.studioUrl, scene.coverUrl)
        for (u in allSceneUrls) {
            JAVTRAILERS_VIDEO_URL_REGEX.find(u)?.groupValues?.getOrNull(1)?.trim()?.lowercase(Locale.US)?.let { id ->
                if (id.isNotEmpty()) possibleIds.add(id)
            }
        }

        // 2. Build exact possibleIds from JAV studio code (e.g. SONE-248 -> sone00248, sone248, 1sone00248, 1sone248)
        if (!javCode.isNullOrBlank()) {
            val cleanCode = javCode.trim().replace(Regex("[_\\s]+"), "-")
            val match = JAV_STANDARD_CODE_PARTS_REGEX.find(cleanCode)
            if (match != null) {
                val prefix = match.groupValues[1].lowercase(Locale.US)
                val numPart = match.groupValues[2].lowercase(Locale.US)
                val digits = numPart.takeWhile { it.isDigit() }
                val suffix = numPart.dropWhile { it.isDigit() }
                if (digits.isNotEmpty()) {
                    val padded5 = digits.padStart(5, '0') + suffix
                    val rawNum = digits.trimStart('0').ifEmpty { "0" }
                    val rawPadded5 = rawNum.padStart(5, '0') + suffix
                    val rawUnpadded = rawNum + suffix

                    val primaryId = "$prefix$padded5"
                    possibleIds.add(primaryId)
                    possibleIds.add("$prefix$numPart")
                    possibleIds.add("1$prefix$padded5")
                    possibleIds.add("1$prefix$numPart")
                    possibleIds.add("$prefix$rawPadded5")
                    possibleIds.add("$prefix$rawUnpadded")
                    possibleIds.add("1$prefix$rawPadded5")
                    possibleIds.add("1$prefix$rawUnpadded")

                    dmmPrimaryCandidates.add(primaryId)
                    dmmPrimaryCandidates.add("1$prefix$padded5")
                    dmmPrimaryCandidates.add("$prefix$rawPadded5")
                    dmmPrimaryCandidates.add("1$prefix$rawPadded5")
                    dmmPrimaryCandidates.add("$prefix$numPart")
                }
            }
        }

        // 3. Also include any explicit content IDs found in scene URLs / DMM cover URL
        for (cid in extractJavContentIds(scene)) {
            possibleIds.add(cid)
            dmmPrimaryCandidates.add(cid)
        }

        return possibleIds.toList() to dmmPrimaryCandidates.toList()
    }

    /**
     * Fetches (or returns cached / in-flight) JavTrailers page data once per scene so both
     * Photoset gallery extraction and Trailer extraction share a single HTTP fetch.
     */
    internal suspend fun getOrFetchJavTrailersPage(scene: StashScene): JavTrailersPageData? {
        val (possibleIds, _) = buildJavTrailersLookupCandidates(scene)
        if (possibleIds.isEmpty()) return null

        val javCode = StashDbApiService.extractStrictJavCode(scene)
            ?: if (scene.isJavStash) StashDbApiService.extractJavCode(scene.code, scene.title) else null
        val dedupKey = javCode?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
            ?: possibleIds.firstOrNull()?.lowercase(Locale.US)
            ?: scene.id.trim()
        val sceneIdKey = scene.id.trim().takeIf { it.isNotEmpty() }?.let { "scene:$it" }

        val now = System.currentTimeMillis()
        (javTrailersPageCache[dedupKey] ?: sceneIdKey?.let { javTrailersPageCache[it] })?.let { cached ->
            if (now - cached.cachedAtMs < QUERY_CACHE_TTL_MS) {
                return cached
            }
            javTrailersPageCache.remove(dedupKey)
        }

        val deferred = synchronized(javTrailersFetchLock) {
            inFlightJavTrailersPages[dedupKey] ?: javTrailersScope.async {
                try {
                    val candidates = possibleIds.take(6)
                    val fetchedPages = coroutineScope {
                        candidates.map { videoId ->
                            async { fetchSingleJavTrailersPage(videoId) }
                        }.awaitAll().filterNotNull()
                    }
                    val winner = fetchedPages.firstOrNull { it.photosetItems.isNotEmpty() && it.hasTrailerSignal }
                        ?: fetchedPages.firstOrNull { it.photosetItems.isNotEmpty() }
                        ?: fetchedPages.firstOrNull()

                    if (winner != null) {
                        if (javTrailersPageCache.size >= 100) {
                            javTrailersPageCache.clear()
                        }
                        javTrailersPageCache[dedupKey] = winner
                        if (sceneIdKey != null) {
                            javTrailersPageCache[sceneIdKey] = winner
                        }
                    }
                    winner
                } finally {
                    synchronized(javTrailersFetchLock) {
                        inFlightJavTrailersPages.remove(dedupKey)
                    }
                }
            }.also { created ->
                inFlightJavTrailersPages[dedupKey] = created
            }
        }

        return deferred.await()
    }

    /**
     * Port of Webt's `/api/scrape/javtrailers-gallery` endpoint:
     * 1. Extracts the JAV code & candidate content IDs (`possibleIds`).
     * 2. Reuses the shared `getOrFetchJavTrailersPage` fetch (also used by Trailer extraction) to extract DMM gallery images.
     * 3. Falls back to Direct Zero-Scraping DMM HTTP HEAD probing (`pics.dmm.co.jp/digital/video/{cid}/{cid}jp-{1..12}.jpg`).
     */
    suspend fun extractJavTrailersPhotosetForScene(
        scene: StashScene,
        preferOriginalDirect: Boolean = false
    ): ViperPhotosetResult? = withContext(Dispatchers.IO) {
        val javCode = StashDbApiService.extractStrictJavCode(scene)
            ?: if (scene.isJavStash) StashDbApiService.extractJavCode(scene.code, scene.title) else null

        val (possibleIds, dmmPrimaryCandidates) = buildJavTrailersLookupCandidates(scene)
        if (possibleIds.isEmpty() && dmmPrimaryCandidates.isEmpty()) {
            return@withContext null
        }

        val displayLabel = javCode ?: scene.title.ifBlank { "JAV Photoset" }

        // Step 1: Shared JavTrailers page fetch (deduplicated with JAV trailer extraction)
        val sharedPage = getOrFetchJavTrailersPage(scene)
        if (sharedPage != null && sharedPage.photosetItems.isNotEmpty()) {
            val resolvedItems = if (preferOriginalDirect) {
                sharedPage.photosetItems.map { item ->
                    val directOriginal = getOriginalUrl(item.originalUrl.ifBlank { item.thumbnailUrl })
                    item.copy(thumbnailUrl = directOriginal, originalUrl = directOriginal)
                }
            } else {
                sharedPage.photosetItems
            }
            return@withContext buildResult(
                items = resolvedItems,
                threadUrl = sharedPage.pageUrl,
                matchedThreadTitle = displayLabel
            )
        }

        // Step 2: Direct Zero-Scraping DMM Probe Fallback (pics.dmm.co.jp/digital/video/{cid}/{cid}jp-{1..12}.jpg)
        val probeCandidates = dmmPrimaryCandidates.take(5)
        if (probeCandidates.isNotEmpty()) {
            val verifiedCid = coroutineScope {
                probeCandidates.map { cid ->
                    async {
                        val firstUrl = "https://pics.dmm.co.jp/digital/video/$cid/${cid}jp-1.jpg"
                        if (probeDmmGalleryImageExists(firstUrl, timeoutMs = 2500L)) cid else null
                    }
                }.awaitAll().firstOrNull { it != null }
            }

            if (verifiedCid != null) {
                val probedNumbers = coroutineScope {
                    (2..12).map { imgNum ->
                        async {
                            val imgUrl = "https://pics.dmm.co.jp/digital/video/$verifiedCid/${verifiedCid}jp-$imgNum.jpg"
                            if (probeDmmGalleryImageExists(imgUrl, timeoutMs = 2000L)) imgNum else null
                        }
                    }.awaitAll().filterNotNull().sorted()
                }

                val allNums = listOf(1) + probedNumbers
                val items = allNums.map { num ->
                    val originalUrl = "https://pics.dmm.co.jp/digital/video/$verifiedCid/${verifiedCid}jp-$num.jpg"
                    val thumbUrl = if (preferOriginalDirect) {
                        originalUrl
                    } else {
                        "https://pics.dmm.co.jp/digital/video/$verifiedCid/$verifiedCid-$num.jpg"
                    }
                    ViperPhotosetItem(
                        thumbnailUrl = thumbUrl,
                        originalUrl = originalUrl
                    )
                }

                if (items.isNotEmpty()) {
                    return@withContext buildResult(
                        items = items,
                        threadUrl = "https://pics.dmm.co.jp/digital/video/$verifiedCid/",
                        matchedThreadTitle = displayLabel
                    )
                }
            }
        }

        null
    }

    private fun parseDmmGalleryItemsFromHtml(html: String): List<ViperPhotosetItem> {
        val rawMatches = DMM_GALLERY_STRICT_REGEX.findAll(html).map { it.value }.toList()
            .ifEmpty { DMM_GALLERY_FALLBACK_REGEX.findAll(html).map { it.value }.toList() }

        if (rawMatches.isEmpty()) return emptyList()

        val uniqueUrls = rawMatches
            .map { it.trim() }
            .filter { !it.contains("now_printing", ignoreCase = true) }
            .distinctBy { getOriginalUrl(it).lowercase(Locale.US) }
            .sortedBy { url ->
                DMM_IMAGE_NUM_SUFFIX_REGEX.find(url)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            }

        return uniqueUrls.map { url ->
            ViperPhotosetItem(
                thumbnailUrl = getThumbnailUrl(url),
                originalUrl = getOriginalUrl(url)
            )
        }
    }

    private fun extractDmmCidsFromHtml(html: String): List<String> {
        val normalized = html.replace("\\/", "/")
        return DMM_CID_FROM_HTML_REGEX.findAll(normalized)
            .mapNotNull { it.groupValues.getOrNull(1)?.trim()?.lowercase(Locale.US) }
            .filter { it.length >= 5 }
            .distinct()
            .toList()
    }

    private suspend fun fetchSingleJavTrailersPage(videoId: String): JavTrailersPageData? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(4500L) {
            try {
                val targetUrl = "https://javtrailers.com/video/$videoId"
                val req = Request.Builder()
                    .url(targetUrl)
                    .header("User-Agent", VIPER_UA)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Referer", "https://javtrailers.com/")
                    .build()

                isolatedGetClient.newCall(req).await().use { resp ->
                    if (!resp.isSuccessful) return@withTimeoutOrNull null
                    val finalUrl = resp.request.url.toString()
                    if (!finalUrl.contains("/video/", ignoreCase = true)) {
                        return@withTimeoutOrNull null
                    }
                    val html = resp.body?.string().orEmpty()
                    if (html.isBlank()) return@withTimeoutOrNull null

                    val items = parseDmmGalleryItemsFromHtml(html)
                    val dmmCids = extractDmmCidsFromHtml(html)
                    val lower = html.lowercase(Locale.US)
                    val hasTrailerSignal = lower.contains("<video") ||
                        lower.contains(".mp4") ||
                        lower.contains(".m3u8") ||
                        lower.contains("litevideo/freepv") ||
                        lower.contains("og:video") ||
                        dmmCids.isNotEmpty()

                    if (items.isEmpty() && !hasTrailerSignal && !lower.contains("pics.dmm.co.jp")) {
                        return@withTimeoutOrNull null
                    }

                    JavTrailersPageData(
                        videoId = videoId,
                        pageUrl = finalUrl,
                        html = html,
                        photosetItems = items,
                        dmmCids = dmmCids,
                        hasTrailerSignal = hasTrailerSignal
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
        }
    }

    private suspend fun probeDmmGalleryImageExists(url: String, timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        withTimeoutOrNull(timeoutMs) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .head()
                    .header("User-Agent", VIPER_UA)
                    .header("Referer", "https://www.dmm.co.jp/")
                    .build()
                isolatedGetClient.newCall(req).await().use { resp ->
                    if (resp.code != 200) return@use false
                    val finalUrl = resp.request.url.toString().lowercase(Locale.US)
                    if (finalUrl.contains("now_printing") || finalUrl.contains("noimage")) {
                        return@use false
                    }
                    val contentLength = resp.header("Content-Length")?.toLongOrNull()
                    if (contentLength != null && contentLength in 1..3500L) {
                        return@use false
                    }
                    true
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                false
            }
        } ?: false
    }

    internal fun extractJavContentIds(scene: StashScene): List<String> {
        val ids = LinkedHashSet<String>()
        val allUrls = scene.sceneUrls.map { it.url } + listOfNotNull(scene.studioUrl, scene.coverUrl)
        val r18Regex = Regex("""(?:id=|cid=|combined=|/video/|/digital/video/|/mono/movie/adult/)([a-z0-9_]+)""", RegexOption.IGNORE_CASE)
        for (u in allUrls) {
            r18Regex.findAll(u).forEach { m ->
                val cid = m.groupValues[1].trim().lowercase(Locale.US)
                if (cid.length >= 5 && cid != "digital" && cid != "video" && cid != "adult" && cid != "movie") {
                    ids.add(cid)
                }
            }
        }
        val javCode = StashDbApiService.extractStrictJavCode(scene)
            ?: if (scene.isJavStash) StashDbApiService.extractJavCode(scene.code, scene.title) else null
        if (!javCode.isNullOrBlank()) {
            val parts = javCode.lowercase(Locale.US).split("-")
            if (parts.size == 2) {
                val prefix = parts[0]
                val num = parts[1]
                ids.add(prefix + num.padStart(5, '0'))
                ids.add(prefix + num)
            }
        }
        return ids.toList()
    }

    suspend fun extractFromDirectThreadUrl(targetUrl: String): ViperPhotosetResult? = withContext(Dispatchers.IO) {
        val cleanUrl = targetUrl
            .trim()
            .replace(Regex("&highlight=.*"), "")
            .replace(Regex("\\?highlight=.*"), "")
        val baseCandidates = buildBaseUrlOrder()
        for (base in baseCandidates) {
            val candidateUrl = rewriteUrlBase(cleanUrl, base)
            try {
                val html = fetchHtml(
                    url = candidateUrl,
                    baseUrl = base,
                    headers = mapOf(
                        "Referer" to "$base/",
                        "User-Agent" to VIPER_UA
                    )
                )
                val parsed = parsePostImagesFromThreadHtml(html, base)
                if (parsed.items.isNotEmpty()) {
                    activeViperBaseUrl = base
                    return@withContext buildResult(parsed.items, candidateUrl, "")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
            }
        }
        null
    }

    private fun buildBaseUrlOrder(): List<String> {
        val current = activeViperBaseUrl
        return listOf(current) + VIPER_BASE_URLS.filter { it != current }
    }

    private fun rewriteUrlBase(url: String, targetBase: String): String {
        val upgraded = if (url.startsWith("http://", ignoreCase = true) &&
            (url.contains("viper.to", ignoreCase = true) || url.contains("vipergirls.to", ignoreCase = true))
        ) {
            "https://" + url.substring(7)
        } else {
            url
        }
        return upgraded.replace(
            Regex("https?://(?:www\\.)?(?:viper|vipergirls)\\.to", RegexOption.IGNORE_CASE),
            targetBase
        )
    }

    private suspend fun fetchHtml(
        url: String,
        baseUrl: String = activeViperBaseUrl,
        headers: Map<String, String> = emptyMap()
    ): String = withContext(Dispatchers.IO) {
        val safeUrl = rewriteUrlBase(url, baseUrl)
        val reqBuilder = Request.Builder().url(safeUrl)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        isolatedGetClient.newCall(reqBuilder.build()).await().use { resp ->
            if (!resp.isSuccessful && resp.code != 404) {
                throw IOException("HTTP ${resp.code}")
            }
            resp.body?.string().orEmpty()
        }
    }

    private data class ForumThreadHit(
        val rawTitle: String,
        val prefixText: String,
        val href: String,
        val author: String,
        val forumName: String
    )

    private data class ScoredThreadHit(
        val title: String,
        val url: String,
        val author: String,
        val score: Int,
        val actorMatched: Boolean,
        val studioMatched: Boolean,
        val dateMatched: Boolean,
        val matchedTitleWords: Int
    )

    private data class ParsedPostImages(
        val items: List<ViperPhotosetItem>,
        val isValid: Boolean
    )

    private sealed class ForumSearchOutcome {
        data class Success(val hits: List<ForumThreadHit>) : ForumSearchOutcome()
        data object Failed : ForumSearchOutcome()
    }

    suspend fun searchAndExtractInPhotoSetForums(
        title: String,
        actors: List<String>,
        studio: String,
        date: String,
        parentStudio: String = ""
    ): ViperPhotosetResult? = withContext(Dispatchers.IO) {
        val safeTitle = foldDiacritics(title).trim()
        val safeStudio = foldDiacritics(studio).trim()
        val safeParentStudio = foldDiacritics(parentStudio).trim()
        val safeDate = date.trim()

        val allActorNames = mutableListOf<String>()
        for (a in actors) {
            val foldedActor = foldDiacritics(a)
            val parts = foldedActor.split(Regex("\\s*(?:&|and|,|/|\\+|\u0648)\\s*", RegexOption.IGNORE_CASE))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            for (p in parts) {
                if (allActorNames.none { it.equals(p, ignoreCase = true) }) {
                    allActorNames.add(p)
                }
            }
        }

        val actorTokens = allActorNames
            .flatMap { generateActorVariants(it) }
            .flatMap { it.lowercase(Locale.US).split(Regex("\\s+")) }
            .filter { it.length >= 3 }
            .distinct()

        fun isActorWord(word: String): Boolean {
            val wLow = word.lowercase(Locale.US)
            return actorTokens.any { tok ->
                wLow == tok || (abs(wLow.length - tok.length) <= 1 && calcLevenshtein(wLow, tok) <= 1)
            }
        }

        // Extract clean scene title words (excluding stop words and actor name tokens)
        val normalizedTitle = safeTitle
            .replace(Regex("['\u2019]s\\b", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[^a-zA-Z0-9]"), " ")
        val titleSplit = normalizedTitle.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val minWordLen = if (titleSplit.size <= 3) 2 else 3

        val sceneTitleWords = titleSplit
            .filter { w -> w.length >= minWordLen && !STOP_WORDS.contains(w.lowercase(Locale.US)) && !isActorWord(w) }
            .distinctBy { it.lowercase(Locale.US) }

        // Sort distinctive words (longer words first)
        val distinctiveWords = sceneTitleWords.sortedByDescending { it.length }

        val dateTokens = generateDateTokens(safeDate)

        // Studio anchors for matching prefix badges (e.g. [NuruMassage], [LesbianX], [OnlyTarts]) and thread titles
        val studioAnchors = buildSet {
            fun addStudioVariants(s: String) {
                if (s.isBlank()) return
                val compact = s.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
                if (compact.length >= 3) add(compact)
                val stripped = s.replace(Regex("\\b(?:network|official|studios?|media|entertainment|com|xxx)\\b", RegexOption.IGNORE_CASE), "")
                    .lowercase(Locale.US)
                    .replace(Regex("[^a-z0-9]"), "")
                if (stripped.length >= 3) add(stripped)
            }
            addStudioVariants(safeStudio)
            addStudioVariants(safeParentStudio)
        }

        // Build up to 3 progressive queries:
        //   Query 1 (Focused): Primary actor + top 2 title words (or 1 word / studio)
        //   Query 2 (Semi-focused fallback): Primary actor + top 1 title word (when >=2 title words)
        //   Query 3 (Broad): Primary actor alone (cached in RAM for subsequent scenes) or title words fallback
        val queries = linkedSetOf<String>()
        fun addQuery(raw: String) {
            val sanitized = foldDiacritics(raw)
                .replace(Regex("['\u2019]s\\b", RegexOption.IGNORE_CASE), "")
                .replace(Regex("[^a-zA-Z0-9\\s]"), " ")
                .split(Regex("\\s+"))
                .filter { w -> w.length >= 3 && !STOP_WORDS.contains(w.lowercase(Locale.US)) }
                .ifEmpty {
                    foldDiacritics(raw)
                        .replace(Regex("['\u2019]s\\b", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("[^a-zA-Z0-9\\s]"), " ")
                        .split(Regex("\\s+"))
                        .filter { w -> w.length >= 2 && !STOP_WORDS.contains(w.lowercase(Locale.US)) }
                }
                .joinToString(" ")
                .trim()
            if (sanitized.length >= 3) {
                queries.add(sanitized)
            }
        }

        val primaryActor = allActorNames.firstOrNull()
        if (primaryActor != null) {
            when {
                distinctiveWords.size >= 2 -> {
                    addQuery("$primaryActor ${distinctiveWords.take(2).joinToString(" ")}")
                    addQuery("$primaryActor ${distinctiveWords[0]}")
                }
                distinctiveWords.size == 1 -> addQuery("$primaryActor ${distinctiveWords[0]}")
                safeStudio.isNotEmpty() -> addQuery("$primaryActor $safeStudio")
            }
            addQuery(primaryActor)
        }

        if (queries.size < 2 && distinctiveWords.size >= 2) {
            addQuery(distinctiveWords.take(2).joinToString(" "))
        } else if (queries.size < 2 && distinctiveWords.size == 1 && safeStudio.isNotEmpty()) {
            addQuery("$safeStudio ${distinctiveWords[0]}")
        } else if (queries.size < 2 && safeStudio.isNotEmpty() && primaryActor != null) {
            addQuery("$primaryActor $safeStudio")
        }

        val limitedQueries = queries.take(3)
        if (limitedQueries.isEmpty()) return@withContext null

        val candidateMap = LinkedHashMap<String, ScoredThreadHit>()
        var bestCandidate: ScoredThreadHit? = null

        val dateInThreadRegex = Regex(
            "\\b(\\d{1,2}[-./]\\d{1,2}[-./]\\d{2,4}|\\d{4}[-./]\\d{1,2}[-./]\\d{1,2}|(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*[- ,.]*\\d{1,2}[- ,.]*\\d{2,4}|\\d{1,2}[- ,.]*(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*[- ,.]*\\d{2,4})\\b",
            RegexOption.IGNORE_CASE
        )

        fun evaluateHit(hit: ForumThreadHit, baseUrl: String) {
            val forumLower = hit.forumName.lowercase(Locale.US)
            if (forumLower.isNotEmpty() &&
                !forumLower.contains("photo set") &&
                !forumLower.contains("photoset")
            ) {
                return
            }

            val combinedTitle = if (hit.prefixText.isNotEmpty()) {
                "[${hit.prefixText}] ${hit.rawTitle}"
            } else {
                hit.rawTitle
            }

            val cleanTitle = foldDiacritics(hit.rawTitle).lowercase(Locale.US)
                .replace(Regex("[\u2018\u2019`´]"), "'")
                .replace(
                    Regex(
                        "\\b\\d+\\s*(?:pics?|images?|photos?)\\b|\\b\\d+x\\b|\\bx\\d+\\b|\\b\\d+p\\b|\\b\\d+\\s*[*x]\\s*\\d+\\s*(?:px)?\\b|\\bnew!*\\b",
                        RegexOption.IGNORE_CASE
                    ),
                    " "
                )
            val cleanTitleAlnumSpace = cleanTitle.replace(Regex("[^a-z0-9]"), " ").replace(Regex("\\s+"), " ").trim()
            val cleanTitleCompact = cleanTitleAlnumSpace.replace(" ", "")
            val prefixCompact = foldDiacritics(hit.prefixText).lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")

            // 1. Date check
            val hasDateInThread = dateInThreadRegex.containsMatchIn(hit.rawTitle)
            var dateMatched = false
            var hasConflictingDate = false
            if (dateTokens.isNotEmpty()) {
                for (dt in dateTokens) {
                    val dtLow = dt.lowercase(Locale.US)
                    val dtSpace = dtLow.replace(Regex("[^a-z0-9]"), " ").replace(Regex("\\s+"), " ").trim()
                    val dtCompact = dtSpace.replace(" ", "")
                    if (cleanTitle.contains(dtLow) ||
                        (dtSpace.length >= 4 && cleanTitleAlnumSpace.contains(dtSpace)) ||
                        (dtCompact.length >= 5 && cleanTitleCompact.contains(dtCompact))
                    ) {
                        dateMatched = true
                        break
                    }
                }
                if (!dateMatched && hasDateInThread) {
                    hasConflictingDate = true
                }
            }
            if (hasConflictingDate) return

            // 2. Actor check
            var actorMatched = false
            for (act in allActorNames) {
                for (av in generateActorVariants(act)) {
                    val avSpace = av.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), " ").replace(Regex("\\s+"), " ").trim()
                    if (avSpace.isEmpty()) continue
                    val pattern = "(^|\\s)${avSpace.replace(" ", "\\s+")}(\\s|$)"
                    if (Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(cleanTitleAlnumSpace)) {
                        actorMatched = true
                        break
                    }
                }
                if (actorMatched) break
            }

            // 3. Title words check
            var matchedTitleWords = 0
            for (w in sceneTitleWords) {
                val wLow = w.lowercase(Locale.US)
                val wCompact = wLow.replace(Regex("[^a-z0-9]"), "")
                val wordBoundaryRegex = Regex("(^|\\s)${Regex.escape(wLow)}(\\s|$)", RegexOption.IGNORE_CASE)
                if (wordBoundaryRegex.containsMatchIn(cleanTitleAlnumSpace) ||
                    (wCompact.length >= 4 && cleanTitleCompact.contains(wCompact))
                ) {
                    matchedTitleWords++
                }
            }

            // Also check full normalized title substring for titles made entirely of short/stop words (e.g. "All For Me, All In Me")
            val fullSceneTitleSpace = safeTitle.lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            val exactPhraseMatched = fullSceneTitleSpace.length >= 6 && cleanTitleAlnumSpace.contains(fullSceneTitleSpace)
            if (exactPhraseMatched && matchedTitleWords < 2) {
                matchedTitleWords = 3
            }

            // 4. Studio & Prefix check
            val studioMatched = studioAnchors.any { anchor ->
                (prefixCompact.isNotEmpty() && (prefixCompact.contains(anchor) || anchor.contains(prefixCompact))) ||
                    cleanTitleCompact.contains(anchor)
            }

            // 5. Acceptance criteria inside Hardcore Photo Sets & Lesbian Photo Sets
            val isAcceptable = when {
                exactPhraseMatched && (actorMatched || allActorNames.isEmpty() || studioMatched) -> true
                actorMatched && matchedTitleWords >= 1 -> true
                actorMatched && dateMatched && (studioMatched || sceneTitleWords.isEmpty()) -> true
                dateMatched && matchedTitleWords >= 1 && (actorMatched || studioMatched || allActorNames.isEmpty()) -> true
                matchedTitleWords >= 2 && (actorMatched || studioMatched || allActorNames.isEmpty()) -> true
                matchedTitleWords >= 3 -> true
                else -> false
            }
            if (!isAcceptable) return

            // 6. Score calculation
            var score = 40 // Base score for being in Hardcore / Lesbian Photo Sets
            if (exactPhraseMatched) score += 140
            if (actorMatched) score += 60
            if (studioMatched) score += 50
            if (dateMatched) score += 90
            score += matchedTitleWords * 45
            if (matchedTitleWords >= 2) score += 35

            val fullUrl = when {
                hit.href.startsWith("http", ignoreCase = true) -> rewriteUrlBase(hit.href, baseUrl)
                hit.href.startsWith("/") -> "$baseUrl${hit.href}"
                else -> "$baseUrl/${hit.href}"
            }

            val scored = ScoredThreadHit(
                title = combinedTitle,
                url = fullUrl,
                author = hit.author,
                score = score,
                actorMatched = actorMatched,
                studioMatched = studioMatched,
                dateMatched = dateMatched,
                matchedTitleWords = matchedTitleWords
            )

            val prev = candidateMap[fullUrl]
            if (prev == null || scored.score > prev.score) {
                candidateMap[fullUrl] = scored
            }
            if (bestCandidate == null || scored.score > bestCandidate!!.score) {
                bestCandidate = scored
            }
        }

        fun hasHighConfidenceWinner(): Boolean {
            val bc = bestCandidate ?: return false
            return (bc.actorMatched && bc.matchedTitleWords >= 2 && bc.score >= 160) ||
                (bc.actorMatched && bc.studioMatched && bc.matchedTitleWords >= 1 && bc.score >= 180) ||
                (bc.actorMatched && bc.dateMatched && bc.matchedTitleWords >= 1 && bc.score >= 180) ||
                (bc.matchedTitleWords >= 3 && bc.score >= 190)
        }

        fun getCachedQueryHits(queryStr: String): List<ForumThreadHit>? {
            val cacheKey = queryStr.trim().lowercase(Locale.US)
            val entry = queryHitsCache[cacheKey] ?: return null
            if (System.currentTimeMillis() - entry.cachedAtMs > QUERY_CACHE_TTL_MS) {
                queryHitsCache.remove(cacheKey)
                return null
            }
            return entry.hits
        }

        // 1. Instant 0ms pass over any already-cached query or actor thread lists in session RAM
        val precheckKeys = (limitedQueries + allActorNames).distinctBy { it.lowercase(Locale.US) }
        for (cachedKey in precheckKeys) {
            val cachedHits = getCachedQueryHits(cachedKey) ?: continue
            for (hit in cachedHits) {
                evaluateHit(hit, activeViperBaseUrl)
            }
        }

        // 2. Execute progressive forum-scoped queries until a high-confidence candidate is found
        if (!hasHighConfidenceWinner()) {
            for ((idx, queryStr) in limitedQueries.withIndex()) {
                if (hasHighConfidenceWinner()) break
                // If an earlier focused query already found a solid candidate (actor + title/date), skip broad actor-only query
                val bc = bestCandidate
                if (idx == limitedQueries.lastIndex && bc != null && bc.actorMatched && (bc.matchedTitleWords >= 1 || bc.dateMatched)) {
                    break
                }

                val cacheKey = queryStr.trim().lowercase(Locale.US)
                val cached = getCachedQueryHits(queryStr)
                val hits = if (cached != null) {
                    cached
                } else {
                    when (val outcome = executeForumScopedSearch(queryStr)) {
                        is ForumSearchOutcome.Success -> {
                            // Cache only valid non-empty responses so transient failures never poison subsequent scenes
                            if (outcome.hits.isNotEmpty()) {
                                if (queryHitsCache.size >= MAX_MEMORY_CACHE_ENTRIES) {
                                    queryHitsCache.clear()
                                }
                                queryHitsCache[cacheKey] = CachedForumHits(outcome.hits)
                            }
                            outcome.hits
                        }
                        is ForumSearchOutcome.Failed -> emptyList()
                    }
                }
                for (hit in hits) {
                    evaluateHit(hit, activeViperBaseUrl)
                }
                if (hasHighConfidenceWinner()) break
            }
        }

        val candidateLimit = if (hasHighConfidenceWinner()) 2 else 3
        val topCandidates = candidateMap.values
            .sortedByDescending { it.score }
            .take(candidateLimit)

        if (topCandidates.isEmpty()) return@withContext null

        val verifiedResults = coroutineScope {
            topCandidates.map { candidate ->
                async {
                    val cleanUrl = candidate.url
                        .replace(Regex("&highlight=.*"), "")
                        .replace(Regex("\\?highlight=.*"), "")
                    try {
                        val base = activeViperBaseUrl
                        val threadHtml = fetchHtml(
                            url = cleanUrl,
                            baseUrl = base,
                            headers = mapOf(
                                "User-Agent" to VIPER_UA,
                                "Referer" to "$base/"
                            )
                        )
                        val parsed = parsePostImagesFromThreadHtml(threadHtml, base)
                        Triple(candidate, cleanUrl, parsed)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll()
        }

        val winner = verifiedResults.firstOrNull { it != null && it.third.isValid && it.third.items.isNotEmpty() }
            ?: verifiedResults.firstOrNull { it != null && it.third.items.isNotEmpty() }
            ?: return@withContext null

        buildResult(
            items = winner.third.items,
            threadUrl = winner.second,
            matchedThreadTitle = winner.first.title
        )
    }

    /**
     * Executes a single vBulletin 4 search scoped strictly to Hardcore Photo Sets (304, 238)
     * and Lesbian Photo Sets (305, 239), with automatic failover between viper.to and vipergirls.to.
     */
    private suspend fun executeForumScopedSearch(query: String): ForumSearchOutcome = withContext(Dispatchers.IO) {
        val baseOrder = buildBaseUrlOrder()
        for (baseUrl in baseOrder) {
            val outcome = executeForumScopedSearchOnBase(query, baseUrl)
            if (outcome is ForumSearchOutcome.Success) {
                activeViperBaseUrl = baseUrl
                return@withContext outcome
            }
        }
        ForumSearchOutcome.Failed
    }

    private suspend fun executeForumScopedSearchOnBase(
        query: String,
        baseUrl: String
    ): ForumSearchOutcome {
        try {
            val searchUrl = "$baseUrl/search.php?do=process"
            val formBuilder = FormBody.Builder()
                .add("do", "process")
                .add("searchfromtype", "vBForum:Post")
                .add("contenttypeid", "1")
                .add("query", query)
                .add("titleonly", "1")
                .add("childforums", "1")
                .add("showposts", "0")
                .add("securitytoken", "guest")

            for (forumId in PHOTOSET_FORUM_IDS) {
                formBuilder.add("forumchoice[]", forumId)
            }

            val formBody = formBuilder.build()

            fun buildPostRequest(): Request {
                return Request.Builder()
                    .url(searchUrl)
                    .post(formBody)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("User-Agent", VIPER_UA)
                    .header("Referer", "$baseUrl/search.php?search_type=1")
                    .build()
            }

            var sessionCookie = ""
            var location: String? = null
            var lastBodyText = ""

            // Respect vBulletin's 3-second search flood interval cleanly across queries
            searchRateMutex.withLock {
                val floodInterval = effectiveFloodIntervalMs
                val elapsedSinceLast = System.currentTimeMillis() - lastSearchTimestampMs
                if (elapsedSinceLast in 0 until floodInterval) {
                    delay(floodInterval - elapsedSinceLast)
                }

                for (attempt in 0..2) {
                    val postResp = noRedirectClient.newCall(buildPostRequest()).await()
                    lastSearchTimestampMs = System.currentTimeMillis()
                    val code = postResp.code

                    val cookies = postResp.headers("Set-Cookie")
                    if (cookies.isNotEmpty()) {
                        sessionCookie = cookies.mapNotNull { it.split(";").firstOrNull()?.trim() }
                            .filter { it.isNotEmpty() }
                            .joinToString("; ")
                    }
                    location = postResp.header("Location")
                    lastBodyText = if (location.isNullOrBlank()) postResp.body?.string().orEmpty() else ""
                    postResp.close()

                    if (!location.isNullOrBlank()) break
                    if (code >= 400) return ForumSearchOutcome.Failed

                    // Genuine vBulletin "no matches" response (200 HTML without flood warning)
                    val isExplicitNoMatches = (lastBodyText.contains("no matches", ignoreCase = true) ||
                        lastBodyText.contains("did not match", ignoreCase = true) ||
                        lastBodyText.contains("under the minimum word length", ignoreCase = true)) &&
                        !lastBodyText.contains("try again in", ignoreCase = true)
                    if (isExplicitNoMatches) break

                    val isFloodCheck = lastBodyText.contains("wait", ignoreCase = true) ||
                        lastBodyText.contains("try again in", ignoreCase = true) ||
                        lastBodyText.contains("search every", ignoreCase = true)

                    if (!isFloodCheck || attempt == 2) break

                    val tryAgainSec = Regex("try\\s+again\\s+in\\s+(\\d+)\\s+second", RegexOption.IGNORE_CASE)
                        .find(lastBodyText)?.groupValues?.getOrNull(1)?.toLongOrNull()
                    val serverRuleSec = Regex("(?:wait|every)\\s+(\\d+)\\s+second", RegexOption.IGNORE_CASE)
                        .find(lastBodyText)?.groupValues?.getOrNull(1)?.toLongOrNull()

                    if (serverRuleSec != null) {
                        effectiveFloodIntervalMs = maxOf(
                            effectiveFloodIntervalMs,
                            (serverRuleSec * 1000L) + 350L
                        ).coerceIn(3150L, 12_000L)
                    }

                    val waitSec = tryAgainSec ?: serverRuleSec ?: 3L
                    val waitMs = ((waitSec * 1000L) + 400L).coerceIn(1200L, 12_500L)
                    delay(waitMs)
                }
            }

            val redirectLoc = location?.takeIf { it.isNotBlank() } ?: run {
                val isExplicitNoMatches = lastBodyText.contains("no matches", ignoreCase = true) ||
                    lastBodyText.contains("did not match", ignoreCase = true) ||
                    lastBodyText.contains("under the minimum word length", ignoreCase = true)
                return if (isExplicitNoMatches) {
                    ForumSearchOutcome.Success(emptyList())
                } else {
                    ForumSearchOutcome.Failed
                }
            }

            val baseLocation = when {
                redirectLoc.startsWith("http", ignoreCase = true) -> rewriteUrlBase(redirectLoc, baseUrl)
                redirectLoc.startsWith("/") -> "$baseUrl$redirectLoc"
                else -> "$baseUrl/$redirectLoc"
            }

            val page1Url = if (baseLocation.contains("searchid=") && !baseLocation.contains("pp=")) {
                val sep = if (baseLocation.contains('?')) "&" else "?"
                "$baseLocation${sep}pp=100&page=1"
            } else {
                baseLocation
            }

            val getHeaders = mutableMapOf(
                "User-Agent" to VIPER_UA,
                "Referer" to searchUrl
            )
            if (sessionCookie.isNotEmpty()) {
                getHeaders["Cookie"] = sessionCookie
            }

            val page1Html = fetchHtml(page1Url, baseUrl, getHeaders)
            if (page1Html.isBlank()) return ForumSearchOutcome.Failed
            if (page1Html.contains("try again in", ignoreCase = true) &&
                page1Html.contains("between searches", ignoreCase = true)
            ) {
                return ForumSearchOutcome.Failed
            }

            return ForumSearchOutcome.Success(parseSearchResultHtml(page1Html, baseUrl))
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            return ForumSearchOutcome.Failed
        }
    }

    private fun parseSearchResultHtml(
        html: String,
        baseUrl: String = activeViperBaseUrl
    ): List<ForumThreadHit> {
        val hits = mutableListOf<ForumThreadHit>()
        val doc = Jsoup.parse(html, baseUrl)
        val threadLinks = doc.select("a.title[id^=thread_title_], a.title.thread-preview")

        for (el in threadLinks) {
            val rawTitle = el.text().trim()
            var href = el.attr("href").trim()
            if (rawTitle.isEmpty() || href.isEmpty() || !href.contains("threads/", ignoreCase = true)) {
                continue
            }

            href = href
                .replace(Regex("\\?s=[a-f0-9]+&?", RegexOption.IGNORE_CASE), "?")
                .replace(Regex("&s=[a-f0-9]+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\?$"), "")

            val container = el.closest("li.threadbit, tr, .threadbit")
            val prefixText = container
                ?.select("a.prefix, span.prefix, a[href*='prefixid=']")
                ?.firstOrNull()
                ?.text()
                ?.trim()
                .orEmpty()

            val author = el.closest(".threadinfo")?.select(".author a.username")?.text()?.trim()
                .takeIf { !it.isNullOrEmpty() }
                ?: container?.select(".author a.username, .author a")?.firstOrNull()?.text()?.trim()
                .orEmpty()

            val forumName = container
                ?.select(".threadpostedin a, a[href^='forums/'], a[href*='forums/']")
                ?.firstOrNull()
                ?.text()
                ?.trim()
                .orEmpty()

            hits.add(
                ForumThreadHit(
                    rawTitle = rawTitle,
                    prefixText = prefixText,
                    href = href,
                    author = author,
                    forumName = forumName
                )
            )
        }
        return hits
    }

    private fun parsePostImagesFromThreadHtml(
        html: String,
        baseUrl: String = activeViperBaseUrl
    ): ParsedPostImages {
        val doc = Jsoup.parse(html, baseUrl)
        val posts = doc.select(".postcontent")
        if (posts.isEmpty()) return ParsedPostImages(emptyList(), false)

        fun extractImagesFromElement(postEl: org.jsoup.nodes.Element): List<ViperPhotosetItem> {
            val items = mutableListOf<ViperPhotosetItem>()
            val seenOriginals = mutableSetOf<String>()
            for (img in postEl.select("img")) {
                val rawSrc = img.attr("src")
                    .ifBlank { img.attr("data-src") }
                    .ifBlank { img.attr("data-original") }
                    .ifBlank { img.attr("data-lazy-src") }
                    .ifBlank { img.absUrl("src") }
                    .trim()
                val normalized = normalizeImageHostUrl(rawSrc)
                if (normalized.isEmpty() || !normalized.startsWith("http", ignoreCase = true)) continue

                val srcLower = normalized.lowercase(Locale.US)
                if (srcLower.contains("smilies") ||
                    srcLower.contains("progress.gif") ||
                    srcLower.contains("clear.gif") ||
                    srcLower.contains("rating") ||
                    srcLower.contains("viper.to/images/") ||
                    srcLower.contains("vipergirls.to/images/")
                ) {
                    continue
                }

                val thumbUrl = getThumbnailUrl(normalized)
                val origUrl = getOriginalUrl(normalized)

                if (seenOriginals.add(origUrl)) {
                    items.add(
                        ViperPhotosetItem(
                            thumbnailUrl = thumbUrl,
                            originalUrl = origUrl
                        )
                    )
                }
            }
            return items
        }

        var bestItems: List<ViperPhotosetItem> = emptyList()
        for ((idx, postEl) in posts.take(4).withIndex()) {
            val extracted = extractImagesFromElement(postEl)
            if (extracted.size >= 5) {
                return ParsedPostImages(items = extracted, isValid = true)
            }
            if (idx == 0 || extracted.size > bestItems.size) {
                bestItems = extracted
            }
        }

        return ParsedPostImages(
            items = bestItems,
            isValid = bestItems.size >= 5
        )
    }

    private fun buildResult(
        items: List<ViperPhotosetItem>,
        threadUrl: String,
        matchedThreadTitle: String
    ): ViperPhotosetResult {
        return ViperPhotosetResult(
            images = items.map { it.originalUrl },
            thumbnails = items.map { it.thumbnailUrl },
            items = items,
            threadUrl = threadUrl,
            matchedThreadTitle = matchedThreadTitle
        )
    }

    private fun generateActorVariants(name: String): List<String> {
        val clean = name.trim()
        if (clean.isEmpty()) return emptyList()
        val variants = linkedSetOf<String>()
        variants.add(clean)

        val honorificRegex = Regex("^(ms|miss|mrs|lady|dr)\\.?\\s+", RegexOption.IGNORE_CASE)
        if (honorificRegex.containsMatchIn(clean)) {
            val stripped = clean.replace(honorificRegex, "").trim()
            if (stripped.isNotEmpty()) variants.add(stripped)
        }

        val dedupLetters = clean.replace(Regex("([a-zA-Z])\\1+"), "$1")
        if (dedupLetters != clean && dedupLetters.length >= 3) {
            variants.add(dedupLetters)
        }

        val words = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size >= 2) {
            for (w in words) {
                if (w.length >= 4) variants.add(w)
            }
        }
        return variants.toList()
    }

    private fun generateDateTokens(dateStr: String): List<String> {
        val clean = dateStr.trim()
        if (clean.isEmpty()) return emptyList()
        val baseDate = parseDateSafe(clean) ?: return emptyList()
        val tokens = linkedSetOf<String>()

        val dates = listOf(
            baseDate,
            Date(baseDate.time - 86_400_000L),
            Date(baseDate.time + 86_400_000L)
        )
        for (d in dates) {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply { time = d }
            val year = cal.get(Calendar.YEAR).toString()
            val shortYear = year.takeLast(2)
            val monthIdx = cal.get(Calendar.MONTH)
            val monthPad = (monthIdx + 1).toString().padStart(2, '0')
            val dayRaw = cal.get(Calendar.DAY_OF_MONTH).toString()
            val dayPad = dayRaw.padStart(2, '0')
            val mFull = MONTHS_FULL[monthIdx]
            val mShort = MONTHS_SHORT[monthIdx]

            tokens.add("$year-$monthPad-$dayPad")
            tokens.add("$year.$monthPad.$dayPad")
            tokens.add("$year/$monthPad/$dayPad")
            tokens.add("$monthPad/$dayPad/$shortYear")
            tokens.add("$monthPad-$dayPad-$shortYear")
            tokens.add("$monthPad.$dayPad.$shortYear")
            tokens.add("$monthPad/$dayPad/$year")
            tokens.add("$monthPad-$dayPad-$year")
            tokens.add("$monthPad.$dayPad.$year")
            tokens.add("$dayPad-$monthPad-$year")
            tokens.add("$dayPad.$monthPad.$year")
            tokens.add("$dayPad/$monthPad/$year")
            tokens.add("$mFull $dayPad, $year")
            tokens.add("$mFull $dayRaw, $year")
            tokens.add("$mFull $dayPad $year")
            tokens.add("$mFull $dayRaw $year")
            tokens.add("$mShort $dayPad, $year")
            tokens.add("$mShort $dayRaw, $year")
            tokens.add("$dayPad-$mShort-$year")
            tokens.add("$dayRaw-$mShort-$year")
            tokens.add("$dayPad-$mShort-$shortYear")
            tokens.add("$dayRaw-$mShort-$shortYear")
        }
        return tokens.toList()
    }

    private fun parseDateSafe(raw: String): Date? {
        val formats = listOf("yyyy-MM-dd", "MM/dd/yyyy", "dd-MM-yyyy", "MMM d, yyyy", "MMMM d, yyyy")
        for (fmt in formats) {
            try {
                val sdf = SimpleDateFormat(fmt, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                    isLenient = false
                }
                return sdf.parse(raw)
            } catch (_: Exception) {}
        }
        return null
    }

    private fun calcLevenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (m == 0) return n
        if (n == 0) return m
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) dp[i][0] = i
        for (j in 0..n) dp[0][j] = j
        for (i in 1..m) {
            for (j in 1..n) {
                dp[i][j] = if (a[i - 1] == b[j - 1]) {
                    dp[i - 1][j - 1]
                } else {
                    1 + min(min(dp[i - 1][j], dp[i][j - 1]), dp[i - 1][j - 1])
                }
            }
        }
        return dp[m][n]
    }
}
