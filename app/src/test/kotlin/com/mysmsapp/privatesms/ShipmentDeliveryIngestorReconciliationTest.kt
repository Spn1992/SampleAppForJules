package com.mysmsapp.privatesms

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.DeliveryStage
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.LocalDate
import java.time.ZoneId
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ShipmentDeliveryIngestorReconciliationTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var passbookRepo: OfflinePassbookRepository
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val dayMs = 24L * 60L * 60L * 1000L
    private var currentTimeMillis: Long =
        LocalDate
            .of(2026, 12, 10)
            .atTime(9, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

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
        coordinator =
            DirectBootScheduleCoordinator(
                context = app,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = ScheduleNotificationHelper(app),
                exactAlarmCapability =
                    object : ExactAlarmCapability {
                        override fun canScheduleExactAlarms(): Boolean = true

                        override fun createRequestExactAlarmIntent(): Intent = Intent()
                    },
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
                radioDispatcherProvider = Provider { error("Not used in delivery reconciliation tests") },
                ioDispatcher = UnconfinedTestDispatcher(),
                zoneIdProvider = { istZone },
            )
        passbookRepo = OfflinePassbookRepository(database.passbookDao())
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
                zoneIdProvider = { istZone },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Suppress("LongMethod")
    @Test
    fun `multi-stage shipment updates consolidate into one card and delivered SMS completes it while preserving source SMS`() =
        runTest {
            val sms1Ts = currentTimeMillis
            ingestor.ingestBatch(
                listOf(sms("sms:1001", 10L, "VM-AMAZON-S", "Amazon: Your package is arriving tomorrow. Tracking AWB12345.", sms1Ts)),
            )
            val first =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .single()
                    .reminder
            assertEquals(1001L, first.sourceMessageId)
            assertEquals("Amazon Package Delivery", first.title)
            assertEquals(DeliveryStage.SCHEDULED.name, first.deliveryStage)
            assertEquals(1, directBootIndexStore.readEntries().size)

            val sms2Ts = sms1Ts + dayMs
            currentTimeMillis = sms2Ts + 60_000L
            ingestor.ingestBatch(
                listOf(
                    sms("sms:1002", 10L, "AX-AMAZON-S", "Amazon: Your package AWB-12345 is out for delivery today by 03:30 PM.", sms2Ts),
                ),
            )
            val afterSecond =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .single()
            assertEquals(first.reminderId, afterSecond.reminder.reminderId)
            assertEquals(1002L, afterSecond.reminder.sourceMessageId)
            assertEquals("Amazon Package Delivery", afterSecond.reminder.title)
            assertEquals(DeliveryStage.OUT_FOR_DELIVERY.name, afterSecond.reminder.deliveryStage)
            assertNotEquals(first.eventEpochMillis, afterSecond.reminder.eventEpochMillis)
            assertEquals(afterSecond.reminder.eventEpochMillis, afterSecond.schedules.single().triggerEpochMillis)

            val sms3Ts = sms2Ts + 4 * 3_600_000L
            currentTimeMillis = sms3Ts + 60_000L
            ingestor.ingestBatch(
                listOf(
                    sms(
                        "sms:1003",
                        10L,
                        "VM-AMAZON-S",
                        "Amazon: Your package Tracking AWB12345 has been delivered and left at doorstep.",
                        sms3Ts,
                    ),
                ),
            )
            val afterDelivered =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .single()
            assertEquals(ReminderStatus.COMPLETED.name, afterDelivered.reminder.status)
            assertEquals(DeliveryStage.DELIVERED.name, afterDelivered.reminder.deliveryStage)
            assertTrue(directBootIndexStore.readEntries().isEmpty())
            assertTrue(shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
            assertEquals(setOf("sms:1001", "sms:1002", "sms:1003"), passbookRepo.getAllMessagesSnapshot().map { it.smsId }.toSet())
        }

    @Test
    fun `two concurrent orders from same courier remain separate cards and delivered SMS completes only matching order`() =
        runTest {
            val smsTs = currentTimeMillis
            ingestor.ingestBatch(
                listOf(
                    sms("sms:2001", 20L, "VM-AMAZON-S", "Amazon: Your package is arriving tomorrow. Tracking AWB111111.", smsTs),
                    sms("sms:2002", 20L, "VM-AMAZON-S", "Amazon: Your package is arriving tomorrow. Tracking AWB222222.", smsTs + 10_000L),
                ),
            )

            assertEquals(
                2,
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .size,
            )
            assertEquals(2, directBootIndexStore.readEntries().size)

            val delTs = smsTs + dayMs
            currentTimeMillis = delTs + 60_000L
            ingestor.ingestBatch(
                listOf(sms("sms:2003", 20L, "VM-AMAZON-S", "Amazon: Order AWB111111 has been delivered.", delTs)),
            )

            val byRef =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .associateBy { it.reminder.referenceCode }
            assertEquals(ReminderStatus.COMPLETED.name, byRef["Track AWB111111"]!!.reminder.status)
            assertEquals(ReminderStatus.ACTIVE.name, byRef["Track AWB222222"]!!.reminder.status)
            assertEquals(1, directBootIndexStore.readEntries().size)
        }

    @Test
    fun `delivery without tracking falls back to sourceSmsId and bill reconciliation remains unaffected`() =
        runTest {
            val smsTs = currentTimeMillis
            ingestor.ingestBatch(
                listOf(
                    sms("sms:3001", 30L, "AX-FLPKRT-S", "Flipkart: Your package is arriving tomorrow.", smsTs),
                    sms(
                        "sms:3002",
                        31L,
                        "AD-BESCOM-S",
                        "BESCOM Electricity Bill of Rs. 1,840.00 for CA 99887766 is due on 18 Dec 2026.",
                        smsTs + 5_000L,
                    ),
                ),
            )

            val initial = database.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            assertEquals(2, initial.size)
            assertTrue(initial.any { it.reminder.reminderType == ReminderType.DELIVERY.name })
            assertTrue(initial.any { it.reminder.reminderType == ReminderType.BILL.name })

            val delTs = smsTs + dayMs
            currentTimeMillis = delTs + 60_000L
            ingestor.ingestBatch(
                listOf(
                    sms("sms:3003", 30L, "AX-FLPKRT-S", "Flipkart: Your parcel was handed over at reception.", delTs),
                    sms(
                        "sms:3004",
                        32L,
                        "AX-HDFCBK-S",
                        "INR 1,840.00 debited from HDFC Bank A/c XX4821 to BESCOM via UPI. " +
                            "UPI Ref 634011223344. Avl Bal: INR 42,810.50.",
                        delTs + 60_000L,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()

            val afterBoth = database.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            assertEquals(2, afterBoth.size)
            assertTrue(afterBoth.all { it.reminder.status == ReminderStatus.COMPLETED.name })
            assertTrue(directBootIndexStore.readEntries().isEmpty())
        }

    private fun sms(
        smsId: String,
        threadId: Long,
        senderAddress: String,
        body: String,
        timestampEpochMs: Long,
    ): IngestedTelephonyMessage =
        IngestedTelephonyMessage(
            smsId = smsId,
            threadId = threadId,
            senderAddress = senderAddress,
            body = body,
            timestampEpochMs = timestampEpochMs,
            formattedTime = "10 Dec",
            simSlot = 0,
            isMms = false,
        )
}
