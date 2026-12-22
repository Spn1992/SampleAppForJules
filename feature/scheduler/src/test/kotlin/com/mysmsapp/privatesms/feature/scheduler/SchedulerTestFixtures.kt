package com.mysmsapp.privatesms.feature.scheduler

import com.mysmsapp.privatesms.core.designsystem.component.SchedulePreviewFixtures

internal object SchedulerTestFixtures {
    /**
     * Canonical Stitch reference state (Node ID `1cb61b2633d94232adf242f3ee809dce`)
     * showing exact-alarm revocation warning, Direct Boot readiness strip, and a 3-part
     * Hindi scheduled SMS where parts 1–2 succeeded and part 3 failed with no service.
     */
    fun previewStitchMockupState(): SchedulerUiState =
        SchedulerUiState(
            isLoading = false,
            canScheduleExactAlarms = false,
            isDirectBootReady = true,
            armedDirectBootCount = 1,
            needsAttentionItems =
                listOf(
                    SchedulePreviewFixtures.threePartHindiNeedsAttentionMessage(),
                ),
            scheduledItems =
                listOf(
                    ScheduledQueueItemUiModel(
                        scheduleUuid = "22222222-3333-4444-8555-666666666666",
                        recipientTitle = "Rohan Sharma",
                        timingSubtitle = "Tomorrow, 8:30 AM · Approximate window (±10 min)",
                    ),
                ),
            editableDetailsByUuid = previewEditableDetailsByUuid(),
        )

    private fun previewEditableDetailsByUuid(): Map<String, ScheduledMessageActionSheetTarget> =
        mapOf(
            "11111111-2222-4333-8444-555555555555" to
                ScheduledMessageActionSheetTarget(
                    scheduleUuid = "11111111-2222-4333-8444-555555555555",
                    recipientTitle = "Maa (+91 98201 44120)",
                    scheduleSubtitle = "Today, 6:00 AM",
                    bodyText = "सुप्रभात माँ, मैं सुरक्षित पहुँच गया हूँ।",
                    scheduledForEpochMillis = 0L,
                    sentPartCount = 2,
                ),
            "22222222-3333-4444-8555-666666666666" to
                ScheduledMessageActionSheetTarget(
                    scheduleUuid = "22222222-3333-4444-8555-666666666666",
                    recipientTitle = "Rohan Sharma",
                    scheduleSubtitle = "Tomorrow, 8:30 AM",
                    bodyText = "See you at the station tomorrow morning.",
                    scheduledForEpochMillis = 0L,
                    sentPartCount = 0,
                ),
        )
}
