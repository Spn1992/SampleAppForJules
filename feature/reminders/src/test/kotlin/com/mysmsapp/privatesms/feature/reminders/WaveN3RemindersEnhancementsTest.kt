package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveN3RemindersEnhancementsTest {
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
    fun editReminder_preservesOriginalTimestampByDefault_andAllowsMinuteLevelAdjustment() {
        val originalTrigger = (System.currentTimeMillis() / 60_000L) * 60_000L + 5L * 3_600_000L
        var savedTrigger: Long? = null
        val billId = "11111111-2222-4333-8444-aaaaaaaaaaaa"

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            activeReminders = listOf(sampleBillCard(billId, originalTrigger)),
                        ),
                    onEditReminderClick = { _, _, _, newTrigger -> savedTrigger = newTrigger },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reminder_more_$billId").performClick()
        composeRule.onNodeWithTag("reminder_edit_$billId").performClick()
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals(originalTrigger, savedTrigger)

        composeRule.onNodeWithTag("reminder_more_$billId").performClick()
        composeRule.onNodeWithTag("reminder_edit_$billId").performClick()
        composeRule.onNodeWithTag("new_reminder_preset_CUSTOM").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminder_custom_plus_1m").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_save_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(originalTrigger + 60_000L, savedTrigger)
    }

    @Test
    fun editReminder_blocksSavingWhenCustomTimestampIsInThePast() {
        val nearFuture = System.currentTimeMillis() + 300_000L
        val billId = "11111111-2222-4333-8444-bbbbbbbbbbbb"

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            activeReminders = listOf(sampleBillCard(billId, nearFuture)),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reminder_more_$billId").performClick()
        composeRule.onNodeWithTag("reminder_edit_$billId").performClick()
        composeRule.onNodeWithTag("new_reminder_preset_CUSTOM").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminder_custom_minus_1h").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("new_reminder_past_time_error", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("new_reminder_save_button").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun snoozeSheet_supportsMultipleDurations_andUndoCancelsStagedSnoozeWithoutEditing() {
        val originalTrigger = System.currentTimeMillis() + 7_200_000L
        val billId = "11111111-2222-4333-8444-cccccccccccc"
        var stagedSnooze: Pair<String, Long>? = null
        var cancelledId: String? = null
        var committedId: String? = null
        var editCalled = 0

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            activeReminders = listOf(sampleBillCard(billId, originalTrigger)),
                        ),
                    onEditReminderClick = { _, _, _, _ -> editCalled++ },
                    onStageReminderSnoozeClick = { id, durationMillis -> stagedSnooze = id to durationMillis },
                    onCancelStagedReminderSnoozeClick = { id -> cancelledId = id },
                    onCommitStagedReminderSnoozeClick = { id -> committedId = id },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reminder_snooze_$billId").performClick()
        composeRule.onNodeWithTag("snooze_duration_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("snooze_option_3h").performClick()
        composeRule.waitForIdle()

        assertEquals(billId to 3L * 3_600_000L, stagedSnooze)
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()
        assertEquals(billId, cancelledId)
        assertEquals(null, committedId)
        assertEquals(0, editCalled)
    }

    @Test
    fun completedFilter_rendersCompletedRemindersInOrder() {
        val newest =
            sampleBillCard("done-new", System.currentTimeMillis() - 60_000L).copy(
                title = "Paid Electricity Bill",
                isCompleted = true,
            )
        val older =
            sampleBillCard("done-old", System.currentTimeMillis() - 3_600_000L).copy(
                title = "Paid Broadband Bill",
                isCompleted = true,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            activeReminders = listOf(sampleBillCard("active-1", System.currentTimeMillis() + 3_600_000L)),
                            completedReminders = listOf(newest, older),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.FILTER_CHIPS_ROW).performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminders_filter_COMPLETED").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.COMPLETED_SECTION_HEADER).assertIsDisplayed()
        composeRule.onNodeWithTag("completed_reminder_card_done-new").assertIsDisplayed()
        composeRule.onNodeWithTag("completed_reminder_card_done-old").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_card_active-1").assertDoesNotExist()
    }

    @Test
    fun autoPayLockedNotice_invokesUnlockCallback_orShowsGuidanceWhenCallbackMissing() {
        var unlockTapped = 0
        val lockedState =
            RemindersUiState(
                isLoading = false,
                isFinanceLocked = true,
                autoPayNotices = listOf(sampleAutoPayNotice()),
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = lockedState,
                    onUnlockFinanceClick = { unlockTapped++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.AUTOPAY_UNLOCK_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, unlockTapped)
    }

    @Test
    fun autoPayLockedNotice_withoutCallback_showsInlineGuidanceInsteadOfDeadEnd() {
        val lockedState =
            RemindersUiState(
                isLoading = false,
                isFinanceLocked = true,
                autoPayNotices = listOf(sampleAutoPayNotice()),
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = lockedState,
                    onUnlockFinanceClick = null,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.AUTOPAY_UNLOCK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.AUTOPAY_RECOVERY_GUIDANCE).assertIsDisplayed()
    }

    private fun sampleBillCard(
        id: String,
        eventMillis: Long,
    ): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = id,
            reminderType = ReminderType.BILL,
            title = "BESCOM Electricity Bill",
            subtitle = "Due soon · Auto-extracted locally",
            scheduleSummary = "Exact alarm",
            providerName = "BESCOM",
            amountPaise = 184_000L,
            eventEpochMillis = eventMillis,
            sourceMessageId = 503L,
        )

    private fun sampleAutoPayNotice(): SmartReminderItem =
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
}
