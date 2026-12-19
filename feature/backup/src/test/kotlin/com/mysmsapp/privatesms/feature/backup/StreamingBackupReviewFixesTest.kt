package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.CloseableSequence
import com.mysmsapp.privatesms.core.telephony.ProviderMmsPartDescriptor
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.restore.providerMmsRecordToFingerprint
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.matchesSafArchiveUri
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamingBackupReviewFixesTest {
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
    fun providerMmsRecordToFingerprint_coalescesContentLocation_forDedup() {
        val payload = "mms-content-location-bytes".encodeToByteArray()
        val sha256 =
            MessageDigest
                .getInstance("SHA-256")
                .digest(payload)
                .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val gateway =
            object : FakeTelephonyProviderGateway() {
                override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(payload)
            }
        val providerRecord = buildContentLocationProviderRecord()
        val archiveModel =
            MmsMessageRecord(
                timestampEpochMs = 1_765_000_500_000L,
                messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                messageId = "msg-cl-42",
                subject = "ContentLocation Subject",
                addresses = listOf(MmsAddressRecord(type = MmsAddressEntry.PDU_HEADER_FROM, address = "+919800000077")),
                parts =
                    listOf(
                        MmsPartRecord(
                            contentType = "image/jpeg",
                            fileName = "IMG_20261216.jpg",
                            byteSize = payload.size.toLong(),
                            blobSha256 = sha256,
                        ),
                    ),
                simSlot = 1,
                providerMessageId = 42L,
            )

        assertEquals(
            MessageDeduplicator.mmsFingerprint(archiveModel),
            providerMmsRecordToFingerprint(providerRecord, gateway),
        )
    }

    private fun buildContentLocationProviderRecord(): ProviderMmsRecord =
        ProviderMmsRecord(
            pdu =
                MmsPduHeader(
                    originalPduId = 42L,
                    originalThreadId = 7L,
                    msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    dateSeconds = 1_765_000_500L,
                    dateSentSeconds = 1_765_000_500L,
                    read = true,
                    seen = true,
                    messageIdHeader = "msg-cl-42",
                    subject = "ContentLocation Subject",
                ),
            addresses = listOf(MmsAddressEntry(seqOrder = 0, address = "+919800000077", addrType = MmsAddressEntry.PDU_HEADER_FROM)),
            parts =
                listOf(
                    ProviderMmsPartDescriptor(
                        partId = 99L,
                        seqOrder = 0,
                        seq = 0,
                        contentType = "image/jpeg",
                        fileName = null,
                        name = null,
                        contentLocation = "IMG_20261216.jpg",
                        dataPath = "/fake/part_99",
                    ),
                ),
        )

    @Test
    fun matchesSafArchiveUri_matchesPlainDocumentUriAgainstTreeDocumentUri() {
        val treeScopedUri =
            "content://com.android.externalstorage.documents/tree/primary%3ABackups/document/primary%3ABackups%2Fbackup_01.psmsbak"
        val plainOpenDocumentUri =
            "content://com.android.externalstorage.documents/document/primary%3ABackups%2Fbackup_01.psmsbak"
        val differentDocUri =
            "content://com.android.externalstorage.documents/document/primary%3ABackups%2Fbackup_02.psmsbak"
        val differentAuthorityUri =
            "content://com.example.other.documents/document/primary%3ABackups%2Fbackup_01.psmsbak"

        assertTrue(matchesSafArchiveUri(treeScopedUri, treeScopedUri))
        assertTrue(matchesSafArchiveUri(treeScopedUri, plainOpenDocumentUri))
        assertFalse(matchesSafArchiveUri(treeScopedUri, differentDocUri))
        assertFalse(matchesSafArchiveUri(treeScopedUri, differentAuthorityUri))
    }

    @Test
    fun standaloneThenFolderRestore_backfillsMissingVaultMmsTinkAttachments() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_backfill")
            val cryptoRoot = tempFolder.newFolder("crypto_backfill")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackfillBackups"
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }, logger)
            val attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "backfill-vault-passphrase!".toCharArray()

            val fixture = seedVaultAndTrashFixtures(database, attachmentCrypto)
            val orchestrator =
                buildTestOrchestrator(treeUri, passphrase, safStorage, providerGateway, attachmentCrypto, dispatcherProvider, logger)
            orchestrator.runBackupNow(nowEpochMs = 1_765_003_000_000L)
            val latestBackup = safStorage.listBackups(treeUri).first()

            database.clearAllTables()
            cryptoRoot.deleteRecursively()
            cryptoRoot.mkdirs()
            val freshCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
            val restoreManager = buildTestRestoreManager(providerGateway, freshCrypto, dispatcherProvider, logger)

            val standaloneOutcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = null,
                ) as RestoreOutcome.Completed
            assertEquals(1, standaloneOutcome.summary.missingAttachments)
            assertEquals(0, standaloneOutcome.summary.attachmentsRestored)

            val vaultMmsMetaId = findSingleVaultMmsMetaId()
            val binaryPartBefore = database.vaultTrashDao().getArchivedMmsParts(vaultMmsMetaId).single { it.contentType == "image/jpeg" }
            assertNull(binaryPartBefore.encryptedFileRelativePath)
            assertNotNull(binaryPartBefore.plaintextSha256)

            val folderOutcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                ) as RestoreOutcome.Completed
            assertEquals(0, folderOutcome.summary.vaultItemsRestored)
            assertEquals(1, folderOutcome.summary.attachmentsRestored)
            assertEquals(0, folderOutcome.summary.missingAttachments)

            val binaryPartAfter = database.vaultTrashDao().getArchivedMmsParts(vaultMmsMetaId).single { it.contentType == "image/jpeg" }
            val restoredMetadata = requireNotNull(binaryPartAfter.toDomainPart().encryptedAttachment)
            val decryptedBytes = freshCrypto.openDecryptingInputStream(restoredMetadata).use { it.readBytes() }
            assertArrayEquals(fixture.vaultMmsBytes, decryptedBytes)
        }

    private suspend fun findSingleVaultMmsMetaId(): Long =
        database
            .vaultTrashDao()
            .getHiddenMessageMetasPage(afterMessageMetaId = 0L, limit = 100)
            .single { it.storageState == MessageStorageState.VAULT_OWNED && it.protocol == MessageProtocol.MMS }
            .messageMetaId

    private fun buildTestRestoreManager(
        providerGateway: FakeTelephonyProviderGateway,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        dispatcherProvider: RoundTripTestDispatcherProvider,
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

    @Test
    fun streamingDeviceBackupDataSource_batchesAuditQueries_andClosesTrackedStreamsOnEarlyStop() =
        runBlocking {
            smsProvider.insertRow("+919800000011", "SMS 1", 1_765_004_001_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
            smsProvider.insertRow("+919800000012", "SMS 2", 1_765_004_002_000L, Telephony.Sms.MESSAGE_TYPE_INBOX)
            val firstSmsId =
                smsProvider.rows
                    .first()
                    .id
                    .toString()
            database.classificationAuditDao().upsertAll(
                listOf(
                    ClassificationAuditEntity(
                        messageId = firstSmsId,
                        category = "Finance",
                        customFolderName = null,
                        labelsCsv = "Bank,Alert",
                        transactionScore = 0.9,
                        promotionScore = 0.1,
                        confidence = 0.95,
                        traiSuffix = "-T",
                        traiPriorWeight = 0.5,
                        winningRuleId = "RULE_1",
                        rulePackVersion = "1",
                        normalizedTemplateHash = "hash1",
                        phishingFlagged = false,
                        passbookEligible = true,
                        visibleInAllMessages = true,
                        evaluatedAtEpochMs = 1_765_004_001_000L,
                    ),
                ),
            )
            val mmsStreamClosed = AtomicBoolean(false)
            val trackingGateway =
                object : FakeTelephonyProviderGateway() {
                    override fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> =
                        object : CloseableSequence<ProviderMmsRecord> {
                            override fun asSequence(): Sequence<ProviderMmsRecord> = listAllMmsRecords().asSequence()

                            override fun close() {
                                mmsStreamClosed.set(true)
                            }
                        }
                }
            trackingGateway.seedMms(
                SeedMmsSpec(1_765_004_010L, "+919800000013", "MMS 1", "p1.jpg", "image/jpeg", byteArrayOf(1, 2, 3)),
            )
            trackingGateway.seedMms(
                SeedMmsSpec(1_765_004_020L, "+919800000014", "MMS 2", "p2.jpg", "image/jpeg", byteArrayOf(4, 5, 6)),
            )

            StreamingDeviceBackupDataSource(
                context = application,
                database = database,
                providerGateway = trackingGateway,
                attachmentCrypto = null,
                createdAtEpochMs = 1_765_004_100_000L,
            ).use { dataSource ->
                val firstSms = dataSource.smsMessages().first()
                assertEquals("Finance", firstSms.category)
                assertEquals(listOf("Bank", "Alert"), firstSms.labels)
                val firstMms = dataSource.mmsMessages().first()
                assertEquals("p1.jpg", firstMms.parts.last().fileName)
                assertFalse(mmsStreamClosed.get())
            }
            assertTrue(mmsStreamClosed.get())
        }

    @Suppress("LongParameterList")
    private fun buildTestOrchestrator(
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
            SafFolderConfig(treeUri, "BackfillBackups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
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
