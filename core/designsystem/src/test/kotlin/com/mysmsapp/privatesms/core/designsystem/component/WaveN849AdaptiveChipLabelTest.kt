package com.mysmsapp.privatesms.core.designsystem.component

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN849AdaptiveChipLabelTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun shouldWrapChipLabel_respectsAdaptiveLayoutDefaultsBreakpoints() {
        assertFalse(shouldWrapChipLabel(availableWidth = 360.dp, fontScale = 1.0f))
        assertFalse(shouldWrapChipLabel(availableWidth = 390.dp, fontScale = 1.49f))
        assertTrue(shouldWrapChipLabel(availableWidth = 359.dp, fontScale = 1.0f))
        assertTrue(shouldWrapChipLabel(availableWidth = 320.dp, fontScale = 1.0f))
        assertTrue(shouldWrapChipLabel(availableWidth = 360.dp, fontScale = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE))
        assertTrue(shouldWrapChipLabel(availableWidth = 390.dp, fontScale = 2.0f))
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun simSelectorChip_wrapsLongCarrierLabelWithoutEllipsisAt320dpAnd200PercentScale() {
        val longSimLabel = "SIM 1 · Bharti Airtel India Enterprise Roaming"
        var clicked = false

        composeRule.setContent {
            MySmsTheme {
                SimSelectorChip(
                    label = longSimLabel,
                    onClick = { clicked = true },
                    onClickLabel = "Switch active SIM",
                    modifier = Modifier.testTag("wave_n849_sim_chip"),
                )
            }
        }
        composeRule.waitForIdle()

        val chipNode =
            composeRule
                .onNodeWithTag("wave_n849_sim_chip")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val bounds = chipNode.getUnclippedBoundsInRoot()
        assertTrue("Expected SimSelectorChip width within 320dp ($bounds)", bounds.right <= 321.dp)
        assertEquals("Switch active SIM", chipNode.fetchSemanticsNode().config[SemanticsActions.OnClick].label)

        val layout = assertNoVisualOverflowOrEllipsis(longSimLabel)
        assertTrue("Expected multi-line wrapping for long SIM label, got ${layout.lineCount} line(s)", layout.lineCount > 1)

        chipNode.performClick()
        assertTrue(clicked)
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun dualSimSelectorChip_wrapsLongCarrierLabelAndKeepsDropdownSelectionAt320dpAnd200PercentScale() {
        val longPrimarySim = "SIM 1 · Reliance Jio 5G True Unlimited Plan"
        val secondarySim = "SIM 2 · Airtel Postpaid"
        var selectedSubId = -1

        composeRule.setContent {
            MySmsTheme {
                DualSimSelectorChip(
                    selectedSimLabel = longPrimarySim,
                    availableSims =
                        listOf(
                            SimSelectorOption(subscriptionId = 1, chipLabel = longPrimarySim),
                            SimSelectorOption(subscriptionId = 2, chipLabel = secondarySim),
                        ),
                    hasReadPhoneStatePermission = true,
                    onSelectSim = { selectedSubId = it },
                    onRequestSimPermissionRationale = {},
                    chipTestTag = "wave_n849_dual_sim_chip",
                )
            }
        }
        composeRule.waitForIdle()

        val chipNode =
            composeRule
                .onNodeWithTag("wave_n849_dual_sim_chip")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        val bounds = chipNode.getUnclippedBoundsInRoot()
        assertTrue("Expected DualSimSelectorChip width within 320dp ($bounds)", bounds.right <= 321.dp)

        assertNoVisualOverflowOrEllipsis(longPrimarySim)

        chipNode.performClick()
        composeRule.onNodeWithText(secondarySim).assertIsDisplayed().performClick()
        assertEquals(2, selectedSubId)
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun quickReplyTemplateStrip_wrapsTemplatesAndManageChipWithoutEllipsisAt320dpAnd200PercentScale() {
        val longTemplate = "I am in a client meeting right now and will call you back in 15 minutes."
        val longManageLabel = "Manage quick reply templates"
        val selected = mutableListOf<String>()
        var manageClicks = 0

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    QuickReplyTemplateStrip(
                        templates = listOf(longTemplate),
                        onSelectTemplate = { selected += it },
                        stripTestTag = "wave_n849_quick_strip",
                        chipTestTag = { index -> "wave_n849_quick_chip_$index" },
                        onManageTemplates = { manageClicks += 1 },
                        manageChipTestTag = "wave_n849_manage_chip",
                        manageChipLabel = longManageLabel,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val templateChip =
            composeRule
                .onNodeWithTag("wave_n849_quick_chip_0")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        val templateBounds = templateChip.getUnclippedBoundsInRoot()
        assertTrue("Expected template chip width within 320dp ($templateBounds)", templateBounds.right <= 321.dp)
        val templateLayout = assertNoVisualOverflowOrEllipsis(longTemplate)
        assertTrue("Expected wrapped template text, got ${templateLayout.lineCount} line(s)", templateLayout.lineCount > 1)

        val manageChip =
            composeRule
                .onNodeWithTag("wave_n849_manage_chip")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        val manageBounds = manageChip.getUnclippedBoundsInRoot()
        assertTrue("Expected manage chip width within 320dp ($manageBounds)", manageBounds.right <= 321.dp)
        assertNoVisualOverflowOrEllipsis(longManageLabel)

        templateChip.performClick()
        manageChip.performClick()
        assertEquals(listOf(longTemplate), selected)
        assertEquals(1, manageClicks)
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
    fun chips_preserveCompactSingleLineEllipsisAtStandardScaleAndWidth() {
        val longSimLabel =
            "SIM 1 · Bharti Airtel India Enterprise Roaming Corporate Postpaid Account Number 42 International Plan"
        val longTemplate =
            "Thanks for reaching out! I am in a long client meeting right now and will call you back shortly with full project details."

        composeRule.setContent {
            MySmsTheme {
                Column {
                    SimSelectorChip(
                        label = longSimLabel,
                        onClick = {},
                        modifier = Modifier.testTag("wave_n849_std_sim_chip"),
                    )
                    QuickReplyTemplateStrip(
                        templates = listOf(longTemplate),
                        onSelectTemplate = {},
                        stripTestTag = "wave_n849_std_strip",
                        chipTestTag = { index -> "wave_n849_std_chip_$index" },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val simLayout = getTextLayoutResult(longSimLabel)
        assertEquals("Expected single-line SIM chip at standard scale/width", 1, simLayout.lineCount)
        assertTrue("Expected ellipsized SIM chip at standard scale/width", simLayout.isLineEllipsized(0))

        val templateLayout = getTextLayoutResult(longTemplate)
        assertEquals("Expected single-line template chip at standard scale/width", 1, templateLayout.lineCount)
        assertTrue("Expected ellipsized template chip at standard scale/width", templateLayout.isLineEllipsized(0))
    }

    private fun assertNoVisualOverflowOrEllipsis(text: String): TextLayoutResult {
        val layout = getTextLayoutResult(text)
        assertFalse("Expected '$text' to render without visual overflow", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line of '$text' not to be ellipsized", layout.isLineEllipsized(line))
        }
        return layout
    }

    private fun getTextLayoutResult(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val resolved =
            composeRule
                .onNodeWithText(text, useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts) == true
        assertTrue("Expected TextLayoutResult for '$text'", resolved && layouts.isNotEmpty())
        return layouts.first()
    }
}
