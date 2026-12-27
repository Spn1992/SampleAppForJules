package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import java.util.Locale

internal const val MAX_CUSTOM_CATEGORIES: Int = 50
internal const val MAX_MERCHANT_CATEGORY_RULES: Int = 500
internal const val MAX_CUSTOM_CATEGORY_LABEL_LENGTH: Int = 32
internal const val MIN_CONTAINS_RULE_ALPHANUMERIC_LENGTH: Int = 3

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
    val isCustom: Boolean
        get() = rawKey.startsWith(CUSTOM_PREFIX)

    val customIdOrNull: String?
        get() = rawKey.removePrefix(CUSTOM_PREFIX).takeIf { isCustom && it.isNotBlank() }

    val builtInOrNull: PassbookExpenseCategory?
        get() = if (isCustom) null else PassbookExpenseCategory.fromPersistedNameOrNull(rawKey)

    companion object {
        const val CUSTOM_PREFIX: String = "custom:"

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
 * User-defined custom expense category persisted in encrypted `app_metadata`.
 */
data class PassbookCustomCategory(
    val id: String,
    val label: String,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = createdAtEpochMillis,
) {
    val key: PassbookCategoryKey
        get() = PassbookCategoryKey.custom(id)
}

/**
 * Resolved expense category with stable key and display label for filters, budgets, analytics,
 * manual cash entry, and CSV export.
 */
data class PassbookResolvedCategory(
    val key: PassbookCategoryKey,
    val label: String,
    val builtIn: PassbookExpenseCategory? = key.builtInOrNull,
    val isCustom: Boolean = key.isCustom,
) {
    companion object {
        fun ofBuiltIn(category: PassbookExpenseCategory): PassbookResolvedCategory =
            PassbookResolvedCategory(
                key = PassbookCategoryKey.of(category),
                label = category.label,
                builtIn = category,
                isCustom = false,
            )

        fun ofCustom(customCategory: PassbookCustomCategory): PassbookResolvedCategory =
            PassbookResolvedCategory(
                key = customCategory.key,
                label = customCategory.label,
                builtIn = null,
                isCustom = true,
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
 * Pattern-based merchant categorization rule persisted alongside exact merchant rules
 * under `passbook_merchant_category_rules_json`.
 */
data class PassbookMerchantPatternRule(
    val pattern: String,
    val categoryKey: PassbookCategoryKey,
    val matchMode: PassbookMerchantRuleMatchMode = PassbookMerchantRuleMatchMode.CONTAINS,
)

/**
 * Unified representation of either an exact or contains merchant rule for the Rules Manager UI.
 */
data class PassbookMerchantRuleEntry(
    val pattern: String,
    val matchMode: PassbookMerchantRuleMatchMode,
    val categoryKey: PassbookCategoryKey,
    val displayLabel: String = pattern,
)

enum class PassbookMerchantRuleValidationError {
    EMPTY_PATTERN,
    PATTERN_TOO_SHORT,
    DUPLICATE_RULE,
    LIMIT_REACHED,
    INVALID_CATEGORY,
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
) {
    val alreadyMatchingCount: Int
        get() = (totalMatchedCount - conflictingOverrideCount).coerceAtLeast(0)
}

private val WHITESPACE_REGEX = Regex("\\s+")

internal fun normalizeCustomCategoryLabel(raw: String): String =
    raw
        .trim()
        .replace(WHITESPACE_REGEX, " ")
        .take(MAX_CUSTOM_CATEGORY_LABEL_LENGTH)
        .trim()

internal fun normalizeMerchantRuleKey(raw: String): String =
    raw
        .trim()
        .replace(WHITESPACE_REGEX, " ")
        .lowercase(Locale.ROOT)

internal fun normalizeMerchantRuleDisplayLabel(raw: String): String =
    raw
        .trim()
        .replace(WHITESPACE_REGEX, " ")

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
