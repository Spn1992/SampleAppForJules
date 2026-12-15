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
import java.nio.ByteBuffer
import java.security.SecureRandom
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
        const val DEFAULT_KEYSTORE_ALIAS = "privatesms_sqlcipher_wrapping_key_v1"
        const val RAW_DB_KEY_BYTES = 32
        private const val ENVELOPE_VERSION: Byte = 1

        fun generateRandomDatabaseKey(secureRandom: SecureRandom = SecureRandom()): ByteArray =
            ByteArray(RAW_DB_KEY_BYTES).also(secureRandom::nextBytes)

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
                .put(ENVELOPE_VERSION)
                .put(iv.size.toByte())
                .put(iv)
                .put(ciphertext)
                .array()
        }

        fun unwrapWithSecretKey(
            secretKey: SecretKey,
            envelope: ByteArray,
        ): ByteArray {
            require(envelope.size > 2 + 12 + 16) { "Encrypted database key envelope is truncated." }
            val buffer = ByteBuffer.wrap(envelope)
            val version = buffer.get()
            require(version == ENVELOPE_VERSION) { "Unsupported key envelope version: $version" }
            val ivSize = buffer.get().toInt() and 0xFF
            require(ivSize in 12..16 && buffer.remaining() > ivSize) { "Invalid AES-GCM IV length: $ivSize" }
            val iv = ByteArray(ivSize).also(buffer::get)
            val ciphertext = ByteArray(buffer.remaining()).also(buffer::get)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            return cipher.doFinal(ciphertext)
        }
    }
}

interface DatabaseKeyProvider {
    val policy: DatabaseMasterKeyPolicy

    fun getOrCreateDatabaseKey(): ByteArray
}

@Singleton
class KeystoreDatabaseKeyManager internal constructor(
    private val noBackupDir: File,
    private val wrappingKeySupplier: () -> SecretKey,
    private val legacyKeyWrapper: MasterKeyWrapper,
) : DatabaseKeyProvider {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        noBackupDir = context.noBackupFilesDir,
        wrappingKeySupplier = {
            val defaultPolicy = DatabaseMasterKeyPolicy()
            KeystoreAesGcmHelper.getOrCreateWrappingKey(
                alias = defaultPolicy.keystoreAlias,
                keySizeBits = defaultPolicy.keySizeBits,
                preferStrongBoxWhenAvailable = defaultPolicy.preferStrongBoxWhenAvailable,
                context = context,
            )
        },
        legacyKeyWrapper = AndroidKeystoreMasterKeyWrapper(),
    )

    override val policy: DatabaseMasterKeyPolicy = DatabaseMasterKeyPolicy()

    private val lock = Any()

    override fun getOrCreateDatabaseKey(): ByteArray =
        synchronized(lock) {
            val wrappingKey = wrappingKeySupplier()
            val envelopeFile = File(noBackupDir, ENVELOPE_FILE_NAME)
            if (envelopeFile.exists()) {
                return DatabaseMasterKeyPolicy.unwrapWithSecretKey(wrappingKey, envelopeFile.readBytes())
            }

            val legacyFile = File(File(noBackupDir, LEGACY_KEY_DIR_NAME), LEGACY_KEY_FILE_NAME)
            val rawDbKey =
                if (legacyFile.exists()) {
                    legacyKeyWrapper.unwrap(legacyFile.readBytes(), LEGACY_ASSOCIATED_DATA)
                } else {
                    DatabaseMasterKeyPolicy.generateRandomDatabaseKey()
                }

            val wrapped = DatabaseMasterKeyPolicy.wrapWithSecretKey(wrappingKey, rawDbKey)
            writeBytesAtomically(envelopeFile, wrapped)
            rawDbKey
        }

    companion object {
        internal const val ENVELOPE_FILE_NAME = "sqlcipher_master_key.enc"
        internal const val LEGACY_KEY_DIR_NAME = "keystore_wrapped"
        internal const val LEGACY_KEY_FILE_NAME = "sqlcipher_db_key_v1.bin"
        private val LEGACY_ASSOCIATED_DATA = "privatesms:sqlcipher:db-key:v1".encodeToByteArray()
    }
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
