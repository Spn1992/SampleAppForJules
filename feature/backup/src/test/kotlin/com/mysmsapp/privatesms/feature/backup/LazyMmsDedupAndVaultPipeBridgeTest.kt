package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.AttachmentDiskFlushHook
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.feature.backup.restore.LazyProviderMmsIndex
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.restore.streamSidecarBlobToTinkAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LazyMmsDedupAndVaultPipeBridgeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class CountingMmsProviderGateway : FakeTelephonyProviderGateway() {
        val openPartStreamCalls = AtomicInteger(0)

        override fun openMmsPartInputStream(partId: Long): InputStream {
            openPartStreamCalls.incrementAndGet()
            return super.openMmsPartInputStream(partId)
        }
    }

    @Test
    fun lazyMmsIndex_nonCollidingRestore_neverOpensExistingProviderPartStreams() {
        val gateway = CountingMmsProviderGateway()
        for (i in 1..25) {
            gateway.seedMms(
                SeedMmsSpec(
                    dateSeconds = 1_765_000_000L + i * 60L,
                    sender = "+1555000%04d".format(i),
                    text = "Existing MMS #$i",
                    fileName = "existing_$i.jpg",
                    contentType = "image/jpeg",
                    binaryBytes = "existing-photo-bytes-$i".toByteArray(),
                ),
            )
        }

        val index = LazyProviderMmsIndex(gateway)
        assertEquals(
            "Constructing LazyProviderMmsIndex must not open any binary part streams",
            0,
            gateway.openPartStreamCalls.get(),
        )

        val incoming =
            MmsMessageRecord(
                timestampEpochMs = 1_766_000_000_000L,
                messageBox = 1,
                messageId = "brand-new-mms",
                subject = null,
                addresses = listOf(MmsAddressRecord(address = "+15559998888", type = 137)),
                parts =
                    listOf(
                        MmsPartRecord(contentType = "text/plain", inlineText = "Brand new", byteSize = 9L),
                        MmsPartRecord(
                            contentType = "image/jpeg",
                            fileName = "new_photo.jpg",
                            byteSize = 1234L,
                            blobSha256 = "a".repeat(64),
                        ),
                    ),
            )

        assertFalse(index.containsDuplicate(incoming, MessageDeduplicator.mmsFingerprint(incoming)))
        assertEquals(
            "Non-colliding MMS must trigger 0 provider binary part stream opens",
            0,
            gateway.openPartStreamCalls.get(),
        )
    }

    @Test
    fun lazyMmsIndex_metadataCollision_deduplicatesAndHashesEachPartAtMostOnce() {
        val gateway = CountingMmsProviderGateway()
        val payloadA = "same-metadata-photo-A".toByteArray()
        val payloadB = "same-metadata-photo-B".toByteArray()

        gateway.seedMms(
            SeedMmsSpec(
                dateSeconds = 1_765_100_000L,
                sender = "+15551112222",
                text = "Caption",
                fileName = "photo.jpg",
                contentType = "image/jpeg",
                binaryBytes = payloadA,
            ),
        )
        for (i in 1..5) {
            gateway.seedMms(
                SeedMmsSpec(
                    dateSeconds = 1_765_200_000L + i * 100L,
                    sender = "+1555333000$i",
                    text = "Other $i",
                    fileName = "other_$i.jpg",
                    contentType = "image/jpeg",
                    binaryBytes = "unrelated-$i".toByteArray(),
                ),
            )
        }

        val index = LazyProviderMmsIndex(gateway)
        val duplicateIncoming = sampleCollisionMms(payloadA)
        val duplicateFp = MessageDeduplicator.mmsFingerprint(duplicateIncoming)
        assertTrue(index.containsDuplicate(duplicateIncoming, duplicateFp))
        assertEquals("Only the single colliding MMS binary part should be opened", 1, gateway.openPartStreamCalls.get())

        val distinctPayloadSameMetadata = sampleCollisionMms(payloadB)
        assertFalse(
            index.containsDuplicate(
                distinctPayloadSameMetadata,
                MessageDeduplicator.mmsFingerprint(distinctPayloadSameMetadata),
            ),
        )
        assertEquals("Colliding provider part must be hashed at most once", 1, gateway.openPartStreamCalls.get())

        assertNotNull(index.findProviderIdByFingerprint(duplicateFp))
        assertEquals(1, gateway.openPartStreamCalls.get())
    }

    private fun sampleCollisionMms(payload: ByteArray): MmsMessageRecord =
        MmsMessageRecord(
            timestampEpochMs = 1_765_100_000_000L,
            messageBox = 1,
            messageId = "mms-1001",
            subject = "Test Subject",
            addresses = listOf(MmsAddressRecord(address = "+15551112222", type = 137)),
            parts =
                listOf(
                    MmsPartRecord(contentType = "text/plain", inlineText = "Caption", byteSize = 7L),
                    MmsPartRecord(
                        contentType = "image/jpeg",
                        fileName = "photo.jpg",
                        byteSize = payload.size.toLong(),
                        blobSha256 = PartPayloadHasher.sha256Hex(payload),
                    ),
                ),
        )

    @Test
    fun lazyMmsIndex_findProviderIdByFingerprint_materializesLazilyOnMiss() {
        val gateway = CountingMmsProviderGateway()
        val payload = "lazy-lookup-photo".toByteArray()
        val sha = PartPayloadHasher.sha256Hex(payload)
        gateway.seedMms(
            SeedMmsSpec(
                dateSeconds = 1_765_300_000L,
                sender = "+15554445555",
                text = "Lookup me",
                fileName = "lookup.jpg",
                contentType = "image/jpeg",
                binaryBytes = payload,
            ),
        )

        val index = LazyProviderMmsIndex(gateway)
        assertEquals(0, gateway.openPartStreamCalls.get())

        val model =
            MmsMessageRecord(
                timestampEpochMs = 1_765_300_000_000L,
                messageBox = 1,
                messageId = "mms-1001",
                subject = "Test Subject",
                addresses = listOf(MmsAddressRecord(address = "+15554445555", type = 137)),
                parts =
                    listOf(
                        MmsPartRecord(contentType = "text/plain", inlineText = "Lookup me", byteSize = 9L),
                        MmsPartRecord(
                            contentType = "image/jpeg",
                            fileName = "lookup.jpg",
                            byteSize = payload.size.toLong(),
                            blobSha256 = sha,
                        ),
                    ),
            )
        val fp = MessageDeduplicator.mmsFingerprint(model)
        assertNotNull(index.findProviderIdByFingerprint(fp))
        assertEquals(1, gateway.openPartStreamCalls.get())
        assertNull(index.findProviderIdByFingerprint("non-existent-fingerprint"))
        assertEquals(1, gateway.openPartStreamCalls.get())
    }

    @Test
    fun streamSidecarBlobToTinkAttachment_largePayload_roundTripsWithoutSpawningUnmanagedThreads() =
        runBlocking {
            val attachmentDir = tempFolder.newFolder("vault_tink_roundtrip")
            val crypto = TinkStreamingAttachmentCrypto(attachmentDir, PassThroughMasterKeyWrapper())
            val plaintext = ByteArray(192 * 1024) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
            val sha = PartPayloadHasher.sha256Hex(plaintext)
            val backupId = UUID.randomUUID()
            val encryptedOut = ByteArrayOutputStream()
            val encMeta =
                SidecarBlobCipher.encryptBlob(
                    plaintextInput = ByteArrayInputStream(plaintext),
                    ciphertextOutput = encryptedOut,
                    expectedSha256Hex = sha,
                    backupId = backupId,
                )
            val ciphertext = encryptedOut.toByteArray()
            val blobSource =
                object : SidecarBlobSource {
                    override fun blobExists(sha256Hex: String): Boolean = true

                    override fun openBlobInputStream(sha256Hex: String): InputStream = ByteArrayInputStream(ciphertext)
                }
            val blobRef =
                SidecarBlobReference(
                    sha256Hex = sha,
                    keyBase64 = encMeta.keyBase64,
                    plaintextSizeBytes = plaintext.size.toLong(),
                    originBackupId = backupId.toString(),
                )

            val attachmentMeta =
                streamSidecarBlobToTinkAttachment(
                    blobSource = blobSource,
                    blobRef = blobRef,
                    blobSha256 = sha,
                    attachmentCrypto = crypto,
                    associatedData = "vault-part-test",
                    ioDispatcher = Dispatchers.IO,
                )

            val decrypted = crypto.openDecryptingInputStream(attachmentMeta).use { it.readBytes() }
            assertArrayEquals(plaintext, decrypted)

            val unmanagedThreads =
                Thread
                    .getAllStackTraces()
                    .keys
                    .filter { it.name.startsWith("psms-blob-to-tink") }
            assertTrue("Expected zero unmanaged psms-blob-to-tink threads, found $unmanagedThreads", unmanagedThreads.isEmpty())
        }

    @Test
    fun streamSidecarBlobToTinkAttachment_producerFailure_propagatesCauseAndDeletesPartialFile() =
        runBlocking {
            val attachmentDir = tempFolder.newFolder("vault_tink_failure")
            val crypto = TinkStreamingAttachmentCrypto(attachmentDir, PassThroughMasterKeyWrapper())
            val sha = "f".repeat(64)
            val keyBase64 =
                java.util.Base64
                    .getEncoder()
                    .encodeToString(ByteArray(32) { 1 })
            val blobSource =
                object : SidecarBlobSource {
                    override fun blobExists(sha256Hex: String): Boolean = true

                    override fun openBlobInputStream(sha256Hex: String): InputStream =
                        throw IOException("simulated upstream blob read failure")
                }
            val blobRef =
                SidecarBlobReference(
                    sha256Hex = sha,
                    keyBase64 = keyBase64,
                    plaintextSizeBytes = 100L,
                    originBackupId = UUID.randomUUID().toString(),
                )

            var caught: IOException? = null
            try {
                streamSidecarBlobToTinkAttachment(
                    blobSource = blobSource,
                    blobRef = blobRef,
                    blobSha256 = sha,
                    attachmentCrypto = crypto,
                    associatedData = "vault-part-fail",
                    ioDispatcher = Dispatchers.IO,
                )
            } catch (e: IOException) {
                caught = e
            }

            assertNotNull("Expected IOException from failing producer", caught)
            val chainMessages = generateSequence<Throwable>(caught) { it.cause }.mapNotNull { it.message }.joinToString(" | ")
            assertTrue(
                "Expected upstream cause message in exception chain, got: $chainMessages",
                chainMessages.contains("simulated upstream blob read failure"),
            )
            val leakedTinkFiles = attachmentDir.walkTopDown().filter { it.isFile && it.name.endsWith(".tink") }.toList()
            assertEquals("No leaked .tink files should remain after failure: $leakedTinkFiles", 0, leakedTinkFiles.size)
        }

    @Test
    fun streamSidecarBlobToTinkAttachment_cancellation_unblocksPipeAndDeletesPartialFile() =
        runBlocking {
            val attachmentDir = tempFolder.newFolder("vault_tink_cancel")
            val crypto = TinkStreamingAttachmentCrypto(attachmentDir, PassThroughMasterKeyWrapper())
            val dummyPlaintext = "cancel-test-payload".toByteArray()
            val sha = PartPayloadHasher.sha256Hex(dummyPlaintext)
            val backupId = UUID.randomUUID()
            val encMeta =
                SidecarBlobCipher.encryptBlob(
                    plaintextInput = ByteArrayInputStream(dummyPlaintext),
                    ciphertextOutput = ByteArrayOutputStream(),
                    expectedSha256Hex = sha,
                    backupId = backupId,
                )
            val keyBase64 = encMeta.keyBase64
            val streamStarted = CountDownLatch(1)
            val streamClosed = CountDownLatch(1)

            val blockingStream =
                object : InputStream() {
                    @Volatile
                    private var closed = false

                    override fun read(): Int {
                        streamStarted.countDown()
                        while (!closed) {
                            try {
                                Thread.sleep(20L)
                            } catch (_: InterruptedException) {
                                closed = true
                                break
                            }
                        }
                        throw IOException("cancelled stream closed")
                    }

                    override fun close() {
                        closed = true
                        streamClosed.countDown()
                    }
                }

            val blobSource =
                object : SidecarBlobSource {
                    override fun blobExists(sha256Hex: String): Boolean = true

                    override fun openBlobInputStream(sha256Hex: String): InputStream = blockingStream
                }
            val blobRef =
                SidecarBlobReference(
                    sha256Hex = sha,
                    keyBase64 = keyBase64,
                    plaintextSizeBytes = dummyPlaintext.size.toLong(),
                    originBackupId = backupId.toString(),
                )

            var caughtCancellation = false
            val job =
                async(Dispatchers.IO) {
                    try {
                        streamSidecarBlobToTinkAttachment(
                            blobSource = blobSource,
                            blobRef = blobRef,
                            blobSha256 = sha,
                            attachmentCrypto = crypto,
                            associatedData = "vault-part-cancel",
                            ioDispatcher = Dispatchers.IO,
                        )
                    } catch (ce: CancellationException) {
                        caughtCancellation = true
                        throw ce
                    }
                }

            assertTrue("Expected producer to start reading blob stream", streamStarted.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue("Expected CancellationException on cancel", caughtCancellation)
            assertTrue("Expected upstream blob stream to be closed on cancel", streamClosed.await(5, TimeUnit.SECONDS))
            val leakedTinkFiles = attachmentDir.walkTopDown().filter { it.isFile && it.name.endsWith(".tink") }.toList()
            assertEquals("No partial .tink files should remain after cancellation: $leakedTinkFiles", 0, leakedTinkFiles.size)
        }

    @Test
    fun streamSidecarBlobToTinkAttachment_producerIntegrityFailure_doesNotCreateCircularSuppressedRef() =
        runBlocking {
            val attachmentDir = tempFolder.newFolder("vault_tink_integrity")
            val crypto = TinkStreamingAttachmentCrypto(attachmentDir, PassThroughMasterKeyWrapper())
            val plaintext = "valid-ciphertext-but-wrong-sha".toByteArray()
            val realSha = PartPayloadHasher.sha256Hex(plaintext)
            val wrongSha = "0".repeat(64)
            val backupId = UUID.randomUUID()
            val encryptedOut = ByteArrayOutputStream()
            val encMeta =
                SidecarBlobCipher.encryptBlob(
                    plaintextInput = ByteArrayInputStream(plaintext),
                    ciphertextOutput = encryptedOut,
                    expectedSha256Hex = realSha,
                    backupId = backupId,
                )
            val ciphertext = encryptedOut.toByteArray()
            val blobSource =
                object : SidecarBlobSource {
                    override fun blobExists(sha256Hex: String): Boolean = true

                    override fun openBlobInputStream(sha256Hex: String): InputStream = ByteArrayInputStream(ciphertext)
                }
            val blobRef =
                SidecarBlobReference(
                    sha256Hex = wrongSha,
                    keyBase64 = encMeta.keyBase64,
                    plaintextSizeBytes = plaintext.size.toLong(),
                    originBackupId = backupId.toString(),
                )

            var caught: IOException? = null
            try {
                streamSidecarBlobToTinkAttachment(
                    blobSource = blobSource,
                    blobRef = blobRef,
                    blobSha256 = wrongSha,
                    attachmentCrypto = crypto,
                    associatedData = "vault-part-integrity",
                    ioDispatcher = Dispatchers.IO,
                )
            } catch (e: IOException) {
                caught = e
            }

            assertNotNull("Expected IOException on integrity mismatch", caught)
            val cause = caught!!.cause
            assertNotNull("Expected upstream cause", cause)
            assertFalse(
                "Upstream cause must not suppress the outer IOException circularly",
                cause!!.suppressed.any { it === caught },
            )
            val leakedTinkFiles = attachmentDir.walkTopDown().filter { it.isFile && it.name.endsWith(".tink") }.toList()
            assertEquals("No partial .tink files should remain after integrity failure", 0, leakedTinkFiles.size)
        }

    @Test
    fun streamSidecarBlobToTinkAttachment_customStemAndSubdirectory_writesExpectedPathAndRoundTrips() =
        runBlocking {
            val attachmentDir = tempFolder.newFolder("scheduled_tink_custom")
            val crypto = TinkStreamingAttachmentCrypto(attachmentDir, PassThroughMasterKeyWrapper())
            val plaintext = ByteArray(128 * 1024) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
            val sha = PartPayloadHasher.sha256Hex(plaintext)
            val backupId = UUID.randomUUID()
            val encryptedOut = ByteArrayOutputStream()
            val encMeta =
                SidecarBlobCipher.encryptBlob(
                    plaintextInput = ByteArrayInputStream(plaintext),
                    ciphertextOutput = encryptedOut,
                    expectedSha256Hex = sha,
                    backupId = backupId,
                )
            val ciphertext = encryptedOut.toByteArray()
            val blobSource =
                object : SidecarBlobSource {
                    override fun blobExists(sha256Hex: String): Boolean = true

                    override fun openBlobInputStream(sha256Hex: String): InputStream = ByteArrayInputStream(ciphertext)
                }
            val blobRef =
                SidecarBlobReference(
                    sha256Hex = sha,
                    keyBase64 = encMeta.keyBase64,
                    plaintextSizeBytes = plaintext.size.toLong(),
                    originBackupId = backupId.toString(),
                )
            val customStem = "sched_custom-stem-123"
            val customSubdirectory = TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME

            val attachmentMeta =
                streamSidecarBlobToTinkAttachment(
                    blobSource = blobSource,
                    blobRef = blobRef,
                    blobSha256 = sha,
                    attachmentCrypto = crypto,
                    associatedData = "privatesms:scheduled-mms:test",
                    ioDispatcher = Dispatchers.IO,
                    attachmentFileStem = customStem,
                    subdirectory = customSubdirectory,
                    restoreContextLabel = "scheduled MMS restore",
                )

            assertEquals("$customSubdirectory/$customStem.tink", attachmentMeta.relativeFilePath)
            assertTrue(
                "Expected encrypted file to exist at ${attachmentMeta.relativeFilePath}",
                File(attachmentDir, attachmentMeta.relativeFilePath).isFile,
            )
            val decrypted = crypto.openDecryptingInputStream(attachmentMeta).use { it.readBytes() }
            assertArrayEquals(plaintext, decrypted)
        }

    @Test
    fun streamSidecarBlobToTinkAttachment_customRestoreContextLabel_interpolatedInDecryptErrorMessage() =
        runBlocking {
            val attachmentDir = tempFolder.newFolder("scheduled_tink_decrypt_label")
            val crypto =
                TinkStreamingAttachmentCrypto(
                    appFilesDir = attachmentDir,
                    keyWrapper = PassThroughMasterKeyWrapper(),
                    diskFlushHook = AttachmentDiskFlushHook { _, _, _ -> throw IOException("simulated disk flush failure") },
                )
            val customLabel = "scheduled MMS restore"
            val customSubdirectory = TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME
            val failingSha = "e".repeat(64)
            val failingRef =
                SidecarBlobReference(
                    sha256Hex = failingSha,
                    keyBase64 =
                        java.util.Base64
                            .getEncoder()
                            .encodeToString(ByteArray(32) { 2 }),
                    plaintextSizeBytes = 64L,
                    originBackupId = UUID.randomUUID().toString(),
                )
            val failingSource =
                object : SidecarBlobSource {
                    override fun blobExists(sha256Hex: String): Boolean = true

                    override fun openBlobInputStream(sha256Hex: String): InputStream = throw IOException("simulated scheduled blob failure")
                }

            var decryptError: IOException? = null
            try {
                streamSidecarBlobToTinkAttachment(
                    blobSource = failingSource,
                    blobRef = failingRef,
                    blobSha256 = failingSha,
                    attachmentCrypto = crypto,
                    associatedData = "privatesms:scheduled-mms:fail",
                    ioDispatcher = Dispatchers.IO,
                    attachmentFileStem = "sched_fail-stem",
                    subdirectory = customSubdirectory,
                    restoreContextLabel = customLabel,
                )
            } catch (e: IOException) {
                decryptError = e
            }

            assertNotNull("Expected IOException for producer failure", decryptError)
            assertEquals("Failed to decrypt sidecar blob during $customLabel", decryptError!!.message)
            val leakedTinkFiles = attachmentDir.walkTopDown().filter { it.isFile && it.name.endsWith(".tink") }.toList()
            assertEquals("No partial .tink files should remain after decrypt failure", 0, leakedTinkFiles.size)
        }

    @Test
    fun streamSidecarBlobToTinkAttachment_customRestoreContextLabel_interpolatedInIntegrityErrorMessage() =
        runBlocking {
            val attachmentDir = tempFolder.newFolder("scheduled_tink_integrity_label")
            val crypto = TinkStreamingAttachmentCrypto(attachmentDir, PassThroughMasterKeyWrapper())
            val customLabel = "scheduled MMS restore"
            val customSubdirectory = TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME
            val plaintext = "scheduled-mms-integrity-mismatch".toByteArray()
            val realSha = PartPayloadHasher.sha256Hex(plaintext)
            val wrongSha = "1".repeat(64)
            val backupId = UUID.randomUUID()
            val encryptedOut = ByteArrayOutputStream()
            val encMeta =
                SidecarBlobCipher.encryptBlob(
                    plaintextInput = ByteArrayInputStream(plaintext),
                    ciphertextOutput = encryptedOut,
                    expectedSha256Hex = realSha,
                    backupId = backupId,
                )
            val integritySource =
                object : SidecarBlobSource {
                    override fun blobExists(sha256Hex: String): Boolean = true

                    override fun openBlobInputStream(sha256Hex: String): InputStream = ByteArrayInputStream(encryptedOut.toByteArray())
                }
            val integrityRef =
                SidecarBlobReference(
                    sha256Hex = wrongSha,
                    keyBase64 = encMeta.keyBase64,
                    plaintextSizeBytes = plaintext.size.toLong(),
                    originBackupId = backupId.toString(),
                )

            var integrityError: IOException? = null
            try {
                streamSidecarBlobToTinkAttachment(
                    blobSource = integritySource,
                    blobRef = integrityRef,
                    blobSha256 = wrongSha,
                    attachmentCrypto = crypto,
                    associatedData = "privatesms:scheduled-mms:integrity",
                    ioDispatcher = Dispatchers.IO,
                    attachmentFileStem = "sched_integrity-stem",
                    subdirectory = customSubdirectory,
                    restoreContextLabel = customLabel,
                )
            } catch (e: IOException) {
                integrityError = e
            }

            assertNotNull("Expected IOException for integrity failure", integrityError)
            assertEquals("Sidecar blob integrity verification failed during $customLabel", integrityError!!.message)
            val leakedTinkFiles = attachmentDir.walkTopDown().filter { it.isFile && it.name.endsWith(".tink") }.toList()
            assertEquals("No partial .tink files should remain after integrity failure", 0, leakedTinkFiles.size)
        }
}
