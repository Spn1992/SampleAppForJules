package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN703BackupReflowAndScrollTest {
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

    private val tags =
        ConversationSelectionPickerTags(
            sheetTag = "n703_picker_sheet",
            searchInputTag = "n703_picker_search",
            itemTagPrefix = "n703_picker_item_",
            allButtonTag = "n703_picker_all",
            applyButtonTag = "n703_picker_apply",
            errorBoxTag = "n703_picker_error",
            retryButtonTag = "n703_picker_retry",
        )

    private val copy =
        ConversationSelectionPickerCopy(
            title = "Select conversations",
            subtitle = "Choose which threads to include in your backup.",
            searchLabel = "Search conversations",
            emptyText = "No conversations match your search.",
            allButtonLabel = "All conversations",
            applyButtonLabel = "Apply selection",
            loadingText = "Loading conversations...",
            retryButtonLabel = "Retry",
        )

    @Test
    fun conversationFilterSummaryRow_wrapsWithoutClippingAt320dpAnd200PercentScale() {
        composeRule.setContent {
            MySmsTheme {
                ConversationFilterSummaryRow(
                    title = "Selected conversations for encrypted backup",
                    subtitle = "3 threads selected out of 42 total conversations",
                    buttonLabel = "Choose",
                    buttonTestTag = "n703_filter_choose_btn",
                    onClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val buttonBounds =
            composeRule
                .onNodeWithTag("n703_filter_choose_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected Choose button within 320dp (bounds=$buttonBounds)", buttonBounds.right <= 321.dp)
    }

    @Test
    fun conversationSelectionPickerSheet_errorAndEmptyStatesRenderScrollablyWithoutCrash() {
        composeRule.setContent {
            MySmsTheme {
                ConversationSelectionPickerSheet(
                    items = emptyList<String>(),
                    selectedKeys = emptySet(),
                    itemKey = { it },
                    matchesQuery = { _, _ -> true },
                    itemTitle = { it },
                    itemDetail = { it },
                    searchQuery = "",
                    onUpdateSearchQuery = {},
                    onApplySelection = {},
                    onDismiss = {},
                    tags = tags,
                    copy = copy,
                    errorMessage = "Could not load conversation list from local storage.",
                    onRetry = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("n703_picker_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("n703_picker_error").assertIsDisplayed()
        val retryBounds =
            composeRule
                .onNodeWithTag("n703_picker_retry")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected Retry button within 320dp (bounds=$retryBounds)", retryBounds.right <= 321.dp)
    }
}
