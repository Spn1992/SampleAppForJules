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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

    fun getCategoryOverride(transactionId: String): PassbookExpenseCategory? = overrides.value[transactionId]

    fun getCategoryKeyOverride(transactionId: String): PassbookCategoryKey? = keyOverrides.value[transactionId]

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
        val nextKeys =
            if (categoryKey == null) {
                _keyOverrides.value - transactionId
            } else {
                _keyOverrides.value + (transactionId to categoryKey)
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
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val migrationCompleted = AtomicBoolean(false)
    private val _keyOverrides = MutableStateFlow<Map<String, PassbookCategoryKey>>(emptyMap())
    override val keyOverrides: StateFlow<Map<String, PassbookCategoryKey>> = _keyOverrides.asStateFlow()
    private val _overrides = MutableStateFlow<Map<String, PassbookExpenseCategory>>(emptyMap())
    override val overrides: StateFlow<Map<String, PassbookExpenseCategory>> = _overrides.asStateFlow()

    private val erasureListener: () -> Unit = {
        _keyOverrides.value = emptyMap()
        _overrides.value = emptyMap()
    }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
        scope.launch {
            migrateLegacySharedPreferencesIfNeeded()
            dao.observeAll().collect { entities ->
                val mappedKeys = LinkedHashMap<String, PassbookCategoryKey>(entities.size)
                for (entity in entities) {
                    val parsed = PassbookCategoryKey.fromPersistedOrNull(entity.categoryName)
                    if (entity.transactionId.isNotBlank() && parsed != null) {
                        mappedKeys[entity.transactionId] = parsed
                    }
                }
                _keyOverrides.value = mappedKeys
                _overrides.value = extractBuiltInOverrides(mappedKeys)
            }
        }
    }

    override fun setCategoryKeyOverride(
        transactionId: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        if (transactionId.isBlank()) return
        val nextKeys =
            if (categoryKey == null) {
                _keyOverrides.value - transactionId
            } else {
                _keyOverrides.value + (transactionId to categoryKey)
            }
        _keyOverrides.value = nextKeys
        _overrides.value = extractBuiltInOverrides(nextKeys)
        scope.launch {
            if (categoryKey == null) {
                dao.deleteByTransactionId(transactionId)
            } else {
                dao.upsert(
                    PassbookCategoryOverrideEntity(
                        transactionId = transactionId,
                        categoryName = categoryKey.rawKey,
                        updatedAtEpochMillis = clockMillis(),
                    ),
                )
            }
        }
    }

    override fun clearCategoryKeyOverridesForCategory(categoryKey: PassbookCategoryKey) {
        val matchingIds =
            _keyOverrides.value.entries
                .filter { it.value == categoryKey }
                .map { it.key }
        if (matchingIds.isEmpty()) return
        val nextKeys = _keyOverrides.value - matchingIds.toSet()
        _keyOverrides.value = nextKeys
        _overrides.value = extractBuiltInOverrides(nextKeys)
        scope.launch {
            matchingIds.forEach { txnId ->
                dao.deleteByTransactionId(txnId)
            }
        }
    }

    /**
     * One-time idempotent migration from legacy plaintext SharedPreferences into encrypted Room,
     * followed by deletion of the legacy SharedPreferences file. Safe to call directly in tests.
     */
    suspend fun migrateLegacySharedPreferencesIfNeeded() {
        if (!migrationCompleted.compareAndSet(false, true)) return
        withContext(ioDispatcher) {
            if (!LegacyPassbookPrefsCleaner.shouldInspectLegacySharedPreferences(appContext, legacyPrefsName)) {
                return@withContext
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
    }

    companion object {
        const val LEGACY_PREFS_NAME: String = "passbook_category_overrides"
    }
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
