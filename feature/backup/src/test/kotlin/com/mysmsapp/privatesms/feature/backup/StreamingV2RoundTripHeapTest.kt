package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.BackupArchiveMetadata
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRoleRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartBinaryHeader
import com.mysmsapp.privatesms.core.model.MmsPartMetadataRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.BackupStreamSource
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.HybridBackupKeyCodec
import com.mysmsapp.privatesms.core.security.KdfAlgorithm
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.MmsAttachmentBinarySource
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.PsmsbakHeader
import com.mysmsapp.privatesms.core.security.RecoveryKeyGenerator
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.core.security.UnlockSlot
import com.mysmsapp.privatesms.core.security.WrappedHybridPrivateKeyBundle
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.MmsBatchMergeStats
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsBatchMergeStats
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

class StreamingV2RoundTripHeapTest {

    private val fastArgon2Spec = KdfSpec(
        algorithm = KdfAlgorithm.ARGON2ID,
        argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
        argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
        argon2Parallelism = 1,
    )

    @Test
    fun `100,000 SMS and 260 MiB MMS round-trip completes backup, SAF verification, and batched restore under -Xmx256m`(
        @TempDir tempDir: File,
    ) = runTest {
        val maxHeapBytes = Runtime.getRuntime().maxMemory()
        assertTrue(
            maxHeapBytes <= 268_435_456L,
            "Expected test JVM maxMemory <= 256 MiB (268435456 bytes), got $maxHeapBytes",
        )

        val smsCount = 100_000
        val mmsCount = 26
        val bytesPerMmsAttachment = 10L * 1024L * 1024L // 26 x 10 MiB = 260 MiB binary MMS attachments
        val expectedTotalMmsBytes = mmsCount * bytesPerMmsAttachment
        val nowEpochMs = 1_765_000_000_000L

        val safRoot = File(tempDir, "saf_large_mailbox")
        val stagingDir = File(tempDir, "restore_staging")
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3ALargeBackups"
        val safGateway = DirectoryBackedSafTreeGateway(safRoot).apply {
            grantPersistablePermission(safUri)
        }
        val logger = RedactingPrivacySafeLogger()
        val safStorage = SafBackupStorage(safGateway, logger)

        val passphrase = "100k-sms-260mb-mms-passphrase!".toCharArray()
        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()
        val hybridSetup = HybridBackupKeyCodec.generateAndWrapKeyPair(
            passphrase = passphrase.copyOf(),
            printableRecoveryKey = recoveryKey,
            kdfSpec = KdfSpec(),
        )

        val streamingRepo = object : BackupConfigRepository {
            private var safConfig: SafFolderConfig? = SafFolderConfig(
                treeUri = safUri,
                displayPath = "LargeBackups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            )
            private var driveStatus = DriveSyncStatus(enabled = false)
            private var schedule = BackupScheduleConfig(keepLastN = 3)
            private var publicKeysetBytes: ByteArray? = hybridSetup.publicKeysetBytes
            private var wrappedBundle: WrappedHybridPrivateKeyBundle? = hybridSetup.wrappedPrivateKeyBundle

            override fun getSafFolderConfig(): SafFolderConfig? = safConfig
            override fun updateSafFolderConfig(config: SafFolderConfig?) {
                safConfig = config
            }

            override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus
            override fun updateDriveSyncStatus(status: DriveSyncStatus) {
                driveStatus = status
            }

            override fun getScheduleConfig(): BackupScheduleConfig = schedule
            override fun updateScheduleConfig(config: BackupScheduleConfig) {
                schedule = config
            }

            override fun isHybridEncryptionConfigured(): Boolean =
                publicKeysetBytes != null && wrappedBundle != null

            override fun getHybridPublicKeysetBytes(): ByteArray? = publicKeysetBytes?.copyOf()
            override fun getWrappedPrivateKeyBundle(): WrappedHybridPrivateKeyBundle? = wrappedBundle
            override fun saveHybridBackupKeys(
                publicKeysetBytes: ByteArray,
                wrappedBundle: WrappedHybridPrivateKeyBundle,
            ) {
                this.publicKeysetBytes = publicKeysetBytes.copyOf()
                this.wrappedBundle = wrappedBundle
            }

            override fun getDriveAccessToken(): String? = null
            override fun saveDriveAccessToken(token: String?) = Unit
            override fun isUnmeteredWifiConnected(): Boolean = false
            override fun isNetworkAvailable(): Boolean = false
            override fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
                BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

            override fun collectBackupStreamSource(nowEpochMs: Long): BackupStreamSource = BackupStreamSource(
                metadata = BackupArchiveMetadata(
                    schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                    createdAtEpochMs = nowEpochMs,
                    appVersion = "2.0.0",
                ),
                smsMessages = (0 until smsCount).asSequence().map { idx ->
                    SmsMessageRecord(
                        address = if (idx % 2 == 0) "+919876543210" else "VM-HDFCBK-T",
                        timestampEpochMs = nowEpochMs - (smsCount - idx) * 1000L,
                        body = "Synthetic SMS message #$idx for bounded-heap v2 streaming verification",
                        isIncoming = idx % 3 != 0,
                        category = if (idx % 2 == 0) "Personal" else "Transactions",
                    )
                },
                mmsMessages = (0 until mmsCount).asSequence().map { idx ->
                    MmsMessageRecord(
                        messageId = "mms-large-$idx@carrier.example",
                        timestampEpochMs = nowEpochMs - (mmsCount - idx) * 60_000L,
                        messageBox = 1,
                        subject = "Photo attachment #$idx",
                        addresses = listOf(MmsAddressRoleRecord(type = 137, address = "+919876543210")),
                        parts = listOf(
                            MmsPartMetadataRecord(
                                partId = "mms-part-$idx",
                                contentType = "image/jpeg",
                                fileName = "photo_$idx.jpg",
                                byteSize = bytesPerMmsAttachment,
                                hasBinaryPayload = true,
                            ),
                        ),
                    )
                },
                mmsAttachmentParts = (0 until mmsCount).asSequence().map { idx ->
                    MmsAttachmentBinarySource(
                        partId = "mms-part-$idx",
                        contentType = "image/jpeg",
                        byteSize = bytesPerMmsAttachment,
                        openInputStream = { DeterministicByteStream(bytesPerMmsAttachment, seed = idx.toLong() + 1L) },
                    )
                },
            )
        }

        val noOpDriveClient = object : DriveSyncClient {
            override val isSupportedInFlavor: Boolean = false
            override suspend fun uploadEncryptedArchive(
                accessToken: String,
                scopeMode: com.mysmsapp.privatesms.core.model.DriveSyncScopeMode,
                fileName: String,
                archiveSizeBytes: Long,
                openArchiveStream: () -> InputStream,
                keepLastN: Int,
            ): DriveUploadOutcome = throw AssertionError("Drive sync disabled")
        }

        // Run full BackupOrchestrator + SafBackupStorage write + post-write SAF verification
        // using default production 64 MiB Argon2id inside the 256 MiB JVM heap!
        val orchestrator = BackupOrchestrator(
            configRepository = streamingRepo,
            safStorage = safStorage,
            driveSyncClient = noOpDriveClient,
            logger = logger,
            kdfSpec = KdfSpec(),
        )
        val report = orchestrator.runBackupNow(nowEpochMs)
        assertTrue(
            report.safResult.writtenEntry.sizeBytes > expectedTotalMmsBytes,
            "Encrypted archive size must exceed 260 MiB MMS attachment size",
        )

        // Verify written archive header & unlock via Slot 2 (256-bit Recovery Key)
        val writtenUri = report.safResult.writtenEntry.uriString
        val inspectedHeader = safStorage.openBackupStream(safUri, writtenUri).use {
            PsmsbakArchiveCodec.inspectHeader(it)
        }
        assertEquals(PsmsbakHeader.CURRENT_FORMAT_VERSION, inspectedHeader.formatVersion)
        assertEquals(PsmsbakHeader.CIPHER_TINK_AES256_GCM_HKDF_1MB, inspectedHeader.cipherAlgorithm)

        val recoveryVerify = safStorage.openBackupStream(safUri, writtenUri).use { stream ->
            PsmsbakArchiveCodec.verifyArchiveStream(
                inputStream = stream,
                credential = BackupUnlockCredential.RecoveryKey(recoveryKey),
                expectedPlaintextSha256Hex = report.safResult.verifiedPayloadSha256,
            )
        }
        assertEquals(UnlockSlot.RECOVERY_KEY_SLOT_2, recoveryVerify.unlockedSlot)

        // Perform full batched restore from SAF stream using a bounded-memory streaming store
        val streamingRestoreStore = CountingStreamingRestoreStore()
        val restoreManager = BackupRestoreManager(
            store = streamingRestoreStore,
            logger = logger,
            smsBatchSize = 500,
            mmsBatchSize = 10,
        )
        val outcome = restoreManager.restoreFromArchiveStream(
            openArchiveStream = { safStorage.openBackupStream(safUri, writtenUri) },
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey),
            stagingDirectory = stagingDir,
            conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
            expectedPlaintextSha256Hex = report.safResult.verifiedPayloadSha256,
        )

        assertTrue(outcome is RestoreOutcome.Completed)
        val summary = (outcome as RestoreOutcome.Completed).summary
        assertEquals(smsCount, summary.totalInArchive)
        assertEquals(smsCount, summary.messagesInserted)
        assertEquals(mmsCount, summary.mmsMessagesInserted)
        assertEquals(mmsCount, summary.mmsAttachmentsRestored)
        assertEquals(smsCount, streamingRestoreStore.smsCount.get())
        assertEquals(mmsCount, streamingRestoreStore.mmsCount.get())
        assertEquals(expectedTotalMmsBytes, streamingRestoreStore.totalAttachmentBytes.get())
        assertTrue(stagingDir.listFiles().isNullOrEmpty(), "Staging file must be zero-wiped and deleted")
    }

    @Test
    fun `Truncated streams and bit flips fail pre-verified staging before any store mutations`(
        @TempDir tempDir: File,
    ) {
        val archiveFile = File(tempDir, "multi-segment.psmsbak")
        val stagingDir = File(tempDir, "staging")
        val passphrase = "integrity-test-passphrase".toCharArray()
        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()

        // 3.5 MiB binary attachment spans 4 distinct 1 MiB Tink AES256_GCM_HKDF_1MB segments.
        val attachmentSize = 3L * 1024L * 1024L + 512L * 1024L
        FileOutputStream(archiveFile).use { fos ->
            PsmsbakArchiveCodec.encryptArchiveStream(
                source = BackupStreamSource(
                    metadata = BackupArchiveMetadata(createdAtEpochMs = 1_765_000_000_000L),
                    smsMessages = sequenceOf(
                        SmsMessageRecord(
                            address = "+919876543210",
                            timestampEpochMs = 1_765_000_000_000L,
                            body = "Must never be restored on corrupted archive",
                        ),
                    ),
                    mmsAttachmentParts = sequenceOf(
                        MmsAttachmentBinarySource(
                            partId = "part-1",
                            contentType = "application/octet-stream",
                            byteSize = attachmentSize,
                            openInputStream = { DeterministicByteStream(attachmentSize, seed = 99L) },
                        ),
                    ),
                ),
                outputStream = fos,
                passphrase = passphrase,
                printableRecoveryKey = recoveryKey,
                kdfSpec = fastArgon2Spec,
            )
        }

        val fullLength = archiveFile.length()
        val cutLengths = listOf(8L, 64L, 2L * 1024L * 1024L + 100_000L, fullLength - 1L)
        val store = CountingStreamingRestoreStore()
        val restoreManager = BackupRestoreManager(store, RedactingPrivacySafeLogger())

        for (cut in cutLengths) {
            val truncated = File(tempDir, "truncated-$cut.psmsbak")
            archiveFile.copyTo(truncated, overwrite = true)
            RandomAccessFile(truncated, "rw").use { it.setLength(cut) }

            assertThrows(Exception::class.java) {
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { FileInputStream(truncated) },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    stagingDirectory = stagingDir,
                )
            }
            assertEquals(0, store.smsCount.get(), "Zero rows may be written on truncation at $cut")
            assertTrue(stagingDir.listFiles().isNullOrEmpty(), "Staging dir must be empty after failure")
        }

        // Bit flips in header, first segment, and final segment GCM tag
        val flipOffsets = listOf(20L, 1024L, fullLength - 8L)
        for (offset in flipOffsets) {
            val corrupted = File(tempDir, "bitflip-$offset.psmsbak")
            archiveFile.copyTo(corrupted, overwrite = true)
            RandomAccessFile(corrupted, "rw").use { raf ->
                raf.seek(offset)
                val b = raf.readByte().toInt()
                raf.seek(offset)
                raf.writeByte(b xor 0x01)
            }

            assertThrows(Exception::class.java) {
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { FileInputStream(corrupted) },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    stagingDirectory = stagingDir,
                )
            }
            assertEquals(0, store.smsCount.get(), "Zero rows may be written on bit flip at $offset")
            assertTrue(stagingDir.listFiles().isNullOrEmpty(), "Staging dir must be empty after failure")
        }
    }

    private class CountingStreamingRestoreStore : SmsRestoreStore {
        val smsCount = AtomicInteger(0)
        val mmsCount = AtomicInteger(0)
        val totalAttachmentBytes = AtomicLong(0L)

        override fun currentMessages(): List<SmsMessageRecord> = emptyList()
        override fun replaceAllMessages(messages: List<SmsMessageRecord>) {}
        override fun currentSenderRules(): List<SenderRuleRecord> = emptyList()
        override fun replaceSenderRules(rules: List<SenderRuleRecord>) {}
        override fun currentReminders(): List<ReminderRecord> = emptyList()
        override fun replaceReminders(reminders: List<ReminderRecord>) {}
        override fun currentFinanceTransactions(): List<FinanceTransactionRecord> = emptyList()
        override fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) {}

        override fun isSmsStoreEmpty(): Boolean = smsCount.get() == 0

        override fun mergeSmsBatch(
            batch: List<SmsMessageRecord>,
            conflictPolicy: ConflictResolutionPolicy,
        ): SmsBatchMergeStats {
            smsCount.addAndGet(batch.size)
            return SmsBatchMergeStats(inserted = batch.size)
        }

        override fun mergeMmsBatch(batch: List<MmsMessageRecord>): MmsBatchMergeStats {
            mmsCount.addAndGet(batch.size)
            return MmsBatchMergeStats(inserted = batch.size)
        }

        override fun writeMmsAttachmentPart(partHeader: MmsPartBinaryHeader, dataStream: InputStream) {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(65_536)
            var count = 0L
            while (true) {
                val read = dataStream.read(buf)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buf, 0, read)
                count += read
            }
            assertEquals(partHeader.byteSize, count)
            totalAttachmentBytes.addAndGet(count)
        }
    }

    private class DeterministicByteStream(
        private val totalBytes: Long,
        private val seed: Long,
    ) : InputStream() {
        private var position: Long = 0L

        override fun read(): Int {
            if (position >= totalBytes) return -1
            val pos = position++
            val mixed = ((pos + seed) xor (pos ushr 17) xor (pos * 0x5DEECE66DL ushr 24)).toInt()
            return mixed and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (position >= totalBytes) return -1
            val toGenerate = min(len.toLong(), totalBytes - position).toInt()
            var pos = position
            for (i in 0 until toGenerate) {
                val mixed = ((pos + seed) xor (pos ushr 17) xor (pos * 0x5DEECE66DL ushr 24)).toInt()
                b[off + i] = mixed.toByte()
                pos++
            }
            position = pos
            return toGenerate
        }
    }
}
