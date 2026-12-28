package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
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
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN277PinnedMessageBackupParityTest {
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
    fun `NDJSON codec round-trips PinnedMessage record`() {
        val out = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(out)
        val record =
            PinnedMessageBackupRecord(
                threadId = 42L,
                normalizedAddressKey = "+919820144120",
                messageId = "sms:101",
                previewText = "Meet at 5pm",
                messageTimestampEpochMillis = 1_766_000_000_000L,
                pinnedAtEpochMillis = 1_766_000_000_500L,
                messageFingerprint = "fp-101",
            )
        writer.writeRecord(
            NdjsonArchiveRecord.Header(
                schemaVersion = 1,
                backupId = "backup-1",
                createdAtEpochMs = 1_766_000_001_000L,
            ),
        )
        writer.writeRecord(NdjsonArchiveRecord.PinnedMessage(record))
        writer.flush()

        val parsed = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(out.toByteArray())) { parsed += it }

        val pinned = parsed.filterIsInstance<NdjsonArchiveRecord.PinnedMessage>().single()
        assertEquals(record, pinned.record)
    }

    @Test
    fun `full PSMSBK01 round-trip exports active pins, excludes vaulted and trashed pins, and relinks IDs`() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_pin_roundtrip")
            val cryptoRoot = tempFolder.newFolder("crypto_pin_roundtrip")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3APinBackups"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "pin-parity-roundtrip-pass!".toCharArray()

            val originalSmsId = seedActiveAndNonActivePins()

            val orchestrator =
                buildOrchestrator(
                    treeUri,
                    passphrase,
                    safStorage,
                    providerGateway,
                    attachmentCrypto,
                    dispatcherProvider,
                    logger,
                )
            assertNotNull(orchestrator.runBackupNow(nowEpochMs = 1_766_000_500_000L).safResult)

            resetDeviceStateForRestore(providerGateway, cryptoRoot)

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val latestBackup = safStorage.listBackups(treeUri).first()
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.organizationCounts.pinnedMessagesRestored)
            val restoredSms = smsProvider.rows.first { it.body == "Flight ticket PNR ABC123" }
            assertNotEquals(originalSmsId, restoredSms.id)

            val restoredPins = database.pinnedMessageDao().getAllPinnedMessages()
            assertEquals(1, restoredPins.size)
            val pin = restoredPins.single()
            assertEquals("sms:${restoredSms.id}", pin.messageId)
            assertTrue(pin.threadId > 0L)
            assertEquals("Flight ticket PNR ABC123", pin.previewText)
        }

    @Test
    fun `restore skips pinned records pointing to missing or vaulted targets and handles legacy archives`() =
        runBlocking {
            val logger = PrivacySafeLogger()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "pin-orphan-skip-pass!".toCharArray()
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)

            val archiveBytes = buildOrphanPinArchive(passphrase.copyOf())
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.summary.messagesInserted)
            assertEquals(0, outcome.organizationCounts.pinnedMessagesRestored)
            assertTrue(database.pinnedMessageDao().getAllPinnedMessages().isEmpty())

            val legacyBytes =
                buildArchive(passphrase.copyOf()) { writer ->
                    writer.writeRecord(
                        NdjsonArchiveRecord.Sms(
                            SmsMessageRecord("+919800007777", 1_766_002_000_000L, "Legacy message", true),
                        ),
                    )
                }
            val legacyOutcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(legacyBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed

            assertEquals(1, legacyOutcome.summary.messagesInserted)
            assertEquals(0, legacyOutcome.organizationCounts.pinnedMessagesRestored)
        }

    @Test
    fun `multi-pin thread round-trips all active pins without overwriting while excluding vaulted and trashed pins`() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_multipin_roundtrip")
            val cryptoRoot = tempFolder.newFolder("crypto_multipin_roundtrip")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AMultiPinBackups"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "multipin-parity-roundtrip-pass!".toCharArray()

            seedMultiPinAndNonActivePins()

            val orchestrator =
                buildOrchestrator(
                    treeUri,
                    passphrase,
                    safStorage,
                    providerGateway,
                    attachmentCrypto,
                    dispatcherProvider,
                    logger,
                )
            assertNotNull(orchestrator.runBackupNow(nowEpochMs = 1_766_000_500_000L).safResult)

            resetDeviceStateForRestore(providerGateway, cryptoRoot)

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val latestBackup = safStorage.listBackups(treeUri).first()
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                ) as RestoreOutcome.Completed

            assertEquals(3, outcome.organizationCounts.pinnedMessagesRestored)
            val restoredPins = database.pinnedMessageDao().getAllPinnedMessages()
            assertEquals(3, restoredPins.size)
            assertEquals(
                listOf("Parking pass QR", "Meeting at 221B Baker St", "Gate code 4829"),
                restoredPins.map { it.previewText },
            )
            assertEquals(1, restoredPins.map { it.threadId }.distinct().size)
        }

    private suspend fun seedMultiPinAndNonActivePins() {
        val address = "+919820144120"
        val threadId = 42L
        smsProvider.insertRow(address, "Gate code 4829", 1_766_000_001_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
        smsProvider.insertRow(address, "Meeting at 221B Baker St", 1_766_000_002_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
        smsProvider.insertRow(address, "Parking pass QR", 1_766_000_003_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
        val rows = smsProvider.rows.toList()
        rows.forEach { row ->
            insertMeta(threadId, address, row.id, MessageStorageState.PROVIDER_BACKED, row.body)
        }
        insertMeta(200L, "+919820144200", 9001L, MessageStorageState.VAULT_OWNED, "Vaulted secret")
        insertMeta(300L, "+919820144300", 9002L, MessageStorageState.TRASH_OWNED, "Trashed item")
        database.pinnedMessageDao().pinMessages(
            listOf(
                PinnedMessageEntity(threadId, "sms:${rows[0].id}", rows[0].body, 1_766_000_001_000L, 1_766_000_010_000L),
                PinnedMessageEntity(threadId, "sms:${rows[1].id}", rows[1].body, 1_766_000_002_000L, 1_766_000_020_000L),
                PinnedMessageEntity(threadId, "sms:${rows[2].id}", rows[2].body, 1_766_000_003_000L, 1_766_000_030_000L),
                PinnedMessageEntity(200L, "sms:9001", "Vaulted secret", 1_766_000_004_000L, 1_766_000_040_000L),
                PinnedMessageEntity(300L, "sms:9002", "Trashed item", 1_766_000_005_000L, 1_766_000_050_000L),
            ),
        )
    }

    private suspend fun seedActiveAndNonActivePins(): Long {
        smsProvider.insertRow("+919820144120", "Flight ticket PNR ABC123", 1_766_000_001_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
        val originalSmsId = smsProvider.rows.single().id
        val originalThreadId = 42L
        insertMeta(originalThreadId, "+919820144120", originalSmsId, MessageStorageState.PROVIDER_BACKED, "Flight ticket PNR ABC123")
        insertMeta(200L, "+919820144200", 9001L, MessageStorageState.VAULT_OWNED, "Secret vaulted text")
        insertMeta(300L, "+919820144300", 9002L, MessageStorageState.TRASH_OWNED, "Trashed text")
        database.pinnedMessageDao().pinMessages(
            listOf(
                PinnedMessageEntity(
                    originalThreadId,
                    "sms:$originalSmsId",
                    "Flight ticket PNR ABC123",
                    1_766_000_001_000L,
                    1_766_000_001_500L,
                ),
                PinnedMessageEntity(200L, "sms:9001", "Secret vaulted text", 1_766_000_002_000L, 1_766_000_002_500L),
                PinnedMessageEntity(300L, "sms:9002", "Trashed text", 1_766_000_003_000L, 1_766_000_003_500L),
            ),
        )
        return originalSmsId
    }

    private suspend fun insertMeta(
        threadId: Long,
        address: String,
        providerId: Long,
        state: MessageStorageState,
        preview: String,
    ) {
        database.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = threadId,
                address = address,
                protocol = MessageProtocol.SMS,
                providerMessageId = providerId,
                storageState = state,
                timestampMillis = 1_766_000_001_000L,
                isRead = true,
                displayTitle = address,
                previewSummary = preview,
                createdAtMillis = 1_766_000_001_000L,
                updatedAtMillis = 1_766_000_001_000L,
            ),
        )
    }

    private fun resetDeviceStateForRestore(
        providerGateway: FakeTelephonyProviderGateway,
        cryptoRoot: File,
    ) {
        smsProvider.clear()
        providerGateway.clear()
        database.clearAllTables()
        cryptoRoot.deleteRecursively()
        cryptoRoot.mkdirs()
        smsProvider.insertRow("+919800000001", "Pre-existing message on destination", 1_765_000_000_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
    }

    private fun buildOrphanPinArchive(passphrase: CharArray): ByteArray =
        buildArchive(passphrase) { writer ->
            writer.writeRecord(
                NdjsonArchiveRecord.Sms(
                    SmsMessageRecord("+919800009999", 1_766_001_000_000L, "Normal message", true),
                ),
            )
            writer.writeRecord(
                NdjsonArchiveRecord.PinnedMessage(
                    PinnedMessageBackupRecord(
                        threadId = 999L,
                        normalizedAddressKey = "+919800008888",
                        messageId = "sms:77777",
                        previewText = "Orphaned secret pin",
                        messageTimestampEpochMillis = 1_766_001_000_000L,
                        pinnedAtEpochMillis = 1_766_001_000_500L,
                        messageFingerprint = "non-existent-fp",
                    ),
                ),
            )
        }

    @Suppress("LongParameterList")
    private fun buildOrchestrator(
        treeUri: String,
        passphrase: CharArray,
        safStorage: SafBackupStorage,
        providerGateway: FakeTelephonyProviderGateway,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        dispatcherProvider: RoundTripTestDispatcherProvider,
        logger: PrivacySafeLogger,
    ): BackupOrchestrator {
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
            SafFolderConfig(treeUri, "PinBackups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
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

    private fun buildArchive(
        passphrase: CharArray,
        writeRecords: (BackupArchiveNdjsonCodec.NdjsonRecordWriter) -> Unit,
    ): ByteArray {
        val archiveFile = File(tempFolder.root, "pin-test-${UUID.randomUUID()}.psmsbak")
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
            createdAtEpochMillis = 1_766_001_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = 1,
                    backupId = UUID.randomUUID().toString(),
                    createdAtEpochMs = 1_766_001_000_000L,
                ),
            )
            writeRecords(writer)
            writer.flush()
        }
        return archiveFile.readBytes()
    }
}
