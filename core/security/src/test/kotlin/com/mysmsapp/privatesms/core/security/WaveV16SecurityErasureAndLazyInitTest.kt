package com.mysmsapp.privatesms.core.security

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class WaveV16SecurityErasureAndLazyInitTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testWrappingKey(): SecretKey =
        KeyGenerator
            .getInstance("AES")
            .apply { init(256) }
            .generateKey()

    @Test
    fun `KeystoreVaultPinStore clear deletes both state and keyset files`() {
        val dir = tempFolder.newFolder("vault_pin_erasure")
        val key = testWrappingKey()
        val store = KeystoreVaultPinStore(noBackupDir = dir, wrappingKeyProvider = { key })

        store.write(
            VaultPinRecord(
                saltBase64 = "c2FsdA==",
                pinHashBase64 = "aGFzaA==",
                appLockEnabled = true,
            ),
        )

        val stateFile = File(dir, KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME)
        val keysetFile = File(dir, KeystoreVaultPinStore.WRAPPED_KEYSET_FILE_NAME)
        assertTrue("Expected vault_pin_state.enc to exist after write", stateFile.exists())
        assertTrue("Expected vault_pin_keyset.enc to exist after write", keysetFile.exists())

        store.clear()

        assertFalse("Expected vault_pin_state.enc to be deleted on clear()", stateFile.exists())
        assertFalse("Expected vault_pin_keyset.enc to be deleted on clear()", keysetFile.exists())
        assertFalse(store.read().isPinConfigured)
    }

    @Test
    fun `KeystoreFinancePinStore clear deletes both state and keyset files`() {
        val dir = tempFolder.newFolder("finance_pin_erasure")
        val key = testWrappingKey()
        val store = KeystoreFinancePinStore(noBackupDir = dir, wrappingKeyProvider = { key })

        store.write(
            FinancePinRecord(
                financeLockEnabled = true,
                saltBase64 = "c2FsdA==",
                pinHashBase64 = "aGFzaA==",
            ),
        )

        val stateFile = File(dir, KeystoreFinancePinStore.ENCRYPTED_STATE_FILE_NAME)
        val keysetFile = File(dir, KeystoreFinancePinStore.WRAPPED_KEYSET_FILE_NAME)
        assertTrue("Expected finance_pin_state.enc to exist after write", stateFile.exists())
        assertTrue("Expected finance_pin_keyset.enc to exist after write", keysetFile.exists())

        store.clear()

        assertFalse("Expected finance_pin_state.enc to be deleted on clear()", stateFile.exists())
        assertFalse("Expected finance_pin_keyset.enc to be deleted on clear()", keysetFile.exists())
        assertFalse(store.read().isPinConfigured)
    }

    @Test
    fun `VaultAuthSessionManager clearForErasure resets state and deletes encrypted PIN files`() =
        runBlocking {
            val dir = tempFolder.newFolder("vault_session_erasure")
            val key = testWrappingKey()
            val store = KeystoreVaultPinStore(noBackupDir = dir, wrappingKeyProvider = { key })
            val manager =
                VaultAuthSessionManager(
                    pinStore = store,
                    pbkdf2Iterations = 1_000,
                )
            manager.awaitHydration()
            manager.configureVaultPin("1234".toCharArray())
            manager.setAppLockEnabled(true)
            manager.flushPendingPersistence()

            assertTrue(manager.isPinConfigured.value)
            assertTrue(manager.isAppLockEnabled.value)
            assertTrue(File(dir, KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME).exists())
            assertTrue(File(dir, KeystoreVaultPinStore.WRAPPED_KEYSET_FILE_NAME).exists())

            manager.clearForErasure()

            assertFalse(manager.isPinConfigured.value)
            assertFalse(manager.isAppLockEnabled.value)
            assertFalse(manager.isUnlocked.value)
            assertFalse(manager.isAppUnlocked.value)
            assertFalse(manager.unlockVaultWithPin("1234".toCharArray()))
            assertFalse(File(dir, KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME).exists())
            assertFalse(File(dir, KeystoreVaultPinStore.WRAPPED_KEYSET_FILE_NAME).exists())
        }

    @Test
    fun `FinanceAuthSessionManager clearForErasure resets state and deletes encrypted PIN files`() =
        runBlocking {
            val dir = tempFolder.newFolder("finance_session_erasure")
            val key = testWrappingKey()
            val store = KeystoreFinancePinStore(noBackupDir = dir, wrappingKeyProvider = { key })
            val manager =
                FinanceAuthSessionManager(
                    pinStore = store,
                    pbkdf2Iterations = 1_000,
                )
            manager.awaitHydration()
            manager.configureFinancePin("4321".toCharArray())
            manager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            manager.flushPendingPersistence()

            assertTrue(manager.isPinConfigured.value)
            assertTrue(manager.isFinanceLockEnabled.value)
            assertTrue(File(dir, KeystoreFinancePinStore.ENCRYPTED_STATE_FILE_NAME).exists())
            assertTrue(File(dir, KeystoreFinancePinStore.WRAPPED_KEYSET_FILE_NAME).exists())

            manager.clearForErasure()

            assertFalse(manager.isPinConfigured.value)
            assertFalse(manager.isFinanceLockEnabled.value)
            assertFalse(manager.isFinanceUnlocked.value)
            assertFalse(manager.unlockWithPin("4321".toCharArray()))
            assertFalse(File(dir, KeystoreFinancePinStore.ENCRYPTED_STATE_FILE_NAME).exists())
            assertFalse(File(dir, KeystoreFinancePinStore.WRAPPED_KEYSET_FILE_NAME).exists())
        }

    @Test
    fun `security stores defer noBackupFilesDir and deviceProtectedStorageContext out of DI construction`() {
        val noBackupDir = tempFolder.newFolder("lazy_no_backup")
        val noBackupCalls = AtomicInteger(0)
        val deviceProtectedCalls = AtomicInteger(0)
        val trackingContext =
            object : ContextWrapper(null) {
                override fun getNoBackupFilesDir(): File {
                    noBackupCalls.incrementAndGet()
                    return noBackupDir
                }

                override fun createDeviceProtectedStorageContext(): Context {
                    deviceProtectedCalls.incrementAndGet()
                    return this
                }
            }
        val key = testWrappingKey()

        KeystoreVaultPinStore(trackingContext)
        KeystoreFinancePinStore(trackingContext)
        KeystoreBackupCredentialStore(trackingContext)
        DirectBootTriggerIndexStore(
            context = trackingContext,
            wrappingKeyProvider =
                object : DirectBootWrappingKeyProvider {
                    override fun getOrCreateWrappingKey(): SecretKey = key
                },
        )

        assertEquals(
            "Constructing Keystore* stores must not touch noBackupFilesDir synchronously",
            0,
            noBackupCalls.get(),
        )
        assertEquals(
            "Constructing DirectBootTriggerIndexStore must not call createDeviceProtectedStorageContext synchronously",
            0,
            deviceProtectedCalls.get(),
        )
    }
}
