package com.mysmsapp.privatesms.core.designsystem.component

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class AdaptiveStepperAndActionRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun adaptiveStepperRow_inlineAt326dpDefaultScale_stacksBelow300dpAndAt200PercentScale() {
        var rowWidthDp by mutableStateOf(326.dp)
        var rowFontScale by mutableStateOf(1.0f)
        var count by mutableIntStateOf(15)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = rowFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(rowWidthDp).testTag("stepper_container")) {
                        AdaptiveStepperRow(
                            label = "Minute",
                            value = count.toString().padStart(2, '0'),
                            onDecrement = { count -= 1 },
                            onIncrement = { count += 1 },
                            decrementContentDescription = "Decrease Minute",
                            incrementContentDescription = "Increase Minute",
                            testTagPrefix = "test_stepper",
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val labelInline = composeRule.onNodeWithText("Minute").fetchSemanticsNode().boundsInRoot
        val decInline = boundsOfTag("test_stepper_dec")
        assertTrue(
            "Expected inline controls at 326.dp/1.0f (dec=$decInline, label=$labelInline)",
            decInline.left >= labelInline.right && decInline.top < labelInline.bottom,
        )

        rowWidthDp = 288.dp
        composeRule.waitForIdle()
        assertStepperStackedWithinContainer("288.dp (< 300.dp)")

        rowWidthDp = 320.dp
        rowFontScale = 2.0f
        composeRule.waitForIdle()
        assertStepperStackedWithinContainer("320.dp/2.0f")

        composeRule
            .onNodeWithTag("test_stepper_dec")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Decrease Minute")
            .performClick()
        composeRule
            .onNodeWithTag("test_stepper_inc")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Increase Minute")
            .performClick()
        composeRule.onNodeWithTag("test_stepper_value").assertIsDisplayed().assertTextEquals("15")
        assertEquals(15, count)
    }

    @Test
    fun adaptiveActionRow_inlineAtStandardWidth_wrapsCleanlyAt320dpAnd200PercentScale() {
        var rowWidthDp by mutableStateOf(360.dp)
        var rowFontScale by mutableStateOf(1.0f)
        var cancelClicks = 0
        var confirmClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = rowFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(rowWidthDp).testTag("action_row_container")) {
                        AdaptiveActionRow {
                            TextButton(
                                onClick = { cancelClicks += 1 },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("action_cancel"),
                            ) { Text("Cancel") }
                            Button(
                                onClick = { confirmClicks += 1 },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("action_confirm"),
                            ) { Text("Save PDF transcript") }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val cancelInline = boundsOfTag("action_cancel")
        val confirmInline = boundsOfTag("action_confirm")
        assertTrue(
            "Expected inline actions at 360.dp/1.0f",
            confirmInline.left >= cancelInline.right && confirmInline.top < cancelInline.bottom,
        )

        rowWidthDp = 320.dp
        rowFontScale = 2.0f
        composeRule.waitForIdle()

        val containerScaled = boundsOfTag("action_row_container")
        val cancelScaled = boundsOfTag("action_cancel")
        val confirmScaled = boundsOfTag("action_confirm")
        assertTrue("Expected wrapped actions at 320.dp/2.0f", confirmScaled.top >= cancelScaled.bottom)
        assertTrue("Expected cancel within container", cancelScaled.right <= containerScaled.right + 1f)
        assertTrue("Expected confirm within container", confirmScaled.right <= containerScaled.right + 1f)

        composeRule
            .onNodeWithTag("action_cancel")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("action_confirm")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, cancelClicks)
        assertEquals(1, confirmClicks)
    }

    private fun boundsOfTag(tag: String) = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun assertStepperStackedWithinContainer(caseLabel: String) {
        val labelBounds = composeRule.onNodeWithText("Minute").fetchSemanticsNode().boundsInRoot
        val decBounds = boundsOfTag("test_stepper_dec")
        val incBounds = boundsOfTag("test_stepper_inc")
        val containerBounds = boundsOfTag("stepper_container")
        assertTrue("Expected stacked controls at $caseLabel", decBounds.top >= labelBounds.bottom)
        assertTrue("Expected no horizontal overflow at $caseLabel", incBounds.right <= containerBounds.right + 1f)
    }
}
