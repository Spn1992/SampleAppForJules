package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1425RematerializationKeysetMigration79To80Test {
    private val dbName = "wave_n1425_migration_79_80_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_79_80 creates composite keyset indexes, preserves rows, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)
            seedVersion79Database(context, dbName)

            val migratedDb = openMigratedDatabase(context, dbName)
            try {
                val sqliteDb = migratedDb.openHelper.writableDatabase
                sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                    assertFalse("Expected zero foreign_key_check violations", cursor.moveToFirst())
                }
                assertV80KeysetIndexesInstalled(sqliteDb)
                assertV80MigratedRowsPreserved(migratedDb)

                // Re-running MIGRATION_79_80 must be idempotent and preserve all rows and indexes.
                DatabaseMigrations.MIGRATION_79_80.migrate(sqliteDb)
                assertV80KeysetIndexesInstalled(sqliteDb)
                assertV80MigratedRowsPreserved(migratedDb)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `all four rematerialization queries use index-ordered scans without temp B-tree sorting`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                seedRematerializationScaleDataset(sqliteDb)

                assertAllFourRematerializationPlans(sqliteDb)

                sqliteDb.execSQL("ANALYZE")
                assertAllFourRematerializationPlans(sqliteDb)
            } finally {
                db.close()
            }
        }

    @Test
    fun `per-key keyset pagination returns exact ascending pages matching multi-key queries`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                seedRematerializationScaleDataset(db.openHelper.writableDatabase)
                val dao = db.boundedMessageQueryDao()

                assertAuditPaginationParity(dao)
                assertPassbookPaginationParity(dao)
                assertProviderBackedPaginationParity(dao)
                assertFtsExcludingPassbookPaginationOrder(dao)
            } finally {
                db.close()
            }
        }
}

private const val PASSBOOK_KEYSET_INDEX = "index_sms_message_meta_senderAddress_smsId"
private const val PROVIDER_KEYSET_INDEX =
    "index_message_meta_storage_state_protocol_normalized_address_message_meta_id"
private const val AUDIT_KEYSET_INDEX = "index_classification_audit_records_winningRuleId_messageId"

private fun openMigratedDatabase(
    context: Context,
    dbName: String,
): PrivateSmsDatabase =
    Room
        .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
        .addMigrations(*DatabaseMigrations.allMigrations)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()

private fun assertV80KeysetIndexesInstalled(db: SupportSQLiteDatabase) {
    assertIndexColumns(
        db = db,
        tableName = "sms_message_meta",
        indexName = PASSBOOK_KEYSET_INDEX,
        expectedColumns = listOf("senderAddress", "smsId"),
    )
    assertIndexColumns(
        db = db,
        tableName = "message_meta",
        indexName = PROVIDER_KEYSET_INDEX,
        expectedColumns = listOf("storage_state", "protocol", "normalized_address", "message_meta_id"),
    )
}

private fun assertIndexColumns(
    db: SupportSQLiteDatabase,
    tableName: String,
    indexName: String,
    expectedColumns: List<String>,
) {
    val indexes =
        buildSet {
            db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) add(cursor.getString(nameIdx))
                }
            }
        }
    assertTrue("Expected $indexName in $tableName indexes: $indexes", indexName in indexes)

    val columns =
        buildList {
            db.query("PRAGMA index_info(`$indexName`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) add(cursor.getString(nameIdx))
                }
            }
        }
    assertEquals(expectedColumns, columns)
}

private suspend fun assertV80MigratedRowsPreserved(db: PrivateSmsDatabase) {
    val dao = db.boundedMessageQueryDao()
    val passbook = dao.getPassbookSmsBySenderAddressPage(senderAddress = "HDFCBK", limit = 20)
    assertEquals(listOf("sms:1001", "sms:1002"), passbook.map { it.smsId })

    val provider = dao.getProviderBackedSmsByNormalizedAddressPage(normalizedAddress = "HDFCBK", limit = 20)
    assertEquals(listOf(10L, 11L), provider.map { it.meta.messageMetaId })
    assertEquals(listOf("Card payment 1", "Card payment 2"), provider.map { it.searchableBody })
}

private fun assertAllFourRematerializationPlans(db: SupportSQLiteDatabase) {
    val auditPlan =
        explainPlan(
            db,
            BoundedMessageQueryDao.GET_AUDIT_MESSAGE_IDS_BY_WINNING_RULE_ID_PAGE_SQL
                .replace(":winningRuleId", "?")
                .replace(":afterMessageId", "?")
                .replace(":limit", "?"),
            arrayOf("rule-hdfc", "", 200),
        )
    assertTrue("Expected $AUDIT_KEYSET_INDEX in:\n$auditPlan", auditPlan.contains(AUDIT_KEYSET_INDEX, ignoreCase = true))
    assertFalse("Unexpected temp B-tree in audit plan:\n$auditPlan", auditPlan.contains("USE TEMP B-TREE FOR ORDER BY", ignoreCase = true))

    val passbookPlan =
        explainPlan(
            db,
            BoundedMessageQueryDao.GET_PASSBOOK_SMS_BY_SENDER_ADDRESS_PAGE_SQL
                .replace(":senderAddress", "?")
                .replace(":afterSmsId", "?")
                .replace(":limit", "?"),
            arrayOf("HDFCBK", "", 200),
        )
    assertTrue("Expected $PASSBOOK_KEYSET_INDEX in:\n$passbookPlan", passbookPlan.contains(PASSBOOK_KEYSET_INDEX, ignoreCase = true))
    assertFalse(
        "Unexpected temp B-tree in passbook plan:\n$passbookPlan",
        passbookPlan.contains("USE TEMP B-TREE FOR ORDER BY", ignoreCase = true),
    )

    val providerPlan =
        explainPlan(
            db,
            BoundedMessageQueryDao.GET_PROVIDER_BACKED_SMS_BY_NORMALIZED_ADDRESS_PAGE_SQL
                .replace(":normalizedAddress", "?")
                .replace(":afterMessageMetaId", "?")
                .replace(":limit", "?"),
            arrayOf("HDFCBK", 0L, 200),
        )
    assertTrue("Expected $PROVIDER_KEYSET_INDEX in:\n$providerPlan", providerPlan.contains(PROVIDER_KEYSET_INDEX, ignoreCase = true))
    assertFalse(
        "Unexpected temp B-tree in provider plan:\n$providerPlan",
        providerPlan.contains("USE TEMP B-TREE FOR ORDER BY", ignoreCase = true),
    )

    val ftsPlan =
        explainPlan(
            db,
            BoundedMessageQueryDao.GET_PROVIDER_BACKED_SMS_FTS_EXCLUDING_PASSBOOK_PAGE_SQL
                .replace(":ftsQuery", "?")
                .replace(":afterMessageMetaId", "?")
                .replace(":limit", "?"),
            arrayOf("invoice", 0L, 200),
        )
    assertTrue("Expected message_search_fts virtual table scan in:\n$ftsPlan", ftsPlan.contains("VIRTUAL TABLE INDEX", ignoreCase = true))
    assertFalse("Unexpected temp B-tree in FTS plan:\n$ftsPlan", ftsPlan.contains("USE TEMP B-TREE FOR ORDER BY", ignoreCase = true))
}

private fun explainPlan(
    db: SupportSQLiteDatabase,
    sql: String,
    bindArgs: Array<Any>,
): String =
    buildList {
        db.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                add(if (detailIdx >= 0) cursor.getString(detailIdx) else cursor.getString(cursor.columnCount - 1))
            }
        }
    }.joinToString("\n")

private suspend fun assertAuditPaginationParity(dao: BoundedMessageQueryDao) {
    val paged = mutableListOf<String>()
    var cursor = ""
    while (true) {
        val page = dao.getAuditMessageIdsByWinningRuleIdPage("rule-hdfc", afterMessageId = cursor, limit = 7)
        if (page.isEmpty()) break
        paged += page
        cursor = page.last()
        if (page.size < 7) break
    }
    val legacy = dao.getAuditMessageIdsByWinningRuleIdsPage(listOf("rule-hdfc"), afterMessageId = "", limit = 500)
    assertEquals(legacy, paged)
    assertTrue(paged.size >= 25)
}

private suspend fun assertPassbookPaginationParity(dao: BoundedMessageQueryDao) {
    val paged = mutableListOf<String>()
    var cursor = ""
    while (true) {
        val page = dao.getPassbookSmsBySenderAddressPage("HDFCBK", afterSmsId = cursor, limit = 7)
        if (page.isEmpty()) break
        paged += page.map { it.smsId }
        cursor = page.last().smsId
        if (page.size < 7) break
    }
    val legacy = dao.getPassbookSmsBySenderAddressesPage(listOf("HDFCBK"), afterSmsId = "", limit = 500).map { it.smsId }
    assertEquals(legacy, paged)
    assertTrue(paged.size >= 25)
}

private suspend fun assertProviderBackedPaginationParity(dao: BoundedMessageQueryDao) {
    val paged = mutableListOf<Pair<Long, String?>>()
    var cursor = 0L
    while (true) {
        val page = dao.getProviderBackedSmsByNormalizedAddressPage("HDFCBK", afterMessageMetaId = cursor, limit = 7)
        if (page.isEmpty()) break
        paged += page.map { it.meta.messageMetaId to it.searchableBody }
        cursor = page.last().meta.messageMetaId
        if (page.size < 7) break
    }
    val legacy =
        dao
            .getProviderBackedSmsByNormalizedAddressesPage(listOf("HDFCBK"), afterMessageMetaId = 0L, limit = 500)
            .map { it.meta.messageMetaId to it.searchableBody }
    assertEquals(legacy, paged)
    assertTrue(paged.size >= 25)
}

private suspend fun assertFtsExcludingPassbookPaginationOrder(dao: BoundedMessageQueryDao) {
    val pagedIds = mutableListOf<Long>()
    var cursor = 0L
    while (true) {
        val page = dao.getProviderBackedSmsFtsPageExcludingPassbook("invoice", afterMessageMetaId = cursor, limit = 7)
        if (page.isEmpty()) break
        pagedIds += page.map { it.meta.messageMetaId }
        cursor = page.last().meta.messageMetaId
        if (page.size < 7) break
    }
    assertEquals(pagedIds.sorted(), pagedIds)
    assertTrue("Expected non-passbook FTS matches, got ${pagedIds.size}", pagedIds.size >= 25)
}

private fun seedVersion79Database(
    context: Context,
    dbName: String,
) {
    val pre80Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 79 }
    val v79Config =
        SupportSQLiteOpenHelper.Configuration
            .builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(79) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `app_metadata` (" +
                                "`metadata_key` TEXT NOT NULL, `metadata_value` TEXT NOT NULL, " +
                                "`created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL, " +
                                "PRIMARY KEY(`metadata_key`))",
                        )
                        db.execSQL(
                            "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                                "ON `app_metadata` (`updated_at_epoch_millis`)",
                        )
                        pre80Migrations.forEach { it.migrate(db) }
                        seedV79SampleRows(db)
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            ).build()
    FrameworkSQLiteOpenHelperFactory().create(v79Config).use { helper ->
        helper.writableDatabase
    }
}

private fun seedV79SampleRows(db: SupportSQLiteDatabase) {
    val now = 1_800_000_000_000L
    db.execSQL(
        "INSERT INTO sms_message_meta (smsId, senderAddress, previewBody, timestampEpochMillis, " +
            "simSlot, category, createdAt, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        arrayOf<Any>("sms:1001", "HDFCBK", "Debit 1", now, 1, "FINANCE", now, now),
    )
    db.execSQL(
        "INSERT INTO sms_message_meta (smsId, senderAddress, previewBody, timestampEpochMillis, " +
            "simSlot, category, createdAt, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        arrayOf<Any>("sms:1002", "HDFCBK", "Debit 2", now + 1L, 1, "FINANCE", now, now),
    )
    db.insertProviderSmsWithFts(10L, 101L, "HDFCBK", "Card payment 1", now)
    db.insertProviderSmsWithFts(11L, 102L, "HDFCBK", "Card payment 2", now + 1L)
}

private fun seedRematerializationScaleDataset(db: SupportSQLiteDatabase) {
    val now = 1_800_000_000_000L
    db.beginTransaction()
    try {
        for (i in 1..40) {
            val sender = if (i <= 30) "HDFCBK" else "ICICIB"
            val ruleId = if (i <= 30) "rule-hdfc" else "rule-icici"
            val smsId = "sms:${10_000 + i}"
            db.execSQL(
                "INSERT INTO sms_message_meta (smsId, senderAddress, previewBody, timestampEpochMillis, " +
                    "simSlot, category, createdAt, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any>(smsId, sender, "Passbook invoice $i", now + i, 1, "FINANCE", now, now),
            )
            db.execSQL(
                "INSERT INTO classification_audit_records (messageId, category, customFolderName, " +
                    "labelsCsv, transactionScore, promotionScore, confidence, traiSuffix, traiPriorWeight, " +
                    "winningRuleId, rulePackVersion, normalizedTemplateHash, phishingFlagged, " +
                    "passbookEligible, visibleInAllMessages, evaluatedAtEpochMs) " +
                    "VALUES (?, ?, ?, '', 0.9, 0.0, 0.95, '', 0.0, ?, 'v1', ?, 0, 1, 1, ?)",
                arrayOf<Any>(smsId, "FINANCE", "", ruleId, "hash-$i", now + i),
            )
            val metaId = i.toLong()
            db.insertProviderSmsWithFts(
                metaId = metaId,
                providerId = 20_000L + i,
                normalizedAddress = sender,
                body = "Provider invoice message number $i",
                timestampMillis = now + i,
            )
        }
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
}

private fun SupportSQLiteDatabase.insertProviderSmsWithFts(
    metaId: Long,
    providerId: Long,
    normalizedAddress: String,
    body: String,
    timestampMillis: Long,
) {
    execSQL(
        "INSERT INTO message_meta (" +
            "message_meta_id, thread_id, address, protocol, provider_message_id, storage_state, " +
            "origin_before_trash, timestamp_millis, is_read, display_title, preview_summary, " +
            "attachment_count, mms_photo_count, trashed_at_millis, purge_eligible_at_millis, " +
            "created_at_millis, updated_at_millis, subscription_id, sim_slot, normalized_address, is_outbound" +
            ") VALUES (?, ?, ?, ?, ?, ?, NULL, ?, 1, ?, ?, 0, 0, NULL, NULL, ?, ?, 1, 1, ?, 0)",
        arrayOf<Any>(
            metaId,
            100L + metaId,
            normalizedAddress,
            MessageProtocol.SMS.name,
            providerId,
            MessageStorageState.PROVIDER_BACKED.name,
            timestampMillis,
            normalizedAddress,
            body,
            timestampMillis,
            timestampMillis,
            normalizedAddress,
        ),
    )
    execSQL(
        "INSERT INTO message_search_fts (rowid, sender_address, display_title, searchable_body) VALUES (?, ?, ?, ?)",
        arrayOf<Any>(metaId, normalizedAddress, normalizedAddress, body),
    )
}
