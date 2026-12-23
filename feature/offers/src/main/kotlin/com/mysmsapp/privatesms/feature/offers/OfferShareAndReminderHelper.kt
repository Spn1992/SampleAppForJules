package com.mysmsapp.privatesms.feature.offers

import android.content.Intent
import android.content.res.Resources
import java.util.Locale
import java.util.UUID

/**
 * Decoupled request payload emitted by `:feature:offers` and bridged in `:app` to
 * `DirectBootScheduleCoordinator.scheduleReminder` without coupling `:feature:offers`
 * to `:feature:reminders` or `:core:telephony`.
 */
data class OfferExpiryReminderRequest(
    val reminderId: String,
    val scheduleId: String,
    val title: String,
    val providerName: String,
    val eventEpochMillis: Long,
    val triggerEpochMillis: Long,
    val referenceCode: String?,
    val sourceMessageId: Long? = null,
)

/**
 * Pure offline helper for formatting offer share snippets, launching Android's system share
 * chooser, and computing deterministic pre-expiry reminder schedules.
 *
 * Privacy guardrail: NEVER logs coupon codes or raw SMS bodies, and NEVER includes raw SMS
 * metadata (`sourceSmsId`, `senderAddress`, or `sourceBodyPreview`) in share payloads.
 */
object OfferShareAndReminderHelper {
    const val TWENTY_FOUR_HOURS_MILLIS: Long = 24L * 60L * 60L * 1_000L
    const val TWO_HOURS_MILLIS: Long = 2L * 60L * 60L * 1_000L
    const val FIFTEEN_MINUTES_MILLIS: Long = 15L * 60L * 1_000L
    private const val DEFAULT_SHARE_CHOOSER_TITLE = "Share Offer"

    fun formatShareOfferText(
        merchantDisplayName: String,
        discountSummary: String,
        couponCode: String? = null,
        expiryLabel: String? = null,
        resources: Resources? = null,
    ): String {
        val trimmedMerchant = merchantDisplayName.trim()
        val trimmedDiscount = discountSummary.trim()
        return buildString {
            append(trimmedMerchant)
            if (trimmedDiscount.isNotEmpty()) {
                if (isNotEmpty()) append(" — ")
                append(trimmedDiscount)
            }
            couponCode?.trim()?.takeIf { it.isNotEmpty() }?.let { code ->
                val codeLine = resources?.getString(R.string.offers_share_code_line, code) ?: "Code: $code"
                append("\n")
                append(codeLine)
            }
            expiryLabel?.trim()?.takeIf { it.isNotEmpty() }?.let { expiry ->
                append("\n")
                append(expiry)
            }
        }
    }

    fun formatShareOfferText(
        offer: OfferCardItem,
        resolvedExpiryLabel: String = offer.expiryLabel,
        resources: Resources? = null,
    ): String =
        formatShareOfferText(
            merchantDisplayName = offer.merchantDisplayName,
            discountSummary = offer.discountSummary,
            couponCode = offer.couponCode,
            expiryLabel = resolvedExpiryLabel,
            resources = resources,
        )

    fun createShareOfferIntent(
        offer: OfferCardItem,
        resolvedExpiryLabel: String = offer.expiryLabel,
        chooserTitle: String? = null,
        resources: Resources? = null,
    ): Intent {
        val effectiveChooserTitle =
            chooserTitle
                ?: resources?.getString(R.string.offers_share_chooser_title)
                ?: DEFAULT_SHARE_CHOOSER_TITLE
        val shareText =
            formatShareOfferText(
                offer = offer,
                resolvedExpiryLabel = resolvedExpiryLabel,
                resources = resources,
            )
        val subject =
            buildString {
                append(offer.merchantDisplayName.trim())
                val trimmedDiscount = offer.discountSummary.trim()
                if (trimmedDiscount.isNotEmpty()) {
                    if (isNotEmpty()) append(" — ")
                    append(trimmedDiscount)
                }
            }
        val sendIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
        return Intent.createChooser(sendIntent, effectiveChooserTitle)
    }

    fun canScheduleExpiryReminder(
        offer: OfferCardItem,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val expiryMillis = offer.expiryEpochMillis ?: return false
        return !offer.isUsed && expiryMillis > nowEpochMillis
    }

    /**
     * Computes a local pre-expiry trigger timestamp:
     * - 24 hours before expiry if more than 24 hours remain
     * - 2 hours before expiry if between 2 hours and 24 hours remain
     * - 15 minutes from now (clamped to expiry) if 2 hours or less remain
     * - `null` if the offer is already expired (`expiryEpochMillis <= nowEpochMillis`)
     */
    fun computeExpiryReminderTriggerMillis(
        expiryEpochMillis: Long,
        nowEpochMillis: Long,
    ): Long? {
        if (expiryEpochMillis <= nowEpochMillis) return null
        val remainingMillis = expiryEpochMillis - nowEpochMillis
        return when {
            remainingMillis > TWENTY_FOUR_HOURS_MILLIS -> expiryEpochMillis - TWENTY_FOUR_HOURS_MILLIS
            remainingMillis > TWO_HOURS_MILLIS -> expiryEpochMillis - TWO_HOURS_MILLIS
            else -> minOf(nowEpochMillis + FIFTEEN_MINUTES_MILLIS, expiryEpochMillis)
        }
    }

    fun deterministicReminderUuid(offerId: String): String =
        UUID
            .nameUUIDFromBytes("offer-expiry-reminder:$offerId".toByteArray(Charsets.UTF_8))
            .toString()
            .lowercase(Locale.ROOT)

    fun deterministicScheduleUuid(offerId: String): String =
        UUID
            .nameUUIDFromBytes("offer-expiry-schedule:$offerId".toByteArray(Charsets.UTF_8))
            .toString()
            .lowercase(Locale.ROOT)

    fun buildExpiryReminderRequest(
        offer: OfferCardItem,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): OfferExpiryReminderRequest? {
        if (!canScheduleExpiryReminder(offer, nowEpochMillis)) return null
        val expiryMillis = offer.expiryEpochMillis ?: return null
        val triggerMillis = computeExpiryReminderTriggerMillis(expiryMillis, nowEpochMillis) ?: return null
        val merchant = offer.merchantDisplayName.trim()
        val discount = offer.discountSummary.trim()
        val title =
            if (discount.isNotEmpty()) {
                "$merchant — $discount"
            } else {
                merchant
            }
        return OfferExpiryReminderRequest(
            reminderId = deterministicReminderUuid(offer.offerId),
            scheduleId = deterministicScheduleUuid(offer.offerId),
            title = title,
            providerName = merchant,
            eventEpochMillis = expiryMillis,
            triggerEpochMillis = triggerMillis,
            referenceCode = offer.couponCode?.trim()?.takeIf { it.isNotEmpty() },
            sourceMessageId = parseSourceSmsMessageId(offer.sourceSmsId),
        )
    }

    internal fun parseSourceSmsMessageId(rawSourceSmsId: String?): Long? {
        val trimmed = rawSourceSmsId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val numericPart =
            if (trimmed.startsWith("sms:", ignoreCase = true)) {
                trimmed.substring(4).trim()
            } else {
                trimmed
            }
        return numericPart.toLongOrNull()?.takeIf { it > 0L }
    }

    fun buildAutoBookmarkExpiryReminderRequest(
        offer: OfferCardItem,
        autoRemindEnabled: Boolean,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): OfferExpiryReminderRequest? {
        if (!autoRemindEnabled) return null
        return buildExpiryReminderRequest(
            offer = offer,
            nowEpochMillis = nowEpochMillis,
        )
    }
}
