package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
class AttachmentPickerMenuTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun showsMediaContactAndFilesItemsWith48dpTargetsAndDismissesOnClick() {
        var dismissCount = 0
        var mediaClicks = 0
        var contactClicks = 0
        var fileClicks = 0
        var fallbackClicks = 0

        composeRule.setContent {
            MySmsTheme {
                AttachmentPickerMenu(
                    expanded = true,
                    onDismissRequest = { dismissCount += 1 },
                    onFallbackAttachClick = { fallbackClicks += 1 },
                    onAttachVisualMediaClick = { mediaClicks += 1 },
                    onAttachContactClick = { contactClicks += 1 },
                    onAttachDocumentClick = { fileClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AttachmentPickerMenuTestTags.Default.media)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Photos & videos").assertIsDisplayed()

        composeRule
            .onNodeWithTag(AttachmentPickerMenuTestTags.Default.contact)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Contact").assertIsDisplayed()

        composeRule
            .onNodeWithTag(AttachmentPickerMenuTestTags.Default.files)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Audio & files").assertIsDisplayed()

        composeRule.onNodeWithTag(AttachmentPickerMenuTestTags.Default.contact).performClick()
        assertEquals(1, dismissCount)
        assertEquals(1, contactClicks)
        assertEquals(0, mediaClicks)
        assertEquals(0, fileClicks)
        assertEquals(0, fallbackClicks)
    }

    @Test
    fun hidesContactAndRoutesNullCallbacksToFallback() {
        var dismissCount = 0
        var fallbackClicks = 0
        val customTags =
            AttachmentPickerMenuTestTags(
                media = "custom_media",
                contact = "custom_contact",
                files = "custom_files",
            )

        composeRule.setContent {
            MySmsTheme {
                AttachmentPickerMenu(
                    expanded = true,
                    onDismissRequest = { dismissCount += 1 },
                    onFallbackAttachClick = { fallbackClicks += 1 },
                    onAttachVisualMediaClick = null,
                    onAttachContactClick = null,
                    onAttachDocumentClick = null,
                    testTags = customTags,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_media").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onAllNodesWithTag("custom_contact").assertCountEquals(0)
        composeRule.onNodeWithTag("custom_files").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Audio & contact card").assertIsDisplayed()

        composeRule.onNodeWithTag("custom_media").performClick()
        composeRule.onNodeWithTag("custom_files").performClick()
        assertEquals(2, dismissCount)
        assertEquals(2, fallbackClicks)
    }

    @Test
    fun rendersAllMenuItemsAt200PercentFontScaleOn320dpViewport() {
        var fileClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        AttachmentPickerMenu(
                            expanded = true,
                            onDismissRequest = {},
                            onFallbackAttachClick = {},
                            onAttachVisualMediaClick = {},
                            onAttachContactClick = {},
                            onAttachDocumentClick = { fileClicks += 1 },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AttachmentPickerMenuTestTags.Default.media)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(AttachmentPickerMenuTestTags.Default.contact)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(AttachmentPickerMenuTestTags.Default.files)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, fileClicks)
    }

    @Test
    fun showsContactAsTextAndContactCardWhenInsertContactTextIsWired() {
        var dismissCount = 0
        var contactTextClicks = 0
        var contactCardClicks = 0

        composeRule.setContent {
            MySmsTheme {
                AttachmentPickerMenu(
                    expanded = true,
                    onDismissRequest = { dismissCount += 1 },
                    onFallbackAttachClick = {},
                    onAttachVisualMediaClick = {},
                    onAttachContactClick = { contactCardClicks += 1 },
                    onAttachDocumentClick = {},
                    onInsertContactTextClick = { contactTextClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AttachmentPickerMenuTestTags.Default.contactText)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Contact as text (SMS)").assertIsDisplayed()

        composeRule
            .onNodeWithTag(AttachmentPickerMenuTestTags.Default.contact)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Contact card (MMS)").assertIsDisplayed()

        composeRule.onNodeWithTag(AttachmentPickerMenuTestTags.Default.contactText).performClick()
        assertEquals(1, dismissCount)
        assertEquals(1, contactTextClicks)
        assertEquals(0, contactCardClicks)
    }

    @Test
    fun rendersContactAsTextAndContactCardAt200PercentFontScaleOn320dpViewport() {
        var contactTextClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        AttachmentPickerMenu(
                            expanded = true,
                            onDismissRequest = {},
                            onFallbackAttachClick = {},
                            onAttachVisualMediaClick = {},
                            onAttachContactClick = {},
                            onAttachDocumentClick = {},
                            onInsertContactTextClick = { contactTextClicks += 1 },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AttachmentPickerMenuTestTags.Default.contactText)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag(AttachmentPickerMenuTestTags.Default.contact)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        assertEquals(1, contactTextClicks)
    }
}
