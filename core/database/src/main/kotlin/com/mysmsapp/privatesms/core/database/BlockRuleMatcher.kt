package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shared deterministic block-rule matcher evaluating `SENDER`, `HEADER`, `PREFIX`, and `KEYWORD`
 * rules stored in `block_rules` (`BlockRuleDao`).
 *
 * Strictly offline and privacy-safe: never logs sender addresses, patterns, or message bodies.
 */
@Singleton
class BlockRuleMatcher
    @Inject
    constructor(
        private val blockRuleDao: BlockRuleDao,
    ) {
        suspend fun loadAllRules(): List<BlockRuleEntity> = blockRuleDao.getAllRules()

        suspend fun isBlocked(
            senderAddress: String?,
            messageBody: String? = null,
        ): Boolean = findMatchingRule(senderAddress, messageBody) != null

        suspend fun findMatchingRule(
            senderAddress: String?,
            messageBody: String? = null,
        ): BlockRuleEntity? {
            val rules = blockRuleDao.getAllRules()
            if (rules.isEmpty()) return null
            return findMatchingRule(
                rules = rules,
                senderAddress = senderAddress,
                messageBody = messageBody,
            )
        }

        fun isBlocked(
            rules: List<BlockRuleEntity>,
            senderAddress: String?,
            messageBody: String? = null,
        ): Boolean = findMatchingRule(rules, senderAddress, messageBody) != null

        fun findMatchingRule(
            rules: List<BlockRuleEntity>,
            senderAddress: String?,
            messageBody: String? = null,
        ): BlockRuleEntity? {
            if (rules.isEmpty()) return null
            val rawSender = senderAddress.orEmpty().trim()
            val compactSender = compactSender(rawSender)
            val canonicalSender = SenderAddressNormalizer.DEFAULT.normalize(rawSender)
            val senderDigits = rawSender.filter(Char::isDigit)
            val parsedHeader = if (rawSender.isNotEmpty()) TraiHeaderParser.parse(rawSender) else null
            val headerCode =
                parsedHeader
                    ?.principalEntityCode
                    ?.trim()
                    ?.uppercase(Locale.US)
                    .orEmpty()
            val normalizedHeaderSender =
                parsedHeader
                    ?.normalizedSender
                    ?.trim()
                    ?.uppercase(Locale.US)
                    .orEmpty()
            val lowerBody = messageBody?.trim()?.lowercase(Locale.US).orEmpty()

            for (rule in rules) {
                val type = runCatching { BlockRuleType.valueOf(rule.ruleType) }.getOrNull() ?: continue
                val pattern = normalizePattern(type, rule.normalizedPattern.ifBlank { rule.pattern })
                if (pattern.isEmpty()) continue

                val matched =
                    when (type) {
                        BlockRuleType.SENDER ->
                            matchesSender(
                                pattern = pattern,
                                compactSender = compactSender,
                                canonicalSender = canonicalSender,
                            )

                        BlockRuleType.HEADER ->
                            matchesHeader(
                                pattern = pattern,
                                rawSenderUpper = rawSender.uppercase(Locale.US),
                                compactSender = compactSender,
                                headerCode = headerCode,
                                normalizedHeaderSender = normalizedHeaderSender,
                            )

                        BlockRuleType.PREFIX ->
                            matchesPrefix(
                                pattern = pattern,
                                compactSender = compactSender,
                                senderDigits = senderDigits,
                                canonicalSender = canonicalSender,
                            )

                        BlockRuleType.KEYWORD ->
                            lowerBody.isNotEmpty() && lowerBody.contains(pattern)
                    }
                if (matched) return rule
            }
            return null
        }

        private fun matchesSender(
            pattern: String,
            compactSender: String,
            canonicalSender: String,
        ): Boolean {
            if (compactSender.isEmpty()) return false
            if (compactSender == pattern) return true
            val canonicalPattern = SenderAddressNormalizer.DEFAULT.normalize(pattern)
            return canonicalPattern.isNotEmpty() && canonicalSender.isNotEmpty() && canonicalSender == canonicalPattern
        }

        private fun matchesHeader(
            pattern: String,
            rawSenderUpper: String,
            compactSender: String,
            headerCode: String,
            normalizedHeaderSender: String,
        ): Boolean {
            if (rawSenderUpper.isEmpty()) return false
            val compactPattern = compactSender(pattern)
            if (rawSenderUpper == pattern || compactSender == compactPattern) return true
            if (normalizedHeaderSender.isNotEmpty() && normalizedHeaderSender == pattern) return true
            if (headerCode.isNotEmpty() && (headerCode == pattern || headerCode == compactPattern)) return true
            val patternParsed =
                TraiHeaderParser
                    .parse(pattern)
                    .principalEntityCode
                    ?.uppercase(Locale.US)
                    .orEmpty()
            return patternParsed.isNotEmpty() && headerCode.isNotEmpty() && headerCode == patternParsed
        }

        private fun matchesPrefix(
            pattern: String,
            compactSender: String,
            senderDigits: String,
            canonicalSender: String,
        ): Boolean {
            if (compactSender.isEmpty()) return false
            if (compactSender.startsWith(pattern)) return true
            val patternDigits = pattern.filter(Char::isDigit)
            if (patternDigits.isNotEmpty() && senderDigits.startsWith(patternDigits)) return true
            if (canonicalSender.isNotEmpty() && canonicalSender.startsWith(pattern.lowercase(Locale.US))) return true
            // Handle +91XXXXXXXXXX matched against 140 / 160 / national prefix
            if (patternDigits.isNotEmpty() && senderDigits.length > 10 && senderDigits.takeLast(10).startsWith(patternDigits)) {
                return true
            }
            return false
        }

        companion object {
            private val WHITESPACE_AND_HYPHENS = Regex("[\\s-]+")

            fun compactSender(value: String): String = value.trim().replace(WHITESPACE_AND_HYPHENS, "").uppercase(Locale.US)

            fun normalizePattern(
                type: BlockRuleType,
                value: String,
            ): String =
                when (type) {
                    BlockRuleType.SENDER, BlockRuleType.PREFIX -> compactSender(value)
                    BlockRuleType.HEADER -> value.trim().uppercase(Locale.US)
                    BlockRuleType.KEYWORD -> value.trim().lowercase(Locale.US)
                }
        }
    }
