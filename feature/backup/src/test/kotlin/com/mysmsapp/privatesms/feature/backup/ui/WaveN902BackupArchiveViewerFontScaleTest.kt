package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveAttachmentMetadata
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerConversation
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h920dp-xxhdpi")
class WaveN902BackupArchiveViewerFontScaleTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private fun extractLayout(
        text: String,
        substring: Boolean = false,
    ): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithText(text, substring = substring, useUnmergedTree = true)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for '$text'", layouts.isNotEmpty())
        return layouts.first()
    }

    private fun renderViewer(
        uiState: BackupArchiveViewerUiState,
        widthDp: Int,
        fontScale: Float,
    ) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme(themePreference = ThemePreference.LIGHT) {
                    Box(modifier = Modifier.width(widthDp.dp)) {
                        BackupArchiveViewerScreen(
                            state = uiState,
                            onSearchQueryChange = {},
                            onLoadMoreConversations = {},
                            onLoadMoreSearchHits = {},
                            onOpenConversation = { _, _ -> },
                            onBackToConversations = {},
                            onLoadMoreMessages = {},
                            onRestoreConversation = {},
                            onRequestUnlockVault = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertWrappedWithoutEllipsis(
        label: String,
        layout: TextLayoutResult,
    ) {
        assertTrue("Expected $label to wrap onto >1 line, got ${layout.lineCount}", layout.lineCount > 1)
        assertFalse("Expected $label not to overflow", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("$label line $line should not be ellipsized", layout.isLineEllipsized(line))
        }
    }

    @Test
    fun archiveOverview_reflowsHeaderAndConversationRowWithoutClippingAt200PercentScale() {
        val longArchiveName = "encrypted-quarterly-financial-statements-and-family-messages-2026-12.psmsbak"
        val longConversationLabel = "National Regional Customer Support & Priority Concierge Desk"
        val uiState =
            BackupArchiveViewerUiState(
                archiveDisplayName = longArchiveName,
                totalConversations = 1,
                totalMessages = 4,
                conversations =
                    listOf(
                        ArchiveViewerConversation(
                            conversationKey = "+15559990000",
                            displayLabel = longConversationLabel,
                            senderAddress = "+15559990000",
                            messageCount = 4,
                            latestTimestampEpochMs = 1_700_000_000_000L,
                            latestSnippet = "Your quarterly statement is ready.",
                        ),
                    ),
            )

        renderViewer(uiState = uiState, widthDp = 320, fontScale = 2.0f)

        composeRule.onNodeWithText(longArchiveName).assert(isHeading())
        assertWrappedWithoutEllipsis("archive name", extractLayout(longArchiveName))

        val badgeBounds =
            composeRule
                .onNodeWithTag(BackupArchiveViewerTestTags.READ_ONLY_BADGE)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Expected Read-only badge within 320dp ($badgeBounds)", badgeBounds.right <= 321.dp)

        composeRule
            .onNodeWithTag("archive_viewer_conv_row_+15559990000")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(56.dp)
        assertWrappedWithoutEllipsis("conversation label", extractLayout(longConversationLabel))
    }

    @Test
    fun archiveOverview_preservesSingleLineTruncationAtStandardFontScale() {
        val longArchiveName = "encrypted-quarterly-financial-statements-and-family-messages-2026-12.psmsbak"
        val longConversationLabel = "National Regional Customer Support & Priority Concierge Desk Extended Name"
        val uiState =
            BackupArchiveViewerUiState(
                archiveDisplayName = longArchiveName,
                totalConversations = 1,
                totalMessages = 1,
                conversations =
                    listOf(
                        ArchiveViewerConversation(
                            conversationKey = "+15559990001",
                            displayLabel = longConversationLabel,
                            senderAddress = "+15559990001",
                            messageCount = 1,
                            latestTimestampEpochMs = 1_700_000_000_000L,
                            latestSnippet = "Hello",
                        ),
                    ),
            )

        renderViewer(uiState = uiState, widthDp = 390, fontScale = 1.0f)

        assertEquals(1, extractLayout(longArchiveName).lineCount)
        assertEquals(1, extractLayout(longConversationLabel).lineCount)
    }

    @Test
    fun archiveThreadAttachmentChip_wrapsLongSummaryAt150PercentFontScale() {
        val longFileName = "quarterly_household_utility_payment_confirmation_receipt_2026_12.pdf"
        val uiState =
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                selectedConversationKey = "+15551234567",
                selectedConversationLabel = "Alice Smith",
                threadMessages =
                    listOf(
                        ArchiveViewerMessage(
                            id = 1L,
                            conversationKey = "+15551234567",
                            senderLabel = "Alice Smith",
                            senderAddress = "+15551234567",
                            timestampEpochMs = 1_700_000_000_000L,
                            isIncoming = true,
                            protocol = ArchiveMessageProtocol.MMS,
                            body = "Attached receipt",
                            storageScope = ArchiveMessageScope.INBOX,
                            attachments =
                                listOf(
                                    ArchiveAttachmentMetadata(
                                        contentType = "application/pdf",
                                        fileName = longFileName,
                                        byteSize = 24_576L,
                                    ),
                                ),
                        ),
                    ),
                threadTotalMessageCount = 1,
                canRestoreConversation = true,
            )

        renderViewer(uiState = uiState, widthDp = 320, fontScale = 1.5f)
        assertWrappedWithoutEllipsis("attachment summary", extractLayout(longFileName, substring = true))
    }
}
