package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN215AnnualCadenceAndPickerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun istEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(hour, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()

    @Test
    fun annualSubscriptionAcrossMonthQuarterYearScopes_autoDetectsAnnualAndAvoids12xInflation() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val viewModelTeardown = PassbookViewModelTeardownTracker()
        try {
            val dao = db.passbookDao()
            val repo = OfflinePassbookRepository(dao)
            val nov2024 = istEpoch(2024, 11, 10)
            val nov2025 = istEpoch(2025, 11, 12)
            val annualAmountPaise = 1_200_000L // 12,000 INR

            seedTransactions(
                dao = dao,
                nowMillis = nov2025,
                specs =
                    listOf(
                        TxnSpec("txn_2024", "Netflix Annual", annualAmountPaise, nov2024),
                        TxnSpec("txn_2025", "Netflix Annual", annualAmountPaise, nov2025),
                    ),
            )

            val vm = createViewModel(referenceTimeMillis = istEpoch(2025, 11, 20), repo = repo, db = db).also(viewModelTeardown::track)
            ShadowLooper.idleMainLooper()

            // Month scope: 6-month ledger window contains only nov2025, yet 25-month cadence lookback detects ANNUAL
            val monthRecurring = vm.uiState.value.recurringBillsSummary
            val monthItem = monthRecurring.items.firstOrNull { it.merchantKey == "netflix annual" }
            assertNotNull("Expected annual item in Month scope", monthItem)
            assertEquals(PassbookRecurringCadence.ANNUAL, monthItem!!.cadence)
            assertEquals(100_000L, monthItem.monthlyEquivalentPaise)
            assertEquals(1_200_000L, monthItem.annualizedPaise)
            assertEquals(100_000L, monthRecurring.totalMonthlyPaise)
            assertEquals(1_200_000L, monthRecurring.totalAnnualizedPaise)
            val projectedDate =
                Instant.ofEpochMilli(monthItem.projectedNextDebitEpochMillis!!).atZone(ZoneOffset.UTC).toLocalDate()
            assertEquals(LocalDate.of(2026, 11, 12), projectedDate)

            // Quarter scope (Q4 2025)
            vm.setPeriodScope(PassbookPeriodScope.Quarter(year = 2025, quarter = 4))
            ShadowLooper.idleMainLooper()
            val quarterRecurring = vm.uiState.value.recurringBillsSummary
            val quarterItem = quarterRecurring.items.firstOrNull { it.merchantKey == "netflix annual" }
            assertNotNull("Expected annual item in Quarter scope", quarterItem)
            assertEquals(PassbookRecurringCadence.ANNUAL, quarterItem!!.cadence)
            assertEquals(100_000L, quarterRecurring.totalMonthlyPaise)
            assertEquals(1_200_000L, quarterRecurring.totalAnnualizedPaise)

            // Year scope (2025)
            vm.setPeriodScope(PassbookPeriodScope.Year(year = 2025))
            ShadowLooper.idleMainLooper()
            val yearRecurring = vm.uiState.value.recurringBillsSummary
            val yearItem = yearRecurring.items.firstOrNull { it.merchantKey == "netflix annual" }
            assertNotNull("Expected annual item in Year scope", yearItem)
            assertEquals(PassbookRecurringCadence.ANNUAL, yearItem!!.cadence)
            assertEquals(100_000L, yearRecurring.totalMonthlyPaise)
            assertEquals(1_200_000L, yearRecurring.totalAnnualizedPaise)
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Test
    fun cadenceProjection_filtersNonInrTransfersMandatesAndRespectsSelectedAccountFilter() =
        runBlocking {
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val viewModelTeardown = PassbookViewModelTeardownTracker()
            try {
                val dao = db.passbookDao()
                val repo = OfflinePassbookRepository(dao)
                val nov2024 = istEpoch(2024, 11, 10)
                val may2025 = istEpoch(2025, 5, 10)
                val nov2025 = istEpoch(2025, 11, 10)

                seedTransactions(
                    dao = dao,
                    nowMillis = nov2025,
                    specs = buildAccountFilterSpecs(nov2024, may2025, nov2025),
                )
                dao.upsertUserOverride(
                    UserTransactionOverrideEntity(
                        transactionId = "icici_mid",
                        overriddenState = null,
                        overriddenMerchantName = null,
                        updatedAtEpochMillis = nov2025,
                    ),
                )

                val projected =
                    repo
                        .observeRecurringCadenceHistoryInWindow(
                            startInclusiveMillis = istEpoch(2023, 11, 1),
                            endExclusiveMillis = istEpoch(2025, 12, 1),
                        ).first()
                assertEquals(4, projected.size)
                assertEquals(setOf("bank_hdfc_1234", "card_icici_5678"), projected.map { it.accountId }.toSet())
                assertEquals(setOf("INR", "USD"), projected.map { it.currencyCode }.toSet())

                val vm =
                    createViewModel(referenceTimeMillis = istEpoch(2025, 11, 20), repo = repo, db = db).also(viewModelTeardown::track)
                ShadowLooper.idleMainLooper()
                vm.toggleAccountFilter("bank_hdfc_1234")
                ShadowLooper.idleMainLooper()

                val recurring = vm.uiState.value.recurringBillsSummary
                val insurance = recurring.items.firstOrNull { it.merchantKey == "acme insurance" }
                assertNotNull("Expected Acme Insurance when HDFC account selected", insurance)
                assertEquals(PassbookRecurringCadence.ANNUAL, insurance!!.cadence)
                assertEquals(100_000L, recurring.totalMonthlyPaise)
                assertEquals(1_200_000L, recurring.totalAnnualizedPaise)
            } finally {
                viewModelTeardown.cancelAndJoinAll()
                db.close()
            }
        }

    private fun buildAccountFilterSpecs(
        nov2024: Long,
        may2025: Long,
        nov2025: Long,
    ): List<TxnSpec> =
        listOf(
            TxnSpec("hdfc_2024", "Acme Insurance", 1_200_000L, nov2024, accountId = "bank_hdfc_1234"),
            TxnSpec("hdfc_2025", "Acme Insurance", 1_200_000L, nov2025, accountId = "bank_hdfc_1234"),
            TxnSpec("icici_mid", "Acme Insurance", 1_200_000L, may2025, accountId = "card_icici_5678", last4 = "5678"),
            TxnSpec("usd_mid", "Acme Insurance", 1_200_000L, may2025 + 86_400_000L, currencyCode = "USD"),
            TxnSpec(
                "transfer_mid",
                "Acme Insurance",
                1_200_000L,
                may2025 + 2 * 86_400_000L,
                state = FinancialTransactionState.INTERNAL_TRANSFER,
            ),
            TxnSpec(
                "mandate_mid",
                "Acme Insurance",
                1_200_000L,
                may2025 + 3 * 86_400_000L,
                state = FinancialTransactionState.UPCOMING_MANDATE,
                mandateStatus = MandateLifecycleStatus.OPEN,
            ),
            TxnSpec(
                "credit_mid",
                "Acme Insurance",
                1_200_000L,
                may2025 + 4 * 86_400_000L,
                direction = TransactionDirection.CREDIT,
            ),
        )

    @Test
    fun setCadenceOverride_persistsAcrossViewModelRecreationAndResetRestoresInferredCadence() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val viewModelTeardown = PassbookViewModelTeardownTracker()
        try {
            val dao = db.passbookDao()
            val repo = OfflinePassbookRepository(dao)
            val nov2025 = istEpoch(2025, 11, 15)
            // First-year annual subscription: only 1 debit in history -> defaults to MONTHLY (12x inflation)
            seedTransactions(
                dao = dao,
                nowMillis = nov2025,
                specs = listOf(TxnSpec("first_year_1", "Prime Subscription", 1_200_000L, nov2025)),
            )

            val store1 =
                RoomPassbookRecurringCommitmentStore(dao = db.passbookRecurringCommitmentDao(), ioDispatcher = Dispatchers.Unconfined)
            val vm1 =
                createViewModel(referenceTimeMillis = istEpoch(2025, 11, 20), repo = repo, db = db, store = store1)
                    .also(viewModelTeardown::track)
            ShadowLooper.idleMainLooper()

            val before = vm1.uiState.value.recurringBillsSummary
            val beforeItem = before.items.first { it.merchantKey == "prime subscription" }
            assertEquals(PassbookRecurringCadence.MONTHLY, beforeItem.cadence)
            assertEquals(1_200_000L, before.totalMonthlyPaise)
            assertEquals(14_400_000L, before.totalAnnualizedPaise)

            // User overrides cadence to ANNUAL
            vm1.setCadenceOverride("prime subscription", PassbookRecurringCadence.ANNUAL)
            ShadowLooper.idleMainLooper()

            val after = vm1.uiState.value.recurringBillsSummary
            val afterItem = after.items.first { it.merchantKey == "prime subscription" }
            assertEquals(PassbookRecurringCadence.ANNUAL, afterItem.cadence)
            assertEquals(100_000L, afterItem.monthlyEquivalentPaise)
            assertEquals(1_200_000L, afterItem.annualizedPaise)
            assertEquals(100_000L, after.totalMonthlyPaise)
            assertEquals(1_200_000L, after.totalAnnualizedPaise)
            assertEquals(100_000L, after.groupedSections.first().activeMonthlyPaise)

            // Recreate store + ViewModel reading from the same Room DB
            val store2 =
                RoomPassbookRecurringCommitmentStore(dao = db.passbookRecurringCommitmentDao(), ioDispatcher = Dispatchers.Unconfined)
            val vm2 =
                createViewModel(referenceTimeMillis = istEpoch(2025, 11, 20), repo = repo, db = db, store = store2)
                    .also(viewModelTeardown::track)
            ShadowLooper.idleMainLooper()

            val persistedItem =
                vm2.uiState.value.recurringBillsSummary.items
                    .first { it.merchantKey == "prime subscription" }
            assertEquals(PassbookRecurringCadence.ANNUAL, persistedItem.cadence)
            assertEquals(100_000L, vm2.uiState.value.recurringBillsSummary.totalMonthlyPaise)
            assertEquals(1_200_000L, vm2.uiState.value.recurringBillsSummary.totalAnnualizedPaise)

            // Reset clears cadence_override and restores inferred cadence
            vm2.clearRecurringCommitmentOverride("prime subscription")
            ShadowLooper.idleMainLooper()

            assertNull(vm2.uiState.value.recurringCommitmentOverrides["prime subscription"])
            val restoredItem =
                vm2.uiState.value.recurringBillsSummary.items
                    .first { it.merchantKey == "prime subscription" }
            assertEquals(PassbookRecurringCadence.MONTHLY, restoredItem.cadence)
            assertEquals(1_200_000L, vm2.uiState.value.recurringBillsSummary.totalMonthlyPaise)
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Test
    fun commitmentSheet_displaysCadencePickerSavesOverrideAndResetsToAuto() {
        val item =
            PassbookRecurringBillItem(
                merchantKey = "prime subscription",
                merchantDisplayName = "Prime Subscription",
                amountPaise = 1_200_000L,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
                status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                dateEpochMillis = utcEpoch(2025, 11, 15),
                accountLast4 = "1234",
                cadence = PassbookRecurringCadence.MONTHLY,
                commitmentKind = PassbookCommitmentKind.SUBSCRIPTION,
            )
        var savedCadence: PassbookRecurringCadence? = null
        var resetCalled = false

        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringCommitmentSheet(
                    item = item,
                    hideBalances = false,
                    initialCadenceOverride = null,
                    onDismiss = {},
                    onSave = { _, _ -> },
                    onSaveAll = { _, _, cadence -> savedCadence = cadence },
                    onReset = { resetCalled = true },
                )
            }
        }

        // Auto is selected by default and all cadence options are rendered with RadioButton role
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.CADENCE_AUTO_CHIP)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        PassbookRecurringCadence.entries.forEach { cadence ->
            composeRule
                .onNodeWithTag(PassbookRecurringSheetTestTags.cadenceChip(cadence))
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }

        // Select Annual -> dirty dismiss guard triggers if Cancel is clicked
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.cadenceChip(PassbookRecurringCadence.ANNUAL))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.CANCEL_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()

        // Save persists Annual override
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        assertEquals(PassbookRecurringCadence.ANNUAL, savedCadence)
        assertTrue(!resetCalled)
    }

    @Test
    fun commitmentSheet_withExistingCadenceOverrideShowsResetAndCanSelectAuto() {
        val item =
            PassbookRecurringBillItem(
                merchantKey = "prime subscription",
                merchantDisplayName = "Prime Subscription",
                amountPaise = 1_200_000L,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
                status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                dateEpochMillis = utcEpoch(2025, 11, 15),
                accountLast4 = "1234",
                cadence = PassbookRecurringCadence.ANNUAL,
                commitmentKind = PassbookCommitmentKind.SUBSCRIPTION,
            )
        var savedCadence: PassbookRecurringCadence? = PassbookRecurringCadence.ANNUAL
        var resetCalled = false

        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringCommitmentSheet(
                    item = item,
                    hideBalances = false,
                    initialCadenceOverride = PassbookRecurringCadence.ANNUAL,
                    onDismiss = {},
                    onSave = { _, _ -> },
                    onSaveAll = { _, _, cadence -> savedCadence = cadence },
                    onReset = { resetCalled = true },
                )
            }
        }

        composeRule.onNodeWithText("Auto").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.cadenceChip(PassbookRecurringCadence.ANNUAL))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.RESET_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()

        // Selecting Auto and saving clears cadenceOverride (null)
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.CADENCE_AUTO_CHIP)
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        assertNull(savedCadence)
        assertTrue(!resetCalled)
    }

    private fun createViewModel(
        referenceTimeMillis: Long,
        repo: OfflinePassbookRepository,
        db: PrivateSmsDatabase,
        store: PassbookRecurringCommitmentStore =
            RoomPassbookRecurringCommitmentStore(
                dao = db.passbookRecurringCommitmentDao(),
                ioDispatcher = Dispatchers.Unconfined,
            ),
    ): PassbookViewModel =
        PassbookViewModel(
            initialReferenceTimeMillis = referenceTimeMillis,
            engine = PassbookLedgerEngine(),
            repository = repo,
            financeAuthSessionManager = FinanceAuthSessionManager(),
            localMetadataStore = InMemoryPassbookLocalMetadataStore(),
            categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
            budgetStore = InMemoryPassbookBudgetStore(),
            recurringCommitmentStore = store,
            defaultDispatcher = Dispatchers.Unconfined,
            ioDispatcher = Dispatchers.Unconfined,
            ledgerDebounceMillis = 0L,
        )

    private data class TxnSpec(
        val id: String,
        val merchant: String,
        val amountPaise: Long,
        val occurredAt: Long,
        val accountId: String = "bank_hdfc_1234",
        val last4: String = "1234",
        val currencyCode: String = "INR",
        val state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
        val mandateStatus: MandateLifecycleStatus = MandateLifecycleStatus.NONE,
        val direction: TransactionDirection = TransactionDirection.DEBIT,
    )

    private fun seedTransactions(
        dao: PassbookDao,
        nowMillis: Long,
        specs: List<TxnSpec>,
    ) = runBlocking {
        val smsList =
            specs.map { spec ->
                SmsMessageMetaEntity(
                    smsId = "sms_${spec.id}",
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "${spec.currencyCode} ${spec.amountPaise / 100} debited at ${spec.merchant}",
                    timestampEpochMillis = spec.occurredAt,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = spec.occurredAt,
                    updatedAt = spec.occurredAt,
                )
            }
        val accounts =
            specs
                .map { it.accountId to it.last4 }
                .distinct()
                .map { (accountId, last4) -> toAccountEntity(accountId, last4, nowMillis, smsList.last().smsId) }
        val txns = specs.map(::toTransactionEntity)
        dao.upsertSmsMessages(smsList)
        dao.upsertAccounts(accounts)
        dao.upsertTransactions(txns)
    }

    private fun toAccountEntity(
        accountId: String,
        last4: String,
        nowMillis: Long,
        lastSmsId: String,
    ): FinancialAccountEntity {
        val isCard = accountId.startsWith("card_")
        return FinancialAccountEntity(
            accountId = accountId,
            institution = if (isCard) "ICICI Bank" else "HDFC Bank",
            displayName = if (isCard) "ICICI Card" else "HDFC Savings",
            accountKind = if (isCard) AccountKind.RUPAY_CREDIT_CARD else AccountKind.BANK_ACCOUNT,
            last4 = last4,
            reportedBalancePaise = if (isCard) null else 5_000_000L,
            availableCreditLimitPaise = if (isCard) 10_000_000L else null,
            cycleUpiSpendPaise = 0L,
            lastSmsTimestampMillis = nowMillis,
            lastSmsId = lastSmsId,
            createdAt = nowMillis,
            updatedAt = nowMillis,
        )
    }

    private fun toTransactionEntity(spec: TxnSpec): FinancialTransactionEntity {
        val isCard = spec.accountId.startsWith("card_")
        return FinancialTransactionEntity(
            id = spec.id,
            sourceSmsId = "sms_${spec.id}",
            pairedSourceSmsId = null,
            accountId = spec.accountId,
            counterpartyAccountId = null,
            institution = if (isCard) "ICICI Bank" else "HDFC Bank",
            accountKind = if (isCard) AccountKind.RUPAY_CREDIT_CARD else AccountKind.BANK_ACCOUNT,
            last4 = spec.last4,
            counterpartyLast4 = null,
            state = spec.state,
            mandateStatus = spec.mandateStatus,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = "rrn_${spec.id}",
            merchantRaw = spec.merchant.uppercase(),
            merchantNormalized = spec.merchant.lowercase(),
            merchantDisplayName = spec.merchant,
            amountPaise = spec.amountPaise,
            currencyCode = spec.currencyCode,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = spec.occurredAt,
            paymentRail = if (isCard) PaymentRail.RUPAY_CREDIT_UPI else PaymentRail.UPI,
            direction = spec.direction,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = spec.occurredAt,
            updatedAt = spec.occurredAt,
        )
    }
}
