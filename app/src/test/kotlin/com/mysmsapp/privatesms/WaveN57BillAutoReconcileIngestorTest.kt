package com.mysmsapp.privatesms

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookMergedDuplicateLinkWireRecord
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN57BillAutoReconcileIngestorTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var countingPassbookDao: BillReconcileCountingPassbookDao
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor
    private var currentTimeMillis: Long = 1_795_000_000_000L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = app,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        coordinator = buildBillReconcileCoordinator(app, database, directBootIndexStore)
        countingPassbookDao = BillReconcileCountingPassbookDao(database.passbookDao())
        val passbookRepo = OfflinePassbookRepository(countingPassbookDao)
        val ledgerEngine = PassbookLedgerEngine()
        val scopedInboxRepo =
            ScopedInboxRepository(
                database = database,
                passbookLedgerEngine = ledgerEngine,
                passbookRepository = passbookRepo,
            )
        ingestor =
            SqlCipherTelephonySmsBatchIngestor(
                scopedInboxRepository = scopedInboxRepo,
                offlinePassbookRepository = passbookRepo,
                ledgerEngine = ledgerEngine,
                scheduleCoordinator = coordinator,
                clockMillis = { currentTimeMillis },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `full Passbook rebuild and incremental delta sync auto-complete matching bill reminders and respect reopen`() =
        runTest {
            val dayMs = 24L * 60L * 60L * 1000L
            val billSmsTs = 1_795_000_000_000L // Nov 2026
            currentTimeMillis = billSmsTs + 60_000L

            // 1. Ingest a BESCOM utility bill SMS -> creates ACTIVE ReminderType.BILL reminder with armed alarm
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:501",
                        threadId = 10L,
                        senderAddress = "AD-BESCOM-S",
                        body = "BESCOM Electricity Bill of Rs. 1,840.00 for CA 99887766 is due on 25 Nov 2026.",
                        timestampEpochMs = billSmsTs,
                        formattedTime = "18 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            val createdReminders = database.reminderScheduleDao().observeNonDismissedRemindersWithSchedules().first()
            assertEquals(1, createdReminders.size)
            val billReminderId = createdReminders.single().reminder.reminderId
            assertEquals(ReminderStatus.ACTIVE.name, createdReminders.single().reminder.status)
            assertEquals(184_000L, createdReminders.single().reminder.amountPaise)
            assertTrue(directBootIndexStore.readEntries().isNotEmpty())

            // 2. Ingest settled POSTED_EXPENSE payment SMS for BESCOM and run full rebuild (initial snapshot)
            val paymentTs = billSmsTs + 2L * dayMs
            currentTimeMillis = paymentTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:502",
                        threadId = 11L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 1,840.00 debited from HDFC Bank A/c XX4821 to BESCOM BLR via UPI. " +
                                "UPI Ref 634011229901. Avl Bal: INR 42,000.00.",
                        timestampEpochMs = paymentTs,
                        formattedTime = "20 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()

            val afterFullRebuild = database.reminderScheduleDao().getReminderWithSchedules(billReminderId)?.reminder
            assertNotNull(afterFullRebuild)
            assertEquals(ReminderStatus.COMPLETED.name, afterFullRebuild?.status)
            assertNotNull(afterFullRebuild?.matchedTransactionId)
            assertEquals(0, directBootIndexStore.readEntries().size)
            val alarmManager = shadowOf(app.getSystemService(AlarmManager::class.java))
            assertEquals(0, alarmManager.scheduledAlarms.size)

            // 3. Reopen the bill reminder -> subsequent full rebuild must NOT re-close it for the same payment
            val reopenTs = paymentTs + dayMs
            coordinator.reopenReminder(billReminderId, nowEpochMillis = reopenTs)
            val afterReopen = database.reminderScheduleDao().getReminderWithSchedules(billReminderId)?.reminder
            assertEquals(ReminderStatus.ACTIVE.name, afterReopen?.status)
            assertNull(afterReopen?.matchedTransactionId)

            currentTimeMillis = reopenTs + 60_000L
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)
            val afterSecondSync = database.reminderScheduleDao().getReminderWithSchedules(billReminderId)?.reminder
            assertEquals(ReminderStatus.ACTIVE.name, afterSecondSync?.status)
            assertNull(afterSecondSync?.matchedTransactionId)

            // 4. Incremental delta sync auto-completes a second bill (Airtel Postpaid)
            val secondBillTs = reopenTs + dayMs
            currentTimeMillis = secondBillTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:503",
                        threadId = 12L,
                        senderAddress = "AD-AIRTEL-S",
                        body = "Airtel Postpaid Bill of Rs. 799.00 is due on 30 Nov 2026.",
                        timestampEpochMs = secondBillTs,
                        formattedTime = "22 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            val airtelBill =
                database
                    .reminderScheduleDao()
                    .observeNonDismissedRemindersWithSchedules()
                    .first()
                    .first { it.reminder.providerName == "Airtel" }
                    .reminder
            assertEquals(ReminderStatus.ACTIVE.name, airtelBill.status)

            val airtelPaymentTs = secondBillTs + dayMs
            currentTimeMillis = airtelPaymentTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:504",
                        threadId = 11L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 799.00 debited from HDFC Bank A/c XX4821 to Airtel Postpaid via UPI. " +
                                "UPI Ref 634011229902. Avl Bal: INR 41,201.00.",
                        timestampEpochMs = airtelPaymentTs,
                        formattedTime = "23 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()

            val airtelAfterDelta = database.reminderScheduleDao().getReminderWithSchedules(airtelBill.reminderId)?.reminder
            assertEquals(ReminderStatus.COMPLETED.name, airtelAfterDelta?.status)
            assertNotNull(airtelAfterDelta?.matchedTransactionId)
        }

    @Test
    @Suppress("LongMethod")
    fun `reconcilePaidBillReminders batches SMS timestamp lookups across full rebuild and delta sync`() =
        runTest {
            val dayMs = 24L * 60L * 60L * 1000L
            val baseTs = 1_795_000_000_000L
            val billDueTs = baseTs + 7L * dayMs

            // B = 10 open bills -> full rebuild makes 0 getSmsById calls and 1 getSmsByIdsChunk call
            seedOpenBillReminders(count = 10, startMsgId = 1_000L, billSmsTs = baseTs, dueTs = billDueTs)
            val firstPaymentTs = baseTs + dayMs
            currentTimeMillis = firstPaymentTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    paymentMessage(
                        smsId = "sms:9001",
                        amountDisplay = "1,001.00",
                        provider = "BESCOM",
                        upiRef = "634011220001",
                        timestampMs = firstPaymentTs,
                    ),
                ),
            )
            countingPassbookDao.resetCounters()
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)
            assertEquals(0, countingPassbookDao.getSmsByIdCalls.get())
            assertEquals(1, countingPassbookDao.getSmsByIdsChunkCalls.get())
            assertEquals(
                ReminderStatus.COMPLETED.name,
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules("bill_rem_1000")
                    ?.reminder
                    ?.status,
            )

            // B = 100 open bills (9 remaining + 91 new) -> incremental delta sync makes 0 getSmsById and 1 chunk call
            seedOpenBillReminders(count = 91, startMsgId = 1_010L, billSmsTs = baseTs, dueTs = billDueTs)
            val secondPaymentTs = firstPaymentTs + dayMs
            currentTimeMillis = secondPaymentTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    paymentMessage(
                        smsId = "sms:9002",
                        amountDisplay = "1,011.00",
                        provider = "BESCOM",
                        upiRef = "634011220002",
                        timestampMs = secondPaymentTs,
                    ),
                ),
            )
            countingPassbookDao.resetCounters()
            ingestor.finalizePassbookSnapshot()
            assertEquals(0, countingPassbookDao.getSmsByIdCalls.get())
            assertEquals(1, countingPassbookDao.getSmsByIdsChunkCalls.get())
            assertEquals(
                ReminderStatus.COMPLETED.name,
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules("bill_rem_1010")
                    ?.reminder
                    ?.status,
            )

            // B = 600 open bills (99 remaining + 501 new) -> full rebuild & delta sync make 0 getSmsById and 2 chunk calls
            seedOpenBillReminders(count = 501, startMsgId = 1_101L, billSmsTs = baseTs, dueTs = billDueTs)
            val thirdPaymentTs = secondPaymentTs + dayMs
            currentTimeMillis = thirdPaymentTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    paymentMessage(
                        smsId = "sms:9003",
                        amountDisplay = "1,102.00",
                        provider = "BESCOM",
                        upiRef = "634011220003",
                        timestampMs = thirdPaymentTs,
                    ),
                ),
            )
            countingPassbookDao.resetCounters()
            ingestor.finalizePassbookSnapshot()
            assertEquals(0, countingPassbookDao.getSmsByIdCalls.get())
            assertEquals(2, countingPassbookDao.getSmsByIdsChunkCalls.get())
            assertEquals(
                ReminderStatus.COMPLETED.name,
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules("bill_rem_1101")
                    ?.reminder
                    ?.status,
            )

            // Full rebuild with 599 open bills also uses ceil(599 / 500) = 2 chunk calls and 0 single-row lookups
            countingPassbookDao.resetCounters()
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)
            assertEquals(0, countingPassbookDao.getSmsByIdCalls.get())
            assertEquals(2, countingPassbookDao.getSmsByIdsChunkCalls.get())
        }

    @Test
    @Suppress("LongMethod")
    fun `reconcilePaidBillReminders handles null, non-positive, and missing source SMS rows with createdAt fallback`() =
        runTest {
            val dayMs = 24L * 60L * 60L * 1000L
            val baseTs = 1_795_000_000_000L
            val dueTs = baseTs + 7L * dayMs

            // Seed reminders with null, 0, and negative sourceMessageId -> should skip getSmsByIdsChunk completely
            database.reminderScheduleDao().upsertReminders(
                listOf(
                    ReminderEntity(
                        reminderId = "bill_null_src",
                        sourceMessageId = null,
                        reminderType = ReminderType.BILL.name,
                        title = "BESCOM Bill",
                        providerName = "BESCOM",
                        eventEpochMillis = dueTs,
                        amountPaise = 250_000L,
                        referenceCode = null,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = baseTs,
                        updatedAtEpochMillis = baseTs,
                    ),
                    ReminderEntity(
                        reminderId = "bill_zero_src",
                        sourceMessageId = 0L,
                        reminderType = ReminderType.BILL.name,
                        title = "Airtel Bill",
                        providerName = "Airtel",
                        eventEpochMillis = dueTs,
                        amountPaise = 350_000L,
                        referenceCode = null,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = baseTs,
                        updatedAtEpochMillis = baseTs,
                    ),
                    ReminderEntity(
                        reminderId = "bill_neg_src",
                        sourceMessageId = -5L,
                        reminderType = ReminderType.BILL.name,
                        title = "Jio Bill",
                        providerName = "Jio",
                        eventEpochMillis = dueTs,
                        amountPaise = 450_000L,
                        referenceCode = null,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = baseTs,
                        updatedAtEpochMillis = baseTs,
                    ),
                ),
            )

            val paymentTs = baseTs + dayMs
            currentTimeMillis = paymentTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    paymentMessage(
                        smsId = "sms:9101",
                        amountDisplay = "2,500.00",
                        provider = "BESCOM",
                        upiRef = "634011229101",
                        timestampMs = paymentTs,
                    ),
                ),
            )
            countingPassbookDao.resetCounters()
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)
            assertEquals(0, countingPassbookDao.getSmsByIdCalls.get())
            assertEquals(0, countingPassbookDao.getSmsByIdsChunkCalls.get())
            assertEquals(
                ReminderStatus.COMPLETED.name,
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules("bill_null_src")
                    ?.reminder
                    ?.status,
            )

            // Seed reminder with positive sourceMessageId whose SMS row is missing -> falls back to createdAtEpochMillis
            database.reminderScheduleDao().upsertReminder(
                ReminderEntity(
                    reminderId = "bill_missing_sms",
                    sourceMessageId = 777_777L,
                    reminderType = ReminderType.BILL.name,
                    title = "BESCOM Bill",
                    providerName = "BESCOM",
                    eventEpochMillis = dueTs,
                    amountPaise = 550_000L,
                    referenceCode = null,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = baseTs,
                    updatedAtEpochMillis = baseTs,
                ),
            )
            val secondPaymentTs = paymentTs + dayMs
            currentTimeMillis = secondPaymentTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    paymentMessage(
                        smsId = "sms:9102",
                        amountDisplay = "5,500.00",
                        provider = "BESCOM",
                        upiRef = "634011229102",
                        timestampMs = secondPaymentTs,
                    ),
                ),
            )
            countingPassbookDao.resetCounters()
            ingestor.finalizePassbookSnapshot()
            assertEquals(0, countingPassbookDao.getSmsByIdCalls.get())
            assertEquals(1, countingPassbookDao.getSmsByIdsChunkCalls.get())
            assertEquals(
                ReminderStatus.COMPLETED.name,
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules("bill_missing_sms")
                    ?.reminder
                    ?.status,
            )
        }

    private suspend fun seedOpenBillReminders(
        count: Int,
        startMsgId: Long,
        billSmsTs: Long,
        dueTs: Long,
    ) {
        val messages = ArrayList<SmsMessageMetaEntity>(count)
        val reminders = ArrayList<ReminderEntity>(count)
        for (i in 0 until count) {
            val msgId = startMsgId + i
            val amountRupees = msgId + 1L
            messages.add(
                SmsMessageMetaEntity(
                    smsId = "sms:$msgId",
                    senderAddress = "AD-BESCOM-S",
                    previewBody = "BESCOM Electricity Bill of Rs. $amountRupees.00 is due soon.",
                    timestampEpochMillis = billSmsTs,
                    simSlot = 0,
                    category = "PERSONAL",
                    createdAt = billSmsTs,
                    updatedAt = billSmsTs,
                ),
            )
            reminders.add(
                ReminderEntity(
                    reminderId = "bill_rem_$msgId",
                    sourceMessageId = msgId,
                    reminderType = ReminderType.BILL.name,
                    title = "BESCOM Electricity Bill",
                    providerName = "BESCOM",
                    eventEpochMillis = dueTs,
                    amountPaise = amountRupees * 100L,
                    referenceCode = null,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = billSmsTs + 3_600_000L,
                    updatedAtEpochMillis = billSmsTs + 3_600_000L,
                ),
            )
        }
        database.passbookDao().upsertSmsMessages(messages)
        database.reminderScheduleDao().upsertReminders(reminders)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1378BillAutoReconcileVisibilityGuardsTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var countingPassbookDao: BillReconcileCountingPassbookDao
    private lateinit var passbookRepo: OfflinePassbookRepository
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor
    private var currentTimeMillis: Long = 1_795_000_000_000L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = app,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        coordinator = buildBillReconcileCoordinator(app, database, directBootIndexStore)
        countingPassbookDao = BillReconcileCountingPassbookDao(database.passbookDao())
        passbookRepo = OfflinePassbookRepository(countingPassbookDao)
        val ledgerEngine = PassbookLedgerEngine()
        val scopedInboxRepo =
            ScopedInboxRepository(
                database = database,
                passbookLedgerEngine = ledgerEngine,
                passbookRepository = passbookRepo,
            )
        ingestor =
            SqlCipherTelephonySmsBatchIngestor(
                scopedInboxRepository = scopedInboxRepo,
                offlinePassbookRepository = passbookRepo,
                ledgerEngine = ledgerEngine,
                scheduleCoordinator = coordinator,
                clockMillis = { currentTimeMillis },
                appMetadataDao = database.appMetadataDao(),
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `hidden account debits do not auto-reconcile on full rebuild or delta sync and skip SMS lookups`() =
        runTest {
            val dayMs = 24L * 60L * 60L * 1000L
            val billSmsTs = 1_795_000_000_000L
            val dueTs = billSmsTs + 7L * dayMs

            // Seed a baseline transaction on HDFC XX4821 so we know its exact persisted accountId.
            currentTimeMillis = billSmsTs - dayMs
            ingestor.ingestBatch(
                listOf(
                    paymentMessage(
                        smsId = "sms:7100",
                        amountDisplay = "250.00",
                        provider = "Swiggy",
                        upiRef = "634011227100",
                        timestampMs = billSmsTs - dayMs,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()
            val hiddenAccountId = passbookRepo.getAccountsSnapshot().single().accountId
            seedHiddenAccounts(setOf(hiddenAccountId), nowMs = billSmsTs)

            // Seed open BESCOM bill reminder with source SMS row.
            seedSingleOpenBill(reminderId = "hidden_bill_1", msgId = 7_101L, billSmsTs = billSmsTs, dueTs = dueTs)

            // Full rebuild with matching debit in the hidden account -> must not reconcile and must skip SMS lookups.
            val fullPaymentTs = billSmsTs + dayMs
            currentTimeMillis = fullPaymentTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    paymentMessage(
                        smsId = "sms:7102",
                        amountDisplay = "1,840.00",
                        provider = "BESCOM",
                        upiRef = "634011227102",
                        timestampMs = fullPaymentTs,
                    ),
                ),
            )
            countingPassbookDao.resetCounters()
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)
            assertEquals(0, countingPassbookDao.getSmsByIdsChunkCalls.get())
            val afterFull = database.reminderScheduleDao().getReminderWithSchedules("hidden_bill_1")?.reminder
            assertEquals(ReminderStatus.ACTIVE.name, afterFull?.status)
            assertNull(afterFull?.matchedTransactionId)

            // Incremental delta sync with another matching debit in the hidden account -> still excluded & skips lookups.
            val deltaPaymentTs = fullPaymentTs + dayMs
            currentTimeMillis = deltaPaymentTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    paymentMessage(
                        smsId = "sms:7103",
                        amountDisplay = "1,840.00",
                        provider = "BESCOM",
                        upiRef = "634011227103",
                        timestampMs = deltaPaymentTs,
                    ),
                ),
            )
            countingPassbookDao.resetCounters()
            ingestor.finalizePassbookSnapshot()
            assertEquals(0, countingPassbookDao.getSmsByIdsChunkCalls.get())
            val afterDelta = database.reminderScheduleDao().getReminderWithSchedules("hidden_bill_1")?.reminder
            assertEquals(ReminderStatus.ACTIVE.name, afterDelta?.status)
            assertNull(afterDelta?.matchedTransactionId)
        }

    @Test
    fun `merged-duplicate dropped transaction IDs do not auto-reconcile on full rebuild or delta sync`() =
        runTest {
            val dayMs = 24L * 60L * 60L * 1000L
            val billSmsTs = 1_795_000_000_000L
            seedSingleOpenBill(reminderId = "dup_bill_1", msgId = 7_201L, billSmsTs = billSmsTs, dueTs = billSmsTs + 7L * dayMs)
            seedMergedDuplicateLinks(
                links =
                    listOf(
                        PassbookMergedDuplicateLinkWireRecord("txn_kept_primary_1", "txn_sms:7202", billSmsTs),
                        PassbookMergedDuplicateLinkWireRecord("txn_kept_primary_2", "txn_sms:7203", billSmsTs),
                    ),
                nowMs = billSmsTs,
            )

            // Full rebuild where the only transaction is dropped -> must not reconcile and must skip SMS lookups.
            val fullPaymentTs = billSmsTs + dayMs
            ingestSinglePaymentAndSync(
                smsId = "sms:7202",
                upiRef = "634011227202",
                paymentTs = fullPaymentTs,
                forceFullRebuild = true,
            )
            assertEquals(0, countingPassbookDao.getSmsByIdsChunkCalls.get())
            val afterFull = database.reminderScheduleDao().getReminderWithSchedules("dup_bill_1")?.reminder
            assertEquals(ReminderStatus.ACTIVE.name, afterFull?.status)
            assertNull(afterFull?.matchedTransactionId)

            // Incremental delta sync where the newly added transaction is dropped -> must not reconcile & skips lookups.
            ingestSinglePaymentAndSync(
                smsId = "sms:7203",
                upiRef = "634011227203",
                paymentTs = fullPaymentTs + dayMs,
                forceFullRebuild = false,
            )
            assertEquals(0, countingPassbookDao.getSmsByIdsChunkCalls.get())
            val afterDelta = database.reminderScheduleDao().getReminderWithSchedules("dup_bill_1")?.reminder
            assertEquals(ReminderStatus.ACTIVE.name, afterDelta?.status)
            assertNull(afterDelta?.matchedTransactionId)
        }

    private suspend fun ingestSinglePaymentAndSync(
        smsId: String,
        upiRef: String,
        paymentTs: Long,
        forceFullRebuild: Boolean,
    ) {
        currentTimeMillis = paymentTs + 60_000L
        ingestor.ingestBatch(
            listOf(
                paymentMessage(
                    smsId = smsId,
                    amountDisplay = "1,840.00",
                    provider = "BESCOM",
                    upiRef = upiRef,
                    timestampMs = paymentTs,
                ),
            ),
        )
        countingPassbookDao.resetCounters()
        if (forceFullRebuild) {
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)
        } else {
            ingestor.finalizePassbookSnapshot()
        }
    }

    @Test
    fun `visible non-dropped primary INR transaction reconciles open bill while dropped duplicate is ignored`() =
        runTest {
            val dayMs = 24L * 60L * 60L * 1000L
            val billSmsTs = 1_795_000_000_000L
            val dueTs = billSmsTs + 7L * dayMs

            seedSingleOpenBill(reminderId = "primary_bill_1", msgId = 7_301L, billSmsTs = billSmsTs, dueTs = dueTs)
            seedMergedDuplicateLinks(
                links =
                    listOf(
                        PassbookMergedDuplicateLinkWireRecord(
                            keptTransactionId = "txn_sms:7303",
                            droppedTransactionId = "txn_sms:7302",
                            mergedAtEpochMillis = billSmsTs,
                        ),
                    ),
                nowMs = billSmsTs,
            )

            val paymentTs = billSmsTs + dayMs
            currentTimeMillis = paymentTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    paymentMessage(
                        smsId = "sms:7302",
                        amountDisplay = "1,840.00",
                        provider = "BESCOM",
                        upiRef = "634011227302",
                        timestampMs = paymentTs,
                    ),
                    paymentMessage(
                        smsId = "sms:7303",
                        amountDisplay = "1,840.00",
                        provider = "BESCOM",
                        upiRef = "634011227303",
                        timestampMs = paymentTs + 1_000L,
                    ),
                ),
            )
            countingPassbookDao.resetCounters()
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)

            assertEquals(1, countingPassbookDao.getSmsByIdsChunkCalls.get())
            val reconciled = database.reminderScheduleDao().getReminderWithSchedules("primary_bill_1")?.reminder
            assertEquals(ReminderStatus.COMPLETED.name, reconciled?.status)
            assertEquals("txn_sms:7303", reconciled?.matchedTransactionId)
        }

    private suspend fun seedSingleOpenBill(
        reminderId: String,
        msgId: Long,
        billSmsTs: Long,
        dueTs: Long,
    ) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms:$msgId",
                    senderAddress = "AD-BESCOM-S",
                    previewBody = "BESCOM Electricity Bill of Rs. 1,840.00 is due soon.",
                    timestampEpochMillis = billSmsTs,
                    simSlot = 0,
                    category = "PERSONAL",
                    createdAt = billSmsTs,
                    updatedAt = billSmsTs,
                ),
            ),
        )
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = reminderId,
                sourceMessageId = msgId,
                reminderType = ReminderType.BILL.name,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                eventEpochMillis = dueTs,
                amountPaise = 184_000L,
                referenceCode = null,
                status = ReminderStatus.ACTIVE.name,
                createdAtEpochMillis = billSmsTs + 3_600_000L,
                updatedAtEpochMillis = billSmsTs + 3_600_000L,
            ),
        )
    }

    private suspend fun seedHiddenAccounts(
        hiddenAccountIds: Set<String>,
        nowMs: Long,
    ) {
        database.appMetadataDao().upsert(
            AppMetadataEntity(
                metadataKey = "passbook_local_hidden_account_ids_json",
                metadataValue = PassbookLocalMetadataJsonCodec.encodeHiddenAccountIds(hiddenAccountIds),
                createdAtEpochMillis = nowMs,
                updatedAtEpochMillis = nowMs,
            ),
        )
    }

    private suspend fun seedMergedDuplicateLinks(
        links: List<PassbookMergedDuplicateLinkWireRecord>,
        nowMs: Long,
    ) {
        database.appMetadataDao().upsert(
            AppMetadataEntity(
                metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_MERGED_DUPLICATE_LINKS,
                metadataValue = PassbookLocalMetadataJsonCodec.encodeMergedDuplicateLinks(links),
                createdAtEpochMillis = nowMs,
                updatedAtEpochMillis = nowMs,
            ),
        )
    }
}

private fun paymentMessage(
    smsId: String,
    amountDisplay: String,
    provider: String,
    upiRef: String,
    timestampMs: Long,
): IngestedTelephonyMessage =
    IngestedTelephonyMessage(
        smsId = smsId,
        threadId = 11L,
        senderAddress = "AX-HDFCBK-S",
        body =
            "INR $amountDisplay debited from HDFC Bank A/c XX4821 to $provider via UPI. " +
                "UPI Ref $upiRef. Avl Bal: INR 42,000.00.",
        timestampEpochMs = timestampMs,
        formattedTime = "20 Nov",
        simSlot = 0,
        isMms = false,
    )

private class BillReconcileCountingPassbookDao(
    private val delegate: PassbookDao,
) : PassbookDao by delegate {
    val getSmsByIdCalls = AtomicInteger(0)
    val getSmsByIdsChunkCalls = AtomicInteger(0)

    fun resetCounters() {
        getSmsByIdCalls.set(0)
        getSmsByIdsChunkCalls.set(0)
    }

    override suspend fun getSmsById(smsId: String): SmsMessageMetaEntity? {
        getSmsByIdCalls.incrementAndGet()
        return delegate.getSmsById(smsId)
    }

    override suspend fun getSmsByIds(smsIds: List<String>): List<SmsMessageMetaEntity> = super.getSmsByIds(smsIds)

    override suspend fun getSmsByIdsChunk(smsIds: List<String>): List<SmsMessageMetaEntity> {
        getSmsByIdsChunkCalls.incrementAndGet()
        return delegate.getSmsByIdsChunk(smsIds)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun buildBillReconcileCoordinator(
    app: Application,
    database: PrivateSmsDatabase,
    directBootIndexStore: DirectBootTriggerIndexStore,
): DirectBootScheduleCoordinator {
    val dispatcher = UnconfinedTestDispatcher()
    val notificationHelper = ScheduleNotificationHelper(app)
    val exactAlarmCapability =
        object : ExactAlarmCapability {
            override fun canScheduleExactAlarms(): Boolean = true

            override fun createRequestExactAlarmIntent(): Intent = Intent()
        }
    val inboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun requestDebouncedRefreshIfAuthorized() = Unit
        }
    lateinit var coordinatorRef: DirectBootScheduleCoordinator
    val radioDispatcher =
        ScheduledSmsRadioDispatcher(
            context = app,
            ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            smsRadioTransport =
                object : SmsRadioTransport {
                    override fun sendSinglePart(
                        subId: Int?,
                        recipientAddress: String,
                        text: String,
                        sentIntent: PendingIntent,
                    ) = Unit

                    override fun sendMultipart(
                        subId: Int?,
                        recipientAddress: String,
                        parts: List<String>,
                        sentIntents: List<PendingIntent>,
                    ) = Unit
                },
            providerStore = TelephonySmsProviderStore(app, inboxSorter),
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = app.packageName
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
            coordinatorProvider = Provider { coordinatorRef },
            ioDispatcher = dispatcher,
        )
    coordinatorRef =
        DirectBootScheduleCoordinator(
            context = app,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            userUnlockedChecker =
                object : UserUnlockedChecker {
                    override fun isUserUnlocked(): Boolean = true
                },
            fallbackWorkScheduler =
                object : FallbackWorkScheduler {
                    override fun scheduleInexactFallbackWork(
                        uniqueKey: String,
                        delayMillis: Long,
                    ) = Unit

                    override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                },
            reminderDaoProvider = Provider { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { radioDispatcher },
            ioDispatcher = dispatcher,
            zoneIdProvider = { ZoneId.of("UTC") },
        )
    return coordinatorRef
}
