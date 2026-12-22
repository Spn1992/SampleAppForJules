package com.mysmsapp.privatesms.feature.compose

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertNoNestedInteractiveNodes
import com.mysmsapp.privatesms.core.designsystem.component.assertVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeSemanticsAndControlsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recipientInputChip_removableExposesSingleRemoveActionWithoutNestedInteractiveNodes() {
        var removedPhone: String? = null
        composeRule.setContent {
            MySmsTheme {
                ComposeRecipientChipsField(
                    selectedRecipients = listOf(SelectedRecipientChip(phoneNumber = "+15551234567", displayName = "Priya Verma")),
                    queryText = "",
                    isEditingScheduledSms = false,
                    isError = false,
                    onQueryChange = {},
                    onCommitQuery = {},
                    onRemoveRecipient = { removedPhone = it },
                    onPickContactClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertTreeSemanticsClean()

        composeRule
            .onNodeWithTag(ComposeTestTags.recipientChip(0))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))

        val removeButton = composeRule.onNodeWithTag(ComposeTestTags.recipientChipRemove(0))
        removeButton
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        assertEquals("+15551234567", removedPhone)
    }

    @Test
    fun recipientInputChip_lockedIsNotExposedAsClickableControl() {
        composeRule.setContent {
            MySmsTheme {
                ComposeRecipientChipsField(
                    selectedRecipients = listOf(SelectedRecipientChip(phoneNumber = "+15551234567", displayName = "Priya Verma")),
                    queryText = "",
                    isEditingScheduledSms = true,
                    isError = false,
                    onQueryChange = {},
                    onCommitQuery = {},
                    onRemoveRecipient = {},
                    onPickContactClick = {},
                    isLocked = true,
                )
            }
        }
        composeRule.waitForIdle()

        assertTreeSemanticsClean()

        composeRule
            .onNodeWithTag(ComposeTestTags.recipientChip(0))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))
        composeRule.onNodeWithTag(ComposeTestTags.recipientChipRemove(0)).assertDoesNotExist()
    }

    @Test
    fun recipientInputChip_preservesTouchTargetsInAmoledTheme() {
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.AMOLED) {
                ComposeRecipientChipsField(
                    selectedRecipients = listOf(SelectedRecipientChip(phoneNumber = "+15551234567", displayName = "Priya Verma")),
                    queryText = "",
                    isEditingScheduledSms = false,
                    isError = false,
                    onQueryChange = {},
                    onCommitQuery = {},
                    onRemoveRecipient = {},
                    onPickContactClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertTreeSemanticsClean()
        composeRule
            .onNodeWithTag(ComposeTestTags.recipientChip(0))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ComposeTestTags.recipientChipRemove(0))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
    }

    @Test
    fun sendSimPickerOptionRow_declaresButtonRoleAndPreservesSlotBadgeAndCarrierText() {
        var selectedSubId: Int? = null
        composeRule.setContent {
            MySmsTheme {
                ComposeSendSimPickerSheet(
                    availableSims = sampleSims(),
                    simHighlightColors = emptyMap(),
                    onSelectSim = { selectedSubId = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertNodesSemanticsClean(
            ComposeTestTags.sendSimPickerOption(101),
            ComposeTestTags.sendSimPickerOption(202),
            ComposeTestTags.SEND_SIM_PICKER_CANCEL_BUTTON,
        )

        val sim1Node = composeRule.onNodeWithTag(ComposeTestTags.sendSimPickerOption(101))
        sim1Node
            .assertIsDisplayed()
            .assertHeightIsAtLeast(56.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))

        val sim1Semantics = sim1Node.fetchSemanticsNode()
        sim1Semantics.assertVoiceLabelAndToggleSemantics()
        val mergedTexts =
            sim1Semantics.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertTrue("Expected slotBadge 'SIM 1' in merged text, got $mergedTexts", mergedTexts.contains("SIM 1"))
        assertTrue("Expected carrierText 'Jio' in merged text, got $mergedTexts", mergedTexts.contains("Jio"))
        assertTrue(
            "Expected onClickLabel to describe sending with SIM, got ${sim1Semantics.config[SemanticsActions.OnClick].label}",
            sim1Semantics.config[SemanticsActions.OnClick]
                .label
                .orEmpty()
                .contains("SIM 1"),
        )

        sim1Node.performClick()
        assertEquals(101, selectedSubId)
    }

    private fun sampleSims(): List<ActiveSimSlot> =
        listOf(
            ActiveSimSlot(
                subscriptionId = 101,
                simSlotIndex = 0,
                carrierName = "Jio",
                displayName = "Jio 4G",
                iconTintArgb = 0xFF00796B.toInt(),
            ),
            ActiveSimSlot(
                subscriptionId = 202,
                simSlotIndex = 1,
                carrierName = "Airtel",
                displayName = "Airtel",
                iconTintArgb = 0xFFAD1457.toInt(),
            ),
        )

    private fun assertNodesSemanticsClean(vararg tags: String) {
        tags.forEach { tag ->
            composeRule.onNodeWithTag(tag, useUnmergedTree = false).fetchSemanticsNode().apply {
                assertNoNestedInteractiveNodes()
                assertClickableNodesHaveRole()
            }
            composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().apply {
                assertNoNestedInteractiveNodes()
                assertClickableNodesHaveRole()
            }
        }
    }

    private fun assertTreeSemanticsClean() {
        composeRule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes().forEach { root ->
            root.assertNoNestedInteractiveNodes()
            root.assertClickableNodesHaveRole()
        }
        composeRule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach { root ->
            root.assertNoNestedInteractiveNodes()
            root.assertClickableNodesHaveRole()
        }
    }
}
