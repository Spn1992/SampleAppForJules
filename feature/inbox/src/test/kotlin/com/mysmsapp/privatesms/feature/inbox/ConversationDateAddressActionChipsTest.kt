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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

        val calChip = composeRule.onNodeWithTag("add_to_calendar_chip_m-cal-map")
        calChip.assertIsDisplayed()
        calChip.assertHeightIsAtLeast(48.dp)
        calChip.assertContentDescriptionEquals("Add to calendar for 14 Jan 3:30 PM")
        calChip.performClick()

        val startedCalendarIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedCalendarIntent)
        assertEquals(Intent.ACTION_INSERT, startedCalendarIntent.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, startedCalendarIntent.data)

        val mapsChip = composeRule.onNodeWithTag("open_in_maps_chip_m-cal-map")
        mapsChip.assertIsDisplayed()
        mapsChip.assertHeightIsAtLeast(48.dp)
        mapsChip.assertContentDescriptionEquals("Open 42 MG Road, Bengaluru 560001 in Maps")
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

        composeRule.onNodeWithTag("add_to_calendar_chip_m-otp").assertDoesNotExist()
        composeRule.onNodeWithTag("open_in_maps_chip_m-otp").assertDoesNotExist()
        composeRule.onNodeWithTag("add_to_calendar_chip_m-phish").assertDoesNotExist()
        composeRule.onNodeWithTag("open_in_maps_chip_m-phish").assertDoesNotExist()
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
