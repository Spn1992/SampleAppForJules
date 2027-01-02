package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookFxReconciliationComposeTest {
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<android.app.Application>()
                val shadowPm = Shadows.shadowOf(app.packageManager)
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = app.packageName
                    }
                shadowPm.addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
    }

    @Test
    fun mixedCurrencySheet_showsWarningBannerMissingRateBadgeConvertedInrAndBlocksActionsUntilResolved() {
        var openedFxCurrency: String? = null
        var lockInvoked = false
        var adjustmentInvoked = false
        val summary = sampleMixedCurrencySummary(includeUnratedEur = true)

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountReconciliationSheet(
                    summary = summary,
                    accountDisplayName = "HDFC Bank ••1234",
                    hideBalances = false,
                    onToggleTransactionCleared = {},
                    onLockReconciled = { lockInvoked = true },
                    onCreateAdjustment = { adjustmentInvoked = true },
                    onDismiss = {},
                    onOpenOfflineFxRates = { openedFxCurrency = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_UNCONVERTED_FX_BANNER).assertIsDisplayed()
        val fxCta =
            composeRule
                .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_OPEN_FX_RATES_BUTTON)
                .assertTextContains("EUR", substring = true)
        assertTrue("FX CTA height must be >= 48dp", fxCta.getUnclippedBoundsInRoot().height >= 48.dp)
        fxCta.performClick()
        assertEquals("EUR", openedFxCurrency)

        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.reconcileRowMissingFxTag("t_eur"), useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.reconcileRowInrEquivalentTag("t_usd"), useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("≈ -₹8,350", substring = true, useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT).performTextInput("40000")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_BUTTON)
            .performScrollTo()
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_LOCK_BUTTON)
            .performScrollTo()
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_FX_ACTION_GUARD_HELPER)
            .performScrollTo()
            .assertIsDisplayed()
        assertFalse(lockInvoked)
        assertFalse(adjustmentInvoked)
    }

    @Test
    fun unconvertedFxBannerButtonBorder_meetsWcag3To1AgainstErrorContainerAcrossThemes() {
        val schemes = linkedMapOf<ThemePreference, ColorScheme>()
        composeRule.setContent {
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    schemes[preference] = MaterialTheme.colorScheme
                }
            }
        }
        composeRule.waitForIdle()

        schemes.forEach { (preference, scheme) ->
            val l1 = scheme.onErrorContainer.luminance().toDouble()
            val l2 = scheme.errorContainer.luminance().toDouble()
            val ratio = (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
            assertTrue(
                "Expected onErrorContainer vs errorContainer >= 3.0:1 in $preference, got $ratio",
                ratio >= 3.0,
            )
        }
    }

    @Test
    fun signToggle_excludesDecorativeGlyphFromSemanticsAndTogglesOnClick() {
        val summary = sampleMixedCurrencySummary(includeUnratedEur = false)
        composeRule.setContent {
            MySmsTheme {
                PassbookAccountReconciliationSheet(
                    summary = summary,
                    accountDisplayName = "HDFC Bank ••1234",
                    hideBalances = false,
                    onToggleTransactionCleared = {},
                    onLockReconciled = {},
                    onCreateAdjustment = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val positiveNode =
            composeRule
                .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_SIGN_TOGGLE)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(Role.Button, positiveNode.config.getOrNull(SemanticsProperties.Role))
        assertNull(
            "Decorative +/− glyph must be excluded from semantics text",
            positiveNode.config.getOrNull(SemanticsProperties.Text),
        )
        assertTrue(
            positiveNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .isNotEmpty(),
        )
        val initialStateDesc = positiveNode.config.getOrNull(SemanticsProperties.StateDescription)

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_SIGN_TOGGLE).performClick()
        composeRule.waitForIdle()

        val negativeNode =
            composeRule
                .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_SIGN_TOGGLE)
                .fetchSemanticsNode()
        assertNull(negativeNode.config.getOrNull(SemanticsProperties.Text))
        val toggledStateDesc = negativeNode.config.getOrNull(SemanticsProperties.StateDescription)
        assertTrue("Sign toggle stateDescription must change on click", initialStateDesc != toggledStateDesc)
    }

    @Test
    fun reconciliationSheet_displaysCurrencyContextAndNeutralAdjustmentHelper() {
        val jpyAccount =
            FinancialAccountRef(
                accountId = "jpy_acct",
                institution = "MUFG",
                displayName = "MUFG Yen ··9001",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "9001",
                reportedBalancePaise = 50_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = 1_730_000_000_000L,
                lastSmsId = "sms_jpy",
            )
        val jpyTxn =
            sampleMixedTransaction(
                id = "t_jpy",
                merchant = "Tokyo Station",
                amountPaise = 1_500L,
                occurredAtEpochMillis = 1_730_000_000_000L,
                currencyCode = "JPY",
            ).copy(accountId = "jpy_acct")
        val jpySummary =
            PassbookReconciliationCalculator.computeSummary(
                account = jpyAccount,
                allTransactions = listOf(jpyTxn),
                annotations = emptyMap(),
                checkpoint = AccountReconciliationCheckpoint("jpy_acct", 1_730_000_000_000L, 50_000L, currencyCode = "JPY"),
                cashWalletOpeningBalance = null,
                offlineFxRates = emptyMap(),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountReconciliationSheet(
                    summary = jpySummary,
                    accountDisplayName = "MUFG Yen ··9001",
                    hideBalances = false,
                    onToggleTransactionCleared = {},
                    onLockReconciled = {},
                    onCreateAdjustment = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Statement balance (¥)", substring = true, useUnmergedTree = true).assertIsDisplayed()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helperText = context.getString(R.string.passbook_reconcile_adjustment_helper)
        assertFalse(
            "Adjustment helper copy must not reference cash",
            helperText.lowercase().contains("cash"),
        )
    }

    @Test
    fun reconciliationAndOfflineFxSheets_preserveDraftsAcrossStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)
        val summary = sampleMixedCurrencySummary(includeUnratedEur = false)

        restorationTester.setContent {
            MySmsTheme {
                PassbookAccountReconciliationSheet(
                    summary = summary,
                    accountDisplayName = "HDFC Bank ••1234",
                    hideBalances = false,
                    onToggleTransactionCleared = {},
                    onLockReconciled = {},
                    onCreateAdjustment = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT).performTextInput("12345.67")
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_SIGN_TOGGLE).performClick()
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT)
            .assertTextContains("12345.67")
    }

    @Test
    fun mixedCurrencySheet_hideBalancesMasksInrEquivalentAndSemantics() {
        val summary = sampleMixedCurrencySummary(includeUnratedEur = false)

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountReconciliationSheet(
                    summary = summary,
                    accountDisplayName = "HDFC Bank ••1234",
                    hideBalances = true,
                    onToggleTransactionCleared = {},
                    onLockReconciled = {},
                    onCreateAdjustment = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val rowNode =
            composeRule
                .onNodeWithTag(PassbookReconciliationTestTags.reconcileRowToggleTag("t_usd"))
                .performScrollTo()
                .fetchSemanticsNode()
        val cd =
            rowNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertFalse("Privacy mode must mask INR equivalent in semantics: $cd", cd.contains("8,350"))
        assertFalse("Privacy mode must mask native USD amount in semantics: $cd", cd.contains("100"))

        val inrEquivText =
            composeRule
                .onNodeWithTag(PassbookReconciliationTestTags.reconcileRowInrEquivalentTag("t_usd"), useUnmergedTree = true)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue("Expected masked INR equivalent prefix, got: $inrEquivText", inrEquivText.contains("≈"))
        assertFalse("Privacy mode must mask INR equivalent text: $inrEquivText", inrEquivText.contains("8,350"))

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT).performTextInput("41650")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_LOCK_BUTTON)
            .performScrollTo()
            .assertIsEnabled()
    }

    @Test
    fun passbookScreen_reconciliationFxBannerOpensOfflineFxSheetPreselectedToMissingCurrency() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val viewModel = createMixedCurrencyViewModel(localStore)
        mountPassbookScreen(viewModel)
        val account =
            viewModel.uiState.value.summary.accounts
                .single()

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON))
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(account.accountId))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountReconcileButton(account.accountId))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_UNCONVERTED_FX_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_OPEN_FX_RATES_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookOfflineFxTestTags.CURRENCY_INPUT)
            .assertTextContains("EUR", substring = true)
    }

    @Test
    fun passbookScreen_reconciliationFxDetourPreservesStatementInputAndSignAcrossRoundTrip() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val viewModel = createMixedCurrencyViewModel(localStore)
        mountPassbookScreen(viewModel)
        val account =
            viewModel.uiState.value.summary.accounts
                .single()

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON))
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(account.accountId))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountReconcileButton(account.accountId))
            .performClick()
        composeRule.waitForIdle()

        // Enter statement balance and toggle sign to negative before taking FX detour.
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT).performTextInput("12345.67")
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_SIGN_TOGGLE).performClick()
        composeRule.waitForIdle()
        val negativeStateBeforeDetour =
            composeRule
                .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_SIGN_TOGGLE)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.StateDescription)

        // Detour to offline FX rates sheet and dismiss it to return to reconciliation.
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_OPEN_FX_RATES_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.DONE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Reconciliation sheet automatically reopens with statement input and negative sign preserved.
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT)
            .assertIsDisplayed()
            .assertTextContains("12345.67")
        val negativeStateAfterDetour =
            composeRule
                .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_SIGN_TOGGLE)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.StateDescription)
        assertEquals(negativeStateBeforeDetour, negativeStateAfterDetour)
    }

    private fun sampleMixedCurrencySummary(includeUnratedEur: Boolean): AccountReconciliationSummary {
        val account =
            FinancialAccountRef(
                accountId = "hdfc_mixed",
                institution = "HDFC Bank",
                displayName = "HDFC Bank ••1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                reportedBalancePaise = 50_000_00L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = 1000L,
                lastSmsId = "sms_acct_mixed",
            )
        val inrTxn = sampleMixedTransaction("t_inr", "Swiggy", 1_000_00L, 2000L, "INR")
        val usdResolved = sampleMixedTransaction("t_usd", "Cloud Host", 100_00L, 3000L, "USD")
        val eurUnrated = sampleMixedTransaction("t_eur", "Paris Cafe", 50_00L, 4000L, "EUR")
        val txns = if (includeUnratedEur) listOf(inrTxn, usdResolved, eurUnrated) else listOf(usdResolved)
        val annotations =
            buildMap {
                put("t_usd", TransactionAnnotation("t_usd", reconciliationStatus = TransactionReconciliationStatus.CLEARED))
                if (includeUnratedEur) {
                    put("t_eur", TransactionAnnotation("t_eur", reconciliationStatus = TransactionReconciliationStatus.CLEARED))
                }
            }
        return PassbookReconciliationCalculator.computeSummary(
            account = account,
            allTransactions = txns,
            annotations = annotations,
            checkpoint = AccountReconciliationCheckpoint("hdfc_mixed", 1000L, 50_000_00L, currencyCode = "INR"),
            offlineFxRates = mapOf("USD" to OfflineFxRate("USD", 83_500_000L)),
        )
    }

    private fun sampleMixedTransaction(
        id: String,
        merchant: String,
        amountPaise: Long,
        occurredAtEpochMillis: Long,
        currencyCode: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = "hdfc_mixed",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            currencyCode = currencyCode,
        )

    private fun createMixedCurrencyViewModel(localStore: PassbookLocalMetadataStore): PassbookViewModel {
        val mixedSms =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms_inr_1",
                    senderAddress = "HDFCBK",
                    body = "Spent Rs.1,200.00 on HDFC Bank Card XX4321 at SWIGGY on 14-Nov-26.",
                    timestampEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 172_800_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms_eur_1",
                    senderAddress = "HDFCBK",
                    body = "Spent EUR 50.00 on HDFC Bank Card XX4321 at PARIS BISTRO on 15-Nov-26.",
                    timestampEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 86_400_000L,
                ),
            )
        return PassbookViewModel(
            financeAuthSessionManager = FinanceAuthSessionManager(),
            categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
            localMetadataStore = localStore,
            defaultDispatcher = Dispatchers.Main.immediate,
            ioDispatcher = Dispatchers.Main.immediate,
        ).also(viewModelTeardown::track).apply {
            runBlocking {
                ingestMessages(
                    messages = mixedSms,
                    referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                    monthLabelOverride = "Nov 2026",
                )
            }
            selectTab(PassbookTab.OVERVIEW)
        }
    }

    private fun mountPassbookScreen(viewModel: PassbookViewModel) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsState()
                CompositionLocalProvider(
                    LocalPassbookReconciliationCallbacks provides
                        PassbookReconciliationCallbacks(
                            onSelectReconciliationFilter = viewModel::setReconciliationFilter,
                            onToggleTransactionCleared = viewModel::toggleTransactionClearedStatus,
                            onBulkSetReconciliationStatus = viewModel::bulkSetReconciliationStatus,
                            onCompleteAccountReconciliation = viewModel::completeAccountReconciliation,
                            onCreateReconciliationAdjustment = { accountId, differencePaise ->
                                viewModel
                                    .createReconciliationAdjustment(
                                        accountId = accountId,
                                        differencePaise = differencePaise,
                                        merchantName = context.getString(R.string.passbook_reconcile_adjustment_merchant),
                                        note = context.getString(R.string.passbook_reconcile_adjustment_note),
                                    )?.id
                            },
                        ),
                ) {
                    PassbookScreen(
                        state = state,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = {},
                        onSearchQueryChange = viewModel::setSearchQuery,
                        onClearAllFilters = viewModel::clearActivityFilters,
                        onDeleteManualCashExpense = viewModel::deleteManualCashExpense,
                        selectedTab = state.selectedTab,
                        onSelectTab = viewModel::selectTab,
                        onToggleActivitySelectionMode = viewModel::toggleActivitySelectionMode,
                        onToggleTransactionSelection = viewModel::toggleTransactionSelection,
                        onSelectAllVisibleActivity = viewModel::selectAllVisibleActivityTransactions,
                        onClearTransactionSelection = viewModel::clearTransactionSelection,
                        onUndoBulkAction = viewModel::undoBulkAction,
                        onDismissBulkActionFeedback = viewModel::dismissBulkActionFeedback,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}
