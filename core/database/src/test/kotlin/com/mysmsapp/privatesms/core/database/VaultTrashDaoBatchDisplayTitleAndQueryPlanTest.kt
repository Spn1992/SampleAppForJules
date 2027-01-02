package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.flow.first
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

    @Test
    fun `EXPLAIN QUERY PLAN on observeArchivedSmsForVaultThread uses covering composite indexes without sqlite_stat1`() =
        runTest {
            val now = 1_766_400_000_000L
            seedPopulatedVaultSmsRows(count = 60, now = now)

            val sqliteDb = db.openHelper.readableDatabase
            assertSqliteStat1Empty(sqliteDb)

            val normalizedPlan =
                explainQueryPlan(
                    sqliteDb,
                    OBSERVE_ARCHIVED_SMS_FOR_VAULT_THREAD_SQL
                        .replace(":threadId", "3")
                        .replace(":normalizedAddress", "'+15550001003'"),
                ).replace("SEARCH TABLE ", "SEARCH ")
                    .replace("SCAN TABLE ", "SCAN ")

            assertTrue(
                "Expected covering index on (storage_state, thread_id, timestamp_millis), got: $normalizedPlan",
                normalizedPlan.contains(
                    "USING COVERING INDEX " +
                        "index_message_meta_storage_state_thread_id_timestamp_millis " +
                        "(storage_state=? AND thread_id=?)",
                ),
            )
            assertTrue(
                "Expected covering index on (storage_state, normalized_address, timestamp_millis), got: $normalizedPlan",
                normalizedPlan.contains(
                    "USING COVERING INDEX " +
                        "index_message_meta_storage_state_normalized_address_timestamp_millis " +
                        "(storage_state=? AND normalized_address=?)",
                ),
            )
            assertFalse(
                "Must not fall back to single-column (storage_state=?) scan, got: $normalizedPlan",
                normalizedPlan.contains("(storage_state=?)"),
            )
            assertFalse(
                "Must not full-scan message_meta, got: $normalizedPlan",
                normalizedPlan.contains("SCAN m") || normalizedPlan.contains("SCAN message_meta"),
            )
        }

    @Test
    fun `observeArchivedSmsForVaultThread preserves parity across all key combinations`() =
        runTest {
            val now = 1_766_500_000_000L
            val fixture = seedVaultThreadParityFixture(now)

            // Thread-only query (normalizedAddress empty)
            val threadOnlyResults = dao.observeArchivedSmsForVaultThread(threadId = 42L, normalizedAddress = "").first()
            assertEquals(
                listOf(fixture.bothKeysEarlyId, fixture.threadOnlyId, fixture.bothKeysLateId),
                threadOnlyResults.map { it.messageMetaId },
            )

            // Address-only query (threadId <= 0)
            val addressOnlyResults =
                dao.observeArchivedSmsForVaultThread(threadId = 0L, normalizedAddress = "+15551234567").first()
            assertEquals(
                listOf(fixture.addressOnlyId, fixture.bothKeysEarlyId, fixture.bothKeysLateId),
                addressOnlyResults.map { it.messageMetaId },
            )
            val negativeThreadResults =
                dao.observeArchivedSmsForVaultThread(threadId = -5L, normalizedAddress = "+15551234567").first()
            assertEquals(
                listOf(fixture.addressOnlyId, fixture.bothKeysEarlyId, fixture.bothKeysLateId),
                negativeThreadResults.map { it.messageMetaId },
            )

            // Dual-key query: includes thread-only, address-only, and deduplicated duplicate-match rows
            // sorted by date_millis ASC, message_meta_id ASC (tie-breaking addressOnlyId vs bothKeysEarlyId).
            val dualKeyResults =
                dao.observeArchivedSmsForVaultThread(threadId = 42L, normalizedAddress = "+15551234567").first()
            assertEquals(
                listOf(fixture.addressOnlyId, fixture.bothKeysEarlyId, fixture.threadOnlyId, fixture.bothKeysLateId),
                dualKeyResults.map { it.messageMetaId },
            )
            assertEquals(dualKeyResults.size, dualKeyResults.map { it.messageMetaId }.toSet().size)

            // Empty-key queries return empty list
            assertEquals(
                emptyList<ArchivedSmsEnvelopeEntity>(),
                dao.observeArchivedSmsForVaultThread(threadId = 0L, normalizedAddress = "").first(),
            )
            assertEquals(
                emptyList<ArchivedSmsEnvelopeEntity>(),
                dao.observeArchivedSmsForVaultThread(threadId = -1L, normalizedAddress = "").first(),
            )
        }

    private data class VaultSmsSeed(
        val providerId: Long,
        val storageState: MessageStorageState,
        val threadId: Long,
        val normalizedAddress: String,
        val body: String,
        val dateMillis: Long,
        val now: Long,
    )

    private data class VaultThreadParityFixture(
        val threadOnlyId: Long,
        val addressOnlyId: Long,
        val bothKeysEarlyId: Long,
        val bothKeysLateId: Long,
    )

    private suspend fun seedPopulatedVaultSmsRows(
        count: Int,
        now: Long,
    ) {
        val seeds =
            (1..count).map { index ->
                VaultSmsSeed(
                    providerId = index.toLong(),
                    storageState = MessageStorageState.VAULT_OWNED,
                    threadId = (index % 10 + 1).toLong(),
                    normalizedAddress = "+1555000${1000 + (index % 10)}",
                    body = "vault body $index",
                    dateMillis = now + index,
                    now = now + index,
                )
            }
        val metaIds =
            dao.insertMessageMetas(
                seeds.map { seed ->
                    buildMeta(seed.providerId, seed.storageState, "Vault ${seed.providerId}", seed.now).copy(
                        threadId = seed.threadId,
                        address = seed.normalizedAddress,
                        normalizedAddress = seed.normalizedAddress,
                    )
                },
            )
        dao.upsertArchivedSmsBatch(
            metaIds.zip(seeds) { metaId, seed -> buildArchivedSmsEnvelope(metaId, seed) },
        )
    }

    private suspend fun seedVaultThreadParityFixture(now: Long): VaultThreadParityFixture {
        val threadOnlyId =
            insertVaultSmsRow(
                VaultSmsSeed(1L, MessageStorageState.VAULT_OWNED, 42L, "+15550009999", "thread-only", now + 200L, now),
            )
        val addressOnlyId =
            insertVaultSmsRow(
                VaultSmsSeed(2L, MessageStorageState.VAULT_OWNED, 99L, "+15551234567", "address-only", now + 100L, now),
            )
        val bothKeysEarlyId =
            insertVaultSmsRow(
                VaultSmsSeed(3L, MessageStorageState.VAULT_OWNED, 42L, "+15551234567", "both-early", now + 100L, now),
            )
        val bothKeysLateId =
            insertVaultSmsRow(
                VaultSmsSeed(4L, MessageStorageState.VAULT_OWNED, 42L, "+15551234567", "both-late", now + 300L, now),
            )
        // Non-VAULT_OWNED rows and unrelated vault rows must be excluded.
        insertVaultSmsRow(
            VaultSmsSeed(5L, MessageStorageState.TRASH_OWNED, 42L, "+15551234567", "trashed", now + 50L, now),
        )
        insertVaultSmsRow(
            VaultSmsSeed(6L, MessageStorageState.PROVIDER_BACKED, 42L, "+15551234567", "inbox", now + 60L, now),
        )
        insertVaultSmsRow(
            VaultSmsSeed(7L, MessageStorageState.VAULT_OWNED, 77L, "+15557777777", "other-vault", now + 70L, now),
        )
        return VaultThreadParityFixture(
            threadOnlyId = threadOnlyId,
            addressOnlyId = addressOnlyId,
            bothKeysEarlyId = bothKeysEarlyId,
            bothKeysLateId = bothKeysLateId,
        )
    }

    private suspend fun insertVaultSmsRow(seed: VaultSmsSeed): Long {
        val metaId =
            dao.insertMessageMeta(
                buildMeta(seed.providerId, seed.storageState, seed.normalizedAddress, seed.now).copy(
                    threadId = seed.threadId,
                    address = seed.normalizedAddress,
                    normalizedAddress = seed.normalizedAddress,
                ),
            )
        dao.upsertArchivedSms(buildArchivedSmsEnvelope(metaId, seed))
        return metaId
    }

    private fun buildArchivedSmsEnvelope(
        messageMetaId: Long,
        seed: VaultSmsSeed,
    ): ArchivedSmsEnvelopeEntity =
        ArchivedSmsEnvelopeEntity(
            messageMetaId = messageMetaId,
            originalProviderId = seed.providerId,
            originalThreadId = seed.threadId,
            address = seed.normalizedAddress,
            body = seed.body,
            dateMillis = seed.dateMillis,
            dateSentMillis = seed.dateMillis,
            smsType = 1,
            read = true,
            seen = true,
            status = -1,
            subject = null,
            serviceCenter = null,
            protocolId = 0,
            replyPathPresent = false,
            locked = false,
            subId = 1,
            errorCode = 0,
            creator = null,
            person = null,
        )

    @Test
    fun `getSuppressionTombstoneProviderIds uses covering index and excludes non-positive provider IDs`() =
        runTest {
            val now = 1_766_500_000_000L
            val metaIds =
                dao.insertMessageMetas(
                    (1..20).map { index ->
                        buildMeta(
                            providerId = index.toLong(),
                            storageState = MessageStorageState.VAULT_OWNED,
                            displayTitle = "+1555100$index",
                            now = now,
                        )
                    },
                )
            val tombstones =
                metaIds.mapIndexed { index, metaId ->
                    val providerId =
                        if (index == 0) {
                            0L
                        } else if (index == 1) {
                            -5L
                        } else {
                            (index * 10).toLong()
                        }
                    SuppressionTombstoneEntity(
                        messageMetaId = metaId,
                        protocol = if (index % 2 == 0) MessageProtocol.SMS else MessageProtocol.MMS,
                        suppressedProviderId = providerId,
                        suppressedProviderUri = "content://sms/$providerId",
                        envelopeFingerprint = "fp-proj-$index",
                        ownershipState = MessageStorageState.VAULT_OWNED,
                        createdAtMillis = now + index,
                    )
                }
            dao.upsertSuppressionTombstones(tombstones)

            val projected = dao.getSuppressionTombstoneProviderIds()
            assertEquals(18, projected.size)
            assertTrue(projected.all { it.suppressedProviderId > 0L })

            val plan =
                explainQueryPlan(
                    db.openHelper.readableDatabase,
                    """
                    SELECT protocol, suppressed_provider_id
                    FROM suppression_tombstone
                    WHERE suppressed_provider_id > 0
                    """.trimIndent(),
                )
            assertTrue("Expected covering index scan, got: $plan", plan.contains("USING COVERING INDEX"))
            assertTrue(
                "Expected index_suppression_tombstone_protocol_suppressed_provider_id, got: $plan",
                plan.contains("index_suppression_tombstone_protocol_suppressed_provider_id"),
            )
        }

    @Test
    fun `getSuppressionTombstonesPage returns keyset paginated rows ordered by tombstone_id ASC`() =
        runTest {
            val now = 1_766_600_000_000L
            val metaIds =
                dao.insertMessageMetas(
                    (1..5).map { index ->
                        buildMeta(
                            providerId = (100 + index).toLong(),
                            storageState = MessageStorageState.TRASH_OWNED,
                            displayTitle = "+1555200$index",
                            now = now,
                        )
                    },
                )
            dao.upsertSuppressionTombstones(
                metaIds.mapIndexed { index, metaId ->
                    SuppressionTombstoneEntity(
                        messageMetaId = metaId,
                        protocol = MessageProtocol.SMS,
                        suppressedProviderId = (100 + index).toLong(),
                        suppressedProviderUri = "content://sms/${100 + index}",
                        envelopeFingerprint = "fp-page-$index",
                        ownershipState = MessageStorageState.TRASH_OWNED,
                        createdAtMillis = now + index,
                    )
                },
            )

            val collected = mutableListOf<SuppressionTombstoneEntity>()
            var afterId = 0L
            var pages = 0
            while (true) {
                val page = dao.getSuppressionTombstonesPage(afterTombstoneId = afterId, limit = 2)
                if (page.isEmpty()) break
                pages++
                collected.addAll(page)
                afterId = page.last().tombstoneId
                if (page.size < 2) break
            }

            assertEquals(3, pages)
            assertEquals(5, collected.size)
            assertEquals(collected.map { it.tombstoneId }.sorted(), collected.map { it.tombstoneId })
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

    private fun assertSqliteStat1Empty(sqliteDb: SupportSQLiteDatabase) {
        val hasStat1Rows =
            sqliteDb
                .query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'sqlite_stat1'")
                .use { cursor ->
                    if (!cursor.moveToFirst()) {
                        false
                    } else {
                        sqliteDb.query("SELECT COUNT(*) FROM sqlite_stat1").use { countCursor ->
                            countCursor.moveToFirst() && countCursor.getInt(0) > 0
                        }
                    }
                }
        assertFalse("Expected sqlite_stat1 to be empty before EXPLAIN QUERY PLAN", hasStat1Rows)
    }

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
