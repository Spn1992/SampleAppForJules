package com.mysmsapp.privatesms.feature.finance

import android.content.Context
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.feature.reminders.RemindersScreen
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import java.io.File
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookComposeUiAndScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val engine = PassbookLedgerEngine()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun createSeededViewModel(
        messages: List<PassbookSmsRecord> = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
        referenceTimeMillis: Long = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
        authSessionManager: VaultAuthSessionManager = VaultAuthSessionManager(pbkdf2Iterations = 10_000),
    ): PassbookViewModel {
        val vm = PassbookViewModel(
            repository = repository,
            engine = engine,
            vaultAuthSessionManager = authSessionManager,
        )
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
    fun `renders Passbook screen, captures screenshots, links to source SMS, and updates spend chart on reclassification`() {
        val viewModel = createSeededViewModel()
        var navigatedSmsId: String? = null

        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                Column(
                    modifier = Modifier
                        .width(390.dp)
                        .height(1180.dp)
                        .background(MaterialTheme.colorScheme.surface)
                ) {
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onHeaderLockClick = viewModel::enableFinanceLock,
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = { navigatedSmsId = it },
                        modifier = Modifier.weight(1f)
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
        composeRule.onNodeWithText("as per last SMS on 29 Nov").assertIsDisplayed()
        composeRule.onNodeWithTag("rupay_card_tile").assertIsDisplayed()
        composeRule.onNodeWithText("Card Liability").assertIsDisplayed()
        composeRule.onNodeWithText("Upcoming AutoPay · 24h RBI Notice").assertIsDisplayed()

        // Capture month-end Passbook dashboard screenshot
        composeRule.saveScreenshot("/tmp/passbook_month_end_ledger.png")

        // Tap Paytm Wallet Load (SMS-11, ₹1,000 Internal Transfer) to open detail & override sheet
        composeRule.onNodeWithTag("txn_row_SMS-11").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("transaction_detail_sheet").assertIsDisplayed()

        // Capture Transaction Detail & 5-State Reclassification Sheet screenshot
        composeRule.saveScreenshot("/tmp/passbook_detail_reclassify.png")

        // Verify "Open in All Messages" preserves link to source SMS
        composeRule.onNodeWithTag("open_source_sms_button").performClick()
        composeRule.waitForIdle()
        assertEquals("SMS-11", navigatedSmsId)

        // Re-open SMS-11 and reclassify from INTERNAL_TRANSFER to POSTED_EXPENSE -> Net Spend immediately updates to ₹13,499
        composeRule.onNodeWithTag("txn_row_SMS-11").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("state_chip_POSTED_EXPENSE").performClick()
        composeRule.onNodeWithTag("save_override_button").performClick()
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
        val txnId = firstViewModel.uiState.value.summary.allTransactions
            .first { it.sourceSmsId == "SMS-11" }
            .id

        firstViewModel.applyTransactionOverride(
            transactionId = txnId,
            newState = FinancialTransactionState.POSTED_EXPENSE,
            newMerchantName = "Paytm Groceries",
        )
        composeRule.waitForIdle()

        // Instantiate a brand-new PassbookViewModel against the same repository/database
        val restartedViewModel = PassbookViewModel(repository = repository, engine = engine)
        restartedViewModel.setReferenceTime(
            epochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
            monthLabelOverride = "Nov 2026",
        )
        composeRule.waitForIdle()

        val persistedOverride = restartedViewModel.uiState.value.userOverrides[txnId]
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, persistedOverride?.overriddenState)
        assertEquals("Paytm Groceries", persistedOverride?.overriddenMerchantName)
        assertEquals(1_349_900L, restartedViewModel.uiState.value.summary.netSpendPaise)
    }

    @Test
    fun `captures Stitch-aligned Passbook with active 24h Upcoming AutoPay and synced Smart Reminders`() {
        val viewModel = createSeededViewModel(
            messages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus() +
                PassbookSmsRecord(
                    smsId = "SMS-16",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Pre-debit notice: INR 1,499.00 will be debited on 01 Dec 2026 from HDFC Bank A/c XX1234 towards Annual Gym Plan. Mandate UMN5544.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 30, 9, 0)
                ),
            referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS
        )

        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                Column(
                    modifier = Modifier
                        .width(390.dp)
                        .height(1180.dp)
                        .background(MaterialTheme.colorScheme.surface)
                ) {
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onHeaderLockClick = viewModel::enableFinanceLock,
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = {},
                        modifier = Modifier.weight(1f)
                    )
                    PreviewBottomBar(activeTab = "Finance")
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("₹12,499").assertIsDisplayed()
        composeRule.saveScreenshot("/tmp/passbook_active_24h_notice.png")
    }

    @Test
    fun `locked Passbook renders Stitch-aligned gate, requires auth to unlock or disable, and relocks on session lock`() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
            configureVaultPin("4829".toCharArray())
            setFinanceLockEnabled(true)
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
                    modifier = Modifier
                        .width(390.dp)
                        .height(844.dp)
                        .background(MaterialTheme.colorScheme.surface)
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
                                    feedback = "Biometric verification cancelled. Try again or use your Vault PIN."
                                }
                            } else if (uiState.isFinanceLockEnabled) {
                                if (biometricSucceeds) {
                                    viewModel.disableFinanceLockAfterAuth()
                                    feedback = null
                                } else {
                                    feedback = "Authenticate before disabling Finance Passbook lock."
                                }
                            } else {
                                viewModel.enableFinanceLock()
                            }
                        },
                        onUnlockWithBiometrics = {
                            if (biometricSucceeds) {
                                authSession.unlockWithBiometricSuccess()
                                feedback = null
                            } else {
                                feedback = "Biometric verification cancelled. Try again or use your Vault PIN."
                            }
                        },
                        onUnlockWithPin = { pinPromptRequested = true },
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = {},
                        authFeedbackMessage = feedback,
                        modifier = Modifier.weight(1f)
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
        assertEquals(0, composeRule.onAllNodesWithText("₹12,499").fetchSemanticsNodes().size)

        // Capture locked Passbook gate screenshot matching approved Stitch mockup
        composeRule.saveScreenshot("/tmp/passbook_locked_gate.png")

        // Cancelled biometric keeps Passbook locked and surfaces feedback
        composeRule.onNodeWithTag("passbook_unlock_biometrics_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        composeRule.onNodeWithTag("passbook_auth_feedback").assertIsDisplayed()

        // Tapping Use Vault PIN triggers PIN sheet callback
        composeRule.onNodeWithTag("passbook_unlock_pin_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(pinPromptRequested)

        // Successful biometric unlock reveals balances and transactions
        biometricSucceeds = true
        composeRule.onNodeWithTag("passbook_unlock_biometrics_btn").performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLocked)
        composeRule.onNodeWithText("₹12,499").assertIsDisplayed()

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

        // Unlock via PIN, then authenticate header click to disable finance lock
        assertTrue(authSession.unlockWithPin("4829".toCharArray()))
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLocked)

        biometricSucceeds = true
        composeRule.onNodeWithTag("toggle_finance_lock").performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLockEnabled)
        assertFalse(viewModel.uiState.value.isFinanceLocked)
    }

    @Test
    fun `unauthenticated disableFinanceLockAfterAuth cannot unlock locked Passbook and wrong PIN stays locked`() {
        var now = 10_000_000L
        val authSession = VaultAuthSessionManager(
            clockMillis = { now },
            pbkdf2Iterations = 10_000,
        ).apply {
            configureVaultPin("4829".toCharArray())
        }
        val viewModel = createSeededViewModel(authSessionManager = authSession)

        // Enabling finance lock immediately locks the passbook
        viewModel.enableFinanceLock()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLockEnabled)
        assertTrue(viewModel.uiState.value.isFinanceLocked)

        // Unauthenticated zero-arg call must NOT unlock or disable finance lock
        viewModel.disableFinanceLockAfterAuth()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLockEnabled)
        assertTrue(viewModel.uiState.value.isFinanceLocked)

        // Wrong PIN keeps passbook locked
        assertFalse(authSession.unlockWithPin("0000".toCharArray()))
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLocked)

        // Advance past progressive throttle backoff; valid PIN unlocks passbook
        now += 5_000L
        assertTrue(authSession.unlockWithPin("4829".toCharArray()))
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLocked)

        // Re-locking via lockFinanceIfEnabled() blocks unauthenticated disable again
        viewModel.lockFinanceIfEnabled()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        viewModel.disableFinanceLockAfterAuth()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLockEnabled)
        assertTrue(viewModel.uiState.value.isFinanceLocked)

        // Authenticated biometric unlock allows disabling finance lock
        authSession.unlockWithBiometricSuccess()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLocked)
        viewModel.disableFinanceLockAfterAuth()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLockEnabled)
        assertFalse(viewModel.uiState.value.isFinanceLocked)
    }

    @Test
    fun `header lock icon and unlock button while locked enforce VaultBiometricAuthResult outcomes and PIN fallback`() {
        var now = 20_000_000L
        val authSession = VaultAuthSessionManager(
            clockMillis = { now },
            pbkdf2Iterations = 10_000,
        ).apply {
            configureVaultPin("4829".toCharArray())
            setFinanceLockEnabled(true)
            lockSession()
        }
        val viewModel = createSeededViewModel(authSessionManager = authSession)

        var nextBiometricResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Cancelled
        var biometricTriggerCount = 0
        var pinFallbackTriggered = false

        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                var feedback by remember { mutableStateOf<String?>(null) }

                fun handleBiometricAttempt() {
                    biometricTriggerCount += 1
                    when (val result = nextBiometricResult) {
                        VaultBiometricAuthResult.Succeeded -> {
                            authSession.unlockWithBiometricSuccess()
                            feedback = null
                        }

                        VaultBiometricAuthResult.Cancelled -> {
                            feedback = "Biometric verification cancelled. Try again or use your Vault PIN."
                        }

                        VaultBiometricAuthResult.Unavailable -> {
                            pinFallbackTriggered = true
                            feedback = "Biometrics unavailable. Enter your Vault PIN."
                        }

                        is VaultBiometricAuthResult.Failed -> {
                            feedback = "Biometric verification failed: ${result.message}"
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .width(390.dp)
                        .height(844.dp)
                        .background(MaterialTheme.colorScheme.surface)
                ) {
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onHeaderLockClick = {
                            if (uiState.isFinanceLocked) {
                                handleBiometricAttempt()
                            } else {
                                viewModel.enableFinanceLock()
                            }
                        },
                        onUnlockWithBiometrics = { handleBiometricAttempt() },
                        onUnlockWithPin = { pinFallbackTriggered = true },
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = {},
                        authFeedbackMessage = feedback,
                        modifier = Modifier.weight(1f)
                    )
                    PreviewBottomBar(activeTab = "Finance")
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        assertEquals(0, composeRule.onAllNodesWithText("₹12,499").fetchSemanticsNodes().size)

        // 1. Header lock icon while locked -> Cancelled keeps Passbook locked
        nextBiometricResult = VaultBiometricAuthResult.Cancelled
        composeRule.onNodeWithTag("toggle_finance_lock").performClick()
        composeRule.waitForIdle()
        assertEquals(1, biometricTriggerCount)
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        composeRule.onNodeWithTag("passbook_auth_feedback").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("₹12,499").fetchSemanticsNodes().size)

        // 2. Unlock button while locked -> Failed keeps Passbook locked
        nextBiometricResult = VaultBiometricAuthResult.Failed(errorCode = 7, message = "Too many attempts")
        composeRule.onNodeWithTag("passbook_unlock_biometrics_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(2, biometricTriggerCount)
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        composeRule.onNodeWithTag("passbook_auth_feedback").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("₹12,499").fetchSemanticsNodes().size)

        // 3. Header lock icon while locked -> Unavailable falls back to PIN instead of failing open
        nextBiometricResult = VaultBiometricAuthResult.Unavailable
        composeRule.onNodeWithTag("toggle_finance_lock").performClick()
        composeRule.waitForIdle()
        assertEquals(3, biometricTriggerCount)
        assertTrue(pinFallbackTriggered)
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        assertEquals(0, composeRule.onAllNodesWithText("₹12,499").fetchSemanticsNodes().size)

        // Invalid PIN keeps locked; advance past throttle window, then valid PIN unlocks
        assertFalse(authSession.unlockWithPin("9999".toCharArray()))
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        now += 5_000L
        assertTrue(authSession.unlockWithPin("4829".toCharArray()))
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLocked)
        composeRule.onNodeWithText("₹12,499").assertIsDisplayed()

        // 4. Re-lock and unlock via header lock icon with Succeeded
        viewModel.lockFinanceIfEnabled()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        nextBiometricResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("toggle_finance_lock").performClick()
        composeRule.waitForIdle()
        assertEquals(4, biometricTriggerCount)
        assertFalse(viewModel.uiState.value.isFinanceLocked)
        composeRule.onNodeWithText("₹12,499").assertIsDisplayed()
    }

    @Test
    fun `captures Smart Reminders synced from AutoPay notices`() {
        val viewModel = createSeededViewModel()
        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                Column(
                    modifier = Modifier
                        .width(390.dp)
                        .height(680.dp)
                        .background(MaterialTheme.colorScheme.surface)
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        RemindersScreen(
                            reminders = uiState.summary.syncedReminders,
                            onOpenSourceSms = {}
                        )
                    }
                    PreviewBottomBar(activeTab = "Reminders")
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Smart Reminders").assertIsDisplayed()
        composeRule.saveScreenshot("/tmp/passbook_reminders_sync.png")
    }

    private fun ComposeContentTestRule.saveScreenshot(targetPath: String) {
        val target = File(targetPath)
        onNode(isRoot()).captureRoboImage(target)
        assertTrue("Expected screenshot file at $targetPath", target.exists() && target.length() > 0L)
    }
}

@Composable
private fun PreviewBottomBar(activeTab: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            PreviewNavPill("Messages", Icons.Outlined.Sms, activeTab == "Messages")
            PreviewNavPill("Reminders", Icons.Outlined.NotificationsActive, activeTab == "Reminders")
            PreviewNavPill("Finance", Icons.Filled.AccountBalanceWallet, activeTab == "Finance")
            PreviewNavPill("Search", Icons.Outlined.Search, activeTab == "Search")
        }
    }
}

@Composable
private fun PreviewNavPill(label: String, icon: ImageVector, selected: Boolean) {
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = Modifier
            .background(bg, RoundedCornerShape(50))
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = fg, modifier = Modifier.size(22.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = fg
        )
    }
}
