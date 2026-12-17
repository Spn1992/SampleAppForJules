package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class SecurityInternalHelpersTest {
    @TempDir
    lateinit var tempDir: File

    private fun testWrappingKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `writeBytesAtomically persists and overwrites with syncFd false without leaving tmp file`() {
        val target = File(File(tempDir, "nested/dir"), "payload.bin")
        val initial = "initial-bytes".toByteArray(StandardCharsets.UTF_8)
        writeBytesAtomically(target, initial, syncFd = false)

        assertTrue(target.exists())
        assertArrayEquals(initial, target.readBytes())
        assertFalse(File(target.parentFile, "${target.name}.tmp").exists())

        val updated = "updated-bytes-v2".toByteArray(StandardCharsets.UTF_8)
        writeBytesAtomically(target, updated, syncFd = false)
        assertArrayEquals(updated, target.readBytes())
        assertFalse(File(target.parentFile, "${target.name}.tmp").exists())
    }

    @Test
    fun `writeBytesAtomically persists and overwrites with syncFd true without leaving tmp file`() {
        val target = File(File(tempDir, "synced/dir"), "synced_payload.bin")
        val initial = "synced-initial".toByteArray(StandardCharsets.UTF_8)
        writeBytesAtomically(target, initial, syncFd = true)

        assertTrue(target.exists())
        assertArrayEquals(initial, target.readBytes())
        assertFalse(File(target.parentFile, "${target.name}.tmp").exists())

        val updated = "synced-updated-v2".toByteArray(StandardCharsets.UTF_8)
        writeBytesAtomically(target, updated, syncFd = true)
        assertArrayEquals(updated, target.readBytes())
        assertFalse(File(target.parentFile, "${target.name}.tmp").exists())
    }

    @Test
    fun `WrappedTinkAeadKeysetStore persists keyset across instances caches Aead and rejects tampering`() {
        val wrappingKey = testWrappingKey()
        val keysetFile = File(tempDir, "wrapped_keyset.enc")
        val aad = "privatesms:test:aad:v1".toByteArray(StandardCharsets.UTF_8)
        val plaintext = "sensitive-secret-payload".toByteArray(StandardCharsets.UTF_8)

        val store1 =
            WrappedTinkAeadKeysetStore(
                keysetFile = keysetFile,
                wrappingKeyProvider = { wrappingKey },
            )
        val aead1 = store1.getOrCreateAead()
        assertSame(aead1, store1.getOrCreateAead())
        assertTrue(keysetFile.exists())

        val ciphertext = aead1.encrypt(plaintext, aad)

        // Fresh store instance reloads the same persisted keyset and decrypts cleanly
        val store2 =
            WrappedTinkAeadKeysetStore(
                keysetFile = keysetFile,
                wrappingKeyProvider = { wrappingKey },
            )
        val aead2 = store2.getOrCreateAead()
        assertArrayEquals(plaintext, aead2.decrypt(ciphertext, aad))

        // Tampering with the wrapped keyset file must fail authentication when no recovery callback is set
        val tampered =
            keysetFile.readBytes().also { bytes ->
                bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0xFF).toByte()
            }
        keysetFile.writeBytes(tampered)

        val store3 =
            WrappedTinkAeadKeysetStore(
                keysetFile = keysetFile,
                wrappingKeyProvider = { wrappingKey },
            )
        assertThrows(GeneralSecurityException::class.java) {
            store3.getOrCreateAead()
        }
    }

    @Test
    fun `WrappedTinkAeadKeysetStore invokes corruption recovery callback and regenerates keyset`() {
        val wrappingKey = testWrappingKey()
        val keysetFile = File(tempDir, "recoverable_keyset.enc")
        keysetFile.writeBytes("corrupted-envelope".toByteArray(StandardCharsets.UTF_8))

        val recoveryInvocations = AtomicInteger(0)
        val store =
            WrappedTinkAeadKeysetStore(
                keysetFile = keysetFile,
                wrappingKeyProvider = { wrappingKey },
                onCorruptedKeyset = {
                    recoveryInvocations.incrementAndGet()
                    keysetFile.delete()
                },
            )
        val aead = store.getOrCreateAead()
        assertEquals(1, recoveryInvocations.get())
        assertTrue(keysetFile.exists())

        val aad = "aad".toByteArray(StandardCharsets.UTF_8)
        val data = "fresh-data".toByteArray(StandardCharsets.UTF_8)
        assertArrayEquals(data, aead.decrypt(aead.encrypt(data, aad), aad))
    }

    @Test
    fun `validateNonBiometricAesGcmPolicy enforces non-biometric 256-bit AES-GCM with 128-bit tag`() {
        validateNonBiometricAesGcmPolicy(
            userAuthenticationRequired = false,
            keySizeBits = 256,
            gcmTagLengthBits = 128,
            domainLabel = "Test wrapping key",
        )

        assertThrows(IllegalArgumentException::class.java) {
            validateNonBiometricAesGcmPolicy(
                userAuthenticationRequired = true,
                keySizeBits = 256,
                gcmTagLengthBits = 128,
                domainLabel = "Test wrapping key",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateNonBiometricAesGcmPolicy(
                userAuthenticationRequired = false,
                keySizeBits = 128,
                gcmTagLengthBits = 128,
                domainLabel = "Test wrapping key",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateNonBiometricAesGcmPolicy(
                userAuthenticationRequired = false,
                keySizeBits = 256,
                gcmTagLengthBits = 96,
                domainLabel = "Test wrapping key",
            )
        }
    }

    @Test
    fun `KeystoreAesGcmHelper generates 256-bit AES key on headless JVM when allowJvmFallback is true`() {
        val key =
            KeystoreAesGcmHelper.getOrCreateWrappingKey(
                alias = "test_alias_v1",
                keySizeBits = 256,
                preferStrongBoxWhenAvailable = true,
                context = null,
                allowJvmFallback = true,
            )
        assertEquals("AES", key.algorithm)
        assertEquals(32, key.encoded.size)

        assertThrows(IllegalArgumentException::class.java) {
            KeystoreAesGcmHelper.getOrCreateWrappingKey(
                alias = "test_alias_v1",
                keySizeBits = 128,
                allowJvmFallback = true,
            )
        }
    }

    @Test
    fun `PinAuthSessionCore zeroizes newly generated salt and input PIN on write failure`() {
        var persisted = FinancePinRecord()
        var failWrites = false
        val capturedSalts = mutableListOf<ByteArray>()
        var nextSaltByte: Byte = 1

        val core =
            PinAuthSessionCore(
                adapter =
                    object : PinSessionAdapter<FinancePinRecord> {
                        override fun readRecord(): FinancePinRecord = persisted

                        override fun writeRecord(record: FinancePinRecord) {
                            if (failWrites) {
                                throw IOException("Simulated write failure")
                            }
                            persisted = record
                        }

                        override fun extractSnapshot(record: FinancePinRecord): PinCredentialSnapshot =
                            PinCredentialSnapshot(
                                saltBase64 = record.saltBase64,
                                pinHashBase64 = record.pinHashBase64,
                                pbkdf2Iterations = record.pbkdf2Iterations,
                                failedAttempts = record.failedAttempts,
                                throttledUntilMillis = record.throttledUntilMillis,
                            )

                        override fun buildRecord(snapshot: PinCredentialSnapshot): FinancePinRecord =
                            FinancePinRecord(
                                financeLockEnabled = true,
                                saltBase64 = snapshot.saltBase64,
                                pinHashBase64 = snapshot.pinHashBase64,
                                pbkdf2Iterations = snapshot.pbkdf2Iterations,
                                failedAttempts = snapshot.failedAttempts,
                                throttledUntilMillis = snapshot.throttledUntilMillis,
                            )

                        override fun onHydratedFailureLocked() = Unit

                        override fun onHydratedRecordLocked(
                            record: FinancePinRecord,
                            hasReadError: Boolean,
                        ) = Unit

                        override fun hasPersistedCredentialLocked(
                            hasReadError: Boolean,
                            hasPinMaterial: Boolean,
                        ): Boolean = hasPinMaterial

                        override fun onStatePublishedLocked(hasReadError: Boolean) = Unit
                    },
                clockMillis = { 1_000L },
                pbkdf2Iterations = 10_000,
                ioDispatcher = Dispatchers.Unconfined,
                saltGenerator = {
                    val value = nextSaltByte++
                    ByteArray(16) { value }.also { capturedSalts.add(it) }
                },
            )

        core.configurePin(
            pin = "1234".toCharArray(),
            domainLabel = "Test PIN",
            requireAuthorizedLocked = {},
        )
        assertEquals(1, capturedSalts.size)
        assertTrue(capturedSalts[0].all { it == 1.toByte() })

        failWrites = true
        val failedPin = "5678".toCharArray()
        assertThrows(IOException::class.java) {
            core.configurePin(
                pin = failedPin,
                domainLabel = "Test PIN",
                requireAuthorizedLocked = {},
            )
        }
        assertEquals(2, capturedSalts.size)
        assertTrue(failedPin.all { it == '\u0000' })
        // Newly generated salt must be zeroized on rollback while previous salt remains intact
        assertTrue(capturedSalts[1].all { it == 0.toByte() })
        assertTrue(capturedSalts[0].all { it == 1.toByte() })

        failWrites = false
        assertTrue(core.verifyPin("1234".toCharArray()) { _, _ -> })
    }

    @Test
    fun `configureVaultPin rolls back in-memory credentials and zeroizes input PIN on write failure`() {
        val delegate = InMemoryVaultPinStore()
        var failWrites = false
        val flakeyStore =
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = delegate.policy

                override fun read(): VaultPinRecord = delegate.read()

                override fun write(record: VaultPinRecord) {
                    if (failWrites) {
                        throw IOException("Simulated disk full during Vault PIN write")
                    }
                    delegate.write(record)
                }

                override fun clear() = delegate.clear()
            }

        val session =
            VaultAuthSessionManager(
                pinStore = flakeyStore,
                pbkdf2Iterations = 10_000,
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1234".toCharArray())
        val recordBeforeFailure = delegate.read()

        failWrites = true
        val newPinAttempt = "5678".toCharArray()
        assertThrows(IOException::class.java) {
            session.configureVaultPin(newPinAttempt)
        }
        assertTrue(newPinAttempt.all { it == '\u0000' })
        assertEquals(recordBeforeFailure, delegate.read())

        failWrites = false
        session.lockSession()
        assertFalse(session.unlockVaultWithPin("5678".toCharArray()))
        session.unlockVaultWithBiometricSuccess()
        session.lockSession()
        assertTrue(session.unlockVaultWithPin("1234".toCharArray()))
    }

    @Test
    fun `KeystoreVaultPinStore ignores legacy financeLockEnabled field in existing encrypted state`() {
        val wrappingKey = testWrappingKey()
        val keysetStore =
            WrappedTinkAeadKeysetStore(
                keysetFile = File(tempDir, KeystoreVaultPinStore.WRAPPED_KEYSET_FILE_NAME),
                wrappingKeyProvider = { wrappingKey },
            )
        val aead = keysetStore.getOrCreateAead()
        val legacyJson =
            """{"saltBase64":"AQIDBAUGBwgJCgsMDQ4PEA==","pinHashBase64":"AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=","pbkdf2Iterations":10000,"failedAttempts":1,"throttledUntilMillis":42000,"financeLockEnabled":true,"appLockEnabled":true}"""
        val ciphertext =
            aead.encrypt(
                legacyJson.toByteArray(StandardCharsets.UTF_8),
                "privatesms_vault_pin_state_v1".toByteArray(StandardCharsets.UTF_8),
            )
        writeBytesAtomically(File(tempDir, KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME), ciphertext)

        val record =
            KeystoreVaultPinStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { wrappingKey },
            ).read()
        assertTrue(record.isPinConfigured)
        assertTrue(record.appLockEnabled)
        assertEquals(1, record.failedAttempts)
        assertEquals(42_000L, record.throttledUntilMillis)
    }

    @Test
    fun `EncryptedJsonFileStore round-trips encrypted JSON clears state and rejects tampering in strict mode`() {
        val wrappingKey = testWrappingKey()
        val keysetFile = File(tempDir, "json_store_keyset.enc")
        val stateFile = File(tempDir, "json_store_state.enc")
        val aad = "privatesms:json_store:test:v1".toByteArray(StandardCharsets.UTF_8)

        val store =
            EncryptedJsonFileStore(
                keysetFile = keysetFile,
                stateFile = stateFile,
                wrappingKeyProvider = { wrappingKey },
                serializer = FinancePinRecord.serializer(),
                aad = aad,
                defaultValue = { FinancePinRecord() },
            )

        // Missing file returns default without creating keyset or state file.
        assertEquals(FinancePinRecord(), store.read())
        assertFalse(keysetFile.exists())
        assertFalse(stateFile.exists())

        val expected =
            FinancePinRecord(
                financeLockEnabled = true,
                saltBase64 = "c2FsdC1zZWNyZXQ=",
                pinHashBase64 = "aGFzaC1zZWNyZXQ=",
                failedAttempts = 2,
                throttledUntilMillis = 99_000L,
            )
        store.write(expected)
        assertTrue(keysetFile.exists())
        assertTrue(stateFile.exists())
        val rawOnDisk = String(stateFile.readBytes(), StandardCharsets.UTF_8)
        assertFalse(rawOnDisk.contains("c2FsdC1zZWNyZXQ="))
        assertFalse(rawOnDisk.contains("aGFzaC1zZWNyZXQ="))

        // Reopen with fresh instance and verify round-trip + update.
        val reopened =
            EncryptedJsonFileStore(
                keysetFile = keysetFile,
                stateFile = stateFile,
                wrappingKeyProvider = { wrappingKey },
                serializer = FinancePinRecord.serializer(),
                aad = aad,
                defaultValue = { FinancePinRecord() },
            )
        assertEquals(expected, reopened.read())
        reopened.update { it.copy(failedAttempts = 3) }
        assertEquals(3, reopened.read().failedAttempts)

        // Wrong AAD must fail AEAD verification in strict mode.
        val wrongAadStore =
            EncryptedJsonFileStore(
                keysetFile = keysetFile,
                stateFile = stateFile,
                wrappingKeyProvider = { wrappingKey },
                serializer = FinancePinRecord.serializer(),
                aad = "wrong-aad".toByteArray(StandardCharsets.UTF_8),
                defaultValue = { FinancePinRecord() },
            )
        assertThrows(GeneralSecurityException::class.java) {
            wrongAadStore.read()
        }

        reopened.clear()
        assertFalse(stateFile.exists())
        assertEquals(FinancePinRecord(), reopened.read())
    }

    @Test
    fun `EncryptedJsonFileStore with recoverOnCorruption quarantines tampered state and sets recovery signal`() {
        val wrappingKey = testWrappingKey()
        val keysetFile = File(tempDir, "recoverable_json_keyset.enc")
        val stateFile = File(tempDir, "recoverable_json_state.enc")
        val aad = "privatesms:json_store:recoverable:v1".toByteArray(StandardCharsets.UTF_8)

        val store =
            EncryptedJsonFileStore(
                keysetFile = keysetFile,
                stateFile = stateFile,
                wrappingKeyProvider = { wrappingKey },
                serializer = FinancePinRecord.serializer(),
                aad = aad,
                defaultValue = { FinancePinRecord() },
                recoverOnCorruption = true,
            )

        store.updateIfChanged(writeIfMissing = true) { it.copy(financeLockEnabled = true) }
        assertTrue(store.read().financeLockEnabled)

        stateFile.writeBytes("tampered-ciphertext".toByteArray(StandardCharsets.UTF_8))
        assertEquals(FinancePinRecord(), store.read())
        assertTrue(store.consumeRecoverySignal())
        assertFalse(store.consumeRecoverySignal())
        assertTrue(
            tempDir.listFiles().orEmpty().any {
                it.name.startsWith("${stateFile.name}.corrupt.")
            },
        )
    }
}
