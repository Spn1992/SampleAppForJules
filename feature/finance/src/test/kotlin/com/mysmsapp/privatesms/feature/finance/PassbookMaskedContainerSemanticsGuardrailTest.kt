package com.mysmsapp.privatesms.feature.finance

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PassbookMaskedContainerSemanticsGuardrailTest {
    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return requireNotNull(dir) { "Could not locate repository root" }
    }

    @Test
    fun financeSources_doNotPairMergeDescendantsContentDescriptionAroundMaskedPassbookChildren() {
        val financeMainDir = File(repoRoot(), "feature/finance/src/main/kotlin")
        assertTrue("Expected finance main source dir at ${financeMainDir.path}", financeMainDir.isDirectory)

        val violations = mutableListOf<String>()
        financeMainDir
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                violations +=
                    findMergeDescendantsMaskedContainerViolations(
                        fileName = file.name,
                        source = file.readText(),
                    )
            }

        assertTrue(
            "Found Passbook containers pairing semantics(mergeDescendants = true) with contentDescription " +
                "around masked Passbook children. Use passbookMaskedContainerSemantics instead:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun migratedPassbookContainers_usePassbookMaskedContainerSemantics() {
        val financePkgDir =
            File(
                repoRoot(),
                "feature/finance/src/main/kotlin/com/mysmsapp/privatesms/feature/finance",
            )
        val requiredFunctionsByFile =
            mapOf(
                "PassbookBudgetSection.kt" to listOf("OverallBudgetProgressContent", "PassbookBudgetProgressCard"),
                "PassbookNetWorthCards.kt" to listOf("NetWorthTrendMonthRow"),
                "PassbookScreen.kt" to listOf("CashflowSummaryRow"),
                "PassbookTabs.kt" to listOf("PassbookTrackersScopeCaption"),
            )

        requiredFunctionsByFile.forEach { (fileName, functionNames) ->
            val file = File(financePkgDir, fileName)
            assertTrue("Expected $fileName at ${file.path}", file.isFile)
            val source = file.readText()
            functionNames.forEach { functionName ->
                val functionBody = extractFunctionBody(source, functionName)
                assertTrue("Expected function $functionName in $fileName", functionBody != null)
                val body = functionBody.orEmpty()
                assertTrue(
                    "$fileName::$functionName must use passbookMaskedContainerSemantics",
                    body.contains("passbookMaskedContainerSemantics("),
                )
                val mergeWithCd =
                    findMergeDescendantsWithContentDescriptionOffsets(body)
                assertTrue(
                    "$fileName::$functionName must not use semantics(mergeDescendants = true) with contentDescription",
                    mergeWithCd.isEmpty(),
                )
            }
        }
    }

    @Test
    fun guardrailDetector_flagsMergeDescendantsWithContentDescriptionAroundMaskedChildren() {
        val maskedAmountSample =
            """
            @Composable
            fun BadBudgetRow(rowCd: String, hideBalances: Boolean) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {
                            contentDescription = rowCd
                        },
                ) {
                    Text(text = passbookMaskedPercentLabel(80, hideBalances))
                    PassbookPrivacyGatedProgressBar(hideBalances = hideBalances, contentDescription = rowCd)
                }
            }
            """.trimIndent()

        val visualTextSample =
            """
            @Composable
            fun BadNetWorthRow(rowCd: String, netWorthDisplay: MaskedAmountDisplay) {
                Column(
                    modifier = Modifier
                        .semantics(mergeDescendants = true) {
                            contentDescription = rowCd
                        },
                ) {
                    Text(text = netWorthDisplay.visualText)
                }
            }
            """.trimIndent()

        val cashflowSample =
            """
            @Composable
            fun BadCashflowRow(heroCd: String, value: String) {
                Surface(
                    modifier = Modifier
                        .semantics(mergeDescendants = true) {
                            contentDescription = heroCd
                        }.testTag("cashflow"),
                ) {
                    CashflowMetricColumn(label = "Income", value = value)
                }
            }
            """.trimIndent()

        assertTrue(
            "Expected detector to flag masked budget row",
            findMergeDescendantsMaskedContainerViolations("Sample.kt", maskedAmountSample).isNotEmpty(),
        )
        assertTrue(
            "Expected detector to flag visualText masked container",
            findMergeDescendantsMaskedContainerViolations("Sample.kt", visualTextSample).isNotEmpty(),
        )
        assertTrue(
            "Expected detector to flag CashflowMetricColumn container",
            findMergeDescendantsMaskedContainerViolations("Sample.kt", cashflowSample).isNotEmpty(),
        )
    }

    @Test
    fun guardrailDetector_allowsPassbookMaskedContainerSemanticsAndNonMaskedMergeDescendants() {
        val compliantMaskedSample =
            """
            @Composable
            fun GoodBudgetRow(rowCd: String, hideBalances: Boolean) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .passbookMaskedContainerSemantics(contentDescription = rowCd),
                ) {
                    Text(text = passbookMaskedPercentLabel(80, hideBalances))
                    PassbookPrivacyGatedProgressBar(hideBalances = hideBalances, contentDescription = rowCd)
                }
            }
            """.trimIndent()

        val compliantPlainMergeSample =
            """
            @Composable
            fun PlainBadge(label: String, cd: String) {
                Surface(
                    modifier = Modifier
                        .semantics(mergeDescendants = true) {
                            contentDescription = cd
                        },
                ) {
                    Text(text = label)
                }
            }
            """.trimIndent()

        val compliantLiveRegionWithoutCdSample =
            """
            @Composable
            fun LiveRegionBanner(amountPaise: Long, hideBalances: Boolean) {
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    },
                ) {
                    PassbookMaskedAmountText(paise = amountPaise, hideBalances = hideBalances)
                }
            }
            """.trimIndent()

        assertTrue(
            "Expected zero violations for passbookMaskedContainerSemantics",
            findMergeDescendantsMaskedContainerViolations("Good.kt", compliantMaskedSample).isEmpty(),
        )
        assertTrue(
            "Expected zero violations for non-masked mergeDescendants container",
            findMergeDescendantsMaskedContainerViolations("Plain.kt", compliantPlainMergeSample).isEmpty(),
        )
        assertTrue(
            "Expected zero violations for mergeDescendants without contentDescription",
            findMergeDescendantsMaskedContainerViolations("LiveRegion.kt", compliantLiveRegionWithoutCdSample).isEmpty(),
        )
    }

    companion object {
        private val MERGE_DESCENDANTS_REGEX = Regex("""semantics\s*\(\s*mergeDescendants\s*=\s*true\s*\)\s*\{""")
        private val CONTENT_DESCRIPTION_ASSIGNMENT_REGEX = Regex("""\bcontentDescription\s*=""")

        private val MASKED_CHILD_TOKENS =
            listOf(
                "PassbookMaskedAmountText",
                "PassbookMaskedText",
                "passbookMaskedAmountDisplay",
                "passbookMaskedPercentLabel",
                "PassbookPrivacyGatedProgressBar",
                "formatSignedCashflowDisplay",
                ".visualText",
                "CashflowMetricColumn",
                "AccessibleProgressIndicator",
                "•",
            )

        internal fun findMergeDescendantsMaskedContainerViolations(
            fileName: String,
            source: String,
        ): List<String> {
            val violations = mutableListOf<String>()
            findMergeDescendantsWithContentDescriptionOffsets(source).forEach { match ->
                val composableContentBody = extractFollowingComposableContentBlock(source, match.blockEndIndex)
                if (composableContentBody != null) {
                    val matchedTokens = MASKED_CHILD_TOKENS.filter { composableContentBody.contains(it) }
                    if (matchedTokens.isNotEmpty()) {
                        val lineNumber = source.substring(0, match.startIndex).count { it == '\n' } + 1
                        violations +=
                            "$fileName:$lineNumber pairs semantics(mergeDescendants = true) + contentDescription " +
                            "around masked Passbook child token(s): ${matchedTokens.joinToString(", ")}"
                    }
                }
            }
            return violations
        }

        private data class SemanticsMatch(
            val startIndex: Int,
            val blockEndIndex: Int,
        )

        private fun findMergeDescendantsWithContentDescriptionOffsets(source: String): List<SemanticsMatch> {
            val matches = mutableListOf<SemanticsMatch>()
            MERGE_DESCENDANTS_REGEX.findAll(source).forEach { result ->
                val openBraceIndex = result.range.last
                val closeBraceIndex = findMatchingBrace(source, openBraceIndex) ?: return@forEach
                val blockBody = source.substring(openBraceIndex + 1, closeBraceIndex)
                if (CONTENT_DESCRIPTION_ASSIGNMENT_REGEX.containsMatchIn(blockBody)) {
                    matches += SemanticsMatch(startIndex = result.range.first, blockEndIndex = closeBraceIndex)
                }
            }
            return matches
        }

        private fun extractFollowingComposableContentBlock(
            source: String,
            semanticsCloseBraceIndex: Int,
        ): String? {
            var parenDepth = 1
            var i = semanticsCloseBraceIndex + 1
            while (i < source.length && parenDepth > 0) {
                when (source[i]) {
                    '(' -> parenDepth++
                    ')' -> parenDepth--
                }
                i++
            }
            if (parenDepth != 0) return null
            while (i < source.length && source[i].isWhitespace()) {
                i++
            }
            if (i >= source.length || source[i] != '{') return null
            val contentCloseBrace = findMatchingBrace(source, i) ?: return null
            return source.substring(i + 1, contentCloseBrace)
        }

        private fun extractFunctionBody(
            source: String,
            functionName: String,
        ): String? {
            val regex = Regex("""\bfun\s+$functionName\s*\(""")
            val match = regex.find(source) ?: return null
            var parenDepth = 1
            var i = match.range.last + 1
            while (i < source.length && parenDepth > 0) {
                when (source[i]) {
                    '(' -> parenDepth++
                    ')' -> parenDepth--
                }
                i++
            }
            if (parenDepth != 0) return null
            while (i < source.length && source[i] != '{') {
                i++
            }
            if (i >= source.length) return null
            val closeBrace = findMatchingBrace(source, i) ?: return null
            return source.substring(i + 1, closeBrace)
        }

        private fun findMatchingBrace(
            source: String,
            openBraceIndex: Int,
        ): Int? {
            var depth = 0
            var i = openBraceIndex
            while (i < source.length) {
                when (source[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
                i++
            }
            return null
        }
    }
}
