package com.mysmsapp.privatesms.core.telephony

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.annotation.RequiresApi
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SimSubscriptionInfo

/**
 * Resolves a subscription-bound [SmsManager] for outbound and inbound MMS IPC transfers:
 * - API 31+ (`Build.VERSION_CODES.S`+): uses `context.getSystemService(SmsManager::class.java).createForSubscriptionId(subId)`
 * - API 26..30 (`Build.VERSION_CODES.O`..`R`): validates/looks up the subscription via [SubscriptionManager]
 *   and calls `SmsManager.getSmsManagerForSubscriptionId(subId)`.
 */
interface SubscriptionSmsManagerProvider {
    fun resolveSmsManager(subscriptionId: Int): BoundSmsManager
    fun listActiveSimSubscriptions(): List<SimSubscriptionInfo>
    fun extractSubscriptionIdFromIntent(intent: Intent): Int
}

data class BoundSmsManager(
    val smsManager: SmsManager,
    val resolvedSubscriptionId: Int,
    val isSubscriptionActive: Boolean
)

class SubscriptionSmsManagerFactory(
    private val context: Context,
    private val logger: PrivacySafeLogger = PrivacySafeLogger()
) : SubscriptionSmsManagerProvider {

    override fun resolveSmsManager(subscriptionId: Int): BoundSmsManager {
        val sdkInt = Build.VERSION.SDK_INT
        val effectiveSubId = normalizeSubscriptionId(subscriptionId)
        val isActive = isSubscriptionKnownActive(effectiveSubId)

        val manager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            resolveApi31Plus(effectiveSubId)
        } else {
            resolveApi26To30(effectiveSubId)
        }

        logger.d(
            TAG,
            "bound_sms_manager",
            mapOf(
                "subId" to effectiveSubId,
                "sdkInt" to sdkInt,
                "active" to isActive
            )
        )
        return BoundSmsManager(
            smsManager = manager,
            resolvedSubscriptionId = effectiveSubId,
            isSubscriptionActive = isActive
        )
    }

    @SuppressLint("MissingPermission")
    override fun listActiveSimSubscriptions(): List<SimSubscriptionInfo> {
        val subManager = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
        val activeList: List<SubscriptionInfo> = try {
            subManager.activeSubscriptionInfoList ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
        return activeList.map { info ->
            val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.mccString?.toIntOrNull() ?: 0
            } else {
                @Suppress("DEPRECATION")
                info.mcc
            }
            val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.mncString?.toIntOrNull() ?: 0
            } else {
                @Suppress("DEPRECATION")
                info.mnc
            }
            SimSubscriptionInfo(
                subscriptionId = info.subscriptionId,
                simSlotIndex = info.simSlotIndex,
                carrierName = info.carrierName?.toString().orEmpty(),
                displayName = info.displayName?.toString().orEmpty(),
                mcc = mcc,
                mnc = mnc
            )
        }
    }

    /**
     * Extracts the receiving SIM subscription ID from `WAP_PUSH_DELIVER` or `SMS_DELIVER` extras
     * across AOSP and dual-SIM OEM telephony stacks (Pixel, Samsung, Xiaomi/MIUI, Vivo, Realme/Oppo).
     */
    override fun extractSubscriptionIdFromIntent(intent: Intent): Int {
        val extras = intent.extras ?: return defaultSmsSubscriptionId()

        val candidateKeys = listOf(
            SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
            "android.telephony.extra.SUBSCRIPTION_INDEX",
            "subscription",
            "sub_id",
            "subId"
        )
        for (key in candidateKeys) {
            val value = readIntExtra(extras, key, SubscriptionManager.INVALID_SUBSCRIPTION_ID)
            if (value != SubscriptionManager.INVALID_SUBSCRIPTION_ID && value >= 0) {
                return value
            }
        }

        // Fallback: some MediaTek / Qualcomm dual-SIM ROMs pass SIM slot index ("slot" or "phone")
        val slotKeys = listOf(SubscriptionManager.EXTRA_SLOT_INDEX, "slot", "phone", "simId")
        for (slotKey in slotKeys) {
            val slotIndex = readIntExtra(extras, slotKey, -1)
            if (slotIndex >= 0) {
                val matched = listActiveSimSubscriptions()
                    .firstOrNull { it.simSlotIndex == slotIndex }
                if (matched != null) {
                    return matched.subscriptionId
                }
            }
        }

        return defaultSmsSubscriptionId()
    }

    private fun readIntExtra(extras: android.os.Bundle, key: String, fallback: Int): Int {
        if (!extras.containsKey(key)) return fallback
        val asString = extras.getString(key)
        if (asString != null) {
            return asString.toIntOrNull() ?: fallback
        }
        val intA = extras.getInt(key, Int.MIN_VALUE)
        val intB = extras.getInt(key, Int.MIN_VALUE + 1)
        if (intA == intB) {
            return intA
        }
        val longA = extras.getLong(key, Long.MIN_VALUE)
        val longB = extras.getLong(key, Long.MIN_VALUE + 1L)
        if (longA == longB) {
            return longA.toInt()
        }
        return fallback
    }

    private fun normalizeSubscriptionId(requestedSubId: Int): Int {
        if (requestedSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && requestedSubId >= 0) {
            return requestedSubId
        }
        val defaultSub = defaultSmsSubscriptionId()
        if (defaultSub != SubscriptionManager.INVALID_SUBSCRIPTION_ID && defaultSub >= 0) {
            return defaultSub
        }
        return listActiveSimSubscriptions().firstOrNull()?.subscriptionId
            ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
    }

    private fun defaultSmsSubscriptionId(): Int =
        SubscriptionManager.getDefaultSmsSubscriptionId()

    @SuppressLint("MissingPermission")
    private fun isSubscriptionKnownActive(subId: Int): Boolean {
        if (subId == SubscriptionManager.INVALID_SUBSCRIPTION_ID || subId < 0) return false
        val subManager = context.getSystemService(SubscriptionManager::class.java) ?: return true
        return try {
            val active = subManager.activeSubscriptionInfoList
            // When READ_PHONE_STATE is not yet granted or empty on single-SIM test shadow, do not false-fail
            active.isNullOrEmpty() || active.any { it.subscriptionId == subId }
        } catch (_: SecurityException) {
            true
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun resolveApi31Plus(subId: Int): SmsManager {
        val baseManager = context.getSystemService(SmsManager::class.java)
            ?: throw IllegalStateException("Platform SmsManager system service unavailable")
        return if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && subId >= 0) {
            baseManager.createForSubscriptionId(subId)
        } else {
            baseManager
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveApi26To30(subId: Int): SmsManager {
        if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && subId >= 0) {
            // API 26-30 subscription lookup path prior to SmsManager.createForSubscriptionId (API 31)
            return SmsManager.getSmsManagerForSubscriptionId(subId)
        }
        return SmsManager.getDefault()
    }

    companion object {
        private const val TAG = "SubSmsManagerFactory"
    }
}
