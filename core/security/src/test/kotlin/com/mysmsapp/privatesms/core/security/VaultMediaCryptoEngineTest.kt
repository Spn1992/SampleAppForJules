package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VaultMediaCryptoEngineTest {

    private class InMemoryTestVaultMediaKeyProvider(
        private val rootDir: File,
    ) : VaultMediaKeyProvider {
        override val policy: VaultMediaKeyPolicy = VaultMediaKeyPolicy()
        private val aead: StreamingAead by lazy {
            VaultMediaKeyPolicy.generateFreshStreamingKeysetHandle()
                .getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
        }

        override fun getOrCreateStreamingAead(): StreamingAead = aead
        override fun vaultMediaRootDirectory(): File = rootDir.apply { mkdirs() }
    }

    @Test
    fun `vault media key policy enforces non-biometric key binding`() {
        val policy = VaultMediaKeyPolicy()
        assertFalse(policy.userAuthenticationRequired)
        assertEquals(256, policy.keySizeBits)
        assertEquals(128, policy.gcmTagLengthBits)

        assertThrows(IllegalArgumentException::class.java) {
            VaultMediaKeyPolicy(userAuthenticationRequired = true)
        }
    }

    @Test
    fun `streaming keyset wraps and unwraps under AES-256-GCM wrapping key`() {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val originalHandle = VaultMediaKeyPolicy.generateFreshStreamingKeysetHandle()
        val wrapped = VaultMediaKeyPolicy.serializeAndWrapKeyset(wrappingKey, originalHandle)
        val unwrappedHandle = VaultMediaKeyPolicy.unwrapAndParseKeyset(wrappingKey, wrapped)

        assertEquals(originalHandle.primary.id, unwrappedHandle.primary.id)
    }

    @Test
    fun `encryptAndFlushToDisk flushes ciphertext verifies SHA-256 rejects tampering and zero-wipes on delete`() {
        val tempDir = Files.createTempDirectory("vault_media_test").toFile()
        try {
            val engine = VaultMediaCryptoEngine(InMemoryTestVaultMediaKeyProvider(tempDir))
            // 320 KiB payload spanning multiple streaming buffers
            val plaintext = ByteArray(320 * 1024) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
            val relPath = "msg_42/clinic_scan.jpg.enc"
            val aad = engine.buildPartAssociatedData(
                conversationKey = "conv:+919876543210",
                partIdentifier = relPath,
                contentType = "image/jpeg",
            )

            val encrypted = engine.encryptAndFlushToDisk(
                plaintextSource = ByteArrayInputStream(plaintext),
                relativePath = relPath,
                associatedData = aad,
            )

            assertTrue(engine.blobExists(relPath))
            assertEquals(plaintext.size.toLong(), encrypted.plaintextByteSize)
            assertEquals(64, encrypted.plaintextSha256Hex.length)

            val decrypted = engine.decryptAndVerifyBytes(
                relativePath = relPath,
                associatedData = aad,
                expectedSha256Hex = encrypted.plaintextSha256Hex,
            )
            assertArrayEquals(plaintext, decrypted)

            // Wrong AAD must fail authentication and never emit partial plaintext bytes
            val wrongAad = engine.buildPartAssociatedData(
                conversationKey = "conv:+910000000000",
                partIdentifier = relPath,
                contentType = "image/jpeg",
            )
            val failedDest = ByteArrayOutputStream()
            assertThrows(GeneralSecurityException::class.java) {
                engine.decryptAndVerifyToStream(
                    relativePath = relPath,
                    associatedData = wrongAad,
                    expectedSha256Hex = encrypted.plaintextSha256Hex,
                    destination = failedDest,
                )
            }
            assertEquals(0, failedDest.size(), "Corrupted/unauthenticated stream must not emit partial cleartext")

            // Tampered expected SHA-256 must fail verification
            val badShaDest = ByteArrayOutputStream()
            assertThrows(GeneralSecurityException::class.java) {
                engine.decryptAndVerifyToStream(
                    relativePath = relPath,
                    associatedData = aad,
                    expectedSha256Hex = "0".repeat(64),
                    destination = badShaDest,
                )
            }
            assertEquals(0, badShaDest.size())

            // Secure delete wipes and unlinks the blob
            engine.secureDeleteBlob(relPath)
            assertFalse(engine.blobExists(relPath))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
