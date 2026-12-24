package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookMetadataStoreRestoreObservationTest {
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
        prefsName = "test_restore_obs_${System.nanoTime()}"
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun localMetadataStore_externalBackupRestoreUpdatesAllSixFlowsAndSubsequentMutationsPreserveRestoredData() =
        runBlocking {
            val dao = database.appMetadataDao()
            val store =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { clock.addAndGet(1_000L) },
                    legacyPrefsName = prefsName,
                )
            store.awaitPendingWrites()

            // Initial state is empty before backup restore
            assertTrue(store.manualCashExpenses.value.isEmpty())
            assertTrue(store.annotations.value.isEmpty())
            assertTrue(store.hiddenAccountIds.value.isEmpty())
            assertTrue(store.accountNicknames.value.isEmpty())
            assertTrue(store.refundLinks.value.isEmpty())
            assertEquals(1, store.financialMonthStartDay.value)
            assertNull(store.cashWalletOpeningBalance.value)

            // Simulate PersistentSmsRestoreStore & BackupSettingsAllowlist writing directly to app_metadata
            val restoredExpense =
                ManualCashExpense(
                    id = "cash_restored_1",
                    merchantName = "Restored Bakery",
                    amountPaise = 32_500L,
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                    occurredAtEpochMillis = nov18Millis,
                    note = "Restored bread order",
                    tags = listOf("bakery"),
                    updatedAtEpochMillis = nov18Millis,
                )
            val restoredAnnotation =
                TransactionAnnotation(
                    transactionId = "sms-restored-1",
                    note = "Restored flight receipt",
                    tags = listOf("travel", "reimburse"),
                    updatedAtEpochMillis = nov18Millis,
                )
            val restoredRefundLink =
                RefundLink(
                    refundTransactionId = "refund-restored-1",
                    debitTransactionId = "debit-restored-1",
                    appliedAmountPaise = 15_000L,
                    updatedAtEpochMillis = nov18Millis,
                )
            val restoredOpeningBalance =
                CashWalletOpeningBalance(
                    openingBalancePaise = 500_000L,
                    effectiveDateEpochMillis = nov18Millis,
                    updatedAtEpochMillis = nov18Millis,
                )

            val restoreTime = clock.addAndGet(1_000L)
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES,
                    metadataValue = PassbookLocalMetadataCodec.encodeManualExpenses(listOf(restoredExpense)),
                    createdAtEpochMillis = restoreTime,
                    updatedAtEpochMillis = restoreTime,
                ),
            )
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS,
                    metadataValue = PassbookLocalMetadataCodec.encodeAnnotations(mapOf("sms-restored-1" to restoredAnnotation)),
                    createdAtEpochMillis = restoreTime,
                    updatedAtEpochMillis = restoreTime,
                ),
            )
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS,
                    metadataValue = PassbookLocalMetadataCodec.encodeHiddenAccountIds(setOf("HDFC-1234")),
                    createdAtEpochMillis = restoreTime,
                    updatedAtEpochMillis = restoreTime,
                ),
            )
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES,
                    metadataValue = PassbookLocalMetadataCodec.encodeAccountNicknames(mapOf("HDFC-1234" to "Primary Salary")),
                    createdAtEpochMillis = restoreTime,
                    updatedAtEpochMillis = restoreTime,
                ),
            )
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS,
                    metadataValue = PassbookLocalMetadataCodec.encodeRefundLinks(listOf(restoredRefundLink)),
                    createdAtEpochMillis = restoreTime,
                    updatedAtEpochMillis = restoreTime,
                ),
            )
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY,
                    metadataValue = PassbookLocalMetadataJsonCodec.encodeFinancialMonthStartDay(20),
                    createdAtEpochMillis = restoreTime,
                    updatedAtEpochMillis = restoreTime,
                ),
            )
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_CASH_WALLET_OPENING_BALANCE,
                    metadataValue = PassbookLocalMetadataCodec.encodeCashWalletOpeningBalance(restoredOpeningBalance),
                    createdAtEpochMillis = restoreTime,
                    updatedAtEpochMillis = restoreTime,
                ),
            )

            // All seven StateFlows should emit restored values without restarting the store
            withTimeout(5_000L) {
                store.manualCashExpenses.first { list -> list.any { it.id == "cash_restored_1" } }
                store.annotations.first { map ->
                    map["sms-restored-1"]?.note == "Restored flight receipt" &&
                        map["cash_restored_1"]?.note == "Restored bread order"
                }
                store.hiddenAccountIds.first { "HDFC-1234" in it }
                store.accountNicknames.first { it["HDFC-1234"] == "Primary Salary" }
                store.refundLinks.first { links -> links.any { it.refundTransactionId == "refund-restored-1" } }
                store.financialMonthStartDay.first { it == 20 }
                store.cashWalletOpeningBalance.first { it == restoredOpeningBalance }
            }

            // Subsequent mutations must merge with restored data instead of overwriting it
            store.upsertManualCashExpense(
                ManualCashExpense(
                    id = "cash_post_restore_2",
                    merchantName = "Coffee Shop",
                    amountPaise = 18_000L,
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                    occurredAtEpochMillis = nov20Millis,
                    note = "Morning latte",
                    tags = listOf("coffee"),
                ),
            )
            store.setAnnotation("sms-post-restore-2", "Team dinner", listOf("work"))
            store.setAccountNickname("ICICI-5678", "Travel Card")
            store.awaitPendingWrites()

            assertEquals(
                listOf("cash_post_restore_2", "cash_restored_1"),
                store.manualCashExpenses.value.map { it.id },
            )
            assertEquals("Restored flight receipt", store.annotations.value["sms-restored-1"]?.note)
            assertEquals("Team dinner", store.annotations.value["sms-post-restore-2"]?.note)
            assertEquals(setOf("HDFC-1234"), store.hiddenAccountIds.value)
            assertEquals(
                mapOf("HDFC-1234" to "Primary Salary", "ICICI-5678" to "Travel Card"),
                store.accountNicknames.value,
            )
            assertEquals(listOf("refund-restored-1"), store.refundLinks.value.map { it.refundTransactionId })
            assertEquals(20, store.financialMonthStartDay.value)
            assertEquals(restoredOpeningBalance, store.cashWalletOpeningBalance.value)

            val persisted = PassbookLocalMetadataCodec.readSnapshot(dao)
            assertEquals(listOf("cash_post_restore_2", "cash_restored_1"), persisted.expenses.map { it.id })
            assertEquals("Restored flight receipt", persisted.annotations["sms-restored-1"]?.note)
            assertEquals("Team dinner", persisted.annotations["sms-post-restore-2"]?.note)
            assertEquals(setOf("HDFC-1234"), persisted.hiddenAccountIds)
            assertEquals(
                mapOf("HDFC-1234" to "Primary Salary", "ICICI-5678" to "Travel Card"),
                persisted.accountNicknames,
            )
            assertEquals(listOf("refund-restored-1"), persisted.refundLinks.map { it.refundTransactionId })
            assertEquals(20, persisted.financialMonthStartDay)
            assertEquals(restoredOpeningBalance, persisted.cashWalletOpeningBalance)
        }

    @Test
    fun customCategoryStore_externalBackupRestoreUpdatesFlowsAndSubsequentMutationsPreserveRestoredData() =
        runBlocking {
            val dao = database.appMetadataDao()
            val store =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { clock.addAndGet(1_000L) },
                    idGenerator = { "new1" },
                )
            store.awaitPendingWrites()

            assertTrue(store.customCategories.value.isEmpty())
            assertTrue(store.merchantRules.value.isEmpty())

            // Simulate BackupSettingsAllowlist restoring custom categories and merchant rules
            val restoredPets = PassbookCustomCategory("pets_restored", "Pets", 1_000L, 1_000L)
            val restoreTime = clock.addAndGet(1_000L)
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = PassbookCustomCategoryCodec.METADATA_KEY_CUSTOM_CATEGORIES,
                    metadataValue = PassbookCustomCategoryCodec.encodeCustomCategories(listOf(restoredPets)),
                    createdAtEpochMillis = restoreTime,
                    updatedAtEpochMillis = restoreTime,
                ),
            )
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES,
                    metadataValue = PassbookCustomCategoryCodec.encodeMerchantRules(mapOf("petco" to restoredPets.key)),
                    createdAtEpochMillis = restoreTime,
                    updatedAtEpochMillis = restoreTime,
                ),
            )

            withTimeout(5_000L) {
                store.customCategories.first { list -> list.any { it.id == "pets_restored" } }
                store.merchantRules.first { rules -> rules["petco"] == restoredPets.key }
            }

            // Subsequent edit must preserve restored categories and merchant rules
            val created = store.addCustomCategory("Fitness") as PassbookCustomCategoryCreateResult.Created
            store.setMerchantCategoryRule("CultFit", created.category.key)
            store.setMerchantCategoryRule("HappyVet", restoredPets.key)
            store.awaitPendingWrites()

            assertEquals(
                setOf("pets_restored", created.category.id),
                store.customCategories.value
                    .map { it.id }
                    .toSet(),
            )
            assertEquals(restoredPets.key, store.merchantRules.value["petco"])
            assertEquals(restoredPets.key, store.merchantRules.value["happyvet"])
            assertEquals(created.category.key, store.merchantRules.value["cultfit"])

            val persisted = PassbookCustomCategoryCodec.readSnapshot(dao)
            assertEquals(
                setOf("pets_restored", created.category.id),
                persisted.customCategories.map { it.id }.toSet(),
            )
            assertEquals(restoredPets.key, persisted.merchantRules["petco"])
            assertEquals(restoredPets.key, persisted.merchantRules["happyvet"])
            assertEquals(created.category.key, persisted.merchantRules["cultfit"])
        }

    @Test
    @Suppress("LongMethod")
    fun localMetadataStore_serializesConcurrentWritesDefersStaleSnapshotsAndHandlesErasureFollowedByRestore() =
        runBlocking {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val allowFirstWriteToFinish = CompletableDeferred<Unit>()
            val fakeDao =
                ControlledRestoreAppMetadataDao(
                    onBeforeFirstUpsertAll = {
                        firstWriteStarted.complete(Unit)
                        allowFirstWriteToFinish.await()
                    },
                )
            val store =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = fakeDao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { clock.addAndGet(1_000L) },
                    legacyPrefsName = prefsName,
                )
            store.awaitPendingWrites()

            // Start first write and pause while it is in flight
            store.setFinancialMonthStartDay(10)
            firstWriteStarted.await()

            // Queue additional mutations while write 1 is in flight
            store.setFinancialMonthStartDay(25)
            store.setAccountNickname("HDFC-1234", "Salary Account")

            // Emit a stale snapshot while writes are in flight: optimistic UI state must NOT be clobbered
            fakeDao.emitStaleSnapshot(
                mapOf(
                    RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY to
                        AppMetadataEntity(
                            metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY,
                            metadataValue = "10",
                            createdAtEpochMillis = 1_000L,
                            updatedAtEpochMillis = 1_000L,
                        ),
                ),
            )
            assertEquals(25, store.financialMonthStartDay.value)
            assertEquals("Salary Account", store.accountNicknames.value["HDFC-1234"])

            allowFirstWriteToFinish.complete(Unit)
            store.awaitPendingWrites()

            assertEquals(25, store.financialMonthStartDay.value)
            assertEquals("Salary Account", store.accountNicknames.value["HDFC-1234"])
            assertEquals(
                "25",
                fakeDao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY)?.metadataValue,
            )

            // Erasure drops queued pre-erasure writes and clears state immediately
            val erasureWriteStarted = CompletableDeferred<Unit>()
            val allowErasureWrite = CompletableDeferred<Unit>()
            fakeDao.pauseNextUpsertAll {
                erasureWriteStarted.complete(Unit)
                allowErasureWrite.await()
            }
            store.setAccountNickname("ICICI-1111", "Before Erasure 1")
            erasureWriteStarted.await()
            store.setAccountNickname("SBI-2222", "Before Erasure 2")

            fakeDao.clearAllRows()
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertTrue(store.accountNicknames.value.isEmpty())
            assertEquals(1, store.financialMonthStartDay.value)

            allowErasureWrite.complete(Unit)
            store.awaitPendingWrites()

            assertTrue(store.accountNicknames.value.isEmpty())
            assertNull(fakeDao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES))

            // Post-erasure restore repopulates the store cleanly without stale snapshots reappearing
            fakeDao.upsert(
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES,
                    metadataValue = PassbookLocalMetadataCodec.encodeAccountNicknames(mapOf("AXIS-9999" to "Restored Axis")),
                    createdAtEpochMillis = 9_000L,
                    updatedAtEpochMillis = 9_000L,
                ),
            )
            withTimeout(5_000L) {
                store.accountNicknames.first { it["AXIS-9999"] == "Restored Axis" }
            }
            assertEquals(mapOf("AXIS-9999" to "Restored Axis"), store.accountNicknames.value)
        }

    @Test
    @Suppress("LongMethod")
    fun customCategoryStore_serializesConcurrentWritesDefersStaleSnapshotsAndHandlesErasureFollowedByRestore() =
        runBlocking {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val allowFirstWriteToFinish = CompletableDeferred<Unit>()
            val idCounter = AtomicInteger(0)
            val fakeDao =
                ControlledRestoreAppMetadataDao(
                    onBeforeFirstUpsertAll = {
                        firstWriteStarted.complete(Unit)
                        allowFirstWriteToFinish.await()
                    },
                )
            val store =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = fakeDao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { clock.addAndGet(1_000L) },
                    idGenerator = { "id${idCounter.incrementAndGet()}" },
                )
            store.awaitPendingWrites()

            val pets = (store.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created).category
            firstWriteStarted.await()

            val fitness = (store.addCustomCategory("Fitness") as PassbookCustomCategoryCreateResult.Created).category
            store.setMerchantCategoryRule("CultFit", fitness.key)

            // Emit a stale snapshot containing only Pets while Fitness + rule are still in flight
            fakeDao.emitStaleSnapshot(
                mapOf(
                    PassbookCustomCategoryCodec.METADATA_KEY_CUSTOM_CATEGORIES to
                        AppMetadataEntity(
                            metadataKey = PassbookCustomCategoryCodec.METADATA_KEY_CUSTOM_CATEGORIES,
                            metadataValue = PassbookCustomCategoryCodec.encodeCustomCategories(listOf(pets)),
                            createdAtEpochMillis = 1_000L,
                            updatedAtEpochMillis = 1_000L,
                        ),
                ),
            )
            assertEquals(
                setOf(pets.id, fitness.id),
                store.customCategories.value
                    .map { it.id }
                    .toSet(),
            )
            assertEquals(fitness.key, store.merchantRules.value["cultfit"])

            allowFirstWriteToFinish.complete(Unit)
            store.awaitPendingWrites()

            val persistedAfterWrites = PassbookCustomCategoryCodec.readSnapshot(fakeDao)
            assertEquals(setOf(pets.id, fitness.id), persistedAfterWrites.customCategories.map { it.id }.toSet())
            assertEquals(fitness.key, persistedAfterWrites.merchantRules["cultfit"])

            // Erasure drops queued pre-erasure writes and clears state immediately
            val erasureWriteStarted = CompletableDeferred<Unit>()
            val allowErasureWrite = CompletableDeferred<Unit>()
            fakeDao.pauseNextUpsertAll {
                erasureWriteStarted.complete(Unit)
                allowErasureWrite.await()
            }
            store.addCustomCategory("Hobbies")
            erasureWriteStarted.await()
            store.addCustomCategory("Books")

            fakeDao.clearAllRows()
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertTrue(store.customCategories.value.isEmpty())
            assertTrue(store.merchantRules.value.isEmpty())

            allowErasureWrite.complete(Unit)
            store.awaitPendingWrites()

            assertTrue(store.customCategories.value.isEmpty())
            assertTrue(store.merchantRules.value.isEmpty())
            assertNull(fakeDao.getByKey(PassbookCustomCategoryCodec.METADATA_KEY_CUSTOM_CATEGORIES))

            // Post-erasure restore repopulates the store cleanly
            val restored = PassbookCustomCategory("kids_restored", "Kids", 9_000L, 9_000L)
            fakeDao.upsert(
                AppMetadataEntity(
                    metadataKey = PassbookCustomCategoryCodec.METADATA_KEY_CUSTOM_CATEGORIES,
                    metadataValue = PassbookCustomCategoryCodec.encodeCustomCategories(listOf(restored)),
                    createdAtEpochMillis = 9_000L,
                    updatedAtEpochMillis = 9_000L,
                ),
            )
            fakeDao.upsert(
                AppMetadataEntity(
                    metadataKey = PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES,
                    metadataValue = PassbookCustomCategoryCodec.encodeMerchantRules(mapOf("toyshop" to restored.key)),
                    createdAtEpochMillis = 9_000L,
                    updatedAtEpochMillis = 9_000L,
                ),
            )

            withTimeout(5_000L) {
                store.customCategories.first { list -> list.any { it.id == "kids_restored" } }
                store.merchantRules.first { rules -> rules["toyshop"] == restored.key }
            }
            assertEquals(listOf("kids_restored"), store.customCategories.value.map { it.id })
            assertEquals(mapOf("toyshop" to restored.key), store.merchantRules.value)
        }
}

private class ControlledRestoreAppMetadataDao(
    private val onBeforeFirstUpsertAll: suspend () -> Unit = {},
) : AppMetadataDao {
    private val lock = Any()
    private val rows = LinkedHashMap<String, AppMetadataEntity>()
    private val emissions = MutableSharedFlow<Map<String, AppMetadataEntity>>(replay = 1)
    private var firstUpsertAllHandled = false
    private var nextUpsertAllHook: (suspend () -> Unit)? = null

    init {
        emissions.tryEmit(emptyMap())
    }

    fun pauseNextUpsertAll(hook: suspend () -> Unit) {
        synchronized(lock) {
            nextUpsertAllHook = hook
        }
    }

    suspend fun emitStaleSnapshot(snapshot: Map<String, AppMetadataEntity>) {
        emissions.emit(snapshot)
    }

    suspend fun clearAllRows() {
        synchronized(lock) {
            rows.clear()
        }
        emissions.emit(emptyMap())
    }

    override suspend fun upsert(entity: AppMetadataEntity) {
        val snapshot =
            synchronized(lock) {
                rows[entity.metadataKey] = entity
                LinkedHashMap(rows)
            }
        emissions.emit(snapshot)
    }

    override suspend fun upsertAll(entities: List<AppMetadataEntity>) {
        val beforeHook =
            synchronized(lock) {
                if (!firstUpsertAllHandled) {
                    firstUpsertAllHandled = true
                    onBeforeFirstUpsertAll
                } else {
                    val hook = nextUpsertAllHook
                    nextUpsertAllHook = null
                    hook
                }
            }
        beforeHook?.invoke()
        val snapshot =
            synchronized(lock) {
                entities.forEach { rows[it.metadataKey] = it }
                LinkedHashMap(rows)
            }
        emissions.emit(snapshot)
    }

    override suspend fun getByKey(key: String): AppMetadataEntity? = synchronized(lock) { rows[key] }

    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = emissions.asSharedFlow().map { it[key] }

    override suspend fun deleteByKey(key: String) {
        val snapshot =
            synchronized(lock) {
                rows.remove(key)
                LinkedHashMap(rows)
            }
        emissions.emit(snapshot)
    }
}
