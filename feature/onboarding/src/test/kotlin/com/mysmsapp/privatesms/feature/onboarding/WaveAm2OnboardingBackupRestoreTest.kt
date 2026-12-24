package com.mysmsapp.privatesms.feature.onboarding

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAm2OnboardingBackupRestoreTest {
    private val testDispatcher = UnconfinedTestDispatcher()

    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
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
    fun `primary restore CTA emits OpenBackupRestore without completing onboarding or starting inbox sort`() =
        runTest {
            val store = FakeOnboardingStore()
            val sorter = FakeInboxSorter()
            val vm =
                OnboardingViewModel(
                    installSourceDetector = FakeInstallSourceDetector(),
                    smsRoleController = FakeRoleController(roleHeld = true, notifGranted = true),
                    onboardingStateStore = store,
                    backgroundInboxSorter = sorter,
                    ioDispatcher = testDispatcher,
                )

            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)
            assertEquals(
                OnboardingUiText.Resource(R.string.onboarding_step_optional_label_format, listOf(3, 4)),
                vm.uiState.value.stepLabel,
            )
            assertFalse(store.isOnboardingCompletedSync())
            assertEquals(0, sorter.startSortCount)

            vm.effects.test {
                vm.onPrimaryBackupRestoreActionClicked()
                assertEquals(OnboardingEffect.OpenBackupRestore, awaitItem())
            }

            // Still incomplete and inbox sorter still idle until restore finishes or user skips
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)
            assertFalse(store.isOnboardingCompletedSync())
            assertEquals(0, sorter.startSortCount)

            // Foreground resume while on BACKUP_RESTORE stays on BACKUP_RESTORE
            vm.onForegroundResume()
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)

            // Completing restore advances to optional QUICK_SETUP before completing onboarding
            vm.onBackupRestoreCompleted()
            assertEquals(OnboardingStep.QUICK_SETUP, vm.uiState.value.step)
            assertFalse(store.isOnboardingCompletedSync())
            assertEquals(0, sorter.startSortCount)

            // Finishing quick setup finalizes onboarding and starts inbox sorting
            vm.effects.test {
                vm.onFinishQuickSetupClicked()
                assertEquals(OnboardingEffect.NavigateToInbox, awaitItem())
            }
            assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
            assertTrue(store.isOnboardingCompletedSync())
            assertEquals(1, sorter.startSortCount)
        }

    @Test
    fun `skipping backup restore advances to quick setup and skipping quick setup opens inbox`() =
        runTest {
            val store = FakeOnboardingStore()
            val sorter = FakeInboxSorter()
            val vm =
                OnboardingViewModel(
                    installSourceDetector = FakeInstallSourceDetector(),
                    smsRoleController = FakeRoleController(roleHeld = true, notifGranted = true),
                    onboardingStateStore = store,
                    backgroundInboxSorter = sorter,
                    ioDispatcher = testDispatcher,
                )

            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)

            vm.onSkipBackupRestoreClicked()
            assertEquals(OnboardingStep.QUICK_SETUP, vm.uiState.value.step)
            assertFalse(store.isOnboardingCompletedSync())
            assertEquals(0, sorter.startSortCount)

            vm.effects.test {
                vm.onSkipQuickSetupClicked()
                assertEquals(OnboardingEffect.NavigateToInbox, awaitItem())
            }
            assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
            assertTrue(store.isOnboardingCompletedSync())
            assertEquals(1, sorter.startSortCount)
        }

    @Test
    fun `backupRestoreStep_offlineHidesGoogleDriveCopy_andWiresPrimaryAndSkipButtons`() {
        var restoreClicked = 0
        var skipClicked = 0
        var backClicked = 0
        val source = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)

        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            step = OnboardingStep.BACKUP_RESTORE,
                            installSource = source,
                            cloudBackupEnabled = false,
                        ),
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                    onPrimaryBackupRestoreClick = { restoreClicked++ },
                    onSkipBackupRestoreClick = { skipClicked++ },
                    onBackFromBackupRestoreClick = { backClicked++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Step 4 of 5 · Optional").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Go back").assertIsDisplayed()
        composeRule.onNodeWithText("Encrypted app backups").assertIsDisplayed()
        composeRule.onNodeWithText("SMS Backup & Restore imports").assertIsDisplayed()
        composeRule.onNodeWithText(".psmsbak", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText(".xml", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Google Drive encrypted restore").assertDoesNotExist()
        composeRule.onNodeWithTag(OnboardingTestTags.BACKUP_RESTORE_PRIMARY_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OnboardingTestTags.BACKUP_RESTORE_SKIP_BUTTON).assertIsDisplayed()

        val primaryHeight =
            composeRule.onNodeWithTag(OnboardingTestTags.BACKUP_RESTORE_PRIMARY_BUTTON).getUnclippedBoundsInRoot().height
        val skipHeight =
            composeRule.onNodeWithTag(OnboardingTestTags.BACKUP_RESTORE_SKIP_BUTTON).getUnclippedBoundsInRoot().height
        assertTrue("Primary CTA height ($primaryHeight) must be >= 48.dp", primaryHeight >= 47.5.dp)
        assertTrue("Skip CTA height ($skipHeight) must be >= 48.dp", skipHeight >= 47.5.dp)

        saveDecorScreenshot("/tmp/onboarding_backup_restore_offline.png")

        composeRule.onNodeWithTag(OnboardingTestTags.BACKUP_RESTORE_PRIMARY_BUTTON).performClick()
        composeRule.onNodeWithTag(OnboardingTestTags.BACKUP_RESTORE_SKIP_BUTTON).performClick()
        composeRule.onNodeWithContentDescription("Go back").performClick()
        assertEquals(1, restoreClicked)
        assertEquals(1, skipClicked)
        assertEquals(1, backClicked)
    }

    @Test
    fun `backupRestoreStep_standardFlavorShowsGoogleDriveCopy`() {
        val source = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)

        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            step = OnboardingStep.BACKUP_RESTORE,
                            installSource = source,
                            cloudBackupEnabled = true,
                        ),
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Step 4 of 5 · Optional").assertIsDisplayed()
        composeRule.onNodeWithText("Encrypted app backups").assertIsDisplayed()
        composeRule.onNodeWithText("SMS Backup & Restore imports").assertIsDisplayed()
        composeRule.onNodeWithText("Google Drive encrypted restore").assertIsDisplayed()

        saveDecorScreenshot("/tmp/onboarding_backup_restore_standard.png")
    }

    @Test
    fun `backupRestoreStep_usesCustomAppNameInEncryptedBackupBody`() {
        val source = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            appName = "VaultSMS",
                            step = OnboardingStep.BACKUP_RESTORE,
                            installSource = source,
                            cloudBackupEnabled = false,
                        ),
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(
                "Restore a password-protected backup created by VaultSMS, including messages, vault items, and reminders.",
            ).assertIsDisplayed()
        composeRule.onNodeWithText("MySMSApp", substring = true).assertDoesNotExist()
    }

    @Test
    fun `notificationsStep_whenRuntimePromptNotRequired_showsContinueInsteadOfFinishSetup`() {
        val source = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)
        var primaryClicks = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            step = OnboardingStep.NOTIFICATIONS,
                            installSource = source,
                            requiresRuntimeNotificationPrompt = false,
                        ),
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = { primaryClicks++ },
                    onSkipNotificationsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Continue").assertIsDisplayed()
        composeRule.onNodeWithText("Finish setup & sort inbox").assertDoesNotExist()
        composeRule.onNodeWithTag(OnboardingTestTags.NOTIFICATIONS_PRIMARY_BUTTON).performClick()
        assertEquals(1, primaryClicks)
    }

    @Test
    fun `completedStep_showsHandoffStatusWithPoliteLiveRegion_andHidesPriorStepControls`() {
        val source = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)

        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            step = OnboardingStep.COMPLETED,
                            installSource = source,
                        ),
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OnboardingTestTags.NOTIFICATIONS_PRIMARY_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OnboardingTestTags.NOTIFICATIONS_SKIP_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OnboardingTestTags.BACKUP_RESTORE_PRIMARY_BUTTON).assertDoesNotExist()
        composeRule
            .onNodeWithTag(OnboardingTestTags.COMPLETED_STATUS)
            .assertIsDisplayed()
            .assertTextContains("Setup complete. Organizing your inbox offline.")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag(OnboardingTestTags.COMPLETED_PROGRESS_INDICATOR, useUnmergedTree = true)
            .assertIsDisplayed()

        saveDecorScreenshot("/tmp/onboarding_completed_handoff.png")
    }

    @Test
    fun `completedStep_prefersCustomStatusAnnouncementWhenPresent`() {
        val source = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            step = OnboardingStep.COMPLETED,
                            installSource = source,
                            statusAnnouncement = OnboardingUiText.Plain("Opening your private inbox now."),
                        ),
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OnboardingTestTags.COMPLETED_STATUS)
            .assertIsDisplayed()
            .assertTextContains("Opening your private inbox now.")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun saveDecorScreenshot(path: String) {
        val outFile = File(path)
        outFile.parentFile?.mkdirs()
        composeRule.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            if (view.width > 0 && view.height > 0) {
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                view.draw(canvas)
                FileOutputStream(outFile).use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
    }

    private class FakeOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Incomplete)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override fun isOnboardingCompletedSync(): Boolean = state.value == OnboardingCompletionState.Completed

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            state.value = OnboardingCompletionState.Incomplete
        }
    }

    private class FakeInstallSourceDetector : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification =
            InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)

        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
    }

    private class FakeRoleController(
        var roleHeld: Boolean = true,
        var notifGranted: Boolean = true,
        override val sdkInt: Int = 34,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = notifGranted

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)
        override val threads: StateFlow<List<InboxThreadSummary>> = MutableStateFlow(emptyList())
        var startSortCount = 0

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() {
            startSortCount++
        }

        override fun refreshInboxIfAuthorized() = Unit
    }
}
