package com.example.data.util

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * Single source of truth for StashDB title-based compilation/keyword exclusion.
 *
 * Handles normalization, validation, default keywords, cache signatures, and
 * ReDoS-safe, Unicode-aware title matching with a bounded compiled-pattern cache.
 */
object CompilationFilterPolicy {

    val DEFAULT_KEYWORDS: List<String> = listOf("Best Of", "Compilation")

    const val MIN_KEYWORD_LENGTH: Int = 2
    const val MAX_KEYWORD_LENGTH: Int = 60
    const val MAX_KEYWORDS: Int = 50
    private const val MAX_PATTERN_CACHE_SIZE: Int = 256
    private const val SIGNATURE_DELIMITER: String = "\u001F"

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val patternCache = ConcurrentHashMap<String, Pattern>()

    sealed interface AddKeywordResult {
        data class Added(val updated: List<String>, val addedKeyword: String) : AddKeywordResult
        data object Empty : AddKeywordResult
        data object TooShort : AddKeywordResult
        data object TooLong : AddKeywordResult
        data object Duplicate : AddKeywordResult
        data object LimitReached : AddKeywordResult
    }

    fun normalizeKeyword(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return WHITESPACE_REGEX.replace(trimmed, " ")
    }

    fun canonicalKey(raw: String): String = normalizeKeyword(raw).lowercase(Locale.ROOT)

    private fun isSpacelessScript(codePoint: Int): Boolean {
        return when (Character.UnicodeBlock.of(codePoint)) {
            Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS,
            Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A,
            Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B,
            Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS,
            Character.UnicodeBlock.HIRAGANA,
            Character.UnicodeBlock.KATAKANA,
            Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS,
            Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS,
            Character.UnicodeBlock.THAI,
            Character.UnicodeBlock.LAO,
            Character.UnicodeBlock.KHMER,
            Character.UnicodeBlock.MYANMAR -> true
            else -> false
        }
    }

    private fun containsSpacelessScript(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isSpacelessScript(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun needsWordBoundary(codePoint: Int): Boolean {
        return Character.isLetterOrDigit(codePoint) && !isSpacelessScript(codePoint)
    }

    private fun isValidNormalizedKeyword(normalized: String): Boolean {
        if (normalized.isEmpty() || normalized.length > MAX_KEYWORD_LENGTH) return false
        val cpCount = normalized.codePointCount(0, normalized.length)
        if (cpCount < MIN_KEYWORD_LENGTH && !containsSpacelessScript(normalized)) return false
        return true
    }

    /**
     * Normalizes, validates, deduplicates (case-insensitively, preserving first display casing),
     * and bounds a keyword list. An explicit empty list stays empty.
     */
    fun sanitizeKeywords(rawList: Collection<String>?): List<String> {
        if (rawList.isNullOrEmpty()) return emptyList()
        val seen = HashSet<String>(rawList.size)
        val result = ArrayList<String>(minOf(rawList.size, MAX_KEYWORDS))
        for (raw in rawList) {
            val normalized = normalizeKeyword(raw)
            if (!isValidNormalizedKeyword(normalized)) continue
            val key = normalized.lowercase(Locale.ROOT)
            if (seen.add(key)) {
                result.add(normalized)
                if (result.size >= MAX_KEYWORDS) break
            }
        }
        return result
    }

    fun isDefaultKeywords(keywords: List<String>): Boolean {
        val sanitized = sanitizeKeywords(keywords)
        if (sanitized.size != DEFAULT_KEYWORDS.size) return false
        for (i in sanitized.indices) {
            if (!sanitized[i].equals(DEFAULT_KEYWORDS[i], ignoreCase = true)) return false
        }
        return true
    }

    fun isEffectivelyEnabled(enabled: Boolean, keywords: List<String>): Boolean {
        return enabled && sanitizeKeywords(keywords).isNotEmpty()
    }

    fun addKeyword(existing: List<String>, rawInput: String): AddKeywordResult {
        val normalized = normalizeKeyword(rawInput)
        if (normalized.isEmpty()) return AddKeywordResult.Empty
        if (normalized.length > MAX_KEYWORD_LENGTH) return AddKeywordResult.TooLong
        val cpCount = normalized.codePointCount(0, normalized.length)
        if (cpCount < MIN_KEYWORD_LENGTH && !containsSpacelessScript(normalized)) {
            return AddKeywordResult.TooShort
        }
        val cleanExisting = sanitizeKeywords(existing)
        val key = normalized.lowercase(Locale.ROOT)
        if (cleanExisting.any { it.lowercase(Locale.ROOT) == key }) {
            return AddKeywordResult.Duplicate
        }
        if (cleanExisting.size >= MAX_KEYWORDS) {
            return AddKeywordResult.LimitReached
        }
        return AddKeywordResult.Added(
            updated = cleanExisting + normalized,
            addedKeyword = normalized
        )
    }

    fun removeKeyword(existing: List<String>, keywordToRemove: String): List<String> {
        val targetKey = canonicalKey(keywordToRemove)
        val cleanExisting = sanitizeKeywords(existing)
        if (targetKey.isEmpty()) return cleanExisting
        return cleanExisting.filterNot { it.lowercase(Locale.ROOT) == targetKey }
    }

    /**
     * Order- and case-insensitive cache signature representing the effective filter configuration.
     */
    fun buildSignature(enabled: Boolean, keywords: List<String>): String {
        if (!enabled) return "0"
        val keys = sanitizeKeywords(keywords)
            .map { it.lowercase(Locale.ROOT) }
            .sorted()
        if (keys.isEmpty()) return "0"
        return "1$SIGNATURE_DELIMITER${keys.joinToString(SIGNATURE_DELIMITER)}"
    }

    private fun compiledPatternFor(canonical: String): Pattern {
        patternCache[canonical]?.let { return it }
        val tokens = canonical.split(' ').filter { it.isNotEmpty() }
        val core = if (tokens.size == 1 && tokens[0] == "compilation") {
            "compilations?"
        } else {
            tokens.joinToString(separator = "[\\s_\\-]+") { Pattern.quote(it) }
        }
        val firstCp = canonical.codePointAt(0)
        val lastCp = canonical.codePointBefore(canonical.length)
        val prefix = if (needsWordBoundary(firstCp)) "(?<![\\p{L}\\p{N}])" else ""
        val suffix = if (needsWordBoundary(lastCp)) "(?![\\p{L}\\p{N}])" else ""
        val flags = Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
        val compiled = try {
            Pattern.compile("$prefix$core$suffix", flags)
        } catch (_: Exception) {
            Pattern.compile(Pattern.quote(canonical), flags)
        }
        if (patternCache.size >= MAX_PATTERN_CACHE_SIZE) {
            patternCache.clear()
        }
        patternCache.putIfAbsent(canonical, compiled)
        return patternCache[canonical] ?: compiled
    }

    fun matchesTitle(title: String?, keywords: List<String> = DEFAULT_KEYWORDS): Boolean {
        val cleanTitle = title?.trim().orEmpty()
        if (cleanTitle.isEmpty() || keywords.isEmpty()) return false
        for (rawKeyword in keywords) {
            val normalized = normalizeKeyword(rawKeyword)
            if (!isValidNormalizedKeyword(normalized)) continue
            val key = normalized.lowercase(Locale.ROOT)
            if (compiledPatternFor(key).matcher(cleanTitle).find()) {
                return true
            }
        }
        return false
    }
}
