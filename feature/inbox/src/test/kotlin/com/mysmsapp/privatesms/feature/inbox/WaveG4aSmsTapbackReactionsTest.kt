package com.mysmsapp.privatesms.feature.inbox

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WaveG4aSmsTapbackReactionsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `parser recognizes all standard English additions and removals with straight and curly quotes`() {
        val addCases =
            listOf(
                "Liked \"See you at 7\"" to "👍",
                "Loved \u201CSee you at 7\u201D" to "❤️",
                "Disliked \"Rainy forecast\"" to "👎",
                "Laughed at \u201CThat meme\u201D" to "😂",
                "Emphasized \"Don't forget\"" to "‼️",
                "Questioned \"Are we still on?\"" to "❓",
                "Reacted 🔥 to \u201CGreat job!\u201D" to "🔥",
            )
        addCases.forEach { (body, expectedEmoji) ->
            val parsed = SmsTapbackParser.parse(body)
            assertNotNull("Expected tapback parse for: $body", parsed)
            assertEquals(TapbackAction.ADD, parsed?.action)
            assertEquals(expectedEmoji, parsed?.emoji)
            assertTrue(parsed?.target is TapbackTarget.QuotedText)
        }

        val removeCases =
            listOf(
                "Removed a like from \"See you at 7\"" to "👍",
                "Removed a heart from \u201CSee you at 7\u201D" to "❤️",
                "Removed a dislike from \"Rainy forecast\"" to "👎",
                "Removed a laugh from \u201CThat meme\u201D" to "😂",
                "Removed an emphasis from \"Don't forget\"" to "‼️",
                "Removed a question from \"Are we still on?\"" to "❓",
                "Removed 🔥 from \u201CGreat job!\u201D" to "🔥",
            )
        removeCases.forEach { (body, expectedEmoji) ->
            val parsed = SmsTapbackParser.parse(body)
            assertNotNull("Expected removal parse for: $body", parsed)
            assertEquals(TapbackAction.REMOVE, parsed?.action)
            assertEquals(expectedEmoji, parsed?.emoji)
        }
    }

    @Test
    fun `parser handles truncated ellipsis quotes and attachment fallbacks and rejects prose`() {
        val truncated = SmsTapbackParser.parse("Liked \u201CThis is a very long message that gets\u2026\u201D")
        assertNotNull(truncated)
        val quoted = truncated?.target as? TapbackTarget.QuotedText
        assertNotNull(quoted)
        assertTrue(quoted!!.isTruncated)
        assertEquals("This is a very long message that gets", quoted.text)

        val attachment = SmsTapbackParser.parse("Loved an image")
        assertNotNull(attachment)
        assertEquals("❤️", attachment?.emoji)
        assertTrue(attachment?.target is TapbackTarget.AttachmentFallback)

        assertNull(SmsTapbackParser.parse("Liked the movie we watched last night"))
        assertNull(SmsTapbackParser.parse("Removed something from the fridge"))
        assertNull(SmsTapbackParser.parse("Reacted well to the news"))
    }

    @Test
    fun `folding aggregates per sender and emoji and removal only clears that sender`() {
        val m1 = evaluatedMsg("m1", "+919800000001", "Dinner at 8?", 1_000L)
        val r1 = evaluatedMsg("r1", "+919800000001", "Loved \u201CDinner at 8?\u201D", 2_000L)
        val r2 = evaluatedMsg("r2", "+919800000002", "Loved \"Dinner at 8?\"", 3_000L)
        val r3 = evaluatedMsg("r3", "+919800000001", "Removed a heart from \u201CDinner at 8?\u201D", 4_000L)
        val unmatched = evaluatedMsg("u1", "+919800000002", "Liked \"Nonexistent earlier text\"", 5_000L)

        val folded =
            foldSmsTapbackReactions(
                messages = listOf(m1, r1, r2, r3, unmatched),
                outboundMetaByMessageId = emptyMap(),
                senderDisplayNamesByAddress =
                    mapOf(
                        "+919800000001" to "Aarav",
                        "+919800000002" to "Meera",
                    ),
                enabled = true,
            )

        // m1 and unmatched remain visible; r1, r2, r3 are folded non-destructively.
        assertEquals(listOf("m1", "u1"), folded.visibleMessages.map { it.sms.messageId })
        val m1Reactions = folded.reactionsByMessageId["m1"]
        assertNotNull(m1Reactions)
        assertEquals(1, m1Reactions!!.size)
        assertEquals("❤️", m1Reactions[0].emoji)
        assertEquals(1, m1Reactions[0].count)
        assertEquals("Meera", folded.reactionRecordsByMessageId["m1"]?.single()?.senderDisplayName)
    }

    @Test
    fun `folding matches truncated ellipsis quote and attachment fallback onto nearest earlier target`() {
        val longBody = "This is a very long message that gets truncated by iOS when sending a tapback"
        val m1 = evaluatedMsg("m1", "+919800000001", longBody, 1_000L)
        val m2 = evaluatedMsg("m2", "+919800000001", "", 2_000L)
        val r1 = evaluatedMsg("r1", "+919800000002", "Liked \"This is a very long message that gets...\"", 3_000L)
        val r2 = evaluatedMsg("r2", "+919800000002", "Loved an image", 4_000L)

        val mmsMeta =
            mapOf(
                "m2" to
                    MmsMessageMeta(
                        mmsId = 99L,
                        parts =
                            listOf(
                                ThreadMmsPart(
                                    partId = 1L,
                                    contentType = "image/jpeg",
                                    partUri = Uri.parse("content://mms/part/1"),
                                    filename = "photo.jpg",
                                ),
                            ),
                    ),
            )

        val folded =
            foldSmsTapbackReactions(
                messages = listOf(m1, m2, r1, r2),
                outboundMetaByMessageId = emptyMap(),
                mmsMetaByMessageId = mmsMeta,
                enabled = true,
            )

        assertEquals(listOf("m1", "m2"), folded.visibleMessages.map { it.sms.messageId })
        assertEquals("👍", folded.reactionsByMessageId["m1"]?.single()?.emoji)
        assertEquals("❤️", folded.reactionsByMessageId["m2"]?.single()?.emoji)
    }

    @Test
    fun `disabling preference renders all tapback rows as standalone bubbles`() =
        runBlocking {
            val dao = FakeAppMetadataDao()
            assertTrue(
                parseShowIphoneReactionsPreference(
                    dao.getByKey(PREF_SHOW_IPHONE_REACTIONS_AS_EMOJI)?.metadataValue,
                ),
            )
            setShowIphoneReactionsAsEmoji(dao, enabled = false)
            assertFalse(
                parseShowIphoneReactionsPreference(
                    dao.getByKey(PREF_SHOW_IPHONE_REACTIONS_AS_EMOJI)?.metadataValue,
                ),
            )

            val m1 = evaluatedMsg("m1", "+919800000001", "Hello", 1_000L)
            val r1 = evaluatedMsg("r1", "+919800000002", "Liked \"Hello\"", 2_000L)
            val folded =
                foldSmsTapbackReactions(
                    messages = listOf(m1, r1),
                    outboundMetaByMessageId = emptyMap(),
                    enabled = false,
                )
            assertEquals(listOf("m1", "r1"), folded.visibleMessages.map { it.sms.messageId })
            assertTrue(folded.reactionsByMessageId.isEmpty())
        }

    @Test
    fun `formatFallbackReactionSms formats standard verbs and custom emoji`() {
        assertEquals("Liked \u201CHello\u201D", formatFallbackReactionSms("👍", "Hello"))
        assertEquals("Loved an image", formatFallbackReactionSms("❤️", "", hasAttachment = true))
        assertEquals("Reacted 🔥 to \u201CNice\u201D", formatFallbackReactionSms("🔥", "Nice"))

        val removalCases =
            listOf(
                "👍" to "Removed a like from \u201CHello\u201D",
                "❤️" to "Removed a heart from \u201CHello\u201D",
                "👎" to "Removed a dislike from \u201CHello\u201D",
                "😂" to "Removed a laugh from \u201CHello\u201D",
                "‼️" to "Removed an emphasis from \u201CHello\u201D",
                "❓" to "Removed a question from \u201CHello\u201D",
                "🔥" to "Removed 🔥 from \u201CHello\u201D",
            )
        removalCases.forEach { (emoji, expectedSms) ->
            val formatted = formatFallbackReactionRemovalSms(emoji, "Hello")
            assertEquals(expectedSms, formatted)
            val parsed = SmsTapbackParser.parse(formatted)
            assertNotNull("Expected removal parse for: $formatted", parsed)
            assertEquals(TapbackAction.REMOVE, parsed?.action)
            assertEquals(emoji, parsed?.emoji)
        }
        assertEquals(
            "Removed a heart from an image",
            formatFallbackReactionRemovalSms("❤️", "", hasAttachment = true),
        )
    }

    @Test
    fun `UI renders reaction chips with TalkBack descriptions and opens reaction detail sheet`() {
        val m1 = evaluatedMsg("m1", "+919800000001", "See you soon!", 1_000L)
        val r1 = evaluatedMsg("r1", "+919800000001", "Liked \"See you soon!\"", 2_000L)
        val r2 = evaluatedMsg("r2", "+919800000002", "Liked \"See you soon!\"", 3_000L)
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919800000001"),
                messages = listOf(m1, r1, r2),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                showIphoneReactionsAsEmoji = true,
                senderDisplayNamesByAddress =
                    mapOf(
                        "+919800000001" to "Aarav",
                        "+919800000002" to "Meera",
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        val chip = composeRule.onNodeWithTag("reaction_chip_m1_👍")
        chip.assertIsDisplayed()
        chip.assertContentDescriptionContains("2 people", substring = true)
        chip.performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("message_reactions_bottom_sheet").assertIsDisplayed()
        composeRule.onNodeWithText("Aarav").assertIsDisplayed()
        composeRule.onNodeWithText("Meera").assertIsDisplayed()
    }

    @Test
    fun `MessageActionsBottomSheetContent renders quick reaction bar and invokes callback`() {
        var sentEmoji: String? = null
        composeRule.setContent {
            MySmsTheme {
                MessageActionsBottomSheetContent(
                    detectedOtp = null,
                    selectedCustomFolderName = null,
                    onQuickReactionClick = { sentEmoji = it },
                    onCopyOtp = {},
                    onCopyMessage = {},
                    onMoveAndSetRuleClick = {},
                    onBlockSenderClick = {},
                    onReportSpam1909Click = {},
                    onMoveToTrashClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("message_actions_quick_reaction_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("quick_reaction_emoji_❤️").assertIsDisplayed().performClick()
        assertEquals("❤️", sentEmoji)
    }

    @Test
    fun `QuickReactionBar is hidden when SMS role is not held or carrier lacks group MMS support`() {
        val m1 = evaluatedMsg("m1", "+919800000001", "Group update", 1_000L)
        val bridge =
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
                onSendQuickReaction = { _, _ -> },
            )
        val unsupportedGroupState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("group"),
                messages = listOf(m1),
                selectedMessageId = "m1",
                activeSheetMode = ActiveSheetMode.MESSAGE_ACTIONS,
                isSmsRoleHeld = true,
                isGroupMmsThread = true,
                isGroupMmsSupportedByCarrier = false,
                actionBridge = bridge,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = unsupportedGroupState)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_actions_quick_reaction_bar").assertDoesNotExist()
    }

    @Test
    fun `Reply bar reclaims input width on 360dp phone with adaptive Mic and metadata Schedule chip`() {
        val activeDraftState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919800000001"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isSmsRoleHeld = true,
                replyDraft = "Running 5 minutes late",
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(360.dp).height(640.dp)) {
                    ConversationMoveRuleScreen(state = activeDraftState)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_reply_input").assertIsDisplayed().assertWidthIsAtLeast(170.dp)
        composeRule.onNodeWithTag("conversation_voice_typing_button").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_schedule_button").assertIsDisplayed()
    }

    @Test
    fun `parser first-character guard handles leading whitespace lowercase prefixes and non-tapback prose`() {
        val whitespaceAdd = SmsTapbackParser.parse("   Liked \"See you at 7\"")
        assertNotNull(whitespaceAdd)
        assertEquals(TapbackAction.ADD, whitespaceAdd?.action)
        assertEquals("👍", whitespaceAdd?.emoji)

        val lowerAdd = SmsTapbackParser.parse("loved \"See you at 7\"")
        assertNotNull(lowerAdd)
        assertEquals(TapbackAction.ADD, lowerAdd?.action)
        assertEquals("❤️", lowerAdd?.emoji)

        val customAdd = SmsTapbackParser.parse("  reacted 🎉 to \"Congrats\"")
        assertNotNull(customAdd)
        assertEquals(TapbackAction.ADD, customAdd?.action)
        assertEquals("🎉", customAdd?.emoji)

        val customRemove = SmsTapbackParser.parse("  removed 🎉 from \"Congrats\"")
        assertNotNull(customRemove)
        assertEquals(TapbackAction.REMOVE, customRemove?.action)
        assertEquals("🎉", customRemove?.emoji)

        assertNull(SmsTapbackParser.parse(""))
        assertNull(SmsTapbackParser.parse("     "))
        assertNull(SmsTapbackParser.parse("Hello world"))
        assertNull(SmsTapbackParser.parse("123456 is your code"))
        assertNull(SmsTapbackParser.parse("Running late to dinner"))
        assertNull(SmsTapbackParser.parse("Dinner at 8?"))
    }

    @Test
    fun `folding normalizes curly quotes and mixed whitespace runs in single pass`() {
        val m1 = evaluatedMsg("m1", "+919800000001", "  It\u2019s\t\ta\n\n\u201Cgreat\u201D   day  ", 1_000L)
        val r1 = evaluatedMsg("r1", "+919800000002", "Liked \"It's a \"great\" day\"", 2_000L)

        val folded =
            foldSmsTapbackReactions(
                messages = listOf(m1, r1),
                outboundMetaByMessageId = emptyMap(),
                enabled = true,
            )

        assertEquals(listOf("m1"), folded.visibleMessages.map { it.sms.messageId })
        assertEquals("👍", folded.reactionsByMessageId["m1"]?.single()?.emoji)
    }

    private fun evaluatedMsg(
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

internal class FakeAppMetadataDao : AppMetadataDao {
    private val map = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = map.map { it[key] }

    override suspend fun getByKey(key: String): AppMetadataEntity? = map.value[key]

    override suspend fun upsert(entity: AppMetadataEntity) {
        map.value = map.value + (entity.metadataKey to entity)
    }

    override suspend fun deleteByKey(key: String) {
        map.value = map.value - key
    }
}
