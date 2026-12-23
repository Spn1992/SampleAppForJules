package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposeSaveRecipientListDialogSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun saveRecipientListDialog_exposesErrorSemanticsAndPoliteLiveRegion_andClearsWhenValid() {
        var errorMessage by mutableStateOf<String?>("Enter a list name")

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    ComposeSaveRecipientListDialog(
                        initialName = "",
                        isRenameMode = false,
                        errorMessage = errorMessage,
                        onConfirm = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.SAVE_LIST_NAME_INPUT)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Enter a list name"))
        composeRule
            .onNodeWithTag(ComposeTestTags.SAVE_LIST_ERROR_TEXT, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        errorMessage = null
        composeRule.waitForIdle()

        val clearedSemantics =
            composeRule
                .onNodeWithTag(ComposeTestTags.SAVE_LIST_NAME_INPUT)
                .fetchSemanticsNode()
                .config
        assertNull(clearedSemantics.getOrElseNullable(SemanticsProperties.Error) { null })
        composeRule
            .onNodeWithTag(ComposeTestTags.SAVE_LIST_ERROR_TEXT, useUnmergedTree = true)
            .assertDoesNotExist()
    }
}
