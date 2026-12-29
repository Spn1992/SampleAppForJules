package com.mysmsapp.privatesms.testing;

/**
 * Pure-JDK configuration constants and JAR location anchor for {@link UnitTestTimeoutWatchdogListener}.
 * Kept free of JUnit Platform types so Gradle convention plugins can locate the watchdog JAR at
 * configuration time without requiring junit-platform-launcher on the plugin runtime classpath.
 */
public final class UnitTestWatchdogConfig {

    public static final String PER_TEST_TIMEOUT_SECONDS_PROPERTY =
            "privatesms.unitTest.perTestTimeoutSeconds";
    public static final String WATCHDOG_TIMEOUT_MS_PROPERTY =
            "privatesms.unitTest.watchdogTimeoutMs";
    public static final String WATCHDOG_REPORT_DIR_PROPERTY =
            "privatesms.unitTest.watchdogReportDir";
    public static final long DEFAULT_PER_TEST_TIMEOUT_SECONDS = 120L;
    public static final String REPORT_FILE_PREFIX = "WATCHDOG-TIMEOUT-";
    public static final String REPORT_FILE_SUFFIX = ".txt";

    private UnitTestWatchdogConfig() {}
}
