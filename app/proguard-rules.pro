# Strip debug/verbose Log calls in release builds (Spec Section 5.3)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Keep SQLCipher JNI entrypoints
-keep class net.zetetic.database.sqlcipher.** { *; }
