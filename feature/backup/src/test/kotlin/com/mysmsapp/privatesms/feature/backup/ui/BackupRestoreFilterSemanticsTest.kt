package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackupRestoreFilterSemanticsTest {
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

    @Test
    fun restorePreviewFilterRows_mergeTitleAndSubtitleAndExposeContextualChooseLabels() {
        val preview = samplePreview()

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                Column {
                    RestorePreviewMessageFiltersSection(
                        preview = preview,
                        selection = preview.defaultSelection(),
                        enabled = true,
                        onOpenConversationPicker = {},
                        onOpenDateRangePicker = {},
                        onClearFilters = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Conversations filter title and summary merge into one semantic group
        composeRule
            .onNodeWithText("Conversations", useUnmergedTree = false)
            .assertIsDisplayed()
            .assertTextEquals("Conversations", "All conversations (2)")

        // Date range filter title and summary merge into one semantic group
        val dateRangeNode =
            composeRule
                .onNodeWithText("Date range", useUnmergedTree = false)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val dateRangeTexts =
            dateRangeNode.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertEquals(2, dateRangeTexts.size)
        assertEquals("Date range", dateRangeTexts[0])
        assertTrue(
            "Expected merged date range subtitle to include 'All dates', got: ${dateRangeTexts[1]}",
            dateRangeTexts[1].contains("All dates"),
        )

        // Both Choose buttons expose contextual WCAG 2.5.3 labels starting with visible text "Choose"
        composeRule
            .onNodeWithTag("restore_preview_conversations_btn")
            .assertIsDisplayed()
            .assertTextEquals("Choose")
            .assertContentDescriptionEquals("Choose, Conversations")

        composeRule
            .onNodeWithTag("restore_preview_date_range_btn")
            .assertIsDisplayed()
            .assertTextEquals("Choose")
            .assertContentDescriptionEquals("Choose, Date range")
    }

    private fun samplePreview(): RestoreArchivePreview =
        RestoreArchivePreview(
            smsCount = 6,
            mmsCount = 0,
            attachmentCount = 0,
            conversations =
                listOf(
                    RestoreConversationSummary(
                        conversationKey = "+15550001111",
                        displayLabel = "Alice Family",
                        messageCount = 4,
                        earliestTimestampEpochMs = 1_765_000_000_000L,
                        latestTimestampEpochMs = 1_765_172_800_000L,
                        latestSnippet = "Dinner tonight?",
                    ),
                    RestoreConversationSummary(
                        conversationKey = "+15550002222",
                        displayLabel = "Bob Work",
                        messageCount = 2,
                        earliestTimestampEpochMs = 1_765_000_000_000L,
                        latestTimestampEpochMs = 1_765_086_400_000L,
                        latestSnippet = "Project update",
                    ),
                ),
            earliestTimestampEpochMs = 1_765_000_000_000L,
            latestTimestampEpochMs = 1_765_172_800_000L,
        )
}
