package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreSession
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.isCanonicalFingerprint
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InputStream
import javax.inject.Provider
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookIouAndSavingsBackupHistoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var targetDb: PrivateSmsDatabase

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val nowMs = 1_797_000_000_000L
    private val recentMs = nowMs - 5L * 24L * 60L * 60L * 1000L
    private val olderRecentMs = nowMs - 10L * 24L * 60L * 60L * 1000L
    private val oldMs = nowMs - 90L * 24L * 60L * 60L * 1000L
    private val veryOldMs = nowMs - 150L * 24L * 60L * 60L * 1000L

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        targetDb =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (targetDb.isOpen) targetDb.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `IOU export populates SMS fingerprints and cross-device restore remaps provider IDs while preserving manual IDs`() =
        runBlocking {
            val lendSms =
                SmsMessageRecord(
                    address = "VM-HDFCBK",
                    timestampEpochMs = recentMs - 2_000L,
                    body = "Rs 2000 debited from A/c 1234 to Rahul via UPI",
                    smsType = 1,
                    providerMessageId = 101L,
                )
            val repaySms =
                SmsMessageRecord(
                    address = "VM-HDFCBK",
                    timestampEpochMs = recentMs - 1_000L,
                    body = "Rs 800 credited to A/c 1234 from Rahul via UPI",
                    smsType = 1,
                    providerMessageId = 102L,
                )
            val dataSource =
                InMemoryPassbookBackupDataSource(
                    sms = listOf(lendSms, repaySms),
                    threadBySmsId = mapOf(101L to 10L, 102L to 10L),
                    iouEntries =
                        listOf(
                            PassbookIouEntryBackupRecord(
                                iouId = "iou-sms",
                                counterpartyName = "Rahul",
                                normalizedCounterpartyKey = "rahul",
                                direction = "LENT",
                                principalAmountPaise = 200_000L,
                                sourceTransactionId = "txn_sms:101",
                                createdAtEpochMillis = recentMs - 2_000L,
                                updatedAtEpochMillis = recentMs,
                            ),
                            PassbookIouEntryBackupRecord(
                                iouId = "iou-manual",
                                counterpartyName = "Ananya",
                                normalizedCounterpartyKey = "ananya",
                                direction = "BORROWED",
                                principalAmountPaise = 50_000L,
                                sourceTransactionId = "manual_cash_42",
                                createdAtEpochMillis = recentMs - 2_000L,
                                updatedAtEpochMillis = recentMs,
                            ),
                        ),
                    iouSettlementLinks =
                        listOf(
                            PassbookIouSettlementLinkBackupRecord(
                                settlementId = "settle-sms",
                                iouId = "iou-sms",
                                repaymentTransactionId = "txn_102",
                                amountPaise = 80_000L,
                                settledAtEpochMillis = recentMs - 1_000L,
                                createdAtEpochMillis = recentMs - 1_000L,
                                updatedAtEpochMillis = recentMs - 1_000L,
                            ),
                            PassbookIouSettlementLinkBackupRecord(
                                settlementId = "settle-manual",
                                iouId = "iou-manual",
                                repaymentTransactionId = "csv_tx_7",
                                amountPaise = 25_000L,
                                settledAtEpochMillis = recentMs - 500L,
                                createdAtEpochMillis = recentMs - 500L,
                                updatedAtEpochMillis = recentMs - 500L,
                            ),
                        ),
                )

            val (openArchiveStream, passphrase, records) =
                runBackupAndReadRecords(
                    dataSource = dataSource,
                    selection = BackupContentSelection(includeFinance = true),
                )

            val expectedLendFp = MessageDeduplicator.messageFingerprint(lendSms)
            val expectedRepayFp = MessageDeduplicator.messageFingerprint(repaySms)

            val exportedIous = records.filterIsInstance<NdjsonArchiveRecord.PassbookIouEntry>().associateBy { it.record.iouId }
            val exportedLinks =
                records.filterIsInstance<NdjsonArchiveRecord.PassbookIouSettlementLink>().associateBy { it.record.settlementId }

            assertEquals(expectedLendFp, exportedIous.getValue("iou-sms").record.sourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, exportedIous.getValue("iou-sms").record.protocol)
            assertNull(exportedIous.getValue("iou-manual").record.sourceMessageFingerprint)
            assertNull(exportedIous.getValue("iou-manual").record.protocol)

            assertEquals(expectedRepayFp, exportedLinks.getValue("settle-sms").record.sourceMessageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, exportedLinks.getValue("settle-sms").record.protocol)
            assertNull(exportedLinks.getValue("settle-manual").record.sourceMessageFingerprint)
            assertNull(exportedLinks.getValue("settle-manual").record.protocol)

            // Restore on a target device where SMS provider IDs are remapped (101 -> 9101, 102 -> 9102)
            val remappedProviderIds =
                mapOf(
                    expectedLendFp to 9101L,
                    expectedRepayFp to 9102L,
                )
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val logger = PrivacySafeLogger()
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                )
            val restoredEntriesCount =
                restoreStore.restorePassbookIouEntriesBatch(
                    entries = exportedIous.values.map { it.record },
                    resolveSmsProviderId = { fp -> remappedProviderIds[fp] },
                )
            val restoredLinksCount =
                restoreStore.restorePassbookIouSettlementLinksBatch(
                    links = exportedLinks.values.map { it.record },
                    resolveSmsProviderId = { fp -> remappedProviderIds[fp] },
                )
            assertEquals(2, restoredEntriesCount)
            assertEquals(2, restoredLinksCount)

            val persistedEntries = targetDb.passbookIouDao().getAllEntriesSnapshot().associateBy { it.iouId }
            val persistedLinks = targetDb.passbookIouDao().getAllSettlementLinksSnapshot().associateBy { it.settlementId }

            assertEquals("txn_sms:9101", persistedEntries.getValue("iou-sms").sourceTransactionId)
            assertEquals("manual_cash_42", persistedEntries.getValue("iou-manual").sourceTransactionId)
            assertEquals("txn_9102", persistedLinks.getValue("settle-sms").repaymentTransactionId)
            assertEquals("csv_tx_7", persistedLinks.getValue("settle-manual").repaymentTransactionId)

            // Also verify full BackupRestoreManager pipeline passes session::resolveSmsProviderIdByFingerprint
            val freshDb =
                Room
                    .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor { it.run() }
                    .setTransactionExecutor { it.run() }
                    .build()
            try {
                val delegateStore =
                    PersistentSmsRestoreStore(
                        context = application,
                        databaseProvider = Provider { freshDb },
                        smsRoleController = AlwaysDefaultSmsRoleController,
                        logger = logger,
                        dispatcherProvider = dispatcherProvider,
                    )
                val managerStore =
                    object : SmsRestoreStore by delegateStore {
                        override fun openSmsRestoreSession(): SmsRestoreSession {
                            val realSession = delegateStore.openSmsRestoreSession()
                            return object : SmsRestoreSession by realSession {
                                override fun resolveSmsProviderIdByFingerprint(fingerprint: String): Long? =
                                    remappedProviderIds[fingerprint] ?: realSession.resolveSmsProviderIdByFingerprint(fingerprint)
                            }
                        }
                    }
                val restoreManager =
                    BackupRestoreManager(
                        store = managerStore,
                        logger = logger,
                        dispatcherProvider = dispatcherProvider,
                    )
                val outcome =
                    restoreManager.restoreFromArchiveStream(
                        openArchiveStream = openArchiveStream,
                        credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                        conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                        contentSelection = RestoreContentSelection(includeSms = true, includeFinance = true),
                    )
                assertTrue("Expected Completed but got $outcome", outcome is RestoreOutcome.Completed)
                val managerEntries = freshDb.passbookIouDao().getAllEntriesSnapshot().associateBy { it.iouId }
                val managerLinks = freshDb.passbookIouDao().getAllSettlementLinksSnapshot().associateBy { it.settlementId }
                assertEquals("txn_sms:9101", managerEntries.getValue("iou-sms").sourceTransactionId)
                assertEquals("manual_cash_42", managerEntries.getValue("iou-manual").sourceTransactionId)
                assertEquals("txn_9102", managerLinks.getValue("settle-sms").repaymentTransactionId)
                assertEquals("csv_tx_7", managerLinks.getValue("settle-manual").repaymentTransactionId)
            } finally {
                freshDb.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `IOU restore preserves legacy records without fingerprints and clears unresolved fingerprinted links without dropping rows`() =
        runBlocking {
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            val entries =
                listOf(
                    // Legacy backup without fingerprint -> preserve original sourceTransactionId
                    PassbookIouEntryBackupRecord(
                        iouId = "iou-legacy",
                        counterpartyName = "Kiran",
                        normalizedCounterpartyKey = "kiran",
                        direction = "LENT",
                        principalAmountPaise = 100_000L,
                        sourceTransactionId = "txn_sms:55",
                        createdAtEpochMillis = recentMs,
                        updatedAtEpochMillis = recentMs,
                        sourceMessageFingerprint = null,
                        protocol = null,
                    ),
                    // Fingerprinted SMS not present on target device -> keep IOU row, clear dangling link to null
                    PassbookIouEntryBackupRecord(
                        iouId = "iou-missing-sms",
                        counterpartyName = "Meera",
                        normalizedCounterpartyKey = "meera",
                        direction = "BORROWED",
                        principalAmountPaise = 75_000L,
                        sourceTransactionId = "txn_sms:77",
                        createdAtEpochMillis = recentMs,
                        updatedAtEpochMillis = recentMs,
                        sourceMessageFingerprint = "missing-fp-77",
                        protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                    ),
                    // Manual / non-SMS transaction ID -> preserved unchanged
                    PassbookIouEntryBackupRecord(
                        iouId = "iou-cash",
                        counterpartyName = "Vikram",
                        normalizedCounterpartyKey = "vikram",
                        direction = "LENT",
                        principalAmountPaise = 30_000L,
                        sourceTransactionId = "CASH-42",
                        createdAtEpochMillis = recentMs,
                        updatedAtEpochMillis = recentMs,
                    ),
                )
            val links =
                listOf(
                    PassbookIouSettlementLinkBackupRecord(
                        settlementId = "settle-legacy",
                        iouId = "iou-legacy",
                        repaymentTransactionId = "txn_66",
                        amountPaise = 40_000L,
                        settledAtEpochMillis = recentMs,
                        createdAtEpochMillis = recentMs,
                        updatedAtEpochMillis = recentMs,
                        sourceMessageFingerprint = null,
                        protocol = null,
                    ),
                    PassbookIouSettlementLinkBackupRecord(
                        settlementId = "settle-missing-sms",
                        iouId = "iou-missing-sms",
                        repaymentTransactionId = "txn_88",
                        amountPaise = 20_000L,
                        settledAtEpochMillis = recentMs,
                        createdAtEpochMillis = recentMs,
                        updatedAtEpochMillis = recentMs,
                        sourceMessageFingerprint = "missing-fp-88",
                        protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                    ),
                )

            assertEquals(3, restoreStore.restorePassbookIouEntriesBatch(entries) { null })
            assertEquals(2, restoreStore.restorePassbookIouSettlementLinksBatch(links) { null })

            val persistedEntries = targetDb.passbookIouDao().getAllEntriesSnapshot().associateBy { it.iouId }
            val persistedLinks = targetDb.passbookIouDao().getAllSettlementLinksSnapshot().associateBy { it.settlementId }

            assertEquals("txn_sms:55", persistedEntries.getValue("iou-legacy").sourceTransactionId)
            assertNull(persistedEntries.getValue("iou-missing-sms").sourceTransactionId)
            assertEquals("CASH-42", persistedEntries.getValue("iou-cash").sourceTransactionId)

            assertEquals("txn_66", persistedLinks.getValue("settle-legacy").repaymentTransactionId)
            assertNull(persistedLinks.getValue("settle-missing-sms").repaymentTransactionId)
        }

    @Test
    @Suppress("LongMethod")
    fun `date-scoped export preserves full contribution and settlement history for matched parents with zero orphans`() =
        runBlocking {
            val recentRepaySms =
                SmsMessageRecord(
                    address = "VM-HDFCBK",
                    timestampEpochMs = recentMs,
                    body = "Rs 500 credited to A/c 1234 from Dev via UPI",
                    smsType = 1,
                    providerMessageId = 201L,
                )
            val dataSource =
                InMemoryPassbookBackupDataSource(
                    sms = listOf(recentRepaySms),
                    threadBySmsId = mapOf(201L to 20L),
                    savingsGoals =
                        listOf(
                            // Parent updated recently, has older contribution outside 30-day window
                            PassbookSavingsGoalBackupRecord(
                                goalId = "goal-parent-recent",
                                name = "Emergency Fund",
                                targetAmountPaise = 500_000L,
                                createdAtEpochMillis = veryOldMs,
                                updatedAtEpochMillis = recentMs,
                            ),
                            // Parent updated long ago, has one recent contribution and one older contribution
                            PassbookSavingsGoalBackupRecord(
                                goalId = "goal-child-recent",
                                name = "Laptop Fund",
                                targetAmountPaise = 300_000L,
                                createdAtEpochMillis = veryOldMs,
                                updatedAtEpochMillis = oldMs,
                            ),
                            // Neither parent nor children match 30-day window
                            PassbookSavingsGoalBackupRecord(
                                goalId = "goal-all-old",
                                name = "Completed Trip",
                                targetAmountPaise = 100_000L,
                                createdAtEpochMillis = veryOldMs,
                                updatedAtEpochMillis = oldMs,
                            ),
                        ),
                    savingsContributions =
                        listOf(
                            PassbookSavingsGoalContributionBackupRecord(
                                contributionId = "c-parent-old",
                                goalId = "goal-parent-recent",
                                amountPaise = 150_000L,
                                occurredAtEpochMillis = oldMs,
                                createdAtEpochMillis = oldMs,
                                updatedAtEpochMillis = oldMs,
                            ),
                            PassbookSavingsGoalContributionBackupRecord(
                                contributionId = "c-child-old",
                                goalId = "goal-child-recent",
                                amountPaise = 100_000L,
                                occurredAtEpochMillis = veryOldMs,
                                createdAtEpochMillis = veryOldMs,
                                updatedAtEpochMillis = veryOldMs,
                            ),
                            PassbookSavingsGoalContributionBackupRecord(
                                contributionId = "c-child-recent",
                                goalId = "goal-child-recent",
                                amountPaise = 50_000L,
                                occurredAtEpochMillis = recentMs,
                                createdAtEpochMillis = recentMs,
                                updatedAtEpochMillis = recentMs,
                            ),
                            PassbookSavingsGoalContributionBackupRecord(
                                contributionId = "c-all-old",
                                goalId = "goal-all-old",
                                amountPaise = 100_000L,
                                occurredAtEpochMillis = oldMs,
                                createdAtEpochMillis = oldMs,
                                updatedAtEpochMillis = oldMs,
                            ),
                            // Orphan contribution in recent window whose parent goal does not exist
                            PassbookSavingsGoalContributionBackupRecord(
                                contributionId = "c-orphan-recent",
                                goalId = "goal-does-not-exist",
                                amountPaise = 25_000L,
                                occurredAtEpochMillis = recentMs,
                                createdAtEpochMillis = recentMs,
                                updatedAtEpochMillis = recentMs,
                            ),
                        ),
                    iouEntries =
                        listOf(
                            // Parent updated recently, has older settlement link
                            PassbookIouEntryBackupRecord(
                                iouId = "iou-parent-recent",
                                counterpartyName = "Aarav",
                                normalizedCounterpartyKey = "aarav",
                                direction = "LENT",
                                principalAmountPaise = 200_000L,
                                createdAtEpochMillis = veryOldMs,
                                updatedAtEpochMillis = recentMs,
                            ),
                            // Parent updated long ago, has one recent settlement link and one older settlement link
                            PassbookIouEntryBackupRecord(
                                iouId = "iou-child-recent",
                                counterpartyName = "Dev",
                                normalizedCounterpartyKey = "dev",
                                direction = "LENT",
                                principalAmountPaise = 150_000L,
                                createdAtEpochMillis = veryOldMs,
                                updatedAtEpochMillis = oldMs,
                            ),
                            // Neither parent nor settlement links match 30-day window
                            PassbookIouEntryBackupRecord(
                                iouId = "iou-all-old",
                                counterpartyName = "Neha",
                                normalizedCounterpartyKey = "neha",
                                direction = "BORROWED",
                                principalAmountPaise = 90_000L,
                                createdAtEpochMillis = veryOldMs,
                                updatedAtEpochMillis = oldMs,
                            ),
                        ),
                    iouSettlementLinks =
                        listOf(
                            PassbookIouSettlementLinkBackupRecord(
                                settlementId = "s-parent-old",
                                iouId = "iou-parent-recent",
                                repaymentTransactionId = null,
                                amountPaise = 50_000L,
                                settledAtEpochMillis = oldMs,
                                createdAtEpochMillis = oldMs,
                                updatedAtEpochMillis = oldMs,
                            ),
                            PassbookIouSettlementLinkBackupRecord(
                                settlementId = "s-child-old",
                                iouId = "iou-child-recent",
                                repaymentTransactionId = null,
                                amountPaise = 40_000L,
                                settledAtEpochMillis = veryOldMs,
                                createdAtEpochMillis = veryOldMs,
                                updatedAtEpochMillis = veryOldMs,
                            ),
                            PassbookIouSettlementLinkBackupRecord(
                                settlementId = "s-child-recent",
                                iouId = "iou-child-recent",
                                repaymentTransactionId = "txn_sms:201",
                                amountPaise = 50_000L,
                                settledAtEpochMillis = recentMs,
                                createdAtEpochMillis = recentMs,
                                updatedAtEpochMillis = recentMs,
                            ),
                            PassbookIouSettlementLinkBackupRecord(
                                settlementId = "s-all-old",
                                iouId = "iou-all-old",
                                repaymentTransactionId = null,
                                amountPaise = 90_000L,
                                settledAtEpochMillis = oldMs,
                                createdAtEpochMillis = oldMs,
                                updatedAtEpochMillis = oldMs,
                            ),
                            // Orphan settlement link in recent window whose parent IOU does not exist
                            PassbookIouSettlementLinkBackupRecord(
                                settlementId = "s-orphan-recent",
                                iouId = "iou-does-not-exist",
                                repaymentTransactionId = null,
                                amountPaise = 10_000L,
                                settledAtEpochMillis = olderRecentMs,
                                createdAtEpochMillis = olderRecentMs,
                                updatedAtEpochMillis = olderRecentMs,
                            ),
                        ),
                )

            val (_, _, dateScopedRecords) =
                runBackupAndReadRecords(
                    dataSource = dataSource,
                    selection =
                        BackupContentSelection(
                            includeFinance = true,
                            dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                        ),
                )

            val exportedGoalIds =
                dateScopedRecords.filterIsInstance<NdjsonArchiveRecord.PassbookSavingsGoal>().map { it.record.goalId }.toSet()
            val exportedContributionIds =
                dateScopedRecords
                    .filterIsInstance<NdjsonArchiveRecord.PassbookSavingsGoalContribution>()
                    .map { it.record.contributionId }
                    .toSet()

            assertEquals(setOf("goal-parent-recent", "goal-child-recent"), exportedGoalIds)
            assertEquals(setOf("c-parent-old", "c-child-old", "c-child-recent"), exportedContributionIds)

            val exportedIouIds =
                dateScopedRecords.filterIsInstance<NdjsonArchiveRecord.PassbookIouEntry>().map { it.record.iouId }.toSet()
            val exportedLinks =
                dateScopedRecords
                    .filterIsInstance<NdjsonArchiveRecord.PassbookIouSettlementLink>()
                    .associateBy { it.record.settlementId }

            assertEquals(setOf("iou-parent-recent", "iou-child-recent"), exportedIouIds)
            assertEquals(setOf("s-parent-old", "s-child-old", "s-child-recent"), exportedLinks.keys)
            assertTrue(isCanonicalFingerprint(exportedLinks.getValue("s-child-recent").record.sourceMessageFingerprint))

            // Thread-scoped export must continue to exclude standalone savings goals and IOUs
            val (_, _, threadScopedRecords) =
                runBackupAndReadRecords(
                    dataSource = dataSource,
                    selection =
                        BackupContentSelection(
                            includeFinance = true,
                            includedThreadIds = setOf(20L),
                        ),
                )
            assertTrue(threadScopedRecords.filterIsInstance<NdjsonArchiveRecord.PassbookSavingsGoal>().isEmpty())
            assertTrue(threadScopedRecords.filterIsInstance<NdjsonArchiveRecord.PassbookSavingsGoalContribution>().isEmpty())
            assertTrue(threadScopedRecords.filterIsInstance<NdjsonArchiveRecord.PassbookIouEntry>().isEmpty())
            assertTrue(threadScopedRecords.filterIsInstance<NdjsonArchiveRecord.PassbookIouSettlementLink>().isEmpty())
        }

    private suspend fun runBackupAndReadRecords(
        dataSource: StreamingBackupDataSource,
        selection: BackupContentSelection,
    ): Triple<() -> InputStream, CharArray, List<NdjsonArchiveRecord>> {
        val safDir = tempFolder.newFolder("saf_${System.nanoTime()}")
        val gateway =
            DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission("content://test/passbook_linked_history")
            }
        val safStorage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
        val passphrase = "passbook-linked-history-test-pass!".toCharArray()
        val configRepo =
            MinimalBackupConfigRepository(
                dataSource = dataSource,
                passphrase = passphrase,
                safConfig =
                    SafFolderConfig(
                        treeUri = "content://test/passbook_linked_history",
                        displayPath = "Documents/PassbookHistory",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
                selection = selection,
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
        gateway.openArchiveInputStream("content://test/passbook_linked_history", archiveName).use { encryptedIn ->
            StreamingBackupEngine().readAuthenticatedStream(
                encryptedInputStream = encryptedIn,
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
            ) { decryptingStream, _ ->
                BackupArchiveNdjsonCodec.forEachRecord(decryptingStream) { record ->
                    records.add(record)
                }
            }
        }
        val openArchiveStream: () -> InputStream = {
            gateway.openArchiveInputStream("content://test/passbook_linked_history", archiveName)
        }
        return Triple(openArchiveStream, passphrase, records)
    }

    private class InMemoryPassbookBackupDataSource(
        private val sms: List<SmsMessageRecord> = emptyList(),
        private val threadBySmsId: Map<Long, Long> = emptyMap(),
        private val savingsGoals: List<PassbookSavingsGoalBackupRecord> = emptyList(),
        private val savingsContributions: List<PassbookSavingsGoalContributionBackupRecord> = emptyList(),
        private val iouEntries: List<PassbookIouEntryBackupRecord> = emptyList(),
        private val iouSettlementLinks: List<PassbookIouSettlementLinkBackupRecord> = emptyList(),
    ) : StreamingBackupDataSource {
        override val schemaVersion: Int = BackupPayload.CURRENT_SCHEMA_VERSION
        override val createdAtEpochMs: Long = 1_797_000_000_000L

        override fun smsMessages(): Flow<SmsMessageRecord> = sms.asFlow()

        override fun smsThreadId(providerMessageId: Long): Long? = threadBySmsId[providerMessageId]

        override fun passbookSavingsGoals(): Flow<PassbookSavingsGoalBackupRecord> = savingsGoals.asFlow()

        override fun passbookSavingsGoalContributions(): Flow<PassbookSavingsGoalContributionBackupRecord> = savingsContributions.asFlow()

        override fun passbookIouEntries(): Flow<PassbookIouEntryBackupRecord> = iouEntries.asFlow()

        override fun passbookIouSettlementLinks(): Flow<PassbookIouSettlementLinkBackupRecord> = iouSettlementLinks.asFlow()
    }

    private class MinimalBackupConfigRepository(
        private val dataSource: StreamingBackupDataSource,
        private val passphrase: CharArray,
        private var safConfig: SafFolderConfig?,
        private var selection: BackupContentSelection,
    ) : BackupConfigRepository {
        private var scheduleConfig = BackupScheduleConfig(keepLastN = 5)
        private var driveStatus = DriveSyncStatus()
        private val recoveryKey = RecoveryKey.generate().printableCode

        override fun getSafFolderConfig(): SafFolderConfig? = safConfig

        override fun updateSafFolderConfig(config: SafFolderConfig?) {
            safConfig = config
        }

        override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus

        override fun updateDriveSyncStatus(status: DriveSyncStatus) {
            driveStatus = status
        }

        override fun getScheduleConfig(): BackupScheduleConfig = scheduleConfig

        override fun updateScheduleConfig(config: BackupScheduleConfig) {
            scheduleConfig = config
        }

        override fun getContentSelection(): BackupContentSelection = selection

        override fun updateContentSelection(selection: BackupContentSelection) {
            this.selection = selection
        }

        override fun getPassphraseChars(): CharArray = passphrase.copyOf()

        override fun getPrintableRecoveryKey(): String = recoveryKey

        override fun getDriveAccessToken(): String? = null

        override fun updateDriveAccessToken(token: String?) = Unit

        override fun isUnmeteredWifiConnected(): Boolean = false

        override fun isNetworkAvailable(): Boolean = false

        override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
            BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

        override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = dataSource
    }
}
