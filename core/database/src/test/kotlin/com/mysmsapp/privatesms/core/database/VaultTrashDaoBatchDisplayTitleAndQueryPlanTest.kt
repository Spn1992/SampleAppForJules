package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class VaultTrashDaoBatchDisplayTitleAndQueryPlanTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        dao = db.vaultTrashDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `EXPLAIN QUERY PLAN on findTombstonesByProviderIdsChunk uses composite index not table scan`() =
        runTest {
            val now = 1_766_100_000_000L
            val metas =
                (1..200).map { index ->
                    buildMeta(
                        providerId = index.toLong(),
                        storageState = MessageStorageState.VAULT_OWNED,
                        displayTitle = "+1555000$index",
                        now = now,
                    )
                }
            val metaIds = dao.insertMessageMetas(metas)
            val tombstones =
                metaIds.mapIndexed { index, metaId ->
                    val providerId = (index + 1).toLong()
                    SuppressionTombstoneEntity(
                        messageMetaId = metaId,
                        protocol = if (index % 2 == 0) MessageProtocol.SMS else MessageProtocol.MMS,
                        suppressedProviderId = providerId,
                        suppressedProviderUri = "content://sms/$providerId",
                        envelopeFingerprint = "fp-$providerId",
                        ownershipState = MessageStorageState.VAULT_OWNED,
                        createdAtMillis = now,
                    )
                }
            dao.upsertSuppressionTombstones(tombstones)

            val sqliteDb = db.openHelper.readableDatabase
            val plan =
                explainQueryPlan(
                    sqliteDb,
                    """
                    SELECT * FROM suppression_tombstone
                    WHERE protocol = 'SMS'
                      AND suppressed_provider_id IN (1, 3, 5, 7, 9)
                    """.trimIndent(),
                )

            assertTrue(
                "Expected indexed search on suppression_tombstone, got: $plan",
                plan.contains("SEARCH suppression_tombstone USING INDEX") ||
                    plan.contains("SEARCH TABLE suppression_tombstone USING INDEX"),
            )
            assertTrue(
                "Expected composite index on (protocol, suppressed_provider_id), got: $plan",
                plan.contains("index_suppression_tombstone_protocol_suppressed_provider_id"),
            )
            assertFalse(
                "Must not full-scan suppression_tombstone, got: $plan",
                plan.contains("SCAN suppression_tombstone") ||
                    plan.contains("SCAN TABLE suppression_tombstone"),
            )
        }

    @Test
    fun `batch display title helpers chunk above 500 IDs and exclude hidden rows`() =
        runTest {
            val now = 1_766_200_000_000L
            val providerBackedMetas =
                (1..550).map { index ->
                    buildMeta(
                        providerId = index.toLong(),
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        displayTitle = "+15551230000",
                        now = now,
                    )
                }
            val hiddenMeta =
                buildMeta(
                    providerId = 9999L,
                    storageState = MessageStorageState.VAULT_OWNED,
                    displayTitle = "Secret Contact",
                    now = now,
                )

            val providerBackedIds = dao.insertMessageMetas(providerBackedMetas)
            val hiddenId = dao.insertMessageMeta(hiddenMeta)
            dao.upsertFtsEntries(
                providerBackedIds.map { metaId ->
                    MessageSearchFtsEntity(
                        rowId = metaId,
                        senderAddress = "+15551230000",
                        displayTitle = "+15551230000",
                        searchableBody = "hello batch $metaId",
                    )
                },
            )

            val mixedIds = providerBackedIds + hiddenId
            val filteredIds = dao.getProviderBackedIdsByIds(mixedIds)
            assertEquals(550, filteredIds.size)
            assertFalse(hiddenId in filteredIds)

            val updatedCount =
                dao.updateProviderBackedDisplayTitles(
                    messageMetaIds = mixedIds,
                    displayTitle = "Alice Renamed",
                    updatedAtMillis = now + 5_000L,
                )
            assertEquals(550, updatedCount)

            dao.updateFtsDisplayTitles(
                messageMetaIds = filteredIds,
                displayTitle = "Alice Renamed",
            )

            assertEquals("Secret Contact", dao.getMessageMetaById(hiddenId)?.displayTitle)
            assertEquals("Alice Renamed", dao.getMessageMetaById(providerBackedIds.first())?.displayTitle)
            assertEquals("Alice Renamed", dao.getMessageMetaById(providerBackedIds.last())?.displayTitle)

            val ftsMatches = dao.searchProviderBackedMessages("Alice")
            assertEquals(550, ftsMatches.size)
            assertFalse(ftsMatches.any { it.messageMetaId == hiddenId })
        }

    @Test
    fun `getMessageIdsByState returns matching IDs in ascending order and empty list when none`() =
        runTest {
            assertEquals(emptyList<Long>(), dao.getMessageIdsByState(MessageStorageState.TRASH_OWNED))

            val now = 1_766_300_000_000L
            val providerId = dao.insertMessageMeta(buildMeta(1L, MessageStorageState.PROVIDER_BACKED, "Inbox", now))
            val trashId1 = dao.insertMessageMeta(buildMeta(2L, MessageStorageState.TRASH_OWNED, "Trash 1", now + 20L))
            val vaultId = dao.insertMessageMeta(buildMeta(3L, MessageStorageState.VAULT_OWNED, "Vault", now + 10L))
            val trashId2 = dao.insertMessageMeta(buildMeta(4L, MessageStorageState.TRASH_OWNED, "Trash 2", now))

            assertEquals(listOf(trashId1, trashId2).sorted(), dao.getMessageIdsByState(MessageStorageState.TRASH_OWNED))
            assertEquals(listOf(vaultId), dao.getMessageIdsByState(MessageStorageState.VAULT_OWNED))
            assertEquals(listOf(providerId), dao.getMessageIdsByState(MessageStorageState.PROVIDER_BACKED))
        }

    @Test
    fun `EXPLAIN QUERY PLAN on getMessageIdsByState uses covering composite index`() =
        runTest {
            val now = 1_766_300_000_000L
            dao.insertMessageMetas(
                (1..50).map { index ->
                    val state =
                        when (index % 3) {
                            0 -> MessageStorageState.TRASH_OWNED
                            1 -> MessageStorageState.VAULT_OWNED
                            else -> MessageStorageState.PROVIDER_BACKED
                        }
                    buildMeta(index.toLong(), state, "Item $index", now + index)
                },
            )

            val plan =
                explainQueryPlan(
                    db.openHelper.readableDatabase,
                    """
                    SELECT message_meta_id FROM message_meta
                    WHERE storage_state = 'TRASH_OWNED'
                    ORDER BY message_meta_id ASC
                    """.trimIndent(),
                )

            assertTrue(
                "Expected covering index search on message_meta, got: $plan",
                plan.contains("USING COVERING INDEX"),
            )
            assertTrue(
                "Expected composite index on (storage_state, message_meta_id), got: $plan",
                plan.contains("index_message_meta_storage_state_message_meta_id"),
            )
            assertFalse(
                "Must not use temp B-tree for ORDER BY, got: $plan",
                plan.contains("USE TEMP B-TREE"),
            )
            assertFalse(
                "Must not full-scan message_meta, got: $plan",
                plan.contains("SCAN message_meta") || plan.contains("SCAN TABLE message_meta"),
            )
        }

    private fun buildMeta(
        providerId: Long,
        storageState: MessageStorageState,
        displayTitle: String,
        now: Long,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = 10L,
            address = "+15551230000",
            protocol = MessageProtocol.SMS,
            providerMessageId = providerId,
            storageState = storageState,
            timestampMillis = now + providerId,
            isRead = true,
            displayTitle = displayTitle,
            previewSummary = "preview $providerId",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            createdAtMillis = now,
            updatedAtMillis = now,
            normalizedAddress = "+15551230000",
        )

    private fun explainQueryPlan(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
    ): String {
        val lines = mutableListOf<String>()
        sqliteDb.query(SimpleSQLiteQuery("EXPLAIN QUERY PLAN $sql")).use { cursor ->
            val detailColumn = cursor.getColumnIndex("detail").takeIf { it >= 0 } ?: (cursor.columnCount - 1)
            while (cursor.moveToNext()) {
                lines += cursor.getString(detailColumn).orEmpty()
            }
        }
        return lines.joinToString("\n")
    }
}
