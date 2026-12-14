package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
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
class PassbookAuthGatingTest {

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
        authSessionManager: FinanceAuthSessionManager,
    ): PassbookViewModel {
        val vm = PassbookViewModel(
            repository = repository,
            engine = engine,
            financeAuthSessionManager = authSessionManager,
        )
        runBlocking {
            vm.ingestMessages(
                messages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
        }
        return vm
    }

    @Test
    fun `unauthenticated setFinanceLockEnabled cannot unlock or disable locked Passbook and wrong PIN stays locked`() {
        var now = 10_000_000L
        val authSession = FinanceAuthSessionManager(
            clockMillis = { now },
            pbkdf2Iterations = 10_000,
        ).apply {
            configureFinancePin("4829".toCharArray())
        }
        val viewModel = createSeededViewModel(authSessionManager = authSession)

        // Enabling finance lock without unlocking current session locks the passbook
        viewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLockEnabled)
        assertTrue(viewModel.uiState.value.isFinanceLocked)

        // Unauthenticated calls to disable lock or unlock session must NOT unlock
        viewModel.setFinanceLockEnabled(enabled = false)
        viewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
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

        // Re-locking blocks unauthenticated disable/unlock again
        authSession.lockSession()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        viewModel.setFinanceLockEnabled(enabled = false)
        viewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLockEnabled)
        assertTrue(viewModel.uiState.value.isFinanceLocked)

        // Authenticated biometric unlock allows disabling finance lock
        authSession.unlockWithBiometricSuccess()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLocked)
        viewModel.setFinanceLockEnabled(enabled = false)
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isFinanceLockEnabled)
        assertFalse(viewModel.uiState.value.isFinanceLocked)
    }

    private class BiometricHarnessState {
        var nextResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Cancelled
        var triggerCount: Int = 0
        var pinFallbackTriggered: Boolean = false
    }

    private fun renderBiometricHarness(
        viewModel: PassbookViewModel,
        authSession: FinanceAuthSessionManager,
        harness: BiometricHarnessState,
    ) {
        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                var feedback by remember { mutableStateOf<String?>(null) }

                fun handleBiometricAttempt() {
                    harness.triggerCount += 1
                    feedback = when (val result = harness.nextResult) {
                        VaultBiometricAuthResult.Succeeded -> {
                            authSession.unlockWithBiometricSuccess()
                            null
                        }
                        VaultBiometricAuthResult.Cancelled ->
                            "Biometric verification cancelled. Try again or use your Finance PIN."
                        VaultBiometricAuthResult.Unavailable -> {
                            harness.pinFallbackTriggered = true
                            "Biometrics unavailable. Enter your Finance PIN."
                        }
                        is VaultBiometricAuthResult.Failed ->
                            "Biometric verification failed: ${result.message}"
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
                                viewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                            }
                        },
                        onUnlockWithBiometrics = { handleBiometricAttempt() },
                        onUnlockWithPin = { harness.pinFallbackTriggered = true },
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = {},
                        authFeedbackMessage = feedback,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertLockedAndHidden(viewModel: PassbookViewModel) {
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        assertEquals(0, composeRule.onAllNodesWithText("₹12,499").fetchSemanticsNodes().size)
    }

    @Test
    fun `header lock icon and unlock button while locked enforce VaultBiometricAuthResult outcomes and PIN fallback`() {
        var now = 20_000_000L
        val authSession = FinanceAuthSessionManager(
            clockMillis = { now },
            pbkdf2Iterations = 10_000,
        ).apply {
            configureFinancePin("4829".toCharArray())
            setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            lockSession()
        }
        val viewModel = createSeededViewModel(authSessionManager = authSession)
        val harness = BiometricHarnessState()
        renderBiometricHarness(viewModel, authSession, harness)
        assertLockedAndHidden(viewModel)

        // 1. Header lock icon while locked -> Cancelled keeps Passbook locked
        harness.nextResult = VaultBiometricAuthResult.Cancelled
        composeRule.onNodeWithTag("toggle_finance_lock").performClick()
        composeRule.waitForIdle()
        assertEquals(1, harness.triggerCount)
        assertLockedAndHidden(viewModel)
        composeRule.onNodeWithTag("passbook_auth_feedback").assertIsDisplayed()

        // 2. Unlock button while locked -> Failed keeps Passbook locked
        harness.nextResult = VaultBiometricAuthResult.Failed(errorCode = 7, message = "Too many attempts")
        composeRule.onNodeWithTag("passbook_unlock_biometrics_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(2, harness.triggerCount)
        assertLockedAndHidden(viewModel)
        composeRule.onNodeWithTag("passbook_auth_feedback").assertIsDisplayed()

        // 3. Header lock icon while locked -> Unavailable falls back to PIN instead of failing open
        harness.nextResult = VaultBiometricAuthResult.Unavailable
        composeRule.onNodeWithTag("toggle_finance_lock").performClick()
        composeRule.waitForIdle()
        assertEquals(3, harness.triggerCount)
        assertTrue(harness.pinFallbackTriggered)
        assertLockedAndHidden(viewModel)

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
        authSession.lockSession()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        harness.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("toggle_finance_lock").performClick()
        composeRule.waitForIdle()
        assertEquals(4, harness.triggerCount)
        assertFalse(viewModel.uiState.value.isFinanceLocked)
        composeRule.onNodeWithText("₹12,499").assertIsDisplayed()
    }
}
