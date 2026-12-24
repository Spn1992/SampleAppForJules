package com.mysmsapp.privatesms.core.security

import android.content.Context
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
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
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
        private var cachedWrappingKey: SecretKey? = null

        override fun getOrCreateWrappingKey(): SecretKey {
            cachedWrappingKey?.let { return it }
            return synchronized(lock) {
                cachedWrappingKey?.let { return it }
                KeystoreAesGcmHelper
                    .getOrCreateWrappingKey(
                        alias = DIRECT_BOOT_KEYSTORE_ALIAS,
                        keySizeBits = 256,
                        preferStrongBoxWhenAvailable = true,
                        context = context,
                        allowJvmFallback = true,
                    ).also { key ->
                        cachedWrappingKey = key
                    }
            }
        }

        companion object {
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
@Suppress("TooManyFunctions")
class DirectBootTriggerIndexStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val wrappingKeyProvider: DirectBootWrappingKeyProvider,
    ) {
        private val deviceProtectedContext: Context by lazy {
            context.createDeviceProtectedStorageContext() ?: context
        }

        private val lock = Any()
        private val indexWriteCount = AtomicLong(0L)

        private var cachedAead: Aead? = null
        private var cachedKeyEnvelopePath: String? = null
        private var cachedKeyEnvelopeLength: Long = -1L
        private var cachedKeyEnvelopeLastModified: Long = -1L

        private val json =
            Json {
                encodeDefaults = true
                ignoreUnknownKeys = true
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
                        String(plaintext, Charsets.UTF_8),
                    )
                snapshot.entries.sortedWith(ENTRY_COMPARATOR)
            }

        fun replaceEntries(
            entries: List<DirectBootTriggerEntry>,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): Int =
            synchronized(lock) {
                val deduplicated =
                    entries
                        .associateBy { "${it.itemType.name}:${it.scheduleUuid.lowercase()}" }
                        .values
                        .sortedWith(ENTRY_COMPARATOR)

                val snapshot =
                    DirectBootTriggerIndexSnapshot(
                        updatedAtEpochMillis = nowEpochMillis,
                        entries = deduplicated,
                    )
                val plaintext = json.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
                val aead = getOrCreateTinkAead()
                val ciphertext = aead.encrypt(plaintext, ASSOCIATED_DATA)
                writeBytesAtomically(indexFile(), ciphertext)
                indexWriteCount.incrementAndGet()
                deduplicated.size
            }

        /**
         * Atomically replaces the index with [desiredEntries] while preserving the latest
         * on-disk state (presence, updated trigger, or removal) for any keys returned by
         * [preserveLatestKeys]. Evaluates [preserveLatestKeys] under the internal leaf lock
         * so concurrent [upsertEntry], [removeEntry], [removeEntries], and [markFiredWhileLocked]
         * calls are never overwritten by a reconciliation pass.
         */
        fun mergeEntries(
            desiredEntries: List<DirectBootTriggerEntry>,
            preserveLatestKeys: () -> Set<String>,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): Int =
            synchronized(lock) {
                val latestEntries = runCatching { readEntries() }.getOrElse { emptyList() }
                val keysToPreserve = preserveLatestKeys()
                val mergedByKey =
                    desiredEntries
                        .associateBy { "${it.itemType.name}:${it.scheduleUuid.lowercase()}" }
                        .toMutableMap()
                if (keysToPreserve.isNotEmpty()) {
                    val latestByKey =
                        latestEntries.associateBy { "${it.itemType.name}:${it.scheduleUuid.lowercase()}" }
                    for (key in keysToPreserve) {
                        val latest = latestByKey[key]
                        if (latest != null) {
                            mergedByKey[key] = latest
                        } else {
                            mergedByKey.remove(key)
                        }
                    }
                }
                val merged = mergedByKey.values.sortedWith(ENTRY_COMPARATOR)
                if (merged == latestEntries) {
                    latestEntries.size
                } else {
                    replaceEntries(merged, nowEpochMillis)
                }
            }

        fun upsertEntry(
            entry: DirectBootTriggerEntry,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): Int =
            synchronized(lock) {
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
        ): Int = removeEntries(listOf(itemType to scheduleUuid), nowEpochMillis)

        /**
         * Removes all matching `(itemType, scheduleUuid)` entries from the Direct Boot trigger
         * index in a single decrypt/filter/encrypt pass under [lock]. Skips rewriting the
         * encrypted file when [keys] is empty or none of the requested keys exist in the snapshot.
         */
        fun removeEntries(
            keys: Collection<Pair<DirectBootItemType, String>>,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): Int =
            synchronized(lock) {
                val existing = runCatching { readEntries() }.getOrElse { emptyList() }
                if (keys.isEmpty() || existing.isEmpty()) {
                    return existing.size
                }
                val normalizedKeys =
                    keys.mapTo(HashSet(keys.size)) { (itemType, scheduleUuid) ->
                        "${itemType.name}:${scheduleUuid.lowercase()}"
                    }
                val filtered =
                    existing.filterNot { entry ->
                        "${entry.itemType.name}:${entry.scheduleUuid.lowercase()}" in normalizedKeys
                    }
                if (filtered.size == existing.size) {
                    return existing.size
                }
                replaceEntries(filtered, nowEpochMillis)
            }

        fun indexWriteCountForTesting(): Long = indexWriteCount.get()

        fun resetIndexWriteCountForTesting() {
            indexWriteCount.set(0L)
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

        fun clear() {
            synchronized(lock) {
                indexFile().delete()
                File(storageDirectory(), WRAPPED_KEY_FILE_NAME).delete()
                clearCachedAead()
            }
        }

        private fun getOrCreateTinkAead(): Aead {
            val keyEnvelopeFile = File(storageDirectory(), WRAPPED_KEY_FILE_NAME)
            val keyFileExists = keyEnvelopeFile.exists() && keyEnvelopeFile.length() > 0L
            if (!keyFileExists) {
                clearCachedAead()
            } else {
                val existingAead = cachedAead
                val isCachedValid =
                    cachedKeyEnvelopePath == keyEnvelopeFile.absolutePath &&
                        cachedKeyEnvelopeLength == keyEnvelopeFile.length() &&
                        cachedKeyEnvelopeLastModified == keyEnvelopeFile.lastModified()
                if (existingAead != null && isCachedValid) {
                    return existingAead
                }
            }

            TinkInitializer.ensureRegistered()
            val wrappingKey = wrappingKeyProvider.getOrCreateWrappingKey()
            val rawDekBytes =
                if (keyFileExists) {
                    DatabaseMasterKeyPolicy.unwrapWithSecretKey(wrappingKey, keyEnvelopeFile.readBytes())
                } else {
                    val freshDek = ByteArray(RAW_TINK_KEY_BYTES).also(SecureRandom()::nextBytes)
                    val wrapped = DatabaseMasterKeyPolicy.wrapWithSecretKey(wrappingKey, freshDek)
                    writeBytesAtomically(keyEnvelopeFile, wrapped)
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
                val aead = keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
                cachedAead = aead
                cachedKeyEnvelopePath = keyEnvelopeFile.absolutePath
                cachedKeyEnvelopeLength = keyEnvelopeFile.length()
                cachedKeyEnvelopeLastModified = keyEnvelopeFile.lastModified()
                return aead
            } finally {
                SecretMemory.zeroize(rawDekBytes)
            }
        }

        private fun clearCachedAead() {
            cachedAead = null
            cachedKeyEnvelopePath = null
            cachedKeyEnvelopeLength = -1L
            cachedKeyEnvelopeLastModified = -1L
        }

        companion object {
            const val INDEX_FILE_NAME = "direct_boot_trigger_index.tink"
            const val WRAPPED_KEY_FILE_NAME = "direct_boot_index_key.enc"
            private const val RAW_TINK_KEY_BYTES = 32
            private val ASSOCIATED_DATA =
                "privatesms:direct-boot-trigger-index:v1".toByteArray(Charsets.UTF_8)
            private val ENTRY_COMPARATOR: Comparator<DirectBootTriggerEntry> =
                compareBy(
                    { it.triggerEpochMillis },
                    { it.itemType.name },
                    { it.scheduleUuid.lowercase() },
                )
        }
    }

@Module
@InstallIn(SingletonComponent::class)
abstract class DirectBootSecurityModule {
    @Binds
    @Singleton
    abstract fun bindDirectBootWrappingKeyProvider(impl: KeystoreDirectBootWrappingKeyProvider): DirectBootWrappingKeyProvider
}
