package com.mysmsapp.privatesms.convention

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.File

class VerifyModuleDependencyGraphTaskTest {
    @ParameterizedTest
    @CsvSource(
        "com.openai,openai-java,cloud-AI SDK",
        "com.google.ai.client.generativeai,generativeai,cloud-AI SDK",
        "com.anthropic,anthropic-java,cloud-AI SDK",
        "dev.langchain4j,langchain4j-core,cloud-AI SDK",
        "com.google.android.gms,play-services-ads,ad SDK",
        "com.applovin,applovin-sdk,ad SDK",
        "com.google.firebase,firebase-analytics,analytics/telemetry SDK",
        "io.sentry,sentry-android,analytics/telemetry SDK",
        "com.mixpanel.android,mixpanel-android,analytics/telemetry SDK",
    )
    fun globallyBannedCoordinatesAreClassified(
        group: String,
        artifact: String,
        expectedCategory: String,
    ) {
        assertEquals(
            expectedCategory,
            DependencyIsolationRules.classifyGloballyBannedCoordinate(group, artifact),
        )
    }

    @Test
    fun `on-device LiteRT coordinate is explicitly allowed`() {
        assertNull(
            DependencyIsolationRules.classifyGloballyBannedCoordinate(
                group = "com.google.ai.edge.litert",
                artifact = "litert",
            ),
        )
    }

    @Test
    fun `okhttp is allowed only in standard feature-backup and standard app runtime via feature-backup`() {
        val backupStandard =
            listOf(
                "standardReleaseRuntimeClasspath|RESOLVED|PROJECT::feature:backup|com.squareup.okhttp3:okhttp:4.12.0",
                "standardDebugCompileClasspath|RESOLVED|PROJECT::feature:backup|com.squareup.okhttp3:okhttp:4.12.0",
            )
        assertTrue(
            DependencyIsolationRules.evaluateSerializedEdges(":feature:backup", backupStandard).isEmpty(),
        )

        val appStandardRuntime =
            listOf(
                "standardReleaseRuntimeClasspath|RESOLVED|PROJECT::feature:backup|com.squareup.okhttp3:okhttp:4.12.0",
            )
        assertTrue(
            DependencyIsolationRules.evaluateSerializedEdges(":app", appStandardRuntime).isEmpty(),
        )
    }

    @Test
    fun `HTTP clients are rejected in offline flavors, non-backup modules, and non-okhttp coordinates`() {
        val offlineBackupViolations =
            DependencyIsolationRules.evaluateSerializedEdges(
                modulePath = ":feature:backup",
                serializedEdges =
                    listOf(
                        "offlineReleaseRuntimeClasspath|RESOLVED|PROJECT::feature:backup|com.squareup.okhttp3:okhttp:4.12.0",
                    ),
            )
        assertEquals(1, offlineBackupViolations.size)
        assertTrue(offlineBackupViolations.first().contains("unauthorized HTTP/network dependency"))

        val appDirectCompileViolations =
            DependencyIsolationRules.evaluateSerializedEdges(
                modulePath = ":app",
                serializedEdges =
                    listOf(
                        "standardDebugCompileClasspath|RESOLVED|PROJECT::feature:backup|com.squareup.okhttp3:okhttp:4.12.0",
                        "standardReleaseRuntimeClasspath|RESOLVED|PROJECT::feature:inbox|com.squareup.okhttp3:okhttp:4.12.0",
                    ),
            )
        assertEquals(2, appDirectCompileViolations.size)

        val retrofitInBackupViolations =
            DependencyIsolationRules.evaluateSerializedEdges(
                modulePath = ":feature:backup",
                serializedEdges =
                    listOf(
                        "standardReleaseRuntimeClasspath|RESOLVED|PROJECT::feature:backup|com.squareup.retrofit2:retrofit:2.11.0",
                        "standardReleaseRuntimeClasspath|RESOLVED|PROJECT::feature:backup|io.ktor:ktor-client-core:3.0.0",
                    ),
            )
        assertEquals(2, retrofitInBackupViolations.size)

        val nonBackupModuleViolations =
            DependencyIsolationRules.evaluateSerializedEdges(
                modulePath = ":feature:inbox",
                serializedEdges =
                    listOf(
                        "debugRuntimeClasspath|RESOLVED|PROJECT::feature:inbox|com.android.volley:volley:1.2.1",
                    ),
            )
        assertEquals(1, nonBackupModuleViolations.size)
    }

    @Test
    fun `unresolved dependencies fail verification deterministically`() {
        val violations =
            DependencyIsolationRules.evaluateSerializedEdges(
                modulePath = ":core:database",
                serializedEdges =
                    listOf(
                        "releaseRuntimeClasspath|UNRESOLVED|PROJECT::core:database|androidx.room:room-runtime:9.9.9",
                    ),
            )
        assertEquals(1, violations.size)
        assertTrue(violations.first().contains("unresolved dependency"))
    }

    @Test
    fun `task action writes report and succeeds for compliant dependency edges`(
        @TempDir tempDir: File,
    ) {
        val project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        val report = File(tempDir, "reports/resolved-dependencies.txt")
        val task =
            project.tasks
                .register("verifyDepsPass", VerifyModuleDependencyGraphTask::class.java) {
                    modulePath.set(":core:security")
                    serializedGraphEdges.set(
                        listOf(
                            "releaseRuntimeClasspath|RESOLVED|PROJECT::core:security|com.google.crypto.tink:tink-android:1.24.0",
                            "releaseRuntimeClasspath|RESOLVED|PROJECT::core:security|com.google.ai.edge.litert:litert:2.4.1",
                        ),
                    )
                    reportFile.set(report)
                }.get()

        task.verify()

        assertTrue(report.isFile)
        val reportText = report.readText()
        assertTrue(reportText.contains("module=:core:security"))
        assertTrue(reportText.contains("checkedEdges=2"))
        assertTrue(reportText.contains("violations=0"))
    }

    @Test
    fun `task action writes report and throws GradleException on forbidden dependency`(
        @TempDir tempDir: File,
    ) {
        val project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        val report = File(tempDir, "reports/resolved-dependencies-fail.txt")
        val task =
            project.tasks
                .register("verifyDepsFail", VerifyModuleDependencyGraphTask::class.java) {
                    modulePath.set(":feature:finance")
                    serializedGraphEdges.set(
                        listOf(
                            "releaseRuntimeClasspath|RESOLVED|PROJECT::feature:finance|com.google.firebase:firebase-analytics:22.0.0",
                            "releaseRuntimeClasspath|RESOLVED|PROJECT::feature:finance|com.squareup.okhttp3:okhttp:4.12.0",
                        ),
                    )
                    reportFile.set(report)
                }.get()

        val error = assertThrows(GradleException::class.java) { task.verify() }

        assertTrue(error.message.orEmpty().contains("firebase-analytics"))
        assertTrue(error.message.orEmpty().contains("okhttp"))
        assertTrue(report.isFile)
        assertTrue(report.readText().contains("violations=2"))
    }
}
