package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.feature.applock.AppLockGateOverlay
import com.mysmsapp.privatesms.feature.applock.AppLockTestTags
import com.mysmsapp.privatesms.feature.applock.ApplockDestination
import com.mysmsapp.privatesms.feature.settings.SettingsScreen
import com.mysmsapp.privatesms.feature.settings.SettingsTestTags
import com.mysmsapp.privatesms.feature.settings.SettingsUiState
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppLockAndRoutesWiringTest {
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
    fun appRoutesRegistersApplockDestination_andSettingsExposesAppLockEntry() {
        assertEquals(ApplockDestination, AppRoutes.AppLock)

        var appLockClicked = false
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            installSource = InstallSourceClassification.preAndroid13(sdkInt = 32),
                        ),
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenAppLockClick = { appLockClicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_HUB_LIST)
            .performScrollToNode(hasTestTag(SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY))
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_HUB_LIST)
            .performScrollToNode(hasTestTag(SettingsTestTags.SETTINGS_OPEN_APP_LOCK_BUTTON))
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_OPEN_APP_LOCK_BUTTON)
            .assertIsDisplayed()
            .performClick()

        assertTrue(appLockClicked)
    }

    @Test
    fun passbookDisableLock_fallsBackToVaultPinOnBiometricCancelledAndFailed() {
        val cancelledWithPin =
            resolvePassbookBiometricOutcome(
                mode = PassbookAuthMode.DISABLE_LOCK,
                result = VaultBiometricAuthResult.Cancelled,
                isPinConfigured = true,
            )
        assertEquals(PassbookAuthMode.DISABLE_LOCK, cancelledWithPin.openPinSheetMode)
        assertNotNull(cancelledWithPin.pinError)

        val failedWithPin =
            resolvePassbookBiometricOutcome(
                mode = PassbookAuthMode.DISABLE_LOCK,
                result = VaultBiometricAuthResult.Failed(errorCode = 7, message = "Lockout"),
                isPinConfigured = true,
            )
        assertEquals(PassbookAuthMode.DISABLE_LOCK, failedWithPin.openPinSheetMode)
        assertNotNull(failedWithPin.pinError)

        val cancelledWithoutPin =
            resolvePassbookBiometricOutcome(
                mode = PassbookAuthMode.DISABLE_LOCK,
                result = VaultBiometricAuthResult.Cancelled,
                isPinConfigured = false,
            )
        assertNull(cancelledWithoutPin.openPinSheetMode)
        assertNotNull(cancelledWithoutPin.authFeedback)
    }

    @Test
    fun rootFlagSecureRemainsActiveWhileUnlocked_andUnderlyingTreeHiddenFromAccessibilityWhileLocked() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(true)
                lockSession()
            }
        val fakeBiometric =
            object : VaultBiometricAuthenticator {
                override fun checkAvailability(
                    context: Context,
                    allowDeviceCredentialFallback: Boolean,
                ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

                override fun authenticate(
                    activity: Activity,
                    request: VaultBiometricPromptRequest,
                    onResult: (VaultBiometricAuthResult) -> Unit,
                ) {
                    onResult(VaultBiometricAuthResult.Succeeded)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                val isAppLockEnabled by authSession.isAppLockEnabled.collectAsStateWithLifecycle()
                val isAppUnlocked by authSession.isAppUnlocked.collectAsStateWithLifecycle()
                val isAppLocked = isAppLockEnabled && !isAppUnlocked

                FlagSecureScreenEffect(enabled = isAppLockEnabled)
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .then(
                                    if (isAppLocked) {
                                        Modifier.clearAndSetSemantics { hideFromAccessibility() }
                                    } else {
                                        Modifier
                                    },
                                ),
                    ) {
                        Text(
                            text = "Private Inbox Thread",
                            modifier = Modifier.testTag("underlying_navhost_content"),
                        )
                    }
                    if (isAppLocked) {
                        AppLockGateOverlay(
                            authSessionManager = authSession,
                            biometricAuthenticator = fakeBiometric,
                            appName = "MySMSApp",
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Locked: FLAG_SECURE is active and underlying content is absent from semantics tree
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("underlying_navhost_content").fetchSemanticsNodes().size)

        // Unlock: underlying content is restored AND FLAG_SECURE stays active for Recents protection
        authSession.unlockAppWithBiometricSuccess()
        composeRule.waitForIdle()
        assertFalse(authSession.isUnlocked.value)
        composeRule.onNodeWithTag("underlying_navhost_content").assertIsDisplayed()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // Disable App Lock: FLAG_SECURE clears
        authSession.setAppLockEnabled(false)
        composeRule.waitForIdle()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
    }

    @Test
    fun failClosedStartup_holdsLoadingGateAndFlagSecureUntilHydrationThenShowsAppLockGate() {
        val readStarted = CountDownLatch(1)
        val allowRead = CountDownLatch(1)
        val gatedStore = createLatchGatedVaultPinStore(readStarted, allowRead, appLockEnabled = true)
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "startup-hydration-io") }
        try {
            val authSession =
                VaultAuthSessionManager(
                    pinStore = gatedStore,
                    pbkdf2Iterations = 10_000,
                    ioDispatcher = executor.asCoroutineDispatcher(),
                )
            assertTrue(readStarted.await(5, TimeUnit.SECONDS))
            assertFalse(authSession.isAuthStateHydrated.value)

            composeRule.setContent {
                FailClosedStartupHarness(
                    authSession = authSession,
                    biometricAuthenticator = noOpAvailableBiometricAuthenticator(),
                )
            }
            composeRule.waitForIdle()

            // Before hydration completes: LOADING_GATE is shown, FLAG_SECURE is active, NavHost not rendered
            composeRule.onNodeWithTag(InboxTestTags.LOADING_GATE).assertIsDisplayed()
            assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
            assertEquals(0, composeRule.onAllNodesWithTag("underlying_navhost_content").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithTag(AppLockTestTags.GATE_OVERLAY).fetchSemanticsNodes().size)

            // Complete hydration -> AppLockGateOverlay renders immediately and FLAG_SECURE remains active
            allowRead.countDown()
            runBlocking { authSession.awaitHydration() }
            composeRule.waitForIdle()

            assertEquals(0, composeRule.onAllNodesWithTag(InboxTestTags.LOADING_GATE).fetchSemanticsNodes().size)
            composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
            assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
        } finally {
            allowRead.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun failClosedStartup_keepsGateAccessibilityRedactionAndFlagSecureOnPinStorageReadError() {
        val readStarted = CountDownLatch(1)
        val allowRead = CountDownLatch(1)
        val failingStore =
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                override fun read(): VaultPinRecord {
                    readStarted.countDown()
                    allowRead.await(5, TimeUnit.SECONDS)
                    throw IOException("Simulated Keystore AEAD read error")
                }

                override fun write(record: VaultPinRecord) = Unit

                override fun clear() = Unit
            }
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "startup-read-err-io") }
        try {
            val authSession =
                VaultAuthSessionManager(
                    pinStore = failingStore,
                    pbkdf2Iterations = 10_000,
                    ioDispatcher = executor.asCoroutineDispatcher(),
                )
            assertTrue(readStarted.await(5, TimeUnit.SECONDS))
            composeRule.setContent {
                FailClosedStartupHarness(
                    authSession = authSession,
                    biometricAuthenticator = noOpAvailableBiometricAuthenticator(),
                )
            }
            allowRead.countDown()
            runBlocking { authSession.awaitHydration() }
            composeRule.waitForIdle()

            assertTrue(authSession.hasPinStorageReadError.value)
            assertTrue(authSession.isAppLockEnabled.value)
            composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
            assertEquals(0, composeRule.onAllNodesWithTag("underlying_navhost_content").fetchSemanticsNodes().size)
            assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

            // Biometric recovery dismisses overlay while keeping FLAG_SECURE active
            authSession.unlockAppWithBiometricSuccess()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("underlying_navhost_content").assertIsDisplayed()
            assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
        } finally {
            allowRead.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun inboxLockNowButton_hiddenWhenAppLockDisabledNullCallbackOrSelectionMode() {
        var isAppLockEnabled by mutableStateOf(false)
        var onLockAppNow by mutableStateOf<(() -> Unit)?>(null)
        val sampleThread =
            InboxThreadSummary(
                threadKey = "thread-1",
                threadId = 1L,
                senderAddress = "+15550001111",
                displayTitle = "Alex",
                avatarInitials = "A",
                snippet = "Hello there",
                isMms = false,
                timestampEpochMs = 1_730_000_000_000L,
                formattedTimestamp = "10:00 AM",
                unreadCount = 0,
            )

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 1),
                    threads = listOf(sampleThread),
                    onOpenSettingsClick = {},
                    isAppLockEnabled = isAppLockEnabled,
                    onLockAppNow = onLockAppNow,
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag(InboxTestTags.LOCK_APP_NOW_BUTTON).fetchSemanticsNodes().size)

        composeRule.runOnIdle { isAppLockEnabled = true }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag(InboxTestTags.LOCK_APP_NOW_BUTTON).fetchSemanticsNodes().size)

        composeRule.runOnIdle { onLockAppNow = {} }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.LOCK_APP_NOW_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Lock app now").assertIsDisplayed()

        composeRule.onNodeWithTag("inbox_thread_thread-1").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag(InboxTestTags.LOCK_APP_NOW_BUTTON).fetchSemanticsNodes().size)
    }

    @Test
    fun inboxLockNowButton_invokesBackgroundLockShowsAppLockGateAndCancelsNotifications() {
        val authSession =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 10_000,
            ).apply {
                configureVaultPin("1357".toCharArray())
                setAppLockEnabled(true)
                unlockAppWithPin("1357".toCharArray())
            }
        val notificationDispatcher = mockk<SmsNotificationDispatcher>(relaxed = true)
        val securityPrefs = InMemoryAppSecurityPreferencesStore()
        var pendingCancelJob: kotlinx.coroutines.Job? = null

        composeRule.setContent {
            MySmsTheme {
                AppLockSecurityGateHost(
                    authSessionManager = authSession,
                    securityPreferencesStore = securityPrefs,
                    biometricAuthenticator = noOpAvailableBiometricAuthenticator(),
                    appName = "MySMSApp",
                    presentation = AppLockGatePresentation.OVERLAY,
                ) { securityState ->
                    MainWorkspaceShell(
                        appName = "MySMSApp",
                        isSmsRoleHeld = true,
                        sortingState = InboxSortingState.UpToDate(categorizedMessages = 0),
                        activeSection = PrimarySectionTab.MESSAGES,
                        onSelectSection = {},
                        onOpenSettingsClick = {},
                        isAppLockEnabled = securityState.isAppLockRequired,
                        onLockAppNow = {
                            pendingCancelJob =
                                lockAppSessionsOnBackground(
                                    vaultAuthSessionManager = authSession,
                                    financeAuthSessionManager = null,
                                    smsNotificationDispatcherProvider = { notificationDispatcher },
                                    notificationCancelDispatcher = Dispatchers.Unconfined,
                                )
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(authSession.isAppUnlocked.value)
        assertEquals(0, composeRule.onAllNodesWithTag(AppLockTestTags.GATE_OVERLAY).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag(InboxTestTags.LOCK_APP_NOW_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        runBlocking { pendingCancelJob?.join() }

        assertFalse(authSession.isAppUnlocked.value)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
        verify(exactly = 1) { notificationDispatcher.cancelAllActiveNotifications() }
    }
}

private fun createLatchGatedVaultPinStore(
    readStarted: CountDownLatch,
    allowRead: CountDownLatch,
    appLockEnabled: Boolean,
): VaultPinStore =
    object : VaultPinStore {
        override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

        override fun read(): VaultPinRecord {
            readStarted.countDown()
            allowRead.await(5, TimeUnit.SECONDS)
            return VaultPinRecord(appLockEnabled = appLockEnabled)
        }

        override fun write(record: VaultPinRecord) = Unit

        override fun clear() = Unit
    }

private fun noOpAvailableBiometricAuthenticator(): VaultBiometricAuthenticator =
    object : VaultBiometricAuthenticator {
        override fun checkAvailability(
            context: Context,
            allowDeviceCredentialFallback: Boolean,
        ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

        override fun authenticate(
            activity: Activity,
            request: VaultBiometricPromptRequest,
            onResult: (VaultBiometricAuthResult) -> Unit,
        ) = Unit
    }

@androidx.compose.runtime.Composable
private fun FailClosedStartupHarness(
    authSession: VaultAuthSessionManager,
    biometricAuthenticator: VaultBiometricAuthenticator,
) {
    MySmsTheme {
        val isAuthStateHydrated by authSession.isAuthStateHydrated.collectAsStateWithLifecycle()
        val isAppLockEnabled by authSession.isAppLockEnabled.collectAsStateWithLifecycle()
        val hasPinStorageReadError by authSession.hasPinStorageReadError.collectAsStateWithLifecycle()
        val isAppUnlocked by authSession.isAppUnlocked.collectAsStateWithLifecycle()
        val isAppLockRequired = isAppLockEnabled || hasPinStorageReadError
        val isAppLocked = isAppLockRequired && !isAppUnlocked

        FlagSecureScreenEffect(enabled = !isAuthStateHydrated || isAppLockRequired)
        if (!isAuthStateHydrated) {
            Surface(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag(InboxTestTags.LOADING_GATE),
                color = MaterialTheme.colorScheme.surface,
            ) {}
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .then(
                                if (isAppLocked) {
                                    Modifier.clearAndSetSemantics { hideFromAccessibility() }
                                } else {
                                    Modifier
                                },
                            ),
                ) {
                    Text(
                        text = "Private Inbox Thread",
                        modifier = Modifier.testTag("underlying_navhost_content"),
                    )
                }
                if (isAppLocked) {
                    AppLockGateOverlay(
                        authSessionManager = authSession,
                        biometricAuthenticator = biometricAuthenticator,
                        appName = "MySMSApp",
                    )
                }
            }
        }
    }
}
