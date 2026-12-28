package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentSource
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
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
import org.junit.Assert.assertNotEquals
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BillPaymentLedgerCoordinatorTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var db: PrivateSmsDatabase
    private lateinit var coordinator: DirectBootScheduleCoordinator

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
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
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
                reminderDaoProvider = Provider { db.reminderScheduleDao() },
                ledgerDaoProvider = Provider { db.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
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
                coordinator.logManualBillPayment(
                    reminderId = "bill-manual",
                    amountPaise = 200_000L,
                    note = "Part 1",
                    paidAtEpochMillis = dueEpoch - 200_000L,
                ),
            )
            val mid = db.reminderScheduleDao().getReminderWithSchedules("bill-manual")!!
            assertEquals(ReminderStatus.ACTIVE.name, mid.reminder.status)
            assertEquals(200_000L, mid.paidAmountPaise)
            assertEquals(300_000L, mid.remainingAmountPaise)
            assertEquals(ReminderPaymentSource.MANUAL, mid.currentCyclePayments.single().sourceType)

            assertTrue(
                coordinator.logManualBillPayment(
                    reminderId = "bill-manual",
                    amountPaise = 300_000L,
                    note = "Part 2",
                    paidAtEpochMillis = dueEpoch - 100_000L,
                ),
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
