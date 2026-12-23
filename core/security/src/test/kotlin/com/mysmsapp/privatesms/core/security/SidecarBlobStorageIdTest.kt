package com.mysmsapp.privatesms.core.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.UUID

class SidecarBlobStorageIdTest {
    private val sampleSha =
        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    @Test
    fun blobStorageId_isDeterministic_andDistinctPerKeyAndOriginBackupId() {
        val backupIdA = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val backupIdB = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val keyA = SidecarBlobCipher.generateBlobKeyBase64()
        val keyB = SidecarBlobCipher.generateBlobKeyBase64()

        val idA1 = SidecarBlobCipher.blobStorageId(sampleSha.uppercase(), backupIdA, keyA)
        val idA2 = SidecarBlobCipher.blobStorageId(sampleSha, backupIdA.toString(), keyA)
        val idDifferentKey = SidecarBlobCipher.blobStorageId(sampleSha, backupIdA, keyB)
        val idDifferentBackup = SidecarBlobCipher.blobStorageId(sampleSha, backupIdB, keyA)

        assertEquals(idA1, idA2)
        assertTrue(idA1.startsWith("$sampleSha-"))
        assertEquals(64 + 1 + SidecarBlobCipher.KEY_TAG_HEX_LENGTH, idA1.length)
        assertNotEquals(idA1, idDifferentKey)
        assertNotEquals(idA1, idDifferentBackup)
        assertEquals(sampleSha, SidecarBlobCipher.extractPlaintextSha256(idA1))
    }

    @Test
    fun validateAndParseBlobStorageId_acceptsKeyBound16And32HexAndLegacy64Hex_andRejectsMalformed() {
        val tag16 = "0123456789abcdef"
        val tag32 = "0123456789abcdef0123456789abcdef"
        val id16 = "$sampleSha-$tag16"
        val id32 = "$sampleSha-$tag32"

        assertEquals(sampleSha, SidecarBlobCipher.validateBlobStorageId(sampleSha.uppercase()))
        assertEquals(id16, SidecarBlobCipher.validateBlobStorageId(id16.uppercase()))
        assertEquals(id32, SidecarBlobCipher.validateBlobStorageId(id32.uppercase()))

        assertEquals("$sampleSha.psmsblob", SidecarBlobCipher.blobFileName(sampleSha))
        assertEquals("$id16.psmsblob", SidecarBlobCipher.blobFileName(id16))
        assertEquals("$id32.psmsblob", SidecarBlobCipher.blobFileName(id32))

        assertEquals(sampleSha, SidecarBlobCipher.parseBlobStorageIdFromFileName("${sampleSha.uppercase()}.psmsblob"))
        assertEquals(id16, SidecarBlobCipher.parseBlobStorageIdFromFileName("$id16.psmsblob"))
        assertEquals(id32, SidecarBlobCipher.parseBlobStorageIdFromFileName("$id32.psmsblob"))
        assertEquals(sampleSha, SidecarBlobCipher.extractPlaintextSha256(sampleSha))
        assertEquals(sampleSha, SidecarBlobCipher.extractPlaintextSha256(id16))
        assertEquals(sampleSha, SidecarBlobCipher.extractPlaintextSha256(id32))

        assertNull(SidecarBlobCipher.parseBlobStorageIdFromFileName(null))
        assertNull(SidecarBlobCipher.parseBlobStorageIdFromFileName("not-a-blob.txt"))
        assertNull(SidecarBlobCipher.parseBlobStorageIdFromFileName("$sampleSha-1234.psmsblob"))
        assertNull(SidecarBlobCipher.parseBlobStorageIdFromFileName("../$sampleSha.psmsblob"))

        assertThrows(GeneralSecurityException::class.java) {
            SidecarBlobCipher.validateBlobStorageId("$sampleSha-zzzzzzzzzzzzzzzz")
        }
        assertThrows(GeneralSecurityException::class.java) {
            SidecarBlobCipher.blobStorageId(sampleSha, UUID.randomUUID(), "   ")
        }
        assertThrows(GeneralSecurityException::class.java) {
            SidecarBlobCipher.blobStorageId(sampleSha, "not-a-uuid", SidecarBlobCipher.generateBlobKeyBase64())
        }
    }

    @Test
    fun encryptBlobWithCallerKey_preservesAeadFramingAndAad_andDecryptsIdentically() {
        val plaintext = "Wave N307 key-bound sidecar payload bytes".toByteArray(Charsets.UTF_8)
        val sha256 = sha256Hex(plaintext)
        val backupId = UUID.randomUUID()
        val keyBase64 = SidecarBlobCipher.generateBlobKeyBase64()
        val expectedStorageId = SidecarBlobCipher.blobStorageId(sha256, backupId, keyBase64)

        val ciphertextOut = ByteArrayOutputStream()
        val result =
            SidecarBlobCipher.encryptBlob(
                plaintextInput = ByteArrayInputStream(plaintext),
                ciphertextOutput = ciphertextOut,
                expectedSha256Hex = sha256,
                backupId = backupId,
                keyBase64 = keyBase64,
            )

        assertEquals(expectedStorageId, result.storageId)
        assertEquals(sha256, result.sha256Hex)
        assertEquals(keyBase64, result.keyBase64)
        assertEquals(backupId, result.originBackupId)
        assertEquals(plaintext.size.toLong(), result.plaintextSizeBytes)

        val decryptedOut = ByteArrayOutputStream()
        val decryptedSize =
            SidecarBlobCipher.decryptBlob(
                ciphertextInput = ByteArrayInputStream(ciphertextOut.toByteArray()),
                plaintextOutput = decryptedOut,
                expectedSha256Hex = sha256,
                originBackupId = backupId,
                keyBase64 = keyBase64,
            )
        assertEquals(plaintext.size.toLong(), decryptedSize)
        assertArrayEquals(plaintext, decryptedOut.toByteArray())

        // Wrong key must fail authentication (reproducing the pre-N307 Drive reuse failure if keys mismatch)
        val wrongKey = SidecarBlobCipher.generateBlobKeyBase64()
        assertThrows(java.io.IOException::class.java) {
            SidecarBlobCipher.decryptBlob(
                ciphertextInput = ByteArrayInputStream(ciphertextOut.toByteArray()),
                plaintextOutput = ByteArrayOutputStream(),
                expectedSha256Hex = sha256,
                originBackupId = backupId,
                keyBase64 = wrongKey,
            )
        }

        // Wrong originBackupId AAD must fail authentication
        assertThrows(java.io.IOException::class.java) {
            SidecarBlobCipher.decryptBlob(
                ciphertextInput = ByteArrayInputStream(ciphertextOut.toByteArray()),
                plaintextOutput = ByteArrayOutputStream(),
                expectedSha256Hex = sha256,
                originBackupId = UUID.randomUUID(),
                keyBase64 = keyBase64,
            )
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { b -> "%02x".format(b.toInt() and 0xFF) }
}
