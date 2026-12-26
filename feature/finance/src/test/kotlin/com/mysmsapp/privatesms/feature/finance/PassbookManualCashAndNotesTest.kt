package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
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
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookManualCashAndNotesTest {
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

    private val nov18Millis = ZonedDateTime.parse("2026-11-18T10:00:00+05:30").toInstant().toEpochMilli()
    private val nov20Millis = ZonedDateTime.parse("2026-11-20T12:00:00+05:30").toInstant().toEpochMilli()

    @Test
    fun roomMetadataStore_persistsManualCashAndAnnotationsAcrossRestartsAndClearsOnErasure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val prefsName = "test_passbook_local_meta_${System.nanoTime()}"
        try {
            val store1 = createRoomStore(context, database, prefsName)
            store1.upsertManualCashExpense(sampleKiranaExpense())
            store1.setAnnotation("sms-txn-1", "Client lunch receipt", parseTransactionTags("work, #reimburse, Work"))
            runBlocking { store1.awaitPendingWrites() }

            val store2 = createRoomStore(context, database, prefsName)
            runBlocking { store2.awaitPendingWrites() }
            val restoredExpense = store2.manualCashExpenses.value.single()
            assertEquals("cash_kirana_1", restoredExpense.id)
            assertEquals("Local Kirana", restoredExpense.merchantName)
            assertEquals(45_000L, restoredExpense.amountPaise)
            assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, restoredExpense.category)
            assertEquals("Monthly rice and pulses", restoredExpense.note)
            assertEquals(listOf("groceries", "Home"), restoredExpense.tags)
            assertEquals("Client lunch receipt", store2.annotations.value["sms-txn-1"]?.note)
            assertEquals(listOf("work", "reimburse"), store2.annotations.value["sms-txn-1"]?.tags)

            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            runBlocking { store2.awaitPendingWrites() }
            assertTrue(store2.manualCashExpenses.value.isEmpty())
            assertTrue(store2.annotations.value.isEmpty())

            val store3 = createRoomStore(context, database, prefsName)
            runBlocking { store3.awaitPendingWrites() }
            assertTrue(store3.manualCashExpenses.value.isEmpty())
            assertTrue(store3.annotations.value.isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun productionModuleProvider_persistsInRoomAndWritesZeroPlaintextCanariesToSharedPrefs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val canaries = listOf("CANARY_MERCHANT_9981", "CANARY_SECRET_NOTE_7742", "canary_tag_5531")
            val store =
                PassbookLocalMetadataModule.providePassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                )
            assertTrue(store is RoomPassbookLocalMetadataStore)
            val roomStore = store as RoomPassbookLocalMetadataStore

            roomStore.upsertManualCashExpense(
                ManualCashExpense(
                    id = "cash_canary_1",
                    merchantName = canaries[0],
                    amountPaise = 12_300L,
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                    occurredAtEpochMillis = nov18Millis,
                    note = canaries[1],
                    tags = listOf(canaries[2]),
                ),
            )
            roomStore.setAnnotation("sms-canary-1", canaries[1], listOf(canaries[2]))
            runBlocking { roomStore.awaitPendingWrites() }

            val persistedExpenses =
                runBlocking {
                    database.appMetadataDao().getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES)
                }
            val persistedAnnotations =
                runBlocking {
                    database.appMetadataDao().getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS)
                }
            assertNotNull(persistedExpenses)
            assertNotNull(persistedAnnotations)
            assertTrue(persistedExpenses!!.metadataValue.contains(canaries[0]))
            assertTrue(persistedAnnotations!!.metadataValue.contains(canaries[1]))
            assertNoPlaintextCanariesInSharedPrefs(context, canaries)
        } finally {
            database.close()
        }
    }

    @Test
    fun roomMetadataStore_migratesLegacyPrefsIdempotentlyAndDeletesXmlAndBakFiles() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val legacyPrefsName = "test_legacy_passbook_local_${System.nanoTime()}"
        try {
            val (xmlFile, bakFile) = seedLegacySharedPreferencesFiles(context, legacyPrefsName)
            val store = createRoomStore(context, database, legacyPrefsName)
            runBlocking {
                store.migrateLegacySharedPreferencesIfNeeded()
                store.migrateLegacySharedPreferencesIfNeeded()
            }

            assertEquals(
                "Legacy Chai Stall",
                store.manualCashExpenses.value
                    .single()
                    .merchantName,
            )
            assertEquals("Split bill", store.annotations.value["sms-legacy-1"]?.note)
            assertEquals(setOf("HDFC-9999"), store.hiddenAccountIds.value)
            assertTrue(context.getSharedPreferences(legacyPrefsName, Context.MODE_PRIVATE).all.isEmpty())
            assertFalse(xmlFile.exists())
            assertFalse(bakFile.exists())

            store.clearAll()
            runBlocking { store.awaitPendingWrites() }
            assertTrue(store.manualCashExpenses.value.isEmpty())
            assertTrue(store.annotations.value.isEmpty())
            assertTrue(store.hiddenAccountIds.value.isEmpty())
            assertAppMetadataKeysCleared(database)
        } finally {
            database.close()
        }
    }

    @Test
    fun roomMetadataStore_handlesMalformedLegacyJsonGracefully() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val corruptPrefsName = "test_corrupt_passbook_local_${System.nanoTime()}"
        try {
            context
                .getSharedPreferences(corruptPrefsName, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .putString(RoomPassbookLocalMetadataStore.LEGACY_KEY_MANUAL_EXPENSES, "{corrupt-json")
                .putString(RoomPassbookLocalMetadataStore.LEGACY_KEY_ANNOTATIONS, "not-an-array")
                .putString(
                    RoomPassbookLocalMetadataStore.LEGACY_KEY_HIDDEN_ACCOUNTS,
                    PassbookLocalMetadataCodec.encodeHiddenAccountIds(setOf("AXIS-1111")),
                ).commit()

            val store = createRoomStore(context, database, corruptPrefsName)
            runBlocking { store.migrateLegacySharedPreferencesIfNeeded() }
            assertTrue(store.manualCashExpenses.value.isEmpty())
            assertTrue(store.annotations.value.isEmpty())
            assertEquals(setOf("AXIS-1111"), store.hiddenAccountIds.value)
            assertTrue(context.getSharedPreferences(corruptPrefsName, Context.MODE_PRIVATE).all.isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun roomMetadataStore_preservesLegacyFilesWhenEncryptedWriteFails() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val failingPrefsName = "test_failing_passbook_local_${System.nanoTime()}"
        context
            .getSharedPreferences(failingPrefsName, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .putString(
                RoomPassbookLocalMetadataStore.LEGACY_KEY_HIDDEN_ACCOUNTS,
                PassbookLocalMetadataCodec.encodeHiddenAccountIds(setOf("SBI-4321")),
            ).commit()
        val failingXml = LegacyPassbookPrefsCleaner.resolveSharedPrefsFile(context, failingPrefsName)
        failingXml.parentFile?.mkdirs()
        failingXml.writeText("<map/>")
        val failingBak = File("${failingXml.absolutePath}.bak")
        failingBak.writeText("<map/>")
        try {
            val failingStore =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = failingAppMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    legacyPrefsName = failingPrefsName,
                )
            runBlocking { failingStore.awaitPendingWrites() }
            assertTrue("Legacy XML must remain intact when encrypted write fails", failingXml.exists())
            assertTrue("Legacy BAK must remain intact when encrypted write fails", failingBak.exists())
            assertFalse(context.getSharedPreferences(failingPrefsName, Context.MODE_PRIVATE).all.isEmpty())
        } finally {
            LegacyPassbookPrefsCleaner.deleteLegacySharedPreferencesFile(context, failingPrefsName)
        }
    }

    private fun createRoomStore(
        context: Context,
        database: PrivateSmsDatabase,
        legacyPrefsName: String,
    ): RoomPassbookLocalMetadataStore =
        RoomPassbookLocalMetadataStore(
            context = context,
            appMetadataDao = database.appMetadataDao(),
            ioDispatcher = Dispatchers.Unconfined,
            legacyPrefsName = legacyPrefsName,
        )

    private fun sampleKiranaExpense(): ManualCashExpense =
        ManualCashExpense(
            id = "cash_kirana_1",
            merchantName = "Local Kirana",
            amountPaise = 45_000L,
            category = PassbookExpenseCategory.FOOD_AND_DINING,
            occurredAtEpochMillis = nov18Millis,
            note = "Monthly rice and pulses",
            tags = listOf("groceries", "Home", "home"),
        )

    private fun seedLegacySharedPreferencesFiles(
        context: Context,
        legacyPrefsName: String,
    ): Pair<File, File> {
        val legacyExpense =
            ManualCashExpense(
                id = "cash_legacy_1",
                merchantName = "Legacy Chai Stall",
                amountPaise = 8_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = nov18Millis,
                note = "Morning chai",
                tags = listOf("daily"),
            )
        val legacyAnnotation =
            TransactionAnnotation(
                transactionId = "sms-legacy-1",
                note = "Split bill",
                tags = listOf("friends"),
                updatedAtEpochMillis = nov18Millis,
            )
        context
            .getSharedPreferences(legacyPrefsName, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .putString(
                RoomPassbookLocalMetadataStore.LEGACY_KEY_MANUAL_EXPENSES,
                PassbookLocalMetadataCodec.encodeManualExpenses(listOf(legacyExpense)),
            ).putString(
                RoomPassbookLocalMetadataStore.LEGACY_KEY_ANNOTATIONS,
                PassbookLocalMetadataCodec.encodeAnnotations(mapOf("sms-legacy-1" to legacyAnnotation)),
            ).putString(
                RoomPassbookLocalMetadataStore.LEGACY_KEY_HIDDEN_ACCOUNTS,
                PassbookLocalMetadataCodec.encodeHiddenAccountIds(setOf("HDFC-9999")),
            ).commit()
        val xmlFile = LegacyPassbookPrefsCleaner.resolveSharedPrefsFile(context, legacyPrefsName)
        xmlFile.parentFile?.mkdirs()
        if (!xmlFile.exists()) xmlFile.writeText("<map/>")
        val bakFile = File("${xmlFile.absolutePath}.bak")
        bakFile.writeText("<map/>")
        assertTrue(xmlFile.exists())
        assertTrue(bakFile.exists())
        return xmlFile to bakFile
    }

    private fun assertNoPlaintextCanariesInSharedPrefs(
        context: Context,
        canaries: List<String>,
    ) {
        val legacyXml =
            LegacyPassbookPrefsCleaner.resolveSharedPrefsFile(
                context,
                RoomPassbookLocalMetadataStore.LEGACY_PREFS_NAME,
            )
        assertFalse(legacyXml.exists())
        assertTrue(
            context
                .getSharedPreferences(RoomPassbookLocalMetadataStore.LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
                .all
                .isEmpty(),
        )
        val files =
            legacyXml.parentFile
                ?.listFiles()
                .orEmpty()
                .filter { it.isFile }
        for (file in files) {
            val text = file.readText()
            canaries.forEach { canary ->
                assertFalse("Found plaintext canary $canary in ${file.name}", text.contains(canary))
            }
        }
    }

    private fun assertAppMetadataKeysCleared(database: PrivateSmsDatabase) {
        runBlocking {
            assertNull(
                database.appMetadataDao().getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES),
            )
            assertNull(
                database.appMetadataDao().getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS),
            )
            assertNull(
                database.appMetadataDao().getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS),
            )
        }
    }

    private fun failingAppMetadataDao(): AppMetadataDao =
        object : AppMetadataDao {
            override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flowOf(null)

            override suspend fun getByKey(key: String): AppMetadataEntity? = null

            override suspend fun upsert(entity: AppMetadataEntity): Unit = throw IllegalStateException("Simulated SQLCipher write failure")

            override suspend fun deleteByKey(key: String) = Unit
        }

    @Test
    fun passbookViewModel_mergesManualCashIntoSpendCategoriesBudgetsAndSearchesNotesAndTags() {
        val vm =
            createSeededViewModel(
                localStore = InMemoryPassbookLocalMetadataStore(),
                budgetStore = createBudgetStoreForManualCashTest(),
            )

        assertEquals(60_000L, vm.uiState.value.summary.netSpendPaise)
        assertEquals(60_000L, vm.uiState.value.categoryTotalsPaise[PassbookExpenseCategory.FOOD_AND_DINING])
        assertTrue(
            vm.uiState.value.budgetSummary.activeAlerts
                .isEmpty(),
        )

        vm.upsertManualCashExpense(sampleCashTravelExpense())

        val afterAdd = vm.uiState.value
        assertEquals(95_000L, afterAdd.summary.netSpendPaise)
        assertEquals(2, afterAdd.summary.settledExpenseCount)
        assertEquals(35_000L, afterAdd.categoryTotalsPaise[PassbookExpenseCategory.TRAVEL])
        assertEquals(60_000L, afterAdd.categoryTotalsPaise[PassbookExpenseCategory.FOOD_AND_DINING])
        assertEquals(BudgetAlertLevel.WARNING_80, afterAdd.budgetSummary.overallProgress?.alertLevel)
        assertEquals(
            BudgetAlertLevel.EXCEEDED_100,
            afterAdd.budgetSummary.categoryProgresses
                .first { it.category == PassbookExpenseCategory.TRAVEL }
                .alertLevel,
        )
        assertTrue(afterAdd.summary.spendChartBuckets.any { it.key == "manual_cash" && it.amountPaise == 35_000L })

        val smsTxnId =
            afterAdd.summary.settledActivity
                .first { !isManualCashTransaction(it) }
                .id
        vm.setTransactionAnnotation(smsTxnId, "Team offsite dinner", listOf("team-outing", "receipt-saved"))

        assertSearchMatchesSingleId(vm, "offsite", smsTxnId)
        assertSearchMatchesSingleId(vm, "receipt-saved", smsTxnId)
        assertSearchMatchesSingleId(vm, "Airport drop", "cash_auto_1")
        assertSearchMatchesSingleId(vm, "reimburse", "cash_auto_1")

        vm.setSearchQuery("")
        vm.deleteManualCashExpense("cash_auto_1")
        assertEquals(60_000L, vm.uiState.value.summary.netSpendPaise)
        assertNull(vm.uiState.value.categoryTotalsPaise[PassbookExpenseCategory.TRAVEL])
        assertFalse(
            vm.uiState.value.summary.settledActivity
                .any { it.id == "cash_auto_1" },
        )
    }

    @Test
    fun passbookScreen_addEditDeleteManualCashAndSearchNotesTagsEndToEnd() {
        val vm = createSeededViewModel(localStore = InMemoryPassbookLocalMetadataStore())
        renderPassbook(vm)

        val createdCash = addManualCashExpenseViaSheet(vm)
        assertEquals(85_000L, vm.uiState.value.summary.netSpendPaise)

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_manual_${createdCash.id}"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_cash_badge_${createdCash.id}", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("txn_note_${createdCash.id}", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("txn_tag_${createdCash.id}_office", useUnmergedTree = true).assertIsDisplayed()

        annotateSwiggyViaDetailSheet(vm)

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("passbook_search_input"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_search_input").performTextInput("celebration")
        composeRule.waitForIdle()
        assertEquals(1, vm.uiState.value.filteredSettledActivity.size)
        assertEquals(
            "SMS-SWIGGY-1",
            vm.uiState.value.filteredSettledActivity
                .first()
                .sourceSmsId,
        )

        composeRule.onNodeWithTag("passbook_search_input").performTextClearance()
        composeRule.waitForIdle()
        deleteManualCashViaDetailSheet(vm, createdCash.id)
        assertEquals(60_000L, vm.uiState.value.summary.netSpendPaise)
        composeRule.onNodeWithText("Chai Stall").assertDoesNotExist()
    }

    @Test
    fun passbookScreen_settledActivityShowsBuiltInManualCashCategoryBadgeCustomOverrideAndMerchantRuleFallback() {
        val vm = createSeededViewModel(localStore = InMemoryPassbookLocalMetadataStore())
        val customPets = (vm.addCustomCategory("Pet Care") as PassbookCustomCategoryCreateResult.Created).category
        vm.setMerchantCategoryRule("corner hardware", PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS))
        vm.setMerchantCategoryRule("blue tokai", customPets.key)

        // Built-in manual cash category with arbitrary description must display saved Travel badge over merchant rule
        vm.upsertManualCashExpenseWithCategoryKey(
            expense =
                ManualCashExpense(
                    id = "cash_builtin_badge",
                    merchantName = "Corner Hardware",
                    amountPaise = 28_000L,
                    occurredAtEpochMillis = nov20Millis,
                ),
            categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
        )
        // Manual cash expense with custom category override must display custom Pet Care badge
        vm.upsertManualCashExpenseWithCategoryKey(
            expense =
                ManualCashExpense(
                    id = "cash_custom_badge",
                    merchantName = "Neighborhood Vendor",
                    amountPaise = 19_000L,
                    occurredAtEpochMillis = nov20Millis,
                ),
            categoryKey = customPets.key,
        )
        // Manual cash expense without saved category must fall back to merchant rule (Pet Care)
        vm.upsertManualCashExpense(
            ManualCashExpense(
                id = "cash_rule_badge",
                merchantName = "Blue Tokai",
                amountPaise = 15_000L,
                category = null,
                occurredAtEpochMillis = nov20Millis,
            ),
        )
        ShadowLooper.idleMainLooper()

        renderPassbook(vm)

        assertSettledRowCategoryBadge(vm, merchantName = "Corner Hardware", expectedLabel = "Travel")
        assertSettledRowCategoryBadge(vm, merchantName = "Neighborhood Vendor", expectedLabel = "Pet Care")
        assertSettledRowCategoryBadge(vm, merchantName = "Blue Tokai", expectedLabel = "Pet Care")
    }

    private fun assertSettledRowCategoryBadge(
        vm: PassbookViewModel,
        merchantName: String,
        expectedLabel: String,
    ) {
        val txn =
            vm.uiState.value.summary.settledActivity
                .first { it.merchantDisplayName == merchantName }
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_${txn.sourceSmsId}"))
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("txn_category_badge_${txn.sourceSmsId}", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText(expectedLabel)))
    }

    private fun createBudgetStoreForManualCashTest(): PassbookBudgetStore =
        InMemoryPassbookBudgetStore(
            initialBudgets =
                listOf(
                    PassbookBudgetConfig(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 100_000L,
                    ),
                    PassbookBudgetConfig(
                        scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.TRAVEL.name),
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 30_000L,
                    ),
                ),
        )

    private fun sampleCashTravelExpense(): ManualCashExpense =
        ManualCashExpense(
            id = "cash_auto_1",
            merchantName = "Auto Rickshaw",
            amountPaise = 35_000L,
            category = PassbookExpenseCategory.TRAVEL,
            occurredAtEpochMillis = nov20Millis,
            note = "Airport drop in rain",
            tags = listOf("commute", "reimburse"),
        )

    private fun assertSearchMatchesSingleId(
        vm: PassbookViewModel,
        query: String,
        expectedId: String,
    ) {
        vm.setSearchQuery(query)
        assertEquals(
            listOf(expectedId),
            vm.uiState.value.filteredSettledActivity
                .map { it.id },
        )
    }

    private fun renderPassbook(vm: PassbookViewModel) {
        composeRule.setContent {
            val uiState by vm.uiState.collectAsState()
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onSearchQueryChange = vm::setSearchQuery,
                    onSaveManualCashExpense = vm::upsertManualCashExpense,
                    onDeleteManualCashExpense = vm::deleteManualCashExpense,
                    onSaveTransactionAnnotation = vm::setTransactionAnnotation,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
    }

    private fun addManualCashExpenseViaSheet(vm: PassbookViewModel): ManualCashExpense {
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookManualCashTestTags.ADD_CASH_BUTTON))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.ADD_CASH_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performScrollTo().performTextInput("250")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performScrollTo().performTextInput("Chai Stall")
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.categoryChip(PassbookExpenseCategory.FOOD_AND_DINING))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.NOTE_INPUT).performScrollTo().performTextInput("Evening snacks")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.TAGS_INPUT).performScrollTo().performTextInput("office, cash-tip")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            vm.uiState.value.manualCashExpenses.size == 1
        }
        composeRule.waitForIdle()
        return vm.uiState.value.manualCashExpenses
            .first()
    }

    private fun annotateSwiggyViaDetailSheet(vm: PassbookViewModel) {
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_SMS-SWIGGY-1"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_SMS-SWIGGY-1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("transaction_detail_sheet").assertIsDisplayed()

        composeRule.onNodeWithTag("detail_note_input").performScrollTo().performTextInput("Birthday pizza")
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_tags_input").performScrollTo().performTextInput("celebration, family")
        composeRule.onNodeWithTag("save_override_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            vm.uiState.value.selectedTransactionId == null &&
                vm.uiState.value.transactionAnnotations.values
                    .any { it.note == "Birthday pizza" }
        }
        composeRule.waitForIdle()
    }

    private fun deleteManualCashViaDetailSheet(
        vm: PassbookViewModel,
        cashId: String,
    ) {
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_manual_$cashId"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_manual_$cashId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_delete_cash_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DELETE_CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            vm.uiState.value.manualCashExpenses
                .isEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun createSeededViewModel(
        localStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
        budgetStore: PassbookBudgetStore = InMemoryPassbookBudgetStore(),
    ): PassbookViewModel {
        val sms =
            listOf(
                PassbookSmsRecord(
                    smsId = "SMS-SWIGGY-1",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Amt Sent Rs.600.00 From HDFC Bank A/C *1234 To SWIGGY On 18-11-26 Ref 631812345678. Avl Bal Rs.25,000.00",
                    timestampEpochMillis = nov18Millis,
                ),
            )
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = nov20Millis,
                engine = PassbookLedgerEngine(),
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
                budgetStore = budgetStore,
                localMetadataStore = localStore,
            )
        runBlocking {
            vm.ingestMessages(
                messages = sms,
                referenceTimeMillis = nov20Millis,
                monthLabelOverride = "Nov 2026",
            )
        }
        return vm
    }
}
