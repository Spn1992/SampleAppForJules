# Strip debug and verbose Android Log calls in release builds (SPEC.md Section 5.3)
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}

# Keep SQLCipher native bindings
-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class net.zetetic.database.** { *; }

# Tink 1.24.0 optionally probes Android API 36 Conscrypt HPKE classes at runtime
-dontwarn android.crypto.hpke.Hpke
-dontwarn android.crypto.hpke.Message
