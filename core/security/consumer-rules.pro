# Module consumer ProGuard/R8 rules
# Scope Tink retention strictly to primitives registered in TinkInitializer and DualSlotEnvelopeManager:
# - StreamingAead (AES256_GCM_HKDF_1MB)
# - Aead (AES256_GCM KEK keyset wrapping)
# - Mac (HMAC_SHA256_256BITTAG header commitment)
-keep class com.google.crypto.tink.streamingaead.StreamingAeadConfig {
    public static void register();
}
-keep class com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKeyManager { *; }
-keep class com.google.crypto.tink.aead.AeadConfig {
    public static void register();
}
-keep class com.google.crypto.tink.aead.AesGcmKeyManager { *; }
-keep class com.google.crypto.tink.mac.MacConfig {
    public static void register();
}
-keep class com.google.crypto.tink.mac.HmacKeyManager { *; }

# Keep shaded Protobuf GeneratedMessageLite reflective fields on reachable message classes
# and scope explicit Tink proto message keeps to encrypted keysets and AES-GCM/HKDF/HMAC envelopes.
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite {
    <fields>;
}
-keep class com.google.crypto.tink.proto.Keyset,
            com.google.crypto.tink.proto.Keyset$Key,
            com.google.crypto.tink.proto.EncryptedKeyset,
            com.google.crypto.tink.proto.KeysetInfo,
            com.google.crypto.tink.proto.KeysetInfo$KeyInfo,
            com.google.crypto.tink.proto.KeyData,
            com.google.crypto.tink.proto.KeyTemplate,
            com.google.crypto.tink.proto.AesGcmHkdfStreamingKey,
            com.google.crypto.tink.proto.AesGcmHkdfStreamingKeyFormat,
            com.google.crypto.tink.proto.AesGcmHkdfStreamingParams,
            com.google.crypto.tink.proto.AesGcmKey,
            com.google.crypto.tink.proto.AesGcmKeyFormat,
            com.google.crypto.tink.proto.HmacKey,
            com.google.crypto.tink.proto.HmacKeyFormat,
            com.google.crypto.tink.proto.HmacParams {
    <fields>;
}

# Keep Argon2Kt JNI bindings
-keep class com.lambdapioneer.argon2kt.** { *; }

# Tink 1.24.0 optionally probes Android API 36 Conscrypt HPKE classes at runtime
-dontwarn android.crypto.hpke.Hpke
-dontwarn android.crypto.hpke.Message

