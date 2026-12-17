package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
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
    val phoneNumber: String? = null,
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

    fun getActiveSimPhoneNumbers(): Set<String> =
        getActiveSims()
            .mapNotNull { it.phoneNumber?.trim()?.takeIf(String::isNotEmpty) }
            .toSet()

    /**
     * Builds a snapshot map of active `subscriptionId -> ActiveSimSlot` when `READ_PHONE_STATE`
     * is granted, or an empty map when permission is missing.
     */
    fun buildActiveSimSlotMap(): Map<Int, ActiveSimSlot> {
        if (!hasReadPhoneStatePermission()) return emptyMap()
        return getActiveSims().associateBy { it.subscriptionId }
    }

    /**
     * Looks up the active [ActiveSimSlot] for [subscriptionId] using `SubscriptionManager`
     * active subscription info. Returns `null` for invalid IDs, missing permissions, or
     * inactive/removed SIMs without guessing slot numbers.
     */
    fun findSimBySubscriptionId(subscriptionId: Int): ActiveSimSlot? {
        if (!hasReadPhoneStatePermission()) return null
        return SubscriptionIdExtractor.resolveActiveSimSlot(subscriptionId, getActiveSims())
    }

    /**
     * Resolves the 1-based physical SIM slot number (`simSlotIndex + 1`) for [subscriptionId],
     * or `null` when permission is missing, the SIM is inactive/removed, or the ID is invalid.
     */
    fun resolveSimSlotNumber(subscriptionId: Int): Int? = findSimBySubscriptionId(subscriptionId)?.slotNumber

    /**
     * Resolves a user-facing SIM badge label (`"SIM 1"`, `"SIM 2"`, or `"SIM 1 · Carrier"` when
     * [includeCarrier] is `true`) from active SIM slot metadata, returning `null` instead of
     * guessing when the subscription cannot be matched to an active SIM.
     */
    fun resolveSimBadgeLabel(
        subscriptionId: Int,
        includeCarrier: Boolean = false,
    ): String? {
        if (!hasReadPhoneStatePermission()) return null
        return SubscriptionIdExtractor.resolveActiveSimBadgeLabel(
            subId = subscriptionId,
            activeSims = getActiveSims(),
            includeCarrier = includeCarrier,
        )
    }

    companion object {
        fun normalizePhoneKey(address: String): String {
            val trimmed = address.trim()
            if (trimmed.isEmpty()) return ""
            val digitsOnly = trimmed.filter { it.isDigit() }
            return if (digitsOnly.length >= 10 && trimmed.none { it.isLetter() }) {
                digitsOnly.takeLast(10)
            } else {
                trimmed.uppercase(Locale.ROOT)
            }
        }

        fun filterOutSelfNumbers(
            recipients: List<String>,
            selfNumbers: Collection<String>,
        ): List<String> {
            if (recipients.isEmpty()) return emptyList()
            val selfKeys =
                selfNumbers
                    .map { normalizePhoneKey(it) }
                    .filter { it.isNotEmpty() }
                    .toHashSet()
            val seenKeys = LinkedHashSet<String>(recipients.size)
            val filtered = ArrayList<String>(recipients.size)
            for (raw in recipients) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) continue
                val key = normalizePhoneKey(trimmed)
                if (key.isEmpty() || key in selfKeys) continue
                if (seenKeys.add(key)) {
                    filtered += trimmed
                }
            }
            return filtered
        }
    }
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
                            phoneNumber = readSimPhoneNumber(subscriptionManager, info),
                        )
                    }
            }.getOrDefault(emptyList())
        }

        override fun getDefaultSmsSubscriptionId(): Int =
            runCatching {
                SubscriptionManager.getDefaultSmsSubscriptionId()
            }.getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION")
        private fun readSimPhoneNumber(
            subscriptionManager: SubscriptionManager,
            info: SubscriptionInfo,
        ): String? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val modernNumber =
                    runCatching {
                        subscriptionManager.getPhoneNumber(info.subscriptionId)
                    }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                if (modernNumber != null) return modernNumber
            }
            return runCatching { info.number }
                .getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
    }
