package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveN1017MultiActionRulePersistenceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var prefsName: String
    private val clock = AtomicLong(1_760_000_000_000L)
    private val idCounter = AtomicInteger(0)
    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun istEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Long =
        LocalDateTime
            .of(year, month, day, hour, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private fun debitSms(
        id: String,
        merchant: String,
        rupees: Int,
        epochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = id,
            senderAddress = "AX-HDFCBK",
            body = "Rs.$rupees.00 spent on HDFC Bank A/c XX4321 at $merchant via UPI. Avl Bal Rs.50000.00",
            timestampEpochMillis = epochMillis,
        )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        prefsName = "wave_n1017_prefs_${System.nanoTime()}"
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun localMetadataCodec_roundTripsExcludeFromSpendOverrideIncludingSoloField() {
        val soloFalse =
            TransactionAnnotation(
                transactionId = "txn_solo_false",
                note = "",
                tags = emptyList(),
                updatedAtEpochMillis = 100L,
                excludeFromSpendOverride = false,
            )
        val soloTrue =
            TransactionAnnotation(
                transactionId = "txn_solo_true",
                note = "",
                tags = emptyList(),
                updatedAtEpochMillis = 200L,
                excludeFromSpendOverride = true,
            )

        val encoded =
            PassbookLocalMetadataCodec.encodeAnnotations(
                mapOf(
                    soloFalse.transactionId to soloFalse,
                    soloTrue.transactionId to soloTrue,
                ),
            )
        val decoded = PassbookLocalMetadataCodec.decodeAnnotations(encoded)

        assertEquals(2, decoded.size)
        assertEquals(false, decoded["txn_solo_false"]?.excludeFromSpendOverride)
        assertEquals(true, decoded["txn_solo_true"]?.excludeFromSpendOverride)
    }

    @Test
    fun roomLocalMetadataStore_persistsSoloExcludeFromSpendOverrideAcrossRestartAndCashExpenseEdit() =
        runBlocking {
            val dao = database.appMetadataDao()
            val store1 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { clock.addAndGet(1_000L) },
                    legacyPrefsName = prefsName,
                )
            store1.awaitPendingWrites()

            // Save a solo excludeFromSpendOverride = false (no note/tags/splits)
            store1.setExcludeFromSpendOverride("txn_sms_1", false)
            // Also save a manual cash expense with excludeFromSpendOverride = false, then edit the expense
            val cashExpense =
                ManualCashExpense(
                    id = "cash_1",
                    merchantName = "Office Canteen",
                    amountPaise = 15_000L,
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                    occurredAtEpochMillis = istEpoch(2026, 12, 10),
                    note = "Lunch",
                    tags = listOf("work"),
                )
            store1.upsertManualCashExpense(cashExpense)
            store1.setExcludeFromSpendOverride("cash_1", false)
            store1.upsertManualCashExpense(cashExpense.copy(note = "Updated lunch"))
            store1.awaitPendingWrites()

            assertEquals(false, store1.annotations.value["txn_sms_1"]?.excludeFromSpendOverride)
            assertEquals(false, store1.annotations.value["cash_1"]?.excludeFromSpendOverride)

            // Simulate process restart with a fresh RoomPassbookLocalMetadataStore on the same database
            val store2 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { clock.addAndGet(1_000L) },
                    legacyPrefsName = prefsName,
                )
            store2.awaitPendingWrites()

            assertEquals(false, store2.annotations.value["txn_sms_1"]?.excludeFromSpendOverride)
            assertEquals(false, store2.annotations.value["cash_1"]?.excludeFromSpendOverride)
            assertEquals("Updated lunch", store2.annotations.value["cash_1"]?.note)
        }

    @Test
    @Suppress("LongMethod")
    fun multiActionRules_persistAcrossRestartAndSurviveCustomCategoryAddAndDelete() =
        runBlocking {
            val dao = database.appMetadataDao()
            val now = istEpoch(2026, 12, 20)
            val customStore1 =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { clock.addAndGet(1_000L) },
                    idGenerator = { "cat_${idCounter.incrementAndGet()}" },
                )
            val localStore1 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { clock.addAndGet(1_000L) },
                    legacyPrefsName = prefsName,
                )
            customStore1.awaitPendingWrites()
            localStore1.awaitPendingWrites()

            val viewModel1 =
                PassbookViewModel(
                    initialReferenceTimeMillis = now,
                    engine = PassbookLedgerEngine(),
                    repository = null,
                    financeAuthSessionManager = FinanceAuthSessionManager(),
                    localMetadataStore = localStore1,
                    categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                    customCategoryStore = customStore1,
                    budgetStore = InMemoryPassbookBudgetStore(),
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            // 1. Create two custom categories: Pets (to be deleted) and Fitness (to stay)
            val pets = (viewModel1.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created).category
            val fitness = (viewModel1.addCustomCategory("Fitness") as PassbookCustomCategoryCreateResult.Created).category

            // 2. Save Keep-current exact multi-action rule (no category)
            val keepCurrentResult =
                viewModel1.saveMerchantRule(
                    pattern = "AMZN PAY",
                    matchMode = PassbookMerchantRuleMatchMode.EXACT,
                    actions =
                        PassbookMerchantRuleActions(
                            categoryKey = null,
                            renameMerchantTo = "Amazon Pay",
                            tagsToAdd = listOf("shopping"),
                            excludeFromSpend = true,
                        ),
                )
            assertTrue(keepCurrentResult is PassbookMerchantRuleSaveResult.Saved)

            // 3. Save categorized exact multi-action rule targeting Pets
            val petsExactResult =
                viewModel1.saveMerchantRule(
                    pattern = "PETCO CLINIC",
                    matchMode = PassbookMerchantRuleMatchMode.EXACT,
                    actions =
                        PassbookMerchantRuleActions(
                            categoryKey = pets.key,
                            renameMerchantTo = "PetCo",
                            tagsToAdd = listOf("vet"),
                            excludeFromSpend = false,
                        ),
                )
            assertTrue(petsExactResult is PassbookMerchantRuleSaveResult.Saved)

            // 4. Save category-only exact rule targeting Pets (should be fully removed on Pets deletion)
            val petsOnlyResult =
                viewModel1.saveMerchantRule(
                    pattern = "HAPPY PAWS",
                    matchMode = PassbookMerchantRuleMatchMode.EXACT,
                    categoryKey = pets.key,
                )
            assertTrue(petsOnlyResult is PassbookMerchantRuleSaveResult.Saved)

            // 5. Save CONTAINS multi-action pattern rule targeting Pets
            val petsPatternResult =
                viewModel1.saveMerchantRule(
                    pattern = "VETCARE",
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                    actions =
                        PassbookMerchantRuleActions(
                            categoryKey = pets.key,
                            renameMerchantTo = "Vet Care",
                            tagsToAdd = listOf("pet-health"),
                            excludeFromSpend = true,
                        ),
                )
            assertTrue(petsPatternResult is PassbookMerchantRuleSaveResult.Saved)

            // 6. Add another custom category AFTER saving rules — must NOT overwrite or downgrade exactRuleActions!
            val hobbies = (viewModel1.addCustomCategory("Hobbies") as PassbookCustomCategoryCreateResult.Created).category
            assertNotNull(hobbies)
            customStore1.awaitPendingWrites()

            // Verify Room still holds all exactRuleActions intact after adding Hobbies
            val amznKey = normalizeExactMerchantRuleKey("AMZN PAY")
            val petcoKey = normalizeExactMerchantRuleKey("PETCO CLINIC")
            val happyPawsKey = normalizeExactMerchantRuleKey("HAPPY PAWS")
            val afterAddSnapshot = PassbookCustomCategoryCodec.readSnapshot(dao)
            assertEquals("Amazon Pay", afterAddSnapshot.exactMerchantRuleActions[amznKey]?.renameMerchantTo)
            assertEquals(true, afterAddSnapshot.exactMerchantRuleActions[amznKey]?.excludeFromSpend)
            assertEquals("PetCo", afterAddSnapshot.exactMerchantRuleActions[petcoKey]?.renameMerchantTo)
            assertEquals(pets.key, afterAddSnapshot.merchantRules[petcoKey])

            // 7. Delete Pets custom category:
            //    - PETCO CLINIC exact rule loses categoryKey but keeps rename + tags
            //    - VETCARE pattern rule loses categoryKey (becomes KEEP_CURRENT) but keeps rename + tags + exclude
            //    - HAPPY PAWS category-only rule is removed completely
            //    - AMZN PAY Keep-current rule is completely untouched
            viewModel1.deleteCustomCategory(pets.id)
            customStore1.awaitPendingWrites()

            assertNull(viewModel1.uiState.value.merchantCategoryRules[petcoKey])
            assertNull(viewModel1.uiState.value.merchantCategoryRules[happyPawsKey])
            assertEquals(
                "PetCo",
                viewModel1.uiState.value.exactMerchantRuleActions[petcoKey]
                    ?.renameMerchantTo,
            )
            assertEquals(
                listOf("vet"),
                viewModel1.uiState.value.exactMerchantRuleActions[petcoKey]
                    ?.tagsToAdd,
            )
            assertNull(
                viewModel1.uiState.value.exactMerchantRuleActions[petcoKey]
                    ?.categoryKey,
            )
            assertEquals(
                "Amazon Pay",
                viewModel1.uiState.value.exactMerchantRuleActions[amznKey]
                    ?.renameMerchantTo,
            )
            val updatedVetcare =
                viewModel1.uiState.value.merchantPatternRules
                    .firstOrNull { it.pattern == "vetcare" }
            assertNotNull(updatedVetcare)
            assertEquals(PassbookCategoryKey.KEEP_CURRENT, updatedVetcare?.categoryKey)
            assertEquals("Vet Care", updatedVetcare?.renameMerchantTo)
            assertEquals(listOf("pet-health"), updatedVetcare?.tagsToAdd)
            assertEquals(true, updatedVetcare?.excludeFromSpend)

            // 8. Simulate process restart with fresh Room stores and a fresh PassbookViewModel
            val customStore2 =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { clock.addAndGet(1_000L) },
                    idGenerator = { "cat_${idCounter.incrementAndGet()}" },
                )
            val localStore2 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { clock.addAndGet(1_000L) },
                    legacyPrefsName = prefsName,
                )
            customStore2.awaitPendingWrites()
            localStore2.awaitPendingWrites()

            val viewModel2 =
                PassbookViewModel(
                    initialReferenceTimeMillis = now,
                    engine = PassbookLedgerEngine(),
                    repository = null,
                    financeAuthSessionManager = FinanceAuthSessionManager(),
                    localMetadataStore = localStore2,
                    categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                    customCategoryStore = customStore2,
                    budgetStore = InMemoryPassbookBudgetStore(),
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertEquals(
                setOf(fitness.id, hobbies.id),
                viewModel2.uiState.value.customCategories
                    .map { it.id }
                    .toSet(),
            )
            assertEquals(
                "Amazon Pay",
                viewModel2.uiState.value.exactMerchantRuleActions[amznKey]
                    ?.renameMerchantTo,
            )
            assertEquals(
                listOf("shopping"),
                viewModel2.uiState.value.exactMerchantRuleActions[amznKey]
                    ?.tagsToAdd,
            )
            assertEquals(
                true,
                viewModel2.uiState.value.exactMerchantRuleActions[amznKey]
                    ?.excludeFromSpend,
            )
            assertEquals(
                "PetCo",
                viewModel2.uiState.value.exactMerchantRuleActions[petcoKey]
                    ?.renameMerchantTo,
            )
            assertEquals(
                listOf("vet"),
                viewModel2.uiState.value.exactMerchantRuleActions[petcoKey]
                    ?.tagsToAdd,
            )
            assertNull(viewModel2.uiState.value.merchantCategoryRules[happyPawsKey])
            val restartedVetcare =
                viewModel2.uiState.value.merchantPatternRules
                    .firstOrNull { it.pattern == "vetcare" }
            assertNotNull(restartedVetcare)
            assertEquals(PassbookCategoryKey.KEEP_CURRENT, restartedVetcare?.categoryKey)
            assertEquals("Vet Care", restartedVetcare?.renameMerchantTo)
            assertEquals(true, restartedVetcare?.excludeFromSpend)
        }

    @Test
    @Suppress("LongMethod")
    fun passbookScreen_wiresMultiActionSaveAndRetroactiveApplyToMerchantRulesSheet() {
        val now = istEpoch(2026, 12, 20)
        val localStore = InMemoryPassbookLocalMetadataStore()
        val overrideStore = InMemoryPassbookCategoryOverrideStore()
        val customStore = InMemoryPassbookCustomCategoryStore()
        val viewModel =
            PassbookViewModel(
                initialReferenceTimeMillis = now,
                engine = PassbookLedgerEngine(),
                repository = null,
                financeAuthSessionManager = FinanceAuthSessionManager(),
                localMetadataStore = localStore,
                categoryOverrideStore = overrideStore,
                customCategoryStore = customStore,
                budgetStore = InMemoryPassbookBudgetStore(),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            viewModel.ingestMessages(
                listOf(debitSms("sms-amzn-1", "AMZN PAY", 500, istEpoch(2026, 12, 12))),
                referenceTimeMillis = now,
            )
        }
        val txnId =
            viewModel.uiState.value.summary.allTransactions
                .first()
                .id
        // Conflicting per-transaction override: explicitly include in spend even if rule excludes
        localStore.setExcludeFromSpendOverride(txnId, false)
        assertEquals(
            false,
            viewModel.uiState.value.transactionAnnotations[txnId]
                ?.excludeFromSpendOverride,
        )
        viewModel.selectTab(PassbookTab.ACTIVITY)

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
                    selectedTab = uiState.selectedTab,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onToggleAccountFilter = {},
                    onOpenOffersClick = {},
                    onSaveMerchantRule = viewModel::saveMerchantRule,
                    onSaveMultiActionMerchantRule = viewModel::saveMerchantRule,
                    onDeleteMerchantRule = viewModel::deleteMerchantRule,
                    onApplyMerchantRuleRetroactively = viewModel::applyMerchantRuleRetroactively,
                    onApplyMultiActionMerchantRuleRetroactively = viewModel::applyMerchantRuleRetroactively,
                )
            }
        }
        composeRule.waitForIdle()

        // Open Merchant Rules sheet from PassbookScreen overflow menu
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON))
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.OPEN_BUTTON).performClick()
        composeRule.waitForIdle()

        // Add a Keep-current multi-action exact rule: rename + tag + excludeFromSpend
        // Selecting KEEP_CURRENT automatically expands the extra actions section.
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.MODE_EXACT_CHIP).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performScrollTo().performTextInput("AMZN PAY")
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.KEEP_CURRENT_CATEGORY_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.RENAME_INPUT).performScrollTo().performTextInput("Amazon Pay")
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.TAGS_INPUT).performScrollTo().performTextInput("reimbursable")
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.EXCLUDE_FROM_SPEND_SWITCH).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Rule saved without NO_ACTIONS_CONFIGURED and persisted in ViewModel + store
        val amznKey = normalizeExactMerchantRuleKey("AMZN PAY")
        val savedActions = viewModel.uiState.value.exactMerchantRuleActions[amznKey]
        assertNotNull(savedActions)
        assertNull(savedActions?.categoryKey)
        assertEquals("Amazon Pay", savedActions?.renameMerchantTo)
        assertEquals(listOf("reimbursable"), savedActions?.tagsToAdd)
        assertEquals(true, savedActions?.excludeFromSpend)
        assertFalse(
            viewModel.uiState.value.merchantCategoryRules
                .containsKey(amznKey),
        )

        // Trigger retroactive apply on the saved rule to clear the conflicting excludeFromSpendOverride
        val applyTag =
            PassbookMerchantRulesTestTags.applyButton(
                PassbookMerchantRuleMatchMode.EXACT,
                amznKey,
            )
        composeRule
            .onNodeWithTag(applyTag)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.APPLY_CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.transactionAnnotations[txnId]
                ?.excludeFromSpendOverride == null
        }

        assertNull(
            viewModel.uiState.value.transactionAnnotations[txnId]
                ?.excludeFromSpendOverride,
        )
    }
}
