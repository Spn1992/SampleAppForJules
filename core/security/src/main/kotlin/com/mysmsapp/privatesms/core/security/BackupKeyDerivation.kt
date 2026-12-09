package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.subtle.Hkdf
import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import com.lambdapioneer.argon2kt.Argon2Version
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton

enum class KdfFallbackPolicy {
    STRICT_ARGON2ID,
    USER_CONSENTED_PBKDF2_ONCE,
}

open class Argon2DerivationFailedException(
    message: String,
    cause: Throwable? = null,
) : GeneralSecurityException(message, cause)

class LowMemoryKdfFallbackRequiredException(
    val requestedMemoryKiB: Int,
    val recommendedRetryMemoryKiB: Int = Argon2idConfig.MIN_MEMORY_KIB,
    message: String = "Argon2id key derivation failed for $requestedMemoryKiB KiB; explicit user consent is required for 16 MiB Argon2id retry or one-time PBKDF2 fallback",
    cause: Throwable? = null,
) : Argon2DerivationFailedException(message, cause)

enum class Slot1KdfAlgorithm(val id: Byte) {
    ARGON2ID_V13(1),
    PBKDF2_HMAC_SHA256(2);

    companion object {
        fun fromId(id: Byte): Slot1KdfAlgorithm =
            entries.firstOrNull { it.id == id }
                ?: throw GeneralSecurityException("Unsupported Slot 1 KDF algorithm id: $id")
    }
}

enum class Slot2KdfAlgorithm(val id: Byte) {
    HKDF_SHA256(1);

    companion object {
        fun fromId(id: Byte): Slot2KdfAlgorithm =
            entries.firstOrNull { it.id == id }
                ?: throw GeneralSecurityException("Unsupported Slot 2 KDF algorithm id: $id")
    }
}

data class Argon2idConfig(
    val memoryKiB: Int = DEFAULT_MEMORY_KIB,
    val iterations: Int = DEFAULT_ITERATIONS,
    val parallelism: Int = DEFAULT_PARALLELISM,
) {
    fun validateOrThrow() {
        if (memoryKiB !in MIN_MEMORY_KIB..MAX_MEMORY_KIB) {
            throw GeneralSecurityException(
                "Argon2id memoryKiB=$memoryKiB outside allowed range [$MIN_MEMORY_KIB..$MAX_MEMORY_KIB]"
            )
        }
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
            throw GeneralSecurityException(
                "Argon2id iterations=$iterations outside allowed range [$MIN_ITERATIONS..$MAX_ITERATIONS]"
            )
        }
        if (parallelism !in MIN_PARALLELISM..MAX_PARALLELISM) {
            throw GeneralSecurityException(
                "Argon2id parallelism=$parallelism outside allowed range [$MIN_PARALLELISM..$MAX_PARALLELISM]"
            )
        }
    }

    companion object {
        const val DEFAULT_MEMORY_KIB = 65_536 // 64 MiB
        const val DEFAULT_ITERATIONS = 3
        const val DEFAULT_PARALLELISM = 2

        const val MIN_MEMORY_KIB = 16_384     // 16 MiB minimum anti-downgrade floor
        const val MAX_MEMORY_KIB = 262_144    // 256 MiB ceiling to prevent OOM DoS on restore
        const val MIN_ITERATIONS = 2
        const val MAX_ITERATIONS = 16
        const val MIN_PARALLELISM = 1
        const val MAX_PARALLELISM = 8
    }
}

data class Slot1KdfSpec(
    val algorithm: Slot1KdfAlgorithm,
    val memoryKiB: Int,
    val iterations: Int,
    val parallelism: Int,
) {
    fun validateOrThrow() {
        when (algorithm) {
            Slot1KdfAlgorithm.ARGON2ID_V13 -> {
                Argon2idConfig(
                    memoryKiB = memoryKiB,
                    iterations = iterations,
                    parallelism = parallelism,
                ).validateOrThrow()
            }
            Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256 -> {
                if (memoryKiB != 0 || parallelism != 1) {
                    throw GeneralSecurityException(
                        "Invalid PBKDF2 header parameters: memoryKiB=$memoryKiB, parallelism=$parallelism"
                    )
                }
                if (iterations !in BackupKeyDerivation.PBKDF2_MIN_ITERATIONS..BackupKeyDerivation.PBKDF2_MAX_ITERATIONS) {
                    throw GeneralSecurityException(
                        "PBKDF2 iterations=$iterations outside allowed range " +
                            "[${BackupKeyDerivation.PBKDF2_MIN_ITERATIONS}..${BackupKeyDerivation.PBKDF2_MAX_ITERATIONS}]"
                    )
                }
            }
        }
    }
}

class DerivedSlot1Kek(
    val kekBytes: ByteArray,
    val kdfSpec: Slot1KdfSpec,
    val backendUsed: Backend,
) {
    enum class Backend {
        ARGON2KT_NATIVE,
        BOUNCYCASTLE_ARGON2ID,
        PBKDF2_HMAC_SHA256,
    }
}

fun interface Argon2idEngine {
    fun derive(passwordUtf8: ByteArray, salt: ByteArray, config: Argon2idConfig, outputLength: Int): ByteArray
}

object Argon2KtNativeEngine : Argon2idEngine {
    override fun derive(
        passwordUtf8: ByteArray,
        salt: ByteArray,
        config: Argon2idConfig,
        outputLength: Int,
    ): ByteArray {
        val argon2Kt = Argon2Kt()
        val result = argon2Kt.hash(
            mode = Argon2Mode.ARGON2_ID,
            password = passwordUtf8,
            salt = salt,
            tCostInIterations = config.iterations,
            mCostInKibibyte = config.memoryKiB,
            parallelism = config.parallelism,
            hashLengthInBytes = outputLength,
            version = Argon2Version.V13,
        )
        return try {
            result.rawHashAsByteArray()
        } finally {
            SecretMemory.zeroize(result.rawHash)
            SecretMemory.zeroize(result.encodedOutput)
        }
    }
}

object BouncyCastleArgon2Engine : Argon2idEngine {
    override fun derive(
        passwordUtf8: ByteArray,
        salt: ByteArray,
        config: Argon2idConfig,
        outputLength: Int,
    ): ByteArray {
        val saltCopy = salt.copyOf()
        val builder = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(saltCopy)
            .withMemoryAsKB(config.memoryKiB)
            .withIterations(config.iterations)
            .withParallelism(config.parallelism)
        val params = builder.build()
        val derived = ByteArray(outputLength)
        return try {
            val generator = Argon2BytesGenerator()
            generator.init(params)
            generator.generateBytes(passwordUtf8, derived, 0, outputLength)
            derived
        } catch (t: Throwable) {
            SecretMemory.zeroize(derived)
            throw t
        } finally {
            params.clear()
            builder.clear()
            SecretMemory.zeroize(saltCopy)
        }
    }
}

/**
 * Derives 256-bit Key Encryption Keys (KEKs) for both backup envelope slots:
 * - Slot 1 (new backups): User passphrase + 16-byte random salt via native `Argon2Kt`
 *   (RFC 9106 Argon2id v1.3), falling back on [LinkageError] or [OutOfMemoryError] to pure-JVM
 *   BouncyCastle `Argon2BytesGenerator`, and failing closed with [Argon2DerivationFailedException] /
 *   [LowMemoryKdfFallbackRequiredException] under [KdfFallbackPolicy.STRICT_ARGON2ID] (never silently
 *   downgrading new backups to PBKDF2 unless explicit [KdfFallbackPolicy.USER_CONSENTED_PBKDF2_ONCE]
 *   consent is supplied).
 * - Slot 1 (legacy read-only unlock): Unlocks existing `ARGON2ID_V13` or legacy
 *   600,000+-iteration `PBKDF2_HMAC_SHA256` backup headers.
 * - Slot 2: Printable 256-bit [RecoveryKey] + 16-byte random salt via `HKDF-SHA256`.
 */
@Singleton
class BackupKeyDerivation(
    private val nativeArgon2Engine: Argon2idEngine = Argon2KtNativeEngine,
    private val jvmArgon2Engine: Argon2idEngine = BouncyCastleArgon2Engine,
    private val pbkdf2Iterations: Int = PBKDF2_DEFAULT_ITERATIONS,
) {
    @Inject
    constructor() : this(
        nativeArgon2Engine = Argon2KtNativeEngine,
        jvmArgon2Engine = BouncyCastleArgon2Engine,
        pbkdf2Iterations = PBKDF2_DEFAULT_ITERATIONS,
    )

    init {
        require(pbkdf2Iterations in PBKDF2_MIN_ITERATIONS..PBKDF2_MAX_ITERATIONS) {
            "PBKDF2 iterations must be in [$PBKDF2_MIN_ITERATIONS..$PBKDF2_MAX_ITERATIONS]"
        }
    }

    fun deriveNewSlot1PassphraseKek(
        passphrase: CharArray,
        salt: ByteArray,
        argon2Config: Argon2idConfig = Argon2idConfig(),
        kdfFallbackPolicy: KdfFallbackPolicy = KdfFallbackPolicy.STRICT_ARGON2ID,
    ): DerivedSlot1Kek {
        val passphraseCopy = passphrase.copyOf()
        var passwordUtf8: ByteArray? = null
        try {
            validatePassphraseAndSalt(passphraseCopy, salt)
            argon2Config.validateOrThrow()

            val encodedUtf8 = SecretMemory.charArrayToUtf8Bytes(passphraseCopy)
            passwordUtf8 = encodedUtf8

            // Tier 1: Native Android JNI Argon2Kt (16 KB ELF aligned).
            // Fall through to pure-JVM BouncyCastle Argon2id only on LinkageError or OutOfMemoryError.
            val nativeFailure: Throwable
            try {
                val kek = nativeArgon2Engine.derive(encodedUtf8, salt, argon2Config, KEK_LENGTH_BYTES)
                return DerivedSlot1Kek(
                    kekBytes = kek,
                    kdfSpec = Slot1KdfSpec(
                        algorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
                        memoryKiB = argon2Config.memoryKiB,
                        iterations = argon2Config.iterations,
                        parallelism = argon2Config.parallelism,
                    ),
                    backendUsed = DerivedSlot1Kek.Backend.ARGON2KT_NATIVE,
                )
            } catch (e: LinkageError) {
                // Expected on non-Android host JVMs or devices where native JNI fails to load.
                nativeFailure = e
            } catch (e: OutOfMemoryError) {
                // Fall through to pure-JVM RFC 9106 Argon2id implementation (or low-memory fallback).
                nativeFailure = e
            } catch (e: Argon2DerivationFailedException) {
                throw e
            } catch (t: Throwable) {
                throw Argon2DerivationFailedException(
                    "Native Argon2id Slot 1 key derivation failed; refusing silent PBKDF2 downgrade",
                    t,
                )
            }

            // Tier 2: Pure-JVM BouncyCastle Argon2BytesGenerator (RFC 9106 byte-identical to Argon2Kt).
            val jvmFailure: Throwable = try {
                val kek = jvmArgon2Engine.derive(encodedUtf8, salt, argon2Config, KEK_LENGTH_BYTES)
                return DerivedSlot1Kek(
                    kekBytes = kek,
                    kdfSpec = Slot1KdfSpec(
                        algorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
                        memoryKiB = argon2Config.memoryKiB,
                        iterations = argon2Config.iterations,
                        parallelism = argon2Config.parallelism,
                    ),
                    backendUsed = DerivedSlot1Kek.Backend.BOUNCYCASTLE_ARGON2ID,
                )
            } catch (e: Argon2DerivationFailedException) {
                throw e
            } catch (t: Throwable) {
                if (t !== nativeFailure) {
                    t.addSuppressed(nativeFailure)
                }
                t
            }

            // Tier 3: Never silently downgrade to PBKDF2 unless user explicitly consented for this backup.
            if (kdfFallbackPolicy != KdfFallbackPolicy.USER_CONSENTED_PBKDF2_ONCE) {
                throw LowMemoryKdfFallbackRequiredException(
                    requestedMemoryKiB = argon2Config.memoryKiB,
                    recommendedRetryMemoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                    cause = jvmFailure,
                )
            }

            val kek = derivePbkdf2HmacSha256(passphraseCopy, salt, pbkdf2Iterations)
            return DerivedSlot1Kek(
                kekBytes = kek,
                kdfSpec = Slot1KdfSpec(
                    algorithm = Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256,
                    memoryKiB = 0,
                    iterations = pbkdf2Iterations,
                    parallelism = 1,
                ),
                backendUsed = DerivedSlot1Kek.Backend.PBKDF2_HMAC_SHA256,
            )
        } finally {
            SecretMemory.zeroize(passwordUtf8)
            SecretMemory.zeroize(passphraseCopy)
        }
    }

    fun deriveSlot1KekFromHeader(
        passphrase: CharArray,
        salt: ByteArray,
        spec: Slot1KdfSpec,
    ): ByteArray {
        val passphraseCopy = passphrase.copyOf()
        try {
            validatePassphraseAndSalt(passphraseCopy, salt)
            spec.validateOrThrow()

            return when (spec.algorithm) {
                Slot1KdfAlgorithm.ARGON2ID_V13 -> {
                    val config = Argon2idConfig(
                        memoryKiB = spec.memoryKiB,
                        iterations = spec.iterations,
                        parallelism = spec.parallelism,
                    )
                    val passwordUtf8 = SecretMemory.charArrayToUtf8Bytes(passphraseCopy)
                    try {
                        val nativeFailure: Throwable
                        try {
                            return nativeArgon2Engine.derive(passwordUtf8, salt, config, KEK_LENGTH_BYTES)
                        } catch (e: LinkageError) {
                            nativeFailure = e
                        } catch (e: OutOfMemoryError) {
                            nativeFailure = e
                        } catch (e: Argon2DerivationFailedException) {
                            throw e
                        } catch (t: Throwable) {
                            throw Argon2DerivationFailedException(
                                "Failed to derive Argon2id Slot 1 KEK via native provider",
                                t,
                            )
                        }

                        try {
                            jvmArgon2Engine.derive(passwordUtf8, salt, config, KEK_LENGTH_BYTES)
                        } catch (e: Argon2DerivationFailedException) {
                            throw e
                        } catch (fallbackError: Throwable) {
                            if (fallbackError !== nativeFailure) {
                                fallbackError.addSuppressed(nativeFailure)
                            }
                            throw Argon2DerivationFailedException(
                                "Failed to derive Argon2id Slot 1 KEK across native and JVM providers",
                                fallbackError,
                            )
                        }
                    } finally {
                        SecretMemory.zeroize(passwordUtf8)
                    }
                }
                Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256 -> {
                    derivePbkdf2HmacSha256(passphraseCopy, salt, spec.iterations)
                }
            }
        } finally {
            SecretMemory.zeroize(passphraseCopy)
        }
    }

    fun deriveSlot2RecoveryKek(
        recoveryKey: RecoveryKey,
        salt: ByteArray,
        backupId: UUID,
    ): ByteArray {
        if (salt.size != SALT_LENGTH_BYTES) {
            throw GeneralSecurityException("Slot 2 HKDF salt must be $SALT_LENGTH_BYTES bytes, got ${salt.size}")
        }
        val info = buildSlot2HkdfInfo(backupId)
        return recoveryKey.withRawBytes { rawKeyBytes ->
            Hkdf.computeHkdf(
                HKDF_HMAC_SHA256,
                rawKeyBytes,
                salt,
                info,
                KEK_LENGTH_BYTES,
            )
        }
    }

    private fun derivePbkdf2HmacSha256(
        passphrase: CharArray,
        salt: ByteArray,
        iterations: Int,
    ): ByteArray {
        val charsCopy = passphrase.copyOf()
        val pbeSpec = PBEKeySpec(charsCopy, salt, iterations, KEK_LENGTH_BYTES * 8)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val secretKey = factory.generateSecret(pbeSpec)
            val encoded = secretKey.encoded
                ?: throw GeneralSecurityException("PBKDF2WithHmacSHA256 returned null key bytes")
            if (encoded.size != KEK_LENGTH_BYTES) {
                SecretMemory.zeroize(encoded)
                throw GeneralSecurityException("Unexpected PBKDF2 key length: ${encoded.size}")
            }
            encoded
        } catch (e: GeneralSecurityException) {
            throw e
        } catch (t: Throwable) {
            throw GeneralSecurityException("PBKDF2-HMAC-SHA256 key derivation failed", t)
        } finally {
            pbeSpec.clearPassword()
            SecretMemory.zeroize(charsCopy)
        }
    }

    private fun validatePassphraseAndSalt(passphrase: CharArray, salt: ByteArray) {
        if (passphrase.isEmpty() || passphrase.all { it == '\u0000' }) {
            throw GeneralSecurityException("Backup passphrase must not be empty or zeroized")
        }
        if (salt.size != SALT_LENGTH_BYTES) {
            throw GeneralSecurityException("Slot 1 salt must be $SALT_LENGTH_BYTES bytes, got ${salt.size}")
        }
    }

    private fun buildSlot2HkdfInfo(backupId: UUID): ByteArray {
        val prefix = SLOT2_HKDF_DOMAIN_PREFIX.toByteArray(StandardCharsets.UTF_8)
        return ByteBuffer.allocate(prefix.size + 16)
            .put(prefix)
            .putLong(backupId.mostSignificantBits)
            .putLong(backupId.leastSignificantBits)
            .array()
    }

    companion object {
        const val SALT_LENGTH_BYTES = 16
        const val KEK_LENGTH_BYTES = 32
        const val PBKDF2_DEFAULT_ITERATIONS = 600_000
        const val PBKDF2_MIN_ITERATIONS = 600_000
        const val PBKDF2_MAX_ITERATIONS = 5_000_000

        private const val HKDF_HMAC_SHA256 = "HMACSHA256"
        private const val SLOT2_HKDF_DOMAIN_PREFIX = "privatesms-backup-v1-slot2-kek:"
    }
}
