package com.mysmsapp.privatesms.feature.settings

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode

internal fun ComposeTestRule.scrollToSettingsTag(tag: String): SemanticsNodeInteraction {
    onNodeWithTag(SettingsTestTags.SETTINGS_HUB_LIST).performScrollToNode(hasTestTag(tag))
    waitForIdle()
    return onNodeWithTag(tag)
}

internal fun ComposeTestRule.scrollToSettingsText(
    text: String,
    substring: Boolean = false,
): SemanticsNodeInteraction {
    onNodeWithTag(SettingsTestTags.SETTINGS_HUB_LIST).performScrollToNode(hasText(text, substring = substring))
    waitForIdle()
    return onNodeWithTag(SettingsTestTags.SETTINGS_HUB_LIST)
}

internal fun ComposeTestRule.openSettingsHubCategory(categoryCardTag: String) {
    scrollToSettingsTag(categoryCardTag).performClick()
    waitForIdle()
}

internal fun ComposeTestRule.navigateBackSettingsSubScreen() {
    onNodeWithTag(SettingsTestTags.SETTINGS_SUBSCREEN_BACK_BUTTON).performClick()
    waitForIdle()
}
