package com.mysmsapp.privatesms.convention

import org.junit.jupiter.api.Assertions.assertEquals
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
    fun `refresh_verification_metadata separates unit tests from Roborazzi and workflow raises timeout`() {
        val script = File(repoRoot, "scripts/ci/refresh_verification_metadata.sh").readText()
        val logicalLines = script.replace(Regex("""\\\r?\n\s*"""), " ").lines()
        val refreshInvocations =
            logicalLines
                .map { it.trim() }
                .filter { it.startsWith("run_refresh ") }

        assertTrue(refreshInvocations.isNotEmpty(), "Expected run_refresh invocations in refresh_verification_metadata.sh")
        refreshInvocations.forEach { invocation ->
            val hasUnitTest = Regex("""\btest\b""").containsMatchIn(invocation)
            val hasRoborazzi = invocation.contains("verifyRoborazzi")
            assertFalse(
                hasUnitTest && hasRoborazzi,
                "refresh_verification_metadata.sh must never combine test and verifyRoborazzi* in one Gradle call: $invocation",
            )
        }

        assertTrue(
            refreshInvocations.any {
                it.contains("-PskipRoborazzi=true") && Regex("""\btest\b""").containsMatchIn(it)
            },
            "refresh_verification_metadata.sh must run root test with -PskipRoborazzi=true",
        )
        assertTrue(
            refreshInvocations.any { invocation ->
                invocation.contains("-ProborazziOnly=true") &&
                    invocation.contains(":feature:inbox:verifyRoborazziDebug") &&
                    invocation.contains(":feature:finance:verifyRoborazziDebug") &&
                    invocation.contains(":feature:settings:verifyRoborazziStandardDebug")
            },
            "refresh_verification_metadata.sh must run verifyRoborazzi* tasks with -ProborazziOnly=true",
        )

        val workflow = File(repoRoot, ".github/workflows/refresh-gradle-verification.yml").readText()
        val timeoutMatch = Regex("""(?m)^\s*timeout-minutes:\s*(\d+)\s*$""").find(workflow)
        val timeoutMinutes = timeoutMatch?.groupValues?.get(1)?.toInt() ?: 0
        assertTrue(
            timeoutMinutes in 46..90,
            "refresh-gradle-verification.yml timeout-minutes must be in 46..90 for full --refresh-dependencies stages (got $timeoutMinutes)",
        )
        listOf("build", "release-build", "test", "roborazzi", "static").forEach { stage ->
            assertTrue(
                workflow.contains("./scripts/ci/refresh_verification_metadata.sh --stage $stage"),
                "refresh-gradle-verification.yml must invoke --stage $stage",
            )
        }
    }

    @Test
    fun `plugin and build-logic settings place gradlePluginPortal before mavenCentral with google scoping`() {
        val rootSettings = File(repoRoot, "settings.gradle.kts").readText()
        val rootPluginMgmt = rootSettings.substringAfter("pluginManagement {").substringBefore("dependencyResolutionManagement {")
        assertPluginRepoOrderAndGoogleScoping("settings.gradle.kts pluginManagement", rootPluginMgmt, requireGoogleScoping = true)

        val buildLogicSettings = File(repoRoot, "build-logic/settings.gradle.kts").readText()
        val blPluginMgmt =
            buildLogicSettings.substringAfter("pluginManagement {").substringBefore("dependencyResolutionManagement {")
        val blDepRes = buildLogicSettings.substringAfter("dependencyResolutionManagement {")
        assertPluginRepoOrderAndGoogleScoping("build-logic/settings.gradle.kts pluginManagement", blPluginMgmt, requireGoogleScoping = true)
        assertPluginRepoOrderAndGoogleScoping(
            "build-logic/settings.gradle.kts dependencyResolutionManagement",
            blDepRes,
            requireGoogleScoping = false,
        )
    }

    @Test
    fun `ci and release quick jobs enforce shell, hook, and YAML syntax checks`() {
        val syntaxScript = File(repoRoot, "scripts/ci/verify_ci_syntax.sh").readText()
        assertTrue(syntaxScript.contains("sh -n"), "verify_ci_syntax.sh must run sh -n on .githooks/pre-commit")
        assertTrue(syntaxScript.contains("bash -n"), "verify_ci_syntax.sh must run bash -n on scripts/ci/*.sh")
        assertTrue(syntaxScript.contains("safe_load"), "verify_ci_syntax.sh must parse GitHub YAML files with safe_load")

        val ciQuickJob = extractWorkflowJobBlock(File(repoRoot, ".github/workflows/ci.yml").readText(), "quick-checks")
        assertTrue(ciQuickJob.contains("./scripts/ci/verify_ci_syntax.sh"), "ci.yml quick-checks must run verify_ci_syntax.sh")
        assertTrue(
            ciQuickJob.contains("./scripts/ci/verify_ci_syntax.sh --self-test"),
            "ci.yml quick-checks must run verify_ci_syntax.sh --self-test",
        )

        val releaseQuickJob =
            extractWorkflowJobBlock(File(repoRoot, ".github/workflows/release.yml").readText(), "verify-quick-and-version")
        assertTrue(
            releaseQuickJob.contains("./scripts/ci/verify_ci_syntax.sh"),
            "release.yml verify-quick-and-version must run verify_ci_syntax.sh",
        )
        assertTrue(
            releaseQuickJob.contains("./scripts/ci/verify_ci_syntax.sh --self-test"),
            "release.yml verify-quick-and-version must run verify_ci_syntax.sh --self-test",
        )
    }

    private fun assertPluginRepoOrderAndGoogleScoping(
        label: String,
        block: String,
        requireGoogleScoping: Boolean,
    ) {
        val portalIdx = block.indexOf("gradlePluginPortal()")
        val mavenCentralIdx = block.indexOf("mavenCentral()")
        assertTrue(portalIdx >= 0, "$label must declare gradlePluginPortal()")
        assertTrue(mavenCentralIdx >= 0, "$label must declare mavenCentral()")
        assertTrue(
            portalIdx < mavenCentralIdx,
            "$label must place gradlePluginPortal() before mavenCentral() to avoid HTTP 429 aborts",
        )
        if (requireGoogleScoping) {
            assertTrue(
                block.contains("includeGroupByRegex(\"com\\\\.android.*\")") &&
                    block.contains("includeGroupByRegex(\"com\\\\.google.*\")") &&
                    block.contains("includeGroupByRegex(\"androidx.*\")"),
                "$label must keep google() content scoping for com.android.*, com.google.*, and androidx.*",
            )
        }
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

    @Test
    fun `verify_gradle_gates unit-test shards partition all 25 active modules without duplicates or omissions`() {
        val activeModules = parseActiveModules()
        assertEquals(25, activeModules.size, "Expected 25 active modules in settings.gradle.kts")

        val script = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        val shardNames = parseShellArrayItems(script, "UNIT_TEST_SHARD_NAMES")
        assertTrue(shardNames.size >= 2, "Expected multiple unit-test shards in UNIT_TEST_SHARD_NAMES")

        val modulesByShard =
            shardNames.associateWith { shardName ->
                val arrayName = "UNIT_TEST_SHARD_${shardName.uppercase().replace('-', '_')}_MODULES"
                val modules = parseShellArrayItems(script, arrayName)
                assertTrue(modules.isNotEmpty(), "Shard '$shardName' ($arrayName) must contain at least one module")
                modules
            }

        assertShardPartitionCoverage(activeModules, modulesByShard)

        val shardedStageBody = extractShellFunctionBody(script, "run_sharded_test_stage")
        assertTrue(
            Regex("""if\s+\[\[\s+"\${'$'}shard"\s*==\s*"[^"]+"\s*\]\][\s\S]*?:build-logic:convention:check""")
                .containsMatchIn(shardedStageBody),
            "run_sharded_test_stage() must gate :build-logic:convention:check to a single designated shard",
        )

        val ciWorkflow = File(repoRoot, ".github/workflows/ci.yml").readText()
        assertShardedUnitTestMatrixJob(
            workflowPath = ".github/workflows/ci.yml",
            jobName = "unit-tests",
            jobBlock = extractWorkflowJobBlock(ciWorkflow, "unit-tests"),
            expectedShards = shardNames,
        )

        val releaseWorkflow = File(repoRoot, ".github/workflows/release.yml").readText()
        assertShardedUnitTestMatrixJob(
            workflowPath = ".github/workflows/release.yml",
            jobName = "verify-unit-tests",
            jobBlock = extractWorkflowJobBlock(releaseWorkflow, "verify-unit-tests"),
            expectedShards = shardNames,
        )
    }

    private fun parseActiveModules(): List<String> =
        Regex(""""(:[a-z0-9:_-]+)"""")
            .findAll(File(repoRoot, "settings.gradle.kts").readText())
            .map { it.groupValues[1] }
            .distinct()
            .toList()

    private fun parseShellArrayItems(
        script: String,
        arrayName: String,
    ): List<String> =
        extractShellArrayBody(script, arrayName)
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }

    private fun assertShardPartitionCoverage(
        activeModules: List<String>,
        modulesByShard: Map<String, List<String>>,
    ) {
        val allShardedModules = modulesByShard.values.flatten()
        val duplicates =
            allShardedModules
                .groupingBy { it }
                .eachCount()
                .filterValues { it > 1 }
                .keys
        assertTrue(duplicates.isEmpty(), "Duplicate module(s) across unit-test shards: $duplicates")

        val missing = activeModules.toSet() - allShardedModules.toSet()
        val extra = allShardedModules.toSet() - activeModules.toSet()
        assertTrue(missing.isEmpty(), "Active module(s) missing from unit-test shards: $missing")
        assertTrue(extra.isEmpty(), "Unknown module(s) configured in unit-test shards: $extra")
        assertEquals(activeModules.size, allShardedModules.size)

        // Heavy modules must not stack on the same shard runner
        val heavyModules = listOf(":app", ":feature:backup", ":feature:settings", ":core:telephony")
        val heavyModuleShards =
            heavyModules.map { module ->
                modulesByShard.entries.first { (_, mods) -> module in mods }.key
            }
        assertEquals(
            heavyModules.size,
            heavyModuleShards.toSet().size,
            "Heavy modules $heavyModules must be assigned to distinct shards, got $heavyModuleShards",
        )
    }

    private fun assertShardedUnitTestMatrixJob(
        workflowPath: String,
        jobName: String,
        jobBlock: String,
        expectedShards: List<String>,
    ) {
        assertTrue(
            jobBlock.contains("fail-fast: false"),
            "$workflowPath job '$jobName' must set strategy.fail-fast: false",
        )
        assertTrue(
            jobBlock.contains("UNIT_TEST_SHARD: \${{ matrix.shard }}"),
            "$workflowPath job '$jobName' must pass UNIT_TEST_SHARD: \${{ matrix.shard }}",
        )
        assertTrue(
            jobBlock.contains("SKIP_ROBORAZZI: \"true\""),
            "$workflowPath job '$jobName' must keep SKIP_ROBORAZZI: \"true\"",
        )
        assertTrue(
            jobBlock.contains("name: unit-test-reports-\${{ matrix.shard }}"),
            "$workflowPath job '$jobName' must upload per-shard artifact name unit-test-reports-\${{ matrix.shard }}",
        )
        expectedShards.forEach { shard ->
            assertTrue(
                Regex("""(?m)^\s*-\s*$shard\s*$""").containsMatchIn(jobBlock),
                "$workflowPath job '$jobName' matrix.shard must include '$shard'",
            )
        }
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
