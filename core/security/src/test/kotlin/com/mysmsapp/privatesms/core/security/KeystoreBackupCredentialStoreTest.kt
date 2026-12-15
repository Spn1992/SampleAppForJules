package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.charset.StandardCharsets
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class KeystoreBackupCredentialStoreTest {
    @TempDir
    lateinit var tempDir: File

    private fun testWrappingKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `credential wrapping key policy enforces unattended non-biometric AES-256-GCM`() {
        val policy = BackupCredentialKeyPolicy()
        assertFalse(policy.userAuthenticationRequired)
        assertEquals(256, policy.keySizeBits)
        assertEquals(128, policy.gcmTagLengthBits)
        assertTrue(policy.preferStrongBoxWhenAvailable)

        assertThrows(IllegalArgumentException::class.java) {
            BackupCredentialKeyPolicy(userAuthenticationRequired = true)
        }
    }

    @Test
    fun `encrypts secrets with Tink Aead in noBackupDir without storing plaintext and rejects tampering`() {
        val wrappingKey = testWrappingKey()
        val store =
            KeystoreBackupCredentialStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { wrappingKey },
            )

        val passphrase = "super-secret-backup-passphrase".toCharArray()
        val recoveryKey = "ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345-6789"
        val oauthToken = "ya29.a0AfH6SM_test_drive_token_12345"

        store.setPassphraseChars(passphrase)
        store.setPrintableRecoveryKey(recoveryKey)
        store.setDriveAccessToken(oauthToken)

        // Verify raw ciphertext files on disk contain zero plaintext secrets.
        val keysetFile = File(tempDir, KeystoreBackupCredentialStore.WRAPPED_KEYSET_FILE_NAME)
        val secretsFile = File(tempDir, KeystoreBackupCredentialStore.ENCRYPTED_SECRETS_FILE_NAME)
        assertTrue(keysetFile.exists())
        assertTrue(secretsFile.exists())
        val rawSecretsText = String(secretsFile.readBytes(), StandardCharsets.UTF_8)
        assertFalse(rawSecretsText.contains("super-secret-backup-passphrase"))
        assertFalse(rawSecretsText.contains(recoveryKey))
        assertFalse(rawSecretsText.contains(oauthToken))

        // Re-open with a brand new store instance to verify persistence across restarts.
        val reopened =
            KeystoreBackupCredentialStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { wrappingKey },
            )
        assertArrayEquals(passphrase, reopened.getPassphraseChars())
        assertEquals(recoveryKey, reopened.getPrintableRecoveryKey())
        assertEquals(oauthToken, reopened.getDriveAccessToken())

        // Tampering with ciphertext must fail AEAD authentication, quarantine the file, and recover cleanly.
        val tampered =
            secretsFile.readBytes().also { bytes ->
                bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0xFF).toByte()
            }
        secretsFile.writeBytes(tampered)
        assertNull(reopened.getPassphraseChars())
        assertTrue(reopened.consumeCredentialRecoverySignal())
        assertFalse(reopened.consumeCredentialRecoverySignal())
        assertTrue(
            tempDir.listFiles().orEmpty().any {
                it.name.startsWith("${KeystoreBackupCredentialStore.ENCRYPTED_SECRETS_FILE_NAME}.corrupt.")
            },
        )
    }

    @Test
    fun `corrupted keyset and secrets files quarantine and recover with fresh keyset without throwing`() {
        val wrappingKey = testWrappingKey()
        val store =
            KeystoreBackupCredentialStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { wrappingKey },
            )
        store.setPassphraseChars("initial-pass".toCharArray())
        store.setPrintableRecoveryKey("INIT-1111-2222-3333")

        val keysetFile = File(tempDir, KeystoreBackupCredentialStore.WRAPPED_KEYSET_FILE_NAME)
        val secretsFile = File(tempDir, KeystoreBackupCredentialStore.ENCRYPTED_SECRETS_FILE_NAME)
        keysetFile.writeBytes("corrupted-keyset-bytes".toByteArray(StandardCharsets.UTF_8))
        secretsFile.writeBytes("corrupted-secrets-bytes".toByteArray(StandardCharsets.UTF_8))

        val reopened =
            KeystoreBackupCredentialStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { wrappingKey },
            )
        assertNull(reopened.getPrintableRecoveryKey())
        assertTrue(reopened.consumeCredentialRecoverySignal())
        assertTrue(
            tempDir.listFiles().orEmpty().any {
                it.name.startsWith("${KeystoreBackupCredentialStore.WRAPPED_KEYSET_FILE_NAME}.corrupt.")
            },
        )
        assertTrue(
            tempDir.listFiles().orEmpty().any {
                it.name.startsWith("${KeystoreBackupCredentialStore.ENCRYPTED_SECRETS_FILE_NAME}.corrupt.")
            },
        )

        // Fresh credentials can now be persisted and read back cleanly.
        reopened.setPrintableRecoveryKey("FRESH-RECOVERY-KEY-9999")
        assertEquals("FRESH-RECOVERY-KEY-9999", reopened.getPrintableRecoveryKey())
    }

    @Test
    fun `keystore wrapping key reset recovers cleanly without uncaught security exception`() {
        val originalKey = testWrappingKey()
        val store =
            KeystoreBackupCredentialStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { originalKey },
            )
        store.setDriveAccessToken("ya29.old_token")

        val resetKey = testWrappingKey()
        val afterReset =
            KeystoreBackupCredentialStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { resetKey },
            )
        assertNull(afterReset.getDriveAccessToken())
        assertTrue(afterReset.consumeCredentialRecoverySignal())

        afterReset.setDriveAccessToken("ya29.reconnected_token")
        assertEquals("ya29.reconnected_token", afterReset.getDriveAccessToken())
    }

    @Test
    fun `migrateIfAbsent seals missing fields without overwriting existing encrypted secrets`() {
        val wrappingKey = testWrappingKey()
        val store =
            KeystoreBackupCredentialStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { wrappingKey },
            )

        store.setPassphraseChars("already-encrypted-pass".toCharArray())
        store.migrateIfAbsent(
            BackupCredentialsSnapshot(
                passphrase = "legacy-passphrase",
                printableRecoveryKey = "LEGACY-RECOVERY-KEY-1234",
                driveAccessToken = "legacy-oauth-token",
            ),
        )

        assertArrayEquals("already-encrypted-pass".toCharArray(), store.getPassphraseChars())
        assertEquals("LEGACY-RECOVERY-KEY-1234", store.getPrintableRecoveryKey())
        assertEquals("legacy-oauth-token", store.getDriveAccessToken())
    }

    @Test
    fun `persists and clears pending PKCE OAuth request encrypted at rest without plaintext leakage`() {
        val wrappingKey = testWrappingKey()
        val store =
            KeystoreBackupCredentialStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { wrappingKey },
            )
        val pending =
            PendingDriveOAuthRequestSnapshot(
                state = "pkce-state-secret-xyz",
                codeVerifier = "pkce-verifier-secret-987654321",
                redirectUri = "com.mysmsapp.privatesms.debug:/oauth2redirect",
                scopeModeName = "DRIVE_FILE_VISIBLE",
                createdAtEpochMs = 1_765_000_000_000L,
            )
        assertFalse(pending.toString().contains("pkce-state-secret-xyz"))
        assertFalse(pending.toString().contains("pkce-verifier-secret-987654321"))

        store.setPendingDriveOAuthRequest(pending)

        val secretsFile = File(tempDir, KeystoreBackupCredentialStore.ENCRYPTED_SECRETS_FILE_NAME)
        val rawSecretsText = String(secretsFile.readBytes(), StandardCharsets.UTF_8)
        assertFalse(rawSecretsText.contains("pkce-state-secret-xyz"))
        assertFalse(rawSecretsText.contains("pkce-verifier-secret-987654321"))

        val reopened =
            KeystoreBackupCredentialStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { wrappingKey },
            )
        assertEquals(pending, reopened.getPendingDriveOAuthRequest())

        reopened.setPendingDriveOAuthRequest(null)
        assertNull(reopened.getPendingDriveOAuthRequest())
    }
}
