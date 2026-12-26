package com.mysmsapp.privatesms.core.designsystem.component

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h844dp-xxhdpi")
class PrivateSmsChipFlowRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun chipFlowRow_wrapsAt320dpAnd200PercentFontScale_withinHorizontalBounds() {
        var fontScale by mutableStateOf(1.0f)
        var selectedIndex by mutableStateOf(0)
        val labels = listOf("Transactions", "Promotions", "Personal", "Custom folder")

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).testTag("chip_flow_container")) {
                        PrivateSmsChipFlowRow(
                            modifier = Modifier.testTag("chip_flow_row"),
                            selectableGroup = true,
                        ) {
                            labels.forEachIndexed { index, label ->
                                PrivateSmsFilterChip(
                                    selected = selectedIndex == index,
                                    onClick = { selectedIndex = index },
                                    role = Role.RadioButton,
                                    label = { Text(label) },
                                    modifier = Modifier.testTag("chip_$index"),
                                )
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertChipsWrappedWithinContainer(labels.indices.map { "chip_$it" }, "320dp/1.0x")

        fontScale = 2.0f
        composeRule.waitForIdle()
        assertChipsWrappedWithinContainer(labels.indices.map { "chip_$it" }, "320dp/2.0x")

        composeRule.onNodeWithTag("chip_3").performClick()
        assertEquals(3, selectedIndex)
    }

    @Test
    fun chipFlowRow_appliesSelectableGroupSemanticsOnlyWhenEnabled() {
        composeRule.setContent {
            MySmsTheme {
                PrivateSmsChipFlowRow(
                    modifier = Modifier.testTag("selectable_chip_flow"),
                    selectableGroup = true,
                ) {
                    PrivateSmsFilterChip(selected = true, onClick = {}, label = { Text("One") })
                }
                PrivateSmsChipFlowRow(
                    modifier = Modifier.testTag("non_selectable_chip_flow"),
                    selectableGroup = false,
                ) {
                    PrivateSmsFilterChip(selected = false, onClick = {}, label = { Text("Two") })
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("selectable_chip_flow")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        composeRule
            .onNodeWithTag("non_selectable_chip_flow")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.SelectableGroup))
    }

    private fun assertChipsWrappedWithinContainer(
        tags: List<String>,
        caseLabel: String,
    ) {
        val container = composeRule.onNodeWithTag("chip_flow_container").fetchSemanticsNode().boundsInRoot
        val boundsList =
            tags.map { tag ->
                composeRule
                    .onNodeWithTag(tag)
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            }
        boundsList.forEachIndexed { index, bounds ->
            assertTrue(
                "Expected ${tags[index]} within container ($bounds vs $container) at $caseLabel",
                bounds.left >= container.left - 1f && bounds.right <= container.right + 1f,
            )
        }
        val minBottom = boundsList.minOf { it.bottom }
        val maxTop = boundsList.maxOf { it.top }
        assertTrue("Expected multi-line wrapping at $caseLabel (maxTop=$maxTop, minBottom=$minBottom)", maxTop >= minBottom - 1f)
    }
}
