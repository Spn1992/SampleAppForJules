package com.mysmsapp.privatesms.feature.finance

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.feature.reminders.RemindersScreen
import com.mysmsapp.privatesms.feature.reminders.RemindersUiState
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
@Suppress("LargeClass")
class PassbookComposeUiAndScreenshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val engine = PassbookLedgerEngine()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    private fun createSeededViewModel(
        messages: List<PassbookSmsRecord> = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
        referenceTimeMillis: Long = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
        authSessionManager: FinanceAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
    ): PassbookViewModel {
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = authSessionManager,
            ).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = messages,
                referenceTimeMillis = referenceTimeMillis,
                monthLabelOverride = "Nov 2026",
            )
        }
        return vm
    }

    @Test
    @Suppress("LongMethod")
    fun `renders Passbook screen, captures screenshots, links to source SMS, and updates spend chart on reclassification`() {
        val viewModel = createSeededViewModel()
        var navigatedSmsId: String? = null

        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                Column(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(1180.dp)
                            .background(MaterialTheme.colorScheme.surface),
                ) {
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onHeaderLockClick = {
                            viewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                        },
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = { navigatedSmsId = it },
                        modifier = Modifier.weight(1f),
                    )
                    PreviewBottomBar(activeTab = "Finance")
                }
            }
        }
        composeRule.waitForIdle()

        // Verify ground-truth Net Spend, account/RuPay disclosures, and Upcoming AutoPay strip
        composeRule.onNodeWithText("Passbook").assertIsDisplayed()
        composeRule.onNodeWithText("₹12,499").assertIsDisplayed()
        composeRule.onNodeWithTag("bank_account_tile").assertIsDisplayed()
        composeRule.onNodeWithTag("rupay_card_tile").assertIsDisplayed()
        composeRule.onNodeWithText("Card Liability", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Upcoming AutoPay · 24h RBI Notice").assertDoesNotExist()

        // Capture month-end Passbook dashboard screenshot (Overview tab)
        composeRule.saveScreenshot("src/test/screenshots/passbook_month_end_ledger.png")

        // Switch to Activity tab and tap Paytm Wallet Load (SMS-11, ₹1,000 Internal Transfer)
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_SMS-11").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("transaction_detail_sheet").assertIsDisplayed()

        // Expand More details and adjustments to verify state chips and capture reclassification screenshot
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Verify 48.dp touch bounds, selected/role semantics, and zero overlap on all state_chip_* FilterChips
        assertStateChipsAccessibleAndNonOverlapping()

        // Capture Transaction Detail & 5-State Reclassification Sheet screenshot
        composeRule.saveScreenshot("src/test/screenshots/passbook_detail_reclassify.png")

        // Verify "Open in All Messages" preserves link to source SMS
        composeRule.onNodeWithTag("open_source_sms_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("SMS-11", navigatedSmsId)

        // Re-open SMS-11 and reclassify from INTERNAL_TRANSFER to POSTED_EXPENSE -> Net Spend immediately updates to ₹13,499
        composeRule.onNodeWithTag("txn_row_SMS-11").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("state_chip_POSTED_EXPENSE").performScrollTo().performClick()
        composeRule.onNodeWithTag("save_override_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("₹13,499").assertIsDisplayed()

        // Toggle hide balances -> masks Net Spend as ₹•••••
        composeRule.onNodeWithTag("toggle_hide_balances").performClick()
        composeRule.waitForIdle()
        assertEquals(true, viewModel.uiState.value.hideBalances)
    }

    @Test
    fun `overrides persist across PassbookViewModel restarts against PrivateSmsDatabase`() {
        val firstViewModel = createSeededViewModel()
        val txnId =
            firstViewModel.uiState.value.summary.allTransactions
                .first { it.sourceSmsId == "SMS-11" }
                .id

        firstViewModel.applyTransactionOverride(
            transactionId = txnId,
            newState = FinancialTransactionState.POSTED_EXPENSE,
            newMerchantName = "Paytm Groceries",
        )
        runBlocking {
            withTimeout(5_000L) {
                while (
                    !repository.getUserOverridesSnapshot().containsKey(txnId) ||
                    repository.getTransactionsSnapshot().firstOrNull { it.id == txnId }?.userOverridden != true
                ) {
                    delay(10L)
                }
            }
        }
        composeRule.waitForIdle()

        // Instantiate a brand-new PassbookViewModel against the same repository/database
        val restartedViewModel = PassbookViewModel(repository = repository, engine = engine).also(viewModelTeardown::track)
        restartedViewModel.setReferenceTime(
            epochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
            monthLabelOverride = "Nov 2026",
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            val state = restartedViewModel.uiState.value
            state.userOverrides.containsKey(txnId) && state.summary.monthLabel == "Nov 2026"
        }
        composeRule.waitForIdle()

        val restartedState = restartedViewModel.uiState.value
        val persistedOverride = restartedState.userOverrides[txnId]
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, persistedOverride?.overriddenState)
        assertEquals("Paytm Groceries", persistedOverride?.overriddenMerchantName)
        assertEquals(1_349_900L, restartedState.summary.netSpendPaise)
    }

    @Test
    fun `captures Stitch-aligned Passbook with active 24h Upcoming AutoPay and synced Smart Reminders`() {
        val viewModel =
            createSeededViewModel(
                messages =
                    SamplePassbookCorpus.fifteenSmsBenchmarkCorpus() +
                        PassbookSmsRecord(
                            smsId = "SMS-16",
                            senderAddress = "AD-HDFCBK-T",
                            body =
                                "Pre-debit notice: INR 1,499.00 will be debited on 01 Dec 2026 " +
                                    "from HDFC Bank A/c XX1234 towards Annual Gym Plan. Mandate UMN5544.",
                            timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 30, 9, 0),
                        ),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
            )

        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                Column(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(1180.dp)
                            .background(MaterialTheme.colorScheme.surface),
                ) {
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onHeaderLockClick = {
                            viewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                        },
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = {},
                        modifier = Modifier.weight(1f),
                    )
                    PreviewBottomBar(activeTab = "Finance")
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("₹12,499").assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("upcoming_autopay_banner").assertIsDisplayed()
        composeRule.saveScreenshot("src/test/screenshots/passbook_active_24h_notice.png")
    }

    @Test
    fun `locked Passbook renders Stitch-aligned gate, requires auth to unlock or disable, and relocks on session lock`() {
        val authSession =
            FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                configureFinancePin("4829".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                lockSession()
            }
        val viewModel = createSeededViewModel(authSessionManager = authSession)

        var biometricSucceeds = false
        var pinPromptRequested = false

        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                var feedback by remember { mutableStateOf<String?>(null) }
                Column(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp)
                            .background(MaterialTheme.colorScheme.surface),
                ) {
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onHeaderLockClick = {
                            if (uiState.isFinanceLocked) {
                                if (biometricSucceeds) {
                                    authSession.unlockWithBiometricSuccess()
                                    feedback = null
                                } else {
                                    feedback = "Biometric verification cancelled. Try again or use your Finance PIN."
                                }
                            } else if (uiState.isFinanceLockEnabled) {
                                if (biometricSucceeds) {
                                    viewModel.setFinanceLockEnabled(enabled = false)
                                    feedback = null
                                } else {
                                    feedback = "Authenticate before disabling Finance Passbook lock."
                                }
                            } else {
                                viewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
                            }
                        },
                        onUnlockWithBiometrics = {
                            if (biometricSucceeds) {
                                authSession.unlockWithBiometricSuccess()
                                feedback = null
                            } else {
                                feedback = "Biometric verification cancelled. Try again or use your Finance PIN."
                            }
                        },
                        onUnlockWithPin = { pinPromptRequested = true },
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = {},
                        onToggleAccountFilter = viewModel::toggleAccountFilter,
                        authFeedbackMessage = feedback,
                        modifier = Modifier.weight(1f),
                    )
                    PreviewBottomBar(activeTab = "Finance")
                }
            }
        }
        composeRule.waitForIdle()

        // Cold start with financeLockEnabled=true starts locked and hides balances/transactions
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        composeRule.onNodeWithTag("locked_passbook_card").assertIsDisplayed()
        composeRule.onNodeWithText("Passbook Locked").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_unlock_biometrics_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_unlock_pin_btn").assertIsDisplayed()
        composeRule.onNodeWithText("Use Finance PIN").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("₹12,499").fetchSemanticsNodes().size)

        // Capture locked Passbook gate screenshot matching approved Stitch mockup
        composeRule.saveScreenshot("src/test/screenshots/passbook_locked_gate.png")

        // Cancelled biometric keeps Passbook locked and surfaces feedback
        composeRule.onNodeWithTag("passbook_unlock_biometrics_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        composeRule.onNodeWithTag("passbook_auth_feedback").assertIsDisplayed()

        // Tapping Use Finance PIN triggers PIN sheet callback
        composeRule.onNodeWithTag("passbook_unlock_pin_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(pinPromptRequested)

        // Successful biometric unlock reveals balances, transactions, and active lock banner
        biometricSucceeds = true
        composeRule.onNodeWithTag("passbook_unlock_biometrics_btn").performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLocked)
        composeRule.onNodeWithText("₹12,499").assertIsDisplayed()
        composeRule.onNodeWithTag("finance_lock_active_banner").assertIsDisplayed()

        // Header lock click with cancelled auth does NOT disable finance lock
        biometricSucceeds = false
        composeRule.onNodeWithTag("toggle_finance_lock").performClick()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLockEnabled)

        // MainActivity.onStop() calls authSession.lockSession() -> Passbook immediately relocks
        authSession.lockSession()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        assertEquals(0, composeRule.onAllNodesWithText("₹12,499").fetchSemanticsNodes().size)

        // Unlock via Finance PIN, then authenticate header click to disable finance lock
        assertTrue(authSession.unlockWithPin("4829".toCharArray()))
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLocked)

        biometricSucceeds = true
        composeRule.onNodeWithTag("toggle_finance_lock").performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLockEnabled)
        assertFalse(viewModel.uiState.value.isFinanceLocked)
    }

    private fun buildSixAccountMessages(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "MA-1",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "Rs. 420.00 debited from HDFC Bank A/c XX4821 on 12-10-2026 to Blue Tokai Coffee. " +
                        "UPI Ref 628510001111. Avl Bal: INR 1,42,350.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 10, 12, 10, 15),
            ),
            PassbookSmsRecord(
                smsId = "MA-2",
                senderAddress = "AD-ICICIB-T",
                body =
                    "INR 850.00 debited from ICICI Bank A/c XX7714 on 11-10-2026 at Swiggy. " +
                        "UPI Ref 628510002222. Avl Bal: INR 64,180.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 10, 11, 19, 30),
            ),
            PassbookSmsRecord(
                smsId = "MA-3",
                senderAddress = "AD-SBICRD-T",
                body =
                    "INR 1,680.00 spent on SBI RuPay Credit Card XX9012 via UPI at BigBasket Fresh on 11-10-2026. " +
                        "UPI Ref 628510003333. Avl Credit Limit: INR 85,000.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 10, 11, 14, 20),
            ),
            PassbookSmsRecord(
                smsId = "MA-4",
                senderAddress = "AD-AXISBK-T",
                body =
                    "INR 1,240.00 spent on Axis RuPay Credit Card XX5511 via UPI at DMart on 10-10-2026. " +
                        "UPI Ref 628510004444. Avl Credit Limit: INR 1,20,000.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 10, 10, 17, 10),
            ),
            PassbookSmsRecord(
                smsId = "MA-5",
                senderAddress = "AD-PAYTMB-T",
                body = "Rs. 160.00 paid from Paytm Wallet XX8899 at Namma Metro on 11-10-2026. Avl Bal: INR 1,840.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 10, 11, 9, 5),
            ),
            PassbookSmsRecord(
                smsId = "MA-6",
                senderAddress = "AD-AMZPAY-T",
                body = "Rs. 299.00 paid from Amazon Pay Wallet XX3344 at BookMyShow on 10-10-2026. Avl Bal: INR 620.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 10, 10, 20, 45),
            ),
        )

    private fun renderMultiAccountPassbook(viewModel: PassbookViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                Column(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(884.dp)
                            .background(MaterialTheme.colorScheme.surface),
                ) {
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = {},
                        onToggleAccountFilter = viewModel::toggleAccountFilter,
                        modifier = Modifier.weight(1f),
                    )
                    PreviewBottomBar(activeTab = "Finance")
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    @Suppress("LongMethod")
    fun `renders all 6 accounts across banks, RuPay cards, and wallets and filters settled activity on tap`() {
        val authSession =
            FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val viewModel =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = authSession,
            ).also(viewModelTeardown::track)
        runBlocking {
            viewModel.ingestMessages(
                messages = buildSixAccountMessages(),
                referenceTimeMillis = SamplePassbookCorpus.istEpochMillis(2026, 10, 12, 21, 0),
                monthLabelOverride = "Oct 2026",
            )
        }

        val accounts = viewModel.uiState.value.summary.accounts
        assertEquals(6, accounts.size)
        renderMultiAccountPassbook(viewModel)

        composeRule.onNodeWithTag("finance_lock_active_banner").assertIsDisplayed()
        composeRule.saveScreenshot("src/test/screenshots/passbook_multi_account_unlocked.png")

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasText("Accounts & Cards (6)"))
        composeRule.onNodeWithText("Accounts & Cards (6)").assertIsDisplayed()

        val hdfc = accounts.first { it.last4 == "4821" }
        val carouselAccounts =
            listOf("4821", "7714", "9012", "5511").map { last4 ->
                accounts.first { it.last4 == last4 }
            }
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("accounts_carousel"))
        carouselAccounts.forEach { acc ->
            composeRule
                .onNodeWithTag("accounts_carousel")
                .performScrollToNode(hasTestTag("account_card_${acc.accountId}"))
            composeRule.onNodeWithTag("account_card_${acc.accountId}").assertIsDisplayed()
        }
        listOf("8899", "3344").forEach { last4 ->
            val wallet = accounts.first { it.last4 == last4 }
            composeRule
                .onNodeWithTag("passbook_lazy_list")
                .performScrollToNode(hasTestTag("account_card_${wallet.accountId}"))
            composeRule.onNodeWithTag("account_card_${wallet.accountId}").assertIsDisplayed()
        }

        composeRule
            .onNodeWithTag("accounts_carousel")
            .performScrollToNode(hasTestTag("account_card_${hdfc.accountId}"))
        composeRule.onNodeWithTag("account_card_${hdfc.accountId}").performClick()
        composeRule.waitForIdle()

        assertEquals(hdfc.accountId, viewModel.uiState.value.selectedAccountId)
        assertEquals(1, viewModel.uiState.value.filteredSettledActivity.size)
        assertEquals(
            "MA-1",
            viewModel.uiState.value.filteredSettledActivity
                .first()
                .sourceSmsId,
        )
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR))
        composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag(PassbookTabTestTags.ACTIVITY_TAB))
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag("clear_account_filter_chip"))
        composeRule.onNodeWithTag("clear_account_filter_chip").assertIsDisplayed()

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag(PassbookTabTestTags.OVERVIEW_TAB))
        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag("accounts_carousel"))
        composeRule.onNodeWithTag("account_card_${hdfc.accountId}").performClick()
        composeRule.waitForIdle()
        assertEquals(null, viewModel.uiState.value.selectedAccountId)
        assertEquals(6, viewModel.uiState.value.filteredSettledActivity.size)
    }

    @Test
    fun `captures Smart Reminders synced from AutoPay notices`() {
        val viewModel = createSeededViewModel()
        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                Column(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(680.dp)
                            .background(MaterialTheme.colorScheme.surface),
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        RemindersScreen(
                            state = RemindersUiState(autoPayNotices = uiState.summary.syncedReminders),
                            onOpenSourceSms = {},
                        )
                    }
                    PreviewBottomBar(activeTab = "Reminders")
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Reminders")[0].assertIsDisplayed()
        composeRule.onNodeWithText("RBI AutoPay Notices", substring = true).assertIsDisplayed()
        composeRule.saveScreenshot("src/test/screenshots/passbook_reminders_sync.png")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `TransactionDetailOverlay renders in modal dialog window and dismisses on Back and Escape`() {
        val viewModel = createSeededViewModel()

        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = viewModel::toggleHideBalances,
                    onHeaderLockClick = {
                        viewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                    },
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = viewModel::selectTransaction,
                    onApplyOverride = viewModel::applyTransactionOverride,
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Switch to Activity tab and open sheet -> verify modal dialog window semantics and preserved test tags
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_SMS-11").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule
            .onNode(hasTestTag("transaction_detail_sheet") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeRule
            .onNode(hasTestTag("merchant_override_input") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeRule
            .onNode(hasTestTag("save_override_button") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()

        // Back key dismisses sheet
        composeRule.onNodeWithTag("transaction_detail_sheet").performKeyInput {
            pressKey(Key.Back)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("transaction_detail_sheet").assertDoesNotExist()
        assertEquals(null, viewModel.uiState.value.selectedTransaction)

        // Re-open sheet -> Escape key dismisses sheet
        composeRule.onNodeWithTag("txn_row_SMS-11").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithTag("transaction_detail_sheet").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("transaction_detail_sheet").assertDoesNotExist()
        assertEquals(null, viewModel.uiState.value.selectedTransaction)
    }

    @Test
    @Suppress("LongMethod")
    fun `Passbook screen, section, and detail sheet titles expose Heading semantics`() {
        val viewModel =
            createSeededViewModel(
                messages =
                    SamplePassbookCorpus.fifteenSmsBenchmarkCorpus() +
                        PassbookSmsRecord(
                            smsId = "SMS-16",
                            senderAddress = "AD-HDFCBK-T",
                            body =
                                "Pre-debit notice: INR 1,499.00 will be debited on 01 Dec 2026 " +
                                    "from HDFC Bank A/c XX1234 towards Annual Gym Plan. Mandate UMN5544.",
                            timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 30, 9, 0),
                        ),
            )

        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = viewModel::toggleHideBalances,
                    onHeaderLockClick = {
                        viewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                    },
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = viewModel::selectTransaction,
                    onApplyOverride = viewModel::applyTransactionOverride,
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Passbook")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Offline · As per SMS alerts")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Upcoming AutoPay · 24h RBI Notice")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Settled Activity")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        val firstTxnId =
            viewModel.uiState.value.summary.settledActivity
                .first()
                .id
        composeRule.runOnIdle { viewModel.selectTransaction(firstTxnId) }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Transaction details")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun `state chips keep 48dp touch bounds and zero overlap at 200 percent font scale`() {
        val viewModel = createSeededViewModel()

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    val uiState by viewModel.uiState.collectAsState()
                    Column(
                        modifier =
                            Modifier
                                .width(390.dp)
                                .height(1180.dp)
                                .background(MaterialTheme.colorScheme.surface),
                    ) {
                        PassbookScreen(
                            state = uiState,
                            onToggleHideBalances = viewModel::toggleHideBalances,
                            onHeaderLockClick = {
                                viewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                            },
                            onUnlockWithBiometrics = {},
                            onUnlockWithPin = {},
                            onSelectTransaction = viewModel::selectTransaction,
                            onApplyOverride = viewModel::applyTransactionOverride,
                            onOpenSourceSms = {},
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_SMS-11"))
        composeRule.onNodeWithTag("txn_row_SMS-11").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("transaction_detail_sheet").assertIsDisplayed()

        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertStateChipsAccessibleAt200PercentFontScale()

        composeRule.saveScreenshot("src/test/screenshots/passbook_detail_reclassify_font200.png")
    }

    @Test
    fun `empty Overview period renders unified guided card, hides zero exclusion copy, and invokes recovery actions`() {
        val vm = createSeededViewModel(messages = emptyList())
        var importCsvClicks = 0
        var previousPeriodClicks = 0

        composeRule.setContent {
            val uiState by vm.uiState.collectAsState()
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
                    onPreviousMonthClick = { previousPeriodClicks += 1 },
                    onNextMonthClick = {},
                    onToggleHideBalances = {},
                    onToggleAccountFilter = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onOpenCsvImportSheet = { importCsvClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("net_spend_card").assertIsDisplayed()
        composeRule.onAllNodesWithText("Excludes ", substring = true).assertCountEquals(0)
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.OVERVIEW_EMPTY_ANALYTICS_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CATEGORY_BREAKDOWN_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.TOP_MERCHANTS_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.TAG_BREAKDOWN_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.SPEND_TRENDS_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_TREND_CARD).assertDoesNotExist()

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.OVERVIEW_EMPTY_IMPORT_CSV_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, importCsvClicks)

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.OVERVIEW_EMPTY_PREVIOUS_PERIOD_BUTTON).assertIsNotEnabled()
        assertEquals(0, previousPeriodClicks)
    }

    @Test
    fun `PassbookOverviewEmptyAnalyticsCard blocks recovery actions while finance is locked`() {
        var addCashClicks = 0
        var importCsvClicks = 0
        var previousPeriodClicks = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookOverviewEmptyAnalyticsCard(
                    actions =
                        PassbookOverviewEmptyActions(
                            onAddCashClick = { addCashClicks += 1 },
                            onImportCsvClick = { importCsvClicks += 1 },
                            onPreviousPeriodClick = { previousPeriodClicks += 1 },
                            canNavigatePreviousPeriod = true,
                        ),
                    isFinanceLocked = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.OVERVIEW_EMPTY_ADD_CASH_BUTTON).assertIsNotEnabled().performClick()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.OVERVIEW_EMPTY_IMPORT_CSV_BUTTON).assertIsNotEnabled().performClick()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.OVERVIEW_EMPTY_PREVIOUS_PERIOD_BUTTON).assertIsNotEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(0, addCashClicks)
        assertEquals(0, importCsvClicks)
        assertEquals(0, previousPeriodClicks)
    }

    private fun assertStateChipsAccessibleAndNonOverlapping() {
        composeRule.onNodeWithTag("state_chip_INTERNAL_TRANSFER").assertIsSelected()
        composeRule.onNodeWithTag("state_chip_POSTED_EXPENSE").assertIsNotSelected()
        val stateChipBounds =
            FinancialTransactionState.entries.map { option ->
                val tag = "state_chip_${option.name}"
                val node = composeRule.onNodeWithTag(tag)
                node.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Role))
                val bounds = node.fetchSemanticsNode().touchBoundsInRoot
                val widthDp = with(composeRule.density) { bounds.width.toDp() }
                val heightDp = with(composeRule.density) { bounds.height.toDp() }
                assertTrue("$tag touch width ($widthDp) must be >= 48.dp", widthDp >= 48.dp)
                assertTrue("$tag touch height ($heightDp) must be >= 48.dp", heightDp >= 48.dp)
                tag to bounds
            }
        for (i in stateChipBounds.indices) {
            for (j in i + 1 until stateChipBounds.size) {
                val (tagA, rectA) = stateChipBounds[i]
                val (tagB, rectB) = stateChipBounds[j]
                assertFalse(
                    "State chips $tagA ($rectA) and $tagB ($rectB) must not overlap",
                    rectA.overlaps(rectB),
                )
            }
        }
    }

    private fun assertStateChipsAccessibleAt200PercentFontScale() {
        val unclippedChipBounds =
            FinancialTransactionState.entries.map { option ->
                val tag = "state_chip_${option.name}"
                tag to composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            }
        for (i in unclippedChipBounds.indices) {
            for (j in i + 1 until unclippedChipBounds.size) {
                val (tagA, rectA) = unclippedChipBounds[i]
                val (tagB, rectB) = unclippedChipBounds[j]
                val overlapsHorizontally = rectA.left < rectB.right && rectB.left < rectA.right
                val overlapsVertically = rectA.top < rectB.bottom && rectB.top < rectA.bottom
                assertFalse(
                    "State chips $tagA ($rectA) and $tagB ($rectB) must not overlap at 200% font scale",
                    overlapsHorizontally && overlapsVertically,
                )
            }
        }
        FinancialTransactionState.entries.forEach { option ->
            val tag = "state_chip_${option.name}"
            val node = composeRule.onNodeWithTag(tag)
            node.performScrollTo()
            val bounds = node.fetchSemanticsNode().touchBoundsInRoot
            val widthDp = with(composeRule.density) { bounds.width.toDp() }
            val heightDp = with(composeRule.density) { bounds.height.toDp() }
            assertTrue("$tag touch width ($widthDp) at 200% font scale must be >= 48.dp", widthDp >= 48.dp)
            assertTrue("$tag touch height ($heightDp) at 200% font scale must be >= 48.dp", heightDp >= 48.dp)
        }
    }

    private fun ComposeContentTestRule.saveScreenshot(targetPath: String) {
        val target = File(targetPath)
        val roots = onAllNodes(isRoot()).fetchSemanticsNodes()
        if (roots.size == 1) {
            onNode(isRoot()).captureRoboImage(target)
        } else {
            saveCompositeWindowScreenshot(target)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun saveCompositeWindowScreenshot(outputFile: File) {
        val views: List<View> =
            runCatching {
                val wmgClass = Class.forName("android.view.WindowManagerGlobal")
                val instance = wmgClass.getMethod("getInstance").invoke(null)
                val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
                (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
            }.getOrElse { emptyList() }
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view -> view.draw(canvas) }
        val imageView =
            ImageView(baseView.context).apply {
                setImageBitmap(bitmap)
                measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                layout(0, 0, width, height)
            }
        imageView.captureRoboImage(file = outputFile)
    }
}

@Composable
private fun PreviewBottomBar(activeTab: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PreviewNavPill("Messages", Icons.Outlined.Sms, activeTab == "Messages")
            PreviewNavPill("Reminders", Icons.Outlined.NotificationsActive, activeTab == "Reminders")
            PreviewNavPill("Finance", Icons.Filled.AccountBalanceWallet, activeTab == "Finance")
            PreviewNavPill("Search", Icons.Outlined.Search, activeTab == "Search")
        }
    }
}

@Composable
private fun PreviewNavPill(
    label: String,
    icon: ImageVector,
    selected: Boolean,
) {
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier =
            Modifier
                .background(bg, CircleShape)
                .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = fg, modifier = Modifier.size(22.dp))
        Text(
            text = label,
            style =
                MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
            color = fg,
        )
    }
}
