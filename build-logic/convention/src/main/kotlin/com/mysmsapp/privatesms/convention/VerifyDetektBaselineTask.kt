package com.mysmsapp.privatesms.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element
import java.io.File
import java.nio.charset.StandardCharsets
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

data class DetektBaselineEntry(
    val rawId: String,
    val ruleId: String,
    val fileName: String,
    val container: String?,
    val symbolOrSignature: String,
)

data class DetektBaselineVerificationResult(
    val entryCount: Int,
    val checkedFileCount: Int,
    val violations: List<String>,
)

object DetektBaselineVerifier {
    private val ruleIdRegex = Regex("^[A-Za-z][A-Za-z0-9_]*$")
    private val fileNameRegex = Regex("^[A-Za-z0-9_.-]+\\.kt$")
    private val containerRegex =
        Regex("^[A-Za-z_][A-Za-z0-9_]*(\\.([A-Za-z_][A-Za-z0-9_]*|<no name provided>))*$")
    private val simpleIdentifierRegex = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
    private val whitespaceRegex = Regex("\\s+")

    fun parseBaselineIds(baselineFile: File): List<String> {
        if (!baselineFile.isFile) {
            throw GradleException("Missing Detekt baseline file: $baselineFile")
        }
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                isXIncludeAware = false
                isExpandEntityReferences = false
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            }
        val document = factory.newDocumentBuilder().parse(baselineFile)
        val idNodes = document.getElementsByTagName("ID")
        val ids = ArrayList<String>(idNodes.length)
        for (i in 0 until idNodes.length) {
            val element = idNodes.item(i) as? Element ?: continue
            ids += element.textContent
        }
        return ids
    }

    fun parseEntry(rawId: String): DetektBaselineEntry? {
        val trimmed = rawId.trim()
        val colonIdx = trimmed.indexOf(':')
        if (colonIdx <= 0 || colonIdx == trimmed.lastIndex) return null
        val ruleId = trimmed.substring(0, colonIdx)
        if (!ruleIdRegex.matches(ruleId)) return null

        val afterRule = trimmed.substring(colonIdx + 1)
        val firstDollarIdx = afterRule.indexOf('$')
        if (firstDollarIdx <= 0 || firstDollarIdx == afterRule.lastIndex) return null

        val fileName = afterRule.substring(0, firstDollarIdx)
        if (!fileNameRegex.matches(fileName)) return null

        val afterFile = afterRule.substring(firstDollarIdx + 1)
        val secondDollarIdx = afterFile.indexOf('$')
        val candidateContainer = if (secondDollarIdx > 0) afterFile.substring(0, secondDollarIdx) else null
        val isContainer = candidateContainer != null && containerRegex.matches(candidateContainer)

        val container = if (isContainer) candidateContainer else null
        val symbolOrSignature =
            normalizeWhitespace(
                if (isContainer) afterFile.substring(secondDollarIdx + 1) else afterFile,
            )
        if (symbolOrSignature.isEmpty()) return null

        return DetektBaselineEntry(
            rawId = trimmed,
            ruleId = ruleId,
            fileName = fileName,
            container = container,
            symbolOrSignature = symbolOrSignature,
        )
    }

    fun verify(
        baselineFile: File,
        kotlinSourceFiles: Iterable<File>,
    ): DetektBaselineVerificationResult {
        val rawIds = parseBaselineIds(baselineFile)
        val indexedFiles = indexKotlinSources(kotlinSourceFiles)
        val violations = mutableListOf<String>()
        val seenIds = linkedSetOf<String>()

        rawIds.forEach { rawId ->
            val trimmed = rawId.trim()
            if (!seenIds.add(trimmed)) {
                violations += "Duplicate baseline entry: '$trimmed'"
                return@forEach
            }
            val parsed = parseEntry(trimmed)
            if (parsed == null) {
                violations += "Malformed baseline entry: '$trimmed'"
                return@forEach
            }
            val candidates = indexedFiles[parsed.fileName]
            if (candidates.isNullOrEmpty()) {
                violations +=
                    "Stale baseline entry references missing Kotlin file '${parsed.fileName}': '${parsed.rawId}'"
                return@forEach
            }
            val matched = candidates.any { normalizedText -> matchesEntry(parsed, normalizedText) }
            if (!matched) {
                violations +=
                    "Stale or drifted baseline entry in '${parsed.fileName}' " +
                    "(symbol/signature not found): '${parsed.rawId}'"
            }
        }

        val totalFiles = indexedFiles.values.sumOf { it.size }
        return DetektBaselineVerificationResult(
            entryCount = rawIds.size,
            checkedFileCount = totalFiles,
            violations = violations,
        )
    }

    private fun indexKotlinSources(kotlinSourceFiles: Iterable<File>): Map<String, List<String>> {
        val grouped = linkedMapOf<String, MutableList<String>>()
        kotlinSourceFiles
            .asSequence()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.invariantSeparatorsPath }
            .forEach { file ->
                val normalized = normalizeWhitespace(KotlinCommentStripper.strip(file.readText(StandardCharsets.UTF_8)))
                grouped.getOrPut(file.name) { mutableListOf() }.add(normalized)
            }
        return grouped
    }

    internal fun matchesEntry(
        entry: DetektBaselineEntry,
        normalizedSource: String,
    ): Boolean {
        if (!matchesContainer(entry.container, normalizedSource)) return false

        val target = entry.symbolOrSignature
        if (target.endsWith(".${entry.fileName}")) {
            val packageName = target.removeSuffix(".${entry.fileName}")
            return normalizedSource.contains("package $packageName")
        }
        if (target.contains(" : ")) {
            val typeName = target.substringBefore(" : ").trim()
            return containsTypeDeclaration(typeName, normalizedSource)
        }
        if (entry.container == null && simpleIdentifierRegex.matches(target)) {
            return containsTypeDeclaration(target, normalizedSource)
        }
        return normalizedSource.contains(target)
    }

    private fun matchesContainer(
        container: String?,
        normalizedSource: String,
    ): Boolean {
        if (container == null) return true
        return container
            .split('.')
            .filter { it != "Companion" && it != "<no name provided>" }
            .all { segment -> containsTypeDeclaration(segment, normalizedSource) }
    }

    private fun containsTypeDeclaration(
        typeName: String,
        normalizedSource: String,
    ): Boolean {
        val escaped = Regex.escape(typeName)
        return Regex("""\b(?:class|object|interface)\s+$escaped\b""").containsMatchIn(normalizedSource)
    }

    internal fun normalizeWhitespace(text: String): String = whitespaceRegex.replace(text, " ").trim()
}

internal object KotlinCommentStripper {
    fun strip(source: String): String {
        val result = StringBuilder(source.length)
        var i = 0
        while (i < source.length) {
            i =
                when {
                    source.startsWith("\"\"\"", i) -> appendTripleQuotedString(source, i, result)
                    source[i] == '"' -> appendQuotedLiteral(source, i, '"', result)
                    source[i] == '\'' -> appendQuotedLiteral(source, i, '\'', result)
                    source.startsWith("//", i) -> skipLineComment(source, i, result)
                    source.startsWith("/*", i) -> skipBlockComment(source, i, result)
                    else -> {
                        result.append(source[i])
                        i + 1
                    }
                }
        }
        return result.toString()
    }

    private fun appendTripleQuotedString(
        source: String,
        start: Int,
        out: StringBuilder,
    ): Int {
        out.append("\"\"\"")
        var i = start + 3
        while (i < source.length) {
            if (source.startsWith("\"\"\"", i)) {
                out.append("\"\"\"")
                return i + 3
            }
            out.append(source[i])
            i++
        }
        return i
    }

    private fun appendQuotedLiteral(
        source: String,
        start: Int,
        quote: Char,
        out: StringBuilder,
    ): Int {
        out.append(quote)
        var i = start + 1
        while (i < source.length) {
            val ch = source[i]
            out.append(ch)
            i++
            if (ch == '\\' && i < source.length) {
                out.append(source[i])
                i++
            } else if (ch == quote) {
                break
            }
        }
        return i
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
        out.append(' ')
        return i
    }

    private fun skipBlockComment(
        source: String,
        start: Int,
        out: StringBuilder,
    ): Int {
        var i = start + 2
        var depth = 1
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
                else -> i++
            }
        }
        out.append(' ')
        return i
    }
}

@CacheableTask
abstract class VerifyDetektBaselineTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val baselineFile: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val kotlinSources: ConfigurableFileCollection

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val baseline = baselineFile.get().asFile
        val result = DetektBaselineVerifier.verify(baseline, kotlinSources.files)

        if (result.violations.isNotEmpty()) {
            throw GradleException(
                "Detekt baseline verification failed with ${result.violations.size} violation(s). " +
                    "Prune stale, duplicate, or malformed <ID> entries from config/detekt/baseline.xml " +
                    "(without adding new suppressions):\n" +
                    result.violations.joinToString(separator = "\n") { " - $it" },
            )
        }

        val outFile = reportFile.get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(
            "Verified ${result.entryCount} Detekt baseline entries across " +
                "${result.checkedFileCount} Kotlin source files with 0 stale, duplicate, or malformed entries.\n",
            StandardCharsets.UTF_8,
        )
    }
}
