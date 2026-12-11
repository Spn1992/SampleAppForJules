package com.mysmsapp.privatesms.feature.backup

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.TinkInitializer
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthKeystorePolicy
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.KeystoreTinkDriveOAuthTokenStore
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

private typealias MockWebServer = okhttp3.mockwebserver.MockWebServer
private typealias MockResponse = okhttp3.mockwebserver.MockResponse

class StandardDriveSyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    private val testArgon2Config = Argon2idConfig(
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

    private fun createPsmsbk01ArchiveBytes(
        passphrase: CharArray,
        messages: List<SmsMessageRecord>,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val store = SafDocumentBackupStore(
            outputOpener = {
                out.reset()
                out
            },
            inputOpener = { ByteArrayInputStream(out.toByteArray()) },
        )
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val backupId = UUID.randomUUID()
        engine.createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = testArgon2Config,
            backupId = backupId,
            createdAtEpochMillis = 1_764_928_800_000L,
        ) { plaintextOut ->
            val writer = BackupArchiveNdjsonCodec.openWriter(plaintextOut)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    backupId = backupId.toString(),
                    createdAtEpochMs = 1_764_928_800_000L,
                ),
            )
            for (msg in messages) {
                writer.writeRecord(NdjsonArchiveRecord.Sms(msg))
            }
            writer.flush()
        }
        return out.toByteArray()
    }

    @Test
    fun visibleDriveFileSync_createsVisibleFolder_uploadsEncryptedPsmsbk01_andAllowsBrowserDownloadDecryption() = runTest {
        val passphrase = "browser-download-passphrase".toCharArray()
        val encryptedArchive = createPsmsbk01ArchiveBytes(
            passphrase = passphrase,
            messages = listOf(
                SmsMessageRecord(
                    address = "JD-IRCTC-T",
                    timestampEpochMs = 1_764_920_000_000L,
                    body = "PNR 8241937461 confirmed",
                    category = "Transactions",
                ),
            ),
        )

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

        val logger = PrivacySafeLogger()
        val client = OkHttpGoogleDriveSyncClient(
            logger = logger,
            baseApiUrl = server.url("").toString().trimEnd('/'),
        )

        val outcome = client.uploadEncryptedArchiveStream(
            accessToken = "ya29.test-drive-file-token",
            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            fileName = "sms-backup-20261205.psmsbak",
            archiveSizeBytes = encryptedArchive.size.toLong(),
            openArchiveStream = { ByteArrayInputStream(encryptedArchive) },
            keepLastN = 2,
        )

        assertTrue(outcome is DriveUploadOutcome.Success)
        val success = outcome as DriveUploadOutcome.Success
        assertEquals("uploaded_psmsbak_1", success.fileId)
        assertEquals("visible_folder_123", success.folderId)
        assertEquals(1, success.rotatedOutCount)

        // Inspect requests to verify visible folder creation & encrypted binary payload
        val listFolderReq = server.takeRequest()
        assertTrue(listFolderReq.path!!.contains("spaces=drive"))
        val createFolderReq = server.takeRequest()
        assertTrue(createFolderReq.body.readUtf8().contains(DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME))

        val uploadReq = server.takeRequest()
        val rawMultipartBytes = uploadReq.body.readByteArray()
        val rawIso = String(rawMultipartBytes, Charsets.ISO_8859_1)
        assertTrue("Multipart upload must contain PSMSBK01 magic header", rawIso.contains("PSMSBK01"))
        assertTrue("Plaintext SMS must never appear in upload body", !rawIso.contains("PNR 8241937461"))

        // Simulate user downloading the uploaded .psmsbak bytes in a web browser and decrypting locally
        val restoreStore = InMemorySmsRestoreStore()
        val restoreManager = BackupRestoreManager(restoreStore, logger)
        val restored = restoreManager.restoreFromArchiveBytes(
            archiveBytes = encryptedArchive,
            credential = CoreUnlockCredential.Passphrase(passphrase),
        ) as RestoreOutcome.Completed
        assertEquals(1, restored.summary.messagesInserted)
        assertEquals("PNR 8241937461 confirmed", restoreStore.currentMessages().single().body)
    }

    @Test
    fun driveBlobsSubfolder_uploadsStreams_checksExistence_downloads_andPrunesUnreferencedBlobs() = runTest {
        val rawAttachment = "secret-mms-photo-bytes-123456".toByteArray()
        val sha256 = PartPayloadHasher.sha256Hex(rawAttachment)
        val staleSha = "b".repeat(64)
        val backupId = UUID.randomUUID()

        val encryptedOut = ByteArrayOutputStream()
        val encMeta = SidecarBlobCipher.encryptBlob(
            plaintextInput = ByteArrayInputStream(rawAttachment),
            ciphertextOutput = encryptedOut,
            expectedSha256Hex = sha256,
            backupId = backupId,
        )
        val encryptedBlobBytes = encryptedOut.toByteArray()

        val client = OkHttpGoogleDriveSyncClient(
            logger = PrivacySafeLogger(),
            baseApiUrl = server.url("").toString().trimEnd('/'),
        )

        // Upload blob: 1. root folder found, 2. blobs subfolder not found, 3. create blobs subfolder, 4. upload blob
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_1", "name": "PrivateSMS Backups"}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "blobs_1", "name": "blobs"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "blob_file_1", "name": "$sha256.psmsblob"}"""))

        val uploadOutcome = client.uploadEncryptedBlobStream(
            accessToken = "ya29.token",
            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            sha256Hex = sha256,
            encryptedSizeBytes = encryptedBlobBytes.size.toLong(),
            openBlobStream = { ByteArrayInputStream(encryptedBlobBytes) },
        )
        assertTrue(uploadOutcome is DriveUploadOutcome.Success)
        assertEquals("blob_file_1", (uploadOutcome as DriveUploadOutcome.Success).fileId)

        // Drain 4 upload requests and verify plaintext media never appears in upload body
        server.takeRequest()
        server.takeRequest()
        server.takeRequest()
        val blobUploadReq = server.takeRequest()
        val uploadedBody = String(blobUploadReq.body.readByteArray(), Charsets.ISO_8859_1)
        assertTrue(!uploadedBody.contains("secret-mms-photo-bytes"))

        // Download blob & decrypt
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_1", "name": "PrivateSMS Backups"}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "blobs_1", "name": "blobs"}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "blob_file_1", "name": "$sha256.psmsblob"}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(encryptedBlobBytes)))

        val decryptedOut = ByteArrayOutputStream()
        client.openRemoteBlobInputStream("ya29.token", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha256).use { remoteIn ->
            SidecarBlobCipher.decryptBlob(
                ciphertextInput = remoteIn,
                plaintextOutput = decryptedOut,
                keyBase64 = encMeta.keyBase64,
                expectedSha256Hex = sha256,
                originBackupId = backupId,
            )
        }
        assertArrayEquals(rawAttachment, decryptedOut.toByteArray())

        // Prune unreferenced blobs: keep sha256, delete staleSha
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_1", "name": "PrivateSMS Backups"}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "blobs_1", "name": "blobs"}]}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"files": [{"id": "blob_file_1", "name": "$sha256.psmsblob"}, {"id": "blob_stale_2", "name": "$staleSha.psmsblob"}]}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(204))

        val pruned = client.pruneUnreferencedBlobs(
            accessToken = "ya29.token",
            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            referencedBlobShas = setOf(sha256),
        )
        assertEquals(1, pruned)
    }

    @Test
    fun oauthErrors_invalidGrantAndClientUserMismatch_areClassifiedCleanly() = runTest {
        val encryptedArchive = createPsmsbk01ArchiveBytes(
            passphrase = "pass".toCharArray(),
            messages = emptyList(),
        )

        val client = OkHttpGoogleDriveSyncClient(
            logger = PrivacySafeLogger(),
            baseApiUrl = server.url("").toString().trimEnd('/'),
        )

        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody("""{"error": "invalid_grant", "error_description": "Token has been expired or revoked."}"""),
        )
        val invalidGrantOutcome = client.uploadEncryptedArchiveStream(
            accessToken = "expired-token",
            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            fileName = "backup.psmsbak",
            archiveSizeBytes = encryptedArchive.size.toLong(),
            openArchiveStream = { ByteArrayInputStream(encryptedArchive) },
            keepLastN = 5,
        ) as DriveUploadOutcome.Failure
        assertEquals(DriveOAuthErrorType.INVALID_GRANT, invalidGrantOutcome.errorType)

        server.enqueue(
            MockResponse().setResponseCode(403)
                .setBody("""{"error": {"status": "PERMISSION_DENIED", "message": "client_user_mismatch: Package name and certificate fingerprint do not match"}}"""),
        )
        val mismatchOutcome = client.uploadEncryptedArchiveStream(
            accessToken = "wrong-keystore-token",
            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            fileName = "backup.psmsbak",
            archiveSizeBytes = encryptedArchive.size.toLong(),
            openArchiveStream = { ByteArrayInputStream(encryptedArchive) },
            keepLastN = 5,
        ) as DriveUploadOutcome.Failure
        assertEquals(DriveOAuthErrorType.CLIENT_USER_MISMATCH, mismatchOutcome.errorType)
    }

    @Test
    fun keystoreTinkDriveOAuthTokenStore_enforcesUnattendedPolicy_andEncryptsTokenAtRest() {
        TinkInitializer.ensureRegistered()
        val policy = DriveOAuthKeystorePolicy()
        assertFalse(
            "Drive OAuth Keystore key must set userAuthenticationRequired = false for unattended WorkManager sync",
            policy.userAuthenticationRequired,
        )

        val aead = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        val noBackupDir = tempFolder.newFolder("no_backup_oauth")
        val tokenStore = KeystoreTinkDriveOAuthTokenStore(
            noBackupDir = noBackupDir,
            aeadProvider = { aead },
            policy = policy,
        )

        assertNull(tokenStore.getAccessToken())

        val secretToken = "ya29.super-secret-drive-oauth-token-12345"
        tokenStore.saveAccessToken(secretToken)
        assertEquals(secretToken, tokenStore.getAccessToken())

        // Verify token file on disk is ciphertext and never contains plaintext token
        val tokenFile = File(noBackupDir, KeystoreTinkDriveOAuthTokenStore.TOKEN_FILE_NAME)
        assertTrue(tokenFile.isFile)
        val rawDiskText = String(tokenFile.readBytes(), Charsets.ISO_8859_1)
        assertFalse("Plaintext OAuth token must never be stored on disk", rawDiskText.contains(secretToken))

        // Clearing token deletes the encrypted file
        tokenStore.clearAccessToken()
        assertNull(tokenStore.getAccessToken())
        assertFalse(tokenFile.exists())
    }
}
