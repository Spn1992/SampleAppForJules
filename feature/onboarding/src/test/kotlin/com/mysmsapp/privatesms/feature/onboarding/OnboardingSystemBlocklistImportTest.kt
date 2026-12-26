package com.mysmsapp.privatesms.feature.onboarding

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class OnboardingSystemBlocklistImportTest {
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
    fun `quick setup shows system blocklist card only when role held and importable entries exist`() =
        runTest {
            val importer = FakeSystemBlocklistImporter(available = true, importableCount = 3)
            val vm = createViewModel(systemBlocklistImporter = importer)
            advanceToQuickSetup(vm)

            val blocklistState = vm.uiState.value.systemBlocklistImport
            assertTrue(blocklistState.shouldShowCard)
            assertEquals(3, blocklistState.importableCount)

            val emptyImporter = FakeSystemBlocklistImporter(available = true, importableCount = 0)
            val vmEmpty = createViewModel(systemBlocklistImporter = emptyImporter)
            advanceToQuickSetup(vmEmpty)
            assertFalse(vmEmpty.uiState.value.systemBlocklistImport.shouldShowCard)
        }

    @Test
    fun `one tap import imports numbers and keeps onboarding completable`() =
        runTest {
            val importer = FakeSystemBlocklistImporter(available = true, importableCount = 4)
            val vm = createViewModel(systemBlocklistImporter = importer)
            advanceToQuickSetup(vm)

            vm.onImportSystemBlocklistClicked()

            assertEquals(1, importer.importCalls)
            assertEquals(4, vm.uiState.value.systemBlocklistImport.importedCount)
            assertEquals(0, vm.uiState.value.systemBlocklistImport.importableCount)
            assertTrue(vm.uiState.value.systemBlocklistImport.shouldShowCard)

            vm.onFinishQuickSetupClicked()
            assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
        }

    @Test
    fun `skipping system blocklist import dismisses card without blocking onboarding`() =
        runTest {
            val importer = FakeSystemBlocklistImporter(available = true, importableCount = 2)
            val vm = createViewModel(systemBlocklistImporter = importer)
            advanceToQuickSetup(vm)

            vm.onDismissSystemBlocklistImportClicked()

            assertEquals(0, importer.importCalls)
            assertFalse(vm.uiState.value.systemBlocklistImport.shouldShowCard)

            vm.onFinishQuickSetupClicked()
            assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
        }

    @Test
    fun `quick setup UI renders conditional system blocklist card and triggers import or skip`() {
        var importClicked = false
        var dismissClicked = false
        composeRule.setContent {
            MySmsTheme {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            step = OnboardingStep.QUICK_SETUP,
                            installSource =
                                InstallSourceClassification.fromApi33InstallSource(
                                    sdkInt = 34,
                                    rawPackageSource = 2,
                                ),
                            selectedOemSkin = OemSkin.PIXEL,
                            isSmsRoleHeld = true,
                            systemBlocklistImport =
                                OnboardingSystemBlocklistImportState(
                                    importableCount = 5,
                                ),
                        ),
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                    onImportSystemBlocklistClick = { importClicked = true },
                    onDismissSystemBlocklistImportClick = { dismissClicked = true },
                )
            }
        }

        composeRule
            .onNodeWithTag(OnboardingTestTags.QUICK_SETUP_SYSTEM_BLOCKLIST_CARD)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(OnboardingTestTags.QUICK_SETUP_SYSTEM_BLOCKLIST_IMPORT_BUTTON)
            .performScrollTo()
            .performClick()
        assertTrue(importClicked)

        composeRule
            .onNodeWithTag(OnboardingTestTags.QUICK_SETUP_SYSTEM_BLOCKLIST_SKIP_BUTTON)
            .performScrollTo()
            .performClick()
        assertTrue(dismissClicked)
    }

    private fun advanceToQuickSetup(vm: OnboardingViewModel) {
        vm.onNotificationsPermissionResult(granted = true)
        vm.onSkipContactsClicked()
        vm.onSkipBackupRestoreClicked()
        assertEquals(OnboardingStep.QUICK_SETUP, vm.uiState.value.step)
    }

    private fun createViewModel(systemBlocklistImporter: OnboardingSystemBlocklistImporter): OnboardingViewModel =
        OnboardingViewModel(
            installSourceDetector = FakeInstallSourceDetector(),
            smsRoleController = FakeSmsRoleController(roleHeld = true),
            onboardingStateStore = FakeOnboardingStateStore(),
            backgroundInboxSorter = FakeBackgroundInboxSorter(),
            contactsResolver = FakeContactsResolver(),
            ioDispatcher = testDispatcher,
            systemBlocklistImporter = systemBlocklistImporter,
        )

    private class FakeSystemBlocklistImporter(
        private val available: Boolean,
        private val importableCount: Int,
    ) : OnboardingSystemBlocklistImporter {
        var importCalls: Int = 0

        override suspend fun inspectImportableNumbers(): OnboardingSystemBlocklistStatus =
            OnboardingSystemBlocklistStatus(available = available, importableCount = importableCount)

        override suspend fun importSystemBlockedNumbers(): OnboardingSystemBlocklistImportResult {
            importCalls += 1
            return if (available) {
                OnboardingSystemBlocklistImportResult.Imported(importableCount)
            } else {
                OnboardingSystemBlocklistImportResult.Unavailable
            }
        }
    }

    private class FakeSmsRoleController(
        private val roleHeld: Boolean,
    ) : SmsRoleController {
        override val sdkInt: Int = 34
        override val packageName: String = "com.mysmsapp.privatesms"

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeOnboardingStateStore : OnboardingStateStore {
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

    private class FakeBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)
        override val threads: StateFlow<List<InboxThreadSummary>> = MutableStateFlow(emptyList())

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() = Unit
    }

    private class FakeContactsResolver : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = false

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

        override fun clearCache() = Unit
    }
}
