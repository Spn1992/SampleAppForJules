package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.Dispatchers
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
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupDataErasureHookTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createAesKey(): SecretKey =
        KeyGenerator
            .getInstance("AES")
            .apply { init(256) }
            .generateKey()

    @Test
    fun notifyAllAppDataErased_wipesBackupPrefsCredentialsOAuthRedirectAndDirectBootTriggers() {
        val context = RuntimeEnvironment.getApplication()
        val key = createAesKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds"),
                wrappingKeyProvider = { key },
            )
        val triggerStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = key
                    },
            )
        val repository =
            SharedPrefsBackupConfigRepository(
                context = context,
                credentialStore = credentialStore,
                directBootTriggerIndexStore = triggerStore,
                registerErasureHook = true,
            )

        try {
            seedBackupAndDirectBootState(repository, triggerStore, context)

            assertEquals(
                "app:/oauth2redirect?code=abc&state=oauth-state-1",
                context
                    .getSharedPreferences("privatesms_drive_oauth_redirect", Context.MODE_PRIVATE)
                    .getString("pending_redirect_uri", null),
            )
            assertEquals(1, triggerStore.readEntries().size)

            DatabaseDataErasureNotifier.notifyAllAppDataErased()

            assertNull(repository.getSafFolderConfig())
            assertFalse(repository.getDriveSyncStatus().enabled)
            assertNull(credentialStore.getPassphraseChars())
            assertNull(credentialStore.getPrintableRecoveryKey())
            assertNull(repository.getDriveAccessToken())
            assertNull(repository.getDriveRefreshToken())
            assertNull(repository.getPendingDriveOAuthRequest())
            assertNull(repository.consumePendingDriveOAuthRedirectUri())
            assertTrue(triggerStore.readEntries().isEmpty())
        } finally {
            repository.unregisterErasureHook()
        }
    }

    private fun seedBackupAndDirectBootState(
        repository: SharedPrefsBackupConfigRepository,
        triggerStore: DirectBootTriggerIndexStore,
        context: android.content.Context,
    ) {
        repository.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups",
                displayPath = "Documents/Backups",
                providerType = com.mysmsapp.privatesms.core.model.SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        repository.updateDriveSyncStatus(
            DriveSyncStatus(
                enabled = true,
                scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
            ),
        )
        repository.updatePassphraseChars("my-backup-pass".toCharArray())
        repository.getPrintableRecoveryKey()
        repository.updateDriveOAuthTokens(
            accessToken = "token-access-1",
            refreshToken = "token-refresh-1",
            expiresAtEpochMs = 1_800_000_000_000L,
        )
        repository.setPendingDriveOAuthRequest(
            PendingDriveOAuthRequest(
                state = "oauth-state-1",
                codeVerifier = "verifier-1",
                redirectUri = "app:/oauth2redirect",
                scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                createdAtEpochMs = 1_765_000_000_000L,
            ),
        )
        DriveOAuthRedirectBridge.deliverRedirect(
            uriString = "app:/oauth2redirect?code=abc&state=oauth-state-1",
            context = context,
            ioDispatcher = Dispatchers.Unconfined,
        )
        triggerStore.upsertEntry(
            DirectBootTriggerEntry(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = "22222222-2222-4222-8222-222222222222",
                triggerEpochMillis = 1_800_000_000_000L,
            ),
        )
    }
}
