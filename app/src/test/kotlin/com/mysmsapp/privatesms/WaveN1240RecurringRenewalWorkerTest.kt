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

    @Test
    fun `excludes merged duplicate dropped transactions and hidden accounts from detected renewals`() =
        runTest {
            seedDetectedMonthlySubscriptionDueIn2Days(merchantKey = "netflix", merchantName = "Netflix", amountPaise = 64_900L)
            seedDetectedMonthlySubscriptionDueIn2Days(merchantKey = "spotify", merchantName = "Spotify", amountPaise = 11_900L)

            // Mark both Netflix transactions as dropped in merged duplicate links.
            val mergedLinksJson =
                com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec.encodeMergedDuplicateLinks(
                    listOf(
                        com.mysmsapp.privatesms.core.model.PassbookMergedDuplicateLinkWireRecord(
                            keptTransactionId = "txn-other-1",
                            droppedTransactionId = "txn-netflix-1",
                            mergedAtEpochMillis = nowMillis,
                        ),
                        com.mysmsapp.privatesms.core.model.PassbookMergedDuplicateLinkWireRecord(
                            keptTransactionId = "txn-other-2",
                            droppedTransactionId = "txn-netflix-2",
                            mergedAtEpochMillis = nowMillis,
                        ),
                    ),
                )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec.METADATA_KEY_MERGED_DUPLICATE_LINKS,
                    metadataValue = mergedLinksJson,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )

            val afterMergeReport = newCoordinator().runCheck()
            assertEquals(1, afterMergeReport.postedCount)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)

            // Now hide the account shared by Spotify and verify zero detected renewals are posted on a clean run.
            notificationManager.cancelAll()
            db.appMetadataDao().deleteByKeys(
                listOf(
                    PassbookRecurringRenewalAlertKeys.notifiedOccurrenceKey(
                        commitmentKey = PassbookRecurringRenewalAlertKeys.commitmentKeyForDetected("spotify"),
                        dueLocalDate = today.plusDays(2),
                    ),
                ),
            )
            val hiddenAccountsJson =
                com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec.encodeHiddenAccountIds(
                    setOf("acct-hdfc-4321"),
                )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = "passbook_local_hidden_account_ids_json",
                    metadataValue = hiddenAccountsJson,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )

            val afterHideReport = newCoordinator().runCheck()
            assertEquals(0, afterHideReport.postedCount)
            assertEquals(0, shadowOf(notificationManager).allNotifications.size)
        }

    @Test
    fun `excludes out-of-window historical transactions older than cadence lookback window`() =
        runTest {
            val thirtyMonthsAgo =
                today
                    .minusMonths(30)
                    .atTime(10, 0)
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
            val twentyNineMonthsAgo =
                today
                    .minusMonths(29)
                    .atTime(10, 0)
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
            repository.upsertSmsMessages(
                listOf(
                    PassbookSmsRecord(
                        smsId = "sms-old-1",
                        senderAddress = "AD-HDFCBK",
                        body = "AutoPay debit Rs 500 for OldService",
                        timestampEpochMillis = thirtyMonthsAgo,
                    ),
                    PassbookSmsRecord(
                        smsId = "sms-old-2",
                        senderAddress = "AD-HDFCBK",
                        body = "AutoPay debit Rs 500 for OldService",
                        timestampEpochMillis = twentyNineMonthsAgo,
                    ),
                ),
            )
            val oldTxns =
                listOf(
                    FinancialTransaction(
                        id = "txn-old-1",
                        sourceSmsId = "sms-old-1",
                        accountId = "acct-hdfc-4321",
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4321",
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        direction = TransactionDirection.DEBIT,
                        amountPaise = 50_000L,
                        merchantRaw = "OldService",
                        merchantNormalized = "oldservice",
                        merchantDisplayName = "OldService",
                        paymentRail = PaymentRail.UPI_AUTOPAY,
                        occurredAtEpochMillis = thirtyMonthsAgo,
                    ),
                    FinancialTransaction(
                        id = "txn-old-2",
                        sourceSmsId = "sms-old-2",
                        accountId = "acct-hdfc-4321",
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4321",
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        direction = TransactionDirection.DEBIT,
                        amountPaise = 50_000L,
                        merchantRaw = "OldService",
                        merchantNormalized = "oldservice",
                        merchantDisplayName = "OldService",
                        paymentRail = PaymentRail.UPI_AUTOPAY,
                        occurredAtEpochMillis = twentyNineMonthsAgo,
                    ),
                )
            repository.persistDerivedLedgerOnly(
                summary =
                    MonthlyPassbookSummary(
                        monthLabel = "2024-06",
                        netSpendPaise = 100_000L,
                        settledExpenseCount = oldTxns.size,
                        excludedInternalTransferPaise = 0L,
                        excludedMandateCapPaise = 0L,
                        accounts = emptyList(),
                        openUpcomingMandates = emptyList(),
                        expiredMandates = emptyList(),
                        mandateRegistrations = emptyList(),
                        settledActivity = oldTxns,
                        allTransactions = oldTxns,
                        syncedReminders = emptyList(),
                        spendChartBuckets = emptyList(),
                    ),
                nowMillis = nowMillis,
            )

            val report = newCoordinator().runCheck()
            assertEquals(0, report.evaluatedDetectedCount)
            assertEquals(0, report.postedCount)
        }

    @Test
    fun `batches dedup metadata reads and writes and uses key-only occurrence query`() =
        runTest {
            seedManualTemplateDueTomorrow(id = "tpl-1", merchantName = "Rent", amountPaise = 1_500_000L)
            seedManualTemplateDueTomorrow(id = "tpl-2", merchantName = "Internet", amountPaise = 99_900L)

            val realMetadataDao = db.appMetadataDao()
            var dedupGetByKeyCalls = 0
            var dedupGetByKeysBatches = 0
            var dedupUpsertSingleCalls = 0
            var dedupUpsertAllBatches = 0
            val spyMetadataDao =
                object : com.mysmsapp.privatesms.core.database.AppMetadataDao by realMetadataDao {
                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        if (key.startsWith(PassbookRecurringRenewalAlertKeys.NOTIFIED_OCCURRENCE_PREFIX)) {
                            dedupGetByKeyCalls++
                        }
                        return realMetadataDao.getByKey(key)
                    }

                    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
                        if (keys.any { it.startsWith(PassbookRecurringRenewalAlertKeys.NOTIFIED_OCCURRENCE_PREFIX) }) {
                            dedupGetByKeysBatches++
                        }
                        return realMetadataDao.getByKeys(keys)
                    }

                    override suspend fun upsert(entity: AppMetadataEntity) {
                        if (entity.metadataKey.startsWith(PassbookRecurringRenewalAlertKeys.NOTIFIED_OCCURRENCE_PREFIX)) {
                            dedupUpsertSingleCalls++
                        }
                        realMetadataDao.upsert(entity)
                    }

                    override suspend fun upsertAll(entities: List<AppMetadataEntity>) {
                        if (entities.any { it.metadataKey.startsWith(PassbookRecurringRenewalAlertKeys.NOTIFIED_OCCURRENCE_PREFIX) }) {
                            dedupUpsertAllBatches++
                        }
                        realMetadataDao.upsertAll(entities)
                    }
                }

            val realManualDao = db.passbookManualRecurringTemplateDao()
            var fullOccurrencesCalls = 0
            var keyOnlyOccurrencesCalls = 0
            val spyManualDao =
                object : com.mysmsapp.privatesms.core.database.PassbookManualRecurringTemplateDao by realManualDao {
                    override suspend fun getAllOccurrencesSnapshot(): List<PassbookManualRecurringOccurrenceEntity> {
                        fullOccurrencesCalls++
                        return realManualDao.getAllOccurrencesSnapshot()
                    }

                    override suspend fun getAllOccurrenceKeysSnapshot(): List<String> {
                        keyOnlyOccurrencesCalls++
                        return realManualDao.getAllOccurrenceKeysSnapshot()
                    }
                }

            val coordinator =
                PassbookRecurringRenewalCoordinator(
                    appMetadataDao = spyMetadataDao,
                    recurringCommitmentDao = db.passbookRecurringCommitmentDao(),
                    manualRecurringTemplateDao = spyManualDao,
                    offlinePassbookRepository = repository,
                    notificationHelper = notificationHelper,
                    clock = java.time.Clock.fixed(java.time.Instant.ofEpochMilli(nowMillis), zoneId),
                )

            val report = coordinator.runCheck()
            assertEquals(2, report.postedCount)
            assertEquals(0, dedupGetByKeyCalls)
            assertEquals(1, dedupGetByKeysBatches)
            assertEquals(0, dedupUpsertSingleCalls)
            assertEquals(1, dedupUpsertAllBatches)
            assertEquals(0, fullOccurrencesCalls)
            assertEquals(1, keyOnlyOccurrencesCalls)
        }

    @Test
    fun `default coordinator clock uses system default timezone instead of hardcoded Asia Kolkata`() =
        runTest {
            val previousTz = java.util.TimeZone.getDefault()
            try {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
                val defaultCoordinator =
                    PassbookRecurringRenewalCoordinator(
                        appMetadataDao = db.appMetadataDao(),
                        recurringCommitmentDao = db.passbookRecurringCommitmentDao(),
                        manualRecurringTemplateDao = db.passbookManualRecurringTemplateDao(),
                        offlinePassbookRepository = repository,
                        notificationHelper = notificationHelper,
                    )
                val clockField = PassbookRecurringRenewalCoordinator::class.java.getDeclaredField("clock")
                clockField.isAccessible = true
                val resolvedClock = clockField.get(defaultCoordinator) as java.time.Clock
                assertEquals(java.time.ZoneId.of("America/New_York"), resolvedClock.zone)
            } finally {
                java.util.TimeZone.setDefault(previousTz)
            }
        }
}
