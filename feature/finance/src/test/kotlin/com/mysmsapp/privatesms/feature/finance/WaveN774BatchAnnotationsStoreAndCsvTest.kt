package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN774BatchAnnotationsStoreAndCsvTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private val clock = AtomicLong(1_700_000_000_000L)
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    @Test
    fun inMemoryAndRoomStores_normalizeSkipBlanksRemoveEmptyAndSyncManualCash() =
        runBlocking {
            val inMemory = InMemoryPassbookLocalMetadataStore(clockMillis = clock::get)
            val room =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMillis = clock::get,
                    legacyPrefsName = "n774_norm_${System.nanoTime()}",
                )
            room.awaitPendingWrites()
            listOf(inMemory, room).forEach { store ->
                verifyBatchAnnotationNormalizationAndManualCashSync(store)
            }
        }

    @Test
    fun roomStore_replaysBatchSetAndClearBeforeHydration_andSkipsNoOpWrites() =
        runBlocking {
            val delegateDao = database.appMetadataDao()
            val seeded =
                PersistedPassbookLocalMetadata.EMPTY.copy(
                    annotations =
                        mapOf(
                            "seeded-keep" to TransactionAnnotation("seeded-keep", note = "Keep me", updatedAtEpochMillis = 10L),
                            "seeded-clear" to TransactionAnnotation("seeded-clear", note = "Clear me", updatedAtEpochMillis = 10L),
                        ),
                )
            PassbookLocalMetadataCodec.writeDomains(
                appMetadataDao = delegateDao,
                snapshot = seeded,
                domains = setOf(PassbookMetadataDomain.ANNOTATIONS),
                nowMillis = 10L,
            )

            val readGate = CompletableDeferred<Unit>()
            val upsertCalls = AtomicInteger(0)
            val gatedDao = GatedCountingMetadataDao(delegateDao, readGate, upsertCalls)
            val store =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = gatedDao,
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMillis = clock::get,
                    legacyPrefsName = "n774_cold_${System.nanoTime()}",
                )

            // Queue batch set + batch clear before hydration completes.
            store.setAnnotations(
                mapOf("cold-1" to TransactionAnnotation("cold-1", note = "Cold note", tags = listOf("cold"))),
            )
            store.clearAnnotations(listOf("seeded-clear"))

            readGate.complete(Unit)
            store.awaitPendingWrites()

            assertEquals("Keep me", store.annotations.value["seeded-keep"]?.note)
            assertEquals("Cold note", store.annotations.value["cold-1"]?.note)
            assertNull(store.annotations.value["seeded-clear"])

            // Verify no-op batches produce zero StateFlow emissions and zero DB writes.
            val emissions = ArrayList<Map<String, TransactionAnnotation>>()
            val collector = launch(Dispatchers.Unconfined) { store.annotations.collect { emissions.add(it) } }
            try {
                emissions.clear()
                upsertCalls.set(0)
                store.setAnnotations(emptyMap())
                store.setAnnotations(mapOf(" " to TransactionAnnotation(" ", note = "ignored")))
                store.setAnnotations(mapOf("nonexistent" to TransactionAnnotation("nonexistent")))
                store.clearAnnotations(emptyList())
                store.clearAnnotations(listOf(" ", "nonexistent-1", "nonexistent-2"))
                store.awaitPendingWrites()
                assertEquals(0, emissions.size)
                assertEquals(0, upsertCalls.get())
            } finally {
                collector.cancel()
            }
        }

    @Test
    fun defaultInterfaceMethods_delegateToSetAnnotationForCustomFakes() {
        val calls = ArrayList<Triple<String, String, List<String>>>()
        val fake =
            object : PassbookLocalMetadataStore {
                override val manualCashExpenses: StateFlow<List<ManualCashExpense>> = MutableStateFlow(emptyList())
                override val annotations: StateFlow<Map<String, TransactionAnnotation>> = MutableStateFlow(emptyMap())
                override val hiddenAccountIds: StateFlow<Set<String>> = MutableStateFlow(emptySet())
                override val accountNicknames: StateFlow<Map<String, String>> = MutableStateFlow(emptyMap())
                override val refundLinks: StateFlow<List<RefundLink>> = MutableStateFlow(emptyList())
                override val financialMonthStartDay: StateFlow<Int> = MutableStateFlow(1)
                override val cashWalletOpeningBalance: StateFlow<CashWalletOpeningBalance?> = MutableStateFlow(null)

                override fun upsertManualCashExpense(expense: ManualCashExpense) = Unit

                override fun deleteManualCashExpense(expenseId: String) = Unit

                override fun setAnnotation(
                    transactionId: String,
                    note: String,
                    tags: List<String>,
                    excludedFromSpend: Boolean,
                    personalSharePaise: Long?,
                    categorySplits: List<TransactionCategorySplit>,
                ) {
                    calls.add(Triple(transactionId, note, tags))
                }

                override fun batchUpdateAnnotations(
                    transactionIds: Set<String>,
                    tagsToAppend: List<String>,
                    excludedFromSpend: Boolean?,
                ) = Unit

                override fun restoreAnnotations(priorAnnotations: Map<String, TransactionAnnotation?>) = Unit

                override fun setAccountHidden(
                    accountId: String,
                    hidden: Boolean,
                ) = Unit

                override fun restoreAllHiddenAccounts() = Unit

                override fun setAccountNickname(
                    accountId: String,
                    nickname: String,
                ) = Unit

                override fun linkRefund(
                    refundTransactionId: String,
                    debitTransactionId: String,
                    appliedAmountPaise: Long,
                ) = Unit

                override fun unlinkRefund(
                    refundTransactionId: String,
                    debitTransactionId: String,
                ) = Unit

                override fun setFinancialMonthStartDay(startDay: Int) = Unit

                override fun setCashWalletOpeningBalance(
                    openingBalancePaise: Long,
                    effectiveDateEpochMillis: Long,
                ) = Unit

                override fun clearCashWalletOpeningBalance() = Unit

                override fun clearAll() = Unit
            }

        fake.setAnnotations(mapOf("t1" to TransactionAnnotation("t1", note = "n1", tags = listOf("a"))))
        fake.clearAnnotations(listOf("t1", "t2"))
        assertEquals(
            listOf(
                Triple("t1", "n1", listOf("a")),
                Triple("t1", "", emptyList()),
                Triple("t2", "", emptyList()),
            ),
            calls,
        )
    }

    @Test
    fun csvCommitAndUndo200AnnotatedRows_performsSingleAnnotationWriteAndSingleEmissionEach() =
        runTest(StandardTestDispatcher()) {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val annotationUpserts = AtomicInteger(0)
                val roomStore = createCountingRoomStore(database.appMetadataDao(), annotationUpserts, testDispatcher, clock)
                advanceUntilIdle()
                roomStore.awaitPendingWrites()

                val vm = createCsvBatchViewModel(roomStore, testDispatcher).also(viewModelTeardown::track)
                advanceUntilIdle()

                val csvPayload = buildAnnotatedCsvPayload(rowCount = 200)
                vm.openCsvImportSheet()
                vm.loadCsvForImport("batch_200.csv") {
                    ByteArrayInputStream(csvPayload.toByteArray(StandardCharsets.UTF_8))
                }
                advanceUntilIdle()
                vm.proceedToCsvImportPreview()
                advanceUntilIdle()

                val emissions = ArrayList<Map<String, TransactionAnnotation>>()
                val collector = launch(Dispatchers.Unconfined) { roomStore.annotations.collect { emissions.add(it) } }
                try {
                    emissions.clear()
                    annotationUpserts.set(0)
                    vm.confirmCsvImportCommit()
                    advanceUntilIdle()
                    roomStore.awaitPendingWrites()
                    assertEquals(200, roomStore.annotations.value.size)
                    assertEquals(1, emissions.size)
                    assertEquals(1, annotationUpserts.get())

                    val batchId =
                        vm.uiState.value.csvImportState.lastCommitResult!!
                            .batch.batchId
                    emissions.clear()
                    annotationUpserts.set(0)
                    vm.undoCsvImportBatch(batchId)
                    advanceUntilIdle()
                    roomStore.awaitPendingWrites()
                    assertTrue(roomStore.annotations.value.isEmpty())
                    assertEquals(1, emissions.size)
                    assertEquals(1, annotationUpserts.get())
                } finally {
                    collector.cancel()
                }
            } finally {
                viewModelTeardown.cancelAndJoinAll { testScheduler.runCurrent() }
                Dispatchers.resetMain()
            }
        }

    private fun createCountingRoomStore(
        delegateDao: AppMetadataDao,
        annotationUpserts: AtomicInteger,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        clock: AtomicLong,
    ): RoomPassbookLocalMetadataStore {
        val countingDao =
            object : AppMetadataDao by delegateDao {
                override suspend fun upsertAll(entities: List<AppMetadataEntity>) {
                    if (entities.any { it.metadataKey == RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS }) {
                        annotationUpserts.incrementAndGet()
                    }
                    delegateDao.upsertAll(entities)
                }
            }
        return RoomPassbookLocalMetadataStore(
            context = context,
            appMetadataDao = countingDao,
            ioDispatcher = ioDispatcher,
            clockMillis = clock::get,
            legacyPrefsName = "n774_200_${System.nanoTime()}",
        )
    }
}

private suspend fun verifyBatchAnnotationNormalizationAndManualCashSync(store: PassbookLocalMetadataStore) {
    val cashId = "${MANUAL_CASH_ID_PREFIX}coffee_1"
    store.upsertManualCashExpense(
        ManualCashExpense(
            id = cashId,
            merchantName = "Coffee Shop",
            amountPaise = 20_000L,
            occurredAtEpochMillis = 1_700_000_000_000L,
        ),
    )
    store.setAnnotations(buildNormalizationTestAnnotations(cashId))
    if (store is RoomPassbookLocalMetadataStore) store.awaitPendingWrites()

    val anns = store.annotations.value
    assertFalse(anns.containsKey("   "))
    assertFalse(anns.containsKey("txn-empty"))
    val t1 = anns.getValue("txn-1")
    assertEquals("txn-1", t1.transactionId)
    assertEquals("Lunch meeting", t1.note)
    assertEquals(listOf("Work", "Team"), t1.tags)
    assertEquals(5_000L, t1.personalSharePaise)
    assertEquals(1, t1.categorySplits.size)
    assertEquals("meal", t1.categorySplits.first().note)

    val tExcl = anns.getValue("txn-excl")
    assertTrue(tExcl.excludedFromSpend)
    assertNull(tExcl.personalSharePaise)
    assertTrue(tExcl.categorySplits.isEmpty())

    val syncedCash = store.manualCashExpenses.value.first { it.id == cashId }
    assertEquals("Morning brew", syncedCash.note)
    assertEquals(listOf("Cafe"), syncedCash.tags)

    // Empty annotation in setAnnotations removes existing annotation; clearAnnotations clears & syncs cash.
    store.setAnnotations(mapOf("txn-1" to TransactionAnnotation(transactionId = "txn-1")))
    store.clearAnnotations(listOf(" ", "txn-excl", cashId, "missing-id"))
    if (store is RoomPassbookLocalMetadataStore) store.awaitPendingWrites()

    assertFalse(store.annotations.value.containsKey("txn-1"))
    assertFalse(store.annotations.value.containsKey("txn-excl"))
    assertFalse(store.annotations.value.containsKey(cashId))
    val clearedCash = store.manualCashExpenses.value.first { it.id == cashId }
    assertEquals("", clearedCash.note)
    assertTrue(clearedCash.tags.isEmpty())
}

private fun buildNormalizationTestAnnotations(cashId: String): Map<String, TransactionAnnotation> =
    mapOf(
        "   " to TransactionAnnotation(transactionId = "   ", note = "ignored"),
        "txn-1" to
            TransactionAnnotation(
                transactionId = "wrong-id",
                note = "  Lunch meeting  ",
                tags = listOf("  #Work ", "work", "Team "),
                excludedFromSpend = false,
                personalSharePaise = 5_000L,
                categorySplits =
                    listOf(
                        TransactionCategorySplit(
                            PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                            5_000L,
                            " meal ",
                        ),
                        TransactionCategorySplit(
                            PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
                            0L,
                            "invalid",
                        ),
                    ),
            ),
        "txn-excl" to
            TransactionAnnotation(
                transactionId = "txn-excl",
                note = " Reimbursed ",
                tags = listOf("reimburse"),
                excludedFromSpend = true,
                personalSharePaise = 9_999L,
                categorySplits =
                    listOf(
                        TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING), 5_000L),
                    ),
            ),
        "txn-empty" to TransactionAnnotation(transactionId = "txn-empty", note = "   ", tags = listOf("  ")),
        cashId to TransactionAnnotation(transactionId = cashId, note = "  Morning brew ", tags = listOf("Cafe", "cafe")),
    )

private fun createCsvBatchViewModel(
    roomStore: RoomPassbookLocalMetadataStore,
    testDispatcher: kotlinx.coroutines.CoroutineDispatcher,
): PassbookViewModel {
    val referenceMillis =
        LocalDate
            .of(2026, 3, 25)
            .atTime(12, 0)
            .atZone(ZoneId.of("Asia/Kolkata"))
            .toInstant()
            .toEpochMilli()
    return PassbookViewModel(
        initialReferenceTimeMillis = referenceMillis,
        localMetadataStore = roomStore,
        csvImportStore = InMemoryPassbookCsvImportStore(zoneId = ZoneId.of("Asia/Kolkata")),
        defaultDispatcher = testDispatcher,
        ioDispatcher = testDispatcher,
    )
}

private fun buildAnnotatedCsvPayload(rowCount: Int): String =
    buildString {
        appendLine("Date,Merchant,Amount,Bank,Account Last 4,Tags,Note")
        for (i in 1..rowCount) {
            val day = ((i - 1) % 20) + 1
            val dayStr = day.toString().padStart(2, '0')
            appendLine("2026-03-$dayStr,Merchant $i,-${100 + i}.00,HDFC Bank,4321,tag$i,Note for row $i")
        }
    }

private class GatedCountingMetadataDao(
    private val delegate: AppMetadataDao,
    private val readGate: CompletableDeferred<Unit>,
    private val upsertCalls: AtomicInteger,
) : AppMetadataDao by delegate {
    override suspend fun getByKey(key: String): AppMetadataEntity? {
        readGate.await()
        return delegate.getByKey(key)
    }

    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
        readGate.await()
        return delegate.getByKeys(keys)
    }

    override suspend fun upsertAll(entities: List<AppMetadataEntity>) {
        upsertCalls.incrementAndGet()
        delegate.upsertAll(entities)
    }
}
