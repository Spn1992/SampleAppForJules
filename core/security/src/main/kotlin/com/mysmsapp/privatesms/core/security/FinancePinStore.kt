package com.mysmsapp.privatesms.core.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.google.crypto.tink.Aead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.PredefinedAeadParameters
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.KeyGenerator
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
        require(!userAuthenticationRequired) {
            "Finance PIN wrapping key MUST NOT require user authentication so biometric changes never invalidate storage."
        }
        require(keySizeBits == 256) {
            "Finance PIN wrapping key requires 256-bit AES-GCM."
        }
        require(gcmTagLengthBits == 128) {
            "AES-GCM authentication tag must be 128 bits."
        }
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
            getOrCreateAndroidKeystoreWrappingKey(
                context = context,
                policy = FinancePinKeyPolicy(),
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

    @Volatile
    private var cachedAead: Aead? = null

    override fun read(): FinancePinRecord =
        synchronized(lock) {
            val file = stateFile()
            if (!file.exists()) {
                return FinancePinRecord()
            }
            val aead = getOrCreateAead()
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
            val aead = getOrCreateAead()
            val plaintext = json.encodeToString(record).toByteArray(StandardCharsets.UTF_8)
            val ciphertext =
                try {
                    aead.encrypt(plaintext, FINANCE_PIN_AAD)
                } finally {
                    SecretMemory.zeroize(plaintext)
                }
            writeAtomically(stateFile(), ciphertext)
        }

    override fun clear() {
        synchronized(lock) {
            stateFile().delete()
        }
    }

    private fun getOrCreateAead(): Aead {
        cachedAead?.let { return it }
        TinkInitializer.ensureRegistered()
        val wrappingKey = wrappingKeyProvider()
        val keysetFile = File(noBackupDir, WRAPPED_KEYSET_FILE_NAME)

        val handle =
            if (keysetFile.exists()) {
                val serializedKeyset =
                    DatabaseMasterKeyPolicy.unwrapWithSecretKey(
                        secretKey = wrappingKey,
                        envelope = keysetFile.readBytes(),
                    )
                try {
                    TinkProtoKeysetFormat.parseKeyset(serializedKeyset, InsecureSecretKeyAccess.get())
                } finally {
                    SecretMemory.zeroize(serializedKeyset)
                }
            } else {
                val freshHandle =
                    KeysetHandle
                        .newBuilder()
                        .addEntry(
                            KeysetHandle
                                .generateEntryFromParameters(PredefinedAeadParameters.AES256_GCM)
                                .withRandomId()
                                .makePrimary(),
                        ).build()
                val serializedKeyset =
                    TinkProtoKeysetFormat.serializeKeyset(
                        freshHandle,
                        InsecureSecretKeyAccess.get(),
                    )
                try {
                    val wrapped = DatabaseMasterKeyPolicy.wrapWithSecretKey(wrappingKey, serializedKeyset)
                    writeAtomically(keysetFile, wrapped)
                } finally {
                    SecretMemory.zeroize(serializedKeyset)
                }
                freshHandle
            }

        return handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java).also {
            cachedAead = it
        }
    }

    private fun stateFile(): File = File(noBackupDir, ENCRYPTED_STATE_FILE_NAME)

    private fun writeAtomically(
        target: File,
        bytes: ByteArray,
    ) {
        target.parentFile?.mkdirs()
        val tmpFile = File(target.parentFile, "${target.name}.tmp")
        tmpFile.writeBytes(bytes)
        if (!tmpFile.renameTo(target)) {
            target.writeBytes(bytes)
            tmpFile.delete()
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val WRAPPED_KEYSET_FILE_NAME = "finance_pin_keyset.enc"
        const val ENCRYPTED_STATE_FILE_NAME = "finance_pin_state.enc"
        private val FINANCE_PIN_AAD = "privatesms_finance_pin_state_v1".toByteArray(StandardCharsets.UTF_8)

        private fun getOrCreateAndroidKeystoreWrappingKey(
            context: Context,
            policy: FinancePinKeyPolicy,
        ): SecretKey {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(policy.keystoreAlias, null) as? SecretKey
            if (existing != null) {
                return existing
            }

            val canTryStrongBox =
                policy.preferStrongBoxWhenAvailable &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

            if (canTryStrongBox) {
                runCatching { return generateWrappingKey(policy, strongBoxBacked = true) }
            }
            return generateWrappingKey(policy, strongBoxBacked = false)
        }

        private fun generateWrappingKey(
            policy: FinancePinKeyPolicy,
            strongBoxBacked: Boolean,
        ): SecretKey {
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val specBuilder =
                KeyGenParameterSpec
                    .Builder(
                        policy.keystoreAlias,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(policy.keySizeBits)
                    // CRITICAL: Never require user auth so biometric enrollment changes never trigger
                    // KeyPermanentlyInvalidatedException.
                    .setUserAuthenticationRequired(false)

            if (strongBoxBacked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                specBuilder.setIsStrongBoxBacked(true)
            }

            keyGenerator.init(specBuilder.build())
            return keyGenerator.generateKey()
        }
    }
}
