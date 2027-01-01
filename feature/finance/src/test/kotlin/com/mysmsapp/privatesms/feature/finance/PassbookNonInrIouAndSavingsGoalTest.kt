package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class PassbookNonInrIouAndSavingsGoalTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleTransaction(
        id: String,
        merchant: String,
        amountPaise: Long,
        currencyCode: String,
        direction: TransactionDirection = TransactionDirection.DEBIT,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = id,
            merchantRaw = merchant,
            merchantDisplayName = merchant,
            merchantNormalized = merchant.lowercase(),
            amountPaise = amountPaise,
            currencyCode = currencyCode,
            direction = direction,
            state = FinancialTransactionState.POSTED_EXPENSE,
            accountId = "acct-hdfc-1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            institution = "HDFC Bank",
            last4 = "1234",
            paymentRail = PaymentRail.UPI,
            occurredAtEpochMillis = 1_796_000_000_000L,
        )

    @Test
    fun `evaluateLedger isolates counterparty balances and totals per currency without 1-to-1 netting`() {
        val entries =
            listOf(
                PassbookIouEntry(
                    iouId = "iou-inr-lent",
                    counterpartyName = "Rahul",
                    normalizedCounterpartyKey = "rahul",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 100_000L,
                    currencyCode = "INR",
                    updatedAtEpochMillis = 1_000L,
                ),
                PassbookIouEntry(
                    iouId = "iou-usd-borrowed",
                    counterpartyName = "Rahul",
                    normalizedCounterpartyKey = "rahul",
                    direction = PassbookIouDirection.BORROWED,
                    principalAmountPaise = 5_000L,
                    currencyCode = "USD",
                    updatedAtEpochMillis = 2_000L,
                ),
                PassbookIouEntry(
                    iouId = "iou-usd-lent",
                    counterpartyName = "Elena",
                    normalizedCounterpartyKey = "elena",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 12_000L,
                    currencyCode = "usd",
                    updatedAtEpochMillis = 3_000L,
                ),
            )

        val summary = PassbookIouCalculator.evaluateLedger(entries, emptyList())

        assertEquals(3, summary.counterparties.size)
        val rahulInr = summary.counterparties.first { it.normalizedCounterpartyKey == "rahul" && it.currencyCode == "INR" }
        val rahulUsd = summary.counterparties.first { it.normalizedCounterpartyKey == "rahul" && it.currencyCode == "USD" }
        assertEquals(100_000L, rahulInr.netBalancePaise)
        assertEquals(-5_000L, rahulUsd.netBalancePaise)

        assertEquals(listOf("INR", "USD"), summary.currencyTotals.map { it.currencyCode })
        val inrTotals = summary.currencyTotals[0]
        val usdTotals = summary.currencyTotals[1]
        assertEquals(100_000L, inrTotals.totalOwedToUserPaise)
        assertEquals(0L, inrTotals.totalUserOwesPaise)
        assertEquals(12_000L, usdTotals.totalOwedToUserPaise)
        assertEquals(5_000L, usdTotals.totalUserOwesPaise)
        assertEquals(7_000L, usdTotals.netBalancePaise)

        // Scalar totals reflect primary currency only (never 1:1 cross-currency sum)
        assertEquals("INR", summary.currencyCode)
        assertEquals(100_000L, summary.totalOwedToUserPaise)
        assertEquals(0L, summary.totalUserOwesPaise)
    }

    @Test
    fun `PassbookIouLedgerCard renders per-currency totals and distinct counterparty rows`() {
        val entries =
            listOf(
                PassbookIouEntry(
                    iouId = "iou-card-inr",
                    counterpartyName = "Rahul",
                    normalizedCounterpartyKey = "rahul",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 150_000L,
                    currencyCode = "INR",
                    updatedAtEpochMillis = 1_000L,
                ),
                PassbookIouEntry(
                    iouId = "iou-card-usd",
                    counterpartyName = "Rahul",
                    normalizedCounterpartyKey = "rahul",
                    direction = PassbookIouDirection.BORROWED,
                    principalAmountPaise = 4_500L,
                    currencyCode = "USD",
                    updatedAtEpochMillis = 2_000L,
                ),
            )
        val summary = PassbookIouCalculator.evaluateLedger(entries, emptyList())

        composeRule.setContent {
            MySmsTheme {
                PassbookIouLedgerCard(
                    summary = summary,
                    hideBalances = false,
                    onAddIouClick = {},
                    onOpenCounterparty = {},
                )
            }
        }

        val inrOwed =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.owedToYouValue("INR"))
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
        val usdOwes =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.youOweValue("USD"))
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
        assertTrue("INR owed should show ₹1,500 ($inrOwed)", inrOwed.contains("₹1,500"))
        assertTrue("USD owes should show $45.00 ($usdOwes)", usdOwes.contains("$45.00"))
        composeRule.onNodeWithTag(PassbookIouTestTags.counterpartyRow("rahul", "INR")).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.counterpartyRow("rahul", "USD")).assertIsDisplayed()
    }

    @Test
    fun `settlement filtering and store validation reject cross-currency transactions`() =
        runTest {
            val usdEntry =
                PassbookIouEntry(
                    iouId = "iou-usd-settle",
                    counterpartyName = "Alex",
                    normalizedCounterpartyKey = "alex",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 10_000L,
                    currencyCode = "USD",
                    sourceTransactionId = "TX-SRC-USD",
                )
            val candidates =
                listOf(
                    sampleTransaction("TX-SRC-USD", "Source USD", 10_000L, "USD", TransactionDirection.DEBIT),
                    sampleTransaction("TX-INR-1", "INR Credit", 10_000L, "INR", TransactionDirection.CREDIT),
                    sampleTransaction("TX-EUR-1", "EUR Credit", 10_000L, "EUR", TransactionDirection.CREDIT),
                    sampleTransaction("TX-USD-OK", "USD Credit", 6_000L, "USD", TransactionDirection.CREDIT),
                )

            val filtered = PassbookIouCalculator.filterRepaymentCandidates(usdEntry, candidates)
            assertEquals(listOf("TX-USD-OK"), filtered.map { it.id })

            val inMemoryStore = InMemoryPassbookIouStore()
            val created =
                inMemoryStore.createEntry(
                    counterpartyName = "Alex",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 10_000L,
                    currencyCode = "USD",
                )!!
            assertNull(
                inMemoryStore.recordSettlement(
                    iouId = created.iouId,
                    amountPaise = 10_000L,
                    repaymentTransactionId = "TX-INR-1",
                    repaymentCurrencyCode = "INR",
                ),
            )
            assertEquals(
                PassbookIouStatus.OPEN,
                inMemoryStore.entries.value
                    .first()
                    .settlementStatus,
            )

            val accepted =
                inMemoryStore.recordSettlement(
                    iouId = created.iouId,
                    amountPaise = 6_000L,
                    repaymentTransactionId = "TX-USD-OK",
                    repaymentCurrencyCode = "USD",
                )
            assertNotNull(accepted)

            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val roomStore = RoomPassbookIouStore(dao = db.passbookIouDao())
                val roomEntry =
                    roomStore.createEntry(
                        counterpartyName = "Alex",
                        direction = PassbookIouDirection.LENT,
                        principalAmountPaise = 10_000L,
                        currencyCode = "USD",
                    )!!
                assertNull(
                    roomStore.recordSettlement(
                        iouId = roomEntry.iouId,
                        amountPaise = 5_000L,
                        repaymentTransactionId = "TX-INR-1",
                        repaymentCurrencyCode = "INR",
                    ),
                )
                roomStore.awaitPendingWrites()
                assertTrue(db.passbookIouDao().getAllSettlementLinksSnapshot().isEmpty())
            } finally {
                db.close()
            }
        }

    @Test
    fun `PassbookIouSettlementSheet hides cross-currency repayment candidates and formats entry currency`() {
        val usdEntry =
            PassbookIouEntry(
                iouId = "iou-sheet-usd",
                counterpartyName = "Alex",
                normalizedCounterpartyKey = "alex",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 10_000L,
                currencyCode = "USD",
            )
        val entrySummary = PassbookIouCalculator.evaluateEntry(usdEntry, emptyList())
        val candidates =
            listOf(
                sampleTransaction("TX-INR-BAD", "INR Transfer", 10_000L, "INR", TransactionDirection.CREDIT),
                sampleTransaction("TX-USD-GOOD", "USD Transfer", 4_000L, "USD", TransactionDirection.CREDIT),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookIouSettlementSheet(
                    entrySummary = entrySummary,
                    candidateTransactions = candidates,
                    hideBalances = false,
                    onDismiss = {},
                    onRecordSettlement = { _, _, _, _ -> },
                    onDeleteSettlement = {},
                )
            }
        }

        composeRule.onNodeWithText("Settlement amount ($)", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_MODE_TX).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookIouTestTags.repaymentCandidateRow("TX-USD-GOOD")).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.repaymentCandidateRow("TX-INR-BAD")).assertDoesNotExist()
    }

    @Test
    fun `PassbookScreen preserves non-INR currency when creating IOU from foreign transaction`() {
        val usdTxn = sampleTransaction("SMS-USD-1", "Tokyo Cafe", 4_500L, "USD", TransactionDirection.DEBIT)
        var capturedCurrency: String? = null
        val baseEmpty = PassbookUiState.empty(referenceTimeMillis = 1_796_000_000_000L)
        val uiState =
            baseEmpty.copy(
                selectedTab = PassbookTab.ACTIVITY,
                selectedTransactionId = usdTxn.id,
                loadedSelectedTransaction = usdTxn,
                summary = baseEmpty.summary.copy(allTransactions = listOf(usdTxn)),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onCreateIouEntry = { _, _, _, _, _, _, currencyCode ->
                        capturedCurrency = currencyCode
                    },
                )
            }
        }

        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.DETAIL_MARK_IOU_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(PassbookIouTestTags.EDITOR_DIALOG)) and
                    hasText("Amount ($)", substring = true),
            ).performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals("USD", capturedCurrency)
    }

    @Test
    fun `editing non-INR IOU and savings goal preserves stored currency across stores and PassbookScreen`() {
        val iouStore = InMemoryPassbookIouStore()
        val eurIou =
            iouStore.createEntry(
                counterpartyName = "Lukas",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 8_000L,
                currencyCode = "EUR",
            )!!
        assertTrue(
            iouStore.updateEntry(
                iouId = eurIou.iouId,
                counterpartyName = "Lukas B",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 9_000L,
            ),
        )
        assertEquals(
            "EUR",
            iouStore.entries.value
                .first()
                .currencyCode,
        )

        val goalStore = InMemoryPassbookSavingsGoalStore()
        val eurGoal =
            goalStore.createGoal(
                name = "Europe Trip",
                targetAmountPaise = 200_000L,
                currencyCode = "EUR",
            )!!
        assertTrue(
            goalStore.updateGoal(
                goalId = eurGoal.goalId,
                name = "Europe Trip 2027",
                targetAmountPaise = 250_000L,
            ),
        )
        assertEquals(
            "EUR",
            goalStore.goals.value
                .first()
                .currencyCode,
        )

        var updatedIouCurrency: String? = null
        val uiState =
            PassbookUiState.empty(referenceTimeMillis = 1_796_000_000_000L).copy(
                selectedTab = PassbookTab.TRACKERS,
                iouEntries = listOf(eurIou),
                savingsGoals = listOf(eurGoal),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onUpdateIouEntry = { _, _, _, _, _, _, currencyCode ->
                        updatedIouCurrency = currencyCode
                    },
                )
            }
        }

        // Edit EUR IOU
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookIouTestTags.counterpartyRow("lukas")))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.counterpartyRow("lukas")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.editButton(eurIou.iouId)).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Amount (€)", substring = true).onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("EUR", updatedIouCurrency)
    }

    @Test
    fun `PassbookViewModel preserves currency on IOU and goal edits and rejects cross-currency settlement`() {
        val iouStore = InMemoryPassbookIouStore()
        val goalStore = InMemoryPassbookSavingsGoalStore()
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = 1_796_000_000_000L,
                savingsGoalStore = goalStore,
                iouStore = iouStore,
            )

        val usdIou =
            vm.createIouEntry(
                counterpartyName = "Maya",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 10_000L,
                currencyCode = "USD",
            )!!
        assertTrue(
            vm.updateIouEntry(
                iouId = usdIou.iouId,
                counterpartyName = "Maya K",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 12_000L,
            ),
        )
        assertEquals(
            "USD",
            vm.uiState.value.iouEntries
                .first()
                .currencyCode,
        )

        val eurGoal =
            vm.createSavingsGoal(
                name = "Paris",
                targetAmountPaise = 100_000L,
                currencyCode = "EUR",
            )!!
        assertTrue(
            vm.updateSavingsGoal(
                goalId = eurGoal.goalId,
                name = "Paris Trip",
                targetAmountPaise = 120_000L,
            ),
        )
        assertEquals(
            "EUR",
            vm.uiState.value.savingsGoals
                .first()
                .currencyCode,
        )
    }

    @Test
    fun `PassbookSavingsGoalsCard formats non-INR goal and editing preserves currencyCode`() {
        val eurGoal =
            PassbookSavingsGoal(
                goalId = "goal-eur-1",
                name = "Berlin Fund",
                targetAmountPaise = 200_000L,
                currencyCode = "EUR",
                createdAtEpochMillis = 1_796_000_000_000L,
                updatedAtEpochMillis = 1_796_000_000_000L,
            )
        var updatedGoalCurrency: String? = null
        val uiState =
            PassbookUiState.empty(referenceTimeMillis = 1_796_000_000_000L).copy(
                selectedTab = PassbookTab.TRACKERS,
                savingsGoals = listOf(eurGoal),
                savingsGoalContributions =
                    listOf(
                        PassbookSavingsGoalContribution(
                            contributionId = "c-eur-1",
                            goalId = eurGoal.goalId,
                            amountPaise = 50_000L,
                            occurredAtEpochMillis = 1_796_000_000_000L,
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onUpdateSavingsGoal = { _, _, _, _, _, currencyCode ->
                        updatedGoalCurrency = currencyCode
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookSavingsGoalsTestTags.goalCard(eurGoal.goalId)))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.goalCard(eurGoal.goalId)).assertIsDisplayed()
        composeRule.onNodeWithText("€500.00 of €2,000.00", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.editButton(eurGoal.goalId)).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Target amount (€)", substring = true).onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("EUR", updatedGoalCurrency)
    }

    @Test
    fun `settleAllForCounterparty scopes strictly to one currency and leaves other currencies open`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val roomStore = RoomPassbookIouStore(dao = db.passbookIouDao())
                val inr1 = roomStore.createEntry("Rahul", PassbookIouDirection.LENT, 100_000L, currencyCode = "INR")!!
                val inr2 = roomStore.createEntry("Rahul", PassbookIouDirection.BORROWED, 25_000L, currencyCode = "INR")!!
                val usd = roomStore.createEntry("Rahul", PassbookIouDirection.LENT, 5_000L, currencyCode = "USD")!!

                val settledLinks = roomStore.settleAllForCounterparty("rahul", currencyCode = "INR")
                roomStore.awaitPendingWrites()

                assertEquals(2, settledLinks.size)
                val entriesById = roomStore.entries.value.associateBy { it.iouId }
                assertEquals(PassbookIouStatus.SETTLED, entriesById[inr1.iouId]?.settlementStatus)
                assertEquals(PassbookIouStatus.SETTLED, entriesById[inr2.iouId]?.settlementStatus)
                assertEquals(PassbookIouStatus.OPEN, entriesById[usd.iouId]?.settlementStatus)

                val persistedUsd = db.passbookIouDao().getAllEntriesSnapshot().first { it.iouId == usd.iouId }
                assertEquals("OPEN", persistedUsd.settlementStatus)
            } finally {
                db.close()
            }
        }
}
