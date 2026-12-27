package com.mysmsapp.privatesms.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class SearchEmptyStateLiveRegionSemanticsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val now = 1_765_000_000_000L

    private val sampleVaultItem =
        MessageMetaRecord(
            messageMetaId = 901L,
            threadId = 91L,
            address = "+15551110901",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = now - 60_000L,
            isRead = true,
            displayTitle = "Private Clinic",
            previewSummary = "Encrypted lab report",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    private val sampleTrashedItem =
        MessageMetaRecord(
            messageMetaId = 902L,
            threadId = 92L,
            address = "+15551110902",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.TRASH_OWNED,
            originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = now - 120_000L,
            isRead = true,
            displayTitle = "Alice Receipt",
            previewSummary = "Invoice 902",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = now - 30_000L,
            purgeEligibleAtMillis = now + 86_400_000L,
        )

    @Test
    fun privateVaultNoResultsCard_exposesPoliteLiveRegionHeadingAndIndependentAction() {
        var clearClicks = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultNoResultsCard(onClearSearch = { clearClicks += 1 })
            }
        }
        composeRule.waitForIdle()

        val activity = composeRule.activity
        composeRule
            .onNodeWithTag("private_vault_no_results_state")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and
                    hasAnyAncestor(hasTestTag("private_vault_no_results_state")),
            ).assertIsDisplayed()

        composeRule
            .onNodeWithText(activity.getString(R.string.private_vault_no_results_title), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag("private_vault_clear_search_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        assertEquals(1, clearClicks)
    }

    @Test
    fun recycleBinNoResultsCard_exposesPoliteLiveRegionHeadingAndIndependentAction() {
        var resetClicks = 0

        composeRule.setContent {
            MySmsTheme {
                RecycleBinNoResultsCard(onResetFilters = { resetClicks += 1 })
            }
        }
        composeRule.waitForIdle()

        val activity = composeRule.activity
        composeRule
            .onNodeWithTag("recycle_bin_no_results_state")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and
                    hasAnyAncestor(hasTestTag("recycle_bin_no_results_state")),
            ).assertIsDisplayed()

        composeRule
            .onNodeWithText(activity.getString(R.string.recycle_bin_no_results_title), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag("recycle_bin_reset_filters_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        assertEquals(1, resetClicks)
    }

    @Test
    fun privateVaultLiveSearchZeroMatches_announcesPoliteEmptyStateAndRestoresOnClear() {
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(sampleVaultItem),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_search_input").performTextInput("zzzz_nomatch")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("private_vault_no_results_state").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("private_vault_no_results_state").assertIsDisplayed()
        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and
                    hasAnyAncestor(hasTestTag("private_vault_no_results_state")),
            ).assertIsDisplayed()

        composeRule
            .onNodeWithTag("private_vault_clear_search_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_item_901").assertIsDisplayed()
    }

    @Test
    fun recycleBinLiveSearchZeroMatches_announcesPoliteEmptyStateAndRestoresOnReset() {
        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = listOf(sampleTrashedItem),
                    nowMillis = now,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_search_input").performTextInput("zzzz_nomatch")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_no_results_state").assertIsDisplayed()
        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and
                    hasAnyAncestor(hasTestTag("recycle_bin_no_results_state")),
            ).assertIsDisplayed()

        composeRule
            .onNodeWithTag("recycle_bin_reset_filters_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("trash_item_902").assertIsDisplayed()
    }
}
