package com.mysmsapp.privatesms.convention

import com.mysmsapp.privatesms.testing.UnitTestWatchdogConfig
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.withType
import org.gradle.process.CommandLineArgumentProvider
import java.io.File
import java.time.Duration

internal const val DEFAULT_UNIT_TEST_TASK_TIMEOUT_MINUTES: Long = 20L
internal const val UNIT_TEST_TASK_TIMEOUT_MINUTES_PROPERTY: String = "privatesms.unitTest.taskTimeoutMinutes"
internal const val DEFAULT_UNIT_TEST_PER_TEST_TIMEOUT_SECONDS: Long = 120L
internal const val UNIT_TEST_PER_TEST_TIMEOUT_SECONDS_PROPERTY: String = "privatesms.unitTest.perTestTimeoutSeconds"
internal const val JUPITER_DEFAULT_TIMEOUT_SYSPROP: String = "junit.jupiter.execution.timeout.default"
internal const val WATCHDOG_PER_TEST_TIMEOUT_SECONDS_SYSPROP: String =
    UnitTestWatchdogConfig.PER_TEST_TIMEOUT_SECONDS_PROPERTY
internal const val WATCHDOG_REPORT_DIR_SYSPROP: String =
    UnitTestWatchdogConfig.WATCHDOG_REPORT_DIR_PROPERTY

internal class WatchdogReportDirArgumentProvider(
    @get:Internal
    val reportDir: Provider<Directory>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf("-D$WATCHDOG_REPORT_DIR_SYSPROP=${reportDir.get().asFile.absolutePath}")
}

internal fun resolveUnitTestTaskTimeoutMinutes(rawProperty: String?): Long =
    rawProperty
        ?.trim()
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
        ?: DEFAULT_UNIT_TEST_TASK_TIMEOUT_MINUTES

internal fun resolveUnitTestPerTestTimeoutSeconds(rawProperty: String?): Long =
    rawProperty
        ?.trim()
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
        ?: DEFAULT_UNIT_TEST_PER_TEST_TIMEOUT_SECONDS

internal fun resolveWatchdogJarFile(): File =
    File(
        UnitTestWatchdogConfig::class.java.protectionDomain.codeSource.location
            .toURI(),
    )

internal fun Project.configureUnitTestTimeoutsAndWatchdog() {
    val taskTimeoutMinutes =
        resolveUnitTestTaskTimeoutMinutes(
            providers.gradleProperty(UNIT_TEST_TASK_TIMEOUT_MINUTES_PROPERTY).orNull,
        )
    val perTestTimeoutSeconds =
        resolveUnitTestPerTestTimeoutSeconds(
            providers.gradleProperty(UNIT_TEST_PER_TEST_TIMEOUT_SECONDS_PROPERTY).orNull,
        )
    val watchdogJar = resolveWatchdogJarFile()
    val buildDirectory = layout.buildDirectory

    dependencies {
        add("testRuntimeOnly", files(watchdogJar))
    }

    tasks.withType<Test>().configureEach {
        val reportDir = buildDirectory.dir("test-results/$name")
        timeout.set(Duration.ofMinutes(taskTimeoutMinutes))
        systemProperty(JUPITER_DEFAULT_TIMEOUT_SYSPROP, "${perTestTimeoutSeconds}s")
        systemProperty(WATCHDOG_PER_TEST_TIMEOUT_SECONDS_SYSPROP, perTestTimeoutSeconds.toString())
        jvmArgumentProviders.add(WatchdogReportDirArgumentProvider(reportDir))
    }
}
