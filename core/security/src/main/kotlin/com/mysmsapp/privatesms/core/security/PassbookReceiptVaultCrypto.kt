package com.mysmsapp.privatesms.core.security

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Policy invariants for wrapping the 256-bit Passbook receipt vault data key.
 *
 * Mirrors [DatabaseMasterKeyPolicy]: NEVER bind the wrapping key to biometric enrollment or user
 * authentication gates so biometric changes never invalidate stored receipts.
 */
data class PassbookReceiptVaultKeyPolicy(
    val keystoreAlias: String = DEFAULT_KEYSTORE_ALIAS,
    val keySizeBits: Int = 256,
    val gcmTagLengthBits: Int = 128,
    val userAuthenticationRequired: Boolean = false,
    val preferStrongBoxWhenAvailable: Boolean = true,
) {
    init {
        validateNonBiometricAesGcmPolicy(
            userAuthenticationRequired = userAuthenticationRequired,
            keySizeBits = keySizeBits,
            gcmTagLengthBits = gcmTagLengthBits,
            domainLabel = "Passbook receipt vault key",
        )
    }

    companion object {
        const val KEYSTORE_ALIAS_PREFIX = "privatesms_passbook_receipt_wrapping_key_v"
        const val INITIAL_WRAPPING_KEY_VERSION = 1
        const val DEFAULT_KEYSTORE_ALIAS = "${KEYSTORE_ALIAS_PREFIX}1"
    }
}

data class StoredEncryptedReceipt(
    val relativeFilePath: String,
    val plaintextByteSize: Long,
    val encryptedByteSize: Long,
    val sha256Hex: String,
)

/**
 * Encrypts, stores, decrypts, and erases Passbook receipt attachments (JPEG, PNG, WebP, PDF)
 * inside app-private `filesDir/passbook_receipts/`.
 *
 * Uses a random 256-bit AES vault key wrapped with Android Keystore AES-256-GCM via
 * [DatabaseMasterKeyPolicy.wrapVersionedWithSecretKey] / [DatabaseMasterKeyPolicy.unwrapVersionedWithSecretKey]
 * and encrypts each receipt file with AES-256-GCM (`AES/GCM/NoPadding`, 12-byte random IV,
 * 128-bit authentication tag) authenticated with per-attachment AAD (`attachmentId`, `mimeType`).
 */
@Singleton
class PassbookReceiptVaultCrypto
    internal constructor(
        private val filesRootDir: File,
        private val policy: PassbookReceiptVaultKeyPolicy = PassbookReceiptVaultKeyPolicy(),
        private val wrappingKeyProvider: () -> SecretKey,
        private val secureRandom: SecureRandom = SecureRandom(),
    ) {
        @Inject
        constructor(
            @ApplicationContext context: Context,
        ) : this(
            filesRootDir = context.filesDir,
            policy = PassbookReceiptVaultKeyPolicy(),
            wrappingKeyProvider =
                keystoreWrappingKeyProvider(
                    context = context,
                    alias = PassbookReceiptVaultKeyPolicy.DEFAULT_KEYSTORE_ALIAS,
                    keySizeBits = 256,
                    preferStrongBoxWhenAvailable = true,
                ),
        )

        private val keyLock = Any()
        private val receiptsDir: File
            get() = File(filesRootDir, PASSBOOK_RECEIPTS_DIR_NAME)

        private val wrappedKeyFile: File
            get() = File(receiptsDir, WRAPPED_MASTER_KEY_FILE_NAME)

        /**
         * Encrypts [plaintextBytes] with AES-256-GCM and writes the ciphertext atomically inside
         * `filesDir/passbook_receipts/`. The file on disk is unreadable as plaintext.
         */
        @Throws(IOException::class, GeneralSecurityException::class)
        fun encryptAndStore(
            attachmentId: String,
            mimeType: String,
            plaintextBytes: ByteArray,
        ): StoredEncryptedReceipt {
            val cleanId = validateAttachmentId(attachmentId)
            val cleanMime = validateSupportedMimeType(mimeType)
            require(plaintextBytes.isNotEmpty()) { "Receipt file cannot be empty." }
            require(plaintextBytes.size <= MAX_RECEIPT_FILE_BYTES) {
                "Receipt file exceeds maximum allowed size of $MAX_RECEIPT_FILE_BYTES bytes."
            }

            val sha256Hex = computeSha256Hex(plaintextBytes)
            val relativePath = "$PASSBOOK_RECEIPTS_DIR_NAME/$cleanId$ENCRYPTED_FILE_EXTENSION"
            val targetFile = resolveSafeReceiptFile(relativePath)

            val ciphertextEnvelope = encryptBytes(cleanId, cleanMime, plaintextBytes)
            writeBytesAtomically(target = targetFile, bytes = ciphertextEnvelope, syncFd = true)

            return StoredEncryptedReceipt(
                relativeFilePath = relativePath,
                plaintextByteSize = plaintextBytes.size.toLong(),
                encryptedByteSize = ciphertextEnvelope.size.toLong(),
                sha256Hex = sha256Hex,
            )
        }

        /**
         * Decrypts a stored encrypted receipt file and verifies its AES-GCM authentication tag
         * (with AAD bound to [attachmentId] and [mimeType]) and optional [expectedSha256Hex].
         */
        @Throws(IOException::class, GeneralSecurityException::class)
        fun decryptReceipt(
            relativeFilePath: String,
            attachmentId: String,
            mimeType: String,
            expectedSha256Hex: String? = null,
        ): ByteArray {
            val cleanId = validateAttachmentId(attachmentId)
            val cleanMime = validateSupportedMimeType(mimeType)
            val sourceFile = resolveSafeReceiptFile(relativeFilePath)
            if (!sourceFile.isFile) {
                throw IOException("Encrypted receipt file does not exist.")
            }
            val fileLength = sourceFile.length()
            if (fileLength <= MIN_ENCRYPTED_ENVELOPE_BYTES || fileLength > MAX_ENCRYPTED_ENVELOPE_BYTES) {
                throw IOException("Encrypted receipt file has invalid size: $fileLength")
            }

            val envelope = sourceFile.readBytes()
            val plaintext = decryptBytes(cleanId, cleanMime, envelope)
            if (plaintext.isEmpty() || plaintext.size > MAX_RECEIPT_FILE_BYTES) {
                throw GeneralSecurityException("Decrypted receipt payload size out of bounds.")
            }
            if (!expectedSha256Hex.isNullOrBlank()) {
                val actualSha256 = computeSha256Hex(plaintext)
                if (!actualSha256.equals(expectedSha256Hex.trim(), ignoreCase = true)) {
                    throw GeneralSecurityException("Decrypted receipt SHA-256 integrity mismatch.")
                }
            }
            return plaintext
        }

        /**
         * Deletes an encrypted receipt file from `filesDir/passbook_receipts/`.
         * Returns true if the file was deleted or already absent.
         */
        fun deleteReceiptFile(relativeFilePath: String): Boolean {
            val targetFile =
                runCatching { resolveSafeReceiptFile(relativeFilePath) }.getOrNull() ?: return false
            if (!targetFile.exists()) return true
            return targetFile.delete()
        }

        /**
         * Resolves and verifies that [relativeFilePath] stays strictly inside `filesDir/passbook_receipts/`.
         */
        fun resolveSafeReceiptFile(relativeFilePath: String): File {
            val normalized = relativeFilePath.trim().replace('\\', '/')
            require(normalized.startsWith("$PASSBOOK_RECEIPTS_DIR_NAME/")) {
                "Receipt path must reside inside $PASSBOOK_RECEIPTS_DIR_NAME/."
            }
            require(!normalized.contains("..")) { "Receipt path must not contain parent traversal." }
            val fileName = normalized.removePrefix("$PASSBOOK_RECEIPTS_DIR_NAME/")
            require(fileName.isNotBlank() && !fileName.contains('/')) {
                "Receipt file path must be a direct child of $PASSBOOK_RECEIPTS_DIR_NAME/."
            }
            require(fileName != WRAPPED_MASTER_KEY_FILE_NAME) {
                "Receipt path cannot reference the vault key file."
            }
            val canonicalReceiptsDir = receiptsDir.canonicalFile
            val candidate = File(canonicalReceiptsDir, fileName).canonicalFile
            require(candidate.parentFile == canonicalReceiptsDir) {
                "Resolved receipt path escaped vault directory."
            }
            return candidate
        }

        /**
         * Deletes every file inside `filesDir/passbook_receipts/` (receipts and wrapped master key).
         */
        fun wipeVaultDirectory() {
            synchronized(keyLock) {
                val dir = receiptsDir
                if (dir.exists()) {
                    dir.listFiles()?.forEach { child ->
                        child.deleteRecursively()
                    }
                }
            }
        }

        private fun encryptBytes(
            attachmentId: String,
            mimeType: String,
            plaintext: ByteArray,
        ): ByteArray {
            val rawKey = getOrCreateVaultMasterKeyBytes()
            return try {
                val secretKey = SecretKeySpec(rawKey, "AES")
                val iv = ByteArray(GCM_IV_BYTES).also(secureRandom::nextBytes)
                val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.updateAAD(receiptFileAad(attachmentId, mimeType))
                val ciphertext = cipher.doFinal(plaintext)
                ByteBuffer
                    .allocate(2 + iv.size + ciphertext.size)
                    .put(RECEIPT_ENVELOPE_VERSION_V1)
                    .put(iv.size.toByte())
                    .put(iv)
                    .put(ciphertext)
                    .array()
            } finally {
                SecretMemory.zeroize(rawKey)
            }
        }

        private fun decryptBytes(
            attachmentId: String,
            mimeType: String,
            envelope: ByteArray,
        ): ByteArray {
            if (envelope.size <= MIN_ENCRYPTED_ENVELOPE_BYTES) {
                throw GeneralSecurityException("Encrypted receipt envelope is truncated.")
            }
            val buffer = ByteBuffer.wrap(envelope)
            val version = buffer.get()
            if (version != RECEIPT_ENVELOPE_VERSION_V1) {
                throw GeneralSecurityException("Unsupported encrypted receipt envelope version: $version")
            }
            val ivLength = buffer.get().toInt() and 0xFF
            if (ivLength != GCM_IV_BYTES || buffer.remaining() <= GCM_TAG_BYTES) {
                throw GeneralSecurityException("Invalid AES-GCM IV length in receipt envelope: $ivLength")
            }
            val iv = ByteArray(ivLength).also(buffer::get)
            val ciphertext = ByteArray(buffer.remaining()).also(buffer::get)

            val rawKey = getOrCreateVaultMasterKeyBytes()
            return try {
                val secretKey = SecretKeySpec(rawKey, "AES")
                val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.updateAAD(receiptFileAad(attachmentId, mimeType))
                cipher.doFinal(ciphertext)
            } finally {
                SecretMemory.zeroize(rawKey)
            }
        }

        private fun getOrCreateVaultMasterKeyBytes(): ByteArray =
            synchronized(keyLock) {
                val keyFile = wrappedKeyFile
                val wrappingKey = wrappingKeyProvider()
                if (keyFile.isFile && keyFile.length() > 0L) {
                    val wrappedEnvelope = keyFile.readBytes()
                    return@synchronized DatabaseMasterKeyPolicy.unwrapVersionedWithSecretKey(
                        secretKey = wrappingKey,
                        envelope = wrappedEnvelope,
                    )
                }
                val newRawKey = DatabaseMasterKeyPolicy.generateRandomDatabaseKey(secureRandom)
                val wrappedEnvelope =
                    DatabaseMasterKeyPolicy.wrapVersionedWithSecretKey(
                        secretKey = wrappingKey,
                        rawKey = newRawKey,
                        wrappingKeyVersion = PassbookReceiptVaultKeyPolicy.INITIAL_WRAPPING_KEY_VERSION,
                    )
                writeBytesAtomically(target = keyFile, bytes = wrappedEnvelope, syncFd = true)
                newRawKey
            }

        companion object {
            const val PASSBOOK_RECEIPTS_DIR_NAME = "passbook_receipts"
            const val WRAPPED_MASTER_KEY_FILE_NAME = "passbook_receipt_vault_master.key"
            const val ENCRYPTED_FILE_EXTENSION = ".enc"

            /** Maximum plaintext size for a single receipt attachment (1 MiB). */
            const val MAX_RECEIPT_FILE_BYTES: Int = 1 * 1024 * 1024

            /** Maximum number of receipt attachments per transaction. */
            const val MAX_RECEIPTS_PER_TRANSACTION: Int = 5

            /** Maximum combined plaintext receipt bytes per transaction (3 MiB). */
            const val MAX_TRANSACTION_TOTAL_RECEIPT_BYTES: Long = 3L * 1024L * 1024L

            const val MIME_IMAGE_JPEG = "image/jpeg"
            const val MIME_IMAGE_PNG = "image/png"
            const val MIME_IMAGE_WEBP = "image/webp"
            const val MIME_APPLICATION_PDF = "application/pdf"

            val SUPPORTED_IMAGE_MIME_TYPES: Set<String> =
                setOf(MIME_IMAGE_JPEG, MIME_IMAGE_PNG, MIME_IMAGE_WEBP)

            val SUPPORTED_MIME_TYPES: Set<String> =
                SUPPORTED_IMAGE_MIME_TYPES + MIME_APPLICATION_PDF

            private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
            private const val RECEIPT_ENVELOPE_VERSION_V1: Byte = 1
            private const val GCM_IV_BYTES = 12
            private const val GCM_TAG_BITS = 128
            private const val GCM_TAG_BYTES = 16
            private const val MIN_ENCRYPTED_ENVELOPE_BYTES = 2 + GCM_IV_BYTES + GCM_TAG_BYTES
            private const val MAX_ENCRYPTED_ENVELOPE_BYTES =
                MAX_RECEIPT_FILE_BYTES + MIN_ENCRYPTED_ENVELOPE_BYTES + 64

            private val SAFE_ATTACHMENT_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,80}$")

            fun isSupportedMimeType(mimeType: String): Boolean = mimeType.trim().lowercase(Locale.ROOT) in SUPPORTED_MIME_TYPES

            fun isSupportedImageMimeType(mimeType: String): Boolean = mimeType.trim().lowercase(Locale.ROOT) in SUPPORTED_IMAGE_MIME_TYPES

            fun computeSha256Hex(bytes: ByteArray): String {
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                val chars = CharArray(digest.size * 2)
                val hex = "0123456789abcdef"
                for (i in digest.indices) {
                    val v = digest[i].toInt() and 0xFF
                    chars[i * 2] = hex[v ushr 4]
                    chars[i * 2 + 1] = hex[v and 0x0F]
                }
                return String(chars)
            }

            /**
             * Test-only factory that uses an injected [SecretKey] instead of Android Keystore so
             * pure JVM and Robolectric unit tests can verify AES-GCM encryption and integrity.
             */
            fun createForTest(
                filesRootDir: File,
                wrappingKey: SecretKey,
                secureRandom: SecureRandom = SecureRandom(),
            ): PassbookReceiptVaultCrypto =
                PassbookReceiptVaultCrypto(
                    filesRootDir = filesRootDir,
                    policy = PassbookReceiptVaultKeyPolicy(preferStrongBoxWhenAvailable = false),
                    wrappingKeyProvider = { wrappingKey },
                    secureRandom = secureRandom,
                )

            private fun validateAttachmentId(attachmentId: String): String {
                val clean = attachmentId.trim()
                require(SAFE_ATTACHMENT_ID_REGEX.matches(clean)) {
                    "Invalid receipt attachment ID format."
                }
                return clean
            }

            private fun validateSupportedMimeType(mimeType: String): String {
                val clean = mimeType.trim().lowercase(Locale.ROOT)
                require(clean in SUPPORTED_MIME_TYPES) {
                    "Unsupported receipt MIME type: $clean"
                }
                return clean
            }

            private fun receiptFileAad(
                attachmentId: String,
                mimeType: String,
            ): ByteArray = "privatesms:passbook_receipt:v1:$attachmentId:$mimeType".encodeToByteArray()
        }
    }
