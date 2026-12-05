# Strip debug/verbose Log calls in release builds (SPEC.md Section 5.3)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Keep SQLCipher JNI entrypoints
-keep class net.zetetic.database.sqlcipher.** { *; }

# Tink 1.24.0 optional Android platform HPKE classes
-dontwarn android.crypto.hpke.**
