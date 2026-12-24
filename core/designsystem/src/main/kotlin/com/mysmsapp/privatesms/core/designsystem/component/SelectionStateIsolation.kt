@file:Suppress("ktlint:standard:filename")

package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember

/**
 * Compose-stable holder that wraps a [State] of selected keys and isolates per-row membership
 * reads behind remembered [derivedStateOf] instances.
 *
 * Passing [SelectionStateHolder] (or [selectedKeysState]) into lazy list item slots prevents
 * toggling one item from invalidating unrelated visible rows, reducing selection-tap
 * recompositions from O(V) to O(1).
 */
@Stable
class SelectionStateHolder<K>(
    val selectedKeysState: State<Set<K>>,
) {
    @Composable
    fun isSelectedState(key: K): State<Boolean> =
        remember(key, selectedKeysState) {
            derivedStateOf { key in selectedKeysState.value }
        }

    @Composable
    fun isSelected(key: K): Boolean = isSelectedState(key).value

    override fun equals(other: Any?): Boolean =
        this === other || (other is SelectionStateHolder<*> && selectedKeysState == other.selectedKeysState)

    override fun hashCode(): Int = selectedKeysState.hashCode()
}

/**
 * Remembers a Compose-stable [SelectionStateHolder] backed by [selectedKeysState].
 */
@Composable
fun <K> rememberSelectionStateHolder(selectedKeysState: State<Set<K>>): SelectionStateHolder<K> =
    remember(selectedKeysState) { SelectionStateHolder(selectedKeysState) }
