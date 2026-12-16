package com.mysmsapp.privatesms.core.designsystem.component

import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import org.junit.Assert.assertEquals
import org.junit.Test

class NeedsAttentionMessageCardMapperTest {
    @Test
    fun mapsAllPartStates_pluralization_andUnicodeLabel() {
        val input =
            NeedsAttentionMessageInput(
                scheduleUuid = "uuid-1",
                recipientDisplayName = "Maa",
                recipientAddress = "+919820144120",
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = 1_000L,
                isUnicode = true,
                parts =
                    listOf(
                        partInput(0, ScheduledMessagePartState.SENT.name, completedAt = 2_000L),
                        partInput(1, ScheduledMessagePartState.SENT.name),
                        partInput(2, ScheduledMessagePartState.FAILED.name, failureReason = "No mobile service"),
                        partInput(3, ScheduledMessagePartState.DISPATCHED_TO_RADIO.name),
                        partInput(4, ScheduledMessagePartState.QUEUED.name),
                    ),
            )

        val result =
            NeedsAttentionMessageCardMapper.map(
                input = input,
                formatDateTime = { "Mar 5, 6:00 AM" },
                formatTimeOnly = { "6:01 AM" },
                fallbackOnBlankFailureReason = true,
            )

        assertEquals("uuid-1", result.scheduleUuid)
        assertEquals("Maa", result.recipientTitle)
        assertEquals("Airtel SIM 1", result.simBadgeLabel)
        assertEquals("Mar 5, 6:00 AM · Unicode (5 SMS parts)", result.scheduleSubtitle)
        assertEquals(
            listOf(
                SegmentStatusRowUiModel(1, 5, ScheduledMessagePartState.SENT, "Sent at 6:01 AM"),
                SegmentStatusRowUiModel(2, 5, ScheduledMessagePartState.SENT, "Sent"),
                SegmentStatusRowUiModel(3, 5, ScheduledMessagePartState.FAILED, "Failed (No mobile service)"),
                SegmentStatusRowUiModel(4, 5, ScheduledMessagePartState.DISPATCHED_TO_RADIO, "Dispatched to radio"),
                SegmentStatusRowUiModel(5, 5, ScheduledMessagePartState.QUEUED, "Queued"),
            ),
            result.segments,
        )
    }

    private fun partInput(
        index: Int,
        stateName: String,
        completedAt: Long? = null,
        failureReason: String? = null,
    ) = ScheduledMessagePartStatusInput(
        partIndex = index,
        stateName = stateName,
        completedAtEpochMillis = completedAt,
        failureReason = failureReason,
    )

    @Test
    fun mapsSinglePartSmsLabel_andFallsBackToRecipientAddressWhenDisplayNameBlank() {
        val input =
            NeedsAttentionMessageInput(
                scheduleUuid = "uuid-single",
                recipientDisplayName = "   ",
                recipientAddress = "+919820144120",
                simLabel = null,
                scheduledForEpochMillis = 1_000L,
                isUnicode = false,
                parts =
                    listOf(
                        ScheduledMessagePartStatusInput(
                            partIndex = 0,
                            stateName = "UNKNOWN_STATE",
                            completedAtEpochMillis = null,
                            failureReason = null,
                        ),
                    ),
            )

        val result =
            NeedsAttentionMessageCardMapper.map(
                input = input,
                formatDateTime = { "Mar 5, 9:00 AM" },
                formatTimeOnly = { "9:00 AM" },
                fallbackOnBlankFailureReason = false,
            )

        assertEquals("+919820144120", result.recipientTitle)
        assertEquals("Mar 5, 9:00 AM · SMS (1 SMS part)", result.scheduleSubtitle)
        assertEquals(
            SegmentStatusRowUiModel(1, 1, ScheduledMessagePartState.QUEUED, "Queued"),
            result.segments.single(),
        )
    }

    @Test
    fun honorsFallbackOnBlankFailureReasonFlag() {
        val input =
            NeedsAttentionMessageInput(
                scheduleUuid = "uuid-failure",
                recipientDisplayName = "Rohan",
                recipientAddress = "+919820144120",
                simLabel = null,
                scheduledForEpochMillis = 1_000L,
                isUnicode = false,
                parts =
                    listOf(
                        ScheduledMessagePartStatusInput(
                            partIndex = 0,
                            stateName = ScheduledMessagePartState.FAILED.name,
                            completedAtEpochMillis = null,
                            failureReason = "   ",
                        ),
                        ScheduledMessagePartStatusInput(
                            partIndex = 1,
                            stateName = ScheduledMessagePartState.FAILED.name,
                            completedAtEpochMillis = null,
                            failureReason = null,
                        ),
                    ),
            )

        val remindersMode =
            NeedsAttentionMessageCardMapper.map(
                input = input,
                formatDateTime = { "Mar 5, 9:00 AM" },
                formatTimeOnly = { "9:00 AM" },
                fallbackOnBlankFailureReason = false,
            )
        assertEquals("Failed (   )", remindersMode.segments[0].statusDetail)
        assertEquals("Failed (Carrier error)", remindersMode.segments[1].statusDetail)

        val schedulerMode =
            NeedsAttentionMessageCardMapper.map(
                input = input,
                formatDateTime = { "Mar 5, 9:00 AM" },
                formatTimeOnly = { "9:00 AM" },
                fallbackOnBlankFailureReason = true,
            )
        assertEquals("Failed (Carrier error)", schedulerMode.segments[0].statusDetail)
        assertEquals("Failed (Carrier error)", schedulerMode.segments[1].statusDetail)
    }
}
