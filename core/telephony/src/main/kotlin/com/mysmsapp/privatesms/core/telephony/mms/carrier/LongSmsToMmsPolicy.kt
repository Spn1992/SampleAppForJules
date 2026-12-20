package com.mysmsapp.privatesms.core.telephony.mms.carrier

import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.SmsSegmentMetrics
import javax.inject.Inject
import javax.inject.Singleton

/**
 * User-configurable policy controlling when a long text draft should automatically convert
 * from multipart SMS to MMS.
 */
sealed interface LongSmsToMmsConversionMode {
    /**
     * Follow the active SIM carrier's `smsToMmsTextThreshold` and `smsToMmsTextLengthThreshold`
     * values resolved from [MmsCarrierConfig].
     */
    data object CarrierDefault : LongSmsToMmsConversionMode

    /**
     * Never auto-convert long text drafts to MMS; always send as multipart SMS.
     */
    data object AlwaysSms : LongSmsToMmsConversionMode

    /**
     * Auto-convert to MMS once the draft reaches or exceeds [segmentThreshold] SMS segments.
     */
    data class CustomSegmentThreshold(
        val segmentThreshold: Int,
    ) : LongSmsToMmsConversionMode {
        init {
            require(segmentThreshold > 0) {
                "segmentThreshold must be positive"
            }
        }
    }
}

/**
 * Explains why [LongSmsToMmsPolicy.evaluate] chose to convert (or not convert) a draft to MMS.
 */
enum class LongSmsToMmsConversionReason {
    NONE,
    CARRIER_SEGMENT_THRESHOLD,
    CARRIER_TEXT_LENGTH_THRESHOLD,
    CUSTOM_SEGMENT_THRESHOLD,
}

/**
 * Outcome of evaluating a text draft against per-SIM carrier config and conversion mode.
 */
data class LongSmsToMmsDecision(
    val shouldConvertToMms: Boolean,
    val reason: LongSmsToMmsConversionReason,
    val metrics: SmsSegmentMetrics,
    val effectiveSegmentThreshold: Int? = null,
    val effectiveTextLengthThreshold: Int? = null,
)

/**
 * Stateless policy evaluator that determines whether an outgoing text draft should auto-convert
 * from SMS to MMS at exact GSM-7 and UCS-2 segment and character-length boundaries.
 */
object LongSmsToMmsPolicy {
    fun evaluate(
        body: String,
        carrierConfig: MmsCarrierConfig,
        mode: LongSmsToMmsConversionMode = LongSmsToMmsConversionMode.CarrierDefault,
    ): LongSmsToMmsDecision {
        val metrics = SmsSegmentCounter.calculate(body)
        return when (mode) {
            LongSmsToMmsConversionMode.AlwaysSms ->
                LongSmsToMmsDecision(
                    shouldConvertToMms = false,
                    reason = LongSmsToMmsConversionReason.NONE,
                    metrics = metrics,
                )

            is LongSmsToMmsConversionMode.CustomSegmentThreshold -> {
                val threshold = mode.segmentThreshold
                val shouldConvert = body.isNotBlank() && metrics.segmentCount >= threshold
                LongSmsToMmsDecision(
                    shouldConvertToMms = shouldConvert,
                    reason =
                        if (shouldConvert) {
                            LongSmsToMmsConversionReason.CUSTOM_SEGMENT_THRESHOLD
                        } else {
                            LongSmsToMmsConversionReason.NONE
                        },
                    metrics = metrics,
                    effectiveSegmentThreshold = threshold,
                )
            }

            LongSmsToMmsConversionMode.CarrierDefault -> {
                val segmentThreshold = carrierConfig.smsToMmsTextThreshold.takeIf { it > 0 }
                val lengthThreshold = carrierConfig.smsToMmsTextLengthThreshold.takeIf { it > 0 }
                if (body.isBlank() || metrics.segmentCount == 0) {
                    return LongSmsToMmsDecision(
                        shouldConvertToMms = false,
                        reason = LongSmsToMmsConversionReason.NONE,
                        metrics = metrics,
                        effectiveSegmentThreshold = segmentThreshold,
                        effectiveTextLengthThreshold = lengthThreshold,
                    )
                }
                val reason =
                    when {
                        lengthThreshold != null && body.length >= lengthThreshold ->
                            LongSmsToMmsConversionReason.CARRIER_TEXT_LENGTH_THRESHOLD

                        segmentThreshold != null && metrics.segmentCount >= segmentThreshold ->
                            LongSmsToMmsConversionReason.CARRIER_SEGMENT_THRESHOLD

                        else -> LongSmsToMmsConversionReason.NONE
                    }
                LongSmsToMmsDecision(
                    shouldConvertToMms = reason != LongSmsToMmsConversionReason.NONE,
                    reason = reason,
                    metrics = metrics,
                    effectiveSegmentThreshold = segmentThreshold,
                    effectiveTextLengthThreshold = lengthThreshold,
                )
            }
        }
    }
}

/**
 * Injectable per-SIM evaluator that combines [MmsCarrierConfigResolver] with [LongSmsToMmsPolicy].
 */
@Singleton
class LongSmsToMmsPolicyEvaluator
    @Inject
    constructor(
        private val carrierConfigResolver: MmsCarrierConfigResolver,
    ) {
        fun evaluateForSubscription(
            subscriptionId: Int,
            body: String,
            mode: LongSmsToMmsConversionMode = LongSmsToMmsConversionMode.CarrierDefault,
        ): LongSmsToMmsDecision {
            val carrierConfig = carrierConfigResolver.resolveForSubscription(subscriptionId)
            return LongSmsToMmsPolicy.evaluate(
                body = body,
                carrierConfig = carrierConfig,
                mode = mode,
            )
        }
    }
