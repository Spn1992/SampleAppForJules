package com.mysmsapp.privatesms.feature.blocking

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
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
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
class WaveN703BlockingReflowAndScrollTest {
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
    fun blockingScreenTopBar_wrapsActionsAndPreservesTouchTargetsAt320dpAnd200PercentScale() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(state = BlockingUiState())
            }
        }
        composeRule.waitForIdle()

        val backBounds =
            composeRule
                .onNodeWithTag("blocking_back_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val reportBounds =
            composeRule
                .onNodeWithTag("blocking_open_report_1909_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val moreBounds =
            composeRule
                .onNodeWithTag("blocking_more_options_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()

        assertTrue("Expected back button within 320dp (bounds=$backBounds)", backBounds.right <= 321.dp)
        assertTrue("Expected report 1909 button within 320dp (bounds=$reportBounds)", reportBounds.right <= 321.dp)
        assertTrue("Expected more options button within 320dp (bounds=$moreBounds)", moreBounds.right <= 321.dp)
    }

    @Test
    fun report1909HistoryOverlay_emptyStateScrollsAndKeepsCloseVisibleAt320dpAnd200PercentScale() {
        composeRule.setContent {
            MySmsTheme {
                Report1909HistoryOverlay(
                    overlay = BlockingOverlayState.Report1909History(),
                    historyState = Report1909HistoryContentState.Empty,
                    filteredReports = emptyList(),
                    filterQuery = "",
                    onDismissStatusBanner = {},
                    onRetryLoad = {},
                    onFilterQueryChanged = {},
                    onClearFilter = {},
                    onReReportOrRetry = {},
                    onRequestDeleteEntry = {},
                    onConfirmDeleteEntry = {},
                    onDismissDeleteConfirmation = {},
                    onNewReport = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val closeBounds =
            composeRule
                .onNodeWithTag("report_1909_history_close_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected Close button within 320dp (bounds=$closeBounds)", closeBounds.right <= 321.dp)
        composeRule.onNodeWithTag("report_1909_history_empty_state").assertIsDisplayed()
    }

    @Test
    fun report1909HistoryOverlay_populatedLazyColumnRendersWithoutCrashAt320dpAnd200PercentScale() {
        val sampleItem =
            Trai1909ReportItem(
                reportId = "rep-1",
                senderAddress = "VM-SPAMCO-P",
                normalizedSender = "VM-SPAMCO-P",
                complaintExcerpt = "Instant loan offer spam message",
                dispatchedPayload = "Instant loan offer spam message, VM-SPAMCO-P, 01/01/26",
                status = Trai1909ReportStatus.QUEUED,
                createdAtEpochMillis = 1_770_000_000_000L,
                updatedAtEpochMillis = 1_770_000_000_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                Report1909HistoryOverlay(
                    overlay = BlockingOverlayState.Report1909History(),
                    historyState = Report1909HistoryContentState.Populated(listOf(sampleItem)),
                    filteredReports = listOf(sampleItem),
                    filterQuery = "SPAM",
                    onDismissStatusBanner = {},
                    onRetryLoad = {},
                    onFilterQueryChanged = {},
                    onClearFilter = {},
                    onReReportOrRetry = {},
                    onRequestDeleteEntry = {},
                    onConfirmDeleteEntry = {},
                    onDismissDeleteConfirmation = {},
                    onNewReport = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val clearBounds =
            composeRule
                .onNodeWithTag("report_1909_history_clear_filter_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected Clear filter button within 320dp (bounds=$clearBounds)", clearBounds.right <= 321.dp)
        composeRule.onNodeWithTag("report_1909_history_list").assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_history_row_rep-1").assertIsDisplayed()
    }
}
