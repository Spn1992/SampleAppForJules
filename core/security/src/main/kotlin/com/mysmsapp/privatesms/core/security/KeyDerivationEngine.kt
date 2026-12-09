package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.subtle.Hkdf
import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import com.lambdapioneer.argon2kt.Argon2Version
import kotlinx.serialization.Serializable
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

@Serializable
enum class KdfAlgorithm {
    ARGON2ID,
    PBKDF2_HMAC_SHA256,
}

enum class KdfBackend {
    ARGON2KT_NATIVE,
    BOUNCYCASTLE_ARGON2ID,
    PBKDF2_HMAC_SHA256,
}

@Serializable
data class KdfSpec(
    val algorithm: KdfAlgorithm = KdfAlgorithm.ARGON2ID,
    val argon2MemoryKiB: Int = DEFAULT_ARGON2_MEMORY_KIB,
    val argon2Iterations: Int = DEFAULT_ARGON2_ITERATIONS,
    val argon2Parallelism: Int = DEFAULT_ARGON2_PARALLELISM,
    val pbkdf2Iterations: Int = MIN_PBKDF2_ITERATIONS,
) {
    init {
        when (algorithm) {
            KdfAlgorithm.ARGON2ID -> {
                require(argon2MemoryKiB in MIN_ARGON2_MEMORY_KIB..MAX_ARGON2_MEMORY_KIB) {
                    "Argon2id memoryKiB must be in [$MIN_ARGON2_MEMORY_KIB..$MAX_ARGON2_MEMORY_KIB] KiB"
                }
                require(argon2Iterations in MIN_ARGON2_ITERATIONS..MAX_ARGON2_ITERATIONS) {
                    "Argon2id iterations must be in [$MIN_ARGON2_ITERATIONS..$MAX_ARGON2_ITERATIONS]"
                }
                require(argon2Parallelism in MIN_ARGON2_PARALLELISM..MAX_ARGON2_PARALLELISM) {
                    "Argon2id parallelism must be in [$MIN_ARGON2_PARALLELISM..$MAX_ARGON2_PARALLELISM]"
                }
            }
            KdfAlgorithm.PBKDF2_HMAC_SHA256 -> {
                require(pbkdf2Iterations in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
                    "PBKDF2-HMAC-SHA256 iterations must be in [$MIN_PBKDF2_ITERATIONS..$MAX_PBKDF2_ITERATIONS]"
                }
            }
        }
    }

    fun validateForHeaderOrThrow() {
        when (algorithm) {
            KdfAlgorithm.ARGON2ID -> {
                if (argon2MemoryKiB !in MIN_ARGON2_MEMORY_KIB..MAX_ARGON2_MEMORY_KIB) {
                    throw GeneralSecurityException(
                        "Argon2id memoryKiB=$argon2MemoryKiB outside allowed range [$MIN_ARGON2_MEMORY_KIB..$MAX_ARGON2_MEMORY_KIB]"
                    )
                }
                if (argon2Iterations !in MIN_ARGON2_ITERATIONS..MAX_ARGON2_ITERATIONS) {
                    throw GeneralSecurityException(
                        "Argon2id iterations=$argon2Iterations outside allowed range [$MIN_ARGON2_ITERATIONS..$MAX_ARGON2_ITERATIONS]"
                    )
                }
                if (argon2Parallelism !in MIN_ARGON2_PARALLELISM..MAX_ARGON2_PARALLELISM) {
                    throw GeneralSecurityException(
                        "Argon2id parallelism=$argon2Parallelism outside allowed range [$MIN_ARGON2_PARALLELISM..$MAX_ARGON2_PARALLELISM]"
                    )
                }
            }
            KdfAlgorithm.PBKDF2_HMAC_SHA256 -> {
                if (pbkdf2Iterations !in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
                    throw GeneralSecurityException(
                        "PBKDF2 iterations=$pbkdf2Iterations outside allowed range [$MIN_PBKDF2_ITERATIONS..$MAX_PBKDF2_ITERATIONS]"
                    )
                }
            }
        }
    }

    companion object {
        const val SALT_BYTES = 16
        const val KEY_BYTES = 32
        const val MIN_ARGON2_MEMORY_KIB = 16_384
        const val DEFAULT_ARGON2_MEMORY_KIB = 65_536
        const val MAX_ARGON2_MEMORY_KIB = 262_144
        const val MIN_ARGON2_ITERATIONS = 2
        const val DEFAULT_ARGON2_ITERATIONS = 3
        const val MAX_ARGON2_ITERATIONS = 16
        const val MIN_ARGON2_PARALLELISM = 1
        const val DEFAULT_ARGON2_PARALLELISM = 2
        const val MAX_ARGON2_PARALLELISM = 8
        const val MIN_PBKDF2_ITERATIONS = 600_000
        const val MAX_PBKDF2_ITERATIONS = 5_000_000
    }
}

class DerivedKekResult(
    val kekBytes: ByteArray,
    val effectiveSpec: KdfSpec,
    val backendUsed: KdfBackend,
)

fun interface Argon2idEngine {
    fun derive(
        passwordUtf8: ByteArray,
        salt: ByteArray,
        memoryKiB: Int,
        iterations: Int,
        parallelism: Int,
        outputLength: Int,
    ): ByteArray
}

/**
 * Tier 1: Off-heap native Android JNI Argon2id (RFC 9106 v1.3, 16 KB ELF aligned via `argon2kt`).
 * Never allocates the 64 MiB Argon2 work memory on the JVM heap.
 */
object Argon2KtNativeEngine : Argon2idEngine {
    override fun derive(
        passwordUtf8: ByteArray,
        salt: ByteArray,
        memoryKiB: Int,
        iterations: Int,
        parallelism: Int,
        outputLength: Int,
    ): ByteArray {
        val argon2Kt = Argon2Kt()
        val result = argon2Kt.hash(
            mode = Argon2Mode.ARGON2_ID,
            password = passwordUtf8,
            salt = salt,
            tCostInIterations = iterations,
            mCostInKibibyte = memoryKiB,
            parallelism = parallelism,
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

/**
 * Tier 2: Pure-JVM BouncyCastle Argon2id fallback (RFC 9106 v1.3 byte-identical to `argon2kt`).
 */
object BouncyCastleArgon2Engine : Argon2idEngine {
    override fun derive(
        passwordUtf8: ByteArray,
        salt: ByteArray,
        memoryKiB: Int,
        iterations: Int,
        parallelism: Int,
        outputLength: Int,
    ): ByteArray {
        val saltCopy = salt.copyOf()
        val builder = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(saltCopy)
            .withMemoryAsKB(memoryKiB)
            .withIterations(iterations)
            .withParallelism(parallelism)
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
 * Injectable KDF implementation backing [KeyDerivationEngine]:
 * - Slot 1 (Passphrase): Tier 1 native `Argon2KtNativeEngine` -> Tier 2 `BouncyCastleArgon2Engine` ->
 *   Tier 3 600,000-iteration `PBKDF2WithHmacSHA256`.
 * - Slot 2 (256-bit Recovery Key): Tink `HKDF-SHA256` with domain-separated `backupId` info.
 */
class KeyDerivationProvider(
    private val nativeArgon2Engine: Argon2idEngine = Argon2KtNativeEngine,
    private val jvmArgon2Engine: Argon2idEngine = BouncyCastleArgon2Engine,
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    fun generateSalt(lengthBytes: Int = KdfSpec.SALT_BYTES): ByteArray {
        require(lengthBytes >= KdfSpec.SALT_BYTES) {
            "Salt must be at least ${KdfSpec.SALT_BYTES} bytes"
        }
        val salt = ByteArray(lengthBytes)
        secureRandom.nextBytes(salt)
        return salt
    }

    /**
     * Derives a new 256-bit Slot 1 KEK for encryption, transparently cascading through:
     * 1. Native JNI `Argon2KtNativeEngine` (off-heap)
     * 2. Pure-JVM `BouncyCastleArgon2Engine`
     * 3. 600,000-iteration `PBKDF2WithHmacSHA256`
     *
     * Returns both the derived KEK bytes and the [KdfSpec] that was actually executed so the
     * archive header records the exact parameters needed for restore.
     */
    fun deriveNewPassphraseKek(
        secret: CharArray,
        salt: ByteArray,
        requestedSpec: KdfSpec = KdfSpec(),
    ): DerivedKekResult {
        validateSecretAndSalt(secret, salt)
        requestedSpec.validateForHeaderOrThrow()

        if (requestedSpec.algorithm == KdfAlgorithm.PBKDF2_HMAC_SHA256) {
            val kek = derivePbkdf2(secret, salt, requestedSpec.pbkdf2Iterations)
            return DerivedKekResult(
                kekBytes = kek,
                effectiveSpec = requestedSpec,
                backendUsed = KdfBackend.PBKDF2_HMAC_SHA256,
            )
        }

        val secretBytes = SecretMemory.charArrayToUtf8Bytes(secret)
        try {
            // Tier 1: Native Android JNI Argon2Kt (off-heap, 16 KB ELF aligned)
            try {
                val kek = nativeArgon2Engine.derive(
                    passwordUtf8 = secretBytes,
                    salt = salt,
                    memoryKiB = requestedSpec.argon2MemoryKiB,
                    iterations = requestedSpec.argon2Iterations,
                    parallelism = requestedSpec.argon2Parallelism,
                    outputLength = KdfSpec.KEY_BYTES,
                )
                return DerivedKekResult(
                    kekBytes = kek,
                    effectiveSpec = requestedSpec,
                    backendUsed = KdfBackend.ARGON2KT_NATIVE,
                )
            } catch (_: LinkageError) {
                // Expected on non-Android host JVMs or devices where native JNI fails to load.
            } catch (_: Exception) {
                // Fall through to pure-JVM RFC 9106 Argon2id.
            }

            // Tier 2: Pure-JVM BouncyCastle Argon2BytesGenerator (RFC 9106 byte-identical)
            try {
                val kek = jvmArgon2Engine.derive(
                    passwordUtf8 = secretBytes,
                    salt = salt,
                    memoryKiB = requestedSpec.argon2MemoryKiB,
                    iterations = requestedSpec.argon2Iterations,
                    parallelism = requestedSpec.argon2Parallelism,
                    outputLength = KdfSpec.KEY_BYTES,
                )
                return DerivedKekResult(
                    kekBytes = kek,
                    effectiveSpec = requestedSpec,
                    backendUsed = KdfBackend.BOUNCYCASTLE_ARGON2ID,
                )
            } catch (_: Throwable) {
                // Fall through to 600,000-iteration PBKDF2-HMAC-SHA256 fallback.
            }

            // Tier 3: 600,000-iteration PBKDF2-HMAC-SHA256 last-resort fallback
            val pbkdf2Iterations = requestedSpec.pbkdf2Iterations.coerceAtLeast(KdfSpec.MIN_PBKDF2_ITERATIONS)
            val kek = derivePbkdf2(secret, salt, pbkdf2Iterations)
            val fallbackSpec = KdfSpec(
                algorithm = KdfAlgorithm.PBKDF2_HMAC_SHA256,
                pbkdf2Iterations = pbkdf2Iterations,
            )
            return DerivedKekResult(
                kekBytes = kek,
                effectiveSpec = fallbackSpec,
                backendUsed = KdfBackend.PBKDF2_HMAC_SHA256,
            )
        } finally {
            SecretMemory.zeroize(secretBytes)
        }
    }

    /**
     * Derives a 256-bit Slot 1 KEK matching the exact [spec] recorded in an archive header.
     */
    fun deriveKey(
        secret: CharArray,
        salt: ByteArray,
        spec: KdfSpec = KdfSpec(),
    ): ByteArray {
        validateSecretAndSalt(secret, salt)
        spec.validateForHeaderOrThrow()
        return when (spec.algorithm) {
            KdfAlgorithm.ARGON2ID -> deriveArgon2idFromHeader(secret, salt, spec)
            KdfAlgorithm.PBKDF2_HMAC_SHA256 -> derivePbkdf2(secret, salt, spec.pbkdf2Iterations)
        }
    }

    /**
     * Derives a 256-bit Slot 2 KEK from a 256-bit printable [RecoveryKey] via Tink `HKDF-SHA256`.
     */
    fun deriveRecoveryKeyKek(
        recoveryKey: RecoveryKey,
        salt: ByteArray,
        backupId: UUID,
    ): ByteArray {
        if (salt.size != KdfSpec.SALT_BYTES) {
            throw GeneralSecurityException("Recovery HKDF salt must be ${KdfSpec.SALT_BYTES} bytes, got ${salt.size}")
        }
        val info = buildRecoveryHkdfInfo(backupId)
        return recoveryKey.withRawBytes { rawKeyBytes ->
            Hkdf.computeHkdf(
                HKDF_HMAC_SHA256,
                rawKeyBytes,
                salt,
                info,
                KdfSpec.KEY_BYTES,
            )
        }
    }

    private fun deriveArgon2idFromHeader(
        secret: CharArray,
        salt: ByteArray,
        spec: KdfSpec,
    ): ByteArray {
        val secretBytes = SecretMemory.charArrayToUtf8Bytes(secret)
        try {
            return try {
                nativeArgon2Engine.derive(
                    passwordUtf8 = secretBytes,
                    salt = salt,
                    memoryKiB = spec.argon2MemoryKiB,
                    iterations = spec.argon2Iterations,
                    parallelism = spec.argon2Parallelism,
                    outputLength = KdfSpec.KEY_BYTES,
                )
            } catch (_: Throwable) {
                try {
                    jvmArgon2Engine.derive(
                        passwordUtf8 = secretBytes,
                        salt = salt,
                        memoryKiB = spec.argon2MemoryKiB,
                        iterations = spec.argon2Iterations,
                        parallelism = spec.argon2Parallelism,
                        outputLength = KdfSpec.KEY_BYTES,
                    )
                } catch (fallbackError: Throwable) {
                    throw GeneralSecurityException(
                        "Failed to derive Argon2id KEK across native and JVM providers",
                        fallbackError,
                    )
                }
            }
        } finally {
            SecretMemory.zeroize(secretBytes)
        }
    }

    private fun derivePbkdf2(
        secret: CharArray,
        salt: ByteArray,
        iterations: Int,
    ): ByteArray {
        require(iterations in KdfSpec.MIN_PBKDF2_ITERATIONS..KdfSpec.MAX_PBKDF2_ITERATIONS) {
            "PBKDF2-HMAC-SHA256 requires iterations in [${KdfSpec.MIN_PBKDF2_ITERATIONS}..${KdfSpec.MAX_PBKDF2_ITERATIONS}]"
        }
        val charsCopy = secret.copyOf()
        val keySpec = PBEKeySpec(charsCopy, salt, iterations, KdfSpec.KEY_BYTES * 8)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val encoded = factory.generateSecret(keySpec).encoded
                ?: throw GeneralSecurityException("PBKDF2WithHmacSHA256 returned null key bytes")
            if (encoded.size != KdfSpec.KEY_BYTES) {
                SecretMemory.zeroize(encoded)
                throw GeneralSecurityException("Unexpected PBKDF2 key length: ${encoded.size}")
            }
            encoded
        } catch (e: GeneralSecurityException) {
            throw e
        } catch (t: Throwable) {
            throw GeneralSecurityException("PBKDF2-HMAC-SHA256 key derivation failed", t)
        } finally {
            keySpec.clearPassword()
            SecretMemory.zeroize(charsCopy)
        }
    }

    private fun validateSecretAndSalt(secret: CharArray, salt: ByteArray) {
        require(secret.isNotEmpty()) { "Secret must not be empty" }
        require(salt.size >= KdfSpec.SALT_BYTES) {
            "Salt must be at least ${KdfSpec.SALT_BYTES} bytes"
        }
    }

    private fun buildRecoveryHkdfInfo(backupId: UUID): ByteArray {
        val prefix = RECOVERY_HKDF_DOMAIN_PREFIX.toByteArray(StandardCharsets.UTF_8)
        return ByteBuffer.allocate(prefix.size + 16)
            .put(prefix)
            .putLong(backupId.mostSignificantBits)
            .putLong(backupId.leastSignificantBits)
            .array()
    }

    companion object {
        const val RECOVERY_KDF_HKDF_SHA256 = "HKDF_SHA256"
        private const val HKDF_HMAC_SHA256 = "HMACSHA256"
        private const val RECOVERY_HKDF_DOMAIN_PREFIX = "psmsbak-v2-slot2-recovery-kek:"
    }
}

object KeyDerivationEngine {
    val defaultProvider: KeyDerivationProvider = KeyDerivationProvider()

    fun generateSalt(lengthBytes: Int = KdfSpec.SALT_BYTES): ByteArray =
        defaultProvider.generateSalt(lengthBytes)

    fun deriveNewPassphraseKek(
        secret: CharArray,
        salt: ByteArray,
        requestedSpec: KdfSpec = KdfSpec(),
    ): DerivedKekResult = defaultProvider.deriveNewPassphraseKek(secret, salt, requestedSpec)

    fun deriveKey(
        secret: CharArray,
        salt: ByteArray,
        spec: KdfSpec = KdfSpec(),
    ): ByteArray = defaultProvider.deriveKey(secret, salt, spec)

    fun deriveRecoveryKeyKek(
        recoveryKey: RecoveryKey,
        salt: ByteArray,
        backupId: UUID,
    ): ByteArray = defaultProvider.deriveRecoveryKeyKek(recoveryKey, salt, backupId)
}
