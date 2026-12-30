package com.mysmsapp.privatesms.feature.inbox

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.View
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendSheetTestTags
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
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
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationInlineScheduleTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Suppress("LongMethod")
    fun `ConversationMoveRuleScreen opens Stitch ScheduleSendBottomSheet, validates 48dp targets, and captures screenshot`() {
        var confirmClicks = 0

        val now =
            LocalDate
                .of(2026, 11, 1)
                .atTime(10, 0)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        val tomorrowMillis =
            ScheduleSendTimeCalculator.computePresetEpochMillis(
                preset = ScheduleSendPreset.TOMORROW_MORNING,
                nowEpochMillis = now,
            )
        val header = TraiHeaderParser.parse("Rohan Sharma")
        val explanation =
            WhyIsThisHereInfo(
                traiSuffix = TraiSuffix.NONE,
                traiSignalSummary = "Personal contact",
                traiPriorWeight = 0.0,
                winningRuleId = "personal_default",
                winningSignalSummary = "Personal conversation",
                compactCardSummary = "Personal",
                passbookNote = "Not a financial SMS",
            )

        val state =
            ConversationMoveUiState(
                threadHeader = header,
                messages =
                    listOf(
                        EvaluatedSmsMessage(
                            sms =
                                IncomingSms(
                                    messageId = "msg-1",
                                    sender = "+91 98201 44120",
                                    body = "Hey! Let's finalize the Diwali dinner timing tonight.",
                                    timestampEpochMs = now - 600_000L,
                                    formattedTime = "6:12 PM",
                                ),
                            decision =
                                ClassificationDecision(
                                    messageId = "msg-1",
                                    category = SmsCategory.PERSONAL,
                                    labels = emptySet(),
                                    transactionScore = 0.0,
                                    promotionScore = 0.0,
                                    confidence = 0.99,
                                    traiHeader = header,
                                    normalizedTemplateHash = "hash-1",
                                    winningRuleId = "personal_default",
                                    rulePackVersion = "1.0",
                                    whyIsThisHere = explanation,
                                ),
                            financialTransaction = null,
                        ),
                        EvaluatedSmsMessage(
                            sms =
                                IncomingSms(
                                    messageId = "msg-2",
                                    sender = "+91 98201 44120",
                                    body = "Sounds good, I'll confirm with everyone and text you back!",
                                    timestampEpochMs = now - 300_000L,
                                    formattedTime = "6:15 PM",
                                ),
                            decision =
                                ClassificationDecision(
                                    messageId = "msg-2",
                                    category = SmsCategory.PERSONAL,
                                    labels = emptySet(),
                                    transactionScore = 0.0,
                                    promotionScore = 0.0,
                                    confidence = 0.99,
                                    traiHeader = header,
                                    normalizedTemplateHash = "hash-2",
                                    winningRuleId = "personal_default",
                                    rulePackVersion = "1.0",
                                    whyIsThisHere = explanation,
                                ),
                            financialTransaction = null,
                        ),
                    ),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                outboundMetaByMessageId =
                    mapOf(
                        "msg-2" to
                            OutboundMessageMeta(
                                providerUri = "content://sms/2",
                                status = OutboundMessageStatus.SENT,
                                simLabel = "SIM 1 · Airtel",
                                subscriptionId = 1,
                            ),
                    ),
                replyDraft = "Happy Diwali! See you at 8 PM tomorrow.",
                availableSims =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            displayName = "Airtel",
                            carrierName = "Airtel",
                            isDefaultSms = true,
                        ),
                        ActiveSimSlot(
                            subscriptionId = 2,
                            simSlotIndex = 1,
                            displayName = "Jio",
                            carrierName = "Jio",
                            isDefaultSms = false,
                        ),
                    ),
                selectedSubscriptionId = 1,
                hasReadPhoneStatePermission = true,
                showScheduleSheet = true,
                selectedSchedulePreset = ScheduleSendPreset.TOMORROW_MORNING,
                customScheduledEpochMillis = tomorrowMillis,
                canScheduleExactAlarms = true,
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
                    onConfirmScheduleReply = { confirmClicks++ },
                    scheduleNowProvider = { now },
                )
            }
        }
        composeRule.waitForIdle()

        // Verify schedule clock button in ConversationReplyBar meets >= 48dp touch target & TalkBack label
        composeRule
            .onNodeWithTag("conversation_schedule_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Schedule SMS")

        // Verify Stitch ScheduleSendBottomSheet contents
        composeRule.onNodeWithTag(ScheduleSendSheetTestTags.Default.sheet).assertIsDisplayed()
        composeRule.onNodeWithText("Schedule send").assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduleSendSheetTestTags.Default.presetLaterToday).assertIsDisplayed()
        composeRule.onNodeWithText("Later today").assertIsDisplayed()
        composeRule.onNodeWithText("Tomorrow morning").assertIsDisplayed()
        composeRule.onNodeWithText("Pick date & time").assertIsDisplayed()
        composeRule.onNodeWithText("Exact timing enabled · Works after reboot").assertIsDisplayed()
        composeRule
            .onNodeWithTag(ScheduleSendSheetTestTags.Default.confirmButton)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Capture screenshot of inline conversation schedule sheet matching Stitch mockup
        val screenshotFile = File("/tmp/conversation_schedule_sheet.png")
        saveAllRootViewsScreenshot(screenshotFile)
        assertTrue("Conversation schedule sheet screenshot must be non-empty", screenshotFile.length() > 1024)

        composeRule.onNodeWithTag(ScheduleSendSheetTestTags.Default.confirmButton).performClick()
        composeRule.waitForIdle()
        assertEquals(1, confirmClicks)
    }

    @Test
    fun `ConversationMoveRuleScreen displays Tomorrow evening preset when schedule clock is after 18 00`() {
        val postCutoffNow =
            LocalDate
                .of(2026, 11, 1)
                .atTime(18, 30)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        val tomorrowMillis =
            ScheduleSendTimeCalculator.computePresetEpochMillis(
                preset = ScheduleSendPreset.TOMORROW_MORNING,
                nowEpochMillis = postCutoffNow,
            )
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("Rohan Sharma"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                replyDraft = "See you tomorrow evening!",
                showScheduleSheet = true,
                selectedSchedulePreset = ScheduleSendPreset.TOMORROW_MORNING,
                customScheduledEpochMillis = tomorrowMillis,
                canScheduleExactAlarms = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    scheduleNowProvider = { postCutoffNow },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduleSendSheetTestTags.Default.sheet).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduleSendSheetTestTags.Default.presetLaterToday).assertIsDisplayed()
        composeRule.onNodeWithText("Tomorrow evening").assertIsDisplayed()
    }

    @Test
    fun `ConversationMoveRuleScreen displays confirmation banner with View queue action after scheduling`() {
        var viewQueueClicks = 0
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("Rohan Sharma"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                scheduleConfirmationMessage = "Scheduled for Tomorrow, 8:30 AM",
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
                    onOpenSchedulerClick = { viewQueueClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_schedule_confirmation_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Scheduled for Tomorrow, 8:30 AM").assertIsDisplayed()
        composeRule
            .onNodeWithTag("conversation_open_scheduler_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, viewQueueClicks)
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
}
