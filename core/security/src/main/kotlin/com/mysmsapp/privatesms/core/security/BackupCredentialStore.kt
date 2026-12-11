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
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Policy invariants for wrapping the Tink AEAD keyset that encrypts backup credentials at rest.
 *
 * Mirrors [DatabaseMasterKeyPolicy]:
 * `userAuthenticationRequired` MUST remain `false` so unattended background `WorkManager` jobs
 * succeed and biometric enrollment changes never trigger `KeyPermanentlyInvalidatedException`.
 */
data class BackupCredentialKeyPolicy(
    val keystoreAlias: String = DEFAULT_KEYSTORE_ALIAS,
    val keySizeBits: Int = 256,
    val gcmTagLengthBits: Int = 128,
    val userAuthenticationRequired: Boolean = false,
    val preferStrongBoxWhenAvailable: Boolean = true,
) {
    init {
        require(!userAuthenticationRequired) {
            "Backup credential wrapping key MUST NOT require user authentication so WorkManager runs unattended."
        }
        require(keySizeBits == 256) {
            "Backup credential wrapping key requires 256-bit AES-GCM."
        }
        require(gcmTagLengthBits == 128) {
            "AES-GCM authentication tag must be 128 bits."
        }
    }

    companion object {
        const val DEFAULT_KEYSTORE_ALIAS = "privatesms_backup_credentials_wrapping_key_v1"
    }
}

data class BackupCredentialsSnapshot(
    val passphrase: String? = null,
    val printableRecoveryKey: String? = null,
    val driveAccessToken: String? = null,
)

interface BackupCredentialStore {
    val policy: BackupCredentialKeyPolicy
    fun getPassphraseChars(): CharArray?
    fun setPassphraseChars(passphrase: CharArray)
    fun getPrintableRecoveryKey(): String?
    fun setPrintableRecoveryKey(recoveryKey: String)
    fun getDriveAccessToken(): String?
    fun setDriveAccessToken(token: String?)
    fun getDriveRefreshToken(): String? = null
    fun setDriveRefreshToken(token: String?) {}
    fun getDriveAccessTokenExpiresAtEpochMs(): Long? = null
    fun setDriveAccessTokenExpiresAtEpochMs(expiresAtEpochMs: Long?) {}
    fun setDriveOAuthTokens(
        accessToken: String?,
        refreshToken: String?,
        expiresAtEpochMs: Long?,
    ) {
        setDriveAccessToken(accessToken)
        setDriveRefreshToken(refreshToken)
        setDriveAccessTokenExpiresAtEpochMs(expiresAtEpochMs)
    }
    fun migrateIfAbsent(snapshot: BackupCredentialsSnapshot)
    fun consumeCredentialRecoverySignal(): Boolean = false
}

@Serializable
private data class EncryptedBackupCredentialsPayload(
    val passphrase: String? = null,
    val printableRecoveryKey: String? = null,
    val driveAccessToken: String? = null,
    val driveRefreshToken: String? = null,
    val driveAccessTokenExpiresAtEpochMs: Long? = null,
)

/**
 * Encrypts backup credentials (passphrase, printable recovery key, optional Drive OAuth token)
 * using a Tink `AES256_GCM` [Aead] keyset wrapped by an Android Keystore AES-256-GCM key
 * (`setUserAuthenticationRequired(false)` with StrongBox fallback) and persisted in
 * `context.noBackupFilesDir`.
 */
@Singleton
class KeystoreBackupCredentialStore(
    private val noBackupDir: File,
    private val wrappingKeyProvider: () -> SecretKey,
    override val policy: BackupCredentialKeyPolicy = BackupCredentialKeyPolicy(),
) : BackupCredentialStore {

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        noBackupDir = context.noBackupFilesDir,
        wrappingKeyProvider = {
            getOrCreateAndroidKeystoreWrappingKey(
                context = context,
                policy = BackupCredentialKeyPolicy(),
            )
        },
        policy = BackupCredentialKeyPolicy(),
    )

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cachedAead: Aead? = null
    private val recoveredFromCorruption = AtomicBoolean(false)

    override fun consumeCredentialRecoverySignal(): Boolean =
        recoveredFromCorruption.getAndSet(false)

    override fun getPassphraseChars(): CharArray? = synchronized(lock) {
        readPayload().passphrase?.toCharArray()
    }

    override fun setPassphraseChars(passphrase: CharArray) = synchronized(lock) {
        val current = readPayload()
        writePayload(current.copy(passphrase = String(passphrase)))
    }

    override fun getPrintableRecoveryKey(): String? = synchronized(lock) {
        readPayload().printableRecoveryKey
    }

    override fun setPrintableRecoveryKey(recoveryKey: String) = synchronized(lock) {
        val current = readPayload()
        writePayload(current.copy(printableRecoveryKey = recoveryKey))
    }

    override fun getDriveAccessToken(): String? = synchronized(lock) {
        readPayload().driveAccessToken
    }

    override fun setDriveAccessToken(token: String?) = synchronized(lock) {
        val current = readPayload()
        writePayload(current.copy(driveAccessToken = token))
    }

    override fun getDriveRefreshToken(): String? = synchronized(lock) {
        readPayload().driveRefreshToken
    }

    override fun setDriveRefreshToken(token: String?) = synchronized(lock) {
        val current = readPayload()
        writePayload(current.copy(driveRefreshToken = token))
    }

    override fun getDriveAccessTokenExpiresAtEpochMs(): Long? = synchronized(lock) {
        readPayload().driveAccessTokenExpiresAtEpochMs
    }

    override fun setDriveAccessTokenExpiresAtEpochMs(expiresAtEpochMs: Long?) = synchronized(lock) {
        val current = readPayload()
        writePayload(current.copy(driveAccessTokenExpiresAtEpochMs = expiresAtEpochMs))
    }

    override fun setDriveOAuthTokens(
        accessToken: String?,
        refreshToken: String?,
        expiresAtEpochMs: Long?,
    ) = synchronized(lock) {
        val current = readPayload()
        writePayload(
            current.copy(
                driveAccessToken = accessToken,
                driveRefreshToken = refreshToken,
                driveAccessTokenExpiresAtEpochMs = expiresAtEpochMs,
            ),
        )
    }

    override fun migrateIfAbsent(snapshot: BackupCredentialsSnapshot) = synchronized(lock) {
        if (snapshot.passphrase == null &&
            snapshot.printableRecoveryKey == null &&
            snapshot.driveAccessToken == null
        ) {
            return
        }
        val current = readPayload()
        val merged = current.copy(
            passphrase = current.passphrase ?: snapshot.passphrase,
            printableRecoveryKey = current.printableRecoveryKey ?: snapshot.printableRecoveryKey,
            driveAccessToken = current.driveAccessToken ?: snapshot.driveAccessToken,
        )
        if (merged != current || !secretsFile().exists()) {
            writePayload(merged)
        }
    }

    private fun getOrCreateAead(): Aead {
        cachedAead?.let { return it }
        TinkInitializer.ensureRegistered()
        val wrappingKey = wrappingKeyProvider()
        val keysetFile = File(noBackupDir, WRAPPED_KEYSET_FILE_NAME)

        val handle = if (keysetFile.exists()) {
            try {
                val serializedKeyset = DatabaseMasterKeyPolicy.unwrapWithSecretKey(
                    secretKey = wrappingKey,
                    envelope = keysetFile.readBytes(),
                )
                try {
                    TinkProtoKeysetFormat.parseKeyset(serializedKeyset, InsecureSecretKeyAccess.get())
                } finally {
                    serializedKeyset.fill(0)
                }
            } catch (_: GeneralSecurityException) {
                quarantineCorruptedFiles(includeKeyset = true)
                generateAndPersistFreshKeyset(wrappingKey, keysetFile)
            } catch (_: IOException) {
                quarantineCorruptedFiles(includeKeyset = true)
                generateAndPersistFreshKeyset(wrappingKey, keysetFile)
            } catch (_: IllegalArgumentException) {
                quarantineCorruptedFiles(includeKeyset = true)
                generateAndPersistFreshKeyset(wrappingKey, keysetFile)
            }
        } else {
            generateAndPersistFreshKeyset(wrappingKey, keysetFile)
        }

        val aead = try {
            handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        } catch (_: GeneralSecurityException) {
            quarantineCorruptedFiles(includeKeyset = true)
            generateAndPersistFreshKeyset(wrappingKey, keysetFile)
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }
        cachedAead = aead
        return aead
    }

    private fun generateAndPersistFreshKeyset(
        wrappingKey: SecretKey,
        keysetFile: File,
    ): KeysetHandle {
        val freshHandle = KeysetHandle.newBuilder()
            .addEntry(
                KeysetHandle.generateEntryFromParameters(PredefinedAeadParameters.AES256_GCM)
                    .withRandomId()
                    .makePrimary(),
            )
            .build()
        val serializedKeyset = TinkProtoKeysetFormat.serializeKeyset(
            freshHandle,
            InsecureSecretKeyAccess.get(),
        )
        try {
            val wrapped = DatabaseMasterKeyPolicy.wrapWithSecretKey(wrappingKey, serializedKeyset)
            writeAtomically(keysetFile, wrapped)
        } finally {
            serializedKeyset.fill(0)
        }
        return freshHandle
    }

    private fun readPayload(): EncryptedBackupCredentialsPayload {
        val aead = getOrCreateAead()
        val file = secretsFile()
        if (!file.exists()) {
            return EncryptedBackupCredentialsPayload()
        }
        return try {
            val plaintext = aead.decrypt(file.readBytes(), CREDENTIALS_AAD)
            try {
                json.decodeFromString<EncryptedBackupCredentialsPayload>(
                    String(plaintext, StandardCharsets.UTF_8),
                )
            } finally {
                plaintext.fill(0)
            }
        } catch (_: GeneralSecurityException) {
            quarantineCorruptedFiles(includeKeyset = false)
            EncryptedBackupCredentialsPayload()
        } catch (_: IOException) {
            quarantineCorruptedFiles(includeKeyset = false)
            EncryptedBackupCredentialsPayload()
        } catch (_: SerializationException) {
            quarantineCorruptedFiles(includeKeyset = false)
            EncryptedBackupCredentialsPayload()
        } catch (_: IllegalArgumentException) {
            quarantineCorruptedFiles(includeKeyset = false)
            EncryptedBackupCredentialsPayload()
        }
    }

    private fun quarantineCorruptedFiles(includeKeyset: Boolean) {
        cachedAead = null
        val timestamp = System.currentTimeMillis()
        if (includeKeyset) {
            quarantineFile(File(noBackupDir, WRAPPED_KEYSET_FILE_NAME), timestamp)
        }
        quarantineFile(secretsFile(), timestamp)
        recoveredFromCorruption.set(true)
    }

    private fun quarantineFile(file: File, timestamp: Long) {
        if (!file.exists()) return
        val quarantined = File(file.parentFile, "${file.name}.corrupt.$timestamp")
        if (!file.renameTo(quarantined)) {
            file.delete()
        }
    }

    private fun writePayload(payload: EncryptedBackupCredentialsPayload) {
        val aead = getOrCreateAead()
        val plaintext = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
        val ciphertext = try {
            aead.encrypt(plaintext, CREDENTIALS_AAD)
        } finally {
            plaintext.fill(0)
        }
        writeAtomically(secretsFile(), ciphertext)
    }

    private fun secretsFile(): File = File(noBackupDir, ENCRYPTED_SECRETS_FILE_NAME)

    private fun writeAtomically(target: File, bytes: ByteArray) {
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
        const val WRAPPED_KEYSET_FILE_NAME = "backup_credentials_keyset.enc"
        const val ENCRYPTED_SECRETS_FILE_NAME = "backup_credentials_secrets.enc"
        private val CREDENTIALS_AAD = "privatesms_backup_credentials_v1".toByteArray(StandardCharsets.UTF_8)

        private fun getOrCreateAndroidKeystoreWrappingKey(
            context: Context,
            policy: BackupCredentialKeyPolicy,
        ): SecretKey {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(policy.keystoreAlias, null) as? SecretKey
            if (existing != null) {
                return existing
            }

            val canTryStrongBox = policy.preferStrongBoxWhenAvailable &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

            if (canTryStrongBox) {
                runCatching { return generateWrappingKey(policy, strongBoxBacked = true) }
            }
            return generateWrappingKey(policy, strongBoxBacked = false)
        }

        private fun generateWrappingKey(
            policy: BackupCredentialKeyPolicy,
            strongBoxBacked: Boolean,
        ): SecretKey {
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val specBuilder = KeyGenParameterSpec.Builder(
                policy.keystoreAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(policy.keySizeBits)
                // CRITICAL: Never require user auth so unattended WorkManager backups succeed
                // and biometric enrollment changes never trigger KeyPermanentlyInvalidatedException.
                .setUserAuthenticationRequired(false)

            if (strongBoxBacked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                specBuilder.setIsStrongBoxBacked(true)
            }

            keyGenerator.init(specBuilder.build())
            return keyGenerator.generateKey()
        }
    }
}
