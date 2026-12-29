package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleEntity
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleRepository
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.notifications.AppMetadataNotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.BudgetAlertNotificationHelper
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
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
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertEvaluationSupport
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import org.robolectric.shadows.ShadowAlarmManager
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1088TelephonyCustomRuleSyncTest {
    private lateinit var app: Application
    private lateinit var notificationManager: NotificationManager
    private lateinit var database: PrivateSmsDatabase
    private lateinit var countingDao: CustomRuleSyncCountingPassbookDao
    private lateinit var vaultResolver: VaultMembershipResolver
    private lateinit var passbookRepository: OfflinePassbookRepository
    private lateinit var ledgerEngine: CacheTrackingPassbookLedgerEngine
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var customRuleRepository: CustomSmsParserRuleRepository
    private lateinit var scheduleCoordinator: DirectBootScheduleCoordinator
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private var currentTimeMillis: Long = 1_796_500_000_000L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        app
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
        countingDao = CustomRuleSyncCountingPassbookDao(database.passbookDao())
        vaultResolver =
            VaultMembershipResolver(
                vaultTrashDao = database.vaultTrashDao(),
                appMetadataDao = database.appMetadataDao(),
            )
        passbookRepository =
            OfflinePassbookRepository(
                dao = countingDao,
                logger = PrivacySafeLogger(),
                vaultMembershipResolver = vaultResolver,
            )
        ledgerEngine = CacheTrackingPassbookLedgerEngine()
        scopedInboxRepository =
            ScopedInboxRepository(
                database = database,
                passbookLedgerEngine = ledgerEngine,
                passbookRepository = passbookRepository,
                vaultMembershipResolver = vaultResolver,
            )
        customRuleRepository =
            CustomSmsParserRuleRepository(
                dao = database.customSmsParserRuleDao(),
                ledgerEngine = ledgerEngine,
                scopedInboxRepository = scopedInboxRepository,
            )
        scheduleCoordinator = buildScheduleCoordinator()
        val budgetAlertEvaluator = buildBudgetAlertEvaluator()
        val decBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(YearMonth.of(2026, 12), zone)
        currentTimeMillis = decBounds.first + 24L * 60L * 60L * 1000L
        ingestor =
            SqlCipherTelephonySmsBatchIngestor(
                scopedInboxRepository = scopedInboxRepository,
                offlinePassbookRepository = passbookRepository,
                ledgerEngine = ledgerEngine,
                scheduleCoordinator = scheduleCoordinator,
                clockMillis = { currentTimeMillis },
                budgetAlertEvaluator = budgetAlertEvaluator,
                passbookDao = countingDao,
                zoneIdProvider = { zone },
                customSmsParserRuleRepository = customRuleRepository,
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `cold-start sync hydrates persisted custom rules idempotently without clearing extraction cache on repeat passes`() =
        runTest {
            persistCoopRuleDirectlyInDb()
            assertFalse("Cold-start engine must start without hydrated custom rules", ledgerEngine.hasActiveCustomSmsRules())

            ingestor.ingestBatch(
                listOf(
                    smsMessage(
                        smsId = "sms:cold-1",
                        sender = "VM-COOPBK-S",
                        body = "A/c 4321 deducted COOP 1250.00 at Local Kirana on 02-Dec",
                        timestampMs = currentTimeMillis,
                    ),
                ),
            )
            assertTrue("Cold-start ingestBatch must hydrate custom rules", ledgerEngine.hasActiveCustomSmsRules())
            val clearsAfterFirstHydration = ledgerEngine.cacheClearCount.get()

            ingestor.finalizePassbookSnapshot()

            val persistedTxns = database.passbookDao().getTransactionsSnapshot()
            assertEquals(listOf("sms:cold-1"), persistedTxns.map { it.sourceSmsId })
            assertEquals(
                "Repeated hydration with unchanged enabled rules must not clear extraction cache",
                clearsAfterFirstHydration,
                ledgerEngine.cacheClearCount.get(),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `live incremental custom-rule sync updates Passbook without full rebuild and fires budget alert and bill reconciliation`() =
        runTest {
            persistCoopRuleDirectlyInDb()
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 1_000_000L, // INR 10,000
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = currentTimeMillis,
                ),
            )

            // 1. Bootstrap with a built-in bank debit (INR 6,000) and a BESCOM utility bill (INR 2,500)
            ingestor.ingestBatch(
                listOf(
                    smsMessage(
                        smsId = "sms:boot-1",
                        sender = "AX-HDFCBK-S",
                        body = "Rs.6000.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. Ref 634011229100.",
                        timestampMs = currentTimeMillis,
                    ),
                    smsMessage(
                        smsId = "sms:bill-1",
                        sender = "AD-BESCOM-S",
                        body = "BESCOM Electricity Bill of Rs. 2,500.00 for CA 99887766 is due on 10 Dec 2026.",
                        timestampMs = currentTimeMillis + 1_000L,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
            val billBefore =
                database
                    .reminderScheduleDao()
                    .observeNonDismissedRemindersWithSchedules()
                    .first()
                    .single()
            assertEquals(ReminderStatus.ACTIVE.name, billBefore.reminder.status)

            countingDao.resetCounters()

            // 2. Live incoming custom-rule-only SMS paying BESCOM INR 2,500 -> crosses 80% budget (8,500 / 10,000) & pays bill
            currentTimeMillis += 60_000L
            ingestor.ingestBatch(
                listOf(
                    smsMessage(
                        smsId = "sms:live-custom-1",
                        sender = "VM-COOPBK-S",
                        body = "A/c 4321 settled INR 2500.00 at BESCOM on 02-Dec",
                        timestampMs = currentTimeMillis,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()

            assertEquals("Live custom-rule sync must use incremental delta, not full rebuild", 0, countingDao.fullSnapshotCalls.get())
            assertEquals(
                setOf("sms:boot-1", "sms:live-custom-1"),
                database
                    .passbookDao()
                    .getTransactionsSnapshot()
                    .map { it.sourceSmsId }
                    .toSet(),
            )
            assertTrue(
                "Custom-rule debit crossing 80% budget must trigger budget alert notification",
                shadowOf(notificationManager).allNotifications.isNotEmpty(),
            )
            val billAfter =
                database.reminderScheduleDao().getReminderWithSchedules(billBefore.reminder.reminderId)
            assertEquals(
                "Custom-rule debit matching open bill must reconcile reminder as COMPLETED",
                ReminderStatus.COMPLETED.name,
                billAfter?.reminder?.status,
            )
        }

    @Test
    fun `full Passbook rebuild preserves previously backfilled custom-rule transactions`() =
        runTest {
            persistCoopRuleDirectlyInDb()
            ingestor.ingestBatch(
                listOf(
                    smsMessage(
                        smsId = "sms:builtin-keep",
                        sender = "AX-HDFCBK-S",
                        body = "INR 500.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. Ref 634011229111.",
                        timestampMs = currentTimeMillis,
                    ),
                    smsMessage(
                        smsId = "sms:custom-keep",
                        sender = "VM-COOPBK-S",
                        body = "A/c 4321 deducted COOP 1250.00 at Local Kirana on 02-Dec",
                        timestampMs = currentTimeMillis + 1_000L,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()
            assertEquals(
                setOf("sms:builtin-keep", "sms:custom-keep"),
                database
                    .passbookDao()
                    .getTransactionsSnapshot()
                    .map { it.sourceSmsId }
                    .toSet(),
            )

            // Force a full Telephony Passbook rebuild (simulating restart, deletion, or phishing-triggered rebuild)
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)

            assertEquals(
                setOf("sms:builtin-keep", "sms:custom-keep"),
                database
                    .passbookDao()
                    .getTransactionsSnapshot()
                    .map { it.sourceSmsId }
                    .toSet(),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `safety and privacy guards block TRAI-P, phishing, OTP, vaulted, and corrupted-vault custom-rule SMS`() =
        runTest {
            persistCoopRuleDirectlyInDb()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 77L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize("VM-VAULTC-S"),
                    lockedAtMillis = currentTimeMillis,
                ),
            )

            ingestor.ingestBatch(
                listOf(
                    smsMessage(
                        smsId = "sms:seed-1",
                        sender = "AX-HDFCBK-S",
                        body = "INR 500.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. Ref 634011229120.",
                        timestampMs = currentTimeMillis,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()

            currentTimeMillis += 60_000L
            ingestor.ingestBatch(
                listOf(
                    smsMessage(
                        smsId = "sms:bad-promo",
                        sender = "AD-COOPBK-P",
                        body = "A/c 4321 deducted COOP 400.00 festive sale offer",
                        timestampMs = currentTimeMillis,
                    ),
                    smsMessage(
                        smsId = "sms:bad-otp",
                        sender = "VM-COOPBK-S",
                        body = "482910 is your OTP for A/c 4321 deducted COOP 500.00. Do not share.",
                        timestampMs = currentTimeMillis + 1_000L,
                    ),
                    smsMessage(
                        smsId = "sms:bad-phish",
                        sender = "AD-COOPBK-P",
                        body = "739104 is your OTP. A/c 4321 deducted COOP 800.00. Rs 25,000 debited from A/c XX1234.",
                        timestampMs = currentTimeMillis + 2_000L,
                    ),
                    smsMessage(
                        smsId = "sms:bad-vault",
                        sender = "VM-VAULTC-S",
                        body = "A/c 4321 deducted COOP 900.00 at SecretStore",
                        timestampMs = currentTimeMillis + 3_000L,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()
            assertEquals(listOf("sms:seed-1"), database.passbookDao().getTransactionsSnapshot().map { it.sourceSmsId })

            // Corrupted vault metadata must fail closed on full rebuild too
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupted-json",
                    createdAtEpochMillis = currentTimeMillis,
                    updatedAtEpochMillis = currentTimeMillis,
                ),
            )
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)
            assertTrue(database.passbookDao().getTransactionsSnapshot().isEmpty())
        }

    private suspend fun persistCoopRuleDirectlyInDb() {
        val coopRule =
            CustomSmsParserRule(
                ruleId = "rule-coop-bank",
                senderPattern = "COOPBK",
                senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                debitKeywords = listOf("deducted", "settled"),
                customCurrencyTokens = listOf("COOP", "INR"),
                accountKind = AccountKind.BANK_ACCOUNT,
                enabled = true,
                createdAtEpochMillis = currentTimeMillis,
                updatedAtEpochMillis = currentTimeMillis,
            )
        val vaultedRule =
            CustomSmsParserRule(
                ruleId = "rule-vault-sender",
                senderPattern = "VM-VAULTC-S",
                senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                debitKeywords = listOf("deducted"),
                customCurrencyTokens = listOf("COOP"),
                accountKind = AccountKind.BANK_ACCOUNT,
                enabled = true,
                createdAtEpochMillis = currentTimeMillis,
                updatedAtEpochMillis = currentTimeMillis,
            )
        database.customSmsParserRuleDao().upsert(CustomSmsParserRuleEntity.fromDomain(coopRule))
        database.customSmsParserRuleDao().upsert(CustomSmsParserRuleEntity.fromDomain(vaultedRule))
    }

    @Suppress("LongMethod")
    private fun buildScheduleCoordinator(): DirectBootScheduleCoordinator {
        val dispatcher = UnconfinedTestDispatcher()
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = app,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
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
                directBootIndexStore = indexStore,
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
                directBootIndexStore = indexStore,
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
                zoneIdProvider = { zone },
            )
        return coordinatorRef
    }

    private fun buildBudgetAlertEvaluator(): PassbookBudgetAlertEvaluator {
        val vaultAuthSessionManager =
            VaultAuthSessionManager().apply {
                setAppLockEnabled(false)
            }
        val helper =
            BudgetAlertNotificationHelper(
                context = app,
                vaultAuthSessionManager = vaultAuthSessionManager,
                previewPreferencesStore = AppMetadataNotificationPreviewPreferencesStore(database.appMetadataDao()),
            )
        return PassbookBudgetAlertEvaluator(
            offlinePassbookRepository = passbookRepository,
            passbookMonthlyBudgetDao = database.passbookMonthlyBudgetDao(),
            passbookCategoryOverrideDao = database.passbookCategoryOverrideDao(),
            appMetadataDao = database.appMetadataDao(),
            budgetAlertNotificationHelper = helper,
            zoneId = zone,
        )
    }

    private fun smsMessage(
        smsId: String,
        sender: String,
        body: String,
        timestampMs: Long,
    ): IngestedTelephonyMessage =
        IngestedTelephonyMessage(
            smsId = smsId,
            threadId = smsId.hashCode().toLong(),
            senderAddress = sender,
            body = body,
            timestampEpochMs = timestampMs,
            formattedTime = "2 Dec",
            simSlot = 0,
            isMms = false,
        )

    private class CacheTrackingPassbookLedgerEngine : PassbookLedgerEngine() {
        val cacheClearCount = AtomicInteger(0)

        override fun clearExtractionCache() {
            cacheClearCount.incrementAndGet()
            super.clearExtractionCache()
        }
    }

    private class CustomRuleSyncCountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val fullSnapshotCalls = AtomicInteger(0)

        fun resetCounters() {
            fullSnapshotCalls.set(0)
        }

        override suspend fun getFinancialEligibleMessagesSnapshot(): List<SmsMessageMetaEntity> {
            fullSnapshotCalls.incrementAndGet()
            return delegate.getFinancialEligibleMessagesSnapshot()
        }
    }
}
