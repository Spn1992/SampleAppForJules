package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleRepository
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1197PassbookFinanceLockGuardTest {
    private val viewModelTeardown = PassbookViewModelTeardownTracker()
    private val testDispatcher = StandardTestDispatcher()
    private val referenceMillis =
        LocalDate
            .of(2026, 4, 15)
            .atTime(12, 0)
            .atZone(ZoneId.of("Asia/Kolkata"))
            .toInstant()
            .toEpochMilli()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll { testDispatcher.scheduler.advanceUntilIdle() }
        Dispatchers.resetMain()
        if (db.isOpen) db.close()
    }

    private fun createLockedHarness(withRoomRepos: Boolean = false): WaveN1197LockedHarness {
        val authManager =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("1234".toCharArray())
                setFinanceLockEnabled(true)
                lockSession()
            }
        val engine = PassbookLedgerEngine()
        val repository = if (withRoomRepos) OfflinePassbookRepository(db.passbookDao()) else null
        val customSmsRuleRepo =
            if (withRoomRepos) {
                CustomSmsParserRuleRepository(
                    dao = db.customSmsParserRuleDao(),
                    ledgerEngine = engine,
                )
            } else {
                null
            }
        val categoryOverrideStore = InMemoryPassbookCategoryOverrideStore()
        val customCategoryStore = InMemoryPassbookCustomCategoryStore()
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val recurringCommitmentStore = InMemoryPassbookRecurringCommitmentStore()
        val manualRecurringStore = InMemoryPassbookManualRecurringStore()
        val netWorthStore = InMemoryPassbookNetWorthStore()
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = referenceMillis,
                engine = engine,
                repository = repository,
                financeAuthSessionManager = authManager,
                defaultDispatcher = testDispatcher,
                ioDispatcher = testDispatcher,
                categoryOverrideStore = categoryOverrideStore,
                localMetadataStore = localMetadataStore,
                customCategoryStore = customCategoryStore,
                recurringCommitmentStore = recurringCommitmentStore,
                netWorthStore = netWorthStore,
                manualRecurringStore = manualRecurringStore,
                customSmsParserRuleRepository = customSmsRuleRepo,
            ).also(viewModelTeardown::track)
        return WaveN1197LockedHarness(
            authManager = authManager,
            vm = vm,
            repository = repository,
            customSmsRuleRepo = customSmsRuleRepo,
            categoryOverrideStore = categoryOverrideStore,
            customCategoryStore = customCategoryStore,
            localMetadataStore = localMetadataStore,
            recurringCommitmentStore = recurringCommitmentStore,
            manualRecurringStore = manualRecurringStore,
            netWorthStore = netWorthStore,
        )
    }

    @Test
    fun `bulk transaction mutators reject while locked and persist when unlocked`() =
        runTest(testDispatcher) {
            val h = createLockedHarness()
            val cash =
                ManualCashExpense(
                    id = "cash_bulk_1",
                    merchantName = "Metro Cafe",
                    amountPaise = 450_00L,
                    occurredAtEpochMillis = referenceMillis - 3_600_000L,
                )
            h.localMetadataStore.upsertManualCashExpense(cash)
            advanceUntilIdle()
            assertTrue(h.vm.uiState.value.isFinanceLocked)

            val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
            h.vm.bulkSetCategoryKeyOverride(setOf("txn_bulk_1", cash.id), foodKey)
            h.vm.bulkAddTags(setOf("txn_bulk_1"), listOf("work"))
            h.vm.bulkSetExcludedFromSpend(setOf(cash.id), excludedFromSpend = true)

            assertNull(h.categoryOverrideStore.keyOverrides.value["txn_bulk_1"])
            assertNull(h.localMetadataStore.annotations.value["txn_bulk_1"])
            assertNull(h.localMetadataStore.annotations.value[cash.id])
            assertNull(
                h.localMetadataStore.manualCashExpenses.value
                    .first { it.id == cash.id }
                    .category,
            )

            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()
            assertFalse(h.vm.uiState.value.isFinanceLocked)

            h.vm.bulkSetCategoryKeyOverride(setOf("txn_bulk_1", cash.id), foodKey)
            h.vm.bulkAddTags(setOf("txn_bulk_1"), listOf("work"))
            h.vm.bulkSetExcludedFromSpend(setOf(cash.id), excludedFromSpend = true)

            assertEquals(foodKey, h.categoryOverrideStore.keyOverrides.value["txn_bulk_1"])
            assertEquals(
                PassbookExpenseCategory.FOOD_AND_DINING,
                h.localMetadataStore.manualCashExpenses.value
                    .first { it.id == cash.id }
                    .category,
            )
            assertEquals(
                listOf("work"),
                h.localMetadataStore.annotations.value["txn_bulk_1"]
                    ?.tags,
            )
            assertEquals(
                true,
                h.localMetadataStore.annotations.value[cash.id]
                    ?.excludedFromSpend,
            )
        }

    @Test
    fun `category and merchant rule mutators reject while locked and persist when unlocked`() =
        runTest(testDispatcher) {
            val h = createLockedHarness()
            val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
            val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
            val cash =
                ManualCashExpense(
                    id = "cash_rule_1",
                    merchantName = "VERIFY_MERCHANT",
                    amountPaise = 200_00L,
                    occurredAtEpochMillis = referenceMillis - 1_000L,
                )
            h.localMetadataStore.upsertManualCashExpense(cash)
            h.categoryOverrideStore.setCategoryKeyOverride("txn_cat_keep", foodKey)
            h.categoryOverrideStore.setCategoryKeyOverride(cash.id, travelKey)
            val seededRuleResult =
                h.customCategoryStore.saveMerchantRule(
                    pattern = "SEEDED_RULE",
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                    categoryKey = foodKey,
                )
            assertTrue(seededRuleResult is PassbookMerchantRuleSaveResult.Saved)
            advanceUntilIdle()
            assertTrue(h.vm.uiState.value.isFinanceLocked)

            val lockedResults = exerciseCategoryAndMerchantRuleMutators(h.vm, travelKey, foodKey)
            assertTrue(lockedResults.saveOverload1 is PassbookMerchantRuleSaveResult.Invalid)
            assertTrue(lockedResults.saveOverload2 is PassbookMerchantRuleSaveResult.Invalid)
            assertFalse(lockedResults.deletedSeeded)
            assertEquals(0, lockedResults.retro1Count)
            assertEquals(0, lockedResults.retro2Count)
            assertNull(h.categoryOverrideStore.keyOverrides.value["txn_cat_1"])
            assertNull(h.categoryOverrideStore.keyOverrides.value["txn_cat_2"])
            assertEquals(foodKey, h.categoryOverrideStore.keyOverrides.value["txn_cat_keep"])
            assertTrue(
                h.customCategoryStore.merchantRules.value
                    .isEmpty(),
            )
            assertEquals(
                listOf("seeded_rule"),
                h.customCategoryStore.merchantPatternRules.value
                    .map { it.pattern },
            )

            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()
            assertFalse(h.vm.uiState.value.isFinanceLocked)

            val unlockedResults = exerciseCategoryAndMerchantRuleMutators(h.vm, travelKey, foodKey)
            assertTrue(unlockedResults.saveOverload1 is PassbookMerchantRuleSaveResult.Saved)
            assertTrue(unlockedResults.saveOverload2 is PassbookMerchantRuleSaveResult.Saved)
            assertTrue(unlockedResults.deletedSeeded)
            assertEquals(1, unlockedResults.retro1Count)
            assertEquals(travelKey, h.categoryOverrideStore.keyOverrides.value["txn_cat_1"])
            assertEquals(travelKey, h.categoryOverrideStore.keyOverrides.value["txn_cat_2"])
            assertNull(h.categoryOverrideStore.keyOverrides.value["txn_cat_keep"])
            assertEquals(foodKey, h.customCategoryStore.merchantRules.value["swiggy"])
            assertFalse(
                h.customCategoryStore.merchantPatternRules.value
                    .any { it.pattern == "seeded_rule" },
            )
        }

    @Test
    fun `recurring commitment and manual recurring template mutators reject while locked and persist when unlocked`() =
        runTest(testDispatcher) {
            val h = createLockedHarness()
            h.recurringCommitmentStore.setLifecycleState("seeded_sub", PassbookCommitmentLifecycleState.ACTIVE)
            val seededTemplate = sampleManualTemplate("mrt_seeded", "House Rent", 2_000_000L, LocalDate.of(2026, 4, 1))
            val newTemplate = sampleManualTemplate("mrt_new", "Gym Membership", 150_000L, LocalDate.of(2026, 4, 5))
            h.manualRecurringStore.upsertTemplate(seededTemplate)
            advanceUntilIdle()
            assertTrue(h.vm.uiState.value.isFinanceLocked)

            exerciseRecurringMutators(h.vm, seededTemplate.id, newTemplate, deleteSeeded = true)
            assertEquals(setOf("seeded_sub"), h.recurringCommitmentStore.overrides.value.keys)
            assertEquals(
                listOf(seededTemplate.id),
                h.manualRecurringStore.templates.value
                    .map { it.id },
            )
            assertEquals(
                PassbookCommitmentLifecycleState.ACTIVE,
                h.manualRecurringStore.templates.value
                    .first { it.id == seededTemplate.id }
                    .lifecycleState,
            )

            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()
            assertFalse(h.vm.uiState.value.isFinanceLocked)

            exerciseRecurringMutators(h.vm, seededTemplate.id, newTemplate, deleteSeeded = false)
            assertEquals(
                PassbookCommitmentLifecycleState.PAUSED,
                h.manualRecurringStore.templates.value
                    .first { it.id == seededTemplate.id }
                    .lifecycleState,
            )
            h.vm.deleteManualRecurringTemplate(seededTemplate.id)
            assertUnlockedRecurringState(h, newTemplate.id)
        }

    @Test
    fun `account fx refund cash wallet cycle and credit card config mutators reject while locked and persist when unlocked`() =
        runTest(testDispatcher) {
            val h = createLockedHarness(withRoomRepos = true)
            val dao = db.passbookDao()
            seedAccountAndMetadataState(dao, h.localMetadataStore, referenceMillis)
            advanceUntilIdle()
            assertTrue(h.vm.uiState.value.isFinanceLocked)

            exerciseAccountAndMetadataMutators(h.vm, referenceMillis)
            advanceUntilIdle()
            assertLockedAccountAndMetadataState(dao, h.localMetadataStore)

            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()
            assertFalse(h.vm.uiState.value.isFinanceLocked)

            exerciseAccountAndMetadataMutators(h.vm, referenceMillis)
            advanceUntilIdle()
            assertUnlockedAccountAndMetadataState(dao, h.localMetadataStore)
        }

    @Test
    fun `applyTransactionOverride both overloads reject while locked and persist when unlocked`() =
        runTest(testDispatcher) {
            val h = createLockedHarness(withRoomRepos = true)
            val dao = db.passbookDao()
            advanceUntilIdle()
            assertTrue(h.vm.uiState.value.isFinanceLocked)

            h.vm.applyTransactionOverride(
                transactionId = "verify_override_3arg",
                newState = FinancialTransactionState.POSTED_EXPENSE,
                newMerchantName = "LockedMerchant3",
            )
            h.vm.applyTransactionOverride(
                transactionId = "verify_override_4arg",
                newState = FinancialTransactionState.POSTED_EXPENSE,
                newMerchantName = "LockedMerchant4",
                overriddenAmountPaise = 25_00L,
            )
            advanceUntilIdle()
            assertTrue(dao.getOverridesSnapshot().isEmpty())

            // Unlock, queue coroutine, then immediately lock before coroutine executes IO
            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()
            assertFalse(h.vm.uiState.value.isFinanceLocked)

            h.vm.applyTransactionOverride(
                transactionId = "verify_override_midflight",
                newState = FinancialTransactionState.POSTED_EXPENSE,
                newMerchantName = "MidFlightLocked",
                overriddenAmountPaise = 42_00L,
            )
            h.authManager.lockSession()
            advanceUntilIdle()
            assertTrue(dao.getOverridesSnapshot().isEmpty())

            // Now unlock and allow coroutine to complete
            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()

            h.vm.applyTransactionOverride(
                transactionId = "verify_override_3arg",
                newState = FinancialTransactionState.POSTED_EXPENSE,
                newMerchantName = "UnlockedMerchant3",
            )
            h.vm.applyTransactionOverride(
                transactionId = "verify_override_4arg",
                newState = FinancialTransactionState.POSTED_EXPENSE,
                newMerchantName = "UnlockedMerchant4",
                overriddenAmountPaise = 25_00L,
            )
            advanceUntilIdle()

            val persisted = dao.getOverridesSnapshot().associateBy { it.transactionId }
            assertEquals("UnlockedMerchant3", persisted["verify_override_3arg"]?.overriddenMerchantName)
            assertEquals("UnlockedMerchant4", persisted["verify_override_4arg"]?.overriddenMerchantName)
            assertEquals(25_00L, persisted["verify_override_4arg"]?.overriddenAmountPaise)
        }

    @Test
    fun `custom SMS parser rule mutators block during stale UI lock window and persist when unlocked`() =
        runTest(testDispatcher) {
            val h = createLockedHarness(withRoomRepos = true)
            val ruleRepo = requireNotNull(h.customSmsRuleRepo)
            val seededRule =
                CustomSmsParserRule(
                    ruleId = "seeded_custom_rule",
                    senderPattern = "SEEDBANK*",
                    debitKeywords = listOf("debited"),
                    enabled = true,
                )
            assertTrue(ruleRepo.saveRule(seededRule) is CustomSmsParserRuleSaveResult.Saved)

            // Unlock and drain collectors so _uiState.value.isFinanceLocked == false
            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()
            assertFalse(h.vm.uiState.value.isFinanceLocked)

            // Immediately lock session WITHOUT draining collectors (stale UI lock window)
            h.authManager.lockSession()
            assertFalse(h.vm.uiState.value.isFinanceLocked)

            var callbackInvokedWhileLocked = false
            val blockedRule =
                CustomSmsParserRule(
                    ruleId = "verify_custom_rule_1",
                    senderPattern = "VERIFY*",
                    debitKeywords = listOf("debited"),
                )
            h.vm.saveCustomSmsParserRule(blockedRule) { callbackInvokedWhileLocked = true }
            h.vm.toggleCustomSmsParserRule(seededRule.ruleId, enabled = false)
            h.vm.deleteCustomSmsParserRule(seededRule.ruleId)
            advanceUntilIdle()

            assertFalse(callbackInvokedWhileLocked)
            val rulesAfterLocked = ruleRepo.observeAllRules().first()
            assertEquals(listOf(seededRule.ruleId), rulesAfterLocked.map { it.ruleId })
            assertTrue(rulesAfterLocked.first().enabled)

            // Unlock and verify all three mutators succeed
            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()
            assertFalse(h.vm.uiState.value.isFinanceLocked)

            var savedResult: CustomSmsParserRuleSaveResult? = null
            h.vm.saveCustomSmsParserRule(blockedRule) { savedResult = it }
            h.vm.toggleCustomSmsParserRule(seededRule.ruleId, enabled = false)
            advanceUntilIdle()

            assertNotNull(savedResult)
            assertTrue(savedResult is CustomSmsParserRuleSaveResult.Saved)
            val rulesAfterSaveAndToggle = ruleRepo.observeAllRules().first().associateBy { it.ruleId }
            assertNotNull(rulesAfterSaveAndToggle[blockedRule.ruleId])
            assertEquals(false, rulesAfterSaveAndToggle[seededRule.ruleId]?.enabled)

            h.vm.deleteCustomSmsParserRule(seededRule.ruleId)
            advanceUntilIdle()
            val rulesAfterDelete = ruleRepo.observeAllRules().first().map { it.ruleId }
            assertEquals(listOf(blockedRule.ruleId), rulesAfterDelete)
        }

    @Test
    fun `setFinanceLockEnabled ignores unauthenticated disable or unlock while locked and succeeds after unlock`() =
        runTest(testDispatcher) {
            val h = createLockedHarness()
            advanceUntilIdle()
            assertTrue(h.authManager.isFinanceLockEnabled.value)
            assertFalse(h.authManager.isFinanceUnlocked.value)

            // Unauthenticated disable and unlock attempts must fail closed without throwing
            h.vm.setFinanceLockEnabled(enabled = false, unlockCurrentSession = false)
            assertTrue(h.authManager.isFinanceLockEnabled.value)
            assertFalse(h.authManager.isFinanceUnlocked.value)

            h.vm.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            assertTrue(h.authManager.isFinanceLockEnabled.value)
            assertFalse(h.authManager.isFinanceUnlocked.value)

            // Lock tightening remains allowed while locked
            h.vm.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            assertTrue(h.authManager.isFinanceLockEnabled.value)
            assertFalse(h.authManager.isFinanceUnlocked.value)

            // Authenticated session can disable Finance Lock
            assertTrue(h.authManager.unlockWithPin("1234".toCharArray()))
            h.vm.setFinanceLockEnabled(enabled = false)
            assertFalse(h.authManager.isFinanceLockEnabled.value)
            assertTrue(h.authManager.isFinanceUnlocked.value)
        }
}

private data class WaveN1197LockedHarness(
    val authManager: FinanceAuthSessionManager,
    val vm: PassbookViewModel,
    val repository: OfflinePassbookRepository?,
    val customSmsRuleRepo: CustomSmsParserRuleRepository?,
    val categoryOverrideStore: InMemoryPassbookCategoryOverrideStore,
    val customCategoryStore: InMemoryPassbookCustomCategoryStore,
    val localMetadataStore: InMemoryPassbookLocalMetadataStore,
    val recurringCommitmentStore: InMemoryPassbookRecurringCommitmentStore,
    val manualRecurringStore: InMemoryPassbookManualRecurringStore,
    val netWorthStore: InMemoryPassbookNetWorthStore,
)

private data class MerchantRuleExerciseResult(
    val saveOverload1: PassbookMerchantRuleSaveResult,
    val saveOverload2: PassbookMerchantRuleSaveResult,
    val deletedSeeded: Boolean,
    val retro1Count: Int,
    val retro2Count: Int,
)

private fun exerciseCategoryAndMerchantRuleMutators(
    vm: PassbookViewModel,
    travelKey: PassbookCategoryKey,
    foodKey: PassbookCategoryKey,
): MerchantRuleExerciseResult {
    vm.setCategoryOverride("txn_cat_1", PassbookExpenseCategory.TRAVEL)
    vm.setCategoryKeyOverride("txn_cat_2", travelKey)
    vm.clearCategoryOverride("txn_cat_keep")
    vm.setMerchantCategoryRule("SWIGGY", foodKey)
    val saveOverload1 =
        vm.saveMerchantRule(
            pattern = "VERIFY_MERCHANT",
            matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
            categoryKey = foodKey,
        )
    val saveOverload2 =
        vm.saveMerchantRule(
            pattern = "VERIFY_ACTIONS",
            matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
            actions = PassbookMerchantRuleActions(categoryKey = travelKey),
        )
    val deletedSeeded = vm.deleteMerchantRule("SEEDED_RULE", PassbookMerchantRuleMatchMode.CONTAINS)
    val retro1Count =
        vm.applyMerchantRuleRetroactively(
            pattern = "VERIFY_MERCHANT",
            matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
            categoryKey = foodKey,
        )
    val retro2Count =
        vm.applyMerchantRuleRetroactively(
            pattern = "VERIFY_MERCHANT",
            matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
            actions = PassbookMerchantRuleActions(categoryKey = foodKey),
        )
    return MerchantRuleExerciseResult(
        saveOverload1 = saveOverload1,
        saveOverload2 = saveOverload2,
        deletedSeeded = deletedSeeded,
        retro1Count = retro1Count,
        retro2Count = retro2Count,
    )
}

private fun sampleManualTemplate(
    id: String,
    merchantName: String,
    amountPaise: Long,
    startDate: LocalDate,
): ManualRecurringTemplate =
    ManualRecurringTemplate(
        id = id,
        direction = TransactionDirection.DEBIT,
        merchantName = merchantName,
        amountPaise = amountPaise,
        cadence = PassbookRecurringCadence.MONTHLY,
        startDate = startDate,
    )

private fun exerciseRecurringMutators(
    vm: PassbookViewModel,
    seededTemplateId: String,
    newTemplate: ManualRecurringTemplate,
    deleteSeeded: Boolean,
) {
    vm.setRecurringCommitmentLifecycleState("netflix", PassbookCommitmentLifecycleState.PAUSED)
    vm.setRecurringCommitmentRemainingInstallments("loan_emi", 6)
    vm.setCadenceOverride("spotify", PassbookRecurringCadence.ANNUAL)
    vm.updateRecurringCommitmentOverride("prime", PassbookCommitmentLifecycleState.CANCELLED, 2)
    vm.updateRecurringCommitmentOverride(
        "icloud",
        PassbookCommitmentLifecycleState.PAUSED,
        3,
        PassbookRecurringCadence.QUARTERLY,
    )
    vm.clearRecurringCommitmentOverride("seeded_sub")
    vm.saveManualRecurringTemplate(newTemplate)
    vm.setManualRecurringTemplateLifecycleState(seededTemplateId, PassbookCommitmentLifecycleState.PAUSED)
    if (deleteSeeded) {
        vm.deleteManualRecurringTemplate(seededTemplateId)
    }
}

private fun assertUnlockedRecurringState(
    h: WaveN1197LockedHarness,
    expectedTemplateId: String,
) {
    assertNull(h.recurringCommitmentStore.overrides.value["seeded_sub"])
    assertEquals(
        PassbookCommitmentLifecycleState.PAUSED,
        h.recurringCommitmentStore.overrides.value["netflix"]
            ?.lifecycleState,
    )
    assertEquals(
        6,
        h.recurringCommitmentStore.overrides.value["loan_emi"]
            ?.remainingInstallments,
    )
    assertEquals(
        PassbookRecurringCadence.ANNUAL,
        h.recurringCommitmentStore.overrides.value["spotify"]
            ?.cadenceOverride,
    )
    assertEquals(
        2,
        h.recurringCommitmentStore.overrides.value["prime"]
            ?.remainingInstallments,
    )
    assertEquals(
        PassbookRecurringCadence.QUARTERLY,
        h.recurringCommitmentStore.overrides.value["icloud"]
            ?.cadenceOverride,
    )
    assertEquals(
        listOf(expectedTemplateId),
        h.manualRecurringStore.templates.value
            .map { it.id },
    )
}

private suspend fun seedAccountAndMetadataState(
    dao: com.mysmsapp.privatesms.core.database.PassbookDao,
    localMetadataStore: InMemoryPassbookLocalMetadataStore,
    referenceMillis: Long,
) {
    dao.upsertAccounts(
        listOf(
            FinancialAccountEntity(
                accountId = "cc_acct_1",
                institution = "HDFC Bank",
                displayName = "HDFC Card",
                accountKind = AccountKind.CREDIT_CARD,
                last4 = "4242",
                reportedBalancePaise = null,
                availableCreditLimitPaise = 10_000_000L,
                cycleUpiSpendPaise = 0L,
                lastSmsTimestampMillis = referenceMillis,
                lastSmsId = "sms_cc_seed",
                createdAt = referenceMillis,
                updatedAt = referenceMillis,
                totalCreditLimitPaise = 20_000_000L,
                billingCycleDay = 10,
            ),
        ),
    )
    localMetadataStore.setOfflineFxRate("USD", 84_000_000L)
    localMetadataStore.setAccountHidden("hidden_sms_acct", true)
    localMetadataStore.setCashWalletOpeningBalance(100_000L, referenceMillis - 86_400_000L)
    localMetadataStore.linkRefund("refund_seed", "debit_seed", 50_00L)
}

private fun exerciseAccountAndMetadataMutators(
    vm: PassbookViewModel,
    referenceMillis: Long,
) {
    vm.setTransactionBilledInrOverride("txn_fx_1", 99_900L)
    vm.setOfflineFxRate("EUR", 91_000_000L)
    vm.removeOfflineFxRate("USD")
    vm.setAccountHidden("acct_new_hide", true)
    vm.restoreAllHiddenAccounts()
    vm.setAccountNickname("verify_acc_1", "VerifyNickname")
    vm.setCashWalletOpeningBalance(999_000L, referenceMillis)
    vm.clearCashWalletOpeningBalance()
    vm.setAccountCreditCardConfig("cc_acct_1", 50_000_000L, 20)
    vm.linkRefund("refund_new", "debit_new", 75_00L)
    vm.unlinkRefund("refund_seed", "debit_seed")
    vm.setFinancialMonthStartDay(15)
}

private suspend fun assertLockedAccountAndMetadataState(
    dao: com.mysmsapp.privatesms.core.database.PassbookDao,
    localMetadataStore: InMemoryPassbookLocalMetadataStore,
) {
    assertNull(localMetadataStore.annotations.value["txn_fx_1"]?.billedInrOverridePaise)
    assertEquals(84_000_000L, localMetadataStore.offlineFxRates.value["USD"]?.rateMicroInrPerUnit)
    assertNull(localMetadataStore.offlineFxRates.value["EUR"])
    assertEquals(setOf("hidden_sms_acct"), localMetadataStore.hiddenAccountIds.value)
    assertNull(localMetadataStore.accountNicknames.value["verify_acc_1"])
    assertEquals(100_000L, localMetadataStore.cashWalletOpeningBalance.value?.openingBalancePaise)
    val cardWhileLocked = dao.getAccountsSnapshot().first { it.accountId == "cc_acct_1" }
    assertEquals(20_000_000L, cardWhileLocked.totalCreditLimitPaise)
    assertEquals(10, cardWhileLocked.billingCycleDay)
    assertEquals(1, localMetadataStore.refundLinks.value.size)
    assertEquals(
        "refund_seed",
        localMetadataStore.refundLinks.value
            .first()
            .refundTransactionId,
    )
    assertEquals(1, localMetadataStore.financialMonthStartDay.value)
}

private suspend fun assertUnlockedAccountAndMetadataState(
    dao: com.mysmsapp.privatesms.core.database.PassbookDao,
    localMetadataStore: InMemoryPassbookLocalMetadataStore,
) {
    assertEquals(99_900L, localMetadataStore.annotations.value["txn_fx_1"]?.billedInrOverridePaise)
    assertNull(localMetadataStore.offlineFxRates.value["USD"])
    assertEquals(91_000_000L, localMetadataStore.offlineFxRates.value["EUR"]?.rateMicroInrPerUnit)
    assertTrue(localMetadataStore.hiddenAccountIds.value.isEmpty())
    assertEquals("VerifyNickname", localMetadataStore.accountNicknames.value["verify_acc_1"])
    assertNull(localMetadataStore.cashWalletOpeningBalance.value)
    val cardUnlocked = dao.getAccountsSnapshot().first { it.accountId == "cc_acct_1" }
    assertEquals(50_000_000L, cardUnlocked.totalCreditLimitPaise)
    assertEquals(20, cardUnlocked.billingCycleDay)
    assertEquals(
        listOf("refund_new"),
        localMetadataStore.refundLinks.value
            .map { it.refundTransactionId },
    )
    assertEquals(15, localMetadataStore.financialMonthStartDay.value)
}
