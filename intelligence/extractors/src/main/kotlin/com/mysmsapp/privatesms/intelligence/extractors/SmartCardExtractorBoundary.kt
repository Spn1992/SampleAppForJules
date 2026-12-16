package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.ReminderType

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
    MOVIE(ReminderType.APPOINTMENT),
    APPOINTMENT(ReminderType.APPOINTMENT),
    PACKAGE_DELIVERY(ReminderType.CUSTOM),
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
)

data class ExtractedSmartCard(
    val ruleId: String,
    val ruleVersion: String,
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
)

interface SmartCardExtractorBoundary {
    val moduleStatus: ExtractorKind
        get() = ExtractorKind.BOOTSTRAP_READY

    fun extract(
        input: SmartCardInput,
        nowEpochMillis: Long = input.timestampEpochMillis,
    ): ExtractedSmartCard? = null
}
