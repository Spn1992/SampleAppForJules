package com.mysmsapp.privatesms.core.security

import android.content.Context
import javax.crypto.SecretKey

/**
 * Typed failure classification for SQLCipher database key unwrap, validation, and rotation.
 */
enum class DatabaseKeyFailureReason {
    KEYSTORE_KEY_MISSING,
    AEAD_TAG_MISMATCH,
    ENVELOPE_CORRUPTED,
    KEYSTORE_ERROR,
    IO_ERROR,
}

/**
 * Typed outcome of retrieving, unwrapping, or staging the 256-bit SQLCipher database key.
 *
 * Raw key bytes are intentionally redacted from [toString] so secret material can never
 * leak into logs or exception messages.
 */
sealed interface DatabaseKeyResult {
    class Success(
        val keyBytes: ByteArray,
        val wrappingKeyVersion: Int,
        val wrappingKeyAlias: String,
    ) : DatabaseKeyResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Success) return false
            return wrappingKeyVersion == other.wrappingKeyVersion &&
                wrappingKeyAlias == other.wrappingKeyAlias &&
                SecretMemory.constantTimeEquals(keyBytes, other.keyBytes)
        }

        override fun hashCode(): Int {
            var result = keyBytes.contentHashCode()
            result = 31 * result + wrappingKeyVersion
            result = 31 * result + wrappingKeyAlias.hashCode()
            return result
        }

        override fun toString(): String =
            "DatabaseKeyResult.Success(" +
                "wrappingKeyVersion=$wrappingKeyVersion, " +
                "wrappingKeyAlias=$wrappingKeyAlias, " +
                "keyBytes=[REDACTED])"
    }

    data class Failure(
        val reason: DatabaseKeyFailureReason,
        val wrappingKeyVersion: Int?,
        val wrappingKeyAlias: String?,
        val message: String,
        val cause: Throwable? = null,
    ) : DatabaseKeyResult
}

/**
 * Snapshot of the SQLCipher master key envelope and Android Keystore wrapping key health.
 */
sealed interface DatabaseKeyHealth {
    data class Healthy(
        val wrappingKeyVersion: Int,
        val wrappingKeyAlias: String,
        val hasOrphanedStagingEnvelope: Boolean = false,
    ) : DatabaseKeyHealth

    data object Uninitialized : DatabaseKeyHealth

    data class Corrupted(
        val reason: DatabaseKeyFailureReason,
        val wrappingKeyVersion: Int?,
        val wrappingKeyAlias: String?,
        val message: String,
    ) : DatabaseKeyHealth
}

/**
 * Typed outcome of rotating the Android Keystore wrapping key without changing the
 * underlying 256-bit SQLCipher database key.
 */
sealed interface WrappingKeyRotationResult {
    data class Rotated(
        val previousVersion: Int,
        val newVersion: Int,
        val newAlias: String,
        val previousAliasRetired: Boolean,
    ) : WrappingKeyRotationResult

    data class Failed(
        val reason: DatabaseKeyFailureReason,
        val message: String,
        val cause: Throwable? = null,
    ) : WrappingKeyRotationResult
}

/**
 * Abstraction over Android Keystore wrapping key lifecycle operations so production uses
 * [KeystoreAesGcmHelper] while unit tests can deterministically exercise rotation, missing
 * aliases, and Keystore resets.
 */
internal interface DatabaseWrappingKeyStore {
    fun getKey(alias: String): SecretKey?

    fun getOrCreateKey(policy: DatabaseMasterKeyPolicy): SecretKey

    fun createKey(policy: DatabaseMasterKeyPolicy): SecretKey

    fun deleteKey(alias: String): Boolean
}

internal class AndroidDatabaseWrappingKeyStore(
    private val context: Context?,
) : DatabaseWrappingKeyStore {
    override fun getKey(alias: String): SecretKey? = KeystoreAesGcmHelper.getExistingWrappingKey(alias)

    override fun getOrCreateKey(policy: DatabaseMasterKeyPolicy): SecretKey {
        validateNonBiometricAesGcmPolicy(
            userAuthenticationRequired = policy.userAuthenticationRequired,
            keySizeBits = policy.keySizeBits,
            gcmTagLengthBits = policy.gcmTagLengthBits,
            domainLabel = "SQLCipher master key",
        )
        return KeystoreAesGcmHelper.getOrCreateWrappingKey(
            alias = policy.keystoreAlias,
            keySizeBits = policy.keySizeBits,
            preferStrongBoxWhenAvailable = policy.preferStrongBoxWhenAvailable,
            context = context,
        )
    }

    override fun createKey(policy: DatabaseMasterKeyPolicy): SecretKey {
        validateNonBiometricAesGcmPolicy(
            userAuthenticationRequired = policy.userAuthenticationRequired,
            keySizeBits = policy.keySizeBits,
            gcmTagLengthBits = policy.gcmTagLengthBits,
            domainLabel = "SQLCipher master key",
        )
        return KeystoreAesGcmHelper.createWrappingKey(
            alias = policy.keystoreAlias,
            keySizeBits = policy.keySizeBits,
            preferStrongBoxWhenAvailable = policy.preferStrongBoxWhenAvailable,
            context = context,
        )
    }

    override fun deleteKey(alias: String): Boolean = KeystoreAesGcmHelper.deleteWrappingKey(alias)
}
