package com.mysmsapp.privatesms.core.database

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.DatabaseMasterKeyPolicy
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PrivateSmsDatabaseMigrationTest {

    @get:Rule
    val migrationHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PrivateSmsDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    fun `migrate 1 to 2 preserves v1 app_metadata and creates encrypted PDU journal, outbound queue, thread summaries, and compose drafts`() = runTest {
        val dbName = "migration_v1_to_v2_sqlcipher_test.db"

        // 1. Create v1 database and insert pre-upgrade user metadata
        migrationHelper.createDatabase(dbName, 1).apply {
            val values = ContentValues().apply {
                put("metadata_key", "sync_watermark")
                put("metadata_value", "epoch:1765000000000")
                put("created_at_epoch_millis", 1_765_000_000_000L)
                put("updated_at_epoch_millis", 1_765_000_000_500L)
            }
            insert("app_metadata", SQLiteDatabase.CONFLICT_REPLACE, values)
            close()
        }

        // 2. Run MIGRATION_1_2 + MIGRATION_2_3 and validate against exported v3 schema JSON
        val migratedSqliteDb: SupportSQLiteDatabase = migrationHelper.runMigrationsAndValidate(
            dbName,
            3,
            true,
            DatabaseMigrations.MIGRATION_1_2,
            DatabaseMigrations.MIGRATION_2_3,
        )
        migratedSqliteDb.close()

        // 3. Open upgraded database through DatabaseModule with a SQLCipher-simulating key-bound factory
        val context = ApplicationProvider.getApplicationContext<Context>()
        val keyOpened = AtomicBoolean(false)
        val fakeKeyProvider = object : DatabaseKeyProvider {
            override val policy: DatabaseMasterKeyPolicy = DatabaseMasterKeyPolicy(
                userAuthenticationRequired = false,
            )

            override fun getOrCreateDatabaseKey(): ByteArray =
                ByteArray(DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES) { (it + 7).toByte() }
        }
        val sqlCipherVerifyingFactory = SupportSQLiteOpenHelper.Factory { configuration ->
            val keyBytes = fakeKeyProvider.getOrCreateDatabaseKey()
            check(keyBytes.size == 32 && !fakeKeyProvider.policy.userAuthenticationRequired)
            keyOpened.set(true)
            FrameworkSQLiteOpenHelperFactory().create(configuration)
        }

        val roomDb = DatabaseModule.buildDatabase(
            context = context,
            keyProvider = fakeKeyProvider,
            databaseName = dbName,
            openHelperFactoryOverride = sqlCipherVerifyingFactory,
        )

        try {
            // Verify v1 app_metadata survived losslessly
            val preserved = roomDb.appMetadataDao().observeByKey("sync_watermark").first()
            assertTrue(keyOpened.get())
            assertNotNull(preserved)
            assertEquals("epoch:1765000000000", preserved?.metadataValue)

            // Verify inbound_pdu_journal insert + immediate PDU byte purge upon commit
            val rawPdu = byteArrayOf(0x07, 0x91.toByte(), 0x12, 0x34)
            val journalId = roomDb.inboundPduJournalDao().insert(
                InboundPduJournalEntity(
                    transport = JournalTransport.SMS,
                    subscriptionId = 1,
                    pduFormat = "3gpp",
                    rawPduBlob = rawPdu,
                    status = JournalEntryStatus.PENDING,
                    providerUri = null,
                    attemptCount = 0,
                    lastErrorType = null,
                    createdAtEpochMillis = 1_765_000_001_000L,
                    updatedAtEpochMillis = 1_765_000_001_000L,
                ),
            )
            assertEquals(1, roomDb.inboundPduJournalDao().observePendingCount().first())
            assertArrayEquals(rawPdu, roomDb.inboundPduJournalDao().getById(journalId)?.rawPduBlob)

            roomDb.inboundPduJournalDao().markCommittedAndPurgePdu(
                journalId = journalId,
                providerUri = "content://sms/inbox/42",
                updatedAtEpochMillis = 1_765_000_001_250L,
            )
            val committed = roomDb.inboundPduJournalDao().getById(journalId)
            assertEquals(JournalEntryStatus.COMMITTED, committed?.status)
            assertEquals("content://sms/inbox/42", committed?.providerUri)
            assertNull("Raw PDU bytes MUST be purged immediately after commit", committed?.rawPduBlob)
            assertEquals(0, roomDb.inboundPduJournalDao().observePendingCount().first())

            // Verify outbound_queue, thread_summaries, and compose_drafts CRUD
            val queueId = roomDb.outboundQueueDao().insert(
                OutboundQueueEntity(
                    destinationAddress = "+919876543210",
                    messageBody = "In a meeting, will call back.",
                    subscriptionId = 1,
                    sourceAction = "RESPOND_VIA_MESSAGE",
                    deliveryState = OutboundDeliveryState.QUEUED,
                    providerUri = null,
                    attemptCount = 0,
                    lastErrorCode = null,
                    createdAtEpochMillis = 1_765_000_002_000L,
                    updatedAtEpochMillis = 1_765_000_002_000L,
                ),
            )
            assertEquals(OutboundDeliveryState.QUEUED, roomDb.outboundQueueDao().getById(queueId)?.deliveryState)

            roomDb.threadSummaryDao().upsert(
                ThreadSummaryEntity(
                    threadId = 101L,
                    senderAddress = "VM-HDFCBK-T",
                    displayTitle = "VM-HDFCBK-T",
                    snippet = "UPI debit Rs. 2,800.00 to Indane Gas.",
                    lastMessageEpochMillis = 1_765_000_003_000L,
                    unreadCount = 1,
                    messageCount = 3,
                    transport = "SMS",
                    subscriptionId = 1,
                    category = "TRANSACTIONS",
                    traiSuffix = "T",
                    labelsCsv = "Banking",
                    isOtp = false,
                    isStarred = false,
                    mmsDownloadState = MmsDownloadState.NONE,
                    pendingMmsId = null,
                    pendingMmsContentLocation = null,
                    pendingMmsSizeBytes = 0L,
                    createdAtEpochMillis = 1_765_000_003_000L,
                    updatedAtEpochMillis = 1_765_000_003_000L,
                ),
            )
            assertEquals(1, roomDb.threadSummaryDao().observeAllThreads().first().size)

            val draftId = roomDb.composeDraftDao().insertOrReplace(
                ComposeDraftEntity(
                    recipientKey = "1909",
                    recipientsRaw = "1909",
                    bodyText = "Spam Promo, +911409999999, 07/12/26",
                    scheme = "smsto",
                    subscriptionId = -1,
                    createdAtEpochMillis = 1_765_000_004_000L,
                    updatedAtEpochMillis = 1_765_000_004_000L,
                ),
            )
            assertEquals("1909", roomDb.composeDraftDao().getById(draftId)?.recipientsRaw)
        } finally {
            roomDb.close()
        }
    }
}
