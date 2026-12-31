package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookLocalMetadataStoreAnnotationParityTest {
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

    private class RecordingAppMetadataDao(
        private val delegate: AppMetadataDao,
    ) : AppMetadataDao by delegate {
        val writtenKeys = ArrayList<Set<String>>()

        override suspend fun upsertAll(entities: List<AppMetadataEntity>) {
            writtenKeys.add(entities.mapTo(LinkedHashSet()) { it.metadataKey })
            delegate.upsertAll(entities)
        }
    }

    private data class StorePair(
        val inMemory: InMemoryPassbookLocalMetadataStore,
        val room: RoomPassbookLocalMetadataStore,
        val dao: RecordingAppMetadataDao,
        val clock: AtomicLong,
    ) {
        suspend fun assertParity() {
            room.awaitPendingWrites()
            assertEquals(inMemory.annotations.value, room.annotations.value)
            assertEquals(inMemory.manualCashExpenses.value, room.manualCashExpenses.value)
        }

        fun applyBoth(block: (PassbookLocalMetadataStore) -> Unit) {
            clock.addAndGet(1_000L)
            block(inMemory)
            block(room)
        }
    }

    private suspend fun createStorePair(): StorePair {
        val clock = AtomicLong(1_750_000_000_000L)
        val recordingDao = RecordingAppMetadataDao(database.appMetadataDao())
        val inMemory = InMemoryPassbookLocalMetadataStore(clockMillis = clock::get)
        val room =
            RoomPassbookLocalMetadataStore(
                context = context,
                appMetadataDao = recordingDao,
                ioDispatcher = Dispatchers.Unconfined,
                clockMillis = clock::get,
                legacyPrefsName = "n860_parity_${System.nanoTime()}",
            )
        room.awaitPendingWrites()
        recordingDao.writtenKeys.clear()
        return StorePair(inMemory, room, recordingDao, clock)
    }

    @Test
    fun singleSetAnnotation_normalizesSyncsManualCashAndRemovesEmptyEntriesIdentically() =
        runBlocking {
            val pair = createStorePair()
            val cash =
                ManualCashExpense(
                    id = "${MANUAL_CASH_ID_PREFIX}single_1",
                    merchantName = "Chai Stall",
                    amountPaise = 12_000L,
                    occurredAtEpochMillis = 1_750_000_000_000L,
                )
            pair.applyBoth { it.upsertManualCashExpense(cash) }
            pair.assertParity()

            val splits =
                listOf(
                    TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING), 7_000L, " Tea "),
                    TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL), 0L, "ignored"),
                )
            pair.applyBoth {
                it.setAnnotation(cash.id, "  Morning tea  ", listOf(" daily ", "DAILY", "work"), false, 6_000L, splits)
            }
            pair.assertParity()
            val updated = pair.inMemory.annotations.value[cash.id]
            assertEquals("Morning tea", updated?.note)
            assertEquals(
                listOf("daily", "work"),
                pair.inMemory.manualCashExpenses.value[0]
                    .tags,
            )
            assertEquals(1, updated?.categorySplits?.size)

            // Excluding clears personalSharePaise and categorySplits, then blank clears entry.
            pair.applyBoth { it.setAnnotation(cash.id, "Excluded", emptyList(), true, 6_000L, splits) }
            pair.assertParity()
            val excluded = pair.inMemory.annotations.value[cash.id]
            assertNull(excluded?.personalSharePaise)
            assertTrue(excluded?.categorySplits.orEmpty().isEmpty())

            pair.applyBoth { it.setAnnotation(transactionId = cash.id, note = "   ", tags = emptyList()) }
            pair.assertParity()
            assertNull(pair.inMemory.annotations.value[cash.id])
            assertEquals(
                "",
                pair.inMemory.manualCashExpenses.value[0]
                    .note,
            )
        }

    @Test
    fun billedInrOverride_preservedAcrossSetAnnotationAndBatchUpdateIdentically() =
        runBlocking {
            val pair = createStorePair()
            pair.applyBoth {
                it.setAnnotation("sms-fx-1", "USD flight", listOf("travel"))
                it.setBilledInrOverride("sms-fx-1", 845_000L)
            }
            pair.assertParity()
            assertEquals(
                845_000L,
                pair.inMemory.annotations.value["sms-fx-1"]
                    ?.billedInrOverridePaise,
            )

            // Updating note/tags or clearing them via setAnnotation must preserve billedInrOverridePaise.
            pair.applyBoth { it.setAnnotation("sms-fx-1", "Updated flight", listOf("work")) }
            pair.assertParity()
            assertEquals(
                845_000L,
                pair.inMemory.annotations.value["sms-fx-1"]
                    ?.billedInrOverridePaise,
            )

            pair.applyBoth { it.setAnnotation("sms-fx-1", "", emptyList()) }
            pair.assertParity()
            assertEquals(
                845_000L,
                pair.inMemory.annotations.value["sms-fx-1"]
                    ?.billedInrOverridePaise,
            )

            // batchUpdateAnnotations must also preserve billedInrOverridePaise.
            pair.applyBoth { it.batchUpdateAnnotations(setOf("sms-fx-1"), tagsToAppend = listOf("reimburse")) }
            pair.assertParity()
            assertEquals(
                845_000L,
                pair.inMemory.annotations.value["sms-fx-1"]
                    ?.billedInrOverridePaise,
            )
            assertEquals(
                listOf("reimburse"),
                pair.inMemory.annotations.value["sms-fx-1"]
                    ?.tags,
            )

            // Clearing override when other fields are empty removes the annotation.
            pair.applyBoth {
                it.setAnnotation("sms-fx-1", "", emptyList())
                it.setBilledInrOverride("sms-fx-1", null)
            }
            pair.assertParity()
            assertNull(pair.inMemory.annotations.value["sms-fx-1"])
        }

    @Test
    fun batchUpdateRestoreAndClearAnnotations_matchAcrossStoresAndEmitExactDirtyDomains() =
        runBlocking {
            val pair = createStorePair()
            val cash =
                ManualCashExpense(
                    id = "${MANUAL_CASH_ID_PREFIX}batch_1",
                    merchantName = "Bookshop",
                    amountPaise = 45_000L,
                    occurredAtEpochMillis = 1_750_000_000_000L,
                    note = "Initial",
                    tags = listOf("books"),
                )
            pair.applyBoth {
                it.upsertManualCashExpense(cash)
                it.setAnnotations(
                    mapOf(
                        "sms-1" to TransactionAnnotation("sms-1", note = "  Lunch  ", tags = listOf("food")),
                        cash.id to TransactionAnnotation(cash.id, note = "Updated", tags = listOf("books", "gift")),
                    ),
                )
            }
            pair.assertParity()
            val snapshotBeforeBatch =
                mapOf(
                    "sms-1" to pair.inMemory.annotations.value["sms-1"],
                    cash.id to pair.inMemory.annotations.value[cash.id],
                )

            pair.dao.writtenKeys.clear()
            pair.applyBoth { it.batchUpdateAnnotations(setOf("sms-1", cash.id), listOf("shared"), excludedFromSpend = true) }
            pair.assertParity()
            val bothDomains =
                setOf(
                    RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS,
                    RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES,
                )
            assertEquals(listOf(bothDomains), pair.dao.writtenKeys)

            // Restore prior annotations and verify both SMS and manual cash match.
            pair.applyBoth { it.restoreAnnotations(snapshotBeforeBatch) }
            pair.assertParity()
            assertEquals(
                listOf("books", "gift"),
                pair.inMemory.manualCashExpenses.value[0]
                    .tags,
            )

            // Clear SMS-only annotation writes only ANNOTATIONS domain; clearing absent ID writes nothing.
            pair.dao.writtenKeys.clear()
            pair.applyBoth { it.clearAnnotations(listOf("sms-1")) }
            pair.assertParity()
            assertEquals(listOf(setOf(RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS)), pair.dao.writtenKeys)

            pair.dao.writtenKeys.clear()
            pair.applyBoth { it.clearAnnotations(listOf("sms-missing")) }
            pair.assertParity()
            assertTrue(pair.dao.writtenKeys.isEmpty())
        }

    @Test
    fun upsertManualCashExpenses_syncsAnnotationsIdenticallyAndAlwaysMarksManualExpensesDirty() =
        runBlocking {
            val pair = createStorePair()
            val expense =
                ManualCashExpense(
                    id = "${MANUAL_CASH_ID_PREFIX}sync_1",
                    merchantName = "Metro",
                    amountPaise = 8_000L,
                    occurredAtEpochMillis = 1_750_000_000_000L,
                    note = "Commute",
                    tags = listOf("transit"),
                )
            val splits =
                listOf(TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL), 5_000L))
            pair.applyBoth {
                it.upsertManualCashExpense(expense)
                it.setAnnotation(
                    transactionId = expense.id,
                    note = "Commute",
                    tags = listOf("transit"),
                    excludedFromSpend = false,
                    personalSharePaise = 4_000L,
                    categorySplits = splits,
                )
            }
            pair.assertParity()

            // Batch upsert updates note/tags while preserving excluded/share/splits fields.
            pair.dao.writtenKeys.clear()
            pair.applyBoth {
                it.upsertManualCashExpenses(listOf(expense.copy(note = "Office commute", tags = listOf("work"))))
            }
            pair.assertParity()
            val synced = pair.inMemory.annotations.value[expense.id]
            assertEquals("Office commute", synced?.note)
            assertEquals(listOf("work"), synced?.tags)
            assertEquals(4_000L, synced?.personalSharePaise)
            assertEquals(splits, synced?.categorySplits)
            assertTrue(RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES in pair.dao.writtenKeys.single())

            // Clearing expense note/tags when no other fields remain removes the annotation entry.
            val plain =
                ManualCashExpense(
                    id = "${MANUAL_CASH_ID_PREFIX}sync_2",
                    merchantName = "Snacks",
                    amountPaise = 5_000L,
                    occurredAtEpochMillis = 1_750_000_000_000L,
                    note = "Chips",
                )
            pair.applyBoth { it.upsertManualCashExpense(plain) }
            pair.assertParity()
            assertEquals(
                "Chips",
                pair.inMemory.annotations.value[plain.id]
                    ?.note,
            )

            pair.dao.writtenKeys.clear()
            pair.applyBoth { it.upsertManualCashExpenses(listOf(plain.copy(note = "", tags = emptyList()))) }
            pair.assertParity()
            assertNull(pair.inMemory.annotations.value[plain.id])
            assertTrue(RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES in pair.dao.writtenKeys.single())
        }

    @Test
    fun setExcludeFromSpendOverrides_batchesRoomWritePreservesFieldsAndMatchesInMemory() =
        runBlocking {
            val pair = createStorePair()
            val splits =
                listOf(TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL), 15_000L, "Cab"))
            pair.applyBoth {
                it.setAnnotation("sms-excl-1", "Client cab", listOf("work"), false, 15_000L, splits)
                it.setBilledInrOverride("sms-excl-1", 42_000L)
                it.setExcludeFromSpendOverride("sms-excl-1", false)
                it.setExcludeFromSpendOverride("sms-excl-2", false)
                it.setAnnotation("sms-excl-3", "Airport", emptyList())
                it.setExcludeFromSpendOverride("sms-excl-3", true)
            }
            pair.assertParity()

            pair.dao.writtenKeys.clear()
            pair.applyBoth {
                it.setExcludeFromSpendOverrides(listOf("sms-excl-1", "sms-excl-2", "sms-excl-3", "", "   "), null)
            }
            pair.assertParity()
            assertEquals(listOf(setOf(RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS)), pair.dao.writtenKeys)

            val preserved = pair.room.annotations.value["sms-excl-1"]
            assertEquals("Client cab", preserved?.note)
            assertEquals(listOf("work"), preserved?.tags)
            assertEquals(15_000L, preserved?.personalSharePaise)
            assertEquals(splits, preserved?.categorySplits)
            assertEquals(42_000L, preserved?.billedInrOverridePaise)
            assertNull(preserved?.excludeFromSpendOverride)
            assertNull(pair.room.annotations.value["sms-excl-2"])
            assertEquals(
                "Airport",
                pair.room.annotations.value["sms-excl-3"]
                    ?.note,
            )
            assertNull(
                pair.room.annotations.value["sms-excl-3"]
                    ?.excludeFromSpendOverride,
            )

            pair.dao.writtenKeys.clear()
            pair.applyBoth {
                it.setExcludeFromSpendOverrides(emptyList(), null)
                it.setExcludeFromSpendOverrides(listOf("", "   "), true)
                it.setExcludeFromSpendOverrides(listOf("sms-excl-1", "sms-missing"), null)
            }
            pair.assertParity()
            assertTrue(pair.dao.writtenKeys.isEmpty())
        }

    @Test
    fun setExcludeFromSpendOverrides_preHydrationBatchReplaysWithoutTouchingManualExpenses() =
        runBlocking {
            val pair = createStorePair()
            val cash =
                ManualCashExpense(
                    id = "${MANUAL_CASH_ID_PREFIX}excl_replay",
                    merchantName = "Auto",
                    amountPaise = 10_000L,
                    occurredAtEpochMillis = 1_750_000_000_000L,
                    note = "Ride",
                )
            pair.room.upsertManualCashExpense(cash)
            pair.room.setExcludeFromSpendOverride("sms-pre-1", false)
            pair.room.setExcludeFromSpendOverride("sms-pre-2", false)
            pair.room.awaitPendingWrites()

            val delayedDispatcher = StandardTestDispatcher()
            val replayDao = RecordingAppMetadataDao(database.appMetadataDao())
            val replayingRoom =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = replayDao,
                    ioDispatcher = delayedDispatcher,
                    clockMillis = pair.clock::get,
                    legacyPrefsName = "n1147_prehydration_${System.nanoTime()}",
                )
            replayingRoom.setExcludeFromSpendOverrides(listOf("sms-pre-1", "sms-pre-2"), null)
            delayedDispatcher.scheduler.advanceUntilIdle()
            replayingRoom.awaitPendingWrites()

            assertNull(replayingRoom.annotations.value["sms-pre-1"])
            assertNull(replayingRoom.annotations.value["sms-pre-2"])
            assertEquals("Ride", replayingRoom.annotations.value[cash.id]?.note)
            assertEquals(listOf(setOf(RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS)), replayDao.writtenKeys)
        }

    @Test
    fun overrideSetters_preserveReconciliationFieldsAcrossStoresIdentically() =
        runBlocking {
            val pair = createStorePair()
            val reconciledAt = 1_750_000_099_000L
            pair.applyBoth {
                it.batchSetReconciliationStatus(
                    transactionIds = setOf("sms-rec-1", "sms-rec-2"),
                    status = TransactionReconciliationStatus.RECONCILED,
                    reconciledAtEpochMillis = reconciledAt,
                )
            }
            pair.assertParity()

            pair.applyBoth {
                it.setBilledInrOverride("sms-rec-1", 125_000L)
                it.setExcludeFromSpendOverride("sms-rec-1", true)
                it.setExcludeFromSpendOverrides(listOf("sms-rec-2"), false)
            }
            pair.assertParity()

            val rec1 = pair.room.annotations.value["sms-rec-1"]
            assertEquals(125_000L, rec1?.billedInrOverridePaise)
            assertEquals(true, rec1?.excludeFromSpendOverride)
            assertEquals(TransactionReconciliationStatus.RECONCILED, rec1?.reconciliationStatus)
            assertEquals(reconciledAt, rec1?.reconciledAtEpochMillis)

            val rec2 = pair.room.annotations.value["sms-rec-2"]
            assertEquals(false, rec2?.excludeFromSpendOverride)
            assertEquals(TransactionReconciliationStatus.RECONCILED, rec2?.reconciliationStatus)
            assertEquals(reconciledAt, rec2?.reconciledAtEpochMillis)

            // Clearing overrides must keep the entry alive while reconciled, then prune once uncleared.
            pair.applyBoth {
                it.setBilledInrOverride("sms-rec-1", null)
                it.setExcludeFromSpendOverride("sms-rec-1", null)
                it.setExcludeFromSpendOverrides(listOf("sms-rec-2"), null)
            }
            pair.assertParity()
            assertEquals(
                TransactionReconciliationStatus.RECONCILED,
                pair.room.annotations.value["sms-rec-1"]
                    ?.reconciliationStatus,
            )
            assertEquals(
                reconciledAt,
                pair.room.annotations.value["sms-rec-1"]
                    ?.reconciledAtEpochMillis,
            )
            assertEquals(
                TransactionReconciliationStatus.RECONCILED,
                pair.room.annotations.value["sms-rec-2"]
                    ?.reconciliationStatus,
            )

            pair.applyBoth {
                it.batchSetReconciliationStatus(
                    transactionIds = setOf("sms-rec-1", "sms-rec-2"),
                    status = TransactionReconciliationStatus.UNCLEARED,
                )
            }
            pair.assertParity()
            assertNull(pair.room.annotations.value["sms-rec-1"])
            assertNull(pair.room.annotations.value["sms-rec-2"])
        }
}
