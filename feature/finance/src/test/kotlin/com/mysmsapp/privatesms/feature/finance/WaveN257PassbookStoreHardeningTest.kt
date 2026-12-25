package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN257PassbookStoreHardeningTest {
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
    fun customCategoryStore_preHydrationAddAndRule_preservePersistedSnapshot() =
        runBlocking {
            val pets = PassbookCustomCategory("pets_1", "Pets", 1_000L, 1_000L)
            PassbookCustomCategoryCodec.writeSnapshot(
                appMetadataDao = database.appMetadataDao(),
                customCategories = listOf(pets),
                merchantRules = mapOf("petco" to pets.key),
                nowMillis = 1_000L,
            )

            val readGate = CompletableDeferred<Unit>()
            val gatedDao = GatedAppMetadataDao(database.appMetadataDao(), readGate)
            val store =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = gatedDao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { 2_000L },
                    idGenerator = { "new1" },
                )

            val created = store.addCustomCategory("Fitness") as PassbookCustomCategoryCreateResult.Created
            store.setMerchantCategoryRule("CultFit", created.category.key)
            store.setMerchantCategoryRule("HappyVet", pets.key)

            readGate.complete(Unit)
            store.awaitPendingWrites()

            assertEquals(
                setOf("pets_1", created.category.id),
                store.customCategories.value
                    .map { it.id }
                    .toSet(),
            )
            assertEquals(pets.key, store.merchantRules.value["petco"])
            assertEquals(pets.key, store.merchantRules.value["happyvet"])
            assertEquals(created.category.key, store.merchantRules.value["cultfit"])

            val persisted = PassbookCustomCategoryCodec.readSnapshot(database.appMetadataDao())
            assertEquals(setOf("pets_1", created.category.id), persisted.customCategories.map { it.id }.toSet())
            assertEquals(pets.key, persisted.merchantRules["petco"])
            assertEquals(pets.key, persisted.merchantRules["happyvet"])
            assertEquals(created.category.key, persisted.merchantRules["cultfit"])
        }

    @Test
    fun customCategoryStore_preHydrationDelete_removesPersistedCategoryAndRules() =
        runBlocking {
            val pets = PassbookCustomCategory("pets_1", "Pets", 1_000L, 1_000L)
            val fitness = PassbookCustomCategory("fitness_1", "Fitness", 1_000L, 1_000L)
            PassbookCustomCategoryCodec.writeSnapshot(
                appMetadataDao = database.appMetadataDao(),
                customCategories = listOf(pets, fitness),
                merchantRules =
                    mapOf(
                        "petco" to pets.key,
                        "cultfit" to fitness.key,
                    ),
                nowMillis = 1_000L,
            )

            val readGate = CompletableDeferred<Unit>()
            val gatedDao = GatedAppMetadataDao(database.appMetadataDao(), readGate)
            val store =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = gatedDao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { 2_000L },
                )

            assertTrue(store.deleteCustomCategory(pets.id))
            readGate.complete(Unit)
            store.awaitPendingWrites()

            assertEquals(listOf(fitness.id), store.customCategories.value.map { it.id })
            assertEquals(mapOf("cultfit" to fitness.key), store.merchantRules.value)

            val persisted = PassbookCustomCategoryCodec.readSnapshot(database.appMetadataDao())
            assertEquals(listOf(fitness.id), persisted.customCategories.map { it.id })
            assertEquals(mapOf("cultfit" to fitness.key), persisted.merchantRules)
        }

    @Test
    fun customCategoryStore_preHydrationClearAllAndSubsequentAdd_replacesPersistedSnapshot() =
        runBlocking {
            val pets = PassbookCustomCategory("pets_1", "Pets", 1_000L, 1_000L)
            PassbookCustomCategoryCodec.writeSnapshot(
                appMetadataDao = database.appMetadataDao(),
                customCategories = listOf(pets),
                merchantRules = mapOf("petco" to pets.key),
                nowMillis = 1_000L,
            )

            val readGate = CompletableDeferred<Unit>()
            val gatedDao = GatedAppMetadataDao(database.appMetadataDao(), readGate)
            val store =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = gatedDao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { 2_000L },
                    idGenerator = { "fresh1" },
                )

            store.clearAll()
            val added = store.addCustomCategory("Hobbies") as PassbookCustomCategoryCreateResult.Created
            readGate.complete(Unit)
            store.awaitPendingWrites()

            assertEquals(listOf(added.category.id), store.customCategories.value.map { it.id })
            assertTrue(store.merchantRules.value.isEmpty())

            val persisted = PassbookCustomCategoryCodec.readSnapshot(database.appMetadataDao())
            assertEquals(listOf(added.category.id), persisted.customCategories.map { it.id })
            assertTrue(persisted.merchantRules.isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun budgetStore_serializesWritesAndDefersStaleObserveAllAndMetadataEmissions() =
        runBlocking {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val allowFirstWriteToFinish = CompletableDeferred<Unit>()
            val fakeBudgetDao =
                ControlledFakeMonthlyBudgetDao(
                    onBeforeFirstUpsert = {
                        firstWriteStarted.complete(Unit)
                        allowFirstWriteToFinish.await()
                    },
                )
            val fakeMetadataDao = ControlledFakeAppMetadataDao()
            val store =
                RoomPassbookBudgetStore(
                    dao = fakeBudgetDao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { 1_800_000_000_000L },
                    appMetadataDao = fakeMetadataDao,
                )

            val diningScope = PassbookMonthlyBudgetEntity.categoryScopeKey("DINING")
            store.setBudget(diningScope, "2026-11", 100_000L)
            firstWriteStarted.await()

            store.dismissAlert(diningScope, "2026-11", BudgetAlertLevel.WARNING_80)
            store.setBudgetAlertNotificationsEnabled(false)
            store.setBudget(PassbookMonthlyBudgetEntity.SCOPE_OVERALL, "", 500_000L)

            fakeBudgetDao.emitStaleSnapshot(
                listOf(
                    PassbookMonthlyBudgetEntity(
                        scopeKey = diningScope,
                        yearMonth = "2026-11",
                        limitPaise = 100_000L,
                        dismissedAlertLevel = null,
                        updatedAtEpochMillis = 1_800_000_000_000L,
                    ),
                ),
            )
            fakeMetadataDao.emitStaleValue(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED, "true")

            assertEquals(
                BudgetAlertLevel.WARNING_80,
                store.budgets.value
                    .first { it.scopeKey == diningScope }
                    .dismissedAlertLevel,
            )
            assertFalse(store.budgetAlertNotificationsEnabled.value)

            allowFirstWriteToFinish.complete(Unit)
            store.awaitPendingWrites()

            val persistedBudgets = fakeBudgetDao.getAllSnapshot()
            assertEquals(2, persistedBudgets.size)
            assertEquals(
                BudgetAlertLevel.WARNING_80.name,
                persistedBudgets.first { it.scopeKey == diningScope }.dismissedAlertLevel,
            )
            assertEquals("false", fakeMetadataDao.getByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED)?.metadataValue)
            assertFalse(store.budgetAlertNotificationsEnabled.value)

            store.clearBudget(diningScope, "2026-11")
            store.awaitPendingWrites()
            assertEquals(1, fakeBudgetDao.getAllSnapshot().size)

            // Erasure skips in-flight pre-erasure write
            val erasureWriteStarted = CompletableDeferred<Unit>()
            val allowErasureWrite = CompletableDeferred<Unit>()
            fakeBudgetDao.pauseNextUpsert {
                erasureWriteStarted.complete(Unit)
                allowErasureWrite.await()
            }
            store.setBudget(diningScope, "2026-12", 250_000L)
            erasureWriteStarted.await()
            store.setBudget(diningScope, "2027-01", 300_000L)
            fakeBudgetDao.clearAll()
            fakeMetadataDao.deleteByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED)
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            allowErasureWrite.complete(Unit)
            store.awaitPendingWrites()

            assertTrue(store.budgets.value.isEmpty())
            assertTrue(store.budgetAlertNotificationsEnabled.value)
            assertNull(fakeBudgetDao.getAllSnapshot().firstOrNull { it.yearMonth == "2027-01" })
        }

    @Test
    fun budgetStore_preHydrationClearBudgetsForScope_deletesRecurringAndMonthSpecificRows() =
        runBlocking {
            val budgetDao = database.passbookMonthlyBudgetDao()
            val petsScope = PassbookMonthlyBudgetEntity.categoryScopeKey("CUSTOM:pets_1")
            val otherScope = PassbookMonthlyBudgetEntity.SCOPE_OVERALL
            budgetDao.upsertAll(
                listOf(
                    PassbookMonthlyBudgetEntity(petsScope, "", 100_000L, null, 1_000L),
                    PassbookMonthlyBudgetEntity(petsScope, "2026-11", 120_000L, null, 1_000L),
                    PassbookMonthlyBudgetEntity(petsScope, "2026-12", 140_000L, null, 1_000L),
                    PassbookMonthlyBudgetEntity(otherScope, "", 500_000L, null, 1_000L),
                ),
            )

            val store =
                RoomPassbookBudgetStore(
                    dao = budgetDao,
                    ioDispatcher = Dispatchers.IO,
                    appMetadataDao = database.appMetadataDao(),
                )
            store.clearBudgetsForScope(petsScope)
            store.awaitPendingWrites()

            val remaining = budgetDao.getAllSnapshot()
            assertEquals(1, remaining.size)
            assertEquals(otherScope, remaining.single().scopeKey)
        }

    @Test
    @Suppress("LongMethod")
    fun categoryOverrideStore_serializesWritesSynchronizesMapsAndDefersStaleEmissions() =
        runBlocking {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val allowFirstWriteToFinish = CompletableDeferred<Unit>()
            val fakeDao =
                ControlledFakeCategoryOverrideDao(
                    onBeforeFirstUpsert = {
                        firstWriteStarted.complete(Unit)
                        allowFirstWriteToFinish.await()
                    },
                )
            val store =
                RoomPassbookCategoryOverrideStore(
                    context = context,
                    dao = fakeDao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { 1_800_000_000_000L },
                    legacyPrefsName = "test_n257_override_concurrency_${System.nanoTime()}",
                )

            val petsKey = PassbookCategoryKey.custom("pets_1")
            val diningKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
            store.setCategoryKeyOverride("txn-1", diningKey)
            firstWriteStarted.await()

            store.setCategoryKeyOverride("txn-1", petsKey)
            store.setCategoryKeyOverride("txn-2", PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL))

            fakeDao.emitStaleSnapshot(
                listOf(
                    PassbookCategoryOverrideEntity("txn-1", diningKey.rawKey, 1_800_000_000_000L),
                ),
            )

            assertEquals(petsKey, store.keyOverrides.value["txn-1"])
            assertNull(store.overrides.value["txn-1"])
            assertEquals(PassbookExpenseCategory.TRAVEL, store.overrides.value["txn-2"])

            allowFirstWriteToFinish.complete(Unit)
            store.awaitPendingWrites()

            assertEquals(petsKey.rawKey, fakeDao.getAllSnapshot().first { it.transactionId == "txn-1" }.categoryName)
            assertEquals(PassbookExpenseCategory.TRAVEL, store.overrides.value["txn-2"])

            store.clearCategoryKeyOverridesForCategory(petsKey)
            store.awaitPendingWrites()
            assertNull(fakeDao.getAllSnapshot().firstOrNull { it.transactionId == "txn-1" })
            assertNull(store.keyOverrides.value["txn-1"])
            assertEquals(PassbookExpenseCategory.TRAVEL, store.overrides.value["txn-2"])
        }

    @Test
    fun categoryOverrideStore_preHydrationBulkDeleteAndErasureCoordination() =
        runBlocking {
            val overrideDao = database.passbookCategoryOverrideDao()
            val petsKey = PassbookCategoryKey.custom("pets_1")
            overrideDao.upsertAll(
                listOf(
                    PassbookCategoryOverrideEntity("txn-p1", petsKey.rawKey, 1_000L),
                    PassbookCategoryOverrideEntity("txn-p2", petsKey.rawKey, 1_000L),
                    PassbookCategoryOverrideEntity("txn-t1", PassbookExpenseCategory.TRAVEL.name, 1_000L),
                ),
            )

            val store =
                RoomPassbookCategoryOverrideStore(
                    context = context,
                    dao = overrideDao,
                    ioDispatcher = Dispatchers.IO,
                    legacyPrefsName = "test_n257_override_prehydration_${System.nanoTime()}",
                )
            store.clearCategoryKeyOverridesForCategory(petsKey)
            store.awaitPendingWrites()

            val remaining = overrideDao.getAllSnapshot()
            assertEquals(listOf("txn-t1"), remaining.map { it.transactionId })

            // Verify erasure clears in-memory state cleanly
            overrideDao.clearAll()
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertTrue(store.keyOverrides.value.isEmpty())
            assertTrue(store.overrides.value.isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun viewModel_deleteCustomCategoryBeforeHydration_removesCategoryRulesOverridesAndAllBudgets() =
        runBlocking {
            val pets = PassbookCustomCategory("pets_1", "Pets", 1_000L, 1_000L)
            val fitness = PassbookCustomCategory("fitness_1", "Fitness", 1_000L, 1_000L)
            val petsScope = PassbookMonthlyBudgetEntity.categoryScopeKey(pets.key.rawKey)
            val fitnessScope = PassbookMonthlyBudgetEntity.categoryScopeKey(fitness.key.rawKey)

            PassbookCustomCategoryCodec.writeSnapshot(
                appMetadataDao = database.appMetadataDao(),
                customCategories = listOf(pets, fitness),
                merchantRules =
                    mapOf(
                        "petco" to pets.key,
                        "cultfit" to fitness.key,
                    ),
                nowMillis = 1_000L,
            )
            database.passbookCategoryOverrideDao().upsertAll(
                listOf(
                    PassbookCategoryOverrideEntity("txn-pet-1", pets.key.rawKey, 1_000L),
                    PassbookCategoryOverrideEntity("txn-pet-2", pets.key.rawKey, 1_000L),
                    PassbookCategoryOverrideEntity("txn-fit-1", fitness.key.rawKey, 1_000L),
                ),
            )
            database.passbookMonthlyBudgetDao().upsertAll(
                listOf(
                    PassbookMonthlyBudgetEntity(petsScope, "", 100_000L, null, 1_000L),
                    PassbookMonthlyBudgetEntity(petsScope, "2026-11", 120_000L, null, 1_000L),
                    PassbookMonthlyBudgetEntity(petsScope, "2026-12", 150_000L, null, 1_000L),
                    PassbookMonthlyBudgetEntity(fitnessScope, "2026-11", 200_000L, null, 1_000L),
                ),
            )

            val readGate = CompletableDeferred<Unit>()
            val customCategoryStore =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = GatedAppMetadataDao(database.appMetadataDao(), readGate),
                    ioDispatcher = Dispatchers.IO,
                )
            val categoryOverrideStore =
                RoomPassbookCategoryOverrideStore(
                    context = context,
                    dao = database.passbookCategoryOverrideDao(),
                    ioDispatcher = Dispatchers.IO,
                    legacyPrefsName = "test_n257_vm_${System.nanoTime()}",
                )
            val budgetStore =
                RoomPassbookBudgetStore(
                    dao = database.passbookMonthlyBudgetDao(),
                    ioDispatcher = Dispatchers.IO,
                    appMetadataDao = database.appMetadataDao(),
                )

            val viewModel =
                PassbookViewModel(
                    repository = OfflinePassbookRepository(database.passbookDao()),
                    engine = PassbookLedgerEngine(),
                    financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                    categoryOverrideStore = categoryOverrideStore,
                    customCategoryStore = customCategoryStore,
                    budgetStore = budgetStore,
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                    defaultDispatcher = Dispatchers.Unconfined,
                )

            // Delete custom category BEFORE hydration finishes
            viewModel.deleteCustomCategory(pets.id)

            readGate.complete(Unit)
            customCategoryStore.awaitPendingWrites()
            categoryOverrideStore.awaitPendingWrites()
            budgetStore.awaitPendingWrites()

            val persistedCategories = PassbookCustomCategoryCodec.readSnapshot(database.appMetadataDao())
            assertEquals(listOf(fitness.id), persistedCategories.customCategories.map { it.id })
            assertEquals(mapOf("cultfit" to fitness.key), persistedCategories.merchantRules)

            val persistedOverrides = database.passbookCategoryOverrideDao().getAllSnapshot()
            assertEquals(listOf("txn-fit-1"), persistedOverrides.map { it.transactionId })

            val persistedBudgets = database.passbookMonthlyBudgetDao().getAllSnapshot()
            assertEquals(1, persistedBudgets.size)
            assertEquals(fitnessScope, persistedBudgets.single().scopeKey)
        }
}

private class GatedAppMetadataDao(
    private val delegate: AppMetadataDao,
    private val readGate: CompletableDeferred<Unit>,
) : AppMetadataDao by delegate {
    override suspend fun getByKey(key: String): AppMetadataEntity? {
        readGate.await()
        return delegate.getByKey(key)
    }
}

private class ControlledFakeMonthlyBudgetDao(
    private val onBeforeFirstUpsert: suspend () -> Unit = {},
) : PassbookMonthlyBudgetDao {
    private val lock = Any()
    private val rows = LinkedHashMap<Pair<String, String>, PassbookMonthlyBudgetEntity>()
    private val emissions = MutableSharedFlow<List<PassbookMonthlyBudgetEntity>>(replay = 1)
    private var firstUpsertHandled = false
    private var nextUpsertHook: (suspend () -> Unit)? = null

    init {
        emissions.tryEmit(emptyList())
    }

    fun pauseNextUpsert(hook: suspend () -> Unit) {
        synchronized(lock) {
            nextUpsertHook = hook
        }
    }

    suspend fun emitStaleSnapshot(snapshot: List<PassbookMonthlyBudgetEntity>) {
        emissions.emit(snapshot)
    }

    override fun observeAll(): Flow<List<PassbookMonthlyBudgetEntity>> = emissions.asSharedFlow()

    override suspend fun getAllSnapshot(): List<PassbookMonthlyBudgetEntity> = synchronized(lock) { rows.values.toList() }

    override suspend fun getForYearMonthAndRecurring(yearMonth: String): List<PassbookMonthlyBudgetEntity> =
        synchronized(lock) {
            rows.values
                .filter { it.yearMonth == yearMonth || it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH }
                .sortedWith(compareByDescending<PassbookMonthlyBudgetEntity> { it.yearMonth }.thenBy { it.scopeKey })
        }

    override suspend fun getForYearMonthsAndRecurring(yearMonths: List<String>): List<PassbookMonthlyBudgetEntity> =
        synchronized(lock) {
            val allowed = yearMonths.toSet()
            rows.values
                .filter {
                    it.yearMonth in allowed || it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                }.sortedWith(compareByDescending<PassbookMonthlyBudgetEntity> { it.yearMonth }.thenBy { it.scopeKey })
        }

    override suspend fun upsert(entity: PassbookMonthlyBudgetEntity) {
        val beforeHook =
            synchronized(lock) {
                if (!firstUpsertHandled) {
                    firstUpsertHandled = true
                    onBeforeFirstUpsert
                } else {
                    null
                }
            }
        beforeHook?.invoke()
        val afterHook =
            synchronized(lock) {
                val hook = nextUpsertHook
                nextUpsertHook = null
                hook
            }
        val snapshot =
            synchronized(lock) {
                rows[entity.scopeKey to entity.yearMonth] = entity
                rows.values.toList()
            }
        emissions.emit(snapshot)
        afterHook?.invoke()
    }

    override suspend fun upsertAll(entities: List<PassbookMonthlyBudgetEntity>) {
        val snapshot =
            synchronized(lock) {
                entities.forEach { rows[it.scopeKey to it.yearMonth] = it }
                rows.values.toList()
            }
        emissions.emit(snapshot)
    }

    override suspend fun deleteBudget(
        scopeKey: String,
        yearMonth: String,
    ) {
        val snapshot =
            synchronized(lock) {
                rows.remove(scopeKey to yearMonth)
                rows.values.toList()
            }
        emissions.emit(snapshot)
    }

    override suspend fun deleteBudgetsForScope(scopeKey: String) {
        val snapshot =
            synchronized(lock) {
                rows.keys.removeAll { it.first == scopeKey }
                rows.values.toList()
            }
        emissions.emit(snapshot)
    }

    override suspend fun updateDismissedAlertLevel(
        scopeKey: String,
        yearMonth: String,
        dismissedAlertLevel: String?,
        updatedAtEpochMillis: Long,
        dismissedYearMonth: String?,
    ) {
        val snapshot =
            synchronized(lock) {
                val key = scopeKey to yearMonth
                val existing = rows[key]
                if (existing != null) {
                    rows[key] =
                        existing.copy(
                            dismissedAlertLevel = dismissedAlertLevel,
                            dismissedYearMonth = dismissedYearMonth,
                            updatedAtEpochMillis = updatedAtEpochMillis,
                        )
                }
                rows.values.toList()
            }
        emissions.emit(snapshot)
    }

    override suspend fun clearAll() {
        synchronized(lock) {
            rows.clear()
        }
        emissions.emit(emptyList())
    }
}

private class ControlledFakeAppMetadataDao : AppMetadataDao {
    private val lock = Any()
    private val rows = LinkedHashMap<String, AppMetadataEntity>()
    private val emissions = MutableSharedFlow<Map<String, AppMetadataEntity>>(replay = 1)

    init {
        emissions.tryEmit(emptyMap())
    }

    suspend fun emitStaleValue(
        key: String,
        value: String,
    ) {
        emissions.emit(
            mapOf(
                key to
                    AppMetadataEntity(
                        metadataKey = key,
                        metadataValue = value,
                        createdAtEpochMillis = 0L,
                        updatedAtEpochMillis = 0L,
                    ),
            ),
        )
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

private class ControlledFakeCategoryOverrideDao(
    private val onBeforeFirstUpsert: suspend () -> Unit = {},
) : PassbookCategoryOverrideDao {
    private val lock = Any()
    private val rows = LinkedHashMap<String, PassbookCategoryOverrideEntity>()
    private val emissions = MutableSharedFlow<List<PassbookCategoryOverrideEntity>>(replay = 1)
    private val upsertCounter = AtomicInteger(0)

    init {
        emissions.tryEmit(emptyList())
    }

    suspend fun emitStaleSnapshot(snapshot: List<PassbookCategoryOverrideEntity>) {
        emissions.emit(snapshot)
    }

    override fun observeAll(): Flow<List<PassbookCategoryOverrideEntity>> = emissions.asSharedFlow()

    override suspend fun getAllSnapshot(): List<PassbookCategoryOverrideEntity> = synchronized(lock) { rows.values.toList() }

    override suspend fun getByTransactionIdsChunk(transactionIds: List<String>): List<PassbookCategoryOverrideEntity> =
        synchronized(lock) {
            val idSet = transactionIds.toHashSet()
            rows.values.filter { it.transactionId in idSet }
        }

    override suspend fun upsert(entity: PassbookCategoryOverrideEntity) {
        if (upsertCounter.getAndIncrement() == 0) {
            onBeforeFirstUpsert()
        }
        val snapshot =
            synchronized(lock) {
                rows[entity.transactionId] = entity
                rows.values.toList()
            }
        emissions.emit(snapshot)
    }

    override suspend fun deleteByTransactionId(transactionId: String) {
        val snapshot =
            synchronized(lock) {
                rows.remove(transactionId)
                rows.values.toList()
            }
        emissions.emit(snapshot)
    }

    override suspend fun deleteByTransactionIdsChunk(transactionIds: List<String>) {
        val snapshot =
            synchronized(lock) {
                transactionIds.forEach { rows.remove(it) }
                rows.values.toList()
            }
        emissions.emit(snapshot)
    }

    override suspend fun deleteByCategoryName(categoryName: String) {
        val snapshot =
            synchronized(lock) {
                rows.entries.removeAll { it.value.categoryName == categoryName }
                rows.values.toList()
            }
        emissions.emit(snapshot)
    }

    override suspend fun clearAll() {
        synchronized(lock) {
            rows.clear()
        }
        emissions.emit(emptyList())
    }
}
