package com.mysmsapp.privatesms.feature.inbox

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.extractors.ReferenceCodeKind
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationReferenceCodeActionChipsTest {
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

    private val anchorMillis: Long =
        LocalDateTime
            .of(2026, 1, 10, 10, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()

    @Before
    fun clearExtractorCache() {
        ConversationDateAddressExtractor.clearCacheForTesting()
    }

    @Test
    fun `extracts IRCTC PNR flight booking ref courier AWB and UPI RRN while skipping negative cases`() {
        val irctc =
            extractUtc(
                "IRCTC: PNR 8421904412 Train No 12009 Shatabdi Express DOJ 16-Dec-2026 Coach C4 Seat 21.",
            )
        assertEquals(ReferenceCodeKind.PNR, irctc.referenceCode?.kind)
        assertEquals("8421904412", irctc.referenceCode?.code)
        assertEquals(false, irctc.referenceCode?.isSensitive)

        val flight = extractUtc("IndiGo flight 6E-204 confirmed. Booking Ref: AB12CD.")
        assertEquals(ReferenceCodeKind.PNR, flight.referenceCode?.kind)
        assertEquals("AB12CD", flight.referenceCode?.code)
        assertEquals(false, flight.referenceCode?.isSensitive)

        val allAlphaFlight = extractUtc("Air India e-ticket confirmed. PNR: KLMNPQ.")
        assertEquals(ReferenceCodeKind.PNR, allAlphaFlight.referenceCode?.kind)
        assertEquals("KLMNPQ", allAlphaFlight.referenceCode?.code)

        val courier = extractUtc("Delhivery: Out for delivery. AWB No: 149283746512.")
        assertEquals(ReferenceCodeKind.TRACKING, courier.referenceCode?.kind)
        assertEquals("149283746512", courier.referenceCode?.code)
        assertEquals(false, courier.referenceCode?.isSensitive)

        val upiRrn = extractUtc("Rs. 450.00 debited from A/c XX4821 via UPI Ref No 412345678901.")
        assertEquals(ReferenceCodeKind.UPI_RRN, upiRrn.referenceCode?.kind)
        assertEquals("412345678901", upiRrn.referenceCode?.code)
        assertEquals(true, upiRrn.referenceCode?.isSensitive)

        val insideUrlOnly =
            extractUtc("Track at https://track.example.com/awb-123456789 or https://irctc.co.in/pnr/8421904412")
        assertNull(insideUrlOnly.referenceCode)

        val urlThenValidTracking =
            extractUtc("Track at https://track.example.com/awb-123456789 with AWB: DLH987654321")
        assertEquals(ReferenceCodeKind.TRACKING, urlThenValidTracking.referenceCode?.kind)
        assertEquals("DLH987654321", urlThenValidTracking.referenceCode?.code)

        assertNull(extractUtc("Call +91 98201 44510 or 1800-123-4567 for support.").referenceCode)
        assertNull(extractUtc("Tracking +91 9820144510 or Order 1800-123-4567").referenceCode)
        assertNull(extractUtc("Rs. 12,500.00 debited from A/c XX4821. Avl Bal INR 45,200.50.").referenceCode)
        assertNull(extractUtc("IRCTC: PNR 8421904412 confirmed.", isOtp = true).referenceCode)
        assertNull(extractUtc("IRCTC: PNR 8421904412 confirmed.", isSpam = true).referenceCode)
        assertNull(extractUtc("IRCTC: PNR 8421904412 confirmed.", hasPhishing = true).referenceCode)
    }

    @Test
    fun `incoming PNR bubble renders Copy PNR chip copies clean code and shows inline feedback`() {
        val clipboard = clearClipboard()
        val pnrMessage =
            sampleEvaluatedMessage(
                id = "m-pnr",
                sender = "AD-IRCTCi-T",
                body = "IRCTC: PNR 8421904412 Train No 12009 confirmed.",
            )
        setConversationContent(messages = listOf(pnrMessage))

        waitForTag("copy_reference_code_chip_m-pnr")
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
        assertFalse(clipboard.hasPrimaryClip())

        val chip = composeRule.onNodeWithTag("copy_reference_code_chip_m-pnr")
        chip.assertIsDisplayed()
        chip.assertHeightIsAtLeast(48.dp)
        chip.assertTextEquals("Copy PNR 8421904412")
        chip.performClick()
        composeRule.waitForIdle()
        chip.assertTextEquals("Copied PNR 8421904412")
        assertEquals(
            "8421904412",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
        assertFalse(isPrimaryClipSensitive(clipboard))
    }

    @Test
    fun `incoming tracking bubble renders Copy tracking chip copies clean AWB and shows inline feedback`() {
        val clipboard = clearClipboard()
        val trackingMessage =
            sampleEvaluatedMessage(
                id = "m-track",
                sender = "VM-DLHVRY-S",
                body = "Delhivery: Package out for delivery. AWB No: DLH987654321.",
            )
        setConversationContent(messages = listOf(trackingMessage))

        waitForTag("copy_reference_code_chip_m-track")
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
        assertFalse(clipboard.hasPrimaryClip())

        val chip = composeRule.onNodeWithTag("copy_reference_code_chip_m-track")
        chip.assertIsDisplayed()
        chip.assertHeightIsAtLeast(48.dp)
        chip.assertTextEquals("Copy tracking DLH987654321")
        chip.performClick()
        composeRule.waitForIdle()
        chip.assertTextEquals("Copied tracking DLH987654321")
        assertEquals(
            "DLH987654321",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
        assertFalse(isPrimaryClipSensitive(clipboard))
    }

    @Test
    fun `incoming UPI bubble renders Copy UPI ref chip marks clip sensitive and reports auto-clear feedback`() {
        val clipboard = clearClipboard()
        val feedbackMessages = mutableListOf<String>()
        val upiMessage =
            sampleEvaluatedMessage(
                id = "m-upi",
                sender = "AX-HDFCBK-S",
                body = "Rs. 450 debited from A/c XX4821 via UPI Ref No 412345678901.",
            )
        setConversationContent(
            messages = listOf(upiMessage),
            onShowActionFeedback = { feedbackMessages += it },
        )

        waitForTag("copy_reference_code_chip_m-upi")
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
        assertFalse(clipboard.hasPrimaryClip())

        val chip = composeRule.onNodeWithTag("copy_reference_code_chip_m-upi")
        chip.assertIsDisplayed()
        chip.assertHeightIsAtLeast(48.dp)
        chip.assertTextEquals("Copy UPI ref 412345678901")
        chip.performClick()
        composeRule.waitForIdle()
        chip.assertTextEquals("Copied UPI ref 412345678901")
        assertEquals(
            "412345678901",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
        assertTrue(isPrimaryClipSensitive(clipboard))
        assertEquals(
            listOf("Copied UPI ref. Clipboard clears in 60 seconds."),
            feedbackMessages,
        )
    }

    @Test
    fun `failed reference code copy keeps chip uncopied and reports error feedback`() {
        val feedbackMessages = mutableListOf<String>()
        val pnrMessage =
            sampleEvaluatedMessage(
                id = "m-pnr-fail",
                sender = "AD-IRCTCi-T",
                body = "IRCTC: PNR 8421904412 Train No 12009 confirmed.",
            )
        setConversationContent(
            messages = listOf(pnrMessage),
            onShowActionFeedback = { feedbackMessages += it },
            disableClipboard = true,
        )

        waitForTag("copy_reference_code_chip_m-pnr-fail")
        val chip = composeRule.onNodeWithTag("copy_reference_code_chip_m-pnr-fail")
        chip.assertIsDisplayed()
        chip.assertTextEquals("Copy PNR 8421904412")
        chip.performClick()
        composeRule.waitForIdle()
        chip.assertTextEquals("Copy PNR 8421904412")
        assertEquals(
            listOf("Could not copy to clipboard."),
            feedbackMessages,
        )
    }

    @Test
    fun `OTP phishing and spam messages hide reference code copy chips`() {
        val otpMessage =
            sampleEvaluatedMessage(
                id = "m-otp-ref",
                sender = "VM-HDFCBK-S",
                body = "OTP 482910 for UPI Ref No 412345678901.",
                labels = setOf(MessageLabel.OTP),
            )
        val phishingMessage =
            sampleEvaluatedMessage(
                id = "m-phish-ref",
                sender = "VM-PROMO-P",
                body = "Claim delivery AWB No: DLH987654321 now.",
                phishingBanner =
                    PhishingBanner(
                        ruleId = "phish-promo-2",
                        title = "Possible scam",
                        description = "Promotional sender asking for action.",
                    ),
            )
        setConversationContent(messages = listOf(otpMessage, phishingMessage), isSpamThread = true)

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("copy_reference_code_chip_m-otp-ref").assertDoesNotExist()
        composeRule.onNodeWithTag("copy_reference_code_chip_m-phish-ref").assertDoesNotExist()
    }

    @Test
    fun `reference code chip omits liveRegion and announces copied state via non-interactive sibling`() {
        clearClipboard()
        val pnrMessage =
            sampleEvaluatedMessage(
                id = "m-pnr-a11y",
                sender = "AD-IRCTCi-T",
                body = "IRCTC: PNR 8421904412 Train No 12009 confirmed.",
            )
        setConversationContent(messages = listOf(pnrMessage))

        waitForTag("copy_reference_code_chip_m-pnr-a11y")

        val chip = composeRule.onNodeWithTag("copy_reference_code_chip_m-pnr-a11y")
        chip
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val initialStatus =
            composeRule
                .onNodeWithTag("copy_reference_code_chip_status_m-pnr-a11y", useUnmergedTree = true)
                .assertExists()
                .assertHasNoClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertEquals(
            "",
            initialStatus.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull(),
        )

        chip.performClick()
        composeRule.waitForIdle()

        val copiedStatus =
            composeRule
                .onNodeWithTag("copy_reference_code_chip_status_m-pnr-a11y", useUnmergedTree = true)
                .assertExists()
                .assertHasNoClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertEquals(
            "Copied PNR 8421904412",
            copiedStatus.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull(),
        )
    }

    private fun clearClipboard(): ClipboardManager {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.clearPrimaryClip()
        return clipboard
    }

    private fun isPrimaryClipSensitive(clipboard: ClipboardManager): Boolean =
        clipboard.primaryClip
            ?.description
            ?.extras
            ?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) ?: false

    private fun waitForTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun extractUtc(
        body: String,
        isOtp: Boolean = false,
        isSpam: Boolean = false,
        hasPhishing: Boolean = false,
    ): MessageActionChipCandidates =
        ConversationDateAddressExtractor.extract(
            body = body,
            messageTimestampEpochMs = anchorMillis,
            isOtpMessage = isOtp,
            isSpamThread = isSpam,
            hasPhishingBanner = hasPhishing,
            zoneId = ZoneOffset.UTC,
        )

    private fun setConversationContent(
        messages: List<EvaluatedSmsMessage>,
        isSpamThread: Boolean = false,
        onShowActionFeedback: ((String) -> Unit)? = null,
        disableClipboard: Boolean = false,
    ) {
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                contactDisplayName = "Ananya Sharma",
                contactLookupKey = "lookup-ananya-1",
                isSpamThread = isSpamThread,
                messages = messages,
                outboundMetaByMessageId = emptyMap(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )
        composeRule.setContent {
            val baseContext = LocalContext.current
            val effectiveContext =
                if (disableClipboard) {
                    object : ContextWrapper(baseContext) {
                        override fun getSystemService(name: String): Any? =
                            if (name == Context.CLIPBOARD_SERVICE) null else super.getSystemService(name)
                    }
                } else {
                    baseContext
                }
            CompositionLocalProvider(LocalContext provides effectiveContext) {
                MySmsTheme {
                    Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                        ConversationMoveRuleScreen(
                            state = state,
                            onShowActionFeedback = onShowActionFeedback,
                        )
                    }
                }
            }
        }
    }

    private fun sampleEvaluatedMessage(
        id: String,
        sender: String,
        body: String,
        labels: Set<MessageLabel> = emptySet(),
        phishingBanner: PhishingBanner? = null,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = anchorMillis,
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
                    phishingBanner = phishingBanner,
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
