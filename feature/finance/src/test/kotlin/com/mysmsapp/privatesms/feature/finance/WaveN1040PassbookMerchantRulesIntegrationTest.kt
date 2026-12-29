package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1040PassbookMerchantRulesIntegrationTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun roomCustomCategoryStore_addAndDeleteCategory_preservesMultiActionRules() =
        runBlocking {
            val store = RoomPassbookCustomCategoryStore(database.appMetadataDao(), ioDispatcher = Dispatchers.Unconfined)
            store.awaitPendingWrites()
            val petCare = (store.addCustomCategory("Pet Care") as PassbookCustomCategoryCreateResult.Created).category
            val petKey = PassbookCategoryKey.custom(petCare.id)
            val exactMulti =
                PassbookMerchantRuleActions(
                    categoryKey = petKey,
                    renameMerchantTo = "Paws Clinic",
                    tagsToAdd = listOf("vet"),
                    excludeFromSpend = true,
                )
            store.saveMerchantRule("paws clinic", PassbookMerchantRuleMatchMode.EXACT, exactMulti)
            store.saveMerchantRule("petshop only", PassbookMerchantRuleMatchMode.EXACT, petKey)
            store.saveMerchantRule(
                "vetco",
                PassbookMerchantRuleMatchMode.CONTAINS,
                PassbookMerchantRuleActions(categoryKey = petKey, tagsToAdd = listOf("pets")),
            )
            store.addCustomCategory("Hobbies")
            store.awaitPendingWrites()

            val pawsKey = normalizeExactMerchantRuleKey("paws clinic")
            val petShopKey = normalizeExactMerchantRuleKey("petshop only")
            val reloadedAfterAdd =
                RoomPassbookCustomCategoryStore(database.appMetadataDao(), ioDispatcher = Dispatchers.Unconfined)
            reloadedAfterAdd.awaitPendingWrites()
            assertEquals(exactMulti, reloadedAfterAdd.exactMerchantRuleActions.value[pawsKey])

            assertTrue(reloadedAfterAdd.deleteCustomCategory(petCare.id))
            reloadedAfterAdd.awaitPendingWrites()
            val reloadedAfterDelete =
                RoomPassbookCustomCategoryStore(database.appMetadataDao(), ioDispatcher = Dispatchers.Unconfined)
            reloadedAfterDelete.awaitPendingWrites()

            assertNull(reloadedAfterDelete.merchantRules.value[petShopKey])
            assertNull(reloadedAfterDelete.merchantRules.value[pawsKey])
            val strippedExact = reloadedAfterDelete.exactMerchantRuleActions.value[pawsKey]
            assertNotNull(strippedExact)
            assertNull(strippedExact?.categoryKey)
            assertEquals("Paws Clinic", strippedExact?.renameMerchantTo)
            assertEquals(listOf("vet"), strippedExact?.tagsToAdd)
            assertTrue(strippedExact?.excludeFromSpend == true)
            val strippedPattern = reloadedAfterDelete.merchantPatternRules.value.single { it.pattern == "vetco" }
            assertNull(strippedPattern.effectiveCategoryKey)
            assertEquals(listOf("pets"), strippedPattern.tagsToAdd)
        }

    @Test
    fun roomLocalMetadataStore_persistsExcludeOverrideAcrossRestartAndManualEdit() =
        runBlocking {
            val store =
                RoomPassbookLocalMetadataStore(
                    context = app,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            store.awaitPendingWrites()
            val manual =
                ManualCashExpense(
                    id = "${MANUAL_CASH_ID_PREFIX}fx_1",
                    merchantName = "Hotel Paris",
                    amountPaise = 10_000L,
                    category = PassbookExpenseCategory.TRAVEL,
                    occurredAtEpochMillis = 1_770_000_000_000L,
                    note = "Initial",
                    tags = listOf("trip"),
                    updatedAtEpochMillis = 1_770_000_000_000L,
                )
            store.upsertManualCashExpense(manual)
            store.setBilledInrOverride(manual.id, 850_000L)
            store.setExcludeFromSpendOverride(manual.id, false)
            store.setExcludeFromSpendOverride("txn_sms_1", false)
            store.upsertManualCashExpense(manual.copy(note = "Edited note", updatedAtEpochMillis = 1_770_000_100_000L))
            store.awaitPendingWrites()

            val reloaded =
                RoomPassbookLocalMetadataStore(
                    context = app,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            reloaded.awaitPendingWrites()
            val manualAnn = reloaded.annotations.value[manual.id]
            assertEquals("Edited note", manualAnn?.note)
            assertEquals(850_000L, manualAnn?.billedInrOverridePaise)
            assertEquals(false, manualAnn?.excludeFromSpendOverride)
            assertEquals(false, reloaded.annotations.value["txn_sms_1"]?.excludeFromSpendOverride)
        }

    @Test
    fun budgetAlertEvaluation_appliesExactActionsRuleExclusionsAndOptOutPrecedence() =
        runBlocking {
            val zone = ZoneId.of("UTC")
            val ym = YearMonth.of(2026, 4)
            val epochMs =
                LocalDate
                    .of(2026, 4, 10)
                    .atStartOfDay(zone)
                    .toInstant()
                    .toEpochMilli()
            seedBudgetAlertRulesAndBudgets(ym, epochMs)

            val txns =
                listOf(
                    sampleDebit("txn_excluded_exact", "exact excluded", 40_000L, epochMs),
                    sampleDebit("txn_opted_in", "exact excluded", 15_000L, epochMs),
                    sampleDebit("txn_excluded_pattern", "acme reimburse desk", 30_000L, epochMs),
                    sampleDebit("txn_exact_cat", "exact dining", 25_000L, epochMs),
                )
            val summary =
                PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                    yearMonth = ym,
                    monthTransactions = txns,
                    daos =
                        PassbookBudgetEvaluationDaos(
                            budgetDao = database.passbookMonthlyBudgetDao(),
                            categoryOverrideDao = database.passbookCategoryOverrideDao(),
                            appMetadataDao = database.appMetadataDao(),
                        ),
                    zoneId = zone,
                )

            assertEquals(40_000L, summary.overallProgress?.spentPaise)
            val diningBudget =
                summary.categoryProgresses.single {
                    it.categoryKey == PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
                }
            assertEquals(25_000L, diningBudget.spentPaise)
        }

    @Test
    fun budgetRolloverHistoryResolver_appliesExactActionsRuleExclusionsAndOptOutPrecedence() {
        val zone = ZoneId.of("UTC")
        val march = YearMonth.of(2026, 3)
        val epochMs =
            LocalDate
                .of(2026, 3, 15)
                .atStartOfDay(zone)
                .toInstant()
                .toEpochMilli()

        val result = BudgetRolloverHistoryResolver.resolveHistoricalSpend(sampleRolloverInput(march, epochMs, zone))

        val snapshot = result.snapshotsByYearMonth[march.toString()]
        assertNotNull(snapshot)
        assertEquals(30_000L, snapshot?.netSpendPaise)
        assertEquals(
            18_000L,
            snapshot?.categoryTotalsByKeyPaise?.get(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)),
        )
        assertFalse(snapshot?.merchantTotalsByKeyPaise?.containsKey("corp reimburse hub") == true)
    }

    private suspend fun seedBudgetAlertRulesAndBudgets(
        ym: YearMonth,
        epochMs: Long,
    ) {
        val customStore = RoomPassbookCustomCategoryStore(database.appMetadataDao(), ioDispatcher = Dispatchers.Unconfined)
        val localStore =
            RoomPassbookLocalMetadataStore(
                context = app,
                appMetadataDao = database.appMetadataDao(),
                ioDispatcher = Dispatchers.Unconfined,
            )
        customStore.awaitPendingWrites()
        localStore.awaitPendingWrites()
        customStore.saveMerchantRule(
            pattern = "exact excluded",
            matchMode = PassbookMerchantRuleMatchMode.EXACT,
            actions = PassbookMerchantRuleActions(excludeFromSpend = true),
        )
        customStore.saveMerchantRule(
            pattern = "exact dining",
            matchMode = PassbookMerchantRuleMatchMode.EXACT,
            actions =
                PassbookMerchantRuleActions(
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                    renameMerchantTo = "Dining Club",
                ),
        )
        customStore.saveMerchantRule(
            pattern = "reimburse",
            matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
            actions = PassbookMerchantRuleActions(excludeFromSpend = true),
        )
        localStore.setExcludeFromSpendOverride("txn_opted_in", false)
        customStore.awaitPendingWrites()
        localStore.awaitPendingWrites()
        database.passbookMonthlyBudgetDao().upsert(
            PassbookMonthlyBudgetEntity(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = ym.toString(),
                limitPaise = 100_000L,
                updatedAtEpochMillis = epochMs,
            ),
        )
        database.passbookMonthlyBudgetDao().upsert(
            PassbookMonthlyBudgetEntity(
                scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
                yearMonth = ym.toString(),
                limitPaise = 50_000L,
                updatedAtEpochMillis = epochMs,
            ),
        )
    }

    private fun sampleRolloverInput(
        march: YearMonth,
        epochMs: Long,
        zone: ZoneId,
    ): RolloverHistoryResolutionInput =
        RolloverHistoryResolutionInput(
            lookbackMonths = listOf(march),
            transactions =
                listOf(
                    sampleDebit("h_excl_exact", "exact excluded", 40_000L, epochMs),
                    sampleDebit("h_opted_in", "exact excluded", 12_000L, epochMs),
                    sampleDebit("h_excl_pattern", "corp reimburse hub", 35_000L, epochMs),
                    sampleDebit("h_exact_cat", "exact dining", 18_000L, epochMs),
                ),
            exactMerchantRuleActions =
                mapOf(
                    "exact excluded" to PassbookMerchantRuleActions(excludeFromSpend = true),
                    "exact dining" to
                        PassbookMerchantRuleActions(
                            categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                            renameMerchantTo = "Dining Club",
                        ),
                ),
            merchantPatternRules =
                listOf(
                    PassbookMerchantPatternRule(
                        pattern = "reimburse",
                        categoryKey = PassbookCategoryKey.KEEP_CURRENT,
                        excludeFromSpend = true,
                    ),
                ),
            transactionAnnotations =
                mapOf(
                    "h_opted_in" to
                        TransactionAnnotation(
                            transactionId = "h_opted_in",
                            excludeFromSpendOverride = false,
                            updatedAtEpochMillis = epochMs,
                        ),
                ),
            zoneId = zone,
        )

    private fun sampleDebit(
        id: String,
        merchant: String,
        amountPaise: Long,
        occurredAtEpochMillis: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = "acct_hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            direction = TransactionDirection.DEBIT,
            state = FinancialTransactionState.POSTED_EXPENSE,
            amountPaise = amountPaise,
            merchantDisplayName = merchant,
            merchantRaw = merchant,
            merchantNormalized = merchant,
            paymentRail = PaymentRail.UPI,
            occurredAtEpochMillis = occurredAtEpochMillis,
        )
}
