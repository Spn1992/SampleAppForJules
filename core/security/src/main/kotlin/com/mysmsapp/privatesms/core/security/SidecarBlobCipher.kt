package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKey
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.mysmsapp.privatesms.core.common.CountingOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID

data class EncryptedBlobResult(
    val sha256Hex: String,
    val keyBase64: String,
    val originBackupId: UUID,
    val plaintextSizeBytes: Long,
    val encryptedSizeBytes: Long,
) {
    val storageId: String
        get() = SidecarBlobCipher.blobStorageId(sha256Hex, originBackupId, keyBase64)
}

/**
 * End-to-end streaming cipher for sidecar MMS blobs (`blobs/<sha256>-<keyTag>.psmsblob`, with
 * legacy `<sha256>.psmsblob` fallback).
 *
 * - Encrypts every blob exclusively with Google Tink [PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB]
 *   using a fresh random per-blob 256-bit keyset stored only inside the encrypted `PSMSBK01` manifest.
 * - Binds both the canonical lowercase `sha256` digest and `backupId` as AEAD Associated Data so
 *   blobs cannot be swapped or substituted across digests or backup identities.
 * - Derives deterministic key-bound storage identifiers (`<sha256>-<keyTag>`) from
 *   `(sha256, originBackupId, keyBase64)` so re-encrypting an attachment under a fresh key never
 *   collides with or silently reuses incompatible ciphertext on Drive or local SAF.
 * - Streams in fixed 64 KiB chunks so multi-hundred-MB MMS attachments stay strictly under `-Xmx256m`.
 */
@Suppress("TooManyFunctions")
object SidecarBlobCipher {
    const val BLOB_EXTENSION = ".psmsblob"
    const val BLOBS_SUBFOLDER_NAME = "blobs"
    const val KEY_TAG_HEX_LENGTH = 32
    const val DEFAULT_STAGE_IN_MEMORY_LIMIT_BYTES = 512 * 1024
    const val STAGE_TEMP_FILE_PREFIX = "psms-blob-stage-"
    const val STAGE_TEMP_FILE_SUFFIX = ".tink.tmp"
    private const val LEGACY_SHA256_HEX_LENGTH = 64
    private const val SHORT_KEY_TAG_HEX_LENGTH = 16
    private const val STREAM_BUFFER_SIZE_BYTES = 64 * 1024
    private const val AAD_PREFIX = "PSMSBLOB01"
    private const val KEY_TAG_DOMAIN = "PSMSBLOB01-KEYTAG"

    init {
        TinkInitializer.ensureRegistered()
    }

    /**
     * Derives the deterministic key-bound storage identifier (`<sha256>-<keyTag>`) for a sidecar
     * blob from its canonical plaintext SHA-256 digest, [originBackupId], and [keyBase64].
     */
    fun blobStorageId(
        sha256Hex: String,
        originBackupId: UUID,
        keyBase64: String,
    ): String {
        val canonicalHash = validateSha256Hex(sha256Hex)
        val normalizedKey = keyBase64.trim()
        if (normalizedKey.isEmpty()) {
            throw GeneralSecurityException("Sidecar blob key must not be blank")
        }
        val keyBytes = normalizedKey.toByteArray(Charsets.UTF_8)
        val tagHex =
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                digest.update("$KEY_TAG_DOMAIN:$canonicalHash:$originBackupId:".toByteArray(Charsets.UTF_8))
                digest.update(keyBytes)
                digest.digest().toHexString(startIndex = 0, endIndex = KEY_TAG_HEX_LENGTH / 2)
            } finally {
                SecretMemory.zeroize(keyBytes)
            }
        return "$canonicalHash-$tagHex"
    }

    /**
     * Overload accepting a serialized UUID string for [originBackupId].
     */
    fun blobStorageId(
        sha256Hex: String,
        originBackupId: String,
        keyBase64: String,
    ): String {
        val parsedUuid =
            try {
                UUID.fromString(originBackupId.trim())
            } catch (e: IllegalArgumentException) {
                throw GeneralSecurityException("Malformed sidecar blob originBackupId UUID", e)
            }
        return blobStorageId(
            sha256Hex = sha256Hex,
            originBackupId = parsedUuid,
            keyBase64 = keyBase64,
        )
    }

    /**
     * Formats a validated blob storage identifier (either key-bound `<sha256>-<keyTag>` or legacy
     * `<sha256>`) as its `.psmsblob` filename.
     */
    fun blobFileName(sha256Hex: String): String = "${validateBlobStorageId(sha256Hex)}$BLOB_EXTENSION"

    /**
     * Validates and canonicalizes either a key-bound storage identifier (`<sha256>-<keyTag>`,
     * with a 16- or 32-hex-character key tag) or a legacy 64-hex-character SHA-256 identifier.
     */
    fun validateBlobStorageId(blobId: String): String {
        val normalized = blobId.trim().lowercase(Locale.ROOT)
        if (isValidBlobStorageId(normalized)) {
            return normalized
        }
        throw GeneralSecurityException("Invalid sidecar blob storage identifier")
    }

    /**
     * Parses a `.psmsblob` filename into its canonical lowercase storage identifier, supporting
     * both key-bound (`<sha256>-<keyTag>.psmsblob`) and legacy (`<sha256>.psmsblob`) filenames.
     */
    fun parseBlobStorageIdFromFileName(fileName: String?): String? {
        if (fileName == null || !fileName.endsWith(BLOB_EXTENSION)) return null
        val stem = fileName.removeSuffix(BLOB_EXTENSION).lowercase(Locale.ROOT)
        return stem.takeIf { isValidBlobStorageId(it) }
    }

    fun buildAssociatedData(
        sha256Hex: String,
        backupId: UUID,
    ): ByteArray {
        val canonicalHash = validateSha256Hex(sha256Hex)
        return "$AAD_PREFIX:$canonicalHash:$backupId".toByteArray(Charsets.UTF_8)
    }

    /**
     * Generates a fresh random per-blob Tink `AES256_GCM_HKDF_1MB` keyset serialized as Base64.
     * Callers that need the deterministic key-bound storage ID before opening a streaming output
     * can generate the key first and pass it to [encryptBlob].
     */
    @Throws(GeneralSecurityException::class)
    fun generateBlobKeyBase64(): String {
        TinkInitializer.ensureRegistered()
        val keysetHandle =
            KeysetHandle
                .newBuilder()
                .addEntry(
                    KeysetHandle
                        .generateEntryFromParameters(
                            PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB,
                        ).withRandomId()
                        .makePrimary(),
                ).build()
        val serializedKeyset =
            TinkProtoKeysetFormat.serializeKeyset(
                keysetHandle,
                InsecureSecretKeyAccess.get(),
            )
        return try {
            Base64.getEncoder().encodeToString(serializedKeyset)
        } finally {
            SecretMemory.zeroize(serializedKeyset)
        }
    }

    /**
     * Generates a fresh random per-blob Tink `AES256_GCM_HKDF_1MB` keyset, streams [plaintextInput]
     * into [ciphertextOutput], verifies the streamed plaintext digest matches [expectedSha256Hex],
     * and returns the serialized per-blob key material (for storage inside the encrypted `PSMSBK01` manifest).
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun encryptBlob(
        plaintextInput: InputStream,
        ciphertextOutput: OutputStream,
        expectedSha256Hex: String,
        backupId: UUID,
    ): EncryptedBlobResult =
        encryptBlob(
            plaintextInput = plaintextInput,
            ciphertextOutput = ciphertextOutput,
            expectedSha256Hex = expectedSha256Hex,
            backupId = backupId,
            keyBase64 = generateBlobKeyBase64(),
        )

    /**
     * Streams [plaintextInput] into [ciphertextOutput] using a caller-generated Tink
     * `AES256_GCM_HKDF_1MB` [keyBase64] and AAD bound to ([expectedSha256Hex], [backupId]),
     * verifying the streamed plaintext digest matches [expectedSha256Hex].
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun encryptBlob(
        plaintextInput: InputStream,
        ciphertextOutput: OutputStream,
        expectedSha256Hex: String,
        backupId: UUID,
        keyBase64: String,
    ): EncryptedBlobResult {
        TinkInitializer.ensureRegistered()
        val canonicalHash = validateSha256Hex(expectedSha256Hex)
        val keysetHandle = parseAndValidateKeyset(keyBase64)

        val streamingAead =
            keysetHandle.getPrimitive(
                RegistryConfiguration.get(),
                StreamingAead::class.java,
            )
        val aad = buildAssociatedData(canonicalHash, backupId)
        val digest = MessageDigest.getInstance("SHA-256")
        val countingOut = CountingOutputStream(ciphertextOutput, closeDelegate = false)
        val plaintextBytes =
            streamEncryptAndDigest(
                streamingAead = streamingAead,
                aad = aad,
                plaintextInput = plaintextInput,
                countingOut = countingOut,
                ciphertextOutput = ciphertextOutput,
                digest = digest,
            )

        val actualHash = digest.digest().toHexString()
        if (!SecretMemory.constantTimeEquals(
                canonicalHash.toByteArray(Charsets.US_ASCII),
                actualHash.toByteArray(Charsets.US_ASCII),
            )
        ) {
            throw GeneralSecurityException(
                "Sidecar blob SHA-256 mismatch during encryption: expected $canonicalHash, got $actualHash",
            )
        }

        return EncryptedBlobResult(
            sha256Hex = canonicalHash,
            keyBase64 = keyBase64,
            originBackupId = backupId,
            plaintextSizeBytes = plaintextBytes,
            encryptedSizeBytes = countingOut.bytesWritten,
        )
    }

    /**
     * Streams [plaintextInput] once to compute its canonical lowercase SHA-256 digest and byte
     * length while staging the payload in bounded memory (spilling payloads larger than
     * [inMemoryLimitBytes] to an ephemerally Tink-encrypted temporary file).
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun stageAndHashBlob(
        plaintextInput: InputStream,
        inMemoryLimitBytes: Int = DEFAULT_STAGE_IN_MEMORY_LIMIT_BYTES,
        stagingDirectory: File? = null,
    ): StagedSidecarBlobPayload =
        SidecarBlobStager.stageAndHash(
            plaintextInput = plaintextInput,
            inMemoryLimitBytes = inMemoryLimitBytes,
            stagingDirectory = stagingDirectory,
        )

    /**
     * Streams [plaintextInput] into [ciphertextOutput] using a caller-generated Tink
     * `AES256_GCM_HKDF_1MB` [keyBase64] and AAD bound to ([precomputedSha256Hex], [backupId]),
     * without running a second SHA-256 pass.
     *
     * Intended exclusively for immutable payloads whose canonical digest was just computed in the
     * same single-pass operation (e.g., via [stageAndHashBlob]). When [expectedPlaintextSizeBytes]
     * is provided, a mismatched stream length fails closed with [GeneralSecurityException].
     */
    @Suppress("LongParameterList")
    @Throws(IOException::class, GeneralSecurityException::class)
    fun encryptPreHashedBlob(
        plaintextInput: InputStream,
        ciphertextOutput: OutputStream,
        precomputedSha256Hex: String,
        backupId: UUID,
        keyBase64: String,
        expectedPlaintextSizeBytes: Long? = null,
    ): EncryptedBlobResult {
        TinkInitializer.ensureRegistered()
        val canonicalHash = validateSha256Hex(precomputedSha256Hex)
        val keysetHandle = parseAndValidateKeyset(keyBase64)

        val streamingAead =
            keysetHandle.getPrimitive(
                RegistryConfiguration.get(),
                StreamingAead::class.java,
            )
        val aad = buildAssociatedData(canonicalHash, backupId)
        val countingOut = CountingOutputStream(ciphertextOutput, closeDelegate = false)
        val plaintextBytes =
            streamEncryptAndDigest(
                streamingAead = streamingAead,
                aad = aad,
                plaintextInput = plaintextInput,
                countingOut = countingOut,
                ciphertextOutput = ciphertextOutput,
                digest = null,
            )

        if (expectedPlaintextSizeBytes != null && plaintextBytes != expectedPlaintextSizeBytes) {
            throw GeneralSecurityException(
                "Sidecar blob plaintext length mismatch during encryption: " +
                    "expected $expectedPlaintextSizeBytes, got $plaintextBytes",
            )
        }

        return EncryptedBlobResult(
            sha256Hex = canonicalHash,
            keyBase64 = keyBase64,
            originBackupId = backupId,
            plaintextSizeBytes = plaintextBytes,
            encryptedSizeBytes = countingOut.bytesWritten,
        )
    }

    @Suppress("LongParameterList")
    private fun streamEncryptAndDigest(
        streamingAead: StreamingAead,
        aad: ByteArray,
        plaintextInput: InputStream,
        countingOut: CountingOutputStream,
        ciphertextOutput: OutputStream,
        digest: MessageDigest?,
    ): Long {
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        return try {
            val plaintextBytes =
                streamingAead.newEncryptingStream(countingOut, aad).use { encryptingStream ->
                    copyEncryptingChunks(plaintextInput, encryptingStream, digest, buffer)
                }
            ciphertextOutput.flush()
            plaintextBytes
        } finally {
            SecretMemory.zeroize(buffer)
        }
    }

    private fun copyEncryptingChunks(
        plaintextInput: InputStream,
        encryptingStream: OutputStream,
        digest: MessageDigest?,
        buffer: ByteArray,
    ): Long {
        var plaintextBytes = 0L
        while (true) {
            val read = plaintextInput.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            digest?.update(buffer, 0, read)
            encryptingStream.write(buffer, 0, read)
            plaintextBytes += read
        }
        return plaintextBytes
    }

    /**
     * Streams and authenticates [ciphertextInput] using the per-blob [keyBase64] and AAD bound to
     * ([expectedSha256Hex], [originBackupId]), writing decrypted bytes to [plaintextOutput] and
     * verifying the resulting plaintext SHA-256 equals [expectedSha256Hex].
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun decryptBlob(
        ciphertextInput: InputStream,
        plaintextOutput: OutputStream,
        keyBase64: String,
        expectedSha256Hex: String,
        originBackupId: UUID,
    ): Long =
        decryptAndVerifyBlob(
            ciphertextInput = ciphertextInput,
            plaintextOutput = plaintextOutput,
            keyBase64 = keyBase64,
            expectedSha256Hex = expectedSha256Hex,
            originBackupId = originBackupId,
        )

    /**
     * Streams and authenticates [ciphertextInput] using the per-blob [keyBase64] and AAD bound to
     * ([expectedSha256Hex], [originBackupId]), verifying the resulting plaintext SHA-256 equals
     * [expectedSha256Hex] while discarding decrypted bytes in memory so zero plaintext touches disk.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun verifyBlob(
        ciphertextInput: InputStream,
        keyBase64: String,
        expectedSha256Hex: String,
        originBackupId: UUID,
    ): Long =
        decryptAndVerifyBlob(
            ciphertextInput = ciphertextInput,
            plaintextOutput = null,
            keyBase64 = keyBase64,
            expectedSha256Hex = expectedSha256Hex,
            originBackupId = originBackupId,
        )

    @Throws(IOException::class, GeneralSecurityException::class)
    private fun decryptAndVerifyBlob(
        ciphertextInput: InputStream,
        plaintextOutput: OutputStream?,
        keyBase64: String,
        expectedSha256Hex: String,
        originBackupId: UUID,
    ): Long {
        TinkInitializer.ensureRegistered()
        val canonicalHash = validateSha256Hex(expectedSha256Hex)
        val keysetHandle = parseAndValidateKeyset(keyBase64)

        val streamingAead =
            keysetHandle.getPrimitive(
                RegistryConfiguration.get(),
                StreamingAead::class.java,
            )
        val aad = buildAssociatedData(canonicalHash, originBackupId)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)

        val plaintextBytes =
            try {
                streamingAead
                    .newDecryptingStream(ciphertextInput, aad)
                    .use { decryptingStream ->
                        streamDecryptAndDigest(decryptingStream, plaintextOutput, buffer, digest)
                    }.also {
                        plaintextOutput?.flush()
                    }
            } finally {
                SecretMemory.zeroize(buffer)
            }

        val actualHash = digest.digest().toHexString()
        if (!SecretMemory.constantTimeEquals(
                canonicalHash.toByteArray(Charsets.US_ASCII),
                actualHash.toByteArray(Charsets.US_ASCII),
            )
        ) {
            throw GeneralSecurityException(
                "Sidecar blob SHA-256 mismatch after decryption: expected $canonicalHash, got $actualHash",
            )
        }

        return plaintextBytes
    }

    @Throws(GeneralSecurityException::class)
    private fun parseAndValidateKeyset(keyBase64: String): KeysetHandle {
        val rawKeyset =
            try {
                Base64.getDecoder().decode(keyBase64)
            } catch (e: IllegalArgumentException) {
                throw GeneralSecurityException("Malformed base64 sidecar blob key", e)
            }

        val keysetHandle =
            try {
                TinkProtoKeysetFormat.parseKeyset(rawKeyset, InsecureSecretKeyAccess.get())
            } finally {
                SecretMemory.zeroize(rawKeyset)
            }

        val primaryKey = keysetHandle.primary.key
        if (primaryKey !is AesGcmHkdfStreamingKey ||
            primaryKey.parameters != PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB
        ) {
            throw GeneralSecurityException(
                "Sidecar blob key does not match required AES256_GCM_HKDF_1MB parameters",
            )
        }
        return keysetHandle
    }

    private fun streamDecryptAndDigest(
        decryptingStream: InputStream,
        plaintextOutput: OutputStream?,
        buffer: ByteArray,
        digest: MessageDigest,
    ): Long {
        var plaintextBytes = 0L
        while (true) {
            val read = decryptingStream.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            digest.update(buffer, 0, read)
            plaintextOutput?.write(buffer, 0, read)
            plaintextBytes += read
        }
        return plaintextBytes
    }

    fun validateSha256Hex(sha256Hex: String): String {
        val normalized = sha256Hex.trim().lowercase(Locale.ROOT)
        if (!isLowercaseHex(normalized, LEGACY_SHA256_HEX_LENGTH)) {
            throw GeneralSecurityException("Invalid SHA-256 hex digest for sidecar blob")
        }
        return normalized
    }

    private fun isValidBlobStorageId(normalized: String): Boolean {
        if (isLowercaseHex(normalized, LEGACY_SHA256_HEX_LENGTH)) {
            return true
        }
        if (normalized.length != LEGACY_SHA256_HEX_LENGTH + 1 + KEY_TAG_HEX_LENGTH &&
            normalized.length != LEGACY_SHA256_HEX_LENGTH + 1 + SHORT_KEY_TAG_HEX_LENGTH
        ) {
            return false
        }
        if (normalized[LEGACY_SHA256_HEX_LENGTH] != '-') {
            return false
        }
        val shaPart = normalized.substring(0, LEGACY_SHA256_HEX_LENGTH)
        val tagPart = normalized.substring(LEGACY_SHA256_HEX_LENGTH + 1)
        return isLowercaseHex(shaPart, LEGACY_SHA256_HEX_LENGTH) &&
            isLowercaseHex(tagPart, tagPart.length)
    }

    private fun isLowercaseHex(
        value: String,
        expectedLength: Int,
    ): Boolean = value.length == expectedLength && value.all { it in '0'..'9' || it in 'a'..'f' }
}
