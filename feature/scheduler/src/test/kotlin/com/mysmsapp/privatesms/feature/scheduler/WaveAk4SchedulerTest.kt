package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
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
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAk4SchedulerTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun schedulerScreen_displaysBodyPreviewAndErrorBannerWithRetryDismiss() {
        var retried = false
        var dismissed = false
        val item =
            ScheduledQueueItemUiModel(
                scheduleUuid = "preview-uuid-1",
                recipientTitle = "Aarav",
                timingSubtitle = "Today, 6:00 PM",
                bodyPreview = "Happy birthday! Let's catch up tonight.",
                simBadgeLabel = "SIM 1",
            )

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            scheduledItems = listOf(item),
                            errorMessage = "Could not update schedule.",
                            canRetryError = true,
                        ),
                    onRetryErrorClick = { retried = true },
                    onDismissErrorClick = { dismissed = true },
                )
            }
        }

        composeRule
            .onNodeWithTag("scheduled_body_preview_preview-uuid-1", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Happy birthday! Let's catch up tonight.", substring = true)
            .assertIsDisplayed()

        composeRule.onNodeWithTag("scheduler_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduler_error_retry_button").performClick()
        composeRule.onNodeWithTag("scheduler_error_dismiss_button").performClick()
        composeRule.waitForIdle()

        assertTrue(retried)
        assertTrue(dismissed)
    }

    @Test
    fun unifiedActionSheet_supportsSimSelectionMinuteControlsAndLivePastValidation() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val initialTrigger = fixedNow + 2L * 60L * 1_000L // +2 minutes
        var savedBody: String? = null
        var savedTrigger: Long? = null
        var savedSubId: Int? = null
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "Jio", carrierName = "Jio"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, displayName = "Airtel", carrierName = "Airtel"),
            )
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "edit-uuid-1",
                recipientTitle = "Rohan (+91 98201 44121)",
                scheduleSubtitle = "Today, 10:02 AM",
                bodyText = "See you soon",
                scheduledForEpochMillis = initialTrigger,
                subId = 1,
                simLabel = "SIM 1",
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    openDirectlyInEditMode = true,
                    availableSims = sims,
                    clockMillis = { fixedNow },
                    onDismiss = {},
                    onSaveEditWithDetails = { _, body, trigger, subId, _, _ ->
                        savedBody = body
                        savedTrigger = trigger
                        savedSubId = subId
                    },
                    onConfirmCancel = {},
                )
            }
        }

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SIM_SELECTOR_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.simChip(2)).performClick()

        // Select Custom -> Subtract 15m -> moves into past -> Save shows assertive past-time error
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_CUSTOM).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.ADJUST_MINUS_15M).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.PAST_TIME_ERROR)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        // Add +15m +1m -> back in future (+3m from fixedNow) -> Save succeeds with subId = 2
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.ADJUST_PLUS_15M).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.ADJUST_PLUS_1M).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals("See you soon", savedBody)
        assertEquals(initialTrigger + 60_000L, savedTrigger)
        assertEquals(2, savedSubId)
    }

    @Test
    fun unifiedActionSheet_locksBodyForPartiallySentMessages() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "partial-uuid-1",
                recipientTitle = "Maa (+91 98201 44120)",
                scheduleSubtitle = "Today, 9:55 AM",
                bodyText = "Long multipart message",
                scheduledForEpochMillis = fixedNow + 30L * 60L * 1_000L,
                sentPartCount = 2,
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    openDirectlyInEditMode = true,
                    clockMillis = { fixedNow },
                    onDismiss = {},
                    onSaveEdit = { _, _, _ -> },
                    onConfirmCancel = {},
                )
            }
        }

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.BODY_LOCKED_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD).assertIsNotEnabled()
    }

    @Test
    fun unifiedActionSheet_showsProgrammaticErrorAndPoliteLiveRegionWhenBodyBlank() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        var saveCount = 0
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "blank-body-uuid-1",
                recipientTitle = "Rohan (+91 98201 44121)",
                scheduleSubtitle = "Today, 10:30 AM",
                bodyText = "Initial message",
                scheduledForEpochMillis = fixedNow + 30L * 60L * 1_000L,
                sentPartCount = 0,
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    openDirectlyInEditMode = true,
                    clockMillis = { fixedNow },
                    onDismiss = {},
                    onSaveEdit = { _, _, _ -> saveCount++ },
                    onConfirmCancel = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_ERROR, useUnmergedTree = true).assertDoesNotExist()

        // Clearing body displays explicit error state and blocks Save without disabling button
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD).performTextClearance()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Enter a message before saving."))
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(0, saveCount)

        // Entering non-blank text clears error and allows Save
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD).performTextInput("Updated text")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_ERROR, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, saveCount)
    }

    @Test
    fun unifiedActionSheet_simAndPresetFilterChips_renderSelectedCheckmarkIconAndRadioRole() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "Jio", carrierName = "Jio"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, displayName = "Airtel", carrierName = "Airtel"),
            )
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "chip-a11y-uuid-1",
                recipientTitle = "Rohan (+91 98201 44121)",
                scheduleSubtitle = "Today, 10:30 AM",
                bodyText = "Checkmark test",
                scheduledForEpochMillis = fixedNow + 30L * 60L * 1_000L,
                subId = 1,
                simLabel = "SIM 1",
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    openDirectlyInEditMode = true,
                    availableSims = sims,
                    clockMillis = { fixedNow },
                    onDismiss = {},
                    onSaveEditWithDetails = { _, _, _, _, _, _ -> },
                    onConfirmCancel = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertRadioChipSelectedWithCheckmark(ScheduledMessageActionSheetTestTags.simChip(1))
        assertRadioChipUnselectedWithoutCheckmark(ScheduledMessageActionSheetTestTags.simChip(2))
        assertRadioChipSelectedWithCheckmark(ScheduledMessageActionSheetTestTags.PRESET_KEEP)
        assertRadioChipUnselectedWithoutCheckmark(ScheduledMessageActionSheetTestTags.PRESET_PLUS_15M)

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.simChip(2)).performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_PLUS_15M).performClick()
        composeRule.waitForIdle()

        assertRadioChipSelectedWithCheckmark(ScheduledMessageActionSheetTestTags.simChip(2))
        assertRadioChipUnselectedWithoutCheckmark(ScheduledMessageActionSheetTestTags.simChip(1))
        assertRadioChipSelectedWithCheckmark(ScheduledMessageActionSheetTestTags.PRESET_PLUS_15M)
        assertRadioChipUnselectedWithoutCheckmark(ScheduledMessageActionSheetTestTags.PRESET_KEEP)
    }

    private fun assertRadioChipSelectedWithCheckmark(chipTag: String) {
        composeRule
            .onNodeWithTag(chipTag)
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and hasAnyAncestor(hasTestTag(chipTag)),
                useUnmergedTree = true,
            ).assertIsDisplayed()
    }

    private fun assertRadioChipUnselectedWithoutCheckmark(chipTag: String) {
        composeRule
            .onNodeWithTag(chipTag)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and hasAnyAncestor(hasTestTag(chipTag)),
                useUnmergedTree = true,
            ).assertDoesNotExist()
    }

    @Test
    @Suppress("LongMethod")
    fun unifiedActionSheet_opensDateAndTimePickerModalsAndSavesCustomSelection() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val initialTrigger = fixedNow + 2L * 3_600_000L
        var savedTrigger: Long? = null
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "picker-uuid-1",
                recipientTitle = "Rohan (+91 98201 44121)",
                scheduleSubtitle = "Today, 12:00 PM",
                bodyText = "See you at noon",
                scheduledForEpochMillis = initialTrigger,
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    openDirectlyInEditMode = true,
                    clockMillis = { fixedNow },
                    onDismiss = {},
                    onSaveEdit = { _, _, trigger -> savedTrigger = trigger },
                    onConfirmCancel = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_CUSTOM)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.PICK_DATE_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.DATE_PICKER_CONFIRM)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.PICK_TIME_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.TIME_PICKER_MODAL).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.TIME_PICKER_CONFIRM)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.TIME_PREVIEW).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PAST_TIME_ERROR).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(initialTrigger, savedTrigger)
    }

    @Test
    fun unifiedActionSheet_datePickerSelectionInPastShowsPastTimeError() {
        var liveNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val initialTrigger = liveNow + 5L * 60L * 1_000L
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "picker-past-uuid-1",
                recipientTitle = "Rohan (+91 98201 44121)",
                scheduleSubtitle = "Today, 10:05 AM",
                bodyText = "Past validation test",
                scheduledForEpochMillis = initialTrigger,
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    openDirectlyInEditMode = true,
                    clockMillis = { liveNow },
                    onDismiss = {},
                    onSaveEdit = { _, _, _ -> },
                    onConfirmCancel = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Select Custom -> Open time picker, advance live clock past initialTrigger, then confirm -> PAST_TIME_ERROR appears
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_CUSTOM).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PICK_TIME_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        liveNow = initialTrigger + 60_000L
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.TIME_PICKER_CONFIRM).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PAST_TIME_ERROR).assertIsDisplayed()
    }

    @Test
    fun unifiedActionSheet_confirmCancelInternallyFalseDelegatesImmediatelyWithoutDialog() {
        val cancelledUuids = mutableListOf<String>()
        var dismissed = false
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "cancel-delegate-uuid-1",
                recipientTitle = "Rohan",
                scheduleSubtitle = "Tomorrow, 8:30 AM",
                bodyText = "Hello",
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    confirmCancelInternally = false,
                    onDismiss = { dismissed = true },
                    onConfirmCancel = { cancelledUuids.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_CONFIRM_DIALOG).assertDoesNotExist()
        assertEquals(listOf("cancel-delegate-uuid-1"), cancelledUuids)
        assertTrue(dismissed)
    }
}
