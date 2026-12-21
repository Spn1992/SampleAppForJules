package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

class AttachmentCryptoException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Hook allowing deterministic fault injection during disk write/flush verification in tests.
 */
fun interface AttachmentDiskFlushHook {
    @Throws(IOException::class)
    fun syncAndFlush(
        outputStream: FileOutputStream,
        fd: FileDescriptor,
        bytesWrittenPlaintext: Long,
    )

    companion object {
        val DEFAULT =
            AttachmentDiskFlushHook { outputStream, fd, _ ->
                outputStream.flush()
                fd.sync()
            }
    }
}

/**
 * Encrypts and decrypts MMS `_data` binary attachments in app-private storage using Google Tink
 * `StreamingAead` (`AES256_GCM_HKDF_1MB`).
 *
 * Security & durability guarantees:
 * 1. Keyset is wrapped via [MasterKeyWrapper] (`userAuthenticationRequired = false`) so biometric
 *    changes never invalidate vaulted/trashed media.
 * 2. Ciphertext is written to a staging file, explicitly flushed via `FileDescriptor.sync()`,
 *    atomically promoted, and immediately decrypted in a verification pass to confirm SHA-256
 *    and byte length match the source plaintext BEFORE `TelephonyProvider` rows can be deleted.
 * 3. Any I/O or verification failure unlinks partial ciphertext files and throws [AttachmentCryptoException].
 */
class TinkStreamingAttachmentCrypto(
    private val appFilesDir: File,
    private val keyWrapper: MasterKeyWrapper,
    private val diskFlushHook: AttachmentDiskFlushHook = AttachmentDiskFlushHook.DEFAULT,
) {
    private val keysetFile = File(appFilesDir, KEYSET_FILE_NAME)
    private val keysetAssociatedData = "privatesms:tink:streaming-aead:v1".encodeToByteArray()

    @Volatile
    private var cachedStreamingAead: StreamingAead? = null

    init {
        StreamingAeadConfig.register()
    }

    @Synchronized
    private fun getOrCreateStreamingAead(): StreamingAead {
        cachedStreamingAead?.let { return it }
        if (!appFilesDir.exists() && !appFilesDir.mkdirs()) {
            throw AttachmentCryptoException("Unable to initialize app-private crypto directory.")
        }
        val handle: KeysetHandle =
            if (keysetFile.exists()) {
                val unwrappedBytes =
                    try {
                        keyWrapper.unwrap(keysetFile.readBytes(), keysetAssociatedData)
                    } catch (e: Exception) {
                        throw AttachmentCryptoException("Failed to unwrap Tink StreamingAead keyset.", e)
                    }
                TinkProtoKeysetFormat.parseKeyset(unwrappedBytes, InsecureSecretKeyAccess.get())
            } else {
                val generated = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB)
                val serialized = TinkProtoKeysetFormat.serializeKeyset(generated, InsecureSecretKeyAccess.get())
                val wrapped = keyWrapper.wrap(serialized, keysetAssociatedData)
                val tmpKeyset = File(appFilesDir, "$KEYSET_FILE_NAME.tmp")
                FileOutputStream(tmpKeyset).use { fos ->
                    fos.write(wrapped)
                    fos.flush()
                    fos.fd.sync()
                }
                if (!tmpKeyset.renameTo(keysetFile)) {
                    tmpKeyset.copyTo(keysetFile, overwrite = true)
                    tmpKeyset.delete()
                }
                generated
            }
        return handle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java).also {
            cachedStreamingAead = it
        }
    }

    /**
     * Streams [plaintextSource] through Tink `StreamingAead` into app-private storage,
     * syncs the file descriptor to disk, and re-reads/decrypts the written file to verify
     * SHA-256 integrity prior to allowing any `TelephonyProvider` deletion.
     */
    @Throws(AttachmentCryptoException::class)
    fun encryptAndVerifyAttachment(
        plaintextSource: InputStream,
        associatedData: String,
        attachmentFileStem: String = UUID.randomUUID().toString(),
        subdirectory: String = VAULT_ATTACHMENTS_DIR_NAME,
    ): EncryptedAttachmentMetadata {
        val safeSubdirectory = validateSubdirectoryName(subdirectory)
        val targetDir = File(appFilesDir, safeSubdirectory)
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw AttachmentCryptoException("Unable to create attachments directory.")
        }
        val relativePath = "$safeSubdirectory/$attachmentFileStem.tink"
        val finalFile = File(appFilesDir, relativePath)
        val stagingFile = File(appFilesDir, "$relativePath.tmp")
        val aadBytes = associatedData.encodeToByteArray()
        val streamingAead = getOrCreateStreamingAead()

        try {
            val (totalPlaintextBytes, expectedPlaintextSha256) =
                writeEncryptedStagingFile(
                    streamingAead = streamingAead,
                    plaintextSource = plaintextSource,
                    aadBytes = aadBytes,
                    stagingFile = stagingFile,
                    diskFlushHook = diskFlushHook,
                )

            moveStagingToFinal(stagingFile, finalFile)

            val ciphertextSha256 = sha256OfFile(finalFile)
            verifyDecryptedPlaintext(
                streamingAead = streamingAead,
                finalFile = finalFile,
                aadBytes = aadBytes,
                expectedBytes = totalPlaintextBytes,
                expectedSha256 = expectedPlaintextSha256,
                attachmentFileStem = attachmentFileStem,
            )

            return EncryptedAttachmentMetadata(
                relativeFilePath = relativePath,
                plaintextSha256 = expectedPlaintextSha256,
                ciphertextSha256 = ciphertextSha256,
                plaintextByteSize = totalPlaintextBytes,
                associatedData = associatedData,
            )
        } catch (e: AttachmentCryptoException) {
            stagingFile.delete()
            finalFile.delete()
            throw e
        } catch (t: Throwable) {
            stagingFile.delete()
            finalFile.delete()
            throw AttachmentCryptoException("Attachment encryption or flush failed; aborting transition.", t)
        }
    }

    /**
     * Decrypts a previously encrypted attachment into [destination], verifying both ciphertext
     * existence and decrypted plaintext SHA-256 + byte length.
     */
    @Throws(AttachmentCryptoException::class)
    fun decryptAndVerifyAttachment(
        metadata: EncryptedAttachmentMetadata,
        destination: OutputStream,
    ): Long {
        val ciphertextFile = resolveAttachmentFile(metadata.relativeFilePath)
        if (!ciphertextFile.exists()) {
            throw AttachmentCryptoException("Encrypted attachment file missing: ${metadata.relativeFilePath}")
        }
        val actualCiphertextSha256 =
            try {
                sha256OfFile(ciphertextFile)
            } catch (e: IOException) {
                throw AttachmentCryptoException("Unable to read encrypted attachment for checksum check.", e)
            }
        if (actualCiphertextSha256 != metadata.ciphertextSha256) {
            throw AttachmentCryptoException("Ciphertext SHA-256 mismatch; file may be corrupted or tampered.")
        }

        val streamingAead = getOrCreateStreamingAead()
        val aadBytes = metadata.associatedData.encodeToByteArray()
        val digest = MessageDigest.getInstance("SHA-256")
        var totalWritten = 0L

        try {
            FileInputStream(ciphertextFile).use { fis ->
                streamingAead.newDecryptingStream(fis, aadBytes).use { decryptingIn ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE_BYTES)
                    while (true) {
                        val read = decryptingIn.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            digest.update(buffer, 0, read)
                            destination.write(buffer, 0, read)
                            totalWritten += read
                        }
                    }
                }
            }
            destination.flush()
        } catch (e: Exception) {
            throw AttachmentCryptoException("StreamingAead decryption failed for ${metadata.relativeFilePath}.", e)
        }

        val actualPlaintextSha256 = digest.digest().toHexLower()
        if (totalWritten != metadata.plaintextByteSize || actualPlaintextSha256 != metadata.plaintextSha256) {
            throw AttachmentCryptoException(
                "Decrypted attachment checksum mismatch for ${metadata.relativeFilePath}.",
            )
        }
        return totalWritten
    }

    /**
     * Opens a streaming decrypting [InputStream] over a stored `.tink` attachment without
     * materializing decrypted plaintext in memory or writing temporary plaintext files to disk.
     */
    @Throws(AttachmentCryptoException::class)
    fun openDecryptingInputStream(metadata: EncryptedAttachmentMetadata): InputStream {
        val ciphertextFile = resolveAttachmentFile(metadata.relativeFilePath)
        if (!ciphertextFile.exists()) {
            throw AttachmentCryptoException("Encrypted attachment file missing: ${metadata.relativeFilePath}")
        }
        val streamingAead = getOrCreateStreamingAead()
        val aadBytes = metadata.associatedData.encodeToByteArray()
        val fis =
            try {
                FileInputStream(ciphertextFile)
            } catch (e: IOException) {
                throw AttachmentCryptoException("Unable to open encrypted attachment: ${metadata.relativeFilePath}", e)
            }
        return try {
            streamingAead.newDecryptingStream(fis, aadBytes)
        } catch (e: Exception) {
            runCatching { fis.close() }
            throw AttachmentCryptoException("Failed to open StreamingAead decrypting stream for ${metadata.relativeFilePath}.", e)
        }
    }

    fun deleteCiphertextAttachment(relativeFilePath: String): Boolean {
        val target = resolveAttachmentFile(relativeFilePath)
        return !target.exists() || target.delete()
    }

    fun ciphertextAttachmentExists(relativeFilePath: String): Boolean = resolveAttachmentFile(relativeFilePath).exists()

    fun listStoredCiphertextFiles(subdirectory: String = VAULT_ATTACHMENTS_DIR_NAME): List<File> {
        val safeSubdirectory = validateSubdirectoryName(subdirectory)
        val dir = File(appFilesDir, safeSubdirectory)
        if (!dir.exists()) return emptyList()
        return dir
            .listFiles { f -> f.isFile && f.name.endsWith(".tink") }
            ?.toList()
            .orEmpty()
    }

    fun clearSubdirectory(subdirectory: String): Boolean {
        val safeSubdirectory = validateSubdirectoryName(subdirectory)
        val dir = File(appFilesDir, safeSubdirectory)
        if (!dir.exists()) return true
        var allDeleted = true
        dir.listFiles()?.forEach { child ->
            if (!child.deleteRecursively()) {
                allDeleted = false
            }
        }
        return allDeleted
    }

    private fun resolveAttachmentFile(relativeFilePath: String): File {
        val resolved = File(appFilesDir, relativeFilePath).canonicalFile
        val rootCanonical = appFilesDir.canonicalFile
        if (!resolved.path.startsWith(rootCanonical.path + File.separator)) {
            throw AttachmentCryptoException("Rejected path traversal in attachment path.")
        }
        return resolved
    }

    private fun sha256OfFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE_BYTES)
            while (true) {
                val read = fis.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHexLower()
    }

    companion object {
        const val VAULT_ATTACHMENTS_DIR_NAME = "vault_attachments"
        const val SCHEDULED_MMS_ATTACHMENTS_DIR_NAME = "scheduled_mms_attachments"
        private const val KEYSET_FILE_NAME = "tink_streaming_keyset_v1.bin"
        private const val DEFAULT_BUFFER_SIZE_BYTES = 16 * 1024
    }
}

private val INVALID_SUBDIR_TOKENS = listOf("/", "\\", "..")

private fun validateSubdirectoryName(subdirectory: String): String {
    val trimmed = subdirectory.trim()
    if (trimmed.isEmpty() || INVALID_SUBDIR_TOKENS.any { trimmed.contains(it) }) {
        throw AttachmentCryptoException("Rejected invalid attachment subdirectory.")
    }
    return trimmed
}

private fun writeEncryptedStagingFile(
    streamingAead: StreamingAead,
    plaintextSource: InputStream,
    aadBytes: ByteArray,
    stagingFile: File,
    diskFlushHook: AttachmentDiskFlushHook,
): Pair<Long, String> {
    val plaintextDigest = MessageDigest.getInstance("SHA-256")
    var totalPlaintextBytes = 0L
    FileOutputStream(stagingFile).use { rawFos ->
        val nonClosingOut = nonClosingOutputStream(rawFos)
        streamingAead.newEncryptingStream(nonClosingOut, aadBytes).use { encryptingOut ->
            totalPlaintextBytes = copyAndDigestStream(plaintextSource, encryptingOut, plaintextDigest)
            encryptingOut.flush()
        }
        // Force underlying file descriptor sync to physical storage after Tink finalizes GCM tag
        diskFlushHook.syncAndFlush(rawFos, rawFos.fd, totalPlaintextBytes)
    }
    return totalPlaintextBytes to plaintextDigest.digest().toHexLower()
}

private fun nonClosingOutputStream(target: OutputStream): OutputStream =
    object : OutputStream() {
        override fun write(b: Int) = target.write(b)

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) = target.write(b, off, len)

        override fun flush() = target.flush()

        override fun close() = target.flush()
    }

private fun copyAndDigestStream(
    source: InputStream,
    destination: OutputStream?,
    digest: MessageDigest,
): Long {
    var totalBytes = 0L
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val read = source.read(buffer)
        if (read < 0) break
        if (read > 0) {
            digest.update(buffer, 0, read)
            destination?.write(buffer, 0, read)
            totalBytes += read
        }
    }
    return totalBytes
}

private fun moveStagingToFinal(
    stagingFile: File,
    finalFile: File,
) {
    if (!stagingFile.renameTo(finalFile)) {
        stagingFile.copyTo(finalFile, overwrite = true)
        stagingFile.delete()
    }
}

@Suppress("LongParameterList")
private fun verifyDecryptedPlaintext(
    streamingAead: StreamingAead,
    finalFile: File,
    aadBytes: ByteArray,
    expectedBytes: Long,
    expectedSha256: String,
    attachmentFileStem: String,
) {
    val verifyDigest = MessageDigest.getInstance("SHA-256")
    val verifiedBytes =
        FileInputStream(finalFile).use { fis ->
            streamingAead.newDecryptingStream(fis, aadBytes).use { decryptingIn ->
                copyAndDigestStream(decryptingIn, destination = null, digest = verifyDigest)
            }
        }
    val actualPlaintextSha256 = verifyDigest.digest().toHexLower()
    if (verifiedBytes != expectedBytes || actualPlaintextSha256 != expectedSha256) {
        throw AttachmentCryptoException(
            "Post-encryption checksum verification failed for attachment $attachmentFileStem.",
        )
    }
}

fun ByteArray.toHexLower(): String =
    joinToString(separator = "") { b ->
        "%02x".format(b.toInt() and 0xFF)
    }
