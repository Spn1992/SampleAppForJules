package com.mysmsapp.privatesms.core.model

import java.util.Locale

/**
 * Account / liability bucket in the Settled RRN Passbook ledger (`SPEC.md` Sections 4.6 & 6).
 */
enum class SettledAccountKind {
    BANK_ACCOUNT,
    RUPAY_CREDIT_CARD,
    WALLET,
}

/**
 * Settled reference type proving money actually moved (`UPI Ref No`, `RRN`, `UTR`, or `Txn ID`).
 */
enum class SettledReferenceKind(val displayPrefix: String) {
    RRN("RRN"),
    UPI_REF("RRN"),
    UTR("UTR"),
    TXN_ID("Txn"),
}

/**
 * Ledger classification for settled financial records.
 * Notice: Mandate caps and 24-hour pre-debit notices are dropped at extraction time
 * and NEVER create `SettledFinancialTransaction` rows.
 */
enum class SettledLedgerClassification(
    val displayLabel: String,
    val countsTowardConfirmedSpend: Boolean,
) {
    /** Confirmed settled bank or prepaid wallet expense. */
    SETTLED_EXPENSE(
        displayLabel = "Settled Expense",
        countsTowardConfirmedSpend = true,
    ),

    /** Confirmed purchase via RuPay Credit Card on UPI (tracked under card liability, bank balance unchanged). */
    RUPAY_CARD_SPEND(
        displayLabel = "RuPay Credit UPI",
        countsTowardConfirmedSpend = true,
    ),

    /** Confirmed neutral self-transfer (credit card bill repayment or bank-to-wallet load). */
    SELF_TRANSFER(
        displayLabel = "Self-Transfer",
        countsTowardConfirmedSpend = false,
    ),

    /** Credit card repayment receipt updating card available limit with zero spend impact. */
    CARD_REPAYMENT_RECEIPT(
        displayLabel = "Card Repayment Receipt",
        countsTowardConfirmedSpend = false,
    ),
}

enum class PassbookReviewStatus {
    CONFIRMED,
    NEEDS_REVIEW,
}

enum class PassbookReviewCandidateKind {
    NONE,
    TRANSFER_VPA,
    RUPAY_CARD_LINK,
}

enum class PassbookTagRuleMatchType {
    VPA,
    CARD_LAST4,
}

enum class PassbookTagRuleAction {
    MARK_AS_TRANSFER,
    LINK_RUPAY_CARD,
    KEEP_AS_EXPENSE,
}

/**
 * Privacy & security guardrail enforcing `SPEC.md` Sections 4.6 & 5:
 * Never persist full account numbers or card numbers — retain strictly 4-digit `last4` masks
 * and normalized, PAN-scrubbed VPA handles.
 */
object SettledMaskGuard {
    private val EXACT_FOUR_DIGITS = Regex("^\\d{4}$")
    private val LONG_DIGIT_RUN = Regex("\\d{6,19}")
    private val SETTLED_REF_PREFIX = Regex(
        "(?:upi\\s*ref(?:\\s*no\\.?)?|rrn|utr|txn(?:\\s*id)?|ref(?:\\s*no\\.?)?)\\s*[:#-]?\\s*$",
        RegexOption.IGNORE_CASE,
    )

    fun extractSafeLast4(rawToken: String): String {
        val digits = rawToken.filter { it.isDigit() }
        require(digits.length >= 4) {
            "Account or card token must contain at least 4 digits"
        }
        return digits.takeLast(4)
    }

    fun requireMaskedLast4(last4: String): String {
        require(EXACT_FOUR_DIGITS.matches(last4)) {
            "Security violation: persisted last4 must be strictly 4 digits (got length=${last4.length})"
        }
        return last4
    }

    /**
     * Normalizes a VPA handle to lowercase `local@psp` and scrubs any embedded 6-19 digit
     * card/account number run inside the VPA local-part to `xx<last4>` so full PANs in issuer VPAs
     * (such as `ccpay.4321876509879012@icici`) are never stored in SQLCipher.
     */
    fun normalizeVpaHandle(rawVpa: String): String {
        val cleaned = rawVpa.trim()
            .trimEnd('.', ',', ';', ')', ':')
            .lowercase(Locale.ROOT)
        require(cleaned.contains("@")) {
            "Invalid VPA handle: must contain '@'"
        }
        val localPart = cleaned.substringBefore("@")
        val handleDomain = cleaned.substringAfter("@")
        require(localPart.isNotBlank() && handleDomain.isNotBlank()) {
            "Invalid VPA handle structure"
        }
        val maskedLocal = LONG_DIGIT_RUN.replace(localPart) { match ->
            "xx" + match.value.takeLast(4)
        }
        return "$maskedLocal@$handleDomain"
    }

    /**
     * Redacts any 6-19 digit account or card runs in free-text display strings while preserving
     * explicit settled RRN / UTR / Txn IDs.
     */
    fun redactAccountRuns(input: String): String =
        LONG_DIGIT_RUN.replace(input) { match ->
            val prefix = input.substring(0, match.range.first)
            if (SETTLED_REF_PREFIX.containsMatchIn(prefix)) {
                match.value
            } else {
                "··" + match.value.takeLast(4)
            }
        }
}

/**
 * Reusable user confirmation rule persisted in SQLCipher (`SPEC.md` Section 4.2 & Requirement 6).
 */
data class PassbookTagRule(
    val ruleKey: String,
    val matchType: PassbookTagRuleMatchType,
    val normalizedPattern: String,
    val action: PassbookTagRuleAction,
    val targetInstitutionLabel: String? = null,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
) {
    init {
        when (matchType) {
            PassbookTagRuleMatchType.CARD_LAST4 -> {
                SettledMaskGuard.requireMaskedLast4(normalizedPattern)
            }
            PassbookTagRuleMatchType.VPA -> {
                require(normalizedPattern == SettledMaskGuard.normalizeVpaHandle(normalizedPattern)) {
                    "VPA rule pattern must be normalized and PAN-masked"
                }
            }
        }
    }

    companion object {
        fun vpaRuleKey(rawOrNormalizedVpa: String): String =
            "vpa:${SettledMaskGuard.normalizeVpaHandle(rawOrNormalizedVpa)}"

        fun cardLast4RuleKey(last4: String): String =
            "last4:${SettledMaskGuard.requireMaskedLast4(last4)}"

        fun createVpaRule(
            vpaHandle: String,
            action: PassbookTagRuleAction,
            targetInstitutionLabel: String? = null,
            nowEpochMillis: Long,
        ): PassbookTagRule {
            val normalized = SettledMaskGuard.normalizeVpaHandle(vpaHandle)
            return PassbookTagRule(
                ruleKey = "vpa:$normalized",
                matchType = PassbookTagRuleMatchType.VPA,
                normalizedPattern = normalized,
                action = action,
                targetInstitutionLabel = targetInstitutionLabel,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )
        }

        fun createCardLast4Rule(
            last4: String,
            action: PassbookTagRuleAction,
            targetInstitutionLabel: String? = null,
            nowEpochMillis: Long,
        ): PassbookTagRule {
            val safeLast4 = SettledMaskGuard.requireMaskedLast4(last4)
            return PassbookTagRule(
                ruleKey = "last4:$safeLast4",
                matchType = PassbookTagRuleMatchType.CARD_LAST4,
                normalizedPattern = safeLast4,
                action = action,
                targetInstitutionLabel = targetInstitutionLabel,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )
        }
    }
}

/**
 * Account or card snapshot carrying strictly masked `last4` and last-SMS timestamp for
 * `"as per last SMS on <date>"` disclosures (`SPEC.md` Section 4.6).
 */
data class SettledAccountSnapshot(
    val accountId: String,
    val institution: String,
    val displayName: String,
    val accountKind: SettledAccountKind,
    val last4: String,
    val reportedBalancePaise: Long?,
    val availableCreditLimitPaise: Long?,
    val cycleCardSpendPaise: Long = 0L,
    val lastSmsEpochMillis: Long,
    val lastSmsId: String,
) {
    init {
        SettledMaskGuard.requireMaskedLast4(last4)
    }
}

/**
 * Settled financial transaction extracted from a verified past-tense SMS with a settled RRN / Txn ID.
 */
data class SettledFinancialTransaction(
    val id: String,
    val sourceSmsId: String,
    val pairedSourceSmsId: String? = null,
    val accountId: String,
    val institution: String,
    val accountKind: SettledAccountKind,
    val last4: String,
    val counterpartyLast4: String? = null,
    val vpaHandle: String? = null,
    val merchantDisplayName: String,
    val merchantNormalized: String,
    val amountPaise: Long,
    val settledReferenceId: String,
    val settledReferenceKind: SettledReferenceKind,
    val classification: SettledLedgerClassification,
    val reviewStatus: PassbookReviewStatus,
    val reviewCandidateKind: PassbookReviewCandidateKind = PassbookReviewCandidateKind.NONE,
    val appliedRuleKey: String? = null,
    val reportedBalanceAfterPaise: Long? = null,
    val availableLimitAfterPaise: Long? = null,
    val occurredAtEpochMillis: Long,
) {
    init {
        SettledMaskGuard.requireMaskedLast4(last4)
        counterpartyLast4?.let { SettledMaskGuard.requireMaskedLast4(it) }
        vpaHandle?.let {
            require(it == SettledMaskGuard.normalizeVpaHandle(it)) {
                "Transaction VPA handle must be normalized and PAN-masked"
            }
        }
        require(settledReferenceId.isNotBlank()) {
            "SettledFinancialTransaction requires a non-blank settled reference ID (RRN or Txn ID)"
        }
    }

    /**
     * Counts toward monthly net spend if confirmed as an expense/card spend, OR while awaiting
     * user transfer/card confirmation in `NEEDS_REVIEW` (so confirming "Mark as Transfer"
     * removes candidate self-transfer amounts from spend).
     */
    val countsTowardMonthlySpend: Boolean
        get() = when {
            classification == SettledLedgerClassification.CARD_REPAYMENT_RECEIPT -> false
            reviewStatus == PassbookReviewStatus.NEEDS_REVIEW -> true
            else -> classification.countsTowardConfirmedSpend
        }

    val formattedReferenceLabel: String
        get() = "${settledReferenceKind.displayPrefix} $settledReferenceId"
}

/**
 * Complete Passbook view summary derived deterministically from SMS + saved SQLCipher rules.
 */
data class SettledPassbookSummary(
    val monthLabel: String,
    val netSpendPaise: Long,
    val confirmedExpenseCount: Int,
    val excludedTransferPaise: Long,
    val ignoredPreDebitAndMandateCount: Int,
    val droppedMandateSmsIds: List<String>,
    val accounts: List<SettledAccountSnapshot>,
    val needsReviewItems: List<SettledFinancialTransaction>,
    val confirmedTransactions: List<SettledFinancialTransaction>,
    val allLedgerRows: List<SettledFinancialTransaction>,
)
