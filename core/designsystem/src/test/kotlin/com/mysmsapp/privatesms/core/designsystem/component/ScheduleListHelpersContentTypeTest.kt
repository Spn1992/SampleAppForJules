package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ScheduleListHelpersContentTypeTest {
    private data class RecordedSlot(
        val key: Any?,
        val contentType: Any?,
    )

    private class RecordingLazyListScope : LazyListScope {
        val slots = mutableListOf<RecordedSlot>()

        override fun item(
            key: Any?,
            contentType: Any?,
            content: @Composable LazyItemScope.() -> Unit,
        ) {
            slots.add(RecordedSlot(key = key, contentType = contentType))
        }

        override fun items(
            count: Int,
            key: ((index: Int) -> Any)?,
            contentType: (index: Int) -> Any?,
            itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
        ) {
            repeat(count) { index ->
                slots.add(
                    RecordedSlot(
                        key = key?.invoke(index),
                        contentType = contentType(index),
                    ),
                )
            }
        }
    }

    private fun sampleAttentionItems(): List<NeedsAttentionMessageCardUiModel> =
        listOf(
            NeedsAttentionMessageCardUiModel(
                scheduleUuid = "uuid-1",
                recipientTitle = "Alice",
                simBadgeLabel = "SIM 1",
                scheduleSubtitle = "Failed · Today",
                segments = emptyList(),
            ),
            NeedsAttentionMessageCardUiModel(
                scheduleUuid = "uuid-2",
                recipientTitle = "Bob",
                simBadgeLabel = null,
                scheduleSubtitle = "Failed · Yesterday",
                segments = emptyList(),
            ),
        )

    @Test
    fun scheduleHelpers_emitNonNullLayoutMatchedContentTypesForEverySlot() {
        val scope = RecordingLazyListScope()

        scope.scheduleStatusBanners(
            canScheduleExactAlarms = false,
            isDirectBootReady = true,
            exactAlarmBannerKey = "exact_alarm_banner",
            directBootStripKey = "direct_boot_strip",
            onAllowExactTimingClick = {},
        )
        scope.scheduleNeedsAttentionSection(
            items = sampleAttentionItems(),
            headerTitle = "Needs attention",
            keys =
                ScheduleNeedsAttentionSectionKeys(
                    headerKey = "needs_attention_header",
                    itemKeyPrefix = "needs_attention_",
                ),
            onRetryFailedPartsClick = {},
            onEditOrCancelClick = {},
        )
        scope.scheduleSectionHeaderItem(key = "scheduled_header", title = "Scheduled")
        scope.scheduleEmptyStateItem(
            key = "empty_state",
            title = "Nothing scheduled",
            body = "Schedule a message to see it here.",
            cardTestTag = "empty_state_card",
        )

        scope.slots.forEach { slot ->
            assertNotNull("Expected non-null contentType for key=${slot.key}", slot.contentType)
        }
        assertEquals(
            listOf(
                RecordedSlot("exact_alarm_banner", ScheduleListContentType.EXACT_ALARM_BANNER),
                RecordedSlot("direct_boot_strip", ScheduleListContentType.DIRECT_BOOT_STRIP),
                RecordedSlot("needs_attention_header", ScheduleListContentType.SECTION_HEADER),
                RecordedSlot("needs_attention_uuid-1", ScheduleListContentType.NEEDS_ATTENTION_CARD),
                RecordedSlot("needs_attention_uuid-2", ScheduleListContentType.NEEDS_ATTENTION_CARD),
                RecordedSlot("scheduled_header", ScheduleListContentType.SECTION_HEADER),
                RecordedSlot("empty_state", ScheduleListContentType.EMPTY_STATE_CARD),
            ),
            scope.slots,
        )
    }
}
