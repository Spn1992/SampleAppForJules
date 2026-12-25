package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.Aead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.PredefinedAeadParameters
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.SecretKey

/**
 * Persists and caches a Tink `AES256_GCM` [Aead] keyset wrapped with [DatabaseMasterKeyPolicy]
 * AES-256-GCM envelopes and deterministic [SecretMemory.zeroize] cleanup of serialized keysets.
 */
internal class WrappedTinkAeadKeysetStore(
    private val keysetFile: File,
    private val wrappingKeyProvider: () -> SecretKey,
    private val onCorruptedKeyset: (() -> Unit)? = null,
) {
    private val lock = Any()

    @Volatile
    private var cachedAead: Aead? = null

    fun invalidateCache() {
        synchronized(lock) {
            cachedAead = null
        }
    }

    fun getOrCreateAead(): Aead {
        cachedAead?.let { return it }
        return synchronized(lock) {
            cachedAead?.let { return it }
            TinkInitializer.ensureRegistered()
            val wrappingKey = wrappingKeyProvider()

            val handle =
                if (keysetFile.exists()) {
                    loadExistingKeyset(wrappingKey)
                } else {
                    generateAndPersistFreshKeyset(wrappingKey)
                }

            val aead = resolveAeadPrimitive(handle, wrappingKey)
            cachedAead = aead
            aead
        }
    }

    private fun loadExistingKeyset(wrappingKey: SecretKey): KeysetHandle {
        val recovery = onCorruptedKeyset ?: return unwrapAndParseKeyset(wrappingKey)
        return try {
            unwrapAndParseKeyset(wrappingKey)
        } catch (_: GeneralSecurityException) {
            recovery()
            generateAndPersistFreshKeyset(wrappingKey)
        } catch (_: IOException) {
            recovery()
            generateAndPersistFreshKeyset(wrappingKey)
        } catch (_: IllegalArgumentException) {
            recovery()
            generateAndPersistFreshKeyset(wrappingKey)
        }
    }

    private fun resolveAeadPrimitive(
        handle: KeysetHandle,
        wrappingKey: SecretKey,
    ): Aead {
        val recovery =
            onCorruptedKeyset
                ?: return handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        return try {
            handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        } catch (_: GeneralSecurityException) {
            recovery()
            generateAndPersistFreshKeyset(wrappingKey)
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }
    }

    private fun unwrapAndParseKeyset(wrappingKey: SecretKey): KeysetHandle {
        val serializedKeyset =
            DatabaseMasterKeyPolicy.unwrapWithSecretKey(
                secretKey = wrappingKey,
                envelope = keysetFile.readBytes(),
            )
        return try {
            TinkProtoKeysetFormat.parseKeyset(serializedKeyset, InsecureSecretKeyAccess.get())
        } finally {
            SecretMemory.zeroize(serializedKeyset)
        }
    }

    private fun generateAndPersistFreshKeyset(wrappingKey: SecretKey): KeysetHandle {
        val freshHandle =
            KeysetHandle
                .newBuilder()
                .addEntry(
                    KeysetHandle
                        .generateEntryFromParameters(PredefinedAeadParameters.AES256_GCM)
                        .withRandomId()
                        .makePrimary(),
                ).build()
        val serializedKeyset =
            TinkProtoKeysetFormat.serializeKeyset(
                freshHandle,
                InsecureSecretKeyAccess.get(),
            )
        try {
            val wrapped = DatabaseMasterKeyPolicy.wrapWithSecretKey(wrappingKey, serializedKeyset)
            writeBytesAtomically(keysetFile, wrapped)
        } finally {
            SecretMemory.zeroize(serializedKeyset)
        }
        return freshHandle
    }
}
