package com.mysmsapp.privatesms.feature.settings

import android.app.Application
import android.os.Build
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN488VaultAndBinEmptyLiveRegionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun privateVaultEmptyStateCard_exposesPoliteLiveRegionAndHeading() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = emptyList(),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("private_vault_empty_state")
            .assertIsDisplayed()

        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and
                    hasAnyAncestor(hasTestTag("private_vault_empty_state")),
            ).assertIsDisplayed()

        composeRule
            .onNodeWithText(app.getString(R.string.vault_detail_empty_title), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun recycleBinEmptyStateCard_exposesPoliteLiveRegionAndHeading() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = emptyList(),
                    nowMillis = 1_765_000_000_000L,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("recycle_bin_empty_state")
            .assertIsDisplayed()

        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and
                    hasAnyAncestor(hasTestTag("recycle_bin_empty_state")),
            ).assertIsDisplayed()

        composeRule
            .onNodeWithText(app.getString(R.string.bin_detail_empty_title), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }
}
