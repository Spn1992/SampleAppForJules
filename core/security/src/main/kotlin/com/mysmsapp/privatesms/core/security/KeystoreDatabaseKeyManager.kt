package com.mysmsapp.privatesms.core.security

import android.content.Context
import android.os.Build
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyStoreException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Policy invariants for wrapping the 256-bit SQLCipher database master key.
 *
 * Per SPEC.md Section 5.1.2 & Bootstrap Constraint 3:
 * NEVER bind the database master key to biometric enrollment or user authentication gates,
 * because biometric enrollment changes trigger KeyPermanentlyInvalidatedException and permanent data loss.
 */
data class DatabaseMasterKeyPolicy(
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
            domainLabel = "SQLCipher master key",
        )
    }

    companion object {
        const val KEYSTORE_ALIAS_PREFIX = "privatesms_sqlcipher_wrapping_key_v"
        const val INITIAL_WRAPPING_KEY_VERSION = 1
        const val DEFAULT_KEYSTORE_ALIAS = "${KEYSTORE_ALIAS_PREFIX}1"
        const val RAW_DB_KEY_BYTES = 32
        private const val ENVELOPE_VERSION_V1: Byte = 1
        private const val ENVELOPE_VERSION_V2: Byte = 2
        private const val V1_MIN_ENVELOPE_BYTES = 2 + 12 + 16
        private const val V2_MIN_ENVELOPE_BYTES = 1 + 4 + 1 + 12 + 16
        private const val MIN_IV_BYTES = 12
        private const val MAX_IV_BYTES = 16
        private const val GCM_TAG_BITS = 128

        fun wrappingKeyAliasForVersion(version: Int): String {
            require(version >= INITIAL_WRAPPING_KEY_VERSION) {
                "Wrapping key version must be >= $INITIAL_WRAPPING_KEY_VERSION, got $version."
            }
            return "$KEYSTORE_ALIAS_PREFIX$version"
        }

        fun parseWrappingKeyVersion(alias: String): Int? {
            if (!alias.startsWith(KEYSTORE_ALIAS_PREFIX)) return null
            val version = alias.removePrefix(KEYSTORE_ALIAS_PREFIX).toIntOrNull() ?: return null
            return version.takeIf { it >= INITIAL_WRAPPING_KEY_VERSION }
        }

        fun policyForWrappingKeyVersion(
            version: Int,
            preferStrongBoxWhenAvailable: Boolean = true,
        ): DatabaseMasterKeyPolicy =
            DatabaseMasterKeyPolicy(
                keystoreAlias = wrappingKeyAliasForVersion(version),
                keySizeBits = 256,
                gcmTagLengthBits = GCM_TAG_BITS,
                userAuthenticationRequired = false,
                preferStrongBoxWhenAvailable = preferStrongBoxWhenAvailable,
            )

        fun generateRandomDatabaseKey(secureRandom: SecureRandom = SecureRandom()): ByteArray =
            ByteArray(RAW_DB_KEY_BYTES).also(secureRandom::nextBytes)

        fun inspectEnvelopeWrappingKeyVersion(envelope: ByteArray): Int {
            require(envelope.isNotEmpty()) { "Encrypted database key envelope is empty." }
            return when (val version = envelope[0]) {
                ENVELOPE_VERSION_V1 -> {
                    require(envelope.size > V1_MIN_ENVELOPE_BYTES) {
                        "Encrypted database key envelope is truncated."
                    }
                    INITIAL_WRAPPING_KEY_VERSION
                }
                ENVELOPE_VERSION_V2 -> {
                    require(envelope.size > V2_MIN_ENVELOPE_BYTES) {
                        "Versioned database key envelope is truncated."
                    }
                    val buffer = ByteBuffer.wrap(envelope)
                    buffer.get() // envelope version
                    val keyVersion = buffer.int
                    require(keyVersion >= INITIAL_WRAPPING_KEY_VERSION) {
                        "Invalid wrapping key version in envelope: $keyVersion"
                    }
                    keyVersion
                }
                else -> throw IllegalArgumentException("Unsupported key envelope version: $version")
            }
        }

        fun wrapWithSecretKey(
            secretKey: SecretKey,
            rawKey: ByteArray,
        ): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(rawKey)
            return ByteBuffer
                .allocate(2 + iv.size + ciphertext.size)
                .put(ENVELOPE_VERSION_V1)
                .put(iv.size.toByte())
                .put(iv)
                .put(ciphertext)
                .array()
        }

        fun unwrapWithSecretKey(
            secretKey: SecretKey,
            envelope: ByteArray,
        ): ByteArray {
            require(envelope.size > V1_MIN_ENVELOPE_BYTES) {
                "Encrypted database key envelope is truncated."
            }
            val buffer = ByteBuffer.wrap(envelope)
            val version = buffer.get()
            require(version == ENVELOPE_VERSION_V1) { "Unsupported key envelope version: $version" }
            val ivSize = buffer.get().toInt() and 0xFF
            require(ivSize in MIN_IV_BYTES..MAX_IV_BYTES && buffer.remaining() > ivSize) {
                "Invalid AES-GCM IV length: $ivSize"
            }
            val iv = ByteArray(ivSize).also(buffer::get)
            val ciphertext = ByteArray(buffer.remaining()).also(buffer::get)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(ciphertext)
        }

        fun wrapVersionedWithSecretKey(
            secretKey: SecretKey,
            rawKey: ByteArray,
            wrappingKeyVersion: Int,
        ): ByteArray {
            require(wrappingKeyVersion >= INITIAL_WRAPPING_KEY_VERSION) {
                "Wrapping key version must be >= $INITIAL_WRAPPING_KEY_VERSION."
            }
            require(rawKey.size == RAW_DB_KEY_BYTES) {
                "SQLCipher raw database key must be exactly $RAW_DB_KEY_BYTES bytes."
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            cipher.updateAAD(versionedEnvelopeAad(wrappingKeyVersion))
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(rawKey)
            return ByteBuffer
                .allocate(1 + 4 + 1 + iv.size + ciphertext.size)
                .put(ENVELOPE_VERSION_V2)
                .putInt(wrappingKeyVersion)
                .put(iv.size.toByte())
                .put(iv)
                .put(ciphertext)
                .array()
        }

        fun unwrapVersionedWithSecretKey(
            secretKey: SecretKey,
            envelope: ByteArray,
        ): ByteArray {
            require(envelope.isNotEmpty()) { "Encrypted database key envelope is empty." }
            val rawKey =
                when (val version = envelope[0]) {
                    ENVELOPE_VERSION_V1 -> unwrapWithSecretKey(secretKey, envelope)
                    ENVELOPE_VERSION_V2 -> unwrapV2Envelope(secretKey, envelope)
                    else -> throw IllegalArgumentException("Unsupported key envelope version: $version")
                }
            require(rawKey.size == RAW_DB_KEY_BYTES) {
                "Unwrapped SQLCipher database key has invalid length: ${rawKey.size}"
            }
            return rawKey
        }
    }
}

private fun unwrapV2Envelope(
    secretKey: SecretKey,
    envelope: ByteArray,
): ByteArray {
    val minV2EnvelopeBytes = 1 + 4 + 1 + 12 + 16
    require(envelope.size > minV2EnvelopeBytes) {
        "Versioned database key envelope is truncated."
    }
    val buffer = ByteBuffer.wrap(envelope)
    buffer.get() // version == 2
    val keyVersion = buffer.int
    require(keyVersion >= DatabaseMasterKeyPolicy.INITIAL_WRAPPING_KEY_VERSION) {
        "Invalid wrapping key version in envelope: $keyVersion"
    }
    val ivSize = buffer.get().toInt() and 0xFF
    require(ivSize in 12..16 && buffer.remaining() > ivSize) {
        "Invalid AES-GCM IV length: $ivSize"
    }
    val iv = ByteArray(ivSize).also(buffer::get)
    val ciphertext = ByteArray(buffer.remaining()).also(buffer::get)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
    cipher.updateAAD(versionedEnvelopeAad(keyVersion))
    return cipher.doFinal(ciphertext)
}

private fun versionedEnvelopeAad(wrappingKeyVersion: Int): ByteArray =
    "privatesms:sqlcipher:envelope:v2:key_v$wrappingKeyVersion".encodeToByteArray()

interface DatabaseKeyProvider {
    val policy: DatabaseMasterKeyPolicy

    fun getOrCreateDatabaseKey(): ByteArray

    fun tryGetOrCreateDatabaseKey(): DatabaseKeyResult =
        runCatching {
            val key = getOrCreateDatabaseKey()
            val version =
                DatabaseMasterKeyPolicy.parseWrappingKeyVersion(policy.keystoreAlias)
                    ?: DatabaseMasterKeyPolicy.INITIAL_WRAPPING_KEY_VERSION
            DatabaseKeyResult.Success(
                keyBytes = key,
                wrappingKeyVersion = version,
                wrappingKeyAlias = policy.keystoreAlias,
            )
        }.getOrElse { t ->
            classifyDatabaseKeyThrowable(t, wrappingKeyVersion = null, wrappingKeyAlias = policy.keystoreAlias)
        }

    fun inspectKeyHealth(): DatabaseKeyHealth =
        when (val result = tryGetOrCreateDatabaseKey()) {
            is DatabaseKeyResult.Success -> {
                SecretMemory.zeroize(result.keyBytes)
                DatabaseKeyHealth.Healthy(
                    wrappingKeyVersion = result.wrappingKeyVersion,
                    wrappingKeyAlias = result.wrappingKeyAlias,
                    hasOrphanedStagingEnvelope = hasStagedDatabaseKey(),
                )
            }
            is DatabaseKeyResult.Failure ->
                DatabaseKeyHealth.Corrupted(
                    reason = result.reason,
                    wrappingKeyVersion = result.wrappingKeyVersion,
                    wrappingKeyAlias = result.wrappingKeyAlias,
                    message = result.message,
                )
        }

    fun rotateWrappingKey(): WrappingKeyRotationResult =
        WrappingKeyRotationResult.Failed(
            reason = DatabaseKeyFailureReason.KEYSTORE_ERROR,
            message = "Wrapping key rotation is not supported by this DatabaseKeyProvider.",
        )

    fun stageDatabaseKeyForRekey(newRawKey: ByteArray): DatabaseKeyResult =
        DatabaseKeyResult.Failure(
            reason = DatabaseKeyFailureReason.KEYSTORE_ERROR,
            wrappingKeyVersion = null,
            wrappingKeyAlias = policy.keystoreAlias,
            message = "Rekey staging is not supported by this DatabaseKeyProvider.",
        )

    fun promoteStagedDatabaseKey(expectedRawKey: ByteArray): DatabaseKeyResult =
        DatabaseKeyResult.Failure(
            reason = DatabaseKeyFailureReason.KEYSTORE_ERROR,
            wrappingKeyVersion = null,
            wrappingKeyAlias = policy.keystoreAlias,
            message = "Rekey promotion is not supported by this DatabaseKeyProvider.",
        )

    fun readStagedDatabaseKey(): DatabaseKeyResult? = null

    fun hasStagedDatabaseKey(): Boolean = false

    fun discardStagedDatabaseKey(): Boolean = false

    fun resetCorruptedKeyEnvelope(): DatabaseKeyResult =
        DatabaseKeyResult.Failure(
            reason = DatabaseKeyFailureReason.KEYSTORE_ERROR,
            wrappingKeyVersion = null,
            wrappingKeyAlias = policy.keystoreAlias,
            message = "Corrupted key envelope reset is not supported by this DatabaseKeyProvider.",
        )
}

internal fun classifyDatabaseKeyThrowable(
    throwable: Throwable,
    wrappingKeyVersion: Int?,
    wrappingKeyAlias: String?,
): DatabaseKeyResult.Failure {
    val reason =
        when (throwable) {
            is AEADBadTagException -> DatabaseKeyFailureReason.AEAD_TAG_MISMATCH
            is IllegalArgumentException -> DatabaseKeyFailureReason.ENVELOPE_CORRUPTED
            is KeyStoreException -> DatabaseKeyFailureReason.KEYSTORE_ERROR
            is GeneralSecurityException -> DatabaseKeyFailureReason.KEYSTORE_ERROR
            is IOException -> DatabaseKeyFailureReason.IO_ERROR
            else -> DatabaseKeyFailureReason.KEYSTORE_ERROR
        }
    return DatabaseKeyResult.Failure(
        reason = reason,
        wrappingKeyVersion = wrappingKeyVersion,
        wrappingKeyAlias = wrappingKeyAlias,
        message = throwable.message ?: "Database key operation failed (${reason.name}).",
        cause = throwable,
    )
}

@Singleton
class KeystoreDatabaseKeyManager internal constructor(
    private val noBackupDir: File,
    private val keyStore: DatabaseWrappingKeyStore,
    private val legacyKeyWrapper: MasterKeyWrapper,
    private val envelopeWriter: (File, ByteArray) -> Unit,
    private val secureRandom: SecureRandom,
    private val rollbackWriter: (File, ByteArray) -> Unit = { target, bytes ->
        writeBytesAtomically(target, bytes, syncFd = true)
    },
) : DatabaseKeyProvider {
    internal constructor(
        noBackupDir: File,
        wrappingKeySupplier: () -> SecretKey,
        legacyKeyWrapper: MasterKeyWrapper,
    ) : this(
        noBackupDir = noBackupDir,
        keyStore = SingleKeySupplierWrappingKeyStore(wrappingKeySupplier),
        legacyKeyWrapper = legacyKeyWrapper,
        envelopeWriter = { target, bytes -> writeBytesAtomically(target, bytes, syncFd = true) },
        secureRandom = SecureRandom(),
    )

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        noBackupDir = context.noBackupFilesDir,
        keyStore = AndroidDatabaseWrappingKeyStore(context),
        legacyKeyWrapper = AndroidKeystoreMasterKeyWrapper(),
        envelopeWriter = { target, bytes -> writeBytesAtomically(target, bytes, syncFd = true) },
        secureRandom = SecureRandom(),
    )

    override val policy: DatabaseMasterKeyPolicy = DatabaseMasterKeyPolicy()

    private val lock = Any()

    private val envelopeFile: File
        get() = File(noBackupDir, ENVELOPE_FILE_NAME)

    private val stagingEnvelopeFile: File
        get() = File(noBackupDir, STAGING_ENVELOPE_FILE_NAME)

    override fun getOrCreateDatabaseKey(): ByteArray =
        when (val result = tryGetOrCreateDatabaseKey()) {
            is DatabaseKeyResult.Success -> result.keyBytes
            is DatabaseKeyResult.Failure -> throw result.cause ?: IllegalStateException(result.message)
        }

    override fun tryGetOrCreateDatabaseKey(): DatabaseKeyResult =
        synchronized(lock) {
            if (envelopeFile.exists()) {
                return@synchronized unwrapEnvelopeFile(envelopeFile, keyStore)
            }
            createOrMigrateInitialEnvelope(
                env =
                    KeyManagerEnv(
                        noBackupDir = noBackupDir,
                        envelopeFile = envelopeFile,
                        policy = policy,
                        keyStore = keyStore,
                        envelopeWriter = envelopeWriter,
                    ),
                legacyKeyWrapper = legacyKeyWrapper,
                secureRandom = secureRandom,
            )
        }

    override fun inspectKeyHealth(): DatabaseKeyHealth =
        synchronized(lock) {
            if (!envelopeFile.exists()) {
                return@synchronized DatabaseKeyHealth.Uninitialized
            }
            when (val result = unwrapEnvelopeFile(envelopeFile, keyStore)) {
                is DatabaseKeyResult.Success -> {
                    SecretMemory.zeroize(result.keyBytes)
                    DatabaseKeyHealth.Healthy(
                        wrappingKeyVersion = result.wrappingKeyVersion,
                        wrappingKeyAlias = result.wrappingKeyAlias,
                        hasOrphanedStagingEnvelope = stagingEnvelopeFile.exists(),
                    )
                }
                is DatabaseKeyResult.Failure ->
                    DatabaseKeyHealth.Corrupted(
                        reason = result.reason,
                        wrappingKeyVersion = result.wrappingKeyVersion,
                        wrappingKeyAlias = result.wrappingKeyAlias,
                        message = result.message,
                    )
            }
        }

    override fun rotateWrappingKey(): WrappingKeyRotationResult =
        synchronized(lock) {
            if (stagingEnvelopeFile.exists()) {
                return@synchronized WrappingKeyRotationResult.Failed(
                    reason = DatabaseKeyFailureReason.KEYSTORE_ERROR,
                    message =
                        "Cannot rotate wrapping key while a staged rekey envelope is pending. " +
                            "Complete or recover the staged rekey before rotating the wrapping key.",
                )
            }
            if (!envelopeFile.exists()) {
                return@synchronized WrappingKeyRotationResult.Failed(
                    reason = DatabaseKeyFailureReason.ENVELOPE_CORRUPTED,
                    message = "No active database key envelope exists to rotate.",
                )
            }
            val originalEnvelopeBytes =
                try {
                    envelopeFile.readBytes()
                } catch (ioe: IOException) {
                    return@synchronized WrappingKeyRotationResult.Failed(
                        reason = DatabaseKeyFailureReason.IO_ERROR,
                        message = ioe.message ?: "Failed to read active key envelope.",
                        cause = ioe,
                    )
                }

            val unwrapped = unwrapEnvelopeBytes(originalEnvelopeBytes, keyStore)
            if (unwrapped is DatabaseKeyResult.Failure) {
                return@synchronized WrappingKeyRotationResult.Failed(
                    reason = unwrapped.reason,
                    message = unwrapped.message,
                    cause = unwrapped.cause,
                )
            }
            val active = unwrapped as DatabaseKeyResult.Success
            try {
                executeWrappingKeyRotation(
                    active = active,
                    originalEnvelopeBytes = originalEnvelopeBytes,
                    env =
                        KeyManagerEnv(
                            noBackupDir = noBackupDir,
                            envelopeFile = envelopeFile,
                            policy = policy,
                            keyStore = keyStore,
                            envelopeWriter = envelopeWriter,
                            rollbackWriter = rollbackWriter,
                        ),
                )
            } finally {
                SecretMemory.zeroize(active.keyBytes)
            }
        }

    override fun stageDatabaseKeyForRekey(newRawKey: ByteArray): DatabaseKeyResult =
        synchronized(lock) {
            if (newRawKey.size != DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES) {
                return@synchronized DatabaseKeyResult.Failure(
                    reason = DatabaseKeyFailureReason.ENVELOPE_CORRUPTED,
                    wrappingKeyVersion = null,
                    wrappingKeyAlias = null,
                    message = "Staged SQLCipher key must be 32 bytes.",
                )
            }
            val activeVersion = resolveCurrentWrappingKeyVersionOrDefault(envelopeFile)
            val targetPolicy =
                DatabaseMasterKeyPolicy.policyForWrappingKeyVersion(
                    version = activeVersion,
                    preferStrongBoxWhenAvailable = policy.preferStrongBoxWhenAvailable,
                )
            runCatching {
                val wrappingKey = keyStore.getOrCreateKey(targetPolicy)
                val stagedEnvelope =
                    DatabaseMasterKeyPolicy.wrapVersionedWithSecretKey(
                        secretKey = wrappingKey,
                        rawKey = newRawKey,
                        wrappingKeyVersion = activeVersion,
                    )
                envelopeWriter(stagingEnvelopeFile, stagedEnvelope)
                verifyWrittenEnvelopeMatches(
                    file = stagingEnvelopeFile,
                    expectedVersion = activeVersion,
                    expectedRawKey = newRawKey,
                    keyStore = keyStore,
                )
                DatabaseKeyResult.Success(
                    keyBytes = newRawKey.copyOf(),
                    wrappingKeyVersion = activeVersion,
                    wrappingKeyAlias = targetPolicy.keystoreAlias,
                )
            }.getOrElse { t ->
                stagingEnvelopeFile.delete()
                classifyDatabaseKeyThrowable(t, activeVersion, targetPolicy.keystoreAlias)
            }
        }

    override fun promoteStagedDatabaseKey(expectedRawKey: ByteArray): DatabaseKeyResult =
        synchronized(lock) {
            if (!stagingEnvelopeFile.exists()) {
                return@synchronized DatabaseKeyResult.Failure(
                    reason = DatabaseKeyFailureReason.ENVELOPE_CORRUPTED,
                    wrappingKeyVersion = null,
                    wrappingKeyAlias = null,
                    message = "No staged rekey envelope exists to promote.",
                )
            }
            val backupOriginalBytes = if (envelopeFile.exists()) runCatching { envelopeFile.readBytes() }.getOrNull() else null
            var stagedVersion: Int? = null
            var stagedAlias: String? = null
            var attemptedActiveWrite = false
            runCatching {
                val stagedBytes = stagingEnvelopeFile.readBytes()
                val version = DatabaseMasterKeyPolicy.inspectEnvelopeWrappingKeyVersion(stagedBytes)
                val alias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version)
                stagedVersion = version
                stagedAlias = alias
                verifyBytesMatchExpectedKey(stagedBytes, version, expectedRawKey, keyStore)

                attemptedActiveWrite = true
                envelopeWriter(envelopeFile, stagedBytes)
                verifyWrittenEnvelopeMatches(envelopeFile, version, expectedRawKey, keyStore)
                stagingEnvelopeFile.delete()
                File(noBackupDir, "$STAGING_ENVELOPE_FILE_NAME.tmp").delete()

                DatabaseKeyResult.Success(
                    keyBytes = expectedRawKey.copyOf(),
                    wrappingKeyVersion = version,
                    wrappingKeyAlias = alias,
                )
            }.getOrElse { t ->
                val rollbackFailure =
                    if (attemptedActiveWrite) {
                        runCatching {
                            if (backupOriginalBytes != null) {
                                rollbackWriter(envelopeFile, backupOriginalBytes)
                            } else {
                                envelopeFile.delete()
                            }
                        }.exceptionOrNull()
                    } else {
                        null
                    }
                if (rollbackFailure != null) {
                    t.addSuppressed(rollbackFailure)
                }
                val baseFailure = classifyDatabaseKeyThrowable(t, stagedVersion, stagedAlias)
                if (rollbackFailure != null) {
                    val rollbackDetail = rollbackFailure.message ?: rollbackFailure::class.java.simpleName
                    baseFailure.copy(
                        message = "${baseFailure.message} (rollback write failed: $rollbackDetail)",
                    )
                } else {
                    baseFailure
                }
            }
        }

    override fun readStagedDatabaseKey(): DatabaseKeyResult? =
        synchronized(lock) {
            if (!stagingEnvelopeFile.exists()) return@synchronized null
            unwrapEnvelopeFile(stagingEnvelopeFile, keyStore)
        }

    override fun hasStagedDatabaseKey(): Boolean = synchronized(lock) { stagingEnvelopeFile.exists() }

    override fun discardStagedDatabaseKey(): Boolean =
        synchronized(lock) {
            File(noBackupDir, "$STAGING_ENVELOPE_FILE_NAME.tmp").delete()
            if (stagingEnvelopeFile.exists()) stagingEnvelopeFile.delete() else false
        }

    override fun resetCorruptedKeyEnvelope(): DatabaseKeyResult =
        synchronized(lock) {
            val previousVersion =
                if (envelopeFile.exists()) {
                    runCatching {
                        DatabaseMasterKeyPolicy.inspectEnvelopeWrappingKeyVersion(envelopeFile.readBytes())
                    }.getOrNull()
                } else {
                    null
                }
            val nextVersion =
                if (previousVersion == null ||
                    previousVersion !in DatabaseMasterKeyPolicy.INITIAL_WRAPPING_KEY_VERSION until Int.MAX_VALUE
                ) {
                    DatabaseMasterKeyPolicy.INITIAL_WRAPPING_KEY_VERSION
                } else {
                    previousVersion + 1
                }
            val nextPolicy =
                DatabaseMasterKeyPolicy.policyForWrappingKeyVersion(
                    version = nextVersion,
                    preferStrongBoxWhenAvailable = policy.preferStrongBoxWhenAvailable,
                )
            discardStagedDatabaseKey()
            val freshKey = DatabaseMasterKeyPolicy.generateRandomDatabaseKey(secureRandom)
            try {
                runCatching {
                    if (nextVersion == DatabaseMasterKeyPolicy.INITIAL_WRAPPING_KEY_VERSION) {
                        runCatching { keyStore.deleteKey(nextPolicy.keystoreAlias) }
                    }
                    val wrappingKey = keyStore.createKey(nextPolicy)
                    val newEnvelope =
                        DatabaseMasterKeyPolicy.wrapVersionedWithSecretKey(
                            secretKey = wrappingKey,
                            rawKey = freshKey,
                            wrappingKeyVersion = nextVersion,
                        )
                    envelopeWriter(envelopeFile, newEnvelope)
                    verifyWrittenEnvelopeMatches(envelopeFile, nextVersion, freshKey, keyStore)
                    if (previousVersion != null && previousVersion != nextVersion) {
                        runCatching {
                            keyStore.deleteKey(DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(previousVersion))
                        }
                    }
                    DatabaseKeyResult.Success(
                        keyBytes = freshKey.copyOf(),
                        wrappingKeyVersion = nextVersion,
                        wrappingKeyAlias = nextPolicy.keystoreAlias,
                    )
                }.getOrElse { t ->
                    classifyDatabaseKeyThrowable(t, nextVersion, nextPolicy.keystoreAlias)
                }
            } finally {
                SecretMemory.zeroize(freshKey)
            }
        }

    private class SingleKeySupplierWrappingKeyStore(
        private val supplier: () -> SecretKey,
    ) : DatabaseWrappingKeyStore {
        override fun getKey(alias: String): SecretKey = supplier()

        override fun getOrCreateKey(policy: DatabaseMasterKeyPolicy): SecretKey = supplier()

        override fun createKey(policy: DatabaseMasterKeyPolicy): SecretKey = supplier()

        override fun deleteKey(alias: String): Boolean = false
    }

    companion object {
        internal const val ENVELOPE_FILE_NAME = "sqlcipher_master_key.enc"
        internal const val STAGING_ENVELOPE_FILE_NAME = "sqlcipher_master_key.enc.rekey.staging"
        internal const val LEGACY_KEY_DIR_NAME = "keystore_wrapped"
        internal const val LEGACY_KEY_FILE_NAME = "sqlcipher_db_key_v1.bin"
        internal val LEGACY_ASSOCIATED_DATA = "privatesms:sqlcipher:db-key:v1".encodeToByteArray()
    }
}

private data class RotationRollbackState(
    val nextVersion: Int,
    val nextPolicy: DatabaseMasterKeyPolicy,
    val originalEnvelopeBytes: ByteArray,
    val attemptedEnvelopeWrite: Boolean,
    val createdNewKey: Boolean,
)

private data class KeyManagerEnv(
    val noBackupDir: File,
    val envelopeFile: File,
    val policy: DatabaseMasterKeyPolicy,
    val keyStore: DatabaseWrappingKeyStore,
    val envelopeWriter: (File, ByteArray) -> Unit,
    val rollbackWriter: (File, ByteArray) -> Unit = { target, bytes ->
        writeBytesAtomically(target, bytes, syncFd = true)
    },
) {
    fun rollbackFailedRotation(
        cause: Throwable,
        state: RotationRollbackState,
    ): WrappingKeyRotationResult.Failed {
        val rollbackFailure =
            if (state.attemptedEnvelopeWrite) {
                runCatching { rollbackWriter(envelopeFile, state.originalEnvelopeBytes) }.exceptionOrNull()
            } else {
                null
            }
        val originalPreservedOnDisk =
            rollbackFailure == null ||
                runCatching {
                    envelopeFile.exists() && envelopeFile.readBytes().contentEquals(state.originalEnvelopeBytes)
                }.getOrDefault(false)
        if (state.createdNewKey && originalPreservedOnDisk) {
            runCatching { keyStore.deleteKey(state.nextPolicy.keystoreAlias) }
        }
        if (rollbackFailure != null) {
            cause.addSuppressed(rollbackFailure)
        }
        val failure = classifyDatabaseKeyThrowable(cause, state.nextVersion, state.nextPolicy.keystoreAlias)
        val failureMessage =
            if (rollbackFailure != null) {
                val rollbackDetail = rollbackFailure.message ?: rollbackFailure::class.java.simpleName
                "${failure.message} (rollback write failed: $rollbackDetail)"
            } else {
                failure.message
            }
        return WrappingKeyRotationResult.Failed(
            reason = failure.reason,
            message = failureMessage,
            cause = failure.cause,
        )
    }
}

private fun createOrMigrateInitialEnvelope(
    env: KeyManagerEnv,
    legacyKeyWrapper: MasterKeyWrapper,
    secureRandom: SecureRandom,
): DatabaseKeyResult {
    val initialVersion = DatabaseMasterKeyPolicy.INITIAL_WRAPPING_KEY_VERSION
    val initialPolicy =
        DatabaseMasterKeyPolicy.policyForWrappingKeyVersion(
            version = initialVersion,
            preferStrongBoxWhenAvailable = env.policy.preferStrongBoxWhenAvailable,
        )
    return runCatching {
        val wrappingKey = env.keyStore.getOrCreateKey(initialPolicy)
        val legacyFile =
            File(
                File(env.noBackupDir, KeystoreDatabaseKeyManager.LEGACY_KEY_DIR_NAME),
                KeystoreDatabaseKeyManager.LEGACY_KEY_FILE_NAME,
            )
        val rawDbKey =
            if (legacyFile.exists()) {
                legacyKeyWrapper.unwrap(legacyFile.readBytes(), KeystoreDatabaseKeyManager.LEGACY_ASSOCIATED_DATA)
            } else {
                DatabaseMasterKeyPolicy.generateRandomDatabaseKey(secureRandom)
            }
        val wrapped =
            DatabaseMasterKeyPolicy.wrapVersionedWithSecretKey(
                secretKey = wrappingKey,
                rawKey = rawDbKey,
                wrappingKeyVersion = initialVersion,
            )
        env.envelopeWriter(env.envelopeFile, wrapped)
        DatabaseKeyResult.Success(
            keyBytes = rawDbKey,
            wrappingKeyVersion = initialVersion,
            wrappingKeyAlias = initialPolicy.keystoreAlias,
        )
    }.getOrElse { t ->
        classifyDatabaseKeyThrowable(t, initialVersion, initialPolicy.keystoreAlias)
    }
}

private fun executeWrappingKeyRotation(
    active: DatabaseKeyResult.Success,
    originalEnvelopeBytes: ByteArray,
    env: KeyManagerEnv,
): WrappingKeyRotationResult {
    if (active.wrappingKeyVersion !in DatabaseMasterKeyPolicy.INITIAL_WRAPPING_KEY_VERSION until Int.MAX_VALUE) {
        return WrappingKeyRotationResult.Failed(
            reason = DatabaseKeyFailureReason.ENVELOPE_CORRUPTED,
            message = "Wrapping key version ${active.wrappingKeyVersion} cannot be incremented safely.",
        )
    }
    val nextVersion = active.wrappingKeyVersion + 1
    val nextPolicy =
        DatabaseMasterKeyPolicy.policyForWrappingKeyVersion(
            version = nextVersion,
            preferStrongBoxWhenAvailable = env.policy.preferStrongBoxWhenAvailable,
        )
    var createdNewKey = false
    var attemptedEnvelopeWrite = false
    return runCatching {
        val newWrappingKey = env.keyStore.createKey(nextPolicy)
        createdNewKey = true
        val newEnvelope =
            DatabaseMasterKeyPolicy.wrapVersionedWithSecretKey(
                secretKey = newWrappingKey,
                rawKey = active.keyBytes,
                wrappingKeyVersion = nextVersion,
            )
        attemptedEnvelopeWrite = true
        env.envelopeWriter(env.envelopeFile, newEnvelope)
        verifyWrittenEnvelopeMatches(env.envelopeFile, nextVersion, active.keyBytes, env.keyStore)

        val previousRetired = runCatching { env.keyStore.deleteKey(active.wrappingKeyAlias) }.getOrDefault(false)
        WrappingKeyRotationResult.Rotated(
            previousVersion = active.wrappingKeyVersion,
            newVersion = nextVersion,
            newAlias = nextPolicy.keystoreAlias,
            previousAliasRetired = previousRetired,
        )
    }.getOrElse { t ->
        env.rollbackFailedRotation(
            cause = t,
            state =
                RotationRollbackState(
                    nextVersion = nextVersion,
                    nextPolicy = nextPolicy,
                    originalEnvelopeBytes = originalEnvelopeBytes,
                    attemptedEnvelopeWrite = attemptedEnvelopeWrite,
                    createdNewKey = createdNewKey,
                ),
        )
    }
}

private fun unwrapEnvelopeFile(
    file: File,
    keyStore: DatabaseWrappingKeyStore,
): DatabaseKeyResult =
    try {
        unwrapEnvelopeBytes(file.readBytes(), keyStore)
    } catch (ioe: IOException) {
        classifyDatabaseKeyThrowable(ioe, wrappingKeyVersion = null, wrappingKeyAlias = null)
    }

private fun unwrapEnvelopeBytes(
    envelopeBytes: ByteArray,
    keyStore: DatabaseWrappingKeyStore,
): DatabaseKeyResult {
    val keyVersion =
        try {
            DatabaseMasterKeyPolicy.inspectEnvelopeWrappingKeyVersion(envelopeBytes)
        } catch (iae: IllegalArgumentException) {
            return classifyDatabaseKeyThrowable(iae, wrappingKeyVersion = null, wrappingKeyAlias = null)
        }
    val alias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(keyVersion)
    return runCatching {
        val wrappingKey =
            keyStore.getKey(alias)
                ?: return DatabaseKeyResult.Failure(
                    reason = DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING,
                    wrappingKeyVersion = keyVersion,
                    wrappingKeyAlias = alias,
                    message = "Keystore wrapping key alias '$alias' is missing.",
                )
        val rawKey = DatabaseMasterKeyPolicy.unwrapVersionedWithSecretKey(wrappingKey, envelopeBytes)
        DatabaseKeyResult.Success(
            keyBytes = rawKey,
            wrappingKeyVersion = keyVersion,
            wrappingKeyAlias = alias,
        )
    }.getOrElse { t ->
        classifyDatabaseKeyThrowable(t, keyVersion, alias)
    }
}

private fun verifyWrittenEnvelopeMatches(
    file: File,
    expectedVersion: Int,
    expectedRawKey: ByteArray,
    keyStore: DatabaseWrappingKeyStore,
) {
    val diskBytes = file.readBytes()
    verifyBytesMatchExpectedKey(diskBytes, expectedVersion, expectedRawKey, keyStore)
}

private fun verifyBytesMatchExpectedKey(
    envelopeBytes: ByteArray,
    expectedVersion: Int,
    expectedRawKey: ByteArray,
    keyStore: DatabaseWrappingKeyStore,
) {
    val readVersion = DatabaseMasterKeyPolicy.inspectEnvelopeWrappingKeyVersion(envelopeBytes)
    check(readVersion == expectedVersion) {
        "Envelope verification failed: expected wrapping key v$expectedVersion, found v$readVersion."
    }
    val alias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(expectedVersion)
    val secretKey =
        keyStore.getKey(alias)
            ?: throw KeyStoreException("Verification failed: wrapping key alias '$alias' not found.")
    val verifiedKey = DatabaseMasterKeyPolicy.unwrapVersionedWithSecretKey(secretKey, envelopeBytes)
    try {
        check(SecretMemory.constantTimeEquals(verifiedKey, expectedRawKey)) {
            "Envelope verification failed: unwrapped key mismatch."
        }
    } finally {
        SecretMemory.zeroize(verifiedKey)
    }
}

private fun resolveCurrentWrappingKeyVersionOrDefault(envelopeFile: File): Int {
    if (!envelopeFile.exists()) return DatabaseMasterKeyPolicy.INITIAL_WRAPPING_KEY_VERSION
    return runCatching {
        DatabaseMasterKeyPolicy.inspectEnvelopeWrappingKeyVersion(envelopeFile.readBytes())
    }.getOrDefault(DatabaseMasterKeyPolicy.INITIAL_WRAPPING_KEY_VERSION)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SecurityModule {
    @Binds
    @Singleton
    abstract fun bindDatabaseKeyProvider(impl: KeystoreDatabaseKeyManager): DatabaseKeyProvider

    @Binds
    @Singleton
    abstract fun bindBackupCredentialStore(impl: KeystoreBackupCredentialStore): BackupCredentialStore

    @Binds
    @Singleton
    abstract fun bindVaultPinStore(impl: KeystoreVaultPinStore): VaultPinStore

    @Binds
    @Singleton
    abstract fun bindFinancePinStore(impl: KeystoreFinancePinStore): FinancePinStore

    @Binds
    @Singleton
    abstract fun bindLauncherAliasPreferencesStore(impl: KeystoreLauncherAliasPreferencesStore): LauncherAliasPreferencesStore

    @Binds
    @Singleton
    abstract fun bindVaultBiometricAuthenticator(impl: AndroidXVaultBiometricAuthenticator): VaultBiometricAuthenticator

    companion object {
        @Provides
        @Singleton
        fun provideTinkStreamingAttachmentCrypto(
            @ApplicationContext context: Context,
        ): TinkStreamingAttachmentCrypto {
            val wrapper: MasterKeyWrapper =
                if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
                    EphemeralAesGcmKeyWrapper()
                } else {
                    AndroidKeystoreMasterKeyWrapper(KeystoreMasterKeyPolicy.TINK_KEYSET_WRAPPER_ALIAS)
                }
            return TinkStreamingAttachmentCrypto(
                appFilesDir = context.filesDir,
                keyWrapper = wrapper,
            )
        }
    }
}
