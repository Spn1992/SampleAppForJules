package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

class KeystoreKeyPolicyTest {
    @Test
    fun `default database master key policy disables user and biometric authentication`() {
        val policy = DatabaseMasterKeyPolicy()
        assertFalse(policy.userAuthenticationRequired)
        assertEquals(256, policy.keySizeBits)
        assertEquals(128, policy.gcmTagLengthBits)
    }

    @Test
    fun `policy rejects binding SQLCipher master key to user authentication`() {
        assertThrows(IllegalArgumentException::class.java) {
            DatabaseMasterKeyPolicy(userAuthenticationRequired = true)
        }
    }

    @Test
    fun `AES-256-GCM envelope wraps unwraps and rejects tampered ciphertext`() {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val rawDbKey = DatabaseMasterKeyPolicy.generateRandomDatabaseKey()
        assertEquals(32, rawDbKey.size)

        val envelope = DatabaseMasterKeyPolicy.wrapWithSecretKey(wrappingKey, rawDbKey)
        val unwrapped = DatabaseMasterKeyPolicy.unwrapWithSecretKey(wrappingKey, envelope)
        assertArrayEquals(rawDbKey, unwrapped)

        val tampered = envelope.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 0xFF).toByte() }
        assertThrows(AEADBadTagException::class.java) {
            DatabaseMasterKeyPolicy.unwrapWithSecretKey(wrappingKey, tampered)
        }
    }
}
