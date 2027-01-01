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

private val EMPTY_EXACT_MERCHANT_RULE_ACTIONS_FLOW: StateFlow<Map<String, PassbookMerchantRuleActions>> =
    MutableStateFlow(emptyMap<String, PassbookMerchantRuleActions>()).asStateFlow()

private val EMPTY_CUSTOM_CATEGORY_GROUPS_FLOW: StateFlow<List<PassbookCategoryGroup>> =
    MutableStateFlow(emptyList<PassbookCategoryGroup>()).asStateFlow()

/**
 * Local-only persistence for user-defined custom Passbook expense categories, parent category
 * groups, and exact/pattern merchant rules (category, rename, tags, spend exclusion).
 */
interface PassbookCustomCategoryStore {
    val customCategories: StateFlow<List<PassbookCustomCategory>>
    val customCategoryGroups: StateFlow<List<PassbookCategoryGroup>>
        get() = EMPTY_CUSTOM_CATEGORY_GROUPS_FLOW
    val merchantRules: StateFlow<Map<String, PassbookCategoryKey>>
    val exactMerchantRuleActions: StateFlow<Map<String, PassbookMerchantRuleActions>>
        get() = EMPTY_EXACT_MERCHANT_RULE_ACTIONS_FLOW
    val merchantPatternRules: StateFlow<List<PassbookMerchantPatternRule>>
    val merchantRuleLabels: StateFlow<Map<String, String>>

    suspend fun awaitHydration() {}

    fun addCustomCategory(rawLabel: String): PassbookCustomCategoryCreateResult

    fun addCustomCategory(
        rawLabel: String,
        groupId: String,
        iconKey: String = DEFAULT_CUSTOM_CATEGORY_ICON_KEY,
        colorToken: String = DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN,
    ): PassbookCustomCategoryCreateResult = addCustomCategory(rawLabel)

    fun deleteCustomCategory(categoryId: String): Boolean

    fun addCategoryGroup(
        rawLabel: String,
        iconKey: String = DEFAULT_CUSTOM_CATEGORY_ICON_KEY,
        colorToken: String = DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN,
    ): PassbookCategoryGroupSaveResult = PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.EMPTY)

    fun renameCategoryGroup(
        groupId: String,
        rawLabel: String,
        iconKey: String? = null,
        colorToken: String? = null,
    ): PassbookCategoryGroupSaveResult = PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.NOT_FOUND)

    fun deleteCategoryGroup(groupId: String): Boolean = false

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

    fun saveMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        actions: PassbookMerchantRuleActions,
        replacingPattern: String? = null,
        replacingMatchMode: PassbookMerchantRuleMatchMode? = null,
    ): PassbookMerchantRuleSaveResult {
        val targetCategory = actions.effectiveCategoryKey
        return if (targetCategory == null) {
            PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.NO_ACTIONS_CONFIGURED)
        } else {
            saveMerchantRule(
                pattern = pattern,
                matchMode = matchMode,
                categoryKey = targetCategory,
                replacingPattern = replacingPattern,
                replacingMatchMode = replacingMatchMode,
            )
        }
    }

    fun deleteMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
    ): Boolean

    fun clearAll()
}

@Suppress("LongParameterList")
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
    initialExactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    initialCustomCategoryGroups: List<PassbookCategoryGroup> = emptyList(),
) : PassbookCustomCategoryStore {
    private val lock = Any()
    private val _customCategories = MutableStateFlow(initialCustomCategories.take(MAX_CUSTOM_CATEGORIES))
    override val customCategories: StateFlow<List<PassbookCustomCategory>> = _customCategories.asStateFlow()

    private val _customCategoryGroups =
        MutableStateFlow(sanitizeCustomCategoryGroups(initialCustomCategoryGroups))
    override val customCategoryGroups: StateFlow<List<PassbookCategoryGroup>> = _customCategoryGroups.asStateFlow()

    private val _merchantRules = MutableStateFlow(sanitizeMerchantRules(initialMerchantRules))
    override val merchantRules: StateFlow<Map<String, PassbookCategoryKey>> = _merchantRules.asStateFlow()

    private val _exactMerchantRuleActions =
        MutableStateFlow(sanitizeExactMerchantRuleActions(initialExactMerchantRuleActions))
    override val exactMerchantRuleActions: StateFlow<Map<String, PassbookMerchantRuleActions>> =
        _exactMerchantRuleActions.asStateFlow()

    private val _merchantRuleLabels =
        MutableStateFlow(
            extractInitialMerchantRuleLabels(
                rawRules = initialMerchantRules,
                validExactKeys = _merchantRules.value.keys + _exactMerchantRuleActions.value.keys,
            ),
        )
    override val merchantRuleLabels: StateFlow<Map<String, String>> = _merchantRuleLabels.asStateFlow()

    private val _merchantPatternRules =
        MutableStateFlow(
            sanitizeMerchantPatternRules(
                rules = initialMerchantPatternRules,
                maxCount =
                    (MAX_MERCHANT_CATEGORY_RULES - (_merchantRules.value.keys + _exactMerchantRuleActions.value.keys).size)
                        .coerceAtLeast(0),
            ),
        )
    override val merchantPatternRules: StateFlow<List<PassbookMerchantPatternRule>> = _merchantPatternRules.asStateFlow()

    override fun addCustomCategory(rawLabel: String): PassbookCustomCategoryCreateResult = addCustomCategoryWithDefaults(rawLabel)

    override fun addCustomCategory(
        rawLabel: String,
        groupId: String,
        iconKey: String,
        colorToken: String,
    ): PassbookCustomCategoryCreateResult =
        synchronized(lock) {
            val applied =
                applyAddCustomCategory(
                    existingCategories = _customCategories.value,
                    existingGroups = _customCategoryGroups.value,
                    rawLabel = rawLabel,
                    groupId = groupId,
                    iconKey = iconKey,
                    colorToken = colorToken,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                )
            if (applied.result is PassbookCustomCategoryCreateResult.Created) {
                _customCategories.value = applied.categories
            }
            applied.result
        }

    override fun addCategoryGroup(
        rawLabel: String,
        iconKey: String,
        colorToken: String,
    ): PassbookCategoryGroupSaveResult =
        synchronized(lock) {
            val applied =
                applyAddCategoryGroup(
                    existingGroups = _customCategoryGroups.value,
                    rawLabel = rawLabel,
                    iconKey = iconKey,
                    colorToken = colorToken,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                )
            if (applied.result is PassbookCategoryGroupSaveResult.Saved) {
                _customCategoryGroups.value = applied.groups
            }
            applied.result
        }

    override fun renameCategoryGroup(
        groupId: String,
        rawLabel: String,
        iconKey: String?,
        colorToken: String?,
    ): PassbookCategoryGroupSaveResult =
        synchronized(lock) {
            val applied =
                applyRenameCategoryGroup(
                    existingGroups = _customCategoryGroups.value,
                    groupId = groupId,
                    rawLabel = rawLabel,
                    iconKey = iconKey,
                    colorToken = colorToken,
                    nowMillis = clockMillis(),
                )
            if (applied.result is PassbookCategoryGroupSaveResult.Saved) {
                _customCategoryGroups.value = applied.groups
            }
            applied.result
        }

    override fun deleteCategoryGroup(groupId: String): Boolean =
        synchronized(lock) {
            val applied =
                applyDeleteCategoryGroup(
                    existingGroups = _customCategoryGroups.value,
                    existingCategories = _customCategories.value,
                    groupId = groupId,
                    nowMillis = clockMillis(),
                )
            if (applied.changed) {
                _customCategoryGroups.value = applied.groups
                _customCategories.value = applied.categories
            }
            applied.changed
        }

    override fun deleteCustomCategory(categoryId: String): Boolean =
        synchronized(lock) {
            val trimmedId = categoryId.trim()
            if (trimmedId.isEmpty()) return@synchronized false
            val current = _customCategories.value
            val nextCategories = current.filterNot { it.id == trimmedId }
            if (nextCategories.size == current.size) return@synchronized false
            val cleaned =
                cleanupMerchantRulesForDeletedCategory(
                    deletedCategoryKey = PassbookCategoryKey.custom(trimmedId),
                    exactRules = _merchantRules.value,
                    exactRuleActions = _exactMerchantRuleActions.value,
                    patternRules = _merchantPatternRules.value,
                    ruleLabels = _merchantRuleLabels.value,
                )
            _customCategories.value = nextCategories
            _merchantRules.value = cleaned.exactRules
            _exactMerchantRuleActions.value = cleaned.exactRuleActions
            _merchantRuleLabels.value = cleaned.ruleLabels
            _merchantPatternRules.value = cleaned.patternRules
            true
        }

    override fun setMerchantCategoryRule(
        merchantNormalized: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        val canonicalMerchant = normalizeExactMerchantRuleKey(merchantNormalized)
        if (canonicalMerchant.isEmpty()) return
        synchronized(lock) {
            val updated =
                applySetMerchantCategoryRuleState(
                    exactRules = _merchantRules.value,
                    exactRuleActions = _exactMerchantRuleActions.value,
                    ruleLabels = _merchantRuleLabels.value,
                    rawMerchant = merchantNormalized,
                    canonicalMerchant = canonicalMerchant,
                    categoryKey = categoryKey,
                    validCustomIds = _customCategories.value.mapTo(HashSet()) { it.id },
                    reservedPatternRuleCount = _merchantPatternRules.value.size,
                )
            _merchantRules.value = updated.exactRules
            _exactMerchantRuleActions.value = updated.exactRuleActions
            _merchantRuleLabels.value = updated.ruleLabels
        }
    }

    override fun saveMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        categoryKey: PassbookCategoryKey,
        replacingPattern: String?,
        replacingMatchMode: PassbookMerchantRuleMatchMode?,
    ): PassbookMerchantRuleSaveResult =
        saveCategoryMerchantRule(
            pattern = pattern,
            matchMode = matchMode,
            categoryKey = categoryKey,
            replacingPattern = replacingPattern,
            replacingMatchMode = replacingMatchMode,
        )

    override fun saveMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        actions: PassbookMerchantRuleActions,
        replacingPattern: String?,
        replacingMatchMode: PassbookMerchantRuleMatchMode?,
    ): PassbookMerchantRuleSaveResult =
        synchronized(lock) {
            val applied =
                applySaveMultiActionMerchantRule(
                    exactRules = _merchantRules.value,
                    exactRuleActions = _exactMerchantRuleActions.value,
                    patternRules = _merchantPatternRules.value,
                    ruleLabels = _merchantRuleLabels.value,
                    pattern = pattern,
                    matchMode = matchMode,
                    actions = actions,
                    replacingPattern = replacingPattern,
                    replacingMatchMode = replacingMatchMode,
                    validCustomIds = _customCategories.value.mapTo(HashSet()) { it.id },
                )
            if (applied.result is PassbookMerchantRuleSaveResult.Saved) {
                _merchantRules.value = applied.exactRules
                _exactMerchantRuleActions.value = applied.exactRuleActions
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
                    exactRuleActions = _exactMerchantRuleActions.value,
                    patternRules = _merchantPatternRules.value,
                    ruleLabels = _merchantRuleLabels.value,
                    pattern = pattern,
                    matchMode = matchMode,
                )
            if (applied.changed) {
                _merchantRules.value = applied.exactRules
                _exactMerchantRuleActions.value = applied.exactRuleActions
                _merchantPatternRules.value = applied.patternRules
                _merchantRuleLabels.value = applied.ruleLabels
            }
            applied.changed
        }

    override fun clearAll() {
        synchronized(lock) {
            _customCategories.value = emptyList()
            _customCategoryGroups.value = emptyList()
            _merchantRules.value = emptyMap()
            _exactMerchantRuleActions.value = emptyMap()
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

    private val _customCategoryGroups = MutableStateFlow<List<PassbookCategoryGroup>>(emptyList())
    override val customCategoryGroups: StateFlow<List<PassbookCategoryGroup>> = _customCategoryGroups.asStateFlow()

    private val _merchantRules = MutableStateFlow<Map<String, PassbookCategoryKey>>(emptyMap())
    override val merchantRules: StateFlow<Map<String, PassbookCategoryKey>> = _merchantRules.asStateFlow()

    private val _exactMerchantRuleActions =
        MutableStateFlow<Map<String, PassbookMerchantRuleActions>>(emptyMap())
    override val exactMerchantRuleActions: StateFlow<Map<String, PassbookMerchantRuleActions>> =
        _exactMerchantRuleActions.asStateFlow()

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
                _customCategoryGroups.value = snapshot.customGroups
                _merchantRules.value = snapshot.merchantRules
                _exactMerchantRuleActions.value = snapshot.exactMerchantRuleActions
                _merchantPatternRules.value = snapshot.merchantPatternRules
                _merchantRuleLabels.value = snapshot.merchantRuleLabels
                isHydrated = true
            },
            waitForJob = hydrateJob,
        )
    }

    override suspend fun awaitHydration() {
        coordinator.awaitPendingWrites()
    }

    internal suspend fun awaitPendingWrites() {
        coordinator.awaitPendingWrites()
    }

    override fun addCustomCategory(rawLabel: String): PassbookCustomCategoryCreateResult = addCustomCategoryWithDefaults(rawLabel)

    override fun addCustomCategory(
        rawLabel: String,
        groupId: String,
        iconKey: String,
        colorToken: String,
    ): PassbookCustomCategoryCreateResult =
        coordinator.withLock {
            val applied =
                applyAddCustomCategory(
                    existingCategories = _customCategories.value,
                    existingGroups = _customCategoryGroups.value,
                    rawLabel = rawLabel,
                    groupId = groupId,
                    iconKey = iconKey,
                    colorToken = colorToken,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    validateGroupMembership = isHydrated,
                )
            if (applied.result is PassbookCustomCategoryCreateResult.Created) {
                _customCategories.value = applied.categories
                if (!isHydrated) {
                    pendingMutations.addLast(CustomCategoryMutation.AddCustomCategory(applied.result.category))
                } else {
                    schedulePersistCategoriesOnlyLocked(applied.categories, _customCategoryGroups.value)
                }
            }
            applied.result
        }

    override fun addCategoryGroup(
        rawLabel: String,
        iconKey: String,
        colorToken: String,
    ): PassbookCategoryGroupSaveResult =
        coordinator.withLock {
            val applied =
                applyAddCategoryGroup(
                    existingGroups = _customCategoryGroups.value,
                    rawLabel = rawLabel,
                    iconKey = iconKey,
                    colorToken = colorToken,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                )
            if (applied.result is PassbookCategoryGroupSaveResult.Saved) {
                _customCategoryGroups.value = applied.groups
                if (!isHydrated) {
                    pendingMutations.addLast(CustomCategoryMutation.AddCategoryGroup(applied.result.group))
                } else {
                    schedulePersistCategoriesOnlyLocked(_customCategories.value, applied.groups)
                }
            }
            applied.result
        }

    override fun renameCategoryGroup(
        groupId: String,
        rawLabel: String,
        iconKey: String?,
        colorToken: String?,
    ): PassbookCategoryGroupSaveResult =
        coordinator.withLock {
            val now = clockMillis()
            val applied =
                applyRenameCategoryGroup(
                    existingGroups = _customCategoryGroups.value,
                    groupId = groupId,
                    rawLabel = rawLabel,
                    iconKey = iconKey,
                    colorToken = colorToken,
                    nowMillis = now,
                )
            if (applied.result is PassbookCategoryGroupSaveResult.Saved) {
                _customCategoryGroups.value = applied.groups
                if (!isHydrated) {
                    pendingMutations.addLast(
                        CustomCategoryMutation.RenameCategoryGroup(
                            groupId = groupId,
                            rawLabel = rawLabel,
                            iconKey = iconKey,
                            colorToken = colorToken,
                            nowMillis = now,
                        ),
                    )
                } else {
                    schedulePersistCategoriesOnlyLocked(_customCategories.value, applied.groups)
                }
            }
            applied.result
        }

    override fun deleteCategoryGroup(groupId: String): Boolean =
        coordinator.withLock {
            val normalizedId = normalizeCategoryGroupId(groupId).orEmpty()
            if (normalizedId.isEmpty() || PassbookDefaultCategoryGroups.isBuiltInId(normalizedId)) {
                return@withLock false
            }
            val now = clockMillis()
            val applied =
                applyDeleteCategoryGroup(
                    existingGroups = _customCategoryGroups.value,
                    existingCategories = _customCategories.value,
                    groupId = normalizedId,
                    nowMillis = now,
                )
            if (!applied.changed && isHydrated) return@withLock false
            _customCategoryGroups.value = applied.groups
            _customCategories.value = applied.categories
            if (!isHydrated) {
                pendingMutations.addLast(
                    CustomCategoryMutation.DeleteCategoryGroup(
                        groupId = normalizedId,
                        nowMillis = now,
                    ),
                )
            } else {
                schedulePersistCategoriesOnlyLocked(applied.categories, applied.groups)
            }
            true
        }

    override fun deleteCustomCategory(categoryId: String): Boolean =
        coordinator.withLock {
            val trimmedId = categoryId.trim()
            if (trimmedId.isEmpty()) return@withLock false
            val current = _customCategories.value
            val nextCategories = current.filterNot { it.id == trimmedId }
            val removedLocally = nextCategories.size != current.size
            if (!removedLocally && isHydrated) return@withLock false
            val cleaned =
                cleanupMerchantRulesForDeletedCategory(
                    deletedCategoryKey = PassbookCategoryKey.custom(trimmedId),
                    exactRules = _merchantRules.value,
                    exactRuleActions = _exactMerchantRuleActions.value,
                    patternRules = _merchantPatternRules.value,
                    ruleLabels = _merchantRuleLabels.value,
                )
            _customCategories.value = nextCategories
            _merchantRules.value = cleaned.exactRules
            _exactMerchantRuleActions.value = cleaned.exactRuleActions
            _merchantPatternRules.value = cleaned.patternRules
            _merchantRuleLabels.value = cleaned.ruleLabels
            if (!isHydrated) {
                pendingMutations.addLast(CustomCategoryMutation.DeleteCustomCategory(trimmedId))
            } else if (cleaned.changed) {
                schedulePersistLocked(
                    categories = nextCategories,
                    groups = _customCategoryGroups.value,
                    rules = cleaned.exactRules,
                    patternRules = cleaned.patternRules,
                    ruleLabels = cleaned.ruleLabels,
                    exactRuleActions = cleaned.exactRuleActions,
                )
            } else {
                schedulePersistCategoriesOnlyLocked(nextCategories, _customCategoryGroups.value)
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
            val customId = categoryKey?.customIdOrNull
            val validCustomIds =
                if (!isHydrated && customId != null) {
                    _customCategories.value.mapTo(HashSet()) { it.id } + customId
                } else {
                    _customCategories.value.mapTo(HashSet()) { it.id }
                }
            val updated =
                applySetMerchantCategoryRuleState(
                    exactRules = _merchantRules.value,
                    exactRuleActions = _exactMerchantRuleActions.value,
                    ruleLabels = _merchantRuleLabels.value,
                    rawMerchant = merchantNormalized,
                    canonicalMerchant = canonicalMerchant,
                    categoryKey = categoryKey,
                    validCustomIds = validCustomIds,
                    reservedPatternRuleCount = _merchantPatternRules.value.size,
                )
            if (updated.changed) {
                _merchantRules.value = updated.exactRules
                _exactMerchantRuleActions.value = updated.exactRuleActions
                _merchantRuleLabels.value = updated.ruleLabels
            }
            if (!isHydrated) {
                pendingMutations.addLast(
                    CustomCategoryMutation.SetMerchantCategoryRule(
                        merchantNormalized = merchantNormalized,
                        categoryKey = categoryKey,
                    ),
                )
            } else if (updated.changed) {
                schedulePersistRulesOnlyLocked(
                    rules = updated.exactRules,
                    patternRules = _merchantPatternRules.value,
                    ruleLabels = updated.ruleLabels,
                    exactRuleActions = updated.exactRuleActions,
                )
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
        saveCategoryMerchantRule(
            pattern = pattern,
            matchMode = matchMode,
            categoryKey = categoryKey,
            replacingPattern = replacingPattern,
            replacingMatchMode = replacingMatchMode,
        )

    override fun saveMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        actions: PassbookMerchantRuleActions,
        replacingPattern: String?,
        replacingMatchMode: PassbookMerchantRuleMatchMode?,
    ): PassbookMerchantRuleSaveResult =
        coordinator.withLock {
            val customId = actions.effectiveCategoryKey?.customIdOrNull
            val validCustomIds =
                if (!isHydrated && customId != null) {
                    _customCategories.value.mapTo(HashSet()) { it.id } + customId
                } else {
                    _customCategories.value.mapTo(HashSet()) { it.id }
                }
            val applied =
                applySaveMultiActionMerchantRule(
                    exactRules = _merchantRules.value,
                    exactRuleActions = _exactMerchantRuleActions.value,
                    patternRules = _merchantPatternRules.value,
                    ruleLabels = _merchantRuleLabels.value,
                    pattern = pattern,
                    matchMode = matchMode,
                    actions = actions,
                    replacingPattern = replacingPattern,
                    replacingMatchMode = replacingMatchMode,
                    validCustomIds = validCustomIds,
                )
            if (applied.result is PassbookMerchantRuleSaveResult.Saved) {
                val changed =
                    applied.exactRules != _merchantRules.value ||
                        applied.exactRuleActions != _exactMerchantRuleActions.value ||
                        applied.patternRules != _merchantPatternRules.value ||
                        applied.ruleLabels != _merchantRuleLabels.value
                _merchantRules.value = applied.exactRules
                _exactMerchantRuleActions.value = applied.exactRuleActions
                _merchantPatternRules.value = applied.patternRules
                _merchantRuleLabels.value = applied.ruleLabels
                if (!isHydrated) {
                    pendingMutations.addLast(
                        CustomCategoryMutation.SaveMultiActionMerchantRule(
                            pattern = pattern,
                            matchMode = matchMode,
                            actions = actions,
                            replacingPattern = replacingPattern,
                            replacingMatchMode = replacingMatchMode,
                        ),
                    )
                } else if (changed) {
                    schedulePersistRulesOnlyLocked(
                        rules = applied.exactRules,
                        patternRules = applied.patternRules,
                        ruleLabels = applied.ruleLabels,
                        exactRuleActions = applied.exactRuleActions,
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
                    exactRuleActions = _exactMerchantRuleActions.value,
                    patternRules = _merchantPatternRules.value,
                    ruleLabels = _merchantRuleLabels.value,
                    pattern = pattern,
                    matchMode = matchMode,
                )
            if (applied.changed) {
                _merchantRules.value = applied.exactRules
                _exactMerchantRuleActions.value = applied.exactRuleActions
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
                schedulePersistRulesOnlyLocked(
                    rules = applied.exactRules,
                    patternRules = applied.patternRules,
                    ruleLabels = applied.ruleLabels,
                    exactRuleActions = applied.exactRuleActions,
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
        _customCategoryGroups.value = emptyList()
        _merchantRules.value = emptyMap()
        _exactMerchantRuleActions.value = emptyMap()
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
        _customCategoryGroups.value = state.customGroups
        _merchantRules.value = state.merchantRules
        _exactMerchantRuleActions.value = state.exactMerchantRuleActions
        _merchantPatternRules.value = state.merchantPatternRules
        _merchantRuleLabels.value = state.merchantRuleLabels
        isHydrated = true
        return CustomCategoryReplayResult(
            state = state,
            shouldClear = hasClearBarrier,
            shouldWrite = dirty,
        )
    }

    private fun schedulePersistCategoriesOnlyLocked(
        categories: List<PassbookCustomCategory>,
        groups: List<PassbookCategoryGroup>,
    ) {
        coordinator.enqueuePersistLocked {
            runCatching {
                PassbookCustomCategoryCodec.writeCustomCategories(
                    appMetadataDao = appMetadataDao,
                    customCategories = categories,
                    customGroups = groups,
                    nowMillis = clockMillis(),
                )
            }
        }
    }

    private fun schedulePersistRulesOnlyLocked(
        rules: Map<String, PassbookCategoryKey>,
        patternRules: List<PassbookMerchantPatternRule>,
        ruleLabels: Map<String, String>,
        exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    ) {
        coordinator.enqueuePersistLocked {
            runCatching {
                PassbookCustomCategoryCodec.writeMerchantRules(
                    appMetadataDao = appMetadataDao,
                    merchantRules = rules,
                    merchantPatternRules = patternRules,
                    merchantRuleLabels = ruleLabels,
                    exactMerchantRuleActions = exactRuleActions,
                    nowMillis = clockMillis(),
                )
            }
        }
    }

    @Suppress("LongParameterList")
    private fun schedulePersistLocked(
        categories: List<PassbookCustomCategory>,
        groups: List<PassbookCategoryGroup>,
        rules: Map<String, PassbookCategoryKey>,
        patternRules: List<PassbookMerchantPatternRule>,
        ruleLabels: Map<String, String>,
        exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    ) {
        val snapshot =
            PersistedPassbookCustomCategoryMetadata(
                customCategories = categories,
                merchantRules = rules,
                merchantPatternRules = patternRules,
                merchantRuleLabels = ruleLabels,
                exactMerchantRuleActions = exactRuleActions,
                customGroups = groups,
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

    data class AddCategoryGroup(
        val group: PassbookCategoryGroup,
    ) : CustomCategoryMutation

    data class RenameCategoryGroup(
        val groupId: String,
        val rawLabel: String,
        val iconKey: String?,
        val colorToken: String?,
        val nowMillis: Long,
    ) : CustomCategoryMutation

    data class DeleteCategoryGroup(
        val groupId: String,
        val nowMillis: Long,
    ) : CustomCategoryMutation

    data class SetMerchantCategoryRule(
        val merchantNormalized: String,
        val categoryKey: PassbookCategoryKey?,
    ) : CustomCategoryMutation

    data class SaveMultiActionMerchantRule(
        val pattern: String,
        val matchMode: PassbookMerchantRuleMatchMode,
        val actions: PassbookMerchantRuleActions,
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

@Suppress("CyclomaticComplexMethod")
private fun applyCustomCategoryMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation,
): CustomCategoryMutationApplied =
    when (command) {
        is CustomCategoryMutation.AddCustomCategory -> applyAddCustomCategoryMutation(state, command)
        is CustomCategoryMutation.DeleteCustomCategory -> applyDeleteCustomCategoryMutation(state, command)
        is CustomCategoryMutation.AddCategoryGroup -> applyAddCategoryGroupMutation(state, command)
        is CustomCategoryMutation.RenameCategoryGroup -> applyRenameCategoryGroupMutation(state, command)
        is CustomCategoryMutation.DeleteCategoryGroup -> applyDeleteCategoryGroupMutation(state, command)
        is CustomCategoryMutation.SetMerchantCategoryRule -> applySetMerchantCategoryRuleMutation(state, command)
        is CustomCategoryMutation.SaveMultiActionMerchantRule ->
            applySaveMultiActionMerchantRuleMutation(state, command)
        is CustomCategoryMutation.DeleteMerchantRule -> applyDeleteMerchantRuleMutation(state, command)
        CustomCategoryMutation.ClearAll ->
            CustomCategoryMutationApplied(
                state = PersistedPassbookCustomCategoryMetadata(emptyList(), emptyMap(), emptyList(), emptyMap()),
                changed =
                    state.customCategories.isNotEmpty() ||
                        state.customGroups.isNotEmpty() ||
                        state.merchantRules.isNotEmpty() ||
                        state.exactMerchantRuleActions.isNotEmpty() ||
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
        val resolvedGroupId = resolveValidCategoryGroupId(command.category.effectiveGroupId, state.customGroups)
        val normalizedCategory = command.category.copy(groupId = resolvedGroupId)
        CustomCategoryMutationApplied(
            state = state.copy(customCategories = existing + normalizedCategory),
            changed = true,
        )
    }
}

private fun applyAddCategoryGroupMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation.AddCategoryGroup,
): CustomCategoryMutationApplied {
    val existing = state.customGroups
    val duplicate =
        PassbookDefaultCategoryGroups.isBuiltInId(command.group.id) ||
            existing.any {
                it.id == command.group.id || it.label.equals(command.group.label, ignoreCase = true)
            } ||
            PassbookDefaultCategoryGroups.ALL.any { it.label.equals(command.group.label, ignoreCase = true) }
    return if (duplicate || existing.size >= MAX_CUSTOM_CATEGORY_GROUPS) {
        CustomCategoryMutationApplied(state = state, changed = false)
    } else {
        CustomCategoryMutationApplied(
            state = state.copy(customGroups = existing + command.group),
            changed = true,
        )
    }
}

private fun applyRenameCategoryGroupMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation.RenameCategoryGroup,
): CustomCategoryMutationApplied {
    val applied =
        applyRenameCategoryGroup(
            existingGroups = state.customGroups,
            groupId = command.groupId,
            rawLabel = command.rawLabel,
            iconKey = command.iconKey,
            colorToken = command.colorToken,
            nowMillis = command.nowMillis,
        )
    return if (applied.result is PassbookCategoryGroupSaveResult.Saved) {
        CustomCategoryMutationApplied(
            state = state.copy(customGroups = applied.groups),
            changed = applied.groups != state.customGroups,
        )
    } else {
        CustomCategoryMutationApplied(state = state, changed = false)
    }
}

private fun applyDeleteCategoryGroupMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation.DeleteCategoryGroup,
): CustomCategoryMutationApplied {
    val applied =
        applyDeleteCategoryGroup(
            existingGroups = state.customGroups,
            existingCategories = state.customCategories,
            groupId = command.groupId,
            nowMillis = command.nowMillis,
        )
    return CustomCategoryMutationApplied(
        state =
            state.copy(
                customGroups = applied.groups,
                customCategories = applied.categories,
            ),
        changed = applied.changed,
    )
}

private fun applyDeleteCustomCategoryMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation.DeleteCustomCategory,
): CustomCategoryMutationApplied {
    val nextCategories = state.customCategories.filterNot { it.id == command.categoryId }
    val cleaned =
        cleanupMerchantRulesForDeletedCategory(
            deletedCategoryKey = PassbookCategoryKey.custom(command.categoryId),
            exactRules = state.merchantRules,
            exactRuleActions = state.exactMerchantRuleActions,
            patternRules = state.merchantPatternRules,
            ruleLabels = state.merchantRuleLabels,
        )
    val changed = nextCategories.size != state.customCategories.size || cleaned.changed
    return CustomCategoryMutationApplied(
        state =
            PersistedPassbookCustomCategoryMetadata(
                customCategories = nextCategories,
                merchantRules = cleaned.exactRules,
                merchantPatternRules = cleaned.patternRules,
                merchantRuleLabels = cleaned.ruleLabels,
                exactMerchantRuleActions = cleaned.exactRuleActions,
                customGroups = state.customGroups,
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
    val updated =
        applySetMerchantCategoryRuleState(
            exactRules = state.merchantRules,
            exactRuleActions = state.exactMerchantRuleActions,
            ruleLabels = state.merchantRuleLabels,
            rawMerchant = command.merchantNormalized,
            canonicalMerchant = canonicalMerchant,
            categoryKey = command.categoryKey,
            validCustomIds = state.customCategories.mapTo(HashSet()) { it.id },
            reservedPatternRuleCount = state.merchantPatternRules.size,
        )
    return CustomCategoryMutationApplied(
        state =
            state.copy(
                merchantRules = updated.exactRules,
                exactMerchantRuleActions = updated.exactRuleActions,
                merchantRuleLabels = updated.ruleLabels,
            ),
        changed = updated.changed,
    )
}

private fun applySaveMultiActionMerchantRuleMutation(
    state: PersistedPassbookCustomCategoryMetadata,
    command: CustomCategoryMutation.SaveMultiActionMerchantRule,
): CustomCategoryMutationApplied {
    val applied =
        applySaveMultiActionMerchantRule(
            exactRules = state.merchantRules,
            exactRuleActions = state.exactMerchantRuleActions,
            patternRules = state.merchantPatternRules,
            ruleLabels = state.merchantRuleLabels,
            pattern = command.pattern,
            matchMode = command.matchMode,
            actions = command.actions,
            replacingPattern = command.replacingPattern,
            replacingMatchMode = command.replacingMatchMode,
            validCustomIds = state.customCategories.mapTo(HashSet()) { it.id },
        )
    val changed =
        applied.result is PassbookMerchantRuleSaveResult.Saved &&
            (
                applied.exactRules != state.merchantRules ||
                    applied.exactRuleActions != state.exactMerchantRuleActions ||
                    applied.patternRules != state.merchantPatternRules ||
                    applied.ruleLabels != state.merchantRuleLabels
            )
    return CustomCategoryMutationApplied(
        state =
            state.copy(
                merchantRules = applied.exactRules,
                exactMerchantRuleActions = applied.exactRuleActions,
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
            exactRuleActions = state.exactMerchantRuleActions,
            patternRules = state.merchantPatternRules,
            ruleLabels = state.merchantRuleLabels,
            pattern = command.pattern,
            matchMode = command.matchMode,
        )
    return CustomCategoryMutationApplied(
        state =
            state.copy(
                merchantRules = applied.exactRules,
                exactMerchantRuleActions = applied.exactRuleActions,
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

@Suppress("CyclomaticComplexMethod")
private fun sanitizeCustomCategoryGroups(groups: List<PassbookCategoryGroup>): List<PassbookCategoryGroup> {
    if (groups.isEmpty()) return emptyList()
    val seenIds = HashSet<String>()
    val seenLabels = HashSet<String>()
    val result = ArrayList<PassbookCategoryGroup>(groups.size.coerceAtMost(MAX_CUSTOM_CATEGORY_GROUPS))
    for (group in groups) {
        if (result.size >= MAX_CUSTOM_CATEGORY_GROUPS) break
        val normalizedId = normalizeCategoryGroupId(group.id).orEmpty()
        val normalizedLabel = normalizeCategoryGroupLabel(group.label)
        if (normalizedId.isEmpty() || normalizedLabel.isEmpty()) continue
        if (PassbookDefaultCategoryGroups.isBuiltInId(normalizedId)) continue
        if (PassbookDefaultCategoryGroups.ALL.any { it.label.equals(normalizedLabel, ignoreCase = true) }) continue
        if (!seenIds.add(normalizedId)) continue
        if (!seenLabels.add(normalizedLabel.lowercase(Locale.ROOT))) continue
        result.add(
            group.copy(
                id = normalizedId,
                label = normalizedLabel,
                iconKey = normalizeCategoryVisualToken(group.iconKey) ?: DEFAULT_CUSTOM_CATEGORY_ICON_KEY,
                colorToken = normalizeCategoryVisualToken(group.colorToken) ?: DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN,
                isBuiltIn = false,
            ),
        )
    }
    return result
}

private fun resolveValidCategoryGroupId(
    rawGroupId: String,
    customGroups: List<PassbookCategoryGroup>,
): String {
    val normalized = normalizeCategoryGroupId(rawGroupId).orEmpty()
    if (normalized.isEmpty()) return PassbookDefaultCategoryGroups.OTHER_ID
    if (PassbookDefaultCategoryGroups.isBuiltInId(normalized)) return normalized
    if (customGroups.any { it.id == normalized }) return normalized
    return PassbookDefaultCategoryGroups.OTHER_ID
}

private fun validateNewCategoryGroup(
    rawLabel: String,
    existing: List<PassbookCategoryGroup>,
): PassbookCategoryGroupValidationError? {
    val normalized = normalizeCategoryGroupLabel(rawLabel)
    if (normalized.isEmpty()) return PassbookCategoryGroupValidationError.EMPTY
    if (existing.size >= MAX_CUSTOM_CATEGORY_GROUPS) return PassbookCategoryGroupValidationError.LIMIT_REACHED
    val matchesBuiltIn =
        PassbookDefaultCategoryGroups.ALL.any { builtIn ->
            builtIn.label.equals(normalized, ignoreCase = true) ||
                builtIn.id.equals(normalized, ignoreCase = true)
        }
    if (matchesBuiltIn) return PassbookCategoryGroupValidationError.DUPLICATE
    if (existing.any { it.label.equals(normalized, ignoreCase = true) }) {
        return PassbookCategoryGroupValidationError.DUPLICATE
    }
    return null
}

private fun generateUniqueCategoryGroupId(
    label: String,
    existing: List<PassbookCategoryGroup>,
    idGenerator: () -> String,
): String {
    val slug =
        label
            .lowercase(Locale.ROOT)
            .replace(CATEGORY_SLUG_SEPARATOR_REGEX, "_")
            .trim('_')
            .take(18)
    val existingIds =
        existing.mapTo(HashSet(existing.size + PassbookDefaultCategoryGroups.ALL.size)) { it.id }.apply {
            PassbookDefaultCategoryGroups.ALL.forEach { add(it.id) }
        }
    val suffix = idGenerator().lowercase(Locale.ROOT).replace(CATEGORY_ID_NON_ALNUM_REGEX, "").ifEmpty { "grp" }
    val candidate = if (slug.isNotEmpty()) "grp_${slug}_$suffix" else "grp_$suffix"
    if (candidate !in existingIds) return candidate
    var counter = 2
    while ("${candidate}_$counter" in existingIds) {
        counter += 1
    }
    return "${candidate}_$counter"
}

private fun PassbookCustomCategoryStore.addCustomCategoryWithDefaults(rawLabel: String): PassbookCustomCategoryCreateResult =
    addCustomCategory(
        rawLabel = rawLabel,
        groupId = PassbookDefaultCategoryGroups.OTHER_ID,
        iconKey = DEFAULT_CUSTOM_CATEGORY_ICON_KEY,
        colorToken = DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN,
    )

private fun PassbookCustomCategoryStore.saveCategoryMerchantRule(
    pattern: String,
    matchMode: PassbookMerchantRuleMatchMode,
    categoryKey: PassbookCategoryKey,
    replacingPattern: String?,
    replacingMatchMode: PassbookMerchantRuleMatchMode?,
): PassbookMerchantRuleSaveResult {
    val targetCategory =
        categoryKey.targetOrNull
            ?: return PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.INVALID_CATEGORY)
    return saveMerchantRule(
        pattern = pattern,
        matchMode = matchMode,
        actions = PassbookMerchantRuleActions(categoryKey = targetCategory),
        replacingPattern = replacingPattern,
        replacingMatchMode = replacingMatchMode,
    )
}

private data class AddCustomCategoryOutcome(
    val categories: List<PassbookCustomCategory>,
    val result: PassbookCustomCategoryCreateResult,
)

@Suppress("LongParameterList")
private fun applyAddCustomCategory(
    existingCategories: List<PassbookCustomCategory>,
    existingGroups: List<PassbookCategoryGroup>,
    rawLabel: String,
    groupId: String,
    iconKey: String,
    colorToken: String,
    clockMillis: () -> Long,
    idGenerator: () -> String,
    validateGroupMembership: Boolean = true,
): AddCustomCategoryOutcome {
    val validation = validateNewCustomCategory(rawLabel, existingCategories)
    if (validation != null) {
        return AddCustomCategoryOutcome(
            categories = existingCategories,
            result = PassbookCustomCategoryCreateResult.Invalid(validation),
        )
    }
    val now = clockMillis()
    val normalizedLabel = normalizeCustomCategoryLabel(rawLabel)
    val resolvedGroupId =
        if (validateGroupMembership) {
            resolveValidCategoryGroupId(groupId, existingGroups)
        } else {
            normalizeCategoryGroupId(groupId) ?: PassbookDefaultCategoryGroups.OTHER_ID
        }
    val created =
        PassbookCustomCategory(
            id = generateUniqueCustomCategoryId(normalizedLabel, existingCategories, idGenerator),
            label = normalizedLabel,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
            groupId = resolvedGroupId,
            iconKey = normalizeCategoryVisualToken(iconKey) ?: DEFAULT_CUSTOM_CATEGORY_ICON_KEY,
            colorToken = normalizeCategoryVisualToken(colorToken) ?: DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN,
            sortOrder = existingCategories.size,
        )
    return AddCustomCategoryOutcome(
        categories = existingCategories + created,
        result = PassbookCustomCategoryCreateResult.Created(created),
    )
}

private data class AddCategoryGroupOutcome(
    val groups: List<PassbookCategoryGroup>,
    val result: PassbookCategoryGroupSaveResult,
)

@Suppress("LongParameterList")
private fun applyAddCategoryGroup(
    existingGroups: List<PassbookCategoryGroup>,
    rawLabel: String,
    iconKey: String,
    colorToken: String,
    clockMillis: () -> Long,
    idGenerator: () -> String,
): AddCategoryGroupOutcome {
    val validation = validateNewCategoryGroup(rawLabel, existingGroups)
    if (validation != null) {
        return AddCategoryGroupOutcome(
            groups = existingGroups,
            result = PassbookCategoryGroupSaveResult.Invalid(validation),
        )
    }
    val now = clockMillis()
    val normalizedLabel = normalizeCategoryGroupLabel(rawLabel)
    val created =
        PassbookCategoryGroup(
            id = generateUniqueCategoryGroupId(normalizedLabel, existingGroups, idGenerator),
            label = normalizedLabel,
            iconKey = normalizeCategoryVisualToken(iconKey) ?: DEFAULT_CUSTOM_CATEGORY_ICON_KEY,
            colorToken = normalizeCategoryVisualToken(colorToken) ?: DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN,
            sortOrder = PassbookDefaultCategoryGroups.ALL.size + existingGroups.size,
            isBuiltIn = false,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )
    return AddCategoryGroupOutcome(
        groups = existingGroups + created,
        result = PassbookCategoryGroupSaveResult.Saved(created),
    )
}

private data class RenameCategoryGroupOutcome(
    val groups: List<PassbookCategoryGroup>,
    val result: PassbookCategoryGroupSaveResult,
)

@Suppress("LongParameterList")
private fun applyRenameCategoryGroup(
    existingGroups: List<PassbookCategoryGroup>,
    groupId: String,
    rawLabel: String,
    iconKey: String?,
    colorToken: String?,
    nowMillis: Long,
): RenameCategoryGroupOutcome {
    val normalizedId = normalizeCategoryGroupId(groupId)
    if (PassbookDefaultCategoryGroups.isBuiltInId(normalizedId)) {
        return RenameCategoryGroupOutcome(
            groups = existingGroups,
            result = PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.BUILT_IN_IMMUTABLE),
        )
    }
    val existingIndex = existingGroups.indexOfFirst { it.id == normalizedId }
    if (existingIndex < 0) {
        return RenameCategoryGroupOutcome(
            groups = existingGroups,
            result = PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.NOT_FOUND),
        )
    }
    val normalizedLabel = normalizeCategoryGroupLabel(rawLabel)
    if (normalizedLabel.isEmpty()) {
        return RenameCategoryGroupOutcome(
            groups = existingGroups,
            result = PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.EMPTY),
        )
    }
    val matchesBuiltIn =
        PassbookDefaultCategoryGroups.ALL.any { builtIn ->
            builtIn.label.equals(normalizedLabel, ignoreCase = true) ||
                builtIn.id.equals(normalizedLabel, ignoreCase = true)
        }
    val matchesOtherCustom =
        existingGroups.any { it.id != normalizedId && it.label.equals(normalizedLabel, ignoreCase = true) }
    if (matchesBuiltIn || matchesOtherCustom) {
        return RenameCategoryGroupOutcome(
            groups = existingGroups,
            result = PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.DUPLICATE),
        )
    }
    val current = existingGroups[existingIndex]
    val updated =
        current.copy(
            label = normalizedLabel,
            iconKey =
                iconKey?.let { normalizeCategoryVisualToken(it) } ?: current.iconKey,
            colorToken =
                colorToken?.let { normalizeCategoryVisualToken(it) } ?: current.colorToken,
            updatedAtEpochMillis = nowMillis,
        )
    val nextGroups = existingGroups.toMutableList().apply { set(existingIndex, updated) }
    return RenameCategoryGroupOutcome(
        groups = nextGroups,
        result = PassbookCategoryGroupSaveResult.Saved(updated),
    )
}

private data class DeleteCategoryGroupOutcome(
    val groups: List<PassbookCategoryGroup>,
    val categories: List<PassbookCustomCategory>,
    val changed: Boolean,
)

private fun applyDeleteCategoryGroup(
    existingGroups: List<PassbookCategoryGroup>,
    existingCategories: List<PassbookCustomCategory>,
    groupId: String,
    nowMillis: Long,
): DeleteCategoryGroupOutcome {
    val normalizedId = normalizeCategoryGroupId(groupId).orEmpty()
    if (normalizedId.isEmpty() || PassbookDefaultCategoryGroups.isBuiltInId(normalizedId)) {
        return DeleteCategoryGroupOutcome(
            groups = existingGroups,
            categories = existingCategories,
            changed = false,
        )
    }
    val nextGroups = existingGroups.filterNot { it.id == normalizedId }
    val groupRemoved = nextGroups.size != existingGroups.size
    var categoriesReassigned = false
    val nextCategories =
        existingCategories.map { category ->
            if (category.effectiveGroupId == normalizedId) {
                categoriesReassigned = true
                category.copy(
                    groupId = PassbookDefaultCategoryGroups.OTHER_ID,
                    updatedAtEpochMillis = nowMillis,
                )
            } else {
                category
            }
        }
    return DeleteCategoryGroupOutcome(
        groups = nextGroups,
        categories = nextCategories,
        changed = groupRemoved || categoriesReassigned,
    )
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

private fun sanitizeExactMerchantRuleActions(
    exactRuleActions: Map<String, PassbookMerchantRuleActions>,
): Map<String, PassbookMerchantRuleActions> {
    if (exactRuleActions.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, PassbookMerchantRuleActions>()
    exactRuleActions.entries.take(MAX_MERCHANT_CATEGORY_RULES).forEach { (merchant, rawActions) ->
        val canonicalMerchant = normalizeExactMerchantRuleKey(merchant)
        val normalized = rawActions.normalized()
        if (canonicalMerchant.isNotEmpty() && normalized.hasAnyAction && !normalized.isCategoryOnly) {
            result[canonicalMerchant] = normalized
        }
    }
    return result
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
        if (normalizedPattern.isEmpty()) continue
        val parsedKey =
            rule.effectiveCategoryKey?.let { PassbookCategoryKey.fromPersistedOrNull(it.rawKey) }
                ?: PassbookCategoryKey.KEEP_CURRENT
        val normalizedRule =
            PassbookMerchantPatternRule(
                pattern = normalizedPattern,
                categoryKey = parsedKey,
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                renameMerchantTo = normalizeMerchantRenameTarget(rule.renameMerchantTo),
                tagsToAdd = normalizeMerchantRuleTags(rule.tagsToAdd),
                excludeFromSpend = rule.excludeFromSpend,
            )
        if (normalizedRule.hasAnyAction) {
            deduped[normalizedPattern] = normalizedRule
        }
    }
    return deduped.values.toList()
}

private data class CleanedMerchantRulesOutcome(
    val exactRules: Map<String, PassbookCategoryKey>,
    val exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    val patternRules: List<PassbookMerchantPatternRule>,
    val ruleLabels: Map<String, String>,
    val changed: Boolean,
)

private fun cleanupMerchantRulesForDeletedCategory(
    deletedCategoryKey: PassbookCategoryKey,
    exactRules: Map<String, PassbookCategoryKey>,
    exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    patternRules: List<PassbookMerchantPatternRule>,
    ruleLabels: Map<String, String>,
): CleanedMerchantRulesOutcome {
    val nextExactRules = exactRules.filterValues { it != deletedCategoryKey }
    val nextExactActions = LinkedHashMap<String, PassbookMerchantRuleActions>(exactRuleActions.size)
    for ((merchant, actions) in exactRuleActions) {
        val updated =
            if (actions.effectiveCategoryKey == deletedCategoryKey) {
                actions.copy(categoryKey = null).normalized()
            } else {
                actions
            }
        if (updated.hasAnyAction && !updated.isCategoryOnly) {
            nextExactActions[merchant] = updated
        }
    }
    val nextPatternRules =
        patternRules.mapNotNull { rule ->
            if (rule.effectiveCategoryKey == deletedCategoryKey) {
                val updated = rule.copy(categoryKey = PassbookCategoryKey.KEEP_CURRENT)
                updated.takeIf { it.hasAnyAction }
            } else {
                rule
            }
        }
    val validExactKeys = nextExactRules.keys + nextExactActions.keys
    val nextRuleLabels = ruleLabels.filterKeys { it in validExactKeys }
    val changed =
        nextExactRules != exactRules ||
            nextExactActions != exactRuleActions ||
            nextPatternRules != patternRules ||
            nextRuleLabels != ruleLabels
    return CleanedMerchantRulesOutcome(
        exactRules = nextExactRules,
        exactRuleActions = nextExactActions,
        patternRules = nextPatternRules,
        ruleLabels = nextRuleLabels,
        changed = changed,
    )
}

private data class SetMerchantCategoryRuleOutcome(
    val exactRules: Map<String, PassbookCategoryKey>,
    val exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    val ruleLabels: Map<String, String>,
    val changed: Boolean,
)

@Suppress("LongParameterList")
private fun applySetMerchantCategoryRuleState(
    exactRules: Map<String, PassbookCategoryKey>,
    exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    ruleLabels: Map<String, String>,
    rawMerchant: String,
    canonicalMerchant: String,
    categoryKey: PassbookCategoryKey?,
    validCustomIds: Set<String>,
    reservedPatternRuleCount: Int,
): SetMerchantCategoryRuleOutcome {
    val nextRules =
        updateMerchantRuleMap(
            current = exactRules,
            merchantNormalized = canonicalMerchant,
            categoryKey = categoryKey,
            validCustomIds = validCustomIds,
            reservedPatternRuleCount = reservedPatternRuleCount,
        )
    val nextExactActions = LinkedHashMap(exactRuleActions)
    val existingActions = nextExactActions[canonicalMerchant]
    if (existingActions != null) {
        val updatedActions =
            existingActions.copy(categoryKey = nextRules[canonicalMerchant]).normalized()
        if (updatedActions.hasAnyAction && !updatedActions.isCategoryOnly) {
            nextExactActions[canonicalMerchant] = updatedActions
        } else {
            nextExactActions.remove(canonicalMerchant)
        }
    }
    val validExactKeys = nextRules.keys + nextExactActions.keys
    val nextLabels =
        updateMerchantRuleLabels(
            current = ruleLabels,
            canonicalMerchant = canonicalMerchant,
            rawLabel = rawMerchant,
            validExactKeys = validExactKeys,
            isRemoval = canonicalMerchant !in validExactKeys,
        )
    val changed =
        nextRules != exactRules ||
            nextExactActions != exactRuleActions ||
            nextLabels != ruleLabels
    return SetMerchantCategoryRuleOutcome(
        exactRules = nextRules,
        exactRuleActions = nextExactActions,
        ruleLabels = nextLabels,
        changed = changed,
    )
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
    val exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    val patternRules: List<PassbookMerchantPatternRule>,
    val ruleLabels: Map<String, String>,
    val result: PassbookMerchantRuleSaveResult,
)

private data class DeleteMerchantRuleOutcome(
    val exactRules: Map<String, PassbookCategoryKey>,
    val exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    val patternRules: List<PassbookMerchantPatternRule>,
    val ruleLabels: Map<String, String>,
    val changed: Boolean,
)

@Suppress("LongParameterList")
private fun applySaveMultiActionMerchantRule(
    exactRules: Map<String, PassbookCategoryKey>,
    exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    patternRules: List<PassbookMerchantPatternRule>,
    ruleLabels: Map<String, String>,
    pattern: String,
    matchMode: PassbookMerchantRuleMatchMode,
    actions: PassbookMerchantRuleActions,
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
    val sanitizedActions = actions.normalized()
    val parsedKey = sanitizedActions.effectiveCategoryKey?.let { PassbookCategoryKey.fromPersistedOrNull(it.rawKey) }
    val effectiveReplacingMode = replacingMatchMode ?: matchMode
    val baseExact = removeReplacingExactRule(exactRules, replacingPattern, effectiveReplacingMode)
    val baseExactActions = removeReplacingExactRuleActions(exactRuleActions, replacingPattern, effectiveReplacingMode)
    val baseValidExactKeys = baseExact.keys + baseExactActions.keys
    val baseLabels = removeReplacingExactRuleLabel(ruleLabels, replacingPattern, effectiveReplacingMode, baseValidExactKeys)
    val basePattern = removeReplacingPatternRule(patternRules, replacingPattern, effectiveReplacingMode)
    val validationError =
        validateMultiActionMerchantRuleSave(
            rawPattern = pattern,
            normalizedPattern = normalizedPattern,
            sanitizedActions = sanitizedActions,
            parsedKey = parsedKey,
            matchMode = matchMode,
            baseExactKeys = baseValidExactKeys,
            basePattern = basePattern,
            validCustomIds = validCustomIds,
        )
    if (validationError != null) {
        return SaveMerchantRuleOutcome(
            exactRules = exactRules,
            exactRuleActions = exactRuleActions,
            patternRules = patternRules,
            ruleLabels = ruleLabels,
            result = PassbookMerchantRuleSaveResult.Invalid(validationError),
        )
    }
    return buildSavedMultiActionMerchantRuleOutcome(
        baseExact = baseExact,
        baseExactActions = baseExactActions,
        basePattern = basePattern,
        baseLabels = baseLabels,
        normalizedPattern = normalizedPattern,
        displayLabel = displayLabel,
        matchMode = matchMode,
        sanitizedActions = sanitizedActions.copy(categoryKey = parsedKey),
    )
}

@Suppress("LongParameterList")
private fun buildSavedMultiActionMerchantRuleOutcome(
    baseExact: Map<String, PassbookCategoryKey>,
    baseExactActions: Map<String, PassbookMerchantRuleActions>,
    basePattern: List<PassbookMerchantPatternRule>,
    baseLabels: Map<String, String>,
    normalizedPattern: String,
    displayLabel: String,
    matchMode: PassbookMerchantRuleMatchMode,
    sanitizedActions: PassbookMerchantRuleActions,
): SaveMerchantRuleOutcome {
    val isExact = matchMode == PassbookMerchantRuleMatchMode.EXACT
    val targetCategory = sanitizedActions.effectiveCategoryKey
    val nextExact =
        if (!isExact) {
            baseExact
        } else {
            LinkedHashMap(baseExact).apply {
                if (targetCategory != null) put(normalizedPattern, targetCategory) else remove(normalizedPattern)
            }
        }
    val nextExactActions =
        if (!isExact) {
            baseExactActions
        } else {
            LinkedHashMap(baseExactActions).apply {
                if (sanitizedActions.isCategoryOnly) remove(normalizedPattern) else put(normalizedPattern, sanitizedActions)
            }
        }
    val nextLabels = if (isExact) LinkedHashMap(baseLabels).apply { put(normalizedPattern, displayLabel) } else baseLabels
    val nextPattern =
        if (!isExact) {
            basePattern +
                PassbookMerchantPatternRule(
                    pattern = normalizedPattern,
                    categoryKey = targetCategory ?: PassbookCategoryKey.KEEP_CURRENT,
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                    renameMerchantTo = sanitizedActions.renameMerchantTo,
                    tagsToAdd = sanitizedActions.tagsToAdd,
                    excludeFromSpend = sanitizedActions.excludeFromSpend,
                )
        } else {
            basePattern
        }
    return SaveMerchantRuleOutcome(
        exactRules = nextExact,
        exactRuleActions = nextExactActions,
        patternRules = nextPattern,
        ruleLabels = nextLabels,
        result =
            PassbookMerchantRuleSaveResult.Saved(
                PassbookMerchantRuleEntry(
                    pattern = normalizedPattern,
                    matchMode = matchMode,
                    categoryKey = targetCategory ?: PassbookCategoryKey.KEEP_CURRENT,
                    displayLabel = if (isExact) displayLabel else normalizedPattern,
                    renameMerchantTo = sanitizedActions.renameMerchantTo,
                    tagsToAdd = sanitizedActions.tagsToAdd,
                    excludeFromSpend = sanitizedActions.excludeFromSpend,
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

private fun removeReplacingExactRuleActions(
    exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    replacingPattern: String?,
    replacingMatchMode: PassbookMerchantRuleMatchMode?,
): Map<String, PassbookMerchantRuleActions> {
    val canonical =
        replacingPattern?.let(::normalizeExactMerchantRuleKey)?.takeIf { it.isNotEmpty() } ?: return exactRuleActions
    return if (replacingMatchMode == PassbookMerchantRuleMatchMode.EXACT) exactRuleActions - canonical else exactRuleActions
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
private fun validateMultiActionMerchantRuleSave(
    rawPattern: String,
    normalizedPattern: String,
    sanitizedActions: PassbookMerchantRuleActions,
    parsedKey: PassbookCategoryKey?,
    matchMode: PassbookMerchantRuleMatchMode,
    baseExactKeys: Set<String>,
    basePattern: List<PassbookMerchantPatternRule>,
    validCustomIds: Set<String>,
): PassbookMerchantRuleValidationError? {
    if (normalizedPattern.isEmpty()) return PassbookMerchantRuleValidationError.EMPTY_PATTERN
    if (
        matchMode == PassbookMerchantRuleMatchMode.CONTAINS &&
        countMerchantRuleAlphanumericChars(rawPattern) < MIN_CONTAINS_RULE_ALPHANUMERIC_LENGTH
    ) {
        return PassbookMerchantRuleValidationError.PATTERN_TOO_SHORT
    }
    if (!sanitizedActions.hasAnyAction) {
        return PassbookMerchantRuleValidationError.NO_ACTIONS_CONFIGURED
    }
    val requestedCategory = sanitizedActions.effectiveCategoryKey
    if (requestedCategory != null) {
        val customId = parsedKey?.customIdOrNull
        if (parsedKey == null || (customId != null && customId !in validCustomIds)) {
            return PassbookMerchantRuleValidationError.INVALID_CATEGORY
        }
    }
    val isDuplicate =
        when (matchMode) {
            PassbookMerchantRuleMatchMode.EXACT -> normalizedPattern in baseExactKeys
            PassbookMerchantRuleMatchMode.CONTAINS ->
                basePattern.any { normalizeMerchantRuleKey(it.pattern) == normalizedPattern }
        }
    if (isDuplicate) return PassbookMerchantRuleValidationError.DUPLICATE_RULE
    if (baseExactKeys.size + basePattern.size >= MAX_MERCHANT_CATEGORY_RULES) {
        return PassbookMerchantRuleValidationError.LIMIT_REACHED
    }
    return null
}

@Suppress("LongParameterList")
private fun applyDeleteMerchantRule(
    exactRules: Map<String, PassbookCategoryKey>,
    exactRuleActions: Map<String, PassbookMerchantRuleActions>,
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
            exactRuleActions = exactRuleActions,
            patternRules = patternRules,
            ruleLabels = ruleLabels,
            changed = false,
        )
    }
    return when (matchMode) {
        PassbookMerchantRuleMatchMode.EXACT -> {
            val nextExact = exactRules - normalizedPattern
            val nextExactActions = exactRuleActions - normalizedPattern
            val nextLabels = ruleLabels - normalizedPattern
            DeleteMerchantRuleOutcome(
                exactRules = nextExact,
                exactRuleActions = nextExactActions,
                patternRules = patternRules,
                ruleLabels = nextLabels,
                changed = nextExact.size != exactRules.size || nextExactActions.size != exactRuleActions.size,
            )
        }

        PassbookMerchantRuleMatchMode.CONTAINS -> {
            val nextPattern = patternRules.filterNot { normalizeMerchantRuleKey(it.pattern) == normalizedPattern }
            DeleteMerchantRuleOutcome(
                exactRules = exactRules,
                exactRuleActions = exactRuleActions,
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
