package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.PassbookAccountReconciliationCheckpointWireRecord
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookTransactionAnnotationWireRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import com.mysmsapp.privatesms.core.model.decodeAccountReconciliationCheckpoints
import com.mysmsapp.privatesms.core.model.encodeAccountReconciliationCheckpoints
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Provider
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1245PassbookReconciliationBackupRestoreTest {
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

    private val passphrase = "passbook-reconciliation-backup-pass!".toCharArray()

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

    private fun createDataSource(
        db: PrivateSmsDatabase,
        now: Long,
    ): StreamingDeviceBackupDataSource =
        StreamingDeviceBackupDataSource(
            context = application,
            database = db,
            providerGateway = null,
            attachmentCrypto = null,
            createdAtEpochMs = now,
        )

    private fun createRestoreStore(db: PrivateSmsDatabase): PersistentSmsRestoreStore {
        val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
        return PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { db },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            dispatcherProvider = dispatcherProvider,
        )
    }

    private fun createRestoreManager(db: PrivateSmsDatabase): BackupRestoreManager {
        val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
        val logger = PrivacySafeLogger()
        val store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { db },
                smsRoleController = AlwaysDefaultSmsRoleController,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        return BackupRestoreManager(store = store, logger = logger, dispatcherProvider = dispatcherProvider)
    }

    private fun createTestOrchestrator(
        configRepo: BackupConfigRepository,
        gateway: DirectoryBackedSafTreeGateway,
    ): BackupOrchestrator =
        BackupOrchestrator(
            configRepository = configRepo,
            safStorage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger()),
            driveSyncClient = NoOpDriveSyncClient,
            logger = PrivacySafeLogger(),
            argon2Config = fastArgon2,
        )

    private suspend fun restoreFromGateway(
        db: PrivateSmsDatabase,
        gateway: DirectoryBackedSafTreeGateway,
        archiveName: String,
        contentSelection: RestoreContentSelection = RestoreContentSelection(),
    ): RestoreOutcome.Completed {
        val outcome =
            createRestoreManager(db).restoreFromArchiveStream(
                openArchiveStream = { gateway.openArchiveInputStream(TREE_URI, archiveName) },
                credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = contentSelection,
            )
        assertTrue("Expected Completed but got $outcome", outcome is RestoreOutcome.Completed)
        return outcome as RestoreOutcome.Completed
    }

    private suspend fun seedReconciliationSource(now: Long) {
        val annotations = sampleReconciliationAnnotations(now)
        val checkpoints = sampleReconciliationCheckpoints(now)
        sourceDb.appMetadataDao().upsertAll(
            listOf(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS,
                    metadataValue = PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(annotations),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS,
                    metadataValue = PassbookLocalMetadataJsonCodec.encodeAccountReconciliationCheckpoints(checkpoints),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
                AppMetadataEntity(
                    metadataKey = "default_inbox_tab",
                    metadataValue = "PERSONAL",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
        )
    }

    private fun sampleReconciliationAnnotations(now: Long): List<PassbookTransactionAnnotationWireRecord> =
        listOf(
            PassbookTransactionAnnotationWireRecord(
                transactionId = "manual_cash_cleared_only",
                note = "",
                tags = emptyList(),
                updatedAtEpochMillis = now,
                reconciliationStatus = TransactionReconciliationStatus.CLEARED.name,
                reconciledAtEpochMillis = null,
            ),
            PassbookTransactionAnnotationWireRecord(
                transactionId = "manual_cash_reconciled_only",
                note = "",
                tags = emptyList(),
                updatedAtEpochMillis = now,
                reconciliationStatus = TransactionReconciliationStatus.RECONCILED.name,
                reconciledAtEpochMillis = now - 5_000L,
            ),
            PassbookTransactionAnnotationWireRecord(
                transactionId = "manual_cash_reconciled_details",
                note = "Monthly statement match",
                tags = listOf("verified"),
                updatedAtEpochMillis = now,
                billedInrOverridePaise = 125_000L,
                reconciliationStatus = TransactionReconciliationStatus.RECONCILED.name,
                reconciledAtEpochMillis = now - 1_000L,
            ),
        )

    private fun sampleReconciliationCheckpoints(now: Long): List<PassbookAccountReconciliationCheckpointWireRecord> =
        listOf(
            PassbookAccountReconciliationCheckpointWireRecord(
                accountId = "acct_hdfc_1234",
                lastReconciledAtEpochMillis = now - 10_000L,
                lastReconciledBalancePaise = 450_000L,
            ),
            PassbookAccountReconciliationCheckpointWireRecord(
                accountId = "acct_icici_5678",
                lastReconciledAtEpochMillis = now - 2_000L,
                lastReconciledBalancePaise = -120_500L,
            ),
        )

    @Test
    fun fullEncryptedRoundTrip_preservesReconciliationOnlyAnnotationsAndAccountCheckpoints() =
        runBlocking {
            val now = 1_799_000_000_000L
            seedReconciliationSource(now)

            val safDir = tempFolder.newFolder("reconciliation_full_saf")
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(TREE_URI) }
            val configRepo = ReconciliationTestBackupConfigRepository(passphrase) { ts -> createDataSource(sourceDb, ts) }
            val orchestrator = createTestOrchestrator(configRepo, gateway)

            val report = orchestrator.runBackupNow(now)
            val completed = restoreFromGateway(targetDb, gateway, report.safResult.writtenEntry.name)
            assertEquals(3, completed.organizationCounts.passbookTransactionAnnotationsRestored)

            val restoredAnnRaw =
                targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue
            val restoredAnns = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(restoredAnnRaw).associateBy { it.transactionId }
            assertEquals(3, restoredAnns.size)

            val clearedOnly = restoredAnns["manual_cash_cleared_only"]
            assertNotNull(clearedOnly)
            assertEquals(TransactionReconciliationStatus.CLEARED.name, clearedOnly?.reconciliationStatus)
            assertNull(clearedOnly?.reconciledAtEpochMillis)

            val reconciledOnly = restoredAnns["manual_cash_reconciled_only"]
            assertNotNull(reconciledOnly)
            assertEquals(TransactionReconciliationStatus.RECONCILED.name, reconciledOnly?.reconciliationStatus)
            assertEquals(now - 5_000L, reconciledOnly?.reconciledAtEpochMillis)

            val withDetails = restoredAnns["manual_cash_reconciled_details"]
            assertNotNull(withDetails)
            assertEquals("Monthly statement match", withDetails?.note)
            assertEquals(listOf("verified"), withDetails?.tags)
            assertEquals(125_000L, withDetails?.billedInrOverridePaise)
            assertEquals(TransactionReconciliationStatus.RECONCILED.name, withDetails?.reconciliationStatus)
            assertEquals(now - 1_000L, withDetails?.reconciledAtEpochMillis)

            val restoredCheckpointsRaw =
                targetDb
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS)
                    ?.metadataValue
            val restoredCheckpoints =
                PassbookLocalMetadataJsonCodec.decodeAccountReconciliationCheckpoints(restoredCheckpointsRaw).associateBy { it.accountId }
            assertEquals(2, restoredCheckpoints.size)
            assertEquals(now - 10_000L, restoredCheckpoints["acct_hdfc_1234"]?.lastReconciledAtEpochMillis)
            assertEquals(450_000L, restoredCheckpoints["acct_hdfc_1234"]?.lastReconciledBalancePaise)
            assertEquals(now - 2_000L, restoredCheckpoints["acct_icici_5678"]?.lastReconciledAtEpochMillis)
            assertEquals(-120_500L, restoredCheckpoints["acct_icici_5678"]?.lastReconciledBalancePaise)
        }

    @Test
    fun financeScopedRoundTrip_preservesReconciliationStateWithoutGeneralSettings() =
        runBlocking {
            val now = 1_799_100_000_000L
            seedReconciliationSource(now)

            val safDir = tempFolder.newFolder("reconciliation_finance_only_saf")
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(TREE_URI) }
            val configRepo = ReconciliationTestBackupConfigRepository(passphrase) { ts -> createDataSource(sourceDb, ts) }
            configRepo.updateContentSelection(
                BackupContentSelection(
                    includeMmsAttachments = false,
                    includeRules = false,
                    includeReminders = false,
                    includeFinance = true,
                    includeSettings = false,
                ),
            )
            val orchestrator = createTestOrchestrator(configRepo, gateway)

            val report = orchestrator.runBackupNow(now)
            val completed =
                restoreFromGateway(
                    db = targetDb,
                    gateway = gateway,
                    archiveName = report.safResult.writtenEntry.name,
                    contentSelection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = false,
                            includeProtectedVault = false,
                        ),
                )
            assertEquals(3, completed.organizationCounts.passbookTransactionAnnotationsRestored)

            val restoredCheckpointsRaw =
                targetDb
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS)
                    ?.metadataValue
            val restoredCheckpoints = PassbookLocalMetadataJsonCodec.decodeAccountReconciliationCheckpoints(restoredCheckpointsRaw)
            assertEquals(2, restoredCheckpoints.size)
            assertNull(targetDb.appMetadataDao().getByKey("default_inbox_tab"))
        }

    @Test
    fun restoreAppSettings_mergesCheckpointsPerAccountKeepingNewerTimestamp() =
        runBlocking {
            val now = 1_799_200_000_000L
            val existingCheckpoints =
                listOf(
                    checkpoint("acct_hdfc", 5_000L, 900_000L),
                    checkpoint("acct_icici", 2_000L, 100_000L),
                    checkpoint("acct_local_only", 4_000L, 50_000L),
                )
            targetDb.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS,
                    metadataValue = PassbookLocalMetadataJsonCodec.encodeAccountReconciliationCheckpoints(existingCheckpoints),
                    createdAtEpochMillis = now - 10_000L,
                    updatedAtEpochMillis = now - 10_000L,
                ),
            )

            val incomingCheckpoints =
                listOf(
                    checkpoint("acct_hdfc", 3_000L, 800_000L),
                    checkpoint("acct_icici", 6_000L, 250_000L),
                    checkpoint("acct_sbi", 4_500L, 300_000L),
                )
            val restoredCount =
                createRestoreStore(targetDb).restoreAppSettings(
                    mapOf(
                        PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS to
                            PassbookLocalMetadataJsonCodec.encodeAccountReconciliationCheckpoints(incomingCheckpoints),
                    ),
                )
            assertEquals(1, restoredCount)

            val mergedRaw =
                targetDb
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS)
                    ?.metadataValue
            val merged = PassbookLocalMetadataJsonCodec.decodeAccountReconciliationCheckpoints(mergedRaw).associateBy { it.accountId }
            assertEquals(setOf("acct_hdfc", "acct_icici", "acct_local_only", "acct_sbi"), merged.keys)
            assertEquals(5_000L, merged["acct_hdfc"]?.lastReconciledAtEpochMillis)
            assertEquals(900_000L, merged["acct_hdfc"]?.lastReconciledBalancePaise)
            assertEquals(6_000L, merged["acct_icici"]?.lastReconciledAtEpochMillis)
            assertEquals(250_000L, merged["acct_icici"]?.lastReconciledBalancePaise)
            assertEquals(4_000L, merged["acct_local_only"]?.lastReconciledAtEpochMillis)
            assertEquals(4_500L, merged["acct_sbi"]?.lastReconciledAtEpochMillis)
            assertEquals(300_000L, merged["acct_sbi"]?.lastReconciledBalancePaise)
        }

    @Test
    fun includeFinanceFalse_excludesCheckpointsAndReconciliationAnnotationsOnBackupAndRestore() =
        runBlocking {
            val now = 1_799_300_000_000L
            seedReconciliationSource(now)

            // 1. Selective backup with includeFinance = false
            val gatewayNoFinance = DirectoryBackedSafTreeGateway(tempFolder.newFolder("reconciliation_no_finance_backup_saf"))
            gatewayNoFinance.grantPersistablePermission(TREE_URI)
            val configRepoNoFinance = ReconciliationTestBackupConfigRepository(passphrase) { ts -> createDataSource(sourceDb, ts) }
            configRepoNoFinance.updateContentSelection(BackupContentSelection(includeFinance = false, includeSettings = true))
            val noFinanceReport = createTestOrchestrator(configRepoNoFinance, gatewayNoFinance).runBackupNow(now)
            val noFinanceRestore =
                restoreFromGateway(
                    db = targetDb,
                    gateway = gatewayNoFinance,
                    archiveName = noFinanceReport.safResult.writtenEntry.name,
                    contentSelection = RestoreContentSelection(includeFinance = true, includeSettings = true),
                )
            assertFinanceExcludedAndSettingsKept(targetDb, noFinanceRestore)

            // 2. Full backup, selective restore with includeFinance = false
            val targetDb2 = buildInMemoryDb()
            try {
                val gatewayFull = DirectoryBackedSafTreeGateway(tempFolder.newFolder("reconciliation_full_for_selective_restore_saf"))
                gatewayFull.grantPersistablePermission(TREE_URI)
                val configRepoFull = ReconciliationTestBackupConfigRepository(passphrase) { ts -> createDataSource(sourceDb, ts) }
                val fullReport = createTestOrchestrator(configRepoFull, gatewayFull).runBackupNow(now)
                val selectiveRestore =
                    restoreFromGateway(
                        db = targetDb2,
                        gateway = gatewayFull,
                        archiveName = fullReport.safResult.writtenEntry.name,
                        contentSelection = RestoreContentSelection(includeFinance = false, includeSettings = true),
                    )
                assertFinanceExcludedAndSettingsKept(targetDb2, selectiveRestore)
            } finally {
                if (targetDb2.isOpen) targetDb2.close()
            }

            // 3. Classifier counts checkpoint metadata under financeCount, not settingsCount
            val checkpointKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS
            assertTrue(checkpointKey in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS)
            assertTrue(BackupSettingsAllowlist.isAllowedKey(checkpointKey))
            val validPayload =
                PassbookLocalMetadataJsonCodec.encodeAccountReconciliationCheckpoints(
                    listOf(checkpoint("acct_1", 1_000L, 500L)),
                )
            val counts = NdjsonArchiveRecordClassifier.countHeaderSettings(mapOf(checkpointKey to validPayload))
            assertEquals(1, counts.financeCount)
            assertEquals(0, counts.settingsCount)
        }

    @Test
    fun sanitizationAndNormalization_dropsMalformedCheckpointsAndClearsInvalidTimestamps() =
        runBlocking {
            val checkpointKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS
            val mixedPayload =
                """[
                    {"accountId":"acct_valid","lastReconciledAtEpochMillis":9000,"lastReconciledBalancePaise":12345},
                    {"accountId":"acct_zero","lastReconciledAtEpochMillis":0,"lastReconciledBalancePaise":100},
                    {"accountId":"acct_negative","lastReconciledAtEpochMillis":-50,"lastReconciledBalancePaise":100},
                    {"accountId":"   ","lastReconciledAtEpochMillis":9000,"lastReconciledBalancePaise":100},
                    {"malformed":true},
                    "not-an-object"
                ]"""
            val normalized = BackupSettingsAllowlist.normalizeAllowedValue(checkpointKey, mixedPayload)
            assertNotNull(normalized)
            val decoded = PassbookLocalMetadataJsonCodec.decodeAccountReconciliationCheckpoints(normalized)
            assertEquals(1, decoded.size)
            assertEquals("acct_valid", decoded.single().accountId)
            assertEquals(9_000L, decoded.single().lastReconciledAtEpochMillis)
            assertEquals(12_345L, decoded.single().lastReconciledBalancePaise)

            assertNull(BackupSettingsAllowlist.normalizeAllowedValue(checkpointKey, "not json"))
            assertNull(
                BackupSettingsAllowlist.normalizeAllowedValue(
                    checkpointKey,
                    """[{"accountId":"acct_bad","lastReconciledAtEpochMillis":0,"lastReconciledBalancePaise":500}]""",
                ),
            )

            val now = 1_799_400_000_000L
            val restoredCount =
                createRestoreStore(targetDb).restorePassbookTransactionAnnotationsBatch(
                    listOf(
                        PassbookTransactionAnnotationBackupRecord(
                            transactionId = "manual_cash_cleared_stray_ts",
                            updatedAtEpochMillis = now,
                            reconciliationStatus = "  cleared ",
                            reconciledAtEpochMillis = now,
                        ),
                        PassbookTransactionAnnotationBackupRecord(
                            transactionId = "manual_cash_reconciled_zero_ts",
                            updatedAtEpochMillis = now,
                            reconciliationStatus = "reconciled",
                            reconciledAtEpochMillis = 0L,
                        ),
                        PassbookTransactionAnnotationBackupRecord(
                            transactionId = "manual_cash_unknown_empty",
                            updatedAtEpochMillis = now,
                            reconciliationStatus = "UNKNOWN_STATE",
                            reconciledAtEpochMillis = now,
                        ),
                    ),
                ) { null }
            assertEquals(2, restoredCount)

            val restoredRaw =
                targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue
            val restored = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(restoredRaw).associateBy { it.transactionId }
            assertEquals(TransactionReconciliationStatus.CLEARED.name, restored["manual_cash_cleared_stray_ts"]?.reconciliationStatus)
            assertNull(restored["manual_cash_cleared_stray_ts"]?.reconciledAtEpochMillis)
            assertEquals(TransactionReconciliationStatus.RECONCILED.name, restored["manual_cash_reconciled_zero_ts"]?.reconciliationStatus)
            assertNull(restored["manual_cash_reconciled_zero_ts"]?.reconciledAtEpochMillis)
            assertFalse("manual_cash_unknown_empty" in restored)
        }

    @Test
    fun legacyArchiveWithoutReconciliationFieldsOrCheckpoints_restoresCleanlyAndPreservesLocalCheckpoints() =
        runBlocking {
            val now = 1_799_500_000_000L
            val existingLocalCheckpoint = checkpoint("acct_existing_local", 7_500L, 222_000L)
            targetDb.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS,
                    metadataValue =
                        PassbookLocalMetadataJsonCodec.encodeAccountReconciliationCheckpoints(listOf(existingLocalCheckpoint)),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val legacyRecordJson =
                """{"transactionId":"manual_cash_legacy_1","note":"Legacy dinner","tags":["food"],"updatedAtEpochMillis":$now}"""
            val decodedRecord = Json.decodeFromString<PassbookTransactionAnnotationBackupRecord>(legacyRecordJson)
            assertEquals(TransactionReconciliationStatus.UNCLEARED.name, decodedRecord.reconciliationStatus)
            assertNull(decodedRecord.reconciledAtEpochMillis)

            val archiveFile = tempFolder.newFile("legacy_no_reconciliation.psmsbak")
            writeLegacyEncryptedArchive(archiveFile, now, legacyRecordJson)

            val outcome =
                createRestoreManager(targetDb).restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeFinance = true),
                )
            assertTrue("Expected Completed but got $outcome", outcome is RestoreOutcome.Completed)
            assertEquals(1, (outcome as RestoreOutcome.Completed).organizationCounts.passbookTransactionAnnotationsRestored)

            val restoredAnnRaw =
                targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue
            val restoredAnn = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(restoredAnnRaw).single()
            assertEquals("manual_cash_legacy_1", restoredAnn.transactionId)
            assertEquals("Legacy dinner", restoredAnn.note)
            assertEquals(TransactionReconciliationStatus.UNCLEARED.name, restoredAnn.reconciliationStatus)
            assertNull(restoredAnn.reconciledAtEpochMillis)

            val preservedRaw =
                targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS)?.metadataValue
            assertEquals(
                listOf(existingLocalCheckpoint),
                PassbookLocalMetadataJsonCodec.decodeAccountReconciliationCheckpoints(preservedRaw),
            )
        }

    private fun checkpoint(
        accountId: String,
        reconciledAtEpochMillis: Long,
        balancePaise: Long,
    ): PassbookAccountReconciliationCheckpointWireRecord =
        PassbookAccountReconciliationCheckpointWireRecord(
            accountId = accountId,
            lastReconciledAtEpochMillis = reconciledAtEpochMillis,
            lastReconciledBalancePaise = balancePaise,
        )

    private suspend fun assertFinanceExcludedAndSettingsKept(
        db: PrivateSmsDatabase,
        restoreOutcome: RestoreOutcome.Completed,
    ) {
        assertEquals(0, restoreOutcome.organizationCounts.passbookTransactionAnnotationsRestored)
        assertNull(db.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS))
        assertNull(db.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS))
        assertEquals("PERSONAL", db.appMetadataDao().getByKey("default_inbox_tab")?.metadataValue)
    }

    private suspend fun writeLegacyEncryptedArchive(
        archiveFile: File,
        now: Long,
        legacyRecordJson: String,
    ) {
        val legacyHeaderJson =
            """{"type":"header","schemaVersion":2,"backupId":"legacy-rec-1","createdAtEpochMs":$now,"settings":{"passbook_local_financial_month_start_day":"10"}}"""
        val legacyAnnotationLine = """{"type":"passbook_transaction_annotation","record":$legacyRecordJson}"""
        StreamingBackupEngine().createAndVerifyBackupSuspend(
            destinationStore = fileArtifactStore(archiveFile),
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = UUID.randomUUID(),
            createdAtEpochMillis = now,
        ) { sink ->
            val writer = sink.writer(Charsets.UTF_8).buffered()
            writer.write(legacyHeaderJson)
            writer.newLine()
            writer.write(legacyAnnotationLine)
            writer.newLine()
            writer.flush()
        }
    }

    private companion object {
        const val TREE_URI = "content://test/reconciliation-backup"
    }
}

private class ReconciliationTestBackupConfigRepository(
    private val passphrase: CharArray,
    private val dataSourceProvider: (Long) -> StreamingBackupDataSource,
) : BackupConfigRepository {
    private var safConfig: SafFolderConfig? =
        SafFolderConfig(
            treeUri = "content://test/reconciliation-backup",
            displayPath = "Documents/ReconciliationBackup",
            providerType = SafProviderType.LOCAL_STORAGE,
            hasPersistedReadWritePermission = true,
        )
    private var driveStatus = DriveSyncStatus()
    private var scheduleConfig = BackupScheduleConfig(keepLastN = 5)
    private var contentSelection = BackupContentSelection()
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

    override fun getContentSelection(): BackupContentSelection = contentSelection

    override fun updateContentSelection(selection: BackupContentSelection) {
        contentSelection = selection
    }

    override fun getPassphraseChars(): CharArray = passphrase.copyOf()

    override fun getPrintableRecoveryKey(): String = recoveryKey

    override fun getDriveAccessToken(): String? = null

    override fun updateDriveAccessToken(token: String?) = Unit

    override fun isUnmeteredWifiConnected(): Boolean = false

    override fun isNetworkAvailable(): Boolean = false

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
        BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

    override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = dataSourceProvider(nowEpochMs)
}
