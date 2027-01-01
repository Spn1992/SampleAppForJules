package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1262BlockingContrastAndReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun selectionBarDeleteTokens_meetWcagBorderAndTextContrastAcrossAllThemes() {
        val schemes = linkedMapOf<ThemePreference, Pair<ColorScheme, PrivateSmsExtendedColors>>()
        composeRule.setContent {
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    schemes[preference] = MaterialTheme.colorScheme to LocalPrivateSmsExtendedColors.current
                }
            }
        }
        composeRule.waitForIdle()

        for ((preference, pair) in schemes) {
            val (scheme, extended) = pair
            val errorContrast = contrastRatio(scheme.error, scheme.secondaryContainer)
            val controlBorderContrast = contrastRatio(extended.controlBorder, scheme.secondaryContainer)
            assertTrue(
                "Expected PrivateSmsOutlinedButton(isError=true) error border & text vs secondaryContainer >= 4.5:1 " +
                    "in $preference, got $errorContrast",
                errorContrast >= 4.5,
            )
            assertTrue(
                "Expected PrivateSmsOutlinedButton controlBorder vs secondaryContainer >= 3.0:1 " +
                    "in $preference, got $controlBorderContrast",
                controlBorderContrast >= 3.0,
            )
        }
    }

    @Test
    fun selectionBars_deleteSelectedControlsMeetTargetSizeAndTriggerAcrossThemes() {
        var themePref by mutableStateOf(ThemePreference.LIGHT)
        var selectedCount by mutableIntStateOf(0)
        var rulesDeleteClicks = 0
        var quarantineDeleteClicks = 0

        composeRule.setContent {
            MySmsTheme(themePreference = themePref) {
                Column {
                    BlockRulesSelectionBar(
                        selectedCount = selectedCount,
                        onSelectAllVisible = {},
                        onClearSelection = {},
                        onPauseSelected = {},
                        onResumeSelected = {},
                        onDeleteSelected = { rulesDeleteClicks++ },
                    )
                    QuarantineSelectionBar(
                        selectedCount = selectedCount,
                        onSelectAllVisible = {},
                        onClearSelection = {},
                        onRestoreSelected = {},
                        onDeleteSelected = { quarantineDeleteClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("blocking_rules_bulk_delete_btn").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("blocking_quarantine_bulk_delete_btn").assertIsDisplayed().assertIsNotEnabled()

        selectedCount = 2
        val themes = listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)
        for (theme in themes) {
            themePref = theme
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag("blocking_rules_bulk_delete_btn")
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule
                .onNodeWithTag("blocking_quarantine_bulk_delete_btn")
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }

        assertEquals(themes.size, rulesDeleteClicks)
        assertEquals(themes.size, quarantineDeleteClicks)
    }

    @Test
    fun blockRulesHeaderSection_reflowsSearchAndSelectVerticallyAt200PercentFontScaleOnNarrowViewport() {
        var isSelectionMode by mutableStateOf(false)
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Column(
                        modifier =
                            Modifier
                                .width(320.dp)
                                .verticalScroll(rememberScrollState()),
                    ) {
                        BlockRulesHeaderSection(
                            state =
                                BlockingUiState(
                                    contentState = BlockingContentState.Populated(emptyList()),
                                ),
                            isSelectionMode = isSelectionMode,
                            showSelectAction = true,
                            onToggleSelectionMode = { isSelectionMode = !isSelectionMode },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_rules_action_row").performScrollTo()

        assertHeaderReflowBounds(expectedStacked = true, viewportWidthDp = 320f)
        composeRule.onNodeWithTag("blocking_rules_select_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue("Expected clicking Select to enter selection mode", isSelectionMode)
        composeRule.onNodeWithTag("blocking_rules_action_row").performScrollTo()
        assertHeaderReflowBounds(expectedStacked = true, viewportWidthDp = 320f)
    }

    @Test
    fun blockRulesHeaderSection_keepsSearchAndSelectInlineOnStandardViewport() {
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp)) {
                    BlockRulesHeaderSection(
                        state =
                            BlockingUiState(
                                contentState = BlockingContentState.Populated(emptyList()),
                            ),
                        showSelectAction = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertHeaderReflowBounds(expectedStacked = false, viewportWidthDp = 390f)
    }

    private fun assertHeaderReflowBounds(
        expectedStacked: Boolean,
        viewportWidthDp: Float,
    ) {
        val searchBounds =
            composeRule
                .onNodeWithTag("blocking_rules_search_input")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val selectBounds =
            composeRule
                .onNodeWithTag("blocking_rules_select_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()

        val searchWidthDp = searchBounds.right.value - searchBounds.left.value
        assertTrue(
            "Search input must fit within ${viewportWidthDp}dp viewport (right=${searchBounds.right})",
            searchBounds.right <= viewportWidthDp.dp,
        )
        assertTrue(
            "Select button must fit within ${viewportWidthDp}dp viewport (right=${selectBounds.right})",
            selectBounds.right <= viewportWidthDp.dp,
        )
        if (expectedStacked) {
            assertTrue(
                "Expected Select button to stack below search input without overlap " +
                    "(search.bottom=${searchBounds.bottom}, select.top=${selectBounds.top})",
                selectBounds.top >= searchBounds.bottom,
            )
            assertTrue(
                "Expected search input to retain full usable width when stacked (>= 280dp), got ${searchWidthDp}dp",
                searchWidthDp >= 280f,
            )
        } else {
            assertTrue(
                "Expected Select button to remain inline beside search input " +
                    "(search.right=${searchBounds.right}, select.left=${selectBounds.left})",
                selectBounds.left >= searchBounds.right,
            )
        }
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val fg = if (foreground.alpha < 1f) foreground.compositeOver(background) else foreground
        val l1 = fg.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
