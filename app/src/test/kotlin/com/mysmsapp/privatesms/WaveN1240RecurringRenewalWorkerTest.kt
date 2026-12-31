package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringOccurrenceEntity
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringTemplateEntity
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.notifications.PassbookRecurringRenewalNotificationHelper
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.PassbookManualRecurringScheduleEngine
import com.mysmsapp.privatesms.feature.finance.PassbookRecurringRenewalAlertKeys
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class WaveN1240RecurringRenewalWorkerTest {
    private lateinit var app: Application
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private lateinit var notificationManager: NotificationManager
    private lateinit var notificationHelper: PassbookRecurringRenewalNotificationHelper

    private val zoneId = PassbookManualRecurringScheduleEngine.INDIA_ZONE
    private val today = LocalDate.of(2026, 12, 10)
    private val nowMillis =
        today
            .atTime(9, 0)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = app.getSystemService(NotificationManager::class.java)
        db =
            Room
                .inMemoryDatabaseBuilder(app, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        repository = OfflinePassbookRepository(dao = db.passbookDao(), logger = PrivacySafeLogger())
        notificationHelper =
            PassbookRecurringRenewalNotificationHelper(
                context = app,
                vaultAuthSessionManager = VaultAuthSessionManager().apply { setAppLockEnabled(false) },
                previewPreferencesStore =
                    object : NotificationPreviewPreferencesStore {
                        private val flow = MutableStateFlow(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)

                        override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = flow

                        override suspend fun getMode(): NotificationPreviewPrivacyMode = flow.value
                    },
                passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
            )
    }

    @After
    fun tearDown() {
        PassbookRecurringRenewalWorker.testCoordinatorOverride = null
        notificationManager.cancelAll()
        db.close()
    }

    private fun newCoordinator(): PassbookRecurringRenewalCoordinator =
        PassbookRecurringRenewalCoordinator(
            appMetadataDao = db.appMetadataDao(),
            recurringCommitmentDao = db.passbookRecurringCommitmentDao(),
            manualRecurringTemplateDao = db.passbookManualRecurringTemplateDao(),
            offlinePassbookRepository = repository,
            notificationHelper = notificationHelper,
            clock = java.time.Clock.fixed(java.time.Instant.ofEpochMilli(nowMillis), zoneId),
        )

    @Test
    fun `posts once for due manual and detected renewals, deduplicates across reruns and simulated reboot`() =
        runTest {
            seedManualTemplateDueTomorrow(id = "tpl-rent", merchantName = "House Rent", amountPaise = 1_800_000L)
            seedDetectedMonthlySubscriptionDueIn2Days(merchantKey = "netflix", merchantName = "Netflix", amountPaise = 64_900L)

            val firstReport = newCoordinator().runCheck()
            assertEquals(2, firstReport.postedCount)
            assertEquals(0, firstReport.skippedDuplicateCount)
            assertEquals(2, shadowOf(notificationManager).allNotifications.size)
            assertTrue(
                shadowOf(notificationManager).allNotifications.all {
                    it.channelId == ScheduleNotificationHelper.CHANNEL_BILLS
                },
            )

            // Re-run with the same coordinator and a fresh coordinator (simulated reboot): zero duplicates.
            val secondReport = newCoordinator().runCheck()
            assertEquals(0, secondReport.postedCount)
            assertEquals(2, secondReport.skippedDuplicateCount)
            assertEquals(2, shadowOf(notificationManager).allNotifications.size)

            // Worker integration path returns Result.success() and preserves deduplication.
            PassbookRecurringRenewalWorker.testCoordinatorOverride = newCoordinator()
            val worker = TestListenableWorkerBuilder<PassbookRecurringRenewalWorker>(app).build()
            val workResult = worker.doWork()
            assertEquals(ListenableWorker.Result.success(), workResult)
            assertEquals(2, shadowOf(notificationManager).allNotifications.size)
        }

    @Test
    fun `cancels notification when commitment is paused or manual occurrence is posted`() =
        runTest {
            seedManualTemplateDueTomorrow(id = "tpl-rent", merchantName = "House Rent", amountPaise = 1_800_000L)
            seedDetectedMonthlySubscriptionDueIn2Days(merchantKey = "netflix", merchantName = "Netflix", amountPaise = 64_900L)

            val initial = newCoordinator().runCheck()
            assertEquals(2, initial.postedCount)
            assertEquals(2, shadowOf(notificationManager).allNotifications.size)

            // Pause Netflix commitment override and mark House Rent tomorrow's occurrence as POSTED.
            db.passbookRecurringCommitmentDao().upsert(
                PassbookRecurringCommitmentEntity(
                    merchantKey = "netflix",
                    lifecycleState = "PAUSED",
                    updatedAtEpochMillis = nowMillis + 1_000L,
                    reminderEnabled = true,
                    reminderLeadDays = 3,
                ),
            )
            val dueTomorrow = today.plusDays(1)
            db.passbookManualRecurringTemplateDao().upsertOccurrences(
                listOf(
                    PassbookManualRecurringOccurrenceEntity(
                        occurrenceKey = PassbookManualRecurringScheduleEngine.occurrenceKey("tpl-rent", dueTomorrow),
                        templateId = "tpl-rent",
                        dueLocalDateIso = dueTomorrow.toString(),
                        status = "POSTED",
                        postedExpenseId = "exp-1",
                        processedAtEpochMillis = nowMillis + 1_000L,
                    ),
                ),
            )

            val followUp = newCoordinator().runCheck()
            assertEquals(0, followUp.postedCount)
            assertTrue(followUp.cancelledCount >= 2)
            assertEquals(0, shadowOf(notificationManager).allNotifications.size)
        }

    @Test
    fun `global opt-out cancels all active renewal notifications and skips evaluation`() =
        runTest {
            seedManualTemplateDueTomorrow(id = "tpl-rent", merchantName = "House Rent", amountPaise = 1_800_000L)

            val initial = newCoordinator().runCheck()
            assertEquals(1, initial.postedCount)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)

            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = PassbookRecurringRenewalAlertKeys.NOTIFICATIONS_ENABLED,
                    metadataValue = "false",
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )

            val disabledReport = newCoordinator().runCheck()
            assertTrue(disabledReport.skippedGlobalDisabled)
            assertEquals(0, disabledReport.postedCount)
            assertEquals(0, shadowOf(notificationManager).allNotifications.size)
        }

    private suspend fun seedManualTemplateDueTomorrow(
        id: String,
        merchantName: String,
        amountPaise: Long,
    ) {
        db.passbookManualRecurringTemplateDao().upsertTemplate(
            PassbookManualRecurringTemplateEntity(
                id = id,
                direction = "DEBIT",
                merchantName = merchantName,
                amountPaise = amountPaise,
                categoryKey = "BILLS_AND_UTILITIES",
                cadence = "MONTHLY",
                startDateIso = today.plusDays(1).toString(),
                endDateIso = null,
                remainingCount = null,
                postingMode = "CONFIRM_ON_DUE",
                lifecycleState = "ACTIVE",
                note = "",
                tagsJson = "[]",
                lastProcessedDueDateIso = null,
                createdAtEpochMillis = nowMillis,
                updatedAtEpochMillis = nowMillis,
                reminderEnabled = true,
                reminderLeadDays = 3,
            ),
        )
    }

    private suspend fun seedDetectedMonthlySubscriptionDueIn2Days(
        merchantKey: String,
        merchantName: String,
        amountPaise: Long,
    ) {
        val twoMonthsAgo =
            today
                .plusDays(2)
                .minusMonths(2)
                .atTime(10, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val oneMonthAgo =
            today
                .plusDays(2)
                .minusMonths(1)
                .atTime(10, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()

        repository.upsertSmsMessages(
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-$merchantKey-1",
                    senderAddress = "AD-HDFCBK",
                    body = "AutoPay debit Rs 649 for $merchantName",
                    timestampEpochMillis = twoMonthsAgo,
                ),
                PassbookSmsRecord(
                    smsId = "sms-$merchantKey-2",
                    senderAddress = "AD-HDFCBK",
                    body = "AutoPay debit Rs 649 for $merchantName",
                    timestampEpochMillis = oneMonthAgo,
                ),
            ),
        )
        val txns =
            listOf(
                FinancialTransaction(
                    id = "txn-$merchantKey-1",
                    sourceSmsId = "sms-$merchantKey-1",
                    accountId = "acct-hdfc-4321",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4321",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    direction = TransactionDirection.DEBIT,
                    amountPaise = amountPaise,
                    merchantRaw = merchantName,
                    merchantNormalized = merchantKey,
                    merchantDisplayName = merchantName,
                    paymentRail = PaymentRail.UPI_AUTOPAY,
                    occurredAtEpochMillis = twoMonthsAgo,
                ),
                FinancialTransaction(
                    id = "txn-$merchantKey-2",
                    sourceSmsId = "sms-$merchantKey-2",
                    accountId = "acct-hdfc-4321",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4321",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    direction = TransactionDirection.DEBIT,
                    amountPaise = amountPaise,
                    merchantRaw = merchantName,
                    merchantNormalized = merchantKey,
                    merchantDisplayName = merchantName,
                    paymentRail = PaymentRail.UPI_AUTOPAY,
                    occurredAtEpochMillis = oneMonthAgo,
                ),
            )
        val account =
            FinancialAccountRef(
                accountId = "acct-hdfc-4321",
                institution = "HDFC Bank",
                displayName = "HDFC Bank ••4321",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4321",
                reportedBalancePaise = 5_000_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = oneMonthAgo,
                lastSmsId = "sms-$merchantKey-2",
            )
        repository.persistDerivedLedgerOnly(
            summary =
                MonthlyPassbookSummary(
                    monthLabel = "2026-12",
                    netSpendPaise = amountPaise * 2,
                    settledExpenseCount = txns.size,
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    accounts = listOf(account),
                    openUpcomingMandates = emptyList(),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    settledActivity = txns,
                    allTransactions = txns,
                    syncedReminders = emptyList(),
                    spendChartBuckets = emptyList(),
                ),
            nowMillis = nowMillis,
        )
    }
}
