package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CustomSmsRuleCopyFormattersTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `every CustomSmsParserRuleValidationError maps to a distinct non-empty string without underscores`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val errors = CustomSmsParserRuleValidationError.entries
        assertEquals(10, errors.size)

        val resolvedMessages = errors.map { resolveCustomSmsRuleValidationError(resources, it) }
        resolvedMessages.forEachIndexed { index, message ->
            val error = errors[index]
            assertTrue("Expected non-blank message for $error", message.isNotBlank())
            assertFalse("Message for $error must not contain underscores: $message", message.contains('_'))
            assertNotEquals("Message for $error must not equal raw enum name", error.name, message)
        }
        assertEquals(
            "All 10 validation errors must map to distinct localized messages",
            errors.size,
            resolvedMessages.toSet().size,
        )
    }

    @Test
    fun `direction and transaction state formatters map every enum to distinct human-readable labels`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources

        val directions = TransactionDirection.entries
        val directionLabels = directions.map { resolveTransactionDirectionLabel(resources, it) }
        directions.forEachIndexed { index, direction ->
            val label = directionLabels[index]
            assertTrue("Expected non-blank label for $direction", label.isNotBlank())
            assertFalse("Label for $direction must not contain underscores: $label", label.contains('_'))
            assertNotEquals("Label for $direction must not equal raw enum name", direction.name, label)
        }
        assertEquals(directions.size, directionLabels.toSet().size)

        val states = FinancialTransactionState.entries
        val stateLabels = states.map { resolveTransactionStateLabel(resources, it) }
        states.forEachIndexed { index, state ->
            val label = stateLabels[index]
            assertTrue("Expected non-blank label for $state", label.isNotBlank())
            assertFalse("Label for $state must not contain underscores: $label", label.contains('_'))
            assertNotEquals("Label for $state must not equal raw enum name", state.name, label)
        }
        assertEquals(states.size, stateLabels.toSet().size)
    }

    @Test
    fun `composable formatters render localized validation error, direction, and state copy`() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    Text(formatCustomSmsRuleValidationError(CustomSmsParserRuleValidationError.TOO_MANY_KEYWORDS))
                    Text(formatCustomSmsRuleValidationError(CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS))
                    Text(formatTransactionDirectionLabel(TransactionDirection.DEBIT))
                    Text(formatTransactionStateLabel(FinancialTransactionState.POSTED_EXPENSE))
                }
            }
        }

        composeRule.onNodeWithText("Too many keywords (max 16 per direction).").assertIsDisplayed()
        composeRule.onNodeWithText("Sender pattern cannot contain control characters or line breaks.").assertIsDisplayed()
        composeRule.onNodeWithText("Debit").assertIsDisplayed()
        composeRule.onNodeWithText("Posted Expense").assertIsDisplayed()
    }
}
