package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex
import com.mysmsapp.privatesms.feature.backup.worker.hashAndEnsureSidecarBlobEncrypted
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes

class WaveN1159SinglePassMmsHashBackupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Test
    fun standardMmsAttachments_smallAndLarge_openStreamOnceOnInitialBackup_andRestoreIdentically() =
        runTest(timeout = 2.minutes) {
            val safRoot = tempFolder.newFolder("saf_n1159_standard")
            val smallBytes = ByteArray(48 * 1024) { idx -> ((idx * 19 + 5) and 0xFF).toByte() }
            // > 1 MiB so it exceeds the 512 KiB in-memory threshold and spills to an encrypted temp file
            val largeBytes = ByteArray(1_300_000) { idx -> ((idx * 29 + 11) and 0xFF).toByte() }
            val smallSha = PartPayloadHasher.sha256Hex(smallBytes)
            val largeSha = PartPayloadHasher.sha256Hex(largeBytes)

            val smallOpens = AtomicInteger(0)
            val largeOpens = AtomicInteger(0)
            val duplicatePartOpens = AtomicInteger(0)

            val harness =
                createCountingBackupHarness(
                    safRoot = safRoot,
                    passphraseText = "wave-n1159-single-pass!",
                    keepLastN = 3,
                    argon2Config = fastArgon2,
                ) { now ->
                    object : StreamingBackupDataSource {
                        override val createdAtEpochMs: Long = now

                        override fun smsMessages(): Flow<SmsMessageRecord> = emptyFlow()

                        override fun mmsMessages(): Flow<MmsMessageBackupSource> =
                            flowOf(
                                MmsMessageBackupSource(
                                    timestampEpochMs = now - 2_000L,
                                    messageBox = 1,
                                    messageId = "mms-n1159-1",
                                    subject = "Small + Large + Intra-backup duplicate",
                                    addresses = listOf(MmsAddressRecord(type = 137, address = "+15550001159")),
                                    parts =
                                        listOf(
                                            MmsPartBackupSource(
                                                seq = 0,
                                                contentType = "image/jpeg",
                                                fileName = "small.jpg",
                                                openBinaryStream = {
                                                    smallOpens.incrementAndGet()
                                                    ByteArrayInputStream(smallBytes)
                                                },
                                            ),
                                            MmsPartBackupSource(
                                                seq = 1,
                                                contentType = "video/mp4",
                                                fileName = "large.mp4",
                                                openBinaryStream = {
                                                    largeOpens.incrementAndGet()
                                                    ByteArrayInputStream(largeBytes)
                                                },
                                            ),
                                            MmsPartBackupSource(
                                                seq = 2,
                                                contentType = "image/jpeg",
                                                fileName = "small_copy.jpg",
                                                openBinaryStream = {
                                                    duplicatePartOpens.incrementAndGet()
                                                    ByteArrayInputStream(smallBytes)
                                                },
                                            ),
                                        ),
                                ),
                            )
                    }
                }

            // Initial backup: each unique part must open its source stream EXACTLY ONCE (not twice!)
            val firstReport = harness.orchestrator.runBackupNow(1_767_000_000_000L)
            assertEquals(2, firstReport.newBlobsEncrypted)
            assertEquals(0, firstReport.existingBlobsSkipped)
            assertEquals(2, harness.safStorage.listBlobs(harness.treeUri).size)
            assertEquals("Small MMS part must be opened exactly once", 1, smallOpens.get())
            assertEquals("Large MMS part must be opened exactly once", 1, largeOpens.get())
            assertEquals("Intra-backup duplicate part must be opened once for hashing", 1, duplicatePartOpens.get())

            // Second consecutive backup: deduplicated blobs must be skipped without re-writing
            val secondReport = harness.orchestrator.runBackupNow(1_767_000_060_000L)
            assertEquals(0, secondReport.newBlobsEncrypted)
            assertEquals(2, secondReport.existingBlobsSkipped)
            assertEquals(2, harness.safStorage.listBlobs(harness.treeUri).size)
            assertEquals(2, smallOpens.get())
            assertEquals(2, largeOpens.get())

            // Restore from backup and verify decrypted payloads match byte-for-byte
            val restoreStore = InMemorySmsRestoreStore()
            val restoreManager = BackupRestoreManager(restoreStore, harness.logger)
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = {
                        harness.safStorage.openBackupStream(harness.treeUri, firstReport.safResult.writtenEntry.uriString)
                    },
                    credential = BackupUnlockCredential.Passphrase(harness.passphrase),
                    blobSource = SafSidecarBlobSource(harness.safStorage, harness.treeUri),
                    stagingDirectory = tempFolder.newFolder("restore_n1159"),
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.summary.mmsMessagesInserted)
            assertEquals(2, outcome.summary.attachmentsRestored)
            assertEquals(0, outcome.summary.missingAttachments)
            assertArrayEquals(smallBytes, restoreStore.restoredAttachmentBytes(smallSha))
            assertArrayEquals(largeBytes, restoreStore.restoredAttachmentBytes(largeSha))
        }

    @Test
    fun vaultTrashMmsParts_uncachedOpensOnce_andCachedSkipsOpenOnDedup() =
        runTest(timeout = 2.minutes) {
            val safRoot = tempFolder.newFolder("saf_n1159_vault")
            val uncachedVaultBytes = ByteArray(700 * 1024) { idx -> ((idx * 7 + 3) and 0xFF).toByte() }
            val cachedVaultBytes = ByteArray(24 * 1024) { idx -> ((idx * 17 + 9) and 0xFF).toByte() }
            val uncachedSha = PartPayloadHasher.sha256Hex(uncachedVaultBytes)
            val cachedSha = PartPayloadHasher.sha256Hex(cachedVaultBytes)

            val uncachedOpens = AtomicInteger(0)
            val cachedOpens = AtomicInteger(0)

            val harness =
                createCountingBackupHarness(
                    safRoot = safRoot,
                    passphraseText = "wave-n1159-vault-single!",
                    keepLastN = 3,
                    argon2Config = fastArgon2,
                ) { now ->
                    object : StreamingBackupDataSource {
                        override val createdAtEpochMs: Long = now

                        override fun smsMessages(): Flow<SmsMessageRecord> = emptyFlow()

                        override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> =
                            flowOf(
                                VaultTrashMmsBackupSource(
                                    originalMessageMetaId = 42L,
                                    threadId = 7L,
                                    address = "+15550009999",
                                    storageState = "VAULT_OWNED",
                                    timestampMillis = now - 5_000L,
                                    createdAtMillis = now - 5_000L,
                                    updatedAtMillis = now - 5_000L,
                                    pdu = ArchivedMmsPduRecord(msgBox = 1, dateSeconds = (now - 5_000L) / 1000L),
                                    parts =
                                        listOf(
                                            VaultTrashMmsPartBackupSource(
                                                seqOrder = 0,
                                                seq = 0,
                                                contentType = "image/png",
                                                fileName = "uncached_vault.png",
                                                expectedPlaintextSha256 = null,
                                                expectedPlaintextByteSize = null,
                                                openBinaryStream = {
                                                    uncachedOpens.incrementAndGet()
                                                    ByteArrayInputStream(uncachedVaultBytes)
                                                },
                                            ),
                                            VaultTrashMmsPartBackupSource(
                                                seqOrder = 1,
                                                seq = 1,
                                                contentType = "image/jpeg",
                                                fileName = "cached_vault.jpg",
                                                expectedPlaintextSha256 = cachedSha,
                                                expectedPlaintextByteSize = cachedVaultBytes.size.toLong(),
                                                openBinaryStream = {
                                                    cachedOpens.incrementAndGet()
                                                    ByteArrayInputStream(cachedVaultBytes)
                                                },
                                            ),
                                        ),
                                ),
                            )
                    }
                }

            val firstReport = harness.orchestrator.runBackupNow(1_767_010_000_000L)
            assertEquals(2, firstReport.newBlobsEncrypted)
            assertEquals(0, firstReport.existingBlobsSkipped)
            assertEquals("Uncached vault part must be opened exactly once", 1, uncachedOpens.get())
            assertEquals("Cached vault part must be opened once on initial encryption", 1, cachedOpens.get())

            // Second backup: cached vault part must NOT open its stream at all (0 additional opens!)
            val secondReport = harness.orchestrator.runBackupNow(1_767_010_060_000L)
            assertEquals(0, secondReport.newBlobsEncrypted)
            assertEquals(2, secondReport.existingBlobsSkipped)
            assertEquals(2, uncachedOpens.get())
            assertEquals("Cached vault part should skip stream open on dedup hit", 1, cachedOpens.get())

            val restoreStore = InMemorySmsRestoreStore()
            val restoreManager = BackupRestoreManager(restoreStore, harness.logger)
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = {
                        harness.safStorage.openBackupStream(harness.treeUri, firstReport.safResult.writtenEntry.uriString)
                    },
                    credential = BackupUnlockCredential.Passphrase(harness.passphrase),
                    blobSource = SafSidecarBlobSource(harness.safStorage, harness.treeUri),
                    stagingDirectory = tempFolder.newFolder("restore_n1159_vault"),
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.summary.vaultItemsRestored)
            assertEquals(2, outcome.summary.attachmentsRestored)
            assertEquals(0, outcome.summary.missingAttachments)
            assertArrayEquals(uncachedVaultBytes, restoreStore.restoredAttachmentBytes(uncachedSha))
            assertArrayEquals(cachedVaultBytes, restoreStore.restoredAttachmentBytes(cachedSha))
        }

    @Test
    fun hashAndEnsureSidecarBlobEncrypted_cleansUpSpilledTempFileWhenBlobWriteFails() {
        val stagingDir = tempFolder.newFolder("stage_write_failure")
        val payload = ByteArray(128 * 1024) { idx -> ((idx * 3 + 1) and 0xFF).toByte() }
        val openCount = AtomicInteger(0)
        val failingBlobIndex =
            object : SafBlobIndex {
                override fun contains(sha256Hex: String): Boolean = false

                override fun listBlobs(): Set<String> = emptySet()

                override fun openInputStream(sha256Hex: String): InputStream = throw UnsupportedOperationException()

                override fun writeBlobStream(
                    sha256Hex: String,
                    writer: (OutputStream) -> Unit,
                ): Long = throw IOException("Simulated SAF write failure")

                override fun deleteBlob(sha256Hex: String): Boolean = false
            }

        assertThrows(IOException::class.java) {
            hashAndEnsureSidecarBlobEncrypted(
                contentType = "image/jpeg",
                openPlaintextStream = {
                    openCount.incrementAndGet()
                    ByteArrayInputStream(payload)
                },
                blobIndex = failingBlobIndex,
                existingBlobRefs = emptyMap(),
                referencedBlobTable = LinkedHashMap<String, SidecarBlobReference>(),
                backupId = UUID.randomUUID(),
                inMemoryStageLimitBytes = 32 * 1024,
                stagingDirectory = stagingDir,
            )
        }

        assertEquals(1, openCount.get())
        assertTrue(
            "Spilled temp file must be cleaned up when blobIndex.writeBlobStream fails",
            stagingDir.listFiles().isNullOrEmpty(),
        )
    }
}
