package com.mysmsapp.privatesms.feature.backup

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.BackupStreamSource
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KdfAlgorithm
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.core.security.TinkInitializer
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthKeystorePolicy
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.KeystoreTinkDriveOAuthTokenStore
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.GeneralSecurityException

private typealias MockWebServer = okhttp3.mockwebserver.MockWebServer
private typealias MockResponse = okhttp3.mockwebserver.MockResponse

class StandardDriveSyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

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
    fun visibleDriveFileSync_createsVisibleFolder_streamsEncryptedV2Psmsbak_andAllowsBrowserDownloadDecryption() = runTest {
        val passphrase = "browser-download-passphrase".toCharArray()
        val archiveFile = File(tempFolder.root, "sms-backup-20261205.psmsbak")
        FileOutputStream(archiveFile).use { fos ->
            PsmsbakArchiveCodec.encryptArchiveStream(
                source = BackupStreamSource.fromPayload(
                    BackupPayload(
                        createdAtEpochMs = 1_764_928_800_000L,
                        messages = listOf(
                            SmsMessageRecord(
                                address = "JD-IRCTC-T",
                                timestampEpochMs = 1_764_920_000_000L,
                                body = "PNR 8241937461 confirmed",
                                category = "Transactions",
                            ),
                        ),
                    ),
                ),
                outputStream = fos,
                passphrase = passphrase,
                kdfSpec = KdfSpec(
                    algorithm = KdfAlgorithm.ARGON2ID,
                    argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
                    argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
                    argon2Parallelism = 1,
                ),
            )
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
            archiveSizeBytes = archiveFile.length(),
            openArchiveStream = { FileInputStream(archiveFile) },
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
        val rawUtf8 = String(rawMultipartBytes, Charsets.ISO_8859_1)
        assertTrue("Multipart upload must contain PSMSBAK1 magic header", rawUtf8.contains("PSMSBAK1"))
        assertTrue("Multipart upload must carry v2 JSON header", rawUtf8.contains("\"formatVersion\":2"))
        assertTrue("Plaintext SMS must never appear in upload body", !rawUtf8.contains("PNR 8241937461"))

        // Simulate user downloading the uploaded .psmsbak file in a web browser and decrypting locally
        val stagingDir = tempFolder.newFolder("browser_download_staging")
        val decrypted = FileInputStream(archiveFile).use { fis ->
            PsmsbakArchiveCodec.decryptPayloadFromStream(
                inputStream = fis,
                credential = BackupUnlockCredential.Passphrase(passphrase),
                stagingDirectory = stagingDir,
            )
        }
        assertEquals("PNR 8241937461 confirmed", decrypted.payload.messages.single().body)
    }

    @Test
    fun invalidStreamHeader_isRejectedBeforeAnyNetworkUpload_andOauthErrorsAreClassifiedCleanly() = runTest {
        val client = OkHttpGoogleDriveSyncClient(
            logger = RedactingPrivacySafeLogger(),
            baseApiUrl = server.url("").toString().trimEnd('/'),
        )

        // Plaintext / non-PSMSBAK1 stream must be rejected before touching the network
        assertThrows(GeneralSecurityException::class.java) {
            kotlinx.coroutines.runBlocking {
                client.uploadEncryptedArchive(
                    accessToken = "ya29.token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileName = "plaintext.psmsbak",
                    archiveSizeBytes = 16L,
                    openArchiveStream = { ByteArrayInputStream("NOT_A_PSMSBAK_FILE".toByteArray()) },
                    keepLastN = 5,
                )
            }
        }
        assertEquals(0, server.requestCount)

        val archiveFile = File(tempFolder.root, "oauth-error.psmsbak")
        FileOutputStream(archiveFile).use { fos ->
            PsmsbakArchiveCodec.encryptArchiveStream(
                source = BackupStreamSource.fromPayload(
                    BackupPayload(createdAtEpochMs = 1_764_928_800_000L, messages = emptyList()),
                ),
                outputStream = fos,
                passphrase = "pass".toCharArray(),
                kdfSpec = KdfSpec(
                    algorithm = KdfAlgorithm.ARGON2ID,
                    argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
                    argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
                    argon2Parallelism = 1,
                ),
            )
        }

        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody("""{"error": "invalid_grant", "error_description": "Token has been expired or revoked."}"""),
        )
        val invalidGrantOutcome = client.uploadEncryptedArchive(
            accessToken = "expired-token",
            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            fileName = "backup.psmsbak",
            archiveSizeBytes = archiveFile.length(),
            openArchiveStream = { FileInputStream(archiveFile) },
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
            archiveSizeBytes = archiveFile.length(),
            openArchiveStream = { FileInputStream(archiveFile) },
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
