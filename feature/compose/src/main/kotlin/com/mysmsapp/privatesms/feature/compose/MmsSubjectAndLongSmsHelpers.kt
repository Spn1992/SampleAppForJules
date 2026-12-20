package com.mysmsapp.privatesms.feature.compose

import android.os.Bundle
import android.telephony.SmsManager
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway

/**
 * Carrier-safe MMS subject length cap matching AOSP's default `MmsConfig.DEFAULT_MAX_SUBJECT_LENGTH`.
 */
const val MMS_SUBJECT_MAX_LENGTH: Int = 40

/**
 * Strips line breaks from MMS subject input and enforces [maxLength].
 */
fun sanitizeMmsSubjectInput(
    raw: String,
    maxLength: Int = MMS_SUBJECT_MAX_LENGTH,
): String =
    raw
        .filterNot { ch ->
            ch == '\n' || ch == '\r' || ch == '\u0085' || ch == '\u2028' || ch == '\u2029'
        }.take(maxLength.coerceAtLeast(0))

/**
 * Normalizes an authored MMS subject for transport submission, returning `null` if blank.
 */
fun normalizeMmsSubjectForSend(
    raw: String?,
    maxLength: Int = MMS_SUBJECT_MAX_LENGTH,
): String? {
    if (raw.isNullOrBlank()) return null
    return sanitizeMmsSubjectInput(raw, maxLength).trim().takeIf { it.isNotEmpty() }
}

/**
 * Removes the leading `"<subject> · "` prefix (or exact subject-only string) that
 * `TelephonyThreadMmsHelpers` synthesizes into `ThreadSmsRecord.body` so message bubbles can render
 * the subject as a dedicated header without duplicating it inside the body.
 */
fun stripDuplicatedMmsSubjectFromBody(
    body: String,
    subject: String?,
): String {
    val trimmedSubject = subject?.trim()?.takeIf { it.isNotEmpty() } ?: return body
    val trimmedBody = body.trim()
    if (trimmedBody == trimmedSubject) return ""
    val middotPrefix = "$trimmedSubject · "
    return when {
        body.startsWith(middotPrefix) -> body.removePrefix(middotPrefix)
        trimmedBody.startsWith(middotPrefix) -> trimmedBody.removePrefix(middotPrefix)
        else -> body
    }
}

/**
 * Normalized carrier SMS-to-MMS conversion thresholds for the active SIM subscription.
 * Non-positive or missing carrier values are normalized to [DISABLED] (`-1`).
 */
data class CarrierSmsToMmsThreshold(
    val textThresholdParts: Int = DISABLED,
    val textLengthThresholdChars: Int = DISABLED,
) {
    val isEnabled: Boolean
        get() = textThresholdParts > 0 || textLengthThresholdChars > 0

    fun exceedsThreshold(text: String): Boolean {
        if (!isEnabled || text.isBlank()) return false
        if (textLengthThresholdChars > 0 && text.length >= textLengthThresholdChars) {
            return true
        }
        if (textThresholdParts > 0) {
            val metrics = SmsSegmentCounter.calculate(text)
            if (metrics.segmentCount >= textThresholdParts) {
                return true
            }
        }
        return false
    }

    companion object {
        const val DISABLED: Int = -1
        val None: CarrierSmsToMmsThreshold = CarrierSmsToMmsThreshold()
    }
}

/**
 * Reads carrier SMS-to-MMS part and character-length thresholds from `SmsManager.getCarrierConfigValues`
 * via [MmsSmsManagerGateway] without modifying `:core:telephony`.
 */
object CarrierSmsToMmsThresholdResolver {
    fun fromCarrierConfigBundle(bundle: Bundle?): CarrierSmsToMmsThreshold {
        if (bundle == null) return CarrierSmsToMmsThreshold.None
        val rawParts =
            bundle.getInt(
                SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD,
                CarrierSmsToMmsThreshold.DISABLED,
            )
        val rawLength =
            bundle.getInt(
                SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD,
                CarrierSmsToMmsThreshold.DISABLED,
            )
        return CarrierSmsToMmsThreshold(
            textThresholdParts = rawParts.takeIf { it > 0 } ?: CarrierSmsToMmsThreshold.DISABLED,
            textLengthThresholdChars = rawLength.takeIf { it > 0 } ?: CarrierSmsToMmsThreshold.DISABLED,
        )
    }

    fun resolve(
        gateway: MmsSmsManagerGateway?,
        subscriptionId: Int,
    ): CarrierSmsToMmsThreshold {
        if (gateway == null) return CarrierSmsToMmsThreshold.None
        val bundle = runCatching { gateway.getCarrierConfigValues(subscriptionId) }.getOrNull()
        return fromCarrierConfigBundle(bundle)
    }
}
