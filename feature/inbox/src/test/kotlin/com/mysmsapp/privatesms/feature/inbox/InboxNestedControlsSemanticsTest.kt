package com.mysmsapp.privatesms.feature.inbox

import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertNoNestedInteractiveNodes
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxNestedControlsSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun threadGalleryLinksTab_separatesPrimaryLinkAndShowInChatSiblingActions() {
        var openedUrl: String? = null
        var shownMessageId: String? = null
        val content =
            ThreadGalleryContent(
                media = emptyList(),
                links =
                    listOf(
                        ThreadGalleryLinkItem(
                            messageId = "msg-link-1",
                            rawUrl = "https://example.com/invoice",
                            displayUrl = "https://example.com/invoice",
                            normalizedUrl = "https://example.com/invoice",
                            timestampEpochMs = 1_760_000_000_000L,
                            isOtpMessage = false,
                            requiresConfirmation = false,
                        ),
                    ),
                files = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Alex",
                    content = content,
                    isLoading = false,
                    initialTab = ThreadGalleryTab.LINKS,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = { openedUrl = it.displayUrl },
                    onShowInChat = { shownMessageId = it },
                )
            }
        }
        composeRule.waitForIdle()

        assertTreeSemanticsClean()

        composeRule
            .onNode(
                hasTestTag("thread_gallery_link_show_in_chat_0") and
                    hasAnyAncestor(hasTestTag("thread_gallery_link_item_0")),
            ).assertDoesNotExist()

        composeRule
            .onNodeWithTag("thread_gallery_link_item_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        assertEquals("https://example.com/invoice", openedUrl)

        composeRule
            .onNodeWithTag("thread_gallery_link_show_in_chat_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals("msg-link-1", shownMessageId)
    }

    @Test
    fun threadGalleryStarredTab_separatesPrimaryBodyUnstarAndShowInChatSiblingActions() {
        var unstarredId: String? = null
        val shownIds = mutableListOf<String>()
        val content = sampleStarredGalleryContent()

        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Alex",
                    content = content,
                    isLoading = false,
                    initialTab = ThreadGalleryTab.STARRED,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = { shownIds += it },
                    onUnstarMessage = { unstarredId = it },
                )
            }
        }
        composeRule.waitForIdle()
        assertTreeSemanticsClean()

        assertNotNested(childTag = "thread_gallery_starred_unstar_0", ancestorTag = "thread_gallery_starred_item_0")
        assertNotNested(childTag = "thread_gallery_starred_show_in_chat_0", ancestorTag = "thread_gallery_starred_item_0")

        composeRule
            .onNodeWithTag("thread_gallery_starred_item_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        composeRule
            .onNodeWithTag("thread_gallery_starred_unstar_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("thread_gallery_starred_show_in_chat_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals("msg-star-1", unstarredId)
        assertEquals(listOf("msg-star-1", "msg-star-1"), shownIds)
    }

    @Test
    fun mmsAttachments_exposeSiblingOpenAndSaveControlsWithZeroNestedInteractiveNodes() {
        val actions = mutableListOf<Pair<Long, MmsMediaAction>>()
        val state = sampleMmsAttachmentsState()

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onLaunchMmsMedia = { part, action -> actions += part.partId to action },
                )
            }
        }
        composeRule.waitForIdle()

        listOf(
            "mms_video_part_301" to "mms_save_part_301",
            "mms_attachment_chip_302" to "mms_save_part_302",
            "mms_attachment_chip_303" to "mms_save_part_303",
        ).forEach { (primaryTag, saveTag) ->
            assertMmsAttachmentPairCleanAndClickable(primaryTag = primaryTag, saveTag = saveTag)
        }

        assertEquals(
            listOf(
                301L to MmsMediaAction.VIEW,
                301L to MmsMediaAction.SAVE,
                302L to MmsMediaAction.VIEW,
                302L to MmsMediaAction.SAVE,
                303L to MmsMediaAction.VIEW,
                303L to MmsMediaAction.SAVE,
            ),
            actions,
        )
    }

    private fun sampleStarredGalleryContent(): ThreadGalleryContent =
        ThreadGalleryContent(
            media = emptyList(),
            links = emptyList(),
            files = emptyList(),
            starred =
                listOf(
                    ThreadGalleryStarredItem(
                        messageId = "msg-star-1",
                        senderLabel = "Alex",
                        body = "Gate code is 4920",
                        timestampEpochMs = 1_760_000_000_000L,
                        isOutbound = false,
                    ),
                ),
        )

    private fun sampleMmsAttachmentsState(): ConversationMoveUiState {
        val parts =
            listOf(
                ThreadMmsPart(
                    partId = 301L,
                    partUri = Uri.parse("content://mms/part/301"),
                    contentType = "video/mp4",
                    filename = "clip.mp4",
                ),
                ThreadMmsPart(
                    partId = 302L,
                    partUri = Uri.parse("content://mms/part/302"),
                    contentType = "text/x-vcard",
                    filename = "alex.vcf",
                ),
                ThreadMmsPart(
                    partId = 303L,
                    partUri = Uri.parse("content://mms/part/303"),
                    contentType = "application/pdf",
                    filename = "receipt.pdf",
                ),
            )
        val message = sampleMessage("mms-300", "+15550003000", "Attachments")
        return ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+15550003000"),
            dateLabel = "Today",
            messages = listOf(message),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            mmsMetaByMessageId =
                mapOf(
                    "mms-300" to MmsMessageMeta(mmsId = 300L, subject = null, parts = parts),
                ),
        )
    }

    private fun assertNotNested(
        childTag: String,
        ancestorTag: String,
    ) {
        composeRule
            .onNode(hasTestTag(childTag) and hasAnyAncestor(hasTestTag(ancestorTag)))
            .assertDoesNotExist()
    }

    private fun assertMmsAttachmentPairCleanAndClickable(
        primaryTag: String,
        saveTag: String,
    ) {
        assertNotNested(childTag = saveTag, ancestorTag = primaryTag)
        assertNotNested(childTag = primaryTag, ancestorTag = saveTag)
        listOf(primaryTag, saveTag).forEach { tag ->
            composeRule.onNodeWithTag(tag, useUnmergedTree = false).fetchSemanticsNode().apply {
                assertNoNestedInteractiveNodes()
                assertClickableNodesHaveRole()
            }
            composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().apply {
                assertNoNestedInteractiveNodes()
                assertClickableNodesHaveRole()
            }
        }
        composeRule
            .onNodeWithTag(primaryTag)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .performClick()
        composeRule
            .onNodeWithTag(saveTag)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(sdk = [34], qualifiers = "w640dp-h360dp-land-xxhdpi")
    fun customFolderPickerOverlay_landscapeAnd200PercentFontScale_remainsScrollableAndDismissible() {
        var dismissed = false
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2f)) {
                MySmsTheme {
                    CustomFolderPickerOverlay(
                        existingFolders = listOf("Bills", "Travel"),
                        selectedFolderName = "Bills",
                        onSelectFolder = {},
                        onDismiss = { dismissed = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_folder_picker_overlay").assertIsDisplayed()
        composeRule.onNodeWithTag("custom_folder_picker_card").assertIsDisplayed()
        composeRule.onNodeWithTag("custom_folder_picker_scrim").assertDoesNotExist()
        assertTreeSemanticsClean()

        composeRule.onNodeWithTag("custom_folder_save_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("custom_folder_picker_overlay").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertTrue(dismissed)
    }

    private fun assertTreeSemanticsClean() {
        composeRule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes().forEach { root ->
            root.assertNoNestedInteractiveNodes()
            root.assertClickableNodesHaveRole()
        }
        composeRule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach { root ->
            root.assertNoNestedInteractiveNodes()
            root.assertClickableNodesHaveRole()
        }
    }

    private fun sampleMessage(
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
}
