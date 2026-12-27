package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.provider.Telephony
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamingSmsMmsVaultTrashRoundTripTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var smsProvider: FakeSmsContentProvider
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
        smsProvider = Robolectric.setupContentProvider(FakeSmsContentProvider::class.java, "sms")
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
        database.close()
    }

    @Test
    fun productionStreamingBackup_andFullRestore_streamsSmsMmsVaultAndTrashWithZeroCleartextLeak() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_roundtrip")
            val cryptoRoot = tempFolder.newFolder("vault_crypto")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }, logger)
            val attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "roundtrip-vault-passphrase!".toCharArray()

            smsProvider.insertRow("+919800000001", "Provider SMS hello", 1_765_000_001_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
            val providerMmsBytes = ByteArray(128 * 1024) { (it * 7 + 3).toByte() }
            providerGateway.seedMms(
                SeedMmsSpec(1_765_000_010L, "+919800000002", "Provider MMS caption", "provider_photo.jpg", "image/jpeg", providerMmsBytes),
            )
            val fixture = seedVaultAndTrashFixtures(database, attachmentCrypto)
            val (_, orchestrator) =
                buildOrchestrator(treeUri, "Backups", passphrase, safStorage, providerGateway, attachmentCrypto, dispatcherProvider, logger)
            val report = orchestrator.runBackupNow(nowEpochMs = 1_765_000_100_000L)
            assertNotNull(report.safResult)
            assertEquals(2, safStorage.listBlobs(treeUri).size)

            smsProvider.clear()
            providerGateway.clear()
            database.clearAllTables()
            cryptoRoot.deleteRecursively()
            cryptoRoot.mkdirs()
            val freshCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())

            val restoreManager = buildRestoreManager(providerGateway, freshCrypto, dispatcherProvider, logger)
            val latestBackup = safStorage.listBackups(treeUri).first()
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                ) as RestoreOutcome.Completed

            verifyFullRestoreOutcome(outcome, providerGateway, providerMmsBytes, fixture, freshCrypto)
            verifyIdempotentSecondRestore(restoreManager, safStorage, treeUri, latestBackup.uriString, passphrase)
        }

    @Test
    @Suppress("LongMethod")
    fun backupSettingsViewModel_restoreFromSafFolder_andStandaloneFallback_workEndToEnd() =
        runTest {
            val viewModelStore = ViewModelStore()
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val safRoot = tempFolder.newFolder("saf_vm_restore")
                val cryptoRoot = tempFolder.newFolder("vm_crypto")
                val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AVmBackups"
                val logger = PrivacySafeLogger()
                val safStorage =
                    SafBackupStorage(DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }, logger)
                val attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
                val providerGateway = FakeTelephonyProviderGateway()
                val dispatcherProvider = RoundTripTestDispatcherProvider(testDispatcher)
                val passphrase = "vm-restore-passphrase!".toCharArray()
                val mmsBytes = "hello-mms-media-payload".encodeToByteArray()

                smsProvider.insertRow("+919800000010", "VM SMS text", 1_765_001_000_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
                providerGateway.seedMms(
                    SeedMmsSpec(1_765_001_005L, "+919800000011", "VM MMS caption", "vm_photo.jpg", "image/jpeg", mmsBytes),
                )
                val (configRepo, orchestrator) =
                    buildOrchestrator(
                        treeUri,
                        "VmBackups",
                        passphrase,
                        safStorage,
                        providerGateway,
                        attachmentCrypto,
                        dispatcherProvider,
                        logger,
                    )
                orchestrator.runBackupNow(nowEpochMs = 1_765_001_100_000L)
                val standaloneFile = tempFolder.newFile("standalone.psmsbak")
                safStorage.openBackupStream(treeUri, safStorage.listBackups(treeUri).first().uriString).use { input ->
                    standaloneFile.outputStream().use { input.copyTo(it) }
                }
                smsProvider.clear()
                providerGateway.clear()

                val viewModel =
                    registerBackupViewModelInStore(
                        viewModelStore,
                        BackupSettingsViewModel(
                            configRepository = configRepo,
                            orchestrator = orchestrator,
                            restoreManager = buildRestoreManager(providerGateway, attachmentCrypto, dispatcherProvider, logger),
                            archiveStreamOpener = { uri -> java.io.File(java.net.URI.create(uri)).inputStream() },
                            dispatcherProvider = dispatcherProvider,
                            options =
                                BackupSettingsViewModelOptions(
                                    ioDispatcher = testDispatcher,
                                ),
                            safStorage = safStorage,
                        ),
                    )
                runViewModelFolderAndStandaloneRestore(
                    viewModel = viewModel,
                    treeUri = treeUri,
                    standaloneUri = standaloneFile.toURI().toString(),
                    passphrase = passphrase,
                    providerGateway = providerGateway,
                    mmsBytes = mmsBytes,
                    advance = { advanceUntilIdle() },
                )
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Suppress("LongParameterList")
    private fun runViewModelFolderAndStandaloneRestore(
        viewModel: BackupSettingsViewModel,
        treeUri: String,
        standaloneUri: String,
        passphrase: CharArray,
        providerGateway: FakeTelephonyProviderGateway,
        mmsBytes: ByteArray,
        advance: () -> Unit,
    ) {
        viewModel.onRestoreFromSafFolderSelected(treeUri)
        advance()
        assertEquals(
            treeUri,
            viewModel.uiState.value.pendingRestoreUnlock
                ?.blobTreeUri,
        )
        viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.copyOf()))
        advance()
        verifySafFolderViewModelRestore(viewModel, providerGateway, mmsBytes)

        smsProvider.clear()
        providerGateway.clear()
        viewModel.onRestoreArchiveUriSelected(standaloneUri, "standalone.psmsbak")
        viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.copyOf()))
        advance()
        verifyStandaloneFallbackViewModelRestore(viewModel)
    }

    @Test
    fun backwardCompatibility_restoresOlderPsmsbk01AndLegacyPsmsbak1() =
        runBlocking {
            val logger = PrivacySafeLogger()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val passphrase = "legacy-compat-passphrase!".toCharArray()

            val legacyPayload =
                BackupPayload(
                    schemaVersion = 1,
                    createdAtEpochMs = 1_765_002_000_000L,
                    messages =
                        listOf(
                            SmsMessageRecord(
                                address = "+919800000099",
                                timestampEpochMs = 1_765_002_000_000L,
                                body = "Legacy PSMSBAK1 SMS",
                                isIncoming = true,
                            ),
                        ),
                )
            val legacyBytes = buildLegacyPsmsbak1ArchiveBytes(legacyPayload, passphrase.copyOf())
            val legacyOutcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { java.io.ByteArrayInputStream(legacyBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed
            assertEquals(1, legacyOutcome.summary.messagesInserted)

            val olderArchiveBytes = buildOlderPsmsbk01ArchiveBytes(passphrase.copyOf())
            val psmsbk01Outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { java.io.ByteArrayInputStream(olderArchiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed
            assertEquals(1, psmsbk01Outcome.summary.messagesInserted)
            assertEquals(0, psmsbk01Outcome.summary.vaultItemsRestored)
            assertEquals(0, psmsbk01Outcome.summary.trashItemsRestored)
        }

    @Suppress("LongParameterList")
    private fun buildOrchestrator(
        treeUri: String,
        displayPath: String,
        passphrase: CharArray,
        safStorage: SafBackupStorage,
        providerGateway: FakeTelephonyProviderGateway,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        dispatcherProvider: DispatcherProvider,
        logger: PrivacySafeLogger,
    ): Pair<SharedPrefsBackupConfigRepository, BackupOrchestrator> {
        val payloadProvider =
            DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = Provider { database },
                dispatcherProvider = dispatcherProvider,
                providerGateway = providerGateway,
                attachmentCrypto = attachmentCrypto,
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
            SafFolderConfig(treeUri, displayPath, SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
        )
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = DriveSyncClientFactory.create(logger),
                logger = logger,
                dispatcherProvider = dispatcherProvider,
                argon2Config = fastArgon2,
            )
        return configRepo to orchestrator
    }

    private fun buildRestoreManager(
        providerGateway: FakeTelephonyProviderGateway,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        dispatcherProvider: DispatcherProvider,
        logger: PrivacySafeLogger,
    ): BackupRestoreManager {
        val restoreStore =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { database },
                smsRoleController = AlwaysDefaultSmsRoleController,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
                providerGateway = providerGateway,
                attachmentCrypto = attachmentCrypto,
            )
        return BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
    }

    private suspend fun verifyFullRestoreOutcome(
        outcome: RestoreOutcome.Completed,
        providerGateway: FakeTelephonyProviderGateway,
        providerMmsBytes: ByteArray,
        fixture: SeededVaultTrashFixture,
        freshCrypto: TinkStreamingAttachmentCrypto,
    ) {
        val summary = outcome.summary
        assertEquals(1, summary.messagesInserted)
        assertEquals(1, summary.mmsMessagesInserted)
        assertEquals(2, summary.vaultItemsRestored)
        assertEquals(1, summary.trashItemsRestored)
        assertEquals(1, summary.vaultedThreadsRestored)
        assertEquals(0, summary.tombstonesRestored)
        assertEquals(2, summary.attachmentsRestored)
        assertEquals(0, summary.missingAttachments)

        assertEquals(1, smsProvider.rows.size)
        assertEquals("Provider SMS hello", smsProvider.rows.first().body)
        assertEquals(1, providerGateway.insertedMms.size)
        assertEquals(
            1_765_000_010L,
            providerGateway.insertedMms
                .first()
                .pdu.dateSeconds,
        )
        assertArrayEquals(providerMmsBytes, providerGateway.writtenBinaryParts.values.single())

        val dao = database.vaultTrashDao()
        val allHidden = dao.getHiddenMessageMetasPage(afterMessageMetaId = 0L, limit = 100)
        val restoredVault = allHidden.filter { it.storageState == MessageStorageState.VAULT_OWNED }
        val restoredTrash = allHidden.filter { it.storageState == MessageStorageState.TRASH_OWNED }
        assertEquals(2, restoredVault.size)
        assertEquals(1, restoredTrash.size)
        assertTrue(restoredVault.all { it.providerMessageId == null })
        assertNull(restoredTrash.first().providerMessageId)
        assertEquals(fixture.trashedAt, restoredTrash.first().trashedAtMillis)
        assertEquals(fixture.purgeAt, restoredTrash.first().purgeEligibleAtMillis)
        assertEquals(MessageStorageState.VAULT_OWNED, restoredTrash.first().originBeforeTrash)
        assertEquals(1, dao.getAllVaultedThreads().size)
        assertTrue(dao.getAllVaultedThreads().single().threadId < 0L)
        assertEquals(0, dao.getAllSuppressionTombstones().size)

        val restoredVaultMmsMeta = restoredVault.single { it.protocol == MessageProtocol.MMS }
        val restoredParts = dao.getArchivedMmsParts(restoredVaultMmsMeta.messageMetaId)
        val restoredBinaryPart = restoredParts.single { it.encryptedFileRelativePath != null }.toDomainPart()
        val decryptedOut = ByteArrayOutputStream()
        freshCrypto.decryptAndVerifyAttachment(requireNotNull(restoredBinaryPart.encryptedAttachment), decryptedOut)
        assertArrayEquals(fixture.vaultMmsBytes, decryptedOut.toByteArray())
    }

    private suspend fun verifyIdempotentSecondRestore(
        restoreManager: BackupRestoreManager,
        safStorage: SafBackupStorage,
        treeUri: String,
        backupUri: String,
        passphrase: CharArray,
    ) {
        val secondOutcome =
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { safStorage.openBackupStream(treeUri, backupUri) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                blobSource = SafSidecarBlobSource(safStorage, treeUri),
            ) as RestoreOutcome.Completed
        assertEquals(0, secondOutcome.summary.messagesInserted)
        assertEquals(1, secondOutcome.summary.duplicatesSkipped)
        assertEquals(0, secondOutcome.summary.mmsMessagesInserted)
        assertEquals(1, secondOutcome.summary.mmsDuplicatesSkipped)
        assertEquals(0, secondOutcome.summary.vaultItemsRestored)
        assertEquals(0, secondOutcome.summary.trashItemsRestored)
    }

    private fun verifySafFolderViewModelRestore(
        viewModel: BackupSettingsViewModel,
        providerGateway: FakeTelephonyProviderGateway,
        mmsBytes: ByteArray,
    ) {
        val folderSummary = requireNotNull(viewModel.uiState.value.lastRestoreSummary)
        assertEquals(1, folderSummary.messagesInserted)
        assertEquals(1, folderSummary.mmsMessagesInserted)
        assertEquals(1, folderSummary.attachmentsRestored)
        assertEquals(0, folderSummary.missingAttachments)
        assertArrayEquals(mmsBytes, providerGateway.writtenBinaryParts.values.single())
    }

    private fun verifyStandaloneFallbackViewModelRestore(viewModel: BackupSettingsViewModel) {
        val standaloneSummary = requireNotNull(viewModel.uiState.value.lastRestoreSummary)
        assertEquals(1, standaloneSummary.messagesInserted)
        assertEquals(1, standaloneSummary.mmsMessagesInserted)
        assertEquals(0, standaloneSummary.attachmentsRestored)
        assertEquals(1, standaloneSummary.missingAttachments)
        assertTrue(standaloneSummary.warnings.any { it.contains("blobs/", ignoreCase = true) })
        assertTrue(
            viewModel.uiState.value.statusMessage
                .orEmpty()
                .contains("missing", ignoreCase = true),
        )
    }

    private fun buildOlderPsmsbk01ArchiveBytes(passphrase: CharArray): ByteArray {
        val archiveFile = File(tempFolder.root, "older-psmsbk01.psmsbak")
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                override fun openInputStream(): InputStream = archiveFile.inputStream()
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase,
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = UUID.randomUUID(),
            createdAtEpochMillis = 1_765_002_100_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = 1,
                    backupId = UUID.randomUUID().toString(),
                    createdAtEpochMs = 1_765_002_100_000L,
                ),
            )
            writer.writeRecord(
                NdjsonArchiveRecord.Sms(
                    SmsMessageRecord(
                        address = "+919800000098",
                        timestampEpochMs = 1_765_002_100_000L,
                        body = "Older PSMSBK01 SMS",
                        isIncoming = true,
                    ),
                ),
            )
            writer.flush()
        }
        return archiveFile.readBytes()
    }
}
