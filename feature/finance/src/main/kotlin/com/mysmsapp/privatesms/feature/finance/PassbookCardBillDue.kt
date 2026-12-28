package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Statement bill-due summary matched to a Passbook credit card account tile.
 */
data class CardBillDueSummary(
    val accountId: String,
    val reminderId: String,
    val totalDuePaise: Long?,
    val minimumDuePaise: Long? = null,
    val dueEpochMillis: Long,
    val providerName: String,
    val maskedLast4: String,
    val paidAmountPaise: Long = 0L,
    val originalTotalDuePaise: Long? = totalDuePaise,
) {
    val remainingDuePaise: Long?
        get() =
            originalTotalDuePaise?.let { original ->
                (original - paidAmountPaise.coerceAtLeast(0L)).coerceAtLeast(0L)
            } ?: totalDuePaise
}

/**
 * Matches active/suggested credit card bill reminders (`ReminderType.BILL`) to Passbook credit card
 * accounts by 4-digit masked [FinancialAccountRef.last4] and normalized issuer/institution name.
 */
object PassbookCardBillDueMatcher {
    private val LAST4_REGEX = Regex("(?i)(?:card\\s*)?(?:xx|x{2,4}|ending(?:\\s+in)?)\\s*(\\d{4})\\b")
    private val MIN_DUE_REGEX =
        Regex("(?i)min(?:imum)?\\s*(?:amt|amount)?\\s*due[:\\s-]*(?:rs\\.?|inr|₹)?\\s*([\\d,]+(?:\\.\\d{1,2})?)")
    private val NON_ALPHANUM_REGEX = Regex("[^a-z0-9]")
    private val ISSUER_NOISE_TOKENS =
        listOf("creditcard", "rupaycard", "rupay", "bank", "card", "cards", "india", "ltd", "limited", "finserv")
    private val INDIA_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

    fun matchCardBills(
        accounts: List<FinancialAccountRef>,
        reminders: List<ReminderWithSchedules>,
        transactions: List<FinancialTransaction> = emptyList(),
    ): Map<String, CardBillDueSummary> {
        val creditCards = accounts.filter(::isCreditCardAccount)
        if (creditCards.isEmpty() || reminders.isEmpty()) return emptyMap()

        val eligibleBundles =
            reminders
                .asSequence()
                .filter { isEligibleBillReminder(it.reminder) }
                .toList()
        if (eligibleBundles.isEmpty()) return emptyMap()

        val transactionsBySourceSmsId = transactions.associateBy { it.sourceSmsId }
        val candidatesByAccountId = LinkedHashMap<String, MutableList<ReminderWithSchedules>>()

        eligibleBundles.forEach { bundle ->
            val matchedCard = findMatchingCard(bundle.reminder, creditCards) ?: return@forEach
            candidatesByAccountId.getOrPut(matchedCard.accountId) { mutableListOf() }.add(bundle)
        }

        val result = LinkedHashMap<String, CardBillDueSummary>(candidatesByAccountId.size)
        creditCards.forEach { card ->
            val matched = candidatesByAccountId[card.accountId] ?: return@forEach
            val chosenBundle =
                matched.minWithOrNull(
                    compareBy<ReminderWithSchedules> { it.reminder.eventEpochMillis }
                        .thenBy { it.reminder.reminderId },
                ) ?: return@forEach
            result[card.accountId] =
                buildCardBillDueSummary(
                    card = card,
                    chosenBundle = chosenBundle,
                    transactionsBySourceSmsId = transactionsBySourceSmsId,
                )
        }
        return result
    }

    fun computeDueDaysDelta(
        dueEpochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = INDIA_ZONE,
    ): Long {
        val today = Instant.ofEpochMilli(nowEpochMillis).atZone(zoneId).toLocalDate()
        val dueDate = Instant.ofEpochMilli(dueEpochMillis).atZone(zoneId).toLocalDate()
        return ChronoUnit.DAYS.between(today, dueDate)
    }

    internal fun extractLast4(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return LAST4_REGEX.find(text)?.groupValues?.getOrNull(1)
    }

    internal fun extractMinimumDuePaise(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val rawNumber =
            MIN_DUE_REGEX
                .find(text)
                ?.groupValues
                ?.getOrNull(1)
                ?.replace(",", "") ?: return null
        return try {
            BigDecimal(rawNumber)
                .movePointRight(2)
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact()
                .takeIf { it > 0L }
        } catch (_: NumberFormatException) {
            null
        } catch (_: ArithmeticException) {
            null
        }
    }

    private fun isCreditCardAccount(account: FinancialAccountRef): Boolean =
        account.accountKind.isCreditCard ||
            account.displayName.contains("credit card", ignoreCase = true)

    private fun isEligibleBillReminder(reminder: ReminderEntity): Boolean {
        if (!reminder.reminderType.equals(ReminderType.BILL.name, ignoreCase = true)) return false
        val isActiveOrSuggested =
            reminder.status.equals(ReminderStatus.ACTIVE.name, ignoreCase = true) ||
                reminder.status.equals(ReminderStatus.SUGGESTED.name, ignoreCase = true)
        return isActiveOrSuggested && reminder.eventEpochMillis > 0L
    }

    private fun findMatchingCard(
        reminder: ReminderEntity,
        creditCards: List<FinancialAccountRef>,
    ): FinancialAccountRef? {
        val reminderLast4 = extractLast4(reminder.referenceCode) ?: extractLast4(reminder.title)
        val normalizedProvider = normalizeIssuer(reminder.providerName.orEmpty())
        val normalizedTitle = normalizeIssuer(reminder.title)

        if (reminderLast4 != null) {
            val last4Matches = creditCards.filter { it.last4 == reminderLast4 }
            if (last4Matches.size == 1) return last4Matches.first()
            if (last4Matches.size > 1) {
                return last4Matches.firstOrNull { card ->
                    issuersMatch(card, normalizedProvider, normalizedTitle)
                } ?: last4Matches.first()
            }
            return null
        }

        val hasCardCue =
            reminder.title.contains("card", ignoreCase = true) ||
                reminder.referenceCode.orEmpty().contains("card", ignoreCase = true)
        if (!hasCardCue) return null

        val issuerMatches = creditCards.filter { card -> issuersMatch(card, normalizedProvider, normalizedTitle) }
        return issuerMatches.singleOrNull()
    }

    private fun issuersMatch(
        card: FinancialAccountRef,
        normalizedProvider: String,
        normalizedTitle: String,
    ): Boolean {
        val cardIssuer = normalizeIssuer(card.institution)
        val cardDisplay = normalizeIssuer(card.displayName)
        return tokensOverlap(cardIssuer, normalizedProvider) ||
            tokensOverlap(cardDisplay, normalizedProvider) ||
            tokensOverlap(cardIssuer, normalizedTitle)
    }

    private fun tokensOverlap(
        first: String,
        second: String,
    ): Boolean {
        if (first.length < 3 || second.length < 3) return false
        return first == second || first.contains(second) || second.contains(first)
    }

    private fun normalizeIssuer(raw: String): String {
        var cleaned = NON_ALPHANUM_REGEX.replace(raw.lowercase(Locale.ROOT), "")
        ISSUER_NOISE_TOKENS.forEach { token ->
            cleaned = cleaned.replace(token, "")
        }
        return cleaned
    }
}

private fun buildCardBillDueSummary(
    card: FinancialAccountRef,
    chosenBundle: ReminderWithSchedules,
    transactionsBySourceSmsId: Map<String, FinancialTransaction>,
): CardBillDueSummary {
    val chosen = chosenBundle.reminder
    val linkedTxn =
        chosen.sourceMessageId?.let { msgId ->
            transactionsBySourceSmsId[msgId.toString()] ?: transactionsBySourceSmsId["sms:$msgId"]
        }
    val minimumDue =
        PassbookCardBillDueMatcher.extractMinimumDuePaise(chosen.title)
            ?: PassbookCardBillDueMatcher.extractMinimumDuePaise(chosen.referenceCode.orEmpty())
            ?: linkedTxn?.let { PassbookCardBillDueMatcher.extractMinimumDuePaise(it.merchantRaw) }
    val originalTotalDue = chosen.amountPaise?.takeIf { it > 0L }
    val paidAmountPaise = chosenBundle.paidAmountPaise
    val remainingDuePaise = originalTotalDue?.let { (it - paidAmountPaise).coerceAtLeast(0L) }
    val remainingMinimumDue = minimumDue?.let { (it - paidAmountPaise).coerceAtLeast(0L) }?.takeIf { it > 0L }
    return CardBillDueSummary(
        accountId = card.accountId,
        reminderId = chosen.reminderId,
        totalDuePaise = remainingDuePaise,
        minimumDuePaise = remainingMinimumDue,
        dueEpochMillis = chosen.eventEpochMillis,
        providerName = chosen.providerName.orEmpty().ifBlank { card.institution },
        maskedLast4 = card.last4,
        paidAmountPaise = paidAmountPaise,
        originalTotalDuePaise = originalTotalDue,
    )
}
