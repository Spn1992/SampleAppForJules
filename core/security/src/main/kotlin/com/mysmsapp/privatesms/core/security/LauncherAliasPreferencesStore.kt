package com.mysmsapp.privatesms.core.security

import android.content.Context
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import java.io.File
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Policy invariants for wrapping the Tink AEAD keyset that encrypts the selected launcher alias
 * preference at rest (`setUserAuthenticationRequired(false)` so biometric changes never invalidate
 * the key).
 */
data class LauncherAliasKeyPolicy(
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
            domainLabel = "Launcher alias wrapping key",
        )
    }

    companion object {
        const val DEFAULT_KEYSTORE_ALIAS = "privatesms_launcher_alias_wrapping_key_v1"
    }
}

@Serializable
internal data class LauncherAliasPreferenceRecord(
    val selectedAliasKey: String = LauncherIconPreset.DEFAULT.storageKey,
)

interface LauncherAliasPreferencesStore {
    val policy: LauncherAliasKeyPolicy

    fun readSelectedPreset(): LauncherIconPreset

    fun writeSelectedPreset(preset: LauncherIconPreset)

    fun clear()
}

class InMemoryLauncherAliasPreferencesStore(
    initialPreset: LauncherIconPreset = LauncherIconPreset.DEFAULT,
    override val policy: LauncherAliasKeyPolicy = LauncherAliasKeyPolicy(),
) : LauncherAliasPreferencesStore {
    private val lock = Any()
    private var current: LauncherIconPreset = initialPreset

    override fun readSelectedPreset(): LauncherIconPreset = synchronized(lock) { current }

    override fun writeSelectedPreset(preset: LauncherIconPreset) {
        synchronized(lock) {
            current = preset
        }
    }

    override fun clear() {
        synchronized(lock) {
            current = LauncherIconPreset.DEFAULT
        }
    }
}

/**
 * Encrypts the selected [LauncherIconPreset] key using a Tink `AES256_GCM` keyset wrapped by an
 * Android Keystore AES-256-GCM key (`setUserAuthenticationRequired(false)` with StrongBox
 * fallback) inside `context.noBackupFilesDir`.
 */
@Singleton
class KeystoreLauncherAliasPreferencesStore private constructor(
    private val noBackupDirProvider: () -> File,
    private val wrappingKeyProvider: () -> SecretKey,
    override val policy: LauncherAliasKeyPolicy = LauncherAliasKeyPolicy(),
) : LauncherAliasPreferencesStore {
    constructor(
        noBackupDir: File,
        wrappingKeyProvider: () -> SecretKey,
        policy: LauncherAliasKeyPolicy = LauncherAliasKeyPolicy(),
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
            LauncherAliasKeyPolicy().let { defaultPolicy ->
                keystoreWrappingKeyProvider(
                    context = context,
                    alias = defaultPolicy.keystoreAlias,
                    keySizeBits = defaultPolicy.keySizeBits,
                    preferStrongBoxWhenAvailable = defaultPolicy.preferStrongBoxWhenAvailable,
                )
            },
        policy = LauncherAliasKeyPolicy(),
    )

    private val encryptedStore: EncryptedJsonFileStore<LauncherAliasPreferenceRecord> by lazy {
        val dir = noBackupDirProvider()
        EncryptedJsonFileStore(
            keysetFile = File(dir, WRAPPED_KEYSET_FILE_NAME),
            stateFile = File(dir, ENCRYPTED_STATE_FILE_NAME),
            wrappingKeyProvider = wrappingKeyProvider,
            serializer = LauncherAliasPreferenceRecord.serializer(),
            aad = AAD,
            defaultValue = { LauncherAliasPreferenceRecord() },
            recoverOnCorruption = true,
        )
    }

    override fun readSelectedPreset(): LauncherIconPreset = LauncherIconPreset.fromStorageKey(encryptedStore.read().selectedAliasKey)

    override fun writeSelectedPreset(preset: LauncherIconPreset) {
        encryptedStore.write(LauncherAliasPreferenceRecord(selectedAliasKey = preset.storageKey))
    }

    override fun clear() {
        encryptedStore.clear(deleteKeyset = false)
    }

    companion object {
        const val ENCRYPTED_STATE_FILE_NAME = "launcher_alias_state.enc"
        const val WRAPPED_KEYSET_FILE_NAME = "launcher_alias_keyset.enc"
        private val AAD = "privatesms-launcher-alias-prefs-v1".toByteArray(Charsets.UTF_8)
    }
}
