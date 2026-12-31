package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AutoReconciledPaymentsBatchResult
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentSource
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@Suppress("LargeClass")
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BillPaymentLedgerCoordinatorTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var db: PrivateSmsDatabase
    private lateinit var activeReminderDao: ReminderScheduleDao
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private val recordedSqlQueries = mutableListOf<String>()

    private val dueEpoch = 1_799_000_000_000L

    @Before
    @Suppress("LongMethod")
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        recordedSqlQueries.clear()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .setQueryCallback({ sqlQuery, _ -> recordedSqlQueries += sqlQuery }, Runnable::run)
                .build()
        activeReminderDao = db.reminderScheduleDao()
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent("TEST_EXACT_ALARM")
            }
        val fallbackWorkScheduler =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
            }
        val userUnlockedChecker =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = true
            }
        val smsRoleController =
            object : SmsRoleController {
                override val sdkInt: Int = 34
                override val packageName: String = context.packageName

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val smsRadioTransport =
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
            }
        val dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { db.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = smsRadioTransport,
                providerStore = TelephonySmsProviderStore(context, inboxSorter),
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = testDispatcher,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = userUnlockedChecker,
                fallbackWorkScheduler = fallbackWorkScheduler,
                reminderDaoProvider = Provider { activeReminderDao },
                ledgerDaoProvider = Provider { db.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
                passbookDaoProvider = Provider { db.passbookDao() },
                ioDispatcher = testDispatcher,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `partial auto reconciliation keeps bill active and second payment completes it`() =
        runTest {
            seedBillReminder(reminderId = "bill-1", amountPaise = 500_000L, recurrenceRule = null)

            val firstCount =
                coordinator.recordAutoReconciledBillPayments(
                    paymentsByReminderId =
                        mapOf(
                            "bill-1" to
                                listOf(
                                    AutoReconciledBillPayment(
                                        matchedTransactionId = "txn-part-1",
                                        paymentEpochMillis = dueEpoch - 200_000L,
                                        amountPaise = 200_000L,
                                    ),
                                ),
                        ),
                )
            assertEquals(1, firstCount)

            val afterFirst = db.reminderScheduleDao().getReminderWithSchedules("bill-1")!!
            assertEquals(ReminderStatus.ACTIVE.name, afterFirst.reminder.status)
            assertEquals(200_000L, afterFirst.paidAmountPaise)
            assertEquals(300_000L, afterFirst.remainingAmountPaise)
            assertNull(afterFirst.reminder.matchedTransactionId)

            // Duplicate transaction ID is ignored
            val dupCount =
                coordinator.recordAutoReconciledBillPayments(
                    paymentsByReminderId =
                        mapOf(
                            "bill-1" to
                                listOf(
                                    AutoReconciledBillPayment(
                                        matchedTransactionId = "txn-part-1",
                                        paymentEpochMillis = dueEpoch - 200_000L,
                                        amountPaise = 200_000L,
                                    ),
                                ),
                        ),
                )
            assertEquals(0, dupCount)

            // Second payment completes the bill
            val secondCount =
                coordinator.recordAutoReconciledBillPayments(
                    paymentsByReminderId =
                        mapOf(
                            "bill-1" to
                                listOf(
                                    AutoReconciledBillPayment(
                                        matchedTransactionId = "txn-part-2",
                                        paymentEpochMillis = dueEpoch - 100_000L,
                                        amountPaise = 300_000L,
                                    ),
                                ),
                        ),
                )
            assertEquals(1, secondCount)

            val afterSecond = db.reminderScheduleDao().getReminderWithSchedules("bill-1")!!
            assertEquals(ReminderStatus.COMPLETED.name, afterSecond.reminder.status)
            assertEquals("txn-part-2", afterSecond.reminder.matchedTransactionId)
            assertEquals(500_000L, afterSecond.paidAmountPaise)
            assertEquals(0L, afterSecond.remainingAmountPaise)
        }

    @Test
    fun `manual partial payment and deleting payment recalculates balance and reopens completed bill`() =
        runTest {
            seedBillReminder(reminderId = "bill-manual", amountPaise = 500_000L, recurrenceRule = null)

            assertTrue(
                coordinator
                    .logManualBillPaymentWithOutcome(
                        reminderId = "bill-manual",
                        amountPaise = 200_000L,
                        note = "Part 1",
                        paidAtEpochMillis = dueEpoch - 200_000L,
                    ).logged,
            )
            val mid = db.reminderScheduleDao().getReminderWithSchedules("bill-manual")!!
            assertEquals(ReminderStatus.ACTIVE.name, mid.reminder.status)
            assertEquals(200_000L, mid.paidAmountPaise)
            assertEquals(300_000L, mid.remainingAmountPaise)
            assertEquals(ReminderPaymentSource.MANUAL, mid.currentCyclePayments.single().sourceType)

            assertTrue(
                coordinator
                    .logManualBillPaymentWithOutcome(
                        reminderId = "bill-manual",
                        amountPaise = 300_000L,
                        note = "Part 2",
                        paidAtEpochMillis = dueEpoch - 100_000L,
                    ).logged,
            )
            val completed = db.reminderScheduleDao().getReminderWithSchedules("bill-manual")!!
            assertEquals(ReminderStatus.COMPLETED.name, completed.reminder.status)
            assertEquals(0L, completed.remainingAmountPaise)

            // Deleting second payment reopens the completed non-recurring bill
            val secondPaymentId = completed.currentCyclePayments.first { it.amountPaise == 300_000L }.paymentId
            assertTrue(coordinator.deleteBillPayment(secondPaymentId))
            val reopened = db.reminderScheduleDao().getReminderWithSchedules("bill-manual")!!
            assertEquals(ReminderStatus.ACTIVE.name, reopened.reminder.status)
            assertEquals(200_000L, reopened.paidAmountPaise)
            assertEquals(300_000L, reopened.remainingAmountPaise)
        }

    @Test
    fun `recurring bill advances cycle with zero carried over paid balance when fully settled`() =
        runTest {
            seedBillReminder(reminderId = "bill-rec", amountPaise = 500_000L, recurrenceRule = "FREQ=MONTHLY")

            val count =
                coordinator.recordAutoReconciledBillPayments(
                    paymentsByReminderId =
                        mapOf(
                            "bill-rec" to
                                listOf(
                                    AutoReconciledBillPayment(
                                        matchedTransactionId = "txn-rec-1",
                                        paymentEpochMillis = dueEpoch - 200_000L,
                                        amountPaise = 200_000L,
                                    ),
                                    AutoReconciledBillPayment(
                                        matchedTransactionId = "txn-rec-2",
                                        paymentEpochMillis = dueEpoch - 100_000L,
                                        amountPaise = 300_000L,
                                    ),
                                ),
                        ),
                )
            assertEquals(2, count)

            val nextCycle = db.reminderScheduleDao().getReminderWithSchedules("bill-rec")!!
            assertEquals(ReminderStatus.ACTIVE.name, nextCycle.reminder.status)
            assertNotEquals(dueEpoch, nextCycle.reminder.eventEpochMillis)
            assertTrue(nextCycle.reminder.eventEpochMillis > dueEpoch)
            assertEquals(0L, nextCycle.paidAmountPaise)
            assertEquals(500_000L, nextCycle.remainingAmountPaise)
            // Historical payments remain persisted under the prior cycle timestamp
            assertEquals(2, nextCycle.payments.size)
            assertTrue(nextCycle.currentCyclePayments.isEmpty())
        }

    @Test
    fun `logManualBillPaymentWithOutcome reports recurring cycle settlement and next due date`() =
        runTest {
            seedBillReminder(reminderId = "bill-rec-manual", amountPaise = 500_000L, recurrenceRule = "FREQ=MONTHLY")

            val partialOutcome =
                coordinator.logManualBillPaymentWithOutcome(
                    reminderId = "bill-rec-manual",
                    amountPaise = 200_000L,
                    note = "Partial",
                    paidAtEpochMillis = dueEpoch - 200_000L,
                    nowEpochMillis = dueEpoch - 200_000L,
                )
            assertTrue(partialOutcome.logged)
            assertEquals(false, partialOutcome.settledCurrentCycle)
            assertNull(partialOutcome.advancedToNextCycleEpochMillis)

            val settledOutcome =
                coordinator.logManualBillPaymentWithOutcome(
                    reminderId = "bill-rec-manual",
                    amountPaise = 300_000L,
                    note = "Final",
                    paidAtEpochMillis = dueEpoch - 100_000L,
                    nowEpochMillis = dueEpoch - 100_000L,
                )
            assertTrue(settledOutcome.logged)
            assertTrue(settledOutcome.settledCurrentCycle)
            val nextCycleEpoch = settledOutcome.advancedToNextCycleEpochMillis
            assertNotNull(nextCycleEpoch)
            assertTrue(nextCycleEpoch!! > dueEpoch)

            val advanced = db.reminderScheduleDao().getReminderWithSchedules("bill-rec-manual")!!
            assertEquals(nextCycleEpoch, advanced.reminder.eventEpochMillis)
            assertEquals(0L, advanced.paidAmountPaise)
            assertTrue(advanced.currentCyclePayments.isEmpty())
        }

    @Test
    fun `batch auto reconciliation handles mixed partial full duplicate prior cycle and ineligible bills`() =
        runTest {
            val initialUpdatedAt = dueEpoch - 86_400_000L
            val syncNow = dueEpoch - 50_000L
            seedMixedBatchScenario(initialUpdatedAt)

            val insertedCount =
                coordinator.recordAutoReconciledBillPayments(
                    paymentsByReminderId = mixedBatchPayments(),
                    nowEpochMillis = syncNow,
                )
            assertEquals(5, insertedCount)

            val partial = db.reminderScheduleDao().getReminderWithSchedules("bill-partial")!!
            assertEquals(ReminderStatus.ACTIVE.name, partial.reminder.status)
            assertEquals(200_000L, partial.paidAmountPaise)
            assertEquals(300_000L, partial.remainingAmountPaise)
            assertEquals(syncNow, partial.reminder.updatedAtEpochMillis)
            assertNull(partial.reminder.matchedTransactionId)

            val full = db.reminderScheduleDao().getReminderWithSchedules("bill-full")!!
            assertEquals(ReminderStatus.COMPLETED.name, full.reminder.status)
            assertEquals("txn-full-b", full.reminder.matchedTransactionId)
            assertEquals(500_000L, full.paidAmountPaise)
            assertEquals(0L, full.remainingAmountPaise)

            val priorCycle = db.reminderScheduleDao().getReminderWithSchedules("bill-prior-cycle")!!
            assertEquals(ReminderStatus.ACTIVE.name, priorCycle.reminder.status)
            assertEquals(200_000L, priorCycle.paidAmountPaise)
            assertEquals(2, priorCycle.payments.size)
            assertEquals(syncNow, priorCycle.reminder.updatedAtEpochMillis)

            val preDup = db.reminderScheduleDao().getReminderWithSchedules("bill-pre-dup")!!
            assertEquals(ReminderStatus.ACTIVE.name, preDup.reminder.status)
            assertEquals(200_000L, preDup.paidAmountPaise)
            assertEquals(initialUpdatedAt, preDup.reminder.updatedAtEpochMillis)

            val intraDup = db.reminderScheduleDao().getReminderWithSchedules("bill-intra-dup")!!
            assertEquals(ReminderStatus.ACTIVE.name, intraDup.reminder.status)
            assertEquals(300_000L, intraDup.paidAmountPaise)
            assertEquals(1, intraDup.currentCyclePayments.size)
            assertEquals(syncNow, intraDup.reminder.updatedAtEpochMillis)

            val completed = db.reminderScheduleDao().getReminderWithSchedules("bill-completed")!!
            assertEquals(0, completed.payments.size)
            val delivery = db.reminderScheduleDao().getReminderWithSchedules("delivery-1")!!
            assertEquals(0, delivery.payments.size)
        }

    @Test
    fun `batch auto reconciliation bounds SQLite queries and transactions across multiple bills`() =
        runTest {
            val billCount = 10
            val syncNow = dueEpoch - 25_000L
            val paymentsByReminderId = LinkedHashMap<String, List<AutoReconciledBillPayment>>(billCount)
            for (index in 1..billCount) {
                val reminderId = "bill-batch-$index"
                seedBillReminder(reminderId = reminderId, amountPaise = 500_000L, recurrenceRule = null)
                paymentsByReminderId[reminderId] =
                    listOf(
                        AutoReconciledBillPayment("txn-$index-a", dueEpoch - 200_000L, 100_000L),
                        AutoReconciledBillPayment("txn-$index-b", dueEpoch - 100_000L, 200_000L),
                    )
            }

            val countingDao = CountingReminderScheduleDao(db.reminderScheduleDao())
            activeReminderDao = countingDao
            recordedSqlQueries.clear()

            val insertedCount =
                coordinator.recordAutoReconciledBillPayments(
                    paymentsByReminderId = paymentsByReminderId,
                    nowEpochMillis = syncNow,
                )

            assertEquals(billCount * 2, insertedCount)
            assertEquals(0, countingDao.getReminderWithSchedulesCalls)
            assertEquals(0, countingDao.singleInsertCalls)
            assertEquals(0, countingDao.singleStatusUpdateCalls)
            assertEquals(1, countingDao.batchGetRemindersCalls)
            assertEquals(1, countingDao.batchPaymentsTransactionCalls)

            val selectQueries =
                recordedSqlQueries.count { query ->
                    val normalized = query.trimStart()
                    normalized.startsWith("SELECT", ignoreCase = true) &&
                        normalized.contains("FROM ", ignoreCase = true) &&
                        !normalized.contains("room_table_modification_log", ignoreCase = true)
                }
            val topLevelWriteTransactions = countTopLevelWriteTransactions(recordedSqlQueries)
            val updateReminderQueries =
                recordedSqlQueries.count { it.trimStart().startsWith("UPDATE reminders", ignoreCase = true) }
            assertEquals("Unexpected SQL queries: $recordedSqlQueries", 2, selectQueries)
            assertEquals("Unexpected write transactions: $recordedSqlQueries", 1, topLevelWriteTransactions)
            assertEquals("Unexpected UPDATE reminders: $recordedSqlQueries", 1, updateReminderQueries)

            for (index in 1..billCount) {
                val bundle = db.reminderScheduleDao().getReminderWithSchedules("bill-batch-$index")!!
                assertEquals(ReminderStatus.ACTIVE.name, bundle.reminder.status)
                assertEquals(300_000L, bundle.paidAmountPaise)
                assertEquals(syncNow, bundle.reminder.updatedAtEpochMillis)
            }
        }

    private suspend fun seedMixedBatchScenario(initialUpdatedAt: Long) {
        seedBillReminder(reminderId = "bill-partial", amountPaise = 500_000L, recurrenceRule = null)
        seedBillReminder(reminderId = "bill-full", amountPaise = 500_000L, recurrenceRule = null)
        seedBillReminder(reminderId = "bill-prior-cycle", amountPaise = 500_000L, recurrenceRule = "FREQ=MONTHLY")
        seedBillReminder(reminderId = "bill-pre-dup", amountPaise = 500_000L, recurrenceRule = null)
        seedBillReminder(reminderId = "bill-intra-dup", amountPaise = 500_000L, recurrenceRule = null)
        db.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = "bill-completed",
                reminderType = ReminderType.BILL.name,
                status = ReminderStatus.COMPLETED.name,
                title = "Completed Bill",
                providerName = "HDFC Bank",
                amountPaise = 500_000L,
                eventEpochMillis = dueEpoch,
                createdAtEpochMillis = initialUpdatedAt,
                updatedAtEpochMillis = initialUpdatedAt,
            ),
        )
        db.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = "delivery-1",
                reminderType = ReminderType.DELIVERY.name,
                status = ReminderStatus.ACTIVE.name,
                title = "Package Delivery",
                providerName = "Amazon",
                amountPaise = 500_000L,
                eventEpochMillis = dueEpoch,
                createdAtEpochMillis = initialUpdatedAt,
                updatedAtEpochMillis = initialUpdatedAt,
            ),
        )
        db.reminderScheduleDao().insertReminderPaymentIgnoreConflict(
            ReminderPaymentEntity(
                paymentId = "pay-prior-cycle",
                reminderId = "bill-prior-cycle",
                amountPaise = 400_000L,
                paidAtEpochMillis = dueEpoch - 2_592_000_000L,
                sourceType = ReminderPaymentSource.AUTO_RECONCILED,
                linkedTransactionId = "txn-prior-cycle",
                cycleEventEpochMillis = dueEpoch - 2_592_000_000L,
                createdAtEpochMillis = initialUpdatedAt,
            ),
        )
        db.reminderScheduleDao().insertReminderPaymentIgnoreConflict(
            ReminderPaymentEntity(
                paymentId = "pay-existing-dup",
                reminderId = "bill-pre-dup",
                amountPaise = 200_000L,
                paidAtEpochMillis = dueEpoch - 300_000L,
                sourceType = ReminderPaymentSource.AUTO_RECONCILED,
                linkedTransactionId = "txn-existing",
                cycleEventEpochMillis = dueEpoch,
                createdAtEpochMillis = initialUpdatedAt,
            ),
        )
    }

    private fun mixedBatchPayments(): Map<String, List<AutoReconciledBillPayment>> =
        mapOf(
            "bill-partial" to
                listOf(
                    AutoReconciledBillPayment("txn-partial-1", dueEpoch - 200_000L, 200_000L),
                    AutoReconciledBillPayment("txn-partial-zero", dueEpoch - 150_000L, 0L),
                ),
            "bill-full" to
                listOf(
                    AutoReconciledBillPayment("txn-full-b", dueEpoch - 100_000L, 300_000L),
                    AutoReconciledBillPayment("txn-full-a", dueEpoch - 200_000L, 200_000L),
                ),
            "bill-prior-cycle" to
                listOf(AutoReconciledBillPayment("txn-cycle-2-part", dueEpoch - 120_000L, 200_000L)),
            "bill-pre-dup" to
                listOf(AutoReconciledBillPayment("txn-existing", dueEpoch - 300_000L, 200_000L)),
            "bill-intra-dup" to
                listOf(
                    AutoReconciledBillPayment("txn-dup", dueEpoch - 180_000L, 300_000L),
                    AutoReconciledBillPayment("txn-dup", dueEpoch - 180_000L, 300_000L),
                ),
            "bill-completed" to
                listOf(AutoReconciledBillPayment("txn-completed", dueEpoch - 100_000L, 500_000L)),
            "delivery-1" to
                listOf(AutoReconciledBillPayment("txn-delivery", dueEpoch - 100_000L, 500_000L)),
            "missing-bill" to
                listOf(AutoReconciledBillPayment("txn-missing", dueEpoch - 100_000L, 500_000L)),
        )

    private class CountingReminderScheduleDao(
        private val delegate: ReminderScheduleDao,
    ) : ReminderScheduleDao by delegate {
        var getReminderWithSchedulesCalls = 0
        var singleInsertCalls = 0
        var singleStatusUpdateCalls = 0
        var batchGetRemindersCalls = 0
        var batchPaymentsTransactionCalls = 0

        override suspend fun getReminderWithSchedules(reminderId: String): ReminderWithSchedules? {
            getReminderWithSchedulesCalls++
            return delegate.getReminderWithSchedules(reminderId)
        }

        override suspend fun insertReminderPaymentIgnoreConflict(payment: ReminderPaymentEntity): Long {
            singleInsertCalls++
            return delegate.insertReminderPaymentIgnoreConflict(payment)
        }

        override suspend fun updateReminderStatus(
            reminderId: String,
            status: String,
            updatedAtEpochMillis: Long,
        ) {
            singleStatusUpdateCalls++
            delegate.updateReminderStatus(reminderId, status, updatedAtEpochMillis)
        }

        override suspend fun getRemindersByIds(reminderIds: List<String>): List<ReminderEntity> {
            batchGetRemindersCalls++
            return delegate.getRemindersByIds(reminderIds)
        }

        override suspend fun recordAutoReconciledPaymentsBatch(
            eligibleRemindersById: Map<String, ReminderEntity>,
            candidatePayments: List<ReminderPaymentEntity>,
            updatedAtEpochMillis: Long,
        ): AutoReconciledPaymentsBatchResult {
            batchPaymentsTransactionCalls++
            return delegate.recordAutoReconciledPaymentsBatch(
                eligibleRemindersById = eligibleRemindersById,
                candidatePayments = candidatePayments,
                updatedAtEpochMillis = updatedAtEpochMillis,
            )
        }
    }

    @Test
    fun `manual bill payment with linkedTransactionId persists link and sets matchedTransactionId on settlement`() =
        runTest {
            seedBillReminder(reminderId = "bill-linked", amountPaise = 500_000L, recurrenceRule = null)

            val partialOutcome =
                coordinator.logManualBillPaymentWithOutcome(
                    reminderId = "bill-linked",
                    amountPaise = 200_000L,
                    paidAtEpochMillis = dueEpoch - 200_000L,
                    note = "First linked UPI",
                    linkedTransactionId = "txn-manual-1",
                )
            assertTrue(partialOutcome.logged)
            assertTrue(!partialOutcome.duplicateLinkedTransaction)
            assertTrue(!partialOutcome.settledCurrentCycle)

            val afterPartial = db.reminderScheduleDao().getReminderWithSchedules("bill-linked")!!
            assertEquals(ReminderStatus.ACTIVE.name, afterPartial.reminder.status)
            assertNull(afterPartial.reminder.matchedTransactionId)
            assertEquals(1, afterPartial.payments.size)
            assertEquals("txn-manual-1", afterPartial.payments.single().linkedTransactionId)
            assertEquals(ReminderPaymentSource.MANUAL, afterPartial.payments.single().sourceType)

            val settlingOutcome =
                coordinator.logManualBillPaymentWithOutcome(
                    reminderId = "bill-linked",
                    amountPaise = 300_000L,
                    paidAtEpochMillis = dueEpoch - 100_000L,
                    note = "Final linked UPI",
                    linkedTransactionId = "txn-manual-2",
                )
            assertTrue(settlingOutcome.logged)
            assertTrue(settlingOutcome.settledCurrentCycle)

            val afterSettled = db.reminderScheduleDao().getReminderWithSchedules("bill-linked")!!
            assertEquals(ReminderStatus.COMPLETED.name, afterSettled.reminder.status)
            assertEquals("txn-manual-2", afterSettled.reminder.matchedTransactionId)
            assertEquals(2, afterSettled.payments.size)
            assertEquals(setOf("txn-manual-1", "txn-manual-2"), afterSettled.payments.mapNotNull { it.linkedTransactionId }.toSet())
        }

    @Test
    fun `duplicate linkedTransactionId for same reminder is rejected without double counting or settling`() =
        runTest {
            seedBillReminder(reminderId = "bill-dup", amountPaise = 500_000L, recurrenceRule = null)

            val firstOutcome =
                coordinator.logManualBillPaymentWithOutcome(
                    reminderId = "bill-dup",
                    amountPaise = 300_000L,
                    paidAtEpochMillis = dueEpoch - 200_000L,
                    linkedTransactionId = "txn-dup-1",
                )
            assertTrue(firstOutcome.logged)
            assertTrue(!firstOutcome.settledCurrentCycle)

            val duplicateOutcome =
                coordinator.logManualBillPaymentWithOutcome(
                    reminderId = "bill-dup",
                    amountPaise = 300_000L,
                    paidAtEpochMillis = dueEpoch - 100_000L,
                    linkedTransactionId = "txn-dup-1",
                )
            assertTrue(!duplicateOutcome.logged)
            assertTrue(duplicateOutcome.duplicateLinkedTransaction)
            assertTrue(!duplicateOutcome.settledCurrentCycle)

            val stateAfterDup = db.reminderScheduleDao().getReminderWithSchedules("bill-dup")!!
            assertEquals(ReminderStatus.ACTIVE.name, stateAfterDup.reminder.status)
            assertEquals(300_000L, stateAfterDup.paidAmountPaise)
            assertEquals(1, stateAfterDup.payments.size)
            assertNull(stateAfterDup.reminder.matchedTransactionId)
        }

    @Suppress("LongMethod")
    @Test
    fun `manual bill payment rejects non-INR linked passbook transaction and accepts INR`() =
        runTest {
            seedBillReminder(reminderId = "bill-inr-guard", amountPaise = 200_000L, recurrenceRule = null)
            val passbookDao = db.passbookDao()
            passbookDao.upsertSmsMessages(
                listOf("sms-usd-1", "sms-inr-1").map { smsId ->
                    SmsMessageMetaEntity(
                        smsId = smsId,
                        senderAddress = "AX-HDFCBK",
                        previewBody = "Debit",
                        timestampEpochMillis = dueEpoch - 50_000L,
                        simSlot = 0,
                        category = "FINANCE",
                        createdAt = dueEpoch - 50_000L,
                        updatedAt = dueEpoch - 50_000L,
                    )
                },
            )
            passbookDao.upsertAccounts(
                listOf(
                    FinancialAccountEntity(
                        accountId = "acct-hdfc-4821",
                        institution = "HDFC Bank",
                        displayName = "HDFC XX4821",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4821",
                        reportedBalancePaise = 500_000L,
                        availableCreditLimitPaise = null,
                        cycleUpiSpendPaise = 0L,
                        lastSmsTimestampMillis = dueEpoch - 50_000L,
                        lastSmsId = "sms-inr-1",
                        createdAt = dueEpoch - 50_000L,
                        updatedAt = dueEpoch - 50_000L,
                    ),
                ),
            )
            passbookDao.upsertTransactions(
                listOf(
                    FinancialTransactionEntity(
                        id = "txn-usd-1",
                        sourceSmsId = "sms-usd-1",
                        pairedSourceSmsId = null,
                        accountId = "acct-hdfc-4821",
                        counterpartyAccountId = null,
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4821",
                        counterpartyLast4 = null,
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        supersededByTransactionId = null,
                        matchedMandateId = null,
                        umnOrMandateRef = null,
                        rrn = null,
                        merchantRaw = "AWS",
                        merchantNormalized = "aws",
                        merchantDisplayName = "AWS",
                        amountPaise = 200_000L,
                        maxMandateCapPaise = null,
                        scheduledDebitEpochMillis = null,
                        occurredAtEpochMillis = dueEpoch - 50_000L,
                        paymentRail = PaymentRail.CARD,
                        direction = TransactionDirection.DEBIT,
                        reportedBalanceAfterPaise = null,
                        availableLimitAfterPaise = null,
                        confidence = 0.95f,
                        userOverridden = false,
                        createdAt = dueEpoch - 50_000L,
                        updatedAt = dueEpoch - 50_000L,
                        currencyCode = "USD",
                    ),
                    FinancialTransactionEntity(
                        id = "txn-inr-1",
                        sourceSmsId = "sms-inr-1",
                        pairedSourceSmsId = null,
                        accountId = "acct-hdfc-4821",
                        counterpartyAccountId = null,
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4821",
                        counterpartyLast4 = null,
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        supersededByTransactionId = null,
                        matchedMandateId = null,
                        umnOrMandateRef = null,
                        rrn = null,
                        merchantRaw = "HDFC Bank",
                        merchantNormalized = "hdfc bank",
                        merchantDisplayName = "HDFC Bank",
                        amountPaise = 200_000L,
                        maxMandateCapPaise = null,
                        scheduledDebitEpochMillis = null,
                        occurredAtEpochMillis = dueEpoch - 40_000L,
                        paymentRail = PaymentRail.UPI,
                        direction = TransactionDirection.DEBIT,
                        reportedBalanceAfterPaise = null,
                        availableLimitAfterPaise = null,
                        confidence = 0.95f,
                        userOverridden = false,
                        createdAt = dueEpoch - 40_000L,
                        updatedAt = dueEpoch - 40_000L,
                        currencyCode = "INR",
                    ),
                ),
            )

            val rejectedOutcome =
                coordinator.logManualBillPaymentWithOutcome(
                    reminderId = "bill-inr-guard",
                    amountPaise = 200_000L,
                    paidAtEpochMillis = dueEpoch - 30_000L,
                    linkedTransactionId = "txn-usd-1",
                )
            assertFalse(rejectedOutcome.logged)
            assertTrue(rejectedOutcome.unsupportedCurrency)
            assertFalse(rejectedOutcome.duplicateLinkedTransaction)
            assertTrue(db.reminderScheduleDao().getPaymentsForReminder("bill-inr-guard").isEmpty())

            val acceptedOutcome =
                coordinator.logManualBillPaymentWithOutcome(
                    reminderId = "bill-inr-guard",
                    amountPaise = 200_000L,
                    paidAtEpochMillis = dueEpoch - 20_000L,
                    linkedTransactionId = "txn-inr-1",
                )
            assertTrue(acceptedOutcome.logged)
            assertFalse(acceptedOutcome.unsupportedCurrency)
            assertEquals(1, db.reminderScheduleDao().getPaymentsForReminder("bill-inr-guard").size)
        }

    private suspend fun seedBillReminder(
        reminderId: String,
        amountPaise: Long,
        recurrenceRule: String?,
    ) {
        db.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = reminderId,
                reminderType = ReminderType.BILL.name,
                status = ReminderStatus.ACTIVE.name,
                title = "HDFC Credit Card Bill",
                providerName = "HDFC Bank",
                amountPaise = amountPaise,
                eventEpochMillis = dueEpoch,
                sourceMessageId = null,
                referenceCode = "Card XX4821",
                recurrenceRule = recurrenceRule,
                createdAtEpochMillis = dueEpoch - 86_400_000L,
                updatedAtEpochMillis = dueEpoch - 86_400_000L,
            ),
        )
    }
}

private fun countTopLevelWriteTransactions(queries: List<String>): Int {
    var depth = 0
    var currentHasWrite = false
    var writeTransactions = 0
    for (rawQuery in queries) {
        val normalized = rawQuery.trimStart()
        when {
            normalized.startsWith("BEGIN", ignoreCase = true) -> {
                if (depth == 0) currentHasWrite = false
                depth++
            }
            normalized.startsWith("END TRANSACTION", ignoreCase = true) -> {
                if (depth > 0) depth--
                if (depth == 0 && currentHasWrite) writeTransactions++
            }
            depth > 0 &&
                (
                    normalized.startsWith("INSERT", ignoreCase = true) ||
                        normalized.startsWith("UPDATE", ignoreCase = true) ||
                        normalized.startsWith("DELETE", ignoreCase = true)
                ) -> currentHasWrite = true
        }
    }
    return writeTransactions
}
