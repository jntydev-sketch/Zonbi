package com.example.network

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.util.Log
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import com.example.AppMemoryGuard
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class ManhwaTranslationProvider(val id: String, val displayName: String) {
    GOOGLE("GOOGLE", "Google Translate"),
    AI("AI", "AI (Gemini)");

    companion object {
        fun fromId(raw: String?): ManhwaTranslationProvider {
            return if (raw.equals("AI", ignoreCase = true)) AI else GOOGLE
        }
    }
}

sealed interface ManhwaPageInput {
    val pageKey: String
    data class LocalFile(val file: File) : ManhwaPageInput {
        override val pageKey: String get() = file.absolutePath
    }
    data class RemoteUrl(val url: String) : ManhwaPageInput {
        override val pageKey: String get() = url
    }
}

data class ManhwaChapterTranslationSummary(
    val translatedPageFiles: Map<Int, File>,
    val scannedPageCount: Int,
    val translatedBubbleCount: Int,
    val failedPageCount: Int = 0,
    val usedGoogleFallbackForAi: Boolean = false,
    val needsCloudflareVerify: Boolean = false,
    val errorMessage: String? = null
)

/**
 * High-speed parallel Manhwa OCR + translation + clean inpainting pipeline.
 * Supports tiled high-res webtoon OCR, scroll-priority ordering, chapter phrase caching,
 * and unified Google Translate Online / Gemini AI execution.
 */
object ManhwaPageTranslator {
    private const val TAG = "ManhwaPageTranslator"
    private const val CACHE_DIR_NAME = "manhwa_translated_pages_v2"
    private const val MAX_WEBTOON_WIDTH = 1600
    private const val MAX_DECODE_PIXELS = 14_000_000L
    private const val OCR_TILE_HEIGHT = 1800
    private const val OCR_TILE_OVERLAP = 260
    private const val PAGE_WORKERS = 2
    private const val TRANSLATE_CONCURRENCY = 2

    private fun getChapterCacheDir(
        context: Context,
        chapterUrl: String,
        targetLang: String,
        provider: ManhwaTranslationProvider
    ): File {
        val cleanLang = targetLang.trim().lowercase(Locale.ROOT).ifBlank { "ar" }
        val keyHash = sha256("${chapterUrl.trim().trimEnd('/')}|$cleanLang|${provider.id}").take(24)
        return File(context.applicationContext.cacheDir, "$CACHE_DIR_NAME/$keyHash").apply {
            if (!exists()) mkdirs()
        }
    }

    private fun getCachedPageFile(
        chapterCacheDir: File,
        pageIndex: Int,
        pageKey: String
    ): File {
        val pageHash = sha256(pageKey).take(10)
        return File(chapterCacheDir, "page_${pageIndex}_$pageHash.jpg")
    }

    private fun getFallbackSessionPageFile(
        chapterCacheDir: File,
        pageIndex: Int,
        pageKey: String
    ): File {
        val pageHash = sha256(pageKey).take(10)
        return File(chapterCacheDir, "fallback_${pageIndex}_$pageHash.jpg")
    }

    private fun getDoneMarkerFile(chapterCacheDir: File): File =
        File(chapterCacheDir, ".chapter_scan_done")

    private fun isValidCachedJpeg(file: File): Boolean {
        if (!file.exists() || file.length() <= 512L) return false
        return runCatching {
            val header = ByteArray(2)
            FileInputStream(file).use { fis ->
                if (fis.read(header) < 2) return false
            }
            (header[0].toInt() and 0xFF) == 0xFF && (header[1].toInt() and 0xFF) == 0xD8
        }.getOrDefault(false)
    }

    fun getCachedChapterTranslations(
        context: Context,
        chapterUrl: String,
        pageKeys: List<String>,
        targetLang: String,
        provider: ManhwaTranslationProvider
    ): Map<Int, File> {
        val dir = getChapterCacheDir(context, chapterUrl, targetLang, provider)
        if (!dir.exists()) return emptyMap()
        val result = LinkedHashMap<Int, File>()
        pageKeys.forEachIndexed { idx, key ->
            val f = getCachedPageFile(dir, idx, key)
            if (isValidCachedJpeg(f)) {
                result[idx] = f
            }
        }
        return result
    }

    fun isChapterScanCached(
        context: Context,
        chapterUrl: String,
        targetLang: String,
        provider: ManhwaTranslationProvider
    ): Boolean {
        val dir = getChapterCacheDir(context, chapterUrl, targetLang, provider)
        return getDoneMarkerFile(dir).exists()
    }

    fun clearCachedChapterTranslations(
        context: Context,
        chapterUrl: String,
        targetLang: String,
        provider: ManhwaTranslationProvider
    ) {
        val dir = getChapterCacheDir(context, chapterUrl, targetLang, provider)
        if (dir.exists()) {
            runCatching { dir.deleteRecursively() }
        }
    }

    /**
     * Orders pages radiating outward from [priorityIndex] so the visible viewport page
     * translates immediately before off-screen pages.
     */
    internal fun buildPriorityPageOrder(totalPages: Int, priorityIndex: Int): List<Int> {
        if (totalPages <= 0) return emptyList()
        val anchor = priorityIndex.coerceIn(0, totalPages - 1)
        val order = ArrayList<Int>(totalPages)
        order.add(anchor)
        var offset = 1
        while (order.size < totalPages) {
            val forward = anchor + offset
            if (forward < totalPages) order.add(forward)
            val backward = anchor - offset
            if (backward >= 0) order.add(backward)
            offset++
        }
        return order
    }

    suspend fun translateChapterPages(
        context: Context,
        chapterUrl: String,
        pages: List<ManhwaPageInput>,
        targetLang: String,
        provider: ManhwaTranslationProvider,
        priorityPageIndex: Int = 0,
        onPageTranslated: (pageIndex: Int, outputFile: File) -> Unit,
        onProgress: (completedPages: Int, totalPages: Int) -> Unit
    ): ManhwaChapterTranslationSummary = withContext(Dispatchers.IO) {
        if (pages.isEmpty()) {
            return@withContext ManhwaChapterTranslationSummary(emptyMap(), 0, 0)
        }

        val cleanLang = targetLang.trim().lowercase(Locale.ROOT).ifBlank { "ar" }
        val apiKey = if (provider == ManhwaTranslationProvider.AI) {
            SubtitleTranslator.resolveApiKey(context).also { resolved ->
                if (resolved.isBlank()) {
                    throw ManhwaGeminiTranslator.MissingOrInvalidGeminiKeyException(
                        "Add a Gemini API key in Settings -> Integrations, or switch Manhwa Engine to Google Translate in Settings -> Captions."
                    )
                }
            }
        } else {
            ""
        }

        val cacheDir = getChapterCacheDir(context, chapterUrl, cleanLang, provider)
        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".tmp")) {
                runCatching { file.delete() }
            }
        }
        val latinRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val cjkRecognizerLock = Any()
        var koreanRecognizer: TextRecognizer? = null
        var japaneseRecognizer: TextRecognizer? = null
        var chineseRecognizer: TextRecognizer? = null

        fun getOrCreateKoreanRecognizer(): TextRecognizer = synchronized(cjkRecognizerLock) {
            koreanRecognizer ?: TextRecognition.getClient(
                KoreanTextRecognizerOptions.Builder().build()
            ).also { koreanRecognizer = it }
        }

        fun getOrCreateJapaneseRecognizer(): TextRecognizer = synchronized(cjkRecognizerLock) {
            japaneseRecognizer ?: TextRecognition.getClient(
                JapaneseTextRecognizerOptions.Builder().build()
            ).also { japaneseRecognizer = it }
        }

        fun getOrCreateChineseRecognizer(): TextRecognizer = synchronized(cjkRecognizerLock) {
            chineseRecognizer ?: TextRecognition.getClient(
                ChineseTextRecognizerOptions.Builder().build()
            ).also { chineseRecognizer = it }
        }

        val outFiles = Collections.synchronizedMap(LinkedHashMap<Int, File>())
        val phraseCache = ConcurrentHashMap<String, String>()
        val totalBubbles = AtomicInteger(0)
        val failedPages = AtomicInteger(0)
        val completedPages = AtomicInteger(0)
        val usedAiFallback = AtomicInteger(0)
        val needsCloudflareVerify = AtomicBoolean(false)
        val lastErrorRef = AtomicReference<String?>(null)

        val workerCount = if (AppMemoryGuard.isMemoryConstrained.value) 1 else PAGE_WORKERS
        val pageSemaphore = Semaphore(workerCount)
        val translateSemaphore = Semaphore(TRANSLATE_CONCURRENCY)
        val orderedIndices = buildPriorityPageOrder(pages.size, priorityPageIndex)
        val total = pages.size

        try {
            coroutineScope {
                orderedIndices.map { idx ->
                    async(Dispatchers.IO) {
                        val pageInput = pages[idx]
                        pageSemaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            val cachedFile = getCachedPageFile(cacheDir, idx, pageInput.pageKey)
                            if (isValidCachedJpeg(cachedFile)) {
                                outFiles[idx] = cachedFile
                                currentCoroutineContext().ensureActive()
                                onPageTranslated(idx, cachedFile)
                                onProgress(completedPages.incrementAndGet(), total)
                                return@async
                            }

                            val loadOutcome = loadPageBitmap(context, pageInput, chapterUrl)
                            val bitmap = loadOutcome.bitmap
                            if (bitmap == null) {
                                failedPages.incrementAndGet()
                                if (loadOutcome.needsCloudflareVerify) {
                                    needsCloudflareVerify.set(true)
                                }
                                if (!loadOutcome.errorMessage.isNullOrBlank()) {
                                    lastErrorRef.compareAndSet(null, loadOutcome.errorMessage)
                                }
                                currentCoroutineContext().ensureActive()
                                onProgress(completedPages.incrementAndGet(), total)
                                return@async
                            }

                            var renderedBitmap: Bitmap? = null
                            var pageUsedFallback = false
                            try {
                                currentCoroutineContext().ensureActive()
                                val latinBlocks = extractBlocksWithTiling(latinRecognizer, bitmap)
                                var regions = ManhwaBubbleRenderer.mergeAdjacentTextBlocks(latinBlocks, bitmap)

                                if (regions.isEmpty()) {
                                    val cjkProviders = listOf(
                                        ::getOrCreateKoreanRecognizer,
                                        ::getOrCreateJapaneseRecognizer,
                                        ::getOrCreateChineseRecognizer
                                    )
                                    for (getCjk in cjkProviders) {
                                        currentCoroutineContext().ensureActive()
                                        val cjkBlocks = extractBlocksWithTiling(getCjk(), bitmap)
                                        val cjkRegions = ManhwaBubbleRenderer.mergeAdjacentTextBlocks(cjkBlocks, bitmap)
                                        if (cjkRegions.isNotEmpty()) {
                                            regions = cjkRegions
                                            break
                                        }
                                    }
                                }

                                val detectedChars = regions.sumOf { it.text.length }
                                val shouldRunVision = provider == ManhwaTranslationProvider.AI &&
                                    apiKey.isNotBlank() &&
                                    (regions.isEmpty() || detectedChars < 14)

                                if (regions.isNotEmpty() && !shouldRunVision) {
                                    val batchResult = translateSemaphore.withPermit {
                                        translateBatchUnified(
                                            texts = regions.map { it.text },
                                            targetLang = cleanLang,
                                            provider = provider,
                                            apiKey = apiKey,
                                            phraseCache = phraseCache
                                        )
                                    }
                                    if (batchResult.usedFallback) {
                                        pageUsedFallback = true
                                        usedAiFallback.incrementAndGet()
                                    }
                                    if (batchResult.translatedCount > 0) {
                                        totalBubbles.addAndGet(regions.size)
                                        renderedBitmap = ManhwaBubbleRenderer.renderTranslatedPageBitmap(
                                            sourceBitmap = bitmap,
                                            regions = regions,
                                            translations = batchResult.translations,
                                            targetLang = cleanLang
                                        )
                                    } else if (batchResult.hadErrors) {
                                        failedPages.incrementAndGet()
                                        if (!batchResult.errorMessage.isNullOrBlank()) {
                                            lastErrorRef.compareAndSet(null, batchResult.errorMessage)
                                        }
                                    }
                                } else if (shouldRunVision) {
                                    val visionResult = translateSemaphore.withPermit {
                                        ManhwaGeminiTranslator.detectAndTranslateWithGeminiVisionTiledResult(
                                            bitmap = bitmap,
                                            targetLang = cleanLang,
                                            apiKey = apiKey
                                        )
                                    }
                                    if (visionResult.bubbles.isNotEmpty()) {
                                        regions = visionResult.bubbles.map { it.first }
                                        totalBubbles.addAndGet(regions.size)
                                        renderedBitmap = ManhwaBubbleRenderer.renderTranslatedPageBitmap(
                                            sourceBitmap = bitmap,
                                            regions = regions,
                                            translations = visionResult.bubbles.map { it.second },
                                            targetLang = cleanLang
                                        )
                                    } else if (regions.isNotEmpty()) {
                                        // Translate OCR regions via batch unified if Vision found no extra bubbles
                                        val batchResult = translateSemaphore.withPermit {
                                            translateBatchUnified(
                                                texts = regions.map { it.text },
                                                targetLang = cleanLang,
                                                provider = provider,
                                                apiKey = apiKey,
                                                phraseCache = phraseCache
                                            )
                                        }
                                        if (batchResult.usedFallback) {
                                            pageUsedFallback = true
                                            usedAiFallback.incrementAndGet()
                                        }
                                        if (batchResult.translatedCount > 0) {
                                            totalBubbles.addAndGet(regions.size)
                                            renderedBitmap = ManhwaBubbleRenderer.renderTranslatedPageBitmap(
                                                sourceBitmap = bitmap,
                                                regions = regions,
                                                translations = batchResult.translations,
                                                targetLang = cleanLang
                                            )
                                        } else if (batchResult.hadErrors) {
                                            failedPages.incrementAndGet()
                                            val err = batchResult.errorMessage ?: visionResult.errorMessage
                                            if (!err.isNullOrBlank()) {
                                                lastErrorRef.compareAndSet(null, err)
                                            }
                                        }
                                    } else if (visionResult.hadErrors) {
                                        failedPages.incrementAndGet()
                                        if (!visionResult.errorMessage.isNullOrBlank()) {
                                            lastErrorRef.compareAndSet(null, visionResult.errorMessage)
                                        }
                                    }
                                }

                                val outBmp = renderedBitmap
                                if (outBmp != null) {
                                    if (!bitmap.isRecycled && outBmp !== bitmap) {
                                        bitmap.recycle()
                                    }
                                    currentCoroutineContext().ensureActive()
                                    // Keep AI cache unpoisoned when a page fell back to Google Translate
                                    val destFile = if (provider == ManhwaTranslationProvider.AI && pageUsedFallback) {
                                        getFallbackSessionPageFile(cacheDir, idx, pageInput.pageKey)
                                    } else {
                                        cachedFile
                                    }
                                    val tempFile = File(cacheDir, "${destFile.name}.tmp")
                                    val compressedOk = tempFile.outputStream().use { fos ->
                                        outBmp.compress(Bitmap.CompressFormat.JPEG, 92, fos)
                                    }
                                    if (compressedOk && isValidCachedJpeg(tempFile)) {
                                        val checkBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                        BitmapFactory.decodeFile(tempFile.absolutePath, checkBounds)
                                        if (checkBounds.outWidth > 0 && checkBounds.outHeight > 0) {
                                            if (destFile.exists()) destFile.delete()
                                            if (!tempFile.renameTo(destFile)) {
                                                tempFile.copyTo(destFile, overwrite = true)
                                                tempFile.delete()
                                            }
                                            outFiles[idx] = destFile
                                            currentCoroutineContext().ensureActive()
                                            onPageTranslated(idx, destFile)
                                        } else {
                                            runCatching { tempFile.delete() }
                                        }
                                    } else {
                                        runCatching { tempFile.delete() }
                                    }
                                }
                            } finally {
                                if (renderedBitmap != null && !renderedBitmap.isRecycled) renderedBitmap.recycle()
                                if (!bitmap.isRecycled) bitmap.recycle()
                            }
                            currentCoroutineContext().ensureActive()
                            onProgress(completedPages.incrementAndGet(), total)
                        }
                    }
                }.awaitAll()
            }

            if (failedPages.get() == 0 &&
                totalBubbles.get() > 0 &&
                !(provider == ManhwaTranslationProvider.AI && usedAiFallback.get() > 0)
            ) {
                runCatching {
                    getDoneMarkerFile(cacheDir).writeText(System.currentTimeMillis().toString())
                }
            }

            val orderedOut = LinkedHashMap<Int, File>(outFiles.size)
            outFiles.entries.sortedBy { it.key }.forEach { (k, v) -> orderedOut[k] = v }

            ManhwaChapterTranslationSummary(
                translatedPageFiles = orderedOut,
                scannedPageCount = pages.size,
                translatedBubbleCount = totalBubbles.get(),
                failedPageCount = failedPages.get(),
                usedGoogleFallbackForAi = usedAiFallback.get() > 0,
                needsCloudflareVerify = needsCloudflareVerify.get(),
                errorMessage = lastErrorRef.get()
            )
        } finally {
            runCatching { latinRecognizer.close() }
            synchronized(cjkRecognizerLock) {
                koreanRecognizer?.let { rec -> runCatching { rec.close() } }
                japaneseRecognizer?.let { rec -> runCatching { rec.close() } }
                chineseRecognizer?.let { rec -> runCatching { rec.close() } }
            }
        }
    }

    /**
     * Scans tall webtoon strips in overlapping horizontal tiles so dialogue font sizes remain crisp
     * instead of getting squashed by single-bitmap downsampling.
     */
    private suspend fun extractBlocksWithTiling(
        recognizer: TextRecognizer,
        bitmap: Bitmap
    ): List<ManhwaBubbleRenderer.RawTextBlock> {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 32 || h < 32) return emptyList()

        if (h <= OCR_TILE_HEIGHT + 300) {
            val visionText = runCatching {
                recognizer.process(InputImage.fromBitmap(bitmap, 0)).awaitTask()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                Log.w(TAG, "ML Kit OCR failed on ${w}x${h}: ${err.message}")
            }.getOrNull() ?: return emptyList()
            return extractRawBlocksFromText(visionText, offsetY = 0)
        }

        val allBlocks = ArrayList<ManhwaBubbleRenderer.RawTextBlock>()
        val step = (OCR_TILE_HEIGHT - OCR_TILE_OVERLAP).coerceAtLeast(600)
        var y = 0
        while (y < h) {
            if (y > 0 && (h - y) <= OCR_TILE_OVERLAP) break
            val tileH = min(OCR_TILE_HEIGHT, h - y)
            if (tileH < 32) break
            val tile = Bitmap.createBitmap(bitmap, 0, y, w, tileH)
            try {
                val visionText = runCatching {
                    recognizer.process(InputImage.fromBitmap(tile, 0)).awaitTask()
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    Log.w(TAG, "ML Kit OCR tile failed at y=$y (${w}x${tileH}): ${err.message}")
                }.getOrNull()
                if (visionText != null) {
                    allBlocks.addAll(extractRawBlocksFromText(visionText, offsetY = y))
                }
            } finally {
                if (tile !== bitmap && !tile.isRecycled) tile.recycle()
            }
            if (y + tileH >= h) break
            y += step
        }
        return ManhwaBubbleRenderer.deduplicateTileBlocks(allBlocks)
    }

    /**
     * Extracts text blocks while splitting any ML Kit TextBlock that accidentally merges
     * horizontally disparate columns or unusually distant stacked speech bubbles.
     */
    private fun extractRawBlocksFromText(
        visionText: Text,
        offsetY: Int
    ): List<ManhwaBubbleRenderer.RawTextBlock> {
        val list = ArrayList<ManhwaBubbleRenderer.RawTextBlock>(visionText.textBlocks.size * 2)
        for (block in visionText.textBlocks) {
            val blockBox = block.boundingBox ?: continue
            val lines = block.lines.filter { it.boundingBox != null && it.text.isNotBlank() }
            if (lines.size <= 1) {
                val cleaned = block.text.replace(Regex("""\s+"""), " ").trim()
                if (cleaned.isNotEmpty()) {
                    list.add(
                        ManhwaBubbleRenderer.RawTextBlock(
                            left = blockBox.left,
                            top = blockBox.top + offsetY,
                            right = blockBox.right,
                            bottom = blockBox.bottom + offsetY,
                            text = cleaned,
                            avgLineHeight = blockBox.height().toFloat().coerceAtLeast(10f)
                        )
                    )
                }
                continue
            }

            // Sub-group lines inside an ML Kit block if vertical/horizontal breaks suggest separate bubbles
            val sortedLines = lines.sortedWith(compareBy<Text.Line> { it.boundingBox!!.top }.thenBy { it.boundingBox!!.left })
            var grpLeft = sortedLines[0].boundingBox!!.left
            var grpTop = sortedLines[0].boundingBox!!.top
            var grpRight = sortedLines[0].boundingBox!!.right
            var grpBottom = sortedLines[0].boundingBox!!.bottom
            val grpTexts = mutableListOf(sortedLines[0].text.trim())
            val grpHeights = mutableListOf(sortedLines[0].boundingBox!!.height().toFloat().coerceAtLeast(10f))

            for (i in 1 until sortedLines.size) {
                val line = sortedLines[i]
                val lb = line.boundingBox!!
                val lineH = lb.height().toFloat().coerceAtLeast(10f)
                val avgH = grpHeights.average().toFloat().coerceAtLeast(10f)
                val vGap = max(0, lb.top - grpBottom)
                val grpCenter = (grpLeft + grpRight) / 2f
                val lineCenter = (lb.left + lb.right) / 2f
                val maxW = max(grpRight - grpLeft, lb.width()).coerceAtLeast(1)
                val horizOverlap = max(0, min(grpRight, lb.right) - max(grpLeft, lb.left))
                val sameBubbleLine = vGap <= max(avgH * 1.65f, 24f) &&
                    (horizOverlap > 0 || abs(grpCenter - lineCenter) <= maxW * 0.45f)

                if (sameBubbleLine) {
                    grpLeft = min(grpLeft, lb.left)
                    grpTop = min(grpTop, lb.top)
                    grpRight = max(grpRight, lb.right)
                    grpBottom = max(grpBottom, lb.bottom)
                    grpTexts.add(line.text.trim())
                    grpHeights.add(lineH)
                } else {
                    val joined = grpTexts.joinToString(" ").replace(Regex("""\s+"""), " ").trim()
                    if (joined.isNotEmpty()) {
                        list.add(
                            ManhwaBubbleRenderer.RawTextBlock(
                                left = grpLeft,
                                top = grpTop + offsetY,
                                right = grpRight,
                                bottom = grpBottom + offsetY,
                                text = joined,
                                avgLineHeight = avgH
                            )
                        )
                    }
                    grpLeft = lb.left
                    grpTop = lb.top
                    grpRight = lb.right
                    grpBottom = lb.bottom
                    grpTexts.clear()
                    grpTexts.add(line.text.trim())
                    grpHeights.clear()
                    grpHeights.add(lineH)
                }
            }
            val tailJoined = grpTexts.joinToString(" ").replace(Regex("""\s+"""), " ").trim()
            if (tailJoined.isNotEmpty()) {
                list.add(
                    ManhwaBubbleRenderer.RawTextBlock(
                        left = grpLeft,
                        top = grpTop + offsetY,
                        right = grpRight,
                        bottom = grpBottom + offsetY,
                        text = tailJoined,
                        avgLineHeight = grpHeights.average().toFloat().coerceAtLeast(10f)
                    )
                )
            }
        }
        return list
    }

    private data class BitmapLoadOutcome(
        val bitmap: Bitmap?,
        val needsCloudflareVerify: Boolean = false,
        val errorMessage: String? = null
    )

    private fun resolveChapterReferer(chapterUrl: String): String {
        val uri = runCatching { URI(chapterUrl.trim()) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)
        val host = uri?.host
        return if (!scheme.isNullOrBlank() && !host.isNullOrBlank()) {
            "$scheme://$host/"
        } else {
            "${ManhwaReadScraper.BASE_URL}/"
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    private suspend fun loadPageBitmap(
        context: Context,
        input: ManhwaPageInput,
        chapterUrl: String
    ): BitmapLoadOutcome = withContext(Dispatchers.IO) {
        when (input) {
            is ManhwaPageInput.LocalFile -> {
                val bmp = decodeWebtoonBitmapFromFile(input.file)
                if (bmp != null) {
                    BitmapLoadOutcome(bmp)
                } else {
                    BitmapLoadOutcome(null, errorMessage = "Unable to decode local page image.")
                }
            }
            is ManhwaPageInput.RemoteUrl -> {
                runCatching {
                    context.imageLoader.diskCache?.openSnapshot(input.url)?.use { snapshot ->
                        decodeWebtoonBitmapFromFile(snapshot.data.toFile())
                    }
                }.getOrNull()?.let { return@withContext BitmapLoadOutcome(it) }

                val referer = resolveChapterReferer(chapterUrl)
                val req = Request.Builder()
                    .url(input.url)
                    .header("Accept", "image/avif,image/webp,image/apng,image/jpeg,image/png,image/*;q=0.8,*/*;q=0.5")
                    .header("Referer", referer)
                    .header("User-Agent", ManhwaReadScraper.effectiveUserAgent())
                    .build()

                try {
                    NetworkClient.okHttpClient.newCall(req).await().use { resp ->
                        if (resp.code == 403 || resp.code == 503) {
                            return@use BitmapLoadOutcome(
                                bitmap = null,
                                needsCloudflareVerify = true,
                                errorMessage = "Site blocked image access (HTTP ${resp.code}). Verify Site and retry."
                            )
                        }
                        if (!resp.isSuccessful) {
                            return@use BitmapLoadOutcome(
                                bitmap = null,
                                errorMessage = "Image load failed (HTTP ${resp.code})."
                            )
                        }
                        val ct = resp.header("Content-Type")?.lowercase(Locale.ROOT).orEmpty()
                        if (ct.contains("text/html") || ct.contains("application/xhtml")) {
                            val peekText = runCatching { resp.peekBody(2048).string() }.getOrDefault("")
                            val isCf = ManhwaReadScraper.isCloudflareChallengeHtml(peekText)
                            return@use BitmapLoadOutcome(
                                bitmap = null,
                                needsCloudflareVerify = isCf,
                                errorMessage = if (isCf) {
                                    "Cloudflare verification required to load chapter images."
                                } else {
                                    "Server returned HTML instead of a page image."
                                }
                            )
                        }
                        if (ct.isNotBlank() && !ct.startsWith("image/") && !ct.contains("octet-stream")) {
                            return@use BitmapLoadOutcome(
                                bitmap = null,
                                errorMessage = "Unsupported image format ($ct)."
                            )
                        }
                        val body = resp.body ?: return@use BitmapLoadOutcome(
                            bitmap = null,
                            errorMessage = "Empty image response."
                        )

                        val diskCache = context.imageLoader.diskCache
                        val editor = runCatching { diskCache?.openEditor(input.url) }.getOrNull()
                        if (editor != null) {
                            var committed = false
                            try {
                                val cacheFile = editor.data.toFile()
                                cacheFile.parentFile?.mkdirs()
                                body.byteStream().use { inputStream ->
                                    cacheFile.outputStream().use { output ->
                                        val buf = ByteArray(32 * 1024)
                                        while (true) {
                                            currentCoroutineContext().ensureActive()
                                            val n = inputStream.read(buf)
                                            if (n < 0) break
                                            if (n > 0) output.write(buf, 0, n)
                                        }
                                    }
                                }
                                val decoded = decodeWebtoonBitmapFromFile(cacheFile)
                                if (decoded != null) {
                                    editor.commit()
                                    committed = true
                                    return@use BitmapLoadOutcome(decoded)
                                } else {
                                    return@use BitmapLoadOutcome(
                                        bitmap = null,
                                        errorMessage = "Failed to decode page image."
                                    )
                                }
                            } finally {
                                if (!committed) runCatching { editor.abort() }
                            }
                        } else {
                            val tempFile = File.createTempFile("manhwa_tr_", ".img", context.cacheDir)
                            try {
                                body.byteStream().use { inputStream ->
                                    tempFile.outputStream().use { output ->
                                        val buf = ByteArray(32 * 1024)
                                        while (true) {
                                            currentCoroutineContext().ensureActive()
                                            val n = inputStream.read(buf)
                                            if (n < 0) break
                                            if (n > 0) output.write(buf, 0, n)
                                        }
                                    }
                                }
                                val decoded = decodeWebtoonBitmapFromFile(tempFile)
                                if (decoded != null) {
                                    BitmapLoadOutcome(decoded)
                                } else {
                                    BitmapLoadOutcome(null, errorMessage = "Failed to decode page image.")
                                }
                            } finally {
                                runCatching { tempFile.delete() }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Failed loading page bitmap ${input.url}: ${e.message}")
                    BitmapLoadOutcome(null, errorMessage = e.message ?: "Network error loading page image.")
                }
            }
        }
    }

    private fun decodeWebtoonBitmapFromFile(file: File): Bitmap? {
        if (!file.exists() || file.length() <= 64L) return null
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        if (boundsOpts.outWidth > 0 && boundsOpts.outHeight > 0) {
            var sample = computeWebtoonInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight)
            repeat(3) {
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                try {
                    val bmp = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
                    if (bmp != null) return bmp
                } catch (_: OutOfMemoryError) {
                    System.gc()
                }
                sample *= 2
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return runCatching {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val srcW = info.size.width
                    val srcH = info.size.height
                    if (srcW > 0 && srcH > 0) {
                        val sample = computeWebtoonInSampleSize(srcW, srcH)
                        if (sample > 1) {
                            decoder.setTargetSampleSize(sample)
                        }
                    }
                }
            }.getOrNull()
        }
        return null
    }

    private fun decodeWebtoonBitmapFromBytes(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        val sample = computeWebtoonInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }

    /**
     * Preserves crisp horizontal text detail on tall webtoon strips (`800 x 8000`) by sampling
     * based on width and total pixel budget instead of penalizing tall vertical height.
     */
    internal fun computeWebtoonInSampleSize(width: Int, height: Int): Int {
        var sample = 1
        var w = width
        var h = height
        while (w > MAX_WEBTOON_WIDTH || (w.toLong() * h.toLong()) > MAX_DECODE_PIXELS) {
            sample *= 2
            w /= 2
            h /= 2
        }
        return sample.coerceAtLeast(1)
    }

    private data class UnifiedTranslationResult(
        val translations: List<String>,
        val translatedCount: Int,
        val usedFallback: Boolean,
        val hadErrors: Boolean,
        val errorMessage: String? = null
    )

    private data class GoogleBatchOutcome(
        val translations: Map<Int, String>,
        val errorMessage: String? = null
    )

    private suspend fun translateBatchUnified(
        texts: List<String>,
        targetLang: String,
        provider: ManhwaTranslationProvider,
        apiKey: String,
        phraseCache: ConcurrentHashMap<String, String>
    ): UnifiedTranslationResult {
        if (texts.isEmpty()) return UnifiedTranslationResult(emptyList(), 0, false, false)

        val resolved = HashMap<Int, String>(texts.size)
        val pending = ArrayList<Pair<Int, String>>(texts.size)
        for (i in texts.indices) {
            val normalized = ManhwaBubbleRenderer.normalizeOcrTextForTranslation(texts[i])
            val cached = phraseCache[normalized.lowercase(Locale.ROOT)]
            if (!cached.isNullOrBlank()) {
                resolved[i] = cached
            } else {
                pending.add(i to normalized)
            }
        }

        var usedFallback = false
        var hadErrors = false
        var lastErrorMsg: String? = null

        if (pending.isNotEmpty()) {
            val engineMap: Map<Int, String> = when (provider) {
                ManhwaTranslationProvider.AI -> {
                    val geminiMap = ManhwaGeminiTranslator.translateBatchWithGemini(pending, targetLang, apiKey)
                    val missed = pending.filter { (id, _) -> geminiMap[id].isNullOrBlank() }
                    if (missed.isNotEmpty()) {
                        usedFallback = true
                        val fallbackOutcome = translateBatchWithGoogleResult(missed, targetLang)
                        lastErrorMsg = fallbackOutcome.errorMessage
                        geminiMap + fallbackOutcome.translations
                    } else {
                        geminiMap
                    }
                }
                ManhwaTranslationProvider.GOOGLE -> {
                    val googleOutcome = translateBatchWithGoogleResult(pending, targetLang)
                    lastErrorMsg = googleOutcome.errorMessage
                    googleOutcome.translations
                }
            }

            for ((id, normSrc) in pending) {
                val tr = engineMap[id]?.trim()
                if (!tr.isNullOrBlank()) {
                    resolved[id] = tr
                    phraseCache[normSrc.lowercase(Locale.ROOT)] = tr
                } else {
                    hadErrors = true
                }
            }
        }

        val finalTranslations = texts.indices.map { idx ->
            resolved[idx]?.takeIf { it.isNotBlank() } ?: texts[idx]
        }
        return UnifiedTranslationResult(
            translations = finalTranslations,
            translatedCount = resolved.size,
            usedFallback = usedFallback,
            hadErrors = hadErrors,
            errorMessage = if (hadErrors) lastErrorMsg else null
        )
    }

    private suspend fun translateBatchWithGoogleResult(
        batch: List<Pair<Int, String>>,
        targetLang: String
    ): GoogleBatchOutcome {
        val out = LinkedHashMap<Int, String>(batch.size)
        var lastErr: String? = null
        // Pack chunks by both count (<=10) and character budget (<=900) so GET/POST batches stay reliable
        val chunks = ArrayList<List<Pair<Int, String>>>()
        var current = ArrayList<Pair<Int, String>>()
        var charBudget = 0
        for (item in batch) {
            val len = item.second.length + 8
            if (current.isNotEmpty() && (current.size >= 10 || charBudget + len > 900)) {
                chunks.add(current)
                current = ArrayList()
                charBudget = 0
            }
            current.add(item)
            charBudget += len
        }
        if (current.isNotEmpty()) chunks.add(current)

        for (chunk in chunks) {
            if (chunk.size == 1) {
                val item = chunk[0]
                val singleRes = GoogleTranslateService.translateOnline(item.second, targetLang)
                val singleText = singleRes.getOrNull()?.trim()
                if (!singleText.isNullOrBlank()) {
                    out[item.first] = singleText
                } else {
                    lastErr = singleRes.exceptionOrNull()?.message ?: lastErr
                }
                continue
            }
            val combined = chunk.joinToString("\n") { (idx, txt) ->
                "[$idx] ${txt.replace("\n", " ").trim()}"
            }
            val batchRes = GoogleTranslateService.translateOnline(combined, targetLang)
            val batchResp = batchRes.getOrNull()
            if (!batchResp.isNullOrBlank()) {
                val parsed = parseIndexedLines(batchResp, chunk.map { it.first }.toSet())
                if (parsed.isNotEmpty()) {
                    out.putAll(parsed)
                } else {
                    // Fallback: if Google stripped all [id] markers yet preserved exact line count
                    val nonEmptyLines = batchResp.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    if (nonEmptyLines.size == chunk.size) {
                        chunk.forEachIndexed { lineIdx, (id, _) ->
                            out[id] = nonEmptyLines[lineIdx]
                        }
                    }
                }
            } else {
                lastErr = batchRes.exceptionOrNull()?.message ?: lastErr
            }
        }

        val missing = batch.filter { (idx, _) -> out[idx].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            val sem = Semaphore(2)
            coroutineScope {
                missing.map { (idx, txt) ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            val singleRes = GoogleTranslateService.translateOnline(txt, targetLang)
                            val single = singleRes.getOrNull()?.trim()
                            if (!single.isNullOrBlank()) {
                                synchronized(out) { out[idx] = single }
                            } else {
                                singleRes.exceptionOrNull()?.message?.let { msg ->
                                    if (lastErr == null) lastErr = msg
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        return GoogleBatchOutcome(out, lastErr)
    }

    /**
     * Parses `[0] text`, `[٠] text`, `0) text`, RTL-flipped `]0[ text`, or zero-space `[0]...[1]...`
     * responses cleanly, normalizing Arabic-Indic digits so merged Google Translate lines never drop bubbles.
     */
    internal fun parseIndexedLines(
        responseText: String,
        expectedIds: Set<Int>
    ): Map<Int, String> {
        val out = LinkedHashMap<Int, String>()
        val cleanedRaw = responseText
            .replace(Regex("""[\u202A-\u202E\u2066-\u2069\uFEFF]"""), "")
            .replace("**", "")
        val normalizedText = normalizeArabicIndicDigits(cleanedRaw)
            // Normalize RTL-flipped brackets sometimes emitted by translation endpoints
            .replace(Regex("""\]\s*(\d+)\s*\["""), "[$1]")
            .replace(Regex("""\)\s*(\d+)\s*\("""), "($1)")
            // Split inline multi-ID tags (including zero-space "[0]foo[1]bar") onto separate lines
            .replace(Regex("""(?<=[^\n\r\u200E\u200F])\s*(?=\[\s*\d+\s*\])"""), "\n")
            .replace(Regex("""(?<=[^\n\r\u200E\u200F])\s+(?=\(\s*\d+\s*\))"""), "\n")

        val bracketRegex = Regex("""^\s*[\u200E\u200F]*[\[\(]\s*(\d+)\s*[\]\)]\s*[:\-–]?\s*(.+)$""")
        val numberedRegex = Regex("""^\s*[\u200E\u200F]*(\d+)\s*[\.\):\-]\s*(.+)$""")

        var lastMatchedId: Int? = null
        for (rawLine in normalizedText.lines()) {
            val cleaned = rawLine.trim()
            if (cleaned.isEmpty()) continue

            val m1 = bracketRegex.find(cleaned)
            if (m1 != null) {
                val id = m1.groupValues[1].toIntOrNull()
                val text = m1.groupValues[2].trim()
                if (id != null && (expectedIds.isEmpty() || id in expectedIds) && text.isNotEmpty()) {
                    out[id] = text
                    lastMatchedId = id
                    continue
                }
            }

            val m2 = numberedRegex.find(cleaned)
            if (m2 != null) {
                val id = m2.groupValues[1].toIntOrNull()
                val text = m2.groupValues[2].trim()
                if (id != null && (expectedIds.isEmpty() || id in expectedIds) && text.isNotEmpty()) {
                    out[id] = text
                    lastMatchedId = id
                    continue
                }
            }

            if (lastMatchedId != null && expectedIds.size <= 1 && !cleaned.startsWith("```")) {
                out[lastMatchedId] = "${out[lastMatchedId]} $cleaned".replace(Regex("""\s+"""), " ").trim()
            }
        }
        return out
    }

    private fun normalizeArabicIndicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { exc ->
            if (cont.isActive) cont.resumeWithException(exc)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.cancel()
        }
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
