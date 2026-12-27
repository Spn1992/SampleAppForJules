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
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookOfflineFxRateWireRecord
import com.mysmsapp.privatesms.core.model.PassbookTransactionAnnotationWireRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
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
