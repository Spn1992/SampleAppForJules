package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

enum class PassbookSavingsGoalStatus {
    ON_TRACK,
    BEHIND,
    COMPLETED,
    PAST_DUE,
}

enum class PassbookSavingsGoalLinkType(
    val storageValue: String,
) {
    SMS_ACCOUNT("SMS_ACCOUNT"),
    MANUAL_ACCOUNT("MANUAL_ACCOUNT"),
    TAG_RULE("TAG_RULE"),
    ;

    companion object {
        fun fromStorageValue(raw: String?): PassbookSavingsGoalLinkType? =
            entries.firstOrNull { it.storageValue.equals(raw?.trim(), ignoreCase = true) }
    }
}

data class PassbookSavingsGoalLink(
    val linkId: String,
    val goalId: String,
    val linkType: PassbookSavingsGoalLinkType,
    val targetId: String,
    val allocationCapPaise: Long? = null,
    val allocationPercentBps: Int? = null,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = 0L,
)

data class PassbookSavingsGoalLinkInput(
    val linkType: PassbookSavingsGoalLinkType,
    val targetId: String,
    val allocationCapPaise: Long? = null,
    val allocationPercentBps: Int? = null,
)

data class PassbookSavingsGoalSourceBreakdown(
    val link: PassbookSavingsGoalLink,
    val displayLabel: String,
    val contributedPaise: Long,
    val rawAvailablePaise: Long,
    val isOverAllocated: Boolean = false,
    val matchedTransactionCount: Int = 0,
)

data class PassbookSavingsGoal(
    val goalId: String,
    val name: String,
    val targetAmountPaise: Long,
    val currencyCode: String = "INR",
    val targetDateEpochMillis: Long? = null,
    val note: String? = null,
    val isArchived: Boolean = false,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = 0L,
)

data class PassbookSavingsGoalContribution(
    val contributionId: String,
    val goalId: String,
    val amountPaise: Long,
    val note: String? = null,
    val occurredAtEpochMillis: Long = 0L,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = 0L,
)

data class PassbookSavingsGoalProgress(
    val goal: PassbookSavingsGoal,
    val contributions: List<PassbookSavingsGoalContribution>,
    val savedPaise: Long,
    val targetPaise: Long,
    val remainingPaise: Long,
    val progressRatio: Float,
    val progressPercent: Int,
    val remainingMonths: Int?,
    val requiredMonthlyPacePaise: Long?,
    val status: PassbookSavingsGoalStatus,
    val links: List<PassbookSavingsGoalLink> = emptyList(),
    val linkedAccountSavedPaise: Long = 0L,
    val taggedTransactionSavedPaise: Long = 0L,
    val manualSavedPaise: Long = savedPaise,
    val sourceBreakdowns: List<PassbookSavingsGoalSourceBreakdown> = emptyList(),
    val isOverAllocated: Boolean = false,
)

private data class AccountLinkKey(
    val linkType: PassbookSavingsGoalLinkType,
    val targetId: String,
)

private data class AllocatedAccountLink(
    val allocatedPaise: Long,
    val rawAvailablePaise: Long,
    val isOverAllocated: Boolean,
)

private typealias SavingsGoalTagIndex = Map<String, Map<String, List<FinancialTransaction>>>

/**
 * Pure-Kotlin savings goal progress, linked-source allocation, and monthly pace calculator.
 */
@Suppress("TooManyFunctions")
object PassbookSavingsGoalCalculator {
    private const val PERCENT_SCALE = 100L
    const val MAX_ALLOCATION_PERCENT_BPS = 10_000

    fun sanitizeName(raw: String): String =
        AccountMaskValidator
            .redactAccountRuns(raw)
            .trim()
            .take(MAX_GOAL_NAME_LENGTH)

    fun sanitizeNote(raw: String?): String? =
        raw
            ?.let { AccountMaskValidator.redactAccountRuns(it).trim() }
            ?.takeIf { it.isNotEmpty() }
            ?.take(MAX_GOAL_NOTE_LENGTH)

    fun sanitizeLinkTargetId(
        linkType: PassbookSavingsGoalLinkType,
        raw: String,
    ): String {
        val trimmed = raw.trim()
        return when (linkType) {
            PassbookSavingsGoalLinkType.TAG_RULE ->
                AccountMaskValidator.redactAccountRuns(trimmed).trim().take(MAX_LINK_TARGET_LENGTH)
            PassbookSavingsGoalLinkType.SMS_ACCOUNT,
            PassbookSavingsGoalLinkType.MANUAL_ACCOUNT,
            -> trimmed.take(MAX_LINK_TARGET_LENGTH)
        }
    }

    fun normalizeCurrencyCode(raw: String?): String =
        raw
            ?.trim()
            ?.uppercase()
            ?.takeIf { it.length == 3 && it.all(Char::isLetter) }
            ?: "INR"

    @Suppress("LongParameterList")
    fun evaluateGoal(
        goal: PassbookSavingsGoal,
        contributions: List<PassbookSavingsGoalContribution>,
        referenceTimeMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        links: List<PassbookSavingsGoalLink> = emptyList(),
        smsAccounts: List<FinancialAccountRef> = emptyList(),
        manualAccounts: List<PassbookManualAccount> = emptyList(),
        transactions: List<FinancialTransaction> = emptyList(),
        transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
        accountNicknames: Map<String, String> = emptyMap(),
    ): PassbookSavingsGoalProgress {
        val goalLinks = links.filter { it.goalId == goal.goalId }
        val smsAccountCurrencies = resolveSmsAccountCurrencies(transactions)
        val allocationsByLinkId =
            computeCrossGoalAccountAllocations(
                goals = listOf(goal),
                links = goalLinks,
                smsAccounts = smsAccounts,
                manualAccounts = manualAccounts,
                smsAccountCurrencies = smsAccountCurrencies,
            )
        val tagIndex =
            buildSavingsGoalTagIndex(
                links = goalLinks,
                transactions = transactions,
                transactionAnnotations = transactionAnnotations,
            )
        return evaluateGoalInternal(
            goal = goal,
            contributions = contributions,
            goalLinks = goalLinks,
            allocationsByLinkId = allocationsByLinkId,
            smsAccountsById = smsAccounts.associateBy { it.accountId },
            manualAccountsById = manualAccounts.associateBy { it.accountId },
            tagIndex = tagIndex,
            accountNicknames = accountNicknames,
            referenceTimeMillis = referenceTimeMillis,
            zoneId = zoneId,
        )
    }

    @Suppress("LongParameterList")
    fun evaluateAll(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        referenceTimeMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        links: List<PassbookSavingsGoalLink> = emptyList(),
        smsAccounts: List<FinancialAccountRef> = emptyList(),
        manualAccounts: List<PassbookManualAccount> = emptyList(),
        transactions: List<FinancialTransaction> = emptyList(),
        transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
        accountNicknames: Map<String, String> = emptyMap(),
    ): List<PassbookSavingsGoalProgress> {
        if (goals.isEmpty()) return emptyList()
        val contributionsByGoalId = contributions.groupBy { it.goalId }
        val linksByGoalId = links.groupBy { it.goalId }
        val smsAccountsById = smsAccounts.associateBy { it.accountId }
        val manualAccountsById = manualAccounts.associateBy { it.accountId }
        val smsAccountCurrencies = resolveSmsAccountCurrencies(transactions)
        val allocationsByLinkId =
            computeCrossGoalAccountAllocations(
                goals = goals,
                links = links,
                smsAccounts = smsAccounts,
                manualAccounts = manualAccounts,
                smsAccountCurrencies = smsAccountCurrencies,
            )
        val tagIndex =
            buildSavingsGoalTagIndex(
                links = links,
                transactions = transactions,
                transactionAnnotations = transactionAnnotations,
            )
        return goals
            .sortedWith(
                compareBy<PassbookSavingsGoal> { it.isArchived }
                    .thenByDescending { it.updatedAtEpochMillis }
                    .thenBy { it.goalId },
            ).map { goal ->
                evaluateGoalInternal(
                    goal = goal,
                    contributions = contributionsByGoalId[goal.goalId].orEmpty(),
                    goalLinks = linksByGoalId[goal.goalId].orEmpty(),
                    allocationsByLinkId = allocationsByLinkId,
                    smsAccountsById = smsAccountsById,
                    manualAccountsById = manualAccountsById,
                    tagIndex = tagIndex,
                    accountNicknames = accountNicknames,
                    referenceTimeMillis = referenceTimeMillis,
                    zoneId = zoneId,
                )
            }
    }

    @Suppress("LongParameterList", "LongMethod")
    private fun evaluateGoalInternal(
        goal: PassbookSavingsGoal,
        contributions: List<PassbookSavingsGoalContribution>,
        goalLinks: List<PassbookSavingsGoalLink>,
        allocationsByLinkId: Map<String, AllocatedAccountLink>,
        smsAccountsById: Map<String, FinancialAccountRef>,
        manualAccountsById: Map<String, PassbookManualAccount>,
        tagIndex: SavingsGoalTagIndex,
        accountNicknames: Map<String, String>,
        referenceTimeMillis: Long,
        zoneId: ZoneId,
    ): PassbookSavingsGoalProgress {
        val sortedContributions =
            contributions
                .asSequence()
                .filter { it.goalId == goal.goalId }
                .sortedWith(
                    compareByDescending<PassbookSavingsGoalContribution> { it.occurredAtEpochMillis }
                        .thenByDescending { it.updatedAtEpochMillis }
                        .thenBy { it.contributionId },
                ).toList()

        val sortedLinks =
            goalLinks.sortedWith(
                compareBy<PassbookSavingsGoalLink> { it.linkType.ordinal }
                    .thenBy { it.targetId.lowercase(Locale.ROOT) }
                    .thenBy { it.linkId },
            )

        val goalCurrency = normalizeCurrencyCode(goal.currencyCode)
        val breakdowns = ArrayList<PassbookSavingsGoalSourceBreakdown>(sortedLinks.size)
        var linkedAccountSavedPaise = 0L
        var isOverAllocated = false
        val tagLinks = ArrayList<PassbookSavingsGoalLink>()

        for (link in sortedLinks) {
            when (link.linkType) {
                PassbookSavingsGoalLinkType.SMS_ACCOUNT -> {
                    val allocation = allocationsByLinkId[link.linkId] ?: AllocatedAccountLink(0L, 0L, false)
                    linkedAccountSavedPaise += allocation.allocatedPaise
                    if (allocation.isOverAllocated) isOverAllocated = true
                    val account = smsAccountsById[link.targetId]
                    val label =
                        account?.let { resolveSmsAccountLabel(it, accountNicknames) } ?: link.targetId
                    breakdowns +=
                        PassbookSavingsGoalSourceBreakdown(
                            link = link,
                            displayLabel = label,
                            contributedPaise = allocation.allocatedPaise,
                            rawAvailablePaise = allocation.rawAvailablePaise,
                            isOverAllocated = allocation.isOverAllocated,
                        )
                }
                PassbookSavingsGoalLinkType.MANUAL_ACCOUNT -> {
                    val allocation = allocationsByLinkId[link.linkId] ?: AllocatedAccountLink(0L, 0L, false)
                    linkedAccountSavedPaise += allocation.allocatedPaise
                    if (allocation.isOverAllocated) isOverAllocated = true
                    val label = manualAccountsById[link.targetId]?.name ?: link.targetId
                    breakdowns +=
                        PassbookSavingsGoalSourceBreakdown(
                            link = link,
                            displayLabel = label,
                            contributedPaise = allocation.allocatedPaise,
                            rawAvailablePaise = allocation.rawAvailablePaise,
                            isOverAllocated = allocation.isOverAllocated,
                        )
                }
                PassbookSavingsGoalLinkType.TAG_RULE -> tagLinks += link
            }
        }

        val (taggedTransactionSavedPaise, tagBreakdowns) =
            evaluateTagLinks(
                goalCurrency = goalCurrency,
                tagLinks = tagLinks,
                tagIndex = tagIndex,
            )
        breakdowns += tagBreakdowns

        val targetPaise = goal.targetAmountPaise.coerceAtLeast(1L)
        val manualSavedPaise = sortedContributions.sumOf { it.amountPaise }
        val savedPaise = linkedAccountSavedPaise + taggedTransactionSavedPaise + manualSavedPaise
        val nonNegativeSavedPaise = savedPaise.coerceAtLeast(0L)
        val remainingPaise = (targetPaise - nonNegativeSavedPaise).coerceAtLeast(0L)
        val progressRatio = (nonNegativeSavedPaise.toDouble() / targetPaise.toDouble()).toFloat().coerceIn(0f, 1f)
        val progressPercent = ((nonNegativeSavedPaise * PERCENT_SCALE) / targetPaise).toInt().coerceAtLeast(0)

        val today = Instant.ofEpochMilli(referenceTimeMillis).atZone(zoneId).toLocalDate()
        val targetDate = goal.targetDateEpochMillis?.let { Instant.ofEpochMilli(it).atZone(zoneId).toLocalDate() }
        val remainingMonths = computeRemainingMonths(today, targetDate)
        val requiredMonthlyPacePaise = computeRequiredMonthlyPacePaise(targetDate, remainingPaise, remainingMonths)
        val status = computeGoalStatus(goal, savedPaise, targetPaise, today, targetDate, referenceTimeMillis, zoneId)

        return PassbookSavingsGoalProgress(
            goal = goal,
            contributions = sortedContributions,
            savedPaise = savedPaise,
            targetPaise = targetPaise,
            remainingPaise = remainingPaise,
            progressRatio = progressRatio,
            progressPercent = progressPercent,
            remainingMonths = remainingMonths,
            requiredMonthlyPacePaise = requiredMonthlyPacePaise,
            status = status,
            links = sortedLinks,
            linkedAccountSavedPaise = linkedAccountSavedPaise,
            taggedTransactionSavedPaise = taggedTransactionSavedPaise,
            manualSavedPaise = manualSavedPaise,
            sourceBreakdowns = breakdowns,
            isOverAllocated = isOverAllocated,
        )
    }

    private fun resolveSmsAccountLabel(
        account: FinancialAccountRef,
        accountNicknames: Map<String, String>,
    ): String {
        val nickname = accountNicknames[account.accountId]?.trim()?.takeIf { it.isNotEmpty() }
        return if (nickname != null) {
            "$nickname (••${account.last4})"
        } else {
            "${account.displayName} (••${account.last4})"
        }
    }

    private fun resolveSmsAccountCurrencies(transactions: List<FinancialTransaction>): Map<String, String> {
        if (transactions.isEmpty()) return emptyMap()
        val latestByAccountId = LinkedHashMap<String, FinancialTransaction>()
        for (txn in transactions) {
            val current = latestByAccountId[txn.accountId]
            if (current == null || txn.occurredAtEpochMillis > current.occurredAtEpochMillis) {
                latestByAccountId[txn.accountId] = txn
            }
        }
        return latestByAccountId.mapValues { (_, txn) -> normalizeCurrencyCode(txn.currencyCode) }
    }

    private fun computeCrossGoalAccountAllocations(
        goals: List<PassbookSavingsGoal>,
        links: List<PassbookSavingsGoalLink>,
        smsAccounts: List<FinancialAccountRef>,
        manualAccounts: List<PassbookManualAccount>,
        smsAccountCurrencies: Map<String, String>,
    ): Map<String, AllocatedAccountLink> {
        if (links.isEmpty()) return emptyMap()
        val goalsById = goals.associateBy { it.goalId }
        val smsAccountsById = smsAccounts.associateBy { it.accountId }
        val manualAccountsById = manualAccounts.associateBy { it.accountId }
        val result = LinkedHashMap<String, AllocatedAccountLink>()

        val accountLinks =
            links
                .filter { link ->
                    link.linkType != PassbookSavingsGoalLinkType.TAG_RULE &&
                        goalsById[link.goalId] != null
                }.sortedWith(
                    compareBy<PassbookSavingsGoalLink> { goalsById[it.goalId]?.isArchived == true }
                        .thenBy { goalsById[it.goalId]?.createdAtEpochMillis ?: Long.MAX_VALUE }
                        .thenBy { it.goalId }
                        .thenBy { it.linkId },
                )

        val grouped = accountLinks.groupBy { AccountLinkKey(it.linkType, it.targetId) }
        for ((key, groupLinks) in grouped) {
            allocateSingleAccountGroup(
                key = key,
                groupLinks = groupLinks,
                goalsById = goalsById,
                smsAccountsById = smsAccountsById,
                manualAccountsById = manualAccountsById,
                smsAccountCurrencies = smsAccountCurrencies,
                output = result,
            )
        }
        return result
    }

    @Suppress("LongParameterList")
    private fun allocateSingleAccountGroup(
        key: AccountLinkKey,
        groupLinks: List<PassbookSavingsGoalLink>,
        goalsById: Map<String, PassbookSavingsGoal>,
        smsAccountsById: Map<String, FinancialAccountRef>,
        manualAccountsById: Map<String, PassbookManualAccount>,
        smsAccountCurrencies: Map<String, String>,
        output: MutableMap<String, AllocatedAccountLink>,
    ) {
        val (availablePaise, accountCurrency) =
            resolveAccountBalanceAndCurrency(
                key = key,
                smsAccountsById = smsAccountsById,
                manualAccountsById = manualAccountsById,
                smsAccountCurrencies = smsAccountCurrencies,
            )

        val eligibleLinks =
            groupLinks.filter { link ->
                val goal = goalsById[link.goalId] ?: return@filter false
                normalizeCurrencyCode(goal.currencyCode) == accountCurrency
            }
        groupLinks
            .filterNot { it in eligibleLinks }
            .forEach { mismatched ->
                output[mismatched.linkId] = AllocatedAccountLink(0L, 0L, false)
            }
        if (eligibleLinks.isEmpty()) return

        val requestedByLink =
            eligibleLinks.map { link ->
                link to computeRequestedAllocationPaise(availablePaise, link)
            }
        val totalRequested = requestedByLink.sumOf { it.second }
        val overAllocated = availablePaise > 0L && totalRequested > availablePaise
        if (!overAllocated) {
            for ((link, requested) in requestedByLink) {
                output[link.linkId] =
                    AllocatedAccountLink(
                        allocatedPaise = requested,
                        rawAvailablePaise = availablePaise,
                        isOverAllocated = false,
                    )
            }
            return
        }

        distributeClampedAllocations(
            requestedByLink = requestedByLink,
            availablePaise = availablePaise,
            totalRequested = totalRequested,
            output = output,
        )
    }

    private fun resolveAccountBalanceAndCurrency(
        key: AccountLinkKey,
        smsAccountsById: Map<String, FinancialAccountRef>,
        manualAccountsById: Map<String, PassbookManualAccount>,
        smsAccountCurrencies: Map<String, String>,
    ): Pair<Long, String> =
        when (key.linkType) {
            PassbookSavingsGoalLinkType.SMS_ACCOUNT -> {
                val account = smsAccountsById[key.targetId]
                val balance = account?.reportedBalancePaise?.coerceAtLeast(0L) ?: 0L
                val currency = smsAccountCurrencies[key.targetId] ?: "INR"
                balance to currency
            }
            PassbookSavingsGoalLinkType.MANUAL_ACCOUNT -> {
                val account = manualAccountsById[key.targetId]
                val balance =
                    if (account != null && !account.isHidden && account.side == PassbookManualAccountSide.ASSET) {
                        account.currentBalancePaise.coerceAtLeast(0L)
                    } else {
                        0L
                    }
                val currency = normalizeCurrencyCode(account?.currencyCode)
                balance to currency
            }
            PassbookSavingsGoalLinkType.TAG_RULE -> 0L to "INR"
        }

    private fun computeRequestedAllocationPaise(
        availablePaise: Long,
        link: PassbookSavingsGoalLink,
    ): Long {
        if (availablePaise <= 0L) return 0L
        val percentCap =
            link.allocationPercentBps?.let { bps ->
                val clampedBps = bps.coerceIn(0, MAX_ALLOCATION_PERCENT_BPS).toLong()
                (availablePaise * clampedBps) / MAX_ALLOCATION_PERCENT_BPS.toLong()
            }
        val fixedCap = link.allocationCapPaise?.coerceAtLeast(0L)
        val combined =
            when {
                percentCap != null && fixedCap != null -> minOf(percentCap, fixedCap)
                percentCap != null -> percentCap
                fixedCap != null -> fixedCap
                else -> availablePaise
            }
        return combined.coerceIn(0L, availablePaise)
    }

    private fun distributeClampedAllocations(
        requestedByLink: List<Pair<PassbookSavingsGoalLink, Long>>,
        availablePaise: Long,
        totalRequested: Long,
        output: MutableMap<String, AllocatedAccountLink>,
    ) {
        val baseAllocations =
            requestedByLink.map { (link, requested) ->
                val scaled =
                    if (totalRequested > 0L) {
                        ((requested.toBigInteger() * availablePaise.toBigInteger()) / totalRequested.toBigInteger()).toLong()
                    } else {
                        0L
                    }
                link to scaled
            }
        var remainder = (availablePaise - baseAllocations.sumOf { it.second }).coerceAtLeast(0L)
        for ((link, base) in baseAllocations) {
            val bonus = if (remainder > 0L) 1L else 0L
            if (bonus > 0L) remainder -= 1L
            output[link.linkId] =
                AllocatedAccountLink(
                    allocatedPaise = base + bonus,
                    rawAvailablePaise = availablePaise,
                    isOverAllocated = true,
                )
        }
    }

    private fun buildSavingsGoalTagIndex(
        links: List<PassbookSavingsGoalLink>,
        transactions: List<FinancialTransaction>,
        transactionAnnotations: Map<String, TransactionAnnotation>,
    ): SavingsGoalTagIndex {
        if (transactions.isEmpty() || transactionAnnotations.isEmpty()) return emptyMap()
        if (links.none { it.linkType == PassbookSavingsGoalLinkType.TAG_RULE }) return emptyMap()

        val index = HashMap<String, HashMap<String, ArrayList<FinancialTransaction>>>()
        for (txn in transactions) {
            if (txn.amountPaise <= 0L || !isSettledForSavingsGoalTag(txn)) continue
            val rawTags = transactionAnnotations[txn.id]?.tags
            if (rawTags.isNullOrEmpty()) continue
            indexTransactionTags(txn = txn, rawTags = rawTags, index = index)
        }
        return index
    }

    private fun indexTransactionTags(
        txn: FinancialTransaction,
        rawTags: List<String>,
        index: HashMap<String, HashMap<String, ArrayList<FinancialTransaction>>>,
    ) {
        val currencyKey = normalizeCurrencyCode(txn.currencyCode)
        val seenTags = HashSet<String>(rawTags.size)
        var currencyBucket: HashMap<String, ArrayList<FinancialTransaction>>? = null
        for (rawTag in rawTags) {
            val normalizedTag = rawTag.trim().lowercase(Locale.ROOT)
            if (normalizedTag.isNotEmpty() && seenTags.add(normalizedTag)) {
                val bucket =
                    currencyBucket ?: index.getOrPut(currencyKey) { HashMap() }.also { currencyBucket = it }
                bucket.getOrPut(normalizedTag) { ArrayList() }.add(txn)
            }
        }
    }

    private fun evaluateTagLinks(
        goalCurrency: String,
        tagLinks: List<PassbookSavingsGoalLink>,
        tagIndex: SavingsGoalTagIndex,
    ): Pair<Long, List<PassbookSavingsGoalSourceBreakdown>> {
        if (tagLinks.isEmpty()) return 0L to emptyList()
        val currencyTagIndex = tagIndex[goalCurrency]
        val countedTxnIdsForGoal = HashSet<String>()
        var totalTaggedPaise = 0L
        val breakdowns = ArrayList<PassbookSavingsGoalSourceBreakdown>(tagLinks.size)

        for (link in tagLinks) {
            val targetTagKey = link.targetId.trim().lowercase(Locale.ROOT)
            val matchedTransactions = currencyTagIndex?.get(targetTagKey).orEmpty()
            var linkRawSum = 0L
            var linkCountedSum = 0L
            var matchedCount = 0
            for (txn in matchedTransactions) {
                matchedCount++
                linkRawSum += txn.amountPaise
                if (countedTxnIdsForGoal.add(txn.id)) {
                    linkCountedSum += txn.amountPaise
                    totalTaggedPaise += txn.amountPaise
                }
            }
            breakdowns +=
                PassbookSavingsGoalSourceBreakdown(
                    link = link,
                    displayLabel = "#${link.targetId}",
                    contributedPaise = linkCountedSum,
                    rawAvailablePaise = linkRawSum,
                    isOverAllocated = false,
                    matchedTransactionCount = matchedCount,
                )
        }
        return totalTaggedPaise to breakdowns
    }

    private fun isSettledForSavingsGoalTag(txn: FinancialTransaction): Boolean =
        when (txn.state) {
            FinancialTransactionState.POSTED_EXPENSE,
            FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
            FinancialTransactionState.INTERNAL_TRANSFER,
            -> true
            FinancialTransactionState.UPCOMING_MANDATE,
            FinancialTransactionState.MANDATE_REGISTRATION,
            -> false
        }

    private fun computeRemainingMonths(
        today: LocalDate,
        targetDate: LocalDate?,
    ): Int? =
        when {
            targetDate == null -> null
            today.isAfter(targetDate) -> 0
            else ->
                ChronoUnit.MONTHS
                    .between(YearMonth.from(today), YearMonth.from(targetDate))
                    .toInt()
                    .coerceAtLeast(1)
        }

    private fun computeRequiredMonthlyPacePaise(
        targetDate: LocalDate?,
        remainingPaise: Long,
        remainingMonths: Int?,
    ): Long? =
        when {
            targetDate == null -> null
            remainingPaise == 0L -> 0L
            remainingMonths == null || remainingMonths <= 0 -> null
            else -> (remainingPaise + remainingMonths - 1L) / remainingMonths
        }

    @Suppress("LongParameterList")
    private fun computeGoalStatus(
        goal: PassbookSavingsGoal,
        savedPaise: Long,
        targetPaise: Long,
        today: LocalDate,
        targetDate: LocalDate?,
        referenceTimeMillis: Long,
        zoneId: ZoneId,
    ): PassbookSavingsGoalStatus {
        if (savedPaise >= targetPaise) return PassbookSavingsGoalStatus.COMPLETED
        if (targetDate == null) return PassbookSavingsGoalStatus.ON_TRACK
        if (today.isAfter(targetDate)) return PassbookSavingsGoalStatus.PAST_DUE
        val createdMillis = goal.createdAtEpochMillis.takeIf { it > 0L } ?: referenceTimeMillis
        val createdDate = Instant.ofEpochMilli(createdMillis).atZone(zoneId).toLocalDate()
        if (!today.isAfter(createdDate) || !targetDate.isAfter(createdDate)) {
            return PassbookSavingsGoalStatus.ON_TRACK
        }
        val totalDays = ChronoUnit.DAYS.between(createdDate, targetDate).coerceAtLeast(1L)
        val elapsedDays = ChronoUnit.DAYS.between(createdDate, today).coerceAtLeast(0L)
        val expectedSavedPaise = (targetPaise * elapsedDays) / totalDays
        return if (savedPaise < expectedSavedPaise) {
            PassbookSavingsGoalStatus.BEHIND
        } else {
            PassbookSavingsGoalStatus.ON_TRACK
        }
    }

    const val MAX_GOAL_NAME_LENGTH = 80
    const val MAX_GOAL_NOTE_LENGTH = 240
    const val MAX_LINK_TARGET_LENGTH = 120
}
