package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Outcome action for deterministic block, allow, and unknown-sender quarantine rules.
 */
enum class RuleMatchAction {
    BLOCK,
    ALLOW,
    QUARANTINE,
}

/**
 * Supported rule kinds for database-independent block and quarantine evaluation.
 */
enum class BlockRuleKind {
    SENDER,
    HEADER,
    PREFIX,
    KEYWORD,
    UNKNOWN_SENDER,
}

/**
 * Database-independent block/allow/quarantine rule specification reusable across
 * `intelligence:rules`, `core:database`, `core:notifications`, and `feature:blocking`.
 */
data class BlockRuleSpec(
    val ruleId: String,
    val kind: BlockRuleKind,
    val pattern: String = "",
    val normalizedPattern: String = "",
    val action: RuleMatchAction =
        if (kind == BlockRuleKind.UNKNOWN_SENDER) {
            RuleMatchAction.QUARANTINE
        } else {
            RuleMatchAction.BLOCK
        },
    val enabled: Boolean = true,
)

/**
 * Configuration controlling non-contact / unknown-sender quarantine behavior.
 */
data class UnknownSenderQuarantinePolicy(
    val enabled: Boolean = false,
    val protectOtpAndTransactional: Boolean = true,
)

/**
 * Result of evaluating a message against explicit allow/block rules and unknown-sender quarantine.
 */
data class BlockRuleEvaluationResult(
    val action: RuleMatchAction? = null,
    val matchedRule: BlockRuleSpec? = null,
    val quarantinedAsUnknownSender: Boolean = false,
    val protectedBySafetyGuard: Boolean = false,
    val reason: String? = null,
) {
    val isBlocked: Boolean
        get() = action == RuleMatchAction.BLOCK

    val isQuarantined: Boolean
        get() = action == RuleMatchAction.QUARANTINE

    val isBlockedOrQuarantined: Boolean
        get() = isBlocked || isQuarantined

    val isExplicitlyAllowed: Boolean
        get() = action == RuleMatchAction.ALLOW
}

/**
 * Deterministic offline evaluator supporting explicit `ALLOW` rules, explicit `BLOCK` rules
 * (`SENDER`, `HEADER`, `PREFIX`, `KEYWORD`), and `UNKNOWN_SENDER` non-contact quarantine with
 * optional OTP / verified transactional (`-T`/`-G`) safety protection.
 *
 * Strictly offline and privacy-safe: never logs sender addresses, patterns, or message bodies.
 */
@Singleton
class BlockRuleEvaluator
    @Inject
    constructor() {
        private data class SenderContext(
            val rawSender: String,
            val rawSenderUpper: String,
            val compactSender: String,
            val canonicalSender: String,
            val senderDigits: String,
            val parsedHeader: TraiHeaderInfo?,
            val headerCode: String,
            val normalizedHeaderSender: String,
            val lowerBody: String,
        )

        @Suppress("LongParameterList")
        fun evaluate(
            rules: List<BlockRuleSpec>,
            senderAddress: String?,
            messageBody: String? = null,
            isSavedContact: Boolean = false,
            quarantinePolicy: UnknownSenderQuarantinePolicy = UnknownSenderQuarantinePolicy(),
            isOtpOrTransactional: Boolean? = null,
        ): BlockRuleEvaluationResult {
            val enabledRules = rules.filter { it.enabled }
            val context = buildSenderContext(senderAddress, messageBody)

            // 1. Explicit allow rules always take precedence over block and quarantine rules.
            val matchedAllow =
                enabledRules.firstOrNull { rule ->
                    rule.action == RuleMatchAction.ALLOW &&
                        rule.kind != BlockRuleKind.UNKNOWN_SENDER &&
                        matchesRule(rule, context)
                }
            if (matchedAllow != null) {
                return BlockRuleEvaluationResult(
                    action = RuleMatchAction.ALLOW,
                    matchedRule = matchedAllow,
                    reason = "Explicitly allowed by ${matchedAllow.kind.name} rule",
                )
            }

            // 2. Explicit block rules (SENDER, HEADER, PREFIX, KEYWORD) take precedence over quarantine.
            val matchedBlock =
                enabledRules.firstOrNull { rule ->
                    rule.action == RuleMatchAction.BLOCK &&
                        rule.kind != BlockRuleKind.UNKNOWN_SENDER &&
                        matchesRule(rule, context)
                }
            if (matchedBlock != null) {
                return BlockRuleEvaluationResult(
                    action = RuleMatchAction.BLOCK,
                    matchedRule = matchedBlock,
                    reason = "Blocked by ${matchedBlock.kind.name} rule",
                )
            }

            // 3. Unknown-sender / non-contact quarantine when enabled via policy or UNKNOWN_SENDER rule.
            val unknownSenderRule =
                enabledRules.firstOrNull { rule ->
                    rule.kind == BlockRuleKind.UNKNOWN_SENDER && rule.action != RuleMatchAction.ALLOW
                }
            val quarantineEnabled = quarantinePolicy.enabled || unknownSenderRule != null
            if (!quarantineEnabled || isSavedContact) {
                return BlockRuleEvaluationResult()
            }

            if (quarantinePolicy.protectOtpAndTransactional &&
                isProtectedOtpOrTransactional(
                    header = context.parsedHeader,
                    messageBody = messageBody,
                    explicitFlag = isOtpOrTransactional,
                )
            ) {
                return BlockRuleEvaluationResult(
                    action = null,
                    protectedBySafetyGuard = true,
                    reason = "Protected OTP or verified transactional sender",
                )
            }

            return BlockRuleEvaluationResult(
                action = unknownSenderRule?.action ?: RuleMatchAction.QUARANTINE,
                matchedRule = unknownSenderRule,
                quarantinedAsUnknownSender = true,
                reason = "Unknown sender not in saved contacts",
            )
        }

        @Suppress("LongParameterList")
        fun isBlockedOrQuarantined(
            rules: List<BlockRuleSpec>,
            senderAddress: String?,
            messageBody: String? = null,
            isSavedContact: Boolean = false,
            quarantinePolicy: UnknownSenderQuarantinePolicy = UnknownSenderQuarantinePolicy(),
            isOtpOrTransactional: Boolean? = null,
        ): Boolean =
            evaluate(
                rules = rules,
                senderAddress = senderAddress,
                messageBody = messageBody,
                isSavedContact = isSavedContact,
                quarantinePolicy = quarantinePolicy,
                isOtpOrTransactional = isOtpOrTransactional,
            ).isBlockedOrQuarantined

        @Suppress("LongParameterList")
        fun findMatchingRule(
            rules: List<BlockRuleSpec>,
            senderAddress: String?,
            messageBody: String? = null,
            isSavedContact: Boolean = false,
            quarantinePolicy: UnknownSenderQuarantinePolicy = UnknownSenderQuarantinePolicy(),
            isOtpOrTransactional: Boolean? = null,
        ): BlockRuleSpec? {
            val result =
                evaluate(
                    rules = rules,
                    senderAddress = senderAddress,
                    messageBody = messageBody,
                    isSavedContact = isSavedContact,
                    quarantinePolicy = quarantinePolicy,
                    isOtpOrTransactional = isOtpOrTransactional,
                )
            return if (result.isBlockedOrQuarantined) result.matchedRule else null
        }

        private fun buildSenderContext(
            senderAddress: String?,
            messageBody: String?,
        ): SenderContext {
            val rawSender = senderAddress.orEmpty().trim()
            val parsedHeader = if (rawSender.isNotEmpty()) TraiHeaderParser.parse(rawSender) else null
            return SenderContext(
                rawSender = rawSender,
                rawSenderUpper = rawSender.uppercase(Locale.US),
                compactSender = compactSender(rawSender),
                canonicalSender = SenderAddressNormalizer.DEFAULT.normalize(rawSender),
                senderDigits = rawSender.filter(Char::isDigit),
                parsedHeader = parsedHeader,
                headerCode =
                    parsedHeader
                        ?.principalEntityCode
                        ?.trim()
                        ?.uppercase(Locale.US)
                        .orEmpty(),
                normalizedHeaderSender =
                    parsedHeader
                        ?.normalizedSender
                        ?.trim()
                        ?.uppercase(Locale.US)
                        .orEmpty(),
                lowerBody = messageBody?.trim()?.lowercase(Locale.US).orEmpty(),
            )
        }

        private fun matchesRule(
            rule: BlockRuleSpec,
            context: SenderContext,
        ): Boolean {
            val pattern = normalizePattern(rule.kind, rule.normalizedPattern.ifBlank { rule.pattern })
            if (pattern.isEmpty()) return false
            return when (rule.kind) {
                BlockRuleKind.SENDER -> matchesSender(pattern, context.compactSender, context.canonicalSender)
                BlockRuleKind.HEADER ->
                    matchesHeader(
                        pattern = pattern,
                        rawSenderUpper = context.rawSenderUpper,
                        compactSender = context.compactSender,
                        headerCode = context.headerCode,
                        normalizedHeaderSender = context.normalizedHeaderSender,
                    )

                BlockRuleKind.PREFIX ->
                    matchesPrefix(
                        pattern = pattern,
                        compactSender = context.compactSender,
                        senderDigits = context.senderDigits,
                        canonicalSender = context.canonicalSender,
                    )

                BlockRuleKind.KEYWORD -> context.lowerBody.isNotEmpty() && context.lowerBody.contains(pattern)
                BlockRuleKind.UNKNOWN_SENDER -> false
            }
        }

        private fun isProtectedOtpOrTransactional(
            header: TraiHeaderInfo?,
            messageBody: String?,
            explicitFlag: Boolean?,
        ): Boolean {
            if (explicitFlag != null) return explicitFlag
            if (header != null && (header.suffix == TraiSuffix.T || header.suffix == TraiSuffix.G)) {
                return true
            }
            val body = messageBody?.trim().orEmpty()
            if (body.isEmpty()) return false
            return OtpCodeExtractor.isOtpMessage(body) || OTP_SAFETY_FALLBACK_REGEX.containsMatchIn(body)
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
            if (patternDigits.isNotEmpty() &&
                senderDigits.length > NATIONAL_NUMBER_DIGITS &&
                senderDigits.takeLast(NATIONAL_NUMBER_DIGITS).startsWith(patternDigits)
            ) {
                return true
            }
            return false
        }

        companion object {
            private const val NATIONAL_NUMBER_DIGITS = 10
            private val WHITESPACE_AND_HYPHENS = Regex("[\\s-]+")
            private val OTP_SAFETY_FALLBACK_REGEX =
                Regex(
                    """\b(?:otp|one[\s-]?time[\s-]?password|verification\s+code|passcode|login\s+code|security\s+code)\b.*?\b(?=[A-Z0-9]{4,8}\b)(?=[A-Z0-9]*\d)[A-Z0-9]{4,8}\b""",
                    RegexOption.IGNORE_CASE,
                )

            fun compactSender(value: String): String = value.trim().replace(WHITESPACE_AND_HYPHENS, "").uppercase(Locale.US)

            fun normalizePattern(
                kind: BlockRuleKind,
                value: String,
            ): String =
                when (kind) {
                    BlockRuleKind.SENDER, BlockRuleKind.PREFIX -> compactSender(value)
                    BlockRuleKind.HEADER -> value.trim().uppercase(Locale.US)
                    BlockRuleKind.KEYWORD -> value.trim().lowercase(Locale.US)
                    BlockRuleKind.UNKNOWN_SENDER -> value.trim().uppercase(Locale.US)
                }
        }
    }
