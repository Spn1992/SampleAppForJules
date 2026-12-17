package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreUnlockCredential

class StandardDriveRestoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    private val testArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun listRemoteArchives_listsVisibleAndHiddenBackupsNewestFirst_andMapsAuthErrors() =
        runTest {
            val client = createDriveClient()

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"files":[{"id":"visible_folder_99","name":"${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}"}]}"""),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"files":[
                        {"id":"arc_2","name":"sms-backup-20261205-020000.psmsbak","createdTime":"2026-12-05T02:00:00Z","size":"15518924"},
                        {"id":"arc_1","name":"sms-backup-20261204-020000.psmsbak","createdTime":"2026-12-04T02:00:00Z","size":"14994636"}
                    ]}""",
                ),
            )
            val visibleOutcome =
                client.listRemoteArchives("ya29.visible", DriveSyncScopeMode.DRIVE_FILE_VISIBLE) as DriveArchiveListOutcome.Success
            assertEquals(2, visibleOutcome.archives.size)
            assertEquals("arc_2", visibleOutcome.archives[0].fileId)
            assertEquals("sms-backup-20261205-020000.psmsbak", visibleOutcome.archives[0].name)
            assertEquals(15_518_924L, visibleOutcome.archives[0].sizeBytes)
            assertEquals(DriveSyncScopeMode.DRIVE_FILE_VISIBLE, visibleOutcome.archives[0].scopeMode)
            assertTrue((visibleOutcome.archives[0].createdTimeEpochMs ?: 0L) > (visibleOutcome.archives[1].createdTimeEpochMs ?: 0L))

            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"files":[{"id":"hidden_arc_1","name":"sms-backup-hidden.psmsbak","createdTime":"2026-12-05T03:00:00Z","size":"4096"}]}""",
                ),
            )
            val hiddenOutcome =
                client.listRemoteArchives("ya29.hidden", DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN) as DriveArchiveListOutcome.Success
            assertEquals("hidden_arc_1", hiddenOutcome.archives.single().fileId)
            assertEquals(DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN, hiddenOutcome.archives.single().scopeMode)

            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401}}"""))
            val authFailure =
                client.listRemoteArchives("expired-token", DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN) as DriveArchiveListOutcome.Failure
            assertEquals(DriveOAuthErrorType.INVALID_GRANT, authFailure.errorType)
        }

    @Test
    fun openRemoteArchiveInputStream_andDriveSidecarBlobSource_restoreEncryptedSmsAndMmsEndToEnd() =
        runTest {
            val passphrase = "drive-restore-passphrase".toCharArray()
            val rawAttachment = "drive-mms-jpeg-payload-bytes".toByteArray()
            val blobSha256 = PartPayloadHasher.sha256Hex(rawAttachment)
            val (archiveBytes, encryptedBlobBytes) = createSmsAndMmsArchive(passphrase, rawAttachment, blobSha256)
            val archiveDownloadCount = AtomicInteger(0)
            val stagingDir = tempFolder.newFolder("drive_restore_immediate")

            installRestoreDispatcher(
                archiveBytes = archiveBytes,
                encryptedBlobBytes = encryptedBlobBytes,
                blobFileName = SidecarBlobCipher.blobFileName(blobSha256),
                archiveDownloadCount = archiveDownloadCount,
            )

            val logger = PrivacySafeLogger()
            val client = createDriveClient(logger)
            val restoreStore = InMemorySmsRestoreStore()
            val restoreManager = BackupRestoreManager(restoreStore, logger)
            val blobSource = DriveSidecarBlobSource(client, "ya29.restore-token", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)

            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = {
                        runBlocking {
                            client.openRemoteArchiveInputStream(
                                "ya29.restore-token",
                                DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                                "remote_archive_1",
                            )
                        }
                    },
                    credential = CoreUnlockCredential.Passphrase(passphrase),
                    blobSource = blobSource,
                    stagingDirectory = stagingDir,
                    storageKind = BackupStorageKind.GOOGLE_DRIVE_APPDATA,
                ) as RestoreOutcome.Completed

            assertEquals(1, archiveDownloadCount.get())
            assertTrue(listCiphertextCacheFiles(stagingDir).isEmpty())
            assertEquals(1, outcome.summary.messagesInserted)
            assertEquals(1, outcome.summary.mmsMessagesInserted)
            assertEquals(1, outcome.summary.attachmentsRestored)
            assertEquals(0, outcome.summary.missingAttachments)
            assertEquals("Restored from Google Drive", restoreStore.currentMessages().single().body)
            assertArrayEquals(rawAttachment, restoreStore.restoredAttachmentBytes(blobSha256))
        }

    @Test
    fun driveRestore_conflictResume_downloadsArchiveOnceAndCleansCiphertextCache() =
        runTest {
            val passphrase = "drive-conflict-passphrase".toCharArray()
            val rawAttachment = "drive-mms-conflict-bytes".toByteArray()
            val blobSha256 = PartPayloadHasher.sha256Hex(rawAttachment)
            val (archiveBytes, encryptedBlobBytes) = createSmsAndMmsArchive(passphrase, rawAttachment, blobSha256)
            val archiveDownloadCount = AtomicInteger(0)
            installRestoreDispatcher(archiveBytes, encryptedBlobBytes, SidecarBlobCipher.blobFileName(blobSha256), archiveDownloadCount)

            val logger = PrivacySafeLogger()
            val client = createDriveClient(logger)
            val restoreStore =
                InMemorySmsRestoreStore(
                    initialMessages = listOf(SmsMessageRecord("+15550001111", 1_764_920_000_000L, "Existing device message")),
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger)
            val blobSource = DriveSidecarBlobSource(client, "ya29.restore-token", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            val stagingDir = tempFolder.newFolder("drive_restore_resume")

            val pending =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = {
                        runBlocking {
                            client.openRemoteArchiveInputStream(
                                "ya29.restore-token",
                                DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                                "remote_archive_1",
                            )
                        }
                    },
                    credential = CoreUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                    blobSource = blobSource,
                    stagingDirectory = stagingDir,
                    storageKind = BackupStorageKind.GOOGLE_DRIVE_APPDATA,
                ) as RestoreOutcome.ConfirmationRequired
            val session = pending.pendingSession
            assertNotNull(session)
            assertEquals(1, archiveDownloadCount.get())
            assertEquals(1, listCiphertextCacheFiles(stagingDir).size)

            val resumed =
                restoreManager.resumePendingRestore(
                    session = session!!,
                    conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
                ) as RestoreOutcome.Completed
            assertEquals(1, archiveDownloadCount.get())
            assertTrue(listCiphertextCacheFiles(stagingDir).isEmpty())
            assertEquals(1, resumed.summary.mmsMessagesInserted)
        }

    @Test
    fun driveRestore_conflictCancellation_downloadsArchiveOnceAndCleansCiphertextCache() =
        runTest {
            val passphrase = "drive-cancel-passphrase".toCharArray()
            val rawAttachment = "drive-mms-cancel-bytes".toByteArray()
            val blobSha256 = PartPayloadHasher.sha256Hex(rawAttachment)
            val (archiveBytes, encryptedBlobBytes) = createSmsAndMmsArchive(passphrase, rawAttachment, blobSha256)
            val archiveDownloadCount = AtomicInteger(0)
            installRestoreDispatcher(archiveBytes, encryptedBlobBytes, SidecarBlobCipher.blobFileName(blobSha256), archiveDownloadCount)

            val logger = PrivacySafeLogger()
            val client = createDriveClient(logger)
            val restoreStore =
                InMemorySmsRestoreStore(
                    initialMessages = listOf(SmsMessageRecord("+15550001111", 1_764_920_000_000L, "Existing device message")),
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger)
            val blobSource = DriveSidecarBlobSource(client, "ya29.restore-token", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            val stagingDir = tempFolder.newFolder("drive_restore_cancel")

            val pending =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = {
                        runBlocking {
                            client.openRemoteArchiveInputStream(
                                "ya29.restore-token",
                                DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                                "remote_archive_1",
                            )
                        }
                    },
                    credential = CoreUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                    blobSource = blobSource,
                    stagingDirectory = stagingDir,
                    storageKind = BackupStorageKind.GOOGLE_DRIVE_APPDATA,
                ) as RestoreOutcome.ConfirmationRequired
            assertEquals(1, archiveDownloadCount.get())
            assertEquals(1, listCiphertextCacheFiles(stagingDir).size)
            pending.pendingSession!!.close()
            assertTrue(listCiphertextCacheFiles(stagingDir).isEmpty())
        }

    private fun createDriveClient(logger: PrivacySafeLogger = PrivacySafeLogger()): OkHttpGoogleDriveSyncClient =
        OkHttpGoogleDriveSyncClient(
            logger = logger,
            baseApiUrl = server.url("").toString().trimEnd('/'),
            httpClient = OkHttpClient(),
        )

    private fun createSmsAndMmsArchive(
        passphrase: CharArray,
        rawAttachment: ByteArray,
        blobSha256: String,
    ): Pair<ByteArray, ByteArray> {
        val backupId = UUID.randomUUID()
        val encryptedBlobOut = ByteArrayOutputStream()
        val blobMeta =
            SidecarBlobCipher.encryptBlob(
                plaintextInput = ByteArrayInputStream(rawAttachment),
                ciphertextOutput = encryptedBlobOut,
                expectedSha256Hex = blobSha256,
                backupId = backupId,
            )
        val encryptedBlobBytes = encryptedBlobOut.toByteArray()

        val archiveOut = ByteArrayOutputStream()
        val store =
            SafDocumentBackupStore(
                outputOpener = {
                    archiveOut.reset()
                    archiveOut
                },
                inputOpener = { ByteArrayInputStream(archiveOut.toByteArray()) },
            )
        StreamingBackupEngine(allowCloudBackup = true).createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = testArgon2Config,
            backupId = backupId,
            createdAtEpochMillis = 1_764_928_800_000L,
        ) { plaintextOut ->
            writeSampleSmsAndMmsRecords(
                plaintextOut = plaintextOut,
                backupId = backupId,
                blobSha256 = blobSha256,
                rawSize = rawAttachment.size.toLong(),
                encryptedSize = encryptedBlobBytes.size.toLong(),
                keyBase64 = blobMeta.keyBase64,
            )
        }
        return archiveOut.toByteArray() to encryptedBlobBytes
    }

    @Suppress("LongParameterList")
    private fun writeSampleSmsAndMmsRecords(
        plaintextOut: java.io.OutputStream,
        backupId: UUID,
        blobSha256: String,
        rawSize: Long,
        encryptedSize: Long,
        keyBase64: String,
    ) {
        val writer = BackupArchiveNdjsonCodec.openWriter(plaintextOut)
        writer.writeRecord(NdjsonArchiveRecord.Header(backupId = backupId.toString(), createdAtEpochMs = 1_764_928_800_000L))
        writer.writeRecord(NdjsonArchiveRecord.Sms(SmsMessageRecord("+15550001111", 1_764_920_000_000L, "Restored from Google Drive")))
        writer.writeRecord(
            NdjsonArchiveRecord.Mms(
                MmsMessageRecord(
                    timestampEpochMs = 1_764_920_500_000L,
                    messageBox = 1,
                    messageId = "mms-drive-1",
                    subject = "Photo",
                    addresses = listOf(MmsAddressRecord(address = "+15550001111", type = 137)),
                    parts = listOf(MmsPartRecord(0, "image/jpeg", "photo.jpg", blobSha256 = blobSha256, byteSize = rawSize)),
                ),
            ),
        )
        writer.writeRecord(
            NdjsonArchiveRecord.BlobRef(
                SidecarBlobReference(
                    sha256Hex = blobSha256,
                    contentType = "image/jpeg",
                    plaintextSizeBytes = rawSize,
                    encryptedSizeBytes = encryptedSize,
                    keyBase64 = keyBase64,
                    originBackupId = backupId.toString(),
                ),
            ),
        )
        writer.flush()
    }

    private fun installRestoreDispatcher(
        archiveBytes: ByteArray,
        encryptedBlobBytes: ByteArray,
        blobFileName: String,
        archiveDownloadCount: AtomicInteger = AtomicInteger(0),
    ) {
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        path.contains("/drive/v3/files/remote_archive_1") && path.contains("alt=media") -> {
                            archiveDownloadCount.incrementAndGet()
                            MockResponse().setResponseCode(200).setBody(Buffer().write(archiveBytes))
                        }
                        path.contains("/drive/v3/files/blob_file_1") && path.contains("alt=media") ->
                            MockResponse().setResponseCode(200).setBody(Buffer().write(encryptedBlobBytes))
                        path.contains(blobFileName) || path.contains("blobs_folder_1") ->
                            MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"blob_file_1","name":"$blobFileName"}]}""")
                        path.contains("visible_folder_1") ->
                            MockResponse()
                                .setResponseCode(200)
                                .setBody("""{"files":[{"id":"blobs_folder_1","name":"${DriveSyncClient.BLOBS_SUBFOLDER_NAME}"}]}""")
                        path.contains("/drive/v3/files") -> {
                            val folderName = DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME
                            MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"visible_folder_1","name":"$folderName"}]}""")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
    }
}

private fun listCiphertextCacheFiles(stagingDir: File): List<File> =
    stagingDir
        .listFiles { _, name ->
            name.startsWith(StreamingBackupEngine.CIPHERTEXT_CACHE_PREFIX) &&
                name.endsWith(StreamingBackupEngine.TMP_SUFFIX)
        }?.toList()
        .orEmpty()
