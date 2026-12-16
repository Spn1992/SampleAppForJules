package com.mysmsapp.privatesms.core.security

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Policy invariants for wrapping the Tink AEAD keyset that encrypts the Vault PIN verifier
 * and throttling metadata at rest.
 *
 * Mirrors [DatabaseMasterKeyPolicy] and [BackupCredentialKeyPolicy]:
 * `userAuthenticationRequired` MUST remain `false` so biometric enrollment changes never
 * trigger `KeyPermanentlyInvalidatedException`.
 */
data class VaultPinKeyPolicy(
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
            domainLabel = "Vault PIN wrapping key",
        )
    }

    companion object {
        const val DEFAULT_KEYSTORE_ALIAS = "privatesms_vault_pin_wrapping_key_v1"
    }
}

@Serializable
data class VaultPinRecord(
    val saltBase64: String? = null,
    val pinHashBase64: String? = null,
    val pbkdf2Iterations: Int = VaultAuthSessionManager.DEFAULT_PBKDF2_ITERATIONS,
    val failedAttempts: Int = 0,
    val throttledUntilMillis: Long = 0L,
    val appLockEnabled: Boolean = false,
    val inactivityTimeoutMillis: Long = VaultAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
) {
    val isPinConfigured: Boolean
        get() = !saltBase64.isNullOrBlank() && !pinHashBase64.isNullOrBlank()
}

interface VaultPinStore {
    val policy: VaultPinKeyPolicy

    fun read(): VaultPinRecord

    fun write(record: VaultPinRecord)

    fun clear()
}

class InMemoryVaultPinStore(
    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy(),
) : VaultPinStore {
    private val lock = Any()
    private var current: VaultPinRecord = VaultPinRecord()

    override fun read(): VaultPinRecord = synchronized(lock) { current }

    override fun write(record: VaultPinRecord) =
        synchronized(lock) {
            current = record
        }

    override fun clear() =
        synchronized(lock) {
            current = VaultPinRecord()
        }
}

/**
 * Encrypts the salted PBKDF2-HMAC-SHA256 Vault PIN verifier and exponential throttling state
 * using a Tink `AES256_GCM` [Aead] keyset wrapped by an Android Keystore AES-256-GCM key
 * (`setUserAuthenticationRequired(false)` with StrongBox fallback) in `context.noBackupFilesDir`.
 */
@Singleton
class KeystoreVaultPinStore(
    private val noBackupDir: File,
    private val wrappingKeyProvider: () -> SecretKey,
    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy(),
) : VaultPinStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        noBackupDir = context.noBackupFilesDir,
        wrappingKeyProvider = {
            val defaultPolicy = VaultPinKeyPolicy()
            KeystoreAesGcmHelper.getOrCreateWrappingKey(
                alias = defaultPolicy.keystoreAlias,
                keySizeBits = defaultPolicy.keySizeBits,
                preferStrongBoxWhenAvailable = defaultPolicy.preferStrongBoxWhenAvailable,
                context = context,
            )
        },
        policy = VaultPinKeyPolicy(),
    )

    private val lock = Any()
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    private val keysetStore =
        WrappedTinkAeadKeysetStore(
            keysetFile = File(noBackupDir, WRAPPED_KEYSET_FILE_NAME),
            wrappingKeyProvider = wrappingKeyProvider,
        )

    override fun read(): VaultPinRecord =
        synchronized(lock) {
            val file = stateFile()
            if (!file.exists()) {
                return VaultPinRecord()
            }
            val aead = keysetStore.getOrCreateAead()
            val plaintext = aead.decrypt(file.readBytes(), VAULT_PIN_AAD)
            return try {
                json.decodeFromString<VaultPinRecord>(
                    String(plaintext, StandardCharsets.UTF_8),
                )
            } finally {
                SecretMemory.zeroize(plaintext)
            }
        }

    override fun write(record: VaultPinRecord) =
        synchronized(lock) {
            val aead = keysetStore.getOrCreateAead()
            val plaintext = json.encodeToString(record).toByteArray(StandardCharsets.UTF_8)
            val ciphertext =
                try {
                    aead.encrypt(plaintext, VAULT_PIN_AAD)
                } finally {
                    SecretMemory.zeroize(plaintext)
                }
            writeBytesAtomically(stateFile(), ciphertext)
        }

    override fun clear() {
        synchronized(lock) {
            stateFile().delete()
        }
    }

    private fun stateFile(): File = File(noBackupDir, ENCRYPTED_STATE_FILE_NAME)

    companion object {
        const val WRAPPED_KEYSET_FILE_NAME = "vault_pin_keyset.enc"
        const val ENCRYPTED_STATE_FILE_NAME = "vault_pin_state.enc"
        private val VAULT_PIN_AAD = "privatesms_vault_pin_state_v1".toByteArray(StandardCharsets.UTF_8)
    }
}
