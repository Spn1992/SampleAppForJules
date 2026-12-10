package com.mysmsapp.privatesms.core.security

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRoleRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartBinaryHeader
import com.mysmsapp.privatesms.core.model.MmsPartMetadataRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class PsmsbakArchiveSecurityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastValidArgon2Spec = KdfSpec(
        algorithm = KdfAlgorithm.ARGON2ID,
        argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
        argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
        argon2Parallelism = 1,
    )

    private fun samplePayload(): BackupPayload = BackupPayload(
        createdAtEpochMs = 1_764_928_800_000L,
        appVersion = "1.0.0",
        messages = listOf(
            SmsMessageRecord(
                address = "VM-HDFCBK-T",
                timestampEpochMs = 1_764_920_000_000L,
                body = "Rs. 2,450.00 debited from A/c XX4821 via UPI.",
                category = "Transactions",
                labels = listOf("Banking", "Financial Transaction"),
            ),
            SmsMessageRecord(
                address = "+919876543210",
                timestampEpochMs = 1_764_921_000_000L,
                body = "Dinner at 8 PM?",
                category = "Personal",
                isStarred = true,
            ),
        ),
        mmsMessages = listOf(
            MmsMessageRecord(
                messageId = "mms-id-1@carrier.example",
                timestampEpochMs = 1_764_922_000_000L,
                messageBox = 1,
                subject = "Receipt Photo",
                addresses = listOf(
                    MmsAddressRoleRecord(type = 137, address = "+919876543210"),
                    MmsAddressRoleRecord(type = 151, address = "+919999988888"),
                ),
                parts = listOf(
                    MmsPartMetadataRecord(
                        partId = "part-img-1",
                        contentType = "image/jpeg",
                        fileName = "receipt.jpg",
                        byteSize = 4096L,
                        hasBinaryPayload = true,
                    ),
                ),
            ),
        ),
        senderRules = listOf(
            SenderRuleRecord("VM-HDFCBK-T", "Transactions", 1_764_920_000_000L),
        ),
        reminders = listOf(
            ReminderRecord("rem-1", "Electricity Bill", 1_765_100_000_000L, 145000L),
        ),
        financeTransactions = listOf(
            FinanceTransactionRecord(
                id = "fin-1",
                institution = "HDFC Bank",
                isCredit = false,
                amountMinorUnits = 245000L,
                maskedAccountLast4 = "4821",
                timestampEpochMs = 1_764_920_000_000L,
                sourceMessageFingerprint = "fp-1",
            ),
        ),
    )

    @Test
    fun v2Streaming_roundTripsSmsMmsAndBinaryParts_viaPassphraseAndRecoveryKey() {
        val payload = samplePayload()
        val binaryAttachment = ByteArray(4096) { (it * 31 + 7).toByte() }
        val passphrase = "correct-horse-battery-staple".toCharArray()
        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()
        val stagingDir = tempFolder.newFolder("staging_v2")

        val out = ByteArrayOutputStream()
        val encResult = PsmsbakArchiveCodec.encryptArchiveStream(
            source = BackupStreamSource.fromPayload(
                payload = payload,
                mmsAttachmentParts = sequenceOf(
                    MmsAttachmentBinarySource(
                        partId = "part-img-1",
                        contentType = "image/jpeg",
                        byteSize = binaryAttachment.size.toLong(),
                        openInputStream = { ByteArrayInputStream(binaryAttachment) },
                    ),
                ),
            ),
            outputStream = out,
            passphrase = passphrase,
            printableRecoveryKey = recoveryKey,
            kdfSpec = fastValidArgon2Spec,
        )
        val archiveBytes = out.toByteArray()

        assertEquals(PsmsbakHeader.CURRENT_FORMAT_VERSION, encResult.header.formatVersion)
        assertEquals(PsmsbakHeader.CIPHER_TINK_AES256_GCM_HKDF_1MB, encResult.header.cipherAlgorithm)
        assertEquals(PsmsbakHeader.RECOVERY_KDF_HKDF_SHA256, encResult.header.recoveryKdfAlgorithm)
        assertEquals(2, encResult.smsCount)
        assertEquals(1, encResult.mmsCount)
        assertEquals(1, encResult.attachmentPartCount)

        // Inspect header from stream
        val inspected = PsmsbakArchiveCodec.inspectHeader(ByteArrayInputStream(archiveBytes))
        assertEquals(2, inspected.formatVersion)

        // Unlock via Slot 1 (Passphrase)
        val unlockedViaPassphrase = PsmsbakArchiveCodec.decryptPayloadFromStream(
            inputStream = ByteArrayInputStream(archiveBytes),
            credential = BackupUnlockCredential.Passphrase(passphrase),
            stagingDirectory = stagingDir,
        )
        assertEquals(UnlockSlot.PASSPHRASE_SLOT_1, unlockedViaPassphrase.unlockedSlot)
        assertEquals(payload, unlockedViaPassphrase.payload)
        assertEquals(encResult.plaintextSha256Hex, unlockedViaPassphrase.plaintextSha256Hex)

        // Unlock via Slot 2 (256-bit Crockford Recovery Key with messy casing/spaces/aliases)
        val messyRecovery = recoveryKey
            .replace("-", " ")
            .lowercase()
            .replace('0', 'o')
            .replace('1', 'l')
        val staged = PsmsbakArchiveCodec.decryptToStagingFile(
            inputStream = ByteArrayInputStream(archiveBytes),
            credential = BackupUnlockCredential.RecoveryKey(messyRecovery),
            stagingDirectory = stagingDir,
            expectedPlaintextSha256Hex = encResult.plaintextSha256Hex,
        )
        try {
            assertEquals(UnlockSlot.RECOVERY_KEY_SLOT_2, staged.unlockedSlot)
            val restoredParts = mutableMapOf<String, ByteArray>()
            PsmsbakArchiveCodec.readStagedArchive(
                staged = staged,
                visitor = object : BackupArchiveStreamVisitor {
                    override fun onMmsAttachmentPart(header: MmsPartBinaryHeader, dataStream: InputStream) {
                        restoredParts[header.partId] = dataStream.readBytes()
                    }
                },
            )
            assertArrayEquals(binaryAttachment, restoredParts["part-img-1"])
        } finally {
            PsmsbakArchiveCodec.secureDeleteStagingFile(staged.stagedFile)
        }
        assertTrue(stagingDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun v1LegacyArchive_stillDecryptsAndVerifiesThroughSameCodecEntryPoints() {
        val payload = samplePayload().copy(schemaVersion = 1, mmsMessages = emptyList())
        val passphrase = "legacy-v1-passphrase".toCharArray()
        val legacyRecovery = "K7M9-P4Q2-W8X3-R5T6-N2J8-H4V7-C9B3-L6D4"
        val stagingDir = tempFolder.newFolder("staging_v1")

        val v1Bytes = PsmsbakArchiveCodec.encryptLegacyV1ArchiveForTesting(
            payload = payload,
            passphrase = passphrase,
            legacyRecoveryKey = legacyRecovery,
            kdfSpec = fastValidArgon2Spec,
        )

        val header = PsmsbakArchiveCodec.inspectHeader(ByteArrayInputStream(v1Bytes))
        assertEquals(PsmsbakHeader.LEGACY_FORMAT_VERSION, header.formatVersion)
        assertEquals(PsmsbakHeader.CIPHER_TINK_AES_256_GCM, header.cipherAlgorithm)

        val verifiedViaPass = PsmsbakArchiveCodec.decryptPayloadFromStream(
            inputStream = ByteArrayInputStream(v1Bytes),
            credential = BackupUnlockCredential.Passphrase(passphrase),
            stagingDirectory = stagingDir,
        )
        assertEquals(payload, verifiedViaPass.payload)
        assertEquals(UnlockSlot.PASSPHRASE_SLOT_1, verifiedViaPass.unlockedSlot)

        val verifiedViaRecovery = PsmsbakArchiveCodec.decryptPayloadFromStream(
            inputStream = ByteArrayInputStream(v1Bytes),
            credential = BackupUnlockCredential.RecoveryKey(legacyRecovery.lowercase().replace("-", " ")),
            stagingDirectory = stagingDir,
        )
        assertEquals(payload, verifiedViaRecovery.payload)
        assertEquals(UnlockSlot.RECOVERY_KEY_SLOT_2, verifiedViaRecovery.unlockedSlot)

        // Tampered v1 ciphertext fails verification
        val tampered = v1Bytes.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0x01).toByte()
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.verifyArchiveStream(
                inputStream = ByteArrayInputStream(tampered),
                credential = BackupUnlockCredential.Passphrase(passphrase),
            )
        }
    }

    @Test
    fun v2HeaderCommitmentMac_detectsInactiveSlotTampering_andRejectsWrongCredentialsAndTruncation() {
        val payload = samplePayload()
        val passphrase = "my-secret-passphrase".toCharArray()
        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()

        val out = ByteArrayOutputStream()
        PsmsbakArchiveCodec.encryptArchiveStream(
            source = BackupStreamSource.fromPayload(payload),
            outputStream = out,
            passphrase = passphrase,
            printableRecoveryKey = recoveryKey,
            kdfSpec = fastValidArgon2Spec,
        )
        val archive = out.toByteArray()

        // Wrong passphrase fails
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.verifyArchiveStream(
                inputStream = ByteArrayInputStream(archive),
                credential = BackupUnlockCredential.Passphrase("wrong-passphrase".toCharArray()),
            )
        }

        // Wrong recovery key fails
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.verifyArchiveStream(
                inputStream = ByteArrayInputStream(archive),
                credential = BackupUnlockCredential.RecoveryKey(RecoveryKeyGenerator.generatePrintableRecoveryKey()),
            )
        }

        // Flip 1 character inside wrappedDekRecoveryBase64 while unlocking via Slot 1 (Passphrase)!
        // HMAC_SHA256_256BITTAG header commitment MUST reject this inactive-slot tampering.
        val headerLen = ByteBuffer.wrap(archive, 8, 4).int
        val headerStr = String(archive, 12, headerLen, StandardCharsets.UTF_8)
        val slot2KeyIdx = headerStr.indexOf("\"wrappedDekRecoveryBase64\":\"")
        assertTrue(slot2KeyIdx > 0)
        val slot2ValStart = 12 + slot2KeyIdx + "\"wrappedDekRecoveryBase64\":\"".length + 8
        val tamperedSlot2 = archive.copyOf()
        tamperedSlot2[slot2ValStart] = if (tamperedSlot2[slot2ValStart] == 'A'.code.toByte()) 'B'.code.toByte() else 'A'.code.toByte()
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.verifyArchiveStream(
                inputStream = ByteArrayInputStream(tamperedSlot2),
                credential = BackupUnlockCredential.Passphrase(passphrase),
            )
        }

        // Flip 1 character inside wrappedDekPassphraseBase64 while unlocking via Slot 2 (Recovery Key)!
        val slot1KeyIdx = headerStr.indexOf("\"wrappedDekPassphraseBase64\":\"")
        assertTrue(slot1KeyIdx > 0)
        val slot1ValStart = 12 + slot1KeyIdx + "\"wrappedDekPassphraseBase64\":\"".length + 8
        val tamperedSlot1 = archive.copyOf()
        tamperedSlot1[slot1ValStart] = if (tamperedSlot1[slot1ValStart] == 'A'.code.toByte()) 'B'.code.toByte() else 'A'.code.toByte()
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.verifyArchiveStream(
                inputStream = ByteArrayInputStream(tamperedSlot1),
                credential = BackupUnlockCredential.RecoveryKey(recoveryKey),
            )
        }

        // Flip 1 bit in ciphertext body -> Tink StreamingAead GCM tag must fail
        val tamperedCiphertext = archive.copyOf()
        tamperedCiphertext[tamperedCiphertext.lastIndex] =
            (tamperedCiphertext[tamperedCiphertext.lastIndex].toInt() xor 0x01).toByte()
        assertThrows(Exception::class.java) {
            PsmsbakArchiveCodec.verifyArchiveStream(
                inputStream = ByteArrayInputStream(tamperedCiphertext),
                credential = BackupUnlockCredential.Passphrase(passphrase),
            )
        }

        // Truncated ciphertext (missing final byte) -> Tink StreamingAead EOF tag must fail
        val truncated = archive.copyOf(archive.size - 1)
        assertThrows(Exception::class.java) {
            PsmsbakArchiveCodec.verifyArchiveStream(
                inputStream = ByteArrayInputStream(truncated),
                credential = BackupUnlockCredential.Passphrase(passphrase),
            )
        }
    }

    @Test
    fun keyDerivationEngine_invokesNativeArgon2First_andFallsBackToBouncyCastleAndPbkdf2() {
        val nativeCalled = AtomicBoolean(false)
        val jvmCalled = AtomicBoolean(false)
        val fakeNative = Argon2idEngine { _, _, _, _, _, outLen ->
            nativeCalled.set(true)
            ByteArray(outLen) { 0x42 }
        }
        val trackingJvm = Argon2idEngine { _, _, _, _, _, outLen ->
            jvmCalled.set(true)
            ByteArray(outLen) { 0x24 }
        }
        val nativeProvider = KeyDerivationProvider(
            nativeArgon2Engine = fakeNative,
            jvmArgon2Engine = trackingJvm,
        )
        val salt = nativeProvider.generateSalt()
        val passphrase = "native-jni-test-passphrase".toCharArray()

        // Tier 1: Native JNI succeeds -> pure-JVM BouncyCastle is NEVER invoked (zero 64 MiB heap allocation!)
        val nativeResult = nativeProvider.deriveNewPassphraseKek(passphrase, salt, KdfSpec())
        assertEquals(KdfBackend.ARGON2KT_NATIVE, nativeResult.backendUsed)
        assertTrue(nativeCalled.get())
        assertFalse("Pure-JVM BouncyCastle must not run when native argon2kt succeeds", jvmCalled.get())
        SecretMemory.zeroize(nativeResult.kekBytes)

        // Tier 2: Native JNI throws UnsatisfiedLinkError -> falls back cleanly to BouncyCastle Argon2id
        val failingNative = Argon2idEngine { _, _, _, _, _, _ ->
            throw UnsatisfiedLinkError("Simulated missing libargon2jni.so on host JVM")
        }
        val bcFallbackProvider = KeyDerivationProvider(
            nativeArgon2Engine = failingNative,
            jvmArgon2Engine = BouncyCastleArgon2Engine,
        )
        val bcResult = bcFallbackProvider.deriveNewPassphraseKek(passphrase, salt, fastValidArgon2Spec)
        assertEquals(KdfBackend.BOUNCYCASTLE_ARGON2ID, bcResult.backendUsed)
        assertEquals(KdfAlgorithm.ARGON2ID, bcResult.effectiveSpec.algorithm)
        val redrived = bcFallbackProvider.deriveKey(passphrase, salt, bcResult.effectiveSpec)
        assertArrayEquals(bcResult.kekBytes, redrived)
        SecretMemory.zeroize(bcResult.kekBytes)
        SecretMemory.zeroize(redrived)

        // Tier 3: Both Argon2id engines fail -> falls back to 600,000-iteration PBKDF2-HMAC-SHA256
        val failingArgon2 = Argon2idEngine { _, _, _, _, _, _ ->
            throw IllegalStateException("Argon2id unavailable")
        }
        val pbkdf2FallbackProvider = KeyDerivationProvider(
            nativeArgon2Engine = failingArgon2,
            jvmArgon2Engine = failingArgon2,
        )
        val out = ByteArrayOutputStream()
        val enc = PsmsbakArchiveCodec.encryptArchiveStream(
            source = BackupStreamSource.fromPayload(samplePayload()),
            outputStream = out,
            passphrase = passphrase,
            kdfSpec = fastValidArgon2Spec,
            kdfProvider = pbkdf2FallbackProvider,
        )
        assertEquals(KdfBackend.PBKDF2_HMAC_SHA256, enc.slot1BackendUsed)
        assertEquals(KdfAlgorithm.PBKDF2_HMAC_SHA256, enc.header.kdfSpec.algorithm)
        assertEquals(600_000, enc.header.kdfSpec.pbkdf2Iterations)

        val verified = PsmsbakArchiveCodec.verifyArchiveStream(
            inputStream = ByteArrayInputStream(out.toByteArray()),
            credential = BackupUnlockCredential.Passphrase(passphrase),
            kdfProvider = pbkdf2FallbackProvider,
        )
        assertEquals(enc.plaintextSha256Hex, verified.plaintextSha256Hex)
    }

    @Test
    fun kdfSpec_rejectsDowngradedParameters_andBouncyCastleMatchesRfc9106Vector() {
        assertThrows(IllegalArgumentException::class.java) {
            KdfSpec(algorithm = KdfAlgorithm.PBKDF2_HMAC_SHA256, pbkdf2Iterations = 599_999)
        }
        assertThrows(IllegalArgumentException::class.java) {
            KdfSpec(algorithm = KdfAlgorithm.ARGON2ID, argon2MemoryKiB = 4_096)
        }

        // Official RFC 9106 Section 5.3 Argon2id v1.3 test vector
        val password = ByteArray(32) { 0x01 }
        val salt = ByteArray(16) { 0x02 }
        val secret = ByteArray(8) { 0x03 }
        val associatedData = ByteArray(12) { 0x04 }
        val params = org.bouncycastle.crypto.params.Argon2Parameters.Builder(
            org.bouncycastle.crypto.params.Argon2Parameters.ARGON2_id,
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
        assertEquals(
            "0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659",
            rfcTag.joinToString("") { "%02x".format(it) },
        )

        // Verify HKDF-SHA256 Slot 2 derivation is deterministic and domain-separated by backupId
        val recoveryKey = RecoveryKey.generate()
        val slot2Salt = KeyDerivationEngine.generateSalt()
        val kekA = KeyDerivationEngine.deriveRecoveryKeyKek(recoveryKey, slot2Salt, UUID.randomUUID())
        val kekB = KeyDerivationEngine.deriveRecoveryKeyKek(recoveryKey, slot2Salt, UUID.randomUUID())
        assertEquals(32, kekA.size)
        assertFalse(kekA.contentEquals(kekB))
        SecretMemory.zeroize(kekA)
        SecretMemory.zeroize(kekB)
    }

    @Test
    fun secretMemoryAndPrivacySafeLogger_zeroizeSecretsAndRedactSensitivePatterns() {
        val chars = "गुप्त-OTP-998877".toCharArray()
        val utf8 = SecretMemory.charArrayToUtf8Bytes(chars)
        assertArrayEquals("गुप्त-OTP-998877".toByteArray(StandardCharsets.UTF_8), utf8)
        assertNotEquals(0, utf8.size)
        SecretMemory.zeroize(chars)
        SecretMemory.zeroize(utf8)
        assertTrue(chars.all { it == '\u0000' })
        assertTrue(utf8.all { it.toInt() == 0 })

        val logger = PrivacySafeLogger()
        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()

        logger.info(
            event = "backup_debug +919876543210 OTP 482910 Bal Rs. 94,120.50 $recoveryKey",
            attributes = mapOf(
                "messageBody" to "Your OTP is 482910 for HDFC txn of INR 5000",
                "phoneNumber" to "+919876543210",
                "otpCode" to "482910",
                "availableBalance" to "Rs. 94,120.50",
                "passphrase" to "super-secret-passphrase",
                "recoveryKey" to recoveryKey,
                "archiveCount" to "10",
                "note" to "Contact +91 98765 43210 spent INR 12,500.00 key $recoveryKey",
            ),
        )

        val serializedLogs = logger.recordedEntries().toString()
        assertFalse(serializedLogs.contains("9876543210"))
        assertFalse(serializedLogs.contains("482910"))
        assertFalse(serializedLogs.contains("94,120.50"))
        assertFalse(serializedLogs.contains("12,500.00"))
        assertFalse(serializedLogs.contains("super-secret-passphrase"))
        assertFalse(serializedLogs.contains(recoveryKey))
    }

    @Test
    fun hybridV2_encryptWithPublicKeyOnly_roundTripsWithPassphraseAndRecoveryKey_andKeepsV1Decryptable() {
        val payload = samplePayload()
        val passphrase = "unattended-hybrid-passphrase".toCharArray()
        val passphraseCopyForSetup = passphrase.copyOf()
        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()

        val setup = HybridBackupKeyCodec.generateAndWrapKeyPair(
            passphrase = passphraseCopyForSetup,
            printableRecoveryKey = recoveryKey,
            kdfSpec = fastValidArgon2Spec,
            zeroizePassphrase = true,
        )
        // Passphrase array passed to setup must be zeroized immediately after derivation
        assertEquals(true, passphraseCopyForSetup.all { it == '\u0000' })

        // Unattended encryption uses ONLY the public keyset and wrapped private key bundle
        val archiveV2 = PsmsbakArchiveCodec.encryptArchiveV2(
            payload = payload,
            publicKeysetBytes = setup.publicKeysetBytes,
            wrappedPrivateKeyBundle = setup.wrappedPrivateKeyBundle,
        )

        // Unattended verification succeeds without any decryption secret
        val structureResult = PsmsbakArchiveCodec.verifyArchiveStructureAndDigest(archiveV2)
        assertEquals(PsmsbakHeader.FORMAT_VERSION_V2, structureResult.header.formatVersion)
        assertEquals(PsmsbakArchiveCodec.sha256Hex(archiveV2), structureResult.archiveSha256Hex)

        // Interactive decryption via passphrase
        val passCopy = passphrase.copyOf()
        val unlockedViaPassphrase = PsmsbakArchiveCodec.decryptAndVerify(
            archiveBytes = archiveV2,
            credential = BackupUnlockCredential.Passphrase(passCopy),
        )
        assertEquals(PsmsbakHeader.FORMAT_VERSION_V2, unlockedViaPassphrase.header.formatVersion)
        assertEquals(payload, unlockedViaPassphrase.payload)

        // Interactive decryption via formatted/messy printable recovery key
        val unlockedViaRecovery = PsmsbakArchiveCodec.decryptAndVerify(
            archiveBytes = archiveV2,
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey.lowercase().replace("-", " ")),
        )
        assertEquals(payload, unlockedViaRecovery.payload)

        // Legacy v1 archive remains decryptable alongside v2
        val legacyV1Recovery = "K7M9-P4Q2-W8X3-R5T6-N2J8-H4V7-C9B3-L6D4"
        val archiveV1 = PsmsbakArchiveCodec.encryptLegacyV1ArchiveForTesting(
            payload = payload,
            passphrase = passphrase.copyOf(),
            legacyRecoveryKey = legacyV1Recovery,
            kdfSpec = fastValidArgon2Spec,
        )
        val unlockedV1 = PsmsbakArchiveCodec.decryptAndVerify(
            archiveBytes = archiveV1,
            credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
        )
        assertEquals(PsmsbakHeader.FORMAT_VERSION_V1, unlockedV1.header.formatVersion)
        assertEquals(payload, unlockedV1.payload)
    }

    @Test
    fun hybridV2_verifyStructureDetectsTampering_andForensicKeysetDumpCannotDecrypt() {
        val payload = samplePayload()
        val passphrase = "forensic-secret-passphrase".toCharArray()
        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()

        val setup = HybridBackupKeyCodec.generateAndWrapKeyPair(
            passphrase = passphrase.copyOf(),
            printableRecoveryKey = recoveryKey,
            kdfSpec = fastValidArgon2Spec,
        )
        val archiveV2 = PsmsbakArchiveCodec.encryptArchiveV2(
            payload = payload,
            publicKeysetBytes = setup.publicKeysetBytes,
            wrappedPrivateKeyBundle = setup.wrappedPrivateKeyBundle,
        )

        val expectedSha = PsmsbakArchiveCodec.sha256Hex(archiveV2)
        PsmsbakArchiveCodec.verifyArchiveStructureAndDigest(archiveV2, expectedArchiveSha256Hex = expectedSha)

        // Mismatched SHA-256 digest must fail unattended verification
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.verifyArchiveStructureAndDigest(
                archiveBytes = archiveV2,
                expectedArchiveSha256Hex = "0".repeat(64),
            )
        }

        // Corrupted header JSON / magic must fail unattended structural verification
        val corruptedHeaderJson = archiveV2.copyOf()
        corruptedHeaderJson[12] = 'X'.code.toByte()
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.verifyArchiveStructureAndDigest(corruptedHeaderJson)
        }

        // Flipping 1 bit in the header must fail expected SHA-256 check AND interactive AEAD AAD check
        val tamperedHeader = archiveV2.copyOf()
        tamperedHeader[18] = (tamperedHeader[18].toInt() xor 0x01).toByte()
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.verifyArchiveStructureAndDigest(
                archiveBytes = tamperedHeader,
                expectedArchiveSha256Hex = expectedSha,
            )
        }
        assertThrows(Exception::class.java) {
            PsmsbakArchiveCodec.decryptAndVerify(
                archiveBytes = tamperedHeader,
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
            )
        }

        // Tampered ciphertext must fail interactive AEAD decryption
        val tamperedBody = archiveV2.copyOf()
        tamperedBody[tamperedBody.lastIndex] = (tamperedBody[tamperedBody.lastIndex].toInt() xor 0x01).toByte()
        assertThrows(Exception::class.java) {
            PsmsbakArchiveCodec.decryptAndVerify(
                archiveBytes = tamperedBody,
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
            )
        }

        // Forensic dump containing publicKeysetBytes + wrappedBundle + archiveV2 must NOT contain plaintext secrets
        val publicKeyText = String(setup.publicKeysetBytes, Charsets.ISO_8859_1)
        val archiveText = String(archiveV2, Charsets.ISO_8859_1)
        assertFalse(publicKeyText.contains("forensic-secret-passphrase"))
        assertFalse(publicKeyText.contains(recoveryKey))
        assertFalse(archiveText.contains("Rs. 2,450.00"))
        assertFalse(archiveText.contains("forensic-secret-passphrase"))

        // Wrong credentials cannot unwrap the embedded private key
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.decryptAndVerify(
                archiveBytes = archiveV2,
                credential = BackupUnlockCredential.Passphrase("wrong-passphrase".toCharArray()),
            )
        }
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.decryptAndVerify(
                archiveBytes = archiveV2,
                credential = BackupUnlockCredential.RecoveryKey(RecoveryKeyGenerator.generatePrintableRecoveryKey()),
            )
        }
    }
}
