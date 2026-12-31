package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class BoundedMessageQueryDaoTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `EXPLAIN QUERY PLAN for searchProviderBackedFtsPage scans message_search_fts before message_meta when sqlite_stat1 is empty`() =
        runTest {
            val now = 1_765_500_000_000L
            for (i in 1..25) {
                val body = "Invoice #$i paid at merchant"
                val id =
                    db.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = i.toLong(),
                            address = "VM-BANK-S",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = i.toLong(),
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = now + i * 1_000L,
                            isRead = true,
                            displayTitle = "Bank",
                            previewSummary = body,
                            simSlot = 1,
                            subscriptionId = 11,
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )
                db.vaultTrashDao().upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = id,
                        senderAddress = "VM-BANK-S",
                        displayTitle = "Bank",
                        searchableBody = body,
                    ),
                )
            }

            val sqliteDb = db.openHelper.readableDatabase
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
            assertTrue("Expected sqlite_stat1 to be empty before EXPLAIN QUERY PLAN", !hasStat1Rows)

            val explainSql =
                "EXPLAIN QUERY PLAN " +
                    BoundedMessageQueryDao.SEARCH_PROVIDER_BACKED_FTS_PAGE_SQL
                        .replace(":ftsQuery", "'Invoice*'")
                        .replace(":minTimestampMillis", "NULL")
                        .replace(":maxTimestampMillis", "NULL")
                        .replace(":simSlot", "NULL")
                        .replace(":hasFallbackSubIds", "0")
                        .replace(":fallbackSubIds", "-1")
                        .replace(":attachmentsOnly", "0")
                        .replace(":imagesOnly", "0")
                        .replace(":unreadOnly", "0")
                        .replace(":contactFilterPattern", "NULL")
                        .replace(":category", "NULL")
                        .replace(":starredOnly", "0")
                        .replace(":cursorTimestampMillis", "NULL")
                        .replace(":cursorMessageMetaId", Long.MAX_VALUE.toString())
                        .replace(":limit", "50")

            val planDetails = mutableListOf<String>()
            sqliteDb.query(SimpleSQLiteQuery(explainSql)).use { cursor ->
                val detailIndex = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) {
                    planDetails += cursor.getString(detailIndex)
                }
            }

            val ftsStepIndex =
                planDetails.indexOfFirst { detail ->
                    detail.contains("fts", ignoreCase = true) ||
                        detail.contains("message_search_fts", ignoreCase = true)
                }
            val metaStepIndex =
                planDetails.indexOfFirst { detail ->
                    detail.contains("message_meta", ignoreCase = true) ||
                        detail.contains("SEARCH m USING", ignoreCase = true) ||
                        detail.contains("SCAN m ", ignoreCase = true)
                }

            assertTrue("Expected FTS scan step in query plan: $planDetails", ftsStepIndex >= 0)
            assertTrue("Expected message_meta lookup step in query plan: $planDetails", metaStepIndex >= 0)
            assertTrue(
                "Expected message_search_fts to be scanned before message_meta, got: $planDetails",
                ftsStepIndex < metaStepIndex,
            )
            assertTrue(
                "Expected message_meta inner lookup to use INTEGER PRIMARY KEY, got: ${planDetails[metaStepIndex]}",
                planDetails[metaStepIndex].contains("INTEGER PRIMARY KEY", ignoreCase = true),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `search and filtered pages apply SIM fallback and exclude Vault and Trash`() =
        runTest {
            val now = 1_765_500_000_000L

            suspend fun seed(
                providerId: Long,
                timestampOffset: Long,
                storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
                simSlot: Int?,
                subscriptionId: Int?,
            ) {
                val body = "Invoice statement #$providerId ready"
                val id =
                    db.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = providerId,
                            address = "VM-BANK-S",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = providerId,
                            storageState = storageState,
                            timestampMillis = now + timestampOffset,
                            isRead = true,
                            displayTitle = "Bank",
                            previewSummary = body,
                            simSlot = simSlot,
                            subscriptionId = subscriptionId,
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )
                db.vaultTrashDao().upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = id,
                        senderAddress = "VM-BANK-S",
                        displayTitle = "Bank",
                        searchableBody = body,
                    ),
                )
            }

            // Should NOT match SIM 2
            seed(providerId = 1L, timestampOffset = 1_000L, simSlot = 1, subscriptionId = 11)
            // Explicit simSlot = 1 takes precedence over subscriptionId = 22
            seed(providerId = 2L, timestampOffset = 2_000L, simSlot = 1, subscriptionId = 22)
            // Null simSlot with SIM 1 subId
            seed(providerId = 3L, timestampOffset = 3_000L, simSlot = null, subscriptionId = 11)
            // Vault & Trash with SIM 2 must stay excluded
            seed(
                providerId = 900L,
                timestampOffset = 9_000L,
                storageState = MessageStorageState.VAULT_OWNED,
                simSlot = 2,
                subscriptionId = 22,
            )
            seed(
                providerId = 901L,
                timestampOffset = 10_000L,
                storageState = MessageStorageState.TRASH_OWNED,
                simSlot = null,
                subscriptionId = 22,
            )

            // Should match SIM 2 (expected descending timestamp order: 6, 5, 4, 7)
            seed(providerId = 7L, timestampOffset = 4_000L, simSlot = -1, subscriptionId = 22)
            seed(providerId = 4L, timestampOffset = 5_000L, simSlot = 0, subscriptionId = 22)
            seed(providerId = 5L, timestampOffset = 6_000L, simSlot = null, subscriptionId = 22)
            seed(providerId = 6L, timestampOffset = 7_000L, simSlot = 2, subscriptionId = null)

            val dao = db.boundedMessageQueryDao()

            val ftsWithFallback =
                dao.searchProviderBackedFtsPage(
                    ftsQuery = "Invoice*",
                    simSlot = 2,
                    hasFallbackSubIds = true,
                    fallbackSubIds = listOf(22),
                    limit = 50,
                )
            assertEquals(listOf(6L, 5L, 4L, 7L), ftsWithFallback.map { it.providerMessageId })
            assertTrue(ftsWithFallback.all { it.storageState == MessageStorageState.PROVIDER_BACKED })

            val filteredWithFallback =
                dao.queryProviderBackedFilteredPage(
                    simSlot = 2,
                    hasFallbackSubIds = true,
                    fallbackSubIds = listOf(22),
                    limit = 50,
                )
            assertEquals(listOf(6L, 5L, 4L, 7L), filteredWithFallback.map { it.providerMessageId })
            assertTrue(filteredWithFallback.all { it.storageState == MessageStorageState.PROVIDER_BACKED })

            val ftsWithoutFallback =
                dao.searchProviderBackedFtsPage(
                    ftsQuery = "Invoice*",
                    simSlot = 2,
                    hasFallbackSubIds = false,
                    fallbackSubIds = BoundedMessageQueryDao.EMPTY_SUB_ID_SENTINEL,
                    limit = 50,
                )
            assertEquals(listOf(6L), ftsWithoutFallback.map { it.providerMessageId })
        }

    @Test
    @Suppress("LongMethod")
    fun `search and filtered pages push down starredOnly for SMS and MMS with combined filters and privacy isolation`() =
        runTest {
            val now = 1_765_600_000_000L

            suspend fun seed(
                providerId: Long?,
                protocol: MessageProtocol = MessageProtocol.SMS,
                timestampOffset: Long,
                storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
                simSlot: Int? = 1,
                body: String = "Booking code #$providerId confirmed",
                starred: Boolean = false,
                category: String? = null,
            ): Long {
                val id =
                    db.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = providerId ?: 9999L,
                            address = "VM-TRAVEL-S",
                            protocol = protocol,
                            providerMessageId = providerId,
                            storageState = storageState,
                            timestampMillis = now + timestampOffset,
                            isRead = true,
                            displayTitle = "Travel",
                            previewSummary = body,
                            attachmentCount = if (protocol == MessageProtocol.MMS) 1 else 0,
                            mmsPhotoCount = if (protocol == MessageProtocol.MMS) 1 else 0,
                            simSlot = simSlot,
                            subscriptionId = simSlot?.let { it * 11 },
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )
                db.vaultTrashDao().upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = id,
                        senderAddress = "VM-TRAVEL-S",
                        displayTitle = "Travel",
                        searchableBody = body,
                    ),
                )
                if (starred && providerId != null) {
                    val canonicalId =
                        when (protocol) {
                            MessageProtocol.SMS -> "sms:$providerId"
                            MessageProtocol.MMS -> "mms:$providerId"
                        }
                    db.starredMessageDao().star(
                        StarredMessageEntity(
                            messageId = canonicalId,
                            starredAtEpochMillis = now + timestampOffset,
                        ),
                    )
                }
                if (category != null && providerId != null) {
                    val canonicalId =
                        when (protocol) {
                            MessageProtocol.SMS -> "sms:$providerId"
                            MessageProtocol.MMS -> "mms:$providerId"
                        }
                    db.classificationAuditDao().upsertAll(
                        listOf(
                            ClassificationAuditEntity(
                                messageId = canonicalId,
                                category = category,
                                customFolderName = null,
                                labelsCsv = "",
                                transactionScore = 0.9,
                                promotionScore = 0.1,
                                confidence = 0.9,
                                traiSuffix = "S",
                                traiPriorWeight = 0.5,
                                winningRuleId = "test",
                                rulePackVersion = "v1",
                                normalizedTemplateHash = "hash-$canonicalId",
                                phishingFlagged = false,
                                passbookEligible = false,
                                visibleInAllMessages = true,
                                evaluatedAtEpochMs = now,
                            ),
                        ),
                    )
                }
                return id
            }

            // Starred PROVIDER_BACKED SMS (SIM 1, TRANSACTIONS)
            seed(
                providerId = 10L,
                protocol = MessageProtocol.SMS,
                timestampOffset = 1_000L,
                simSlot = 1,
                starred = true,
                category = "TRANSACTIONS",
            )
            // Starred PROVIDER_BACKED MMS (SIM 2, PERSONAL)
            seed(
                providerId = 20L,
                protocol = MessageProtocol.MMS,
                timestampOffset = 2_000L,
                simSlot = 2,
                starred = true,
                category = "PERSONAL",
            )
            // Starred PROVIDER_BACKED SMS (SIM 1, PERSONAL)
            seed(
                providerId = 30L,
                protocol = MessageProtocol.SMS,
                timestampOffset = 3_000L,
                simSlot = 1,
                starred = true,
                category = "PERSONAL",
            )
            // Unstarred PROVIDER_BACKED SMS
            seed(
                providerId = 40L,
                protocol = MessageProtocol.SMS,
                timestampOffset = 4_000L,
                simSlot = 1,
                starred = false,
                category = "TRANSACTIONS",
            )
            // PROVIDER_BACKED SMS with null providerMessageId (cannot match canonical ID)
            seed(
                providerId = null,
                protocol = MessageProtocol.SMS,
                timestampOffset = 5_000L,
                simSlot = 1,
                starred = false,
            )
            // Starred VAULT_OWNED and TRASH_OWNED must NEVER appear even though they exist in starred_messages
            seed(
                providerId = 900L,
                protocol = MessageProtocol.SMS,
                timestampOffset = 9_000L,
                storageState = MessageStorageState.VAULT_OWNED,
                simSlot = 1,
                starred = true,
                category = "TRANSACTIONS",
            )
            seed(
                providerId = 901L,
                protocol = MessageProtocol.MMS,
                timestampOffset = 10_000L,
                storageState = MessageStorageState.TRASH_OWNED,
                simSlot = 2,
                starred = true,
                category = "PERSONAL",
            )

            val dao = db.boundedMessageQueryDao()

            // Empty-query filtered page with starredOnly = true returns SMS & MMS in DESC order, excluding Vault/Trash
            val allStarred = dao.queryProviderBackedFilteredPage(starredOnly = true, limit = 50)
            assertEquals(listOf(30L, 20L, 10L), allStarred.map { it.providerMessageId })
            assertTrue(allStarred.all { it.storageState == MessageStorageState.PROVIDER_BACKED })

            // Bounded keyset pagination over starred results (limit = 2, then next page)
            val page1 = dao.queryProviderBackedFilteredPage(starredOnly = true, limit = 2)
            assertEquals(listOf(30L, 20L), page1.map { it.providerMessageId })
            val page2 =
                dao.queryProviderBackedFilteredPage(
                    starredOnly = true,
                    cursorTimestampMillis = page1.last().timestampMillis,
                    cursorMessageMetaId = page1.last().messageMetaId,
                    limit = 2,
                )
            assertEquals(listOf(10L), page2.map { it.providerMessageId })

            // FTS search with starredOnly = true
            val ftsStarred =
                dao.searchProviderBackedFtsPage(
                    ftsQuery = "Booking*",
                    starredOnly = true,
                    limit = 50,
                )
            assertEquals(listOf(30L, 20L, 10L), ftsStarred.map { it.providerMessageId })

            // FTS search with starredOnly = false includes unstarred PROVIDER_BACKED rows (still excludes Vault/Trash)
            val ftsAll =
                dao.searchProviderBackedFtsPage(
                    ftsQuery = "Booking*",
                    starredOnly = false,
                    limit = 50,
                )
            assertEquals(listOf(null, 40L, 30L, 20L, 10L), ftsAll.map { it.providerMessageId })

            // Combined filters: starredOnly + attachmentsOnly + simSlot = 2 -> only MMS 20L
            val combinedMms =
                dao.queryProviderBackedFilteredPage(
                    simSlot = 2,
                    attachmentsOnly = true,
                    starredOnly = true,
                    limit = 50,
                )
            assertEquals(listOf(20L), combinedMms.map { it.providerMessageId })

            // Combined filters: starredOnly + category = TRANSACTIONS -> only SMS 10L
            val combinedCategory =
                dao.searchProviderBackedFtsPage(
                    ftsQuery = "Booking*",
                    category = "TRANSACTIONS",
                    starredOnly = true,
                    limit = 50,
                )
            assertEquals(listOf(10L), combinedCategory.map { it.providerMessageId })

            // Unstarring immediately removes from SQL results
            db.starredMessageDao().unstar("sms:30")
            val afterUnstar = dao.queryProviderBackedFilteredPage(starredOnly = true, limit = 50)
            assertEquals(listOf(20L, 10L), afterUnstar.map { it.providerMessageId })
        }

    @Test
    @Suppress("LongMethod")
    fun `all four bounded page queries enforce inclusive maxTimestampMillis and metadata-only filters`() =
        runTest {
            val base = 1_765_700_000_000L

            suspend fun seed(
                providerId: Long,
                timestampMillis: Long,
                address: String = "+15550001001",
                displayTitle: String = "Alice",
                isRead: Boolean = true,
                mmsPhotoCount: Int = 0,
                storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
            ) {
                val body = "Statement #$providerId for Rs. 500"
                val id =
                    db.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = providerId,
                            address = address,
                            protocol = if (mmsPhotoCount > 0) MessageProtocol.MMS else MessageProtocol.SMS,
                            providerMessageId = providerId,
                            storageState = storageState,
                            timestampMillis = timestampMillis,
                            isRead = isRead,
                            displayTitle = displayTitle,
                            previewSummary = body,
                            mmsPhotoCount = mmsPhotoCount,
                            createdAtMillis = timestampMillis,
                            updatedAtMillis = timestampMillis,
                        ),
                    )
                db.vaultTrashDao().upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = id,
                        senderAddress = address,
                        displayTitle = displayTitle,
                        searchableBody = body,
                    ),
                )
            }

            // Below min
            seed(providerId = 1L, timestampMillis = base + 1_000L)
            // At exact min boundary
            seed(providerId = 2L, timestampMillis = base + 2_000L, isRead = false, mmsPhotoCount = 1, displayTitle = "Bob")
            // Two rows sharing exact max boundary to verify inclusive pagination
            seed(providerId = 3L, timestampMillis = base + 3_000L, isRead = false)
            seed(providerId = 4L, timestampMillis = base + 3_000L, isRead = true)
            // Above max
            seed(providerId = 5L, timestampMillis = base + 4_000L)
            // Vault inside range must stay excluded
            seed(
                providerId = 900L,
                timestampMillis = base + 2_500L,
                storageState = MessageStorageState.VAULT_OWNED,
            )

            val dao = db.boundedMessageQueryDao()
            val minTs = base + 2_000L
            val maxTs = base + 3_000L

            val filteredMeta =
                dao.queryProviderBackedFilteredPage(
                    minTimestampMillis = minTs,
                    maxTimestampMillis = maxTs,
                    limit = 50,
                )
            assertEquals(listOf(4L, 3L, 2L), filteredMeta.map { it.providerMessageId })

            // Keyset pagination across tied maxTimestampMillis rows
            val page1 =
                dao.queryProviderBackedFilteredPage(
                    minTimestampMillis = minTs,
                    maxTimestampMillis = maxTs,
                    limit = 1,
                )
            assertEquals(listOf(4L), page1.map { it.providerMessageId })
            val page2 =
                dao.queryProviderBackedFilteredPage(
                    minTimestampMillis = minTs,
                    maxTimestampMillis = maxTs,
                    cursorTimestampMillis = page1.last().timestampMillis,
                    cursorMessageMetaId = page1.last().messageMetaId,
                    limit = 2,
                )
            assertEquals(listOf(3L, 2L), page2.map { it.providerMessageId })

            val ftsMeta =
                dao.searchProviderBackedFtsPage(
                    ftsQuery = "Statement*",
                    minTimestampMillis = minTs,
                    maxTimestampMillis = maxTs,
                    limit = 50,
                )
            assertEquals(listOf(4L, 3L, 2L), ftsMeta.map { it.providerMessageId })

            val filteredWithBody =
                dao.queryProviderBackedFilteredWithBodyPage(
                    minTimestampMillis = minTs,
                    maxTimestampMillis = maxTs,
                    limit = 50,
                )
            assertEquals(listOf(4L, 3L, 2L), filteredWithBody.map { it.meta.providerMessageId })

            val ftsWithBody =
                dao.searchProviderBackedFtsWithBodyPage(
                    ftsQuery = "Statement*",
                    minTimestampMillis = minTs,
                    maxTimestampMillis = maxTs,
                    limit = 50,
                )
            assertEquals(listOf(4L, 3L, 2L), ftsWithBody.map { it.meta.providerMessageId })

            // Metadata-only queries support imagesOnly, unreadOnly, and contactFilterPattern
            val imagesUnreadContact =
                dao.queryProviderBackedFilteredPage(
                    minTimestampMillis = minTs,
                    maxTimestampMillis = maxTs,
                    imagesOnly = true,
                    unreadOnly = true,
                    contactFilterPattern = "%bob%",
                    limit = 50,
                )
            assertEquals(listOf(2L), imagesUnreadContact.map { it.providerMessageId })

            val ftsUnread =
                dao.searchProviderBackedFtsPage(
                    ftsQuery = "Statement*",
                    minTimestampMillis = minTs,
                    maxTimestampMillis = maxTs,
                    unreadOnly = true,
                    limit = 50,
                )
            assertEquals(listOf(3L, 2L), ftsUnread.map { it.providerMessageId })
        }

    @Test
    fun `EXPLAIN QUERY PLAN for queryProviderBackedFilteredPage uses storage_state and timestamp_millis index`() =
        runTest {
            val sqliteDb = db.openHelper.readableDatabase
            val explainSql =
                "EXPLAIN QUERY PLAN " +
                    BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_FILTERED_PAGE_SQL
                        .replace(":minTimestampMillis", "1000")
                        .replace(":maxTimestampMillis", "5000")
                        .replace(":simSlot", "NULL")
                        .replace(":hasFallbackSubIds", "0")
                        .replace(":fallbackSubIds", "-1")
                        .replace(":attachmentsOnly", "0")
                        .replace(":imagesOnly", "0")
                        .replace(":unreadOnly", "0")
                        .replace(":contactFilterPattern", "NULL")
                        .replace(":category", "NULL")
                        .replace(":starredOnly", "0")
                        .replace(":cursorTimestampMillis", "NULL")
                        .replace(":cursorMessageMetaId", Long.MAX_VALUE.toString())
                        .replace(":limit", "50")

            val planDetails = mutableListOf<String>()
            sqliteDb.query(SimpleSQLiteQuery(explainSql)).use { cursor ->
                val detailIndex = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) {
                    planDetails += cursor.getString(detailIndex)
                }
            }

            assertTrue(
                "Expected queryProviderBackedFilteredPage to use (storage_state, timestamp_millis) index, got: $planDetails",
                planDetails.any { detail ->
                    detail.contains("index_message_meta_storage_state_timestamp_millis", ignoreCase = true)
                },
            )
            assertTrue(
                "Expected metadata-only query not to join message_search_fts, got: $planDetails",
                planDetails.none { detail ->
                    detail.contains("message_search_fts", ignoreCase = true)
                },
            )
        }

    @Test
    fun `EXPLAIN QUERY PLAN for older-record check uses index without full table scan`() =
        runTest {
            val sqliteDb = db.openHelper.readableDatabase

            val olderCheckExplainSql =
                "EXPLAIN QUERY PLAN " +
                    BoundedMessageQueryDao.HAS_PROVIDER_BACKED_OLDER_THAN_FOR_THREAD_ID_SQL
                        .replace(":threadId", "42")
                        .replace(":beforeTimestampMillis", "1766000000000")

            val olderPlanDetails = mutableListOf<String>()
            sqliteDb.query(SimpleSQLiteQuery(olderCheckExplainSql)).use { cursor ->
                val detailIndex = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) {
                    olderPlanDetails += cursor.getString(detailIndex)
                }
            }
            assertTrue(
                "Expected older-record existence check to use {thread_id, storage_state} composite index, got: $olderPlanDetails",
                olderPlanDetails.any { detail ->
                    detail.contains("index_message_meta_thread_id_storage_state", ignoreCase = true) ||
                        detail.contains("index_message_meta_storage_state_thread_id", ignoreCase = true)
                },
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `thread-scoped substring search matches mid-word numeric and symbol queries escapes wildcards and excludes Vault and Trash`() =
        runTest {
            val baseTs = 1_766_100_000_000L
            val targetThreadId = 42L
            val targetAddress = "+1 (555) 234-5678"
            val vaultDao = db.vaultTrashDao()

            suspend fun seed(
                threadId: Long,
                address: String,
                providerId: Long,
                tsOffset: Long,
                body: String,
                previewSummary: String = body,
                storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
            ) {
                val rowId =
                    vaultDao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = threadId,
                            address = address,
                            protocol = MessageProtocol.SMS,
                            providerMessageId = providerId,
                            storageState = storageState,
                            timestampMillis = baseTs + tsOffset,
                            isRead = true,
                            displayTitle = "Contact",
                            previewSummary = previewSummary,
                            createdAtMillis = baseTs + tsOffset,
                            updatedAtMillis = baseTs + tsOffset,
                        ),
                    )
                vaultDao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = rowId,
                        senderAddress = address,
                        displayTitle = "Contact",
                        searchableBody = body,
                    ),
                )
            }

            seed(targetThreadId, targetAddress, 101L, 1_000L, "Card XX4567 charged $50 at store")
            seed(targetThreadId, targetAddress, 102L, 2_000L, "Debited ₹500 via UPI")
            seed(targetThreadId, targetAddress, 103L, 3_000L, "Discount 50% off promo")
            seed(targetThreadId, targetAddress, 104L, 4_000L, "Discount 500 points earned")
            seed(targetThreadId, targetAddress, 105L, 5_000L, "Ref user_id_99 confirmed")
            seed(targetThreadId, targetAddress, 106L, 6_000L, "Ref userXidX99 confirmed")
            seed(targetThreadId, targetAddress, 107L, 7_000L, "Path C:\\temp\\receipt.pdf")
            seed(targetThreadId, targetAddress, 108L, 8_000L, "Path C:tempreceipt.pdf")
            seed(
                threadId = targetThreadId,
                address = targetAddress,
                providerId = 109L,
                tsOffset = 9_000L,
                body = "Full body mentions hidden suffix ZZ9876 inside",
                previewSummary = "Full body mentions...",
            )

            // Vault & Trash in same thread must NEVER be returned
            seed(
                targetThreadId,
                targetAddress,
                9001L,
                10_000L,
                "Vault Card XX4567 50% user_id C:\\temp",
                storageState = MessageStorageState.VAULT_OWNED,
            )
            seed(
                targetThreadId,
                targetAddress,
                9002L,
                11_000L,
                "Trash Card XX4567 50% user_id C:\\temp",
                storageState = MessageStorageState.TRASH_OWNED,
            )
            // Other thread must NEVER be returned
            seed(99L, "+15559990000", 9003L, 12_000L, "Other thread Card XX4567")

            val dao = db.boundedMessageQueryDao()

            // Mid-word numeric substring
            val numericHits =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = BoundedMessageQueryDao.buildEscapedLikePattern("4567"),
                    threadId = targetThreadId,
                    limit = 50,
                )
            assertEquals(listOf(101L), numericHits.map { it.meta.providerMessageId })
            assertTrue(numericHits.all { it.meta.storageState == MessageStorageState.PROVIDER_BACKED })

            // Currency symbols
            assertEquals(
                listOf(101L),
                dao
                    .searchProviderBackedFilteredSubstringForThreadIdPage(
                        likePattern = BoundedMessageQueryDao.buildEscapedLikePattern("$50"),
                        threadId = targetThreadId,
                        limit = 50,
                    ).map { it.meta.providerMessageId },
            )
            assertEquals(
                listOf(102L),
                dao
                    .searchProviderBackedFilteredSubstringForThreadIdPage(
                        likePattern = BoundedMessageQueryDao.buildEscapedLikePattern("₹500"),
                        threadId = targetThreadId,
                        limit = 50,
                    ).map { it.meta.providerMessageId },
            )

            // Escaped SQL wildcards: %, _, \
            assertEquals(
                listOf(103L),
                dao
                    .searchProviderBackedFilteredSubstringForThreadIdPage(
                        likePattern = BoundedMessageQueryDao.buildEscapedLikePattern("50%"),
                        threadId = targetThreadId,
                        limit = 50,
                    ).map { it.meta.providerMessageId },
            )
            assertEquals(
                listOf(105L),
                dao
                    .searchProviderBackedFilteredSubstringForThreadIdPage(
                        likePattern = BoundedMessageQueryDao.buildEscapedLikePattern("user_id"),
                        threadId = targetThreadId,
                        limit = 50,
                    ).map { it.meta.providerMessageId },
            )
            assertEquals(
                listOf(107L),
                dao
                    .searchProviderBackedFilteredSubstringForThreadIdPage(
                        likePattern = BoundedMessageQueryDao.buildEscapedLikePattern("C:\\temp"),
                        threadId = targetThreadId,
                        limit = 50,
                    ).map { it.meta.providerMessageId },
            )

            // Searches full searchable_body even when preview_summary is truncated
            assertEquals(
                listOf(109L),
                dao
                    .searchProviderBackedFilteredSubstringForThreadIdPage(
                        likePattern = BoundedMessageQueryDao.buildEscapedLikePattern("9876"),
                        threadId = targetThreadId,
                        limit = 50,
                    ).map { it.meta.providerMessageId },
            )

            // Address-only thread lookup (threadId <= 0) with normalized address
            val addressOnlyHits =
                dao.searchProviderBackedFilteredSubstringForAddressPage(
                    likePattern = BoundedMessageQueryDao.buildEscapedLikePattern("4567"),
                    normalizedAddress = "+15552345678",
                    limit = 50,
                )
            assertEquals(listOf(101L), addressOnlyHits.map { it.meta.providerMessageId })
            assertTrue(addressOnlyHits.all { it.meta.storageState == MessageStorageState.PROVIDER_BACKED })
        }

    @Test
    @Suppress("LongMethod")
    fun `thread-scoped substring search paginates deterministically across tied timestamps and uses thread index`() =
        runTest {
            val baseTs = 1_766_200_000_000L
            val threadId = 55L
            val address = "+15550005555"
            val vaultDao = db.vaultTrashDao()

            // Seed 5 matching rows including two sharing an identical timestamp
            val timestamps = listOf(1_000L, 2_000L, 3_000L, 3_000L, 4_000L)
            timestamps.forEachIndexed { index, offset ->
                val providerId = (index + 1).toLong()
                val body = "Order XX4567 item #$providerId"
                val rowId =
                    vaultDao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = threadId,
                            address = address,
                            protocol = MessageProtocol.SMS,
                            providerMessageId = providerId,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = baseTs + offset,
                            isRead = true,
                            displayTitle = "Shop",
                            previewSummary = body,
                            createdAtMillis = baseTs + offset,
                            updatedAtMillis = baseTs + offset,
                        ),
                    )
                vaultDao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = rowId,
                        senderAddress = address,
                        displayTitle = "Shop",
                        searchableBody = body,
                    ),
                )
            }

            val dao = db.boundedMessageQueryDao()
            val pattern = BoundedMessageQueryDao.buildEscapedLikePattern("4567")

            val page1 = dao.searchProviderBackedFilteredSubstringForThreadIdPage(likePattern = pattern, threadId = threadId, limit = 2)
            assertEquals(listOf(5L, 4L), page1.map { it.meta.providerMessageId })

            val page2 =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = pattern,
                    threadId = threadId,
                    cursorTimestampMillis = page1.last().meta.timestampMillis,
                    cursorMessageMetaId = page1.last().meta.messageMetaId,
                    limit = 2,
                )
            assertEquals(listOf(3L, 2L), page2.map { it.meta.providerMessageId })

            val page3 =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = pattern,
                    threadId = threadId,
                    cursorTimestampMillis = page2.last().meta.timestampMillis,
                    cursorMessageMetaId = page2.last().meta.messageMetaId,
                    limit = 2,
                )
            assertEquals(listOf(1L), page3.map { it.meta.providerMessageId })

            // Verify EXPLAIN QUERY PLAN uses (thread_id, storage_state) index without full table scan
            val sqliteDb = db.openHelper.readableDatabase
            val explainSql =
                "EXPLAIN QUERY PLAN " +
                    BoundedMessageQueryDao.SEARCH_PROVIDER_BACKED_FILTERED_SUBSTRING_FOR_THREAD_ID_PAGE_SQL
                        .replace(":threadId", "55")
                        .replace(":likePattern", "'%4567%'")
                        .replace(":isOutbound", "NULL")
                        .replace(":senderNormalizedAddress", "NULL")
                        .replace(":minTimestampMillis", "NULL")
                        .replace(":maxTimestampMillis", "NULL")
                        .replace(":cursorTimestampMillis", "NULL")
                        .replace(":cursorMessageMetaId", Long.MAX_VALUE.toString())
                        .replace(":limit", "200")
            val planDetails = mutableListOf<String>()
            sqliteDb.query(SimpleSQLiteQuery(explainSql)).use { cursor ->
                val detailIndex = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) {
                    planDetails += cursor.getString(detailIndex)
                }
            }
            assertTrue(
                "Expected thread substring query to use index_message_meta_storage_state_thread_id_timestamp_millis, got: $planDetails",
                planDetails.any { detail ->
                    detail.contains("index_message_meta_storage_state_thread_id_timestamp_millis", ignoreCase = true)
                },
            )
            assertTrue(
                "Expected no USE TEMP B-TREE FOR ORDER BY for thread substring query, got: $planDetails",
                planDetails.none { it.contains("TEMP B-TREE", ignoreCase = true) },
            )
            assertTrue(
                "Expected no full table scan on message_meta, got: $planDetails",
                planDetails.none { it.contains("SCAN m", ignoreCase = true) || it.contains("SCAN message_meta", ignoreCase = true) },
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `filtered thread substring search pushes sender outbound and date bounds while isolating vault and trash`() =
        runTest {
            val baseTs = 1_766_300_000_000L
            val threadId = 77L
            val alice = "+15551112222"
            val bob = "+15553334444"
            val vaultDao = db.vaultTrashDao()

            suspend fun seed(
                providerId: Long,
                address: String,
                isOutbound: Boolean,
                timestampMillis: Long,
                searchableBody: String,
                previewSummary: String = searchableBody.take(24),
                storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
            ) {
                val rowId =
                    vaultDao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = threadId,
                            address = address,
                            protocol = MessageProtocol.SMS,
                            providerMessageId = providerId,
                            storageState = storageState,
                            timestampMillis = timestampMillis,
                            isRead = true,
                            displayTitle = address,
                            previewSummary = previewSummary,
                            createdAtMillis = timestampMillis,
                            updatedAtMillis = timestampMillis,
                            isOutbound = isOutbound,
                        ),
                    )
                vaultDao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = rowId,
                        senderAddress = address,
                        displayTitle = address,
                        searchableBody = searchableBody,
                    ),
                )
            }

            seed(1L, alice, false, baseTs + 1_000L, "Invoice #100 from Alice old")
            seed(2L, alice, true, baseTs + 2_000L, "Invoice #100 sent by me mid")
            seed(3L, bob, false, baseTs + 3_000L, "Invoice #100 from Bob recent")
            seed(4L, alice, false, baseTs + 4_000L, "Invoice #100 hidden in vault", storageState = MessageStorageState.VAULT_OWNED)
            seed(5L, bob, false, baseTs + 5_000L, "Invoice #100 moved to trash", storageState = MessageStorageState.TRASH_OWNED)

            val dao = db.boundedMessageQueryDao()
            val pattern = BoundedMessageQueryDao.buildEscapedLikePattern("Invoice #100")

            val allRows =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = pattern,
                    threadId = threadId,
                    limit = 20,
                )
            assertEquals(listOf(3L, 2L, 1L), allRows.map { it.meta.providerMessageId })
            assertTrue(allRows.all { it.meta.storageState == MessageStorageState.PROVIDER_BACKED })
            assertEquals("Invoice #100 from Bob recent", allRows.first().searchableBody)

            val outboundOnly =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = pattern,
                    threadId = threadId,
                    isOutbound = true,
                    limit = 20,
                )
            assertEquals(listOf(2L), outboundOnly.map { it.meta.providerMessageId })

            val bobOnly =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = pattern,
                    threadId = threadId,
                    isOutbound = false,
                    senderNormalizedAddress = bob,
                    limit = 20,
                )
            assertEquals(listOf(3L), bobOnly.map { it.meta.providerMessageId })

            val dateBounded =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = pattern,
                    threadId = threadId,
                    minTimestampMillis = baseTs + 1_500L,
                    maxTimestampMillis = baseTs + 2_500L,
                    limit = 20,
                )
            assertEquals(listOf(2L), dateBounded.map { it.meta.providerMessageId })

            val addressFiltered =
                dao.searchProviderBackedFilteredSubstringForAddressPage(
                    likePattern = pattern,
                    normalizedAddress = alice,
                    isOutbound = false,
                    minTimestampMillis = baseTs,
                    maxTimestampMillis = baseTs + 1_500L,
                    limit = 20,
                )
            assertEquals(listOf(1L), addressFiltered.map { it.meta.providerMessageId })
            assertTrue(addressFiltered.all { it.meta.storageState == MessageStorageState.PROVIDER_BACKED })

            // Nullable likePattern supports filter-only queries across threadId and address scopes
            val filterOnlyOutbound =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = null,
                    threadId = threadId,
                    isOutbound = true,
                    limit = 20,
                )
            assertEquals(listOf(2L), filterOnlyOutbound.map { it.meta.providerMessageId })

            val filterOnlyBob =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = null,
                    threadId = threadId,
                    isOutbound = false,
                    senderNormalizedAddress = bob,
                    limit = 20,
                )
            assertEquals(listOf(3L), filterOnlyBob.map { it.meta.providerMessageId })
            assertTrue(filterOnlyBob.all { it.meta.storageState == MessageStorageState.PROVIDER_BACKED })

            val filterOnlyAddressDateRange =
                dao.searchProviderBackedFilteredSubstringForAddressPage(
                    likePattern = null,
                    normalizedAddress = alice,
                    isOutbound = false,
                    minTimestampMillis = baseTs,
                    maxTimestampMillis = baseTs + 1_500L,
                    limit = 20,
                )
            assertEquals(listOf(1L), filterOnlyAddressDateRange.map { it.meta.providerMessageId })
        }

    @Test
    fun `EXPLAIN QUERY PLAN for getRecentProviderBackedSenders bounds message_meta scan with inner vault check`() =
        runTest {
            val now = 1_767_200_000_000L
            for (i in 1..20) {
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = i.toLong(),
                        address = "+1555010${i.toString().padStart(4, '0')}",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = i.toLong(),
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = now + i * 1_000L,
                        isRead = true,
                        displayTitle = "Sender $i",
                        previewSummary = "Body $i",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            }

            val explainSql =
                "EXPLAIN QUERY PLAN " +
                    BoundedMessageQueryDao.QUERY_RECENT_PROVIDER_BACKED_SENDERS_SQL
                        .replace(":scanLimit", "250")
                        .replace(":hasExcludedVaultAddresses", "0")
                        .replace(":excludedVaultAddresses", "'__empty__'")
                        .replace(":contactLikePattern", "'%no-match%'")
                        .replace(":limit", "20")

            val planLines =
                buildList {
                    db.openHelper.readableDatabase.query(SimpleSQLiteQuery(explainSql)).use { cursor ->
                        val detailIndex = cursor.getColumnIndexOrThrow("detail")
                        while (cursor.moveToNext()) add(cursor.getString(detailIndex))
                    }
                }
            val combinedPlan = planLines.joinToString("\n")
            val coroutineIndex = planLines.indexOfFirst { it.contains("CO-ROUTINE") || it.contains("MATERIALIZE") }
            val metaSearchIndex = planLines.indexOfFirst { it.contains("index_message_meta_storage_state_timestamp_millis") }
            val vaultSubqueryIndex = planLines.indexOfFirst { it.contains("vaulted_thread_rule") }
            val outerRecentScanIndex = planLines.indexOfFirst { it.contains("AS recent") }
            assertTrue("Expected bounded recent subquery in plan:\n$combinedPlan", coroutineIndex >= 0)
            assertTrue("Expected message_meta index lookup in plan:\n$combinedPlan", metaSearchIndex > coroutineIndex)
            assertTrue(
                "Expected vaulted_thread_rule check inside bounded recent subquery in plan:\n$combinedPlan",
                vaultSubqueryIndex > metaSearchIndex && outerRecentScanIndex > vaultSubqueryIndex,
            )
            assertTrue(
                "Expected no full table SCAN on message_meta in plan:\n$combinedPlan",
                planLines.none { it.contains("SCAN TABLE message_meta") || it.contains("SCAN m ") },
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `getRecentProviderBackedSenders bounds scanLimit window before LIKE and vault filtering on large fixture`() =
        runTest {
            val baseTime = 1_767_200_000_000L
            val olderCount = 2_500
            val recentWindow = 100

            // Seed 2,500 older PROVIDER_BACKED rows including a matching sender well outside scanLimit
            db.runInTransaction {
                val sqliteDb = db.openHelper.writableDatabase
                val sql =
                    """
                    INSERT INTO message_meta (
                        thread_id, address, normalized_address, protocol, provider_message_id,
                        storage_state, timestamp_millis, is_read, display_title, preview_summary,
                        attachment_count, mms_photo_count, is_outbound, sim_slot, subscription_id,
                        created_at_millis, updated_at_millis
                    ) VALUES (?, ?, ?, 'SMS', ?, 'PROVIDER_BACKED', ?, 1, ?, 'body', 0, 0, 0, 0, -1, ?, ?)
                    """.trimIndent()
                val stmt = sqliteDb.compileStatement(sql)
                for (i in 1..olderCount) {
                    val isLegacyTarget = i == 1
                    val address = if (isLegacyTarget) "+15550990001" else "+1555020${(i % 50).toString().padStart(4, '0')}"
                    val title = if (isLegacyTarget) "Legacy Match" else "Older Sender ${i % 50}"
                    val ts = baseTime + i.toLong()
                    stmt.clearBindings()
                    stmt.bindLong(1, i.toLong())
                    stmt.bindString(2, address)
                    stmt.bindString(3, address)
                    stmt.bindLong(4, i.toLong())
                    stmt.bindLong(5, ts)
                    stmt.bindString(6, title)
                    stmt.bindLong(7, ts)
                    stmt.bindLong(8, ts)
                    stmt.executeInsert()
                }
            }

            // Vault one thread and exclude another normalized address within the recent window
            val vaultedThreadId = 90_001L
            val excludedAddress = "+15550990002"
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = vaultedThreadId,
                    normalizedAddressKey = "+15550990003",
                    lockedAtMillis = baseTime + 10_000L,
                ),
            )

            // Seed 100 recent rows: 1 vaulted, 1 excluded address, 1 matching recent sender, rest filler
            for (i in 1..recentWindow) {
                val ts = baseTime + olderCount + i.toLong()
                val (threadId, address, title) =
                    when (i) {
                        recentWindow -> Triple(vaultedThreadId, "+15550990003", "Vaulted Recent")
                        recentWindow - 1 -> Triple(90_002L, excludedAddress, "Excluded Recent")
                        recentWindow - 2 -> Triple(90_003L, "+15550990004", "Recent Match")
                        else -> Triple(90_100L + i, "+1555030${i.toString().padStart(4, '0')}", "Filler $i")
                    }
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = threadId,
                        address = address,
                        protocol = MessageProtocol.SMS,
                        providerMessageId = (olderCount + i).toLong(),
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = ts,
                        isRead = true,
                        displayTitle = title,
                        previewSummary = "Recent body $i",
                        createdAtMillis = ts,
                        updatedAtMillis = ts,
                    ),
                )
            }

            val dao = db.boundedMessageQueryDao()

            // Legacy Match is at row 2,600 (outside scanLimit = 100), so bounded scan must NOT scan down to it
            val legacyMiss =
                dao.getRecentProviderBackedSenders(
                    contactLikePattern = "%Legacy Match%",
                    hasExcludedVaultAddresses = true,
                    excludedVaultAddresses = listOf(excludedAddress),
                    scanLimit = recentWindow,
                    limit = 20,
                )
            assertTrue("Expected scanLimit=$recentWindow to stop before older row 1", legacyMiss.isEmpty())

            // Recent Match is inside scanLimit = 100 and must be returned
            val recentHit =
                dao.getRecentProviderBackedSenders(
                    contactLikePattern = "%Recent Match%",
                    hasExcludedVaultAddresses = true,
                    excludedVaultAddresses = listOf(excludedAddress),
                    scanLimit = recentWindow,
                    limit = 20,
                )
            assertEquals(listOf("Recent Match"), recentHit.map { it.displayTitle })

            // Vaulted and excluded senders inside scanLimit = 100 must remain excluded
            val recentUnfiltered =
                dao.getRecentProviderBackedSenders(
                    contactLikePattern = null,
                    hasExcludedVaultAddresses = true,
                    excludedVaultAddresses = listOf(excludedAddress),
                    scanLimit = recentWindow,
                    limit = 20,
                )
            assertTrue(recentUnfiltered.none { it.threadId == vaultedThreadId })
            assertTrue(recentUnfiltered.none { it.normalizedAddress == excludedAddress })

            // Non-matching LIKE pattern on 2,600+ rows returns empty cleanly within bounded scan window
            val nonMatching =
                dao.getRecentProviderBackedSenders(
                    contactLikePattern = "%completely-absent-keyword%",
                    hasExcludedVaultAddresses = true,
                    excludedVaultAddresses = listOf(excludedAddress),
                    scanLimit = recentWindow,
                    limit = 20,
                )
            assertTrue(nonMatching.isEmpty())
        }

    @Test
    fun `getRecentProviderBackedSenders excludes 500 newer vaulted messages before applying scanLimit`() =
        runTest {
            val baseTime = 1_767_300_000_000L
            val publicThreadId = 70_001L
            val vaultedThreadId = 70_002L
            val vaultedAddress = "+15550770002"

            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = vaultedThreadId,
                    normalizedAddressKey = vaultedAddress,
                    lockedAtMillis = baseTime,
                ),
            )
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = publicThreadId,
                    address = "+15550770001",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 1L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = baseTime,
                    isRead = true,
                    displayTitle = "Public Older Sender",
                    previewSummary = "Hello from public sender",
                    createdAtMillis = baseTime,
                    updatedAtMillis = baseTime,
                ),
            )
            seedBulkProviderBackedRows(
                count = 500,
                startTimeMillis = baseTime + 1_000L,
                threadId = vaultedThreadId,
                address = vaultedAddress,
                displayTitle = "Vaulted Flood",
            )

            val dao = db.boundedMessageQueryDao()
            val recent = dao.getRecentProviderBackedSenders(scanLimit = 500, limit = 20)
            assertEquals(listOf("Public Older Sender"), recent.map { it.displayTitle })
            assertEquals(false, dao.hasProviderBackedMessagesBeyondScanLimit(scanLimit = 500))
        }

    @Test
    fun `tier2 sender fallback queries surface older non-vaulted senders and exclude vaulted rows`() =
        runTest {
            val baseTime = 1_767_400_000_000L
            val targetAddress = "+15550881234"
            val vaultedAddress = "+15550889999"
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 80_999L, normalizedAddressKey = vaultedAddress, lockedAtMillis = baseTime),
            )
            insertSenderRow(80_001L, "+1 (555) 088-1234", targetAddress, "Older Target", baseTime)
            insertSenderRow(80_999L, vaultedAddress, vaultedAddress, "Vaulted Older", baseTime + 500L)
            seedBulkProviderBackedRows(
                count = 600,
                startTimeMillis = baseTime + 1_000L,
                threadId = 80_100L,
                address = "+15550880000",
                displayTitle = "Recent Filler",
            )

            val dao = db.boundedMessageQueryDao()
            val byNormalized =
                dao.getProviderBackedSendersByNormalizedAddresses(
                    normalizedAddresses = listOf(targetAddress, vaultedAddress),
                    limit = 10,
                )
            assertEquals(listOf(targetAddress), byNormalized.map { it.normalizedAddress })

            val byFallbackDigits =
                dao.searchProviderBackedSendersFallback(
                    contactLikePattern = "%088-1234%",
                    digitLikePattern = "%0881234%",
                    scanLimit = 2_500,
                    limit = 10,
                )
            assertEquals(listOf("Older Target"), byFallbackDigits.map { it.displayTitle })
            assertEquals(true, dao.hasProviderBackedMessagesBeyondScanLimit(scanLimit = 500))
        }

    private suspend fun insertSenderRow(
        threadId: Long,
        address: String,
        normalizedAddress: String,
        displayTitle: String,
        timestampMillis: Long,
    ) {
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = threadId,
                address = address,
                normalizedAddress = normalizedAddress,
                protocol = MessageProtocol.SMS,
                providerMessageId = threadId,
                storageState = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = timestampMillis,
                isRead = true,
                displayTitle = displayTitle,
                previewSummary = "Message from $displayTitle",
                createdAtMillis = timestampMillis,
                updatedAtMillis = timestampMillis,
            ),
        )
    }

    private fun seedBulkProviderBackedRows(
        count: Int,
        startTimeMillis: Long,
        threadId: Long,
        address: String,
        displayTitle: String,
    ) {
        db.runInTransaction {
            val sqliteDb = db.openHelper.writableDatabase
            val sql =
                """
                INSERT INTO message_meta (
                    thread_id, address, normalized_address, protocol, provider_message_id,
                    storage_state, timestamp_millis, is_read, display_title, preview_summary,
                    attachment_count, mms_photo_count, is_outbound, sim_slot, subscription_id,
                    created_at_millis, updated_at_millis
                ) VALUES (?, ?, ?, 'SMS', ?, 'PROVIDER_BACKED', ?, 1, ?, 'body', 0, 0, 0, 0, -1, ?, ?)
                """.trimIndent()
            val stmt = sqliteDb.compileStatement(sql)
            for (i in 1..count) {
                val ts = startTimeMillis + i.toLong()
                stmt.clearBindings()
                stmt.bindLong(1, threadId)
                stmt.bindString(2, address)
                stmt.bindString(3, address)
                stmt.bindLong(4, 1_000L + i.toLong())
                stmt.bindLong(5, ts)
                stmt.bindString(6, displayTitle)
                stmt.bindLong(7, ts)
                stmt.bindLong(8, ts)
                stmt.executeInsert()
            }
        }
    }
}
