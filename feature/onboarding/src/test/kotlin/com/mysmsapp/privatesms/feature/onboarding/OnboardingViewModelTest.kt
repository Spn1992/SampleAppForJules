package com.mysmsapp.privatesms.feature.onboarding

import android.content.Intent
import android.provider.Settings
import app.cash.turbine.test
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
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
import java.util.concurrent.atomic.AtomicInteger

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
    fun `sideloaded Android 14 APK walks through role trigger, App Info unlock, resume final grant, and inbox sorting`() =
        runTest {
            val providerQueries = AtomicInteger(0)
            val harness =
                createHarness(
                    sdkInt = 34,
                    rawPackageSource = 4, // PACKAGE_SOURCE_DOWNLOADED_FILE (`adb install --package-source 4`)
                    oemSkin = OemSkin.PIXEL,
                    providerQueries = providerQueries,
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

                // 6. Complete notifications -> optional BACKUP_RESTORE -> optional QUICK_SETUP without querying Telephony
                vm.onSkipNotificationsClicked()
                assertStepState(vm, OnboardingStep.BACKUP_RESTORE, 4, 5, optional = true)
                assertEquals(0, providerQueries.get())

                vm.onSkipBackupRestoreClicked()
                assertStepState(vm, OnboardingStep.QUICK_SETUP, 5, 5, optional = true)
                assertEquals(0, providerQueries.get())

                // 7. Finish quick setup -> marks onboarding complete and starts background inbox sorting
                vm.onFinishQuickSetupClicked()
                assertEquals(OnboardingEffect.NavigateToInbox, awaitItem())
                assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
                assertEquals(1, providerQueries.get())
                assertEquals(InboxSortingState.UpToDate(categorizedMessages = 128), harness.sorter.sortingState.value)
            }
        }

    @Test
    fun `API 28 legacy and API 35 non-guarded store installs skip App Info unlock on first-tap grant`() =
        runTest {
            for ((sdk, pkgSource) in listOf(28 to -1, 35 to 2, 35 to 0)) {
                val providerQueries = AtomicInteger(0)
                val harness =
                    createHarness(
                        sdkInt = sdk,
                        rawPackageSource = pkgSource,
                        oemSkin = OemSkin.SAMSUNG,
                        providerQueries = providerQueries,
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
    fun `ungranted role on non-guarded install returns to Explanation without showing App Info unlock`() =
        runTest {
            val harness =
                createHarness(
                    sdkInt = 34,
                    rawPackageSource = 0, // Default `adb install` (PACKAGE_SOURCE_UNSPECIFIED)
                    oemSkin = OemSkin.PIXEL,
                    providerQueries = AtomicInteger(0),
                )
            val vm = harness.viewModel

            vm.onRequestInitialSmsRoleClicked()
            vm.onSmsRoleRequestResult()

            assertEquals(OnboardingStep.EXPLANATION, vm.uiState.value.step)
        }

    @Test
    fun `stepLabel uses honest 5-step scale for guarded installs and 4-step scale for standard installs without contacts step`() =
        runTest {
            val guardedHarness =
                createHarness(sdkInt = 34, rawPackageSource = 4, oemSkin = OemSkin.PIXEL, providerQueries = AtomicInteger(0))
            val guardedVm = guardedHarness.viewModel

            assertStepState(guardedVm, OnboardingStep.EXPLANATION, 1, 5)
            guardedVm.onRequestInitialSmsRoleClicked()
            assertStepState(guardedVm, OnboardingStep.ROLE_TRIGGER, 1, 5)
            guardedVm.onSmsRoleRequestResult()
            assertStepState(guardedVm, OnboardingStep.APP_INFO_UNLOCK, 2, 5)
            guardedVm.onOpenAppInfoClicked()
            guardedVm.onForegroundResume()
            assertStepState(guardedVm, OnboardingStep.FINAL_GRANT, 2, 5)
            guardedHarness.roleController.roleHeld = true
            guardedVm.onSmsRoleRequestResult()
            assertStepState(guardedVm, OnboardingStep.NOTIFICATIONS, 3, 5)
            guardedVm.onSkipNotificationsClicked()
            assertStepState(guardedVm, OnboardingStep.BACKUP_RESTORE, 4, 5, optional = true)
            guardedVm.onSkipBackupRestoreClicked()
            assertStepState(guardedVm, OnboardingStep.QUICK_SETUP, 5, 5, optional = true)

            val standardHarness =
                createHarness(sdkInt = 35, rawPackageSource = 2, oemSkin = OemSkin.SAMSUNG, providerQueries = AtomicInteger(0))
            val standardVm = standardHarness.viewModel

            assertStepState(standardVm, OnboardingStep.EXPLANATION, 1, 4)
            standardVm.onRequestInitialSmsRoleClicked()
            assertStepState(standardVm, OnboardingStep.ROLE_TRIGGER, 1, 4)
            standardHarness.roleController.roleHeld = true
            standardVm.onSmsRoleRequestResult()
            assertStepState(standardVm, OnboardingStep.NOTIFICATIONS, 2, 4)
            standardVm.onSkipNotificationsClicked()
            assertStepState(standardVm, OnboardingStep.BACKUP_RESTORE, 3, 4, optional = true)
            standardVm.onSkipBackupRestoreClicked()
            assertStepState(standardVm, OnboardingStep.QUICK_SETUP, 4, 4, optional = true)
        }

    private fun assertStepState(
        viewModel: OnboardingViewModel,
        expectedStep: OnboardingStep,
        stepNumber: Int,
        totalSteps: Int,
        optional: Boolean = false,
    ) {
        val labelRes = if (optional) R.string.onboarding_step_optional_label_format else R.string.onboarding_step_label_format
        assertEquals(expectedStep, viewModel.uiState.value.step)
        assertEquals(OnboardingUiText.Resource(labelRes, listOf(stepNumber, totalSteps)), viewModel.uiState.value.stepLabel)
    }

    @Test
    fun `guarded install granting role on first prompt still displays honest remaining steps`() =
        runTest {
            val harness =
                createHarness(
                    sdkInt = 35,
                    rawPackageSource = 4,
                    oemSkin = OemSkin.PIXEL,
                    providerQueries = AtomicInteger(0),
                )
            val vm = harness.viewModel

            assertEquals(OnboardingUiText.Resource(R.string.onboarding_step_label_format, listOf(1, 5)), vm.uiState.value.stepLabel)
            vm.onRequestInitialSmsRoleClicked()
            harness.roleController.roleHeld = true
            vm.onSmsRoleRequestResult()

            assertEquals(OnboardingStep.NOTIFICATIONS, vm.uiState.value.step)
            assertEquals(OnboardingUiText.Resource(R.string.onboarding_step_label_format, listOf(3, 5)), vm.uiState.value.stepLabel)
        }

    @Test
    fun `fast exit from notifications skips optional steps and starts inbox sorting`() =
        runTest {
            val providerQueries = AtomicInteger(0)
            val harness =
                createHarness(
                    sdkInt = 35,
                    rawPackageSource = 2,
                    oemSkin = OemSkin.PIXEL,
                    providerQueries = providerQueries,
                )
            val vm = harness.viewModel

            vm.effects.test {
                vm.onRequestInitialSmsRoleClicked()
                assertEquals(OnboardingEffect.LaunchSmsRoleRequest, awaitItem())
                harness.roleController.roleHeld = true
                vm.onSmsRoleRequestResult()
                assertEquals(OnboardingStep.NOTIFICATIONS, vm.uiState.value.step)

                vm.onSkipToInboxClicked()
                assertEquals(OnboardingEffect.NavigateToInbox, awaitItem())
                assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
                assertEquals(1, providerQueries.get())
            }
        }

    @Test
    fun `back from backup restore returns to notifications when contacts step is not present`() =
        runTest {
            val harness =
                createHarness(
                    sdkInt = 35,
                    rawPackageSource = 2,
                    oemSkin = OemSkin.PIXEL,
                    providerQueries = AtomicInteger(0),
                )
            val vm = harness.viewModel

            vm.onRequestInitialSmsRoleClicked()
            harness.roleController.roleHeld = true
            vm.onSmsRoleRequestResult()
            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)

            vm.onBackFromBackupRestoreClicked()
            assertEquals(OnboardingStep.NOTIFICATIONS, vm.uiState.value.step)
        }

    @Test
    fun `onOpenAppInfoFailed clears awaitingReturnFromAppInfo, publishes manual fallback, and prevents auto-relaunch`() =
        runTest {
            val harness =
                createHarness(
                    sdkInt = 34,
                    rawPackageSource = 4,
                    oemSkin = OemSkin.PIXEL,
                    providerQueries = AtomicInteger(0),
                )
            val vm = harness.viewModel

            vm.effects.test {
                vm.onRequestInitialSmsRoleClicked()
                assertEquals(OnboardingEffect.LaunchSmsRoleRequest, awaitItem())
                vm.onSmsRoleRequestResult()
                assertEquals(OnboardingStep.APP_INFO_UNLOCK, vm.uiState.value.step)

                vm.onOpenAppInfoClicked()
                assertTrue(vm.uiState.value.awaitingReturnFromAppInfo)
                assertEquals(OnboardingEffect.OpenAppInfoSettings, awaitItem())

                vm.onOpenAppInfoFailed()
                assertFalse(vm.uiState.value.awaitingReturnFromAppInfo)
                assertEquals(
                    OnboardingUiText.Resource(
                        R.string.onboarding_status_open_app_info_failed,
                        listOf(AppBrandConfig.DEFAULT_APP_NAME),
                    ),
                    vm.uiState.value.statusAnnouncement,
                )

                // Next foreground resume must NOT auto-launch a role prompt after failed App Info launch
                vm.onForegroundResume()
                expectNoEvents()
                assertEquals(OnboardingStep.APP_INFO_UNLOCK, vm.uiState.value.step)
            }
        }

    private data class Harness(
        val viewModel: OnboardingViewModel,
        val roleController: FakeSmsRoleController,
        val sorter: BackgroundInboxSorter,
    )

    private fun createHarness(
        sdkInt: Int,
        rawPackageSource: Int,
        oemSkin: OemSkin,
        providerQueries: AtomicInteger,
    ): Harness {
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    if (sdkInt < 33) {
                        InstallSourceClassification.preAndroid13(sdkInt)
                    } else {
                        InstallSourceClassification.fromApi33InstallSource(sdkInt, rawPackageSource)
                    }

                override fun detectOemSkin(): OemSkin = oemSkin
            }
        val roleController = FakeSmsRoleController(sdkInt = sdkInt)
        val store = FakeOnboardingStore()
        val guard = TelephonyAccessGuard(store, roleController)
        val counter =
            object : TelephonyInboxCounter {
                override suspend fun countInboxMessagesReadOnly(): Int {
                    check(guard.canReadHistoricalTelephony())
                    providerQueries.incrementAndGet()
                    return 128
                }
            }
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = store,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter = counter,
                ioDispatcher = testDispatcher,
            )
        val vm =
            OnboardingViewModel(
                installSourceDetector = detector,
                smsRoleController = roleController,
                onboardingStateStore = store,
                backgroundInboxSorter = sorter,
                ioDispatcher = testDispatcher,
            )
        return Harness(vm, roleController, sorter)
    }

    private class FakeOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow(OnboardingCompletionState.Incomplete)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override fun completionStateSync(): OnboardingCompletionState = state.value

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            state.value = OnboardingCompletionState.Incomplete
        }
    }

    private class FakeSmsRoleController(
        override val sdkInt: Int,
        var roleHeld: Boolean = false,
        var notificationsGranted: Boolean = false,
    ) : SmsRoleController {
        override val packageName: String = "com.MySMSApp.privatesms"

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = if (sdkInt < 33) true else notificationsGranted

        override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_REQUEST_ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
