package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN641Report1909HistoryTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `confirmSendReport1909 persists QUEUED and FAILED records and supports filter, delete, and re-report`() =
        runTest(testDispatcher) {
            val db = PrivateSmsDatabase.buildInMemoryForTest(ApplicationProvider.getApplicationContext<Context>())
            try {
                var nextResult: Report1909DispatchResult = Report1909DispatchResult.Queued
                val viewModel = createTestViewModel(db) { nextResult }
                advanceUntilIdle()

                viewModel.openReport1909Dialog(senderAddress = "VM-SPAMCO-P", messageExcerpt = "Instant loan approved")
                viewModel.confirmSendReport1909()
                advanceUntilIdle()

                val afterQueued = viewModel.uiState.value.report1909History
                assertEquals(1, afterQueued.size)
                assertEquals(Trai1909ReportStatus.QUEUED, afterQueued[0].status)
                assertEquals("VM-SPAMCO-P", afterQueued[0].normalizedSender)
                assertEquals("Instant loan approved", afterQueued[0].complaintExcerpt)

                nextResult = Report1909DispatchResult.Failed("SIM unavailable")
                viewModel.openReport1909Dialog(senderAddress = "9876543210", messageExcerpt = "Win a prize today")
                viewModel.confirmSendReport1909()
                advanceUntilIdle()

                val failedItem =
                    viewModel.uiState.value.report1909History
                        .first { it.status == Trai1909ReportStatus.FAILED }
                assertEquals(2, viewModel.uiState.value.report1909History.size)
                assertEquals("+919876543210", failedItem.normalizedSender)
                assertEquals("SIM unavailable", failedItem.failureReason)

                viewModel.updateReport1909HistoryFilter("SPAMCO")
                assertEquals(1, viewModel.uiState.value.filteredReport1909History.size)
                viewModel.clearReport1909HistoryFilter()
                assertEquals(2, viewModel.uiState.value.filteredReport1909History.size)

                viewModel.openReport1909History()
                assertEquals(BlockingOverlayState.Report1909History, viewModel.uiState.value.activeOverlay)
                viewModel.reReportOrRetryFromHistory(failedItem)
                val reportOverlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909
                assertEquals("9876543210", reportOverlay.draft.senderAddress)
                assertEquals("Win a prize today", reportOverlay.draft.messageExcerpt)

                viewModel.deleteReport1909HistoryEntry(failedItem.reportId)
                advanceUntilIdle()
                assertEquals(1, viewModel.uiState.value.report1909History.size)
                assertEquals(
                    "VM-SPAMCO-P",
                    viewModel.uiState.value.report1909History[0]
                        .senderAddress,
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun `BlockingScreen Report History modal enforces FLAG_SECURE, shows statuses, filters, deletes, and retries`() {
        val reports = sampleReportHistoryItems()
        var filterInput = ""
        var retriedReport: Trai1909ReportItem? = null
        var deletedId: String? = null

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay = BlockingOverlayState.Report1909History,
                            report1909History = reports,
                            report1909HistoryFilterQuery = filterInput,
                        ),
                    onUpdateReport1909HistoryFilter = { filterInput = it },
                    onReReportOrRetryFromHistory = { retriedReport = it },
                    onDeleteReport1909HistoryEntry = { deletedId = it },
                )
            }
        }

        val windowFlags =
            ShadowDialog
                .getLatestDialog()
                ?.window
                ?.attributes
                ?.flags ?: 0
        assertTrue(
            "Report History modal sheet must set FLAG_SECURE",
            (windowFlags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )

        composeRule.onNodeWithTag("report_1909_history_row_rep-ack").assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_history_ref_rep-ack").assertIsDisplayed()
        composeRule
            .onNodeWithTag("report_1909_history_status_rep-ack")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Status: Acknowledged by 1909, reference ID TRAI-123456"),
                ),
            )
        composeRule.onNodeWithText("Re-report").assertIsDisplayed()

        composeRule.onNodeWithTag("report_1909_history_filter_input").performTextInput("SPAMCO")
        assertEquals("SPAMCO", filterInput)
        composeRule.onNodeWithTag("report_1909_history_delete_rep-ack").performClick()
        assertEquals("rep-ack", deletedId)

        composeRule
            .onNodeWithTag("report_1909_history_list")
            .performScrollToNode(hasTestTag("report_1909_history_row_rep-fail"))
        composeRule.onNodeWithTag("report_1909_history_row_rep-fail").assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_history_failure_rep-fail").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_history_rereport_rep-fail").performClick()
        assertEquals("rep-fail", retriedReport?.reportId)
    }

    private fun createTestViewModel(
        db: PrivateSmsDatabase,
        dispatchResultProvider: () -> Report1909DispatchResult,
    ): BlockingViewModel {
        val repository =
            BlockingRepository(
                blockRuleDao = db.blockRuleDao(),
                passbookDao = db.passbookDao(),
                singleMessageOverrideDao = db.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                database = db,
            )
        return BlockingViewModel(
            repository = repository,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> dispatchResultProvider() },
            ioDispatcher = testDispatcher,
            computeDispatcher = testDispatcher,
        )
    }

    private fun sampleReportHistoryItems(): List<Trai1909ReportItem> =
        listOf(
            Trai1909ReportItem(
                reportId = "rep-ack",
                senderAddress = "VM-SPAMCO-P",
                normalizedSender = "VM-SPAMCO-P",
                complaintExcerpt = "Promotional loan spam",
                dispatchedPayload = "Promotional loan spam, VM-SPAMCO-P",
                status = Trai1909ReportStatus.ACKNOWLEDGED,
                carrierReferenceId = "TRAI-123456",
                createdAtEpochMillis = 1_796_400_200_000L,
                updatedAtEpochMillis = 1_796_400_300_000L,
                acknowledgedAtEpochMillis = 1_796_400_300_000L,
            ),
            Trai1909ReportItem(
                reportId = "rep-fail",
                senderAddress = "+919876543210",
                normalizedSender = "+919876543210",
                complaintExcerpt = "Fake KYC alert",
                dispatchedPayload = "Fake KYC alert, +919876543210",
                status = Trai1909ReportStatus.FAILED,
                failureReason = "No SIM signal",
                createdAtEpochMillis = 1_796_400_100_000L,
                updatedAtEpochMillis = 1_796_400_100_000L,
            ),
        )

    @Test
    fun `BlockingScreen exposes one-tap Report History entry point in top bar`() {
        var opened = false
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = BlockingUiState(contentState = BlockingContentState.Empty),
                    onOpenReport1909History = { opened = true },
                )
            }
        }
        composeRule
            .onNodeWithTag("blocking_open_report_1909_history_button")
            .assertIsDisplayed()
            .performClick()
        assertTrue(opened)
    }
}
