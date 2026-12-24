package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.OemSkin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w480dp-h800dp-xxhdpi")
class RestrictedSettingsUnlockGuideDiagramTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val longAppName = "MySMSApp Private Encrypted Messaging Suite With Very Long Name"

    @Test
    fun diagram_normalWidth_usesSingleLineCompactRowAndKeepsVerifiedBadgeInBounds() {
        renderChecklist(containerWidth = 440.dp, fontScale = 1.0f)

        val diagramNode = composeRule.onNodeWithTag(UnlockGuideTestTags.APP_INFO_DIAGRAM)
        diagramNode.assertIsDisplayed()
        assertMergedDescriptionContains(diagramNode, longAppName)

        val diagramBounds = diagramNode.getUnclippedBoundsInRoot()
        val appNameNode = diagramChildWithText(longAppName).assertIsDisplayed()
        val badgeNode = diagramChildWithText("Allow restricted settings").assertIsDisplayed()

        val appNameBounds = appNameNode.getUnclippedBoundsInRoot()
        val badgeBounds = badgeNode.getUnclippedBoundsInRoot()

        assertEquals(1, getTextLayoutResult(appNameNode).lineCount)
        assertTrue(
            "Expected badge (${badgeBounds.left}) to stay to the right of appName (${appNameBounds.right}) in Row branch",
            badgeBounds.left >= appNameBounds.right,
        )
        assertTrue(
            "Expected badge (${badgeBounds.right}) to remain within diagram (${diagramBounds.right})",
            badgeBounds.right <= diagramBounds.right + 1.dp,
        )
        assertTrue("Expected badge width to be positive", badgeBounds.width > 0.dp)
    }

    @Test
    fun diagram_narrowWidth_reflowsToFlowRowAndWrapsLongAppName() {
        renderChecklist(containerWidth = 280.dp, fontScale = 1.0f)

        val diagramNode = composeRule.onNodeWithTag(UnlockGuideTestTags.APP_INFO_DIAGRAM)
        diagramNode.assertIsDisplayed()
        assertMergedDescriptionContains(diagramNode, longAppName)

        val diagramBounds = diagramNode.getUnclippedBoundsInRoot()
        val appNameNode = diagramChildWithText(longAppName).assertIsDisplayed()
        val badgeNode = diagramChildWithText("Allow restricted settings").assertIsDisplayed()

        val appNameBounds = appNameNode.getUnclippedBoundsInRoot()
        val badgeBounds = badgeNode.getUnclippedBoundsInRoot()

        assertTrue(
            "Expected long appName to wrap across multiple lines in FlowRow branch",
            getTextLayoutResult(appNameNode).lineCount > 1,
        )
        assertTrue(
            "Expected badge (${badgeBounds.top}) to wrap below appName (${appNameBounds.bottom}) at narrow width",
            badgeBounds.top >= appNameBounds.bottom,
        )
        assertTrue(
            "Expected badge (${badgeBounds.right}) to remain within diagram (${diagramBounds.right})",
            badgeBounds.right <= diagramBounds.right + 1.dp,
        )
    }

    @Test
    fun diagram_largeFontScale_reflowsToFlowRowAndKeepsBadgeInBounds() {
        renderChecklist(containerWidth = 440.dp, fontScale = 1.5f)

        val diagramNode = composeRule.onNodeWithTag(UnlockGuideTestTags.APP_INFO_DIAGRAM)
        diagramNode.assertIsDisplayed()
        assertMergedDescriptionContains(diagramNode, longAppName)

        val diagramBounds = diagramNode.getUnclippedBoundsInRoot()
        val appNameNode = diagramChildWithText(longAppName).assertIsDisplayed()
        val badgeNode = diagramChildWithText("Allow restricted settings").assertIsDisplayed()

        val appNameBounds = appNameNode.getUnclippedBoundsInRoot()
        val badgeBounds = badgeNode.getUnclippedBoundsInRoot()

        assertTrue(
            "Expected long appName to wrap across multiple lines at 1.5x font scale",
            getTextLayoutResult(appNameNode).lineCount > 1,
        )
        assertTrue(
            "Expected badge (${badgeBounds.top}) to wrap below appName (${appNameBounds.bottom}) at 1.5x font scale",
            badgeBounds.top >= appNameBounds.bottom,
        )
        assertTrue(
            "Expected badge (${badgeBounds.right}) to remain within diagram (${diagramBounds.right})",
            badgeBounds.right <= diagramBounds.right + 1.dp,
        )
    }

    private fun renderChecklist(
        containerWidth: Dp,
        fontScale: Float,
    ) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = fontScale),
            ) {
                MySmsTheme {
                    Column(
                        modifier =
                            Modifier
                                .width(containerWidth)
                                .verticalScroll(rememberScrollState()),
                    ) {
                        RestrictedSettingsUnlockChecklistContent(
                            appName = longAppName,
                            phase = UnlockChecklistPhase.ALLOW_RESTRICTED_SETTINGS,
                            selectedOemSkin = OemSkin.PIXEL,
                            isOemGuideExpanded = false,
                            statusAnnouncement = null,
                            onToggleOemGuide = {},
                            onSelectOemSkin = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun diagramChildWithText(text: String): SemanticsNodeInteraction =
        composeRule.onNode(
            matcher = hasText(text) and hasAnyAncestor(hasTestTag(UnlockGuideTestTags.APP_INFO_DIAGRAM)),
            useUnmergedTree = true,
        )

    private fun assertMergedDescriptionContains(
        node: SemanticsNodeInteraction,
        expectedSubstring: String,
    ) {
        val descriptions =
            node
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
        assertTrue(
            "Expected merged contentDescription '$descriptions' to contain '$expectedSubstring'",
            descriptions.any { it.contains(expectedSubstring) },
        )
    }

    private fun getTextLayoutResult(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val action =
            node
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.GetTextLayoutResult)
        assertTrue("Expected GetTextLayoutResult semantics action on text node", action != null)
        action!!.action?.invoke(results)
        assertTrue("Expected at least one TextLayoutResult", results.isNotEmpty())
        return results.first()
    }
}
