package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential

class BackupArchiveNdjsonCodecTest {
    private val fastArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = 2,
            parallelism = 1,
        )

    @Test
    fun `round-trips valid NDJSON records across LF, CRLF, blank lines, and EOF without trailing newline`() =
        runTest {
            val blobSha = "b".repeat(64)
            val expectedRecords = buildSampleRecords(blobSha)
            val encodedLines = expectedRecords.map { encodeSingleLine(it) }
            val mixedStreamBytes =
                (
                    "\n" +
                        encodedLines[0] + "\n" +
                        "\r\n" +
                        encodedLines[1] + "\r\n" +
                        "   \t  \n" +
                        encodedLines[2] + "\n" +
                        encodedLines[3] + "\r\n" +
                        encodedLines[4] // trailing line at EOF without newline
                ).toByteArray(StandardCharsets.UTF_8)

            val syncRecords = mutableListOf<NdjsonArchiveRecord>()
            BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(mixedStreamBytes)) { syncRecords.add(it) }
            assertEquals(expectedRecords, syncRecords)

            val suspendRecords = mutableListOf<NdjsonArchiveRecord>()
            BackupArchiveNdjsonCodec.forEachRecordSuspend(ByteArrayInputStream(mixedStreamBytes)) { suspendRecords.add(it) }
            assertEquals(expectedRecords, suspendRecords)

            val extracted = BackupArchiveNdjsonCodec.extractManifestBlobs(ByteArrayInputStream(mixedStreamBytes))
            val expectedBlobRef = expectedRecords.filterIsInstance<NdjsonArchiveRecord.BlobRef>().single().record
            assertEquals(setOf(blobSha), extracted.referencedBlobShas)
            assertEquals(expectedBlobRef, extracted.blobReferencesBySha[blobSha])

            // Empty stream yields zero records.
            val emptyRecords = mutableListOf<NdjsonArchiveRecord>()
            BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(ByteArray(0))) { emptyRecords.add(it) }
            assertTrue(emptyRecords.isEmpty())
        }

    @Test
    fun `accepts lines at exact maxLineBytes limit with LF, CRLF, split-buffer CRLF, and EOF`() {
        val sms =
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = "+15551112222",
                    timestampEpochMs = 1_765_000_010_000L,
                    body = "x".repeat(40_000),
                ),
            )
        val lineBytes = encodeSingleLine(sms).toByteArray(StandardCharsets.UTF_8)
        val exactLimit = lineBytes.size

        // 1. Exact limit with LF
        assertSingleRecordParsed(lineBytes + "\n".toByteArray(StandardCharsets.UTF_8), exactLimit, sms)

        // 2. Exact limit with CRLF
        assertSingleRecordParsed(lineBytes + "\r\n".toByteArray(StandardCharsets.UTF_8), exactLimit, sms)

        // 3. Exact limit with CRLF where '\r' is the last byte of one read chunk and '\n' is the first byte of the next
        val crlfBytes = lineBytes + "\r\n".toByteArray(StandardCharsets.UTF_8)
        val splitStream =
            SplitAtOffsetInputStream(
                data = crlfBytes,
                splitOffset = lineBytes.size + 1, // ends right after '\r'
            )
        val splitParsed = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(splitStream, maxLineBytes = exactLimit) { splitParsed.add(it) }
        assertEquals(listOf(sms), splitParsed)

        // 4. Exact limit at EOF without newline
        assertSingleRecordParsed(lineBytes, exactLimit, sms)
    }

    @Test
    fun `rejects lines exceeding maxLineBytes by 1 byte across LF, CRLF, trailing CR, and EOF`() {
        val sms =
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = "+15551113333",
                    timestampEpochMs = 1_765_000_020_000L,
                    body = "overflow-boundary-check",
                ),
            )
        val lineBytes = encodeSingleLine(sms).toByteArray(StandardCharsets.UTF_8)
        val oneByteTooSmall = lineBytes.size - 1

        for (suffix in listOf("", "\n", "\r\n")) {
            val payload = lineBytes + suffix.toByteArray(StandardCharsets.UTF_8)
            val ex =
                assertThrows(IOException::class.java) {
                    BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(payload), maxLineBytes = oneByteTooSmall) {}
                }
            assertTrue(ex.message.orEmpty().contains("exceeds maximum allowed length"))
        }

        // Exact-length line followed by standalone '\r' at EOF (not '\r\n') exceeds maxLineBytes by 1.
        val trailingCrAtEof = lineBytes + "\r".toByteArray(StandardCharsets.UTF_8)
        assertThrows(IOException::class.java) {
            BackupArchiveNdjsonCodec.forEachRecord(
                SplitAtOffsetInputStream(trailingCrAtEof, lineBytes.size + 1),
                maxLineBytes = lineBytes.size,
            ) {}
        }

        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(ByteArray(0)), maxLineBytes = 0) {}
        }
    }

    @Test
    fun `rejects 64 MiB unterminated ASCII line with IOException before allocating unbounded heap`() =
        runTest {
            val totalBytes = 64L * 1024L * 1024L
            val syncBytesRead = AtomicLong(0L)
            val syncStream = UnterminatedAsciiStream(totalBytes, syncBytesRead)

            val syncEx =
                assertThrows(IOException::class.java) {
                    BackupArchiveNdjsonCodec.forEachRecord(syncStream) {}
                }
            assertTrue(syncEx.message.orEmpty().contains("exceeds maximum allowed length"))
            assertTrue(
                syncBytesRead.get() <= BackupArchiveNdjsonCodec.DEFAULT_MAX_LINE_BYTES + 64L * 1024L,
                "Expected fail-fast read near 2 MiB cap, but read ${syncBytesRead.get()} bytes",
            )

            val suspendBytesRead = AtomicLong(0L)
            val suspendStream = UnterminatedAsciiStream(totalBytes, suspendBytesRead)
            var suspendCaught: IOException? = null
            try {
                BackupArchiveNdjsonCodec.forEachRecordSuspend(suspendStream) {}
            } catch (e: IOException) {
                suspendCaught = e
            }
            assertTrue(suspendCaught?.message.orEmpty().contains("exceeds maximum allowed length"))
            assertTrue(
                suspendBytesRead.get() <= BackupArchiveNdjsonCodec.DEFAULT_MAX_LINE_BYTES + 64L * 1024L,
                "Expected fail-fast suspend read near 2 MiB cap, but read ${suspendBytesRead.get()} bytes",
            )

            val manifestBytesRead = AtomicLong(0L)
            val manifestStream = UnterminatedAsciiStream(totalBytes, manifestBytesRead)
            assertThrows(IOException::class.java) {
                BackupArchiveNdjsonCodec.extractManifestBlobs(manifestStream)
            }
            assertTrue(manifestBytesRead.get() <= BackupArchiveNdjsonCodec.DEFAULT_MAX_LINE_BYTES + 64L * 1024L)
        }

    @Test
    fun `preserves multi-byte UTF-8 characters split across chunk boundaries`() {
        val multiByteBody = ("Paid ₹12,500 🔒 नमस्ते 👨‍👩‍👧‍👦 ").repeat(2_000)
        val sms =
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = "+919876543210",
                    timestampEpochMs = 1_765_000_030_000L,
                    body = multiByteBody,
                ),
            )
        val encoded = (encodeSingleLine(sms) + "\n").toByteArray(StandardCharsets.UTF_8)
        // Force 7-byte reads so 3-byte and 4-byte UTF-8 code points are split across read() calls.
        val tinyChunkStream = FixedChunkInputStream(encoded, maxChunkBytes = 7)

        val parsed = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(tinyChunkStream) { parsed.add(it) }
        assertEquals(listOf(sms), parsed)
    }

    @Test
    fun `BackupRestoreManager fails fast with IOException and zero store mutations on oversized NDJSON line`(
        @TempDir tempDir: File,
    ) = runTest {
        val passphrase = "oversized-line-restore-passphrase"
        val recoveryKey = RecoveryKey.generate()
        val archiveFile = File(tempDir, "oversized-ndjson.psmsbak")
        val engine = StreamingBackupEngine(allowCloudBackup = false)

        engine.createAndVerifyBackup(
            destinationStore =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream() = archiveFile.outputStream()

                    override fun openInputStream() = archiveFile.inputStream()
                },
            passphrase = passphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2Config,
            writePlaintext = { out ->
                val writer = BackupArchiveNdjsonCodec.openWriter(out)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        backupId = UUID.randomUUID().toString(),
                        createdAtEpochMs = 1_765_000_040_000L,
                    ),
                )
                writer.writeRecord(
                    NdjsonArchiveRecord.Sms(
                        SmsMessageRecord(
                            address = "+15550009999",
                            timestampEpochMs = 1_765_000_041_000L,
                            body = "Valid message before oversized line",
                        ),
                    ),
                )
                writer.flush()
                // Write an oversized line exceeding DEFAULT_MAX_LINE_BYTES (2 MiB)
                val chunk = ByteArray(64 * 1024) { 'A'.code.toByte() }
                repeat(40) { out.write(chunk) } // 2.5 MiB unterminated line
                out.flush()
            },
        )

        val restoreStore = InMemorySmsRestoreStore()
        val manager = BackupRestoreManager(store = restoreStore, logger = PrivacySafeLogger())

        val ex =
            assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking {
                    manager.restoreFromArchiveStream(
                        openArchiveStream = { archiveFile.inputStream() },
                        credential = CoreBackupUnlockCredential.Passphrase(passphrase.toCharArray()),
                        stagingDirectory = File(tempDir, "staging"),
                    )
                }
            }
        assertTrue(ex.message.orEmpty().contains("exceeds maximum allowed length"))
        assertTrue(restoreStore.currentMessages().isEmpty(), "Zero messages may be mutated when Pass 1 fails")
    }

    @Test
    fun `SafBackupStorage aborts blob GC safely when retained PSMSBK01 archive has oversized NDJSON line`(
        @TempDir tempDir: File,
    ) {
        val safRoot = File(tempDir, "saf_root")
        val gateway = DirectoryBackedSafTreeGateway(safRoot)
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        gateway.grantPersistablePermission(treeUri)

        val passphrase = "saf-gc-oversized-line-passphrase"
        val recoveryKey = RecoveryKey.generate()
        val orphanBlobSha = "c".repeat(64)
        gateway.writeBlobStream(treeUri, orphanBlobSha) { out -> out.write("encrypted-blob".toByteArray()) }

        // Write an older retained PSMSBK01 archive whose NDJSON payload contains a 2.5 MiB oversized line.
        val badArchiveBytes = createEncryptedOversizedLineArchiveBytes(passphrase, recoveryKey)
        val session =
            gateway.openArchiveOutputStream(
                treeUri = treeUri,
                fileName = "sms-backup-20260101-000000-1700000000000.psmsbak",
                epochMs = 1_700_000_000_000L,
            )
        session.outputStream.use { it.write(badArchiveBytes) }
        session.complete()

        val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
        val result =
            kotlinx.coroutines.runBlocking {
                storage.writeStreamVerifyAndRotateSuspend(
                    treeUri = treeUri,
                    passphrase = passphrase.toCharArray(),
                    recoveryKey = recoveryKey,
                    argon2Config = fastArgon2Config,
                    keepLastN = 5,
                    nowEpochMs = 1_765_100_000_000L,
                    writePlaintextNdjson = { out ->
                        val writer = BackupArchiveNdjsonCodec.openWriter(out)
                        writer.writeRecord(
                            NdjsonArchiveRecord.Header(
                                backupId = UUID.randomUUID().toString(),
                                createdAtEpochMs = 1_765_100_000_000L,
                            ),
                        )
                        writer.flush()
                    },
                )
            }

        assertEquals(0, result.prunedBlobCount)
        assertNull(result.confirmedReferencedBlobShas)
        assertTrue(
            gateway.blobExists(treeUri, orphanBlobSha),
            "Orphan blob must not be pruned when a retained archive fails bounded NDJSON parsing",
        )
    }

    private fun buildSampleRecords(blobSha: String): List<NdjsonArchiveRecord> =
        listOf(
            NdjsonArchiveRecord.Header(
                backupId = "backup-1",
                createdAtEpochMs = 1_765_000_000_000L,
            ),
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = "+15550001111",
                    timestampEpochMs = 1_765_000_001_000L,
                    body = "First line LF",
                ),
            ),
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = "+15550002222",
                    timestampEpochMs = 1_765_000_002_000L,
                    body = "Second line CRLF",
                ),
            ),
            NdjsonArchiveRecord.BlobRef(
                SidecarBlobReference(
                    sha256Hex = blobSha,
                    keyBase64 = "a2V5",
                    originBackupId = "backup-1",
                    plaintextSizeBytes = 128L,
                ),
            ),
            NdjsonArchiveRecord.Mms(
                MmsMessageRecord(
                    timestampEpochMs = 1_765_000_003_000L,
                    messageBox = 1,
                    subject = "Photo",
                    parts =
                        listOf(
                            MmsPartRecord(
                                contentType = "image/jpeg",
                                blobSha256 = blobSha,
                                byteSize = 128L,
                            ),
                        ),
                ),
            ),
        )

    private fun createEncryptedOversizedLineArchiveBytes(
        passphrase: String,
        recoveryKey: RecoveryKey,
    ): ByteArray {
        val engine = StreamingBackupEngine(allowCloudBackup = false)
        val archiveBytes = ByteArrayOutputStream()
        engine.createAndVerifyBackup(
            destinationStore =
                SafDocumentBackupStore(
                    outputOpener = {
                        archiveBytes.reset()
                        archiveBytes
                    },
                    inputOpener = { ByteArrayInputStream(archiveBytes.toByteArray()) },
                ),
            passphrase = passphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2Config,
            writePlaintext = { out ->
                val chunk = ByteArray(64 * 1024) { 'A'.code.toByte() }
                repeat(40) { out.write(chunk) }
                out.flush()
            },
        )
        return archiveBytes.toByteArray()
    }

    private fun encodeSingleLine(record: NdjsonArchiveRecord): String {
        val out = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(out)
        writer.writeRecord(record)
        writer.flush()
        return out.toString(StandardCharsets.UTF_8.name()).trimEnd('\n')
    }

    private fun assertSingleRecordParsed(
        bytes: ByteArray,
        maxLineBytes: Int,
        expected: NdjsonArchiveRecord,
    ) {
        val parsed = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(bytes), maxLineBytes = maxLineBytes) {
            parsed.add(it)
        }
        assertEquals(listOf(expected), parsed)
    }

    private class UnterminatedAsciiStream(
        private var remainingBytes: Long,
        private val bytesReadCounter: AtomicLong,
    ) : InputStream() {
        override fun read(): Int {
            if (remainingBytes <= 0L) return -1
            remainingBytes--
            bytesReadCounter.incrementAndGet()
            return 'A'.code
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (remainingBytes <= 0L) return -1
            val toRead = min(len.toLong(), remainingBytes).toInt()
            b.fill('A'.code.toByte(), off, off + toRead)
            remainingBytes -= toRead
            bytesReadCounter.addAndGet(toRead.toLong())
            return toRead
        }
    }

    private class SplitAtOffsetInputStream(
        private val data: ByteArray,
        private val splitOffset: Int,
    ) : InputStream() {
        private var offset = 0

        override fun read(): Int = if (offset < data.size) data[offset++].toInt() and 0xFF else -1

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (offset >= data.size) return -1
            val boundary = if (offset < splitOffset) splitOffset else data.size
            val toCopy = min(len, boundary - offset)
            System.arraycopy(data, offset, b, off, toCopy)
            offset += toCopy
            return toCopy
        }
    }

    private class FixedChunkInputStream(
        private val data: ByteArray,
        private val maxChunkBytes: Int,
    ) : InputStream() {
        private var offset = 0

        override fun read(): Int = if (offset < data.size) data[offset++].toInt() and 0xFF else -1

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (offset >= data.size) return -1
            val toCopy = min(min(len, maxChunkBytes), data.size - offset)
            System.arraycopy(data, offset, b, off, toCopy)
            offset += toCopy
            return toCopy
        }
    }
}
