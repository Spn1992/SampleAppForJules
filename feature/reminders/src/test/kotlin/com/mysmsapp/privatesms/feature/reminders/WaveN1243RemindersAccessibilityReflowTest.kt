package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h1200dp-xxhdpi")
class WaveN1243RemindersAccessibilityReflowTest {
    private val zoneId: ZoneId = ZoneId.of("Asia/Kolkata")
    private val fixedNowMillis: Long = epochMillis(2026, 5, 15, 10, 0)

    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = app.packageName
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
                Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun calendarAgendaHeader_exposesHeadingAndPoliteLiveRegion() {
        val month =
            RemindersCalendarCalculator.buildCalendarMonth(
                reminders = listOf(sampleActiveReminder(id = "bill-1", day = 10, isOverdue = true)),
                displayedYearMonth = null,
                selectedDate = LocalDate.of(2026, 5, 10),
                referenceTimeMillis = fixedNowMillis,
                zoneId = zoneId,
                locale = Locale.US,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersCalendarAgendaHeader(
                    calendarMonth = month,
                    onClearSelectedDate = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersCalendarTestTags.CALENDAR_AGENDA_HEADER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun reminderEditorBottomSheet_previewTextUsesPoliteLiveRegionWhilePastTimeErrorRemainsAssertive() {
        val eventIn30Min = fixedNowMillis + 30L * 60_000L

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit reminder",
                    initialTitle = "Pay bill",
                    initialType = ReminderType.BILL,
                    initialEventEpochMillis = eventIn30Min,
                    initialAlertOffsetsMillis = listOf(0L),
                    nowProvider = { fixedNowMillis },
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("new_reminder_alert_offset_1h").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_alert_offset_at_event").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("new_reminder_trigger_preview")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag("new_reminder_past_time_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }

    @Test
    fun calendarDayIndicator_reflowsMultiDigitCountWithoutClippingAt320dpAnd200PercentFontScale() {
        val overdueReminders =
            (1..12).map { index ->
                sampleActiveReminder(id = "overdue-$index", day = 10, isOverdue = true)
            }
        val state = RemindersUiState(isLoading = false, activeReminders = overdueReminders)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).testTag("calendar_reflow_root")) {
                        RemindersScreen(
                            state = state,
                            currentTimeMillisProvider = { fixedNowMillis },
                            zoneIdProvider = { zoneId },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        composeRule.waitForIdle()

        val cellTag = RemindersCalendarTestTags.dayCellTag(LocalDate.of(2026, 5, 10))
        val cellBounds =
            composeRule
                .onNodeWithTag(cellTag)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val badgeBounds =
            composeRule
                .onNodeWithText("!12", useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue(
            "Expected multi-digit day badge to stay within day cell bounds ($badgeBounds vs $cellBounds)",
            badgeBounds.left >= cellBounds.left - 1f &&
                badgeBounds.right <= cellBounds.right + 1f &&
                badgeBounds.bottom <= cellBounds.bottom + 1f,
        )
    }

    @Test
    fun completedHeader_reflowsAt320dpAnd200PercentFontScalePreservingHeadingAndTouchTarget() {
        val state =
            RemindersUiState(
                isLoading = false,
                completedReminders =
                    listOf(
                        ReminderCardUiModel(
                            reminderId = "done-1",
                            reminderType = ReminderType.BILL,
                            title = "Water Bill",
                            subtitle = "BWSSB",
                            scheduleSummary = "05 May",
                            eventEpochMillis = epochMillis(2026, 5, 5, 9, 0),
                        ),
                    ),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).testTag("completed_reflow_root")) {
                        RemindersScreen(
                            state = state,
                            currentTimeMillisProvider = { fixedNowMillis },
                            zoneIdProvider = { zoneId },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("reminders_filter_COMPLETED"))
        composeRule.onNodeWithTag("reminders_filter_COMPLETED").performClick()
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag(RemindersTestTags.COMPLETED_SECTION_HEADER))
        composeRule.waitForIdle()

        val container = composeRule.onNodeWithTag("completed_reflow_root").fetchSemanticsNode().boundsInRoot
        val headerBounds =
            composeRule
                .onNodeWithTag(RemindersTestTags.COMPLETED_SECTION_HEADER)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                .fetchSemanticsNode()
                .boundsInRoot
        val clearBounds =
            composeRule
                .onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue("Header must stay within 320dp ($headerBounds vs $container)", headerBounds.right <= container.right + 1f)
        assertTrue("Clear button must stay within 320dp ($clearBounds vs $container)", clearBounds.right <= container.right + 1f)
        assertTrue(
            "Expected Clear button not to overlap header ($clearBounds vs $headerBounds)",
            clearBounds.top >= headerBounds.bottom - 1f || clearBounds.left >= headerBounds.right - 1f,
        )
    }

    @Test
    fun autoPayNoticeCard_reflowsAmountBelowMetadataAt320dpAnd200PercentFontScaleWithoutBadgeOverlap() {
        val amountPaise = 12_345_678L
        val formattedAmount = InrCurrencyFormatter.formatRupeesFromPaise(amountPaise)
        val notice =
            SmartReminderItem(
                reminderId = "ap-reflow",
                sourceSmsId = "sms-ap-reflow",
                linkedTransactionId = "txn-reflow",
                title = "Broadband & Streaming Family Bundle AutoPay",
                provider = "HDFC Bank",
                amountPaise = amountPaise,
                dueAtEpochMillis = epochMillis(2026, 5, 16, 9, 0),
                umnOrMandateRef = "UMN20260516001234",
                accountLast4 = "4321",
                state = ReminderLifecycleState.ACTIVE,
            )
        val state = RemindersUiState(isLoading = false, autoPayNotices = listOf(notice))

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).testTag("autopay_reflow_root")) {
                        RemindersScreen(
                            state = state,
                            currentTimeMillisProvider = { fixedNowMillis },
                            zoneIdProvider = { zoneId },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("autopay_notice_ap-reflow"))
        composeRule.waitForIdle()

        val container = composeRule.onNodeWithTag("autopay_reflow_root").fetchSemanticsNode().boundsInRoot
        val badgeBounds =
            composeRule
                .onNodeWithText("Upcoming 24h Notice", useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val amountBounds =
            composeRule
                .onNodeWithText(formattedAmount, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue("Badge must stay within 320dp ($badgeBounds vs $container)", badgeBounds.right <= container.right + 1f)
        assertTrue("Amount must stay within 320dp ($amountBounds vs $container)", amountBounds.right <= container.right + 1f)
        assertTrue(
            "Expected amount to wrap below status badge without overlap ($amountBounds vs $badgeBounds)",
            amountBounds.top >= badgeBounds.bottom - 1f,
        )
    }

    private fun sampleActiveReminder(
        id: String,
        day: Int,
        isOverdue: Boolean,
    ): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = id,
            reminderType = ReminderType.BILL,
            title = "Electricity Bill $id",
            subtitle = "BESCOM",
            scheduleSummary = "$day May",
            eventEpochMillis = epochMillis(2026, 5, day, 9, 0),
            isOverdue = isOverdue,
        )

    private fun epochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zoneId).toInstant().toEpochMilli()
}
