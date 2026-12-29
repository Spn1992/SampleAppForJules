package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertNoNestedInteractiveNodes
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class DefaultSmsRoleBannerDisclosureSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun offboardingGuardBanner_singleDisclosureTriggerExposesStateTransitions() {
        composeRule.setContent {
            MySmsTheme {
                DefaultSmsRoleBanner(
                    isDefaultSmsApp = true,
                    inventory =
                        VaultTrashInventory(
                            vaultConversationCount = 2,
                            vaultMessageCount = 5,
                            vaultMmsPhotoCount = 0,
                            isVaultBiometricLocked = false,
                            recycleBinMessageCount = 1,
                            recycleBinMmsCount = 0,
                            recycleBinLeadItemTitle = null,
                            hiddenThreads = emptyList(),
                        ),
                    onOpenGuidedOffboarding = {},
                    onRequestDefaultSmsRole = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertSemanticsInvariants()

        // Summary row must not expose a duplicate clickable disclosure trigger.
        composeRule
            .onNodeWithText("2 vault · 1 trash")
            .assertIsDisplayed()
            .assertHasNoClickAction()

        val toggle = composeRule.onNodeWithTag("role_banner_offboarding_toggle_btn")
        toggle
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        assertEquals(
            "Collapsed",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        composeRule.onNodeWithTag("role_banner_offboarding_details").assertDoesNotExist()

        toggle.performClick()
        composeRule.waitForIdle()
        assertSemanticsInvariants()

        assertEquals(
            "Expanded",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        composeRule.onNodeWithTag("role_banner_offboarding_details").assertIsDisplayed()

        toggle.performClick()
        composeRule.waitForIdle()
        assertSemanticsInvariants()

        assertEquals(
            "Collapsed",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        composeRule.onNodeWithTag("role_banner_offboarding_details").assertDoesNotExist()
    }

    private fun assertSemanticsInvariants() {
        val mergedRoot = composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode()
        val unmergedRoot = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        mergedRoot.assertNoNestedInteractiveNodes()
        unmergedRoot.assertNoNestedInteractiveNodes()
        mergedRoot.assertClickableNodesHaveRole()
    }
}
