package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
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
@Suppress("LongMethod")
class WaveN992PassbookReceiptIndexMigration65To66Test {
    private val dbName = "wave_n992_migration_65_66_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_65_66 replaces receipt sort indices, preserves rows, is idempotent, and eliminates temp B-tree sorts`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion65Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val receiptDao = migratedDb.passbookReceiptAttachmentDao()

                // Verify all v65 receipt rows survived the 65 -> 66 upgrade in deterministic sort order
                val allRows = receiptDao.getAllSnapshot()
                assertEquals(
                    listOf("rcpt-v65-a", "rcpt-v65-b", "rcpt-v65-c"),
                    allRows.map { it.attachmentId },
                )
                assertEquals(
                    listOf("rcpt-v65-a", "rcpt-v65-b", "rcpt-v65-c"),
                    receiptDao.observeAll().first().map { it.attachmentId },
                )
                assertEquals(
                    listOf("rcpt-v65-a", "rcpt-v65-b"),
                    receiptDao.getByTransactionIdSnapshot("txn-v65-1").map { it.attachmentId },
                )
                assertEquals(
                    listOf("rcpt-v65-a", "rcpt-v65-b"),
                    receiptDao.observeByTransactionId("txn-v65-1").first().map { it.attachmentId },
                )

                // Verify old 2-column index was dropped and new composite indices exist
                val indices = readIndexNames(migratedDb, "passbook_receipt_attachments")
                assertFalse(
                    "index_passbook_receipt_attachments_transaction_id_created_at_epoch_millis" in indices,
                )
                assertTrue(
                    "index_passbook_receipt_attachments_transaction_id_created_at_epoch_millis_attachment_id" in indices,
                )
                assertTrue(
                    "index_passbook_receipt_attachments_created_at_epoch_millis_attachment_id" in indices,
                )
                assertTrue("index_passbook_receipt_attachments_sha256_hex" in indices)

                // Re-running MIGRATION_65_66 must be idempotent and preserve all rows
                DatabaseMigrations.MIGRATION_65_66.migrate(migratedDb.openHelper.writableDatabase)
                assertEquals(3, receiptDao.getAllSnapshot().size)

                // Verify EXPLAIN QUERY PLAN avoids USE TEMP B-TREE for all four Passbook receipt sort queries
                val readableDb = migratedDb.openHelper.readableDatabase

                val observeAllPlan =
                    explainQueryPlan(
                        readableDb,
                        """
                        SELECT * FROM passbook_receipt_attachments
                        ORDER BY created_at_epoch_millis ASC, attachment_id ASC
                        """.trimIndent(),
                    )
                assertTrue(
                    "Expected observeAll/getAllSnapshot to use created_at_epoch_millis+attachment_id index, got: $observeAllPlan",
                    observeAllPlan.contains(
                        "index_passbook_receipt_attachments_created_at_epoch_millis_attachment_id",
                        ignoreCase = true,
                    ),
                )
                assertFalse(
                    "Expected no USE TEMP B-TREE for observeAll/getAllSnapshot, got: $observeAllPlan",
                    observeAllPlan.contains("USE TEMP B-TREE", ignoreCase = true),
                )

                val byTransactionPlan =
                    explainQueryPlan(
                        readableDb,
                        """
                        SELECT * FROM passbook_receipt_attachments
                        WHERE transaction_id = ?
                        ORDER BY created_at_epoch_millis ASC, attachment_id ASC
                        """.trimIndent(),
                        arrayOf("txn-v65-1"),
                    )
                assertTrue(
                    "Expected observeByTransactionId/getByTransactionIdSnapshot to use composite txn index, got: $byTransactionPlan",
                    byTransactionPlan.contains(
                        "index_passbook_receipt_attachments_transaction_id_created_at_epoch_millis_attachment_id",
                        ignoreCase = true,
                    ),
                )
                assertFalse(
                    "Expected no USE TEMP B-TREE for observeByTransactionId/getByTransactionIdSnapshot, got: $byTransactionPlan",
                    byTransactionPlan.contains("USE TEMP B-TREE", ignoreCase = true),
                )
            } finally {
                migratedDb.close()
            }
        }

    private fun readIndexNames(
        db: PrivateSmsDatabase,
        tableName: String,
    ): Set<String> {
        val indexNames = mutableSetOf<String>()
        db.openHelper.readableDatabase
            .query("PRAGMA index_list(`$tableName`)")
            .use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) indexNames += cursor.getString(nameIdx)
                }
            }
        return indexNames
    }

    private fun explainQueryPlan(
        db: SupportSQLiteDatabase,
        sql: String,
        bindArgs: Array<Any> = emptyArray(),
    ): String {
        val details = mutableListOf<String>()
        db.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                val text =
                    if (detailIdx >= 0) {
                        cursor.getString(detailIdx)
                    } else {
                        cursor.getString(cursor.columnCount - 1)
                    }
                details += text
            }
        }
        return details.joinToString("\n")
    }

    private fun seedVersion65Database(context: Context) {
        val pre66Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 65 }
        val v65Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(65) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `app_metadata` (
                                    `metadata_key` TEXT NOT NULL,
                                    `metadata_value` TEXT NOT NULL,
                                    `created_at_epoch_millis` INTEGER NOT NULL,
                                    `updated_at_epoch_millis` INTEGER NOT NULL,
                                    PRIMARY KEY(`metadata_key`)
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                                    "ON `app_metadata` (`updated_at_epoch_millis`)",
                            )
                            pre66Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `passbook_receipt_attachments` (
                                    `attachment_id`, `transaction_id`, `display_name`, `mime_type`,
                                    `relative_file_path`, `plaintext_byte_size`, `encrypted_byte_size`,
                                    `sha256_hex`, `image_width`, `image_height`, `page_count`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES
                                    (
                                        'rcpt-v65-b', 'txn-v65-1', 'b.pdf', 'application/pdf',
                                        'passbook_receipts/rcpt-v65-b.enc', 1024, 1056,
                                        '${"b".repeat(64)}', NULL, NULL, 1,
                                        1799000000000, 1799000000000
                                    ),
                                    (
                                        'rcpt-v65-a', 'txn-v65-1', 'a.pdf', 'application/pdf',
                                        'passbook_receipts/rcpt-v65-a.enc', 2048, 2080,
                                        '${"a".repeat(64)}', NULL, NULL, 2,
                                        1799000000000, 1799000000000
                                    ),
                                    (
                                        'rcpt-v65-c', 'txn-v65-2', 'c.png', 'image/png',
                                        'passbook_receipts/rcpt-v65-c.enc', 4096, 4128,
                                        '${"c".repeat(64)}', 800, 600, NULL,
                                        1799000010000, 1799000010000
                                    )
                                """.trimIndent(),
                            )
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v65Config).use { helper ->
            helper.writableDatabase
        }
    }
}
