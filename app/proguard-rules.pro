# Strip debug and verbose Android Log calls in release builds (SPEC Section 5.3)
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}

# Keep SQLCipher native bindings
-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class net.zetetic.database.** { *; }
