package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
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
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertSelectableGroupChildrenAreSelectable
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderPalette
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN651CustomFolderReflowAndSemanticsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun settingsCustomFolderRow_reflowsAt320dpAnd200PercentScaleWithoutTruncatingFolderName() {
        var containerWidthDp by mutableStateOf(320.dp)
        var activeFontScale by mutableStateOf(1.0f)
        val folder =
            CustomFolderSummary(
                folderId = "tax-bills",
                displayName = "Important Tax Receipts & Utility Bills",
                iconKey = "receipt",
                accentColorKey = "teal",
                sortOrder = 1,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = activeFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(containerWidthDp).testTag(CONTAINER_TAG)) {
                        SettingsCustomFolderRow(
                            folder = folder,
                            canMoveUp = true,
                            canMoveDown = true,
                            isDarkTheme = false,
                            onMoveUp = {},
                            onMoveDown = {},
                            onEdit = {},
                            onDelete = {},
                        )
                    }
                }
            }
        }

        val configs =
            listOf(
                320.dp to 1.0f,
                320.dp to 2.0f,
                360.dp to 2.0f,
            )

        for ((widthDp, fontScale) in configs) {
            containerWidthDp = widthDp
            activeFontScale = fontScale
            composeRule.waitForIdle()
            assertCustomFolderRowReflowsCleanly(
                folderId = folder.folderId,
                caseLabel = "${widthDp.value.toInt()}dp/${fontScale}f",
            )
        }
    }

    private fun assertCustomFolderRowReflowsCleanly(
        folderId: String,
        caseLabel: String,
    ) {
        val containerBounds = composeRule.onNodeWithTag(CONTAINER_TAG).fetchSemanticsNode().boundsInRoot
        val labelNode = composeRule.onNodeWithTag(SettingsTestTags.customFolderLabel(folderId))
        labelNode.assertIsDisplayed()
        val labelSemantics = labelNode.fetchSemanticsNode()
        val labelBounds = labelSemantics.boundsInRoot

        assertTrue(
            "Expected folder label within container bounds at $caseLabel (label=$labelBounds, container=$containerBounds)",
            labelBounds.left >= containerBounds.left - 1f && labelBounds.right <= containerBounds.right + 1f,
        )
        assertTrue(
            "Expected folder label to span majority of width at $caseLabel (label=$labelBounds, container=$containerBounds)",
            labelBounds.width >= containerBounds.width * 0.70f,
        )

        val layoutResults = mutableListOf<TextLayoutResult>()
        val getTextLayoutAction = labelSemantics.config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertNotNull("Expected GetTextLayoutResult action on folder label at $caseLabel", getTextLayoutAction)
        getTextLayoutAction!!.action?.invoke(layoutResults)
        assertTrue("Expected non-empty TextLayoutResult at $caseLabel", layoutResults.isNotEmpty())
        assertFalse(
            "Expected folder name to wrap without truncation at $caseLabel",
            layoutResults.first().hasVisualOverflow,
        )

        val actionTags =
            listOf(
                SettingsTestTags.moveFolderUpButton(folderId),
                SettingsTestTags.moveFolderDownButton(folderId),
                SettingsTestTags.renameFolderButton(folderId),
                SettingsTestTags.deleteFolderButton(folderId),
            )
        for (tag in actionTags) {
            val actionNode = composeRule.onNodeWithTag(tag)
            actionNode
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            val actionBounds = actionNode.fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Expected $tag within container bounds at $caseLabel (action=$actionBounds, container=$containerBounds)",
                actionBounds.left >= containerBounds.left - 1f && actionBounds.right <= containerBounds.right + 1f,
            )
            assertTrue(
                "Expected $tag below folder label without overlap at $caseLabel (label=$labelBounds, action=$actionBounds)",
                actionBounds.top >= labelBounds.bottom - 1f,
            )
        }
    }

    @Test
    fun customFolderAppearancePicker_hasNoHorizontalScrollAndWrapsWithin320dpAt200PercentScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(
                        modifier =
                            Modifier
                                .width(320.dp)
                                .verticalScroll(rememberScrollState())
                                .testTag(CONTAINER_TAG),
                    ) {
                        Column {
                            CustomFolderAppearancePicker(
                                selectedIconKey = null,
                                selectedAccentColorKey = null,
                                onSelectIconKey = {},
                                onSelectAccentColorKey = {},
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val root = composeRule.onRoot().fetchSemanticsNode()
        assertNoHorizontalScrollDescendants(root)

        val containerBounds = composeRule.onNodeWithTag(CONTAINER_TAG).fetchSemanticsNode().boundsInRoot

        val iconTops = mutableSetOf<Int>()
        val iconKeys = listOf<String?>(null) + CustomFolderPalette.iconOptions.map { it.key }
        iconKeys.forEach { key ->
            val bounds = composeRule.onNodeWithTag(SettingsTestTags.folderIconOption(key)).fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Expected icon option '$key' within 320dp bounds (option=$bounds, container=$containerBounds)",
                bounds.left >= containerBounds.left - 1f && bounds.right <= containerBounds.right + 1f,
            )
            iconTops += bounds.top.toInt()
        }
        assertTrue("Expected icon options to wrap across multiple rows at 320dp (rows=$iconTops)", iconTops.size > 1)

        val colorTops = mutableSetOf<Int>()
        val accentKeys = listOf<String?>(null) + CustomFolderPalette.accentOptions.map { it.key }
        accentKeys.forEach { key ->
            val bounds = composeRule.onNodeWithTag(SettingsTestTags.folderAccentOption(key)).fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Expected accent option '$key' within 320dp bounds (option=$bounds, container=$containerBounds)",
                bounds.left >= containerBounds.left - 1f && bounds.right <= containerBounds.right + 1f,
            )
            colorTops += bounds.top.toInt()
        }
        assertTrue("Expected accent color options to wrap across multiple rows at 320dp (rows=$colorTops)", colorTops.size > 1)
    }

    @Test
    fun createCustomFolderDialog_exposesHeadingSemanticsGroupLabelsAndOptionSelectionState() {
        composeRule.setContent {
            MySmsTheme {
                CreateCustomFolderDialog(
                    customFolders = emptyList(),
                    onDismiss = {},
                    onCreate = {},
                    onCreateWithStyle = { _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodes(isRoot()).fetchSemanticsNodes().forEach { root ->
            assertNoHorizontalScrollDescendants(root)
        }

        assertAppearancePickerSectionSemantics(
            headingLabel = "Folder icon",
            groupTag = SettingsTestTags.SETTINGS_CUSTOM_FOLDER_ICON_GROUP,
            expectedOptionCount = 1 + CustomFolderPalette.iconOptions.size,
        )
        assertAppearancePickerSectionSemantics(
            headingLabel = "Accent color",
            groupTag = SettingsTestTags.SETTINGS_CUSTOM_FOLDER_COLOR_GROUP,
            expectedOptionCount = 1 + CustomFolderPalette.accentOptions.size,
        )

        val noIconNode = composeRule.onNodeWithTag(SettingsTestTags.folderIconOption(null))
        val vipIconNode = composeRule.onNodeWithTag(SettingsTestTags.folderIconOption("star"))
        assertRadioOptionSemantics(noIconNode, "Folder icon: No icon", selected = true)
        assertRadioOptionSemantics(vipIconNode, "Folder icon: VIP", selected = false)

        val defaultColorNode = composeRule.onNodeWithTag(SettingsTestTags.folderAccentOption(null))
        val amberColorNode = composeRule.onNodeWithTag(SettingsTestTags.folderAccentOption("amber"))
        assertRadioOptionSemantics(defaultColorNode, "Accent color: Default color", selected = true)
        assertRadioOptionSemantics(amberColorNode, "Accent color: Amber", selected = false)

        vipIconNode.performScrollTo().performClick()
        amberColorNode.performScrollTo().performClick()
        composeRule.waitForIdle()

        assertRadioOptionSemantics(vipIconNode, "Folder icon: VIP", selected = true)
        assertRadioOptionSemantics(noIconNode, "Folder icon: No icon", selected = false)
        assertRadioOptionSemantics(amberColorNode, "Accent color: Amber", selected = true)
        assertRadioOptionSemantics(defaultColorNode, "Accent color: Default color", selected = false)

        composeRule.onAllNodes(isRoot()).fetchSemanticsNodes().forEach { updatedRoot ->
            updatedRoot.assertSelectableGroupChildrenAreSelectable()
            updatedRoot.assertClickableNodesHaveRole()
        }
    }

    private fun assertAppearancePickerSectionSemantics(
        headingLabel: String,
        groupTag: String,
        expectedOptionCount: Int,
    ) {
        composeRule
            .onNodeWithText(headingLabel)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        val groupNode = composeRule.onNodeWithTag(groupTag)
        groupNode
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
            .assertContentDescriptionEquals(headingLabel)
        val collectionInfo = groupNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.CollectionInfo)
        assertNotNull("Expected CollectionInfo on $groupTag", collectionInfo)
        assertEquals(1, collectionInfo!!.rowCount)
        assertEquals(expectedOptionCount, collectionInfo.columnCount)
    }

    private fun assertRadioOptionSemantics(
        node: androidx.compose.ui.test.SemanticsNodeInteraction,
        expectedContentDescription: String,
        selected: Boolean,
    ) {
        node
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertContentDescriptionEquals(expectedContentDescription)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    if (selected) "Selected" else "Not selected",
                ),
            )
        if (selected) {
            node.assertIsSelected()
        } else {
            node.assertIsNotSelected()
        }
    }

    private fun assertNoHorizontalScrollDescendants(node: SemanticsNode) {
        assertFalse(
            "Expected no nested horizontal scrolling inside custom folder appearance picker (node=${node.config})",
            SemanticsProperties.HorizontalScrollAxisRange in node.config,
        )
        node.children.forEach { child -> assertNoHorizontalScrollDescendants(child) }
    }

    private companion object {
        const val CONTAINER_TAG = "custom_folder_reflow_container"
    }
}
