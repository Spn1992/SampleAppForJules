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
import com.google.crypto.tink.aead.AesGcmKey
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.util.SecretBytes
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.DirectBootTriggerIndexSnapshot
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Supplies the non-biometric AES-256-GCM wrapping key used to protect the Tink DEK for the
 * Direct Boot trigger index inside `createDeviceProtectedStorageContext().noBackupFilesDir`.
 *
 * Keeping `userAuthenticationRequired = false` ensures the key is available during Direct Boot
 * (`LOCKED_BOOT_COMPLETED`) before the user enters their lock-screen credential, while
 * `privatesms_encrypted.db` and `sqlcipher_master_key.enc` remain strictly inside
 * credential-encrypted storage ([KeystoreDatabaseKeyManager]).
 */
interface DirectBootWrappingKeyProvider {
    fun getOrCreateWrappingKey(): SecretKey
}

@Singleton
class KeystoreDirectBootWrappingKeyProvider
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : DirectBootWrappingKeyProvider {
        private val lock = Any()

        @Volatile
        private var jvmFallbackKeyForUnitTest: SecretKey? = null

        override fun getOrCreateWrappingKey(): SecretKey =
            synchronized(lock) {
                val keyStore =
                    runCatching {
                        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                    }.getOrNull()

                if (keyStore == null) {
                    // Headless JVM / Robolectric environment without AndroidKeyStore JCA provider
                    return jvmFallbackKeyForUnitTest ?: KeyGenerator
                        .getInstance("AES")
                        .apply { init(256) }
                        .generateKey()
                        .also { jvmFallbackKeyForUnitTest = it }
                }

                val existing = keyStore.getKey(DIRECT_BOOT_KEYSTORE_ALIAS, null) as? SecretKey
                if (existing != null) {
                    return existing
                }

                val canTryStrongBox =
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

                if (canTryStrongBox) {
                    runCatching { return generateAndroidKeystoreKey(strongBoxBacked = true) }
                }
                return generateAndroidKeystoreKey(strongBoxBacked = false)
            }

        private fun generateAndroidKeystoreKey(strongBoxBacked: Boolean): SecretKey {
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val builder =
                KeyGenParameterSpec
                    .Builder(
                        DIRECT_BOOT_KEYSTORE_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    // Mandatory for Direct Boot access before user unlock & to avoid biometric invalidation
                    .setUserAuthenticationRequired(false)

            if (strongBoxBacked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                builder.setIsStrongBoxBacked(true)
            }
            keyGenerator.init(builder.build())
            return keyGenerator.generateKey()
        }

        companion object {
            private const val ANDROID_KEYSTORE = "AndroidKeyStore"
            const val DIRECT_BOOT_KEYSTORE_ALIAS = "privatesms_direct_boot_index_wrapping_key_v1"
        }
    }

/**
 * Tink-encrypted (`AES256_GCM`) Direct Boot trigger index persisted strictly inside
 * `context.createDeviceProtectedStorageContext().noBackupFilesDir`.
 *
 * Security invariants (`SECURITY.md:L64`):
 * 1. Never touches credential-encrypted storage, so it is safe to read/write during
 *    `LOCKED_BOOT_COMPLETED` before first user unlock.
 * 2. Stores ONLY canonical RFC 4122 schedule UUIDs, epoch-millisecond trigger timestamps,
 *    [DirectBootItemType] enums, and pre-unlock fired flags — zero message bodies, phone numbers,
 *    sender headers, PNRs, booking references, or currency amounts.
 * 3. Authenticates every read/write with Tink `AES256_GCM` and domain-separated associated data.
 */
@Singleton
class DirectBootTriggerIndexStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val wrappingKeyProvider: DirectBootWrappingKeyProvider,
    ) {
        private val deviceProtectedContext: Context =
            context.createDeviceProtectedStorageContext() ?: context

        private val lock = Any()

        private val json =
            Json {
                encodeDefaults = true
                ignoreUnknownKeys = true
            }

        init {
            TinkInitializer.ensureRegistered()
        }

        fun storageDirectory(): File = deviceProtectedContext.noBackupFilesDir.apply { mkdirs() }

        fun indexFile(): File = File(storageDirectory(), INDEX_FILE_NAME)

        fun readEntries(): List<DirectBootTriggerEntry> =
            synchronized(lock) {
                val file = indexFile()
                if (!file.exists() || file.length() == 0L) {
                    return emptyList()
                }
                val aead = getOrCreateTinkAead()
                val ciphertext = file.readBytes()
                val plaintext = aead.decrypt(ciphertext, ASSOCIATED_DATA)
                val snapshot =
                    json.decodeFromString<DirectBootTriggerIndexSnapshot>(
                        String(plaintext, StandardCharsets.UTF_8),
                    )
                snapshot.entries.sortedBy { it.triggerEpochMillis }
            }

        fun replaceEntries(
            entries: List<DirectBootTriggerEntry>,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ) = synchronized(lock) {
            val deduplicated =
                entries
                    .associateBy { "${it.itemType.name}:${it.scheduleUuid.lowercase()}" }
                    .values
                    .sortedBy { it.triggerEpochMillis }

            val snapshot =
                DirectBootTriggerIndexSnapshot(
                    updatedAtEpochMillis = nowEpochMillis,
                    entries = deduplicated,
                )
            val plaintext = json.encodeToString(snapshot).toByteArray(StandardCharsets.UTF_8)
            val aead = getOrCreateTinkAead()
            val ciphertext = aead.encrypt(plaintext, ASSOCIATED_DATA)
            atomicWrite(indexFile(), ciphertext)
        }

        fun upsertEntry(
            entry: DirectBootTriggerEntry,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ) = synchronized(lock) {
            val existing = runCatching { readEntries() }.getOrElse { emptyList() }
            val updated =
                existing
                    .filterNot {
                        it.itemType == entry.itemType &&
                            it.scheduleUuid.equals(entry.scheduleUuid, ignoreCase = true)
                    } + entry
            replaceEntries(updated, nowEpochMillis)
        }

        fun removeEntry(
            itemType: DirectBootItemType,
            scheduleUuid: String,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ) = synchronized(lock) {
            val existing = runCatching { readEntries() }.getOrElse { emptyList() }
            val filtered =
                existing.filterNot {
                    it.itemType == itemType && it.scheduleUuid.equals(scheduleUuid, ignoreCase = true)
                }
            replaceEntries(filtered, nowEpochMillis)
        }

        fun markFiredWhileLocked(
            itemType: DirectBootItemType,
            scheduleUuid: String,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): DirectBootTriggerEntry? =
            synchronized(lock) {
                val existing = runCatching { readEntries() }.getOrElse { emptyList() }
                var matched: DirectBootTriggerEntry? = null
                val updated =
                    existing.map { current ->
                        if (current.itemType == itemType &&
                            current.scheduleUuid.equals(scheduleUuid, ignoreCase = true)
                        ) {
                            current.copy(firedWhileLocked = true).also { matched = it }
                        } else {
                            current
                        }
                    }
                if (matched != null) {
                    replaceEntries(updated, nowEpochMillis)
                }
                matched
            }

        private fun getOrCreateTinkAead(): Aead {
            TinkInitializer.ensureRegistered()
            val wrappingKey = wrappingKeyProvider.getOrCreateWrappingKey()
            val keyEnvelopeFile = File(storageDirectory(), WRAPPED_KEY_FILE_NAME)
            val rawDekBytes =
                if (keyEnvelopeFile.exists() && keyEnvelopeFile.length() > 0L) {
                    DatabaseMasterKeyPolicy.unwrapWithSecretKey(wrappingKey, keyEnvelopeFile.readBytes())
                } else {
                    val freshDek = ByteArray(RAW_TINK_KEY_BYTES).also(SecureRandom()::nextBytes)
                    val wrapped = DatabaseMasterKeyPolicy.wrapWithSecretKey(wrappingKey, freshDek)
                    atomicWrite(keyEnvelopeFile, wrapped)
                    freshDek
                }

            try {
                if (rawDekBytes.size != RAW_TINK_KEY_BYTES) {
                    throw GeneralSecurityException("Invalid Direct Boot Tink key size: ${rawDekBytes.size}")
                }
                val aesGcmKey =
                    AesGcmKey
                        .builder()
                        .setParameters(PredefinedAeadParameters.AES256_GCM)
                        .setKeyBytes(SecretBytes.copyFrom(rawDekBytes, InsecureSecretKeyAccess.get()))
                        .setIdRequirement(1)
                        .build()
                val keysetHandle =
                    KeysetHandle
                        .newBuilder()
                        .addEntry(KeysetHandle.importKey(aesGcmKey).withFixedId(1).makePrimary())
                        .build()
                return keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
            } finally {
                SecretMemory.zeroize(rawDekBytes)
            }
        }

        private fun atomicWrite(
            target: File,
            bytes: ByteArray,
        ) {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        }

        companion object {
            const val INDEX_FILE_NAME = "direct_boot_trigger_index.tink"
            const val WRAPPED_KEY_FILE_NAME = "direct_boot_index_key.enc"
            private const val RAW_TINK_KEY_BYTES = 32
            private val ASSOCIATED_DATA =
                "privatesms:direct-boot-trigger-index:v1".toByteArray(StandardCharsets.UTF_8)
        }
    }

@Module
@InstallIn(SingletonComponent::class)
abstract class DirectBootSecurityModule {
    @Binds
    @Singleton
    abstract fun bindDirectBootWrappingKeyProvider(impl: KeystoreDirectBootWrappingKeyProvider): DirectBootWrappingKeyProvider
}
