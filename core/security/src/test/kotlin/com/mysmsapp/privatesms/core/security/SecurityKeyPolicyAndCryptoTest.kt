package com.mysmsapp.privatesms.core.security

import android.security.keystore.KeyProperties
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecurityKeyPolicyAndCryptoTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun keystoreMasterKeyPolicy_isExplicitlyIndependentOfBiometricEnrollment() {
        val sqlCipherPolicy = KeystoreMasterKeyPolicy.describePolicy(KeystoreMasterKeyPolicy.SQLCIPHER_WRAPPER_ALIAS)
        val tinkPolicy = KeystoreMasterKeyPolicy.describePolicy(KeystoreMasterKeyPolicy.TINK_KEYSET_WRAPPER_ALIAS)

        assertFalse(sqlCipherPolicy.userAuthenticationRequired)
        assertFalse(sqlCipherPolicy.invalidatedByBiometricEnrollment)
        assertEquals(256, sqlCipherPolicy.keySizeBits)
        assertEquals(KeyProperties.BLOCK_MODE_GCM, sqlCipherPolicy.blockMode)

        assertFalse(tinkPolicy.userAuthenticationRequired)
        assertFalse(tinkPolicy.invalidatedByBiometricEnrollment)

        val spec =
            KeystoreMasterKeyPolicy.buildKeyGenParameterSpec(
                alias = KeystoreMasterKeyPolicy.SQLCIPHER_WRAPPER_ALIAS,
                preferStrongBox = false,
            )
        assertFalse(spec.isUserAuthenticationRequired)
        assertFalse(spec.isInvalidatedByBiometricEnrollment)
    }

    @Test
    @Config(sdk = [26])
    fun keystoreMasterKeyPolicy_api26_disablesBiometricInvalidationWithoutCallingStrongBox() {
        val spec =
            KeystoreMasterKeyPolicy.buildKeyGenParameterSpec(
                alias = KeystoreMasterKeyPolicy.SQLCIPHER_WRAPPER_ALIAS,
                preferStrongBox = true,
            )
        assertFalse(spec.isUserAuthenticationRequired)
        assertFalse(spec.isInvalidatedByBiometricEnrollment)
    }

    @Test
    fun sqlCipherPassphraseManager_persistsAndReloads256BitKeyWithoutPlaintextOnDisk() {
        val dir = tempFolder.newFolder("keys")
        val wrapper = EphemeralAesGcmKeyWrapper()
        val manager1 = SqlCipherPassphraseManager(dir, wrapper)
        val key1 = manager1.getOrCreateDatabaseKey()
        assertEquals(32, key1.size)

        val wrappedDiskBytes = File(dir, "sqlcipher_db_key_v1.bin").readBytes()
        assertFalse(wrappedDiskBytes.decodeToString().contains(key1.decodeToString()))

        val manager2 = SqlCipherPassphraseManager(dir, wrapper)
        val key2 = manager2.getOrCreateDatabaseKey()
        assertArrayEquals(key1, key2)
    }

    @Test
    fun keystoreDatabaseKeyManager_migratesLegacySqlCipherKeyWithoutDataLoss() {
        val noBackupDir = tempFolder.newFolder("no_backup")
        val legacyDir = File(noBackupDir, "keystore_wrapped").apply { mkdirs() }
        val wrapper = EphemeralAesGcmKeyWrapper()

        // Seed a legacy SqlCipherPassphraseManager key before sqlcipher_master_key.enc exists
        val legacyManager = SqlCipherPassphraseManager(legacyDir, wrapper)
        val legacyKey = legacyManager.getOrCreateDatabaseKey()
        assertEquals(32, legacyKey.size)
        assertTrue(File(legacyDir, "sqlcipher_db_key_v1.bin").exists())

        val canonicalKeyFile = File(noBackupDir, "sqlcipher_master_key.enc")
        assertFalse(canonicalKeyFile.exists())

        // KeystoreDatabaseKeyManager falls back to the legacy wrapped key and migrates it once
        val wrappingSecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val unifiedManager =
            KeystoreDatabaseKeyManager(
                noBackupDir = noBackupDir,
                wrappingKeySupplier = { wrappingSecretKey },
                legacyKeyWrapper = wrapper,
            )
        val migratedKey = unifiedManager.getOrCreateDatabaseKey()
        assertArrayEquals(
            "Migrated key must match legacy sqlcipher_db_key_v1.bin bytes exactly",
            legacyKey,
            migratedKey,
        )
        assertTrue(
            "One-time migration must persist sqlcipher_master_key.enc",
            canonicalKeyFile.exists(),
        )

        // Subsequent calls read directly from sqlcipher_master_key.enc even if legacy file is absent
        File(legacyDir, "sqlcipher_db_key_v1.bin").delete()
        val reloadedKey = unifiedManager.getOrCreateDatabaseKey()
        assertArrayEquals(legacyKey, reloadedKey)
    }

    @Test
    fun tinkStreamingAttachmentCrypto_encryptsVerifiesAndDetectsTampering() {
        val filesDir = tempFolder.newFolder("app_files")
        val crypto = TinkStreamingAttachmentCrypto(filesDir, EphemeralAesGcmKeyWrapper())
        val sampleMedia = ByteArray(128 * 1024) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }

        val metadata =
            crypto.encryptAndVerifyAttachment(
                plaintextSource = ByteArrayInputStream(sampleMedia),
                associatedData = "mms:101:pdu:55:part:1:image/jpeg",
                attachmentFileStem = "photo_101",
            )

        assertEquals(sampleMedia.size.toLong(), metadata.plaintextByteSize)
        assertNotEquals(metadata.plaintextSha256, metadata.ciphertextSha256)
        assertTrue(crypto.ciphertextAttachmentExists(metadata.relativeFilePath))

        val decryptedOut = ByteArrayOutputStream()
        crypto.decryptAndVerifyAttachment(metadata, decryptedOut)
        assertArrayEquals(sampleMedia, decryptedOut.toByteArray())

        // Corrupt a single byte of ciphertext and confirm decryption rejects tampering
        val rawFile = File(filesDir, metadata.relativeFilePath)
        val tampered = rawFile.readBytes().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x55).toByte() }
        rawFile.writeBytes(tampered)

        try {
            crypto.decryptAndVerifyAttachment(metadata, ByteArrayOutputStream())
            fail("Expected AttachmentCryptoException on tampered ciphertext")
        } catch (_: AttachmentCryptoException) {
            // Expected
        }
    }

    @Test
    fun tinkStreamingAttachmentCrypto_cleansUpStagingFilesOnFlushFailure() {
        val filesDir = tempFolder.newFolder("flush_fail_files")
        val failingCrypto =
            TinkStreamingAttachmentCrypto(
                appFilesDir = filesDir,
                keyWrapper = EphemeralAesGcmKeyWrapper(),
                diskFlushHook =
                    AttachmentDiskFlushHook { _, _, _ ->
                        throw IOException("Injected ENOSPC during FileDescriptor.sync()")
                    },
            )

        try {
            failingCrypto.encryptAndVerifyAttachment(
                plaintextSource = ByteArrayInputStream("confidential-mms-bytes".encodeToByteArray()),
                associatedData = "mms:aad",
                attachmentFileStem = "aborted_part",
            )
            fail("Expected AttachmentCryptoException when disk flush fails")
        } catch (_: AttachmentCryptoException) {
            // Expected
        }

        assertTrue(failingCrypto.listStoredCiphertextFiles().isEmpty())
        val attachmentsDir = File(filesDir, TinkStreamingAttachmentCrypto.VAULT_ATTACHMENTS_DIR_NAME)
        val leftoverFiles = attachmentsDir.listFiles()?.toList().orEmpty()
        assertTrue("No .tink or .tmp files may remain after failure", leftoverFiles.isEmpty())
    }

    @Test
    fun vaultAuthSessionManager_enforcesPinHashThrottlingAndAutoLock() {
        var now = 1_000_000L
        val session =
            VaultAuthSessionManager(
                clockMillis = { now },
                inactivityTimeoutMillis = 60_000L,
                pbkdf2Iterations = 20_000,
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("7391".toCharArray())
        session.lockSession()
        assertFalse(session.isUnlocked.value)

        // Wrong PIN triggers backoff throttle
        assertFalse(session.unlockVaultWithPin("0000".toCharArray()))
        // Immediate retry with right PIN during 2s backoff is throttled
        assertFalse(session.unlockVaultWithPin("7391".toCharArray()))

        now += 3_000L
        assertTrue(session.unlockVaultWithPin("7391".toCharArray()))
        assertTrue(session.isUnlocked.value)

        // Advance past inactivity timeout
        now += 61_000L
        session.checkAutoLockOnTimeout()
        assertFalse(session.isUnlocked.value)
    }
}
