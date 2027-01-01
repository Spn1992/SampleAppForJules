package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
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
    val iconTintArgb: Int? = null,
    val countryIso: String? = null,
    val isEmbedded: Boolean = false,
    val iccId: String? = null,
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

    /**
     * Resolves an unambiguous fallback [ActiveSimSlot] when a stored subscription ID is no longer
     * active (for example, after restoring a backup onto a single-SIM device with a new
     * `subscriptionId`).
     *
     * Returns the sole active [ActiveSimSlot] only when `READ_PHONE_STATE` is granted, exactly one
     * active SIM is present, and that SIM matches the system default SMS subscription. Returns
     * `null` when permission is missing, zero SIMs are active, multiple SIMs are active
     * (ambiguous), or the sole active SIM does not match the default SMS subscription.
     */
    fun resolveUnambiguousFallbackSim(): ActiveSimSlot? {
        if (!hasReadPhoneStatePermission()) return null
        val activeSims = getActiveSims()
        if (activeSims.size != 1) return null
        val onlySim = activeSims.single()
        if (onlySim.subscriptionId < 0 || onlySim.subscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            return null
        }
        val defaultSmsSubId = getDefaultSmsSubscriptionId()
        val hasValidDefaultSmsSubId =
            defaultSmsSubId >= 0 && defaultSmsSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID
        val matchesDefaultSms =
            if (hasValidDefaultSmsSubId) {
                defaultSmsSubId == onlySim.subscriptionId
            } else {
                onlySim.isDefaultSms
            }
        return onlySim.takeIf { matchesDefaultSms }
    }

    companion object {
        /**
         * Reads a snapshot map of active `subscriptionId -> iconTint` ARGB values when
         * `READ_PHONE_STATE` is granted, guarding `subscriptionId >= 0` and `iconTint != 0` and
         * preserving coroutine [CancellationException] propagation.
         */
        @SuppressLint("MissingPermission")
        fun readSubscriptionTintMap(context: Context): Map<Int, Int> {
            val hasPermission =
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
                    PackageManager.PERMISSION_GRANTED
            if (!hasPermission) return emptyMap()
            return runCatching {
                val manager = context.getSystemService(SubscriptionManager::class.java) ?: return emptyMap()
                val list = manager.activeSubscriptionInfoList.orEmpty()
                val result = LinkedHashMap<Int, Int>(list.size)
                for (info in list) {
                    if (info.subscriptionId >= 0 && info.iconTint != 0) {
                        result[info.subscriptionId] = info.iconTint
                    }
                }
                result
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrDefault(emptyMap())
        }

        fun normalizePhoneKey(address: String): String = SenderAddressNormalizer.normalizeForGrouping(address, blankFallback = "")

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
class AndroidActiveSimProvider internal constructor(
    private val context: Context,
    private val cacheTtlNanos: Long,
    private val nanoTimeProvider: () -> Long,
) : ActiveSimProvider {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        context = context,
        cacheTtlNanos = DEFAULT_CACHE_TTL_NANOS,
        nanoTimeProvider = System::nanoTime,
    )

    private data class CachedSimsSnapshot(
        val sims: List<ActiveSimSlot>,
        val cachedAtNanos: Long,
    )

    private data class CachedDefaultSubId(
        val subId: Int,
        val cachedAtNanos: Long,
    )

    private val cacheLock = Any()

    @Volatile
    private var cachedSims: CachedSimsSnapshot? = null

    @Volatile
    private var cachedDefaultSubId: CachedDefaultSubId? = null

    fun invalidateCache() {
        synchronized(cacheLock) {
            cachedSims = null
            cachedDefaultSubId = null
        }
    }

    override fun hasReadPhoneStatePermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE,
        ) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    override fun getActiveSims(): List<ActiveSimSlot> {
        if (!hasReadPhoneStatePermission()) {
            invalidateCache()
            return emptyList()
        }
        val nowNanos = nanoTimeProvider()
        if (cacheTtlNanos > 0L) {
            cachedSims?.let { snapshot ->
                if (nowNanos - snapshot.cachedAtNanos < cacheTtlNanos) {
                    return snapshot.sims
                }
            }
        }
        val subscriptionManager =
            context.getSystemService(SubscriptionManager::class.java)
                ?: return emptyList()
        val sims = queryActiveSimsFromPlatform(subscriptionManager, getDefaultSmsSubscriptionId()) ?: return emptyList()
        if (cacheTtlNanos > 0L) {
            synchronized(cacheLock) {
                cachedSims = CachedSimsSnapshot(sims = sims, cachedAtNanos = nanoTimeProvider())
            }
        }
        return sims
    }

    @SuppressLint("MissingPermission")
    private fun queryActiveSimsFromPlatform(
        subscriptionManager: SubscriptionManager,
        defaultSubId: Int,
    ): List<ActiveSimSlot>? =
        runCatching {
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
                        iconTintArgb = runCatching { info.iconTint }.getOrNull()?.takeIf { it != 0 },
                        countryIso =
                            runCatching { info.countryIso }
                                .getOrNull()
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                                ?.uppercase(Locale.ROOT),
                        isEmbedded =
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                runCatching { info.isEmbedded }.getOrDefault(false)
                            } else {
                                false
                            },
                        iccId =
                            runCatching { info.iccId }
                                .getOrNull()
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() },
                    )
                }
        }.getOrNull()

    override fun getDefaultSmsSubscriptionId(): Int {
        val nowNanos = nanoTimeProvider()
        if (cacheTtlNanos > 0L) {
            cachedDefaultSubId?.let { cached ->
                if (nowNanos - cached.cachedAtNanos < cacheTtlNanos) {
                    return cached.subId
                }
            }
        }
        val result =
            runCatching {
                SubscriptionManager.getDefaultSmsSubscriptionId()
            }
        val subId = result.getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        if (result.isSuccess && cacheTtlNanos > 0L) {
            synchronized(cacheLock) {
                cachedDefaultSubId = CachedDefaultSubId(subId = subId, cachedAtNanos = nanoTimeProvider())
            }
        }
        return subId
    }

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

    companion object {
        internal const val DEFAULT_CACHE_TTL_NANOS: Long = 5_000_000_000L
    }
}
