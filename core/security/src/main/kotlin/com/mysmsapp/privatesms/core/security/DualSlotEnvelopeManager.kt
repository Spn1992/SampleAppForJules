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
import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.util.SecretBytes
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class UnlockSlot(
    val slotNumber: Int,
) {
    PASSPHRASE_SLOT_1(1),
    RECOVERY_KEY_SLOT_2(2),
}

class CreatedBackupEnvelope(
    val header: BackupEnvelopeHeader,
    val streamingAead: StreamingAead,
    val slot1BackendUsed: DerivedSlot1Kek.Backend,
) {
    val associatedData: ByteArray get() = header.rawHeaderBytes
}

/**
 * Short-lived [Closeable] session returned by [DualSlotEnvelopeManager.createEnvelopeSession] that
 * retains the derived Slot 1 KEK in memory solely for mandatory post-write archive verification
 * and zeroizes the KEK buffer on [close].
 */
class CreatedBackupEnvelopeSession internal constructor(
    val envelope: CreatedBackupEnvelope,
    private val slot1KekBytes: ByteArray,
    private val slot1Salt: ByteArray,
    private val slot1KdfSpec: Slot1KdfSpec,
    private val envelopeManager: DualSlotEnvelopeManager,
) : Closeable {
    @Volatile
    private var closed: Boolean = false

    fun unwrapForVerification(readBackHeader: BackupEnvelopeHeader): OpenedBackupEnvelope {
        check(!closed) { "CreatedBackupEnvelopeSession has already been closed and zeroized" }
        if (readBackHeader.slot1KdfSpec != slot1KdfSpec) {
            throw GeneralSecurityException(
                "Post-backup verification failed: header Slot 1 KDF parameters mutated on disk",
            )
        }
        if (!SecretMemory.constantTimeEquals(readBackHeader.slot1Salt, slot1Salt)) {
            throw GeneralSecurityException(
                "Post-backup verification failed: header Slot 1 salt mutated on disk",
            )
        }
        return envelopeManager.unwrapSlot1WithKek(readBackHeader, slot1KekBytes)
    }

    override fun close() {
        if (closed) return
        closed = true
        SecretMemory.zeroize(slot1KekBytes)
        SecretMemory.zeroize(slot1Salt)
    }
}

class OpenedBackupEnvelope(
    val header: BackupEnvelopeHeader,
    val streamingAead: StreamingAead,
    val unlockedSlot: UnlockSlot,
) {
    val associatedData: ByteArray get() = header.rawHeaderBytes
}

/**
 * Dual-slot envelope manager for streaming backups:
 * 1. Generates a fresh random 256-bit DEK per backup with [PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB].
 * 2. Wraps the DEK keyset in Slot 1 (passphrase KEK) and Slot 2 (recovery-key KEK) using
 *    [TinkProtoKeysetFormat.serializeEncryptedKeyset].
 * 3. Computes a key-committing HMAC-SHA256 tag over the entire header (including both slots) using
 *    [PredefinedMacParameters.HMAC_SHA256_256BITTAG] because AES-GCM is not key-committing across distinct keys.
 * 4. Unwraps from either slot via [TinkProtoKeysetFormat.parseEncryptedKeyset] and verifies the
 *    header HMAC-SHA256 commitment tag before returning the [StreamingAead] primitive.
 */
@Singleton
class DualSlotEnvelopeManager(
    private val keyDerivation: BackupKeyDerivation = BackupKeyDerivation(),
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    @Inject
    constructor(keyDerivation: BackupKeyDerivation) : this(
        keyDerivation = keyDerivation,
        secureRandom = SecureRandom(),
    )

    init {
        TinkInitializer.ensureRegistered()
    }

    fun createEnvelope(
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        argon2Config: Argon2idConfig = Argon2idConfig(),
        backupId: UUID = UUID.randomUUID(),
        createdAtEpochMillis: Long = System.currentTimeMillis(),
        kdfFallbackPolicy: KdfFallbackPolicy = KdfFallbackPolicy.STRICT_ARGON2ID,
    ): CreatedBackupEnvelope =
        createEnvelopeSession(
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            argon2Config = argon2Config,
            backupId = backupId,
            createdAtEpochMillis = createdAtEpochMillis,
            kdfFallbackPolicy = kdfFallbackPolicy,
        ).use { it.envelope }

    @Suppress("LongParameterList")
    fun createEnvelopeSession(
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        argon2Config: Argon2idConfig = Argon2idConfig(),
        backupId: UUID = UUID.randomUUID(),
        createdAtEpochMillis: Long = System.currentTimeMillis(),
        kdfFallbackPolicy: KdfFallbackPolicy = KdfFallbackPolicy.STRICT_ARGON2ID,
    ): CreatedBackupEnvelopeSession {
        TinkInitializer.ensureRegistered()
        val dekKeysetHandle = generateDekKeysetHandle()
        val slot1Salt = randomSalt(secureRandom)
        val slot2Salt = randomSalt(secureRandom)
        val derivedSlot1 =
            keyDerivation.deriveNewSlot1PassphraseKek(passphrase, slot1Salt, argon2Config, kdfFallbackPolicy)
        var slot2KekBytes: ByteArray? = null
        try {
            val slot1WrappedKeyset =
                wrapKeysetForSlot(
                    dekKeysetHandle,
                    derivedSlot1.kekBytes,
                    backupId,
                    createdAtEpochMillis,
                    UnlockSlot.PASSPHRASE_SLOT_1,
                    slot1Salt,
                    derivedSlot1.kdfSpec,
                )
            slot2KekBytes = keyDerivation.deriveSlot2RecoveryKek(recoveryKey, slot2Salt, backupId)
            val slot2WrappedKeyset =
                wrapKeysetForSlot(
                    dekKeysetHandle,
                    slot2KekBytes,
                    backupId,
                    createdAtEpochMillis,
                    UnlockSlot.RECOVERY_KEY_SLOT_2,
                    slot2Salt,
                    null,
                )
            val headerMac = buildHeaderCommitmentMac(dekKeysetHandle, backupId)
            val header =
                BackupEnvelopeHeader.assemble(
                    backupId = backupId,
                    createdAtEpochMillis = createdAtEpochMillis,
                    slot1KdfSpec = derivedSlot1.kdfSpec,
                    slot1Salt = slot1Salt,
                    slot1WrappedKeyset = slot1WrappedKeyset,
                    slot2KdfAlgorithm = Slot2KdfAlgorithm.HKDF_SHA256,
                    slot2Salt = slot2Salt,
                    slot2WrappedKeyset = slot2WrappedKeyset,
                    expectedMacTagLength = PredefinedMacParameters.HMAC_SHA256_256BITTAG.totalTagSizeBytes,
                    computeHeaderMac = { prefixBytes -> headerMac.computeMac(prefixBytes) },
                )
            val streamingAead = dekKeysetHandle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
            return CreatedBackupEnvelopeSession(
                envelope = CreatedBackupEnvelope(header, streamingAead, derivedSlot1.backendUsed),
                slot1KekBytes = derivedSlot1.kekBytes.copyOf(),
                slot1Salt = slot1Salt.copyOf(),
                slot1KdfSpec = derivedSlot1.kdfSpec,
                envelopeManager = this,
            )
        } finally {
            SecretMemory.zeroize(derivedSlot1.kekBytes)
            SecretMemory.zeroize(slot2KekBytes)
        }
    }

    fun unwrapWithPassphrase(
        header: BackupEnvelopeHeader,
        passphrase: CharArray,
    ): OpenedBackupEnvelope {
        TinkInitializer.ensureRegistered()
        val slot1Salt = header.slot1Salt
        val slot1KekBytes =
            keyDerivation.deriveSlot1KekFromHeader(
                passphrase = passphrase,
                salt = slot1Salt,
                spec = header.slot1KdfSpec,
            )
        try {
            return unwrapSlot1WithKek(header, slot1KekBytes)
        } finally {
            SecretMemory.zeroize(slot1KekBytes)
        }
    }

    internal fun unwrapSlot1WithKek(
        header: BackupEnvelopeHeader,
        slot1KekBytes: ByteArray,
    ): OpenedBackupEnvelope {
        TinkInitializer.ensureRegistered()
        val slot1Aead = buildKekAead(slot1KekBytes, UnlockSlot.PASSPHRASE_SLOT_1)
        val slot1Aad =
            buildSlotAssociatedData(
                backupId = header.backupId,
                createdAtEpochMillis = header.createdAtEpochMillis,
                slot = UnlockSlot.PASSPHRASE_SLOT_1,
                slotSalt = header.slot1Salt,
                slot1KdfSpec = header.slot1KdfSpec,
            )
        val dekKeysetHandle =
            TinkProtoKeysetFormat.parseEncryptedKeyset(
                header.slot1WrappedKeyset,
                slot1Aead,
                slot1Aad,
                RegistryConfiguration.get(),
            )
        verifyDekParametersAndHeaderMac(dekKeysetHandle, header)
        val streamingAead =
            dekKeysetHandle.getPrimitive(
                RegistryConfiguration.get(),
                StreamingAead::class.java,
            )
        return OpenedBackupEnvelope(
            header = header,
            streamingAead = streamingAead,
            unlockedSlot = UnlockSlot.PASSPHRASE_SLOT_1,
        )
    }

    fun unwrapWithRecoveryKey(
        header: BackupEnvelopeHeader,
        recoveryKey: RecoveryKey,
    ): OpenedBackupEnvelope {
        TinkInitializer.ensureRegistered()
        val slot2Salt = header.slot2Salt
        val slot2KekBytes =
            keyDerivation.deriveSlot2RecoveryKek(
                recoveryKey = recoveryKey,
                salt = slot2Salt,
                backupId = header.backupId,
            )
        try {
            val slot2Aead = buildKekAead(slot2KekBytes, UnlockSlot.RECOVERY_KEY_SLOT_2)
            val slot2Aad =
                buildSlotAssociatedData(
                    backupId = header.backupId,
                    createdAtEpochMillis = header.createdAtEpochMillis,
                    slot = UnlockSlot.RECOVERY_KEY_SLOT_2,
                    slotSalt = slot2Salt,
                    slot1KdfSpec = null,
                )
            val dekKeysetHandle =
                TinkProtoKeysetFormat.parseEncryptedKeyset(
                    header.slot2WrappedKeyset,
                    slot2Aead,
                    slot2Aad,
                    RegistryConfiguration.get(),
                )
            verifyDekParametersAndHeaderMac(dekKeysetHandle, header)
            val streamingAead =
                dekKeysetHandle.getPrimitive(
                    RegistryConfiguration.get(),
                    StreamingAead::class.java,
                )
            return OpenedBackupEnvelope(
                header = header,
                streamingAead = streamingAead,
                unlockedSlot = UnlockSlot.RECOVERY_KEY_SLOT_2,
            )
        } finally {
            SecretMemory.zeroize(slot2KekBytes)
        }
    }

    private fun verifyDekParametersAndHeaderMac(
        dekKeysetHandle: KeysetHandle,
        header: BackupEnvelopeHeader,
    ) {
        if (dekKeysetHandle.size() != 1) {
            throw GeneralSecurityException("Expected exactly 1 DEK in backup keyset, found ${dekKeysetHandle.size()}")
        }
        val primaryKey = dekKeysetHandle.primary.key
        if (primaryKey !is AesGcmHkdfStreamingKey ||
            primaryKey.parameters != PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB
        ) {
            throw GeneralSecurityException(
                "Unwrapped backup DEK does not match required AES256_GCM_HKDF_1MB parameters",
            )
        }

        val headerMac = buildHeaderCommitmentMac(dekKeysetHandle, header.backupId)
        headerMac.verifyMac(header.headerMacTag, header.headerPrefixForMac)
    }

    private fun buildKekAead(
        kekBytes: ByteArray,
        slot: UnlockSlot,
    ): Aead {
        val aesGcmKey =
            AesGcmKey
                .builder()
                .setParameters(PredefinedAeadParameters.AES256_GCM)
                .setKeyBytes(SecretBytes.copyFrom(kekBytes, InsecureSecretKeyAccess.get()))
                .setIdRequirement(slot.slotNumber)
                .build()
        val kekHandle =
            KeysetHandle
                .newBuilder()
                .addEntry(KeysetHandle.importKey(aesGcmKey).withFixedId(slot.slotNumber).makePrimary())
                .build()
        return kekHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private fun buildHeaderCommitmentMac(
        dekKeysetHandle: KeysetHandle,
        backupId: UUID,
    ): Mac {
        val dekKey =
            dekKeysetHandle.primary.key as? AesGcmHkdfStreamingKey
                ?: throw GeneralSecurityException("Primary backup DEK must be AesGcmHkdfStreamingKey")
        val dekRawBytes = dekKey.initialKeyMaterial.toByteArray(InsecureSecretKeyAccess.get())
        var macKeyBytes: ByteArray? = null
        try {
            val backupIdSalt =
                ByteBuffer
                    .allocate(16)
                    .order(ByteOrder.BIG_ENDIAN)
                    .putLong(backupId.mostSignificantBits)
                    .putLong(backupId.leastSignificantBits)
                    .array()
            macKeyBytes =
                Hkdf.computeHkdf(
                    HKDF_HMAC_SHA256,
                    dekRawBytes,
                    backupIdSalt,
                    HEADER_MAC_HKDF_INFO,
                    MAC_KEY_BYTES,
                )
            val hmacKey =
                HmacKey
                    .builder()
                    .setParameters(PredefinedMacParameters.HMAC_SHA256_256BITTAG)
                    .setKeyBytes(SecretBytes.copyFrom(macKeyBytes, InsecureSecretKeyAccess.get()))
                    .setIdRequirement(HEADER_MAC_KEY_ID)
                    .build()
            val macHandle =
                KeysetHandle
                    .newBuilder()
                    .addEntry(KeysetHandle.importKey(hmacKey).withFixedId(HEADER_MAC_KEY_ID).makePrimary())
                    .build()
            return macHandle.getPrimitive(RegistryConfiguration.get(), Mac::class.java)
        } finally {
            SecretMemory.zeroize(dekRawBytes)
            SecretMemory.zeroize(macKeyBytes)
        }
    }

    private fun buildSlotAssociatedData(
        backupId: UUID,
        createdAtEpochMillis: Long,
        slot: UnlockSlot,
        slotSalt: ByteArray,
        slot1KdfSpec: Slot1KdfSpec?,
    ): ByteArray {
        val kdfBytes = if (slot1KdfSpec != null) 1 + 4 + 4 + 4 else 0
        val exactCapacity = SLOT_AAD_DOMAIN.size + 1 + 1 + 16 + 8 + slotSalt.size + kdfBytes
        val buffer = ByteBuffer.allocate(exactCapacity).order(ByteOrder.BIG_ENDIAN)
        buffer.put(SLOT_AAD_DOMAIN)
        buffer.put(BackupEnvelopeHeader.CURRENT_FORMAT_VERSION.toByte())
        buffer.put(slot.slotNumber.toByte())
        buffer.putLong(backupId.mostSignificantBits)
        buffer.putLong(backupId.leastSignificantBits)
        buffer.putLong(createdAtEpochMillis)
        buffer.put(slotSalt)
        if (slot1KdfSpec != null) {
            buffer.put(slot1KdfSpec.algorithm.id)
            buffer.putInt(slot1KdfSpec.memoryKiB)
            buffer.putInt(slot1KdfSpec.iterations)
            buffer.putInt(slot1KdfSpec.parallelism)
        }
        val out = ByteArray(buffer.position())
        buffer.flip()
        buffer.get(out)
        return out
    }

    @Suppress("LongParameterList")
    private fun wrapKeysetForSlot(
        dekKeysetHandle: KeysetHandle,
        kekBytes: ByteArray,
        backupId: UUID,
        createdAtEpochMillis: Long,
        slot: UnlockSlot,
        slotSalt: ByteArray,
        slot1KdfSpec: Slot1KdfSpec?,
    ): ByteArray {
        val slotAead = buildKekAead(kekBytes, slot)
        val slotAad = buildSlotAssociatedData(backupId, createdAtEpochMillis, slot, slotSalt, slot1KdfSpec)
        return TinkProtoKeysetFormat.serializeEncryptedKeyset(
            dekKeysetHandle,
            slotAead,
            slotAad,
            RegistryConfiguration.get(),
        )
    }

    companion object {
        private const val HKDF_HMAC_SHA256 = "HMACSHA256"
        private const val MAC_KEY_BYTES = 32
        private const val HEADER_MAC_KEY_ID = 100
        private val HEADER_MAC_HKDF_INFO =
            "privatesms-backup-v1-header-commitment-hmac-sha256".toByteArray(StandardCharsets.UTF_8)
        private val SLOT_AAD_DOMAIN =
            "PSMSBK01-SLOT".toByteArray(StandardCharsets.US_ASCII)
    }
}

private fun generateDekKeysetHandle(): KeysetHandle =
    KeysetHandle
        .newBuilder()
        .addEntry(
            KeysetHandle
                .generateEntryFromParameters(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB)
                .withRandomId()
                .makePrimary(),
        ).build()

private fun randomSalt(secureRandom: SecureRandom): ByteArray =
    ByteArray(BackupKeyDerivation.SALT_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
