package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class PassbookManualRecurringOutOfOrderTest {
    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun istMillis(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        ZonedDateTime
            .of(year, month, day, 10, 0, 0, 0, PassbookManualRecurringScheduleEngine.INDIA_ZONE)
            .toInstant()
            .toEpochMilli()

    @Suppress("LongParameterList")
    private fun sampleTemplate(
        id: String = "mrt_rent",
        merchantName: String = "House Rent",
        amountPaise: Long = 1_500_000L,
        cadence: PassbookRecurringCadence = PassbookRecurringCadence.MONTHLY,
        startDate: LocalDate = LocalDate.of(2026, 1, 5),
        remainingCount: Int? = null,
        lastProcessedDueDate: LocalDate? = null,
    ): ManualRecurringTemplate =
        ManualRecurringTemplate(
            id = id,
            direction = TransactionDirection.DEBIT,
            merchantName = merchantName,
            amountPaise = amountPaise,
            cadence = cadence,
            startDate = startDate,
            remainingCount = remainingCount,
            postingMode = PassbookManualRecurringPostingMode.CONFIRM_ON_DUE,
            lifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
            note = "Monthly schedule",
            tags = listOf("fixed"),
            lastProcessedDueDate = lastProcessedDueDate,
        )

    private fun createViewModel(
        referenceTimeMillis: Long,
        localMetadataStore: InMemoryPassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
        manualRecurringStore: InMemoryPassbookManualRecurringStore = InMemoryPassbookManualRecurringStore(),
    ): PassbookViewModel =
        PassbookViewModel(
            initialReferenceTimeMillis = referenceTimeMillis,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            localMetadataStore = localMetadataStore,
            manualRecurringStore = manualRecurringStore,
        )

    @Test
    fun viewModel_outOfOrderConfirmAndSkipPreserveEarlierOverdueOccurrences() {
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val manualRecurringStore = InMemoryPassbookManualRecurringStore()
        val vm = createViewModel(istMillis(2026, 3, 10), localMetadataStore, manualRecurringStore)

        vm.saveManualRecurringTemplate(sampleTemplate(id = "mrt_rent", remainingCount = 5))

        val janDate = LocalDate.of(2026, 1, 5)
        val febDate = LocalDate.of(2026, 2, 5)
        val marDate = LocalDate.of(2026, 3, 5)
        assertEquals(
            listOf(janDate, febDate, marDate),
            vm.uiState.value.dueManualRecurringOccurrences
                .map { it.dueDate },
        )

        val febDue =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.dueDate == febDate }
        vm.confirmDueManualRecurringOccurrence(febDue)

        assertEquals(
            listOf(janDate, marDate),
            vm.uiState.value.dueManualRecurringOccurrences
                .map { it.dueDate },
        )
        assertEquals(setOf("mrt_rent:2026-02-05"), manualRecurringStore.occurrences.value.keys)
        val afterFeb = manualRecurringStore.templates.value.first { it.id == "mrt_rent" }
        assertNull(afterFeb.lastProcessedDueDate)
        assertEquals(4, afterFeb.remainingCount)

        val marDue =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.dueDate == marDate }
        vm.skipDueManualRecurringOccurrence(marDue)

        assertEquals(
            listOf(janDate),
            vm.uiState.value.dueManualRecurringOccurrences
                .map { it.dueDate },
        )
        assertEquals(
            PassbookManualRecurringOccurrenceStatus.SKIPPED,
            manualRecurringStore.occurrences.value["mrt_rent:2026-03-05"]?.status,
        )
        val afterMar = manualRecurringStore.templates.value.first { it.id == "mrt_rent" }
        assertNull(afterMar.lastProcessedDueDate)
        assertEquals(3, afterMar.remainingCount)
    }

    @Test
    fun viewModel_outOfOrderEditAndLogClosesGapAndAdvancesContiguousFrontier() {
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val manualRecurringStore = InMemoryPassbookManualRecurringStore()
        val vm = createViewModel(istMillis(2026, 3, 10), localMetadataStore, manualRecurringStore)

        vm.saveManualRecurringTemplate(sampleTemplate(id = "mrt_rent", remainingCount = 5))
        val janDate = LocalDate.of(2026, 1, 5)
        val febDate = LocalDate.of(2026, 2, 5)
        val marDate = LocalDate.of(2026, 3, 5)

        val febDue =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.dueDate == febDate }
        val marDue =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.dueDate == marDate }
        vm.confirmDueManualRecurringOccurrence(febDue)
        vm.skipDueManualRecurringOccurrence(marDue)

        val janDue =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.dueDate == janDate }
        val editedJanExpense =
            PassbookManualRecurringScheduleEngine
                .buildManualCashExpenseForOccurrence(janDue.template, janDate)
                .copy(amountPaise = 1_550_000L, note = "Paid with late fee")
        vm.confirmEditedDueManualRecurringOccurrence(janDue, editedJanExpense, janDue.template.categoryKey)

        assertTrue(
            vm.uiState.value.dueManualRecurringOccurrences
                .isEmpty(),
        )
        assertEquals(
            setOf("mrt_rent:2026-01-05", "mrt_rent:2026-02-05", "mrt_rent:2026-03-05"),
            manualRecurringStore.occurrences.value.keys,
        )
        val afterAll = manualRecurringStore.templates.value.first { it.id == "mrt_rent" }
        assertEquals(marDate, afterAll.lastProcessedDueDate)
        assertEquals(2, afterAll.remainingCount)
        assertEquals(2, localMetadataStore.manualCashExpenses.value.size)
    }

    @Test
    fun store_advancesLastProcessedDueDateContiguouslyOnlyWhenGapsClose() {
        val store =
            InMemoryPassbookManualRecurringStore(
                initialTemplates = listOf(sampleTemplate(id = "mrt_bill")),
            )

        fun recordPosted(dueDate: LocalDate) {
            store.recordOccurrenceProcessed(
                ProcessedManualRecurringEntry(
                    templateId = "mrt_bill",
                    dueDate = dueDate,
                    status = PassbookManualRecurringOccurrenceStatus.POSTED,
                ),
            )
        }

        recordPosted(LocalDate.of(2026, 1, 5))
        assertEquals(
            LocalDate.of(2026, 1, 5),
            store.templates.value
                .first()
                .lastProcessedDueDate,
        )

        // Processing March before February must not advance the contiguous frontier past January.
        recordPosted(LocalDate.of(2026, 3, 5))
        assertEquals(
            LocalDate.of(2026, 1, 5),
            store.templates.value
                .first()
                .lastProcessedDueDate,
        )
        assertEquals(
            listOf(LocalDate.of(2026, 2, 5), LocalDate.of(2026, 4, 5)),
            PassbookManualRecurringScheduleEngine.generateDueDatesUpTo(
                template = store.templates.value.first(),
                processedKeys = store.occurrences.value.keys,
                upToDate = LocalDate.of(2026, 4, 10),
            ),
        )

        // Closing the February gap advances the frontier contiguously through March.
        recordPosted(LocalDate.of(2026, 2, 5))
        assertEquals(
            LocalDate.of(2026, 3, 5),
            store.templates.value
                .first()
                .lastProcessedDueDate,
        )
        assertEquals(
            listOf(LocalDate.of(2026, 4, 5)),
            PassbookManualRecurringScheduleEngine.generateDueDatesUpTo(
                template = store.templates.value.first(),
                processedKeys = store.occurrences.value.keys,
                upToDate = LocalDate.of(2026, 4, 10),
            ),
        )
    }

    @Test
    fun legacyWatermarkOnlyTemplate_doesNotResurfaceHistoricalDatesBeforeOrAfterNewActions() {
        val legacyTemplate =
            sampleTemplate(
                id = "mrt_legacy",
                startDate = LocalDate.of(2026, 1, 5),
                lastProcessedDueDate = LocalDate.of(2026, 2, 5),
            )
        val manualRecurringStore =
            InMemoryPassbookManualRecurringStore(
                initialTemplates = listOf(legacyTemplate),
                initialOccurrences = emptyMap(),
            )
        val vm = createViewModel(istMillis(2026, 4, 10), manualRecurringStore = manualRecurringStore)

        val marDate = LocalDate.of(2026, 3, 5)
        val aprDate = LocalDate.of(2026, 4, 5)
        assertEquals(
            listOf(marDate, aprDate),
            vm.uiState.value.dueManualRecurringOccurrences
                .map { it.dueDate },
        )

        val aprDue =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.dueDate == aprDate }
        vm.confirmDueManualRecurringOccurrence(aprDue)
        assertEquals(
            listOf(marDate),
            vm.uiState.value.dueManualRecurringOccurrences
                .map { it.dueDate },
        )

        val marDue =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.dueDate == marDate }
        vm.confirmDueManualRecurringOccurrence(marDue)
        assertTrue(
            vm.uiState.value.dueManualRecurringOccurrences
                .isEmpty(),
        )
    }

    @Test
    fun scheduleEngine_backdatedStartDateSurfacesEarlierUncoveredDates() {
        val directBackdated =
            sampleTemplate(
                id = "mrt_direct",
                startDate = LocalDate.of(2026, 1, 5),
                lastProcessedDueDate = LocalDate.of(2026, 2, 5),
            )
        assertEquals(
            listOf(LocalDate.of(2026, 1, 5), LocalDate.of(2026, 3, 5)),
            PassbookManualRecurringScheduleEngine.generateDueDatesUpTo(
                template = directBackdated,
                processedKeys = setOf("mrt_direct:2026-02-05"),
                upToDate = LocalDate.of(2026, 3, 10),
            ),
        )
    }

    @Test
    fun viewModel_backdatedStartDateSurfacesEarlierDueDatesAndAdvancesFrontier() {
        val manualRecurringStore = InMemoryPassbookManualRecurringStore()
        val vm = createViewModel(istMillis(2026, 3, 10), manualRecurringStore = manualRecurringStore)

        vm.saveManualRecurringTemplate(
            sampleTemplate(id = "mrt_backdate", startDate = LocalDate.of(2026, 2, 5)),
        )
        val febDue =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.dueDate == LocalDate.of(2026, 2, 5) }
        vm.confirmDueManualRecurringOccurrence(febDue)
        assertEquals(
            LocalDate.of(2026, 2, 5),
            manualRecurringStore.templates.value
                .first { it.id == "mrt_backdate" }
                .lastProcessedDueDate,
        )

        val saved = manualRecurringStore.templates.value.first { it.id == "mrt_backdate" }
        vm.saveManualRecurringTemplate(saved.copy(startDate = LocalDate.of(2026, 1, 5)))

        assertEquals(
            listOf(LocalDate.of(2026, 1, 5), LocalDate.of(2026, 3, 5)),
            vm.uiState.value.dueManualRecurringOccurrences
                .map { it.dueDate },
        )
        assertNull(
            manualRecurringStore.templates.value
                .first { it.id == "mrt_backdate" }
                .lastProcessedDueDate,
        )

        val janDue =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.dueDate == LocalDate.of(2026, 1, 5) }
        vm.confirmDueManualRecurringOccurrence(janDue)
        assertEquals(
            LocalDate.of(2026, 2, 5),
            manualRecurringStore.templates.value
                .first { it.id == "mrt_backdate" }
                .lastProcessedDueDate,
        )
        assertEquals(
            listOf(LocalDate.of(2026, 3, 5)),
            vm.uiState.value.dueManualRecurringOccurrences
                .map { it.dueDate },
        )
    }

    @Test
    fun remainingCount_decrementsOncePerOccurrenceRegardlessOfOrderAndIgnoresDuplicates() {
        val manualRecurringStore = InMemoryPassbookManualRecurringStore()
        val vm = createViewModel(istMillis(2026, 3, 10), manualRecurringStore = manualRecurringStore)

        vm.saveManualRecurringTemplate(
            sampleTemplate(
                id = "mrt_emi",
                merchantName = "Bike EMI",
                startDate = LocalDate.of(2026, 1, 5),
                remainingCount = 2,
            ),
        )

        val janDate = LocalDate.of(2026, 1, 5)
        val febDate = LocalDate.of(2026, 2, 5)
        assertEquals(
            listOf(janDate, febDate),
            vm.uiState.value.dueManualRecurringOccurrences
                .map { it.dueDate },
        )

        val febDue =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.dueDate == febDate }
        vm.confirmDueManualRecurringOccurrence(febDue)
        vm.confirmDueManualRecurringOccurrence(febDue)

        val afterFeb = manualRecurringStore.templates.value.first { it.id == "mrt_emi" }
        assertEquals(1, afterFeb.remainingCount)
        assertTrue(afterFeb.isActive)
        assertEquals(
            listOf(janDate),
            vm.uiState.value.dueManualRecurringOccurrences
                .map { it.dueDate },
        )

        val janDue =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.dueDate == janDate }
        vm.confirmDueManualRecurringOccurrence(janDue)

        val afterJan = manualRecurringStore.templates.value.first { it.id == "mrt_emi" }
        assertEquals(0, afterJan.remainingCount)
        assertFalse(afterJan.isActive)
        assertEquals(febDate, afterJan.lastProcessedDueDate)
        assertTrue(
            vm.uiState.value.dueManualRecurringOccurrences
                .isEmpty(),
        )
    }
}
