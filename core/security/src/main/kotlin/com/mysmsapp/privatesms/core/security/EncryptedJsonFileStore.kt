package com.mysmsapp.privatesms.core.security

import android.content.Context
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.SecretKey

internal fun keystoreWrappingKeyProvider(
    context: Context,
    alias: String,
    keySizeBits: Int,
    preferStrongBoxWhenAvailable: Boolean,
): () -> SecretKey =
    {
        KeystoreAesGcmHelper.getOrCreateWrappingKey(
            alias = alias,
            keySizeBits = keySizeBits,
            preferStrongBoxWhenAvailable = preferStrongBoxWhenAvailable,
            context = context,
        )
    }

/**
 * Shared Tink `AES256_GCM` encrypted JSON file store with Keystore-wrapped keysets,
 * deterministic [SecretMemory.zeroize] plaintext cleanup, atomic file writes, and optional
 * corruption quarantine recovery.
 */
@Suppress("LongParameterList")
internal class EncryptedJsonFileStore<T>(
    private val keysetFile: File,
    private val stateFile: File,
    wrappingKeyProvider: () -> SecretKey,
    private val serializer: KSerializer<T>,
    aad: ByteArray,
    private val defaultValue: () -> T,
    private val recoverOnCorruption: Boolean = false,
) {
    private val aadBytes: ByteArray = aad.copyOf()
    private val writeLock = Any()
    private val recoveredFromCorruption = AtomicBoolean(false)
    private val writeVersion = AtomicLong(0L)

    @Volatile
    private var cachedSnapshot: CachedSnapshot<T>? = null

    private val keysetStore =
        WrappedTinkAeadKeysetStore(
            keysetFile = keysetFile,
            wrappingKeyProvider = wrappingKeyProvider,
            onCorruptedKeyset =
                if (recoverOnCorruption) {
                    { quarantineCorruptedFiles(includeKeyset = true) }
                } else {
                    null
                },
        )

    fun read(): T = readInternal(allowLockForRecovery = true)

    fun write(value: T) = synchronized(writeLock) { writeLocked(value) }

    fun update(transform: (T) -> T) =
        synchronized(writeLock) {
            val current = readInternal(allowLockForRecovery = false)
            writeLocked(transform(current))
        }

    fun updateIfChanged(
        writeIfMissing: Boolean = false,
        transform: (T) -> T,
    ) = synchronized(writeLock) {
        val current = readInternal(allowLockForRecovery = false)
        val updated = transform(current)
        if (updated != current || (writeIfMissing && !stateFile.exists())) {
            writeLocked(updated)
        }
    }

    fun clear(deleteKeyset: Boolean = false) {
        synchronized(writeLock) {
            writeVersion.incrementAndGet()
            cachedSnapshot = null
            stateFile.delete()
            if (deleteKeyset) {
                keysetStore.invalidateCache()
                keysetFile.delete()
            }
            cachedSnapshot = null
            writeVersion.incrementAndGet()
            recoveredFromCorruption.set(false)
        }
    }

    fun consumeRecoverySignal(): Boolean = recoveredFromCorruption.getAndSet(false)

    private fun readInternal(allowLockForRecovery: Boolean): T {
        val currentStateStamp = readFileStamp(stateFile)
        val currentKeysetStamp = readKeysetStamp(keysetFile, recoverOnCorruption, currentStateStamp)
        val cached = cachedSnapshot
        if (cached != null && cached.matches(currentStateStamp, currentKeysetStamp)) {
            return cached.value
        }
        if (currentKeysetStamp == null || (cached != null && cached.keysetStamp != currentKeysetStamp)) {
            keysetStore.invalidateCache()
        }
        val versionBefore = writeVersion.get()
        if (recoverOnCorruption) {
            return loadRecoverableFromDisk(versionBefore, allowLockForRecovery)
        }
        val decoded =
            loadNonRecoverableSnapshot(
                stateFile = stateFile,
                keysetFile = keysetFile,
                decrypt = { decryptAndDecodeJson(keysetStore.getOrCreateAead(), stateFile, aadBytes, serializer, DEFAULT_JSON) },
                hasVersionChanged = { writeVersion.get() != versionBefore },
            ) ?: return defaultValue()
        if (decoded.stateStamp != null && writeVersion.get() == versionBefore) {
            cachedSnapshot = decoded
        }
        return decoded.value
    }

    private fun loadRecoverableFromDisk(
        versionBefore: Long,
        allowLockForRecovery: Boolean,
    ): T {
        // Resolve the keyset first in recovery mode so a corrupted keyset or reset Keystore
        // wrapping key is detected and quarantined even when no readable state remains.
        val aead = keysetStore.getOrCreateAead()
        val stateStamp = readFileStamp(stateFile)
        val keysetStamp = readFileStamp(keysetFile)
        if (stateStamp == null) {
            val fallback = defaultValue()
            if (writeVersion.get() == versionBefore) {
                cachedSnapshot = CachedSnapshot(stateStamp = null, keysetStamp = keysetStamp, value = fallback)
            }
            return fallback
        }
        val decodedResult =
            try {
                decryptAndDecodeJson(aead, stateFile, aadBytes, serializer, DEFAULT_JSON)
            } catch (_: GeneralSecurityException) {
                null
            } catch (_: IOException) {
                null
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        if (decodedResult != null) {
            if (writeVersion.get() == versionBefore && readFileStamp(stateFile) == stateStamp) {
                cachedSnapshot = CachedSnapshot(stateStamp = stateStamp, keysetStamp = keysetStamp, value = decodedResult)
            }
            return decodedResult
        }
        if (!allowLockForRecovery) {
            quarantineCorruptedFiles(includeKeyset = false)
            return defaultValue()
        }
        return synchronized(writeLock) {
            if (writeVersion.get() != versionBefore) {
                readInternal(allowLockForRecovery = false)
            } else {
                quarantineCorruptedFiles(includeKeyset = false)
                defaultValue()
            }
        }
    }

    private fun writeLocked(value: T) {
        val aead = keysetStore.getOrCreateAead()
        val plaintext = DEFAULT_JSON.encodeToString(serializer, value).toByteArray(Charsets.UTF_8)
        val ciphertext =
            try {
                aead.encrypt(plaintext, aadBytes)
            } finally {
                SecretMemory.zeroize(plaintext)
            }
        writeBytesAtomically(stateFile, ciphertext)
        writeVersion.incrementAndGet()
        val stateStamp = readFileStamp(stateFile)
        val keysetStamp = readFileStamp(keysetFile)
        cachedSnapshot =
            if (stateStamp != null && keysetStamp != null) {
                CachedSnapshot(stateStamp = stateStamp, keysetStamp = keysetStamp, value = value)
            } else {
                null
            }
    }

    private fun quarantineCorruptedFiles(includeKeyset: Boolean) {
        writeVersion.incrementAndGet()
        cachedSnapshot = null
        keysetStore.invalidateCache()
        val timestamp = System.currentTimeMillis()
        if (includeKeyset) {
            quarantineFile(keysetFile, timestamp)
        }
        quarantineFile(stateFile, timestamp)
        cachedSnapshot = null
        writeVersion.incrementAndGet()
        recoveredFromCorruption.set(true)
    }

    companion object {
        internal val DEFAULT_JSON =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
    }
}

internal data class FileStamp(
    val absolutePath: String,
    val length: Long,
    val lastModifiedMillis: Long,
    val lastModifiedNanos: Long,
    val fileKey: Any?,
)

private data class CachedSnapshot<T>(
    val stateStamp: FileStamp?,
    val keysetStamp: FileStamp?,
    val value: T,
) {
    fun matches(
        currentStateStamp: FileStamp?,
        currentKeysetStamp: FileStamp?,
    ): Boolean = stateStamp == currentStateStamp && keysetStamp == currentKeysetStamp
}

private fun readKeysetStamp(
    keysetFile: File,
    recoverOnCorruption: Boolean,
    currentStateStamp: FileStamp?,
): FileStamp? =
    if (recoverOnCorruption || currentStateStamp != null) {
        readFileStamp(keysetFile)
    } else {
        null
    }

private fun <T> loadNonRecoverableSnapshot(
    stateFile: File,
    keysetFile: File,
    decrypt: () -> T,
    hasVersionChanged: () -> Boolean,
): CachedSnapshot<T>? {
    val stateStamp = readFileStamp(stateFile) ?: return null
    val keysetStamp = readFileStamp(keysetFile)
    val decoded =
        try {
            decrypt()
        } catch (e: IOException) {
            if (hasVersionChanged() && !stateFile.exists()) {
                return null
            }
            throw e
        }
    return CachedSnapshot(
        stateStamp = if (readFileStamp(stateFile) == stateStamp) stateStamp else null,
        keysetStamp = keysetStamp,
        value = decoded,
    )
}

private fun <T> decryptAndDecodeJson(
    aead: com.google.crypto.tink.Aead,
    stateFile: File,
    aadBytes: ByteArray,
    serializer: KSerializer<T>,
    json: Json,
): T {
    val plaintext = aead.decrypt(stateFile.readBytes(), aadBytes)
    return try {
        json.decodeFromString(
            serializer,
            String(plaintext, Charsets.UTF_8),
        )
    } finally {
        SecretMemory.zeroize(plaintext)
    }
}

internal fun readFileStamp(file: File): FileStamp? {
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
            FileStamp(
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
        readFallbackFileStamp(file)
    } catch (_: UnsupportedOperationException) {
        readFallbackFileStamp(file)
    }
}

private fun readFallbackFileStamp(file: File): FileStamp? {
    val length = file.length()
    if (!file.exists() || length <= 0L) {
        return null
    }
    return FileStamp(
        absolutePath = file.absolutePath,
        length = length,
        lastModifiedMillis = file.lastModified(),
        lastModifiedNanos = -1L,
        fileKey = null,
    )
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
