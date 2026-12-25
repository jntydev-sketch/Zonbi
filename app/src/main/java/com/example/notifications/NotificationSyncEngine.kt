package com.example.notifications

import android.content.Context
import android.util.Log
import com.example.data.TestDefaults
import com.example.data.local.AppDatabase
import com.example.data.local.entity.ActorEntity
import com.example.data.local.entity.NotificationEntity
import com.example.data.local.entity.PendingUpcomingReleaseEntity
import com.example.data.local.entity.SavedCatalogBaselineEntity
import com.example.data.local.entity.SettingsEntity
import com.example.data.local.entity.StudioEntity
import com.example.data.local.entity.normalizeStudioConfigKey
import com.example.data.local.entity.parseStudioLogoConfigs
import com.example.data.repository.GoonyRepository
import com.example.data.util.ActorPhotoFraming
import com.example.data.util.PendingSystemNotification
import com.example.data.util.SceneNotificationHelper
import com.example.data.util.SceneReleasePolicy
import com.example.network.BatchProbeSourceRequest
import com.example.network.CustomPornhubCatalogue
import com.example.network.CustomXhamsterCatalogue
import com.example.network.OnlyhavenCreator
import com.example.network.OnlyhavenCreatorPostSortMode
import com.example.network.OnlyhavenScraper
import com.example.network.PawchiveScraper
import com.example.network.PornhubProfileSort
import com.example.network.PornhubScraper
import com.example.network.PornhubVideoItem
import com.example.network.SceneProbeEntry
import com.example.network.SceneProbeResult
import com.example.network.SexMexScraper
import com.example.network.StashDbApiService
import com.example.network.StashPerformer
import com.example.network.StashScene
import com.example.network.StashSceneLink
import com.example.network.XhamsterCatalogScraper
import com.example.network.XhamsterProfileSort
import com.example.network.XhamsterQualityFilter
import com.example.network.XhamsterVideoItem
import com.example.ui.screens.cleanPerformerName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

data class FullNotificationSyncResult(
    val newNotificationsCount: Int,
    val actorCatalogUpdates: Map<String, List<StashScene>>,
    val studioCatalogUpdates: Map<String, List<StashScene>>,
    val sexMexCatalogScenes: List<StashScene> = emptyList(),
    val pornhubCatalogUpdates: Map<String, List<StashScene>> = emptyMap(),
    val xhamsterCatalogUpdates: Map<String, List<StashScene>> = emptyMap(),
    val timestampMs: Long,
    val success: Boolean
)

/**
 * Headless, process-safe notification sync coordinator shared between Android WorkManager
 * background jobs and the foreground ViewModel.
 *
 * Guarantees:
 * - Strict Same-Day Release Gate: only scenes whose exact calendar release date matches today
 *   generate alerts; historical/backfilled/undated scenes are silently enrolled in baselines.
 * - Priority-Ordered Actor-First Deduplication: Saved Actors -> Enabled Pornhub/xHamster Catalogues
 *   -> Saved Studios & Enabled SexMex Catalogue. Duplicate scene IDs collapse to a single alert
 *   preferring the Saved Actress.
 * - Verified Same-Day Promotion: queued pre-release scenes promote only on their exact release day
 *   and only when their source sync succeeded.
 */
object NotificationSyncEngine {
    private const val TAG = "NotificationSyncEngine"
    private const val MIN_SYNC_COOLDOWN_MS = 20_000L
    private const val MICRO_PROBE_ACTOR_PER_PAGE = 12
    private const val MICRO_PROBE_STUDIO_PER_PAGE = 16
    private const val MICRO_PROBE_PER_PAGE = 12
    private const val ONLYHAVEN_PROBE_LIMIT = 12
    private const val MAX_KNOWN_SCENE_IDS = 600
    internal const val MAX_STORED_NOTIFICATIONS = 250
    const val SEXMEX_CATALOG_ID = "SEXMEX_LATEST"
    private const val VAULT_PREFS_NAME = "vault_prefs"
    private const val ONLYHAVEN_SAVED_CREATORS_PREFS = "onlyhaven_saved_creators_prefs"
    private const val PAWCHIVE_SAVED_CREATORS_PREFS = "pawchive_saved_creators_prefs"
    private const val DEDUP_PREFS_NAME = "background_notif_sync_prefs"
    private const val KEY_INBOX_DEDUP_V1_DONE = "inbox_dedup_v1_done"
    private const val KEY_INBOX_DEDUP_V2_DONE = "inbox_dedup_v2_done"

    private val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val fullSyncMutex = Mutex()
    private val sceneDedupMutex = Mutex()
    private val sourceMutexes = ConcurrentHashMap<String, Mutex>()

    private fun sourceMutexFor(sourceKey: String): Mutex =
        sourceMutexes.computeIfAbsent(sourceKey) { Mutex() }

    private fun shouldRedactLockScreen(settings: SettingsEntity): Boolean =
        settings.betaTestPrivacy || settings.isPasscodeEnabled

    @Volatile
    private var lastCompletedFullSyncMs: Long = 0L

    fun markRecentSyncActivity(timestampMs: Long = System.currentTimeMillis()) {
        lastCompletedFullSyncMs = timestampMs
    }

    fun actorBaselineKey(actorName: String): String =
        "ACTOR:${cleanPerformerName(actorName).ifBlank { actorName.trim() }.lowercase(Locale.US)}"

    private const val KEY_MISSING_STASH_AVATARS_JSON = "missing_stash_avatar_cache_json"
    private const val MISSING_AVATAR_TTL_MS = 24L * 60L * 60L * 1000L
    private const val MAX_MISSING_AVATAR_ENTRIES = 300

    internal fun shouldSkipStashAvatarLookup(
        context: Context,
        performerName: String,
        isJavStash: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val clean = normalizeSexMexPerformerNameForDisplay(performerName)
            .ifBlank { cleanPerformerName(performerName).ifBlank { performerName.trim() } }
            .lowercase(Locale.US)
        if (clean.isBlank()) return true
        val cacheKey = "${if (isJavStash) "J" else "M"}:$clean"
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(DEDUP_PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_MISSING_STASH_AVATARS_JSON, null) ?: return@runCatching false
            val obj = JSONObject(raw)
            val failedAt = obj.optLong(cacheKey, 0L)
            failedAt > 0L && (nowMs - failedAt) < MISSING_AVATAR_TTL_MS
        }.getOrDefault(false)
    }

    internal fun recordMissingStashAvatar(
        context: Context,
        performerName: String,
        isJavStash: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val clean = normalizeSexMexPerformerNameForDisplay(performerName)
            .ifBlank { cleanPerformerName(performerName).ifBlank { performerName.trim() } }
            .lowercase(Locale.US)
        if (clean.isBlank()) return
        val cacheKey = "${if (isJavStash) "J" else "M"}:$clean"
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(DEDUP_PREFS_NAME, Context.MODE_PRIVATE)
            val existing = prefs.getString(KEY_MISSING_STASH_AVATARS_JSON, null)?.let {
                runCatching { JSONObject(it) }.getOrNull()
            } ?: JSONObject()
            existing.put(cacheKey, nowMs)
            // Prune expired / oldest entries
            val entries = mutableListOf<Pair<String, Long>>()
            val keys = existing.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val ts = existing.optLong(k, 0L)
                if (ts > 0L && (nowMs - ts) < MISSING_AVATAR_TTL_MS) {
                    entries.add(k to ts)
                }
            }
            val pruned = JSONObject()
            entries.sortedByDescending { it.second }.take(MAX_MISSING_AVATAR_ENTRIES).forEach { (k, ts) ->
                pruned.put(k, ts)
            }
            prefs.edit().putString(KEY_MISSING_STASH_AVATARS_JSON, pruned.toString()).apply()
        }
    }

    internal fun clearMissingStashAvatar(
        context: Context,
        performerName: String,
        isJavStash: Boolean = false
    ) {
        val clean = normalizeSexMexPerformerNameForDisplay(performerName)
            .ifBlank { cleanPerformerName(performerName).ifBlank { performerName.trim() } }
            .lowercase(Locale.US)
        if (clean.isBlank()) return
        val cacheKey = "${if (isJavStash) "J" else "M"}:$clean"
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(DEDUP_PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_MISSING_STASH_AVATARS_JSON, null) ?: return@runCatching
            val obj = JSONObject(raw)
            if (obj.has(cacheKey)) {
                obj.remove(cacheKey)
                prefs.edit().putString(KEY_MISSING_STASH_AVATARS_JSON, obj.toString()).apply()
            }
        }
    }

    internal fun buildSexMexActorNotificationId(rawName: String, canonicalSceneId: String): String {
        val cleanName = normalizeSexMexPerformerNameForDisplay(rawName)
            .ifBlank { SexMexScraper.stripSexMexCatalogSuffix(rawName).trim() }
        val cleanKey = cleanName.trim().lowercase(Locale.US).replace(WHITESPACE_REGEX, "_")
        return "ACTOR_${cleanKey}_$canonicalSceneId"
    }

    internal fun legacySexMexActorBaselineKey(actor: ActorEntity): String {
        val stripped = SexMexScraper.stripSexMexCatalogSuffix(actor.name)
        val clean = cleanPerformerName(stripped).ifBlank { stripped.trim() }.lowercase(Locale.US)
        val idSuffix = actor.id.trim().lowercase(Locale.US)
        return if (idSuffix.isNotEmpty()) "SEXMEX_ACTOR:${clean}_$idSuffix" else "SEXMEX_ACTOR:$clean"
    }

    fun actorBaselineKey(actor: ActorEntity): String {
        return when {
            SexMexScraper.isSexMexActorId(actor.stashDbId) -> {
                val idSuffix = actor.id.trim().lowercase(Locale.US)
                if (idSuffix.isNotEmpty()) {
                    "SEXMEX_ACTOR_ID:$idSuffix"
                } else {
                    val stripped = SexMexScraper.stripSexMexCatalogSuffix(actor.name)
                    val clean = cleanPerformerName(stripped).ifBlank { stripped.trim() }.lowercase(Locale.US)
                    "SEXMEX_ACTOR:$clean"
                }
            }
            actor.isJavStash -> {
                val clean = cleanPerformerName(actor.name).ifBlank { actor.name.trim() }.lowercase(Locale.US)
                "JAV_ACTOR:$clean"
            }
            else -> actorBaselineKey(actor.name)
        }
    }

    private suspend fun getOrMigrateSexMexActorBaseline(
        repository: GoonyRepository,
        actor: ActorEntity
    ): SavedCatalogBaselineEntity? {
        val primaryKey = actorBaselineKey(actor)
        repository.getBaselineByKey(primaryKey)?.let { return it }
        val legacyKey = legacySexMexActorBaselineKey(actor)
        if (legacyKey != primaryKey) {
            val legacy = repository.getBaselineByKey(legacyKey)
            if (legacy != null) {
                val migrated = legacy.copy(sourceKey = primaryKey, updatedAt = System.currentTimeMillis())
                repository.upsertBaseline(migrated)
                repository.deleteBaselineByKey(legacyKey)
                return migrated
            }
        }
        return null
    }

    fun studioBaselineKey(studioName: String): String =
        "STUDIO:${studioName.trim().lowercase(Locale.US)}"

    fun studioBaselineKey(studio: StudioEntity): String {
        val clean = studio.name.trim().lowercase(Locale.US)
        return if (studio.isJavStash) "JAV_STUDIO:$clean" else "STUDIO:$clean"
    }

    fun catalogueBaselineKey(catalogId: String): String =
        "CATALOGUE:${catalogId.trim().lowercase(Locale.US)}"

    fun onlyhavenCreatorBaselineKey(creator: OnlyhavenCreator): String =
        "ONLYHAVEN_CREATOR:${creator.service.trim().lowercase(Locale.US)}_${creator.id.trim().lowercase(Locale.US)}"

    internal fun canonicalSceneId(rawId: String): String {
        val trimmed = rawId.trim()
        if (trimmed.isEmpty()) return ""
        return when {
            trimmed.contains("sexmex.xxx", ignoreCase = true) ||
                trimmed.startsWith("/tour/updates/", ignoreCase = true) -> {
                SexMexScraper.canonicalizeSceneUrl(trimmed) ?: trimmed
            }
            trimmed.startsWith("ph_", ignoreCase = true) -> "ph_${trimmed.substring(3).trim()}"
            trimmed.startsWith("xh_", ignoreCase = true) -> "xh_${trimmed.substring(3).trim()}"
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed.trimEnd('/')
            else -> trimmed
        }
    }

    internal fun normalizeSexMexPerformerNameForDisplay(raw: String): String {
        val stripped = SexMexScraper.stripSexMexCatalogSuffix(raw)
        val normalized = SexMexScraper.normalizePerformerName(stripped)
            .ifBlank { cleanPerformerName(stripped).ifBlank { stripped.trim() } }
        if (normalized.isBlank()) return ""
        if (normalized.equals("SexMex", ignoreCase = true) ||
            SexMexScraper.isGenericNonPerformerLabel(normalized)
        ) {
            return ""
        }
        return normalized
    }

    internal fun cleanSexMexScenePerformers(scene: StashScene): StashScene {
        val sanitized = SexMexScraper.sanitizeSexMexScenePerformers(scene)
        fun cleanList(performers: List<StashPerformer>): List<StashPerformer> {
            return performers.mapNotNull { perf ->
                val cleanName = normalizeSexMexPerformerNameForDisplay(perf.name)
                if (cleanName.isBlank()) null else perf.copy(name = cleanName)
            }.distinctBy { it.name.lowercase() }
        }
        val cleanedFemale = cleanList(sanitized.femalePerformers)
        val cleanedAll = if (sanitized.allPerformers.isNotEmpty()) {
            cleanList(sanitized.allPerformers)
        } else {
            cleanedFemale
        }
        return sanitized.copy(
            femalePerformers = cleanedFemale,
            allPerformers = cleanedAll
        )
    }

    internal fun findMatchingFollowedSexMexActor(
        actors: List<ActorEntity>,
        scene: StashScene
    ): ActorEntity? {
        if (actors.isEmpty()) return null
        val sexMexActors = actors.filter { SexMexScraper.isSexMexActorId(it.stashDbId) }
        if (sexMexActors.isEmpty()) return null
        val candidates = (scene.femalePerformers + scene.allPerformers).distinctBy {
            "${it.id.trim().lowercase()}|${it.name.trim().lowercase()}"
        }
        for (perf in candidates) {
            val cleanName = normalizeSexMexPerformerNameForDisplay(perf.name).ifBlank { perf.name }
            ActorPhotoFraming.findMatchingSexMexActor(
                actors = sexMexActors,
                rawPerformerId = perf.id,
                name = cleanName
            )?.let { return it }
        }
        return null
    }

    internal fun extractCleanSexMexPerformerNames(
        sceneJson: String,
        fallbackSourceType: String = "",
        fallbackSourceName: String = ""
    ): List<String> {
        val femaleNames = mutableListOf<String>()
        val anyNames = mutableListOf<String>()
        if (sceneJson.isNotBlank()) {
            runCatching {
                val obj = JSONObject(sceneJson)
                val arr = obj.optJSONArray("performers")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val p = arr.optJSONObject(i) ?: continue
                        val rawName = p.optString("name").trim()
                        val clean = normalizeSexMexPerformerNameForDisplay(rawName)
                        if (clean.isBlank()) continue
                        anyNames.add(clean)
                        val gender = p.optString("gender").trim()
                        if (!gender.equals("MALE", ignoreCase = true) &&
                            !gender.equals("TRANSGENDER_MALE", ignoreCase = true)
                        ) {
                            femaleNames.add(clean)
                        }
                    }
                }
            }
        }
        val preferred = femaleNames.ifEmpty { anyNames }.distinctBy { it.lowercase() }
        if (preferred.isNotEmpty()) return preferred
        if (fallbackSourceType.equals("ACTOR", ignoreCase = true)) {
            val cleanFallback = normalizeSexMexPerformerNameForDisplay(fallbackSourceName)
            if (cleanFallback.isNotBlank()) return listOf(cleanFallback)
        }
        return emptyList()
    }

    internal fun findMatchingFollowedSexMexActorForNotification(
        actors: List<ActorEntity>,
        notification: NotificationEntity
    ): ActorEntity? {
        if (actors.isEmpty()) return null
        val sexMexActors = actors.filter { SexMexScraper.isSexMexActorId(it.stashDbId) }
        if (sexMexActors.isEmpty()) return null

        if (notification.sceneJson.isNotBlank()) {
            val parsedPerformers = runCatching {
                val obj = JSONObject(notification.sceneJson)
                val arr = obj.optJSONArray("performers") ?: return@runCatching emptyList<Pair<String, String>>()
                val female = mutableListOf<Pair<String, String>>()
                val other = mutableListOf<Pair<String, String>>()
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    val pId = p.optString("id").trim()
                    val pName = normalizeSexMexPerformerNameForDisplay(p.optString("name").trim())
                    if (pId.isEmpty() && pName.isEmpty()) continue
                    val gender = p.optString("gender").trim()
                    if (!gender.equals("MALE", ignoreCase = true) &&
                        !gender.equals("TRANSGENDER_MALE", ignoreCase = true)
                    ) {
                        female.add(pId to pName)
                    } else {
                        other.add(pId to pName)
                    }
                }
                female + other
            }.getOrDefault(emptyList())

            for ((pId, pName) in parsedPerformers) {
                ActorPhotoFraming.findMatchingSexMexActor(
                    actors = sexMexActors,
                    rawPerformerId = pId,
                    name = pName
                )?.let { return it }
            }
        }

        if (notification.sourceType.equals("ACTOR", ignoreCase = true) &&
            SexMexScraper.isSexMexActorId(notification.sourceId)
        ) {
            return ActorPhotoFraming.findMatchingSexMexActor(
                actors = sexMexActors,
                rawPerformerId = notification.sourceId,
                name = notification.sourceName
            )
        }
        return null
    }

    private data class SceneStudioMetadata(
        val studioId: String?,
        val studioName: String?,
        val studioLogo: String?,
        val parentStudioId: String?,
        val parentStudioName: String?
    )

    private fun extractSceneStudioMetadata(
        studioId: String?,
        studioName: String?,
        studioLogo: String?,
        sceneJson: String
    ): SceneStudioMetadata {
        val cleanStudioId = studioId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanStudioName = studioName?.trim()?.takeIf { it.isNotEmpty() }
        val cleanStudioLogo = studioLogo?.trim()?.takeIf { it.isNotEmpty() }
        if (sceneJson.isBlank()) {
            return SceneStudioMetadata(
                studioId = cleanStudioId,
                studioName = cleanStudioName,
                studioLogo = cleanStudioLogo,
                parentStudioId = null,
                parentStudioName = null
            )
        }
        return runCatching {
            val obj = JSONObject(sceneJson)
            SceneStudioMetadata(
                studioId = obj.optString("studioId").trim().takeIf { it.isNotEmpty() } ?: cleanStudioId,
                studioName = obj.optString("studioName").trim().takeIf { it.isNotEmpty() } ?: cleanStudioName,
                studioLogo = obj.optString("studioLogo").trim().takeIf { it.isNotEmpty() } ?: cleanStudioLogo,
                parentStudioId = obj.optString("parentStudioId").trim().takeIf { it.isNotEmpty() },
                parentStudioName = obj.optString("parentStudioName").trim().takeIf { it.isNotEmpty() }
            )
        }.getOrElse {
            SceneStudioMetadata(
                studioId = cleanStudioId,
                studioName = cleanStudioName,
                studioLogo = cleanStudioLogo,
                parentStudioId = null,
                parentStudioName = null
            )
        }
    }

    internal fun isDirectStudioAttribution(
        sourceType: String,
        sourceId: String,
        sourceName: String,
        studioId: String?,
        studioName: String?,
        sceneJson: String = ""
    ): Boolean {
        if (!sourceType.equals("STUDIO", ignoreCase = true)) return false
        val cleanSourceId = sourceId.trim()
        val cleanSourceName = sourceName.trim()
        val quickStudioId = studioId?.trim().orEmpty()
        val quickStudioName = studioName?.trim().orEmpty()

        if (quickStudioId.isNotEmpty() && cleanSourceId.isNotEmpty() && cleanSourceId.equals(quickStudioId, ignoreCase = true)) {
            return true
        }
        if (quickStudioName.isNotEmpty() && cleanSourceName.isNotEmpty() && cleanSourceName.equals(quickStudioName, ignoreCase = true)) {
            return true
        }

        val meta = if (quickStudioId.isEmpty() && quickStudioName.isEmpty() && sceneJson.isNotBlank()) {
            extractSceneStudioMetadata(studioId, studioName, null, sceneJson)
        } else {
            SceneStudioMetadata(
                studioId = quickStudioId.takeIf { it.isNotEmpty() },
                studioName = quickStudioName.takeIf { it.isNotEmpty() },
                studioLogo = null,
                parentStudioId = null,
                parentStudioName = null
            )
        }

        val effectiveStudioId = meta.studioId.orEmpty()
        val effectiveStudioName = meta.studioName.orEmpty()
        if (effectiveStudioId.isNotEmpty() && cleanSourceId.isNotEmpty() && cleanSourceId.equals(effectiveStudioId, ignoreCase = true)) {
            return true
        }
        if (effectiveStudioName.isNotEmpty() && cleanSourceName.isNotEmpty() && cleanSourceName.equals(effectiveStudioName, ignoreCase = true)) {
            return true
        }
        if (effectiveStudioId.isNotEmpty() || effectiveStudioName.isNotEmpty()) {
            return false
        }
        return true
    }

    internal fun sourcePriorityRank(
        sourceType: String,
        sourceId: String,
        sourceName: String = "",
        studioId: String? = null,
        studioName: String? = null,
        sceneJson: String = ""
    ): Int {
        return when {
            sourceType.equals("ACTOR", ignoreCase = true) -> 4
            sourceType.equals("ONLYHAVEN_CREATOR", ignoreCase = true) -> 3
            sourceType.equals("CATALOGUE", ignoreCase = true) && (
                sourceId.startsWith(PornhubScraper.CUSTOM_CATALOGUE_ID_PREFIX, ignoreCase = true) ||
                    sourceId.startsWith(XhamsterCatalogScraper.CUSTOM_CATALOGUE_ID_PREFIX, ignoreCase = true)
                ) -> 3
            sourceType.equals("STUDIO", ignoreCase = true) -> {
                if (isDirectStudioAttribution(sourceType, sourceId, sourceName, studioId, studioName, sceneJson)) {
                    2
                } else {
                    1
                }
            }
            else -> 1
        }
    }

    internal fun sourcePriorityRank(entity: NotificationEntity): Int =
        sourcePriorityRank(
            sourceType = entity.sourceType,
            sourceId = entity.sourceId,
            sourceName = entity.sourceName,
            studioId = entity.studioId,
            studioName = entity.studioName,
            sceneJson = entity.sceneJson
        )

    internal fun sourcePriorityRank(pending: PendingUpcomingReleaseEntity): Int =
        sourcePriorityRank(
            sourceType = pending.sourceType,
            sourceId = pending.sourceId,
            sourceName = pending.sourceName,
            studioId = pending.studioId,
            studioName = pending.studioName,
            sceneJson = pending.sceneJson
        )

    internal fun findMatchingSavedSubStudio(
        savedStudios: List<StudioEntity>,
        sceneStudioId: String?,
        sceneStudioName: String?,
        isJavStash: Boolean,
        currentSourceId: String,
        currentSourceName: String
    ): StudioEntity? {
        if (savedStudios.isEmpty()) return null
        val cleanSceneStudioId = sceneStudioId?.trim().orEmpty()
        val cleanSceneStudioName = sceneStudioName?.trim().orEmpty()
        if (cleanSceneStudioId.isEmpty() && cleanSceneStudioName.isEmpty()) return null

        val cleanCurrentId = currentSourceId.trim()
        val cleanCurrentName = currentSourceName.trim()
        if (cleanSceneStudioId.isNotEmpty() && cleanCurrentId.isNotEmpty() &&
            cleanCurrentId.equals(cleanSceneStudioId, ignoreCase = true)
        ) {
            return null
        }
        if (cleanSceneStudioName.isNotEmpty() && cleanCurrentName.isNotEmpty() &&
            cleanCurrentName.equals(cleanSceneStudioName, ignoreCase = true)
        ) {
            return null
        }

        val candidates = savedStudios.filter { it.isJavStash == isJavStash }
        val matched = (if (cleanSceneStudioId.isNotEmpty()) {
            candidates.firstOrNull { saved ->
                saved.stashDbId?.trim()?.equals(cleanSceneStudioId, ignoreCase = true) == true
            }
        } else null) ?: if (cleanSceneStudioName.isNotEmpty()) {
            candidates.firstOrNull { saved ->
                saved.name.trim().equals(cleanSceneStudioName, ignoreCase = true)
            }
        } else null

        if (matched != null && matched.name.trim().equals(cleanCurrentName, ignoreCase = true)) {
            return null
        }
        return matched
    }

    private fun resolveStudioSourceId(studio: StudioEntity, fallbackStudioId: String?): String =
        studio.stashDbId?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackStudioId?.trim()?.takeIf { it.isNotEmpty() }
            ?: studio.id

    private fun resolveStudioLogoUrl(studio: StudioEntity, fallbackLogo: String?): String =
        studio.logoUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: studio.imageUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackLogo?.trim()?.takeIf { it.isNotEmpty() }
            ?: StashDbApiService.getCachedStudioLogo(studio.name).orEmpty()

    private fun resolveStudioBgColorHex(
        studio: StudioEntity,
        settings: SettingsEntity,
        fallbackBgColorHex: String? = null
    ): String? {
        val directBg = studio.logoBgColor?.trim()?.takeIf { it.isNotEmpty() }
        if (directBg != null) return directBg
        val configKey = normalizeStudioConfigKey(studio.name)
        if (configKey.isNotEmpty()) {
            val fromSettings = parseStudioLogoConfigs(settings.studioLogoConfigsJson)[configKey]
                ?.circleBgColorHex
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            if (fromSettings != null) return fromSettings
        }
        return fallbackBgColorHex?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun readDeletedCatalogIds(context: Context): Set<String> {
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(VAULT_PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString("deleted_catalog_ids_json", null).orEmpty()
            if (raw.isBlank()) return@runCatching emptySet()
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i).trim()
                    if (id.isNotEmpty()) add(id)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun readCustomPornhubCatalogues(context: Context): List<CustomPornhubCatalogue> {
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(VAULT_PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString("custom_pornhub_catalogues_json", null).orEmpty()
            if (raw.isBlank()) return@runCatching emptyList()
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("modelName").trim()
                    val url = obj.optString("profileUrl").trim()
                    if (id.isNotEmpty() && name.isNotEmpty() && url.isNotEmpty()) {
                        add(
                            CustomPornhubCatalogue(
                                id = id,
                                modelName = name,
                                profileUrl = url,
                                avatarUrl = obj.optString("avatarUrl").trim(),
                                badgeType = obj.optString("badgeType", "Pornstar").ifBlank { "Pornstar" },
                                addedAt = obj.optLong("addedAt", 0L)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun readCustomXhamsterCatalogues(context: Context): List<CustomXhamsterCatalogue> {
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(VAULT_PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString("custom_xhamster_catalogues_json", null).orEmpty()
            if (raw.isBlank()) return@runCatching emptyList()
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("modelName").trim()
                    val url = obj.optString("profileUrl").trim()
                    if (id.isNotEmpty() && name.isNotEmpty() && url.isNotEmpty()) {
                        add(
                            CustomXhamsterCatalogue(
                                id = id,
                                modelName = name,
                                profileUrl = url,
                                avatarUrl = obj.optString("avatarUrl").trim(),
                                badgeType = obj.optString("badgeType", "Pornstar").ifBlank { "Pornstar" },
                                addedAt = obj.optLong("addedAt", 0L)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    internal fun readSavedOnlyhavenCreators(context: Context): List<OnlyhavenCreator> {
        fun readFromPrefs(prefsName: String): List<OnlyhavenCreator> = runCatching {
            val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            val raw = prefs.getString("saved_creators_json", null).orEmpty()
            if (raw.isBlank()) return@runCatching emptyList()
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    val service = obj.optString("service", "onlyfans").trim().ifBlank { "onlyfans" }
                    if (id.isNotEmpty()) {
                        val displayName = obj.optString("displayName", name).trim().ifBlank { name.ifBlank { id } }
                        val isPawchive = PawchiveScraper.isPawchiveService(service)
                        add(
                            OnlyhavenCreator(
                                id = id,
                                name = name.ifBlank { displayName },
                                displayName = displayName,
                                service = service,
                                profileUrl = obj.optString("profileUrl").trim().ifBlank {
                                    if (isPawchive) {
                                        PawchiveScraper.buildCreatorProfileUrl(service, id)
                                    } else {
                                        "https://cum.st/creators/$service/$id?display=collages"
                                    }
                                },
                                avatarUrl = obj.optString("avatarUrl").trim().ifBlank {
                                    if (isPawchive) {
                                        PawchiveScraper.buildCreatorAvatarUrl(service, id)
                                    } else {
                                        "https://img.cum.st/creator/$service/$id/avatar.webp"
                                    }
                                },
                                headerUrl = obj.optString("headerUrl").trim().ifBlank {
                                    if (isPawchive) {
                                        PawchiveScraper.buildCreatorBannerUrl(service, id)
                                    } else {
                                        "https://img.cum.st/creator/$service/$id/header.webp"
                                    }
                                },
                                postCount = obj.optInt("postCount", 0),
                                videoCount = obj.optInt("videoCount", 0),
                                imageCount = obj.optInt("imageCount", 0),
                                savedAt = obj.optLong("savedAt", 0L)
                            )
                        )
                    }
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to parse saved creators from $prefsName", err)
        }.getOrDefault(emptyList())

        return (readFromPrefs(ONLYHAVEN_SAVED_CREATORS_PREFS) + readFromPrefs(PAWCHIVE_SAVED_CREATORS_PREFS))
            .distinctBy { "${it.service.trim().lowercase(Locale.US)}_${it.id.trim().lowercase(Locale.US)}" }
    }

    private fun persistCustomCatalogueAvatarIfBlank(
        context: Context,
        prefsKey: String,
        catalogueId: String,
        avatarUrl: String
    ) {
        val cleanAvatar = avatarUrl.trim()
        if (cleanAvatar.isEmpty() || catalogueId.isBlank()) return
        runCatching {
            val prefs = context.getSharedPreferences(VAULT_PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(prefsKey, null).orEmpty()
            if (raw.isBlank()) return@runCatching
            val arr = JSONArray(raw)
            var changed = false
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optString("id").trim().equals(catalogueId.trim(), ignoreCase = true)) {
                    if (obj.optString("avatarUrl").trim().isEmpty()) {
                        obj.put("avatarUrl", cleanAvatar)
                        changed = true
                    }
                    break
                }
            }
            if (changed) {
                prefs.edit().putString(prefsKey, arr.toString()).apply()
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to persist resolved catalogue avatar for $catalogueId", err)
        }
    }

    private fun formatEpochMillisToLocalIsoDate(millis: Long?): String? {
        if (millis == null || millis <= 0L) return null
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                timeZone = TimeZone.getDefault()
            }.format(Date(millis))
        }.getOrNull()
    }

    private fun resolveVerifiedDateIsoFromMillisOrLabel(
        uploadDateMillis: Long?,
        formattedDate: String?,
        rawRelativeText: String? = null
    ): String? {
        formatEpochMillisToLocalIsoDate(uploadDateMillis)?.let { return it }
        val formattedClean = formattedDate?.trim().orEmpty()
        if (formattedClean.isNotEmpty()) {
            val key = SceneReleasePolicy.parseDateKey(formattedClean)
            if (key != null) {
                val y = key / 10_000
                val m = (key / 100) % 100
                val d = key % 100
                return String.format(Locale.US, "%04d-%02d-%02d", y, m, d)
            }
        }
        val rel = rawRelativeText?.trim()?.lowercase(Locale.US).orEmpty()
        if (rel.isNotEmpty()) {
            val parsedMillis = PornhubScraper.formatRawPornhubDate(rel).first
            formatEpochMillisToLocalIsoDate(parsedMillis)?.let { return it }
            if (rel == "today" || rel.contains("just now")) {
                return formatEpochMillisToLocalIsoDate(System.currentTimeMillis())
            }
        }
        return null
    }

    private fun mapPornhubItemForNotification(
        item: PornhubVideoItem,
        catalogue: CustomPornhubCatalogue
    ): StashScene {
        val sceneId = canonicalSceneId(
            if (item.id.startsWith("ph_", ignoreCase = true)) item.id.trim() else "ph_${item.id.trim()}"
        )
        val verifiedDate = resolveVerifiedDateIsoFromMillisOrLabel(
            uploadDateMillis = item.uploadDateMillis,
            formattedDate = item.formattedDate,
            rawRelativeText = item.uploadDateText
        )
        val parsedDur = item.durationSeconds
            ?: StashDbApiService.parseDurationToSeconds(item.duration)
        val upgradedCover = PornhubScraper.upgradeThumbnailToHighRes(item.coverUrl).ifBlank { item.coverUrl }
        val fallbackCover = item.fallbackCoverUrl?.takeIf { it.isNotBlank() && it != upgradedCover }
            ?: item.coverUrl.takeIf { it.isNotBlank() && it != upgradedCover }

        val performers = if (item.performers.isNotEmpty()) {
            item.performers.map { chip ->
                StashPerformer(
                    id = chip.profileUrl?.takeIf { it.isNotBlank() }?.let {
                        PornhubScraper.buildActorProfilePerformerId(it)
                    } ?: "ph_performer_${chip.name.lowercase(Locale.US)}",
                    name = chip.name,
                    gender = "",
                    imageUrl = chip.avatarUrl?.takeIf { it.isNotBlank() }
                        ?: if (chip.name.equals(catalogue.modelName, ignoreCase = true)) catalogue.avatarUrl.takeIf { it.isNotBlank() } else null
                )
            }
        } else {
            listOf(
                StashPerformer(
                    id = PornhubScraper.buildActorProfilePerformerId(catalogue.profileUrl),
                    name = catalogue.modelName,
                    gender = "",
                    imageUrl = catalogue.avatarUrl.takeIf { it.isNotBlank() }
                )
            )
        }

        return StashScene(
            id = sceneId,
            title = item.title,
            date = verifiedDate,
            coverUrl = upgradedCover,
            fallbackCoverUrl = fallbackCover,
            studioId = "pornhub",
            studioName = "PornHub",
            studioLogo = PornhubScraper.PORNHUB_LANDSCAPE_LOGO_URL,
            femalePerformers = performers,
            allPerformers = performers,
            durationSeconds = parsedDur,
            studioUrl = item.uploaderUrl?.takeIf { it.isNotBlank() } ?: catalogue.profileUrl,
            sceneUrls = listOf(StashSceneLink(url = item.videoUrl, type = "PornHub")),
            previewVideoUrl = item.previewVideoUrl
        )
    }

    private fun mapXhamsterItemForNotification(
        item: XhamsterVideoItem,
        catalogue: CustomXhamsterCatalogue
    ): StashScene {
        val sceneId = canonicalSceneId(
            if (item.id.startsWith("xh_", ignoreCase = true)) item.id.trim() else "xh_${item.id.trim()}"
        )
        val verifiedDate = resolveVerifiedDateIsoFromMillisOrLabel(
            uploadDateMillis = item.uploadDateMillis,
            formattedDate = item.formattedDate,
            rawRelativeText = item.uploadDateText
        )
        val performers = if (item.performers.isNotEmpty()) {
            item.performers.map { chip ->
                StashPerformer(
                    id = chip.profileUrl?.takeIf { it.isNotBlank() }?.let {
                        XhamsterCatalogScraper.buildActorProfilePerformerId(it)
                    } ?: "xh_performer_${chip.name.lowercase(Locale.US)}",
                    name = chip.name,
                    gender = "",
                    imageUrl = chip.avatarUrl?.takeIf { it.isNotBlank() }
                        ?: if (chip.name.equals(catalogue.modelName, ignoreCase = true)) catalogue.avatarUrl.takeIf { it.isNotBlank() } else null
                )
            }
        } else {
            listOf(
                StashPerformer(
                    id = XhamsterCatalogScraper.buildActorProfilePerformerId(catalogue.profileUrl),
                    name = catalogue.modelName,
                    gender = "",
                    imageUrl = catalogue.avatarUrl.takeIf { it.isNotBlank() }
                )
            )
        }

        return StashScene(
            id = sceneId,
            title = item.title,
            date = verifiedDate,
            coverUrl = item.coverUrl,
            fallbackCoverUrl = item.fallbackCoverUrl?.takeIf { it.isNotBlank() && it != item.coverUrl },
            studioId = "xhamster",
            studioName = "xHamster",
            studioLogo = XhamsterCatalogScraper.XHAMSTER_LOGO_URL,
            femalePerformers = performers,
            allPerformers = performers,
            durationSeconds = item.durationSeconds ?: XhamsterCatalogScraper.parseDurationToSeconds(item.duration),
            studioUrl = item.uploaderUrl?.takeIf { it.isNotBlank() } ?: catalogue.profileUrl,
            sceneUrls = listOf(StashSceneLink(url = item.videoUrl, type = "xHamster")),
            previewVideoUrl = item.previewVideoUrl
        )
    }

    internal fun hasUnseenProbeIds(
        probeIds: List<String>,
        existingBaseline: SavedCatalogBaselineEntity?,
        pendingUpcomingSceneIds: Set<String> = emptySet()
    ): Boolean {
        if (existingBaseline == null || !existingBaseline.isBaselineInitialized) return true
        val cleanProbe = probeIds.asSequence().map { canonicalSceneId(it) }.filter { it.isNotEmpty() }.toList()
        if (cleanProbe.isEmpty()) return false
        val knownSet = existingBaseline.knownSceneIds.asSequence().map { canonicalSceneId(it) }.toHashSet()
        return cleanProbe.any { it !in knownSet && it !in pendingUpcomingSceneIds }
    }

    /**
     * Date-aware probe evaluator:
     * - Detects unseen scenes whose release date is today or in the future (skipping known-old backfills).
     * - Detects release date shifts or same-day maturity on existing queued [PendingUpcomingReleaseEntity] items.
     * - Returns `0` when nothing actionable changed, or the optimal Phase-2 delta `perPage` hydration count (`4..20`).
     */
    internal fun evaluateProbeEntriesForDeltaHydration(
        entries: List<SceneProbeEntry>,
        existingBaseline: SavedCatalogBaselineEntity?,
        existingPending: List<PendingUpcomingReleaseEntity> = emptyList(),
        todayDateKey: Int = SceneReleasePolicy.currentLocalDateKey()
    ): Int {
        if (existingBaseline == null || !existingBaseline.isBaselineInitialized) return 20
        if (entries.isEmpty()) return 0
        val knownSet = existingBaseline.knownSceneIds.asSequence().map { canonicalSceneId(it) }.toHashSet()
        val pendingById = existingPending.associateBy { canonicalSceneId(it.sceneId) }

        var highestChangedIndex = -1
        entries.forEachIndexed { index, entry ->
            val cleanId = canonicalSceneId(entry.id)
            if (cleanId.isEmpty()) return@forEachIndexed
            val probedDateKey = SceneReleasePolicy.parseDateKey(entry.date)
            val existingPendingItem = pendingById[cleanId]
            val isActionableChange = when {
                existingPendingItem != null -> {
                    (probedDateKey != null && probedDateKey != existingPendingItem.releaseDateKey) ||
                        (probedDateKey != null && probedDateKey == todayDateKey) ||
                        existingPendingItem.releaseDateKey <= todayDateKey
                }
                cleanId !in knownSet -> {
                    // Only hydrate unseen items that are released today or upcoming pre-releases
                    probedDateKey != null && probedDateKey >= todayDateKey
                }
                else -> false
            }
            if (isActionableChange) {
                highestChangedIndex = index
            }
        }
        return if (highestChangedIndex < 0) {
            0
        } else {
            (highestChangedIndex + 2).coerceIn(4, 20)
        }
    }

    /**
     * Returns ONLY the exact scene IDs from [entries] that require Phase-2 hydration:
     * - New unseen scene IDs with `date >= todayDateKey`
     * - Existing queued upcoming scene IDs whose release date shifted or matured (`<= todayDateKey`).
     */
    internal fun extractActionableProbeSceneIds(
        entries: List<SceneProbeEntry>,
        existingBaseline: SavedCatalogBaselineEntity,
        existingPending: List<PendingUpcomingReleaseEntity> = emptyList(),
        todayDateKey: Int = SceneReleasePolicy.currentLocalDateKey()
    ): List<String> {
        if (entries.isEmpty()) return emptyList()
        val knownSet = existingBaseline.knownSceneIds.asSequence().map { canonicalSceneId(it) }.toHashSet()
        val pendingById = existingPending.associateBy { canonicalSceneId(it.sceneId) }
        val actionableIds = mutableListOf<String>()

        for (entry in entries) {
            val cleanId = canonicalSceneId(entry.id)
            if (cleanId.isEmpty()) continue
            val probedDateKey = SceneReleasePolicy.parseDateKey(entry.date)
            val existingPendingItem = pendingById[cleanId]
            val isActionable = when {
                existingPendingItem != null -> {
                    (probedDateKey != null && probedDateKey != existingPendingItem.releaseDateKey) ||
                        (probedDateKey != null && probedDateKey == todayDateKey) ||
                        existingPendingItem.releaseDateKey <= todayDateKey
                }
                cleanId !in knownSet -> {
                    probedDateKey != null && probedDateKey >= todayDateKey
                }
                else -> false
            }
            if (isActionable) {
                actionableIds.add(cleanId)
            }
        }
        for (pending in existingPending) {
            val cleanId = canonicalSceneId(pending.sceneId)
            if (pending.releaseDateKey <= todayDateKey && cleanId.isNotEmpty() && cleanId !in actionableIds) {
                actionableIds.add(cleanId)
            }
        }
        return actionableIds.distinct()
    }

    fun isStashUuidFormat(id: String?): Boolean {
        if (id.isNullOrBlank()) return false
        val clean = id.trim()
        if (clean.startsWith("actor_", ignoreCase = true) ||
            clean.startsWith("studio_", ignoreCase = true) ||
            clean.startsWith("sexmex", ignoreCase = true) ||
            clean.startsWith("pornhub", ignoreCase = true) ||
            clean.startsWith("ph_", ignoreCase = true) ||
            clean.startsWith("xhamster", ignoreCase = true) ||
            clean.startsWith("xh_", ignoreCase = true) ||
            clean.startsWith("http", ignoreCase = true)
        ) return false
        return clean.matches(UUID_REGEX)
    }

    fun isStudioBlocked(
        studioId: String?,
        studioName: String?,
        settings: SettingsEntity
    ): Boolean {
        if (!settings.enableStudioFilter) return false
        val sName = studioName?.trim()
        val sId = studioId?.trim()
        if (!sName.isNullOrBlank() && settings.blockedStudioNames.any { it.equals(sName, ignoreCase = true) }) {
            return true
        }
        if (!sId.isNullOrBlank() && settings.blockedStudioIds.any { it.equals(sId, ignoreCase = true) }) {
            return true
        }
        return false
    }

    suspend fun hasAnyMonitoredSources(context: Context): Boolean {
        val appContext = context.applicationContext
        NotificationSyncMetadata.initialize(appContext)
        val db = AppDatabase.getInstance(appContext)
        val repository = GoonyRepository(db)
        if (repository.allActors.first().isNotEmpty()) return true
        if (repository.allStudios.first().isNotEmpty()) return true
        if (NotificationSyncMetadata.isOnlyhavenNotificationEnabled(appContext) &&
            readSavedOnlyhavenCreators(appContext).isNotEmpty()
        ) {
            return true
        }

        val deletedIds = readDeletedCatalogIds(appContext)
        if (NotificationSyncMetadata.isSexMexNotificationEnabled(appContext, deletedIds)) return true
        val enabledPh = readCustomPornhubCatalogues(appContext).any {
            NotificationSyncMetadata.isPornhubCatalogueNotificationEnabled(appContext, it.id, deletedIds)
        }
        if (enabledPh) return true
        return readCustomXhamsterCatalogues(appContext).any {
            NotificationSyncMetadata.isXhamsterCatalogueNotificationEnabled(appContext, it.id, deletedIds)
        }
    }

    /**
     * One-time idempotent cleanup for existing inbox duplicates plus continuous unread sub-studio
     * reconciliation:
     * - Collapses duplicate rows sharing the same canonical sceneId, keeping the single highest-priority
     *   row (Actor > Onlyhaven/PH/xHamster Model > Direct/Sub-Studio > Parent Studio/General Catalogue).
     * - Upgrades any existing unread Parent-Studio notification in-place when its scene's direct
     *   sub-studio is followed, preserving unread state & creation timestamp and quietly updating any
     *   active OS notification.
     */
    suspend fun deduplicateExistingNotificationsIfNeeded(
        context: Context,
        repository: GoonyRepository
    ) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(DEDUP_PREFS_NAME, Context.MODE_PRIVATE)

        sceneDedupMutex.withLock {
            runCatching {
                val all = repository.getAllNotificationsOnce()
                if (all.size > 1) {
                    val grouped = all.groupBy { canonicalSceneId(it.sceneId) }
                    val idsToDelete = mutableListOf<String>()
                    val toUpgradeReadState = mutableListOf<NotificationEntity>()

                    for ((_, group) in grouped) {
                        if (group.size <= 1) continue
                        val sorted = group.sortedWith(
                            compareByDescending<NotificationEntity> { sourcePriorityRank(it) }
                                .thenByDescending { it.sourceImageUrl.isNotBlank() }
                                .thenByDescending { it.createdAt }
                        )
                        val winner = sorted.first()
                        val losers = sorted.drop(1)
                        idsToDelete.addAll(losers.map { it.id })

                        val allWereRead = group.all { it.isRead }
                        if (allWereRead && !winner.isRead) {
                            toUpgradeReadState.add(winner.copy(isRead = true))
                        }
                    }

                    if (idsToDelete.isNotEmpty()) {
                        repository.deleteNotificationsByIds(idsToDelete)
                        SceneNotificationHelper.cancelSystemNotifications(appContext, idsToDelete)
                    }
                    toUpgradeReadState.forEach { entity ->
                        repository.upsertNotification(entity)
                    }
                }
                if (!prefs.getBoolean(KEY_INBOX_DEDUP_V2_DONE, false)) {
                    prefs.edit()
                        .putBoolean(KEY_INBOX_DEDUP_V1_DONE, true)
                        .putBoolean(KEY_INBOX_DEDUP_V2_DONE, true)
                        .apply()
                }
            }.onFailure { err ->
                Log.w(TAG, "Inbox deduplication failed", err)
            }

            reconcileUnreadSubStudioNotificationsLocked(appContext, repository)
            reconcileSexMexNotificationsLocked(appContext, repository)
        }
    }

    suspend fun reconcileSexMexNotifications(
        context: Context,
        existingRepository: GoonyRepository? = null
    ) {
        val appContext = context.applicationContext
        val repository = existingRepository ?: GoonyRepository(AppDatabase.getInstance(appContext))
        sceneDedupMutex.withLock {
            reconcileSexMexNotificationsLocked(appContext, repository)
        }
    }

    private suspend fun reconcileSexMexNotificationsLocked(
        appContext: Context,
        repository: GoonyRepository
    ) {
        runCatching {
            val all = repository.getAllNotificationsOnce()
            if (all.isEmpty()) return

            val savedActors = repository.allActors.first()
            val followedSexMexActors = savedActors.filter { SexMexScraper.isSexMexActorId(it.stashDbId) }
            val nonSexMexActorIndex = com.example.data.util.ActorLookupIndex(
                savedActors.filterNot { SexMexScraper.isSexMexActorId(it.stashDbId) }
            )
            val settings = repository.getSettingsOnce()
            val hidePreview = settings.blurCovers || settings.betaTestPrivacy
            val redactLockScreen = shouldRedactLockScreen(settings)
            val silentOsReplacements = mutableListOf<PendingSystemNotification>()

            val deletedCatalogIds = readDeletedCatalogIds(appContext)
            val isSexMexCatalogueEnabled = NotificationSyncMetadata.isSexMexNotificationEnabled(appContext, deletedCatalogIds)

            for (notif in all) {
                // Preserve historical read notifications untouched
                if (notif.isRead) continue

                val isSexMexCatalogue = notif.sourceType.equals("CATALOGUE", ignoreCase = true) &&
                    notif.sourceId.equals(SEXMEX_CATALOG_ID, ignoreCase = true)
                val isActorRow = notif.sourceType.equals("ACTOR", ignoreCase = true)
                val isStashDbUuidActor = isActorRow &&
                    !SexMexScraper.isSexMexActorId(notif.sourceId) &&
                    UUID_REGEX.matches(notif.sourceId.trim())
                val isSavedNonSexMexActorRow = isActorRow &&
                    !SexMexScraper.isSexMexActorId(notif.sourceId) && (
                        isStashDbUuidActor ||
                            nonSexMexActorIndex.find(
                                id = notif.sourceId,
                                name = notif.sourceName,
                                isJavStash = notif.isJavStash
                            ) != null
                        )
                val isSexMexActorRow = isActorRow &&
                    !isSavedNonSexMexActorRow && (
                        SexMexScraper.isSexMexActorId(notif.sourceId) ||
                            notif.sourceId.startsWith("sexmex:", ignoreCase = true) ||
                            notif.sourceId.contains("sexmex.xxx", ignoreCase = true) ||
                            notif.studioId.equals("sexmex", ignoreCase = true) ||
                            notif.studioName.equals("SexMex", ignoreCase = true)
                        )
                if (!isSexMexCatalogue && !isSexMexActorRow) continue

                // Skip/prune unread SexMex alerts if studio is blocked or compilation is hidden
                val studioMeta = extractSceneStudioMetadata(
                    studioId = notif.studioId,
                    studioName = notif.studioName,
                    studioLogo = notif.studioLogo,
                    sceneJson = notif.sceneJson
                )
                val isBlocked = isStudioBlocked(studioMeta.studioId, studioMeta.studioName, settings) ||
                    isStudioBlocked(studioMeta.parentStudioId, studioMeta.parentStudioName, settings)
                val isHiddenComp = settings.hideStashCompilations &&
                    StashDbApiService.isStashDbCompilationTitleScene(
                        com.example.data.local.entity.deserializeStashSceneFromNotification(notif),
                        settings.compilationExcludedKeywords
                    )
                if (isBlocked || isHiddenComp) {
                    repository.deleteNotificationsByIds(listOf(notif.id))
                    SceneNotificationHelper.cancelSystemNotifications(appContext, listOf(notif.id))
                    continue
                }

                val matchedActor = findMatchingFollowedSexMexActorForNotification(followedSexMexActors, notif)
                if (matchedActor != null) {
                    val cleanActorName = normalizeSexMexPerformerNameForDisplay(matchedActor.name)
                        .ifBlank { normalizeSexMexPerformerNameForDisplay(notif.sourceName) }
                    if (cleanActorName.isBlank()) continue
                    val targetSourceId = matchedActor.stashDbId?.takeIf { it.isNotBlank() } ?: matchedActor.id
                    var resolvedAvatar = matchedActor.imageUrl.trim()
                        .ifBlank {
                            notif.sourceImageUrl.takeIf { isSexMexActorRow && !it.equals(SexMexScraper.SEXMEX_LOGO_URL, ignoreCase = true) }
                                .orEmpty()
                                .trim()
                        }
                    if (resolvedAvatar.isBlank() && !shouldSkipStashAvatarLookup(appContext, cleanActorName, isJavStash = false)) {
                        val stashApiKey = settings.stashDbApiKey.ifBlank { TestDefaults.STASHDB_KEY }
                        resolvedAvatar = StashDbApiService.resolvePerformerAvatarFromStashDb(
                            performerName = cleanActorName,
                            apiKey = stashApiKey,
                            isJavStash = false
                        ).orEmpty().trim()
                        if (resolvedAvatar.isNotBlank()) {
                            clearMissingStashAvatar(appContext, cleanActorName, isJavStash = false)
                            if (matchedActor.imageUrl.isBlank()) {
                                repository.backfillActorImageIfBlank(matchedActor.id, resolvedAvatar)
                            }
                        } else {
                            recordMissingStashAvatar(appContext, cleanActorName, isJavStash = false)
                        }
                    }

                    val upgradedId = buildSexMexActorNotificationId(cleanActorName, canonicalSceneId(notif.sceneId))
                    val needsUpdate = !isSexMexActorRow ||
                        notif.id != upgradedId ||
                        notif.sourceName != cleanActorName ||
                        notif.sourceId != targetSourceId ||
                        (resolvedAvatar.isNotBlank() && notif.sourceImageUrl != resolvedAvatar)

                    if (needsUpdate) {
                        val upgraded = notif.copy(
                            id = upgradedId,
                            sourceType = "ACTOR",
                            sourceId = targetSourceId,
                            sourceName = cleanActorName,
                            sourceImageUrl = resolvedAvatar,
                            studioId = notif.studioId ?: "sexmex",
                            studioName = notif.studioName ?: "SexMex",
                            studioLogo = notif.studioLogo?.takeIf { it.isNotBlank() } ?: SexMexScraper.SEXMEX_LOGO_URL
                        )
                        val wasActiveInOsShade = SceneNotificationHelper.isSystemNotificationActive(appContext, notif.id)
                        if (upgradedId != notif.id) {
                            repository.deleteNotificationsByIds(listOf(notif.id))
                            SceneNotificationHelper.cancelSystemNotifications(appContext, listOf(notif.id))
                        }
                        repository.upsertNotification(upgraded)
                        if (wasActiveInOsShade && !upgraded.isRead) {
                            silentOsReplacements.add(
                                PendingSystemNotification(
                                    notification = upgraded,
                                    actorPositionX = matchedActor.imagePositionX,
                                    actorPositionY = matchedActor.imagePositionY,
                                    actorZoom = matchedActor.imageZoom
                                )
                            )
                        }
                    }
                } else if (isSexMexActorRow) {
                    if (!isSexMexCatalogueEnabled) {
                        repository.deleteNotificationsByIds(listOf(notif.id))
                        SceneNotificationHelper.cancelSystemNotifications(appContext, listOf(notif.id))
                        continue
                    }
                    val downgradedId = "CATALOGUE_sexmex_${canonicalSceneId(notif.sceneId)}"
                    val preservedStudioLogo = notif.studioLogo?.takeIf { it.isNotBlank() } ?: SexMexScraper.SEXMEX_LOGO_URL
                    val needsDowngrade = notif.id != downgradedId ||
                        !notif.sourceType.equals("CATALOGUE", ignoreCase = true) ||
                        !notif.sourceId.equals(SEXMEX_CATALOG_ID, ignoreCase = true) ||
                        notif.sourceName != "SexMex" ||
                        notif.sourceImageUrl != preservedStudioLogo

                    if (needsDowngrade) {
                        val downgraded = notif.copy(
                            id = downgradedId,
                            sourceType = "CATALOGUE",
                            sourceId = SEXMEX_CATALOG_ID,
                            sourceName = "SexMex",
                            sourceImageUrl = preservedStudioLogo,
                            studioId = notif.studioId ?: "sexmex",
                            studioName = notif.studioName ?: "SexMex",
                            studioLogo = preservedStudioLogo
                        )
                        val wasActiveInOsShade = SceneNotificationHelper.isSystemNotificationActive(appContext, notif.id)
                        if (downgradedId != notif.id) {
                            repository.deleteNotificationsByIds(listOf(notif.id))
                            SceneNotificationHelper.cancelSystemNotifications(appContext, listOf(notif.id))
                        }
                        repository.upsertNotification(downgraded)
                        if (wasActiveInOsShade && !downgraded.isRead) {
                            silentOsReplacements.add(
                                PendingSystemNotification(
                                    notification = downgraded,
                                    studioBgColorHex = "#000000"
                                )
                            )
                        }
                    }
                }
            }

            if (silentOsReplacements.isNotEmpty()) {
                SceneNotificationHelper.postNotificationBatch(
                    context = appContext,
                    items = silentOsReplacements,
                    hidePreviewImage = hidePreview,
                    redactLockScreen = redactLockScreen,
                    silent = true
                )
            }
        }.onFailure { err ->
            Log.w(TAG, "SexMex follow-state reconciliation failed", err)
        }
    }

    private suspend fun reconcileUnreadSubStudioNotificationsLocked(
        appContext: Context,
        repository: GoonyRepository
    ) {
        runCatching {
            val all = repository.getAllNotificationsOnce()
            val unreadStudioRows = all.filter { !it.isRead && it.sourceType.equals("STUDIO", ignoreCase = true) }
            if (unreadStudioRows.isEmpty()) return

            val savedStudios = repository.allStudios.first()
            if (savedStudios.isEmpty()) return

            val byCanonicalSceneId = all.groupBy { canonicalSceneId(it.sceneId) }
            val settings = repository.getSettingsOnce()
            val hidePreview = settings.blurCovers || settings.betaTestPrivacy
            val redactLockScreen = shouldRedactLockScreen(settings)
            val silentOsReplacements = mutableListOf<PendingSystemNotification>()

            for (notif in unreadStudioRows) {
                val sceneKey = canonicalSceneId(notif.sceneId)
                if (sceneKey.isBlank()) continue

                val siblings = byCanonicalSceneId[sceneKey].orEmpty()
                val highestSiblingRank = siblings.maxOfOrNull { sourcePriorityRank(it) } ?: 0
                if (highestSiblingRank > 2) continue

                val meta = extractSceneStudioMetadata(
                    studioId = notif.studioId,
                    studioName = notif.studioName,
                    studioLogo = notif.studioLogo,
                    sceneJson = notif.sceneJson
                )
                if (isDirectStudioAttribution(
                        sourceType = notif.sourceType,
                        sourceId = notif.sourceId,
                        sourceName = notif.sourceName,
                        studioId = meta.studioId,
                        studioName = meta.studioName,
                        sceneJson = notif.sceneJson
                    )
                ) {
                    continue
                }

                val matchedSubStudio = findMatchingSavedSubStudio(
                    savedStudios = savedStudios,
                    sceneStudioId = meta.studioId,
                    sceneStudioName = meta.studioName,
                    isJavStash = notif.isJavStash,
                    currentSourceId = notif.sourceId,
                    currentSourceName = notif.sourceName
                ) ?: continue

                val subSourceId = resolveStudioSourceId(matchedSubStudio, meta.studioId)
                val subLogo = resolveStudioLogoUrl(matchedSubStudio, meta.studioLogo)
                val subBgHex = resolveStudioBgColorHex(matchedSubStudio, settings)
                val cleanSubKey = matchedSubStudio.name.trim().lowercase().replace(WHITESPACE_REGEX, "_")
                val upgradedId = "STUDIO_${cleanSubKey}_$sceneKey"

                val upgraded = notif.copy(
                    id = upgradedId,
                    sourceId = subSourceId,
                    sourceName = matchedSubStudio.name,
                    sourceImageUrl = subLogo,
                    studioId = meta.studioId ?: subSourceId,
                    studioName = meta.studioName ?: matchedSubStudio.name,
                    studioLogo = subLogo.ifBlank { notif.studioLogo }
                )

                val wasActiveInOsShade = SceneNotificationHelper.isSystemNotificationActive(appContext, notif.id)
                if (upgradedId != notif.id) {
                    repository.deleteNotificationsByIds(listOf(notif.id))
                    SceneNotificationHelper.cancelSystemNotifications(appContext, listOf(notif.id))
                }
                repository.upsertNotification(upgraded)

                if (wasActiveInOsShade) {
                    silentOsReplacements.add(
                        PendingSystemNotification(
                            notification = upgraded,
                            studioBgColorHex = subBgHex
                        )
                    )
                }
            }

            if (silentOsReplacements.isNotEmpty()) {
                SceneNotificationHelper.postNotificationBatch(
                    context = appContext,
                    items = silentOsReplacements,
                    hidePreviewImage = hidePreview,
                    redactLockScreen = redactLockScreen,
                    silent = true
                )
            }
        }.onFailure { err ->
            Log.w(TAG, "Unread sub-studio reconciliation failed", err)
        }
    }

    suspend fun runFullSync(
        context: Context,
        triggerSource: String,
        force: Boolean = false,
        onSourceStarted: ((String) -> Unit)? = null,
        onSourceFinished: ((String) -> Unit)? = null
    ): FullNotificationSyncResult = fullSyncMutex.withLock {
        val appContext = context.applicationContext
        StashDbApiService.initialize(appContext)
        NotificationSyncMetadata.initialize(appContext)
        SceneNotificationHelper.ensureChannelCreated(appContext)

        val now = System.currentTimeMillis()
        val isBackgroundTrigger = triggerSource.equals("WORKMANAGER", ignoreCase = true)
        if (!force && !isBackgroundTrigger && lastCompletedFullSyncMs > 0L && (now - lastCompletedFullSyncMs) < MIN_SYNC_COOLDOWN_MS) {
            return@withLock FullNotificationSyncResult(
                newNotificationsCount = 0,
                actorCatalogUpdates = emptyMap(),
                studioCatalogUpdates = emptyMap(),
                timestampMs = lastCompletedFullSyncMs,
                success = true
            )
        }

        val db = AppDatabase.getInstance(appContext)
        val repository = GoonyRepository(db)

        // Ensure any historical cross-source duplicates already in the inbox are cleaned up once
        deduplicateExistingNotificationsIfNeeded(appContext, repository)

        val settings = repository.getSettingsOnce()
        val deletedCatalogIds = readDeletedCatalogIds(appContext)
        val actors = repository.allActors.first()
        val studios = repository.allStudios.first()
        val savedOnlyhavenCreators = if (NotificationSyncMetadata.isOnlyhavenNotificationEnabled(appContext)) {
            readSavedOnlyhavenCreators(appContext)
        } else {
            emptyList()
        }
        val isSexMexEnabled = NotificationSyncMetadata.isSexMexNotificationEnabled(appContext, deletedCatalogIds)
        val enabledPornhubCatalogues = readCustomPornhubCatalogues(appContext).filter {
            NotificationSyncMetadata.isPornhubCatalogueNotificationEnabled(appContext, it.id, deletedCatalogIds)
        }
        val enabledXhamsterCatalogues = readCustomXhamsterCatalogues(appContext).filter {
            NotificationSyncMetadata.isXhamsterCatalogueNotificationEnabled(appContext, it.id, deletedCatalogIds)
        }

        val pendingSystemNotifications = Collections.synchronizedList(mutableListOf<PendingSystemNotification>())
        val failedSourceKeys = Collections.synchronizedSet(mutableSetOf<String>())
        val stashSemaphore = Semaphore(4)
        val webSemaphore = Semaphore(3)
        val todayDateKey = SceneReleasePolicy.currentLocalDateKey()

        // Phase 1 Pre-Pass: Batched Multi-Source GraphQL Alias Micro-Probe (12 scenes/actor, 16 scenes/studio)
        val stashBatchRequests = mutableListOf<BatchProbeSourceRequest>()
        val javBatchRequests = mutableListOf<BatchProbeSourceRequest>()

        for (actor in actors) {
            if (SexMexScraper.isSexMexActorId(actor.stashDbId)) continue
            val targetId = actor.stashDbId?.trim()?.takeIf { isStashUuidFormat(it) } ?: continue
            val sourceKey = actorBaselineKey(actor)
            val baseline = repository.getBaselineByKey(sourceKey)
            if (baseline != null && baseline.isBaselineInitialized) {
                val req = BatchProbeSourceRequest(
                    sourceKey = sourceKey,
                    targetId = targetId,
                    isStudio = false,
                    perPageOverride = MICRO_PROBE_ACTOR_PER_PAGE
                )
                if (actor.isJavStash) javBatchRequests.add(req) else stashBatchRequests.add(req)
            }
        }
        for (studio in studios) {
            val targetId = studio.stashDbId?.trim()?.takeIf { isStashUuidFormat(it) } ?: continue
            val sourceKey = studioBaselineKey(studio)
            val baseline = repository.getBaselineByKey(sourceKey)
            if (baseline != null && baseline.isBaselineInitialized) {
                val req = BatchProbeSourceRequest(
                    sourceKey = sourceKey,
                    targetId = targetId,
                    isStudio = true,
                    perPageOverride = MICRO_PROBE_STUDIO_PER_PAGE
                )
                if (studio.isJavStash) javBatchRequests.add(req) else stashBatchRequests.add(req)
            }
        }

        val stashApiKey = settings.stashDbApiKey.ifBlank { TestDefaults.STASHDB_KEY }
        val javApiKey = settings.javstashApiKey.ifBlank { TestDefaults.JAVSTASH_KEY }
        val preFetchedProbes = coroutineScope {
            val stashDeferred = async(Dispatchers.IO) {
                if (stashBatchRequests.isNotEmpty()) {
                    StashDbApiService.probeSceneIdsBatch(
                        requests = stashBatchRequests,
                        apiKey = stashApiKey,
                        perPage = MICRO_PROBE_PER_PAGE,
                        isJavStash = false
                    )
                } else emptyMap()
            }
            val javDeferred = async(Dispatchers.IO) {
                if (javBatchRequests.isNotEmpty()) {
                    StashDbApiService.probeSceneIdsBatch(
                        requests = javBatchRequests,
                        apiKey = javApiKey,
                        perPage = MICRO_PROBE_PER_PAGE,
                        isJavStash = true
                    )
                } else emptyMap()
            }
            stashDeferred.await() + javDeferred.await()
        }

        // Priority 1: Saved Actors FIRST (so Actress always claims shared scenes before Studios/Catalogues)
        val syncedSexMexActorIds = Collections.synchronizedSet(mutableSetOf<String>())
        val actorResults = coroutineScope {
            actors.map { actor ->
                async(Dispatchers.IO) {
                    val isSexMexActor = SexMexScraper.isSexMexActorId(actor.stashDbId)
                    val actorPermit = if (isSexMexActor) webSemaphore else stashSemaphore
                    actorPermit.withPermit {
                        onSourceStarted?.invoke("ACTOR:${actor.name}")
                        val sourceKey = actorBaselineKey(actor)
                        try {
                            val res = syncSavedActorInternal(
                                context = appContext,
                                repository = repository,
                                actor = actor,
                                settings = settings,
                                useMicroProbe = true,
                                preFetchedProbe = preFetchedProbes[sourceKey],
                                pendingAlertsOut = pendingSystemNotifications,
                                todayDateKey = todayDateKey
                            )
                            if (res.first < 0) {
                                failedSourceKeys.add(sourceKey)
                            } else if (isSexMexActor) {
                                syncedSexMexActorIds.add(actor.id)
                            }
                            actor.name to res
                        } finally {
                            onSourceFinished?.invoke("ACTOR:${actor.name}")
                        }
                    }
                }
            }.awaitAll()
        }

        // Priority 2: Enabled Pornhub & xHamster Model Catalogues + Saved Onlyhaven Creators
        val (pornhubResults, xhamsterResults, onlyhavenResults) = coroutineScope {
            val phJobs = enabledPornhubCatalogues.map { cat ->
                async(Dispatchers.IO) {
                    webSemaphore.withPermit {
                        onSourceStarted?.invoke(cat.id)
                        val sourceKey = catalogueBaselineKey(cat.id)
                        try {
                            val res = syncCustomPornhubCatalogueInternal(
                                context = appContext,
                                repository = repository,
                                catalogue = cat,
                                settings = settings,
                                pendingAlertsOut = pendingSystemNotifications,
                                todayDateKey = todayDateKey
                            )
                            if (res.first < 0) failedSourceKeys.add(sourceKey)
                            cat.id to res
                        } finally {
                            onSourceFinished?.invoke(cat.id)
                        }
                    }
                }
            }
            val xhJobs = enabledXhamsterCatalogues.map { cat ->
                async(Dispatchers.IO) {
                    webSemaphore.withPermit {
                        onSourceStarted?.invoke(cat.id)
                        val sourceKey = catalogueBaselineKey(cat.id)
                        try {
                            val res = syncCustomXhamsterCatalogueInternal(
                                context = appContext,
                                repository = repository,
                                catalogue = cat,
                                settings = settings,
                                pendingAlertsOut = pendingSystemNotifications,
                                todayDateKey = todayDateKey
                            )
                            if (res.first < 0) failedSourceKeys.add(sourceKey)
                            cat.id to res
                        } finally {
                            onSourceFinished?.invoke(cat.id)
                        }
                    }
                }
            }
            val ohJobs = savedOnlyhavenCreators.map { creator ->
                async(Dispatchers.IO) {
                    webSemaphore.withPermit {
                        val label = "ONLYHAVEN:${creator.displayName.ifBlank { creator.name }}"
                        onSourceStarted?.invoke(label)
                        val sourceKey = onlyhavenCreatorBaselineKey(creator)
                        try {
                            val delta = syncSavedOnlyhavenCreatorInternal(
                                context = appContext,
                                repository = repository,
                                creator = creator,
                                settings = settings,
                                pendingAlertsOut = pendingSystemNotifications
                            )
                            if (delta < 0) failedSourceKeys.add(sourceKey)
                            sourceKey to delta
                        } finally {
                            onSourceFinished?.invoke(label)
                        }
                    }
                }
            }
            Triple(phJobs.awaitAll(), xhJobs.awaitAll(), ohJobs.awaitAll())
        }

        // Priority 3: Saved Studios + Enabled Built-in SexMex Catalogue
        val (studioResults, sexMexResult) = coroutineScope {
            val studioJobs = studios.map { studio ->
                async(Dispatchers.IO) {
                    stashSemaphore.withPermit {
                        onSourceStarted?.invoke("STUDIO:${studio.name}")
                        val sourceKey = studioBaselineKey(studio)
                        try {
                            val res = syncSavedStudioInternal(
                                context = appContext,
                                repository = repository,
                                studio = studio,
                                settings = settings,
                                useMicroProbe = true,
                                preFetchedProbe = preFetchedProbes[sourceKey],
                                pendingAlertsOut = pendingSystemNotifications,
                                todayDateKey = todayDateKey,
                                savedStudios = studios
                            )
                            if (res.first < 0) failedSourceKeys.add(sourceKey)
                            studio.name to res
                        } finally {
                            onSourceFinished?.invoke("STUDIO:${studio.name}")
                        }
                    }
                }
            }
            val sexMexJob = async(Dispatchers.IO) {
                if (isSexMexEnabled) {
                    webSemaphore.withPermit {
                        onSourceStarted?.invoke(SEXMEX_CATALOG_ID)
                        val sourceKey = catalogueBaselineKey(SEXMEX_CATALOG_ID)
                        try {
                            val res = syncBuiltInSexMexCatalogueInternal(
                                context = appContext,
                                repository = repository,
                                settings = settings,
                                pendingAlertsOut = pendingSystemNotifications,
                                todayDateKey = todayDateKey,
                                skipFollowedActorIds = syncedSexMexActorIds
                            )
                            if (res.first < 0) failedSourceKeys.add(sourceKey)
                            res
                        } finally {
                            onSourceFinished?.invoke(SEXMEX_CATALOG_ID)
                        }
                    }
                } else {
                    0 to emptyList()
                }
            }
            studioJobs.awaitAll() to sexMexJob.await()
        }

        var totalNew = 0
        val hasAnySources = actors.isNotEmpty() ||
            studios.isNotEmpty() ||
            savedOnlyhavenCreators.isNotEmpty() ||
            isSexMexEnabled ||
            enabledPornhubCatalogues.isNotEmpty() ||
            enabledXhamsterCatalogues.isNotEmpty()
        var anyStepSucceeded = !hasAnySources

        val actorCatalogUpdates = mutableMapOf<String, List<StashScene>>()
        for ((name, res) in actorResults) {
            val (delta, fetchedScenes) = res
            if (delta >= 0) anyStepSucceeded = true
            if (delta > 0) totalNew += delta
            if (fetchedScenes.isNotEmpty()) actorCatalogUpdates[name] = fetchedScenes
        }

        val pornhubCatalogUpdates = mutableMapOf<String, List<StashScene>>()
        for ((catId, res) in pornhubResults) {
            val (delta, fetchedScenes) = res
            if (delta >= 0) anyStepSucceeded = true
            if (delta > 0) totalNew += delta
            if (fetchedScenes.isNotEmpty()) pornhubCatalogUpdates[catId] = fetchedScenes
        }

        val xhamsterCatalogUpdates = mutableMapOf<String, List<StashScene>>()
        for ((catId, res) in xhamsterResults) {
            val (delta, fetchedScenes) = res
            if (delta >= 0) anyStepSucceeded = true
            if (delta > 0) totalNew += delta
            if (fetchedScenes.isNotEmpty()) xhamsterCatalogUpdates[catId] = fetchedScenes
        }

        for ((_, delta) in onlyhavenResults) {
            if (delta >= 0) anyStepSucceeded = true
            if (delta > 0) totalNew += delta
        }

        val studioCatalogUpdates = mutableMapOf<String, List<StashScene>>()
        for ((name, res) in studioResults) {
            val (delta, fetchedScenes) = res
            if (delta >= 0) anyStepSucceeded = true
            if (delta > 0) totalNew += delta
            if (fetchedScenes.isNotEmpty()) studioCatalogUpdates[name] = fetchedScenes
        }

        if (isSexMexEnabled) {
            if (sexMexResult.first >= 0) anyStepSucceeded = true
            if (sexMexResult.first > 0) totalNew += sexMexResult.first
        }

        // Verified Same-Day Promotion for queued upcoming pre-releases
        val promotedUpcomingCount = promoteDueUpcomingReleases(
            context = appContext,
            repository = repository,
            settings = settings,
            todayDateKey = todayDateKey,
            failedSourceKeys = failedSourceKeys,
            pendingAlertsOut = pendingSystemNotifications
        )
        totalNew += promotedUpcomingCount

        if (totalNew > 0) {
            runCatching { repository.pruneOldNotifications(MAX_STORED_NOTIFICATIONS) }
        }

        if (pendingSystemNotifications.isNotEmpty()) {
            // Final cross-batch OS notification deduplication preferring highest priority per canonical sceneId
            val deduplicatedAlerts = pendingSystemNotifications
                .toList()
                .groupBy { canonicalSceneId(it.notification.sceneId) }
                .values
                .map { group ->
                    group.maxByOrNull { sourcePriorityRank(it.notification) }
                        ?: group.first()
                }
            val hidePreview = settings.blurCovers || settings.betaTestPrivacy
            SceneNotificationHelper.postNotificationBatch(
                context = appContext,
                items = deduplicatedAlerts,
                hidePreviewImage = hidePreview,
                redactLockScreen = shouldRedactLockScreen(settings)
            )
        }

        val completedAt = System.currentTimeMillis()
        val overallSuccess = !hasAnySources || failedSourceKeys.isEmpty()
        if (overallSuccess) {
            lastCompletedFullSyncMs = completedAt
        }
        NotificationSyncMetadata.recordSyncCompleted(
            context = appContext,
            source = triggerSource,
            newCount = totalNew,
            success = overallSuccess,
            timestampMs = completedAt
        )

        FullNotificationSyncResult(
            newNotificationsCount = totalNew,
            actorCatalogUpdates = actorCatalogUpdates,
            studioCatalogUpdates = studioCatalogUpdates,
            sexMexCatalogScenes = sexMexResult.second,
            pornhubCatalogUpdates = pornhubCatalogUpdates,
            xhamsterCatalogUpdates = xhamsterCatalogUpdates,
            timestampMs = completedAt,
            success = overallSuccess
        )
    }

    suspend fun syncSingleActor(
        context: Context,
        actor: ActorEntity
    ): Pair<Int, List<StashScene>> {
        val appContext = context.applicationContext
        StashDbApiService.initialize(appContext)
        val repository = GoonyRepository(AppDatabase.getInstance(appContext))
        deduplicateExistingNotificationsIfNeeded(appContext, repository)
        val settings = repository.getSettingsOnce()
        val pendingAlerts = mutableListOf<PendingSystemNotification>()
        val sourceKey = actorBaselineKey(actor)
        val (delta, scenes) = syncSavedActorInternal(
            context = appContext,
            repository = repository,
            actor = actor,
            settings = settings,
            useMicroProbe = false,
            pendingAlertsOut = pendingAlerts
        )
        val failedKeys = if (delta < 0) setOf(sourceKey) else emptySet()
        val promoted = promoteDueUpcomingReleases(
            context = appContext,
            repository = repository,
            settings = settings,
            sourceKeyFilter = sourceKey,
            failedSourceKeys = failedKeys,
            pendingAlertsOut = pendingAlerts
        )
        val totalInserted = maxOf(0, delta) + promoted
        if (totalInserted > 0) {
            runCatching { repository.pruneOldNotifications(MAX_STORED_NOTIFICATIONS) }
        }
        if (pendingAlerts.isNotEmpty()) {
            SceneNotificationHelper.postNotificationBatch(
                context = appContext,
                items = pendingAlerts,
                hidePreviewImage = settings.blurCovers || settings.betaTestPrivacy,
                redactLockScreen = shouldRedactLockScreen(settings)
            )
        }
        val statusOrCount = if (delta < 0 && scenes.isEmpty()) -1 else totalInserted
        return statusOrCount to scenes
    }

    suspend fun syncSingleStudio(
        context: Context,
        studio: StudioEntity
    ): Pair<Int, List<StashScene>> {
        val appContext = context.applicationContext
        StashDbApiService.initialize(appContext)
        val repository = GoonyRepository(AppDatabase.getInstance(appContext))
        deduplicateExistingNotificationsIfNeeded(appContext, repository)
        val settings = repository.getSettingsOnce()
        val pendingAlerts = mutableListOf<PendingSystemNotification>()
        val sourceKey = studioBaselineKey(studio)
        val (delta, scenes) = syncSavedStudioInternal(
            context = appContext,
            repository = repository,
            studio = studio,
            settings = settings,
            useMicroProbe = false,
            pendingAlertsOut = pendingAlerts
        )
        val failedKeys = if (delta < 0) setOf(sourceKey) else emptySet()
        val promoted = promoteDueUpcomingReleases(
            context = appContext,
            repository = repository,
            settings = settings,
            sourceKeyFilter = sourceKey,
            failedSourceKeys = failedKeys,
            pendingAlertsOut = pendingAlerts
        )
        val totalInserted = maxOf(0, delta) + promoted
        if (totalInserted > 0) {
            runCatching { repository.pruneOldNotifications(MAX_STORED_NOTIFICATIONS) }
        }
        if (pendingAlerts.isNotEmpty()) {
            SceneNotificationHelper.postNotificationBatch(
                context = appContext,
                items = pendingAlerts,
                hidePreviewImage = settings.blurCovers || settings.betaTestPrivacy,
                redactLockScreen = shouldRedactLockScreen(settings)
            )
        }
        val statusOrCount = if (delta < 0 && scenes.isEmpty()) -1 else totalInserted
        return statusOrCount to scenes
    }

    suspend fun syncBuiltInSexMexCatalogue(
        context: Context,
        fetchedScenesOverride: List<StashScene>? = null
    ): Pair<Int, List<StashScene>> = fullSyncMutex.withLock {
        val appContext = context.applicationContext
        val deletedIds = readDeletedCatalogIds(appContext)
        if (!NotificationSyncMetadata.isSexMexNotificationEnabled(appContext, deletedIds)) {
            return@withLock 0 to emptyList()
        }
        val repository = GoonyRepository(AppDatabase.getInstance(appContext))
        deduplicateExistingNotificationsIfNeeded(appContext, repository)
        val settings = repository.getSettingsOnce()
        val pendingAlerts = mutableListOf<PendingSystemNotification>()
        val todayDateKey = SceneReleasePolicy.currentLocalDateKey()
        val result = syncBuiltInSexMexCatalogueInternal(
            context = appContext,
            repository = repository,
            settings = settings,
            fetchedScenesOverride = fetchedScenesOverride,
            pendingAlertsOut = pendingAlerts,
            todayDateKey = todayDateKey
        )
        val failedKeys = if (result.first < 0) setOf(catalogueBaselineKey(SEXMEX_CATALOG_ID)) else emptySet()
        val promotedCount = promoteDueUpcomingReleases(
            context = appContext,
            repository = repository,
            settings = settings,
            todayDateKey = todayDateKey,
            sourceKeyFilter = catalogueBaselineKey(SEXMEX_CATALOG_ID),
            failedSourceKeys = failedKeys,
            pendingAlertsOut = pendingAlerts
        )
        val totalNew = result.first.coerceAtLeast(0) + promotedCount
        if (totalNew > 0) {
            runCatching { repository.pruneOldNotifications(MAX_STORED_NOTIFICATIONS) }
        }
        if (pendingAlerts.isNotEmpty()) {
            val deduplicatedAlerts = pendingAlerts
                .groupBy { canonicalSceneId(it.notification.sceneId) }
                .values
                .map { group -> group.maxByOrNull { sourcePriorityRank(it.notification) } ?: group.first() }
            SceneNotificationHelper.postNotificationBatch(
                context = appContext,
                items = deduplicatedAlerts,
                hidePreviewImage = settings.blurCovers || settings.betaTestPrivacy,
                redactLockScreen = shouldRedactLockScreen(settings)
            )
        }
        if (result.first < 0) result else totalNew to result.second
    }

    suspend fun syncCustomPornhubCatalogue(
        context: Context,
        catalogue: CustomPornhubCatalogue,
        fetchedItemsOverride: List<PornhubVideoItem>? = null
    ): Pair<Int, List<StashScene>> {
        val appContext = context.applicationContext
        val deletedIds = readDeletedCatalogIds(appContext)
        if (!NotificationSyncMetadata.isPornhubCatalogueNotificationEnabled(appContext, catalogue.id, deletedIds)) {
            return 0 to emptyList()
        }
        val repository = GoonyRepository(AppDatabase.getInstance(appContext))
        val settings = repository.getSettingsOnce()
        val pendingAlerts = mutableListOf<PendingSystemNotification>()
        val result = syncCustomPornhubCatalogueInternal(
            context = appContext,
            repository = repository,
            catalogue = catalogue,
            settings = settings,
            fetchedItemsOverride = fetchedItemsOverride,
            pendingAlertsOut = pendingAlerts
        )
        if (result.first > 0) {
            runCatching { repository.pruneOldNotifications(MAX_STORED_NOTIFICATIONS) }
        }
        if (pendingAlerts.isNotEmpty()) {
            SceneNotificationHelper.postNotificationBatch(
                context = appContext,
                items = pendingAlerts,
                hidePreviewImage = settings.blurCovers || settings.betaTestPrivacy,
                redactLockScreen = shouldRedactLockScreen(settings)
            )
        }
        return result
    }

    suspend fun syncCustomXhamsterCatalogue(
        context: Context,
        catalogue: CustomXhamsterCatalogue,
        fetchedItemsOverride: List<XhamsterVideoItem>? = null
    ): Pair<Int, List<StashScene>> {
        val appContext = context.applicationContext
        val deletedIds = readDeletedCatalogIds(appContext)
        if (!NotificationSyncMetadata.isXhamsterCatalogueNotificationEnabled(appContext, catalogue.id, deletedIds)) {
            return 0 to emptyList()
        }
        val repository = GoonyRepository(AppDatabase.getInstance(appContext))
        val settings = repository.getSettingsOnce()
        val pendingAlerts = mutableListOf<PendingSystemNotification>()
        val result = syncCustomXhamsterCatalogueInternal(
            context = appContext,
            repository = repository,
            catalogue = catalogue,
            settings = settings,
            fetchedItemsOverride = fetchedItemsOverride,
            pendingAlertsOut = pendingAlerts
        )
        if (result.first > 0) {
            runCatching { repository.pruneOldNotifications(MAX_STORED_NOTIFICATIONS) }
        }
        if (pendingAlerts.isNotEmpty()) {
            SceneNotificationHelper.postNotificationBatch(
                context = appContext,
                items = pendingAlerts,
                hidePreviewImage = settings.blurCovers || settings.betaTestPrivacy,
                redactLockScreen = shouldRedactLockScreen(settings)
            )
        }
        return result
    }

    suspend fun syncSingleOnlyhavenCreator(
        context: Context,
        creator: OnlyhavenCreator
    ): Int {
        val appContext = context.applicationContext
        if (!NotificationSyncMetadata.isOnlyhavenNotificationEnabled(appContext)) {
            return 0
        }
        val repository = GoonyRepository(AppDatabase.getInstance(appContext))
        val settings = repository.getSettingsOnce()
        val pendingAlerts = mutableListOf<PendingSystemNotification>()
        val delta = syncSavedOnlyhavenCreatorInternal(
            context = appContext,
            repository = repository,
            creator = creator,
            settings = settings,
            pendingAlertsOut = pendingAlerts
        )
        val totalInserted = maxOf(0, delta)
        if (totalInserted > 0) {
            runCatching { repository.pruneOldNotifications(MAX_STORED_NOTIFICATIONS) }
        }
        if (pendingAlerts.isNotEmpty()) {
            SceneNotificationHelper.postNotificationBatch(
                context = appContext,
                items = pendingAlerts,
                hidePreviewImage = settings.blurCovers || settings.betaTestPrivacy,
                redactLockScreen = shouldRedactLockScreen(settings)
            )
        }
        return totalInserted
    }

    private suspend fun syncSavedOnlyhavenCreatorInternal(
        context: Context,
        repository: GoonyRepository,
        creator: OnlyhavenCreator,
        settings: SettingsEntity,
        pendingAlertsOut: MutableList<PendingSystemNotification>? = null
    ): Int {
        val cleanId = creator.id.trim()
        if (cleanId.isEmpty()) return 0
        val cleanService = creator.service.trim().lowercase(Locale.US).ifEmpty { "onlyfans" }
        val isPawchiveCreator = PawchiveScraper.isPawchiveService(cleanService)
        val sourceKey = onlyhavenCreatorBaselineKey(creator)
        val sourceId = "${cleanService}_${cleanId}"
        val sourceName = creator.displayName.trim().ifBlank { creator.name.trim() }.ifBlank { cleanId }

        return try {
            val fetchedItems = com.example.network.OnlyhavenScraper.getCreatorMedia(
                service = cleanService,
                creatorId = cleanId,
                creatorName = creator.name,
                page = 1,
                limit = ONLYHAVEN_PROBE_LIMIT,
                sort = com.example.network.OnlyhavenCreatorPostSortMode.IMPORT_DATE.apiValue
            )
            if (fetchedItems.isEmpty()) {
                return if (creator.postCount > 0) -1 else 0
            }

            val uniquePosts = fetchedItems
                .mapNotNull { item ->
                    val postId = item.postId.trim().ifBlank { item.id.trim() }
                    if (postId.isEmpty()) null else ("oh_post_${cleanService}_${cleanId}_$postId" to item)
                }
                .distinctBy { it.first }
            if (uniquePosts.isEmpty()) return 0

            sourceMutexFor(sourceKey).withLock {
                val existingBaseline = repository.getBaselineByKey(sourceKey)
                val fetchedKeys = uniquePosts.map { it.first }

                if (existingBaseline == null || !existingBaseline.isBaselineInitialized) {
                    repository.upsertBaseline(
                        SavedCatalogBaselineEntity(
                            sourceKey = sourceKey,
                            sourceType = "ONLYHAVEN_CREATOR",
                            sourceName = sourceName,
                            knownSceneIds = fetchedKeys.distinct(),
                            isBaselineInitialized = true,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    return@withLock 0
                }

                val knownSet = existingBaseline.knownSceneIds
                    .asSequence()
                    .map { canonicalSceneId(it) }
                    .filter { it.isNotEmpty() }
                    .toHashSet()

                val newlyDiscovered = uniquePosts.filter { (postKey, _) ->
                    canonicalSceneId(postKey) !in knownSet
                }

                val updatedKnownIds = (fetchedKeys.map { canonicalSceneId(it) } + existingBaseline.knownSceneIds.map { canonicalSceneId(it) })
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .take(MAX_KNOWN_SCENE_IDS)

                if (newlyDiscovered.isNotEmpty() || updatedKnownIds != existingBaseline.knownSceneIds) {
                    repository.upsertBaseline(
                        existingBaseline.copy(
                            knownSceneIds = updatedKnownIds,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }

                if (newlyDiscovered.isEmpty()) return@withLock 0

                var insertedCount = 0
                val hidePreview = settings.blurCovers || settings.betaTestPrivacy
                val redactLockScreen = shouldRedactLockScreen(settings)
                val dateFormatter = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                val todayDateKey = SceneReleasePolicy.currentLocalDateKey()

                for ((postKey, mediaItem) in newlyDiscovered.reversed()) {
                    val dateStr = if (mediaItem.publishedAt > 0L) {
                        runCatching { dateFormatter.format(java.util.Date(mediaItem.publishedAt)) }.getOrNull()
                    } else {
                        null
                    }
                    // Strict Same-Day Gate for Onlyhaven/Pawchive: skip historical or undated imported posts
                    val postDateKey = dateStr?.let { SceneReleasePolicy.parseDateKey(it) }
                    if (postDateKey == null || postDateKey < todayDateKey) {
                        continue
                    }

                    val canonicalPostKey = canonicalSceneId(postKey)
                    val notificationId = "ONLYHAVEN_CREATOR_$canonicalPostKey"
                    val attachmentCount = mediaItem.totalAttachmentsCount
                    val kindLabel = when (mediaItem.kind.lowercase(Locale.US)) {
                        "video" -> if (attachmentCount > 1) "New Video Post ($attachmentCount files)" else "New Video Post"
                        "gif" -> if (attachmentCount > 1) "New GIF Post ($attachmentCount files)" else "New GIF Post"
                        else -> if (attachmentCount > 1) "New Photo Set ($attachmentCount photos)" else "New Photo Post"
                    }
                    val cleanCaption = mediaItem.postCaption
                        ?.replace(WHITESPACE_REGEX, " ")
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                    val sceneTitle = cleanCaption ?: kindLabel
                    val durationSec = mediaItem.durationMs?.let { (it / 1000L).toInt().takeIf { s -> s > 0 } }

                    val entity = NotificationEntity(
                        id = notificationId,
                        sceneId = canonicalPostKey,
                        sceneTitle = sceneTitle,
                        sceneCode = mediaItem.postId.takeIf { it.isNotBlank() },
                        sceneCoverUrl = mediaItem.thumbnailUrl.ifBlank { creator.avatarUrl },
                        sceneDate = dateStr,
                        studioId = "onlyhaven_$cleanService",
                        studioName = if (isPawchiveCreator) "Pawchive" else "Onlyhaven",
                        studioLogo = creator.avatarUrl.takeIf { it.isNotBlank() },
                        durationSeconds = durationSec,
                        sourceType = "ONLYHAVEN_CREATOR",
                        sourceId = sourceId,
                        sourceName = sourceName,
                        sourceImageUrl = creator.avatarUrl,
                        isJavStash = false,
                        isRead = false,
                        createdAt = System.currentTimeMillis(),
                        sceneJson = com.example.data.local.entity.serializeOnlyhavenCreatorForNotification(
                            creator = creator,
                            postId = mediaItem.postId.ifBlank { mediaItem.id },
                            postCaption = sceneTitle,
                            mediaKind = mediaItem.kind,
                            attachmentsCount = attachmentCount
                        )
                    )
                    val (shouldAlert, finalEntity) = insertOrUpgradeNotificationWithDeduplication(
                        context = context,
                        repository = repository,
                        entity = entity
                    )
                    if (shouldAlert) {
                        insertedCount++
                        val pending = PendingSystemNotification(
                            notification = finalEntity
                        )
                        if (pendingAlertsOut != null) {
                            pendingAlertsOut.add(pending)
                        } else {
                            SceneNotificationHelper.postNotificationBatch(
                                context = context,
                                items = listOf(pending),
                                hidePreviewImage = hidePreview,
                                redactLockScreen = redactLockScreen
                            )
                        }
                    }
                }

                if (insertedCount > 0 && pendingAlertsOut == null) {
                    runCatching { repository.pruneOldNotifications(MAX_STORED_NOTIFICATIONS) }
                }
                insertedCount
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Onlyhaven creator sync error for $sourceName", e)
            -1
        }
    }

    internal suspend fun syncBuiltInSexMexCatalogueInternal(
        context: Context,
        repository: GoonyRepository,
        settings: SettingsEntity,
        fetchedScenesOverride: List<StashScene>? = null,
        pendingAlertsOut: MutableList<PendingSystemNotification>? = null,
        todayDateKey: Int = SceneReleasePolicy.currentLocalDateKey(),
        skipFollowedActorIds: Set<String> = emptySet()
    ): Pair<Int, List<StashScene>> {
        return try {
            val fetchedPage = if (fetchedScenesOverride != null) {
                com.example.network.SexMexScenesPage(scenes = fetchedScenesOverride, fetchFailed = false)
            } else {
                SexMexScraper.getLatestSexMexScenesForNotifications(forceRefresh = true, maxPages = 2)
            }
            val rawScenes = fetchedPage.scenes
            if (fetchedScenesOverride == null && fetchedPage.fetchFailed) {
                return -1 to emptyList()
            }
            val fetched = rawScenes
                .filterNot { scene ->
                    isStudioBlocked(scene.studioId, scene.studioName, settings) ||
                        isStudioBlocked(scene.parentStudioId, scene.parentStudioName, settings)
                }
                .map { scene ->
                    val canonicalId = canonicalSceneId(scene.id)
                    val cleaned = cleanSexMexScenePerformers(scene.copy(id = canonicalId))
                    StashDbApiService.applyBlockMalePerformersToScene(
                        cleaned,
                        settings.blockMalePerformers
                    )
                }
            if (rawScenes.isEmpty()) return 0 to emptyList()
            if (fetched.isEmpty()) return 0 to emptyList()

            val savedActors = repository.allActors.first()
            val savedStudios = repository.allStudios.first()
            val followedSexMexActors = savedActors.filter { SexMexScraper.isSexMexActorId(it.stashDbId) }
            val unfollowedScenes = mutableListOf<StashScene>()
            val followedByActorId = linkedMapOf<String, Pair<ActorEntity, MutableList<StashScene>>>()

            for (scene in fetched) {
                val matchedActor = findMatchingFollowedSexMexActor(followedSexMexActors, scene)
                if (matchedActor != null) {
                    val entry = followedByActorId.getOrPut(matchedActor.id) { matchedActor to mutableListOf() }
                    entry.second.add(scene)
                } else {
                    unfollowedScenes.add(scene)
                }
            }

            var totalInserted = 0
            val catalogueKey = catalogueBaselineKey(SEXMEX_CATALOG_ID)
            val existingCatalogueBaseline = repository.getBaselineByKey(catalogueKey)

            if (unfollowedScenes.isNotEmpty()) {
                totalInserted += processFetchedScenesForSavedSource(
                    context = context,
                    repository = repository,
                    settings = settings,
                    sourceKey = catalogueKey,
                    sourceType = "CATALOGUE",
                    sourceId = SEXMEX_CATALOG_ID,
                    sourceName = "SexMex",
                    sourceImageUrl = SexMexScraper.SEXMEX_LOGO_URL,
                    isJavStash = false,
                    fetchedScenes = unfollowedScenes,
                    studioBgColorHex = "#000000",
                    pendingAlertsOut = pendingAlertsOut,
                    todayDateKey = todayDateKey,
                    savedStudios = savedStudios
                )
            }

            if (followedByActorId.isNotEmpty()) {
                val stashApiKey = settings.stashDbApiKey.ifBlank { TestDefaults.STASHDB_KEY }
                val catalogBaselineSnapshot = repository.getBaselineByKey(catalogueKey) ?: existingCatalogueBaseline
                val catalogKnownSet = catalogBaselineSnapshot?.knownSceneIds
                    ?.asSequence()
                    ?.map { canonicalSceneId(it) }
                    ?.filter { it.isNotEmpty() }
                    ?.toHashSet()
                    ?: emptySet()
                val hidePreview = settings.blurCovers || settings.betaTestPrivacy
                val redactLockScreen = shouldRedactLockScreen(settings)

                for ((actorId, pair) in followedByActorId) {
                    if (actorId in skipFollowedActorIds) continue
                    val (matchedActor, actorScenes) = pair
                    val cleanActorName = normalizeSexMexPerformerNameForDisplay(matchedActor.name)
                        .ifBlank { matchedActor.name.trim() }
                    var resolvedAvatar = matchedActor.imageUrl.trim()
                    if (resolvedAvatar.isBlank()) {
                        resolvedAvatar = actorScenes.asSequence()
                            .flatMap { it.femalePerformers.asSequence() + it.allPerformers.asSequence() }
                            .firstOrNull { perf ->
                                perf.imageUrl?.isNotBlank() == true &&
                                    normalizeSexMexPerformerNameForDisplay(perf.name).equals(cleanActorName, ignoreCase = true)
                            }?.imageUrl.orEmpty().trim()
                    }
                    if (resolvedAvatar.isBlank() &&
                        cleanActorName.isNotBlank() &&
                        !shouldSkipStashAvatarLookup(context, cleanActorName, isJavStash = false)
                    ) {
                        resolvedAvatar = StashDbApiService.resolvePerformerAvatarFromStashDb(
                            performerName = cleanActorName,
                            apiKey = stashApiKey,
                            isJavStash = false
                        ).orEmpty().trim()
                        if (resolvedAvatar.isNotBlank()) {
                            clearMissingStashAvatar(context, cleanActorName, isJavStash = false)
                        } else {
                            recordMissingStashAvatar(context, cleanActorName, isJavStash = false)
                        }
                    }
                    if (resolvedAvatar.isNotBlank() && matchedActor.imageUrl.isBlank()) {
                        repository.backfillActorImageIfBlank(matchedActor.id, resolvedAvatar)
                    }

                    val actorKey = actorBaselineKey(matchedActor)
                    val actorBaseline = getOrMigrateSexMexActorBaseline(repository, matchedActor)
                    val effectiveSourceId = matchedActor.stashDbId?.takeIf { it.isNotBlank() } ?: matchedActor.id

                    if (actorBaseline != null && actorBaseline.isBaselineInitialized) {
                        totalInserted += processFetchedScenesForSavedSource(
                            context = context,
                            repository = repository,
                            settings = settings,
                            sourceKey = actorKey,
                            sourceType = "ACTOR",
                            sourceId = effectiveSourceId,
                            sourceName = cleanActorName,
                            sourceImageUrl = resolvedAvatar,
                            isJavStash = false,
                            fetchedScenes = actorScenes,
                            actorPositionX = matchedActor.imagePositionX,
                            actorPositionY = matchedActor.imagePositionY,
                            actorZoom = matchedActor.imageZoom,
                            pendingAlertsOut = pendingAlertsOut,
                            todayDateKey = todayDateKey,
                            savedStudios = savedStudios
                        )
                    } else if (catalogBaselineSnapshot != null && catalogBaselineSnapshot.isBaselineInitialized) {
                        sourceMutexFor(actorKey).withLock {
                            val existingPendingBySceneId = repository.getPendingUpcomingBySourceKey(actorKey)
                                .associateBy { canonicalSceneId(it.sceneId) }
                            val releasedNewToday = actorScenes.filter { scene ->
                                val sid = canonicalSceneId(scene.id)
                                val dateKey = SceneReleasePolicy.parseDateKey(scene.date)
                                val isHiddenComp = settings.hideStashCompilations &&
                                    StashDbApiService.isStashDbCompilationTitleScene(scene, settings.compilationExcludedKeywords)
                                sid.isNotEmpty() && !isHiddenComp && sid !in catalogKnownSet && dateKey != null && dateKey == todayDateKey
                            }
                            for (scene in releasedNewToday.reversed()) {
                                val sid = canonicalSceneId(scene.id)
                                existingPendingBySceneId[sid]?.let { pendingItem ->
                                    repository.deletePendingUpcomingById(pendingItem.id)
                                }
                                val entity = NotificationEntity(
                                    id = buildSexMexActorNotificationId(cleanActorName, sid),
                                    sceneId = sid,
                                    sceneTitle = scene.title.ifBlank { scene.code ?: "New Scene" },
                                    sceneCode = scene.code,
                                    sceneCoverUrl = scene.coverUrl.orEmpty(),
                                    sceneDate = scene.date,
                                    studioId = scene.studioId ?: "sexmex",
                                    studioName = scene.studioName ?: "SexMex",
                                    studioLogo = scene.studioLogo ?: SexMexScraper.SEXMEX_LOGO_URL,
                                    durationSeconds = scene.durationSeconds,
                                    sourceType = "ACTOR",
                                    sourceId = effectiveSourceId,
                                    sourceName = cleanActorName,
                                    sourceImageUrl = resolvedAvatar,
                                    isJavStash = false,
                                    isRead = false,
                                    createdAt = System.currentTimeMillis(),
                                    sceneJson = com.example.data.local.entity.serializeStashSceneForNotification(scene)
                                )
                                val (shouldAlert, finalEntity) = insertOrUpgradeNotificationWithDeduplication(
                                    context = context,
                                    repository = repository,
                                    entity = entity
                                )
                                if (shouldAlert) {
                                    totalInserted++
                                    val pending = PendingSystemNotification(
                                        notification = finalEntity,
                                        actorPositionX = matchedActor.imagePositionX,
                                        actorPositionY = matchedActor.imagePositionY,
                                        actorZoom = matchedActor.imageZoom
                                    )
                                    if (pendingAlertsOut != null) {
                                        pendingAlertsOut.add(pending)
                                    } else {
                                        SceneNotificationHelper.postNotificationBatch(
                                            context = context,
                                            items = listOf(pending),
                                            hidePreviewImage = hidePreview,
                                            redactLockScreen = redactLockScreen
                                        )
                                    }
                                }
                            }
                            val releasedActorIds = actorScenes
                                .filterNot { SceneReleasePolicy.isUpcomingScene(it, todayDateKey) }
                                .map { canonicalSceneId(it.id) }
                                .filter { it.isNotEmpty() }
                                .distinct()
                                .take(MAX_KNOWN_SCENE_IDS)
                            releasedActorIds.forEach { sid ->
                                existingPendingBySceneId[sid]?.let { pendingItem ->
                                    repository.deletePendingUpcomingById(pendingItem.id)
                                }
                            }
                            if (releasedActorIds.isNotEmpty()) {
                                val mergedKnown = (releasedActorIds + actorBaseline?.knownSceneIds.orEmpty().map { canonicalSceneId(it) })
                                    .filter { it.isNotEmpty() }
                                    .distinct()
                                    .take(MAX_KNOWN_SCENE_IDS)
                                repository.upsertBaseline(
                                    SavedCatalogBaselineEntity(
                                        sourceKey = actorKey,
                                        sourceType = "ACTOR",
                                        sourceName = cleanActorName,
                                        knownSceneIds = mergedKnown,
                                        isBaselineInitialized = true,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                            }
                        }
                    }
                }

                // Keep CATALOGUE:sexmex_latest baseline aware of followed scenes' released IDs
                // so unfollowing a SexMex actress later won't trigger historical alerts.
                sourceMutexFor(catalogueKey).withLock {
                    val releasedFollowedIds = followedByActorId.values
                        .asSequence()
                        .flatMap { it.second.asSequence() }
                        .filterNot { SceneReleasePolicy.isUpcomingScene(it, todayDateKey) }
                        .map { canonicalSceneId(it.id) }
                        .filter { it.isNotEmpty() }
                        .toList()
                    if (releasedFollowedIds.isNotEmpty()) {
                        val currentBaseline = repository.getBaselineByKey(catalogueKey)
                        val updatedKnown = (releasedFollowedIds + currentBaseline?.knownSceneIds.orEmpty().map { canonicalSceneId(it) })
                            .filter { it.isNotEmpty() }
                            .distinct()
                            .take(MAX_KNOWN_SCENE_IDS)
                        repository.upsertBaseline(
                            SavedCatalogBaselineEntity(
                                sourceKey = catalogueKey,
                                sourceType = "CATALOGUE",
                                sourceName = "SexMex",
                                knownSceneIds = updatedKnown,
                                isBaselineInitialized = currentBaseline?.isBaselineInitialized == true || unfollowedScenes.isNotEmpty(),
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                    }
                }
            }

            totalInserted to fetched
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Built-in SexMex catalogue sync error", e)
            -1 to emptyList()
        }
    }

    private suspend fun syncCustomPornhubCatalogueInternal(
        context: Context,
        repository: GoonyRepository,
        catalogue: CustomPornhubCatalogue,
        settings: SettingsEntity,
        fetchedItemsOverride: List<PornhubVideoItem>? = null,
        pendingAlertsOut: MutableList<PendingSystemNotification>? = null,
        todayDateKey: Int = SceneReleasePolicy.currentLocalDateKey()
    ): Pair<Int, List<StashScene>> {
        return try {
            if (isStudioBlocked("pornhub", "PornHub", settings)) return 0 to emptyList()
            val pageData = if (fetchedItemsOverride != null) {
                null
            } else {
                PornhubScraper.fetchProfileVideos(
                    profileName = catalogue.modelName,
                    profileUrl = catalogue.profileUrl,
                    sort = PornhubProfileSort.MOST_RECENT,
                    page = 1
                )
            }
            val rawItems = fetchedItemsOverride ?: pageData?.items.orEmpty()
            if (rawItems.isEmpty()) {
                return if (fetchedItemsOverride == null) (-1 to emptyList()) else (0 to emptyList())
            }

            val fetchedProfileAvatar = pageData?.profileDetails?.avatarUrl?.trim().orEmpty()
            if (catalogue.avatarUrl.isBlank() && fetchedProfileAvatar.isNotBlank()) {
                persistCustomCatalogueAvatarIfBlank(
                    context = context,
                    prefsKey = "custom_pornhub_catalogues_json",
                    catalogueId = catalogue.id,
                    avatarUrl = fetchedProfileAvatar
                )
            }
            val resolvedAvatar = catalogue.avatarUrl.trim()
                .ifBlank { fetchedProfileAvatar }

            val mapped = rawItems.map { item ->
                mapPornhubItemForNotification(
                    item = item,
                    catalogue = catalogue.copy(avatarUrl = resolvedAvatar)
                )
            }
            val inserted = processFetchedScenesForSavedSource(
                context = context,
                repository = repository,
                settings = settings,
                sourceKey = catalogueBaselineKey(catalogue.id),
                sourceType = "CATALOGUE",
                sourceId = catalogue.id,
                sourceName = catalogue.modelName,
                sourceImageUrl = resolvedAvatar,
                isJavStash = false,
                fetchedScenes = mapped,
                pendingAlertsOut = pendingAlertsOut,
                todayDateKey = todayDateKey
            )
            inserted to mapped
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Pornhub catalogue sync error for ${catalogue.modelName}", e)
            -1 to emptyList()
        }
    }

    private suspend fun syncCustomXhamsterCatalogueInternal(
        context: Context,
        repository: GoonyRepository,
        catalogue: CustomXhamsterCatalogue,
        settings: SettingsEntity,
        fetchedItemsOverride: List<XhamsterVideoItem>? = null,
        pendingAlertsOut: MutableList<PendingSystemNotification>? = null,
        todayDateKey: Int = SceneReleasePolicy.currentLocalDateKey()
    ): Pair<Int, List<StashScene>> {
        return try {
            if (isStudioBlocked("xhamster", "xHamster", settings)) return 0 to emptyList()
            val pageData = if (fetchedItemsOverride != null) {
                null
            } else {
                XhamsterCatalogScraper.fetchProfileVideos(
                    profileName = catalogue.modelName,
                    profileUrl = catalogue.profileUrl,
                    sort = XhamsterProfileSort.NEWEST,
                    quality = XhamsterQualityFilter.ALL,
                    page = 1
                )
            }
            val rawItems = fetchedItemsOverride ?: pageData?.items.orEmpty()
            if (rawItems.isEmpty()) {
                return if (fetchedItemsOverride == null) (-1 to emptyList()) else (0 to emptyList())
            }

            val fetchedProfileAvatar = pageData?.profileDetails?.avatarUrl?.trim().orEmpty()
            if (catalogue.avatarUrl.isBlank() && fetchedProfileAvatar.isNotBlank()) {
                persistCustomCatalogueAvatarIfBlank(
                    context = context,
                    prefsKey = "custom_xhamster_catalogues_json",
                    catalogueId = catalogue.id,
                    avatarUrl = fetchedProfileAvatar
                )
            }
            val resolvedAvatar = catalogue.avatarUrl.trim()
                .ifBlank { fetchedProfileAvatar }

            val mapped = rawItems.map { item ->
                mapXhamsterItemForNotification(
                    item = item,
                    catalogue = catalogue.copy(avatarUrl = resolvedAvatar)
                )
            }
            val inserted = processFetchedScenesForSavedSource(
                context = context,
                repository = repository,
                settings = settings,
                sourceKey = catalogueBaselineKey(catalogue.id),
                sourceType = "CATALOGUE",
                sourceId = catalogue.id,
                sourceName = catalogue.modelName,
                sourceImageUrl = resolvedAvatar,
                isJavStash = false,
                fetchedScenes = mapped,
                pendingAlertsOut = pendingAlertsOut,
                todayDateKey = todayDateKey
            )
            inserted to mapped
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "xHamster catalogue sync error for ${catalogue.modelName}", e)
            -1 to emptyList()
        }
    }

    private suspend fun syncSavedActorInternal(
        context: Context,
        repository: GoonyRepository,
        actor: ActorEntity,
        settings: SettingsEntity,
        useMicroProbe: Boolean = false,
        preFetchedProbe: SceneProbeResult? = null,
        pendingAlertsOut: MutableList<PendingSystemNotification>? = null,
        todayDateKey: Int = SceneReleasePolicy.currentLocalDateKey()
    ): Pair<Int, List<StashScene>> {
        if (SexMexScraper.isSexMexActorId(actor.stashDbId)) {
            return try {
                val strippedName = SexMexScraper.stripSexMexCatalogSuffix(actor.name)
                val cleanName = SexMexScraper.normalizePerformerName(strippedName)
                    .ifBlank { cleanPerformerName(strippedName).ifBlank { strippedName } }
                val rawRef = SexMexScraper.extractSexMexActorRef(actor.stashDbId)
                val page = SexMexScraper.scrapePerformerScenes(
                    performerName = cleanName,
                    rawPerformerId = rawRef,
                    forceRefresh = true
                )
                val fetched = page.scenes
                    .filterNot { scene ->
                        isStudioBlocked(scene.studioId, scene.studioName, settings) ||
                            isStudioBlocked(scene.parentStudioId, scene.parentStudioName, settings)
                    }
                    .map { scene ->
                        val canonicalId = canonicalSceneId(scene.id)
                        val cleaned = cleanSexMexScenePerformers(scene.copy(id = canonicalId))
                        StashDbApiService.applyBlockMalePerformersToScene(
                            cleaned,
                            settings.blockMalePerformers
                        )
                    }

                var resolvedImageUrl = actor.imageUrl.trim()
                val updatedSexMexId = page.resolvedUrl?.takeIf { it.isNotBlank() }?.let { resolvedUrl ->
                    SexMexScraper.buildSexMexActorId(resolvedUrl, cleanName)
                } ?: actor.stashDbId
                if (resolvedImageUrl.isBlank() &&
                    cleanName.isNotBlank() &&
                    !shouldSkipStashAvatarLookup(context, cleanName, isJavStash = false)
                ) {
                    val stashApiKey = settings.stashDbApiKey.ifBlank { TestDefaults.STASHDB_KEY }
                    val fallbackImg = StashDbApiService.resolvePerformerAvatarFromStashDb(
                        performerName = cleanName,
                        apiKey = stashApiKey,
                        isJavStash = false
                    ).orEmpty().trim()
                    if (fallbackImg.isNotBlank()) {
                        clearMissingStashAvatar(context, cleanName, isJavStash = false)
                        resolvedImageUrl = fallbackImg
                    } else {
                        recordMissingStashAvatar(context, cleanName, isJavStash = false)
                    }
                }
                if (!updatedSexMexId.isNullOrBlank() && updatedSexMexId != actor.stashDbId) {
                    repository.updateActorStashDbIdIfChanged(actor.id, updatedSexMexId)
                }
                if (resolvedImageUrl.isNotBlank() && actor.imageUrl.isBlank()) {
                    repository.backfillActorImageIfBlank(actor.id, resolvedImageUrl)
                }

                // Ensure any legacy name-based SexMex baseline key is migrated before syncing
                getOrMigrateSexMexActorBaseline(repository, actor)

                if (fetched.isNotEmpty()) {
                    val sourceKey = actorBaselineKey(actor)
                    val inserted = processFetchedScenesForSavedSource(
                        context = context,
                        repository = repository,
                        settings = settings,
                        sourceKey = sourceKey,
                        sourceType = "ACTOR",
                        sourceId = updatedSexMexId ?: actor.id,
                        sourceName = cleanName,
                        sourceImageUrl = resolvedImageUrl,
                        isJavStash = false,
                        fetchedScenes = fetched,
                        actorPositionX = actor.imagePositionX,
                        actorPositionY = actor.imagePositionY,
                        actorZoom = actor.imageZoom,
                        pendingAlertsOut = pendingAlertsOut,
                        todayDateKey = todayDateKey
                    )
                    inserted to fetched
                } else {
                    if (page.fetchFailed) -1 to emptyList() else 0 to emptyList()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "SexMex actor sync error for ${actor.name}", e)
                -1 to emptyList()
            }
        }

        val isJav = actor.isJavStash
        val apiKey = if (isJav) {
            settings.javstashApiKey.ifBlank { TestDefaults.JAVSTASH_KEY }
        } else {
            settings.stashDbApiKey.ifBlank { TestDefaults.STASHDB_KEY }
        }
        return try {
            var targetId = actor.stashDbId.takeIf { isStashUuidFormat(it) }.orEmpty()
            var resolvedImageUrl = actor.imageUrl.trim()
            val cleanName = cleanPerformerName(actor.name).ifBlank { actor.name.trim() }
            if (targetId.isBlank() && actor.name.isNotBlank()) {
                val searchRes = StashDbApiService.searchPerformers(
                    query = cleanName,
                    apiKey = apiKey,
                    blockMalePerformers = settings.blockMalePerformers,
                    isJavStash = isJav
                ).getOrNull()
                val matched = searchRes?.firstOrNull {
                    it.name.equals(cleanName, ignoreCase = true) ||
                        cleanPerformerName(it.name).equals(cleanName, ignoreCase = true) ||
                        it.aliases.any { al -> al.equals(cleanName, ignoreCase = true) }
                }
                if (matched != null) {
                    targetId = matched.id
                    if (resolvedImageUrl.isBlank()) resolvedImageUrl = matched.imageUrl.orEmpty().trim()
                    if (targetId.isNotBlank() && targetId != actor.stashDbId) {
                        repository.updateActorStashDbIdIfChanged(actor.id, targetId)
                    }
                    if (resolvedImageUrl.isNotBlank() && actor.imageUrl.isBlank()) {
                        repository.backfillActorImageIfBlank(actor.id, resolvedImageUrl)
                    }
                }
            }

            if (targetId.isBlank()) {
                return -1 to emptyList()
            }

            val sourceKey = actorBaselineKey(actor)
            val existingBaseline = repository.getBaselineByKey(sourceKey)
                ?: if (!actor.isJavStash) repository.getBaselineByKey(actorBaselineKey(actor.name)) else null
            val existingPending = repository.getPendingUpcomingBySourceKey(sourceKey)

            val rawScenes: List<StashScene> = if (useMicroProbe && existingBaseline != null && existingBaseline.isBaselineInitialized) {
                val probeData = preFetchedProbe ?: StashDbApiService.probePerformerSceneIds(
                    performerId = targetId,
                    apiKey = apiKey,
                    perPage = MICRO_PROBE_ACTOR_PER_PAGE,
                    isJavStash = isJav
                ).getOrNull() ?: return -1 to emptyList()
                val actionableIds = extractActionableProbeSceneIds(
                    entries = probeData.entries,
                    existingBaseline = existingBaseline,
                    existingPending = existingPending,
                    todayDateKey = todayDateKey
                )
                if (actionableIds.isEmpty()) {
                    if (resolvedImageUrl.isBlank() && cleanName.isNotBlank()) {
                        val fallbackImg = StashDbApiService.resolvePerformerAvatarFromStashDb(
                            performerName = cleanName,
                            apiKey = apiKey,
                            isJavStash = isJav
                        ).orEmpty().trim()
                        if (fallbackImg.isNotBlank()) {
                            repository.backfillActorImageIfBlank(actor.id, fallbackImg)
                        }
                    }
                    return 0 to emptyList()
                }
                StashDbApiService.fetchScenesByIdsBatch(
                    ids = actionableIds,
                    apiKey = apiKey,
                    isJavStash = isJav,
                    blockMalePerformers = settings.blockMalePerformers
                ).getOrNull() ?: StashDbApiService.queryPerformerScenes(
                    performerId = targetId,
                    apiKey = apiKey,
                    page = 1,
                    perPage = actionableIds.size.coerceIn(10, 25),
                    blockMalePerformers = settings.blockMalePerformers,
                    isJavStash = isJav,
                    bypassCache = true
                ).getOrNull()?.scenes ?: return -1 to emptyList()
            } else {
                StashDbApiService.queryPerformerScenes(
                    performerId = targetId,
                    apiKey = apiKey,
                    page = 1,
                    perPage = 20,
                    blockMalePerformers = settings.blockMalePerformers,
                    isJavStash = isJav,
                    bypassCache = true
                ).getOrNull()?.scenes ?: return -1 to emptyList()
            }

            val fetched = rawScenes.filterNot { scene ->
                isStudioBlocked(scene.studioId, scene.studioName, settings) ||
                    isStudioBlocked(scene.parentStudioId, scene.parentStudioName, settings)
            }.map { scene ->
                StashDbApiService.applyBlockMalePerformersToScene(scene, settings.blockMalePerformers)
            }

            if (resolvedImageUrl.isBlank() && fetched.isNotEmpty()) {
                val scenePerfImg = fetched.asSequence()
                    .flatMap { (it.allPerformers + it.femalePerformers).asSequence() }
                    .firstOrNull { perf ->
                        perf.id == targetId ||
                            perf.name.equals(cleanName, ignoreCase = true) ||
                            cleanPerformerName(perf.name).equals(cleanName, ignoreCase = true)
                    }?.imageUrl?.trim().orEmpty()
                val fallbackImg = scenePerfImg.ifBlank {
                    StashDbApiService.resolvePerformerAvatarFromStashDb(
                        performerName = cleanName,
                        apiKey = apiKey,
                        isJavStash = isJav
                    ).orEmpty().trim()
                }
                if (fallbackImg.isNotBlank()) {
                    resolvedImageUrl = fallbackImg
                    repository.backfillActorImageIfBlank(actor.id, resolvedImageUrl)
                }
            }

            if (fetched.isNotEmpty()) {
                val inserted = processFetchedScenesForSavedSource(
                    context = context,
                    repository = repository,
                    settings = settings,
                    sourceKey = sourceKey,
                    sourceType = "ACTOR",
                    sourceId = targetId,
                    sourceName = actor.name,
                    sourceImageUrl = resolvedImageUrl,
                    isJavStash = isJav,
                    fetchedScenes = fetched,
                    actorPositionX = actor.imagePositionX,
                    actorPositionY = actor.imagePositionY,
                    actorZoom = actor.imageZoom,
                    pendingAlertsOut = pendingAlertsOut,
                    todayDateKey = todayDateKey
                )
                return inserted to fetched
            }
            0 to emptyList()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Actor sync error for ${actor.name}", e)
            -1 to emptyList()
        }
    }

    private suspend fun syncSavedStudioInternal(
        context: Context,
        repository: GoonyRepository,
        studio: StudioEntity,
        settings: SettingsEntity,
        useMicroProbe: Boolean = false,
        preFetchedProbe: SceneProbeResult? = null,
        pendingAlertsOut: MutableList<PendingSystemNotification>? = null,
        todayDateKey: Int = SceneReleasePolicy.currentLocalDateKey(),
        savedStudios: List<StudioEntity>? = null
    ): Pair<Int, List<StashScene>> {
        val isJav = studio.isJavStash
        val apiKey = if (isJav) {
            settings.javstashApiKey.ifBlank { TestDefaults.JAVSTASH_KEY }
        } else {
            settings.stashDbApiKey.ifBlank { TestDefaults.STASHDB_KEY }
        }
        return try {
            var targetId = studio.stashDbId.takeIf { isStashUuidFormat(it) }.orEmpty()
            var childIds: List<String>? = null
            var resolvedLogoUrl = (studio.logoUrl ?: studio.imageUrl)?.trim()?.takeIf { it.isNotEmpty() }
            if (targetId.isBlank() && studio.name.isNotBlank()) {
                val studiosRes = StashDbApiService.searchStudios(studio.name.trim(), apiKey, isJavStash = isJav).getOrNull()
                val matched = studiosRes?.firstOrNull {
                    it.name.equals(studio.name.trim(), ignoreCase = true)
                }
                if (matched != null) {
                    targetId = matched.id
                    childIds = matched.childIds
                    if (resolvedLogoUrl.isNullOrBlank()) {
                        resolvedLogoUrl = matched.logoUrl?.trim()?.takeIf { it.isNotEmpty() }
                    }
                    if (targetId != studio.stashDbId || resolvedLogoUrl != studio.logoUrl) {
                        repository.backfillStudioMetadataIfBlank(
                            id = studio.id,
                            stashDbId = targetId,
                            logoUrl = resolvedLogoUrl
                        )
                    }
                }
            }

            if (targetId.isBlank()) {
                return -1 to emptyList()
            }

            val sourceKey = studioBaselineKey(studio)
            val existingBaseline = repository.getBaselineByKey(sourceKey)
            val existingPending = repository.getPendingUpcomingBySourceKey(sourceKey)

            val rawScenes: List<StashScene> = if (useMicroProbe && existingBaseline != null && existingBaseline.isBaselineInitialized) {
                val probeData = preFetchedProbe ?: StashDbApiService.probeStudioSceneIds(
                    studioId = targetId,
                    apiKey = apiKey,
                    perPage = MICRO_PROBE_STUDIO_PER_PAGE,
                    providedChildIds = childIds,
                    isJavStash = isJav
                ).getOrNull() ?: return -1 to emptyList()
                val actionableIds = extractActionableProbeSceneIds(
                    entries = probeData.entries,
                    existingBaseline = existingBaseline,
                    existingPending = existingPending,
                    todayDateKey = todayDateKey
                )
                if (actionableIds.isEmpty()) {
                    if (resolvedLogoUrl.isNullOrBlank()) {
                        val fallbackLogo = StashDbApiService.getCachedStudioLogo(studio.name)
                            ?: StashDbApiService.findStudio(targetId, apiKey, isJavStash = isJav)?.logoUrl?.trim()?.takeIf { it.isNotEmpty() }
                            ?: StashDbApiService.resolveStudioLogoFromStashDb(studio.name, apiKey, isJavStash = isJav)
                        if (!fallbackLogo.isNullOrBlank()) {
                            repository.backfillStudioLogoIfBlank(studio.id, fallbackLogo)
                        }
                    }
                    return 0 to emptyList()
                }
                StashDbApiService.fetchScenesByIdsBatch(
                    ids = actionableIds,
                    apiKey = apiKey,
                    isJavStash = isJav,
                    blockMalePerformers = settings.blockMalePerformers
                ).getOrNull() ?: StashDbApiService.queryStudioScenes(
                    studioId = targetId,
                    apiKey = apiKey,
                    page = 1,
                    perPage = actionableIds.size.coerceIn(10, 25),
                    providedChildIds = childIds,
                    blockMalePerformers = settings.blockMalePerformers,
                    isJavStash = isJav,
                    bypassCache = true
                ).getOrNull()?.scenes ?: return -1 to emptyList()
            } else {
                StashDbApiService.queryStudioScenes(
                    studioId = targetId,
                    apiKey = apiKey,
                    page = 1,
                    perPage = 20,
                    providedChildIds = childIds,
                    blockMalePerformers = settings.blockMalePerformers,
                    isJavStash = isJav,
                    bypassCache = true
                ).getOrNull()?.scenes ?: return -1 to emptyList()
            }

            val fetched = rawScenes.filterNot { scene ->
                isStudioBlocked(scene.studioId, scene.studioName, settings) ||
                    isStudioBlocked(scene.parentStudioId, scene.parentStudioName, settings)
            }.map { scene ->
                StashDbApiService.applyBlockMalePerformersToScene(scene, settings.blockMalePerformers)
            }

            if (resolvedLogoUrl.isNullOrBlank()) {
                val ownSceneStudioLogo = fetched.firstOrNull { s ->
                    s.studioId == targetId || s.studioName.equals(studio.name, ignoreCase = true)
                }?.studioLogo?.trim()?.takeIf { it.isNotEmpty() }
                val fallbackLogo = ownSceneStudioLogo
                    ?: StashDbApiService.getCachedStudioLogo(studio.name)
                    ?: StashDbApiService.findStudio(targetId, apiKey, isJavStash = isJav)?.logoUrl?.trim()?.takeIf { it.isNotEmpty() }
                    ?: StashDbApiService.resolveStudioLogoFromStashDb(studio.name, apiKey, isJavStash = isJav)
                if (!fallbackLogo.isNullOrBlank()) {
                    resolvedLogoUrl = fallbackLogo
                    repository.backfillStudioMetadataIfBlank(
                        id = studio.id,
                        stashDbId = targetId,
                        logoUrl = resolvedLogoUrl
                    )
                }
            }

            if (fetched.isNotEmpty()) {
                val effectiveSavedStudios = savedStudios ?: repository.allStudios.first()
                val inserted = processFetchedScenesForSavedSource(
                    context = context,
                    repository = repository,
                    settings = settings,
                    sourceKey = sourceKey,
                    sourceType = "STUDIO",
                    sourceId = targetId,
                    sourceName = studio.name,
                    sourceImageUrl = resolvedLogoUrl.orEmpty(),
                    isJavStash = isJav,
                    fetchedScenes = fetched,
                    studioBgColorHex = studio.logoBgColor,
                    pendingAlertsOut = pendingAlertsOut,
                    todayDateKey = todayDateKey,
                    savedStudios = effectiveSavedStudios
                )
                return inserted to fetched
            }
            0 to emptyList()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Studio sync error for ${studio.name}", e)
            -1 to emptyList()
        }
    }

    /**
     * Atomically inserts or upgrades a notification with strict Actor-First cross-source deduplication:
     * - If an equal-or-higher-priority notification already exists for [entity.sceneId], skips insertion.
     * - If only lower-priority notifications exist (e.g., Studio/General Catalogue exists and a Saved Actress
     *   now claims the same scene), replaces them in-place preserving read state.
     * Returns true if a new unread OS alert should be dispatched.
     */
    private suspend fun insertOrUpgradeNotificationWithDeduplication(
        context: Context,
        repository: GoonyRepository,
        entity: NotificationEntity
    ): Pair<Boolean, NotificationEntity> = sceneDedupMutex.withLock {
        val canonicalId = canonicalSceneId(entity.sceneId)
        val normalizedEntity = if (canonicalId != entity.sceneId) entity.copy(sceneId = canonicalId) else entity
        val existingForScene = repository.getNotificationsBySceneId(canonicalId)
        val incomingPriority = sourcePriorityRank(normalizedEntity)

        if (existingForScene.isNotEmpty()) {
            val highestExistingPriority = existingForScene.maxOf { sourcePriorityRank(it) }
            if (highestExistingPriority >= incomingPriority) {
                val winner = existingForScene.maxByOrNull { sourcePriorityRank(it) }
                if (winner != null && winner.sourceImageUrl.isBlank() && normalizedEntity.sourceImageUrl.isNotBlank()) {
                    repository.updateNotificationSourceImageUrl(winner.id, normalizedEntity.sourceImageUrl)
                }
                return@withLock false to (winner ?: normalizedEntity)
            }

            // Upgrade lower-priority parent-studio/catalogue alert to Sub-Studio/Model/Actor alert in-place
            val preserveRead = existingForScene.all { it.isRead }
            val upgraded = normalizedEntity.copy(isRead = preserveRead)
            val loserIds = existingForScene.map { it.id }
            repository.deleteNotificationsByIds(loserIds)
            SceneNotificationHelper.cancelSystemNotifications(context, loserIds)
            repository.upsertNotification(upgraded)
            return@withLock (!preserveRead) to upgraded
        }

        val rowId = repository.insertNotification(normalizedEntity)
        (rowId != -1L) to normalizedEntity
    }

    internal suspend fun processFetchedScenesForSavedSource(
        context: Context,
        repository: GoonyRepository,
        settings: SettingsEntity,
        sourceKey: String,
        sourceType: String,
        sourceId: String,
        sourceName: String,
        sourceImageUrl: String,
        isJavStash: Boolean,
        fetchedScenes: List<StashScene>,
        actorPositionX: Float = 50f,
        actorPositionY: Float = 0f,
        actorZoom: Float = 1.0f,
        studioBgColorHex: String? = null,
        pendingAlertsOut: MutableList<PendingSystemNotification>? = null,
        todayDateKey: Int = SceneReleasePolicy.currentLocalDateKey(),
        savedStudios: List<StudioEntity> = emptyList()
    ): Int = sourceMutexFor(sourceKey).withLock {
        if (fetchedScenes.isEmpty()) return@withLock 0

        fun resolveSourceImageForScene(scene: StashScene): String {
            val sceneFallbackImageUrl = when {
                sourceType.equals("ACTOR", ignoreCase = true) -> {
                    val cleanTargetName = cleanPerformerName(sourceName)
                    (scene.allPerformers + scene.femalePerformers).firstOrNull { perf ->
                        perf.id == sourceId ||
                            perf.name.equals(sourceName, ignoreCase = true) ||
                            cleanPerformerName(perf.name).equals(cleanTargetName, ignoreCase = true)
                    }?.imageUrl.orEmpty()
                }
                sourceType.equals("STUDIO", ignoreCase = true) -> {
                    scene.studioLogo ?: StashDbApiService.getCachedStudioLogo(sourceName).orEmpty()
                }
                else -> {
                    scene.studioLogo.orEmpty()
                }
            }
            return sourceImageUrl.ifBlank { sceneFallbackImageUrl }
        }

        val cleanSourceKey = sourceName.trim().lowercase(Locale.US).replace(WHITESPACE_REGEX, "_")

        fun buildPendingEntity(
            scene: StashScene,
            releaseDateKey: Int,
            existingDiscoveredAt: Long? = null
        ): PendingUpcomingReleaseEntity {
            val sceneIdClean = canonicalSceneId(scene.id)
            val finalSourceImageUrl = resolveSourceImageForScene(scene)
            val nowMs = System.currentTimeMillis()
            return PendingUpcomingReleaseEntity(
                id = "${sourceType}_${cleanSourceKey}_$sceneIdClean",
                sourceKey = sourceKey,
                sourceType = sourceType,
                sourceId = sourceId,
                sourceName = sourceName,
                sourceImageUrl = finalSourceImageUrl,
                sceneId = sceneIdClean,
                sceneTitle = scene.title.ifBlank { scene.code ?: "New Scene" },
                sceneCode = scene.code,
                sceneCoverUrl = scene.coverUrl.orEmpty(),
                sceneDate = scene.date,
                releaseDateKey = releaseDateKey,
                studioId = scene.studioId,
                studioName = scene.studioName ?: if (sourceType == "STUDIO") sourceName else null,
                studioLogo = scene.studioLogo ?: if (sourceType == "STUDIO") finalSourceImageUrl.ifBlank { null } else null,
                durationSeconds = scene.durationSeconds,
                isJavStash = scene.isJavStash || isJavStash,
                actorPositionX = actorPositionX,
                actorPositionY = actorPositionY,
                actorZoom = actorZoom,
                studioBgColorHex = studioBgColorHex,
                discoveredAt = existingDiscoveredAt ?: nowMs,
                updatedAt = nowMs,
                sceneJson = com.example.data.local.entity.serializeStashSceneForNotification(scene.copy(id = sceneIdClean))
            )
        }

        val existingBaseline = repository.getBaselineByKey(sourceKey)
        if (existingBaseline == null || !existingBaseline.isBaselineInitialized) {
            val releasedIds = mutableListOf<String>()
            val upcomingToQueue = mutableListOf<PendingUpcomingReleaseEntity>()
            for (scene in fetchedScenes) {
                val sceneIdClean = canonicalSceneId(scene.id)
                if (sceneIdClean.isEmpty()) continue
                val isHiddenStashCompilation = settings.hideStashCompilations &&
                    StashDbApiService.isStashDbCompilationTitleScene(scene, settings.compilationExcludedKeywords)
                val releaseKey = SceneReleasePolicy.parseDateKey(scene.date)
                if (releaseKey != null && releaseKey > todayDateKey) {
                    if (!isHiddenStashCompilation) {
                        upcomingToQueue.add(buildPendingEntity(scene, releaseKey))
                    }
                } else {
                    releasedIds.add(sceneIdClean)
                }
            }
            if (upcomingToQueue.isNotEmpty()) {
                repository.upsertAllPendingUpcoming(upcomingToQueue)
            }
            repository.upsertBaseline(
                SavedCatalogBaselineEntity(
                    sourceKey = sourceKey,
                    sourceType = sourceType,
                    sourceName = sourceName,
                    knownSceneIds = releasedIds.distinct(),
                    isBaselineInitialized = true,
                    updatedAt = System.currentTimeMillis()
                )
            )
            return@withLock 0
        }

        val existingPendingBySceneId = repository.getPendingUpcomingBySourceKey(sourceKey)
            .associateBy { canonicalSceneId(it.sceneId) }

        val knownSet = existingBaseline.knownSceneIds
            .asSequence()
            .map { canonicalSceneId(it) }
            .filter { it.isNotEmpty() }
            .toHashSet()

        val newlyDiscovered = fetchedScenes
            .filter { canonicalSceneId(it.id) !in knownSet }
            .distinctBy { canonicalSceneId(it.id) }

        // Keep any existing queued upcoming scene updated if its metadata or release date changed,
        // and clean up any previously queued scene whose date moved into the past (< today).
        val pendingUpdates = mutableListOf<PendingUpcomingReleaseEntity>()
        val fetchedById = fetchedScenes.associateBy { canonicalSceneId(it.id) }
        for ((sceneIdClean, pendingItem) in existingPendingBySceneId) {
            val freshScene = fetchedById[sceneIdClean] ?: continue
            if (settings.hideStashCompilations && StashDbApiService.isStashDbCompilationTitleScene(freshScene, settings.compilationExcludedKeywords)) {
                repository.deletePendingUpcomingById(pendingItem.id)
                continue
            }
            val freshKey = SceneReleasePolicy.parseDateKey(freshScene.date)
            if (freshKey != null && freshKey > todayDateKey) {
                pendingUpdates.add(
                    buildPendingEntity(
                        scene = freshScene,
                        releaseDateKey = freshKey,
                        existingDiscoveredAt = pendingItem.discoveredAt
                    )
                )
            } else if (freshKey == null || freshKey < todayDateKey) {
                repository.deletePendingUpcomingById(pendingItem.id)
            }
        }

        // Strict Same-Day Release Gate:
        // - dateKey > todayDateKey  -> Queue as upcoming pre-release
        // - dateKey == todayDateKey -> Ready to notify today
        // - dateKey < todayDateKey or null -> Silently enroll in knownSceneIds (NEVER notify)
        val readyToNotify = mutableListOf<StashScene>()
        for (scene in newlyDiscovered) {
            val sceneIdClean = canonicalSceneId(scene.id)
            if (sceneIdClean.isEmpty()) continue
            if (settings.hideStashCompilations && StashDbApiService.isStashDbCompilationTitleScene(scene, settings.compilationExcludedKeywords)) {
                existingPendingBySceneId[sceneIdClean]?.let {
                    repository.deletePendingUpcomingById(it.id)
                }
                continue
            }
            val dateKey = SceneReleasePolicy.parseDateKey(scene.date)
            when {
                dateKey != null && dateKey > todayDateKey -> {
                    val existingPending = existingPendingBySceneId[sceneIdClean]
                    pendingUpdates.add(
                        buildPendingEntity(
                            scene = scene,
                            releaseDateKey = dateKey,
                            existingDiscoveredAt = existingPending?.discoveredAt
                        )
                    )
                }
                dateKey != null && dateKey == todayDateKey -> {
                    readyToNotify.add(scene.copy(id = sceneIdClean))
                }
                else -> {
                    // Historical, backfilled, or undated scene: silently skip alert
                    existingPendingBySceneId[sceneIdClean]?.let {
                        repository.deletePendingUpcomingById(it.id)
                    }
                }
            }
        }

        if (pendingUpdates.isNotEmpty()) {
            repository.upsertAllPendingUpcoming(pendingUpdates.distinctBy { it.id })
        }

        // Never enroll future pre-release scenes into knownSceneIds before their release day arrives
        val releasedOrUnknownFetchedIds = fetchedScenes
            .filterNot { SceneReleasePolicy.isUpcomingScene(it, todayDateKey) }
            .map { canonicalSceneId(it.id) }
        val updatedKnownIds = (releasedOrUnknownFetchedIds + existingBaseline.knownSceneIds.map { canonicalSceneId(it) })
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_KNOWN_SCENE_IDS)

        if (readyToNotify.isNotEmpty() || updatedKnownIds != existingBaseline.knownSceneIds) {
            repository.upsertBaseline(
                existingBaseline.copy(
                    knownSceneIds = updatedKnownIds,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }

        if (readyToNotify.isEmpty()) return@withLock 0

        var insertedCount = 0
        val hidePreview = settings.blurCovers || settings.betaTestPrivacy
        val redactLockScreen = shouldRedactLockScreen(settings)
        for (scene in readyToNotify.reversed()) {
            val sceneIdClean = canonicalSceneId(scene.id)
            val matchedSubStudio = if (sourceType.equals("STUDIO", ignoreCase = true) && savedStudios.isNotEmpty()) {
                findMatchingSavedSubStudio(
                    savedStudios = savedStudios,
                    sceneStudioId = scene.studioId,
                    sceneStudioName = scene.studioName,
                    isJavStash = scene.isJavStash || isJavStash,
                    currentSourceId = sourceId,
                    currentSourceName = sourceName
                )
            } else null

            val effectiveSourceId = if (matchedSubStudio != null) {
                resolveStudioSourceId(matchedSubStudio, scene.studioId)
            } else {
                sourceId
            }
            val effectiveSourceName = matchedSubStudio?.name ?: sourceName
            val effectiveCleanKey = effectiveSourceName.trim().lowercase(Locale.US).replace(WHITESPACE_REGEX, "_")
            val notificationId = if (sourceType.equals("ACTOR", ignoreCase = true) &&
                SexMexScraper.isSexMexActorId(effectiveSourceId)
            ) {
                buildSexMexActorNotificationId(effectiveSourceName, sceneIdClean)
            } else {
                "${sourceType}_${effectiveCleanKey}_$sceneIdClean"
            }
            val finalSourceImageUrl = if (matchedSubStudio != null) {
                resolveStudioLogoUrl(matchedSubStudio, scene.studioLogo)
            } else {
                resolveSourceImageForScene(scene)
            }
            val effectiveStudioBgColorHex = if (matchedSubStudio != null) {
                resolveStudioBgColorHex(matchedSubStudio, settings, studioBgColorHex)
            } else {
                studioBgColorHex
            }

            // Clean up any matching entry in pending_upcoming_releases now that it is released today
            existingPendingBySceneId[sceneIdClean]?.let { pendingItem ->
                repository.deletePendingUpcomingById(pendingItem.id)
            }

            val entity = NotificationEntity(
                id = notificationId,
                sceneId = sceneIdClean,
                sceneTitle = scene.title.ifBlank { scene.code ?: "New Scene" },
                sceneCode = scene.code,
                sceneCoverUrl = scene.coverUrl.orEmpty(),
                sceneDate = scene.date,
                studioId = scene.studioId,
                studioName = scene.studioName ?: if (sourceType == "STUDIO") effectiveSourceName else null,
                studioLogo = scene.studioLogo ?: if (sourceType == "STUDIO") finalSourceImageUrl.ifBlank { null } else null,
                durationSeconds = scene.durationSeconds,
                sourceType = sourceType,
                sourceId = effectiveSourceId,
                sourceName = effectiveSourceName,
                sourceImageUrl = finalSourceImageUrl,
                isJavStash = scene.isJavStash || isJavStash,
                isRead = false,
                createdAt = System.currentTimeMillis(),
                sceneJson = com.example.data.local.entity.serializeStashSceneForNotification(scene)
            )
            val (shouldAlert, finalEntity) = insertOrUpgradeNotificationWithDeduplication(
                context = context,
                repository = repository,
                entity = entity
            )
            if (shouldAlert) {
                insertedCount++
                val pending = PendingSystemNotification(
                    notification = finalEntity,
                    actorPositionX = actorPositionX,
                    actorPositionY = actorPositionY,
                    actorZoom = actorZoom,
                    studioBgColorHex = effectiveStudioBgColorHex
                )
                if (pendingAlertsOut != null) {
                    pendingAlertsOut.add(pending)
                } else {
                    SceneNotificationHelper.postNotificationBatch(
                        context = context,
                        items = listOf(pending),
                        hidePreviewImage = hidePreview,
                        redactLockScreen = redactLockScreen
                    )
                }
            }
        }
        if (insertedCount > 0 && pendingAlertsOut == null) {
            runCatching { repository.pruneOldNotifications(MAX_STORED_NOTIFICATIONS) }
        }
        insertedCount
    }

    internal suspend fun promoteDueUpcomingReleases(
        context: Context,
        repository: GoonyRepository,
        settings: SettingsEntity,
        todayDateKey: Int = SceneReleasePolicy.currentLocalDateKey(),
        sourceKeyFilter: String? = null,
        failedSourceKeys: Set<String> = emptySet(),
        pendingAlertsOut: MutableList<PendingSystemNotification>? = null
    ): Int {
        val dueItems = repository.getDueUpcomingReleases(todayDateKey).let { allDue ->
            if (sourceKeyFilter.isNullOrBlank()) allDue else allDue.filter { it.sourceKey == sourceKeyFilter }
        }
        if (dueItems.isEmpty()) return 0

        val allSavedActors = repository.allActors.first()
        val activeActorsByKey = buildMap<String, ActorEntity> {
            for (savedActor in allSavedActors) {
                put(actorBaselineKey(savedActor), savedActor)
                if (SexMexScraper.isSexMexActorId(savedActor.stashDbId)) {
                    put(legacySexMexActorBaselineKey(savedActor), savedActor)
                } else {
                    put(actorBaselineKey(savedActor.name), savedActor)
                }
            }
        }
        val allSavedStudios = repository.allStudios.first()
        val activeStudiosByKey = buildMap<String, StudioEntity> {
            for (savedStudio in allSavedStudios) {
                put(studioBaselineKey(savedStudio), savedStudio)
                if (!savedStudio.isJavStash) {
                    put(studioBaselineKey(savedStudio.name), savedStudio)
                }
            }
        }
        val isSexMexCatalogueEnabled = NotificationSyncMetadata.isSexMexNotificationEnabled(
            context = context,
            deletedCatalogIds = readDeletedCatalogIds(context)
        )

        // Sort Actor promotions first, then Direct/Sub-Studio promotions before Parent-Studio promotions
        val prioritizedDueItems = dueItems.sortedByDescending {
            sourcePriorityRank(it)
        }

        var promotedCount = 0
        val hidePreview = settings.blurCovers || settings.betaTestPrivacy
        val redactLockScreen = shouldRedactLockScreen(settings)
        val localBatch = mutableListOf<PendingSystemNotification>()

        for (item in prioritizedDueItems) {
            sourceMutexFor(item.sourceKey).withLock {
                // If this source failed network verification this cycle, do NOT blindly promote
                // (prevents false alerts for delayed or rescheduled pre-releases).
                if (item.sourceKey in failedSourceKeys) {
                    return@withLock
                }

                val isActorSource = item.sourceType.equals("ACTOR", ignoreCase = true)
                val isStudioSource = item.sourceType.equals("STUDIO", ignoreCase = true)
                val isSexMexCatalogueSource = item.sourceType.equals("CATALOGUE", ignoreCase = true) &&
                    item.sourceId.equals(SEXMEX_CATALOG_ID, ignoreCase = true)
                val latestActor = if (isActorSource) activeActorsByKey[item.sourceKey] else null
                val latestStudio = if (isStudioSource) activeStudiosByKey[item.sourceKey] else null
                val isSourceStillSaved = when {
                    isActorSource -> latestActor != null
                    isStudioSource -> latestStudio != null
                    isSexMexCatalogueSource -> isSexMexCatalogueEnabled
                    else -> false
                }
                if (!isSourceStillSaved) {
                    repository.deletePendingUpcomingById(item.id)
                    return@withLock
                }

                val studioMeta = extractSceneStudioMetadata(
                    studioId = item.studioId,
                    studioName = item.studioName,
                    studioLogo = item.studioLogo,
                    sceneJson = item.sceneJson
                )
                if (isStudioBlocked(studioMeta.studioId, studioMeta.studioName, settings) ||
                    isStudioBlocked(studioMeta.parentStudioId, studioMeta.parentStudioName, settings)
                ) {
                    repository.deletePendingUpcomingById(item.id)
                    return@withLock
                }

                if (settings.hideStashCompilations && StashDbApiService.isStashDbCompilationTitlePendingRelease(item, settings.compilationExcludedKeywords)) {
                    repository.deletePendingUpcomingById(item.id)
                    return@withLock
                }

                val canonicalId = canonicalSceneId(item.sceneId)

                // Mark scene as known in baseline now that its date is <= today
                val baseline = repository.getBaselineByKey(item.sourceKey)
                if (baseline != null) {
                    val updatedKnown = (listOf(canonicalId) + baseline.knownSceneIds.map { canonicalSceneId(it) })
                        .filter { it.isNotBlank() }
                        .distinct()
                        .take(MAX_KNOWN_SCENE_IDS)
                    if (updatedKnown != baseline.knownSceneIds) {
                        repository.upsertBaseline(
                            baseline.copy(
                                knownSceneIds = updatedKnown,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                    }
                }

                // Strict Same-Day Gate: if release date is strictly in the past (< todayDateKey),
                // prune quietly without firing a late/stale notification!
                if (item.releaseDateKey < todayDateKey) {
                    repository.deletePendingUpcomingById(item.id)
                    return@withLock
                }

                val matchedSubStudio = if (isStudioSource) {
                    val meta = extractSceneStudioMetadata(
                        studioId = item.studioId,
                        studioName = item.studioName,
                        studioLogo = item.studioLogo,
                        sceneJson = item.sceneJson
                    )
                    findMatchingSavedSubStudio(
                        savedStudios = allSavedStudios,
                        sceneStudioId = meta.studioId,
                        sceneStudioName = meta.studioName,
                        isJavStash = item.isJavStash,
                        currentSourceId = item.sourceId,
                        currentSourceName = item.sourceName
                    )
                } else null

                val effectiveStudio = matchedSubStudio ?: latestStudio
                val effectiveSourceId = if (matchedSubStudio != null) {
                    resolveStudioSourceId(matchedSubStudio, item.studioId)
                } else {
                    item.sourceId
                }
                val effectiveSourceName = matchedSubStudio?.name ?: item.sourceName
                val effectiveNotificationId = if (matchedSubStudio != null) {
                    val cleanSubKey = matchedSubStudio.name.trim().lowercase(Locale.US).replace(WHITESPACE_REGEX, "_")
                    "${item.sourceType}_${cleanSubKey}_$canonicalId"
                } else {
                    item.id
                }

                val latestSourceImageUrl = when {
                    isActorSource -> latestActor?.imageUrl?.trim()?.takeIf { it.isNotEmpty() } ?: item.sourceImageUrl
                    isStudioSource -> effectiveStudio?.logoUrl?.trim()?.takeIf { it.isNotEmpty() }
                        ?: effectiveStudio?.imageUrl?.trim()?.takeIf { it.isNotEmpty() }
                        ?: (if (matchedSubStudio != null) item.studioLogo?.trim()?.takeIf { it.isNotEmpty() } else null)
                        ?: StashDbApiService.getCachedStudioLogo(effectiveSourceName)?.trim()?.takeIf { it.isNotEmpty() }
                        ?: item.sourceImageUrl
                    isSexMexCatalogueSource -> item.sourceImageUrl.ifBlank { SexMexScraper.SEXMEX_LOGO_URL }
                    else -> item.sourceImageUrl
                }
                val latestStudioLogo = when {
                    isStudioSource -> latestSourceImageUrl.takeIf { it.isNotBlank() } ?: item.studioLogo
                    isSexMexCatalogueSource -> item.studioLogo?.takeIf { it.isNotBlank() } ?: SexMexScraper.SEXMEX_LOGO_URL
                    else -> item.studioLogo
                }
                val latestStudioBgColorHex = when {
                    isStudioSource -> effectiveStudio?.let { resolveStudioBgColorHex(it, settings, item.studioBgColorHex) }
                        ?: item.studioBgColorHex
                    isSexMexCatalogueSource -> item.studioBgColorHex ?: "#000000"
                    else -> item.studioBgColorHex
                }

                val notificationEntity = NotificationEntity(
                    id = effectiveNotificationId,
                    sceneId = canonicalId,
                    sceneTitle = item.sceneTitle,
                    sceneCode = item.sceneCode,
                    sceneCoverUrl = item.sceneCoverUrl,
                    sceneDate = item.sceneDate,
                    studioId = item.studioId,
                    studioName = item.studioName,
                    studioLogo = latestStudioLogo,
                    durationSeconds = item.durationSeconds,
                    sourceType = item.sourceType,
                    sourceId = effectiveSourceId,
                    sourceName = effectiveSourceName,
                    sourceImageUrl = latestSourceImageUrl,
                    isJavStash = item.isJavStash,
                    isRead = false,
                    createdAt = System.currentTimeMillis(),
                    sceneJson = item.sceneJson
                )

                repository.deletePendingUpcomingById(item.id)
                val (shouldAlert, finalEntity) = insertOrUpgradeNotificationWithDeduplication(
                    context = context,
                    repository = repository,
                    entity = notificationEntity
                )

                if (shouldAlert) {
                    promotedCount++
                    val pending = PendingSystemNotification(
                        notification = finalEntity,
                        actorPositionX = if (isActorSource) (latestActor?.imagePositionX ?: item.actorPositionX) else item.actorPositionX,
                        actorPositionY = if (isActorSource) (latestActor?.imagePositionY ?: item.actorPositionY) else item.actorPositionY,
                        actorZoom = if (isActorSource) (latestActor?.imageZoom ?: item.actorZoom) else item.actorZoom,
                        studioBgColorHex = latestStudioBgColorHex
                    )
                    if (pendingAlertsOut != null) {
                        pendingAlertsOut.add(pending)
                    } else {
                        localBatch.add(pending)
                    }
                }
            }
        }

        if (promotedCount > 0 && pendingAlertsOut == null) {
            runCatching { repository.pruneOldNotifications(MAX_STORED_NOTIFICATIONS) }
        }

        if (pendingAlertsOut == null && localBatch.isNotEmpty()) {
            SceneNotificationHelper.postNotificationBatch(
                context = context,
                items = localBatch,
                hidePreviewImage = hidePreview,
                redactLockScreen = redactLockScreen
            )
        }

        return promotedCount
    }
}
