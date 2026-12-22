package com.mysmsapp.privatesms.feature.finance

import java.util.Locale

internal const val MAX_CUSTOM_CATEGORIES: Int = 50
internal const val MAX_MERCHANT_CATEGORY_RULES: Int = 500
internal const val MAX_CUSTOM_CATEGORY_LABEL_LENGTH: Int = 32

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
