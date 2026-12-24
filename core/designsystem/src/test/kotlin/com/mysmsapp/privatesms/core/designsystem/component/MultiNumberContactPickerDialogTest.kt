package com.mysmsapp.privatesms.core.designsystem.component

import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class MultiNumberContactPickerDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private data class PhoneOption(
        val number: String,
        val label: String?,
    )

    @Test
    fun displaysContactNameOptionalTypeLabelsAndButtonSemantics() {
        val options =
            listOf(
                PhoneOption(number = "+91 98201 44510", label = "Mobile"),
                PhoneOption(number = "+91 98112 00001", label = "   "),
                PhoneOption(number = "+91 98112 00002", label = null),
            )
        var selected: PhoneOption? = null

        composeRule.setContent {
            MySmsTheme {
                MultiNumberContactPickerDialog(
                    items = options,
                    contactDisplayName = "Anand Verma",
                    fallbackTitle = "Choose phone number",
                    cancelLabel = "Cancel",
                    primaryText = { it.number },
                    secondaryText = { it.label },
                    onSelect = { selected = it },
                    onDismiss = {},
                    dialogTestTag = "test_multi_number_dialog",
                    optionTestTagPrefix = "test_multi_number_option",
                )
            }
        }
        composeRule.waitForIdle()

        val buttonRoleMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        composeRule.onNodeWithTag("test_multi_number_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Anand Verma").assertIsDisplayed()
        composeRule.onNodeWithText("+91 98201 44510").assertIsDisplayed()
        composeRule.onNodeWithText("Mobile").assertIsDisplayed()
        composeRule.onNodeWithText("+91 98112 00001").assertIsDisplayed()
        composeRule.onNodeWithText("+91 98112 00002").assertIsDisplayed()
        composeRule.onNodeWithText("   ").assertDoesNotExist()

        composeRule.onNodeWithTag("test_multi_number_option_0").assert(buttonRoleMatcher)
        composeRule.onNodeWithTag("test_multi_number_option_1").assert(buttonRoleMatcher)
        composeRule.onNodeWithTag("test_multi_number_option_2").assert(buttonRoleMatcher)

        composeRule.onNodeWithTag("test_multi_number_option_1").performClick()
        composeRule.waitForIdle()

        assertEquals(options[1], selected)
    }

    @Test
    fun fallsBackToFallbackTitleWhenContactNameIsBlankAndDismissesOnCancel() {
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                MultiNumberContactPickerDialog(
                    items = listOf(PhoneOption(number = "+1 555 0100", label = "Work")),
                    contactDisplayName = "   ",
                    fallbackTitle = "Choose phone number",
                    cancelLabel = "Cancel",
                    primaryText = { it.number },
                    secondaryText = { it.label },
                    onSelect = {},
                    onDismiss = { dismissCount++ },
                    dialogTestTag = "test_fallback_dialog",
                    optionTestTagPrefix = "test_fallback_option",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Choose phone number").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
    }

    @Test
    fun rendersNothingWhenItemsAreEmpty() {
        composeRule.setContent {
            MySmsTheme {
                MultiNumberContactPickerDialog(
                    items = emptyList<PhoneOption>(),
                    contactDisplayName = "Anand Verma",
                    fallbackTitle = "Choose phone number",
                    cancelLabel = "Cancel",
                    primaryText = { it.number },
                    secondaryText = { it.label },
                    onSelect = {},
                    onDismiss = {},
                    dialogTestTag = "test_empty_dialog",
                    optionTestTagPrefix = "test_empty_option",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("test_empty_dialog").assertDoesNotExist()
    }
}
