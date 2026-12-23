package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.designsystem.component.UnlockGuideTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
class WaveK1SettingsSnackbarEventsTest {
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

    @Test
    fun `repeated identical actions emit distinct snackbar event IDs and consumption ignores stale IDs`() =
        runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.onCopyDiagnosticsClicked()
            viewModel.onDiagnosticsCopied(ClipboardCopyResult.Copied)
            val firstEvent = viewModel.uiState.value.snackbarEvent
            assertNotNull(firstEvent)
            assertEquals("Privacy-safe diagnostics copied to clipboard.", firstEvent?.message)

            viewModel.onCopyDiagnosticsClicked()
            viewModel.onDiagnosticsCopied(ClipboardCopyResult.Copied)
            val secondEvent = viewModel.uiState.value.snackbarEvent
            assertNotNull(secondEvent)
            assertEquals(firstEvent?.message, secondEvent?.message)
            assertNotEquals("Repeated identical actions must emit a fresh event ID", firstEvent?.id, secondEvent?.id)
            assertTrue(secondEvent!!.id > firstEvent!!.id)

            // Consuming a stale ID must not clear the newer event
            viewModel.onSnackbarEventConsumed(firstEvent.id)
            assertEquals(secondEvent, viewModel.uiState.value.snackbarEvent)

            // Consuming the active ID clears the event
            viewModel.onSnackbarEventConsumed(secondEvent.id)
            assertNull(viewModel.uiState.value.snackbarEvent)
        }

    @Test
    fun `unrelated preference actions never overwrite or populate restrictedUnlockStatusMessage`() =
        runTest {
            val roleController = FakeRoleController(roleHeld = false)
            val viewModel =
                createViewModel(
                    roleController = roleController,
                    installSource = InstallSourceClassification.fromApi33InstallSource(34, 4),
                )
            advanceUntilIdle()

            // Trigger guarded SMS role recovery so the Restricted Settings unlock guide is shown
            viewModel.onRestoreDefaultSmsClicked()
            viewModel.onSmsRoleRequestResult()

            assertTrue(viewModel.uiState.value.showRestrictedUnlockGuide)
            val unlockMessage = viewModel.uiState.value.restrictedUnlockStatusMessage
            assertNotNull(unlockMessage)
            assertTrue(unlockMessage!!.contains("restricted settings", ignoreCase = true))

            // Perform unrelated preference updates
            viewModel.onToggleSmsDeliveryReports(true)
            assertEquals(
                "SMS delivery reports enabled.",
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
            assertEquals(unlockMessage, viewModel.uiState.value.restrictedUnlockStatusMessage)

            viewModel.onSelectChatFontSize(ChatFontSizeOption.LARGE)
            assertEquals(
                "Chat text size set to Large.",
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
            assertEquals(unlockMessage, viewModel.uiState.value.restrictedUnlockStatusMessage)

            viewModel.onCopyDiagnosticsClicked()
            viewModel.onDiagnosticsCopied(ClipboardCopyResult.Copied)
            assertEquals(
                "Privacy-safe diagnostics copied to clipboard.",
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
            assertEquals(unlockMessage, viewModel.uiState.value.restrictedUnlockStatusMessage)

            // Restoring default SMS role clears restrictedUnlockStatusMessage
            roleController.roleHeld = true
            viewModel.onSmsRoleRequestResult()
            assertFalse(viewModel.uiState.value.showRestrictedUnlockGuide)
            assertNull(viewModel.uiState.value.restrictedUnlockStatusMessage)
        }

    @Test
    fun `repeated identical actions re-trigger and display confirmation snackbar in SettingsScreen`() {
        val viewModel = createViewModel()
        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            MySmsTheme {
                SettingsScreen(
                    uiState = uiState,
                    onBackClick = null,
                    onRestoreDefaultSmsClick = viewModel::onRestoreDefaultSmsClicked,
                    onOpenAppInfoClick = viewModel::onOpenAppInfoClicked,
                    onRetryRolePromptClick = viewModel::onManualRetryRoleClicked,
                    onToggleOemGuide = viewModel::onToggleOemGuide,
                    onSelectOemSkin = viewModel::onSelectOemSkin,
                    onSnackbarEventConsumed = viewModel::onSnackbarEventConsumed,
                )
            }
        }
        composeRule.waitForIdle()

        // First trigger
        composeRule.runOnIdle {
            viewModel.onCopyDiagnosticsClicked()
            viewModel.onDiagnosticsCopied(ClipboardCopyResult.Copied)
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Privacy-safe diagnostics copied to clipboard.")
            .assertIsDisplayed()

        // Advance past SnackbarDuration.Short (4000ms) so the snackbar auto-dismisses and consumes the event
        composeRule.mainClock.advanceTimeBy(5_000L)
        composeRule.waitForIdle()
        assertNull(viewModel.uiState.value.snackbarEvent)
        assertTrue(
            composeRule
                .onAllNodesWithText("Privacy-safe diagnostics copied to clipboard.")
                .fetchSemanticsNodes()
                .isEmpty(),
        )

        // Second identical trigger must show the confirmation snackbar again
        composeRule.runOnIdle {
            viewModel.onCopyDiagnosticsClicked()
            viewModel.onDiagnosticsCopied(ClipboardCopyResult.Copied)
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Privacy-safe diagnostics copied to clipboard.")
            .assertIsDisplayed()
    }

    @Test
    fun `navigating to a nested screen and returning does not replay previously shown snackbar`() {
        val viewModel = createViewModel()
        var isOnNestedScreen by mutableStateOf(false)

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            MySmsTheme {
                if (isOnNestedScreen) {
                    Text(text = "Nested Vault Screen")
                } else {
                    SettingsScreen(
                        uiState = uiState,
                        onBackClick = null,
                        onRestoreDefaultSmsClick = viewModel::onRestoreDefaultSmsClicked,
                        onOpenAppInfoClick = viewModel::onOpenAppInfoClicked,
                        onRetryRolePromptClick = viewModel::onManualRetryRoleClicked,
                        onToggleOemGuide = viewModel::onToggleOemGuide,
                        onSelectOemSkin = viewModel::onSelectOemSkin,
                        onSnackbarEventConsumed = viewModel::onSnackbarEventConsumed,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Trigger snackbar on Settings
        composeRule.runOnIdle {
            viewModel.onCopyDiagnosticsClicked()
            viewModel.onDiagnosticsCopied(ClipboardCopyResult.Copied)
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Privacy-safe diagnostics copied to clipboard.")
            .assertIsDisplayed()

        // Navigate away to a nested screen while the snackbar is still displayed
        composeRule.runOnIdle { isOnNestedScreen = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Nested Vault Screen").assertIsDisplayed()
        assertNull(
            "Leaving SettingsScreen must consume the active snackbar event",
            viewModel.uiState.value.snackbarEvent,
        )

        // Return to Settings and verify the stale snackbar is NOT replayed
        composeRule.runOnIdle { isOnNestedScreen = false }
        composeRule.waitForIdle()
        assertTrue(
            "Returning from a nested screen must not replay stale snackbar messages",
            composeRule
                .onAllNodesWithText("Privacy-safe diagnostics copied to clipboard.")
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun `unrelated preference snackbar messages do not leak into Restricted Settings unlock card`() {
        val roleController = FakeRoleController(roleHeld = false)
        val viewModel =
            createViewModel(
                roleController = roleController,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 4),
            )
        viewModel.onRestoreDefaultSmsClicked()
        viewModel.onSmsRoleRequestResult()

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            MySmsTheme {
                SettingsScreen(
                    uiState = uiState,
                    onBackClick = null,
                    onRestoreDefaultSmsClick = viewModel::onRestoreDefaultSmsClicked,
                    onOpenAppInfoClick = viewModel::onOpenAppInfoClicked,
                    onRetryRolePromptClick = viewModel::onManualRetryRoleClicked,
                    onToggleOemGuide = viewModel::onToggleOemGuide,
                    onSelectOemSkin = viewModel::onSelectOemSkin,
                    onSnackbarEventConsumed = viewModel::onSnackbarEventConsumed,
                )
            }
        }
        composeRule.waitForIdle()

        // Restricted Settings unlock card banner displays the unlock-specific status
        composeRule
            .onNodeWithTag(UnlockGuideTestTags.STATUS_BANNER)
            .performScrollTo()
            .assertIsDisplayed()
            .onChild()
            .assertTextContains("restricted settings", substring = true, ignoreCase = true)

        // Trigger an unrelated preference toggle
        composeRule.runOnIdle { viewModel.onToggleSmsDeliveryReports(true) }
        composeRule.waitForIdle()

        // Snackbar displays the preference feedback
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_STATUS_ANNOUNCEMENT)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("SMS delivery reports enabled.")
            .assertIsDisplayed()

        // Restricted Settings unlock card banner remains isolated to the restricted-settings status
        composeRule
            .onNodeWithTag(UnlockGuideTestTags.STATUS_BANNER)
            .performScrollTo()
            .assertIsDisplayed()
            .onChild()
            .assertTextContains("restricted settings", substring = true, ignoreCase = true)
        assertEquals(
            "SMS delivery reports enabled. must appear only in the snackbar, never in the unlock card",
            1,
            composeRule
                .onAllNodesWithText("SMS delivery reports enabled.")
                .fetchSemanticsNodes()
                .size,
        )
    }

    private fun createViewModel(
        roleController: FakeRoleController = FakeRoleController(roleHeld = true),
        installSource: InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2),
    ): SettingsViewModel {
        val onboardingStore =
            object : OnboardingStateStore {
                private val flow = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)
                override val completionState: StateFlow<OnboardingCompletionState> = flow

                override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 12
                    },
                ioDispatcher = UnconfinedTestDispatcher(),
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification = installSource

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
        )
    }

    private class FakeRoleController(
        var roleHeld: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("android.app.role.action.REQUEST_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
