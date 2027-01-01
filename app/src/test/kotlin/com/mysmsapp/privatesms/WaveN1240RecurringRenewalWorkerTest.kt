package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.Notification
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
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookOfflineFxRateWireRecord
import com.mysmsapp.privatesms.core.model.PassbookRefundLinkWireRecord
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PassbookTransactionAnnotationWireRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.notifications.PassbookRecurringRenewalNotificationHelper
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.MANUAL_CASH_ACCOUNT_ID
import com.mysmsapp.privatesms.feature.finance.PassbookManualRecurringScheduleEngine
import com.mysmsapp.privatesms.feature.finance.PassbookRecurringRenewalAlertKeys
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
@Suppress("LongMethod", "LargeClass")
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
        db.seedManualTemplateDueOnDate(
            id = id,
            merchantName = merchantName,
            amountPaise = amountPaise,
            dueDate = today.plusDays(1),
            nowMillis = nowMillis,
        )
    }

    private suspend fun seedDetectedMonthlySubscriptionDueIn2Days(
        merchantKey: String,
        merchantName: String,
        amountPaise: Long,
        paymentRail: PaymentRail = PaymentRail.UPI_AUTOPAY,
        currencyCode: String = "INR",
    ) {
        seedDetectedMonthlyDebitsDueIn2Days(
            repository = repository,
            today = today,
            zoneId = zoneId,
            nowMillis = nowMillis,
            merchantKey = merchantKey,
            merchantName = merchantName,
            amountPaise = amountPaise,
            paymentRail = paymentRail,
            currencyCode = currencyCode,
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

    @Test
    fun `state overrides to internal transfer or mandate registration produce zero renewal alerts`() =
        runTest {
            seedDetectedMonthlySubscriptionDueIn2Days(
                merchantKey = "selftransfer",
                merchantName = "Self Transfer",
                amountPaise = 50_000L,
            )
            seedDetectedMonthlySubscriptionDueIn2Days(
                merchantKey = "mandatecap",
                merchantName = "Mandate Cap",
                amountPaise = 150_000L,
            )

            repository.saveUserOverride(
                transactionId = "txn-selftransfer-1",
                newState = FinancialTransactionState.INTERNAL_TRANSFER,
                newMerchantName = null,
                nowMillis = nowMillis,
            )
            repository.saveUserOverride(
                transactionId = "txn-selftransfer-2",
                newState = FinancialTransactionState.INTERNAL_TRANSFER,
                newMerchantName = null,
                nowMillis = nowMillis,
            )
            repository.saveUserOverride(
                transactionId = "txn-mandatecap-1",
                newState = FinancialTransactionState.MANDATE_REGISTRATION,
                newMerchantName = null,
                nowMillis = nowMillis,
            )
            repository.saveUserOverride(
                transactionId = "txn-mandatecap-2",
                newState = FinancialTransactionState.MANDATE_REGISTRATION,
                newMerchantName = null,
                nowMillis = nowMillis,
            )

            val report = newCoordinator().runCheck()
            assertEquals(0, report.evaluatedDetectedCount)
            assertEquals(0, report.postedCount)
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        }

    @Test
    fun `merchant rename override matches override-aware cadence history and reports renamed merchant`() =
        runTest {
            seedDetectedMonthlySubscriptionDueIn2Days(
                merchantKey = "rzp-raw-8812",
                merchantName = "RZP RAW 8812",
                amountPaise = 49_900L,
                paymentRail = PaymentRail.UPI,
            )

            repository.saveUserOverride(
                transactionId = "txn-rzp-raw-8812-1",
                newState = null,
                newMerchantName = "Cloud Backup Pro",
                nowMillis = nowMillis,
            )
            repository.saveUserOverride(
                transactionId = "txn-rzp-raw-8812-2",
                newState = null,
                newMerchantName = "Cloud Backup Pro",
                nowMillis = nowMillis,
            )

            val report = newCoordinator().runCheck()
            assertEquals(1, report.evaluatedDetectedCount)
            assertEquals(1, report.postedCount)
            val posted = shadowOf(notificationManager).allNotifications
            assertEquals(1, posted.size)
            val title =
                posted
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected renamed merchant in title, got: $title", title.contains("Cloud Backup Pro"))
            assertFalse("Expected raw merchant replaced in title, got: $title", title.contains("RZP RAW 8812"))
        }

    @Test
    fun `amount override reports overridden amount in renewal notification payload`() =
        runTest {
            seedDetectedMonthlySubscriptionDueIn2Days(
                merchantKey = "netflix",
                merchantName = "Netflix",
                amountPaise = 64_900L,
            )

            repository.saveUserOverride(
                transactionId = "txn-netflix-2",
                newState = null,
                newMerchantName = null,
                nowMillis = nowMillis,
                overriddenAmountPaise = 89_900L,
            )

            val report = newCoordinator().runCheck()
            assertEquals(1, report.postedCount)
            val posted = shadowOf(notificationManager).allNotifications
            assertEquals(1, posted.size)
            val text =
                posted
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected overridden amount 899 in body, got: $text", text.contains("899"))
            assertFalse("Expected raw amount 649 not in body, got: $text", text.contains("649"))
        }

    @Test
    fun `merged duplicate dropped transaction is excluded from both visible transactions and cadence history`() =
        runTest {
            seedDetectedMonthlySubscriptionDueIn2Days(
                merchantKey = "merchantalpha42",
                merchantName = "Merchant Alpha 42",
                amountPaise = 120_000L,
                paymentRail = PaymentRail.UPI,
            )

            // Drop the earlier debit as a merged duplicate so only one non-AutoPay debit remains.
            val mergedLinksJson =
                com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec.encodeMergedDuplicateLinks(
                    listOf(
                        com.mysmsapp.privatesms.core.model.PassbookMergedDuplicateLinkWireRecord(
                            keptTransactionId = "txn-merchantalpha42-2",
                            droppedTransactionId = "txn-merchantalpha42-1",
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

            val rawCadence =
                repository.getRecurringCadenceHistoryInWindowSnapshot(
                    startInclusiveMillis = 0L,
                    endExclusiveMillis = nowMillis + 86_400_000L,
                )
            assertEquals(
                listOf("txn-merchantalpha42-1", "txn-merchantalpha42-2"),
                rawCadence.map { it.transactionId },
            )

            val report = newCoordinator().runCheck()
            assertEquals(0, report.evaluatedDetectedCount)
            assertEquals(0, report.postedCount)
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        }

    @Test
    fun `foreign-currency subscription with offline FX rate or billed INR override posts renewal alert using cadence history`() =
        runTest {
            // Non-AutoPay USD subscription (relies on multi-month cadence history) with offline FX rate 1 USD = Rs 85.
            seedDetectedMonthlySubscriptionDueIn2Days(
                merchantKey = "cloudhostusd",
                merchantName = "CloudHost USD",
                amountPaise = 1_000L, // $10.00
                paymentRail = PaymentRail.CARD,
                currencyCode = "USD",
            )
            // Non-AutoPay EUR subscription with per-transaction billedInrOverridePaise.
            seedDetectedMonthlySubscriptionDueIn2Days(
                merchantKey = "designsuiteeur",
                merchantName = "DesignSuite EUR",
                amountPaise = 2_000L, // EUR 20.00
                paymentRail = PaymentRail.CARD,
                currencyCode = "EUR",
            )
            // Unconverted GBP subscription with neither FX rate nor billed INR override should not alert.
            seedDetectedMonthlySubscriptionDueIn2Days(
                merchantKey = "unconvertedgbp",
                merchantName = "Unconverted GBP",
                amountPaise = 1_500L,
                paymentRail = PaymentRail.CARD,
                currencyCode = "GBP",
            )

            db.appMetadataDao().upsertAll(
                listOf(
                    AppMetadataEntity(
                        metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_OFFLINE_FX_RATES,
                        metadataValue =
                            PassbookLocalMetadataJsonCodec.encodeOfflineFxRates(
                                listOf(
                                    PassbookOfflineFxRateWireRecord(
                                        currencyCode = "USD",
                                        rateMicroInrPerUnit = 85_000_000L,
                                        updatedAtEpochMillis = nowMillis,
                                    ),
                                ),
                            ),
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                    AppMetadataEntity(
                        metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS,
                        metadataValue =
                            PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(
                                listOf(
                                    PassbookTransactionAnnotationWireRecord(
                                        transactionId = "txn-designsuiteeur-1",
                                        billedInrOverridePaise = 185_000L,
                                        updatedAtEpochMillis = nowMillis,
                                    ),
                                    PassbookTransactionAnnotationWireRecord(
                                        transactionId = "txn-designsuiteeur-2",
                                        billedInrOverridePaise = 190_000L,
                                        updatedAtEpochMillis = nowMillis,
                                    ),
                                ),
                            ),
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                ),
            )

            val rawCadence =
                repository.getRecurringCadenceHistoryInWindowSnapshot(
                    startInclusiveMillis = 0L,
                    endExclusiveMillis = nowMillis + 86_400_000L,
                )
            assertTrue(rawCadence.any { it.transactionId == "txn-cloudhostusd-1" && it.currencyCode == "USD" })
            assertTrue(rawCadence.any { it.transactionId == "txn-designsuiteeur-1" && it.currencyCode == "EUR" })

            val report = newCoordinator().runCheck()
            assertEquals(2, report.evaluatedDetectedCount)
            assertEquals(2, report.postedCount)
            val posted = shadowOf(notificationManager).allNotifications
            assertEquals(2, posted.size)
            val copiesByTitle =
                posted.associate { notification ->
                    val title =
                        notification.extras
                            .getCharSequence(Notification.EXTRA_TITLE)
                            ?.toString()
                            .orEmpty()
                    val text =
                        notification.extras
                            .getCharSequence(Notification.EXTRA_TEXT)
                            ?.toString()
                            .orEmpty()
                    title to text
                }
            val usdEntry = copiesByTitle.entries.firstOrNull { it.key.contains("CloudHost USD") }
            assertTrue("Expected CloudHost USD notification, got: $copiesByTitle", usdEntry != null)
            assertTrue("Expected converted Rs 850 amount in body, got: ${usdEntry?.value}", usdEntry!!.value.contains("850"))

            val eurEntry = copiesByTitle.entries.firstOrNull { it.key.contains("DesignSuite EUR") }
            assertTrue("Expected DesignSuite EUR notification, got: $copiesByTitle", eurEntry != null)
            assertTrue("Expected overridden Rs 1,900 amount in body, got: ${eurEntry?.value}", eurEntry!!.value.contains("1,900"))
        }

    @Test
    fun `excludes excludedFromSpend and fully refunded debits from cadence and applies personalSharePaise to alerted amount`() =
        runTest {
            // Merchant 1: earlier debit excludedFromSpend -> remaining single non-AutoPay debit must not fabricate cadence.
            seedDetectedMonthlySubscriptionDueIn2Days(
                merchantKey = "excludedservice",
                merchantName = "Excluded Service",
                amountPaise = 79_900L,
                paymentRail = PaymentRail.UPI,
            )
            // Merchant 2: earlier debit fully refunded -> remaining single non-AutoPay debit must not fabricate cadence.
            seedDetectedMonthlySubscriptionDueIn2Days(
                merchantKey = "refundedservice",
                merchantName = "Refunded Service",
                amountPaise = 59_900L,
                paymentRail = PaymentRail.UPI,
            )
            // Merchant 3: active subscription with personalSharePaise split -> alerts with personal share (Rs 400).
            seedDetectedMonthlySubscriptionDueIn2Days(
                merchantKey = "sharedplan",
                merchantName = "Shared Plan",
                amountPaise = 100_000L,
                paymentRail = PaymentRail.UPI_AUTOPAY,
            )

            db.appMetadataDao().upsertAll(
                listOf(
                    AppMetadataEntity(
                        metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS,
                        metadataValue =
                            PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(
                                listOf(
                                    PassbookTransactionAnnotationWireRecord(
                                        transactionId = "txn-excludedservice-1",
                                        excludedFromSpend = true,
                                        updatedAtEpochMillis = nowMillis,
                                    ),
                                    PassbookTransactionAnnotationWireRecord(
                                        transactionId = "txn-sharedplan-2",
                                        personalSharePaise = 40_000L,
                                        updatedAtEpochMillis = nowMillis,
                                    ),
                                ),
                            ),
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                    AppMetadataEntity(
                        metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_REFUND_LINKS,
                        metadataValue =
                            PassbookLocalMetadataJsonCodec.encodeRefundLinks(
                                listOf(
                                    PassbookRefundLinkWireRecord(
                                        refundTransactionId = "txn-refund-credit-1",
                                        debitTransactionId = "txn-refundedservice-1",
                                        appliedAmountPaise = 59_900L,
                                        updatedAtEpochMillis = nowMillis,
                                    ),
                                ),
                            ),
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                ),
            )

            val report = newCoordinator().runCheck()
            assertEquals(1, report.evaluatedDetectedCount)
            assertEquals(1, report.postedCount)
            val posted = shadowOf(notificationManager).allNotifications
            assertEquals(1, posted.size)
            val title =
                posted
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val text =
                posted
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected Shared Plan title, got: $title", title.contains("Shared Plan"))
            assertTrue("Expected personal share Rs 400 in body, got: $text", text.contains("400"))
            assertFalse("Expected full amount 1,000 not in body, got: $text", text.contains("1,000"))
        }

    @Test
    fun `hiding Cash Wallet suppresses manual renewal alerts and cancels previously posted manual notifications`() =
        runTest {
            seedManualTemplateDueTomorrow(id = "tpl-cash-rent", merchantName = "Cash Rent", amountPaise = 1_500_000L)

            val initial = newCoordinator().runCheck()
            assertEquals(1, initial.postedCount)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)

            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_HIDDEN_ACCOUNTS,
                    metadataValue = PassbookLocalMetadataJsonCodec.encodeHiddenAccountIds(setOf(MANUAL_CASH_ACCOUNT_ID)),
                    createdAtEpochMillis = nowMillis + 1_000L,
                    updatedAtEpochMillis = nowMillis + 1_000L,
                ),
            )

            val afterHide = newCoordinator().runCheck()
            assertEquals(0, afterHide.postedCount)
            assertTrue(afterHide.cancelledCount >= 1)
            assertEquals(0, shadowOf(notificationManager).allNotifications.size)

            // Add another due manual template while Cash Wallet remains hidden: zero alerts posted.
            seedManualTemplateDueTomorrow(id = "tpl-cash-gym", merchantName = "Cash Gym", amountPaise = 200_000L)
            val followUp = newCoordinator().runCheck()
            assertEquals(0, followUp.postedCount)
            assertEquals(0, shadowOf(notificationManager).allNotifications.size)
        }

    @Test
    fun `reads Passbook local metadata and renewal alert settings in one batched AppMetadataDao query`() =
        runTest {
            seedManualTemplateDueTomorrow(id = "tpl-batch", merchantName = "Batch Rent", amountPaise = 500_000L)

            val realMetadataDao = db.appMetadataDao()
            var evaluationGetByKeysCalls = 0
            var singleGetByKeyCalls = 0
            val spyMetadataDao =
                object : com.mysmsapp.privatesms.core.database.AppMetadataDao by realMetadataDao {
                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        singleGetByKeyCalls++
                        return realMetadataDao.getByKey(key)
                    }

                    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
                        if (PassbookRecurringRenewalAlertKeys.NOTIFICATIONS_ENABLED in keys ||
                            PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS in keys ||
                            PassbookLocalMetadataJsonCodec.METADATA_KEY_HIDDEN_ACCOUNTS in keys
                        ) {
                            evaluationGetByKeysCalls++
                        }
                        return realMetadataDao.getByKeys(keys)
                    }
                }

            val coordinator =
                PassbookRecurringRenewalCoordinator(
                    appMetadataDao = spyMetadataDao,
                    recurringCommitmentDao = db.passbookRecurringCommitmentDao(),
                    manualRecurringTemplateDao = db.passbookManualRecurringTemplateDao(),
                    offlinePassbookRepository = repository,
                    notificationHelper = notificationHelper,
                    clock = java.time.Clock.fixed(java.time.Instant.ofEpochMilli(nowMillis), zoneId),
                )

            val report = coordinator.runCheck()
            assertEquals(1, report.postedCount)
            assertEquals(1, evaluationGetByKeysCalls)
            assertEquals(0, singleGetByKeyCalls)
        }
}

private suspend fun PrivateSmsDatabase.seedManualTemplateDueOnDate(
    id: String,
    merchantName: String,
    amountPaise: Long,
    dueDate: LocalDate,
    nowMillis: Long,
) {
    passbookManualRecurringTemplateDao().upsertTemplate(
        PassbookManualRecurringTemplateEntity(
            id = id,
            direction = "DEBIT",
            merchantName = merchantName,
            amountPaise = amountPaise,
            categoryKey = "BILLS_AND_UTILITIES",
            cadence = "MONTHLY",
            startDateIso = dueDate.toString(),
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

@Suppress("LongParameterList")
private suspend fun seedDetectedMonthlyDebitsDueIn2Days(
    repository: OfflinePassbookRepository,
    today: LocalDate,
    zoneId: java.time.ZoneId,
    nowMillis: Long,
    merchantKey: String,
    merchantName: String,
    amountPaise: Long,
    paymentRail: PaymentRail,
    currencyCode: String = "INR",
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
            PassbookSmsRecord("sms-$merchantKey-1", "AD-HDFCBK", "AutoPay debit Rs 649 for $merchantName", twoMonthsAgo),
            PassbookSmsRecord("sms-$merchantKey-2", "AD-HDFCBK", "AutoPay debit Rs 649 for $merchantName", oneMonthAgo),
        ),
    )
    val txns =
        listOf(
            buildDetectedMonthlyDebitTransaction(1, merchantKey, merchantName, amountPaise, paymentRail, twoMonthsAgo, currencyCode),
            buildDetectedMonthlyDebitTransaction(2, merchantKey, merchantName, amountPaise, paymentRail, oneMonthAgo, currencyCode),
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
        summary = buildDetectedMonthlySummary(txns, account, amountPaise),
        nowMillis = nowMillis,
        clearExistingDerived = false,
    )
}

private fun buildDetectedMonthlySummary(
    txns: List<FinancialTransaction>,
    account: FinancialAccountRef,
    amountPaise: Long,
): MonthlyPassbookSummary =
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
    )

@Suppress("LongParameterList")
private fun buildDetectedMonthlyDebitTransaction(
    index: Int,
    merchantKey: String,
    merchantName: String,
    amountPaise: Long,
    paymentRail: PaymentRail,
    occurredAtEpochMillis: Long,
    currencyCode: String = "INR",
): FinancialTransaction =
    FinancialTransaction(
        id = "txn-$merchantKey-$index",
        sourceSmsId = "sms-$merchantKey-$index",
        accountId = "acct-hdfc-4321",
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "4321",
        state = FinancialTransactionState.POSTED_EXPENSE,
        mandateStatus = MandateLifecycleStatus.NONE,
        direction = TransactionDirection.DEBIT,
        amountPaise = amountPaise,
        currencyCode = currencyCode,
        merchantRaw = merchantName,
        merchantNormalized = merchantKey,
        merchantDisplayName = merchantName,
        paymentRail = paymentRail,
        occurredAtEpochMillis = occurredAtEpochMillis,
    )
