package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class InboxThreadSummaryFailedCountMigration54To55Test {
    private val dbName = "migration_54_55_failed_message_count_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_54_55 adds failed_message_count with 0 default, preserves v54 rows, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion54Database(context)

            val migratedDb = openMigratedDatabase(context)
            try {
                val dao = migratedDb.inboxThreadSummaryDao()
                val existing = dao.getAll().firstOrNull { it.threadKey == "thread:54" }
                assertNotNull(existing)
                assertEquals(54L, existing?.threadId)
                assertEquals("Preserved v54 snippet", existing?.snippet)
                assertEquals(0, existing?.failedMessageCount)

                // Re-running MIGRATION_54_55 must be idempotent.
                DatabaseMigrations.MIGRATION_54_55.migrate(migratedDb.openHelper.writableDatabase)

                dao.upsertAll(
                    listOf(
                        InboxThreadSummaryEntity(
                            threadKey = "thread:55",
                            threadId = 55L,
                            latestMessageRowId = 900L,
                            latestMessageIsMms = false,
                            senderAddress = "+919876543210",
                            snippet = "Failed outbound message",
                            timestampEpochMs = 1_796_300_000_000L,
                            latestMessageIsRead = true,
                            subId = 1,
                            mmsDownloadState = "NOT_APPLICABLE",
                            unreadCount = 0,
                            isOtp = false,
                            hasAutoPayNotice = false,
                            category = SmsCategory.PERSONAL.name,
                            updatedAtEpochMs = 1_796_300_001_000L,
                            latestMessageIsOutbound = true,
                            hasOutboundMessage = true,
                            failedMessageCount = 2,
                        ),
                    ),
                )
            } finally {
                migratedDb.close()
            }

            val reopenedDb = openMigratedDatabase(context)
            try {
                val all = reopenedDb.inboxThreadSummaryDao().getAll().associateBy { it.threadKey }
                assertEquals(0, all["thread:54"]?.failedMessageCount)
                assertEquals(2, all["thread:55"]?.failedMessageCount)
            } finally {
                reopenedDb.close()
            }
        }

    private fun openMigratedDatabase(context: Context): PrivateSmsDatabase =
        Room
            .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.allMigrations)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()

    private fun seedVersion54Database(context: Context) {
        val pre55Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 54 }
        val v54Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(54) {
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
                            pre55Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `inbox_thread_summaries` (
                                    `thread_key`, `thread_id`, `latest_message_row_id`,
                                    `latest_message_is_mms`, `sender_address`, `snippet`,
                                    `timestamp_epoch_ms`, `latest_message_is_read`, `sub_id`,
                                    `mms_download_state`, `unread_count`, `is_otp`,
                                    `has_autopay_notice`, `category`, `updated_at_epoch_ms`,
                                    `custom_folder_name`, `latest_message_is_outbound`,
                                    `has_outbound_message`
                                ) VALUES (
                                    'thread:54', 54, 540,
                                    0, '+919800000054', 'Preserved v54 snippet',
                                    1796200000000, 1, 1,
                                    'NOT_APPLICABLE', 0, 0,
                                    0, 'PERSONAL', 1796200001000,
                                    NULL, 1, 1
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
        FrameworkSQLiteOpenHelperFactory().create(v54Config).use { helper ->
            helper.writableDatabase
        }
    }
}
