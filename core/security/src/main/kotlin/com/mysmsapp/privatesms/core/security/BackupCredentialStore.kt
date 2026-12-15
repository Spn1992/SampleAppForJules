package com.mysmsapp.privatesms.core.security

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton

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
        validateNonBiometricAesGcmPolicy(
            userAuthenticationRequired = userAuthenticationRequired,
            keySizeBits = keySizeBits,
            gcmTagLengthBits = gcmTagLengthBits,
            domainLabel = "Backup credential wrapping key",
        )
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

data class DriveOAuthTokenSnapshot(
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val expiresAtEpochMs: Long? = null,
)

@Serializable
data class PendingDriveOAuthRequestSnapshot(
    val state: String,
    val codeVerifier: String,
    val redirectUri: String,
    val scopeModeName: String,
    val createdAtEpochMs: Long,
) {
    override fun toString(): String =
        "PendingDriveOAuthRequestSnapshot(scopeModeName=$scopeModeName, createdAtEpochMs=$createdAtEpochMs, REDACTED)"
}

@Suppress("TooManyFunctions")
interface BackupCredentialStore {
    val policy: BackupCredentialKeyPolicy

    fun getPassphraseChars(): CharArray?

    fun setPassphraseChars(passphrase: CharArray)

    fun getPrintableRecoveryKey(): String?

    fun setPrintableRecoveryKey(recoveryKey: String)

    fun getDriveAccessToken(): String?

    fun setDriveAccessToken(token: String?)

    fun getDriveOAuthTokens(): DriveOAuthTokenSnapshot =
        DriveOAuthTokenSnapshot(
            accessToken = getDriveAccessToken(),
        )

    fun setDriveOAuthTokens(
        accessToken: String?,
        refreshToken: String?,
        expiresAtEpochMs: Long?,
    ) {
        setDriveAccessToken(accessToken)
    }

    fun getPendingDriveOAuthRequest(): PendingDriveOAuthRequestSnapshot? = null

    fun setPendingDriveOAuthRequest(request: PendingDriveOAuthRequestSnapshot?) {}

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
    val pendingDriveOAuthRequest: PendingDriveOAuthRequestSnapshot? = null,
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
            val defaultPolicy = BackupCredentialKeyPolicy()
            KeystoreAesGcmHelper.getOrCreateWrappingKey(
                alias = defaultPolicy.keystoreAlias,
                keySizeBits = defaultPolicy.keySizeBits,
                preferStrongBoxWhenAvailable = defaultPolicy.preferStrongBoxWhenAvailable,
                context = context,
            )
        },
        policy = BackupCredentialKeyPolicy(),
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
            onCorruptedKeyset = { quarantineCorruptedFiles(includeKeyset = true) },
        )
    private val recoveredFromCorruption = AtomicBoolean(false)

    override fun consumeCredentialRecoverySignal(): Boolean = recoveredFromCorruption.getAndSet(false)

    override fun getPassphraseChars(): CharArray? =
        synchronized(lock) {
            readPayload().passphrase?.toCharArray()
        }

    override fun setPassphraseChars(passphrase: CharArray) =
        synchronized(lock) {
            val current = readPayload()
            writePayload(current.copy(passphrase = String(passphrase)))
        }

    override fun getPrintableRecoveryKey(): String? =
        synchronized(lock) {
            readPayload().printableRecoveryKey
        }

    override fun setPrintableRecoveryKey(recoveryKey: String) =
        synchronized(lock) {
            val current = readPayload()
            writePayload(current.copy(printableRecoveryKey = recoveryKey))
        }

    override fun getDriveAccessToken(): String? =
        synchronized(lock) {
            readPayload().driveAccessToken
        }

    override fun setDriveAccessToken(token: String?) =
        synchronized(lock) {
            val current = readPayload()
            writePayload(current.copy(driveAccessToken = token))
        }

    override fun getDriveOAuthTokens(): DriveOAuthTokenSnapshot =
        synchronized(lock) {
            val payload = readPayload()
            DriveOAuthTokenSnapshot(
                accessToken = payload.driveAccessToken,
                refreshToken = payload.driveRefreshToken,
                expiresAtEpochMs = payload.driveAccessTokenExpiresAtEpochMs,
            )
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

    override fun getPendingDriveOAuthRequest(): PendingDriveOAuthRequestSnapshot? =
        synchronized(lock) {
            readPayload().pendingDriveOAuthRequest
        }

    override fun setPendingDriveOAuthRequest(request: PendingDriveOAuthRequestSnapshot?) =
        synchronized(lock) {
            val current = readPayload()
            writePayload(current.copy(pendingDriveOAuthRequest = request))
        }

    override fun migrateIfAbsent(snapshot: BackupCredentialsSnapshot) =
        synchronized(lock) {
            if (snapshot.passphrase == null &&
                snapshot.printableRecoveryKey == null &&
                snapshot.driveAccessToken == null
            ) {
                return
            }
            val current = readPayload()
            val merged =
                current.copy(
                    passphrase = current.passphrase ?: snapshot.passphrase,
                    printableRecoveryKey = current.printableRecoveryKey ?: snapshot.printableRecoveryKey,
                    driveAccessToken = current.driveAccessToken ?: snapshot.driveAccessToken,
                )
            if (merged != current || !secretsFile().exists()) {
                writePayload(merged)
            }
        }

    private fun readPayload(): EncryptedBackupCredentialsPayload {
        val aead = keysetStore.getOrCreateAead()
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
                SecretMemory.zeroize(plaintext)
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
        keysetStore.invalidateCache()
        val timestamp = System.currentTimeMillis()
        if (includeKeyset) {
            quarantineFile(File(noBackupDir, WRAPPED_KEYSET_FILE_NAME), timestamp)
        }
        quarantineFile(secretsFile(), timestamp)
        recoveredFromCorruption.set(true)
    }

    private fun quarantineFile(
        file: File,
        timestamp: Long,
    ) {
        if (!file.exists()) return
        val quarantined = File(file.parentFile, "${file.name}.corrupt.$timestamp")
        if (!file.renameTo(quarantined)) {
            file.delete()
        }
    }

    private fun writePayload(payload: EncryptedBackupCredentialsPayload) {
        val aead = keysetStore.getOrCreateAead()
        val plaintext = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
        val ciphertext =
            try {
                aead.encrypt(plaintext, CREDENTIALS_AAD)
            } finally {
                SecretMemory.zeroize(plaintext)
            }
        writeBytesAtomically(secretsFile(), ciphertext)
    }

    private fun secretsFile(): File = File(noBackupDir, ENCRYPTED_SECRETS_FILE_NAME)

    companion object {
        const val WRAPPED_KEYSET_FILE_NAME = "backup_credentials_keyset.enc"
        const val ENCRYPTED_SECRETS_FILE_NAME = "backup_credentials_secrets.enc"
        private val CREDENTIALS_AAD = "privatesms_backup_credentials_v1".toByteArray(StandardCharsets.UTF_8)
    }
}
