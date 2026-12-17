package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ReplyExtrasComponentsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun signaturePreviewRow_showsDisableButtonAndInvokesCallback() {
        var disableClicks = 0
        composeRule.setContent {
            MySmsTheme {
                SignaturePreviewRow(
                    previewText = "Signature: -- Work SIM",
                    disableActionLabel = "Hide",
                    previewTestTag = "sig_preview_tag",
                    disableButtonTestTag = "sig_hide_tag",
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    onDisableSignatureClick = { disableClicks += 1 },
                )
            }
        }

        composeRule.onNodeWithTag("sig_preview_tag").assertIsDisplayed()
        composeRule.onNodeWithText("Signature: -- Work SIM").assertIsDisplayed()
        composeRule
            .onNodeWithTag("sig_hide_tag")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, disableClicks)
    }

    @Test
    fun signaturePreviewRow_hidesDisableButtonWhenCallbackIsNull() {
        composeRule.setContent {
            MySmsTheme {
                SignaturePreviewRow(
                    previewText = "Signature: -- Global",
                    disableActionLabel = "Hide",
                    previewTestTag = "sig_preview_tag",
                    disableButtonTestTag = "sig_hide_tag",
                    onDisableSignatureClick = null,
                )
            }
        }

        composeRule.onNodeWithTag("sig_preview_tag").assertIsDisplayed()
        composeRule.onNodeWithTag("sig_hide_tag").assertDoesNotExist()
    }

    @Test
    fun quickReplyTemplateStrip_rendersChipsAndDispatchesSelectedTemplate() {
        val selected = mutableListOf<String>()
        composeRule.setContent {
            MySmsTheme {
                QuickReplyTemplateStrip(
                    templates = listOf("On my way", "Call you back"),
                    onSelectTemplate = { selected += it },
                    stripTestTag = "quick_strip_tag",
                    chipTestTag = { index -> "quick_chip_$index" },
                )
            }
        }

        composeRule.onNodeWithTag("quick_strip_tag").assertIsDisplayed()
        composeRule
            .onNodeWithTag("quick_chip_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("quick_chip_1").assertIsDisplayed().performClick()
        assertEquals(listOf("On my way", "Call you back"), selected)
    }

    @Test
    fun quickReplyTemplateStrip_rendersNothingWhenEmpty() {
        composeRule.setContent {
            MySmsTheme {
                QuickReplyTemplateStrip(
                    templates = emptyList(),
                    onSelectTemplate = {},
                    stripTestTag = "quick_strip_tag",
                    chipTestTag = { index -> "quick_chip_$index" },
                )
            }
        }

        composeRule.onNodeWithTag("quick_strip_tag").assertDoesNotExist()
    }
}
