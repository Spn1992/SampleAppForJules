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
                        .replace(":simSlot", "NULL")
                        .replace(":hasFallbackSubIds", "0")
                        .replace(":fallbackSubIds", "-1")
                        .replace(":attachmentsOnly", "0")
                        .replace(":category", "NULL")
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
}
