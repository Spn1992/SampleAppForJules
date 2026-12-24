package com.mysmsapp.privatesms.core.security

import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class LauncherAliasPreferencesStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun ephemeralAesKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun keystoreStore_persistsSelectedPresetEncryptedAndReadsBack() {
        val dir = tempFolder.newFolder("launcher_prefs")
        val key = ephemeralAesKey()
        val store = KeystoreLauncherAliasPreferencesStore(noBackupDir = dir, wrappingKeyProvider = { key })

        assertEquals(LauncherIconPreset.DEFAULT, store.readSelectedPreset())

        store.writeSelectedPreset(LauncherIconPreset.CALCULATOR)
        val stateFile = File(dir, KeystoreLauncherAliasPreferencesStore.ENCRYPTED_STATE_FILE_NAME)
        assertTrue(stateFile.exists())
        // Ciphertext on disk must not expose plaintext preset key
        assertTrue(!stateFile.readText().contains("calculator"))

        val reloaded = KeystoreLauncherAliasPreferencesStore(noBackupDir = dir, wrappingKeyProvider = { key })
        assertEquals(LauncherIconPreset.CALCULATOR, reloaded.readSelectedPreset())

        reloaded.writeSelectedPreset(LauncherIconPreset.WEATHER)
        assertEquals(LauncherIconPreset.WEATHER, store.readSelectedPreset())

        reloaded.clear()
        assertEquals(LauncherIconPreset.DEFAULT, reloaded.readSelectedPreset())
    }

    @Test
    fun keystoreStore_recoversGracefullyToDefaultWhenStateFileIsCorrupted() {
        val dir = tempFolder.newFolder("launcher_prefs_corrupt")
        val key = ephemeralAesKey()
        val store = KeystoreLauncherAliasPreferencesStore(noBackupDir = dir, wrappingKeyProvider = { key })
        store.writeSelectedPreset(LauncherIconPreset.NOTES)

        val stateFile = File(dir, KeystoreLauncherAliasPreferencesStore.ENCRYPTED_STATE_FILE_NAME)
        stateFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))

        val reloaded = KeystoreLauncherAliasPreferencesStore(noBackupDir = dir, wrappingKeyProvider = { key })
        assertEquals(LauncherIconPreset.DEFAULT, reloaded.readSelectedPreset())
    }
}
