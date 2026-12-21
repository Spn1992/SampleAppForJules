package com.mysmsapp.privatesms.feature.inbox

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import org.junit.Assert.assertEquals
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
class WaveN72InboxSelectableAndRoleSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun threadGalleryFileItemCard_unifiesSelectedSemanticsAndSeparatesShowInChatSibling() {
        var selectionMode by mutableStateOf(false)
        var selected by mutableStateOf(false)
        var fileClicks = 0
        var showInChatClicks = 0
        composeRule.setContent {
            MySmsTheme {
                ThreadGalleryFileItemCard(
                    item = sampleFileItem(),
                    index = 0,
                    isSelectionMode = selectionMode,
                    isSelected = selected,
                    selectedStateLabel = "Selected",
                    notSelectedStateLabel = "Not selected",
                    onToggleSelect = {
                        selectionMode = true
                        selected = !selected
                    },
                    onFileClick = { fileClicks++ },
                    onShowInChat = { showInChatClicks++ },
                )
            }
        }
        composeRule.waitForIdle()
        assertNoNestedInteractiveNodes()
        val itemNode = composeRule.onNodeWithTag("thread_gallery_file_item_0")
        itemNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))

        val nestedShowInChat =
            hasTestTag("thread_gallery_file_show_in_chat_0") and hasAnyAncestor(hasTestTag("thread_gallery_file_item_0"))
        composeRule.onNode(nestedShowInChat).assertDoesNotExist()
        composeRule
            .onNodeWithTag("thread_gallery_file_show_in_chat_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, showInChatClicks)
        assertEquals(0, fileClicks)

        selectionMode = true
        selected = false
        composeRule.waitForIdle()
        assertNoNestedInteractiveNodes()
        itemNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsNotSelected()
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not selected"))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
            .performClick()
        composeRule.waitForIdle()
        itemNode
            .assertIsSelected()
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Selected"))
    }

    @Test
    fun threadGalleryStorageSummaryCard_sortToggleUsesButtonRoleWithoutNotSelectedSemantics() {
        composeRule.setContent {
            var sortOrder by remember { mutableStateOf(ThreadGallerySortOrder.NEWEST_FIRST) }
            MySmsTheme {
                ThreadGalleryStorageSummaryCard(
                    summary =
                        ThreadGalleryStorageSummary(
                            totalBytes = 1_572_864L,
                            filesBytes = 1_572_864L,
                            filesCount = 2,
                        ),
                    sortOrder = sortOrder,
                    onToggleSortOrder = {
                        sortOrder =
                            if (sortOrder == ThreadGallerySortOrder.NEWEST_FIRST) {
                                ThreadGallerySortOrder.LARGEST_FIRST
                            } else {
                                ThreadGallerySortOrder.NEWEST_FIRST
                            }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val sortButton = composeRule.onNodeWithTag("thread_gallery_sort_toggle")
        sortButton
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
        assertEquals(
            "Sort by largest first",
            sortButton.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )

        sortButton.performClick()
        composeRule.waitForIdle()

        sortButton
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
        assertEquals(
            "Sort by newest",
            sortButton.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
    }

    @Test
    fun customFolderPickerOverlay_scrimExposesButtonRoleAndLocalizedDismissLabel() {
        var dismissed = false
        composeRule.setContent {
            MySmsTheme {
                CustomFolderPickerOverlay(
                    existingFolders = listOf("Bills"),
                    selectedFolderName = null,
                    onSelectFolder = {},
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_folder_picker_overlay").assertIsDisplayed()
        val scrim = composeRule.onNodeWithTag("custom_folder_picker_scrim")
        scrim
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals(
            "Dismiss folder picker",
            scrim.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )

        val clickAction = scrim.fetchSemanticsNode().config[SemanticsActions.OnClick]
        assertTrue(clickAction.action?.invoke() == true)
        assertTrue(dismissed)
    }

    private fun sampleFileItem() =
        ThreadGalleryFileItem(
            messageId = "mms-72",
            part =
                ThreadMmsPart(
                    partId = 72L,
                    contentType = "application/pdf",
                    partUri = Uri.parse("content://mms/part/72"),
                    filename = "statement.pdf",
                ),
            timestampEpochMs = 1_760_000_000_000L,
            displayName = "statement.pdf",
            typeLabel = "PDF",
            sizeBytes = 512_000L,
        )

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
