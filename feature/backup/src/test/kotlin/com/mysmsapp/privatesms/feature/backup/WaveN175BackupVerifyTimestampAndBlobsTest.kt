package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.StaleBackupAlertAction
import com.mysmsapp.privatesms.feature.backup.ui.evaluateStaleBackupAlert
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.UUID
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN175BackupVerifyTimestampAndBlobsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Application

    private val fastArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun createTestFixture(
        folderName: String,
        prefsName: String,
    ): Triple<DirectoryBackedSafTreeGateway, SharedPrefsBackupConfigRepository, BackupOrchestrator> {
        val safRoot = tempFolder.newFolder(folderName)
        val gateway = DirectoryBackedSafTreeGateway(safRoot)
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        gateway.grantPersistablePermission(treeUri)

        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val noBackupDir = File(context.noBackupFilesDir, "${prefsName}_creds").apply { mkdirs() }
        val credentialStore = KeystoreBackupCredentialStore(noBackupDir = noBackupDir, wrappingKeyProvider = { aesKey })
        val payloadProvider =
            BackupPayloadProvider { now ->
                BackupPayload(
                    createdAtEpochMs = now,
                    messages =
                        listOf(
                            SmsMessageRecord(
                                address = "+15550101234",
                                timestampEpochMs = now - 5_000L,
                                body = "Hello from N175 test",
                                category = "Personal",
                            ),
                        ),
                )
            }
        val repo =
            SharedPrefsBackupConfigRepository(
                context = context,
                prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE),
                credentialStore = credentialStore,
                payloadProvider = payloadProvider,
                registerErasureHook = false,
            )
        repo.updateSafFolderConfig(
            SafFolderConfig(treeUri, "Backups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
        )
        val logger = PrivacySafeLogger()
        val orchestrator =
            BackupOrchestrator(
                configRepository = repo,
                safStorage = SafBackupStorage(gateway, logger),
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                argon2Config = fastArgon2Config,
                dispatcherProvider = immediateDispatchers,
            )
        return Triple(gateway, repo, orchestrator)
    }

    private suspend fun writeMmsBackupWithBlob(
        gateway: DirectoryBackedSafTreeGateway,
        repo: SharedPrefsBackupConfigRepository,
        backupEpoch: Long,
    ): File {
        val treeUri = repo.getSafFolderConfig()!!.treeUri
        val safStorage = SafBackupStorage(gateway, PrivacySafeLogger())
        val backupId = UUID.randomUUID()
        val mediaBytes = ByteArray(48 * 1024) { idx -> (idx * 17 + 3).toByte() }
        val mediaSha = PsmsbakArchiveCodec.sha256Hex(mediaBytes)
        lateinit var blobRef: SidecarBlobReference
        safStorage.writeBlobStream(treeUri, mediaSha) { out ->
            val enc = SidecarBlobCipher.encryptBlob(ByteArrayInputStream(mediaBytes), out, mediaSha, backupId)
            blobRef =
                SidecarBlobReference(
                    sha256Hex = enc.sha256Hex,
                    keyBase64 = enc.keyBase64,
                    originBackupId = enc.originBackupId.toString(),
                    plaintextSizeBytes = enc.plaintextSizeBytes,
                    encryptedSizeBytes = enc.encryptedSizeBytes,
                )
        }
        safStorage.writeStreamVerifyAndRotateSuspend(
            treeUri = treeUri,
            passphrase = repo.getPassphraseChars(),
            recoveryKey = RecoveryKey.parse(repo.getPrintableRecoveryKey()),
            argon2Config = fastArgon2Config,
            backupId = backupId,
            keepLastN = 3,
            nowEpochMs = backupEpoch,
        ) { out ->
            val writer = BackupArchiveNdjsonCodec.openWriter(out)
            writer.writeRecord(NdjsonArchiveRecord.Header(backupId = backupId.toString(), createdAtEpochMs = backupEpoch))
            writer.writeRecord(
                NdjsonArchiveRecord.Mms(
                    MmsMessageRecord(
                        timestampEpochMs = backupEpoch - 1_000L,
                        messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                        parts = listOf(MmsPartRecord(contentType = "image/jpeg", fileName = "photo.jpg", blobSha256 = mediaSha)),
                    ),
                ),
            )
            writer.writeRecord(NdjsonArchiveRecord.BlobRef(blobRef))
            writer.flush()
        }
        val blobsDir = File(gateway.folderForUri(treeUri), SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)
        return File(blobsDir, SidecarBlobCipher.blobFileName(mediaSha))
    }

    @Test
    fun verifyLatestBackup_onOverdueArchive_preservesCreationTimestamp_andKeepsOverdueAlertActive(): Unit =
        runBlocking {
            val (_, repo, orchestrator) = createTestFixture("n175_overdue_saf", "n175_overdue_prefs")
            repo.updateScheduleConfig(BackupScheduleConfig(frequency = ScheduleFrequency.DAILY))

            val backupEpoch = 1_765_000_000_000L
            orchestrator.runBackupNow(backupEpoch)

            val verifyEpoch = backupEpoch + 3L * DriveOAuthTokenTracker.MILLIS_PER_DAY
            val verifyResult = orchestrator.verifyLatestBackup(verifyEpoch)

            assertEquals(backupEpoch, verifyResult.archiveCreatedAtEpochMs)
            assertEquals(backupEpoch, repo.getSafFolderConfig()?.lastVerifiedEpochMs)

            val latestHistory = repo.getBackupRunHistory().first()
            assertEquals(BackupRunTrigger.VERIFY, latestHistory.trigger)
            assertEquals(BackupRunOutcome.SUCCESS, latestHistory.outcome)
            assertEquals(verifyEpoch, latestHistory.timestampEpochMs)

            val overdueAlert =
                evaluateStaleBackupAlert(
                    safFolder = repo.getSafFolderConfig(),
                    scheduleConfig = repo.getScheduleConfig(),
                    recentRuns = repo.getBackupRunHistory(),
                    nowEpochMs = verifyEpoch,
                )
            assertNotNull("Overdue schedule alert must stay active after verifying an old archive", overdueAlert)
            assertEquals(StaleBackupAlertAction.BACKUP_NOW, overdueAlert!!.action)
        }

    @Test
    fun verifyLatestBackup_textOnlyArchiveWithoutBlobsDir_succeedsWithZeroVerifiedBlobs(): Unit =
        runBlocking {
            val (gateway, repo, orchestrator) = createTestFixture("n175_text_only_saf", "n175_text_only_prefs")
            val treeUri = repo.getSafFolderConfig()!!.treeUri
            val backupEpoch = 1_765_010_000_000L
            orchestrator.runBackupNow(backupEpoch)

            val blobsDir = File(gateway.folderForUri(treeUri), SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)
            if (blobsDir.exists()) blobsDir.deleteRecursively()
            assertFalse(blobsDir.exists())

            val result = orchestrator.verifyLatestBackup(backupEpoch + 60_000L)
            assertEquals(0, result.verifiedBlobCount)
            assertEquals(backupEpoch, result.archiveCreatedAtEpochMs)
            assertFalse("Verifying a text-only archive must not create a blobs/ directory", blobsDir.exists())
        }

    @Test
    fun verifyLatestBackup_withMmsSidecarBlob_succeedsAndFailsWhenTamperedTruncatedOrMissing(): Unit =
        runBlocking {
            val (gateway, repo, orchestrator) = createTestFixture("n175_mms_blob_saf", "n175_mms_blob_prefs")
            val treeUri = repo.getSafFolderConfig()!!.treeUri
            val backupEpoch = 1_765_020_000_000L
            val blobFile = writeMmsBackupWithBlob(gateway, repo, backupEpoch)
            val folder = gateway.folderForUri(treeUri)
            val filesBefore =
                folder
                    .walkTopDown()
                    .filter { it.isFile }
                    .map { it.relativeTo(folder).path }
                    .sorted()
                    .toList()

            val validResult = orchestrator.verifyLatestBackup(backupEpoch + 120_000L)
            assertEquals(1, validResult.verifiedBlobCount)
            assertEquals(backupEpoch, validResult.archiveCreatedAtEpochMs)
            assertEquals(backupEpoch, repo.getSafFolderConfig()?.lastVerifiedEpochMs)
            val filesAfterValid =
                folder
                    .walkTopDown()
                    .filter { it.isFile }
                    .map { it.relativeTo(folder).path }
                    .sorted()
                    .toList()
            assertEquals("Verification must not write any files to disk", filesBefore, filesAfterValid)

            val originalBlobBytes = blobFile.readBytes()
            val tamperedBytes = originalBlobBytes.copyOf()
            tamperedBytes[tamperedBytes.lastIndex] = (tamperedBytes[tamperedBytes.lastIndex].toInt() xor 0x55).toByte()
            blobFile.writeBytes(tamperedBytes)
            assertThrows(Exception::class.java) {
                runBlocking { orchestrator.verifyLatestBackup(backupEpoch + 180_000L) }
            }
            assertTrue("Tampered blob must not be modified", blobFile.readBytes().contentEquals(tamperedBytes))
            assertEquals(BackupRunOutcome.FAILED, repo.getBackupRunHistory().first().outcome)

            val truncatedBytes = originalBlobBytes.copyOf(originalBlobBytes.size / 2)
            blobFile.writeBytes(truncatedBytes)
            assertThrows(Exception::class.java) {
                runBlocking { orchestrator.verifyLatestBackup(backupEpoch + 240_000L) }
            }
            assertTrue("Truncated blob must not be modified", blobFile.readBytes().contentEquals(truncatedBytes))

            assertTrue(blobFile.delete())
            assertThrows(FileNotFoundException::class.java) {
                runBlocking { orchestrator.verifyLatestBackup(backupEpoch + 300_000L) }
            }
        }

    @Test
    fun verifyLatestBackup_failsWithGeneralSecurityException_onMissingBlobRefOrMalformedUuid(): Unit =
        runBlocking {
            val (gateway, repo, orchestrator) = createTestFixture("n175_bad_ref_saf", "n175_bad_ref_prefs")
            val treeUri = repo.getSafFolderConfig()!!.treeUri
            val safStorage = SafBackupStorage(gateway, PrivacySafeLogger())
            val recoveryKey = RecoveryKey.parse(repo.getPrintableRecoveryKey())
            val dummySha = "a".repeat(64)

            safStorage.writeStreamVerifyAndRotateSuspend(
                treeUri = treeUri,
                passphrase = repo.getPassphraseChars(),
                recoveryKey = recoveryKey,
                argon2Config = fastArgon2Config,
                keepLastN = 1,
                nowEpochMs = 1_765_030_000_000L,
            ) { out ->
                val writer = BackupArchiveNdjsonCodec.openWriter(out)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(backupId = UUID.randomUUID().toString(), createdAtEpochMs = 1_765_030_000_000L),
                )
                writer.writeRecord(
                    NdjsonArchiveRecord.Mms(
                        MmsMessageRecord(
                            timestampEpochMs = 1_765_029_999_000L,
                            messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                            parts = listOf(MmsPartRecord(contentType = "image/png", blobSha256 = dummySha)),
                        ),
                    ),
                )
                writer.flush()
            }
            assertThrows(GeneralSecurityException::class.java) {
                runBlocking { orchestrator.verifyLatestBackup(1_765_030_060_000L) }
            }

            safStorage.writeBlobStream(treeUri, dummySha) { out -> out.write(byteArrayOf(1, 2, 3, 4)) }
            safStorage.writeStreamVerifyAndRotateSuspend(
                treeUri = treeUri,
                passphrase = repo.getPassphraseChars(),
                recoveryKey = recoveryKey,
                argon2Config = fastArgon2Config,
                keepLastN = 1,
                nowEpochMs = 1_765_030_120_000L,
            ) { out ->
                val writer = BackupArchiveNdjsonCodec.openWriter(out)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(backupId = UUID.randomUUID().toString(), createdAtEpochMs = 1_765_030_120_000L),
                )
                writer.writeRecord(
                    NdjsonArchiveRecord.BlobRef(
                        SidecarBlobReference(dummySha, "AAAA", "not-a-valid-uuid", 4L, 4L),
                    ),
                )
                writer.flush()
            }
            assertThrows(GeneralSecurityException::class.java) {
                runBlocking { orchestrator.verifyLatestBackup(1_765_030_180_000L) }
            }
        }

    @Test
    fun verifyLatestBackup_nonPositiveArchiveTimestamp_fallsBackToEntryLastModifiedEpochMs(): Unit =
        runBlocking {
            val (gateway, repo, orchestrator) = createTestFixture("n175_zero_ts_saf", "n175_zero_ts_prefs")
            val treeUri = repo.getSafFolderConfig()!!.treeUri
            val safStorage = SafBackupStorage(gateway, PrivacySafeLogger())
            val recoveryKey = RecoveryKey.parse(repo.getPrintableRecoveryKey())

            val written =
                safStorage.writeStreamVerifyAndRotateSuspend(
                    treeUri = treeUri,
                    passphrase = repo.getPassphraseChars(),
                    recoveryKey = recoveryKey,
                    argon2Config = fastArgon2Config,
                    keepLastN = 1,
                    nowEpochMs = 0L,
                ) { out ->
                    val writer = BackupArchiveNdjsonCodec.openWriter(out)
                    writer.writeRecord(
                        NdjsonArchiveRecord.Header(backupId = UUID.randomUUID().toString(), createdAtEpochMs = 0L),
                    )
                    writer.flush()
                }
            val expectedFallbackTs = 1_765_045_000_000L
            val archiveFile = File(gateway.folderForUri(treeUri), written.writtenEntry.name)
            assertTrue(archiveFile.setLastModified(expectedFallbackTs))

            val verifyEpoch = 1_765_050_000_000L
            val result = orchestrator.verifyLatestBackup(verifyEpoch)
            assertEquals(0L, result.archiveCreatedAtEpochMs)
            assertEquals(expectedFallbackTs, repo.getSafFolderConfig()?.lastVerifiedEpochMs)
            assertEquals(verifyEpoch, repo.getBackupRunHistory().first().timestampEpochMs)
        }

    @Test
    fun streamingBackupEngine_verifyArchiveStreamWithReader_drainsEofAndZeroizesPassphrase() {
        val engine = StreamingBackupEngine(allowCloudBackup = false)
        val recoveryKey = RecoveryKey.generate()
        val archiveBytes = ByteArrayOutputStream()
        val store =
            SafDocumentBackupStore(
                outputOpener = { archiveBytes },
                inputOpener = { ByteArrayInputStream(archiveBytes.toByteArray()) },
            )
        val createdAt = 1_765_040_000_000L
        val plaintext = "{\"type\":\"header\",\"schemaVersion\":15}\n".toByteArray(StandardCharsets.UTF_8)

        val summary =
            engine.createAndVerifyBackup(
                destinationStore = store,
                passphrase = "n175-reader-passphrase".toCharArray(),
                recoveryKey = recoveryKey,
                argon2Config = fastArgon2Config,
                createdAtEpochMillis = createdAt,
            ) { out -> out.write(plaintext) }

        val passphrase = "n175-reader-passphrase".toCharArray()
        val (verified, firstByte) =
            engine.verifyArchiveStream(
                encryptedInputStream = ByteArrayInputStream(archiveBytes.toByteArray()),
                credential = BackupUnlockCredential.Passphrase(passphrase),
            ) { stream -> stream.read() }
        assertEquals('{'.code, firstByte)
        assertEquals(createdAt, verified.createdAtEpochMillis)
        assertEquals(summary.plaintextSha256Hex, verified.plaintextSha256Hex)
        assertEquals(plaintext.size.toLong(), verified.plaintextByteCount)
        assertTrue("Passphrase must be zeroized after verifyArchiveStream", passphrase.all { it == '\u0000' })

        val corrupted = archiveBytes.toByteArray()
        corrupted[corrupted.lastIndex] = (corrupted[corrupted.lastIndex].toInt() xor 0xFF).toByte()
        val corruptPassphrase = "n175-reader-passphrase".toCharArray()
        assertThrows(Exception::class.java) {
            engine.verifyArchiveStream(
                encryptedInputStream = ByteArrayInputStream(corrupted),
                credential = BackupUnlockCredential.Passphrase(corruptPassphrase),
            ) { stream -> stream.read() }
        }
        assertTrue("Passphrase must be zeroized on failure", corruptPassphrase.all { it == '\u0000' })
    }
}
