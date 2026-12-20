package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.enrichFinanceRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrossDeviceFinanceAndMmsRestoreTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun financeTransactions_enrichAndRelinkCrossDevice_dedupCollisions_andSkipLegacyStubs() =
        runBlocking {
            val store = createRestoreStore()
            val matchedFp = smsInboxFingerprint("HDFCBK", 1_765_000_010_000L, "INR 500 debited at Swiggy")
            val unmatchedFp = smsInboxFingerprint("ICICIB", 1_765_000_020_000L, "INR 900 debited at Amazon")
            val enrichedEnvelope =
                enrichFinanceRecord(
                    finance = sampleFinance("txn_sms:42", "sms:42", "Swiggy", 50_000L, 1_765_000_010_000L),
                    smsFingerprintsByProviderId = mapOf(42L to matchedFp),
                    mmsFingerprintsByProviderId = emptyMap(),
                )
            assertEquals(matchedFp, enrichedEnvelope.sourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, enrichedEnvelope.protocol)

            // Pre-seed target-device transaction with the remapped ID to verify collision deduplication.
            store.replaceFinanceTransactions(
                listOf(sampleFinance("txn_sms:777", "sms:777", "Existing Swiggy", 50_000L, 1_765_000_010_000L)),
            )
            val unmatchedTxn = sampleFinance("txn_sms:88", unmatchedFp, "Amazon", 90_000L, 1_765_000_020_000L, "SMS")
            val legacyStub = sampleFinance("txn_sms:99", "sms:99", "Legacy", 12_000L, 1_765_000_025_000L)
            val manualTxn = sampleFinance("txn_manual_1", "manual_1", "Cash Tea", 5_000L, 1_765_000_030_000L)
            val targetSmsByFp = mapOf(matchedFp to 777L)

            store.replaceFinanceTransactionsWithSourceLinks(
                transactions = listOf(enrichedEnvelope.record, unmatchedTxn, legacyStub, manualTxn),
                resolveSmsProviderId = { fp -> targetSmsByFp[fp] },
            )

            val persisted = database.passbookDao().getTransactionsSnapshot().associateBy { it.id }
            assertEquals(setOf("txn_sms:777", "txn_manual_1"), persisted.keys)
            assertEquals("sms:777", persisted.getValue("txn_sms:777").sourceSmsId)
            assertEquals("Swiggy", persisted.getValue("txn_sms:777").merchantDisplayName)
            assertEquals("manual_1", persisted.getValue("txn_manual_1").sourceSmsId)

            val overrideRecord =
                PassbookTransactionOverrideBackupRecord(
                    transactionId = "txn_sms:42",
                    overriddenState = null,
                    overriddenMerchantName = "Swiggy Dinner",
                    updatedAtEpochMillis = 1_765_000_010_000L,
                    sourceMessageFingerprint = matchedFp,
                    protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                )
            store.restorePassbookTransactionOverridesBatch(listOf(overrideRecord)) { fp -> targetSmsByFp[fp] }
            assertEquals(
                setOf("txn_sms:777"),
                database
                    .passbookDao()
                    .getOverridesSnapshot()
                    .map { it.transactionId }
                    .toSet(),
            )
        }

    @Test
    fun mmsOnlyThreadIndexing_resolvesMmsThreadsAndRefreshesAfterMmsInsert() =
        runBlocking {
            val mmsProvider =
                Robolectric.setupContentProvider(
                    FakeMmsThreadContentProvider::class.java,
                    Telephony.Mms.CONTENT_URI.authority,
                )
            mmsProvider.addMmsThread(mmsId = 10L, threadId = 301L, addresses = listOf("+15556667777"))
            val store = createRestoreStore(providerGateway = FakeTelephonyProviderGateway())

            store.openSmsRestoreSession().use { session ->
                assertEquals(301L, session.resolveThreadIdByNormalizedAddress("+15556667777"))
                assertEquals(null, session.resolveThreadIdByNormalizedAddress("+15558889999"))

                mmsProvider.addMmsThread(mmsId = 11L, threadId = 402L, addresses = listOf("+15558889999"))
                val mmsResult =
                    store.insertRestoredMms(
                        record =
                            MmsMessageRecord(
                                timestampEpochMs = 1_765_000_100_000L,
                                messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                                addresses = listOf(MmsAddressRecord(type = 137, address = "+15558889999")),
                                parts = listOf(MmsPartRecord(seq = 0, contentType = "text/plain", inlineText = "Hello MMS")),
                            ),
                        blobTable = emptyMap(),
                        blobSource = null,
                    )
                assertTrue(mmsResult.inserted)
                assertEquals(402L, session.resolveThreadIdByNormalizedAddress("+15558889999"))
            }
        }

    private fun createRestoreStore(providerGateway: FakeTelephonyProviderGateway? = null): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            providerGateway = providerGateway,
        )

    private fun smsInboxFingerprint(
        address: String,
        timestampEpochMs: Long,
        body: String,
    ): String =
        MessageDeduplicator.messageFingerprint(
            address = address,
            timestampEpochMs = timestampEpochMs,
            body = body,
            messageType = Telephony.Sms.MESSAGE_TYPE_INBOX,
        )

    @Suppress("LongParameterList")
    private fun sampleFinance(
        id: String,
        sourceFingerprint: String,
        merchant: String,
        amountMinorUnits: Long,
        timestampEpochMs: Long,
        protocol: String? = null,
    ): FinanceTransactionRecord =
        FinanceTransactionRecord(
            id = id,
            institution = "HDFC Bank",
            isCredit = false,
            amountMinorUnits = amountMinorUnits,
            maskedAccountLast4 = "1234",
            timestampEpochMs = timestampEpochMs,
            sourceMessageFingerprint = sourceFingerprint,
            merchantOrPayee = merchant,
            protocol = protocol,
        )
}

class FakeMmsThreadContentProvider : ContentProvider() {
    private data class MmsRow(
        val mmsId: Long,
        val threadId: Long,
        val addresses: List<String>,
    )

    private val rows = CopyOnWriteArrayList<MmsRow>()

    fun addMmsThread(
        mmsId: Long,
        threadId: Long,
        addresses: List<String>,
    ) {
        rows.add(MmsRow(mmsId = mmsId, threadId = threadId, addresses = addresses))
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val segments = uri.pathSegments
        if (segments.size == 2 && segments[1] == "addr") {
            val mmsId = segments[0].toLongOrNull()
            val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE))
            rows.firstOrNull { it.mmsId == mmsId }?.addresses?.forEach { addr ->
                cursor.addRow(arrayOf<Any?>(addr, 137))
            }
            return cursor
        }
        val cursor = MatrixCursor(arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID))
        rows.forEach { row ->
            cursor.addRow(arrayOf<Any?>(row.mmsId, row.threadId))
        }
        return cursor
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
