package com.mysmsapp.privatesms.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlSafetyEngineTest {
    @Test
    fun `urlShortenerHosts contains all 18 canonical shortener domains and matches subdomains only`() {
        assertEquals(18, UrlSafetyEngine.urlShortenerHosts.size)
        for (shortener in UrlSafetyEngine.urlShortenerHosts) {
            assertTrue("Expected $shortener to match", UrlSafetyEngine.isShortenerHost(shortener))
            assertTrue("Expected www.$shortener to match", UrlSafetyEngine.isShortenerHost("www.$shortener"))
            assertTrue("Expected go.$shortener to match", UrlSafetyEngine.isShortenerHost("go.$shortener"))
            assertTrue("Expected trailing dot $shortener. to match", UrlSafetyEngine.isShortenerHost("$shortener."))
        }
        assertFalse(UrlSafetyEngine.isShortenerHost("notbit.ly"))
        assertFalse(UrlSafetyEngine.isShortenerHost("example.com"))
        assertFalse(UrlSafetyEngine.isShortenerHost(""))
    }

    @Test
    fun `trimTrailingPunctuation strips trailing punctuation while preserving balanced parentheses`() {
        val plain = "Visit https://example.com/sale."
        val plainMatch = requireNotNull(UrlSafetyEngine.urlRegex.find(plain))
        val plainEnd = UrlSafetyEngine.trimTrailingPunctuation(plain, plainMatch.range.first, plainMatch.range.last + 1)
        assertEquals("https://example.com/sale", plain.substring(plainMatch.range.first, plainEnd))

        val balanced = "https://en.wikipedia.org/wiki/SMS_(texting)!"
        val balancedEnd = UrlSafetyEngine.trimTrailingPunctuation(balanced, 0, balanced.length)
        assertEquals("https://en.wikipedia.org/wiki/SMS_(texting)", balanced.substring(0, balancedEnd))

        val unbalanced = "https://example.com/sale)!"
        val unbalancedEnd = UrlSafetyEngine.trimTrailingPunctuation(unbalanced, 0, unbalanced.length)
        assertEquals("https://example.com/sale", unbalanced.substring(0, unbalancedEnd))
    }

    @Test
    fun `parseWithFallback extracts host and marks isStrictlyValid false on malformed and homoglyph URLs`() {
        val malformedIpApk = UrlSafetyEngine.parseWithFallback("https://198.51.100.1:8443/app.apk#|")
        assertFalse(malformedIpApk.isStrictlyValid)
        assertEquals("198.51.100.1", malformedIpApk.host)
        assertEquals("/app.apk", malformedIpApk.path)
        val ipApkSignals = UrlSafetyEngine.collectRiskSignals(malformedIpApk)
        assertTrue(UrlRiskSignal.IP_HOST in ipApkSignals)
        assertTrue(UrlRiskSignal.APK_DOWNLOAD in ipApkSignals)

        val homoglyph = UrlSafetyEngine.parseWithFallback("https://\u0430\u0440\u0440\u04CF\u0435.com/login")
        assertFalse(homoglyph.isStrictlyValid)
        assertEquals("\u0430\u0440\u0440\u04CF\u0435.com", homoglyph.host)
        assertEquals(listOf(UrlRiskSignal.HOMOGLYPH_HOST), UrlSafetyEngine.collectRiskSignals(homoglyph))

        val ipv6Malformed = UrlSafetyEngine.parseWithFallback("https://[::1]/app.apk#|")
        assertFalse(ipv6Malformed.isStrictlyValid)
        assertEquals("[::1]", ipv6Malformed.host)
        assertTrue(UrlRiskSignal.IP_HOST in UrlSafetyEngine.collectRiskSignals(ipv6Malformed))
        assertTrue(UrlRiskSignal.APK_DOWNLOAD in UrlSafetyEngine.collectRiskSignals(ipv6Malformed))
    }

    @Test
    fun `parseStrictHttpUrl rejects malformed non-http and single-label hosts while accepting valid http and https`() {
        val rejected =
            listOf(
                null,
                "",
                "   ",
                "javascript:alert(1)",
                "intent://scan/#Intent;scheme=zxing;end",
                "file:///etc/passwd",
                "tel:+919820144120",
                "ftp://example.com/file",
                "https://localhost/admin",
                "https://example.com/path#|",
                "https://bad host.com/deal",
                "https://user@/path",
                "https://",
                "https://.com/deal",
                "https://a..b.com/deal",
                "https://[::1/bad",
                "https://deals.example.com/100%off",
            )
        for (input in rejected) {
            assertNull("Expected strict parser to reject '$input'", UrlSafetyEngine.parseStrictHttpUrl(input))
        }

        val wwwUrl = UrlSafetyEngine.parseStrictHttpUrl("www.example.com/deals")
        assertNotNull(wwwUrl)
        requireNotNull(wwwUrl)
        assertEquals("https://www.example.com/deals", wwwUrl.normalizedUrl)
        assertEquals("https", wwwUrl.scheme)
        assertEquals("www.example.com", wwwUrl.host)
        assertTrue(wwwUrl.isStrictlyValid)

        val ipv6 = UrlSafetyEngine.parseStrictHttpUrl("https://[::1]/app.apk")
        assertNotNull(ipv6)
        requireNotNull(ipv6)
        assertEquals("[::1]", ipv6.host)
        assertTrue(UrlSafetyEngine.isIpAddressHost(ipv6.host))

        val homoglyph = UrlSafetyEngine.parseStrictHttpUrl("https://\u0430\u0440\u0440\u04CF\u0435.com/login")
        assertNotNull(homoglyph)
        requireNotNull(homoglyph)
        assertEquals("\u0430\u0440\u0440\u04CF\u0435.com", homoglyph.host)
        assertEquals(listOf(UrlRiskSignal.HOMOGLYPH_HOST), UrlSafetyEngine.collectRiskSignals(homoglyph))
    }

    @Test
    fun `collectRiskSignals detects all seven signals in canonical order and ignores query apk or path at-sign`() {
        val combined = requireNotNull(UrlSafetyEngine.parseStrictHttpUrl("http://amazon.in@192.168.1.5/update.apk"))
        assertEquals(
            listOf(
                UrlRiskSignal.INSECURE_HTTP,
                UrlRiskSignal.USERINFO_SPOOF,
                UrlRiskSignal.IP_HOST,
                UrlRiskSignal.APK_DOWNLOAD,
            ),
            UrlSafetyEngine.collectRiskSignals(combined),
        )

        val punycode = requireNotNull(UrlSafetyEngine.parseStrictHttpUrl("https://xn--pple-43d.com/login"))
        assertEquals(listOf(UrlRiskSignal.PUNYCODE_HOST), UrlSafetyEngine.collectRiskSignals(punycode))

        val shortener = requireNotNull(UrlSafetyEngine.parseStrictHttpUrl("https://bit.ly/3xyz"))
        assertEquals(listOf(UrlRiskSignal.URL_SHORTENER), UrlSafetyEngine.collectRiskSignals(shortener))

        val cleanWithAtAndApkQuery =
            requireNotNull(UrlSafetyEngine.parseStrictHttpUrl("https://example.com/profile/@alice?file=test.apk"))
        assertTrue(UrlSafetyEngine.collectRiskSignals(cleanWithAtAndApkQuery).isEmpty())
    }

    @Test
    fun `hasSpoofingSignal and classifyRiskLevel enforce canonical predicates`() {
        assertFalse(UrlSafetyEngine.hasSpoofingSignal(emptyList()))
        assertFalse(UrlSafetyEngine.hasSpoofingSignal(listOf(UrlRiskSignal.INSECURE_HTTP, UrlRiskSignal.URL_SHORTENER)))
        assertFalse(UrlSafetyEngine.hasSpoofingSignal(listOf(UrlRiskSignal.IP_HOST, UrlRiskSignal.APK_DOWNLOAD)))
        assertTrue(UrlSafetyEngine.hasSpoofingSignal(listOf(UrlRiskSignal.USERINFO_SPOOF)))
        assertTrue(UrlSafetyEngine.hasSpoofingSignal(listOf(UrlRiskSignal.HOMOGLYPH_HOST)))
        assertTrue(UrlSafetyEngine.hasSpoofingSignal(listOf(UrlRiskSignal.PUNYCODE_HOST)))

        assertEquals(UrlRiskLevel.CLEAN, UrlSafetyEngine.classifyRiskLevel(emptyList()))
        assertEquals(UrlRiskLevel.MEDIUM, UrlSafetyEngine.classifyRiskLevel(listOf(UrlRiskSignal.INSECURE_HTTP)))
        assertEquals(UrlRiskLevel.MEDIUM, UrlSafetyEngine.classifyRiskLevel(listOf(UrlRiskSignal.URL_SHORTENER)))
        assertEquals(UrlRiskLevel.HIGH, UrlSafetyEngine.classifyRiskLevel(listOf(UrlRiskSignal.IP_HOST)))
        assertEquals(UrlRiskLevel.HIGH, UrlSafetyEngine.classifyRiskLevel(listOf(UrlRiskSignal.APK_DOWNLOAD)))
        assertEquals(UrlRiskLevel.HIGH, UrlSafetyEngine.classifyRiskLevel(listOf(UrlRiskSignal.USERINFO_SPOOF)))
        assertEquals(UrlRiskLevel.HIGH, UrlSafetyEngine.classifyRiskLevel(listOf(UrlRiskSignal.PUNYCODE_HOST)))
        assertEquals(UrlRiskLevel.HIGH, UrlSafetyEngine.classifyRiskLevel(listOf(UrlRiskSignal.HOMOGLYPH_HOST)))
    }

    @Test
    fun `decodeDisplayUrl decodes valid percent-encoded UTF-8 URLs`() {
        val asciiEncoded =
            requireNotNull(UrlSafetyEngine.parseStrictHttpUrl("https://example.com/hello%20world?next=%2Faccount%2Fverify"))
        assertEquals(
            "https://example.com/hello world?next=/account/verify",
            asciiEncoded.decodeDisplayUrl(),
        )

        val utf8Encoded =
            requireNotNull(UrlSafetyEngine.parseStrictHttpUrl("https://example.com/pay?note=caf%C3%A9%20%E2%82%B9500"))
        assertEquals(
            "https://example.com/pay?note=caf\u00E9 \u20B9500",
            utf8Encoded.decodeDisplayUrl(),
        )
    }

    @Test
    fun `decodeDisplayUrl falls back to normalizedUrl on malformed percent-encoding`() {
        val invalidHex = UrlSafetyEngine.parseWithFallback("https://deals.example.com/100%off")
        assertEquals("https://deals.example.com/100%off", invalidHex.decodeDisplayUrl())

        val trailingPercent = UrlSafetyEngine.parseWithFallback("https://deals.example.com/sale%")
        assertEquals("https://deals.example.com/sale%", trailingPercent.decodeDisplayUrl())

        val truncatedEscape = UrlSafetyEngine.parseWithFallback("https://deals.example.com/item%2")
        assertEquals("https://deals.example.com/item%2", truncatedEscape.decodeDisplayUrl())
    }
}
