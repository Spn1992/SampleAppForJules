package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class SmsCategory(
    val displayName: String,
    val silentByDefault: Boolean
) {
    TRANSACTIONS(displayName = "Transactions", silentByDefault = false),
    PROMOTIONS(displayName = "Promotions", silentByDefault = true),
    PERSONAL(displayName = "Personal", silentByDefault = false),
    CUSTOM_FOLDER(displayName = "Custom folder", silentByDefault = false),
    SPAM(displayName = "Spam", silentByDefault = true),
    GENERAL(displayName = "General", silentByDefault = false)
}

@Serializable
enum class MessageLabel(val displayName: String) {
    BANKING("Banking"),
    FINANCIAL_TRANSACTION("Financial Transaction"),
    DEBIT("Debit"),
    CREDIT("Credit"),
    REFUND("Refund"),
    BALANCE_UPDATE("Balance"),
    OTP("OTP"),
    BILL("Bill"),
    TRAVEL("Travel"),
    SHOPPING("Shopping"),
    DELIVERY("Delivery"),
    APPOINTMENT("Appointment"),
    GOVERNMENT("Government"),
    LOAN("Loan"),
    MARKETING("Marketing"),
    OFFER("Offer"),
    MANDATE("Mandate"),
    SECURITY_ALERT("Security")
}

@Serializable
enum class TraiSuffix(
    val suffixToken: String,
    val subtitle: String
) {
    P(suffixToken = "-P", subtitle = "Promotional (-P)"),
    S(suffixToken = "-S", subtitle = "Service (-S)"),
    T(suffixToken = "-T", subtitle = "Transactional (-T)"),
    G(suffixToken = "-G", subtitle = "Government (-G)"),
    NONE(suffixToken = "", subtitle = "Standard Sender")
}

@Serializable
enum class SenderKind {
    DLT_HEADER,
    PROMO_NUMERIC_140,
    SHORT_CODE,
    PERSONAL_NUMBER,
    UNKNOWN
}

@Serializable
data class TraiHeaderInfo(
    val rawSender: String,
    val normalizedSender: String,
    val operatorCirclePrefix: String? = null,
    val principalEntityCode: String? = null,
    val suffix: TraiSuffix,
    val senderKind: SenderKind,
    val displaySubtitle: String = suffix.subtitle
)

@Serializable
enum class VerifiedAnchorType(
    val displayName: String,
    val isPassbookLedgerAnchor: Boolean,
    val isProtectedFromScopedDemotion: Boolean
) {
    DEBIT(
        displayName = "Debit",
        isPassbookLedgerAnchor = true,
        isProtectedFromScopedDemotion = true
    ),
    CREDIT(
        displayName = "Credit",
        isPassbookLedgerAnchor = true,
        isProtectedFromScopedDemotion = true
    ),
    REFUND(
        displayName = "Refund",
        isPassbookLedgerAnchor = true,
        isProtectedFromScopedDemotion = true
    ),
    OTP(
        displayName = "OTP",
        isPassbookLedgerAnchor = false,
        isProtectedFromScopedDemotion = true
    ),
    SECURITY_ALERT(
        displayName = "Security alert",
        isPassbookLedgerAnchor = false,
        isProtectedFromScopedDemotion = true
    ),
    BALANCE_UPDATE(
        displayName = "Balance update",
        isPassbookLedgerAnchor = false,
        isProtectedFromScopedDemotion = true
    ),
    MANDATE(
        displayName = "Mandate notice",
        isPassbookLedgerAnchor = false,
        isProtectedFromScopedDemotion = true
    ),
    PNR_TRAVEL(
        displayName = "Booking / PNR",
        isPassbookLedgerAnchor = false,
        isProtectedFromScopedDemotion = true
    ),
    DELIVERY(
        displayName = "Delivery update",
        isPassbookLedgerAnchor = false,
        isProtectedFromScopedDemotion = true
    )
}

@Serializable
enum class RuleScope {
    SIMILAR_MESSAGES,
    ALL_NON_OTP,
    JUST_THIS_MESSAGE
}

@Serializable
data class ScopedMoveRule(
    val ruleId: String,
    val normalizedSender: String,
    val displaySender: String,
    val scope: RuleScope,
    val targetCategory: SmsCategory,
    val customFolderName: String? = null,
    val normalizedTemplateHash: String,
    val intentLabels: Set<MessageLabel> = emptySet(),
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = createdAtEpochMs
) {
    init {
        require(scope != RuleScope.JUST_THIS_MESSAGE) {
            "ScopedMoveRule only persists SIMILAR_MESSAGES or ALL_NON_OTP scopes."
        }
    }
}

@Serializable
data class SingleMessageOverride(
    val messageId: String,
    val targetCategory: SmsCategory,
    val customFolderName: String? = null,
    val updatedAtEpochMs: Long = 0L
)

@Serializable
data class PhishingBanner(
    val ruleId: String,
    val title: String,
    val description: String
)

@Serializable
data class WhyIsThisHereInfo(
    val traiSuffix: TraiSuffix,
    val traiSignalSummary: String,
    val traiPriorWeight: Double,
    val winningRuleId: String,
    val winningSignalSummary: String,
    val compactCardSummary: String,
    val passbookNote: String,
    val appliedScopedRule: ScopedMoveRule? = null,
    val safetyGuardTriggered: Boolean = false,
    val canEditRule: Boolean = true
)

@Serializable
data class ClassificationDecision(
    val messageId: String,
    val category: SmsCategory,
    val customFolderName: String? = null,
    val labels: Set<MessageLabel>,
    val transactionScore: Double,
    val promotionScore: Double,
    val confidence: Double,
    val traiHeader: TraiHeaderInfo,
    val verifiedAnchor: VerifiedAnchorType? = null,
    val anchorLocked: Boolean = false,
    val phishingBanner: PhishingBanner? = null,
    val passbookEligible: Boolean = false,
    val normalizedTemplateHash: String,
    val winningRuleId: String,
    val rulePackVersion: String,
    val whyIsThisHere: WhyIsThisHereInfo,
    val visibleInAllMessages: Boolean = true
)

@Serializable
data class IncomingSms(
    val messageId: String,
    val sender: String,
    val body: String,
    val timestampEpochMs: Long = 0L,
    val formattedTime: String = "",
    val isSavedContact: Boolean = false
)

@Serializable
enum class TransactionDirection {
    DEBIT,
    CREDIT,
    REFUND,
    NEUTRAL,
    NOTICE
}

@Serializable
data class PassbookEntry(
    val entryId: String,
    val sourceMessageId: String,
    val senderHeader: String,
    val direction: TransactionDirection,
    val amountPaise: Long,
    val amountFormatted: String,
    val currency: String = "INR",
    val accountOrCardLast4: String? = null,
    val merchantOrPayee: String? = null,
    val availableBalancePaise: Long? = null,
    val referenceId: String? = null,
    val deduplicationKey: String,
    val ruleId: String,
    val timestampEpochMs: Long
)
