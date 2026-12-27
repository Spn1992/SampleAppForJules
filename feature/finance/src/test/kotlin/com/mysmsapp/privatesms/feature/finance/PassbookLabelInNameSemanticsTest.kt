package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookLabelInNameSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun cashflowTrendAndForecastChips_startAccessibleNamesWithVisibleLabels() {
        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = PassbookCashflowTrendSummary(),
                    hideBalances = false,
                    forecast = PassbookForwardCashflowSummary.EMPTY,
                    initialMode = PassbookCashflowDisplayMode.HISTORY,
                )
            }
        }

        assertContentDescriptionStartsWith(PassbookAnalyticsTestTags.CASHFLOW_MODE_HISTORY, "History")
        assertContentDescriptionStartsWith(PassbookAnalyticsTestTags.CASHFLOW_MODE_FORECAST, "Forecast")
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_FORECAST).performClick()
        composeRule.waitForIdle()

        assertContentDescriptionStartsWith(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_30D, "30d")
        assertContentDescriptionStartsWith(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_60D, "60d")
        assertContentDescriptionStartsWith(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_90D, "90d")
        val incomeNode =
            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_INCLUDE_INCOME_TOGGLE)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val incomeText =
            incomeNode.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(separator = " ") { it.text }
                .orEmpty()
        assertTrue(incomeText.startsWith("Include recurring income"))
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun dateSelectorField_exposesVisiblePickerTextAndClearDateLabelInName() {
        val sampleEpochMillis =
            LocalDate
                .of(2026, 3, 15)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()

        setDateSelectorFieldsContent(sampleEpochMillis)

        val setPickerNode = composeRule.onNodeWithTag("test_picker_set").assertIsDisplayed().fetchSemanticsNode()
        assertNull(setPickerNode.config.getOrNull(SemanticsProperties.ContentDescription))
        assertTrue(mergedTextOf(setPickerNode).contains("Pick date"))
        assertEquals("Pick date", setPickerNode.config.getOrNull(SemanticsActions.OnClick)?.label)

        val clearNode = composeRule.onNodeWithTag("test_clear_set").assertIsDisplayed().fetchSemanticsNode()
        val clearCd =
            clearNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertEquals("Clear date, Clear target date", clearCd)

        val unsetPickerNode = composeRule.onNodeWithTag("test_picker_unset").assertIsDisplayed().fetchSemanticsNode()
        assertNull(unsetPickerNode.config.getOrNull(SemanticsProperties.ContentDescription))
        val unsetText = mergedTextOf(unsetPickerNode)
        assertTrue(unsetText.contains("No due date"))
        assertTrue(unsetText.contains("Pick date"))

        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    private fun setDateSelectorFieldsContent(sampleEpochMillis: Long) {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    PassbookDateSelectorField(
                        label = "Target date (optional)",
                        selectedEpochMillis = sampleEpochMillis,
                        unsetPlaceholder = "No target date",
                        onOpenDatePicker = {},
                        pickerButtonTestTag = "test_picker_set",
                        valueTextTestTag = "test_value_set",
                        zoneId = ZoneOffset.UTC,
                        clearSupplementalContext = "Clear target date",
                        clearButtonTestTag = "test_clear_set",
                        onClearDate = {},
                    )
                    PassbookDateSelectorField(
                        label = "Due date (optional)",
                        selectedEpochMillis = null,
                        unsetPlaceholder = "No due date",
                        onOpenDatePicker = {},
                        pickerButtonTestTag = "test_picker_unset",
                        valueTextTestTag = "test_value_unset",
                        zoneId = ZoneOffset.UTC,
                    )
                }
            }
        }
    }

    private fun mergedTextOf(node: androidx.compose.ui.semantics.SemanticsNode): String =
        node.config
            .getOrNull(SemanticsProperties.Text)
            ?.joinToString(separator = " ") { it.text }
            .orEmpty()

    private fun assertContentDescriptionStartsWith(
        testTag: String,
        expectedPrefix: String,
    ) {
        val node = composeRule.onNodeWithTag(testTag).assertIsDisplayed().fetchSemanticsNode()
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertTrue(
            "Expected contentDescription '$cd' on '$testTag' to start with '$expectedPrefix'",
            cd.startsWith(expectedPrefix),
        )
    }
}
