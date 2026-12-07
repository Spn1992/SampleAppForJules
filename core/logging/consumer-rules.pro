# Module consumer ProGuard/R8 rules (SPEC.md Section 5.3, SECURITY.md Threat 11)
# Strip AppLogger / PrivacySafeLogger logcat calls in release builds while preserving DiagnosticLogger buffer APIs.
-assumenosideeffects class com.mysmsapp.privatesms.core.logging.AppLogger {
    public void info(...);
    public void warn(...);
    public void error(...);
}
-assumenosideeffects class com.mysmsapp.privatesms.core.logging.AppLogger$DefaultImpls {
    public static void info$default(...);
    public static void warn$default(...);
    public static void error$default(...);
}
-assumenosideeffects class com.mysmsapp.privatesms.core.logging.PrivacySafeLogger {
    public void info(...);
    public void warn(...);
    public void error(...);
    public static void info$default(...);
    public static void warn$default(...);
    public static void error$default(...);
}

# Strip all non-fatal android.util.Log calls in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
}
