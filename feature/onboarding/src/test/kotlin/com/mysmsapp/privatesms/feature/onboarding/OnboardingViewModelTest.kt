package com.mysmsapp.privatesms.feature.onboarding

import android.content.Intent
import android.provider.Settings
import app.cash.turbine.test
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsPersistenceCapability
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `sideloaded Android 14 APK walks through role trigger, App Info unlock, resume final grant, and inbox sorting`() = runTest {
        val providerQueries = AtomicInteger(0)
        val harness = createHarness(
            sdkInt = 34,
            rawPackageSource = 4, // PACKAGE_SOURCE_DOWNLOADED_FILE (`adb install --package-source 4`)
            oemSkin = OemSkin.PIXEL,
            providerQueries = providerQueries,
            isSmsPersistenceEnabled = true,
        )
        val vm = harness.viewModel

        // Starts at Explanation; zero Telephony provider queries while incomplete
        assertEquals(OnboardingStep.EXPLANATION, vm.uiState.value.step)
        assertEquals(0, providerQueries.get())

        vm.effects.test {
            // 1. Trigger initial ROLE_SMS prompt BEFORE App Info (Requirement 3)
            vm.onRequestInitialSmsRoleClicked()
            assertEquals(OnboardingStep.ROLE_TRIGGER, vm.uiState.value.step)
            assertEquals(OnboardingEffect.LaunchSmsRoleRequest, awaitItem())

            // 2. Role prompt returns blocked (isSmsRoleHeld = false) -> transitions to APP_INFO_UNLOCK
            vm.onSmsRoleRequestResult()
            assertEquals(OnboardingStep.APP_INFO_UNLOCK, vm.uiState.value.step)
            assertEquals(0, providerQueries.get())

            // 3. User taps Open App Info -> deep-links to Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            vm.onOpenAppInfoClicked()
            assertTrue(vm.uiState.value.awaitingReturnFromAppInfo)
            assertEquals(OnboardingEffect.OpenAppInfoSettings, awaitItem())

            // 4. User returns early BEFORE unlocking restricted settings -> LifecycleResumeEffect triggers
            //    one final-grant attempt, which returns ungranted and settles back on APP_INFO_UNLOCK
            vm.onForegroundResume()
            assertEquals(OnboardingStep.FINAL_GRANT, vm.uiState.value.step)
            assertEquals(OnboardingEffect.LaunchSmsRoleRequest, awaitItem())

            vm.onSmsRoleRequestResult() // still blocked
            assertEquals(OnboardingStep.APP_INFO_UNLOCK, vm.uiState.value.step)
            assertFalse(vm.uiState.value.awaitingReturnFromAppInfo)

            // Subsequent ON_RESUME without re-opening App Info does NOT spam role prompts
            vm.onForegroundResume()
            expectNoEvents()

            // 5. User opens App Info again, enables Allow restricted settings, returns to app,
            //    and grants ROLE_SMS
            vm.onOpenAppInfoClicked()
            assertEquals(OnboardingEffect.OpenAppInfoSettings, awaitItem())

            vm.onForegroundResume()
            assertEquals(OnboardingStep.FINAL_GRANT, vm.uiState.value.step)
            assertEquals(OnboardingEffect.LaunchSmsRoleRequest, awaitItem())

            harness.roleController.roleHeld = true
            vm.onSmsRoleRequestResult()
            assertEquals(OnboardingStep.NOTIFICATIONS, vm.uiState.value.step)
            // Still zero Telephony provider queries until onboarding completes!
            assertEquals(0, providerQueries.get())

            // 6. Complete notifications -> marks onboarding complete and starts background inbox sorting
            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingEffect.NavigateToInbox, awaitItem())
            assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
            assertEquals(1, providerQueries.get())
            assertEquals(
                InboxSortingState.UpToDate(categorizedMessages = 128),
                harness.sorter.sortingState.value,
            )
        }
    }

    @Test
    fun `API 28 legacy and API 35 non-guarded store installs skip App Info unlock on first-tap grant`() = runTest {
        for ((sdk, pkgSource) in listOf(28 to -1, 35 to 2, 35 to 0)) {
            val providerQueries = AtomicInteger(0)
            val harness = createHarness(
                sdkInt = sdk,
                rawPackageSource = pkgSource,
                oemSkin = OemSkin.SAMSUNG,
                providerQueries = providerQueries,
                isSmsPersistenceEnabled = true,
            )
            val vm = harness.viewModel

            vm.effects.test {
                vm.onRequestInitialSmsRoleClicked()
                assertEquals(OnboardingEffect.LaunchSmsRoleRequest, awaitItem())

                harness.roleController.roleHeld = true
                vm.onSmsRoleRequestResult()

                // Skips APP_INFO_UNLOCK completely!
                assertEquals(OnboardingStep.NOTIFICATIONS, vm.uiState.value.step)
            }
        }
    }

    @Test
    fun `ungranted role on non-guarded install returns to Explanation without showing App Info unlock`() = runTest {
        val harness = createHarness(
            sdkInt = 34,
            rawPackageSource = 0, // Default `adb install` (PACKAGE_SOURCE_UNSPECIFIED)
            oemSkin = OemSkin.PIXEL,
            providerQueries = AtomicInteger(0),
            isSmsPersistenceEnabled = true,
        )
        val vm = harness.viewModel

        vm.onRequestInitialSmsRoleClicked()
        vm.onSmsRoleRequestResult()

        assertEquals(OnboardingStep.EXPLANATION, vm.uiState.value.step)
    }

    @Test
    fun `Safe Preview containment blocks ROLE_SMS requests and completes onboarding without default SMS role`() = runTest {
        val providerQueries = AtomicInteger(0)
        val harness = createHarness(
            sdkInt = 34,
            rawPackageSource = 4,
            oemSkin = OemSkin.PIXEL,
            providerQueries = providerQueries,
            isSmsPersistenceEnabled = SmsPersistenceCapability.IS_ENABLED,
        )
        val vm = harness.viewModel

        assertFalse(vm.uiState.value.isSmsPersistenceEnabled)

        vm.effects.test {
            // Attempting to trigger ROLE_SMS is fail-closed and emits zero role requests
            vm.onRequestInitialSmsRoleClicked()
            vm.onManualRetryRoleClicked()
            expectNoEvents()

            // Continuing in Safe Preview transitions to notifications -> completes onboarding without ROLE_SMS
            vm.onContinueInSafePreviewClicked()
            assertEquals(OnboardingStep.NOTIFICATIONS, vm.uiState.value.step)

            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingEffect.NavigateToInbox, awaitItem())
            assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
            assertTrue(harness.store.isOnboardingCompletedSync())
            assertEquals(0, providerQueries.get())
        }
    }

    @Test
    fun `Safe Preview blocks onboarding completion while legacy install still holds ROLE_SMS until handoff completes`() = runTest {
        val harness = createHarness(
            sdkInt = 34,
            rawPackageSource = 4,
            oemSkin = OemSkin.PIXEL,
            providerQueries = AtomicInteger(0),
            isSmsPersistenceEnabled = false,
            initialRoleHeld = true,
        )
        val vm = harness.viewModel

        vm.effects.test {
            // User attempts to continue while still holding ROLE_SMS -> blocked & redirected to Default Apps Settings
            vm.onContinueInSafePreviewClicked()
            assertEquals(OnboardingEffect.OpenDefaultAppsSettings, awaitItem())
            assertFalse(harness.store.isOnboardingCompletedSync())

            // User switches back to Google Messages in Default Apps Settings and returns to foreground
            harness.roleController.roleHeld = false
            vm.onForegroundResume()
            assertFalse(vm.uiState.value.isSmsRoleHeld)

            // Now user can continue into Safe Preview
            vm.onContinueInSafePreviewClicked()
            assertEquals(OnboardingStep.NOTIFICATIONS, vm.uiState.value.step)
            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingEffect.NavigateToInbox, awaitItem())
            assertTrue(harness.store.isOnboardingCompletedSync())
        }
    }

    private data class Harness(
        val viewModel: OnboardingViewModel,
        val roleController: FakeSmsRoleController,
        val store: FakeOnboardingStore,
        val sorter: BackgroundInboxSorter,
    )

    private fun createHarness(
        sdkInt: Int,
        rawPackageSource: Int,
        oemSkin: OemSkin,
        providerQueries: AtomicInteger,
        isSmsPersistenceEnabled: Boolean = true,
        initialRoleHeld: Boolean = false,
    ): Harness {
        val detector = object : InstallSourceDetector {
            override fun classifyInstallSource(): InstallSourceClassification {
                return if (sdkInt < 33) {
                    InstallSourceClassification.preAndroid13(sdkInt)
                } else {
                    InstallSourceClassification.fromApi33InstallSource(sdkInt, rawPackageSource)
                }
            }

            override fun detectOemSkin(): OemSkin = oemSkin
        }
        val roleController = FakeSmsRoleController(
            sdkInt = sdkInt,
            roleHeld = initialRoleHeld,
            isSmsPersistenceEnabled = isSmsPersistenceEnabled,
        )
        val store = FakeOnboardingStore()
        val guard = TelephonyAccessGuard(store, roleController)
        val counter = object : TelephonyInboxCounter {
            override suspend fun countInboxMessagesReadOnly(): Int {
                check(guard.canAccessTelephonyProvider())
                providerQueries.incrementAndGet()
                return 128
            }
        }
        val sorter = DefaultBackgroundInboxSorter(
            onboardingStateStore = store,
            smsRoleController = roleController,
            accessGuard = guard,
            inboxCounter = counter,
            ioDispatcher = testDispatcher,
        )
        val vm = OnboardingViewModel(
            installSourceDetector = detector,
            smsRoleController = roleController,
            onboardingStateStore = store,
            backgroundInboxSorter = sorter,
        )
        return Harness(vm, roleController, store, sorter)
    }

    private class FakeOnboardingStore : OnboardingStateStore {
        private val completionState = MutableStateFlow(OnboardingCompletionState.Incomplete)
        private val state = MutableStateFlow(false)
        override val onboardingState: StateFlow<OnboardingCompletionState> = completionState
        override val isOnboardingCompleted: StateFlow<Boolean> = state
        override fun isOnboardingCompletedSync(): Boolean =
            completionState.value == OnboardingCompletionState.Completed
        override suspend fun markOnboardingCompleted() {
            completionState.value = OnboardingCompletionState.Completed
            state.value = true
        }
        override suspend fun resetOnboarding() {
            completionState.value = OnboardingCompletionState.Incomplete
            state.value = false
        }
    }

    private class FakeSmsRoleController(
        override val sdkInt: Int,
        var roleHeld: Boolean = false,
        var notificationsGranted: Boolean = false,
        override val isSmsPersistenceEnabled: Boolean = true,
    ) : SmsRoleController {
        override val packageName: String = "com.MySMSApp.privatesms"
        override fun isSmsRoleAvailable(): Boolean = isSmsPersistenceEnabled
        override fun isSmsRoleHeld(): Boolean = roleHeld
        override fun isNotificationsPermissionGranted(): Boolean =
            if (sdkInt < 33) true else notificationsGranted
        override fun createRequestSmsRoleIntent(): Intent {
            check(isSmsPersistenceEnabled)
            return Intent("TEST_REQUEST_ROLE_SMS")
        }
        override fun createAppInfoSettingsIntent(): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
