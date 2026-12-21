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
    @Suppress("LongMethod")
    fun `thread-scoped FTS returns target matches in one page despite 2500 cross-thread rows and excludes Vault and Trash`() =
        runTest {
            val baseTs = 1_766_000_000_000L
            val targetThreadId = 42L
            val targetAddress = "+1 (555) 234-5678"
            val vaultDao = db.vaultTrashDao()

            // Seed 2 matching PROVIDER_BACKED rows in the target thread (older than cross-thread noise)
            val targetIds = listOf(101L, 102L)
            targetIds.forEachIndexed { index, providerId ->
                val ts = baseTs + (index + 1) * 1_000L
                val body = "Invoice statement #$providerId for target thread"
                val rowId =
                    vaultDao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = targetThreadId,
                            address = targetAddress,
                            protocol = MessageProtocol.SMS,
                            providerMessageId = providerId,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = ts,
                            isRead = true,
                            displayTitle = "Target Contact",
                            previewSummary = body,
                            createdAtMillis = ts,
                            updatedAtMillis = ts,
                        ),
                    )
                vaultDao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = rowId,
                        senderAddress = targetAddress,
                        displayTitle = "Target Contact",
                        searchableBody = body,
                    ),
                )
            }

            // Seed VAULT_OWNED and TRASH_OWNED rows in the same target thread that must NEVER be returned
            listOf(
                9001L to MessageStorageState.VAULT_OWNED,
                9002L to MessageStorageState.TRASH_OWNED,
            ).forEachIndexed { index, (providerId, state) ->
                val ts = baseTs + 10_000L + index * 1_000L
                val body = "Invoice secret #$providerId"
                val rowId =
                    vaultDao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = targetThreadId,
                            address = targetAddress,
                            protocol = MessageProtocol.SMS,
                            providerMessageId = providerId,
                            storageState = state,
                            timestampMillis = ts,
                            isRead = true,
                            displayTitle = "Target Contact",
                            previewSummary = body,
                            createdAtMillis = ts,
                            updatedAtMillis = ts,
                        ),
                    )
                vaultDao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = rowId,
                        senderAddress = targetAddress,
                        displayTitle = "Target Contact",
                        searchableBody = body,
                    ),
                )
            }

            // Seed 2,500 newer matching rows across other threads
            val noiseStartTs = baseTs + 100_000L
            for (i in 1..2_500) {
                val ts = noiseStartTs + i * 1_000L
                val otherThreadId = 1_000L + (i % 100)
                val otherAddress = "+1555000${1000 + (i % 100)}"
                val body = "Invoice noise #$i from other thread"
                val rowId =
                    vaultDao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = otherThreadId,
                            address = otherAddress,
                            protocol = MessageProtocol.SMS,
                            providerMessageId = 10_000L + i,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = ts,
                            isRead = true,
                            displayTitle = "Other $i",
                            previewSummary = body,
                            createdAtMillis = ts,
                            updatedAtMillis = ts,
                        ),
                    )
                vaultDao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = rowId,
                        senderAddress = otherAddress,
                        displayTitle = "Other $i",
                        searchableBody = body,
                    ),
                )
            }

            val dao = db.boundedMessageQueryDao()

            // Single bounded page returns both target matches in descending timestamp order and zero noise/Vault/Trash rows
            val page =
                dao.searchProviderBackedFtsForThreadPage(
                    ftsQuery = "Invoice*",
                    threadId = targetThreadId,
                    limit = 50,
                )
            assertEquals(listOf(102L, 101L), page.map { it.providerMessageId })
            assertTrue(page.all { it.threadId == targetThreadId && it.storageState == MessageStorageState.PROVIDER_BACKED })

            // Parity check for address-only threads (threadId <= 0) using normalized address matching
            val addressOnlyPage =
                dao.searchProviderBackedFtsForThreadPage(
                    ftsQuery = "Invoice*",
                    threadId = -1L,
                    rawAddress = null,
                    normalizedAddress = "+15552345678",
                    limit = 50,
                )
            assertEquals(listOf(102L, 101L), addressOnlyPage.map { it.providerMessageId })
            assertTrue(addressOnlyPage.all { it.storageState == MessageStorageState.PROVIDER_BACKED })
        }

    @Test
    fun `EXPLAIN QUERY PLAN for thread-scoped FTS and older-record check uses FTS and indexes without full table scan`() =
        runTest {
            val sqliteDb = db.openHelper.readableDatabase

            val threadFtsExplainSql =
                "EXPLAIN QUERY PLAN " +
                    BoundedMessageQueryDao.SEARCH_PROVIDER_BACKED_FTS_FOR_THREAD_PAGE_SQL
                        .replace(":ftsQuery", "'Invoice*'")
                        .replace(":threadId", "42")
                        .replace(":rawAddress", "NULL")
                        .replace(":normalizedAddress", "NULL")
                        .replace(":cursorTimestampMillis", "NULL")
                        .replace(":cursorMessageMetaId", Long.MAX_VALUE.toString())
                        .replace(":limit", "200")

            val ftsPlanDetails = mutableListOf<String>()
            sqliteDb.query(SimpleSQLiteQuery(threadFtsExplainSql)).use { cursor ->
                val detailIndex = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) {
                    ftsPlanDetails += cursor.getString(detailIndex)
                }
            }

            val ftsStepIndex =
                ftsPlanDetails.indexOfFirst { detail ->
                    detail.contains("message_search_fts", ignoreCase = true) ||
                        detail.contains("VIRTUAL TABLE", ignoreCase = true)
                }
            val metaStepIndex =
                ftsPlanDetails.indexOfFirst { detail ->
                    detail.contains("message_meta", ignoreCase = true) ||
                        detail.contains("SEARCH m USING", ignoreCase = true)
                }
            assertTrue("Expected message_search_fts in query plan: $ftsPlanDetails", ftsStepIndex >= 0)
            assertTrue("Expected message_meta lookup in query plan: $ftsPlanDetails", metaStepIndex >= 0)
            assertTrue("Expected FTS before message_meta: $ftsPlanDetails", ftsStepIndex < metaStepIndex)
            assertTrue(
                "Expected message_meta to use INTEGER PRIMARY KEY or (thread_id, storage_state) index, got: ${ftsPlanDetails[metaStepIndex]}",
                ftsPlanDetails[metaStepIndex].contains("INTEGER PRIMARY KEY", ignoreCase = true) ||
                    ftsPlanDetails[metaStepIndex].contains("index_message_meta_thread_id_storage_state", ignoreCase = true),
            )
            assertTrue(
                "Expected no full table scan on message_meta, got: $ftsPlanDetails",
                ftsPlanDetails.none { it.contains("SCAN m", ignoreCase = true) || it.contains("SCAN message_meta", ignoreCase = true) },
            )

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
                "Expected older-record existence check to use (thread_id, storage_state) index, got: $olderPlanDetails",
                olderPlanDetails.any { it.contains("index_message_meta_thread_id_storage_state", ignoreCase = true) },
            )
        }
}
