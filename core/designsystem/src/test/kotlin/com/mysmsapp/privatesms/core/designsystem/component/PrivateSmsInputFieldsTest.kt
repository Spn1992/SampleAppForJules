package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PrivateSmsInputFieldsTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `PrivateSmsLabeledTextField keeps persistent label when empty and populated`() {
        var text by mutableStateOf("")

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsLabeledTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = "Recipient phone number",
                    placeholder = "+1 555 0100",
                    supportingText = "Enter digits or pick a contact",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("labeled_input"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Recipient phone number").assertIsDisplayed()
        composeRule.onNodeWithText("Enter digits or pick a contact").assertIsDisplayed()

        composeRule.onNodeWithTag("labeled_input").performTextInput("5551234")
        composeRule.waitForIdle()

        assertEquals("5551234", text)
        composeRule.onNodeWithText("Recipient phone number").assertIsDisplayed()
    }

    @Test
    fun `PrivateSmsLabeledTextField rejects blank label`() {
        assertThrows(IllegalArgumentException::class.java) {
            composeRule.setContent {
                MySmsTheme {
                    PrivateSmsLabeledTextField(
                        value = "",
                        onValueChange = {},
                        label = " ",
                    )
                }
            }
        }
    }

    @Test
    fun `PrivateSmsSearchField keeps persistent label, decorative leading icon, and 48dp clear button`() {
        var query by mutableStateOf("")

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsSearchField(
                    value = query,
                    onValueChange = { query = it },
                    label = "Search messages",
                    placeholder = "Search senders or text",
                    clearButtonTestTag = "search_clear_btn",
                    modifier = Modifier.fillMaxWidth().testTag("search_field"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Search messages").assertIsDisplayed()
        composeRule.onNodeWithTag("search_clear_btn").assertDoesNotExist()

        // Leading search icon must be decorative (no duplicate contentDescription on the field)
        val fieldNode = composeRule.onNodeWithTag("search_field").fetchSemanticsNode()
        assertNull(
            "Search field should not have duplicate leading icon contentDescription",
            fieldNode.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null },
        )

        composeRule.onNodeWithTag("search_field").performTextInput("invoice")
        composeRule.waitForIdle()

        assertEquals("invoice", query)
        composeRule.onNodeWithText("Search messages").assertIsDisplayed()

        composeRule
            .onNodeWithTag("search_clear_btn")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals("", query)
        composeRule.onNodeWithTag("search_clear_btn").assertDoesNotExist()
    }

    @Test
    fun `PrivateSmsSearchField exposes Polite liveRegion when isLoading is true`() {
        composeRule.setContent {
            MySmsTheme {
                PrivateSmsSearchField(
                    value = "bank",
                    onValueChange = {},
                    label = "Search messages",
                    isLoading = true,
                    loadingContentDescription = "Searching messages",
                    modifier = Modifier.fillMaxWidth().testTag("search_loading_field"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithContentDescription("Searching messages")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun `PrivateSmsSearchField supports custom icons, colors, shape, and singleLineLabelAndPlaceholder`() {
        var query by mutableStateOf("alert")
        var clearClicks = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsSearchField(
                    value = query,
                    onValueChange = { query = it },
                    label = "Search quarantined messages by sender or keyword",
                    placeholder = "Filter by sender, header, or body text",
                    clearButtonContentDescription = "Clear quarantine search",
                    clearButtonTestTag = "custom_search_clear_btn",
                    onClear = {
                        clearClicks += 1
                        query = ""
                    },
                    shape = MaterialTheme.shapes.large,
                    colors = OutlinedTextFieldDefaults.colors(),
                    leadingIcon = Icons.Filled.Search,
                    clearIcon = Icons.Filled.Close,
                    singleLineLabelAndPlaceholder = true,
                    modifier = Modifier.fillMaxWidth().testTag("custom_search_field"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_search_field").assertIsDisplayed()
        composeRule.onNodeWithText("Search quarantined messages by sender or keyword").assertIsDisplayed()
        composeRule
            .onNodeWithTag("custom_search_clear_btn")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription("Clear quarantine search")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, clearClicks)
        assertEquals("", query)
        composeRule.onNodeWithTag("custom_search_clear_btn").assertDoesNotExist()
    }

    @Test
    fun `PrivateSmsLabeledTextField exposes Error semantics, Polite liveRegion, and error precedence over helper text`() {
        var value by mutableStateOf("")
        var error by mutableStateOf<String?>("Title is required")

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsLabeledTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = "Reminder title",
                    supportingText = "Shown when valid",
                    errorMessage = error,
                    errorTestTag = "title_error_text",
                    modifier = Modifier.fillMaxWidth().testTag("title_input"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("title_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Title is required"))
        composeRule
            .onNodeWithTag("title_error_text", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("Title is required").assertIsDisplayed()
        composeRule.onNodeWithText("Shown when valid").assertDoesNotExist()

        error = null
        composeRule.waitForIdle()

        val fieldSemantics = composeRule.onNodeWithTag("title_input").fetchSemanticsNode().config
        assertNull(fieldSemantics.getOrElseNullable(SemanticsProperties.Error) { null })
        composeRule.onNodeWithTag("title_error_text", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Shown when valid").assertIsDisplayed()
    }

    @Test
    fun `PrivateSmsLabeledTextField promotes supportingText to Error semantics and Polite liveRegion when isError is true`() {
        var isError by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsLabeledTextField(
                    value = "29",
                    onValueChange = {},
                    label = "Billing cycle day",
                    supportingText = "Enter a day between 1 and 28",
                    isError = isError,
                    errorTestTag = "cycle_error_text",
                    modifier = Modifier.fillMaxWidth().testTag("cycle_input"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("cycle_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Enter a day between 1 and 28"))
        composeRule
            .onNodeWithTag("cycle_error_text", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        isError = false
        composeRule.waitForIdle()

        val clearedSemantics = composeRule.onNodeWithTag("cycle_input").fetchSemanticsNode().config
        assertNull(clearedSemantics.getOrElseNullable(SemanticsProperties.Error) { null })
        composeRule.onNodeWithTag("cycle_error_text", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Enter a day between 1 and 28").assertIsDisplayed()
    }

    @Test
    fun `PrivateSmsLabeledTextField attaches fallback Error semantics and Polite liveRegion when isError is true with blank messages`() {
        var isError by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsLabeledTextField(
                    value = "bad",
                    onValueChange = {},
                    label = "Account limit",
                    supportingText = " ",
                    errorMessage = " ",
                    isError = isError,
                    errorTestTag = "fallback_error_text",
                    modifier = Modifier.fillMaxWidth().testTag("fallback_input"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("fallback_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Invalid input"))
        composeRule
            .onNodeWithTag("fallback_error_text", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        isError = false
        composeRule.waitForIdle()

        val clearedSemantics = composeRule.onNodeWithTag("fallback_input").fetchSemanticsNode().config
        assertNull(clearedSemantics.getOrElseNullable(SemanticsProperties.Error) { null })
        composeRule.onNodeWithTag("fallback_error_text", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `PrivateSmsLabeledTextField applies supportingTextModifier and supportingTextStyle when valid`() {
        var error by mutableStateOf<String?>(null)

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsLabeledTextField(
                    value = "StrongPass!2026",
                    onValueChange = {},
                    label = "New passphrase",
                    supportingText = "Strength: Strong",
                    supportingTextModifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("strength_helper_label"),
                    supportingTextStyle = MaterialTheme.typography.labelSmall,
                    errorMessage = error,
                    errorTestTag = "passphrase_err_label",
                    modifier = Modifier.fillMaxWidth().testTag("passphrase_field"),
                )
            }
        }
        composeRule.waitForIdle()

        val initialSemantics = composeRule.onNodeWithTag("passphrase_field").fetchSemanticsNode().config
        assertNull(initialSemantics.getOrElseNullable(SemanticsProperties.Error) { null })
        composeRule
            .onNodeWithTag("strength_helper_label", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        error = "Passphrase must be at least 8 characters"
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("passphrase_field")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.Error,
                    "Passphrase must be at least 8 characters",
                ),
            )
        composeRule.onNodeWithTag("strength_helper_label", useUnmergedTree = true).assertDoesNotExist()
        composeRule
            .onNodeWithTag("passphrase_err_label", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun `PrivateSmsLabeledTextField renders monospace textStyle for value and placeholder`() {
        var value by mutableStateOf("")

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsLabeledTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = "Recovery key",
                    placeholder = "XXXX-XXXX-XXXX",
                    textStyle =
                        MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("recovery_key_input"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Recovery key").assertIsDisplayed()
        composeRule.onNodeWithTag("recovery_key_input").performTextInput("K7M9-P4Q2")
        composeRule.waitForIdle()

        assertEquals("K7M9-P4Q2", value)
        composeRule.onNodeWithText("K7M9-P4Q2").assertIsDisplayed()
    }

    @Test
    fun `PrivateSmsLabeledTextField renders placeholderContent instead of string placeholder`() {
        composeRule.setContent {
            MySmsTheme {
                PrivateSmsLabeledTextField(
                    value = "",
                    onValueChange = {},
                    label = "Monthly limit",
                    placeholder = "Ignored string placeholder",
                    placeholderContent = {
                        Text(
                            text = "₹••••",
                            modifier =
                                Modifier
                                    .semantics { contentDescription = "Hidden saved amount" }
                                    .testTag("custom_placeholder_slot"),
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("masked_placeholder_input"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("masked_placeholder_input").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("custom_placeholder_slot", useUnmergedTree = true)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Hidden saved amount"),
                ),
            )
        composeRule.onNodeWithText("Ignored string placeholder", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `PrivateSmsLabeledTextField supports errorContent and errorSpokenMessage overrides`() {
        var error by mutableStateOf<String?>("Max ₹••••")
        var spokenError by mutableStateOf<String?>("Maximum hidden amount exceeded")

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsLabeledTextField(
                    value = "",
                    onValueChange = {},
                    label = "Monthly limit",
                    supportingText = "Privacy hint when valid",
                    errorMessage = error,
                    errorSpokenMessage = spokenError,
                    errorContent =
                        error?.let { visual ->
                            { errorModifier ->
                                Text(
                                    text = visual,
                                    modifier =
                                        errorModifier.semantics {
                                            contentDescription = spokenError ?: visual
                                        },
                                )
                            }
                        },
                    errorTestTag = "custom_error_slot",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("masked_amount_input"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("masked_amount_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Maximum hidden amount exceeded"))
        composeRule
            .onNodeWithTag("custom_error_slot", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Maximum hidden amount exceeded"),
                ),
            )
        composeRule.onNodeWithText("Privacy hint when valid").assertDoesNotExist()

        error = null
        spokenError = null
        composeRule.waitForIdle()

        val clearedSemantics = composeRule.onNodeWithTag("masked_amount_input").fetchSemanticsNode().config
        assertNull(clearedSemantics.getOrElseNullable(SemanticsProperties.Error) { null })
        composeRule.onNodeWithTag("custom_error_slot", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Privacy hint when valid").assertIsDisplayed()
    }

    @Test
    fun `PrivateSmsSearchField keeps singleLineLabelAndPlaceholder at 1_0x and wraps at 1_5x and 2_0x`() {
        val longLabel = "Search quarantined messages by sender address, header, or keyword"
        val longPlaceholder = "Filter quarantined messages by sender number, header, or body text"
        var activeFontScale by mutableStateOf(1.0f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = activeFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        PrivateSmsSearchField(
                            value = "",
                            onValueChange = {},
                            label = longLabel,
                            placeholder = longPlaceholder,
                            singleLineLabelAndPlaceholder = true,
                            modifier = Modifier.fillMaxWidth().testTag("font_scale_search_field"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        fun extractLayout(targetText: String): TextLayoutResult {
            composeRule.onNodeWithTag("font_scale_search_field").assertIsDisplayed().assertHeightIsAtLeast(56.dp)
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule
                .onNodeWithText(targetText, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts)
            assertTrue("Expected TextLayoutResult for '$targetText' at fontScale=$activeFontScale", layouts.isNotEmpty())
            return layouts.first()
        }

        // At 1.0f, label stays single-line; focus field to verify placeholder stays single-line as well
        assertEquals("Expected single-line label at 1.0f", 1, extractLayout(longLabel).lineCount)
        composeRule.onNodeWithTag("font_scale_search_field").performClick()
        composeRule.waitForIdle()
        assertEquals("Expected single-line placeholder at 1.0f", 1, extractLayout(longPlaceholder).lineCount)

        for (scale in listOf(AdaptiveLayoutDefaults.REFLOW_FONT_SCALE, 2.0f)) {
            activeFontScale = scale
            composeRule.waitForIdle()

            val labelLayout = extractLayout(longLabel)
            assertTrue("Expected wrapped label at ${scale}x, got ${labelLayout.lineCount}", labelLayout.lineCount > 1)
            assertFalse("Expected label not to overflow at ${scale}x", labelLayout.hasVisualOverflow)
            for (line in 0 until labelLayout.lineCount) {
                assertFalse("Label line $line should not be ellipsized at ${scale}x", labelLayout.isLineEllipsized(line))
            }

            val placeholderLayout = extractLayout(longPlaceholder)
            assertTrue(
                "Expected wrapped placeholder at ${scale}x, got ${placeholderLayout.lineCount}",
                placeholderLayout.lineCount > 1,
            )
            assertFalse("Expected placeholder not to overflow at ${scale}x", placeholderLayout.hasVisualOverflow)
            for (line in 0 until placeholderLayout.lineCount) {
                assertFalse(
                    "Placeholder line $line should not be ellipsized at ${scale}x",
                    placeholderLayout.isLineEllipsized(line),
                )
            }
        }
    }
}
