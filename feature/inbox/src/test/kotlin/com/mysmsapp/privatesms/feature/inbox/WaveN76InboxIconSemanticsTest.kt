package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.SmsDeliveryReportStatus
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN76InboxIconSemanticsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = appContext.packageName
                    }
                shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun outboundSentFooter_marksDeliveryIconDecorativeWhilePreservingTestTag() {
        val message = evaluatedMessage("out-n76", "+15550007600", "Delivered message")
        val outboundMeta =
            mapOf(
                "out-n76" to
                    OutboundMessageMeta(
                        providerUri = "content://sms/76",
                        status = OutboundMessageStatus.SENT,
                        deliveryReportStatus = SmsDeliveryReportStatus.DELIVERED,
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+15550007600"),
                            dateLabel = "Today",
                            messages = listOf(message),
                            selectedMessageId = "out-n76",
                            activeSheetMode = ActiveSheetMode.NONE,
                            outboundMetaByMessageId = outboundMeta,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("delivery_status_indicator_out-n76", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
    }

    @Test
    fun mmsAttachments_clearDecorativeIconDescriptionsWhilePreservingParentNames() {
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = sampleMmsGroupUiState(),
                    onReplyDraftChanged = {},
                    onSendReply = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("mms_image_part_101")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        assertNoUnmergedContentDescription("Expand photo")

        composeRule
            .onNodeWithTag("mms_video_part_102")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        assertNoUnmergedContentDescription("Play video clip.mp4")

        composeRule
            .onNodeWithTag("mms_attachment_chip_103")
            .assertIsDisplayed()
        assertNoUnmergedContentDescription("Contact card")
        assertNoUnmergedContentDescription("Open contact card")
        composeRule
            .onNodeWithTag("mms_save_part_103", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun groupMmsSendButton_exposesSendMmsOnParentAndMarksIconDecorative() {
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = sampleMmsGroupUiState(),
                    onReplyDraftChanged = {},
                    onSendReply = {},
                )
            }
        }
        composeRule.waitForIdle()

        val sendButton =
            composeRule
                .onNodeWithTag("conversation_send_button", useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Send MMS")))
                .fetchSemanticsNode()
        composeRule
            .onNodeWithTag("conversation_send_mms_badge", useUnmergedTree = true)
            .assertIsDisplayed()
        val sendChildDescriptions =
            sendButton
                .collectDescendants()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription) }
                .flatten()
        assertTrue(
            "Group MMS send icon must be decorative without duplicating Send MMS, got: $sendChildDescriptions",
            sendChildDescriptions.isEmpty(),
        )
    }

    @Test
    fun threadGalleryMediaTile_marksOverlaysDecorativeWhileParentExposesSelectionSemantics() {
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Alex",
                    content = sampleGalleryMediaContent(),
                    isLoading = false,
                    initialTab = ThreadGalleryTab.MEDIA,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("thread_gallery_media_item_0").performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("thread_gallery_media_item_0")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Selected"))
        composeRule
            .onNodeWithTag("thread_gallery_media_checkbox_0", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        assertNoUnmergedContentDescription("Play video")
        assertNoUnmergedContentDescription("Video attachment")
    }

    @Test
    fun threadGalleryFileLeadingIcon_isDecorativeInSelectionMode() {
        composeRule.setContent {
            MySmsTheme {
                ThreadGalleryFileLeadingIcon(
                    index = 0,
                    isSelectionMode = true,
                    isSelected = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("thread_gallery_file_checkbox_0", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
    }

    private fun assertNoUnmergedContentDescription(description: String) {
        assertEquals(
            0,
            composeRule
                .onAllNodesWithContentDescription(description, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .size,
        )
    }

    private fun evaluatedMessage(
        id: String,
        sender: String,
        body: String,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = 1_730_000_000_000L,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal sender",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal message",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }

    private fun sampleMmsGroupUiState(): ConversationMoveUiState {
        val mmsMessage = evaluatedMessage("mms-n76", "+15550007601", "Media bundle")
        val parts =
            listOf(
                ThreadMmsPart(
                    partId = 101L,
                    partUri = Uri.parse("content://mms/part/101"),
                    contentType = "image/jpeg",
                    filename = "sunset.jpg",
                ),
                ThreadMmsPart(
                    partId = 102L,
                    partUri = Uri.parse("content://mms/part/102"),
                    contentType = "video/mp4",
                    filename = "clip.mp4",
                ),
                ThreadMmsPart(
                    partId = 103L,
                    partUri = Uri.parse("content://mms/part/103"),
                    contentType = "text/x-vcard",
                    filename = "alex.vcf",
                ),
            )
        return ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+15550007601"),
            dateLabel = "Today",
            messages = listOf(mmsMessage),
            selectedMessageId = "mms-n76",
            activeSheetMode = ActiveSheetMode.NONE,
            mmsMetaByMessageId =
                mapOf(
                    "mms-n76" to
                        MmsMessageMeta(
                            mmsId = 76L,
                            subject = null,
                            parts = parts,
                        ),
                ),
            isGroupMmsThread = true,
            groupParticipants =
                listOf(
                    GroupParticipantUiModel(address = "+15550007601", displayName = "Alex"),
                    GroupParticipantUiModel(address = "+15550007602", displayName = "Maya"),
                ),
            replyDraft = "Hello group",
        )
    }

    private fun sampleGalleryMediaContent(): ThreadGalleryContent =
        ThreadGalleryContent(
            media =
                listOf(
                    ThreadGalleryMediaItem(
                        messageId = "mms:1",
                        part =
                            ThreadMmsPart(
                                partId = 201L,
                                partUri = Uri.parse("content://mms/part/201"),
                                contentType = "video/mp4",
                                filename = "demo.mp4",
                            ),
                        timestampEpochMs = 1_730_000_000_000L,
                        isVideo = true,
                        sizeBytes = 204_800L,
                    ),
                ),
            links = emptyList(),
            files = emptyList(),
        )

    private fun SemanticsNode.collectDescendants(): List<SemanticsNode> =
        children.flatMap { child -> listOf(child) + child.collectDescendants() }
}
