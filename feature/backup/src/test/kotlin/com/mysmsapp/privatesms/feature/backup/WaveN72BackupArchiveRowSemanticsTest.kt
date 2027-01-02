package com.mysmsapp.privatesms.feature.backup

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.ui.DriveRestorePickerBottomSheet
import org.junit.Assert.assertEquals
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
class WaveN72BackupArchiveRowSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun driveRestorePickerRow_separatesRadioButtonNodeFromSiblingDeleteIconButton() {
        var deletedId: String? = null
        composeRule.setContent {
            MySmsTheme {
                DriveRestorePickerBottomSheet(
                    archives = sampleArchives(),
                    isLoading = false,
                    errorMessage = null,
                    onDismiss = {},
                    onContinueWithArchive = {},
                    onRetry = {},
                    onRestoreLocalInstead = {},
                    onDeleteArchive = { deletedId = it.fileId },
                )
            }
        }
        composeRule.waitForIdle()

        assertNoNestedInteractiveNodes()
        composeRule
            .onNodeWithTag("drive_archive_row_arc-1")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("drive_archive_row_arc-2")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNode(
                hasTestTag("drive_archive_overflow_btn_arc-2") and
                    hasAnyAncestor(hasTestTag("drive_archive_row_arc-2")),
            ).assertDoesNotExist()

        composeRule
            .onNodeWithTag("drive_archive_overflow_btn_arc-2")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("drive_archive_delete_btn_arc-2")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("drive_delete_single_confirm_dialog").assertIsDisplayed()
        composeRule
            .onNodeWithTag("drive_delete_single_confirm_btn")
            .assertContentDescriptionEquals("Delete: Delete cloud backup?")
            .performClick()
        composeRule.waitForIdle()
        assertEquals("arc-2", deletedId)
        composeRule.onNodeWithTag("drive_archive_row_arc-1").assertIsSelected()
    }

    private fun sampleArchives() =
        listOf(
            DriveRemoteArchive(
                fileId = "arc-1",
                name = "sms-backup-20261220.psmsbak",
                sizeBytes = 4_096_000L,
                createdTimeEpochMs = 1_797_724_800_000L,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            ),
            DriveRemoteArchive(
                fileId = "arc-2",
                name = "sms-backup-20261219.psmsbak",
                sizeBytes = 3_072_000L,
                createdTimeEpochMs = 1_797_638_400_000L,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            ),
        )

    private fun assertNoNestedInteractiveNodes() {
        checkNoNestedInteractiveNodes(
            composeRule.onNodeWithTag("drive_restore_picker_modal", useUnmergedTree = false).fetchSemanticsNode(),
        )
        checkNoNestedInteractiveNodes(
            composeRule.onNodeWithTag("drive_restore_picker_modal", useUnmergedTree = true).fetchSemanticsNode(),
        )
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
