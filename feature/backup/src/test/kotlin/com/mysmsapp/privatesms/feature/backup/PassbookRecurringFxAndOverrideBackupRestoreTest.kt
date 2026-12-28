@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringOccurrenceEntity
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringTemplateEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookOfflineFxRateWireRecord
import com.mysmsapp.privatesms.core.model.PassbookTransactionAnnotationWireRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.ManualRecurringRestoreReconciler
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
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
class PassbookRecurringFxAndOverrideBackupRestoreTest {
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

    private val passphrase = "passbook-recurring-fx-override-pass!".toCharArray()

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

    private suspend fun writeEncryptedNdjson(
        archiveFile: File,
        now: Long,
        writeRecords: suspend (BackupArchiveNdjsonCodec.NdjsonRecordWriter) -> Unit,
    ) {
        StreamingBackupEngine().createAndVerifyBackupSuspend(
            destinationStore = fileArtifactStore(archiveFile),
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = UUID.randomUUID(),
            createdAtEpochMillis = now,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writeRecords(writer)
            writer.flush()
        }
    }

    private suspend fun restoreFinanceArchive(archiveFile: File): RestoreOutcome.Completed {
        val outcome =
            createRestoreManager(targetDb).restoreFromArchiveStream(
                openArchiveStream = { archiveFile.inputStream() },
                credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeFinance = true),
            )
        assertTrue("Expected Completed but got $outcome", outcome is RestoreOutcome.Completed)
        return outcome as RestoreOutcome.Completed
    }

    @Test
    fun `round-trip preserves manual recurring templates occurrences offline FX rates and billed INR overrides`() =
        runBlocking {
            val now = 1_797_000_000_000L
            val rentTemplate = sampleRentTemplate(now)
            val salaryTemplate = sampleSalaryTemplate(now)
            val postedOccurrence = samplePostedOccurrence(now)
            val skippedOccurrence = sampleSkippedOccurrence(now)
            seedSourceDatabase(now, listOf(rentTemplate, salaryTemplate), listOf(postedOccurrence, skippedOccurrence))

            val deviceSource = createDataSource(sourceDb, now)
            val exportedSettings = BackupSettingsAllowlist.filterAllowed(deviceSource.loadSettings())
            val exportedTemplates = mutableListOf<PassbookManualRecurringTemplateBackupRecord>()
            val exportedOccurrences = mutableListOf<PassbookManualRecurringOccurrenceBackupRecord>()
            val exportedAnnotations = mutableListOf<PassbookTransactionAnnotationBackupRecord>()
            deviceSource.passbookManualRecurringTemplates().collect { exportedTemplates += it }
            deviceSource.passbookManualRecurringOccurrences().collect { exportedOccurrences += it }
            deviceSource.passbookTransactionAnnotations().collect { exportedAnnotations += it }

            val archiveFile = tempFolder.newFile("passbook_full_roundtrip.psmsbak")
            writeEncryptedNdjson(archiveFile, now) { writer ->
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                        backupId = UUID.randomUUID().toString(),
                        createdAtEpochMs = now,
                        settings = exportedSettings,
                    ),
                )
                // Deliberately write occurrences BEFORE templates to verify parent-first restore ordering
                exportedOccurrences.forEach { writer.writeRecord(NdjsonArchiveRecord.PassbookManualRecurringOccurrence(it)) }
                exportedTemplates.forEach { writer.writeRecord(NdjsonArchiveRecord.PassbookManualRecurringTemplate(it)) }
                exportedAnnotations.forEach { writer.writeRecord(NdjsonArchiveRecord.PassbookTransactionAnnotation(it)) }
            }

            val completed = restoreFinanceArchive(archiveFile)
            assertEquals(2, completed.organizationCounts.passbookManualRecurringTemplatesRestored)
            assertEquals(2, completed.organizationCounts.passbookManualRecurringOccurrencesRestored)
            assertEquals(1, completed.organizationCounts.passbookTransactionAnnotationsRestored)

            val restoredTemplates = targetDb.passbookManualRecurringTemplateDao().getAllTemplatesSnapshot().associateBy { it.id }
            assertEquals(rentTemplate, restoredTemplates[rentTemplate.id])
            assertEquals(salaryTemplate, restoredTemplates[salaryTemplate.id])

            val restoredOccurrences =
                targetDb.passbookManualRecurringTemplateDao().getAllOccurrencesSnapshot().associateBy { it.occurrenceKey }
            assertEquals(postedOccurrence, restoredOccurrences[postedOccurrence.occurrenceKey])
            assertEquals(skippedOccurrence, restoredOccurrences[skippedOccurrence.occurrenceKey])

            // Verify settled occurrence key prevents duplicate posting on re-evaluation
            assertTrue("mrt_rent:2026-11-01" in restoredOccurrences)
            assertEquals("manual_cash_rec_mrt_rent_2026-11-01", restoredOccurrences["mrt_rent:2026-11-01"]?.postedExpenseId)

            val restoredFxRaw =
                targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_OFFLINE_FX_RATES)?.metadataValue
            val restoredFx = PassbookLocalMetadataJsonCodec.decodeOfflineFxRates(restoredFxRaw)
            assertEquals(2, restoredFx.size)
            assertEquals(85_500_000L, restoredFx.first { it.currencyCode == "USD" }.rateMicroInrPerUnit)
            assertEquals(92_250_000L, restoredFx.first { it.currencyCode == "EUR" }.rateMicroInrPerUnit)

            val restoredAnnRaw =
                targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue
            val restoredAnns = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(restoredAnnRaw)
            assertEquals(1, restoredAnns.size)
            assertEquals("manual_cash_fx_1", restoredAnns.single().transactionId)
            assertEquals("", restoredAnns.single().note)
            assertTrue(restoredAnns.single().tags.isEmpty())
            assertEquals(425_000L, restoredAnns.single().billedInrOverridePaise)
        }

    @Test
    fun `restore rejects orphan occurrences malformed templates invalid FX rates and non-positive billed overrides`() =
        runBlocking {
            val now = 1_797_100_000_000L
            val archiveFile = tempFolder.newFile("passbook_sanitization.psmsbak")
            writeEncryptedNdjson(archiveFile, now) { writer ->
                writeSanitizationFixtureRecords(writer, now)
            }

            val completed = restoreFinanceArchive(archiveFile)
            assertEquals(1, completed.organizationCounts.passbookManualRecurringTemplatesRestored)
            assertEquals(0, completed.organizationCounts.passbookManualRecurringOccurrencesRestored)
            assertEquals(0, completed.organizationCounts.passbookTransactionAnnotationsRestored)

            assertEquals(1, targetDb.passbookManualRecurringTemplateDao().getAllTemplatesSnapshot().size)
            assertTrue(targetDb.passbookManualRecurringTemplateDao().getAllOccurrencesSnapshot().isEmpty())

            val restoredFxRaw =
                targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_OFFLINE_FX_RATES)?.metadataValue
            val restoredFx = PassbookLocalMetadataJsonCodec.decodeOfflineFxRates(restoredFxRaw)
            assertEquals(listOf("USD"), restoredFx.map { it.currencyCode })
            assertEquals(84_000_000L, restoredFx.single().rateMicroInrPerUnit)

            assertNull(targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS))
        }

    private fun writeSanitizationFixtureRecords(
        writer: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
        now: Long,
    ) {
        val mixedFxJson =
            """
            [
              {"currencyCode":"usd","rateMicroInrPerUnit":84000000,"updatedAtEpochMillis":$now},
              {"currencyCode":"INR","rateMicroInrPerUnit":1000000,"updatedAtEpochMillis":$now},
              {"currencyCode":"12A","rateMicroInrPerUnit":50000000,"updatedAtEpochMillis":$now},
              {"currencyCode":"GBP","rateMicroInrPerUnit":0,"updatedAtEpochMillis":$now},
              {"currencyCode":"JPY","rateMicroInrPerUnit":-100,"updatedAtEpochMillis":$now}
            ]
            """.trimIndent()
        writer.writeRecord(
            NdjsonArchiveRecord.Header(
                schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                backupId = UUID.randomUUID().toString(),
                createdAtEpochMs = now,
                settings = mapOf(PassbookLocalMetadataJsonCodec.METADATA_KEY_OFFLINE_FX_RATES to mixedFxJson),
            ),
        )
        sanitizationTemplateFixtures(now).forEach { writer.writeRecord(it) }
        sanitizationOccurrenceAndAnnotationFixtures(now).forEach { writer.writeRecord(it) }
    }

    private fun sanitizationTemplateFixtures(now: Long): List<NdjsonArchiveRecord> =
        listOf(
            NdjsonArchiveRecord.PassbookManualRecurringTemplate(
                PassbookManualRecurringTemplateBackupRecord(
                    id = "mrt_valid",
                    merchantName = "Internet",
                    amountPaise = 99_900L,
                    cadence = "MONTHLY",
                    startDateIso = "2026-01-05",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
            NdjsonArchiveRecord.PassbookManualRecurringTemplate(
                PassbookManualRecurringTemplateBackupRecord(
                    id = "mrt_bad_amount",
                    merchantName = "Zero",
                    amountPaise = 0L,
                    cadence = "MONTHLY",
                    startDateIso = "2026-01-05",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
            NdjsonArchiveRecord.PassbookManualRecurringTemplate(
                PassbookManualRecurringTemplateBackupRecord(
                    id = "mrt_bad_date",
                    merchantName = "Bad Date",
                    amountPaise = 10_000L,
                    cadence = "MONTHLY",
                    startDateIso = "not-a-date",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
        )

    private fun sanitizationOccurrenceAndAnnotationFixtures(now: Long): List<NdjsonArchiveRecord> =
        listOf(
            NdjsonArchiveRecord.PassbookManualRecurringOccurrence(
                PassbookManualRecurringOccurrenceBackupRecord(
                    occurrenceKey = "mrt_missing:2026-01-05",
                    templateId = "mrt_missing",
                    dueLocalDateIso = "2026-01-05",
                    status = "POSTED",
                    processedAtEpochMillis = now,
                ),
            ),
            NdjsonArchiveRecord.PassbookManualRecurringOccurrence(
                PassbookManualRecurringOccurrenceBackupRecord(
                    occurrenceKey = "mrt_valid:2026-01-05",
                    templateId = "mrt_valid",
                    dueLocalDateIso = "2026-01-05",
                    status = "UNKNOWN_STATUS",
                    processedAtEpochMillis = now,
                ),
            ),
            NdjsonArchiveRecord.PassbookTransactionAnnotation(
                PassbookTransactionAnnotationBackupRecord(
                    transactionId = "manual_cash_bad_override",
                    billedInrOverridePaise = 0L,
                    updatedAtEpochMillis = now,
                ),
            ),
            NdjsonArchiveRecord.PassbookTransactionAnnotation(
                PassbookTransactionAnnotationBackupRecord(
                    transactionId = "manual_cash_neg_override",
                    billedInrOverridePaise = -500L,
                    updatedAtEpochMillis = now,
                ),
            ),
        )

    @Test
    fun `streaming data source exports manual recurring templates and occurrences incrementally across pages`() =
        runBlocking {
            val now = 1_797_200_000_000L
            val totalRows = 235
            val templates =
                (1..totalRows).map { idx ->
                    val id = "mrt_%04d".format(idx)
                    PassbookManualRecurringTemplateEntity(
                        id = id,
                        direction = "DEBIT",
                        merchantName = "Vendor $idx",
                        amountPaise = 10_000L * idx,
                        cadence = "MONTHLY",
                        startDateIso = "2026-01-01",
                        postingMode = "AUTO_POST",
                        lifecycleState = "ACTIVE",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    )
                }
            val occurrences =
                templates.map { tpl ->
                    PassbookManualRecurringOccurrenceEntity(
                        occurrenceKey = "${tpl.id}:2026-01-01",
                        templateId = tpl.id,
                        dueLocalDateIso = "2026-01-01",
                        status = "POSTED",
                        postedExpenseId = "manual_cash_rec_${tpl.id}_2026-01-01",
                        processedAtEpochMillis = now,
                    )
                }
            sourceDb.passbookManualRecurringTemplateDao().upsertTemplates(templates)
            sourceDb.passbookManualRecurringTemplateDao().upsertOccurrences(occurrences)

            val deviceSource = createDataSource(sourceDb, now)
            val streamedTemplateIds = mutableListOf<String>()
            val streamedOccurrenceKeys = mutableListOf<String>()
            deviceSource.passbookManualRecurringTemplates().collect { streamedTemplateIds += it.id }
            deviceSource.passbookManualRecurringOccurrences().collect { streamedOccurrenceKeys += it.occurrenceKey }

            assertEquals(templates.map { it.id }, streamedTemplateIds)
            assertEquals(occurrences.map { it.occurrenceKey }, streamedOccurrenceKeys)
        }

    @Test
    fun `legacy encrypted archive without recurring records FX rates or billedInrOverridePaise restores cleanly`() =
        runBlocking {
            val now = 1_797_300_000_000L
            val archiveFile = tempFolder.newFile("passbook_legacy.psmsbak")
            val legacyHeaderJson =
                """{"type":"header","schemaVersion":2,"backupId":"legacy-1","createdAtEpochMs":$now,"settings":{"passbook_local_financial_month_start_day":"5"}}"""
            val legacyAnnotationJson =
                """{"type":"passbook_transaction_annotation","record":{"transactionId":"manual_cash_legacy_1","note":"Legacy note","tags":["food"],"updatedAtEpochMillis":$now}}"""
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
                writer.write(legacyAnnotationJson)
                writer.newLine()
                writer.flush()
            }

            val completed = restoreFinanceArchive(archiveFile)
            assertEquals(0, completed.organizationCounts.passbookManualRecurringTemplatesRestored)
            assertEquals(0, completed.organizationCounts.passbookManualRecurringOccurrencesRestored)
            assertEquals(1, completed.organizationCounts.passbookTransactionAnnotationsRestored)
            assertTrue(targetDb.passbookManualRecurringTemplateDao().getAllTemplatesSnapshot().isEmpty())
            assertTrue(targetDb.passbookManualRecurringTemplateDao().getAllOccurrencesSnapshot().isEmpty())
            assertNull(targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_OFFLINE_FX_RATES))

            val restoredAnnRaw =
                targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)?.metadataValue
            val restoredAnn = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(restoredAnnRaw).single()
            assertNotNull(restoredAnn)
            assertEquals("Legacy note", restoredAnn.note)
            assertNull(restoredAnn.billedInrOverridePaise)
        }

    @Test
    fun `date-scoped backup exports full occurrence history for included templates`() =
        runBlocking {
            val nowMs = istEpochMillis(2026, 11, 14)
            seedDateScopedRecurringFixtures(sourceDb, preWindowMs = istEpochMillis(2026, 10, 1), inWindowMs = istEpochMillis(2026, 11, 1))
            val safDir = tempFolder.newFolder("scoped_recurring_saf")
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(SCOPED_TREE_URI) }
            val configRepo = DeviceDbBackupConfigRepository(passphrase) { ts -> createDataSource(sourceDb, ts) }
            val orchestrator = createTestOrchestrator(configRepo, gateway)

            configRepo.updateContentSelection(BackupContentSelection(dateRangePreset = BackupDateRangePreset.LAST_30_DAYS))
            val scopedReport = orchestrator.runBackupNow(nowMs)
            val outcome = restoreFromGateway(targetDb, gateway, scopedReport.safResult.writtenEntry.name)
            assertTrue("Expected Completed but got $outcome", outcome is RestoreOutcome.Completed)

            val restoredTemplates = targetDb.passbookManualRecurringTemplateDao().getAllTemplatesSnapshot().associateBy { it.id }
            assertEquals(setOf("mrt_rent_scoped", "mrt_edited_scoped"), restoredTemplates.keys)
            val restoredOccurrences =
                targetDb.passbookManualRecurringTemplateDao().getAllOccurrencesSnapshot().associateBy { it.occurrenceKey }
            assertEquals(
                setOf(
                    "mrt_rent_scoped:2026-09-01",
                    "mrt_rent_scoped:2026-10-01",
                    "mrt_rent_scoped:2026-11-01",
                    "mrt_edited_scoped:2026-08-01",
                    "mrt_edited_scoped:2026-09-01",
                ),
                restoredOccurrences.keys,
            )
            assertEquals("POSTED", restoredOccurrences["mrt_rent_scoped:2026-09-01"]?.status)
            assertEquals("manual_cash_rec_mrt_rent_scoped_2026-09-01", restoredOccurrences["mrt_rent_scoped:2026-09-01"]?.postedExpenseId)
        }

    @Test
    fun `thread-filtered backup excludes manual recurring templates and occurrences`() =
        runBlocking {
            val nowMs = istEpochMillis(2026, 11, 14)
            seedDateScopedRecurringFixtures(sourceDb, preWindowMs = istEpochMillis(2026, 10, 1), inWindowMs = istEpochMillis(2026, 11, 1))
            val safDir = tempFolder.newFolder("thread_scoped_recurring_saf")
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(SCOPED_TREE_URI) }
            val configRepo = DeviceDbBackupConfigRepository(passphrase) { ts -> createDataSource(sourceDb, ts) }
            val orchestrator = createTestOrchestrator(configRepo, gateway)

            configRepo.updateContentSelection(
                BackupContentSelection(dateRangePreset = BackupDateRangePreset.LAST_30_DAYS, includedThreadIds = setOf(10L)),
            )
            val threadScopedReport = orchestrator.runBackupNow(nowMs)
            val outcome = restoreFromGateway(targetDb, gateway, threadScopedReport.safResult.writtenEntry.name)
            assertTrue("Expected Completed but got $outcome", outcome is RestoreOutcome.Completed)
            assertTrue(targetDb.passbookManualRecurringTemplateDao().getAllTemplatesSnapshot().isEmpty())
            assertTrue(targetDb.passbookManualRecurringTemplateDao().getAllOccurrencesSnapshot().isEmpty())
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
    ): RestoreOutcome =
        createRestoreManager(db).restoreFromArchiveStream(
            openArchiveStream = { gateway.openArchiveInputStream(SCOPED_TREE_URI, archiveName) },
            credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
            conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
            contentSelection = RestoreContentSelection(includeFinance = true),
        )

    @Test
    fun `legacy partial date-scoped archive reconciles missing pre-window occurrences without clobbering local history`() =
        runBlocking {
            val windowStartMs = istEpochMillis(2026, 10, 15)
            val nowMs = istEpochMillis(2026, 11, 14)
            val localPosted =
                PassbookManualRecurringOccurrenceEntity(
                    occurrenceKey = "mrt_partial_local:2026-08-20",
                    templateId = "mrt_partial_local",
                    dueLocalDateIso = "2026-08-20",
                    status = "POSTED",
                    postedExpenseId = "manual_cash_rec_mrt_partial_local_2026-08-20",
                    processedAtEpochMillis = istEpochMillis(2026, 8, 20),
                )
            targetDb.passbookManualRecurringTemplateDao().upsertOccurrences(listOf(localPosted))

            val archiveFile = tempFolder.newFile("passbook_legacy_partial_scoped.psmsbak")
            writeEncryptedNdjson(archiveFile, nowMs) { writer ->
                writeLegacyPartialScopedFixture(writer, windowStartMs = windowStartMs, nowMs = nowMs)
            }

            val completed = restoreFinanceArchive(archiveFile)
            assertEquals(2, completed.organizationCounts.passbookManualRecurringTemplatesRestored)
            assertEquals(1, completed.organizationCounts.passbookManualRecurringOccurrencesRestored)

            val restoredTemplates = targetDb.passbookManualRecurringTemplateDao().getAllTemplatesSnapshot().associateBy { it.id }
            assertEquals(8, restoredTemplates["mrt_partial_rent"]?.remainingCount)
            assertEquals("2026-11-01", restoredTemplates["mrt_partial_rent"]?.lastProcessedDueDateIso)
            assertNull(targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES))

            val restoredOccurrences =
                targetDb.passbookManualRecurringTemplateDao().getAllOccurrencesSnapshot().associateBy { it.occurrenceKey }
            for (preWindowKey in listOf("mrt_partial_rent:2026-08-01", "mrt_partial_rent:2026-09-01", "mrt_partial_rent:2026-10-01")) {
                val row = restoredOccurrences[preWindowKey]
                assertNotNull("Expected reconciled row for $preWindowKey", row)
                assertEquals("SKIPPED", row?.status)
                assertNull(row?.postedExpenseId)
                assertEquals(0L, row?.processedAtEpochMillis)
            }
            assertEquals("POSTED", restoredOccurrences["mrt_partial_rent:2026-11-01"]?.status)
            assertEquals(localPosted, restoredOccurrences["mrt_partial_local:2026-08-20"])
            assertEquals("SKIPPED", restoredOccurrences["mrt_partial_local:2026-09-20"]?.status)
            assertNull("In-window gap must not be auto-filled", restoredOccurrences["mrt_partial_local:2026-10-20"])
        }

    @Test
    fun `legacy date-scoped restore synthesizes omitted boundary-day occurrence and preserves existing posted row`() =
        runBlocking {
            val windowStartMs = istEpochMillisAt(2026, 10, 15, hour = 14, minute = 30)
            val nowMs = istEpochMillisAt(2026, 11, 14, hour = 14, minute = 30)
            val boundaryPostedMs = istEpochMillisAt(2026, 10, 15, hour = 18, minute = 0)
            val archiveFile = tempFolder.newFile("passbook_legacy_boundary_day.psmsbak")
            writeEncryptedNdjson(archiveFile, nowMs) { writer ->
                writeLegacyBoundaryDayFixture(writer, windowStartMs, nowMs, boundaryPostedMs)
            }
            val completed = restoreFinanceArchive(archiveFile)
            assertEquals(2, completed.organizationCounts.passbookManualRecurringTemplatesRestored)
            assertEquals(2, completed.organizationCounts.passbookManualRecurringOccurrencesRestored)
            val restoredOccurrences =
                targetDb.passbookManualRecurringTemplateDao().getAllOccurrencesSnapshot().associateBy { it.occurrenceKey }
            assertLegacyBoundaryDayRestoredOccurrences(restoredOccurrences, boundaryPostedMs)
        }

    @Test
    fun `reconciler respects lastProcessedDueDate endDate and strictly in-window gaps on mid-day cutoff`() {
        val windowStartMs = istEpochMillisAt(2026, 10, 15, hour = 14, minute = 30)
        val synthesized =
            ManualRecurringRestoreReconciler
                .collectMissingPreWindowOccurrences(
                    templates = boundaryReconcilerTemplates(windowStartMs),
                    windowStartEpochMs = windowStartMs,
                    existingOccurrences = boundaryReconcilerExistingOccurrences(),
                ).associateBy { it.occurrenceKey }
        assertBoundaryReconcilerResults(synthesized)
    }

    private suspend fun seedSourceDatabase(
        now: Long,
        templates: List<PassbookManualRecurringTemplateEntity>,
        occurrences: List<PassbookManualRecurringOccurrenceEntity>,
    ) {
        sourceDb.passbookManualRecurringTemplateDao().upsertTemplates(templates)
        sourceDb.passbookManualRecurringTemplateDao().upsertOccurrences(occurrences)
        val fxJson =
            PassbookLocalMetadataJsonCodec.encodeOfflineFxRates(
                listOf(
                    PassbookOfflineFxRateWireRecord("USD", 85_500_000L, now),
                    PassbookOfflineFxRateWireRecord("EUR", 92_250_000L, now),
                ),
            )
        val annotationJson =
            PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(
                listOf(
                    PassbookTransactionAnnotationWireRecord(
                        transactionId = "manual_cash_fx_1",
                        note = "",
                        tags = emptyList(),
                        updatedAtEpochMillis = now,
                        billedInrOverridePaise = 425_000L,
                    ),
                ),
            )
        sourceDb.appMetadataDao().upsertAll(
            listOf(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_OFFLINE_FX_RATES,
                    metadataValue = fxJson,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS,
                    metadataValue = annotationJson,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
        )
    }

    private fun sampleRentTemplate(now: Long): PassbookManualRecurringTemplateEntity =
        PassbookManualRecurringTemplateEntity(
            id = "mrt_rent",
            direction = "DEBIT",
            merchantName = "House Rent",
            amountPaise = 2_500_000L,
            categoryKey = "BILLS",
            cadence = "MONTHLY",
            startDateIso = "2026-01-01",
            endDateIso = "2027-12-01",
            remainingCount = 12,
            postingMode = "AUTO_POST",
            lifecycleState = "ACTIVE",
            note = "Monthly apartment rent",
            tagsJson = """["housing","fixed"]""",
            lastProcessedDueDateIso = "2026-11-01",
            createdAtEpochMillis = now - 10_000L,
            updatedAtEpochMillis = now,
        )

    private fun sampleSalaryTemplate(now: Long): PassbookManualRecurringTemplateEntity =
        PassbookManualRecurringTemplateEntity(
            id = "mrt_freelance",
            direction = "CREDIT",
            merchantName = "Retainer Payout",
            amountPaise = 5_000_000L,
            categoryKey = "INCOME",
            cadence = "WEEKLY",
            startDateIso = "2026-06-01",
            endDateIso = null,
            remainingCount = null,
            postingMode = "CONFIRM_ON_DUE",
            lifecycleState = "PAUSED",
            note = "",
            tagsJson = "[]",
            lastProcessedDueDateIso = "2026-10-19",
            createdAtEpochMillis = now - 20_000L,
            updatedAtEpochMillis = now - 1_000L,
        )

    private fun samplePostedOccurrence(now: Long): PassbookManualRecurringOccurrenceEntity =
        PassbookManualRecurringOccurrenceEntity(
            occurrenceKey = "mrt_rent:2026-11-01",
            templateId = "mrt_rent",
            dueLocalDateIso = "2026-11-01",
            status = "POSTED",
            postedExpenseId = "manual_cash_rec_mrt_rent_2026-11-01",
            processedAtEpochMillis = now - 500L,
        )

    private fun sampleSkippedOccurrence(now: Long): PassbookManualRecurringOccurrenceEntity =
        PassbookManualRecurringOccurrenceEntity(
            occurrenceKey = "mrt_freelance:2026-10-19",
            templateId = "mrt_freelance",
            dueLocalDateIso = "2026-10-19",
            status = "SKIPPED",
            postedExpenseId = null,
            processedAtEpochMillis = now - 2_000L,
        )
}

private const val SCOPED_TREE_URI = "content://test/scoped-recurring"

private fun istEpochMillis(
    year: Int,
    month: Int,
    day: Int,
): Long = istEpochMillisAt(year, month, day, hour = 12, minute = 0)

private fun istEpochMillisAt(
    year: Int,
    month: Int,
    day: Int,
    hour: Int,
    minute: Int,
): Long =
    java.time.LocalDate
        .of(year, month, day)
        .atTime(hour, minute)
        .atZone(java.time.ZoneId.of("Asia/Kolkata"))
        .toInstant()
        .toEpochMilli()

private suspend fun seedDateScopedRecurringFixtures(
    db: PrivateSmsDatabase,
    preWindowMs: Long,
    inWindowMs: Long,
) {
    val dao = db.passbookManualRecurringTemplateDao()
    dao.upsertTemplates(dateScopedRecurringTemplates(preWindowMs, inWindowMs))
    dao.upsertOccurrences(dateScopedRecurringOccurrences(preWindowMs, inWindowMs))
}

private fun dateScopedRecurringTemplates(
    preWindowMs: Long,
    inWindowMs: Long,
): List<PassbookManualRecurringTemplateEntity> =
    listOf(
        PassbookManualRecurringTemplateEntity(
            id = "mrt_rent_scoped",
            direction = "DEBIT",
            merchantName = "House Rent",
            amountPaise = 2_500_000L,
            cadence = "MONTHLY",
            startDateIso = "2026-09-01",
            remainingCount = 12,
            postingMode = "AUTO_POST",
            lifecycleState = "ACTIVE",
            lastProcessedDueDateIso = "2026-11-01",
            createdAtEpochMillis = preWindowMs,
            updatedAtEpochMillis = preWindowMs,
        ),
        PassbookManualRecurringTemplateEntity(
            id = "mrt_old_scoped",
            direction = "DEBIT",
            merchantName = "Old Subscription",
            amountPaise = 50_000L,
            cadence = "MONTHLY",
            startDateIso = "2026-01-01",
            postingMode = "AUTO_POST",
            lifecycleState = "PAUSED",
            lastProcessedDueDateIso = "2026-01-01",
            createdAtEpochMillis = preWindowMs,
            updatedAtEpochMillis = preWindowMs,
        ),
        PassbookManualRecurringTemplateEntity(
            id = "mrt_edited_scoped",
            direction = "DEBIT",
            merchantName = "Broadband",
            amountPaise = 99_900L,
            cadence = "MONTHLY",
            startDateIso = "2026-08-01",
            postingMode = "CONFIRM_ON_DUE",
            lifecycleState = "ACTIVE",
            lastProcessedDueDateIso = "2026-09-01",
            createdAtEpochMillis = preWindowMs,
            updatedAtEpochMillis = inWindowMs,
        ),
    )

private fun dateScopedRecurringOccurrences(
    preWindowMs: Long,
    inWindowMs: Long,
): List<PassbookManualRecurringOccurrenceEntity> =
    listOf(
        postedOccurrenceEntity("mrt_rent_scoped", "2026-09-01", preWindowMs),
        postedOccurrenceEntity("mrt_rent_scoped", "2026-10-01", preWindowMs),
        postedOccurrenceEntity("mrt_rent_scoped", "2026-11-01", inWindowMs),
        postedOccurrenceEntity("mrt_old_scoped", "2026-01-01", preWindowMs),
        postedOccurrenceEntity("mrt_edited_scoped", "2026-08-01", preWindowMs),
        PassbookManualRecurringOccurrenceEntity(
            occurrenceKey = "mrt_edited_scoped:2026-09-01",
            templateId = "mrt_edited_scoped",
            dueLocalDateIso = "2026-09-01",
            status = "SKIPPED",
            postedExpenseId = null,
            processedAtEpochMillis = preWindowMs,
        ),
    )

private fun postedOccurrenceEntity(
    templateId: String,
    dueDateIso: String,
    processedAtMs: Long,
): PassbookManualRecurringOccurrenceEntity =
    PassbookManualRecurringOccurrenceEntity(
        occurrenceKey = "$templateId:$dueDateIso",
        templateId = templateId,
        dueLocalDateIso = dueDateIso,
        status = "POSTED",
        postedExpenseId = "manual_cash_rec_${templateId}_$dueDateIso",
        processedAtEpochMillis = processedAtMs,
    )

private fun writeLegacyPartialScopedFixture(
    writer: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    windowStartMs: Long,
    nowMs: Long,
) {
    writer.writeRecord(
        NdjsonArchiveRecord.Header(
            schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
            backupId = UUID.randomUUID().toString(),
            createdAtEpochMs = nowMs,
            scopeSummary = BackupArchiveScopeSummary("LAST_30_DAYS", startEpochMs = windowStartMs, endEpochMs = nowMs),
        ),
    )
    legacyPartialScopedTemplates(windowStartMs, nowMs).forEach { writer.writeRecord(it) }
    writer.writeRecord(
        NdjsonArchiveRecord.PassbookManualRecurringOccurrence(
            PassbookManualRecurringOccurrenceBackupRecord(
                occurrenceKey = "mrt_partial_rent:2026-11-01",
                templateId = "mrt_partial_rent",
                dueLocalDateIso = "2026-11-01",
                status = "POSTED",
                postedExpenseId = "manual_cash_rec_mrt_partial_rent_2026-11-01",
                processedAtEpochMillis = nowMs - 1_000L,
            ),
        ),
    )
}

private fun legacyPartialScopedTemplates(
    windowStartMs: Long,
    nowMs: Long,
): List<NdjsonArchiveRecord> =
    listOf(
        NdjsonArchiveRecord.PassbookManualRecurringTemplate(
            PassbookManualRecurringTemplateBackupRecord(
                id = "mrt_partial_rent",
                merchantName = "House Rent",
                amountPaise = 2_500_000L,
                cadence = "MONTHLY",
                startDateIso = "2026-08-01",
                remainingCount = 8,
                postingMode = "AUTO_POST",
                lifecycleState = "ACTIVE",
                lastProcessedDueDateIso = "2026-11-01",
                createdAtEpochMillis = windowStartMs - 10_000L,
                updatedAtEpochMillis = nowMs,
            ),
        ),
        NdjsonArchiveRecord.PassbookManualRecurringTemplate(
            PassbookManualRecurringTemplateBackupRecord(
                id = "mrt_partial_local",
                merchantName = "Gym",
                amountPaise = 150_000L,
                cadence = "MONTHLY",
                startDateIso = "2026-08-20",
                postingMode = "CONFIRM_ON_DUE",
                lifecycleState = "ACTIVE",
                lastProcessedDueDateIso = "2026-11-20",
                createdAtEpochMillis = windowStartMs - 10_000L,
                updatedAtEpochMillis = nowMs,
            ),
        ),
    )

private fun writeLegacyBoundaryDayFixture(
    writer: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    windowStartMs: Long,
    nowMs: Long,
    boundaryPostedMs: Long,
) {
    writer.writeRecord(
        NdjsonArchiveRecord.Header(
            schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
            backupId = UUID.randomUUID().toString(),
            createdAtEpochMs = nowMs,
            scopeSummary = BackupArchiveScopeSummary("LAST_30_DAYS", startEpochMs = windowStartMs, endEpochMs = nowMs),
        ),
    )
    legacyBoundaryDayTemplates(windowStartMs, nowMs).forEach { writer.writeRecord(it) }
    legacyBoundaryDayOccurrences(nowMs, boundaryPostedMs).forEach { writer.writeRecord(it) }
}

private fun legacyBoundaryDayTemplates(
    windowStartMs: Long,
    nowMs: Long,
): List<NdjsonArchiveRecord> =
    listOf(
        NdjsonArchiveRecord.PassbookManualRecurringTemplate(
            PassbookManualRecurringTemplateBackupRecord(
                id = "mrt_boundary_omitted",
                merchantName = "Daily Coffee",
                amountPaise = 25_000L,
                cadence = "DAILY",
                startDateIso = "2026-10-14",
                postingMode = "AUTO_POST",
                lifecycleState = "ACTIVE",
                lastProcessedDueDateIso = "2026-10-17",
                createdAtEpochMillis = windowStartMs - 86_400_000L,
                updatedAtEpochMillis = nowMs,
            ),
        ),
        NdjsonArchiveRecord.PassbookManualRecurringTemplate(
            PassbookManualRecurringTemplateBackupRecord(
                id = "mrt_boundary_posted",
                merchantName = "Evening Transit",
                amountPaise = 15_000L,
                cadence = "DAILY",
                startDateIso = "2026-10-14",
                postingMode = "AUTO_POST",
                lifecycleState = "ACTIVE",
                lastProcessedDueDateIso = "2026-10-15",
                createdAtEpochMillis = windowStartMs - 86_400_000L,
                updatedAtEpochMillis = nowMs,
            ),
        ),
    )

private fun legacyBoundaryDayOccurrences(
    nowMs: Long,
    boundaryPostedMs: Long,
): List<NdjsonArchiveRecord> =
    listOf(
        NdjsonArchiveRecord.PassbookManualRecurringOccurrence(
            PassbookManualRecurringOccurrenceBackupRecord(
                occurrenceKey = "mrt_boundary_omitted:2026-10-17",
                templateId = "mrt_boundary_omitted",
                dueLocalDateIso = "2026-10-17",
                status = "POSTED",
                postedExpenseId = "manual_cash_rec_mrt_boundary_omitted_2026-10-17",
                processedAtEpochMillis = nowMs - 1_000L,
            ),
        ),
        NdjsonArchiveRecord.PassbookManualRecurringOccurrence(
            PassbookManualRecurringOccurrenceBackupRecord(
                occurrenceKey = "mrt_boundary_posted:2026-10-15",
                templateId = "mrt_boundary_posted",
                dueLocalDateIso = "2026-10-15",
                status = "POSTED",
                postedExpenseId = "manual_cash_rec_mrt_boundary_posted_2026-10-15",
                processedAtEpochMillis = boundaryPostedMs,
            ),
        ),
    )

private fun assertLegacyBoundaryDayRestoredOccurrences(
    restoredOccurrences: Map<String, PassbookManualRecurringOccurrenceEntity>,
    boundaryPostedMs: Long,
) {
    val synthesizedBoundary = restoredOccurrences["mrt_boundary_omitted:2026-10-15"]
    assertNotNull("Omitted boundary-day occurrence should be synthesized as SKIPPED", synthesizedBoundary)
    assertEquals("SKIPPED", synthesizedBoundary?.status)
    assertNull(synthesizedBoundary?.postedExpenseId)
    assertEquals(0L, synthesizedBoundary?.processedAtEpochMillis)
    assertEquals("SKIPPED", restoredOccurrences["mrt_boundary_omitted:2026-10-14"]?.status)
    assertNull(
        "Strictly in-window gap after windowStartDate must remain unfilled",
        restoredOccurrences["mrt_boundary_omitted:2026-10-16"],
    )
    assertEquals("POSTED", restoredOccurrences["mrt_boundary_omitted:2026-10-17"]?.status)

    val preservedBoundary = restoredOccurrences["mrt_boundary_posted:2026-10-15"]
    assertNotNull("Existing boundary-day POSTED row must be preserved", preservedBoundary)
    assertEquals("POSTED", preservedBoundary?.status)
    assertEquals("manual_cash_rec_mrt_boundary_posted_2026-10-15", preservedBoundary?.postedExpenseId)
    assertEquals(boundaryPostedMs, preservedBoundary?.processedAtEpochMillis)
    assertEquals("SKIPPED", restoredOccurrences["mrt_boundary_posted:2026-10-14"]?.status)
}

private fun boundaryReconcilerExistingOccurrences(): List<PassbookManualRecurringOccurrenceEntity> =
    listOf(
        postedOccurrenceEntity("mrt_keep_boundary", "2026-10-15", istEpochMillisAt(2026, 10, 15, hour = 18, minute = 0)),
        postedOccurrenceEntity("mrt_omitted_boundary", "2026-10-17", istEpochMillisAt(2026, 10, 17, hour = 9, minute = 0)),
    )

private fun assertBoundaryReconcilerResults(synthesized: Map<String, PassbookManualRecurringOccurrenceEntity>) {
    assertEquals(
        setOf(
            "mrt_omitted_boundary:2026-10-14",
            "mrt_omitted_boundary:2026-10-15",
            "mrt_keep_boundary:2026-10-14",
            "mrt_before_last_processed:2026-10-14",
            "mrt_before_end_date:2026-10-14",
        ),
        synthesized.keys,
    )
    assertTrue(synthesized.values.all { it.status == "SKIPPED" && it.postedExpenseId == null && it.processedAtEpochMillis == 0L })
    assertNull("Existing boundary-day POSTED row must not be re-synthesized", synthesized["mrt_keep_boundary:2026-10-15"])
    assertNull(
        "Boundary-day date after lastProcessedDueDate must not be synthesized",
        synthesized["mrt_before_last_processed:2026-10-15"],
    )
    assertNull("Boundary-day date after endDate must not be synthesized", synthesized["mrt_before_end_date:2026-10-15"])
    assertNull("Strictly in-window gap after windowStartDate must remain unfilled", synthesized["mrt_omitted_boundary:2026-10-16"])
}

private fun boundaryReconcilerTemplates(windowStartMs: Long): List<PassbookManualRecurringTemplateEntity> =
    listOf(
        PassbookManualRecurringTemplateEntity(
            id = "mrt_omitted_boundary",
            direction = "DEBIT",
            merchantName = "Daily Coffee",
            amountPaise = 25_000L,
            cadence = "DAILY",
            startDateIso = "2026-10-14",
            postingMode = "AUTO_POST",
            lifecycleState = "ACTIVE",
            lastProcessedDueDateIso = "2026-10-17",
            createdAtEpochMillis = windowStartMs - 86_400_000L,
            updatedAtEpochMillis = windowStartMs,
        ),
        PassbookManualRecurringTemplateEntity(
            id = "mrt_keep_boundary",
            direction = "DEBIT",
            merchantName = "Evening Transit",
            amountPaise = 15_000L,
            cadence = "DAILY",
            startDateIso = "2026-10-14",
            postingMode = "AUTO_POST",
            lifecycleState = "ACTIVE",
            lastProcessedDueDateIso = "2026-10-15",
            createdAtEpochMillis = windowStartMs - 86_400_000L,
            updatedAtEpochMillis = windowStartMs,
        ),
        PassbookManualRecurringTemplateEntity(
            id = "mrt_before_last_processed",
            direction = "DEBIT",
            merchantName = "Unpaid Boundary",
            amountPaise = 30_000L,
            cadence = "DAILY",
            startDateIso = "2026-10-14",
            postingMode = "AUTO_POST",
            lifecycleState = "ACTIVE",
            lastProcessedDueDateIso = "2026-10-14",
            createdAtEpochMillis = windowStartMs - 86_400_000L,
            updatedAtEpochMillis = windowStartMs,
        ),
        PassbookManualRecurringTemplateEntity(
            id = "mrt_before_end_date",
            direction = "DEBIT",
            merchantName = "Ended Series",
            amountPaise = 40_000L,
            cadence = "DAILY",
            startDateIso = "2026-10-14",
            endDateIso = "2026-10-14",
            postingMode = "AUTO_POST",
            lifecycleState = "ACTIVE",
            lastProcessedDueDateIso = "2026-10-15",
            createdAtEpochMillis = windowStartMs - 86_400_000L,
            updatedAtEpochMillis = windowStartMs,
        ),
    )

private class DeviceDbBackupConfigRepository(
    private val passphrase: CharArray,
    private val dataSourceProvider: (Long) -> StreamingBackupDataSource,
) : BackupConfigRepository {
    private var safConfig: SafFolderConfig? =
        SafFolderConfig(
            treeUri = "content://test/scoped-recurring",
            displayPath = "Documents/ScopedRecurring",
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
