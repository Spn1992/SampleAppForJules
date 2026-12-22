package com.mysmsapp.privatesms.feature.onboarding

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class OnboardingBackAndStatusTest {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val guardedSource =
        InstallSourceClassification.fromApi33InstallSource(
            sdkInt = 34,
            rawPackageSource = 4,
        )

    @Test
    fun `system back invokes matching back callback on unlock, contacts, and backup restore sub-steps`() {
        var uiState by mutableStateOf(
            OnboardingUiState(
                step = OnboardingStep.APP_INFO_UNLOCK,
                installSource = guardedSource,
                hasTriggeredInitialRolePrompt = true,
            ),
        )
        val unlockBackCount = AtomicInteger(0)
        val contactsBackCount = AtomicInteger(0)
        val backupBackCount = AtomicInteger(0)
        val quickSetupBackCount = AtomicInteger(0)
        val fallbackBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                BackHandler { fallbackBackCount.incrementAndGet() }
                OnboardingScreen(
                    uiState = uiState,
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = { unlockBackCount.incrementAndGet() },
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                    onBackFromContactsClick = { contactsBackCount.incrementAndGet() },
                    onBackFromBackupRestoreClick = { backupBackCount.incrementAndGet() },
                    onBackFromQuickSetupClick = { quickSetupBackCount.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertEquals(1, unlockBackCount.get())
        assertEquals(0, fallbackBackCount.get())

        uiState = uiState.copy(step = OnboardingStep.FINAL_GRANT)
        composeRule.waitForIdle()
        triggerSystemBack()
        assertEquals(2, unlockBackCount.get())
        assertEquals(0, fallbackBackCount.get())

        uiState = uiState.copy(step = OnboardingStep.CONTACTS, isSmsRoleHeld = true)
        composeRule.waitForIdle()
        triggerSystemBack()
        assertEquals(1, contactsBackCount.get())
        assertEquals(0, fallbackBackCount.get())

        uiState = uiState.copy(step = OnboardingStep.BACKUP_RESTORE, isSmsRoleHeld = true)
        composeRule.waitForIdle()
        triggerSystemBack()
        assertEquals(1, backupBackCount.get())
        assertEquals(0, fallbackBackCount.get())

        uiState = uiState.copy(step = OnboardingStep.QUICK_SETUP, isSmsRoleHeld = true)
        composeRule.waitForIdle()
        triggerSystemBack()
        assertEquals(1, quickSetupBackCount.get())
        assertEquals(0, fallbackBackCount.get())
    }

    @Test
    fun `system back is not intercepted on explanation, role trigger, and notifications steps`() {
        var uiState by mutableStateOf(
            OnboardingUiState(
                step = OnboardingStep.EXPLANATION,
                installSource = guardedSource,
            ),
        )
        val unlockBackCount = AtomicInteger(0)
        val contactsBackCount = AtomicInteger(0)
        val backupBackCount = AtomicInteger(0)
        val fallbackBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                BackHandler { fallbackBackCount.incrementAndGet() }
                OnboardingScreen(
                    uiState = uiState,
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = { unlockBackCount.incrementAndGet() },
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                    onBackFromContactsClick = { contactsBackCount.incrementAndGet() },
                    onBackFromBackupRestoreClick = { backupBackCount.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertEquals(1, fallbackBackCount.get())

        uiState = uiState.copy(step = OnboardingStep.ROLE_TRIGGER)
        composeRule.waitForIdle()
        triggerSystemBack()
        assertEquals(2, fallbackBackCount.get())

        uiState = uiState.copy(step = OnboardingStep.NOTIFICATIONS, isSmsRoleHeld = true)
        composeRule.waitForIdle()
        triggerSystemBack()
        assertEquals(3, fallbackBackCount.get())

        assertEquals(0, unlockBackCount.get())
        assertEquals(0, contactsBackCount.get())
        assertEquals(0, backupBackCount.get())
    }

    @Test
    fun `system back navigates backward through post-role steps and releases interception on notifications`() {
        var uiState by mutableStateOf(
            OnboardingUiState(
                step = OnboardingStep.BACKUP_RESTORE,
                installSource = guardedSource,
                isSmsRoleHeld = true,
                statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_optional_restore),
            ),
        )
        val fallbackBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                BackHandler { fallbackBackCount.incrementAndGet() }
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
                    onBackFromContactsClick = {
                        uiState = uiState.copy(step = OnboardingStep.NOTIFICATIONS, statusAnnouncement = null)
                    },
                    onBackFromBackupRestoreClick = {
                        uiState = uiState.copy(step = OnboardingStep.CONTACTS, statusAnnouncement = null)
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OnboardingTestTags.BACKUP_RESTORE_STATUS).assertIsDisplayed()

        triggerSystemBack()
        assertEquals(OnboardingStep.CONTACTS, uiState.step)
        composeRule.onNodeWithTag(OnboardingTestTags.CONTACTS_STATUS).assertDoesNotExist()
        assertEquals(0, fallbackBackCount.get())

        triggerSystemBack()
        assertEquals(OnboardingStep.NOTIFICATIONS, uiState.step)
        composeRule.onNodeWithTag(OnboardingTestTags.NOTIFICATIONS_STATUS).assertDoesNotExist()
        assertEquals(0, fallbackBackCount.get())

        triggerSystemBack()
        assertEquals(1, fallbackBackCount.get())
    }

    @Test
    fun `notifications step renders polite status announcement and hides when cleared`() {
        var uiState by mutableStateOf(
            OnboardingUiState(
                step = OnboardingStep.NOTIFICATIONS,
                installSource = guardedSource,
                isSmsRoleHeld = true,
                requiresRuntimeNotificationPrompt = true,
                statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_sms_access_granted),
            ),
        )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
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
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OnboardingTestTags.NOTIFICATIONS_STATUS)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("Default SMS access granted.").assertIsDisplayed()

        uiState = uiState.copy(statusAnnouncement = OnboardingUiText.Plain("   "))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OnboardingTestTags.NOTIFICATIONS_STATUS).assertDoesNotExist()

        uiState = uiState.copy(statusAnnouncement = null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OnboardingTestTags.NOTIFICATIONS_STATUS).assertDoesNotExist()
    }

    @Test
    fun `contacts step renders polite status announcement and hides when cleared`() {
        var uiState by mutableStateOf(
            OnboardingUiState(
                step = OnboardingStep.CONTACTS,
                installSource = guardedSource,
                isSmsRoleHeld = true,
                statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_optional_contacts),
            ),
        )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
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
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OnboardingTestTags.CONTACTS_STATUS)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText("Optional: allow contacts to see saved names instead of numbers.")
            .assertIsDisplayed()

        uiState = uiState.copy(statusAnnouncement = null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OnboardingTestTags.CONTACTS_STATUS).assertDoesNotExist()
    }

    @Test
    fun `backup restore step renders polite status announcement and hides when cleared`() {
        var uiState by mutableStateOf(
            OnboardingUiState(
                step = OnboardingStep.BACKUP_RESTORE,
                installSource = guardedSource,
                isSmsRoleHeld = true,
                statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_optional_restore),
            ),
        )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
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
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OnboardingTestTags.BACKUP_RESTORE_STATUS)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText("Optional: restore an encrypted backup or import SMS history.")
            .assertIsDisplayed()

        uiState = uiState.copy(statusAnnouncement = null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OnboardingTestTags.BACKUP_RESTORE_STATUS).assertDoesNotExist()
    }

    private fun triggerSystemBack() {
        composeRule.runOnIdle {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
    }
}
