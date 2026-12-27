package com.mysmsapp.privatesms.core.designsystem.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Static regression guard preventing new nested horizontal-scroll chip strips (WCAG 2.2 SC 1.4.10
 * Reflow):
 * 1. Disallows any `SingleSelectChipLayout.HorizontalScroll` usages across main sources.
 * 2. Disallows `.horizontalScroll(` inside audited modules (`core/designsystem`, `feature/blocking`,
 *    `feature/finance`, `feature/settings`, `feature/reminders`, `feature/compose`,
 *    `feature/offers`, `feature/scheduler`) outside explicitly allowlisted legacy files.
 */
class NestedHorizontalChipScrollGuardTest {
    @Test
    fun `no SingleSelectChipLayout HorizontalScroll usages exist in main sources`() {
        val root = repoRoot()
        val scanRoots = listOf(File(root, "app/src/main"), File(root, "core"), File(root, "feature"))
        val violations = mutableListOf<String>()

        scanMainKotlinFiles(scanRoots).forEach { file ->
            val relativePath = file.relativeTo(root).path.replace(File.separatorChar, '/')
            findDeprecatedHorizontalChipLayoutUsages(file.readText()).forEach { line ->
                violations += "$relativePath:$line"
            }
        }

        assertTrue(
            "Use SingleSelectChipLayout.FlowWrap instead of removed SingleSelectChipLayout.HorizontalScroll:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `audited modules must not introduce horizontalScroll chip rows`() {
        val root = repoRoot()
        val auditedRoots =
            listOf(
                File(root, "core/designsystem/src/main"),
                File(root, "feature/blocking/src/main"),
                File(root, "feature/finance/src/main"),
                File(root, "feature/settings/src/main"),
                File(root, "feature/reminders/src/main"),
                File(root, "feature/compose/src/main"),
                File(root, "feature/offers/src/main"),
                File(root, "feature/scheduler/src/main"),
            )
        val allowlist =
            setOf(
                "feature/finance/src/main/kotlin/com/mysmsapp/privatesms/feature/finance/PassbookCsvImportSheet.kt",
            )
        val violations = mutableListOf<String>()

        scanMainKotlinFiles(auditedRoots).forEach { file ->
            val relativePath = file.relativeTo(root).path.replace(File.separatorChar, '/')
            if (relativePath in allowlist) return@forEach
            findHorizontalScrollUsages(file.readText()).forEach { line ->
                violations += "$relativePath:$line"
            }
        }

        assertTrue(
            "Audited modules must use PrivateSmsChipFlowRow or SingleSelectChipLayout.FlowWrap " +
                "instead of Modifier.horizontalScroll:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `detectors flag deprecated HorizontalScroll and horizontalScroll usages`() {
        val sample =
            """
            @Composable
            fun BrokenChips() {
                PrivateSmsSingleSelectChipGroup(layout = SingleSelectChipLayout.HorizontalScroll) {}
                Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {}
            }
            """.trimIndent()

        assertEquals(listOf(3), findDeprecatedHorizontalChipLayoutUsages(sample))
        assertEquals(listOf(4), findHorizontalScrollUsages(sample))
    }

    private fun scanMainKotlinFiles(roots: List<File>): Sequence<File> =
        roots
            .asSequence()
            .filter(File::exists)
            .flatMap { baseDir ->
                baseDir
                    .walkTopDown()
                    .filter { file ->
                        file.isFile &&
                            file.extension == "kt" &&
                            file.path.contains("${File.separator}src${File.separator}main${File.separator}")
                    }
            }

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return requireNotNull(dir) { "Could not locate repository root" }
    }

    internal fun findDeprecatedHorizontalChipLayoutUsages(source: String): List<Int> =
        Regex("""SingleSelectChipLayout\s*\.\s*HorizontalScroll""")
            .findAll(source)
            .map { match -> source.substring(0, match.range.first).count { it == '\n' } + 1 }
            .toList()

    internal fun findHorizontalScrollUsages(source: String): List<Int> =
        Regex("""\.horizontalScroll\s*\(""")
            .findAll(source)
            .map { match -> source.substring(0, match.range.first).count { it == '\n' } + 1 }
            .toList()
}
