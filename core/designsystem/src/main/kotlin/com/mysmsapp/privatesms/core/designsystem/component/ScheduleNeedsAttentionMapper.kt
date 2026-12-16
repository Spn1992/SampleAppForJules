package com.mysmsapp.privatesms.core.designsystem.component

import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState

/**
 * Database-agnostic per-part input for [NeedsAttentionMessageCardMapper].
 */
data class ScheduledMessagePartStatusInput(
    val partIndex: Int,
    val stateName: String,
    val completedAtEpochMillis: Long?,
    val failureReason: String?,
)

/**
 * Database-agnostic message input for [NeedsAttentionMessageCardMapper].
 */
data class NeedsAttentionMessageInput(
    val scheduleUuid: String,
    val recipientDisplayName: String,
    val recipientAddress: String,
    val simLabel: String?,
    val scheduledForEpochMillis: Long,
    val isUnicode: Boolean,
    val parts: List<ScheduledMessagePartStatusInput>,
)

/**
 * Maps primitive scheduled message and part fields into [NeedsAttentionMessageCardUiModel]
 * without depending on `:core:database` or `:core:telephony`.
 */
object NeedsAttentionMessageCardMapper {
    fun map(
        input: NeedsAttentionMessageInput,
        formatDateTime: (Long) -> String,
        formatTimeOnly: (Long) -> String,
        fallbackOnBlankFailureReason: Boolean,
    ): NeedsAttentionMessageCardUiModel {
        val totalParts = input.parts.size.coerceAtLeast(1)
        val recipientTitle = input.recipientDisplayName.ifBlank { input.recipientAddress }
        val scriptTag = if (input.isUnicode) "Unicode" else "SMS"
        val formattedTime = formatDateTime(input.scheduledForEpochMillis)
        val partUnit = if (totalParts == 1) "part" else "parts"

        return NeedsAttentionMessageCardUiModel(
            scheduleUuid = input.scheduleUuid,
            recipientTitle = recipientTitle,
            simBadgeLabel = input.simLabel,
            scheduleSubtitle = "$formattedTime · $scriptTag ($totalParts SMS $partUnit)",
            segments =
                input.parts.map { part ->
                    mapSegmentRow(
                        part = part,
                        totalParts = totalParts,
                        formatTimeOnly = formatTimeOnly,
                        fallbackOnBlankFailureReason = fallbackOnBlankFailureReason,
                    )
                },
        )
    }

    private fun mapSegmentRow(
        part: ScheduledMessagePartStatusInput,
        totalParts: Int,
        formatTimeOnly: (Long) -> String,
        fallbackOnBlankFailureReason: Boolean,
    ): SegmentStatusRowUiModel {
        val partState =
            runCatching { ScheduledMessagePartState.valueOf(part.stateName) }
                .getOrDefault(ScheduledMessagePartState.QUEUED)
        val detail =
            when (partState) {
                ScheduledMessagePartState.SENT -> {
                    val at = part.completedAtEpochMillis?.let(formatTimeOnly)
                    if (at != null) "Sent at $at" else "Sent"
                }
                ScheduledMessagePartState.FAILED -> {
                    val reason =
                        if (fallbackOnBlankFailureReason) {
                            part.failureReason?.takeIf { it.isNotBlank() } ?: "Carrier error"
                        } else {
                            part.failureReason ?: "Carrier error"
                        }
                    "Failed ($reason)"
                }
                ScheduledMessagePartState.DISPATCHED_TO_RADIO -> "Dispatched to radio"
                ScheduledMessagePartState.QUEUED -> "Queued"
            }
        return SegmentStatusRowUiModel(
            partNumber = part.partIndex + 1,
            totalParts = totalParts,
            state = partState,
            statusDetail = detail,
        )
    }
}
