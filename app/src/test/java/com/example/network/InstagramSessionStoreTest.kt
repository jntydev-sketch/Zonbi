package com.example.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InstagramSessionStoreTest {

    @Test
    fun parseManualCookieInput_supportsBareSessionIdAndExtractsUserId() {
        val raw = "1234567890%3AabcDEFtoken%3A17"
        val map = InstagramSessionStore.parseManualCookieInput(raw)
        assertEquals(raw, map["sessionid"])
        assertEquals("1234567890", InstagramSessionStore.extractUserIdFromSessionId(raw))
    }

    @Test
    fun parseManualCookieInput_supportsCookieHeaderPrefixAndMultipleKeys() {
        val raw = "Cookie: csrftoken=csrf123; ds_user_id=42; sessionid=42%3Atok%3A1; mid=mid999"
        val map = InstagramSessionStore.parseManualCookieInput(raw)
        assertEquals("csrf123", map["csrftoken"])
        assertEquals("42", map["ds_user_id"])
        assertEquals("42%3Atok%3A1", map["sessionid"])
        assertEquals("mid999", map["mid"])
    }

    @Test
    fun parseManualCookieInput_supportsJsonCookieEditorExport() {
        val json = """
            [
              {"domain": ".instagram.com", "name": "sessionid", "value": "98765%3Axyz%3A2"},
              {"domain": ".instagram.com", "name": "csrftoken", "value": "tok_abc"},
              {"domain": ".other-site.com", "name": "ignored", "value": "nope"}
            ]
        """.trimIndent()
        val map = InstagramSessionStore.parseManualCookieInput(json)
        assertEquals("98765%3Axyz%3A2", map["sessionid"])
        assertEquals("tok_abc", map["csrftoken"])
        assertTrue(!map.containsKey("ignored"))
    }

    @Test
    fun parseManualCookieInput_supportsNetscapeCookiesTxt() {
        val netscape = """
            # Netscape HTTP Cookie File
            .instagram.com	TRUE	/	TRUE	1893456000	sessionid	555666%3Aqwe%3A3
            .instagram.com	TRUE	/	TRUE	1893456000	csrftoken	net_csrf
            .example.com	TRUE	/	FALSE	1893456000	sessionid	wrong_domain
        """.trimIndent()
        val map = InstagramSessionStore.parseManualCookieInput(netscape)
        assertEquals("555666%3Aqwe%3A3", map["sessionid"])
        assertEquals("net_csrf", map["csrftoken"])
    }

    @Test
    fun sanitizeWebViewUserAgent_removesWebViewMarkersOnly() {
        val wvUa = "Mozilla/5.0 (Linux; Android 14; Pixel 8; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.135 Mobile Safari/537.36"
        val clean = InstagramSessionStore.sanitizeWebViewUserAgent(wvUa)
        assertEquals(
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36",
            clean
        )
    }
}
