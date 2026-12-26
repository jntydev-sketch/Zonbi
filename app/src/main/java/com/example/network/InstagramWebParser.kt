package com.example.network

import org.json.JSONArray
import org.json.JSONObject

internal data class InstagramHomeBootstrapData(
    val ajaxRolloutHash: String = "",
    val fbDtsg: String = "",
    val lsdToken: String = "",
    val wwwClaim: String = "",
    val feedTimelineDocId: String = "",
    val feedPaginationDocId: String = "",
    val storiesTrayDocId: String = "",
    val storiesMediaDocId: String = "",
    val profilePageDocId: String = "",
    val profilePostsDocId: String = "",
    val ssrFeedPage: InstagramPagedResult<InstagramPost>? = null,
    val ssrStoryReels: List<InstagramStoryReel>? = null,
    val ssrStoryItems: List<InstagramStoryItem>? = null,
    val html: String = "",
    val fetchedAtMs: Long = System.currentTimeMillis()
)

internal data class InstagramDiscoveredDocIds(
    val feedTimeline: String = "",
    val feedPagination: String = "",
    val storiesTray: String = "",
    val storiesMedia: String = "",
    val profilePage: String = "",
    val profilePosts: String = ""
) {
    fun mergeWith(other: InstagramDiscoveredDocIds): InstagramDiscoveredDocIds = InstagramDiscoveredDocIds(
        feedTimeline = feedTimeline.ifBlank { other.feedTimeline },
        feedPagination = feedPagination.ifBlank { other.feedPagination },
        storiesTray = storiesTray.ifBlank { other.storiesTray },
        storiesMedia = storiesMedia.ifBlank { other.storiesMedia },
        profilePage = profilePage.ifBlank { other.profilePage },
        profilePosts = profilePosts.ifBlank { other.profilePosts }
    )

    val hasFeedPagination: Boolean get() = feedPagination.isNotBlank() || feedTimeline.isNotBlank()
    val hasProfilePosts: Boolean get() = profilePosts.isNotBlank()
    val hasProfilePage: Boolean get() = profilePage.isNotBlank()
}

internal object InstagramWebParser {
    private val SCRIPT_JSON_REGEX = Regex(
        """<script[^>]*type=["']application/json["'][^>]*>(.*?)</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val SCRIPT_SRC_REGEX = Regex(
        """<(?:script[^>]+src|link[^>]+rel=["']preload["'][^>]+as=["']script["'][^>]+href)=["'](https://[^"']+\.js(?:\?[^"']*)?)["']""",
        RegexOption.IGNORE_CASE
    )
    private val ROLLOUT_REGEXES = listOf(
        Regex(""""server_revision"\s*:\s*(\d+)"""),
        Regex(""""rev"\s*:\s*(\d+)"""),
        Regex(""""rollout_hash"\s*:\s*"([^"]+)"""")
    )
    private val DTSG_REGEXES = listOf(
        Regex(""""DTSGInitialData"\s*,\s*\[\s*\]\s*,\s*\{\s*"token"\s*:\s*"([^"]+)""""),
        Regex(""""dtsg"\s*:\s*\{\s*"token"\s*:\s*"([^"]+)""""),
        Regex("""name=["']fb_dtsg["'][^>]*value=["']([^"']+)["']""")
    )
    private val LSD_REGEXES = listOf(
        Regex(""""LSD"\s*,\s*\[\s*\]\s*,\s*\{\s*"token"\s*:\s*"([^"]+)""""),
        Regex(""""lsd"\s*:\s*"([^"]+)"""")
    )
    private val CLAIM_REGEX = Regex(""""(?:www_claim|claim)"\s*:\s*"(hmac\.[^"]+)"""")
    private val RELAY_OPERATION_DOC_ID_REGEX = Regex(
        """["']([A-Za-z0-9_]+)_instagramRelayOperation["']\s*,\s*\[\s*\]\s*,\s*(?:\(\s*)?function[^{]*\{[^}]*exports\s*=\s*["'](\d{10,24})["']"""
    )
    private val GENERIC_DOC_ID_REGEX = Regex(
        """(?:"queryID"|"id"|"doc_id"|queryID|doc_id|\bid)\s*[:=]\s*["'](\d{10,24})["']"""
    )
    private val AD_WORD_REGEX = Regex("""\bad\b""", RegexOption.IGNORE_CASE)

    private fun findDocIdNearQuery(source: String, queryName: String): String {
        if (source.isBlank() || queryName.isBlank()) return ""
        // 1) Exact Relay operation module definition: __d("<QueryName>_instagramRelayOperation",[],(...{e.exports="<doc_id>"}))
        val opPattern = Regex(
            """["']${Regex.escape(queryName)}_instagramRelayOperation["']\s*,\s*\[\s*\]\s*,\s*(?:\(\s*)?function[^{]*\{[^}]{0,220}exports\s*=\s*["'](\d{10,24})["']"""
        )
        opPattern.find(source)?.groupValues?.getOrNull(1)?.let { return it }

        // 2) Scan ALL occurrences (not just the first route-table reference)
        var searchFrom = 0
        while (searchFrom < source.length) {
            val idx = source.indexOf(queryName, searchFrom)
            if (idx < 0) break
            val start = (idx - 350).coerceAtLeast(0)
            val end = (idx + queryName.length + 700).coerceAtMost(source.length)
            val window = source.substring(start, end)
            // Prefer an ID right after queryName, then before
            val after = window.substring((idx - start).coerceAtLeast(0))
            GENERIC_DOC_ID_REGEX.find(after)?.groupValues?.getOrNull(1)?.let { return it }
            val before = window.substring(0, (idx - start).coerceAtLeast(0))
            GENERIC_DOC_ID_REGEX.findAll(before).lastOrNull()?.groupValues?.getOrNull(1)?.let { return it }
            searchFrom = idx + queryName.length
        }
        return ""
    }

    fun extractDocIdsFromText(text: String): InstagramDiscoveredDocIds {
        if (text.isBlank()) return InstagramDiscoveredDocIds()
        val relayOps = mutableMapOf<String, String>()
        RELAY_OPERATION_DOC_ID_REGEX.findAll(text).forEach { m ->
            val name = m.groupValues.getOrNull(1).orEmpty()
            val id = m.groupValues.getOrNull(2).orEmpty()
            if (name.isNotBlank() && id.isNotBlank()) {
                relayOps.putIfAbsent(name, id)
            }
        }
        fun lookup(vararg names: String): String {
            for (n in names) {
                relayOps[n]?.let { if (it.isNotBlank()) return it }
            }
            for (n in names) {
                val found = findDocIdNearQuery(text, n)
                if (found.isNotBlank()) return found
            }
            return ""
        }
        val feedTimeline = lookup(
            "PolarisFeedTimelineRootV2Query",
            "PolarisFeedTimelineQuery",
            "PolarisFeedTimelineRootQuery"
        )
        val feedPagination = lookup(
            "PolarisFeedTimelinePaginationQuery",
            "PolarisFeedTimelineRootV2Query_pagination"
        ).ifBlank { feedTimeline }
        val storiesTray = lookup(
            "PolarisStoriesV3TrayContainerQuery",
            "PolarisStoriesV3TrayQuery"
        )
        val storiesMedia = lookup(
            "PolarisStoriesV3ReelPageGalleryQuery",
            "PolarisStoriesV3ReelPageStandaloneQuery"
        )
        val profilePage = lookup(
            "PolarisProfilePageContentQuery",
            "PolarisProfilePageContentDirectQuery"
        )
        val profilePosts = lookup(
            "PolarisProfilePostsQuery",
            "PolarisProfilePostsDirectQuery",
            "PolarisProfilePostsTabContentQuery_connection",
            "PolarisProfilePostsTabContentQuery"
        )
        return InstagramDiscoveredDocIds(
            feedTimeline = feedTimeline,
            feedPagination = feedPagination,
            storiesTray = storiesTray,
            storiesMedia = storiesMedia,
            profilePage = profilePage,
            profilePosts = profilePosts
        )
    }

    fun extractScriptBundleUrls(html: String, maxUrls: Int = 12): List<String> {
        if (html.isBlank()) return emptyList()
        val urls = linkedSetOf<String>()
        SCRIPT_SRC_REGEX.findAll(html).forEach { m ->
            val raw = m.groupValues.getOrNull(1)?.replace("&amp;", "&").orEmpty()
            val lower = raw.lowercase()
            if (raw.startsWith("https://") &&
                (lower.contains("cdninstagram.com") || lower.contains("fbcdn.net"))
            ) {
                urls.add(raw)
            }
        }
        // Also scan inline JSON-escaped static.cdninstagram.com bundle URLs inside BootloaderConfig
        Regex("""https:\\/\\/static\.cdninstagram\.com\\/rsrc\.php\\/[^"'\s]+\.js[^"'\s]*""")
            .findAll(html)
            .forEach { m ->
                val unescaped = m.value.replace("\\/", "/").replace("\\u0026", "&")
                if (unescaped.startsWith("https://")) {
                    urls.add(unescaped)
                }
            }
        return urls
            .sortedByDescending { u ->
                val l = u.lowercase()
                when {
                    l.contains("polaris") && (l.contains("feed") || l.contains("profile")) -> 3
                    l.contains("polaris") -> 2
                    l.contains("rsrc.php/v4") || l.contains("rsrc.php/v3") -> 1
                    else -> 0
                }
            }
            .take(maxUrls)
    }

    fun parseHtmlBootstrap(html: String, targetStoryUserId: String = ""): InstagramHomeBootstrapData {
        if (html.isBlank()) return InstagramHomeBootstrapData()

        val rollout = ROLLOUT_REGEXES.firstNotNullOfOrNull { it.find(html)?.groupValues?.getOrNull(1) }.orEmpty()
        val fbDtsg = DTSG_REGEXES.firstNotNullOfOrNull { it.find(html)?.groupValues?.getOrNull(1) }.orEmpty()
        val lsd = LSD_REGEXES.firstNotNullOfOrNull { it.find(html)?.groupValues?.getOrNull(1) }.orEmpty()
        val claim = CLAIM_REGEX.find(html)?.groupValues?.getOrNull(1).orEmpty()
        val docIds = extractDocIdsFromText(html)

        val feedPosts = mutableListOf<InstagramPost>()
        var feedNextCursor: String? = null
        var feedHasMore = false
        var sawFeedContainer = false

        val storyReels = mutableListOf<InstagramStoryReel>()
        var sawStoryTray = false

        val storyItems = mutableListOf<InstagramStoryItem>()

        SCRIPT_JSON_REGEX.findAll(html).forEach { match ->
            val rawJson = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (rawJson.length < 2 || !rawJson.startsWith("{")) return@forEach
            val hasFeedSignal = rawJson.contains("xdt_api__v1__feed__timeline__connection") ||
                rawJson.contains("feed_items")
            val hasStoryTraySignal = rawJson.contains("xdt_api__v1__feed__reels_tray") ||
                rawJson.contains("\"tray\"")
            val hasStoryMediaSignal = rawJson.contains("xdt_api__v1__feed__reels_media") ||
                rawJson.contains("reels_media")
            if (!hasFeedSignal && !hasStoryTraySignal && !hasStoryMediaSignal) return@forEach

            val rootObj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return@forEach

            if (hasFeedSignal) {
                val connectionObjs = findAllNestedObjectsByKey(rootObj, "xdt_api__v1__feed__timeline__connection")
                for (connectionObj in connectionObjs) {
                    sawFeedContainer = true
                    val extracted = extractTimelineConnection(connectionObj)
                    feedPosts.addAll(extracted.items)
                    if (!extracted.nextMaxId.isNullOrBlank()) {
                        feedNextCursor = extracted.nextMaxId
                        feedHasMore = extracted.moreAvailable
                    }
                }
                val directFeedContainers = findAllObjectsWithKey(rootObj, "feed_items")
                for (directFeedContainer in directFeedContainers) {
                    sawFeedContainer = true
                    val page = extractFeedPageFromJson(directFeedContainer)
                    feedPosts.addAll(page.items)
                    if (feedNextCursor.isNullOrBlank() && !page.nextMaxId.isNullOrBlank()) {
                        feedNextCursor = page.nextMaxId
                        feedHasMore = page.moreAvailable
                    }
                }
            }

            if (hasStoryTraySignal) {
                val trayWrapper = findNestedObjectByKey(rootObj, "xdt_api__v1__feed__reels_tray")
                    ?: findObjectWithKey(rootObj, "tray")
                if (trayWrapper != null && (trayWrapper.has("tray") || trayWrapper.has("reels"))) {
                    sawStoryTray = true
                    storyReels.addAll(extractStoryReels(trayWrapper))
                }
            }

            if (hasStoryMediaSignal) {
                val mediaWrapper = findNestedObjectByKey(rootObj, "xdt_api__v1__feed__reels_media")
                    ?: findObjectWithKey(rootObj, "reels_media")
                if (mediaWrapper != null) {
                    storyItems.addAll(extractStoryItemsFromPayload(mediaWrapper, targetStoryUserId))
                }
            }
        }

        val ssrFeed = if (sawFeedContainer || feedPosts.isNotEmpty()) {
            InstagramPagedResult(
                items = feedPosts.distinctBy { it.id },
                nextMaxId = feedNextCursor,
                moreAvailable = feedHasMore && !feedNextCursor.isNullOrBlank()
            )
        } else null

        val ssrStories = if (sawStoryTray || storyReels.isNotEmpty()) {
            storyReels
                .distinctBy { it.user.id }
                .sortedWith(
                    compareByDescending<InstagramStoryReel> { it.hasUnseen }
                        .thenByDescending { it.latestReelMedia }
                )
        } else null

        return InstagramHomeBootstrapData(
            ajaxRolloutHash = rollout,
            fbDtsg = fbDtsg,
            lsdToken = lsd,
            wwwClaim = claim,
            feedTimelineDocId = docIds.feedTimeline,
            feedPaginationDocId = docIds.feedPagination,
            storiesTrayDocId = docIds.storiesTray,
            storiesMediaDocId = docIds.storiesMedia,
            profilePageDocId = docIds.profilePage,
            profilePostsDocId = docIds.profilePosts,
            ssrFeedPage = ssrFeed,
            ssrStoryReels = ssrStories,
            ssrStoryItems = storyItems.distinctBy { it.id }.takeIf { it.isNotEmpty() },
            html = html
        )
    }

    private fun findAllNestedObjectsByKey(
        node: Any?,
        targetKey: String,
        depth: Int = 0,
        out: MutableList<JSONObject> = mutableListOf()
    ): List<JSONObject> {
        if (node == null || depth > 24 || out.size >= 16) return out
        when (node) {
            is JSONObject -> {
                val direct = node.optJSONObject(targetKey)
                if (direct != null) {
                    out.add(direct)
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key == targetKey && direct != null) continue
                    findAllNestedObjectsByKey(node.opt(key), targetKey, depth + 1, out)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    findAllNestedObjectsByKey(node.opt(i), targetKey, depth + 1, out)
                }
            }
        }
        return out
    }

    private fun findAllObjectsWithKey(
        node: Any?,
        keyName: String,
        depth: Int = 0,
        out: MutableList<JSONObject> = mutableListOf()
    ): List<JSONObject> {
        if (node == null || depth > 24 || out.size >= 16) return out
        when (node) {
            is JSONObject -> {
                if (!node.isNull(keyName)) {
                    out.add(node)
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    findAllObjectsWithKey(node.opt(key), keyName, depth + 1, out)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    findAllObjectsWithKey(node.opt(i), keyName, depth + 1, out)
                }
            }
        }
        return out
    }

    private fun findNestedObjectByKey(node: Any?, targetKey: String, depth: Int = 0): JSONObject? {
        if (node == null || depth > 24) return null
        when (node) {
            is JSONObject -> {
                val direct = node.optJSONObject(targetKey)
                if (direct != null) return direct
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val found = findNestedObjectByKey(node.opt(key), targetKey, depth + 1)
                    if (found != null) return found
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = findNestedObjectByKey(node.opt(i), targetKey, depth + 1)
                    if (found != null) return found
                }
            }
        }
        return null
    }

    private fun findObjectWithKey(node: Any?, keyName: String, depth: Int = 0): JSONObject? {
        if (node == null || depth > 24) return null
        when (node) {
            is JSONObject -> {
                if (!node.isNull(keyName)) return node
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val found = findObjectWithKey(node.opt(key), keyName, depth + 1)
                    if (found != null) return found
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = findObjectWithKey(node.opt(i), keyName, depth + 1)
                    if (found != null) return found
                }
            }
        }
        return null
    }

    fun hasRecognizedFeedContainer(json: JSONObject): Boolean {
        if (json.optJSONArray("feed_items") != null ||
            json.optJSONArray("items") != null ||
            json.optJSONArray("posts") != null ||
            json.optJSONObject("xdt_api__v1__feed__timeline__connection") != null ||
            json.optJSONObject("xdt_api__v1__feed__user_timeline_graphql_connection") != null ||
            json.has("num_results")
        ) {
            return true
        }
        val dataObj = json.optJSONObject("data") ?: return false
        return dataObj.optJSONObject("xdt_api__v1__feed__timeline__connection") != null ||
            dataObj.optJSONObject("xdt_api__v1__feed__user_timeline_graphql_connection") != null ||
            dataObj.optJSONArray("feed_items") != null ||
            dataObj.optJSONArray("items") != null ||
            findNestedObjectByKey(dataObj, "xdt_api__v1__feed__timeline__connection") != null ||
            findNestedObjectByKey(dataObj, "xdt_api__v1__feed__user_timeline_graphql_connection") != null
    }

    fun hasRecognizedStoryTrayContainer(json: JSONObject): Boolean {
        if (json.optJSONArray("tray") != null ||
            json.optJSONArray("reels") != null ||
            json.optJSONArray("story_tray") != null ||
            json.optJSONObject("xdt_api__v1__feed__reels_tray") != null
        ) {
            return true
        }
        val dataObj = json.optJSONObject("data") ?: return false
        return dataObj.optJSONObject("xdt_api__v1__feed__reels_tray") != null ||
            dataObj.optJSONArray("tray") != null
    }

    fun extractFeedPageFromJson(
        json: JSONObject,
        fallbackOwner: InstagramUser? = null
    ): InstagramPagedResult<InstagramPost> {
        val dataObj = json.optJSONObject("data")
        val graphConn = dataObj?.optJSONObject("xdt_api__v1__feed__timeline__connection")
            ?: json.optJSONObject("xdt_api__v1__feed__timeline__connection")
            ?: dataObj?.optJSONObject("xdt_api__v1__feed__user_timeline_graphql_connection")
            ?: json.optJSONObject("xdt_api__v1__feed__user_timeline_graphql_connection")
            ?: findNestedObjectByKey(dataObj ?: json, "xdt_api__v1__feed__timeline__connection")
            ?: findNestedObjectByKey(dataObj ?: json, "xdt_api__v1__feed__user_timeline_graphql_connection")
        if (graphConn != null) {
            return extractTimelineConnection(graphConn, fallbackOwner)
        }

        val posts = extractFeedPosts(json, fallbackOwner)
        val rawNextMax = json.takeIf { !it.isNull("next_max_id") }
            ?.optString("next_max_id")
            ?.takeIf { it.isNotBlank() && it != "null" }
            ?: dataObj?.takeIf { !it.isNull("next_max_id") }
                ?.optString("next_max_id")
                ?.takeIf { it.isNotBlank() && it != "null" }
            ?: json.optJSONObject("page_info")?.takeIf { !it.isNull("end_cursor") }
                ?.optString("end_cursor")
                ?.takeIf { it.isNotBlank() && it != "null" }
        val moreAvailable = when {
            json.has("more_available") && !json.isNull("more_available") -> json.optBoolean("more_available", rawNextMax != null)
            dataObj != null && dataObj.has("more_available") && !dataObj.isNull("more_available") -> dataObj.optBoolean("more_available", rawNextMax != null)
            json.has("auto_load_more_enabled") && !json.isNull("auto_load_more_enabled") -> json.optBoolean("auto_load_more_enabled", false) && rawNextMax != null
            else -> rawNextMax != null
        }
        return InstagramPagedResult(
            items = posts.distinctBy { it.id },
            nextMaxId = rawNextMax,
            moreAvailable = moreAvailable && rawNextMax != null
        )
    }

    private fun extractTimelineConnection(
        conn: JSONObject,
        fallbackOwner: InstagramUser? = null
    ): InstagramPagedResult<InstagramPost> {
        val posts = mutableListOf<InstagramPost>()
        val edges = conn.optJSONArray("edges")
        if (edges != null) {
            for (i in 0 until edges.length()) {
                val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                extractPostsFromFeedEntry(node, posts, fallbackOwner)
            }
        }
        val pageInfo = conn.optJSONObject("page_info")
        val endCursor = pageInfo?.takeIf { !it.isNull("end_cursor") }
            ?.optString("end_cursor")
            ?.takeIf { it.isNotBlank() && it != "null" }
            ?: conn.takeIf { !it.isNull("next_max_id") }
                ?.optString("next_max_id")
                ?.takeIf { it.isNotBlank() && it != "null" }
        val hasNext = pageInfo?.optBoolean("has_next_page", endCursor != null) ?: (endCursor != null)
        return InstagramPagedResult(
            items = posts.distinctBy { it.id },
            nextMaxId = if (hasNext) endCursor else null,
            moreAvailable = hasNext && !endCursor.isNullOrBlank()
        )
    }

    fun extractFeedPosts(
        json: JSONObject,
        fallbackOwner: InstagramUser? = null
    ): List<InstagramPost> {
        val dataObj = json.optJSONObject("data")
        val graphConn = dataObj?.optJSONObject("xdt_api__v1__feed__timeline__connection")
            ?: json.optJSONObject("xdt_api__v1__feed__timeline__connection")
            ?: dataObj?.optJSONObject("xdt_api__v1__feed__user_timeline_graphql_connection")
            ?: json.optJSONObject("xdt_api__v1__feed__user_timeline_graphql_connection")
        if (graphConn != null) {
            return extractTimelineConnection(graphConn, fallbackOwner).items
        }

        val posts = mutableListOf<InstagramPost>()
        val feedItems = json.optJSONArray("feed_items")
            ?: dataObj?.optJSONArray("feed_items")
        if (feedItems != null) {
            for (i in 0 until feedItems.length()) {
                val entry = feedItems.optJSONObject(i) ?: continue
                extractPostsFromFeedEntry(entry, posts, fallbackOwner)
            }
        }
        val items = json.optJSONArray("items")
            ?: json.optJSONArray("posts")
            ?: dataObj?.optJSONArray("items")
        if (items != null) {
            for (i in 0 until items.length()) {
                val entry = items.optJSONObject(i) ?: continue
                val media = entry.optJSONObject("media") ?: entry
                if (isInjectedAdItem(entry.takeIf { it !== media }, media)) continue
                parsePost(media, fallbackOwner)?.let(posts::add)
            }
        }
        return posts.distinctBy { it.id }
    }

    private fun extractPostsFromFeedEntry(
        entry: JSONObject,
        out: MutableList<InstagramPost>,
        fallbackOwner: InstagramUser? = null
    ) {
        // Handle end-of-feed / Past Posts / Favorites grouped feed items
        val demarcator = entry.optJSONObject("end_of_feed_demarcator")
        val groups = demarcator?.optJSONObject("group_set")?.optJSONArray("groups")
        if (groups != null) {
            for (g in 0 until groups.length()) {
                val groupItems = groups.optJSONObject(g)?.optJSONArray("feed_items") ?: continue
                for (j in 0 until groupItems.length()) {
                    val subEntry = groupItems.optJSONObject(j) ?: continue
                    extractPostsFromFeedEntry(subEntry, out, fallbackOwner)
                }
            }
        }

        if (!entry.isNull("ad") && entry.optJSONObject("ad") != null) return

        val entryOwner = (entry.optJSONObject("user") ?: entry.optJSONObject("owner"))
            ?.let(::parseUser)
            ?: fallbackOwner

        val media = entry.optJSONObject("media_or_ad")
            ?: entry.optJSONObject("media")
            ?: entry.optJSONObject("explore_story")?.optJSONObject("media")
            ?: entry.optJSONObject("clips")?.optJSONObject("media")
            ?: entry.takeIf {
                (it.has("user") || it.has("owner") || it.optJSONObject("caption")?.has("user") == true || entryOwner != null) &&
                    (it.has("image_versions2") || it.has("video_versions") || it.has("carousel_media") || it.has("display_url") || it.has("display_uri"))
            }
            ?: return

        if (isInjectedAdItem(entry.takeIf { it !== media }, media)) return
        parsePost(media, entryOwner)?.let(out::add)
    }

    private fun isInjectedMetadataAd(inj: Any?): Boolean {
        return when (inj) {
            is Boolean -> inj
            is String -> inj.isNotBlank() && !inj.equals("null", true) && !inj.equals("false", true)
            is JSONObject -> {
                inj.optString("ad_id").let { it.isNotBlank() && it != "null" && it != "0" } ||
                    inj.optString("ad_title").let { it.isNotBlank() && it != "null" } ||
                    inj.optString("tracking_token").let { it.isNotBlank() && it != "null" } ||
                    inj.optString("label").let { it.contains("sponsored", ignoreCase = true) || AD_WORD_REGEX.containsMatchIn(it) } ||
                    inj.optBoolean("is_demo", false) ||
                    (inj.optJSONArray("hide_reasons_v2")?.length() ?: 0) > 0
            }
            else -> false
        }
    }

    fun isInjectedAdItem(entry: JSONObject?, media: JSONObject): Boolean {
        if (entry != null && !entry.isNull("injected") && isInjectedMetadataAd(entry.opt("injected"))) {
            return true
        }
        if (!media.isNull("injected") && isInjectedMetadataAd(media.opt("injected"))) {
            return true
        }
        if (media.optBoolean("is_ad", false) || entry?.optBoolean("is_ad", false) == true) return true
        if (media.optString("ad_action").let { it.isNotBlank() && it != "null" }) return true
        if (!media.isNull("ad_id") && media.optString("ad_id").let { it.isNotBlank() && it != "null" && it != "0" }) return true
        if (!media.isNull("dr_ad_type") && media.optInt("dr_ad_type", 0) != 0) return true
        return false
    }

    fun extractStoryReels(json: JSONObject): List<InstagramStoryReel> {
        val reels = mutableListOf<InstagramStoryReel>()
        val graphTray = json.optJSONObject("data")?.optJSONObject("xdt_api__v1__feed__reels_tray")
            ?: json.optJSONObject("xdt_api__v1__feed__reels_tray")
        val trayArr = graphTray?.optJSONArray("tray")
            ?: json.optJSONArray("tray")
            ?: json.optJSONObject("data")?.optJSONArray("tray")
            ?: json.optJSONArray("story_tray")
            ?: json.optJSONArray("reels")
        if (trayArr != null) {
            for (i in 0 until trayArr.length()) {
                val obj = trayArr.optJSONObject(i) ?: continue
                parseStoryReel(obj)?.let(reels::add)
            }
        }
        return reels.distinctBy { it.user.id }
    }

    fun extractStoryItemsFromPayload(json: JSONObject, userId: String): List<InstagramStoryItem> {
        val root = json.optJSONObject("data")?.optJSONObject("xdt_api__v1__feed__reels_media")
            ?: json.optJSONObject("xdt_api__v1__feed__reels_media")
            ?: json

        val items = mutableListOf<InstagramStoryItem>()
        val reelsMedia = root.optJSONArray("reels_media")
        if (reelsMedia != null && reelsMedia.length() > 0) {
            var matched = false
            for (i in 0 until reelsMedia.length()) {
                val reelObj = reelsMedia.optJSONObject(i) ?: continue
                val reelId = reelObj.optString("id").substringAfter(':')
                val ownerId = reelObj.optJSONObject("user")?.let { it.optString("pk").ifBlank { it.optString("id") } }.orEmpty()
                if (userId.isBlank() || reelId == userId || ownerId == userId || reelsMedia.length() == 1) {
                    parseStoryItems(reelObj.optJSONArray("items"), items)
                    matched = true
                }
            }
            if (!matched) {
                parseStoryItems(reelsMedia.optJSONObject(0)?.optJSONArray("items"), items)
            }
        }
        if (items.isEmpty()) {
            val reelsMap = root.optJSONObject("reels")
            if (reelsMap != null) {
                val directReel = reelsMap.optJSONObject(userId)
                    ?: reelsMap.optJSONObject("reel:$userId")
                    ?: run {
                        val keys = reelsMap.keys()
                        if (keys.hasNext()) reelsMap.optJSONObject(keys.next()) else null
                    }
                parseStoryItems(directReel?.optJSONArray("items"), items)
            } else {
                val reelsArr = root.optJSONArray("reels")
                if (reelsArr != null && reelsArr.length() > 0) {
                    parseStoryItems(reelsArr.optJSONObject(0)?.optJSONArray("items"), items)
                }
            }
        }
        if (items.isEmpty()) {
            val singleReel = root.optJSONObject("reel")
            parseStoryItems(singleReel?.optJSONArray("items"), items)
        }
        if (items.isEmpty()) {
            parseStoryItems(root.optJSONArray("items"), items)
        }
        return items.distinctBy { it.id }
    }

    fun parseUser(obj: JSONObject): InstagramUser {
        val friendship = obj.optJSONObject("friendship_status")
        val isFollowed = friendship?.optBoolean("following", false) == true ||
            obj.optBoolean("followed_by_viewer", false)
        val hasStory = obj.optLong("latest_reel_media", 0L) > 0L ||
            obj.optBoolean("has_active_story", false) ||
            obj.optBoolean("has_reel", false)
        return InstagramUser(
            id = obj.optString("pk").ifBlank { obj.optString("id") },
            username = obj.optString("username"),
            fullName = obj.optString("full_name"),
            profilePicUrl = obj.optJSONObject("hd_profile_pic_url_info")?.optString("url")
                .orEmpty()
                .ifBlank { obj.optString("profile_pic_url_hd") }
                .ifBlank { obj.optString("profile_pic_url") },
            isVerified = obj.optBoolean("is_verified", false),
            isPrivate = obj.optBoolean("is_private", false),
            biography = obj.optString("biography"),
            externalUrl = obj.optString("external_url"),
            postCount = obj.optInt("media_count", 0),
            followerCount = obj.optLong("follower_count", 0L),
            followingCount = obj.optLong("following_count", 0L),
            hasActiveStory = hasStory,
            isFollowedByViewer = isFollowed,
            countsKnown = obj.has("media_count") || obj.has("follower_count") || obj.has("following_count")
        )
    }

    fun parseGraphUser(obj: JSONObject): InstagramUser {
        val friendship = obj.optJSONObject("friendship_status")
        val isFollowed = obj.optBoolean("followed_by_viewer", false) ||
            friendship?.optBoolean("following", false) == true
        val hasStory = obj.optLong("latest_reel_media", 0L) > 0L ||
            obj.optBoolean("has_reel", false) ||
            obj.optBoolean("has_active_story", false)
        val hasCounts = obj.has("edge_owner_to_timeline_media") ||
            obj.has("edge_followed_by") ||
            obj.has("edge_follow") ||
            obj.has("follower_count")
        return InstagramUser(
            id = obj.optString("id"),
            username = obj.optString("username"),
            fullName = obj.optString("full_name"),
            profilePicUrl = obj.optString("profile_pic_url_hd").ifBlank { obj.optString("profile_pic_url") },
            isVerified = obj.optBoolean("is_verified", false),
            isPrivate = obj.optBoolean("is_private", false),
            biography = obj.optString("biography"),
            externalUrl = obj.optString("external_url"),
            postCount = obj.optJSONObject("edge_owner_to_timeline_media")?.optInt("count", 0)
                ?: obj.optInt("media_count", 0),
            followerCount = obj.optJSONObject("edge_followed_by")?.optLong("count", 0L)
                ?: obj.optLong("follower_count", 0L),
            followingCount = obj.optJSONObject("edge_follow")?.optLong("count", 0L)
                ?: obj.optLong("following_count", 0L),
            hasActiveStory = hasStory,
            isFollowedByViewer = isFollowed,
            countsKnown = hasCounts
        )
    }

    fun parsePost(obj: JSONObject, fallbackOwner: InstagramUser? = null): InstagramPost? {
        val id = obj.optString("id").ifBlank { obj.optString("pk") }
        if (id.isBlank()) return null
        val userObj = obj.optJSONObject("user")
            ?: obj.optJSONObject("owner")
            ?: obj.optJSONObject("caption")?.optJSONObject("user")
            ?: obj.optJSONArray("coauthor_producers")?.optJSONObject(0)
        val owner = userObj?.let(::parseUser) ?: fallbackOwner ?: return null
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
        if (mediaItems.isEmpty()) {
            if (obj.has("display_url") || obj.has("edge_sidecar_to_children")) {
                return parseGraphNodePost(obj, owner)
            }
            return null
        }
        val captionObj = obj.opt("caption")
        val captionText = when (captionObj) {
            is JSONObject -> captionObj.optString("text")
            is String -> captionObj.takeUnless { it == "null" }.orEmpty()
            else -> ""
        }.ifBlank {
            obj.optJSONObject("edge_media_to_caption")
                ?.optJSONArray("edges")
                ?.optJSONObject(0)
                ?.optJSONObject("node")
                ?.optString("text")
                .orEmpty()
        }
        val hasSaved = when {
            obj.has("has_viewer_saved") && !obj.isNull("has_viewer_saved") -> obj.optBoolean("has_viewer_saved", false)
            obj.has("viewer_has_saved") && !obj.isNull("viewer_has_saved") -> obj.optBoolean("viewer_has_saved", false)
            else -> false
        }
        val shareCount = extractShareCount(obj)
        return InstagramPost(
            id = id,
            code = obj.optString("code").ifBlank { obj.optString("shortcode") },
            owner = owner,
            caption = captionText,
            takenAtSeconds = obj.optLong("taken_at", obj.optLong("taken_at_timestamp", 0L)),
            likeCount = obj.optLong("like_count", 0L),
            commentCount = obj.optLong("comment_count", 0L),
            shareCount = shareCount,
            mediaItems = mediaItems,
            hasLiked = obj.optBoolean("has_liked", false),
            hasSaved = hasSaved,
            productType = obj.optString("product_type"),
            likeCountDisabled = obj.optBoolean("like_and_view_counts_disabled", false)
        )
    }

    private fun extractShareCount(obj: JSONObject): Long {
        val directKeys = listOf("reshare_count", "share_count", "send_count", "external_share_count")
        for (key in directKeys) {
            if (obj.has(key) && !obj.isNull(key)) {
                val value = obj.optLong(key, 0L)
                if (value > 0L) return value
            }
        }
        val clipsMeta = obj.optJSONObject("clips_metadata")
        if (clipsMeta != null) {
            for (key in directKeys) {
                val value = clipsMeta.optLong(key, 0L)
                if (value > 0L) return value
            }
        }
        val feedback = obj.optJSONObject("feedback_info")
        if (feedback != null) {
            for (key in directKeys) {
                val value = feedback.optLong(key, 0L)
                if (value > 0L) return value
            }
        }
        val shareEdge = obj.optJSONObject("edge_media_to_share")
            ?: obj.optJSONObject("edge_media_to_reshare")
        if (shareEdge != null) {
            val value = shareEdge.optLong("count", 0L)
            if (value > 0L) return value
        }
        return 0L
    }

    private fun parseMediaItem(obj: JSONObject): InstagramMediaItem? {
        val id = obj.optString("id").ifBlank { obj.optString("pk") }
        val isVideo = obj.optInt("media_type", 1) == 2 ||
            (!obj.isNull("video_versions") && (obj.optJSONArray("video_versions")?.length() ?: 0) > 0)
        val candidates = obj.optJSONObject("image_versions2")?.optJSONArray("candidates")
        val (rawBestImage, imgW, imgH) = pickBestImageCandidate(candidates)
        val bestImage = rawBestImage
            .ifBlank { obj.optString("display_uri") }
            .ifBlank { obj.optString("display_url") }
            .ifBlank { obj.optString("thumbnail_src") }
        val bestVideo = pickBestVideoVersion(obj.optJSONArray("video_versions"))
            .ifBlank { obj.optString("video_url") }
        val dashXml = obj.takeIf { !it.isNull("video_dash_manifest") }
            ?.optString("video_dash_manifest")
            ?.trim()
            ?.takeIf { it.contains("<MPD", ignoreCase = true) }
            .orEmpty()
        if (bestImage.isBlank() && bestVideo.isBlank() && dashXml.isBlank()) return null
        val origW = obj.optInt("original_width", imgW).coerceAtLeast(1)
        val origH = obj.optInt("original_height", imgH).coerceAtLeast(1)
        return InstagramMediaItem(
            id = id,
            code = obj.optString("code").ifBlank { obj.optString("shortcode") },
            isVideo = isVideo && (bestVideo.isNotBlank() || dashXml.isNotBlank()),
            imageUrl = bestImage,
            videoUrl = bestVideo,
            dashManifest = dashXml,
            width = origW,
            height = origH
        )
    }

    fun parseGraphNodePost(node: JSONObject, owner: InstagramUser): InstagramPost? {
        val id = node.optString("id").ifBlank { node.optString("pk") }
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
            code = node.optString("shortcode").ifBlank { node.optString("code") },
            owner = owner,
            caption = caption,
            takenAtSeconds = node.optLong("taken_at_timestamp", node.optLong("taken_at", 0L)),
            likeCount = node.optJSONObject("edge_liked_by")?.optLong("count", 0L)
                ?: node.optJSONObject("edge_media_preview_like")?.optLong("count", 0L)
                ?: 0L,
            commentCount = node.optJSONObject("edge_media_to_comment")?.optLong("count", 0L) ?: 0L,
            shareCount = extractShareCount(node),
            mediaItems = mediaItems,
            hasLiked = node.optBoolean("viewer_has_liked", node.optBoolean("has_liked", false)),
            hasSaved = node.optBoolean("viewer_has_saved", false),
            productType = node.optString("product_type"),
            likeCountDisabled = node.optBoolean("like_and_view_counts_disabled", false)
        )
    }

    private fun parseGraphMediaNode(node: JSONObject): InstagramMediaItem? {
        val isVideo = node.optBoolean("is_video", false)
        val imageUrl = node.optString("display_url")
            .ifBlank { node.optString("display_uri") }
            .ifBlank { node.optString("thumbnail_src") }
            .ifBlank { pickBestImageCandidate(node.optJSONObject("image_versions2")?.optJSONArray("candidates")).first }
        val videoUrl = node.optString("video_url").ifBlank {
            pickBestVideoVersion(node.optJSONArray("video_versions"))
        }
        val dashXml = node.takeIf { !it.isNull("video_dash_manifest") }
            ?.optString("video_dash_manifest")
            ?.trim()
            ?.takeIf { it.contains("<MPD", ignoreCase = true) }
            .orEmpty()
        if (imageUrl.isBlank() && videoUrl.isBlank() && dashXml.isBlank()) return null
        val dims = node.optJSONObject("dimensions")
        val w = dims?.optInt("width", 1)?.coerceAtLeast(1) ?: 1
        val h = dims?.optInt("height", 1)?.coerceAtLeast(1) ?: 1
        return InstagramMediaItem(
            id = node.optString("id"),
            code = node.optString("shortcode"),
            isVideo = isVideo && (videoUrl.isNotBlank() || dashXml.isNotBlank()),
            imageUrl = imageUrl,
            videoUrl = videoUrl,
            dashManifest = dashXml,
            width = w,
            height = h
        )
    }

    fun parseStoryReel(obj: JSONObject): InstagramStoryReel? {
        val adsReelVal = obj.opt("ads_reel")
        val isAdsReel = (adsReelVal is Boolean && adsReelVal) ||
            (adsReelVal is JSONObject && adsReelVal.length() > 0) ||
            (adsReelVal is String && adsReelVal.isNotBlank() &&
                !adsReelVal.equals("null", ignoreCase = true) &&
                !adsReelVal.equals("false", ignoreCase = true)) ||
            obj.optString("reel_type").equals("ads_reel", ignoreCase = true)
        if (isAdsReel) return null

        val userObj = obj.optJSONObject("user")
            ?: obj.optJSONObject("owner")
            ?: obj.optJSONObject("reel_owner")
            ?: return null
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
                .ifBlank { pickBestVideoVersion(obj.optJSONArray("video_resources")) }
            val dashXml = obj.takeIf { !it.isNull("video_dash_manifest") }
                ?.optString("video_dash_manifest")
                ?.trim()
                ?.takeIf { it.contains("<MPD", ignoreCase = true) }
                .orEmpty()
            if (bestImage.isBlank() && bestVideo.isBlank() && dashXml.isBlank()) continue
            val isVideo = (obj.optInt("media_type", 1) == 2 ||
                (!obj.isNull("video_versions") && (obj.optJSONArray("video_versions")?.length() ?: 0) > 0) ||
                (!obj.isNull("video_resources") && (obj.optJSONArray("video_resources")?.length() ?: 0) > 0)) &&
                (bestVideo.isNotBlank() || dashXml.isNotBlank())
            val rawDuration = obj.optDouble("video_duration", if (isVideo) 15.0 else 5.0)
            out.add(
                InstagramStoryItem(
                    id = id,
                    isVideo = isVideo,
                    imageUrl = bestImage,
                    videoUrl = bestVideo,
                    dashManifest = dashXml,
                    takenAtSeconds = obj.optLong("taken_at", 0L),
                    expiringAtSeconds = obj.optLong("expiring_at", 0L),
                    videoDurationSeconds = rawDuration.toFloat().coerceIn(3f, 60f)
                )
            )
        }
    }

    private fun pickBestImageCandidate(candidates: JSONArray?): Triple<String, Int, Int> {
        if (candidates == null || candidates.length() == 0) return Triple("", 1, 1)
        var bestUrl = ""
        var bestW = 1
        var bestH = 1
        var bestArea = -1L
        for (i in 0 until candidates.length()) {
            val c = candidates.optJSONObject(i) ?: continue
            val url = c.optString("url").trim()
            if (url.isBlank()) continue
            val w = c.optInt("width", 1).coerceAtLeast(1)
            val h = c.optInt("height", 1).coerceAtLeast(1)
            val area = w.toLong() * h.toLong()
            if (area > bestArea || (area == bestArea && w > bestW)) {
                bestArea = area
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
        var bestPixels = -1L
        var bestTypeRank = Int.MAX_VALUE
        var bestBandwidth = -1L
        for (i in 0 until versions.length()) {
            val v = versions.optJSONObject(i) ?: continue
            val url = v.optString("url").trim()
            if (url.isBlank()) continue
            val w = v.optInt("width", 0).coerceAtLeast(0)
            val h = v.optInt("height", 0).coerceAtLeast(0)
            val pixels = w.toLong() * h.toLong()
            val typeCode = v.optInt("type", 999)
            val typeRank = if (typeCode >= 100) typeCode else 999
            val bandwidth = v.optLong("bandwidth", 0L)
            val isBetter = when {
                pixels != bestPixels -> pixels > bestPixels
                typeRank != bestTypeRank -> typeRank < bestTypeRank
                else -> bandwidth > bestBandwidth
            }
            if (isBetter) {
                bestPixels = pixels
                bestTypeRank = typeRank
                bestBandwidth = bandwidth
                bestUrl = url
            }
        }
        return bestUrl
    }
    fun parseProfileFromHtml(
        html: String,
        targetUsername: String,
        viewerUserId: String = ""
    ): InstagramProfilePayload? {
        if (html.isBlank()) return null
        val targetLower = targetUsername.trim().removePrefix("@").lowercase()
        var bestUser: InstagramUser? = null
        val posts = mutableListOf<InstagramPost>()
        var nextCursor: String? = null
        var hasNext = false

        SCRIPT_JSON_REGEX.findAll(html).forEach { match ->
            val rawJson = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (rawJson.length < 2 || !rawJson.startsWith("{")) return@forEach
            val hasProfileSignal = rawJson.contains("edge_owner_to_timeline_media") ||
                rawJson.contains("xdt_api__v1__feed__user_timeline_graphql_connection") ||
                rawJson.contains("xdt_api__v1__users__web_profile_info") ||
                rawJson.contains("profile_pic_url_hd") ||
                (targetLower.isNotBlank() && rawJson.lowercase().contains("\"$targetLower\""))
            if (!hasProfileSignal) return@forEach
            val rootObj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return@forEach

            val userObj = findMatchingUserObject(rootObj, targetLower)
            if (userObj != null) {
                val parsed = if (userObj.has("edge_owner_to_timeline_media") || userObj.has("edge_followed_by")) {
                    parseGraphUser(userObj)
                } else {
                    parseUser(userObj)
                }
                if (bestUser == null || parsed.followerCount > 0 || parsed.postCount > 0 || parsed.biography.isNotBlank()) {
                    bestUser = parsed
                }
                val timeline = userObj.optJSONObject("edge_owner_to_timeline_media")
                val edges = timeline?.optJSONArray("edges")
                if (edges != null && edges.length() > 0) {
                    for (i in 0 until edges.length()) {
                        val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                        parseGraphNodePost(node, parsed)?.let(posts::add)
                    }
                    val pageInfo = timeline.optJSONObject("page_info")
                    val c = pageInfo?.takeIf { !it.isNull("end_cursor") }
                        ?.optString("end_cursor")
                        ?.takeIf { it.isNotBlank() && it != "null" }
                    if (c != null) {
                        nextCursor = c
                        hasNext = pageInfo.optBoolean("has_next_page", true)
                    }
                }
            }

            val timelineConns = findAllNestedObjectsByKey(rootObj, "xdt_api__v1__feed__user_timeline_graphql_connection")
            for (conn in timelineConns) {
                val page = extractTimelineConnection(conn, bestUser)
                posts.addAll(page.items)
                if (nextCursor.isNullOrBlank() && !page.nextMaxId.isNullOrBlank()) {
                    nextCursor = page.nextMaxId
                    hasNext = page.moreAvailable
                }
            }
        }

        val resolvedUser = bestUser ?: run {
            val profilePageId = Regex(""""profilePage_(\d+)"""").find(html)?.groupValues?.getOrNull(1)
            val fallbackId = if (profilePageId.isNullOrBlank()) {
                Regex(""""target_id"\s*:\s*"(\d+)"""").find(html)?.groupValues?.getOrNull(1)
                    ?: Regex(""""page_id"\s*:\s*"(\d+)"""").find(html)?.groupValues?.getOrNull(1)
                    ?: Regex(""""user_id"\s*:\s*"(\d+)"""").findAll(html)
                        .mapNotNull { it.groupValues.getOrNull(1) }
                        .firstOrNull { id -> viewerUserId.isBlank() || id != viewerUserId }
            } else {
                profilePageId
            }.orEmpty()
            if (fallbackId.isBlank()) return null

            val ogImage = Regex("""<meta[^>]*property=["']og:image["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1).orEmpty().replace("&amp;", "&")
            val ogTitle = Regex("""<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1).orEmpty()
            val fullName = ogTitle.substringBefore("(@").trim()
                .takeIf { it.isNotBlank() && !it.contains("Instagram", ignoreCase = true) }
                .orEmpty()
            val metaDesc = Regex(
                """<meta[^>]+(?:name=["']description["']|property=["']og:description["'])[^>]+content=["']([^"']+)["']""",
                RegexOption.IGNORE_CASE
            ).find(html)?.groupValues?.getOrNull(1).orEmpty()
            val parsedFollowers = parseMetaCount(metaDesc, "Followers")
            val parsedFollowing = parseMetaCount(metaDesc, "Following")
            val parsedPosts = parseMetaCount(metaDesc, "Posts")
            val hasMetaCounts = parsedFollowers != null || parsedFollowing != null || parsedPosts != null

            InstagramUser(
                id = fallbackId,
                username = targetLower,
                fullName = fullName,
                profilePicUrl = ogImage,
                followerCount = parsedFollowers ?: 0L,
                followingCount = parsedFollowing ?: 0L,
                postCount = parsedPosts?.toInt() ?: 0,
                countsKnown = hasMetaCounts
            )
        }

        return InstagramProfilePayload(
            user = resolvedUser,
            posts = posts.distinctBy { it.id },
            nextMaxId = if (hasNext) nextCursor else null,
            moreAvailable = hasNext && !nextCursor.isNullOrBlank()
        )
    }

    private fun parseMetaCount(metaDesc: String, label: String): Long? {
        if (metaDesc.isBlank()) return null
        val m = Regex("""([\d.,]+)\s*([KMBkmb]?)\s+${Regex.escape(label)}\b""", RegexOption.IGNORE_CASE)
            .find(metaDesc) ?: return null
        val numStr = m.groupValues.getOrNull(1)?.replace(",", "") ?: return null
        val num = numStr.toDoubleOrNull() ?: return null
        val suffix = m.groupValues.getOrNull(2)?.uppercase().orEmpty()
        val mult = when (suffix) {
            "K" -> 1_000.0
            "M" -> 1_000_000.0
            "B" -> 1_000_000_000.0
            else -> 1.0
        }
        return (num * mult).toLong()
    }

    private fun findMatchingUserObject(node: Any?, targetLower: String, depth: Int = 0): JSONObject? {
        if (node == null || depth > 24) return null
        when (node) {
            is JSONObject -> {
                val uname = node.optString("username").trim().lowercase()
                val hasUserShape = node.has("edge_owner_to_timeline_media") ||
                    node.has("edge_followed_by") ||
                    node.has("follower_count") ||
                    node.has("biography") ||
                    node.has("profile_pic_url_hd") ||
                    node.has("hd_profile_pic_url_info")
                if (hasUserShape && (targetLower.isBlank() || uname == targetLower)) {
                    return node
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val found = findMatchingUserObject(node.opt(keys.next()), targetLower, depth + 1)
                    if (found != null) return found
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = findMatchingUserObject(node.opt(i), targetLower, depth + 1)
                    if (found != null) return found
                }
            }
        }
        return null
    }
}
