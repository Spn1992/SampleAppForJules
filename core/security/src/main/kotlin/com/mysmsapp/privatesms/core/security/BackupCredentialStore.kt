package com.mysmsapp.privatesms.core.security

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.charset.StandardCharsets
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

    fun clearAll() {}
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
class KeystoreBackupCredentialStore private constructor(
    private val noBackupDirProvider: () -> File,
    private val wrappingKeyProvider: () -> SecretKey,
    override val policy: BackupCredentialKeyPolicy = BackupCredentialKeyPolicy(),
) : BackupCredentialStore {
    constructor(
        noBackupDir: File,
        wrappingKeyProvider: () -> SecretKey,
        policy: BackupCredentialKeyPolicy = BackupCredentialKeyPolicy(),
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
            BackupCredentialKeyPolicy().let { defaultPolicy ->
                keystoreWrappingKeyProvider(
                    context = context,
                    alias = defaultPolicy.keystoreAlias,
                    keySizeBits = defaultPolicy.keySizeBits,
                    preferStrongBoxWhenAvailable = defaultPolicy.preferStrongBoxWhenAvailable,
                )
            },
        policy = BackupCredentialKeyPolicy(),
    )

    private val encryptedStore by lazy {
        val noBackupDir = noBackupDirProvider()
        EncryptedJsonFileStore(
            keysetFile = File(noBackupDir, WRAPPED_KEYSET_FILE_NAME),
            stateFile = File(noBackupDir, ENCRYPTED_SECRETS_FILE_NAME),
            wrappingKeyProvider = wrappingKeyProvider,
            serializer = EncryptedBackupCredentialsPayload.serializer(),
            aad = CREDENTIALS_AAD,
            defaultValue = { EncryptedBackupCredentialsPayload() },
            recoverOnCorruption = true,
        )
    }

    override fun consumeCredentialRecoverySignal(): Boolean = encryptedStore.consumeRecoverySignal()

    override fun clearAll() {
        encryptedStore.clear(deleteKeyset = true)
    }

    override fun getPassphraseChars(): CharArray? = encryptedStore.read().passphrase?.toCharArray()

    override fun setPassphraseChars(passphrase: CharArray) =
        encryptedStore.update { current ->
            current.copy(passphrase = String(passphrase))
        }

    override fun getPrintableRecoveryKey(): String? = encryptedStore.read().printableRecoveryKey

    override fun setPrintableRecoveryKey(recoveryKey: String) =
        encryptedStore.update { current ->
            current.copy(printableRecoveryKey = recoveryKey)
        }

    override fun getDriveAccessToken(): String? = encryptedStore.read().driveAccessToken

    override fun setDriveAccessToken(token: String?) =
        encryptedStore.update { current ->
            current.copy(driveAccessToken = token)
        }

    override fun getDriveOAuthTokens(): DriveOAuthTokenSnapshot {
        val payload = encryptedStore.read()
        return DriveOAuthTokenSnapshot(
            accessToken = payload.driveAccessToken,
            refreshToken = payload.driveRefreshToken,
            expiresAtEpochMs = payload.driveAccessTokenExpiresAtEpochMs,
        )
    }

    override fun setDriveOAuthTokens(
        accessToken: String?,
        refreshToken: String?,
        expiresAtEpochMs: Long?,
    ) = encryptedStore.update { current ->
        current.copy(
            driveAccessToken = accessToken,
            driveRefreshToken = refreshToken,
            driveAccessTokenExpiresAtEpochMs = expiresAtEpochMs,
        )
    }

    override fun getPendingDriveOAuthRequest(): PendingDriveOAuthRequestSnapshot? = encryptedStore.read().pendingDriveOAuthRequest

    override fun setPendingDriveOAuthRequest(request: PendingDriveOAuthRequestSnapshot?) =
        encryptedStore.update { current ->
            current.copy(pendingDriveOAuthRequest = request)
        }

    override fun migrateIfAbsent(snapshot: BackupCredentialsSnapshot) {
        if (snapshot.passphrase == null &&
            snapshot.printableRecoveryKey == null &&
            snapshot.driveAccessToken == null
        ) {
            return
        }
        encryptedStore.updateIfChanged(writeIfMissing = true) { current ->
            current.copy(
                passphrase = current.passphrase ?: snapshot.passphrase,
                printableRecoveryKey = current.printableRecoveryKey ?: snapshot.printableRecoveryKey,
                driveAccessToken = current.driveAccessToken ?: snapshot.driveAccessToken,
            )
        }
    }

    companion object {
        const val WRAPPED_KEYSET_FILE_NAME = "backup_credentials_keyset.enc"
        const val ENCRYPTED_SECRETS_FILE_NAME = "backup_credentials_secrets.enc"
        private val CREDENTIALS_AAD = "privatesms_backup_credentials_v1".toByteArray(StandardCharsets.UTF_8)
    }
}
