package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.model.HiddenThreadSummary
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.telephony.HiddenThreadSelectionKey

internal fun HiddenThreadSummary.requiresVaultAuth(): Boolean =
    storageState == MessageStorageState.VAULT_OWNED || hasVaultOrigin

internal fun initialSelectableHiddenThreadIndices(
    inventory: VaultTrashInventory,
    isVaultUnlocked: Boolean,
): List<Int> = inventory.hiddenThreads.indices.filter { idx ->
    !inventory.hiddenThreads[idx].requiresVaultAuth() || isVaultUnlocked
}

internal fun resolveSelectedHiddenThreadKeys(
    inventory: VaultTrashInventory,
    selectedIndices: List<Int>,
    isVaultUnlocked: Boolean,
): Set<HiddenThreadSelectionKey> = selectedIndices
    .mapNotNull { idx -> inventory.hiddenThreads.getOrNull(idx) }
    .filter { !it.requiresVaultAuth() || isVaultUnlocked }
    .map { HiddenThreadSelectionKey(it.threadId, it.storageState) }
    .toSet()
