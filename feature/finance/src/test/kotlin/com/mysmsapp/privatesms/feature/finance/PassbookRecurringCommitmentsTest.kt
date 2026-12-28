package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookRecurringCommitmentsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun epochOf(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()

    @Suppress("LongParameterList")
    private fun sampleDebit(
        id: String,
        merchant: String,
        amountPaise: Long,
        occurredAtEpochMillis: Long,
        isAutoPayMatched: Boolean = false,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
        accountId: String = "acct-hdfc-4321",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            state = state,
            direction = TransactionDirection.DEBIT,
            amountPaise = amountPaise,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = if (isAutoPayMatched) PaymentRail.UPI_AUTOPAY else PaymentRail.UPI,
            pairedSourceSmsId = if (isAutoPayMatched) "notice-$id" else null,
        )

    private fun sampleSummary(
        monthLabel: String,
        settled: List<FinancialTransaction>,
        openMandates: List<FinancialTransaction> = emptyList(),
        netSpendPaise: Long = 0L,
    ): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = monthLabel,
            netSpendPaise = netSpendPaise,
            settledExpenseCount = settled.size,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = emptyList(),
            openUpcomingMandates = openMandates,
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = settled,
            allTransactions = settled + openMandates,
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )

    private val defaultCategorizer: (FinancialTransaction) -> PassbookResolvedCategory = { txn ->
        val cat = PassbookExpenseCategorizer.categorize(txn)
        PassbookResolvedCategory(
            key = PassbookCategoryKey.of(cat),
            label = cat.label,
            builtIn = cat,
        )
    }

    @Test
    fun categorizer_classifiesIndianEmiAndSipMerchantsAndPreservesOverridesAndRules() {
        val bajajEmi = sampleDebit("emi-1", "Bajaj Finserv EMI", 450_000L, epochOf(2026, 10, 5), isAutoPayMatched = true)
        val licHousing = sampleDebit("emi-2", "LIC Housing Finance", 2_500_000L, epochOf(2026, 10, 5))
        val growwSip = sampleDebit("sip-1", "Groww Mutual Fund SIP", 500_000L, epochOf(2026, 10, 10), isAutoPayMatched = true)
        val zerodhaCoin = sampleDebit("sip-2", "Coin by Zerodha", 1_000_000L, epochOf(2026, 10, 10))
        val insurancePremium = sampleDebit("bill-1", "HDFC Ergo Insurance Premium", 300_000L, epochOf(2026, 10, 12))

        assertEquals(PassbookExpenseCategory.EMI_AND_LOANS, PassbookExpenseCategorizer.categorize(bajajEmi))
        assertEquals(PassbookExpenseCategory.EMI_AND_LOANS, PassbookExpenseCategorizer.categorize(licHousing))
        assertEquals(PassbookExpenseCategory.SIP_AND_INVESTMENTS, PassbookExpenseCategorizer.categorize(growwSip))
        assertEquals(PassbookExpenseCategory.SIP_AND_INVESTMENTS, PassbookExpenseCategorizer.categorize(zerodhaCoin))
        // Word-boundary check: "premium" must NOT falsely match "emi"
        assertEquals(PassbookExpenseCategory.BILLS_AND_UTILITIES, PassbookExpenseCategorizer.categorize(insurancePremium))

        // Manual override and merchant rule precedence are strictly preserved
        val customRuleMap =
            mapOf(
                PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(growwSip) to
                    PassbookCategoryKey.of(PassbookExpenseCategory.OTHER),
            )
        assertEquals(
            PassbookCategoryKey.of(PassbookExpenseCategory.OTHER),
            PassbookExpenseCategorizer.categorizeKey(growwSip, merchantRules = customRuleMap),
        )
        assertEquals(
            PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
            PassbookExpenseCategorizer.categorizeKey(
                growwSip,
                categoryOverrideKey = PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
                merchantRules = customRuleMap,
            ),
        )
    }

    @Test
    fun cadenceEngine_infersMonthlyQuarterlyAnnualAndIrregularCadences() {
        assertEquals(
            PassbookRecurringCadence.MONTHLY,
            PassbookRecurringCommitmentsEngine.inferCadenceFromSortedEpochs(
                listOf(epochOf(2026, 8, 5), epochOf(2026, 9, 5), epochOf(2026, 10, 5)),
            ),
        )
        assertEquals(
            PassbookRecurringCadence.QUARTERLY,
            PassbookRecurringCommitmentsEngine.inferCadenceFromSortedEpochs(
                listOf(epochOf(2026, 1, 15), epochOf(2026, 4, 15), epochOf(2026, 7, 15)),
            ),
        )
        assertEquals(
            PassbookRecurringCadence.ANNUAL,
            PassbookRecurringCommitmentsEngine.inferCadenceFromSortedEpochs(
                listOf(epochOf(2025, 6, 1), epochOf(2026, 6, 1)),
            ),
        )
        assertEquals(
            PassbookRecurringCadence.IRREGULAR,
            PassbookRecurringCommitmentsEngine.inferCadenceFromSortedEpochs(
                listOf(epochOf(2026, 1, 1), epochOf(2026, 1, 12), epochOf(2026, 3, 25)),
            ),
        )
        assertEquals(
            PassbookRecurringCadence.IRREGULAR,
            PassbookRecurringCommitmentsEngine.inferCadenceFromSortedEpochs(emptyList()),
        )
        assertEquals(
            PassbookRecurringCadence.IRREGULAR,
            PassbookRecurringCommitmentsEngine.inferCadenceFromSortedEpochs(listOf(epochOf(2026, 1, 1))),
        )
    }

    @Test
    fun cadenceEngine_projectsNextDebitFromOpenMandateFirstAndCycleOtherwise() {
        val lastDebit = epochOf(2026, 10, 5)
        val openMandateDue = epochOf(2026, 11, 7)

        // Open 24h RBI mandate takes precedence over inferred cycle
        assertEquals(
            openMandateDue,
            PassbookRecurringCommitmentsEngine.projectNextDebitEpochMillis(
                lastDebitEpochMillis = lastDebit,
                cadence = PassbookRecurringCadence.MONTHLY,
                openMandateEpochMillis = openMandateDue,
            ),
        )

        // Without an open mandate, projects by +1 month / +3 months / +1 year
        assertEquals(
            epochOf(2026, 11, 5),
            PassbookRecurringCommitmentsEngine.projectNextDebitEpochMillis(
                lastDebitEpochMillis = lastDebit,
                cadence = PassbookRecurringCadence.MONTHLY,
            ),
        )
        assertEquals(
            epochOf(2027, 1, 5),
            PassbookRecurringCommitmentsEngine.projectNextDebitEpochMillis(
                lastDebitEpochMillis = lastDebit,
                cadence = PassbookRecurringCadence.QUARTERLY,
            ),
        )
        assertEquals(
            epochOf(2027, 10, 5),
            PassbookRecurringCommitmentsEngine.projectNextDebitEpochMillis(
                lastDebitEpochMillis = lastDebit,
                cadence = PassbookRecurringCadence.ANNUAL,
            ),
        )

        // Paused, cancelled, or completed (0 remaining installments) commitments project no next debit
        assertNull(
            PassbookRecurringCommitmentsEngine.projectNextDebitEpochMillis(
                lastDebitEpochMillis = lastDebit,
                cadence = PassbookRecurringCadence.MONTHLY,
                lifecycleState = PassbookCommitmentLifecycleState.PAUSED,
            ),
        )
        assertNull(
            PassbookRecurringCommitmentsEngine.projectNextDebitEpochMillis(
                lastDebitEpochMillis = lastDebit,
                cadence = PassbookRecurringCadence.MONTHLY,
                remainingInstallments = 0,
            ),
        )
    }

    @Test
    fun cadenceEngine_projectsEarlyMorningIstDebitsOnCorrectCalendarDay() {
        val indiaZone = ZoneId.of("Asia/Kolkata")
        val mar1EarlyIst =
            LocalDateTime
                .of(2026, 3, 1, 0, 30)
                .atZone(indiaZone)
                .toInstant()
                .toEpochMilli()

        val expectedApr1EarlyIst =
            LocalDateTime
                .of(2026, 4, 1, 0, 30)
                .atZone(indiaZone)
                .toInstant()
                .toEpochMilli()
        val expectedJun1EarlyIst =
            LocalDateTime
                .of(2026, 6, 1, 0, 30)
                .atZone(indiaZone)
                .toInstant()
                .toEpochMilli()
        val expectedNextYearEarlyIst =
            LocalDateTime
                .of(2027, 3, 1, 0, 30)
                .atZone(indiaZone)
                .toInstant()
                .toEpochMilli()

        assertEquals(
            expectedApr1EarlyIst,
            PassbookRecurringCommitmentsEngine.projectNextDebitEpochMillis(
                lastDebitEpochMillis = mar1EarlyIst,
                cadence = PassbookRecurringCadence.MONTHLY,
            ),
        )
        assertEquals(
            expectedJun1EarlyIst,
            PassbookRecurringCommitmentsEngine.projectNextDebitEpochMillis(
                lastDebitEpochMillis = mar1EarlyIst,
                cadence = PassbookRecurringCadence.QUARTERLY,
            ),
        )
        assertEquals(
            expectedNextYearEarlyIst,
            PassbookRecurringCommitmentsEngine.projectNextDebitEpochMillis(
                lastDebitEpochMillis = mar1EarlyIst,
                cadence = PassbookRecurringCadence.ANNUAL,
            ),
        )
        assertNull(
            PassbookRecurringCommitmentsEngine.projectNextDebitEpochMillis(
                lastDebitEpochMillis = mar1EarlyIst,
                cadence = PassbookRecurringCadence.IRREGULAR,
            ),
        )
    }

    @Test
    fun cadenceEngine_detectsPriceIncreaseDecreaseAndComputesGroupedOutflows() {
        val settled =
            listOf(
                sampleDebit("n-1", "Netflix", 64_900L, epochOf(2026, 10, 10), isAutoPayMatched = true),
                sampleDebit("n-2", "Netflix", 74_900L, epochOf(2026, 11, 10), isAutoPayMatched = true),
                sampleDebit("s-1", "Groww SIP", 500_000L, epochOf(2026, 10, 15)),
                sampleDebit("s-2", "Groww SIP", 450_000L, epochOf(2026, 11, 15)),
                sampleDebit("e-1", "Bajaj Finserv EMI", 1_200_000L, epochOf(2026, 10, 5)),
                sampleDebit("e-2", "Bajaj Finserv EMI", 1_200_000L, epochOf(2026, 11, 5)),
            )
        val summary = sampleSummary(monthLabel = "Nov 2026", settled = settled)
        val novBounds = SmsDateFormatter.monthEpochBounds(YearMonth.of(2026, 11))
        val result =
            PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(
                summary = summary,
                periodBounds = novBounds,
                selectedAccountId = null,
                categorizer = defaultCategorizer,
            )

        val netflix = result.items.first { it.merchantKey == "netflix" }
        assertEquals(PassbookCommitmentKind.SUBSCRIPTION, netflix.commitmentKind)
        assertEquals(PassbookRecurringCadence.MONTHLY, netflix.cadence)
        assertNotNull(netflix.priceChange)
        assertTrue(netflix.priceChange!!.isIncrease)
        assertEquals(10_000L, netflix.priceChange!!.deltaPaise)
        assertEquals(15, netflix.priceChange!!.deltaPercent)
        assertEquals(epochOf(2026, 12, 10), netflix.projectedNextDebitEpochMillis)

        val groww = result.items.first { it.merchantKey == "groww sip" }
        assertEquals(PassbookCommitmentKind.SIP, groww.commitmentKind)
        assertNotNull(groww.priceChange)
        assertFalse(groww.priceChange!!.isIncrease)
        assertEquals(-50_000L, groww.priceChange!!.deltaPaise)
        assertEquals(-10, groww.priceChange!!.deltaPercent)

        val bajaj = result.items.first { it.merchantKey == "bajaj finserv emi" }
        assertEquals(PassbookCommitmentKind.EMI, bajaj.commitmentKind)
        assertNull(bajaj.priceChange)

        assertEquals(74_900L + 450_000L + 1_200_000L, result.totalMonthlyPaise)
        assertEquals((74_900L + 450_000L + 1_200_000L) * 12L, result.totalAnnualizedPaise)
        assertEquals(
            listOf(PassbookCommitmentKind.SUBSCRIPTION, PassbookCommitmentKind.EMI, PassbookCommitmentKind.SIP),
            result.groupedSections.map { it.kind },
        )
    }

    @Test
    fun roomStore_persistsAcrossRestartsAndClearsOnDatabaseErasure() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val store =
                    RoomPassbookRecurringCommitmentStore(
                        dao = db.passbookRecurringCommitmentDao(),
                        ioDispatcher = dispatcher,
                        clockMillis = { 1_800_000_000_000L },
                    )
                advanceUntilIdle()

                store.setLifecycleState("netflix", PassbookCommitmentLifecycleState.CANCELLED)
                store.setRemainingInstallments("bajaj finserv emi", 18)
                advanceUntilIdle()

                // Simulate app restart with a fresh store instance reading from the same Room DB
                val restartedStore =
                    RoomPassbookRecurringCommitmentStore(
                        dao = db.passbookRecurringCommitmentDao(),
                        ioDispatcher = dispatcher,
                    )
                advanceUntilIdle()

                assertEquals(
                    PassbookCommitmentLifecycleState.CANCELLED,
                    restartedStore.overrides.value["netflix"]?.lifecycleState,
                )
                assertEquals(
                    18,
                    restartedStore.overrides.value["bajaj finserv emi"]?.remainingInstallments,
                )

                // Simulate full database erasure
                db.clearAllTables()
                DatabaseDataErasureNotifier.notifyAllAppDataErased()
                advanceUntilIdle()

                assertTrue(store.overrides.value.isEmpty())
                assertTrue(restartedStore.overrides.value.isEmpty())
                assertTrue(db.passbookRecurringCommitmentDao().getAllSnapshot().isEmpty())
            } finally {
                db.close()
            }
        }

    @Test
    fun viewModel_updatesOutflowsWhenCommitmentPausedCancelledAndSetsEmiCountdown() =
        runTest {
            val store = InMemoryPassbookRecurringCommitmentStore()
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = epochOf(2026, 11, 20),
                    recurringCommitmentStore = store,
                )
            val settled =
                listOf(
                    sampleDebit("n-1", "Netflix", 64_900L, epochOf(2026, 10, 10), isAutoPayMatched = true),
                    sampleDebit("n-2", "Netflix", 64_900L, epochOf(2026, 11, 10), isAutoPayMatched = true),
                    sampleDebit("e-1", "Bajaj Finserv EMI", 1_000_000L, epochOf(2026, 10, 5)),
                    sampleDebit("e-2", "Bajaj Finserv EMI", 1_000_000L, epochOf(2026, 11, 5)),
                )
            val stateWithSummary =
                vm.uiState.value.copy(
                    summary = sampleSummary(monthLabel = "Nov 2026", settled = settled, netSpendPaise = 1_064_900L),
                )
            val initialSummary = stateWithSummary.recurringBillsSummary
            assertEquals(1_064_900L, initialSummary.totalMonthlyPaise)
            assertEquals(2, initialSummary.activeCount)

            vm.setRecurringCommitmentLifecycleState("netflix", PassbookCommitmentLifecycleState.CANCELLED)
            vm.setRecurringCommitmentRemainingInstallments("bajaj finserv emi", 9)

            val updatedState =
                stateWithSummary.copy(
                    recurringCommitmentOverrides = vm.uiState.value.recurringCommitmentOverrides,
                )
            val updatedSummary = updatedState.recurringBillsSummary
            assertEquals(1_000_000L, updatedSummary.totalMonthlyPaise)
            assertEquals(12_000_000L, updatedSummary.totalAnnualizedPaise)
            assertEquals(1, updatedSummary.activeCount)
            assertEquals(1, updatedSummary.cancelledCount)
            assertEquals(9, updatedSummary.items.first { it.merchantKey == "bajaj finserv emi" }.remainingInstallments)
        }

    @Test
    fun recurringBillsCard_showsGroupedSectionsExpandsBeyondEightAndMasksBalances() {
        val summary = sampleGroupedRecurringSummary()
        var managedItem: PassbookRecurringBillItem? = null
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(
                        summary = summary,
                        hideBalances = true,
                        onManageRecurringCommitment = { managedItem = it },
                    )
                }
            }
        }

        PassbookCommitmentKind.entries.forEach { kind ->
            composeRule
                .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringGroupHeader(kind))
                .performScrollTo()
                .assertIsDisplayed()
        }

        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.RECURRING_BILLS_TOTAL)
            .performScrollTo()
            .assertTextContains("••••", substring = true)
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.RECURRING_BILLS_ANNUAL_TOTAL)
            .performScrollTo()
            .assertTextContains("••••", substring = true)
        composeRule
            .onNodeWithTag(
                PassbookRecurringCommitmentsTestTags.recurringBillPriceChangeBadge("merchant-1"),
                useUnmergedTree = true,
            ).performScrollTo()
            .onChild()
            .assertTextContains("Price up")

        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.RECURRING_BILLS_EXPAND_TOGGLE)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText("Merchant 10", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringGroupFilterChip(PassbookCommitmentKind.EMI))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringBillManageButton("merchant-1"))
            .performScrollTo()
            .performClick()
        assertEquals("merchant-1", managedItem?.merchantKey)
        assertFalse(Instant.ofEpochMilli(epochOf(2026, 12, 1)).toEpochMilli() == 0L)
    }

    private fun sampleGroupedRecurringSummary(): PassbookRecurringBillsSummary {
        val items =
            (1..10).map { idx ->
                val kind =
                    when (idx % 4) {
                        0 -> PassbookCommitmentKind.SUBSCRIPTION
                        1 -> PassbookCommitmentKind.EMI
                        2 -> PassbookCommitmentKind.SIP
                        else -> PassbookCommitmentKind.BILL
                    }
                val category =
                    when (kind) {
                        PassbookCommitmentKind.SUBSCRIPTION -> PassbookExpenseCategory.SUBSCRIPTIONS
                        PassbookCommitmentKind.EMI -> PassbookExpenseCategory.EMI_AND_LOANS
                        PassbookCommitmentKind.SIP -> PassbookExpenseCategory.SIP_AND_INVESTMENTS
                        PassbookCommitmentKind.BILL -> PassbookExpenseCategory.BILLS_AND_UTILITIES
                    }
                PassbookRecurringBillItem(
                    merchantKey = "merchant-$idx",
                    merchantDisplayName = "Merchant $idx",
                    amountPaise = 100_000L * idx,
                    category = category,
                    status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                    dateEpochMillis = epochOf(2026, 11, idx),
                    accountLast4 = "4321",
                    cadence = PassbookRecurringCadence.MONTHLY,
                    commitmentKind = kind,
                    projectedNextDebitEpochMillis = epochOf(2026, 12, idx),
                    priceChange =
                        if (idx == 1) {
                            PassbookRecurringPriceChange(
                                previousAmountPaise = 80_000L,
                                latestAmountPaise = 100_000L,
                                deltaPaise = 20_000L,
                                deltaPercent = 25,
                            )
                        } else {
                            null
                        },
                    remainingInstallments = if (kind == PassbookCommitmentKind.EMI) 12 else null,
                )
            }
        return PassbookRecurringBillsSummary(
            items = items,
            totalMonthlyPaise = items.sumOf { it.monthlyEquivalentPaise },
            totalAnnualizedPaise = items.sumOf { it.annualizedPaise },
            upcomingCount = 0,
            paidCount = items.size,
            activeCount = items.size,
            groupedSections = PassbookRecurringCommitmentsEngine.groupItems(items),
        )
    }

    @Test
    fun recurringCommitmentSheet_updatesLifecycleAndRemainingInstallments() {
        val emiItem =
            PassbookRecurringBillItem(
                merchantKey = "hdfc home loan",
                merchantDisplayName = "HDFC Home Loan",
                amountPaise = 2_500_000L,
                category = PassbookExpenseCategory.EMI_AND_LOANS,
                status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                dateEpochMillis = epochOf(2026, 12, 5),
                accountLast4 = "4321",
                cadence = PassbookRecurringCadence.MONTHLY,
                commitmentKind = PassbookCommitmentKind.EMI,
                lifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
                remainingInstallments = 18,
            )
        var savedState: PassbookCommitmentLifecycleState? = null
        var savedRemaining: Int? = -1
        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringCommitmentSheet(
                    item = emiItem,
                    hideBalances = false,
                    onSave = { state, remaining ->
                        savedState = state
                        savedRemaining = remaining
                    },
                    onReset = {},
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.lifecycleChip(PassbookCommitmentLifecycleState.PAUSED))
            .performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT)
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT)
            .performTextInput("12")
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.SAVE_BUTTON)
            .performScrollTo()
            .performClick()

        assertEquals(PassbookCommitmentLifecycleState.PAUSED, savedState)
        assertEquals(12, savedRemaining)
    }

    @Test
    fun cadenceEngine_excludesNonRecurringMerchantWithIrregularTwoMonthDebitsButPreservesOverride() {
        val settled =
            listOf(
                // Discretionary food merchant with 2 irregular debits across 2 months (47 days apart -> IRREGULAR)
                sampleDebit("swiggy-1", "Swiggy", 45_000L, epochOf(2026, 10, 2)),
                sampleDebit("swiggy-2", "Swiggy", 52_000L, epochOf(2026, 11, 18)),
                // Discretionary merchant with periodic monthly debits (31 days apart -> MONTHLY)
                sampleDebit("gym-1", "Local Gym", 150_000L, epochOf(2026, 10, 5)),
                sampleDebit("gym-2", "Local Gym", 150_000L, epochOf(2026, 11, 5)),
            )
        val summary = sampleSummary(monthLabel = "Nov 2026", settled = settled)
        val novBounds = SmsDateFormatter.monthEpochBounds(YearMonth.of(2026, 11))

        val withoutOverride =
            PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(
                summary = summary,
                periodBounds = novBounds,
                selectedAccountId = null,
                categorizer = defaultCategorizer,
            )

        assertFalse(withoutOverride.items.any { it.merchantKey == "swiggy" })
        assertEquals(listOf("local gym"), withoutOverride.items.map { it.merchantKey })
        assertEquals(150_000L, withoutOverride.totalMonthlyPaise)
        assertEquals(1_800_000L, withoutOverride.totalAnnualizedPaise)

        // Explicit user override preserves the IRREGULAR merchant while contributing 0L to projections
        val withOverride =
            PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(
                summary = summary,
                periodBounds = novBounds,
                selectedAccountId = null,
                categorizer = defaultCategorizer,
                commitmentOverrides =
                    mapOf(
                        "swiggy" to PassbookRecurringCommitmentOverride(merchantKey = "swiggy"),
                    ),
            )
        val swiggyItem = withOverride.items.firstOrNull { it.merchantKey == "swiggy" }
        assertNotNull(swiggyItem)
        assertEquals(PassbookRecurringCadence.IRREGULAR, swiggyItem!!.cadence)
        assertEquals(52_000L, swiggyItem.amountPaise)
        assertEquals(0L, swiggyItem.monthlyEquivalentPaise)
        assertEquals(0L, swiggyItem.annualizedPaise)
        assertEquals(150_000L, withOverride.totalMonthlyPaise)
        assertEquals(1_800_000L, withOverride.totalAnnualizedPaise)
    }

    @Test
    fun cadence_irregularReturnsZeroMonthlyAndAnnualizedWhileKeepingAmountIntact() {
        assertEquals(0L, PassbookRecurringCadence.IRREGULAR.monthlyEquivalentPaise(89_900L))
        assertEquals(0L, PassbookRecurringCadence.IRREGULAR.annualizedPaise(89_900L))

        val irregularItem =
            PassbookRecurringBillItem(
                merchantKey = "adhoc-bill",
                merchantDisplayName = "Adhoc Bill",
                amountPaise = 89_900L,
                category = PassbookExpenseCategory.BILLS_AND_UTILITIES,
                status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                dateEpochMillis = epochOf(2026, 11, 15),
                accountLast4 = "4321",
                cadence = PassbookRecurringCadence.IRREGULAR,
            )
        assertEquals(89_900L, irregularItem.amountPaise)
        assertEquals(0L, irregularItem.monthlyEquivalentPaise)
        assertEquals(0L, irregularItem.annualizedPaise)
    }

    @Test
    fun cadenceEngine_excludesPaidOffEmiFromActiveTotalsAndGroupTotalsWhileKeepingRowVisible() {
        val settled =
            listOf(
                sampleDebit("emi-paid-1", "Bajaj Finserv EMI", 1_200_000L, epochOf(2026, 10, 5)),
                sampleDebit("emi-paid-2", "Bajaj Finserv EMI", 1_200_000L, epochOf(2026, 11, 5)),
                sampleDebit("emi-active-1", "LIC Housing Finance", 2_500_000L, epochOf(2026, 10, 8)),
                sampleDebit("emi-active-2", "LIC Housing Finance", 2_500_000L, epochOf(2026, 11, 8)),
                sampleDebit("sub-1", "Netflix", 64_900L, epochOf(2026, 10, 10), isAutoPayMatched = true),
                sampleDebit("sub-2", "Netflix", 64_900L, epochOf(2026, 11, 10), isAutoPayMatched = true),
            )
        val summary = sampleSummary(monthLabel = "Nov 2026", settled = settled)
        val novBounds = SmsDateFormatter.monthEpochBounds(YearMonth.of(2026, 11))
        val overrides =
            mapOf(
                "bajaj finserv emi" to
                    PassbookRecurringCommitmentOverride(
                        merchantKey = "bajaj finserv emi",
                        lifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
                        remainingInstallments = 0,
                    ),
                "lic housing finance" to
                    PassbookRecurringCommitmentOverride(
                        merchantKey = "lic housing finance",
                        lifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
                        remainingInstallments = 10,
                    ),
            )

        val result =
            PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(
                summary = summary,
                periodBounds = novBounds,
                selectedAccountId = null,
                categorizer = defaultCategorizer,
                commitmentOverrides = overrides,
            )

        // Paid-off EMI remains visible with 0 remaining installments and no projected next debit
        val paidOffEmi = result.items.firstOrNull { it.merchantKey == "bajaj finserv emi" }
        assertNotNull(paidOffEmi)
        assertEquals(0, paidOffEmi!!.remainingInstallments)
        assertNull(paidOffEmi.projectedNextDebitEpochMillis)
        assertTrue(paidOffEmi.isPaidOff)
        assertFalse(paidOffEmi.isActiveCommitment)

        // Paid-off EMI sorts after active commitments
        assertEquals("bajaj finserv emi", result.items.last().merchantKey)

        // Paid-off EMI contributes 0 paise to totals and is excluded from activeCount
        assertEquals(2, result.activeCount)
        assertEquals(2_500_000L + 64_900L, result.totalMonthlyPaise)
        assertEquals((2_500_000L + 64_900L) * 12L, result.totalAnnualizedPaise)

        // EMI group keeps both rows visible while excluding paid-off EMI from group active totals
        val emiGroup = result.groupedSections.first { it.kind == PassbookCommitmentKind.EMI }
        assertEquals(2, emiGroup.items.size)
        assertEquals(2_500_000L, emiGroup.activeMonthlyPaise)
        assertEquals(2_500_000L * 12L, emiGroup.activeAnnualizedPaise)

        // Direct PassbookRecurringBillsSummary default activeCount also excludes paid-off EMIs
        val directSummary = PassbookRecurringBillsSummary(items = result.items)
        assertEquals(2, directSummary.activeCount)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookRecurringCommitmentsSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recurringBillsCard_exposesHeadingOnGroupHeadersAndNoNestedClickableInCommitmentRows() {
        val summary = sampleRecurringSummary()
        var selectedItem: PassbookRecurringBillItem? = null
        var managedItem: PassbookRecurringBillItem? = null
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(
                        summary = summary,
                        hideBalances = false,
                        selectedRecurringMerchantKey =
                            summary.groupedSections
                                .first()
                                .items
                                .first()
                                .merchantKey,
                        onSelectRecurringBill = { selectedItem = it },
                        onManageRecurringCommitment = { managedItem = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        PassbookCommitmentKind.entries.forEach { kind ->
            composeRule
                .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringGroupHeader(kind))
                .performScrollTo()
                .assertIsDisplayed()
                .assert(isHeading)
        }

        val firstRow = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.recurringBillRow(0))
        firstRow
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertIsSelected()

        assertNoNestedClickableNodes(composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode())
        assertNoNestedClickableNodes(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())

        firstRow.performClick()
        composeRule.waitForIdle()
        assertNotNull(selectedItem)
        assertNull(managedItem)

        val firstKey =
            summary.groupedSections
                .first()
                .items
                .first()
                .merchantKey
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringBillManageButton(firstKey))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(firstKey, managedItem?.merchantKey)
    }

    @Test
    fun recurringBillsCard_maskedMode_preservesHeadingAndSpokenMaskOnGroupHeaders() {
        val summary = sampleRecurringSummary()
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(
                        summary = summary,
                        hideBalances = true,
                        onSelectRecurringBill = {},
                        onManageRecurringCommitment = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        PassbookCommitmentKind.entries.forEach { kind ->
            composeRule
                .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringGroupHeader(kind))
                .performScrollTo()
                .assertIsDisplayed()
                .assert(isHeading)
                .assertTextContains("••••", substring = true)
                .assertContentDescriptionContains("Amount hidden", substring = true)
        }
    }

    private fun sampleRecurringSummary(): PassbookRecurringBillsSummary {
        val items =
            PassbookCommitmentKind.entries.mapIndexed { idx, kind ->
                PassbookRecurringBillItem(
                    merchantKey = "merchant-${idx + 1}",
                    merchantDisplayName = "Merchant ${idx + 1}",
                    amountPaise = (idx + 1) * 50_000L,
                    category = PassbookExpenseCategory.SUBSCRIPTIONS,
                    status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                    dateEpochMillis =
                        LocalDate
                            .of(2026, 11, idx + 1)
                            .atStartOfDay(ZoneOffset.UTC)
                            .toInstant()
                            .toEpochMilli(),
                    accountLast4 = "4321",
                    commitmentKind = kind,
                    cadence = PassbookRecurringCadence.MONTHLY,
                    monthlyEquivalentPaise = (idx + 1) * 50_000L,
                    annualizedPaise = (idx + 1) * 600_000L,
                    occurrenceCount = 2,
                )
            }
        return PassbookRecurringBillsSummary(
            items = items,
            totalMonthlyPaise = items.sumOf { it.monthlyEquivalentPaise },
            totalAnnualizedPaise = items.sumOf { it.annualizedPaise },
            paidCount = items.size,
            upcomingCount = 0,
            activeCount = items.size,
            groupedSections =
                PassbookCommitmentKind.entries.map { kind ->
                    val groupItems = items.filter { it.commitmentKind == kind }
                    PassbookRecurringCommitmentGroup(
                        kind = kind,
                        items = groupItems,
                        activeMonthlyPaise = groupItems.sumOf { it.monthlyEquivalentPaise },
                        activeAnnualizedPaise = groupItems.sumOf { it.annualizedPaise },
                    )
                },
        )
    }

    private fun assertNoNestedClickableNodes(root: SemanticsNode) {
        fun SemanticsNode.isInteractive(): Boolean = SemanticsActions.OnClick in config || SemanticsProperties.ToggleableState in config

        fun walk(
            node: SemanticsNode,
            interactiveAncestor: SemanticsNode?,
        ) {
            val currentIsInteractive = node.isInteractive()
            if (currentIsInteractive && interactiveAncestor != null) {
                fail(
                    "Nested interactive semantics node ${node.config} found inside ancestor ${interactiveAncestor.config}",
                )
            }
            val nextAncestor = if (currentIsInteractive) node else interactiveAncestor
            node.children.forEach { child -> walk(child, nextAncestor) }
        }

        walk(root, interactiveAncestor = null)
    }
}
