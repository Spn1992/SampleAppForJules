package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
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
import org.junit.Assert.assertNotNull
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
@OptIn(ExperimentalCoroutinesApi::class)
class WaveO1SettingsContactsHelpDiagnosticsTest {
    private val testDispatcher = UnconfinedTestDispatcher()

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

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun contactsPermissionGrant_clearsCacheAndRefreshesThreadTitlesImmediately() =
        runTest(testDispatcher) {
            val contactsResolver = FakeContactsResolver(permissionGranted = false)
            val refreshCalls = mutableListOf<Boolean>()
            val viewModel =
                createViewModel(
                    contactsResolver = contactsResolver,
                    refreshAction = { force ->
                        refreshCalls.add(force)
                        3
                    },
                )

            assertFalse(viewModel.uiState.value.isContactsGranted)

            viewModel.effects.test {
                viewModel.onRequestContactsPermissionClicked()
                assertEquals(SettingsEffect.RequestContactsPermission, awaitItem())
                assertTrue(viewModel.uiState.value.hasRequestedContactsPermission)

                contactsResolver.permissionGranted = true
                viewModel.onContactsPermissionResult(granted = true)

                assertTrue(viewModel.uiState.value.isContactsGranted)
                assertFalse(viewModel.uiState.value.hasRequestedContactsPermission)
                assertEquals(1, contactsResolver.clearCacheCount)
                assertEquals(listOf(true), refreshCalls)
            }
        }

    @Test
    fun contactsPermissionGrantedViaAppInfo_refreshesOnForegroundResume() =
        runTest(testDispatcher) {
            val contactsResolver = FakeContactsResolver(permissionGranted = false)
            val refreshCalls = mutableListOf<Boolean>()
            val viewModel =
                createViewModel(
                    contactsResolver = contactsResolver,
                    refreshAction = { force ->
                        refreshCalls.add(force)
                        5
                    },
                )

            assertFalse(viewModel.uiState.value.isContactsGranted)

            contactsResolver.permissionGranted = true
            viewModel.onForegroundResume()

            assertTrue(viewModel.uiState.value.isContactsGranted)
            assertEquals(1, contactsResolver.clearCacheCount)
            assertEquals(listOf(true), refreshCalls)
        }

    @Test
    fun contactsAppInfoFallback_opensAppInfoDirectlyWithoutRedirectingToSmsRolePrompt() =
        runTest(testDispatcher) {
            val contactsResolver = FakeContactsResolver(permissionGranted = false)
            val viewModel =
                createViewModel(
                    roleHeld = false,
                    contactsResolver = contactsResolver,
                )

            assertFalse(viewModel.uiState.value.hasTriggeredRecoveryRolePrompt)

            viewModel.effects.test {
                viewModel.onRequestContactsPermissionClicked()
                assertEquals(SettingsEffect.RequestContactsPermission, awaitItem())

                viewModel.onContactsPermissionResult(granted = false)
                assertFalse(viewModel.uiState.value.isContactsGranted)
                assertTrue(viewModel.uiState.value.hasRequestedContactsPermission)

                // Dedicated contacts App Info handler must NOT redirect to LaunchSmsRoleRequest
                viewModel.onOpenContactsAppInfoClicked()
                assertEquals(SettingsEffect.OpenContactsAppInfoSettings, awaitItem())
                assertFalse(viewModel.uiState.value.hasTriggeredRecoveryRolePrompt)
            }
        }

    @Test
    fun awayModeContactPickDenial_offersAppInfoRecoveryRoutesPermanentDenialAndResolvesOnResume() =
        runTest(testDispatcher) {
            val pickedUri = Uri.parse("content://contacts/away-perm-1")
            val contactsResolver =
                FakeContactsResolver(
                    permissionGranted = false,
                    uriResults =
                        mutableMapOf(
                            pickedUri to
                                listOf(
                                    ContactSummary(
                                        displayName = "Meera",
                                        phoneNumber = "+919876500099",
                                        phoneTypeLabel = "Mobile",
                                    ),
                                ),
                        ),
                )
            val viewModel = createViewModel(contactsResolver = contactsResolver)
            val context = ApplicationProvider.getApplicationContext<Context>()

            viewModel.effects.test {
                viewModel.onPickedAwayModeExclusionContactUri(pickedUri)
                assertEquals(SettingsEffect.RequestContactsPermission, awaitItem())

                // Permanent denial surfaces App Info recovery action and retains pending URI
                viewModel.onContactsPermissionResult(granted = false, permanentlyDenied = true)
                assertTrue(viewModel.uiState.value.isContactsPermissionPermanentlyDenied)
                val deniedSnackbar = viewModel.uiState.value.snackbarEvent
                assertNotNull(deniedSnackbar)
                assertEquals(
                    context.getString(R.string.settings_status_contacts_not_granted),
                    deniedSnackbar!!.message,
                )
                assertEquals(
                    context.getString(R.string.settings_contacts_app_info_cta),
                    deniedSnackbar.actionLabel,
                )
                assertNotNull(deniedSnackbar.onAction)
                deniedSnackbar.onAction!!.invoke()
                assertEquals(SettingsEffect.OpenContactsAppInfoSettings, awaitItem())

                // Subsequent contact pick while permanently denied routes directly to App Info
                viewModel.onPickedAwayModeExclusionContactUri(pickedUri)
                assertEquals(SettingsEffect.OpenContactsAppInfoSettings, awaitItem())

                // Returning from App Info with permission granted auto-resolves the retained URI
                contactsResolver.permissionGranted = true
                viewModel.onForegroundResume()
                assertTrue(viewModel.uiState.value.isContactsGranted)
                assertFalse(viewModel.uiState.value.isContactsPermissionPermanentlyDenied)
                assertEquals(
                    "+919876500099",
                    viewModel.uiState.value.awayModePickedExclusionEvent
                        ?.phoneNumber,
                )
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun copyDiagnosticsReport_emitsStrictNonPiiSummary() =
        runTest(testDispatcher) {
            val contactsResolver = FakeContactsResolver(permissionGranted = false)
            val viewModel =
                createViewModel(
                    contactsResolver = contactsResolver,
                    distributionFlavor = DistributionFlavor.OFFLINE,
                )
            viewModel.onAppVersionResolved("2.4.0 (20400)")

            viewModel.effects.test {
                viewModel.onCopyDiagnosticsClicked()
                val effect = awaitItem() as SettingsEffect.CopyDiagnosticsReport
                val report = effect.report

                assertTrue(report.contains("App version: 2.4.0 (20400)"))
                assertTrue(report.contains("Package: com.mysmsapp.privatesms"))
                assertTrue(report.contains("Install source:"))
                assertTrue(report.contains("Distribution flavor: OFFLINE"))
                assertTrue(report.contains("Default SMS role held: true"))
                assertTrue(report.contains("Notifications granted: true"))
                assertTrue(report.contains("Contacts granted: false"))
                assertTrue(report.contains("Sorting state:"))
                assertFalse(report.contains("+91"))
                assertFalse(report.contains("OTP"))
            }
        }

    @Test
    fun settingsScreen_showsContactsRecoveryCardAndAppInfoFallbackAfterDenial() {
        var grantClicked = false
        var appInfoClicked = false
        val deniedState =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = false,
                hasRequestedContactsPermission = true,
                appVersionLabel = "1.5.0 (15)",
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                distributionFlavor = DistributionFlavor.OFFLINE,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = deniedState,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onRequestContactsPermissionClick = { grantClicked = true },
                    onOpenContactsAppInfoClick = { appInfoClicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CONTACTS_CARD).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CONTACTS_GRANT_BUTTON).performScrollTo().performClick()
        assertTrue(grantClicked)

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CONTACTS_APP_INFO_BUTTON).performScrollTo().performClick()
        assertTrue(appInfoClicked)
    }

    @Test
    fun settingsScreen_displaysVersionContactsStatusDiagnosticsAndOfflineHelpDialog() {
        var copyDiagnosticsClicked = false
        var shareDiagnosticsClicked = false
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = true,
                appVersionLabel = "1.5.0 (15)",
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                distributionFlavor = DistributionFlavor.OFFLINE,
                sortingState = InboxSortingState.UpToDate(categorizedMessages = 12),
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
                    onCopyDiagnosticsClick = { copyDiagnosticsClicked = true },
                    onShareDiagnosticsClick = { shareDiagnosticsClicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CONTACTS_CARD).assertDoesNotExist()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT)
        assertSummaryNodeContains(SettingsTestTags.SETTINGS_APP_VERSION_SUMMARY, "1.5.0 (15)")
        assertSummaryNodeContains(SettingsTestTags.SETTINGS_CONTACTS_PERMISSION_SUMMARY, "Granted")

        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_COPY_DIAGNOSTICS_BUTTON).performClick()
        assertTrue(copyDiagnosticsClicked)

        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HELP_SHARE_DIAGNOSTICS_BUTTON).performClick()
        assertTrue(shareDiagnosticsClicked)

        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HELP_TROUBLESHOOTING_BUTTON).performClick()
        composeRule.waitForIdle()
        assertOfflineTroubleshootingDialogTopicsDisplayed()
    }

    private fun assertSummaryNodeContains(
        tag: String,
        expectedSubstring: String,
    ) {
        composeRule
            .scrollToSettingsTag(tag)
            .assertIsDisplayed()
            .assertTextContains(expectedSubstring, substring = true)
    }

    private fun assertOfflineTroubleshootingDialogTopicsDisplayed() {
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_HELP_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Default SMS & restricted settings").assertIsDisplayed()
        composeRule.onNodeWithText("Showing saved contact names").assertIsDisplayed()
        composeRule.onNodeWithText("Missing or silent notifications").assertIsDisplayed()
        composeRule.onNodeWithText("Encrypted backups & restore").assertIsDisplayed()
    }

    private fun createViewModel(
        roleHeld: Boolean = true,
        contactsResolver: ContactsResolver? = null,
        refreshAction: (suspend (Boolean) -> Int)? = null,
        distributionFlavor: DistributionFlavor = DistributionFlavor.OFFLINE,
    ): SettingsViewModel {
        val roleController = FakeRoleController(roleHeld = roleHeld)
        val onboardingStore = FakeCompletedStore()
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
                ioDispatcher = testDispatcher,
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }

        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            contactsResolver = contactsResolver,
            refreshContactDisplayTitlesAction = refreshAction,
            distributionFlavor = distributionFlavor,
        )
    }

    private class FakeContactsResolver(
        var permissionGranted: Boolean,
        private val uriResults: MutableMap<Uri, List<ContactSummary>> = mutableMapOf(),
    ) : ContactsResolver {
        var clearCacheCount = 0

        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> =
            if (permissionGranted) uriResults[contactUri].orEmpty() else emptyList()

        override fun clearCache() {
            clearCacheCount++
        }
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
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
