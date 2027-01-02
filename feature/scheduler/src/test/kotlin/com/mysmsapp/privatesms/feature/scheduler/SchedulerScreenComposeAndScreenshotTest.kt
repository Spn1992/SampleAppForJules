package com.mysmsapp.privatesms.feature.scheduler

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class SchedulerScreenComposeAndScreenshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun schedulerScreen_matchesApprovedStitchMockup_enforces48dpTouchTargets_andCapturesActionSheetScreenshot() {
        var exactAlarmClicked = 0
        var retriedScheduleUuid: String? = null
        var editedScheduleUuid: String? = null
        var newSmsClicked = 0
        var savedEditTriple: Triple<String, String, Long>? = null
        var confirmedCancelUuid: String? = null

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state = SchedulerTestFixtures.previewStitchMockupState(),
                    onScheduleSmsClick = { newSmsClicked++ },
                    onSaveScheduledSmsEdit = { uuid, body, epoch ->
                        savedEditTriple = Triple(uuid, body, epoch)
                    },
                    onCancelScheduledSmsClick = { confirmedCancelUuid = it },
                    onAllowExactTimingClick = { exactAlarmClicked++ },
                    onRetryFailedPartsClick = { retriedScheduleUuid = it },
                    onEditOrCancelClick = { editedScheduleUuid = it },
                )
            }
        }
        composeRule.waitForIdle()

        val retryTag = "retry_failed_parts_button_11111111-2222-4333-8444-555555555555"
        val editTag = "edit_or_cancel_button_11111111-2222-4333-8444-555555555555"
        assertBaseStitchMockupCopyAndTouchTargets(retryTag = retryTag, editTag = editTag)

        val screenshotFile = File("/tmp/scheduler_screen_stitch.png")
        saveAllRootViewsScreenshot(screenshotFile)
        assertTrue("Scheduler Stitch screenshot must be non-empty", screenshotFile.length() > 1024)

        // Verify base screen callbacks
        composeRule.onNodeWithTag("scheduler_new_sms_button").performClick()
        composeRule.onNodeWithTag("allow_exact_timing_button").performScrollTo().performClick()
        composeRule.onNodeWithTag(retryTag).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1, exactAlarmClicked)
        assertEquals(1, newSmsClicked)
        assertEquals("11111111-2222-4333-8444-555555555555", retriedScheduleUuid)

        assertActionSheetCancelConfirmationFlow { confirmedCancelUuid }
        confirmedCancelUuid = null
        assertEditOrCancelInlineEditorFlow(
            editTag = editTag,
            editedScheduleUuid = { editedScheduleUuid },
            confirmedCancelUuid = { confirmedCancelUuid },
            savedEditTriple = { savedEditTriple },
        )
    }

    private fun assertBaseStitchMockupCopyAndTouchTargets(
        retryTag: String,
        editTag: String,
    ) {
        composeRule.onNodeWithText("Scheduled Messages").assertIsDisplayed()
        composeRule.onNodeWithText("Offline & Private").assertIsDisplayed()
        composeRule.onNodeWithText("Exact timing paused").assertIsDisplayed()
        composeRule.onNodeWithText("Allow Exact Timing").assertIsDisplayed()
        composeRule.onNodeWithText("Locked-reboot ready", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Needs attention (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Maa (+91 98201 44120)").assertIsDisplayed()
        composeRule.onNodeWithText("Airtel SIM 1").assertIsDisplayed()
        composeRule.onNodeWithText("Part 1 of 3: Sent at 6:00 AM").assertIsDisplayed()
        composeRule.onNodeWithText("Part 2 of 3: Sent at 6:00 AM").assertIsDisplayed()
        composeRule.onNodeWithText("Part 3 of 3: Failed (No mobile service)").assertIsDisplayed()
        composeRule.onNodeWithText("Retry 1 Failed Part").assertIsDisplayed()
        composeRule.onNodeWithText("Edit or cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Scheduled (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Rohan Sharma").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduler_new_sms_button").assertIsDisplayed()

        assertMinTouchTargetHeight("allow_exact_timing_button", "Allow Exact Timing CTA")
        assertMinTouchTargetHeight(retryTag, "Retry Failed Parts CTA")
        assertMinTouchTargetHeight(editTag, "Edit or Cancel CTA")
        assertMinTouchTargetHeight("scheduler_new_sms_button", "Schedule SMS FAB")
    }

    private fun assertMinTouchTargetHeight(
        tag: String,
        label: String,
    ) {
        val bounds = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val heightDp = with(composeRule.density) { bounds.height.toDp() }
        assertTrue("$label height ($heightDp) must be >= 48.dp", heightDp >= 48.dp)
    }

    private fun assertActionSheetCancelConfirmationFlow(confirmedCancelUuid: () -> String?) {
        // Tap ScheduledQueueCard -> opens ScheduledMessageActionSheet for Rohan Sharma
        composeRule.onNodeWithTag("scheduled_edit_22222222-3333-4444-8555-666666666666").assertDoesNotExist()
        composeRule.onNodeWithTag("scheduled_cancel_22222222-3333-4444-8555-666666666666").assertDoesNotExist()
        composeRule.onRoot().performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("scheduled_queue_card_22222222-3333-4444-8555-666666666666")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithText("Manage scheduled message").assertIsDisplayed()
        composeRule.onNodeWithText("Rohan Sharma · Tomorrow, 8:30 AM").assertIsDisplayed()
        composeRule.onNodeWithText("Edit message & time").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel scheduled message").assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.DISMISS_BUTTON).assertDoesNotExist()

        val sheetScreenshotFile = File("/tmp/scheduler_action_sheet_stitch.png")
        saveAllRootViewsScreenshot(sheetScreenshotFile)
        assertTrue("Action sheet screenshot must be non-empty", sheetScreenshotFile.length() > 1024)

        // Tap Cancel -> requires confirmation dialog; dismissing keeps schedule intact
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertNull("Dismissing confirmation must not cancel schedule", confirmedCancelUuid())

        // Confirm cancel -> invokes onCancelScheduledSmsClick
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals("22222222-3333-4444-8555-666666666666", confirmedCancelUuid())
    }

    private fun assertEditOrCancelInlineEditorFlow(
        editTag: String,
        editedScheduleUuid: () -> String?,
        confirmedCancelUuid: () -> String?,
        savedEditTriple: () -> Triple<String, String, Long>?,
    ) {
        // Tap "Edit or cancel" on PerSegmentNeedsAttentionCard -> opens action sheet (never cancels directly!)
        composeRule.onNodeWithTag(editTag).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("11111111-2222-4333-8444-555555555555", editedScheduleUuid())
        assertNull("Tapping Edit or cancel must not cancel immediately", confirmedCancelUuid())
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithText("Maa (+91 98201 44120) · Today, 6:00 AM").assertIsDisplayed()

        // Tap "Edit message & time" -> shows inline editor with partial-send warning, locks body text, and allows rescheduling
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Already sent parts (2) will not be sent again.").assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD).assertIsNotEnabled()
        val editSheetScreenshotFile = File("/tmp/scheduler_edit_sheet_stitch.png")
        saveAllRootViewsScreenshot(editSheetScreenshotFile)
        assertTrue("Edit sheet screenshot must be non-empty", editSheetScreenshotFile.length() > 1024)
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_PLUS_1H).performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals("11111111-2222-4333-8444-555555555555", savedEditTriple()?.first)
        assertTrue((savedEditTriple()?.third ?: 0L) > 0L)
    }

    @Test
    fun schedulerScreen_initialSelectedScheduleUuid_opensActionSheetAutomatically() {
        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state = SchedulerTestFixtures.previewStitchMockupState(),
                    initialSelectedScheduleUuid = "11111111-2222-4333-8444-555555555555",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithText("Maa (+91 98201 44120) · Today, 6:00 AM").assertIsDisplayed()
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
    private fun getWindowRootViews(): List<View> =
        runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }
}
