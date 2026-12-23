package com.mysmsapp.privatesms.core.telephony.mms.carrier

import android.os.Bundle
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Normalized per-SIM carrier MMS configuration derived from [SmsManager.getCarrierConfigValues].
 */
data class MmsCarrierConfig(
    val subscriptionId: Int,
    val maxMessageSizeBytes: Int = DEFAULT_MAX_MESSAGE_SIZE_BYTES,
    val maxImageWidth: Int = DEFAULT_MAX_IMAGE_WIDTH,
    val maxImageHeight: Int = DEFAULT_MAX_IMAGE_HEIGHT,
    val recipientLimit: Int = DEFAULT_RECIPIENT_LIMIT,
    val groupMmsEnabled: Boolean = true,
    val supportContentDisposition: Boolean = true,
    val deliveryReportsEnabled: Boolean = false,
    val readReportsEnabled: Boolean = false,
    val smsToMmsTextThreshold: Int = DISABLED_SMS_TO_MMS_THRESHOLD,
    val smsToMmsTextLengthThreshold: Int = DISABLED_SMS_TO_MMS_THRESHOLD,
) {
    companion object {
        // Conservative 300 KiB fallback matching Indian legacy MMSC ceilings (BSNL/Vi) when carrier bundle omits cap
        const val DEFAULT_MAX_MESSAGE_SIZE_BYTES: Int = 300 * 1024
        const val MIN_SAFE_MESSAGE_SIZE_BYTES: Int = 32 * 1024
        const val MAX_SAFE_MESSAGE_SIZE_BYTES: Int = 4 * 1024 * 1024
        const val DEFAULT_MAX_IMAGE_WIDTH: Int = 1600
        const val DEFAULT_MAX_IMAGE_HEIGHT: Int = 1200
        const val DEFAULT_RECIPIENT_LIMIT: Int = 20
        const val DISABLED_SMS_TO_MMS_THRESHOLD: Int = -1

        fun fromCarrierBundle(
            subscriptionId: Int,
            bundle: Bundle?,
        ): MmsCarrierConfig {
            if (bundle == null) {
                return MmsCarrierConfig(subscriptionId = subscriptionId)
            }
            val rawMaxBytes = bundle.getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, DEFAULT_MAX_MESSAGE_SIZE_BYTES)
            val maxBytes =
                if (rawMaxBytes <= 0) {
                    DEFAULT_MAX_MESSAGE_SIZE_BYTES
                } else {
                    rawMaxBytes.coerceIn(MIN_SAFE_MESSAGE_SIZE_BYTES, MAX_SAFE_MESSAGE_SIZE_BYTES)
                }

            val rawWidth = bundle.getInt(SmsManager.MMS_CONFIG_MAX_IMAGE_WIDTH, DEFAULT_MAX_IMAGE_WIDTH)
            val rawHeight = bundle.getInt(SmsManager.MMS_CONFIG_MAX_IMAGE_HEIGHT, DEFAULT_MAX_IMAGE_HEIGHT)
            val rawRecipients = bundle.getInt(SmsManager.MMS_CONFIG_RECIPIENT_LIMIT, DEFAULT_RECIPIENT_LIMIT)
            val rawSmsToMmsTextThreshold =
                bundle.getInt(
                    SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD,
                    DISABLED_SMS_TO_MMS_THRESHOLD,
                )
            val rawSmsToMmsTextLengthThreshold =
                bundle.getInt(
                    SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD,
                    DISABLED_SMS_TO_MMS_THRESHOLD,
                )

            return MmsCarrierConfig(
                subscriptionId = subscriptionId,
                maxMessageSizeBytes = maxBytes,
                maxImageWidth = if (rawWidth > 0) rawWidth else DEFAULT_MAX_IMAGE_WIDTH,
                maxImageHeight = if (rawHeight > 0) rawHeight else DEFAULT_MAX_IMAGE_HEIGHT,
                recipientLimit =
                    if (rawRecipients > 0 && rawRecipients < Int.MAX_VALUE) {
                        rawRecipients
                    } else {
                        DEFAULT_RECIPIENT_LIMIT
                    },
                groupMmsEnabled = bundle.getBoolean(SmsManager.MMS_CONFIG_GROUP_MMS_ENABLED, true),
                supportContentDisposition =
                    bundle.getBoolean(
                        SmsManager.MMS_CONFIG_SUPPORT_MMS_CONTENT_DISPOSITION,
                        true,
                    ),
                deliveryReportsEnabled =
                    bundle.getBoolean(
                        SmsManager.MMS_CONFIG_MMS_DELIVERY_REPORT_ENABLED,
                        false,
                    ),
                readReportsEnabled =
                    bundle.getBoolean(
                        SmsManager.MMS_CONFIG_MMS_READ_REPORT_ENABLED,
                        false,
                    ),
                smsToMmsTextThreshold = normalizePositiveThreshold(rawSmsToMmsTextThreshold),
                smsToMmsTextLengthThreshold = normalizePositiveThreshold(rawSmsToMmsTextLengthThreshold),
            )
        }

        private fun normalizePositiveThreshold(rawValue: Int): Int = if (rawValue > 0) rawValue else DISABLED_SMS_TO_MMS_THRESHOLD
    }
}

interface MmsCarrierConfigResolver {
    fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig
}

@Singleton
class AndroidMmsCarrierConfigResolver(
    private val smsManagerGateway: MmsSmsManagerGateway,
    private val cacheTtlNanos: Long = DEFAULT_CACHE_TTL_NANOS,
    private val nanoTimeProvider: () -> Long = System::nanoTime,
) : MmsCarrierConfigResolver {
    @Inject
    constructor(
        smsManagerGateway: MmsSmsManagerGateway,
    ) : this(
        smsManagerGateway = smsManagerGateway,
        cacheTtlNanos = DEFAULT_CACHE_TTL_NANOS,
        nanoTimeProvider = System::nanoTime,
    )

    private data class CachedConfigEntry(
        val config: MmsCarrierConfig,
        val cachedAtNanos: Long,
    )

    private val cache = ConcurrentHashMap<Int, CachedConfigEntry>()

    override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig {
        val normalizedSubId = normalizeSubscriptionId(subscriptionId)
        val nowNanos = nanoTimeProvider()
        val cached = cache[normalizedSubId]
        if (cached != null && isFresh(cached, nowNanos)) {
            return cached.config
        }
        val bundle = smsManagerGateway.getCarrierConfigValues(normalizedSubId)
        val resolved = MmsCarrierConfig.fromCarrierBundle(normalizedSubId, bundle)
        if (bundle == null || cacheTtlNanos <= 0L) {
            cache.remove(normalizedSubId)
            return resolved
        }
        if (cache.size >= MAX_CACHE_ENTRIES && !cache.containsKey(normalizedSubId)) {
            evictExpiredEntries(nowNanos)
            if (cache.size >= MAX_CACHE_ENTRIES) {
                cache.clear()
            }
        }
        cache[normalizedSubId] = CachedConfigEntry(config = resolved, cachedAtNanos = nanoTimeProvider())
        return resolved
    }

    fun invalidate(subscriptionId: Int? = null) {
        if (subscriptionId == null) {
            cache.clear()
        } else {
            cache.remove(normalizeSubscriptionId(subscriptionId))
        }
    }

    private fun isFresh(
        entry: CachedConfigEntry,
        nowNanos: Long,
    ): Boolean {
        if (cacheTtlNanos <= 0L) return false
        val elapsedNanos = nowNanos - entry.cachedAtNanos
        return elapsedNanos >= 0L && elapsedNanos < cacheTtlNanos
    }

    private fun evictExpiredEntries(nowNanos: Long) {
        val iterator = cache.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (!isFresh(entry.value, nowNanos)) {
                iterator.remove()
            }
        }
    }

    companion object {
        val DEFAULT_CACHE_TTL_NANOS: Long = TimeUnit.MINUTES.toNanos(5L)
        private const val MAX_CACHE_ENTRIES: Int = 32

        private fun normalizeSubscriptionId(subscriptionId: Int): Int =
            if (subscriptionId >= 0) {
                subscriptionId
            } else {
                SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
            }
    }
}
