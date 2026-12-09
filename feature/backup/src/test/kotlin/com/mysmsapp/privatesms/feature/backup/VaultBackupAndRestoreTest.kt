package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.OAuthPublishingMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultedMmsAddrBackupRecord
import com.mysmsapp.privatesms.core.model.VaultedMmsBackupRecord
import com.mysmsapp.privatesms.core.model.VaultedMmsPartBackupRecord
import com.mysmsapp.privatesms.core.model.VaultedSmsBackupRecord
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KdfAlgorithm
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.RecoveryKeyGenerator
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultBackupAndRestoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun encryptedSafAndDriveBackups_includeVaultedSmsAndMms_andRestoreDirectlyIntoVaultCustody() = runTest {
        val safDir = tempFolder.newFolder("saf_vault_backups")
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AVaultBackups"
        val safGateway = DirectoryBackedSafTreeGateway(safDir).apply {
            grantPersistablePermission(treeUri)
        }
        val logger = RedactingPrivacySafeLogger()

        val binaryAttachment = ByteArray(4096) { idx -> ((idx * 13 + 5) and 0xFF).toByte() }
        val attachmentSha256 = MessageDigest.getInstance("SHA-256")
            .digest(binaryAttachment)
            .joinToString("") { "%02x".format(it) }
        val base64Attachment = Base64.getEncoder().encodeToString(binaryAttachment)

        val vaultedSms = VaultedSmsBackupRecord(
            conversationKey = "conv:+919820012345",
            displayTitle = "Dr. Mehta Clinic",
            originalThreadId = 77L,
            address = "+919820012345",
            body = "Confidential lab code 918273",
            dateEpochMillis = 1_765_500_000_000L,
            restoreFingerprint = "fp_vault_sms_1",
            vaultedAtEpochMillis = 1_765_500_010_000L,
        )
        val vaultedMms = VaultedMmsBackupRecord(
            conversationKey = "conv:+919820012345",
            displayTitle = "Dr. Mehta Clinic",
            previewSnippet = "Diagnostic scan attached",
            originalThreadId = 77L,
            senderAddress = "+919820012345",
            dateEpochMillis = 1_765_500_020_000L,
            mmsMessageId = "mms-vault-01",
            subject = "Lab Scan",
            restoreFingerprint = "fp_vault_mms_1",
            vaultedAtEpochMillis = 1_765_500_030_000L,
            addresses = listOf(
                VaultedMmsAddrBackupRecord(address = "+919820012345", addrType = 137),
                VaultedMmsAddrBackupRecord(address = "+919900011111", addrType = 151),
            ),
            parts = listOf(
                VaultedMmsPartBackupRecord(
                    seq = -1,
                    contentType = "application/smil",
                    inlineText = "<smil/>",
                    plaintextSha256Hex = "a".repeat(64),
                    plaintextByteSize = 7L,
                ),
                VaultedMmsPartBackupRecord(
                    seq = 1,
                    contentType = "image/png",
                    fileName = "scan.png",
                    binaryPayloadBase64 = base64Attachment,
                    plaintextSha256Hex = attachmentSha256,
                    plaintextByteSize = binaryAttachment.size.toLong(),
                ),
            ),
        )

        var mirroredDriveBytes: ByteArray? = null
        val capturingDriveClient = object : DriveSyncClient {
            override val isSupportedInFlavor: Boolean = true
            override suspend fun uploadEncryptedArchive(
                accessToken: String,
                scopeMode: DriveSyncScopeMode,
                fileName: String,
                archiveSizeBytes: Long,
                openArchiveStream: () -> InputStream,
                keepLastN: Int,
            ): DriveUploadOutcome {
                mirroredDriveBytes = openArchiveStream().use { it.readBytes() }
                return DriveUploadOutcome.Success(
                    fileId = "drive-file-vault-1",
                    folderId = "drive-folder-1",
                    rotatedOutCount = 0,
                )
            }
        }

        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()
        val configRepo = object : BackupConfigRepository {
            private var safConfig: SafFolderConfig? = SafFolderConfig(
                treeUri = treeUri,
                displayPath = "VaultBackups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            )
            private var driveStatus: DriveSyncStatus = DriveSyncStatus(
                enabled = true,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                publishingMode = OAuthPublishingMode.PRODUCTION,
                tokenIssuedAtEpochMs = 1_765_400_000_000L,
            )
            private var scheduleConfig: BackupScheduleConfig = BackupScheduleConfig()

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

            override fun getPassphraseChars(): CharArray = "vault-backup-passphrase-123".toCharArray()
            override fun getPrintableRecoveryKey(): String = recoveryKey
            override fun getDriveAccessToken(): String = "valid-oauth-token"
            override fun isUnmeteredWifiConnected(): Boolean = true
            override fun isNetworkAvailable(): Boolean = true
            override fun collectCurrentPayload(nowEpochMs: Long): BackupPayload = BackupPayload(
                createdAtEpochMs = nowEpochMs,
                messages = listOf(
                    SmsMessageRecord(
                        address = "AX-HDFCBK-S",
                        timestampEpochMs = 1_765_499_000_000L,
                        body = "Public inbox SMS alert",
                    ),
                ),
                vaultedSmsMessages = listOf(vaultedSms),
                vaultedMmsMessages = listOf(vaultedMms),
            )
        }

        val orchestrator = BackupOrchestrator(
            configRepository = configRepo,
            safStorage = SafBackupStorage(safGateway, logger),
            driveSyncClient = capturingDriveClient,
            logger = logger,
            kdfSpec = KdfSpec(
                algorithm = KdfAlgorithm.ARGON2ID,
                argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
                argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
                argon2Parallelism = 1,
            ),
        )

        val backupReport = orchestrator.runBackupNow(nowEpochMs = 1_765_500_100_000L)
        assertTrue(backupReport.driveMirrored)
        assertEquals(1, backupReport.safResult.retainedArchiveCount)

        val safBytes = safGateway.openArchiveInputStream(treeUri, backupReport.safResult.writtenEntry.name)
            .use { it.readBytes() }
        assertArrayEquals("SAF and Drive archives must share identical E2E encrypted bytes", safBytes, mirroredDriveBytes)

        // Verify raw ciphertext on disk never leaks cleartext vaulted body
        val rawUtf8 = String(safBytes, Charsets.ISO_8859_1)
        assertFalse(rawUtf8.contains("Confidential lab code"))
        assertFalse(rawUtf8.contains("Dr. Mehta Clinic"))

        // Restore into a fresh store using the printable recovery key
        val freshStore = InMemorySmsRestoreStore()
        val restoreManager = BackupRestoreManager(freshStore, logger)
        val restoreOutcome = restoreManager.restoreFromArchiveBytes(
            archiveBytes = safBytes,
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey),
        )
        assertTrue(restoreOutcome is RestoreOutcome.Completed)
        val summary = (restoreOutcome as RestoreOutcome.Completed).summary
        assertEquals(1, summary.messagesInserted)
        assertEquals(2, summary.vaultedChatsRestored)

        // Vaulted chats must restore into vault custody, NOT into public TelephonyProvider messages
        assertEquals(1, freshStore.currentMessages().size)
        assertEquals(1, freshStore.currentVaultedSms().size)
        assertEquals("Confidential lab code 918273", freshStore.currentVaultedSms().single().body)
        assertEquals(1, freshStore.currentVaultedMms().size)
        val restoredBinaryPart = freshStore.currentVaultedMms().single().parts.single { it.contentType == "image/png" }
        assertArrayEquals(
            binaryAttachment,
            Base64.getDecoder().decode(restoredBinaryPart.binaryPayloadBase64),
        )

        // Second restore is idempotent (0 duplicate vaulted records added)
        val secondOutcome = restoreManager.restoreFromArchiveBytes(
            archiveBytes = mirroredDriveBytes!!,
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey),
        )
        val secondSummary = (secondOutcome as RestoreOutcome.Completed).summary
        assertEquals(0, secondSummary.vaultedChatsRestored)
        assertEquals(1, freshStore.currentVaultedSms().size)
        assertEquals(1, freshStore.currentVaultedMms().size)
    }
}
