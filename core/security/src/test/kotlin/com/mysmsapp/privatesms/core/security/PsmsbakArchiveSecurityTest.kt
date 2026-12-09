package com.mysmsapp.privatesms.core.security

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger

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
}
