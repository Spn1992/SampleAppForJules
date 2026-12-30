package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * Bounded-memory, single-pass staged representation of an MMS attachment plaintext stream
 * produced by [SidecarBlobCipher.stageAndHashBlob].
 *
 * - Payloads up to [SidecarBlobCipher.DEFAULT_STAGE_IN_MEMORY_LIMIT_BYTES] (`512 KiB`) stay in a
 *   zeroizable in-memory buffer with zero disk I/O.
 * - Larger payloads automatically spill to an ephemerally Tink `AES256_GCM_HKDF_1MB`-encrypted
 *   temporary file so bounded heap is preserved under `-Xmx256m` and zero cleartext touches disk.
 * - Callers MUST invoke [close] (e.g., via `use { ... }`) to zeroize any in-memory buffer and
 *   delete any spilled temporary file.
 */
class StagedSidecarBlobPayload internal constructor(
    val sha256Hex: String,
    val plaintextSizeBytes: Long,
    private val storage: StagedStorage,
) : Closeable {
    internal sealed interface StagedStorage {
        class InMemory(
            val bytes: ByteArray,
            val length: Int,
        ) : StagedStorage

        class SpilledTempFile(
            val file: File,
            val keysetHandle: KeysetHandle,
            val aad: ByteArray,
        ) : StagedStorage
    }

    private var closed = false

    val isSpilledToTempFile: Boolean
        get() = storage is StagedStorage.SpilledTempFile

    /**
     * Encrypts this staged payload into [ciphertextOutput] using [keyBase64] and AAD bound to
     * ([sha256Hex], [backupId]) without re-reading the original source stream or computing a
     * second SHA-256 digest.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun encryptTo(
        ciphertextOutput: OutputStream,
        backupId: UUID,
        keyBase64: String,
    ): EncryptedBlobResult {
        check(!closed) { "StagedSidecarBlobPayload has already been closed" }
        return openPlaintextInputStream().use { stagedInput ->
            SidecarBlobCipher.encryptPreHashedBlob(
                plaintextInput = stagedInput,
                ciphertextOutput = ciphertextOutput,
                precomputedSha256Hex = sha256Hex,
                backupId = backupId,
                keyBase64 = keyBase64,
                expectedPlaintextSizeBytes = plaintextSizeBytes,
            )
        }
    }

    internal fun openPlaintextInputStream(): InputStream {
        check(!closed) { "StagedSidecarBlobPayload has already been closed" }
        return when (val current = storage) {
            is StagedStorage.InMemory -> ByteArrayInputStream(current.bytes, 0, current.length)
            is StagedStorage.SpilledTempFile -> {
                val streamingAead =
                    current.keysetHandle.getPrimitive(
                        RegistryConfiguration.get(),
                        StreamingAead::class.java,
                    )
                val rawIn = current.file.inputStream()
                try {
                    streamingAead.newDecryptingStream(rawIn, current.aad)
                } catch (e: IOException) {
                    runCatching { rawIn.close() }
                    throw e
                } catch (e: GeneralSecurityException) {
                    runCatching { rawIn.close() }
                    throw e
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        when (val current = storage) {
            is StagedStorage.InMemory -> SecretMemory.zeroize(current.bytes)
            is StagedStorage.SpilledTempFile -> {
                SecretMemory.zeroize(current.aad)
                runCatching { current.file.delete() }
            }
        }
    }
}

internal object SidecarBlobStager {
    private const val STREAM_BUFFER_SIZE_BYTES = 64 * 1024
    private const val INITIAL_IN_MEMORY_CAPACITY_BYTES = 8 * 1024
    private const val EPHEMERAL_AAD_BYTES = 16
    private const val TEMP_FILE_PREFIX = "psms-blob-stage-"
    private const val TEMP_FILE_SUFFIX = ".tink.tmp"
    private val secureRandom = SecureRandom()

    private class ZeroizableByteArrayOutputStream(
        initialCapacity: Int,
    ) : ByteArrayOutputStream(initialCapacity) {
        fun internalBuffer(): ByteArray = buf

        fun byteCount(): Int = count

        fun zeroizeAndReset() {
            SecretMemory.zeroize(buf)
            count = 0
        }
    }

    private class SpillSink(
        val file: File,
        val keysetHandle: KeysetHandle,
        val aad: ByteArray,
        val encryptingStream: OutputStream,
    )

    @Throws(IOException::class, GeneralSecurityException::class)
    fun stageAndHash(
        plaintextInput: InputStream,
        inMemoryLimitBytes: Int,
        stagingDirectory: File?,
    ): StagedSidecarBlobPayload {
        require(inMemoryLimitBytes >= 0) { "inMemoryLimitBytes must be >= 0" }
        TinkInitializer.ensureRegistered()

        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        var memoryOut: ZeroizableByteArrayOutputStream? =
            ZeroizableByteArrayOutputStream(minOf(inMemoryLimitBytes, INITIAL_IN_MEMORY_CAPACITY_BYTES))
        var spillSink: SpillSink? = null
        var totalBytes = 0L
        var succeeded = false

        try {
            while (true) {
                val read = plaintextInput.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
                if (spillSink == null && totalBytes + read > inMemoryLimitBytes.toLong()) {
                    spillSink = openEncryptedSpillSink(memoryOut, stagingDirectory)
                    memoryOut?.zeroizeAndReset()
                    memoryOut = null
                }
                val activeSpill = spillSink
                if (activeSpill != null) {
                    activeSpill.encryptingStream.write(buffer, 0, read)
                } else {
                    memoryOut?.write(buffer, 0, read)
                }
                totalBytes += read
            }

            val storage = finalizeStorage(spillSink, memoryOut)
            val payload =
                StagedSidecarBlobPayload(
                    sha256Hex = digest.digest().toHexString(),
                    plaintextSizeBytes = totalBytes,
                    storage = storage,
                )
            succeeded = true
            return payload
        } finally {
            SecretMemory.zeroize(buffer)
            if (!succeeded) {
                memoryOut?.zeroizeAndReset()
                cleanupSpillSink(spillSink)
            }
        }
    }

    private fun finalizeStorage(
        spillSink: SpillSink?,
        memoryOut: ZeroizableByteArrayOutputStream?,
    ): StagedSidecarBlobPayload.StagedStorage =
        if (spillSink != null) {
            spillSink.encryptingStream.close()
            StagedSidecarBlobPayload.StagedStorage.SpilledTempFile(
                file = spillSink.file,
                keysetHandle = spillSink.keysetHandle,
                aad = spillSink.aad,
            )
        } else {
            StagedSidecarBlobPayload.StagedStorage.InMemory(
                bytes = memoryOut?.internalBuffer() ?: ByteArray(0),
                length = memoryOut?.byteCount() ?: 0,
            )
        }

    private fun cleanupSpillSink(spillSink: SpillSink?) {
        spillSink?.let { sink ->
            runCatching { sink.encryptingStream.close() }
            SecretMemory.zeroize(sink.aad)
            runCatching { sink.file.delete() }
        }
    }

    private fun openEncryptedSpillSink(
        memoryOut: ZeroizableByteArrayOutputStream?,
        stagingDirectory: File?,
    ): SpillSink {
        val dir =
            stagingDirectory?.apply {
                if (!exists()) mkdirs()
            }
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
        val aad = ByteArray(EPHEMERAL_AAD_BYTES).also { secureRandom.nextBytes(it) }
        val streamingAead = keysetHandle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
        val tempFile = File.createTempFile(TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX, dir)
        val rawOut =
            try {
                tempFile.outputStream()
            } catch (e: IOException) {
                SecretMemory.zeroize(aad)
                runCatching { tempFile.delete() }
                throw e
            }
        val encryptingStream =
            try {
                streamingAead.newEncryptingStream(rawOut, aad)
            } catch (e: IOException) {
                runCatching { rawOut.close() }
                SecretMemory.zeroize(aad)
                runCatching { tempFile.delete() }
                throw e
            } catch (e: GeneralSecurityException) {
                runCatching { rawOut.close() }
                SecretMemory.zeroize(aad)
                runCatching { tempFile.delete() }
                throw e
            }
        try {
            val bufferedLength = memoryOut?.byteCount() ?: 0
            if (bufferedLength > 0 && memoryOut != null) {
                encryptingStream.write(memoryOut.internalBuffer(), 0, bufferedLength)
            }
        } catch (e: IOException) {
            runCatching { encryptingStream.close() }
            SecretMemory.zeroize(aad)
            runCatching { tempFile.delete() }
            throw e
        }
        return SpillSink(
            file = tempFile,
            keysetHandle = keysetHandle,
            aad = aad,
            encryptingStream = encryptingStream,
        )
    }
}
