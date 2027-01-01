package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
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
class WaveN1395UnreadCoveringIndexMigration78To79Test {
    private val dbName = "wave_n1395_migration_78_79_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_78_79 creates unread covering index, preserves rows, is idempotent, and satisfies query plan`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion78Database(context, dbName)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val sqliteDb = migratedDb.openHelper.writableDatabase
                sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                    assertFalse("Expected zero foreign_key_check violations", cursor.moveToFirst())
                }

                assertV79UnreadCoveringIndexInstalled(sqliteDb)
                assertPreservedUnreadProviderIds(migratedDb)

                // Re-running MIGRATION_78_79 must be idempotent and preserve all rows and indexes.
                DatabaseMigrations.MIGRATION_78_79.migrate(sqliteDb)
                assertV79UnreadCoveringIndexInstalled(sqliteDb)
                assertPreservedUnreadProviderIds(migratedDb)

                assertUnreadQueryPlansUseCoveringIndex(sqliteDb)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `getProviderBackedUnreadProviderIds uses covering index and filters SMS and MMS accurately at scale`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                seedScaleDataset(sqliteDb)

                assertUnreadQueryPlansUseCoveringIndex(sqliteDb)

                // Re-verify after ANALYZE so SQLite's stat1 planner also selects the covering index.
                sqliteDb.execSQL("ANALYZE")
                assertUnreadQueryPlansUseCoveringIndex(sqliteDb)

                val dao = db.vaultTrashDao()
                assertEquals(
                    setOf(10L, 20L, 30L),
                    dao.getProviderBackedUnreadProviderIds(MessageProtocol.SMS).toSet(),
                )
                assertEquals(
                    setOf(5_010L, 5_020L),
                    dao.getProviderBackedUnreadProviderIds(MessageProtocol.MMS).toSet(),
                )
            } finally {
                db.close()
            }
        }
}

private const val UNREAD_COVERING_INDEX_NAME =
    "index_message_meta_storage_state_is_read_protocol_provider_message_id"

private const val GET_PROVIDER_BACKED_UNREAD_PROVIDER_IDS_SQL =
    "SELECT provider_message_id " +
        "FROM message_meta " +
        "WHERE storage_state = 'PROVIDER_BACKED' " +
        "AND protocol = ? " +
        "AND is_read = 0 " +
        "AND provider_message_id IS NOT NULL"

private fun assertV79UnreadCoveringIndexInstalled(db: SupportSQLiteDatabase) {
    val indexes =
        buildSet {
            db.query("PRAGMA index_list(`message_meta`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) add(cursor.getString(nameIdx))
                }
            }
        }
    assertTrue(
        "Expected $UNREAD_COVERING_INDEX_NAME in $indexes",
        UNREAD_COVERING_INDEX_NAME in indexes,
    )

    val indexColumns =
        buildList {
            db.query("PRAGMA index_info(`$UNREAD_COVERING_INDEX_NAME`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) add(cursor.getString(nameIdx))
                }
            }
        }
    assertEquals(
        listOf("storage_state", "is_read", "protocol", "provider_message_id"),
        indexColumns,
    )
}

private suspend fun assertPreservedUnreadProviderIds(db: PrivateSmsDatabase) {
    val dao = db.vaultTrashDao()
    assertEquals(
        setOf(101L, 102L),
        dao.getProviderBackedUnreadProviderIds(MessageProtocol.SMS).toSet(),
    )
    assertEquals(
        setOf(201L),
        dao.getProviderBackedUnreadProviderIds(MessageProtocol.MMS).toSet(),
    )
}

private fun assertUnreadQueryPlansUseCoveringIndex(db: SupportSQLiteDatabase) {
    for (protocol in listOf(MessageProtocol.SMS.name, MessageProtocol.MMS.name)) {
        val planLines =
            explainQueryPlan(
                db = db,
                sql = GET_PROVIDER_BACKED_UNREAD_PROVIDER_IDS_SQL,
                bindArgs = arrayOf(protocol),
            )
        val joined = planLines.joinToString("\n")
        assertTrue(
            "Expected $protocol query to use USING COVERING INDEX $UNREAD_COVERING_INDEX_NAME, got:\n$joined",
            joined.contains("USING COVERING INDEX $UNREAD_COVERING_INDEX_NAME", ignoreCase = true),
        )
        assertFalse(
            "Expected $protocol query not to scan message_meta, got:\n$joined",
            joined.contains("SCAN message_meta", ignoreCase = true),
        )
        assertFalse(
            "Expected $protocol query not to use TEMP B-TREE, got:\n$joined",
            joined.contains("USE TEMP B-TREE", ignoreCase = true),
        )
    }
}

private fun explainQueryPlan(
    db: SupportSQLiteDatabase,
    sql: String,
    bindArgs: Array<Any>,
): List<String> =
    buildList {
        db.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                add(if (detailIdx >= 0) cursor.getString(detailIdx) else cursor.getString(cursor.columnCount - 1))
            }
        }
    }

private fun seedVersion78Database(
    context: Context,
    dbName: String,
) {
    val pre79Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 78 }
    val v78Config =
        SupportSQLiteOpenHelper.Configuration
            .builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(78) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `app_metadata` (" +
                                "`metadata_key` TEXT NOT NULL, `metadata_value` TEXT NOT NULL, " +
                                "`created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL, " +
                                "PRIMARY KEY(`metadata_key`))",
                        )
                        db.execSQL(
                            "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                                "ON `app_metadata` (`updated_at_epoch_millis`)",
                        )
                        pre79Migrations.forEach { it.migrate(db) }
                        seedV78MessageMetaRows(db)
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            ).build()
    FrameworkSQLiteOpenHelperFactory().create(v78Config).use { helper ->
        helper.writableDatabase
    }
}

private fun seedV78MessageMetaRows(db: SupportSQLiteDatabase) {
    val now = 1_800_000_000_000L
    // Provider-backed unread SMS (should be returned)
    insertMessageMetaRow(db, 1L, 10L, MessageProtocol.SMS, 101L, MessageStorageState.PROVIDER_BACKED, false, now)
    insertMessageMetaRow(db, 2L, 10L, MessageProtocol.SMS, 102L, MessageStorageState.PROVIDER_BACKED, false, now + 1L)
    // Provider-backed read SMS (should be excluded)
    insertMessageMetaRow(db, 3L, 10L, MessageProtocol.SMS, 103L, MessageStorageState.PROVIDER_BACKED, true, now + 2L)
    // Provider-backed unread SMS with null provider_message_id (should be excluded)
    insertMessageMetaRow(db, 4L, 10L, MessageProtocol.SMS, null, MessageStorageState.PROVIDER_BACKED, false, now + 3L)
    // Provider-backed unread MMS (should be returned for MMS only)
    insertMessageMetaRow(db, 5L, 20L, MessageProtocol.MMS, 201L, MessageStorageState.PROVIDER_BACKED, false, now + 4L)
    // Provider-backed read MMS (should be excluded)
    insertMessageMetaRow(db, 6L, 20L, MessageProtocol.MMS, 202L, MessageStorageState.PROVIDER_BACKED, true, now + 5L)
    // Vault-owned and trash-owned unread rows (must never be returned)
    insertMessageMetaRow(db, 7L, 30L, MessageProtocol.SMS, 301L, MessageStorageState.VAULT_OWNED, false, now + 6L)
    insertMessageMetaRow(db, 8L, 30L, MessageProtocol.MMS, 302L, MessageStorageState.TRASH_OWNED, false, now + 7L)
}

private fun seedScaleDataset(db: SupportSQLiteDatabase) {
    val now = 1_800_000_000_000L
    val unreadSmsIds = setOf(10L, 20L, 30L)
    val unreadMmsIds = setOf(5_010L, 5_020L)
    db.beginTransaction()
    try {
        var metaId = 1L
        for (providerId in 1L..1_500L) {
            insertMessageMetaRow(
                db = db,
                messageMetaId = metaId++,
                threadId = (providerId % 50L) + 1L,
                protocol = MessageProtocol.SMS,
                providerMessageId = providerId,
                storageState = MessageStorageState.PROVIDER_BACKED,
                isRead = providerId !in unreadSmsIds,
                timestampMillis = now + metaId,
            )
        }
        for (providerId in 5_001L..5_500L) {
            insertMessageMetaRow(
                db = db,
                messageMetaId = metaId++,
                threadId = (providerId % 50L) + 1L,
                protocol = MessageProtocol.MMS,
                providerMessageId = providerId,
                storageState = MessageStorageState.PROVIDER_BACKED,
                isRead = providerId !in unreadMmsIds,
                timestampMillis = now + metaId,
            )
        }
        // Unread edge cases that must be excluded
        insertMessageMetaRow(db, metaId++, 99L, MessageProtocol.SMS, null, MessageStorageState.PROVIDER_BACKED, false, now + metaId)
        insertMessageMetaRow(db, metaId++, 99L, MessageProtocol.MMS, null, MessageStorageState.PROVIDER_BACKED, false, now + metaId)
        insertMessageMetaRow(db, metaId++, 99L, MessageProtocol.SMS, 9_001L, MessageStorageState.VAULT_OWNED, false, now + metaId)
        insertMessageMetaRow(db, metaId++, 99L, MessageProtocol.MMS, 9_002L, MessageStorageState.TRASH_OWNED, false, now + metaId)
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
}

@Suppress("LongParameterList")
private fun insertMessageMetaRow(
    db: SupportSQLiteDatabase,
    messageMetaId: Long,
    threadId: Long,
    protocol: MessageProtocol,
    providerMessageId: Long?,
    storageState: MessageStorageState,
    isRead: Boolean,
    timestampMillis: Long,
) {
    db.execSQL(
        "INSERT INTO message_meta (" +
            "message_meta_id, thread_id, address, protocol, provider_message_id, storage_state, " +
            "origin_before_trash, timestamp_millis, is_read, display_title, preview_summary, " +
            "attachment_count, mms_photo_count, trashed_at_millis, purge_eligible_at_millis, " +
            "created_at_millis, updated_at_millis, subscription_id, sim_slot, normalized_address, is_outbound" +
            ") VALUES (?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, 0, 0, NULL, NULL, ?, ?, NULL, NULL, ?, 0)",
        arrayOf<Any?>(
            messageMetaId,
            threadId,
            "+1555000${threadId.toString().padStart(4, '0')}",
            protocol.name,
            providerMessageId,
            storageState.name,
            timestampMillis,
            if (isRead) 1 else 0,
            "Contact $threadId",
            "Preview $messageMetaId",
            timestampMillis,
            timestampMillis,
            "+1555000${threadId.toString().padStart(4, '0')}",
        ),
    )
}
