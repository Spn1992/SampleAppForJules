package com.mysmsapp.privatesms.core.model

/**
 * Match strategy for user-defined custom SMS sender rules.
 *
 * Strictly linear-time, bounded matching only; arbitrary user regular expressions are forbidden.
 */
enum class CustomSmsSenderMatchMode {
    EXACT,
    PRINCIPAL_CODE,
    SUBSTRING,
    WILDCARD_GLOB,
}

/**
 * Validation errors returned when authoring or saving a [CustomSmsParserRule].
 */
enum class CustomSmsParserRuleValidationError {
    EMPTY_SENDER_PATTERN,
    SENDER_PATTERN_TOO_LONG,
    INVALID_SENDER_PATTERN_CONTROL_CHARS,
    WILDCARD_ONLY_PATTERN,
    TOO_MANY_KEYWORDS,
    KEYWORD_TOO_LONG,
    TOO_MANY_CURRENCY_TOKENS,
    CURRENCY_TOKEN_TOO_LONG,
    INVALID_AMOUNT_TOKEN_INDEX,
    NO_DIRECTION_KEYWORDS,
}

/**
 * Encrypted, on-device user-defined custom SMS extraction rule stored in SQLCipher Room.
 */
data class CustomSmsParserRule(
    val ruleId: String,
    val senderPattern: String,
    val senderMatchMode: CustomSmsSenderMatchMode = CustomSmsSenderMatchMode.WILDCARD_GLOB,
    val debitKeywords: List<String> = emptyList(),
    val creditKeywords: List<String> = emptyList(),
    val customCurrencyTokens: List<String> = emptyList(),
    val amountTokenIndex: Int? = null,
    val accountKind: AccountKind? = null,
    val enabled: Boolean = true,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = 0L,
) {
    fun validate(): CustomSmsParserRuleValidationError? =
        validateSenderPattern()
            ?: validateDirectionKeywords()
            ?: validateCurrencyAndAmount()

    private fun validateSenderPattern(): CustomSmsParserRuleValidationError? {
        val cleanedPattern = senderPattern.trim()
        return when {
            cleanedPattern.isEmpty() -> CustomSmsParserRuleValidationError.EMPTY_SENDER_PATTERN
            cleanedPattern.length > MAX_SENDER_PATTERN_LENGTH ->
                CustomSmsParserRuleValidationError.SENDER_PATTERN_TOO_LONG
            cleanedPattern.any { it.isISOControl() } ->
                CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS
            senderMatchMode == CustomSmsSenderMatchMode.WILDCARD_GLOB && cleanedPattern.all { it == '*' } ->
                CustomSmsParserRuleValidationError.WILDCARD_ONLY_PATTERN
            else -> null
        }
    }

    private fun validateDirectionKeywords(): CustomSmsParserRuleValidationError? {
        val cleanDebit = debitKeywords.map { it.trim() }.filter { it.isNotEmpty() }
        val cleanCredit = creditKeywords.map { it.trim() }.filter { it.isNotEmpty() }
        val hasInvalidKeyword = (cleanDebit + cleanCredit).any(::isInvalidKeyword)
        return when {
            cleanDebit.isEmpty() && cleanCredit.isEmpty() ->
                CustomSmsParserRuleValidationError.NO_DIRECTION_KEYWORDS
            cleanDebit.size > MAX_KEYWORDS_PER_DIRECTION || cleanCredit.size > MAX_KEYWORDS_PER_DIRECTION ->
                CustomSmsParserRuleValidationError.TOO_MANY_KEYWORDS
            hasInvalidKeyword -> CustomSmsParserRuleValidationError.KEYWORD_TOO_LONG
            else -> null
        }
    }

    private fun validateCurrencyAndAmount(): CustomSmsParserRuleValidationError? {
        val cleanCurrency = customCurrencyTokens.map { it.trim() }.filter { it.isNotEmpty() }
        return when {
            cleanCurrency.size > MAX_CURRENCY_TOKENS ->
                CustomSmsParserRuleValidationError.TOO_MANY_CURRENCY_TOKENS
            cleanCurrency.any { it.length > MAX_CURRENCY_TOKEN_LENGTH || it.any(Char::isISOControl) } ->
                CustomSmsParserRuleValidationError.CURRENCY_TOKEN_TOO_LONG
            amountTokenIndex != null && amountTokenIndex !in 0..MAX_AMOUNT_TOKEN_INDEX ->
                CustomSmsParserRuleValidationError.INVALID_AMOUNT_TOKEN_INDEX
            else -> null
        }
    }

    private fun isInvalidKeyword(keyword: String): Boolean = keyword.length > MAX_KEYWORD_LENGTH || keyword.any(Char::isISOControl)

    fun sanitized(): CustomSmsParserRule =
        copy(
            senderPattern = senderPattern.trim().take(MAX_SENDER_PATTERN_LENGTH),
            debitKeywords =
                debitKeywords
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it.none(Char::isISOControl) }
                    .distinctBy { it.lowercase() }
                    .take(MAX_KEYWORDS_PER_DIRECTION)
                    .map { it.take(MAX_KEYWORD_LENGTH) },
            creditKeywords =
                creditKeywords
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it.none(Char::isISOControl) }
                    .distinctBy { it.lowercase() }
                    .take(MAX_KEYWORDS_PER_DIRECTION)
                    .map { it.take(MAX_KEYWORD_LENGTH) },
            customCurrencyTokens =
                customCurrencyTokens
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it.none(Char::isISOControl) }
                    .distinctBy { it.lowercase() }
                    .take(MAX_CURRENCY_TOKENS)
                    .map { it.take(MAX_CURRENCY_TOKEN_LENGTH) },
            amountTokenIndex = amountTokenIndex?.takeIf { it in 0..MAX_AMOUNT_TOKEN_INDEX },
        )

    companion object {
        const val MAX_SENDER_PATTERN_LENGTH: Int = 64
        const val MAX_KEYWORDS_PER_DIRECTION: Int = 16
        const val MAX_KEYWORD_LENGTH: Int = 32
        const val MAX_CURRENCY_TOKENS: Int = 8
        const val MAX_CURRENCY_TOKEN_LENGTH: Int = 8
        const val MAX_AMOUNT_TOKEN_INDEX: Int = 15
        const val MAX_ACTIVE_RULES: Int = 100
    }
}

/**
 * Typed reason explaining why an SMS was not captured by the built-in financial extraction pipeline.
 */
enum class SmsExtractionRejectionReason {
    EMPTY_BODY,
    TRAI_PROMOTIONAL_SUFFIX,
    PHISHING_FLAGGED,
    SCORER_EXCLUDED_PROMO_OR_SPAM,
    MISSING_CURRENCY_TOKEN,
    OTP_CHALLENGE,
    PROMOTIONAL_COPY,
    FAILED_TRANSACTION_GUARD,
    MISSING_DEBIT_OR_CREDIT_VERB,
    MISSING_PRIMARY_AMOUNT,
}

/**
 * A numeric token candidate detected in an SMS body for diagnostic inspection and
 * multi-number amount-position selection.
 */
data class DetectedNumericCandidate(
    val index: Int,
    val rawText: String,
    val currencyToken: String? = null,
    val currencyCode: String? = null,
    val startIndex: Int,
    val endExclusive: Int,
    val parsedMinorUnits: Long,
)

/**
 * Indicates which extractor stage produced a [FinancialTransaction].
 */
enum class ExtractionMatchSource {
    BUILT_IN,
    CUSTOM_RULE,
    NONE,
}

/**
 * Structured diagnostic result for offline SMS parser inspection and uncaptured sender triage.
 */
data class SmsExtractionDiagnostic(
    val transaction: FinancialTransaction?,
    val rejectionReason: SmsExtractionRejectionReason?,
    val matchSource: ExtractionMatchSource,
    val matchedCustomRuleId: String? = null,
    val numericCandidates: List<DetectedNumericCandidate> = emptyList(),
    val traiPrincipalCode: String = "",
    val traiCategorySuffix: Char? = null,
    val isPhishingFlagged: Boolean = false,
    val scorerCategory: SmsCategory? = null,
    val scorerWinningRuleId: String? = null,
) {
    val isCaptured: Boolean get() = transaction != null
}

/**
 * Aggregated group of recent unparsed financial-like local SMS messages from a single sender,
 * surfaced in Passbook's "Senders seen but not captured" review list.
 */
data class UncapturedSenderGroup(
    val senderKey: String,
    val displaySender: String,
    val principalCode: String,
    val messageCount: Int,
    val latestTimestampEpochMillis: Long,
    val sampleSms: PassbookSmsRecord,
    val sampleDiagnostic: SmsExtractionDiagnostic,
)
