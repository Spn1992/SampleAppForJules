package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.Trai1909ReportEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.formatRestoreCompletedStatus
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThreadSignatureAndTrai1909BackupRoundTripTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var smsProvider: WaveN39PreferencesAndCustomizationsBackupTest.ThreadAwareSmsContentProvider
    private lateinit var database: PrivateSmsDatabase

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        smsProvider =
            Robolectric.setupContentProvider(
                WaveN39PreferencesAndCustomizationsBackupTest.ThreadAwareSmsContentProvider::class.java,
                "sms",
            )
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun backupSettingsAllowlist_blocksRawThreadSignatureKeysAndNormalizesOverrideValues() {
        assertFalse(BackupSettingsAllowlist.isAllowedKey("sms_signature_thread:thread:10"))
        assertFalse(BackupSettingsAllowlist.isAllowedKey("sms_signature_thread:addr:+15551234567"))
        assertEquals("disabled", BackupSettingsAllowlist.normalizeConversationSignatureOverrideValue("DISABLED"))
        assertEquals("disabled", BackupSettingsAllowlist.normalizeConversationSignatureOverrideValue("custom:   "))
        assertEquals(
            "custom:Sent from work",
            BackupSettingsAllowlist.normalizeConversationSignatureOverrideValue("custom:  Sent from work  "),
        )
        assertEquals(
            "custom:Legacy text",
            BackupSettingsAllowlist.normalizeConversationSignatureOverrideValue("  Legacy text  "),
        )
        assertNull(BackupSettingsAllowlist.normalizeConversationSignatureOverrideValue("   "))
    }

    @Test
    fun roundTrip_preservesDisabledAndCustomThreadSignaturesAcrossRemappedThreadsAndExcludesFromHeader() =
        runBlocking {
            val passphrase = "sig-roundtrip-passphrase".toCharArray()
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ASigRoundTrip"
            val logger = PrivacySafeLogger()
            val safStorage = createSafStorage(tempFolder.newFolder("saf_sig"), treeUri, logger)
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val attachmentCrypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("crypto_sig"), PassThroughMasterKeyWrapper())

            seedSourceSignatureRows()
            val orchestrator = buildOrchestrator(treeUri, passphrase, safStorage, attachmentCrypto, dispatcherProvider, logger)
            assertNotNull(orchestrator.runBackupNow(nowEpochMs = 1_730_000_010_000L).safResult)

            val latestBackup = safStorage.listBackups(treeUri).first()
            verifyHeaderExcludesThreadSignatureKeys(safStorage, treeUri, latestBackup.uriString, passphrase)

            database.clearAllTables()
            smsProvider.clear()
            smsProvider.insertRow(77L, "+15551110001", "Work hello", 1_730_000_000_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
            smsProvider.insertRow(88L, "+15552220002", "Personal hello", 1_730_000_001_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)

            val restoreManager = buildRestoreManager(attachmentCrypto, dispatcherProvider, logger)
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                ) as RestoreOutcome.Completed

            assertEquals(2, outcome.organizationCounts.threadCustomizationsRestored)
            assertNull(database.appMetadataDao().getByKey("${SmsSignatureResolver.KEY_THREAD_SIGNATURE_PREFIX}thread:10"))
            assertNull(database.appMetadataDao().getByKey("${SmsSignatureResolver.KEY_THREAD_SIGNATURE_PREFIX}thread:20"))
            assertEquals(
                ConversationSignatureOverride.Custom("Sent from Work"),
                SmsSignatureResolver.parseConversationOverride(
                    database.appMetadataDao().getByKey("${SmsSignatureResolver.KEY_THREAD_SIGNATURE_PREFIX}thread:77")?.metadataValue,
                ),
            )
            assertEquals(
                ConversationSignatureOverride.Disabled,
                SmsSignatureResolver.parseConversationOverride(
                    database.appMetadataDao().getByKey("${SmsSignatureResolver.KEY_THREAD_SIGNATURE_PREFIX}thread:88")?.metadataValue,
                ),
            )
        }

    @Test
    fun roundTrip_preservesQueuedFailedAndAcknowledgedTrai1909ReportsAndFormatsStatus() =
        runBlocking {
            val passphrase = "trai-roundtrip-passphrase".toCharArray()
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ATraiRoundTrip"
            val logger = PrivacySafeLogger()
            val safStorage = createSafStorage(tempFolder.newFolder("saf_trai"), treeUri, logger)
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val attachmentCrypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("crypto_trai"), PassThroughMasterKeyWrapper())

            val seededReports = sampleTrai1909Entities()
            database.trai1909ReportDao().upsertAll(seededReports)

            val orchestrator = buildOrchestrator(treeUri, passphrase, safStorage, attachmentCrypto, dispatcherProvider, logger)
            assertNotNull(orchestrator.runBackupNow(nowEpochMs = 1_730_000_050_000L).safResult)
            val latestBackup = safStorage.listBackups(treeUri).first()

            seededReports.forEach { database.trai1909ReportDao().deleteById(it.reportId) }
            val restoreManager = buildRestoreManager(attachmentCrypto, dispatcherProvider, logger)

            val preview =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    stagingDirectory = tempFolder.newFolder("staging_trai_preview"),
                    requirePreview = true,
                ) as RestoreOutcome.PreviewReady
            try {
                assertEquals(3, preview.preview.rulesCount)
            } finally {
                preview.pendingSession?.close()
            }

            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                ) as RestoreOutcome.Completed

            assertEquals(3, outcome.organizationCounts.trai1909ReportsRestored)
            assertEquals(seededReports.associateBy { it.reportId }, database.trai1909ReportDao().getAll().associateBy { it.reportId })
            val statusMessage = formatRestoreCompletedStatus(outcome.summary, outcome.organizationCounts, application.resources)
            assertTrue("Expected 1909 report count in '$statusMessage'", statusMessage.contains("3 1909 reports"))
        }

    @Test
    fun restoreTrai1909ReportsBatch_enforcesConflictSafetySanitizationAndBlankValidation() =
        runBlocking {
            val logger = PrivacySafeLogger()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val attachmentCrypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("crypto_conflict"), PassThroughMasterKeyWrapper())
            val restoreStore = buildRestoreStore(attachmentCrypto, dispatcherProvider, logger)

            val (existingAck, existingNewerFailed) = seedConflictBaselineRows()
            val restoredCount = restoreStore.restoreTrai1909ReportsBatch(conflictTestIncomingRecords())

            assertEquals(1, restoredCount)
            assertEquals(existingAck, database.trai1909ReportDao().getById("rep-ack"))
            assertEquals(existingNewerFailed, database.trai1909ReportDao().getById("rep-stale"))
            assertNull(database.trai1909ReportDao().getById("rep-blank-sender"))
            val sanitized = database.trai1909ReportDao().getById("rep-sanitized")
            assertNotNull(sanitized)
            assertEquals(Trai1909ReportStatus.QUEUED.name, sanitized!!.status)
            assertTrue(sanitized.normalizedSender.isNotBlank())
        }

    @Test
    fun legacyArchiveWithoutSignatureFieldOrTrai1909Records_restoresCleanly() =
        runBlocking {
            val passphrase = "legacy-fixture-passphrase".toCharArray()
            val logger = PrivacySafeLogger()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val attachmentCrypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("crypto_legacy"), PassThroughMasterKeyWrapper())

            smsProvider.insertRow(55L, "+15553330003", "Legacy chat", 1_730_000_000_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
            val legacyNdjson =
                """
                {"type":"header","schemaVersion":2,"backupId":"legacy-1","createdAtEpochMs":1730000000000,"appVersion":"1.0.0","settings":{}}
                {"type":"thread_customization","record":{"threadKey":"thread:12","chatThemeColor":"OCEAN","updatedAtEpochMillis":1730000001000,"normalizedAddressKey":"+15553330003"}}
                """.trimIndent() + "\n"
            val archiveBytes = encryptRawNdjson(legacyNdjson, passphrase)

            val restoreManager = buildRestoreManager(attachmentCrypto, dispatcherProvider, logger)
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(),
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.organizationCounts.threadCustomizationsRestored)
            assertEquals(0, outcome.organizationCounts.trai1909ReportsRestored)
            assertEquals(
                "OCEAN",
                database.appMetadataDao().getByKey("${BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX}thread:55")?.metadataValue,
            )
            assertNull(database.appMetadataDao().getByKey("${BackupSettingsAllowlist.THREAD_SIGNATURE_KEY_PREFIX}thread:55"))
            assertTrue(database.trai1909ReportDao().getAll().isEmpty())
        }

    private fun createSafStorage(
        rootDir: java.io.File,
        treeUri: String,
        logger: PrivacySafeLogger,
    ): SafBackupStorage =
        SafBackupStorage(
            DirectoryBackedSafTreeGateway(rootDir).apply { grantPersistablePermission(treeUri) },
            logger,
        )

    private suspend fun seedSourceSignatureRows() {
        smsProvider.insertRow(10L, "+15551110001", "Work hello", 1_730_000_000_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
        smsProvider.insertRow(20L, "+15552220002", "Personal hello", 1_730_000_001_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
        database.appMetadataDao().upsertAll(
            listOf(
                AppMetadataEntity(
                    metadataKey = "${SmsSignatureResolver.KEY_THREAD_SIGNATURE_PREFIX}thread:10",
                    metadataValue = "custom:  Sent from Work  ",
                    createdAtEpochMillis = 1_730_000_005_000L,
                    updatedAtEpochMillis = 1_730_000_005_000L,
                ),
                AppMetadataEntity(
                    metadataKey = "${SmsSignatureResolver.KEY_THREAD_SIGNATURE_PREFIX}thread:20",
                    metadataValue = "DISABLED",
                    createdAtEpochMillis = 1_730_000_006_000L,
                    updatedAtEpochMillis = 1_730_000_006_000L,
                ),
            ),
        )
    }

    private suspend fun seedConflictBaselineRows(): Pair<Trai1909ReportEntity, Trai1909ReportEntity> {
        val existingAck =
            Trai1909ReportEntity(
                reportId = "rep-ack",
                senderAddress = "AD-SPAM01",
                normalizedSender = "ADSPAM01",
                complaintExcerpt = "Loan offer",
                dispatchedPayload = "Loan offer, AD-SPAM01, 10/04/26",
                status = Trai1909ReportStatus.ACKNOWLEDGED.name,
                failureReason = null,
                carrierReferenceId = "SRN-998877",
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 5_000L,
                acknowledgedAtEpochMillis = 5_000L,
            )
        val existingNewerFailed =
            Trai1909ReportEntity(
                reportId = "rep-stale",
                senderAddress = "AD-SPAM02",
                normalizedSender = "ADSPAM02",
                complaintExcerpt = "Newer local",
                dispatchedPayload = "Newer local, AD-SPAM02, 10/04/26",
                status = Trai1909ReportStatus.FAILED.name,
                failureReason = "Radio off",
                carrierReferenceId = null,
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 9_000L,
                acknowledgedAtEpochMillis = null,
            )
        database.trai1909ReportDao().upsertAll(listOf(existingAck, existingNewerFailed))
        return existingAck to existingNewerFailed
    }

    private fun conflictTestIncomingRecords(): List<Trai1909ReportBackupRecord> =
        listOf(
            traiRecord("rep-ack", "AD-SPAM01", "ADSPAM01", "QUEUED", 1_000L, 2_000L),
            traiRecord("rep-ack", "AD-SPAM01", "ADSPAM01", "QUEUED", 1_000L, 9_999L),
            traiRecord("rep-stale", "AD-SPAM02", "ADSPAM02", "QUEUED", 1_000L, 3_000L),
            traiRecord("   ", "AD-SPAM03", "ADSPAM03", "QUEUED", 1_000L, 1_000L),
            traiRecord("rep-blank-sender", "  ", "", "QUEUED", 1_000L, 1_000L),
            traiRecord("rep-sanitized", "VM-PROMO9", "", "UNEXPECTED_STATUS", 2_000L, 2_500L),
        )

    @Suppress("LongParameterList")
    private fun traiRecord(
        reportId: String,
        senderAddress: String,
        normalizedSender: String,
        status: String,
        createdAtEpochMillis: Long,
        updatedAtEpochMillis: Long,
    ): Trai1909ReportBackupRecord =
        Trai1909ReportBackupRecord(
            reportId = reportId,
            senderAddress = senderAddress,
            normalizedSender = normalizedSender,
            complaintExcerpt = "Complaint $reportId",
            dispatchedPayload = "Complaint $reportId, $senderAddress, 10/04/26",
            status = status,
            carrierReferenceId = null,
            createdAtEpochMillis = createdAtEpochMillis,
            updatedAtEpochMillis = updatedAtEpochMillis,
        )

    private fun sampleTrai1909Entities(): List<Trai1909ReportEntity> =
        listOf(
            Trai1909ReportEntity(
                reportId = "rep-queued",
                senderAddress = "AD-LOAN01",
                normalizedSender = "ADLOAN01",
                complaintExcerpt = "Instant loan approved",
                dispatchedPayload = "Instant loan approved, AD-LOAN01, 12/04/26",
                status = Trai1909ReportStatus.QUEUED.name,
                failureReason = null,
                carrierReferenceId = null,
                createdAtEpochMillis = 1_730_000_010_000L,
                updatedAtEpochMillis = 1_730_000_010_000L,
                acknowledgedAtEpochMillis = null,
            ),
            Trai1909ReportEntity(
                reportId = "rep-failed",
                senderAddress = "VK-SPAM02",
                normalizedSender = "VKSPAM02",
                complaintExcerpt = "Free voucher",
                dispatchedPayload = "Free voucher, VK-SPAM02, 12/04/26",
                status = Trai1909ReportStatus.FAILED.name,
                failureReason = "No cellular signal",
                carrierReferenceId = null,
                createdAtEpochMillis = 1_730_000_020_000L,
                updatedAtEpochMillis = 1_730_000_025_000L,
                acknowledgedAtEpochMillis = null,
            ),
            Trai1909ReportEntity(
                reportId = "rep-ack",
                senderAddress = "AX-PROMO3",
                normalizedSender = "AXPROMO3",
                complaintExcerpt = "Betting bonus",
                dispatchedPayload = "Betting bonus, AX-PROMO3, 12/04/26",
                status = Trai1909ReportStatus.ACKNOWLEDGED.name,
                failureReason = null,
                carrierReferenceId = "DND-2026-445566",
                createdAtEpochMillis = 1_730_000_030_000L,
                updatedAtEpochMillis = 1_730_000_040_000L,
                acknowledgedAtEpochMillis = 1_730_000_040_000L,
            ),
        )

    private fun encryptRawNdjson(
        rawNdjson: String,
        passphrase: CharArray,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = output

                override fun openInputStream(): InputStream = ByteArrayInputStream(output.toByteArray())
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = UUID.randomUUID(),
            createdAtEpochMillis = 1_730_000_000_000L,
        ) { sink ->
            sink.write(rawNdjson.toByteArray(Charsets.UTF_8))
            sink.flush()
        }
        return output.toByteArray()
    }

    private fun verifyHeaderExcludesThreadSignatureKeys(
        safStorage: SafBackupStorage,
        treeUri: String,
        backupUri: String,
        passphrase: CharArray,
    ) {
        var headerSettings: Map<String, String>? = null
        safStorage.openBackupStream(treeUri, backupUri).use { encrypted ->
            StreamingBackupEngine().readAuthenticatedStream(
                encryptedInputStream = encrypted,
                credential =
                    com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential
                        .Passphrase(passphrase.copyOf()),
            ) { plaintext, _ ->
                BackupArchiveNdjsonCodec.forEachRecord(plaintext) { record ->
                    if (record is NdjsonArchiveRecord.Header) {
                        headerSettings = record.settings
                    }
                }
            }
        }
        assertNotNull(headerSettings)
        assertTrue(headerSettings!!.keys.none { it.startsWith(BackupSettingsAllowlist.THREAD_SIGNATURE_KEY_PREFIX) })
    }

    private fun buildRestoreStore(
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        dispatcherProvider: RoundTripTestDispatcherProvider,
        logger: PrivacySafeLogger,
    ): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = logger,
            scheduleCoordinatorProvider = null,
            dispatcherProvider = dispatcherProvider,
            providerGateway = FakeTelephonyProviderGateway(),
            attachmentCrypto = attachmentCrypto,
            externalPreferencesContributors = emptySet(),
        )

    private fun buildRestoreManager(
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        dispatcherProvider: RoundTripTestDispatcherProvider,
        logger: PrivacySafeLogger,
    ): BackupRestoreManager =
        BackupRestoreManager(
            buildRestoreStore(attachmentCrypto, dispatcherProvider, logger),
            logger,
            dispatcherProvider = dispatcherProvider,
        )

    @Suppress("LongParameterList")
    private fun buildOrchestrator(
        treeUri: String,
        passphrase: CharArray,
        safStorage: SafBackupStorage,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        dispatcherProvider: RoundTripTestDispatcherProvider,
        logger: PrivacySafeLogger,
    ): BackupOrchestrator {
        val payloadProvider =
            DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = Provider { database },
                dispatcherProvider = dispatcherProvider,
                providerGateway = FakeTelephonyProviderGateway(),
                attachmentCrypto = attachmentCrypto,
                externalPreferencesContributors = emptySet(),
            )
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_${UUID.randomUUID()}"),
                wrappingKeyProvider = { wrappingKey },
            )
        val configRepo =
            SharedPrefsBackupConfigRepository(
                context = application,
                credentialStore = credentialStore,
                payloadProvider = payloadProvider,
            )
        configRepo.updatePassphraseChars(passphrase.copyOf())
        configRepo.updateSafFolderConfig(
            SafFolderConfig(treeUri, "Sig1909", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
        )
        return BackupOrchestrator(
            configRepository = configRepo,
            safStorage = safStorage,
            driveSyncClient = DriveSyncClientFactory.create(logger),
            logger = logger,
            dispatcherProvider = dispatcherProvider,
            argon2Config = fastArgon2,
        )
    }
}
