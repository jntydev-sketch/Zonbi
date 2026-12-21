package com.example.data.util

import com.example.data.local.entity.ActorEntity

/**
 * Single source of truth for matching saved [ActorEntity] records against online/card performers
 * and resolving normalized photo URLs, alignment bias, and zoom framing across the entire app.
 */
object ActorPhotoFraming {
    const val DEFAULT_POS_X: Float = 50f
    const val DEFAULT_POS_Y: Float = 0f
    const val DEFAULT_ZOOM: Float = 1.0f

    data class ActorFraming(
        val imageUrl: String,
        val posX: Float,
        val posY: Float,
        val zoom: Float,
        val biasX: Float,
        val biasY: Float
    )

    private val parenAliasRegex = Regex("\\s*\\([^)]*\\)")
    private val multiSpaceRegex = Regex("\\s+")

    fun cleanActorNameForLookup(raw: String): String {
        if (!raw.contains('(') && !raw.contains("  ")) {
            return raw.trim()
        }
        return raw
            .replace(parenAliasRegex, "")
            .replace(multiSpaceRegex, " ")
            .trim()
    }

    private fun normalizeIdKey(raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        if (clean.startsWith("sexmex:", ignoreCase = true) ||
            clean.startsWith("sexmex_actor:", ignoreCase = true) ||
            clean.startsWith("http://", ignoreCase = true) ||
            clean.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        return clean.lowercase()
    }

    private fun flippedTwoWordName(cleanLower: String): String? {
        val parts = cleanLower.split(' ').filter { it.isNotBlank() }
        if (parts.size != 2) return null
        return "${parts[1]} ${parts[0]}"
    }

    fun findMatchingSavedActor(
        actors: List<ActorEntity>,
        id: String? = null,
        name: String? = null
    ): ActorEntity? {
        if (actors.isEmpty()) return null
        return ActorLookupIndex(actors).find(id = id, name = name)
    }

    fun findMatchingNonSexMexActor(
        actors: List<ActorEntity>,
        id: String? = null,
        name: String? = null,
        isJavStash: Boolean? = null
    ): ActorEntity? {
        val standardActors = actors.filter { actor ->
            !com.example.network.SexMexScraper.isSexMexActorId(actor.stashDbId) &&
                (isJavStash == null || actor.isJavStash == isJavStash)
        }
        if (standardActors.isEmpty()) return null
        return ActorLookupIndex(standardActors).find(id = id, name = name)
    }

    fun findMatchingSexMexActor(
        actors: List<ActorEntity>,
        rawPerformerId: String? = null,
        name: String? = null
    ): ActorEntity? {
        val sexMexActors = actors.filter {
            com.example.network.SexMexScraper.isSexMexActorId(it.stashDbId)
        }
        if (sexMexActors.isEmpty()) return null
        val cleanRef = rawPerformerId?.trim()?.let { raw ->
            com.example.network.SexMexScraper.extractSexMexActorRef(raw) ?: raw
        }?.lowercase().orEmpty()
        if (cleanRef.isNotEmpty()) {
            sexMexActors.firstOrNull { actor ->
                val storedRef = com.example.network.SexMexScraper.extractSexMexActorRef(actor.stashDbId)?.lowercase()
                storedRef != null && storedRef == cleanRef
            }?.let { return it }
        }
        val cleanName = cleanActorNameForLookup(
            com.example.network.SexMexScraper.stripSexMexCatalogSuffix(name.orEmpty())
        ).lowercase()
        if (cleanName.isNotEmpty()) {
            sexMexActors.firstOrNull { actor ->
                val actorClean = cleanActorNameForLookup(
                    com.example.network.SexMexScraper.stripSexMexCatalogSuffix(actor.name)
                ).lowercase()
                actorClean == cleanName
            }?.let { return it }
        }
        return null
    }

    fun resolveFraming(
        savedActor: ActorEntity?,
        fallbackImageUrl: String? = null
    ): ActorFraming {
        val effectiveUrl = savedActor?.imageUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackImageUrl?.trim().orEmpty()
        val posX = savedActor?.imagePositionX?.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: DEFAULT_POS_X
        val posY = savedActor?.imagePositionY?.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: DEFAULT_POS_Y
        val zoom = savedActor?.imageZoom?.takeIf { it.isFinite() }?.coerceIn(1.0f, 3.0f) ?: DEFAULT_ZOOM
        val biasX = (posX - 50f) / 50f
        val biasY = (posY - 50f) / 50f
        return ActorFraming(
            imageUrl = effectiveUrl,
            posX = posX,
            posY = posY,
            zoom = zoom,
            biasX = biasX,
            biasY = biasY
        )
    }

    fun toLookupIdKey(raw: String?): String? = normalizeIdKey(raw)

    fun toFlippedTwoWordKey(cleanLower: String): String? = flippedTwoWordName(cleanLower)

    const val ACTOR_CROP_MAX_WIDTH: Int = 1920
    const val ACTOR_CROP_MAX_HEIGHT: Int = 1080

    data class ActorCropRect(
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
        val targetWidth: Int,
        val targetHeight: Int,
        val residualBiasX: Float,
        val residualBiasY: Float
    )

    fun framingCacheSignature(
        cleanUrl: String,
        posX: Float = DEFAULT_POS_X,
        posY: Float = DEFAULT_POS_Y,
        zoom: Float = DEFAULT_ZOOM
    ): String {
        val safeX = posX.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: DEFAULT_POS_X
        val safeY = posY.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: DEFAULT_POS_Y
        val safeZ = zoom.takeIf { it.isFinite() }?.coerceIn(1.0f, 3.0f) ?: DEFAULT_ZOOM
        val nx = kotlin.math.round(safeX * 10f).toInt()
        val ny = kotlin.math.round(safeY * 10f).toInt()
        val nz = kotlin.math.round(safeZ * 100f).toInt()
        return "$cleanUrl|$nx|$ny|$nz"
    }

    fun isSameFraming(a: ActorEntity?, b: ActorEntity?): Boolean {
        if (a == null || b == null) return false
        val urlA = a.imageUrl.trim()
        val urlB = b.imageUrl.trim()
        if (urlA.isEmpty() || urlA != urlB) return false
        return framingCacheSignature(urlA, a.imagePositionX, a.imagePositionY, a.imageZoom) ==
            framingCacheSignature(urlB, b.imagePositionX, b.imagePositionY, b.imageZoom)
    }

    /**
     * Maps the user's Adjust Photo selection ([posX], [posY], [zoom]) on an EXIF-oriented
     * [sourceWidth] x [sourceHeight] image into an exact crop matching [targetAspectRatio]
     * (width / height, default 1:1 for circular actor/profile cards) at native source resolution
     * with zero downscaling and zero upscaling.
     */
    fun computeCardCropRect(
        sourceWidth: Int,
        sourceHeight: Int,
        posX: Float,
        posY: Float,
        zoom: Float,
        targetAspectRatio: Float = 1.0f
    ): ActorCropRect {
        val w = sourceWidth.coerceAtLeast(1)
        val h = sourceHeight.coerceAtLeast(1)
        val ratio = targetAspectRatio.takeIf { it.isFinite() && it > 0f } ?: 1.0f
        val z = zoom.takeIf { it.isFinite() }?.coerceIn(1.0f, 3.0f) ?: DEFAULT_ZOOM
        val fracX = (posX.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: DEFAULT_POS_X) / 100f
        val fracY = (posY.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: DEFAULT_POS_Y) / 100f

        val srcRatio = w.toFloat() / h.toFloat()
        val baseW: Float
        val baseH: Float
        if (srcRatio >= ratio) {
            baseH = h.toFloat()
            baseW = (h.toFloat() * ratio).coerceAtMost(w.toFloat())
        } else {
            baseW = w.toFloat()
            baseH = (w.toFloat() / ratio).coerceAtMost(h.toFloat())
        }

        val cropW = kotlin.math.round((baseW / z).coerceIn(1f, w.toFloat())).toInt().coerceIn(1, w)
        val cropH = kotlin.math.round((baseH / z).coerceIn(1f, h.toFloat())).toInt().coerceIn(1, h)

        val maxLeft = kotlin.math.max(0, w - cropW)
        val maxTop = kotlin.math.max(0, h - cropH)
        val left = kotlin.math.round(maxLeft.toFloat() * fracX).toInt().coerceIn(0, maxLeft)
        val top = kotlin.math.round(maxTop.toFloat() * fracY).toInt().coerceIn(0, maxTop)

        return ActorCropRect(
            left = left,
            top = top,
            width = cropW,
            height = cropH,
            targetWidth = cropW,
            targetHeight = cropH,
            residualBiasX = 0f,
            residualBiasY = 0f
        )
    }

    /**
     * Maps the user's 1:1 Adjust Photo selection ([posX], [posY], [zoom]) on an EXIF-oriented
     * [sourceWidth] x [sourceHeight] image into an exact 1:1 square crop at native source
     * resolution with zero downscaling and zero upscaling.
     */
    fun computeFullHdCropRect(
        sourceWidth: Int,
        sourceHeight: Int,
        posX: Float,
        posY: Float,
        zoom: Float,
        @Suppress("UNUSED_PARAMETER") maxWidth: Int = ACTOR_CROP_MAX_WIDTH,
        @Suppress("UNUSED_PARAMETER") maxHeight: Int = ACTOR_CROP_MAX_HEIGHT
    ): ActorCropRect = computeCardCropRect(
        sourceWidth = sourceWidth,
        sourceHeight = sourceHeight,
        posX = posX,
        posY = posY,
        zoom = zoom,
        targetAspectRatio = 1.0f
    )

    /**
     * Resolves the effective display/search name for a StashDB / JAV StashDB performer using
     * saved [ActorEntity] overrides (matching by stashDbId/id first, then current name, then originalName).
     */
    fun effectivePerformerName(
        performer: com.example.network.StashPerformer,
        lookupIndex: ActorLookupIndex,
        isJavStash: Boolean? = null
    ): String {
        val rawName = performer.name.trim()
        val cleanName = cleanActorNameForLookup(rawName).ifBlank { rawName }
        if (lookupIndex.actors.isEmpty()) return rawName
        if (com.example.network.SexMexScraper.isSexMexActorId(performer.id)) return rawName
        val match = lookupIndex.find(id = performer.id, name = cleanName, isJavStash = isJavStash)
        return match?.name?.trim()?.takeIf { it.isNotEmpty() } ?: rawName
    }

    /**
     * Applies saved actor name overrides onto a [StashScene] so downstream extractors
     * (Torrent search, ViperGirls photoset lookup, downloads, and details UI) operate on
     * the user's edited performer names while preserving performer IDs and metadata.
     */
    fun applyActorNameOverrides(
        scene: com.example.network.StashScene,
        actors: List<ActorEntity>
    ): com.example.network.StashScene {
        val nonSexMex = actors.filter {
            !com.example.network.SexMexScraper.isSexMexActorId(it.stashDbId) &&
                it.isJavStash == scene.isJavStash
        }
        if (nonSexMex.isEmpty()) return scene
        val lookup = ActorLookupIndex(nonSexMex)
        return applyActorNameOverrides(scene, lookup)
    }

    fun applyActorNameOverrides(
        scene: com.example.network.StashScene,
        lookupIndex: ActorLookupIndex
    ): com.example.network.StashScene {
        if (lookupIndex.actors.isEmpty()) return scene
        var changed = false
        val updatedFemale = scene.femalePerformers.map { perf ->
            val overrideName = effectivePerformerName(perf, lookupIndex, isJavStash = scene.isJavStash)
            if (overrideName.isNotEmpty() && overrideName != perf.name) {
                changed = true
                perf.copy(name = overrideName)
            } else {
                perf
            }
        }
        val updatedAll = scene.allPerformers.map { perf ->
            val overrideName = effectivePerformerName(perf, lookupIndex, isJavStash = scene.isJavStash)
            if (overrideName.isNotEmpty() && overrideName != perf.name) {
                changed = true
                perf.copy(name = overrideName)
            } else {
                perf
            }
        }
        return if (changed) {
            scene.copy(
                femalePerformers = updatedFemale,
                allPerformers = updatedAll
            )
        } else {
            scene
        }
    }
}

class ActorLookupIndex(val actors: List<ActorEntity>) {
    private val byLocalId = HashMap<String, ActorEntity>(actors.size * 2)
    private val byStashId = HashMap<String, ActorEntity>(actors.size * 2)
    private val byExactName = HashMap<String, ActorEntity>(actors.size * 2)
    private val byCleanName = HashMap<String, ActorEntity>(actors.size * 2)
    private val byOriginalName = HashMap<String, ActorEntity>(actors.size)
    private val byCleanOriginalName = HashMap<String, ActorEntity>(actors.size)

    init {
        for (actor in actors) {
            ActorPhotoFraming.toLookupIdKey(actor.id)?.let { key ->
                byLocalId.putIfAbsent(key, actor)
            }
            ActorPhotoFraming.toLookupIdKey(actor.stashDbId)?.let { key ->
                byStashId.putIfAbsent(key, actor)
            }
            val exactLower = actor.name.trim().lowercase()
            if (exactLower.isNotEmpty()) {
                byExactName.putIfAbsent(exactLower, actor)
            }
            val cleanLower = ActorPhotoFraming.cleanActorNameForLookup(actor.name).lowercase()
            if (cleanLower.isNotEmpty()) {
                byCleanName.putIfAbsent(cleanLower, actor)
            }
            val origLower = actor.originalName?.trim()?.lowercase().orEmpty()
            if (origLower.isNotEmpty()) {
                byOriginalName.putIfAbsent(origLower, actor)
                val cleanOrigLower = ActorPhotoFraming.cleanActorNameForLookup(origLower).lowercase()
                if (cleanOrigLower.isNotEmpty()) {
                    byCleanOriginalName.putIfAbsent(cleanOrigLower, actor)
                }
            }
        }
    }

    fun find(id: String? = null, name: String? = null, isJavStash: Boolean? = null): ActorEntity? {
        if (actors.isEmpty()) return null

        fun accept(actor: ActorEntity?): ActorEntity? {
            if (actor == null) return null
            if (isJavStash != null && actor.isJavStash != isJavStash) return null
            return actor
        }

        val idKey = ActorPhotoFraming.toLookupIdKey(id)
        if (idKey != null) {
            accept(byLocalId[idKey])?.let { return it }
            accept(byStashId[idKey])?.let { return it }
        }

        val rawNameLower = name?.trim()?.lowercase().orEmpty()
        if (rawNameLower.isNotEmpty()) {
            accept(byExactName[rawNameLower])?.let { return it }
            val cleanLower = ActorPhotoFraming.cleanActorNameForLookup(rawNameLower).lowercase()
            if (cleanLower.isNotEmpty()) {
                accept(byCleanName[cleanLower])?.let { return it }
                accept(byExactName[cleanLower])?.let { return it }
                ActorPhotoFraming.toFlippedTwoWordKey(cleanLower)?.let { flipped ->
                    accept(byCleanName[flipped])?.let { return it }
                    accept(byExactName[flipped])?.let { return it }
                }
            }
            // Fallback: match against preserved originalName (before user renamed the actor)
            accept(byOriginalName[rawNameLower])?.let { return it }
            if (cleanLower.isNotEmpty()) {
                accept(byCleanOriginalName[cleanLower])?.let { return it }
                accept(byOriginalName[cleanLower])?.let { return it }
                ActorPhotoFraming.toFlippedTwoWordKey(cleanLower)?.let { flipped ->
                    accept(byCleanOriginalName[flipped])?.let { return it }
                    accept(byOriginalName[flipped])?.let { return it }
                }
            }
        }

        return null
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ActorLookupIndex) return false
        return actors == other.actors
    }

    override fun hashCode(): Int = actors.hashCode()
}
