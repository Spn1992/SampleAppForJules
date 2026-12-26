package com.mysmsapp.privatesms.core.designsystem.component

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class AdaptiveWrappingRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun adaptiveHeaderRow_inlineAtStandardScale_wrapsAt150And200PercentScaleOn320dp() {
        var containerWidth by mutableStateOf(360.dp)
        var fontScale by mutableFloatStateOf(1.0f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(containerWidth).testTag("header_container")) {
                        AdaptiveHeaderRow(
                            titleContent = { titleModifier ->
                                Text(
                                    text = "Long section heading title that requires space",
                                    modifier = titleModifier.testTag("header_title"),
                                )
                            },
                            trailingContent = {
                                TextButton(
                                    onClick = {},
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("header_action"),
                                ) {
                                    Text("Close")
                                }
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val containerInline = composeRule.onNodeWithTag("header_container").fetchSemanticsNode().boundsInRoot
        val titleInline = composeRule.onNodeWithTag("header_title").fetchSemanticsNode().boundsInRoot
        val actionInline = composeRule.onNodeWithTag("header_action").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected trailing action to sit to the right of title at 360.dp/1.0f",
            actionInline.left >= titleInline.right - 1f && actionInline.right <= containerInline.right + 1f,
        )

        // 1.5f font scale on 320dp width
        containerWidth = 320.dp
        fontScale = 1.5f
        composeRule.waitForIdle()
        assertHeaderWrappedWithinContainer("320.dp/1.5f")

        // 2.0f font scale on 320dp width
        fontScale = 2.0f
        composeRule.waitForIdle()
        assertHeaderWrappedWithinContainer("320.dp/2.0f")
        composeRule
            .onNodeWithTag("header_action")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun adaptiveHeaderRow_keepsTrailingEndAlignedWhenReflowFitsSingleLine() {
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(350.dp).testTag("header_container")) {
                    AdaptiveHeaderRow(
                        titleContent = { titleModifier ->
                            Text(
                                text = "Why is this here?",
                                modifier = titleModifier.testTag("header_title"),
                            )
                        },
                        trailingContent = {
                            TextButton(
                                onClick = {},
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("header_action"),
                            ) {
                                Text("Close")
                            }
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val container = composeRule.onNodeWithTag("header_container").fetchSemanticsNode().boundsInRoot
        val title = composeRule.onNodeWithTag("header_title").fetchSemanticsNode().boundsInRoot
        val action = composeRule.onNodeWithTag("header_action").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected title and trailing action on the same line when reflow fits single line " +
                "(title=$title, action=$action)",
            action.left >= title.right - 1f && action.top < title.bottom && title.top < action.bottom,
        )
        assertTrue(
            "Expected trailing action to remain end-aligned in reflow branch " +
                "(action=$action, container=$container)",
            abs(container.right - action.right) <= 2f,
        )
        assertTrue(
            "Expected trailing action not to bunch immediately next to short title " +
                "(title=$title, action=$action)",
            action.left > title.right + 20f,
        )
        composeRule
            .onNodeWithTag("header_action")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun adaptiveKeyValueRow_inlineAtStandardScale_wrapsAt150And200PercentScaleOn320dp() {
        var containerWidth by mutableStateOf(360.dp)
        var fontScale by mutableFloatStateOf(1.0f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(containerWidth).testTag("kv_container")) {
                        AdaptiveKeyValueRow(
                            leadingContent = {
                                Icon(
                                    imageVector = Icons.Outlined.Info,
                                    contentDescription = null,
                                )
                            },
                            labelContent = { labelModifier ->
                                Text(
                                    text = "Custom notification tone and vibration settings",
                                    modifier = labelModifier.testTag("kv_label"),
                                )
                            },
                            valueContent = {
                                Text(
                                    text = "Custom value",
                                    modifier = Modifier.testTag("kv_value"),
                                )
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val containerInline = composeRule.onNodeWithTag("kv_container").fetchSemanticsNode().boundsInRoot
        val labelInline = composeRule.onNodeWithTag("kv_label").fetchSemanticsNode().boundsInRoot
        val valueInline = composeRule.onNodeWithTag("kv_value").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected value to sit beside weighted label at 360.dp/1.0f",
            valueInline.left >= labelInline.right - 1f && valueInline.right <= containerInline.right + 1f,
        )

        // 1.5f font scale on 320dp width
        containerWidth = 320.dp
        fontScale = 1.5f
        composeRule.waitForIdle()
        assertKeyValueWrappedWithinContainer("320.dp/1.5f")

        // 2.0f font scale on 320dp width
        fontScale = 2.0f
        composeRule.waitForIdle()
        assertKeyValueWrappedWithinContainer("320.dp/2.0f")
    }

    private fun assertHeaderWrappedWithinContainer(label: String) {
        val container = composeRule.onNodeWithTag("header_container").fetchSemanticsNode().boundsInRoot
        val title = composeRule.onNodeWithTag("header_title").fetchSemanticsNode().boundsInRoot
        val action = composeRule.onNodeWithTag("header_action").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected header title within container at $label (title=$title, container=$container)",
            title.right <= container.right + 1f,
        )
        assertTrue(
            "Expected header action within container at $label (action=$action, container=$container)",
            action.right <= container.right + 1f,
        )
        assertTrue(
            "Expected header action wrapped below title at $label (title=$title, action=$action)",
            action.top >= title.bottom - 1f,
        )
    }

    private fun assertKeyValueWrappedWithinContainer(label: String) {
        val container = composeRule.onNodeWithTag("kv_container").fetchSemanticsNode().boundsInRoot
        val kvLabel = composeRule.onNodeWithTag("kv_label").fetchSemanticsNode().boundsInRoot
        val kvValue = composeRule.onNodeWithTag("kv_value").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected label within container at $label (label=$kvLabel, container=$container)",
            kvLabel.right <= container.right + 1f,
        )
        assertTrue(
            "Expected value within container at $label (value=$kvValue, container=$container)",
            kvValue.right <= container.right + 1f,
        )
        assertTrue(
            "Expected value wrapped below label at $label (label=$kvLabel, value=$kvValue)",
            kvValue.top >= kvLabel.bottom - 1f,
        )
    }
}
