package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Immutable pre-parsed representation of a list of [BlockRuleEntity] rows.
 *
 * All rule types, normalized patterns, canonical phone numbers, TRAI principal-entity codes,
 * prefix digit sequences, and lowercase keywords are computed once at compile time so per-SMS
 * evaluation avoids repeated parsing, regex execution, and allocations.
 */
class CompiledBlockRuleSet internal constructor(
    internal val rules: List<CompiledBlockRule>,
    internal val hasSenderRules: Boolean,
    internal val hasHeaderRules: Boolean,
    internal val hasPrefixRules: Boolean,
    internal val hasKeywordRules: Boolean,
) {
    val isEmpty: Boolean
        get() = rules.isEmpty()

    val size: Int
        get() = rules.size

    internal val needsCompactSender: Boolean
        get() = hasSenderRules || hasHeaderRules || hasPrefixRules

    internal val needsCanonicalSender: Boolean
        get() = hasSenderRules || hasPrefixRules

    companion object {
        val EMPTY =
            CompiledBlockRuleSet(
                rules = emptyList(),
                hasSenderRules = false,
                hasHeaderRules = false,
                hasPrefixRules = false,
                hasKeywordRules = false,
            )
    }
}

internal data class CompiledBlockRule(
    val entity: BlockRuleEntity,
    val type: BlockRuleType,
    val normalizedPattern: String,
    val compactPattern: String = "",
    val canonicalPattern: String = "",
    val parsedHeaderCode: String = "",
    val patternDigits: String = "",
    val lowerPattern: String = "",
)

/**
 * Shared deterministic block-rule matcher evaluating `SENDER`, `HEADER`, `PREFIX`, and `KEYWORD`
 * rules stored in `block_rules` (`BlockRuleDao`).
 *
 * Strictly offline and privacy-safe: never logs sender addresses, patterns, or message bodies.
 */
@Singleton
@Suppress("TooManyFunctions")
class BlockRuleMatcher
    @Inject
    constructor(
        private val blockRuleDao: BlockRuleDao,
    ) {
        private data class CachedCompiledRules(
            val source: List<BlockRuleEntity>,
            val compiled: CompiledBlockRuleSet,
        )

        private val compiledCache = AtomicReference<CachedCompiledRules?>(null)

        suspend fun loadAllRules(): List<BlockRuleEntity> = blockRuleDao.getAllRules()

        suspend fun loadCompiledRules(): CompiledBlockRuleSet = getOrCompile(blockRuleDao.getAllRules())

        fun compile(rules: List<BlockRuleEntity>): CompiledBlockRuleSet = compileRules(rules)

        suspend fun isBlocked(
            senderAddress: String?,
            messageBody: String? = null,
        ): Boolean = findMatchingRule(senderAddress, messageBody) != null

        suspend fun findMatchingRule(
            senderAddress: String?,
            messageBody: String? = null,
        ): BlockRuleEntity? {
            val compiled = loadCompiledRules()
            if (compiled.isEmpty) return null
            return findMatchingRule(
                compiledRules = compiled,
                senderAddress = senderAddress,
                messageBody = messageBody,
            )
        }

        fun isBlocked(
            rules: List<BlockRuleEntity>,
            senderAddress: String?,
            messageBody: String? = null,
        ): Boolean = findMatchingRule(rules, senderAddress, messageBody) != null

        fun isBlocked(
            compiledRules: CompiledBlockRuleSet,
            senderAddress: String?,
            messageBody: String? = null,
        ): Boolean = findMatchingRule(compiledRules, senderAddress, messageBody) != null

        fun findMatchingRule(
            rules: List<BlockRuleEntity>,
            senderAddress: String?,
            messageBody: String? = null,
        ): BlockRuleEntity? {
            if (rules.isEmpty()) return null
            return findMatchingRule(
                compiledRules = getOrCompile(rules),
                senderAddress = senderAddress,
                messageBody = messageBody,
            )
        }

        fun findMatchingRule(
            compiledRules: CompiledBlockRuleSet,
            senderAddress: String?,
            messageBody: String? = null,
        ): BlockRuleEntity? {
            if (compiledRules.isEmpty) return null
            val context = buildEvaluationContext(compiledRules, senderAddress, messageBody)
            for (rule in compiledRules.rules) {
                if (matchesRule(rule, context)) {
                    return rule.entity
                }
            }
            return null
        }

        private fun getOrCompile(rules: List<BlockRuleEntity>): CompiledBlockRuleSet {
            if (rules.isEmpty()) return CompiledBlockRuleSet.EMPTY
            val cached = compiledCache.get()
            if (cached != null && cached.source == rules) {
                return cached.compiled
            }
            val snapshot = rules.toList()
            val compiled = compileRules(snapshot)
            compiledCache.set(CachedCompiledRules(source = snapshot, compiled = compiled))
            return compiled
        }

        private data class MessageEvaluationContext(
            val rawSenderUpper: String,
            val compactSender: String,
            val canonicalSender: String,
            val senderDigits: String,
            val headerCode: String,
            val normalizedHeaderSender: String,
            val lowerBody: String,
        )

        private fun buildEvaluationContext(
            compiledRules: CompiledBlockRuleSet,
            senderAddress: String?,
            messageBody: String?,
        ): MessageEvaluationContext {
            val rawSender = senderAddress.orEmpty().trim()
            val hasSender = rawSender.isNotEmpty()
            val compact =
                if (hasSender && compiledRules.needsCompactSender) {
                    compactSender(rawSender)
                } else {
                    ""
                }
            val canonical =
                if (hasSender && compiledRules.needsCanonicalSender) {
                    SenderAddressNormalizer.DEFAULT.normalize(rawSender)
                } else {
                    ""
                }
            val digits = if (hasSender && compiledRules.hasPrefixRules) extractDigits(rawSender) else ""
            val (rawUpper, headerCode, normalizedHeader) =
                extractHeaderContext(rawSender, hasSender && compiledRules.hasHeaderRules)
            val lowerBody =
                if (compiledRules.hasKeywordRules) {
                    messageBody?.trim()?.lowercase(Locale.US).orEmpty()
                } else {
                    ""
                }
            return MessageEvaluationContext(
                rawSenderUpper = rawUpper,
                compactSender = compact,
                canonicalSender = canonical,
                senderDigits = digits,
                headerCode = headerCode,
                normalizedHeaderSender = normalizedHeader,
                lowerBody = lowerBody,
            )
        }

        private fun extractHeaderContext(
            rawSender: String,
            enabled: Boolean,
        ): Triple<String, String, String> {
            if (!enabled) return Triple("", "", "")
            val parsed = TraiHeaderParser.parse(rawSender)
            val code =
                parsed.principalEntityCode
                    ?.trim()
                    ?.uppercase(Locale.US)
                    .orEmpty()
            val normalized = parsed.normalizedSender.trim().uppercase(Locale.US)
            return Triple(rawSender.uppercase(Locale.US), code, normalized)
        }

        private fun matchesRule(
            rule: CompiledBlockRule,
            context: MessageEvaluationContext,
        ): Boolean =
            when (rule.type) {
                BlockRuleType.SENDER ->
                    matchesSender(
                        rule = rule,
                        compactSender = context.compactSender,
                        canonicalSender = context.canonicalSender,
                    )

                BlockRuleType.HEADER ->
                    matchesHeader(
                        rule = rule,
                        rawSenderUpper = context.rawSenderUpper,
                        compactSender = context.compactSender,
                        headerCode = context.headerCode,
                        normalizedHeaderSender = context.normalizedHeaderSender,
                    )

                BlockRuleType.PREFIX ->
                    matchesPrefix(
                        rule = rule,
                        compactSender = context.compactSender,
                        senderDigits = context.senderDigits,
                        canonicalSender = context.canonicalSender,
                    )

                BlockRuleType.KEYWORD ->
                    context.lowerBody.isNotEmpty() && context.lowerBody.contains(rule.lowerPattern)
            }

        private fun matchesSender(
            rule: CompiledBlockRule,
            compactSender: String,
            canonicalSender: String,
        ): Boolean {
            if (compactSender.isEmpty()) return false
            if (compactSender == rule.normalizedPattern) return true
            return rule.canonicalPattern.isNotEmpty() &&
                canonicalSender.isNotEmpty() &&
                canonicalSender == rule.canonicalPattern
        }

        private fun matchesHeader(
            rule: CompiledBlockRule,
            rawSenderUpper: String,
            compactSender: String,
            headerCode: String,
            normalizedHeaderSender: String,
        ): Boolean {
            if (rawSenderUpper.isEmpty()) return false
            if (rawSenderUpper == rule.normalizedPattern || compactSender == rule.compactPattern) return true
            if (normalizedHeaderSender.isNotEmpty() && normalizedHeaderSender == rule.normalizedPattern) return true
            if (headerCode.isNotEmpty() && (headerCode == rule.normalizedPattern || headerCode == rule.compactPattern)) {
                return true
            }
            return rule.parsedHeaderCode.isNotEmpty() && headerCode.isNotEmpty() && headerCode == rule.parsedHeaderCode
        }

        private fun matchesPrefix(
            rule: CompiledBlockRule,
            compactSender: String,
            senderDigits: String,
            canonicalSender: String,
        ): Boolean {
            if (compactSender.isEmpty()) return false
            if (compactSender.startsWith(rule.normalizedPattern)) return true
            if (rule.patternDigits.isNotEmpty() && senderDigits.startsWith(rule.patternDigits)) return true
            if (canonicalSender.isNotEmpty() && canonicalSender.startsWith(rule.lowerPattern)) return true
            // Handle +91XXXXXXXXXX matched against 140 / 160 / national prefix
            return rule.patternDigits.isNotEmpty() &&
                senderDigits.length > 10 &&
                senderDigits.takeLast(10).startsWith(rule.patternDigits)
        }

        companion object {
            fun compileRules(rules: List<BlockRuleEntity>): CompiledBlockRuleSet {
                if (rules.isEmpty()) return CompiledBlockRuleSet.EMPTY
                val compiled = ArrayList<CompiledBlockRule>(rules.size)
                var hasSender = false
                var hasHeader = false
                var hasPrefix = false
                var hasKeyword = false

                for (rule in rules) {
                    val entry = compileSingleRule(rule) ?: continue
                    when (entry.type) {
                        BlockRuleType.SENDER -> hasSender = true
                        BlockRuleType.HEADER -> hasHeader = true
                        BlockRuleType.PREFIX -> hasPrefix = true
                        BlockRuleType.KEYWORD -> hasKeyword = true
                    }
                    compiled.add(entry)
                }

                if (compiled.isEmpty()) return CompiledBlockRuleSet.EMPTY
                return CompiledBlockRuleSet(
                    rules = compiled,
                    hasSenderRules = hasSender,
                    hasHeaderRules = hasHeader,
                    hasPrefixRules = hasPrefix,
                    hasKeywordRules = hasKeyword,
                )
            }

            private fun compileSingleRule(rule: BlockRuleEntity): CompiledBlockRule? {
                val type = parseRuleType(rule.ruleType) ?: return null
                val pattern = normalizePattern(type, rule.normalizedPattern.ifBlank { rule.pattern })
                if (pattern.isEmpty()) return null
                return when (type) {
                    BlockRuleType.SENDER ->
                        CompiledBlockRule(
                            entity = rule,
                            type = type,
                            normalizedPattern = pattern,
                            canonicalPattern = SenderAddressNormalizer.DEFAULT.normalize(pattern),
                        )

                    BlockRuleType.HEADER ->
                        CompiledBlockRule(
                            entity = rule,
                            type = type,
                            normalizedPattern = pattern,
                            compactPattern = compactSender(pattern),
                            parsedHeaderCode =
                                TraiHeaderParser
                                    .parse(pattern)
                                    .principalEntityCode
                                    ?.uppercase(Locale.US)
                                    .orEmpty(),
                        )

                    BlockRuleType.PREFIX ->
                        CompiledBlockRule(
                            entity = rule,
                            type = type,
                            normalizedPattern = pattern,
                            patternDigits = extractDigits(pattern),
                            lowerPattern = pattern.lowercase(Locale.US),
                        )

                    BlockRuleType.KEYWORD ->
                        CompiledBlockRule(
                            entity = rule,
                            type = type,
                            normalizedPattern = pattern,
                            lowerPattern = pattern,
                        )
                }
            }

            fun compactSender(value: String): String {
                if (value.isEmpty()) return ""
                val sb = StringBuilder(value.length)
                var hasNonAscii = false
                for (i in value.indices) {
                    val ch = value[i]
                    if (ch == '-' || ch.isWhitespace()) continue
                    if (ch.code >= ASCII_LIMIT) {
                        hasNonAscii = true
                        sb.append(ch)
                    } else if (ch in 'a'..'z') {
                        sb.append((ch.code - ASCII_CASE_OFFSET).toChar())
                    } else {
                        sb.append(ch)
                    }
                }
                val result = sb.toString()
                return if (hasNonAscii) result.uppercase(Locale.US) else result
            }

            fun normalizePattern(
                type: BlockRuleType,
                value: String,
            ): String =
                when (type) {
                    BlockRuleType.SENDER, BlockRuleType.PREFIX -> compactSender(value)
                    BlockRuleType.HEADER -> value.trim().uppercase(Locale.US)
                    BlockRuleType.KEYWORD -> value.trim().lowercase(Locale.US)
                }

            private fun parseRuleType(rawType: String): BlockRuleType? =
                when (rawType) {
                    "SENDER" -> BlockRuleType.SENDER
                    "HEADER" -> BlockRuleType.HEADER
                    "PREFIX" -> BlockRuleType.PREFIX
                    "KEYWORD" -> BlockRuleType.KEYWORD
                    else -> null
                }

            private fun extractDigits(value: String): String {
                val sb = StringBuilder(value.length)
                for (i in value.indices) {
                    val ch = value[i]
                    if (ch.isDigit()) {
                        sb.append(ch)
                    }
                }
                return sb.toString()
            }

            private const val ASCII_LIMIT = 128
            private const val ASCII_CASE_OFFSET = 32
        }
    }
