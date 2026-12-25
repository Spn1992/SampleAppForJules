package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN635CustomFolderCustomizationAndReorderTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun createCustomFolderDialog_allowsSelectingIconAndAccentColor() {
        var createdName: String? = null
        var createdIcon: String? = null
        var createdAccent: String? = null

        composeRule.setContent {
            MySmsTheme {
                CreateCustomFolderDialog(
                    customFolders = emptyList(),
                    onDismiss = {},
                    onCreate = { createdName = it },
                    onCreateWithStyle = { name, icon, accent ->
                        createdName = name
                        createdIcon = icon
                        createdAccent = accent
                    },
                )
            }
        }

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).performTextInput("VIP")
        composeRule
            .onNodeWithTag(SettingsTestTags.folderIconOption("star"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(SettingsTestTags.folderAccentOption("amber"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON).performClick()

        assertEquals("VIP", createdName)
        assertEquals("star", createdIcon)
        assertEquals("amber", createdAccent)
    }

    @Test
    fun renameCustomFolderDialog_savesStyleChangeWithoutNameChange() {
        var updatedId: String? = null
        var updatedIcon: String? = null
        var updatedAccent: String? = null
        val folder =
            CustomFolderSummary(
                folderId = "f-1",
                displayName = "Work",
                iconKey = "work",
                accentColorKey = "blue",
                sortOrder = 0,
            )

        composeRule.setContent {
            MySmsTheme {
                RenameCustomFolderDialog(
                    folder = folder,
                    customFolders = listOf(folder),
                    onDismiss = {},
                    onRename = { _, _ -> },
                    onUpdateFolder = { id, _, _, icon, accent ->
                        updatedId = id
                        updatedIcon = icon
                        updatedAccent = accent
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.folderIconOption("finance"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(SettingsTestTags.folderAccentOption("teal"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CONFIRM_BUTTON).performClick()

        assertEquals("f-1", updatedId)
        assertEquals("finance", updatedIcon)
        assertEquals("teal", updatedAccent)
    }

    @Test
    fun smartSortingCard_rendersAccessible48dpReorderControlsAndInvokesCallback() {
        val moves = mutableListOf<Pair<String, Boolean>>()
        val folders =
            listOf(
                CustomFolderSummary(
                    folderId = "f-1",
                    displayName = "Work",
                    iconKey = "work",
                    accentColorKey = "blue",
                    sortOrder = 0,
                ),
                CustomFolderSummary(
                    folderId = "f-2",
                    displayName = "Travel",
                    iconKey = "travel",
                    accentColorKey = "teal",
                    sortOrder = 1,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsSmartSortingCard(
                        savedMoveRules = emptyList(),
                        customFolders = folders,
                        onDeleteMoveRule = {},
                        onDeleteCustomFolder = { _, _ -> },
                        onRenameCustomFolder = { _, _ -> },
                        onResortAllMessages = {},
                        onMoveCustomFolder = { id, moveUp -> moves += id to moveUp },
                        initialExpanded = true,
                    )
                }
            }
        }

        val firstUp = composeRule.onNodeWithTag(SettingsTestTags.moveFolderUpButton("f-1"))
        val firstDown = composeRule.onNodeWithTag(SettingsTestTags.moveFolderDownButton("f-1"))
        val secondUp = composeRule.onNodeWithTag(SettingsTestTags.moveFolderUpButton("f-2"))
        val secondDown = composeRule.onNodeWithTag(SettingsTestTags.moveFolderDownButton("f-2"))

        firstUp.assertIsDisplayed().assertIsNotEnabled().assertContentDescriptionEquals("Move Work up")
        firstDown.assertIsDisplayed().assertIsEnabled().assertContentDescriptionEquals("Move Work down")
        secondUp.assertIsDisplayed().assertIsEnabled().assertContentDescriptionEquals("Move Travel up")
        secondDown.assertIsDisplayed().assertIsNotEnabled().assertContentDescriptionEquals("Move Travel down")

        val downBounds = firstDown.getUnclippedBoundsInRoot()
        assertTrue(
            "Move Down touch target width must be >= 48dp",
            (downBounds.right - downBounds.left) >= 48.dp,
        )
        assertTrue(
            "Move Down touch target height must be >= 48dp",
            (downBounds.bottom - downBounds.top) >= 48.dp,
        )

        firstDown.performClick()
        secondUp.performClick()
        assertEquals(listOf("f-1" to false, "f-2" to true), moves)
    }
}
