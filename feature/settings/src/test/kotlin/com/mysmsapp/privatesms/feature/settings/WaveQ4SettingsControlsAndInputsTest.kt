package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveQ4SettingsControlsAndInputsTest {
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

    @Test
    fun smsDeliveryReportPreferencesStore_defaultsToFalseAndPersistsChanges() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val store = SmsDeliveryReportPreferencesStore(database.appMetadataDao())
                assertFalse(store.observeEnabled().first())

                store.setEnabled(true)
                assertTrue(store.observeEnabled().first())

                store.setEnabled(false)
                assertFalse(store.observeEnabled().first())
            } finally {
                database.close()
            }
        }

    @Test
    fun settingsScreen_deliveryReportsToggle_displaysAndInvokesCallback() {
        val toggledValues = mutableListOf<Boolean>()
        val baseState =
            SettingsUiState(
                isSmsRoleHeld = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                smsDeliveryReportsEnabled = false,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = baseState,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onToggleSmsDeliveryReports = { toggledValues.add(it) },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)

        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_DELIVERY_REPORTS_CARD)
            .assertIsDisplayed()
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_DELIVERY_REPORTS_SWITCH)
            .assertIsOff()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(true), toggledValues)
    }

    @Test
    fun settingsScreen_deliveryReportsToggle_reflectsEnabledState() {
        val enabledState =
            SettingsUiState(
                isSmsRoleHeld = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                smsDeliveryReportsEnabled = true,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = enabledState,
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
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)

        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_DELIVERY_REPORTS_SWITCH)
            .assertIsOn()
    }

    @Test
    fun settingsScreen_spamAndBlockedCard_displaysAndInvokesCallback() {
        var openClicks = 0
        val baseState =
            SettingsUiState(
                isSmsRoleHeld = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = baseState,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenSpamAndBlockedClick = { openClicks++ },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS_PRIVACY)

        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_SPAM_AND_BLOCKED_CARD)
            .assertIsDisplayed()
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_OPEN_SPAM_AND_BLOCKED_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, openClicks)
    }

    @Test
    fun settingsWaveBCards_smartSortingCard_expandsAndExposesRenameFolderAction() {
        composeRule.setContent {
            MySmsTheme {
                SettingsSmartSortingCard(
                    savedMoveRules = emptyList(),
                    customFolders =
                        listOf(
                            CustomFolderSummary(
                                folderId = "folder-1",
                                displayName = "Receipts",
                            ),
                        ),
                    onDeleteMoveRule = {},
                    onDeleteCustomFolder = { _, _ -> },
                    onRenameCustomFolder = { _, _ -> },
                    onResortAllMessages = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_MANAGE_BUTTON)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.renameFolderButton("folder-1"))
            .assertIsDisplayed()
    }
}
