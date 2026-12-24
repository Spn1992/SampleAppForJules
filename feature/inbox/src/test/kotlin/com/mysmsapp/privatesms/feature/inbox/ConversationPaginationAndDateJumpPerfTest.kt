package com.mysmsapp.privatesms.feature.inbox

import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class ConversationPaginationAndDateJumpPerfTest {
    private val parsedHeader = TraiHeaderParser.parse("+919876543210")

    private fun makeEvaluatedMessage(
        id: String,
        timestampEpochMs: Long,
        body: String = "Message $id",
    ): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = "+919876543210",
                    body = body,
                    timestampEpochMs = timestampEpochMs,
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
                    traiHeader = parsedHeader,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = parsedHeader.suffix,
                            traiSignalSummary = "Personal contact",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal contact",
                            compactCardSummary = "Personal contact",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )

    private fun makeRecord(
        providerId: Long,
        timestampEpochMs: Long,
        body: String = "msg-$providerId",
        isMms: Boolean = false,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = providerId,
            threadId = 42L,
            address = "+919876543210",
            body = body,
            timestampEpochMs = timestampEpochMs,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
            isMms = isMms,
        )

    @Test
    fun `resolveMessageIdForDateJump returns null for empty list and when all messages are earlier`() {
        val targetDay = LocalDate.of(2026, 5, 10)
        val dayStartMs = targetDay.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

        assertNull(resolveMessageIdForDateJump(emptyList(), targetDay.toEpochDay(), ZoneOffset.UTC))

        val earlierOnly =
            listOf(
                makeEvaluatedMessage("sms:1", dayStartMs - 10_000L),
                makeEvaluatedMessage("sms:2", dayStartMs - 1L),
            )
        assertNull(resolveMessageIdForDateJump(earlierOnly, targetDay.toEpochDay(), ZoneOffset.UTC))
    }

    @Test
    fun `resolveMessageIdForDateJump picks earliest match from unsorted input with first-occurrence tie-break`() {
        val targetDay = LocalDate.of(2026, 5, 10)
        val dayStartMs = targetDay.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

        val unsorted =
            listOf(
                makeEvaluatedMessage("sms:later", dayStartMs + 5_000L),
                makeEvaluatedMessage("sms:before", dayStartMs - 1L),
                makeEvaluatedMessage("sms:tie-first", dayStartMs + 1_000L),
                makeEvaluatedMessage("sms:tie-second", dayStartMs + 1_000L),
                makeEvaluatedMessage("sms:much-later", dayStartMs + 90_000L),
            )
        assertEquals(
            "sms:tie-first",
            resolveMessageIdForDateJump(unsorted, targetDay.toEpochDay(), ZoneOffset.UTC),
        )

        val exactBoundary =
            listOf(
                makeEvaluatedMessage("sms:after", dayStartMs + 10L),
                makeEvaluatedMessage("sms:midnight-first", dayStartMs),
                makeEvaluatedMessage("sms:midnight-second", dayStartMs),
            )
        assertEquals(
            "sms:midnight-first",
            resolveMessageIdForDateJump(exactBoundary, targetDay.toEpochDay(), ZoneOffset.UTC),
        )
    }

    @Test
    fun `buildPinnedMessagePreview collapses whitespace, falls back when empty, and truncates at 160 chars`() {
        assertEquals(
            "Hello world from SMS",
            buildPinnedMessagePreview("  Hello\n\r  world\t\tfrom   SMS \n ", "Attachment"),
        )
        assertEquals("Attachment", buildPinnedMessagePreview("", "Attachment"))
        assertEquals("Attachment", buildPinnedMessagePreview("  \n\t\r  ", "Attachment"))

        val exact160 = "a".repeat(160)
        assertEquals(exact160, buildPinnedMessagePreview(exact160, "Attachment"))

        val over160 = "a".repeat(158) + "   extra text beyond limit"
        val truncated = buildPinnedMessagePreview(over160, "Attachment")
        assertTrue(truncated.length <= 160)
        assertTrue(truncated.endsWith("…"))
        assertEquals("a".repeat(158) + "…", truncated)
    }

    @Test
    fun `mergeThreadRecordsChronologically merges sorted pages and keeps newer on duplicate IDs with changed timestamps`() {
        val older =
            listOf(
                makeRecord(providerId = 1L, timestampEpochMs = 1_000L, body = "old-1"),
                makeRecord(providerId = 2L, timestampEpochMs = 2_000L, body = "old-2-stale"),
                makeRecord(providerId = 3L, timestampEpochMs = 3_000L, body = "old-3"),
                makeRecord(providerId = 4L, timestampEpochMs = 4_000L, body = "old-4-stale"),
            )
        val newer =
            listOf(
                // providerId 4 moved earlier than its old timestamp
                makeRecord(providerId = 4L, timestampEpochMs = 1_500L, body = "new-4-earlier"),
                makeRecord(providerId = 5L, timestampEpochMs = 2_500L, body = "new-5"),
                // providerId 2 moved later than its old timestamp
                makeRecord(providerId = 2L, timestampEpochMs = 5_000L, body = "new-2-later"),
            )

        val merged = LiveConversationViewModel.mergeThreadRecordsChronologically(older, newer)

        assertEquals(listOf("sms:1", "sms:4", "sms:5", "sms:3", "sms:2"), merged.map { it.stableMessageId })
        assertEquals(
            listOf("old-1", "new-4-earlier", "new-5", "old-3", "new-2-later"),
            merged.map { it.body },
        )
    }

    @Test
    fun `mergeThreadRecordsChronologically preserves comparator tie-breaking and unsorted fallback`() {
        val olderUnsorted =
            listOf(
                makeRecord(providerId = 10L, timestampEpochMs = 3_000L, body = "old-10"),
                makeRecord(providerId = 10L, timestampEpochMs = 1_000L, body = "old-mms", isMms = true),
                makeRecord(providerId = 10L, timestampEpochMs = 1_000L, body = "old-sms", isMms = false),
            )
        val newerUnsorted =
            listOf(
                makeRecord(providerId = 10L, timestampEpochMs = 2_000L, body = "new-10-override"),
                makeRecord(providerId = 2L, timestampEpochMs = 1_000L, body = "new-2"),
            )

        val merged = LiveConversationViewModel.mergeThreadRecordsChronologically(olderUnsorted, newerUnsorted)

        assertEquals(
            listOf("sms:2", "mms:10", "sms:10"),
            merged.map { it.stableMessageId },
        )
        assertEquals(
            listOf("new-2", "old-mms", "new-10-override"),
            merged.map { it.body },
        )
    }

    @Test
    fun `mergeThreadRecordsChronologically and resolveMessageIdForDateJump stay exact on 5000-message thread`() {
        val baseMs = 1_730_000_000_000L
        val older = (1..2_500).map { i -> makeRecord(providerId = i.toLong(), timestampEpochMs = baseMs + i * 1_000L) }
        val newer = (2_501..5_000).map { i -> makeRecord(providerId = i.toLong(), timestampEpochMs = baseMs + i * 1_000L) }

        val merged = LiveConversationViewModel.mergeThreadRecordsChronologically(older, newer)
        assertEquals(5_000, merged.size)
        assertEquals("sms:1", merged.first().stableMessageId)
        assertEquals("sms:5000", merged.last().stableMessageId)

        val evaluated =
            merged.map { rec ->
                makeEvaluatedMessage(id = rec.stableMessageId, timestampEpochMs = rec.timestampEpochMs)
            }
        val targetRecord = merged[3_000]
        val targetDay =
            java.time.Instant
                .ofEpochMilli(targetRecord.timestampEpochMs)
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
        val expectedStartMs = targetDay.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val expectedId = evaluated.first { it.sms.timestampEpochMs >= expectedStartMs }.sms.messageId

        assertEquals(expectedId, resolveMessageIdForDateJump(evaluated, targetDay.toEpochDay(), ZoneOffset.UTC))
    }
}
