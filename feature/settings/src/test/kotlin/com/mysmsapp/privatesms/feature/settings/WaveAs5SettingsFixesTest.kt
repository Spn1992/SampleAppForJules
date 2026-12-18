package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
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
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WaveAs5SettingsFixesTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `verifyPinForDataErasure accepts finance-only PIN and zeroes candidate buffer`() =
        runTest(testDispatcher) {
            var nowMillis = 10_000L
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    clockMillis = { nowMillis },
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
            assertTrue(wrongPin.all { it == '\u0000' })

            nowMillis += 5_000L
            val validPin = "654321".toCharArray()
            assertTrue(viewModel.verifyPinForDataErasure(validPin))
            assertTrue(validPin.all { it == '\u0000' })
            assertFalse(financeManager.isFinanceUnlocked.value)
        }

    @Test
    fun `verifyPinForDataErasure checks both vault and finance PINs when both are configured`() =
        runTest(testDispatcher) {
            val vaultManager = VaultAuthSessionManager(pinStore = InMemoryVaultPinStore())
            vaultManager.awaitHydration()
            vaultManager.configureVaultPin("111111".toCharArray())
            vaultManager.flushPendingPersistence()

            val financeManager = FinanceAuthSessionManager(pinStore = InMemoryFinancePinStore())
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
            assertTrue(viewModel.verifyPinForDataErasure("222222".toCharArray()))
            assertFalse(viewModel.verifyPinForDataErasure("999999".toCharArray()))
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
            installSourceDetector = FakeInstallSourceDetector(),
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            localRootTamperChecker = localRootTamperChecker,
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
