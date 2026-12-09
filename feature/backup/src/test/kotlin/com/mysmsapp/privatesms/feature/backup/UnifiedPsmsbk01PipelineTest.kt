package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupEnvelopeHeader
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KdfAlgorithm
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.RecoveryKeyGenerator
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.archive.BackupContentSource
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.BatchMergeCounts
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.min

class UnifiedPsmsbk01PipelineTest {

    private val fastArgon2 = Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
        iterations = Argon2idConfig.MIN_ITERATIONS,
        parallelism = 1,
    )

    @Test
    fun `100,000 SMS records and 260 MiB of MMS binary parts back up, verify, and restore under -Xmx256m`(
        @TempDir tempDir: File,
    ) {
        val maxHeapBytes = Runtime.getRuntime().maxMemory()
        assertTrue(
            maxHeapBytes <= 268_435_456L,
            "Expected test JVM maxMemory <= 256 MiB (268435456 bytes), got $maxHeapBytes",
        )

        val smsCount = 100_000
        val mmsPartCount = 26
        val mmsPartSizeBytes = 10L * 1024L * 1024L // 26 * 10 MiB = 260 MiB
        val expectedPartDigests = HashMap<String, String>(mmsPartCount)
        for (i in 1..mmsPartCount) {
            val partId = "part-$i"
            expectedPartDigests[partId] = sha256OfDeterministicStream(seed = i, length = mmsPartSizeBytes)
        }

        val safRoot = File(tempDir, "saf-260mb")
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val safGateway = DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(safUri) }
        val logger = RedactingPrivacySafeLogger()
        val safStorage = SafBackupStorage(safGateway, logger)

        val passphrase = "100k-sms-260mb-mms-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate().printableCode
        val nowEpochMs = 1_765_000_000_000L

        val contentSource = object : BackupContentSource {
            override val createdAtEpochMs: Long = nowEpochMs
            override fun smsRecords(): Sequence<SmsMessageRecord> = (1..smsCount).asSequence().map { idx ->
                SmsMessageRecord(
                    address = if (idx % 2 == 0) "+919876543210" else "VM-HDFCBK-T",
                    timestampEpochMs = nowEpochMs - (smsCount - idx) * 1000L,
                    body = "Synthetic SMS message #$idx for 100k streaming benchmark",
                    isIncoming = idx % 3 != 0,
                    category = if (idx % 2 == 0) "Personal" else "Transactions",
                )
            }

            override fun mmsRecords(): Sequence<MmsMessageRecord> = (1..mmsPartCount).asSequence().map { i ->
                val partId = "part-$i"
                MmsMessageRecord(
                    messageId = "<mms-$i@privatesms.local>",
                    timestampEpochMs = nowEpochMs - i * 60_000L,
                    messageBox = MmsMessageRecord.MESSAGE_BOX_INBOX,
                    subject = "Photo attachment #$i",
                    addresses = listOf(
                        MmsAddressRecord(MmsAddressRecord.TYPE_FROM, "+91 98765 43210"),
                        MmsAddressRecord(MmsAddressRecord.TYPE_TO, "+91 91234 56789"),
                    ),
                    parts = listOf(
                        MmsPartRecord(
                            partId = partId,
                            seq = 0,
                            contentType = "image/jpeg",
                            fileName = "photo_$i.jpg",
                            byteSize = mmsPartSizeBytes,
                            payloadSha256Hex = expectedPartDigests.getValue(partId),
                            archiveEntryPath = "parts/$partId",
                        ),
                    ),
                )
            }

            override fun openMmsPartStream(partId: String): InputStream? {
                val idx = partId.removePrefix("part-").toIntOrNull() ?: return null
                return DeterministicPartInputStream(seed = idx, totalBytes = mmsPartSizeBytes)
            }
        }

        val repo = StreamingTestConfigRepository(
            safFolderConfig = SafFolderConfig(
                treeUri = safUri,
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            contentSource = contentSource,
        )

        val noOpDriveClient = object : DriveSyncClient {
            override val isSupportedInFlavor: Boolean = false
            override suspend fun uploadEncryptedArchive(
                accessToken: String,
                scopeMode: DriveSyncScopeMode,
                fileName: String,
                archiveStore: BackupArtifactStore,
                archiveSizeBytes: Long,
                keepLastN: Int,
            ): DriveUploadOutcome = throw AssertionError("Drive sync disabled")
        }

        val orchestrator = BackupOrchestrator(
            configRepository = repo,
            safStorage = safStorage,
            driveSyncClient = noOpDriveClient,
            logger = logger,
            streamingEngine = StreamingBackupEngine(allowCloudBackup = false),
            argon2Config = fastArgon2,
        )

        val report = runBlocking { orchestrator.runBackupNow(nowEpochMs) }
        assertTrue(
            report.safResult.writtenEntry.sizeBytes > 260L * 1024L * 1024L,
            "Written encrypted archive must exceed 260 MiB, got ${report.safResult.writtenEntry.sizeBytes}",
        )

        // Verify PSMSBK01 header directly from SAF stream
        val writtenStore = safStorage.openBackupStore(safUri, report.safResult.writtenEntry.uriString)
        writtenStore.openInputStream().use { input ->
            val header = BackupEnvelopeHeader.readFrom(input)
            assertEquals(BackupEnvelopeHeader.CURRENT_FORMAT_VERSION, header.formatVersion)
        }

        // Restore using bounded-memory streaming store (verifies all 100,000 SMS + 26 MMS + 260 MiB parts)
        val countingStore = BoundedMemoryCountingRestoreStore()
        val stagingDir = File(tempDir, "restore-staging")
        val restoreManager = BackupRestoreManager(
            store = countingStore,
            logger = logger,
            streamingEngine = StreamingBackupEngine(allowCloudBackup = false),
            stagingDirectory = stagingDir,
        )

        val outcome = restoreManager.restoreFromStore(
            sourceStore = writtenStore,
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey),
        ) as RestoreOutcome.Completed

        assertEquals(smsCount, outcome.summary.messagesInserted)
        assertEquals(mmsPartCount, outcome.summary.mmsInserted)
        assertEquals(mmsPartCount, outcome.summary.mmsPartsRestored)
        assertEquals(smsCount, countingStore.totalSmsInserted)
        assertEquals(mmsPartCount, countingStore.totalMmsInserted)
        assertEquals(expectedPartDigests, countingStore.restoredPartDigests)
        assertTrue(stagingDir.listFiles().isNullOrEmpty(), "Staging files must be zero-wiped and deleted")
    }

    @Test
    fun `BackupRestoreManager restores PSMSBK01 with MMS attachments and address roles and legacy PSMSBAK1 with conflict confirmation`(
        @TempDir tempDir: File,
    ) {
        val logger = RedactingPrivacySafeLogger()
        val passphrase = "mms-and-legacy-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate().printableCode
        val nowEpochMs = 1_765_100_000_000L

        val jpegBytes = ByteArray(16_384) { (it * 13 + 7).toByte() }
        val jpegSha256 = sha256Hex(jpegBytes)
        val mmsRecord = MmsMessageRecord(
            messageId = "<group-mms-1@carrier.in>",
            timestampEpochMs = nowEpochMs,
            messageBox = MmsMessageRecord.MESSAGE_BOX_INBOX,
            subject = "Family Dinner",
            addresses = listOf(
                MmsAddressRecord(MmsAddressRecord.TYPE_FROM, "+91 98765-43210"),
                MmsAddressRecord(MmsAddressRecord.TYPE_TO, "+91 91234-56789"),
                MmsAddressRecord(MmsAddressRecord.TYPE_CC, "+91 99887-76655"),
            ),
            parts = listOf(
                MmsPartRecord(
                    partId = "jpeg-1",
                    seq = 0,
                    contentType = "image/jpeg",
                    fileName = "dinner.jpg",
                    byteSize = jpegBytes.size.toLong(),
                    payloadSha256Hex = jpegSha256,
                    archiveEntryPath = "parts/jpeg-1",
                ),
            ),
            providerMessageId = 777L,
        )
        val smsRecord = SmsMessageRecord(
            address = "+91 98765-43210",
            timestampEpochMs = nowEpochMs - 5_000L,
            body = "See you at 8 PM!",
            providerMessageId = 501L,
        )
        val payload = BackupPayload(
            createdAtEpochMs = nowEpochMs,
            messages = listOf(smsRecord),
            mmsMessages = listOf(mmsRecord),
            senderRules = listOf(SenderRuleRecord("HDFCBK", "Transactions", nowEpochMs)),
            reminders = listOf(ReminderRecord("rem-1", "Pay bill", nowEpochMs + 86_400_000L)),
            financeTransactions = listOf(
                FinanceTransactionRecord(
                    id = "fin-1",
                    institution = "HDFC",
                    isCredit = false,
                    amountMinorUnits = 50_000L,
                    maskedAccountLast4 = "4321",
                    timestampEpochMs = nowEpochMs,
                    sourceMessageFingerprint = MessageDeduplicator.messageFingerprint(smsRecord),
                ),
            ),
            settings = mapOf("theme" to "dark"),
        )

        val psmsbk01File = File(tempDir, "mms-backup.psmsbak")
        val psmsbk01Store = LocalFileBackupStore(psmsbk01File)
        val engine = StreamingBackupEngine(allowCloudBackup = false)
        engine.createAndVerifyBackup(
            destinationStore = psmsbk01Store,
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.parse(recoveryKey),
            argon2Config = fastArgon2,
            createdAtEpochMillis = nowEpochMs,
        ) { out ->
            com.mysmsapp.privatesms.feature.backup.archive.StreamingBackupArchiveWriter.writeTo(
                out,
                BackupContentSource.fromPayload(payload) { partId ->
                    if (partId == "jpeg-1") ByteArrayInputStream(jpegBytes) else null
                },
            )
        }

        // Restore PSMSBK01 into a store with a pre-existing MMS duplicate (different phone formatting) -> deduplicated via RestoreFingerprinter!
        val existingDuplicateMms = mmsRecord.copy(
            addresses = listOf(
                MmsAddressRecord(MmsAddressRecord.TYPE_CC, "9988776655"),
                MmsAddressRecord(MmsAddressRecord.TYPE_FROM, "9876543210"),
                MmsAddressRecord(MmsAddressRecord.TYPE_TO, "9123456789"),
            ),
        )
        val targetStore = InMemorySmsRestoreStore(initialMmsMessages = listOf(existingDuplicateMms))
        val restoreManager = BackupRestoreManager(
            store = targetStore,
            logger = logger,
            streamingEngine = engine,
            stagingDirectory = File(tempDir, "staging-mms"),
        )

        val psmsbk01Outcome = restoreManager.restoreFromStore(
            sourceStore = psmsbk01Store,
            credential = BackupUnlockCredential.Passphrase(passphrase),
        ) as RestoreOutcome.Completed

        assertEquals(1, psmsbk01Outcome.summary.messagesInserted)
        assertEquals(0, psmsbk01Outcome.summary.mmsInserted)
        assertEquals(1, psmsbk01Outcome.summary.mmsDuplicatesSkipped)
        assertEquals(1, psmsbk01Outcome.summary.mmsPartsRestored)
        assertEquals(1, psmsbk01Outcome.summary.rulesMerged)
        assertEquals(1, psmsbk01Outcome.summary.remindersMerged)
        assertEquals(1, psmsbk01Outcome.summary.financeRecordsMerged)
        assertArrayEquals(jpegBytes, targetStore.storedPartBytes("jpeg-1"))
        assertEquals("dark", targetStore.currentSettings()["theme"])

        // Also restore into empty store to verify MMS insertion & address roles preserved
        val emptyStore = InMemorySmsRestoreStore()
        val emptyRestoreManager = BackupRestoreManager(
            store = emptyStore,
            logger = logger,
            streamingEngine = engine,
            stagingDirectory = File(tempDir, "staging-empty"),
        )
        val freshOutcome = emptyRestoreManager.restoreFromStore(
            sourceStore = psmsbk01Store,
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey),
        ) as RestoreOutcome.Completed
        assertEquals(1, freshOutcome.summary.mmsInserted)
        assertEquals(3, emptyStore.currentMmsMessages().single().addresses.size)
        assertArrayEquals(jpegBytes, emptyStore.storedPartBytes("jpeg-1"))

        // Verify legacy PSMSBAK1 archive still restores transparently with conflict confirmation preserved
        @Suppress("DEPRECATION")
        val legacyBytes = PsmsbakArchiveCodec.encryptArchive(
            payload = BackupPayload(
                createdAtEpochMs = nowEpochMs,
                messages = listOf(smsRecord.copy(body = "Legacy archive updated body")),
            ),
            passphrase = passphrase,
            printableRecoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey(),
            kdfSpec = KdfSpec(
                algorithm = KdfAlgorithm.ARGON2ID,
                argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
                argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
                argon2Parallelism = 1,
            ),
        )
        val legacyConflict = emptyRestoreManager.restoreFromArchiveBytes(
            archiveBytes = legacyBytes,
            credential = BackupUnlockCredential.Passphrase(passphrase),
            conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
        )
        assertTrue(legacyConflict is RestoreOutcome.ConfirmationRequired)
        assertEquals(1, (legacyConflict as RestoreOutcome.ConfirmationRequired).conflictingMessageCount)

        val legacyOverwrite = emptyRestoreManager.restoreFromArchiveBytes(
            archiveBytes = legacyBytes,
            credential = BackupUnlockCredential.Passphrase(passphrase),
            conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
        ) as RestoreOutcome.Completed
        assertEquals(1, legacyOverwrite.summary.conflictsOverwritten)
        assertEquals("Legacy archive updated body", emptyStore.currentMessages().single().body)
    }

    private class StreamingTestConfigRepository(
        private var safFolderConfig: SafFolderConfig?,
        private val passphrase: CharArray,
        private val recoveryKey: String,
        private val contentSource: BackupContentSource,
    ) : BackupConfigRepository {
        private var driveStatus = DriveSyncStatus(enabled = false)
        private var schedule = BackupScheduleConfig(keepLastN = 5)
        override fun getSafFolderConfig(): SafFolderConfig? = safFolderConfig
        override fun updateSafFolderConfig(config: SafFolderConfig?) { safFolderConfig = config }
        override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus
        override fun updateDriveSyncStatus(status: DriveSyncStatus) { driveStatus = status }
        override fun getScheduleConfig(): BackupScheduleConfig = schedule
        override fun updateScheduleConfig(config: BackupScheduleConfig) { schedule = config }
        override fun getPassphraseChars(): CharArray = passphrase.copyOf()
        override fun getPrintableRecoveryKey(): String = recoveryKey
        override fun getDriveAccessToken(): String? = null
        override fun isUnmeteredWifiConnected(): Boolean = false
        override fun isNetworkAvailable(): Boolean = false
        override fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
            BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())
        override fun openBackupContentSource(nowEpochMs: Long): BackupContentSource = contentSource
    }

    /**
     * Bounded-memory restore store that verifies every SMS/MMS batch via `MessageDeduplicator`
     * and hashes every streamed MMS binary part without retaining 100k objects or 260 MiB in RAM.
     */
    private class BoundedMemoryCountingRestoreStore : SmsRestoreStore {
        var totalSmsInserted: Int = 0
        var totalMmsInserted: Int = 0
        val restoredPartDigests = HashMap<String, String>()

        override fun currentMessages(): List<SmsMessageRecord> = emptyList()
        override fun replaceAllMessages(messages: List<SmsMessageRecord>) {}
        override fun currentSenderRules(): List<SenderRuleRecord> = emptyList()
        override fun replaceSenderRules(rules: List<SenderRuleRecord>) {}
        override fun currentReminders(): List<ReminderRecord> = emptyList()
        override fun replaceReminders(reminders: List<ReminderRecord>) {}
        override fun currentFinanceTransactions(): List<FinanceTransactionRecord> = emptyList()
        override fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) {}

        override fun countSmsConflicts(batch: List<SmsMessageRecord>): Int = 0
        override fun countMmsConflicts(batch: List<MmsMessageRecord>): Int = 0

        override fun mergeSmsBatch(
            batch: List<SmsMessageRecord>,
            conflictPolicy: ConflictResolutionPolicy,
        ): BatchMergeCounts {
            for (record in batch) {
                // Exercise canonical RestoreFingerprinter on every single SMS record.
                MessageDeduplicator.messageFingerprint(record)
            }
            totalSmsInserted += batch.size
            return BatchMergeCounts(inserted = batch.size)
        }

        override fun mergeMmsBatch(
            batch: List<MmsMessageRecord>,
            conflictPolicy: ConflictResolutionPolicy,
        ): BatchMergeCounts {
            for (record in batch) {
                MessageDeduplicator.mmsFingerprint(record)
            }
            totalMmsInserted += batch.size
            return BatchMergeCounts(inserted = batch.size)
        }

        override fun storeMmsPartPayload(partId: String, contentStream: InputStream): Long {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(65_536)
            var total = 0L
            while (true) {
                val read = contentStream.read(buf)
                if (read < 0) break
                if (read > 0) {
                    digest.update(buf, 0, read)
                    total += read
                }
            }
            restoredPartDigests[partId] = digest.digest().joinToString("") { "%02x".format(it) }
            return total
        }
    }

    private class DeterministicPartInputStream(
        private val seed: Int,
        private val totalBytes: Long,
    ) : InputStream() {
        private var pos = 0L
        override fun read(): Int {
            if (pos >= totalBytes) return -1
            val v = ((pos * 31L + seed * 17L) and 0xFF).toInt()
            pos++
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (pos >= totalBytes) return -1
            val count = min(len.toLong(), totalBytes - pos).toInt()
            val fill = ((seed * 37 + (pos ushr 16).toInt()) and 0xFF).toByte()
            java.util.Arrays.fill(b, off, off + count, fill)
            pos += count
            return count
        }
    }

    private fun sha256OfDeterministicStream(seed: Int, length: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65_536)
        DeterministicPartInputStream(seed, length).use { input ->
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
