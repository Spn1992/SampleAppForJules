package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN60BudgetAlertsFinanceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `PassbookBudgetAlertKeys deduplicates same level and escalates WARNING_80 to EXCEEDED_100`() {
        assertTrue(PassbookBudgetAlertKeys.isNotificationsEnabled(null))
        assertTrue(PassbookBudgetAlertKeys.isNotificationsEnabled("true"))
        assertFalse(PassbookBudgetAlertKeys.isNotificationsEnabled("false"))
        assertFalse(PassbookBudgetAlertKeys.isNotificationsEnabled(" FALSE "))

        assertFalse(PassbookBudgetAlertKeys.shouldNotify(BudgetAlertLevel.NORMAL, null))
        assertTrue(PassbookBudgetAlertKeys.shouldNotify(BudgetAlertLevel.WARNING_80, null))
        assertTrue(PassbookBudgetAlertKeys.shouldNotify(BudgetAlertLevel.WARNING_80, BudgetAlertLevel.NORMAL))
        assertFalse(PassbookBudgetAlertKeys.shouldNotify(BudgetAlertLevel.WARNING_80, BudgetAlertLevel.WARNING_80))
        assertFalse(PassbookBudgetAlertKeys.shouldNotify(BudgetAlertLevel.WARNING_80, BudgetAlertLevel.EXCEEDED_100))

        assertTrue(PassbookBudgetAlertKeys.shouldNotify(BudgetAlertLevel.EXCEEDED_100, null))
        assertTrue(PassbookBudgetAlertKeys.shouldNotify(BudgetAlertLevel.EXCEEDED_100, BudgetAlertLevel.WARNING_80))
        assertFalse(PassbookBudgetAlertKeys.shouldNotify(BudgetAlertLevel.EXCEEDED_100, BudgetAlertLevel.EXCEEDED_100))
    }

    @Test
    fun `RoomPassbookBudgetStore persists budgetAlertNotificationsEnabled in AppMetadataDao and resets on erasure`() =
        runBlocking {
            val store =
                RoomPassbookBudgetStore(
                    dao = database.passbookMonthlyBudgetDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    appMetadataDao = database.appMetadataDao(),
                )
            assertTrue(store.budgetAlertNotificationsEnabled.value)

            store.setBudgetAlertNotificationsEnabled(false)
            assertFalse(store.budgetAlertNotificationsEnabled.value)

            val persisted = database.appMetadataDao().getByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED)
            assertEquals("false", persisted?.metadataValue)

            val reloadedStore =
                RoomPassbookBudgetStore(
                    dao = database.passbookMonthlyBudgetDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    appMetadataDao = database.appMetadataDao(),
                )
            delay(50L)
            assertFalse(reloadedStore.budgetAlertNotificationsEnabled.value)

            database.clearAllTables()
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertTrue(store.budgetAlertNotificationsEnabled.value)
        }

    @Test
    @Suppress("LongMethod")
    fun `PassbookBudgetAlertEvaluationSupport honors category overrides, custom categories, merchant rules, and dismissed alerts`() =
        runBlocking {
            val zone = ZoneId.of("Asia/Kolkata")
            val ym = YearMonth.of(2026, 12)
            val bounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(ym, zone)
            val nowMs = bounds.first + 3_600_000L

            val customStore =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            val created = customStore.addCustomCategory("Pet Care") as PassbookCustomCategoryCreateResult.Created
            val petKey = created.category.key
            customStore.setMerchantCategoryRule("happy paws clinic", petKey)

            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 1_000_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = nowMs,
                ),
            )
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(petKey.rawKey),
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 200_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = nowMs,
                ),
            )
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.TRAVEL.name),
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 300_000L,
                    dismissedAlertLevel = BudgetAlertLevel.WARNING_80.name,
                    updatedAtEpochMillis = nowMs,
                ),
            )

            // Override an uncategorized merchant into TRAVEL
            database.passbookCategoryOverrideDao().upsert(
                PassbookCategoryOverrideEntity(
                    transactionId = "txn_override_travel",
                    categoryName = PassbookExpenseCategory.TRAVEL.name,
                    updatedAtEpochMillis = nowMs,
                ),
            )

            val txns =
                listOf(
                    sampleDebitTxn(
                        id = "txn_pet_rule",
                        merchant = "Happy Paws Clinic",
                        amountPaise = 220_000L,
                        occurredAtMs = nowMs,
                    ),
                    sampleDebitTxn(
                        id = "txn_override_travel",
                        merchant = "Local Vendor",
                        amountPaise = 250_000L,
                        occurredAtMs = nowMs + 1_000L,
                    ),
                    sampleDebitTxn(
                        id = "txn_food",
                        merchant = "Swiggy",
                        amountPaise = 380_000L,
                        occurredAtMs = nowMs + 2_000L,
                    ),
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
                    monthBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(ym, zone),
                )

            // Overall: 850_000 / 1_000_000 = 85% -> WARNING_80 active
            assertEquals(BudgetAlertLevel.WARNING_80, summary.overallProgress?.alertLevel)
            // Pet Care (custom via merchant rule): 220_000 / 200_000 = 110% -> EXCEEDED_100 active
            val petAlert = summary.activeAlerts.firstOrNull { it.categoryKey == petKey }
            assertEquals(BudgetAlertLevel.EXCEEDED_100, petAlert?.alertLevel)
            assertEquals("Pet Care", petAlert?.categoryLabel)
            // Travel (override): 250_000 / 300_000 = 83% -> WARNING_80 dismissed -> NOT in activeAlerts
            assertTrue(summary.activeAlerts.none { it.category == PassbookExpenseCategory.TRAVEL })
        }

    @Test
    fun `PassbookBudgetEditorDialog toggle has 48dp height, contentDescription, and toggles opt-out state without hiding inline banners`() {
        val toggledValues = mutableListOf<Boolean>()
        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "December 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    budgetAlertNotificationsEnabled = true,
                    onSetBudgetAlertNotificationsEnabled = { toggledValues += it },
                )
            }
        }

        val toggle = composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ALERT_NOTIFICATIONS_TOGGLE)
        toggle.performScrollTo()
        toggle.assertIsDisplayed()
        toggle.assertHeightIsAtLeast(48.dp)
        toggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        toggle.assertIsOn()
        toggle.assertContentDescriptionContains("Budget alert notifications enabled", substring = true)

        toggle.performClick()
        toggle.assertIsOff()
        toggle.assertContentDescriptionContains("Budget alert notifications disabled", substring = true)
        assertEquals(listOf(false), toggledValues)

        // Turning off notifications in PassbookViewModel preserves inline budget alert banners
        val store =
            InMemoryPassbookBudgetStore(
                initialBudgets =
                    listOf(
                        PassbookBudgetConfig(
                            scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 500_000L,
                        ),
                    ),
            )
        val viewModel = PassbookViewModel(budgetStore = store)
        viewModel.setBudgetAlertNotificationsEnabled(false)
        assertFalse(viewModel.uiState.value.budgetAlertNotificationsEnabled)
        val computed =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-12",
                netSpendPaise = 450_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = viewModel.uiState.value.budgetConfigs,
            )
        assertEquals(1, computed.activeAlerts.size)
        assertEquals(BudgetAlertLevel.WARNING_80, computed.activeAlerts.single().alertLevel)
    }

    private fun sampleDebitTxn(
        id: String,
        merchant: String,
        amountPaise: Long,
        occurredAtMs: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms:$id",
            accountId = "hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtMs,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )
}
