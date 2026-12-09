package com.mysmsapp.privatesms.core.security

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.GeneralSecurityException

class PsmsbakArchiveSecurityTest {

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
    fun argon2id_encryptAndDecrypt_roundTripsWithPassphraseAndPrintableRecoveryKey() {
        val payload = samplePayload()
        val passphrase = "correct-horse-battery-staple".toCharArray()
        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()

        val encryptedBytes = PsmsbakArchiveCodec.encryptArchive(
            payload = payload,
            passphrase = passphrase,
            printableRecoveryKey = recoveryKey,
            kdfSpec = fastValidArgon2Spec,
        )

        val unlockedViaPassphrase = PsmsbakArchiveCodec.decryptAndVerify(
            archiveBytes = encryptedBytes,
            credential = BackupUnlockCredential.Passphrase(passphrase),
        )
        assertEquals(payload, unlockedViaPassphrase.payload)

        // Verify lowercase/spaced user entry of printable recovery key also unlocks the archive.
        val messyUserTypedRecovery = recoveryKey.lowercase().replace("-", " ")
        val unlockedViaRecovery = PsmsbakArchiveCodec.decryptAndVerify(
            archiveBytes = encryptedBytes,
            credential = BackupUnlockCredential.RecoveryKey(messyUserTypedRecovery),
        )
        assertEquals(payload, unlockedViaRecovery.payload)
    }

    @Test
    fun pbkdf2Fallback_enforces600kIterationsMinimum_andRoundTrips() {
        assertThrows(IllegalArgumentException::class.java) {
            KdfSpec(
                algorithm = KdfAlgorithm.PBKDF2_HMAC_SHA256,
                pbkdf2Iterations = 599_999,
            )
        }

        val pbkdf2Spec = KdfSpec(
            algorithm = KdfAlgorithm.PBKDF2_HMAC_SHA256,
            pbkdf2Iterations = 600_000,
        )
        val payload = samplePayload()
        val passphrase = "strong-offline-passphrase".toCharArray()
        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()

        val archive = PsmsbakArchiveCodec.encryptArchive(
            payload = payload,
            passphrase = passphrase,
            printableRecoveryKey = recoveryKey,
            kdfSpec = pbkdf2Spec,
        )

        val verified = PsmsbakArchiveCodec.decryptAndVerify(
            archiveBytes = archive,
            credential = BackupUnlockCredential.Passphrase(passphrase),
        )
        assertEquals(payload, verified.payload)
    }

    @Test
    fun wrongCredential_orTamperedHeaderOrCiphertext_failsVerification() {
        val payload = samplePayload()
        val passphrase = "my-secret-passphrase".toCharArray()
        val recoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey()

        val archive = PsmsbakArchiveCodec.encryptArchive(
            payload = payload,
            passphrase = passphrase,
            printableRecoveryKey = recoveryKey,
            kdfSpec = fastValidArgon2Spec,
        )

        // Wrong passphrase must fail AEAD unwrapping
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.decryptAndVerify(
                archiveBytes = archive,
                credential = BackupUnlockCredential.Passphrase("wrong-passphrase".toCharArray()),
            )
        }

        // Wrong recovery key must fail AEAD unwrapping
        val otherRecovery = RecoveryKeyGenerator.generatePrintableRecoveryKey()
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.decryptAndVerify(
                archiveBytes = archive,
                credential = BackupUnlockCredential.RecoveryKey(otherRecovery),
            )
        }

        // Flip 1 bit in the ciphertext body -> Tink AES-GCM authentication tag must fail
        val tamperedCiphertext = archive.copyOf()
        tamperedCiphertext[tamperedCiphertext.lastIndex] =
            (tamperedCiphertext[tamperedCiphertext.lastIndex].toInt() xor 0x01).toByte()
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.decryptAndVerify(
                archiveBytes = tamperedCiphertext,
                credential = BackupUnlockCredential.Passphrase(passphrase),
            )
        }

        // Tamper with a byte inside the JSON header -> header AAD binding or JSON check must fail
        val tamperedHeader = archive.copyOf()
        tamperedHeader[18] = (tamperedHeader[18].toInt() xor 0x01).toByte()
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.decryptAndVerify(
                archiveBytes = tamperedHeader,
                credential = BackupUnlockCredential.Passphrase(passphrase),
            )
        }
    }

    @Test
    fun privacySafeLogger_neverLogsBodiesPhoneNumbersOtpsBalancesPassphrasesOrRecoveryKeys() {
        val logger = RedactingPrivacySafeLogger()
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
        val archiveV1 = PsmsbakArchiveCodec.encryptArchive(
            payload = payload,
            passphrase = passphrase.copyOf(),
            printableRecoveryKey = recoveryKey,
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
        assertThrows(GeneralSecurityException::class.java) {
            PsmsbakArchiveCodec.decryptAndVerify(
                archiveBytes = tamperedHeader,
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
            )
        }

        // Tampered ciphertext must fail interactive AEAD decryption
        val tamperedBody = archiveV2.copyOf()
        tamperedBody[tamperedBody.lastIndex] = (tamperedBody[tamperedBody.lastIndex].toInt() xor 0x01).toByte()
        assertThrows(GeneralSecurityException::class.java) {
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
