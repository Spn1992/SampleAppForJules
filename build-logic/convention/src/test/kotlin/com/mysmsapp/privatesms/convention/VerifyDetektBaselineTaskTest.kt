package com.mysmsapp.privatesms.convention

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class VerifyDetektBaselineTaskTest {
    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "SPEC.md").exists() }
            ?: error("Unable to locate repository root containing settings.gradle.kts and SPEC.md")
    }

    @Test
    fun `valid baseline passes for top-level functions, class methods, companion, anonymous objects, and dollar signatures`(
        @TempDir tempDir: File,
    ) {
        val sampleFile =
            writeKotlinFile(
                tempDir,
                "SampleFeature.kt",
                """
                package com.example.feature

                @Composable
                fun TopLevelScreen(title: String) {
                    val x = title
                }

                class SampleController : BaseController {
                    fun handleEvent(
                        name: String,
                        tag: String = "${'$'}name:default",
                    ): Boolean {
                        return try {
                            name.isNotEmpty() && tag.isNotEmpty()
                        } catch (e: Exception) {
                            false
                        }
                    }

                    companion object {
                        fun createDefault(): SampleController = SampleController()
                    }

                    val anonymousHelper =
                        object : Runnable {
                            override fun run() {
                                val formatted = String.format("%05d", 1)
                            }
                        }
                }
                """.trimIndent(),
            )

        val baseline =
            writeBaseline(
                tempDir,
                listOf(
                    "CyclomaticComplexMethod:SampleFeature.kt\$@Composable fun TopLevelScreen(title: String)",
                    "LongMethod:SampleFeature.kt\$SampleController\$fun handleEvent( name: String, tag: String = \"${'$'}name:default\", ): Boolean",
                    "LongMethod:SampleFeature.kt\$SampleController.Companion\$fun createDefault(): SampleController",
                    "LongMethod:SampleFeature.kt\$SampleController.<no name provided>\$override fun run()",
                    "LargeClass:SampleFeature.kt\$SampleController : BaseController",
                    "TooManyFunctions:SampleFeature.kt\$com.example.feature.SampleFeature.kt",
                    "TooGenericExceptionCaught:SampleFeature.kt\$SampleController\$e: Exception",
                    "ImplicitDefaultLocale:SampleFeature.kt\$SampleController.<no name provided>\$String.format(\"%05d\", 1)",
                ),
            )

        val result = DetektBaselineVerifier.verify(baseline, listOf(sampleFile))
        assertEquals(8, result.entryCount)
        assertEquals(1, result.checkedFileCount)
        assertTrue(result.violations.isEmpty(), "Expected 0 violations, got: ${result.violations}")
    }

    @Test
    fun `detects deleted Kotlin files, deleted symbols, drifted signatures, and commented-out symbols`(
        @TempDir tempDir: File,
    ) {
        val sampleFile =
            writeKotlinFile(
                tempDir,
                "ActiveFile.kt",
                """
                package com.example.feature

                class ActiveService {
                    fun activeMethod(count: Int, force: Boolean): String = "${'$'}count:${'$'}force"
                    // fun commentedOutMethod(x: Int): Int = x
                    /* fun blockCommentedMethod(): Unit {} */
                }
                """.trimIndent(),
            )

        val baseline =
            writeBaseline(
                tempDir,
                listOf(
                    "LongMethod:DeletedFile.kt\$DeletedClass\$fun gone()",
                    "LongMethod:ActiveFile.kt\$ActiveService\$fun deletedMethod()",
                    "LongMethod:ActiveFile.kt\$DeletedContainer\$fun activeMethod(count: Int, force: Boolean): String",
                    "LongMethod:ActiveFile.kt\$ActiveService\$fun activeMethod(count: Int): String",
                    "LongMethod:ActiveFile.kt\$ActiveService\$fun commentedOutMethod(x: Int): Int",
                    "LongMethod:ActiveFile.kt\$ActiveService\$fun blockCommentedMethod(): Unit",
                    "LongMethod:ActiveFile.kt\$fun deletedTopLevel()",
                ),
            )

        val result = DetektBaselineVerifier.verify(baseline, listOf(sampleFile))
        assertEquals(7, result.violations.size, "Expected 7 violations, got: ${result.violations}")
        assertTrue(result.violations.any { it.contains("missing Kotlin file 'DeletedFile.kt'") })
        assertTrue(result.violations.any { it.contains("deletedMethod") })
        assertTrue(result.violations.any { it.contains("DeletedContainer") })
        assertTrue(result.violations.any { it.contains("fun activeMethod(count: Int): String") })
        assertTrue(result.violations.any { it.contains("commentedOutMethod") })
        assertTrue(result.violations.any { it.contains("blockCommentedMethod") })
        assertTrue(result.violations.any { it.contains("deletedTopLevel") })
    }

    @Test
    fun `rejects duplicate and malformed baseline entries`(
        @TempDir tempDir: File,
    ) {
        val sampleFile =
            writeKotlinFile(
                tempDir,
                "DupFile.kt",
                """
                package com.example.feature

                class DupClass {
                    fun compute(): Int = 42
                }
                """.trimIndent(),
            )

        val validId = "LongMethod:DupFile.kt\$DupClass\$fun compute(): Int"
        val baseline =
            writeBaseline(
                tempDir,
                listOf(
                    validId,
                    validId,
                    "MissingColonEntry",
                    "LongMethod:NoDollarEntry.kt",
                    "LongMethod:NotKotlin.java\$Foo\$bar()",
                    "LongMethod:DupFile.kt\$   ",
                ),
            )

        val result = DetektBaselineVerifier.verify(baseline, listOf(sampleFile))
        assertEquals(5, result.violations.size, "Expected 5 violations, got: ${result.violations}")
        assertTrue(result.violations.any { it.contains("Duplicate baseline entry") && it.contains(validId) })
        assertEquals(4, result.violations.count { it.contains("Malformed baseline entry") })
        assertNull(DetektBaselineVerifier.parseEntry("MissingColonEntry"))
        assertNull(DetektBaselineVerifier.parseEntry("LongMethod:NotKotlin.java\$Foo\$bar()"))
    }

    @Test
    fun `VerifyDetektBaselineTask writes report on valid baseline and fails with GradleException on stale entry`(
        @TempDir tempDir: File,
    ) {
        val sourceFile =
            writeKotlinFile(
                tempDir,
                "TaskSample.kt",
                """
                package com.example.task

                fun helperAction(input: String): String = input
                """.trimIndent(),
            )
        val validBaseline =
            writeBaseline(
                tempDir,
                listOf("LongMethod:TaskSample.kt\$fun helperAction(input: String): String"),
                fileName = "valid-baseline.xml",
            )
        val reportFile = File(tempDir, "reports/detekt-baseline-report.txt")

        val project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        val passingTask =
            project.tasks
                .register("verifyDetektBaselinePass", VerifyDetektBaselineTask::class.java)
                .get()
        passingTask.baselineFile.set(validBaseline)
        passingTask.kotlinSources.from(sourceFile)
        passingTask.reportFile.set(reportFile)
        passingTask.verify()

        assertTrue(reportFile.isFile, "Expected report file to be created")
        assertTrue(reportFile.readText().contains("Verified 1 Detekt baseline entries across 1 Kotlin source files"))

        val staleBaseline =
            writeBaseline(
                tempDir,
                listOf("LongMethod:TaskSample.kt\$fun removedHelper(input: String): String"),
                fileName = "stale-baseline.xml",
            )
        val failingTask =
            project.tasks
                .register("verifyDetektBaselineFail", VerifyDetektBaselineTask::class.java)
                .get()
        failingTask.baselineFile.set(staleBaseline)
        failingTask.kotlinSources.from(sourceFile)
        failingTask.reportFile.set(File(tempDir, "reports/detekt-baseline-fail.txt"))

        val failure = assertThrows(GradleException::class.java) { failingTask.verify() }
        assertTrue(failure.message!!.contains("TaskSample.kt"))
        assertTrue(failure.message!!.contains("removedHelper"))
    }

    @Test
    fun `repository baseline passes verification and build scripts wire verifyDetektBaseline into check and static gate`(
        @TempDir tempDir: File,
    ) {
        val repoBaseline = File(repoRoot, "config/detekt/baseline.xml")
        val repoKotlinFiles =
            repoRoot
                .walkTopDown()
                .onEnter { dir -> dir.name !in setOf("build", ".gradle", ".kotlin", ".git") }
                .filter { file ->
                    file.isFile &&
                        file.extension == "kt" &&
                        file.invariantSeparatorsPath.contains("/src/") &&
                        file.invariantSeparatorsPath.contains("/kotlin/")
                }.toList()

        val result = DetektBaselineVerifier.verify(repoBaseline, repoKotlinFiles)
        assertTrue(
            result.violations.isEmpty(),
            "Repository config/detekt/baseline.xml has stale entries:\n${result.violations.joinToString("\n")}",
        )

        // Synthetic stale entry appended to a copy of the real baseline must fail
        val syntheticBaseline =
            File(tempDir, "synthetic-baseline.xml").apply {
                val original = repoBaseline.readText()
                val injected =
                    "    <ID>LongMethod:RemindersViewModel.kt\$RemindersViewModel\$private fun syntheticDeletedSymbol()</ID>\n  </CurrentIssues>"
                writeText(original.replace("  </CurrentIssues>", injected))
            }
        val syntheticResult = DetektBaselineVerifier.verify(syntheticBaseline, repoKotlinFiles)
        assertEquals(1, syntheticResult.violations.size)
        assertTrue(syntheticResult.violations.single().contains("RemindersViewModel.kt"))
        assertTrue(syntheticResult.violations.single().contains("syntheticDeletedSymbol"))

        val conventionPlugin =
            File(
                repoRoot,
                "build-logic/convention/src/main/kotlin/IsolationVerificationConventionPlugin.kt",
            ).readText()
        assertTrue(
            conventionPlugin.contains("root.tasks.register<VerifyDetektBaselineTask>(\"verifyDetektBaseline\")"),
            "IsolationVerificationConventionPlugin.kt must register root verifyDetektBaseline task",
        )

        val rootBuildGradle = File(repoRoot, "build.gradle.kts").readText()
        assertTrue(
            rootBuildGradle.substringAfter("tasks.named(\"check\")").contains("\"verifyDetektBaseline\""),
            "build.gradle.kts must wire verifyDetektBaseline into check",
        )

        val verifyGatesScript = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        val staticStageBody =
            verifyGatesScript.substringAfter("run_static_stage() {").substringBefore("\ncase \"\$STAGE\"")
        assertEquals(
            2,
            Regex("""\bverifyDetektBaseline\b""").findAll(staticStageBody).count(),
            "scripts/ci/verify_gradle_gates.sh run_static_stage must invoke verifyDetektBaseline in both PR and full modes",
        )
    }

    @Test
    fun `pre-commit hook and AGENTS doc wire and document verifyDetektBaseline parity`() {
        val preCommitHook = File(repoRoot, ".githooks/pre-commit").readText()
        val preCommitGradleBlock =
            preCommitHook
                .substringAfter("running fast Gradle static guardrails...")
                .substringBefore("\nfi")
        assertTrue(
            Regex("""\bverifyDetektBaseline\b""").containsMatchIn(preCommitGradleBlock),
            ".githooks/pre-commit Gradle static guardrails block must invoke verifyDetektBaseline",
        )
        assertTrue(
            preCommitGradleBlock.contains("--no-daemon") &&
                preCommitGradleBlock.contains("--dependency-verification=strict"),
            ".githooks/pre-commit Gradle static guardrails block must preserve --no-daemon and --dependency-verification=strict",
        )

        val agentsDoc = File(repoRoot, "AGENTS.md").readText()
        assertTrue(
            Regex("""\bverifyDetektBaseline\b""").containsMatchIn(agentsDoc),
            "AGENTS.md must document verifyDetektBaseline",
        )
    }

    private fun writeKotlinFile(
        dir: File,
        fileName: String,
        content: String,
    ): File =
        File(dir, "src/main/kotlin/$fileName").apply {
            parentFile.mkdirs()
            writeText(content)
        }

    private fun writeBaseline(
        dir: File,
        ids: List<String>,
        fileName: String = "baseline.xml",
    ): File {
        val escapedIds =
            ids.joinToString("\n") { id ->
                val escaped =
                    id
                        .replace("&", "&amp;")
                        .replace("<", "&lt;")
                        .replace(">", "&gt;")
                "    <ID>$escaped</ID>"
            }
        val xml =
            buildString {
                appendLine("<?xml version=\"1.0\" ?>")
                appendLine("<SmellBaseline>")
                appendLine("  <ManuallySuppressedIssues/>")
                appendLine("  <CurrentIssues>")
                appendLine(escapedIds)
                appendLine("  </CurrentIssues>")
                appendLine("</SmellBaseline>")
            }
        return File(dir, fileName).apply { writeText(xml) }
    }
}
