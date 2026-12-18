package com.mysmsapp.privatesms.core.security

import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CredentialAndTriggerErasureTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createAesKey(): SecretKey =
        KeyGenerator
            .getInstance("AES")
            .apply { init(256) }
            .generateKey()

    @Test
    fun keystoreBackupCredentialStore_clearAllWipesSecretsAndKeysetFiles() {
        val dir = tempFolder.newFolder("backup_creds")
        val key = createAesKey()
        val store = KeystoreBackupCredentialStore(noBackupDir = dir, wrappingKeyProvider = { key })

        store.setPassphraseChars("test-passphrase-123".toCharArray())
        store.setPrintableRecoveryKey("ABCD-EFGH-IJKL-MNOP")
        store.setDriveOAuthTokens(
            accessToken = "token-access-1",
            refreshToken = "token-refresh-1",
            expiresAtEpochMs = 1_800_000_000_000L,
        )
        store.setPendingDriveOAuthRequest(
            PendingDriveOAuthRequestSnapshot(
                state = "oauth-state-1",
                codeVerifier = "verifier-1",
                redirectUri = "app:/oauth2redirect",
                scopeModeName = "APP_DATA_FOLDER",
                createdAtEpochMs = 1_700_000_000_000L,
            ),
        )

        val stateFile = File(dir, KeystoreBackupCredentialStore.ENCRYPTED_SECRETS_FILE_NAME)
        val keysetFile = File(dir, KeystoreBackupCredentialStore.WRAPPED_KEYSET_FILE_NAME)
        assertTrue(stateFile.exists())
        assertTrue(keysetFile.exists())

        store.clearAll()

        assertFalse(stateFile.exists())
        assertFalse(keysetFile.exists())
        assertNull(store.getPassphraseChars())
        assertNull(store.getPrintableRecoveryKey())
        assertNull(store.getDriveAccessToken())
        assertNull(store.getDriveOAuthTokens().refreshToken)
        assertNull(store.getPendingDriveOAuthRequest())
    }

    @Test
    fun directBootTriggerIndexStore_clearWipesIndexAndKeyFiles() {
        val context = RuntimeEnvironment.getApplication()
        val key = createAesKey()
        val store =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = key
                    },
            )

        store.upsertEntry(
            DirectBootTriggerEntry(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = "11111111-1111-4111-8111-111111111111",
                triggerEpochMillis = 1_800_000_000_000L,
            ),
        )
        assertEquals(1, store.readEntries().size)
        assertTrue(store.indexFile().exists())
        val wrappedKeyFile = File(store.storageDirectory(), DirectBootTriggerIndexStore.WRAPPED_KEY_FILE_NAME)
        assertTrue(wrappedKeyFile.exists())

        store.clear()

        assertFalse(store.indexFile().exists())
        assertFalse(wrappedKeyFile.exists())
        assertTrue(store.readEntries().isEmpty())
    }
}
