package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsNetworkSummaryTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `SettingsViewModel initializes distributionFlavor from BuildConfig OFFLINE_ONLY`() =
        runTest {
            val expectedFlavor =
                if (BuildConfig.OFFLINE_ONLY) {
                    DistributionFlavor.OFFLINE
                } else {
                    DistributionFlavor.STANDARD
                }

            val viewModel = createViewModel(dispatcher = UnconfinedTestDispatcher(testScheduler))

            assertEquals(expectedFlavor, viewModel.uiState.value.distributionFlavor)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `SettingsViewModel honors explicit distributionFlavor override for both flavors`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)

            val offlineViewModel =
                createViewModel(
                    dispatcher = dispatcher,
                    distributionFlavor = DistributionFlavor.OFFLINE,
                )
            val standardViewModel =
                createViewModel(
                    dispatcher = dispatcher,
                    distributionFlavor = DistributionFlavor.STANDARD,
                )

            assertEquals(DistributionFlavor.OFFLINE, offlineViewModel.uiState.value.distributionFlavor)
            assertEquals(DistributionFlavor.STANDARD, standardViewModel.uiState.value.distributionFlavor)
        }

    @Test
    fun `SettingsUiState defaults distributionFlavor to OFFLINE`() {
        val state =
            SettingsUiState(
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            )

        assertEquals(DistributionFlavor.OFFLINE, state.distributionFlavor)
    }

    @Test
    fun `SettingsScreen renders offline-only network summary for OFFLINE flavor`() {
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                distributionFlavor = DistributionFlavor.OFFLINE,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = state,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT)

        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_NETWORK_ACCESS_SUMMARY)
            .assertIsDisplayed()
            .assertTextEquals("Network access: Disabled (offline-only build)")
    }

    @Test
    fun `SettingsScreen renders backup-only network summary for STANDARD flavor`() {
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                distributionFlavor = DistributionFlavor.STANDARD,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = state,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT)

        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_NETWORK_ACCESS_SUMMARY)
            .assertIsDisplayed()
            .assertTextEquals("Network access: Backup only (optional encrypted Google Drive sync)")
    }

    private fun createViewModel(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        distributionFlavor: DistributionFlavor? = null,
    ): SettingsViewModel {
        val roleController = FakeRoleController()
        val onboardingStore = FakeCompletedStore()
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 10
                    },
                ioDispatcher = dispatcher,
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }

        return if (distributionFlavor == null) {
            SettingsViewModel(
                context = ApplicationProvider.getApplicationContext(),
                installSourceDetector = detector,
                smsRoleController = roleController,
                backgroundInboxSorter = sorter,
            )
        } else {
            SettingsViewModel(
                context = ApplicationProvider.getApplicationContext(),
                installSourceDetector = detector,
                smsRoleController = roleController,
                backgroundInboxSorter = sorter,
                distributionFlavor = distributionFlavor,
            )
        }
    }

    private class FakeCompletedStore : OnboardingStateStore {
        private val flow = MutableStateFlow(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = flow

        override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }

    private class FakeRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
