package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.DeliveryStage
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import java.time.ZoneId

/**
 * Architectural boundary for `:intelligence:extractors` on-device bill, travel,
 * appointment, and delivery smart-card extractors.
 */
enum class ExtractorKind {
    BOOTSTRAP_READY,
    DETERMINISTIC_RULES_V1,
}

enum class SmartCardCategory(
    val reminderType: ReminderType,
) {
    UTILITY_BILL(ReminderType.BILL),
    CREDIT_CARD_BILL(ReminderType.BILL),
    LOAN_EMI(ReminderType.BILL),
    INSURANCE_RENEWAL(ReminderType.BILL),
    TRAIN(ReminderType.TRAVEL),
    FLIGHT(ReminderType.TRAVEL),
    BUS(ReminderType.TRAVEL),
    HOTEL(ReminderType.TRAVEL),
    MOVIE(ReminderType.EVENT),
    APPOINTMENT(ReminderType.APPOINTMENT),
    PACKAGE_DELIVERY(ReminderType.DELIVERY),
}

enum class ExtractionConfidence {
    HIGH,
    MEDIUM,
}

data class SmartCardInput(
    val smsId: String,
    val sender: String,
    val body: String,
    val timestampEpochMillis: Long,
    val parsedHeader: TraiHeaderInfo? = null,
    val zoneId: ZoneId = ZoneId.systemDefault(),
)

data class ExtractedSmartCard(
    val ruleId: String,
    val category: SmartCardCategory,
    val reminderType: ReminderType,
    val confidence: ExtractionConfidence,
    val title: String,
    val providerName: String,
    val eventEpochMillis: Long,
    val amountPaise: Long? = null,
    val referenceCode: String? = null,
    val sourceSmsId: String,
    val sourceMessageNumericId: Long? = null,
    val alertTriggerEpochMillis: List<Long> = listOf(eventEpochMillis),
    val shipmentGroupingKey: String? = null,
    val deliveryStage: DeliveryStage? = null,
)

interface SmartCardExtractorBoundary {
    val moduleStatus: ExtractorKind
        get() = ExtractorKind.BOOTSTRAP_READY

    fun extract(
        input: SmartCardInput,
        nowEpochMillis: Long = input.timestampEpochMillis,
    ): ExtractedSmartCard? = null
}

/**
 * Input payload for on-device promotional coupon extraction.
 */
data class CouponExtractionInput(
    val smsId: String,
    val sender: String,
    val body: String,
    val timestampEpochMillis: Long,
    val phishingFlagged: Boolean = false,
    val zoneId: ZoneId = ZoneId.systemDefault(),
)

/**
 * Deterministic coupon/offer record extracted strictly offline from a local promotional SMS.
 */
data class ExtractedCoupon(
    val sourceSmsId: String,
    val senderAddress: String,
    val merchantNormalized: String,
    val merchantDisplayName: String,
    val couponCode: String?,
    val discountSummary: String,
    val expiryEpochMillis: Long?,
    val confidence: Float,
)

/**
 * Architectural boundary for `:intelligence:extractors` offline promotional coupon extraction.
 */
interface CouponExtractorBoundary {
    fun extract(input: CouponExtractionInput): ExtractedCoupon? = null
}
