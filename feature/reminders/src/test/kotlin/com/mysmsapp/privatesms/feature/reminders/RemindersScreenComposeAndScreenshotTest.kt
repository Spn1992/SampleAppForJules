package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class RemindersScreenComposeAndScreenshotTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
                Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun remindersScreen_surfacesExactAlarmBanner_perSegmentRetryControls_andDirectBootHydratedCards() {
        var allowExactClicked = 0
        var retriedSmsUuid: String? = null
        var editOrCancelSmsUuid: String? = null

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersTestFixtures.previewMockupState(),
                    onAllowExactTimingClick = { allowExactClicked++ },
                    onRetryFailedSmsPartsClick = { retriedSmsUuid = it },
                    onEditOrCancelSmsClick = { editOrCancelSmsUuid = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("Reminders")[0].assertIsDisplayed()
        composeRule.onNodeWithText("Exact timing paused").assertIsDisplayed()
        composeRule.onNodeWithText("Allow Exact Timing").assertIsDisplayed()
        composeRule.onNodeWithText("Locked-reboot ready", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Scheduled SMS needs attention (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Part 3 of 3: Failed (No mobile service)").assertIsDisplayed()
        composeRule.onNodeWithText("Retry 1 Failed Part").assertIsDisplayed()

        // Verify touch targets >= 48.dp
        val allowBounds = composeRule.onNodeWithTag("allow_exact_timing_button").fetchSemanticsNode().boundsInRoot
        val allowHeightDp = with(composeRule.density) { allowBounds.height.toDp() }
        assertTrue("Allow Exact Timing button height ($allowHeightDp) must be >= 48.dp", allowHeightDp >= 48.dp)

        val retryTag = "retry_failed_parts_button_11111111-2222-4333-8444-555555555555"
        val retryBounds = composeRule.onNodeWithTag(retryTag).fetchSemanticsNode().boundsInRoot
        val retryHeightDp = with(composeRule.density) { retryBounds.height.toDp() }
        assertTrue("Retry Failed Parts button height ($retryHeightDp) must be >= 48.dp", retryHeightDp >= 48.dp)

        val screenshotFile = File("/tmp/reminders_screen_exact_alarm.png")
        saveAllRootViewsScreenshot(screenshotFile)
        assertTrue("Reminders screenshot must be non-empty", screenshotFile.length() > 1024)

        composeRule.onNodeWithTag("allow_exact_timing_button").performClick()
        composeRule.onNodeWithTag(retryTag).performClick()
        composeRule.onNodeWithTag("edit_or_cancel_button_11111111-2222-4333-8444-555555555555").performClick()
        composeRule.waitForIdle()

        assertEquals(1, allowExactClicked)
        assertEquals("11111111-2222-4333-8444-555555555555", retriedSmsUuid)
        assertEquals("11111111-2222-4333-8444-555555555555", editOrCancelSmsUuid)
    }

    @Test
    fun remindersScreen_displaysAutoPayNotices_andAllowsCreatingNewDirectBootReminder() {
        var openedSmsId: String? = null
        var createdTitle: String? = null
        var createdType: ReminderType? = null

        val autoPay =
            SmartReminderItem(
                reminderId = "autopay_1",
                sourceSmsId = "sms_9001",
                linkedTransactionId = "txn_9001",
                title = "Netflix AutoPay",
                provider = "HDFC Bank",
                accountLast4 = "4321",
                amountPaise = 64_900L,
                dueAtEpochMillis = 1_765_000_000_000L,
                state = ReminderLifecycleState.ACTIVE,
                umnOrMandateRef = "UMN98765",
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            canScheduleExactAlarms = true,
                            isDirectBootReady = true,
                            autoPayNotices = listOf(autoPay),
                        ),
                    onOpenSourceSms = { openedSmsId = it },
                    onCreateReminder = { title, type, _, _ ->
                        createdTitle = title
                        createdType = type
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("RBI AutoPay Notices (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Netflix AutoPay").assertIsDisplayed()
        composeRule.onNodeWithText("Upcoming 24h Notice").assertIsDisplayed()
        composeRule.onNodeWithText("₹649").assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.CAPABILITY_NOTICE).assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersTestTags.FILTER_CHIPS_ROW).assertIsDisplayed()

        composeRule.onNodeWithTag("autopay_notice_autopay_1").performClick()
        composeRule.waitForIdle()
        assertEquals("sms_9001", openedSmsId)

        // Open New Reminder creation sheet and save a Bill reminder
        composeRule.onNodeWithTag("reminders_new_reminder_fab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("new_reminder_title_input").performTextInput("Pay broadband bill")
        composeRule.onNodeWithTag("new_reminder_type_BILL").performClick()
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()

        assertEquals("Pay broadband bill", createdTitle)
        assertEquals(ReminderType.BILL, createdType)
    }

    @Test
    fun remindersScreen_exposesHeadingSemanticsOnTitleOnly() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(),
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Reminders")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("No upcoming reminders")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
    }

    @Test
    fun remindersScreen_supportsCategoryFilters_suggestedConfirmDismiss_smartAssist_andCardControls() {
        var confirmedId: String? = null
        var dismissedId: String? = null
        var snoozedId: String? = null
        var editedTitle: String? = null
        var openedSmsId: String? = null
        var smartAssistUrl: String? = null
        var sharedBillTitle: String? = null
        var calendarTitle: String? = null

        val trainId = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb"
        val billId = "cccccccc-2222-4333-8444-dddddddddddd"
        val suggestedId = "99999999-1111-4222-8333-eeeeeeeeeeee"

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = buildSmartAssistTestState(suggestedId, trainId, billId),
                    onConfirmSuggestedReminderClick = { confirmedId = it },
                    onDismissSuggestedReminderClick = { dismissedId = it },
                    onSnoozeReminderClick = { snoozedId = it },
                    onEditReminderClick = { _, title, _, _ -> editedTitle = title },
                    onOpenSourceSms = { openedSmsId = it },
                    onSmartAssistActionClick = { smartAssistUrl = it.url },
                    onShareBillClick = { sharedBillTitle = it.title },
                    onAddToCalendarClick = { calendarTitle = it.title },
                )
            }
        }
        composeRule.waitForIdle()

        val screenshotFile = File("/tmp/reminders_screen_smart_assist.png")
        saveAllRootViewsScreenshot(screenshotFile)
        assertTrue("Smart Assist Reminders screenshot must be non-empty", screenshotFile.length() > 1024)

        composeRule.onNodeWithTag(RemindersTestTags.SUGGESTED_SECTION_HEADER).assertIsDisplayed()
        composeRule.onNodeWithTag("suggested_confirm_$suggestedId").performClick()
        composeRule.onNodeWithTag("suggested_dismiss_$suggestedId").performClick()
        composeRule.onNodeWithTag("reminders_filter_TRAVEL").performClick()
        composeRule.onNodeWithTag("smart_assist_pnr_status_$trainId").performClick()
        composeRule.onNodeWithTag("reminder_snooze_$trainId").performClick()
        composeRule.onNodeWithTag("snooze_option_1h").performClick()
        composeRule.onNodeWithTag("reminder_more_$trainId").performClick()
        composeRule.onNodeWithTag("reminder_view_sms_$trainId").performClick()
        composeRule.onNodeWithTag("reminder_more_$trainId").performClick()
        composeRule.onNodeWithTag("reminder_add_calendar_$trainId").performClick()
        composeRule.onNodeWithTag("reminders_filter_BILLS").performClick()
        composeRule.onNodeWithTag("reminder_more_$billId").performClick()
        composeRule.onNodeWithTag("reminder_share_bill_$billId").performClick()
        composeRule.onNodeWithTag("reminder_more_$billId").performClick()
        composeRule.onNodeWithTag("reminder_edit_$billId").performClick()
        composeRule.onNodeWithTag("new_reminder_title_input").performTextReplacement("BESCOM Electricity Bill - Home")
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()

        assertEquals(suggestedId, confirmedId)
        assertEquals(suggestedId, dismissedId)
        assertEquals(SmartAssistActionHelper.URL_IRCTC_PNR_STATUS, smartAssistUrl)
        assertEquals(trainId, snoozedId)
        assertEquals("sms:502", openedSmsId)
        assertEquals("Shatabdi Express 12009 · Mumbai Central", calendarTitle)
        assertEquals("BESCOM Electricity Bill", sharedBillTitle)
        assertEquals("BESCOM Electricity Bill - Home", editedTitle)
    }

    @Test
    fun remindersScreen_showsLockedNoticeInsteadOfAutoPayCards_whileKeepingNonFinancialReminders() {
        val billId = "cccccccc-2222-4333-8444-dddddddddddd"
        val autoPay =
            SmartReminderItem(
                reminderId = "autopay_locked_1",
                sourceSmsId = "sms_9001",
                linkedTransactionId = "txn_9001",
                title = "Netflix AutoPay",
                provider = "HDFC Bank",
                accountLast4 = "4821",
                amountPaise = 64_900L,
                dueAtEpochMillis = 1_765_844_100_000L,
                state = ReminderLifecycleState.ACTIVE,
                umnOrMandateRef = "UMN98765",
            )
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            isFinanceLocked = true,
                            autoPayNotices = listOf(autoPay),
                            activeReminders =
                                listOf(
                                    ReminderCardUiModel(
                                        reminderId = billId,
                                        reminderType = ReminderType.BILL,
                                        title = "BESCOM Electricity Bill",
                                        subtitle = "Due Dec 15 · Auto-extracted locally",
                                        scheduleSummary = "Dec 15, 9:00 AM · Exact alarm",
                                        providerName = "BESCOM",
                                        amountPaise = 184_000L,
                                        eventEpochMillis = 1_765_942_200_000L,
                                        sourceMessageId = 503L,
                                    ),
                                ),
                        ),
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.AUTOPAY_LOCKED_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithText("AutoPay notices hidden").assertIsDisplayed()
        composeRule.onNodeWithText("BESCOM Electricity Bill").assertIsDisplayed()
        composeRule.onNodeWithText("Netflix AutoPay").assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersTestTags.EMPTY_STATE).assertDoesNotExist()

        val screenshotFile = File("/tmp/reminders_screen_finance_locked.png")
        saveAllRootViewsScreenshot(screenshotFile)
        assertTrue("Locked Reminders screenshot must be non-empty", screenshotFile.length() > 1024)
    }

    @Test
    fun remindersScreen_supportsSearchFieldClearButton_andNoMatchesEmptyState() {
        var latestQuery = ""
        val trainId = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb"
        val billId = "cccccccc-2222-4333-8444-dddddddddddd"
        val suggestedId = "99999999-1111-4222-8333-eeeeeeeeeeee"

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        buildSmartAssistTestState(suggestedId, trainId, billId).copy(
                            searchQuery = "BESCOM",
                            suggestedReminders = emptyList(),
                            activeReminders = listOf(buildSampleActiveCards(trainId, billId)[1]),
                            autoPayNotices = emptyList(),
                        ),
                    onSearchQueryChange = { latestQuery = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_INPUT).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_CLEAR_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithText("BESCOM Electricity Bill").assertIsDisplayed()

        val searchScreenshot = File("/tmp/reminders_search_and_filter.png")
        saveAllRootViewsScreenshot(searchScreenshot)
        assertTrue("Search Reminders screenshot must be non-empty", searchScreenshot.length() > 1024)

        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_CLEAR_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals("", latestQuery)
    }

    @Test
    fun remindersScreen_showsNoSearchMatchesEmptyState_andClearsSearchOnAction() {
        var latestQuery = "nonexistent-bill"

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            searchQuery = "nonexistent-bill",
                        ),
                    onSearchQueryChange = { latestQuery = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithText("No matching reminders").assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_EMPTY_CLEAR_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals("", latestQuery)
    }

    @Test
    @Suppress("LongMethod")
    fun remindersScreen_clearCompletedButton_meetsTouchTargetAndOpensGoldenSafetyConfirmDialog() {
        var clearCompletedClicks = 0
        val completed1 =
            ReminderCardUiModel(
                reminderId = "comp-1",
                reminderType = ReminderType.BILL,
                title = "Airtel Broadband Invoice",
                subtitle = "Completed · Airtel",
                scheduleSummary = "Completed",
                providerName = "Airtel",
                amountPaise = 99_900L,
                eventEpochMillis = 1_765_700_000_000L,
                isCompleted = true,
            )
        val completed2 =
            ReminderCardUiModel(
                reminderId = "comp-2",
                reminderType = ReminderType.CUSTOM,
                title = "Renew Passport",
                subtitle = "Completed",
                scheduleSummary = "Completed",
                eventEpochMillis = 1_765_600_000_000L,
                isCompleted = true,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            completedReminders = listOf(completed1, completed2),
                        ),
                    onClearCompletedRemindersClick = { clearCompletedClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.FILTER_CHIPS_ROW)
            .performScrollToNode(hasTestTag("reminders_filter_COMPLETED"))
        composeRule.onNodeWithTag("reminders_filter_COMPLETED").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.COMPLETED_SECTION_HEADER).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_BUTTON).assertIsDisplayed()

        val clearBounds = composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_BUTTON).fetchSemanticsNode().boundsInRoot
        val clearHeightDp = with(composeRule.density) { clearBounds.height.toDp() }
        assertTrue("Clear completed button height ($clearHeightDp) must be >= 48.dp", clearHeightDp >= 48.dp)

        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Clear completed reminders?").assertIsDisplayed()
        composeRule
            .onNodeWithText("Clear 2 completed reminders from this list? Source SMS messages stay untouched in your inbox.")
            .assertIsDisplayed()

        val clearDialogScreenshot = File("/tmp/reminders_clear_completed.png")
        saveAllRootViewsScreenshot(clearDialogScreenshot)
        assertTrue("Clear completed dialog screenshot must be non-empty", clearDialogScreenshot.length() > 1024)

        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, clearCompletedClicks)
    }

    @Test
    fun remindersScreen_emptyCategoryFilter_showsFilterEmptyStateAndResetsToAll() {
        val trainId = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb"
        val billId = "cccccccc-2222-4333-8444-dddddddddddd"

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            activeReminders = listOf(buildSampleActiveCards(trainId, billId).first()),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Shatabdi Express 12009 · Mumbai Central").assertIsDisplayed()

        composeRule.onNodeWithTag("reminders_filter_BILLS").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.FILTER_EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithText("No Bills reminders").assertIsDisplayed()
        composeRule
            .onNodeWithText("No reminders match the Bills filter. Show all reminders to view other categories.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Show all reminders").assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithText("No upcoming reminders").assertDoesNotExist()

        val filterEmptyScreenshot = File("/tmp/reminders_filter_empty_state.png")
        saveAllRootViewsScreenshot(filterEmptyScreenshot)
        assertTrue("Filtered empty state screenshot must be non-empty", filterEmptyScreenshot.length() > 1024)

        composeRule.onNodeWithTag(RemindersTestTags.FILTER_EMPTY_RESET_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.FILTER_EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithText("Shatabdi Express 12009 · Mumbai Central").assertIsDisplayed()
    }

    @Test
    fun remindersScreen_activeSearchWithEmptyCategoryFilter_prioritizesSearchEmptyState() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            searchQuery = "nonexistent-bill",
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reminders_filter_BILLS").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.FILTER_EMPTY_STATE).assertDoesNotExist()
    }

    @Test
    fun remindersScreen_lockedAutoPayFilter_showsLockedNoticeInsteadOfFilterEmptyState() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            isFinanceLocked = true,
                            autoPayNotices = emptyList(),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.FILTER_CHIPS_ROW)
            .performScrollToNode(hasTestTag("reminders_filter_AUTOPAY"))
        composeRule.onNodeWithTag("reminders_filter_AUTOPAY").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.AUTOPAY_LOCKED_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.FILTER_EMPTY_STATE).assertDoesNotExist()
    }

    @Test
    fun remindersScreen_autoPayCards_showPlainLanguageStatusAndOmitRawSourceSmsId() {
        var openedSmsId: String? = null
        val settledAutoPay =
            SmartReminderItem(
                reminderId = "autopay_settled",
                sourceSmsId = "sms_9001",
                linkedTransactionId = "txn_9001",
                title = "Netflix AutoPay",
                provider = "HDFC Bank",
                accountLast4 = "4321",
                amountPaise = 64_900L,
                dueAtEpochMillis = 1_765_000_000_000L,
                state = ReminderLifecycleState.COMPLETED,
                umnOrMandateRef = "UMN98765",
            )
        val expiredAutoPay =
            SmartReminderItem(
                reminderId = "autopay_expired",
                sourceSmsId = "sms_9002",
                linkedTransactionId = "txn_9002",
                title = "Spotify AutoPay",
                provider = "ICICI Bank",
                accountLast4 = "8899",
                amountPaise = 11_900L,
                dueAtEpochMillis = 1_765_100_000_000L,
                state = ReminderLifecycleState.EXPIRED,
                umnOrMandateRef = "UMN54321",
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            canScheduleExactAlarms = true,
                            isDirectBootReady = true,
                            autoPayNotices = listOf(settledAutoPay, expiredAutoPay),
                        ),
                    onOpenSourceSms = { openedSmsId = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Paid").assertIsDisplayed()
        composeRule.onNodeWithText("Expired").assertIsDisplayed()
        composeRule.onNodeWithText("Mandate UMN98765 · Tap to view source SMS").assertIsDisplayed()
        composeRule.onNodeWithText("Mandate UMN54321 · Tap to view source SMS").assertIsDisplayed()
        composeRule.onNodeWithText("Settled via RRN", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Expired (48h Opt-Out)", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("sms_9001", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("sms_9002", substring = true).assertDoesNotExist()

        val autoPayScreenshot = File("/tmp/reminders_autopay_plain_copy.png")
        saveAllRootViewsScreenshot(autoPayScreenshot)
        assertTrue("AutoPay plain copy screenshot must be non-empty", autoPayScreenshot.length() > 1024)

        composeRule.onNodeWithTag("autopay_notice_autopay_settled").performClick()
        composeRule.waitForIdle()
        assertEquals("sms_9001", openedSmsId)
    }

    private fun buildSmartAssistTestState(
        suggestedId: String,
        trainId: String,
        billId: String,
    ): RemindersUiState {
        val suggested =
            ReminderCardUiModel(
                reminderId = suggestedId,
                reminderType = ReminderType.TRAVEL,
                title = "IndiGo 6E-204 · BLR to DEL",
                subtitle = "Detected from SMS · Dec 18, 7:15 AM · Confirm to arm alert",
                scheduleSummary = "Dec 18, 7:15 AM · Confirm to arm alert",
                providerName = "IndiGo",
                eventEpochMillis = 1_766_022_300_000L,
                sourceMessageId = 501L,
            )
        val autoPay =
            SmartReminderItem(
                reminderId = "autopay_1",
                sourceSmsId = "sms_9001",
                linkedTransactionId = "txn_9001",
                title = "Netflix AutoPay",
                provider = "HDFC Bank",
                accountLast4 = "4821",
                amountPaise = 64_900L,
                dueAtEpochMillis = 1_765_844_100_000L,
                state = ReminderLifecycleState.ACTIVE,
                umnOrMandateRef = "UMN98765",
            )
        return RemindersUiState(
            isLoading = false,
            canScheduleExactAlarms = true,
            isDirectBootReady = true,
            armedDirectBootCount = 2,
            suggestedReminders = listOf(suggested),
            activeReminders = buildSampleActiveCards(trainId, billId),
            autoPayNotices = listOf(autoPay),
        )
    }

    private fun buildSampleActiveCards(
        trainId: String,
        billId: String,
    ): List<ReminderCardUiModel> =
        listOf(
            ReminderCardUiModel(
                reminderId = trainId,
                reminderType = ReminderType.TRAVEL,
                title = "Shatabdi Express 12009 · Mumbai Central",
                subtitle = "IRCTC · PNR 8421904412 · Coach C4 Seat 21",
                scheduleSummary = "Tomorrow, 5:45 AM · Exact alarm",
                providerName = "IRCTC",
                eventEpochMillis = 1_765_844_100_000L,
                referenceCode = "PNR 8421904412 · Coach C4 Seat 21",
                sourceMessageId = 502L,
                smartAssistActions =
                    SmartAssistActionHelper.deriveActions(
                        ReminderType.TRAVEL,
                        "Shatabdi Express 12009 · Mumbai Central",
                        "IRCTC",
                        "PNR 8421904412",
                    ),
            ),
            ReminderCardUiModel(
                reminderId = billId,
                reminderType = ReminderType.BILL,
                title = "BESCOM Electricity Bill",
                subtitle = "Due Dec 15 · Auto-extracted locally",
                scheduleSummary = "Dec 15, 9:00 AM · Exact alarm",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                eventEpochMillis = 1_765_942_200_000L,
                sourceMessageId = 503L,
            ),
        )

    private fun saveAllRootViewsScreenshot(outputFile: File) {
        val views: List<View> = getWindowRootViews()
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view -> view.draw(canvas) }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowRootViews(): List<View> =
        runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }
}
