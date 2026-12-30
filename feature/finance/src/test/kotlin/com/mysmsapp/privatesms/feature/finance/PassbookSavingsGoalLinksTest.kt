package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookSavingsGoalLinksTest {
    private val now = 1_796_500_000_000L

    private fun smsAccount(
        id: String,
        balancePaise: Long?,
        kind: AccountKind = AccountKind.BANK_ACCOUNT,
        last4: String = "1234",
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = id,
            institution = "HDFC Bank",
            displayName = "HDFC Savings $last4",
            accountKind = kind,
            last4 = last4,
            reportedBalancePaise = balancePaise,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = now,
            lastSmsId = "sms-$id",
        )

    @Suppress("LongParameterList")
    private fun manualAsset(
        id: String,
        name: String,
        balancePaise: Long,
        currencyCode: String = "INR",
        side: PassbookManualAccountSide = PassbookManualAccountSide.ASSET,
        isHidden: Boolean = false,
    ): PassbookManualAccount =
        PassbookManualAccount(
            accountId = id,
            name = name,
            side = side,
            category =
                if (side == PassbookManualAccountSide.ASSET) {
                    PassbookManualAccountCategory.EPF_PPF
                } else {
                    PassbookManualAccountCategory.PERSONAL_LOAN
                },
            currentBalancePaise = balancePaise,
            currencyCode = currencyCode,
            isHidden = isHidden,
            createdAtEpochMillis = now - 10_000L,
            updatedAtEpochMillis = now,
        )

    private fun txn(
        id: String,
        amountPaise: Long,
        direction: TransactionDirection = TransactionDirection.DEBIT,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
        currencyCode: String = "INR",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-1",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = state,
            merchantRaw = "SIP",
            merchantNormalized = "sip",
            merchantDisplayName = "SIP",
            amountPaise = amountPaise,
            occurredAtEpochMillis = now - 1_000L,
            paymentRail = PaymentRail.UPI,
            direction = direction,
            currencyCode = currencyCode,
        )

    private fun goal(
        id: String,
        name: String,
        targetPaise: Long = 10_000_000L,
        currencyCode: String = "INR",
    ): PassbookSavingsGoal =
        PassbookSavingsGoal(
            goalId = id,
            name = name,
            targetAmountPaise = targetPaise,
            currencyCode = currencyCode,
            createdAtEpochMillis = now - 5_000L,
            updatedAtEpochMillis = now,
        )

    @Suppress("LongParameterList")
    private fun link(
        id: String,
        goalId: String,
        linkType: PassbookSavingsGoalLinkType,
        targetId: String,
        capPaise: Long? = null,
        percentBps: Int? = null,
    ): PassbookSavingsGoalLink =
        PassbookSavingsGoalLink(
            linkId = id,
            goalId = goalId,
            linkType = linkType,
            targetId = targetId,
            allocationCapPaise = capPaise,
            allocationPercentBps = percentBps,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )

    @Test
    fun `combines manual contributions with SMS account, manual asset, and tag rule links`() {
        val emergency = goal(id = "g-1", name = "Emergency Fund", targetPaise = 20_000_000L)
        val contribution =
            PassbookSavingsGoalContribution(
                contributionId = "c-1",
                goalId = "g-1",
                amountPaise = 2_000_000L,
                occurredAtEpochMillis = now,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val links =
            listOf(
                link("l-sms", "g-1", PassbookSavingsGoalLinkType.SMS_ACCOUNT, "acct-hdfc", capPaise = 5_000_000L),
                link("l-man", "g-1", PassbookSavingsGoalLinkType.MANUAL_ACCOUNT, "man-ppf", percentBps = 5_000),
                link("l-tag", "g-1", PassbookSavingsGoalLinkType.TAG_RULE, "emergency"),
            )
        val results =
            PassbookSavingsGoalCalculator.evaluateAll(
                goals = listOf(emergency),
                contributions = listOf(contribution),
                links = links,
                smsAccounts = listOf(smsAccount("acct-hdfc", balancePaise = 8_000_000L)),
                manualAccounts = listOf(manualAsset("man-ppf", "PPF", balancePaise = 6_000_000L)),
                transactions =
                    listOf(
                        txn("t-1", 1_500_000L),
                        txn("t-2", 500_000L),
                    ),
                transactionAnnotations =
                    mapOf(
                        "t-1" to TransactionAnnotation(transactionId = "t-1", tags = listOf("Emergency")),
                        "t-2" to TransactionAnnotation(transactionId = "t-2", tags = listOf("other")),
                    ),
                referenceTimeMillis = now,
            )

        assertEquals(1, results.size)
        val progress = results.first()
        assertEquals(2_000_000L, progress.manualSavedPaise)
        // SMS capped at 5_000_000 + Manual 50% of 6_000_000 (3_000_000) = 8_000_000
        assertEquals(
            8_000_000L,
            progress.sourceBreakdowns
                .filter { it.link.linkType != PassbookSavingsGoalLinkType.TAG_RULE }
                .sumOf { it.contributedPaise },
        )
        assertEquals(
            1_500_000L,
            progress.sourceBreakdowns
                .filter { it.link.linkType == PassbookSavingsGoalLinkType.TAG_RULE }
                .sumOf { it.contributedPaise },
        )
        assertEquals(11_500_000L, progress.savedPaise)
        assertEquals(8_500_000L, progress.remainingPaise)
        assertEquals(3, progress.sourceBreakdowns.size)
        assertFalse(progress.isOverAllocated)
    }

    @Test
    fun `prevents double counting across multiple goals sharing the same account and flags over-allocation`() {
        val g1 = goal(id = "g-1", name = "Goal A", targetPaise = 10_000_000L)
        val g2 = goal(id = "g-2", name = "Goal B", targetPaise = 10_000_000L)
        val links =
            listOf(
                // Both goals ask for 70% of the same 10_000_000 account -> 140% total requested!
                link("l-1", "g-1", PassbookSavingsGoalLinkType.SMS_ACCOUNT, "acct-1", percentBps = 7_000),
                link("l-2", "g-2", PassbookSavingsGoalLinkType.SMS_ACCOUNT, "acct-1", percentBps = 7_000),
            )
        val results =
            PassbookSavingsGoalCalculator.evaluateAll(
                goals = listOf(g1, g2),
                contributions = emptyList(),
                links = links,
                smsAccounts = listOf(smsAccount("acct-1", balancePaise = 10_000_000L)),
                manualAccounts = emptyList(),
                transactions = emptyList(),
                transactionAnnotations = emptyMap(),
                referenceTimeMillis = now,
            )

        val totalAllocatedAcrossGoals =
            results.sumOf { progress ->
                progress.sourceBreakdowns
                    .filter { it.link.linkType != PassbookSavingsGoalLinkType.TAG_RULE }
                    .sumOf { it.contributedPaise }
            }
        assertTrue(
            "Total allocated across goals ($totalAllocatedAcrossGoals) must not exceed source balance (10_000_000)",
            totalAllocatedAcrossGoals <= 10_000_000L,
        )
        assertEquals(10_000_000L, totalAllocatedAcrossGoals)
        assertTrue("Both goals should expose isOverAllocated=true", results.all { it.isOverAllocated })
    }

    @Test
    fun `deduplicates transactions matched by multiple tag rules on the same goal`() {
        val g1 = goal(id = "g-1", name = "Vacation")
        val links =
            listOf(
                link("l-1", "g-1", PassbookSavingsGoalLinkType.TAG_RULE, "vacation"),
                link("l-2", "g-1", PassbookSavingsGoalLinkType.TAG_RULE, "travel"),
            )
        val results =
            PassbookSavingsGoalCalculator.evaluateAll(
                goals = listOf(g1),
                contributions = emptyList(),
                links = links,
                smsAccounts = emptyList(),
                manualAccounts = emptyList(),
                transactions = listOf(txn("t-1", 400_000L)),
                transactionAnnotations =
                    mapOf(
                        "t-1" to TransactionAnnotation(transactionId = "t-1", tags = listOf("vacation", "travel")),
                    ),
                referenceTimeMillis = now,
            )

        assertEquals(
            400_000L,
            results
                .first()
                .sourceBreakdowns
                .filter { it.link.linkType == PassbookSavingsGoalLinkType.TAG_RULE }
                .sumOf { it.contributedPaise },
        )
        assertEquals(400_000L, results.first().savedPaise)
    }

    @Test
    fun `ignores liabilities, hidden manual accounts, and mismatched currencies`() {
        val usdGoal = goal(id = "g-usd", name = "USD Buffer", currencyCode = "USD")
        val links =
            listOf(
                link("l-sms", "g-usd", PassbookSavingsGoalLinkType.SMS_ACCOUNT, "acct-inr"),
                link("l-liab", "g-usd", PassbookSavingsGoalLinkType.MANUAL_ACCOUNT, "man-loan"),
                link("l-hidden", "g-usd", PassbookSavingsGoalLinkType.MANUAL_ACCOUNT, "man-hidden"),
                link("l-usd", "g-usd", PassbookSavingsGoalLinkType.MANUAL_ACCOUNT, "man-usd"),
            )
        val results =
            PassbookSavingsGoalCalculator.evaluateAll(
                goals = listOf(usdGoal),
                contributions = emptyList(),
                links = links,
                smsAccounts = listOf(smsAccount("acct-inr", balancePaise = 5_000_000L)),
                manualAccounts =
                    listOf(
                        manualAsset(
                            "man-loan",
                            "Loan",
                            balancePaise = 2_000_000L,
                            currencyCode = "USD",
                            side = PassbookManualAccountSide.LIABILITY,
                        ),
                        manualAsset("man-hidden", "Hidden", balancePaise = 3_000_000L, currencyCode = "USD", isHidden = true),
                        manualAsset("man-usd", "USD Savings", balancePaise = 4_000_000L, currencyCode = "USD"),
                    ),
                transactions = emptyList(),
                transactionAnnotations = emptyMap(),
                referenceTimeMillis = now,
            )

        assertEquals(
            4_000_000L,
            results
                .first()
                .sourceBreakdowns
                .filter { it.link.linkType != PassbookSavingsGoalLinkType.TAG_RULE }
                .sumOf { it.contributedPaise },
        )
    }

    @Test
    fun `in-memory store persists links on create, update, setGoalLinks, and cascades delete`() {
        val store = InMemoryPassbookSavingsGoalStore(clockMillis = { now })
        val created =
            store.createGoal(
                name = "House Downpayment",
                targetAmountPaise = 50_000_000L,
                links =
                    listOf(
                        PassbookSavingsGoalLinkInput(
                            linkType = PassbookSavingsGoalLinkType.SMS_ACCOUNT,
                            targetId = "acct-1",
                            allocationPercentBps = 5_000,
                        ),
                    ),
            )
        assertNotNull(created)
        val goalId = created!!.goalId

        assertEquals(1, store.links.value.size)
        assertEquals(
            goalId,
            store.links.value
                .first()
                .goalId,
        )
        assertEquals(
            5_000,
            store.links.value
                .first()
                .allocationPercentBps,
        )

        store.setGoalLinks(
            goalId = goalId,
            links =
                listOf(
                    PassbookSavingsGoalLinkInput(
                        linkType = PassbookSavingsGoalLinkType.TAG_RULE,
                        targetId = "house",
                    ),
                ),
        )
        assertEquals(1, store.links.value.size)
        assertEquals(
            PassbookSavingsGoalLinkType.TAG_RULE,
            store.links.value
                .first()
                .linkType,
        )
        assertEquals(
            "house",
            store.links.value
                .first()
                .targetId,
        )

        store.deleteGoal(goalId)
        assertTrue(store.goals.value.isEmpty())
        assertTrue(store.links.value.isEmpty())
    }

    @Test
    fun `toDraft and validateSavingsGoalLinkDrafts preserve zero-decimal JPY cap without 100x scaling`() {
        val jpyLink =
            link(
                id = "l-jpy",
                goalId = "g-jpy",
                linkType = PassbookSavingsGoalLinkType.MANUAL_ACCOUNT,
                targetId = "man-jpy",
                capPaise = 10_000L,
            )

        val draft = jpyLink.toDraft(currencyCode = "JPY")
        assertEquals("10000", draft.capRupeesInput)

        val unchangedValidation = validateSavingsGoalLinkDrafts(drafts = listOf(draft), currencyCode = "JPY")
        assertTrue(unchangedValidation.isValid)
        assertEquals(10_000L, unchangedValidation.inputs.single().allocationCapPaise)

        val reenteredValidation =
            validateSavingsGoalLinkDrafts(
                drafts = listOf(draft.copy(capRupeesInput = "10000", hasEditedCap = true)),
                currencyCode = "JPY",
            )
        assertTrue(reenteredValidation.isValid)
        assertEquals(10_000L, reenteredValidation.inputs.single().allocationCapPaise)
    }

    @Test
    fun `validateSavingsGoalLinkDrafts rejects fractional KRW cap and parses currency-prefixed KRW and USD caps`() {
        val krwFractionalDraft =
            PassbookSavingsGoalLinkDraft(
                linkType = PassbookSavingsGoalLinkType.MANUAL_ACCOUNT,
                targetId = "man-krw",
                capRupeesInput = "10000.5",
                hasEditedCap = true,
            )
        val krwFractionalResult =
            validateSavingsGoalLinkDrafts(
                drafts = listOf(krwFractionalDraft),
                currencyCode = "KRW",
            )
        assertFalse(krwFractionalResult.isValid)
        assertEquals("man-krw", krwFractionalResult.capErrorTargetId)

        val krwPrefixedDraft =
            PassbookSavingsGoalLinkDraft(
                linkType = PassbookSavingsGoalLinkType.MANUAL_ACCOUNT,
                targetId = "man-krw",
                capRupeesInput = "KRW 50000",
                hasEditedCap = true,
            )
        val krwPrefixedResult =
            validateSavingsGoalLinkDrafts(
                drafts = listOf(krwPrefixedDraft),
                currencyCode = "KRW",
            )
        assertTrue(krwPrefixedResult.isValid)
        assertEquals(50_000L, krwPrefixedResult.inputs.single().allocationCapPaise)

        val usdSymbolDraft =
            PassbookSavingsGoalLinkDraft(
                linkType = PassbookSavingsGoalLinkType.MANUAL_ACCOUNT,
                targetId = "man-usd",
                capRupeesInput = "$250.50",
                hasEditedCap = true,
            )
        val usdSymbolResult =
            validateSavingsGoalLinkDrafts(
                drafts = listOf(usdSymbolDraft),
                currencyCode = "USD",
            )
        assertTrue(usdSymbolResult.isValid)
        assertEquals(25_050L, usdSymbolResult.inputs.single().allocationCapPaise)
    }
}
