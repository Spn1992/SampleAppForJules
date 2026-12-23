package com.mysmsapp.privatesms.convention

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class AndroidApplicationLintConfigTest {
    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "SPEC.md").exists() }
            ?: error("Unable to locate repository root containing settings.gradle.kts and SPEC.md")
    }

    @Test
    fun `app convention plugin enforces UnusedResources across dependencies without enabling it on isolated libraries`() {
        val appPlugin =
            File(
                repoRoot,
                "build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt",
            ).readText()
        val kotlinAndroid =
            File(
                repoRoot,
                "build-logic/convention/src/main/kotlin/com/mysmsapp/privatesms/convention/KotlinAndroid.kt",
            ).readText()

        assertTrue(
            appPlugin.contains("checkDependencies = true"),
            "AndroidApplicationConventionPlugin.kt must set lint checkDependencies = true",
        )
        assertTrue(
            appPlugin.contains("error += \"UnusedResources\""),
            "AndroidApplicationConventionPlugin.kt must promote UnusedResources to error on :app",
        )
        assertFalse(
            kotlinAndroid.contains("UnusedResources"),
            "KotlinAndroid.kt must not enforce UnusedResources on isolated library modules",
        )
        assertTrue(
            kotlinAndroid.contains("warningsAsErrors = false"),
            "KotlinAndroid.kt must keep warningsAsErrors = false",
        )
    }
}
