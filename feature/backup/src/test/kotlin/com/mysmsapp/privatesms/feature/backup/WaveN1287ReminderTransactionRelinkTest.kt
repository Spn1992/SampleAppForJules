package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ReminderPaymentRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestorableReminderRecord
import com.mysmsapp.privatesms.feature.backup.worker.collectReminderReferencedProviderIds
import com.mysmsapp.privatesms.feature.backup.worker.enrichReminderRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1287ReminderTransactionRelinkTest {
    private lateinit var application: Application
    private lateinit var targetDb: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        targetDb =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (targetDb.isOpen) targetDb.close()
    }

    @Suppress("LongMethod")
    @Test
    fun backupFingerprintEnricher_collectsAndEnrichesReminderAndPaymentTransactionFingerprints() {
        val reminder =
            ReminderRecord(
                id = "bill-1",
                title = "BESCOM Bill",
                dueEpochMs = 1_800_100_000_000L,
                amountMinorUnits = 200_000L,
                reminderType = ReminderType.BILL.name,
                status = ReminderStatus.COMPLETED.name,
                providerName = "BESCOM",
                matchedTransactionId = "txn_sms:101",
                lastReconciledTransactionId = "txn_sms:103",
                payments =
                    listOf(
                        ReminderPaymentRecord(
                            paymentId = "pay-1",
                            amountPaise = 150_000L,
                            paidAtEpochMillis = 1_800_000_001_000L,
                            sourceType = "MANUAL",
                            linkedTransactionId = "txn_sms:101",
                            cycleEventEpochMillis = 1_800_100_000_000L,
                            createdAtEpochMillis = 1_800_000_001_000L,
                        ),
                        ReminderPaymentRecord(
                            paymentId = "pay-2",
                            amountPaise = 50_000L,
                            paidAtEpochMillis = 1_800_000_002_000L,
                            sourceType = "AUTO_RECONCILED",
                            linkedTransactionId = "txn_sms:102",
                            cycleEventEpochMillis = 1_800_100_000_000L,
                            createdAtEpochMillis = 1_800_000_002_000L,
                        ),
                    ),
            )

        val referencedSmsIds = mutableSetOf<Long>()
        val referencedMmsIds = mutableSetOf<Long>()
        collectReminderReferencedProviderIds(
            reminder = reminder,
            referencedSmsProviderIds = referencedSmsIds,
            referencedMmsProviderIds = referencedMmsIds,
        )
        assertEquals(setOf(101L, 102L, 103L), referencedSmsIds)
        assertEquals(emptySet<Long>(), referencedMmsIds)

        val fpBySmsId =
            mapOf(
                101L to "fp_sms_101",
                102L to "fp_sms_102",
                103L to "fp_sms_103",
            )
        val enriched =
            enrichReminderRecord(
                reminder = reminder,
                smsFingerprintsByProviderId = fpBySmsId,
                mmsFingerprintsByProviderId = emptyMap(),
            )
        assertEquals("fp_sms_101", enriched.matchedTransactionMessageFingerprint)
        assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, enriched.matchedTransactionProtocol)
        assertEquals("fp_sms_103", enriched.lastReconciledTransactionMessageFingerprint)
        assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, enriched.lastReconciledTransactionProtocol)
        assertEquals("fp_sms_101", enriched.payments[0].linkedTransactionMessageFingerprint)
        assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, enriched.payments[0].linkedTransactionProtocol)
        assertEquals("fp_sms_102", enriched.payments[1].linkedTransactionMessageFingerprint)
        assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, enriched.payments[1].linkedTransactionProtocol)
    }

    @Test
    @Suppress("LongMethod")
    fun crossDeviceRestore_remapsReminderAndPaymentTransactionIds_andSupportsLegacyBackups() =
        runBlocking {
            val baseTime = 1_800_000_000_000L
            val fpA = "fp_bescom_1500"
            val fpB = "fp_bescom_500"

            val rawReminder =
                ReminderRecord(
                    id = "bill-relink-1",
                    title = "BESCOM Bill",
                    dueEpochMs = baseTime + 86_400_000L,
                    amountMinorUnits = 200_000L,
                    reminderType = ReminderType.BILL.name,
                    status = ReminderStatus.COMPLETED.name,
                    providerName = "BESCOM",
                    matchedTransactionId = "txn_sms:101",
                    lastReconciledTransactionId = "txn_sms:102",
                    payments =
                        listOf(
                            ReminderPaymentRecord(
                                paymentId = "pay-relink-1",
                                amountPaise = 200_000L,
                                paidAtEpochMillis = baseTime + 1_000L,
                                sourceType = "MANUAL",
                                linkedTransactionId = "txn_sms:101",
                                cycleEventEpochMillis = baseTime + 86_400_000L,
                                createdAtEpochMillis = baseTime + 1_000L,
                            ),
                        ),
                )
            val enrichedReminder =
                enrichReminderRecord(
                    reminder = rawReminder,
                    smsFingerprintsByProviderId = mapOf(101L to fpA, 102L to fpB),
                    mmsFingerprintsByProviderId = emptyMap(),
                )

            // Legacy reminder record omitting all new nullable fingerprint/protocol fields
            val legacyReminder =
                ReminderRecord(
                    id = "bill-legacy-1",
                    title = "Legacy Bill",
                    dueEpochMs = baseTime + 86_400_000L,
                    amountMinorUnits = 99_900L,
                    reminderType = ReminderType.BILL.name,
                    status = ReminderStatus.COMPLETED.name,
                    providerName = "Airtel",
                    matchedTransactionId = "txn_sms:555",
                    lastReconciledTransactionId = "txn_sms:555",
                    payments =
                        listOf(
                            ReminderPaymentRecord(
                                paymentId = "pay-legacy-1",
                                amountPaise = 99_900L,
                                paidAtEpochMillis = baseTime + 1_000L,
                                sourceType = "MANUAL",
                                linkedTransactionId = "txn_sms:555",
                                cycleEventEpochMillis = baseTime + 86_400_000L,
                                createdAtEpochMillis = baseTime + 1_000L,
                            ),
                        ),
                )

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            // Simulate shifted provider IDs on target device: 101 -> 901, 102 -> 902
            val targetSmsByFp = mapOf(fpA to 901L, fpB to 902L)
            restoreStore.replaceRemindersWithSourceLinks(
                reminders =
                    listOf(
                        RestorableReminderRecord(enrichedReminder),
                        RestorableReminderRecord(legacyReminder),
                    ),
                resolveSmsProviderId = { fp -> targetSmsByFp[fp] },
            )

            val restoredEnriched = targetDb.reminderScheduleDao().getReminderWithSchedules("bill-relink-1")!!
            assertEquals("txn_sms:901", restoredEnriched.reminder.matchedTransactionId)
            assertEquals("txn_sms:902", restoredEnriched.reminder.lastReconciledTransactionId)
            assertEquals("txn_sms:901", restoredEnriched.payments.single().linkedTransactionId)

            val restoredLegacy = targetDb.reminderScheduleDao().getReminderWithSchedules("bill-legacy-1")!!
            assertEquals("txn_sms:555", restoredLegacy.reminder.matchedTransactionId)
            assertEquals("txn_sms:555", restoredLegacy.reminder.lastReconciledTransactionId)
            assertEquals("txn_sms:555", restoredLegacy.payments.single().linkedTransactionId)
            assertNull(legacyReminder.matchedTransactionMessageFingerprint)
        }
}
