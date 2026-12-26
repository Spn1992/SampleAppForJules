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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BoundedSearchOutboundAndFolderIndexTest {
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
    fun `outbound SQL constants bind is_outbound directly without OR NULL wrapper`() {
        assertFalse(
            "Outbound metadata SQL must not wrap is_outbound in OR NULL",
            BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_PAGE_SQL.contains(
                ":isOutbound IS NULL",
                ignoreCase = true,
            ),
        )
        assertFalse(
            "Outbound with-body SQL must not wrap is_outbound in OR NULL",
            BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_WITH_BODY_PAGE_SQL.contains(
                ":isOutbound IS NULL",
                ignoreCase = true,
            ),
        )
        assertTrue(
            BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_PAGE_SQL.contains(
                "m.is_outbound = :isOutbound",
            ),
        )
        assertTrue(
            BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_WITH_BODY_PAGE_SQL.contains(
                "m.is_outbound = :isOutbound",
            ),
        )
    }

    @Test
    fun `EXPLAIN QUERY PLAN for outbound filter-only queries uses storage_state is_outbound timestamp_millis index`() =
        runTest {
            for (isOutboundLiteral in listOf("1", "0")) {
                val metadataPlan =
                    explainQueryPlan(
                        bindOutboundQuerySql(
                            BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_PAGE_SQL,
                            isOutboundLiteral = isOutboundLiteral,
                        ),
                    )
                assertTrue(
                    "Expected metadata outbound query (isOutbound=$isOutboundLiteral) to search " +
                        "index_message_meta_storage_state_is_outbound_timestamp_millis with (storage_state=? AND is_outbound=?), " +
                        "got: $metadataPlan",
                    metadataPlan.any { detail ->
                        detail.contains(
                            "index_message_meta_storage_state_is_outbound_timestamp_millis",
                            ignoreCase = true,
                        ) &&
                            detail.contains("storage_state=? AND is_outbound=?", ignoreCase = true)
                    },
                )
                assertTrue(
                    "Expected metadata outbound query not to join message_search_fts, got: $metadataPlan",
                    metadataPlan.none { it.contains("message_search_fts", ignoreCase = true) },
                )
                assertTrue(
                    "Expected metadata outbound query not to use TEMP B-TREE FOR ORDER BY, got: $metadataPlan",
                    metadataPlan.none { it.contains("TEMP B-TREE FOR ORDER BY", ignoreCase = true) },
                )

                val withBodyPlan =
                    explainQueryPlan(
                        bindOutboundQuerySql(
                            BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_WITH_BODY_PAGE_SQL,
                            isOutboundLiteral = isOutboundLiteral,
                        ),
                    )
                assertTrue(
                    "Expected with-body outbound query (isOutbound=$isOutboundLiteral) to search " +
                        "index_message_meta_storage_state_is_outbound_timestamp_millis with (storage_state=? AND is_outbound=?), " +
                        "got: $withBodyPlan",
                    withBodyPlan.any { detail ->
                        detail.contains(
                            "index_message_meta_storage_state_is_outbound_timestamp_millis",
                            ignoreCase = true,
                        ) &&
                            detail.contains("storage_state=? AND is_outbound=?", ignoreCase = true)
                    },
                )
            }
        }

    @Test
    fun `EXPLAIN QUERY PLAN for custom folder fast path uses audit covering index and protocol provider lookup index`() =
        runTest {
            val auditPlan =
                explainQueryPlan(
                    BoundedMessageQueryDao.GET_AUDIT_MESSAGE_IDS_BY_CUSTOM_FOLDER_NAME_PAGE_SQL
                        .replace(":customFolderName", "'Receipts'")
                        .replace(":afterMessageId", "''")
                        .replace(":limit", "200"),
                )
            assertTrue(
                "Expected custom folder audit page query to use covering index " +
                    "index_classification_audit_records_customFolderName_messageId, got: $auditPlan",
                auditPlan.any { detail ->
                    detail.contains(
                        "index_classification_audit_records_customFolderName_messageId",
                        ignoreCase = true,
                    )
                },
            )

            val metaLookupPlan =
                explainQueryPlan(
                    BoundedMessageQueryDao.GET_PROVIDER_BACKED_BY_PROTOCOL_AND_PROVIDER_IDS_SQL
                        .replace(":protocol", "'SMS'")
                        .replace(":providerIds", "101, 102"),
                )
            assertTrue(
                "Expected protocol/provider lookup to use index_message_meta_protocol_provider_message_id_storage_state, " +
                    "got: $metaLookupPlan",
                metaLookupPlan.any { detail ->
                    detail.contains(
                        "index_message_meta_protocol_provider_message_id_storage_state",
                        ignoreCase = true,
                    )
                },
            )

            val withBodyLookupPlan =
                explainQueryPlan(
                    BoundedMessageQueryDao.GET_PROVIDER_BACKED_WITH_BODY_BY_PROTOCOL_AND_PROVIDER_IDS_SQL
                        .replace(":protocol", "'SMS'")
                        .replace(":providerIds", "101, 102"),
                )
            assertTrue(
                "Expected with-body protocol/provider lookup to use " +
                    "index_message_meta_protocol_provider_message_id_storage_state, got: $withBodyLookupPlan",
                withBodyLookupPlan.any { detail ->
                    detail.contains(
                        "index_message_meta_protocol_provider_message_id_storage_state",
                        ignoreCase = true,
                    )
                },
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `outbound DAO variants match baseline filtered queries across sent, received, body filters, and keyset pagination`() =
        runTest {
            val baseTs = 1_796_300_000_000L
            val vaultDao = db.vaultTrashDao()

            suspend fun seed(
                providerId: Long,
                timestampMillis: Long,
                isOutbound: Boolean?,
                body: String,
                simSlot: Int = 1,
                isRead: Boolean = true,
                storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
            ): Long {
                val id =
                    vaultDao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = providerId,
                            address = "+1555000$providerId",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = providerId,
                            storageState = storageState,
                            timestampMillis = timestampMillis,
                            isRead = isRead,
                            simSlot = simSlot,
                            displayTitle = "Contact $providerId",
                            previewSummary = body.take(24),
                            isOutbound = isOutbound,
                            createdAtMillis = timestampMillis,
                            updatedAtMillis = timestampMillis,
                        ),
                    )
                vaultDao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = id,
                        senderAddress = "+1555000$providerId",
                        displayTitle = "Contact $providerId",
                        searchableBody = body,
                    ),
                )
                return id
            }

            // Equal timestamp pair to verify deterministic message_meta_id DESC tie-breaking
            seed(1L, baseTs + 1_000L, isOutbound = true, body = "Sent receipt Rs. 500")
            seed(2L, baseTs + 2_000L, isOutbound = true, body = "Sent link https://example.com/a")
            seed(3L, baseTs + 2_000L, isOutbound = true, body = "Sent second at same ts Rs. 900")
            seed(4L, baseTs + 3_000L, isOutbound = false, body = "Received alert Rs. 250", isRead = false)
            seed(5L, baseTs + 4_000L, isOutbound = false, body = "Received link https://example.com/b", simSlot = 2)
            seed(6L, baseTs + 5_000L, isOutbound = null, body = "Legacy unknown direction Rs. 100")
            seed(
                7L,
                baseTs + 6_000L,
                isOutbound = true,
                body = "Vault sent Rs. 9999",
                storageState = MessageStorageState.VAULT_OWNED,
            )
            seed(
                8L,
                baseTs + 7_000L,
                isOutbound = false,
                body = "Trash received Rs. 8888",
                storageState = MessageStorageState.TRASH_OWNED,
            )

            val queryDao = db.boundedMessageQueryDao()

            for (isOutbound in listOf(true, false)) {
                val baselineMeta = queryDao.queryProviderBackedFilteredPage(isOutbound = isOutbound, limit = 50)
                val outboundMeta = queryDao.queryProviderBackedOutboundFilteredPage(isOutbound = isOutbound, limit = 50)
                assertEquals(baselineMeta.map { it.messageMetaId }, outboundMeta.map { it.messageMetaId })
                assertTrue(outboundMeta.all { it.storageState == MessageStorageState.PROVIDER_BACKED })
                assertTrue(outboundMeta.all { it.isOutbound == isOutbound })

                val baselineBody =
                    queryDao.queryProviderBackedFilteredWithBodyPage(
                        isOutbound = isOutbound,
                        amountOnly = true,
                        limit = 50,
                    )
                val outboundBody =
                    queryDao.queryProviderBackedOutboundFilteredWithBodyPage(
                        isOutbound = isOutbound,
                        amountOnly = true,
                        limit = 50,
                    )
                assertEquals(baselineBody.map { it.meta.messageMetaId }, outboundBody.map { it.meta.messageMetaId })

                // Multi-page keyset cursor pagination (page size = 1)
                val pagedIds = mutableListOf<Long>()
                var cursorTs: Long? = null
                var cursorId = Long.MAX_VALUE
                while (true) {
                    val page =
                        queryDao.queryProviderBackedOutboundFilteredPage(
                            isOutbound = isOutbound,
                            cursorTimestampMillis = cursorTs,
                            cursorMessageMetaId = cursorId,
                            limit = 1,
                        )
                    if (page.isEmpty()) break
                    pagedIds += page.map { it.messageMetaId }
                    val last = page.last()
                    cursorTs = last.timestampMillis
                    cursorId = last.messageMetaId
                }
                assertEquals(baselineMeta.map { it.messageMetaId }, pagedIds)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `synthetic large-dataset benchmark compares monolithic filtered scan against outbound variant and custom folder fast path`() =
        runTest {
            val totalRows = 10_000
            val baseTs = 1_797_000_000_000L
            val sqliteDb = db.openHelper.writableDatabase
            sqliteDb.beginTransaction()
            try {
                val metaStmt =
                    sqliteDb.compileStatement(
                        """
                        INSERT INTO message_meta (
                            thread_id, address, normalized_address, protocol, provider_message_id,
                            storage_state, timestamp_millis, is_read, sim_slot, subscription_id,
                            display_title, preview_summary, attachment_count, mms_photo_count,
                            is_outbound, created_at_millis, updated_at_millis
                        ) VALUES (?, ?, ?, 'SMS', ?, 'PROVIDER_BACKED', ?, 1, 1, 11, ?, ?, 0, 0, ?, ?, ?)
                        """.trimIndent(),
                    )
                val auditStmt =
                    sqliteDb.compileStatement(
                        """
                        INSERT INTO classification_audit_records (
                            messageId, category, customFolderName, labelsCsv,
                            transactionScore, promotionScore, confidence, traiSuffix,
                            traiPriorWeight, winningRuleId, rulePackVersion, normalizedTemplateHash,
                            phishingFlagged, passbookEligible, visibleInAllMessages, evaluatedAtEpochMs
                        ) VALUES (?, 'PERSONAL', ?, '', 0.0, 0.0, 1.0, '', 0.0, 'bench', 'v1', ?, 0, 0, 1, ?)
                        """.trimIndent(),
                    )
                for (i in 1..totalRows) {
                    val ts = baseTs + i * 1_000L
                    // Sparse sent rows (older half, 0.5% of inbox) and sparse custom folder rows (0.5% of inbox)
                    val isOutbound = if (i <= 50) 1L else 0L
                    val folder = if (i <= 50) "Receipts" else null

                    metaStmt.clearBindings()
                    metaStmt.bindLong(1, i.toLong())
                    metaStmt.bindString(2, "+1555000$i")
                    metaStmt.bindString(3, "+1555000$i")
                    metaStmt.bindLong(4, i.toLong())
                    metaStmt.bindLong(5, ts)
                    metaStmt.bindString(6, "Sender $i")
                    metaStmt.bindString(7, "Benchmark message #$i")
                    metaStmt.bindLong(8, isOutbound)
                    metaStmt.bindLong(9, ts)
                    metaStmt.bindLong(10, ts)
                    metaStmt.executeInsert()

                    auditStmt.clearBindings()
                    auditStmt.bindString(1, "sms:$i")
                    if (folder != null) {
                        auditStmt.bindString(2, folder)
                    } else {
                        auditStmt.bindNull(2)
                    }
                    auditStmt.bindString(3, "h-$i")
                    auditStmt.bindLong(4, ts)
                    auditStmt.executeInsert()
                }
                sqliteDb.setTransactionSuccessful()
            } finally {
                sqliteDb.endTransaction()
            }

            val queryDao = db.boundedMessageQueryDao()
            val iterations = 10

            // Warmup
            val baselineOutbound = queryDao.queryProviderBackedFilteredPage(isOutbound = true, limit = 50)
            val fastOutbound = queryDao.queryProviderBackedOutboundFilteredPage(isOutbound = true, limit = 50)
            assertEquals(baselineOutbound.map { it.messageMetaId }, fastOutbound.map { it.messageMetaId })
            assertEquals(50, fastOutbound.size)

            val baselineFolder = queryDao.queryProviderBackedFilteredPage(customFolderName = "Receipts", limit = 50)
            val fastFolderIds =
                queryDao
                    .getAuditMessageIdsByCustomFolderNamePage(customFolderName = "Receipts", limit = 200)
                    .mapNotNull { it.removePrefix("sms:").toLongOrNull() }
            val fastFolder = queryDao.getProviderBackedByProtocolAndProviderIds(MessageProtocol.SMS, fastFolderIds)
            assertEquals(baselineFolder.map { it.messageMetaId }, fastFolder.map { it.messageMetaId })
            assertEquals(50, fastFolder.size)

            val baselineOutboundStart = System.nanoTime()
            repeat(iterations) {
                queryDao.queryProviderBackedFilteredPage(isOutbound = true, limit = 50)
            }
            val baselineOutboundMs = (System.nanoTime() - baselineOutboundStart) / 1_000_000.0 / iterations

            val fastOutboundStart = System.nanoTime()
            repeat(iterations) {
                queryDao.queryProviderBackedOutboundFilteredPage(isOutbound = true, limit = 50)
            }
            val fastOutboundMs = (System.nanoTime() - fastOutboundStart) / 1_000_000.0 / iterations

            val baselineFolderStart = System.nanoTime()
            repeat(iterations) {
                queryDao.queryProviderBackedFilteredPage(customFolderName = "Receipts", limit = 50)
            }
            val baselineFolderMs = (System.nanoTime() - baselineFolderStart) / 1_000_000.0 / iterations

            val fastFolderStart = System.nanoTime()
            repeat(iterations) {
                val ids =
                    queryDao
                        .getAuditMessageIdsByCustomFolderNamePage(customFolderName = "Receipts", limit = 200)
                        .mapNotNull { it.removePrefix("sms:").toLongOrNull() }
                queryDao.getProviderBackedByProtocolAndProviderIds(MessageProtocol.SMS, ids)
            }
            val fastFolderMs = (System.nanoTime() - fastFolderStart) / 1_000_000.0 / iterations

            println(
                "BENCHMARK_10K_ROWS: " +
                    "outbound baseline=${"%.3f".format(baselineOutboundMs)}ms vs indexed=${"%.3f".format(fastOutboundMs)}ms | " +
                    "folder baseline=${"%.3f".format(baselineFolderMs)}ms vs fastPath=${"%.3f".format(fastFolderMs)}ms",
            )
            assertTrue(fastOutboundMs >= 0.0 && fastFolderMs >= 0.0)
        }

    private fun explainQueryPlan(sql: String): List<String> {
        val planDetails = mutableListOf<String>()
        db.openHelper.readableDatabase.query(SimpleSQLiteQuery("EXPLAIN QUERY PLAN $sql")).use { cursor ->
            val detailIndex = cursor.getColumnIndexOrThrow("detail")
            while (cursor.moveToNext()) {
                planDetails += cursor.getString(detailIndex)
            }
        }
        return planDetails
    }

    private fun bindOutboundQuerySql(
        templateSql: String,
        isOutboundLiteral: String,
    ): String =
        templateSql
            .replace(":isOutbound", isOutboundLiteral)
            .replace(":minTimestampMillis", "NULL")
            .replace(":maxTimestampMillis", "NULL")
            .replace(":simSlot", "NULL")
            .replace(":hasFallbackSubIds", "0")
            .replace(":fallbackSubIds", "-1")
            .replace(":attachmentsOnly", "0")
            .replace(":imagesOnly", "0")
            .replace(":unreadOnly", "0")
            .replace(":contactFilterPattern", "NULL")
            .replace(":amountOnly", "0")
            .replace(":linksOnly", "0")
            .replace(":category", "NULL")
            .replace(":customFolderName", "NULL")
            .replace(":starredOnly", "0")
            .replace(":cursorTimestampMillis", "NULL")
            .replace(":cursorMessageMetaId", Long.MAX_VALUE.toString())
            .replace(":limit", "50")
}
