package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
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
class TimedMuteMigrationTest {
    private val dbName = "timed_mute_migration_29_30_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_29_30 preserves indefinite mutes and migrates legacy chat_snooze entries`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            val snoozeUntilThread = 1_900_000_000_000L
            val snoozeUntilSender = 1_900_005_000_000L
            seedVersion29Database(
                context = context,
                snoozeUntilThread = snoozeUntilThread,
                snoozeUntilSender = snoozeUntilSender,
            )

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val prefDao = migratedDb.conversationNotificationPreferenceDao()
                val metadataDao = migratedDb.appMetadataDao()

                // 1. Existing indefinite mute without chat_snooze metadata is preserved.
                val indefinite = prefDao.getByThreadKey("thread:10")
                assertNotNull(indefinite)
                assertTrue(indefinite!!.isMuted)
                assertNull(indefinite.mutedUntilEpochMillis)
                assertTrue(indefinite.isEffectivelyMutedAt(snoozeUntilThread + 10_000L))
                assertEquals(ConversationAlertLevel.MUTED, indefinite.resolvedAlertLevelAt(snoozeUntilThread + 10_000L))

                // 2. Legacy chat_snooze:thread_42 migrated into thread:42 preserving custom channel settings.
                val migratedThread = prefDao.getByThreadKey("thread:42")
                assertNotNull(migratedThread)
                assertTrue(migratedThread!!.isMuted)
                assertEquals(snoozeUntilThread, migratedThread.mutedUntilEpochMillis)
                assertTrue(migratedThread.bypassDnd)
                assertTrue(migratedThread.isEffectivelyMutedAt(snoozeUntilThread - 1_000L))
                assertFalse(migratedThread.isEffectivelyMutedAt(snoozeUntilThread + 1_000L))
                assertTrue(migratedThread.isTimedMuteExpired(snoozeUntilThread))

                // 3. Legacy chat_snooze:+15551234567 migrated into new sender:+15551234567 row.
                val migratedSender = prefDao.getByThreadKey("sender:+15551234567")
                assertNotNull(migratedSender)
                assertTrue(migratedSender!!.isMuted)
                assertEquals(snoozeUntilSender, migratedSender.mutedUntilEpochMillis)

                // 4. Legacy chat_snooze:* keys removed from app_metadata while unrelated keys stay intact.
                assertNull(metadataDao.getByKey("chat_snooze:thread_42"))
                assertNull(metadataDao.getByKey("chat_snooze:+15551234567"))
                assertEquals("kept", metadataDao.getByKey("unrelated_key")?.metadataValue)

                // 5. Expired timed mutes query uses index and returns only expired rows.
                val expired = prefDao.getExpiredTimedMutes(snoozeUntilThread + 1L)
                assertEquals(listOf("thread:42"), expired.map { it.threadKey })

                // 6. Verify index exists and migration is idempotent.
                val writableDb = migratedDb.openHelper.writableDatabase
                val indexNames = queryAllIndexNames(writableDb)
                assertTrue(
                    indexNames.contains("index_conversation_notification_preferences_muted_until_epoch_millis"),
                )
                DatabaseMigrations.MIGRATION_29_30.migrate(writableDb)
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion29Database(
        context: Context,
        snoozeUntilThread: Long,
        snoozeUntilSender: Long,
    ) {
        val pre30Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 29 }
        val v29Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(29) {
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
                            pre30Migrations.forEach { it.migrate(db) }

                            // Existing indefinite mute (no chat_snooze metadata)
                            db.execSQL(
                                """
                                INSERT INTO `conversation_notification_preferences` (
                                    `thread_key`, `alert_level`, `is_muted`, `sound_uri`, `vibration_enabled`,
                                    `bypass_dnd`, `custom_channel_id`, `updated_at_epoch_millis`
                                ) VALUES ('thread:10', 'MUTED', 1, NULL, NULL, 0, NULL, 1700000000000)
                                """.trimIndent(),
                            )
                            // Existing row for thread:42 that also has legacy chat_snooze:thread_42
                            db.execSQL(
                                """
                                INSERT INTO `conversation_notification_preferences` (
                                    `thread_key`, `alert_level`, `is_muted`, `sound_uri`, `vibration_enabled`,
                                    `bypass_dnd`, `custom_channel_id`, `updated_at_epoch_millis`
                                ) VALUES ('thread:42', 'MUTED', 1, NULL, 1, 1, 'thread_custom_42', 1700000000000)
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `app_metadata` (
                                    `metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES
                                    ('chat_snooze:thread_42', '$snoozeUntilThread', 1700000000000, 1700000001000),
                                    ('chat_snooze:+15551234567', '$snoozeUntilSender', 1700000000000, 1700000002000),
                                    ('unrelated_key', 'kept', 1700000000000, 1700000003000)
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
        FrameworkSQLiteOpenHelperFactory().create(v29Config).use { helper ->
            helper.writableDatabase.version
        }
    }

    private fun queryAllIndexNames(db: SupportSQLiteDatabase): Set<String> {
        val names = mutableSetOf<String>()
        db.query("SELECT name FROM sqlite_master WHERE type = 'index'").use { cursor ->
            while (cursor.moveToNext()) {
                names += cursor.getString(0)
            }
        }
        return names
    }
}
