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
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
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
        private val indexDecryptionCount = AtomicLong(0L)

        private var cachedAead: Aead? = null
        private var cachedKeyEnvelopePath: String? = null
        private var cachedKeyEnvelopeLength: Long = -1L
        private var cachedKeyEnvelopeLastModified: Long = -1L
        private var cachedSnapshot: CachedSnapshot? = null

        private val json =
            Json {
                encodeDefaults = true
                ignoreUnknownKeys = true
            }

        fun storageDirectory(): File = deviceProtectedContext.noBackupFilesDir.apply { mkdirs() }

        fun indexFile(): File = File(storageDirectory(), INDEX_FILE_NAME)

        fun readEntries(): List<DirectBootTriggerEntry> =
            synchronized(lock) {
                loadSnapshotLocked()?.sortedEntries ?: emptyList()
            }

        /**
         * Returns the latest [DirectBootTriggerEntry] for `(itemType, scheduleUuid)` in O(1) time
         * from the file-metadata-validated in-memory snapshot without decrypting or sorting on
         * cache hits.
         */
        fun findEntry(
            itemType: DirectBootItemType,
            scheduleUuid: String,
        ): DirectBootTriggerEntry? =
            synchronized(lock) {
                loadSnapshotLocked()?.entriesByKey?.get(normalizeKey(itemType, scheduleUuid))
            }

        fun replaceEntries(
            entries: List<DirectBootTriggerEntry>,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): Int =
            synchronized(lock) {
                val deduplicatedByKey = LinkedHashMap<String, DirectBootTriggerEntry>(entries.size)
                for (entry in entries) {
                    deduplicatedByKey[normalizeKey(entry.itemType, entry.scheduleUuid)] = entry
                }
                val deduplicated = deduplicatedByKey.values.sortedWith(ENTRY_COMPARATOR)
                writeSnapshotLocked(
                    sortedEntries = deduplicated,
                    entriesByKey = deduplicatedByKey,
                    nowEpochMillis = nowEpochMillis,
                )
            }

        /**
         * Atomically replaces the index with [desiredEntries] while preserving the latest
         * on-disk state (presence, updated trigger, or removal) for any keys returned by
         * [preserveLatestKeys]. Evaluates [preserveLatestKeys] under the internal leaf lock
         * so concurrent [upsertEntry], [removeEntry], [removeEntries], [markFiredWhileLocked],
         * and [markFiredWhileLockedBatch] calls are never overwritten by a reconciliation pass.
         */
        fun mergeEntries(
            desiredEntries: List<DirectBootTriggerEntry>,
            preserveLatestKeys: () -> Set<String>,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): Int =
            synchronized(lock) {
                val latestSnapshot = runCatching { loadSnapshotLocked() }.getOrNull()
                val latestEntries = latestSnapshot?.sortedEntries ?: emptyList()
                val keysToPreserve = preserveLatestKeys()
                val mergedByKey = LinkedHashMap<String, DirectBootTriggerEntry>(desiredEntries.size)
                for (entry in desiredEntries) {
                    mergedByKey[normalizeKey(entry.itemType, entry.scheduleUuid)] = entry
                }
                if (keysToPreserve.isNotEmpty()) {
                    val latestByKey = latestSnapshot?.entriesByKey ?: emptyMap()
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
                    writeSnapshotLocked(
                        sortedEntries = merged,
                        entriesByKey = mergedByKey,
                        nowEpochMillis = nowEpochMillis,
                    )
                }
            }

        fun upsertEntry(
            entry: DirectBootTriggerEntry,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): Int =
            synchronized(lock) {
                val existingSnapshot = runCatching { loadSnapshotLocked() }.getOrNull()
                val updatedByKey =
                    LinkedHashMap<String, DirectBootTriggerEntry>(
                        (existingSnapshot?.entriesByKey?.size ?: 0) + 1,
                    )
                if (existingSnapshot != null) {
                    updatedByKey.putAll(existingSnapshot.entriesByKey)
                }
                updatedByKey[normalizeKey(entry.itemType, entry.scheduleUuid)] = entry
                val updatedSorted = updatedByKey.values.sortedWith(ENTRY_COMPARATOR)
                writeSnapshotLocked(
                    sortedEntries = updatedSorted,
                    entriesByKey = updatedByKey,
                    nowEpochMillis = nowEpochMillis,
                )
            }

        fun removeEntry(
            itemType: DirectBootItemType,
            scheduleUuid: String,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): Int = removeEntries(listOf(itemType to scheduleUuid), nowEpochMillis)

        /**
         * Removes all matching `(itemType, scheduleUuid)` entries from the Direct Boot trigger
         * index in a single pass under [lock]. Skips rewriting the encrypted file when [keys] is
         * empty or none of the requested keys exist in the snapshot.
         */
        fun removeEntries(
            keys: Collection<Pair<DirectBootItemType, String>>,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): Int =
            synchronized(lock) {
                val existingSnapshot = runCatching { loadSnapshotLocked() }.getOrNull()
                val existing = existingSnapshot?.sortedEntries ?: emptyList()
                if (keys.isEmpty() || existing.isEmpty()) {
                    return existing.size
                }
                val normalizedKeys =
                    keys.mapTo(HashSet(keys.size)) { (itemType, scheduleUuid) ->
                        normalizeKey(itemType, scheduleUuid)
                    }
                val remainingByKey = LinkedHashMap<String, DirectBootTriggerEntry>(existing.size)
                val filtered = ArrayList<DirectBootTriggerEntry>(existing.size)
                for (entry in existing) {
                    val key = normalizeKey(entry.itemType, entry.scheduleUuid)
                    if (key !in normalizedKeys) {
                        remainingByKey[key] = entry
                        filtered.add(entry)
                    }
                }
                if (filtered.size == existing.size) {
                    return existing.size
                }
                writeSnapshotLocked(
                    sortedEntries = filtered,
                    entriesByKey = remainingByKey,
                    nowEpochMillis = nowEpochMillis,
                )
            }

        fun indexWriteCountForTesting(): Long = indexWriteCount.get()

        fun resetIndexWriteCountForTesting() {
            indexWriteCount.set(0L)
        }

        fun indexDecryptionCountForTesting(): Long = indexDecryptionCount.get()

        fun resetIndexDecryptionCountForTesting() {
            indexDecryptionCount.set(0L)
        }

        fun markFiredWhileLocked(
            itemType: DirectBootItemType,
            scheduleUuid: String,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): DirectBootTriggerEntry? =
            synchronized(lock) {
                val existingSnapshot = runCatching { loadSnapshotLocked() }.getOrNull() ?: return null
                val targetKey = normalizeKey(itemType, scheduleUuid)
                val current = existingSnapshot.entriesByKey[targetKey] ?: return null
                if (current.firedWhileLocked) {
                    return current
                }
                val marked = current.copy(firedWhileLocked = true)
                val updatedByKey = LinkedHashMap(existingSnapshot.entriesByKey)
                updatedByKey[targetKey] = marked
                val updatedEntries =
                    existingSnapshot.sortedEntries.map { entry ->
                        if (normalizeKey(entry.itemType, entry.scheduleUuid) == targetKey) {
                            marked
                        } else {
                            entry
                        }
                    }
                writeSnapshotLocked(
                    sortedEntries = updatedEntries,
                    entriesByKey = updatedByKey,
                    nowEpochMillis = nowEpochMillis,
                )
                marked
            }

        /**
         * Marks all matching `(itemType, scheduleUuid)` entries as `firedWhileLocked = true` in a
         * single encrypt-and-write cycle under [lock]. Skips rewriting the encrypted index file
         * when [keys] is empty, no matching entries exist, or all matching entries are already
         * marked fired.
         *
         * @return the number of entries newly marked as `firedWhileLocked = true`.
         */
        fun markFiredWhileLockedBatch(
            keys: Collection<Pair<DirectBootItemType, String>>,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): Int =
            synchronized(lock) {
                if (keys.isEmpty()) {
                    return 0
                }
                val existingSnapshot = runCatching { loadSnapshotLocked() }.getOrNull() ?: return 0
                if (existingSnapshot.sortedEntries.isEmpty()) {
                    return 0
                }
                val normalizedKeys =
                    keys.mapTo(HashSet(keys.size)) { (itemType, scheduleUuid) ->
                        normalizeKey(itemType, scheduleUuid)
                    }
                var changedCount = 0
                val updatedByKey = LinkedHashMap(existingSnapshot.entriesByKey)
                val updatedEntries =
                    existingSnapshot.sortedEntries.map { current ->
                        val key = normalizeKey(current.itemType, current.scheduleUuid)
                        if (key in normalizedKeys && !current.firedWhileLocked) {
                            changedCount++
                            current.copy(firedWhileLocked = true).also { updatedByKey[key] = it }
                        } else {
                            current
                        }
                    }
                if (changedCount == 0) {
                    return 0
                }
                writeSnapshotLocked(
                    sortedEntries = updatedEntries,
                    entriesByKey = updatedByKey,
                    nowEpochMillis = nowEpochMillis,
                )
                changedCount
            }

        fun clear() {
            synchronized(lock) {
                indexFile().delete()
                File(storageDirectory(), WRAPPED_KEY_FILE_NAME).delete()
                clearCachedAead()
                clearCachedSnapshot()
            }
        }

        private fun loadSnapshotLocked(): CachedSnapshot? {
            val file = indexFile()
            val metadata = readFileMetadata(file)
            if (metadata == null) {
                clearCachedSnapshot()
                return null
            }
            val existing = cachedSnapshot
            if (existing != null && existing.metadata == metadata) {
                return existing
            }
            clearCachedSnapshot()
            val aead = getOrCreateTinkAead()
            val ciphertext = file.readBytes()
            val plaintext = aead.decrypt(ciphertext, ASSOCIATED_DATA)
            indexDecryptionCount.incrementAndGet()
            val snapshot =
                try {
                    json.decodeFromString<DirectBootTriggerIndexSnapshot>(
                        String(plaintext, Charsets.UTF_8),
                    )
                } finally {
                    SecretMemory.zeroize(plaintext)
                }
            val sortedEntries = snapshot.entries.sortedWith(ENTRY_COMPARATOR)
            val entriesByKey = LinkedHashMap<String, DirectBootTriggerEntry>(sortedEntries.size)
            for (entry in sortedEntries) {
                entriesByKey[normalizeKey(entry.itemType, entry.scheduleUuid)] = entry
            }
            return CachedSnapshot(
                metadata = metadata,
                sortedEntries = sortedEntries,
                entriesByKey = entriesByKey,
            ).also { loaded ->
                cachedSnapshot = loaded
            }
        }

        private fun writeSnapshotLocked(
            sortedEntries: List<DirectBootTriggerEntry>,
            entriesByKey: Map<String, DirectBootTriggerEntry>,
            nowEpochMillis: Long,
        ): Int {
            val snapshot =
                DirectBootTriggerIndexSnapshot(
                    updatedAtEpochMillis = nowEpochMillis,
                    entries = sortedEntries,
                )
            val plaintext = json.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
            val aead = getOrCreateTinkAead()
            val ciphertext =
                try {
                    aead.encrypt(plaintext, ASSOCIATED_DATA)
                } finally {
                    SecretMemory.zeroize(plaintext)
                }
            val file = indexFile()
            clearCachedSnapshot()
            writeBytesAtomically(file, ciphertext)
            indexWriteCount.incrementAndGet()
            val writtenMetadata = readFileMetadata(file)
            if (writtenMetadata != null) {
                cachedSnapshot =
                    CachedSnapshot(
                        metadata = writtenMetadata,
                        sortedEntries = sortedEntries,
                        entriesByKey = entriesByKey,
                    )
            }
            return sortedEntries.size
        }

        private fun clearCachedSnapshot() {
            cachedSnapshot = null
        }

        private fun readFileMetadata(file: File): FileMetadata? {
            if (!file.exists()) {
                return null
            }
            return try {
                val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
                val length = attrs.size()
                if (length <= 0L) {
                    null
                } else {
                    val lastModified = attrs.lastModifiedTime()
                    FileMetadata(
                        absolutePath = file.absolutePath,
                        length = length,
                        lastModifiedMillis = lastModified.toMillis(),
                        lastModifiedNanos = lastModified.toInstant().nano.toLong(),
                        fileKey = attrs.fileKey(),
                    )
                }
            } catch (_: NoSuchFileException) {
                null
            } catch (_: IOException) {
                readFallbackFileMetadata(file)
            } catch (_: UnsupportedOperationException) {
                readFallbackFileMetadata(file)
            }
        }

        private fun readFallbackFileMetadata(file: File): FileMetadata? {
            val length = file.length()
            if (!file.exists() || length <= 0L) {
                return null
            }
            return FileMetadata(
                absolutePath = file.absolutePath,
                length = length,
                lastModifiedMillis = file.lastModified(),
                lastModifiedNanos = -1L,
                fileKey = null,
            )
        }

        private fun normalizeKey(
            itemType: DirectBootItemType,
            scheduleUuid: String,
        ): String = "${itemType.name}:${scheduleUuid.lowercase()}"

        private data class FileMetadata(
            val absolutePath: String,
            val length: Long,
            val lastModifiedMillis: Long,
            val lastModifiedNanos: Long,
            val fileKey: Any?,
        )

        private data class CachedSnapshot(
            val metadata: FileMetadata,
            val sortedEntries: List<DirectBootTriggerEntry>,
            val entriesByKey: Map<String, DirectBootTriggerEntry>,
        )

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
