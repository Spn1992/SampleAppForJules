package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.finance.PassbookAccountCardsTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class FinancePassbookSectionLockTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    private fun fakeBiometricAuthenticator(): VaultBiometricAuthenticator =
        object : VaultBiometricAuthenticator {
            override fun checkAvailability(
                context: Context,
                allowDeviceCredentialFallback: Boolean,
            ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

            override fun authenticate(
                activity: Activity,
                request: VaultBiometricPromptRequest,
                onResult: (VaultBiometricAuthResult) -> Unit,
            ) {
                onResult(VaultBiometricAuthResult.Succeeded)
            }
        }

    @Test
    fun financePassbookSection_autoLocksAfterInactivityTimeout_andLocksOnDispose() {
        var now = 500_000_000L
        val timeout = FinanceAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS
        val financeAuth =
            FinanceAuthSessionManager(
                clockMillis = { now },
                inactivityTimeoutMillis = timeout,
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val vaultAuth = VaultAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
        val viewModel = PassbookViewModel(financeAuthSessionManager = financeAuth)
        var showFinanceSection by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                AppLockSecurityGateHost(
                    authSessionManager = vaultAuth,
                    financeAuthSessionManager = financeAuth,
                    securityPreferencesStore = securityStore,
                    biometricAuthenticator = fakeBiometricAuthenticator(),
                    appName = "PrivateSMS",
                    presentation = AppLockGatePresentation.OVERLAY,
                ) {
                    if (showFinanceSection) {
                        FinancePassbookSection(
                            activity = composeRule.activity,
                            financeAuthSessionManager = financeAuth,
                            vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                            onOpenSourceSms = {},
                            passbookViewModel = viewModel,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(financeAuth.isFinanceUnlocked.value)
        assertFalse(viewModel.uiState.value.isFinanceLocked)

        // Advance clock past 5-minute timeout -> deadline-driven LaunchedEffect timer auto-locks session
        now += timeout + 1L
        composeRule.mainClock.advanceTimeBy(timeout + 1L)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !financeAuth.isFinanceUnlocked.value && viewModel.uiState.value.isFinanceLocked
        }
        assertFalse(financeAuth.isFinanceUnlocked.value)
        assertTrue(viewModel.uiState.value.isFinanceLocked)

        // Re-unlock and dispose FinancePassbookSection -> onDispose locks immediately
        financeAuth.unlockWithBiometricSuccess()
        composeRule.waitForIdle()
        assertTrue(financeAuth.isFinanceUnlocked.value)
        assertFalse(viewModel.uiState.value.isFinanceLocked)

        showFinanceSection = false
        composeRule.waitForIdle()
        assertFalse(financeAuth.isFinanceUnlocked.value)
        assertTrue(viewModel.uiState.value.isFinanceLocked)
    }

    @Test
    fun financePassbookSection_checksTimeoutOnResume() {
        var now = 600_000_000L
        val timeout = FinanceAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS
        val financeAuth =
            FinanceAuthSessionManager(
                clockMillis = { now },
                inactivityTimeoutMillis = timeout,
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val viewModel = PassbookViewModel(financeAuthSessionManager = financeAuth)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MySmsTheme {
                FinancePassbookSection(
                    activity = composeRule.activity,
                    financeAuthSessionManager = financeAuth,
                    vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                    onOpenSourceSms = {},
                    passbookViewModel = viewModel,
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        assertTrue(financeAuth.isFinanceUnlocked.value)

        // Pause -> advance clock past timeout (without advancing periodic polling) -> Resume triggers ON_RESUME timeout check
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        composeRule.waitForIdle()
        now += timeout + 1L
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForIdle()

        assertFalse(financeAuth.isFinanceUnlocked.value)
        assertTrue(viewModel.uiState.value.isFinanceLocked)
    }

    private fun sampleDebitSmsRecord(now: Long): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = "sms-hdfc-99",
            senderAddress = "AX-HDFCBK-S",
            body =
                "Rs 450.00 debited from A/c XX4821 on 15-01-25 to VPA swiggy@okaxis " +
                    "(UPI Ref No 501512345678). Avl Bal Rs 18,550.00.",
            timestampEpochMillis = now - 60_000L,
        )

    @Test
    fun financePassbookSection_locksImmediatelyWhenNavigatingToSourceSms() {
        val now = 1_736_935_200_000L
        val financeAuth =
            FinanceAuthSessionManager(
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val viewModel = PassbookViewModel(initialReferenceTimeMillis = now, financeAuthSessionManager = financeAuth)
        runBlocking { viewModel.ingestMessages(messages = listOf(sampleDebitSmsRecord(now)), referenceTimeMillis = now) }
        val firstTxnId =
            viewModel.uiState.value.summary.settledActivity
                .first()
                .id
        viewModel.selectTransaction(firstTxnId)

        var activeSection by mutableStateOf(PrimarySectionTab.FINANCE)
        var openedSmsId by mutableStateOf<String?>(null)

        composeRule.setContent {
            MySmsTheme {
                if (activeSection == PrimarySectionTab.FINANCE) {
                    FinancePassbookSection(
                        activity = composeRule.activity,
                        financeAuthSessionManager = financeAuth,
                        vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                        onOpenSourceSms = { smsId ->
                            financeAuth.lockSession()
                            openedSmsId = smsId
                            activeSection = PrimarySectionTab.MESSAGES
                        },
                        passbookViewModel = viewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(financeAuth.isFinanceUnlocked.value)

        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_source_sms_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("sms-hdfc-99", openedSmsId)
        assertEquals(PrimarySectionTab.MESSAGES, activeSection)
        assertFalse(financeAuth.isFinanceUnlocked.value)
        assertTrue(viewModel.uiState.value.isFinanceLocked)
    }

    private fun seedCreditCardBillFixture(
        database: PrivateSmsDatabase,
        viewModel: PassbookViewModel,
        now: Long,
    ) = runBlocking {
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = "bill-hdfc-8812",
                reminderType = ReminderType.BILL.name,
                title = "HDFC Bank Credit Card XX8812 Bill Due",
                providerName = "HDFC Bank",
                amountPaise = 14_500_00L,
                eventEpochMillis = now + 4L * 86_400_000L,
                status = ReminderStatus.ACTIVE.name,
                createdAtEpochMillis = now - 60_000L,
                updatedAtEpochMillis = now - 60_000L,
            ),
        )
        viewModel.ingestMessages(
            messages =
                listOf(
                    PassbookSmsRecord(
                        smsId = "sms-hdfc-cc-8812",
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "Rs 1,250.00 spent on HDFC Bank RuPay Credit Card XX8812 " +
                                "on 15-01-25 at Zomato. Avl Limit Rs 85,000.00.",
                        timestampEpochMillis = now - 60_000L,
                    ),
                ),
            referenceTimeMillis = now,
        )
    }

    @Test
    fun financePassbookSection_forwardsOnOpenBillReminderFromCreditCardTile() {
        val now = 1_736_935_200_000L
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = now,
                    financeAuthSessionManager = financeAuth,
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                    reminderScheduleDao = database.reminderScheduleDao(),
                )
            seedCreditCardBillFixture(database, viewModel, now)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                viewModel.uiState.value.cardBillDueByAccountId
                    .isNotEmpty()
            }
            val cardAccountId =
                viewModel.uiState.value.cardBillDueByAccountId.keys
                    .first()
            var openedReminderId by mutableStateOf<String?>(null)

            composeRule.setContent {
                MySmsTheme {
                    FinancePassbookSection(
                        activity = composeRule.activity,
                        financeAuthSessionManager = financeAuth,
                        vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                        onOpenSourceSms = {},
                        onOpenBillReminder = { reminderId -> openedReminderId = reminderId },
                        passbookViewModel = viewModel,
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag("passbook_lazy_list")
                .performScrollToKey("account_and_card_grid")
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(PassbookAccountCardsTestTags.cardViewBillButton(cardAccountId))
                .performScrollTo()
                .performClick()
            composeRule.waitForIdle()

            assertEquals("bill-hdfc-8812", openedReminderId)
        } finally {
            database.close()
        }
    }

    @Test
    fun financePassbookSection_focusedTransactionIdWaitsForUnlock_preservesFlagSecure_andOpensAfterUnlock() {
        val now = 1_736_935_200_000L
        val financeAuth =
            FinanceAuthSessionManager(
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                lockSession()
            }
        val viewModel = PassbookViewModel(initialReferenceTimeMillis = now, financeAuthSessionManager = financeAuth)
        runBlocking { viewModel.ingestMessages(messages = listOf(sampleDebitSmsRecord(now)), referenceTimeMillis = now) }
        val targetTxnId =
            viewModel.uiState.value.summary.settledActivity
                .first()
                .id

        var focusedTransactionId by mutableStateOf<String?>(targetTxnId)
        var consumedCount = 0

        composeRule.setContent {
            MySmsTheme {
                FinancePassbookSection(
                    activity = composeRule.activity,
                    financeAuthSessionManager = financeAuth,
                    vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                    onOpenSourceSms = {},
                    focusedTransactionId = focusedTransactionId,
                    onFocusedTransactionConsumed = {
                        consumedCount += 1
                        focusedTransactionId = null
                    },
                    passbookViewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        // While locked: must NOT select transaction, must NOT consume focus token, and FLAG_SECURE must be active
        assertTrue(viewModel.uiState.value.isFinanceLocked)
        assertEquals(null, viewModel.uiState.value.selectedTransactionId)
        assertEquals(0, consumedCount)
        assertTrue(
            com.mysmsapp.privatesms.core.security.FlagSecureWindowController
                .isFlagSecureActive(composeRule.activity.window),
        )

        // Unlock -> selects the focused transaction and consumes the focus token
        financeAuth.unlockWithBiometricSuccess()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !viewModel.uiState.value.isFinanceLocked &&
                viewModel.uiState.value.selectedTransactionId == targetTxnId &&
                consumedCount == 1
        }
        assertEquals(targetTxnId, viewModel.uiState.value.selectedTransactionId)
        assertEquals(1, consumedCount)
        assertEquals(null, focusedTransactionId)
    }
}
