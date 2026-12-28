package com.mysmsapp.privatesms.feature.blocking

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
class WaveN902Report1909HistoryFontScaleTest {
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

    private val longSenderAddress = "VM-UNSOLICITED-PROMOTIONAL-LOAN-MARKETING-AGGREGATOR-9901"

    private fun renderHistoryAndGetSenderLayout(): TextLayoutResult {
        val sampleItem =
            Trai1909ReportItem(
                reportId = "rep-n902",
                senderAddress = longSenderAddress,
                normalizedSender = longSenderAddress,
                complaintExcerpt = "Instant loan offer spam message",
                dispatchedPayload = "Instant loan offer spam message, $longSenderAddress, 01/01/26",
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

        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithText(longSenderAddress)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for senderDisplay", layouts.isNotEmpty())
        return layouts.first()
    }

    @Test
    @Config(qualifiers = "w390dp-h920dp-xxhdpi", fontScale = 1.0f)
    fun report1909HistoryCard_preservesSingleLineSenderAtStandardFontScale() {
        val layout = renderHistoryAndGetSenderLayout()
        assertEquals("Expected single-line sender at 1.0f fontScale", 1, layout.lineCount)
    }

    @Test
    @Config(qualifiers = "w320dp-h920dp-xxhdpi", fontScale = 1.5f)
    fun report1909HistoryCard_wrapsSenderDisplayWithoutEllipsisAt150PercentFontScale() {
        val layout = renderHistoryAndGetSenderLayout()
        assertTrue("Expected multi-line senderDisplay at 1.5f, got ${layout.lineCount}", layout.lineCount > 1)
        assertFalse("Expected no visual overflow at 1.5f", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Sender line $line should not be ellipsized at 1.5f", layout.isLineEllipsized(line))
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h920dp-xxhdpi", fontScale = 2.0f)
    fun report1909HistoryCard_wrapsSenderDisplayWithoutEllipsisAt200PercentFontScale() {
        val layout = renderHistoryAndGetSenderLayout()
        assertTrue("Expected multi-line senderDisplay at 2.0f, got ${layout.lineCount}", layout.lineCount > 1)
        assertFalse("Expected no visual overflow at 2.0f", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Sender line $line should not be ellipsized at 2.0f", layout.isLineEllipsized(line))
        }
    }
}
