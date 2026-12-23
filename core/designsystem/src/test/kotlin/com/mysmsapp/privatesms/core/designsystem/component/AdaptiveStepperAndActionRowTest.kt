package com.mysmsapp.privatesms.core.designsystem.component

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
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
        composeRule
            .onNodeWithTag("test_stepper_value")
            .assertIsDisplayed()
            .assertTextEquals("15")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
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

    @Test
    fun shouldReflowAdaptiveLayout_respectsWidthAndFontScaleBreakpoints() {
        assertFalse(shouldReflowAdaptiveLayout(maxWidth = 360.dp, fontScale = 1.0f))
        assertFalse(shouldReflowAdaptiveLayout(maxWidth = 390.dp, fontScale = 1.49f))
        assertTrue(shouldReflowAdaptiveLayout(maxWidth = 359.dp, fontScale = 1.0f))
        assertTrue(shouldReflowAdaptiveLayout(maxWidth = 320.dp, fontScale = 1.0f))
        assertTrue(shouldReflowAdaptiveLayout(maxWidth = 360.dp, fontScale = 1.5f))
        assertTrue(shouldReflowAdaptiveLayout(maxWidth = 320.dp, fontScale = 2.0f))
    }

    @Test
    fun adaptiveActionRow_splitMode_spaceBetweenWhenWide_wrapsAt320dpAnd200PercentScale() {
        var rowWidthDp by mutableStateOf(380.dp)
        var rowFontScale by mutableStateOf(1.0f)
        var leadingClicks = 0
        var trailingClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = rowFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(rowWidthDp).testTag("split_container")) {
                        AdaptiveActionRow(
                            leadingContent = {
                                TextButton(
                                    onClick = { leadingClicks += 1 },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("split_leading"),
                                ) { Text("All conversations") }
                            },
                            trailingContent = {
                                TextButton(
                                    onClick = {},
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("split_cancel"),
                                ) { Text("Cancel") }
                                Button(
                                    onClick = { trailingClicks += 1 },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("split_apply"),
                                ) { Text("Apply") }
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val leadingWide = boundsOfTag("split_leading")
        val applyWide = boundsOfTag("split_apply")
        assertTrue("Expected inline split actions when wide", applyWide.left >= leadingWide.right && applyWide.top < leadingWide.bottom)

        rowWidthDp = 320.dp
        rowFontScale = 2.0f
        composeRule.waitForIdle()

        val container = boundsOfTag("split_container")
        assertTrue("Expected split actions to wrap at 320dp/200%", boundsOfTag("split_apply").top >= boundsOfTag("split_leading").bottom)
        listOf("split_leading", "split_cancel", "split_apply").forEach { tag ->
            assertTrue("Expected $tag within container", boundsOfTag(tag).right <= container.right + 1f)
        }

        listOf("split_leading", "split_apply").forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }
        assertEquals(1, leadingClicks)
        assertEquals(1, trailingClicks)
    }

    @Test
    fun adaptiveActionRow_primarySecondaryMode_weightedRowWhenWide_stacksFullWidthWhenConstrained() {
        var rowWidthDp by mutableStateOf(380.dp)
        var rowFontScale by mutableStateOf(1.0f)
        var saveClicks = 0
        var resetClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = rowFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(rowWidthDp).testTag("pair_container")) {
                        AdaptiveActionRow(
                            primaryAction = { actionModifier ->
                                Button(
                                    onClick = { saveClicks += 1 },
                                    modifier = actionModifier.heightIn(min = 48.dp).testTag("pair_primary"),
                                ) { Text("Save message") }
                            },
                            secondaryAction = { actionModifier ->
                                OutlinedButton(
                                    onClick = { resetClicks += 1 },
                                    modifier = actionModifier.heightIn(min = 48.dp).testTag("pair_secondary"),
                                ) { Text("Reset default") }
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val primaryWide = boundsOfTag("pair_primary")
        val secondaryWide = boundsOfTag("pair_secondary")
        assertTrue(
            "Expected inline pair when wide",
            secondaryWide.left >= primaryWide.right - 1f && secondaryWide.top < primaryWide.bottom,
        )

        rowWidthDp = 320.dp
        rowFontScale = 2.0f
        composeRule.waitForIdle()

        val container = boundsOfTag("pair_container")
        val primaryStacked = boundsOfTag("pair_primary")
        val secondaryStacked = boundsOfTag("pair_secondary")
        assertTrue("Expected stacked pair at 320dp/200%", secondaryStacked.top >= primaryStacked.bottom)
        assertTrue("Expected primary full-width within container", primaryStacked.right <= container.right + 1f)
        assertTrue("Expected secondary full-width within container", secondaryStacked.right <= container.right + 1f)

        composeRule
            .onNodeWithTag("pair_primary")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("pair_secondary")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, saveClicks)
        assertEquals(1, resetClicks)
    }

    @Test
    fun adaptiveTopBarWithBadge_inlineWhenWide_reflowsAt320dpAnd200PercentScaleWithSemantics() {
        var barWidthDp by mutableStateOf(390.dp)
        var barFontScale by mutableStateOf(1.0f)
        var backClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = barFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(barWidthDp).testTag("topbar_container")) {
                        AdaptiveTopBarWithBadge(
                            title = "App Lock",
                            onNavigateBack = { backClicks += 1 },
                            backContentDescription = "Go back",
                            backButtonTestTag = "topbar_back",
                            titleTestTag = "topbar_title",
                            badge = { OfflinePrivateBadge() },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val titleWide = boundsOfTag("topbar_title")
        val badgeWide = boundsOfTag(UnlockGuideTestTags.OFFLINE_BADGE)
        assertTrue("Expected inline badge when wide", badgeWide.left >= titleWide.right - 1f && badgeWide.top < titleWide.bottom)

        barWidthDp = 320.dp
        barFontScale = 2.0f
        composeRule.waitForIdle()

        val container = boundsOfTag("topbar_container")
        val titleScaled = boundsOfTag("topbar_title")
        val badgeScaled = boundsOfTag(UnlockGuideTestTags.OFFLINE_BADGE)
        assertTrue("Expected badge reflowed below title at 320dp/200%", badgeScaled.top >= titleScaled.bottom)
        assertTrue("Expected title within container", titleScaled.right <= container.right + 1f)
        assertTrue("Expected badge within container", badgeScaled.right <= container.right + 1f)

        composeRule
            .onNodeWithTag("topbar_title")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag(UnlockGuideTestTags.OFFLINE_BADGE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
        composeRule
            .onNodeWithContentDescription("Go back")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, backClicks)
    }

    @Test
    fun adaptiveEqualButtonRow_inlineAt340dp_stacksAndReversesWhenConstrained() {
        var rowWidthDp by mutableStateOf(360.dp)
        var rowFontScale by mutableStateOf(1.0f)
        var lastFirstStacked = false
        var lastSecondStacked = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = rowFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(rowWidthDp).testTag("equal_container")) {
                        AdaptiveEqualButtonRow(
                            horizontalSpacing = 10.dp,
                            verticalSpacing = 8.dp,
                            reverseOrderWhenStacked = true,
                            firstButton = { buttonModifier, isStacked ->
                                lastFirstStacked = isStacked
                                OutlinedButton(
                                    onClick = {},
                                    modifier = buttonModifier.heightIn(min = 48.dp).testTag("equal_first"),
                                ) { Text("Cancel") }
                            },
                            secondButton = { buttonModifier, isStacked ->
                                lastSecondStacked = isStacked
                                Button(
                                    onClick = {},
                                    modifier = buttonModifier.heightIn(min = 48.dp).testTag("equal_second"),
                                ) { Text("Save") }
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val firstInline = boundsOfTag("equal_first")
        val secondInline = boundsOfTag("equal_second")
        assertFalse(lastFirstStacked)
        assertFalse(lastSecondStacked)
        assertTrue(
            "Expected Cancel left of Save inline at 360.dp/1.0f",
            secondInline.left >= firstInline.right && secondInline.top < firstInline.bottom,
        )

        rowWidthDp = 330.dp
        composeRule.waitForIdle()
        assertTrue(lastFirstStacked && lastSecondStacked)
        assertTrue(
            "Expected Save above Cancel when stacked below 340.dp",
            boundsOfTag("equal_first").top >= boundsOfTag("equal_second").bottom,
        )

        rowWidthDp = 360.dp
        rowFontScale = 1.5f
        composeRule.waitForIdle()
        assertTrue(lastFirstStacked && lastSecondStacked)
        assertTrue(
            "Expected Save above Cancel when stacked at 1.5f fontScale",
            boundsOfTag("equal_first").top >= boundsOfTag("equal_second").bottom,
        )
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
