package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ThreadAutoDeleteWindow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ThreadAutoDeleteMigrationTest {
    private val dbName = "thread_auto_delete_migration_41_42_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun migration41To42_createsThreadAutoDeleteTablePreservesExistingDataAndSupportsCrud() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion41Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Verify pre-existing v41 data is preserved intact
                val existingMeta = migratedDb.appMetadataDao().getByKey("v41_sentinel_key")?.metadataValue
                assertEquals("v41_sentinel_value", existingMeta)
                val existingPref =
                    migratedDb.conversationNotificationPreferenceDao().getByThreadKey("thread:41")
                assertNotNull(existingPref)
                assertEquals(true, existingPref?.isMuted)

                // Verify idempotency: running MIGRATION_41_42 again must not fail
                DatabaseMigrations.MIGRATION_41_42.migrate(migratedDb.openHelper.writableDatabase)

                val dao = migratedDb.threadAutoDeleteDao()
                assertEquals(0, dao.countActive())

                dao.upsert(
                    ThreadAutoDeleteEntity(
                        threadKey = "thread:41",
                        retentionDays = 7,
                        updatedAtEpochMillis = 1_765_500_000_000L,
                    ),
                )
                dao.upsert(
                    ThreadAutoDeleteEntity(
                        threadKey = "sender:+919876543210",
                        retentionDays = 30,
                        updatedAtEpochMillis = 1_765_500_010_000L,
                    ),
                )

                assertEquals(2, dao.countActive())
                assertEquals(ThreadAutoDeleteWindow.DAYS_7, dao.getByThreadKey("thread:41")?.toWindow())
                assertEquals(ThreadAutoDeleteWindow.DAYS_30, dao.getByThreadKey("sender:+919876543210")?.toWindow())

                // Turning Off removes the row
                dao.deleteByThreadKey("thread:41")
                assertNull(dao.getByThreadKey("thread:41"))
                assertEquals(1, dao.countActive())

                // Full clear removes all rows
                migratedDb.clearAllTables()
                assertEquals(0, dao.countActive())
                assertEquals(emptyList<ThreadAutoDeleteEntity>(), dao.getAll())
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion41Database(context: Context) {
        val pre42Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 41 }
        val v41Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(41) {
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
                            pre42Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `app_metadata` (
                                    `metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'v41_sentinel_key', 'v41_sentinel_value', 1765000000000, 1765000000000
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `conversation_notification_preferences` (
                                    `thread_key`, `alert_level`, `is_muted`, `bypass_dnd`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'thread:41', 'MUTED', 1, 0, 1765000000000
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
        FrameworkSQLiteOpenHelperFactory().create(v41Config).writableDatabase.close()
    }
}
