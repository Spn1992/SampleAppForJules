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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN641Trai1909ReportMigration50To51Test {
    private val dbName = "wave_n641_migration_50_51_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_50_51 creates trai_1909_reports, preserves existing tables, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion50Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Existing v50 tables and data are preserved
                val folders = migratedDb.customFolderDao().getAllFolders()
                assertEquals(listOf("Bills"), folders.map { it.displayName })
                val blockRules = migratedDb.blockRuleDao().observeAllRules().first()
                assertEquals(listOf("rule-spam-1"), blockRules.map { it.ruleId })

                // New trai_1909_reports table is usable immediately
                val reportDao = migratedDb.trai1909ReportDao()
                val seededReport =
                    Trai1909ReportEntity(
                        reportId = "rep-1",
                        senderAddress = "VM-SPAMCO-P",
                        normalizedSender = "VM-SPAMCO-P",
                        complaintExcerpt = "Instant personal loan approved",
                        dispatchedPayload = "Instant personal loan approved, VM-SPAMCO-P",
                        status = Trai1909ReportStatus.QUEUED.name,
                        createdAtEpochMillis = 1_796_300_000_000L,
                        updatedAtEpochMillis = 1_796_300_000_000L,
                    )
                reportDao.upsert(seededReport)
                assertEquals(listOf("rep-1"), reportDao.getAll().map { it.reportId })

                // Re-running MIGRATION_50_51 must be idempotent and preserve report rows
                DatabaseMigrations.MIGRATION_50_51.migrate(migratedDb.openHelper.writableDatabase)
                assertEquals(listOf("rep-1"), reportDao.getAll().map { it.reportId })

                // Verify all expected indexes exist
                val indexNames = mutableSetOf<String>()
                migratedDb.openHelper.readableDatabase
                    .query("PRAGMA index_list(`trai_1909_reports`)")
                    .use { cursor ->
                        val nameIdx = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (nameIdx >= 0) indexNames += cursor.getString(nameIdx)
                        }
                    }
                assertTrue("index_trai_1909_reports_created_at_epoch_millis" in indexNames)
                assertTrue("index_trai_1909_reports_normalized_sender_created_at_epoch_millis" in indexNames)
                assertTrue("index_trai_1909_reports_status_created_at_epoch_millis" in indexNames)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `Trai1909ReportDao supports reverse-chronological observeAll, markAcknowledged, and deleteById`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.trai1909ReportDao()
                val older =
                    Trai1909ReportEntity(
                        reportId = "rep-older",
                        senderAddress = "+919876543210",
                        normalizedSender = "+919876543210",
                        complaintExcerpt = "Win cashback now",
                        dispatchedPayload = "Win cashback now, +919876543210",
                        status = Trai1909ReportStatus.QUEUED.name,
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                    )
                val newer =
                    Trai1909ReportEntity(
                        reportId = "rep-newer",
                        senderAddress = "AD-PROMO-P",
                        normalizedSender = "AD-PROMO-P",
                        complaintExcerpt = "Credit card offer",
                        dispatchedPayload = "Credit card offer, AD-PROMO-P",
                        status = Trai1909ReportStatus.FAILED.name,
                        failureReason = "Radio off",
                        createdAtEpochMillis = 2_000L,
                        updatedAtEpochMillis = 2_000L,
                    )
                dao.upsertAll(listOf(older, newer))

                val observed = dao.observeAll().first()
                assertEquals(listOf("rep-newer", "rep-older"), observed.map { it.reportId })

                // markAcknowledged only updates QUEUED rows
                assertEquals(0, dao.markAcknowledged("rep-newer", "REF-IGNORED", 3_000L))
                assertEquals(1, dao.markAcknowledged("rep-older", "REF-123456", 3_000L))

                val acked = dao.getById("rep-older")
                assertNotNull(acked)
                assertEquals(Trai1909ReportStatus.ACKNOWLEDGED.name, acked?.status)
                assertEquals("REF-123456", acked?.carrierReferenceId)
                assertEquals(3_000L, acked?.acknowledgedAtEpochMillis)

                // deleteById removes only the targeted row
                assertEquals(1, dao.deleteById("rep-older"))
                assertNull(dao.getById("rep-older"))
                assertEquals(listOf("rep-newer"), dao.getAll().map { it.reportId })
            } finally {
                db.close()
            }
        }

    private fun seedVersion50Database(context: Context) {
        val pre51Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 50 }
        val v50Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(50) {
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
                            pre51Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `custom_folders` (
                                    `folder_id`, `display_name`, `normalized_name`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`, `sort_order`
                                ) VALUES (
                                    'f-bills', 'Bills', 'bills', 1796000000000, 1796000000000, 0
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `block_rules` (
                                    `rule_id`, `rule_type`, `pattern`, `normalized_pattern`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`, `is_enabled`
                                ) VALUES (
                                    'rule-spam-1', 'HEADER', 'VM-SPAMCO-P', 'VM-SPAMCO-P',
                                    1796000000000, 1796000000000, 1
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
        FrameworkSQLiteOpenHelperFactory().create(v50Config).use { helper ->
            helper.writableDatabase
        }
    }
}
