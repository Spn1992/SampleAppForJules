package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.feature.backup.drive.VerifiedDriveArchiveBlobEntry
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1032VerifiedArchiveCachePersistenceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sharedPrefsBackupConfigRepository_persistsEvictsAndClearsVerifiedArchiveBlobIndexOnClearAll() {
        val context = RuntimeEnvironment.getApplication()
        val credentialStore = createCredentialStore()
        val prefs = context.getSharedPreferences("wave_n1032_cache_test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val repo =
            SharedPrefsBackupConfigRepository(
                context = context,
                prefs = prefs,
                credentialStore = credentialStore,
                registerErasureHook = false,
            )
        val index = repo.getVerifiedDriveArchiveBlobIndex()
        index.put(
            VerifiedDriveArchiveBlobEntry(
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                fileId = "arc-1",
                md5Checksum = "ABCDEF0123456789ABCDEF0123456789",
                sizeBytes = 4096L,
                referencedBlobStorageIds = setOf("A".repeat(64)),
            ),
        )
        index.put(
            VerifiedDriveArchiveBlobEntry(
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                fileId = "arc-2",
                md5Checksum = "11111111111111111111111111111111",
                sizeBytes = 2048L,
                referencedBlobStorageIds = setOf("b".repeat(64)),
            ),
        )

        val reloaded =
            SharedPrefsBackupConfigRepository(
                context = context,
                prefs = prefs,
                credentialStore = credentialStore,
                registerErasureHook = false,
            )
        val reloadedEntries = reloaded.getVerifiedDriveArchiveBlobIndex().getEntries(DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
        assertEquals(2, reloadedEntries.size)
        assertEquals("abcdef0123456789abcdef0123456789", reloadedEntries["arc-1"]?.md5Checksum)
        assertEquals(setOf("a".repeat(64)), reloadedEntries["arc-1"]?.referencedBlobStorageIds)

        reloaded.getVerifiedDriveArchiveBlobIndex().retainOnly(DriveSyncScopeMode.DRIVE_FILE_VISIBLE, setOf("arc-1"))
        assertEquals(
            setOf("arc-1"),
            reloaded.getVerifiedDriveArchiveBlobIndex().getEntries(DriveSyncScopeMode.DRIVE_FILE_VISIBLE).keys,
        )

        reloaded.clearAll()
        assertTrue(reloaded.getVerifiedDriveArchiveBlobIndex().getEntries(DriveSyncScopeMode.DRIVE_FILE_VISIBLE).isEmpty())
        assertTrue(
            prefs.getString(SharedPrefsBackupConfigRepository.KEY_VERIFIED_DRIVE_ARCHIVE_BLOB_INDEX, null).isNullOrEmpty(),
        )
    }

    private fun createCredentialStore(): KeystoreBackupCredentialStore {
        val key =
            KeyGenerator
                .getInstance("AES")
                .apply { init(256) }
                .generateKey()
        return KeystoreBackupCredentialStore(
            noBackupDir = tempFolder.newFolder("creds"),
            wrappingKeyProvider = { key },
        )
    }
}
