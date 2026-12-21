package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.os.Build
import coil.Coil
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.example.data.util.ActorPhotoFraming
import com.example.network.NetworkClient
import com.example.network.SupabaseSyncService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

data class OptimizedProfileImage(
    val sourceUrl: String,
    val localFile: File,
    val width: Int,
    val height: Int,
    val compressedBytes: Long
)

/**
 * Memory-safe image downloader and local cache for Account Profile/Background and Saved Actor Photos:
 * - Enforces a strict 20 MB streaming download ceiling (no giant in-memory byte arrays)
 * - Zero lossy compression and zero downscaling for all cached images
 * - Saved Actor photos: crops strictly to the selected 1:1 Adjust Photo framing without any
 *   compression loss, deletes the temporary uncropped download & Coil cache immediately, and
 *   exposes an ephemeral remote preview request for re-adjusting later.
 */
object ProfileImageOptimizer {

    private const val MAX_DOWNLOAD_BYTES = 20L * 1024L * 1024L // 20 MB ceiling
    private const val LOSSLESS_PNG_QUALITY = 100
    private const val LOSSY_START_QUALITY = 92
    private const val LOSSY_MAX_QUALITY = 95
    private const val LOSSY_MIN_QUALITY = 80
    private const val LOSSY_EMERGENCY_MIN_QUALITY = 72
    private const val MAX_CACHED_FILES = 16
    private const val ACTOR_MAX_CACHED_FILES = 500
    private const val ACTOR_MAX_TOTAL_BYTES = 512L * 1024L * 1024L
    private const val CACHE_DIR_NAME = "profile_media"
    private const val ACTOR_CACHE_DIR_NAME = "actor_media"
    private const val ACTOR_CACHE_KEY_VERSION = "1to1_smart_v3|"
    private const val EPHEMERAL_PREVIEW_MEM_PREFIX = "ephemeral_actor_orig_"

    internal enum class SourceImageFormat {
        JPEG,
        PNG,
        WEBP_LOSSY,
        WEBP_LOSSLESS,
        HEIF_AVIF,
        GIF,
        UNKNOWN
    }

    private data class CachedActorEntry(
        val file: File,
        val residualBiasX: Float = 0f,
        val residualBiasY: Float = 0f
    )

    data class ResolvedActorImageDisplay(
        val request: ImageRequest,
        val isCroppedLocalCache: Boolean,
        val zoom: Float,
        val biasX: Float,
        val biasY: Float
    )

    private val actorCacheIndex = ConcurrentHashMap<String, CachedActorEntry>()
    private val actorInFlightKeys = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var isActorIndexWarmed = false
    private val _actorMediaVersion = MutableStateFlow(0)
    val actorMediaVersion: StateFlow<Int> = _actorMediaVersion.asStateFlow()

    private fun mediaDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, CACHE_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun actorMediaDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, ACTOR_CACHE_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    internal fun defaultRefererForImageUrl(rawUrl: String): String? {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return null
        val host = parsed.host.lowercase()
        return when {
            host == "sexmex.xxx" || host.endsWith(".sexmex.xxx") -> "https://sexmex.xxx/"
            host.endsWith(".phncdn.com") || host == "phncdn.com" -> "https://www.pornhub.com/"
            host.endsWith(".xhcdn.com") || host == "xhcdn.com" -> "https://xhamster.com/"
            host == "coomer.st" || host.endsWith(".coomer.st") -> "https://coomer.st/"
            host == "kemono.cr" || host.endsWith(".kemono.cr") -> "https://kemono.cr/"
            host.endsWith(".pixhost.to") || host == "pixhost.to" -> "https://pixhost.to/"
            host == "manhwaread.com" || host.endsWith(".manhwaread.com") -> "https://manhwaread.com/"
            host.endsWith(".onlyfans.com") || host == "onlyfans.com" -> "https://onlyfans.com/"
            host.endsWith(".imagebam.com") || host == "imagebam.com" -> "https://www.imagebam.com/"
            host.endsWith(".imgbox.com") || host == "imgbox.com" -> "https://imgbox.com/"
            else -> null
        }
    }

    private fun buildImageRequest(cleanUrl: String, referer: String?): Request {
        val builder = Request.Builder()
            .url(cleanUrl)
            .header("Accept", "image/*,*/*;q=0.8")
            .header("User-Agent", DEFAULT_USER_AGENT)
        if (!referer.isNullOrBlank()) {
            builder.header("Referer", referer)
        }
        return builder.get().build()
    }

    private fun executeImageRequestWithRefererFallback(cleanUrl: String): Response {
        val preferredReferer = defaultRefererForImageUrl(cleanUrl)
        val firstResponse = NetworkClient.okHttpClient.newCall(buildImageRequest(cleanUrl, preferredReferer)).execute()
        if (firstResponse.code != 401 && firstResponse.code != 403) {
            return firstResponse
        }
        val parsed = cleanUrl.toHttpUrlOrNull()
        val originReferer = parsed?.let { "${it.scheme}://${it.host}/" }
        val fallbackReferer = when {
            preferredReferer == null && !originReferer.isNullOrBlank() -> originReferer
            preferredReferer != null && !originReferer.isNullOrBlank() && originReferer != preferredReferer -> originReferer
            preferredReferer != null -> null
            else -> return firstResponse
        }
        firstResponse.close()
        return NetworkClient.okHttpClient.newCall(buildImageRequest(cleanUrl, fallbackReferer)).execute()
    }

    fun actorFramingKey(
        rawUrl: String,
        posX: Float = ActorPhotoFraming.DEFAULT_POS_X,
        posY: Float = ActorPhotoFraming.DEFAULT_POS_Y,
        zoom: Float = ActorPhotoFraming.DEFAULT_ZOOM
    ): String? {
        val cleanUrl = SupabaseSyncService.sanitizeAvatarUrl(rawUrl) ?: return null
        return sha256Short(
            ACTOR_CACHE_KEY_VERSION + ActorPhotoFraming.framingCacheSignature(
                cleanUrl = cleanUrl,
                posX = posX,
                posY = posY,
                zoom = zoom
            )
        )
    }

    private fun readResidualBiasMeta(dir: File, key: String): Pair<Float, Float> {
        val metaFile = File(dir, "act_${key}.meta")
        if (!metaFile.exists() || metaFile.length() == 0L) return 0f to 0f
        return runCatching {
            val parts = metaFile.readText(Charsets.UTF_8).trim().split(',')
            val bx = parts.getOrNull(0)?.toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f
            val by = parts.getOrNull(1)?.toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f
            bx to by
        }.getOrDefault(0f to 0f)
    }

    private fun writeResidualBiasMeta(dir: File, key: String, biasX: Float, biasY: Float) {
        val metaFile = File(dir, "act_${key}.meta")
        runCatching {
            metaFile.writeText(
                "${biasX.coerceIn(-1f, 1f)},${biasY.coerceIn(-1f, 1f)}",
                Charsets.UTF_8
            )
        }
    }

    fun warmActorIndexAsync(context: Context, forceReload: Boolean = false) {
        if (isActorIndexWarmed && !forceReload) return
        if (forceReload) {
            actorCacheIndex.clear()
        }
        runCatching {
            val dir = File(context.applicationContext.filesDir, ACTOR_CACHE_DIR_NAME)
            if (dir.exists()) {
                dir.listFiles { f -> f.isFile && f.name.startsWith("act_") && f.name.endsWith(".img") && f.length() > 0L }
                    ?.forEach { file ->
                        val key = file.name.removePrefix("act_").removeSuffix(".img")
                        if (key.isNotEmpty()) {
                            val (bx, by) = readResidualBiasMeta(dir, key)
                            actorCacheIndex[key] = CachedActorEntry(
                                file = file,
                                residualBiasX = bx,
                                residualBiasY = by
                            )
                        }
                    }
            }
            isActorIndexWarmed = true
        }
    }

    private fun getCachedActorEntry(
        context: Context,
        rawUrl: String,
        posX: Float = ActorPhotoFraming.DEFAULT_POS_X,
        posY: Float = ActorPhotoFraming.DEFAULT_POS_Y,
        zoom: Float = ActorPhotoFraming.DEFAULT_ZOOM
    ): CachedActorEntry? {
        val key = actorFramingKey(rawUrl, posX, posY, zoom) ?: return null
        actorCacheIndex[key]?.let { indexed ->
            if (indexed.file.exists() && indexed.file.length() > 0L) return indexed
            actorCacheIndex.remove(key)
        }
        if (isActorIndexWarmed) return null
        val dir = actorMediaDir(context)
        val file = File(dir, "act_${key}.img")
        return if (file.exists() && file.length() > 0L) {
            val (bx, by) = readResidualBiasMeta(dir, key)
            val entry = CachedActorEntry(file = file, residualBiasX = bx, residualBiasY = by)
            actorCacheIndex[key] = entry
            entry
        } else null
    }

    fun getCachedActorFile(
        context: Context,
        rawUrl: String,
        posX: Float = ActorPhotoFraming.DEFAULT_POS_X,
        posY: Float = ActorPhotoFraming.DEFAULT_POS_Y,
        zoom: Float = ActorPhotoFraming.DEFAULT_ZOOM
    ): File? = getCachedActorEntry(context, rawUrl, posX, posY, zoom)?.file

    fun hasCachedActorImage(
        context: Context,
        rawUrl: String,
        posX: Float = ActorPhotoFraming.DEFAULT_POS_X,
        posY: Float = ActorPhotoFraming.DEFAULT_POS_Y,
        zoom: Float = ActorPhotoFraming.DEFAULT_ZOOM
    ): Boolean = getCachedActorFile(context, rawUrl, posX, posY, zoom) != null

    fun resolveActorDisplay(
        context: Context,
        rawUrl: String,
        posX: Float = ActorPhotoFraming.DEFAULT_POS_X,
        posY: Float = ActorPhotoFraming.DEFAULT_POS_Y,
        zoom: Float = ActorPhotoFraming.DEFAULT_ZOOM,
        sizePx: Int = 256,
        crossfadeMs: Int = 0,
        memoryKeySuffix: String = "",
        useLocalCache: Boolean = true,
        placeholderMemoryCacheKey: String? = null
    ): ResolvedActorImageDisplay {
        val cleanUrl = rawUrl.trim()
        val cachedEntry = if (useLocalCache && cleanUrl.isNotEmpty()) {
            getCachedActorEntry(context, cleanUrl, posX, posY, zoom)
        } else null
        val model: Any = cachedEntry?.file ?: cleanUrl
        val request = ImageRequest.Builder(context)
            .data(model)
            .size(sizePx, sizePx)
            .scale(Scale.FILL)
            .precision(Precision.INEXACT)
            .allowHardware(true)
            .apply {
                if (model is File) {
                    // Local uncompressed 1:1 crop already lives in filesDir/actor_media — avoid duplicating in Coil disk cache
                    diskCachePolicy(CachePolicy.DISABLED)
                    memoryCacheKey("${model.absolutePath}_${model.length()}_$memoryKeySuffix")
                } else {
                    diskCachePolicy(CachePolicy.ENABLED)
                    diskCacheKey(cleanUrl)
                    memoryCacheKey(if (memoryKeySuffix.isNotEmpty()) "${cleanUrl}_$memoryKeySuffix" else cleanUrl)
                    defaultRefererForImageUrl(cleanUrl)?.let { addHeader("Referer", it) }
                }
                if (!placeholderMemoryCacheKey.isNullOrBlank()) {
                    placeholderMemoryCacheKey(MemoryCache.Key(placeholderMemoryCacheKey))
                }
                if (crossfadeMs > 0) crossfade(crossfadeMs) else crossfade(false)
            }
            .build()

        return if (cachedEntry != null) {
            ResolvedActorImageDisplay(
                request = request,
                isCroppedLocalCache = true,
                zoom = ActorPhotoFraming.DEFAULT_ZOOM,
                biasX = cachedEntry.residualBiasX,
                biasY = cachedEntry.residualBiasY
            )
        } else {
            val clampedX = posX.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: ActorPhotoFraming.DEFAULT_POS_X
            val clampedY = posY.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: ActorPhotoFraming.DEFAULT_POS_Y
            val clampedZoom = zoom.takeIf { it.isFinite() }?.coerceIn(1.0f, 3.0f) ?: ActorPhotoFraming.DEFAULT_ZOOM
            ResolvedActorImageDisplay(
                request = request,
                isCroppedLocalCache = false,
                zoom = clampedZoom,
                biasX = (clampedX - 50f) / 50f,
                biasY = (clampedY - 50f) / 50f
            )
        }
    }

    fun buildActorImageRequest(
        context: Context,
        rawUrl: String,
        sizePx: Int = 256,
        crossfadeMs: Int = 0,
        memoryKeySuffix: String = "",
        posX: Float = ActorPhotoFraming.DEFAULT_POS_X,
        posY: Float = ActorPhotoFraming.DEFAULT_POS_Y,
        zoom: Float = ActorPhotoFraming.DEFAULT_ZOOM
    ): ImageRequest = resolveActorDisplay(
        context = context,
        rawUrl = rawUrl,
        posX = posX,
        posY = posY,
        zoom = zoom,
        sizePx = sizePx,
        crossfadeMs = crossfadeMs,
        memoryKeySuffix = memoryKeySuffix
    ).request

    /**
     * Ephemeral preview request used ONLY inside Adjust Photo to fetch the uncropped original
     * image transiently into volatile memory without writing persistent uncropped files to disk.
     */
    fun buildActorOriginalPreviewRequest(
        context: Context,
        rawUrl: String,
        sizePx: Int = 1024
    ): ImageRequest {
        val trimmed = rawUrl.trim()
        val cleanUrl = SupabaseSyncService.sanitizeAvatarUrl(trimmed) ?: trimmed
        return ImageRequest.Builder(context)
            .data(cleanUrl)
            .size(sizePx, sizePx)
            .scale(Scale.FILL)
            .precision(Precision.INEXACT)
            .allowHardware(true)
            .diskCachePolicy(CachePolicy.DISABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .memoryCacheKey("$EPHEMERAL_PREVIEW_MEM_PREFIX$cleanUrl")
            .apply { defaultRefererForImageUrl(cleanUrl)?.let { addHeader("Referer", it) } }
            .crossfade(false)
            .build()
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun evictEphemeralActorPreviewCache(context: Context, rawUrls: Collection<String>) {
        if (rawUrls.isEmpty()) return
        runCatching {
            val loader = Coil.imageLoader(context.applicationContext)
            rawUrls.forEach { raw ->
                val trimmed = raw.trim()
                if (trimmed.isNotEmpty()) {
                    val clean = SupabaseSyncService.sanitizeAvatarUrl(trimmed) ?: trimmed
                    // Only evict the ephemeral full-res preview bitmap; keep Coil's shared cache until the new crop is saved.
                    loader.memoryCache?.remove(MemoryCache.Key("$EPHEMERAL_PREVIEW_MEM_PREFIX$clean"))
                }
            }
        }
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun evictCoilCacheForUrl(context: Context, rawUrl: String?) {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return
        runCatching {
            val loader = Coil.imageLoader(context.applicationContext)
            loader.diskCache?.remove(trimmed)
            loader.memoryCache?.apply {
                remove(MemoryCache.Key(trimmed))
                remove(MemoryCache.Key("${trimmed}_200"))
                remove(MemoryCache.Key("${trimmed}_256"))
                remove(MemoryCache.Key("$EPHEMERAL_PREVIEW_MEM_PREFIX$trimmed"))
            }
        }
    }

    fun deleteCachedActorImage(
        context: Context,
        rawUrl: String?,
        posX: Float = ActorPhotoFraming.DEFAULT_POS_X,
        posY: Float = ActorPhotoFraming.DEFAULT_POS_Y,
        zoom: Float = ActorPhotoFraming.DEFAULT_ZOOM,
        evictCoilCache: Boolean = true
    ) {
        val key = rawUrl?.let { actorFramingKey(it, posX, posY, zoom) }
        if (key != null) {
            val removed = actorCacheIndex.remove(key)
            runCatching {
                removed?.file?.delete()
                val dir = actorMediaDir(context)
                File(dir, "act_${key}.img").takeIf { it.exists() }?.delete()
                File(dir, "act_${key}.meta").takeIf { it.exists() }?.delete()
            }
        }
        if (evictCoilCache) {
            evictCoilCacheForUrl(context, rawUrl)
        }
        _actorMediaVersion.update { it + 1 }
    }

    fun pruneOrphanedActorCache(context: Context, activeFramingKeys: Set<String>) {
        val dir = actorMediaDir(context)
        var changed = false
        runCatching {
            val files = dir.listFiles { f -> f.isFile && f.name.startsWith("act_") } ?: return
            for (file in files) {
                val key = when {
                    file.name.endsWith(".img") -> file.name.removePrefix("act_").removeSuffix(".img")
                    file.name.endsWith(".meta") -> file.name.removePrefix("act_").removeSuffix(".meta")
                    else -> null
                } ?: continue
                if (key !in activeFramingKeys) {
                    actorCacheIndex.remove(key)
                    if (file.delete()) {
                        changed = true
                    }
                }
            }
        }
        if (changed) {
            _actorMediaVersion.update { it + 1 }
        }
    }

    fun getCachedFile(context: Context, rawUrl: String, isBackground: Boolean): File? {
        val cleanUrl = SupabaseSyncService.sanitizeAvatarUrl(rawUrl) ?: return null
        val prefix = if (isBackground) "bg_raw" else "pf_raw"
        val file = File(mediaDir(context), "${prefix}_${sha256Short(cleanUrl)}.img")
        return if (file.exists() && file.length() > 0L) file else null
    }

    /**
     * Returns the locally cached uncompressed File when available for instant Coil loading,
     * falling back safely to the sanitized remote URL.
     */
    fun resolveModel(context: Context, rawUrl: String, isBackground: Boolean): Any {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        return getCachedFile(context, trimmed, isBackground) ?: trimmed
    }

    suspend fun ensureActorImageCached(
        context: Context,
        rawUrl: String,
        posX: Float = ActorPhotoFraming.DEFAULT_POS_X,
        posY: Float = ActorPhotoFraming.DEFAULT_POS_Y,
        zoom: Float = ActorPhotoFraming.DEFAULT_ZOOM
    ): File? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (!isActorIndexWarmed) warmActorIndexAsync(appContext)
        val cleanUrl = SupabaseSyncService.sanitizeAvatarUrl(rawUrl) ?: return@withContext null
        getCachedActorFile(appContext, cleanUrl, posX, posY, zoom)?.let { return@withContext it }

        val key = actorFramingKey(cleanUrl, posX, posY, zoom) ?: return@withContext null
        if (!actorInFlightKeys.add(key)) {
            return@withContext getCachedActorFile(appContext, cleanUrl, posX, posY, zoom)
        }

        val dir = actorMediaDir(appContext)
        val targetFile = File(dir, "act_${key}.img")
        val tmpDownload = File(appContext.cacheDir, "act_dl_${System.nanoTime()}.tmp")
        val tmpOutput = File(dir, "act_${key}.tmp")

        try {
            var contentType = ""
            executeImageRequestWithRefererFallback(cleanUrl).use { response ->
                if (!response.isSuccessful) return@withContext null
                contentType = response.header("Content-Type").orEmpty().lowercase()
                if (contentType.isNotEmpty() &&
                    !contentType.startsWith("image/") &&
                    !contentType.contains("octet-stream")
                ) {
                    return@withContext null
                }
                val declaredLength = response.body?.contentLength() ?: -1L
                if (declaredLength > MAX_DOWNLOAD_BYTES) return@withContext null
                val bodyStream = response.body?.byteStream() ?: return@withContext null
                var totalRead = 0L
                FileOutputStream(tmpDownload).use { out ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = bodyStream.read(buffer)
                        if (read == -1) break
                        totalRead += read
                        if (totalRead > MAX_DOWNLOAD_BYTES) return@withContext null
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                }
            }

            if (contentType.contains("svg")) {
                moveTempIntoTarget(tmpDownload, targetFile)
                finalizeActorCacheEntry(appContext, dir, key, cleanUrl, targetFile, 0f, 0f)
                return@withContext targetFile
            }

            val cropResult = cropAndCompressActorFile(
                sourceFile = tmpDownload,
                outputFile = tmpOutput,
                posX = posX,
                posY = posY,
                zoom = zoom
            ) ?: return@withContext null

            moveTempIntoTarget(tmpOutput, targetFile)
            finalizeActorCacheEntry(
                appContext = appContext,
                dir = dir,
                key = key,
                cleanUrl = cleanUrl,
                targetFile = targetFile,
                residualBiasX = cropResult.residualBiasX,
                residualBiasY = cropResult.residualBiasY
            )
            return@withContext targetFile
        } catch (e: CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            return@withContext null
        } catch (_: Exception) {
            return@withContext null
        } finally {
            actorInFlightKeys.remove(key)
            // Always delete original downloaded temp file & any unfinished temp output
            runCatching { if (tmpDownload.exists()) tmpDownload.delete() }
            runCatching { if (tmpOutput.exists()) tmpOutput.delete() }
        }
    }

    /**
     * Crops [sourceFile] strictly to the selected card framing ([targetAspectRatio], default 1:1)
     * at full native resolution with zero downscaling and zero upscaling, preserving the source
     * format family so file size shrinks proportionally to the remaining cropped region without
     * sacrificing visual sharpness.
     *
     * When [sourceFile] is already an exact framing match with normal EXIF orientation and a
     * standard web format, its original bytes are preserved verbatim.
     */
    internal fun cropAndCompressActorFile(
        sourceFile: File,
        outputFile: File,
        posX: Float,
        posY: Float,
        zoom: Float,
        targetAspectRatio: Float = 1.0f
    ): ActorPhotoFraming.ActorCropRect? {
        val sourceBytes = sourceFile.length()
        if (sourceBytes <= 0L) return null

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.absolutePath, boundsOpts)
        val rawW = boundsOpts.outWidth
        val rawH = boundsOpts.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        val exifOrientation = readExifOrientation(sourceFile)
        val isSwapped = isExifDimensionsSwapped(exifOrientation)
        val effW = if (isSwapped) rawH else rawW
        val effH = if (isSwapped) rawW else rawH

        val cropRect = ActorPhotoFraming.computeCardCropRect(
            sourceWidth = effW,
            sourceHeight = effH,
            posX = posX,
            posY = posY,
            zoom = zoom,
            targetAspectRatio = targetAspectRatio
        )

        val format = detectSourceImageFormat(sourceFile, boundsOpts.outMimeType)
        val isHeifOrAvif = format == SourceImageFormat.HEIF_AVIF
        val safeZoom = zoom.takeIf { it.isFinite() }?.coerceIn(1.0f, 3.0f) ?: ActorPhotoFraming.DEFAULT_ZOOM
        val isExactFullFrame = cropRect.left == 0 &&
            cropRect.top == 0 &&
            cropRect.width == effW &&
            cropRect.height == effH
        val isVirtuallyUnchangedUnzoomed = safeZoom <= 1.005f &&
            kotlin.math.abs(effW - cropRect.width) <= 2 &&
            kotlin.math.abs(effH - cropRect.height) <= 2

        if ((isExactFullFrame || isVirtuallyUnchangedUnzoomed) &&
            isNormalExifOrientation(exifOrientation) &&
            !isHeifOrAvif
        ) {
            sourceFile.copyTo(outputFile, overwrite = true)
            return cropRect
        }

        val finalBitmap = decodeCroppedActorBitmap(
            file = sourceFile,
            rawW = rawW,
            rawH = rawH,
            exifOrientation = exifOrientation,
            cropRect = cropRect,
            isHeifOrAvif = isHeifOrAvif
        ) ?: return null

        try {
            val areaRatio = ((cropRect.width.toDouble() * cropRect.height.toDouble()) /
                (effW.toDouble() * effH.toDouble()).coerceAtLeast(1.0)).coerceIn(0.001, 1.0)
            val encodedBytes = encodeBitmapPreservingFormat(
                bitmap = finalBitmap,
                sourceFormat = format,
                sourceBytes = sourceBytes,
                areaRatio = areaRatio
            ) ?: return null
            FileOutputStream(outputFile).use { out ->
                out.write(encodedBytes)
                out.flush()
            }
            return cropRect
        } finally {
            if (!finalBitmap.isRecycled) finalBitmap.recycle()
        }
    }

    internal fun detectSourceImageFormat(file: File, reportedMimeType: String?): SourceImageFormat {
        val mime = reportedMimeType?.lowercase().orEmpty()
        val header = ByteArray(20)
        val read = runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrDefault(0)

        if (read >= 12 &&
            header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() && header[9] == 'E'.code.toByte() &&
            header[10] == 'B'.code.toByte() && header[11] == 'P'.code.toByte()
        ) {
            if (read >= 16) {
                val chunk = String(header, 12, 4, Charsets.US_ASCII)
                return when (chunk) {
                    "VP8L" -> SourceImageFormat.WEBP_LOSSLESS
                    "VP8 " -> SourceImageFormat.WEBP_LOSSY
                    else -> SourceImageFormat.WEBP_LOSSY
                }
            }
            return SourceImageFormat.WEBP_LOSSY
        }

        if (read >= 8 &&
            header[0] == 0x89.toByte() && header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() && header[3] == 0x47.toByte()
        ) {
            return SourceImageFormat.PNG
        }
        if (read >= 3 &&
            header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() && header[2] == 0xFF.toByte()
        ) {
            return SourceImageFormat.JPEG
        }
        if (read >= 6 &&
            header[0] == 'G'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == '8'.code.toByte()
        ) {
            return SourceImageFormat.GIF
        }
        if (read >= 12 &&
            header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
        ) {
            val brand = String(header, 8, 4, Charsets.US_ASCII).lowercase()
            if (brand.startsWith("hei") || brand.startsWith("avi") || brand.startsWith("mif") || brand.startsWith("msf")) {
                return SourceImageFormat.HEIF_AVIF
            }
        }

        return when {
            mime.contains("jpeg") || mime.contains("jpg") -> SourceImageFormat.JPEG
            mime.contains("png") -> SourceImageFormat.PNG
            mime.contains("webp") -> SourceImageFormat.WEBP_LOSSY
            mime.contains("heif") || mime.contains("heic") || mime.contains("avif") -> SourceImageFormat.HEIF_AVIF
            mime.contains("gif") -> SourceImageFormat.GIF
            else -> SourceImageFormat.UNKNOWN
        }
    }

    private fun compressBitmapToBytes(
        bitmap: Bitmap,
        format: Bitmap.CompressFormat,
        quality: Int
    ): ByteArray? {
        val baos = java.io.ByteArrayOutputStream()
        return if (bitmap.compress(format, quality, baos)) {
            baos.toByteArray()
        } else null
    }

    private fun encodeLosslessSmart(
        bitmap: Bitmap,
        preferWebpLossless: Boolean,
        sourceBytes: Long,
        areaRatio: Double
    ): ByteArray? {
        val proportionalTarget = (sourceBytes.toDouble() * areaRatio).toLong().coerceAtLeast(512L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val primaryFormat = if (preferWebpLossless) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.PNG
            val fallbackFormat = if (preferWebpLossless) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.WEBP_LOSSLESS
            val primary = compressBitmapToBytes(bitmap, primaryFormat, LOSSLESS_PNG_QUALITY)
            if (primary != null && primary.size <= sourceBytes && (areaRatio >= 0.90 || primary.size <= proportionalTarget)) {
                return primary
            }
            val fallback = compressBitmapToBytes(bitmap, fallbackFormat, LOSSLESS_PNG_QUALITY)
            return when {
                primary == null -> fallback
                fallback == null -> primary
                fallback.size < primary.size -> fallback
                else -> primary
            }
        }
        return compressBitmapToBytes(bitmap, Bitmap.CompressFormat.PNG, LOSSLESS_PNG_QUALITY)
    }

    @Suppress("DEPRECATION")
    private fun encodeLossySmart(
        bitmap: Bitmap,
        primaryFormat: Bitmap.CompressFormat,
        sourceBytes: Long,
        areaRatio: Double
    ): ByteArray? {
        val proportionalTarget = (sourceBytes.toDouble() * areaRatio).toLong().coerceAtLeast(512L)
        var bestBytes = compressBitmapToBytes(bitmap, primaryFormat, LOSSY_START_QUALITY) ?: return null

        // High-bitrate source: see if even sharper quality still fits proportionally.
        if (bestBytes.size <= proportionalTarget) {
            val higher = compressBitmapToBytes(bitmap, primaryFormat, LOSSY_MAX_QUALITY)
            if (higher != null && higher.size <= proportionalTarget) {
                return higher
            }
            return bestBytes
        }

        // Binary search [LOSSY_MIN_QUALITY .. LOSSY_START_QUALITY - 1] for highest sharp quality <= proportionalTarget
        var low = LOSSY_MIN_QUALITY
        var high = LOSSY_START_QUALITY - 1
        var bestUnderTarget: ByteArray? = null
        while (low <= high) {
            val mid = (low + high) / 2
            val candidate = compressBitmapToBytes(bitmap, primaryFormat, mid) ?: break
            if (candidate.size < bestBytes.size) {
                bestBytes = candidate
            }
            if (candidate.size <= proportionalTarget) {
                bestUnderTarget = candidate
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        if (bestUnderTarget != null) {
            return bestUnderTarget
        }

        // Avoid breaking face/hair sharpness on flat-background portraits if already strictly smaller than source.
        if (bestBytes.size <= sourceBytes) {
            return bestBytes
        }

        // Emergency gentle step-down only when still larger than the uncropped source file.
        for (q in intArrayOf(78, 75, LOSSY_EMERGENCY_MIN_QUALITY)) {
            val candidate = compressBitmapToBytes(bitmap, primaryFormat, q) ?: break
            if (candidate.size < bestBytes.size) {
                bestBytes = candidate
            }
            if (bestBytes.size <= sourceBytes) {
                return bestBytes
            }
        }

        // Final fallback for stubbornly tiny/heavily-compressed JPEGs on Android R+: try crisp WEBP_LOSSY if smaller.
        if (primaryFormat == Bitmap.CompressFormat.JPEG &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        ) {
            val webp = compressBitmapToBytes(bitmap, Bitmap.CompressFormat.WEBP_LOSSY, 84)
            if (webp != null && webp.size < bestBytes.size) {
                return webp
            }
        }
        return bestBytes
    }

    @Suppress("DEPRECATION")
    internal fun encodeBitmapPreservingFormat(
        bitmap: Bitmap,
        sourceFormat: SourceImageFormat,
        sourceBytes: Long,
        areaRatio: Double
    ): ByteArray? = when (sourceFormat) {
        SourceImageFormat.PNG -> encodeLosslessSmart(
            bitmap = bitmap,
            preferWebpLossless = false,
            sourceBytes = sourceBytes,
            areaRatio = areaRatio
        )
        SourceImageFormat.WEBP_LOSSLESS -> encodeLosslessSmart(
            bitmap = bitmap,
            preferWebpLossless = true,
            sourceBytes = sourceBytes,
            areaRatio = areaRatio
        )
        SourceImageFormat.GIF -> encodeLosslessSmart(
            bitmap = bitmap,
            preferWebpLossless = false,
            sourceBytes = sourceBytes,
            areaRatio = areaRatio
        )
        SourceImageFormat.WEBP_LOSSY -> {
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
            encodeLossySmart(
                bitmap = bitmap,
                primaryFormat = format,
                sourceBytes = sourceBytes,
                areaRatio = areaRatio
            )
        }
        SourceImageFormat.JPEG -> encodeLossySmart(
            bitmap = bitmap,
            primaryFormat = Bitmap.CompressFormat.JPEG,
            sourceBytes = sourceBytes,
            areaRatio = areaRatio
        )
        SourceImageFormat.HEIF_AVIF,
        SourceImageFormat.UNKNOWN -> {
            if (bitmap.hasAlpha()) {
                encodeLosslessSmart(
                    bitmap = bitmap,
                    preferWebpLossless = true,
                    sourceBytes = sourceBytes,
                    areaRatio = areaRatio
                )
            } else {
                encodeLossySmart(
                    bitmap = bitmap,
                    primaryFormat = Bitmap.CompressFormat.JPEG,
                    sourceBytes = sourceBytes,
                    areaRatio = areaRatio
                )
            }
        }
    }

    private fun finalizeActorCacheEntry(
        appContext: Context,
        dir: File,
        key: String,
        cleanUrl: String,
        targetFile: File,
        residualBiasX: Float,
        residualBiasY: Float
    ) {
        targetFile.setLastModified(System.currentTimeMillis())
        writeResidualBiasMeta(dir, key, residualBiasX, residualBiasY)
        actorCacheIndex[key] = CachedActorEntry(
            file = targetFile,
            residualBiasX = residualBiasX,
            residualBiasY = residualBiasY
        )
        // Delete any previously cached full uncropped copy held by Coil
        evictCoilCacheForUrl(appContext, cleanUrl)
        pruneActorCache(dir)
        _actorMediaVersion.update { it + 1 }
    }

    private fun moveTempIntoTarget(src: File, dst: File) {
        if (dst.exists()) dst.delete()
        if (!src.renameTo(dst)) {
            src.copyTo(dst, overwrite = true)
            src.delete()
        }
    }

    private fun readExifOrientation(file: File): Int = runCatching {
        ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun isNormalExifOrientation(exifOrientation: Int): Boolean =
        exifOrientation == ExifInterface.ORIENTATION_NORMAL ||
            exifOrientation == ExifInterface.ORIENTATION_UNDEFINED

    private fun isExifDimensionsSwapped(exifOrientation: Int): Boolean =
        exifOrientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            exifOrientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSVERSE

    private fun buildExifMatrix(exifOrientation: Int): Matrix = Matrix().apply {
        when (exifOrientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
        }
    }

    private fun mapOrientedRectToRaw(
        orientedLeft: Int,
        orientedTop: Int,
        orientedWidth: Int,
        orientedHeight: Int,
        rawW: Int,
        rawH: Int,
        exifOrientation: Int
    ): Rect {
        val l = orientedLeft
        val t = orientedTop
        val r = orientedLeft + orientedWidth
        val b = orientedTop + orientedHeight
        val rawRect = when (exifOrientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Rect(rawW - r, t, rawW - l, b)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> Rect(l, rawH - b, r, rawH - t)
            ExifInterface.ORIENTATION_ROTATE_180 -> Rect(rawW - r, rawH - b, rawW - l, rawH - t)
            ExifInterface.ORIENTATION_ROTATE_90 -> Rect(t, rawH - r, b, rawH - l)
            ExifInterface.ORIENTATION_ROTATE_270 -> Rect(rawW - b, l, rawW - t, r)
            ExifInterface.ORIENTATION_TRANSPOSE -> Rect(t, l, b, r)
            ExifInterface.ORIENTATION_TRANSVERSE -> Rect(rawW - b, rawH - r, rawW - t, rawH - l)
            else -> Rect(l, t, r, b)
        }
        return Rect(
            rawRect.left.coerceIn(0, max(0, rawW - 1)),
            rawRect.top.coerceIn(0, max(0, rawH - 1)),
            rawRect.right.coerceIn(1, rawW),
            rawRect.bottom.coerceIn(1, rawH)
        )
    }

    private fun decodeCroppedActorBitmap(
        file: File,
        rawW: Int,
        rawH: Int,
        exifOrientation: Int,
        cropRect: ActorPhotoFraming.ActorCropRect,
        isHeifOrAvif: Boolean
    ): Bitmap? {
        if (isHeifOrAvif && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val maxW = info.size.width.coerceAtLeast(1)
                    val maxH = info.size.height.coerceAtLeast(1)
                    val cl = cropRect.left.coerceIn(0, max(0, maxW - 1))
                    val ct = cropRect.top.coerceIn(0, max(0, maxH - 1))
                    val cr = (cl + cropRect.width).coerceIn(cl + 1, maxW)
                    val cb = (ct + cropRect.height).coerceIn(ct + 1, maxH)
                    decoder.crop = Rect(cl, ct, cr, cb)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            if (decoded != null) {
                return decoded
            }
        }

        // Fast native-resolution partial region decode (zero downsampling)
        val rawCropRect = mapOrientedRectToRaw(
            orientedLeft = cropRect.left,
            orientedTop = cropRect.top,
            orientedWidth = cropRect.width,
            orientedHeight = cropRect.height,
            rawW = rawW,
            rawH = rawH,
            exifOrientation = exifOrientation
        )
        if (rawCropRect.width() > 0 && rawCropRect.height() > 0) {
            val regionBitmap = runCatching {
                @Suppress("DEPRECATION")
                val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(file.absolutePath)
                } else {
                    BitmapRegionDecoder.newInstance(file.absolutePath, false)
                }
                decoder?.let { regionDecoder ->
                    try {
                        val opts = BitmapFactory.Options().apply {
                            inSampleSize = 1
                            inScaled = false
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                            inDither = false
                        }
                        regionDecoder.decodeRegion(rawCropRect, opts)
                    } finally {
                        regionDecoder.recycle()
                    }
                }
            }.getOrNull()
            if (regionBitmap != null) {
                if (regionBitmap.width == rawCropRect.width() && regionBitmap.height == rawCropRect.height()) {
                    return applyExifOrientation(regionBitmap, exifOrientation)
                } else {
                    regionBitmap.recycle()
                }
            }
        }

        // Fallback full-resolution decode + exact oriented crop (e.g., formats without region decoder support)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = 1
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inDither = false
        }
        val decodedFull = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
        val orientedFull = applyExifOrientation(decodedFull, exifOrientation)
        val subLeft = cropRect.left.coerceIn(0, max(0, orientedFull.width - 1))
        val subTop = cropRect.top.coerceIn(0, max(0, orientedFull.height - 1))
        val subW = cropRect.width.coerceIn(1, orientedFull.width - subLeft)
        val subH = cropRect.height.coerceIn(1, orientedFull.height - subTop)
        return if (subLeft == 0 && subTop == 0 && subW == orientedFull.width && subH == orientedFull.height) {
            orientedFull
        } else {
            Bitmap.createBitmap(orientedFull, subLeft, subTop, subW, subH).also {
                if (it !== orientedFull) orientedFull.recycle()
            }
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, exifOrientation: Int): Bitmap {
        val matrix = buildExifMatrix(exifOrientation)
        if (matrix.isIdentity) return bitmap
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)
        if (rotated !== bitmap) {
            bitmap.recycle()
        }
        return rotated
    }

    private fun pruneActorCache(dir: File) {
        runCatching {
            val files = dir.listFiles { f -> f.isFile && f.name.startsWith("act_") && f.name.endsWith(".img") } ?: return
            var totalBytes = files.sumOf { it.length() }
            if (files.size <= ACTOR_MAX_CACHED_FILES && totalBytes <= ACTOR_MAX_TOTAL_BYTES) return
            val sortedOldestFirst = files.sortedBy { it.lastModified() }
            var remainingCount = files.size
            for (file in sortedOldestFirst) {
                if (remainingCount <= ACTOR_MAX_CACHED_FILES && totalBytes <= ACTOR_MAX_TOTAL_BYTES) break
                val size = file.length()
                val key = file.name.removePrefix("act_").removeSuffix(".img")
                if (file.delete()) {
                    actorCacheIndex.remove(key)
                    File(dir, "act_${key}.meta").takeIf { it.exists() }?.delete()
                    totalBytes -= size
                    remainingCount--
                }
            }
        }
    }

    suspend fun validateAndOptimizeImage(
        context: Context,
        rawUrl: String,
        isBackground: Boolean
    ): Result<OptimizedProfileImage> = withContext(Dispatchers.IO) {
        val cleanUrl = SupabaseSyncService.sanitizeAvatarUrl(rawUrl)
            ?: return@withContext Result.failure(
                IllegalArgumentException("Please enter a valid direct web image link (local files and base64 are disabled).")
            )

        val appContext = context.applicationContext
        val dir = mediaDir(appContext)
        val prefix = if (isBackground) "bg_raw" else "pf_raw"
        val targetFile = File(dir, "${prefix}_${sha256Short(cleanUrl)}.img")

        // Fast path: already downloaded and cached losslessly locally
        if (targetFile.exists() && targetFile.length() > 0L) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(targetFile.absolutePath, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                targetFile.setLastModified(System.currentTimeMillis())
                return@withContext Result.success(
                    OptimizedProfileImage(
                        sourceUrl = cleanUrl,
                        localFile = targetFile,
                        width = bounds.outWidth,
                        height = bounds.outHeight,
                        compressedBytes = targetFile.length()
                    )
                )
            } else {
                targetFile.delete()
            }
        }

        val tmpDownload = File(appContext.cacheDir, "pm_dl_${System.nanoTime()}.tmp")
        val tmpOutput = File(dir, "${prefix}_${sha256Short(cleanUrl)}.tmp")

        try {
            var contentType = ""
            executeImageRequestWithRefererFallback(cleanUrl).use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Could not load image (HTTP ${response.code}). Check the link and try again.")
                    )
                }

                contentType = response.header("Content-Type").orEmpty().lowercase()
                if (contentType.isNotEmpty() &&
                    !contentType.startsWith("image/") &&
                    !contentType.contains("octet-stream")
                ) {
                    return@withContext Result.failure(
                        IllegalArgumentException("This link does not point to a direct image file.")
                    )
                }

                val declaredLength = response.body?.contentLength() ?: -1L
                if (declaredLength > MAX_DOWNLOAD_BYTES) {
                    return@withContext Result.failure(
                        IllegalArgumentException("Image is too large (max 20 MB). Please use a smaller image link.")
                    )
                }

                val bodyStream = response.body?.byteStream()
                    ?: return@withContext Result.failure(
                        IllegalStateException("Empty image response from server.")
                    )

                var totalRead = 0L
                FileOutputStream(tmpDownload).use { out ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = bodyStream.read(buffer)
                        if (read == -1) break
                        totalRead += read
                        if (totalRead > MAX_DOWNLOAD_BYTES) {
                            return@withContext Result.failure(
                                IllegalArgumentException("Image exceeds the 20 MB limit. Please use a smaller image link.")
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                }
            }

            if (contentType.contains("svg")) {
                moveTempIntoTarget(tmpDownload, targetFile)
                targetFile.setLastModified(System.currentTimeMillis())
                pruneCache(dir)
                return@withContext Result.success(
                    OptimizedProfileImage(
                        sourceUrl = cleanUrl,
                        localFile = targetFile,
                        width = 0,
                        height = 0,
                        compressedBytes = targetFile.length()
                    )
                )
            }

            // Read original dimensions without allocating pixels
            val boundsOpts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(tmpDownload.absolutePath, boundsOpts)
            val srcWidth = boundsOpts.outWidth
            val srcHeight = boundsOpts.outHeight
            if (srcWidth <= 0 || srcHeight <= 0) {
                return@withContext Result.failure(
                    IllegalArgumentException("Could not decode an image from this URL. Check the link and try again.")
                )
            }

            val exifOrientation = readExifOrientation(tmpDownload)
            val sourceFormat = detectSourceImageFormat(tmpDownload, boundsOpts.outMimeType)
            val isHeifOrAvif = sourceFormat == SourceImageFormat.HEIF_AVIF

            if (isNormalExifOrientation(exifOrientation) && !isHeifOrAvif) {
                // Keep exact original image bytes with zero re-encoding and zero compression
                moveTempIntoTarget(tmpDownload, targetFile)
                targetFile.setLastModified(System.currentTimeMillis())
                pruneCache(dir)
                return@withContext Result.success(
                    OptimizedProfileImage(
                        sourceUrl = cleanUrl,
                        localFile = targetFile,
                        width = srcWidth,
                        height = srcHeight,
                        compressedBytes = targetFile.length()
                    )
                )
            }

            // EXIF rotation/flip or HEIF/AVIF normalization at full native resolution without downscaling
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = 1
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inDither = false
            }
            val decoded = BitmapFactory.decodeFile(tmpDownload.absolutePath, decodeOpts)
                ?: return@withContext Result.failure(
                    IllegalStateException("Unsupported or corrupted image format.")
                )

            val finalBitmap = applyExifOrientation(decoded, exifOrientation)
            try {
                val encodedBytes = encodeBitmapPreservingFormat(
                    bitmap = finalBitmap,
                    sourceFormat = sourceFormat,
                    sourceBytes = tmpDownload.length().coerceAtLeast(1L),
                    areaRatio = 1.0
                ) ?: return@withContext Result.failure(
                    IllegalStateException("Failed to save image.")
                )
                FileOutputStream(tmpOutput).use { out ->
                    out.write(encodedBytes)
                    out.flush()
                }

                moveTempIntoTarget(tmpOutput, targetFile)
                targetFile.setLastModified(System.currentTimeMillis())

                val outW = finalBitmap.width
                val outH = finalBitmap.height
                pruneCache(dir)

                Result.success(
                    OptimizedProfileImage(
                        sourceUrl = cleanUrl,
                        localFile = targetFile,
                        width = outW,
                        height = outH,
                        compressedBytes = targetFile.length()
                    )
                )
            } finally {
                if (!finalBitmap.isRecycled) {
                    finalBitmap.recycle()
                }
            }
        } catch (e: OutOfMemoryError) {
            Result.failure(
                IllegalStateException("Image resolution is too large for device memory. Try a smaller image URL.")
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(
                IllegalStateException(e.message?.takeIf { it.isNotBlank() } ?: "Could not load image from this URL.")
            )
        } finally {
            runCatching { if (tmpDownload.exists()) tmpDownload.delete() }
            runCatching { if (tmpOutput.exists()) tmpOutput.delete() }
        }
    }

    /**
     * Silently caches a synced remote URL locally at full quality if not already cached.
     */
    suspend fun ensureCachedInBackground(
        context: Context,
        rawUrl: String,
        isBackground: Boolean
    ): File? {
        val clean = SupabaseSyncService.sanitizeAvatarUrl(rawUrl) ?: return null
        getCachedFile(context, clean, isBackground)?.let { return it }
        return validateAndOptimizeImage(context, clean, isBackground).getOrNull()?.localFile
    }

    private fun pruneCache(dir: File) {
        runCatching {
            val legacyFiles = dir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") }
            legacyFiles?.forEach { it.delete() }

            val files = dir.listFiles { f ->
                f.isFile && (f.name.endsWith(".img") || f.name.endsWith(".png"))
            } ?: return
            if (files.size <= MAX_CACHED_FILES) return
            files.sortedByDescending { it.lastModified() }
                .drop(MAX_CACHED_FILES)
                .forEach { it.delete() }
        }
    }
}
