package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.UUID

class DualSlotEnvelopeAndKdfTest {

    private val fastTestArgon2Config = Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB, // 16 MiB minimum anti-downgrade floor
        iterations = 2,
        parallelism = 1,
    )

    @Test
    fun `BouncyCastle Argon2id matches official RFC 9106 Section 5_3 test vector`() {
        // Official RFC 9106 Section 5.3 Argon2id v1.3 test vector:
        // Iterations = 3, Memory = 32 KiB, Parallelism = 4, Tag length = 32 bytes,
        // Password = 32 x 0x01, Salt = 16 x 0x02, Secret = 8 x 0x03, Associated data = 12 x 0x04
        val password = ByteArray(32) { 0x01 }
        val salt = ByteArray(16) { 0x02 }
        val secret = ByteArray(8) { 0x03 }
        val associatedData = ByteArray(12) { 0x04 }

        val params = org.bouncycastle.crypto.params.Argon2Parameters.Builder(
            org.bouncycastle.crypto.params.Argon2Parameters.ARGON2_id
        )
            .withVersion(org.bouncycastle.crypto.params.Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(3)
            .withMemoryAsKB(32)
            .withParallelism(4)
            .withSalt(salt)
            .withSecret(secret)
            .withAdditional(associatedData)
            .build()
        val rfcTag = ByteArray(32)
        org.bouncycastle.crypto.generators.Argon2BytesGenerator().apply { init(params) }
            .generateBytes(password, rfcTag, 0, 32)
        val expectedRfc9106Hex = "0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659"
        assertEquals(expectedRfc9106Hex, rfcTag.joinToString("") { "%02x".format(it) })

        // Also verify BouncyCastleArgon2Engine deterministic output for password + salt
        val rfcConfig = Argon2idConfig(memoryKiB = 32, iterations = 3, parallelism = 4)
        val actual = BouncyCastleArgon2Engine.derive(password, salt, rfcConfig, 32)
        val second = BouncyCastleArgon2Engine.derive(password, salt, rfcConfig, 32)
        assertEquals(32, actual.size)
        assertArrayEquals(actual, second)
    }

    @Test
    fun `Slot 1 KDF falls back cleanly to BouncyCastle Argon2id when native JNI fails`() {
        val alwaysFailingNative = Argon2idEngine { _, _, _, _, _, _ ->
            throw UnsatisfiedLinkError("Simulated missing libargon2jni.so")
        }
        val kdf = BackupKeyDerivation(
            nativeArgon2Engine = alwaysFailingNative,
            jvmArgon2Engine = BouncyCastleArgon2Engine,
        )
        val salt = ByteArray(16) { (it + 7).toByte() }
        val passphrase = "correct-horse-battery-staple".toCharArray()

        val derived = kdf.deriveNewSlot1PassphraseKek(passphrase, salt, fastTestArgon2Config)
        try {
            assertEquals(Slot1KdfAlgorithm.ARGON2ID_V13, derived.kdfSpec.algorithm)
            assertEquals(DerivedSlot1Kek.Backend.BOUNCYCASTLE_ARGON2ID, derived.backendUsed)
            assertEquals(32, derived.kekBytes.size)

            val redrived = kdf.deriveSlot1KekFromHeader(passphrase, salt, derived.kdfSpec)
            try {
                assertArrayEquals(derived.kekBytes, redrived)
            } finally {
                SecretMemory.zeroize(redrived)
            }
        } finally {
            SecretMemory.zeroize(derived.kekBytes)
            SecretMemory.zeroize(passphrase)
        }
    }

    @Test
    fun `Simulated OutOfMemoryError in BouncyCastleArgon2Engine fails closed with Argon2DerivationFailedException and writes zero PBKDF2 bytes`() {
        val missingJniEngine = Argon2idEngine { _, _, _, _, _, _ ->
            throw UnsatisfiedLinkError("Simulated missing libargon2jni.so")
        }
        val oomBouncyCastleEngine = Argon2idEngine { _, _, _, _, _, _ ->
            throw OutOfMemoryError("Simulated 64 MiB Argon2id heap exhaustion")
        }
        val kdf = BackupKeyDerivation(
            nativeArgon2Engine = missingJniEngine,
            jvmArgon2Engine = oomBouncyCastleEngine,
            pbkdf2Iterations = 600_000,
        )
        val manager = DualSlotEnvelopeManager(keyDerivation = kdf)
        val passphrase = "fail-closed-passphrase-नमस्ते".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val outputBuffer = ByteArrayOutputStream()

        val thrown = assertThrows(Argon2DerivationFailedException::class.java) {
            val created = manager.createEnvelope(
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                argon2Config = fastTestArgon2Config,
            )
            outputBuffer.write(created.header.rawHeaderBytes)
        }
        assertTrue(thrown.cause is OutOfMemoryError, "Expected OutOfMemoryError cause on fail-closed Argon2id")
        assertTrue(
            thrown.cause!!.suppressed.any { it is LinkageError },
            "Expected suppressed LinkageError from native JNI attempt",
        )
        assertEquals(0, outputBuffer.size(), "Zero PBKDF2_HMAC_SHA256 header bytes may be written when Argon2id OOMs")

        // Non-LinkageError/non-OOM exception on nativeArgon2Engine must also fail closed without invoking JVM fallback.
        var jvmFallbackInvoked = false
        val runtimeFailureNativeKdf = BackupKeyDerivation(
            nativeArgon2Engine = Argon2idEngine { _, _, _, _, _, _ ->
                throw IllegalStateException("Unexpected native runtime error")
            },
            jvmArgon2Engine = Argon2idEngine { _, _, _, _, _, _ ->
                jvmFallbackInvoked = true
                ByteArray(32) { 1 }
            },
        )
        assertThrows(Argon2DerivationFailedException::class.java) {
            runtimeFailureNativeKdf.deriveNewSlot1PassphraseKek(
                passphrase = passphrase,
                salt = ByteArray(16) { 3 },
                argon2Config = fastTestArgon2Config,
            )
        }
        assertFalse(jvmFallbackInvoked, "Unexpected native runtime error must fail closed without falling back to BouncyCastle")
        SecretMemory.zeroize(passphrase)
    }

    @Test
    fun `Slot 1 KDF throws LowMemoryKdfFallbackRequiredException under STRICT_ARGON2ID and allows 16 MiB retry or consented PBKDF2 once`() {
        val oomOn64MiB = Argon2idEngine { passwordUtf8, salt, memoryKiB, iterations, parallelism, outputLength ->
            if (memoryKiB >= Argon2idConfig.DEFAULT_MEMORY_KIB) {
                throw OutOfMemoryError("Simulated 64 MiB Argon2id OOM on constrained device")
            }
            BouncyCastleArgon2Engine.derive(passwordUtf8, salt, memoryKiB, iterations, parallelism, outputLength)
        }
        val alwaysFailingArgon2 = Argon2idEngine { _, _, _, _, _, _ ->
            throw OutOfMemoryError("Simulated Argon2id OOM across all memory tiers")
        }

        val partialOomKdf = BackupKeyDerivation(
            nativeArgon2Engine = alwaysFailingArgon2,
            jvmArgon2Engine = oomOn64MiB,
            pbkdf2Iterations = 600_000,
        )
        val partialOomManager = DualSlotEnvelopeManager(keyDerivation = partialOomKdf)
        val passphrase = "fallback-passphrase-नमस्ते".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        // Default STRICT_ARGON2ID must pause with LowMemoryKdfFallbackRequiredException instead of silently downgrading
        val exception = assertThrows(LowMemoryKdfFallbackRequiredException::class.java) {
            partialOomManager.createEnvelope(
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                argon2Config = Argon2idConfig(), // 64 MiB default
            )
        }
        assertEquals(Argon2idConfig.DEFAULT_MEMORY_KIB, exception.requestedMemoryKiB)
        assertEquals(Argon2idConfig.MIN_MEMORY_KIB, exception.recommendedRetryMemoryKiB)

        // Retrying with 16 MiB Argon2id succeeds under STRICT_ARGON2ID
        val retried16MiB = partialOomManager.createEnvelope(
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            argon2Config = fastTestArgon2Config,
            kdfFallbackPolicy = KdfFallbackPolicy.STRICT_ARGON2ID,
        )
        assertEquals(Slot1KdfAlgorithm.ARGON2ID_V13, retried16MiB.header.slot1KdfSpec.algorithm)
        assertEquals(Argon2idConfig.MIN_MEMORY_KIB, retried16MiB.header.slot1KdfSpec.memoryKiB)

        // When Argon2id fails completely, STRICT_ARGON2ID still throws; USER_CONSENTED_PBKDF2_ONCE uses PBKDF2
        val totalOomKdf = BackupKeyDerivation(
            nativeArgon2Engine = alwaysFailingArgon2,
            jvmArgon2Engine = alwaysFailingArgon2,
            pbkdf2Iterations = 600_000,
        )
        val totalOomManager = DualSlotEnvelopeManager(keyDerivation = totalOomKdf)
        assertThrows(LowMemoryKdfFallbackRequiredException::class.java) {
            totalOomManager.createEnvelope(
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                argon2Config = fastTestArgon2Config,
            )
        }

        val consentedPbkdf2 = totalOomManager.createEnvelope(
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            argon2Config = fastTestArgon2Config,
            kdfFallbackPolicy = KdfFallbackPolicy.USER_CONSENTED_PBKDF2_ONCE,
        )
        assertEquals(Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256, consentedPbkdf2.header.slot1KdfSpec.algorithm)
        assertEquals(600_000, consentedPbkdf2.header.slot1KdfSpec.iterations)
        assertEquals(DerivedSlot1Kek.Backend.PBKDF2_HMAC_SHA256, consentedPbkdf2.slot1BackendUsed)

        val opened = totalOomManager.unwrapWithPassphrase(consentedPbkdf2.header, passphrase)
        assertEquals(UnlockSlot.PASSPHRASE_SLOT_1, opened.unlockedSlot)
        SecretMemory.zeroize(passphrase)
    }

    @Test
    fun `deriveSlot1KekFromHeader and DualSlotEnvelopeManager retain read-only PBKDF2_HMAC_SHA256 unlocking for legacy backups`() {
        val kdf = BackupKeyDerivation()
        val passphrase = "legacy-pbkdf2-backup-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val backupId = UUID.randomUUID()
        val createdAtEpochMillis = 1_765_000_000_000L
        val slot1Salt = ByteArray(16) { (it + 11).toByte() }
        val slot2Salt = ByteArray(16) { (it + 41).toByte() }
        val legacySpec = Slot1KdfSpec(
            algorithm = Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256,
            memoryKiB = 0,
            iterations = 600_000,
            parallelism = 1,
        )

        // Assemble a canonical legacy PSMSBK01 header whose Slot 1 was wrapped with 600k PBKDF2_HMAC_SHA256.
        TinkInitializer.ensureRegistered()
        val dekKeysetHandle = com.google.crypto.tink.KeysetHandle.newBuilder()
            .addEntry(
                com.google.crypto.tink.KeysetHandle.generateEntryFromParameters(
                    com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB
                ).withRandomId().makePrimary()
            )
            .build()

        val legacySlot1Kek = kdf.deriveSlot1KekFromHeader(passphrase, slot1Salt, legacySpec)
        val slot2Kek = kdf.deriveSlot2RecoveryKek(recoveryKey, slot2Salt, backupId)
        try {
            val slot1AeadKey = com.google.crypto.tink.aead.AesGcmKey.builder()
                .setParameters(com.google.crypto.tink.aead.PredefinedAeadParameters.AES256_GCM)
                .setKeyBytes(
                    com.google.crypto.tink.util.SecretBytes.copyFrom(
                        legacySlot1Kek,
                        com.google.crypto.tink.InsecureSecretKeyAccess.get(),
                    )
                )
                .setIdRequirement(UnlockSlot.PASSPHRASE_SLOT_1.slotNumber)
                .build()
            val slot1Aead = com.google.crypto.tink.KeysetHandle.newBuilder()
                .addEntry(
                    com.google.crypto.tink.KeysetHandle.importKey(slot1AeadKey)
                        .withFixedId(UnlockSlot.PASSPHRASE_SLOT_1.slotNumber)
                        .makePrimary()
                )
                .build()
                .getPrimitive(com.google.crypto.tink.RegistryConfiguration.get(), com.google.crypto.tink.Aead::class.java)

            val slot1Aad = ByteBuffer.allocate(13 + 1 + 1 + 16 + 8 + 16 + 13)
                .order(java.nio.ByteOrder.BIG_ENDIAN)
                .put("PSMSBK01-SLOT".toByteArray(StandardCharsets.US_ASCII))
                .put(BackupEnvelopeHeader.CURRENT_FORMAT_VERSION.toByte())
                .put(UnlockSlot.PASSPHRASE_SLOT_1.slotNumber.toByte())
                .putLong(backupId.mostSignificantBits)
                .putLong(backupId.leastSignificantBits)
                .putLong(createdAtEpochMillis)
                .put(slot1Salt)
                .put(legacySpec.algorithm.id)
                .putInt(legacySpec.memoryKiB)
                .putInt(legacySpec.iterations)
                .putInt(legacySpec.parallelism)
                .array()

            val slot1Wrapped = com.google.crypto.tink.TinkProtoKeysetFormat.serializeEncryptedKeyset(
                dekKeysetHandle,
                slot1Aead,
                slot1Aad,
                com.google.crypto.tink.RegistryConfiguration.get(),
            )

            val slot2AeadKey = com.google.crypto.tink.aead.AesGcmKey.builder()
                .setParameters(com.google.crypto.tink.aead.PredefinedAeadParameters.AES256_GCM)
                .setKeyBytes(
                    com.google.crypto.tink.util.SecretBytes.copyFrom(
                        slot2Kek,
                        com.google.crypto.tink.InsecureSecretKeyAccess.get(),
                    )
                )
                .setIdRequirement(UnlockSlot.RECOVERY_KEY_SLOT_2.slotNumber)
                .build()
            val slot2Aead = com.google.crypto.tink.KeysetHandle.newBuilder()
                .addEntry(
                    com.google.crypto.tink.KeysetHandle.importKey(slot2AeadKey)
                        .withFixedId(UnlockSlot.RECOVERY_KEY_SLOT_2.slotNumber)
                        .makePrimary()
                )
                .build()
                .getPrimitive(com.google.crypto.tink.RegistryConfiguration.get(), com.google.crypto.tink.Aead::class.java)

            val slot2Aad = ByteBuffer.allocate(13 + 1 + 1 + 16 + 8 + 16)
                .order(java.nio.ByteOrder.BIG_ENDIAN)
                .put("PSMSBK01-SLOT".toByteArray(StandardCharsets.US_ASCII))
                .put(BackupEnvelopeHeader.CURRENT_FORMAT_VERSION.toByte())
                .put(UnlockSlot.RECOVERY_KEY_SLOT_2.slotNumber.toByte())
                .putLong(backupId.mostSignificantBits)
                .putLong(backupId.leastSignificantBits)
                .putLong(createdAtEpochMillis)
                .put(slot2Salt)
                .array()

            val slot2Wrapped = com.google.crypto.tink.TinkProtoKeysetFormat.serializeEncryptedKeyset(
                dekKeysetHandle,
                slot2Aead,
                slot2Aad,
                com.google.crypto.tink.RegistryConfiguration.get(),
            )

            val dekPrimary = dekKeysetHandle.primary.key as com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKey
            val dekRaw = dekPrimary.initialKeyMaterial.toByteArray(com.google.crypto.tink.InsecureSecretKeyAccess.get())
            val backupIdSalt = ByteBuffer.allocate(16)
                .order(java.nio.ByteOrder.BIG_ENDIAN)
                .putLong(backupId.mostSignificantBits)
                .putLong(backupId.leastSignificantBits)
                .array()
            val macKeyBytes = com.google.crypto.tink.subtle.Hkdf.computeHkdf(
                "HMACSHA256",
                dekRaw,
                backupIdSalt,
                "privatesms-backup-v1-header-commitment-hmac-sha256".toByteArray(StandardCharsets.UTF_8),
                32,
            )
            SecretMemory.zeroize(dekRaw)
            val hmacKey = com.google.crypto.tink.mac.HmacKey.builder()
                .setParameters(com.google.crypto.tink.mac.PredefinedMacParameters.HMAC_SHA256_256BITTAG)
                .setKeyBytes(
                    com.google.crypto.tink.util.SecretBytes.copyFrom(
                        macKeyBytes,
                        com.google.crypto.tink.InsecureSecretKeyAccess.get(),
                    )
                )
                .setIdRequirement(100)
                .build()
            SecretMemory.zeroize(macKeyBytes)
            val headerMac = com.google.crypto.tink.KeysetHandle.newBuilder()
                .addEntry(com.google.crypto.tink.KeysetHandle.importKey(hmacKey).withFixedId(100).makePrimary())
                .build()
                .getPrimitive(com.google.crypto.tink.RegistryConfiguration.get(), com.google.crypto.tink.Mac::class.java)

            val legacyHeader = BackupEnvelopeHeader.assemble(
                backupId = backupId,
                createdAtEpochMillis = createdAtEpochMillis,
                slot1KdfSpec = legacySpec,
                slot1Salt = slot1Salt,
                slot1WrappedKeyset = slot1Wrapped,
                slot2KdfAlgorithm = Slot2KdfAlgorithm.HKDF_SHA256,
                slot2Salt = slot2Salt,
                slot2WrappedKeyset = slot2Wrapped,
                expectedMacTagLength = com.google.crypto.tink.mac.PredefinedMacParameters.HMAC_SHA256_256BITTAG.totalTagSizeBytes,
                computeHeaderMac = { prefix -> headerMac.computeMac(prefix) },
            )

            val legacyPlaintext = "Legacy PBKDF2 archive SMS payload".toByteArray(StandardCharsets.UTF_8)
            val legacyArchiveOut = ByteArrayOutputStream()
            legacyArchiveOut.write(legacyHeader.rawHeaderBytes)
            dekKeysetHandle.getPrimitive(
                com.google.crypto.tink.RegistryConfiguration.get(),
                com.google.crypto.tink.StreamingAead::class.java,
            ).newEncryptingStream(legacyArchiveOut, legacyHeader.rawHeaderBytes).use {
                it.write(legacyPlaintext)
            }

            val manager = DualSlotEnvelopeManager(keyDerivation = kdf)
            ByteArrayInputStream(legacyArchiveOut.toByteArray()).use { input ->
                val parsed = BackupEnvelopeHeader.readFrom(input)
                assertEquals(Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256, parsed.slot1KdfSpec.algorithm)
                val opened = manager.unwrapWithPassphrase(parsed, passphrase)
                assertEquals(UnlockSlot.PASSPHRASE_SLOT_1, opened.unlockedSlot)
                val restoredBytes = opened.streamingAead.newDecryptingStream(input, opened.associatedData).use {
                    it.readBytes()
                }
                assertArrayEquals(legacyPlaintext, restoredBytes)
            }
        } finally {
            SecretMemory.zeroize(legacySlot1Kek)
            SecretMemory.zeroize(slot2Kek)
            SecretMemory.zeroize(passphrase)
        }
    }

    @Test
    fun `Slot 1 KDF rejects downgraded Argon2id and PBKDF2 parameters`() {
        assertThrows(GeneralSecurityException::class.java) {
            Slot1KdfSpec(
                algorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
                memoryKiB = 4_096, // below 16 MiB floor
                iterations = 3,
                parallelism = 1,
            ).validateOrThrow()
        }
        assertThrows(GeneralSecurityException::class.java) {
            Slot1KdfSpec(
                algorithm = Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256,
                memoryKiB = 0,
                iterations = 100_000, // below 600,000 floor
                parallelism = 1,
            ).validateOrThrow()
        }
    }

    @Test
    fun `Printable 256-bit RecoveryKey formats, normalizes Crockford aliases, redacts toString, and zeroizes`() {
        val key = RecoveryKey.generate()
        assertEquals("RecoveryKey(REDACTED)", key.toString())
        assertEquals(64, key.printableCode.length) // 52 symbols + 12 hyphens

        // Simulate user typing lowercase without hyphens and Crockford 0/O and 1/I/L substitutions
        val canonical = key.printableCode
        val userTyped = canonical
            .replace("-", " ")
            .lowercase()
            .replace('0', 'o')
            .replace('1', 'l')

        val parsed = RecoveryKey.parse(userTyped)
        assertEquals(canonical, parsed.printableCode)

        var leakedReference: ByteArray? = null
        key.withRawBytes { raw ->
            assertEquals(32, raw.size)
            assertTrue(raw.any { it.toInt() != 0 })
            leakedReference = raw
        }
        assertTrue(leakedReference!!.all { it.toInt() == 0 }, "Raw recovery key bytes must be zeroized after withRawBytes")

        assertThrows(GeneralSecurityException::class.java) {
            RecoveryKey.parse("INVALID*CHARS*IN*RECOVERY*KEY")
        }
        assertThrows(GeneralSecurityException::class.java) {
            RecoveryKey.parse("ABCD-EFGH")
        }
    }

    @Test
    fun `Dual-slot envelope unlocks identically via passphrase and recovery key and rejects wrong credentials`() {
        val manager = DualSlotEnvelopeManager()
        val passphrase = "strong-passphrase-2026!".toCharArray()
        val wrongPassphrase = "wrong-passphrase-2026!".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val wrongRecoveryKey = RecoveryKey.generate()
        val payload = "Sensitive OTP 482910 and bank alert".toByteArray(StandardCharsets.UTF_8)

        val created = manager.createEnvelope(
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            argon2Config = fastTestArgon2Config,
            backupId = UUID.randomUUID(),
        )

        val cipherOut = ByteArrayOutputStream()
        cipherOut.write(created.header.rawHeaderBytes)
        created.streamingAead.newEncryptingStream(cipherOut, created.associatedData).use { enc ->
            enc.write(payload)
        }
        val backupBytes = cipherOut.toByteArray()

        // Unlock via Slot 1 (Passphrase)
        ByteArrayInputStream(backupBytes).use { input ->
            val parsedHeader = BackupEnvelopeHeader.readFrom(input)
            val openedSlot1 = manager.unwrapWithPassphrase(parsedHeader, passphrase)
            assertEquals(UnlockSlot.PASSPHRASE_SLOT_1, openedSlot1.unlockedSlot)
            val decrypted = openedSlot1.streamingAead.newDecryptingStream(input, openedSlot1.associatedData).use {
                it.readBytes()
            }
            assertArrayEquals(payload, decrypted)
        }

        // Unlock via Slot 2 (Recovery Key)
        ByteArrayInputStream(backupBytes).use { input ->
            val parsedHeader = BackupEnvelopeHeader.readFrom(input)
            val openedSlot2 = manager.unwrapWithRecoveryKey(parsedHeader, recoveryKey)
            assertEquals(UnlockSlot.RECOVERY_KEY_SLOT_2, openedSlot2.unlockedSlot)
            val decrypted = openedSlot2.streamingAead.newDecryptingStream(input, openedSlot2.associatedData).use {
                it.readBytes()
            }
            assertArrayEquals(payload, decrypted)
        }

        // Wrong passphrase fails
        val parsedHeader = BackupEnvelopeHeader.parseRawHeader(created.header.rawHeaderBytes)
        assertThrows(GeneralSecurityException::class.java) {
            manager.unwrapWithPassphrase(parsedHeader, wrongPassphrase)
        }

        // Wrong recovery key fails
        assertThrows(GeneralSecurityException::class.java) {
            manager.unwrapWithRecoveryKey(parsedHeader, wrongRecoveryKey)
        }
    }

    @Test
    fun `HMAC_SHA256_256BITTAG header commitment detects tampering in inactive slot`() {
        val manager = DualSlotEnvelopeManager()
        val passphrase = "commitment-test-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        val created = manager.createEnvelope(
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            argon2Config = fastTestArgon2Config,
        )

        val originalHeaderBytes = created.header.rawHeaderBytes
        val slot2Bytes = created.header.slot2WrappedKeyset
        val slot2Offset = findSubArrayOffset(originalHeaderBytes, slot2Bytes)
        assertTrue(slot2Offset > 0, "Expected to locate Slot 2 wrapped keyset inside raw header")

        // Flip 1 bit inside Slot 2 while unlocking via Slot 1 (Passphrase)!
        // Without HMAC header commitment, Slot 1 AES-GCM unwrap would succeed while Slot 2 is broken.
        val tamperedSlot2HeaderBytes = originalHeaderBytes.copyOf()
        tamperedSlot2HeaderBytes[slot2Offset + 10] =
            (tamperedSlot2HeaderBytes[slot2Offset + 10].toInt() xor 0x01).toByte()

        val parsedTampered = BackupEnvelopeHeader.parseRawHeader(tamperedSlot2HeaderBytes)
        assertThrows(GeneralSecurityException::class.java) {
            manager.unwrapWithPassphrase(parsedTampered, passphrase)
        }

        // Conversely, flip 1 bit inside Slot 1 while unlocking via Slot 2 (Recovery Key)!
        val slot1Bytes = created.header.slot1WrappedKeyset
        val slot1Offset = findSubArrayOffset(originalHeaderBytes, slot1Bytes)
        assertTrue(slot1Offset > 0)

        val tamperedSlot1HeaderBytes = originalHeaderBytes.copyOf()
        tamperedSlot1HeaderBytes[slot1Offset + 10] =
            (tamperedSlot1HeaderBytes[slot1Offset + 10].toInt() xor 0x01).toByte()

        val parsedTamperedSlot1 = BackupEnvelopeHeader.parseRawHeader(tamperedSlot1HeaderBytes)
        assertThrows(GeneralSecurityException::class.java) {
            manager.unwrapWithRecoveryKey(parsedTamperedSlot1, recoveryKey)
        }
    }

    @Test
    fun `SecretMemory zeroizes char, byte, and ByteBuffer secrets and encodes Unicode without String`() {
        val chars = "गुप्त-OTP-998877".toCharArray()
        val utf8 = SecretMemory.charArrayToUtf8Bytes(chars)
        assertArrayEquals("गुप्त-OTP-998877".toByteArray(StandardCharsets.UTF_8), utf8)
        assertNotEquals(0, utf8.size)

        SecretMemory.zeroize(chars)
        SecretMemory.zeroize(utf8)
        assertTrue(chars.all { it == '\u0000' })
        assertTrue(utf8.all { it.toInt() == 0 })

        val direct = ByteBuffer.allocateDirect(32)
        repeat(32) { direct.put((it + 1).toByte()) }
        SecretMemory.zeroize(direct)
        direct.clear()
        val check = ByteArray(32)
        direct.get(check)
        assertFalse(check.any { it.toInt() != 0 })
    }

    private fun findSubArrayOffset(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
