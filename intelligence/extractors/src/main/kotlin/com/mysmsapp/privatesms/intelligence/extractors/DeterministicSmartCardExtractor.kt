package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deterministic, versioned on-device smart-card extractor for Indian utility bills,
 * credit card bills, loan EMIs, insurance renewals, IRCTC trains, flights, buses,
 * hotels, movies, appointments, and package deliveries.
 *
 * Guardrails:
 * - Strictly skips TRAI `-P` promotional headers and `140` telemarketing numbers.
 * - Skips pure OTP messages and 24-hour RBI AutoPay pre-debit notices (handled by Passbook).
 * - Zero cloud calls and zero PII diagnostic logging.
 * - Pre-compiled regexes for sub-millisecond extraction latency (< 20 ms budget).
 */
@Singleton
class DeterministicSmartCardExtractor
    @Inject
    constructor() : SmartCardExtractorBoundary {
        override val moduleStatus: ExtractorKind = ExtractorKind.DETERMINISTIC_RULES_V1

        override fun extract(
            input: SmartCardInput,
            nowEpochMillis: Long,
        ): ExtractedSmartCard? {
            val body = input.body.trim()
            if (body.length < MIN_BODY_LENGTH) return null

            val header = input.parsedHeader ?: TraiHeaderParser.parse(input.sender)
            if (isSkippedSender(header.suffix, header.senderKind)) return null

            val lower = body.lowercase(Locale.ROOT)
            if (isAutoPayPreDebitNotice(lower) || isPureOtpMessage(lower)) return null

            val anchorMillis = if (input.timestampEpochMillis > 0L) input.timestampEpochMillis else nowEpochMillis
            val ctx =
                ExtractionContext(
                    input = input,
                    body = body,
                    lower = lower,
                    entityCode = header.principalEntityCode.orEmpty().uppercase(Locale.ROOT),
                    anchorMillis = anchorMillis,
                    numericSmsId = SmartCardParsingSupport.parseNumericSmsId(input.smsId),
                    zoneId = input.zoneId,
                )

            return TravelAndEventSmartCardRules.extractTravelAndEntertainment(ctx)
                ?: BillAndFinanceSmartCardRules.extract(ctx)
                ?: TravelAndEventSmartCardRules.extractAppointmentAndDelivery(ctx)
        }

        private fun isSkippedSender(
            suffix: TraiSuffix,
            senderKind: SenderKind,
        ): Boolean =
            suffix == TraiSuffix.P ||
                senderKind == SenderKind.PROMO_NUMERIC_140 ||
                senderKind == SenderKind.PERSONAL_NUMBER

        private fun isAutoPayPreDebitNotice(lower: String): Boolean =
            AUTOPAY_DEBIT_PHRASES.any { lower.contains(it) } &&
                AUTOPAY_MANDATE_CUES.any { lower.contains(it) }

        private fun isPureOtpMessage(lower: String): Boolean =
            OTP_PHRASES.any { lower.contains(it) } &&
                BOOKING_OR_BILL_CUES.none { lower.contains(it) }

        companion object {
            const val RULE_VERSION = SmartCardParsingSupport.RULE_VERSION
            private const val MIN_BODY_LENGTH = 16
            private val AUTOPAY_DEBIT_PHRASES = listOf("will be debited", "scheduled for debit", "pre-debit")
            private val AUTOPAY_MANDATE_CUES = listOf("autopay", "e-mandate", "mandate", "umn")
            private val OTP_PHRASES = listOf("otp", "one time password", "verification code")
            private val BOOKING_OR_BILL_CUES = listOf("pnr", "due", "flight", "delivery")
        }
    }
