-keep class net.zetetic.database.** { *; }

# Strip debug/verbose logging in release builds (SPEC.md Section 5.3)
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}
