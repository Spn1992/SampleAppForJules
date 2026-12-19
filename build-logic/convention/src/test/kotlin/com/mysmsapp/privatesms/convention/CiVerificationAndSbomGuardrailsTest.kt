package com.mysmsapp.privatesms.convention

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class CiVerificationAndSbomGuardrailsTest {
    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "SPEC.md").exists() }
            ?: error("Unable to locate repository root containing settings.gradle.kts and SPEC.md")
    }

    @Test
    fun `refresh_verification_metadata script refreshes dependencies and covers build-logic check`() {
        val script = File(repoRoot, "scripts/ci/refresh_verification_metadata.sh").readText()
        val runRefreshBody = extractShellFunctionBody(script, "run_refresh")

        assertTrue(
            runRefreshBody.contains("--refresh-dependencies"),
            "run_refresh() must pass --refresh-dependencies so transitive POMs are re-resolved on warm CI caches",
        )
        assertTrue(
            runRefreshBody.contains("--write-verification-metadata sha256"),
            "run_refresh() must pass --write-verification-metadata sha256",
        )
        assertTrue(
            runRefreshBody.contains("GRADLE_ARGS"),
            "run_refresh() must forward extra caller GRADLE_ARGS (such as --max-workers=2 or --dry-run)",
        )
        assertTrue(
            Regex("""(?m)^\s*run_refresh\s+:build-logic:convention:check\s*$""").containsMatchIn(script),
            "refresh_verification_metadata.sh must invoke `run_refresh :build-logic:convention:check` in its own call",
        )
        assertTrue(
            Regex("""(?m)^\s*run_refresh\b.*\bverifyNative16KbAlignment\b""").containsMatchIn(script),
            "refresh_verification_metadata.sh must invoke verifyNative16KbAlignment so nativeAlignmentAudit checksums are refreshed",
        )
    }

    @Test
    fun `verify_gradle_gates script verifies native 16 KB alignment in both PR and full modes`() {
        val script = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        val buildStageBody = extractShellFunctionBody(script, "run_build_stage")
        val releaseAssemblyBody = extractShellFunctionBody(script, "run_serialized_release_assembly")

        val prBranch = buildStageBody.substringBefore("else")
        val fullBranch = buildStageBody.substringAfter("else")

        assertTrue(
            prBranch.contains("verifyStandardNative16KbAlignment"),
            "verify_gradle_gates.sh PR mode must invoke verifyStandardNative16KbAlignment to validate nativeAlignmentAudit checksums",
        )
        assertTrue(
            fullBranch.contains("run_serialized_release_assembly"),
            "verify_gradle_gates.sh full mode must delegate release assembly to run_serialized_release_assembly",
        )
        assertTrue(
            releaseAssemblyBody.contains("verifyNative16KbAlignment"),
            "verify_gradle_gates.sh full mode must invoke verifyNative16KbAlignment",
        )
    }

    @Test
    fun `verify_gradle_gates test stage runs both standard and offline debug unit tests in PR mode`() {
        val script = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        val prUnitTestTasksBody = extractShellArrayBody(script, "PR_UNIT_TEST_TASKS")
        val testStageBody = extractShellFunctionBody(script, "run_test_stage")

        assertTrue(
            Regex("""\btestDebugUnitTest\b""").containsMatchIn(prUnitTestTasksBody),
            "PR_UNIT_TEST_TASKS must include testDebugUnitTest for unflavored Android library modules",
        )
        assertTrue(
            Regex("""\btestStandardDebugUnitTest\b""").containsMatchIn(prUnitTestTasksBody),
            "PR_UNIT_TEST_TASKS must include testStandardDebugUnitTest for standard-flavor modules",
        )
        assertTrue(
            Regex("""\btestOfflineDebugUnitTest\b""").containsMatchIn(prUnitTestTasksBody),
            "PR_UNIT_TEST_TASKS must include testOfflineDebugUnitTest for offline-flavor modules",
        )
        assertFalse(
            Regex("""\btestStandardReleaseUnitTest\b""").containsMatchIn(prUnitTestTasksBody),
            "PR_UNIT_TEST_TASKS should keep standard release unit tests scoped to --full mode",
        )
        assertFalse(
            Regex("""\btestOfflineReleaseUnitTest\b""").containsMatchIn(prUnitTestTasksBody),
            "PR_UNIT_TEST_TASKS should keep offline release unit tests scoped to --full mode",
        )

        assertTrue(
            testStageBody.contains("else"),
            "run_test_stage() must branch between PR mode and full mode",
        )
        val prBranch = testStageBody.substringBefore("else")
        val fullBranch = testStageBody.substringAfter("else")
        assertTrue(
            prBranch.contains("PR_UNIT_TEST_TASKS"),
            "run_test_stage() PR mode must execute PR_UNIT_TEST_TASKS",
        )
        assertTrue(
            Regex("""\btest\b""").containsMatchIn(fullBranch),
            "run_test_stage() full mode must execute the root test task",
        )
    }

    @Test
    fun `verify_gradle_gates static stage runs lintRelease and lintStandardRelease in PR mode and all lint tasks in full mode`() {
        val script = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        val staticStageBody = extractShellFunctionBody(script, "run_static_stage")

        assertTrue(
            staticStageBody.contains("else"),
            "run_static_stage() must branch between PR mode and full mode",
        )

        val prBranch = staticStageBody.substringBefore("else")
        val fullBranch = staticStageBody.substringAfter("else")

        assertTrue(
            Regex("""\blintRelease\b""").containsMatchIn(prBranch),
            "verify_gradle_gates.sh static stage PR mode must invoke lintRelease to cover unflavored Android library modules",
        )
        assertTrue(
            Regex("""\blintStandardRelease\b""").containsMatchIn(prBranch),
            "verify_gradle_gates.sh static stage PR mode must invoke lintStandardRelease to cover flavored Android modules",
        )
        assertFalse(
            Regex("""\blintOfflineRelease\b""").containsMatchIn(prBranch),
            "verify_gradle_gates.sh static stage PR mode should skip lintOfflineRelease on pull requests",
        )

        assertTrue(
            Regex("""\blintRelease\b""").containsMatchIn(fullBranch),
            "verify_gradle_gates.sh static stage full mode must invoke lintRelease",
        )
        assertTrue(
            Regex("""\blintStandardRelease\b""").containsMatchIn(fullBranch),
            "verify_gradle_gates.sh static stage full mode must invoke lintStandardRelease",
        )
        assertTrue(
            Regex("""\blintOfflineRelease\b""").containsMatchIn(fullBranch),
            "verify_gradle_gates.sh static stage full mode must invoke lintOfflineRelease",
        )
    }

    @Test
    fun `ci and release static SBOM jobs export SOURCE_DATE_EPOCH before running static stage`() {
        val ciWorkflow = File(repoRoot, ".github/workflows/ci.yml").readText()
        val ciStaticJob = extractWorkflowJobBlock(ciWorkflow, "static-analysis-and-sbom")
        assertSourceDateEpochBeforeStaticStage(
            workflowPath = ".github/workflows/ci.yml",
            jobName = "static-analysis-and-sbom",
            jobBlock = ciStaticJob,
        )

        val releaseWorkflow = File(repoRoot, ".github/workflows/release.yml").readText()
        val releaseStaticJob = extractWorkflowJobBlock(releaseWorkflow, "verify-static-and-sbom")
        assertSourceDateEpochBeforeStaticStage(
            workflowPath = ".github/workflows/release.yml",
            jobName = "verify-static-and-sbom",
            jobBlock = releaseStaticJob,
        )
    }

    private fun assertSourceDateEpochBeforeStaticStage(
        workflowPath: String,
        jobName: String,
        jobBlock: String,
    ) {
        val exportStatement = """export SOURCE_DATE_EPOCH="$(git log -1 --format=%ct)""""
        val staticStageCommand = "./scripts/ci/verify_gradle_gates.sh --stage static"

        val exportIndex = jobBlock.indexOf(exportStatement)
        val staticStageIndex = jobBlock.indexOf(staticStageCommand)

        assertTrue(
            exportIndex >= 0,
            "$workflowPath job '$jobName' must export SOURCE_DATE_EPOCH from git commit timestamp",
        )
        assertTrue(
            staticStageIndex >= 0,
            "$workflowPath job '$jobName' must invoke $staticStageCommand",
        )
        assertTrue(
            exportIndex < staticStageIndex,
            "$workflowPath job '$jobName' must export SOURCE_DATE_EPOCH before running $staticStageCommand",
        )
    }

    private fun extractShellArrayBody(
        script: String,
        arrayName: String,
    ): String {
        val match =
            Regex("""(?ms)^$arrayName=\((.*?)^\)$""").find(script)
                ?: error("Unable to find shell array '$arrayName' in script")
        return match.groupValues[1]
    }

    private fun extractShellFunctionBody(
        script: String,
        functionName: String,
    ): String {
        val match =
            Regex("""(?ms)^$functionName\(\)\s*\{(.*?)^\}""").find(script)
                ?: error("Unable to find shell function '$functionName' in script")
        return match.groupValues[1]
    }

    private fun extractWorkflowJobBlock(
        workflowYaml: String,
        jobName: String,
    ): String {
        val lines = workflowYaml.lines()
        val startIndex = lines.indexOfFirst { it == "  $jobName:" }
        assertTrue(startIndex >= 0, "Unable to locate job '$jobName' in workflow")
        val endIndex =
            ((startIndex + 1) until lines.size)
                .firstOrNull { index ->
                    val line = lines[index]
                    line.matches(Regex("""^  [A-Za-z0-9_-]+:\s*$"""))
                }
                ?: lines.size
        return lines.subList(startIndex, endIndex).joinToString("\n")
    }
}
