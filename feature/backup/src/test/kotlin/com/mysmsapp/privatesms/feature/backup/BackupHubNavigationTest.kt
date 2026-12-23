package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsTestFixtures
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackupHubNavigationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hubDisplaysPrimaryBackupRestoreAndFourCategoryCardsWithoutInlineSecondaryWorkflows() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = BackupSettingsTestFixtures.previewMockupState())
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup & restore")
        composeRule.onNodeWithTag("primary_saf_card").assertIsDisplayed()
        composeRule.onNodeWithTag("backup_now_btn").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(BackupHubTestTags.RESTORE_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag("restore_psmsbak_btn").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("restore_saf_folder_btn")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("restore_drive_btn")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_CONTENT_SELECTION)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Secondary workflows and destructive cloud deletion must NOT appear inline on HUB
        composeRule.onNodeWithTag("optional_drive_card").assertDoesNotExist()
        composeRule.onNodeWithTag("schedule_row").assertDoesNotExist()
        composeRule.onNodeWithTag("retention_row").assertDoesNotExist()
        composeRule.onNodeWithTag("set_passphrase_row").assertDoesNotExist()
        composeRule.onNodeWithTag("recovery_key_row").assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.CONTENT_SELECTION_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.IMPORT_EXPORT_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_BACKUPS_BTN).assertDoesNotExist()
    }

    @Test
    fun tappingEachHubCardOpensDedicatedSubScreen_andTopBarOrSystemBackReturnsToHub() {
        val dispatcherOwner = TestBackDispatcherOwner()
        var exitCount = 0

        composeRule.setContent {
            CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides dispatcherOwner) {
                MySmsTheme {
                    BackupSettingsScreen(
                        state = BackupSettingsTestFixtures.previewMockupState(),
                        onNavigateBack = { exitCount++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Cloud sync & schedule -> return via system back
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Cloud sync & schedule")
        composeRule.onNodeWithTag("optional_drive_card").assertIsDisplayed()
        composeRule.onNodeWithTag("schedule_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("retention_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_BACKUPS_BTN).performScrollTo().assertIsDisplayed()

        composeRule.runOnUiThread { dispatcherOwner.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup & restore")
        assertEquals(0, exitCount)

        // 2. Security & recovery -> return via top bar back
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Security & recovery")
        composeRule.onNodeWithTag("set_passphrase_row").assertIsDisplayed()
        composeRule.onNodeWithTag("recovery_key_row").assertIsDisplayed()

        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup & restore")
        assertEquals(0, exitCount)

        // 3. Backup content -> return via system back
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CONTENT_SELECTION).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup content")
        composeRule.onNodeWithTag(BackupWaveU2TestTags.CONTENT_SELECTION_CARD).assertIsDisplayed()

        composeRule.runOnUiThread { dispatcherOwner.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup & restore")

        // 4. Import & unencrypted export -> return via top bar back
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Import & unencrypted export")
        composeRule.onNodeWithTag(BackupWaveU2TestTags.IMPORT_EXPORT_CARD).assertIsDisplayed()

        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup & restore")

        // 5. Back on HUB invokes onNavigateBack
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, exitCount)
    }

    @Test
    fun deleteAllCloudBackups_hiddenWhenDriveDisabledOrOfflineFlavor() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            isDriveSupportedInFlavor = true,
                            driveStatus = DriveSyncStatus(enabled = false, scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_BACKUPS_BTN).assertDoesNotExist()
    }

    @Test
    fun driveUnavailableStrings_usePlainLanguageWithoutBuildJargon() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val offlineMsg = resources.getString(R.string.backup_drive_offline_oauth_disabled)
        val missingClientMsg = resources.getString(R.string.backup_drive_client_id_missing)

        assertTrue("Offline message must be non-blank", offlineMsg.isNotBlank())
        assertTrue("Missing client message must be non-blank", missingClientMsg.isNotBlank())
        assertFalse(
            "Offline message must not mention 'offline flavor': $offlineMsg",
            offlineMsg.contains("offline flavor", ignoreCase = true),
        )
        assertFalse(
            "Missing client message must not mention 'DRIVE_OAUTH_CLIENT_ID': $missingClientMsg",
            missingClientMsg.contains("DRIVE_OAUTH_CLIENT_ID"),
        )
        assertFalse(
            "Missing client message must not mention 'OAuth client ID': $missingClientMsg",
            missingClientMsg.contains("OAuth client ID", ignoreCase = true),
        )
    }

    @Test
    fun hubRestoreButtons_invokeAllThreeRestoreCallbacksDirectlyFromHub() {
        var fileClicks = 0
        var folderClicks = 0
        var driveClicks = 0

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsTestFixtures.previewMockupState(),
                    onClickRestoreFile = { fileClicks++ },
                    onClickRestoreFolder = { folderClicks++ },
                    onClickRestoreDrive = { driveClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_psmsbak_btn").performScrollTo().performClick()
        composeRule.onNodeWithTag("restore_saf_folder_btn").performScrollTo().performClick()
        composeRule.onNodeWithTag("restore_drive_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1, fileClicks)
        assertEquals(1, folderClicks)
        assertEquals(1, driveClicks)
        composeRule.onNodeWithText("Restore messages").assertIsDisplayed()
    }

    @Test
    fun hubCategoryCards_exposeButtonRoleWithOnClickLabelAndNoHeadingSemantics() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = BackupSettingsTestFixtures.previewMockupState())
            }
        }
        composeRule.waitForIdle()

        val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val noHeading = SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading)

        fun assertNoHeadingInSubtree(node: SemanticsNode) {
            assertFalse(
                "Clickable BackupHubCategoryCard must not define Heading semantics on card or descendants",
                SemanticsProperties.Heading in node.config,
            )
            node.children.forEach { child -> assertNoHeadingInSubtree(child) }
        }

        listOf(
            BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE,
            BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY,
            BackupHubTestTags.HUB_CARD_CONTENT_SELECTION,
            BackupHubTestTags.HUB_CARD_IMPORT_EXPORT,
        ).forEach { cardTag ->
            val card = composeRule.onNodeWithTag(cardTag)
            card
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(isButton)
                .assert(noHeading)
            val clickLabel = card.fetchSemanticsNode().config[SemanticsActions.OnClick].label
            assertFalse("Card $cardTag must expose non-blank onClickLabel", clickLabel.isNullOrBlank())
            assertNoHeadingInSubtree(composeRule.onNodeWithTag(cardTag, useUnmergedTree = true).fetchSemanticsNode())
        }
    }

    private class TestBackDispatcherOwner :
        OnBackPressedDispatcherOwner,
        LifecycleOwner {
        private val registry =
            LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
        override val lifecycle: Lifecycle = registry
        override val onBackPressedDispatcher = OnBackPressedDispatcher()
    }
}
