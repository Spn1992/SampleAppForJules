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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class WaveN904PassbookReceiptMigration63To64Test {
    private val dbName = "wave_n904_migration_63_64_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_63_64 creates passbook_receipt_attachments, preserves Passbook tables, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion63Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Verify existing Passbook tables survived the 63 -> 64 upgrade intact
                val existingIous = migratedDb.passbookIouDao().getAllEntriesSnapshot()
                assertEquals(1, existingIous.size)
                assertEquals("iou-v63-existing", existingIous.single().iouId)
                assertEquals("split-v63", existingIous.single().splitGroupId)

                val existingAccounts = migratedDb.passbookNetWorthDao().getAllManualAccountsSnapshot()
                assertEquals(1, existingAccounts.size)
                assertEquals("acct-v63-1", existingAccounts.single().accountId)

                // Verify new passbook_receipt_attachments DAO works for both SMS and manual transactions
                val receiptDao = migratedDb.passbookReceiptAttachmentDao()
                assertTrue(receiptDao.getAllSnapshot().isEmpty())

                val photoReceipt =
                    PassbookReceiptAttachmentEntity(
                        attachmentId = "rcpt-photo-1",
                        transactionId = "SMS-6301",
                        displayName = "coffee_receipt.jpg",
                        mimeType = "image/jpeg",
                        relativeFilePath = "passbook_receipts/rcpt-photo-1.enc",
                        plaintextByteSize = 42_000L,
                        encryptedByteSize = 42_030L,
                        sha256Hex = "a".repeat(64),
                        imageWidth = 1080,
                        imageHeight = 1920,
                        pageCount = null,
                        createdAtEpochMillis = 1_798_000_000_000L,
                        updatedAtEpochMillis = 1_798_000_000_000L,
                    )
                val pdfReceipt =
                    PassbookReceiptAttachmentEntity(
                        attachmentId = "rcpt-pdf-1",
                        transactionId = "manual_cash_101",
                        displayName = "warranty_invoice.pdf",
                        mimeType = "application/pdf",
                        relativeFilePath = "passbook_receipts/rcpt-pdf-1.enc",
                        plaintextByteSize = 128_500L,
                        encryptedByteSize = 128_530L,
                        sha256Hex = "b".repeat(64),
                        imageWidth = null,
                        imageHeight = null,
                        pageCount = 2,
                        createdAtEpochMillis = 1_798_000_010_000L,
                        updatedAtEpochMillis = 1_798_000_010_000L,
                    )
                receiptDao.upsertAll(listOf(photoReceipt, pdfReceipt))

                assertEquals(2, receiptDao.getAllSnapshot().size)
                assertEquals(1, receiptDao.countByTransactionId("SMS-6301"))
                assertEquals(42_000L, receiptDao.totalPlaintextBytesByTransactionId("SMS-6301"))
                assertEquals(listOf(pdfReceipt), receiptDao.observeByTransactionId("manual_cash_101").first())

                // Verify expected indices exist after upgrading through allMigrations (v63 -> v66)
                val indices = readIndexNames(migratedDb, "passbook_receipt_attachments")
                assertTrue(
                    "index_passbook_receipt_attachments_transaction_id_created_at_epoch_millis_attachment_id" in indices,
                )
                assertTrue(
                    "index_passbook_receipt_attachments_created_at_epoch_millis_attachment_id" in indices,
                )
                assertTrue("index_passbook_receipt_attachments_sha256_hex" in indices)

                // Re-running MIGRATION_63_64 must be idempotent and preserve all rows
                DatabaseMigrations.MIGRATION_63_64.migrate(migratedDb.openHelper.writableDatabase)
                assertEquals(2, receiptDao.getAllSnapshot().size)
                assertEquals(1, migratedDb.passbookIouDao().getAllEntriesSnapshot().size)

                // Deleting a single attachment removes only that row
                assertEquals(1, receiptDao.deleteById("rcpt-photo-1"))
                assertNull(receiptDao.getById("rcpt-photo-1"))
                assertEquals(1, receiptDao.getAllSnapshot().size)

                // Full app data erasure (clearAllTables) wipes passbook_receipt_attachments cleanly
                migratedDb.clearAllTables()
                assertTrue(receiptDao.getAllSnapshot().isEmpty())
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

    private fun seedVersion63Database(context: Context) {
        val pre64Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 63 }
        val v63Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(63) {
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
                            pre64Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `passbook_iou_entries` (
                                    `iou_id`, `counterparty_name`, `normalized_counterparty_key`,
                                    `direction`, `principal_amount_paise`, `currency_code`,
                                    `source_transaction_id`, `due_date_epoch_millis`, `note`,
                                    `settlement_status`, `created_at_epoch_millis`, `updated_at_epoch_millis`,
                                    `split_group_id`, `split_mode`
                                ) VALUES (
                                    'iou-v63-existing', 'Meera Nair', 'meera nair',
                                    'LENT', 75000, 'INR',
                                    'SMS-6301', NULL, 'Existing v63 IOU',
                                    'OPEN', 1797500000000, 1797500000000,
                                    'split-v63', 'EQUAL'
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `passbook_manual_accounts` (
                                    `account_id`, `name`, `side`, `category`,
                                    `current_balance_paise`, `currency_code`, `note`, `is_hidden`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'acct-v63-1', 'Emergency FD', 'ASSET', 'FIXED_DEPOSIT',
                                    5000000, 'INR', NULL, 0,
                                    1797500000000, 1797500000000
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
        FrameworkSQLiteOpenHelperFactory().create(v63Config).use { helper ->
            helper.writableDatabase
        }
    }
}
