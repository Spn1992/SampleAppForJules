# Module consumer ProGuard/R8 rules
# Narrow Tink keeps scoped strictly to primitives registered in TinkInitializer and used by DualSlotEnvelopeManager:
# - StreamingAeadConfig (AesGcmHkdfStreamingKeyManager / AES256_GCM_HKDF_1MB)
# - AeadConfig (AesGcmKeyManager / AES256_GCM)
# - MacConfig (HmacKeyManager / HMAC_SHA256_256BITTAG)
-keep class com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKeyManager { *; }
-keep class com.google.crypto.tink.aead.AesGcmKeyManager { *; }
-keep class com.google.crypto.tink.mac.HmacKeyManager { *; }

# Keep shaded Protobuf Javalite reflective message fields only for active keyset & primitive protos
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite {
    <fields>;
}
-keep class com.google.crypto.tink.proto.AesGcmHkdfStreamingKey,
            com.google.crypto.tink.proto.AesGcmHkdfStreamingKeyFormat,
            com.google.crypto.tink.proto.AesGcmHkdfStreamingParams,
            com.google.crypto.tink.proto.AesGcmKey,
            com.google.crypto.tink.proto.AesGcmKeyFormat,
            com.google.crypto.tink.proto.HmacKey,
            com.google.crypto.tink.proto.HmacKeyFormat,
            com.google.crypto.tink.proto.HmacParams,
            com.google.crypto.tink.proto.EncryptedKeyset,
            com.google.crypto.tink.proto.Keyset,
            com.google.crypto.tink.proto.Keyset$Key,
            com.google.crypto.tink.proto.KeysetInfo,
            com.google.crypto.tink.proto.KeysetInfo$KeyInfo,
            com.google.crypto.tink.proto.KeyData {
    <fields>;
}

# Keep Argon2kt JNI bindings
-keep class com.lambdapioneer.argon2kt.** { *; }
-dontwarn android.crypto.hpke.Hpke
-dontwarn android.crypto.hpke.Message
