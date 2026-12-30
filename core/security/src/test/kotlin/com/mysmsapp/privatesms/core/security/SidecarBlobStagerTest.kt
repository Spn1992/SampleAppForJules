package com.mysmsapp.privatesms.core.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.UUID

class SidecarBlobStagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun stageAndHashBlob_emptyAndSmallPayloads_stayInMemory_andDecryptVerifyIdentically() {
        val stagingDir = tempFolder.newFolder("stage_small")
        val payloads =
            listOf(
                ByteArray(0),
                "Wave N1159 small in-memory MMS payload".toByteArray(Charsets.UTF_8),
                ByteArray(128 * 1024) { idx -> ((idx * 31 + 17) and 0xFF).toByte() },
            )

        for (plaintext in payloads) {
            val expectedSha = sha256Hex(plaintext)
            val backupId = UUID.randomUUID()
            val keyBase64 = SidecarBlobCipher.generateBlobKeyBase64()
            val ciphertextOut = ByteArrayOutputStream()

            val encryptedResult =
                SidecarBlobCipher
                    .stageAndHashBlob(
                        plaintextInput = ByteArrayInputStream(plaintext),
                        inMemoryLimitBytes = 256 * 1024,
                        stagingDirectory = stagingDir,
                    ).use { staged ->
                        assertFalse("Small payload should not spill to disk", staged.isSpilledToTempFile)
                        assertEquals(expectedSha, staged.sha256Hex)
                        assertEquals(plaintext.size.toLong(), staged.plaintextSizeBytes)
                        assertTrue("No temp file should be created for in-memory stage", stagingDir.listFiles().isNullOrEmpty())
                        staged.encryptTo(
                            ciphertextOutput = ciphertextOut,
                            backupId = backupId,
                            keyBase64 = keyBase64,
                        )
                    }

            assertEquals(expectedSha, encryptedResult.sha256Hex)
            assertEquals(plaintext.size.toLong(), encryptedResult.plaintextSizeBytes)
            assertEquals(keyBase64, encryptedResult.keyBase64)
            assertEquals(backupId, encryptedResult.originBackupId)
            assertEquals(
                SidecarBlobCipher.blobStorageId(expectedSha, backupId, keyBase64),
                encryptedResult.storageId,
            )

            val ciphertextBytes = ciphertextOut.toByteArray()
            assertDecryptsAndVerifies(ciphertextBytes, plaintext, expectedSha, backupId, keyBase64)
        }
    }

    @Test
    fun stageAndHashBlob_largeMultiChunkPayload_spillsEncryptedToTempFile_andDeletesOnClose() {
        val stagingDir = tempFolder.newFolder("stage_large")
        val marker = "SENSITIVE_VAULT_MMS_MARKER_NEVER_CLEARTEXT_ON_DISK".toByteArray(Charsets.UTF_8)
        // > 2 MiB so Tink AES256_GCM_HKDF_1MB exercises multiple 1 MiB ciphertext segments
        val plaintext = ByteArray(2 * 1024 * 1024 + 37_123) { idx -> ((idx * 13 + 7) and 0xFF).toByte() }
        System.arraycopy(marker, 0, plaintext, 4096, marker.size)

        val expectedSha = sha256Hex(plaintext)
        val backupId = UUID.randomUUID()
        val keyBase64 = SidecarBlobCipher.generateBlobKeyBase64()
        val ciphertextOut = ByteArrayOutputStream()

        SidecarBlobCipher
            .stageAndHashBlob(
                plaintextInput = ByteArrayInputStream(plaintext),
                inMemoryLimitBytes = 64 * 1024,
                stagingDirectory = stagingDir,
            ).use { staged ->
                assertTrue("Large payload should spill to temp file", staged.isSpilledToTempFile)
                assertEquals(expectedSha, staged.sha256Hex)
                assertEquals(plaintext.size.toLong(), staged.plaintextSizeBytes)

                val stagedFiles = stagingDir.listFiles().orEmpty()
                assertEquals("Expected exactly one spilled staging file", 1, stagedFiles.size)
                assertTrue(
                    "Spilled temp file must use shared prefix",
                    stagedFiles[0].name.startsWith(SidecarBlobCipher.STAGE_TEMP_FILE_PREFIX),
                )
                assertTrue(
                    "Spilled temp file must use shared suffix",
                    stagedFiles[0].name.endsWith(SidecarBlobCipher.STAGE_TEMP_FILE_SUFFIX),
                )
                assertFalse(
                    "Spilled temp file must be ephemerally encrypted and never contain cleartext",
                    containsSubarray(stagedFiles[0].readBytes(), marker),
                )

                val encryptedResult = staged.encryptTo(ciphertextOut, backupId, keyBase64)
                assertEquals(expectedSha, encryptedResult.sha256Hex)
                assertEquals(plaintext.size.toLong(), encryptedResult.plaintextSizeBytes)
            }

        assertTrue("Spilled temp file must be deleted on close()", stagingDir.listFiles().isNullOrEmpty())

        val ciphertextBytes = ciphertextOut.toByteArray()
        assertDecryptsAndVerifies(ciphertextBytes, plaintext, expectedSha, backupId, keyBase64)

        // Wrong backupId AAD must still fail authentication
        assertThrows(IOException::class.java) {
            SidecarBlobCipher.verifyBlob(
                ciphertextInput = ByteArrayInputStream(ciphertextBytes),
                keyBase64 = keyBase64,
                expectedSha256Hex = expectedSha,
                originBackupId = UUID.randomUUID(),
            )
        }
    }

    private fun assertDecryptsAndVerifies(
        ciphertextBytes: ByteArray,
        expectedPlaintext: ByteArray,
        expectedSha: String,
        backupId: UUID,
        keyBase64: String,
    ) {
        val verifiedSize =
            SidecarBlobCipher.verifyBlob(
                ciphertextInput = ByteArrayInputStream(ciphertextBytes),
                keyBase64 = keyBase64,
                expectedSha256Hex = expectedSha,
                originBackupId = backupId,
            )
        assertEquals(expectedPlaintext.size.toLong(), verifiedSize)

        val decryptedOut = ByteArrayOutputStream()
        val decryptedSize =
            SidecarBlobCipher.decryptBlob(
                ciphertextInput = ByteArrayInputStream(ciphertextBytes),
                plaintextOutput = decryptedOut,
                keyBase64 = keyBase64,
                expectedSha256Hex = expectedSha,
                originBackupId = backupId,
            )
        assertEquals(expectedPlaintext.size.toLong(), decryptedSize)
        assertArrayEquals(expectedPlaintext, decryptedOut.toByteArray())
    }

    @Test
    fun stageAndHashBlob_midStreamIoExceptionAfterSpill_cleansUpTempFile() {
        val stagingDir = tempFolder.newFolder("stage_error_cleanup")
        val failingStream =
            object : InputStream() {
                private var remaining = 128 * 1024

                override fun read(): Int = throw UnsupportedOperationException()

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    if (remaining <= 0) {
                        throw IOException("Simulated MMS provider I/O failure mid-stream")
                    }
                    val chunk = minOf(len, remaining, 16 * 1024)
                    for (i in 0 until chunk) {
                        b[off + i] = ((remaining - i) and 0xFF).toByte()
                    }
                    remaining -= chunk
                    return chunk
                }
            }

        assertThrows(IOException::class.java) {
            SidecarBlobCipher.stageAndHashBlob(
                plaintextInput = failingStream,
                inMemoryLimitBytes = 32 * 1024,
                stagingDirectory = stagingDir,
            )
        }

        assertTrue(
            "Mid-stream failure must delete any partially written spilled temp file",
            stagingDir.listFiles().isNullOrEmpty(),
        )
    }

    @Test
    fun encryptPreHashedBlob_failsClosedOnPlaintextLengthMismatch() {
        val plaintext = "short payload".toByteArray(Charsets.UTF_8)
        val sha = sha256Hex(plaintext)
        val keyBase64 = SidecarBlobCipher.generateBlobKeyBase64()

        assertThrows(GeneralSecurityException::class.java) {
            SidecarBlobCipher.encryptPreHashedBlob(
                plaintextInput = ByteArrayInputStream(plaintext),
                ciphertextOutput = ByteArrayOutputStream(),
                precomputedSha256Hex = sha,
                backupId = UUID.randomUUID(),
                keyBase64 = keyBase64,
                expectedPlaintextSizeBytes = plaintext.size.toLong() + 1L,
            )
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { b -> "%02x".format(b.toInt() and 0xFF) }

    private fun containsSubarray(
        haystack: ByteArray,
        needle: ByteArray,
    ): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }
}
