package com.mysmsapp.privatesms.convention

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Properties

@Suppress("LargeClass")
class CiVerificationAndSbomGuardrailsTest {
    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "SPEC.md").exists() }
            ?: error("Unable to locate repository root containing settings.gradle.kts and SPEC.md")
    }

    @Test
    fun `refresh_verification_metadata script uses resolution-only tasks and trailing strict verification`() {
        val script = File(repoRoot, "scripts/ci/refresh_verification_metadata.sh").readText()
        val runRefreshBody = extractShellFunctionBody(script, "run_refresh")
        val runStrictVerifyBody = extractShellFunctionBody(script, "run_strict_verify")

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
            runStrictVerifyBody.contains("--dependency-verification=strict"),
            "run_strict_verify() must enforce --dependency-verification=strict after metadata capture",
        )
        assertTrue(
            runStrictVerifyBody.contains("GRADLE_ARGS"),
            "run_strict_verify() must forward extra caller GRADLE_ARGS (such as --max-workers=2 or --dry-run)",
        )

        val allTasksBody = extractShellArrayBody(script, "ALL_RESOLUTION_TASKS")
        listOf(
            ":build-logic:convention:resolveVerificationDependencies",
            "resolveVerificationDependencies",
            ":app:licensee",
        ).forEach { expectedTask ->
            assertTrue(
                allTasksBody.contains(expectedTask),
                "ALL_RESOLUTION_TASKS in refresh_verification_metadata.sh must include $expectedTask",
            )
        }

        val roborazziTasksBody = extractShellArrayBody(script, "ROBORAZZI_RESOLUTION_TASKS")
        listOf(
            ":feature:inbox:resolveVerificationDependencies",
            ":feature:finance:resolveVerificationDependencies",
            ":feature:settings:resolveVerificationDependencies",
        ).forEach { expectedTask ->
            assertTrue(
                roborazziTasksBody.contains(expectedTask),
                "ROBORAZZI_RESOLUTION_TASKS must include $expectedTask",
            )
        }

        val runAllBody = extractShellFunctionBody(script, "run_all_refresh")
        assertTrue(
            runAllBody.contains("run_refresh") && runAllBody.contains("run_strict_verify"),
            "run_all_refresh() must invoke run_refresh followed by trailing run_strict_verify",
        )
        assertTrue(
            runAllBody.indexOf("run_refresh") < runAllBody.indexOf("run_strict_verify"),
            "run_all_refresh() must execute run_strict_verify after run_refresh",
        )

        assertRefreshScriptExcludesAssertionTasks(script)
    }

    private fun assertRefreshScriptExcludesAssertionTasks(script: String) {
        val logicalLines = script.replace(Regex("""\\\r?\n\s*"""), " ").lines()
        val refreshInvocations =
            logicalLines
                .map { it.trim() }
                .filter { it.startsWith("run_refresh ") }
        assertTrue(refreshInvocations.isNotEmpty(), "Expected run_refresh invocations in refresh_verification_metadata.sh")

        val forbiddenAssertionPatterns =
            listOf(
                Regex("""\btest\b"""),
                Regex("""\bverifyRoborazzi\w*\b"""),
                Regex("""\blintRelease\b"""),
                Regex("""\blintStandardRelease\b"""),
                Regex("""\blintOfflineRelease\b"""),
                Regex("""\bdetekt\b"""),
                Regex("""\bspotlessCheck\b"""),
                Regex("""\bassembleStandardRelease\b"""),
                Regex("""\bassembleOfflineRelease\b"""),
                Regex(""":build-logic:convention:check\b"""),
            )
        refreshInvocations.forEach { invocation ->
            forbiddenAssertionPatterns.forEach { pattern ->
                assertFalse(
                    pattern.containsMatchIn(invocation),
                    "refresh_verification_metadata.sh must stay resolution-only and never run '${pattern.pattern}': $invocation",
                )
            }
        }
    }

    @Test
    fun `resolution tasks cover all 25 modules, build-logic, nativeAlignmentAudit, Roborazzi, static tools, and workflow`() {
        val activeModules = parseActiveModules()
        assertEquals(25, activeModules.size, "Expected 25 active modules in settings.gradle.kts")

        val rootGradle = File(repoRoot, "build.gradle.kts").readText()
        assertFalse(
            rootGradle.contains("allprojects {") || rootGradle.contains("subprojects {"),
            "build.gradle.kts must not use legacy allprojects { } or subprojects { } mutation blocks",
        )
        assertVerificationDependenciesConventionPluginWiring(repoRoot)
        listOf(
            "nativeAlignmentAudit",
            "androidLintVerificationAudit",
            "spotlessKtlintVerificationAudit",
            "androidAapt2VerificationAudit",
            "kspVerificationAudit",
        ).forEach { configName ->
            assertTrue(
                rootGradle.contains("configurations.resolvable(\"$configName\")"),
                "build.gradle.kts must declare role-locked resolvable audit configuration '$configName'",
            )
            assertFalse(
                rootGradle.contains("configurations.create(\"$configName\")"),
                "build.gradle.kts must not declare legacy mutable audit configuration '$configName'",
            )
        }

        val buildLogicGradle = File(repoRoot, "build-logic/convention/build.gradle.kts").readText()
        assertTrue(
            buildLogicGradle.contains("abstract class ResolveVerificationDependenciesTask : DefaultTask()") &&
                buildLogicGradle.contains("@get:InputFiles") &&
                buildLogicGradle.contains("tasks.register<ResolveVerificationDependenciesTask>(\"resolveVerificationDependencies\")"),
            "build-logic/convention/build.gradle.kts must register a configuration-cache-safe resolveVerificationDependencies task",
        )

        val workflow = File(repoRoot, ".github/workflows/refresh-gradle-verification.yml").readText()
        val timeoutMatch = Regex("""(?m)^\s*timeout-minutes:\s*(\d+)\s*$""").find(workflow)
        val timeoutMinutes = timeoutMatch?.groupValues?.get(1)?.toInt() ?: 0
        assertTrue(
            timeoutMinutes in 46..90,
            "refresh-gradle-verification.yml timeout-minutes must be in 46..90 (got $timeoutMinutes)",
        )
        assertTrue(
            workflow.contains("./scripts/ci/refresh_verification_metadata.sh --stage all"),
            "refresh-gradle-verification.yml must invoke ./scripts/ci/refresh_verification_metadata.sh --stage all",
        )
        assertTrue(
            workflow.contains("dependabot[bot]") && workflow.contains("gradle/libs.versions.toml"),
            "refresh-gradle-verification.yml must preserve Dependabot PR author and file allowlist validations",
        )
    }

    @Test
    fun `workflows disable checkout credential persistence and refresh workflow splits write privileges`() {
        val workflowsDir = File(repoRoot, ".github/workflows")
        val workflowFiles =
            workflowsDir
                .listFiles { file -> file.isFile && (file.extension == "yml" || file.extension == "yaml") }
                ?.sortedBy { it.name }
                .orEmpty()
        assertTrue(workflowFiles.isNotEmpty(), "Expected workflow YAML files under .github/workflows")

        val checkoutRegex = Regex("""(?m)^\s*(?:-\s+)?uses:\s*actions/checkout@[0-9a-f]{40}\b""")
        val persistFalseRegex = Regex("""(?m)^\s+persist-credentials:\s*false\s*(?:#.*)?$""")
        var totalCheckouts = 0
        workflowFiles.forEach { workflowFile ->
            val yaml = workflowFile.readText()
            extractWorkflowJobNames(yaml).forEach { jobName ->
                val jobBlock = extractWorkflowJobBlock(yaml, jobName)
                extractWorkflowStepBlocks(jobBlock).forEachIndexed { idx, stepBlock ->
                    if (checkoutRegex.containsMatchIn(stepBlock)) {
                        totalCheckouts++
                        assertTrue(
                            persistFalseRegex.containsMatchIn(stepBlock),
                            "${workflowFile.name} job '$jobName' step #${idx + 1} must set persist-credentials: false on actions/checkout",
                        )
                    }
                }
            }
        }
        assertTrue(totalCheckouts >= 16, "Expected at least 16 hardened actions/checkout steps, found $totalCheckouts")

        val refreshWorkflow = File(workflowsDir, "refresh-gradle-verification.yml").readText()
        assertEquals(
            listOf("refresh-verification-metadata", "commit-verification-metadata"),
            extractWorkflowJobNames(refreshWorkflow),
            "refresh-gradle-verification.yml must keep refresh-verification-metadata first followed by commit-verification-metadata",
        )

        val refreshJob = extractWorkflowJobBlock(refreshWorkflow, "refresh-verification-metadata")
        val commitJob = extractWorkflowJobBlock(refreshWorkflow, "commit-verification-metadata")
        assertRefreshMetadataReadOnlyJob(refreshJob)
        assertCommitMetadataWriteJob(commitJob)
    }

    private fun assertRefreshMetadataReadOnlyJob(refreshJob: String) {
        val permissionsBlock =
            refreshJob
                .substringAfter("    permissions:\n", missingDelimiterValue = "")
                .substringBefore("    outputs:")
        assertTrue(
            permissionsBlock.contains("      contents: read") && permissionsBlock.contains("      pull-requests: read"),
            "refresh-verification-metadata must declare contents: read and pull-requests: read",
        )
        assertFalse(
            permissionsBlock.contains("contents: write"),
            "refresh-verification-metadata must not grant contents: write",
        )
        assertTrue(
            refreshJob.contains(".head.sha") && refreshJob.contains("head_sha="),
            "validate-pr must export head_sha from .head.sha",
        )
        assertTrue(
            refreshJob.contains("ref: \${{ steps.validate-pr.outputs.head_sha }}"),
            "refresh-verification-metadata must check out validated head_sha",
        )
        assertFalse(
            Regex("""(?m)^\s+ref:\s*\$\{\{\s*steps\.validate-pr\.outputs\.head_ref\s*\}\}""").containsMatchIn(refreshJob),
            "refresh-verification-metadata must not check out mutable head_ref",
        )
        assertTrue(
            refreshJob.contains("sha256sum gradle/verification-metadata.xml") &&
                refreshJob.contains("metadata_changed=") &&
                refreshJob.contains("metadata_sha256="),
            "refresh-verification-metadata must record metadata_changed and SHA-256 digest outputs",
        )
        assertTrue(
            Regex("""uses:\s*actions/upload-artifact@[0-9a-f]{40}\b""").containsMatchIn(refreshJob) &&
                refreshJob.contains("retention-days: 1"),
            "refresh-verification-metadata must upload verification-metadata.xml with SHA-pinned actions/upload-artifact and short retention",
        )
        assertFalse(
            refreshJob.contains("git push"),
            "refresh-verification-metadata must not run git push",
        )
    }

    private fun assertCommitMetadataWriteJob(commitJob: String) {
        assertTrue(
            commitJob.contains("needs: [refresh-verification-metadata]"),
            "commit-verification-metadata must depend on refresh-verification-metadata",
        )
        assertTrue(
            commitJob.contains("if: needs.refresh-verification-metadata.outputs.metadata_changed == 'true'"),
            "commit-verification-metadata must run only when metadata_changed == 'true'",
        )
        assertTrue(
            commitJob.contains("    timeout-minutes: 10"),
            "commit-verification-metadata must declare timeout-minutes: 10",
        )
        val permissionsBlock =
            commitJob
                .substringAfter("    permissions:\n", missingDelimiterValue = "")
                .substringBefore("    steps:")
        assertTrue(
            permissionsBlock.contains("      contents: write") && permissionsBlock.contains("      pull-requests: read"),
            "commit-verification-metadata must declare contents: write and pull-requests: read",
        )
        assertTrue(
            commitJob.contains("ref: \${{ needs.refresh-verification-metadata.outputs.head_sha }}"),
            "commit-verification-metadata must check out upstream head_sha",
        )
        assertTrue(
            Regex("""uses:\s*actions/download-artifact@[0-9a-f]{40}\b""").containsMatchIn(commitJob),
            "commit-verification-metadata must download artifact with SHA-pinned actions/download-artifact",
        )
        assertTrue(
            commitJob.contains("sha256sum ") &&
                commitJob.contains("EXPECTED_SHA256: \${{ needs.refresh-verification-metadata.outputs.metadata_sha256 }}"),
            "commit-verification-metadata must verify artifact SHA-256 against upstream metadata_sha256 output",
        )
        assertTrue(
            commitJob.contains("git diff --name-only") &&
                commitJob.contains("gradle/verification-metadata.xml"),
            "commit-verification-metadata must confirm only gradle/verification-metadata.xml changed",
        )
        assertFalse(
            commitJob.contains("./gradlew") ||
                commitJob.contains("refresh_verification_metadata.sh") ||
                commitJob.contains("setup-android-gradle"),
            "commit-verification-metadata must not run Gradle commands",
        )
        assertTrue(
            commitJob.contains("GIT_CONFIG_COUNT=1") &&
                commitJob.contains("http.https://github.com/.extraheader") &&
                commitJob.contains("--force-with-lease=\"refs/heads/\${HEAD_REF}:\${HEAD_SHA}\""),
            "commit-verification-metadata must authenticate git push via step-scoped env and compare-and-swap against HEAD_SHA",
        )
    }

    private fun extractWorkflowStepBlocks(jobBlock: String): List<String> {
        val lines = jobBlock.lines()
        val stepsStart = lines.indexOfFirst { it.trimEnd() == "    steps:" }
        if (stepsStart < 0) return emptyList()
        val blocks = mutableListOf<MutableList<String>>()
        for (line in lines.drop(stepsStart + 1)) {
            if (line.startsWith("      - ")) {
                blocks.add(mutableListOf(line))
            } else if (blocks.isNotEmpty()) {
                blocks.last().add(line)
            }
        }
        return blocks.map { it.joinToString("\n") }
    }

    @Test
    fun `root build dynamically resolves aapt2 and KSP2 runtime artifacts for verification audit`() {
        val rootGradle = File(repoRoot, "build.gradle.kts").readText()
        listOf(
            "com/android/build/gradle/internal/res/aapt2_version.properties",
            "Version.ANDROID_GRADLE_PLUGIN_VERSION",
            "SdkConstants.currentPlatform()",
            "com.android.tools.build:aapt2:",
        ).forEach { expectedToken ->
            assertTrue(
                rootGradle.contains(expectedToken),
                "build.gradle.kts must reference '$expectedToken' for androidAapt2VerificationAudit",
            )
        }
        listOf(
            "KSP_VERSION",
            "com.google.devtools.ksp:symbol-processing-api:",
            "com.google.devtools.ksp:symbol-processing-common-deps:",
            "com.google.devtools.ksp:symbol-processing-aa-embeddable:",
        ).forEach { expectedToken ->
            assertTrue(
                rootGradle.contains(expectedToken),
                "build.gradle.kts must reference '$expectedToken' for kspVerificationAudit",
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
        assertTrue(
            syntaxScript.contains("shellcheck --shell=sh"),
            "verify_ci_syntax.sh must run shellcheck --shell=sh on .githooks/pre-commit",
        )
        assertTrue(
            syntaxScript.contains("shellcheck --shell=bash"),
            "verify_ci_syntax.sh must run shellcheck --shell=bash on scripts/ci/*.sh",
        )
        assertTrue(syntaxScript.contains("actionlint"), "verify_ci_syntax.sh must run actionlint on workflow YAML files")

        val installerScript = File(repoRoot, "scripts/ci/install_security_scanners.sh").readText()
        assertTrue(
            installerScript.contains("ACTIONLINT_SHA256=") && installerScript.contains("actionlint)"),
            "install_security_scanners.sh must pin ACTIONLINT_SHA256 and support --only actionlint",
        )

        val ciQuickJob = extractWorkflowJobBlock(File(repoRoot, ".github/workflows/ci.yml").readText(), "quick-checks")
        assertQuickJobSyntaxAndActionlintWiring("ci.yml:quick-checks", ciQuickJob)

        val releaseQuickJob =
            extractWorkflowJobBlock(File(repoRoot, ".github/workflows/release.yml").readText(), "verify-quick-and-version")
        assertQuickJobSyntaxAndActionlintWiring("release.yml:verify-quick-and-version", releaseQuickJob)

        val preCommitHook = File(repoRoot, ".githooks/pre-commit").readText()
        assertTrue(preCommitHook.contains("shellcheck --shell=sh"), ".githooks/pre-commit must run shellcheck --shell=sh")
        assertTrue(preCommitHook.contains("shellcheck --shell=bash"), ".githooks/pre-commit must run shellcheck --shell=bash")
        assertTrue(preCommitHook.contains("actionlint"), ".githooks/pre-commit must run actionlint on staged workflows")

        val agentsDoc = File(repoRoot, "AGENTS.md").readText()
        assertTrue(
            agentsDoc.contains("shellcheck") &&
                agentsDoc.contains("actionlint") &&
                agentsDoc.contains("--only actionlint"),
            "AGENTS.md must document shellcheck and SHA-256-verified actionlint setup",
        )
        assertTrue(
            agentsDoc.contains("--stage release-assemble") && agentsDoc.contains("verify-isolation-gates"),
            "AGENTS.md must document --stage release-assemble and verify-isolation-gates",
        )
    }

    private fun assertQuickJobSyntaxAndActionlintWiring(
        jobLabel: String,
        jobBlock: String,
    ) {
        val actionlintInstallToken = "./scripts/ci/install_security_scanners.sh \"\$RUNNER_TEMP/security-bin\" --only actionlint"
        val syntaxScriptToken = "./scripts/ci/verify_ci_syntax.sh"
        val installIdx = jobBlock.indexOf(actionlintInstallToken)
        val syntaxIdx = jobBlock.indexOf(syntaxScriptToken)
        assertTrue(
            jobBlock.contains("key: security-scanners-"),
            "$jobLabel must use the security-scanners- cache key prefix for automatic cache pruning",
        )
        assertTrue(installIdx >= 0, "$jobLabel must install SHA-256-verified actionlint via install_security_scanners.sh --only actionlint")
        assertTrue(syntaxIdx >= 0, "$jobLabel must run verify_ci_syntax.sh")
        assertTrue(installIdx < syntaxIdx, "$jobLabel must install actionlint before running verify_ci_syntax.sh")
        assertTrue(
            jobBlock.contains("./scripts/ci/verify_ci_syntax.sh --self-test"),
            "$jobLabel must run verify_ci_syntax.sh --self-test",
        )
    }

    @Test
    fun `pre-commit hook runs staged self-test for every CI and release quick-check self-test script`() {
        val ciQuickJob = extractWorkflowJobBlock(File(repoRoot, ".github/workflows/ci.yml").readText(), "quick-checks")
        val releaseQuickJob =
            extractWorkflowJobBlock(File(repoRoot, ".github/workflows/release.yml").readText(), "verify-quick-and-version")

        val ciSelfTestScripts = extractWorkflowSelfTestScripts(ciQuickJob)
        val releaseSelfTestScripts = extractWorkflowSelfTestScripts(releaseQuickJob)

        assertTrue(ciSelfTestScripts.isNotEmpty(), "Expected --self-test script invocations in ci.yml quick-checks")
        assertEquals(
            ciSelfTestScripts,
            releaseSelfTestScripts,
            "ci.yml quick-checks and release.yml verify-quick-and-version must invoke the same --self-test CI scripts",
        )
        assertTrue(
            "scripts/ci/verify_ci_syntax.sh" in ciSelfTestScripts,
            "Expected scripts/ci/verify_ci_syntax.sh in workflow --self-test invocations",
        )

        val preCommitHook = File(repoRoot, ".githooks/pre-commit").readText()
        val scriptsCaseBlock =
            Regex("""(?ms)^\s*scripts/\*\.sh\)(.*?)^\s*;;""")
                .find(preCommitHook)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate scripts/*.sh) case block in .githooks/pre-commit")
        val selfTestGuardBlock =
            Regex("""(?ms)\bif\b(.*?)\bthen\b\s*run_staged_self_test\s+"\${'$'}file"""")
                .find(scriptsCaseBlock)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate run_staged_self_test guard in .githooks/pre-commit")
        val hookSelfTestScripts =
            Regex("""\[\s*"\${'$'}file"\s*=\s*"(scripts/ci/[A-Za-z0-9_.-]+\.sh)"\s*\]""")
                .findAll(selfTestGuardBlock)
                .map { it.groupValues[1] }
                .toSet()

        val missingFromHook = (ciSelfTestScripts + releaseSelfTestScripts) - hookSelfTestScripts
        assertTrue(
            missingFromHook.isEmpty(),
            ".githooks/pre-commit must run run_staged_self_test for every CI/release --self-test script; missing: $missingFromHook",
        )
    }

    @Test
    fun `pre-commit hook validates staged ruleset JSON and runs staged branch-protection verification`() {
        val preCommitHook = File(repoRoot, ".githooks/pre-commit").readText()

        val validateJsonBody = extractShellFunctionBody(preCommitHook, "validate_staged_json")
        assertTrue(
            validateJsonBody.contains("""git show ":${'$'}{file_path}""""),
            "validate_staged_json() must read the staged blob via git show",
        )
        assertTrue(
            validateJsonBody.contains("python3 -m json.tool") && validateJsonBody.contains("ruby -rjson"),
            "validate_staged_json() must support python3 -m json.tool and ruby -rjson",
        )
        assertTrue(
            validateJsonBody.contains("return 1"),
            "validate_staged_json() must fail closed when JSON is invalid or no parser is available",
        )

        val rulesetsCaseBlock =
            Regex("""(?ms)^\s*\.github/rulesets/\*\.json\)(.*?)^\s*;;""")
                .find(preCommitHook)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate .github/rulesets/*.json) case block in .githooks/pre-commit")
        assertTrue(
            rulesetsCaseBlock.contains("""validate_staged_json "${'$'}file""""),
            ".githooks/pre-commit .github/rulesets/*.json) case must invoke validate_staged_json",
        )

        val verifyBranchProtectionBody = extractShellFunctionBody(preCommitHook, "verify_staged_branch_protection")
        assertTrue(
            verifyBranchProtectionBody.contains("command -v python3"),
            "verify_staged_branch_protection() must fail closed if python3 is unavailable",
        )
        assertTrue(
            verifyBranchProtectionBody.contains("git ls-files --cached -- .github/rulesets .github/workflows/ci.yml") &&
                verifyBranchProtectionBody.contains("""git show ":${'$'}{bp_file}""""),
            "verify_staged_branch_protection() must materialize cached .github/rulesets and .github/workflows/ci.yml blobs",
        )
        assertTrue(
            verifyBranchProtectionBody.contains("""materialize_staged_executable "scripts/ci/verify_branch_protection.sh"""") &&
                verifyBranchProtectionBody.contains("""scripts/ci/verify_branch_protection.sh"""),
            "verify_staged_branch_protection() must materialize staged scripts/ci/verify_branch_protection.sh or fall back to repo copy",
        )

        assertBranchProtectionHookTriggerParity(preCommitHook)
    }

    private fun assertBranchProtectionHookTriggerParity(preCommitHook: String) {
        val branchProtectionTriggerRegex =
            Regex(
                """(?ms)if\s+printf\s+'%s\\n'\s+"\${'$'}STAGED_ALL"\s*\|\s*grep\s+-Eq\s+'([^']+)'\s*;\s*then\s+verify_staged_branch_protection\s+fi""",
            )
        val triggerPattern =
            branchProtectionTriggerRegex
                .find(preCommitHook)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate STAGED_ALL trigger for verify_staged_branch_protection in .githooks/pre-commit")
        val triggerMatcher = Regex(triggerPattern)
        listOf(
            ".github/rulesets/default-branch-protection.json",
            ".github/workflows/ci.yml",
            "scripts/ci/verify_branch_protection.sh",
        ).forEach { expectedTriggerPath ->
            assertTrue(
                triggerMatcher.containsMatchIn(expectedTriggerPath),
                "verify_staged_branch_protection STAGED_ALL trigger must match '$expectedTriggerPath' (pattern: $triggerPattern)",
            )
        }
    }

    @Test
    fun `AGENTS doc documents all active unit-test shards and CI helper self-test commands`() {
        val agentsDoc = File(repoRoot, "AGENTS.md").readText()
        val gradleGatesScript = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        assertAgentsDocUnitTestShards(agentsDoc, gradleGatesScript)

        val ciQuickJob = extractWorkflowJobBlock(File(repoRoot, ".github/workflows/ci.yml").readText(), "quick-checks")
        val releaseQuickJob =
            extractWorkflowJobBlock(File(repoRoot, ".github/workflows/release.yml").readText(), "verify-quick-and-version")
        val workflowSelfTestScripts = extractWorkflowSelfTestScripts(ciQuickJob) + extractWorkflowSelfTestScripts(releaseQuickJob)

        assertTrue(workflowSelfTestScripts.isNotEmpty(), "Expected workflow --self-test scripts to verify in AGENTS.md")
        workflowSelfTestScripts.forEach { scriptPath ->
            val command = "./$scriptPath --self-test"
            assertTrue(
                agentsDoc.contains(command),
                "AGENTS.md must document CI helper self-test command '$command'",
            )
        }
        assertTrue(
            Regex("""(?m)^\s*\./scripts/ci/verify_ci_syntax\.sh\s*$""").containsMatchIn(agentsDoc),
            "AGENTS.md must document standalone './scripts/ci/verify_ci_syntax.sh' command",
        )
    }

    private fun assertAgentsDocUnitTestShards(
        agentsDoc: String,
        gradleGatesScript: String,
    ) {
        val activeShards = parseShellArrayItems(gradleGatesScript, "UNIT_TEST_SHARD_NAMES")
        assertTrue(activeShards.isNotEmpty(), "Expected active shards in UNIT_TEST_SHARD_NAMES")
        val shardGroupingLine =
            agentsDoc
                .lineSequence()
                .firstOrNull { it.contains("Shard module grouping:") }
                ?: error("AGENTS.md must contain a 'Shard module grouping:' summary line")
        activeShards.forEach { shard ->
            assertTrue(
                agentsDoc.contains("`$shard`"),
                "AGENTS.md must document active unit-test shard `$shard` from verify_gradle_gates.sh",
            )
            val arrayName = "UNIT_TEST_SHARD_${shard.uppercase().replace('-', '_')}_MODULES"
            val expectedModules = parseShellArrayItems(gradleGatesScript, arrayName)
            val shardEntryMatch =
                Regex("""`${Regex.escape(shard)}`\s*\(([^)]+)\)""")
                    .find(shardGroupingLine)
                    ?: error("AGENTS.md must list module grouping for shard `$shard`")
            val documentedModules =
                Regex("""`(:[a-z0-9:_-]+)`""")
                    .findAll(shardEntryMatch.groupValues[1])
                    .map { it.groupValues[1] }
                    .toList()
            assertEquals(
                expectedModules,
                documentedModules,
                "AGENTS.md module grouping for shard `$shard` must match $arrayName in verify_gradle_gates.sh",
            )
        }
        val removedShards =
            listOf(
                "backup-and-security" to "backup-and-security",
                "app-and-core" to "app-and-core",
                "`backup-standard`" to "backup-standard",
                "backup-offline-and-security" to "backup-offline-and-security",
                "settings-and-features" to "settings-and-features",
                "telephony-and-messaging" to "telephony-and-messaging",
            )
        removedShards.forEach { (needle, label) ->
            assertFalse(
                agentsDoc.contains(needle),
                "AGENTS.md must not reference removed unit-test shard '$label'",
            )
        }
    }

    private fun extractWorkflowSelfTestScripts(jobBlock: String): Set<String> =
        Regex("""(?:\./)?(scripts/ci/[A-Za-z0-9_.-]+\.sh)\s+--self-test""")
            .findAll(jobBlock)
            .map { it.groupValues[1] }
            .toSet()

    @Test
    fun `release workflow infers and propagates is_prerelease for semver pre-release tags`() {
        val releaseWorkflow = File(repoRoot, ".github/workflows/release.yml").readText()
        val verifyJob = extractWorkflowJobBlock(releaseWorkflow, "verify-quick-and-version")
        val publishJob = extractWorkflowJobBlock(releaseWorkflow, "publish-release")

        assertTrue(
            verifyJob.contains("is_prerelease: \${{ steps.validate-version.outputs.is_prerelease }}"),
            "release.yml verify-quick-and-version must expose is_prerelease job output",
        )
        assertTrue(
            verifyJob.contains("INPUT_PRERELEASE: \${{ inputs.prerelease }}"),
            "release.yml validate-version must read inputs.prerelease",
        )
        assertTrue(
            verifyJob.contains("""^v[0-9]+\.[0-9]+\.[0-9]+-[0-9A-Za-z.-]+$"""),
            "release.yml validate-version must detect semver pre-release tags matching ^v[0-9]+\\.[0-9]+\\.[0-9]+-[0-9A-Za-z.-]+$",
        )
        assertTrue(
            verifyJob.contains("""echo "is_prerelease=${'$'}IS_PRERELEASE""""),
            "release.yml validate-version must export is_prerelease to GITHUB_OUTPUT",
        )

        val propagatedEnv = "IS_PRERELEASE: \${{ needs.verify-quick-and-version.outputs.is_prerelease }}"
        val propagatedCount = Regex(Regex.escape(propagatedEnv)).findAll(publishJob).count()
        assertTrue(
            propagatedCount >= 2,
            "release.yml publish-release must propagate is_prerelease to both draft staging and promotion steps (found $propagatedCount)",
        )
        assertFalse(
            publishJob.contains("INPUT_PRERELEASE:"),
            "release.yml publish-release must consume needs.verify-quick-and-version.outputs.is_prerelease instead of raw inputs.prerelease",
        )

        val prereleaseFlagsCount = Regex(Regex.escape("--prerelease --latest=false")).findAll(publishJob).count()
        assertTrue(
            prereleaseFlagsCount >= 3,
            "release.yml publish-release must pass --prerelease --latest=false in draft create, draft retry, and draft promotion",
        )
        val nonPrereleaseFlagsCount = Regex(Regex.escape("--prerelease=false")).findAll(publishJob).count()
        assertTrue(
            nonPrereleaseFlagsCount >= 2,
            "release.yml publish-release must pass --prerelease=false in draft retry and draft promotion when not pre-release",
        )

        val promoteStep = publishJob.substringAfter("- name: Promote draft GitHub Release to published")
        assertTrue(
            promoteStep.contains(propagatedEnv) &&
                promoteStep.contains("--draft=false") &&
                promoteStep.contains("--prerelease --latest=false") &&
                promoteStep.contains("--prerelease=false"),
            "release.yml draft promotion step must preserve pre-release and latest flags using is_prerelease",
        )
    }

    @Test
    fun `ci and release workflows publish JUnit step summaries and self-test summary script`() {
        val summaryScript = File(repoRoot, "scripts/ci/publish_junit_summary.sh")
        assertTrue(summaryScript.isFile, "Expected scripts/ci/publish_junit_summary.sh to exist")
        val summaryText = summaryScript.readText()
        assertTrue(
            summaryText.contains("xml.etree.ElementTree"),
            "publish_junit_summary.sh must parse JUnit XML via Python 3 stdlib xml.etree.ElementTree",
        )

        val ciWorkflow = File(repoRoot, ".github/workflows/ci.yml").readText()
        assertWorkflowTestSummaryGuards(
            workflowLabel = "ci.yml",
            workflowText = ciWorkflow,
            quickJobName = "quick-checks",
            unitTestsJobName = "unit-tests",
            roborazziJobName = "roborazzi-tests",
        )

        val releaseWorkflow = File(repoRoot, ".github/workflows/release.yml").readText()
        assertWorkflowTestSummaryGuards(
            workflowLabel = "release.yml",
            workflowText = releaseWorkflow,
            quickJobName = "verify-quick-and-version",
            unitTestsJobName = "verify-unit-tests",
            roborazziJobName = "verify-roborazzi-tests",
        )
    }

    private fun assertWorkflowTestSummaryGuards(
        workflowLabel: String,
        workflowText: String,
        quickJobName: String,
        unitTestsJobName: String,
        roborazziJobName: String,
    ) {
        val quickJob = extractWorkflowJobBlock(workflowText, quickJobName)
        assertTrue(
            quickJob.contains("./scripts/ci/publish_junit_summary.sh --self-test"),
            "$workflowLabel $quickJobName must run publish_junit_summary.sh --self-test",
        )
        val unitTestsJob = extractWorkflowJobBlock(workflowText, unitTestsJobName)
        assertTrue(
            unitTestsJob.contains("./scripts/ci/publish_junit_summary.sh"),
            "$workflowLabel job '$unitTestsJobName' must invoke ./scripts/ci/publish_junit_summary.sh",
        )
        assertTrue(
            Regex("""(?ms)if:\s*always\(\)\s*\n\s*run:\s*\./scripts/ci/publish_junit_summary\.sh""")
                .containsMatchIn(unitTestsJob),
            "$workflowLabel job '$unitTestsJobName' must guard publish_junit_summary.sh with if: always()",
        )
        assertTrue(
            Regex("""(?ms)name:\s*Upload unit test reports[^\n]*\n\s*if:\s*always\(\)""")
                .containsMatchIn(unitTestsJob),
            "$workflowLabel job '$unitTestsJobName' must guard Upload unit test reports with if: always()",
        )
        val roborazziJob = extractWorkflowJobBlock(workflowText, roborazziJobName)
        assertTrue(
            roborazziJob.contains("./scripts/ci/publish_junit_summary.sh"),
            "$workflowLabel job '$roborazziJobName' must invoke ./scripts/ci/publish_junit_summary.sh",
        )
        assertTrue(
            Regex("""(?ms)if:\s*\$\{\{\s*!cancelled\(\)\s*\}\}\s*\n\s*run:\s*\./scripts/ci/publish_junit_summary\.sh""")
                .containsMatchIn(roborazziJob),
            "$workflowLabel job '$roborazziJobName' must guard publish_junit_summary.sh with if: \${{ !cancelled() }}",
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
        assertTrue(
            buildStageBody.contains("run_build_track_stage"),
            "run_build_stage() must delegate to run_build_track_stage when BUILD_TRACK is set",
        )
        val releaseBuildBody = extractShellFunctionBody(script, "run_release_build_stage")
        assertTrue(
            releaseBuildBody.contains("run_isolation_checks") &&
                releaseBuildBody.contains("run_serialized_release_assembly"),
            "run_release_build_stage() must run both run_isolation_checks and run_serialized_release_assembly",
        )
        val releaseAssembleBody = extractShellFunctionBody(script, "run_release_assemble_stage")
        assertTrue(
            releaseAssembleBody.contains("run_serialized_release_assembly") &&
                !releaseAssembleBody.contains("run_isolation_checks"),
            "run_release_assemble_stage() must run run_serialized_release_assembly without repeating run_isolation_checks",
        )
        assertParallelCiApkTracks(script)
    }

    private fun assertParallelCiApkTracks(script: String) {
        val buildTrackBody = extractShellFunctionBody(script, "run_build_track_stage")
        val isolationBranch = buildTrackBody.substringAfter("isolation)").substringBefore(";;")
        val debugBranch = buildTrackBody.substringAfter("debug)").substringBefore(";;")
        assertTrue(
            buildTrackBody.contains("isolation)") &&
                isolationBranch.contains("run_isolation_checks") &&
                !isolationBranch.contains("assemble"),
            "run_build_track_stage() isolation track must run only run_isolation_checks without APK assembly",
        )
        assertTrue(
            buildTrackBody.contains("debug)") &&
                !debugBranch.contains("run_isolation_checks") &&
                debugBranch.contains(":app:assembleStandardDebug") &&
                debugBranch.contains(":app:assembleOfflineDebug") &&
                debugBranch.contains(":app:assembleOfflineDebugAndroidTest") &&
                debugBranch.contains(":app:assembleStandardDebugAndroidTest"),
            "run_build_track_stage() debug track must assemble debug and non-PR androidTest APKs without isolation checks",
        )
        assertTrue(
            buildTrackBody.contains("standard-release)") &&
                buildTrackBody.contains(":app:assembleStandardRelease") &&
                buildTrackBody.contains("verifyStandardNative16KbAlignment"),
            "run_build_track_stage() standard-release track must assemble standardRelease and verifyStandardNative16KbAlignment",
        )
        assertTrue(
            buildTrackBody.contains("offline-release)") &&
                buildTrackBody.contains(":app:assembleOfflineRelease") &&
                buildTrackBody.contains("verifyOfflineNative16KbAlignment"),
            "run_build_track_stage() offline-release track must assemble offlineRelease and verifyOfflineNative16KbAlignment",
        )

        assertOfflineNativeAlignmentTask()
        assertParallelCiApkWorkflowJobs()
    }

    private fun assertOfflineNativeAlignmentTask() {
        val rootGradle = File(repoRoot, "build.gradle.kts").readText()
        val offlineAlignBlock =
            rootGradle
                .substringAfter("tasks.register<VerifyNative16KbAlignmentTask>(\"verifyOfflineNative16KbAlignment\") {")
                .substringBefore("\n    }")
        assertTrue(
            rootGradle.contains("tasks.register<VerifyNative16KbAlignmentTask>(\"verifyOfflineNative16KbAlignment\")"),
            "root build.gradle.kts must register verifyOfflineNative16KbAlignment",
        )
        assertTrue(
            offlineAlignBlock.contains("dependsOn(\":app:assembleOfflineRelease\")") &&
                offlineAlignBlock.contains("aarFiles.from(nativeAlignmentAudit)") &&
                offlineAlignBlock.contains("file(\"app/build/outputs/apk/offline/release\")") &&
                offlineAlignBlock.contains("expectedApkCount.set(1)"),
            "verifyOfflineNative16KbAlignment must scope strictly to offlineRelease APK and nativeAlignmentAudit",
        )
    }

    private fun assertParallelCiApkWorkflowJobs() {
        val ciWorkflow = File(repoRoot, ".github/workflows/ci.yml").readText()
        assertFalse(
            ciWorkflow.contains("  build-and-sign-apks:"),
            "ci.yml must replace monolithic build-and-sign-apks with parallel APK build jobs",
        )
        val isolationJob = extractWorkflowJobBlock(ciWorkflow, "verify-isolation-gates")
        val debugJob = extractWorkflowJobBlock(ciWorkflow, "build-debug-apks")
        val standardReleaseJob = extractWorkflowJobBlock(ciWorkflow, "build-standard-release-apk")
        val offlineReleaseJob = extractWorkflowJobBlock(ciWorkflow, "build-offline-release-apk")
        assertTrue(
            isolationJob.contains("timeout-minutes: 35") &&
                isolationJob.contains("BUILD_TRACK: isolation") &&
                isolationJob.contains("./scripts/ci/verify_gradle_gates.sh --stage build --max-workers=2") &&
                !isolationJob.contains("cache-read-only:"),
            "verify-isolation-gates must use 35m timeout, read-only cache, and --stage build --max-workers=2 with BUILD_TRACK: isolation",
        )
        assertTrue(
            debugJob.contains("timeout-minutes: 35") &&
                debugJob.contains("BUILD_TRACK: debug") &&
                debugJob.contains("./scripts/ci/verify_gradle_gates.sh --stage build --max-workers=2"),
            "build-debug-apks must use 35m timeout and invoke verify_gradle_gates.sh --stage build --max-workers=2 with BUILD_TRACK: debug",
        )
        assertTrue(
            standardReleaseJob.contains("BUILD_TRACK: standard-release") &&
                standardReleaseJob.contains("./scripts/ci/verify_gradle_gates.sh --stage build --max-workers=2"),
            "build-standard-release-apk must invoke verify_gradle_gates.sh --stage build --max-workers=2 with BUILD_TRACK: standard-release",
        )
        assertTrue(
            offlineReleaseJob.contains("if: github.event_name != 'pull_request'") &&
                offlineReleaseJob.contains("BUILD_TRACK: offline-release") &&
                offlineReleaseJob.contains("./scripts/ci/verify_gradle_gates.sh --stage build --max-workers=2"),
            "build-offline-release-apk must gate on non-PR events and invoke --stage build --max-workers=2 with BUILD_TRACK: offline-release",
        )
    }

    @Test
    fun `gradle properties configures Kotlin daemon heap within 16 GB CI runner memory budget`() {
        val properties =
            Properties().apply {
                File(repoRoot, "gradle.properties").inputStream().use(::load)
            }
        val kotlinJvmArgs =
            properties.getProperty("kotlin.daemon.jvmargs")
                ?: error("gradle.properties must define kotlin.daemon.jvmargs")
        val gradleJvmArgs =
            properties.getProperty("org.gradle.jvmargs")
                ?: error("gradle.properties must define org.gradle.jvmargs")

        val kotlinXmxMb = parseJvmSizeFlagMiB(kotlinJvmArgs, "-Xmx", "kotlin.daemon.jvmargs")
        val kotlinMetaspaceMb =
            parseJvmSizeFlagMiB(kotlinJvmArgs, "-XX:MaxMetaspaceSize=", "kotlin.daemon.jvmargs")
        val gradleXmxMb = parseJvmSizeFlagMiB(gradleJvmArgs, "-Xmx", "org.gradle.jvmargs")
        val gradleMetaspaceMb =
            parseJvmSizeFlagMiB(gradleJvmArgs, "-XX:MaxMetaspaceSize=", "org.gradle.jvmargs")

        assertTrue(
            kotlinXmxMb in 3072..4096,
            "kotlin.daemon.jvmargs -Xmx must stay within 3072m..4096m for parallel --max-workers=2 compilation; got ${kotlinXmxMb}m",
        )
        assertTrue(
            kotlinMetaspaceMb in 256..1024,
            "kotlin.daemon.jvmargs -XX:MaxMetaspaceSize must be bounded within 256m..1024m; got ${kotlinMetaspaceMb}m",
        )
        val combinedDaemonCapMb = kotlinXmxMb + kotlinMetaspaceMb + gradleXmxMb + gradleMetaspaceMb
        assertTrue(
            combinedDaemonCapMb <= 8192,
            "Combined Gradle + Kotlin daemon heap/metaspace caps (${combinedDaemonCapMb}m) must leave headroom for test workers and OS within 16 GB CI runners",
        )
    }

    @Test
    fun `verify_gradle_gates test stage runs app standardRelease plus debug unit tests in PR mode`() {
        val script = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        val prUnitTestTasksBody = extractShellArrayBody(script, "PR_UNIT_TEST_TASKS")
        val testStageBody = extractShellFunctionBody(script, "run_test_stage")

        assertTrue(
            Regex("""(?m)^\s*testDebugUnitTest\s*$""").containsMatchIn(prUnitTestTasksBody),
            "PR_UNIT_TEST_TASKS must include testDebugUnitTest for unflavored Android library modules",
        )
        assertTrue(
            Regex("""(?m)^\s*testStandardDebugUnitTest\s*$""").containsMatchIn(prUnitTestTasksBody),
            "PR_UNIT_TEST_TASKS must include testStandardDebugUnitTest for standard-flavor modules",
        )
        assertTrue(
            Regex("""(?m)^\s*testOfflineDebugUnitTest\s*$""").containsMatchIn(prUnitTestTasksBody),
            "PR_UNIT_TEST_TASKS must include testOfflineDebugUnitTest for offline-flavor modules",
        )
        assertTrue(
            Regex("""(?m)^\s*:app:testStandardReleaseUnitTest\s*$""").containsMatchIn(prUnitTestTasksBody),
            "PR_UNIT_TEST_TASKS must include :app:testStandardReleaseUnitTest so PRs exercise app release unit tests",
        )
        assertFalse(
            Regex("""(?m)^\s*testStandardReleaseUnitTest\s*$""").containsMatchIn(prUnitTestTasksBody),
            "PR_UNIT_TEST_TASKS must keep unscoped library testStandardReleaseUnitTest tasks scoped to --full mode",
        )
        assertFalse(
            Regex("""\btestOfflineReleaseUnitTest\b""").containsMatchIn(prUnitTestTasksBody),
            "PR_UNIT_TEST_TASKS must keep offline release unit tests scoped to --full mode",
        )

        assertAppShardPrReleaseTestConfig(script)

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

    private fun assertAppShardPrReleaseTestConfig(script: String) {
        val resolveShardBody = extractShellFunctionBody(script, "resolve_shard_unit_test_tasks")
        val appBranch =
            Regex("""(?ms)if\s+\[\[\s+"\${'$'}module"\s*==\s*":app"\s*\]\];\s*then(.*?)\bcontinue\b""")
                .find(resolveShardBody)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate :app flavor split in resolve_shard_unit_test_tasks()")

        val standardBranch =
            Regex("""(?ms)^\s*app-standard\)(.*?);;""")
                .find(appBranch)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate app-standard case in :app flavor split")
        assertTrue(
            standardBranch.contains(":app:testStandardDebugUnitTest") &&
                standardBranch.contains(":app:testStandardReleaseUnitTest"),
            "resolve_shard_unit_test_tasks() app-standard branch must run standardDebug and standardRelease unit tests",
        )
        assertFalse(
            standardBranch.contains("testOfflineReleaseUnitTest"),
            "resolve_shard_unit_test_tasks() app-standard branch must not run offlineRelease unit tests",
        )

        val offlineBranch =
            Regex("""(?ms)^\s*app-offline-and-features\)(.*?);;""")
                .find(appBranch)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate app-offline-and-features case in :app flavor split")
        val offlinePrBranch = offlineBranch.substringAfter("if [[ \"\$PR_MODE\" == \"true\" ]]; then").substringBefore("else")
        val offlineFullBranch = offlineBranch.substringAfter("else")
        assertTrue(
            offlinePrBranch.contains(":app:testOfflineDebugUnitTest"),
            "resolve_shard_unit_test_tasks() app-offline-and-features PR branch must run :app:testOfflineDebugUnitTest",
        )
        assertFalse(
            offlinePrBranch.contains("testOfflineReleaseUnitTest"),
            "resolve_shard_unit_test_tasks() app-offline-and-features PR branch must keep :app:testOfflineReleaseUnitTest scoped to --full mode",
        )
        assertTrue(
            offlineFullBranch.contains(":app:testOfflineReleaseUnitTest"),
            "resolve_shard_unit_test_tasks() app-offline-and-features --full branch must run :app:testOfflineReleaseUnitTest",
        )
    }

    @Test
    fun `app Compose Robolectric tests using ComponentActivity register it for release unit tests`() {
        val appTestDir = File(repoRoot, "app/src/test/kotlin")
        assertTrue(appTestDir.isDirectory, "Expected app/src/test/kotlin directory to exist")

        val composeRulePattern = Regex("""createComposeRule\(|createAndroidComposeRule<ComponentActivity>""")
        val matchingFiles =
            appTestDir
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .filter { composeRulePattern.containsMatchIn(it.readText()) }
                .sortedBy { it.relativeTo(repoRoot).path }
                .toList()

        assertTrue(
            matchingFiles.isNotEmpty(),
            "Expected at least one Compose Robolectric test in app/src/test/kotlin",
        )

        val missingRegistration =
            matchingFiles
                .filterNot { file ->
                    val content = file.readText()
                    content.contains("ComponentActivity::class.java.name") &&
                        content.contains("addOrUpdateActivity")
                }.map { it.relativeTo(repoRoot).path }

        assertTrue(
            missingRegistration.isEmpty(),
            "Compose Robolectric tests in :app must register ComponentActivity via addOrUpdateActivity " +
                "for :app:testStandardReleaseUnitTest: $missingRegistration",
        )
    }

    @Test
    fun `verify_gradle_gates static stage runs app-scoped standardRelease lint in PR mode and both flavors in full mode`() {
        val script = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        val staticStageBody = extractShellFunctionBody(script, "run_static_stage")

        assertTrue(
            staticStageBody.contains("else"),
            "run_static_stage() must branch between PR mode and full mode",
        )

        val prBranch = staticStageBody.substringBefore("else")
        val fullBranch = staticStageBody.substringAfter("else")

        assertFalse(
            Regex("""\blintRelease\b""").containsMatchIn(staticStageBody),
            "verify_gradle_gates.sh static stage must not invoke standalone library lintRelease (:app has checkDependencies = true)",
        )
        assertTrue(
            prBranch.contains(":app:lintStandardRelease"),
            "verify_gradle_gates.sh static stage PR mode must invoke :app:lintStandardRelease",
        )
        assertFalse(
            prBranch.contains(":app:lintOfflineRelease"),
            "verify_gradle_gates.sh static stage PR mode should skip :app:lintOfflineRelease on pull requests",
        )

        assertTrue(
            fullBranch.contains(":app:lintStandardRelease"),
            "verify_gradle_gates.sh static stage full mode must invoke :app:lintStandardRelease",
        )
        assertTrue(
            fullBranch.contains(":app:lintOfflineRelease"),
            "verify_gradle_gates.sh static stage full mode must invoke :app:lintOfflineRelease",
        )
        assertTrue(
            staticStageBody.contains("run_static_track_stage"),
            "run_static_stage() must delegate to run_static_track_stage when STATIC_TRACK is set",
        )

        assertParallelStaticTracks(script)
        assertParallelStaticWorkflowJobs()
    }

    private fun assertParallelStaticTracks(script: String) {
        val lintTasksBody = extractShellFunctionBody(script, "run_static_lint_tasks")
        val lintPrBranch = lintTasksBody.substringBefore("else")
        val lintFullBranch = lintTasksBody.substringAfter("else")
        assertFalse(
            Regex("""\blintRelease\b""").containsMatchIn(lintTasksBody),
            "run_static_lint_tasks() must not invoke standalone library lintRelease",
        )
        assertTrue(
            lintPrBranch.contains(":app:lintStandardRelease") &&
                !lintPrBranch.contains(":app:lintOfflineRelease"),
            "run_static_lint_tasks() PR branch must run :app:lintStandardRelease without :app:lintOfflineRelease",
        )
        assertTrue(
            lintFullBranch.contains(":app:lintStandardRelease") &&
                lintFullBranch.contains(":app:lintOfflineRelease"),
            "run_static_lint_tasks() full branch must run :app:lintStandardRelease and :app:lintOfflineRelease",
        )

        val staticTrackBody = extractShellFunctionBody(script, "run_static_track_stage")
        val lintStandardBranch = staticTrackBody.substringAfter("lint-standard)").substringBefore(";;")
        val lintOfflineBranch = staticTrackBody.substringAfter("lint-offline)").substringBefore(";;")
        assertTrue(
            staticTrackBody.contains("lint)") && staticTrackBody.contains("run_static_lint_tasks"),
            "run_static_track_stage() lint track must invoke run_static_lint_tasks",
        )
        assertTrue(
            staticTrackBody.contains("lint-standard)") &&
                lintStandardBranch.contains(":app:lintStandardRelease") &&
                !lintStandardBranch.contains(":app:lintOfflineRelease"),
            "run_static_track_stage() lint-standard track must run only :app:lintStandardRelease",
        )
        assertTrue(
            staticTrackBody.contains("lint-offline)") &&
                lintOfflineBranch.contains(":app:lintOfflineRelease") &&
                !lintOfflineBranch.contains(":app:lintStandardRelease"),
            "run_static_track_stage() lint-offline track must run only :app:lintOfflineRelease",
        )
        assertTrue(
            staticTrackBody.contains("quality-and-sbom)") &&
                staticTrackBody.contains("run_static_quality_and_sbom_phases") &&
                staticTrackBody.contains("detekt") &&
                staticTrackBody.contains("verifyDetektBaseline") &&
                staticTrackBody.contains("spotlessCheck"),
            "run_static_track_stage() quality-and-sbom track must run Detekt, baseline, Spotless, and supply-chain phases",
        )
    }

    private fun assertParallelStaticWorkflowJobs() {
        val ciWorkflow = File(repoRoot, ".github/workflows/ci.yml").readText()
        val ciLintJob = extractWorkflowJobBlock(ciWorkflow, "android-lint")
        val ciLintOfflineJob = extractWorkflowJobBlock(ciWorkflow, "android-lint-offline")
        val ciStaticJob = extractWorkflowJobBlock(ciWorkflow, "static-analysis-and-sbom")
        assertTrue(
            ciLintJob.contains("timeout-minutes: 40") &&
                ciLintJob.contains("STATIC_TRACK: lint-standard") &&
                ciLintJob.contains("name: android-lint-standard-reports"),
            "ci.yml android-lint must run STATIC_TRACK: lint-standard with timeout-minutes: 40 and upload android-lint-standard-reports",
        )
        assertTrue(
            ciLintOfflineJob.contains("if: github.event_name != 'pull_request'") &&
                ciLintOfflineJob.contains("timeout-minutes: 40") &&
                ciLintOfflineJob.contains("STATIC_TRACK: lint-offline") &&
                ciLintOfflineJob.contains("name: android-lint-offline-reports") &&
                !ciLintOfflineJob.contains("cache-read-only:"),
            "ci.yml android-lint-offline must gate on non-PR events, keep read-only cache, run STATIC_TRACK: lint-offline, " +
                "and upload android-lint-offline-reports",
        )
        assertTrue(
            ciStaticJob.contains("STATIC_TRACK: quality-and-sbom") &&
                ciStaticJob.contains("name: static-analysis-reports"),
            "ci.yml static-analysis-and-sbom must run STATIC_TRACK: quality-and-sbom and upload static-analysis-reports",
        )

        val releaseWorkflow = File(repoRoot, ".github/workflows/release.yml").readText()
        val releaseLintJob = extractWorkflowJobBlock(releaseWorkflow, "verify-android-lint")
        val releaseLintOfflineJob = extractWorkflowJobBlock(releaseWorkflow, "verify-android-lint-offline")
        val releaseStaticJob = extractWorkflowJobBlock(releaseWorkflow, "verify-static-and-sbom")
        assertTrue(
            releaseLintJob.contains("timeout-minutes: 40") &&
                releaseLintJob.contains("STATIC_TRACK: lint-standard") &&
                releaseLintJob.contains("name: android-lint-standard-reports"),
            "release.yml verify-android-lint must run STATIC_TRACK: lint-standard with timeout-minutes: 40 " +
                "and upload android-lint-standard-reports",
        )
        assertTrue(
            releaseLintOfflineJob.contains("timeout-minutes: 40") &&
                releaseLintOfflineJob.contains("STATIC_TRACK: lint-offline") &&
                releaseLintOfflineJob.contains("name: android-lint-offline-reports"),
            "release.yml verify-android-lint-offline must run STATIC_TRACK: lint-offline with timeout-minutes: 40 " +
                "and upload android-lint-offline-reports",
        )
        assertTrue(
            releaseStaticJob.contains("STATIC_TRACK: quality-and-sbom") &&
                releaseStaticJob.contains("name: static-analysis-reports") &&
                releaseStaticJob.contains("name: release-sboms"),
            "release.yml verify-static-and-sbom must run STATIC_TRACK: quality-and-sbom and upload static-analysis-reports and release-sboms",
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
    fun `verify_gradle_gates unit-test shards partition all 25 active modules with split app, backup, and settings flavors`() {
        val activeModules = parseActiveModules()
        assertEquals(25, activeModules.size, "Expected 25 active modules in settings.gradle.kts")

        val script = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        val shardNames = parseShellArrayItems(script, "UNIT_TEST_SHARD_NAMES")
        assertEquals(
            listOf(
                "app-standard",
                "app-offline-and-features",
                "backup-standard-debug",
                "backup-standard-release",
                "backup-offline-debug",
                "backup-offline-release",
                "settings-standard",
                "settings-offline",
                "finance-and-design",
                "telephony",
                "inbox",
            ),
            shardNames,
            "UNIT_TEST_SHARD_NAMES must define the 11 balanced unit-test shards",
        )

        val modulesByShard =
            shardNames.associateWith { shardName ->
                val arrayName = "UNIT_TEST_SHARD_${shardName.uppercase().replace('-', '_')}_MODULES"
                val modules = parseShellArrayItems(script, arrayName)
                assertTrue(modules.isNotEmpty(), "Shard '$shardName' ($arrayName) must contain at least one module")
                modules
            }

        assertShardPartitionCoverage(activeModules, modulesByShard)
        assertAppFlavorShardSplit(script)
        assertBackupFlavorShardSplit(script)
        assertSettingsFlavorShardSplit(script)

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

    @Test
    fun `ci workflow cancels closed pull request runs natively without allocating runners`() {
        val ciWorkflow = File(repoRoot, ".github/workflows/ci.yml").readText()
        val pullRequestTriggerBlock = ciWorkflow.substringAfter("pull_request:").substringBefore("\n  push:")
        val typesMatch =
            Regex("""(?m)^\s*types:\s*\[([^\]]+)]\s*$""")
                .find(pullRequestTriggerBlock)
                ?: error("ci.yml on.pull_request must declare explicit types list")
        val declaredTypes =
            typesMatch.groupValues[1]
                .split(',')
                .map { it.trim().trim('\'', '"') }
                .filter { it.isNotEmpty() }
                .toSet()

        assertTrue(
            declaredTypes.containsAll(setOf("opened", "synchronize", "reopened", "closed")),
            "ci.yml on.pull_request.types must include opened, synchronize, reopened, and closed; got $declaredTypes",
        )

        val concurrencyBlock = ciWorkflow.substringAfter("concurrency:").substringBefore("permissions:")
        assertTrue(
            concurrencyBlock.contains("cancel-in-progress: \${{ github.event_name == 'pull_request' }}"),
            "ci.yml concurrency.cancel-in-progress must stay scoped to pull_request events",
        )

        val jobNames = extractWorkflowJobNames(ciWorkflow)
        assertTrue(jobNames.isNotEmpty(), "Expected at least one job in .github/workflows/ci.yml")
        jobNames.forEach { jobName ->
            val jobBlock = extractWorkflowJobBlock(ciWorkflow, jobName)
            val jobIfLine =
                extractTopLevelJobIfCondition(jobBlock)
                    ?: error("ci.yml job '$jobName' must declare a top-level if: guard to skip pull_request closed events")
            val skipsAllPullRequests =
                jobIfLine.contains("github.event_name != 'pull_request'") ||
                    (
                        !jobIfLine.contains("pull_request") &&
                            jobIfLine.contains("github.event_name == 'push'")
                    )
            val guardsClosedAction = jobIfLine.contains("github.event.action != 'closed'")
            assertTrue(
                skipsAllPullRequests || guardsClosedAction,
                "ci.yml job '$jobName' must either skip all pull_request events or guard on " +
                    "github.event.action != 'closed' (got: $jobIfLine)",
            )
        }

        val buildAndVerifyBlock = extractWorkflowJobBlock(ciWorkflow, "build-and-verify")
        assertTrue(
            buildAndVerifyBlock.contains("if: \${{ !cancelled() && github.event.action != 'closed' }}"),
            "ci.yml build-and-verify must guard with if: \${{ !cancelled() && github.event.action != 'closed' }}",
        )
    }

    @Test
    fun `ci prune-stale-caches runs after build-and-verify on failed default-branch runs unless cancelled`() {
        val ciWorkflow = File(repoRoot, ".github/workflows/ci.yml").readText()
        val pruneJobBlock = extractWorkflowJobBlock(ciWorkflow, "prune-stale-caches")

        assertTrue(
            pruneJobBlock.contains("    needs: [build-and-verify]"),
            "ci.yml prune-stale-caches must declare needs: [build-and-verify]",
        )

        val jobIfLine =
            extractTopLevelJobIfCondition(pruneJobBlock)
                ?: error("ci.yml prune-stale-caches must declare a single-line top-level if: guard")
        assertTrue(
            jobIfLine.startsWith("\${{") && jobIfLine.endsWith("}}"),
            "ci.yml prune-stale-caches if: must be wrapped in \${{ ... }} (got: $jobIfLine)",
        )
        assertTrue(
            jobIfLine.contains("!cancelled()"),
            "ci.yml prune-stale-caches if: must include !cancelled() so failed runs still prune caches (got: $jobIfLine)",
        )
        assertTrue(
            jobIfLine.contains("github.event_name == 'push'") &&
                jobIfLine.contains("github.event_name == 'schedule'") &&
                jobIfLine.contains("github.event_name == 'workflow_dispatch'"),
            "ci.yml prune-stale-caches if: must allow push, schedule, and workflow_dispatch events (got: $jobIfLine)",
        )
        assertTrue(
            jobIfLine.contains("github.event.repository != null") &&
                jobIfLine.contains("github.ref_name == github.event.repository.default_branch"),
            "ci.yml prune-stale-caches if: must restrict execution to the repository default branch (got: $jobIfLine)",
        )
        assertFalse(
            jobIfLine.contains("pull_request"),
            "ci.yml prune-stale-caches if: must never run on pull_request events (got: $jobIfLine)",
        )

        val permissionsBlock =
            pruneJobBlock
                .substringAfter("    permissions:\n", missingDelimiterValue = "")
                .substringBefore("    steps:")
        assertTrue(
            permissionsBlock.contains("      contents: read") &&
                permissionsBlock.contains("      actions: write"),
            "ci.yml prune-stale-caches must preserve minimal contents: read and actions: write permissions",
        )
    }

    @Test
    fun `pre-commit hook fails closed on unstaged Gradle guardrail edits and skips non-Gradle commits`(
        @TempDir tempDir: File,
    ) {
        val harness = createPreCommitTestHarness(tempDir)
        val sampleKt = File(harness.repoDir, "src/main/kotlin/Sample.kt")
        val readme = File(harness.repoDir, "README.md")

        // 1. Partially staged .kt file must exit 1 before ./gradlew runs
        sampleKt.writeText("package com.example\n\nfun sample(): Int = 1\n")
        runProcess(harness.repoDir, listOf("git", "add", "src/main/kotlin/Sample.kt"))
        sampleKt.writeText("package com.example\n\nfun sample(): Int = 2\n")

        val partialResult = harness.runPreCommit()
        assertEquals(1, partialResult.exitCode, "Partially staged .kt file must fail pre-commit: ${partialResult.output}")
        assertTrue(
            partialResult.output.contains("src/main/kotlin/Sample.kt"),
            "Failure output must list unstaged Gradle file path: ${partialResult.output}",
        )
        assertTrue(
            partialResult.output.contains("git add") && partialResult.output.contains("git stash"),
            "Failure output must advise git add or git stash: ${partialResult.output}",
        )
        assertFalse(harness.gradlewMarker.exists(), "./gradlew must not run when unstaged Gradle edits exist")

        // 2. Untracked .kt file during a Gradle commit must also exit 1 before ./gradlew runs
        runProcess(harness.repoDir, listOf("git", "add", "src/main/kotlin/Sample.kt"))
        val untrackedKt = File(harness.repoDir, "src/main/kotlin/Untracked.kt")
        untrackedKt.writeText("package com.example\n\nfun untracked(): Int = 0\n")

        val untrackedResult = harness.runPreCommit()
        assertEquals(1, untrackedResult.exitCode, "Untracked .kt file must fail Gradle pre-commit: ${untrackedResult.output}")
        assertTrue(
            untrackedResult.output.contains("src/main/kotlin/Untracked.kt"),
            "Failure output must list untracked Gradle file path: ${untrackedResult.output}",
        )
        assertFalse(harness.gradlewMarker.exists(), "./gradlew must not run when untracked Gradle files exist")
        assertTrue(untrackedKt.delete())

        // 3. Fully staged clean .kt file must pass and invoke ./gradlew
        val cleanResult = harness.runPreCommit()
        assertEquals(0, cleanResult.exitCode, "Fully staged clean .kt file must pass: ${cleanResult.output}")
        assertTrue(harness.gradlewMarker.exists(), "./gradlew must run for fully staged Gradle guardrail files")

        // 4. Non-Gradle commit must succeed and skip ./gradlew even when unstaged .kt edits exist
        runProcess(harness.repoDir, listOf("git", "commit", "-m", "Commit clean Sample.kt"))
        assertTrue(harness.gradlewMarker.delete())
        sampleKt.writeText("package com.example\n\nfun sample(): Int = 3\n")
        readme.writeText("# Sample updated\n")
        runProcess(harness.repoDir, listOf("git", "add", "README.md"))

        val nonGradleResult = harness.runPreCommit()
        assertEquals(0, nonGradleResult.exitCode, "Non-Gradle commit must succeed despite unstaged .kt edits: ${nonGradleResult.output}")
        assertFalse(harness.gradlewMarker.exists(), "./gradlew must not run for non-Gradle commits")
    }

    @Test
    fun `pre-commit hook enforces shellcheck and actionlint on staged shell and workflow files`(
        @TempDir tempDir: File,
    ) {
        val harness = createPreCommitTestHarness(tempDir)
        val shellcheckMarker = File(harness.repoDir, "shellcheck.marker")
        val actionlintMarker = File(harness.repoDir, "actionlint.marker")
        writeMockPreCommitLinter(harness.binDir, "shellcheck", shellcheckMarker, "MOCK_SHELLCHECK_FAIL", "SC2155 mocked failure")
        writeMockPreCommitLinter(harness.binDir, "actionlint", actionlintMarker, "MOCK_ACTIONLINT_FAIL", "mocked workflow error")

        // 1. Staged shell script fails when shellcheck reports an error
        File(harness.repoDir, "scripts/ci/sample.sh").apply {
            parentFile.mkdirs()
            writeText("#!/usr/bin/env bash\nset -euo pipefail\necho ok\n")
        }
        runProcess(harness.repoDir, listOf("git", "add", "scripts/ci/sample.sh"))
        val shellFail = harness.runPreCommit(mapOf("MOCK_SHELLCHECK_FAIL" to "1"))
        assertEquals(1, shellFail.exitCode, "Staged script with shellcheck failure must fail pre-commit: ${shellFail.output}")
        assertTrue(shellcheckMarker.exists(), "shellcheck must be invoked on staged scripts/*.sh")

        val shellPass = harness.runPreCommit()
        assertEquals(0, shellPass.exitCode, "Clean staged script must pass pre-commit: ${shellPass.output}")
        runProcess(harness.repoDir, listOf("git", "commit", "-m", "Add sample.sh"))

        // 2. Staged workflow fails when actionlint reports an error
        File(harness.repoDir, "scripts/ci/verify_action_pins.sh").apply {
            parentFile.mkdirs()
            writeText("#!/usr/bin/env bash\nexit 0\n")
            setExecutable(true)
        }
        File(harness.repoDir, ".github/workflows/sample.yml").apply {
            parentFile.mkdirs()
            writeText("name: Sample\non: [push]\njobs:\n  check:\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ok\n")
        }
        runProcess(harness.repoDir, listOf("git", "add", ".github/workflows/sample.yml"))
        val workflowFail = harness.runPreCommit(mapOf("MOCK_ACTIONLINT_FAIL" to "1"))
        assertEquals(1, workflowFail.exitCode, "Staged workflow with actionlint failure must fail pre-commit: ${workflowFail.output}")
        assertTrue(actionlintMarker.exists(), "actionlint must be invoked on staged .github/workflows/*.yml")

        val workflowPass = harness.runPreCommit()
        assertEquals(0, workflowPass.exitCode, "Clean staged workflow must pass pre-commit: ${workflowPass.output}")
    }

    private fun writeMockPreCommitLinter(
        binDir: File,
        toolName: String,
        markerFile: File,
        failEnvVar: String,
        errorMessage: String,
    ) {
        File(binDir, toolName).apply {
            writeText(
                """
                #!/usr/bin/env sh
                echo "$*" > "${markerFile.absolutePath}"
                if [ "${'$'}{$failEnvVar:-0}" = "1" ]; then
                  echo "$errorMessage" >&2
                  exit 1
                fi
                exit 0
                """.trimIndent() + "\n",
            )
            setExecutable(true)
        }
    }

    private data class ProcessResult(
        val exitCode: Int,
        val output: String,
    )

    private inner class PreCommitTestHarness(
        val repoDir: File,
        val binDir: File,
        val gradlewMarker: File,
    ) {
        fun runPreCommit(extraEnv: Map<String, String> = emptyMap()): ProcessResult {
            val basePath = System.getenv("PATH") ?: ""
            val env = mutableMapOf("PATH" to "${binDir.absolutePath}${File.pathSeparator}$basePath")
            env.putAll(extraEnv)
            return runProcess(repoDir, listOf("sh", ".githooks/pre-commit"), env)
        }
    }

    private fun createPreCommitTestHarness(tempDir: File): PreCommitTestHarness {
        val repoDir = File(tempDir, "repo").apply { mkdirs() }
        val binDir = File(tempDir, "bin").apply { mkdirs() }
        val gradlewMarker = File(repoDir, "gradlew-invoked.marker")

        File(binDir, "gitleaks").apply {
            writeText("#!/usr/bin/env sh\nexit 0\n")
            setExecutable(true)
        }

        File(repoDir, ".githooks/pre-commit").apply {
            parentFile.mkdirs()
            writeText(File(repoRoot, ".githooks/pre-commit").readText())
            setExecutable(true)
        }

        File(repoDir, "gradlew").apply {
            writeText(
                """
                #!/usr/bin/env sh
                echo "invoked" > "${gradlewMarker.absolutePath}"
                exit 0
                """.trimIndent() + "\n",
            )
            setExecutable(true)
        }

        File(repoDir, "src/main/kotlin/Sample.kt").apply {
            parentFile.mkdirs()
            writeText("package com.example\n\nfun sample(): Int = 0\n")
        }
        File(repoDir, "README.md").writeText("# Sample\n")

        runProcess(repoDir, listOf("git", "init"))
        runProcess(repoDir, listOf("git", "config", "user.name", "Test User"))
        runProcess(repoDir, listOf("git", "config", "user.email", "test@example.com"))
        runProcess(repoDir, listOf("git", "add", "."))
        runProcess(repoDir, listOf("git", "commit", "-m", "Initial commit"))

        return PreCommitTestHarness(repoDir, binDir, gradlewMarker)
    }

    private fun runProcess(
        workingDir: File,
        command: List<String>,
        extraEnv: Map<String, String> = emptyMap(),
    ): ProcessResult {
        val pb =
            ProcessBuilder(command)
                .directory(workingDir)
                .redirectErrorStream(true)
        pb.environment().putAll(extraEnv)
        val process = pb.start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        return ProcessResult(exitCode, output)
    }

    private fun extractWorkflowJobNames(workflowYaml: String): List<String> =
        workflowYaml
            .substringAfter("\njobs:\n")
            .lines()
            .mapNotNull { line ->
                Regex("""^  ([A-Za-z0-9_-]+):\s*$""").matchEntire(line)?.groupValues?.get(1)
            }

    private fun extractTopLevelJobIfCondition(jobBlock: String): String? =
        jobBlock
            .lines()
            .drop(1)
            .takeWhile { !it.startsWith("    steps:") }
            .firstOrNull { it.startsWith("    if:") }
            ?.removePrefix("    if:")
            ?.trim()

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
        val flavorSplitModules =
            mapOf(
                ":app" to setOf("app-standard", "app-offline-and-features"),
                ":feature:backup" to
                    setOf(
                        "backup-standard-debug",
                        "backup-standard-release",
                        "backup-offline-debug",
                        "backup-offline-release",
                    ),
                ":feature:settings" to setOf("settings-standard", "settings-offline"),
            )

        modulesByShard.forEach { (shard, modules) ->
            assertEquals(
                modules.size,
                modules.distinct().size,
                "Shard '$shard' must not list duplicate modules: $modules",
            )
        }

        val shardsByModule =
            modulesByShard.entries
                .flatMap { (shard, modules) -> modules.map { module -> module to shard } }
                .groupBy({ it.first }, { it.second })

        val unexpectedDuplicates =
            shardsByModule.filter { (module, shards) ->
                val allowedShards = flavorSplitModules[module]
                if (allowedShards != null) {
                    shards.toSet() != allowedShards
                } else {
                    shards.size > 1
                }
            }
        assertTrue(
            unexpectedDuplicates.isEmpty(),
            "Unexpected duplicate or misassigned module(s) across unit-test shards: $unexpectedDuplicates",
        )

        val coveredModules = shardsByModule.keys
        val missing = activeModules.toSet() - coveredModules
        val extra = coveredModules - activeModules.toSet()
        assertTrue(missing.isEmpty(), "Active module(s) missing from unit-test shards: $missing")
        assertTrue(extra.isEmpty(), "Unknown module(s) configured in unit-test shards: $extra")
        assertEquals(activeModules.size, coveredModules.size)

        assertHeavyModuleShardIsolation(shardsByModule)
        assertShardModuleConcentration(modulesByShard)
    }

    private fun assertHeavyModuleShardIsolation(shardsByModule: Map<String, List<String>>) {
        // Heavy modules must not stack on the same shard runner
        val heavyModules =
            listOf(
                ":app",
                ":feature:backup",
                ":feature:settings",
                ":feature:finance",
                ":core:telephony",
                ":feature:inbox",
            )
        val heavyModuleShardSets =
            heavyModules.associateWith { module ->
                shardsByModule.getValue(module).toSet()
            }
        val allHeavyShards = heavyModuleShardSets.values.flatten()
        assertEquals(
            allHeavyShards.size,
            allHeavyShards.toSet().size,
            "Heavy modules $heavyModules must be assigned to disjoint shards, got $heavyModuleShardSets",
        )

        val databaseShards = shardsByModule.getValue(":core:database").toSet()
        val prActiveBackupDebugShards = setOf("backup-standard-debug", "backup-offline-debug")
        val nonBackupHeavyShards =
            heavyModuleShardSets
                .filterKeys { it != ":feature:backup" }
                .values
                .flatten()
                .toSet()
        assertTrue(
            databaseShards.intersect(prActiveBackupDebugShards).isEmpty() &&
                databaseShards.intersect(nonBackupHeavyShards).isEmpty(),
            ":core:database must not be paired with PR-active :feature:backup debug shards or other heavy modules, got $databaseShards",
        )
    }

    private fun assertShardModuleConcentration(modulesByShard: Map<String, List<String>>) {
        val globalMaxModulesPerShard = 9
        val perShardMaxModules =
            mapOf(
                "app-standard" to 6,
                "app-offline-and-features" to 3,
                "backup-standard-debug" to 2,
                "backup-standard-release" to 5,
                "backup-offline-debug" to 2,
                "backup-offline-release" to 3,
                "settings-standard" to 2,
                "settings-offline" to 2,
                "finance-and-design" to 3,
                "telephony" to 1,
                "inbox" to 1,
            )

        modulesByShard.forEach { (shard, modules) ->
            assertTrue(
                modules.size <= globalMaxModulesPerShard,
                "Shard '$shard' exceeds global concentration cap of $globalMaxModulesPerShard modules " +
                    "(got ${modules.size}: $modules)",
            )
            val shardCap = perShardMaxModules.getValue(shard)
            assertTrue(
                modules.size <= shardCap,
                "Shard '$shard' exceeds its per-shard concentration cap of $shardCap modules " +
                    "(got ${modules.size}: $modules)",
            )
        }
    }

    private fun assertAppFlavorShardSplit(script: String) {
        val resolveShardBody = extractShellFunctionBody(script, "resolve_shard_unit_test_tasks")
        val appBranch =
            Regex("""(?ms)if\s+\[\[\s+"\${'$'}module"\s*==\s*":app"\s*\]\];\s*then(.*?)\bcontinue\b""")
                .find(resolveShardBody)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate :app flavor split in resolve_shard_unit_test_tasks()")

        val standardBranch =
            Regex("""(?ms)^\s*app-standard\)(.*?);;""")
                .find(appBranch)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate app-standard case in :app flavor split")
        val offlineBranch =
            Regex("""(?ms)^\s*app-offline-and-features\)(.*?);;""")
                .find(appBranch)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate app-offline-and-features case in :app flavor split")

        assertTrue(
            standardBranch.contains(":app:testStandardDebugUnitTest") &&
                standardBranch.contains(":app:testStandardReleaseUnitTest"),
            "app-standard must map :app to standardDebug + standardRelease",
        )
        assertFalse(
            standardBranch.contains("Offline"),
            "app-standard must not execute offline :app unit tests",
        )

        assertTrue(
            offlineBranch.contains(":app:testOfflineDebugUnitTest") &&
                offlineBranch.contains(":app:testOfflineReleaseUnitTest"),
            "app-offline-and-features must map :app to offlineDebug (PR) and offlineDebug + offlineRelease (full)",
        )
        assertFalse(
            offlineBranch.contains("Standard"),
            "app-offline-and-features must not execute standard :app unit tests",
        )
    }

    private fun assertBackupFlavorShardSplit(script: String) {
        val resolveShardBody = extractShellFunctionBody(script, "resolve_shard_unit_test_tasks")
        val backupBranch =
            Regex("""(?ms)if\s+\[\[\s+"\${'$'}module"\s*==\s*":feature:backup"\s*\]\];\s*then(.*?)\bcontinue\b""")
                .find(resolveShardBody)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate :feature:backup flavor split in resolve_shard_unit_test_tasks()")

        assertBackupShardCase(
            backupBranch = backupBranch,
            shardName = "backup-standard-debug",
            expectedTask = ":feature:backup:testStandardDebugUnitTest",
            forbiddenTokens = listOf("Offline", "Release"),
            fullRunOnly = false,
        )
        assertBackupShardCase(
            backupBranch = backupBranch,
            shardName = "backup-standard-release",
            expectedTask = ":feature:backup:testStandardReleaseUnitTest",
            forbiddenTokens = listOf("Offline", "Debug"),
            fullRunOnly = true,
        )
        assertBackupShardCase(
            backupBranch = backupBranch,
            shardName = "backup-offline-debug",
            expectedTask = ":feature:backup:testOfflineDebugUnitTest",
            forbiddenTokens = listOf("Standard", "Release"),
            fullRunOnly = false,
        )
        assertBackupShardCase(
            backupBranch = backupBranch,
            shardName = "backup-offline-release",
            expectedTask = ":feature:backup:testOfflineReleaseUnitTest",
            forbiddenTokens = listOf("Standard", "Debug"),
            fullRunOnly = true,
        )

        assertFalse(
            script.contains("SHARD_SERIALIZED_RELEASE_UNIT_TEST_TASKS"),
            "verify_gradle_gates.sh must not serialize backup release tests via SHARD_SERIALIZED_RELEASE_UNIT_TEST_TASKS",
        )
        val shardedStageBody = extractShellFunctionBody(script, "run_sharded_test_stage")
        val shardTaskInvocations =
            Regex("""run_gradle[\s\\]+"\${'$'}\{SHARD_UNIT_TEST_TASKS\[@\]\}"""")
                .findAll(shardedStageBody)
                .count()
        assertEquals(
            1,
            shardTaskInvocations,
            "run_sharded_test_stage() must execute SHARD_UNIT_TEST_TASKS in a single run_gradle invocation",
        )
    }

    private fun assertBackupShardCase(
        backupBranch: String,
        shardName: String,
        expectedTask: String,
        forbiddenTokens: List<String>,
        fullRunOnly: Boolean,
    ) {
        val caseBody =
            Regex("""(?ms)^\s*${Regex.escape(shardName)}\)(.*?);;""")
                .find(backupBranch)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate $shardName case in :feature:backup split")
        val taskAssignment = """SHARD_UNIT_TEST_TASKS+=("$expectedTask")"""
        if (fullRunOnly) {
            assertTrue(
                caseBody.contains("""PR_MODE" != "true"""") && caseBody.contains(taskAssignment),
                "$shardName must map :feature:backup to $expectedTask on full runs only",
            )
        } else {
            assertTrue(
                caseBody.contains(taskAssignment),
                "$shardName must map :feature:backup to $expectedTask",
            )
        }
        assertFalse(
            forbiddenTokens.any { caseBody.contains(it) },
            "$shardName must not execute forbidden :feature:backup unit tests ($forbiddenTokens)",
        )
    }

    private fun assertSettingsFlavorShardSplit(script: String) {
        val resolveShardBody = extractShellFunctionBody(script, "resolve_shard_unit_test_tasks")
        val settingsBranch =
            Regex("""(?ms)if\s+\[\[\s+"\${'$'}module"\s*==\s*":feature:settings"\s*\]\];\s*then(.*?)\bcontinue\b""")
                .find(resolveShardBody)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate :feature:settings flavor split in resolve_shard_unit_test_tasks()")

        val standardBranch =
            Regex("""(?ms)^\s*settings-standard\)(.*?);;""")
                .find(settingsBranch)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate settings-standard case in :feature:settings flavor split")
        val offlineBranch =
            Regex("""(?ms)^\s*settings-offline\)(.*?);;""")
                .find(settingsBranch)
                ?.groupValues
                ?.get(1)
                ?: error("Unable to locate settings-offline case in :feature:settings flavor split")

        assertTrue(
            standardBranch.contains(":feature:settings:testStandardDebugUnitTest") &&
                standardBranch.contains(":feature:settings:testStandardReleaseUnitTest"),
            "settings-standard must map :feature:settings to standardDebug (PR) and standardDebug + standardRelease (full)",
        )
        assertFalse(
            standardBranch.contains("Offline"),
            "settings-standard must not execute offline :feature:settings unit tests",
        )

        assertTrue(
            offlineBranch.contains(":feature:settings:testOfflineDebugUnitTest") &&
                offlineBranch.contains(":feature:settings:testOfflineReleaseUnitTest"),
            "settings-offline must map :feature:settings to offlineDebug (PR) and offlineDebug + offlineRelease (full)",
        )
        assertFalse(
            offlineBranch.contains("Standard"),
            "settings-offline must not execute standard :feature:settings unit tests",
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
        val matrixShardMatch =
            Regex("""(?ms)^\s*shard:\s*\n((?:\s*-\s*[a-z0-9-]+\s*\n)+)""")
                .find(jobBlock)
                ?: error("$workflowPath job '$jobName' must declare strategy.matrix.shard list")
        val actualShards =
            matrixShardMatch.groupValues[1]
                .lines()
                .map { it.trim().removePrefix("-").trim() }
                .filter { it.isNotEmpty() }
        assertEquals(
            expectedShards,
            actualShards,
            "$workflowPath job '$jobName' matrix.shard must match UNIT_TEST_SHARD_NAMES exactly",
        )
    }

    private fun assertSourceDateEpochBeforeStaticStage(
        workflowPath: String,
        jobName: String,
        jobBlock: String,
    ) {
        val assignStatement = """SOURCE_DATE_EPOCH="$(git log -1 --format=%ct)""""
        val exportStatement = "export SOURCE_DATE_EPOCH"
        val maskedExportStatement = """export SOURCE_DATE_EPOCH="$(git log -1 --format=%ct)""""
        val staticStageCommand = "./scripts/ci/verify_gradle_gates.sh --stage static"

        assertFalse(
            jobBlock.contains(maskedExportStatement),
            "$workflowPath job '$jobName' must assign SOURCE_DATE_EPOCH before exporting it (avoid SC2155 masked return code)",
        )
        val assignIndex = jobBlock.indexOf(assignStatement)
        val exportIndex = jobBlock.indexOf(exportStatement)
        val staticStageIndex = jobBlock.indexOf(staticStageCommand)

        assertTrue(
            assignIndex >= 0,
            "$workflowPath job '$jobName' must assign SOURCE_DATE_EPOCH from git commit timestamp",
        )
        assertTrue(
            exportIndex > assignIndex,
            "$workflowPath job '$jobName' must export SOURCE_DATE_EPOCH after assigning it",
        )
        assertTrue(
            staticStageIndex > exportIndex,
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

private fun assertVerificationDependenciesConventionPluginWiring(repoRoot: File) {
    val resolveTaskSource =
        File(
            repoRoot,
            "build-logic/convention/src/main/kotlin/com/mysmsapp/privatesms/convention/ResolveVerificationDependenciesTask.kt",
        ).readText()
    assertTrue(
        resolveTaskSource.contains("abstract class ResolveVerificationDependenciesTask : DefaultTask()") &&
            resolveTaskSource.contains("@get:InputFiles"),
        "ResolveVerificationDependenciesTask.kt must define a configuration-cache-safe DefaultTask with @get:InputFiles",
    )

    val verificationPluginSource =
        File(repoRoot, "build-logic/convention/src/main/kotlin/VerificationDependenciesConventionPlugin.kt").readText()
    assertTrue(
        verificationPluginSource.contains("tasks.register<ResolveVerificationDependenciesTask>(TASK_NAME)") &&
            verificationPluginSource.contains("const val TASK_NAME = \"resolveVerificationDependencies\"") &&
            verificationPluginSource.contains(
                "root.gradle.includedBuild(\"build-logic\").task(\":convention:resolveVerificationDependencies\")",
            ) &&
            verificationPluginSource.contains("rootResolveTask.configure"),
        "VerificationDependenciesConventionPlugin must register resolveVerificationDependencies and aggregate all subprojects and build-logic",
    )

    listOf(
        "build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt",
        "build-logic/convention/src/main/kotlin/AndroidLibraryConventionPlugin.kt",
        "build-logic/convention/src/main/kotlin/JvmLibraryConventionPlugin.kt",
    ).forEach { pluginPath ->
        val pluginText = File(repoRoot, pluginPath).readText()
        assertTrue(
            pluginText.contains("pluginManager.apply(\"privatesms.verification.dependencies\")"),
            "$pluginPath must apply privatesms.verification.dependencies so all 25 active modules are covered",
        )
    }

    val isolationPluginSource =
        File(repoRoot, "build-logic/convention/src/main/kotlin/IsolationVerificationConventionPlugin.kt").readText()
    assertFalse(
        isolationPluginSource.contains("afterEvaluate"),
        "IsolationVerificationConventionPlugin.kt must not use afterEvaluate",
    )
    assertTrue(
        isolationPluginSource.contains("AndroidComponentsExtension") && isolationPluginSource.contains(".onVariants"),
        "IsolationVerificationConventionPlugin.kt must register Android verification via AndroidComponentsExtension.onVariants",
    )
}

private fun parseJvmSizeFlagMiB(
    jvmArgs: String,
    flagPrefix: String,
    propertyName: String,
): Int {
    val match =
        Regex("""(?:^|\s)${Regex.escape(flagPrefix)}(\d+)([mMgG])(?:\s|$)""")
            .find(jvmArgs)
            ?: error("$propertyName must specify $flagPrefix<size>[m|g]; got '$jvmArgs'")
    val rawAmount = match.groupValues[1].toInt()
    return when (match.groupValues[2].lowercase()) {
        "g" -> rawAmount * 1024
        else -> rawAmount
    }
}
