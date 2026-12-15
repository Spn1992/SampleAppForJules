package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Active SIM slot metadata for dual-SIM SMS selection.
 */
data class ActiveSimSlot(
    val subscriptionId: Int,
    val simSlotIndex: Int,
    val carrierName: String,
    val displayName: String,
    val isDefaultSms: Boolean = false,
) {
    val slotNumber: Int
        get() = (simSlotIndex + 1).coerceAtLeast(1)

    val chipLabel: String
        get() {
            val carrier = carrierName.ifBlank { displayName }.trim()
            return if (carrier.isNotEmpty() && !carrier.equals("SIM $slotNumber", ignoreCase = true)) {
                "SIM $slotNumber · $carrier"
            } else {
                "SIM $slotNumber"
            }
        }
}

/**
 * Enumerates active SIM [android.telephony.SubscriptionInfo] slots when `READ_PHONE_STATE`
 * is granted, falling back gracefully to the system default SMS SIM when denied.
 */
interface ActiveSimProvider {
    fun hasReadPhoneStatePermission(): Boolean

    fun getActiveSims(): List<ActiveSimSlot>

    fun getDefaultSmsSubscriptionId(): Int
}

object EmptyActiveSimProvider : ActiveSimProvider {
    override fun hasReadPhoneStatePermission(): Boolean = false

    override fun getActiveSims(): List<ActiveSimSlot> = emptyList()

    override fun getDefaultSmsSubscriptionId(): Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID
}

@Singleton
class AndroidActiveSimProvider
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_STATE,
            ) == PackageManager.PERMISSION_GRANTED

        @SuppressLint("MissingPermission")
        override fun getActiveSims(): List<ActiveSimSlot> {
            if (!hasReadPhoneStatePermission()) {
                return emptyList()
            }
            val subscriptionManager =
                context.getSystemService(SubscriptionManager::class.java)
                    ?: return emptyList()
            val defaultSubId = getDefaultSmsSubscriptionId()
            return runCatching {
                subscriptionManager.activeSubscriptionInfoList
                    .orEmpty()
                    .sortedBy { it.simSlotIndex }
                    .map { info ->
                        ActiveSimSlot(
                            subscriptionId = info.subscriptionId,
                            simSlotIndex = info.simSlotIndex,
                            carrierName =
                                info.carrierName
                                    ?.toString()
                                    .orEmpty()
                                    .trim(),
                            displayName =
                                info.displayName
                                    ?.toString()
                                    .orEmpty()
                                    .trim(),
                            isDefaultSms = info.subscriptionId == defaultSubId,
                        )
                    }
            }.getOrDefault(emptyList())
        }

        override fun getDefaultSmsSubscriptionId(): Int =
            runCatching {
                SubscriptionManager.getDefaultSmsSubscriptionId()
            }.getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
    }
