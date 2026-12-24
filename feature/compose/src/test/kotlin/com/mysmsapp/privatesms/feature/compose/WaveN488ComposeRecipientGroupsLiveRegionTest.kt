package com.mysmsapp.privatesms.feature.compose

import android.os.Build
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN488ComposeRecipientGroupsLiveRegionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recipientGroupsEmptyBranches_bothExposePoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                ComposeRecipientGroupsSheet(
                    uiState =
                        ComposeUiState(
                            hasReadContactsPermission = true,
                            isLoadingContactLabels = false,
                            contactLabels = emptyList(),
                            savedRecipientLists = emptyList(),
                        ),
                    onDismiss = {},
                    onSelectContactLabel = {},
                    onSelectSavedList = {},
                    onRenameSavedList = {},
                    onOverwriteSavedList = {},
                    onDeleteSavedList = {},
                    onAllowContactsClick = {},
                    onOpenContactsSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.GROUPS_SHEET_EMPTY_LABELS_TEXT)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag(ComposeTestTags.GROUPS_SHEET_EMPTY_SAVED_LISTS_TEXT)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }
}
