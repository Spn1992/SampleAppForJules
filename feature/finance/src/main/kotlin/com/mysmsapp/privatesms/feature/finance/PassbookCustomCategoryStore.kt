@file:Suppress("TooManyFunctions")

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
    val merchantPatternRules: StateFlow<List<PassbookMerchantPatternRule>>
    val merchantRuleLabels: StateFlow<Map<String, String>>

    fun addCustomCategory(rawLabel: String): PassbookCustomCategoryCreateResult

    fun deleteCustomCategory(categoryId: String): Boolean

    fun setMerchantCategoryRule(
        merchantNormalized: String,
        categoryKey: PassbookCategoryKey?,
    )

    fun saveMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        categoryKey: PassbookCategoryKey,
        replacingPattern: String? = null,
        replacingMatchMode: PassbookMerchantRuleMatchMode? = null,
    ): PassbookMerchantRuleSaveResult

    fun deleteMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
    ): Boolean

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
    initialMerchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
) : PassbookCustomCategoryStore {
    private val lock = Any()
    private val _customCategories = MutableStateFlow(initialCustomCategories.take(MAX_CUSTOM_CATEGORIES))
    override val customCategories: StateFlow<List<PassbookCustomCategory>> = _customCategories.asStateFlow()

    private val _merchantRules = MutableStateFlow(sanitizeMerchantRules(initialMerchantRules))
    override val merchantRules: StateFlow<Map<String, PassbookCategoryKey>> = _merchantRules.asStateFlow()

    private val _merchantRuleLabels =
        MutableStateFlow(extractInitialMerchantRuleLabels(initialMerchantRules, _merchantRules.value.keys))
    override val merchantRuleLabels: StateFlow<Map<String, String>> = _merchantRuleLabels.asStateFlow()

    private val _merchantPatternRules =
        MutableStateFlow(
            sanitizeMerchantPatternRules(
                rules = initialMerchantPatternRules,
                maxCount = (MAX_MERCHANT_CATEGORY_RULES - _merchantRules.value.size).coerceAtLeast(0),
            ),
        )
    override val merchantPatternRules: StateFlow<List<PassbookMerchantPatternRule>> = _merchantPatternRules.asStateFlow()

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
            val nextRules = _merchantRules.value.filterValues { it != targetKey }
            _customCategories.value = nextCategories
            _merchantRules.value = nextRules
            _merchantRuleLabels.value = _merchantRuleLabels.value.filterKeys { it in nextRules }
            _merchantPatternRules.value = _merchantPatternRules.value.filterNot { it.categoryKey == targetKey }
            true
        }

    override fun setMerchantCategoryRule(
        merchantNormalized: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        val canonicalMerchant = normalizeExactMerchantRuleKey(merchantNormalized)
        if (canonicalMerchant.isEmpty()) return
        synchronized(lock) {
            val nextRules =
                updateMerchantRuleMap(
                    current = _merchantRules.value,
                    merchantNormalized = canonicalMerchant,
                    categoryKey = categoryKey,
                    validCustomIds = _customCategories.value.mapTo(HashSet()) { it.id },
                    reservedPatternRuleCount = _merchantPatternRules.value.size,
                )
            _merchantRules.value = nextRules
            _merchantRuleLabels.value =
                updateMerchantRuleLabels(
                    current = _merchantRuleLabels.value,
                    canonicalMerchant = canonicalMerchant,
                    rawLabel = merchantNormalized,
                    validExactKeys = nextRules.keys,
                    isRemoval = categoryKey == null,
                )
        }
    }

    override fun saveMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        categoryKey: PassbookCategoryKey,
        replacingPattern: String?,
        replacingMatchMode: PassbookMerchantRuleMatchMode?,
    ): PassbookMerchantRuleSaveResult =
        synchronized(lock) {
            val applied =
                applySaveMerchantRule(
                    exactRules = _merchantRules.value,
                    patternRules = _merchantPatternRules.value,
                    ruleLabels = _merchantRuleLabels.value,
                    pattern = pattern,
                    matchMode = matchMode,
                    categoryKey = categoryKey,
                    replacingPattern = replacingPattern,
                    replacingMatchMode = replacingMatchMode,
                    validCustomIds = _customCategories.value.mapTo(HashSet()) { it.id },
                )
            if (applied.result is PassbookMerchantRuleSaveResult.Saved) {
                _merchantRules.value = applied.exactRules
                _merchantPatternRules.value = applied.patternRules
                _merchantRuleLabels.value = applied.ruleLabels
            }
            applied.result
        }

    override fun deleteMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
    ): Boolean =
        synchronized(lock) {
            val applied =
                applyDeleteMerchantRule(
                    exactRules = _merchantRules.value,
                    patternRules = _merchantPatternRules.value,
                    ruleLabels = _merchantRuleLabels.value,
                    pattern = pattern,
                    matchMode = matchMode,
                )
            if (applied.changed) {
                _merchantRules.value = applied.exactRules
                _merchantPatternRules.value = applied.patternRules
                _merchantRuleLabels.value = applied.ruleLabels
            }
            applied.changed
        }

    override fun clearAll() {
        synchronized(lock) {
            _customCategories.value = emptyList()
            _merchantRules.value = emptyMap()
            _merchantPatternRules.value = emptyList()
            _merchantRuleLabels.value = emptyMap()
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

    private val _merchantPatternRules = MutableStateFlow<List<PassbookMerchantPatternRule>>(emptyList())
    override val merchantPatternRules: StateFlow<List<PassbookMerchantPatternRule>> = _merchantPatternRules.asStateFlow()

    private val _merchantRuleLabels = MutableStateFlow<Map<String, String>>(emptyMap())
    override val merchantRuleLabels: StateFlow<Map<String, String>> = _merchantRuleLabels.asStateFlow()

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
                _merchantPatternRules.value = snapshot.merchantPatternRules
                _merchantRuleLabels.value = snapshot.merchantRuleLabels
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
                schedulePersistLocked(
                    nextCategories,
                    _merchantRules.value,
                    _merchantPatternRules.value,
                    _merchantRuleLabels.value,
                )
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
            val nextPatternRules = _merchantPatternRules.value.filterNot { it.categoryKey == targetKey }
            val nextRuleLabels = _merchantRuleLabels.value.filterKeys { it in nextRules }
            _customCategories.value = nextCategories
            _merchantRules.value = nextRules
            _merchantPatternRules.value = nextPatternRules
            _merchantRuleLabels.value = nextRuleLabels
            if (!isHydrated) {
                pendingMutations.addLast(CustomCategoryMutation.DeleteCustomCategory(trimmedId))
            } else {
                schedulePersistLocked(nextCategories, nextRules, nextPatternRules, nextRuleLabels)
            }
            true
        }

    override fun setMerchantCategoryRule(
        merchantNormalized: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        val canonicalMerchant = normalizeExactMerchantRuleKey(merchantNormalized)
        if (canonicalMerchant.isEmpty()) return
        coordinator.withLock {
            val previousRules = _merchantRules.value
            val previousLabels = _merchantRuleLabels.value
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
                    merchantNormalized = canonicalMerchant,
                    categoryKey = categoryKey,
                    validCustomIds = validCustomIds,
                    reservedPatternRuleCount = _merchantPatternRules.value.size,
                )
            val nextLabels =
                updateMerchantRuleLabels(
                    current = previousLabels,
                    canonicalMerchant = canonicalMerchant,
                    rawLabel = merchantNormalized,
                    validExactKeys = nextRules.keys,
                    isRemoval = categoryKey == null,
                )
            val changed = nextRules != previousRules || nextLabels != previousLabels
            if (changed) {
                _merchantRules.value = nextRules
                _merchantRuleLabels.value = nextLabels
            }
            if (!isHydrated) {
                pendingMutations.addLast(
                    CustomCategoryMutation.SetMerchantCategoryRule(
                        merchantNormalized = merchantNormalized,
                        categoryKey = categoryKey,
                    ),
                )
            } else if (changed) {
                schedulePersistLocked(_customCategories.value, nextRules, _merchantPatternRules.value, nextLabels)
            }
        }
    }

    override fun saveMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        categoryKey: PassbookCategoryKey,
        replacingPattern: String?,
        replacingMatchMode: PassbookMerchantRuleMatchMode?,
    ): PassbookMerchantRuleSaveResult =
        coordinator.withLock {
            val customId = categoryKey.customIdOrNull
            val validCustomIds =
                if (!isHydrated && customId != null) {
                    _customCategories.value.mapTo(HashSet()) { it.id } + customId
                } else {
                    _customCategories.value.mapTo(HashSet()) { it.id }
                }
            val applied =
                applySaveMerchantRule(
                    exactRules = _merchantRules.value,
                    patternRules = _merchantPatternRules.value,
                    ruleLabels = _merchantRuleLabels.value,
                    pattern = pattern,
                    matchMode = matchMode,
                    categoryKey = categoryKey,
                    replacingPattern = replacingPattern,
                    replacingMatchMode = replacingMatchMode,
                    validCustomIds = validCustomIds,
                )
            if (applied.result is PassbookMerchantRuleSaveResult.Saved) {
                val changed =
                    applied.exactRules != _merchantRules.value ||
                        applied.patternRules != _merchantPatternRules.value ||
                        applied.ruleLabels != _merchantRuleLabels.value
                _merchantRules.value = applied.exactRules
                _merchantPatternRules.value = applied.patternRules
                _merchantRuleLabels.value = applied.ruleLabels
                if (!isHydrated) {
                    pendingMutations.addLast(
                        CustomCategoryMutation.SaveMerchantRule(
                            pattern = pattern,
                            matchMode = matchMode,
                            categoryKey = categoryKey,
                            replacingPattern = replacingPattern,
                            replacingMatchMode = replacingMatchMode,
                        ),
                    )
                } else if (changed) {
                    schedulePersistLocked(
                        _customCategories.value,
                        applied.exactRules,
                        applied.patternRules,
                        applied.ruleLabels,
                    )
                }
            }
            applied.result
        }

    override fun deleteMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
    ): Boolean =
        coordinator.withLock {
            val applied =
                applyDeleteMerchantRule(
                    exactRules = _merchantRules.value,
                    patternRules = _merchantPatternRules.value,
                    ruleLabels = _merchantRuleLabels.value,
                    pattern = pattern,
                    matchMode = matchMode,
                )
            if (applied.changed) {
                _merchantRules.value = applied.exactRules
                _merchantPatternRules.value = applied.patternRules
                _merchantRuleLabels.value = applied.ruleLabels
            }
            if (!isHydrated) {
                pendingMutations.addLast(
                    CustomCategoryMutation.DeleteMerchantRule(
                        pattern = pattern,
                        matchMode = matchMode,
                    ),
                )
                true
            } else if (applied.changed) {
                schedulePersistLocked(
                    _customCategories.value,
                    applied.exactRules,
                    applied.patternRules,
                    applied.ruleLabels,
                )
                true
            } else {
                false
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
        _merchantPatternRules.value = emptyList()
        _merchantRuleLabels.value = emptyMap()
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
                    snapshot = replayResult.state,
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
                PersistedPassbookCustomCategoryMetadata(emptyList(), emptyMap(), emptyList(), emptyMap())
            } else {
                persisted
            }
        var dirty = !hasClearBarrier && persisted.needsExactRuleMigration
        while (pendingMutations.isNotEmpty()) {
            val applied = applyCustomCategoryMutation(state, pendingMutations.removeFirst())
            state = applied.state
            if (applied.changed) {
                dirty = true
            }
        }
        _customCategories.value = state.customCategories
        _merchantRules.value = state.merchantRules
        _merchantPatternRules.value = state.merchantPatternRules
        _merchantRuleLabels.value = state.merchantRuleLabels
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
        patternRules: List<PassbookMerchantPatternRule>,
        ruleLabels: Map<String, String>,
    ) {
        val snapshot =
            PersistedPassbookCustomCategoryMetadata(
                customCategories = categories,
                merchantRules = rules,
                merchantPatternRules = patternRules,
                merchantRuleLabels = ruleLabels,
            )
        coordinator.enqueuePersistLocked {
            runCatching {
                PassbookCustomCategoryCodec.writeSnapshot(
                    appMetadataDao = appMetadataDao,
                    snapshot = snapshot,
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

    data class SaveMerchantRule(
        val pattern: String,
        val matchMode: PassbookMerchantRuleMatchMode,
        val categoryKey: PassbookCategoryKey,
        val replacingPattern: String?,
        val replacingMatchMode: PassbookMerchantRuleMatchMode?,
    ) : CustomCategoryMutation

    data class DeleteMerchantRule(
        val pattern: String,
        val matchMode: PassbookMerchantRuleMatchMode,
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
        is CustomCategoryMutation.AddCustomCategory -> applyAddCustomCategoryMutation(state, command)
        is CustomCategoryMutation.DeleteCustomCategory -> applyDeleteCustomCategoryMutation(state, command)
        is CustomCategoryMutation.SetMerchantCategoryRule -> applySetMerchantCategoryRuleMutation(state, command)
        is CustomCategoryMutation.SaveMerchantRule -> applySaveMerchantRuleMutation(state, command)
        is CustomCategoryMutation.DeleteMerchantRule -> applyDeleteMerchantRuleMutation(state, command)
        CustomCategoryMutation.ClearAll ->
            CustomCategoryMutationApplied(
                state = PersistedPassbookCustomCategoryMetadata(emptyList(), emptyMap(), emptyList(), emptyMap()),
                changed =
                    state.customCategories.isNotEmpty() ||
                        state.merchantRules.isNotEmpty() ||
                        state.merchantPatternRules.isNotEmpty() ||
                        state.merchantRuleLabels.isNotEmpty(),
            )
    }

private fun applyAddCustomCategoryMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation.AddCustomCategory,
): CustomCategoryMutationApplied {
    val existing = state.customCategories
    val duplicate =
        existing.any {
            it.id == command.category.id || it.label.equals(command.category.label, ignoreCase = true)
        }
    return if (duplicate || existing.size >= MAX_CUSTOM_CATEGORIES) {
        CustomCategoryMutationApplied(state = state, changed = false)
    } else {
        CustomCategoryMutationApplied(
            state = state.copy(customCategories = existing + command.category),
            changed = true,
        )
    }
}

private fun applyDeleteCustomCategoryMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation.DeleteCustomCategory,
): CustomCategoryMutationApplied {
    val nextCategories = state.customCategories.filterNot { it.id == command.categoryId }
    val targetKey = PassbookCategoryKey.custom(command.categoryId)
    val nextRules = state.merchantRules.filterValues { it != targetKey }
    val nextPatternRules = state.merchantPatternRules.filterNot { it.categoryKey == targetKey }
    val nextRuleLabels = state.merchantRuleLabels.filterKeys { it in nextRules }
    val changed =
        nextCategories.size != state.customCategories.size ||
            nextRules.size != state.merchantRules.size ||
            nextPatternRules.size != state.merchantPatternRules.size ||
            nextRuleLabels.size != state.merchantRuleLabels.size
    return CustomCategoryMutationApplied(
        state =
            PersistedPassbookCustomCategoryMetadata(
                customCategories = nextCategories,
                merchantRules = nextRules,
                merchantPatternRules = nextPatternRules,
                merchantRuleLabels = nextRuleLabels,
            ),
        changed = changed,
    )
}

private fun applySetMerchantCategoryRuleMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation.SetMerchantCategoryRule,
): CustomCategoryMutationApplied {
    val canonicalMerchant = normalizeExactMerchantRuleKey(command.merchantNormalized)
    if (canonicalMerchant.isEmpty()) {
        return CustomCategoryMutationApplied(state = state, changed = false)
    }
    val nextRules =
        updateMerchantRuleMap(
            current = state.merchantRules,
            merchantNormalized = canonicalMerchant,
            categoryKey = command.categoryKey,
            validCustomIds = state.customCategories.mapTo(HashSet()) { it.id },
            reservedPatternRuleCount = state.merchantPatternRules.size,
        )
    val nextLabels =
        updateMerchantRuleLabels(
            current = state.merchantRuleLabels,
            canonicalMerchant = canonicalMerchant,
            rawLabel = command.merchantNormalized,
            validExactKeys = nextRules.keys,
            isRemoval = command.categoryKey == null,
        )
    return CustomCategoryMutationApplied(
        state = state.copy(merchantRules = nextRules, merchantRuleLabels = nextLabels),
        changed = nextRules != state.merchantRules || nextLabels != state.merchantRuleLabels,
    )
}

private fun applySaveMerchantRuleMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation.SaveMerchantRule,
): CustomCategoryMutationApplied {
    val applied =
        applySaveMerchantRule(
            exactRules = state.merchantRules,
            patternRules = state.merchantPatternRules,
            ruleLabels = state.merchantRuleLabels,
            pattern = command.pattern,
            matchMode = command.matchMode,
            categoryKey = command.categoryKey,
            replacingPattern = command.replacingPattern,
            replacingMatchMode = command.replacingMatchMode,
            validCustomIds = state.customCategories.mapTo(HashSet()) { it.id },
        )
    val changed =
        applied.result is PassbookMerchantRuleSaveResult.Saved &&
            (
                applied.exactRules != state.merchantRules ||
                    applied.patternRules != state.merchantPatternRules ||
                    applied.ruleLabels != state.merchantRuleLabels
            )
    return CustomCategoryMutationApplied(
        state =
            state.copy(
                merchantRules = applied.exactRules,
                merchantPatternRules = applied.patternRules,
                merchantRuleLabels = applied.ruleLabels,
            ),
        changed = changed,
    )
}

private fun applyDeleteMerchantRuleMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation.DeleteMerchantRule,
): CustomCategoryMutationApplied {
    val applied =
        applyDeleteMerchantRule(
            exactRules = state.merchantRules,
            patternRules = state.merchantPatternRules,
            ruleLabels = state.merchantRuleLabels,
            pattern = command.pattern,
            matchMode = command.matchMode,
        )
    return CustomCategoryMutationApplied(
        state =
            state.copy(
                merchantRules = applied.exactRules,
                merchantPatternRules = applied.patternRules,
                merchantRuleLabels = applied.ruleLabels,
            ),
        changed = applied.changed,
    )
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
        val canonicalMerchant = normalizeExactMerchantRuleKey(merchant)
        val parsedKey = PassbookCategoryKey.fromPersistedOrNull(key.rawKey)
        if (canonicalMerchant.isNotEmpty() && parsedKey != null) {
            result[canonicalMerchant] = parsedKey
        }
    }
    return result
}

private fun extractInitialMerchantRuleLabels(
    rawRules: Map<String, PassbookCategoryKey>,
    validExactKeys: Set<String>,
): Map<String, String> {
    if (rawRules.isEmpty() || validExactKeys.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, String>()
    rawRules.keys.forEach { rawMerchant ->
        val canonicalMerchant = normalizeExactMerchantRuleKey(rawMerchant)
        val displayLabel = normalizeMerchantRuleDisplayLabel(rawMerchant)
        if (canonicalMerchant in validExactKeys && displayLabel.isNotEmpty() && displayLabel != canonicalMerchant) {
            result[canonicalMerchant] = displayLabel
        }
    }
    return result
}

private fun updateMerchantRuleLabels(
    current: Map<String, String>,
    canonicalMerchant: String,
    rawLabel: String,
    validExactKeys: Set<String>,
    isRemoval: Boolean,
): Map<String, String> {
    val updated = LinkedHashMap<String, String>()
    current.forEach { (key, label) ->
        if (key in validExactKeys) {
            updated[key] = label
        }
    }
    if (isRemoval || canonicalMerchant !in validExactKeys) {
        updated.remove(canonicalMerchant)
        return updated
    }
    val displayLabel = normalizeMerchantRuleDisplayLabel(rawLabel)
    if (displayLabel.isNotEmpty() && (displayLabel != canonicalMerchant || canonicalMerchant !in updated)) {
        updated[canonicalMerchant] = displayLabel
    }
    return updated
}

private fun sanitizeMerchantPatternRules(
    rules: List<PassbookMerchantPatternRule>,
    maxCount: Int,
): List<PassbookMerchantPatternRule> {
    if (rules.isEmpty() || maxCount <= 0) return emptyList()
    val deduped = LinkedHashMap<String, PassbookMerchantPatternRule>()
    for (rule in rules) {
        if (deduped.size >= maxCount) break
        if (rule.matchMode != PassbookMerchantRuleMatchMode.CONTAINS) continue
        val normalizedPattern = normalizeMerchantRuleKey(rule.pattern)
        val parsedKey = PassbookCategoryKey.fromPersistedOrNull(rule.categoryKey.rawKey)
        if (normalizedPattern.isNotEmpty() && parsedKey != null) {
            deduped[normalizedPattern] =
                PassbookMerchantPatternRule(
                    pattern = normalizedPattern,
                    categoryKey = parsedKey,
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                )
        }
    }
    return deduped.values.toList()
}

private fun updateMerchantRuleMap(
    current: Map<String, PassbookCategoryKey>,
    merchantNormalized: String,
    categoryKey: PassbookCategoryKey?,
    validCustomIds: Set<String>,
    reservedPatternRuleCount: Int = 0,
): Map<String, PassbookCategoryKey> {
    if (categoryKey == null) {
        return current - merchantNormalized
    }
    val customId = categoryKey.customIdOrNull
    if (customId != null && customId !in validCustomIds) {
        return current
    }
    val maxExactCapacity = (MAX_MERCHANT_CATEGORY_RULES - reservedPatternRuleCount).coerceAtLeast(0)
    if (maxExactCapacity == 0) {
        return current
    }
    val updated = LinkedHashMap(current)
    updated.remove(merchantNormalized)
    while (updated.size >= maxExactCapacity) {
        val oldestKey = updated.keys.firstOrNull() ?: break
        updated.remove(oldestKey)
    }
    updated[merchantNormalized] = categoryKey
    return updated
}

private data class SaveMerchantRuleOutcome(
    val exactRules: Map<String, PassbookCategoryKey>,
    val patternRules: List<PassbookMerchantPatternRule>,
    val ruleLabels: Map<String, String>,
    val result: PassbookMerchantRuleSaveResult,
)

private data class DeleteMerchantRuleOutcome(
    val exactRules: Map<String, PassbookCategoryKey>,
    val patternRules: List<PassbookMerchantPatternRule>,
    val ruleLabels: Map<String, String>,
    val changed: Boolean,
)

@Suppress("LongParameterList")
private fun applySaveMerchantRule(
    exactRules: Map<String, PassbookCategoryKey>,
    patternRules: List<PassbookMerchantPatternRule>,
    ruleLabels: Map<String, String>,
    pattern: String,
    matchMode: PassbookMerchantRuleMatchMode,
    categoryKey: PassbookCategoryKey,
    replacingPattern: String?,
    replacingMatchMode: PassbookMerchantRuleMatchMode?,
    validCustomIds: Set<String>,
): SaveMerchantRuleOutcome {
    val normalizedPattern =
        when (matchMode) {
            PassbookMerchantRuleMatchMode.EXACT -> normalizeExactMerchantRuleKey(pattern)
            PassbookMerchantRuleMatchMode.CONTAINS -> normalizeMerchantRuleKey(pattern)
        }
    val displayLabel = normalizeMerchantRuleDisplayLabel(pattern).ifEmpty { normalizedPattern }
    val parsedKey = PassbookCategoryKey.fromPersistedOrNull(categoryKey.rawKey)
    val baseExact = removeReplacingExactRule(exactRules, replacingPattern, replacingMatchMode)
    val baseLabels = removeReplacingExactRuleLabel(ruleLabels, replacingPattern, replacingMatchMode, baseExact.keys)
    val basePattern = removeReplacingPatternRule(patternRules, replacingPattern, replacingMatchMode)
    val validationError =
        validateMerchantRuleSave(
            normalizedPattern = normalizedPattern,
            parsedKey = parsedKey,
            matchMode = matchMode,
            baseExact = baseExact,
            basePattern = basePattern,
            validCustomIds = validCustomIds,
        )
    if (validationError != null) {
        return SaveMerchantRuleOutcome(
            exactRules = exactRules,
            patternRules = patternRules,
            ruleLabels = ruleLabels,
            result = PassbookMerchantRuleSaveResult.Invalid(validationError),
        )
    }
    val validKey = parsedKey!!
    return buildSavedMerchantRuleOutcome(
        baseExact = baseExact,
        basePattern = basePattern,
        baseLabels = baseLabels,
        normalizedPattern = normalizedPattern,
        displayLabel = displayLabel,
        matchMode = matchMode,
        validKey = validKey,
    )
}

@Suppress("LongParameterList")
private fun buildSavedMerchantRuleOutcome(
    baseExact: Map<String, PassbookCategoryKey>,
    basePattern: List<PassbookMerchantPatternRule>,
    baseLabels: Map<String, String>,
    normalizedPattern: String,
    displayLabel: String,
    matchMode: PassbookMerchantRuleMatchMode,
    validKey: PassbookCategoryKey,
): SaveMerchantRuleOutcome {
    val isExact = matchMode == PassbookMerchantRuleMatchMode.EXACT
    val nextExact = if (isExact) LinkedHashMap(baseExact).apply { put(normalizedPattern, validKey) } else baseExact
    val nextLabels = if (isExact) LinkedHashMap(baseLabels).apply { put(normalizedPattern, displayLabel) } else baseLabels
    val nextPattern =
        if (!isExact) {
            basePattern +
                PassbookMerchantPatternRule(
                    pattern = normalizedPattern,
                    categoryKey = validKey,
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                )
        } else {
            basePattern
        }
    return SaveMerchantRuleOutcome(
        exactRules = nextExact,
        patternRules = nextPattern,
        ruleLabels = nextLabels,
        result =
            PassbookMerchantRuleSaveResult.Saved(
                PassbookMerchantRuleEntry(
                    pattern = normalizedPattern,
                    matchMode = matchMode,
                    categoryKey = validKey,
                    displayLabel = if (isExact) displayLabel else normalizedPattern,
                ),
            ),
    )
}

private fun removeReplacingExactRule(
    exactRules: Map<String, PassbookCategoryKey>,
    replacingPattern: String?,
    replacingMatchMode: PassbookMerchantRuleMatchMode?,
): Map<String, PassbookCategoryKey> {
    val canonical = replacingPattern?.let(::normalizeExactMerchantRuleKey)?.takeIf { it.isNotEmpty() } ?: return exactRules
    return if (replacingMatchMode == PassbookMerchantRuleMatchMode.EXACT) exactRules - canonical else exactRules
}

private fun removeReplacingExactRuleLabel(
    ruleLabels: Map<String, String>,
    replacingPattern: String?,
    replacingMatchMode: PassbookMerchantRuleMatchMode?,
    validExactKeys: Set<String>,
): Map<String, String> {
    val canonical = replacingPattern?.let(::normalizeExactMerchantRuleKey)?.takeIf { it.isNotEmpty() }
    val filtered = ruleLabels.filterKeys { it in validExactKeys }
    return if (replacingMatchMode == PassbookMerchantRuleMatchMode.EXACT && canonical != null) {
        filtered - canonical
    } else {
        filtered
    }
}

private fun removeReplacingPatternRule(
    patternRules: List<PassbookMerchantPatternRule>,
    replacingPattern: String?,
    replacingMatchMode: PassbookMerchantRuleMatchMode?,
): List<PassbookMerchantPatternRule> {
    val normalized = replacingPattern?.let(::normalizeMerchantRuleKey)?.takeIf { it.isNotEmpty() } ?: return patternRules
    return if (replacingMatchMode == PassbookMerchantRuleMatchMode.CONTAINS) {
        patternRules.filterNot { normalizeMerchantRuleKey(it.pattern) == normalized }
    } else {
        patternRules
    }
}

@Suppress("LongParameterList", "ReturnCount")
private fun validateMerchantRuleSave(
    normalizedPattern: String,
    parsedKey: PassbookCategoryKey?,
    matchMode: PassbookMerchantRuleMatchMode,
    baseExact: Map<String, PassbookCategoryKey>,
    basePattern: List<PassbookMerchantPatternRule>,
    validCustomIds: Set<String>,
): PassbookMerchantRuleValidationError? {
    if (normalizedPattern.isEmpty()) return PassbookMerchantRuleValidationError.EMPTY_PATTERN
    if (
        matchMode == PassbookMerchantRuleMatchMode.CONTAINS &&
        countMerchantRuleAlphanumericChars(normalizedPattern) < MIN_CONTAINS_RULE_ALPHANUMERIC_LENGTH
    ) {
        return PassbookMerchantRuleValidationError.PATTERN_TOO_SHORT
    }
    val customId = parsedKey?.customIdOrNull
    if (parsedKey == null || (customId != null && customId !in validCustomIds)) {
        return PassbookMerchantRuleValidationError.INVALID_CATEGORY
    }
    val isDuplicate =
        when (matchMode) {
            PassbookMerchantRuleMatchMode.EXACT -> normalizedPattern in baseExact
            PassbookMerchantRuleMatchMode.CONTAINS ->
                basePattern.any { normalizeMerchantRuleKey(it.pattern) == normalizedPattern }
        }
    if (isDuplicate) return PassbookMerchantRuleValidationError.DUPLICATE_RULE
    if (baseExact.size + basePattern.size >= MAX_MERCHANT_CATEGORY_RULES) {
        return PassbookMerchantRuleValidationError.LIMIT_REACHED
    }
    return null
}

private fun applyDeleteMerchantRule(
    exactRules: Map<String, PassbookCategoryKey>,
    patternRules: List<PassbookMerchantPatternRule>,
    ruleLabels: Map<String, String>,
    pattern: String,
    matchMode: PassbookMerchantRuleMatchMode,
): DeleteMerchantRuleOutcome {
    val normalizedPattern =
        when (matchMode) {
            PassbookMerchantRuleMatchMode.EXACT -> normalizeExactMerchantRuleKey(pattern)
            PassbookMerchantRuleMatchMode.CONTAINS -> normalizeMerchantRuleKey(pattern)
        }
    if (normalizedPattern.isEmpty()) {
        return DeleteMerchantRuleOutcome(
            exactRules = exactRules,
            patternRules = patternRules,
            ruleLabels = ruleLabels,
            changed = false,
        )
    }
    return when (matchMode) {
        PassbookMerchantRuleMatchMode.EXACT -> {
            val nextExact = exactRules - normalizedPattern
            val nextLabels = ruleLabels - normalizedPattern
            DeleteMerchantRuleOutcome(
                exactRules = nextExact,
                patternRules = patternRules,
                ruleLabels = nextLabels,
                changed = nextExact.size != exactRules.size,
            )
        }

        PassbookMerchantRuleMatchMode.CONTAINS -> {
            val nextPattern = patternRules.filterNot { normalizeMerchantRuleKey(it.pattern) == normalizedPattern }
            DeleteMerchantRuleOutcome(
                exactRules = exactRules,
                patternRules = nextPattern,
                ruleLabels = ruleLabels,
                changed = nextPattern.size != patternRules.size,
            )
        }
    }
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
