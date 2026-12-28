package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.YearMonth
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookMerchantRulesDomainTest {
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
    fun categorizeKey_enforcesDeterministicPrecedenceAndTieBreaking() {
        val txn = sampleTxn(id = "t1", merchantNormalized = "uber eats india", merchantDisplay = "Uber Eats India")
        val exactRules = mapOf("uber eats india" to PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING))
        val patternRules =
            listOf(
                PassbookMerchantPatternRule("uber", PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)),
                PassbookMerchantPatternRule("uber eats", PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)),
            )

        val overrideResult =
            PassbookExpenseCategorizer.categorizeKey(
                txn = txn,
                categoryOverrideKey = PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
                merchantRules = exactRules,
                merchantPatternRules = patternRules,
            )
        assertEquals(PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS), overrideResult)

        val exactResult =
            PassbookExpenseCategorizer.categorizeKey(
                txn = txn,
                merchantRules = exactRules,
                merchantPatternRules = patternRules,
            )
        assertEquals(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), exactResult)

        val longestContainsResult =
            PassbookExpenseCategorizer.categorizeKey(
                txn = txn,
                merchantRules = emptyMap(),
                merchantPatternRules = patternRules,
            )
        assertEquals(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING), longestContainsResult)

        val tieTxn = sampleTxn(id = "t2", merchantNormalized = "alpha beta mart", merchantDisplay = "Alpha Beta Mart")
        val tieResult =
            PassbookExpenseCategorizer.categorizeKey(
                txn = tieTxn,
                merchantPatternRules =
                    listOf(
                        PassbookMerchantPatternRule("beta", PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)),
                        PassbookMerchantPatternRule("alph", PassbookCategoryKey.of(PassbookExpenseCategory.BILLS_AND_UTILITIES)),
                    ),
            )
        assertEquals(PassbookCategoryKey.of(PassbookExpenseCategory.BILLS_AND_UTILITIES), tieResult)
    }

    @Test
    fun merchantRuleMatchPreview_matchesNormalizedAndDisplayNames() {
        val txn = sampleTxn(id = "t1", merchantNormalized = "upi-12345", merchantDisplay = "Blue Tokai Roasters")
        val targetCategory = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        assertEquals(
            1,
            PassbookExpenseCategorizer
                .computeMerchantRuleMatchPreview(
                    transactions = listOf(txn),
                    categoryKeyOverrides = emptyMap(),
                    pattern = "Blue Tokai",
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                    targetCategoryKey = targetCategory,
                ).totalMatchedCount,
        )
        assertEquals(
            1,
            PassbookExpenseCategorizer
                .computeMerchantRuleMatchPreview(
                    transactions = listOf(txn),
                    categoryKeyOverrides = emptyMap(),
                    pattern = "  UPI-12345  ",
                    matchMode = PassbookMerchantRuleMatchMode.EXACT,
                    targetCategoryKey = targetCategory,
                ).totalMatchedCount,
        )
        assertEquals(
            0,
            PassbookExpenseCategorizer
                .computeMerchantRuleMatchPreview(
                    transactions = listOf(txn),
                    categoryKeyOverrides = emptyMap(),
                    pattern = "tokai",
                    matchMode = PassbookMerchantRuleMatchMode.EXACT,
                    targetCategoryKey = targetCategory,
                ).totalMatchedCount,
        )
    }

    @Test
    fun codec_supportsLegacyV1AndMixedExactPlusPatternRulesWithCap() {
        val legacyJson = """{"version":1,"rules":{"uber":"TRAVEL","swiggy":"FOOD_AND_DINING"}}"""
        val legacyExact = PassbookCustomCategoryCodec.decodeMerchantRules(legacyJson)
        val legacyPatterns = PassbookCustomCategoryCodec.decodeMerchantPatternRules(legacyJson)
        assertEquals(2, legacyExact.size)
        assertEquals(PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL), legacyExact["uber"])
        assertTrue(legacyPatterns.isEmpty())

        val customCat = PassbookCustomCategory(id = "pet-care", label = "Pet Care")
        val exactRules = mapOf("swiggy" to PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING))
        val patternRules =
            listOf(
                PassbookMerchantPatternRule("pet", customCat.key),
                PassbookMerchantPatternRule("orphan", PassbookCategoryKey.custom("deleted-cat")),
            )
        val encoded = PassbookCustomCategoryCodec.encodeMerchantRules(exactRules, patternRules)
        val decodedExact = PassbookCustomCategoryCodec.decodeMerchantRules(encoded, setOf(customCat.id))
        val decodedPatterns = PassbookCustomCategoryCodec.decodeMerchantPatternRules(encoded, setOf(customCat.id))
        assertEquals(exactRules, decodedExact)
        assertEquals(listOf(PassbookMerchantPatternRule("pet", customCat.key)), decodedPatterns)

        val manyExact = (1..498).associate { "m$it" to PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING) }
        val manyPatterns =
            (1..10).map {
                PassbookMerchantPatternRule("pat$it", PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL))
            }
        val cappedJson = PassbookCustomCategoryCodec.encodeMerchantRules(manyExact, manyPatterns)
        val cappedExact = PassbookCustomCategoryCodec.decodeMerchantRules(cappedJson)
        val cappedPatterns = PassbookCustomCategoryCodec.decodeMerchantPatternRules(cappedJson)
        assertEquals(MAX_MERCHANT_CATEGORY_RULES, cappedExact.size + cappedPatterns.size)
    }

    @Test
    fun store_savesEditsDeletesAndCascadesOnCustomCategoryDelete() {
        val store = InMemoryPassbookCustomCategoryStore()
        val created =
            store.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created
        val customKey = created.category.key

        val exactSave =
            store.saveMerchantRule(
                pattern = "Heads Up For Tails",
                matchMode = PassbookMerchantRuleMatchMode.EXACT,
                categoryKey = customKey,
            )
        assertTrue(exactSave is PassbookMerchantRuleSaveResult.Saved)

        val containsSave =
            store.saveMerchantRule(
                pattern = "Petco",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                categoryKey = customKey,
            )
        assertTrue(containsSave is PassbookMerchantRuleSaveResult.Saved)

        val dup =
            store.saveMerchantRule(
                pattern = "PETCO",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
            )
        assertEquals(
            PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.DUPLICATE_RULE),
            dup,
        )

        val edited =
            store.saveMerchantRule(
                pattern = "petco mart",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                categoryKey = customKey,
                replacingPattern = "petco",
                replacingMatchMode = PassbookMerchantRuleMatchMode.CONTAINS,
            )
        assertTrue(edited is PassbookMerchantRuleSaveResult.Saved)
        assertEquals(listOf("petco mart"), store.merchantPatternRules.value.map { it.pattern })

        store.deleteCustomCategory(created.category.id)
        assertTrue(store.merchantRules.value.isEmpty())
        assertTrue(store.merchantPatternRules.value.isEmpty())
    }

    @Test
    fun roomStore_persistsAndReloadsPatternRulesAcrossInstances() =
        runBlocking {
            val store1 =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            store1.saveMerchantRule(
                pattern = "uber",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
            )
            store1.saveMerchantRule(
                pattern = "zomato",
                matchMode = PassbookMerchantRuleMatchMode.EXACT,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
            )

            val store2 =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(
                mapOf("zomato" to PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)),
                store2.merchantRules.value,
            )
            assertEquals(
                listOf(
                    PassbookMerchantPatternRule(
                        pattern = "uber",
                        categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
                    ),
                ),
                store2.merchantPatternRules.value,
            )
        }

    @Test
    fun computeMatchPreview_countsMatchesAndConflictingOverrides() {
        val txns =
            listOf(
                sampleTxn(id = "t1", merchantNormalized = "uber trip", merchantDisplay = "Uber Trip"),
                sampleTxn(id = "t2", merchantNormalized = "uber auto", merchantDisplay = "Uber Auto"),
                sampleTxn(id = "t3", merchantNormalized = "uber moto", merchantDisplay = "Uber Moto"),
                sampleTxn(id = "t4", merchantNormalized = "zomato", merchantDisplay = "Zomato"),
            )
        val overrides =
            mapOf(
                "t1" to PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                "t2" to PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
            )
        val preview =
            PassbookExpenseCategorizer.computeMerchantRuleMatchPreview(
                transactions = txns,
                categoryKeyOverrides = overrides,
                pattern = "uber",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                targetCategoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
            )
        assertEquals(3, preview.totalMatchedCount)
        assertEquals(1, preview.conflictingOverrideCount)
        assertEquals(setOf("t1"), preview.conflictingTransactionIds)
    }

    @Test
    fun viewModel_retroactiveApplyClearsOverridesAndUpdatesStateAndExports() =
        runBlocking {
            val overrideStore = InMemoryPassbookCategoryOverrideStore()
            val vm = createSeededViewModel(overrideStore)
            val txns = vm.uiState.value.summary.allTransactions
            assertEquals(1, txns.size)
            overrideStore.setCategoryKeyOverride(
                txns.first().id,
                PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
            )

            val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
            val saveRes = vm.saveMerchantRule("acme", PassbookMerchantRuleMatchMode.CONTAINS, travelKey)
            assertTrue(saveRes is PassbookMerchantRuleSaveResult.Saved)

            val cleared = vm.applyMerchantRuleRetroactively("acme", PassbookMerchantRuleMatchMode.CONTAINS, travelKey)
            assertEquals(1, cleared)
            assertTrue(overrideStore.keyOverrides.value.isEmpty())
            assertEquals(1, vm.uiState.value.merchantPatternRules.size)

            val csvOut = ByteArrayOutputStream()
            PassbookCsvExporter.writeTransactionsToStream(
                transactions = txns,
                outputStream = csvOut,
                merchantPatternRules = vm.uiState.value.merchantPatternRules,
            )
            assertTrue(csvOut.toString(StandardCharsets.UTF_8.name()).contains("Travel"))

            val rollover =
                BudgetRolloverHistoryResolver.resolveHistoricalSpend(
                    RolloverHistoryResolutionInput(
                        lookbackMonths = listOf(YearMonth.of(2026, 11)),
                        transactions = txns,
                        merchantPatternRules = vm.uiState.value.merchantPatternRules,
                        zoneId = ZoneOffset.UTC,
                    ),
                )
            assertEquals(45_000L, rollover.snapshotsByYearMonth["2026-11"]?.categoryTotalsByKeyPaise?.get(travelKey))
        }

    @Test
    fun exactRules_unifyOnCanonicalKeysMatchDisplayedNamesAndPreserveLabels() {
        val store = InMemoryPassbookCustomCategoryStore()
        val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        val shoppingKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)

        val uberSaved =
            store.saveMerchantRule(
                pattern = "Uber Trip",
                matchMode = PassbookMerchantRuleMatchMode.EXACT,
                categoryKey = travelKey,
            ) as PassbookMerchantRuleSaveResult.Saved
        assertEquals("ubertrip", uberSaved.rule.pattern)
        assertEquals("Uber Trip", uberSaved.rule.displayLabel)
        assertEquals("Uber Trip", store.merchantRuleLabels.value["ubertrip"])

        val dmartSaved =
            store.saveMerchantRule(
                pattern = "D-Mart",
                matchMode = PassbookMerchantRuleMatchMode.EXACT,
                categoryKey = shoppingKey,
            ) as PassbookMerchantRuleSaveResult.Saved
        assertEquals("dmart", dmartSaved.rule.pattern)
        assertEquals("D-Mart", dmartSaved.rule.displayLabel)
        assertEquals("D-Mart", store.merchantRuleLabels.value["dmart"])

        val duplicateCanonical =
            store.saveMerchantRule(
                pattern = "ubertrip",
                matchMode = PassbookMerchantRuleMatchMode.EXACT,
                categoryKey = shoppingKey,
            )
        assertEquals(
            PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.DUPLICATE_RULE),
            duplicateCanonical,
        )

        val uberTxn = sampleTxn(id = "t-uber", merchantNormalized = "ubertrip", merchantDisplay = "Uber Trip")
        val dmartTxn = sampleTxn(id = "t-dmart", merchantNormalized = "dmart", merchantDisplay = "DMart")

        assertEquals(
            travelKey,
            PassbookExpenseCategorizer.categorizeKey(txn = uberTxn, merchantRules = store.merchantRules.value),
        )
        assertEquals(
            shoppingKey,
            PassbookExpenseCategorizer.categorizeKey(txn = dmartTxn, merchantRules = store.merchantRules.value),
        )
    }

    @Test
    fun containsRules_rejectShortAndBarePunctuationAndMatchDisplayOrCanonicalKey() {
        val store = InMemoryPassbookCustomCategoryStore()
        val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)

        listOf("u", "ub", "a-b", "---", " . ").forEach { shortPattern ->
            val result =
                store.saveMerchantRule(
                    pattern = shortPattern,
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                    categoryKey = travelKey,
                )
            assertEquals(
                PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.PATTERN_TOO_SHORT),
                result,
            )
        }
        assertTrue(store.merchantPatternRules.value.isEmpty())

        val validResult =
            store.saveMerchantRule(
                pattern = "d-mart",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                categoryKey = travelKey,
            )
        assertTrue(validResult is PassbookMerchantRuleSaveResult.Saved)

        val dmartTxn = sampleTxn(id = "t-dmart", merchantNormalized = "dmart", merchantDisplay = "DMart Store")
        val punctuatedTxn = sampleTxn(id = "t-punct", merchantNormalized = "abstore", merchantDisplay = "A---B Store")

        assertEquals(
            travelKey,
            PassbookExpenseCategorizer.categorizeKey(
                txn = dmartTxn,
                merchantPatternRules = store.merchantPatternRules.value,
            ),
        )
        assertEquals(
            0,
            PassbookExpenseCategorizer
                .computeMerchantRuleMatchPreview(
                    transactions = listOf(punctuatedTxn),
                    categoryKeyOverrides = emptyMap(),
                    pattern = "---",
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                    targetCategoryKey = travelKey,
                ).totalMatchedCount,
        )
        assertEquals(
            0,
            PassbookExpenseCategorizer
                .computeMerchantRuleMatchPreview(
                    transactions = listOf(dmartTxn, punctuatedTxn),
                    categoryKeyOverrides = emptyMap(),
                    pattern = "dm",
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                    targetCategoryKey = travelKey,
                ).totalMatchedCount,
        )
    }

    @Test
    fun previewAndRetroactiveApply_excludeShadowedTransactionsAndPreserveOverrides() {
        val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val shoppingKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)
        val billsKey = PassbookCategoryKey.of(PassbookExpenseCategory.BILLS_AND_UTILITIES)

        val uberTrip = sampleTxn(id = "t-trip", merchantNormalized = "ubertrip", merchantDisplay = "Uber Trip")
        val uberEats = sampleTxn(id = "t-eats", merchantNormalized = "ubereats", merchantDisplay = "Uber Eats India")
        val uberAuto = sampleTxn(id = "t-auto", merchantNormalized = "uberauto", merchantDisplay = "Uber Auto")
        val tieTxn = sampleTxn(id = "t-tie", merchantNormalized = "alphabetamart", merchantDisplay = "Alpha Beta Mart")

        val exactRules = mapOf("ubertrip" to foodKey)
        val patternRules =
            listOf(
                PassbookMerchantPatternRule("uber eats", foodKey),
                PassbookMerchantPatternRule("alph", billsKey),
            )
        val overrides =
            mapOf(
                uberTrip.id to shoppingKey,
                uberEats.id to shoppingKey,
                uberAuto.id to shoppingKey,
                tieTxn.id to shoppingKey,
            )

        val uberPreview =
            PassbookExpenseCategorizer.computeMerchantRuleMatchPreview(
                transactions = listOf(uberTrip, uberEats, uberAuto),
                categoryKeyOverrides = overrides,
                request =
                    PassbookMerchantRulePreviewRequest(
                        pattern = "uber",
                        matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                        targetCategoryKey = travelKey,
                        existingExactRules = exactRules,
                        existingPatternRules = patternRules,
                    ),
            )
        assertEquals(1, uberPreview.totalMatchedCount)
        assertEquals(1, uberPreview.conflictingOverrideCount)
        assertEquals(setOf(uberAuto.id), uberPreview.conflictingTransactionIds)

        val tiePreview =
            PassbookExpenseCategorizer.computeMerchantRuleMatchPreview(
                transactions = listOf(tieTxn),
                categoryKeyOverrides = overrides,
                request =
                    PassbookMerchantRulePreviewRequest(
                        pattern = "beta",
                        matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                        targetCategoryKey = travelKey,
                        existingExactRules = exactRules,
                        existingPatternRules = patternRules,
                    ),
            )
        assertEquals(0, tiePreview.totalMatchedCount)
        assertTrue(tiePreview.conflictingTransactionIds.isEmpty())
    }

    @Test
    fun roomStore_migratesLegacyExactRuleKeysIdempotentlyWithoutDeletingRules() =
        runBlocking {
            val legacyJson =
                """{"version":1,"rules":{"uber trip":"TRAVEL","d-mart":"SHOPPING","swiggy":"FOOD_AND_DINING"}}"""
            database.appMetadataDao().upsertAll(
                listOf(
                    com.mysmsapp.privatesms.core.database.AppMetadataEntity(
                        metadataKey = PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES,
                        metadataValue = legacyJson,
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                    ),
                ),
            )

            val store1 =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMillis = { 2_000L },
                )
            store1.awaitPendingWrites()

            assertEquals(
                mapOf(
                    "ubertrip" to PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
                    "dmart" to PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                    "swiggy" to PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                ),
                store1.merchantRules.value,
            )
            assertEquals("uber trip", store1.merchantRuleLabels.value["ubertrip"])
            assertEquals("d-mart", store1.merchantRuleLabels.value["dmart"])

            val persistedAfterMigration =
                database.appMetadataDao().getByKey(PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES)
            assertEquals(2_000L, persistedAfterMigration?.updatedAtEpochMillis)

            val store2 =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMillis = { 3_000L },
                )
            store2.awaitPendingWrites()

            assertEquals(store1.merchantRules.value, store2.merchantRules.value)
            assertEquals(store1.merchantRuleLabels.value, store2.merchantRuleLabels.value)
            val persistedAfterReload =
                database.appMetadataDao().getByKey(PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES)
            assertEquals(2_000L, persistedAfterReload?.updatedAtEpochMillis)
        }

    private suspend fun createSeededViewModel(overrideStore: InMemoryPassbookCategoryOverrideStore): PassbookViewModel {
        val referenceMillis = 1_794_652_800_000L
        val sms =
            PassbookSmsRecord(
                smsId = "sms-1",
                senderAddress = "HDFCBK",
                body = "Spent Rs. 450.00 on HDFC Bank Card XX1234 at ACME RIDES on 14-Nov-26.",
                timestampEpochMillis = referenceMillis,
            )
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                categoryOverrideStore = overrideStore,
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                defaultDispatcher = Dispatchers.Unconfined,
            ).also(viewModelTeardown::track)
        vm.ingestMessages(
            messages = listOf(sms),
            referenceTimeMillis = referenceMillis,
            monthLabelOverride = "Nov 2026",
        )
        return vm
    }

    private fun sampleTxn(
        id: String,
        merchantNormalized: String,
        merchantDisplay: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc-1234",
            institution = "HDFC",
            last4 = "1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            direction = TransactionDirection.DEBIT,
            amountPaise = 25_000L,
            merchantDisplayName = merchantDisplay,
            merchantNormalized = merchantNormalized,
            merchantRaw = merchantDisplay,
            paymentRail = PaymentRail.UPI,
            state = FinancialTransactionState.POSTED_EXPENSE,
            occurredAtEpochMillis = 1_794_652_800_000L,
        )
}
