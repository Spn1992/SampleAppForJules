package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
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
import java.util.Locale
import java.util.UUID
import javax.inject.Singleton

/**
 * Local-only persistence for user-defined custom Passbook expense categories and exact
 * `merchantNormalized -> PassbookCategoryKey` rules.
 */
interface PassbookCustomCategoryStore {
    val customCategories: StateFlow<List<PassbookCustomCategory>>
    val merchantRules: StateFlow<Map<String, PassbookCategoryKey>>

    fun addCustomCategory(rawLabel: String): PassbookCustomCategoryCreateResult

    fun deleteCustomCategory(categoryId: String): Boolean

    fun setMerchantCategoryRule(
        merchantNormalized: String,
        categoryKey: PassbookCategoryKey?,
    )

    fun clearMerchantCategoryRule(merchantNormalized: String) {
        setMerchantCategoryRule(merchantNormalized, null)
    }

    fun clearAll()
}

class InMemoryPassbookCustomCategoryStore(
    initialCustomCategories: List<PassbookCustomCategory> = emptyList(),
    initialMerchantRules: Map<String, PassbookCategoryKey> = emptyMap(),
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = {
        UUID
            .randomUUID()
            .toString()
            .replace("-", "")
            .take(12)
    },
) : PassbookCustomCategoryStore {
    private val lock = Any()
    private val _customCategories = MutableStateFlow(initialCustomCategories.take(MAX_CUSTOM_CATEGORIES))
    override val customCategories: StateFlow<List<PassbookCustomCategory>> = _customCategories.asStateFlow()

    private val _merchantRules = MutableStateFlow(sanitizeMerchantRules(initialMerchantRules))
    override val merchantRules: StateFlow<Map<String, PassbookCategoryKey>> = _merchantRules.asStateFlow()

    override fun addCustomCategory(rawLabel: String): PassbookCustomCategoryCreateResult =
        synchronized(lock) {
            val validation = validateNewCustomCategory(rawLabel, _customCategories.value)
            if (validation != null) {
                return@synchronized PassbookCustomCategoryCreateResult.Invalid(validation)
            }
            val now = clockMillis()
            val normalizedLabel = normalizeCustomCategoryLabel(rawLabel)
            val created =
                PassbookCustomCategory(
                    id = generateUniqueCustomCategoryId(normalizedLabel, _customCategories.value, idGenerator),
                    label = normalizedLabel,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            _customCategories.value = _customCategories.value + created
            PassbookCustomCategoryCreateResult.Created(created)
        }

    override fun deleteCustomCategory(categoryId: String): Boolean =
        synchronized(lock) {
            val trimmedId = categoryId.trim()
            if (trimmedId.isEmpty()) return@synchronized false
            val current = _customCategories.value
            val nextCategories = current.filterNot { it.id == trimmedId }
            if (nextCategories.size == current.size) return@synchronized false
            val targetKey = PassbookCategoryKey.custom(trimmedId)
            _customCategories.value = nextCategories
            _merchantRules.value = _merchantRules.value.filterValues { it != targetKey }
            true
        }

    override fun setMerchantCategoryRule(
        merchantNormalized: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        val normalizedMerchant = normalizeMerchantRuleKey(merchantNormalized)
        if (normalizedMerchant.isEmpty()) return
        synchronized(lock) {
            _merchantRules.value =
                updateMerchantRuleMap(
                    current = _merchantRules.value,
                    merchantNormalized = normalizedMerchant,
                    categoryKey = categoryKey,
                    validCustomIds = _customCategories.value.mapTo(HashSet()) { it.id },
                )
        }
    }

    override fun clearAll() {
        synchronized(lock) {
            _customCategories.value = emptyList()
            _merchantRules.value = emptyMap()
        }
    }
}

/**
 * Encrypted Room-backed implementation of [PassbookCustomCategoryStore] storing versioned JSON
 * inside SQLCipher's existing `app_metadata` table via [AppMetadataDao].
 */
class RoomPassbookCustomCategoryStore(
    private val appMetadataDao: AppMetadataDao,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = {
        UUID
            .randomUUID()
            .toString()
            .replace("-", "")
            .take(12)
    },
) : PassbookCustomCategoryStore {
    private val lock = Any()
    private val persistScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val persistMutex = Mutex()
    private var hasLocalMutation: Boolean = false
    private var lastPersistJob: Job? = null

    private val _customCategories = MutableStateFlow<List<PassbookCustomCategory>>(emptyList())
    override val customCategories: StateFlow<List<PassbookCustomCategory>> = _customCategories.asStateFlow()

    private val _merchantRules = MutableStateFlow<Map<String, PassbookCategoryKey>>(emptyMap())
    override val merchantRules: StateFlow<Map<String, PassbookCategoryKey>> = _merchantRules.asStateFlow()

    private val erasureListener: () -> Unit = {
        clearAll()
    }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
        val initialJob =
            persistScope.launch {
                runCatching {
                    persistMutex.withLock {
                        val persisted = PassbookCustomCategoryCodec.readSnapshot(appMetadataDao)
                        synchronized(lock) {
                            if (!hasLocalMutation) {
                                _customCategories.value = persisted.customCategories
                                _merchantRules.value = persisted.merchantRules
                            }
                        }
                    }
                }
            }
        synchronized(lock) {
            lastPersistJob = initialJob
        }
    }

    internal suspend fun awaitPendingWrites() {
        val job = synchronized(lock) { lastPersistJob }
        job?.join()
    }

    override fun addCustomCategory(rawLabel: String): PassbookCustomCategoryCreateResult =
        synchronized(lock) {
            val validation = validateNewCustomCategory(rawLabel, _customCategories.value)
            if (validation != null) {
                return@synchronized PassbookCustomCategoryCreateResult.Invalid(validation)
            }
            val now = clockMillis()
            val normalizedLabel = normalizeCustomCategoryLabel(rawLabel)
            val created =
                PassbookCustomCategory(
                    id = generateUniqueCustomCategoryId(normalizedLabel, _customCategories.value, idGenerator),
                    label = normalizedLabel,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            hasLocalMutation = true
            val nextCategories = _customCategories.value + created
            _customCategories.value = nextCategories
            schedulePersist(nextCategories, _merchantRules.value)
            PassbookCustomCategoryCreateResult.Created(created)
        }

    override fun deleteCustomCategory(categoryId: String): Boolean =
        synchronized(lock) {
            val trimmedId = categoryId.trim()
            if (trimmedId.isEmpty()) return@synchronized false
            val current = _customCategories.value
            val nextCategories = current.filterNot { it.id == trimmedId }
            if (nextCategories.size == current.size) return@synchronized false
            val targetKey = PassbookCategoryKey.custom(trimmedId)
            val nextRules = _merchantRules.value.filterValues { it != targetKey }
            hasLocalMutation = true
            _customCategories.value = nextCategories
            _merchantRules.value = nextRules
            schedulePersist(nextCategories, nextRules)
            true
        }

    override fun setMerchantCategoryRule(
        merchantNormalized: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        val normalizedMerchant = normalizeMerchantRuleKey(merchantNormalized)
        if (normalizedMerchant.isEmpty()) return
        synchronized(lock) {
            val nextRules =
                updateMerchantRuleMap(
                    current = _merchantRules.value,
                    merchantNormalized = normalizedMerchant,
                    categoryKey = categoryKey,
                    validCustomIds = _customCategories.value.mapTo(HashSet()) { it.id },
                )
            if (nextRules == _merchantRules.value) return
            hasLocalMutation = true
            _merchantRules.value = nextRules
            schedulePersist(_customCategories.value, nextRules)
        }
    }

    override fun clearAll() {
        synchronized(lock) {
            hasLocalMutation = true
            _customCategories.value = emptyList()
            _merchantRules.value = emptyMap()
            val previousJob = lastPersistJob
            lastPersistJob =
                persistScope.launch {
                    previousJob?.join()
                    persistMutex.withLock {
                        runCatching {
                            PassbookCustomCategoryCodec.clearSnapshot(appMetadataDao)
                        }
                    }
                }
        }
    }

    private fun schedulePersist(
        categories: List<PassbookCustomCategory>,
        rules: Map<String, PassbookCategoryKey>,
    ) {
        val previousJob = lastPersistJob
        lastPersistJob =
            persistScope.launch {
                previousJob?.join()
                persistMutex.withLock {
                    runCatching {
                        PassbookCustomCategoryCodec.writeSnapshot(
                            appMetadataDao = appMetadataDao,
                            customCategories = categories,
                            merchantRules = rules,
                            nowMillis = clockMillis(),
                        )
                    }
                }
            }
    }
}

private fun validateNewCustomCategory(
    rawLabel: String,
    existing: List<PassbookCustomCategory>,
): PassbookCustomCategoryValidationError? {
    val normalized = normalizeCustomCategoryLabel(rawLabel)
    if (normalized.isEmpty()) return PassbookCustomCategoryValidationError.EMPTY
    if (existing.size >= MAX_CUSTOM_CATEGORIES) return PassbookCustomCategoryValidationError.LIMIT_REACHED
    val matchesBuiltIn =
        PassbookExpenseCategory.entries.any { builtIn ->
            builtIn.label.equals(normalized, ignoreCase = true) ||
                builtIn.name.equals(normalized, ignoreCase = true)
        }
    if (matchesBuiltIn) return PassbookCustomCategoryValidationError.DUPLICATE
    val matchesExisting = existing.any { it.label.equals(normalized, ignoreCase = true) }
    if (matchesExisting) return PassbookCustomCategoryValidationError.DUPLICATE
    return null
}

private fun generateUniqueCustomCategoryId(
    label: String,
    existing: List<PassbookCustomCategory>,
    idGenerator: () -> String,
): String {
    val slug =
        label
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(18)
    val existingIds = existing.mapTo(HashSet(existing.size)) { it.id }
    val suffix = idGenerator().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "").ifEmpty { "cat" }
    val candidate = if (slug.isNotEmpty()) "${slug}_$suffix" else suffix
    if (candidate !in existingIds) return candidate
    var counter = 2
    while ("${candidate}_$counter" in existingIds) {
        counter += 1
    }
    return "${candidate}_$counter"
}

private fun sanitizeMerchantRules(rules: Map<String, PassbookCategoryKey>): Map<String, PassbookCategoryKey> {
    if (rules.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, PassbookCategoryKey>()
    rules.entries.take(MAX_MERCHANT_CATEGORY_RULES).forEach { (merchant, key) ->
        val normalizedMerchant = normalizeMerchantRuleKey(merchant)
        val parsedKey = PassbookCategoryKey.fromPersistedOrNull(key.rawKey)
        if (normalizedMerchant.isNotEmpty() && parsedKey != null) {
            result[normalizedMerchant] = parsedKey
        }
    }
    return result
}

private fun updateMerchantRuleMap(
    current: Map<String, PassbookCategoryKey>,
    merchantNormalized: String,
    categoryKey: PassbookCategoryKey?,
    validCustomIds: Set<String>,
): Map<String, PassbookCategoryKey> {
    if (categoryKey == null) {
        return current - merchantNormalized
    }
    val customId = categoryKey.customIdOrNull
    if (customId != null && customId !in validCustomIds) {
        return current
    }
    val updated = LinkedHashMap(current)
    updated.remove(merchantNormalized)
    while (updated.size >= MAX_MERCHANT_CATEGORY_RULES) {
        val oldestKey = updated.keys.firstOrNull() ?: break
        updated.remove(oldestKey)
    }
    updated[merchantNormalized] = categoryKey
    return updated
}

internal object PassbookCustomCategoryStoreRegistry :
    PassbookStoreRegistry<PassbookCustomCategoryStore>(
        createFallback = { InMemoryPassbookCustomCategoryStore() },
        onEraseFallback = { store -> store.clearAll() },
    )

@Module
@InstallIn(SingletonComponent::class)
object PassbookCustomCategoryModule {
    @Provides
    @Singleton
    fun providePassbookCustomCategoryStore(
        @ApplicationContext context: Context,
        appMetadataDao: AppMetadataDao,
    ): PassbookCustomCategoryStore =
        RoomPassbookCustomCategoryStore(
            appMetadataDao = appMetadataDao,
        ).also { store ->
            PassbookCustomCategoryStoreRegistry.register(context, store)
        }
}
