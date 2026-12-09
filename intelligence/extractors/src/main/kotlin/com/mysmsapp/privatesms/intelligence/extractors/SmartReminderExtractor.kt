package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.rupeevault.privatesms.core.model.AccountMaskValidator
import com.rupeevault.privatesms.core.model.ReminderCategory
import com.rupeevault.privatesms.core.model.ReminderConfirmationStatus
import com.rupeevault.privatesms.core.model.ReminderLifecycleState
import com.rupeevault.privatesms.core.model.SmartReminderItem
import com.rupeevault.privatesms.core.model.SmsMessageRecord
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Deterministic on-device Smart Reminder extractor extending beyond AutoPay mandates to detect:
 * - Utility bills (electricity, water, gas, broadband, postpaid, DTH, credit card, EMI, insurance)
 * - Indian Railways train PNRs (10-digit PNR, train number, coach/seat/berth)
 * - Flights (airline, flight code, booking ref/PNR, route)
 * - Shopping & package deliveries (out for delivery / arriving today / AWB tracking)
 * - Appointments (doctor, clinic, hospital, lab, diagnostic)
 *
 * Confidence policy (SPEC.md Section 4.5):
 * - High confidence (>= 0.80f) -> [ReminderConfirmationStatus.AUTO_CREATED]
 * - Uncertain (0.50f..<0.80f) -> [ReminderConfirmationStatus.NEEDS_CONFIRMATION]
 */
class SmartReminderExtractor : SmartCardExtractorBoundary {

    override val moduleStatus: ExtractorKind = ExtractorKind.REMINDER

    fun extract(sms: SmsMessageRecord): SmartReminderItem? {
        val body = sms.body
        if (body.isBlank()) return null

        // Skip promotional spam or OTP-only messages
        val header = TraiHeaderParser.parse(sms.senderAddress)
        if (header.suffix == com.mysmsapp.privatesms.core.model.TraiSuffix.P) return null

        return extractTrainPnr(sms, header.principalEntityCode)
            ?: extractFlight(sms, header.principalEntityCode)
            ?: extractUtilityBill(sms, header.principalEntityCode)
            ?: extractDelivery(sms, header.principalEntityCode)
            ?: extractAppointment(sms, header.principalEntityCode)
    }

    fun extractAll(messages: List<SmsMessageRecord>): List<SmartReminderItem> {
        val seenIds = HashSet<String>()
        val results = ArrayList<SmartReminderItem>()
        for (sms in messages.sortedByDescending { it.timestampEpochMillis }) {
            val item = extract(sms) ?: continue
            if (seenIds.add(item.reminderId)) {
                results += item
            }
        }
        return results.sortedBy { it.dueAtEpochMillis }
    }

    private fun extractTrainPnr(sms: SmsMessageRecord, entityCode: String?): SmartReminderItem? {
        val body = sms.body
        val pnrMatch = TRAIN_PNR_REGEX.find(body)
        val hasTrainSignal = TRAIN_KEYWORD_REGEX.containsMatchIn(body) ||
            entityCode?.contains("IRCTC", ignoreCase = true) == true

        if (pnrMatch == null && !hasTrainSignal) return null
        if (pnrMatch == null) {
            // Uncertain train mention without 10-digit PNR
            val dueDate = parseDueOrEventDate(body, sms.timestampEpochMillis) ?: return null
            return SmartReminderItem(
                reminderId = "rem_train_${sms.smsId}",
                sourceSmsId = sms.smsId,
                linkedTransactionId = "ext_${sms.smsId}",
                title = "Train Journey",
                provider = entityCode ?: sms.senderAddress,
                amountPaise = 0L,
                dueAtEpochMillis = dueDate,
                accountLast4 = null,
                state = ReminderLifecycleState.ACTIVE,
                category = ReminderCategory.TRAIN,
                confirmationStatus = ReminderConfirmationStatus.NEEDS_CONFIRMATION,
                subtitle = AccountMaskValidator.redactAccountRuns(body.take(80)),
                confidence = 0.65f,
            )
        }

        val pnr = pnrMatch.groupValues[1]
        val trainMatch = TRAIN_NUMBER_NAME_REGEX.find(body)
        val trainLabel = trainMatch?.value?.trim()?.take(32) ?: "Train Journey"
        val coachSeat = COACH_SEAT_REGEX.find(body)?.value?.trim()
        val dueAt = parseDueOrEventDate(body, sms.timestampEpochMillis)
            ?: (sms.timestampEpochMillis + ONE_DAY_MS)

        val confidence = if (hasTrainSignal) 0.96f else 0.72f
        return SmartReminderItem(
            reminderId = "rem_train_${sms.smsId}",
            sourceSmsId = sms.smsId,
            linkedTransactionId = "ext_${sms.smsId}",
            title = if (trainLabel.startsWith("Train", ignoreCase = true)) trainLabel else "Train $trainLabel",
            provider = if (entityCode?.contains("IRCTC", ignoreCase = true) == true) "IRCTC" else (entityCode ?: sms.senderAddress),
            amountPaise = parseAmountPaise(body) ?: 0L,
            dueAtEpochMillis = dueAt,
            accountLast4 = null,
            state = ReminderLifecycleState.ACTIVE,
            category = ReminderCategory.TRAIN,
            confirmationStatus = statusForConfidence(confidence),
            referenceCode = "PNR $pnr",
            subtitle = listOfNotNull("PNR $pnr", coachSeat).joinToString(" · "),
            confidence = confidence,
        )
    }

    private fun extractFlight(sms: SmsMessageRecord, entityCode: String?): SmartReminderItem? {
        val body = sms.body
        val hasFlightKeyword = FLIGHT_KEYWORD_REGEX.containsMatchIn(body)
        val flightCodeMatch = FLIGHT_CODE_REGEX.find(body)
        if (!hasFlightKeyword && flightCodeMatch == null) return null

        val flightCode = flightCodeMatch?.groupValues?.get(1)?.uppercase(Locale.ROOT)
        val routeMatch = FLIGHT_ROUTE_REGEX.find(body)
        val route = routeMatch?.let { "${it.groupValues[1].uppercase(Locale.ROOT)} → ${it.groupValues[2].uppercase(Locale.ROOT)}" }
        val pnr = FLIGHT_PNR_REGEX.find(body)?.groupValues?.get(1)?.uppercase(Locale.ROOT)
        val dueAt = parseDueOrEventDate(body, sms.timestampEpochMillis)
            ?: (sms.timestampEpochMillis + ONE_DAY_MS)

        val confidence = when {
            flightCode != null && (route != null || pnr != null) -> 0.95f
            hasFlightKeyword && (flightCode != null || route != null || pnr != null) -> 0.85f
            hasFlightKeyword -> 0.65f
            else -> return null
        }

        val provider = resolveAirlineProvider(body, entityCode, sms.senderAddress)
        val title = listOfNotNull("Flight", flightCode, route).joinToString(" ")
        return SmartReminderItem(
            reminderId = "rem_flight_${sms.smsId}",
            sourceSmsId = sms.smsId,
            linkedTransactionId = "ext_${sms.smsId}",
            title = title,
            provider = provider,
            amountPaise = 0L,
            dueAtEpochMillis = dueAt,
            accountLast4 = null,
            state = ReminderLifecycleState.ACTIVE,
            category = ReminderCategory.FLIGHT,
            confirmationStatus = statusForConfidence(confidence),
            referenceCode = pnr?.let { "PNR $it" },
            subtitle = listOfNotNull(route, pnr?.let { "PNR $it" }).joinToString(" · ").ifBlank { null },
            confidence = confidence,
        )
    }

    private fun extractUtilityBill(sms: SmsMessageRecord, entityCode: String?): SmartReminderItem? {
        val body = sms.body
        // Do not duplicate RBI 24h AutoPay pre-debit notices already handled by PassbookLedgerEngine
        if (AUTOPAY_PREDEBIT_REGEX.containsMatchIn(body)) return null

        val billTypeMatch = BILL_TYPE_REGEX.find(body) ?: return null
        val hasDueSignal = BILL_DUE_SIGNAL_REGEX.containsMatchIn(body)
        val amountPaise = parseAmountPaise(body)
        val dueAt = parseDueOrEventDate(body, sms.timestampEpochMillis)

        if (!hasDueSignal && amountPaise == null) return null

        val confidence = when {
            hasDueSignal && amountPaise != null && dueAt != null -> 0.94f
            hasDueSignal && (amountPaise != null || dueAt != null) -> 0.84f
            else -> 0.65f
        }

        val billKind = billTypeMatch.value.trim().replaceFirstChar { it.titlecase(Locale.ROOT) }
        val provider = resolveUtilityProvider(body, entityCode, sms.senderAddress)
        val maskedLast4 = extractSafeAccountLast4(body)

        return SmartReminderItem(
            reminderId = "rem_bill_${sms.smsId}",
            sourceSmsId = sms.smsId,
            linkedTransactionId = "ext_${sms.smsId}",
            title = if (billKind.endsWith("bill", ignoreCase = true)) billKind else "$billKind Bill",
            provider = provider,
            amountPaise = amountPaise ?: 0L,
            dueAtEpochMillis = dueAt ?: (sms.timestampEpochMillis + 3L * ONE_DAY_MS),
            accountLast4 = maskedLast4,
            state = ReminderLifecycleState.ACTIVE,
            category = ReminderCategory.BILL,
            confirmationStatus = statusForConfidence(confidence),
            subtitle = if (amountPaise != null) "Bill payment due" else "Confirm bill due date",
            confidence = confidence,
        )
    }

    private fun extractDelivery(sms: SmsMessageRecord, entityCode: String?): SmartReminderItem? {
        val body = sms.body
        if (!DELIVERY_REGEX.containsMatchIn(body)) return null

        val strongSignal = DELIVERY_STRONG_REGEX.containsMatchIn(body)
        val awb = AWB_TRACKING_REGEX.find(body)?.groupValues?.get(1)
        val dueAt = parseDueOrEventDate(body, sms.timestampEpochMillis) ?: sms.timestampEpochMillis
        val confidence = if (strongSignal) 0.90f else 0.68f
        val provider = resolveDeliveryProvider(body, entityCode, sms.senderAddress)

        return SmartReminderItem(
            reminderId = "rem_delivery_${sms.smsId}",
            sourceSmsId = sms.smsId,
            linkedTransactionId = "ext_${sms.smsId}",
            title = "$provider Delivery",
            provider = provider,
            amountPaise = 0L,
            dueAtEpochMillis = dueAt,
            accountLast4 = null,
            state = ReminderLifecycleState.ACTIVE,
            category = ReminderCategory.DELIVERY,
            confirmationStatus = statusForConfidence(confidence),
            referenceCode = awb?.let { "AWB $it" },
            subtitle = if (body.contains("out for delivery", ignoreCase = true)) {
                "Out for delivery today"
            } else {
                "Package arriving soon"
            },
            confidence = confidence,
        )
    }

    private fun extractAppointment(sms: SmsMessageRecord, entityCode: String?): SmartReminderItem? {
        val body = sms.body
        if (!APPOINTMENT_REGEX.containsMatchIn(body)) return null

        val dueAt = parseDueOrEventDate(body, sms.timestampEpochMillis)
        val hasTime = TIME_REGEX.containsMatchIn(body)
        val confidence = when {
            dueAt != null && hasTime -> 0.88f
            dueAt != null || hasTime -> 0.70f
            else -> return null
        }

        val doctorOrClinic = DOCTOR_CLINIC_REGEX.find(body)?.value?.trim()
        val provider = doctorOrClinic ?: entityCode ?: sms.senderAddress
        val timeText = TIME_REGEX.find(body)?.value?.trim()

        return SmartReminderItem(
            reminderId = "rem_appt_${sms.smsId}",
            sourceSmsId = sms.smsId,
            linkedTransactionId = "ext_${sms.smsId}",
            title = doctorOrClinic?.let { "Appointment · $it" } ?: "Scheduled Appointment",
            provider = provider,
            amountPaise = 0L,
            dueAtEpochMillis = dueAt ?: (sms.timestampEpochMillis + ONE_DAY_MS),
            accountLast4 = null,
            state = ReminderLifecycleState.ACTIVE,
            category = ReminderCategory.APPOINTMENT,
            confirmationStatus = statusForConfidence(confidence),
            subtitle = timeText?.let { "Scheduled at $it" } ?: "Confirm appointment details",
            confidence = confidence,
        )
    }

    private fun statusForConfidence(confidence: Float): ReminderConfirmationStatus {
        return if (confidence >= AUTO_CREATE_THRESHOLD) {
            ReminderConfirmationStatus.AUTO_CREATED
        } else {
            ReminderConfirmationStatus.NEEDS_CONFIRMATION
        }
    }

    private fun parseAmountPaise(body: String): Long? {
        val match = AMOUNT_REGEX.find(body) ?: return null
        val cleaned = match.groupValues[1].replace(",", "")
        val rupees = cleaned.toDoubleOrNull() ?: return null
        return (rupees * 100.0).roundToLong()
    }

    private fun extractSafeAccountLast4(body: String): String? {
        val match = MASKED_LAST4_REGEX.find(body) ?: return null
        return runCatching { AccountMaskValidator.extractSafeLast4(match.groupValues[1]) }.getOrNull()
    }

    private fun parseDueOrEventDate(body: String, fallbackReferenceMs: Long): Long? {
        val zone = ZoneId.of("Asia/Kolkata")
        val refDate = Instant.ofEpochMilli(fallbackReferenceMs).atZone(zone).toLocalDate()

        if (body.contains("today", ignoreCase = true)) {
            return refDate.atStartOfDay(zone).toInstant().toEpochMilli()
        }
        if (body.contains("tomorrow", ignoreCase = true)) {
            return refDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        }

        // Format: 18 Dec 2026 or 18 Dec
        DATE_DMY_WORD_REGEX.find(body)?.let { m ->
            val day = m.groupValues[1].toIntOrNull() ?: return@let
            val month = parseMonth(m.groupValues[2]) ?: return@let
            val year = m.groupValues.getOrNull(3)?.toIntOrNull()?.let { y ->
                if (y < 100) 2000 + y else y
            } ?: inferYear(refDate, month, day)
            runCatching { LocalDate.of(year, month, day) }.getOrNull()?.let { date ->
                return date.atStartOfDay(zone).toInstant().toEpochMilli()
            }
        }

        // Format: 18-12-2026 or 18/12/26
        DATE_NUMERIC_REGEX.find(body)?.let { m ->
            val day = m.groupValues[1].toIntOrNull() ?: return@let
            val monthNum = m.groupValues[2].toIntOrNull() ?: return@let
            val yearRaw = m.groupValues[3].toIntOrNull() ?: return@let
            val year = if (yearRaw < 100) 2000 + yearRaw else yearRaw
            runCatching { LocalDate.of(year, monthNum, day) }.getOrNull()?.let { date ->
                return date.atStartOfDay(zone).toInstant().toEpochMilli()
            }
        }

        return null
    }

    private fun inferYear(refDate: LocalDate, month: Month, day: Int): Int {
        val candidate = runCatching { LocalDate.of(refDate.year, month, day) }.getOrNull()
            ?: return refDate.year
        return if (candidate.isBefore(refDate.minusDays(30))) refDate.year + 1 else refDate.year
    }

    private fun parseMonth(token: String): Month? = when (token.lowercase(Locale.ROOT).take(3)) {
        "jan" -> Month.JANUARY
        "feb" -> Month.FEBRUARY
        "mar" -> Month.MARCH
        "apr" -> Month.APRIL
        "may" -> Month.MAY
        "jun" -> Month.JUNE
        "jul" -> Month.JULY
        "aug" -> Month.AUGUST
        "sep" -> Month.SEPTEMBER
        "oct" -> Month.OCTOBER
        "nov" -> Month.NOVEMBER
        "dec" -> Month.DECEMBER
        else -> null
    }

    private fun resolveUtilityProvider(body: String, entityCode: String?, sender: String): String {
        val upper = body.uppercase(Locale.ROOT)
        return when {
            upper.contains("BESCOM") || entityCode?.contains("BESCOM", true) == true -> "BESCOM"
            upper.contains("TATA POWER") -> "Tata Power"
            upper.contains("ADANI") -> "Adani Electricity"
            upper.contains("BSES") -> "BSES"
            upper.contains("AIRTEL") || entityCode?.contains("AIRTEL", true) == true -> "Airtel"
            upper.contains("JIOFIBER") || upper.contains("JIO") -> "Jio"
            upper.contains("ACT FIBERNET") -> "ACT Fibernet"
            upper.contains("INDANE") || upper.contains("IGL") -> "Gas Utility"
            else -> entityCode ?: sender
        }
    }

    private fun resolveAirlineProvider(body: String, entityCode: String?, sender: String): String {
        val upper = body.uppercase(Locale.ROOT)
        return when {
            upper.contains("INDIGO") || upper.contains("6E") -> "IndiGo"
            upper.contains("AIR INDIA") || upper.contains("AI ") -> "Air India"
            upper.contains("VISTARA") -> "Vistara"
            upper.contains("AKASA") -> "Akasa Air"
            upper.contains("SPICEJET") -> "SpiceJet"
            else -> entityCode ?: sender
        }
    }

    private fun resolveDeliveryProvider(body: String, entityCode: String?, sender: String): String {
        val upper = body.uppercase(Locale.ROOT)
        return when {
            upper.contains("AMAZON") || entityCode?.contains("AMAZON", true) == true -> "Amazon"
            upper.contains("FLIPKART") || upper.contains("EKART") -> "Flipkart"
            upper.contains("BLUEDART") -> "BlueDart"
            upper.contains("DELHIVERY") -> "Delhivery"
            upper.contains("DTDC") -> "DTDC"
            else -> entityCode ?: sender
        }
    }

    companion object {
        const val AUTO_CREATE_THRESHOLD: Float = 0.80f
        private const val ONE_DAY_MS: Long = 24L * 60L * 60L * 1_000L

        private val AUTOPAY_PREDEBIT_REGEX = Regex(
            """\b(?:will\s+be\s+debited|pre[\s-]?debit\s+notice|auto[\s-]?pay|e[\s-]?mandate)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val TRAIN_PNR_REGEX = Regex("""\bPNR\s*[:#-]?\s*(\d{10})\b""", RegexOption.IGNORE_CASE)
        private val TRAIN_KEYWORD_REGEX = Regex("""\b(?:irctc|rajdhani|shatabdi|vande\s+bharat|express|exp\b|coach|berth|train\s*no)\b""", RegexOption.IGNORE_CASE)
        private val TRAIN_NUMBER_NAME_REGEX = Regex("""\b\d{5}\s+[A-Za-z][A-Za-z\s]{2,24}(?:Exp|Express|Mail|SF|Superfast|Rajdhani|Shatabdi)?\b""", RegexOption.IGNORE_CASE)
        private val COACH_SEAT_REGEX = Regex("""\b(?:[ABMSH]\d|SL|3A|2A|1A|CC|EC)\s*[-/,]?\s*\d{1,3}(?:\s*(?:LB|MB|UB|SL|SU))?\b""")

        private val FLIGHT_KEYWORD_REGEX = Regex("""\b(?:flight|boarding|web\s*check[\s-]?in|indigo|air\s*india|vistara|akasa|spicejet|departure|pnr)\b""", RegexOption.IGNORE_CASE)
        private val FLIGHT_CODE_REGEX = Regex("""\b((?:6E|AI|UK|QP|SG|IX)[\s-]?\d{2,4})\b""", RegexOption.IGNORE_CASE)
        private val FLIGHT_ROUTE_REGEX = Regex("""\b([A-Z]{3})\s*(?:to|-|->|→)\s*([A-Z]{3})\b""")
        private val FLIGHT_PNR_REGEX = Regex("""\b(?:PNR|Booking\s*Ref)\s*[:#-]?\s*([A-Z0-9]{6})\b""", RegexOption.IGNORE_CASE)

        private val BILL_TYPE_REGEX = Regex(
            """\b(?:electricity|power|water|piped\s+gas|gas|broadband|fiber|postpaid|mobile|dth|credit\s+card|loan\s+emi|emi|insurance\s+premium|utility)\s*(?:bill)?\b""",
            RegexOption.IGNORE_CASE,
        )
        private val BILL_DUE_SIGNAL_REGEX = Regex(
            """\b(?:due\s+(?:on|by|date|soon)|pay\s+before|last\s+date|bill\s+generated|bill\s+amount|statement\s+generated|payable\s+by)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val DELIVERY_REGEX = Regex(
            """\b(?:out\s+for\s+delivery|arriving\s+(?:today|tomorrow|by)|will\s+be\s+delivered|shipment|package|courier|awb)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DELIVERY_STRONG_REGEX = Regex(
            """\b(?:out\s+for\s+delivery|arriving\s+(?:today|tomorrow)|delivery\s+executive|awb)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val AWB_TRACKING_REGEX = Regex("""\b(?:AWB|Tracking\s*(?:ID|No\.?))\s*[:#-]?\s*([A-Z0-9]{6,18})\b""", RegexOption.IGNORE_CASE)

        private val APPOINTMENT_REGEX = Regex(
            """\b(?:appointment|consultation|clinic|hospital|diagnostic|lab\s+test|checkup|check-up|dr\.?\s+[a-z]+)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DOCTOR_CLINIC_REGEX = Regex(
            """\b(?:Dr\.?\s+[A-Z][a-z]+(?:\s+[A-Z][a-z]+)?|[A-Z][a-z]+\s+(?:Hospital|Clinic|Diagnostics|Labs))\b""",
        )

        private val AMOUNT_REGEX = Regex(
            """(?:rs\.?|inr|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""",
            RegexOption.IGNORE_CASE,
        )
        private val MASKED_LAST4_REGEX = Regex(
            """(?:a/c|card|acct)\s*(?:no\.?\s*)?(?:xx+|x+|\*+)?\s*(\d{4})\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DATE_DMY_WORD_REGEX = Regex(
            """\b(\d{1,2})\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*(?:[,\s]+(\d{2,4}))?\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DATE_NUMERIC_REGEX = Regex("""\b(\d{1,2})[-/](\d{1,2})[-/](\d{2,4})\b""")
        private val TIME_REGEX = Regex("""\b\d{1,2}:\d{2}\s*(?:AM|PM|am|pm)\b|\b\d{1,2}\s*(?:AM|PM|am|pm)\b""")
    }
}
