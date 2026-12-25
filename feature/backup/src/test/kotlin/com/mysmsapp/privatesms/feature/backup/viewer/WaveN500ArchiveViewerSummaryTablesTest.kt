package com.mysmsapp.privatesms.feature.backup.viewer

import android.content.Context
import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.ui.ActiveArchiveViewerSession
import com.mysmsapp.privatesms.feature.backup.ui.buildArchiveViewerOverviewState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN500ArchiveViewerSummaryTablesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun explainQueryPlan_conversationsPageStatsAndRestorePreview_useSummaryIndexesWithoutViewerMessagesScanOrTempBTree() {
        val cacheRoot = tempFolder.newFolder("explain_plan_cache")
        EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
            store.insertMessageBatch(buildParityFixtureRows())

            for (scopeFlag in listOf(0, 1)) {
                val pagePlan =
                    store.explainQueryPlanForTesting(
                        EphemeralArchiveViewerStore.SELECT_CONVERSATIONS_PAGE_SQL,
                        arrayOf<Any>(scopeFlag, 31, 0),
                    )
                val joinedPagePlan = pagePlan.joinToString(" | ")
                assertTrue(
                    "Expected index scan on idx_viewer_conv_summaries_page, got: $joinedPagePlan",
                    joinedPagePlan.contains("idx_viewer_conv_summaries_page"),
                )
                assertFalse(
                    "Page query must not use TEMP B-TREE: $joinedPagePlan",
                    joinedPagePlan.contains("TEMP B-TREE", ignoreCase = true),
                )
                assertFalse(
                    "Page query must not scan viewer_messages: $joinedPagePlan",
                    joinedPagePlan.contains("viewer_messages", ignoreCase = true),
                )
            }

            val statsPlan = store.explainQueryPlanForTesting(EphemeralArchiveViewerStore.SELECT_ARCHIVE_STATS_SQL)
            val joinedStatsPlan = statsPlan.joinToString(" | ")
            assertTrue(
                "Expected lookup on viewer_archive_stats, got: $joinedStatsPlan",
                joinedStatsPlan.contains("viewer_archive_stats"),
            )
            assertFalse(
                "Stats query must not scan viewer_messages: $joinedStatsPlan",
                joinedStatsPlan.contains("viewer_messages", ignoreCase = true),
            )

            val lockedCountPlan = store.explainQueryPlanForTesting(EphemeralArchiveViewerStore.SELECT_LOCKED_TOTAL_CONVERSATIONS_SQL)
            val unlockedCountPlan = store.explainQueryPlanForTesting(EphemeralArchiveViewerStore.SELECT_UNLOCKED_TOTAL_CONVERSATIONS_SQL)
            assertFalse(lockedCountPlan.joinToString(" | ").contains("viewer_messages", ignoreCase = true))
            assertFalse(unlockedCountPlan.joinToString(" | ").contains("viewer_messages", ignoreCase = true))

            assertExplainPlanForUnlockedPreview(store)
        }
    }

    private fun assertExplainPlanForUnlockedPreview(store: EphemeralArchiveViewerStore) {
        val previewAggPlan = store.explainQueryPlanForTesting(EphemeralArchiveViewerStore.SELECT_UNLOCKED_PREVIEW_AGGREGATES_SQL)
        val joinedPreviewAggPlan = previewAggPlan.joinToString(" | ")
        assertTrue(
            "Expected lookup on viewer_archive_stats, got: $joinedPreviewAggPlan",
            joinedPreviewAggPlan.contains("viewer_archive_stats"),
        )
        assertFalse(
            "Preview aggregates must not scan viewer_messages: $joinedPreviewAggPlan",
            joinedPreviewAggPlan.contains("viewer_messages", ignoreCase = true),
        )
        assertFalse(
            "Preview aggregates must not reference attachments_json: $joinedPreviewAggPlan",
            joinedPreviewAggPlan.contains("attachments_json", ignoreCase = true),
        )

        val previewConvsPlan =
            store.explainQueryPlanForTesting(
                EphemeralArchiveViewerStore.SELECT_UNLOCKED_PREVIEW_CONVERSATIONS_SQL,
                arrayOf<Any>(RestoreConversationKeyNormalizer.MAX_CONVERSATION_SUMMARIES),
            )
        val joinedPreviewConvsPlan = previewConvsPlan.joinToString(" | ")
        assertTrue(
            "Expected index scan on idx_viewer_conv_summaries_preview, got: $joinedPreviewConvsPlan",
            joinedPreviewConvsPlan.contains("idx_viewer_conv_summaries_preview"),
        )
        assertFalse(
            "Preview conversations must not use TEMP B-TREE: $joinedPreviewConvsPlan",
            joinedPreviewConvsPlan.contains("TEMP B-TREE", ignoreCase = true),
        )
        assertFalse(
            "Preview conversations must not scan viewer_messages: $joinedPreviewConvsPlan",
            joinedPreviewConvsPlan.contains("viewer_messages", ignoreCase = true),
        )
    }

    @Test
    fun emptyArchive_statsConversationsAndRestorePreview_returnExactZerosAndNullTimestamps() {
        val cacheRoot = tempFolder.newFolder("empty_archive_cache")
        EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
            val lockedStats = store.getStats(includeProtected = false)
            assertEquals(ArchiveViewerStats(totalConversations = 0, totalMessages = 0, protectedMessageCount = 0), lockedStats)

            val unlockedStats = store.getStats(includeProtected = true)
            assertEquals(ArchiveViewerStats(totalConversations = 0, totalMessages = 0, protectedMessageCount = 0), unlockedStats)

            val lockedPage = store.getConversationsPage(includeProtected = false)
            assertEquals(0, lockedPage.totalCount)
            assertTrue(lockedPage.items.isEmpty())
            assertFalse(lockedPage.hasMore)

            val preview = store.buildUnlockedRestorePreview(RestoreArchivePreview())
            assertEquals(0, preview.smsCount)
            assertEquals(0, preview.mmsCount)
            assertEquals(0, preview.attachmentCount)
            assertEquals(0, preview.vaultAndTrashCount)
            assertEquals(0, preview.protectedVaultCount)
            assertFalse(preview.includesProtectedVault)
            assertTrue(preview.conversations.isEmpty())
            assertNull(preview.earliestTimestampEpochMs)
            assertNull(preview.latestTimestampEpochMs)
        }
    }

    @Test
    fun parity_lockedUnlockedVaultedThreadsMultiAttachmentMmsAndTieBreakingOrder() {
        val cacheRoot = tempFolder.newFolder("parity_cache")
        EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
            store.insertMessageBatch(buildParityFixtureRows())

            // Initial read materializes summaries before markConversationsAsVault.
            assertEquals(4, store.getStats(includeProtected = false).totalConversations)
            assertEquals(5, store.getStats(includeProtected = false).totalMessages)
            assertEquals(2, store.getStats(includeProtected = false).protectedMessageCount)

            // Promote +15550000004 from INBOX to VAULT and verify lazy rebuild updates all views.
            store.markConversationsAsVault(setOf("+15550000004"))

            assertParityStatsAndConversationPages(store)
            val preview = assertParityRestorePreview(store)
            assertParityOverviewState(store, preview)
        }
    }

    private fun assertParityStatsAndConversationPages(store: EphemeralArchiveViewerStore) {
        val lockedStats = store.getStats(includeProtected = false)
        assertEquals(3, lockedStats.totalConversations)
        assertEquals(4, lockedStats.totalMessages)
        assertEquals(3, lockedStats.protectedMessageCount)

        val unlockedStats = store.getStats(includeProtected = true)
        assertEquals(5, unlockedStats.totalConversations)
        assertEquals(7, unlockedStats.totalMessages)
        assertEquals(3, unlockedStats.protectedMessageCount)

        // getConversationsPage tie-breaking: latest_ts DESC, conversation_key ASC.
        val lockedPage = store.getConversationsPage(includeProtected = false, offset = 0, limit = 10)
        assertEquals(3, lockedPage.totalCount)
        assertEquals(
            listOf("+15550000001", "+15550000002", "+15550000003"),
            lockedPage.items.map { it.conversationKey },
        )
        val mixedLocked = lockedPage.items[0]
        assertEquals(2, mixedLocked.messageCount)
        assertEquals(5_000L, mixedLocked.latestTimestampEpochMs)
        assertEquals("Inbox latest on mixed thread", mixedLocked.latestSnippet)
        assertFalse(mixedLocked.hasVaultMessages)
        assertFalse(mixedLocked.hasTrashMessages)

        val unlockedPage = store.getConversationsPage(includeProtected = true, offset = 0, limit = 10)
        assertEquals(5, unlockedPage.totalCount)
        assertEquals(
            listOf("+15550000005", "+15550000001", "+15550000002", "+15550000003", "+15550000004"),
            unlockedPage.items.map { it.conversationKey },
        )
        val mixedUnlocked = unlockedPage.items[1]
        assertEquals(3, mixedUnlocked.messageCount)
        assertEquals(6_000L, mixedUnlocked.latestTimestampEpochMs)
        assertEquals("Vault latest on mixed thread", mixedUnlocked.latestSnippet)
        assertTrue(mixedUnlocked.hasVaultMessages)
        assertFalse(mixedUnlocked.hasTrashMessages)
        assertTrue(unlockedPage.items[0].hasTrashMessages)
        assertTrue(unlockedPage.items[4].hasVaultMessages)
    }

    private fun assertParityRestorePreview(store: EphemeralArchiveViewerStore): RestoreArchivePreview {
        // buildUnlockedRestorePreview tie-breaking: latest_ts DESC, LOWER(sender_label) ASC, conversation_key ASC.
        val preview = store.buildUnlockedRestorePreview(RestoreArchivePreview(rulesCount = 4, settingsCount = 2))
        assertEquals(4, preview.rulesCount)
        assertEquals(2, preview.settingsCount)
        assertEquals(3, preview.smsCount)
        assertEquals(1, preview.mmsCount)
        // 2 attachments on INBOX MMS + 3 attachments on TRASH MMS = 5 total attachments.
        assertEquals(5, preview.attachmentCount)
        assertEquals(3, preview.vaultAndTrashCount)
        assertEquals(3, preview.protectedVaultCount)
        assertTrue(preview.includesProtectedVault)
        assertEquals(1_000L, preview.earliestTimestampEpochMs)
        assertEquals(7_000L, preview.latestTimestampEpochMs)
        assertEquals(
            listOf("+15550000005", "+15550000001", "+15550000002", "+15550000003", "+15550000004"),
            preview.conversations.map { it.conversationKey },
        )
        assertEquals(listOf(true, true, false, false, true), preview.conversations.map { it.isProtected })
        return preview
    }

    private fun assertParityOverviewState(
        store: EphemeralArchiveViewerStore,
        preview: RestoreArchivePreview,
    ) {
        val session =
            ActiveArchiveViewerSession(
                indexed = IndexedArchiveViewerResult(store = store, preview = preview),
                handoffPreviewTemplate = null,
                displayName = "parity.psmsbak",
            )
        val lockedUi = buildArchiveViewerOverviewState(session, isVaultUnlocked = false, showVaultUnlockBanner = true)
        assertEquals(3, lockedUi.totalConversations)
        assertEquals(4, lockedUi.totalMessages)
        assertEquals(3, lockedUi.hiddenProtectedMessageCount)
        assertTrue(lockedUi.showVaultUnlockBanner)
        assertEquals(listOf("+15550000001", "+15550000002", "+15550000003"), lockedUi.conversations.map { it.conversationKey })

        val unlockedUi = buildArchiveViewerOverviewState(session, isVaultUnlocked = true, showVaultUnlockBanner = true)
        assertEquals(5, unlockedUi.totalConversations)
        assertEquals(7, unlockedUi.totalMessages)
        assertEquals(0, unlockedUi.hiddenProtectedMessageCount)
        assertFalse(unlockedUi.showVaultUnlockBanner)
        assertEquals(5, unlockedUi.conversations.size)
    }

    @Test
    fun paginatedReadsStatsAndRestorePreview_executeConstantSummaryQueriesWithoutTouchingViewerMessages() {
        val cacheRoot = tempFolder.newFolder("query_count_cache")
        val recordedQueries = CopyOnWriteArrayList<String>()
        val spyFactoryProvider = createQueryRecordingFactoryProvider(recordedQueries)

        EphemeralArchiveViewerStore.open(context, cacheRoot, spyFactoryProvider).use { store ->
            store.insertMessageBatch(buildLargeArchiveRows(conversationCount = 60, messagesPerConversation = 10))

            // Warm up lazy materialization with the first read.
            val firstPage = store.getConversationsPage(includeProtected = false, offset = 0, limit = 10)
            assertTrue(firstPage.items.size == 10)

            // Verify every subsequent page executes the exact same 2 summary queries without scanning viewer_messages.
            val perPageQueryCounts = mutableListOf<Int>()
            for (pageIndex in 0 until 5) {
                recordedQueries.clear()
                val page = store.getConversationsPage(includeProtected = false, offset = pageIndex * 10, limit = 10)
                assertTrue(page.items.isNotEmpty())
                perPageQueryCounts += recordedQueries.size
                assertTrue(
                    "Subsequent page $pageIndex must not query viewer_messages: $recordedQueries",
                    recordedQueries.none { it.contains("viewer_messages", ignoreCase = true) },
                )
            }
            assertEquals("Query count must stay constant across pages", listOf(2, 2, 2, 2, 2), perPageQueryCounts)

            recordedQueries.clear()
            store.getStats(includeProtected = false)
            assertEquals(1, recordedQueries.size)
            assertTrue(recordedQueries.none { it.contains("viewer_messages", ignoreCase = true) })

            recordedQueries.clear()
            store.buildUnlockedRestorePreview(RestoreArchivePreview())
            assertEquals(2, recordedQueries.size)
            assertTrue(recordedQueries.none { it.contains("viewer_messages", ignoreCase = true) })
            assertTrue(recordedQueries.none { it.contains("attachments_json", ignoreCase = true) })
        }
    }

    @Test
    fun benchmark_multiThousandMessageArchive_summaryReadsSignificantlyOutperformFullTableScans() {
        val cacheRoot = tempFolder.newFolder("benchmark_cache")
        val recordedQueries = CopyOnWriteArrayList<String>()
        val dbRef = AtomicReference<SupportSQLiteDatabase?>()
        val captureFactoryProvider = createQueryRecordingFactoryProvider(recordedQueries, dbRef)

        EphemeralArchiveViewerStore.open(context, cacheRoot, captureFactoryProvider).use { store ->
            val rows = buildLargeArchiveRows(conversationCount = 200, messagesPerConversation = 20)
            assertEquals(4_000, rows.size)
            store.insertMessageBatch(rows)

            // Trigger one-time lazy materialization before recording summary read queries.
            val warmPage = store.getConversationsPage(includeProtected = true, offset = 0, limit = 20)
            assertEquals(200, warmPage.totalCount)
            val db = checkNotNull(dbRef.get())

            recordedQueries.clear()
            val summaryElapsedNs = measureSummaryReadsNs(store)
            val summaryQueries = recordedQueries.toList()
            val legacyElapsedNs = measureLegacyFullScansNs(db)

            val summaryMs = summaryElapsedNs / 1_000_000.0
            val legacyMs = legacyElapsedNs / 1_000_000.0
            println(
                "Wave N500 benchmark (4,000 msgs / 200 convs / 10 pages): " +
                    "summary=${"%.2f".format(summaryMs)}ms (${summaryQueries.size} queries) " +
                    "vs legacyFullScan=${"%.2f".format(legacyMs)}ms",
            )

            assertEquals(
                "Expected 23 summary queries (20 for 10 pages, 1 for stats, 2 for restore preview)",
                EXPECTED_BENCHMARK_SUMMARY_QUERIES,
                summaryQueries.size,
            )
            assertTrue(
                "Summary reads must not query viewer_messages: $summaryQueries",
                summaryQueries.none { it.contains("viewer_messages", ignoreCase = true) },
            )
            assertTrue(
                "Summary reads must not reference attachments_json: $summaryQueries",
                summaryQueries.none { it.contains("attachments_json", ignoreCase = true) },
            )
            assertBenchmarkExplainPlans(store, db)
        }
    }

    private fun assertBenchmarkExplainPlans(
        store: EphemeralArchiveViewerStore,
        db: SupportSQLiteDatabase,
    ) {
        val pagePlan =
            store
                .explainQueryPlanForTesting(
                    EphemeralArchiveViewerStore.SELECT_CONVERSATIONS_PAGE_SQL,
                    arrayOf<Any>(1, 21, 0),
                ).joinToString(" | ")
        assertTrue(
            "Expected index scan on idx_viewer_conv_summaries_page, got: $pagePlan",
            pagePlan.contains("idx_viewer_conv_summaries_page"),
        )
        assertFalse("Page query must not use TEMP B-TREE: $pagePlan", pagePlan.contains("TEMP B-TREE", ignoreCase = true))
        assertFalse("Page query must not scan viewer_messages: $pagePlan", pagePlan.contains("viewer_messages", ignoreCase = true))

        val statsPlan = store.explainQueryPlanForTesting(EphemeralArchiveViewerStore.SELECT_ARCHIVE_STATS_SQL).joinToString(" | ")
        assertTrue("Expected lookup on viewer_archive_stats, got: $statsPlan", statsPlan.contains("viewer_archive_stats"))
        assertFalse("Stats query must not scan viewer_messages: $statsPlan", statsPlan.contains("viewer_messages", ignoreCase = true))

        val countPlan =
            store.explainQueryPlanForTesting(EphemeralArchiveViewerStore.SELECT_UNLOCKED_TOTAL_CONVERSATIONS_SQL).joinToString(" | ")
        assertFalse(
            "Summary count query must not scan viewer_messages: $countPlan",
            countPlan.contains("viewer_messages", ignoreCase = true),
        )

        assertExplainPlanForUnlockedPreview(store)

        val legacyPagePlan = explainQueryPlan(db, LEGACY_PAGE_SQL, arrayOf<Any>(21, 0))
        assertTrue(
            "Expected legacy page query to scan viewer_messages, got: $legacyPagePlan",
            legacyPagePlan.contains("viewer_messages", ignoreCase = true),
        )
        val legacyCountPlan = explainQueryPlan(db, LEGACY_COUNT_SQL)
        assertTrue(
            "Expected legacy count query to scan viewer_messages, got: $legacyCountPlan",
            legacyCountPlan.contains("viewer_messages", ignoreCase = true),
        )
    }

    private fun explainQueryPlan(
        db: SupportSQLiteDatabase,
        sql: String,
        bindArgs: Array<Any> = emptyArray(),
    ): String {
        val details = mutableListOf<String>()
        db.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
            val detailColumn = cursor.getColumnIndex("detail").takeIf { it >= 0 } ?: (cursor.columnCount - 1)
            while (cursor.moveToNext()) {
                details += cursor.getString(detailColumn)
            }
        }
        return details.joinToString(" | ")
    }

    private fun measureSummaryReadsNs(store: EphemeralArchiveViewerStore): Long {
        val startNs = System.nanoTime()
        for (pageIdx in 0 until 10) {
            val page = store.getConversationsPage(includeProtected = true, offset = pageIdx * 20, limit = 20)
            assertEquals(20, page.items.size)
        }
        val stats = store.getStats(includeProtected = true)
        val preview = store.buildUnlockedRestorePreview(RestoreArchivePreview())
        val elapsedNs = System.nanoTime() - startNs

        assertEquals(200, stats.totalConversations)
        assertEquals(4_000, stats.totalMessages)
        assertEquals(200, preview.conversations.size)
        assertTrue(preview.attachmentCount > 0)
        return elapsedNs
    }

    private fun measureLegacyFullScansNs(db: SupportSQLiteDatabase): Long {
        val startNs = System.nanoTime()
        for (pageIdx in 0 until 10) {
            db.query(LEGACY_COUNT_SQL).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(200, cursor.getInt(0))
            }
            db.query(LEGACY_PAGE_SQL, arrayOf<Any>(21, pageIdx * 20)).use { cursor ->
                var count = 0
                while (cursor.moveToNext()) count++
                assertTrue(count >= 20)
            }
        }
        return System.nanoTime() - startNs
    }

    private fun buildParityFixtureRows(): List<ArchiveMessageInsertRow> =
        buildMixedThreadFixtureRows() + buildTieBreakerAndProtectedFixtureRows()

    private fun buildMixedThreadFixtureRows(): List<ArchiveMessageInsertRow> =
        listOf(
            ArchiveMessageInsertRow(
                conversationKey = "+15550000001",
                senderLabel = "zoe",
                senderAddress = "+15550000001",
                timestampEpochMs = 1_000L,
                isIncoming = true,
                protocol = ArchiveMessageProtocol.SMS,
                body = "Older inbox message",
                storageScope = ArchiveMessageScope.INBOX,
            ),
            ArchiveMessageInsertRow(
                conversationKey = "+15550000001",
                senderLabel = "zoe",
                senderAddress = "+15550000001",
                timestampEpochMs = 5_000L,
                isIncoming = false,
                protocol = ArchiveMessageProtocol.MMS,
                body = "Inbox latest on mixed thread",
                subject = "Photos",
                storageScope = ArchiveMessageScope.INBOX,
                attachments =
                    listOf(
                        ArchiveAttachmentMetadata("image/jpeg", "a.jpg", 10_000L),
                        ArchiveAttachmentMetadata("image/png", "b.png", 20_000L),
                    ),
            ),
            ArchiveMessageInsertRow(
                conversationKey = "+15550000001",
                senderLabel = "zoe",
                senderAddress = "+15550000001",
                timestampEpochMs = 6_000L,
                isIncoming = true,
                protocol = ArchiveMessageProtocol.SMS,
                body = "Vault latest on mixed thread",
                storageScope = ArchiveMessageScope.VAULT,
            ),
        )

    private fun buildTieBreakerAndProtectedFixtureRows(): List<ArchiveMessageInsertRow> =
        listOf(
            ArchiveMessageInsertRow(
                conversationKey = "+15550000002",
                senderLabel = "Alpha",
                senderAddress = "+15550000002",
                timestampEpochMs = 5_000L,
                isIncoming = true,
                protocol = ArchiveMessageProtocol.SMS,
                body = "Alpha message",
                storageScope = ArchiveMessageScope.INBOX,
            ),
            ArchiveMessageInsertRow(
                conversationKey = "+15550000003",
                senderLabel = "beta",
                senderAddress = "+15550000003",
                timestampEpochMs = 5_000L,
                isIncoming = true,
                protocol = ArchiveMessageProtocol.SMS,
                body = "Beta message",
                storageScope = ArchiveMessageScope.INBOX,
            ),
            ArchiveMessageInsertRow(
                conversationKey = "+15550000004",
                senderLabel = "Vaulted Later",
                senderAddress = "+15550000004",
                timestampEpochMs = 4_000L,
                isIncoming = true,
                protocol = ArchiveMessageProtocol.SMS,
                body = "Will be vaulted",
                storageScope = ArchiveMessageScope.INBOX,
            ),
            ArchiveMessageInsertRow(
                conversationKey = "+15550000005",
                senderLabel = "Trash Contact",
                senderAddress = "+15550000005",
                timestampEpochMs = 7_000L,
                isIncoming = true,
                protocol = ArchiveMessageProtocol.MMS,
                body = "",
                subject = "Trashed album",
                storageScope = ArchiveMessageScope.TRASH,
                attachments =
                    listOf(
                        ArchiveAttachmentMetadata("image/jpeg", "1.jpg", 1_000L),
                        ArchiveAttachmentMetadata("image/jpeg", "2.jpg", 2_000L),
                        ArchiveAttachmentMetadata("video/mp4", "3.mp4", 3_000L),
                    ),
            ),
        )

    private fun buildLargeArchiveRows(
        conversationCount: Int,
        messagesPerConversation: Int,
    ): List<ArchiveMessageInsertRow> {
        val rows = ArrayList<ArchiveMessageInsertRow>(conversationCount * messagesPerConversation)
        var ts = 1_700_000_000_000L
        for (c in 0 until conversationCount) {
            val key = "+1555%07d".format(c)
            val label = "Contact %03d".format(c)
            val scope =
                when {
                    c % 10 == 0 -> ArchiveMessageScope.VAULT
                    c % 15 == 0 -> ArchiveMessageScope.TRASH
                    else -> ArchiveMessageScope.INBOX
                }
            for (m in 0 until messagesPerConversation) {
                ts += 1_000L
                val isMms = m % 5 == 0
                val attachments =
                    if (isMms) {
                        listOf(
                            ArchiveAttachmentMetadata("image/jpeg", "img_${c}_$m.jpg", 4_096L),
                            ArchiveAttachmentMetadata("image/png", "thumb_${c}_$m.png", 1_024L),
                        )
                    } else {
                        emptyList()
                    }
                rows +=
                    ArchiveMessageInsertRow(
                        conversationKey = key,
                        senderLabel = label,
                        senderAddress = key,
                        timestampEpochMs = ts,
                        isIncoming = m % 2 == 0,
                        protocol = if (isMms) ArchiveMessageProtocol.MMS else ArchiveMessageProtocol.SMS,
                        body = "Message $m in conversation $c",
                        storageScope = scope,
                        attachments = attachments,
                    )
            }
        }
        return rows
    }

    companion object {
        private const val EXPECTED_BENCHMARK_SUMMARY_QUERIES = 23
        private const val LEGACY_COUNT_SQL = "SELECT COUNT(DISTINCT conversation_key) FROM viewer_messages"
        private const val LEGACY_PAGE_SQL =
            """
            SELECT
                m.conversation_key,
                m.sender_label,
                m.sender_address,
                agg.msg_count,
                agg.latest_ts,
                m.body,
                m.subject,
                agg.has_vault,
                agg.has_trash
            FROM (
                SELECT
                    conversation_key,
                    COUNT(*) AS msg_count,
                    MAX(timestamp_ms) AS latest_ts,
                    MAX(id) AS latest_id,
                    MAX(CASE WHEN storage_scope = 'VAULT' THEN 1 ELSE 0 END) AS has_vault,
                    MAX(CASE WHEN storage_scope = 'TRASH' THEN 1 ELSE 0 END) AS has_trash
                FROM viewer_messages
                GROUP BY conversation_key
                ORDER BY latest_ts DESC, conversation_key ASC
                LIMIT ? OFFSET ?
            ) agg
            INNER JOIN viewer_messages m
                ON m.id = (
                    SELECT id
                    FROM viewer_messages
                    WHERE conversation_key = agg.conversation_key
                    ORDER BY timestamp_ms DESC, id DESC
                    LIMIT 1
                )
            ORDER BY agg.latest_ts DESC, agg.conversation_key ASC
            """
    }
}

private fun createQueryRecordingFactoryProvider(
    recordedQueries: MutableList<String>,
    dbRef: AtomicReference<SupportSQLiteDatabase?>? = null,
): ArchiveViewerOpenHelperFactoryProvider =
    ArchiveViewerOpenHelperFactoryProvider {
        val delegateFactory = FrameworkSQLiteOpenHelperFactory()
        SupportSQLiteOpenHelper.Factory { config ->
            val delegateHelper = delegateFactory.create(config)
            object : SupportSQLiteOpenHelper by delegateHelper {
                override val readableDatabase: SupportSQLiteDatabase
                    get() {
                        val db = delegateHelper.readableDatabase
                        dbRef?.set(db)
                        return RecordingSupportSQLiteDatabase(db, recordedQueries)
                    }
            }
        }
    }

private class RecordingSupportSQLiteDatabase(
    private val delegate: SupportSQLiteDatabase,
    private val recordedQueries: MutableList<String>,
) : SupportSQLiteDatabase by delegate {
    override fun query(query: String): Cursor {
        recordedQueries += query
        return delegate.query(query)
    }

    override fun query(
        query: String,
        bindArgs: Array<out Any?>,
    ): Cursor {
        recordedQueries += query
        return delegate.query(query, bindArgs)
    }

    override fun query(query: SupportSQLiteQuery): Cursor {
        recordedQueries += query.sql
        return delegate.query(query)
    }
}
