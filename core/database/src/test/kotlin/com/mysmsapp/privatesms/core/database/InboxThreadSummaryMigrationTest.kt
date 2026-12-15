package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class InboxThreadSummaryMigrationTest {
    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_7_8 creates inbox_thread_summaries without losing existing v7 rows and persists summaries across reopen`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v7DbName = "migration_v7_to_v8_test.db"
            context.deleteDatabase(v7DbName)
            val dbFile = context.getDatabasePath(v7DbName)
            dbFile.parentFile?.mkdirs()

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v7DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(7) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                    DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `app_metadata` (
                                            `metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`
                                        ) VALUES (
                                            'preserved_v7_key', 'preserved_v7_value', 1765000000000, 1765000000000
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        INSERT INTO `thread_triage_state` (
                                            `thread_key`, `is_pinned`, `pinned_at_millis`, `is_starred`, `is_archived`, `updated_at_millis`
                                        ) VALUES (
                                            'thread:42', 1, 1765100000000, 0, 0, 1765100000000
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
                        ).build(),
                )
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v7DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                assertEquals("preserved_v7_value", migratedDb.appMetadataDao().getByKey("preserved_v7_key")?.metadataValue)
                assertTrue(migratedDb.threadTriageStateDao().getByThreadKey("thread:42")?.isPinned == true)

                val summaryDao = migratedDb.inboxThreadSummaryDao()
                assertEquals(0, summaryDao.countAll())
                summaryDao.upsertInChunks(
                    listOf(
                        InboxThreadSummaryEntity(
                            threadKey = "thread:42",
                            threadId = 42L,
                            latestMessageRowId = 101L,
                            latestMessageIsMms = false,
                            senderAddress = "AX-HDFCBK-S",
                            snippet = "INR 500 debited",
                            timestampEpochMs = 1_765_200_000_000L,
                            latestMessageIsRead = false,
                            subId = 1,
                            mmsDownloadState = "NOT_APPLICABLE",
                            unreadCount = 2,
                            isOtp = false,
                            hasAutoPayNotice = false,
                            category = SmsCategory.TRANSACTIONS.name,
                            updatedAtEpochMs = 1_765_200_001_000L,
                        ),
                    ),
                )
                assertEquals(1, summaryDao.countAll())
                summaryDao.updateUnreadCount("thread:42", 0, 1_765_200_002_000L)
            } finally {
                migratedDb.close()
            }

            val reopenedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v7DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val persisted = reopenedDb.inboxThreadSummaryDao().getAll()
                assertEquals(1, persisted.size)
                assertEquals("thread:42", persisted.single().threadKey)
                assertEquals(0, persisted.single().unreadCount)
                assertTrue(persisted.single().latestMessageIsRead)
                assertEquals(SmsCategory.TRANSACTIONS.name, persisted.single().category)

                reopenedDb.inboxThreadSummaryDao().replaceAll(emptyList())
                assertEquals(0, reopenedDb.inboxThreadSummaryDao().countAll())
            } finally {
                reopenedDb.close()
                context.deleteDatabase(v7DbName)
            }
        }
}
