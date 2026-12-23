package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookBulkActionsUnitTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun roomCategoryOverrideStore_batchWriteUsesUpsertAllAndSupportsHeterogeneousRollback() =
        runBlocking {
            val delegateDao = database.passbookCategoryOverrideDao()
            val upsertAllCalls = AtomicInteger(0)
            val trackingDao =
                object : PassbookCategoryOverrideDao by delegateDao {
                    override suspend fun upsertAll(entities: List<PassbookCategoryOverrideEntity>) {
                        upsertAllCalls.incrementAndGet()
                        delegateDao.upsertAll(entities)
                    }
                }
            val store =
                RoomPassbookCategoryOverrideStore(
                    context = context,
                    dao = trackingDao,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            store.awaitPendingWrites()

            val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
            val customTripKey = PassbookCategoryKey.custom("goa_trip")
            val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)

            store.setCategoryKeyOverride("txn-1", foodKey)
            store.awaitPendingWrites()
            val priorSnapshot =
                mapOf(
                    "txn-1" to store.keyOverrides.value["txn-1"],
                    "txn-2" to store.keyOverrides.value["txn-2"],
                )

            upsertAllCalls.set(0)
            store.setCategoryKeyOverrides(setOf("txn-1", "txn-2"), customTripKey)
            store.awaitPendingWrites()

            assertEquals(1, upsertAllCalls.get())
            assertEquals(customTripKey, store.keyOverrides.value["txn-1"])
            assertEquals(customTripKey, store.keyOverrides.value["txn-2"])
            assertEquals(2, delegateDao.getAllSnapshot().size)

            // Batch set to built-in Travel, then rollback to heterogeneous prior (FOOD + null)
            store.setCategoryKeyOverrides(setOf("txn-1", "txn-2"), travelKey)
            store.awaitPendingWrites()
            assertEquals(PassbookExpenseCategory.TRAVEL, store.overrides.value["txn-1"])
            assertEquals(PassbookExpenseCategory.TRAVEL, store.overrides.value["txn-2"])

            store.applyCategoryKeyOverrides(priorSnapshot)
            store.awaitPendingWrites()

            assertEquals(foodKey, store.keyOverrides.value["txn-1"])
            assertNull(store.keyOverrides.value["txn-2"])
            val persisted = delegateDao.getAllSnapshot().associate { it.transactionId to it.categoryName }
            assertEquals(mapOf("txn-1" to foodKey.rawKey), persisted)
        }

    @Test
    fun roomLocalMetadataStore_batchAppendTagsPreservesNotesOtherTagsAndPersonalShare() =
        runBlocking {
            val cashId = "${MANUAL_CASH_ID_PREFIX}trip_lunch"
            val store = createSeededRoomMetadataStore(cashId)

            store.batchUpdateAnnotations(
                transactionIds = setOf("txn-upi-1", "txn-upi-2", cashId),
                tagsToAppend = listOf("goa-trip", "reimbursable"),
            )
            store.awaitPendingWrites()

            val ann1 = store.annotations.value["txn-upi-1"]!!
            assertEquals("Client cab receipt", ann1.note)
            assertEquals(listOf("work", "Goa-Trip", "reimbursable"), ann1.tags)
            assertEquals(45_000L, ann1.personalSharePaise)
            assertFalse(ann1.excludedFromSpend)

            val ann2 = store.annotations.value["txn-upi-2"]!!
            assertEquals("", ann2.note)
            assertEquals(listOf("goa-trip", "reimbursable"), ann2.tags)

            val cashExpense = store.manualCashExpenses.value.first { it.id == cashId }
            assertEquals("Split with Arjun", cashExpense.note)
            assertEquals(listOf("friends", "goa-trip", "reimbursable"), cashExpense.tags)

            val restarted =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            restarted.awaitPendingWrites()
            assertEquals(listOf("work", "Goa-Trip", "reimbursable"), restarted.annotations.value["txn-upi-1"]?.tags)
            assertEquals(45_000L, restarted.annotations.value["txn-upi-1"]?.personalSharePaise)
            assertEquals("Client cab receipt", restarted.annotations.value["txn-upi-1"]?.note)
        }

    @Test
    fun roomLocalMetadataStore_batchExcludeAndRestoreExactPriorSnapshot() =
        runBlocking {
            val cashId = "${MANUAL_CASH_ID_PREFIX}trip_lunch"
            val store = createSeededRoomMetadataStore(cashId)
            val prior =
                mapOf(
                    "txn-upi-1" to store.annotations.value["txn-upi-1"],
                    "txn-upi-2" to store.annotations.value["txn-upi-2"],
                    cashId to store.annotations.value[cashId],
                )

            store.batchUpdateAnnotations(
                transactionIds = setOf("txn-upi-1", "txn-upi-2"),
                excludedFromSpend = true,
            )
            store.awaitPendingWrites()
            val excludedAnn1 = store.annotations.value["txn-upi-1"]!!
            assertTrue(excludedAnn1.excludedFromSpend)
            assertEquals("Client cab receipt", excludedAnn1.note)
            assertEquals(listOf("work", "Goa-Trip"), excludedAnn1.tags)
            assertNull(excludedAnn1.personalSharePaise)

            val restarted =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            restarted.awaitPendingWrites()
            assertTrue(restarted.annotations.value["txn-upi-1"]?.excludedFromSpend == true)
            assertNull(restarted.annotations.value["txn-upi-1"]?.personalSharePaise)

            restarted.restoreAnnotations(prior)
            restarted.awaitPendingWrites()
            assertEquals(prior["txn-upi-1"], restarted.annotations.value["txn-upi-1"])
            assertEquals(45_000L, restarted.annotations.value["txn-upi-1"]?.personalSharePaise)
            assertNull(restarted.annotations.value["txn-upi-2"])
            assertEquals(
                listOf("friends"),
                restarted.manualCashExpenses.value
                    .first { it.id == cashId }
                    .tags,
            )
        }

    private suspend fun createSeededRoomMetadataStore(cashId: String): RoomPassbookLocalMetadataStore {
        val store =
            RoomPassbookLocalMetadataStore(
                context = context,
                appMetadataDao = database.appMetadataDao(),
                ioDispatcher = Dispatchers.Unconfined,
            )
        store.awaitPendingWrites()
        store.upsertManualCashExpense(
            ManualCashExpense(
                id = cashId,
                merchantName = "Beach Shack",
                amountPaise = 120_000L,
                occurredAtEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 15, 13, 0),
                note = "Split with Arjun",
                tags = listOf("friends"),
            ),
        )
        store.setAnnotation(
            transactionId = "txn-upi-1",
            note = "Client cab receipt",
            tags = listOf("work", "Goa-Trip"),
            excludedFromSpend = false,
            personalSharePaise = 45_000L,
        )
        store.awaitPendingWrites()
        return store
    }

    @Test
    fun selectAllVisibleActivityTransactions_scopesStrictlyToFilteredVisibleRowsAndExcludesHiddenAccounts() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm = createSeededViewModel(localMetadataStore = localStore)
        val initialAccounts = vm.uiState.value.summary.accounts
        assertTrue(initialAccounts.size >= 2)

        // Hide the second account and verify its transactions are excluded from visibleActivityTransactions
        val hiddenAccountId = initialAccounts.last().accountId
        vm.setAccountHidden(hiddenAccountId, true)
        val allVisibleAfterHide = vm.uiState.value.visibleActivityTransactions
        assertTrue(allVisibleAfterHide.isNotEmpty())
        assertTrue(allVisibleAfterHide.none { it.accountId == hiddenAccountId })

        // Apply a search filter narrowing visible rows
        val targetMerchant = allVisibleAfterHide.first().merchantDisplayName
        vm.setSearchQuery(targetMerchant)
        val filteredIds =
            vm.uiState.value.visibleActivityTransactions
                .map { it.id }
                .toSet()
        assertTrue(filteredIds.isNotEmpty())
        assertTrue(filteredIds.size < allVisibleAfterHide.size)

        vm.selectAllVisibleActivityTransactions()
        val state = vm.uiState.value
        assertEquals(filteredIds, state.selectedTransactionIds)
        assertTrue(state.isActivitySelectionMode)
    }

    @Test
    fun bulkExcludeIncludeAndRecategorize_refreshOverviewSpendAndUndoExactPriorState() {
        val categoryStore = InMemoryPassbookCategoryOverrideStore()
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm =
            createSeededViewModel(
                categoryOverrideStore = categoryStore,
                localMetadataStore = localStore,
            )

        val expenses =
            vm.uiState.value.visibleActivityTransactions
                .filter { it.countsTowardMonthlySpend }
                .take(2)
        assertEquals(2, expenses.size)
        val txnA = expenses[0]
        val txnB = expenses[1]
        val targetIds = setOf(txnA.id, txnB.id)

        // Pre-populate note + split share on txnA and category override on txnA
        vm.setTransactionAnnotation(
            transactionId = txnA.id,
            note = "Team dinner",
            tags = listOf("office"),
            excludedFromSpend = false,
            personalSharePaise = txnA.amountPaise / 2,
        )
        vm.setCategoryKeyOverride(txnA.id, PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING))

        val spendBeforeExclude = vm.uiState.value.activePeriodNetSpendPaise
        val expectedReduction = (txnA.amountPaise / 2) + txnB.amountPaise

        // Bulk exclude -> immediately reduces Overview spend
        vm.bulkSetExcludedFromSpend(targetIds, excludedFromSpend = true)
        val afterExclude = vm.uiState.value
        assertTrue(afterExclude.selectedTransactionIds.isEmpty())
        assertFalse(afterExclude.isActivitySelectionMode)
        assertEquals(spendBeforeExclude - expectedReduction, afterExclude.activePeriodNetSpendPaise)
        assertEquals("Team dinner", afterExclude.transactionAnnotations[txnA.id]?.note)
        assertNull(afterExclude.transactionAnnotations[txnA.id]?.personalSharePaise)
        val excludeFeedback = afterExclude.pendingBulkActionFeedback!!
        assertEquals(PassbookBulkActionKind.ExcludedFromSpend(2), excludeFeedback.kind)

        // Undo exclude -> restores exact spend, personalSharePaise, and removes newly created annotation on txnB
        vm.undoBulkAction(excludeFeedback.undoAction)
        val afterUndoExclude = vm.uiState.value
        assertEquals(spendBeforeExclude, afterUndoExclude.activePeriodNetSpendPaise)
        assertFalse(afterUndoExclude.transactionAnnotations[txnA.id]?.excludedFromSpend == true)
        assertEquals(txnA.amountPaise / 2, afterUndoExclude.transactionAnnotations[txnA.id]?.personalSharePaise)
        assertNull(afterUndoExclude.transactionAnnotations[txnB.id])

        // Bulk recategorize -> updates both, then Undo restores FOOD on txnA and null on txnB
        val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        vm.bulkSetCategoryKeyOverride(targetIds, travelKey, categoryLabel = "Travel")
        assertEquals(travelKey, vm.uiState.value.categoryKeyOverrides[txnA.id])
        assertEquals(travelKey, vm.uiState.value.categoryKeyOverrides[txnB.id])
        val recatFeedback = vm.uiState.value.pendingBulkActionFeedback!!

        vm.undoBulkAction(recatFeedback.undoAction)
        assertEquals(
            PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
            vm.uiState.value.categoryKeyOverrides[txnA.id],
        )
        assertNull(vm.uiState.value.categoryKeyOverrides[txnB.id])
    }

    private fun createSeededViewModel(
        messages: List<PassbookSmsRecord> = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
        categoryOverrideStore: PassbookCategoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
        localMetadataStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
    ): PassbookViewModel =
        PassbookViewModel(
            financeAuthSessionManager = FinanceAuthSessionManager(),
            categoryOverrideStore = categoryOverrideStore,
            localMetadataStore = localMetadataStore,
            defaultDispatcher = Dispatchers.Unconfined,
            ioDispatcher = Dispatchers.Unconfined,
        ).apply {
            runBlocking {
                ingestMessages(
                    messages = messages,
                    referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                    monthLabelOverride = "Nov 2026",
                )
            }
            selectTab(PassbookTab.ACTIVITY)
        }
}
