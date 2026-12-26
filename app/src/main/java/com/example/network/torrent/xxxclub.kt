package com.example.network.torrent

import android.content.Context
import com.example.network.StashPerformer
import com.example.network.StashDbApiService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.regex.Pattern

/**
 * Fast, simplified backup torrent search tool for xxxclub.to.
 * Activated when the user selects "Fast (xxxclub.kt)" in Settings -> Integrations.
 */
object Xxxclub {

    const val ENGINE_CLASSIC = "CLASSIC"
    const val ENGINE_FAST = "XXXCLUB_FAST"

    private const val BASE_URL = "https://xxxclub.to"
    private const val CATEGORY_1080 = "2"
    private const val CATEGORY_2160 = "4"
    private const val CATEGORY_VR = "6"
    private val FAST_CATEGORIES = listOf(CATEGORY_1080, CATEGORY_2160, CATEGORY_VR)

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

    /**
     * Checks whether the title contains a JAV / DVD ID code (e.g. ABC-123).
     * Reuses the same detection rule as the classic engine.
     */
    fun hasJavCode(title: String?): Boolean = extractJavCode(title) != null

    fun extractJavCode(title: String?): String? = QueryBuilder.extractJavMatch(title)

    /**
     * Returns true when the title does NOT contain a JAV / DVD ID code,
     * meaning xxxclub.kt should handle the western torrent search.
     */
    fun isReadyForWesternSearch(title: String?): Boolean = !hasJavCode(title)

    /**
     * Extracts allowed performer names from Scene details performers.
     * Strictly respects [blockMalePerformers] — male performers are never included when blocked.
     */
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

    /**
     * Formats a timestamp into strictly "yy MM dd" (e.g. "23 08 24": year, month, day).
     */
    fun formatSceneDate(assignedDateMs: Long?): String {
        if (assignedDateMs == null || assignedDateMs <= 0L) return ""
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.time = Date(assignedDateMs)
        val yy = cal.get(Calendar.YEAR) % 100
        val mm = cal.get(Calendar.MONTH) + 1
        val dd = cal.get(Calendar.DAY_OF_MONTH)
        return String.format(Locale.US, "%02d %02d %02d", yy, mm, dd)
    }

    /**
     * Parses a raw date string (such as "2023-08-24") into strictly "yy MM dd".
     */
    fun formatSceneDateFromString(rawDate: String?): String {
        val trimmed = rawDate?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""

        val shortMatch = SHORT_DATE_REGEX.matchEntire(trimmed)
        if (shortMatch != null) return trimmed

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
        if (parsedMs != null && parsedMs > 0L) {
            return formatSceneDate(parsedMs)
        }

        return runCatching {
            val parser = SimpleDateFormat("yy MM dd", Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val parsed = parser.parse(trimmed) ?: return ""
            formatSceneDate(parsed.time)
        }.getOrDefault("")
    }

    /**
     * Normalizes a studio name following the user's exact rules:
     * - "Scoreland" / "score land" -> "PornMegaLoad"
     * - "Housewife 1 on 1" -> "Housewife on1"
     * - "dads love porn" -> "dadsloveporn"
     * - "hussie pass" -> "hussiepass"
     * - "My Sister's Hot Friend" -> "MySistersHotFriend"
     * - "My Friend's Hot Mom" -> "MyFriendsHotMom"
     * - "T&A" -> "TandA"
     * - General: replace '&' with "and", strip punctuation (',;:. etc.), remove spaces.
     */
    fun normalizeStudioName(rawStudio: String?): String {
        val trimmed = rawStudio?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""

        val lower = trimmed.lowercase(Locale.US)
        if (lower.contains("scoreland") || lower.contains("score land")) {
            return "PornMegaLoad"
        }

        val compactLower = lower.replace(NON_ALNUM_REGEX, "")
        if (compactLower == "housewife1on1") {
            return "Housewife on1"
        }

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

    private fun replaceScorelandToken(text: String): String {
        return SCORELAND_REGEX.replace(text, "PornMegaLoad")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    /**
     * Builds a short, ordered list of fast search queries prioritizing precision and speed.
     */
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
        val queries = linkedSetOf<String>()

        fun addQuery(vararg parts: String) {
            val joined = replaceScorelandToken(parts.filter { it.isNotBlank() }.joinToString(" "))
            if (joined.isNotBlank()) queries.add(joined)
        }

        if (firstActor.isNotBlank() && normStudio.isNotBlank() && dateStr.isNotBlank()) {
            addQuery(firstActor, normStudio, dateStr)
        }
        if (firstActor.isNotBlank() && dateStr.isNotBlank()) {
            addQuery(firstActor, dateStr)
        }
        if (normStudio.isNotBlank() && dateStr.isNotBlank()) {
            addQuery(normStudio, dateStr)
        }
        if (firstActor.isNotBlank() && normStudio.isNotBlank() && dateStr.isBlank()) {
            addQuery(firstActor, normStudio)
        }

        val cleanTitle = QueryBuilder.cleanTitle(title)
        if (cleanTitle.isNotBlank() && !QueryBuilder.isGenericTitle(cleanTitle)) {
            if (dateStr.isNotBlank()) {
                addQuery(cleanTitle, dateStr)
            } else if (queries.isEmpty()) {
                addQuery(cleanTitle)
            }
        }

        return queries.take(4).toList()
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
        val actorCompacts = actors
            .map { it.lowercase(Locale.US).replace(NON_ALNUM_REGEX, "") }
            .filter { it.length >= 3 }
        val actorFirstTokens = actors
            .map { it.trim().split(WHITESPACE_REGEX).firstOrNull().orEmpty().lowercase(Locale.US) }
            .filter { it.length >= 3 }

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
            ) {
                continue
            }

            if (dateTokens.isNotEmpty() && dateTokens.none { lowerTitle.contains(it) }) {
                continue
            }

            val categoryElems = row.select(
                "[class*=\"cat\"], [class*=\"category\"], a[href*=\"/category/\"], a[href*=\"/browse/\"], a[href*=\"/torrents/search/\"], td.cat, span.cat, img[alt], img[title]"
            )
            val rowCatIds = categoryElems.mapNotNull { elem ->
                val hrefAttr = elem.attr("href").lowercase(Locale.US)
                CAT_LINK_ID_REGEX.find(hrefAttr)?.groupValues?.getOrNull(1)
            }.toSet()
            val rowCategoryText = buildString {
                categoryElems.forEach { elem ->
                    val t = elem.text()
                    if (t.isNotBlank()) append(' ').append(t)
                    val alt = elem.attr("alt")
                    if (alt.isNotBlank()) append(' ').append(alt)
                    val titleAttr = elem.attr("title")
                    if (titleAttr.isNotBlank()) append(' ').append(titleAttr)
                }
                append(' ').append(row.text())
            }.lowercase(Locale.US)

            val isCat1080 = sourceCategory == CATEGORY_1080 ||
                CATEGORY_1080 in rowCatIds ||
                CAT_1080_REGEX.containsMatchIn(rowCategoryText)
            val isCat2160 = sourceCategory == CATEGORY_2160 ||
                CATEGORY_2160 in rowCatIds ||
                CAT_2160_REGEX.containsMatchIn(rowCategoryText)
            val isCatVr = sourceCategory == CATEGORY_VR ||
                CATEGORY_VR in rowCatIds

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
            val actorMatched = actorCompacts.any { titleCompact.contains(it) } ||
                (actorCompacts.isEmpty() && actorFirstTokens.any { lowerTitle.contains(it) })

            if (studioCompact.isNotEmpty() || actorCompacts.isNotEmpty()) {
                if (!studioMatched && !actorMatched) continue
            }

            val magnetElem = row.select("a[href^=\"magnet:\"]").first()
            val embeddedMagnet = magnetElem?.attr("href")
                ?.let(TorrentScraper::unescapeHtmlEntities)
                ?.takeIf { MagnetUtils.isValidMagnetUri(it) }

            val score = (if (studioMatched) 50 else 0) +
                (if (actorMatched) 50 else 0) +
                (if (dateTokens.isNotEmpty()) 20 else 0) +
                (if (embeddedMagnet != null) 15 else 0) +
                (if (is1080p) 8 else 0) +
                (if (is4k) 6 else 0) +
                (if (isVr) 4 else 0)

            candidates.add(
                TorrentCandidate(
                    title = rawTitle,
                    detailUrl = TorrentScraper.resolveXxxclubUrl(href),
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

    private fun mergeResults(
        base: TorrentSearchResult?,
        incoming: TorrentSearchResult?,
        matchedQuery: String
    ): TorrentSearchResult? {
        if (base == null && incoming == null) return null
        val merged = TorrentSearchResult(
            magnet1080p = base?.magnet1080p?.takeIf { it.isNotBlank() } ?: incoming?.magnet1080p?.takeIf { it.isNotBlank() },
            url1080p = if (!base?.magnet1080p.isNullOrBlank()) base?.url1080p else incoming?.url1080p,
            magnet2160p = base?.magnet2160p?.takeIf { it.isNotBlank() } ?: incoming?.magnet2160p?.takeIf { it.isNotBlank() },
            url2160p = if (!base?.magnet2160p.isNullOrBlank()) base?.url2160p else incoming?.url2160p,
            magnetVR = base?.magnetVR?.takeIf { it.isNotBlank() } ?: incoming?.magnetVR?.takeIf { it.isNotBlank() },
            urlVR = if (!base?.magnetVR.isNullOrBlank()) base?.urlVR else incoming?.urlVR,
            sourceSite = "xxxclub.to (Fast)",
            matchedQuery = base?.matchedQuery?.takeIf { it.isNotBlank() } ?: matchedQuery
        )
        return if (merged.hasResult) merged else null
    }

    private fun hasBothMainQualities(result: TorrentSearchResult?): Boolean {
        return !result?.magnet1080p.isNullOrBlank() && !result?.magnet2160p.isNullOrBlank()
    }

    private suspend fun buildResultFromCandidates(
        candidates: List<TorrentCandidate>,
        matchedQuery: String,
        context: Context?,
        existing: TorrentSearchResult? = null
    ): TorrentSearchResult? {
        if (candidates.isEmpty()) return existing

        var magnet1080p = existing?.magnet1080p?.takeIf { it.isNotBlank() }
        var url1080p = if (magnet1080p != null) existing?.url1080p else null
        var magnet2160p = existing?.magnet2160p?.takeIf { it.isNotBlank() }
        var url2160p = if (magnet2160p != null) existing?.url2160p else null
        var magnetVR = existing?.magnetVR?.takeIf { it.isNotBlank() }
        var urlVR = if (magnetVR != null) existing?.urlVR else null

        // Step 1: Collect embedded magnets for both 1080p and 2160p (plus VR) without extra requests
        val embedded = candidates.filter { !it.embeddedMagnet.isNullOrBlank() }
        for (cand in embedded) {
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

        // Step 2: Fetch detail pages in parallel for any still-missing 1080p or 2160p candidate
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
                        val detailHtml = runCatching {
                            TorrentScraper.fetchHtml(cand.detailUrl, timeoutMs = 8_000L, context = context)
                        }.getOrDefault("")
                        val parsed = TorrentScraper.parseXxxclubDetail(detailHtml, cand.detailUrl)
                        Triple(cand, detailHtml, parsed)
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
                } else {
                    false to false
                }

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
            matchedQuery = existing?.matchedQuery?.takeIf { it.isNotBlank() } ?: matchedQuery
        )
        return if (combined.hasResult) combined else existing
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

    private suspend fun searchCategoryUrls(
        entries: List<Pair<String, String>>,
        context: Context?
    ): List<Pair<String, String>> = coroutineScope {
        if (context != null && TorrentScraper.isWarmSessionActive()) {
            entries.map { (catId, url) ->
                async(Dispatchers.IO) {
                    val html = runCatching {
                        TorrentScraper.fetchHtml(url, timeoutMs = 8_000L, context = context)
                    }.getOrDefault("")
                    catId to html
                }
            }.awaitAll()
        } else {
            val pages = mutableListOf<Pair<String, String>>()
            for ((catId, url) in entries) {
                val html = runCatching {
                    TorrentScraper.fetchHtml(url, timeoutMs = 8_000L, context = context)
                }.getOrDefault("")
                if (html.isNotBlank()) pages.add(catId to html)
            }
            pages
        }
    }

    /**
     * Executes a fast xxxclub.to search using normalized studio names, strictly allowed
     * performer names, and "yy MM dd" scene date formatting.
     */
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
            var accumulated: TorrentSearchResult? = null
            for (query in queries) {
                val encoded = TorrentScraper.encodePathQuery(query)
                val catEntries = FAST_CATEGORIES.map { cat -> cat to "$BASE_URL/torrents/search/$cat/$encoded/" }
                val catPages = searchCategoryUrls(catEntries, context)
                val candidates = catPages
                    .flatMap { (catId, html) -> parseCandidates(html, dateTokens, normStudio, actors, sourceCategory = catId) }
                    .distinctBy { it.detailUrl }
                    .sortedByDescending { it.score }

                val catResult = buildResultFromCandidates(candidates, query, context, existing = accumulated)
                accumulated = mergeResults(accumulated, catResult, query)
                if (hasBothMainQualities(accumulated)) {
                    return@withContext accumulated
                }

                // Fallback to /all/ if no result yet or if either 1080p or 2160p is still missing
                val allUrl = "$BASE_URL/torrents/search/all/$encoded/"
                val allHtml = runCatching {
                    TorrentScraper.fetchHtml(allUrl, timeoutMs = 8_000L, context = context)
                }.getOrDefault("")
                val allCandidates = parseCandidates(allHtml, dateTokens, normStudio, actors, sourceCategory = "all")
                val allResult = buildResultFromCandidates(allCandidates, query, context, existing = accumulated)
                accumulated = mergeResults(accumulated, allResult, query)
                if (accumulated != null && accumulated.hasResult) {
                    return@withContext accumulated
                }
            }
            accumulated?.takeIf { it.hasResult }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }
}
