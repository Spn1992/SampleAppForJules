package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.DetectedNumericCandidate
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.rules.CompiledRulePack
import com.mysmsapp.privatesms.intelligence.rules.FailedTransactionGuardPolicy
import java.util.Locale

/**
 * Strictly linear-time, ReDoS-safe sender matcher supporting exact IDs, TRAI principal codes,
 * substring fragments, and `*` wildcard globs. Arbitrary user regular expressions are never used.
 */
object CustomSmsSenderMatcher {
    private const val MAX_EVALUATED_SENDER_LENGTH: Int = 256

    fun matches(
        pattern: String,
        mode: CustomSmsSenderMatchMode,
        rawSender: String,
        principalCode: String,
    ): Boolean {
        val cleanedPattern = pattern.trim().take(CustomSmsParserRule.MAX_SENDER_PATTERN_LENGTH)
        if (cleanedPattern.isEmpty()) return false
        val upperPattern = cleanedPattern.uppercase(Locale.ENGLISH)
        val upperSender = rawSender.trim().take(MAX_EVALUATED_SENDER_LENGTH).uppercase(Locale.ENGLISH)
        val upperPrincipal = principalCode.trim().take(MAX_EVALUATED_SENDER_LENGTH).uppercase(Locale.ENGLISH)
        if (upperSender.isEmpty() && upperPrincipal.isEmpty()) return false
        return matchesNormalized(mode, upperPattern, upperSender, upperPrincipal)
    }

    private fun matchesNormalized(
        mode: CustomSmsSenderMatchMode,
        upperPattern: String,
        upperSender: String,
        upperPrincipal: String,
    ): Boolean =
        when (mode) {
            CustomSmsSenderMatchMode.EXACT ->
                upperSender == upperPattern || (upperPrincipal.isNotEmpty() && upperPrincipal == upperPattern)
            CustomSmsSenderMatchMode.PRINCIPAL_CODE ->
                upperPrincipal.isNotEmpty() && upperPrincipal == upperPattern
            CustomSmsSenderMatchMode.SUBSTRING ->
                upperSender.contains(upperPattern) || (upperPrincipal.isNotEmpty() && upperPrincipal.contains(upperPattern))
            CustomSmsSenderMatchMode.WILDCARD_GLOB ->
                matchesWildcardNormalized(upperPattern, upperSender, upperPrincipal)
        }

    private fun matchesWildcardNormalized(
        upperPattern: String,
        upperSender: String,
        upperPrincipal: String,
    ): Boolean {
        val collapsed = collapseConsecutiveWildcards(upperPattern)
        if (collapsed == "*") return false
        return matchesWildcardLinear(upperSender, collapsed) ||
            (upperPrincipal.isNotEmpty() && matchesWildcardLinear(upperPrincipal, collapsed))
    }

    internal fun collapseConsecutiveWildcards(pattern: String): String {
        if ('*' !in pattern) return pattern
        val sb = StringBuilder(pattern.length)
        var prevStar = false
        for (i in pattern.indices) {
            val ch = pattern[i]
            if (ch == '*') {
                if (!prevStar) {
                    sb.append('*')
                    prevStar = true
                }
            } else {
                sb.append(ch)
                prevStar = false
            }
        }
        return sb.toString()
    }

    /**
     * Classic O(N + M) two-pointer `*` wildcard matcher with zero recursion and zero backtracking blowup.
     */
    fun matchesWildcardLinear(
        text: String,
        pattern: String,
    ): Boolean {
        var textIdx = 0
        var patternIdx = 0
        var starIdx = -1
        var matchIdx = 0
        val textLen = text.length
        val patternLen = pattern.length

        while (textIdx < textLen) {
            if (patternIdx < patternLen && pattern[patternIdx] == text[textIdx]) {
                textIdx++
                patternIdx++
            } else if (patternIdx < patternLen && pattern[patternIdx] == '*') {
                starIdx = patternIdx
                matchIdx = textIdx
                patternIdx++
            } else if (starIdx != -1) {
                patternIdx = starIdx + 1
                matchIdx++
                textIdx = matchIdx
            } else {
                return false
            }
        }

        while (patternIdx < patternLen && pattern[patternIdx] == '*') {
            patternIdx++
        }
        return patternIdx == patternLen
    }
}

/**
 * Single-pass linear-time scanner detecting numeric amount candidates in an SMS body,
 * skipping masked account tokens (`XX1234`, `****5678`), date literals (`29/12/2026`),
 * and 12-digit RRN runs while tagging adjacent built-in or custom currency tokens.
 */
object NumericCandidateScanner {
    private const val MAX_SCAN_BODY_LENGTH: Int = 2048
    private const val MAX_CANDIDATES: Int = 16
    private const val MIN_RRN_OR_REF_DIGITS: Int = 10

    private val BUILT_IN_CURRENCY_PREFIXES: Array<String> =
        arrayOf(
            "₹",
            "rs.",
            "rs",
            "inr",
            "us$",
            "s$",
            "a$",
            "c$",
            "nz$",
            "hk$",
            "$",
            "€",
            "£",
            "¥",
            "usd",
            "eur",
            "gbp",
            "aed",
            "sgd",
            "aud",
            "cad",
            "jpy",
            "chf",
            "sar",
            "qar",
            "omr",
            "kwd",
            "bhd",
            "myr",
            "thb",
            "hkd",
            "nzd",
        )

    @Suppress("CyclomaticComplexMethod", "LongMethod", "NestedBlockDepth")
    fun scan(
        body: String,
        customCurrencyTokens: List<String> = emptyList(),
    ): List<DetectedNumericCandidate> {
        if (body.isBlank()) return emptyList()
        val bounded = if (body.length > MAX_SCAN_BODY_LENGTH) body.substring(0, MAX_SCAN_BODY_LENGTH) else body
        val lower = bounded.lowercase(Locale.ENGLISH)
        val normalizedCustomTokens =
            customCurrencyTokens
                .map { it.trim().lowercase(Locale.ENGLISH) }
                .filter { it.isNotEmpty() }
                .distinct()
        val results = ArrayList<DetectedNumericCandidate>(8)

        var i = 0
        val len = lower.length
        while (i < len && results.size < MAX_CANDIDATES) {
            if (lower[i] !in '0'..'9') {
                i++
                continue
            }
            val start = i
            var end = i
            var seenDot = false
            var digitCount = 0
            while (end < len) {
                val c = lower[end]
                when {
                    c in '0'..'9' -> {
                        digitCount++
                        end++
                    }
                    c == ',' && end + 1 < len && lower[end + 1] in '0'..'9' -> end++
                    c == '.' && !seenDot && end + 1 < len && lower[end + 1] in '0'..'9' -> {
                        seenDot = true
                        end++
                    }
                    else -> break
                }
            }
            i = end

            if (shouldSkipToken(lower, start, end, digitCount, normalizedCustomTokens)) {
                continue
            }

            val rawText = bounded.substring(start, end)
            val currencyMatch = detectAdjacentCurrency(lower, start, end, normalizedCustomTokens)
            val currencyCode =
                currencyMatch?.second ?: FinancialTransaction.DEFAULT_CURRENCY_CODE
            val parsedMinorUnits = SmsFastTextScanners.parseAmountToMinorUnits(rawText, currencyCode) ?: continue
            if (parsedMinorUnits <= 0L) continue

            results.add(
                DetectedNumericCandidate(
                    index = results.size,
                    rawText = rawText,
                    currencyToken = currencyMatch?.first,
                    currencyCode = currencyMatch?.second,
                    startIndex = start,
                    endExclusive = end,
                    parsedMinorUnits = parsedMinorUnits,
                ),
            )
        }
        return results
    }

    private fun shouldSkipToken(
        lower: String,
        start: Int,
        end: Int,
        digitCount: Int,
        normalizedCustomTokens: List<String>,
    ): Boolean {
        if (digitCount == 0 || digitCount >= MIN_RRN_OR_REF_DIGITS) return true
        val blockedByPrefix = isBlockedByPrefix(lower, start, normalizedCustomTokens)
        val blockedBySuffix = isBlockedBySuffix(lower, end, normalizedCustomTokens)
        return blockedByPrefix || blockedBySuffix
    }

    private fun isBlockedByPrefix(
        lower: String,
        start: Int,
        normalizedCustomTokens: List<String>,
    ): Boolean {
        if (start <= 0) return false
        val ch = lower[start - 1]
        return when {
            ch in "*·•/-" -> true
            ch == ':' -> start >= 2 && lower[start - 2] in '0'..'9'
            ch in 'a'..'z' -> matchCurrencyEndingAt(lower, start, normalizedCustomTokens) == null
            else -> false
        }
    }

    private fun isBlockedBySuffix(
        lower: String,
        end: Int,
        normalizedCustomTokens: List<String>,
    ): Boolean {
        if (end >= lower.length) return false
        val ch = lower[end]
        return when {
            ch in "/-:%" -> true
            ch in 'a'..'z' -> matchCurrencyStartingAt(lower, end, normalizedCustomTokens) == null
            else -> false
        }
    }

    private fun detectAdjacentCurrency(
        lower: String,
        numStart: Int,
        numEnd: Int,
        customTokens: List<String>,
    ): Pair<String, String>? {
        // Check preceding token (allowing whitespace or optional ':' / '.')
        var beforeEnd = numStart
        while (beforeEnd > 0 && (lower[beforeEnd - 1].isWhitespace() || lower[beforeEnd - 1] == ':')) {
            beforeEnd--
        }
        matchCurrencyEndingAt(lower, beforeEnd, customTokens)?.let { return it }

        // Check trailing token (e.g., "450.00 INR" or "120 AED")
        var afterStart = numEnd
        while (afterStart < lower.length && lower[afterStart].isWhitespace()) {
            afterStart++
        }
        matchCurrencyStartingAt(lower, afterStart, customTokens)?.let { return it }
        return null
    }

    private fun matchCurrencyEndingAt(
        lower: String,
        endExclusive: Int,
        customTokens: List<String>,
    ): Pair<String, String>? {
        if (endExclusive <= 0) return null
        for (token in customTokens) {
            if (endsWithTokenAt(lower, endExclusive, token)) {
                return token to normalizeCustomOrBuiltInCurrency(token)
            }
        }
        for (token in BUILT_IN_CURRENCY_PREFIXES) {
            if (endsWithTokenAt(lower, endExclusive, token)) {
                return token to SmsFastTextScanners.normalizeCurrencyToken(token)
            }
        }
        return null
    }

    private fun matchCurrencyStartingAt(
        lower: String,
        startIndex: Int,
        customTokens: List<String>,
    ): Pair<String, String>? {
        if (startIndex >= lower.length) return null
        for (token in customTokens) {
            if (startsWithTokenAt(lower, startIndex, token)) {
                return token to normalizeCustomOrBuiltInCurrency(token)
            }
        }
        for (token in BUILT_IN_CURRENCY_PREFIXES) {
            if (startsWithTokenAt(lower, startIndex, token)) {
                return token to SmsFastTextScanners.normalizeCurrencyToken(token)
            }
        }
        return null
    }

    private fun endsWithTokenAt(
        lower: String,
        endExclusive: Int,
        token: String,
    ): Boolean {
        val start = endExclusive - token.length
        if (start < 0) return false
        if (!lower.regionMatches(start, token, 0, token.length)) return false
        val firstIsLetter = token[0] in 'a'..'z'
        return !firstIsLetter || start == 0 || lower[start - 1] !in 'a'..'z'
    }

    private fun startsWithTokenAt(
        lower: String,
        startIndex: Int,
        token: String,
    ): Boolean {
        val end = startIndex + token.length
        if (end > lower.length) return false
        if (!lower.regionMatches(startIndex, token, 0, token.length)) return false
        val lastIsLetter = token.last() in 'a'..'z'
        return !lastIsLetter || end == lower.length || lower[end] !in 'a'..'z'
    }

    private fun normalizeCustomOrBuiltInCurrency(rawToken: String): String {
        val cleaned = rawToken.trim().trimEnd('.').uppercase(Locale.ENGLISH)
        return when (cleaned) {
            "₹", "RS", "INR" -> FinancialTransaction.DEFAULT_CURRENCY_CODE
            else -> if (cleaned.length in 2..8) cleaned else FinancialTransaction.DEFAULT_CURRENCY_CODE
        }
    }
}

/**
 * Pre-compiled in-memory representation of enabled [CustomSmsParserRule] definitions for
 * sub-millisecond hot-path fallback evaluation in [PassbookLedgerEngine].
 */
internal class CompiledCustomSmsRuleIndex private constructor(
    private val exactRules: Map<String, List<CompiledRule>>,
    private val principalRules: Map<String, List<CompiledRule>>,
    private val scanRules: List<CompiledRule>,
    private val allRules: List<CompiledRule>,
    internal val canonicalSignature: List<CanonicalRuleSignature>,
) {
    internal data class CanonicalRuleSignature(
        val ruleId: String,
        val senderMatchMode: CustomSmsSenderMatchMode,
        val normalizedPattern: String,
        val lowerDebitKeywords: List<String>,
        val lowerCreditKeywords: List<String>,
        val lowerCustomCurrencyTokens: List<String>,
        val amountTokenIndex: Int?,
        val accountKind: AccountKind?,
    )

    internal data class CompiledRule(
        val rule: CustomSmsParserRule,
        val normalizedPattern: String,
        val lowerDebitKeywords: List<String>,
        val lowerCreditKeywords: List<String>,
        val lowerCustomCurrencyTokens: List<String>,
    ) {
        fun toCanonicalSignature(): CanonicalRuleSignature =
            CanonicalRuleSignature(
                ruleId = rule.ruleId,
                senderMatchMode = rule.senderMatchMode,
                normalizedPattern = normalizedPattern,
                lowerDebitKeywords = lowerDebitKeywords,
                lowerCreditKeywords = lowerCreditKeywords,
                lowerCustomCurrencyTokens = lowerCustomCurrencyTokens,
                amountTokenIndex = rule.amountTokenIndex,
                accountKind = rule.accountKind,
            )
    }

    val isEmpty: Boolean get() = allRules.isEmpty()

    val ruleCount: Int get() = allRules.size

    fun findFirstMatchingRule(
        rawSender: String,
        principalCode: String,
    ): CompiledRule? {
        if (allRules.isEmpty()) return null
        val upperSender = rawSender.trim().uppercase(Locale.ENGLISH)
        val upperPrincipal = principalCode.trim().uppercase(Locale.ENGLISH)

        exactRules[upperSender]?.firstOrNull()?.let { return it }
        if (upperPrincipal.isNotEmpty()) {
            exactRules[upperPrincipal]?.firstOrNull()?.let { return it }
            principalRules[upperPrincipal]?.firstOrNull()?.let { return it }
        }
        for (compiled in scanRules) {
            if (CustomSmsSenderMatcher.matches(
                    pattern = compiled.normalizedPattern,
                    mode = compiled.rule.senderMatchMode,
                    rawSender = upperSender,
                    principalCode = upperPrincipal,
                )
            ) {
                return compiled
            }
        }
        return null
    }

    fun matchesAnyRuleSender(
        rawSender: String,
        principalCode: String,
    ): Boolean = findFirstMatchingRule(rawSender, principalCode) != null

    companion object {
        val EMPTY: CompiledCustomSmsRuleIndex =
            CompiledCustomSmsRuleIndex(
                exactRules = emptyMap(),
                principalRules = emptyMap(),
                scanRules = emptyList(),
                allRules = emptyList(),
                canonicalSignature = emptyList(),
            )

        fun computeCanonicalSignature(rules: List<CustomSmsParserRule>): List<CanonicalRuleSignature> {
            if (rules.isEmpty()) return emptyList()
            val signatures = ArrayList<CanonicalRuleSignature>(minOf(rules.size, CustomSmsParserRule.MAX_ACTIVE_RULES))
            for (rawRule in rules.take(CustomSmsParserRule.MAX_ACTIVE_RULES)) {
                if (!rawRule.enabled) continue
                val sanitized = rawRule.sanitized()
                if (sanitized.validate() != null) continue
                signatures.add(
                    CanonicalRuleSignature(
                        ruleId = sanitized.ruleId,
                        senderMatchMode = sanitized.senderMatchMode,
                        normalizedPattern = normalizePattern(sanitized),
                        lowerDebitKeywords = sanitized.debitKeywords.map { it.lowercase(Locale.ENGLISH) },
                        lowerCreditKeywords = sanitized.creditKeywords.map { it.lowercase(Locale.ENGLISH) },
                        lowerCustomCurrencyTokens = sanitized.customCurrencyTokens.map { it.lowercase(Locale.ENGLISH) },
                        amountTokenIndex = sanitized.amountTokenIndex,
                        accountKind = sanitized.accountKind,
                    ),
                )
            }
            return signatures
        }

        fun compile(rules: List<CustomSmsParserRule>): CompiledCustomSmsRuleIndex {
            if (rules.isEmpty()) return EMPTY
            val exact = LinkedHashMap<String, MutableList<CompiledRule>>()
            val principal = LinkedHashMap<String, MutableList<CompiledRule>>()
            val scan = ArrayList<CompiledRule>()
            val all = ArrayList<CompiledRule>(rules.size)
            val signatures = ArrayList<CanonicalRuleSignature>(rules.size)

            for (rawRule in rules.take(CustomSmsParserRule.MAX_ACTIVE_RULES)) {
                if (!rawRule.enabled) continue
                val sanitized = rawRule.sanitized()
                if (sanitized.validate() != null) continue
                val upperPattern = normalizePattern(sanitized)
                val compiled =
                    CompiledRule(
                        rule = sanitized,
                        normalizedPattern = upperPattern,
                        lowerDebitKeywords = sanitized.debitKeywords.map { it.lowercase(Locale.ENGLISH) },
                        lowerCreditKeywords = sanitized.creditKeywords.map { it.lowercase(Locale.ENGLISH) },
                        lowerCustomCurrencyTokens = sanitized.customCurrencyTokens.map { it.lowercase(Locale.ENGLISH) },
                    )
                all.add(compiled)
                signatures.add(compiled.toCanonicalSignature())
                when (sanitized.senderMatchMode) {
                    CustomSmsSenderMatchMode.EXACT ->
                        exact.getOrPut(upperPattern) { ArrayList(2) }.add(compiled)
                    CustomSmsSenderMatchMode.PRINCIPAL_CODE ->
                        principal.getOrPut(upperPattern) { ArrayList(2) }.add(compiled)
                    CustomSmsSenderMatchMode.SUBSTRING,
                    CustomSmsSenderMatchMode.WILDCARD_GLOB,
                    -> scan.add(compiled)
                }
            }
            if (all.isEmpty()) return EMPTY
            return CompiledCustomSmsRuleIndex(
                exactRules = exact,
                principalRules = principal,
                scanRules = scan,
                allRules = all,
                canonicalSignature = signatures,
            )
        }

        private fun normalizePattern(sanitized: CustomSmsParserRule): String =
            if (sanitized.senderMatchMode == CustomSmsSenderMatchMode.WILDCARD_GLOB) {
                CustomSmsSenderMatcher.collapseConsecutiveWildcards(
                    sanitized.senderPattern.uppercase(Locale.ENGLISH),
                )
            } else {
                sanitized.senderPattern.uppercase(Locale.ENGLISH)
            }
    }
}

internal data class CustomRuleExtractionOutcome(
    val transaction: FinancialTransaction,
    val ruleId: String,
)

/**
 * Evaluates compiled user-defined custom SMS rules as a deterministic fallback when built-in
 * extraction returns `null`.
 *
 * Non-overridable safety guards:
 * - Never runs on TRAI `-P` promotional headers.
 * - Never runs on OTP messages (`OtpCodeExtractor`).
 * - Never runs on failed/declined transaction alerts (`FailedTransactionGuardPolicy`).
 * - Always enforces strict 4-digit `last4` masking via `AccountMaskValidator`.
 */
internal object CustomSmsParserRuleEngine {
    private const val CUSTOM_RULE_CONFIDENCE: Float = 0.90f
    private const val UNKNOWN_LAST4: String = "0000"

    @Suppress("LongParameterList", "ReturnCount")
    fun extractFallback(
        sms: PassbookSmsRecord,
        header: TraiSenderHeader,
        trimmedBody: String,
        lowerBody: String,
        compiledRules: CompiledCustomSmsRuleIndex,
        extractor: IndianFinancialSmsExtractor,
        rulePack: CompiledRulePack,
    ): CustomRuleExtractionOutcome? {
        if (compiledRules.isEmpty) return null
        if (header.isPromotional) return null
        if (trimmedBody.isEmpty()) return null

        // Non-overridable safety guards: OTP rejection and failed-transaction guard
        if (extractor.isPureOtpForCustomRule(trimmedBody, lowerBody)) return null
        val failedVerdict = FailedTransactionGuardPolicy.evaluateLower(lowerBody, rulePack)
        if (failedVerdict.shouldBlockAsFailed) return null

        val matched =
            compiledRules.findFirstMatchingRule(
                rawSender = sms.senderAddress,
                principalCode = header.principalCode,
            ) ?: return null

        val direction = resolveDirection(lowerBody, matched) ?: return null
        val candidates = NumericCandidateScanner.scan(trimmedBody, matched.lowerCustomCurrencyTokens)
        if (candidates.isEmpty()) return null

        val selectedCandidate = selectAmountCandidate(candidates, matched.rule.amountTokenIndex) ?: return null
        if (selectedCandidate.parsedMinorUnits <= 0L) return null

        val txn =
            buildTransactionFromCandidate(
                sms = sms,
                header = header,
                trimmedBody = trimmedBody,
                lowerBody = lowerBody,
                accountKindOverride = matched.rule.accountKind,
                direction = direction,
                selectedCandidate = selectedCandidate,
                extractor = extractor,
            )
        return CustomRuleExtractionOutcome(transaction = txn, ruleId = matched.rule.ruleId)
    }

    @Suppress("LongParameterList")
    private fun buildTransactionFromCandidate(
        sms: PassbookSmsRecord,
        header: TraiSenderHeader,
        trimmedBody: String,
        lowerBody: String,
        accountKindOverride: AccountKind?,
        direction: TransactionDirection,
        selectedCandidate: DetectedNumericCandidate,
        extractor: IndianFinancialSmsExtractor,
    ): FinancialTransaction {
        val currencyCode = selectedCandidate.currencyCode ?: FinancialTransaction.DEFAULT_CURRENCY_CODE
        val accountKind = accountKindOverride ?: inferAccountKind(lowerBody)
        val institution =
            IndianInstitutionResolver.resolveInstitution(
                header = header,
                lower = lowerBody,
                kind = accountKind,
                isRuPay = lowerBody.contains("rupay"),
            )
        val rawLast4 = extractor.extractPrimaryLast4ForCustomRule(lowerBody, accountKind)
        val safeLast4 =
            rawLast4?.let { AccountMaskValidator.requireMaskedLast4(AccountMaskValidator.extractSafeLast4(it)) }
                ?: UNKNOWN_LAST4
        val accountId = buildAccountId(institution, accountKind, safeLast4)
        val rawMerchant = extractMerchantLabel(trimmedBody, lowerBody, institution, header.principalCode)
        val safeMerchantRaw = AccountMaskValidator.redactAccountRuns(rawMerchant)
        val rrn = ReferenceCodeExtractor.extractTwelveDigitRrnFromLower(lowerBody)
        return FinancialTransaction(
            id = "txn_${sms.smsId}",
            sourceSmsId = sms.smsId,
            accountId = accountId,
            institution = institution,
            accountKind = accountKind,
            last4 = safeLast4,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            rrn = rrn,
            merchantRaw = safeMerchantRaw,
            merchantNormalized = MerchantNormalizer.normalize(safeMerchantRaw),
            merchantDisplayName = MerchantNormalizer.toDisplayTitle(safeMerchantRaw),
            amountPaise = selectedCandidate.parsedMinorUnits,
            occurredAtEpochMillis = sms.timestampEpochMillis,
            paymentRail = resolvePaymentRail(accountKind, lowerBody, rrn),
            direction = direction,
            confidence = CUSTOM_RULE_CONFIDENCE,
            currencyCode = currencyCode,
        )
    }

    private fun resolvePaymentRail(
        accountKind: AccountKind,
        lowerBody: String,
        rrn: String?,
    ): PaymentRail =
        when {
            accountKind == AccountKind.WALLET -> PaymentRail.WALLET
            accountKind.isCreditCard -> PaymentRail.CARD
            lowerBody.contains("upi") || rrn != null -> PaymentRail.UPI
            lowerBody.contains("imps") -> PaymentRail.IMPS
            lowerBody.contains("neft") -> PaymentRail.NEFT
            else -> PaymentRail.CARD
        }

    private fun resolveDirection(
        lowerBody: String,
        compiled: CompiledCustomSmsRuleIndex.CompiledRule,
    ): TransactionDirection? {
        val matchesDebit = compiled.lowerDebitKeywords.any { keyword -> matchesKeyword(lowerBody, keyword) }
        val matchesCredit = compiled.lowerCreditKeywords.any { keyword -> matchesKeyword(lowerBody, keyword) }
        return when {
            matchesDebit -> TransactionDirection.DEBIT
            matchesCredit -> TransactionDirection.CREDIT
            else -> null
        }
    }

    private fun matchesKeyword(
        lowerBody: String,
        keyword: String,
    ): Boolean {
        if (keyword.isEmpty()) return false
        return if (keyword.all { it in 'a'..'z' || it in '0'..'9' }) {
            SmsFastTextScanners.containsAsciiWord(lowerBody, keyword)
        } else {
            lowerBody.contains(keyword)
        }
    }

    private fun selectAmountCandidate(
        candidates: List<DetectedNumericCandidate>,
        amountTokenIndex: Int?,
    ): DetectedNumericCandidate? {
        if (amountTokenIndex != null) {
            return candidates.getOrNull(amountTokenIndex)
        }
        return candidates.firstOrNull { it.currencyToken != null } ?: candidates.firstOrNull()
    }

    private fun inferAccountKind(lowerBody: String): AccountKind =
        when {
            lowerBody.contains("rupay") && lowerBody.contains("card") -> AccountKind.RUPAY_CREDIT_CARD
            lowerBody.contains("credit card") -> AccountKind.CREDIT_CARD
            lowerBody.contains("wallet") -> AccountKind.WALLET
            else -> AccountKind.BANK_ACCOUNT
        }

    private fun extractMerchantLabel(
        trimmedBody: String,
        lowerBody: String,
        institution: String,
        principalCode: String,
    ): String {
        for (marker in MERCHANT_PREPOSITIONS) {
            val idx = lowerBody.indexOf(marker)
            if (idx >= 0) {
                val start = idx + marker.length
                val slice = trimmedBody.substring(start).trim()
                val stopIdx = slice.indexOfFirst { it == '.' || it == ',' || it == ';' || it == '\n' }
                val raw = (if (stopIdx > 0) slice.substring(0, stopIdx) else slice).trim().take(48)
                if (raw.length >= 2 && raw.any(Char::isLetter)) {
                    return raw
                }
            }
        }
        return institution.ifBlank { principalCode.ifBlank { "Custom Alert" } }
    }

    private fun buildAccountId(
        institution: String,
        kind: AccountKind,
        last4: String,
    ): String {
        val slug =
            institution
                .lowercase(Locale.ENGLISH)
                .replace(NON_ALNUM_REGEX, "_")
                .trim('_')
                .ifBlank { "bank" }
        return "${slug}_${kind.name.lowercase(Locale.ENGLISH)}_$last4"
    }

    private val MERCHANT_PREPOSITIONS = arrayOf(" at ", " to ", " towards ", " from ", " via ")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
}
