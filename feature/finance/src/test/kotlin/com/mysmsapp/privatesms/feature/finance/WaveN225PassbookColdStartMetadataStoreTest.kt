package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZonedDateTime
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN225PassbookColdStartMetadataStoreTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var prefsName: String
    private val clock = AtomicLong(1_700_000_000_000L)

    private val nov18Millis = ZonedDateTime.parse("2026-11-18T10:00:00+05:30").toInstant().toEpochMilli()
    private val nov20Millis = ZonedDateTime.parse("2026-11-20T12:00:00+05:30").toInstant().toEpochMilli()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        prefsName = "test_wave_n225_${System.nanoTime()}"
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun setFinancialMonthStartDayBeforeHydration_preservesAllOtherPersistedDomainsInMemoryAndRoom() =
        runBlocking {
            seedAllSixDomainsInRoom()

            val readGate = CompletableDeferred<Unit>()
            val gatedDao = GatedRecordingAppMetadataDao(database.appMetadataDao(), readGate)
            val store = createColdStartStore(gatedDao)

            // Mutate before Room hydration completes
            store.setFinancialMonthStartDay(25)
            assertEquals(25, store.financialMonthStartDay.value)

            // Release hydration and await replay + persistence
            readGate.complete(Unit)
            store.awaitPendingWrites()

            // Verify in-memory state preserves all 5 untouched domains + new start day
            assertEquals(25, store.financialMonthStartDay.value)
            assertEquals(listOf("cash_seeded_1"), store.manualCashExpenses.value.map { it.id })
            assertEquals("Seeded receipt", store.annotations.value["sms-seeded-1"]?.note)
            assertEquals(setOf("HDFC-1234"), store.hiddenAccountIds.value)
            assertEquals(mapOf("HDFC-1234" to "Salary Account"), store.accountNicknames.value)
            assertEquals(listOf("refund-seeded-1"), store.refundLinks.value.map { it.refundTransactionId })

            // Verify Room persisted state via snapshot read
            val persisted = PassbookLocalMetadataCodec.readSnapshot(database.appMetadataDao())
            assertEquals(25, persisted.financialMonthStartDay)
            assertEquals(listOf("cash_seeded_1"), persisted.expenses.map { it.id })
            assertEquals("Seeded receipt", persisted.annotations["sms-seeded-1"]?.note)
            assertEquals(setOf("HDFC-1234"), persisted.hiddenAccountIds)
            assertEquals(mapOf("HDFC-1234" to "Salary Account"), persisted.accountNicknames)
            assertEquals(listOf("refund-seeded-1"), persisted.refundLinks.map { it.refundTransactionId })

            // Only the modified domain key should have been upserted
            assertEquals(
                listOf(RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY),
                gatedDao.upsertedKeys,
            )
        }

    @Test
    fun upsertManualCashExpenseBeforeHydration_mergesWithPersistedExpensesInMemoryAndRoom() =
        runBlocking {
            seedAllSixDomainsInRoom()

            val readGate = CompletableDeferred<Unit>()
            val gatedDao = GatedRecordingAppMetadataDao(database.appMetadataDao(), readGate)
            val store = createColdStartStore(gatedDao)

            val coldStartExpense =
                ManualCashExpense(
                    id = "cash_cold_start_2",
                    merchantName = "Metro Card Topup",
                    amountPaise = 20_000L,
                    category = PassbookExpenseCategory.TRAVEL,
                    occurredAtEpochMillis = nov20Millis,
                    note = "Commute pass",
                    tags = listOf("commute"),
                )
            store.upsertManualCashExpense(coldStartExpense)
            // Optimistic UI update is immediately visible
            assertEquals(listOf("cash_cold_start_2"), store.manualCashExpenses.value.map { it.id })

            readGate.complete(Unit)
            store.awaitPendingWrites()

            // Both previously persisted and newly added expenses survive, sorted descending by occurredAt
            assertEquals(
                listOf("cash_cold_start_2", "cash_seeded_1"),
                store.manualCashExpenses.value.map { it.id },
            )
            assertEquals("Commute pass", store.annotations.value["cash_cold_start_2"]?.note)
            assertEquals("Seeded receipt", store.annotations.value["sms-seeded-1"]?.note)
            assertEquals(setOf("HDFC-1234"), store.hiddenAccountIds.value)
            assertEquals(mapOf("HDFC-1234" to "Salary Account"), store.accountNicknames.value)
            assertEquals(listOf("refund-seeded-1"), store.refundLinks.value.map { it.refundTransactionId })
            assertEquals(15, store.financialMonthStartDay.value)

            val persisted = PassbookLocalMetadataCodec.readSnapshot(database.appMetadataDao())
            assertEquals(listOf("cash_cold_start_2", "cash_seeded_1"), persisted.expenses.map { it.id })
            assertEquals("Commute pass", persisted.annotations["cash_cold_start_2"]?.note)
            assertEquals("Seeded receipt", persisted.annotations["sms-seeded-1"]?.note)
            assertEquals(15, persisted.financialMonthStartDay)
        }

    @Test
    fun multiDomainEditsBeforeHydration_preserveBothTouchedAndUntouchedDomains() =
        runBlocking {
            seedAllSixDomainsInRoom()

            val readGate = CompletableDeferred<Unit>()
            val gatedDao = GatedRecordingAppMetadataDao(database.appMetadataDao(), readGate)
            val store = createColdStartStore(gatedDao)

            store.setAnnotation(
                transactionId = "sms-new-2",
                note = "Team lunch",
                tags = listOf("work"),
            )
            store.setAccountHidden(accountId = "ICICI-5678", hidden = true)
            store.setAccountNickname(accountId = "ICICI-5678", nickname = "Travel Card")
            store.linkRefund(
                refundTransactionId = "refund-new-2",
                debitTransactionId = "debit-new-2",
                appliedAmountPaise = 12_500L,
            )

            readGate.complete(Unit)
            store.awaitPendingWrites()

            // Verify merged touched domains
            assertEquals("Seeded receipt", store.annotations.value["sms-seeded-1"]?.note)
            assertEquals("Team lunch", store.annotations.value["sms-new-2"]?.note)
            assertEquals(setOf("HDFC-1234", "ICICI-5678"), store.hiddenAccountIds.value)
            assertEquals(
                mapOf("HDFC-1234" to "Salary Account", "ICICI-5678" to "Travel Card"),
                store.accountNicknames.value,
            )
            assertEquals(
                setOf("refund-seeded-1", "refund-new-2"),
                store.refundLinks.value.mapTo(HashSet()) { it.refundTransactionId },
            )
            // Verify untouched domains survived
            assertEquals(listOf("cash_seeded_1"), store.manualCashExpenses.value.map { it.id })
            assertEquals(15, store.financialMonthStartDay.value)

            // Verify persisted snapshot in Room matches
            val persisted = PassbookLocalMetadataCodec.readSnapshot(database.appMetadataDao())
            assertEquals("Seeded receipt", persisted.annotations["sms-seeded-1"]?.note)
            assertEquals("Team lunch", persisted.annotations["sms-new-2"]?.note)
            assertEquals(setOf("HDFC-1234", "ICICI-5678"), persisted.hiddenAccountIds)
            assertEquals(
                mapOf("HDFC-1234" to "Salary Account", "ICICI-5678" to "Travel Card"),
                persisted.accountNicknames,
            )
            assertEquals(
                setOf("refund-seeded-1", "refund-new-2"),
                persisted.refundLinks.mapTo(HashSet()) { it.refundTransactionId },
            )
            assertEquals(listOf("cash_seeded_1"), persisted.expenses.map { it.id })
            assertEquals(15, persisted.financialMonthStartDay)
        }

    @Test
    fun clearAllBeforeHydration_emptiesAllSixFlowsAndDeletesAllSixRoomRows() =
        runBlocking {
            seedAllSixDomainsInRoom()

            val readGate = CompletableDeferred<Unit>()
            val gatedDao = GatedRecordingAppMetadataDao(database.appMetadataDao(), readGate)
            val store = createColdStartStore(gatedDao)

            // Queue a mutation before clearAll to verify clearAll acts as a reset barrier
            store.setFinancialMonthStartDay(28)
            store.setAccountNickname("SBI-0001", "Temp")
            store.clearAll()

            assertTrue(store.manualCashExpenses.value.isEmpty())
            assertTrue(store.annotations.value.isEmpty())
            assertTrue(store.hiddenAccountIds.value.isEmpty())
            assertTrue(store.accountNicknames.value.isEmpty())
            assertTrue(store.refundLinks.value.isEmpty())
            assertEquals(1, store.financialMonthStartDay.value)

            readGate.complete(Unit)
            store.awaitPendingWrites()

            assertTrue(store.manualCashExpenses.value.isEmpty())
            assertTrue(store.annotations.value.isEmpty())
            assertTrue(store.hiddenAccountIds.value.isEmpty())
            assertTrue(store.accountNicknames.value.isEmpty())
            assertTrue(store.refundLinks.value.isEmpty())
            assertEquals(1, store.financialMonthStartDay.value)

            val dao = database.appMetadataDao()
            assertNull(dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES))
            assertNull(dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS))
            assertNull(dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS))
            assertNull(dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES))
            assertNull(dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS))
            assertNull(dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY))
        }

    @Test
    fun clearAllBeforeHydrationFollowedByEdit_discardsPreErasureDataAndKeepsPostErasureEdit() =
        runBlocking {
            seedAllSixDomainsInRoom()

            val readGate = CompletableDeferred<Unit>()
            val gatedDao = GatedRecordingAppMetadataDao(database.appMetadataDao(), readGate)
            val store = createColdStartStore(gatedDao)

            store.clearAll()
            store.setFinancialMonthStartDay(10)

            readGate.complete(Unit)
            store.awaitPendingWrites()

            assertTrue(store.manualCashExpenses.value.isEmpty())
            assertTrue(store.annotations.value.isEmpty())
            assertTrue(store.hiddenAccountIds.value.isEmpty())
            assertTrue(store.accountNicknames.value.isEmpty())
            assertTrue(store.refundLinks.value.isEmpty())
            assertEquals(10, store.financialMonthStartDay.value)

            val dao = database.appMetadataDao()
            assertNull(dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES))
            assertNull(dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS))
            assertNull(dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS))
            assertNull(dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES))
            assertNull(dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS))
            assertEquals(
                "10",
                dao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY)?.metadataValue,
            )
        }

    @Test
    fun resetLikeMutationsBeforeHydration_stillApplyOverHydratedRoomValues() =
        runBlocking {
            seedAllSixDomainsInRoom()

            val readGate = CompletableDeferred<Unit>()
            val gatedDao = GatedRecordingAppMetadataDao(database.appMetadataDao(), readGate)
            val store = createColdStartStore(gatedDao)

            // Against unhydrated defaults these look like no-ops, but against Room they must take effect
            store.setAccountHidden(accountId = "HDFC-1234", hidden = false)
            store.setFinancialMonthStartDay(1)

            readGate.complete(Unit)
            store.awaitPendingWrites()

            assertTrue(store.hiddenAccountIds.value.isEmpty())
            assertEquals(1, store.financialMonthStartDay.value)

            val persisted = PassbookLocalMetadataCodec.readSnapshot(database.appMetadataDao())
            assertTrue(persisted.hiddenAccountIds.isEmpty())
            assertEquals(1, persisted.financialMonthStartDay)
            // Untouched domains remain intact
            assertEquals(listOf("cash_seeded_1"), persisted.expenses.map { it.id })
            assertEquals(mapOf("HDFC-1234" to "Salary Account"), persisted.accountNicknames)
        }

    @Test
    fun singleDomainWritesAfterHydration_updateOnlyAffectedAppMetadataKeyRow() =
        runBlocking {
            seedAllSixDomainsInRoom()

            val dao = database.appMetadataDao()
            val initialUpdatedAtByKey =
                allMetadataKeys().associateWith { key ->
                    dao.getByKey(key)!!.updatedAtEpochMillis
                }

            val recordingDao = GatedRecordingAppMetadataDao(dao, readGate = null)
            val store =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = recordingDao,
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMillis = { clock.addAndGet(1_000L) },
                    legacyPrefsName = prefsName,
                )
            store.awaitPendingWrites()
            recordingDao.upsertedKeys.clear()

            // Single-domain write: financialMonthStartDay
            store.setFinancialMonthStartDay(20)
            store.awaitPendingWrites()

            assertEquals(
                listOf(RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY),
                recordingDao.upsertedKeys,
            )
            allMetadataKeys().forEach { key ->
                val row = dao.getByKey(key)!!
                if (key == RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY) {
                    assertEquals("20", row.metadataValue)
                    assertTrue(row.updatedAtEpochMillis > initialUpdatedAtByKey[key]!!)
                } else {
                    assertEquals(
                        "Untouched key $key should not have been rewritten",
                        initialUpdatedAtByKey[key],
                        row.updatedAtEpochMillis,
                    )
                }
            }

            // Single-domain write: accountNicknames
            recordingDao.upsertedKeys.clear()
            store.setAccountNickname("AXIS-7777", "Fuel Card")
            store.awaitPendingWrites()

            assertEquals(
                listOf(RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES),
                recordingDao.upsertedKeys,
            )
        }

    @Test
    fun upsertManualCashExpensesBeforeHydration_mergesWithPersistedAndRespectsClearAllBarrier() =
        runBlocking {
            seedAllSixDomainsInRoom()

            val readGate = CompletableDeferred<Unit>()
            val gatedDao = GatedRecordingAppMetadataDao(database.appMetadataDao(), readGate)
            val store = createColdStartStore(gatedDao)

            val batchExpenseA =
                ManualCashExpense(
                    id = "cash_batch_a",
                    merchantName = "Airport Cab",
                    amountPaise = 55_000L,
                    category = PassbookExpenseCategory.TRAVEL,
                    occurredAtEpochMillis = nov20Millis + 10_000L,
                    note = "Terminal 2",
                    tags = listOf("trip"),
                )
            val batchExpenseB =
                ManualCashExpense(
                    id = "cash_batch_b",
                    merchantName = "Coffee Shop",
                    amountPaise = 18_000L,
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                    occurredAtEpochMillis = nov20Millis,
                )
            store.upsertManualCashExpenses(listOf(batchExpenseB, batchExpenseA))
            assertEquals(listOf("cash_batch_a", "cash_batch_b"), store.manualCashExpenses.value.map { it.id })

            readGate.complete(Unit)
            store.awaitPendingWrites()

            assertEquals(
                listOf("cash_batch_a", "cash_batch_b", "cash_seeded_1"),
                store.manualCashExpenses.value.map { it.id },
            )
            assertEquals("Terminal 2", store.annotations.value["cash_batch_a"]?.note)
            assertEquals("Seeded receipt", store.annotations.value["sms-seeded-1"]?.note)

            // Verify ClearAll barrier before hydration wipes pre-existing expenses and keeps only post-clear batch
            val clearReadGate = CompletableDeferred<Unit>()
            val clearGatedDao = GatedRecordingAppMetadataDao(database.appMetadataDao(), clearReadGate)
            val clearStore = createColdStartStore(clearGatedDao)
            clearStore.clearAll()
            clearStore.upsertManualCashExpenses(listOf(batchExpenseB))
            clearReadGate.complete(Unit)
            clearStore.awaitPendingWrites()

            assertEquals(listOf("cash_batch_b"), clearStore.manualCashExpenses.value.map { it.id })
            val persistedAfterClear = PassbookLocalMetadataCodec.readSnapshot(database.appMetadataDao())
            assertEquals(listOf("cash_batch_b"), persistedAfterClear.expenses.map { it.id })
            assertTrue(persistedAfterClear.hiddenAccountIds.isEmpty())
        }

    private suspend fun seedAllSixDomainsInRoom() {
        val seededExpense =
            ManualCashExpense(
                id = "cash_seeded_1",
                merchantName = "Local Kirana",
                amountPaise = 45_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = nov18Millis,
                note = "Weekly groceries",
                tags = listOf("groceries"),
                updatedAtEpochMillis = nov18Millis,
            )
        val seededAnnotations =
            mapOf(
                "sms-seeded-1" to
                    TransactionAnnotation(
                        transactionId = "sms-seeded-1",
                        note = "Seeded receipt",
                        tags = listOf("office"),
                        updatedAtEpochMillis = nov18Millis,
                    ),
                "cash_seeded_1" to
                    TransactionAnnotation(
                        transactionId = "cash_seeded_1",
                        note = "Weekly groceries",
                        tags = listOf("groceries"),
                        updatedAtEpochMillis = nov18Millis,
                    ),
            )
        val seededRefundLink =
            RefundLink(
                refundTransactionId = "refund-seeded-1",
                debitTransactionId = "debit-seeded-1",
                appliedAmountPaise = 30_000L,
                updatedAtEpochMillis = nov18Millis,
            )
        PassbookLocalMetadataCodec.writeSnapshot(
            appMetadataDao = database.appMetadataDao(),
            expenses = listOf(seededExpense),
            annotations = seededAnnotations,
            hiddenAccounts = setOf("HDFC-1234"),
            accountNicknames = mapOf("HDFC-1234" to "Salary Account"),
            refundLinks = listOf(seededRefundLink),
            financialMonthStartDay = 15,
            nowMillis = clock.get(),
        )
    }

    private fun createColdStartStore(dao: AppMetadataDao): RoomPassbookLocalMetadataStore =
        RoomPassbookLocalMetadataStore(
            context = context,
            appMetadataDao = dao,
            ioDispatcher = Dispatchers.IO,
            clockMillis = { clock.addAndGet(1_000L) },
            legacyPrefsName = prefsName,
        )

    private fun allMetadataKeys(): List<String> =
        listOf(
            RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES,
            RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS,
            RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS,
            RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES,
            RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS,
            RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY,
        )

    private class GatedRecordingAppMetadataDao(
        private val delegate: AppMetadataDao,
        private val readGate: CompletableDeferred<Unit>?,
    ) : AppMetadataDao {
        val upsertedKeys: MutableList<String> = Collections.synchronizedList(ArrayList())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = delegate.observeByKey(key)

        override suspend fun getByKey(key: String): AppMetadataEntity? {
            readGate?.await()
            return delegate.getByKey(key)
        }

        override suspend fun upsert(entity: AppMetadataEntity) {
            upsertedKeys.add(entity.metadataKey)
            delegate.upsert(entity)
        }

        override suspend fun upsertAll(entities: List<AppMetadataEntity>) {
            entities.forEach { upsertedKeys.add(it.metadataKey) }
            delegate.upsertAll(entities)
        }

        override suspend fun deleteByKey(key: String) {
            delegate.deleteByKey(key)
        }
    }
}
