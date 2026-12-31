@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import java.util.Locale

internal const val MAX_CUSTOM_CATEGORIES: Int = 50
internal const val MAX_CUSTOM_CATEGORY_GROUPS: Int = 20
internal const val MAX_MERCHANT_CATEGORY_RULES: Int = 500
internal const val MAX_CUSTOM_CATEGORY_LABEL_LENGTH: Int = 32
internal const val MAX_CATEGORY_GROUP_LABEL_LENGTH: Int = 32
internal const val MAX_MERCHANT_RENAME_LENGTH: Int = 64
internal const val MIN_CONTAINS_RULE_ALPHANUMERIC_LENGTH: Int = 3
internal const val DEFAULT_CUSTOM_CATEGORY_ICON_KEY: String = "category"
internal const val DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN: String = "slate"

/**
 * String-backed adapter representing either a built-in [PassbookExpenseCategory]
 * (persisted as its enum name, e.g. `"FOOD_AND_DINING"`) or a user-defined custom category
 * (persisted as `"custom:<id>"`).
 *
 * Allows existing `passbook_category_overrides` and `passbook_monthly_budgets` Room tables
 * to store both built-in and custom category keys with zero schema migration.
 */
@JvmInline
value class PassbookCategoryKey(
    val rawKey: String,
) {
    val isKeepCurrent: Boolean
        get() = rawKey.isEmpty()

    val targetOrNull: PassbookCategoryKey?
        get() = takeUnless { isKeepCurrent }

    val isCustom: Boolean
        get() = rawKey.startsWith(CUSTOM_PREFIX)

    val customIdOrNull: String?
        get() = rawKey.removePrefix(CUSTOM_PREFIX).takeIf { isCustom && it.isNotBlank() }

    val builtInOrNull: PassbookExpenseCategory?
        get() = if (isCustom || isKeepCurrent) null else PassbookExpenseCategory.fromPersistedNameOrNull(rawKey)

    companion object {
        const val CUSTOM_PREFIX: String = "custom:"
        val KEEP_CURRENT: PassbookCategoryKey = PassbookCategoryKey("")

        fun of(category: PassbookExpenseCategory): PassbookCategoryKey = PassbookCategoryKey(category.name)

        fun custom(categoryId: String): PassbookCategoryKey = PassbookCategoryKey("$CUSTOM_PREFIX${categoryId.trim()}")

        fun fromPersistedOrNull(raw: String?): PassbookCategoryKey? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            PassbookExpenseCategory.fromPersistedNameOrNull(trimmed)?.let { builtIn ->
                return of(builtIn)
            }
            if (trimmed.startsWith(CUSTOM_PREFIX, ignoreCase = true)) {
                val id = trimmed.substring(CUSTOM_PREFIX.length).trim()
                if (id.isNotEmpty()) {
                    return PassbookCategoryKey("$CUSTOM_PREFIX$id")
                }
            }
            return null
        }
    }
}

/**
 * Parent category group used to organize built-in and custom expense categories
 * across pickers, budgets, and spend analytics rollups.
 */
data class PassbookCategoryGroup(
    val id: String,
    val label: String,
    val iconKey: String? = null,
    val colorToken: String? = null,
    val sortOrder: Int = 0,
    val isBuiltIn: Boolean = false,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = createdAtEpochMillis,
) {
    val effectiveIconKey: String
        get() = normalizeCategoryVisualToken(iconKey) ?: DEFAULT_CUSTOM_CATEGORY_ICON_KEY

    val effectiveColorToken: String
        get() = normalizeCategoryVisualToken(colorToken) ?: DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN
}

/**
 * Default offline parent category groups shipped with Passbook.
 */
object PassbookDefaultCategoryGroups {
    const val ESSENTIALS_ID: String = "essentials"
    const val LIFESTYLE_ID: String = "lifestyle"
    const val FINANCIAL_ID: String = "financial"
    const val OTHER_ID: String = "other"

    val ESSENTIALS: PassbookCategoryGroup =
        PassbookCategoryGroup(
            id = ESSENTIALS_ID,
            label = "Essentials",
            iconKey = "home",
            colorToken = "teal",
            sortOrder = 0,
            isBuiltIn = true,
        )

    val LIFESTYLE: PassbookCategoryGroup =
        PassbookCategoryGroup(
            id = LIFESTYLE_ID,
            label = "Lifestyle",
            iconKey = "shopping",
            colorToken = "purple",
            sortOrder = 1,
            isBuiltIn = true,
        )

    val FINANCIAL: PassbookCategoryGroup =
        PassbookCategoryGroup(
            id = FINANCIAL_ID,
            label = "Financial",
            iconKey = "account_balance",
            colorToken = "blue",
            sortOrder = 2,
            isBuiltIn = true,
        )

    val OTHER: PassbookCategoryGroup =
        PassbookCategoryGroup(
            id = OTHER_ID,
            label = "Other",
            iconKey = "category",
            colorToken = "slate",
            sortOrder = 3,
            isBuiltIn = true,
        )

    val ALL: List<PassbookCategoryGroup> = listOf(ESSENTIALS, LIFESTYLE, FINANCIAL, OTHER)
    val BUILT_IN_IDS: Set<String> = setOf(ESSENTIALS_ID, LIFESTYLE_ID, FINANCIAL_ID, OTHER_ID)
    private val BY_ID: Map<String, PassbookCategoryGroup> = ALL.associateBy { it.id }

    fun fromIdOrNull(rawId: String?): PassbookCategoryGroup? {
        val normalized = normalizeCategoryGroupId(rawId) ?: return null
        return BY_ID[normalized]
    }

    fun isBuiltInId(rawId: String?): Boolean {
        val normalized = normalizeCategoryGroupId(rawId) ?: return false
        return normalized in BUILT_IN_IDS
    }
}

enum class PassbookCategoryGroupValidationError {
    EMPTY,
    DUPLICATE,
    LIMIT_REACHED,
    BUILT_IN_IMMUTABLE,
    NOT_FOUND,
}

sealed interface PassbookCategoryGroupSaveResult {
    data class Saved(
        val group: PassbookCategoryGroup,
    ) : PassbookCategoryGroupSaveResult

    data class Invalid(
        val error: PassbookCategoryGroupValidationError,
    ) : PassbookCategoryGroupSaveResult
}

/**
 * User-defined custom expense category persisted in encrypted `app_metadata`.
 */
data class PassbookCustomCategory(
    val id: String,
    val label: String,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = createdAtEpochMillis,
    val groupId: String? = null,
    val iconKey: String? = null,
    val colorToken: String? = null,
    val sortOrder: Int = 0,
) {
    val key: PassbookCategoryKey
        get() = PassbookCategoryKey.custom(id)

    val effectiveGroupId: String
        get() = normalizeCategoryGroupId(groupId) ?: PassbookDefaultCategoryGroups.OTHER_ID

    val effectiveIconKey: String
        get() = normalizeCategoryVisualToken(iconKey) ?: DEFAULT_CUSTOM_CATEGORY_ICON_KEY

    val effectiveColorToken: String
        get() = normalizeCategoryVisualToken(colorToken) ?: DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN
}

/**
 * Resolved expense category with stable key, display label, parent group, and curated visual tokens
 * for filters, budgets, analytics, manual cash entry, and CSV export.
 */
data class PassbookResolvedCategory(
    val key: PassbookCategoryKey,
    val label: String,
    val builtIn: PassbookExpenseCategory? = key.builtInOrNull,
    val isCustom: Boolean = key.isCustom,
    val groupId: String = builtIn?.defaultGroupId ?: PassbookDefaultCategoryGroups.OTHER_ID,
    val iconKey: String = builtIn?.defaultIconKey ?: DEFAULT_CUSTOM_CATEGORY_ICON_KEY,
    val colorToken: String = builtIn?.defaultColorToken ?: DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN,
    val sortOrder: Int = builtIn?.ordinal ?: 0,
) {
    companion object {
        fun ofBuiltIn(category: PassbookExpenseCategory): PassbookResolvedCategory =
            PassbookResolvedCategory(
                key = PassbookCategoryKey.of(category),
                label = category.label,
                builtIn = category,
                isCustom = false,
                groupId = category.defaultGroupId,
                iconKey = category.defaultIconKey,
                colorToken = category.defaultColorToken,
                sortOrder = category.ordinal,
            )

        fun ofCustom(customCategory: PassbookCustomCategory): PassbookResolvedCategory =
            PassbookResolvedCategory(
                key = customCategory.key,
                label = customCategory.label,
                builtIn = null,
                isCustom = true,
                groupId = customCategory.effectiveGroupId,
                iconKey = customCategory.effectiveIconKey,
                colorToken = customCategory.effectiveColorToken,
                sortOrder = customCategory.sortOrder,
            )
    }
}

enum class PassbookCustomCategoryValidationError {
    EMPTY,
    DUPLICATE,
    LIMIT_REACHED,
}

sealed interface PassbookCustomCategoryCreateResult {
    data class Created(
        val category: PassbookCustomCategory,
    ) : PassbookCustomCategoryCreateResult

    data class Invalid(
        val error: PassbookCustomCategoryValidationError,
    ) : PassbookCustomCategoryCreateResult
}

enum class PassbookMerchantRuleMatchMode {
    EXACT,
    CONTAINS,
}

/**
 * Resolved multi-action bundle for a matching merchant rule.
 *
 * Any non-empty subset of [categoryKey], [renameMerchantTo], [tagsToAdd], and [excludeFromSpend]
 * may be configured.
 */
data class PassbookMerchantRuleActions(
    val categoryKey: PassbookCategoryKey? = null,
    val renameMerchantTo: String? = null,
    val tagsToAdd: List<String> = emptyList(),
    val excludeFromSpend: Boolean = false,
) {
    val effectiveCategoryKey: PassbookCategoryKey?
        get() = categoryKey?.targetOrNull

    val normalizedRenameMerchantTo: String?
        get() = normalizeMerchantRenameTarget(renameMerchantTo)

    val normalizedTagsToAdd: List<String>
        get() = normalizeMerchantRuleTags(tagsToAdd)

    val hasAnyAction: Boolean
        get() =
            effectiveCategoryKey != null ||
                normalizedRenameMerchantTo != null ||
                normalizedTagsToAdd.isNotEmpty() ||
                excludeFromSpend

    val isCategoryOnly: Boolean
        get() =
            effectiveCategoryKey != null &&
                normalizedRenameMerchantTo == null &&
                normalizedTagsToAdd.isEmpty() &&
                !excludeFromSpend

    fun normalized(): PassbookMerchantRuleActions =
        PassbookMerchantRuleActions(
            categoryKey = effectiveCategoryKey,
            renameMerchantTo = normalizedRenameMerchantTo,
            tagsToAdd = normalizedTagsToAdd,
            excludeFromSpend = excludeFromSpend,
        )

    companion object {
        val EMPTY: PassbookMerchantRuleActions = PassbookMerchantRuleActions()
    }
}

/**
 * Pattern-based merchant rule persisted alongside exact merchant rules
 * under `passbook_merchant_category_rules_json`.
 */
data class PassbookMerchantPatternRule(
    val pattern: String,
    val categoryKey: PassbookCategoryKey = PassbookCategoryKey.KEEP_CURRENT,
    val matchMode: PassbookMerchantRuleMatchMode = PassbookMerchantRuleMatchMode.CONTAINS,
    val renameMerchantTo: String? = null,
    val tagsToAdd: List<String> = emptyList(),
    val excludeFromSpend: Boolean = false,
) {
    val effectiveCategoryKey: PassbookCategoryKey?
        get() = categoryKey.targetOrNull

    val actions: PassbookMerchantRuleActions
        get() =
            PassbookMerchantRuleActions(
                categoryKey = effectiveCategoryKey,
                renameMerchantTo = normalizeMerchantRenameTarget(renameMerchantTo),
                tagsToAdd = normalizeMerchantRuleTags(tagsToAdd),
                excludeFromSpend = excludeFromSpend,
            )

    val hasAnyAction: Boolean
        get() = actions.hasAnyAction
}

/**
 * Unified representation of either an exact or contains merchant rule for the Rules Manager UI.
 */
data class PassbookMerchantRuleEntry(
    val pattern: String,
    val matchMode: PassbookMerchantRuleMatchMode,
    val categoryKey: PassbookCategoryKey = PassbookCategoryKey.KEEP_CURRENT,
    val displayLabel: String = pattern,
    val renameMerchantTo: String? = null,
    val tagsToAdd: List<String> = emptyList(),
    val excludeFromSpend: Boolean = false,
) {
    val effectiveCategoryKey: PassbookCategoryKey?
        get() = categoryKey.targetOrNull

    val actions: PassbookMerchantRuleActions
        get() =
            PassbookMerchantRuleActions(
                categoryKey = effectiveCategoryKey,
                renameMerchantTo = normalizeMerchantRenameTarget(renameMerchantTo),
                tagsToAdd = normalizeMerchantRuleTags(tagsToAdd),
                excludeFromSpend = excludeFromSpend,
            )

    val hasAnyAction: Boolean
        get() = actions.hasAnyAction
}

enum class PassbookMerchantRuleValidationError {
    EMPTY_PATTERN,
    PATTERN_TOO_SHORT,
    DUPLICATE_RULE,
    LIMIT_REACHED,
    INVALID_CATEGORY,
    NO_ACTIONS_CONFIGURED,
}

sealed interface PassbookMerchantRuleSaveResult {
    data class Saved(
        val rule: PassbookMerchantRuleEntry,
    ) : PassbookMerchantRuleSaveResult

    data class Invalid(
        val error: PassbookMerchantRuleValidationError,
    ) : PassbookMerchantRuleSaveResult
}

/**
 * Live match preview summary for a candidate or saved merchant rule against historical transactions.
 */
data class PassbookMerchantRuleMatchPreview(
    val totalMatchedCount: Int = 0,
    val conflictingOverrideCount: Int = 0,
    val conflictingTransactionIds: Set<String> = emptySet(),
    val conflictingExclusionTransactionIds: Set<String> = emptySet(),
    val renameAffectedCount: Int = 0,
    val tagAffectedCount: Int = 0,
    val exclusionAffectedCount: Int = 0,
) {
    val allConflictingTransactionIds: Set<String>
        get() =
            if (conflictingExclusionTransactionIds.isEmpty()) {
                conflictingTransactionIds
            } else if (conflictingTransactionIds.isEmpty()) {
                conflictingExclusionTransactionIds
            } else {
                conflictingTransactionIds + conflictingExclusionTransactionIds
            }
}

private val WHITESPACE_REGEX = Regex("\\s+")

internal fun normalizeCustomCategoryLabel(raw: String): String =
    raw
        .trim()
        .replace(WHITESPACE_REGEX, " ")
        .take(MAX_CUSTOM_CATEGORY_LABEL_LENGTH)
        .trim()

internal fun normalizeCategoryGroupLabel(raw: String): String =
    raw
        .trim()
        .replace(WHITESPACE_REGEX, " ")
        .take(MAX_CATEGORY_GROUP_LABEL_LENGTH)
        .trim()

internal fun normalizeCategoryGroupId(raw: String?): String? =
    raw
        ?.trim()
        ?.lowercase(Locale.ROOT)
        ?.takeIf { it.isNotEmpty() }

internal fun normalizeCategoryVisualToken(raw: String?): String? =
    raw
        ?.trim()
        ?.lowercase(Locale.ROOT)
        ?.takeIf { it.isNotEmpty() }

/**
 * Returns all effective parent groups: the 4 default built-in groups followed by sorted custom groups.
 */
internal fun resolveAllPassbookCategoryGroups(customGroups: List<PassbookCategoryGroup> = emptyList()): List<PassbookCategoryGroup> {
    if (customGroups.isEmpty()) return PassbookDefaultCategoryGroups.ALL
    val customSorted =
        customGroups
            .asSequence()
            .filter { !it.isBuiltIn && !PassbookDefaultCategoryGroups.isBuiltInId(it.id) }
            .distinctBy { it.id }
            .sortedWith(compareBy<PassbookCategoryGroup>({ it.sortOrder }, { it.label.lowercase(Locale.ROOT) }))
            .toList()
    return PassbookDefaultCategoryGroups.ALL + customSorted
}

/**
 * Indexes [customGroups] by [normalizeCategoryGroupId] in O(G), preserving first-match precedence
 * when multiple entries share the same normalized ID.
 */
internal fun indexPassbookCategoryGroupsById(customGroups: List<PassbookCategoryGroup>): Map<String, PassbookCategoryGroup> {
    if (customGroups.isEmpty()) return emptyMap()
    val indexed = LinkedHashMap<String, PassbookCategoryGroup>(customGroups.size)
    for (group in customGroups) {
        val normalizedId = normalizeCategoryGroupId(group.id) ?: continue
        indexed.putIfAbsent(normalizedId, group)
    }
    return indexed
}

/**
 * Resolves a [groupId] to its [PassbookCategoryGroup], safely falling back to [PassbookDefaultCategoryGroups.OTHER].
 */
internal fun resolvePassbookCategoryGroup(
    groupId: String?,
    customGroups: List<PassbookCategoryGroup> = emptyList(),
): PassbookCategoryGroup {
    val normalized = normalizeCategoryGroupId(groupId) ?: return PassbookDefaultCategoryGroups.OTHER
    PassbookDefaultCategoryGroups.fromIdOrNull(normalized)?.let { return it }
    return customGroups.firstOrNull { normalizeCategoryGroupId(it.id) == normalized }
        ?: PassbookDefaultCategoryGroups.OTHER
}

/**
 * Resolves a [groupId] to its [PassbookCategoryGroup] in O(1) using a pre-indexed map keyed by
 * [normalizeCategoryGroupId], safely falling back to [PassbookDefaultCategoryGroups.OTHER].
 */
internal fun resolvePassbookCategoryGroup(
    groupId: String?,
    customGroupsById: Map<String, PassbookCategoryGroup>,
): PassbookCategoryGroup {
    val normalized = normalizeCategoryGroupId(groupId) ?: return PassbookDefaultCategoryGroups.OTHER
    PassbookDefaultCategoryGroups.fromIdOrNull(normalized)?.let { return it }
    return customGroupsById[normalized] ?: PassbookDefaultCategoryGroups.OTHER
}

/**
 * Grouped section of resolved categories under a single parent [PassbookCategoryGroup].
 */
data class PassbookGroupedCategoriesSection(
    val group: PassbookCategoryGroup,
    val categories: List<PassbookResolvedCategory>,
)

/**
 * Groups all 9 built-in categories and user-defined [customCategories] under their parent groups.
 */
internal fun groupPassbookCategoriesByParent(
    customCategories: List<PassbookCustomCategory>,
    customGroups: List<PassbookCategoryGroup> = emptyList(),
    includeEmptyGroups: Boolean = false,
): List<PassbookGroupedCategoriesSection> {
    val allGroups = resolveAllPassbookCategoryGroups(customGroups)
    val groupsById = allGroups.associateBy { it.id }
    val buckets = LinkedHashMap<String, MutableList<PassbookResolvedCategory>>(allGroups.size)
    allGroups.forEach { group -> buckets[group.id] = ArrayList() }

    PassbookExpenseCategory.entries.forEach { builtIn ->
        val resolved = PassbookResolvedCategory.ofBuiltIn(builtIn)
        val targetGroupId = if (resolved.groupId in groupsById) resolved.groupId else PassbookDefaultCategoryGroups.OTHER_ID
        buckets.getValue(targetGroupId).add(resolved)
    }

    customCategories
        .sortedWith(compareBy<PassbookCustomCategory>({ it.sortOrder }, { it.label.lowercase(Locale.ROOT) }))
        .forEach { custom ->
            val resolved = PassbookResolvedCategory.ofCustom(custom)
            val targetGroupId = if (resolved.groupId in groupsById) resolved.groupId else PassbookDefaultCategoryGroups.OTHER_ID
            buckets.getValue(targetGroupId).add(resolved)
        }

    return allGroups.mapNotNull { group ->
        val items = buckets[group.id].orEmpty()
        if (!includeEmptyGroups && items.isEmpty()) {
            null
        } else {
            PassbookGroupedCategoriesSection(group = group, categories = items)
        }
    }
}

internal fun normalizeMerchantRuleKey(raw: String): String =
    raw
        .trim()
        .replace(WHITESPACE_REGEX, " ")
        .lowercase(Locale.ROOT)

internal fun normalizeMerchantRuleDisplayLabel(raw: String): String =
    raw
        .trim()
        .replace(WHITESPACE_REGEX, " ")

internal fun normalizeMerchantRenameTarget(raw: String?): String? =
    raw
        ?.trim()
        ?.replace(WHITESPACE_REGEX, " ")
        ?.take(MAX_MERCHANT_RENAME_LENGTH)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

internal fun normalizeMerchantRuleTags(tags: List<String>): List<String> {
    if (tags.isEmpty()) return emptyList()
    val seen = HashSet<String>(tags.size)
    val result = ArrayList<String>(tags.size)
    for (raw in tags) {
        val cleaned = raw.trim().removePrefix("#").trim()
        if (cleaned.isNotEmpty() && seen.add(cleaned.lowercase(Locale.ROOT))) {
            result.add(cleaned)
        }
    }
    return result
}

internal fun normalizeExactMerchantRuleKey(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val beforeAt = trimmed.substringBefore("@").lowercase(Locale.ENGLISH)
    if (beforeAt.none { it in 'a'..'z' || it in '0'..'9' }) return ""
    return MerchantNormalizer.normalize(trimmed)
}

internal fun countMerchantRuleAlphanumericChars(raw: String): Int = raw.count { it.isLetterOrDigit() }

internal fun extractMerchantRuleAlphanumericKey(raw: String): String =
    buildString(raw.length) {
        for (ch in raw.lowercase(Locale.ROOT)) {
            if (ch.isLetterOrDigit()) {
                append(ch)
            }
        }
    }

/**
 * Indexes [customCategories] by [PassbookCustomCategory.id] in O(K), preserving first-match
 * precedence when duplicate IDs are present.
 */
internal fun indexPassbookCustomCategoriesById(customCategories: List<PassbookCustomCategory>): Map<String, PassbookCustomCategory> {
    if (customCategories.isEmpty()) return emptyMap()
    val indexed = LinkedHashMap<String, PassbookCustomCategory>(customCategories.size)
    for (category in customCategories) {
        indexed.putIfAbsent(category.id, category)
    }
    return indexed
}

internal fun resolvePassbookCategory(
    key: PassbookCategoryKey,
    customCategories: List<PassbookCustomCategory>,
): PassbookResolvedCategory {
    key.builtInOrNull?.let { builtIn ->
        return PassbookResolvedCategory.ofBuiltIn(builtIn)
    }
    val customId = key.customIdOrNull
    if (customId != null) {
        customCategories.firstOrNull { it.id == customId }?.let { custom ->
            return PassbookResolvedCategory.ofCustom(custom)
        }
    }
    return PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.OTHER)
}

internal fun resolvePassbookCategory(
    key: PassbookCategoryKey,
    customCategoriesById: Map<String, PassbookCustomCategory>,
): PassbookResolvedCategory {
    key.builtInOrNull?.let { builtIn ->
        return PassbookResolvedCategory.ofBuiltIn(builtIn)
    }
    val customId = key.customIdOrNull
    if (customId != null) {
        customCategoriesById[customId]?.let { custom ->
            return PassbookResolvedCategory.ofCustom(custom)
        }
    }
    return PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.OTHER)
}
