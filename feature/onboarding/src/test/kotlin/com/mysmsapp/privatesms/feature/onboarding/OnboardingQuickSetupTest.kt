package com.mysmsapp.privatesms.feature.onboarding

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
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
class OnboardingQuickSetupTest {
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
    fun `back from quick setup returns to backup restore without losing prior permission state`() =
        runTest {
            val contacts = FakeContactsResolver(permissionGranted = false)
            val vm = createViewModel(contactsResolver = contacts)

            vm.onNotificationsPermissionResult(granted = true)
            assertEquals(OnboardingStep.CONTACTS, vm.uiState.value.step)
            contacts.permissionGranted = true
            vm.onContactsPermissionResult(granted = true)
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)

            vm.onSkipBackupRestoreClicked()
            assertEquals(OnboardingStep.QUICK_SETUP, vm.uiState.value.step)

            vm.onForegroundResume()
            assertEquals(OnboardingStep.QUICK_SETUP, vm.uiState.value.step)

            vm.onBackFromQuickSetupClicked()
            val state = vm.uiState.value
            assertEquals(OnboardingStep.BACKUP_RESTORE, state.step)
            assertTrue(state.isSmsRoleHeld)
            assertTrue(state.isNotificationsGranted)
            assertTrue(state.isContactsGranted)
        }

    @Test
    fun `quick setup buffers preferences until finish and keeps OTP auto-delete OFF by default`() =
        runTest {
            val quickSetupStore = RecordingQuickSetupPreferencesStore()
            val onboardingStore = FakeOnboardingStore()
            val vm = createViewModel(onboardingStore = onboardingStore, quickSetupStore = quickSetupStore)

            val defaults = vm.uiState.value.quickSetup
            assertEquals(ThemePreference.SYSTEM, defaults.themePreference)
            assertEquals(InboxFilterTab.ALL_MESSAGES, defaults.defaultInboxTab)
            assertEquals(OtpRetentionWindow.OFF, defaults.otpRetentionWindow)
            assertFalse(defaults.hideNotificationPreviews)
            assertFalse(defaults.wholeAppFlagSecureEnabled)
            assertFalse(defaults.hidePassbookBalances)
            assertFalse(vm.uiState.value.hasUnsavedQuickSetupChanges)

            vm.onSkipNotificationsClicked()
            vm.onBackupRestoreCompleted()
            assertEquals(OnboardingStep.QUICK_SETUP, vm.uiState.value.step)

            vm.onSelectThemePreference(ThemePreference.AMOLED)
            vm.onSelectDefaultInboxTab(InboxFilterTab.PERSONAL)
            vm.onSelectOtpRetentionWindow(OtpRetentionWindow.DAYS_7)
            vm.onToggleHideNotificationPreviews(true)
            vm.onToggleWholeAppFlagSecure(true)
            vm.onToggleHidePassbookBalances(true)

            val buffered = vm.uiState.value.quickSetup
            assertEquals(ThemePreference.AMOLED, buffered.themePreference)
            assertEquals(InboxFilterTab.PERSONAL, buffered.defaultInboxTab)
            assertEquals(OtpRetentionWindow.DAYS_7, buffered.otpRetentionWindow)
            assertTrue(buffered.hideNotificationPreviews)
            assertTrue(buffered.wholeAppFlagSecureEnabled)
            assertTrue(buffered.hidePassbookBalances)
            assertTrue(vm.uiState.value.hasUnsavedQuickSetupChanges)

            assertEquals(0, quickSetupStore.writeCount)
            assertEquals(OnboardingQuickSetupPreferences(), quickSetupStore.currentPreferences)

            vm.effects.test {
                vm.onFinishQuickSetupClicked()
                assertEquals(OnboardingEffect.NavigateToInbox, awaitItem())
            }
            assertTrue(onboardingStore.isOnboardingCompletedSync())
            assertFalse(vm.uiState.value.hasUnsavedQuickSetupChanges)
            assertEquals(6, quickSetupStore.writeCount)

            val saved = quickSetupStore.currentPreferences
            assertEquals(ThemePreference.AMOLED, saved.themePreference)
            assertEquals(InboxFilterTab.PERSONAL, saved.defaultInboxTab)
            assertEquals(OtpRetentionWindow.DAYS_7, saved.otpRetentionWindow)
            assertTrue(saved.hideNotificationPreviews)
            assertTrue(saved.wholeAppFlagSecureEnabled)
            assertTrue(saved.hidePassbookBalances)
        }

    @Test
    fun `skip quick setup discards buffered edits without writing to store`() =
        runTest {
            val baseline =
                OnboardingQuickSetupPreferences(
                    themePreference = ThemePreference.DARK,
                    defaultInboxTab = InboxFilterTab.TRANSACTIONS,
                    otpRetentionWindow = OtpRetentionWindow.OFF,
                    hideNotificationPreviews = false,
                    wholeAppFlagSecureEnabled = false,
                    hidePassbookBalances = true,
                )
            val quickSetupStore = RecordingQuickSetupPreferencesStore(initialPreferences = baseline)
            val onboardingStore = FakeOnboardingStore()
            val vm = createViewModel(onboardingStore = onboardingStore, quickSetupStore = quickSetupStore)

            vm.onSkipNotificationsClicked()
            vm.onSkipBackupRestoreClicked()
            assertEquals(OnboardingStep.QUICK_SETUP, vm.uiState.value.step)
            assertEquals(baseline, vm.uiState.value.quickSetup)
            assertFalse(vm.uiState.value.hasUnsavedQuickSetupChanges)

            vm.onSelectThemePreference(ThemePreference.AMOLED)
            vm.onSelectDefaultInboxTab(InboxFilterTab.PERSONAL)
            vm.onSelectOtpRetentionWindow(OtpRetentionWindow.DAYS_7)
            vm.onToggleHideNotificationPreviews(true)
            vm.onToggleWholeAppFlagSecure(true)
            vm.onToggleHidePassbookBalances(false)
            assertTrue(vm.uiState.value.hasUnsavedQuickSetupChanges)
            assertEquals(0, quickSetupStore.writeCount)

            vm.effects.test {
                vm.onSkipQuickSetupClicked()
                assertEquals(OnboardingEffect.NavigateToInbox, awaitItem())
            }

            assertTrue(onboardingStore.isOnboardingCompletedSync())
            assertEquals(0, quickSetupStore.writeCount)
            assertEquals(baseline, quickSetupStore.currentPreferences)
            assertEquals(baseline, vm.uiState.value.quickSetup)
            assertFalse(vm.uiState.value.hasUnsavedQuickSetupChanges)
        }

    @Test
    fun `backup restored preferences populate quick setup before edits without overwriting active edits`() =
        runTest {
            val quickSetupStore = RecordingQuickSetupPreferencesStore()
            val vm = createViewModel(quickSetupStore = quickSetupStore)

            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)

            val restored =
                OnboardingQuickSetupPreferences(
                    themePreference = ThemePreference.DARK,
                    defaultInboxTab = InboxFilterTab.PERSONAL,
                    otpRetentionWindow = OtpRetentionWindow.DAYS_3,
                    hideNotificationPreviews = true,
                    wholeAppFlagSecureEnabled = false,
                    hidePassbookBalances = true,
                )
            quickSetupStore.emitExternalUpdate(restored)

            vm.onBackupRestoreCompleted()
            assertEquals(OnboardingStep.QUICK_SETUP, vm.uiState.value.step)
            assertEquals(restored, vm.uiState.value.quickSetup)
            assertEquals(restored, vm.uiState.value.quickSetupBaseline)
            assertFalse(vm.uiState.value.hasUnsavedQuickSetupChanges)

            vm.onSelectThemePreference(ThemePreference.AMOLED)
            assertTrue(vm.uiState.value.hasUnsavedQuickSetupChanges)

            val externalUpdate = restored.copy(wholeAppFlagSecureEnabled = true)
            quickSetupStore.emitExternalUpdate(externalUpdate)

            assertEquals(ThemePreference.AMOLED, vm.uiState.value.quickSetup.themePreference)
            assertFalse(vm.uiState.value.quickSetup.wholeAppFlagSecureEnabled)
            assertEquals(externalUpdate, vm.uiState.value.quickSetupBaseline)
            assertTrue(vm.uiState.value.hasUnsavedQuickSetupChanges)
        }

    @Test
    fun `skip to inbox from backup restore exits directly without entering quick setup`() =
        runTest {
            val onboardingStore = FakeOnboardingStore()
            val quickSetupStore = InMemoryOnboardingQuickSetupPreferencesStore()
            val vm = createViewModel(onboardingStore = onboardingStore, quickSetupStore = quickSetupStore)

            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)

            vm.effects.test {
                vm.onSkipToInboxClicked()
                assertEquals(OnboardingEffect.NavigateToInbox, awaitItem())
            }
            assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
            assertTrue(onboardingStore.isOnboardingCompletedSync())
            assertEquals(OtpRetentionWindow.OFF, quickSetupStore.currentPreferences.otpRetentionWindow)
        }

    @Test
    fun `quick setup screen renders safe defaults, 48dp touch targets, and interactive controls`() {
        val stateHolder =
            mutableStateOf(
                OnboardingUiState(
                    step = OnboardingStep.QUICK_SETUP,
                    installSource = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2),
                    isSmsRoleHeld = true,
                    statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_optional_quick_setup),
                ),
            )
        var finishClicks = 0
        var skipClicks = 0
        var backClicks = 0

        setQuickSetupContent(
            uiStateProvider = { stateHolder.value },
            onUpdateState = { stateHolder.value = it },
            onFinish = { finishClicks++ },
            onSkip = { skipClicks++ },
            onBack = { backClicks++ },
        )

        composeRule.onNodeWithText("Step 5 of 5 · Optional").assertIsDisplayed()
        composeRule.onNodeWithText("Quick setup").assertIsDisplayed()
        composeRule
            .onNodeWithTag(OnboardingTestTags.QUICK_SETUP_STATUS)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag(OnboardingTestTags.quickSetupThemeOption(ThemePreference.SYSTEM)).assertIsSelected()
        composeRule
            .onNodeWithTag(OnboardingTestTags.quickSetupOtpRetentionOption(OtpRetentionWindow.OFF))
            .performScrollTo()
            .assertIsSelected()

        val finishHeight = composeRule.onNodeWithTag(OnboardingTestTags.QUICK_SETUP_FINISH_BUTTON).getUnclippedBoundsInRoot().height
        val skipHeight = composeRule.onNodeWithTag(OnboardingTestTags.QUICK_SETUP_SKIP_BUTTON).getUnclippedBoundsInRoot().height
        assertTrue("Finish CTA height ($finishHeight) must be >= 48.dp", finishHeight >= 47.5.dp)
        assertTrue("Skip CTA height ($skipHeight) must be >= 48.dp", skipHeight >= 47.5.dp)

        composeRule.onNodeWithTag(OnboardingTestTags.quickSetupThemeOption(ThemePreference.AMOLED)).performScrollTo().performClick()
        composeRule.onNodeWithTag(OnboardingTestTags.quickSetupDefaultTabOption(InboxFilterTab.PERSONAL)).performScrollTo().performClick()
        composeRule
            .onNodeWithTag(
                OnboardingTestTags.quickSetupOtpRetentionOption(OtpRetentionWindow.DAYS_3),
            ).performScrollTo()
            .performClick()
        toggleAndAssertSwitch(OnboardingTestTags.QUICK_SETUP_HIDE_NOTIFICATIONS_SWITCH)
        toggleAndAssertSwitch(OnboardingTestTags.QUICK_SETUP_FLAG_SECURE_SWITCH)
        toggleAndAssertSwitch(OnboardingTestTags.QUICK_SETUP_HIDE_PASSBOOK_BALANCES_SWITCH)

        composeRule.onNodeWithTag(OnboardingTestTags.QUICK_SETUP_FINISH_BUTTON).performClick()
        composeRule.onNodeWithTag(OnboardingTestTags.QUICK_SETUP_SKIP_BUTTON).performClick()
        composeRule.onNodeWithContentDescription("Go back").performClick()
        assertEquals(1, finishClicks)
        assertEquals(1, skipClicks)
        assertEquals(1, backClicks)
    }

    @Test
    fun `quick setup CTAs reflect unsaved edits and revert when back to baseline`() {
        val stateHolder =
            mutableStateOf(
                OnboardingUiState(
                    step = OnboardingStep.QUICK_SETUP,
                    installSource = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2),
                    isSmsRoleHeld = true,
                    statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_optional_quick_setup),
                ),
            )

        setQuickSetupContent(
            uiStateProvider = { stateHolder.value },
            onUpdateState = { stateHolder.value = it },
            onFinish = {},
            onSkip = {},
            onBack = {},
        )

        composeRule.onNodeWithText("Finish setup").assertIsDisplayed()
        composeRule.onNodeWithText("Skip for now").assertIsDisplayed()

        composeRule
            .onNodeWithTag(OnboardingTestTags.quickSetupThemeOption(ThemePreference.AMOLED))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Save and finish").assertIsDisplayed()
        composeRule.onNodeWithText("Skip without saving").assertIsDisplayed()
        composeRule.onNodeWithTag(OnboardingTestTags.QUICK_SETUP_FINISH_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OnboardingTestTags.QUICK_SETUP_SKIP_BUTTON).assertIsDisplayed()

        composeRule
            .onNodeWithTag(OnboardingTestTags.quickSetupThemeOption(ThemePreference.SYSTEM))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Finish setup").assertIsDisplayed()
        composeRule.onNodeWithText("Skip for now").assertIsDisplayed()
    }

    @Test
    fun `promotions retention defaults OFF, saves on finish, and rolls back on skip`() =
        runTest {
            val skipStore = RecordingQuickSetupPreferencesStore()
            val skipVm = createViewModel(quickSetupStore = skipStore)
            assertEquals(FolderRetentionWindow.OFF, skipVm.uiState.value.quickSetup.promotionsRetentionWindow)

            skipVm.onSelectPromotionsRetentionWindow(FolderRetentionWindow.DAYS_30)
            assertTrue(skipVm.uiState.value.hasUnsavedQuickSetupChanges)
            assertEquals(0, skipStore.writeCount)

            skipVm.onSkipQuickSetupClicked()
            assertEquals(0, skipStore.writeCount)
            assertEquals(FolderRetentionWindow.OFF, skipStore.currentPreferences.promotionsRetentionWindow)
            assertEquals(FolderRetentionWindow.OFF, skipVm.uiState.value.quickSetup.promotionsRetentionWindow)

            val saveStore = RecordingQuickSetupPreferencesStore()
            val saveVm = createViewModel(quickSetupStore = saveStore)
            saveVm.onSelectPromotionsRetentionWindow(FolderRetentionWindow.DAYS_30)
            saveVm.onFinishQuickSetupClicked()
            assertEquals(1, saveStore.writeCount)
            assertEquals(FolderRetentionWindow.DAYS_30, saveStore.currentPreferences.promotionsRetentionWindow)
            assertFalse(saveVm.uiState.value.hasUnsavedQuickSetupChanges)
        }

    @Test
    fun `promotions retention card renders below OTP card with TalkBack group semantics and reflow`() {
        val stateHolder =
            mutableStateOf(
                OnboardingUiState(
                    step = OnboardingStep.QUICK_SETUP,
                    installSource = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2),
                    isSmsRoleHeld = true,
                ),
            )
        setQuickSetupContent(
            uiStateProvider = { stateHolder.value },
            onUpdateState = { stateHolder.value = it },
            onFinish = {},
            onSkip = {},
            onBack = {},
        )

        val promoCardBounds =
            composeRule
                .onNodeWithTag(OnboardingTestTags.QUICK_SETUP_PROMOTIONS_RETENTION_CARD)
                .performScrollTo()
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val otpCardTop = composeRule.onNodeWithTag(OnboardingTestTags.QUICK_SETUP_OTP_RETENTION_CARD).getUnclippedBoundsInRoot().top
        assertTrue("Promotions card must appear below OTP card", promoCardBounds.top > otpCardTop)
        composeRule
            .onNodeWithContentDescription("Promotions auto-delete window options")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        val offOption = composeRule.onNodeWithTag(OnboardingTestTags.quickSetupPromotionsRetentionOption(FolderRetentionWindow.OFF))
        offOption
            .performScrollTo()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))

        FolderRetentionWindow.entries.forEach { window ->
            val bounds =
                composeRule
                    .onNodeWithTag(OnboardingTestTags.quickSetupPromotionsRetentionOption(window))
                    .performScrollTo()
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            assertTrue("Option $window must stay within card width", bounds.right <= promoCardBounds.right)
        }

        composeRule
            .onNodeWithTag(OnboardingTestTags.quickSetupPromotionsRetentionOption(FolderRetentionWindow.DAYS_30))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(OnboardingTestTags.quickSetupPromotionsRetentionOption(FolderRetentionWindow.DAYS_30))
            .assertIsSelected()
        composeRule.onNodeWithText("Save and finish").assertIsDisplayed()
        composeRule.onNodeWithText("Skip without saving").assertIsDisplayed()
    }

    private fun toggleAndAssertSwitch(tag: String) {
        composeRule
            .onNodeWithTag(tag)
            .performScrollTo()
            .assertIsOff()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(tag).assertIsOn()
    }

    private fun setQuickSetupContent(
        uiStateProvider: () -> OnboardingUiState,
        onUpdateState: (OnboardingUiState) -> Unit,
        onFinish: () -> Unit,
        onSkip: () -> Unit,
        onBack: () -> Unit,
    ) {
        composeRule.setContent {
            val uiState = uiStateProvider()
            MySmsTheme(themePreference = uiState.quickSetup.themePreference) {
                OnboardingScreen(
                    uiState = uiState,
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                    onFinishQuickSetupClick = onFinish,
                    onSkipQuickSetupClick = onSkip,
                    onBackFromQuickSetupClick = onBack,
                    onSelectThemePreference = { onUpdateState(uiState.copy(quickSetup = uiState.quickSetup.copy(themePreference = it))) },
                    onSelectDefaultInboxTab = { onUpdateState(uiState.copy(quickSetup = uiState.quickSetup.copy(defaultInboxTab = it))) },
                    onSelectOtpRetentionWindow = {
                        onUpdateState(
                            uiState.copy(quickSetup = uiState.quickSetup.copy(otpRetentionWindow = it)),
                        )
                    },
                    onSelectPromotionsRetentionWindow = {
                        onUpdateState(
                            uiState.copy(quickSetup = uiState.quickSetup.copy(promotionsRetentionWindow = it)),
                        )
                    },
                    onToggleHideNotificationPreviews = {
                        onUpdateState(uiState.copy(quickSetup = uiState.quickSetup.copy(hideNotificationPreviews = it)))
                    },
                    onToggleWholeAppFlagSecure = {
                        onUpdateState(uiState.copy(quickSetup = uiState.quickSetup.copy(wholeAppFlagSecureEnabled = it)))
                    },
                    onToggleHidePassbookBalances = {
                        onUpdateState(uiState.copy(quickSetup = uiState.quickSetup.copy(hidePassbookBalances = it)))
                    },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun createViewModel(
        onboardingStore: OnboardingStateStore = FakeOnboardingStore(),
        contactsResolver: ContactsResolver? = null,
        quickSetupStore: OnboardingQuickSetupPreferencesStore = InMemoryOnboardingQuickSetupPreferencesStore(),
    ): OnboardingViewModel =
        OnboardingViewModel(
            installSourceDetector = FakeInstallSourceDetector(),
            smsRoleController = FakeRoleController(),
            onboardingStateStore = onboardingStore,
            backgroundInboxSorter = FakeInboxSorter(),
            contactsResolver = contactsResolver,
            quickSetupPreferencesStore = quickSetupStore,
            ioDispatcher = testDispatcher,
        )

    private class RecordingQuickSetupPreferencesStore(
        initialPreferences: OnboardingQuickSetupPreferences = OnboardingQuickSetupPreferences(),
    ) : OnboardingQuickSetupPreferencesStore {
        private val state = MutableStateFlow(initialPreferences)
        override val preferences: StateFlow<OnboardingQuickSetupPreferences> = state

        var writeCount: Int = 0
            private set

        val currentPreferences: OnboardingQuickSetupPreferences
            get() = state.value

        fun emitExternalUpdate(updated: OnboardingQuickSetupPreferences) {
            state.value = updated
        }

        override suspend fun setThemePreference(preference: ThemePreference) {
            writeCount++
            state.value = state.value.copy(themePreference = preference)
        }

        override suspend fun setDefaultInboxTab(tab: InboxFilterTab) {
            writeCount++
            state.value = state.value.copy(defaultInboxTab = tab)
        }

        override suspend fun setOtpRetentionWindow(window: OtpRetentionWindow) {
            writeCount++
            state.value = state.value.copy(otpRetentionWindow = window)
        }

        override suspend fun setPromotionsRetentionWindow(window: FolderRetentionWindow) {
            writeCount++
            state.value = state.value.copy(promotionsRetentionWindow = window)
        }

        override suspend fun setHideNotificationPreviews(enabled: Boolean) {
            writeCount++
            state.value = state.value.copy(hideNotificationPreviews = enabled)
        }

        override suspend fun setWholeAppFlagSecureEnabled(enabled: Boolean) {
            writeCount++
            state.value = state.value.copy(wholeAppFlagSecureEnabled = enabled)
        }

        override suspend fun setHidePassbookBalances(enabled: Boolean) {
            writeCount++
            state.value = state.value.copy(hidePassbookBalances = enabled)
        }
    }

    private class FakeOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Incomplete)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override fun isOnboardingCompletedSync(): Boolean = state.value == OnboardingCompletionState.Completed

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }
    }

    private class FakeInstallSourceDetector : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification =
            InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)

        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
    }

    private class FakeRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)
        override val threads: StateFlow<List<InboxThreadSummary>> = MutableStateFlow(emptyList())

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() = Unit
    }

    private class FakeContactsResolver(
        var permissionGranted: Boolean,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

        override fun clearCache() = Unit
    }
}
