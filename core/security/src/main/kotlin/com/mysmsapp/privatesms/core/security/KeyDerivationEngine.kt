package com.mysmsapp.privatesms.core.security

import kotlinx.serialization.Serializable
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

@Serializable
enum class KdfAlgorithm {
    ARGON2ID,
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
                require(argon2MemoryKiB >= MIN_ARGON2_MEMORY_KIB) {
                    "Argon2id memoryKiB must be at least $MIN_ARGON2_MEMORY_KIB KiB"
                }
                require(argon2Iterations >= MIN_ARGON2_ITERATIONS) {
                    "Argon2id iterations must be at least $MIN_ARGON2_ITERATIONS"
                }
                require(argon2Parallelism >= 1) {
                    "Argon2id parallelism must be >= 1"
                }
            }
            KdfAlgorithm.PBKDF2_HMAC_SHA256 -> {
                require(pbkdf2Iterations >= MIN_PBKDF2_ITERATIONS) {
                    "PBKDF2-HMAC-SHA256 requires at least $MIN_PBKDF2_ITERATIONS iterations"
                }
            }
        }
    }

    companion object {
        const val SALT_BYTES = 16
        const val KEY_BYTES = 32
        const val MIN_ARGON2_MEMORY_KIB = 19_456
        const val DEFAULT_ARGON2_MEMORY_KIB = 65_536
        const val MIN_ARGON2_ITERATIONS = 2
        const val DEFAULT_ARGON2_ITERATIONS = 3
        const val DEFAULT_ARGON2_PARALLELISM = 2
        const val MIN_PBKDF2_ITERATIONS = 600_000
    }
}

object KeyDerivationEngine {
    private val secureRandom = SecureRandom()

    fun generateSalt(lengthBytes: Int = KdfSpec.SALT_BYTES): ByteArray {
        require(lengthBytes >= KdfSpec.SALT_BYTES) {
            "Salt must be at least ${KdfSpec.SALT_BYTES} bytes"
        }
        val salt = ByteArray(lengthBytes)
        secureRandom.nextBytes(salt)
        return salt
    }

    fun deriveKey(
        secret: CharArray,
        salt: ByteArray,
        spec: KdfSpec = KdfSpec(),
    ): ByteArray {
        require(secret.isNotEmpty()) { "Secret must not be empty" }
        require(salt.size >= KdfSpec.SALT_BYTES) {
            "Salt must be at least ${KdfSpec.SALT_BYTES} bytes"
        }
        return when (spec.algorithm) {
            KdfAlgorithm.ARGON2ID -> deriveArgon2id(secret, salt, spec)
            KdfAlgorithm.PBKDF2_HMAC_SHA256 -> derivePbkdf2(secret, salt, spec.pbkdf2Iterations)
        }
    }

    private fun deriveArgon2id(
        secret: CharArray,
        salt: ByteArray,
        spec: KdfSpec,
    ): ByteArray {
        val secretBytes = charsToUtf8Bytes(secret)
        try {
            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt.copyOf())
                .withMemoryAsKB(spec.argon2MemoryKiB)
                .withIterations(spec.argon2Iterations)
                .withParallelism(spec.argon2Parallelism)
                .build()
            val generator = Argon2BytesGenerator()
            generator.init(params)
            val derived = ByteArray(KdfSpec.KEY_BYTES)
            generator.generateBytes(secretBytes, derived, 0, derived.size)
            return derived
        } finally {
            Arrays.fill(secretBytes, 0.toByte())
        }
    }

    private fun derivePbkdf2(
        secret: CharArray,
        salt: ByteArray,
        iterations: Int,
    ): ByteArray {
        require(iterations >= KdfSpec.MIN_PBKDF2_ITERATIONS) {
            "PBKDF2-HMAC-SHA256 requires at least ${KdfSpec.MIN_PBKDF2_ITERATIONS} iterations"
        }
        val keySpec = PBEKeySpec(secret, salt, iterations, KdfSpec.KEY_BYTES * 8)
        try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            return factory.generateSecret(keySpec).encoded
        } finally {
            keySpec.clearPassword()
        }
    }

    private fun charsToUtf8Bytes(chars: CharArray): ByteArray {
        val byteBuffer: ByteBuffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars))
        val bytes = ByteArray(byteBuffer.remaining())
        byteBuffer.get(bytes)
        if (byteBuffer.hasArray()) {
            Arrays.fill(byteBuffer.array(), 0.toByte())
        }
        return bytes
    }
}
