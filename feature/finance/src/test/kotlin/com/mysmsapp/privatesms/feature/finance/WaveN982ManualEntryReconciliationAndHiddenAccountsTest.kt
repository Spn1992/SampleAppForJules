package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class WaveN982ManualEntryReconciliationAndHiddenAccountsTest {
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val dec2026Millis: Long =
        LocalDate
            .of(2026, 12, 18)
            .atTime(12, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    private fun newViewModel(
        netWorthStore: InMemoryPassbookNetWorthStore = InMemoryPassbookNetWorthStore(),
        localMetadataStore: InMemoryPassbookLocalMetadataStore =
            InMemoryPassbookLocalMetadataStore(clockMillis = { dec2026Millis }),
        authSession: FinanceAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
    ): PassbookViewModel =
        PassbookViewModel(
            initialReferenceTimeMillis = dec2026Millis,
            financeAuthSessionManager = authSession,
            localMetadataStore = localMetadataStore,
            netWorthStore = netWorthStore,
        )

    private fun sampleBankTransfer(
        id: String,
        amountPaise: Long,
        destinationAccountId: String,
        adjustsNetWorth: Boolean,
    ): ManualCashExpense =
        ManualCashExpense(
            id = id,
            merchantName = "Bank Transfer",
            amountPaise = amountPaise,
            occurredAtEpochMillis = dec2026Millis,
            state = FinancialTransactionState.INTERNAL_TRANSFER,
            direction = TransactionDirection.NEUTRAL,
            accountId = "bank_hdfc_4321",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            counterpartyAccountId = destinationAccountId,
            adjustsManualNetWorthBalance = adjustsNetWorth,
        )

    private fun sampleManualAccountEntry(
        id: String,
        account: PassbookManualAccount,
        amountPaise: Long,
        direction: TransactionDirection,
        adjustsNetWorth: Boolean = true,
    ): ManualCashExpense =
        ManualCashExpense(
            id = id,
            merchantName = "Manual Entry",
            amountPaise = amountPaise,
            occurredAtEpochMillis = dec2026Millis,
            direction = direction,
            accountId = account.accountId,
            institution = account.name,
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = MANUAL_CASH_LAST4,
            adjustsManualNetWorthBalance = adjustsNetWorth,
        )

    @Test
    fun viewModel_createEditSwitchToggleAndDeleteReconcilesNetWorthBalancesAndSnapshots() {
        val netWorthStore = InMemoryPassbookNetWorthStore()
        val localStore = InMemoryPassbookLocalMetadataStore(clockMillis = { dec2026Millis })
        val viewModel = newViewModel(netWorthStore = netWorthStore, localMetadataStore = localStore)

        val fd =
            requireNotNull(
                viewModel.createManualAccount(
                    "SBI FD",
                    PassbookManualAccountSide.ASSET,
                    PassbookManualAccountCategory.FIXED_DEPOSIT,
                    5_000_000L,
                ),
            )
        val loan =
            requireNotNull(
                viewModel.createManualAccount(
                    "Home Loan",
                    PassbookManualAccountSide.LIABILITY,
                    PassbookManualAccountCategory.HOME_LOAN,
                    20_000_000L,
                ),
            )
        ShadowLooper.idleMainLooper()

        // 1. Create transfer to FD with adjustment enabled -> +250,000 on FD
        val created = sampleBankTransfer("cash_nw_1", 250_000L, fd.accountId, adjustsNetWorth = true)
        viewModel.upsertManualCashExpenseWithCategoryKey(created, null)
        ShadowLooper.idleMainLooper()
        assertEquals(5_250_000L, balanceOf(netWorthStore, fd.accountId))
        assertEquals(20_000_000L, balanceOf(netWorthStore, loan.accountId))

        // 2. Edit amount from 250,000 -> 400,000 -> net delta is +150,000 (not +400,000)
        val editedAmount = created.copy(amountPaise = 400_000L)
        viewModel.upsertManualCashExpenseWithCategoryKey(editedAmount, null)
        ShadowLooper.idleMainLooper()
        assertEquals(5_400_000L, balanceOf(netWorthStore, fd.accountId))

        // 3. Switch destination from FD -> Home Loan -> FD reverses, Loan decreases
        val switchedAccount = editedAmount.copy(counterpartyAccountId = loan.accountId)
        viewModel.upsertManualCashExpenseWithCategoryKey(switchedAccount, null)
        ShadowLooper.idleMainLooper()
        assertEquals(5_000_000L, balanceOf(netWorthStore, fd.accountId))
        assertEquals(19_600_000L, balanceOf(netWorthStore, loan.accountId))

        // 4. Toggle adjustment OFF -> Loan reverses; toggle ON -> Loan decreases again
        val toggledOff = switchedAccount.copy(adjustsManualNetWorthBalance = false)
        viewModel.upsertManualCashExpenseWithCategoryKey(toggledOff, null)
        ShadowLooper.idleMainLooper()
        assertEquals(20_000_000L, balanceOf(netWorthStore, loan.accountId))

        viewModel.upsertManualCashExpenseWithCategoryKey(toggledOff.copy(adjustsManualNetWorthBalance = true), null)
        ShadowLooper.idleMainLooper()
        assertEquals(19_600_000L, balanceOf(netWorthStore, loan.accountId))

        // 5. Delete adjusted entry -> reverses Loan delta and refreshes snapshot
        viewModel.deleteManualCashExpense(created.id)
        ShadowLooper.idleMainLooper()
        assertEquals(20_000_000L, balanceOf(netWorthStore, loan.accountId))
        val latestSnapshot = netWorthStore.snapshots.value.lastOrNull { it.monthKey == "2026-12" }
        assertNotNull(latestSnapshot)
        assertEquals(20_000_000L, latestSnapshot!!.manualLiabilitiesPaise)
        assertEquals(5_000_000L, latestSnapshot.manualAssetsPaise)
    }

    @Test
    fun viewModel_netWorthReconciliationClampsAtZeroAndSkipsWhenFinanceLocked() {
        val netWorthStore = InMemoryPassbookNetWorthStore()
        val localStore = InMemoryPassbookLocalMetadataStore(clockMillis = { dec2026Millis })
        val authSession = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
        val viewModel = newViewModel(netWorthStore, localStore, authSession)

        val smallAsset =
            requireNotNull(
                viewModel.createManualAccount("Gold Wallet", PassbookManualAccountSide.ASSET, PassbookManualAccountCategory.GOLD, 100_000L),
            )
        ShadowLooper.idleMainLooper()

        // Debit larger than current balance clamps at 0 via withAdjustedBalance
        val largeDebit = sampleManualAccountEntry("cash_clamp_1", smallAsset, 250_000L, TransactionDirection.DEBIT)
        viewModel.upsertManualCashExpense(largeDebit)
        ShadowLooper.idleMainLooper()
        assertEquals(0L, balanceOf(netWorthStore, smallAsset.accountId))

        // Enable finance lock and verify Net Worth balance is NOT adjusted while locked
        authSession.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        val lockedVm = newViewModel(netWorthStore, localStore, authSession)
        ShadowLooper.idleMainLooper()
        assertTrue(lockedVm.uiState.value.isFinanceLocked)

        val lockedCredit = sampleManualAccountEntry("cash_locked_1", smallAsset, 500_000L, TransactionDirection.CREDIT)
        lockedVm.upsertManualCashExpense(lockedCredit)
        ShadowLooper.idleMainLooper()
        assertEquals(0L, balanceOf(netWorthStore, smallAsset.accountId))
        assertTrue(
            localStore.manualCashExpenses.value
                .none { it.id == lockedCredit.id },
        )

        // Deleting previously adjusted entry while locked does not modify balance or remove the entry
        lockedVm.deleteManualCashExpense(largeDebit.id)
        ShadowLooper.idleMainLooper()
        assertEquals(0L, balanceOf(netWorthStore, smallAsset.accountId))
        assertTrue(
            localStore.manualCashExpenses.value
                .any { it.id == largeDebit.id },
        )
    }

    @Test
    fun hiddenCashWallet_keepsManualEntriesOnOtherVisibleAccountsInRolloverHistory() {
        val yearMonth = YearMonth.of(2026, 4)
        val occurredAt = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(yearMonth, zone).first + 86_400_000L
        val entries = buildCashAndBankManualExpenses(occurredAt)

        val rollover =
            BudgetRolloverHistoryResolver.resolveHistoricalSpend(
                RolloverHistoryResolutionInput(
                    lookbackMonths = listOf(yearMonth),
                    transactions = emptyList(),
                    manualCashExpenses = entries,
                    hiddenAccountIds = setOf(MANUAL_CASH_ACCOUNT_ID),
                    zoneId = zone,
                ),
            )
        val rolloverSnapshot = requireNotNull(rollover.snapshotsByYearMonth["2026-04"])
        assertEquals(45_000L, rolloverSnapshot.netSpendPaise)
    }

    @Test
    fun hiddenCashWallet_keepsManualEntriesOnOtherVisibleAccountsInBudgetAlertEvaluation() =
        runBlocking {
            val yearMonth = YearMonth.of(2026, 4)
            val bounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(yearMonth, zone)
            val occurredAt = bounds.first + 86_400_000L
            val entries = buildCashAndBankManualExpenses(occurredAt)
            val db = PrivateSmsDatabase.buildInMemoryForTest(ApplicationProvider.getApplicationContext<Application>())
            try {
                db.passbookMonthlyBudgetDao().upsert(
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = "2026-04",
                        limitPaise = 100_000L,
                        updatedAtEpochMillis = occurredAt,
                    ),
                )
                db.appMetadataDao().upsert(
                    AppMetadataEntity(
                        metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES,
                        metadataValue = PassbookLocalMetadataCodec.encodeManualExpenses(entries),
                        createdAtEpochMillis = occurredAt,
                        updatedAtEpochMillis = occurredAt,
                    ),
                )
                db.appMetadataDao().upsert(
                    AppMetadataEntity(
                        metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_HIDDEN_ACCOUNTS,
                        metadataValue = PassbookLocalMetadataCodec.encodeHiddenAccountIds(setOf(MANUAL_CASH_ACCOUNT_ID)),
                        createdAtEpochMillis = occurredAt,
                        updatedAtEpochMillis = occurredAt,
                    ),
                )

                val alertSummary =
                    PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                        yearMonth = yearMonth,
                        monthTransactions = emptyList(),
                        daos =
                            PassbookBudgetEvaluationDaos(
                                budgetDao = db.passbookMonthlyBudgetDao(),
                                categoryOverrideDao = db.passbookCategoryOverrideDao(),
                                appMetadataDao = db.appMetadataDao(),
                            ),
                        monthBounds = bounds,
                        zoneId = zone,
                    )
                assertEquals(45_000L, requireNotNull(alertSummary.overallProgress).spentPaise)
            } finally {
                db.close()
            }
        }

    private fun buildCashAndBankManualExpenses(occurredAt: Long): List<ManualCashExpense> =
        listOf(
            ManualCashExpense(
                id = "cash_hidden_wallet_1",
                merchantName = "Street Snacks",
                amountPaise = 15_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = occurredAt,
                accountId = MANUAL_CASH_ACCOUNT_ID,
            ),
            ManualCashExpense(
                id = "cash_visible_bank_1",
                merchantName = "Manual Bank Bill",
                amountPaise = 45_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = occurredAt + 1_000L,
                accountId = "bank_hdfc_4321",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4321",
            ),
        )

    private fun balanceOf(
        store: InMemoryPassbookNetWorthStore,
        accountId: String,
    ): Long =
        store.manualAccounts.value
            .first { it.accountId == accountId }
            .currentBalancePaise
}
