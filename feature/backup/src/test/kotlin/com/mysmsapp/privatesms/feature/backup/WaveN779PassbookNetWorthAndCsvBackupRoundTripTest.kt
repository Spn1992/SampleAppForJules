package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ImportedFinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedStatementBatchEntity
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import com.mysmsapp.privatesms.core.database.PassbookManualAccountEntity
import com.mysmsapp.privatesms.core.database.PassbookNetWorthSnapshotEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookTransactionAnnotationWireRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.formatRestoreCompletedStatus
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.StreamingBackupSourceProvider
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.inject.Provider
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("TooManyFunctions", "LargeClass", "LongMethod")
class WaveN779PassbookNetWorthAndCsvBackupRoundTripTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var targetDb: PrivateSmsDatabase

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val passphrase = "wave-n779-networth-csv-pass!".toCharArray()
    private val baseNowMs = 1_796_500_000_000L

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        sourceDb = buildInMemoryDb()
        targetDb = buildInMemoryDb()
    }

    @After
    fun tearDown() {
        if (sourceDb.isOpen) sourceDb.close()
        if (targetDb.isOpen) targetDb.close()
    }

    private fun buildInMemoryDb(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

    private fun fileArtifactStore(archiveFile: File): BackupArtifactStore =
        object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream = archiveFile.outputStream()

            override fun openInputStream(): InputStream = archiveFile.inputStream()
        }

    private fun createRestoreManager(db: PrivateSmsDatabase): BackupRestoreManager {
        val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
        val logger = PrivacySafeLogger()
        val restoreStore =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { db },
                smsRoleController = AlwaysDefaultSmsRoleController,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        return BackupRestoreManager(
            store = restoreStore,
            logger = logger,
            dispatcherProvider = dispatcherProvider,
        )
    }

    private suspend fun runOrchestratorBackup(
        db: PrivateSmsDatabase,
        selection: BackupContentSelection,
        nowMs: Long = baseNowMs,
    ): Pair<File, List<NdjsonArchiveRecord>> {
        val safDir = tempFolder.newFolder("saf_n779_${System.nanoTime()}")
        val treeUri = "content://test/wave_n779"
        val gateway =
            DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission(treeUri)
            }
        val safStorage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_n779_${UUID.randomUUID()}"),
                wrappingKeyProvider = { wrappingKey },
            )
        val payloadProvider =
            object : BackupPayloadProvider, StreamingBackupSourceProvider {
                override suspend fun collectPayload(nowEpochMs: Long): BackupPayload =
                    BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

                override suspend fun openStreamingSource(nowEpochMs: Long): StreamingBackupDataSource =
                    StreamingDeviceBackupDataSource(
                        context = application,
                        database = db,
                        providerGateway = null,
                        attachmentCrypto = null,
                        createdAtEpochMs = nowEpochMs,
                    )
            }
        val configRepo =
            SharedPrefsBackupConfigRepository(
                context = application,
                credentialStore = credentialStore,
                payloadProvider = payloadProvider,
                registerErasureHook = false,
            )
        configRepo.updatePassphraseChars(passphrase.copyOf())
        configRepo.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = treeUri,
                displayPath = "Documents/WaveN779",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        configRepo.updateContentSelection(selection)
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = PrivacySafeLogger(),
                argon2Config = fastArgon2,
                dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            )
        orchestrator.runBackupNow(nowMs)
        val entry = safStorage.listBackups(treeUri).first()
        val archiveFile = tempFolder.newFile("orchestrator_n779_${UUID.randomUUID()}.psmsbak")
        safStorage.openBackupStream(treeUri, entry.uriString).use { input ->
            archiveFile.outputStream().use { output -> input.copyTo(output) }
        }
        val records = mutableListOf<NdjsonArchiveRecord>()
        archiveFile.inputStream().use { encryptedIn ->
            StreamingBackupEngine().readAuthenticatedStream(
                encryptedInputStream = encryptedIn,
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
            ) { decryptingStream, _ ->
                BackupArchiveNdjsonCodec.forEachRecord(decryptingStream) { record ->
                    records.add(record)
                }
            }
        }
        return archiveFile to records
    }

    @Test
    fun `ndjson codec round-trips all four net worth and csv record types`() {
        val manualAccount =
            NdjsonArchiveRecord.PassbookManualAccount(
                PassbookManualAccountBackupRecord(
                    accountId = "manual-fd-1",
                    name = "SBI Fixed Deposit",
                    side = "ASSET",
                    category = "FIXED_DEPOSIT",
                    currentBalancePaise = 50_000_000L,
                    currencyCode = "INR",
                    note = "Maturing 2027",
                    isHidden = false,
                    createdAtEpochMillis = baseNowMs - 10_000L,
                    updatedAtEpochMillis = baseNowMs,
                ),
            )
        val snapshot =
            NdjsonArchiveRecord.PassbookNetWorthSnapshot(
                PassbookNetWorthSnapshotBackupRecord(
                    snapshotId = "nw_snapshot_2026-11",
                    monthKey = "2026-11",
                    liquidAssetsPaise = 20_000_000L,
                    manualAssetsPaise = 50_000_000L,
                    cardDuesPaise = 1_500_000L,
                    manualLiabilitiesPaise = 5_000_000L,
                    netWorthPaise = 63_500_000L,
                    capturedAtEpochMillis = baseNowMs,
                ),
            )
        val batch =
            NdjsonArchiveRecord.PassbookCsvImportBatch(
                PassbookCsvImportBatchBackupRecord(
                    batchId = "batch-hdfc-nov",
                    fileName = "hdfc_nov_2026.csv",
                    sourcePreset = "HDFC_BANK",
                    totalRows = 25,
                    importedCount = 24,
                    duplicateSkippedCount = 1,
                    errorCount = 0,
                    importedAtEpochMillis = baseNowMs,
                ),
            )
        val transaction =
            NdjsonArchiveRecord.PassbookCsvImportedTransaction(
                PassbookCsvImportedTransactionBackupRecord(
                    id = "csv_import:batch-hdfc-nov:1",
                    batchId = "batch-hdfc-nov",
                    rowNumber = 1,
                    accountId = "csv_hdfc_1234",
                    institution = "HDFC Bank",
                    accountKind = "BANK_ACCOUNT",
                    last4 = "1234",
                    state = "POSTED_EXPENSE",
                    rrn = "601234567890",
                    merchantRaw = "UPI-SWIGGY-ORDER",
                    merchantNormalized = "swiggy",
                    merchantDisplayName = "Swiggy",
                    amountPaise = 49_900L,
                    occurredAtEpochMillis = baseNowMs - 5_000L,
                    paymentRail = "UPI",
                    direction = "DEBIT",
                    currencyCode = "INR",
                    categoryName = "Dining",
                    tagsSerialized = "food,dinner",
                    note = "Weekend dinner",
                    createdAtEpochMillis = baseNowMs - 4_000L,
                    updatedAtEpochMillis = baseNowMs,
                ),
            )

        val out = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(out)
        writer.writeRecord(NdjsonArchiveRecord.Header(backupId = "bk-n779", createdAtEpochMs = baseNowMs))
        writer.writeRecord(manualAccount)
        writer.writeRecord(snapshot)
        writer.writeRecord(batch)
        writer.writeRecord(transaction)
        writer.flush()

        val decoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(out.toByteArray())) { decoded += it }

        assertEquals(5, decoded.size)
        assertEquals(manualAccount, decoded[1])
        assertEquals(snapshot, decoded[2])
        assertEquals(batch, decoded[3])
        assertEquals(transaction, decoded[4])
    }

    @Test
    fun `device backup data source exports more than 50 csv import batches beyond default limit`() =
        runBlocking {
            val csvDao = sourceDb.passbookCsvImportDao()
            val totalBatches = 55
            for (index in 1..totalBatches) {
                csvDao.upsertBatches(
                    listOf(
                        ImportedStatementBatchEntity(
                            batchId = "batch-$index",
                            fileName = "statement_$index.csv",
                            sourcePreset = "GENERIC",
                            totalRows = 1,
                            importedCount = 1,
                            duplicateSkippedCount = 0,
                            errorCount = 0,
                            importedAtEpochMillis = baseNowMs + index,
                        ),
                    ),
                )
            }

            assertEquals(50, csvDao.getRecentBatchesSnapshot().size)
            assertEquals(totalBatches, csvDao.getAllBatchesSnapshot().size)

            val deviceSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = sourceDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = baseNowMs,
                )
            val exportedBatches = mutableListOf<PassbookCsvImportBatchBackupRecord>()
            deviceSource.passbookCsvImportBatches().collect { exportedBatches += it }

            assertEquals(totalBatches, exportedBatches.size)
            assertEquals((1..totalBatches).map { "batch-$it" }.toSet(), exportedBatches.map { it.batchId }.toSet())
        }

    @Test
    @Suppress("LongMethod")
    fun `full orchestrator backup and restore preserves net worth csv imports overrides annotations and summary counts`() =
        runBlocking {
            val netWorthDao = sourceDb.passbookNetWorthDao()
            val csvDao = sourceDb.passbookCsvImportDao()
            val csvTxId = "csv_import:batch-main:1"

            netWorthDao.upsertManualAccounts(
                listOf(
                    PassbookManualAccountEntity(
                        accountId = "acct-epf",
                        name = "EPF Account 123456789012",
                        side = "ASSET",
                        category = "EPF_PPF",
                        currentBalancePaise = 120_000_000L,
                        currencyCode = "INR",
                        note = "Linked to 987654321098",
                        isHidden = false,
                        createdAtEpochMillis = baseNowMs - 10_000L,
                        updatedAtEpochMillis = baseNowMs,
                    ),
                    PassbookManualAccountEntity(
                        accountId = "acct-home-loan",
                        name = "Home Loan",
                        side = "LIABILITY",
                        category = "HOME_LOAN",
                        currentBalancePaise = 40_000_000L,
                        currencyCode = "INR",
                        note = "HDFC housing",
                        isHidden = false,
                        createdAtEpochMillis = baseNowMs - 9_000L,
                        updatedAtEpochMillis = baseNowMs,
                    ),
                ),
            )
            netWorthDao.upsertSnapshot(
                PassbookNetWorthSnapshotEntity(
                    snapshotId = "nw_snapshot_2026-10",
                    monthKey = "2026-10",
                    liquidAssetsPaise = 10_000_000L,
                    manualAssetsPaise = 120_000_000L,
                    cardDuesPaise = 500_000L,
                    manualLiabilitiesPaise = 40_000_000L,
                    netWorthPaise = 89_500_000L,
                    capturedAtEpochMillis = baseNowMs - 1_000L,
                ),
            )
            csvDao.upsertBatches(
                listOf(
                    ImportedStatementBatchEntity(
                        batchId = "batch-main",
                        fileName = "hdfc_987654321012_oct.csv",
                        sourcePreset = "HDFC_BANK",
                        totalRows = 1,
                        importedCount = 1,
                        duplicateSkippedCount = 0,
                        errorCount = 0,
                        importedAtEpochMillis = baseNowMs,
                    ),
                ),
            )
            csvDao.upsertTransactions(
                listOf(
                    ImportedFinancialTransactionEntity(
                        id = csvTxId,
                        batchId = "batch-main",
                        rowNumber = 1,
                        accountId = "csv_hdfc_4321",
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4321",
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        rrn = "609876543210",
                        merchantRaw = "ZOMATO AC 112233445566",
                        merchantNormalized = "zomato",
                        merchantDisplayName = "Zomato",
                        amountPaise = 75_000L,
                        occurredAtEpochMillis = baseNowMs - 2_000L,
                        paymentRail = PaymentRail.UPI,
                        direction = TransactionDirection.DEBIT,
                        currencyCode = "INR",
                        categoryName = "Dining",
                        tagsSerialized = "lunch",
                        note = "Paid from 112233445566",
                        createdAtEpochMillis = baseNowMs - 2_000L,
                        updatedAtEpochMillis = baseNowMs,
                    ),
                ),
            )
            sourceDb.passbookCategoryOverrideDao().upsert(
                PassbookCategoryOverrideEntity(
                    transactionId = csvTxId,
                    categoryName = "Team Lunch",
                    updatedAtEpochMillis = baseNowMs,
                ),
            )
            sourceDb.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS,
                    metadataValue =
                        PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(
                            listOf(
                                PassbookTransactionAnnotationWireRecord(
                                    transactionId = csvTxId,
                                    note = "Reimbursable meal",
                                    tags = listOf("work", "reimburse"),
                                    updatedAtEpochMillis = baseNowMs,
                                ),
                            ),
                        ),
                    createdAtEpochMillis = baseNowMs,
                    updatedAtEpochMillis = baseNowMs,
                ),
            )

            val (archiveFile, exportedRecords) =
                runOrchestratorBackup(
                    db = sourceDb,
                    selection = BackupContentSelection(includeFinance = true),
                )

            val batchIndex = exportedRecords.indexOfFirst { it is NdjsonArchiveRecord.PassbookCsvImportBatch }
            val txIndex = exportedRecords.indexOfFirst { it is NdjsonArchiveRecord.PassbookCsvImportedTransaction }
            assertTrue("Parent CSV batch must be emitted before child CSV transaction", batchIndex in 0 until txIndex)

            val outcome =
                createRestoreManager(targetDb).restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeFinance = true),
                )

            assertTrue("Expected Completed but got $outcome", outcome is RestoreOutcome.Completed)
            val completed = outcome as RestoreOutcome.Completed
            val orgCounts = completed.organizationCounts
            assertEquals(2, orgCounts.passbookManualAccountsRestored)
            assertEquals(1, orgCounts.passbookNetWorthSnapshotsRestored)
            assertEquals(1, orgCounts.passbookCsvImportBatchesRestored)
            assertEquals(1, orgCounts.passbookCsvImportedTransactionsRestored)

            val status = formatRestoreCompletedStatus(completed.summary, orgCounts, application.resources)
            assertTrue(status.contains("2 manual accounts"))
            assertTrue(status.contains("1 net worth snapshot"))
            assertTrue(status.contains("1 CSV import batch"))
            assertTrue(status.contains("1 CSV transaction"))

            val restoredAccounts = targetDb.passbookNetWorthDao().getAllManualAccountsSnapshot()
            assertEquals(2, restoredAccounts.size)
            val epf = restoredAccounts.first { it.accountId == "acct-epf" }
            assertFalse(epf.name.contains("123456789012"))
            assertFalse(epf.note.orEmpty().contains("987654321098"))

            val restoredSnapshots = targetDb.passbookNetWorthDao().getAllSnapshotsSnapshot()
            assertEquals(1, restoredSnapshots.size)
            assertEquals("2026-10", restoredSnapshots.first().monthKey)
            assertEquals(89_500_000L, restoredSnapshots.first().netWorthPaise)

            val restoredBatches = targetDb.passbookCsvImportDao().getAllBatchesSnapshot()
            assertEquals(1, restoredBatches.size)
            assertFalse(restoredBatches.first().fileName.contains("987654321012"))

            val restoredTxs = targetDb.passbookCsvImportDao().getAllTransactionsSnapshot()
            assertEquals(1, restoredTxs.size)
            assertEquals(csvTxId, restoredTxs.first().id)
            assertEquals("4321", restoredTxs.first().last4)
            assertFalse(restoredTxs.first().merchantRaw.contains("112233445566"))
            assertFalse(
                restoredTxs
                    .first()
                    .note
                    .orEmpty()
                    .contains("112233445566"),
            )

            // Verify csv_import: category override & annotation re-attach with zero orphans
            val restoredOverrides = targetDb.passbookCategoryOverrideDao().getAllSnapshot()
            assertEquals(1, restoredOverrides.size)
            assertEquals(csvTxId, restoredOverrides.first().transactionId)
            assertEquals("Team Lunch", restoredOverrides.first().categoryName)

            val annotationsJson =
                targetDb
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)
                    ?.metadataValue
            val restoredAnnotations =
                PassbookLocalMetadataJsonCodec
                    .decodeTransactionAnnotations(annotationsJson)
                    .associateBy { it.transactionId }
            assertNotNull(restoredAnnotations[csvTxId])
            assertEquals("Reimbursable meal", restoredAnnotations[csvTxId]?.note)
            assertEquals(setOf(csvTxId), restoredTxs.map { it.id }.toSet())

            // Golden Message Safety: sms_message_meta and financial_transactions stay untouched
            assertEquals(0L, targetDb.passbookDao().getMaxTransactionTimestampMillis())
            assertTrue(targetDb.passbookDao().getAllMessagesSnapshot().isEmpty())
        }

    @Test
    fun `finance-excluded backup and finance-excluded restore omit all four record types`() =
        runBlocking {
            sourceDb.passbookNetWorthDao().upsertManualAccount(
                PassbookManualAccountEntity(
                    accountId = "acct-gold",
                    name = "Gold ETF",
                    side = "ASSET",
                    category = "GOLD",
                    currentBalancePaise = 5_000_000L,
                    createdAtEpochMillis = baseNowMs,
                    updatedAtEpochMillis = baseNowMs,
                ),
            )
            sourceDb.passbookNetWorthDao().upsertSnapshot(
                PassbookNetWorthSnapshotEntity(
                    snapshotId = "nw_snapshot_2026-10",
                    monthKey = "2026-10",
                    liquidAssetsPaise = 0L,
                    manualAssetsPaise = 5_000_000L,
                    cardDuesPaise = 0L,
                    manualLiabilitiesPaise = 0L,
                    netWorthPaise = 5_000_000L,
                    capturedAtEpochMillis = baseNowMs,
                ),
            )
            sourceDb.passbookCsvImportDao().upsertBatches(
                listOf(
                    ImportedStatementBatchEntity(
                        batchId = "batch-1",
                        fileName = "stmt.csv",
                        sourcePreset = "GENERIC",
                        totalRows = 1,
                        importedCount = 1,
                        duplicateSkippedCount = 0,
                        errorCount = 0,
                        importedAtEpochMillis = baseNowMs,
                    ),
                ),
            )
            sourceDb.passbookCsvImportDao().upsertTransactions(
                listOf(
                    sampleCsvTxEntity(id = "csv_import:batch-1:1", batchId = "batch-1", occurredAt = baseNowMs),
                ),
            )

            // 1. Finance-excluded backup omits all 4 record types
            val (_, excludedRecords) =
                runOrchestratorBackup(
                    db = sourceDb,
                    selection = BackupContentSelection(includeFinance = false),
                )
            assertTrue(excludedRecords.none { it is NdjsonArchiveRecord.PassbookManualAccount })
            assertTrue(excludedRecords.none { it is NdjsonArchiveRecord.PassbookNetWorthSnapshot })
            assertTrue(excludedRecords.none { it is NdjsonArchiveRecord.PassbookCsvImportBatch })
            assertTrue(excludedRecords.none { it is NdjsonArchiveRecord.PassbookCsvImportedTransaction })

            // 2. Finance-included backup restored with includeFinance = false restores nothing into targetDb
            val (fullArchiveFile, _) =
                runOrchestratorBackup(
                    db = sourceDb,
                    selection = BackupContentSelection(includeFinance = true),
                )
            val outcome =
                createRestoreManager(targetDb).restoreFromArchiveStream(
                    openArchiveStream = { fullArchiveFile.inputStream() },
                    credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeFinance = false),
                )
            assertTrue(outcome is RestoreOutcome.Completed)
            assertTrue(targetDb.passbookNetWorthDao().getAllManualAccountsSnapshot().isEmpty())
            assertTrue(targetDb.passbookNetWorthDao().getAllSnapshotsSnapshot().isEmpty())
            assertTrue(targetDb.passbookCsvImportDao().getAllBatchesSnapshot().isEmpty())
            assertTrue(targetDb.passbookCsvImportDao().getAllTransactionsSnapshot().isEmpty())
        }

    @Test
    fun `date-scoped backup emits parent csv batch whenever child transaction matches date window`() =
        runBlocking {
            val dayMs = 24L * 60L * 60L * 1000L
            val recentMs = baseNowMs - 5L * dayMs
            val oldMs = baseNowMs - 90L * dayMs

            sourceDb.passbookCsvImportDao().upsertBatches(
                listOf(
                    // Batch imported 90 days ago (outside LAST_30_DAYS), but has a recent child transaction
                    ImportedStatementBatchEntity(
                        batchId = "batch-old-with-recent-tx",
                        fileName = "mixed.csv",
                        sourcePreset = "HDFC_BANK",
                        totalRows = 2,
                        importedCount = 2,
                        duplicateSkippedCount = 0,
                        errorCount = 0,
                        importedAtEpochMillis = oldMs,
                    ),
                    // Batch imported 90 days ago with only old transactions (should be excluded)
                    ImportedStatementBatchEntity(
                        batchId = "batch-old-only",
                        fileName = "old.csv",
                        sourcePreset = "HDFC_BANK",
                        totalRows = 1,
                        importedCount = 1,
                        duplicateSkippedCount = 0,
                        errorCount = 0,
                        importedAtEpochMillis = oldMs,
                    ),
                ),
            )
            sourceDb.passbookCsvImportDao().upsertTransactions(
                listOf(
                    sampleCsvTxEntity(
                        id = "csv_import:batch-old-with-recent-tx:1",
                        batchId = "batch-old-with-recent-tx",
                        occurredAt = recentMs,
                    ),
                    sampleCsvTxEntity(
                        id = "csv_import:batch-old-with-recent-tx:2",
                        batchId = "batch-old-with-recent-tx",
                        occurredAt = oldMs,
                    ),
                    sampleCsvTxEntity(
                        id = "csv_import:batch-old-only:1",
                        batchId = "batch-old-only",
                        occurredAt = oldMs,
                    ),
                ),
            )

            val (archiveFile, records) =
                runOrchestratorBackup(
                    db = sourceDb,
                    selection =
                        BackupContentSelection(
                            includeFinance = true,
                            dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                        ),
                )

            val exportedBatchIds =
                records
                    .filterIsInstance<NdjsonArchiveRecord.PassbookCsvImportBatch>()
                    .map { it.record.batchId }
            val exportedTxIds =
                records
                    .filterIsInstance<NdjsonArchiveRecord.PassbookCsvImportedTransaction>()
                    .map { it.record.id }

            assertEquals(listOf("batch-old-with-recent-tx"), exportedBatchIds)
            assertEquals(listOf("csv_import:batch-old-with-recent-tx:1"), exportedTxIds)

            val batchIndex = records.indexOfFirst { it is NdjsonArchiveRecord.PassbookCsvImportBatch }
            val txIndex = records.indexOfFirst { it is NdjsonArchiveRecord.PassbookCsvImportedTransaction }
            assertTrue(batchIndex in 0 until txIndex)

            val outcome =
                createRestoreManager(targetDb).restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeFinance = true),
                )
            assertTrue(outcome is RestoreOutcome.Completed)
            assertEquals(1, targetDb.passbookCsvImportDao().getAllBatchesSnapshot().size)
            assertEquals(1, targetDb.passbookCsvImportDao().getAllTransactionsSnapshot().size)
        }

    @Test
    @Suppress("LongMethod")
    fun `restore handles out-of-order records non-cascading batch upsert month_key collisions and malformed records`() =
        runBlocking {
            // Pre-populate targetDb with existing batch + existing transaction, newer local account, and existing snapshot
            targetDb.passbookCsvImportDao().upsertBatches(
                listOf(
                    ImportedStatementBatchEntity(
                        batchId = "batch-existing",
                        fileName = "old_name.csv",
                        sourcePreset = "HDFC_BANK",
                        totalRows = 1,
                        importedCount = 1,
                        duplicateSkippedCount = 0,
                        errorCount = 0,
                        importedAtEpochMillis = baseNowMs - 5_000L,
                    ),
                ),
            )
            targetDb.passbookCsvImportDao().upsertTransactions(
                listOf(
                    sampleCsvTxEntity(
                        id = "csv_import:batch-existing:local-only",
                        batchId = "batch-existing",
                        occurredAt = baseNowMs - 5_000L,
                    ),
                ),
            )
            targetDb.passbookManualAccountDaoHelper(
                PassbookManualAccountEntity(
                    accountId = "acct-newer-local",
                    name = "Newer Local Name",
                    side = "ASSET",
                    category = "FIXED_DEPOSIT",
                    currentBalancePaise = 99_000_000L,
                    createdAtEpochMillis = baseNowMs - 10_000L,
                    updatedAtEpochMillis = baseNowMs + 10_000L,
                ),
            )
            targetDb.passbookNetWorthDao().upsertSnapshots(
                listOf(
                    // Existing snapshot with DIFFERENT snapshot_id for 2026-10 (older than incoming -> replaced)
                    PassbookNetWorthSnapshotEntity(
                        snapshotId = "local_old_snap_oct",
                        monthKey = "2026-10",
                        liquidAssetsPaise = 1_000L,
                        manualAssetsPaise = 1_000L,
                        cardDuesPaise = 0L,
                        manualLiabilitiesPaise = 0L,
                        netWorthPaise = 2_000L,
                        capturedAtEpochMillis = baseNowMs - 5_000L,
                    ),
                    // Existing snapshot with DIFFERENT snapshot_id for 2026-11 (newer than incoming -> preserved)
                    PassbookNetWorthSnapshotEntity(
                        snapshotId = "local_new_snap_nov",
                        monthKey = "2026-11",
                        liquidAssetsPaise = 5_000L,
                        manualAssetsPaise = 5_000L,
                        cardDuesPaise = 0L,
                        manualLiabilitiesPaise = 0L,
                        netWorthPaise = 10_000L,
                        capturedAtEpochMillis = baseNowMs + 5_000L,
                    ),
                ),
            )

            val archiveFile = tempFolder.newFile("wave_n779_edge_cases.psmsbak")
            StreamingBackupEngine().createAndVerifyBackupSuspend(
                destinationStore = fileArtifactStore(archiveFile),
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = UUID.randomUUID(),
                createdAtEpochMillis = baseNowMs,
            ) { sink ->
                val writer = BackupArchiveNdjsonCodec.openWriter(sink)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                        backupId = UUID.randomUUID().toString(),
                        createdAtEpochMs = baseNowMs,
                    ),
                )
                // Out-of-order: child CSV transactions written BEFORE parent CSV batches
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookCsvImportedTransaction(
                        sampleCsvTxBackupRecord(id = "csv_import:batch-new:1", batchId = "batch-new", last4 = "5678"),
                    ),
                )
                // Orphan CSV transaction whose parent batch_id does not exist (must be skipped)
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookCsvImportedTransaction(
                        sampleCsvTxBackupRecord(id = "csv_import:missing:1", batchId = "batch-missing", last4 = "5678"),
                    ),
                )
                // Malformed last4 (full PAN/account digits - must be skipped without aborting restore)
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookCsvImportedTransaction(
                        sampleCsvTxBackupRecord(
                            id = "csv_import:batch-new:bad-last4",
                            batchId = "batch-new",
                            last4 = "123456789012",
                        ),
                    ),
                )
                // Malformed enum (must be skipped without aborting restore)
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookCsvImportedTransaction(
                        sampleCsvTxBackupRecord(
                            id = "csv_import:batch-new:bad-enum",
                            batchId = "batch-new",
                            last4 = "5678",
                            paymentRail = "INVALID_RAIL",
                        ),
                    ),
                )
                // Parent batches written AFTER transactions, including update to pre-existing batch-existing
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookCsvImportBatch(
                        PassbookCsvImportBatchBackupRecord(
                            batchId = "batch-new",
                            fileName = "new.csv",
                            sourcePreset = "ICICI_BANK",
                            totalRows = 1,
                            importedCount = 1,
                            duplicateSkippedCount = 0,
                            errorCount = 0,
                            importedAtEpochMillis = baseNowMs,
                        ),
                    ),
                )
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookCsvImportBatch(
                        PassbookCsvImportBatchBackupRecord(
                            batchId = "batch-existing",
                            fileName = "updated_name.csv",
                            sourcePreset = "HDFC_BANK",
                            totalRows = 2,
                            importedCount = 2,
                            duplicateSkippedCount = 0,
                            errorCount = 0,
                            importedAtEpochMillis = baseNowMs + 1_000L,
                        ),
                    ),
                )
                // Stale manual account (older than local -> must not overwrite) + invalid side (skipped)
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookManualAccount(
                        PassbookManualAccountBackupRecord(
                            accountId = "acct-newer-local",
                            name = "Stale Incoming Name",
                            side = "ASSET",
                            category = "FIXED_DEPOSIT",
                            currentBalancePaise = 1_000L,
                            createdAtEpochMillis = baseNowMs - 10_000L,
                            updatedAtEpochMillis = baseNowMs,
                        ),
                    ),
                )
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookManualAccount(
                        PassbookManualAccountBackupRecord(
                            accountId = "acct-bad-side",
                            name = "Bad Side",
                            side = "INVALID_SIDE",
                            category = "FIXED_DEPOSIT",
                            currentBalancePaise = 1_000L,
                            createdAtEpochMillis = baseNowMs,
                            updatedAtEpochMillis = baseNowMs,
                        ),
                    ),
                )
                // Conflicting month_key snapshots (different snapshot_ids)
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookNetWorthSnapshot(
                        PassbookNetWorthSnapshotBackupRecord(
                            snapshotId = "backup_new_snap_oct",
                            monthKey = "2026-10",
                            liquidAssetsPaise = 50_000L,
                            manualAssetsPaise = 50_000L,
                            cardDuesPaise = 0L,
                            manualLiabilitiesPaise = 0L,
                            netWorthPaise = 100_000L,
                            capturedAtEpochMillis = baseNowMs,
                        ),
                    ),
                )
                writer.writeRecord(
                    NdjsonArchiveRecord.PassbookNetWorthSnapshot(
                        PassbookNetWorthSnapshotBackupRecord(
                            snapshotId = "backup_old_snap_nov",
                            monthKey = "2026-11",
                            liquidAssetsPaise = 100L,
                            manualAssetsPaise = 100L,
                            cardDuesPaise = 0L,
                            manualLiabilitiesPaise = 0L,
                            netWorthPaise = 200L,
                            capturedAtEpochMillis = baseNowMs,
                        ),
                    ),
                )
                writer.flush()
            }

            val outcome =
                createRestoreManager(targetDb).restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeFinance = true),
                )
            assertTrue("Expected Completed but got $outcome", outcome is RestoreOutcome.Completed)

            // Non-cascading batch upsert: batch-existing updated AND its pre-existing local-only tx survived!
            val batches = targetDb.passbookCsvImportDao().getAllBatchesSnapshot().associateBy { it.batchId }
            assertEquals("updated_name.csv", batches["batch-existing"]?.fileName)
            assertNotNull(batches["batch-new"])

            val txs = targetDb.passbookCsvImportDao().getAllTransactionsSnapshot().associateBy { it.id }
            assertEquals(
                setOf("csv_import:batch-existing:local-only", "csv_import:batch-new:1"),
                txs.keys,
            )

            // Newer local manual account preserved, invalid side skipped
            val accounts = targetDb.passbookNetWorthDao().getAllManualAccountsSnapshot()
            assertEquals(1, accounts.size)
            assertEquals("Newer Local Name", accounts.first().name)

            // month_key conflict resolution: 2026-10 replaced by newer incoming, 2026-11 kept newer local
            val snapshotsByMonth = targetDb.passbookNetWorthDao().getAllSnapshotsSnapshot().associateBy { it.monthKey }
            assertEquals(2, snapshotsByMonth.size)
            assertEquals("backup_new_snap_oct", snapshotsByMonth["2026-10"]?.snapshotId)
            assertEquals(100_000L, snapshotsByMonth["2026-10"]?.netWorthPaise)
            assertEquals("local_new_snap_nov", snapshotsByMonth["2026-11"]?.snapshotId)
            assertEquals(10_000L, snapshotsByMonth["2026-11"]?.netWorthPaise)
        }

    private suspend fun PrivateSmsDatabase.passbookManualAccountDaoHelper(entity: PassbookManualAccountEntity) {
        passbookNetWorthDao().upsertManualAccount(entity)
    }

    private fun sampleCsvTxEntity(
        id: String,
        batchId: String,
        occurredAt: Long,
    ): ImportedFinancialTransactionEntity =
        ImportedFinancialTransactionEntity(
            id = id,
            batchId = batchId,
            rowNumber = 1,
            accountId = "csv_hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "SWIGGY",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            amountPaise = 50_000L,
            occurredAtEpochMillis = occurredAt,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            createdAtEpochMillis = occurredAt,
            updatedAtEpochMillis = occurredAt,
        )

    private fun sampleCsvTxBackupRecord(
        id: String,
        batchId: String,
        last4: String,
        paymentRail: String = "UPI",
    ): PassbookCsvImportedTransactionBackupRecord =
        PassbookCsvImportedTransactionBackupRecord(
            id = id,
            batchId = batchId,
            rowNumber = 1,
            accountId = "csv_icici_$last4",
            institution = "ICICI Bank",
            accountKind = "BANK_ACCOUNT",
            last4 = last4,
            state = "POSTED_EXPENSE",
            merchantRaw = "AMAZON",
            merchantNormalized = "amazon",
            merchantDisplayName = "Amazon",
            amountPaise = 120_000L,
            occurredAtEpochMillis = baseNowMs,
            paymentRail = paymentRail,
            direction = "DEBIT",
            createdAtEpochMillis = baseNowMs,
            updatedAtEpochMillis = baseNowMs,
        )
}
