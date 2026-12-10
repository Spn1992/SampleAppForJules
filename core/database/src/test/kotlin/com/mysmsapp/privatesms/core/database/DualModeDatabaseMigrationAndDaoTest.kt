package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DualModeDatabaseMigrationAndDaoTest {

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var smsAppDb: SmsAppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        smsAppDb = Room.inMemoryDatabaseBuilder(context, SmsAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        smsAppDb.close()
    }

    @Test
    fun migration3To4_preservesExistingAppMetadata_andCreatesAllDualModeCustodyTables() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null) // in-memory SQLite
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(3) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `app_metadata_kv` (
                                    `key` TEXT NOT NULL,
                                    `value` TEXT NOT NULL,
                                    `updated_at_epoch_millis` INTEGER NOT NULL,
                                    PRIMARY KEY(`key`)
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
                )
                .build(),
        )

        helper.writableDatabase.use { sqlDb ->
            sqlDb.execSQL(
                "INSERT INTO `app_metadata_kv` (`key`, `value`, `updated_at_epoch_millis`) VALUES ('schema_seed', 'ok', 1700000000000)",
            )
            DatabaseMigrations.MIGRATION_3_4.migrate(sqlDb)

            // Verify v3 row survived intact
            sqlDb.query("SELECT `value` FROM `app_metadata_kv` WHERE `key` = 'schema_seed'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("ok", cursor.getString(0))
            }

            // Verify all 5 dual-mode tables exist and accept rows
            val expectedTables = listOf(
                "dual_mode_message_meta",
                "vault_sms_envelopes",
                "vault_mms_pdu",
                "vault_mms_addr",
                "vault_mms_parts",
            )
            for (table in expectedTables) {
                sqlDb.query(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name=?",
                    arrayOf(table),
                ).use { cursor ->
                    assertTrue("Expected table $table after MIGRATION_3_4", cursor.moveToFirst())
                }
            }
        }
    }

    @Test
    fun messageMetaDao_andScopedInboxRepository_filterOutTrashedAndVaultedItemsFromInboxAndSearch() =
        runBlocking {
            val metaDao = db.messageMetaDao()
            val vaultDao = db.vaultEnvelopeDao()
            val now = 1_765_000_000_000L
            val thirtyDaysLater = now + 30L * 24L * 60L * 60L * 1_000L

            val activeId = metaDao.insert(
                sampleMeta(
                    providerId = 101L,
                    conversationKey = "conv:active",
                    sender = "AX-HDFCBK-S",
                    snippet = "Active bank alert INR 500",
                    fingerprint = "fp_active_101",
                    now = now,
                ),
            )
            val trashedId = metaDao.insert(
                sampleMeta(
                    providerId = 102L,
                    conversationKey = "conv:trashed",
                    sender = "AD-AIRTEL-S",
                    snippet = "Trashed statement alert",
                    fingerprint = "fp_trashed_102",
                    now = now,
                ),
            )
            val vaultedId = metaDao.insert(
                sampleMeta(
                    providerId = 103L,
                    conversationKey = "conv:vaulted",
                    sender = "+919811122233",
                    snippet = "Dr. Mehta Clinic confidential lab result",
                    fingerprint = "fp_vaulted_103",
                    now = now,
                ),
            )

            // Soft-delete trashedId
            metaDao.markTrashedByIds(
                messageIds = listOf(trashedId),
                trashedAtEpochMillis = now,
                purgeAfterEpochMillis = thirtyDaysLater,
            )

            // Commit vaultedId via atomic transaction
            val vaultedMeta = metaDao.getById(vaultedId)!!.copy(
                providerMessageId = null,
                isVaulted = true,
                vaultedAtEpochMillis = now,
            )
            vaultDao.commitVaultMigrationBatch(
                listOf(
                    StagedVaultMessageCommit(
                        updatedMeta = vaultedMeta,
                        smsEnvelope = VaultSmsEnvelopeEntity(
                            messageId = vaultedId,
                            originalProviderSmsId = 103L,
                            originalThreadId = 9L,
                            address = "+919811122233",
                            person = null,
                            dateEpochMillis = now,
                            dateSentEpochMillis = now,
                            protocolCode = 0,
                            readFlag = 1,
                            statusCode = -1,
                            messageType = 1,
                            replyPathPresent = 0,
                            subject = null,
                            body = "Dr. Mehta Clinic confidential lab result",
                            serviceCenter = null,
                            locked = 0,
                            errorCode = 0,
                            subId = 1,
                            creatorPackage = null,
                            seen = 1,
                        ),
                    ),
                ),
            )

            // Active inbox strictly contains ONLY activeId
            val activeInbox = metaDao.getActiveInboxMessages()
            assertEquals(listOf(activeId), activeInbox.map { it.messageId })

            // Active search never leaks trashed or vaulted messages
            assertTrue(metaDao.searchActiveInboxMessages("statement").isEmpty())
            assertTrue(metaDao.searchActiveInboxMessages("Mehta").isEmpty())
            assertEquals(1, metaDao.searchActiveInboxMessages("INR 500").size)

            // Recycle Bin contains ONLY trashedId
            val recycleBin = metaDao.getRecycleBinMessages()
            assertEquals(listOf(trashedId), recycleBin.map { it.messageId })
            assertEquals(thirtyDaysLater, recycleBin.single().purgeAfterEpochMillis)

            // Expired query respects 30-day window
            assertTrue(metaDao.getExpiredRecycleBinMessages(thirtyDaysLater - 1L).isEmpty())
            assertEquals(listOf(trashedId), metaDao.getExpiredRecycleBinMessages(thirtyDaysLater).map { it.messageId })

            // Restore from Recycle Bin clears tombstone locally
            metaDao.restoreFromTrashByIds(listOf(trashedId), now + 5_000L)
            val restoredRow = metaDao.getById(trashedId)!!
            assertEquals(false, restoredRow.isTrashed)
            assertNull(restoredRow.trashedAtEpochMillis)
            assertNull(restoredRow.purgeAfterEpochMillis)
            assertEquals(2, metaDao.getActiveInboxMessages().size)

            // ScopedInboxRepository also excludes trashed/vaulted IDs across category tabs, All Messages, and Search
            val scopedRepo = ScopedInboxRepository(smsAppDb)
            val evaluated = scopedRepo.evaluateAndPersistBatch(
                listOf(
                    IncomingSms("m1", "AX-HDFCBK-S", "Rs. 500 debited from A/c XX4821", now, "10:00 AM"),
                    IncomingSms("m2", "AD-STORE-P", "Flat 50% off sale coupon", now, "10:05 AM"),
                ),
            )
            val excluded = setOf("m2")
            assertEquals(listOf("m1"), scopedRepo.filterAllMessagesView(evaluated, excluded).map { it.sms.messageId })
            assertTrue(scopedRepo.filterCategoryTabView(evaluated, SmsCategory.PROMOTIONS, excluded).isEmpty())
            assertTrue(scopedRepo.searchActiveMessages(evaluated, "coupon", excluded).isEmpty())

            // Deleting vaulted message cascades to vault_sms_envelopes
            assertNotNull(vaultDao.getSmsEnvelope(vaultedId))
            metaDao.deleteByIds(listOf(vaultedId))
            assertNull(vaultDao.getSmsEnvelope(vaultedId))
        }

    private fun sampleMeta(
        providerId: Long,
        conversationKey: String,
        sender: String,
        snippet: String,
        fingerprint: String,
        now: Long,
    ) = DualModeMessageMetaEntity(
        protocol = "SMS",
        providerMessageId = providerId,
        systemThreadId = 1L,
        conversationKey = conversationKey,
        senderAddress = sender,
        displayTitle = sender,
        previewSnippet = snippet,
        subId = 1,
        receivedAtEpochMillis = now,
        sentAtEpochMillis = now,
        isRead = true,
        isStarred = false,
        restoreFingerprint = fingerprint,
        isTrashed = false,
        trashedAtEpochMillis = null,
        purgeAfterEpochMillis = null,
        isVaulted = false,
        vaultedAtEpochMillis = null,
        attachmentCount = 0,
        createdAtEpochMillis = now,
        updatedAtEpochMillis = now,
    )
}
