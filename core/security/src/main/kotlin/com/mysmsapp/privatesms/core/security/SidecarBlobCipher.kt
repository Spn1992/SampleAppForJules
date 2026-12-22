package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKey
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.mysmsapp.privatesms.core.common.CountingOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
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
)

/**
 * End-to-end streaming cipher for content-addressed MMS sidecar blobs (`blobs/<sha256>.psmsblob`).
 *
 * - Encrypts every blob exclusively with Google Tink [PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB]
 *   using a fresh random per-blob 256-bit keyset stored only inside the encrypted `PSMSBK01` manifest.
 * - Binds both the canonical lowercase `sha256` digest and `backupId` as AEAD Associated Data so
 *   blobs cannot be swapped or substituted across digests or backup identities.
 * - Streams in fixed 64 KiB chunks so multi-hundred-MB MMS attachments stay strictly under `-Xmx256m`.
 */
object SidecarBlobCipher {
    const val BLOB_EXTENSION = ".psmsblob"
    const val BLOBS_SUBFOLDER_NAME = "blobs"
    private const val STREAM_BUFFER_SIZE_BYTES = 64 * 1024
    private const val AAD_PREFIX = "PSMSBLOB01"
    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    init {
        TinkInitializer.ensureRegistered()
    }

    fun blobFileName(sha256Hex: String): String = "${validateSha256Hex(sha256Hex)}$BLOB_EXTENSION"

    fun buildAssociatedData(
        sha256Hex: String,
        backupId: UUID,
    ): ByteArray {
        val canonicalHash = validateSha256Hex(sha256Hex)
        return "$AAD_PREFIX:$canonicalHash:$backupId".toByteArray(StandardCharsets.UTF_8)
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
    ): EncryptedBlobResult {
        TinkInitializer.ensureRegistered()
        val canonicalHash = validateSha256Hex(expectedSha256Hex)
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
        val keyBase64 =
            try {
                Base64.getEncoder().encodeToString(serializedKeyset)
            } finally {
                SecretMemory.zeroize(serializedKeyset)
            }

        val streamingAead =
            keysetHandle.getPrimitive(
                RegistryConfiguration.get(),
                StreamingAead::class.java,
            )
        val aad = buildAssociatedData(canonicalHash, backupId)
        val digest = MessageDigest.getInstance("SHA-256")
        val countingOut = CountingOutputStream(ciphertextOutput, closeDelegate = false)
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        var plaintextBytes = 0L

        try {
            streamingAead.newEncryptingStream(countingOut, aad).use { encryptingStream ->
                while (true) {
                    val read = plaintextInput.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    digest.update(buffer, 0, read)
                    encryptingStream.write(buffer, 0, read)
                    plaintextBytes += read
                }
            }
            ciphertextOutput.flush()
        } finally {
            SecretMemory.zeroize(buffer)
        }

        val actualHash = digest.digest().toHexLower()
        if (!SecretMemory.constantTimeEquals(
                canonicalHash.toByteArray(StandardCharsets.US_ASCII),
                actualHash.toByteArray(StandardCharsets.US_ASCII),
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

        val actualHash = digest.digest().toHexLower()
        if (!SecretMemory.constantTimeEquals(
                canonicalHash.toByteArray(StandardCharsets.US_ASCII),
                actualHash.toByteArray(StandardCharsets.US_ASCII),
            )
        ) {
            throw GeneralSecurityException(
                "Sidecar blob SHA-256 mismatch after decryption: expected $canonicalHash, got $actualHash",
            )
        }

        return plaintextBytes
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
        if (normalized.length != 64 || !normalized.all { it in '0'..'9' || it in 'a'..'f' }) {
            throw GeneralSecurityException("Invalid SHA-256 hex digest for sidecar blob")
        }
        return normalized
    }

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
