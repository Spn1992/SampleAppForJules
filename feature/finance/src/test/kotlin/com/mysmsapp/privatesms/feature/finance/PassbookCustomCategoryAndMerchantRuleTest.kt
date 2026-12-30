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
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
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

@Suppress("LargeClass")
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

    @Test
    @Suppress("LongMethod")
    fun codec_v1BackwardCompatibilityAndV2MultiActionRoundTrip() {
        // Legacy v1 payload (plain category strings + category-only pattern rules)
        val v1Json =
            """
            {
              "version": 1,
              "rules": {
                "swiggy": "FOOD_AND_DINING"
              },
              "patternRules": [
                {
                  "pattern": "uber",
                  "categoryKey": "TRAVEL",
                  "label": "Uber"
                }
              ],
              "ruleLabels": {
                "swiggy": "Swiggy"
              }
            }
            """.trimIndent()
        val decodedV1 =
            PassbookCustomCategoryCodec.decodeFromValues(
                valuesByKey = mapOf(PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES to v1Json),
            )
        assertEquals(
            PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
            decodedV1.merchantRules["swiggy"],
        )
        assertTrue(decodedV1.exactMerchantRuleActions.isEmpty())
        assertEquals(1, decodedV1.merchantPatternRules.size)
        assertEquals(
            PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
            decodedV1.merchantPatternRules.single().categoryKey,
        )
        assertNull(decodedV1.merchantPatternRules.single().renameMerchantTo)
        assertTrue(
            decodedV1.merchantPatternRules
                .single()
                .tagsToAdd
                .isEmpty(),
        )
        assertFalse(decodedV1.merchantPatternRules.single().excludeFromSpend)

        // V2 multi-action payload with category-less exact rule + multi-action contains rule
        val exactActions =
            mapOf(
                "uber *trip" to
                    PassbookMerchantRuleActions(
                        categoryKey = null,
                        renameMerchantTo = "Uber",
                        tagsToAdd = listOf("Commute", "Work"),
                        excludeFromSpend = true,
                    ),
                "swiggy" to
                    PassbookMerchantRuleActions(
                        categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                        renameMerchantTo = "Swiggy",
                        tagsToAdd = listOf("Delivery"),
                        excludeFromSpend = false,
                    ),
            )
        val patternRules =
            listOf(
                PassbookMerchantPatternRule(
                    pattern = "amzn",
                    categoryKey = PassbookCategoryKey.KEEP_CURRENT,
                    renameMerchantTo = "Amazon",
                    tagsToAdd = listOf("Online"),
                    excludeFromSpend = true,
                ),
            )
        val encodedV2 =
            PassbookCustomCategoryCodec.encodeMerchantRules(
                rules = mapOf("swiggy" to PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)),
                patternRules = patternRules,
                ruleLabels = mapOf("uber *trip" to "UBER *TRIP", "swiggy" to "Swiggy"),
                exactRuleActions = exactActions,
            )
        val decodedV2 =
            PassbookCustomCategoryCodec.decodeFromValues(
                valuesByKey = mapOf(PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES to encodedV2),
            )
        // Legacy exact map only includes rules with an explicit category
        assertEquals(1, decodedV2.merchantRules.size)
        assertEquals(
            PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
            decodedV2.merchantRules["swiggy"],
        )
        // Multi-action map preserves both category-less and categorized exact rules
        val decodedUberExact = decodedV2.exactMerchantRuleActions[normalizeExactMerchantRuleKey("uber *trip")]
        assertNull(decodedUberExact?.categoryKey)
        assertEquals("Uber", decodedUberExact?.renameMerchantTo)
        assertEquals(listOf("Commute", "Work"), decodedUberExact?.tagsToAdd)
        assertEquals(true, decodedUberExact?.excludeFromSpend)

        val decodedAmznPattern = decodedV2.merchantPatternRules.single()
        assertEquals(PassbookCategoryKey.KEEP_CURRENT, decodedAmznPattern.categoryKey)
        assertEquals("Amazon", decodedAmznPattern.renameMerchantTo)
        assertEquals(listOf("Online"), decodedAmznPattern.tagsToAdd)
        assertTrue(decodedAmznPattern.excludeFromSpend)
    }

    @Test
    @Suppress("LongMethod")
    fun merchantRuleEngine_exactOverLongestContainsPrecedence_andReadTimeOverlay() {
        val exactActions =
            mapOf(
                "uber *eats" to
                    PassbookMerchantRuleActions(
                        categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                        renameMerchantTo = "Uber Eats",
                        tagsToAdd = listOf("Food"),
                        excludeFromSpend = false,
                    ),
            )
        val patternRules =
            listOf(
                PassbookMerchantPatternRule(
                    pattern = "uber",
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
                    renameMerchantTo = "Uber",
                    tagsToAdd = listOf("Commute", "work"),
                    excludeFromSpend = true,
                ),
                PassbookMerchantPatternRule(
                    pattern = "uber airport",
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
                    renameMerchantTo = "Uber Airport",
                    tagsToAdd = listOf("Airport"),
                    excludeFromSpend = false,
                ),
            )
        val index =
            CompiledMerchantRuleIndex.compile(
                exactRules = mapOf("uber *eats" to PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)),
                patternRules = patternRules,
                exactRuleActions = exactActions,
            )

        val eatsTxn = sampleTxn(id = "t-eats", merchant = "UBER *EATS")
        val airportTxn = sampleTxn(id = "t-airport", merchant = "UBER AIRPORT DROP")
        val tripTxn = sampleTxn(id = "t-trip", merchant = "UBER TRIP 9182")

        // Exact wins over contains
        assertEquals("Uber Eats", index.resolveActions(eatsTxn)?.renameMerchantTo)
        assertEquals(false, index.resolveActions(eatsTxn)?.excludeFromSpend)

        // Longer contains wins over shorter contains
        assertEquals("Uber Airport", index.resolveActions(airportTxn)?.renameMerchantTo)
        assertEquals(false, index.resolveActions(airportTxn)?.excludeFromSpend)

        // Shorter contains applies with additive deduplicated tags & exclusion, preserving Golden Message fields
        val manualAnnotation =
            TransactionAnnotation(
                transactionId = tripTxn.id,
                note = "Client visit",
                tags = listOf("Work", "Receipt"),
                updatedAtEpochMillis = 1_000L,
            )
        val overlay = resolveEffectiveTransactionOverlay(tripTxn, manualAnnotation, index)
        assertEquals("Uber", overlay.displayMerchantName)
        assertEquals("UBER TRIP 9182", tripTxn.merchantRaw)
        assertEquals("uber trip 9182", tripTxn.merchantNormalized)
        assertEquals(listOf("Work", "Receipt", "Commute"), overlay.effectiveTags)
        assertEquals(listOf("Commute"), overlay.ruleTagsAdded)
        assertTrue(overlay.effectiveExcludedFromSpend)
        assertTrue(overlay.isExcludedByRule)

        // Per-transaction excludeFromSpendOverride == false opts out of rule exclusion
        val optOutOverlay =
            resolveEffectiveTransactionOverlay(
                tripTxn,
                manualAnnotation.copy(excludeFromSpendOverride = false),
                index,
            )
        assertFalse(optOutOverlay.effectiveExcludedFromSpend)
        assertFalse(optOutOverlay.isExcludedByRule)
    }

    @Test
    @Suppress("LongMethod")
    fun viewModel_multiActionRule_categoryLessRenameTagsExclude_andLiveUpdateAndDelete() {
        val nov14 = 1_794_652_800_000L
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-uber-1",
                    senderAddress = "AD-HDFCBK",
                    body = "Spent Rs.500.00 on HDFC Bank A/c XX4821 at UBER TRIP 9812 on 14-11-2026 via UPI Ref 444444.",
                    timestampEpochMillis = nov14,
                    category = "TRANSACTIONS",
                ),
                PassbookSmsRecord(
                    smsId = "sms-swiggy-1",
                    senderAddress = "AD-HDFCBK",
                    body = "Spent Rs.350.00 on HDFC Bank A/c XX4821 at Swiggy on 14-11-2026 via UPI Ref 555555.",
                    timestampEpochMillis = nov14 + 3_600_000L,
                    category = "TRANSACTIONS",
                ),
            )
        val vm = createSeededViewModel(smsRecords, nov14 + 86_400_000L)
        val uberTxn =
            vm.uiState.value.summary.settledActivity.first {
                it.merchantNormalized.contains("uber")
            }

        // Validation rejects empty actions bundle
        assertEquals(
            PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.NO_ACTIONS_CONFIGURED),
            vm.saveMerchantRule(
                pattern = "uber",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                actions = PassbookMerchantRuleActions(),
            ),
        )

        // Save manual note + tag before adding rule to verify they are preserved across rule edits/deletes
        vm.setTransactionAnnotation(uberTxn.id, note = "Airport ride", tags = listOf("Receipt"))

        // Save category-less multi-action contains rule (rename + tags + exclude from spend)
        val saved =
            vm.saveMerchantRule(
                pattern = "uber",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                actions =
                    PassbookMerchantRuleActions(
                        categoryKey = null,
                        renameMerchantTo = "Uber",
                        tagsToAdd = listOf("Commute", "Work"),
                        excludeFromSpend = true,
                    ),
            )
        assertTrue(saved is PassbookMerchantRuleSaveResult.Saved)

        val afterRule = vm.uiState.value
        val ruleIndex =
            CompiledMerchantRuleIndex.compile(
                exactRules = afterRule.merchantCategoryRules,
                patternRules = afterRule.merchantPatternRules,
                exactRuleActions = afterRule.exactMerchantRuleActions,
            )
        val overlay = resolveEffectiveTransactionOverlay(uberTxn, afterRule.transactionAnnotations[uberTxn.id], ruleIndex)
        assertEquals("Uber", overlay.displayMerchantName)
        assertEquals(listOf("Receipt", "Commute", "Work"), overlay.effectiveTags)
        assertTrue(overlay.effectiveExcludedFromSpend)
        // Golden Message Safety: raw & normalized merchant untouched
        val rawUber = afterRule.summary.settledActivity.first { it.id == uberTxn.id }
        assertTrue(rawUber.merchantRaw.contains("UBER", ignoreCase = true))

        // Spend totals exclude Rs.500 Uber debit, counting only Rs.350 Swiggy
        assertEquals(35_000L, afterRule.activePeriodNetSpendPaise)

        // availableTags and tag filtering include rule-added tags
        assertTrue(afterRule.availableTags.containsAll(listOf("Receipt", "Commute", "Work")))
        vm.toggleTagFilter("Commute")
        assertEquals(
            listOf(uberTxn.id),
            vm.uiState.value.filteredSettledActivity
                .map { it.id },
        )
        vm.toggleTagFilter("Commute")

        // Search matches renamed merchant and rule-added tags
        vm.setSearchQuery("Commute")
        assertEquals(
            listOf(uberTxn.id),
            vm.uiState.value.filteredSettledActivity
                .map { it.id },
        )
        vm.setSearchQuery("")

        // Per-transaction opt-out restores Uber into spend totals while preserving manual note & tag
        vm.setTransactionAnnotation(
            transactionId = uberTxn.id,
            note = "Airport ride",
            tags = listOf("Receipt"),
            excludedFromSpend = false,
        )
        assertEquals(
            false,
            vm.uiState.value.transactionAnnotations[uberTxn.id]
                ?.excludeFromSpendOverride,
        )
        assertEquals(85_000L, vm.uiState.value.activePeriodNetSpendPaise)

        // Retroactive apply clears conflicting exclusion opt-out and re-excludes Uber
        val cleared =
            vm.applyMerchantRuleRetroactively(
                pattern = "uber",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                actions =
                    PassbookMerchantRuleActions(
                        categoryKey = null,
                        renameMerchantTo = "Uber",
                        tagsToAdd = listOf("Commute", "Work"),
                        excludeFromSpend = true,
                    ),
            )
        assertEquals(1, cleared)
        assertNull(
            vm.uiState.value.transactionAnnotations[uberTxn.id]
                ?.excludeFromSpendOverride,
        )
        assertEquals(35_000L, vm.uiState.value.activePeriodNetSpendPaise)

        // Deleting the rule immediately reverts rename/tags/exclusion while preserving manual note & tag
        assertTrue(vm.deleteMerchantRule("uber", PassbookMerchantRuleMatchMode.CONTAINS))
        val afterDelete = vm.uiState.value
        assertEquals(85_000L, afterDelete.activePeriodNetSpendPaise)
        assertEquals("Airport ride", afterDelete.transactionAnnotations[uberTxn.id]?.note)
        assertEquals(listOf("Receipt"), afterDelete.transactionAnnotations[uberTxn.id]?.tags)
        val afterDeleteIndex =
            CompiledMerchantRuleIndex.compile(
                exactRules = afterDelete.merchantCategoryRules,
                patternRules = afterDelete.merchantPatternRules,
                exactRuleActions = afterDelete.exactMerchantRuleActions,
            )
        assertFalse(
            resolveEffectiveTransactionOverlay(
                uberTxn,
                afterDelete.transactionAnnotations[uberTxn.id],
                afterDeleteIndex,
            ).effectiveExcludedFromSpend,
        )
    }

    @Test
    fun exporters_multiActionRule_redactsRenamedMerchantMergesTagsAndRespectsExclusion() {
        val txn = sampleTxn(id = "t-export-1", merchant = "UBER TRIP 99")
        val patternRules =
            listOf(
                PassbookMerchantPatternRule(
                    pattern = "uber",
                    categoryKey = PassbookCategoryKey.KEEP_CURRENT,
                    renameMerchantTo = "Uber 123456789012",
                    tagsToAdd = listOf("Commute"),
                    excludeFromSpend = true,
                ),
            )
        val annotations =
            mapOf(
                txn.id to
                    TransactionAnnotation(
                        transactionId = txn.id,
                        note = "Receipt kept",
                        tags = listOf("Work"),
                        updatedAtEpochMillis = 1_000L,
                    ),
            )
        val csvOut = ByteArrayOutputStream()
        PassbookCsvExporter.writeTransactionsToStream(
            transactions = listOf(txn),
            outputStream = csvOut,
            annotations = annotations,
            merchantPatternRules = patternRules,
        )
        val csv = csvOut.toString(StandardCharsets.UTF_8.name())
        assertFalse("Account-like run in renamed merchant must be redacted:\n$csv", csv.contains("123456789012"))
        assertTrue("Expected merged manual + rule tags in CSV:\n$csv", csv.contains("Work|Commute"))
        assertTrue("Expected zero net spend when excluded by rule:\n$csv", csv.contains(",500.00,0.00,0.00,"))
        assertTrue("Expected Uber prefix in CSV:\n$csv", csv.contains("Uber"))

        val pdfOut = ByteArrayOutputStream()
        val pdfCount =
            PassbookPdfStatementExporter.writeStatementToStream(
                transactions = listOf(txn),
                outputStream = pdfOut,
                options =
                    PassbookPdfStatementOptions(
                        periodLabel = "Nov 2026",
                        scope = PassbookCsvExportScope.ACTIVE_FILTERED,
                        annotations = annotations,
                        merchantPatternRules = patternRules,
                    ),
            )
        assertEquals(1, pdfCount)
        assertTrue("Expected non-empty PDF bytes", pdfOut.size() > 0)
    }

    @Test
    fun composeUi_merchantRulesSheet_createMultiActionRuleAndVerifyActionBadges() {
        val nov14 = 1_794_652_800_000L
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-sheet-uber",
                    senderAddress = "AD-HDFCBK",
                    body = "Spent Rs.450.00 on HDFC Bank A/c XX4821 at UBER TRIP 77 on 14-11-2026 via UPI Ref 666666.",
                    timestampEpochMillis = nov14,
                    category = "TRANSACTIONS",
                ),
            )
        val vm = createSeededViewModel(smsRecords, nov14 + 86_400_000L)

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookMerchantRulesSheet(
                    exactRules = state.merchantCategoryRules,
                    patternRules = state.merchantPatternRules,
                    customCategories = state.customCategories,
                    allTransactions = state.summary.allTransactions,
                    categoryKeyOverrides = state.effectiveCategoryKeyOverrides,
                    exactRuleLabels = state.merchantRuleLabels,
                    exactRuleActions = state.exactMerchantRuleActions,
                    transactionAnnotations = state.transactionAnnotations,
                    onSaveRule = vm::saveMerchantRule,
                    onSaveMultiActionRule = vm::saveMerchantRule,
                    onDeleteRule = vm::deleteMerchantRule,
                    onApplyRuleRetroactively = vm::applyMerchantRuleRetroactively,
                    onApplyMultiActionRuleRetroactively = vm::applyMerchantRuleRetroactively,
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performScrollTo().performTextInput("uber")
        // Selecting "Keep current" auto-expands the rename/tags/exclude controls
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.KEEP_CURRENT_CATEGORY_CHIP).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.RENAME_INPUT).performScrollTo().performTextInput("Uber")
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.TAGS_INPUT).performScrollTo().performTextInput("Commute, Work")
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.EXCLUDE_FROM_SPEND_SWITCH).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        val savedRule =
            vm.uiState.value.merchantPatternRules
                .single()
        assertEquals("uber", savedRule.pattern)
        assertEquals(PassbookCategoryKey.KEEP_CURRENT, savedRule.categoryKey)
        assertEquals("Uber", savedRule.renameMerchantTo)
        assertEquals(listOf("Commute", "Work"), savedRule.tagsToAdd)
        assertTrue(savedRule.excludeFromSpend)

        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.ACTION_SUMMARY)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Uber", substring = true)
            .assertTextContains("Commute", substring = true)
            .assertTextContains("Exclude", substring = true)
    }

    @Test
    fun applyMerchantRuleRetroactively_clearsExclusionOverridesInSingleEmissionAndPreservesFields() =
        runBlocking {
            val nov14 = 1_794_652_800_000L
            val smsRecords =
                (1..3).map { index ->
                    PassbookSmsRecord(
                        smsId = "sms-batch-uber-$index",
                        senderAddress = "AD-HDFCBK",
                        body =
                            "Spent Rs.${200 + index * 50}.00 on HDFC Bank A/c XX4821 " +
                                "at UBER TRIP $index on 14-11-2026 via UPI Ref 77770$index.",
                        timestampEpochMillis = nov14 + index * 60_000L,
                        category = "TRANSACTIONS",
                    )
                }
            val localMetadataStore = InMemoryPassbookLocalMetadataStore()
            val vm = createSeededViewModel(smsRecords, nov14 + 86_400_000L, localMetadataStore)
            val txns =
                vm.uiState.value.summary.allTransactions
                    .sortedBy { it.sourceSmsId }
            val splits =
                listOf(TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL), 10_000L, "Cab"))
            localMetadataStore.setAnnotation(txns[0].id, "Client ride", listOf("work"), false, 12_000L, splits)
            localMetadataStore.setBilledInrOverride(txns[0].id, 26_000L)
            localMetadataStore.setExcludeFromSpendOverride(txns[0].id, false)
            localMetadataStore.setExcludeFromSpendOverride(txns[1].id, false)
            localMetadataStore.setAnnotation(txns[2].id, "Airport", emptyList())
            localMetadataStore.setExcludeFromSpendOverride(txns[2].id, false)

            val ruleActions = PassbookMerchantRuleActions(excludeFromSpend = true)
            val saveResult = vm.saveMerchantRule("uber", PassbookMerchantRuleMatchMode.CONTAINS, ruleActions)
            assertTrue(saveResult is PassbookMerchantRuleSaveResult.Saved)

            val emissions = mutableListOf<Map<String, TransactionAnnotation>>()
            val collectJob =
                launch(Dispatchers.Unconfined) {
                    localMetadataStore.annotations.drop(1).collect { emissions.add(it) }
                }
            val cleared = vm.applyMerchantRuleRetroactively("uber", PassbookMerchantRuleMatchMode.CONTAINS, ruleActions)
            val repeatCleared = vm.applyMerchantRuleRetroactively("uber", PassbookMerchantRuleMatchMode.CONTAINS, ruleActions)
            collectJob.cancel()

            assertEquals(3, cleared)
            assertEquals(0, repeatCleared)
            assertEquals(1, emissions.size)
            assertEquals(
                1,
                vm.uiState.value.derivedCache.preparedMerchantRuleTransactionsComputeCount
                    .get(),
            )

            val firstAnnotation = localMetadataStore.annotations.value[txns[0].id]
            assertEquals("Client ride", firstAnnotation?.note)
            assertEquals(listOf("work"), firstAnnotation?.tags)
            assertEquals(12_000L, firstAnnotation?.personalSharePaise)
            assertEquals(splits, firstAnnotation?.categorySplits)
            assertEquals(26_000L, firstAnnotation?.billedInrOverridePaise)
            assertNull(firstAnnotation?.excludeFromSpendOverride)
            assertNull(localMetadataStore.annotations.value[txns[1].id])
            assertEquals("Airport", localMetadataStore.annotations.value[txns[2].id]?.note)
            assertNull(localMetadataStore.annotations.value[txns[2].id]?.excludeFromSpendOverride)
        }

    @Test
    fun stores_categoryAndGroupCreationParity_andSkipsClockAndIdOnValidationFailure() =
        runBlocking {
            val inMemoryResult =
                exerciseCategoryAndGroupCreation(expectedClockCalls = 4) { clock, idGen ->
                    InMemoryPassbookCustomCategoryStore(clockMillis = clock, idGenerator = idGen)
                }
            val roomResult =
                exerciseCategoryAndGroupCreation(expectedClockCalls = 8) { clock, idGen ->
                    RoomPassbookCustomCategoryStore(
                        appMetadataDao = database.appMetadataDao(),
                        ioDispatcher = Dispatchers.Unconfined,
                        clockMillis = clock,
                        idGenerator = idGen,
                    )
                }
            assertEquals(inMemoryResult, roomResult)
        }

    private fun assertCreationValidationRejectsInvalidInputs(store: PassbookCustomCategoryStore) {
        assertEquals(
            PassbookCustomCategoryCreateResult.Invalid(PassbookCustomCategoryValidationError.EMPTY),
            store.addCustomCategory("   "),
        )
        assertEquals(
            PassbookCustomCategoryCreateResult.Invalid(PassbookCustomCategoryValidationError.DUPLICATE),
            store.addCustomCategory("Food & Dining"),
        )
        assertEquals(
            PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.EMPTY),
            store.addCategoryGroup("   "),
        )
        assertEquals(
            PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.DUPLICATE),
            store.addCategoryGroup("Essentials"),
        )
    }

    private fun exerciseCategoryAndGroupCreation(
        expectedClockCalls: Int,
        createStore: (clock: () -> Long, idGen: () -> String) -> PassbookCustomCategoryStore,
    ): Pair<List<PassbookCategoryGroup>, List<PassbookCustomCategory>> {
        var nowMillis = 10_000L
        var clockCalls = 0
        var idCalls = 0
        val store = createStore({ nowMillis.also { clockCalls += 1 } }, { "id${++idCalls}" })
        assertCreationValidationRejectsInvalidInputs(store)
        assertEquals(0, clockCalls)
        assertEquals(0, idCalls)

        nowMillis = 10_100L
        val group =
            (store.addCategoryGroup("  Family  ", "  ", "  TEAL ") as PassbookCategoryGroupSaveResult.Saved).group
        assertEquals(DEFAULT_CUSTOM_CATEGORY_ICON_KEY, group.iconKey)
        assertEquals("teal", group.colorToken)
        assertEquals(PassbookDefaultCategoryGroups.ALL.size, group.sortOrder)
        assertFalse(group.isBuiltIn)

        nowMillis = 10_200L
        val defaultCat = (store.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created).category
        assertEquals(PassbookDefaultCategoryGroups.OTHER_ID, defaultCat.groupId)
        assertEquals(DEFAULT_CUSTOM_CATEGORY_ICON_KEY, defaultCat.iconKey)
        assertEquals(DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN, defaultCat.colorToken)
        assertEquals(0, defaultCat.sortOrder)

        nowMillis = 10_300L
        val groupedCat =
            (store.addCustomCategory("  Vet Care ", group.id, "pets", "   ") as PassbookCustomCategoryCreateResult.Created)
                .category
        assertEquals(group.id, groupedCat.groupId)
        assertEquals("pets", groupedCat.iconKey)
        assertEquals(DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN, groupedCat.colorToken)
        assertEquals(1, groupedCat.sortOrder)

        nowMillis = 10_400L
        val fallbackCat =
            (store.addCustomCategory("Unknown Group", "grp_missing") as PassbookCustomCategoryCreateResult.Created)
                .category
        assertEquals(PassbookDefaultCategoryGroups.OTHER_ID, fallbackCat.groupId)
        assertEquals(2, fallbackCat.sortOrder)
        assertEquals(expectedClockCalls, clockCalls)
        assertEquals(4, idCalls)
        return store.customCategoryGroups.value to store.customCategories.value
    }

    @Test
    fun roomStore_preHydrationCreation_normalizesGroupIdQueuesMutationsAndReplaysOnHydration() =
        runBlocking {
            val persistedGroup =
                PassbookCategoryGroup(
                    id = "grp_family",
                    label = "Family",
                    iconKey = "home",
                    colorToken = "emerald",
                    sortOrder = PassbookDefaultCategoryGroups.ALL.size,
                )
            PassbookCustomCategoryCodec.writeCustomCategories(
                appMetadataDao = database.appMetadataDao(),
                customCategories = emptyList(),
                customGroups = listOf(persistedGroup),
                nowMillis = 1_000L,
            )

            val testDispatcher = StandardTestDispatcher()
            val store =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = testDispatcher,
                    clockMillis = { 5_000L },
                    idGenerator = { "pre" },
                )

            val familyCat =
                (store.addCustomCategory("Vet", "  GRP_FAMILY  ", "pets", "amber") as PassbookCustomCategoryCreateResult.Created)
                    .category
            val orphanCat =
                (store.addCustomCategory("Orphan", "grp_missing") as PassbookCustomCategoryCreateResult.Created).category
            val blankGroupCat =
                (store.addCustomCategory("Blank Group", "   ") as PassbookCustomCategoryCreateResult.Created).category
            val queuedGroup =
                (store.addCategoryGroup("Travel Plans", "flight", "indigo") as PassbookCategoryGroupSaveResult.Saved).group

            assertEquals("grp_family", familyCat.groupId)
            assertEquals("grp_missing", orphanCat.groupId)
            assertEquals(PassbookDefaultCategoryGroups.OTHER_ID, blankGroupCat.groupId)
            assertEquals("Travel Plans", queuedGroup.label)

            testDispatcher.scheduler.advanceUntilIdle()
            store.awaitPendingWrites()

            val reloaded = RoomPassbookCustomCategoryStore(database.appMetadataDao(), Dispatchers.Unconfined)
            val categoriesByLabel = reloaded.customCategories.value.associateBy { it.label }
            assertEquals("grp_family", categoriesByLabel.getValue("Vet").groupId)
            assertEquals(PassbookDefaultCategoryGroups.OTHER_ID, categoriesByLabel.getValue("Orphan").groupId)
            assertEquals(PassbookDefaultCategoryGroups.OTHER_ID, categoriesByLabel.getValue("Blank Group").groupId)
            assertEquals(setOf("Family", "Travel Plans"), reloaded.customCategoryGroups.value.mapTo(HashSet()) { it.label })
        }

    @Test
    fun stores_saveMerchantRuleCategoryKeyOverloadParity_validatesAndForwards() =
        runBlocking {
            val inMemory = InMemoryPassbookCustomCategoryStore(clockMillis = { 1_000L }, idGenerator = { "id1" })
            val room =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMillis = { 1_000L },
                    idGenerator = { "id1" },
                )
            val inMemoryState = exerciseSaveMerchantRuleCategoryKey(inMemory)
            val roomState = exerciseSaveMerchantRuleCategoryKey(room)
            room.awaitPendingWrites()
            assertEquals(inMemoryState, roomState)
            assertEquals(1, roomState.second.size)
            assertEquals("uber rides", roomState.second.single().pattern)
            assertEquals(
                PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                roomState.second.single().categoryKey,
            )
        }

    private fun exerciseSaveMerchantRuleCategoryKey(
        store: PassbookCustomCategoryStore,
    ): Triple<Map<String, PassbookCategoryKey>, List<PassbookMerchantPatternRule>, Map<String, String>> {
        assertEquals(
            PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.INVALID_CATEGORY),
            store.saveMerchantRule(
                pattern = "Swiggy",
                matchMode = PassbookMerchantRuleMatchMode.EXACT,
                categoryKey = PassbookCategoryKey.KEEP_CURRENT,
            ),
        )
        assertEquals(
            PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.INVALID_CATEGORY),
            store.saveMerchantRule(
                pattern = "Swiggy",
                matchMode = PassbookMerchantRuleMatchMode.EXACT,
                categoryKey = PassbookCategoryKey("custom:   "),
            ),
        )
        val custom = (store.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created).category
        assertTrue(
            store.saveMerchantRule(
                pattern = "PetCo",
                matchMode = PassbookMerchantRuleMatchMode.EXACT,
                categoryKey = custom.key,
            ) is PassbookMerchantRuleSaveResult.Saved,
        )
        assertTrue(
            store.saveMerchantRule(
                pattern = "uber",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
            ) is PassbookMerchantRuleSaveResult.Saved,
        )
        assertTrue(
            store.saveMerchantRule(
                pattern = "uber rides",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                replacingPattern = "uber",
                replacingMatchMode = PassbookMerchantRuleMatchMode.CONTAINS,
            ) is PassbookMerchantRuleSaveResult.Saved,
        )
        return Triple(
            store.merchantRules.value,
            store.merchantPatternRules.value,
            store.merchantRuleLabels.value,
        )
    }

    private fun createSeededViewModel(
        smsRecords: List<PassbookSmsRecord>,
        referenceTimeMillis: Long,
        localMetadataStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
    ): PassbookViewModel {
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                localMetadataStore = localMetadataStore,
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
