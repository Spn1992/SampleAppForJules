package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.R
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackupRecoveryAuthErrorBannerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun backupRecoveryAuthErrorBanner_nullCallbacks_omitsActionContainerAndMergesDescendants() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val setupPinLabel = app.getString(R.string.backup_setup_vault_pin)
        val dismissLabel = app.getString(R.string.backup_status_dismiss)

        composeRule.setContent {
            MySmsTheme {
                BackupRecoveryAuthErrorBanner(
                    errorMessage = "Vault authentication is unavailable on this device.",
                    onSetupVaultPinForRecovery = null,
                    onDismiss = null,
                    bannerTestTag = "test_recovery_error_banner",
                )
            }
        }
        composeRule.waitForIdle()

        val bannerNode =
            composeRule
                .onNodeWithTag("test_recovery_error_banner")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
                .fetchSemanticsNode()

        // AccessibleStatusBanner sets mergeDescendants = (actionsContent == null), so when
        // actionsContent is null the banner has no separate child semantics nodes or click actions.
        assertTrue(
            "Expected merged banner with no separate action descendants when both callbacks are null",
            bannerNode.children.isEmpty(),
        )
        composeRule.onNodeWithText("Vault authentication is unavailable on this device.").assertIsDisplayed()
        composeRule.onAllNodes(hasClickAction()).assertCountEquals(0)
        composeRule.onAllNodesWithText(setupPinLabel).assertCountEquals(0)
        composeRule.onAllNodesWithText(dismissLabel).assertCountEquals(0)
    }

    @Test
    fun backupRecoveryAuthErrorBanner_nullTagsAndCallbacksProvided_skipsTestTagsAndInvokesCallbacks() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val setupPinLabel = app.getString(R.string.backup_setup_vault_pin)
        val dismissLabel = app.getString(R.string.backup_status_dismiss)
        var setupPinClicked = false
        var dismissClicked = false

        composeRule.setContent {
            MySmsTheme {
                BackupRecoveryAuthErrorBanner(
                    errorMessage = "Set up a Vault PIN to continue.",
                    onSetupVaultPinForRecovery = { setupPinClicked = true },
                    onDismiss = { dismissClicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        val setupButtonNode =
            composeRule
                .onNodeWithText(setupPinLabel)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertNull(
            "Setup Vault PIN button should skip Modifier.testTag when tag is null",
            setupButtonNode.config.getOrNull(SemanticsProperties.TestTag),
        )

        val dismissButtonNode =
            composeRule
                .onNodeWithText(dismissLabel)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertNull(
            "Dismiss button should skip Modifier.testTag when tag is null",
            dismissButtonNode.config.getOrNull(SemanticsProperties.TestTag),
        )

        composeRule.onNodeWithText(setupPinLabel).performClick()
        composeRule.onNodeWithText(dismissLabel).performClick()
        composeRule.waitForIdle()

        assertTrue(setupPinClicked)
        assertTrue(dismissClicked)
    }
}
