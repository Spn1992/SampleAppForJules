package com.mysmsapp.privatesms.core.designsystem.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Static regression guard ensuring raw [androidx.compose.material3.OutlinedTextField] invocations
 * outside `:core:designsystem` never pass `isError` without attaching `Modifier.semantics { error(...) }`
 * (WCAG 2.2 SC 3.3.1 / SC 4.1.2). New fields with validation should use [PrivateSmsLabeledTextField].
 */
class OutlinedTextFieldErrorSemanticsGuardTest {
    @Test
    fun `raw OutlinedTextField calls outside core designsystem setting isError must attach error semantics`() {
        val root = repoRoot()
        val scanRoots =
            listOf(
                File(root, "app/src/main"),
                File(root, "core"),
                File(root, "feature"),
            )
        val designSystemMainPath =
            listOf("core", "designsystem", "src", "main").joinToString(File.separator)
        val violations = mutableListOf<String>()

        scanRoots
            .filter(File::exists)
            .forEach { baseDir ->
                baseDir
                    .walkTopDown()
                    .filter { file ->
                        file.isFile &&
                            file.extension == "kt" &&
                            file.path.contains("${File.separator}src${File.separator}main${File.separator}") &&
                            !file.path.contains(designSystemMainPath)
                    }.forEach { file ->
                        val source = file.readText()
                        findRawOutlinedTextFieldsMissingErrorSemantics(source).forEach { lineNumber ->
                            val relativePath = file.relativeTo(root).path
                            violations += "$relativePath:$lineNumber"
                        }
                    }
            }

        assertTrue(
            "Raw OutlinedTextField calls setting isError outside core/designsystem must attach " +
                "Modifier.semantics { error(...) } or migrate to PrivateSmsLabeledTextField:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `detector flags raw OutlinedTextField with isError and no error semantics`() {
        val sample =
            """
            @Composable
            fun BrokenField(errorText: String?) {
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    isError = errorText != null,
                    modifier = Modifier.fillMaxWidth().testTag("broken_input"),
                )
            }
            """.trimIndent()

        assertEquals(listOf(3), findRawOutlinedTextFieldsMissingErrorSemantics(sample))
    }

    @Test
    fun `detector allows raw OutlinedTextField without isError or with error semantics`() {
        val sample =
            """
            @Composable
            fun CompliantFields(errorText: String?) {
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    isError = errorText != null,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { if (errorText != null) error(errorText) },
                )
                val fieldModifier =
                    Modifier
                        .fillMaxWidth()
                        .let { base ->
                            if (errorText != null) base.semantics { error(errorText) } else base
                        }
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    isError = errorText != null,
                    modifier = fieldModifier,
                )
            }
            """.trimIndent()

        assertTrue(findRawOutlinedTextFieldsMissingErrorSemantics(sample).isEmpty())
    }

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return requireNotNull(dir) { "Could not locate repository root" }
    }

    internal fun findRawOutlinedTextFieldsMissingErrorSemantics(source: String): List<Int> {
        val violations = mutableListOf<Int>()
        val callRegex = Regex("""(?<![A-Za-z0-9_])OutlinedTextField\s*\(""")
        val isErrorRegex = Regex("""\bisError\s*=""")
        val errorSemanticsRegex = Regex("""\bsemantics\s*\{[^}]*\berror\s*\(""", RegexOption.DOT_MATCHES_ALL)
        val modifierVarRegex = Regex("""\bmodifier\s*=\s*([A-Za-z_][A-Za-z0-9_]*)\b""")

        callRegex.findAll(source).forEach { match ->
            val openParenIndex = source.indexOf('(', startIndex = match.range.first)
            if (openParenIndex < 0) return@forEach
            val closeParenIndex = findMatchingCloseParen(source, openParenIndex)
            if (closeParenIndex < 0) return@forEach

            val callArgs = source.substring(openParenIndex + 1, closeParenIndex)
            if (!isErrorRegex.containsMatchIn(callArgs)) return@forEach

            val hasInlineErrorSemantics = errorSemanticsRegex.containsMatchIn(callArgs)
            val hasModifierVarErrorSemantics =
                modifierVarRegex.find(callArgs)?.groupValues?.getOrNull(1)?.let { varName ->
                    val prefix = source.substring(0, match.range.first)
                    val declStart = prefix.lastIndexOf("val $varName")
                    if (declStart >= 0) {
                        val declSlice = prefix.substring(declStart)
                        errorSemanticsRegex.containsMatchIn(declSlice)
                    } else {
                        false
                    }
                } ?: false

            if (!hasInlineErrorSemantics && !hasModifierVarErrorSemantics) {
                val lineNumber = source.substring(0, match.range.first).count { it == '\n' } + 1
                violations += lineNumber
            }
        }
        return violations
    }

    private fun findMatchingCloseParen(
        source: String,
        openParenIndex: Int,
    ): Int {
        var depth = 0
        var i = openParenIndex
        while (i < source.length) {
            val skipped = skipIgnoredToken(source, i)
            if (skipped != null) {
                if (skipped < 0) return -1
                i = skipped
                continue
            }
            when (source[i]) {
                '(' -> depth += 1
                ')' -> {
                    depth -= 1
                    if (depth == 0) return i
                }
            }
            i += 1
        }
        return -1
    }

    private fun skipIgnoredToken(
        source: String,
        index: Int,
    ): Int? {
        val ch = source[index]
        val next = source.getOrNull(index + 1)
        return when {
            ch == '/' && next == '/' -> skipLineComment(source, index)
            ch == '/' && next == '*' -> skipBlockComment(source, index)
            ch == '"' -> skipStringLiteral(source, index)
            else -> null
        }
    }

    private fun skipLineComment(
        source: String,
        startIndex: Int,
    ): Int {
        val nextNewline = source.indexOf('\n', startIndex = startIndex + 2)
        return if (nextNewline < 0) -1 else nextNewline + 1
    }

    private fun skipBlockComment(
        source: String,
        startIndex: Int,
    ): Int {
        val endComment = source.indexOf("*/", startIndex = startIndex + 2)
        return if (endComment < 0) -1 else endComment + 2
    }

    private fun skipStringLiteral(
        source: String,
        startIndex: Int,
    ): Int {
        var i = startIndex + 1
        while (i < source.length) {
            if (source[i] == '\\') {
                i += 2
            } else if (source[i] == '"') {
                return i + 1
            } else {
                i += 1
            }
        }
        return -1
    }
}
