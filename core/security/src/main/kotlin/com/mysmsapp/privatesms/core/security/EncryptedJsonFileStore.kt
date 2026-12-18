package com.mysmsapp.privatesms.core.security

import android.content.Context
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicBoolean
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
    private val lock = Any()
    private val recoveredFromCorruption = AtomicBoolean(false)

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

    fun read(): T = synchronized(lock) { readLocked() }

    fun write(value: T) = synchronized(lock) { writeLocked(value) }

    fun update(transform: (T) -> T) =
        synchronized(lock) {
            val current = readLocked()
            writeLocked(transform(current))
        }

    fun updateIfChanged(
        writeIfMissing: Boolean = false,
        transform: (T) -> T,
    ) = synchronized(lock) {
        val current = readLocked()
        val updated = transform(current)
        if (updated != current || (writeIfMissing && !stateFile.exists())) {
            writeLocked(updated)
        }
    }

    fun clear(deleteKeyset: Boolean = false) {
        synchronized(lock) {
            stateFile.delete()
            if (deleteKeyset) {
                keysetStore.invalidateCache()
                keysetFile.delete()
            }
            recoveredFromCorruption.set(false)
        }
    }

    fun consumeRecoverySignal(): Boolean = recoveredFromCorruption.getAndSet(false)

    private fun readLocked(): T {
        if (!recoverOnCorruption) {
            if (!stateFile.exists()) {
                return defaultValue()
            }
            return decryptAndDecode()
        }
        // Resolve the keyset first in recovery mode so a corrupted keyset or reset Keystore
        // wrapping key is detected and quarantined even when no readable state remains.
        keysetStore.getOrCreateAead()
        if (!stateFile.exists()) {
            return defaultValue()
        }
        return try {
            decryptAndDecode()
        } catch (_: GeneralSecurityException) {
            quarantineCorruptedFiles(includeKeyset = false)
            defaultValue()
        } catch (_: IOException) {
            quarantineCorruptedFiles(includeKeyset = false)
            defaultValue()
        } catch (_: SerializationException) {
            quarantineCorruptedFiles(includeKeyset = false)
            defaultValue()
        } catch (_: IllegalArgumentException) {
            quarantineCorruptedFiles(includeKeyset = false)
            defaultValue()
        }
    }

    private fun decryptAndDecode(): T {
        val aead = keysetStore.getOrCreateAead()
        val plaintext = aead.decrypt(stateFile.readBytes(), aadBytes)
        return try {
            DEFAULT_JSON.decodeFromString(
                serializer,
                String(plaintext, StandardCharsets.UTF_8),
            )
        } finally {
            SecretMemory.zeroize(plaintext)
        }
    }

    private fun writeLocked(value: T) {
        val aead = keysetStore.getOrCreateAead()
        val plaintext = DEFAULT_JSON.encodeToString(serializer, value).toByteArray(StandardCharsets.UTF_8)
        val ciphertext =
            try {
                aead.encrypt(plaintext, aadBytes)
            } finally {
                SecretMemory.zeroize(plaintext)
            }
        writeBytesAtomically(stateFile, ciphertext)
    }

    private fun quarantineCorruptedFiles(includeKeyset: Boolean) {
        keysetStore.invalidateCache()
        val timestamp = System.currentTimeMillis()
        if (includeKeyset) {
            quarantineFile(keysetFile, timestamp)
        }
        quarantineFile(stateFile, timestamp)
        recoveredFromCorruption.set(true)
    }

    companion object {
        private val DEFAULT_JSON =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
    }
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
