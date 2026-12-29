package com.mysmsapp.privatesms.feature.settings

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

class PrivateVaultTimelineAndSearchUnitTest {
    private val fixedToday = LocalDate.of(2026, 6, 15)
    private val dateConfig =
        VaultTimelineDateConfig(
            locale = Locale.US,
            todayLabel = "Today",
            yesterdayLabel = "Yesterday",
            zoneId = ZoneOffset.UTC,
            today = fixedToday,
        )

    private fun vaultItem(
        id: Long,
        date: LocalDate,
        hour: Int,
        body: String,
        subject: String? = null,
    ): PrivateVaultConversationItem {
        val timestampMillis =
            date
                .atTime(hour, 0)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        return PrivateVaultConversationItem(
            meta =
                MessageMetaRecord(
                    messageMetaId = id,
                    threadId = 42L,
                    address = "+15550001111",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    originBeforeTrash = null,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = "Alice",
                    previewSummary = body,
                    attachmentCount = 0,
                    mmsPhotoCount = 0,
                    trashedAtMillis = null,
                    purgeEligibleAtMillis = null,
                    isOutbound = false,
                ),
            bodyText = body,
            subject = subject,
            isOutbound = false,
            timestampMillis = timestampMillis,
        )
    }

    @Test
    fun buildPrivateVaultReversedTimeline_singleDaySuppressesHeaders() {
        val messages =
            listOf(
                vaultItem(1L, fixedToday, 9, "Morning"),
                vaultItem(2L, fixedToday, 14, "Afternoon"),
            )

        val timeline = buildPrivateVaultReversedTimeline(messages, dateConfig)

        assertEquals(2, timeline.size)
        assertTrue(timeline.none { it is PrivateVaultTimelineItem.DayHeader })
        assertEquals(2L, (timeline[0] as PrivateVaultTimelineItem.Message).item.meta.messageMetaId)
        assertEquals(1L, (timeline[1] as PrivateVaultTimelineItem.Message).item.meta.messageMetaId)
    }

    @Test
    fun buildPrivateVaultReversedTimeline_multiDayPlacesHeadersAboveDayEarliestInReverseLayout() {
        val olderYear = LocalDate.of(2025, 11, 3)
        val sameYear = LocalDate.of(2026, 4, 8)
        val yesterday = fixedToday.minusDays(1)
        val messages =
            listOf(
                vaultItem(1L, olderYear, 8, "Old year first"),
                vaultItem(2L, sameYear, 10, "Same year first"),
                vaultItem(3L, sameYear, 11, "Same year second"),
                vaultItem(4L, yesterday, 12, "Yesterday message"),
                vaultItem(5L, fixedToday, 9, "Today first"),
                vaultItem(6L, fixedToday, 15, "Today latest"),
            )

        val timeline = buildPrivateVaultReversedTimeline(messages, dateConfig)

        // Expected reversed order (index 0 = bottom/newest, last index = top/oldest header):
        // [6, 5, Header(Today), 4, Header(Yesterday), 3, 2, Header(8 Apr), 1, Header(3 Nov 2025)]
        assertEquals(10, timeline.size)
        assertEquals(6L, (timeline[0] as PrivateVaultTimelineItem.Message).item.meta.messageMetaId)
        assertEquals(5L, (timeline[1] as PrivateVaultTimelineItem.Message).item.meta.messageMetaId)
        assertEquals("Today", (timeline[2] as PrivateVaultTimelineItem.DayHeader).label)
        assertEquals(4L, (timeline[3] as PrivateVaultTimelineItem.Message).item.meta.messageMetaId)
        assertEquals("Yesterday", (timeline[4] as PrivateVaultTimelineItem.DayHeader).label)
        assertEquals(3L, (timeline[5] as PrivateVaultTimelineItem.Message).item.meta.messageMetaId)
        assertEquals(2L, (timeline[6] as PrivateVaultTimelineItem.Message).item.meta.messageMetaId)
        assertEquals("8 Apr", (timeline[7] as PrivateVaultTimelineItem.DayHeader).label)
        assertEquals(1L, (timeline[8] as PrivateVaultTimelineItem.Message).item.meta.messageMetaId)
        assertEquals("3 Nov 2025", (timeline[9] as PrivateVaultTimelineItem.DayHeader).label)
    }

    @Test
    fun buildVaultTimelineIndexByMessageId_mapsMultiDayMessagesAndExcludesHeadersAndMissingIds() {
        val olderYear = LocalDate.of(2025, 11, 3)
        val yesterday = fixedToday.minusDays(1)
        val messages =
            listOf(
                vaultItem(10L, olderYear, 8, "Older note"),
                vaultItem(20L, yesterday, 9, "Yesterday note"),
                vaultItem(30L, fixedToday, 10, "Today first"),
                vaultItem(40L, fixedToday, 15, "Today latest"),
            )

        val timeline = buildPrivateVaultReversedTimeline(messages, dateConfig)
        val indexById = buildVaultTimelineIndexByMessageId(timeline)

        // [msg 40 (0), msg 30 (1), Header Today (2), msg 20 (3), Header Yesterday (4), msg 10 (5), Header Older (6)]
        assertEquals(4, indexById.size)
        assertEquals(0, indexById[40L])
        assertEquals(1, indexById[30L])
        assertEquals(3, indexById[20L])
        assertEquals(5, indexById[10L])
        assertEquals(null, indexById[999L])
        assertEquals(emptyMap<Long, Int>(), buildVaultTimelineIndexByMessageId(emptyList()))
    }

    @Test
    fun computePrivateVaultSearchMatchIds_matchesBodyAndSubjectCaseInsensitively() {
        val messages =
            listOf(
                vaultItem(1L, fixedToday, 9, "Regular text", subject = null),
                vaultItem(2L, fixedToday, 10, "Invoice #4821 attached", subject = null),
                vaultItem(3L, fixedToday, 11, "See attached PDF", subject = "Q2 INVOICE summary"),
                vaultItem(4L, fixedToday, 12, "invoice confirmed", subject = "Other"),
            )

        assertEquals(emptyList<Long>(), computePrivateVaultSearchMatchIds(messages, "   "))
        assertEquals(listOf(2L, 3L, 4L), computePrivateVaultSearchMatchIds(messages, "  InVoIcE "))
        assertEquals(listOf(3L), computePrivateVaultSearchMatchIds(messages, "q2 invoice"))
        assertEquals(emptyList<Long>(), computePrivateVaultSearchMatchIds(messages, "nonexistent"))
    }

    @Test
    fun stepPrivateVaultSearchMatchIndex_cyclesWithWrapAround() {
        assertEquals(-1, stepPrivateVaultSearchMatchIndex(-1, 0, forward = true))
        assertEquals(-1, stepPrivateVaultSearchMatchIndex(0, 0, forward = false))
        assertEquals(1, stepPrivateVaultSearchMatchIndex(2, 3, forward = false))
        assertEquals(0, stepPrivateVaultSearchMatchIndex(1, 3, forward = false))
        assertEquals(2, stepPrivateVaultSearchMatchIndex(0, 3, forward = false))
        assertEquals(0, stepPrivateVaultSearchMatchIndex(2, 3, forward = true))
        assertEquals(1, stepPrivateVaultSearchMatchIndex(0, 3, forward = true))
    }

    @Test
    fun buildPrivateVaultSearchHighlightedText_highlightsMultipleCaseInsensitiveAndNonOverlappingMatches() {
        val activeColors = VaultSearchHighlightColors(background = Color.Blue, content = Color.White)
        val passiveColors = VaultSearchHighlightColors(background = Color.Yellow, content = Color.Black)

        val emptyQuery = buildPrivateVaultSearchHighlightedText("Secret note", "   ", activeColors)
        assertEquals("Secret note", emptyQuery.text)
        assertTrue(emptyQuery.spanStyles.isEmpty())

        val multiMatch =
            buildPrivateVaultSearchHighlightedText(
                text = "Secret code and SECRET key",
                searchQuery = "  secret ",
                highlightColors = activeColors,
            )
        assertEquals(2, multiMatch.spanStyles.size)
        assertEquals(0, multiMatch.spanStyles[0].start)
        assertEquals(6, multiMatch.spanStyles[0].end)
        assertEquals(Color.Blue, multiMatch.spanStyles[0].item.background)
        assertEquals(Color.White, multiMatch.spanStyles[0].item.color)
        assertEquals(FontWeight.SemiBold, multiMatch.spanStyles[0].item.fontWeight)
        assertEquals(16, multiMatch.spanStyles[1].start)
        assertEquals(22, multiMatch.spanStyles[1].end)

        // Overlapping-safe progression: "aaaa" with query "aa" -> [0..2), [2..4)
        val overlapping =
            buildPrivateVaultSearchHighlightedText(
                text = "aaaa",
                searchQuery = "aa",
                highlightColors = passiveColors,
            )
        assertEquals(2, overlapping.spanStyles.size)
        assertEquals(0 to 2, overlapping.spanStyles[0].start to overlapping.spanStyles[0].end)
        assertEquals(2 to 4, overlapping.spanStyles[1].start to overlapping.spanStyles[1].end)
        assertEquals(Color.Yellow, overlapping.spanStyles[0].item.background)
        assertEquals(Color.Black, overlapping.spanStyles[0].item.color)
    }

    @Test
    fun buildPrivateVaultHighlightedSubject_highlightsSubjectValueOnlyAndSkipsLocalizedPrefix() {
        val colors = VaultSearchHighlightColors(background = Color.Cyan, content = Color.Black)

        val prefixOnly =
            buildPrivateVaultHighlightedSubject(
                formattedSubject = "Subject: Confidential Dossier",
                rawSubject = "Confidential Dossier",
                searchQuery = "subject",
                highlightColors = colors,
            )
        assertEquals("Subject: Confidential Dossier", prefixOnly.text)
        assertTrue(
            "Localized 'Subject:' prefix must not be highlighted",
            prefixOnly.spanStyles.isEmpty(),
        )

        val subjectContainsKeyword =
            buildPrivateVaultHighlightedSubject(
                formattedSubject = "Subject: Subject review",
                rawSubject = "Subject review",
                searchQuery = "subject",
                highlightColors = colors,
            )
        assertEquals(1, subjectContainsKeyword.spanStyles.size)
        assertEquals(9, subjectContainsKeyword.spanStyles[0].start)
        assertEquals(16, subjectContainsKeyword.spanStyles[0].end)
        assertEquals(Color.Cyan, subjectContainsKeyword.spanStyles[0].item.background)
    }
}
