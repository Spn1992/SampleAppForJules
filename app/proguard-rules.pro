-keep class net.zetetic.database.** { *; }
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}
