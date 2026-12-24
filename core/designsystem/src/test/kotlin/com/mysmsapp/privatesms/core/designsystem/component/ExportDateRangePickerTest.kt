package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class ExportDateRangePickerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun presetChipsUpdateFilterAndCustomChipOpensDateRangeDialog() {
        val fixedNow = 1_770_000_000_000L
        var filter by mutableStateOf(ExportDateRangeFilter.allMessages())

        composeRule.setContent {
            MySmsTheme {
                ExportDateRangeSelector(
                    selectedFilter = filter,
                    onFilterChange = { filter = it },
                    nowEpochMsProvider = { fixedNow },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}all_messages")
            .assertIsDisplayed()
            .assertIsSelected()

        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}last_30_days")
            .performClick()
        composeRule.waitForIdle()
        assertEquals(ExportDateRangePreset.LAST_30_DAYS, filter.preset)
        assertEquals(fixedNow - ExportDateRangeFilter.DAYS_30_MS, filter.startEpochMs)
        assertNull(filter.endEpochMs)

        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}custom")
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_DIALOG)
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_ALL_BTN)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(ExportDateRangePreset.ALL_MESSAGES, filter.preset)
        assertNull(filter.startEpochMs)
        assertNull(filter.endEpochMs)
    }
}
