package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.KeyStoreException
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class DatabaseKeyRotationAndRecoveryTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `unwraps legacy v1 envelope and rotates through v2 and v3 while preserving raw key`() {
        val keyStore = InMemoryWrappingKeyStore()
        val v1Policy = DatabaseMasterKeyPolicy.policyForWrappingKeyVersion(1)
        val v1Key = keyStore.createKey(v1Policy)
        val originalRawKey = DatabaseMasterKeyPolicy.generateRandomDatabaseKey()

        // Seed a legacy v1 envelope directly on disk
        val envelopeFile = File(tempDir, KeystoreDatabaseKeyManager.ENVELOPE_FILE_NAME)
        val v1Envelope = DatabaseMasterKeyPolicy.wrapWithSecretKey(v1Key, originalRawKey)
        envelopeFile.writeBytes(v1Envelope)

        val manager = createManager(tempDir, keyStore)

        // Legacy v1 unwrap works seamlessly
        val initialResult = manager.tryGetOrCreateDatabaseKey()
        assertTrue(initialResult is DatabaseKeyResult.Success)
        initialResult as DatabaseKeyResult.Success
        assertArrayEquals(originalRawKey, initialResult.keyBytes)
        assertEquals(1, initialResult.wrappingKeyVersion)
        assertEquals("privatesms_sqlcipher_wrapping_key_v1", initialResult.wrappingKeyAlias)
        assertFalse(initialResult.toString().contains(originalRawKey.joinToString("") { "%02x".format(it) }))
        assertTrue(initialResult.toString().contains("[REDACTED]"))

        // Rotate v1 -> v2
        val rotation1 = manager.rotateWrappingKey()
        assertTrue(rotation1 is WrappingKeyRotationResult.Rotated)
        rotation1 as WrappingKeyRotationResult.Rotated
        assertEquals(1, rotation1.previousVersion)
        assertEquals(2, rotation1.newVersion)
        assertEquals("privatesms_sqlcipher_wrapping_key_v2", rotation1.newAlias)
        assertTrue(rotation1.previousAliasRetired)
        assertNull(keyStore.getKey("privatesms_sqlcipher_wrapping_key_v1"))
        assertTrue(keyStore.createdPolicies.all { !it.userAuthenticationRequired })

        // Raw 256-bit DB key is unchanged after rotation
        val afterV2 = manager.tryGetOrCreateDatabaseKey() as DatabaseKeyResult.Success
        assertArrayEquals(originalRawKey, afterV2.keyBytes)
        assertEquals(2, afterV2.wrappingKeyVersion)
        assertEquals("privatesms_sqlcipher_wrapping_key_v2", afterV2.wrappingKeyAlias)

        // Rotate v2 -> v3
        val rotation2 = manager.rotateWrappingKey() as WrappingKeyRotationResult.Rotated
        assertEquals(2, rotation2.previousVersion)
        assertEquals(3, rotation2.newVersion)
        assertEquals("privatesms_sqlcipher_wrapping_key_v3", rotation2.newAlias)
        assertTrue(rotation2.previousAliasRetired)
        assertNull(keyStore.getKey("privatesms_sqlcipher_wrapping_key_v2"))
        assertTrue(keyStore.createdPolicies.all { !it.userAuthenticationRequired && it.keySizeBits == 256 })

        val afterV3 = manager.tryGetOrCreateDatabaseKey() as DatabaseKeyResult.Success
        assertArrayEquals(originalRawKey, afterV3.keyBytes)
        assertEquals(3, afterV3.wrappingKeyVersion)

        val health = manager.inspectKeyHealth()
        assertEquals(
            DatabaseKeyHealth.Healthy(
                wrappingKeyVersion = 3,
                wrappingKeyAlias = "privatesms_sqlcipher_wrapping_key_v3",
                hasOrphanedStagingEnvelope = false,
            ),
            health,
        )
    }

    @Test
    fun `rotation rolls back cleanly on atomic write failure leaving existing envelope and alias intact`() {
        val keyStore = InMemoryWrappingKeyStore()
        var failNextWrite = false
        val manager =
            KeystoreDatabaseKeyManager(
                noBackupDir = tempDir,
                keyStore = keyStore,
                legacyKeyWrapper = EphemeralAesGcmKeyWrapper(),
                envelopeWriter = { file, bytes ->
                    if (failNextWrite) {
                        throw IOException("Injected disk write failure")
                    }
                    writeBytesAtomically(file, bytes, syncFd = true)
                },
                secureRandom = SecureRandom(),
            )

        val originalKey = manager.getOrCreateDatabaseKey()
        val envelopeFile = File(tempDir, KeystoreDatabaseKeyManager.ENVELOPE_FILE_NAME)
        val originalEnvelopeBytes = envelopeFile.readBytes()

        failNextWrite = true
        val rotationResult = manager.rotateWrappingKey()
        assertTrue(rotationResult is WrappingKeyRotationResult.Failed)
        rotationResult as WrappingKeyRotationResult.Failed
        assertEquals(DatabaseKeyFailureReason.IO_ERROR, rotationResult.reason)

        // New v2 alias was cleaned up and v1 alias + original envelope remain intact
        assertNull(keyStore.getKey("privatesms_sqlcipher_wrapping_key_v2"))
        assertTrue(keyStore.getKey("privatesms_sqlcipher_wrapping_key_v1") != null)
        assertArrayEquals(originalEnvelopeBytes, envelopeFile.readBytes())

        failNextWrite = false
        val reloaded = manager.tryGetOrCreateDatabaseKey() as DatabaseKeyResult.Success
        assertArrayEquals(originalKey, reloaded.keyBytes)
        assertEquals(1, reloaded.wrappingKeyVersion)
    }

    @Test
    fun `rotation rolls back cleanly when post-write verification fails`() {
        val keyStore = InMemoryWrappingKeyStore()
        var corruptNextWrite = false
        val manager =
            KeystoreDatabaseKeyManager(
                noBackupDir = tempDir,
                keyStore = keyStore,
                legacyKeyWrapper = EphemeralAesGcmKeyWrapper(),
                envelopeWriter = { file, bytes ->
                    val payload =
                        if (corruptNextWrite) {
                            bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 0xFF).toByte() }
                        } else {
                            bytes
                        }
                    writeBytesAtomically(file, payload, syncFd = true)
                },
                secureRandom = SecureRandom(),
            )

        val originalKey = manager.getOrCreateDatabaseKey()
        val envelopeFile = File(tempDir, KeystoreDatabaseKeyManager.ENVELOPE_FILE_NAME)
        val originalEnvelopeBytes = envelopeFile.readBytes()

        corruptNextWrite = true
        val rotationResult = manager.rotateWrappingKey()
        assertTrue(rotationResult is WrappingKeyRotationResult.Failed)
        rotationResult as WrappingKeyRotationResult.Failed
        assertEquals(DatabaseKeyFailureReason.AEAD_TAG_MISMATCH, rotationResult.reason)

        // Original envelope bytes were restored and broken v2 alias was deleted
        assertNull(keyStore.getKey("privatesms_sqlcipher_wrapping_key_v2"))
        assertArrayEquals(originalEnvelopeBytes, envelopeFile.readBytes())

        corruptNextWrite = false
        val reloaded = manager.tryGetOrCreateDatabaseKey() as DatabaseKeyResult.Success
        assertArrayEquals(originalKey, reloaded.keyBytes)
        assertEquals(1, reloaded.wrappingKeyVersion)
    }

    @Test
    fun `typed unwrap reports corrupt envelope, tampered ciphertext, version AAD tamper, and missing alias`() {
        val keyStore = InMemoryWrappingKeyStore()
        val manager = createManager(tempDir, keyStore)
        assertEquals(DatabaseKeyHealth.Uninitialized, manager.inspectKeyHealth())

        manager.getOrCreateDatabaseKey()
        val envelopeFile = File(tempDir, KeystoreDatabaseKeyManager.ENVELOPE_FILE_NAME)
        val validBytes = envelopeFile.readBytes()

        // 1. Tampered ciphertext -> AEAD_TAG_MISMATCH
        val tamperedCiphertext = validBytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 0xAA).toByte() }
        envelopeFile.writeBytes(tamperedCiphertext)
        val aeadFailure = manager.tryGetOrCreateDatabaseKey() as DatabaseKeyResult.Failure
        assertEquals(DatabaseKeyFailureReason.AEAD_TAG_MISMATCH, aeadFailure.reason)
        val aeadHealth = manager.inspectKeyHealth() as DatabaseKeyHealth.Corrupted
        assertEquals(DatabaseKeyFailureReason.AEAD_TAG_MISMATCH, aeadHealth.reason)

        // 2. Truncated envelope -> ENVELOPE_CORRUPTED
        envelopeFile.writeBytes(byteArrayOf(2, 0, 0, 0, 1))
        val truncatedFailure = manager.tryGetOrCreateDatabaseKey() as DatabaseKeyResult.Failure
        assertEquals(DatabaseKeyFailureReason.ENVELOPE_CORRUPTED, truncatedFailure.reason)

        // 3. Unsupported envelope version -> ENVELOPE_CORRUPTED
        envelopeFile.writeBytes(ByteArray(64) { 99 })
        val versionFailure = manager.tryGetOrCreateDatabaseKey() as DatabaseKeyResult.Failure
        assertEquals(DatabaseKeyFailureReason.ENVELOPE_CORRUPTED, versionFailure.reason)

        // 4. Version header tampered on v2 envelope (AAD mismatch) -> AEAD_TAG_MISMATCH
        keyStore.createKey(DatabaseMasterKeyPolicy.policyForWrappingKeyVersion(2))
        val versionTampered = validBytes.copyOf()
        ByteBuffer.wrap(versionTampered, 1, 4).putInt(2)
        envelopeFile.writeBytes(versionTampered)
        val aadFailure = manager.tryGetOrCreateDatabaseKey() as DatabaseKeyResult.Failure
        assertEquals(DatabaseKeyFailureReason.AEAD_TAG_MISMATCH, aadFailure.reason)

        // 5. Missing Keystore alias -> KEYSTORE_KEY_MISSING
        envelopeFile.writeBytes(validBytes)
        keyStore.deleteKey("privatesms_sqlcipher_wrapping_key_v1")
        val missingAliasFailure = manager.tryGetOrCreateDatabaseKey() as DatabaseKeyResult.Failure
        assertEquals(DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING, missingAliasFailure.reason)
        assertEquals("privatesms_sqlcipher_wrapping_key_v1", missingAliasFailure.wrappingKeyAlias)

        // 6. KeyStoreException -> KEYSTORE_ERROR
        keyStore.failGetKeyWith = KeyStoreException("Simulated OEM keystore reset")
        val ksError = manager.tryGetOrCreateDatabaseKey() as DatabaseKeyResult.Failure
        assertEquals(DatabaseKeyFailureReason.KEYSTORE_ERROR, ksError.reason)
    }

    @Test
    fun `staging envelope supports stage, read, promote, discard, and corrupted reset`() {
        val keyStore = InMemoryWrappingKeyStore()
        val manager = createManager(tempDir, keyStore)
        val initialKey = manager.getOrCreateDatabaseKey()
        assertFalse(manager.hasStagedDatabaseKey())
        assertNull(manager.readStagedDatabaseKey())

        // Stage a new 256-bit key
        val stagedRawKey = DatabaseMasterKeyPolicy.generateRandomDatabaseKey()
        val stageResult = manager.stageDatabaseKeyForRekey(stagedRawKey)
        assertTrue(stageResult is DatabaseKeyResult.Success)
        assertTrue(manager.hasStagedDatabaseKey())
        val healthWithStaging = manager.inspectKeyHealth() as DatabaseKeyHealth.Healthy
        assertTrue(healthWithStaging.hasOrphanedStagingEnvelope)

        // Read staged key matches
        val readStaged = manager.readStagedDatabaseKey() as DatabaseKeyResult.Success
        assertArrayEquals(stagedRawKey, readStaged.keyBytes)

        // Active key is still initialKey until promoted
        assertArrayEquals(initialKey, manager.getOrCreateDatabaseKey())

        // Promote staging -> active
        val promoted = manager.promoteStagedDatabaseKey(stagedRawKey)
        assertTrue(promoted is DatabaseKeyResult.Success)
        assertFalse(manager.hasStagedDatabaseKey())
        assertArrayEquals(stagedRawKey, manager.getOrCreateDatabaseKey())

        // Stage & discard
        val discardKey = DatabaseMasterKeyPolicy.generateRandomDatabaseKey()
        assertTrue(manager.stageDatabaseKeyForRekey(discardKey) is DatabaseKeyResult.Success)
        assertTrue(manager.discardStagedDatabaseKey())
        assertFalse(manager.hasStagedDatabaseKey())
        assertArrayEquals(stagedRawKey, manager.getOrCreateDatabaseKey())

        // Corrupt active envelope and reset explicitly
        val envelopeFile = File(tempDir, KeystoreDatabaseKeyManager.ENVELOPE_FILE_NAME)
        envelopeFile.writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(manager.tryGetOrCreateDatabaseKey() is DatabaseKeyResult.Failure)

        val reset = manager.resetCorruptedKeyEnvelope() as DatabaseKeyResult.Success
        assertEquals(32, reset.keyBytes.size)
        assertNotEquals(stagedRawKey.toList(), reset.keyBytes.toList())
        assertArrayEquals(reset.keyBytes, manager.getOrCreateDatabaseKey())
    }

    private fun createManager(
        dir: File,
        keyStore: DatabaseWrappingKeyStore,
    ): KeystoreDatabaseKeyManager =
        KeystoreDatabaseKeyManager(
            noBackupDir = dir,
            keyStore = keyStore,
            legacyKeyWrapper = EphemeralAesGcmKeyWrapper(),
            envelopeWriter = { file, bytes -> writeBytesAtomically(file, bytes, syncFd = true) },
            secureRandom = SecureRandom(),
        )

    private class InMemoryWrappingKeyStore : DatabaseWrappingKeyStore {
        private val keys = LinkedHashMap<String, SecretKey>()
        val createdPolicies = mutableListOf<DatabaseMasterKeyPolicy>()
        var failGetKeyWith: Throwable? = null

        override fun getKey(alias: String): SecretKey? {
            failGetKeyWith?.let { throw it }
            return keys[alias]
        }

        override fun getOrCreateKey(policy: DatabaseMasterKeyPolicy): SecretKey = keys[policy.keystoreAlias] ?: createKey(policy)

        override fun createKey(policy: DatabaseMasterKeyPolicy): SecretKey {
            validateNonBiometricAesGcmPolicy(
                userAuthenticationRequired = policy.userAuthenticationRequired,
                keySizeBits = policy.keySizeBits,
                gcmTagLengthBits = policy.gcmTagLengthBits,
                domainLabel = "SQLCipher master key",
            )
            createdPolicies += policy
            val key = KeyGenerator.getInstance("AES").apply { init(policy.keySizeBits) }.generateKey()
            keys[policy.keystoreAlias] = key
            return key
        }

        override fun deleteKey(alias: String): Boolean = keys.remove(alias) != null
    }
}
