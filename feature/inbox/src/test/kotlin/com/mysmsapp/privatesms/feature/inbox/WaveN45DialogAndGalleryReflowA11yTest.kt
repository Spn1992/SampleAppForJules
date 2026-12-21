package com.mysmsapp.privatesms.feature.inbox

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h480dp-xxhdpi")
class WaveN45DialogAndGalleryReflowA11yTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun groupRenameDialog_scrollsAndKeepsHeadingInputCounterAnd48dpActionsClickableAt200PercentScaleAnd320dp() {
        var savedValue: String? = "unset"
        var dismissed = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    GroupRenameDialog(
                        currentName = "Family Weekend Planning Group",
                        fallbackTitle = "Aarav, Meera, Kabir",
                        onSave = { savedValue = it },
                        onDismiss = { dismissed = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("group_rename_dialog").assertIsDisplayed()
        composeRule
            .onNodeWithText("Rename group")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithTag("group_rename_text_field").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("group_rename_char_counter", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        assertScrollable48dpActionClickable("group_rename_clear_button")
        assertEquals(null, savedValue)

        assertScrollable48dpActionClickable("group_rename_save_button")
        assertEquals("Family Weekend Planning Group", savedValue)

        assertScrollable48dpActionClickable("group_rename_cancel_button")
        assertTrue(dismissed)
    }

    @Test
    fun threadGalleryFileItemCard_keepsInlineAtDefaultScaleAndStacksAtNarrowWidthOrLargeFontScale() {
        val longFileName = "Quarterly_Consolidated_Tax_Statement_FY2026_Final_Signed.pdf"
        var cardWidthDp by mutableStateOf(326.dp)
        var cardFontScale by mutableStateOf(1.0f)
        var showInChatClicks = 0
        var fileClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = cardFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(cardWidthDp)) {
                        ThreadGalleryFileItemCard(
                            item = sampleFileItem(longFileName),
                            index = 0,
                            isSelectionMode = false,
                            isSelected = false,
                            selectedStateLabel = "Selected",
                            notSelectedStateLabel = "Not selected",
                            onToggleSelect = {},
                            onFileClick = { fileClicks += 1 },
                            onShowInChat = { showInChatClicks += 1 },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val inlineFile = fileNameBounds(longFileName)
        val inlineAction = showInChatBounds()
        assertTrue("Expected inline action at 326.dp/1.0f", inlineAction.left >= inlineFile.right && inlineAction.top < inlineFile.bottom)

        cardWidthDp = 288.dp
        composeRule.waitForIdle()
        assertTrue("Expected stacked action at 288.dp (< 300.dp)", showInChatBounds().top >= fileNameBounds(longFileName).bottom)

        cardWidthDp = 326.dp
        cardFontScale = 1.3f
        composeRule.waitForIdle()
        assertTrue("Expected stacked action at fontScale 1.3f", showInChatBounds().top >= fileNameBounds(longFileName).bottom)

        cardWidthDp = 320.dp
        cardFontScale = 2.0f
        composeRule.waitForIdle()
        val scaled200File = fileNameBounds(longFileName)
        assertTrue("Expected stacked action at 200% scale / 320.dp", showInChatBounds().top >= scaled200File.bottom)
        assertTrue("Expected filename wrapping at 200% scale", scaled200File.height > inlineFile.height * 2f)

        composeRule
            .onNodeWithTag("thread_gallery_file_show_in_chat_0", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertHasClickAction()
            .performClick()
        assertEquals(1, showInChatClicks)

        composeRule.onNodeWithTag("thread_gallery_file_item_0").assertIsDisplayed().performClick()
        assertEquals(1, fileClicks)
    }

    private fun assertScrollable48dpActionClickable(tag: String) {
        composeRule
            .onNodeWithTag(tag)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertHasClickAction()
            .performClick()
    }

    private fun fileNameBounds(fileName: String) =
        composeRule.onNodeWithText(fileName, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun showInChatBounds() =
        composeRule.onNodeWithTag("thread_gallery_file_show_in_chat_0", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun sampleFileItem(fileName: String) =
        ThreadGalleryFileItem(
            messageId = "mms-45",
            part =
                ThreadMmsPart(
                    partId = 45L,
                    contentType = "application/pdf",
                    partUri = Uri.parse("content://mms/part/45"),
                    filename = fileName,
                ),
            timestampEpochMs = 1_760_000_000_000L,
            displayName = fileName,
            typeLabel = "PDF",
            sizeBytes = 2_450_000L,
        )
}
