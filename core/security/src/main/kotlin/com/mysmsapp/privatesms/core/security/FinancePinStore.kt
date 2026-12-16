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
 * Policy invariants for wrapping the Tink AEAD keyset that encrypts the Finance Passbook PIN
 * verifier, lock preference, and throttling metadata at rest.
 *
 * `userAuthenticationRequired` MUST remain `false` so biometric enrollment changes never
 * trigger `KeyPermanentlyInvalidatedException`.
 */
data class FinancePinKeyPolicy(
    val keystoreAlias: String = FINANCE_WRAPPING_ALIAS,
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
            domainLabel = "Finance PIN wrapping key",
        )
    }

    companion object {
        const val FINANCE_WRAPPING_ALIAS = "privatesms_finance_pin_wrapping_key_v1"
    }
}

@Serializable
data class FinancePinRecord(
    val financeLockEnabled: Boolean = false,
    val saltBase64: String? = null,
    val pinHashBase64: String? = null,
    val pbkdf2Iterations: Int = FinanceAuthSessionManager.DEFAULT_PBKDF2_ITERATIONS,
    val failedAttempts: Int = 0,
    val throttledUntilMillis: Long = 0L,
) {
    val isPinConfigured: Boolean
        get() = !saltBase64.isNullOrBlank() && !pinHashBase64.isNullOrBlank()
}

interface FinancePinStore {
    val policy: FinancePinKeyPolicy

    fun read(): FinancePinRecord

    fun write(record: FinancePinRecord)

    fun clear()
}

class InMemoryFinancePinStore(
    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy(),
) : FinancePinStore {
    private val lock = Any()
    private var current: FinancePinRecord = FinancePinRecord()

    override fun read(): FinancePinRecord = synchronized(lock) { current }

    override fun write(record: FinancePinRecord) =
        synchronized(lock) {
            current = record
        }

    override fun clear() =
        synchronized(lock) {
            current = FinancePinRecord()
        }
}

/**
 * Encrypts the Finance Passbook lock preference, salted PBKDF2-HMAC-SHA256 PIN verifier, and
 * exponential throttling state using a Tink `AES256_GCM` [Aead] keyset wrapped by an Android
 * Keystore AES-256-GCM key (`setUserAuthenticationRequired(false)` with StrongBox fallback)
 * in `context.noBackupFilesDir`.
 */
@Singleton
class KeystoreFinancePinStore(
    private val noBackupDir: File,
    private val wrappingKeyProvider: () -> SecretKey,
    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy(),
) : FinancePinStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        noBackupDir = context.noBackupFilesDir,
        wrappingKeyProvider = {
            val defaultPolicy = FinancePinKeyPolicy()
            KeystoreAesGcmHelper.getOrCreateWrappingKey(
                alias = defaultPolicy.keystoreAlias,
                keySizeBits = defaultPolicy.keySizeBits,
                preferStrongBoxWhenAvailable = defaultPolicy.preferStrongBoxWhenAvailable,
                context = context,
            )
        },
        policy = FinancePinKeyPolicy(),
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

    override fun read(): FinancePinRecord =
        synchronized(lock) {
            val file = stateFile()
            if (!file.exists()) {
                return FinancePinRecord()
            }
            val aead = keysetStore.getOrCreateAead()
            val plaintext = aead.decrypt(file.readBytes(), FINANCE_PIN_AAD)
            return try {
                json.decodeFromString<FinancePinRecord>(
                    String(plaintext, StandardCharsets.UTF_8),
                )
            } finally {
                SecretMemory.zeroize(plaintext)
            }
        }

    override fun write(record: FinancePinRecord) =
        synchronized(lock) {
            val aead = keysetStore.getOrCreateAead()
            val plaintext = json.encodeToString(record).toByteArray(StandardCharsets.UTF_8)
            val ciphertext =
                try {
                    aead.encrypt(plaintext, FINANCE_PIN_AAD)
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
        const val WRAPPED_KEYSET_FILE_NAME = "finance_pin_keyset.enc"
        const val ENCRYPTED_STATE_FILE_NAME = "finance_pin_state.enc"
        private val FINANCE_PIN_AAD = "privatesms_finance_pin_state_v1".toByteArray(StandardCharsets.UTF_8)
    }
}
