package com.mysmsapp.privatesms

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.DeliveryStage
import com.mysmsapp.privatesms.core.model.IncomingSms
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
import com.mysmsapp.privatesms.intelligence.extractors.DeliveryReminderReconciler
import com.mysmsapp.privatesms.intelligence.extractors.DeliveryReminderReconciliationMatch
import com.mysmsapp.privatesms.intelligence.extractors.DeliverySmsCandidate
import com.mysmsapp.privatesms.intelligence.extractors.OpenDeliveryReminderCandidate
import com.mysmsapp.privatesms.intelligence.extractors.ParsedDeliveryConfirmation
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
    private lateinit var scopedInboxRepo: ScopedInboxRepository
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor
    private var openDeliveryQueryCount: Int = 0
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
        openDeliveryQueryCount = 0
        val countingReminderDao = createCountingReminderDao()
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
                reminderDaoProvider = Provider { countingReminderDao },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { error("Not used in delivery reconciliation tests") },
                ioDispatcher = UnconfinedTestDispatcher(),
                zoneIdProvider = { istZone },
            )
        passbookRepo = OfflinePassbookRepository(database.passbookDao())
        val ledgerEngine = PassbookLedgerEngine()
        scopedInboxRepo =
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

    @Test
    fun `reconcileDeliveredPackageReminders parses each message at most once per batch and completes matching reminder`() =
        runTest {
            val smsTs = currentTimeMillis
            ingestor.ingestBatch(
                listOf(sms("sms:4001", 40L, "VM-AMAZON-S", "Amazon: Your package is arriving tomorrow. Tracking AWB444444.", smsTs)),
            )
            openDeliveryQueryCount = 0

            val delTs = smsTs + dayMs
            val incomingBatch =
                (1..19).map { idx ->
                    IncomingSms(
                        messageId = "sms:41%02d".format(idx),
                        sender = "AX-NOTICE-S",
                        body = "General service alert #$idx for your account.",
                        timestampEpochMs = delTs - 1_000L * idx,
                        formattedTime = "11 Dec",
                    )
                } +
                    IncomingSms(
                        messageId = "sms:4120",
                        sender = "VM-AMAZON-S",
                        body = "Amazon: Your package Tracking AWB444444 has been delivered and left at doorstep.",
                        timestampEpochMs = delTs,
                        formattedTime = "11 Dec",
                    )
            val evaluated =
                scopedInboxRepo.evaluateAndPersistBatch(
                    messages = incomingBatch,
                    nowEpochMs = delTs + 60_000L,
                    persistDerivedLedger = false,
                )
            val countingReconciler = CountingDeliveryReminderReconciler()

            reconcileDeliveredPackageReminders(
                coordinator = coordinator,
                offlinePassbookRepository = passbookRepo,
                deliveryReminderReconciler = countingReconciler,
                evaluated = evaluated,
                nowMs = delTs + 60_000L,
            )

            assertEquals(incomingBatch.size, countingReconciler.totalParseCalls)
            assertEquals(incomingBatch.size, countingReconciler.parseCallsBySmsId.size)
            assertTrue(countingReconciler.parseCallsBySmsId.values.all { it == 1 })
            assertEquals(1, countingReconciler.parseBatchCalls)
            assertEquals(1, countingReconciler.reconcileParsedCalls)
            assertEquals(0, countingReconciler.hasPotentialCalls)
            assertEquals(0, countingReconciler.reconcileCalls)
            assertEquals(1, openDeliveryQueryCount)

            val reminder =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .single()
                    .reminder
            assertEquals(ReminderStatus.COMPLETED.name, reminder.status)
            assertEquals(DeliveryStage.DELIVERED.name, reminder.deliveryStage)
        }

    @Test
    fun `reconcileDeliveredPackageReminders skips open-reminder Room query when batch has no delivery confirmations`() =
        runTest {
            val smsTs = currentTimeMillis
            ingestor.ingestBatch(
                listOf(sms("sms:5001", 50L, "VM-AMAZON-S", "Amazon: Your package is arriving tomorrow. Tracking AWB555555.", smsTs)),
            )
            openDeliveryQueryCount = 0

            val nextTs = smsTs + 3_600_000L
            val nonDeliveryBatch =
                listOf(
                    IncomingSms(
                        messageId = "sms:5002",
                        sender = "AX-HDFCBK-S",
                        body = "Your OTP for login is 849201. Do not share with anyone.",
                        timestampEpochMs = nextTs,
                        formattedTime = "10 Dec",
                    ),
                    IncomingSms(
                        messageId = "sms:5003",
                        sender = "VM-AMAZON-S",
                        body = "Amazon: Your package AWB555555 is out for delivery today by 06:00 PM.",
                        timestampEpochMs = nextTs + 5_000L,
                        formattedTime = "10 Dec",
                    ),
                )
            val evaluated =
                scopedInboxRepo.evaluateAndPersistBatch(
                    messages = nonDeliveryBatch,
                    nowEpochMs = nextTs + 10_000L,
                    persistDerivedLedger = false,
                )
            val countingReconciler = CountingDeliveryReminderReconciler()

            reconcileDeliveredPackageReminders(
                coordinator = coordinator,
                offlinePassbookRepository = passbookRepo,
                deliveryReminderReconciler = countingReconciler,
                evaluated = evaluated,
                nowMs = nextTs + 10_000L,
            )

            assertEquals(0, openDeliveryQueryCount)
            assertEquals(nonDeliveryBatch.size, countingReconciler.totalParseCalls)
            assertTrue(countingReconciler.parseCallsBySmsId.values.all { it == 1 })
            assertEquals(1, countingReconciler.parseBatchCalls)
            assertEquals(0, countingReconciler.reconcileParsedCalls)
            assertEquals(0, countingReconciler.hasPotentialCalls)
            assertEquals(0, countingReconciler.reconcileCalls)

            val reminder =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .single()
                    .reminder
            assertEquals(ReminderStatus.ACTIVE.name, reminder.status)
        }

    @Test
    @Suppress("LongMethod")
    fun `toDeliverySmsCandidates exempts saved contacts from KEYWORD rules while excluding unsaved and explicit SENDER matches`() =
        runTest {
            val nowMs = currentTimeMillis
            database.blockRuleDao().upsertRulesInTransaction(
                listOf(
                    BlockRuleEntity(
                        ruleId = "blk-kw",
                        ruleType = BlockRuleType.KEYWORD.name,
                        pattern = "package",
                        normalizedPattern = "package",
                        createdAtEpochMillis = nowMs,
                        updatedAtEpochMillis = nowMs,
                    ),
                    BlockRuleEntity(
                        ruleId = "blk-sender",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "+919876543299",
                        normalizedPattern = "+919876543299",
                        createdAtEpochMillis = nowMs,
                        updatedAtEpochMillis = nowMs,
                    ),
                ),
            )
            val matcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao())
            val snapshot = matcher.loadCompiledSnapshot()
            val evaluated =
                scopedInboxRepo.evaluateAndPersistBatch(
                    messages =
                        listOf(
                            IncomingSms(
                                messageId = "sms:saved-exempt",
                                sender = "+919876543210",
                                body = "Your package AWB999 has been delivered.",
                                timestampEpochMs = nowMs,
                                formattedTime = "10 Dec",
                                isSavedContact = true,
                            ),
                            IncomingSms(
                                messageId = "sms:unsaved-blocked",
                                sender = "+919800000001",
                                body = "Your package AWB888 has been delivered.",
                                timestampEpochMs = nowMs + 1_000L,
                                formattedTime = "10 Dec",
                                isSavedContact = false,
                            ),
                            IncomingSms(
                                messageId = "sms:saved-explicit-sender",
                                sender = "+919876543299",
                                body = "Your order AWB777 has been delivered.",
                                timestampEpochMs = nowMs + 2_000L,
                                formattedTime = "10 Dec",
                                isSavedContact = true,
                            ),
                        ),
                    nowEpochMs = nowMs + 3_000L,
                    persistDerivedLedger = false,
                )

            val candidates =
                toDeliverySmsCandidates(
                    evaluated = evaluated,
                    blockRuleMatcher = matcher,
                    blockRuleSnapshot = snapshot,
                )
            assertEquals(listOf("sms:saved-exempt"), candidates.map { it.smsId })
        }

    private class CountingDeliveryReminderReconciler : DeliveryReminderReconciler() {
        val parseCallsBySmsId = mutableMapOf<String, Int>()
        var totalParseCalls: Int = 0
        var hasPotentialCalls: Int = 0
        var parseBatchCalls: Int = 0
        var reconcileCalls: Int = 0
        var reconcileParsedCalls: Int = 0

        override fun hasPotentialDeliveryConfirmation(messages: List<DeliverySmsCandidate>): Boolean {
            hasPotentialCalls += 1
            return super.hasPotentialDeliveryConfirmation(messages)
        }

        override fun parseDeliveredConfirmations(messages: List<DeliverySmsCandidate>): List<ParsedDeliveryConfirmation> {
            parseBatchCalls += 1
            return super.parseDeliveredConfirmations(messages)
        }

        override fun reconcile(
            openReminders: List<OpenDeliveryReminderCandidate>,
            messages: List<DeliverySmsCandidate>,
        ): List<DeliveryReminderReconciliationMatch> {
            reconcileCalls += 1
            return super.reconcile(openReminders, messages)
        }

        override fun reconcileParsed(
            openReminders: List<OpenDeliveryReminderCandidate>,
            confirmations: List<ParsedDeliveryConfirmation>,
        ): List<DeliveryReminderReconciliationMatch> {
            reconcileParsedCalls += 1
            return super.reconcileParsed(openReminders, confirmations)
        }

        override fun parseDeliveredConfirmation(candidate: DeliverySmsCandidate): ParsedDeliveryConfirmation? {
            totalParseCalls += 1
            parseCallsBySmsId[candidate.smsId] = (parseCallsBySmsId[candidate.smsId] ?: 0) + 1
            return super.parseDeliveredConfirmation(candidate)
        }
    }

    private fun createCountingReminderDao(): ReminderScheduleDao {
        val delegateReminderDao = database.reminderScheduleDao()
        return object : ReminderScheduleDao by delegateReminderDao {
            override suspend fun getOpenDeliveryReminders(): List<ReminderEntity> {
                openDeliveryQueryCount += 1
                return delegateReminderDao.getOpenDeliveryReminders()
            }
        }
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
