package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1452VaultBackupQueryPlanTest {
    @Test
    fun `all hidden backup queries use storage_state index instead of protocol index before and after ANALYZE`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                seedInboxAndHiddenMessages(sqliteDb, db.vaultTrashDao())

                assertAllHiddenBackupPlansUseStorageStateIndex(sqliteDb, phase = "before ANALYZE")

                sqliteDb.execSQL("ANALYZE")
                assertAllHiddenBackupPlansUseStorageStateIndex(sqliteDb, phase = "after ANALYZE")
            } finally {
                db.close()
            }
        }

    @Test
    fun `all hidden backup queries return accurate counts, IDs, and paged entities`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                val dao = db.vaultTrashDao()
                seedInboxAndHiddenMessages(sqliteDb, dao)

                assertEquals(6, dao.countHiddenSmsMessages())
                assertEquals(4, dao.countHiddenSmsMessages(startEpochMs = 2_000L, endEpochMs = 5_000L))
                assertEquals(4, dao.countHiddenMmsMessages())
                assertEquals(2, dao.countHiddenMmsMessages(startEpochMs = 2_000L, endEpochMs = 3_000L))

                assertEquals(3, dao.countHiddenSmsMessagesForThreads(listOf(701L, 801L)))
                assertEquals(
                    listOf(90_001L, 90_002L, 90_006L),
                    dao.getHiddenSmsMessageMetaIdsForThreadsChunk(listOf(701L, 801L)).sorted(),
                )
                assertEquals(2, dao.countHiddenMmsMessagesForThreads(listOf(711L, 811L)))
                assertEquals(
                    listOf(90_101L, 90_104L),
                    dao.getHiddenMmsMessageMetaIdsForThreadsChunk(listOf(711L, 811L)).sorted(),
                )

                val smsPage1 = dao.getHiddenSmsMessageMetasFilteredPage(afterMessageMetaId = 0L, limit = 4)
                val smsPage2 =
                    dao.getHiddenSmsMessageMetasFilteredPage(
                        afterMessageMetaId = smsPage1.last().messageMetaId,
                        limit = 4,
                    )
                assertEquals(
                    listOf(90_001L, 90_002L, 90_003L, 90_004L, 90_005L, 90_006L),
                    (smsPage1 + smsPage2).map { it.messageMetaId },
                )
                assertEquals(
                    listOf(90_001L, 90_002L, 90_006L),
                    dao.getHiddenSmsMessageMetasForThreads(listOf(701L, 801L)).map { it.messageMetaId },
                )

                val mmsPage = dao.getHiddenMmsMessageMetasFilteredPage(afterMessageMetaId = 0L, limit = 10)
                assertEquals(listOf(90_101L, 90_102L, 90_103L, 90_104L), mmsPage.map { it.messageMetaId })
                assertEquals(
                    listOf(90_101L, 90_104L),
                    dao.getHiddenMmsMessageMetasForThreads(listOf(711L, 811L)).map { it.messageMetaId },
                )
            } finally {
                db.close()
            }
        }
}

private data class NamedPlanQuery(
    val name: String,
    val sql: String,
    val args: Array<Any?>,
)

private fun assertAllHiddenBackupPlansUseStorageStateIndex(
    db: SupportSQLiteDatabase,
    phase: String,
) {
    val allowHiddenArchiveDriver = phase.contains("after ANALYZE")
    for (query in hiddenBackupQueries()) {
        val details = explainQueryPlan(db, query.sql, query.args)
        val joined = details.joinToString(" | ")
        assertFalse(
            "[$phase] ${query.name} must not use protocol-leading index: $joined",
            joined.contains("index_message_meta_protocol_provider_message_id"),
        )
        assertFalse(
            "[$phase] ${query.name} must not full-scan message_meta: $joined",
            details.any { it.contains("SCAN m") || it.contains("SCAN TABLE message_meta") || it.contains("SCAN message_meta") },
        )
        val usesStorageStateIndex =
            details.any { line ->
                line.contains("index_message_meta_storage_state") && line.contains("storage_state")
            }
        val usesHiddenArchiveDriverWithPkLookup =
            allowHiddenArchiveDriver &&
                details.any { it.contains("archived_sms_envelope") || it.contains("archived_mms_pdu") } &&
                details.any { it.contains("message_meta") && it.contains("INTEGER PRIMARY KEY") }
        assertTrue(
            "[$phase] ${query.name} expected storage_state index (or post-ANALYZE hidden archive PK lookup), got: $joined",
            usesStorageStateIndex || usesHiddenArchiveDriverWithPkLookup,
        )
    }
}

private fun explainQueryPlan(
    db: SupportSQLiteDatabase,
    sql: String,
    args: Array<Any?>,
): List<String> {
    val lines = ArrayList<String>()
    db.query("EXPLAIN QUERY PLAN $sql", args).use { cursor ->
        val detailCol = cursor.getColumnIndex("detail")
        while (cursor.moveToNext()) {
            if (detailCol >= 0) {
                lines.add(cursor.getString(detailCol))
            }
        }
    }
    return lines
}

private fun hiddenBackupQueries(): List<NamedPlanQuery> = hiddenSmsBackupQueries() + hiddenMmsBackupQueries()

private const val SMS_HIDDEN_FROM =
    "FROM message_meta m " +
        "INNER JOIN archived_sms_envelope e ON e.message_meta_id = m.message_meta_id " +
        "WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED') " +
        "AND +m.protocol = 'SMS' "

private const val SMS_TS_FILTER =
    "AND (? IS NULL OR m.timestamp_millis >= ?) " +
        "AND (? IS NULL OR m.timestamp_millis <= ?)"

private const val SMS_THREAD_FILTER =
    "AND (m.thread_id IN (?, ?) OR e.original_thread_id IN (?, ?)) "

private const val MMS_HIDDEN_FROM =
    "FROM message_meta m " +
        "INNER JOIN archived_mms_pdu p ON p.message_meta_id = m.message_meta_id " +
        "WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED') " +
        "AND +m.protocol = 'MMS' "

private const val MMS_TS_FILTER =
    "AND (? IS NULL OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) >= ?) " +
        "AND (? IS NULL OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) <= ?)"

private const val MMS_THREAD_FILTER =
    "AND (m.thread_id IN (?, ?) OR p.original_thread_id IN (?, ?)) "

private fun hiddenSmsBackupQueries(): List<NamedPlanQuery> =
    listOf(
        NamedPlanQuery(
            name = "countHiddenSmsMessages",
            sql = "SELECT COUNT(*) $SMS_HIDDEN_FROM$SMS_TS_FILTER",
            args = arrayOf(null, null, null, null),
        ),
        NamedPlanQuery(
            name = "countHiddenSmsMessagesForThreadsChunk",
            sql = "SELECT COUNT(*) $SMS_HIDDEN_FROM$SMS_THREAD_FILTER$SMS_TS_FILTER",
            args = arrayOf(701L, 801L, 701L, 801L, 1_000L, 1_000L, 9_000L, 9_000L),
        ),
        NamedPlanQuery(
            name = "getHiddenSmsMessageMetaIdsForThreadsChunk",
            sql = "SELECT m.message_meta_id $SMS_HIDDEN_FROM$SMS_THREAD_FILTER$SMS_TS_FILTER",
            args = arrayOf(701L, 801L, 701L, 801L, null, null, null, null),
        ),
        NamedPlanQuery(
            name = "getHiddenSmsMessageMetasFilteredPage",
            sql =
                "SELECT m.* $SMS_HIDDEN_FROM$SMS_TS_FILTER " +
                    "AND m.message_meta_id > ? ORDER BY m.message_meta_id ASC LIMIT ?",
            args = arrayOf(null, null, null, null, 0L, 100),
        ),
        NamedPlanQuery(
            name = "getHiddenSmsMessageMetasForThreadsChunk",
            sql = "SELECT m.* $SMS_HIDDEN_FROM$SMS_THREAD_FILTER$SMS_TS_FILTER ORDER BY m.message_meta_id ASC",
            args = arrayOf(701L, 801L, 701L, 801L, null, null, null, null),
        ),
    )

private fun hiddenMmsBackupQueries(): List<NamedPlanQuery> =
    listOf(
        NamedPlanQuery(
            name = "countHiddenMmsMessages",
            sql = "SELECT COUNT(*) $MMS_HIDDEN_FROM$MMS_TS_FILTER",
            args = arrayOf(null, null, null, null),
        ),
        NamedPlanQuery(
            name = "countHiddenMmsMessagesForThreadsChunk",
            sql = "SELECT COUNT(*) $MMS_HIDDEN_FROM$MMS_THREAD_FILTER$MMS_TS_FILTER",
            args = arrayOf(711L, 811L, 711L, 811L, 1_000L, 1_000L, 9_000L, 9_000L),
        ),
        NamedPlanQuery(
            name = "getHiddenMmsMessageMetaIdsForThreadsChunk",
            sql = "SELECT m.message_meta_id $MMS_HIDDEN_FROM$MMS_THREAD_FILTER$MMS_TS_FILTER",
            args = arrayOf(711L, 811L, 711L, 811L, null, null, null, null),
        ),
        NamedPlanQuery(
            name = "getHiddenMmsMessageMetasFilteredPage",
            sql =
                "SELECT m.* $MMS_HIDDEN_FROM$MMS_TS_FILTER " +
                    "AND m.message_meta_id > ? ORDER BY m.message_meta_id ASC LIMIT ?",
            args = arrayOf(null, null, null, null, 0L, 100),
        ),
        NamedPlanQuery(
            name = "getHiddenMmsMessageMetasForThreadsChunk",
            sql = "SELECT m.* $MMS_HIDDEN_FROM$MMS_THREAD_FILTER$MMS_TS_FILTER ORDER BY m.message_meta_id ASC",
            args = arrayOf(711L, 811L, 711L, 811L, null, null, null, null),
        ),
    )

private data class MessageMetaSeed(
    val id: Long,
    val threadId: Long,
    val protocol: String,
    val providerId: Long?,
    val storageState: String,
    val timestampMillis: Long,
)

private suspend fun seedInboxAndHiddenMessages(
    db: SupportSQLiteDatabase,
    dao: VaultTrashDao,
) {
    val mmsPdus = ArrayList<ArchivedMmsPduEntity>()
    db.beginTransaction()
    try {
        for (i in 1..2_000) {
            insertMessageMeta(
                db = db,
                seed =
                    MessageMetaSeed(
                        id = i.toLong(),
                        threadId = (i % 50 + 1).toLong(),
                        protocol = if (i % 5 == 0) "MMS" else "SMS",
                        providerId = i.toLong(),
                        storageState = "PROVIDER_BACKED",
                        timestampMillis = 1_000_000L + i,
                    ),
            )
        }
        seedHiddenSmsRows(db)
        mmsPdus.addAll(seedHiddenMmsRows(db))
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
    dao.upsertArchivedMmsPdus(mmsPdus)
}

private fun seedHiddenSmsRows(db: SupportSQLiteDatabase) {
    val hiddenSms =
        listOf(
            Triple(90_001L, "VAULT_OWNED", 701L to 701L),
            Triple(90_002L, "VAULT_OWNED", 702L to 701L),
            Triple(90_003L, "VAULT_OWNED", 703L to 703L),
            Triple(90_004L, "TRASH_OWNED", 704L to 704L),
            Triple(90_005L, "TRASH_OWNED", 705L to 705L),
            Triple(90_006L, "TRASH_OWNED", 801L to 802L),
        )
    hiddenSms.forEachIndexed { idx, (id, state, threads) ->
        val ts = (idx + 1) * 1_000L
        insertMessageMeta(db, MessageMetaSeed(id, threads.first, "SMS", null, state, ts))
        db.execSQL(
            "INSERT INTO archived_sms_envelope (" +
                "message_meta_id, original_provider_id, original_thread_id, address, body, " +
                "date_millis, date_sent_millis, sms_type, read, seen, status, subject, " +
                "service_center, protocol_id, reply_path_present, locked, sub_id, error_code, creator, person" +
                ") VALUES (?, ?, ?, '+15550001111', 'hidden', ?, ?, 1, 1, 1, -1, NULL, NULL, 0, 0, 0, 1, 0, NULL, NULL)",
            arrayOf<Any>(id, id, threads.second, ts, ts),
        )
    }
}

private fun seedHiddenMmsRows(db: SupportSQLiteDatabase): List<ArchivedMmsPduEntity> {
    val hiddenMms =
        listOf(
            Triple(90_101L, "VAULT_OWNED", 711L to 711L),
            Triple(90_102L, "VAULT_OWNED", 712L to 712L),
            Triple(90_103L, "TRASH_OWNED", 713L to 713L),
            Triple(90_104L, "TRASH_OWNED", 714L to 811L),
        )
    return hiddenMms.mapIndexed { idx, (id, state, threads) ->
        val ts = (idx + 1) * 1_000L
        insertMessageMeta(db, MessageMetaSeed(id, threads.first, "MMS", null, state, ts))
        ArchivedMmsPduEntity(
            messageMetaId = id,
            originalPduId = id,
            originalThreadId = threads.second,
            msgBox = 1,
            dateSeconds = ts / 1_000L,
            dateSentSeconds = ts / 1_000L,
            read = true,
            seen = true,
            messageIdHeader = null,
            subject = null,
            subjectCharset = null,
            contentType = "application/vnd.wap.multipart.related",
            contentLocation = null,
            expiry = null,
            messageClass = null,
            pduMessageType = 132,
            mmsVersion = 18,
            messageSize = 128L,
            priority = 129,
            readReport = 0,
            reportAllowed = null,
            responseStatus = null,
            status = null,
            transactionId = null,
            retrieveStatus = null,
            retrieveText = null,
            retrieveTextCharset = null,
            readStatus = null,
            contentClass = null,
            responseText = null,
            deliveryTime = null,
            deliveryReport = 0,
            locked = false,
            subId = 1,
            textOnly = false,
            creator = null,
        )
    }
}

private fun insertMessageMeta(
    db: SupportSQLiteDatabase,
    seed: MessageMetaSeed,
) {
    db.execSQL(
        "INSERT INTO message_meta (" +
            "message_meta_id, thread_id, address, protocol, provider_message_id, storage_state, " +
            "origin_before_trash, timestamp_millis, is_read, display_title, preview_summary, " +
            "attachment_count, mms_photo_count, trashed_at_millis, purge_eligible_at_millis, " +
            "created_at_millis, updated_at_millis, subscription_id, sim_slot, normalized_address, is_outbound" +
            ") VALUES (?, ?, '+15550001111', ?, ?, ?, NULL, ?, 1, 'Contact', 'Preview', 0, 0, NULL, NULL, ?, ?, 1, 0, '+15550001111', 0)",
        arrayOf<Any?>(
            seed.id,
            seed.threadId,
            seed.protocol,
            seed.providerId,
            seed.storageState,
            seed.timestampMillis,
            seed.timestampMillis,
            seed.timestampMillis,
        ),
    )
}
