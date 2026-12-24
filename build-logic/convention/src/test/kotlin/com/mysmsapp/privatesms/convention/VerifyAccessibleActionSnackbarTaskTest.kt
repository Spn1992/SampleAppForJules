package com.mysmsapp.privatesms.convention

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class VerifyAccessibleActionSnackbarTaskTest {
    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "SPEC.md").exists() }
            ?: error("Unable to locate repository root containing settings.gradle.kts and SPEC.md")
    }

    @Test
    fun `rejects direct showSnackbar with named actionLabel outside AccessibleSnackbar`() {
        val source =
            """
            package com.mysmsapp.privatesms.feature.sample

            import androidx.compose.material3.SnackbarDuration
            import androidx.compose.material3.SnackbarHostState

            suspend fun bad(host: SnackbarHostState) {
                host.showSnackbar(
                    message = "Deleted item",
                    actionLabel = "Undo",
                    duration = SnackbarDuration.Long,
                )
            }
            """.trimIndent()

        val violations =
            AccessibleActionSnackbarScanner.scanSource(
                relativePath = "feature/sample/src/main/kotlin/com/mysmsapp/privatesms/feature/sample/SampleScreen.kt",
                content = source,
            )

        assertEquals(1, violations.size, "Expected exactly 1 violation, got: $violations")
        assertTrue(violations.single().contains("SampleScreen.kt:7"))
        assertTrue(violations.single().contains("showAccessibleActionSnackbar"))
    }

    @Test
    fun `rejects direct showSnackbar with positional non-null actionLabel`() {
        val source =
            """
            suspend fun badPositional(host: SnackbarHostState) {
                host.showSnackbar("Failed to save", "Retry")
            }
            """.trimIndent()

        val violations =
            AccessibleActionSnackbarScanner.scanSource(
                relativePath = "feature/sample/src/main/kotlin/Sample.kt",
                content = source,
            )

        assertEquals(1, violations.size, "Expected positional actionLabel to be rejected: $violations")
    }

    @Test
    fun `allows non-actionable showSnackbar calls and explicit null actionLabel`() {
        val source =
            """
            suspend fun clean(host: SnackbarHostState) {
                host.showSnackbar("Copied code")
                host.showSnackbar(
                    message = "Saved changes",
                    duration = SnackbarDuration.Short,
                )
                host.showSnackbar(
                    message = "Could not connect",
                    actionLabel = null,
                    withDismissAction = true,
                    duration = SnackbarDuration.Short,
                )
                host.showSnackbar("Archived", null)
                // host.showSnackbar(message = "Commented", actionLabel = "Undo")
                /* host.showSnackbar(message = "Block commented", actionLabel = "Retry") */
            }
            """.trimIndent()

        val violations =
            AccessibleActionSnackbarScanner.scanSource(
                relativePath = "feature/sample/src/main/kotlin/CleanScreen.kt",
                content = source,
            )

        assertTrue(violations.isEmpty(), "Expected no violations for non-actionable calls, got: $violations")
    }

    @Test
    fun `allows AccessibleSnackbar helper implementation itself`() {
        val source =
            """
            suspend fun showAccessibleActionSnackbar(host: SnackbarHostState, actionLabel: String?) {
                host.showSnackbar(
                    message = "msg",
                    actionLabel = actionLabel,
                    withDismissAction = true,
                    duration = SnackbarDuration.Indefinite,
                )
            }
            """.trimIndent()

        val violations =
            AccessibleActionSnackbarScanner.scanSource(
                relativePath =
                    "core/designsystem/src/main/kotlin/com/mysmsapp/privatesms/core/designsystem/component/AccessibleSnackbar.kt",
                content = source,
            )

        assertTrue(violations.isEmpty(), "AccessibleSnackbar.kt must be allowlisted, got: $violations")
    }

    @Test
    fun `repository production src main sources have zero direct actionable showSnackbar violations`() {
        val mainKotlinFiles =
            repoRoot
                .walkTopDown()
                .filter { file ->
                    file.isFile &&
                        file.extension == "kt" &&
                        file.relativeTo(repoRoot).invariantSeparatorsPath.contains("/src/main/") &&
                        !file.relativeTo(repoRoot).invariantSeparatorsPath.startsWith("build-logic/")
                }.toList()

        assertTrue(mainKotlinFiles.isNotEmpty(), "Expected to find production src/main Kotlin files")
        val violations = AccessibleActionSnackbarScanner.scanFiles(mainKotlinFiles, repoRoot)
        assertTrue(
            violations.isEmpty(),
            "Expected zero direct actionable showSnackbar calls across repository src/main:\n" +
                violations.joinToString("\n"),
        )
    }

    @Test
    fun `handles single-quoted character literals without desynchronizing scanning and preserves line numbers`() {
        val source =
            """
            suspend fun tricky(host: SnackbarHostState) {
                val quote = '"'
                val comma = ','
                host.showSnackbar("Items" + ',' + '"', null)
                /*
                 * Multiline block comment
                 * with /* nested comment */ inside
                 */
                host.showSnackbar(
                    message = "Delim " + ',' + '"',
                    actionLabel = "Undo",
                )
            }
            """.trimIndent()

        val violations =
            AccessibleActionSnackbarScanner.scanSource(
                relativePath = "feature/sample/src/main/kotlin/TrickyScreen.kt",
                content = source,
            )

        assertEquals(1, violations.size, "Expected exactly 1 violation, got: $violations")
        assertTrue(
            violations.single().contains("TrickyScreen.kt:9"),
            "Expected line 9 in violation, got: ${violations.single()}",
        )
    }

    @Test
    fun `root build gradle wires verifyAccessibleActionSnackbars into check`() {
        val rootGradle = File(repoRoot, "build.gradle.kts").readText()
        assertTrue(
            rootGradle.contains("\"verifyAccessibleActionSnackbars\""),
            "build.gradle.kts must wire verifyAccessibleActionSnackbars into root check",
        )
    }
}
