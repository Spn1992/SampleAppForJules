package com.mysmsapp.privatesms.core.telephony

import android.telephony.SubscriptionManager

/**
 * Immutable dual-SIM selection state shared across Compose and Conversation ViewModels.
 *
 * All transitions are pure functions so ViewModels can delegate subscription retention,
 * fallback resolution, and `READ_PHONE_STATE` permission rationale handling without duplicating logic.
 */
data class DualSimSelectionState(
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val selectedSubscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    val hasReadPhoneStatePermission: Boolean = false,
    val showSimPermissionRationale: Boolean = false,
) {
    val selectedSim: ActiveSimSlot?
        get() = resolveSelectedSim(availableSims, selectedSubscriptionId)

    val selectedSimChipLabel: String
        get() = selectedSim?.chipLabel ?: DEFAULT_SIM_LABEL

    fun refresh(
        hasReadPhoneStatePermission: Boolean,
        availableSims: List<ActiveSimSlot>,
    ): DualSimSelectionState {
        val effectiveSims = if (hasReadPhoneStatePermission) availableSims else emptyList()
        val retainedSubId =
            resolveRetainedSubscriptionId(
                availableSims = effectiveSims,
                currentSubscriptionId = selectedSubscriptionId,
            )
        return copy(
            availableSims = effectiveSims,
            selectedSubscriptionId = retainedSubId,
            hasReadPhoneStatePermission = hasReadPhoneStatePermission,
        )
    }

    fun selectSim(subscriptionId: Int): DualSimSelectionState = copy(selectedSubscriptionId = subscriptionId)

    fun requestPermissionRationale(): DualSimSelectionState = copy(showSimPermissionRationale = true)

    fun dismissPermissionRationale(): DualSimSelectionState = copy(showSimPermissionRationale = false)

    fun onPermissionResult(
        granted: Boolean,
        availableSims: List<ActiveSimSlot> = emptyList(),
    ): DualSimSelectionState =
        if (granted) {
            copy(showSimPermissionRationale = false).refresh(
                hasReadPhoneStatePermission = true,
                availableSims = availableSims,
            )
        } else {
            copy(
                showSimPermissionRationale = false,
                hasReadPhoneStatePermission = false,
                availableSims = emptyList(),
                selectedSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
            )
        }

    companion object {
        const val DEFAULT_SIM_LABEL: String = "Default SIM"

        fun loadInitial(activeSimProvider: ActiveSimProvider): DualSimSelectionState {
            val hasPerm = activeSimProvider.hasReadPhoneStatePermission()
            val sims = if (hasPerm) activeSimProvider.getActiveSims() else emptyList()
            val defaultSubId =
                resolveRetainedSubscriptionId(
                    availableSims = sims,
                    currentSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                )
            return DualSimSelectionState(
                availableSims = sims,
                selectedSubscriptionId = defaultSubId,
                hasReadPhoneStatePermission = hasPerm,
                showSimPermissionRationale = false,
            )
        }

        fun resolveSelectedSim(
            availableSims: List<ActiveSimSlot>,
            selectedSubscriptionId: Int,
        ): ActiveSimSlot? =
            availableSims.firstOrNull { it.subscriptionId == selectedSubscriptionId }
                ?: availableSims.firstOrNull { it.isDefaultSms }
                ?: availableSims.firstOrNull()

        fun resolveSelectedSimChipLabel(
            availableSims: List<ActiveSimSlot>,
            selectedSubscriptionId: Int,
        ): String = resolveSelectedSim(availableSims, selectedSubscriptionId)?.chipLabel ?: DEFAULT_SIM_LABEL

        fun resolveRetainedSubscriptionId(
            availableSims: List<ActiveSimSlot>,
            currentSubscriptionId: Int,
        ): Int =
            if (availableSims.any { it.subscriptionId == currentSubscriptionId }) {
                currentSubscriptionId
            } else {
                availableSims.firstOrNull { it.isDefaultSms }?.subscriptionId
                    ?: availableSims.firstOrNull()?.subscriptionId
                    ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
            }
    }
}
