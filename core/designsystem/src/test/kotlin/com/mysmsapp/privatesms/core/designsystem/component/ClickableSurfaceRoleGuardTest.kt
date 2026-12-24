package com.mysmsapp.privatesms.core.designsystem.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Static regression guard ensuring raw clickable [androidx.compose.material3.Surface] invocations
 * (`Surface(onClick = ...)`) outside `:core:designsystem` attach explicit `role` semantics
 * (WCAG 2.2 SC 4.1.2 / F15 / F59). Prefer [PrivateSmsInteractiveRowSurface] or
 * [PrivateSmsInteractiveTonalSurface], which apply `Role.Button` by default.
 */
class ClickableSurfaceRoleGuardTest {
    @Test
    fun `raw clickable Surface calls outside core designsystem must attach explicit role semantics`() {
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
                        findRawClickableSurfacesMissingRole(source).forEach { lineNumber ->
                            val relativePath = file.relativeTo(root).path
                            violations += "$relativePath:$lineNumber"
                        }
                    }
            }

        assertTrue(
            "Raw clickable Surface(onClick = ...) calls outside core/designsystem must attach " +
                "explicit Modifier.semantics { role = ... } or migrate to " +
                "PrivateSmsInteractiveRowSurface / PrivateSmsInteractiveTonalSurface:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `detector flags raw clickable Surface without role semantics`() {
        val sample =
            """
            @Composable
            fun BrokenSurface(onClick: () -> Unit) {
                Surface(
                    onClick = onClick,
                    modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                        contentDescription = "Open settings"
                    },
                ) {
                    Text("Settings")
                }
            }
            """.trimIndent()

        assertEquals(listOf(3), findRawClickableSurfacesMissingRole(sample))
    }

    @Test
    fun `detector allows non-clickable Surface and clickable Surface with explicit role semantics`() {
        val sample =
            """
            @Composable
            fun CompliantSurfaces(onClick: () -> Unit) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Static container")
                }
                Surface(
                    modifier = Modifier.selectableRadioOption(selected = true, onClick = onClick),
                ) {
                    Text("Modifier-driven radio")
                }
                Surface(
                    onClick = onClick,
                    modifier = Modifier.semantics { role = Role.Button },
                ) {
                    Text("Inline role")
                }
                Surface(
                    onClick = onClick,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "Merged button"
                    },
                ) {
                    Text("Merged inline role")
                }
                val surfaceModifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { role = Role.Tab }
                Surface(
                    onClick = onClick,
                    modifier = surfaceModifier,
                ) {
                    Text("Variable role")
                }
            }
            """.trimIndent()

        assertTrue(findRawClickableSurfacesMissingRole(sample).isEmpty())
    }

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return requireNotNull(dir) { "Could not locate repository root" }
    }

    internal fun findRawClickableSurfacesMissingRole(source: String): List<Int> {
        val violations = mutableListOf<Int>()
        val callRegex = Regex("""(?<![A-Za-z0-9_])Surface\s*\(""")
        val roleSemanticsRegex =
            Regex("""\bsemantics(?:\s*\([^)]*\))?\s*\{[^}]*\brole\s*=""", RegexOption.DOT_MATCHES_ALL)
        val modifierVarRegex = Regex("""\bmodifier\s*=\s*([A-Za-z_][A-Za-z0-9_]*)\b""")

        callRegex.findAll(source).forEach { match ->
            val openParenIndex = source.indexOf('(', startIndex = match.range.first)
            if (openParenIndex < 0) return@forEach
            val closeParenIndex = findMatchingCloseParen(source, openParenIndex)
            if (closeParenIndex < 0) return@forEach

            val callArgs = source.substring(openParenIndex + 1, closeParenIndex)
            if (!hasTopLevelOnClickArg(callArgs)) return@forEach

            val hasInlineRoleSemantics = roleSemanticsRegex.containsMatchIn(callArgs)
            val hasModifierVarRoleSemantics =
                hasModifierVariableRole(source, match.range.first, callArgs, modifierVarRegex, roleSemanticsRegex)

            if (!hasInlineRoleSemantics && !hasModifierVarRoleSemantics) {
                val lineNumber = source.substring(0, match.range.first).count { it == '\n' } + 1
                violations += lineNumber
            }
        }
        return violations
    }

    private fun hasModifierVariableRole(
        source: String,
        callStart: Int,
        callArgs: String,
        modifierVarRegex: Regex,
        roleSemanticsRegex: Regex,
    ): Boolean {
        val varName = modifierVarRegex.find(callArgs)?.groupValues?.getOrNull(1) ?: return false
        val prefix = source.substring(0, callStart)
        val declStart = prefix.lastIndexOf("val $varName")
        if (declStart < 0) return false
        return roleSemanticsRegex.containsMatchIn(prefix.substring(declStart))
    }

    private fun hasTopLevelOnClickArg(callArgs: String): Boolean {
        var depth = 0
        var i = 0
        while (i < callArgs.length) {
            val skipped = skipIgnoredToken(callArgs, i)
            if (skipped != null) {
                if (skipped < 0) return false
                i = skipped
                continue
            }
            if (depth == 0 && isOnClickNamedArgAt(callArgs, i)) {
                return true
            }
            depth += nestingDelta(callArgs[i])
            i += 1
        }
        return false
    }

    private fun isOnClickNamedArgAt(
        text: String,
        index: Int,
    ): Boolean {
        val token = "onClick"
        if (!text.startsWith(token, startIndex = index)) return false
        val prev = text.getOrNull(index - 1)
        if (prev != null && (prev.isLetterOrDigit() || prev == '_')) return false
        var after = index + token.length
        while (after < text.length && text[after].isWhitespace()) {
            after += 1
        }
        return text.getOrNull(after) == '=' && text.getOrNull(after + 1) != '='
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
}

private fun nestingDelta(ch: Char): Int =
    when (ch) {
        '(', '{', '[' -> 1
        ')', '}', ']' -> -1
        else -> 0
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
