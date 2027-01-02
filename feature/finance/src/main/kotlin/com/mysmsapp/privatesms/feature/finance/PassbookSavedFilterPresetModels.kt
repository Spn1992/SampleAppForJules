package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.MAX_SAVED_FILTER_PRESETS
import com.mysmsapp.privatesms.core.model.PassbookSavedFilterPresetWireRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.normalizeSavedFilterPresetName
import java.util.Locale
import java.util.UUID

internal const val SAVED_FILTER_PRESET_ID_PREFIX: String = "preset_"

/**
 * Reusable Passbook activity filter preset stored locally in encrypted `app_metadata`.
 * Only explicit user-chosen activity facets are stored; transient month/period/calendar/chart
 * drill-downs are intentionally excluded.
 */
data class PassbookSavedFilterPreset(
    val id: String = "$SAVED_FILTER_PRESET_ID_PREFIX${UUID.randomUUID()}",
    val name: String,
    val searchQuery: String = "",
    val directionFilter: PassbookDirectionFilter = PassbookDirectionFilter.ALL,
    val reconciliationFilter: PassbookReconciliationFilter = PassbookReconciliationFilter.ALL,
    val selectedAccountId: String? = null,
    val selectedCategoryKey: PassbookCategoryKey? = null,
    val selectedCurrencyCode: String? = null,
    val selectedTag: String? = null,
    val selectedPaymentRail: PaymentRail? = null,
    val minAmountPaise: Long? = null,
    val maxAmountPaise: Long? = null,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = createdAtEpochMillis,
) {
    val hasAnyFacet: Boolean
        get() =
            searchQuery.isNotBlank() ||
                directionFilter != PassbookDirectionFilter.ALL ||
                reconciliationFilter != PassbookReconciliationFilter.ALL ||
                selectedAccountId != null ||
                selectedCategoryKey != null ||
                selectedCurrencyCode != null ||
                selectedTag != null ||
                selectedPaymentRail != null ||
                minAmountPaise != null ||
                maxAmountPaise != null

    fun matchesUiState(state: PassbookUiState): Boolean =
        searchQuery.trim() == state.searchQuery.trim() &&
            directionFilter == state.directionFilter &&
            reconciliationFilter == state.reconciliationFilter &&
            selectedAccountId == state.selectedAccountId &&
            selectedCategoryKey == state.selectedCategoryKey &&
            selectedCurrencyCode == state.selectedCurrencyCode &&
            selectedTag == state.selectedTag &&
            selectedPaymentRail == state.selectedPaymentRail &&
            minAmountPaise == state.minAmountPaise &&
            maxAmountPaise == state.maxAmountPaise

    fun toWireRecord(): PassbookSavedFilterPresetWireRecord =
        PassbookSavedFilterPresetWireRecord(
            id = id,
            name = normalizeSavedFilterPresetName(name),
            searchQuery = searchQuery.trim(),
            directionFilter = directionFilter.name,
            reconciliationFilter = reconciliationFilter.name,
            selectedAccountId = selectedAccountId?.trim()?.takeIf { it.isNotEmpty() },
            selectedCategoryKey = selectedCategoryKey?.rawKey?.takeIf { it.isNotEmpty() },
            selectedCurrencyCode = selectedCurrencyCode?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() },
            selectedTag =
                selectedTag
                    ?.trim()
                    ?.removePrefix("#")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() },
            selectedPaymentRail = selectedPaymentRail?.name,
            minAmountPaise = minAmountPaise,
            maxAmountPaise = maxAmountPaise,
            createdAtEpochMillis = createdAtEpochMillis,
            updatedAtEpochMillis = updatedAtEpochMillis,
        )
}

enum class PassbookSavedFilterPresetSaveError {
    LOCKED,
    BLANK_NAME,
    DUPLICATE_NAME,
    NO_SAVEABLE_FILTERS,
    LIMIT_REACHED,
}

sealed interface PassbookSavedFilterPresetSaveResult {
    data class Saved(
        val preset: PassbookSavedFilterPreset,
    ) : PassbookSavedFilterPresetSaveResult

    data class Error(
        val reason: PassbookSavedFilterPresetSaveError,
    ) : PassbookSavedFilterPresetSaveResult
}

data class PassbookSavedFilterPresetFeedback(
    val presetName: String,
    val skippedAccount: Boolean = false,
    val skippedCategory: Boolean = false,
)

internal fun PassbookSavedFilterPresetWireRecord.toDomainModel(): PassbookSavedFilterPreset? {
    val normalizedName = normalizeSavedFilterPresetName(name)
    if (id.isBlank() || normalizedName.isEmpty()) return null
    val direction =
        PassbookDirectionFilter.entries.firstOrNull { it.name == directionFilter }
            ?: PassbookDirectionFilter.ALL
    val reconciliation =
        PassbookReconciliationFilter.entries.firstOrNull { it.name == reconciliationFilter }
            ?: PassbookReconciliationFilter.ALL
    val categoryKey = PassbookCategoryKey.fromPersistedOrNull(selectedCategoryKey)
    val paymentRail =
        selectedPaymentRail
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { raw -> PaymentRail.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } }
    val preset =
        PassbookSavedFilterPreset(
            id = id.trim(),
            name = normalizedName,
            searchQuery = searchQuery.trim(),
            directionFilter = direction,
            reconciliationFilter = reconciliation,
            selectedAccountId = selectedAccountId?.trim()?.takeIf { it.isNotEmpty() },
            selectedCategoryKey = categoryKey,
            selectedCurrencyCode = selectedCurrencyCode?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() },
            selectedTag =
                selectedTag
                    ?.trim()
                    ?.removePrefix("#")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() },
            selectedPaymentRail = paymentRail,
            minAmountPaise = minAmountPaise,
            maxAmountPaise = maxAmountPaise,
            createdAtEpochMillis = createdAtEpochMillis,
            updatedAtEpochMillis = updatedAtEpochMillis,
        )
    return preset.takeIf { it.hasAnyFacet }
}

internal fun PassbookUiState.hasSaveableFilterFacets(): Boolean =
    searchQuery.isNotBlank() ||
        directionFilter != PassbookDirectionFilter.ALL ||
        reconciliationFilter != PassbookReconciliationFilter.ALL ||
        selectedAccountId != null ||
        selectedCategoryKey != null ||
        selectedCurrencyCode != null ||
        selectedTag != null ||
        selectedPaymentRail != null ||
        minAmountPaise != null ||
        maxAmountPaise != null

internal fun normalizeSavedFilterPresetsList(presets: List<PassbookSavedFilterPreset>): List<PassbookSavedFilterPreset> {
    val byId = LinkedHashMap<String, PassbookSavedFilterPreset>()
    for (preset in presets) {
        val normalizedName = normalizeSavedFilterPresetName(preset.name)
        if (preset.id.isBlank() || normalizedName.isEmpty() || !preset.hasAnyFacet) continue
        byId[preset.id.trim()] = preset.copy(id = preset.id.trim(), name = normalizedName)
    }
    val seenNames = HashSet<String>()
    val ordered =
        byId.values.sortedWith(
            compareBy<PassbookSavedFilterPreset>({ it.createdAtEpochMillis }, { it.id }),
        )
    val result = ArrayList<PassbookSavedFilterPreset>(ordered.size)
    for (preset in ordered) {
        if (seenNames.add(preset.name.lowercase(Locale.ROOT))) {
            result.add(preset)
            if (result.size >= MAX_SAVED_FILTER_PRESETS) break
        }
    }
    return result
}

internal fun validateSavedFilterPresetName(
    rawName: String,
    existingPresets: List<PassbookSavedFilterPreset>,
    excludingPresetId: String? = null,
    requireCapacity: Boolean = false,
): PassbookSavedFilterPresetSaveError? {
    val normalized = normalizeSavedFilterPresetName(rawName)
    if (normalized.isEmpty()) return PassbookSavedFilterPresetSaveError.BLANK_NAME
    val hasDuplicate =
        existingPresets.any {
            it.id != excludingPresetId && it.name.equals(normalized, ignoreCase = true)
        }
    if (hasDuplicate) return PassbookSavedFilterPresetSaveError.DUPLICATE_NAME
    if (requireCapacity && existingPresets.size >= MAX_SAVED_FILTER_PRESETS) {
        return PassbookSavedFilterPresetSaveError.LIMIT_REACHED
    }
    return null
}

internal fun isSavedPresetAccountValid(
    accountId: String?,
    state: PassbookUiState,
): Boolean {
    if (accountId == null) return true
    if (accountId in state.hiddenAccountIds) return false
    return state.summary.accounts.any { it.accountId == accountId }
}

internal fun isSavedPresetCategoryValid(
    categoryKey: PassbookCategoryKey?,
    customCategories: List<PassbookCustomCategory>,
): Boolean {
    if (categoryKey == null) return true
    if (categoryKey.builtInOrNull != null) return true
    val customId = categoryKey.customIdOrNull ?: return false
    return customCategories.any { it.id == customId }
}
