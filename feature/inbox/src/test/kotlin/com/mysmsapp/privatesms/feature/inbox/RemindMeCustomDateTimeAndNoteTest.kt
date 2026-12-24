package com.mysmsapp.privatesms.feature.inbox

import android.Manifest
import android.app.Application
import android.content.pm.ActivityInfo
import android.os.Build
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class RemindMeCustomDateTimeAndNoteTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun remindMeBottomSheet_presetSelection_handlesOptionalAndTrimmedNote() {
        val requests = mutableListOf<RemindMeScheduleRequest>()
        composeRule.setContent {
            MySmsTheme {
                RemindMeBottomSheet(
                    previewText = "Pay electricity bill",
                    defaultNotePlaceholder = "Follow up with BESCOM",
                    onSchedule = { requests.add(it) },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("remind_me_note_input").assertIsDisplayed()
        composeRule.onNodeWithTag("remind_me_preset_IN_ONE_HOUR").performClick()
        assertEquals(1, requests.size)
        assertEquals(RemindMePreset.IN_ONE_HOUR, requests[0].preset)
        assertNull(requests[0].customNote)

        composeRule.onNodeWithTag("remind_me_note_input").performTextInput("  Pay BESCOM before 5pm  ")
        composeRule.onNodeWithTag("remind_me_preset_TOMORROW_MORNING").performClick()
        assertEquals(2, requests.size)
        assertEquals(RemindMePreset.TOMORROW_MORNING, requests[1].preset)
        assertEquals("Pay BESCOM before 5pm", requests[1].customNote)
    }

    @Test
    fun remindMeBottomSheet_customDateTime_opensPickersAndSchedulesFutureTimeWithNote() {
        val fixedNow = 1_764_920_000_000L
        val requests = mutableListOf<RemindMeScheduleRequest>()
        composeRule.setContent {
            MySmsTheme {
                RemindMeBottomSheet(
                    previewText = "Invoice due",
                    defaultNotePlaceholder = "Follow up with Acme",
                    onSchedule = { requests.add(it) },
                    onDismiss = {},
                    nowProvider = { fixedNow },
                )
            }
        }

        composeRule.onNodeWithTag("remind_me_note_input").performTextInput("Confirm invoice payment")
        composeRule
            .onNodeWithTag("remind_me_preset_IN_ONE_HOUR")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        composeRule
            .onNodeWithTag("remind_me_custom_date_time_option")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performClick()
        composeRule
            .onNodeWithTag("remind_me_custom_date_time_option")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onNodeWithTag("remind_me_custom_preview").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("remind_me_custom_confirm_button").performScrollTo().assertIsEnabled()

        composeRule.onNodeWithTag("remind_me_pick_date_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("remind_me_date_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("remind_me_date_picker_confirm").performClick()

        composeRule.onNodeWithTag("remind_me_pick_time_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("remind_me_time_picker_modal").assertIsDisplayed()
        composeRule.onNodeWithTag("remind_me_time_picker_confirm").performClick()

        composeRule.onNodeWithTag("remind_me_custom_plus_1h").performScrollTo().performClick()
        composeRule.onNodeWithTag("remind_me_custom_confirm_button").performScrollTo().performClick()

        assertEquals(1, requests.size)
        assertNull(requests[0].preset)
        assertTrue((requests[0].customTargetEpochMillis ?: 0L) > fixedNow)
        assertEquals("Confirm invoice payment", requests[0].customNote)
    }

    @Test
    fun remindMeBottomSheet_pastCustomTime_disablesConfirmAndShowsInlineError() {
        val fixedNow = 1_764_920_000_000L
        composeRule.setContent {
            MySmsTheme {
                RemindMeBottomSheet(
                    previewText = null,
                    defaultNotePlaceholder = "Follow up with Alice",
                    onSchedule = {},
                    onDismiss = {},
                    nowProvider = { fixedNow },
                )
            }
        }

        composeRule.onNodeWithTag("remind_me_custom_date_time_option").performScrollTo().performClick()
        composeRule.onNodeWithTag("remind_me_custom_minus_1h").performScrollTo().performClick()

        composeRule
            .onNodeWithTag("remind_me_custom_past_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule.onNodeWithTag("remind_me_custom_confirm_button").performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag("remind_me_custom_plus_1h").performScrollTo().performClick()
        composeRule.onNodeWithTag("remind_me_custom_past_error").assertDoesNotExist()
        composeRule.onNodeWithTag("remind_me_custom_confirm_button").performScrollTo().assertIsEnabled()
    }

    @Test
    fun remindMeBottomSheet_clockAdvancesWhileOpen_rejectsExpiredCustomConfirm() {
        val clockMillis = AtomicLong(1_764_920_000_000L)
        val requests = mutableListOf<RemindMeScheduleRequest>()
        composeRule.setContent {
            MySmsTheme {
                RemindMeBottomSheet(
                    previewText = null,
                    defaultNotePlaceholder = "Follow up with Bob",
                    onSchedule = { requests.add(it) },
                    onDismiss = {},
                    nowProvider = { clockMillis.get() },
                )
            }
        }

        composeRule.onNodeWithTag("remind_me_custom_date_time_option").performScrollTo().performClick()
        composeRule.onNodeWithTag("remind_me_custom_confirm_button").performScrollTo().assertIsEnabled()

        clockMillis.addAndGet(20L * 60L * 1000L)
        composeRule.onNodeWithTag("remind_me_custom_confirm_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(requests.isEmpty())
        composeRule.onNodeWithTag("remind_me_custom_past_error").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("remind_me_custom_confirm_button").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun remindMeBottomSheet_externalValidationNowAdvancesPastSelection_showsErrorDisablesConfirmAndKeepsNote() {
        val fixedNow = 1_764_920_000_000L
        var externalValidationNowMillis by mutableLongStateOf(0L)
        val requests = mutableListOf<RemindMeScheduleRequest>()
        composeRule.setContent {
            MySmsTheme {
                RemindMeBottomSheet(
                    previewText = "Invoice due",
                    defaultNotePlaceholder = "Follow up with Acme",
                    onSchedule = { requests.add(it) },
                    onDismiss = {},
                    nowProvider = { fixedNow },
                    externalValidationNowMillis = externalValidationNowMillis,
                )
            }
        }

        composeRule.onNodeWithTag("remind_me_note_input").performTextInput("Call back about invoice")
        composeRule.onNodeWithTag("remind_me_custom_date_time_option").performScrollTo().performClick()
        composeRule.onNodeWithTag("remind_me_custom_confirm_button").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("remind_me_custom_past_error").assertDoesNotExist()

        val expiredNow = fixedNow + 20L * 60L * 1000L
        composeRule.runOnUiThread { externalValidationNowMillis = expiredNow }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("remind_me_custom_past_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule.onNodeWithTag("remind_me_custom_confirm_button").performScrollTo().assertIsNotEnabled()
        composeRule
            .onNodeWithTag("remind_me_note_input")
            .performScrollTo()
            .assertTextContains("Call back about invoice")

        composeRule.onNodeWithTag("remind_me_custom_plus_1h").performScrollTo().performClick()
        composeRule.onNodeWithTag("remind_me_custom_past_error").assertDoesNotExist()
        composeRule
            .onNodeWithTag("remind_me_custom_confirm_button")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, requests.size)
        assertTrue((requests[0].customTargetEpochMillis ?: 0L) > expiredNow)
        assertEquals("Call back about invoice", requests[0].customNote)
    }

    @Test
    fun conversationScreen_postPermissionExpiredCustomTime_reportsErrorKeepsSheetOpenAndAllowsRecovery() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val clockMillis = AtomicLong(1_764_920_000_000L)
        var pendingPermissionCallback: ((Boolean) -> Unit)? = null
        val feedbackMessages = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = sampleConversationState(),
                    onShowActionFeedback = { feedbackMessages.add(it) },
                    onRequestNotificationPermission = { callback -> pendingPermissionCallback = callback },
                    remindMeNowProvider = { clockMillis.get() },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_remind_me").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("remind_me_note_input").performTextInput("Verify wire transfer")
        composeRule.onNodeWithTag("remind_me_custom_date_time_option").performScrollTo().performClick()
        composeRule
            .onNodeWithTag("remind_me_custom_confirm_button")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        // Custom time expires while the system notification permission dialog is open, and user denies permission.
        clockMillis.addAndGet(20L * 60L * 1000L)
        composeRule.runOnUiThread { pendingPermissionCallback?.invoke(false) }
        composeRule.waitForIdle()

        val expectedError = app.getString(R.string.inbox_remind_me_past_time_error)
        assertEquals(listOf(expectedError), feedbackMessages)
        composeRule.onNodeWithTag("remind_me_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithTag("remind_me_custom_past_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule.onNodeWithTag("remind_me_custom_confirm_button").performScrollTo().assertIsNotEnabled()
        composeRule
            .onNodeWithTag("remind_me_note_input")
            .performScrollTo()
            .assertTextContains("Verify wire transfer")
        composeRule.onNodeWithTag("conversation_remind_me_permission_blocked_banner").assertDoesNotExist()

        // Nudging the time forward clears the error and re-enables submission.
        composeRule.onNodeWithTag("remind_me_custom_plus_1h").performScrollTo().performClick()
        composeRule.onNodeWithTag("remind_me_custom_past_error").assertDoesNotExist()
        composeRule
            .onNodeWithTag("remind_me_custom_confirm_button")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        composeRule.runOnUiThread { pendingPermissionCallback?.invoke(true) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("remind_me_sheet").assertDoesNotExist()
        assertEquals(2, feedbackMessages.size)
        assertTrue(feedbackMessages.last().contains("Reminder set for"))
    }

    @Test
    fun conversationScreen_postPermissionExpiredCustomTime_invokesWiredCallbackAndKeepsSheetOpen() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val clockMillis = AtomicLong(1_764_920_000_000L)
        var pendingPermissionCallback: ((Boolean) -> Unit)? = null
        val receivedRequests = mutableListOf<RemindMeScheduleRequest>()

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = sampleConversationState(),
                    onScheduleRemindMe = { _, request -> receivedRequests.add(request) },
                    onRequestNotificationPermission = { callback -> pendingPermissionCallback = callback },
                    remindMeNowProvider = { clockMillis.get() },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_remind_me").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("remind_me_custom_date_time_option").performScrollTo().performClick()
        composeRule
            .onNodeWithTag("remind_me_custom_confirm_button")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        clockMillis.addAndGet(20L * 60L * 1000L)
        composeRule.runOnUiThread { pendingPermissionCallback?.invoke(true) }
        composeRule.waitForIdle()

        assertEquals(1, receivedRequests.size)
        assertTrue((receivedRequests[0].customTargetEpochMillis ?: 0L) <= clockMillis.get())
        composeRule.onNodeWithTag("remind_me_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("remind_me_custom_past_error").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("remind_me_custom_confirm_button").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun sanitizeRemindMeNote_handlesBlankNewlinesAndMaxLength() {
        assertNull(sanitizeRemindMeNote(null))
        assertNull(sanitizeRemindMeNote(""))
        assertNull(sanitizeRemindMeNote("   \n\t  "))
        assertEquals("Line one Line two", sanitizeRemindMeNote("  Line one\nLine two  "))

        val overlong = "a".repeat(REMIND_ME_NOTE_MAX_LENGTH + 35)
        val sanitized = sanitizeRemindMeNote(overlong)
        assertEquals(REMIND_ME_NOTE_MAX_LENGTH, sanitized?.length)
    }

    @Test
    fun viewModel_scheduleRemindMe_appliesCustomNoteFallbackAndLengthCap() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(app)
            try {
                val vm = createBoundViewModel(app, db, threadId = 91L, sender = "+919876543210")
                val now = 1_764_920_000_000L

                vm.scheduleRemindMe(
                    message = null,
                    request = RemindMeScheduleRequest.forPreset(RemindMePreset.IN_ONE_HOUR, "  Call bank  "),
                    nowMillis = now,
                )
                vm.scheduleRemindMe(
                    message = null,
                    request = RemindMeScheduleRequest.forPreset(RemindMePreset.LATER_TODAY, "   \n  "),
                    nowMillis = now,
                )
                vm.scheduleRemindMe(
                    message = null,
                    request =
                        RemindMeScheduleRequest.forPreset(
                            RemindMePreset.NEXT_WEEK,
                            "x".repeat(REMIND_ME_NOTE_MAX_LENGTH + 25),
                        ),
                    nowMillis = now,
                )

                val titles =
                    db
                        .reminderScheduleDao()
                        .observeAllRemindersWithSchedules()
                        .first()
                        .map { it.reminder.title }
                assertEquals(3, titles.size)
                assertTrue(titles.contains("Call bank"))
                assertTrue(titles.any { it.contains("Follow up with +919876543210") })
                assertTrue(titles.any { it.length == REMIND_ME_NOTE_MAX_LENGTH && it.all { ch -> ch == 'x' } })
            } finally {
                db.close()
            }
        }

    @Test
    fun viewModel_scheduleRemindMe_persistsFutureCustomTimestampAndRejectsPastOrCurrent() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(app)
            try {
                val vm = createBoundViewModel(app, db, threadId = 92L, sender = "+919876543211")
                val now = 1_764_920_000_000L

                vm.scheduleRemindMe(
                    message = null,
                    request = RemindMeScheduleRequest.forCustomTime(targetEpochMillis = now, customNote = "Too late"),
                    nowMillis = now,
                )
                vm.scheduleRemindMe(
                    message = null,
                    request =
                        RemindMeScheduleRequest.forCustomTime(
                            targetEpochMillis = now - 60_000L,
                            customNote = "In the past",
                        ),
                    nowMillis = now,
                )
                val rejectedFeedback =
                    vm.uiState.value.actionFeedbackMessage
                        .orEmpty()
                assertTrue(rejectedFeedback.contains("future", ignoreCase = true))
                assertTrue(
                    db
                        .reminderScheduleDao()
                        .observeAllRemindersWithSchedules()
                        .first()
                        .isEmpty(),
                )

                val futureTarget = now + 2L * 60L * 60L * 1000L
                vm.scheduleRemindMe(
                    message = null,
                    request =
                        RemindMeScheduleRequest.forCustomTime(
                            targetEpochMillis = futureTarget,
                            customNote = "Follow up on contract",
                        ),
                    nowMillis = now,
                )

                val reminders =
                    db
                        .reminderScheduleDao()
                        .observeAllRemindersWithSchedules()
                        .first()
                        .map { it.reminder }
                assertEquals(1, reminders.size)
                assertEquals(futureTarget, reminders.first().eventEpochMillis)
                assertEquals("Follow up on contract", reminders.first().title)
            } finally {
                db.close()
            }
        }

    private fun createBoundViewModel(
        app: Application,
        db: PrivateSmsDatabase,
        threadId: Long,
        sender: String,
    ): LiveConversationViewModel {
        val scopedRepo = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        val records =
            listOf(
                ThreadSmsRecord(
                    providerId = 1L,
                    threadId = threadId,
                    address = sender,
                    body = "Follow up on invoice",
                    timestampEpochMs = 1_700_000_000_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                ),
            )
        val repo =
            object : TelephonyThreadRepository {
                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> = records

                override suspend fun loadThreadParticipants(threadId: Long): List<String> = emptyList()

                override suspend fun resolveThreadId(address: String): Long? = threadId

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 0

                override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
            }
        val vm =
            LiveConversationViewModel(
                scopedInboxRepository = scopedRepo,
                telephonyThreadRepository = repo,
                outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(app),
                reminderDao = db.reminderDao(),
                contactsResolver = EmptyContactsResolver,
                ioDispatcher = Dispatchers.Unconfined,
                draftSaveDebounceMs = 0L,
                appContext = app,
            )
        vm.bindConversation(senderAddress = sender, threadId = threadId)
        composeRule.waitForIdle()
        return vm
    }

    private fun sampleConversationState(): ConversationMoveUiState {
        val sender = "AX-HDFCBK-S"
        val header = TraiHeaderParser.parse(sender)
        val message =
            EvaluatedSmsMessage(
                sms =
                    IncomingSms(
                        messageId = "m1",
                        sender = sender,
                        body = "Account statement ready for review.",
                        timestampEpochMs = 1_764_920_040_000L,
                        formattedTime = "10:14 AM",
                    ),
                decision =
                    ClassificationDecision(
                        messageId = "m1",
                        category = SmsCategory.TRANSACTIONS,
                        customFolderName = null,
                        labels = emptySet(),
                        transactionScore = 0.9,
                        promotionScore = 0.1,
                        confidence = 0.95,
                        traiHeader = header,
                        phishingBanner = null,
                        normalizedTemplateHash = "hash-m1",
                        winningRuleId = "rule-m1",
                        rulePackVersion = "1.0.0",
                        whyIsThisHere =
                            WhyIsThisHereInfo(
                                traiSuffix = header.suffix,
                                traiSignalSummary = "Service header",
                                traiPriorWeight = 0.5,
                                winningRuleId = "rule-m1",
                                winningSignalSummary = "Categorized automatically",
                                compactCardSummary = "Auto-categorized",
                                passbookNote = "",
                            ),
                    ),
                financialTransaction = null,
            )
        return ConversationMoveUiState(
            threadHeader = header,
            messages = listOf(message),
            selectedMessageId = message.sms.messageId,
        )
    }
}
