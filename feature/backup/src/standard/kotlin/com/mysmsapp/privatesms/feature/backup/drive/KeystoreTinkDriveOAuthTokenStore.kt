package com.mysmsapp.privatesms.feature.backup.drive

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.google.crypto.tink.Aead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.mysmsapp.privatesms.core.security.DatabaseMasterKeyPolicy
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.TinkInitializer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Policy invariants for the Android Keystore key wrapping the Tink `Aead` keyset
 * used to encrypt optional Google Drive OAuth tokens (`standard` flavor only).
 *
 * `userAuthenticationRequired` MUST be `false` so unattended `WorkManager` jobs can
 * mirror `.psmsbak` v2 archives to Google Drive while the device is locked.
 */
data class DriveOAuthKeystorePolicy(
    val keystoreAlias: String = DEFAULT_KEYSTORE_ALIAS,
    val keySizeBits: Int = 256,
    val userAuthenticationRequired: Boolean = false,
    val preferStrongBoxWhenAvailable: Boolean = true,
) {
    init {
        require(!userAuthenticationRequired) {
            "Drive OAuth Keystore key MUST set userAuthenticationRequired = false for unattended WorkManager sync."
        }
        require(keySizeBits == 256) {
            "Drive OAuth Keystore key requires 256-bit AES-GCM."
        }
    }

    companion object {
        const val DEFAULT_KEYSTORE_ALIAS = "privatesms_drive_oauth_aead_key_v1"
    }
}

/**
 * Standard-flavor-only Keystore-backed Tink `Aead` store for optional Google Drive OAuth tokens.
 *
 * Stores:
 * - `drive_oauth_tink_keyset.enc`: Tink `AES256_GCM` keyset wrapped by Android Keystore AES-256-GCM
 *   (`setUserAuthenticationRequired(false)`).
 * - `drive_oauth_token.enc`: OAuth access token encrypted with the Tink `Aead` primitive.
 *
 * Both files live in [Context.getNoBackupFilesDir] and are initialized lazily on first access.
 */
@Singleton
class KeystoreTinkDriveOAuthTokenStore(
    private val noBackupDir: File,
    private val aeadProvider: () -> Aead,
    val policy: DriveOAuthKeystorePolicy = DriveOAuthKeystorePolicy(),
) : DriveOAuthTokenStore {

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        noBackupDir = context.noBackupFilesDir,
        aeadProvider = { createKeystoreBackedTinkAead(context, DriveOAuthKeystorePolicy()) },
        policy = DriveOAuthKeystorePolicy(),
    )

    private val lock = Any()
    @Volatile
    private var cachedAead: Aead? = null

    private fun tokenFile(): File = File(noBackupDir, TOKEN_FILE_NAME)

    private fun getOrInitAead(): Aead {
        cachedAead?.let { return it }
        return synchronized(lock) {
            cachedAead ?: aeadProvider().also { cachedAead = it }
        }
    }

    override fun getAccessToken(): String? = synchronized(lock) {
        val file = tokenFile()
        if (!file.isFile) return null
        val ciphertext = file.readBytes()
        if (ciphertext.isEmpty()) return null
        val plaintext = runCatching {
            getOrInitAead().decrypt(ciphertext, TOKEN_AAD)
        }.getOrNull() ?: return null
        try {
            String(plaintext, StandardCharsets.UTF_8).takeIf { it.isNotBlank() }
        } finally {
            SecretMemory.zeroize(plaintext)
        }
    }

    override fun saveAccessToken(accessToken: String?) = synchronized(lock) {
        if (accessToken.isNullOrBlank()) {
            clearAccessToken()
            return
        }
        noBackupDir.mkdirs()
        val plaintext = accessToken.toByteArray(StandardCharsets.UTF_8)
        try {
            val ciphertext = getOrInitAead().encrypt(plaintext, TOKEN_AAD)
            writeAtomically(tokenFile(), ciphertext)
        } finally {
            SecretMemory.zeroize(plaintext)
        }
    }

    override fun clearAccessToken() = synchronized(lock) {
        tokenFile().delete()
        Unit
    }

    companion object {
        const val KEYSET_FILE_NAME = "drive_oauth_tink_keyset.enc"
        const val TOKEN_FILE_NAME = "drive_oauth_token.enc"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private val TOKEN_AAD = "privatesms-drive-oauth-token-v1".toByteArray(StandardCharsets.US_ASCII)

        fun buildKeyGenParameterSpec(
            policy: DriveOAuthKeystorePolicy = DriveOAuthKeystorePolicy(),
            strongBoxBacked: Boolean = false,
        ): KeyGenParameterSpec {
            val builder = KeyGenParameterSpec.Builder(
                policy.keystoreAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(policy.keySizeBits)
                // Required for unattended WorkManager Drive mirroring
                .setUserAuthenticationRequired(false)

            if (strongBoxBacked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                builder.setIsStrongBoxBacked(true)
            }
            return builder.build()
        }

        private fun createKeystoreBackedTinkAead(
            context: Context,
            policy: DriveOAuthKeystorePolicy,
        ): Aead {
            TinkInitializer.ensureRegistered()
            val wrappingKey = getOrCreateKeystoreWrappingKey(context, policy)
            val keysetFile = File(context.noBackupFilesDir, KEYSET_FILE_NAME)

            val handle: KeysetHandle = if (keysetFile.isFile) {
                val rawKeyset = DatabaseMasterKeyPolicy.unwrapWithSecretKey(
                    wrappingKey,
                    keysetFile.readBytes(),
                )
                try {
                    TinkProtoKeysetFormat.parseKeyset(rawKeyset, InsecureSecretKeyAccess.get())
                } finally {
                    SecretMemory.zeroize(rawKeyset)
                }
            } else {
                val freshHandle = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM"))
                val rawKeyset = TinkProtoKeysetFormat.serializeKeyset(
                    freshHandle,
                    InsecureSecretKeyAccess.get(),
                )
                try {
                    val wrapped = DatabaseMasterKeyPolicy.wrapWithSecretKey(wrappingKey, rawKeyset)
                    context.noBackupFilesDir.mkdirs()
                    writeAtomically(keysetFile, wrapped)
                } finally {
                    SecretMemory.zeroize(rawKeyset)
                }
                freshHandle
            }

            return handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }

        private fun getOrCreateKeystoreWrappingKey(
            context: Context,
            policy: DriveOAuthKeystorePolicy,
        ): SecretKey {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(policy.keystoreAlias, null) as? SecretKey
            if (existing != null) return existing

            val canTryStrongBox = policy.preferStrongBoxWhenAvailable &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

            if (canTryStrongBox) {
                runCatching {
                    return generateKey(buildKeyGenParameterSpec(policy, strongBoxBacked = true))
                }
            }
            return generateKey(buildKeyGenParameterSpec(policy, strongBoxBacked = false))
        }

        private fun generateKey(spec: KeyGenParameterSpec): SecretKey {
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            keyGenerator.init(spec)
            return keyGenerator.generateKey()
        }

        private fun writeAtomically(target: File, bytes: ByteArray) {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        }
    }
}
