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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PinnedMessageMigration37To38Test {
    private val migrationDbName = "pinned_message_migration_37_38_test.db"
    private lateinit var inMemoryDb: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        inMemoryDb = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        inMemoryDb.close()
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(migrationDbName)
    }

    @Test
    fun `MIGRATION_37_38 creates pinned_messages table with indexes, preserves existing rows, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(migrationDbName)

            val now = 1_820_000_000_000L
            seedVersion37Database(context, now)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, migrationDbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Verify idempotency: running MIGRATION_37_38 twice succeeds cleanly.
                val sqliteDb = migratedDb.openHelper.writableDatabase
                DatabaseMigrations.MIGRATION_37_38.migrate(sqliteDb)

                // Existing starred messages survive the migration intact.
                assertTrue(migratedDb.starredMessageDao().isStarred("sms:900"))

                // Verify indexes on pinned_messages.
                val indexes = readIndexNames(sqliteDb, "pinned_messages")
                assertTrue(
                    "Expected $PINNED_MESSAGE_ID_INDEX in $indexes",
                    PINNED_MESSAGE_ID_INDEX in indexes,
                )
                assertTrue(
                    "Expected $PINNED_AT_INDEX in $indexes",
                    PINNED_AT_INDEX in indexes,
                )

                // Verify single-pin-per-thread CRUD on the migrated database.
                val dao = migratedDb.pinnedMessageDao()
                assertNull(dao.getPinnedMessage(42L))

                val firstPin =
                    PinnedMessageEntity(
                        threadId = 42L,
                        messageId = "sms:101",
                        previewText = "Gate code is 4829",
                        messageTimestampEpochMillis = now - 60_000L,
                        pinnedAtEpochMillis = now,
                    )
                dao.pinMessage(firstPin)
                assertEquals(firstPin, dao.getPinnedMessage(42L))
                assertEquals(firstPin, dao.observePinnedMessage(42L).first())

                // Pinning another message in the same thread preserves the previous pin (v62 composite PK).
                val secondPin =
                    PinnedMessageEntity(
                        threadId = 42L,
                        messageId = "sms:202",
                        previewText = "Updated delivery address: 221B Baker St",
                        messageTimestampEpochMillis = now - 30_000L,
                        pinnedAtEpochMillis = now + 5_000L,
                    )
                dao.pinMessage(secondPin)
                assertEquals(secondPin, dao.getPinnedMessage(42L))
                assertEquals(listOf(secondPin, firstPin), dao.getPinnedMessages(42L))

                // Unpinning the earlier message leaves the newer pin intact.
                dao.unpinIfMatches(threadId = 42L, messageId = "sms:101")
                assertEquals(listOf(secondPin), dao.getPinnedMessages(42L))

                // Unpinning the remaining message clears the thread.
                dao.unpinIfMatches(threadId = 42L, messageId = "sms:202")
                assertNull(dao.getPinnedMessage(42L))
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `pinnedMessageDao isolates threads and unpins by deleted message IDs`() =
        runTest {
            val dao = inMemoryDb.pinnedMessageDao()
            val now = 1_820_100_000_000L

            val threadOnePin =
                PinnedMessageEntity(
                    threadId = 10L,
                    messageId = "sms:1001",
                    previewText = "Meet at Terminal 2",
                    messageTimestampEpochMillis = now - 10_000L,
                    pinnedAtEpochMillis = now,
                )
            val threadTwoPin =
                PinnedMessageEntity(
                    threadId = 20L,
                    messageId = "mms:2002",
                    previewText = "Receipt photo",
                    messageTimestampEpochMillis = now - 5_000L,
                    pinnedAtEpochMillis = now + 1_000L,
                )

            dao.pinMessage(threadOnePin)
            dao.pinMessage(threadTwoPin)

            assertEquals(threadOnePin, dao.getPinnedMessage(10L))
            assertEquals(threadTwoPin, dao.getPinnedMessage(20L))

            dao.unpinByMessageIds(listOf("sms:1001", "sms:9999"))
            assertNull(dao.getPinnedMessage(10L))
            assertEquals(threadTwoPin, dao.getPinnedMessage(20L))

            dao.unpinThread(20L)
            assertNull(dao.getPinnedMessage(20L))
        }

    private fun seedVersion37Database(
        context: Context,
        now: Long,
    ) {
        val pre38Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 37 }
        val v37Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(migrationDbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(37) {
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
                            pre38Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                "INSERT INTO `starred_messages` (`message_id`, `starred_at_epoch_millis`) VALUES (?, ?)",
                                arrayOf<Any?>("sms:900", now),
                            )
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v37Config).use { helper ->
            helper.writableDatabase.version
        }
    }

    private fun readIndexNames(
        db: SupportSQLiteDatabase,
        tableName: String,
    ): Set<String> {
        val names = mutableSetOf<String>()
        db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) names += cursor.getString(nameIdx)
            }
        }
        return names
    }

    private companion object {
        const val PINNED_MESSAGE_ID_INDEX = "index_pinned_messages_message_id"
        const val PINNED_AT_INDEX = "index_pinned_messages_pinned_at_epoch_millis"
    }
}
