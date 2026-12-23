package com.mysmsapp.privatesms.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Pure Kotlin source scanner enforcing WCAG 2.2 SC 2.2.1 (Timing Adjustable) across production
 * Kotlin sources: direct `showSnackbar(...)` calls with a non-null `actionLabel` are forbidden
 * outside `AccessibleSnackbar.kt` and must instead use `showAccessibleActionSnackbar`.
 */
object AccessibleActionSnackbarScanner {
    private const val ALLOWED_RELATIVE_SUFFIX =
        "core/designsystem/src/main/kotlin/com/mysmsapp/privatesms/core/designsystem/component/AccessibleSnackbar.kt"

    private val showSnackbarCallRegex = Regex("""\.\s*showSnackbar\s*\(""")
    private val namedActionLabelRegex = Regex("""^actionLabel\s*=\s*(.+)$""", RegexOption.DOT_MATCHES_ALL)
    private val namedArgumentPrefixRegex = Regex("""^[A-Za-z_][A-Za-z0-9_]*\s*=""")

    fun scanFiles(
        files: Iterable<File>,
        rootDir: File,
    ): List<String> =
        files
            .sortedBy { it.invariantSeparatorsPath }
            .flatMap { file ->
                val relativePath = file.relativeTo(rootDir).invariantSeparatorsPath
                scanSource(relativePath = relativePath, content = file.readText(StandardCharsets.UTF_8))
            }

    fun scanSource(
        relativePath: String,
        content: String,
    ): List<String> {
        val normalizedPath = relativePath.replace('\\', '/')
        if (normalizedPath == ALLOWED_RELATIVE_SUFFIX || normalizedPath.endsWith("/$ALLOWED_RELATIVE_SUFFIX")) {
            return emptyList()
        }

        val stripped = stripKotlinCommentsPreservingLines(content)
        val violations = mutableListOf<String>()

        showSnackbarCallRegex.findAll(stripped).forEach { match ->
            val openParenIndex = match.range.last
            val closeParenIndex = findMatchingCloseParen(stripped, openParenIndex)
            if (closeParenIndex > openParenIndex) {
                val argumentList = stripped.substring(openParenIndex + 1, closeParenIndex)
                if (hasNonNullActionLabel(argumentList)) {
                    val lineNumber = countLineNumber(stripped, match.range.first)
                    violations +=
                        "$normalizedPath:$lineNumber calls showSnackbar with a non-null actionLabel; " +
                        "use showAccessibleActionSnackbar from com.mysmsapp.privatesms.core.designsystem.component instead."
                }
            }
        }
        return violations
    }

    private fun hasNonNullActionLabel(argumentList: String): Boolean {
        val arguments = splitTopLevelArguments(argumentList)
        for ((index, rawArg) in arguments.withIndex()) {
            val trimmed = rawArg.trim()
            val namedMatch = namedActionLabelRegex.matchEntire(trimmed)
            if (namedMatch != null) {
                val value = namedMatch.groupValues[1].trim()
                return value != "null"
            }
            if (index == 1 && !namedArgumentPrefixRegex.containsMatchIn(trimmed) && trimmed.isNotEmpty()) {
                return trimmed != "null"
            }
        }
        return false
    }

    private class NestingDepth {
        var paren: Int = 0
        var brace: Int = 0
        var bracket: Int = 0

        val isTopLevel: Boolean
            get() = paren == 0 && brace == 0 && bracket == 0

        fun update(c: Char) {
            when (c) {
                '(' -> paren++
                ')' -> paren--
                '{' -> brace++
                '}' -> brace--
                '[' -> bracket++
                ']' -> bracket--
            }
        }
    }

    private fun splitTopLevelArguments(argumentList: String): List<String> {
        val result = mutableListOf<String>()
        val depth = NestingDepth()
        var start = 0
        var i = 0
        while (i < argumentList.length) {
            val stringEnd = skipStringLiteralIfAt(argumentList, i)
            if (stringEnd > i) {
                i = stringEnd
                continue
            }
            val c = argumentList[i]
            if (c == ',' && depth.isTopLevel) {
                result += argumentList.substring(start, i)
                start = i + 1
            } else {
                depth.update(c)
            }
            i++
        }
        val tail = argumentList.substring(start)
        if (tail.isNotBlank()) {
            result += tail
        }
        return result
    }

    private fun findMatchingCloseParen(
        source: String,
        openParenIndex: Int,
    ): Int {
        var depth = 0
        var i = openParenIndex
        while (i < source.length) {
            val stringEnd = skipStringLiteralIfAt(source, i)
            if (stringEnd > i) {
                i = stringEnd
                continue
            }
            val c = source[i]
            if (c == '(') {
                depth++
            } else if (c == ')') {
                depth--
                if (depth == 0) return i
            }
            i++
        }
        return -1
    }

    private fun stripKotlinCommentsPreservingLines(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        while (i < source.length) {
            val stringEnd = skipStringLiteralIfAt(source, i)
            if (stringEnd > i) {
                out.append(source, i, stringEnd)
                i = stringEnd
            } else if (source.startsWith("//", i)) {
                i = skipLineComment(source, i, out)
            } else if (source.startsWith("/*", i)) {
                i = skipBlockComment(source, i, out)
            } else {
                out.append(source[i])
                i++
            }
        }
        return out.toString()
    }

    private fun skipLineComment(
        source: String,
        start: Int,
        out: StringBuilder,
    ): Int {
        var i = start + 2
        while (i < source.length && source[i] != '\n') {
            i++
        }
        if (i < source.length) {
            out.append('\n')
            i++
        }
        return i
    }

    private fun skipBlockComment(
        source: String,
        start: Int,
        out: StringBuilder,
    ): Int {
        var depth = 1
        var i = start + 2
        while (i < source.length && depth > 0) {
            when {
                source.startsWith("/*", i) -> {
                    depth++
                    i += 2
                }
                source.startsWith("*/", i) -> {
                    depth--
                    i += 2
                }
                source[i] == '\n' -> {
                    out.append('\n')
                    i++
                }
                else -> i++
            }
        }
        return i
    }

    private fun skipStringLiteralIfAt(
        source: String,
        index: Int,
    ): Int {
        if (source.startsWith("\"\"\"", index)) {
            val end = source.indexOf("\"\"\"", index + 3)
            return if (end == -1) source.length else end + 3
        }
        if (source[index] == '"') {
            var i = index + 1
            while (i < source.length) {
                if (source[i] == '\\') {
                    i += 2
                } else if (source[i] == '"') {
                    return i + 1
                } else {
                    i++
                }
            }
            return source.length
        }
        return index
    }

    private fun countLineNumber(
        source: String,
        offset: Int,
    ): Int {
        var line = 1
        for (i in 0 until offset.coerceAtMost(source.length)) {
            if (source[i] == '\n') line++
        }
        return line
    }
}

@CacheableTask
abstract class VerifyAccessibleActionSnackbarTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceFiles: ConfigurableFileCollection

    @get:Internal
    abstract val rootDirectory: DirectoryProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val rootDir = rootDirectory.get().asFile
        val kotlinFiles = sourceFiles.files.filter { it.isFile && it.extension == "kt" }
        val violations = AccessibleActionSnackbarScanner.scanFiles(kotlinFiles, rootDir)

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Accessible action snackbar guardrail failed (WCAG 2.2 SC 2.2.1):\n" +
                    violations.joinToString(separator = "\n") { " - $it" },
            )
        }

        val outFile = reportFile.get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(
            "Verified ${kotlinFiles.size} main Kotlin source files with 0 direct actionable showSnackbar violations.\n",
            StandardCharsets.UTF_8,
        )
    }
}
