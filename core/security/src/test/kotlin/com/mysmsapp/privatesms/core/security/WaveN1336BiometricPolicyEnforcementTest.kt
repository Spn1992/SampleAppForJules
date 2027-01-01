package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class WaveN1336BiometricPolicyEnforcementTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `disabled biometric unlock blocks all four bypass paths and preserves locked state`() {
        val mgr = createLockedDisabledBiometricSession()

        // 1. unlockAppWithBiometricSuccess must fail closed and keep App Lock locked
        assertThrows(IllegalStateException::class.java) {
            mgr.unlockAppWithBiometricSuccess()
        }
        assertFalse(mgr.isAppUnlocked.value)

        // 2. recoverHiddenVaultEntryPointsAfterBiometricVerification must fail closed and preserve Stealth Entry
        assertThrows(IllegalStateException::class.java) {
            mgr.recoverHiddenVaultEntryPointsAfterBiometricVerification()
        }
        assertTrue(mgr.isHideVaultEntryPointsEnabled.value)

        // 3. recordBiometricVerificationForAction(true) must fail closed and block configureVaultPin overwrite
        assertThrows(IllegalStateException::class.java) {
            mgr.recordBiometricVerificationForAction(allowPinConfiguration = true)
        }
        assertThrows(IllegalStateException::class.java) {
            mgr.configureVaultPin("654321".toCharArray(), hasExistingProtectedVaultItems = false)
        }

        // 4. setBiometricUnlockEnabled(true) while Vault is locked must fail closed
        assertThrows(IllegalStateException::class.java) {
            mgr.setBiometricUnlockEnabled(true)
        }
        assertFalse(mgr.isBiometricUnlockEnabled.value)

        // 5. unlockVaultWithBiometricSuccess must also fail closed
        assertThrows(IllegalStateException::class.java) {
            mgr.unlockVaultWithBiometricSuccess()
        }
        assertEquals(VaultSessionMode.LOCKED, mgr.vaultSessionMode.value)
        assertFalse(mgr.isUnlocked.value)

        // Original PIN remains intact
        assertTrue(mgr.verifyPinForAction("123456".toCharArray()))
    }

    @Test
    fun `rejected biometric calls do not clear failed attempt counter or throttle window`() {
        var nowMillis = 100_000L
        val mgr = createLockedDisabledBiometricSession(clockMillis = { nowMillis })

        assertFalse(mgr.unlockAppWithPin("000000".toCharArray()))
        assertEquals(1, mgr.failedAttempts.value)
        assertTrue(mgr.isThrottled(nowMillis))

        assertThrows(IllegalStateException::class.java) { mgr.unlockAppWithBiometricSuccess() }
        assertThrows(IllegalStateException::class.java) { mgr.unlockVaultWithBiometricSuccess() }
        assertThrows(IllegalStateException::class.java) { mgr.recordBiometricVerificationForAction(true) }
        assertThrows(IllegalStateException::class.java) {
            mgr.recoverHiddenVaultEntryPointsAfterBiometricVerification()
        }

        assertEquals(1, mgr.failedAttempts.value)
        assertTrue(mgr.isThrottled(nowMillis))
    }

    @Test
    fun `setBiometricUnlockEnabled(true) rejects decoy unlock and allows real unlock or no-PIN bootstrap`() {
        val mgr = createLockedDisabledBiometricSession(decoyPin = "999999")

        assertEquals(VaultSessionMode.UNLOCKED_DECOY, mgr.unlockVaultWithPinForMode("999999".toCharArray()))
        assertThrows(IllegalStateException::class.java) {
            mgr.setBiometricUnlockEnabled(true)
        }
        assertFalse(mgr.isBiometricUnlockEnabled.value)

        assertEquals(VaultSessionMode.UNLOCKED_REAL, mgr.unlockVaultWithPinForMode("123456".toCharArray()))
        mgr.setBiometricUnlockEnabled(true)
        assertTrue(mgr.isBiometricUnlockEnabled.value)

        val freshMgr = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        assertTrue(freshMgr.isBiometricUnlockEnabled.value)
        freshMgr.setBiometricUnlockEnabled(true)
        assertTrue(freshMgr.isBiometricUnlockEnabled.value)
    }

    @Test
    fun `enableBiometricUnlockWithPin verifies primary PIN, zeroizes buffers, persists, and keeps Vault locked`() {
        var nowMillis = 200_000L
        val wrappingKey = createTestWrappingKey()
        val store = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey })
        val mgr =
            createLockedDisabledBiometricSession(
                pinStore = store,
                clockMillis = { nowMillis },
                decoyPin = "999999",
            )

        val wrongPin = "000000".toCharArray()
        assertFalse(mgr.enableBiometricUnlockWithPin(wrongPin))
        assertTrue(wrongPin.all { it == '\u0000' })
        assertFalse(mgr.isBiometricUnlockEnabled.value)

        nowMillis += mgr.remainingThrottleMillis(nowMillis) + 1_000L
        val decoyPin = "999999".toCharArray()
        assertFalse(mgr.enableBiometricUnlockWithPin(decoyPin))
        assertTrue(decoyPin.all { it == '\u0000' })
        assertFalse(mgr.isBiometricUnlockEnabled.value)

        nowMillis += mgr.remainingThrottleMillis(nowMillis) + 1_000L
        val validPin = "123456".toCharArray()
        assertTrue(mgr.enableBiometricUnlockWithPin(validPin))
        assertTrue(validPin.all { it == '\u0000' })
        assertTrue(mgr.isBiometricUnlockEnabled.value)
        assertEquals(VaultSessionMode.LOCKED, mgr.vaultSessionMode.value)
        assertFalse(mgr.isUnlocked.value)
        assertFalse(mgr.isAppUnlocked.value)

        val reloaded =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                pbkdf2Iterations = 10_000,
            )
        assertTrue(reloaded.isBiometricUnlockEnabled.value)
    }
}

private fun createTestWrappingKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

private fun createLockedDisabledBiometricSession(
    pinStore: VaultPinStore = InMemoryVaultPinStore(),
    clockMillis: () -> Long = { 10_000L },
    decoyPin: String? = null,
): VaultAuthSessionManager =
    VaultAuthSessionManager(
        pinStore = pinStore,
        clockMillis = clockMillis,
        pbkdf2Iterations = 10_000,
    ).apply {
        configureVaultPin("123456".toCharArray(), hasExistingProtectedVaultItems = false)
        if (decoyPin != null) {
            configureDecoyVaultPin(decoyPin.toCharArray())
        }
        setHideVaultEntryPoints(true)
        setAppLockEnabled(true)
        setBiometricUnlockEnabled(false)
        lockSession()
    }
