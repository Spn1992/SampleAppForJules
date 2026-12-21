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
    val askEveryTime: Boolean = false,
) {
    val isAskEveryTimeActive: Boolean
        get() = askEveryTime && hasReadPhoneStatePermission && availableSims.size >= 2

    val requiresSimPromptBeforeSend: Boolean
        get() = isAskEveryTimeActive && availableSims.none { it.subscriptionId == selectedSubscriptionId }

    val selectedSim: ActiveSimSlot?
        get() =
            resolveSelectedSim(
                availableSims = availableSims,
                selectedSubscriptionId = selectedSubscriptionId,
                askEveryTime = isAskEveryTimeActive,
            )

    val selectedSimChipLabel: String
        get() =
            resolveSelectedSimChipLabel(
                availableSims = availableSims,
                selectedSubscriptionId = selectedSubscriptionId,
                askEveryTime = isAskEveryTimeActive,
            )

    fun refresh(
        hasReadPhoneStatePermission: Boolean,
        availableSims: List<ActiveSimSlot>,
        askEveryTime: Boolean = this.askEveryTime,
    ): DualSimSelectionState {
        val effectiveSims = if (hasReadPhoneStatePermission) availableSims else emptyList()
        val effectiveAskEveryTime = askEveryTime && hasReadPhoneStatePermission && effectiveSims.size >= 2
        val retainedSubId =
            resolveRetainedSubscriptionId(
                availableSims = effectiveSims,
                currentSubscriptionId = selectedSubscriptionId,
                askEveryTime = effectiveAskEveryTime,
            )
        return copy(
            availableSims = effectiveSims,
            selectedSubscriptionId = retainedSubId,
            hasReadPhoneStatePermission = hasReadPhoneStatePermission,
            askEveryTime = askEveryTime,
        )
    }

    fun withAskEveryTime(
        enabled: Boolean,
        preserveExplicitSelection: Boolean = true,
    ): DualSimSelectionState {
        val effectiveAsk = enabled && hasReadPhoneStatePermission && availableSims.size >= 2
        val nextSubId =
            when {
                effectiveAsk && !preserveExplicitSelection -> SubscriptionManager.INVALID_SUBSCRIPTION_ID
                effectiveAsk ->
                    resolveRetainedSubscriptionId(
                        availableSims = availableSims,
                        currentSubscriptionId = selectedSubscriptionId,
                        askEveryTime = true,
                    )
                else ->
                    resolveRetainedSubscriptionId(
                        availableSims = availableSims,
                        currentSubscriptionId = selectedSubscriptionId,
                        askEveryTime = false,
                    )
            }
        return copy(
            askEveryTime = enabled,
            selectedSubscriptionId = nextSubId,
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
                askEveryTime = askEveryTime,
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
        const val ASK_EVERY_TIME_LABEL: String = "Ask every time"
        const val METADATA_KEY_ASK_SIM_EVERY_TIME: String = "dual_sim_ask_every_time"

        fun loadInitial(
            activeSimProvider: ActiveSimProvider,
            askEveryTime: Boolean = false,
        ): DualSimSelectionState {
            val hasPerm = activeSimProvider.hasReadPhoneStatePermission()
            val sims = if (hasPerm) activeSimProvider.getActiveSims() else emptyList()
            val effectiveAskEveryTime = askEveryTime && hasPerm && sims.size >= 2
            val defaultSubId =
                resolveRetainedSubscriptionId(
                    availableSims = sims,
                    currentSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                    askEveryTime = effectiveAskEveryTime,
                )
            return DualSimSelectionState(
                availableSims = sims,
                selectedSubscriptionId = defaultSubId,
                hasReadPhoneStatePermission = hasPerm,
                showSimPermissionRationale = false,
                askEveryTime = askEveryTime,
            )
        }

        fun resolveSelectedSim(
            availableSims: List<ActiveSimSlot>,
            selectedSubscriptionId: Int,
            askEveryTime: Boolean = false,
        ): ActiveSimSlot? {
            val exactMatch = availableSims.firstOrNull { it.subscriptionId == selectedSubscriptionId }
            if (exactMatch != null) return exactMatch
            if (askEveryTime && availableSims.size >= 2) return null
            return availableSims.firstOrNull { it.isDefaultSms }
                ?: availableSims.firstOrNull()
        }

        fun resolveSelectedSimChipLabel(
            availableSims: List<ActiveSimSlot>,
            selectedSubscriptionId: Int,
            askEveryTime: Boolean = false,
        ): String {
            val selected =
                resolveSelectedSim(
                    availableSims = availableSims,
                    selectedSubscriptionId = selectedSubscriptionId,
                    askEveryTime = askEveryTime,
                )
            if (selected != null) return selected.chipLabel
            if (askEveryTime && availableSims.size >= 2) return ASK_EVERY_TIME_LABEL
            return DEFAULT_SIM_LABEL
        }

        fun resolveRetainedSubscriptionId(
            availableSims: List<ActiveSimSlot>,
            currentSubscriptionId: Int,
            askEveryTime: Boolean = false,
        ): Int =
            if (availableSims.any { it.subscriptionId == currentSubscriptionId }) {
                currentSubscriptionId
            } else if (askEveryTime && availableSims.size >= 2) {
                SubscriptionManager.INVALID_SUBSCRIPTION_ID
            } else {
                availableSims.firstOrNull { it.isDefaultSms }?.subscriptionId
                    ?: availableSims.firstOrNull()?.subscriptionId
                    ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
            }
    }
}
