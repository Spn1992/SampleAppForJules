package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookCashWalletBalanceTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Long =
        LocalDateTime
            .of(year, month, day, hour, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()

    private fun emptyBaseSummary(accounts: List<FinancialAccountRef> = emptyList()): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 0L,
            settledExpenseCount = 0,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = accounts,
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = emptyList(),
            allTransactions = emptyList(),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )

    private fun bankAccount(
        id: String = "bank_hdfc_4321",
        balancePaise: Long = 4_000_000L,
        smsTimestampMillis: Long = utcEpoch(2026, 11, 20),
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = id,
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··4321",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            reportedBalancePaise = balancePaise,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = smsTimestampMillis,
            lastSmsId = "sms_$id",
        )

    private fun manualCashEntry(
        id: String,
        merchant: String,
        amountPaise: Long,
        occurredAtEpochMillis: Long,
        direction: TransactionDirection = TransactionDirection.DEBIT,
    ): ManualCashExpense =
        ManualCashExpense(
            id = id,
            merchantName = merchant,
            amountPaise = amountPaise,
            category = PassbookExpenseCategory.FOOD_AND_DINING,
            occurredAtEpochMillis = occurredAtEpochMillis,
            note = "",
            tags = emptyList(),
            updatedAtEpochMillis = occurredAtEpochMillis,
            state = FinancialTransactionState.POSTED_EXPENSE,
            direction = direction,
        )

    @Test
    fun runningBalance_computesOpeningPlusCreditsMinusDebitsRespectingEffectiveDate() {
        val nov1 = utcEpoch(2026, 11, 1, 0)
        val oct31 = utcEpoch(2026, 10, 31, 23)
        val nov5 = utcEpoch(2026, 11, 5, 10)
        val nov10 = utcEpoch(2026, 11, 10, 14)

        val opening =
            CashWalletOpeningBalance(
                openingBalancePaise = 500_000L, // ₹5,000
                effectiveDateEpochMillis = nov1,
                updatedAtEpochMillis = nov1,
            )
        val entries =
            listOf(
                // Before effective date: must be ignored
                manualCashEntry("cash_old", "Old Coffee", 99_900L, oct31, TransactionDirection.DEBIT),
                // On/after effective date: included
                manualCashEntry("cash_debit", "Groceries", 120_000L, nov5, TransactionDirection.DEBIT),
                manualCashEntry("cash_credit", "Cash Received", 50_000L, nov10, TransactionDirection.CREDIT),
            )

        // 5,000 - 1,200 + 500 = 4,300 INR (430,000 paise)
        assertEquals(430_000L, computeCashWalletRunningBalancePaise(opening, entries))

        // Zero opening balance with only debits yields negative balance (-1,200 INR)
        val zeroOpening = opening.copy(openingBalancePaise = 0L)
        assertEquals(
            -120_000L,
            computeCashWalletRunningBalancePaise(zeroOpening, listOf(entries[1])),
        )

        // Null opening balance returns null
        assertNull(computeCashWalletRunningBalancePaise(null, entries))
    }

    @Test
    fun editAndDeleteManualCashEntries_recalculateCashWalletAndLiquidPosition() {
        val nov1 = utcEpoch(2026, 11, 1, 0)
        val nov15 = utcEpoch(2026, 11, 15, 12)
        val opening = CashWalletOpeningBalance(500_000L, nov1, nov1)
        val base = emptyBaseSummary(accounts = listOf(bankAccount(balancePaise = 1_000_000L)))

        val initialExpenses =
            listOf(
                manualCashEntry("cash_1", "Market", 100_000L, nov15, TransactionDirection.DEBIT),
            )
        val initialMerged =
            mergeManualCashIntoSummary(
                baseSummary = base,
                manualExpenses = initialExpenses,
                referenceTimeMillis = nov15,
                monthLabelOverride = null,
                cashWalletOpeningBalance = opening,
            )
        val initialCashAccount = initialMerged.accounts.first { it.accountId == MANUAL_CASH_ACCOUNT_ID }
        assertEquals(400_000L, initialCashAccount.reportedBalancePaise)
        val initialLiquid = computeLiquidPositionSummary(initialMerged.accounts, emptySet(), emptyMap())
        assertEquals(1_400_000L, initialLiquid.totalLiquidBalancePaise)
        assertTrue(initialLiquid.includesManualCash)

        // Edit entry from ₹1,000 to ₹2,500
        val editedExpenses = listOf(initialExpenses.single().copy(amountPaise = 250_000L))
        val editedMerged =
            mergeManualCashIntoSummary(
                baseSummary = base,
                manualExpenses = editedExpenses,
                referenceTimeMillis = nov15,
                monthLabelOverride = null,
                cashWalletOpeningBalance = opening,
            )
        assertEquals(
            250_000L,
            editedMerged.accounts.first { it.accountId == MANUAL_CASH_ACCOUNT_ID }.reportedBalancePaise,
        )
        assertEquals(
            1_250_000L,
            computeLiquidPositionSummary(editedMerged.accounts, emptySet(), emptyMap()).totalLiquidBalancePaise,
        )

        // Delete entry -> balance returns to opening ₹5,000
        val deletedMerged =
            mergeManualCashIntoSummary(
                baseSummary = base,
                manualExpenses = emptyList(),
                referenceTimeMillis = nov15,
                monthLabelOverride = null,
                cashWalletOpeningBalance = opening,
            )
        assertEquals(
            500_000L,
            deletedMerged.accounts.first { it.accountId == MANUAL_CASH_ACCOUNT_ID }.reportedBalancePaise,
        )
        assertEquals(
            1_500_000L,
            computeLiquidPositionSummary(deletedMerged.accounts, emptySet(), emptyMap()).totalLiquidBalancePaise,
        )
    }

    @Test
    fun unconfiguredCashWallet_surfacedWhenEntriesExist_andExcludedFromLiquidPosition() {
        val nov15 = utcEpoch(2026, 11, 15, 12)
        val bankTs = utcEpoch(2026, 11, 18, 12)
        val base = emptyBaseSummary(accounts = listOf(bankAccount(balancePaise = 2_000_000L, smsTimestampMillis = bankTs)))
        val expenses = listOf(manualCashEntry("cash_1", "Tea", 5_000L, nov15))

        val merged =
            mergeManualCashIntoSummary(
                baseSummary = base,
                manualExpenses = expenses,
                referenceTimeMillis = nov15,
                monthLabelOverride = null,
                cashWalletOpeningBalance = null,
            )
        val cashAccount = merged.accounts.firstOrNull { it.accountId == MANUAL_CASH_ACCOUNT_ID }
        assertNotNull(cashAccount)
        assertEquals(AccountKind.WALLET, cashAccount!!.accountKind)
        assertNull(cashAccount.reportedBalancePaise)

        val liquid = computeLiquidPositionSummary(merged.accounts, emptySet(), emptyMap())
        assertEquals(2_000_000L, liquid.totalLiquidBalancePaise)
        assertEquals(1, liquid.reportingLiquidAccountCount)
        assertEquals(1, liquid.totalLiquidAccountCount)
        assertFalse(liquid.includesManualCash)
        assertEquals(bankTs, liquid.oldestBalanceSmsTimestampMillis)
    }

    @Test
    @Suppress("LongMethod")
    fun hidingCashWallet_removesCardAndSubtractsFromLiquidPositionAndCoverage() {
        val nov1 = utcEpoch(2026, 11, 1, 0)
        val bankTs = utcEpoch(2026, 11, 18, 12)
        val opening = CashWalletOpeningBalance(500_000L, nov1, nov1)
        val creditCard =
            FinancialAccountRef(
                accountId = "card_1",
                institution = "Axis Card",
                displayName = "Axis Card ··9012",
                accountKind = AccountKind.CREDIT_CARD,
                last4 = "9012",
                reportedBalancePaise = null,
                availableCreditLimitPaise = 10_000_000L,
                lastSmsTimestampMillis = bankTs,
                lastSmsId = "sms_card_1",
            )
        val base =
            emptyBaseSummary(
                accounts = listOf(bankAccount(balancePaise = 2_000_000L, smsTimestampMillis = bankTs), creditCard),
            )
        val cardDues =
            mapOf(
                "card_1" to
                    CardBillDueSummary(
                        accountId = "card_1",
                        reminderId = "rem_1",
                        totalDuePaise = 300_000L,
                        dueEpochMillis = utcEpoch(2026, 12, 10),
                        providerName = "Axis Card",
                        maskedLast4 = "9012",
                    ),
            )

        val (visibleSummary, visibleHidden) =
            applyLocalAdjustmentsToSummary(
                baseSummary = base,
                manualExpenses = emptyList(),
                hiddenAccountIds = emptySet(),
                referenceTimeMillis = utcEpoch(2026, 11, 20),
                monthLabelOverride = null,
                cashWalletOpeningBalance = opening,
            )
        assertTrue(visibleSummary.accounts.any { it.accountId == MANUAL_CASH_ACCOUNT_ID })
        assertTrue(visibleHidden.isEmpty())
        val visibleLiquid = computeLiquidPositionSummary(visibleSummary.accounts, emptySet(), cardDues)
        assertEquals(2_500_000L, visibleLiquid.totalLiquidBalancePaise)
        assertEquals(2_200_000L, visibleLiquid.netLiquidPositionPaise)
        assertTrue(visibleLiquid.includesManualCash)
        // Cash wallet timestamp (nov1) must NOT overwrite oldest SMS timestamp (nov18).
        assertEquals(bankTs, visibleLiquid.oldestBalanceSmsTimestampMillis)

        val (hiddenSummary, hiddenAccounts) =
            applyLocalAdjustmentsToSummary(
                baseSummary = base,
                manualExpenses = emptyList(),
                hiddenAccountIds = setOf(MANUAL_CASH_ACCOUNT_ID),
                referenceTimeMillis = utcEpoch(2026, 11, 20),
                monthLabelOverride = null,
                cashWalletOpeningBalance = opening,
            )
        assertFalse(hiddenSummary.accounts.any { it.accountId == MANUAL_CASH_ACCOUNT_ID })
        assertTrue(hiddenAccounts.any { it.accountId == MANUAL_CASH_ACCOUNT_ID })
        val hiddenLiquid =
            computeLiquidPositionSummary(
                hiddenSummary.accounts,
                setOf(MANUAL_CASH_ACCOUNT_ID),
                cardDues,
            )
        assertEquals(2_000_000L, hiddenLiquid.totalLiquidBalancePaise)
        assertEquals(1_700_000L, hiddenLiquid.netLiquidPositionPaise)
        assertFalse(hiddenLiquid.includesManualCash)
    }

    @Test
    fun liquidPositionCard_coverageSubtitleIndicatesManualCashInclusion() {
        val nov1 = utcEpoch(2026, 11, 1, 0)
        val bankTs = utcEpoch(2026, 11, 20, 12)
        val opening = CashWalletOpeningBalance(500_000L, nov1, nov1)

        // Combined SMS bank + manual cash
        val combined =
            mergeManualCashIntoSummary(
                baseSummary = emptyBaseSummary(listOf(bankAccount(smsTimestampMillis = bankTs))),
                manualExpenses = emptyList(),
                referenceTimeMillis = bankTs,
                monthLabelOverride = null,
                cashWalletOpeningBalance = opening,
            )
        val combinedLiquid = computeLiquidPositionSummary(combined.accounts, emptySet(), emptyMap())

        // Standalone manual cash (no SMS accounts)
        val standalone =
            mergeManualCashIntoSummary(
                baseSummary = emptyBaseSummary(emptyList()),
                manualExpenses = emptyList(),
                referenceTimeMillis = bankTs,
                monthLabelOverride = null,
                cashWalletOpeningBalance = opening,
            )
        val standaloneLiquid = computeLiquidPositionSummary(standalone.accounts, emptySet(), emptyMap())
        assertNull(standaloneLiquid.oldestBalanceSmsTimestampMillis)

        val summaryState = mutableStateOf(combinedLiquid)
        composeRule.setContent {
            MySmsTheme {
                LiquidPositionSummaryCard(
                    summary = summaryState.value,
                    hideBalances = false,
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.COVERAGE_SUBTITLE)
            .assertTextContains("incl. manual cash", substring = true)
            .assertTextContains("Oldest SMS", substring = true)

        summaryState.value = standaloneLiquid
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.COVERAGE_SUBTITLE)
            .assertTextContains("incl. manual cash", substring = true)
        assertTrue(
            composeRule.onAllNodesWithText("Oldest SMS", substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun roomMetadataStore_persistsClearsAndErasesCashWalletOpeningBalance() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val prefsName = "test_cash_wallet_meta_${System.nanoTime()}"
        val effectiveDate = utcEpoch(2026, 11, 1, 0)
        val updatedAt = utcEpoch(2026, 11, 2, 0)
        try {
            val store1 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMillis = { updatedAt },
                    legacyPrefsName = prefsName,
                )
            store1.setCashWalletOpeningBalance(750_000L, effectiveDate)
            runBlocking { store1.awaitPendingWrites() }

            val expected =
                CashWalletOpeningBalance(
                    openingBalancePaise = 750_000L,
                    effectiveDateEpochMillis = effectiveDate,
                    updatedAtEpochMillis = updatedAt,
                )

            val store2 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMillis = { updatedAt },
                    legacyPrefsName = prefsName,
                )
            runBlocking { store2.awaitPendingWrites() }
            assertEquals(expected, store2.cashWalletOpeningBalance.value)

            // Clearing opening balance removes it from memory and Room
            store2.clearCashWalletOpeningBalance()
            runBlocking { store2.awaitPendingWrites() }
            assertNull(store2.cashWalletOpeningBalance.value)

            // Re-set then erase all app data
            store2.setCashWalletOpeningBalance(750_000L, effectiveDate)
            runBlocking { store2.awaitPendingWrites() }
            assertEquals(expected, store2.cashWalletOpeningBalance.value)

            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            runBlocking { store2.awaitPendingWrites() }
            assertNull(store2.cashWalletOpeningBalance.value)

            val store3 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMillis = { updatedAt },
                    legacyPrefsName = prefsName,
                )
            runBlocking { store3.awaitPendingWrites() }
            assertNull(store3.cashWalletOpeningBalance.value)
        } finally {
            database.close()
        }
    }

    @Test
    fun walletAccountStrip_displaysManualBalanceNeverSmsLabel_handlesTapAndPrivacyMasking() {
        val cashAccount =
            FinancialAccountRef(
                accountId = MANUAL_CASH_ACCOUNT_ID,
                institution = MANUAL_CASH_INSTITUTION,
                displayName = MANUAL_CASH_DISPLAY_NAME,
                accountKind = AccountKind.WALLET,
                last4 = MANUAL_CASH_LAST4,
                reportedBalancePaise = 430_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = utcEpoch(2026, 11, 20),
                lastSmsId = "",
            )
        var selectedAccountId: String? = null
        val hideBalancesState = mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                AccountAndCardGrid(
                    accounts = listOf(cashAccount),
                    selectedAccountId = selectedAccountId,
                    hideBalances = hideBalancesState.value,
                    onToggleAccountFilter = { selectedAccountId = it },
                )
            }
        }

        composeRule.onNodeWithText("Cash Wallet · Manual balance").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText("as per last SMS", substring = true).fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onNodeWithText("₹4,300", substring = true).assertIsDisplayed()

        // Tap card to filter transactions to manual_cash_wallet
        composeRule.onNodeWithTag("account_card_$MANUAL_CASH_ACCOUNT_ID").performClick()
        assertEquals(MANUAL_CASH_ACCOUNT_ID, selectedAccountId)

        // Privacy masking hides balance amount
        hideBalancesState.value = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("₹••••", substring = true).assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("₹4,300", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun walletAccountStrip_showsSetOpeningBalancePromptWhenUnconfigured_andHandlesNegativeBalance() {
        val unconfiguredCash =
            FinancialAccountRef(
                accountId = MANUAL_CASH_ACCOUNT_ID,
                institution = MANUAL_CASH_INSTITUTION,
                displayName = MANUAL_CASH_DISPLAY_NAME,
                accountKind = AccountKind.WALLET,
                last4 = MANUAL_CASH_LAST4,
                reportedBalancePaise = null,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = utcEpoch(2026, 11, 20),
                lastSmsId = "",
            )
        val accountsState = mutableStateOf(listOf(unconfiguredCash))

        composeRule.setContent {
            MySmsTheme {
                AccountAndCardGrid(
                    accounts = accountsState.value,
                    selectedAccountId = null,
                    hideBalances = false,
                    onToggleAccountFilter = {},
                )
            }
        }

        composeRule.onNodeWithText("Set opening balance").assertIsDisplayed()
        composeRule.onNodeWithText("Cash Wallet · Manual balance").assertIsDisplayed()

        // Switch to negative balance (-₹1,200)
        accountsState.value = listOf(unconfiguredCash.copy(reportedBalancePaise = -120_000L))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("-₹1,200", substring = true).assertIsDisplayed()
    }

    @Test
    @Suppress("LongMethod")
    fun manageAccountsSheet_setsEditsClearsOpeningBalanceAndRespectsHideBalances() {
        var savedOpening: CashWalletOpeningBalance? = null
        var clearedCount = 0
        var hiddenAccountId: String? = null
        val hideBalancesState = mutableStateOf(false)

        composeRule.setContent {
            var opening by remember { mutableStateOf<CashWalletOpeningBalance?>(null) }
            MySmsTheme {
                PassbookManageAccountsSheet(
                    visibleAccounts =
                        if (opening != null) {
                            listOf(
                                FinancialAccountRef(
                                    accountId = MANUAL_CASH_ACCOUNT_ID,
                                    institution = MANUAL_CASH_INSTITUTION,
                                    displayName = MANUAL_CASH_DISPLAY_NAME,
                                    accountKind = AccountKind.WALLET,
                                    last4 = MANUAL_CASH_LAST4,
                                    reportedBalancePaise = opening!!.openingBalancePaise,
                                    availableCreditLimitPaise = null,
                                    lastSmsTimestampMillis = opening!!.updatedAtEpochMillis,
                                    lastSmsId = "",
                                ),
                            )
                        } else {
                            emptyList()
                        },
                    hiddenAccounts = emptyList(),
                    accountNicknames = emptyMap(),
                    hideBalances = hideBalancesState.value,
                    onSetAccountHidden = { id, hidden -> if (hidden) hiddenAccountId = id },
                    onRestoreAllHiddenAccounts = {},
                    onSetAccountNickname = { _, _ -> },
                    onDismiss = {},
                    cashWalletOpeningBalance = opening,
                    referenceTimeMillis = utcEpoch(2026, 11, 20),
                    onSetCashWalletOpeningBalance = { paise, effectiveDate ->
                        val updated = CashWalletOpeningBalance(paise, effectiveDate, effectiveDate)
                        opening = updated
                        savedOpening = updated
                    },
                    onClearCashWalletOpeningBalance = {
                        opening = null
                        clearedCount++
                    },
                )
            }
        }

        // Open setup editor when Cash wallet is not yet configured
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_INPUT).performTextInput("5000")
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertNotNull(savedOpening)
        assertEquals(500_000L, savedOpening!!.openingBalancePaise)

        // Now Cash wallet row is visible: test editing to ₹0 while hideBalances = true
        hideBalancesState.value = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_BUTTON).performClick()
        // Privacy helper shows privacy hint / masks prefilled amount when hideBalances is true
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_PRIVACY_HINT)
            .assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_INPUT).performTextInput("0")
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(0L, savedOpening!!.openingBalancePaise)

        // Test clearing opening balance via confirmation dialog
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_BUTTON).performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_CLEAR_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_CLEAR_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, clearedCount)
        assertNull(hiddenAccountId)
    }
}
