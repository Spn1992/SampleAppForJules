@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.inbox

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.CalendarContract
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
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
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationDateAddressActionChipsTest {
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
    fun `extracts explicit alpha ISO and relative date-time candidates`() {
        val expectedJan14Start =
            LocalDateTime
                .of(2026, 1, 14, 15, 30)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()

        val alphaDateTime = extractUtc("Meet on 14 Jan at 3:30 PM")
        assertNotNull(alphaDateTime.calendarEvent)
        assertEquals(expectedJan14Start, alphaDateTime.calendarEvent?.startEpochMillis)
        assertEquals(expectedJan14Start + 3_600_000L, alphaDateTime.calendarEvent?.endEpochMillis)
        assertNull(alphaDateTime.streetAddress)

        val isoDateTime = extractUtc("Dentist appointment 2026-01-14 15:30")
        assertNotNull(isoDateTime.calendarEvent)
        assertEquals(expectedJan14Start, isoDateTime.calendarEvent?.startEpochMillis)
        assertEquals(expectedJan14Start + 3_600_000L, isoDateTime.calendarEvent?.endEpochMillis)

        val relativeDateTime = extractUtc("Call tomorrow at 4:15 PM")
        val expectedRelativeStart =
            LocalDateTime
                .of(2026, 1, 11, 16, 15)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        assertNotNull(relativeDateTime.calendarEvent)
        assertEquals(expectedRelativeStart, relativeDateTime.calendarEvent?.startEpochMillis)
    }

    @Test
    fun `extracts street addresses combined messages and ignores casual chat`() {
        val bakerStreet = extractUtc("See you at 221B Baker Street")
        assertNull(bakerStreet.calendarEvent)
        assertEquals("221B Baker Street", bakerStreet.streetAddress?.query)

        val combined = extractUtc("Meet at 42 MG Road, Bengaluru 560001 on 14 Jan at 3:30 PM")
        assertNotNull(combined.calendarEvent)
        assertEquals("42 MG Road, Bengaluru 560001", combined.streetAddress?.query)

        val casualChat = extractUtc("Hi! Are we still on for lunch today? On my way!")
        assertTrue(casualChat.isEmpty)

        val currencyFalsePositive = extractUtc("Paid Rs. 500 Road tax")
        assertTrue(currencyFalsePositive.isEmpty)
    }

    @Test
    fun `suppresses OTP spam phishing and link-overlapping spans`() {
        val actionableBody = "Meet at 42 MG Road, Bengaluru 560001 on 14 Jan at 3:30 PM"

        assertTrue(extractUtc(actionableBody, isOtp = true).isEmpty)
        assertTrue(extractUtc(actionableBody, isSpam = true).isEmpty)
        assertTrue(extractUtc(actionableBody, hasPhishing = true).isEmpty)

        val overlappingLinks =
            extractUtc(
                "Check https://example.com/2026-01-14/event or call +91 98201 44510 or email 42road@example.org",
            )
        assertTrue(overlappingLinks.isEmpty)
    }

    @Test
    fun `skips dates overlapping links and extracts later valid dates with preserved matchedText`() {
        val expectedJan18Start =
            LocalDateTime
                .of(2026, 1, 18, 15, 30)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()

        val isoAfterLink =
            extractUtc(
                "Agenda https://example.com/2026-01-14/event moved to 2026-01-18 15:30",
            )
        assertNotNull(isoAfterLink.calendarEvent)
        assertEquals(expectedJan18Start, isoAfterLink.calendarEvent?.startEpochMillis)
        assertEquals("2026-01-18 15:30", isoAfterLink.calendarEvent?.matchedText)

        val dmyAfterLink =
            extractUtc(
                "Details https://example.com/14-01-2026/agenda confirmed for 18/01/2026 at 3:30 PM",
            )
        assertNotNull(dmyAfterLink.calendarEvent)
        assertEquals(expectedJan18Start, dmyAfterLink.calendarEvent?.startEpochMillis)
        assertEquals("18/01/2026 3:30 PM", dmyAfterLink.calendarEvent?.matchedText)
    }

    @Test
    fun `recovers past invalid calendar dates to match later valid dates across formats`() {
        val expectedJan14Start =
            LocalDateTime
                .of(2026, 1, 14, 15, 30)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()

        val isoRecovery = extractUtc("Invalid 2026-02-30 rescheduled to 2026-01-14 15:30")
        assertNotNull(isoRecovery.calendarEvent)
        assertEquals(expectedJan14Start, isoRecovery.calendarEvent?.startEpochMillis)
        assertEquals("2026-01-14 15:30", isoRecovery.calendarEvent?.matchedText)

        val dmyNumericRecovery = extractUtc("Invalid 31/02/2026 rescheduled to 14/01/2026 at 3:30 PM")
        assertNotNull(dmyNumericRecovery.calendarEvent)
        assertEquals(expectedJan14Start, dmyNumericRecovery.calendarEvent?.startEpochMillis)
        assertEquals("14/01/2026 3:30 PM", dmyNumericRecovery.calendarEvent?.matchedText)

        val alphaDmyRecovery = extractUtc("Invalid 31 Feb 2026 rescheduled to 14 Jan at 3:30 PM")
        assertNotNull(alphaDmyRecovery.calendarEvent)
        assertEquals(expectedJan14Start, alphaDmyRecovery.calendarEvent?.startEpochMillis)
        assertEquals("14 Jan 3:30 PM", alphaDmyRecovery.calendarEvent?.matchedText)

        val alphaMdyRecovery = extractUtc("Invalid Feb 31, 2026 rescheduled to Jan 14 at 3:30 PM")
        assertNotNull(alphaMdyRecovery.calendarEvent)
        assertEquals(expectedJan14Start, alphaMdyRecovery.calendarEvent?.startEpochMillis)
        assertEquals("Jan 14 3:30 PM", alphaMdyRecovery.calendarEvent?.matchedText)
    }

    @Test
    fun `Calendar and Maps intent launchers populate expected extras and handle missing apps safely`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val event =
            ExtractedCalendarEvent(
                startEpochMillis = 1_768_404_600_000L,
                endEpochMillis = 1_768_408_200_000L,
                title = "Team Sync",
                description = "Meet on 14 Jan at 3:30 PM",
                matchedText = "14 Jan 3:30 PM",
            )

        val calendarIntent = createAddToCalendarIntent(appContext, event)
        assertEquals(Intent.ACTION_INSERT, calendarIntent.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, calendarIntent.data)
        assertEquals("Team Sync", calendarIntent.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals("Meet on 14 Jan at 3:30 PM", calendarIntent.getStringExtra(CalendarContract.Events.DESCRIPTION))
        assertEquals(1_768_404_600_000L, calendarIntent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
        assertEquals(1_768_408_200_000L, calendarIntent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L))

        val mapsIntent = createOpenInMapsIntent(appContext, "42 MG Road, Bengaluru 560001")
        assertEquals(Intent.ACTION_VIEW, mapsIntent.action)
        assertEquals(
            Uri.parse("geo:0,0?q=${Uri.encode("42 MG Road, Bengaluru 560001")}"),
            mapsIntent.data,
        )

        val missingHandlerContext =
            object : ContextWrapper(appContext) {
                override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No handler")
            }
        assertEquals(
            appContext.getString(R.string.inbox_intent_error_no_calendar),
            launchAddToCalendarIntent(missingHandlerContext, event),
        )
        assertEquals(
            appContext.getString(R.string.inbox_intent_error_no_maps),
            launchOpenInMapsIntent(missingHandlerContext, "221B Baker Street"),
        )
    }

    @Test
    fun `incoming bubble displays accessible Calendar and Maps chips and fires intents`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val incomingMessage =
            sampleEvaluatedMessage(
                id = "m-cal-map",
                sender = "+919820144510",
                body = "Meet at 42 MG Road, Bengaluru 560001 on 14 Jan at 3:30 PM",
            )
        setConversationContent(messages = listOf(incomingMessage))

        waitForTag("add_to_calendar_chip_m-cal-map")
        val calChip = composeRule.onNodeWithTag("add_to_calendar_chip_m-cal-map")
        calChip.assertIsDisplayed()
        calChip.assertHeightIsAtLeast(48.dp)
        calChip.assertContentDescriptionEquals("Add to calendar for 14 Jan 3:30 PM")
        calChip.performClick()

        val startedCalendarIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedCalendarIntent)
        assertEquals(Intent.ACTION_INSERT, startedCalendarIntent.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, startedCalendarIntent.data)

        waitForTag("open_in_maps_chip_m-cal-map")
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
        val mapsChip = composeRule.onNodeWithTag("open_in_maps_chip_m-cal-map")
        mapsChip.assertIsDisplayed()
        mapsChip.assertHeightIsAtLeast(48.dp)
        mapsChip.assertContentDescriptionEquals("Open in Maps, 42 MG Road, Bengaluru 560001")
        mapsChip.performClick()

        val startedMapsIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedMapsIntent)
        assertEquals(Intent.ACTION_VIEW, startedMapsIntent.action)
        assertEquals(
            Uri.parse("geo:0,0?q=${Uri.encode("42 MG Road, Bengaluru 560001")}"),
            startedMapsIntent.data,
        )
    }

    @Test
    fun `outgoing bubble displays accessible Maps chip and fires encoded geo intent`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val outgoingMessage =
            sampleEvaluatedMessage(
                id = "m-out-map",
                sender = "+919820144510",
                body = "Heading to 221B Baker Street",
            )
        setConversationContent(
            messages = listOf(outgoingMessage),
            outboundMeta =
                mapOf(
                    "m-out-map" to
                        OutboundMessageMeta(
                            providerUri = "content://sms/901",
                            status = OutboundMessageStatus.SENT,
                        ),
                ),
        )

        waitForTag("open_in_maps_chip_m-out-map")
        val outboundMapsChip = composeRule.onNodeWithTag("open_in_maps_chip_m-out-map")
        outboundMapsChip.assertIsDisplayed()
        outboundMapsChip.assertHeightIsAtLeast(48.dp)
        outboundMapsChip.performClick()

        val startedOutboundMapsIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedOutboundMapsIntent)
        assertEquals(
            Uri.parse("geo:0,0?q=${Uri.encode("221B Baker Street")}"),
            startedOutboundMapsIntent.data,
        )
    }

    @Test
    fun `OTP phishing and spam messages hide Calendar and Maps action chips`() {
        val otpMessage =
            sampleEvaluatedMessage(
                id = "m-otp",
                sender = "VM-HDFCBK-S",
                body = "OTP 482910 for 42 MG Road, Bengaluru 560001 on 14 Jan at 3:30 PM",
                labels = setOf(MessageLabel.OTP),
            )
        val phishingMessage =
            sampleEvaluatedMessage(
                id = "m-phish",
                sender = "VM-PROMO-P",
                body = "Claim prize at 221B Baker Street on 2026-01-14 15:30",
                phishingBanner =
                    PhishingBanner(
                        ruleId = "phish-promo-1",
                        title = "Possible scam",
                        description = "Promotional sender asking for action.",
                    ),
            )
        setConversationContent(messages = listOf(otpMessage, phishingMessage), isSpamThread = true)

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_to_calendar_chip_m-otp").assertDoesNotExist()
        composeRule.onNodeWithTag("open_in_maps_chip_m-otp").assertDoesNotExist()
        composeRule.onNodeWithTag("add_to_calendar_chip_m-phish").assertDoesNotExist()
        composeRule.onNodeWithTag("open_in_maps_chip_m-phish").assertDoesNotExist()
    }

    @Test
    fun `LRU cache returns warm hits and isolates entries by timezone title timestamp and suppression`() {
        val body = "Meet at 42 MG Road, Bengaluru 560001 on 14 Jan at 3:30 PM"
        val utc = ZoneOffset.UTC
        val ist = ZoneId.of("Asia/Kolkata")

        assertNull(lookupCached(body = body, defaultTitle = "Default title", zoneId = utc))

        val extractedUtc =
            ConversationDateAddressExtractor.extract(
                body = body,
                messageTimestampEpochMs = anchorMillis,
                isOtpMessage = false,
                isSpamThread = false,
                hasPhishingBanner = false,
                defaultEventTitle = "Default title",
                zoneId = utc,
            )
        assertEquals(extractedUtc, lookupCached(body = body, defaultTitle = "Default title", zoneId = utc))

        assertNull(lookupCached(body = body, defaultTitle = "Default title", zoneId = ist))
        assertNull(lookupCached(body = body, defaultTitle = "Localized title", zoneId = utc))
        assertNull(
            lookupCached(
                body = body,
                timestampEpochMs = anchorMillis + 86_400_000L,
                defaultTitle = "Default title",
                zoneId = utc,
            ),
        )

        val extractedIst =
            ConversationDateAddressExtractor.extract(
                body = body,
                messageTimestampEpochMs = anchorMillis,
                isOtpMessage = false,
                isSpamThread = false,
                hasPhishingBanner = false,
                defaultEventTitle = "Default title",
                zoneId = ist,
            )
        assertNotEquals(
            extractedUtc.calendarEvent?.startEpochMillis,
            extractedIst.calendarEvent?.startEpochMillis,
        )

        val suppressedCached = lookupCached(body = body, isOtp = true, defaultTitle = "Default title", zoneId = utc)
        assertNotNull(suppressedCached)
        assertTrue(suppressedCached!!.isEmpty)
    }

    private fun lookupCached(
        body: String,
        timestampEpochMs: Long = anchorMillis,
        isOtp: Boolean = false,
        defaultTitle: String = "Message event",
        zoneId: ZoneId = ZoneOffset.UTC,
    ): MessageActionChipCandidates? =
        ConversationDateAddressExtractor.lookupCached(
            body = body,
            messageTimestampEpochMs = timestampEpochMs,
            isOtpMessage = isOtp,
            isSpamThread = false,
            hasPhishingBanner = false,
            defaultEventTitle = defaultTitle,
            zoneId = zoneId,
        )

    @Test
    fun `digit-free fast path matches empty extraction across casual chat relative dates and street nouns`() {
        val digitFreeSamples =
            listOf(
                "",
                "   ",
                "Hey, are we still on for lunch today?",
                "Let's catch up tomorrow or next Friday evening!",
                "Turn left on Baker Street near Main Road Plaza",
                "Visit https://example.com/calendar or email hello@example.org",
            )
        for (sample in digitFreeSamples) {
            val cached =
                ConversationDateAddressExtractor.lookupCached(
                    body = sample,
                    messageTimestampEpochMs = anchorMillis,
                    isOtpMessage = false,
                    isSpamThread = false,
                    hasPhishingBanner = false,
                    zoneId = ZoneOffset.UTC,
                )
            assertNotNull("Digit-free sample should bypass synchronously: $sample", cached)
            assertTrue("Digit-free sample should yield empty candidates: $sample", cached!!.isEmpty)

            val extracted = extractUtc(sample)
            assertEquals(cached, extracted)
        }
    }

    @Test
    fun `async produceState renders chips from cold cache and populates cache for scroll re-entry`() {
        val body = "Team sync at 42   MG   Road, Bengaluru 560001 on 14 Jan at 3:30 PM"
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val defaultTitle = appContext.getString(R.string.inbox_calendar_event_default_title)
        val systemZone = ZoneId.systemDefault()

        assertNull(
            ConversationDateAddressExtractor.lookupCached(
                body = body,
                messageTimestampEpochMs = anchorMillis,
                isOtpMessage = false,
                isSpamThread = false,
                hasPhishingBanner = false,
                defaultEventTitle = defaultTitle,
                zoneId = systemZone,
            ),
        )

        val incomingMessage =
            sampleEvaluatedMessage(
                id = "m-async-cold",
                sender = "+919820144510",
                body = body,
            )
        setConversationContent(messages = listOf(incomingMessage))

        waitForTag("add_to_calendar_chip_m-async-cold")
        waitForTag("open_in_maps_chip_m-async-cold")
        composeRule.onNodeWithTag("add_to_calendar_chip_m-async-cold").assertIsDisplayed()
        composeRule.onNodeWithTag("open_in_maps_chip_m-async-cold").assertIsDisplayed()

        val warmed =
            ConversationDateAddressExtractor.lookupCached(
                body = body,
                messageTimestampEpochMs = anchorMillis,
                isOtpMessage = false,
                isSpamThread = false,
                hasPhishingBanner = false,
                defaultEventTitle = defaultTitle,
                zoneId = systemZone,
            )
        assertNotNull(warmed)
        assertNotNull(warmed?.calendarEvent)
        assertEquals("42 MG Road, Bengaluru 560001", warmed?.streetAddress?.query)
    }

    @Test
    fun `benchmark warm cached lookup is faster than cold regex extraction across conversation batch`() {
        val batch =
            List(60) { index ->
                when (index % 3) {
                    0 -> "Hey! Are we still on for coffee tomorrow after standup? #$index".replace("#$index", "soon")
                    1 -> "Meet at ${100 + index} MG   Road, Bengaluru 560001 on 14 Jan at 3:30 PM"
                    else -> "Dentist appointment 2026-01-${(index % 20) + 10} 15:30 near ${10 + index} Baker Street"
                }
            }
        val iterations = 40

        // Warm up JIT before measuring
        batch.forEach { extractUtc(it) }

        val coldResults = mutableListOf<MessageActionChipCandidates>()
        val coldStartNanos = System.nanoTime()
        repeat(iterations) { iteration ->
            ConversationDateAddressExtractor.clearCacheForTesting()
            batch.forEach { body ->
                val result = extractUtc(body)
                if (iteration == 0) coldResults.add(result)
            }
        }
        val coldElapsedNanos = System.nanoTime() - coldStartNanos

        // Cache is now warm from the final cold iteration; measure synchronous scroll re-entry lookups
        val warmResults = mutableListOf<MessageActionChipCandidates>()
        val warmStartNanos = System.nanoTime()
        repeat(iterations) { iteration ->
            batch.forEach { body ->
                val cached =
                    ConversationDateAddressExtractor.lookupCached(
                        body = body,
                        messageTimestampEpochMs = anchorMillis,
                        isOtpMessage = false,
                        isSpamThread = false,
                        hasPhishingBanner = false,
                        zoneId = ZoneOffset.UTC,
                    )
                assertNotNull(cached)
                if (iteration == 0) warmResults.add(cached!!)
            }
        }
        val warmElapsedNanos = System.nanoTime() - warmStartNanos

        assertEquals(coldResults, warmResults)
        assertTrue(
            "Expected warm cached lookups (${warmElapsedNanos}ns) to be faster than cold extraction (${coldElapsedNanos}ns)",
            warmElapsedNanos < coldElapsedNanos,
        )
    }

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
        outboundMeta: Map<String, OutboundMessageMeta> = emptyMap(),
        isSpamThread: Boolean = false,
    ) {
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                contactDisplayName = "Ananya Sharma",
                contactLookupKey = "lookup-ananya-1",
                isSpamThread = isSpamThread,
                messages = messages,
                outboundMetaByMessageId = outboundMeta,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(state = state)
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
