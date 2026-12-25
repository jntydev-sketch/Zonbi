package com.example.network

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.webkit.CookieManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local-only Android Keystore (AES-256-GCM) encrypted storage for Instagram web session cookies.
 * Never synced to Supabase or any cloud backup.
 */
object InstagramSessionStore {
    private const val PREFS_NAME = "ig_encrypted_session_prefs"
    private const val KEY_PAYLOAD = "encrypted_session_v1"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "goony_ig_session_aes_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    private val _session = MutableStateFlow(InstagramSession())
    val session: StateFlow<InstagramSession> = _session.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    fun load(context: Context): InstagramSession {
        if (loadedFromDisk) return _session.value
        synchronized(this) {
            if (loadedFromDisk) return _session.value
            loadedFromDisk = true
            val appCtx = context.applicationContext
            val decrypted = runCatching {
                val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val encoded = prefs.getString(KEY_PAYLOAD, null)?.takeIf { it.isNotBlank() } ?: return@runCatching null
                decryptString(encoded)
            }.getOrNull()
            val parsed = decrypted?.let { decodeSession(it) } ?: InstagramSession()
            _session.value = parsed
            return parsed
        }
    }

    fun saveWebViewCookies(
        context: Context,
        rawCookieHeader: String?,
        userAgent: String?
    ): InstagramSession? {
        val cleanedCookies = rawCookieHeader?.trim().orEmpty()
        if (cleanedCookies.isBlank()) return null

        val cookieMap = parseCookieMap(cleanedCookies)
        val sessionId = cookieMap["sessionid"].orEmpty()
        val dsUserId = cookieMap["ds_user_id"].orEmpty()
        if (sessionId.isBlank() || dsUserId.isBlank()) return null

        val previous = load(context)
        val sanitizedUa = sanitizeWebViewUserAgent(userAgent)
            ?: previous.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }
        val sameUser = previous.dsUserId == dsUserId

        val updated = InstagramSession(
            sessionId = sessionId,
            csrfToken = cookieMap["csrftoken"].orEmpty().ifBlank { if (sameUser) previous.csrfToken else "" },
            dsUserId = dsUserId,
            mid = cookieMap["mid"].orEmpty().ifBlank { if (sameUser) previous.mid else "" },
            igDid = cookieMap["ig_did"].orEmpty().ifBlank { if (sameUser) previous.igDid else "" },
            rur = cookieMap["rur"].orEmpty().ifBlank { if (sameUser) previous.rur else "" },
            rawCookieHeader = cleanedCookies,
            userAgent = sanitizedUa,
            username = if (sameUser) previous.username else "",
            fullName = if (sameUser) previous.fullName else "",
            profilePicUrl = if (sameUser) previous.profilePicUrl else "",
            savedAtMs = System.currentTimeMillis()
        )
        persist(context, updated)
        return updated
    }

    /**
     * Parses either a full browser Cookie header (containing sessionid=...) or a bare sessionid
     * token copied from a logged-in desktop/mobile browser session to bypass WebView reCAPTCHA loops.
     */
    fun saveManualSession(
        context: Context,
        rawInput: String?,
        userAgent: String? = null
    ): InstagramSession? {
        val cleaned = rawInput
            ?.trim()
            ?.removePrefix("Cookie:")
            ?.removePrefix("cookie:")
            ?.trim()
            .orEmpty()
        if (cleaned.isBlank()) return null

        val cookieHeader = if (cleaned.contains("sessionid=")) {
            cleaned
        } else if (!cleaned.contains(';') && !cleaned.contains('=') && cleaned.length >= 16) {
            "sessionid=$cleaned"
        } else {
            return null
        }

        val map = parseCookieMap(cookieHeader).toMutableMap()
        val sessionId = map["sessionid"].orEmpty().trim()
        if (sessionId.isBlank()) return null

        val dsUserId = map["ds_user_id"].orEmpty().trim().ifBlank {
            extractUserIdFromSessionId(sessionId)
        }
        if (dsUserId.isBlank()) return null
        map["ds_user_id"] = dsUserId

        val normalizedHeader = map.entries.joinToString("; ") { (k, v) -> "$k=$v" }
        val previous = load(context)
        val sameUser = previous.dsUserId == dsUserId
        val resolvedUa = sanitizeWebViewUserAgent(userAgent)
            ?: previous.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }

        val updated = InstagramSession(
            sessionId = sessionId,
            csrfToken = map["csrftoken"].orEmpty().ifBlank { if (sameUser) previous.csrfToken else "" },
            dsUserId = dsUserId,
            mid = map["mid"].orEmpty().ifBlank { if (sameUser) previous.mid else "" },
            igDid = map["ig_did"].orEmpty().ifBlank { if (sameUser) previous.igDid else "" },
            rur = map["rur"].orEmpty().ifBlank { if (sameUser) previous.rur else "" },
            rawCookieHeader = normalizedHeader,
            userAgent = resolvedUa,
            username = if (sameUser) previous.username else "",
            fullName = if (sameUser) previous.fullName else "",
            profilePicUrl = if (sameUser) previous.profilePicUrl else "",
            savedAtMs = System.currentTimeMillis()
        )
        persist(context, updated)
        return updated
    }

    private fun extractUserIdFromSessionId(sessionId: String): String {
        val decoded = runCatching {
            java.net.URLDecoder.decode(sessionId, "UTF-8")
        }.getOrDefault(sessionId)
        val prefix = decoded.substringBefore(':').trim()
        return if (prefix.isNotEmpty() && prefix.all { it.isDigit() }) prefix else ""
    }

    fun updateAccountIdentity(
        context: Context,
        username: String,
        fullName: String,
        profilePicUrl: String
    ) {
        val current = load(context)
        if (!current.isLoggedIn) return
        val updated = current.copy(
            username = username.ifBlank { current.username },
            fullName = fullName.ifBlank { current.fullName },
            profilePicUrl = profilePicUrl.ifBlank { current.profilePicUrl }
        )
        persist(context, updated)
    }

    fun clearSession(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PAYLOAD)
                .apply()
        }
        runCatching {
            val cm = CookieManager.getInstance()
            val igCookies = cm.getCookie("https://www.instagram.com").orEmpty()
            parseCookieMap(igCookies).keys.forEach { cookieName ->
                cm.setCookie(
                    "https://www.instagram.com",
                    "$cookieName=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/; Domain=.instagram.com"
                )
                cm.setCookie(
                    "https://www.instagram.com",
                    "$cookieName=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
                )
            }
            cm.flush()
        }
        loadedFromDisk = true
        _session.value = InstagramSession()
    }

    fun sanitizeWebViewUserAgent(rawUa: String?): String? {
        val ua = rawUa?.trim().orEmpty()
        if (ua.isBlank()) return null
        return ua
            .replace("; wv", "")
            .replace(Regex("\\s+Version/\\d+(?:\\.\\d+)*"), "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
            .takeIf { it.isNotBlank() }
    }

    private fun persist(context: Context, session: InstagramSession) {
        val appCtx = context.applicationContext
        val encodedJson = encodeSession(session)
        runCatching {
            val encrypted = encryptString(encodedJson)
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PAYLOAD, encrypted)
                .apply()
        }
        loadedFromDisk = true
        _session.value = session
    }

    private fun parseCookieMap(rawHeader: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        rawHeader.split(';').forEach { part ->
            val idx = part.indexOf('=')
            if (idx > 0) {
                val k = part.substring(0, idx).trim()
                val v = part.substring(idx + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    result[k] = v
                }
            }
        }
        return result
    }

    private fun encodeSession(session: InstagramSession): String {
        return JSONObject().apply {
            put("sessionId", session.sessionId)
            put("csrfToken", session.csrfToken)
            put("dsUserId", session.dsUserId)
            put("mid", session.mid)
            put("igDid", session.igDid)
            put("rur", session.rur)
            put("rawCookieHeader", session.rawCookieHeader)
            put("userAgent", session.userAgent)
            put("username", session.username)
            put("fullName", session.fullName)
            put("profilePicUrl", session.profilePicUrl)
            put("savedAtMs", session.savedAtMs)
        }.toString()
    }

    private fun decodeSession(json: String): InstagramSession? {
        return runCatching {
            val obj = JSONObject(json)
            InstagramSession(
                sessionId = obj.optString("sessionId"),
                csrfToken = obj.optString("csrfToken"),
                dsUserId = obj.optString("dsUserId"),
                mid = obj.optString("mid"),
                igDid = obj.optString("igDid"),
                rur = obj.optString("rur"),
                rawCookieHeader = obj.optString("rawCookieHeader"),
                userAgent = obj.optString("userAgent").ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT },
                username = obj.optString("username"),
                fullName = obj.optString("fullName"),
                profilePicUrl = obj.optString("profilePicUrl"),
                savedAtMs = obj.optLong("savedAtMs", 0L)
            )
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encryptString(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + cipherBytes.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(cipherBytes, 0, combined, 1 + iv.size, cipherBytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decryptString(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLength = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLength)
        val cipherBytes = combined.copyOfRange(1 + ivLength, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }
}
