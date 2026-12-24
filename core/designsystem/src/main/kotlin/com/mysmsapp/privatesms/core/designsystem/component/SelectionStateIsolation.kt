package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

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

    @Composable
    fun isSelectionActiveState(): State<Boolean> =
        remember(selectedKeysState) {
            derivedStateOf { selectedKeysState.value.isNotEmpty() }
        }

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

/**
 * Wraps a plain [Set] of selected keys into a Compose-stable [SelectionStateHolder] via
 * [rememberUpdatedState] so screens with backward-compatible `Set<K>` signatures can still
 * isolate per-row reads at internal list boundaries.
 */
@Composable
fun <K> rememberSelectionStateHolder(selectedKeys: Set<K>): SelectionStateHolder<K> {
    val updatedState = rememberUpdatedState(selectedKeys)
    return rememberSelectionStateHolder(updatedState)
}

/**
 * Remembers a [derivedStateOf] membership check for [key] against [selectedKeysState].
 */
@Composable
fun <K> rememberIsSelected(
    key: K,
    selectedKeysState: State<Set<K>>,
): State<Boolean> =
    remember(key, selectedKeysState) {
        derivedStateOf { key in selectedKeysState.value }
    }
