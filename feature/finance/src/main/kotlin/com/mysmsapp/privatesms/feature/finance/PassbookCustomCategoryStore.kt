package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    private var isHydrated: Boolean = false
    private val pendingMutations = ArrayDeque<CustomCategoryMutation>()

    private val _customCategories = MutableStateFlow<List<PassbookCustomCategory>>(emptyList())
    override val customCategories: StateFlow<List<PassbookCustomCategory>> = _customCategories.asStateFlow()

    private val _merchantRules = MutableStateFlow<Map<String, PassbookCategoryKey>>(emptyMap())
    override val merchantRules: StateFlow<Map<String, PassbookCategoryKey>> = _merchantRules.asStateFlow()

    private val coordinator =
        PassbookRoomStoreCoordinator(
            ioDispatcher = ioDispatcher,
            onEraseLocked = {
                clearAllLocked()
            },
        )

    init {
        val hydrateJob =
            coordinator.enqueueStartupTask {
                runCatching {
                    hydrateLocked()
                }
            }
        coordinator.observeStream(
            flow = appMetadataDao.observeByKeys(OBSERVED_METADATA_KEYS),
            fetchSnapshot = { appMetadataDao.getByKeys(OBSERVED_METADATA_KEYS) },
            map = PassbookCustomCategoryCodec::decodeSnapshot,
            applyLocked = { snapshot ->
                _customCategories.value = snapshot.customCategories
                _merchantRules.value = snapshot.merchantRules
                isHydrated = true
            },
            waitForJob = hydrateJob,
        )
    }

    internal suspend fun awaitPendingWrites() {
        coordinator.awaitPendingWrites()
    }

    override fun addCustomCategory(rawLabel: String): PassbookCustomCategoryCreateResult =
        coordinator.withLock {
            val validation = validateNewCustomCategory(rawLabel, _customCategories.value)
            if (validation != null) {
                return@withLock PassbookCustomCategoryCreateResult.Invalid(validation)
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
            val nextCategories = _customCategories.value + created
            _customCategories.value = nextCategories
            if (!isHydrated) {
                pendingMutations.addLast(CustomCategoryMutation.AddCustomCategory(created))
            } else {
                schedulePersistLocked(nextCategories, _merchantRules.value)
            }
            PassbookCustomCategoryCreateResult.Created(created)
        }

    override fun deleteCustomCategory(categoryId: String): Boolean =
        coordinator.withLock {
            val trimmedId = categoryId.trim()
            if (trimmedId.isEmpty()) return@withLock false
            val current = _customCategories.value
            val nextCategories = current.filterNot { it.id == trimmedId }
            val removedLocally = nextCategories.size != current.size
            if (!removedLocally && isHydrated) return@withLock false
            val targetKey = PassbookCategoryKey.custom(trimmedId)
            val nextRules = _merchantRules.value.filterValues { it != targetKey }
            _customCategories.value = nextCategories
            _merchantRules.value = nextRules
            if (!isHydrated) {
                pendingMutations.addLast(CustomCategoryMutation.DeleteCustomCategory(trimmedId))
            } else {
                schedulePersistLocked(nextCategories, nextRules)
            }
            true
        }

    override fun setMerchantCategoryRule(
        merchantNormalized: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        val normalizedMerchant = normalizeMerchantRuleKey(merchantNormalized)
        if (normalizedMerchant.isEmpty()) return
        coordinator.withLock {
            val previousRules = _merchantRules.value
            val customId = categoryKey?.customIdOrNull
            val validCustomIds =
                if (!isHydrated && customId != null) {
                    _customCategories.value.mapTo(HashSet()) { it.id } + customId
                } else {
                    _customCategories.value.mapTo(HashSet()) { it.id }
                }
            val nextRules =
                updateMerchantRuleMap(
                    current = previousRules,
                    merchantNormalized = normalizedMerchant,
                    categoryKey = categoryKey,
                    validCustomIds = validCustomIds,
                )
            val changed = nextRules != previousRules
            if (changed) {
                _merchantRules.value = nextRules
            }
            if (!isHydrated) {
                pendingMutations.addLast(
                    CustomCategoryMutation.SetMerchantCategoryRule(
                        merchantNormalized = normalizedMerchant,
                        categoryKey = categoryKey,
                    ),
                )
            } else if (changed) {
                schedulePersistLocked(_customCategories.value, nextRules)
            }
        }
    }

    override fun clearAll() {
        coordinator.withLock {
            clearAllLocked()
        }
    }

    private fun clearAllLocked() {
        _customCategories.value = emptyList()
        _merchantRules.value = emptyMap()
        if (!isHydrated) {
            pendingMutations.clear()
            pendingMutations.addLast(CustomCategoryMutation.ClearAll)
        } else {
            scheduleClearLocked()
        }
    }

    private suspend fun hydrateLocked() {
        if (coordinator.withLock { isHydrated }) return
        val persisted = PassbookCustomCategoryCodec.readSnapshot(appMetadataDao)
        val replayResult =
            coordinator.withLock {
                if (isHydrated) null else replayPendingMutationsLocked(persisted)
            } ?: return
        if (replayResult.shouldClear) {
            runCatching {
                PassbookCustomCategoryCodec.clearSnapshot(appMetadataDao)
            }
        }
        if (replayResult.shouldWrite) {
            runCatching {
                PassbookCustomCategoryCodec.writeSnapshot(
                    appMetadataDao = appMetadataDao,
                    customCategories = replayResult.state.customCategories,
                    merchantRules = replayResult.state.merchantRules,
                    nowMillis = clockMillis(),
                )
            }
        }
    }

    private fun replayPendingMutationsLocked(persisted: PersistedPassbookCustomCategoryMetadata): CustomCategoryReplayResult {
        val hasClearBarrier = pendingMutations.firstOrNull() === CustomCategoryMutation.ClearAll
        var state =
            if (hasClearBarrier) {
                pendingMutations.removeFirst()
                PersistedPassbookCustomCategoryMetadata(emptyList(), emptyMap())
            } else {
                persisted
            }
        var dirty = false
        while (pendingMutations.isNotEmpty()) {
            val applied = applyCustomCategoryMutation(state, pendingMutations.removeFirst())
            state = applied.state
            if (applied.changed) {
                dirty = true
            }
        }
        _customCategories.value = state.customCategories
        _merchantRules.value = state.merchantRules
        isHydrated = true
        return CustomCategoryReplayResult(
            state = state,
            shouldClear = hasClearBarrier,
            shouldWrite = dirty,
        )
    }

    private fun schedulePersistLocked(
        categories: List<PassbookCustomCategory>,
        rules: Map<String, PassbookCategoryKey>,
    ) {
        coordinator.enqueuePersistLocked {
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

    private fun scheduleClearLocked() {
        coordinator.enqueuePersistLocked {
            runCatching {
                PassbookCustomCategoryCodec.clearSnapshot(appMetadataDao)
            }
        }
    }

    private data class CustomCategoryReplayResult(
        val state: PersistedPassbookCustomCategoryMetadata,
        val shouldClear: Boolean,
        val shouldWrite: Boolean,
    )

    companion object {
        internal val OBSERVED_METADATA_KEYS: List<String> =
            listOf(
                PassbookCustomCategoryCodec.METADATA_KEY_CUSTOM_CATEGORIES,
                PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES,
            )
    }
}

private sealed interface CustomCategoryMutation {
    data class AddCustomCategory(
        val category: PassbookCustomCategory,
    ) : CustomCategoryMutation

    data class DeleteCustomCategory(
        val categoryId: String,
    ) : CustomCategoryMutation

    data class SetMerchantCategoryRule(
        val merchantNormalized: String,
        val categoryKey: PassbookCategoryKey?,
    ) : CustomCategoryMutation

    data object ClearAll : CustomCategoryMutation
}

private data class CustomCategoryMutationApplied(
    val state: PersistedPassbookCustomCategoryMetadata,
    val changed: Boolean,
)

private fun applyCustomCategoryMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation,
): CustomCategoryMutationApplied =
    when (command) {
        is CustomCategoryMutation.AddCustomCategory -> {
            val existing = state.customCategories
            val duplicate =
                existing.any {
                    it.id == command.category.id || it.label.equals(command.category.label, ignoreCase = true)
                }
            if (duplicate || existing.size >= MAX_CUSTOM_CATEGORIES) {
                CustomCategoryMutationApplied(state = state, changed = false)
            } else {
                CustomCategoryMutationApplied(
                    state = state.copy(customCategories = existing + command.category),
                    changed = true,
                )
            }
        }

        is CustomCategoryMutation.DeleteCustomCategory -> {
            val nextCategories = state.customCategories.filterNot { it.id == command.categoryId }
            val targetKey = PassbookCategoryKey.custom(command.categoryId)
            val nextRules = state.merchantRules.filterValues { it != targetKey }
            val changed =
                nextCategories.size != state.customCategories.size ||
                    nextRules.size != state.merchantRules.size
            CustomCategoryMutationApplied(
                state =
                    PersistedPassbookCustomCategoryMetadata(
                        customCategories = nextCategories,
                        merchantRules = nextRules,
                    ),
                changed = changed,
            )
        }

        is CustomCategoryMutation.SetMerchantCategoryRule -> {
            val nextRules =
                updateMerchantRuleMap(
                    current = state.merchantRules,
                    merchantNormalized = command.merchantNormalized,
                    categoryKey = command.categoryKey,
                    validCustomIds = state.customCategories.mapTo(HashSet()) { it.id },
                )
            CustomCategoryMutationApplied(
                state = state.copy(merchantRules = nextRules),
                changed = nextRules != state.merchantRules,
            )
        }

        CustomCategoryMutation.ClearAll -> {
            CustomCategoryMutationApplied(
                state = PersistedPassbookCustomCategoryMetadata(emptyList(), emptyMap()),
                changed = state.customCategories.isNotEmpty() || state.merchantRules.isNotEmpty(),
            )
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

private val CATEGORY_SLUG_SEPARATOR_REGEX = Regex("[^a-z0-9]+")
private val CATEGORY_ID_NON_ALNUM_REGEX = Regex("[^a-z0-9]")

private fun generateUniqueCustomCategoryId(
    label: String,
    existing: List<PassbookCustomCategory>,
    idGenerator: () -> String,
): String {
    val slug =
        label
            .lowercase(Locale.ROOT)
            .replace(CATEGORY_SLUG_SEPARATOR_REGEX, "_")
            .trim('_')
            .take(18)
    val existingIds = existing.mapTo(HashSet(existing.size)) { it.id }
    val suffix = idGenerator().lowercase(Locale.ROOT).replace(CATEGORY_ID_NON_ALNUM_REGEX, "").ifEmpty { "cat" }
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
