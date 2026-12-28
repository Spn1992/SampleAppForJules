package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookCustomCategoryAndMerchantRuleTest {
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

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val engine = PassbookLedgerEngine()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    @Test
    fun codec_roundTripsAndEnforcesCapsAndHandlesCorruptJson() {
        val categories =
            (1..55).map { idx ->
                PassbookCustomCategory(
                    id = "cat-$idx",
                    label = "Category $idx",
                    createdAtEpochMillis = 1_000L + idx,
                    updatedAtEpochMillis = 1_000L + idx,
                )
            }
        val encodedCats = PassbookCustomCategoryCodec.encodeCustomCategories(categories)
        val decodedCats = PassbookCustomCategoryCodec.decodeCustomCategories(encodedCats)
        assertEquals(MAX_CUSTOM_CATEGORIES, decodedCats.size)
        assertEquals("cat-1", decodedCats.first().id)
        assertEquals("Category 1", decodedCats.first().label)

        val rules =
            (1..520).associate { idx ->
                "merchant-$idx" to PassbookCategoryKey.custom("cat-1")
            }
        val encodedRules = PassbookCustomCategoryCodec.encodeMerchantRules(rules)
        val decodedRules = PassbookCustomCategoryCodec.decodeMerchantRules(encodedRules)
        assertEquals(MAX_MERCHANT_CATEGORY_RULES, decodedRules.size)
        assertEquals(PassbookCategoryKey.custom("cat-1"), decodedRules["merchant1"])

        assertTrue(PassbookCustomCategoryCodec.decodeCustomCategories("{not-json").isEmpty())
        assertTrue(PassbookCustomCategoryCodec.decodeMerchantRules("[]").isEmpty())
    }

    @Test
    fun store_validatesEmptyDuplicateLimit_andPersistsAndErasesInRoom() =
        runBlocking {
            val store =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertEquals(
                PassbookCustomCategoryCreateResult.Invalid(PassbookCustomCategoryValidationError.EMPTY),
                store.addCustomCategory("   "),
            )
            assertEquals(
                PassbookCustomCategoryCreateResult.Invalid(PassbookCustomCategoryValidationError.DUPLICATE),
                store.addCustomCategory("Food & Dining"),
            )

            val created =
                store.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created
            assertEquals("Pets", created.category.label)

            assertEquals(
                PassbookCustomCategoryCreateResult.Invalid(PassbookCustomCategoryValidationError.DUPLICATE),
                store.addCustomCategory("  pets "),
            )

            store.setMerchantCategoryRule("PetCo", created.category.key)
            store.awaitPendingWrites()
            assertEquals(created.category.key, store.merchantRules.value["petco"])

            // Hydrate a second store from Room to verify persistence
            val reloaded =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            reloaded.awaitPendingWrites()
            assertEquals(1, reloaded.customCategories.value.size)
            assertEquals(
                "Pets",
                reloaded.customCategories.value
                    .first()
                    .label,
            )
            assertEquals(created.category.key, reloaded.merchantRules.value["petco"])

            // Deleting custom category removes merchant rules pointing to it
            assertTrue(store.deleteCustomCategory(created.category.id))
            assertTrue(store.customCategories.value.isEmpty())
            assertTrue(store.merchantRules.value.isEmpty())

            // Enforce 50-category cap
            for (i in 1..MAX_CUSTOM_CATEGORIES) {
                val res = store.addCustomCategory("Custom $i")
                assertTrue(res is PassbookCustomCategoryCreateResult.Created)
            }
            assertEquals(
                PassbookCustomCategoryCreateResult.Invalid(PassbookCustomCategoryValidationError.LIMIT_REACHED),
                store.addCustomCategory("Overflow 51"),
            )

            // Data erasure clears everything
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertTrue(store.customCategories.value.isEmpty())
            assertTrue(store.merchantRules.value.isEmpty())
        }

    @Test
    fun categorizer_strictPrecedence_overrideOverMerchantRuleOverBuiltInOverOther() {
        val petsKey = PassbookCategoryKey.custom("pets")
        val swiggyTxn = sampleTxn(id = "txn-swiggy", merchant = "Swiggy")
        val merchantRules = mapOf("swiggy" to petsKey)

        // 1. Per-transaction override wins over merchant rule
        assertEquals(
            PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
            PassbookExpenseCategorizer.categorizeKey(
                txn = swiggyTxn,
                categoryOverrideKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                merchantRules = merchantRules,
                validCustomCategoryIds = setOf("pets"),
            ),
        )

        // 2. Merchant rule wins over built-in keyword (Swiggy -> Food & Dining)
        assertEquals(
            petsKey,
            PassbookExpenseCategorizer.categorizeKey(
                txn = swiggyTxn,
                categoryOverrideKey = null,
                merchantRules = merchantRules,
                validCustomCategoryIds = setOf("pets"),
            ),
        )

        // 3. Deleted custom category falls back safely to OTHER
        assertEquals(
            PassbookCategoryKey.of(PassbookExpenseCategory.OTHER),
            PassbookExpenseCategorizer.categorizeKey(
                txn = swiggyTxn,
                categoryOverrideKey = null,
                merchantRules = merchantRules,
                validCustomCategoryIds = emptySet(),
            ),
        )

        // 4. Without override or merchant rule, built-in keyword applies
        assertEquals(
            PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
            PassbookExpenseCategorizer.categorizeKey(
                txn = swiggyTxn,
                categoryOverrideKey = null,
                merchantRules = emptyMap(),
                validCustomCategoryIds = setOf("pets"),
            ),
        )
    }

    @Test
    @Suppress("LongMethod")
    fun viewModel_customCategoryAndMerchantRule_flowsThroughAllSurfacesAndCleansUpOnDelete() {
        val nov12 = 1_794_480_000_000L
        val nov14 = 1_794_652_800_000L
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-pet-1",
                    senderAddress = "AD-HDFCBK",
                    body = "Spent Rs.600.00 on HDFC Bank A/c XX4821 at PetCare Clinic on 12-11-2026 via UPI Ref 111111.",
                    timestampEpochMillis = nov12,
                    category = "TRANSACTIONS",
                ),
                PassbookSmsRecord(
                    smsId = "sms-pet-2",
                    senderAddress = "AD-HDFCBK",
                    body = "Spent Rs.400.00 on HDFC Bank A/c XX4821 at PetCare Clinic on 14-11-2026 via UPI Ref 222222.",
                    timestampEpochMillis = nov14,
                    category = "TRANSACTIONS",
                ),
                PassbookSmsRecord(
                    smsId = "sms-swiggy-1",
                    senderAddress = "AD-HDFCBK",
                    body = "Spent Rs.350.00 on HDFC Bank A/c XX4821 at Swiggy on 14-11-2026 via UPI Ref 333333.",
                    timestampEpochMillis = nov14 + 3_600_000L,
                    category = "TRANSACTIONS",
                ),
            )
        val vm = createSeededViewModel(smsRecords, nov14 + 86_400_000L)

        // Add custom category "Pets"
        val created = vm.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created
        val petsKey = created.category.key

        val petTxns =
            vm.uiState.value.summary.settledActivity.filter {
                it.merchantNormalized.contains("petcare", ignoreCase = true)
            }
        assertEquals(2, petTxns.size)

        // Apply merchant rule for petcare -> Pets
        vm.setMerchantCategoryRule(petTxns.first().merchantNormalized, petsKey)

        // Filter by custom category "Pets" -> matches both petcare transactions
        vm.toggleCategoryKeyFilter(petsKey)
        assertEquals(petsKey, vm.uiState.value.effectiveSelectedCategoryKey)
        assertEquals(2, vm.uiState.value.filteredSettledActivity.size)

        // Save manual cash expense under custom category "Pets"
        vm.upsertManualCashExpenseWithCategoryKey(
            expense =
                ManualCashExpense(
                    id = "manual-pet-cash",
                    merchantName = "Vet Clinic",
                    amountPaise = 50_000L,
                    occurredAtEpochMillis = nov14,
                ),
            categoryKey = petsKey,
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, vm.uiState.value.filteredSettledActivity.size)

        // Monthly budget for custom category "Pets"
        vm.setBudgetForCategoryKey(
            categoryKey = petsKey,
            limitPaise = 200_000L,
            monthOnly = false,
        )
        val petsBudget =
            vm.uiState.value.budgetSummary.categoryProgresses
                .firstOrNull { it.categoryKey == petsKey }
        assertEquals("Pets", petsBudget?.categoryLabel)
        assertEquals(150_000L, petsBudget?.spentPaise)

        // Analytics category breakdown includes "Pets" with total 150_000L
        val petsSlice =
            vm.uiState.value.categorySpendBreakdown
                .firstOrNull { it.categoryKey == petsKey }
        assertEquals("Pets", petsSlice?.categoryLabel)
        assertEquals(150_000L, petsSlice?.amountPaise)

        // CSV export contains "Pets"
        val out = ByteArrayOutputStream()
        vm.exportCsvToStream(PassbookCsvExportScope.ACTIVE_FILTERED) { out }
        composeRule.waitUntil(3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !vm.uiState.value.isExportingCsv && vm.uiState.value.csvExportFeedbackMessage != null
        }
        val csv = out.toString(StandardCharsets.UTF_8.name())
        assertTrue("Expected CSV to contain Pets category:\n$csv", csv.contains(",Pets,"))

        // Delete "Pets" -> cleans up active filter, overrides, merchant rules, budgets; falls back safely to OTHER
        vm.deleteCustomCategory(created.category.id)
        val afterDelete = vm.uiState.value
        assertTrue(afterDelete.customCategories.isEmpty())
        assertTrue(afterDelete.merchantCategoryRules.isEmpty())
        assertNull(afterDelete.effectiveSelectedCategoryKey)
        assertFalse(afterDelete.categoryKeyOverrides.values.any { it == petsKey })
        assertNull(afterDelete.budgetSummary.categoryProgresses.firstOrNull { it.categoryKey == petsKey })
        assertEquals(4, afterDelete.filteredSettledActivity.size)
    }

    @Test
    @Suppress("LongMethod")
    fun composeUi_createSelectDeleteCustomCategory_andApplyClearMerchantRule() {
        val nov14 = 1_794_652_800_000L
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-ui-1",
                    senderAddress = "AD-HDFCBK",
                    body = "Spent Rs.600.00 on HDFC Bank A/c XX4821 at PetCare Clinic on 14-11-2026 via UPI Ref 111111.",
                    timestampEpochMillis = nov14,
                    category = "TRANSACTIONS",
                ),
            )
        val vm = createSeededViewModel(smsRecords, nov14 + 86_400_000L)
        val txn =
            vm.uiState.value.summary.settledActivity
                .first()

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onToggleCategoryFilter = vm::toggleCategoryFilter,
                    onToggleCategoryKeyFilter = vm::toggleCategoryKeyFilter,
                    onSetCategoryKeyOverride = vm::setCategoryKeyOverride,
                    onSetMerchantCategoryRule = vm::setMerchantCategoryRule,
                    onAddCustomCategory = vm::addCustomCategory,
                    onDeleteCustomCategory = vm::deleteCustomCategory,
                )
            }
        }

        composeRule.runOnIdle { vm.selectTransaction(txn.id) }
        composeRule.waitForIdle()

        // Open inline creator and test empty validation
        composeRule.onNodeWithTag("category_add_custom_chip").performScrollTo().performClick()
        composeRule.onNodeWithTag("custom_category_create_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("custom_category_name_error", useUnmergedTree = true).assertIsDisplayed()

        // Create "Pets"
        composeRule.onNodeWithTag("custom_category_name_input").performScrollTo().performTextInput("Pets")
        composeRule.onNodeWithTag("custom_category_create_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        val petsCategory =
            vm.uiState.value.customCategories
                .single()
        composeRule
            .onNodeWithTag("category_chip_${petsCategory.key.rawKey}")
            .performScrollTo()
            .assertIsSelected()

        // Check "Apply to all transactions from ..."
        composeRule
            .onNodeWithTag("merchant_rule_apply_all_checkbox")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        // Save -> persists both per-transaction override and merchant rule
        composeRule.onNodeWithTag("save_override_button").performClick()
        composeRule.waitForIdle()

        assertEquals(petsCategory.key, vm.uiState.value.effectiveCategoryKeyOverrides[txn.id])
        assertEquals(
            petsCategory.key,
            vm.uiState.value.merchantCategoryRules[normalizeMerchantRuleKey(txn.merchantNormalized)],
        )

        // Reopen -> active merchant rule badge & Clear merchant rule visible
        composeRule.runOnIdle { vm.selectTransaction(txn.id) }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("merchant_rule_active_badge")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Pets", substring = true)

        composeRule.onNodeWithTag("merchant_rule_clear_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.DIALOG).assertIsDisplayed()
        assertEquals(1, vm.uiState.value.merchantCategoryRules.size)

        // Canceling keeps the rule and sheet open
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag("transaction_detail_sheet").assertIsDisplayed()
        assertEquals(1, vm.uiState.value.merchantCategoryRules.size)

        // Confirming clears the merchant rule immediately
        composeRule.onNodeWithTag("merchant_rule_clear_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.DIALOG).assertDoesNotExist()
        assertTrue(
            vm.uiState.value.merchantCategoryRules
                .isEmpty(),
        )

        // Delete custom category inline -> requires confirmation dialog
        composeRule.onNodeWithTag("category_delete_${petsCategory.id}").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookCustomCategoryDeleteTestTags.DIALOG).assertIsDisplayed()
        assertEquals(1, vm.uiState.value.customCategories.size)
        composeRule.onNodeWithTag(PassbookCustomCategoryDeleteTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertTrue(
            vm.uiState.value.customCategories
                .isEmpty(),
        )
    }

    @Test
    @Suppress("LongMethod")
    fun composeUi_clearMerchantRuleConfirm_preservesUnsavedEditsOnCancelAndResetsApplyToMerchantOnConfirm() {
        val nov14 = 1_794_652_800_000L
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-ui-rule-confirm",
                    senderAddress = "AD-HDFCBK",
                    body = "Spent Rs.600.00 on HDFC Bank A/c XX4821 at PetCare Clinic on 14-11-2026 via UPI Ref 222222.",
                    timestampEpochMillis = nov14,
                    category = "TRANSACTIONS",
                ),
            )
        val vm = createSeededViewModel(smsRecords, nov14 + 86_400_000L)
        val txn =
            vm.uiState.value.summary.settledActivity
                .first()
        val merchantKey = normalizeMerchantRuleKey(txn.merchantNormalized)
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        vm.setCategoryKeyOverride(txn.id, foodKey)
        vm.setMerchantCategoryRule(merchantKey, foodKey)

        var savedNote: String? = null
        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onToggleCategoryFilter = vm::toggleCategoryFilter,
                    onToggleCategoryKeyFilter = vm::toggleCategoryKeyFilter,
                    onSetCategoryKeyOverride = vm::setCategoryKeyOverride,
                    onSetMerchantCategoryRule = vm::setMerchantCategoryRule,
                    onAddCustomCategory = vm::addCustomCategory,
                    onDeleteCustomCategory = vm::deleteCustomCategory,
                    onSaveTransactionAnnotation = { _, note, _ -> savedNote = note },
                )
            }
        }

        composeRule.runOnIdle { vm.selectTransaction(txn.id) }
        composeRule.waitForIdle()

        // Make an unsaved note edit and check "Apply to all transactions"
        composeRule.onNodeWithTag("detail_note_input").performScrollTo().performTextInput("Checkup receipt")
        composeRule
            .onNodeWithTag("merchant_rule_apply_all_checkbox")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("merchant_rule_apply_all_checkbox").assertIsOn()

        // Tap Clear merchant rule -> confirmation dialog mentions merchant and immediate impact
        composeRule.onNodeWithTag("merchant_rule_clear_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("automatic category rule for \"${txn.merchantDisplayName}\"", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("immediately", substring = true).assertIsDisplayed()
        assertEquals(foodKey, vm.uiState.value.merchantCategoryRules[merchantKey])

        // Cancel preserves bottom sheet, unsaved note, checked applyToMerchant, and rule
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag("transaction_detail_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_note_input").assertTextContains("Checkup receipt")
        composeRule.onNodeWithTag("merchant_rule_apply_all_checkbox").assertIsOn()
        assertEquals(foodKey, vm.uiState.value.merchantCategoryRules[merchantKey])

        // Confirm clears the rule immediately and resets applyToMerchant so Save won't recreate it
        composeRule.onNodeWithTag("merchant_rule_clear_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.DIALOG).assertDoesNotExist()
        assertTrue(
            vm.uiState.value.merchantCategoryRules
                .isEmpty(),
        )
        composeRule.onNodeWithTag("merchant_rule_apply_all_checkbox").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("detail_note_input").assertTextContains("Checkup receipt")

        // Saving buffered changes persists the note without recreating the cleared merchant rule
        composeRule.onNodeWithTag("save_override_button").performClick()
        composeRule.waitForIdle()
        assertEquals("Checkup receipt", savedNote)
        assertTrue(
            vm.uiState.value.merchantCategoryRules
                .isEmpty(),
        )
    }

    @Test
    fun resolvePassbookCategory_mapOverloadMatchesListOverloadAcrossBuiltInCustomAndDeletedKeys() {
        val customCategories =
            listOf(
                PassbookCustomCategory(id = "pets", label = "Pets"),
                PassbookCustomCategory(id = "fitness", label = "Fitness & Gym"),
            )
        val customCategoriesById = customCategories.associateBy { it.id }

        val keysToCheck =
            listOf(
                PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                PassbookCategoryKey.of(PassbookExpenseCategory.OTHER),
                PassbookCategoryKey.custom("pets"),
                PassbookCategoryKey.custom("fitness"),
                PassbookCategoryKey.custom("deleted-cat"),
                PassbookCategoryKey("custom:   "),
                PassbookCategoryKey("UNKNOWN_LEGACY"),
            )

        keysToCheck.forEach { key ->
            assertEquals(
                resolvePassbookCategory(key, customCategories),
                resolvePassbookCategory(key, customCategoriesById),
            )
        }

        // Verify whitespace normalization with hoisted regex
        assertEquals("Pet Care Supplies", normalizeCustomCategoryLabel("  Pet\t\n  Care   Supplies  "))
        assertEquals("sri lakshmi kirana", normalizeMerchantRuleKey("  SRI\t\n LAKSHMI   KIRANA "))
    }

    @Test
    fun viewModelCategorizeResolved_reusesPrecomputedMapAcrossOverridesRulesAndDeletedCustomCategory() {
        val pets = PassbookCustomCategory(id = "pets", label = "Pets")
        val fitness = PassbookCustomCategory(id = "fitness", label = "Fitness")
        val customCategories = listOf(pets, fitness)

        val overriddenTxn = sampleTxn(id = "txn-override", merchant = "Swiggy")
        val ruleTxn = sampleTxn(id = "txn-rule", merchant = "Cult   Fit")
        val deletedCustomTxn = sampleTxn(id = "txn-deleted", merchant = "Mystery Store")
        val builtInTxn = sampleTxn(id = "txn-builtin", merchant = "Swiggy")

        val vm = createSeededViewModel(smsRecords = emptyList(), referenceTimeMillis = 1_794_652_800_000L)
        val cache = PassbookDerivedCache()
        val summary = vm.uiState.value.summary
        val keyOverrides =
            mapOf(
                overriddenTxn.id to pets.key,
                deletedCustomTxn.id to PassbookCategoryKey.custom("removed-id"),
            )
        val merchantRules = mapOf(normalizeMerchantRuleKey(ruleTxn.merchantNormalized) to fitness.key)

        fun resolve(txn: FinancialTransaction): PassbookResolvedCategory =
            cache.categorizeResolved(
                summary = summary,
                categoryKeyOverrides = keyOverrides,
                manualCategories = emptyMap(),
                merchantCategoryRules = merchantRules,
                customCategories = customCategories,
                txn = txn,
            )

        assertEquals(PassbookResolvedCategory.ofCustom(pets), resolve(overriddenTxn))
        assertEquals(PassbookResolvedCategory.ofCustom(fitness), resolve(ruleTxn))
        assertEquals(PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.OTHER), resolve(deletedCustomTxn))
        assertEquals(PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.FOOD_AND_DINING), resolve(builtInTxn))
        assertEquals(1, cache.categoryCacheRebuildCount.get())
    }

    private fun createSeededViewModel(
        smsRecords: List<PassbookSmsRecord>,
        referenceTimeMillis: Long,
    ): PassbookViewModel {
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                defaultDispatcher = Dispatchers.Unconfined,
            ).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = smsRecords,
                referenceTimeMillis = referenceTimeMillis,
                monthLabelOverride = "Nov 2026",
            )
        }
        return vm
    }

    private fun sampleTxn(
        id: String,
        merchant: String,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc-4821",
            institution = "HDFC Bank",
            last4 = "4821",
            accountKind = AccountKind.BANK_ACCOUNT,
            direction = TransactionDirection.DEBIT,
            amountPaise = 50_000L,
            merchantDisplayName = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantRaw = merchant,
            paymentRail = PaymentRail.UPI,
            state = state,
            occurredAtEpochMillis = 1_794_652_800_000L,
        )
}
