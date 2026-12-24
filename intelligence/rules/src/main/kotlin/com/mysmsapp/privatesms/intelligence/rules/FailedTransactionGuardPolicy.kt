package com.mysmsapp.privatesms.intelligence.rules

/**
 * Outcome of evaluating whether an SMS should be blocked as a failed transaction or failed refund
 * versus allowed through as a completed refund, reversal, or account credit.
 */
enum class FailedTransactionGuardVerdict(
    val shouldBlockAsFailed: Boolean,
    val isReversalAfterFailure: Boolean,
) {
    /** No failure phrase (`failed`, `declined`, `unsuccessful`, `rejected`, `timed out`, etc.) was found. */
    NO_FAILURE_SIGNAL(
        shouldBlockAsFailed = false,
        isReversalAfterFailure = false,
    ),

    /**
     * A failure phrase appears (typically describing the original failed/declined payment),
     * but the SMS asserts a completed refund, reversal, or account credit and does not negate
     * the refund/reversal/credit itself.
     */
    COMPLETED_REFUND_OR_REVERSAL_CREDIT(
        shouldBlockAsFailed = false,
        isReversalAfterFailure = true,
    ),

    /**
     * The SMS describes a failed/declined/unsuccessful/rejected/timed-out transaction attempt,
     * a future-tense promise of a refund, or an explicitly failed refund/reversal notice.
     */
    FAILED_TRANSACTION_OR_REFUND(
        shouldBlockAsFailed = true,
        isReversalAfterFailure = false,
    ),
}

/**
 * Shared deterministic failed-transaction vs. completed refund/reversal guard used by both
 * [JointSmsScorer] and `:intelligence:extractors` (`IndianFinancialSmsExtractor`) so both layers
 * stay in lockstep on failure keywords and completed reversal credits.
 */
object FailedTransactionGuardPolicy {
    private const val COMPLETED_VERB_GUARD =
        "(?<!\\bwill\\sbe\\s)(?<!\\bshall\\sbe\\s)(?<!\\bmay\\sbe\\s)(?<!\\bmight\\sbe\\s)" +
            "(?<!\\bwould\\sbe\\s)(?<!\\bcould\\sbe\\s)(?<!\\bshould\\sbe\\s)(?<!\\bto\\sbe\\s)" +
            "(?<!\\bnot\\sbe\\s)(?<!\\bnot\\s)"

    private const val FAILURE_TERMS =
        "(?:failed|declined|unsuccessful|could\\s+not\\s+be\\s+processed|not\\s+processed|rejected|timed\\s+out)"

    const val DEFAULT_COMPLETED_REFUND_REVERSAL_CREDIT_PATTERN: String =
        "(?:$COMPLETED_VERB_GUARD\\b(?:credited|refunded|(?:auto-?)?reversed|deposited)\\b|" +
            "\\b(?:auto-?)?(?:refund|reversal)\\b[^\\n]{0,60}\\b(?:completed|successful|successfully)\\b|" +
            "\\b(?:auto-?)?(?:refund|reversal)\\b[^\\n]{0,60}$COMPLETED_VERB_GUARD\\bprocessed\\b)"

    const val DEFAULT_NEGATED_REFUND_REVERSAL_PATTERN: String =
        "(?:\\b(?:failed|declined|unsuccessful|rejected)\\s+(?:auto-?)?(?:refund|reversal|credit)\\b|" +
            "\\b(?:failed|unable)\\s+to\\s+(?:auto-?)?(?:refund|reverse|credit)\\b|" +
            "\\b(?:could\\s+not\\s+be|cannot\\s+be|can\\s+not\\s+be|was\\s+not|is\\s+not|has\\s+not\\s+been|not)\\s+" +
            "(?:auto-?)?(?:refunded|reversed|credited)\\b|" +
            "\\b(?:auto-?)?(?:refund|reversal)(?:\\s+(?:request|credit|amount|txn|transaction))?" +
            "(?:\\s+of\\s+(?:rs\\.?|inr|₹)\\s*[\\d,]+(?:\\.\\d+)?)?" +
            "(?:\\s+(?:from|to|in|into|on)\\s+[^\\n.,;]{1,35}){0,2}\\s+" +
            "(?:has\\s+|was\\s+|is\\s+|has\\s+been\\s+)?$FAILURE_TERMS\\b|" +
            "\\bcredit(?:\\s+(?:of\\s+(?:rs\\.?|inr|₹)\\s*[\\d,]+(?:\\.\\d+)?|request|amount))?" +
            "(?:\\s+(?:to|in|into|on)\\s+[^\\n.,;]{1,35}){0,1}\\s+" +
            "(?:has\\s+|was\\s+|is\\s+|has\\s+been\\s+)?$FAILURE_TERMS\\b)"

    private val COMPLETED_REFUND_OR_REVERSAL_SIGNAL_PATTERN: String =
        "(?:$COMPLETED_VERB_GUARD\\b(?:refunded|(?:auto-?)?reversed)\\b|" +
            "$COMPLETED_VERB_GUARD\\bcredited\\s+back\\b|" +
            "\\b(?:refund|(?:auto-?)?reversal)\\s+of\\s+(?:rs\\.?|inr|₹)\\s*[\\d,]+(?:\\.\\d+)?\\b|" +
            "\\b(?:as|for|towards)\\s+(?:a\\s+|an\\s+)?(?:refund|(?:auto-?)?reversal)\\b)"

    private val completedRefundOrReversalSignalRegex: Regex =
        Regex(COMPLETED_REFUND_OR_REVERSAL_SIGNAL_PATTERN, RegexOption.IGNORE_CASE)

    private val completedRefundOrReversalSignalMatcher: CompiledPatternMatcher =
        CompiledPatternMatcher.compile(
            COMPLETED_REFUND_OR_REVERSAL_SIGNAL_PATTERN,
            completedRefundOrReversalSignalRegex,
        )

    /**
     * Evaluates a pre-lowercased SMS body against the shared failed-vs-reversal policy.
     */
    fun evaluateLower(
        lowerBody: String,
        rulePack: CompiledRulePack = RulePackLoader.loadDefault(),
    ): FailedTransactionGuardVerdict {
        if (!rulePack.failedTxnMatcher.matchesLower(lowerBody)) {
            val mayHaveNegatedRefundOrCredit =
                (lowerBody.contains("not ") || lowerBody.contains("unable ")) &&
                    (
                        lowerBody.contains("refund") ||
                            lowerBody.contains("revers") ||
                            lowerBody.contains("credit")
                    )
            return if (mayHaveNegatedRefundOrCredit &&
                rulePack.negatedRefundReversalMatcher.matchesLower(lowerBody)
            ) {
                FailedTransactionGuardVerdict.FAILED_TRANSACTION_OR_REFUND
            } else {
                FailedTransactionGuardVerdict.NO_FAILURE_SIGNAL
            }
        }
        if (rulePack.negatedRefundReversalMatcher.matchesLower(lowerBody)) {
            return FailedTransactionGuardVerdict.FAILED_TRANSACTION_OR_REFUND
        }
        return if (rulePack.completedRefundReversalCreditMatcher.matchesLower(lowerBody)) {
            FailedTransactionGuardVerdict.COMPLETED_REFUND_OR_REVERSAL_CREDIT
        } else {
            FailedTransactionGuardVerdict.FAILED_TRANSACTION_OR_REFUND
        }
    }

    /**
     * Returns true when [lowerBody] asserts a completed refund or reversal (excluding negated or
     * future-tense promises). Used by extractors to give completed refund/reversal signals
     * precedence over incidental debit verbs (`debited`, `paid`, `purchase`, etc.) without
     * affecting normal debit alerts that merely mention a recipient being credited.
     */
    fun hasCompletedRefundOrReversalSignal(
        lowerBody: String,
        rulePack: CompiledRulePack = RulePackLoader.loadDefault(),
    ): Boolean {
        if (!lowerBody.contains("refund") &&
            !lowerBody.contains("revers") &&
            !lowerBody.contains("credited back")
        ) {
            return false
        }
        if (rulePack.negatedRefundReversalMatcher.matchesLower(lowerBody)) {
            return false
        }
        return completedRefundOrReversalSignalMatcher.matchesLower(lowerBody)
    }
}
