package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class WaveN10QueryPlanAndRuleMatcherTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `EXPLAIN QUERY PLAN uses selective indexes and FTS-first plan for all five hot queries without sqlite_stat1`() =
        runTest {
            seedPopulatedMessageMeta(count = 60)

            val sqliteDb = db.openHelper.readableDatabase
            assertSqliteStat1Empty(sqliteDb)

            val byProtocolPlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.GET_PROVIDER_BACKED_BY_PROTOCOL_AND_PROVIDER_IDS_SQL
                        .replace(":protocol", "'SMS'")
                        .replace(":providerIds", "10, 20"),
                )
            assertTrue(
                "Expected index_message_meta_protocol_provider_message_id, got: $byProtocolPlan",
                byProtocolPlan.contains("index_message_meta_protocol_provider_message_id"),
            )
            assertFalse(
                "Must not scan index_message_meta_storage_state_timestamp_millis, got: $byProtocolPlan",
                byProtocolPlan.contains("index_message_meta_storage_state_timestamp_millis"),
            )

            val byProtocolWithBodyPlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.GET_PROVIDER_BACKED_WITH_BODY_BY_PROTOCOL_AND_PROVIDER_IDS_SQL
                        .replace(":protocol", "'SMS'")
                        .replace(":providerIds", "10, 20"),
                )
            assertTrue(
                "Expected index_message_meta_protocol_provider_message_id, got: $byProtocolWithBodyPlan",
                byProtocolWithBodyPlan.contains("index_message_meta_protocol_provider_message_id"),
            )
            assertFalse(
                "Must not scan index_message_meta_storage_state_timestamp_millis, got: $byProtocolWithBodyPlan",
                byProtocolWithBodyPlan.contains("index_message_meta_storage_state_timestamp_millis"),
            )

            val byThreadPlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.GET_PROVIDER_BACKED_BY_THREAD_IDS_SQL
                        .replace(":threadIds", "5, 6"),
                )
            assertTrue(
                "Expected {thread_id, storage_state} composite index, got: $byThreadPlan",
                byThreadPlan.contains("index_message_meta_thread_id_storage_state") ||
                    byThreadPlan.contains("index_message_meta_storage_state_thread_id"),
            )
            assertFalse(
                "Must not scan index_message_meta_storage_state_timestamp_millis, got: $byThreadPlan",
                byThreadPlan.contains("index_message_meta_storage_state_timestamp_millis"),
            )

            val byAddressPlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.GET_PROVIDER_BACKED_BY_ADDRESS_SQL
                        .replace(":address", "'vm-bank-1'"),
                )
            assertTrue(
                "Expected index_message_meta_storage_state_address, got: $byAddressPlan",
                byAddressPlan.contains("index_message_meta_storage_state_address"),
            )
            assertFalse(
                "Must not scan index_message_meta_storage_state_timestamp_millis, got: $byAddressPlan",
                byAddressPlan.contains("index_message_meta_storage_state_timestamp_millis"),
            )

            val ftsSteps =
                explainQueryPlanSteps(
                    sqliteDb,
                    SEARCH_PROVIDER_BACKED_MESSAGES_SQL.replace(":ftsQuery", "'Invoice*'"),
                )
            val ftsIndex =
                ftsSteps.indexOfFirst { step ->
                    step.contains("message_search_fts", ignoreCase = true) ||
                        step.contains("fts", ignoreCase = true)
                }
            val metaIndex =
                ftsSteps.indexOfFirst { step ->
                    step.contains("message_meta", ignoreCase = true) ||
                        step.contains("SEARCH m USING", ignoreCase = true) ||
                        step.contains("SCAN m ", ignoreCase = true)
                }
            assertTrue("Expected FTS step in plan: $ftsSteps", ftsIndex >= 0)
            assertTrue("Expected message_meta step in plan: $ftsSteps", metaIndex >= 0)
            assertTrue("Expected FTS to drive before message_meta: $ftsSteps", ftsIndex < metaIndex)
            assertTrue(
                "Expected INTEGER PRIMARY KEY lookup on message_meta: ${ftsSteps[metaIndex]}",
                ftsSteps[metaIndex].contains("INTEGER PRIMARY KEY", ignoreCase = true),
            )
            assertFalse(
                "Must not scan index_message_meta_storage_state_timestamp_millis: $ftsSteps",
                ftsSteps.any { it.contains("index_message_meta_storage_state_timestamp_millis") },
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `all five optimized queries preserve filtering, case-insensitive address lookup, and ordering parity`() =
        runTest {
            val baseTime = 1_766_000_000_000L
            val vaultTrashDao = db.vaultTrashDao()
            val boundedDao = db.boundedMessageQueryDao()

            // Two PROVIDER_BACKED rows with identical timestamp to verify message_meta_id DESC tie-breaking,
            // plus mixed-case address variants.
            val id1 =
                vaultTrashDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 100L,
                        address = "AD-HDFCBK-T",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 1001L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = baseTime + 5_000L,
                        isRead = true,
                        displayTitle = "HDFC",
                        previewSummary = "Alert alpha",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            val id2 =
                vaultTrashDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 100L,
                        address = "ad-hdfcbk-t",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 1002L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = baseTime + 5_000L,
                        isRead = true,
                        displayTitle = "HDFC",
                        previewSummary = "Alert beta",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            val id3 =
                vaultTrashDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 200L,
                        address = "Ad-HdfcBk-T",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 1003L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = baseTime + 9_000L,
                        isRead = false,
                        displayTitle = "HDFC",
                        previewSummary = "Alert gamma",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            // Hidden VAULT_OWNED and TRASH_OWNED rows must remain excluded from all five queries.
            val vaultId =
                vaultTrashDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 100L,
                        address = "AD-HDFCBK-T",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 1004L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = baseTime + 20_000L,
                        isRead = true,
                        displayTitle = "HDFC",
                        previewSummary = "Secret vault alert",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            val trashId =
                vaultTrashDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 200L,
                        address = "ad-hdfcbk-t",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 1005L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = baseTime + 21_000L,
                        isRead = true,
                        displayTitle = "HDFC",
                        previewSummary = "Secret trash alert",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )

            vaultTrashDao.upsertFtsEntry(MessageSearchFtsEntity(id1, "AD-HDFCBK-T", "HDFC", "UniqueToken alpha"))
            vaultTrashDao.upsertFtsEntry(MessageSearchFtsEntity(id3, "Ad-HdfcBk-T", "HDFC", "UniqueToken gamma"))
            // Intentionally leave id2 without FTS row to verify LEFT JOIN null body.
            // Intentionally add FTS rows for vaultId/trashId to verify PROVIDER_BACKED filter enforcement.
            vaultTrashDao.upsertFtsEntry(MessageSearchFtsEntity(vaultId, "AD-HDFCBK-T", "HDFC", "UniqueToken secret"))
            vaultTrashDao.upsertFtsEntry(MessageSearchFtsEntity(trashId, "ad-hdfcbk-t", "HDFC", "UniqueToken trash"))

            val byProviderIds =
                boundedDao.getProviderBackedByProtocolAndProviderIds(
                    protocol = MessageProtocol.SMS,
                    providerIds = listOf(1001L, 1002L, 1003L, 1004L, 1005L),
                )
            assertEquals(listOf(id3, id2, id1), byProviderIds.map { it.messageMetaId })

            val byProviderIdsWithBody =
                boundedDao.getProviderBackedWithBodyByProtocolAndProviderIds(
                    protocol = MessageProtocol.SMS,
                    providerIds = listOf(1001L, 1002L, 1003L, 1004L),
                )
            assertEquals(listOf(id3, id2, id1), byProviderIdsWithBody.map { it.meta.messageMetaId })
            assertEquals(
                listOf("UniqueToken gamma", null, "UniqueToken alpha"),
                byProviderIdsWithBody.map { it.searchableBody },
            )

            val byThreadIds = boundedDao.getProviderBackedByThreadIds(listOf(100L, 200L))
            assertEquals(listOf(id3, id2, id1), byThreadIds.map { it.messageMetaId })

            val byAddress = boundedDao.getProviderBackedByAddress("aD-hDfCbK-t")
            assertEquals(listOf(id3, id2, id1), byAddress.map { it.messageMetaId })

            val ftsResults = vaultTrashDao.searchProviderBackedMessages("UniqueToken*")
            assertEquals(listOf(id3, id1), ftsResults.map { it.messageMetaId })
        }

    @Test
    fun `EXPLAIN QUERY PLAN uses covering indexes without temp B-tree sort for thread and batched address ID projections`() =
        runTest {
            seedPopulatedMessageMeta(count = 60)

            val sqliteDb = db.openHelper.readableDatabase
            assertSqliteStat1Empty(sqliteDb)

            val byThreadIdsPlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.GET_PROVIDER_BACKED_IDS_BY_THREAD_IDS_SQL
                        .replace(":threadIds", "5, 6"),
                )
            assertTrue(
                "Expected covering index on {storage_state, thread_id}, got: $byThreadIdsPlan",
                byThreadIdsPlan.contains("COVERING INDEX", ignoreCase = true) &&
                    (
                        byThreadIdsPlan.contains("index_message_meta_storage_state_thread_id") ||
                            byThreadIdsPlan.contains("index_message_meta_thread_id_storage_state")
                    ),
            )
            assertFalse(
                "Must not use TEMP B-TREE FOR ORDER BY, got: $byThreadIdsPlan",
                byThreadIdsPlan.contains("USE TEMP B-TREE FOR ORDER BY", ignoreCase = true),
            )
            assertFalse(
                "Must not scan index_message_meta_storage_state_timestamp_millis, got: $byThreadIdsPlan",
                byThreadIdsPlan.contains("index_message_meta_storage_state_timestamp_millis"),
            )

            val byAddressesPlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.GET_PROVIDER_BACKED_IDS_BY_ADDRESSES_SQL
                        .replace(":addresses", "'vm-bank-1', 'vm-bank-2'"),
                )
            assertTrue(
                "Expected covering index_message_meta_storage_state_address, got: $byAddressesPlan",
                byAddressesPlan.contains("COVERING INDEX", ignoreCase = true) &&
                    byAddressesPlan.contains("index_message_meta_storage_state_address"),
            )
            assertFalse(
                "Must not use TEMP B-TREE FOR ORDER BY, got: $byAddressesPlan",
                byAddressesPlan.contains("USE TEMP B-TREE FOR ORDER BY", ignoreCase = true),
            )
            assertFalse(
                "Must not scan index_message_meta_storage_state_timestamp_millis, got: $byAddressesPlan",
                byAddressesPlan.contains("index_message_meta_storage_state_timestamp_millis"),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `covering-index ID projection queries preserve PROVIDER_BACKED isolation and case-insensitive batched address matching`() =
        runTest {
            val baseTime = 1_766_100_000_000L
            val vaultTrashDao = db.vaultTrashDao()
            val boundedDao = db.boundedMessageQueryDao()

            val id1 =
                vaultTrashDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 100L,
                        address = "AD-HDFCBK-T",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 2001L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = baseTime + 1_000L,
                        isRead = true,
                        displayTitle = "HDFC",
                        previewSummary = "Alert 1",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            val id2 =
                vaultTrashDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 200L,
                        address = "ad-hdfcbk-t",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 2002L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = baseTime + 2_000L,
                        isRead = true,
                        displayTitle = "HDFC",
                        previewSummary = "Alert 2",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            val id3 =
                vaultTrashDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 300L,
                        address = "VM-ICICIB-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 2003L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = baseTime + 3_000L,
                        isRead = false,
                        displayTitle = "ICICI",
                        previewSummary = "Alert 3",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            // Hidden VAULT_OWNED and TRASH_OWNED rows must never be returned.
            vaultTrashDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = 100L,
                    address = "AD-HDFCBK-T",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 2004L,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = baseTime + 4_000L,
                    isRead = true,
                    displayTitle = "HDFC",
                    previewSummary = "Vault row",
                    createdAtMillis = baseTime,
                    updatedAtMillis = baseTime,
                ),
            )
            vaultTrashDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = 300L,
                    address = "VM-ICICIB-S",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 2005L,
                    storageState = MessageStorageState.TRASH_OWNED,
                    timestampMillis = baseTime + 5_000L,
                    isRead = true,
                    displayTitle = "ICICI",
                    previewSummary = "Trash row",
                    createdAtMillis = baseTime,
                    updatedAtMillis = baseTime,
                ),
            )

            val threadProjections = boundedDao.getProviderBackedIdsByThreadIds(listOf(100L, 300L))
            assertEquals(
                setOf(
                    ProviderBackedThreadIdProjection(messageMetaId = id1, threadId = 100L),
                    ProviderBackedThreadIdProjection(messageMetaId = id3, threadId = 300L),
                ),
                threadProjections.toSet(),
            )

            val addressProjections =
                boundedDao.getProviderBackedIdsByAddresses(listOf("aD-hDfCbK-t", "vm-icicib-s"))
            assertEquals(
                setOf(
                    ProviderBackedAddressIdProjection(messageMetaId = id1, address = "AD-HDFCBK-T"),
                    ProviderBackedAddressIdProjection(messageMetaId = id2, address = "ad-hdfcbk-t"),
                    ProviderBackedAddressIdProjection(messageMetaId = id3, address = "VM-ICICIB-S"),
                ),
                addressProjections.toSet(),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_21_22 preserves message_meta and all cascading FK tables while enabling NOCASE address index`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dbName = "migration_v21_to_v22_test.db"
            context.deleteDatabase(dbName)

            val helper =
                FrameworkSQLiteOpenHelperFactory().create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(dbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(21) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.allMigrations
                                        .filter { it.endVersion <= 21 }
                                        .forEach { it.migrate(db) }

                                    // Seed PROVIDER_BACKED, VAULT_OWNED (SMS), and TRASH_OWNED (MMS) rows.
                                    db.execSQL(
                                        """
                                        INSERT INTO `message_meta` (
                                            `message_meta_id`, `thread_id`, `address`, `protocol`, `provider_message_id`,
                                            `storage_state`, `origin_before_trash`, `timestamp_millis`, `is_read`,
                                            `display_title`, `preview_summary`, `attachment_count`, `mms_photo_count`,
                                            `trashed_at_millis`, `purge_eligible_at_millis`, `created_at_millis`,
                                            `updated_at_millis`, `subscription_id`, `sim_slot`
                                        ) VALUES
                                            (1, 10, 'AD-HDFCBK-T', 'SMS', 501, 'PROVIDER_BACKED', NULL, 1000, 1, 'HDFC', 'Debit 1', 0, 0, NULL, NULL, 1000, 1000, 11, 1),
                                            (2, 10, 'ad-hdfcbk-t', 'SMS', 502, 'PROVIDER_BACKED', NULL, 2000, 1, 'HDFC', 'Debit 2', 0, 0, NULL, NULL, 2000, 2000, 11, 1),
                                            (3, 20, '+919820144120', 'SMS', NULL, 'VAULT_OWNED', NULL, 3000, 1, 'Vault SMS', 'Private SMS', 0, 0, NULL, NULL, 3000, 3000, 11, 1),
                                            (4, 30, '+919820144121', 'MMS', NULL, 'TRASH_OWNED', 'PROVIDER_BACKED', 4000, 1, 'Trash MMS', 'Photo', 1, 1, 4500, 5000, 4000, 4000, 11, 1)
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        INSERT INTO `archived_sms_envelope` (
                                            `message_meta_id`, `original_provider_id`, `original_thread_id`, `address`, `body`,
                                            `date_millis`, `date_sent_millis`, `sms_type`, `read`, `seen`, `status`,
                                            `subject`, `service_center`, `protocol_id`, `reply_path_present`, `locked`,
                                            `sub_id`, `error_code`, `creator`, `person`
                                        ) VALUES (
                                            3, 9001, 20, '+919820144120', 'Preserved vault body',
                                            3000, 3000, 1, 1, 1, -1,
                                            NULL, NULL, 0, 0, 0,
                                            11, 0, NULL, NULL
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        INSERT INTO `archived_mms_pdu` (
                                            `message_meta_id`, `original_pdu_id`, `original_thread_id`, `msg_box`,
                                            `date_seconds`, `date_sent_seconds`, `read`, `seen`, `m_id`, `sub`, `sub_cs`,
                                            `ct_t`, `ct_l`, `exp`, `m_cls`, `m_type`, `v`, `m_size`, `pri`, `rr`, `rpt_a`,
                                            `resp_st`, `st`, `tr_id`, `retr_st`, `retr_txt`, `retr_txt_cs`, `read_status`,
                                            `ct_cls`, `resp_txt`, `d_tm`, `d_rpt`, `locked`, `sub_id`, `text_only`, `creator`
                                        ) VALUES (
                                            4, 9002, 30, 1,
                                            4, 4, 1, 1, 'mid-1', 'Sub', NULL,
                                            'application/vnd.wap.multipart.related', NULL, NULL, NULL, 132, 18, 128, 129, NULL, NULL,
                                            NULL, NULL, NULL, NULL, NULL, NULL, NULL,
                                            NULL, NULL, NULL, NULL, 0, 11, 0, NULL
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        INSERT INTO `archived_mms_addr` (
                                            `archived_addr_id`, `message_meta_id`, `seq_order`, `address`, `addr_type`, `charset`
                                        ) VALUES (1, 4, 0, '+919820144121', 137, 106)
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        INSERT INTO `archived_mms_part` (
                                            `archived_part_id`, `message_meta_id`, `seq_order`, `seq`, `ct`, `name`,
                                            `chset`, `cd`, `fn`, `cid`, `cl`, `ctt_t`, `text_content`, `original_part_id`,
                                            `encrypted_file_relative_path`, `plaintext_sha256`, `ciphertext_sha256`,
                                            `plaintext_byte_size`, `associated_data`
                                        ) VALUES (
                                            1, 4, 0, 0, 'text/plain', 'part0.txt',
                                            106, NULL, NULL, NULL, NULL, NULL, 'Preserved MMS text', 77,
                                            NULL, NULL, NULL, NULL, NULL
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        INSERT INTO `suppression_tombstone` (
                                            `tombstone_id`, `message_meta_id`, `protocol`, `suppressed_provider_id`,
                                            `suppressed_provider_uri`, `envelope_fingerprint`, `ownership_state`, `created_at_millis`
                                        ) VALUES (
                                            1, 3, 'SMS', 9001, 'content://sms/9001', 'fp-vault-1', 'VAULT_OWNED', 3000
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
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val vaultTrashDao = migratedDb.vaultTrashDao()
                val boundedDao = migratedDb.boundedMessageQueryDao()

                // Verify case-insensitive lookup returns both mixed-case rows in descending order.
                val addressMatches = boundedDao.getProviderBackedByAddress("Ad-HdfcBk-T")
                assertEquals(listOf(2L, 1L), addressMatches.map { it.messageMetaId })

                // Verify all 5 cascading FK child tables survived intact without data loss.
                val smsEnv = vaultTrashDao.getArchivedSms(3L)
                assertNotNull(smsEnv)
                assertEquals("Preserved vault body", smsEnv!!.body)

                val mmsPdu = vaultTrashDao.getArchivedMmsPdu(4L)
                assertNotNull(mmsPdu)
                assertEquals(9002L, mmsPdu!!.originalPduId)

                val mmsAddrs = vaultTrashDao.getArchivedMmsAddrs(4L)
                assertEquals(1, mmsAddrs.size)
                assertEquals("+919820144121", mmsAddrs.single().address)

                val mmsParts = vaultTrashDao.getArchivedMmsParts(4L)
                assertEquals(1, mmsParts.size)
                assertEquals("Preserved MMS text", mmsParts.single().textContent)

                val tombstones = vaultTrashDao.getAllSuppressionTombstones()
                assertEquals(1, tombstones.size)
                assertEquals("fp-vault-1", tombstones.single().envelopeFingerprint)

                // Verify EXPLAIN QUERY PLAN on migrated DB uses NOCASE index_message_meta_storage_state_address.
                val plan =
                    explainQueryPlan(
                        migratedDb.openHelper.readableDatabase,
                        BoundedMessageQueryDao.GET_PROVIDER_BACKED_BY_ADDRESS_SQL
                            .replace(":address", "'ad-hdfcbk-t'"),
                    )
                assertTrue(
                    "Expected index_message_meta_storage_state_address on migrated DB, got: $plan",
                    plan.contains("index_message_meta_storage_state_address"),
                )
                assertFalse(
                    "Must not scan index_message_meta_storage_state_timestamp_millis, got: $plan",
                    plan.contains("index_message_meta_storage_state_timestamp_millis"),
                )
            } finally {
                migratedDb.close()
                context.deleteDatabase(dbName)
            }
        }

    @Test
    fun `CompiledBlockRuleSet hash-indexes exact SENDER and HEADER rules with exact normalization semantics`() {
        val rules =
            buildList {
                // Seed 300 non-matching SENDER and HEADER rules first to exercise hash-indexed lookups.
                for (i in 1..150) {
                    add(rule("s-noise-$i", BlockRuleType.SENDER.name, "+91900000${i.toString().padStart(4, '0')}"))
                    add(rule("h-noise-$i", BlockRuleType.HEADER.name, "VM-NOIS${i.toString().padStart(2, '0')}-P"))
                }
                add(rule("s-phone", BlockRuleType.SENDER.name, "+91 98201-44120"))
                add(rule("s-alpha", BlockRuleType.SENDER.name, "promo-desk"))
                add(rule("h-code", BlockRuleType.HEADER.name, "hdfcbk"))
                add(rule("h-full-trai", BlockRuleType.HEADER.name, "ax-icicib-p"))
                add(rule("h-dash", BlockRuleType.HEADER.name, "MY-ALERT"))
            }

        val compiled = BlockRuleMatcher.compileRules(rules)
        assertEquals(rules.size, compiled.size)
        assertTrue(compiled.senderByCompact.isNotEmpty())
        assertTrue(compiled.headerByNormalizedPattern.isNotEmpty())
        assertTrue(compiled.nonIndexedRules.isEmpty())

        // SENDER: canonical phone normalization & compact matching
        assertEquals("s-phone", BlockRuleMatcher.findMatchingRule(compiled, "9820144120")?.ruleId)
        assertEquals("s-phone", BlockRuleMatcher.findMatchingRule(compiled, "+919820144120")?.ruleId)
        assertEquals("s-phone", BlockRuleMatcher.findMatchingRule(compiled, "+91 98201 44120")?.ruleId)
        assertEquals("s-alpha", BlockRuleMatcher.findMatchingRule(compiled, "PROMO DESK")?.ruleId)

        // HEADER: TRAI principal entity code, full TRAI header cross-prefix code, and compact header
        assertEquals("h-code", BlockRuleMatcher.findMatchingRule(compiled, "VM-HDFCBK-S")?.ruleId)
        assertEquals("h-code", BlockRuleMatcher.findMatchingRule(compiled, "ad-hdfcbk-t")?.ruleId)
        assertEquals("h-full-trai", BlockRuleMatcher.findMatchingRule(compiled, "VM-ICICIB-S")?.ruleId)
        assertEquals("h-dash", BlockRuleMatcher.findMatchingRule(compiled, "my alert")?.ruleId)

        // Non-matching sender returns null
        assertNull(BlockRuleMatcher.findMatchingRule(compiled, "+919999999999", "Hello"))
        assertNull(BlockRuleMatcher.findMatchingRule(compiled, "VM-OTHERB-S", "Hello"))
        assertNull(BlockRuleMatcher.findMatchingRule(compiled, "", "Hello"))
        assertNull(BlockRuleMatcher.findMatchingRule(compiled, null, "Hello"))
    }

    @Test
    @Suppress("LongMethod")
    fun `CompiledBlockRuleSet preserves exact first-match precedence parity with linear evaluation across all rule types`() {
        val rSender1 = rule("r-sender-1", BlockRuleType.SENDER.name, "+919820144120")
        val rSender2 = rule("r-sender-2", BlockRuleType.SENDER.name, "9820144120")
        val rHeader1 = rule("r-header-1", BlockRuleType.HEADER.name, "HDFCBK")
        val rHeader2 = rule("r-header-2", BlockRuleType.HEADER.name, "VM-HDFCBK-S")
        val rPrefix = rule("r-prefix", BlockRuleType.PREFIX.name, "+919820")
        val rKeyword = rule("r-keyword", BlockRuleType.KEYWORD.name, "instant loan")
        val rWildcard = rule("r-wildcard", "WILDCARD", "98201????0")
        val rNonNumeric = rule("r-non-numeric", "NON_NUMERIC", BlockRuleMatcher.NON_NUMERIC_PATTERN)
        val rIntl = rule("r-intl", "INTERNATIONAL_PREFIX", "+44")
        val rSenderUk = rule("r-sender-uk", BlockRuleType.SENDER.name, "+447700900123")

        val rulePermutations =
            listOf(
                listOf(rPrefix, rSender1, rSender2, rKeyword, rHeader1, rHeader2, rWildcard, rNonNumeric, rIntl, rSenderUk),
                listOf(rSender2, rPrefix, rWildcard, rHeader2, rHeader1, rNonNumeric, rKeyword, rSenderUk, rIntl),
                listOf(rKeyword, rNonNumeric, rHeader1, rSender1, rPrefix, rIntl, rSenderUk, rWildcard),
                listOf(rIntl, rSenderUk, rWildcard, rSender1, rNonNumeric, rHeader2, rHeader1, rKeyword),
            )

        val testMessages =
            listOf(
                "+91 98201 44120" to "Regular message",
                "+91 98201 44120" to "Apply for instant loan today",
                "9820144120" to "Plain body",
                "VM-HDFCBK-S" to "Get instant loan now",
                "AD-HDFCBK-T" to "Normal bank alert",
                "+44 7700 900123" to "Overseas instant loan",
                "+44 7700 900999" to "Overseas alert",
                "VM-OTHER-P" to "Regular promo",
                "+919111122222" to "instant loan offer",
                "+919111122222" to "Benign message",
                "" to "instant loan",
                null to "Benign",
            )

        for (rules in rulePermutations) {
            val compiled = BlockRuleMatcher.compileRules(rules)
            for ((sender, body) in testMessages) {
                val indexedWinner = BlockRuleMatcher.findMatchingRule(compiled, sender, body)?.ruleId
                val linearWinner = findMatchingRuleLinearReference(rules, sender, body)?.ruleId
                assertEquals(
                    "Mismatch for sender=$sender, body=$body, order=${rules.map { it.ruleId }}",
                    linearWinner,
                    indexedWinner,
                )
            }
        }
    }

    @Test
    fun `BlockRuleMatcher getOrCompile hits cache on unchanged lists and invalidates safely on MutableList mutations`() {
        val matcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao())
        val r1 = rule("r1", BlockRuleType.SENDER.name, "+919820144120")
        val r2 = rule("r2", BlockRuleType.HEADER.name, "HDFCBK")
        val r3 = rule("r3", BlockRuleType.KEYWORD.name, "jackpot")
        val r4 = rule("r4", BlockRuleType.SENDER.name, "+919820999999")

        // 1. Truly immutable lists (List.of and Collections.singletonList) hit O(1) identity fast path.
        val immutableList = java.util.List.of(r1, r2)
        val compiledImmutable1 = matcher.getOrCompile(immutableList)
        val compiledImmutable2 = matcher.getOrCompile(immutableList)
        assertSame(compiledImmutable1, compiledImmutable2)

        val singletonList = Collections.singletonList(r1)
        val compiledSingleton1 = matcher.getOrCompile(singletonList)
        val compiledSingleton2 = matcher.getOrCompile(singletonList)
        assertSame(compiledSingleton1, compiledSingleton2)

        // 2. MutableList (ArrayList) hits cache when unchanged, and a newly allocated equal list also hits cache.
        val mutableRules = mutableListOf(r1, r2, r3)
        val compiledMutable1 = matcher.getOrCompile(mutableRules)
        val compiledMutable2 = matcher.getOrCompile(mutableRules)
        assertSame(compiledMutable1, compiledMutable2)

        val equalCopy = ArrayList(mutableRules)
        val compiledEqualCopy = matcher.getOrCompile(equalCopy)
        assertSame(compiledMutable1, compiledEqualCopy)

        // 3. In-place MutableList.set (same size, same list instance) MUST invalidate cache.
        mutableRules[1] = r4
        val afterSet = matcher.getOrCompile(mutableRules)
        assertNotSame(compiledMutable1, afterSet)
        assertNull(matcher.findMatchingRule(mutableRules, "VM-HDFCBK-S", "Hello"))
        assertEquals("r4", matcher.findMatchingRule(mutableRules, "+919820999999", "Hello")?.ruleId)

        // 4. In-place MutableList.add MUST invalidate cache.
        mutableRules.add(r2)
        val afterAdd = matcher.getOrCompile(mutableRules)
        assertNotSame(afterSet, afterAdd)
        assertEquals("r2", matcher.findMatchingRule(mutableRules, "VM-HDFCBK-S", "Hello")?.ruleId)

        // 5. In-place MutableList.removeAt MUST invalidate cache.
        mutableRules.removeAt(0)
        val afterRemove = matcher.getOrCompile(mutableRules)
        assertNotSame(afterAdd, afterRemove)
        assertNull(matcher.findMatchingRule(mutableRules, "+919820144120", "Hello"))

        // 6. In-place MutableList.clear returns EMPTY.
        mutableRules.clear()
        val afterClear = matcher.getOrCompile(mutableRules)
        assertSame(CompiledBlockRuleSet.EMPTY, afterClear)
        assertNull(matcher.findMatchingRule(mutableRules, "+919820999999", "jackpot"))
    }

    private fun findMatchingRuleLinearReference(
        rules: List<BlockRuleEntity>,
        senderAddress: String?,
        messageBody: String?,
    ): BlockRuleEntity? {
        for (candidate in rules) {
            val singleCompiled = BlockRuleMatcher.compileRules(listOf(candidate))
            val matched = BlockRuleMatcher.findMatchingRule(singleCompiled, senderAddress, messageBody)
            if (matched != null) return matched
        }
        return null
    }

    private fun rule(
        id: String,
        type: String,
        pattern: String,
    ): BlockRuleEntity =
        BlockRuleEntity(
            ruleId = id,
            ruleType = type,
            pattern = pattern,
            normalizedPattern = pattern,
            createdAtEpochMillis = 1_766_000_000_000L,
            updatedAtEpochMillis = 1_766_000_000_000L,
        )

    private suspend fun seedPopulatedMessageMeta(count: Int) {
        val now = 1_765_500_000_000L
        val dao = db.vaultTrashDao()
        for (i in 1..count) {
            val address = "VM-BANK-${i % 10}"
            val body = "Invoice #$i paid at merchant"
            val id =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = (i % 12).toLong() + 1L,
                        address = address,
                        protocol = MessageProtocol.SMS,
                        providerMessageId = i.toLong(),
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = now + i * 1_000L,
                        isRead = true,
                        displayTitle = "Bank $i",
                        previewSummary = body,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            dao.upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = id,
                    senderAddress = address,
                    displayTitle = "Bank $i",
                    searchableBody = body,
                ),
            )
        }
    }

    private fun assertSqliteStat1Empty(sqliteDb: SupportSQLiteDatabase) {
        val hasStat1Rows =
            sqliteDb
                .query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'sqlite_stat1'")
                .use { cursor ->
                    if (!cursor.moveToFirst()) {
                        false
                    } else {
                        sqliteDb.query("SELECT COUNT(*) FROM sqlite_stat1").use { countCursor ->
                            countCursor.moveToFirst() && countCursor.getInt(0) > 0
                        }
                    }
                }
        assertFalse("Expected sqlite_stat1 to be empty before EXPLAIN QUERY PLAN", hasStat1Rows)
    }

    private fun explainQueryPlanSteps(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
    ): List<String> {
        val details = mutableListOf<String>()
        sqliteDb.query(SimpleSQLiteQuery("EXPLAIN QUERY PLAN $sql")).use { cursor ->
            val detailIndex = cursor.getColumnIndexOrThrow("detail")
            while (cursor.moveToNext()) {
                details +=
                    cursor
                        .getString(detailIndex)
                        .replace("SEARCH TABLE ", "SEARCH ")
                        .replace("SCAN TABLE ", "SCAN ")
            }
        }
        return details
    }

    private fun explainQueryPlan(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
    ): String = explainQueryPlanSteps(sqliteDb, sql).joinToString(separator = " | ")
}
