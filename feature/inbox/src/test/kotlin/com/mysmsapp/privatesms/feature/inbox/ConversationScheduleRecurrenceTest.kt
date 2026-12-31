package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalProvidableLocaleList
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceOption
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendSheetTestTags
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.util.Locale
import androidx.compose.ui.text.intl.LocaleList as ComposeLocaleList

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationScheduleRecurrenceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `ConversationMoveRuleScreen schedule sheet wires repeat chip selection through actionBridge and uiState`() {
        val now = System.currentTimeMillis()
        val tomorrowMillis =
            ScheduleSendTimeCalculator.computePresetEpochMillis(
                preset = ScheduleSendPreset.TOMORROW_MORNING,
                nowEpochMillis = now,
            )
        var selectedRule by mutableStateOf<String?>(null)
        val emittedRules = mutableListOf<String?>()
        val bridge =
            createTestBridge(
                onSelectScheduleRecurrenceRule = { rule ->
                    selectedRule = rule
                    emittedRules += rule
                },
            )
        val baseState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("Rohan Sharma"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                replyDraft = "Weekly team check-in",
                showScheduleSheet = true,
                selectedSchedulePreset = ScheduleSendPreset.TOMORROW_MORNING,
                customScheduledEpochMillis = tomorrowMillis,
                canScheduleExactAlarms = true,
                actionBridge = bridge,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = baseState.copy(selectedScheduleRecurrenceRule = selectedRule),
                    onBackClick = {},
                    onSelectMessage = {},
                    onSelectDestination = {},
                    onSelectScope = {},
                    onApplyScopedMove = {},
                    onJustThisMessageClick = {},
                    onOpenWhyIsThisHere = {},
                    onEditRuleFromWhySheet = {},
                    onDeleteActiveRule = {},
                    onDismissSheet = {},
                )
            }
        }
        composeRule.waitForIdle()

        val tags = InboxScheduleSendTestTags
        composeRule
            .onNodeWithTag(tags.repeatNever)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()

        val expectedSequence =
            listOf(
                ScheduleSendRecurrenceOption.DAILY to "FREQ=DAILY;INTERVAL=1",
                ScheduleSendRecurrenceOption.WEEKLY to "FREQ=WEEKLY;INTERVAL=1",
                ScheduleSendRecurrenceOption.MONTHLY to "FREQ=MONTHLY;INTERVAL=1",
                ScheduleSendRecurrenceOption.YEARLY to "FREQ=YEARLY;INTERVAL=1",
                ScheduleSendRecurrenceOption.NEVER to null,
            )

        expectedSequence.forEach { (option, expectedRule) ->
            val chipTag = tags.repeatTagFor(option)
            composeRule
                .onNodeWithTag(chipTag)
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(chipTag).assertIsSelected()
            assertEquals(expectedRule, emittedRules.last())
            if (option == ScheduleSendRecurrenceOption.WEEKLY) {
                val screenshot = File("/tmp/conversation_schedule_sheet_recurrence.png")
                saveAllRootViewsScreenshot(screenshot)
                assertTrue(screenshot.length() > 1024)
            }
        }
    }

    @Test
    fun `InlineScheduledMessageCard renders repeat badge for recurring schedules and hides it for one-time`() {
        val futureEpoch = System.currentTimeMillis() + 3_600_000L
        val recurring =
            InlineScheduledMessageUiModel(
                scheduleUuid = "uuid-repeat-weekly",
                bodyText = "Pay rent and utilities",
                scheduledForEpochMillis = futureEpoch,
                simLabel = "SIM 1",
                recurrenceRule = "FREQ=WEEKLY;INTERVAL=1",
            )
        val oneTime =
            InlineScheduledMessageUiModel(
                scheduleUuid = "uuid-one-time",
                bodyText = "Pick up groceries tonight",
                scheduledForEpochMillis = futureEpoch + 1_800_000L,
                simLabel = "SIM 1",
                recurrenceRule = null,
            )

        composeRule.setContent {
            MySmsTheme {
                Column {
                    InlineScheduledMessageCard(
                        scheduled = recurring,
                        onEditClick = {},
                        onSendNowClick = {},
                        onCancelClick = {},
                    )
                    InlineScheduledMessageCard(
                        scheduled = oneTime,
                        onEditClick = {},
                        onSendNowClick = {},
                        onCancelClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inline_scheduled_recurrence_badge_uuid-repeat-weekly")
            .assertIsDisplayed()
            .assertTextContains("Weekly", substring = true)

        composeRule
            .onNodeWithTag("inline_scheduled_recurrence_badge_uuid-one-time")
            .assertDoesNotExist()

        val screenshot = File("/tmp/inline_scheduled_card_repeat_badge.png")
        saveAllRootViewsScreenshot(screenshot)
        assertTrue(screenshot.length() > 1024)
    }

    @Test
    fun `EditScheduledMessageDialog preselects recurrence and forwards updated and cleared rules on save`() {
        val futureEpoch = System.currentTimeMillis() + 7_200_000L
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "uuid-edit-repeat-1",
                bodyText = "Weekly standup reminder",
                scheduledForEpochMillis = futureEpoch,
                recurrenceRule = "FREQ=WEEKLY;INTERVAL=1",
            )
        var capturedRule: String? = "UNSET"
        var capturedUpdateFlag: Boolean? = null
        var capturedBody: String? = null

        composeRule.setContent {
            MySmsTheme {
                EditScheduledMessageDialog(
                    scheduled = scheduled,
                    onConfirmEdit = { _, _ -> },
                    onConfirmEditWithRecurrence = { body, _, rule, updateRecurrence ->
                        capturedBody = body
                        capturedRule = rule
                        capturedUpdateFlag = updateRecurrence
                    },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val tags = ScheduleSendSheetTestTags.Default
        composeRule
            .onNodeWithTag(tags.repeatWeekly)
            .performScrollTo()
            .assertIsSelected()

        composeRule
            .onNodeWithTag(tags.repeatMonthly)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(tags.repeatMonthly).assertIsSelected()

        val screenshot = File("/tmp/edit_scheduled_message_recurrence_dialog.png")
        saveAllRootViewsScreenshot(screenshot)
        assertTrue(screenshot.length() > 1024)

        composeRule.onNodeWithTag("inline_scheduled_edit_save_btn").performClick()
        composeRule.waitForIdle()

        assertEquals("Weekly standup reminder", capturedBody)
        assertEquals("FREQ=MONTHLY;INTERVAL=1", capturedRule)
        assertEquals(true, capturedUpdateFlag)

        // Now clear recurrence back to Never and save again
        composeRule
            .onNodeWithTag(tags.repeatNever)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(tags.repeatNever).assertIsSelected()

        composeRule.onNodeWithTag("inline_scheduled_edit_save_btn").performClick()
        composeRule.waitForIdle()

        assertNull(capturedRule)
        assertEquals(true, capturedUpdateFlag)
    }

    @Test
    @Suppress("LongMethod")
    fun `ConversationMoveRuleScreen inline edit routes recurrence changes through actionBridge`() {
        val futureEpoch = System.currentTimeMillis() + 7_200_000L
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "uuid-screen-edit-1",
                bodyText = "Monthly rent transfer",
                scheduledForEpochMillis = futureEpoch,
                recurrenceRule = "FREQ=MONTHLY;INTERVAL=1",
            )
        val edits = mutableListOf<Triple<String, String?, Boolean>>()
        val bridge =
            createTestBridge(
                onEditScheduledMessageWithRecurrence = { uuid, _, _, rule, updateRecurrence ->
                    edits += Triple(uuid, rule, updateRecurrence)
                },
            )
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("Landlord"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                pendingScheduledMessages = listOf(scheduled),
                actionBridge = bridge,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onBackClick = {},
                    onSelectMessage = {},
                    onSelectDestination = {},
                    onSelectScope = {},
                    onApplyScopedMove = {},
                    onJustThisMessageClick = {},
                    onOpenWhyIsThisHere = {},
                    onEditRuleFromWhySheet = {},
                    onDeleteActiveRule = {},
                    onDismissSheet = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inline_scheduled_recurrence_badge_uuid-screen-edit-1")
            .assertIsDisplayed()
            .assertTextContains("Monthly", substring = true)

        composeRule
            .onNodeWithTag("inline_scheduled_edit_uuid-screen-edit-1")
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(InboxScheduleSendTestTags.repeatMonthly)
            .performScrollTo()
            .assertIsSelected()

        composeRule
            .onNodeWithTag(InboxScheduleSendTestTags.repeatYearly)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_save_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(1, edits.size)
        assertEquals(Triple("uuid-screen-edit-1", "FREQ=YEARLY;INTERVAL=1", true), edits.single())
    }

    @Test
    @Suppress("LongMethod")
    fun `ConversationMoveRuleScreen routes recurrence updates and removals to actionBridge even when onEditScheduledMessage is passed`() {
        val futureEpoch = System.currentTimeMillis() + 7_200_000L
        val initialScheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "uuid-screen-edit-both",
                bodyText = "Monthly rent transfer",
                scheduledForEpochMillis = futureEpoch,
                recurrenceRule = "FREQ=MONTHLY;INTERVAL=1",
            )
        var currentScheduled by mutableStateOf(initialScheduled)
        val recurrenceEdits = mutableListOf<Triple<String, String?, Boolean>>()
        val legacyEdits = mutableListOf<Triple<String, String, Long>>()
        val bridge =
            createTestBridge(
                onEditScheduledMessageWithRecurrence = { uuid, body, epochMillis, rule, updateRecurrence ->
                    recurrenceEdits += Triple(uuid, rule, updateRecurrence)
                    currentScheduled =
                        currentScheduled.copy(
                            bodyText = body,
                            scheduledForEpochMillis = epochMillis,
                            recurrenceRule = if (updateRecurrence) rule else currentScheduled.recurrenceRule,
                        )
                },
            )

        composeRule.setContent {
            val state =
                ConversationMoveUiState(
                    threadHeader = TraiHeaderParser.parse("Landlord"),
                    messages = emptyList(),
                    selectedMessageId = null,
                    activeSheetMode = ActiveSheetMode.NONE,
                    pendingScheduledMessages = listOf(currentScheduled),
                    actionBridge = bridge,
                )
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onBackClick = {},
                    onSelectMessage = {},
                    onSelectDestination = {},
                    onSelectScope = {},
                    onApplyScopedMove = {},
                    onJustThisMessageClick = {},
                    onOpenWhyIsThisHere = {},
                    onEditRuleFromWhySheet = {},
                    onDeleteActiveRule = {},
                    onDismissSheet = {},
                    onEditScheduledMessage = { uuid, body, epochMillis ->
                        legacyEdits += Triple(uuid, body, epochMillis)
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Update recurrence from Monthly to Yearly
        composeRule
            .onNodeWithTag("inline_scheduled_edit_uuid-screen-edit-both")
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(InboxScheduleSendTestTags.repeatMonthly)
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(InboxScheduleSendTestTags.repeatYearly)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_save_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(0, legacyEdits.size)
        assertEquals(
            listOf(Triple("uuid-screen-edit-both", "FREQ=YEARLY;INTERVAL=1", true)),
            recurrenceEdits,
        )

        // 2. Remove recurrence back to Never
        composeRule
            .onNodeWithTag("inline_scheduled_edit_uuid-screen-edit-both")
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(InboxScheduleSendTestTags.repeatYearly)
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(InboxScheduleSendTestTags.repeatNever)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_save_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(0, legacyEdits.size)
        assertEquals(
            listOf(
                Triple("uuid-screen-edit-both", "FREQ=YEARLY;INTERVAL=1", true),
                Triple("uuid-screen-edit-both", null, true),
            ),
            recurrenceEdits,
        )
    }

    @Test
    fun `EditScheduledMessageDialog hides recurrence selector when onConfirmEditWithRecurrence is null`() {
        val futureEpoch = System.currentTimeMillis() + 7_200_000L
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "uuid-edit-legacy",
                bodyText = "Legacy one-time edit",
                scheduledForEpochMillis = futureEpoch,
                recurrenceRule = "FREQ=WEEKLY;INTERVAL=1",
            )
        var capturedBody: String? = null

        composeRule.setContent {
            MySmsTheme {
                EditScheduledMessageDialog(
                    scheduled = scheduled,
                    onConfirmEdit = { body, _ -> capturedBody = body },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxScheduleSendTestTags.repeatGroup).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxScheduleSendTestTags.repeatNever).assertDoesNotExist()

        composeRule.onNodeWithTag("inline_scheduled_edit_save_btn").performClick()
        composeRule.waitForIdle()

        assertEquals("Legacy one-time edit", capturedBody)
    }

    @Test
    fun `InlineScheduledMessageCard formats scheduled time and recurrence end date using LocalLocale`() {
        val scheduledMillis = Instant.parse("2026-05-15T14:30:00Z").toEpochMilli()
        val endMillis = Instant.parse("2026-08-20T23:59:59Z").toEpochMilli()
        val expectedTimeFr = ScheduleSendTimeCalculator.formatDateTime(scheduledMillis, locale = Locale.FRANCE)
        val expectedTimeUs = ScheduleSendTimeCalculator.formatDateTime(scheduledMillis, locale = Locale.US)
        val expectedEndFr = ScheduleSendTimeCalculator.formatDateOnly(endMillis, locale = Locale.FRANCE)
        val expectedEndUs = ScheduleSendTimeCalculator.formatDateOnly(endMillis, locale = Locale.US)
        assertNotEquals(expectedTimeFr, expectedTimeUs)
        assertNotEquals(expectedEndFr, expectedEndUs)

        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "uuid-locale-card",
                bodyText = "Quarterly review",
                scheduledForEpochMillis = scheduledMillis,
                recurrenceRule = "FREQ=WEEKLY;INTERVAL=1",
                recurrenceEndEpochMillis = endMillis,
            )
        var localeTag by mutableStateOf("fr-FR")

        composeRule.setContent {
            CompositionLocalProvider(LocalProvidableLocaleList provides ComposeLocaleList(localeTag)) {
                MySmsTheme {
                    InlineScheduledMessageCard(
                        scheduled = scheduled,
                        onEditClick = {},
                        onSendNowClick = {},
                        onCancelClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedTimeFr, substring = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag("inline_scheduled_recurrence_progress_uuid-locale-card")
            .assertTextContains(expectedEndFr, substring = true)

        composeRule.runOnIdle { localeTag = "en-US" }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedTimeUs, substring = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag("inline_scheduled_recurrence_progress_uuid-locale-card")
            .assertTextContains(expectedEndUs, substring = true)
    }

    @Test
    fun `EditScheduledMessageDialog formats scheduled time using LocalLocale and recomposes on change`() {
        val scheduledMillis = Instant.parse("2026-05-15T14:30:00Z").toEpochMilli()
        val expectedFr = ScheduleSendTimeCalculator.formatDateTime(scheduledMillis, locale = Locale.FRANCE)
        val expectedUs = ScheduleSendTimeCalculator.formatDateTime(scheduledMillis, locale = Locale.US)
        assertNotEquals(expectedFr, expectedUs)

        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "uuid-locale-edit",
                bodyText = "Standup reminder",
                scheduledForEpochMillis = scheduledMillis,
            )
        var localeTag by mutableStateOf("fr-FR")

        composeRule.setContent {
            CompositionLocalProvider(LocalProvidableLocaleList provides ComposeLocaleList(localeTag)) {
                MySmsTheme {
                    EditScheduledMessageDialog(
                        scheduled = scheduled,
                        onConfirmEdit = { _, _ -> },
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedFr, substring = true).assertIsDisplayed()

        composeRule.runOnIdle { localeTag = "en-US" }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedUs, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(expectedFr, substring = true).assertDoesNotExist()
    }

    @Test
    @Suppress("LongMethod")
    fun `LiveConversationViewModel syncs selectedScheduleRecurrenceRule with uiState and forwards bridge edits`() =
        runBlocking {
            val now = System.currentTimeMillis()
            val targetEpoch = now + 7_200_000L

            data class CapturedEdit(
                val scheduleUuid: String,
                val scheduledForEpochMillis: Long,
                val bodyText: String,
                val recurrenceRule: String?,
                val updateRecurrenceRule: Boolean,
            )
            val capturedEdits = mutableListOf<CapturedEdit>()
            val vm =
                createViewModel { uuid, scheduledFor, body, nowEpoch, recurrenceRule, updateRecurrence ->
                    capturedEdits += CapturedEdit(uuid, scheduledFor, body, recurrenceRule, updateRecurrence)
                    ScheduledMessageWithParts(
                        message =
                            ScheduledMessageEntity(
                                scheduleUuid = uuid,
                                conversationId = 42L,
                                recipientAddress = "+919820144120",
                                recipientDisplayName = "Rohan",
                                bodyText = body,
                                subId = 1,
                                simLabel = "SIM 1",
                                scheduledForEpochMillis = scheduledFor,
                                exactAlarmGranted = true,
                                state = ScheduledMessageState.SCHEDULED.name,
                                attemptCount = 0,
                                createdAtEpochMillis = nowEpoch,
                                updatedAtEpochMillis = nowEpoch,
                                recurrenceRule = if (updateRecurrence) recurrenceRule else "FREQ=WEEKLY;INTERVAL=1",
                            ),
                        parts = emptyList(),
                    )
                }

            val bridge = vm.uiState.value.actionBridge
            assertTrue("actionBridge must be attached to uiState", bridge != null)

            // Select Weekly via actionBridge (shared by MainActivity and BubbleConversationActivity)
            bridge!!.onSelectScheduleRecurrenceRule!!.invoke("FREQ=WEEKLY;INTERVAL=1")
            assertEquals("FREQ=WEEKLY;INTERVAL=1", vm.selectedScheduleRecurrenceRule.value)
            assertEquals("FREQ=WEEKLY;INTERVAL=1", vm.uiState.value.selectedScheduleRecurrenceRule)

            // Unsupported rule normalizes to null on both flows
            bridge.onSelectScheduleRecurrenceRule!!.invoke("FREQ=HOURLY;INTERVAL=2")
            assertNull(vm.selectedScheduleRecurrenceRule.value)
            assertNull(vm.uiState.value.selectedScheduleRecurrenceRule)

            // Select Daily and dismiss sheet -> both flows reset to null
            vm.onSelectScheduleRecurrenceRule("FREQ=DAILY;INTERVAL=1")
            assertEquals("FREQ=DAILY;INTERVAL=1", vm.uiState.value.selectedScheduleRecurrenceRule)
            vm.onDismissScheduleSheet()
            assertNull(vm.selectedScheduleRecurrenceRule.value)
            assertNull(vm.uiState.value.selectedScheduleRecurrenceRule)

            // Edit recurrence via actionBridge: Weekly -> Monthly
            val uuid = "77777777-7777-4777-8777-777777777777"
            bridge.onEditScheduledMessageWithRecurrence!!.invoke(
                uuid,
                "Updated monthly hello",
                targetEpoch,
                "FREQ=MONTHLY;INTERVAL=1",
                true,
            )
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, capturedEdits.size)
            assertEquals("Updated monthly hello", capturedEdits[0].bodyText)
            assertEquals("FREQ=MONTHLY;INTERVAL=1", capturedEdits[0].recurrenceRule)
            assertEquals(true, capturedEdits[0].updateRecurrenceRule)

            // Clear recurrence via actionBridge: Monthly -> null
            bridge.onEditScheduledMessageWithRecurrence!!.invoke(
                uuid,
                "Now one-time hello",
                targetEpoch + 3_600_000L,
                null,
                true,
            )
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(2, capturedEdits.size)
            assertEquals("Now one-time hello", capturedEdits[1].bodyText)
            assertNull(capturedEdits[1].recurrenceRule)
            assertEquals(true, capturedEdits[1].updateRecurrenceRule)
        }

    private fun createViewModel(
        updateScheduledMessageWithRecurrenceAction: suspend (
            String,
            Long,
            String,
            Long,
            String?,
            Boolean,
        ) -> ScheduledMessageWithParts?,
    ): LiveConversationViewModel {
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        val outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway =
                    object : SmsTransportGateway {
                        override fun sendTextSms(
                            subId: Int,
                            destinationAddress: String,
                            body: String,
                            sentIntent: PendingIntent?,
                        ) = Unit

                        override fun downloadMultimediaMessage(
                            subId: Int,
                            contentLocation: String,
                            destinationContentUri: Uri,
                            downloadedIntent: PendingIntent?,
                        ) = Unit
                    },
                notificationDispatcher =
                    object : SmsNotificationDispatcher {
                        override fun ensureChannelsRegistered() = Unit

                        override fun notifyIncomingSms(
                            messageUri: Uri?,
                            sender: String,
                            body: String,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyIncomingMms(
                            mmsUri: Uri?,
                            sender: String?,
                            subject: String?,
                            retryableDownloadPending: Boolean,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyFailedMessage(
                            messageUri: Uri?,
                            recipient: String,
                        ) = Unit
                    },
                backgroundInboxSorter = inboxSorter,
            )
        return LiveConversationViewModel(
            scopedInboxRepository = ScopedInboxRepository(database, ioDispatcher = Dispatchers.Unconfined),
            offlinePassbookRepository = OfflinePassbookRepository(database.passbookDao()),
            telephonyThreadRepository = FakeThreadRepo(),
            outboundSmsCustodyHandler = outboundHandler,
            smsRoleController = roleController,
            appMetadataDao = database.appMetadataDao(),
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
            updateScheduledMessageWithRecurrenceAction = updateScheduledMessageWithRecurrenceAction,
        )
    }
}

private fun createTestBridge(
    onSelectScheduleRecurrenceRule: ((String?) -> Unit)? = null,
    onEditScheduledMessageWithRecurrence: ((String, String, Long, String?, Boolean) -> Unit)? = null,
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
        onSelectScheduleRecurrenceRule = onSelectScheduleRecurrenceRule,
        onEditScheduledMessageWithRecurrence = onEditScheduledMessageWithRecurrence,
    )

private class FakeThreadRepo : TelephonyThreadRepository {
    override suspend fun loadMessagesForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): List<ThreadSmsRecord> = emptyList()

    override suspend fun loadMessagesPageForThread(
        threadId: Long,
        fallbackAddress: String?,
        beforeTimestampEpochMs: Long?,
        pageSize: Int,
        beforeCursor: ThreadMessageCursor?,
    ): ThreadMessagePage = ThreadMessagePage(records = emptyList(), hasMoreOlder = false)

    override suspend fun loadThreadParticipants(threadId: Long): List<String> = emptyList()

    override suspend fun readThreadSignature(
        threadId: Long,
        fallbackAddress: String?,
    ): ThreadChangeSignature =
        ThreadChangeSignature(
            smsCount = 0,
            maxSmsId = 0L,
            mmsCount = 0,
            maxMmsId = 0L,
            latestSmsStatusHash = 0,
            latestMmsStatusHash = 0,
        )

    override suspend fun resolveThreadId(address: String): Long = 42L

    override suspend fun markThreadAsRead(
        threadId: Long,
        fallbackAddress: String?,
    ): Int = 0

    override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
}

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
private fun getWindowRootViews(): List<View> {
    val wmgClass = Class.forName("android.view.WindowManagerGlobal")
    val wmg = wmgClass.getMethod("getInstance").invoke(null)
    val viewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
    return (viewsField.get(wmg) as? List<View>).orEmpty()
}
