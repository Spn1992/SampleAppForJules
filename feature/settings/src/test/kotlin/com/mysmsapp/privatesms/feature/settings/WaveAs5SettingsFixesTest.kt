package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAs5SettingsFixesTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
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

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `verifyPinForDataErasure accepts finance-only PIN when locked without leaking unlocked state`() =
        runTest(testDispatcher) {
            var nowMillis = 10_000L
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    clockMillis = { nowMillis },
                    pbkdf2Iterations = 10_000,
                )
            financeManager.awaitHydration()
            financeManager.configureFinancePin("654321".toCharArray())
            financeManager.setFinanceLockEnabled(enabled = true)
            financeManager.flushPendingPersistence()

            val viewModel = createViewModel(financeAuthSessionManager = financeManager)
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.hasConfiguredPinForErasure)

            val wrongPin = "000000".toCharArray()
            assertFalse(viewModel.verifyPinForDataErasure(wrongPin))
            advanceUntilIdle()
            assertTrue(wrongPin.all { it == '\u0000' })
            assertTrue(viewModel.uiState.value.eraseAllPinThrottledUntilMillis > nowMillis)
            assertTrue(viewModel.remainingEraseAllPinThrottleSeconds() > 0L)

            nowMillis += 5_000L
            assertEquals(0L, viewModel.remainingEraseAllPinThrottleSeconds())
            val validPin = "654321".toCharArray()
            assertTrue(viewModel.verifyPinForDataErasure(validPin))
            assertTrue(validPin.all { it == '\u0000' })
            assertFalse(financeManager.isFinanceUnlocked.value)
        }

    @Test
    fun `verifyPinForDataErasure wrong finance-only PIN preserves unlocked session and lockout throttle`() =
        runTest(testDispatcher) {
            var nowMillis = 20_000L
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    clockMillis = { nowMillis },
                    pbkdf2Iterations = 10_000,
                )
            financeManager.awaitHydration()
            financeManager.configureFinancePin("654321".toCharArray())
            financeManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            financeManager.flushPendingPersistence()
            assertTrue(financeManager.isFinanceUnlocked.value)

            val viewModel = createViewModel(financeAuthSessionManager = financeManager)
            advanceUntilIdle()

            assertFalse(viewModel.verifyPinForDataErasure("000000".toCharArray()))
            advanceUntilIdle()

            assertTrue(financeManager.isFinanceUnlocked.value)
            assertTrue(financeManager.isFinanceLockEnabled.value)
            assertEquals(1, financeManager.failedAttempts.value)
            assertTrue(financeManager.throttledUntilMillis.value > nowMillis)
            assertTrue(viewModel.uiState.value.eraseAllPinThrottledUntilMillis > nowMillis)
            assertTrue(viewModel.remainingEraseAllPinThrottleSeconds() > 0L)
        }

    @Test
    fun `verifyPinForDataErasure checks only vault PIN when both vault and finance PINs are configured`() =
        runTest(testDispatcher) {
            val vaultManager =
                VaultAuthSessionManager(
                    pinStore = InMemoryVaultPinStore(),
                    pbkdf2Iterations = 10_000,
                )
            vaultManager.awaitHydration()
            vaultManager.configureVaultPin("111111".toCharArray())
            vaultManager.flushPendingPersistence()

            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    pbkdf2Iterations = 10_000,
                )
            financeManager.awaitHydration()
            financeManager.configureFinancePin("222222".toCharArray())
            financeManager.flushPendingPersistence()

            val viewModel =
                createViewModel(
                    vaultAuthSessionManager = vaultManager,
                    financeAuthSessionManager = financeManager,
                )
            advanceUntilIdle()

            assertTrue(viewModel.verifyPinForDataErasure("111111".toCharArray()))
            assertEquals(0, vaultManager.failedAttempts.value)
            assertEquals(0, financeManager.failedAttempts.value)

            assertFalse(viewModel.verifyPinForDataErasure("222222".toCharArray()))
            assertEquals(1, vaultManager.failedAttempts.value)
            assertEquals(0, financeManager.failedAttempts.value)
        }

    @Test
    fun `SettingsEraseAllPinOverlay supports null orchestrator and displays throttle countdown`() {
        val financeManager =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("654321".toCharArray())
                setFinanceLockEnabled(enabled = true)
            }
        val viewModel = createViewModel(financeAuthSessionManager = financeManager)
        var authenticated = false

        composeRule.setContent {
            MySmsTheme {
                SettingsEraseAllPinOverlay(
                    authSessionManager = null,
                    authOrchestrator = null,
                    remainingThrottleSeconds = 5L,
                    isBiometricAvailable = false,
                    errorMessage = null,
                    failedMessage = "Incorrect PIN",
                    onDismiss = {},
                    onRetryBiometric = {},
                    onAuthenticated = { authenticated = true },
                    onPinError = {},
                    verifyPin = viewModel::verifyPinForDataErasure,
                )
            }
        }

        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.ERASE_ALL_PIN_SHEET_OVERLAY).assertIsDisplayed()
        composeRule.onNodeWithText("Try again in 5 seconds.", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("vault_pin_submit_btn").assertIsNotEnabled()
        assertFalse(authenticated)
    }

    @Test
    fun `SettingsRoute opens and verifies finance-only PIN overlay when authSessionManager is null`() {
        val financeManager =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("654321".toCharArray())
                setFinanceLockEnabled(enabled = true)
            }
        var erased = false
        val gateway =
            object : SettingsDataMaintenanceGateway {
                override suspend fun computeStorageBreakdown(): LocalStorageBreakdown = LocalStorageBreakdown()

                override suspend fun runIntegrityCheck(): DbMaintenanceResult = DbMaintenanceResult()

                override suspend fun runVacuum(): DbMaintenanceResult = DbMaintenanceResult()

                override suspend fun clearCaches(): String = "ok"

                override suspend fun clearSelectiveData(targets: Set<SelectiveClearTarget>): String = "ok"

                override suspend fun eraseAllAppManagedData(): String {
                    erased = true
                    return "Erased"
                }
            }
        val viewModel =
            createViewModel(
                financeAuthSessionManager = financeManager,
                dataMaintenanceGateway = gateway,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsRoute(
                    viewModel = viewModel,
                    onBackClick = null,
                    authSessionManager = null,
                )
            }
        }

        viewModel.onRequestEraseAllAppManagedData(isBiometricAvailable = false)
        testDispatcher.scheduler.advanceUntilIdle()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.ERASE_ALL_PIN_SHEET_OVERLAY).assertIsDisplayed()
        "654321".forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            testDispatcher.scheduler.advanceUntilIdle()
            erased
        }
        assertTrue(erased)
        assertFalse(financeManager.isFinanceUnlocked.value)
    }

    @Test
    fun `rapid keyword rule creation assigns distinct rule IDs`() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.onSaveKeywordRule(keyword = "invoice", destinationCategory = SmsCategory.TRANSACTIONS)
            viewModel.onSaveKeywordRule(keyword = "coupon", destinationCategory = SmsCategory.PROMOTIONS)
            advanceUntilIdle()

            val rules = viewModel.uiState.value.savedKeywordRules
            assertEquals(2, rules.size)
            assertNotEquals(rules[0].ruleId, rules[1].ruleId)
        }

    @Test
    fun `root tamper evaluation runs asynchronously via evaluateAsync instead of constructor`() =
        runTest(testDispatcher) {
            var syncCalls = 0
            var asyncCalls = 0
            val checker =
                object : LocalRootTamperChecker {
                    override fun evaluate(): RootTamperStatus {
                        syncCalls++
                        return RootTamperStatus(isRiskDetected = true, indicators = listOf("sync"))
                    }

                    override suspend fun evaluateAsync(): RootTamperStatus {
                        asyncCalls++
                        return RootTamperStatus(isRiskDetected = true, indicators = listOf("su_binary_present"))
                    }
                }

            val viewModel = createViewModel(localRootTamperChecker = checker)
            assertEquals(0, syncCalls)
            assertFalse(viewModel.uiState.value.rootTamperStatus.isRiskDetected)

            advanceUntilIdle()

            assertEquals(0, syncCalls)
            assertEquals(1, asyncCalls)
            assertTrue(viewModel.uiState.value.rootTamperStatus.isRiskDetected)
        }

    private fun createViewModel(
        localRootTamperChecker: LocalRootTamperChecker? = null,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
        dataMaintenanceGateway: SettingsDataMaintenanceGateway? = null,
    ): SettingsViewModel {
        val roleController = FakeSmsRoleController()
        val onboardingStore = FakeOnboardingStore()
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = testDispatcher,
            )
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = FakeInstallSourceDetector(),
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            localRootTamperChecker = localRootTamperChecker,
            dataMaintenanceGateway = dataMaintenanceGateway,
            vaultAuthSessionManager = vaultAuthSessionManager,
            financeAuthSessionManager = financeAuthSessionManager,
        )
    }

    private class FakeInstallSourceDetector : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
    }

    private class FakeSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override fun completionStateSync(): OnboardingCompletionState = state.value

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }
}
