package com.mysmsapp.privatesms.feature.inbox

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.ThreadAutoDeleteWindow
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN703InboxReflowAndScrollTest {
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
    val composeRule = createComposeRule()

    @Test
    fun conversationSignatureOverrideSheet_wrapsCancelAndSaveAt320dpAnd200PercentScale() {
        composeRule.setContent {
            MySmsTheme {
                ConversationSignatureOverrideSheet(
                    selectedOverride = ConversationSignatureOverride.Custom("-- Team"),
                    resolvedDefaultSignature = "-- Default",
                    onSelectOverride = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val cancelBounds =
            composeRule
                .onNodeWithTag("signature_override_cancel_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val saveBounds =
            composeRule
                .onNodeWithTag("signature_override_save_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()

        assertTrue("Expected Cancel button within 320dp ($cancelBounds)", cancelBounds.right <= 321.dp)
        assertTrue("Expected Save button within 320dp ($saveBounds)", saveBounds.right <= 321.dp)
    }

    @Test
    fun conversationOptionsSheet_keepsTrailingValuesVisibleAt320dpAnd200PercentScale() {
        composeRule.setContent {
            MySmsTheme {
                ConversationOptionsSheet(
                    isGroupMmsThread = false,
                    canSelectMessages = true,
                    triageActions =
                        ConversationTopBarTriageActions(
                            isMuted = true,
                            autoDeleteWindow = ThreadAutoDeleteWindow.DAYS_30,
                            onOpenAutoDeleteTimerSheet = {},
                            onOpenSignatureOverrideSheet = {},
                            onExportChat = {},
                        ),
                    onDismiss = {},
                    onOpenThreadGallery = {},
                    onRenameGroup = {},
                    onSelectMessages = {},
                    onOpenDetailsAndPrivacy = {},
                    onMoveConversationToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        val notificationRow =
            composeRule
                .onNodeWithTag("conversation_menu_notification_settings")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val detailsRow =
            composeRule
                .onNodeWithTag("conversation_menu_details_and_privacy")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected notification row within 320dp ($notificationRow)", notificationRow.right <= 321.dp)
        assertTrue("Expected details row within 320dp ($detailsRow)", detailsRow.right <= 321.dp)
    }

    @Test
    fun whyIsThisHereSheetContent_keepsCloseButtonVisibleAt320dpAnd200PercentScale() {
        var closed = false
        val header = TraiHeaderParser.parse("AX-HDFCBK-S")
        val decision =
            ClassificationDecision(
                messageId = "msg-n703",
                category = SmsCategory.TRANSACTIONS,
                labels = emptySet(),
                transactionScore = 0.9,
                promotionScore = 0.1,
                confidence = 0.9,
                traiHeader = header,
                normalizedTemplateHash = "tpl-n703",
                winningRuleId = "rule-txn",
                rulePackVersion = "1.0",
                whyIsThisHere =
                    WhyIsThisHereInfo(
                        traiSuffix = header.suffix,
                        traiSignalSummary = "Service header detected",
                        traiPriorWeight = 0.6,
                        winningRuleId = "rule-txn",
                        winningSignalSummary = "Bank debit alert detected",
                        compactCardSummary = "Bank debit alert detected",
                        passbookNote = "",
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                WhyIsThisHereSheetContent(
                    senderDisplay = "AX-HDFCBK-S",
                    decision = decision,
                    onEditRuleClick = {},
                    onRemoveRuleClick = {},
                    onCloseClick = { closed = true },
                )
            }
        }
        composeRule.waitForIdle()

        val closeBounds =
            composeRule
                .onNodeWithContentDescription("Close")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected Close button within 320dp ($closeBounds)", closeBounds.right <= 321.dp)

        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.waitForIdle()
        assertTrue("Expected Close click to invoke callback", closed)
    }

    @Test
    fun chatExportFormatDialog_capsTitlePillAndKeepsHeadingReadableAt320dpAnd200PercentScale() {
        val longTitle = "Very Long Conversation Name For Family And Work Planning Group Chat"
        composeRule.setContent {
            MySmsTheme {
                ChatExportFormatDialog(
                    conversationTitle = longTitle,
                    messageCount = 42,
                    onSelectFormat = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val headingBounds =
            composeRule
                .onNodeWithText("Export conversation")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val pillBounds =
            composeRule
                .onNodeWithText(longTitle)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()

        assertTrue("Expected Export chat heading within 320dp ($headingBounds)", headingBounds.right <= 321.dp)
        assertTrue("Expected conversation title pill within 320dp ($pillBounds)", pillBounds.right <= 321.dp)
        assertTrue(
            "Expected conversation title pill width to be capped <= 165dp (width=${pillBounds.right - pillBounds.left})",
            (pillBounds.right - pillBounds.left) <= 165.dp,
        )
    }
}
