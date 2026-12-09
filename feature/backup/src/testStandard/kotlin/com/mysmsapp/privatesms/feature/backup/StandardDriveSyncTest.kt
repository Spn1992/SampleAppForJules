package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.archive.BackupContentSource
import com.mysmsapp.privatesms.feature.backup.archive.StreamingBackupArchiveWriter
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.Sink
import okio.Timeout
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicLong

private typealias MockWebServer = okhttp3.mockwebserver.MockWebServer
private typealias MockResponse = okhttp3.mockwebserver.MockResponse
private typealias OkHttpInterceptor = okhttp3.Interceptor
private typealias OkHttpProtocol = okhttp3.Protocol

class StandardDriveSyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    private val fastArgon2 = Argon2idConfig(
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
    fun visibleDriveFileSync_createsVisibleFolder_uploadsEncryptedPsmsbk01Stream_andAllowsBrowserDownloadDecryption() = runTest {
        val passphrase = "browser-download-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val archiveFile = File(tempFolder.root, "sms-backup-20261205.psmsbak")
        val archiveStore = LocalFileBackupStore(archiveFile)
        val engine = StreamingBackupEngine(allowCloudBackup = true)

        val payload = BackupPayload(
            createdAtEpochMs = 1_764_928_800_000L,
            messages = listOf(
                SmsMessageRecord(
                    address = "JD-IRCTC-T",
                    timestampEpochMs = 1_764_920_000_000L,
                    body = "PNR 8241937461 confirmed",
                    category = "Transactions",
                ),
            ),
        )
        engine.createAndVerifyBackup(
            destinationStore = archiveStore,
            passphrase = passphrase.copyOf(),
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2,
            createdAtEpochMillis = payload.createdAtEpochMs,
        ) { out ->
            StreamingBackupArchiveWriter.writeTo(out, BackupContentSource.fromPayload(payload))
        }

        // 1. Folder lookup returns empty -> triggers creation of visible "PrivateSMS Backups" folder
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
        // 2. Folder creation response
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"id": "visible_folder_123", "name": "${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}"}"""),
        )
        // 3. Multipart file upload response
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"id": "uploaded_psmsbak_1", "name": "sms-backup-20261205.psmsbak"}"""),
        )
        // 4. Rotation listing response (3 files, keepLastN = 2 -> deletes oldest 1)
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "files": [
                    {"id": "uploaded_psmsbak_1", "name": "sms-backup-3.psmsbak"},
                    {"id": "uploaded_psmsbak_0", "name": "sms-backup-2.psmsbak"},
                    {"id": "stale_psmsbak_old", "name": "sms-backup-1.psmsbak"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        // 5. Delete stale file response
        server.enqueue(MockResponse().setResponseCode(204))

        val client = OkHttpGoogleDriveSyncClient(
            logger = RedactingPrivacySafeLogger(),
            baseApiUrl = server.url("").toString().trimEnd('/'),
        )

        val outcome = client.uploadEncryptedArchive(
            accessToken = "ya29.test-drive-file-token",
            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            fileName = "sms-backup-20261205.psmsbak",
            archiveStore = archiveStore,
            archiveSizeBytes = archiveFile.length(),
            keepLastN = 2,
        )

        assertTrue(outcome is DriveUploadOutcome.Success)
        val success = outcome as DriveUploadOutcome.Success
        assertEquals("uploaded_psmsbak_1", success.fileId)
        assertEquals("visible_folder_123", success.folderId)
        assertEquals(1, success.rotatedOutCount)

        // Inspect requests to verify visible folder creation & encrypted PSMSBK01 binary payload
        val listFolderReq = server.takeRequest()
        assertTrue(listFolderReq.path!!.contains("spaces=drive"))
        val createFolderReq = server.takeRequest()
        assertTrue(createFolderReq.body.readUtf8().contains(DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME))

        val uploadReq = server.takeRequest()
        val rawMultipartBytes = uploadReq.body.readByteArray()
        val rawIso = String(rawMultipartBytes, Charsets.ISO_8859_1)
        assertTrue("Multipart upload must contain PSMSBK01 magic header", rawIso.contains("PSMSBK01"))
        assertTrue("Plaintext SMS must never appear in upload body", !rawIso.contains("PNR 8241937461"))

        // Simulate user downloading the uploaded .psmsbak file in a web browser and restoring locally
        val restoreStore = InMemorySmsRestoreStore()
        val restoreManager = BackupRestoreManager(
            store = restoreStore,
            logger = RedactingPrivacySafeLogger(),
            stagingDirectory = tempFolder.newFolder("browser_restore_staging"),
        )
        val restored = restoreManager.restoreFromStore(
            sourceStore = archiveStore,
            credential = BackupUnlockCredential.Passphrase(passphrase),
        ) as RestoreOutcome.Completed
        assertEquals(1, restored.summary.messagesInserted)
        assertEquals("PNR 8241937461 confirmed", restoreStore.currentMessages().single().body)
    }

    @Test
    fun driveSyncClient_rejectsUnencryptedPayloadBeforeAnyNetworkCall() = runTest {
        val plaintextStore = object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF
            override fun openOutputStream(): OutputStream = throw UnsupportedOperationException()
            override fun openInputStream(): InputStream =
                ByteArrayInputStream("""{"messages":[{"body":"unencrypted secret"}]}""".toByteArray())
        }
        val client = OkHttpGoogleDriveSyncClient(
            logger = RedactingPrivacySafeLogger(),
            baseApiUrl = server.url("").toString().trimEnd('/'),
        )

        assertThrows(GeneralSecurityException::class.java) {
            kotlinx.coroutines.runBlocking {
                client.uploadEncryptedArchive(
                    accessToken = "ya29.test-token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileName = "plaintext.psmsbak",
                    archiveStore = plaintextStore,
                    archiveSizeBytes = 48L,
                    keepLastN = 5,
                )
            }
        }
        assertEquals("No HTTP request may be sent for unencrypted payloads", 0, server.requestCount)
    }

    @Test
    fun driveSyncClient_streamsMultiHundredMbPsmsbk01ArchiveWithoutLoadingIntoRam() = runTest {
        val maxHeapBytes = Runtime.getRuntime().maxMemory()
        assertTrue("Expected test JVM <= 256 MiB, got $maxHeapBytes", maxHeapBytes <= 268_435_456L)

        // Create a valid PSMSBK01 header followed by 260 MiB of synthetic ciphertext streamed on the fly.
        val headerFile = File(tempFolder.root, "header-only.psmsbak")
        val headerStore = LocalFileBackupStore(headerFile)
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream("hdr".toByteArray()),
            destinationStore = headerStore,
            passphrase = "stream-drive-pass".toCharArray(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
        )
        val realHeaderAndCipherBytes = headerFile.readBytes()
        val syntheticTotalSize = 260L * 1024L * 1024L // 260 MiB (> heap!)

        val streamingStore = object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF
            override fun openOutputStream(): OutputStream = throw UnsupportedOperationException()
            override fun openInputStream(): InputStream = object : InputStream() {
                private var pos = 0L
                override fun read(): Int {
                    if (pos >= syntheticTotalSize) return -1
                    val b = if (pos < realHeaderAndCipherBytes.size) {
                        realHeaderAndCipherBytes[pos.toInt()].toInt() and 0xFF
                    } else {
                        (pos and 0xFF).toInt()
                    }
                    pos++
                    return b
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos >= syntheticTotalSize) return -1
                    val toRead = minOf(len.toLong(), syntheticTotalSize - pos).toInt()
                    var written = 0
                    if (pos < realHeaderAndCipherBytes.size) {
                        val headerCopy = minOf(toRead, realHeaderAndCipherBytes.size - pos.toInt())
                        System.arraycopy(realHeaderAndCipherBytes, pos.toInt(), b, off, headerCopy)
                        pos += headerCopy
                        written += headerCopy
                    }
                    while (written < toRead) {
                        b[off + written] = 0x5A
                        pos++
                        written++
                    }
                    return written
                }
            }
        }

        val bytesStreamed = AtomicLong(0L)
        val streamingInterceptor = OkHttpInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val jsonMedia = okhttp3.MediaType.Companion.run { "application/json; charset=utf-8".toMediaType() }
            fun jsonBody(json: String) = okhttp3.ResponseBody.Companion.run { json.toResponseBody(jsonMedia) }
            when {
                url.contains("/upload/drive/v3/files") -> {
                    val countingSink = object : Sink {
                        override fun write(source: Buffer, byteCount: Long) {
                            source.skip(byteCount)
                            bytesStreamed.addAndGet(byteCount)
                        }
                        override fun flush() {}
                        override fun timeout(): Timeout = Timeout.NONE
                        override fun close() {}
                    }
                    val buffered = countingSink.buffer()
                    req.body!!.writeTo(buffered)
                    buffered.flush()
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(OkHttpProtocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(jsonBody("""{"id":"large_stream_1","name":"large.psmsbak"}"""))
                        .build()
                }
                req.method == "GET" && url.contains("spaces=drive") && url.contains("folder") -> {
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(OkHttpProtocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(jsonBody("""{"files":[{"id":"folder_1","name":"PrivateSMS Backups"}]}"""))
                        .build()
                }
                else -> {
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(OkHttpProtocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(jsonBody("""{"files":[]}"""))
                        .build()
                }
            }
        }

        val streamingHttpClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor(streamingInterceptor)
            .build()
        val client = OkHttpGoogleDriveSyncClient(
            logger = RedactingPrivacySafeLogger(),
            baseApiUrl = "https://mock.googleapis.com",
            httpClient = streamingHttpClient,
        )

        val outcome = client.uploadEncryptedArchive(
            accessToken = "ya29.stream-token",
            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            fileName = "large-260mb.psmsbak",
            archiveStore = streamingStore,
            archiveSizeBytes = syntheticTotalSize,
            keepLastN = 5,
        )

        assertTrue(outcome is DriveUploadOutcome.Success)
        assertTrue(
            "Expected >= 260 MiB streamed through OkHttp RequestBody, got ${bytesStreamed.get()}",
            bytesStreamed.get() >= syntheticTotalSize,
        )
    }

    @Test
    fun oauthErrors_invalidGrantAndClientUserMismatch_areClassifiedCleanly() = runTest {
        val archiveFile = File(tempFolder.root, "oauth-err.psmsbak")
        val archiveStore = LocalFileBackupStore(archiveFile)
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        engine.createAndVerifyBackup(
            destinationStore = archiveStore,
            passphrase = "pass".toCharArray(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            createdAtEpochMillis = 1_764_928_800_000L,
        ) { out ->
            StreamingBackupArchiveWriter.writeTo(
                out,
                BackupContentSource.fromPayload(
                    BackupPayload(createdAtEpochMs = 1_764_928_800_000L, messages = emptyList()),
                ),
            )
        }

        val client = OkHttpGoogleDriveSyncClient(
            logger = RedactingPrivacySafeLogger(),
            baseApiUrl = server.url("").toString().trimEnd('/'),
        )

        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody("""{"error": "invalid_grant", "error_description": "Token has been expired or revoked."}"""),
        )
        val invalidGrantOutcome = client.uploadEncryptedArchive(
            accessToken = "expired-token",
            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            fileName = "backup.psmsbak",
            archiveStore = archiveStore,
            archiveSizeBytes = archiveFile.length(),
            keepLastN = 5,
        ) as DriveUploadOutcome.Failure
        assertEquals(DriveOAuthErrorType.INVALID_GRANT, invalidGrantOutcome.errorType)

        server.enqueue(
            MockResponse().setResponseCode(403)
                .setBody("""{"error": {"status": "PERMISSION_DENIED", "message": "client_user_mismatch: Package name and certificate fingerprint do not match"}}"""),
        )
        val mismatchOutcome = client.uploadEncryptedArchive(
            accessToken = "wrong-keystore-token",
            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            fileName = "backup.psmsbak",
            archiveStore = archiveStore,
            archiveSizeBytes = archiveFile.length(),
            keepLastN = 5,
        ) as DriveUploadOutcome.Failure
        assertEquals(DriveOAuthErrorType.CLIENT_USER_MISMATCH, mismatchOutcome.errorType)
    }
}
