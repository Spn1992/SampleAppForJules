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
class VibrationPatternMigration55To56Test {
    private val dbName = "migration_55_56_vibration_pattern_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `ConversationVibrationPattern parses storage values case-insensitively and defaults safely`() {
        assertEquals(ConversationVibrationPattern.DEFAULT, ConversationVibrationPattern.fromStorageValue(null))
        assertEquals(ConversationVibrationPattern.DEFAULT, ConversationVibrationPattern.fromStorageValue(""))
        assertEquals(ConversationVibrationPattern.DEFAULT, ConversationVibrationPattern.fromStorageValue("unknown"))
        assertEquals(ConversationVibrationPattern.DEFAULT, ConversationVibrationPattern.fromStorageValue("default"))
        assertEquals(ConversationVibrationPattern.SHORT, ConversationVibrationPattern.fromStorageValue(" short "))
        assertEquals(ConversationVibrationPattern.LONG, ConversationVibrationPattern.fromStorageValue("LONG"))
        assertEquals(ConversationVibrationPattern.OFF, ConversationVibrationPattern.fromStorageValue("Off"))
    }

    @Test
    fun `hasCustomChannelOverrides returns true for non-default vibrationPattern unless muted`() {
        val defaultPref = ConversationNotificationPreferenceEntity(threadKey = "thread:1")
        assertFalse(defaultPref.hasCustomChannelOverrides())

        val explicitDefaultPref =
            ConversationNotificationPreferenceEntity(
                threadKey = "thread:1",
                vibrationPattern = ConversationVibrationPattern.DEFAULT.name,
            )
        assertFalse(explicitDefaultPref.hasCustomChannelOverrides())

        val shortPref =
            ConversationNotificationPreferenceEntity(
                threadKey = "thread:1",
                vibrationPattern = ConversationVibrationPattern.SHORT.name,
            )
        assertTrue(shortPref.hasCustomChannelOverrides())

        val offPref =
            ConversationNotificationPreferenceEntity(
                threadKey = "thread:1",
                vibrationPattern = ConversationVibrationPattern.OFF.name,
            )
        assertTrue(offPref.hasCustomChannelOverrides())

        val mutedWithShortPref =
            ConversationNotificationPreferenceEntity(
                threadKey = "thread:1",
                isMuted = true,
                vibrationPattern = ConversationVibrationPattern.SHORT.name,
            )
        assertFalse(mutedWithShortPref.hasCustomChannelOverrides())

        val staleChannelOnlyPref =
            ConversationNotificationPreferenceEntity(
                threadKey = "thread:1",
                alertLevel = ConversationAlertLevel.DEFAULT.name,
                customChannelId = "thread_custom_0123456789abcdef_silent",
            )
        assertFalse(staleChannelOnlyPref.hasCustomChannelOverrides())
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_55_56 adds nullable vibration_pattern, preserves v55 rows, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion55Database(context)

            val migratedDb = openMigratedDatabase(context)
            try {
                val dao = migratedDb.conversationNotificationPreferenceDao()
                val existing = dao.getByThreadKey("thread:55")
                assertNotNull(existing)
                assertEquals(ConversationAlertLevel.DEFAULT.name, existing?.alertLevel)
                assertFalse(existing?.isMuted == true)
                assertNull(existing?.vibrationPattern)
                assertEquals(ConversationVibrationPattern.DEFAULT, existing?.resolvedVibrationPattern())
                assertFalse(existing?.hasCustomChannelOverrides() == true)

                // Re-running MIGRATION_55_56 must be idempotent.
                DatabaseMigrations.MIGRATION_55_56.migrate(migratedDb.openHelper.writableDatabase)

                dao.upsert(
                    ConversationNotificationPreferenceEntity(
                        threadKey = "thread:56",
                        alertLevel = ConversationAlertLevel.DEFAULT.name,
                        isMuted = false,
                        vibrationPattern = ConversationVibrationPattern.LONG.name,
                        updatedAtEpochMillis = 1_796_400_000_000L,
                    ),
                )
            } finally {
                migratedDb.close()
            }

            val reopenedDb = openMigratedDatabase(context)
            try {
                val dao = reopenedDb.conversationNotificationPreferenceDao()
                val v55Row = dao.getByThreadKey("thread:55")
                val v56Row = dao.getByThreadKey("thread:56")
                assertNull(v55Row?.vibrationPattern)
                assertEquals(ConversationVibrationPattern.DEFAULT, v55Row?.resolvedVibrationPattern())
                assertEquals(ConversationVibrationPattern.LONG.name, v56Row?.vibrationPattern)
                assertEquals(ConversationVibrationPattern.LONG, v56Row?.resolvedVibrationPattern())
                assertTrue(v56Row?.hasCustomChannelOverrides() == true)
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

    private fun seedVersion55Database(context: Context) {
        val pre56Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 55 }
        val v55Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(55) {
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
                            pre56Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `conversation_notification_preferences` (
                                    `thread_key`, `alert_level`, `is_muted`, `sound_uri`,
                                    `vibration_enabled`, `bypass_dnd`, `custom_channel_id`,
                                    `updated_at_epoch_millis`, `muted_until_epoch_millis`
                                ) VALUES (
                                    'thread:55', 'DEFAULT', 0, NULL,
                                    NULL, 0, NULL,
                                    1796300000000, NULL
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
        FrameworkSQLiteOpenHelperFactory().create(v55Config).use { helper ->
            helper.writableDatabase
        }
    }
}
