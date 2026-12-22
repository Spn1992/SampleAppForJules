package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class PinIntrusionAuditLogTest {
    @TempDir
    lateinit var tempDir: File

    private fun testWrappingKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Serializable
    private data class LegacyVaultPinRecord(
        val saltBase64: String? = null,
        val pinHashBase64: String? = null,
        val pbkdf2Iterations: Int = 10_000,
        val failedAttempts: Int = 0,
        val throttledUntilMillis: Long = 0L,
        val appLockEnabled: Boolean = false,
        val inactivityTimeoutMillis: Long = VaultAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
    )

    @Serializable
    private data class LegacyFinancePinRecord(
        val financeLockEnabled: Boolean = false,
        val saltBase64: String? = null,
        val pinHashBase64: String? = null,
        val pbkdf2Iterations: Int = 10_000,
        val failedAttempts: Int = 0,
        val throttledUntilMillis: Long = 0L,
    )

    private fun newVaultSession(
        wrappingKey: SecretKey,
        clock: () -> Long,
    ): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
            clockMillis = clock,
            pbkdf2Iterations = 10_000,
        )

    private fun newFinanceSession(
        wrappingKey: SecretKey,
        clock: () -> Long,
    ): FinanceAuthSessionManager =
        FinanceAuthSessionManager(
            pinStore = KeystoreFinancePinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
            clockMillis = clock,
            pbkdf2Iterations = 10_000,
        )

    @Test
    fun `vault failed attempts record surface and timestamp and survive restart without plaintext on disk`() {
        val wrappingKey = testWrappingKey()
        var now = 1_700_000_000_000L

        val session1 = newVaultSession(wrappingKey) { now }
        session1.unlockVaultWithBiometricSuccess()
        session1.configureVaultPin("4829".toCharArray())
        session1.lockSession()

        assertFalse(session1.unlockVaultWithPin("1111".toCharArray()))
        val t1 = now
        now += 5_000L
        assertFalse(session1.unlockAppWithPin("2222".toCharArray()))
        val t2 = now
        now += 10_000L
        assertFalse(session1.verifyPinForAction("3333".toCharArray()))
        val t3 = now

        val expectedEntries =
            listOf(
                PinIntrusionAuditEntry(timestampMillis = t1, surface = PinIntrusionSurface.VAULT),
                PinIntrusionAuditEntry(timestampMillis = t2, surface = PinIntrusionSurface.APP_LOCK),
                PinIntrusionAuditEntry(timestampMillis = t3, surface = PinIntrusionSurface.ACTION_ONLY),
            )
        assertEquals(3, session1.unacknowledgedFailedAttempts.value)
        assertEquals(expectedEntries, session1.intrusionAuditEntries.value)

        val stateFile = File(tempDir, KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME)
        val rawDiskText = String(stateFile.readBytes(), StandardCharsets.UTF_8)
        listOf("1111", "2222", "3333", "4829", t1.toString(), t2.toString(), t3.toString()).forEach { secret ->
            assertFalse(rawDiskText.contains(secret))
        }

        val session2 = newVaultSession(wrappingKey) { now }
        assertEquals(3, session2.unacknowledgedFailedAttempts.value)
        assertEquals(expectedEntries, session2.intrusionAuditEntries.value)
    }

    @Test
    fun `vault unlock preserves audit log while acknowledge and clear persist independently`() {
        val wrappingKey = testWrappingKey()
        var now = 1_710_000_000_000L

        val session1 = newVaultSession(wrappingKey) { now }
        session1.unlockVaultWithBiometricSuccess()
        session1.configureVaultPin("4829".toCharArray())
        session1.lockSession()
        assertFalse(session1.unlockVaultWithPin("1111".toCharArray()))
        val t1 = now
        val expectedEntries = listOf(PinIntrusionAuditEntry(timestampMillis = t1, surface = PinIntrusionSurface.VAULT))

        // PIN unlock resets backoff throttle while preserving audit log & unacknowledged count
        now += 10_000L
        assertTrue(session1.unlockVaultWithPin("4829".toCharArray()))
        assertEquals(0, session1.failedAttempts.value)
        assertEquals(0L, session1.throttledUntilMillis.value)
        assertEquals(1, session1.unacknowledgedFailedAttempts.value)
        assertEquals(expectedEntries, session1.intrusionAuditEntries.value)

        // Biometric unlock also preserves audit log & unacknowledged count
        session1.lockSession()
        session1.unlockVaultWithBiometricSuccess()
        assertEquals(1, session1.unacknowledgedFailedAttempts.value)
        assertEquals(expectedEntries, session1.intrusionAuditEntries.value)

        // Acknowledge resets only unacknowledged counter across restart
        session1.acknowledgeIntrusionAlerts()
        val session2 = newVaultSession(wrappingKey) { now }
        assertEquals(0, session2.unacknowledgedFailedAttempts.value)
        assertEquals(expectedEntries, session2.intrusionAuditEntries.value)

        // Clear removes all stored audit entries across restart
        session2.clearIntrusionAuditLog()
        val session3 = newVaultSession(wrappingKey) { now }
        assertEquals(0, session3.unacknowledgedFailedAttempts.value)
        assertTrue(session3.intrusionAuditEntries.value.isEmpty())
    }

    @Test
    fun `ring buffer caps persisted intrusion entries at 20 while preserving unacknowledged count`() {
        val wrappingKey = testWrappingKey()
        var now = 1_750_000_000_000L

        val session1 =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        session1.unlockVaultWithBiometricSuccess()
        session1.configureVaultPin("9012".toCharArray())
        session1.lockSession()

        val recordedTimestamps = mutableListOf<Long>()
        repeat(25) { index ->
            now += 70_000L
            recordedTimestamps.add(now)
            val surfaceOk =
                when (index % 3) {
                    0 -> session1.unlockVaultWithPin("0000".toCharArray())
                    1 -> session1.unlockAppWithPin("0000".toCharArray())
                    else -> session1.verifyPinForAction("0000".toCharArray())
                }
            assertFalse(surfaceOk)
        }

        assertEquals(25, session1.unacknowledgedFailedAttempts.value)
        assertEquals(PinIntrusionAuditEntry.MAX_AUDIT_ENTRIES, session1.intrusionAuditEntries.value.size)
        assertEquals(
            recordedTimestamps.takeLast(PinIntrusionAuditEntry.MAX_AUDIT_ENTRIES),
            session1.intrusionAuditEntries.value.map { it.timestampMillis },
        )

        // Survives restart capped at latest 20
        val session2 =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        assertEquals(25, session2.unacknowledgedFailedAttempts.value)
        assertEquals(PinIntrusionAuditEntry.MAX_AUDIT_ENTRIES, session2.intrusionAuditEntries.value.size)
        assertEquals(
            recordedTimestamps.takeLast(PinIntrusionAuditEntry.MAX_AUDIT_ENTRIES),
            session2.intrusionAuditEntries.value.map { it.timestampMillis },
        )
    }

    @Test
    fun `finance intrusion log records FINANCE surface, persists across unlock, and stays isolated from vault`() {
        val vaultKey = testWrappingKey()
        val financeKey = testWrappingKey()
        var now = 1_760_000_000_000L

        val vaultSession =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { vaultKey }),
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        val financeSession =
            FinanceAuthSessionManager(
                pinStore = KeystoreFinancePinStore(noBackupDir = tempDir, wrappingKeyProvider = { financeKey }),
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )

        vaultSession.unlockVaultWithBiometricSuccess()
        vaultSession.configureVaultPin("1111".toCharArray())
        vaultSession.lockSession()

        financeSession.configureFinancePin("2222".toCharArray())
        financeSession.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)

        // Fail Finance PIN twice
        assertFalse(financeSession.unlockWithPin("9999".toCharArray()))
        val f1 = now
        now += 5_000L
        assertFalse(financeSession.unlockWithPin("8888".toCharArray()))
        val f2 = now

        // Vault must remain completely unaffected
        assertEquals(0, vaultSession.unacknowledgedFailedAttempts.value)
        assertTrue(vaultSession.intrusionAuditEntries.value.isEmpty())

        // Finance records FINANCE surface
        val expectedFinanceEntries =
            listOf(
                PinIntrusionAuditEntry(timestampMillis = f1, surface = PinIntrusionSurface.FINANCE),
                PinIntrusionAuditEntry(timestampMillis = f2, surface = PinIntrusionSurface.FINANCE),
            )
        assertEquals(2, financeSession.unacknowledgedFailedAttempts.value)
        assertEquals(expectedFinanceEntries, financeSession.intrusionAuditEntries.value)

        // Biometric unlock resets throttle but preserves Finance audit log
        financeSession.unlockWithBiometricSuccess()
        assertEquals(0, financeSession.failedAttempts.value)
        assertEquals(0L, financeSession.throttledUntilMillis.value)
        assertEquals(2, financeSession.unacknowledgedFailedAttempts.value)
        assertEquals(expectedFinanceEntries, financeSession.intrusionAuditEntries.value)

        // Restart preserves Finance audit log
        val financeReloaded =
            FinanceAuthSessionManager(
                pinStore = KeystoreFinancePinStore(noBackupDir = tempDir, wrappingKeyProvider = { financeKey }),
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        assertEquals(2, financeReloaded.unacknowledgedFailedAttempts.value)
        assertEquals(expectedFinanceEntries, financeReloaded.intrusionAuditEntries.value)

        // Dismiss banner then clear history
        financeReloaded.acknowledgeIntrusionAlerts()
        assertEquals(0, financeReloaded.unacknowledgedFailedAttempts.value)
        assertEquals(expectedFinanceEntries, financeReloaded.intrusionAuditEntries.value)

        financeReloaded.clearIntrusionAuditLog()
        assertEquals(0, financeReloaded.unacknowledgedFailedAttempts.value)
        assertTrue(financeReloaded.intrusionAuditEntries.value.isEmpty())
    }

    @Test
    fun `legacy encrypted VaultPinRecord JSON deserializes cleanly with empty audit log`() {
        val vaultKey = testWrappingKey()
        EncryptedJsonFileStore(
            keysetFile = File(tempDir, KeystoreVaultPinStore.WRAPPED_KEYSET_FILE_NAME),
            stateFile = File(tempDir, KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME),
            wrappingKeyProvider = { vaultKey },
            serializer = LegacyVaultPinRecord.serializer(),
            aad = "privatesms_vault_pin_state_v1".toByteArray(StandardCharsets.UTF_8),
            defaultValue = { LegacyVaultPinRecord() },
        ).write(
            LegacyVaultPinRecord(
                saltBase64 = "AQIDBAUGBwgJCgsMDQ4PEA==",
                pinHashBase64 = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
                pbkdf2Iterations = 10_000,
                failedAttempts = 2,
                throttledUntilMillis = 50_000L,
                appLockEnabled = true,
            ),
        )

        val vaultSession = newVaultSession(vaultKey) { 1_700_000_000_000L }
        assertTrue(vaultSession.isPinConfigured.value)
        assertFalse(vaultSession.hasPinStorageReadError.value)
        assertEquals(2, vaultSession.failedAttempts.value)
        assertEquals(0, vaultSession.unacknowledgedFailedAttempts.value)
        assertTrue(vaultSession.intrusionAuditEntries.value.isEmpty())
    }

    @Test
    fun `legacy encrypted FinancePinRecord JSON deserializes cleanly with empty audit log`() {
        val financeKey = testWrappingKey()
        EncryptedJsonFileStore(
            keysetFile = File(tempDir, KeystoreFinancePinStore.WRAPPED_KEYSET_FILE_NAME),
            stateFile = File(tempDir, KeystoreFinancePinStore.ENCRYPTED_STATE_FILE_NAME),
            wrappingKeyProvider = { financeKey },
            serializer = LegacyFinancePinRecord.serializer(),
            aad = "privatesms_finance_pin_state_v1".toByteArray(StandardCharsets.UTF_8),
            defaultValue = { LegacyFinancePinRecord() },
        ).write(
            LegacyFinancePinRecord(
                financeLockEnabled = true,
                saltBase64 = "AQIDBAUGBwgJCgsMDQ4PEA==",
                pinHashBase64 = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
                pbkdf2Iterations = 10_000,
                failedAttempts = 1,
                throttledUntilMillis = 25_000L,
            ),
        )

        val financeSession = newFinanceSession(financeKey) { 1_700_000_000_000L }
        assertTrue(financeSession.isPinConfigured.value)
        assertFalse(financeSession.hasPinStorageReadError.value)
        assertEquals(1, financeSession.failedAttempts.value)
        assertEquals(0, financeSession.unacknowledgedFailedAttempts.value)
        assertTrue(financeSession.intrusionAuditEntries.value.isEmpty())
    }

    @Test
    fun `clearForErasure wipes Vault and Finance audit logs and deletes all encrypted files`() {
        val vaultKey = testWrappingKey()
        val financeKey = testWrappingKey()
        val timestamp = 1_780_123_456_789L

        val vaultSession =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { vaultKey }),
                clockMillis = { timestamp },
                pbkdf2Iterations = 10_000,
            )
        vaultSession.unlockVaultWithBiometricSuccess()
        vaultSession.configureVaultPin("1234".toCharArray())
        vaultSession.lockSession()
        assertFalse(vaultSession.unlockVaultWithPin("0000".toCharArray()))
        assertEquals(1, vaultSession.unacknowledgedFailedAttempts.value)
        assertEquals(1, vaultSession.intrusionAuditEntries.value.size)

        val financeSession =
            FinanceAuthSessionManager(
                pinStore = KeystoreFinancePinStore(noBackupDir = tempDir, wrappingKeyProvider = { financeKey }),
                clockMillis = { timestamp },
                pbkdf2Iterations = 10_000,
            )
        financeSession.configureFinancePin("5678".toCharArray())
        financeSession.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        assertFalse(financeSession.unlockWithPin("9999".toCharArray()))
        assertEquals(1, financeSession.unacknowledgedFailedAttempts.value)
        assertEquals(1, financeSession.intrusionAuditEntries.value.size)

        vaultSession.clearForErasure()
        financeSession.clearForErasure()

        assertEquals(0, vaultSession.unacknowledgedFailedAttempts.value)
        assertTrue(vaultSession.intrusionAuditEntries.value.isEmpty())
        assertEquals(0, financeSession.unacknowledgedFailedAttempts.value)
        assertTrue(financeSession.intrusionAuditEntries.value.isEmpty())

        assertFalse(File(tempDir, KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME).exists())
        assertFalse(File(tempDir, KeystoreVaultPinStore.WRAPPED_KEYSET_FILE_NAME).exists())
        assertFalse(File(tempDir, KeystoreFinancePinStore.ENCRYPTED_STATE_FILE_NAME).exists())
        assertFalse(File(tempDir, KeystoreFinancePinStore.WRAPPED_KEYSET_FILE_NAME).exists())

        // No residual files in tempDir contain the timestamp
        val residualFiles = tempDir.listFiles().orEmpty()
        assertTrue(residualFiles.none { it.readText(StandardCharsets.UTF_8).contains(timestamp.toString()) })
    }

    @Test
    fun `pre-hydration clearIntrusionAuditLog overrides stale disk audit entries on flush`() =
        runBlocking {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val diskRecord =
                VaultPinRecord(
                    saltBase64 = "AQIDBAUGBwgJCgsMDQ4PEA==",
                    pinHashBase64 = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
                    pbkdf2Iterations = 10_000,
                    unacknowledgedFailedAttempts = 2,
                    intrusionAuditEntries =
                        listOf(
                            PinIntrusionAuditEntry(1_700_000_001_000L, PinIntrusionSurface.VAULT),
                            PinIntrusionAuditEntry(1_700_000_002_000L, PinIntrusionSurface.APP_LOCK),
                        ),
                )
            var latestPersisted = diskRecord
            val store =
                object : VaultPinStore {
                    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                    override fun read(): VaultPinRecord {
                        readStarted.countDown()
                        allowRead.await(5, TimeUnit.SECONDS)
                        return latestPersisted
                    }

                    override fun write(record: VaultPinRecord) {
                        latestPersisted = record
                    }

                    override fun clear() {
                        latestPersisted = VaultPinRecord()
                    }
                }
            val executor = Executors.newSingleThreadExecutor { Thread(it, "audit-prehydrate-io") }
            try {
                val session =
                    VaultAuthSessionManager(
                        pinStore = store,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertFalse(session.isAuthStateHydrated.value)

                session.clearIntrusionAuditLog()
                allowRead.countDown()
                session.flushPendingPersistence()

                assertEquals(0, session.unacknowledgedFailedAttempts.value)
                assertTrue(session.intrusionAuditEntries.value.isEmpty())
                assertEquals(0, latestPersisted.unacknowledgedFailedAttempts)
                assertTrue(latestPersisted.intrusionAuditEntries.isEmpty())
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }
}
