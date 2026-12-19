package com.mysmsapp.privatesms.convention

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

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
    fun `module-specific testOptions overrides in feature-backup and core-security remain intact`() {
        val backupBuild = File(repoRoot, "feature/backup/build.gradle.kts").readText()
        assertTrue(backupBuild.contains("test.forkEvery = 1L"), "feature/backup must preserve forkEvery = 1L")
        assertTrue(backupBuild.contains("test.maxHeapSize = \"256m\""), "feature/backup must preserve maxHeapSize = \"256m\"")

        val securityBuild = File(repoRoot, "core/security/build.gradle.kts").readText()
        assertTrue(securityBuild.contains("test.maxHeapSize = \"256m\""), "core/security must preserve maxHeapSize = \"256m\"")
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
        assertTrue(kotlinAndroid.contains("isFailOnNoMatchingTests = false"))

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
}
