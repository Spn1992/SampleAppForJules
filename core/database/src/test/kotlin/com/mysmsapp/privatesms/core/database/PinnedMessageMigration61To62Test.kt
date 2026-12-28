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
class PinnedMessageMigration61To62Test {
    private val migrationDbName = "pinned_message_migration_61_62_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(migrationDbName)
    }

    @Test
    fun `MIGRATION_61_62 recreates pinned_messages with composite PK, preserves rows, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(migrationDbName)

            val now = 1_850_000_000_000L
            seedVersion61Database(context, now)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, migrationDbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val sqliteDb = migratedDb.openHelper.writableDatabase
                // Verify idempotency: running MIGRATION_61_62 a second time preserves all data and schema.
                DatabaseMigrations.MIGRATION_61_62.migrate(sqliteDb)

                val indexes = readIndexNames(sqliteDb, "pinned_messages")
                assertTrue("Expected $PINNED_THREAD_PINNED_AT_INDEX in $indexes", PINNED_THREAD_PINNED_AT_INDEX in indexes)
                assertTrue("Expected $PINNED_MESSAGE_ID_INDEX in $indexes", PINNED_MESSAGE_ID_INDEX in indexes)
                assertTrue("Expected $PINNED_AT_INDEX in $indexes", PINNED_AT_INDEX in indexes)
                assertEquals(listOf("thread_id", "message_id"), readPrimaryKeyColumns(sqliteDb, "pinned_messages"))

                val dao = migratedDb.pinnedMessageDao()
                val existingThread42 = dao.getPinnedMessages(42L)
                assertEquals(1, existingThread42.size)
                assertEquals("sms:101", existingThread42.single().messageId)
                assertEquals("Gate code 4829", existingThread42.single().previewText)
                assertEquals(listOf("mms:909"), dao.getPinnedMessages(99L).map { it.messageId })

                verifyMultiPinCrudAndIdempotency(dao, sqliteDb, now)
            } finally {
                migratedDb.close()
            }
        }

    private suspend fun verifyMultiPinCrudAndIdempotency(
        dao: PinnedMessageDao,
        sqliteDb: SupportSQLiteDatabase,
        now: Long,
    ) {
        dao.pinMessage(PinnedMessageEntity(42L, "sms:102", "Meeting at 221B Baker St", now - 20_000L, now + 1_000L))
        dao.pinMessage(PinnedMessageEntity(42L, "sms:103", "Parking pass QR", now - 10_000L, now + 2_000L))

        val observed = dao.observePinnedMessages(42L).first()
        assertEquals(listOf("sms:103", "sms:102", "sms:101"), observed.map { it.messageId })
        assertEquals(observed, dao.getPinnedMessages(42L))

        dao.unpinIfMatches(threadId = 42L, messageId = "sms:102")
        assertEquals(listOf("sms:103", "sms:101"), dao.getPinnedMessages(42L).map { it.messageId })

        DatabaseMigrations.MIGRATION_61_62.migrate(sqliteDb)
        assertEquals(listOf("sms:103", "sms:101"), dao.getPinnedMessages(42L).map { it.messageId })
        assertEquals(listOf("mms:909"), dao.getPinnedMessages(99L).map { it.messageId })

        dao.unpinThreads(listOf(42L))
        assertTrue(dao.getPinnedMessages(42L).isEmpty())
        assertNull(dao.getPinnedMessage(42L))
        assertEquals(listOf("mms:909"), dao.getPinnedMessages(99L).map { it.messageId })
    }

    private fun seedVersion61Database(
        context: Context,
        now: Long,
    ) {
        val pre62Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 61 }
        val v61Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(migrationDbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(61) {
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
                            pre62Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `pinned_messages` (
                                    `thread_id`,
                                    `message_id`,
                                    `preview_text`,
                                    `message_timestamp_epoch_millis`,
                                    `pinned_at_epoch_millis`
                                ) VALUES (?, ?, ?, ?, ?)
                                """.trimIndent(),
                                arrayOf<Any?>(42L, "sms:101", "Gate code 4829", now - 60_000L, now),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `pinned_messages` (
                                    `thread_id`,
                                    `message_id`,
                                    `preview_text`,
                                    `message_timestamp_epoch_millis`,
                                    `pinned_at_epoch_millis`
                                ) VALUES (?, ?, ?, ?, ?)
                                """.trimIndent(),
                                arrayOf<Any?>(99L, "mms:909", "Receipt photo", now - 30_000L, now + 500L),
                            )
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v61Config).use { helper ->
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

    private fun readPrimaryKeyColumns(
        db: SupportSQLiteDatabase,
        tableName: String,
    ): List<String> {
        val pkCols = mutableListOf<Pair<Int, String>>()
        db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            val pkIdx = cursor.getColumnIndex("pk")
            while (cursor.moveToNext()) {
                val pkPos = if (pkIdx >= 0) cursor.getInt(pkIdx) else 0
                if (pkPos > 0 && nameIdx >= 0) {
                    pkCols += pkPos to cursor.getString(nameIdx)
                }
            }
        }
        return pkCols.sortedBy { it.first }.map { it.second }
    }

    private companion object {
        const val PINNED_THREAD_PINNED_AT_INDEX = "index_pinned_messages_thread_id_pinned_at_epoch_millis"
        const val PINNED_MESSAGE_ID_INDEX = "index_pinned_messages_message_id"
        const val PINNED_AT_INDEX = "index_pinned_messages_pinned_at_epoch_millis"
    }
}
