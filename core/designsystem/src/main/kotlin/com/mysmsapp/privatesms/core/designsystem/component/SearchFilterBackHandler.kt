package com.mysmsapp.privatesms.core.designsystem.component

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

/**
 * Intercepts system Back presses when a search query or one or more filters are active.
 *
 * When both [hasActiveQuery] and [hasActiveFilters] are `true`, the first Back press invokes
 * [onClearQuery] to clear the search query while preserving active filters; the next Back press
 * invokes [onClearFilters]. When neither is active, the underlying [BackHandler] is disabled so
 * normal screen exit or host tab-switching behavior runs unimpeded.
 */
@Composable
fun SearchFilterBackHandler(
    hasActiveQuery: Boolean,
    hasActiveFilters: Boolean,
    onClearQuery: () -> Unit,
    onClearFilters: () -> Unit,
) {
    BackHandler(enabled = hasActiveQuery || hasActiveFilters) {
        if (hasActiveQuery) {
            onClearQuery()
        } else if (hasActiveFilters) {
            onClearFilters()
        }
    }
}
