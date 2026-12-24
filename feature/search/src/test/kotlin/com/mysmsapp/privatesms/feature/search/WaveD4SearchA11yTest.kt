package com.mysmsapp.privatesms.feature.search

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveD4SearchA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun filterSheet_exposesSelectableGroupOnAllFourRadioSections() {
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    isDualSimAvailable = true,
                    isContactsPermissionGranted = false,
                    onSetMediaFilter = {},
                    onSetSenderTypeFilter = {},
                    onSetDateRange = {},
                    onSetCustomDateRange = { _, _ -> },
                    onSetSimFilter = {},
                )
            }
        }

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()

        val hasSelectableGroup = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        composeRule.onNodeWithTag("search_filter_media_group").performScrollTo().assert(hasSelectableGroup)
        composeRule.onNodeWithTag("search_filter_sender_type_group").performScrollTo().assert(hasSelectableGroup)
        composeRule.onNodeWithTag("search_filter_date_group").performScrollTo().assert(hasSelectableGroup)
        composeRule.onNodeWithTag("search_filter_sim_group").performScrollTo().assert(hasSelectableGroup)
    }

    @Test
    fun filterSheet_exposesPoliteLiveRegionForContactsGuidanceAndDatePickerDialogControls() {
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    isDualSimAvailable = true,
                    isContactsPermissionGranted = false,
                    onRequestContactsPermission = {},
                    onSetSenderTypeFilter = {},
                    onSetDateRange = {},
                    onSetCustomDateRange = { _, _ -> },
                )
            }
        }

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("search_sender_type_permission_guidance")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("search_sender_type_grant_contacts_button")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onAllNodesWithText("Done").assertCountEquals(1)

        composeRule
            .onNodeWithTag("search_custom_date_range_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_custom_date_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("search_custom_date_range_picker").assertIsDisplayed()
        composeRule.onNodeWithTag("search_custom_date_picker_cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_custom_date_picker_dialog").assertDoesNotExist()
    }
}
