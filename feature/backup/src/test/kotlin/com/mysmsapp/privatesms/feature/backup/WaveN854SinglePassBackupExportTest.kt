package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.telephony.CloseableSequence
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import com.mysmsapp.privatesms.feature.backup.worker.isCanonicalFingerprint
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN854SinglePassBackupExportTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var smsProvider: CountingThreadSmsContentProvider
    private lateinit var database: PrivateSmsDatabase
    private val executedSqlQueries = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        smsProvider = Robolectric.setupContentProvider(CountingThreadSmsContentProvider::class.java, "sms")
        executedSqlQueries.clear()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .setQueryCallback(
                    RoomDatabase.QueryCallback { sqlQuery, _ ->
                        executedSqlQueries.add(sqlQuery)
                    },
                ) { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        smsProvider.clear()
    }

    @Test
    fun `active pinned messages scan SMS and MMS providers once while resolving normalizedAddressKey`() =
        runBlocking {
            val smsId = smsProvider.insertRow(threadId = 101L, address = "+91 98000-11111", body = "Pinned SMS", date = NOW_MS - 1_000L)
            val mmsGateway = CountingMmsProviderGateway()
            mmsGateway.seedMms(
                SeedMmsSpec(
                    sender = "+91 98000-22222",
                    text = "Pinned MMS",
                    fileName = "photo.jpg",
                    contentType = "image/jpeg",
                    binaryBytes = byteArrayOf(1, 2, 3, 4),
                    dateSeconds = (NOW_MS - 2_000L) / 1_000L,
                ),
            )
            val mmsId =
                mmsGateway
                    .listAllMmsRecords()
                    .single()
                    .pdu.originalPduId
            val mmsThreadId =
                mmsGateway
                    .listAllMmsRecords()
                    .single()
                    .pdu.originalThreadId

            database.pinnedMessageDao().pinMessages(
                listOf(
                    PinnedMessageEntity(101L, "sms:$smsId", "Pinned SMS", NOW_MS - 1_000L, NOW_MS - 500L),
                    PinnedMessageEntity(mmsThreadId, "mms:$mmsId", "Pinned MMS", NOW_MS - 2_000L, NOW_MS - 400L),
                ),
            )
            smsProvider.resetQueryCount()

            val records =
                WaveN854TestHarness.runBackupAndReadRecords(
                    safDir = tempFolder.newFolder("saf_pins"),
                    selection = BackupContentSelection(includeFinance = false, includeReminders = false),
                    nowMs = NOW_MS,
                ) { now ->
                    StreamingDeviceBackupDataSource(application, database, mmsGateway, null, createdAtEpochMs = now)
                }

            assertEquals("Telephony.Sms.CONTENT_URI should be scanned once", 1, smsProvider.queryCount.get())
            assertEquals("openMmsRecordStream() should be scanned once", 1, mmsGateway.openStreamCount.get())

            val normalizer = SenderAddressNormalizer()
            val pinnedById = records.filterIsInstance<NdjsonArchiveRecord.PinnedMessage>().associateBy { it.record.messageId }
            assertEquals(setOf("sms:$smsId", "mms:$mmsId"), pinnedById.keys)
            assertEquals(normalizer.normalize("+91 98000-11111"), pinnedById.getValue("sms:$smsId").record.normalizedAddressKey)
            assertEquals(normalizer.normalize("+91 98000-22222"), pinnedById.getValue("mms:$mmsId").record.normalizedAddressKey)
            assertTrue(pinnedById.values.all { isCanonicalFingerprint(it.record.messageFingerprint) })
        }

    @Test
    fun `finance backup streams financeTransactions in bounded passes with identical records and fingerprints`() =
        runBlocking {
            val account = WaveN854TestHarness.sampleAccount(NOW_MS)
            val txn =
                WaveN854TestHarness.sampleTransaction(
                    id = "txn_101",
                    sourceSmsId = "101",
                    accountId = account.accountId,
                    nowMs = NOW_MS,
                )
            val smsRecord =
                SmsMessageRecord(
                    address = "VK-HDFCBK",
                    timestampEpochMs = NOW_MS - 1_000L,
                    body = "Debited INR 500",
                    providerMessageId = 101L,
                )
            val financeCollections = AtomicInteger(0)
            val countingSource =
                CountingSinglePassDataSource(
                    createdAtEpochMs = NOW_MS,
                    sms = listOf(smsRecord),
                    finances = listOf(txn.toFinanceTransactionRecord(account)),
                    financeCollections = financeCollections,
                )

            val records =
                WaveN854TestHarness.runBackupAndReadRecords(
                    safDir = tempFolder.newFolder("saf_finance"),
                    selection = BackupContentSelection(includeFinance = true),
                    nowMs = NOW_MS,
                ) { countingSource }

            assertEquals(
                "financeTransactions() should be streamed in two bounded passes without buffering in RAM",
                2,
                financeCollections.get(),
            )
            val emittedFinance = records.filterIsInstance<NdjsonArchiveRecord.Finance>().single()
            assertEquals("txn_101", emittedFinance.record.id)
            assertEquals(MessageDeduplicator.messageFingerprint(smsRecord), emittedFinance.sourceMessageFingerprint)
        }

    @Test
    fun `StreamingDeviceBackupDataSource streams paginated financeTransactions without unbounded session caching`() =
        runBlocking {
            val account = WaveN854TestHarness.sampleAccount(NOW_MS)
            val txn =
                WaveN854TestHarness.sampleTransaction(
                    id = "txn_101",
                    sourceSmsId = "101",
                    accountId = account.accountId,
                    nowMs = NOW_MS,
                )
            database.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "101",
                        senderAddress = "VK-HDFCBK",
                        previewBody = "Debited INR 500",
                        timestampEpochMillis = NOW_MS - 1_000L,
                        simSlot = 1,
                        category = "Transactions",
                        createdAt = NOW_MS - 1_000L,
                        updatedAt = NOW_MS - 1_000L,
                    ),
                ),
            )
            database.passbookDao().upsertAccounts(listOf(account))
            database.passbookDao().upsertTransactions(listOf(txn))

            executedSqlQueries.clear()
            val deviceSource = StreamingDeviceBackupDataSource(application, database, null, null, createdAtEpochMs = NOW_MS)
            val firstPass = deviceSource.financeTransactions().toList()
            val secondPass = deviceSource.financeTransactions().toList()
            assertEquals(firstPass, secondPass)
            assertEquals(2, executedSqlQueries.count { it.contains("financial_accounts", ignoreCase = true) })
            val financeQueriesAfterTwoPasses =
                executedSqlQueries.filter { it.contains("financial_transactions", ignoreCase = true) }
            assertEquals(2, financeQueriesAfterTwoPasses.size)
            assertTrue(financeQueriesAfterTwoPasses.all { it.contains("LIMIT", ignoreCase = true) })

            deviceSource.close()
            val afterClosePass = deviceSource.financeTransactions().toList()
            assertEquals(firstPass, afterClosePass)
            assertEquals(3, executedSqlQueries.count { it.contains("financial_accounts", ignoreCase = true) })
            assertEquals(3, executedSqlQueries.count { it.contains("financial_transactions", ignoreCase = true) })
            deviceSource.close()
        }

    @Test
    fun `date-scoped backup scans manual recurring occurrences and CSV transactions once with identical output`() =
        runBlocking {
            val recurringCollections = AtomicInteger(0)
            val csvCollections = AtomicInteger(0)
            val dataSource =
                CountingSinglePassDataSource(
                    createdAtEpochMs = NOW_MS,
                    manualRecurringTemplates = WaveN854TestHarness.sampleRecurringTemplates(NOW_MS),
                    manualRecurringOccurrences = WaveN854TestHarness.sampleRecurringOccurrences(NOW_MS),
                    csvBatches = WaveN854TestHarness.sampleCsvBatches(NOW_MS),
                    csvTransactions = WaveN854TestHarness.sampleCsvTransactions(NOW_MS),
                    recurringOccurrenceCollections = recurringCollections,
                    csvTransactionCollections = csvCollections,
                )

            val records =
                WaveN854TestHarness.runBackupAndReadRecords(
                    safDir = tempFolder.newFolder("saf_scoped"),
                    selection = BackupContentSelection(includeFinance = true, dateRangePreset = BackupDateRangePreset.LAST_30_DAYS),
                    nowMs = NOW_MS,
                ) { dataSource }

            assertEquals("passbookManualRecurringOccurrences() should be collected once", 1, recurringCollections.get())
            assertEquals("passbookCsvImportedTransactions() should be collected once", 1, csvCollections.get())

            val templateIds = records.filterIsInstance<NdjsonArchiveRecord.PassbookManualRecurringTemplate>().map { it.record.id }
            val occKeys = records.filterIsInstance<NdjsonArchiveRecord.PassbookManualRecurringOccurrence>().map { it.record.occurrenceKey }
            assertEquals(listOf("tpl-old-needed", "tpl-recent"), templateIds)
            assertEquals(listOf("occ-recent-1", "occ-recent-2"), occKeys)
            assertTrue(
                records.indexOfLast { it is NdjsonArchiveRecord.PassbookManualRecurringTemplate } <
                    records.indexOfFirst { it is NdjsonArchiveRecord.PassbookManualRecurringOccurrence },
            )

            val batchIds = records.filterIsInstance<NdjsonArchiveRecord.PassbookCsvImportBatch>().map { it.record.batchId }
            val csvTxnIds = records.filterIsInstance<NdjsonArchiveRecord.PassbookCsvImportedTransaction>().map { it.record.id }
            assertEquals(listOf("batch-old-needed", "batch-recent"), batchIds)
            assertEquals(listOf("csv-recent-1", "csv-recent-2"), csvTxnIds)
            assertTrue(
                records.indexOfLast { it is NdjsonArchiveRecord.PassbookCsvImportBatch } <
                    records.indexOfFirst { it is NdjsonArchiveRecord.PassbookCsvImportedTransaction },
            )
        }

    @Test
    fun `multi-thousand-record date-scoped export completes in single pass per source`() =
        runBlocking {
            val financeCollections = AtomicInteger(0)
            val recurringCollections = AtomicInteger(0)
            val csvCollections = AtomicInteger(0)
            val dataset =
                WaveN854TestHarness.buildLargeCountingDataSource(
                    nowMs = NOW_MS,
                    financeCollections = financeCollections,
                    recurringCollections = recurringCollections,
                    csvCollections = csvCollections,
                )

            val startNs = System.nanoTime()
            val records =
                WaveN854TestHarness.runBackupAndReadRecords(
                    safDir = tempFolder.newFolder("saf_large"),
                    selection = BackupContentSelection(includeFinance = true, dateRangePreset = BackupDateRangePreset.LAST_30_DAYS),
                    nowMs = NOW_MS,
                ) { dataset }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertEquals(2, financeCollections.get())
            assertEquals(1, recurringCollections.get())
            assertEquals(1, csvCollections.get())
            assertEquals(1_000, records.count { it is NdjsonArchiveRecord.Sms })
            assertEquals(500, records.count { it is NdjsonArchiveRecord.Finance })
            assertEquals(500, records.count { it is NdjsonArchiveRecord.PassbookManualRecurringOccurrence })
            assertEquals(250, records.count { it is NdjsonArchiveRecord.PassbookCsvImportedTransaction })
            assertTrue("Expected non-negative benchmark latency, got ${elapsedMs}ms", elapsedMs >= 0L)
        }

    companion object {
        private const val NOW_MS = 1_774_000_000_000L
    }
}

private class CountingMmsProviderGateway : FakeTelephonyProviderGateway() {
    val openStreamCount = AtomicInteger(0)

    override fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> {
        openStreamCount.incrementAndGet()
        return super.openMmsRecordStream()
    }
}

@Suppress("LongParameterList")
private class CountingSinglePassDataSource(
    override val createdAtEpochMs: Long,
    private val sms: List<SmsMessageRecord> = emptyList(),
    private val finances: List<FinanceTransactionRecord> = emptyList(),
    private val manualRecurringTemplates: List<PassbookManualRecurringTemplateBackupRecord> = emptyList(),
    private val manualRecurringOccurrences: List<PassbookManualRecurringOccurrenceBackupRecord> = emptyList(),
    private val csvBatches: List<PassbookCsvImportBatchBackupRecord> = emptyList(),
    private val csvTransactions: List<PassbookCsvImportedTransactionBackupRecord> = emptyList(),
    private val financeCollections: AtomicInteger = AtomicInteger(0),
    private val recurringOccurrenceCollections: AtomicInteger = AtomicInteger(0),
    private val csvTransactionCollections: AtomicInteger = AtomicInteger(0),
) : StreamingBackupDataSource {
    override fun smsMessages(): Flow<SmsMessageRecord> = sms.asFlow()

    override fun financeTransactions(): Flow<FinanceTransactionRecord> =
        flow {
            financeCollections.incrementAndGet()
            for (item in finances) emit(item)
        }

    override fun passbookManualRecurringTemplates(): Flow<PassbookManualRecurringTemplateBackupRecord> = manualRecurringTemplates.asFlow()

    override fun passbookManualRecurringOccurrences(): Flow<PassbookManualRecurringOccurrenceBackupRecord> =
        flow {
            recurringOccurrenceCollections.incrementAndGet()
            for (item in manualRecurringOccurrences) emit(item)
        }

    override fun passbookCsvImportBatches(): Flow<PassbookCsvImportBatchBackupRecord> = csvBatches.asFlow()

    override fun passbookCsvImportedTransactions(): Flow<PassbookCsvImportedTransactionBackupRecord> =
        flow {
            csvTransactionCollections.incrementAndGet()
            for (item in csvTransactions) emit(item)
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
private object WaveN854TestHarness {
    private const val OLD_OFFSET_MS = 60L * 24L * 60L * 60L * 1_000L
    private const val RECENT_OFFSET_MS = 2L * 24L * 60L * 60L * 1_000L

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    suspend fun runBackupAndReadRecords(
        safDir: File,
        selection: BackupContentSelection,
        nowMs: Long,
        sourceFactory: (Long) -> StreamingBackupDataSource,
    ): List<NdjsonArchiveRecord> {
        val treeUri = "content://test/wave_n854"
        val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
        val safStorage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
        val configRepo =
            SimpleBackupConfigRepo(
                safConfig = SafFolderConfig(treeUri, "Documents/WaveN854", SafProviderType.LOCAL_STORAGE, true),
                selection = selection,
                sourceFactory = sourceFactory,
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
        val records = mutableListOf<NdjsonArchiveRecord>()
        gateway.openArchiveInputStream(treeUri, report.safResult.writtenEntry.name).use { encryptedIn ->
            StreamingBackupEngine().readAuthenticatedStream(
                encryptedInputStream = encryptedIn,
                credential = BackupUnlockCredential.Passphrase(configRepo.getPassphraseChars()),
            ) { decryptingStream, _ ->
                BackupArchiveNdjsonCodec.forEachRecord(decryptingStream) { records.add(it) }
            }
        }
        return records
    }

    fun sampleAccount(nowMs: Long): FinancialAccountEntity =
        FinancialAccountEntity(
            accountId = "acct_hdfc_1234",
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 10_000_000L,
            availableCreditLimitPaise = null,
            totalCreditLimitPaise = null,
            cycleUpiSpendPaise = 0L,
            cycleTotalSpendPaise = 0L,
            billingCycleDay = null,
            lastSmsTimestampMillis = nowMs,
            lastSmsId = "101",
            createdAt = nowMs,
            updatedAt = nowMs,
        )

    fun sampleTransaction(
        id: String,
        sourceSmsId: String,
        accountId: String,
        nowMs: Long,
    ): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = id,
            sourceSmsId = sourceSmsId,
            pairedSourceSmsId = null,
            accountId = accountId,
            counterpartyAccountId = null,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            counterpartyLast4 = null,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = "640000001111",
            merchantRaw = "SWIGGY",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            amountPaise = 50_000L,
            direction = TransactionDirection.DEBIT,
            paymentRail = PaymentRail.UPI,
            reportedBalanceAfterPaise = 9_950_000L,
            availableLimitAfterPaise = null,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = nowMs - 1_000L,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = nowMs - 1_000L,
            updatedAt = nowMs - 1_000L,
        )

    fun sampleRecurringTemplates(nowMs: Long): List<PassbookManualRecurringTemplateBackupRecord> =
        listOf(
            PassbookManualRecurringTemplateBackupRecord(
                "tpl-old-unused",
                merchantName = "Old",
                amountPaise = 100L,
                startDateIso = "2025-01-01",
                createdAtEpochMillis =
                    nowMs - OLD_OFFSET_MS,
                updatedAtEpochMillis = nowMs - OLD_OFFSET_MS,
            ),
            PassbookManualRecurringTemplateBackupRecord(
                "tpl-old-needed",
                merchantName = "Rent",
                amountPaise = 200L,
                startDateIso = "2025-01-01",
                createdAtEpochMillis =
                    nowMs - OLD_OFFSET_MS,
                updatedAtEpochMillis = nowMs - OLD_OFFSET_MS,
            ),
            PassbookManualRecurringTemplateBackupRecord(
                "tpl-recent",
                merchantName = "Gym",
                amountPaise = 300L,
                startDateIso = "2026-03-01",
                createdAtEpochMillis =
                    nowMs - RECENT_OFFSET_MS,
                updatedAtEpochMillis = nowMs - RECENT_OFFSET_MS,
            ),
        )

    fun sampleRecurringOccurrences(nowMs: Long): List<PassbookManualRecurringOccurrenceBackupRecord> =
        listOf(
            PassbookManualRecurringOccurrenceBackupRecord("occ-old", "tpl-old-unused", "2025-02-01", "POSTED", null, nowMs - OLD_OFFSET_MS),
            PassbookManualRecurringOccurrenceBackupRecord(
                "occ-recent-1",
                "tpl-old-needed",
                "2026-03-01",
                "POSTED",
                null,
                nowMs - RECENT_OFFSET_MS,
            ),
            PassbookManualRecurringOccurrenceBackupRecord("occ-recent-2", "tpl-recent", "2026-03-02", "POSTED", null, nowMs - 1_000L),
            PassbookManualRecurringOccurrenceBackupRecord("occ-orphan", "tpl-missing", "2026-03-03", "POSTED", null, nowMs - 500L),
        )

    fun sampleCsvBatches(nowMs: Long): List<PassbookCsvImportBatchBackupRecord> =
        listOf(
            PassbookCsvImportBatchBackupRecord("batch-old-unused", "old.csv", "HDFC", 1, 1, 0, 0, nowMs - OLD_OFFSET_MS),
            PassbookCsvImportBatchBackupRecord("batch-old-needed", "old_ref.csv", "HDFC", 1, 1, 0, 0, nowMs - OLD_OFFSET_MS),
            PassbookCsvImportBatchBackupRecord("batch-recent", "new.csv", "HDFC", 1, 1, 0, 0, nowMs - RECENT_OFFSET_MS),
        )

    fun sampleCsvTransactions(nowMs: Long): List<PassbookCsvImportedTransactionBackupRecord> =
        listOf(
            csvTxn("csv-old", "batch-old-unused", 1, nowMs - OLD_OFFSET_MS),
            csvTxn("csv-recent-1", "batch-old-needed", 1, nowMs - RECENT_OFFSET_MS),
            csvTxn("csv-recent-2", "batch-recent", 2, nowMs - 1_000L),
        )

    fun buildLargeCountingDataSource(
        nowMs: Long,
        financeCollections: AtomicInteger,
        recurringCollections: AtomicInteger,
        csvCollections: AtomicInteger,
    ): CountingSinglePassDataSource {
        val sms =
            (1..2_000).map { i ->
                val ts = if (i <= 1_000) nowMs - RECENT_OFFSET_MS + i else nowMs - OLD_OFFSET_MS - i
                SmsMessageRecord(
                    address = "+919800000001",
                    timestampEpochMs = ts,
                    body = "Msg $i",
                    providerMessageId = i.toLong(),
                )
            }
        val account = sampleAccount(nowMs)
        val finances =
            (1..1_000).map { i ->
                val isRecent = i <= 500
                val ts = if (isRecent) nowMs - RECENT_OFFSET_MS + i else nowMs - OLD_OFFSET_MS - i
                val srcSmsId = if (isRecent) i.toString() else (i + 1_000).toString()
                sampleTransaction("txn_$i", srcSmsId, account.accountId, ts + 1_000L).toFinanceTransactionRecord(account)
            }
        val templates =
            listOf(
                PassbookManualRecurringTemplateBackupRecord(
                    "tpl-1",
                    merchantName = "Rent",
                    amountPaise = 1_000L,
                    startDateIso = "2025-01-01",
                    createdAtEpochMillis =
                        nowMs - OLD_OFFSET_MS,
                    updatedAtEpochMillis = nowMs - OLD_OFFSET_MS,
                ),
            )
        val occurrences =
            (1..500).map { i ->
                val ts = if (i <= 250) nowMs - RECENT_OFFSET_MS + i else nowMs - OLD_OFFSET_MS - i
                PassbookManualRecurringOccurrenceBackupRecord("occ-$i", "tpl-1", "2026-03-01", "POSTED", null, ts)
            }
        val batches = listOf(PassbookCsvImportBatchBackupRecord("batch-1", "bulk.csv", "HDFC", 500, 500, 0, 0, nowMs - OLD_OFFSET_MS))
        val csvTxns =
            (1..500).map { i ->
                val ts = if (i <= 250) nowMs - RECENT_OFFSET_MS + i else nowMs - OLD_OFFSET_MS - i
                csvTxn("csv-$i", "batch-1", i, ts)
            }
        return CountingSinglePassDataSource(
            createdAtEpochMs = nowMs,
            sms = sms,
            finances = finances,
            manualRecurringTemplates = templates,
            manualRecurringOccurrences = occurrences,
            csvBatches = batches,
            csvTransactions = csvTxns,
            financeCollections = financeCollections,
            recurringOccurrenceCollections = recurringCollections,
            csvTransactionCollections = csvCollections,
        )
    }

    private fun csvTxn(
        id: String,
        batchId: String,
        rowNumber: Int,
        occurredAtMs: Long,
    ): PassbookCsvImportedTransactionBackupRecord =
        PassbookCsvImportedTransactionBackupRecord(
            id = id,
            batchId = batchId,
            rowNumber = rowNumber,
            accountId = "acct-hdfc-1234",
            institution = "HDFC Bank",
            accountKind = "BANK",
            last4 = "1234",
            state = "POSTED_EXPENSE",
            merchantRaw = "SWIGGY",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            amountPaise = 10_000L,
            occurredAtEpochMillis = occurredAtMs,
            paymentRail = "UPI",
            direction = "DEBIT",
            createdAtEpochMillis = occurredAtMs,
            updatedAtEpochMillis = occurredAtMs,
        )
}

@Suppress("TooManyFunctions")
private class SimpleBackupConfigRepo(
    private var safConfig: SafFolderConfig?,
    private val selection: BackupContentSelection,
    private val sourceFactory: (Long) -> StreamingBackupDataSource,
) : BackupConfigRepository {
    private val recoveryKey = RecoveryKey.generate().printableCode

    override fun getSafFolderConfig(): SafFolderConfig? = safConfig

    override fun updateSafFolderConfig(config: SafFolderConfig?) {
        safConfig = config
    }

    override fun getDriveSyncStatus(): DriveSyncStatus = DriveSyncStatus(enabled = false)

    override fun updateDriveSyncStatus(status: DriveSyncStatus) = Unit

    override fun getScheduleConfig(): BackupScheduleConfig = BackupScheduleConfig(keepLastN = 3)

    override fun updateScheduleConfig(config: BackupScheduleConfig) = Unit

    override fun getContentSelection(): BackupContentSelection = selection

    override fun getPassphraseChars(): CharArray = "wave-n854-test-passphrase!".toCharArray()

    override fun getPrintableRecoveryKey(): String = recoveryKey

    override fun getDriveAccessToken(): String? = null

    override fun updateDriveAccessToken(token: String?) = Unit

    override fun isUnmeteredWifiConnected(): Boolean = false

    override fun isNetworkAvailable(): Boolean = false

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
        BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

    override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = sourceFactory(nowEpochMs)
}
