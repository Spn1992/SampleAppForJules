package com.mysmsapp.privatesms.feature.inbox

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1366InlineScheduledConfirmDialogsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun inlineSendNow_opensConfirmDialogWithCarrierRadioImpactAndOnlySendsOnConfirm() {
        val scheduledUuid = "inline-n1366-send"
        var sentUuid: String? = null
        val state = buildInlineScheduledState(scheduledUuid)

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onSendScheduledMessageNow = { sentUuid = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_send_now_$scheduledUuid").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InlineScheduledActionConfirmTestTags.SEND_NOW_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("carrier radio", substring = true).assertIsDisplayed()
        assertNull(sentUuid)

        composeRule.onNodeWithTag(InlineScheduledActionConfirmTestTags.SEND_NOW_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertNull(sentUuid)
        composeRule.onNodeWithTag("inline_scheduled_message_$scheduledUuid").assertIsDisplayed()

        composeRule.onNodeWithTag("inline_scheduled_send_now_$scheduledUuid").performClick()
        composeRule.onNodeWithTag(InlineScheduledActionConfirmTestTags.SEND_NOW_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(scheduledUuid, sentUuid)
    }

    @Test
    fun inlineCancel_opensConfirmDialogWithPermanentRemovalImpactAndOnlyCancelsOnConfirm() {
        val scheduledUuid = "inline-n1366-cancel"
        var cancelledUuid: String? = null
        val state = buildInlineScheduledState(scheduledUuid)

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onCancelScheduledMessage = { cancelledUuid = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_cancel_$scheduledUuid").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InlineScheduledActionConfirmTestTags.CANCEL_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("staged attachments", substring = true).assertIsDisplayed()
        assertNull(cancelledUuid)

        val screenshot = File("/tmp/inline_scheduled_cancel_confirm_dialog.png")
        saveInlineN1366Screenshot(screenshot)
        assertTrue(screenshot.length() > 1024)

        composeRule.onNodeWithTag(InlineScheduledActionConfirmTestTags.CANCEL_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertNull(cancelledUuid)
        composeRule.onNodeWithTag("inline_scheduled_message_$scheduledUuid").assertIsDisplayed()

        composeRule.onNodeWithTag("inline_scheduled_cancel_$scheduledUuid").performClick()
        composeRule.onNodeWithTag(InlineScheduledActionConfirmTestTags.CANCEL_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(scheduledUuid, cancelledUuid)
    }

    @Test
    fun inlineEdit_remainsUnblockedWithoutConfirmationDialog() {
        val scheduledUuid = "inline-n1366-edit"
        val state = buildInlineScheduledState(scheduledUuid)

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_$scheduledUuid").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_dialog").assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodesWithTag(InlineScheduledActionConfirmTestTags.SEND_NOW_DIALOG)
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        assertTrue(
            composeRule
                .onAllNodesWithTag(InlineScheduledActionConfirmTestTags.CANCEL_DIALOG)
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun inlineConfirmDialog_clearsImmediatelyWhenSessionLocks() {
        val scheduledUuid = "inline-n1366-lock"
        val state = buildInlineScheduledState(scheduledUuid)
        var locked by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    isSessionLocked = locked,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_send_now_$scheduledUuid").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InlineScheduledActionConfirmTestTags.SEND_NOW_DIALOG).assertIsDisplayed()

        locked = true
        composeRule.waitForIdle()
        assertTrue(
            composeRule
                .onAllNodesWithTag(InlineScheduledActionConfirmTestTags.SEND_NOW_DIALOG)
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun inlineConfirmDialogs_meetTouchTargetTalkBackAnd200PercentFontScaleWithoutClipping() {
        val scheduledUuid = "inline-n1366-a11y"
        val state = buildInlineScheduledState(scheduledUuid)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme { ConversationMoveRuleScreen(state = state) }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_send_now_$scheduledUuid").performClick()
        composeRule.waitForIdle()

        val dialogBounds =
            composeRule
                .onNodeWithTag(InlineScheduledActionConfirmTestTags.SEND_NOW_DIALOG)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val confirmNode =
            composeRule
                .onNodeWithTag(InlineScheduledActionConfirmTestTags.SEND_NOW_CONFIRM_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertContentDescriptionContains("Send now", substring = true)
        val dismissNode =
            composeRule
                .onNodeWithTag(InlineScheduledActionConfirmTestTags.SEND_NOW_DISMISS_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertContentDescriptionContains("Keep scheduled", substring = true)

        val confirmBounds = confirmNode.getUnclippedBoundsInRoot()
        val dismissBounds = dismissNode.getUnclippedBoundsInRoot()
        assertTrue(confirmBounds.right <= dialogBounds.right + 1.dp)
        assertTrue(dismissBounds.right <= dialogBounds.right + 1.dp)
    }
}

private fun buildInlineScheduledState(scheduledUuid: String): ConversationMoveUiState =
    ConversationMoveUiState(
        threadHeader = TraiHeaderParser.parse("+919820144120"),
        messages = emptyList(),
        selectedMessageId = null,
        activeSheetMode = ActiveSheetMode.NONE,
        pendingScheduledMessages =
            listOf(
                InlineScheduledMessageUiModel(
                    scheduleUuid = scheduledUuid,
                    bodyText = "See you at the airport tomorrow!",
                    scheduledForEpochMillis = System.currentTimeMillis() + 7_200_000L,
                    simLabel = "SIM 1",
                ),
            ),
    )

@Suppress("UNCHECKED_CAST")
private fun saveInlineN1366Screenshot(outputFile: File) {
    val wmgClass = Class.forName("android.view.WindowManagerGlobal")
    val wmg = wmgClass.getMethod("getInstance").invoke(null)
    val viewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
    val views = (viewsField.get(wmg) as? List<View>).orEmpty()
    require(views.isNotEmpty()) { "No root views found to render screenshot" }
    val baseRoot = views.first()
    val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
    val bitmap = Bitmap.createBitmap(baseView.width.coerceAtLeast(1), baseView.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    views.forEach { it.draw(canvas) }
    outputFile.parentFile?.mkdirs()
    FileOutputStream(outputFile).use { fos -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos) }
}
