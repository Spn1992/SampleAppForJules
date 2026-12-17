package com.mysmsapp.privatesms

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.PackageSourceKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.onboarding.OnboardingScreen
import com.mysmsapp.privatesms.feature.onboarding.OnboardingStep
import com.mysmsapp.privatesms.feature.onboarding.OnboardingTestTags
import com.mysmsapp.privatesms.feature.onboarding.OnboardingUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAm1AppTest {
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
    fun `IncomingComposeUriValidator accepts valid external content URIs and rejects unsafe URIs`() {
        val ownPkg = "com.mysmsapp.privatesms"
        assertTrue(
            IncomingComposeUriValidator.isValidContentAttachmentUri(
                rawUri = "content://com.example.gallery/media/photo1.jpg",
                ownPackageName = ownPkg,
            ),
        )
        listOf(
            "content://com.mysmsapp.privatesms.fileprovider/private/db.sqlite",
            "content://settings/secure",
            "content://attacker@com.example.gallery/photo.jpg",
            "content://com.example.gallery/media/../secret.txt",
            "content://com.example.gallery/media/%2e%2e/secret.txt",
            "file:///etc/passwd",
            "content://sms/inbox/1",
            "content://mms/part/2",
            "content://mms-sms/conversations/3",
            "content://contacts/people/4",
            "content://com.android.contacts/data/5",
        ).forEach { blockedUri ->
            assertFalse(
                "Unsafe or sensitive URI must be rejected: $blockedUri",
                IncomingComposeUriValidator.isValidContentAttachmentUri(
                    rawUri = blockedUri,
                    ownPackageName = ownPkg,
                ),
            )
        }
    }

    @Test
    fun `IncomingComposeUriValidator rejects ungranted intents and accepts granted external URIs`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val validUri = "content://com.example.gallery/media/photo1.jpg"
        val ungrantedIntent = Intent(Intent.ACTION_SEND)
        val grantedIntent = Intent(Intent.ACTION_SEND).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

        assertTrue(
            "Intents without FLAG_GRANT_READ_URI_PERMISSION must be rejected",
            IncomingComposeUriValidator
                .filterValidIncomingAttachmentUris(
                    context = context,
                    sourceIntent = ungrantedIntent,
                    rawUris = listOf(validUri),
                ).isEmpty(),
        )
        assertEquals(
            listOf(validUri),
            IncomingComposeUriValidator.filterValidIncomingAttachmentUris(
                context = context,
                sourceIntent = grantedIntent,
                rawUris = listOf(validUri, "content://sms/1", "content://com.android.contacts/contacts/1"),
            ),
        )
    }

    @Test
    fun `ComposeSmsEntryActivity drops traversal, settings, and internal content URIs before forwarding`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val traversalIntent =
            Intent(context, ComposeSmsEntryActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "image/jpeg"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_STREAM, Uri.parse("content://com.example.gallery/media/%2e%2e/secret.jpg"))
            }

        ActivityScenario.launch<ComposeSmsEntryActivity>(traversalIntent).use {
            shadowOf(Looper.getMainLooper()).idle()
            val forwarded = shadowOf(context.applicationContext as Application).nextStartedActivity
            assertNotNull(forwarded)
            assertTrue(
                "Path-traversal content URIs must be stripped",
                forwarded.getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS).isNullOrEmpty(),
            )
        }

        val internalProviderIntent =
            Intent(context, ComposeSmsEntryActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "application/octet-stream"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(
                    Intent.EXTRA_STREAM,
                    Uri.parse("content://${context.packageName}.fileprovider/databases/vault.db"),
                )
            }

        ActivityScenario.launch<ComposeSmsEntryActivity>(internalProviderIntent).use {
            shadowOf(Looper.getMainLooper()).idle()
            val forwarded = shadowOf(context.applicationContext as Application).nextStartedActivity
            assertNotNull(forwarded)
            assertTrue(
                "Internal app provider URIs must be stripped",
                forwarded.getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS).isNullOrEmpty(),
            )
        }
    }

    @Test
    fun `extractComposeDraftFromActivityIntent filters out internal and traversal URIs`() {
        val intent =
            Intent().apply {
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_RECIPIENTS, "+15551234567")
                putExtra(ComposeDestination.EXTRA_BODY, "Hello")
                putStringArrayListExtra(
                    ComposeDestination.EXTRA_ATTACHMENT_URIS,
                    arrayListOf(
                        "content://com.example.gallery/media/safe.jpg",
                        "content://com.mysmsapp.privatesms.provider/internal",
                        "content://com.example.gallery/%2e%2e/secret",
                        "file:///data/local/tmp/x",
                    ),
                )
            }

        val draft =
            extractComposeDraftFromActivityIntent(
                source = intent,
                ownPackageName = "com.mysmsapp.privatesms",
            )
        assertNotNull(draft)
        assertEquals(listOf("content://com.example.gallery/media/safe.jpg"), draft!!.attachmentUris)
    }

    @Test
    fun `Onboarding backup restore callback pops onboarding to inbox and opens backup with flavor cloud flag`() {
        lateinit var navController: NavHostController
        val cloudBackupEnabled = !BuildConfig.OFFLINE_ONLY
        val uiState =
            OnboardingUiState(
                step = OnboardingStep.BACKUP_RESTORE,
                installSource =
                    InstallSourceClassification(
                        sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                        sourceKind = PackageSourceKind.STORE,
                        rawPackageSource = PackageSourceKind.STORE.code,
                    ),
                cloudBackupEnabled = cloudBackupEnabled,
            )

        composeRule.setContent {
            navController = rememberNavController()
            MySmsTheme {
                NavHost(navController = navController, startDestination = AppRoutes.ONBOARDING) {
                    composable(AppRoutes.ONBOARDING) {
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
                            onPrimaryBackupRestoreClick = {
                                if (navController.currentDestination?.route == AppRoutes.ONBOARDING) {
                                    navController.navigate(AppRoutes.INBOX) { popUpTo(AppRoutes.ONBOARDING) { inclusive = true } }
                                    navController.navigate(AppRoutes.BACKUP) { launchSingleTop = true }
                                }
                            },
                            onSkipBackupRestoreClick = {
                                if (navController.currentDestination?.route == AppRoutes.ONBOARDING) {
                                    navController.navigate(AppRoutes.INBOX) { popUpTo(AppRoutes.ONBOARDING) { inclusive = true } }
                                }
                            },
                            cloudBackupEnabled = cloudBackupEnabled,
                        )
                    }
                    composable(AppRoutes.INBOX) { Text("Inbox") }
                    composable(AppRoutes.BACKUP) { Text("Backup") }
                }
            }
        }

        composeRule.onNodeWithTag(OnboardingTestTags.BACKUP_RESTORE_PRIMARY_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(AppRoutes.BACKUP, navController.currentDestination?.route)
        composeRule.onNodeWithText("Backup").assertIsDisplayed()

        composeRule.runOnIdle { navController.popBackStack() }
        composeRule.waitForIdle()
        assertEquals(AppRoutes.INBOX, navController.currentDestination?.route)
        assertFalse(composeRule.runOnIdle { navController.popBackStack() })
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `InboxThreadRow supports single-tap avatar selection, custom accessibility action, and Spacebar shortcut`() {
        val thread =
            InboxThreadSummary(
                threadKey = "thread:am1",
                threadId = 42L,
                senderAddress = "+15550001111",
                displayTitle = "Alex",
                avatarInitials = "A",
                snippet = "See you soon",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "1m",
                unreadCount = 1,
                isMms = false,
                category = SmsCategory.PERSONAL,
            )
        var selectionToggles = 0
        lateinit var inputModeManager: InputModeManager

        composeRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MySmsTheme {
                InboxThreadRow(
                    thread = thread,
                    paletteIndex = 0,
                    isSelected = false,
                    onClick = {},
                    onLongClick = { selectionToggles++ },
                )
            }
        }

        // 1. Single-tap on 48dp avatar toggles selection
        composeRule.onNodeWithTag(InboxTestTags.threadSelectAvatar(thread.threadKey)).performClick()
        assertEquals(1, selectionToggles)

        // 2. Custom accessibility action toggles selection
        val rowSemantics = composeRule.onNodeWithTag(InboxTestTags.threadRow(thread.threadKey)).fetchSemanticsNode()
        val selectAction =
            rowSemantics.config[SemanticsActions.CustomActions]
                .firstOrNull { it.label.contains("Select", ignoreCase = true) }
        assertNotNull("CustomAccessibilityAction for selecting conversation must exist", selectAction)
        composeRule.runOnIdle { selectAction!!.action() }
        assertEquals(2, selectionToggles)

        // 3. Hardware keyboard X toggles selection on the focused row
        composeRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        composeRule
            .onNodeWithTag(InboxTestTags.threadRow(thread.threadKey))
            .requestFocus()
            .assertIsFocused()
            .performKeyInput {
                pressKey(Key.X)
            }
        composeRule.waitForIdle()
        assertEquals(3, selectionToggles)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `InboxThreadRow does not hijack Spacebar when focused child Retry MMS button handles it`() {
        val thread =
            InboxThreadSummary(
                threadKey = "thread:retry-child",
                threadId = 44L,
                senderAddress = "+15550003333",
                displayTitle = "Jordan",
                avatarInitials = "J",
                snippet = "MMS download failed",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "3m",
                unreadCount = 0,
                isMms = true,
                category = SmsCategory.PERSONAL,
                mmsDownloadState = MmsDownloadState.RETRYABLE_FAILURE,
            )
        var selectionToggles = 0
        var retryClicks = 0
        lateinit var inputModeManager: InputModeManager

        composeRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MySmsTheme {
                InboxThreadRow(
                    thread = thread,
                    paletteIndex = 0,
                    isSelected = false,
                    onClick = {},
                    onLongClick = { selectionToggles++ },
                    onRetryMmsClick = { retryClicks++ },
                )
            }
        }

        composeRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        composeRule
            .onNodeWithTag(InboxTestTags.retryMmsBadge(thread.threadKey))
            .requestFocus()
            .assertIsFocused()
            .performKeyInput {
                pressKey(Key.Spacebar)
            }
        composeRule.waitForIdle()
        assertEquals("Focused Retry MMS button must handle Spacebar", 1, retryClicks)
        assertEquals("Row onKeyEvent must not hijack Spacebar from child button", 0, selectionToggles)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun `InboxSwipeActionBackground renders STAR action across Light, Dark, and AMOLED themes`() {
        val thread =
            InboxThreadSummary(
                threadKey = "thread:star",
                threadId = 43L,
                senderAddress = "+15550002222",
                displayTitle = "Sam",
                avatarInitials = "S",
                snippet = "Important note",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "2m",
                unreadCount = 0,
                isMms = false,
                category = SmsCategory.PERSONAL,
            )

        composeRule.setContent {
            listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEach { pref ->
                MySmsTheme(themePreference = pref) {
                    InboxSwipeActionBackground(
                        direction = SwipeToDismissBoxValue.EndToStart,
                        thread = thread,
                        leftSwipeAction = InboxSwipeAction.STAR,
                        rightSwipeAction = InboxSwipeAction.MOVE_TO,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(3, composeRule.onAllNodesWithText("Star").fetchSemanticsNodes().size)
    }
}
