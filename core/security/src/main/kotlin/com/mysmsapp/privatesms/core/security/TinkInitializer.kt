package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.hybrid.HybridConfig
import com.google.crypto.tink.mac.MacConfig
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Registers Google Tink primitives required by the dual-slot streaming backup envelope
 * and hybrid public-key unattended backup envelope:
 * - [StreamingAeadConfig] (`AES256_GCM_HKDF_1MB` payload encryption)
 * - [AeadConfig] (`AES256_GCM` KEK keyset wrapping)
 * - [MacConfig] (`HMAC_SHA256_256BITTAG` header key-commitment tag)
 * - [HybridConfig] (HPKE / ECIES-AEAD-HKDF hybrid public-key DEK wrapping)
 */
object TinkInitializer {
    private val initialized = AtomicBoolean(false)

    fun ensureRegistered() {
        if (initialized.get()) return
        synchronized(this) {
            if (!initialized.get()) {
                StreamingAeadConfig.register()
                AeadConfig.register()
                MacConfig.register()
                HybridConfig.register()
                initialized.set(true)
            }
        }
    }
}
