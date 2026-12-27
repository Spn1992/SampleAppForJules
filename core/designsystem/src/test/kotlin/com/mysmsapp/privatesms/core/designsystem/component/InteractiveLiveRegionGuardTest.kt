package com.mysmsapp.privatesms.core.designsystem.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Static regression guard ensuring `liveRegion` semantics are never attached to clickable
 * surfaces/controls or to containers wrapping interactive buttons/chips outside
 * [AccessibleStatusBanner] (WCAG 2.2 SC 4.1.3 / SC 4.1.2 / F103).
 */
class InteractiveLiveRegionGuardTest {
    @Test
    fun `liveRegion must not attach to clickable surfaces or containers wrapping interactive controls`() {
        val root = repoRoot()
        val violations =
            collectMainKotlinFiles(root)
                .flatMap { file -> collectViolationsForFile(root, file) }

        assertTrue(
            "Do not attach liveRegion to clickable surfaces or containers wrapping interactive " +
                "controls. Migrate to AccessibleStatusBanner or scope liveRegion to a non-interactive " +
                "status text node:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    private fun collectMainKotlinFiles(root: File): List<File> =
        listOf(File(root, "app/src/main"), File(root, "core"), File(root, "feature"))
            .filter(File::exists)
            .flatMap { baseDir ->
                baseDir
                    .walkTopDown()
                    .filter { file ->
                        file.isFile &&
                            file.extension == "kt" &&
                            file.path.contains("${File.separator}src${File.separator}main${File.separator}") &&
                            file.name != "AccessibleStatusBanner.kt"
                    }.toList()
            }

    private fun collectViolationsForFile(
        root: File,
        file: File,
    ): List<String> {
        val relativePath = file.relativeTo(root).path.replace(File.separatorChar, '/')
        val fileViolations = findInteractiveLiveRegionViolations(file.readText())
        val allowedCount = OUT_OF_SCOPE_LEGACY_BASELINE[relativePath] ?: 0
        return if (fileViolations.size > allowedCount) {
            fileViolations.map { lineNumber -> "$relativePath:$lineNumber" }
        } else {
            emptyList()
        }
    }

    @Test
    fun `detector flags container attaching liveRegion over interactive button`() {
        val sample =
            """
            @Composable
            fun BrokenBanner(onRetry: () -> Unit) {
                Surface(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Column {
                        Text("Download failed")
                        TextButton(onClick = onRetry) {
                            Text("Retry")
                        }
                    }
                }
            }
            """.trimIndent()

        assertEquals(listOf(3), findInteractiveLiveRegionViolations(sample))
    }

    @Test
    fun `detector flags clickable surface or chip combining liveRegion with clickability`() {
        val sample =
            """
            @Composable
            fun BrokenChip(onClick: () -> Unit) {
                PrivateSmsInteractiveTonalSurface(
                    modifier =
                        Modifier
                            .clickable(role = Role.Button, onClick = onClick)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Text("Copy OTP")
                }
                Surface(
                    onClick = onClick,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Text("Tap me")
                }
            }
            """.trimIndent()

        assertEquals(listOf(3, 11), findInteractiveLiveRegionViolations(sample))
    }

    @Test
    fun `detector flags AccessibleStatusBanner attaching liveRegion on outer modifier with actions`() {
        val sample =
            """
            @Composable
            fun BrokenCountdown(onCancel: () -> Unit) {
                AccessibleStatusBanner(
                    message = "Sending in 5s",
                    severity = AccessibleStatusBannerSeverity.Info,
                    liveRegionMode = null,
                    modifier =
                        Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    actionsContent = {
                        OutlinedButton(onClick = onCancel) { Text("Undo") }
                    },
                )
            }
            """.trimIndent()

        assertEquals(listOf(3), findInteractiveLiveRegionViolations(sample))
    }

    @Test
    fun `detector allows isolated liveRegion text nodes and compliant AccessibleStatusBanner usage`() {
        val sample =
            """
            @Composable
            fun CompliantBanners(onRetry: () -> Unit) {
                AccessibleStatusBanner(
                    message = "Sending in 5s",
                    severity = AccessibleStatusBannerSeverity.Info,
                    liveRegionMode = LiveRegionMode.Polite,
                    statusTextModifier = Modifier.semantics { contentDescription = "Sending in 5 seconds" },
                    modifier = Modifier.testTag("countdown"),
                    actionsContent = {
                        OutlinedButton(onClick = onRetry) { Text("Undo") }
                    },
                )
                Surface(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        Column(
                            modifier = Modifier.semantics(mergeDescendants = true) {
                                liveRegion = LiveRegionMode.Polite
                            },
                        ) {
                            Text("Status updated")
                        }
                        TextButton(onClick = onRetry) { Text("Retry") }
                    }
                }
                Surface(
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Text("Non-interactive notice")
                }
            }
            """.trimIndent()

        assertTrue(findInteractiveLiveRegionViolations(sample).isEmpty())
    }

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return requireNotNull(dir) { "Could not locate repository root" }
    }

    internal fun findInteractiveLiveRegionViolations(source: String): List<Int> =
        CONTAINER_CALL_REGEX
            .findAll(source)
            .mapNotNull { match -> checkContainerMatchViolationLine(source, match) }
            .toList()

    private fun checkContainerMatchViolationLine(
        source: String,
        match: MatchResult,
    ): Int? {
        val containerName = match.groupValues[1]
        val openParenIndex = source.indexOf('(', startIndex = match.range.first)
        if (openParenIndex < 0) return null
        val closeParenIndex = findMatchingDelimiter(source, openParenIndex, '(', ')')
        if (closeParenIndex < 0) return null

        val callArgs = source.substring(openParenIndex + 1, closeParenIndex)
        val modifierArg = extractTopLevelNamedArg(callArgs, "modifier") ?: return null
        if (!hasOuterLiveRegion(source, match.range.first, modifierArg)) return null

        val isViolating =
            isDirectlyInteractiveContainer(containerName, callArgs, modifierArg) ||
                hasInteractiveBannerSlots(containerName, callArgs) ||
                wrapsInteractiveDescendant(source, closeParenIndex + 1)
        return if (isViolating) {
            source.substring(0, match.range.first).count { it == '\n' } + 1
        } else {
            null
        }
    }

    private fun hasOuterLiveRegion(
        source: String,
        callStart: Int,
        modifierArg: String,
    ): Boolean =
        LIVE_REGION_ASSIGN_REGEX.containsMatchIn(modifierArg) ||
            hasModifierVariableLiveRegion(source, callStart, modifierArg)

    private fun isDirectlyInteractiveContainer(
        containerName: String,
        callArgs: String,
        modifierArg: String,
    ): Boolean =
        containerName in INTERACTIVE_SURFACE_NAMES ||
            hasTopLevelNamedArg(callArgs, "onClick") ||
            INTERACTIVE_MODIFIER_REGEX.containsMatchIn(modifierArg)

    private fun hasInteractiveBannerSlots(
        containerName: String,
        callArgs: String,
    ): Boolean =
        containerName == "AccessibleStatusBanner" &&
            (hasTopLevelNamedArg(callArgs, "actionsContent") || hasTopLevelNamedArg(callArgs, "trailingContent"))

    private fun wrapsInteractiveDescendant(
        source: String,
        afterCloseParen: Int,
    ): Boolean {
        val trailingLambdaBody = extractTrailingLambdaBody(source, afterCloseParen) ?: return false
        return containsInteractiveControl(trailingLambdaBody)
    }

    private fun hasModifierVariableLiveRegion(
        source: String,
        callStart: Int,
        modifierArg: String,
    ): Boolean {
        val varName = IDENTIFIER_ONLY_REGEX.matchEntire(modifierArg.trim())?.value ?: return false
        val prefix = source.substring(0, callStart)
        val declStart = prefix.lastIndexOf("val $varName")
        if (declStart < 0) return false
        val declSnippet = prefix.substring(declStart)
        if (CONDITIONAL_MODIFIER_BRANCH_REGEX.containsMatchIn(declSnippet)) return false
        return LIVE_REGION_ASSIGN_REGEX.containsMatchIn(declSnippet)
    }

    private fun containsInteractiveControl(body: String): Boolean {
        val stripped = stripCommentsAndStrings(body)
        if (INTERACTIVE_CONTROL_REGEX.containsMatchIn(stripped)) return true
        if (INTERACTIVE_MODIFIER_REGEX.containsMatchIn(stripped)) return true
        return CLICKABLE_SURFACE_IN_BODY_REGEX.containsMatchIn(stripped)
    }

    private fun extractTrailingLambdaBody(
        source: String,
        startIndex: Int,
    ): String? {
        var i = startIndex
        while (i < source.length) {
            val skipped = skipIgnoredToken(source, i)
            if (skipped != null) {
                if (skipped < 0) return null
                i = skipped
                continue
            }
            if (!source[i].isWhitespace()) break
            i += 1
        }
        if (i >= source.length || source[i] != '{') return null
        val closeBrace = findMatchingDelimiter(source, i, '{', '}')
        if (closeBrace < 0) return null
        return source.substring(i + 1, closeBrace)
    }

    private fun hasTopLevelNamedArg(
        callArgs: String,
        argName: String,
    ): Boolean = extractTopLevelNamedArg(callArgs, argName) != null

    private fun extractTopLevelNamedArg(
        callArgs: String,
        argName: String,
    ): String? {
        var depth = 0
        var i = 0
        while (i < callArgs.length) {
            val skipped = skipIgnoredToken(callArgs, i)
            if (skipped != null) {
                if (skipped < 0) return null
                i = skipped
                continue
            }
            if (depth == 0 && isNamedArgAt(callArgs, i, argName)) {
                return readNamedArgValue(callArgs, i + argName.length)
            }
            depth += liveRegionNestingDelta(callArgs[i])
            i += 1
        }
        return null
    }

    private fun readNamedArgValue(
        callArgs: String,
        afterArgNameIndex: Int,
    ): String? {
        val equalsIndex = callArgs.indexOf('=', startIndex = afterArgNameIndex)
        if (equalsIndex < 0) return null
        val valueStart = equalsIndex + 1
        var j = valueStart
        var valueDepth = 0
        while (j < callArgs.length) {
            val skipped = skipIgnoredToken(callArgs, j)
            if (skipped != null) {
                if (skipped < 0) break
                j = skipped
                continue
            }
            if (valueDepth == 0 && callArgs[j] == ',') break
            valueDepth += liveRegionNestingDelta(callArgs[j])
            j += 1
        }
        return callArgs.substring(valueStart, j)
    }

    private fun isNamedArgAt(
        text: String,
        index: Int,
        argName: String,
    ): Boolean {
        if (!text.startsWith(argName, startIndex = index)) return false
        val prev = text.getOrNull(index - 1)
        if (prev != null && (prev.isLetterOrDigit() || prev == '_')) return false
        var after = index + argName.length
        while (after < text.length && text[after].isWhitespace()) {
            after += 1
        }
        return text.getOrNull(after) == '=' && text.getOrNull(after + 1) != '='
    }

    private fun findMatchingDelimiter(
        source: String,
        openIndex: Int,
        openChar: Char,
        closeChar: Char,
    ): Int {
        var depth = 0
        var i = openIndex
        while (i < source.length) {
            val skipped = skipIgnoredToken(source, i)
            if (skipped != null) {
                if (skipped < 0) return -1
                i = skipped
                continue
            }
            when (source[i]) {
                openChar -> depth += 1
                closeChar -> {
                    depth -= 1
                    if (depth == 0) return i
                }
            }
            i += 1
        }
        return -1
    }

    private fun stripCommentsAndStrings(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val skipped = skipIgnoredToken(text, i)
            if (skipped != null) {
                if (skipped < 0) break
                sb.append(' ')
                i = skipped
                continue
            }
            sb.append(text[i])
            i += 1
        }
        return sb.toString()
    }

    private companion object {
        val CONTAINER_CALL_REGEX =
            Regex(
                """(?<![A-Za-z0-9_])(Surface|Column|Row|Box|FlowRow|Card|ElevatedCard|OutlinedCard|""" +
                    """PrivateSmsInteractiveTonalSurface|PrivateSmsInteractiveRowSurface|AccessibleStatusBanner)\s*\(""",
            )
        val LIVE_REGION_ASSIGN_REGEX = Regex("""\bliveRegion\s*=""")
        val CONDITIONAL_MODIFIER_BRANCH_REGEX = Regex("""=\s*if\s*\(""")
        val IDENTIFIER_ONLY_REGEX = Regex("""[A-Za-z_][A-Za-z0-9_]*""")

        // Pre-existing out-of-scope occurrences outside Wave N758 (or isolated to parallel waves).
        // Any additional occurrence in these files or anywhere else fails the guard.
        val OUT_OF_SCOPE_LEGACY_BASELINE =
            mapOf(
                "app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt" to 1,
                "core/designsystem/src/main/kotlin/com/mysmsapp/privatesms/core/designsystem/component/AccessibleStatePlaceholder.kt" to 1,
                "feature/finance/src/main/kotlin/com/mysmsapp/privatesms/feature/finance/PassbookCsvImportSheet.kt" to 1,
            )
        val INTERACTIVE_SURFACE_NAMES =
            setOf(
                "PrivateSmsInteractiveTonalSurface",
                "PrivateSmsInteractiveRowSurface",
            )
        val INTERACTIVE_MODIFIER_REGEX =
            Regex("""\.(clickable|combinedClickable|toggleable|selectable)\s*\(""")
        val INTERACTIVE_CONTROL_REGEX =
            Regex(
                """(?<![A-Za-z0-9_])(Button|OutlinedButton|TextButton|FilledTonalButton|ElevatedButton|""" +
                    """IconButton|FilledIconButton|OutlinedIconButton|FilledTonalIconButton|""" +
                    """FloatingActionButton|ExtendedFloatingActionButton|""" +
                    """PrivateSmsPrimaryButton|PrivateSmsOutlinedButton|PrivateSmsDestructiveButton|""" +
                    """PrivateSmsSecondaryButton|PrivateSmsTonalButton|""" +
                    """PrivateSmsInteractiveTonalSurface|PrivateSmsInteractiveRowSurface|""" +
                    """Switch|Checkbox|RadioButton|FilterChip|AssistChip|SuggestionChip|InputChip)\s*\(""",
            )
        val CLICKABLE_SURFACE_IN_BODY_REGEX =
            Regex("""(?<![A-Za-z0-9_])Surface\s*\([^)]*\bonClick\s*=""", RegexOption.DOT_MATCHES_ALL)
    }
}

private fun liveRegionNestingDelta(ch: Char): Int =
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
