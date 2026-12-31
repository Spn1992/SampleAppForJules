package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookUnavailableLinkedTransactionTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val bgExecutor = Executors.newSingleThreadExecutor { Thread(it, "passbook-unavailable-test-bg") }
    private val bgDispatcher = bgExecutor.asCoroutineDispatcher()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
        bgDispatcher.close()
        bgExecutor.shutdownNow()
    }

    @Test
    fun selectTransaction_setsUnavailableNoticeWhenDeletedAndUnlocked_andSuppressesWhileLocked() =
        runBlocking {
            Dispatchers.setMain(UnconfinedTestDispatcher())
            try {
                val authSession =
                    FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                        configureFinancePin("2468".toCharArray())
                        setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                        lockSession()
                    }
                val viewModel =
                    PassbookViewModel(
                        repository = repository,
                        financeAuthSessionManager = authSession,
                        defaultDispatcher = bgDispatcher,
                        ioDispatcher = bgDispatcher,
                    ).also(viewModelTeardown::track)

                // While locked: selectTransaction must not select or expose unavailable notice
                assertTrue(viewModel.uiState.value.isFinanceLocked)
                viewModel.selectTransaction("txn-deleted-404")
                assertNull(viewModel.uiState.value.selectedTransactionId)
                assertNull(viewModel.uiState.value.unavailableSelectedTransactionId)

                // Unlock and select missing transaction -> sets unavailableSelectedTransactionId and clears selection
                authSession.unlockWithBiometricSuccess()
                withTimeout(5_000L) { viewModel.uiState.first { !it.isFinanceLocked } }

                viewModel.selectTransaction("txn-deleted-404")
                val unavailableState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { it.unavailableSelectedTransactionId == "txn-deleted-404" }
                    }
                assertNull(unavailableState.selectedTransactionId)
                assertEquals("txn-deleted-404", unavailableState.unavailableSelectedTransactionId)

                viewModel.selectTransaction(null)
                assertNull(viewModel.uiState.value.unavailableSelectedTransactionId)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun passbookScreen_showsFallbackNoticeSnackbarForUnavailableLinkedTransactionWhenUnlocked() {
        val expectedNotice =
            composeRule.activity.getString(R.string.passbook_linked_transaction_unavailable_notice)
        val emptySummary =
            com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary(
                monthLabel = "Mar 2026",
                netSpendPaise = 0L,
                settledExpenseCount = 0,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                accounts = emptyList(),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = emptyList(),
                allTransactions = emptyList(),
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = emptySummary,
                            isFinanceLocked = false,
                            unavailableSelectedTransactionId = "txn-deleted-404",
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText(expectedNotice).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText(expectedNotice).assertIsDisplayed()
    }
}
