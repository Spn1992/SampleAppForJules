package com.mysmsapp.privatesms.core.designsystem.component

import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState

/**
 * Shared preview fixtures for schedule-related screens (`:feature:reminders` and `:feature:scheduler`).
 */
object SchedulePreviewFixtures {
    fun threePartHindiNeedsAttentionMessage(): NeedsAttentionMessageCardUiModel =
        NeedsAttentionMessageCardUiModel(
            scheduleUuid = "11111111-2222-4333-8444-555555555555",
            recipientTitle = "Maa (+91 98201 44120)",
            simBadgeLabel = "Airtel SIM 1",
            scheduleSubtitle = "Today, 6:00 AM · Hindi (3 SMS parts)",
            segments =
                listOf(
                    SegmentStatusRowUiModel(
                        partNumber = 1,
                        totalParts = 3,
                        state = ScheduledMessagePartState.SENT,
                        statusDetail = "Sent at 6:00 AM",
                    ),
                    SegmentStatusRowUiModel(
                        partNumber = 2,
                        totalParts = 3,
                        state = ScheduledMessagePartState.SENT,
                        statusDetail = "Sent at 6:00 AM",
                    ),
                    SegmentStatusRowUiModel(
                        partNumber = 3,
                        totalParts = 3,
                        state = ScheduledMessagePartState.FAILED,
                        statusDetail = "Failed (No mobile service)",
                    ),
                ),
        )
}
