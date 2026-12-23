package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsRecoveryTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `lost ROLE_SMS pauses sorting, triggers role prompt before App Info, and reuses unlock guide in Settings`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val roleController = FakeRoleController(roleHeld = false)
            val store = FakeCompletedStore()
            val guard = TelephonyAccessGuard(store, roleController)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = store,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter =
                        object : TelephonyInboxCounter {
                            override suspend fun countInboxMessagesReadOnly(): Int = 64
                        },
                    ioDispatcher = dispatcher,
                )
            val detector =
                object : InstallSourceDetector {
                    override fun classifyInstallSource(): InstallSourceClassification =
                        InstallSourceClassification.fromApi33InstallSource(34, 4)

                    override fun detectOemSkin(): OemSkin = OemSkin.SAMSUNG
                }

            val vm =
                SettingsViewModel(
                    context = ApplicationProvider.getApplicationContext(),
                    installSourceDetector = detector,
                    smsRoleController = roleController,
                    backgroundInboxSorter = sorter,
                )

            assertEquals(InboxSortingState.PausedDefaultSmsRoleLost, sorter.sortingState.value)

            vm.effects.test {
                // Restore triggers ROLE_SMS request first
                vm.onRestoreDefaultSmsClicked()
                assertEquals(SettingsEffect.LaunchSmsRoleRequest, awaitItem())

                // Blocked return reveals the reused RestrictedSettingsUnlockChecklistContent
                vm.onSmsRoleRequestResult()
                assertTrue(vm.uiState.value.showRestrictedUnlockGuide)

                // Open App Info -> confirm launch -> return to foreground -> launches final ROLE_SMS request
                vm.onOpenAppInfoClicked()
                assertEquals(SettingsEffect.OpenAppInfoSettings, awaitItem())
                assertFalse(vm.uiState.value.awaitingReturnFromAppInfo)

                vm.onAppInfoSettingsLaunchResult(ActivityLaunchResult.LaunchedPrimary)
                assertTrue(vm.uiState.value.awaitingReturnFromAppInfo)

                vm.onForegroundResume()
                assertEquals(SettingsEffect.LaunchSmsRoleRequest, awaitItem())

                // Grant succeeds -> guide closes & background inbox sorting resumes
                roleController.roleHeld = true
                vm.onSmsRoleRequestResult()
                assertFalse(vm.uiState.value.showRestrictedUnlockGuide)
                assertTrue(vm.uiState.value.isSmsRoleHeld)
                assertEquals(InboxSortingState.UpToDate(categorizedMessages = 64), sorter.sortingState.value)
            }
        }

    @Test
    fun `LostDefaultSmsBanner and SettingsScreen render reused unlock guide cleanly`() {
        val sampleState =
            SettingsUiState(
                isSmsRoleHeld = false,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 4),
                selectedOemSkin = OemSkin.PIXEL,
                showRestrictedUnlockGuide = true,
                hasTriggeredRecoveryRolePrompt = true,
                sortingState = InboxSortingState.PausedDefaultSmsRoleLost,
            )
        var bannerClicked = false

        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Column {
                    LostDefaultSmsBanner(
                        appName = "MySMSApp",
                        onRestoreClick = { bannerClicked = true },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    SettingsScreen(
                        uiState = sampleState,
                        onBackClick = {},
                        onRestoreDefaultSmsClick = {},
                        onOpenAppInfoClick = {},
                        onRetryRolePromptClick = {},
                        onToggleOemGuide = {},
                        onSelectOemSkin = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.LOST_ROLE_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Unlock default SMS access").assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.BANNER_RESTORE_BUTTON).performClick()
        assertTrue(bannerClicked)

        // Save screenshot of Settings recovery + banner
        val outDir = File(System.getProperty("mysms.screenshotsDir") ?: "/tmp/screenshots")
        outDir.mkdirs()
        composeRule.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            if (view.width > 0 && view.height > 0) {
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                FileOutputStream(File(outDir, "settings_lost_role_recovery.png")).use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `settings launch failures show plain-language snackbars without optimistic state`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val vm = createSideloadedRecoveryViewModel(context, UnconfinedTestDispatcher(testScheduler))

            vm.effects.test {
                vm.onRestoreDefaultSmsClicked()
                assertEquals(SettingsEffect.LaunchSmsRoleRequest, awaitItem())

                // App Info failure must not set awaitingReturnFromAppInfo and must emit error snackbar
                vm.onOpenAppInfoClicked()
                assertEquals(SettingsEffect.OpenAppInfoSettings, awaitItem())
                assertFalse(vm.uiState.value.awaitingReturnFromAppInfo)

                vm.onAppInfoSettingsLaunchResult(ActivityLaunchResult.Unavailable)
                assertFalse(vm.uiState.value.awaitingReturnFromAppInfo)
                assertEquals(
                    context.getString(R.string.settings_status_app_info_unavailable),
                    vm.uiState.value.snackbarEvent
                        ?.message,
                )

                // Notification settings failure emits plain-language error snackbar
                vm.onNotificationSettingsLaunchResult(ActivityLaunchResult.SecurityDenied)
                assertEquals(
                    context.getString(R.string.settings_status_notification_settings_unavailable),
                    vm.uiState.value.snackbarEvent
                        ?.message,
                )

                // Contacts App Info emits snackbar only after launch result
                vm.onOpenContactsAppInfoClicked()
                assertEquals(SettingsEffect.OpenContactsAppInfoSettings, awaitItem())
                vm.onContactsAppInfoSettingsLaunchResult(ActivityLaunchResult.Unavailable)
                assertEquals(
                    context.getString(R.string.settings_status_app_info_unavailable),
                    vm.uiState.value.snackbarEvent
                        ?.message,
                )
                vm.onContactsAppInfoSettingsLaunchResult(ActivityLaunchResult.LaunchedPrimary)
                assertEquals(
                    context.getString(R.string.settings_status_opening_app_info_contacts),
                    vm.uiState.value.snackbarEvent
                        ?.message,
                )
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `diagnostics copy emits snackbar only after clipboard result`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val vm = createSideloadedRecoveryViewModel(context, UnconfinedTestDispatcher(testScheduler))

            vm.effects.test {
                vm.onCopyDiagnosticsClicked()
                awaitItem() as SettingsEffect.CopyDiagnosticsReport
                assertEquals(null, vm.uiState.value.snackbarEvent)

                vm.onDiagnosticsCopied(ClipboardCopyResult.Failed)
                assertEquals(
                    context.getString(R.string.settings_status_diagnostics_copy_failed),
                    vm.uiState.value.snackbarEvent
                        ?.message,
                )
                vm.onDiagnosticsCopied(ClipboardCopyResult.Copied)
                assertEquals(
                    context.getString(R.string.settings_status_diagnostics_copied),
                    vm.uiState.value.snackbarEvent
                        ?.message,
                )
            }
        }

    private fun createSideloadedRecoveryViewModel(
        context: Context,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): SettingsViewModel {
        val store = FakeCompletedStore()
        val roleController = FakeRoleController(roleHeld = false)
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = store,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 64
                    },
                ioDispatcher = dispatcher,
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 4)

                override fun detectOemSkin(): OemSkin = OemSkin.SAMSUNG
            }
        return SettingsViewModel(
            context = context,
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
        )
    }

    private class FakeCompletedStore : OnboardingStateStore {
        private val flow = MutableStateFlow(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = flow

        override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }

    private class FakeRoleController(
        var roleHeld: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.MySMSApp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
