package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Singleton

/**
 * Local-only persistence for per-transaction Passbook expense category overrides
 * (`transactionId -> PassbookCategoryKey`, supporting both built-in [PassbookExpenseCategory]
 * and user-defined custom categories).
 */
interface PassbookCategoryOverrideStore {
    val overrides: StateFlow<Map<String, PassbookExpenseCategory>>
    val keyOverrides: StateFlow<Map<String, PassbookCategoryKey>>

    fun setCategoryOverride(
        transactionId: String,
        category: PassbookExpenseCategory?,
    ) {
        setCategoryKeyOverride(transactionId, category?.let(PassbookCategoryKey::of))
    }

    fun setCategoryKeyOverride(
        transactionId: String,
        categoryKey: PassbookCategoryKey?,
    )

    fun setCategoryKeyOverrides(
        transactionIds: Set<String>,
        categoryKey: PassbookCategoryKey?,
    ) {
        applyCategoryKeyOverrides(transactionIds.associateWith { categoryKey })
    }

    fun applyCategoryKeyOverrides(updates: Map<String, PassbookCategoryKey?>) {
        updates.forEach { (transactionId, categoryKey) ->
            setCategoryKeyOverride(transactionId, categoryKey)
        }
    }

    fun clearCategoryOverride(transactionId: String) {
        setCategoryKeyOverride(transactionId, null)
    }

    fun clearCategoryKeyOverridesForCategory(categoryKey: PassbookCategoryKey)
}

class InMemoryPassbookCategoryOverrideStore(
    initialOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
    initialKeyOverrides: Map<String, PassbookCategoryKey> =
        initialOverrides.mapValues { (_, category) -> PassbookCategoryKey.of(category) },
) : PassbookCategoryOverrideStore {
    private val _keyOverrides = MutableStateFlow(initialKeyOverrides)
    override val keyOverrides: StateFlow<Map<String, PassbookCategoryKey>> = _keyOverrides.asStateFlow()

    private val _overrides = MutableStateFlow(extractBuiltInOverrides(initialKeyOverrides))
    override val overrides: StateFlow<Map<String, PassbookExpenseCategory>> = _overrides.asStateFlow()

    override fun setCategoryKeyOverride(
        transactionId: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        if (transactionId.isBlank()) return
        applyCategoryKeyOverrides(mapOf(transactionId to categoryKey))
    }

    override fun applyCategoryKeyOverrides(updates: Map<String, PassbookCategoryKey?>) {
        val sanitized = updates.filterKeys { it.isNotBlank() }
        if (sanitized.isEmpty()) return
        val nextKeys = LinkedHashMap(_keyOverrides.value)
        sanitized.forEach { (transactionId, categoryKey) ->
            if (categoryKey == null) {
                nextKeys.remove(transactionId)
            } else {
                nextKeys[transactionId] = categoryKey
            }
        }
        _keyOverrides.value = nextKeys
        _overrides.value = extractBuiltInOverrides(nextKeys)
    }

    override fun clearCategoryKeyOverridesForCategory(categoryKey: PassbookCategoryKey) {
        val nextKeys = _keyOverrides.value.filterValues { it != categoryKey }
        if (nextKeys.size == _keyOverrides.value.size) return
        _keyOverrides.value = nextKeys
        _overrides.value = extractBuiltInOverrides(nextKeys)
    }

    fun clearAllInMemory() {
        _keyOverrides.value = emptyMap()
        _overrides.value = emptyMap()
    }
}

/**
 * Encrypted Room-backed implementation of [PassbookCategoryOverrideStore] persisting category
 * overrides inside SQLCipher (`passbook_category_overrides`).
 *
 * Performs a one-time idempotent migration of any legacy plaintext `passbook_category_overrides`
 * SharedPreferences entries into Room and deletes the legacy plaintext preferences file so no
 * financial category metadata remains on disk in plaintext.
 */
class RoomPassbookCategoryOverrideStore(
    context: Context,
    private val dao: PassbookCategoryOverrideDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val legacyPrefsName: String = LEGACY_PREFS_NAME,
) : PassbookCategoryOverrideStore {
    private val appContext: Context = context.applicationContext
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val persistMutex = Mutex()
    private val migrationCompleted = AtomicBoolean(false)
    private var lastPersistJob: Job? = null
    private var pendingWriteCount: Int = 0
    private var writeGeneration: Long = 0L
    private var erasureGeneration: Long = 0L
    private var hasDeferredSnapshot: Boolean = false

    private val _keyOverrides = MutableStateFlow<Map<String, PassbookCategoryKey>>(emptyMap())
    override val keyOverrides: StateFlow<Map<String, PassbookCategoryKey>> = _keyOverrides.asStateFlow()
    private val _overrides = MutableStateFlow<Map<String, PassbookExpenseCategory>>(emptyMap())
    override val overrides: StateFlow<Map<String, PassbookExpenseCategory>> = _overrides.asStateFlow()

    private val erasureListener: () -> Unit = {
        synchronized(lock) {
            erasureGeneration++
            writeGeneration++
            hasDeferredSnapshot = false
            _keyOverrides.value = emptyMap()
            _overrides.value = emptyMap()
        }
    }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
        val migrationJob =
            scope.launch {
                persistMutex.withLock {
                    migrateLegacySharedPreferencesLocked()
                }
            }
        synchronized(lock) {
            lastPersistJob = migrationJob
        }
        scope.launch {
            migrationJob.join()
            dao.observeAll().collect { entities ->
                val observedGeneration =
                    synchronized(lock) {
                        if (pendingWriteCount > 0) {
                            hasDeferredSnapshot = true
                            return@collect
                        }
                        writeGeneration
                    }
                if (observedGeneration == 0L) {
                    val mappedKeys = entities.toCategoryKeyMap()
                    val mappedBuiltIns = extractBuiltInOverrides(mappedKeys)
                    synchronized(lock) {
                        if (pendingWriteCount == 0 && writeGeneration == 0L) {
                            _keyOverrides.value = mappedKeys
                            _overrides.value = mappedBuiltIns
                        }
                    }
                } else {
                    val freshEntities =
                        try {
                            persistMutex.withLock { dao.getAllSnapshot() }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            return@collect
                        }
                    val mappedKeys = freshEntities.toCategoryKeyMap()
                    val mappedBuiltIns = extractBuiltInOverrides(mappedKeys)
                    synchronized(lock) {
                        if (pendingWriteCount == 0 && writeGeneration == observedGeneration) {
                            _keyOverrides.value = mappedKeys
                            _overrides.value = mappedBuiltIns
                        }
                    }
                }
            }
        }
    }

    internal suspend fun awaitPendingWrites() {
        while (true) {
            val job = synchronized(lock) { lastPersistJob } ?: return
            job.join()
            val currentJob = synchronized(lock) { lastPersistJob }
            if (currentJob === job) return
        }
    }

    override fun setCategoryKeyOverride(
        transactionId: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        if (transactionId.isBlank()) return
        applyCategoryKeyOverrides(mapOf(transactionId to categoryKey))
    }

    override fun applyCategoryKeyOverrides(updates: Map<String, PassbookCategoryKey?>) {
        val sanitized = updates.filterKeys { it.isNotBlank() }
        if (sanitized.isEmpty()) return
        synchronized(lock) {
            val nextKeys = LinkedHashMap(_keyOverrides.value)
            val now = clockMillis()
            val toUpsert = ArrayList<PassbookCategoryOverrideEntity>()
            val toDelete = ArrayList<String>()
            sanitized.forEach { (transactionId, categoryKey) ->
                if (categoryKey == null) {
                    nextKeys.remove(transactionId)
                    toDelete.add(transactionId)
                } else {
                    nextKeys[transactionId] = categoryKey
                    toUpsert.add(
                        PassbookCategoryOverrideEntity(
                            transactionId = transactionId,
                            categoryName = categoryKey.rawKey,
                            updatedAtEpochMillis = now,
                        ),
                    )
                }
            }
            _keyOverrides.value = nextKeys
            _overrides.value = extractBuiltInOverrides(nextKeys)
            writeGeneration++
            enqueuePersistLocked {
                if (toUpsert.isNotEmpty()) {
                    dao.upsertAll(toUpsert)
                }
                toDelete.forEach { txnId ->
                    dao.deleteByTransactionId(txnId)
                }
            }
        }
    }

    override fun clearCategoryKeyOverridesForCategory(categoryKey: PassbookCategoryKey) {
        synchronized(lock) {
            val nextKeys = _keyOverrides.value.filterValues { it != categoryKey }
            if (nextKeys.size != _keyOverrides.value.size) {
                _keyOverrides.value = nextKeys
                _overrides.value = extractBuiltInOverrides(nextKeys)
            }
            writeGeneration++
            enqueuePersistLocked {
                dao.deleteByCategoryName(categoryKey.rawKey)
            }
        }
    }

    /**
     * One-time idempotent migration from legacy plaintext SharedPreferences into encrypted Room,
     * followed by deletion of the legacy SharedPreferences file. Safe to call directly in tests.
     */
    suspend fun migrateLegacySharedPreferencesIfNeeded() {
        withContext(ioDispatcher) {
            persistMutex.withLock {
                migrateLegacySharedPreferencesLocked()
            }
        }
    }

    private suspend fun migrateLegacySharedPreferencesLocked() {
        if (!migrationCompleted.compareAndSet(false, true)) return
        if (!LegacyPassbookPrefsCleaner.shouldInspectLegacySharedPreferences(appContext, legacyPrefsName)) {
            return
        }

        val legacyPrefs = appContext.getSharedPreferences(legacyPrefsName, Context.MODE_PRIVATE)
        val entries = legacyPrefs.all
        if (entries.isNotEmpty()) {
            val existingIds = dao.getAllSnapshot().mapTo(HashSet()) { it.transactionId }
            val now = clockMillis()
            val toInsert =
                entries.mapNotNull { (txnId, rawValue) ->
                    if (txnId.isBlank() || txnId in existingIds) return@mapNotNull null
                    val parsed =
                        PassbookExpenseCategory.fromPersistedNameOrNull(rawValue as? String)
                            ?: return@mapNotNull null
                    PassbookCategoryOverrideEntity(
                        transactionId = txnId,
                        categoryName = parsed.name,
                        updatedAtEpochMillis = now,
                    )
                }
            if (toInsert.isNotEmpty()) {
                dao.upsertAll(toInsert)
            }
        }
        LegacyPassbookPrefsCleaner.deleteLegacySharedPreferencesFile(appContext, legacyPrefsName)
    }

    private fun enqueuePersistLocked(operation: suspend () -> Unit) {
        pendingWriteCount++
        val enqueuedErasureGeneration = erasureGeneration
        val previousJob = lastPersistJob
        lastPersistJob =
            scope.launch {
                previousJob?.join()
                persistMutex.withLock {
                    try {
                        val isStaleAfterErasure =
                            synchronized(lock) { erasureGeneration != enqueuedErasureGeneration }
                        if (!isStaleAfterErasure) {
                            operation()
                        }
                    } finally {
                        refreshDeferredSnapshotLocked()
                    }
                }
            }
    }

    private suspend fun refreshDeferredSnapshotLocked() {
        val refreshGeneration =
            synchronized(lock) {
                pendingWriteCount = (pendingWriteCount - 1).coerceAtLeast(0)
                if (pendingWriteCount == 0 && hasDeferredSnapshot) {
                    hasDeferredSnapshot = false
                    writeGeneration
                } else {
                    null
                }
            } ?: return

        val freshEntities =
            try {
                dao.getAllSnapshot()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        if (freshEntities != null) {
            val mappedKeys = freshEntities.toCategoryKeyMap()
            val mappedBuiltIns = extractBuiltInOverrides(mappedKeys)
            synchronized(lock) {
                if (pendingWriteCount == 0 && writeGeneration == refreshGeneration) {
                    _keyOverrides.value = mappedKeys
                    _overrides.value = mappedBuiltIns
                }
            }
        }
    }

    companion object {
        const val LEGACY_PREFS_NAME: String = "passbook_category_overrides"
    }
}

private fun List<PassbookCategoryOverrideEntity>.toCategoryKeyMap(): Map<String, PassbookCategoryKey> {
    val mappedKeys = LinkedHashMap<String, PassbookCategoryKey>(size)
    for (entity in this) {
        val parsed = PassbookCategoryKey.fromPersistedOrNull(entity.categoryName)
        if (entity.transactionId.isNotBlank() && parsed != null) {
            mappedKeys[entity.transactionId] = parsed
        }
    }
    return mappedKeys
}

internal object PassbookCategoryOverrideStoreRegistry :
    PassbookStoreRegistry<PassbookCategoryOverrideStore>(
        createFallback = { InMemoryPassbookCategoryOverrideStore() },
        onEraseFallback = { store -> (store as? InMemoryPassbookCategoryOverrideStore)?.clearAllInMemory() },
    )

@Module
@InstallIn(SingletonComponent::class)
object PassbookCategoryOverrideModule {
    @Provides
    @Singleton
    fun providePassbookCategoryOverrideStore(
        @ApplicationContext context: Context,
        dao: PassbookCategoryOverrideDao,
    ): PassbookCategoryOverrideStore =
        RoomPassbookCategoryOverrideStore(
            context = context,
            dao = dao,
        ).also { store ->
            PassbookCategoryOverrideStoreRegistry.register(context, store)
        }
}

private fun extractBuiltInOverrides(keyOverrides: Map<String, PassbookCategoryKey>): Map<String, PassbookExpenseCategory> {
    if (keyOverrides.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, PassbookExpenseCategory>(keyOverrides.size)
    keyOverrides.forEach { (txnId, key) ->
        val builtIn = key.builtInOrNull
        if (builtIn != null) {
            result[txnId] = builtIn
        }
    }
    return result
}
