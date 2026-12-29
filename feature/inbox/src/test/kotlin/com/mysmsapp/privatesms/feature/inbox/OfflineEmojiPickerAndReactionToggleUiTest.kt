package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OfflineEmojiPickerAndReactionToggleUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `every emoji in offline catalog round-trips through SmsTapbackParser for both add and remove`() {
        assertTrue(OfflineReactionEmojiCatalog.allEntries.size >= 50)
        for (entry in OfflineReactionEmojiCatalog.allEntries) {
            val expected = normalizeReactionEmoji(entry.emoji)
            val addSms = formatFallbackReactionSms(entry.emoji, "Dinner tonight?")
            val parsedAdd = SmsTapbackParser.parse(addSms)
            assertNotNull("Expected ADD parse for ${entry.emoji}: $addSms", parsedAdd)
            assertEquals(TapbackAction.ADD, parsedAdd?.action)
            assertEquals(expected, parsedAdd?.emoji)

            val removeSms = formatFallbackReactionRemovalSms(entry.emoji, "Dinner tonight?")
            val parsedRemove = SmsTapbackParser.parse(removeSms)
            assertNotNull("Expected REMOVE parse for ${entry.emoji}: $removeSms", parsedRemove)
            assertEquals(TapbackAction.REMOVE, parsedRemove?.action)
            assertEquals(expected, parsedRemove?.emoji)
        }
    }

    @Test
    fun `QuickReactionBar highlights active self emojis and renders 48dp custom picker trigger on 360dp phone`() {
        var clickedEmoji: String? = null
        var openedPicker = false
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(360.dp).height(120.dp)) {
                    QuickReactionBar(
                        onSelectEmoji = { clickedEmoji = it },
                        selectedSelfEmojis = setOf("❤️"),
                        onOpenCustomEmojiPicker = { openedPicker = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val heartNode = composeRule.onNodeWithTag("quick_reaction_emoji_❤️")
        heartNode.assertIsDisplayed()
        heartNode.assertIsSelected()
        heartNode.assertContentDescriptionContains("Remove", substring = true)
        heartNode.assertWidthIsAtLeast(48.dp)
        heartNode.assertHeightIsAtLeast(48.dp)
        heartNode.performClick()
        assertEquals("❤️", clickedEmoji)

        val thumbsUpNode = composeRule.onNodeWithTag("quick_reaction_emoji_👍")
        thumbsUpNode.assertIsNotSelected()
        thumbsUpNode.assertContentDescriptionContains("React with", substring = true)

        val plusNode = composeRule.onNodeWithTag("quick_reaction_more_emojis_button")
        plusNode.assertIsDisplayed()
        plusNode.assertWidthIsAtLeast(48.dp)
        plusNode.assertHeightIsAtLeast(48.dp)
        plusNode.performClick()
        assertTrue(openedPicker)
    }

    @Test
    fun `MessageReactionsDetailBottomSheetContent removes self row on tap and ignores other participant row`() {
        val selfRecord =
            SmsReactionRecord(
                emoji = "❤️",
                senderKey = "__self__",
                senderDisplayName = "You",
                isFromSelf = true,
                timestampEpochMs = 1_730_000_000_000L,
                sourceMessageId = "r-self",
            )
        val otherRecord =
            SmsReactionRecord(
                emoji = "👍",
                senderKey = "9800000001",
                senderDisplayName = "Aarav",
                isFromSelf = false,
                timestampEpochMs = 1_730_000_001_000L,
                sourceMessageId = "r-other",
            )
        var removedRecord: SmsReactionRecord? = null

        composeRule.setContent {
            MySmsTheme {
                MessageReactionsDetailBottomSheetContent(
                    reactions = listOf(selfRecord, otherRecord),
                    onRemoveSelfReaction = { removedRecord = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reaction_detail_tap_to_remove_0", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("reaction_detail_tap_to_remove_1", useUnmergedTree = true).assertDoesNotExist()

        composeRule.onNodeWithTag("reaction_detail_row_1").performClick()
        assertNull(removedRecord)

        composeRule.onNodeWithTag("reaction_detail_row_0").performClick()
        assertEquals(selfRecord, removedRecord)
    }

    @Test
    fun `OfflineReactionEmojiPickerSheetContent supports keyword search, empty state, and recents section`() {
        var chosenEmoji: String? = null
        composeRule.setContent {
            MySmsTheme {
                OfflineReactionEmojiPickerSheetContent(
                    recentEmojis = listOf("🔥", "🎉"),
                    selectedSelfEmojis = setOf("🔥"),
                    onSelectEmoji = { chosenEmoji = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("emoji_picker_recent_header").assertIsDisplayed()
        val recentFire = composeRule.onNodeWithTag("emoji_picker_recent_🔥")
        recentFire.assertIsDisplayed()
        recentFire.assertIsSelected()
        recentFire.assertWidthIsAtLeast(48.dp)
        recentFire.assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("emoji_picker_search_field").performTextInput("rocket")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("emoji_picker_item_🚀").assertIsDisplayed().performClick()
        assertEquals("🚀", chosenEmoji)

        composeRule.onNodeWithTag("emoji_picker_search_clear").performClick()
        composeRule.onNodeWithTag("emoji_picker_search_field").performTextInput("zzzznotanemoji")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("emoji_picker_empty_state").assertIsDisplayed()
    }

    @Test
    fun `RecentReactionEmojiStore persists, deduplicates, and caps recent emojis in AppMetadataDao`() =
        runBlocking {
            val dao = FakeAppMetadataDao()
            assertEquals(emptyList<String>(), RecentReactionEmojiStore.load(dao))

            RecentReactionEmojiStore.persist(dao, "🔥", nowMillis = 100L)
            RecentReactionEmojiStore.persist(dao, "🎉", nowMillis = 200L)
            RecentReactionEmojiStore.persist(dao, "🔥", nowMillis = 300L)
            assertEquals(listOf("🔥", "🎉"), RecentReactionEmojiStore.load(dao))

            val many = listOf("😂", "😊", "😍", "🥰", "😘", "😎", "🤩", "🤔", "😮", "🤯", "😢", "😭", "😡")
            for (emoji in many) {
                RecentReactionEmojiStore.persist(dao, emoji)
            }
            val loaded = RecentReactionEmojiStore.load(dao)
            assertEquals(MAX_RECENT_REACTION_EMOJIS, loaded.size)
            assertEquals("😡", loaded.first())
        }

    @Test
    fun `ConversationMoveRuleScreen opens offline emoji picker from plus button and dispatches custom reaction`() {
        val m1 = createTestMessage("m1", "+919800000001", "Lunch at 1?", 1_000L)
        var dispatchedPair: Pair<String, String>? = null
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919800000001"),
                messages = listOf(m1),
                selectedMessageId = "m1",
                activeSheetMode = ActiveSheetMode.MESSAGE_ACTIONS,
                isSmsRoleHeld = true,
                recentReactionEmojis = listOf("🎉"),
                actionBridge = testActionBridge { msg, emoji -> dispatchedPair = msg.sms.messageId to emoji },
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("quick_reaction_more_emojis_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_emoji_picker_bottom_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("emoji_picker_recent_🎉").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals("m1" to "🎉", dispatchedPair)
    }

    @Test
    fun `ConversationMoveRuleScreen detail sheet triggers removal only on self row`() {
        val m1 = createTestMessage("m1", "+919800000001", "Lunch at 1?", 1_000L)
        val selfReaction = createTestMessage("r1", "+919800000001", "Loved \u201CLunch at 1?\u201D", 2_000L)
        val otherReaction = createTestMessage("r2", "+919800000001", "Liked \u201CLunch at 1?\u201D", 3_000L)
        val dispatched = mutableListOf<Pair<String, String>>()
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919800000001"),
                messages = listOf(m1, selfReaction, otherReaction),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isSmsRoleHeld = true,
                showIphoneReactionsAsEmoji = true,
                outboundMetaByMessageId =
                    mapOf("r1" to OutboundMessageMeta(providerUri = "content://sms/10", status = OutboundMessageStatus.SENT)),
                actionBridge = testActionBridge { msg, emoji -> dispatched += msg.sms.messageId to emoji },
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reaction_chip_m1_❤️").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Tap to remove").assertIsDisplayed()
        composeRule.onNodeWithTag("reaction_detail_row_1").performClick()
        assertTrue(dispatched.isEmpty())

        composeRule.onNodeWithTag("reaction_detail_row_0").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("m1" to "❤️"), dispatched)
    }

    private fun testActionBridge(onSendQuickReaction: (EvaluatedSmsMessage, String) -> Unit): ConversationActionBridge =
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
            onSendQuickReaction = onSendQuickReaction,
        )

    private fun createTestMessage(
        id: String,
        sender: String,
        body: String,
        ts: Long,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = ts,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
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
