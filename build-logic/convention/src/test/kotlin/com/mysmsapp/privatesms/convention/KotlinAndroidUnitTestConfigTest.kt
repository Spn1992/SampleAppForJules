package com.mysmsapp.privatesms.convention

import com.mysmsapp.privatesms.testing.UnitTestTimeoutWatchdogListener
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.platform.engine.discovery.DiscoverySelectors
import org.junit.platform.launcher.TestExecutionListener
import org.junit.platform.launcher.core.LauncherConfig
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory
import org.junit.platform.launcher.listeners.SummaryGeneratingListener
import java.io.File
import java.nio.file.Path
import java.util.ServiceLoader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

class KotlinAndroidUnitTestConfigTest {
    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "SPEC.md").exists() }
            ?: error("Unable to locate repository root containing settings.gradle.kts and SPEC.md")
    }

    @Test
    fun `resolveUnitTestForkEvery returns positive default and honors valid positive overrides`() {
        assertTrue(DEFAULT_UNIT_TEST_FORK_EVERY > 0L, "DEFAULT_UNIT_TEST_FORK_EVERY must be positive")
        assertEquals(DEFAULT_UNIT_TEST_FORK_EVERY, resolveUnitTestForkEvery(null))
        assertEquals(DEFAULT_UNIT_TEST_FORK_EVERY, resolveUnitTestForkEvery(""))
        assertEquals(DEFAULT_UNIT_TEST_FORK_EVERY, resolveUnitTestForkEvery("   "))
        assertEquals(DEFAULT_UNIT_TEST_FORK_EVERY, resolveUnitTestForkEvery("0"))
        assertEquals(DEFAULT_UNIT_TEST_FORK_EVERY, resolveUnitTestForkEvery("-5"))
        assertEquals(DEFAULT_UNIT_TEST_FORK_EVERY, resolveUnitTestForkEvery("not-a-number"))
        assertEquals(1L, resolveUnitTestForkEvery("1"))
        assertEquals(8L, resolveUnitTestForkEvery(" 8 "))
        assertEquals(25L, resolveUnitTestForkEvery("25"))
    }

    @Test
    fun `KotlinAndroid configures bounded positive forkEvery via configuration-cache-safe gradleProperty`() {
        val kotlinAndroid =
            File(
                repoRoot,
                "build-logic/convention/src/main/kotlin/com/mysmsapp/privatesms/convention/KotlinAndroid.kt",
            ).readText()

        assertTrue(
            kotlinAndroid.contains("DEFAULT_UNIT_TEST_FORK_EVERY: Long = 15L"),
            "KotlinAndroid.kt must define a bounded positive DEFAULT_UNIT_TEST_FORK_EVERY",
        )
        assertTrue(
            kotlinAndroid.contains("providers.gradleProperty(UNIT_TEST_FORK_EVERY_PROPERTY)") ||
                kotlinAndroid.contains("providers.gradleProperty(\"privatesms.unitTest.forkEvery\")"),
            "KotlinAndroid.kt must read privatesms.unitTest.forkEvery via providers.gradleProperty",
        )
        assertTrue(
            kotlinAndroid.contains("\"privatesms.unitTest.forkEvery\""),
            "KotlinAndroid.kt must reference the privatesms.unitTest.forkEvery property key",
        )
        assertTrue(
            kotlinAndroid.contains("testTask.forkEvery = unitTestForkEvery"),
            "KotlinAndroid.kt must configure testTask.forkEvery inside testOptions.unitTests.all",
        )
        assertFalse(
            kotlinAndroid.contains("findProperty("),
            "KotlinAndroid.kt must not use eager project.findProperty lookups",
        )
    }

    @Test
    fun `resolveUnitTestMaxRetries defaults to 0 locally and 2 on CI while honoring valid overrides`() {
        assertEquals(0, DEFAULT_LOCAL_UNIT_TEST_MAX_RETRIES)
        assertEquals(2, DEFAULT_CI_UNIT_TEST_MAX_RETRIES)
        assertEquals(10, DEFAULT_UNIT_TEST_MAX_FAILURES)

        assertEquals(0, resolveUnitTestMaxRetries(rawProperty = null, rawCiEnv = null))
        assertEquals(0, resolveUnitTestMaxRetries(rawProperty = null, rawCiEnv = ""))
        assertEquals(0, resolveUnitTestMaxRetries(rawProperty = null, rawCiEnv = "false"))
        assertEquals(2, resolveUnitTestMaxRetries(rawProperty = null, rawCiEnv = "true"))
        assertEquals(2, resolveUnitTestMaxRetries(rawProperty = null, rawCiEnv = " TRUE "))

        assertEquals(3, resolveUnitTestMaxRetries(rawProperty = "3", rawCiEnv = null))
        assertEquals(1, resolveUnitTestMaxRetries(rawProperty = " 1 ", rawCiEnv = "true"))
        assertEquals(0, resolveUnitTestMaxRetries(rawProperty = "0", rawCiEnv = "true"))

        assertEquals(0, resolveUnitTestMaxRetries(rawProperty = "-1", rawCiEnv = null))
        assertEquals(2, resolveUnitTestMaxRetries(rawProperty = "-1", rawCiEnv = "true"))
        assertEquals(0, resolveUnitTestMaxRetries(rawProperty = "abc", rawCiEnv = null))
        assertEquals(2, resolveUnitTestMaxRetries(rawProperty = "abc", rawCiEnv = "true"))
    }

    @Test
    fun `KotlinAndroid and JvmLibrary apply test-retry with bounded maxFailures and no findProperty`() {
        val kotlinAndroid =
            File(
                repoRoot,
                "build-logic/convention/src/main/kotlin/com/mysmsapp/privatesms/convention/KotlinAndroid.kt",
            ).readText()
        val jvmLibrary =
            File(
                repoRoot,
                "build-logic/convention/src/main/kotlin/JvmLibraryConventionPlugin.kt",
            ).readText()

        assertTrue(
            kotlinAndroid.contains("pluginManager.apply(\"org.gradle.test-retry\")"),
            "KotlinAndroid.kt must apply org.gradle.test-retry",
        )
        assertTrue(
            kotlinAndroid.contains("providers.environmentVariable(CI_ENV_VAR)") ||
                kotlinAndroid.contains("providers.environmentVariable(\"CI\")"),
            "KotlinAndroid.kt must read CI via providers.environmentVariable",
        )
        assertTrue(
            kotlinAndroid.contains("providers.gradleProperty(UNIT_TEST_MAX_RETRIES_PROPERTY)") ||
                kotlinAndroid.contains("providers.gradleProperty(\"privatesms.unitTest.maxRetries\")"),
            "KotlinAndroid.kt must read privatesms.unitTest.maxRetries via providers.gradleProperty",
        )
        assertTrue(
            kotlinAndroid.contains("maxFailures.set(DEFAULT_UNIT_TEST_MAX_FAILURES)"),
            "KotlinAndroid.kt must cap retry blast radius via maxFailures",
        )
        assertTrue(
            kotlinAndroid.contains("failOnPassedAfterRetry.set(false)"),
            "KotlinAndroid.kt must set failOnPassedAfterRetry = false",
        )
        assertFalse(
            kotlinAndroid.contains("findProperty("),
            "KotlinAndroid.kt must not use eager project.findProperty lookups",
        )
        assertTrue(
            jvmLibrary.contains("pluginManager.apply(\"org.gradle.test-retry\")") &&
                jvmLibrary.contains("configureUnitTestRetries()"),
            "JvmLibraryConventionPlugin.kt must apply org.gradle.test-retry and configure bounded retries",
        )
        assertFalse(
            jvmLibrary.contains("findProperty("),
            "JvmLibraryConventionPlugin.kt must not use eager project.findProperty lookups",
        )
    }

    @Test
    fun `module-specific testOptions overrides in feature-backup and core-security remain intact`() {
        val backupBuild = File(repoRoot, "feature/backup/build.gradle.kts").readText()
        assertTrue(
            Regex("""providers\s*\.\s*gradleProperty\(\s*"privatesms\.backup\.unitTest\.forkEvery"\s*\)""")
                .containsMatchIn(backupBuild),
            "feature/backup must read privatesms.backup.unitTest.forkEvery via configuration-cache-safe providers.gradleProperty",
        )
        val boundedRangeMatch =
            Regex("""in\s+1L\.\.(\d+)L""").find(backupBuild)
                ?: error("feature/backup must bound privatesms.backup.unitTest.forkEvery within an explicit 1L..NL range")
        val defaultForkMatch =
            Regex("""\?:\s*(\d+)L""").find(backupBuild)
                ?: error("feature/backup must define an explicit positive default forkEvery value")
        val maxForkCap = boundedRangeMatch.groupValues[1].toLong()
        val defaultFork = defaultForkMatch.groupValues[1].toLong()
        assertTrue(
            maxForkCap in 1L..5L && defaultFork in 1L..maxForkCap,
            "feature/backup forkEvery default ($defaultFork) and cap ($maxForkCap) must stay within 1L..5L",
        )
        assertTrue(
            backupBuild.contains("test.forkEvery = backupUnitTestForkEvery"),
            "feature/backup must assign the bounded backupUnitTestForkEvery to test.forkEvery",
        )
        assertTrue(backupBuild.contains("test.maxHeapSize = \"256m\""), "feature/backup must preserve maxHeapSize = \"256m\"")

        val securityBuild = File(repoRoot, "core/security/build.gradle.kts").readText()
        assertTrue(securityBuild.contains("test.maxHeapSize = \"256m\""), "core/security must preserve maxHeapSize = \"256m\"")
    }

    @Test
    fun `build scripts and convention plugins use provider-based property lookups without eager findProperty or System getProperty`() {
        val kotlinAndroidPath =
            "build-logic/convention/src/main/kotlin/com/mysmsapp/privatesms/convention/KotlinAndroid.kt"
        val androidApplicationPluginPath =
            "build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt"
        val backupBuildPath = "feature/backup/build.gradle.kts"

        val kotlinAndroid = File(repoRoot, kotlinAndroidPath).readText()
        val androidApplicationPlugin = File(repoRoot, androidApplicationPluginPath).readText()
        val backupBuild = File(repoRoot, backupBuildPath).readText()

        assertTrue(
            Regex("""providers\s*\.\s*gradleProperty\(\s*"DRIVE_OAUTH_CLIENT_ID"\s*\)""")
                .containsMatchIn(backupBuild),
            "$backupBuildPath must read DRIVE_OAUTH_CLIENT_ID via providers.gradleProperty",
        )
        assertTrue(
            Regex("""providers\s*\.\s*systemProperty\(\s*"robolectric\.dependency\.repo\.url"\s*\)""")
                .containsMatchIn(kotlinAndroid),
            "$kotlinAndroidPath must read robolectric.dependency.repo.url via providers.systemProperty",
        )
        assertTrue(
            Regex("""providers\s*\.\s*systemProperty\(\s*"user\.home"\s*\)""")
                .containsMatchIn(androidApplicationPlugin),
            "$androidApplicationPluginPath must read user.home via providers.systemProperty",
        )

        listOf(
            backupBuildPath to backupBuild,
            kotlinAndroidPath to kotlinAndroid,
            androidApplicationPluginPath to androidApplicationPlugin,
        ).forEach { (path, content) ->
            assertFalse(
                content.contains("findProperty("),
                "$path must not use eager findProperty( lookups",
            )
            assertFalse(
                content.contains("System.getProperty("),
                "$path must not use eager System.getProperty( lookups",
            )
        }
    }

    @Test
    fun `Roborazzi CI scoping and failure report uploads are configured cleanly`() {
        val kotlinAndroid =
            File(
                repoRoot,
                "build-logic/convention/src/main/kotlin/com/mysmsapp/privatesms/convention/KotlinAndroid.kt",
            ).readText()
        assertTrue(kotlinAndroid.contains(".environmentVariable(ROBORAZZI_ONLY_ENV_VAR)"))
        assertTrue(kotlinAndroid.contains(".gradleProperty(ROBORAZZI_ONLY_PROPERTY)"))
        assertTrue(kotlinAndroid.contains(".environmentVariable(SKIP_ROBORAZZI_ENV_VAR)"))
        assertTrue(kotlinAndroid.contains(".gradleProperty(SKIP_ROBORAZZI_PROPERTY)"))
        assertTrue(kotlinAndroid.contains("isFailOnNoMatchingTests = false"))
        assertTrue(kotlinAndroid.contains("excludeTestsMatching("))

        listOf(
            "feature/inbox/build.gradle.kts",
            "feature/finance/build.gradle.kts",
            "feature/settings/build.gradle.kts",
        ).forEach { rel ->
            val content = File(repoRoot, rel).readText()
            assertTrue(
                content.contains("configureRoborazziTestScoping("),
                "$rel must configure Roborazzi test scoping",
            )
        }

        val ci = File(repoRoot, ".github/workflows/ci.yml").readText()
        val release = File(repoRoot, ".github/workflows/release.yml").readText()
        listOf(".github/workflows/ci.yml" to ci, ".github/workflows/release.yml" to release).forEach { (path, content) ->
            assertTrue(content.contains("ROBORAZZI_ONLY: \"true\""), "$path must set ROBORAZZI_ONLY: \"true\" on Roborazzi verification")
            assertTrue(content.contains("name: roborazzi-test-reports"), "$path must upload roborazzi-test-reports on failure")
        }
    }

    @Test
    fun `shouldExcludeRoborazziTestsFromTask excludes only verified debug tasks when SKIP_ROBORAZZI is enabled`() {
        val verifiedDebugTasks =
            listOf(
                ":feature:inbox:testDebugUnitTest",
                ":feature:finance:testDebugUnitTest",
                ":feature:settings:testStandardDebugUnitTest",
            )
        val retainedTasks =
            listOf(
                ":feature:inbox:testReleaseUnitTest",
                ":feature:finance:testReleaseUnitTest",
                ":feature:settings:testOfflineDebugUnitTest",
                ":feature:settings:testStandardReleaseUnitTest",
                ":feature:settings:testOfflineReleaseUnitTest",
                ":app:testStandardDebugUnitTest",
            )

        verifiedDebugTasks.forEach { taskPath ->
            assertTrue(
                shouldExcludeRoborazziTestsFromTask(taskPath, isRoborazziOnly = false, isSkipRoborazzi = true),
                "$taskPath must exclude Roborazzi screenshot tests when SKIP_ROBORAZZI=true",
            )
            assertFalse(
                shouldExcludeRoborazziTestsFromTask(taskPath, isRoborazziOnly = false, isSkipRoborazzi = false),
                "$taskPath must retain Roborazzi screenshot tests when SKIP_ROBORAZZI is unset",
            )
            assertFalse(
                shouldExcludeRoborazziTestsFromTask(taskPath, isRoborazziOnly = true, isSkipRoborazzi = true),
                "$taskPath must prioritize ROBORAZZI_ONLY over SKIP_ROBORAZZI",
            )
        }

        retainedTasks.forEach { taskPath ->
            assertFalse(
                shouldExcludeRoborazziTestsFromTask(taskPath, isRoborazziOnly = false, isSkipRoborazzi = true),
                "$taskPath must retain screenshot test classes on release/offline/non-Roborazzi variants even when SKIP_ROBORAZZI=true",
            )
        }
    }

    @Test
    fun `every captureRoboImage test class and roborazzi plugin module is registered in allowlists and verify_gradle_gates`() {
        val activeModules = parseActiveModules()
        assertEquals(25, activeModules.size, "Expected 25 active modules in settings.gradle.kts")

        val verifyScript = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        val roborazziTasksBlock = extractRoborazziVerifyTasksBlock(verifyScript)
        assertRoborazziStageUsesRoborazziOnlyFlag(verifyScript)

        val totalRegisteredScreenshotClasses =
            activeModules.sumOf { modulePath ->
                verifyModuleRoborazziConfiguration(modulePath, roborazziTasksBlock)
            }

        assertTrue(
            totalRegisteredScreenshotClasses >= 9,
            "Expected at least 9 Roborazzi screenshot test classes across active modules, found $totalRegisteredScreenshotClasses",
        )
    }

    private fun extractRoborazziVerifyTasksBlock(verifyScript: String): String =
        Regex("""(?ms)^ROBORAZZI_VERIFY_TASKS=\((.*?)^\)$""")
            .find(verifyScript)
            ?.groupValues
            ?.get(1)
            ?: error("Unable to find ROBORAZZI_VERIFY_TASKS in scripts/ci/verify_gradle_gates.sh")

    private fun assertRoborazziStageUsesRoborazziOnlyFlag(verifyScript: String) {
        val roborazziStageBlock =
            Regex("""(?ms)^run_roborazzi_stage\(\)\s*\{(.*?)^\}""")
                .find(verifyScript)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to find run_roborazzi_stage() in scripts/ci/verify_gradle_gates.sh")
        val flagIdx = roborazziStageBlock.indexOf("-ProborazziOnly=true")
        val tasksIdx = roborazziStageBlock.indexOf("\"\${ROBORAZZI_VERIFY_TASKS[@]}\"")
        assertTrue(
            flagIdx >= 0 && tasksIdx > flagIdx,
            "run_roborazzi_stage() in verify_gradle_gates.sh must pass -ProborazziOnly=true before ROBORAZZI_VERIFY_TASKS",
        )
    }

    private fun verifyModuleRoborazziConfiguration(
        modulePath: String,
        roborazziTasksBlock: String,
    ): Int {
        val moduleDir = File(repoRoot, modulePath.removePrefix(":").replace(":", "/"))
        val buildText = File(moduleDir, "build.gradle.kts").readText()
        val appliesRoborazzi = buildText.contains("libs.plugins.roborazzi")
        val allowlist = extractRoborazziAllowlist(buildText)

        if (appliesRoborazzi) {
            assertTrue(
                buildText.contains("configureRoborazziTestScoping("),
                "$modulePath applies libs.plugins.roborazzi and must call configureRoborazziTestScoping(...)",
            )
            assertTrue(
                allowlist.isNotEmpty(),
                "$modulePath configureRoborazziTestScoping(...) must register at least one screenshot test class",
            )
            val taskPattern = Regex("""${Regex.escape(modulePath)}:verifyRoborazzi(?:Standard)?Debug\b""")
            assertTrue(
                taskPattern.containsMatchIn(roborazziTasksBlock),
                "$modulePath applies libs.plugins.roborazzi and must have a matching verifyRoborazzi* entry in ROBORAZZI_VERIFY_TASKS",
            )
        }

        val screenshotTests = findCaptureRoboImageTestClasses(moduleDir)
        screenshotTests.forEach { (file, fqn) ->
            assertTrue(
                appliesRoborazzi,
                "$modulePath contains captureRoboImage test ${file.name} and must apply libs.plugins.roborazzi",
            )
            assertTrue(
                fqn in allowlist,
                "Screenshot test class $fqn in ${file.relativeTo(
                    repoRoot,
                )} is missing from $modulePath configureRoborazziTestScoping(...) allowlist",
            )
        }
        return screenshotTests.size
    }

    private fun extractRoborazziAllowlist(buildText: String): Set<String> {
        val scopingCallRegex = Regex("""(?ms)configureRoborazziTestScoping\s*\((.*?)\)""")
        val quotedStringRegex = Regex(""""([^"]+)"""")
        return scopingCallRegex
            .find(buildText)
            ?.groupValues
            ?.get(1)
            ?.let { body -> quotedStringRegex.findAll(body).map { it.groupValues[1] }.toSet() }
            .orEmpty()
    }

    private fun findCaptureRoboImageTestClasses(moduleDir: File): List<Pair<File, String>> {
        val testDir = File(moduleDir, "src/test")
        if (!testDir.isDirectory) return emptyList()

        val captureCallRegex = Regex("""\bcaptureRoboImage\s*\(""")
        val packageRegex = Regex("""(?m)^\s*package\s+([A-Za-z0-9_.]+)""")
        val testClassRegex = Regex("""(?m)^(?:(?:public|internal)\s+)?class\s+([A-Za-z0-9_]+Tests?)\b""")

        return testDir
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                val content = file.readText()
                if (!captureCallRegex.containsMatchIn(content) || !content.contains("@Test")) {
                    return@flatMap emptySequence()
                }
                val testClasses = testClassRegex.findAll(content).map { it.groupValues[1] }.toList()
                if (testClasses.isEmpty()) return@flatMap emptySequence()
                val pkg =
                    packageRegex.find(content)?.groupValues?.get(1)
                        ?: error("Missing package declaration in ${file.relativeTo(repoRoot)}")
                testClasses.asSequence().map { className -> file to "$pkg.$className" }
            }.toList()
    }

    @Test
    fun `resolveUnitTestTaskTimeoutMinutes and resolveUnitTestPerTestTimeoutSeconds honor defaults, valid overrides, and fallbacks`() {
        assertTrue(
            DEFAULT_UNIT_TEST_TASK_TIMEOUT_MINUTES in 10L..30L,
            "DEFAULT_UNIT_TEST_TASK_TIMEOUT_MINUTES must be well below the 45-minute CI job limit",
        )
        assertEquals(20L, DEFAULT_UNIT_TEST_TASK_TIMEOUT_MINUTES)
        assertEquals(DEFAULT_UNIT_TEST_TASK_TIMEOUT_MINUTES, resolveUnitTestTaskTimeoutMinutes(null))
        assertEquals(DEFAULT_UNIT_TEST_TASK_TIMEOUT_MINUTES, resolveUnitTestTaskTimeoutMinutes(""))
        assertEquals(DEFAULT_UNIT_TEST_TASK_TIMEOUT_MINUTES, resolveUnitTestTaskTimeoutMinutes("   "))
        assertEquals(DEFAULT_UNIT_TEST_TASK_TIMEOUT_MINUTES, resolveUnitTestTaskTimeoutMinutes("0"))
        assertEquals(DEFAULT_UNIT_TEST_TASK_TIMEOUT_MINUTES, resolveUnitTestTaskTimeoutMinutes("-10"))
        assertEquals(DEFAULT_UNIT_TEST_TASK_TIMEOUT_MINUTES, resolveUnitTestTaskTimeoutMinutes("invalid"))
        assertEquals(15L, resolveUnitTestTaskTimeoutMinutes("15"))
        assertEquals(35L, resolveUnitTestTaskTimeoutMinutes(" 35 "))

        assertTrue(
            DEFAULT_UNIT_TEST_PER_TEST_TIMEOUT_SECONDS >= 60L,
            "DEFAULT_UNIT_TEST_PER_TEST_TIMEOUT_SECONDS must be generous enough for Robolectric first-boot tests",
        )
        assertEquals(120L, DEFAULT_UNIT_TEST_PER_TEST_TIMEOUT_SECONDS)
        assertEquals(DEFAULT_UNIT_TEST_PER_TEST_TIMEOUT_SECONDS, resolveUnitTestPerTestTimeoutSeconds(null))
        assertEquals(DEFAULT_UNIT_TEST_PER_TEST_TIMEOUT_SECONDS, resolveUnitTestPerTestTimeoutSeconds(""))
        assertEquals(DEFAULT_UNIT_TEST_PER_TEST_TIMEOUT_SECONDS, resolveUnitTestPerTestTimeoutSeconds("0"))
        assertEquals(DEFAULT_UNIT_TEST_PER_TEST_TIMEOUT_SECONDS, resolveUnitTestPerTestTimeoutSeconds("-3"))
        assertEquals(DEFAULT_UNIT_TEST_PER_TEST_TIMEOUT_SECONDS, resolveUnitTestPerTestTimeoutSeconds("abc"))
        assertEquals(45L, resolveUnitTestPerTestTimeoutSeconds("45"))
        assertEquals(300L, resolveUnitTestPerTestTimeoutSeconds(" 300 "))
    }

    @Test
    fun `convention plugins and build-logic configure bounded timeouts, Jupiter defaults, and watchdog without eager lookups`() {
        val kotlinAndroidPath =
            "build-logic/convention/src/main/kotlin/com/mysmsapp/privatesms/convention/KotlinAndroid.kt"
        val unitTestTimeoutsPath =
            "build-logic/convention/src/main/kotlin/com/mysmsapp/privatesms/convention/UnitTestTimeouts.kt"
        val jvmLibraryPath = "build-logic/convention/src/main/kotlin/JvmLibraryConventionPlugin.kt"
        val conventionBuildPath = "build-logic/convention/build.gradle.kts"

        val kotlinAndroid = File(repoRoot, kotlinAndroidPath).readText()
        val unitTestTimeouts = File(repoRoot, unitTestTimeoutsPath).readText()
        val jvmLibrary = File(repoRoot, jvmLibraryPath).readText()
        val conventionBuild = File(repoRoot, conventionBuildPath).readText()

        assertTrue(unitTestTimeouts.contains("providers.gradleProperty(UNIT_TEST_TASK_TIMEOUT_MINUTES_PROPERTY)"))
        assertTrue(unitTestTimeouts.contains("providers.gradleProperty(UNIT_TEST_PER_TEST_TIMEOUT_SECONDS_PROPERTY)"))
        assertTrue(unitTestTimeouts.contains("timeout.set(Duration.ofMinutes(taskTimeoutMinutes))"))
        assertTrue(unitTestTimeouts.contains("JUPITER_DEFAULT_TIMEOUT_SYSPROP"))
        assertTrue(unitTestTimeouts.contains("CommandLineArgumentProvider"))
        assertTrue(unitTestTimeouts.contains("@get:Internal"))
        assertTrue(unitTestTimeouts.contains("jvmArgumentProviders.add(WatchdogReportDirArgumentProvider("))
        assertFalse(
            unitTestTimeouts.contains("systemProperty(WATCHDOG_REPORT_DIR_SYSPROP"),
            "UnitTestTimeouts.kt must not pass watchdogReportDir via Test.systemProperty",
        )
        assertTrue(kotlinAndroid.contains("configureUnitTestTimeoutsAndWatchdog()"))
        assertTrue(jvmLibrary.contains("configureUnitTestTimeoutsAndWatchdog()"))

        assertTrue(conventionBuild.contains("gradleProperty(\"privatesms.unitTest.taskTimeoutMinutes\")"))
        assertTrue(conventionBuild.contains("gradleProperty(\"privatesms.unitTest.perTestTimeoutSeconds\")"))
        assertTrue(conventionBuild.contains("timeout.set(Duration.ofMinutes(conventionTaskTimeoutMinutes))"))
        assertTrue(conventionBuild.contains("\"junit.jupiter.execution.timeout.default\""))
        assertTrue(conventionBuild.contains("CommandLineArgumentProvider"))
        assertTrue(conventionBuild.contains("@get:Internal"))
        assertTrue(conventionBuild.contains("jvmArgumentProviders.add(ConventionWatchdogReportDirArgumentProvider("))
        assertFalse(
            conventionBuild.contains("systemProperty(\"privatesms.unitTest.watchdogReportDir\""),
            "build-logic/convention/build.gradle.kts must not pass watchdogReportDir via Test.systemProperty",
        )
        assertTrue(conventionBuild.contains("project(\":test-watchdog\")"))

        listOf(
            kotlinAndroidPath to kotlinAndroid,
            unitTestTimeoutsPath to unitTestTimeouts,
            jvmLibraryPath to jvmLibrary,
            conventionBuildPath to conventionBuild,
        ).forEach { (path, content) ->
            assertFalse(content.contains("findProperty("), "$path must not use eager findProperty( lookups")
            assertFalse(content.contains("System.getProperty("), "$path must not use eager System.getProperty( lookups")
        }

        val discoveredListeners = ServiceLoader.load(TestExecutionListener::class.java).map { it.javaClass.name }
        assertTrue(
            UnitTestTimeoutWatchdogListener::class.java.name in discoveredListeners,
            "UnitTestTimeoutWatchdogListener must be auto-discoverable via META-INF/services",
        )
    }

    @Test
    fun `configureUnitTestTimeoutsAndWatchdog omits watchdogReportDir and absolute paths from Test systemProperties`(
        @TempDir tempDir: Path,
    ) {
        val project = ProjectBuilder.builder().withProjectDir(tempDir.toFile()).build()
        project.pluginManager.apply("java")
        project.configureUnitTestTimeoutsAndWatchdog()

        val testTask = project.tasks.named("test", org.gradle.api.tasks.testing.Test::class.java).get()

        assertFalse(
            testTask.systemProperties.containsKey(WATCHDOG_REPORT_DIR_SYSPROP),
            "Test.systemProperties must not include $WATCHDOG_REPORT_DIR_SYSPROP (breaks Gradle build-cache relocatability)",
        )
        testTask.systemProperties.forEach { (key, value) ->
            val stringValue = value?.toString().orEmpty()
            assertFalse(
                stringValue.contains(tempDir.toFile().absolutePath) || File(stringValue).isAbsolute,
                "Test.systemProperties entry '$key' must not contain an absolute path, got '$stringValue'",
            )
        }

        val watchdogProvider =
            testTask.jvmArgumentProviders
                .filterIsInstance<WatchdogReportDirArgumentProvider>()
                .singleOrNull()
                ?: error("Expected WatchdogReportDirArgumentProvider to be registered in jvmArgumentProviders")

        val reportDirGetter = WatchdogReportDirArgumentProvider::class.java.getMethod("getReportDir")
        assertTrue(
            reportDirGetter.isAnnotationPresent(Internal::class.java),
            "WatchdogReportDirArgumentProvider.reportDir must be annotated with @get:Internal",
        )
        assertFalse(
            reportDirGetter.isAnnotationPresent(OutputDirectory::class.java),
            "WatchdogReportDirArgumentProvider.reportDir must not use @get:OutputDirectory (overlaps Test.reports.junitXml)",
        )

        val expectedReportDir =
            File(
                project.layout.buildDirectory.asFile
                    .get(),
                "test-results/${testTask.name}",
            ).absolutePath
        assertEquals(
            listOf("-D$WATCHDOG_REPORT_DIR_SYSPROP=$expectedReportDir"),
            watchdogProvider.asArguments().toList(),
            "WatchdogReportDirArgumentProvider.asArguments() must supply the resolved -D flag",
        )
    }

    @Test
    fun `synthetic hung JUnit 4 test triggers watchdog diagnostic with thread dump and fails promptly`(
        @TempDir tempDir: Path,
    ) {
        val summary = SummaryGeneratingListener()
        val watchdog = UnitTestTimeoutWatchdogListener(250L, tempDir)
        val config =
            LauncherConfig
                .builder()
                .enableTestExecutionListenerAutoRegistration(false)
                .addTestExecutionListeners(watchdog, summary)
                .build()
        val request =
            LauncherDiscoveryRequestBuilder
                .request()
                .selectors(DiscoverySelectors.selectClass(SyntheticHungJUnit4Fixture::class.java))
                .build()

        val startedNanos = System.nanoTime()
        SyntheticFixtureGate.enabled.set(true)
        try {
            LauncherFactory.create(config).execute(request)
        } finally {
            SyntheticFixtureGate.enabled.set(false)
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos)

        assertTrue(elapsedMs < 10_000L, "Synthetic hung JUnit 4 test should terminate quickly (took ${elapsedMs}ms)")
        assertEquals(1L, summary.summary.testsFailedCount, "Expected synthetic hung JUnit 4 test to fail")

        val reports =
            tempDir
                .toFile()
                .listFiles { file ->
                    file.name.startsWith(UnitTestTimeoutWatchdogListener.REPORT_FILE_PREFIX) &&
                        file.name.endsWith(UnitTestTimeoutWatchdogListener.REPORT_FILE_SUFFIX)
                }.orEmpty()
        assertEquals(1, reports.size, "Expected exactly one watchdog diagnostic file in $tempDir")
        val content = reports.single().readText()
        assertTrue(content.contains("test_class=${SyntheticHungJUnit4Fixture::class.java.name}"))
        assertTrue(content.contains("test_method=hangUntilInterrupted"))
        assertTrue(content.contains("--- Test Thread Stack Trace ---"))
        assertTrue(content.contains("--- All Threads Dump ---"))
    }

    @Test
    fun `synthetic hung JUnit 5 test fails within configured Jupiter timeout`() {
        val summary = SummaryGeneratingListener()
        val config =
            LauncherConfig
                .builder()
                .enableTestExecutionListenerAutoRegistration(false)
                .addTestExecutionListeners(summary)
                .build()
        val request =
            LauncherDiscoveryRequestBuilder
                .request()
                .selectors(DiscoverySelectors.selectClass(SyntheticHungJUnit5Fixture::class.java))
                .configurationParameter(JUPITER_DEFAULT_TIMEOUT_SYSPROP, "250ms")
                .build()

        val startedNanos = System.nanoTime()
        SyntheticFixtureGate.enabled.set(true)
        try {
            LauncherFactory.create(config).execute(request)
        } finally {
            SyntheticFixtureGate.enabled.set(false)
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos)

        assertTrue(elapsedMs < 10_000L, "Synthetic hung JUnit 5 test should time out quickly (took ${elapsedMs}ms)")
        assertEquals(1L, summary.summary.testsFailedCount, "Expected synthetic hung JUnit 5 test to fail")
        val failure =
            summary.summary.failures
                .single()
                .exception
        assertTrue(
            failure is TimeoutException || failure.cause is TimeoutException,
            "Expected Jupiter TimeoutException, got ${failure.javaClass.name}: ${failure.message}",
        )
    }

    private fun parseActiveModules(): List<String> =
        Regex(""""(:[a-z0-9:_-]+)"""")
            .findAll(File(repoRoot, "settings.gradle.kts").readText())
            .map { it.groupValues[1] }
            .distinct()
            .toList()
}

internal object SyntheticFixtureGate {
    val enabled = AtomicBoolean(false)
}

class SyntheticHungJUnit4Fixture {
    @org.junit.Test
    fun hangUntilInterrupted() {
        if (!SyntheticFixtureGate.enabled.get()) return
        CountDownLatch(1).await()
    }
}

class SyntheticHungJUnit5Fixture {
    @Test
    fun hangUntilJupiterTimeout() {
        if (!SyntheticFixtureGate.enabled.get()) return
        CountDownLatch(1).await()
    }
}
