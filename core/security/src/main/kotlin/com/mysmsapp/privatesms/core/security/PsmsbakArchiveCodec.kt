package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.Aead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.Mac
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.AesGcmKey
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.mac.HmacKey
import com.google.crypto.tink.mac.PredefinedMacParameters
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKey
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.subtle.AesGcmJce
import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.util.SecretBytes
import com.mysmsapp.privatesms.core.model.BackupArchiveMetadata
import com.mysmsapp.privatesms.core.model.BackupArchiveSummaryFooter
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartBinaryHeader
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultedMmsBackupRecord
import com.mysmsapp.privatesms.core.model.VaultedSmsBackupRecord
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

@Serializable
data class PsmsbakHeader(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val cipherAlgorithm: String = CIPHER_TINK_AES256_GCM_HKDF_1MB,
    val backupId: String? = null,
    val createdAtEpochMs: Long,
    val kdfSpec: KdfSpec,
    val passphraseSaltBase64: String,
    val wrappedDekPassphraseBase64: String,
    val recoveryKdfAlgorithm: String? = null,
    val recoverySaltBase64: String? = null,
    val wrappedDekRecoveryBase64: String? = null,
    val headerMacBase64: String? = null,
    val payloadSha256Hex: String = "",
    val messageCount: Int = 0,
) {
    companion object {
        const val LEGACY_FORMAT_VERSION = 1
        const val CURRENT_FORMAT_VERSION = 2
        const val CIPHER_TINK_AES_256_GCM = "TINK_AES_256_GCM"
        const val CIPHER_TINK_AES256_GCM_HKDF_1MB = "TINK_AES256_GCM_HKDF_1MB"
        const val RECOVERY_KDF_HKDF_SHA256 = KeyDerivationProvider.RECOVERY_KDF_HKDF_SHA256
    }
}

enum class UnlockSlot(val slotNumber: Int) {
    PASSPHRASE_SLOT_1(1),
    RECOVERY_KEY_SLOT_2(2),
}

sealed interface BackupUnlockCredential {
    class Passphrase(val value: CharArray) : BackupUnlockCredential
    class RecoveryKey(val formattedKey: String) : BackupUnlockCredential
}

data class MmsAttachmentBinarySource(
    val partId: String,
    val contentType: String,
    val byteSize: Long,
    val openInputStream: () -> InputStream,
)

data class BackupStreamSource(
    val metadata: BackupArchiveMetadata,
    val smsMessages: Sequence<SmsMessageRecord> = emptySequence(),
    val mmsMessages: Sequence<MmsMessageRecord> = emptySequence(),
    val mmsAttachmentParts: Sequence<MmsAttachmentBinarySource> = emptySequence(),
    val senderRules: Sequence<SenderRuleRecord> = emptySequence(),
    val reminders: Sequence<ReminderRecord> = emptySequence(),
    val financeTransactions: Sequence<FinanceTransactionRecord> = emptySequence(),
    val vaultedSmsMessages: Sequence<VaultedSmsBackupRecord> = emptySequence(),
    val vaultedMmsMessages: Sequence<VaultedMmsBackupRecord> = emptySequence(),
) {
    companion object {
        fun fromPayload(
            payload: BackupPayload,
            mmsAttachmentParts: Sequence<MmsAttachmentBinarySource> = emptySequence(),
        ): BackupStreamSource = BackupStreamSource(
            metadata = BackupArchiveMetadata(
                schemaVersion = payload.schemaVersion,
                createdAtEpochMs = payload.createdAtEpochMs,
                appVersion = payload.appVersion,
                settings = payload.settings,
            ),
            smsMessages = payload.messages.asSequence(),
            mmsMessages = payload.mmsMessages.asSequence(),
            mmsAttachmentParts = mmsAttachmentParts,
            senderRules = payload.senderRules.asSequence(),
            reminders = payload.reminders.asSequence(),
            financeTransactions = payload.financeTransactions.asSequence(),
            vaultedSmsMessages = payload.vaultedSmsMessages.asSequence(),
            vaultedMmsMessages = payload.vaultedMmsMessages.asSequence(),
        )
    }
}

data class StreamingEncryptionResult(
    val header: PsmsbakHeader,
    val plaintextByteCount: Long,
    val plaintextSha256Hex: String,
    val smsCount: Int,
    val mmsCount: Int,
    val attachmentPartCount: Int,
    val slot1BackendUsed: KdfBackend,
    val senderRuleCount: Int = 0,
    val reminderCount: Int = 0,
    val financeRecordCount: Int = 0,
)

data class VerifiedArchiveStreamResult(
    val header: PsmsbakHeader,
    val plaintextByteCount: Long,
    val plaintextSha256Hex: String,
    val unlockedSlot: UnlockSlot,
)

data class StagedArchiveResult(
    val header: PsmsbakHeader,
    val stagedFile: File,
    val plaintextByteCount: Long,
    val plaintextSha256Hex: String,
    val unlockedSlot: UnlockSlot,
)

interface BackupArchiveStreamVisitor {
    fun onMetadata(metadata: BackupArchiveMetadata) {}
    fun onSmsMessage(record: SmsMessageRecord) {}
    fun onMmsMessage(record: MmsMessageRecord) {}
    fun onMmsAttachmentPart(header: MmsPartBinaryHeader, dataStream: InputStream) {}
    fun onSenderRule(record: SenderRuleRecord) {}
    fun onReminder(record: ReminderRecord) {}
    fun onFinanceTransaction(record: FinanceTransactionRecord) {}
    fun onVaultedSmsMessage(record: VaultedSmsBackupRecord) {}
    fun onVaultedMmsMessage(record: VaultedMmsBackupRecord) {}
    fun onFooter(footer: BackupArchiveSummaryFooter) {}
}

data class VerifiedArchiveResult(
    val header: PsmsbakHeader,
    val payload: BackupPayload,
    val plaintextSha256Hex: String,
    val unlockedSlot: UnlockSlot,
)

object PsmsbakArchiveCodec {
    val MAGIC_BYTES: ByteArray = "PSMSBAK1".toByteArray(StandardCharsets.US_ASCII)
    const val STREAM_BUFFER_SIZE_BYTES = 1_048_576 // 1 MiB matching AES256_GCM_HKDF_1MB
    private const val IO_CHUNK_BYTES = 65_536
    private const val MAX_HEADER_BYTES = 64 * 1024
    private const val MAX_RECORD_JSON_BYTES = 16 * 1024 * 1024
    private const val HEADER_MAC_KEY_ID = 100
    private const val MAC_KEY_BYTES = 32
    private const val HKDF_HMAC_SHA256 = "HMACSHA256"

    private const val RECORD_METADATA: Byte = 0x01
    private const val RECORD_SMS_MESSAGE: Byte = 0x02
    private const val RECORD_MMS_MESSAGE: Byte = 0x03
    private const val RECORD_MMS_PART_BINARY: Byte = 0x04
    private const val RECORD_SENDER_RULE: Byte = 0x05
    private const val RECORD_REMINDER: Byte = 0x06
    private const val RECORD_FINANCE_TRANSACTION: Byte = 0x07
    private const val RECORD_VAULTED_SMS_MESSAGE: Byte = 0x08
    private const val RECORD_VAULTED_MMS_MESSAGE: Byte = 0x09
    private const val RECORD_END_OF_ARCHIVE: Byte = 0x7F

    // Legacy v1 AAD constants
    private val V1_PASSPHRASE_SLOT_AAD = "psmsbak-v1-dek-slot-passphrase".toByteArray(StandardCharsets.US_ASCII)
    private val V1_RECOVERY_SLOT_AAD = "psmsbak-v1-dek-slot-recovery".toByteArray(StandardCharsets.US_ASCII)

    // V2 domain separation constants
    private val V2_SLOT_AAD_DOMAIN = "PSMSBAK1-V2-SLOT".toByteArray(StandardCharsets.US_ASCII)
    private val V2_HEADER_MAC_HKDF_INFO =
        "psmsbak-v2-header-commitment-hmac-sha256".toByteArray(StandardCharsets.UTF_8)

    private val secureRandom = SecureRandom()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    init {
        TinkInitializer.ensureRegistered()
    }

    /**
     * Streams a `formatVersion = 2` `.psmsbak` archive directly to [outputStream] using Tink
     * `AES256_GCM_HKDF_1MB`, `TinkProtoKeysetFormat` keyset wrapping, and `HMAC_SHA256_256BITTAG`
     * header commitment, keeping heap usage strictly bounded regardless of archive size.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun encryptArchiveStream(
        source: BackupStreamSource,
        outputStream: OutputStream,
        passphrase: CharArray,
        printableRecoveryKey: String? = null,
        kdfSpec: KdfSpec = KdfSpec(),
        backupId: UUID = UUID.randomUUID(),
        kdfProvider: KeyDerivationProvider = KeyDerivationEngine.defaultProvider,
    ): StreamingEncryptionResult {
        TinkInitializer.ensureRegistered()
        require(passphrase.isNotEmpty()) { "Backup passphrase must not be empty" }

        val dekKeysetHandle = KeysetHandle.newBuilder()
            .addEntry(
                KeysetHandle.generateEntryFromParameters(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB)
                    .withRandomId()
                    .makePrimary()
            )
            .build()

        val passphraseSalt = kdfProvider.generateSalt()
        val derivedSlot1 = kdfProvider.deriveNewPassphraseKek(
            secret = passphrase,
            salt = passphraseSalt,
            requestedSpec = kdfSpec,
        )

        var recoverySalt: ByteArray? = null
        var recoveryKek: ByteArray? = null

        try {
            val slot1Aead = buildKekAead(derivedSlot1.kekBytes, UnlockSlot.PASSPHRASE_SLOT_1)
            val slot1Aad = buildV2SlotAssociatedData(
                backupId = backupId,
                createdAtEpochMs = source.metadata.createdAtEpochMs,
                slot = UnlockSlot.PASSPHRASE_SLOT_1,
                slotSalt = passphraseSalt,
                slot1KdfSpec = derivedSlot1.effectiveSpec,
            )
            val wrappedDekPassphrase = TinkProtoKeysetFormat.serializeEncryptedKeyset(
                dekKeysetHandle,
                slot1Aead,
                slot1Aad,
                RegistryConfiguration.get(),
            )

            var recoveryKdfAlg: String? = null
            val wrappedDekRecovery = if (printableRecoveryKey != null) {
                val parsedRecovery = RecoveryKey.parse(printableRecoveryKey)
                val rSalt = kdfProvider.generateSalt()
                recoverySalt = rSalt
                val rKek = kdfProvider.deriveRecoveryKeyKek(parsedRecovery, rSalt, backupId)
                recoveryKek = rKek
                recoveryKdfAlg = PsmsbakHeader.RECOVERY_KDF_HKDF_SHA256
                val slot2Aead = buildKekAead(rKek, UnlockSlot.RECOVERY_KEY_SLOT_2)
                val slot2Aad = buildV2SlotAssociatedData(
                    backupId = backupId,
                    createdAtEpochMs = source.metadata.createdAtEpochMs,
                    slot = UnlockSlot.RECOVERY_KEY_SLOT_2,
                    slotSalt = rSalt,
                    slot1KdfSpec = null,
                )
                TinkProtoKeysetFormat.serializeEncryptedKeyset(
                    dekKeysetHandle,
                    slot2Aead,
                    slot2Aad,
                    RegistryConfiguration.get(),
                )
            } else {
                null
            }

            val headerWithoutMac = PsmsbakHeader(
                formatVersion = PsmsbakHeader.CURRENT_FORMAT_VERSION,
                cipherAlgorithm = PsmsbakHeader.CIPHER_TINK_AES256_GCM_HKDF_1MB,
                backupId = backupId.toString(),
                createdAtEpochMs = source.metadata.createdAtEpochMs,
                kdfSpec = derivedSlot1.effectiveSpec,
                passphraseSaltBase64 = Base64.getEncoder().encodeToString(passphraseSalt),
                wrappedDekPassphraseBase64 = Base64.getEncoder().encodeToString(wrappedDekPassphrase),
                recoveryKdfAlgorithm = recoveryKdfAlg,
                recoverySaltBase64 = recoverySalt?.let { Base64.getEncoder().encodeToString(it) },
                wrappedDekRecoveryBase64 = wrappedDekRecovery?.let { Base64.getEncoder().encodeToString(it) },
                headerMacBase64 = null,
                payloadSha256Hex = "",
                messageCount = 0,
            )

            val headerMac = buildHeaderCommitmentMac(dekKeysetHandle, backupId)
            val canonicalHeaderForMac = json.encodeToString(headerWithoutMac).toByteArray(StandardCharsets.UTF_8)
            val headerMacTag = headerMac.computeMac(canonicalHeaderForMac)
            val finalHeader = headerWithoutMac.copy(
                headerMacBase64 = Base64.getEncoder().encodeToString(headerMacTag),
            )
            val headerBytes = json.encodeToString(finalHeader).toByteArray(StandardCharsets.UTF_8)
            if (headerBytes.size > MAX_HEADER_BYTES) {
                throw GeneralSecurityException("Serialized .psmsbak v2 header exceeds $MAX_HEADER_BYTES bytes")
            }

            val streamingAead = dekKeysetHandle.getPrimitive(
                RegistryConfiguration.get(),
                StreamingAead::class.java,
            )

            // Write PSMSBAK1 magic + header length + JSON header
            val preambleOut = DataOutputStream(NonClosingOutputStream(outputStream))
            preambleOut.write(MAGIC_BYTES)
            preambleOut.writeInt(headerBytes.size)
            preambleOut.write(headerBytes)
            preambleOut.flush()

            // Stream length-prefixed NDJSON + binary MMS parts through Tink StreamingAead
            val digest = MessageDigest.getInstance("SHA-256")
            var plaintextBytes = 0L
            var smsCount = 0
            var mmsCount = 0
            var attachmentPartCount = 0
            var senderRuleCount = 0
            var reminderCount = 0
            var financeCount = 0

            val nonClosingOut = NonClosingOutputStream(outputStream)
            streamingAead.newEncryptingStream(nonClosingOut, headerBytes).use { encryptingStream ->
                val countingDigestOut = object : OutputStream() {
                    override fun write(b: Int) {
                        digest.update(b.toByte())
                        encryptingStream.write(b)
                        plaintextBytes++
                    }

                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (len <= 0) return
                        digest.update(b, off, len)
                        encryptingStream.write(b, off, len)
                        plaintextBytes += len
                    }

                    override fun flush() {
                        encryptingStream.flush()
                    }
                }
                val buffered = BufferedOutputStream(countingDigestOut, IO_CHUNK_BYTES)
                val dos = DataOutputStream(buffered)

                writeJsonRecord(dos, RECORD_METADATA, json.encodeToString(source.metadata))

                for (sms in source.smsMessages) {
                    writeJsonRecord(dos, RECORD_SMS_MESSAGE, json.encodeToString(sms))
                    smsCount++
                }
                for (mms in source.mmsMessages) {
                    writeJsonRecord(dos, RECORD_MMS_MESSAGE, json.encodeToString(mms))
                    mmsCount++
                }
                val copyBuf = ByteArray(IO_CHUNK_BYTES)
                try {
                    for (part in source.mmsAttachmentParts) {
                        require(part.byteSize >= 0L) { "MMS attachment byteSize must be >= 0" }
                        val partHeader = MmsPartBinaryHeader(
                            partId = part.partId,
                            contentType = part.contentType,
                            byteSize = part.byteSize,
                        )
                        writeJsonRecord(dos, RECORD_MMS_PART_BINARY, json.encodeToString(partHeader))
                        var copied = 0L
                        part.openInputStream().use { partIn ->
                            while (true) {
                                val read = partIn.read(copyBuf)
                                if (read < 0) break
                                if (read == 0) continue
                                dos.write(copyBuf, 0, read)
                                copied += read
                            }
                        }
                        if (copied != part.byteSize) {
                            throw IOException(
                                "MMS part '${part.partId}' declared ${part.byteSize} bytes but stream produced $copied"
                            )
                        }
                        attachmentPartCount++
                    }
                } finally {
                    SecretMemory.zeroize(copyBuf)
                }

                for (rule in source.senderRules) {
                    writeJsonRecord(dos, RECORD_SENDER_RULE, json.encodeToString(rule))
                    senderRuleCount++
                }
                for (reminder in source.reminders) {
                    writeJsonRecord(dos, RECORD_REMINDER, json.encodeToString(reminder))
                    reminderCount++
                }
                for (finance in source.financeTransactions) {
                    writeJsonRecord(dos, RECORD_FINANCE_TRANSACTION, json.encodeToString(finance))
                    financeCount++
                }
                for (vaultedSms in source.vaultedSmsMessages) {
                    writeJsonRecord(dos, RECORD_VAULTED_SMS_MESSAGE, json.encodeToString(vaultedSms))
                }
                for (vaultedMms in source.vaultedMmsMessages) {
                    writeJsonRecord(dos, RECORD_VAULTED_MMS_MESSAGE, json.encodeToString(vaultedMms))
                }

                val footer = BackupArchiveSummaryFooter(
                    smsCount = smsCount,
                    mmsCount = mmsCount,
                    attachmentPartCount = attachmentPartCount,
                    senderRuleCount = senderRuleCount,
                    reminderCount = reminderCount,
                    financeTransactionCount = financeCount,
                )
                writeJsonRecord(dos, RECORD_END_OF_ARCHIVE, json.encodeToString(footer))
                dos.flush()
            }
            outputStream.flush()

            return StreamingEncryptionResult(
                header = finalHeader,
                plaintextByteCount = plaintextBytes,
                plaintextSha256Hex = digest.digest().toHexLower(),
                smsCount = smsCount,
                mmsCount = mmsCount,
                attachmentPartCount = attachmentPartCount,
                slot1BackendUsed = derivedSlot1.backendUsed,
                senderRuleCount = senderRuleCount,
                reminderCount = reminderCount,
                financeRecordCount = financeCount,
            )
        } finally {
            SecretMemory.zeroize(derivedSlot1.kekBytes)
            SecretMemory.zeroize(recoveryKek)
        }
    }

    /**
     * Inspects and validates the `PSMSBAK1` JSON header (v1 or v2) directly from [inputStream]
     * without reading or buffering the encrypted payload.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun inspectHeader(inputStream: InputStream): PsmsbakHeader {
        return readHeaderPrefix(inputStream).first
    }

    /**
     * Streams and cryptographically verifies an encrypted `.psmsbak` archive (v1 or v2) without
     * retaining plaintext in memory. Authenticates every 1 MiB segment + final EOF tag (v2) or
     * full AEAD ciphertext + SHA-256 (v1).
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun verifyArchiveStream(
        inputStream: InputStream,
        credential: BackupUnlockCredential,
        expectedPlaintextSha256Hex: String? = null,
        expectedPlaintextByteCount: Long? = null,
        kdfProvider: KeyDerivationProvider = KeyDerivationEngine.defaultProvider,
    ): VerifiedArchiveStreamResult {
        TinkInitializer.ensureRegistered()
        val (header, headerBytes) = readHeaderPrefix(inputStream)
        return when (header.formatVersion) {
            PsmsbakHeader.LEGACY_FORMAT_VERSION -> verifyV1Stream(
                header = header,
                headerBytes = headerBytes,
                ciphertextStream = inputStream,
                credential = credential,
                expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
                expectedPlaintextByteCount = expectedPlaintextByteCount,
                kdfProvider = kdfProvider,
            )
            PsmsbakHeader.CURRENT_FORMAT_VERSION -> verifyV2Stream(
                header = header,
                headerBytes = headerBytes,
                ciphertextStream = inputStream,
                credential = credential,
                expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
                expectedPlaintextByteCount = expectedPlaintextByteCount,
                kdfProvider = kdfProvider,
            )
            else -> throw GeneralSecurityException("Unsupported .psmsbak format version: ${header.formatVersion}")
        }
    }

    /**
     * Authenticates 100% of ciphertext segments (v1 or v2) into an app-private staging file inside
     * [stagingDirectory]. Any credential error, header tampering, MAC mismatch, ciphertext bit flip,
     * or truncation fails cleanly and zero-wipes + deletes the staging file before returning.
     *
     * Callers MUST call [secureDeleteStagingFile] on [StagedArchiveResult.stagedFile] in a `finally` block.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun decryptToStagingFile(
        inputStream: InputStream,
        credential: BackupUnlockCredential,
        stagingDirectory: File,
        expectedPlaintextSha256Hex: String? = null,
        kdfProvider: KeyDerivationProvider = KeyDerivationEngine.defaultProvider,
    ): StagedArchiveResult {
        TinkInitializer.ensureRegistered()
        stagingDirectory.mkdirs()
        val stagedFile = File(stagingDirectory, "verified-restore-${UUID.randomUUID()}.tmp")
        try {
            val (header, headerBytes) = readHeaderPrefix(inputStream)
            val result = when (header.formatVersion) {
                PsmsbakHeader.LEGACY_FORMAT_VERSION -> decryptV1ToFile(
                    header = header,
                    headerBytes = headerBytes,
                    ciphertextStream = inputStream,
                    credential = credential,
                    stagedFile = stagedFile,
                    expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
                    kdfProvider = kdfProvider,
                )
                PsmsbakHeader.CURRENT_FORMAT_VERSION -> decryptV2ToFile(
                    header = header,
                    headerBytes = headerBytes,
                    ciphertextStream = inputStream,
                    credential = credential,
                    stagedFile = stagedFile,
                    expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
                    kdfProvider = kdfProvider,
                )
                else -> throw GeneralSecurityException("Unsupported .psmsbak format version: ${header.formatVersion}")
            }
            return result
        } catch (t: Throwable) {
            secureDeleteStagingFile(stagedFile)
            throw t
        }
    }

    /**
     * Streams records from a pre-verified [StagedArchiveResult] (v1 or v2) into [visitor] using
     * bounded memory.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun readStagedArchive(
        staged: StagedArchiveResult,
        visitor: BackupArchiveStreamVisitor,
    ) {
        when (staged.header.formatVersion) {
            PsmsbakHeader.LEGACY_FORMAT_VERSION -> {
                val payloadJson = staged.stagedFile.readText(StandardCharsets.UTF_8)
                val payload = try {
                    json.decodeFromString<BackupPayload>(payloadJson)
                } catch (e: Exception) {
                    throw GeneralSecurityException("Malformed v1 .psmsbak payload JSON", e)
                }
                visitor.onMetadata(
                    BackupArchiveMetadata(
                        schemaVersion = payload.schemaVersion,
                        createdAtEpochMs = payload.createdAtEpochMs,
                        appVersion = payload.appVersion,
                        settings = payload.settings,
                    ),
                )
                for (sms in payload.messages) visitor.onSmsMessage(sms)
                for (mms in payload.mmsMessages) visitor.onMmsMessage(mms)
                for (rule in payload.senderRules) visitor.onSenderRule(rule)
                for (reminder in payload.reminders) visitor.onReminder(reminder)
                for (fin in payload.financeTransactions) visitor.onFinanceTransaction(fin)
                for (vaultedSms in payload.vaultedSmsMessages) visitor.onVaultedSmsMessage(vaultedSms)
                for (vaultedMms in payload.vaultedMmsMessages) visitor.onVaultedMmsMessage(vaultedMms)
                visitor.onFooter(
                    BackupArchiveSummaryFooter(
                        smsCount = payload.messages.size,
                        mmsCount = payload.mmsMessages.size,
                        attachmentPartCount = 0,
                        senderRuleCount = payload.senderRules.size,
                        reminderCount = payload.reminders.size,
                        financeTransactionCount = payload.financeTransactions.size,
                    ),
                )
            }
            PsmsbakHeader.CURRENT_FORMAT_VERSION -> {
                BufferedInputStream(FileInputStream(staged.stagedFile), IO_CHUNK_BYTES).use { bis ->
                    val dis = DataInputStream(bis)
                    var sawFooter = false
                    while (true) {
                        val typeInt = dis.read()
                        if (typeInt < 0) break
                        when (typeInt.toByte()) {
                            RECORD_METADATA -> {
                                val text = readJsonRecord(dis)
                                visitor.onMetadata(json.decodeFromString(text))
                            }
                            RECORD_SMS_MESSAGE -> {
                                val text = readJsonRecord(dis)
                                visitor.onSmsMessage(json.decodeFromString(text))
                            }
                            RECORD_MMS_MESSAGE -> {
                                val text = readJsonRecord(dis)
                                visitor.onMmsMessage(json.decodeFromString(text))
                            }
                            RECORD_MMS_PART_BINARY -> {
                                val text = readJsonRecord(dis)
                                val partHeader = json.decodeFromString<MmsPartBinaryHeader>(text)
                                if (partHeader.byteSize < 0L) {
                                    throw GeneralSecurityException("Invalid negative MMS part byteSize")
                                }
                                val bounded = BoundedInputStream(dis, partHeader.byteSize)
                                visitor.onMmsAttachmentPart(partHeader, bounded)
                                bounded.drainRemaining()
                            }
                            RECORD_SENDER_RULE -> {
                                val text = readJsonRecord(dis)
                                visitor.onSenderRule(json.decodeFromString(text))
                            }
                            RECORD_REMINDER -> {
                                val text = readJsonRecord(dis)
                                visitor.onReminder(json.decodeFromString(text))
                            }
                            RECORD_FINANCE_TRANSACTION -> {
                                val text = readJsonRecord(dis)
                                visitor.onFinanceTransaction(json.decodeFromString(text))
                            }
                            RECORD_VAULTED_SMS_MESSAGE -> {
                                val text = readJsonRecord(dis)
                                visitor.onVaultedSmsMessage(json.decodeFromString(text))
                            }
                            RECORD_VAULTED_MMS_MESSAGE -> {
                                val text = readJsonRecord(dis)
                                visitor.onVaultedMmsMessage(json.decodeFromString(text))
                            }
                            RECORD_END_OF_ARCHIVE -> {
                                val text = readJsonRecord(dis)
                                visitor.onFooter(json.decodeFromString(text))
                                sawFooter = true
                            }
                            else -> throw GeneralSecurityException("Unknown v2 archive record type: $typeInt")
                        }
                    }
                    if (!sawFooter) {
                        throw GeneralSecurityException("Truncated v2 archive payload: missing END_OF_ARCHIVE record")
                    }
                }
            }
            else -> throw GeneralSecurityException("Unsupported .psmsbak format version: ${staged.header.formatVersion}")
        }
    }

    /**
     * Convenience helper for small archives / tests: authenticates via a zero-wiped staging file
     * and materializes a [VerifiedArchiveResult]. Do not use for multi-hundred-MB archives.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun decryptPayloadFromStream(
        inputStream: InputStream,
        credential: BackupUnlockCredential,
        stagingDirectory: File,
        kdfProvider: KeyDerivationProvider = KeyDerivationEngine.defaultProvider,
    ): VerifiedArchiveResult {
        val staged = decryptToStagingFile(
            inputStream = inputStream,
            credential = credential,
            stagingDirectory = stagingDirectory,
            kdfProvider = kdfProvider,
        )
        try {
            var metadata = BackupArchiveMetadata(createdAtEpochMs = staged.header.createdAtEpochMs)
            val messages = mutableListOf<SmsMessageRecord>()
            val mmsMessages = mutableListOf<MmsMessageRecord>()
            val rules = mutableListOf<SenderRuleRecord>()
            val reminders = mutableListOf<ReminderRecord>()
            val finance = mutableListOf<FinanceTransactionRecord>()
            val vaultedSms = mutableListOf<VaultedSmsBackupRecord>()
            val vaultedMms = mutableListOf<VaultedMmsBackupRecord>()

            readStagedArchive(
                staged = staged,
                visitor = object : BackupArchiveStreamVisitor {
                    override fun onMetadata(metadataIn: BackupArchiveMetadata) {
                        metadata = metadataIn
                    }

                    override fun onSmsMessage(record: SmsMessageRecord) {
                        messages.add(record)
                    }

                    override fun onMmsMessage(record: MmsMessageRecord) {
                        mmsMessages.add(record)
                    }

                    override fun onSenderRule(record: SenderRuleRecord) {
                        rules.add(record)
                    }

                    override fun onReminder(record: ReminderRecord) {
                        reminders.add(record)
                    }

                    override fun onFinanceTransaction(record: FinanceTransactionRecord) {
                        finance.add(record)
                    }

                    override fun onVaultedSmsMessage(record: VaultedSmsBackupRecord) {
                        vaultedSms.add(record)
                    }

                    override fun onVaultedMmsMessage(record: VaultedMmsBackupRecord) {
                        vaultedMms.add(record)
                    }
                },
            )

            return VerifiedArchiveResult(
                header = staged.header,
                payload = BackupPayload(
                    schemaVersion = metadata.schemaVersion,
                    createdAtEpochMs = metadata.createdAtEpochMs,
                    appVersion = metadata.appVersion,
                    messages = messages,
                    mmsMessages = mmsMessages,
                    senderRules = rules,
                    reminders = reminders,
                    financeTransactions = finance,
                    settings = metadata.settings,
                    vaultedSmsMessages = vaultedSms,
                    vaultedMmsMessages = vaultedMms,
                ),
                plaintextSha256Hex = staged.plaintextSha256Hex,
                unlockedSlot = staged.unlockedSlot,
            )
        } finally {
            secureDeleteStagingFile(staged.stagedFile)
        }
    }

    /**
     * Overwrites [file] with zeros in bounded chunks before unlinking it.
     */
    fun secureDeleteStagingFile(file: File) {
        if (!file.exists()) return
        try {
            val length = file.length()
            if (length > 0L) {
                val zeros = ByteArray(minOf(length, IO_CHUNK_BYTES.toLong()).toInt())
                RandomAccessFile(file, "rws").use { raf ->
                    var remaining = length
                    while (remaining > 0L) {
                        val toWrite = minOf(remaining, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, toWrite)
                        remaining -= toWrite
                    }
                }
            }
        } catch (_: IOException) {
            // Best-effort overwrite before unlink on flash filesystems.
        } finally {
            file.delete()
        }
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexLower()

    /**
     * Internal helper used exclusively by tests to generate legacy `formatVersion = 1`
     * single-shot `AesGcmJce` archives and verify backward-compatible decryption.
     */
    internal fun encryptLegacyV1ArchiveForTesting(
        payload: BackupPayload,
        passphrase: CharArray,
        legacyRecoveryKey: String? = null,
        kdfSpec: KdfSpec = KdfSpec(),
        kdfProvider: KeyDerivationProvider = KeyDerivationEngine.defaultProvider,
    ): ByteArray {
        TinkInitializer.ensureRegistered()
        val dek = ByteArray(KdfSpec.KEY_BYTES)
        secureRandom.nextBytes(dek)
        val passphraseSalt = kdfProvider.generateSalt()
        val passphraseKek = kdfProvider.deriveKey(passphrase, passphraseSalt, kdfSpec)

        var recoverySalt: ByteArray? = null
        var recoveryKek: ByteArray? = null
        var normalizedRecovery: CharArray? = null

        try {
            val wrappedDekPassphrase = AesGcmJce(passphraseKek).encrypt(dek, V1_PASSPHRASE_SLOT_AAD)
            val wrappedDekRecovery = if (legacyRecoveryKey != null) {
                normalizedRecovery = RecoveryKeyGenerator.normalize(legacyRecoveryKey)
                val rSalt = kdfProvider.generateSalt()
                recoverySalt = rSalt
                val rKek = kdfProvider.deriveKey(normalizedRecovery, rSalt, kdfSpec)
                recoveryKek = rKek
                AesGcmJce(rKek).encrypt(dek, V1_RECOVERY_SLOT_AAD)
            } else {
                null
            }

            val payloadBytes = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
            val payloadSha256 = sha256Hex(payloadBytes)
            val header = PsmsbakHeader(
                formatVersion = PsmsbakHeader.LEGACY_FORMAT_VERSION,
                cipherAlgorithm = PsmsbakHeader.CIPHER_TINK_AES_256_GCM,
                createdAtEpochMs = payload.createdAtEpochMs,
                kdfSpec = kdfSpec,
                passphraseSaltBase64 = Base64.getEncoder().encodeToString(passphraseSalt),
                wrappedDekPassphraseBase64 = Base64.getEncoder().encodeToString(wrappedDekPassphrase),
                recoverySaltBase64 = recoverySalt?.let { Base64.getEncoder().encodeToString(it) },
                wrappedDekRecoveryBase64 = wrappedDekRecovery?.let { Base64.getEncoder().encodeToString(it) },
                payloadSha256Hex = payloadSha256,
                messageCount = payload.messages.size,
            )
            val headerBytes = json.encodeToString(header).toByteArray(StandardCharsets.UTF_8)
            val ciphertext = AesGcmJce(dek).encrypt(payloadBytes, headerBytes)
            val out = ByteArrayOutputStream(MAGIC_BYTES.size + 4 + headerBytes.size + ciphertext.size)
            DataOutputStream(out).use { dos ->
                dos.write(MAGIC_BYTES)
                dos.writeInt(headerBytes.size)
                dos.write(headerBytes)
                dos.write(ciphertext)
            }
            return out.toByteArray()
        } finally {
            SecretMemory.zeroize(dek)
            SecretMemory.zeroize(passphraseKek)
            SecretMemory.zeroize(recoveryKek)
            SecretMemory.zeroize(normalizedRecovery)
        }
    }

    // ---- Internal v2 streaming helpers ----

    private fun unwrapV2Envelope(
        header: PsmsbakHeader,
        credential: BackupUnlockCredential,
        kdfProvider: KeyDerivationProvider,
    ): Pair<StreamingAead, UnlockSlot> {
        if (header.cipherAlgorithm != PsmsbakHeader.CIPHER_TINK_AES256_GCM_HKDF_1MB) {
            throw GeneralSecurityException("Unsupported v2 cipher algorithm: ${header.cipherAlgorithm}")
        }
        val backupIdStr = header.backupId
            ?: throw GeneralSecurityException("Missing backupId in v2 .psmsbak header")
        val backupId = try {
            UUID.fromString(backupIdStr)
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException("Invalid backupId UUID in v2 .psmsbak header", e)
        }
        val headerMacB64 = header.headerMacBase64
            ?: throw GeneralSecurityException("Missing HMAC header commitment tag in v2 .psmsbak header")
        val headerMacTag = decodeBase64Strict(headerMacB64, "headerMacBase64")

        var kekBytes: ByteArray? = null
        try {
            val (dekKeysetHandle, unlockedSlot) = when (credential) {
                is BackupUnlockCredential.Passphrase -> {
                    val salt = decodeBase64Strict(header.passphraseSaltBase64, "passphraseSaltBase64")
                    val wrappedKeyset = decodeBase64Strict(header.wrappedDekPassphraseBase64, "wrappedDekPassphraseBase64")
                    val derivedKek = kdfProvider.deriveKey(credential.value, salt, header.kdfSpec)
                    kekBytes = derivedKek
                    val slot1Aead = buildKekAead(derivedKek, UnlockSlot.PASSPHRASE_SLOT_1)
                    val slot1Aad = buildV2SlotAssociatedData(
                        backupId = backupId,
                        createdAtEpochMs = header.createdAtEpochMs,
                        slot = UnlockSlot.PASSPHRASE_SLOT_1,
                        slotSalt = salt,
                        slot1KdfSpec = header.kdfSpec,
                    )
                    val handle = TinkProtoKeysetFormat.parseEncryptedKeyset(
                        wrappedKeyset,
                        slot1Aead,
                        slot1Aad,
                        RegistryConfiguration.get(),
                    )
                    handle to UnlockSlot.PASSPHRASE_SLOT_1
                }
                is BackupUnlockCredential.RecoveryKey -> {
                    if (header.recoveryKdfAlgorithm != PsmsbakHeader.RECOVERY_KDF_HKDF_SHA256) {
                        throw GeneralSecurityException("Unsupported v2 recovery KDF: ${header.recoveryKdfAlgorithm}")
                    }
                    val saltB64 = header.recoverySaltBase64
                        ?: throw GeneralSecurityException("Archive does not contain a recovery key slot")
                    val wrappedB64 = header.wrappedDekRecoveryBase64
                        ?: throw GeneralSecurityException("Archive does not contain a wrapped recovery key")
                    val salt = decodeBase64Strict(saltB64, "recoverySaltBase64")
                    val wrappedKeyset = decodeBase64Strict(wrappedB64, "wrappedDekRecoveryBase64")
                    val parsedRecovery = RecoveryKey.parse(credential.formattedKey)
                    val derivedKek = kdfProvider.deriveRecoveryKeyKek(parsedRecovery, salt, backupId)
                    kekBytes = derivedKek
                    val slot2Aead = buildKekAead(derivedKek, UnlockSlot.RECOVERY_KEY_SLOT_2)
                    val slot2Aad = buildV2SlotAssociatedData(
                        backupId = backupId,
                        createdAtEpochMs = header.createdAtEpochMs,
                        slot = UnlockSlot.RECOVERY_KEY_SLOT_2,
                        slotSalt = salt,
                        slot1KdfSpec = null,
                    )
                    val handle = TinkProtoKeysetFormat.parseEncryptedKeyset(
                        wrappedKeyset,
                        slot2Aead,
                        slot2Aad,
                        RegistryConfiguration.get(),
                    )
                    handle to UnlockSlot.RECOVERY_KEY_SLOT_2
                }
            }

            verifyDekParametersAndHeaderMac(dekKeysetHandle, header, backupId, headerMacTag)
            val streamingAead = dekKeysetHandle.getPrimitive(
                RegistryConfiguration.get(),
                StreamingAead::class.java,
            )
            return streamingAead to unlockedSlot
        } finally {
            SecretMemory.zeroize(kekBytes)
        }
    }

    private fun verifyV2Stream(
        header: PsmsbakHeader,
        headerBytes: ByteArray,
        ciphertextStream: InputStream,
        credential: BackupUnlockCredential,
        expectedPlaintextSha256Hex: String?,
        expectedPlaintextByteCount: Long?,
        kdfProvider: KeyDerivationProvider,
    ): VerifiedArchiveStreamResult {
        val (streamingAead, unlockedSlot) = unwrapV2Envelope(header, credential, kdfProvider)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        var totalPlaintextBytes = 0L
        try {
            streamingAead.newDecryptingStream(ciphertextStream, headerBytes).use { decryptingStream ->
                while (true) {
                    val read = decryptingStream.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    digest.update(buffer, 0, read)
                    totalPlaintextBytes += read
                }
            }
        } finally {
            SecretMemory.zeroize(buffer)
        }

        val actualSha256Hex = digest.digest().toHexLower()
        verifyExpectedDigestAndLength(
            actualSha256Hex = actualSha256Hex,
            actualByteCount = totalPlaintextBytes,
            expectedSha256Hex = expectedPlaintextSha256Hex,
            expectedByteCount = expectedPlaintextByteCount,
        )
        return VerifiedArchiveStreamResult(
            header = header,
            plaintextByteCount = totalPlaintextBytes,
            plaintextSha256Hex = actualSha256Hex,
            unlockedSlot = unlockedSlot,
        )
    }

    private fun decryptV2ToFile(
        header: PsmsbakHeader,
        headerBytes: ByteArray,
        ciphertextStream: InputStream,
        credential: BackupUnlockCredential,
        stagedFile: File,
        expectedPlaintextSha256Hex: String?,
        kdfProvider: KeyDerivationProvider,
    ): StagedArchiveResult {
        val (streamingAead, unlockedSlot) = unwrapV2Envelope(header, credential, kdfProvider)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        var totalPlaintextBytes = 0L
        try {
            FileOutputStream(stagedFile).use { fos ->
                streamingAead.newDecryptingStream(ciphertextStream, headerBytes).use { decryptingStream ->
                    while (true) {
                        val read = decryptingStream.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        digest.update(buffer, 0, read)
                        fos.write(buffer, 0, read)
                        totalPlaintextBytes += read
                    }
                }
                fos.fd.sync()
            }
        } finally {
            SecretMemory.zeroize(buffer)
        }

        val actualSha256Hex = digest.digest().toHexLower()
        verifyExpectedDigestAndLength(
            actualSha256Hex = actualSha256Hex,
            actualByteCount = totalPlaintextBytes,
            expectedSha256Hex = expectedPlaintextSha256Hex,
            expectedByteCount = null,
        )
        return StagedArchiveResult(
            header = header,
            stagedFile = stagedFile,
            plaintextByteCount = totalPlaintextBytes,
            plaintextSha256Hex = actualSha256Hex,
            unlockedSlot = unlockedSlot,
        )
    }

    // ---- Internal legacy v1 helpers ----

    private fun decryptV1Plaintext(
        header: PsmsbakHeader,
        headerBytes: ByteArray,
        ciphertextStream: InputStream,
        credential: BackupUnlockCredential,
        kdfProvider: KeyDerivationProvider,
    ): Triple<ByteArray, String, UnlockSlot> {
        if (header.cipherAlgorithm != PsmsbakHeader.CIPHER_TINK_AES_256_GCM) {
            throw GeneralSecurityException("Unsupported v1 cipher algorithm: ${header.cipherAlgorithm}")
        }
        val ciphertext = ciphertextStream.readBytes()
        if (ciphertext.isEmpty()) {
            throw GeneralSecurityException("Empty v1 .psmsbak ciphertext")
        }

        var kek: ByteArray? = null
        var dek: ByteArray? = null
        var normalizedRecovery: CharArray? = null

        try {
            val (unwrappedDek, unlockedSlot) = when (credential) {
                is BackupUnlockCredential.Passphrase -> {
                    val salt = decodeBase64Strict(header.passphraseSaltBase64, "passphraseSaltBase64")
                    val wrappedDek = decodeBase64Strict(header.wrappedDekPassphraseBase64, "wrappedDekPassphraseBase64")
                    val derivedKek = kdfProvider.deriveKey(credential.value, salt, header.kdfSpec)
                    kek = derivedKek
                    AesGcmJce(derivedKek).decrypt(wrappedDek, V1_PASSPHRASE_SLOT_AAD) to UnlockSlot.PASSPHRASE_SLOT_1
                }
                is BackupUnlockCredential.RecoveryKey -> {
                    val saltB64 = header.recoverySaltBase64
                        ?: throw GeneralSecurityException("Archive does not contain a recovery key slot")
                    val wrappedDekB64 = header.wrappedDekRecoveryBase64
                        ?: throw GeneralSecurityException("Archive does not contain a wrapped recovery key")
                    val normalized = RecoveryKeyGenerator.normalize(credential.formattedKey)
                    normalizedRecovery = normalized
                    val salt = decodeBase64Strict(saltB64, "recoverySaltBase64")
                    val wrappedDek = decodeBase64Strict(wrappedDekB64, "wrappedDekRecoveryBase64")
                    val derivedKek = kdfProvider.deriveKey(normalized, salt, header.kdfSpec)
                    kek = derivedKek
                    AesGcmJce(derivedKek).decrypt(wrappedDek, V1_RECOVERY_SLOT_AAD) to UnlockSlot.RECOVERY_KEY_SLOT_2
                }
            }
            dek = unwrappedDek

            val plaintextBytes = AesGcmJce(unwrappedDek).decrypt(ciphertext, headerBytes)
            val actualSha256 = sha256Hex(plaintextBytes)
            if (!SecretMemory.constantTimeEquals(
                    actualSha256.toByteArray(StandardCharsets.US_ASCII),
                    header.payloadSha256Hex.lowercase().toByteArray(StandardCharsets.US_ASCII),
                )
            ) {
                throw GeneralSecurityException("Archive payload SHA-256 checksum mismatch")
            }
            return Triple(plaintextBytes, actualSha256, unlockedSlot)
        } finally {
            SecretMemory.zeroize(kek)
            SecretMemory.zeroize(dek)
            SecretMemory.zeroize(normalizedRecovery)
        }
    }

    private fun verifyV1Stream(
        header: PsmsbakHeader,
        headerBytes: ByteArray,
        ciphertextStream: InputStream,
        credential: BackupUnlockCredential,
        expectedPlaintextSha256Hex: String?,
        expectedPlaintextByteCount: Long?,
        kdfProvider: KeyDerivationProvider,
    ): VerifiedArchiveStreamResult {
        val (plaintextBytes, actualSha256, unlockedSlot) = decryptV1Plaintext(
            header = header,
            headerBytes = headerBytes,
            ciphertextStream = ciphertextStream,
            credential = credential,
            kdfProvider = kdfProvider,
        )
        try {
            verifyExpectedDigestAndLength(
                actualSha256Hex = actualSha256,
                actualByteCount = plaintextBytes.size.toLong(),
                expectedSha256Hex = expectedPlaintextSha256Hex,
                expectedByteCount = expectedPlaintextByteCount,
            )
            return VerifiedArchiveStreamResult(
                header = header,
                plaintextByteCount = plaintextBytes.size.toLong(),
                plaintextSha256Hex = actualSha256,
                unlockedSlot = unlockedSlot,
            )
        } finally {
            SecretMemory.zeroize(plaintextBytes)
        }
    }

    private fun decryptV1ToFile(
        header: PsmsbakHeader,
        headerBytes: ByteArray,
        ciphertextStream: InputStream,
        credential: BackupUnlockCredential,
        stagedFile: File,
        expectedPlaintextSha256Hex: String?,
        kdfProvider: KeyDerivationProvider,
    ): StagedArchiveResult {
        val (plaintextBytes, actualSha256, unlockedSlot) = decryptV1Plaintext(
            header = header,
            headerBytes = headerBytes,
            ciphertextStream = ciphertextStream,
            credential = credential,
            kdfProvider = kdfProvider,
        )
        try {
            verifyExpectedDigestAndLength(
                actualSha256Hex = actualSha256,
                actualByteCount = plaintextBytes.size.toLong(),
                expectedSha256Hex = expectedPlaintextSha256Hex,
                expectedByteCount = null,
            )
            FileOutputStream(stagedFile).use { fos ->
                fos.write(plaintextBytes)
                fos.fd.sync()
            }
            return StagedArchiveResult(
                header = header,
                stagedFile = stagedFile,
                plaintextByteCount = plaintextBytes.size.toLong(),
                plaintextSha256Hex = actualSha256,
                unlockedSlot = unlockedSlot,
            )
        } finally {
            SecretMemory.zeroize(plaintextBytes)
        }
    }

    // ---- Shared framing, Tink keyset & MAC helpers ----

    private fun readHeaderPrefix(inputStream: InputStream): Pair<PsmsbakHeader, ByteArray> {
        val magic = readExact(inputStream, MAGIC_BYTES.size, "magic header")
        if (!magic.contentEquals(MAGIC_BYTES)) {
            throw GeneralSecurityException("Invalid .psmsbak magic header")
        }
        val lengthBytes = readExact(inputStream, 4, "header length")
        val headerLength = ByteBuffer.wrap(lengthBytes).order(ByteOrder.BIG_ENDIAN).int
        if (headerLength <= 0 || headerLength > MAX_HEADER_BYTES) {
            throw GeneralSecurityException("Invalid .psmsbak header length: $headerLength")
        }
        val headerBytes = readExact(inputStream, headerLength, "header JSON")
        val header = try {
            json.decodeFromString<PsmsbakHeader>(String(headerBytes, StandardCharsets.UTF_8))
        } catch (e: Exception) {
            throw GeneralSecurityException("Malformed .psmsbak header JSON", e)
        }
        if (header.formatVersion != PsmsbakHeader.LEGACY_FORMAT_VERSION &&
            header.formatVersion != PsmsbakHeader.CURRENT_FORMAT_VERSION
        ) {
            throw GeneralSecurityException("Unsupported .psmsbak format version: ${header.formatVersion}")
        }
        header.kdfSpec.validateForHeaderOrThrow()
        return header to headerBytes
    }

    private fun verifyDekParametersAndHeaderMac(
        dekKeysetHandle: KeysetHandle,
        header: PsmsbakHeader,
        backupId: UUID,
        headerMacTag: ByteArray,
    ) {
        if (dekKeysetHandle.size() != 1) {
            throw GeneralSecurityException("Expected exactly 1 DEK in backup keyset, found ${dekKeysetHandle.size()}")
        }
        val primaryKey = dekKeysetHandle.primary.key
        if (primaryKey !is AesGcmHkdfStreamingKey ||
            primaryKey.parameters != PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB
        ) {
            throw GeneralSecurityException(
                "Unwrapped backup DEK does not match required AES256_GCM_HKDF_1MB parameters"
            )
        }

        val headerWithoutMac = header.copy(headerMacBase64 = null)
        val canonicalHeaderBytes = json.encodeToString(headerWithoutMac).toByteArray(StandardCharsets.UTF_8)
        val headerMac = buildHeaderCommitmentMac(dekKeysetHandle, backupId)
        headerMac.verifyMac(headerMacTag, canonicalHeaderBytes)
    }

    private fun buildKekAead(kekBytes: ByteArray, slot: UnlockSlot): Aead {
        val aesGcmKey = AesGcmKey.builder()
            .setParameters(PredefinedAeadParameters.AES256_GCM)
            .setKeyBytes(SecretBytes.copyFrom(kekBytes, InsecureSecretKeyAccess.get()))
            .setIdRequirement(slot.slotNumber)
            .build()
        val kekHandle = KeysetHandle.newBuilder()
            .addEntry(KeysetHandle.importKey(aesGcmKey).withFixedId(slot.slotNumber).makePrimary())
            .build()
        return kekHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private fun buildHeaderCommitmentMac(dekKeysetHandle: KeysetHandle, backupId: UUID): Mac {
        val dekKey = dekKeysetHandle.primary.key as? AesGcmHkdfStreamingKey
            ?: throw GeneralSecurityException("Primary backup DEK must be AesGcmHkdfStreamingKey")
        val dekRawBytes = dekKey.initialKeyMaterial.toByteArray(InsecureSecretKeyAccess.get())
        var macKeyBytes: ByteArray? = null
        try {
            val backupIdSalt = ByteBuffer.allocate(16)
                .order(ByteOrder.BIG_ENDIAN)
                .putLong(backupId.mostSignificantBits)
                .putLong(backupId.leastSignificantBits)
                .array()
            macKeyBytes = Hkdf.computeHkdf(
                HKDF_HMAC_SHA256,
                dekRawBytes,
                backupIdSalt,
                V2_HEADER_MAC_HKDF_INFO,
                MAC_KEY_BYTES,
            )
            val hmacKey = HmacKey.builder()
                .setParameters(PredefinedMacParameters.HMAC_SHA256_256BITTAG)
                .setKeyBytes(SecretBytes.copyFrom(macKeyBytes, InsecureSecretKeyAccess.get()))
                .setIdRequirement(HEADER_MAC_KEY_ID)
                .build()
            val macHandle = KeysetHandle.newBuilder()
                .addEntry(KeysetHandle.importKey(hmacKey).withFixedId(HEADER_MAC_KEY_ID).makePrimary())
                .build()
            return macHandle.getPrimitive(RegistryConfiguration.get(), Mac::class.java)
        } finally {
            SecretMemory.zeroize(dekRawBytes)
            SecretMemory.zeroize(macKeyBytes)
        }
    }

    private fun buildV2SlotAssociatedData(
        backupId: UUID,
        createdAtEpochMs: Long,
        slot: UnlockSlot,
        slotSalt: ByteArray,
        slot1KdfSpec: KdfSpec?,
    ): ByteArray {
        val kdfBytes = if (slot1KdfSpec != null) 1 + 4 + 4 + 4 + 4 else 0
        val capacity = V2_SLOT_AAD_DOMAIN.size + 1 + 1 + 16 + 8 + slotSalt.size + kdfBytes
        val buf = ByteBuffer.allocate(capacity).order(ByteOrder.BIG_ENDIAN)
        buf.put(V2_SLOT_AAD_DOMAIN)
        buf.put(PsmsbakHeader.CURRENT_FORMAT_VERSION.toByte())
        buf.put(slot.slotNumber.toByte())
        buf.putLong(backupId.mostSignificantBits)
        buf.putLong(backupId.leastSignificantBits)
        buf.putLong(createdAtEpochMs)
        buf.put(slotSalt)
        if (slot1KdfSpec != null) {
            buf.put(slot1KdfSpec.algorithm.ordinal.toByte())
            buf.putInt(slot1KdfSpec.argon2MemoryKiB)
            buf.putInt(slot1KdfSpec.argon2Iterations)
            buf.putInt(slot1KdfSpec.argon2Parallelism)
            buf.putInt(slot1KdfSpec.pbkdf2Iterations)
        }
        return buf.array()
    }

    private fun writeJsonRecord(dos: DataOutputStream, type: Byte, jsonText: String) {
        val bytes = jsonText.toByteArray(StandardCharsets.UTF_8)
        dos.writeByte(type.toInt())
        dos.writeInt(bytes.size)
        dos.write(bytes)
    }

    private fun readJsonRecord(dis: DataInputStream): String {
        val length = dis.readInt()
        if (length < 0 || length > MAX_RECORD_JSON_BYTES) {
            throw GeneralSecurityException("Invalid v2 record JSON length: $length")
        }
        val bytes = ByteArray(length)
        dis.readFully(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun verifyExpectedDigestAndLength(
        actualSha256Hex: String,
        actualByteCount: Long,
        expectedSha256Hex: String?,
        expectedByteCount: Long?,
    ) {
        if (expectedByteCount != null && actualByteCount != expectedByteCount) {
            throw GeneralSecurityException(
                "Archive plaintext byte count mismatch: expected $expectedByteCount, got $actualByteCount"
            )
        }
        if (expectedSha256Hex != null &&
            !SecretMemory.constantTimeEquals(
                expectedSha256Hex.lowercase().toByteArray(StandardCharsets.US_ASCII),
                actualSha256Hex.toByteArray(StandardCharsets.US_ASCII),
            )
        ) {
            throw GeneralSecurityException("Archive payload SHA-256 checksum mismatch")
        }
    }

    private fun readExact(inputStream: InputStream, length: Int, section: String): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = inputStream.read(out, offset, length - offset)
            if (read < 0) {
                throw GeneralSecurityException(
                    "Truncated .psmsbak $section: expected $length bytes, got $offset",
                    EOFException("Truncated $section"),
                )
            }
            offset += read
        }
        return out
    }

    private fun decodeBase64Strict(encoded: String, fieldName: String): ByteArray {
        return try {
            Base64.getDecoder().decode(encoded)
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException("Invalid Base64 in $fieldName", e)
        }
    }

    private class NonClosingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
        }

        override fun close() {
            out.flush()
        }
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private var remaining: Long,
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = delegate.read()
            if (b < 0) {
                throw GeneralSecurityException("Truncated MMS binary part: $remaining bytes remaining")
            }
            remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val read = delegate.read(b, off, toRead)
            if (read < 0) {
                throw GeneralSecurityException("Truncated MMS binary part: $remaining bytes remaining")
            }
            remaining -= read
            return read
        }

        fun drainRemaining() {
            if (remaining <= 0L) return
            val buf = ByteArray(minOf(remaining, IO_CHUNK_BYTES.toLong()).toInt())
            while (remaining > 0L) {
                val r = read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (r < 0) break
            }
        }
    }

    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    private fun ByteArray.toHexLower(): String {
        val chars = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = HEX_DIGITS[v ushr 4]
            chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(chars)
    }
}
