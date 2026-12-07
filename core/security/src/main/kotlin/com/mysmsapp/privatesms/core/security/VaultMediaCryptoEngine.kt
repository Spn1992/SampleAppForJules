package com.mysmsapp.privatesms.core.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKey
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Policy invariants for wrapping the Private Vault Tink `StreamingAead` keyset.
 *
 * Per `SPEC.md` Section 5.1.2 & Task Guardrail 3:
 * NEVER bind Tink vault media keys to biometric enrollment or user authentication gates
 * (`setUserAuthenticationRequired(false)` is mandatory), so fingerprint/biometric updates never
 * trigger `KeyPermanentlyInvalidatedException` or destroy vaulted MMS attachments.
 */
data class VaultMediaKeyPolicy(
    val keystoreAlias: String = DEFAULT_VAULT_KEYSTORE_ALIAS,
    val keySizeBits: Int = 256,
    val gcmTagLengthBits: Int = 128,
    val userAuthenticationRequired: Boolean = false,
    val preferStrongBoxWhenAvailable: Boolean = true,
) {
    init {
        require(!userAuthenticationRequired) {
            "Tink vault media key MUST NOT be bound to biometric enrollment or user authentication (SPEC 5.1.2)."
        }
        require(keySizeBits == 256) {
            "Tink vault media key wrapping requires 256-bit AES-GCM."
        }
        require(gcmTagLengthBits == 128) {
            "AES-GCM authentication tag must be 128 bits."
        }
    }

    companion object {
        const val DEFAULT_VAULT_KEYSTORE_ALIAS = "privatesms_vault_tink_wrapping_key_v1"

        fun generateFreshStreamingKeysetHandle(): KeysetHandle {
            TinkInitializer.ensureRegistered()
            return KeysetHandle.newBuilder()
                .addEntry(
                    KeysetHandle.generateEntryFromParameters(
                        PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB,
                    )
                        .withRandomId()
                        .makePrimary(),
                )
                .build()
        }

        @Suppress("DEPRECATION")
        fun serializeAndWrapKeyset(
            wrappingKey: SecretKey,
            keysetHandle: KeysetHandle,
        ): ByteArray {
            TinkInitializer.ensureRegistered()
            // Hardware-backed Android Keystore SecretKeys do not expose raw key bytes to Tink AesGcmKey,
            // so we serialize the streaming keyset in memory, wrap immediately with Keystore AES-256-GCM, and zeroize.
            val serialized = TinkProtoKeysetFormat.serializeKeyset(
                keysetHandle,
                InsecureSecretKeyAccess.get(),
            )
            return try {
                DatabaseMasterKeyPolicy.wrapWithSecretKey(wrappingKey, serialized)
            } finally {
                SecretMemory.zeroize(serialized)
            }
        }

        @Suppress("DEPRECATION")
        fun unwrapAndParseKeyset(
            wrappingKey: SecretKey,
            wrappedEnvelope: ByteArray,
        ): KeysetHandle {
            TinkInitializer.ensureRegistered()
            val rawSerialized = DatabaseMasterKeyPolicy.unwrapWithSecretKey(wrappingKey, wrappedEnvelope)
            return try {
                val handle = TinkProtoKeysetFormat.parseKeyset(
                    rawSerialized,
                    InsecureSecretKeyAccess.get(),
                )
                val primaryKey = handle.primary.key
                if (primaryKey !is AesGcmHkdfStreamingKey ||
                    primaryKey.parameters != PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB
                ) {
                    throw GeneralSecurityException(
                        "Vault media keyset does not match required AES256_GCM_HKDF_1MB parameters",
                    )
                }
                handle
            } finally {
                SecretMemory.zeroize(rawSerialized)
            }
        }
    }
}

interface VaultMediaKeyProvider {
    val policy: VaultMediaKeyPolicy
    fun getOrCreateStreamingAead(): StreamingAead
    fun vaultMediaRootDirectory(): File
}

@Singleton
class KeystoreVaultMediaKeyManager @Inject constructor(
    @ApplicationContext private val context: Context,
) : VaultMediaKeyProvider {

    override val policy: VaultMediaKeyPolicy = VaultMediaKeyPolicy()

    private val lock = Any()

    @Volatile
    private var cachedAead: StreamingAead? = null

    override fun vaultMediaRootDirectory(): File =
        File(context.noBackupFilesDir, VAULT_MEDIA_DIR_NAME).apply { mkdirs() }

    override fun getOrCreateStreamingAead(): StreamingAead {
        cachedAead?.let { return it }
        return synchronized(lock) {
            cachedAead?.let { return@synchronized it }
            TinkInitializer.ensureRegistered()
            val wrappingKey = getOrCreateKeystoreWrappingKey()
            val envelopeFile = File(context.noBackupFilesDir, KEYSET_ENVELOPE_FILE_NAME)
            val handle = if (envelopeFile.exists()) {
                VaultMediaKeyPolicy.unwrapAndParseKeyset(wrappingKey, envelopeFile.readBytes())
            } else {
                val freshHandle = VaultMediaKeyPolicy.generateFreshStreamingKeysetHandle()
                val wrapped = VaultMediaKeyPolicy.serializeAndWrapKeyset(wrappingKey, freshHandle)
                val tmpFile = File(context.noBackupFilesDir, "$KEYSET_ENVELOPE_FILE_NAME.tmp")
                FileOutputStream(tmpFile).use { fos ->
                    fos.write(wrapped)
                    fos.flush()
                    fos.fd.sync()
                }
                if (!tmpFile.renameTo(envelopeFile)) {
                    FileOutputStream(envelopeFile).use { fos ->
                        fos.write(wrapped)
                        fos.flush()
                        fos.fd.sync()
                    }
                    tmpFile.delete()
                }
                freshHandle
            }
            val primitive = handle.getPrimitive(
                RegistryConfiguration.get(),
                StreamingAead::class.java,
            )
            cachedAead = primitive
            primitive
        }
    }

    private fun getOrCreateKeystoreWrappingKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(policy.keystoreAlias, null) as? SecretKey
        if (existing != null) {
            return existing
        }

        val canTryStrongBox = policy.preferStrongBoxWhenAvailable &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

        if (canTryStrongBox) {
            runCatching { return generateWrappingKey(strongBoxBacked = true) }
        }
        return generateWrappingKey(strongBoxBacked = false)
    }

    private fun generateWrappingKey(strongBoxBacked: Boolean): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val specBuilder = KeyGenParameterSpec.Builder(
            policy.keystoreAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(policy.keySizeBits)
            // CRITICAL: Never bind Tink vault media key to biometrics or user authentication (SPEC 5.1.2)
            .setUserAuthenticationRequired(false)

        if (strongBoxBacked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            specBuilder.setIsStrongBoxBacked(true)
        }

        keyGenerator.init(specBuilder.build())
        return keyGenerator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSET_ENVELOPE_FILE_NAME = "vault_tink_streaming_keyset.enc"
        const val VAULT_MEDIA_DIR_NAME = "vault_media"
    }
}

data class EncryptedVaultBlobResult(
    val relativePath: String,
    val plaintextSha256Hex: String,
    val plaintextByteSize: Long,
)

/**
 * Encrypts, `fd.sync()`-flushes, decrypt-verifies, and securely wipes MMS `_data` attachment blobs
 * inside app-private `noBackupFilesDir/vault_media` using Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`).
 *
 * Guardrail 2 guarantee: [encryptAndFlushToDisk] forces `FileDescriptor.sync()` on the ciphertext
 * file BEFORE returning so callers never delete cleartext `TelephonyProvider` rows before Tink has
 * durably flushed encrypted media to disk.
 */
@Singleton
class VaultMediaCryptoEngine @Inject constructor(
    private val keyProvider: VaultMediaKeyProvider,
) {
    val policy: VaultMediaKeyPolicy
        get() = keyProvider.policy

    fun buildPartAssociatedData(
        conversationKey: String,
        partIdentifier: String,
        contentType: String,
    ): ByteArray {
        val normalizedCt = contentType.trim().lowercase()
        return "privatesms-vault-part:v1|$conversationKey|$partIdentifier|$normalizedCt"
            .toByteArray(StandardCharsets.UTF_8)
    }

    @Throws(IOException::class, GeneralSecurityException::class)
    fun encryptAndFlushToDisk(
        plaintextSource: InputStream,
        relativePath: String,
        associatedData: ByteArray,
    ): EncryptedVaultBlobResult {
        val safeRelative = sanitizeRelativePath(relativePath)
        val rootDir = keyProvider.vaultMediaRootDirectory()
        val targetFile = File(rootDir, safeRelative)
        targetFile.parentFile?.mkdirs()
        val stagingFile = File(targetFile.parentFile ?: rootDir, "${targetFile.name}.staging.tmp")

        val streamingAead = keyProvider.getOrCreateStreamingAead()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE_BYTES)
        var plaintextBytes = 0L

        try {
            FileOutputStream(stagingFile).use { rawOut ->
                val nonClosingOut = NonClosingOutputStream(rawOut)
                streamingAead.newEncryptingStream(nonClosingOut, associatedData).use { encOut ->
                    while (true) {
                        val read = plaintextSource.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        digest.update(buffer, 0, read)
                        encOut.write(buffer, 0, read)
                        plaintextBytes += read
                    }
                }
                rawOut.flush()
                // Hard durability barrier: ensure ciphertext and GCM tags reach disk before commit.
                rawOut.fd.sync()
            }

            if (targetFile.exists() && !targetFile.delete()) {
                throw IOException("Unable to replace existing vault media file: $safeRelative")
            }
            if (!stagingFile.renameTo(targetFile)) {
                FileInputStream(stagingFile).use { input ->
                    FileOutputStream(targetFile).use { output ->
                        input.copyTo(output, BUFFER_SIZE_BYTES)
                        output.flush()
                        output.fd.sync()
                    }
                }
                secureDeleteFile(stagingFile)
            }
        } catch (t: Throwable) {
            secureDeleteFile(stagingFile)
            throw t
        } finally {
            SecretMemory.zeroize(buffer)
        }

        val sha256Hex = digest.digest().joinToString("") { "%02x".format(it) }
        return EncryptedVaultBlobResult(
            relativePath = safeRelative,
            plaintextSha256Hex = sha256Hex,
            plaintextByteSize = plaintextBytes,
        )
    }

    @Throws(IOException::class, GeneralSecurityException::class)
    fun decryptAndVerifyToStream(
        relativePath: String,
        associatedData: ByteArray,
        expectedSha256Hex: String,
        destination: OutputStream,
    ): Long {
        val safeRelative = sanitizeRelativePath(relativePath)
        val sourceFile = File(keyProvider.vaultMediaRootDirectory(), safeRelative)
        if (!sourceFile.exists() || !sourceFile.isFile) {
            throw IOException("Encrypted vault media blob not found: $safeRelative")
        }

        val streamingAead = keyProvider.getOrCreateStreamingAead()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE_BYTES)
        var totalBytes = 0L

        // Authenticate full stream into memory/temp verification buffer or stream while verifying digest.
        // For carrier-bounded MMS attachments (<= several MB), authenticating into a temporary file in
        // vaultMediaRootDirectory guarantees corrupted ciphertext never writes partial cleartext to TelephonyProvider.
        val verifiedTmp = File(
            keyProvider.vaultMediaRootDirectory(),
            ".verify-${System.nanoTime()}-${sourceFile.name}.tmp",
        )
        try {
            FileInputStream(sourceFile).use { cipherIn ->
                FileOutputStream(verifiedTmp).use { tmpOut ->
                    try {
                        streamingAead.newDecryptingStream(cipherIn, associatedData).use { decIn ->
                            while (true) {
                                val read = decIn.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                digest.update(buffer, 0, read)
                                tmpOut.write(buffer, 0, read)
                                totalBytes += read
                            }
                        }
                    } catch (e: IOException) {
                        throw GeneralSecurityException(
                            "Vault media AEAD authentication failed for $safeRelative",
                            e,
                        )
                    }
                    tmpOut.flush()
                }
            }

            val actualSha256Hex = digest.digest().joinToString("") { "%02x".format(it) }
            if (!SecretMemory.constantTimeEquals(
                    expectedSha256Hex.trim().lowercase().toByteArray(StandardCharsets.US_ASCII),
                    actualSha256Hex.toByteArray(StandardCharsets.US_ASCII),
                )
            ) {
                throw GeneralSecurityException(
                    "Vault media SHA-256 integrity mismatch for $safeRelative",
                )
            }

            FileInputStream(verifiedTmp).use { verifiedIn ->
                while (true) {
                    val read = verifiedIn.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    destination.write(buffer, 0, read)
                }
                destination.flush()
            }
            return totalBytes
        } finally {
            SecretMemory.zeroize(buffer)
            secureDeleteFile(verifiedTmp)
        }
    }

    @Throws(IOException::class, GeneralSecurityException::class)
    fun decryptAndVerifyBytes(
        relativePath: String,
        associatedData: ByteArray,
        expectedSha256Hex: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        decryptAndVerifyToStream(relativePath, associatedData, expectedSha256Hex, out)
        return out.toByteArray()
    }

    fun blobExists(relativePath: String): Boolean {
        val safeRelative = sanitizeRelativePath(relativePath)
        val file = File(keyProvider.vaultMediaRootDirectory(), safeRelative)
        return file.exists() && file.isFile && file.length() > 0L
    }

    fun secureDeleteBlob(relativePath: String) {
        val safeRelative = runCatching { sanitizeRelativePath(relativePath) }.getOrNull() ?: return
        val file = File(keyProvider.vaultMediaRootDirectory(), safeRelative)
        secureDeleteFile(file)
    }

    private fun sanitizeRelativePath(relativePath: String): String {
        val normalized = relativePath.trim().replace('\\', '/').trimStart('/')
        require(normalized.isNotEmpty() && !normalized.contains("..")) {
            "Invalid vault media relative path"
        }
        return normalized
    }

    private fun secureDeleteFile(file: File) {
        if (!file.exists()) return
        try {
            val len = file.length()
            if (len > 0L) {
                val zeros = ByteArray(minOf(len, ZERO_WIPE_CHUNK_BYTES.toLong()).toInt())
                RandomAccessFile(file, "rws").use { raf ->
                    var remaining = len
                    while (remaining > 0L) {
                        val step = minOf(remaining, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, step)
                        remaining -= step
                    }
                }
            }
        } catch (_: IOException) {
            // Best-effort block zeroization before unlink on flash filesystems (SPEC.md Section 5.1.6).
        } finally {
            file.delete()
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

    companion object {
        private const val BUFFER_SIZE_BYTES = 65_536
        private const val ZERO_WIPE_CHUNK_BYTES = 65_536
    }
}
