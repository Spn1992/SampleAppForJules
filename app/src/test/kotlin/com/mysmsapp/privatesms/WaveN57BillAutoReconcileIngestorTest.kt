package com.mysmsapp.privatesms

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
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
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN57BillAutoReconcileIngestorTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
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
        coordinator = buildCoordinator()
        val passbookRepo = OfflinePassbookRepository(database.passbookDao())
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

    private fun buildCoordinator(): DirectBootScheduleCoordinator {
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
}
