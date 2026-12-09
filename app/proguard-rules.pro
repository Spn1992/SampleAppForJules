# Strip all non-fatal Android Log calls across app and library dependencies in release builds (SPEC.md Section 5.3, SECURITY.md Threat 11)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
}

# Keep SQLCipher native bindings
-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class net.zetetic.database.** { *; }

# Tink 1.24.0 optionally probes Android API 36 Conscrypt HPKE classes at runtime
-dontwarn android.crypto.hpke.Hpke
-dontwarn android.crypto.hpke.Message
