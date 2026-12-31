package com.mysmsapp.privatesms.core.security

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import java.io.File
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
    val backgroundGraceTimeoutMillis: Long = VaultAuthSessionManager.DEFAULT_BACKGROUND_GRACE_TIMEOUT_MILLIS,
    val unacknowledgedFailedAttempts: Int = 0,
    val intrusionAuditEntries: List<PinIntrusionAuditEntry> = emptyList(),
    val hideVaultEntryPoints: Boolean = false,
    val decoySaltBase64: String? = null,
    val decoyPinHashBase64: String? = null,
    val decoyPbkdf2Iterations: Int = VaultAuthSessionManager.DEFAULT_PBKDF2_ITERATIONS,
    val biometricUnlockEnabled: Boolean = true,
) {
    val isPinConfigured: Boolean
        get() = !saltBase64.isNullOrBlank() && !pinHashBase64.isNullOrBlank()

    val isDecoyPinConfigured: Boolean
        get() = !decoySaltBase64.isNullOrBlank() && !decoyPinHashBase64.isNullOrBlank()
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
class KeystoreVaultPinStore private constructor(
    private val noBackupDirProvider: () -> File,
    private val wrappingKeyProvider: () -> SecretKey,
    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy(),
) : VaultPinStore {
    constructor(
        noBackupDir: File,
        wrappingKeyProvider: () -> SecretKey,
        policy: VaultPinKeyPolicy = VaultPinKeyPolicy(),
    ) : this(
        noBackupDirProvider = { noBackupDir },
        wrappingKeyProvider = wrappingKeyProvider,
        policy = policy,
    )

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        noBackupDirProvider = { context.noBackupFilesDir },
        wrappingKeyProvider =
            VaultPinKeyPolicy().let { defaultPolicy ->
                keystoreWrappingKeyProvider(
                    context = context,
                    alias = defaultPolicy.keystoreAlias,
                    keySizeBits = defaultPolicy.keySizeBits,
                    preferStrongBoxWhenAvailable = defaultPolicy.preferStrongBoxWhenAvailable,
                )
            },
        policy = VaultPinKeyPolicy(),
    )

    private val encryptedStore by lazy {
        val noBackupDir = noBackupDirProvider()
        EncryptedJsonFileStore(
            keysetFile = File(noBackupDir, WRAPPED_KEYSET_FILE_NAME),
            stateFile = File(noBackupDir, ENCRYPTED_STATE_FILE_NAME),
            wrappingKeyProvider = wrappingKeyProvider,
            serializer = VaultPinRecord.serializer(),
            aad = VAULT_PIN_AAD,
            defaultValue = { VaultPinRecord() },
        )
    }

    override fun read(): VaultPinRecord = encryptedStore.read()

    override fun write(record: VaultPinRecord) = encryptedStore.write(record)

    override fun clear() = encryptedStore.clear(deleteKeyset = true)

    companion object {
        const val WRAPPED_KEYSET_FILE_NAME = "vault_pin_keyset.enc"
        const val ENCRYPTED_STATE_FILE_NAME = "vault_pin_state.enc"
        private val VAULT_PIN_AAD = "privatesms_vault_pin_state_v1".toByteArray(Charsets.UTF_8)
    }
}
