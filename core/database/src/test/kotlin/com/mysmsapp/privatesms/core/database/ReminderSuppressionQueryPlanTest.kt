package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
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
class ReminderSuppressionQueryPlanTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        if (db.isOpen) {
            db.close()
        }
    }

    @Test
    fun `getSuppressedSourceMessageIds preserves exact SPAM, tombstone, and message_meta semantics`() =
        runTest {
            val reminderDao = db.reminderScheduleDao()
            val auditDao = db.classificationAuditDao()
            val vaultDao = db.vaultTrashDao()
            val now = 1_797_000_000_000L

            // Empty input returns empty without hitting SQLite IN ()
            assertTrue(reminderDao.getSuppressedSourceMessageIds(emptyList()).isEmpty())

            auditDao.upsertAll(
                listOf(
                    // Exact SPAM matches
                    spamAuditEntity("sms:101", SmsCategory.SPAM),
                    spamAuditEntity("102", SmsCategory.SPAM),
                    // Non-SPAM rows must not suppress
                    spamAuditEntity("sms:103", SmsCategory.TRANSACTIONS),
                    spamAuditEntity("104", SmsCategory.PROMOTIONS),
                    // Malformed, leading-zero, wrong-case, or MMS IDs must not suppress
                    spamAuditEntity("sms:0105", SmsCategory.SPAM),
                    spamAuditEntity("0106", SmsCategory.SPAM),
                    spamAuditEntity("SMS:107", SmsCategory.SPAM),
                    spamAuditEntity("mms:108", SmsCategory.SPAM),
                    spamAuditEntity("sms:109abc", SmsCategory.SPAM),
                    spamAuditEntity("110abc", SmsCategory.SPAM),
                    spamAuditEntity("sms: 111", SmsCategory.SPAM),
                ),
            )

            seedVaultedAndTrashedMessages(vaultDao = vaultDao, now = now)

            val queryIds = (101L..114L).toList() + listOf(101L, 102L, 112L)
            val suppressed = reminderDao.getSuppressedSourceMessageIds(queryIds)
            assertEquals(setOf(101L, 102L, 112L, 113L), suppressed.toSet())
            assertEquals(4, suppressed.size)
        }

    private suspend fun seedVaultedAndTrashedMessages(
        vaultDao: VaultTrashDao,
        now: Long,
    ) {
        val vaultedMetaId =
            vaultDao.insertMessageMeta(
                MessageMetaEntity(
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 112L,
                    threadId = 10L,
                    address = "+919800001112",
                    displayTitle = "Vaulted",
                    timestampMillis = now,
                    isRead = true,
                    storageState = MessageStorageState.VAULT_OWNED,
                    previewSummary = "Vaulted",
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        vaultDao.upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = vaultedMetaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = 112L,
                suppressedProviderUri = "content://sms/112",
                envelopeFingerprint = "fp-112",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = now,
            ),
        )
        vaultDao.insertMessageMeta(
            MessageMetaEntity(
                protocol = MessageProtocol.SMS,
                providerMessageId = 113L,
                threadId = 11L,
                address = "+919800001113",
                displayTitle = "Trashed",
                timestampMillis = now,
                isRead = true,
                storageState = MessageStorageState.TRASH_OWNED,
                previewSummary = "Trashed",
                createdAtMillis = now,
                updatedAtMillis = now,
            ),
        )
    }

    @Test
    fun `getSuppressedSourceMessageIds chunks multi-chunk inputs below SQLite bind limit`() =
        runTest {
            val reminderDao = db.reminderScheduleDao()
            val auditDao = db.classificationAuditDao()
            val totalIds = REMINDER_SUPPRESSION_QUERY_CHUNK_SIZE * 2 + 125 // 525 IDs across 3 chunks

            val expectedSuppressed =
                setOf(
                    1L,
                    REMINDER_SUPPRESSION_QUERY_CHUNK_SIZE.toLong(),
                    REMINDER_SUPPRESSION_QUERY_CHUNK_SIZE + 1L,
                    REMINDER_SUPPRESSION_QUERY_CHUNK_SIZE * 2L,
                    totalIds.toLong(),
                )
            auditDao.upsertAll(
                listOf(
                    spamAuditEntity("sms:1", SmsCategory.SPAM),
                    spamAuditEntity("${REMINDER_SUPPRESSION_QUERY_CHUNK_SIZE}", SmsCategory.SPAM),
                    spamAuditEntity("sms:${REMINDER_SUPPRESSION_QUERY_CHUNK_SIZE + 1}", SmsCategory.SPAM),
                    spamAuditEntity("${REMINDER_SUPPRESSION_QUERY_CHUNK_SIZE * 2}", SmsCategory.SPAM),
                    spamAuditEntity("sms:$totalIds", SmsCategory.SPAM),
                    spamAuditEntity("sms:2", SmsCategory.TRANSACTIONS),
                    spamAuditEntity("sms:03", SmsCategory.SPAM),
                ),
            )

            val queryIds = (1L..totalIds.toLong()).toList() + listOf(1L, totalIds.toLong())
            val suppressed = reminderDao.getSuppressedSourceMessageIds(queryIds)
            assertEquals(expectedSuppressed, suppressed.toSet())
            assertEquals(expectedSuppressed.size, suppressed.size)
        }

    @Test
    fun `explainQueryPlan searches classification_audit_records by primary key instead of category index`() =
        runTest {
            val auditDao = db.classificationAuditDao()
            auditDao.upsertAll(
                (1L..250L).map { id ->
                    spamAuditEntity("sms:$id", SmsCategory.SPAM)
                },
            )
            val sqliteDb = db.openHelper.writableDatabase

            // Verify both small (3 IDs) and full-chunk (200 IDs = 400 candidate messageIds) queries
            for (batchSize in listOf(3, REMINDER_SUPPRESSION_QUERY_CHUNK_SIZE)) {
                val ids = (1L..batchSize.toLong()).toList()
                val sourcePlaceholders = ids.joinToString(",") { it.toString() }
                val auditPlaceholders =
                    buildSpamAuditMessageIds(ids).joinToString(",") { "'$it'" }

                val sql =
                    """
                    SELECT DISTINCT suppressed_provider_id FROM suppression_tombstone
                    WHERE protocol = 'SMS'
                      AND ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
                      AND suppressed_provider_id IN ($sourcePlaceholders)
                    UNION
                    SELECT DISTINCT provider_message_id FROM message_meta
                    WHERE protocol = 'SMS'
                      AND storage_state != 'PROVIDER_BACKED'
                      AND provider_message_id IN ($sourcePlaceholders)
                    UNION
                    SELECT DISTINCT CASE
                        WHEN ca.messageId LIKE 'sms:%' THEN CAST(SUBSTR(ca.messageId, 5) AS INTEGER)
                        ELSE CAST(ca.messageId AS INTEGER)
                    END
                    FROM classification_audit_records ca
                    WHERE ca.messageId IN ($auditPlaceholders)
                      AND +ca.category = 'SPAM'
                    """.trimIndent()

                val planLines = explainQueryPlan(sqliteDb, sql)
                val joined = planLines.joinToString("\n")
                val auditLine =
                    planLines.firstOrNull { it.contains("classification_audit_records") }
                        ?: error("Expected classification_audit_records entry in EXPLAIN QUERY PLAN:\n$joined")

                assertTrue(
                    "Expected primary-key SEARCH on classification_audit_records for batchSize=$batchSize:\n$joined",
                    auditLine.contains("SEARCH ") &&
                        (
                            auditLine.contains("sqlite_autoindex_classification_audit_records_1") ||
                                auditLine.contains("PRIMARY KEY")
                        ),
                )
                assertFalse(
                    "Must NOT scan SPAM rows via index_classification_audit_records_category " +
                        "for batchSize=$batchSize:\n$joined",
                    auditLine.contains("index_classification_audit_records_category"),
                )
                assertFalse(
                    "Unexpected full table SCAN on classification_audit_records for batchSize=$batchSize:\n$joined",
                    auditLine.contains("SCAN "),
                )
            }
        }

    private fun explainQueryPlan(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
    ): List<String> {
        val lines = ArrayList<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail").takeIf { it >= 0 } ?: (cursor.columnCount - 1)
            while (cursor.moveToNext()) {
                lines.add(cursor.getString(detailIdx))
            }
        }
        return lines
    }

    private fun spamAuditEntity(
        messageId: String,
        category: SmsCategory,
    ): ClassificationAuditEntity =
        ClassificationAuditEntity(
            messageId = messageId,
            category = category.name,
            customFolderName = null,
            labelsCsv = "",
            transactionScore = 0.0,
            promotionScore = 0.0,
            confidence = 0.9,
            traiSuffix = "UNKNOWN",
            traiPriorWeight = 0.0,
            winningRuleId = "test-rule",
            rulePackVersion = "1",
            normalizedTemplateHash = "hash-$messageId",
            phishingFlagged = false,
            passbookEligible = false,
            visibleInAllMessages = true,
            evaluatedAtEpochMs = 1_797_000_000_000L,
        )
}
