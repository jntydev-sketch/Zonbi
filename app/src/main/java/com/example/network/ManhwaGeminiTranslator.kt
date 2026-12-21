package com.example.network

import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.math.max
import kotlin.math.min

/**
 * Gemini AI translation & tiled Vision fallback helper for Manhwa pages.
 * Handles structured JSON responses, 429/503 retries, and key validation errors.
 */
internal object ManhwaGeminiTranslator {
    private const val TAG = "ManhwaGeminiTranslator"
    private const val MAX_VISION_TILE_HEIGHT = 1600
    private const val VISION_TILE_OVERLAP = 180
    private const val MAX_VISION_DIM = 1280

    internal val GEMINI_MODELS = listOf(
        "gemini-2.5-flash",
        "gemini-2.5-flash-lite",
        "gemini-2.0-flash"
    )

    class MissingOrInvalidGeminiKeyException(message: String) : IllegalStateException(message)

    data class VisionTranslationResult(
        val bubbles: List<Pair<ManhwaBubbleRenderer.BubbleRegion, String>>,
        val hadErrors: Boolean = false,
        val errorMessage: String? = null,
        val blockedBySafety: Boolean = false
    )

    suspend fun translateBatchWithGemini(
        batch: List<Pair<Int, String>>,
        targetLang: String,
        apiKey: String
    ): Map<Int, String> {
        if (batch.isEmpty() || apiKey.isBlank()) return emptyMap()
        val langName = GoogleTranslateService.getLanguageShortName(targetLang)
        val expectedIds = batch.map { it.first }.toSet()

        val prompt = buildString {
            append("Translate every comic/manhwa speech bubble below into natural, idiomatic $langName dialogue.\n")
            append("Keep full conversational context across lines and match character tone concisely for speech bubbles.\n")
            append("Return ONLY a valid JSON array with exact integer IDs:\n")
            append("[{\"id\":0,\"translation\":\"...\"}]\n\n")
            for ((idx, txt) in batch) {
                append("[$idx] ${txt.replace("\n", " ").trim()}\n")
            }
        }

        for (modelName in GEMINI_MODELS) {
            for (attempt in 0..1) {
                try {
                    val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelName:generateContent"
                    val payload = JSONObject().apply {
                        put(
                            "systemInstruction",
                            JSONObject().put(
                                "parts",
                                JSONArray().put(
                                    JSONObject().put(
                                        "text",
                                        "You are an expert manhwa & webtoon localization translator. Output accurate, natural $langName dialogue in the requested JSON array schema without omitting any bubble ID."
                                    )
                                )
                            )
                        )
                        put(
                            "contents",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("role", "user")
                                    put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                                }
                            )
                        )
                        put("safetySettings", buildPermissiveSafetySettings())
                        put("generationConfig", buildGenerationConfig(modelName, maxTokens = 4096, jsonMode = true))
                    }

                    val bodyStr = executeGeminiCall(url, apiKey, payload)
                    val responseText = extractGeminiText(bodyStr)
                    val jsonParsed = parseJsonBatch(responseText, expectedIds)
                    if (jsonParsed.isNotEmpty()) return jsonParsed

                    val lineParsed = ManhwaPageTranslator.parseIndexedLines(responseText, expectedIds)
                    if (lineParsed.isNotEmpty()) return lineParsed
                } catch (e: MissingOrInvalidGeminiKeyException) {
                    throw e
                } catch (e: RetryableGeminiException) {
                    if (attempt == 0) {
                        delay(650L)
                        continue
                    }
                    Log.w(TAG, "Gemini rate/server error on $modelName: ${e.message}")
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Gemini batch failed on $modelName: ${e.message}")
                    break
                }
            }
        }
        return emptyMap()
    }

    suspend fun detectAndTranslateWithGeminiVisionTiled(
        bitmap: Bitmap,
        targetLang: String,
        apiKey: String
    ): List<Pair<ManhwaBubbleRenderer.BubbleRegion, String>> {
        return detectAndTranslateWithGeminiVisionTiledResult(bitmap, targetLang, apiKey).bubbles
    }

    /**
     * Runs Gemini Vision across overlapping vertical tiles so tall raw Korean/Japanese/Chinese
     * webtoon strips retain readable resolution for every panel, and surfaces real API/safety failures.
     */
    suspend fun detectAndTranslateWithGeminiVisionTiledResult(
        bitmap: Bitmap,
        targetLang: String,
        apiKey: String
    ): VisionTranslationResult {
        if (apiKey.isBlank()) {
            return VisionTranslationResult(emptyList(), hadErrors = true, errorMessage = "Missing Gemini API key.")
        }
        val h = bitmap.height
        val w = bitmap.width
        if (w < 16 || h < 16) {
            return VisionTranslationResult(emptyList())
        }
        val langName = GoogleTranslateService.getLanguageShortName(targetLang)

        if (h <= MAX_VISION_TILE_HEIGHT + 200) {
            return detectSingleTileVision(bitmap, offsetY = 0, fullW = w, fullH = h, langName = langName, apiKey = apiKey)
        }

        val collected = ArrayList<Pair<ManhwaBubbleRenderer.BubbleRegion, String>>()
        var anyTileSucceeded = false
        var anyTileBlocked = false
        var lastErrorMsg: String? = null

        var y = 0
        val step = (MAX_VISION_TILE_HEIGHT - VISION_TILE_OVERLAP).coerceAtLeast(600)
        while (y < h) {
            if (y > 0 && (h - y) <= VISION_TILE_OVERLAP) break
            val tileH = min(MAX_VISION_TILE_HEIGHT, h - y)
            if (tileH < 16) break
            val tile = Bitmap.createBitmap(bitmap, 0, y, w, tileH)
            try {
                val tileResult = detectSingleTileVision(
                    tile = tile,
                    offsetY = y,
                    fullW = w,
                    fullH = h,
                    langName = langName,
                    apiKey = apiKey
                )
                if (!tileResult.hadErrors) {
                    anyTileSucceeded = true
                } else {
                    if (tileResult.blockedBySafety) anyTileBlocked = true
                    if (!tileResult.errorMessage.isNullOrBlank()) lastErrorMsg = tileResult.errorMessage
                }
                for (pair in tileResult.bubbles) {
                    if (collected.none { existing -> boxesStronglyOverlap(existing.first, pair.first) }) {
                        collected.add(pair)
                    }
                }
            } finally {
                if (tile !== bitmap && !tile.isRecycled) tile.recycle()
            }
            if (y + tileH >= h) break
            y += step
        }
        return VisionTranslationResult(
            bubbles = collected,
            hadErrors = collected.isEmpty() && !anyTileSucceeded && lastErrorMsg != null,
            errorMessage = if (collected.isEmpty() && !anyTileSucceeded) lastErrorMsg else null,
            blockedBySafety = anyTileBlocked
        )
    }

    private suspend fun detectSingleTileVision(
        tile: Bitmap,
        offsetY: Int,
        fullW: Int,
        fullH: Int,
        langName: String,
        apiKey: String
    ): VisionTranslationResult {
        val scale = (MAX_VISION_DIM.toFloat() / max(tile.width, tile.height).coerceAtLeast(1)).coerceAtMost(1f)
        val scaled = if (scale < 0.99f) {
            Bitmap.createScaledBitmap(
                tile,
                (tile.width * scale).toInt().coerceAtLeast(1),
                (tile.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            tile
        }

        val base64Jpeg = try {
            ByteArrayOutputStream().use { baos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 82, baos)
                Base64.getEncoder().encodeToString(baos.toByteArray())
            }
        } finally {
            if (scaled !== tile && !scaled.isRecycled) scaled.recycle()
        }

        val prompt = """
            Detect every comic speech bubble, narration box, or dialogue text on this panel and translate it into natural $langName.
            Return ONLY a valid JSON array of objects:
            [{"box_2d":[ymin,xmin,ymax,xmax],"translation":"..."}]
            Use integer coordinates normalized 0..1000 tightly around the text inside each bubble. If none, return [].
        """.trimIndent()

        var lastErrorMsg: String? = null
        var sawSafetyBlock = false

        for (modelName in GEMINI_MODELS) {
            for (attempt in 0..1) {
                try {
                    val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelName:generateContent"
                    val parts = JSONArray()
                        .put(JSONObject().put("text", prompt))
                        .put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject()
                                    .put("mimeType", "image/jpeg")
                                    .put("data", base64Jpeg)
                            )
                        )
                    val payload = JSONObject().apply {
                        put(
                            "contents",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("role", "user")
                                    put("parts", parts)
                                }
                            )
                        )
                        put("safetySettings", buildPermissiveSafetySettings())
                        put("generationConfig", buildGenerationConfig(modelName, maxTokens = 4096, jsonMode = true))
                    }

                    val bodyStr = executeGeminiCall(url, apiKey, payload)
                    val root = JSONObject(bodyStr)
                    val promptBlock = root.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
                    val firstCand = root.optJSONArray("candidates")?.optJSONObject(0)
                    val finishReason = firstCand?.optString("finishReason").orEmpty()
                    if (promptBlock.isNotBlank() ||
                        finishReason.equals("SAFETY", ignoreCase = true) ||
                        finishReason.equals("IMAGE_SAFETY", ignoreCase = true) ||
                        finishReason.equals("PROHIBITED_CONTENT", ignoreCase = true)
                    ) {
                        sawSafetyBlock = true
                        lastErrorMsg = "AI safety filter blocked panel (${promptBlock.ifBlank { finishReason }})."
                        break
                    }

                    val text = extractGeminiText(bodyStr)
                    val arr = extractJsonArrayFromText(text)
                    if (arr == null) {
                        lastErrorMsg = "Gemini returned unparseable output ($modelName)."
                        break
                    }
                    if (arr.length() == 0) {
                        // Valid empty response: genuinely no speech bubbles on this panel
                        return VisionTranslationResult(emptyList(), hadErrors = false)
                    }
                    val results = ArrayList<Pair<ManhwaBubbleRenderer.BubbleRegion, String>>(arr.length())
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val box = obj.optJSONArray("box_2d") ?: obj.optJSONArray("box") ?: continue
                        val translation = obj.optString("translation", "").trim()
                        if (box.length() < 4 || translation.isBlank()) continue
                        val region = clampVisionRegion(
                            normYmin = box.optDouble(0, 0.0),
                            normXmin = box.optDouble(1, 0.0),
                            normYmax = box.optDouble(2, 0.0),
                            normXmax = box.optDouble(3, 0.0),
                            offsetY = offsetY,
                            tileWidth = tile.width,
                            tileHeight = tile.height,
                            fullWidth = fullW,
                            fullHeight = fullH,
                            translation = translation
                        ) ?: continue
                        results.add(region to translation)
                    }
                    return VisionTranslationResult(results, hadErrors = false)
                } catch (e: MissingOrInvalidGeminiKeyException) {
                    throw e
                } catch (e: RetryableGeminiException) {
                    lastErrorMsg = e.message
                    if (attempt == 0) {
                        delay(650L)
                        continue
                    }
                    Log.w(TAG, "Gemini Vision retryable failure on $modelName: ${e.message}")
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    lastErrorMsg = e.message
                    Log.w(TAG, "Gemini Vision tile failed on $modelName: ${e.message}")
                    break
                }
            }
        }
        return VisionTranslationResult(
            bubbles = emptyList(),
            hadErrors = true,
            errorMessage = lastErrorMsg ?: "Gemini Vision translation failed.",
            blockedBySafety = sawSafetyBlock
        )
    }

    private fun extractJsonArrayFromText(responseText: String): JSONArray? {
        val arrStart = responseText.indexOf('[')
        val arrEnd = responseText.lastIndexOf(']')
        val objStart = responseText.indexOf('{')
        val objEnd = responseText.lastIndexOf('}')

        if (objStart >= 0 && (arrStart < 0 || objStart < arrStart) && objEnd > objStart) {
            val wrapped = runCatching { JSONObject(responseText.substring(objStart, objEnd + 1)) }.getOrNull()
            if (wrapped != null) {
                val keys = wrapped.keys()
                while (keys.hasNext()) {
                    val arr = wrapped.optJSONArray(keys.next())
                    if (arr != null) return arr
                }
            }
        }
        if (arrStart >= 0 && arrEnd > arrStart) {
            return runCatching { JSONArray(responseText.substring(arrStart, arrEnd + 1)) }.getOrNull()
        }
        return null
    }

    internal fun parseJsonBatch(responseText: String, expectedIds: Set<Int>): Map<Int, String> {
        val arr = extractJsonArrayFromText(responseText) ?: return emptyMap()
        return runCatching {
            val out = LinkedHashMap<Int, String>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.opt("id")?.toString()?.trim()?.toIntOrNull() ?: -1
                val tr = obj.optString("translation", "").trim()
                if (id >= 0 && (expectedIds.isEmpty() || id in expectedIds) && tr.isNotEmpty()) {
                    out[id] = tr
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    internal fun clampVisionRegion(
        normYmin: Double,
        normXmin: Double,
        normYmax: Double,
        normXmax: Double,
        offsetY: Int,
        tileWidth: Int,
        tileHeight: Int,
        fullWidth: Int,
        fullHeight: Int,
        translation: String
    ): ManhwaBubbleRenderer.BubbleRegion? {
        if (tileWidth <= 0 || tileHeight <= 0 || fullWidth < 2 || fullHeight < 2) return null
        val maxMinY = (fullHeight - 8).coerceAtLeast(0)
        val maxMinX = (fullWidth - 8).coerceAtLeast(0)
        val rawYmin = offsetY + ((normYmin / 1000.0) * tileHeight).toInt().coerceIn(0, (tileHeight - 1).coerceAtLeast(0))
        val rawXmin = ((normXmin / 1000.0) * tileWidth).toInt().coerceIn(0, (fullWidth - 1).coerceAtLeast(0))
        val ymin = rawYmin.coerceIn(0, maxMinY)
        val xmin = rawXmin.coerceIn(0, maxMinX)
        val minYmax = (ymin + 8).coerceAtMost(fullHeight)
        val minXmax = (xmin + 8).coerceAtMost(fullWidth)
        val ymax = (offsetY + ((normYmax / 1000.0) * tileHeight).toInt()).coerceIn(minYmax, fullHeight)
        val xmax = ((normXmax / 1000.0) * tileWidth).toInt().coerceIn(minXmax, fullWidth)
        if (xmax <= xmin || ymax <= ymin) return null
        return ManhwaBubbleRenderer.BubbleRegion(
            left = xmin,
            top = ymin,
            right = xmax,
            bottom = ymax,
            text = translation,
            avgLineHeight = ((ymax - ymin) / 3f).coerceIn(14f, 40f)
        )
    }

    private suspend fun executeGeminiCall(url: String, apiKey: String, payload: JSONObject): String {
        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return NetworkClient.apiClient.newCall(req).await().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errMsg = runCatching {
                    JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
                }.getOrDefault("")
                if (resp.code == 401 ||
                    resp.code == 403 ||
                    (resp.code == 400 && (
                        errMsg.contains("API key", ignoreCase = true) ||
                            errMsg.contains("API_KEY_INVALID", ignoreCase = true)
                        ))
                ) {
                    val detail = errMsg.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                    throw MissingOrInvalidGeminiKeyException("Invalid or unauthorized Gemini API key$detail. Check Settings -> Integrations.")
                }
                if (resp.code == 429 || resp.code in 500..599) {
                    throw RetryableGeminiException("Gemini HTTP ${resp.code}: $errMsg")
                }
                throw IllegalStateException("Gemini HTTP ${resp.code}: $errMsg")
            }
            raw
        }
    }

    private fun extractGeminiText(bodyStr: String): String {
        val root = JSONObject(bodyStr)
        val candidates = root.optJSONArray("candidates") ?: return ""
        val first = candidates.optJSONObject(0) ?: return ""
        val parts = first.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        return buildString {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (part.optBoolean("thought", false)) continue
                append(part.optString("text", ""))
                append('\n')
            }
        }
    }

    private fun buildPermissiveSafetySettings(): JSONArray = JSONArray().apply {
        listOf(
            "HARM_CATEGORY_HARASSMENT",
            "HARM_CATEGORY_HATE_SPEECH",
            "HARM_CATEGORY_SEXUALLY_EXPLICIT",
            "HARM_CATEGORY_DANGEROUS_CONTENT"
        ).forEach { category ->
            put(
                JSONObject()
                    .put("category", category)
                    .put("threshold", "BLOCK_NONE")
            )
        }
    }

    private fun buildGenerationConfig(modelName: String, maxTokens: Int, jsonMode: Boolean): JSONObject =
        JSONObject().apply {
            put("temperature", 0.2)
            put("maxOutputTokens", maxTokens)
            if (jsonMode) {
                put("responseMimeType", "application/json")
            }
            if (modelName.startsWith("gemini-2.5")) {
                put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            }
        }

    private fun boxesStronglyOverlap(
        a: ManhwaBubbleRenderer.BubbleRegion,
        b: ManhwaBubbleRenderer.BubbleRegion
    ): Boolean {
        val ix1 = max(a.left, b.left)
        val iy1 = max(a.top, b.top)
        val ix2 = min(a.right, b.right)
        val iy2 = min(a.bottom, b.bottom)
        if (ix2 <= ix1 || iy2 <= iy1) return false
        val inter = (ix2 - ix1).toFloat() * (iy2 - iy1).toFloat()
        val minArea = min(a.width * a.height, b.width * b.height).coerceAtLeast(1).toFloat()
        return (inter / minArea) >= 0.4f
    }

    private class RetryableGeminiException(message: String) : IllegalStateException(message)
}
