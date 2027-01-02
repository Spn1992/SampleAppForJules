package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPreEstimator
import com.mysmsapp.privatesms.feature.backup.worker.isCanonicalFingerprint
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScopedBackupFinanceAndMetadataFilterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val nowMs = ScopedBackupTestFixtures.NOW_MS
    private val currentYearMonth = ScopedBackupTestFixtures.currentYearMonth

    @Test
    fun `date-range scoped backup excludes out-of-scope finance and metadata while preserving canonical fingerprints`() =
        runBlocking {
            val fixture = ScopedBackupTestFixtures.buildFullDataset()
            val records =
                runBackupAndReadRecords(
                    fixture = fixture,
                    selection =
                        BackupContentSelection(
                            includeMmsAttachments = true,
                            includeReminders = true,
                            includeFinance = true,
                            dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                        ),
                )

            val exportedSmsIds = records.filterIsInstance<NdjsonArchiveRecord.Sms>().map { it.record.providerMessageId }.toSet()
            assertEquals(setOf(101L, 102L, 104L), exportedSmsIds)
            assertDateRangeMetadataAndVaultRecords(records)
            assertDateRangeFinanceAndReminderRecords(records)
        }

    private fun assertDateRangeMetadataAndVaultRecords(records: List<NdjsonArchiveRecord>) {
        val starred = records.filterIsInstance<NdjsonArchiveRecord.StarredMessage>()
        assertEquals(listOf("sms:101"), starred.map { it.record.messageId })
        assertTrue(starred.all { isCanonicalFingerprint(it.record.messageFingerprint) })

        val pinned = records.filterIsInstance<NdjsonArchiveRecord.PinnedMessage>()
        assertEquals(listOf("sms:101"), pinned.map { it.record.messageId })
        assertTrue(pinned.all { isCanonicalFingerprint(it.record.messageFingerprint) })

        val overrides = records.filterIsInstance<NdjsonArchiveRecord.SingleMessageOverride>()
        assertEquals(listOf("sms:101"), overrides.map { it.record.messageId })
        assertTrue(overrides.all { isCanonicalFingerprint(it.record.messageFingerprint) })

        val savedOffers = records.filterIsInstance<NdjsonArchiveRecord.SavedOfferBookmark>()
        assertEquals(listOf("offer-recent"), savedOffers.map { it.record.offerId })
        assertTrue(savedOffers.all { isCanonicalFingerprint(it.record.sourceMessageFingerprint) })

        assertEquals(listOf("thread:10"), records.filterIsInstance<NdjsonArchiveRecord.ThreadTriageState>().map { it.record.threadKey })
        assertEquals(
            listOf("thread:10"),
            records.filterIsInstance<NdjsonArchiveRecord.ConversationNotificationPreference>().map { it.record.threadKey },
        )
        assertEquals(listOf("thread:10"), records.filterIsInstance<NdjsonArchiveRecord.ThreadCustomization>().map { it.record.threadKey })
        assertEquals(listOf("thread:10"), records.filterIsInstance<NdjsonArchiveRecord.ThreadAutoDeleteTimer>().map { it.record.threadKey })
        assertEquals(
            listOf("sched-recent"),
            records.filterIsInstance<NdjsonArchiveRecord.PendingScheduledSms>().map { it.record.scheduleUuid },
        )
        assertEquals(listOf(10L), records.filterIsInstance<NdjsonArchiveRecord.VaultedThread>().map { it.record.threadId })
        assertEquals(
            listOf(501L),
            records.filterIsInstance<NdjsonArchiveRecord.SuppressionTombstone>().map { it.record.originalMessageMetaId },
        )
    }

    private fun assertDateRangeFinanceAndReminderRecords(records: List<NdjsonArchiveRecord>) {
        val reminders = records.filterIsInstance<NdjsonArchiveRecord.Reminder>()
        assertEquals(setOf("rem-msg-recent", "rem-standalone-recent"), reminders.map { it.record.id }.toSet())
        assertTrue(isCanonicalFingerprint(reminders.first { it.record.id == "rem-msg-recent" }.sourceMessageFingerprint))

        val finances = records.filterIsInstance<NdjsonArchiveRecord.Finance>()
        assertEquals(setOf("txn_101", "txn_102", "txn_104"), finances.map { it.record.id }.toSet())
        assertTrue(finances.all { isCanonicalFingerprint(it.sourceMessageFingerprint) })

        val txOverrides = records.filterIsInstance<NdjsonArchiveRecord.PassbookTransactionOverride>()
        assertEquals(listOf("txn_101"), txOverrides.map { it.record.transactionId })
        assertTrue(txOverrides.all { isCanonicalFingerprint(it.record.sourceMessageFingerprint) })

        val catOverrides = records.filterIsInstance<NdjsonArchiveRecord.PassbookCategoryOverride>()
        assertEquals(listOf("txn_101"), catOverrides.map { it.record.transactionId })
        assertTrue(catOverrides.all { isCanonicalFingerprint(it.record.sourceMessageFingerprint) })

        val annotations = records.filterIsInstance<NdjsonArchiveRecord.PassbookTransactionAnnotation>()
        assertEquals(listOf("txn_101"), annotations.map { it.record.transactionId })
        assertTrue(annotations.all { isCanonicalFingerprint(it.record.sourceMessageFingerprint) })

        val refundLinks = records.filterIsInstance<NdjsonArchiveRecord.PassbookRefundLink>()
        assertEquals(listOf("txn_102"), refundLinks.map { it.record.refundTransactionId })
        assertTrue(refundLinks.all { isCanonicalFingerprint(it.record.refundSourceMessageFingerprint) })
        assertTrue(refundLinks.all { isCanonicalFingerprint(it.record.debitSourceMessageFingerprint) })

        val smartReminders = records.filterIsInstance<NdjsonArchiveRecord.PassbookSmartReminder>()
        assertEquals(listOf("smart-recent"), smartReminders.map { it.record.reminderId })
        assertTrue(smartReminders.all { isCanonicalFingerprint(it.record.sourceMessageFingerprint) })

        assertEquals(listOf("cash-recent"), records.filterIsInstance<NdjsonArchiveRecord.PassbookManualCashExpense>().map { it.record.id })
        assertEquals(
            listOf(currentYearMonth),
            records.filterIsInstance<NdjsonArchiveRecord.PassbookMonthlyBudget>().map { it.record.yearMonth },
        )
        assertEquals(
            listOf("netflix"),
            records.filterIsInstance<NdjsonArchiveRecord.PassbookRecurringCommitment>().map { it.record.merchantKey },
        )
        assertEquals(1, records.count { it is NdjsonArchiveRecord.PassbookHiddenAccount })
        assertEquals(1, records.count { it is NdjsonArchiveRecord.PassbookAccountNickname })
    }

    @Test
    fun `conversation-scoped backup excludes unrelated threads, global account metadata, and standalone finance records`() =
        runBlocking {
            val fixture = ScopedBackupTestFixtures.buildFullDataset()
            val records =
                runBackupAndReadRecords(
                    fixture = fixture,
                    selection =
                        BackupContentSelection(
                            includeMmsAttachments = true,
                            includeReminders = true,
                            includeFinance = true,
                            dateRangePreset = BackupDateRangePreset.ALL_TIME,
                            includedThreadIds = setOf(10L),
                        ),
                )

            val exportedSmsIds = records.filterIsInstance<NdjsonArchiveRecord.Sms>().map { it.record.providerMessageId }.toSet()
            assertEquals(setOf(101L, 102L), exportedSmsIds)

            val finances = records.filterIsInstance<NdjsonArchiveRecord.Finance>()
            assertEquals(setOf("txn_101", "txn_102"), finances.map { it.record.id }.toSet())
            assertTrue(finances.all { isCanonicalFingerprint(it.sourceMessageFingerprint) })
            assertEquals(listOf("thread:10"), records.filterIsInstance<NdjsonArchiveRecord.ThreadTriageState>().map { it.record.threadKey })
            assertEquals(listOf(10L), records.filterIsInstance<NdjsonArchiveRecord.VaultedThread>().map { it.record.threadId })
            assertEquals(listOf("rem-msg-recent"), records.filterIsInstance<NdjsonArchiveRecord.Reminder>().map { it.record.id })

            assertEquals(0, records.count { it is NdjsonArchiveRecord.PassbookHiddenAccount })
            assertEquals(0, records.count { it is NdjsonArchiveRecord.PassbookAccountNickname })
            assertEquals(0, records.count { it is NdjsonArchiveRecord.PassbookManualCashExpense })
            assertEquals(0, records.count { it is NdjsonArchiveRecord.PassbookMonthlyBudget })
            assertEquals(0, records.count { it is NdjsonArchiveRecord.PassbookRecurringCommitment })
        }

    @Test
    fun `date-scoped backup exports old recurring budgets with rollover policies while filtering out-of-window month rows`() =
        runBlocking {
            val (fixture, expectedDateScopedBudgets) = buildRecurringBudgetFixture()
            val dateScopedRecords =
                runBackupAndReadRecords(
                    fixture = fixture,
                    selection =
                        BackupContentSelection(
                            includeMmsAttachments = true,
                            includeReminders = true,
                            includeFinance = true,
                            dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                        ),
                )
            val exportedBudgets =
                dateScopedRecords
                    .filterIsInstance<NdjsonArchiveRecord.PassbookMonthlyBudget>()
                    .map { it.record }
            assertEquals(expectedDateScopedBudgets, exportedBudgets)
        }

    @Test
    fun `thread-scoped backup excludes recurring budgets as well as monthly budgets`() =
        runBlocking {
            val (fixture, _) = buildRecurringBudgetFixture()
            val threadScopedRecords =
                runBackupAndReadRecords(
                    fixture = fixture,
                    selection =
                        BackupContentSelection(
                            includeMmsAttachments = true,
                            includeReminders = true,
                            includeFinance = true,
                            dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                            includedThreadIds = setOf(10L),
                        ),
                )
            assertEquals(0, threadScopedRecords.count { it is NdjsonArchiveRecord.PassbookMonthlyBudget })
        }

    private fun buildRecurringBudgetFixture(): Pair<ScopedBackupDatasetFixture, List<PassbookMonthlyBudgetBackupRecord>> {
        val recurringOverall =
            PassbookMonthlyBudgetBackupRecord(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 2_500_000L,
                updatedAtEpochMillis = ScopedBackupTestFixtures.OLD_MS,
                rolloverPolicy = PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_ONLY,
                rolloverStartYearMonth = ScopedBackupTestFixtures.oldYearMonth,
            )
        val recurringCategory =
            PassbookMonthlyBudgetBackupRecord(
                scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey("DINING"),
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 600_000L,
                updatedAtEpochMillis = ScopedBackupTestFixtures.OLD_MS,
                rolloverPolicy = PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_AND_DEFICIT,
                rolloverStartYearMonth = ScopedBackupTestFixtures.oldYearMonth,
            )
        val currentMonthBudget =
            PassbookMonthlyBudgetBackupRecord(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = currentYearMonth,
                limitPaise = 2_000_000L,
                updatedAtEpochMillis = ScopedBackupTestFixtures.RECENT_MS,
            )
        val oldMonthBudget =
            PassbookMonthlyBudgetBackupRecord(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = ScopedBackupTestFixtures.oldYearMonth,
                limitPaise = 1_500_000L,
                updatedAtEpochMillis = ScopedBackupTestFixtures.OLD_MS,
            )
        val fixture =
            ScopedBackupTestFixtures.buildFullDataset().copy(
                passbookMonthlyBudgets = listOf(recurringOverall, recurringCategory, currentMonthBudget, oldMonthBudget),
            )
        return fixture to listOf(recurringOverall, recurringCategory, currentMonthBudget)
    }

    @Test
    fun `unfiltered full backup preserves complete export of all global Passbook and metadata datasets`() =
        runBlocking {
            val fixture = ScopedBackupTestFixtures.buildFullDataset()
            val records =
                runBackupAndReadRecords(
                    fixture = fixture,
                    selection = BackupContentSelection(),
                )

            assertEquals(4, records.count { it is NdjsonArchiveRecord.Sms })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.StarredMessage })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PinnedMessage })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.SingleMessageOverride })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.SavedOfferBookmark })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.ThreadTriageState })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.ConversationNotificationPreference })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.ThreadCustomization })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.ThreadAutoDeleteTimer })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PendingScheduledSms })
            assertEquals(4, records.count { it is NdjsonArchiveRecord.Reminder })
            assertEquals(4, records.count { it is NdjsonArchiveRecord.Finance })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookTransactionOverride })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookCategoryOverride })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookTransactionAnnotation })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookRefundLink })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookSmartReminder })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookManualCashExpense })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookMonthlyBudget })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookRecurringCommitment })
            assertEquals(1, records.count { it is NdjsonArchiveRecord.PassbookHiddenAccount })
            assertEquals(1, records.count { it is NdjsonArchiveRecord.PassbookAccountNickname })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.VaultedThread })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.SuppressionTombstone })
        }

    @Test
    fun `cross-device restore relinks scoped telephony-backed finance records via canonical fingerprints`() =
        runBlocking {
            val fixture = ScopedBackupTestFixtures.buildFullDataset()
            val records =
                runBackupAndReadRecords(
                    fixture = fixture,
                    selection =
                        BackupContentSelection(
                            includeFinance = true,
                            dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                            includedThreadIds = setOf(10L),
                        ),
                )
            val exportedFinances = records.filterIsInstance<NdjsonArchiveRecord.Finance>()
            assertEquals(2, exportedFinances.size)

            val fpToNewDeviceProviderId =
                exportedFinances
                    .mapIndexed { index, financeEnvelope ->
                        val fp = checkNotNull(financeEnvelope.sourceMessageFingerprint)
                        fp to (9001L + index)
                    }.toMap()

            val application = ApplicationProvider.getApplicationContext<Application>()
            val database =
                Room
                    .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor { it.run() }
                    .setTransactionExecutor { it.run() }
                    .build()
            try {
                val restoreStore =
                    PersistentSmsRestoreStore(
                        context = application,
                        databaseProvider = Provider { database },
                        smsRoleController = AlwaysDefaultSmsRoleController,
                        logger = PrivacySafeLogger(),
                        scheduleCoordinatorProvider = null,
                        dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                        providerGateway = null,
                        attachmentCrypto = null,
                        externalPreferencesContributors = emptySet(),
                    )
                val inserted =
                    restoreStore.replaceFinanceTransactionsWithSourceLinks(
                        transactions = exportedFinances.map { it.record },
                        resolveSmsProviderId = { fp -> fpToNewDeviceProviderId[fp] },
                    )
                assertEquals(2, inserted)
                assertEquals(setOf("txn_9001", "txn_9002"), database.passbookDao().getTransactionIdsSnapshot().toSet())
            } finally {
                database.close()
            }
        }

    @Test
    fun `DeviceBackupPreEstimator marks isScopeFiltered accurately for scoped vs unfiltered selections`() =
        runBlocking {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val database = PrivateSmsDatabase.buildInMemoryForTest(application)
            try {
                val estimator =
                    DeviceBackupPreEstimator(
                        context = application,
                        databaseProvider = Provider { database },
                        dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                        storageSpaceProvider = { 500L * 1024L * 1024L },
                        requireReadSmsPermissionCheck = false,
                    )
                val unfiltered = estimator.estimateBackup(BackupContentSelection(), nowMs)
                assertFalse(unfiltered.isScopeFiltered)

                val dateScoped =
                    estimator.estimateBackup(
                        BackupContentSelection(dateRangePreset = BackupDateRangePreset.LAST_30_DAYS),
                        nowMs,
                    )
                assertTrue(dateScoped.isScopeFiltered)

                val threadScopedEmpty =
                    estimator.estimateBackup(
                        BackupContentSelection(includedThreadIds = setOf(999L)),
                        nowMs,
                    )
                assertTrue(threadScopedEmpty.isScopeFiltered)
                assertTrue(
                    "Empty conversation-scoped estimate should not inflate finance/reminder bytes",
                    threadScopedEmpty.estimatedTotalArchiveBytes < unfiltered.estimatedTotalArchiveBytes,
                )

                val clutterOnly =
                    estimator.estimateBackup(
                        BackupContentSelection(excludeOtp = true, excludePromotions = true, excludeSpam = true),
                        nowMs,
                    )
                assertFalse(clutterOnly.isScopeFiltered)

                val clutterWithDate =
                    estimator.estimateBackup(
                        BackupContentSelection(
                            dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                            excludeOtp = true,
                            excludePromotions = true,
                        ),
                        nowMs,
                    )
                assertTrue(clutterWithDate.isScopeFiltered)
            } finally {
                database.close()
            }
        }

    @Test
    fun `All-Time backup with clutter exclusions preserves full Passbook, metadata, reminders, and purged tombstones`() =
        runBlocking {
            val base = ScopedBackupTestFixtures.buildFullDataset()
            val fixture =
                base.copy(
                    // Simulate source SMS 103 deleted and vault meta 502 purged from trash
                    smsMessages = base.smsMessages.filterNot { it.providerMessageId == 103L },
                    vaultTrashSmsMessages = base.vaultTrashSmsMessages.filterNot { it.originalMessageMetaId == 502L },
                )
            val records =
                runBackupAndReadRecords(
                    fixture = fixture,
                    selection = BackupContentSelection(excludeOtp = true, excludePromotions = true, excludeSpam = true),
                )

            assertEquals(3, records.count { it is NdjsonArchiveRecord.Sms })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.StarredMessage })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PinnedMessage })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.SingleMessageOverride })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.SavedOfferBookmark })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PendingScheduledSms })
            assertEquals(4, records.count { it is NdjsonArchiveRecord.Reminder })
            assertEquals(4, records.count { it is NdjsonArchiveRecord.Finance })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookTransactionOverride })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookCategoryOverride })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookTransactionAnnotation })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookRefundLink })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookSmartReminder })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.PassbookMonthlyBudget })
            assertEquals(2, records.count { it is NdjsonArchiveRecord.VaultedThread })
            assertEquals(
                setOf(501L, 502L),
                records
                    .filterIsInstance<NdjsonArchiveRecord.SuppressionTombstone>()
                    .map {
                        it.record.originalMessageMetaId
                    }.toSet(),
            )
        }

    @Test
    fun `date-scoped backup with clutter exclusions still enforces date isolation on non-telephony datasets`() =
        runBlocking {
            val fixture = ScopedBackupTestFixtures.buildFullDataset()
            val records =
                runBackupAndReadRecords(
                    fixture = fixture,
                    selection =
                        BackupContentSelection(
                            includeMmsAttachments = true,
                            includeReminders = true,
                            includeFinance = true,
                            dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                            excludeOtp = true,
                            excludePromotions = true,
                            excludeSpam = true,
                        ),
                )

            assertDateRangeMetadataAndVaultRecords(records)
            assertDateRangeFinanceAndReminderRecords(records)
        }

    private suspend fun runBackupAndReadRecords(
        fixture: ScopedBackupDatasetFixture,
        selection: BackupContentSelection,
    ): List<NdjsonArchiveRecord> {
        val safDir = tempFolder.newFolder("saf_${System.nanoTime()}")
        val gateway =
            DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission("content://test/scoped_finance")
            }
        val safStorage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
        val configRepo =
            FixtureBackupConfigRepository(
                fixture = fixture,
                safConfig =
                    SafFolderConfig(
                        treeUri = "content://test/scoped_finance",
                        displayPath = "Documents/ScopedFinance",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
                initialSelection = selection,
            )
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = PrivacySafeLogger(),
                argon2Config = fastArgon2,
                dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            )
        val report = orchestrator.runBackupNow(nowMs)
        val archiveName = report.safResult.writtenEntry.name
        val records = mutableListOf<NdjsonArchiveRecord>()
        gateway.openArchiveInputStream("content://test/scoped_finance", archiveName).use { encryptedIn ->
            StreamingBackupEngine().readAuthenticatedStream(
                encryptedInputStream = encryptedIn,
                credential = BackupUnlockCredential.Passphrase(configRepo.getPassphraseChars()),
            ) { decryptingStream, _ ->
                BackupArchiveNdjsonCodec.forEachRecord(decryptingStream) { record ->
                    records.add(record)
                }
            }
        }
        assertNotNull(records.firstOrNull { it is NdjsonArchiveRecord.Header })
        return records
    }
}
