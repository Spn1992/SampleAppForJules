package com.mysmsapp.privatesms.feature.settings

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN72VaultAndRecycleBinCardSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun privateVaultDetailScreen_cardsUseNonNestedSiblingActionsAndSingleStopCheckbox() {
        val item = sampleVaultItem()
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(item),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertNoNestedInteractiveNodes()
        composeRule
            .onNodeWithTag("vault_item_701")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))

        composeRule
            .onNodeWithTag("unvault_btn_701")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Restore to Inbox, Legal Counsel")
        composeRule
            .onNodeWithTag("trash_vault_btn_701")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Move to Bin, Legal Counsel")

        composeRule.onNodeWithTag("private_vault_select_btn").performClick()
        composeRule.waitForIdle()

        assertNoNestedInteractiveNodes()
        val vaultCard = composeRule.onNodeWithTag("vault_item_701")
        vaultCard
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assertIsOff()
        assertSingleToggleableNode()

        vaultCard.performClick()
        composeRule.waitForIdle()
        vaultCard
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assertIsOn()
    }

    @Test
    fun recycleBinDetailScreen_omitsNoOpOnClickOutsideSelectionModeAndUsesSingleStopCheckboxInSelectionMode() {
        val now = 1_760_000_000_000L
        val item = sampleTrashItem(now)
        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = listOf(item),
                    nowMillis = now,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertNoNestedInteractiveNodes()
        composeRule
            .onNodeWithTag("trash_item_801")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))

        composeRule
            .onNodeWithTag("restore_inbox_btn_801")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Restore to Inbox, Utility Bill")
        composeRule
            .onNodeWithTag("restore_vault_btn_801")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Restore to Vault, Utility Bill")
        composeRule
            .onNodeWithTag("delete_forever_btn_801")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Delete Forever, Utility Bill")

        val longClick =
            composeRule
                .onNodeWithTag("trash_item_801")
                .fetchSemanticsNode()
                .config[SemanticsActions.OnLongClick]
        assertTrue(longClick.action?.invoke() == true)
        composeRule.waitForIdle()

        assertNoNestedInteractiveNodes()
        composeRule
            .onNodeWithTag("trash_item_801")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assertIsOn()
        assertSingleToggleableNode()
    }

    @Test
    fun privateVaultDetailScreen_blankTitleFallsBackToVisibleButtonLabels() {
        val item = sampleVaultItem().copy(displayTitle = "   ", address = "")
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(item),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertButtonFallsBackToVisibleLabel(tag = "unvault_btn_701", expectedLabel = "Restore to Inbox")
        assertButtonFallsBackToVisibleLabel(tag = "trash_vault_btn_701", expectedLabel = "Move to Bin")
    }

    @Test
    fun recycleBinDetailScreen_blankTitleFallsBackToVisibleButtonLabels() {
        val now = 1_760_000_000_000L
        val item = sampleTrashItem(now).copy(displayTitle = "   ")
        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = listOf(item),
                    nowMillis = now,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertButtonFallsBackToVisibleLabel(tag = "restore_inbox_btn_801", expectedLabel = "Restore to Inbox")
        assertButtonFallsBackToVisibleLabel(tag = "restore_vault_btn_801", expectedLabel = "Restore to Vault")
        assertButtonFallsBackToVisibleLabel(tag = "delete_forever_btn_801", expectedLabel = "Delete Forever")
    }

    private fun assertButtonFallsBackToVisibleLabel(
        tag: String,
        expectedLabel: String,
    ) {
        val nodeInteraction = composeRule.onNodeWithTag(tag).assertIsDisplayed()
        nodeInteraction.assertTextEquals(expectedLabel)
        assertNull(
            "Blank displayTitle must omit contentDescription override so visible label is used (WCAG G211)",
            nodeInteraction.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription),
        )
    }

    private fun sampleVaultItem() =
        MessageMetaRecord(
            messageMetaId = 701L,
            threadId = 10L,
            address = "+15551234567",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = MessageStorageState.VAULT_OWNED,
            timestampMillis = 1_760_000_000_000L,
            isRead = true,
            displayTitle = "Legal Counsel",
            previewSummary = "NDA signed copy",
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            attachmentCount = 0,
            mmsPhotoCount = 0,
        )

    private fun sampleTrashItem(now: Long) =
        MessageMetaRecord(
            messageMetaId = 801L,
            threadId = 20L,
            address = "+15557654321",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.TRASH_OWNED,
            originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = now,
            isRead = true,
            displayTitle = "Utility Bill",
            previewSummary = "Monthly statement",
            trashedAtMillis = now,
            purgeEligibleAtMillis = now + 20L * 86_400_000L,
            attachmentCount = 0,
            mmsPhotoCount = 0,
        )

    private fun assertSingleToggleableNode() {
        val toggleables =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState), useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertEquals(1, toggleables.size)
    }

    private fun assertNoNestedInteractiveNodes() {
        checkNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode())
        checkNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())
    }

    private fun checkNoNestedInteractiveNodes(root: SemanticsNode) {
        fun SemanticsNode.isInteractive(): Boolean = SemanticsActions.OnClick in config || SemanticsProperties.ToggleableState in config

        fun walk(
            node: SemanticsNode,
            interactiveAncestor: SemanticsNode?,
        ) {
            val currentIsInteractive = node.isInteractive()
            if (currentIsInteractive && interactiveAncestor != null) {
                fail(
                    "Nested interactive semantics node ${node.config} found inside ancestor ${interactiveAncestor.config}",
                )
            }
            val nextAncestor = if (currentIsInteractive) node else interactiveAncestor
            node.children.forEach { child -> walk(child, nextAncestor) }
        }

        walk(root, interactiveAncestor = null)
    }
}
