package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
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
import com.mysmsapp.privatesms.core.database.Trai1909ReportDao
import com.mysmsapp.privatesms.core.database.Trai1909ReportEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun `confirmSendReport1909 persists QUEUED and FAILED records and supports filter and re-report`() =
        runTest(testDispatcher) {
            val db = PrivateSmsDatabase.buildInMemoryForTest(ApplicationProvider.getApplicationContext<Context>())
            try {
                var nextResult: Report1909DispatchResult = Report1909DispatchResult.Queued
                val viewModel = createTestViewModel(db) { nextResult }
                advanceUntilIdle()
                assertEquals(Report1909HistoryContentState.Empty, viewModel.uiState.value.report1909HistoryState)

                viewModel.openReport1909Dialog(senderAddress = "VM-SPAMCO-P", messageExcerpt = "Instant loan approved")
                viewModel.confirmSendReport1909()
                advanceUntilIdle()

                val afterQueuedState = viewModel.uiState.value.report1909HistoryState
                assertTrue(afterQueuedState is Report1909HistoryContentState.Populated)
                val afterQueued = (afterQueuedState as Report1909HistoryContentState.Populated).reports
                assertEquals(1, afterQueued.size)
                assertEquals(Trai1909ReportStatus.QUEUED, afterQueued[0].status)
                assertEquals("VM-SPAMCO-P", afterQueued[0].normalizedSender)
                assertEquals("Instant loan approved", afterQueued[0].complaintExcerpt)

                nextResult = Report1909DispatchResult.Failed("Default SMS role required")
                viewModel.openReport1909Dialog(senderAddress = "9876543210", messageExcerpt = "Win a prize today")
                viewModel.confirmSendReport1909()
                advanceUntilIdle()

                val allReports =
                    (viewModel.uiState.value.report1909HistoryState as Report1909HistoryContentState.Populated).reports
                val failedItem = allReports.first { it.status == Trai1909ReportStatus.FAILED }
                assertEquals(2, allReports.size)
                assertEquals("+919876543210", failedItem.normalizedSender)
                assertEquals("Default SMS role required", failedItem.failureReason)

                viewModel.updateReport1909HistoryFilter("SPAMCO")
                assertEquals(
                    1,
                    filterReport1909HistoryState(
                        viewModel.uiState.value.report1909HistoryState,
                        viewModel.uiState.value.report1909HistoryFilterQuery,
                    ).size,
                )
                viewModel.clearReport1909HistoryFilter()
                assertEquals(
                    2,
                    filterReport1909HistoryState(
                        viewModel.uiState.value.report1909HistoryState,
                        viewModel.uiState.value.report1909HistoryFilterQuery,
                    ).size,
                )

                viewModel.openReport1909History()
                assertEquals(BlockingOverlayState.Report1909History(), viewModel.uiState.value.activeOverlay)
                viewModel.reReportOrRetryFromHistory(failedItem)
                val reportOverlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909
                assertEquals("9876543210", reportOverlay.draft.senderAddress)
                assertEquals("Win a prize today", reportOverlay.draft.messageExcerpt)
            } finally {
                db.close()
            }
        }

    @Test
    fun `deleteReport1909HistoryEntry uses confirmation state and overlay-scoped banners`() =
        runTest(testDispatcher) {
            val db = PrivateSmsDatabase.buildInMemoryForTest(ApplicationProvider.getApplicationContext<Context>())
            try {
                val viewModel = createTestViewModel(db) { Report1909DispatchResult.Queued }
                advanceUntilIdle()

                viewModel.openReport1909Dialog(senderAddress = "VM-SPAMCO-P", messageExcerpt = "Loan offer")
                viewModel.confirmSendReport1909()
                advanceUntilIdle()
                val savedItem =
                    (viewModel.uiState.value.report1909HistoryState as Report1909HistoryContentState.Populated)
                        .reports
                        .single()
                viewModel.dismissStatusBanner()

                viewModel.updateReport1909HistoryFilter("SPAMCO")
                viewModel.openReport1909History()
                viewModel.requestDeleteReport1909HistoryEntry(savedItem)
                val pending = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909History
                assertEquals(savedItem.reportId, pending.pendingDeleteEntry?.reportId)

                viewModel.dismissDeleteReport1909HistoryConfirmation()
                val afterCancel = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909History
                assertNull(afterCancel.pendingDeleteEntry)
                assertEquals("SPAMCO", viewModel.uiState.value.report1909HistoryFilterQuery)
                assertEquals(
                    1,
                    (viewModel.uiState.value.report1909HistoryState as Report1909HistoryContentState.Populated).reports.size,
                )

                viewModel.requestDeleteReport1909HistoryEntry(savedItem)
                viewModel.deleteReport1909HistoryEntry(savedItem.reportId)
                advanceUntilIdle()
                assertEquals(Report1909HistoryContentState.Empty, viewModel.uiState.value.report1909HistoryState)
                assertNull(viewModel.uiState.value.statusBannerMessage)
                val afterDelete = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909History
                assertFalse(afterDelete.statusBannerIsError)
                assertEquals("1909 report history entry removed.", afterDelete.statusBannerMessage)

                viewModel.dismissReport1909HistoryStatusBanner()
                assertNull(
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909History).statusBannerMessage,
                )

                viewModel.deleteReport1909HistoryEntry("non-existent-id")
                advanceUntilIdle()
                val afterError = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909History
                assertTrue(afterError.statusBannerIsError)
                assertNull(viewModel.uiState.value.statusBannerMessage)

                viewModel.dismissReport1909History()
                assertEquals(BlockingOverlayState.None, viewModel.uiState.value.activeOverlay)
                viewModel.openReport1909History()
                assertNull(
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909History).statusBannerMessage,
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun `observeReport1909History stream error shows retryable Error state and retry recovers`() =
        runTest(testDispatcher) {
            val db = PrivateSmsDatabase.buildInMemoryForTest(ApplicationProvider.getApplicationContext<Context>())
            try {
                val fakeDao = FlakyTrai1909ReportDao(failFirstObserve = true)
                val repository =
                    BlockingRepository(
                        blockRuleDao = db.blockRuleDao(),
                        passbookDao = db.passbookDao(),
                        singleMessageOverrideDao = db.singleMessageOverrideDao(),
                        blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                        database = db,
                        trai1909ReportDao = fakeDao,
                    )
                val viewModel =
                    BlockingViewModel(
                        repository = repository,
                        report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
                        ioDispatcher = testDispatcher,
                        computeDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                assertTrue(
                    "Expected Error state on stream exception, got ${viewModel.uiState.value.report1909HistoryState}",
                    viewModel.uiState.value.report1909HistoryState is Report1909HistoryContentState.Error,
                )

                fakeDao.entries.value =
                    listOf(
                        Trai1909ReportEntity(
                            reportId = "rep-recovered",
                            senderAddress = "VM-SPAMCO-P",
                            normalizedSender = "VM-SPAMCO-P",
                            complaintExcerpt = "Recovered report",
                            dispatchedPayload = "Recovered report, VM-SPAMCO-P, 25/12/26",
                            status = Trai1909ReportStatus.ACKNOWLEDGED.name,
                            carrierReferenceId = "TRAI-999",
                            createdAtEpochMillis = 1_796_400_200_000L,
                            updatedAtEpochMillis = 1_796_400_300_000L,
                            acknowledgedAtEpochMillis = 1_796_400_300_000L,
                        ),
                    )
                viewModel.retryReport1909HistoryLoad()
                advanceUntilIdle()

                val recovered = viewModel.uiState.value.report1909HistoryState as Report1909HistoryContentState.Populated
                assertEquals(1, recovered.reports.size)
                assertEquals("rep-recovered", recovered.reports[0].reportId)
                assertEquals(2, fakeDao.observeCalls)
            } finally {
                db.close()
            }
        }

    @Test
    fun `report1909FailureMessageRes maps raw telephony reasons and unknown reasons to plain-language copy`() {
        assertEquals(
            R.string.blocking_report_1909_failure_default_sms_required,
            report1909FailureMessageRes("Default SMS role required"),
        )
        assertEquals(
            R.string.blocking_report_1909_failure_missing_details,
            report1909FailureMessageRes("Missing recipient or message text"),
        )
        assertEquals(
            R.string.blocking_report_1909_failure_inactive_sim,
            report1909FailureMessageRes("Selected SIM is no longer active"),
        )
        assertEquals(
            R.string.blocking_report_1909_failure_send_failed,
            report1909FailureMessageRes("One or more messages failed to send"),
        )
        assertEquals(
            R.string.blocking_report_1909_failure_send_failed,
            report1909FailureMessageRes("Retry dispatch failed"),
        )
        assertEquals(
            R.string.blocking_report_1909_failure_generic,
            report1909FailureMessageRes("Internal radio error 42"),
        )
        assertEquals(
            R.string.blocking_report_1909_failure_generic,
            report1909FailureMessageRes(null),
        )
    }

    @Test
    fun `BlockingScreen Report History enforces FLAG_SECURE, search label, and plain-language failure copy`() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay = BlockingOverlayState.Report1909History(),
                            report1909HistoryState =
                                Report1909HistoryContentState.Populated(sampleReportHistoryItems()),
                        ),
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

        composeRule.onNodeWithText("Search reports").assertIsDisplayed()
        composeRule.onNodeWithText("Filter by sender").assertDoesNotExist()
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

        composeRule
            .onNodeWithTag("report_1909_history_list")
            .performScrollToNode(hasTestTag("report_1909_history_row_rep-fail"))
        val expectedPlainFailure = "Set this app as your default SMS app to send 1909 reports."
        composeRule
            .onNodeWithTag("report_1909_history_failure_rep-fail")
            .assertIsDisplayed()
            .assertTextContains(expectedPlainFailure)
        composeRule.onNodeWithText("Dispatch error:", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Default SMS role required", substring = true).assertDoesNotExist()
        composeRule
            .onNodeWithTag("report_1909_history_status_rep-fail")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Status: Failed to send to 1909. $expectedPlainFailure"),
                ),
            )
    }

    @Test
    fun `BlockingScreen Report History confirms deletion, preserves query on cancel, and shows inline banner`() =
        runTest(testDispatcher) {
            val db = PrivateSmsDatabase.buildInMemoryForTest(ApplicationProvider.getApplicationContext<Context>())
            try {
                val viewModel = createPopulatedHistoryViewModel(db, sampleReportHistoryItems())
                advanceUntilIdle()
                viewModel.openReport1909History()

                setReportHistoryContent(viewModel)

                composeRule.onNodeWithTag("report_1909_history_filter_input").performTextInput("SPAMCO")
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("report_1909_history_delete_rep-ack").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("report_1909_history_confirm_delete_dialog").assertIsDisplayed()
                composeRule
                    .onNodeWithText("carrier reference ID (TRAI-123456) will be lost", substring = true)
                    .assertIsDisplayed()
                composeRule.onNodeWithText("SMS messages will not be deleted", substring = true).assertIsDisplayed()

                composeRule.onNodeWithTag("report_1909_history_confirm_delete_cancel").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("report_1909_history_confirm_delete_dialog").assertDoesNotExist()
                composeRule.onNodeWithTag("report_1909_history_row_rep-ack").assertIsDisplayed()
                assertEquals("SPAMCO", viewModel.uiState.value.report1909HistoryFilterQuery)

                composeRule.onNodeWithTag("report_1909_history_delete_rep-ack").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("report_1909_history_confirm_delete_confirm").performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("report_1909_history_row_rep-ack").assertDoesNotExist()
                composeRule.onNodeWithTag("report_1909_history_status_banner").assertIsDisplayed()
                composeRule.onNodeWithTag("report_1909_history_status_banner_dismiss").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("report_1909_history_status_banner").assertDoesNotExist()
            } finally {
                db.close()
            }
        }

    private fun createPopulatedHistoryViewModel(
        db: PrivateSmsDatabase,
        reports: List<Trai1909ReportItem>,
    ): BlockingViewModel {
        val fakeDao =
            FlakyTrai1909ReportDao(failFirstObserve = false).apply {
                entries.value =
                    reports.map { item ->
                        Trai1909ReportEntity(
                            reportId = item.reportId,
                            senderAddress = item.senderAddress,
                            normalizedSender = item.normalizedSender,
                            complaintExcerpt = item.complaintExcerpt,
                            dispatchedPayload = item.dispatchedPayload,
                            status = item.status.name,
                            failureReason = item.failureReason,
                            carrierReferenceId = item.carrierReferenceId,
                            createdAtEpochMillis = item.createdAtEpochMillis,
                            updatedAtEpochMillis = item.updatedAtEpochMillis,
                            acknowledgedAtEpochMillis = item.acknowledgedAtEpochMillis,
                        )
                    }
            }
        val repository =
            BlockingRepository(
                blockRuleDao = db.blockRuleDao(),
                passbookDao = db.passbookDao(),
                singleMessageOverrideDao = db.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                database = db,
                trai1909ReportDao = fakeDao,
            )
        return BlockingViewModel(
            repository = repository,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = testDispatcher,
            computeDispatcher = testDispatcher,
        )
    }

    private fun setReportHistoryContent(viewModel: BlockingViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsState()
                BlockingScreen(
                    state = state,
                    onDismissReport1909History = viewModel::dismissReport1909History,
                    onRetryReport1909HistoryLoad = viewModel::retryReport1909HistoryLoad,
                    onUpdateReport1909HistoryFilter = viewModel::updateReport1909HistoryFilter,
                    onClearReport1909HistoryFilter = viewModel::clearReport1909HistoryFilter,
                    onReReportOrRetryFromHistory = viewModel::reReportOrRetryFromHistory,
                    onRequestDeleteReport1909HistoryEntry = viewModel::requestDeleteReport1909HistoryEntry,
                    onDismissDeleteReport1909HistoryEntry = viewModel::dismissDeleteReport1909HistoryConfirmation,
                    onDeleteReport1909HistoryEntry = viewModel::deleteReport1909HistoryEntry,
                    onDismissReport1909HistoryStatusBanner = viewModel::dismissReport1909HistoryStatusBanner,
                )
            }
        }
    }

    @Test
    fun `BlockingScreen Report History modal renders error state with Retry button instead of empty state`() {
        var retried = false
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay = BlockingOverlayState.Report1909History(),
                            report1909HistoryState =
                                Report1909HistoryContentState.Error(
                                    message = "Could not load your 1909 report history. Tap Retry to try again.",
                                    messageRes =
                                        BlockingTextResource.Plain(R.string.blocking_error_load_report_1909_history),
                                ),
                        ),
                    onRetryReport1909HistoryLoad = { retried = true },
                )
            }
        }

        composeRule.onNodeWithTag("report_1909_history_error_state").assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_history_empty_state").assertDoesNotExist()
        composeRule.onNodeWithText("No 1909 reports yet").assertDoesNotExist()
        composeRule
            .onNodeWithTag("report_1909_history_retry_button")
            .assertIsDisplayed()
            .performClick()
        assertTrue(retried)
    }

    @Test
    fun `BlockingScreen moves 1909 Report History into overflow menu to keep top bar to three icon buttons`() {
        var opened = false
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = BlockingUiState(contentState = BlockingContentState.Empty),
                    onOpenReport1909History = { opened = true },
                )
            }
        }

        composeRule.onNodeWithTag("blocking_back_button").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_open_report_1909_button").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_more_options_button").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_open_report_1909_history_button").assertDoesNotExist()

        composeRule.onNodeWithTag("blocking_more_options_button").performClick()
        composeRule
            .onNodeWithTag("blocking_open_report_1909_history_menu_item")
            .assertIsDisplayed()
            .performClick()
        assertTrue(opened)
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
                failureReason = "Default SMS role required",
                createdAtEpochMillis = 1_796_400_100_000L,
                updatedAtEpochMillis = 1_796_400_100_000L,
            ),
        )

    private class FlakyTrai1909ReportDao(
        private var failFirstObserve: Boolean,
    ) : Trai1909ReportDao {
        val entries = MutableStateFlow<List<Trai1909ReportEntity>>(emptyList())
        var observeCalls: Int = 0
            private set

        override fun observeAll(): Flow<List<Trai1909ReportEntity>> {
            observeCalls++
            if (failFirstObserve && observeCalls == 1) {
                return flow { error("Simulated Room stream failure") }
            }
            return entries
        }

        override suspend fun getAll(): List<Trai1909ReportEntity> = entries.value

        override suspend fun getById(reportId: String): Trai1909ReportEntity? = entries.value.firstOrNull { it.reportId == reportId }

        override suspend fun getRecentQueued(
            sinceEpochMillis: Long,
            limit: Int,
        ): List<Trai1909ReportEntity> =
            entries.value
                .filter { it.status == Trai1909ReportStatus.QUEUED.name && it.createdAtEpochMillis >= sinceEpochMillis }
                .take(limit)

        override suspend fun upsert(entity: Trai1909ReportEntity) {
            entries.value =
                (listOf(entity) + entries.value.filterNot { it.reportId == entity.reportId })
                    .sortedWith(compareByDescending<Trai1909ReportEntity> { it.createdAtEpochMillis }.thenByDescending { it.reportId })
        }

        override suspend fun upsertAll(entities: List<Trai1909ReportEntity>) {
            entities.forEach { upsert(it) }
        }

        override suspend fun markAcknowledged(
            reportId: String,
            carrierReferenceId: String?,
            acknowledgedAtEpochMillis: Long,
        ): Int = 0

        override suspend fun markFailed(
            reportId: String,
            failureReason: String,
            updatedAtEpochMillis: Long,
        ): Int = 0

        override suspend fun deleteById(reportId: String): Int {
            val previous = entries.value
            val updated = previous.filterNot { it.reportId == reportId }
            entries.value = updated
            return previous.size - updated.size
        }

        override suspend fun deleteAll(): Int {
            val count = entries.value.size
            entries.value = emptyList()
            return count
        }
    }
}
