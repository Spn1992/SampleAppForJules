package com.mysmsapp.privatesms

import android.Manifest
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
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
class WaveN530RecurringBillWatermarkIngestorTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor
    private var currentTimeMillis: Long = 1_796_428_800_000L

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
    fun `repeated full Passbook rebuilds advance monthly weekly and daily recurring bills only once per payment`() =
        runTest {
            val dayMs = 24L * 60L * 60L * 1000L
            val billSmsTs = 1_796_428_800_000L
            val initialDueTs = billSmsTs + 10L * dayMs
            val paymentTs = billSmsTs + 5L * dayMs
            currentTimeMillis = paymentTs + 60_000L

            data class RecurringBillCase(
                val reminderId: String,
                val providerName: String,
                val merchantText: String,
                val amountPaise: Long,
                val amountText: String,
                val rule: String,
                val smsId: String,
                val rrn: String,
            )

            val cases =
                listOf(
                    RecurringBillCase(
                        reminderId = "11111111-1111-4111-8111-111111111101",
                        providerName = "Airtel",
                        merchantText = "Airtel Broadband",
                        amountPaise = 99_900L,
                        amountText = "999.00",
                        rule = ReminderRecurrenceCalculator.RULE_MONTHLY,
                        smsId = "sms:701",
                        rrn = "634011229911",
                    ),
                    RecurringBillCase(
                        reminderId = "11111111-1111-4111-8111-111111111102",
                        providerName = "ACT Fibernet",
                        merchantText = "ACT Fibernet",
                        amountPaise = 74_900L,
                        amountText = "749.00",
                        rule = ReminderRecurrenceCalculator.RULE_DAILY,
                        smsId = "sms:702",
                        rrn = "634011229912",
                    ),
                    RecurringBillCase(
                        reminderId = "11111111-1111-4111-8111-111111111103",
                        providerName = "BESCOM",
                        merchantText = "BESCOM BLR",
                        amountPaise = 45_000L,
                        amountText = "450.00",
                        rule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                        smsId = "sms:703",
                        rrn = "634011229913",
                    ),
                )

            for (case in cases) {
                coordinator.scheduleReminder(
                    reminderId = case.reminderId,
                    reminderType = ReminderType.BILL,
                    title = "${case.providerName} Recurring Bill",
                    providerName = case.providerName,
                    eventEpochMillis = initialDueTs,
                    triggerEpochMillis = initialDueTs,
                    amountPaise = case.amountPaise,
                    recurrenceRule = case.rule,
                    nowEpochMillis = billSmsTs,
                )
            }

            ingestor.ingestBatch(
                cases.mapIndexed { index, case ->
                    IngestedTelephonyMessage(
                        smsId = case.smsId,
                        threadId = 20L + index,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR ${case.amountText} debited from HDFC Bank A/c XX4821 to ${case.merchantText} via UPI. " +
                                "UPI Ref ${case.rrn}. Avl Bal: INR 35,000.00.",
                        timestampEpochMs = paymentTs + index * 1_000L,
                        formattedTime = "10 Dec",
                        simSlot = 0,
                        isMms = false,
                    )
                },
            )

            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)

            val expectedNextDueById =
                cases.associate { case ->
                    val nextDue =
                        ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                            baseEpochMillis = initialDueTs,
                            recurrenceRule = case.rule,
                            nowEpochMillis = currentTimeMillis,
                            zoneId = ZoneId.of("UTC"),
                        )!!
                    case.reminderId to nextDue
                }

            for ((index, case) in cases.withIndex()) {
                val afterFirst = database.reminderScheduleDao().getReminderWithSchedules(case.reminderId)?.reminder
                assertNotNull(afterFirst)
                assertEquals(ReminderStatus.ACTIVE.name, afterFirst?.status)
                assertNull(afterFirst?.matchedTransactionId)
                assertEquals(expectedNextDueById[case.reminderId], afterFirst?.eventEpochMillis)
                assertEquals(paymentTs + index * 1_000L, afterFirst?.lastReconciledPaymentEpochMillis)
                assertNotNull(afterFirst?.lastReconciledTransactionId)
            }

            repeat(3) { attempt ->
                currentTimeMillis += 60_000L * (attempt + 1)
                ingestor.finalizePassbookSnapshot(forceFullRebuild = true)
            }

            for (case in cases) {
                val afterRepeats = database.reminderScheduleDao().getReminderWithSchedules(case.reminderId)?.reminder
                assertNotNull(afterRepeats)
                assertEquals(ReminderStatus.ACTIVE.name, afterRepeats?.status)
                assertEquals(expectedNextDueById[case.reminderId], afterRepeats?.eventEpochMillis)
            }

            val monthlyCase = cases.first()
            val janDueTs = expectedNextDueById.getValue(monthlyCase.reminderId)
            val janPaymentTs = janDueTs - 4L * dayMs
            currentTimeMillis = janPaymentTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:704",
                        threadId = 20L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR ${monthlyCase.amountText} debited from HDFC Bank A/c XX4821 to ${monthlyCase.merchantText} via UPI. " +
                                "UPI Ref 634011229999. Avl Bal: INR 34,001.00.",
                        timestampEpochMs = janPaymentTs,
                        formattedTime = "11 Jan",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)

            val expectedFebDue =
                ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                    baseEpochMillis = janDueTs,
                    recurrenceRule = monthlyCase.rule,
                    nowEpochMillis = currentTimeMillis,
                    zoneId = ZoneId.of("UTC"),
                )!!
            val monthlyAfterJan = database.reminderScheduleDao().getReminderWithSchedules(monthlyCase.reminderId)?.reminder
            assertNotNull(monthlyAfterJan)
            assertEquals(expectedFebDue, monthlyAfterJan?.eventEpochMillis)
            assertEquals(janPaymentTs, monthlyAfterJan?.lastReconciledPaymentEpochMillis)
        }

    @Test
    fun `manual recurring bill completion sets watermark floor blocking older payments on full Passbook rebuild`() =
        runTest {
            val dayMs = 24L * 60L * 60L * 1000L
            val billSmsTs = 1_796_428_800_000L
            val initialDueTs = billSmsTs + 10L * dayMs
            val reminderId = "11111111-1111-4111-8111-111111111199"

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Airtel Monthly Bill",
                providerName = "Airtel",
                eventEpochMillis = initialDueTs,
                triggerEpochMillis = initialDueTs,
                amountPaise = 79_900L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
                nowEpochMillis = billSmsTs,
            )

            val manualCompleteTs = billSmsTs + 5L * dayMs
            coordinator.markReminderCompleted(reminderId = reminderId, nowEpochMillis = manualCompleteTs)
            val advancedDueTs =
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules(reminderId)!!
                    .reminder.eventEpochMillis
            assertTrue(advancedDueTs > initialDueTs)

            val olderPaymentTs = manualCompleteTs - 60_000L
            currentTimeMillis = manualCompleteTs + 120_000L
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:750",
                        threadId = 30L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 799.00 debited from HDFC Bank A/c XX4821 to Airtel Postpaid via UPI. " +
                                "UPI Ref 634011229950. Avl Bal: INR 30,000.00.",
                        timestampEpochMs = olderPaymentTs,
                        formattedTime = "10 Dec",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)

            val afterRebuild = database.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertNotNull(afterRebuild)
            assertEquals(ReminderStatus.ACTIVE.name, afterRebuild?.status)
            assertEquals(advancedDueTs, afterRebuild?.eventEpochMillis)
            assertEquals(manualCompleteTs, afterRebuild?.lastReconciledPaymentEpochMillis)
        }

    @Suppress("LongMethod")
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
