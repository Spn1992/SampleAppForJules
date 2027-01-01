package com.mysmsapp.privatesms.feature.inbox

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationLinksAndTopBarActionsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val shadowPm = Shadows.shadowOf(appContext.packageManager)
                val info =
                    ActivityInfo().apply {
                        packageName = appContext.packageName
                        name = ComponentActivity::class.java.name
                    }
                shadowPm.addOrUpdateActivity(info)
                assertTrue(ComponentName(appContext, ComponentActivity::class.java).className.isNotEmpty())
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `ConversationLinkDetector detects URLs phones and emails without false-positiving on 6-digit OTPs`() {
        val text = "OTP 482910. Track at https://example.com/order?id=1 or call +91 98201 44510 or email help@example.org."
        val spans = ConversationLinkDetector.detectLinks(text)

        assertEquals(3, spans.size)
        assertEquals(DetectedLinkKind.URL, spans[0].kind)
        assertEquals("https://example.com/order?id=1", spans[0].normalizedTarget)
        assertEquals(DetectedLinkKind.PHONE, spans[1].kind)
        assertEquals("+919820144510", spans[1].normalizedTarget)
        assertEquals(DetectedLinkKind.EMAIL, spans[2].kind)
        assertEquals("help@example.org", spans[2].normalizedTarget)

        assertTrue(ConversationLinkDetector.detectLinks("Dentist appointment 2026-01-14 15:30").isEmpty())
    }

    @Test
    fun `ConversationLinkDetector caches detected links handles blank text and supports cache clearing`() {
        ConversationLinkDetector.clearCacheForTesting()
        assertEquals(emptyList<DetectedLinkSpan>(), ConversationLinkDetector.lookupCachedLinks("   "))

        val text = "Visit https://example.com/deals or call +91 98201 44510 or email team@example.org"
        assertNull("Expected cache miss before first detection", ConversationLinkDetector.lookupCachedLinks(text))

        val detected = ConversationLinkDetector.detectLinks(text)
        assertEquals(3, detected.size)

        val cached = ConversationLinkDetector.lookupCachedLinks(text)
        assertNotNull("Expected cache hit after detection", cached)
        assertSame("Cached span list should be reused without reallocation", detected, cached)
        assertSame("Repeated detectLinks should return cached span list", detected, ConversationLinkDetector.detectLinks(text))

        ConversationLinkDetector.clearCacheForTesting()
        assertNull("Expected cache miss after clearCacheForTesting", ConversationLinkDetector.lookupCachedLinks(text))
    }

    @Test
    fun `rememberDetectedLinks resolves normal-length uncached messages on frame 1 and offloads long bodies`() {
        ConversationLinkDetector.clearCacheForTesting()
        val normalBody = "Track order at https://example.com/order?id=42 or call +91 98201 44510."
        val longBody = "${"a".repeat(SYNC_LINK_DETECTION_MAX_LENGTH)} https://example.com/long-body"
        assertTrue(normalBody.length <= SYNC_LINK_DETECTION_MAX_LENGTH)
        assertTrue(longBody.length > SYNC_LINK_DETECTION_MAX_LENGTH)
        assertNull(ConversationLinkDetector.lookupCachedLinks(normalBody))
        assertNull(ConversationLinkDetector.lookupCachedLinks(longBody))

        val normalEmissions = mutableListOf<List<DetectedLinkSpan>>()
        val longEmissions = mutableListOf<List<DetectedLinkSpan>>()

        composeRule.setContent {
            normalEmissions += rememberDetectedLinks(body = normalBody)
            longEmissions += rememberDetectedLinks(body = longBody)
        }

        assertTrue("Expected frame-1 emission for normal-length body", normalEmissions.isNotEmpty())
        assertEquals(2, normalEmissions.first().size)
        assertEquals("https://example.com/order?id=42", normalEmissions.first()[0].normalizedTarget)
        assertEquals("+919820144510", normalEmissions.first()[1].normalizedTarget)
        assertNotNull("Expected normal body to populate link cache", ConversationLinkDetector.lookupCachedLinks(normalBody))

        assertTrue("Expected frame-1 emission for long body", longEmissions.isNotEmpty())
        assertTrue("Long uncached body should offload off frame 1", longEmissions.first().isEmpty())

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            longEmissions.lastOrNull()?.size == 1
        }
        assertEquals("https://example.com/long-body", longEmissions.last().single().normalizedTarget)
        assertNotNull("Expected long body to populate link cache", ConversationLinkDetector.lookupCachedLinks(longBody))
    }

    @Test
    fun `buildMessageBodyAnnotatedString matches default and precomputed links with search highlights`() {
        ConversationLinkDetector.clearCacheForTesting()
        val body = "Order update at https://example.com/track?id=99 or call +91 98201 44510 or email care@example.org."
        val colors =
            MessageBodyHighlightColors(
                linkColor = Color.Blue,
                searchHighlightBackground = Color.Yellow,
                searchHighlightContent = Color.Black,
            )
        val callbacks = MessageLinkCallbacks(onUrlClick = {}, onPhoneClick = {}, onEmailClick = {})

        val defaultBuilt =
            buildMessageBodyAnnotatedString(
                body = body,
                searchQuery = "example",
                highlightColors = colors,
                callbacks = callbacks,
            )
        val precomputedLinks = ConversationLinkDetector.detectLinks(body)
        val precomputedBuilt =
            buildMessageBodyAnnotatedString(
                body = body,
                searchQuery = "example",
                highlightColors = colors,
                callbacks = callbacks,
                links = precomputedLinks,
            )

        assertEquals(defaultBuilt.text, precomputedBuilt.text)
        assertEquals(defaultBuilt.spanStyles, precomputedBuilt.spanStyles)
        assertEquals(2, precomputedBuilt.spanStyles.size)

        val defaultLinks = defaultBuilt.getLinkAnnotations(0, body.length)
        val precomputedLinkAnnotations = precomputedBuilt.getLinkAnnotations(0, body.length)
        assertEquals(3, precomputedLinkAnnotations.size)
        assertEquals(defaultLinks.map { Triple(it.start, it.end, it.item) }.size, precomputedLinkAnnotations.size)
        defaultLinks.zip(precomputedLinkAnnotations).forEach { (expected, actual) ->
            assertEquals(expected.start, actual.start)
            assertEquals(expected.end, actual.end)
        }
    }

    @Test
    fun `cached links speed up repeated search keystroke builds on long messages`() {
        val longBody =
            buildString {
                repeat(8) {
                    append("Reminder: review your order summary and delivery window carefully before confirmation. ")
                }
                append("Track at https://example.com/orders/987654321 or call +91 98201 44510 or email help@example.org.")
            }
        val colors =
            MessageBodyHighlightColors(
                linkColor = Color.Blue,
                searchHighlightBackground = Color.Yellow,
                searchHighlightContent = Color.Black,
            )
        val callbacks = MessageLinkCallbacks(onUrlClick = {}, onPhoneClick = {}, onEmailClick = {})
        val queries = listOf("o", "or", "ord", "orde", "order", "order ", "order s", "order su", "order sum", "order summary")

        // Warm up JIT.
        ConversationLinkDetector.clearCacheForTesting()
        val precomputedLinks = ConversationLinkDetector.detectLinks(longBody)
        buildMessageBodyAnnotatedString(longBody, "order", colors, callbacks, links = precomputedLinks)

        val uncachedStartNs = System.nanoTime()
        repeat(15) {
            for (query in queries) {
                ConversationLinkDetector.clearCacheForTesting()
                buildMessageBodyAnnotatedString(longBody, query, colors, callbacks)
            }
        }
        val uncachedElapsedNs = System.nanoTime() - uncachedStartNs

        val cachedStartNs = System.nanoTime()
        repeat(15) {
            for (query in queries) {
                buildMessageBodyAnnotatedString(longBody, query, colors, callbacks, links = precomputedLinks)
            }
        }
        val cachedElapsedNs = System.nanoTime() - cachedStartNs

        assertTrue(
            "Expected precomputed links to be faster than uncached regex scans " +
                "(cached=${cachedElapsedNs / 1_000_000}ms, uncached=${uncachedElapsedNs / 1_000_000}ms)",
            cachedElapsedNs < uncachedElapsedNs,
        )
    }

    @Test
    fun `assessUrlSafety flags http IP punycode shortener apk and unsaved or OTP contexts`() {
        val cleanSaved =
            ConversationLinkDetector.assessUrlSafety(
                url = "https://example.com/docs",
                isSavedContact = true,
                isOtpMessage = false,
                hasPhishingBanner = false,
            )
        assertFalse(cleanSaved.requiresConfirmation)
        assertTrue(cleanSaved.riskSignals.isEmpty())

        val riskyHttpApk =
            ConversationLinkDetector.assessUrlSafety(
                url = "http://192.168.1.5/update.apk",
                isSavedContact = true,
                isOtpMessage = false,
                hasPhishingBanner = false,
            )
        assertTrue(riskyHttpApk.requiresConfirmation)
        assertTrue(UrlRiskSignal.INSECURE_HTTP in riskyHttpApk.riskSignals)
        assertTrue(UrlRiskSignal.IP_HOST in riskyHttpApk.riskSignals)
        assertTrue(UrlRiskSignal.APK_DOWNLOAD in riskyHttpApk.riskSignals)

        val punycode =
            ConversationLinkDetector.assessUrlSafety(
                url = "https://xn--pple-43d.com/login",
                isSavedContact = true,
                isOtpMessage = false,
                hasPhishingBanner = false,
            )
        assertTrue(punycode.requiresConfirmation)
        assertTrue(UrlRiskSignal.PUNYCODE_HOST in punycode.riskSignals)

        val shortener =
            ConversationLinkDetector.assessUrlSafety(
                url = "https://bit.ly/3xyz",
                isSavedContact = true,
                isOtpMessage = false,
                hasPhishingBanner = false,
            )
        assertTrue(shortener.requiresConfirmation)
        assertTrue(UrlRiskSignal.URL_SHORTENER in shortener.riskSignals)

        val unsavedClean =
            ConversationLinkDetector.assessUrlSafety(
                url = "https://example.com/docs",
                isSavedContact = false,
                isOtpMessage = false,
                hasPhishingBanner = false,
            )
        assertTrue(unsavedClean.requiresConfirmation)
    }

    @Test
    fun `assessUrlSafety fails closed and detects signals on malformed URIs and www shorteners`() {
        val ipApkFragment = assessSavedUrl("https://198.51.100.1/app.apk#|")
        assertTrue(ipApkFragment.requiresConfirmation)
        assertTrue(UrlRiskSignal.IP_HOST in ipApkFragment.riskSignals)
        assertTrue(UrlRiskSignal.APK_DOWNLOAD in ipApkFragment.riskSignals)

        val punycodeFragment = assessSavedUrl("https://xn--example-9ua.invalid/path#|")
        assertTrue(punycodeFragment.requiresConfirmation)
        assertTrue(UrlRiskSignal.PUNYCODE_HOST in punycodeFragment.riskSignals)

        val shortenerPipeQuery = assessSavedUrl("https://bit.ly/test?a=1|2")
        assertTrue(shortenerPipeQuery.requiresConfirmation)
        assertTrue(UrlRiskSignal.URL_SHORTENER in shortenerPipeQuery.riskSignals)

        val wwwShortener = assessSavedUrl("www.bit.ly/test")
        assertTrue(wwwShortener.requiresConfirmation)
        assertTrue(UrlRiskSignal.URL_SHORTENER in wwwShortener.riskSignals)

        val malformedPlainHost = assessSavedUrl("https://example.com/path#|")
        assertTrue(malformedPlainHost.requiresConfirmation)
        assertTrue(malformedPlainHost.contextReasons.isNotEmpty())
    }

    @Test
    fun `assessUrlSafety handles IPv6 uppercase userinfo ports subdomains and clean saved URLs`() {
        val ipv6Apk = assessSavedUrl("https://[::1]/app.apk#|")
        assertTrue(ipv6Apk.requiresConfirmation)
        assertTrue(UrlRiskSignal.IP_HOST in ipv6Apk.riskSignals)
        assertTrue(UrlRiskSignal.APK_DOWNLOAD in ipv6Apk.riskSignals)

        val uppercaseShortener = assessSavedUrl("HTTPS://WWW.BIT.LY/test")
        assertTrue(uppercaseShortener.requiresConfirmation)
        assertTrue(UrlRiskSignal.URL_SHORTENER in uppercaseShortener.riskSignals)

        val userinfoShortener = assessSavedUrl("https://user@bit.ly/test")
        assertTrue(userinfoShortener.requiresConfirmation)
        assertTrue(UrlRiskSignal.URL_SHORTENER in userinfoShortener.riskSignals)

        val portIpApk = assessSavedUrl("https://198.51.100.1:8443/app.apk#|")
        assertTrue(portIpApk.requiresConfirmation)
        assertTrue(UrlRiskSignal.IP_HOST in portIpApk.riskSignals)
        assertTrue(UrlRiskSignal.APK_DOWNLOAD in portIpApk.riskSignals)

        val subdomainShortener = assessSavedUrl("https://go.bit.ly/promo")
        assertTrue(subdomainShortener.requiresConfirmation)
        assertTrue(UrlRiskSignal.URL_SHORTENER in subdomainShortener.riskSignals)

        val cleanSaved = assessSavedUrl("https://www.example.com/docs?ref=sms#top")
        assertFalse(cleanSaved.requiresConfirmation)
        assertTrue(cleanSaved.riskSignals.isEmpty())
        assertTrue(cleanSaved.contextReasons.isEmpty())

        val similarNotShortener = assessSavedUrl("https://notbit.ly/docs")
        assertFalse(similarNotShortener.requiresConfirmation)
        assertTrue(similarNotShortener.riskSignals.isEmpty())
    }

    private fun assessSavedUrl(url: String): UrlSafetyAssessment =
        ConversationLinkDetector.assessUrlSafety(
            url = url,
            isSavedContact = true,
            isOtpMessage = false,
            hasPhishingBanner = false,
        )

    @Test
    fun `top bar shows Call and View contact for saved phone sender and hides them for TRAI header`() {
        var calledNumber: String? = null
        var openedContact: Pair<String, String?>? = null
        val savedState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                contactDisplayName = "Ananya Sharma",
                contactLookupKey = "lookup-ananya-1",
                messages = listOf(sampleEvaluatedMessage("m1", "+919820144510", "Hey there")),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = savedState,
                        onCallSender = { calledNumber = it },
                        onOpenOrAddContact = { phone, key -> openedContact = phone to key },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("conversation_call_button").assertIsDisplayed().performClick()
        assertEquals("+919820144510", calledNumber)

        composeRule.onNodeWithTag("conversation_top_bar_avatar").assertIsDisplayed().performClick()
        assertEquals("+919820144510" to "lookup-ananya-1", openedContact)

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_contact_action").assertDoesNotExist()
    }

    @Test
    fun `top bar hides Call and Contact actions for TRAI header and short code senders`() {
        val traiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("AD-HDFCBK-S"),
                messages = listOf(sampleEvaluatedMessage("m1", "AD-HDFCBK-S", "Account alert")),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(state = traiState)
                }
            }
        }

        composeRule.onNodeWithTag("conversation_call_button").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_contact_action").assertDoesNotExist()
    }

    @Test
    fun `unsaved sender shows Add to contacts and non-link bubble tap and long-press still work`() {
        var selectedId: String? = null
        var longPressedId: String? = null
        var openedContact: Pair<String, String?>? = null
        val unsavedState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = listOf(sampleEvaluatedMessage("m1", "+919820144510", "Plain message body")),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = unsavedState,
                        onSelectMessage = { selectedId = it },
                        onLongPressMessage = { longPressedId = it },
                        onOpenOrAddContact = { phone, key -> openedContact = phone to key },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("sms_bubble_m1").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertEquals(null, selectedId)
        composeRule.onNodeWithTag("bubble_inline_metadata_m1").assertIsDisplayed()
        composeRule.onNodeWithTag("bubble_metadata_more_m1").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("m1", selectedId)

        composeRule.onNodeWithTag("sms_bubble_m1").performTouchInput { longClick() }
        assertEquals("m1", longPressedId)

        composeRule.onNodeWithTag("conversation_top_bar_avatar").assertIsDisplayed().performClick()
        assertEquals("+919820144510" to null, openedContact)

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_contact_action").assertDoesNotExist()
    }

    @Test
    fun `UrlSafetyConfirmationDialog shows full URL and handles Open in browser and Copy link`() {
        var opened = false
        var copied = false
        val assessment =
            ConversationLinkDetector.assessUrlSafety(
                url = "https://bit.ly/suspicious-link",
                isSavedContact = false,
                isOtpMessage = true,
                hasPhishingBanner = false,
            )

        composeRule.setContent {
            MySmsTheme {
                UrlSafetyConfirmationDialog(
                    assessment = assessment,
                    onOpenInBrowser = { opened = true },
                    onCopyLink = { copied = true },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("conversation_url_safety_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("https://bit.ly/suspicious-link").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_url_safety_destination_host").assertIsDisplayed()
        composeRule.onNodeWithText("bit.ly").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_url_safety_copy").performClick()
        assertTrue(copied)
        composeRule.onNodeWithTag("conversation_url_safety_open").performClick()
        assertTrue(opened)
    }

    @Test
    fun `assessUrlSafety detects URI userinfo spoofing on ordinary hosts even for saved contacts`() {
        val spoofed = assessSavedUrl("https://sbi.co.in@evil.example/kyc")
        assertTrue(spoofed.requiresConfirmation)
        assertTrue(UrlRiskSignal.USERINFO_SPOOF in spoofed.riskSignals)
        assertEquals("evil.example", spoofed.destinationHost)

        val atInPathAndQuery = assessSavedUrl("https://example.com/profile/@alice?email=a@b.com")
        assertFalse(atInPathAndQuery.requiresConfirmation)
        assertFalse(UrlRiskSignal.USERINFO_SPOOF in atInPathAndQuery.riskSignals)
        assertEquals("example.com", atInPathAndQuery.destinationHost)
    }

    @Test
    fun `assessUrlSafety detects raw non-ASCII homoglyph hosts even for saved contacts`() {
        val homoglyph = assessSavedUrl("https://\u0430\u0440\u0440\u04CF\u0435.com/login")
        assertTrue(homoglyph.requiresConfirmation)
        assertTrue(UrlRiskSignal.HOMOGLYPH_HOST in homoglyph.riskSignals)
        assertEquals("\u0430\u0440\u0440\u04CF\u0435.com", homoglyph.destinationHost)
    }

    @Test
    fun `UrlSafetyConfirmationDialog highlights actual destination host and spoof warning chips`() {
        val spoofedAssessment = assessSavedUrl("https://sbi.co.in@evil.example/kyc")

        composeRule.setContent {
            MySmsTheme {
                UrlSafetyConfirmationDialog(
                    assessment = spoofedAssessment,
                    onOpenInBrowser = {},
                    onCopyLink = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("conversation_url_safety_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_url_safety_destination_host").assertIsDisplayed()
        composeRule.onNodeWithText("Actual destination").assertIsDisplayed()
        composeRule.onNodeWithText("evil.example").assertIsDisplayed()
        composeRule.onNodeWithText("Deceptive @ link prefix").assertIsDisplayed()
    }

    @Test
    @Suppress("LongMethod")
    fun `assessLinkSafety requires confirmation for unsaved OTP phishing spam and spoofed email domains`() {
        val cleanSavedPhone =
            ConversationLinkDetector.assessLinkSafety(
                target = "+919820144510",
                kind = DetectedLinkKind.PHONE,
                isSavedContact = true,
                isOtpMessage = false,
                hasPhishingBanner = false,
                isSpamThread = false,
            )
        assertFalse(cleanSavedPhone.requiresConfirmation)
        assertEquals(DetectedLinkKind.PHONE, cleanSavedPhone.kind)

        val unsavedPhone =
            ConversationLinkDetector.assessLinkSafety(
                target = "+919820144510",
                kind = DetectedLinkKind.PHONE,
                isSavedContact = false,
                isOtpMessage = false,
                hasPhishingBanner = false,
            )
        assertTrue(unsavedPhone.requiresConfirmation)
        assertTrue(UrlContextReason.UNSAVED_SENDER in unsavedPhone.contextReasons)

        val otpSavedPhone =
            ConversationLinkDetector.assessLinkSafety(
                target = "+919820144510",
                kind = DetectedLinkKind.PHONE,
                isSavedContact = true,
                isOtpMessage = true,
                hasPhishingBanner = false,
            )
        assertTrue(otpSavedPhone.requiresConfirmation)
        assertTrue(UrlContextReason.OTP_MESSAGE in otpSavedPhone.contextReasons)

        val spamSavedPhone =
            ConversationLinkDetector.assessLinkSafety(
                target = "+919820144510",
                kind = DetectedLinkKind.PHONE,
                isSavedContact = true,
                isOtpMessage = false,
                hasPhishingBanner = false,
                isSpamThread = true,
            )
        assertTrue(spamSavedPhone.requiresConfirmation)
        assertTrue(UrlContextReason.SPAM_THREAD in spamSavedPhone.contextReasons)

        val cleanSavedEmail =
            ConversationLinkDetector.assessLinkSafety(
                target = "support@example.org",
                kind = DetectedLinkKind.EMAIL,
                isSavedContact = true,
                isOtpMessage = false,
                hasPhishingBanner = false,
            )
        assertFalse(cleanSavedEmail.requiresConfirmation)
        assertEquals("example.org", cleanSavedEmail.destinationHost)

        val punycodeSavedEmail =
            ConversationLinkDetector.assessLinkSafety(
                target = "help@xn--pple-43d.com",
                kind = DetectedLinkKind.EMAIL,
                isSavedContact = true,
                isOtpMessage = false,
                hasPhishingBanner = false,
            )
        assertTrue(punycodeSavedEmail.requiresConfirmation)
        assertTrue(UrlRiskSignal.PUNYCODE_HOST in punycodeSavedEmail.riskSignals)
        assertEquals("xn--pple-43d.com", punycodeSavedEmail.destinationHost)

        val homoglyphSavedEmail =
            ConversationLinkDetector.assessLinkSafety(
                target = "help@\u0430\u0440\u0440\u04CF\u0435.com",
                kind = DetectedLinkKind.EMAIL,
                isSavedContact = true,
                isOtpMessage = false,
                hasPhishingBanner = false,
            )
        assertTrue(homoglyphSavedEmail.requiresConfirmation)
        assertTrue(UrlRiskSignal.HOMOGLYPH_HOST in homoglyphSavedEmail.riskSignals)
    }

    @Test
    fun `UrlSafetyConfirmationDialog renders kind-specific labels for phone and email links`() {
        val emailAssessment =
            ConversationLinkDetector.assessLinkSafety(
                target = "help@xn--pple-43d.com",
                kind = DetectedLinkKind.EMAIL,
                isSavedContact = true,
                isOtpMessage = false,
                hasPhishingBanner = false,
            )

        composeRule.setContent {
            MySmsTheme {
                UrlSafetyConfirmationDialog(
                    assessment = emailAssessment,
                    onOpenInBrowser = {},
                    onCopyLink = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("conversation_url_safety_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Check email before sending").assertIsDisplayed()
        composeRule.onNodeWithText("Open email app").assertIsDisplayed()
        composeRule.onNodeWithText("Copy email").assertIsDisplayed()
        composeRule.onNodeWithText("Email domain").assertIsDisplayed()
        composeRule.onNodeWithText("xn--pple-43d.com").assertIsDisplayed()
    }

    @Test
    fun `top bar Call button prompts safety confirmation on spam threads before dialing`() {
        var calledNumber: String? = null
        val spamState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                contactDisplayName = "Flagged Contact",
                contactLookupKey = "lookup-flagged-1",
                isSpamThread = true,
                messages = listOf(sampleEvaluatedMessage("m1", "+919820144510", "Call back urgently")),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = spamState,
                        onCallSender = { calledNumber = it },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("conversation_call_button").assertIsDisplayed().performClick()
        assertEquals(null, calledNumber)
        composeRule.onNodeWithTag("conversation_url_safety_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Check phone number before dialing").assertIsDisplayed()
        composeRule.onNodeWithText("Open in dialer").assertIsDisplayed()
        composeRule.onNodeWithText("Conversation is flagged as spam").assertIsDisplayed()

        composeRule.onNodeWithTag("conversation_url_safety_open").performClick()
        assertEquals("+919820144510", calledNumber)
    }

    private fun sampleEvaluatedMessage(
        id: String,
        sender: String,
        body: String,
        labels: Set<MessageLabel> = emptySet(),
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = 1_700_000_000_000L,
                    formattedTime = "10:15 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = labels,
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "tpl-$id",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal conversation.",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal message.",
                            compactCardSummary = "Personal message",
                            passbookNote = "Not a financial transaction.",
                        ),
                ),
            financialTransaction = null,
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationOptionsMarkUnreadTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val shadowPm = Shadows.shadowOf(appContext.packageManager)
                val info =
                    ActivityInfo().apply {
                        packageName = appContext.packageName
                        name = ComponentActivity::class.java.name
                    }
                shadowPm.addOrUpdateActivity(info)
                assertTrue(ComponentName(appContext, ComponentActivity::class.java).className.isNotEmpty())
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `options sheet renders Mark unread for eligible thread and invokes unread callback and back exit`() {
        var markedUnread = false
        var exited = false
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = listOf(sampleMessage("m1", "+919820144510", "Please reply later")),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isSmsRoleHeld = true,
                isVaultOwnedThread = false,
                actionBridge =
                    createMarkUnreadBridge(
                        onMarkThreadAsUnread = {
                            markedUnread = true
                            MarkThreadUnreadResult.MarkedUnread(
                                threadId = 42L,
                                senderAddress = "+919820144510",
                                updatedCount = 1,
                            )
                        },
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = state,
                        onBackClick = { exited = true },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule
            .onNodeWithTag("conversation_menu_mark_unread")
            .assertIsDisplayed()
            .assertTextEquals("Mark unread")
            .performClick()
        composeRule.waitForIdle()

        assertTrue(markedUnread)
        assertTrue(exited)
    }

    @Test
    fun `options sheet hides Mark unread for outbound-only thread when all messages are loaded`() {
        val outboundOnlyState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = listOf(sampleMessage("m1", "+919820144510", "Sent without reply")),
                outboundMetaByMessageId =
                    mapOf("m1" to OutboundMessageMeta(providerUri = "content://sms/1", status = OutboundMessageStatus.SENT)),
                hasMoreOlderMessages = false,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isSmsRoleHeld = true,
                isVaultOwnedThread = false,
                actionBridge = createMarkUnreadBridge(),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(state = outboundOnlyState)
                }
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_mark_unread").assertDoesNotExist()
    }

    @Test
    fun `options sheet hides Mark unread for paginated outbound-only thread once history check confirms no inbound`() {
        val paginatedOutboundState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = listOf(sampleMessage("m1", "+919820144510", "Recent sent message")),
                outboundMetaByMessageId =
                    mapOf("m1" to OutboundMessageMeta(providerUri = "content://sms/1", status = OutboundMessageStatus.SENT)),
                hasMoreOlderMessages = true,
                hasInboundMessagesInHistory = false,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isSmsRoleHeld = true,
                isVaultOwnedThread = false,
                actionBridge = createMarkUnreadBridge(),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(state = paginatedOutboundState)
                }
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_mark_unread").assertDoesNotExist()
    }

    @Test
    fun `mark unread stays on conversation screen when update fails or role is missing`() {
        var exited = false
        var markedUnreadCallbackCalled = false
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = listOf(sampleMessage("m1", "+919820144510", "Inbound message")),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isSmsRoleHeld = true,
                isVaultOwnedThread = false,
                actionBridge =
                    createMarkUnreadBridge(
                        onMarkThreadAsUnread = { MarkThreadUnreadResult.Failed },
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = state,
                        onBackClick = { exited = true },
                        onThreadMarkedUnread = { markedUnreadCallbackCalled = true },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_mark_unread").performClick()
        composeRule.waitForIdle()

        assertFalse(exited)
        assertFalse(markedUnreadCallbackCalled)
    }

    @Test
    fun `mark unread invokes onThreadMarkedUnread instead of plain onBackClick when provided`() {
        var exited = false
        var deliveredResult: MarkThreadUnreadResult.MarkedUnread? = null
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = listOf(sampleMessage("m1", "+919820144510", "Inbound message")),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isSmsRoleHeld = true,
                isVaultOwnedThread = false,
                actionBridge =
                    createMarkUnreadBridge(
                        onMarkThreadAsUnread = {
                            MarkThreadUnreadResult.MarkedUnread(
                                threadId = 77L,
                                senderAddress = "+919820144510",
                                updatedCount = 1,
                            )
                        },
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = state,
                        onBackClick = { exited = true },
                        onThreadMarkedUnread = { deliveredResult = it },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_mark_unread").performClick()
        composeRule.waitForIdle()

        assertFalse(exited)
        assertEquals(
            MarkThreadUnreadResult.MarkedUnread(
                threadId = 77L,
                senderAddress = "+919820144510",
                updatedCount = 1,
            ),
            deliveredResult,
        )
    }

    @Test
    fun `options sheet hides Mark as unread for vault-owned threads`() {
        val vaultState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = listOf(sampleMessage("m1", "+919820144510", "Vault message")),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isSmsRoleHeld = true,
                isVaultOwnedThread = true,
                actionBridge = createMarkUnreadBridge(),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(state = vaultState)
                }
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_mark_unread").assertDoesNotExist()
    }

    @Test
    fun `options sheet hides Mark as unread when default SMS role is not held`() {
        val nonDefaultState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = listOf(sampleMessage("m1", "+919820144510", "Read-only thread")),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isSmsRoleHeld = false,
                isVaultOwnedThread = false,
                actionBridge = createMarkUnreadBridge(),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(state = nonDefaultState)
                }
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_mark_unread").assertDoesNotExist()
    }

    @Test
    fun `options sheet hides Mark as unread when thread has no messages`() {
        val emptyState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isSmsRoleHeld = true,
                isVaultOwnedThread = false,
                actionBridge = createMarkUnreadBridge(),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(state = emptyState)
                }
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_mark_unread").assertDoesNotExist()
    }

    private fun createMarkUnreadBridge(
        onMarkThreadAsUnread: suspend () -> MarkThreadUnreadResult = {
            MarkThreadUnreadResult.MarkedUnread(
                threadId = 42L,
                senderAddress = "+919820144510",
                updatedCount = 1,
            )
        },
    ): ConversationActionBridge =
        ConversationActionBridge(
            onToggleMuteChat = {},
            onSelectNotificationMode = {},
            onSnoozeChat = {},
            onClearChatSnooze = {},
            onScheduleRemindMe = { _, _ -> },
            onReportNotSpam = {},
            onEmptySpam = {},
            onSetCustomScheduleEpochMillis = {},
            onEditScheduledMessage = { _, _, _ -> },
            onSendScheduledMessageNow = {},
            onCancelScheduledMessage = {},
            onSelectChatThemeColor = {},
            onMarkThreadAsUnread = onMarkThreadAsUnread,
        )

    private fun sampleMessage(
        id: String,
        sender: String,
        body: String,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = 1_700_000_000_000L,
                    formattedTime = "10:15 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "tpl-$id",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal conversation.",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal message.",
                            compactCardSummary = "Personal message",
                            passbookNote = "Not a financial transaction.",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
