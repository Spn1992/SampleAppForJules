package com.mysmsapp.privatesms.testing;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Zero-dependency JUnit Platform {@link TestExecutionListener} that monitors every executing
 * JUnit 4 (junit-vintage-engine) and JUnit 5 (junit-jupiter-engine) test, writes a diagnostic
 * report with thread dump on timeout, and interrupts the stalled test thread.
 */
public final class UnitTestTimeoutWatchdogListener implements TestExecutionListener {

    public static final String PER_TEST_TIMEOUT_SECONDS_PROPERTY =
            UnitTestWatchdogConfig.PER_TEST_TIMEOUT_SECONDS_PROPERTY;
    public static final String WATCHDOG_TIMEOUT_MS_PROPERTY =
            UnitTestWatchdogConfig.WATCHDOG_TIMEOUT_MS_PROPERTY;
    public static final String WATCHDOG_REPORT_DIR_PROPERTY =
            UnitTestWatchdogConfig.WATCHDOG_REPORT_DIR_PROPERTY;
    public static final long DEFAULT_PER_TEST_TIMEOUT_SECONDS =
            UnitTestWatchdogConfig.DEFAULT_PER_TEST_TIMEOUT_SECONDS;
    public static final String REPORT_FILE_PREFIX =
            UnitTestWatchdogConfig.REPORT_FILE_PREFIX;
    public static final String REPORT_FILE_SUFFIX =
            UnitTestWatchdogConfig.REPORT_FILE_SUFFIX;

    private static final ScheduledExecutorService SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(
                    runnable -> {
                        Thread thread = new Thread(runnable, "privatesms-unit-test-watchdog");
                        thread.setDaemon(true);
                        return thread;
                    });

    private final Long explicitTimeoutMs;
    private final Path explicitReportDir;
    private final ConcurrentHashMap<String, ActiveTest> activeTests = new ConcurrentHashMap<>();

    public UnitTestTimeoutWatchdogListener() {
        this(null, null);
    }

    public UnitTestTimeoutWatchdogListener(long timeoutMs, Path reportDir) {
        this(Long.valueOf(timeoutMs), reportDir);
    }

    private UnitTestTimeoutWatchdogListener(Long explicitTimeoutMs, Path explicitReportDir) {
        this.explicitTimeoutMs = explicitTimeoutMs;
        this.explicitReportDir = explicitReportDir;
    }

    @Override
    public void executionStarted(TestIdentifier testIdentifier) {
        if (!testIdentifier.isTest()) {
            return;
        }
        long timeoutMs = resolveTimeoutMs();
        if (timeoutMs <= 0L) {
            return;
        }

        Thread testThread = Thread.currentThread();
        long startedAtNanos = System.nanoTime();
        String uniqueId = testIdentifier.getUniqueId();
        TestCoordinates coordinates = extractCoordinates(testIdentifier);

        ActiveTest activeTest = new ActiveTest(testThread, coordinates, startedAtNanos, timeoutMs);
        ScheduledFuture<?> future =
                SCHEDULER.schedule(
                        () -> onTimeout(uniqueId, activeTest),
                        timeoutMs,
                        TimeUnit.MILLISECONDS);
        activeTest.future = future;

        ActiveTest previous = activeTests.put(uniqueId, activeTest);
        if (previous != null && previous.future != null) {
            previous.future.cancel(false);
        }
    }

    @Override
    public void executionFinished(
            TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
        if (!testIdentifier.isTest()) {
            return;
        }
        ActiveTest active = activeTests.remove(testIdentifier.getUniqueId());
        if (active != null && active.future != null) {
            active.future.cancel(false);
        }
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        for (ActiveTest active : activeTests.values()) {
            if (active.future != null) {
                active.future.cancel(false);
            }
        }
        activeTests.clear();
    }

    private void onTimeout(String uniqueId, ActiveTest activeTest) {
        if (!activeTest.timedOut.compareAndSet(false, true)) {
            return;
        }
        if (activeTests.get(uniqueId) != activeTest) {
            return;
        }

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - activeTest.startedAtNanos);
        String diagnostic = buildDiagnosticReport(activeTest, elapsedMs);

        Path reportPath = writeDiagnosticFile(activeTest.coordinates, diagnostic);
        System.err.println(
                "[UNIT-TEST-WATCHDOG] Test timed out after "
                        + elapsedMs
                        + "ms (limit "
                        + activeTest.timeoutMs
                        + "ms): "
                        + activeTest.coordinates.className
                        + "#"
                        + activeTest.coordinates.methodName
                        + (reportPath != null ? " (report: " + reportPath + ")" : ""));
        System.err.println(diagnostic);
        System.err.flush();

        activeTest.testThread.interrupt();
    }

    private long resolveTimeoutMs() {
        if (explicitTimeoutMs != null) {
            return explicitTimeoutMs;
        }
        long overrideMs = parsePositiveLong(System.getProperty(WATCHDOG_TIMEOUT_MS_PROPERTY), -1L);
        if (overrideMs > 0L) {
            return overrideMs;
        }
        long seconds =
                parsePositiveLong(
                        System.getProperty(PER_TEST_TIMEOUT_SECONDS_PROPERTY),
                        DEFAULT_PER_TEST_TIMEOUT_SECONDS);
        return TimeUnit.SECONDS.toMillis(seconds);
    }

    private Path resolveReportDir() {
        if (explicitReportDir != null) {
            return explicitReportDir;
        }
        String raw = System.getProperty(WATCHDOG_REPORT_DIR_PROPERTY);
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        return Paths.get(raw.trim());
    }

    private Path writeDiagnosticFile(TestCoordinates coordinates, String diagnostic) {
        Path reportDir = resolveReportDir();
        if (reportDir == null) {
            return null;
        }
        try {
            Files.createDirectories(reportDir);
            String fileName =
                    REPORT_FILE_PREFIX
                            + sanitizeFileSegment(coordinates.className)
                            + "-"
                            + sanitizeFileSegment(coordinates.methodName)
                            + "-"
                            + System.currentTimeMillis()
                            + REPORT_FILE_SUFFIX;
            Path target = reportDir.resolve(fileName);
            Files.writeString(
                    target,
                    diagnostic,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
            return target;
        } catch (IOException ex) {
            System.err.println(
                    "[UNIT-TEST-WATCHDOG] Failed to write watchdog diagnostic file in "
                            + reportDir
                            + ": "
                            + ex);
            return null;
        }
    }

    private static String buildDiagnosticReport(ActiveTest activeTest, long elapsedMs) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("UNIT_TEST_WATCHDOG_TIMEOUT\n");
        sb.append("test_class=").append(activeTest.coordinates.className).append('\n');
        sb.append("test_method=").append(activeTest.coordinates.methodName).append('\n');
        sb.append("display_name=").append(activeTest.coordinates.displayName).append('\n');
        sb.append("unique_id=").append(activeTest.coordinates.uniqueId).append('\n');
        sb.append("timeout_ms=").append(activeTest.timeoutMs).append('\n');
        sb.append("elapsed_ms=").append(elapsedMs).append('\n');
        sb.append("thread_name=").append(activeTest.testThread.getName()).append('\n');
        sb.append("timestamp_utc=").append(Instant.now().toString()).append("\n\n");

        sb.append("--- Test Thread Stack Trace ---\n");
        StackTraceElement[] testStack = activeTest.testThread.getStackTrace();
        if (testStack.length == 0) {
            sb.append("(no stack frames available)\n");
        } else {
            for (StackTraceElement frame : testStack) {
                sb.append("    at ").append(frame).append('\n');
            }
        }

        sb.append("\n--- All Threads Dump ---\n");
        try {
            ThreadInfo[] infos =
                    ManagementFactory.getThreadMXBean().dumpAllThreads(true, true);
            for (ThreadInfo info : infos) {
                sb.append(info.toString());
            }
        } catch (RuntimeException ex) {
            sb.append("Unable to capture ThreadMXBean dump: ").append(ex).append('\n');
        }
        return sb.toString();
    }

    private static TestCoordinates extractCoordinates(TestIdentifier testIdentifier) {
        String className = "(unknown)";
        String methodName = testIdentifier.getDisplayName();
        Optional<TestSource> sourceOpt = testIdentifier.getSource();
        if (sourceOpt.isPresent()) {
            TestSource source = sourceOpt.get();
            if (source instanceof MethodSource methodSource) {
                className = methodSource.getClassName();
                methodName = methodSource.getMethodName();
            } else if (source instanceof ClassSource classSource) {
                className = classSource.getClassName();
            }
        }
        return new TestCoordinates(
                className,
                methodName,
                testIdentifier.getDisplayName(),
                testIdentifier.getUniqueId());
    }

    private static long parsePositiveLong(String raw, long defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(trimmed);
            return parsed > 0L ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static String sanitizeFileSegment(String raw) {
        String sanitized = raw.replaceAll("[^A-Za-z0-9._-]", "_");
        if (sanitized.length() > 80) {
            sanitized = sanitized.substring(sanitized.length() - 80);
        }
        return sanitized.isEmpty() ? "unknown" : sanitized;
    }

    private static final class ActiveTest {
        final Thread testThread;
        final TestCoordinates coordinates;
        final long startedAtNanos;
        final long timeoutMs;
        final AtomicBoolean timedOut = new AtomicBoolean(false);
        volatile ScheduledFuture<?> future;

        ActiveTest(
                Thread testThread,
                TestCoordinates coordinates,
                long startedAtNanos,
                long timeoutMs) {
            this.testThread = testThread;
            this.coordinates = coordinates;
            this.startedAtNanos = startedAtNanos;
            this.timeoutMs = timeoutMs;
        }
    }

    private static final class TestCoordinates {
        final String className;
        final String methodName;
        final String displayName;
        final String uniqueId;

        TestCoordinates(
                String className, String methodName, String displayName, String uniqueId) {
            this.className = className;
            this.methodName = methodName;
            this.displayName = displayName;
            this.uniqueId = uniqueId;
        }
    }
}
