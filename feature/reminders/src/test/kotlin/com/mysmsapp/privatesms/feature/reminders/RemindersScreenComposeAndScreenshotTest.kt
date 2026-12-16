package com.mysmsapp.privatesms.feature.reminders

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import org.junit.Assert.assertEquals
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
class RemindersScreenComposeAndScreenshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun remindersScreen_surfacesExactAlarmBanner_perSegmentRetryControls_andDirectBootHydratedCards() {
        var allowExactClicked = 0
        var retriedSmsUuid: String? = null
        var editOrCancelSmsUuid: String? = null

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState.previewMockupState(),
                    onBackClick = {},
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
        composeRule.onNodeWithTag(RemindersTestTags.CAPABILITY_NOTICE).assertIsDisplayed()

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
                    showBottomNavBar = false,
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
