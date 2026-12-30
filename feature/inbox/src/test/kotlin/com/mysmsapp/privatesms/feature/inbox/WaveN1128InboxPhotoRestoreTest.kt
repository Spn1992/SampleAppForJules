package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1128InboxPhotoRestoreTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `conversationMoveRuleScreen preserves previewPhotoIndex and pending edits across state restoration`() {
        val pngBytes = createTestPngBytes(160, 120)
        val stagedAttachment =
            DraftMmsAttachment(
                uri = "content://test/inbox_restore.png",
                contentType = "image/png",
                displayName = "inbox_restore.png",
                sizeBytes = pngBytes.size.toLong(),
            )
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme(darkTheme = false) {
                ConversationMoveRuleScreen(
                    state = createRestoreUiState(stagedAttachment),
                    onBackClick = {},
                    openAttachmentInputStream = { ByteArrayInputStream(pngBytes) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithContentDescription("Preview or edit inbox_restore.png")
            .assertIsDisplayed()
            .performClick()
        waitForEditorImage()
        composeRule.onNodeWithTag("conversation_staged_photo_editor_rotate").performClick()
        waitForEditorImage()

        restorationTester.emulateSavedInstanceStateRestore()
        waitForEditorImage()

        composeRule.onNodeWithTag("conversation_staged_photo_editor_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_staged_photo_editor_save").assertIsEnabled()
    }

    private fun waitForEditorImage() {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("conversation_staged_photo_editor_image").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun createRestoreUiState(stagedAttachment: DraftMmsAttachment): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader =
                TraiHeaderInfo(
                    rawSender = "+15551234567",
                    normalizedSender = "+15551234567",
                    suffix = TraiSuffix.NONE,
                    senderKind = SenderKind.PERSONAL_NUMBER,
                ),
            contactDisplayName = "Alex",
            messages = emptyList(),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            pendingAttachments = listOf(stagedAttachment),
            isSmsRoleHeld = true,
            actionBridge =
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
                    onEditStagedPhotoAttachment = { _, _ -> true },
                ),
        )

    private fun createTestPngBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.rgb(20, 80, 120))
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }
}
