package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AllMessagesTrashBatchTest {
    private val sampleRecords =
        listOf(
            PassbookSmsRecord(
                smsId = "sms-1",
                senderAddress = "AX-HDFCBK-S",
                body = "Statement ready",
                timestampEpochMillis = 1_764_920_050_000L,
                category = "Transactions",
            ),
            PassbookSmsRecord(
                smsId = "sms-2",
                senderAddress = "VM-SPAM-P",
                body = "Win a prize",
                timestampEpochMillis = 1_764_920_020_000L,
                category = "Spam",
            ),
        )

    @Test
    fun fullSuccess_refreshesInbox_clearsStatus_showsUndo_andReturnsAllMovedIds() =
        runTest {
            var refreshCount = 0
            var clearedStatusCount = 0
            val shownErrors = mutableListOf<String>()
            val undoMetaBatches = mutableListOf<List<Long>>()

            val result =
                movePassbookRecordsToTrashBatch(
                    records = sampleRecords,
                    moveMessagesToTrashBatch = { mapOf("sms-1" to listOf(101L), "sms-2" to listOf(102L)) },
                    refreshInbox = { refreshCount += 1 },
                    onShowUndoSnackbar = { undoMetaBatches += it },
                    onClearStatus = { clearedStatusCount += 1 },
                    onShowErrorStatus = { shownErrors += it },
                    totalFailureMessage = "Could not move conversations to Recycle Bin.",
                    partialFailureMessage = { "$it messages could not be moved to Recycle Bin." },
                )

            assertEquals(setOf("sms-1", "sms-2"), result.movedSmsIds)
            assertEquals(emptySet<String>(), result.failedSmsIds)
            assertNull(result.errorMessage)
            assertEquals(1, refreshCount)
            assertEquals(1, clearedStatusCount)
            assertEquals(emptyList<String>(), shownErrors)
            assertEquals(listOf(listOf(101L, 102L)), undoMetaBatches)
        }

    @Test
    fun partialSuccess_refreshesInbox_showsUndoAndError_andReportsUnmovedIds() =
        runTest {
            var refreshCount = 0
            var clearedStatusCount = 0
            val shownErrors = mutableListOf<String>()
            val undoMetaBatches = mutableListOf<List<Long>>()

            val result =
                movePassbookRecordsToTrashBatch(
                    records = sampleRecords,
                    moveMessagesToTrashBatch = { mapOf("sms-1" to listOf(101L)) },
                    refreshInbox = { refreshCount += 1 },
                    onShowUndoSnackbar = { undoMetaBatches += it },
                    onClearStatus = { clearedStatusCount += 1 },
                    onShowErrorStatus = { shownErrors += it },
                    totalFailureMessage = "Could not move conversations to Recycle Bin.",
                    partialFailureMessage = { "$it message could not be moved to Recycle Bin." },
                )

            assertEquals(setOf("sms-1"), result.movedSmsIds)
            assertEquals(setOf("sms-2"), result.failedSmsIds)
            assertEquals("1 message could not be moved to Recycle Bin.", result.errorMessage)
            assertEquals(1, refreshCount)
            assertEquals(0, clearedStatusCount)
            assertEquals(listOf("1 message could not be moved to Recycle Bin."), shownErrors)
            assertEquals(listOf(listOf(101L)), undoMetaBatches)
        }

    @Test
    fun zeroRowFailure_skipsRefreshAndUndo_showsError_andReturnsAllFailedIds() =
        runTest {
            var refreshCount = 0
            val shownErrors = mutableListOf<String>()
            val undoMetaBatches = mutableListOf<List<Long>>()

            val result =
                movePassbookRecordsToTrashBatch(
                    records = sampleRecords,
                    moveMessagesToTrashBatch = { emptyMap() },
                    refreshInbox = { refreshCount += 1 },
                    onShowUndoSnackbar = { undoMetaBatches += it },
                    onClearStatus = {},
                    onShowErrorStatus = { shownErrors += it },
                    totalFailureMessage = "Could not move conversations to Recycle Bin.",
                    partialFailureMessage = { "$it failed" },
                )

            assertEquals(emptySet<String>(), result.movedSmsIds)
            assertEquals(setOf("sms-1", "sms-2"), result.failedSmsIds)
            assertEquals("Could not move conversations to Recycle Bin.", result.errorMessage)
            assertEquals(0, refreshCount)
            assertEquals(emptyList<List<Long>>(), undoMetaBatches)
            assertEquals(listOf("Could not move conversations to Recycle Bin."), shownErrors)
        }

    @Test
    fun exceptionFailure_skipsRefreshAndUndo_showsError_andReturnsAllFailedIds() =
        runTest {
            var refreshCount = 0
            val shownErrors = mutableListOf<String>()
            val undoMetaBatches = mutableListOf<List<Long>>()

            val result =
                movePassbookRecordsToTrashBatch(
                    records = sampleRecords,
                    moveMessagesToTrashBatch = { throw IllegalStateException("database error") },
                    refreshInbox = { refreshCount += 1 },
                    onShowUndoSnackbar = { undoMetaBatches += it },
                    onClearStatus = {},
                    onShowErrorStatus = { shownErrors += it },
                    totalFailureMessage = "Could not move conversations to Recycle Bin.",
                    partialFailureMessage = { "$it failed" },
                )

            assertEquals(emptySet<String>(), result.movedSmsIds)
            assertEquals(setOf("sms-1", "sms-2"), result.failedSmsIds)
            assertEquals("Could not move conversations to Recycle Bin.", result.errorMessage)
            assertEquals(0, refreshCount)
            assertEquals(emptyList<List<Long>>(), undoMetaBatches)
            assertEquals(listOf("Could not move conversations to Recycle Bin."), shownErrors)
        }
}
