package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
class WaveN4InboxUiA11yLocalizationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun groupRenameDialog_buttonsWrapCleanlyAt200PercentFontScaleAnd320dp() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    GroupRenameDialog(
                        currentName = "Family Group",
                        fallbackTitle = "Aarav, Meera",
                        onSave = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("group_rename_clear_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("group_rename_cancel_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("group_rename_save_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun incomingBubbleFooter_wrapsMetadataAt200PercentFontScaleAnd320dp() {
        val otpMessage =
            sampleEvaluatedMessage(
                id = "otp-1",
                body = "Your verification code is 482910.",
                formattedTime = "10:42 AM",
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(260.dp)) {
                        IncomingBubbleFooter(
                            item = otpMessage,
                            isStarred = true,
                            isOtpMessage = true,
                            extractedOtpCode = "482910",
                            otpCopied = false,
                            metaColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            onCopyOtpClick = {},
                            simLabel = "SIM 1 · Airtel",
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("copy_otp_chip_otp-1").assertIsDisplayed()
        composeRule.onNodeWithTag("incoming_sim_indicator_otp-1").assertIsDisplayed()
        composeRule.onNodeWithTag("starred_indicator_otp-1").assertIsDisplayed()
        composeRule.onNodeWithText("10:42 AM").assertIsDisplayed()
    }

    @Test
    fun incomingBubbleFooter_nonOtpOmitsCategoryPillAndWrapsAt200PercentScale() {
        val message =
            sampleEvaluatedMessage(
                id = "non-otp-1",
                body = "Thanks!",
                formattedTime = "10:45 AM",
                category = SmsCategory.TRANSACTIONS,
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(260.dp)) {
                        IncomingBubbleFooter(
                            item = message,
                            isStarred = true,
                            isOtpMessage = false,
                            extractedOtpCode = null,
                            otpCopied = false,
                            metaColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            onCopyOtpClick = {},
                            simLabel = "SIM 2",
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(SmsCategory.TRANSACTIONS.displayName).assertDoesNotExist()
        composeRule.onNodeWithTag("incoming_sim_indicator_non-otp-1").assertIsDisplayed()
        composeRule.onNodeWithTag("starred_indicator_non-otp-1").assertIsDisplayed()
        composeRule.onNodeWithText("10:45 AM").assertIsDisplayed()
    }

    @Test
    fun bubbleInlineMetadataRow_revealsCategoryOnTapForIncomingAndOmitsForOutbound() {
        val state = dualSimInlineMetadataState()
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state, onSelectMessage = {})
            }
        }
        composeRule.waitForIdle()

        // Category pill is not shown inside the incoming bubble before tapping.
        composeRule.onNodeWithTag("bubble_inline_metadata_in-cat-1").assertDoesNotExist()
        composeRule.onNodeWithText(SmsCategory.TRANSACTIONS.displayName, substring = true).assertDoesNotExist()

        // Tapping incoming bubble reveals category in BubbleInlineMetadataRow.
        composeRule.onNodeWithTag("sms_bubble_in-cat-1").performClick()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        val inIncomingMeta = hasAnyAncestor(hasTestTag("bubble_inline_metadata_in-cat-1"))
        composeRule.onNode(hasText(SmsCategory.TRANSACTIONS.displayName, substring = true) and inIncomingMeta).assertIsDisplayed()
        composeRule.onNode(hasText("SIM 1", substring = true) and inIncomingMeta).assertIsDisplayed()

        // Tapping outbound bubble shows inline metadata without category.
        composeRule.onNodeWithTag("outbound_sms_bubble_out-cat-1").performClick()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        val inOutboundMeta = hasAnyAncestor(hasTestTag("bubble_inline_metadata_out-cat-1"))
        composeRule.onNode(hasText("SIM 1", substring = true) and inOutboundMeta).assertIsDisplayed()
        composeRule.onNode(hasText(SmsCategory.TRANSACTIONS.displayName, substring = true) and inOutboundMeta).assertDoesNotExist()
    }

    private fun dualSimInlineMetadataState(): ConversationMoveUiState {
        val incoming =
            sampleEvaluatedMessage(
                id = "in-cat-1",
                body = "Debited Rs 500",
                formattedTime = "10:50 AM",
                category = SmsCategory.TRANSACTIONS,
            )
        val outbound =
            sampleEvaluatedMessage(
                id = "out-cat-1",
                body = "Noted",
                formattedTime = "10:51 AM",
                category = SmsCategory.TRANSACTIONS,
            )
        return ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
            messages = listOf(incoming, outbound),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            availableSims =
                listOf(
                    com.mysmsapp.privatesms.core.telephony.ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        carrierName = "Airtel",
                        displayName = "SIM 1",
                        isDefaultSms = true,
                    ),
                    com.mysmsapp.privatesms.core.telephony.ActiveSimSlot(
                        subscriptionId = 2,
                        simSlotIndex = 1,
                        carrierName = "Jio",
                        displayName = "SIM 2",
                        isDefaultSms = false,
                    ),
                ),
            messageSimLabelByMessageId = mapOf("in-cat-1" to "SIM 1"),
            outboundMetaByMessageId =
                mapOf(
                    "out-cat-1" to
                        OutboundMessageMeta(
                            providerUri = "content://sms/51",
                            status = OutboundMessageStatus.SENT,
                            simLabel = "SIM 1",
                            subscriptionId = 1,
                        ),
                ),
        )
    }

    @Test
    fun messageReactionChipsRow_meets48dpMinimumTouchTarget() {
        var clicked = false
        composeRule.setContent {
            MySmsTheme {
                MessageReactionChipsRow(
                    messageId = "msg-react-1",
                    reactions =
                        listOf(
                            MessageReactionGroup(
                                emoji = "👍",
                                count = 2,
                                includesSelf = true,
                            ),
                            MessageReactionGroup(
                                emoji = "❤️",
                                count = 1,
                                includesSelf = false,
                            ),
                        ),
                    alignEnd = false,
                    onReactionClick = { clicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        val chip = composeRule.onNodeWithTag("reaction_chip_msg-react-1_👍")
        chip
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(clicked)
    }

    @Test
    fun decorativeIcons_doNotDuplicateAdjacentTextContentDescriptions() {
        val pdfPart =
            ThreadMmsPart(
                partId = 901L,
                partUri = Uri.parse("content://mms/part/901"),
                contentType = "application/pdf",
                filename = "Statement.pdf",
            )
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919876543210"),
                messages = listOf(sampleEvaluatedMessage(id = "mms-fail-1", body = "Attachment")),
                selectedMessageId = null,
                mmsMetaByMessageId =
                    mapOf(
                        "mms-fail-1" to MmsMessageMeta(901L, listOf(pdfPart), MmsDownloadState.DOWNLOADED),
                    ),
            )
        composeRule.setContent {
            MySmsTheme {
                IncomingMmsDownloadStatusCard(
                    mmsMeta = MmsMessageMeta(902L, emptyList(), MmsDownloadState.RETRYABLE_FAILURE),
                    shape = RoundedCornerShape(16.dp),
                    onRetryMmsDownload = {},
                )
                OutboundFailedFooter(
                    messageId = "out-fail-1",
                    meta = OutboundMessageMeta("content://sms/1", OutboundMessageStatus.FAILED),
                    mmsMeta = null,
                    onRetryClick = {},
                )
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        listOf("MMS download incomplete", "Failed to send", "Open attachment", "PDF document").forEach { cd ->
            assertEquals(
                "Decorative icon should not duplicate '$cd'",
                0,
                composeRule.onAllNodesWithContentDescription(cd, useUnmergedTree = true).fetchSemanticsNodes().size,
            )
        }
    }

    @Test
    fun conversationScreen_backHandlerDismissesMultiSelectActionBarAndSearchBeforePopping() {
        val msg = sampleEvaluatedMessage(id = "m1", body = "Hello there")
        var uiState by mutableStateOf(
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919876543210"),
                messages = listOf(msg),
                selectedMessageId = "m1",
                activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR,
                selectedMessageIds = setOf("m1"),
                isThreadSearchOpen = true,
            ),
        )
        var clearedSelection = false
        var dismissedSheet = false
        var closedSearch = false

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = uiState,
                    onClearMessageSelection = {
                        clearedSelection = true
                        uiState = uiState.copy(selectedMessageIds = emptySet())
                    },
                    onDismissSheet = {
                        dismissedSheet = true
                        uiState = uiState.copy(activeSheetMode = ActiveSheetMode.NONE)
                    },
                    onCloseThreadSearch = {
                        closedSearch = true
                        uiState = uiState.copy(isThreadSearchOpen = false)
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        assertTrue("First back press should dismiss MESSAGE_ACTION_BAR", dismissedSheet)
        assertFalse(clearedSelection)

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        assertTrue("Second back press should clear multi-select", clearedSelection)
        assertFalse(closedSearch)

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        assertTrue("Third back press should close thread search", closedSearch)
    }

    @Test
    fun allMessagesScreen_backHandlerClearsSelectionMode() {
        val record =
            PassbookSmsRecord(
                smsId = "sms-1",
                senderAddress = "+919876543210",
                body = "Suspicious prize offer",
                category = "Spam",
                timestampEpochMillis = 1_700_000_000_000L,
            )
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = listOf(record),
                    highlightedSmsId = null,
                    onBulkDeleteMessages = { AllMessagesDeleteResult() },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_select_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Suspicious prize offer").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_bulk_delete_btn").assertIsDisplayed()

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()

        assertEquals(
            0,
            composeRule.onAllNodesWithTag("all_messages_bulk_delete_btn").fetchSemanticsNodes().size,
        )
    }

    @Test
    fun extractedMediaErrorStrings_areLocalizedAndPlainLanguage() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val errorResIds =
            listOf(
                R.string.inbox_media_error_unsupported_type,
                R.string.inbox_media_error_file_unavailable,
                R.string.inbox_media_error_access_denied,
                R.string.inbox_media_error_open_generic,
                R.string.inbox_media_error_no_share_app,
                R.string.inbox_media_error_external_app_denied,
            )
        val technicalJargon = listOf("Exception", "URI", "FileProvider", "MIME", "IOException", "SecurityException")
        errorResIds.forEach { resId ->
            val value = context.getString(resId)
            assertTrue("String resource should be non-blank", value.isNotBlank())
            technicalJargon.forEach { term ->
                assertFalse("Error copy should avoid technical jargon '$term': $value", value.contains(term))
            }
        }
        assertEquals(
            "No installed app can open this PDF attachment.",
            context.getString(
                R.string.inbox_media_error_no_viewer_app_format,
                friendlyMediaTypeLabel("application/pdf", context),
            ),
        )
    }

    private fun sampleEvaluatedMessage(
        id: String,
        body: String,
        formattedTime: String = "09:15 AM",
        category: SmsCategory = SmsCategory.PERSONAL,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+919876543210")
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = "+919876543210",
                    body = body,
                    timestampEpochMs = 1_700_000_000_000L,
                    formattedTime = formattedTime,
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = category,
                    customFolderName = null,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.9,
                    traiHeader = header,
                    phishingBanner = null,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "rule-$id",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-$id",
                            winningSignalSummary = "Personal",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
