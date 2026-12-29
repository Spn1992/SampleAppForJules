package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1053PassbookRecurringSkipUndoStoreAndViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()

    private fun istMillis(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        ZonedDateTime
            .of(year, month, day, 12, 0, 0, 0, PassbookManualRecurringScheduleEngine.INDIA_ZONE)
            .toInstant()
            .toEpochMilli()

    private fun sampleTemplate(
        id: String = "mrt_rent",
        merchantName: String = "House Rent",
        startDate: LocalDate = LocalDate.of(2026, 3, 1),
        endDate: LocalDate? = LocalDate.of(2026, 12, 1),
        remainingCount: Int? = 1,
    ): ManualRecurringTemplate =
        ManualRecurringTemplate(
            id = id,
            direction = TransactionDirection.DEBIT,
            merchantName = merchantName,
            amountPaise = 1_500_000L,
            cadence = PassbookRecurringCadence.MONTHLY,
            startDate = startDate,
            endDate = endDate,
            remainingCount = remainingCount,
            postingMode = PassbookManualRecurringPostingMode.CONFIRM_ON_DUE,
        )

    @Test
    fun inMemoryStore_unskipOccurrenceRestoresRemainingCountAndRecomputesLastProcessedDueDate() {
        val store = InMemoryPassbookManualRecurringStore()
        val template = sampleTemplate(remainingCount = 1)
        store.upsertTemplate(template)

        val dueDate = LocalDate.of(2026, 3, 1)
        store.recordOccurrenceProcessed(
            ProcessedManualRecurringEntry(
                templateId = template.id,
                dueDate = dueDate,
                status = PassbookManualRecurringOccurrenceStatus.SKIPPED,
            ),
        )
        val afterSkip = store.templates.value.single()
        assertEquals(0, afterSkip.remainingCount)
        assertEquals(dueDate, afterSkip.lastProcessedDueDate)
        assertFalse(afterSkip.isActive)

        assertTrue(store.unskipOccurrence(template.id, dueDate))

        assertTrue(store.occurrences.value.isEmpty())
        val afterUndo = store.templates.value.single()
        assertEquals(1, afterUndo.remainingCount)
        assertNull(afterUndo.lastProcessedDueDate)
        assertTrue(afterUndo.isActive)
    }

    @Test
    fun inMemoryStore_unskipMiddleOccurrenceRecomputesContiguousFrontierWithoutTouchingLaterPosted() {
        val store = InMemoryPassbookManualRecurringStore()
        val template = sampleTemplate(startDate = LocalDate.of(2026, 1, 1), remainingCount = 5)
        store.upsertTemplate(template)

        val jan = LocalDate.of(2026, 1, 1)
        val feb = LocalDate.of(2026, 2, 1)
        val mar = LocalDate.of(2026, 3, 1)
        store.recordOccurrenceProcessed(
            ProcessedManualRecurringEntry(template.id, jan, PassbookManualRecurringOccurrenceStatus.POSTED, "cash_1"),
        )
        store.recordOccurrenceProcessed(
            ProcessedManualRecurringEntry(template.id, feb, PassbookManualRecurringOccurrenceStatus.SKIPPED),
        )
        store.recordOccurrenceProcessed(
            ProcessedManualRecurringEntry(template.id, mar, PassbookManualRecurringOccurrenceStatus.POSTED, "cash_3"),
        )
        assertEquals(
            mar,
            store.templates.value
                .single()
                .lastProcessedDueDate,
        )
        assertEquals(
            2,
            store.templates.value
                .single()
                .remainingCount,
        )

        assertTrue(store.unskipOccurrence(template.id, feb))

        val restored = store.templates.value.single()
        assertEquals(jan, restored.lastProcessedDueDate)
        assertEquals(3, restored.remainingCount)
        assertNull(store.occurrences.value[PassbookManualRecurringScheduleEngine.occurrenceKey(template.id, feb)])
        assertNotNull(store.occurrences.value[PassbookManualRecurringScheduleEngine.occurrenceKey(template.id, mar)])
    }

    @Test
    fun inMemoryStore_unskipIgnoresPostedAndMissingOccurrencesAndIsIdempotent() {
        val store = InMemoryPassbookManualRecurringStore()
        val template = sampleTemplate(remainingCount = 3)
        store.upsertTemplate(template)

        val mar = LocalDate.of(2026, 3, 1)
        val apr = LocalDate.of(2026, 4, 1)
        store.recordOccurrenceProcessed(
            ProcessedManualRecurringEntry(template.id, mar, PassbookManualRecurringOccurrenceStatus.POSTED, "cash_mar"),
        )
        store.recordOccurrenceProcessed(
            ProcessedManualRecurringEntry(template.id, apr, PassbookManualRecurringOccurrenceStatus.SKIPPED),
        )

        assertFalse(store.unskipOccurrence(template.id, mar))
        assertFalse(store.unskipOccurrence(template.id, LocalDate.of(2026, 5, 1)))
        assertTrue(store.unskipOccurrence(template.id, apr))
        assertFalse(store.unskipOccurrence(template.id, apr))

        val finalTemplate = store.templates.value.single()
        assertEquals(2, finalTemplate.remainingCount)
        assertEquals(mar, finalTemplate.lastProcessedDueDate)
    }

    @Test
    fun inMemoryStore_sanitizeManualRecurringTemplateRemainsDefensiveForLegacyCorruptedEndDate() {
        val store = InMemoryPassbookManualRecurringStore()
        val corrupted =
            sampleTemplate(
                startDate = LocalDate.of(2026, 3, 15),
                endDate = LocalDate.of(2026, 3, 10),
                remainingCount = null,
            )
        store.upsertTemplate(corrupted)
        assertNull(
            store.templates.value
                .single()
                .endDate,
        )

        val valid =
            sampleTemplate(
                id = "mrt_valid",
                startDate = LocalDate.of(2026, 3, 15),
                endDate = LocalDate.of(2026, 6, 15),
                remainingCount = null,
            )
        store.upsertTemplate(valid)
        assertEquals(
            LocalDate.of(2026, 6, 15),
            store.templates.value
                .first { it.id == "mrt_valid" }
                .endDate,
        )
    }

    @Test
    fun roomStore_unskipOccurrenceAtomicallyPersistsDeleteAndRestoredTemplate() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookManualRecurringTemplateDao()
                val store = RoomPassbookManualRecurringStore(dao = dao, ioDispatcher = testDispatcher)
                val template = sampleTemplate(remainingCount = 2)
                val dueDate = LocalDate.of(2026, 3, 1)

                store.upsertTemplate(template)
                store.recordOccurrenceProcessed(
                    ProcessedManualRecurringEntry(
                        templateId = template.id,
                        dueDate = dueDate,
                        status = PassbookManualRecurringOccurrenceStatus.SKIPPED,
                    ),
                )
                store.awaitPendingWrites()
                assertEquals(1, dao.getAllOccurrencesSnapshot().size)
                assertEquals(1, dao.getAllTemplatesSnapshot().single().remainingCount)

                assertTrue(store.unskipOccurrence(template.id, dueDate))
                store.awaitPendingWrites()

                assertTrue(dao.getAllOccurrencesSnapshot().isEmpty())
                val persisted = dao.getAllTemplatesSnapshot().single()
                assertEquals(2, persisted.remainingCount)
                assertNull(persisted.lastProcessedDueDateIso)
            } finally {
                db.close()
            }
        }

    @Test
    fun viewModel_skipAndUndoRestoresDueOccurrenceRemainingCountAndLastProcessedDate() {
        val store = InMemoryPassbookManualRecurringStore()
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = istMillis(2026, 3, 15),
                defaultDispatcher = testDispatcher,
                ioDispatcher = testDispatcher,
                localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                manualRecurringStore = store,
            )
        val template = sampleTemplate(remainingCount = 1)
        vm.saveManualRecurringTemplate(template)

        val due =
            vm.uiState.value.dueManualRecurringOccurrences
                .single()
        vm.skipDueManualRecurringOccurrence(due)

        assertTrue(
            vm.uiState.value.dueManualRecurringOccurrences
                .isEmpty(),
        )
        assertEquals(
            0,
            store.templates.value
                .single()
                .remainingCount,
        )
        assertEquals(
            due.dueDate,
            store.templates.value
                .single()
                .lastProcessedDueDate,
        )

        vm.undoSkipDueManualRecurringOccurrence(due)

        assertEquals(1, vm.uiState.value.dueManualRecurringOccurrences.size)
        assertEquals(
            due.occurrenceKey,
            vm.uiState.value.dueManualRecurringOccurrences
                .single()
                .occurrenceKey,
        )
        assertEquals(
            1,
            store.templates.value
                .single()
                .remainingCount,
        )
        assertNull(
            store.templates.value
                .single()
                .lastProcessedDueDate,
        )
    }

    @Test
    fun viewModel_undoSkipIsNoOpWhenFinanceIsLocked() {
        val store = InMemoryPassbookManualRecurringStore()
        val authSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = istMillis(2026, 3, 15),
                financeAuthSessionManager = authSessionManager,
                defaultDispatcher = testDispatcher,
                ioDispatcher = testDispatcher,
                localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                manualRecurringStore = store,
            )
        val template = sampleTemplate(remainingCount = 2)
        vm.saveManualRecurringTemplate(template)

        val due =
            vm.uiState.value.dueManualRecurringOccurrences
                .single()
        vm.skipDueManualRecurringOccurrence(due)
        assertEquals(
            1,
            store.templates.value
                .single()
                .remainingCount,
        )

        vm.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        vm.undoSkipDueManualRecurringOccurrence(due)

        assertEquals(1, store.occurrences.value.size)
        assertEquals(
            1,
            store.templates.value
                .single()
                .remainingCount,
        )
        assertTrue(
            vm.uiState.value.dueManualRecurringOccurrences
                .isEmpty(),
        )
    }
}
