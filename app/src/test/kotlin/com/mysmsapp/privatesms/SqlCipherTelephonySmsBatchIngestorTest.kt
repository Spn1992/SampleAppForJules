package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmsAppDatabase
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.rupeevault.privatesms.core.database.OfflinePassbookRepository
import com.rupeevault.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SqlCipherTelephonySmsBatchIngestorTest {

    private lateinit var smsAppDb: SmsAppDatabase
    private lateinit var passbookDb: PrivateSmsDatabase
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        smsAppDb = Room.inMemoryDatabaseBuilder(context, SmsAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        passbookDb = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        offlinePassbookRepository = OfflinePassbookRepository(passbookDb.passbookDao())
        ingestor = SqlCipherTelephonySmsBatchIngestor(
            scopedInboxRepository = ScopedInboxRepository(smsAppDb),
            offlinePassbookRepository = offlinePassbookRepository,
        )
    }

    @After
    fun tearDown() {
        smsAppDb.close()
        passbookDb.close()
    }

    @Test
    fun `non-financial SMS skips Passbook recomputation while financial SMS and financial deletions recompute derived tables`() =
        runTest {
            val nowMs = 1_763_100_000_000L

            // 1. Ingest personal non-financial SMS -> finalizePassbookSnapshot should skip recompute
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:1",
                        threadId = 10L,
                        senderAddress = "+919876543210",
                        body = "Hey, are we still on for lunch?",
                        timestampEpochMs = nowMs - 20_000L,
                        formattedTime = "Now",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()
            assertEquals(1, offlinePassbookRepository.getAllMessagesSnapshot().size)
            assertTrue(passbookDb.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getAccountsSnapshot().isEmpty())

            // 2. Ingest financial SMS -> marks Passbook dirty and populates transactions + accounts
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:2",
                        threadId = 20L,
                        senderAddress = "AX-HDFCBK-S",
                        body = "INR 1,450.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. UPI Ref 634011223344. Avl Bal: INR 42,810.50.",
                        timestampEpochMs = nowMs - 10_000L,
                        formattedTime = "Now",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()
            assertEquals(1, passbookDb.passbookDao().getTransactionsSnapshot().size)
            assertEquals(1, passbookDb.passbookDao().getAccountsSnapshot().size)

            // 3. Reconcile external deletion of sms:2 -> clears transactions & orphaned accounts
            val pruned = ingestor.reconcileDeletedTelephonyIds(pageSize = 250) { chunk ->
                chunk.filter { it == "sms:1" }.toSet()
            }
            assertEquals(1, pruned)
            ingestor.finalizePassbookSnapshot()

            assertEquals(listOf("sms:1"), offlinePassbookRepository.getAllMessagesSnapshot().map { it.smsId })
            assertTrue(passbookDb.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getAccountsSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getRemindersSnapshot().isEmpty())
        }
}
