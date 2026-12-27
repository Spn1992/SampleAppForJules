package com.mysmsapp.privatesms.intelligence.extractors

import java.time.Instant
import java.util.Locale

internal object TravelAndEventSmartCardRules {
    fun extractTravelAndEntertainment(ctx: ExtractionContext): ExtractedSmartCard? {
        if (isCancelledBookingNotice(ctx.lower)) return null
        return extractTrain(ctx)
            ?: extractFlight(ctx)
            ?: extractBus(ctx)
            ?: extractHotel(ctx)
            ?: extractMovie(ctx)
    }

    fun extractAppointmentAndDelivery(ctx: ExtractionContext): ExtractedSmartCard? =
        extractAppointment(ctx)
            ?: extractPackageDelivery(ctx)

    private fun isCancelledBookingNotice(lower: String): Boolean {
        if (!lower.contains("cancel")) return false
        val sanitized = CANCELLATION_DISCLAIMER_REGEX.replace(lower, " ")
        return CANCELLED_BOOKING_PHRASES.any { sanitized.contains(it) } ||
            CANCELLED_BOOKING_REGEXES.any { it.containsMatchIn(sanitized) }
    }

    private fun extractTrain(ctx: ExtractionContext): ExtractedSmartCard? {
        val hasDirectRailCue = ctx.entityCode.contains("IRCTC") || TRAIN_KEYWORD_REGEX.containsMatchIn(ctx.lower)
        val hasExpressCue = !hasDirectRailCue && EXPRESS_KEYWORD_REGEX.containsMatchIn(ctx.lower)
        if (!hasDirectRailCue && !hasExpressCue) return null

        val pnr = ReferenceCodeExtractor.extractTenDigitPnr(ctx.body)
        val trainNumber = TRAIN_NUMBER_REGEX.find(ctx.body)?.groupValues?.get(1)
        val coach =
            COACH_REGEX
                .find(ctx.body)
                ?.groupValues
                ?.get(1)
                ?.uppercase(Locale.ROOT)
        if (hasExpressCue && !hasCorroboratingRailSignal(ctx.lower, pnr, trainNumber, coach, TRAIN_CORROBORATING_SIGNAL_REGEX)) {
            return null
        }

        val eventMillis =
            SmartCardParsingSupport.parseEventEpochMillis(ctx.body, ctx.anchorMillis, 8, 0, ctx.zoneId) ?: return null
        val trainName = extractTrainName(ctx.body, TRAIN_NAME_REGEX, WHITESPACE_REGEX, NON_RAIL_EXPRESS_BRANDS)
        val seat =
            SEAT_REGEX
                .find(ctx.body)
                ?.groupValues
                ?.get(1)
                ?.uppercase(Locale.ROOT)
        val route = SmartCardParsingSupport.ROUTE_TO_REGEX.find(ctx.body)?.let { "${it.groupValues[1]} to ${it.groupValues[2]}" }

        val hasStrongTrainSignal = trainNumber != null || coach != null || ctx.lower.contains("irctc")
        val confidence = if (pnr != null && hasStrongTrainSignal) ExtractionConfidence.HIGH else ExtractionConfidence.MEDIUM
        return SmartCardParsingSupport.buildCard(
            ctx,
            SmartCardSpec(
                ruleId = "in_train_irctc_v1",
                category = SmartCardCategory.TRAIN,
                confidence = confidence,
                title = formatTrainTitle(trainName, trainNumber, route),
                providerName = "IRCTC",
                eventEpochMillis = eventMillis,
                referenceCode = formatTrainReference(pnr, coach, seat),
            ),
        )
    }

    private fun extractFlight(ctx: ExtractionContext): ExtractedSmartCard? {
        val hasFlightKeyword = ctx.lower.contains("flight") || ctx.lower.contains("boarding")
        val flightCode =
            FLIGHT_CODE_REGEX
                .find(ctx.body)
                ?.value
                ?.uppercase(Locale.ROOT)
                ?.replace(" ", "-")
        if (!hasFlightKeyword && flightCode == null) return null
        val airline = SmartCardParsingSupport.matchProvider(AIRLINE_MATCHERS, ctx.lower, ctx.entityCode)
        if (airline == null && flightCode == null) return null

        val eventMillis =
            SmartCardParsingSupport.parseEventEpochMillis(ctx.body, ctx.anchorMillis, 7, 30, ctx.zoneId) ?: return null
        val route =
            AIRPORT_ROUTE_REGEX.find(ctx.body)?.let {
                "${it.groupValues[1].uppercase(Locale.ROOT)} to ${it.groupValues[2].uppercase(Locale.ROOT)}"
            }
        val pnr = ReferenceCodeExtractor.extractAlphanumericPnr(ctx.body)
        val provider = airline ?: "Airline"
        val title = listOfNotNull(listOfNotNull(provider, flightCode).joinToString(" "), route).joinToString(" · ")
        val ref = listOfNotNull(pnr?.let { "PNR $it" }, flightCode?.let { "Flight $it" }).joinToString(" · ").ifBlank { null }
        val confirmed = pnr != null || FLIGHT_CONFIRM_WORDS.any { ctx.lower.contains(it) }
        val confidence = if (flightCode != null && confirmed) ExtractionConfidence.HIGH else ExtractionConfidence.MEDIUM
        return SmartCardParsingSupport.buildCard(
            ctx,
            SmartCardSpec(
                ruleId = "in_flight_v1",
                category = SmartCardCategory.FLIGHT,
                confidence = confidence,
                title = title,
                providerName = provider,
                eventEpochMillis = eventMillis,
                referenceCode = ref,
            ),
        )
    }

    private fun extractBus(ctx: ExtractionContext): ExtractedSmartCard? {
        val hasBusKeyword = BUS_KEYWORDS.any { ctx.lower.contains(it) }
        val provider =
            if (hasBusKeyword) {
                null
            } else {
                SmartCardParsingSupport.matchProvider(BUS_MATCHERS, ctx.lower, ctx.entityCode)
                    ?: return null
            }

        val eventMillis =
            SmartCardParsingSupport.parseEventEpochMillis(ctx.body, ctx.anchorMillis, 8, 0, ctx.zoneId) ?: return null
        val ref =
            SmartCardParsingSupport.BOOKING_REF_REGEX
                .find(ctx.body)
                ?.groupValues
                ?.get(1)
                ?.uppercase(Locale.ROOT)
        val route = SmartCardParsingSupport.ROUTE_TO_REGEX.find(ctx.body)?.let { "${it.groupValues[1]} to ${it.groupValues[2]}" }
        val resolvedProvider =
            provider
                ?: SmartCardParsingSupport.matchProvider(BUS_MATCHERS, ctx.lower, ctx.entityCode)
                ?: "Bus Operator"
        val title = route?.let { "$resolvedProvider Bus · $it" } ?: "$resolvedProvider Bus Trip"
        val confidence =
            if (ref != null || ctx.lower.contains("confirmed") || ctx.lower.contains("ticket")) {
                ExtractionConfidence.HIGH
            } else {
                ExtractionConfidence.MEDIUM
            }
        return SmartCardParsingSupport.buildCard(
            ctx,
            SmartCardSpec(
                ruleId = "in_bus_v1",
                category = SmartCardCategory.BUS,
                confidence = confidence,
                title = title,
                providerName = resolvedProvider,
                eventEpochMillis = eventMillis,
                referenceCode = ref?.let { "Ticket $it" },
            ),
        )
    }

    private fun extractHotel(ctx: ExtractionContext): ExtractedSmartCard? {
        if (HOTEL_KEYWORDS.none { ctx.lower.contains(it) }) return null
        val eventMillis =
            SmartCardParsingSupport.parseEventEpochMillis(ctx.body, ctx.anchorMillis, 12, 0, ctx.zoneId) ?: return null
        val provider =
            SmartCardParsingSupport.matchProvider(HOTEL_MATCHERS, ctx.lower, ctx.entityCode)
                ?: ctx.entityCode.ifBlank { "Hotel" }
        val ref =
            SmartCardParsingSupport.BOOKING_REF_REGEX
                .find(ctx.body)
                ?.groupValues
                ?.get(1)
                ?.uppercase(Locale.ROOT)
        val confidence = if (ref != null || ctx.lower.contains("confirmed")) ExtractionConfidence.HIGH else ExtractionConfidence.MEDIUM
        return SmartCardParsingSupport.buildCard(
            ctx,
            SmartCardSpec(
                ruleId = "in_hotel_v1",
                category = SmartCardCategory.HOTEL,
                confidence = confidence,
                title = "$provider Hotel Check-in",
                providerName = provider,
                eventEpochMillis = eventMillis,
                referenceCode = ref?.let { "Booking $it" },
            ),
        )
    }

    private fun extractMovie(ctx: ExtractionContext): ExtractedSmartCard? {
        val hasMovieSignal = MOVIE_SIGNALS.any { ctx.lower.contains(it) }
        val hasTicketSignal = hasMovieSignal || ctx.lower.contains("ticket") || ctx.lower.contains("seat")
        if (!hasTicketSignal) return null
        val provider = SmartCardParsingSupport.matchProvider(MOVIE_MATCHERS, ctx.lower, ctx.entityCode)
        if (provider == null && !hasMovieSignal) return null

        val eventMillis =
            SmartCardParsingSupport.parseEventEpochMillis(ctx.body, ctx.anchorMillis, 18, 0, ctx.zoneId) ?: return null
        val ref =
            SmartCardParsingSupport.BOOKING_REF_REGEX
                .find(ctx.body)
                ?.groupValues
                ?.get(1)
                ?.uppercase(Locale.ROOT)
        val seat =
            MOVIE_SEAT_REGEX
                .find(ctx.body)
                ?.groupValues
                ?.get(1)
                ?.trim()
        val resolvedProvider = provider ?: "Cinema"
        val refText = listOfNotNull(ref?.let { "Booking $it" }, seat?.let { "Seats $it" }).joinToString(" · ").ifBlank { null }
        val confidence = if (ref != null || seat != null) ExtractionConfidence.HIGH else ExtractionConfidence.MEDIUM
        return SmartCardParsingSupport.buildCard(
            ctx,
            SmartCardSpec(
                ruleId = "in_movie_v1",
                category = SmartCardCategory.MOVIE,
                confidence = confidence,
                title = "$resolvedProvider Movie Tickets",
                providerName = resolvedProvider,
                eventEpochMillis = eventMillis,
                referenceCode = refText,
            ),
        )
    }

    private fun extractAppointment(ctx: ExtractionContext): ExtractedSmartCard? {
        if (isCancelledBookingNotice(ctx.lower)) return null
        if (APPOINTMENT_KEYWORDS.none { ctx.lower.contains(it) }) return null
        val eventMillis =
            SmartCardParsingSupport.parseEventEpochMillis(ctx.body, ctx.anchorMillis, 10, 0, ctx.zoneId) ?: return null
        val provider =
            SmartCardParsingSupport.matchProvider(APPOINTMENT_MATCHERS, ctx.lower, ctx.entityCode)
                ?: ctx.entityCode.ifBlank { "Clinic" }
        val ref =
            SmartCardParsingSupport.BOOKING_REF_REGEX
                .find(ctx.body)
                ?.groupValues
                ?.get(1)
                ?.uppercase(Locale.ROOT)
        val confirmed = ctx.lower.contains("confirmed") || ctx.lower.contains("scheduled") || ref != null
        val confidence = if (confirmed) ExtractionConfidence.HIGH else ExtractionConfidence.MEDIUM
        return SmartCardParsingSupport.buildCard(
            ctx,
            SmartCardSpec(
                ruleId = "in_appointment_v1",
                category = SmartCardCategory.APPOINTMENT,
                confidence = confidence,
                title = "$provider Appointment",
                providerName = provider,
                eventEpochMillis = eventMillis,
                referenceCode = ref?.let { "ID $it" },
            ),
        )
    }

    private fun extractPackageDelivery(ctx: ExtractionContext): ExtractedSmartCard? {
        if (DELIVERY_KEYWORDS.none { ctx.lower.contains(it) }) return null
        if (DeliveryReminderReconciler.isDeliveredConfirmationBody(ctx.lower)) return null
        val fallbackDayStart =
            Instant
                .ofEpochMilli(ctx.anchorMillis)
                .atZone(ctx.zoneId)
                .toLocalDate()
                .atTime(10, 0)
                .atZone(ctx.zoneId)
                .toInstant()
                .toEpochMilli()
        val eventMillis =
            SmartCardParsingSupport.parseEventEpochMillis(ctx.body, ctx.anchorMillis, 10, 0, ctx.zoneId)
                ?: fallbackDayStart
        val provider =
            SmartCardParsingSupport.matchProvider(DELIVERY_MATCHERS, ctx.lower, ctx.entityCode)
                ?: ctx.entityCode.ifBlank { "Courier" }
        val tracking = extractDeliveryTrackingRef(ctx.body)
        val shipmentGroupingKey = buildShipmentGroupingKey(providerName = provider, trackingRef = tracking)
        val confidence =
            if (ctx.lower.contains("out for delivery") || tracking != null) {
                ExtractionConfidence.HIGH
            } else {
                ExtractionConfidence.MEDIUM
            }
        return SmartCardParsingSupport.buildCard(
            ctx,
            SmartCardSpec(
                ruleId = "in_package_delivery_v1",
                category = SmartCardCategory.PACKAGE_DELIVERY,
                confidence = confidence,
                title = formatPackageDeliveryTitle(provider, ctx.lower),
                providerName = provider,
                eventEpochMillis = eventMillis,
                referenceCode = tracking?.let { "Track $it" },
                shipmentGroupingKey = shipmentGroupingKey,
            ),
        )
    }

    private val TRAIN_KEYWORD_REGEX =
        Regex("\\b(irctc|train\\s*no|train\\s*\\d{5}|shatabdi|rajdhani|vande\\s+bharat|duronto)\\b")
    private val EXPRESS_KEYWORD_REGEX = Regex("\\bexpress\\b")
    private val TRAIN_CORROBORATING_SIGNAL_REGEX = Regex("\\b(?:berth|doj)\\b")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val NON_RAIL_EXPRESS_BRANDS =
        setOf(
            "american express",
            "air india express",
            "blue dart express",
            "dtdc express",
            "dhl express",
            "fedex express",
            "delhivery express",
        )
    private val TRAIN_NUMBER_REGEX = Regex("(?i)\\b(?:train(?:\\s*(?:no|number|#|:|-))?|trn\\s*[:\\-]?)\\s*(\\d{5})\\b")
    private val TRAIN_NAME_REGEX =
        Regex("(?i)\\b([A-Z][a-z]+(?:\\s+[A-Z][a-z]+)?\\s+(?:Express|Shatabdi|Rajdhani|Duronto|Superfast|Mail))\\b")
    private val COACH_REGEX = Regex("(?i)\\bcoach\\s*[:\\-]?\\s*([A-Z]\\d{1,2}|S\\d{1,2}|B\\d{1,2}|A\\d{1,2}|CC|EC)\\b")
    private val SEAT_REGEX = Regex("(?i)\\b(?:seat|berth)\\s*[:\\-]?\\s*(\\d{1,3}[A-Z]?)\\b")
    private val FLIGHT_CODE_REGEX = Regex("\\b((?:6E|AI|UK|SG|QP|IX)[-\\s]?\\d{2,4})\\b")
    private val AIRPORT_ROUTE_REGEX = Regex("\\b([A-Z]{3})\\s*(?:to|-)\\s*([A-Z]{3})\\b")
    private val MOVIE_SEAT_REGEX = Regex("(?i)\\bseats?\\s*[:\\-]?\\s*([A-Z]\\d{1,2}(?:\\s*,\\s*[A-Z]\\d{1,2})*)\\b")

    private val FLIGHT_CONFIRM_WORDS = listOf("confirmed", "e-ticket", "boarding pass")
    private val BUS_KEYWORDS = listOf("bus ticket", "bus booking", "boarding point")
    private val HOTEL_KEYWORDS = listOf("check-in", "check in", "hotel booking", "stay at")
    private val MOVIE_SIGNALS = listOf("movie", "showtime", "audi ", "screen ", "tickets booked")
    private val APPOINTMENT_KEYWORDS = listOf("appointment", "consultation", "lab test", "sample collection")
    private val DELIVERY_KEYWORDS =
        listOf("out for delivery", "arriving today", "arriving tomorrow", "arriving on", "expected delivery", "will be delivered")

    private const val BOOKING_NOUN_PATTERN =
        "train|flight|bus|hotel|stay|room|movie|show|showtime|tickets?|bookings?|reservations?|" +
            "pnr|trip|journey|itinerary|appointments?|consultations?|slot|lab\\s+test|sample\\s+collection"
    private val CANCELLATION_DISCLAIMER_REGEX =
        Regex(
            "\\b(?:(?:please|kindly)\\s+)?(?:ignore|disregard)\\s+(?:this\\s+(?:sms|message|reminder|alert)\\s+)?if\\b[^,.!?;\\n]*|" +
                "\\b(?:if|unless|in\\s+case)\\b[^,.!?;\\n]{0,40}\\bcancell?(?:ed|ation)?\\b[^,.!?;\\n]*|" +
                "\\b(?:free|zero|no|complimentary|easy|instant|flexible)\\s+cancell?ation\\b[^,.!?;\\n]*|" +
                "\\bcancell?ation\\s+(?:charges?|fees?|policy|policies|rules?|terms?|" +
                "window|protection|plan|cover|allowed)\\b[^,.!?;\\n]*|" +
                "\\b(?:to\\s+cancel|for\\s+cancell?ations?|you\\s+can\\s+cancel|" +
                "(?:can|cannot|can't|can\\s+not|may)\\s+be\\s+cancell?ed)\\b[^,.!?;\\n]*|" +
                "\\bcancel\\s+(?:or\\s+(?:modify|reschedule)|anytime|online|via|at|before|up\\s*to)\\b[^,.!?;\\n]*",
        )
    private val CANCELLED_BOOKING_PHRASES =
        listOf(
            "cancellation confirmed",
            "cancelation confirmed",
            "cancellation successful",
            "cancelation successful",
            "cancellation processed",
            "cancelation processed",
            "cancellation completed",
            "cancelation completed",
            "successfully cancelled",
            "successfully canceled",
            "cancelled successfully",
            "canceled successfully",
            "stands cancelled",
            "stands canceled",
        )
    private val CANCELLED_BOOKING_REGEXES =
        listOf(
            Regex(
                "\\b(?:$BOOKING_NOUN_PATTERN)\\b[^.!?;\\n]{0,80}" +
                    "(?<!\\bnot\\s)(?<!\\bbe\\s)(?<!\\bnot\\sbeen\\s)(?<!\\bnever\\s)\\bcancell?ed\\b",
            ),
            Regex(
                "(?<!\\bnot\\s)(?<!\\bbe\\s)(?<!\\bnot\\sbeen\\s)(?<!\\bnever\\s)\\bcancell?ed\\b" +
                    "[^.!?;\\n]{0,40}\\b(?:$BOOKING_NOUN_PATTERN)\\b",
            ),
            Regex("\\bcancell?ation\\s+(?:of|for)\\b[^.!?;\\n]{0,40}\\b(?:$BOOKING_NOUN_PATTERN)\\b"),
            Regex("\\bstatus\\s*[:\\-]\\s*cancell?ed\\b"),
        )

    private val AIRLINE_MATCHERS =
        listOf(
            ProviderMatcher(listOf("indigo", "6e-", "6e "), listOf("INDIGO"), value = "IndiGo"),
            ProviderMatcher(listOf("air india express", "ix-"), value = "Air India Express"),
            ProviderMatcher(listOf("air india", "ai-"), listOf("AIRIND"), value = "Air India"),
            ProviderMatcher(listOf("vistara", "uk-"), listOf("VISTAR"), value = "Vistara"),
            ProviderMatcher(listOf("spicejet", "sg-"), listOf("SPICEJ"), value = "SpiceJet"),
            ProviderMatcher(listOf("akasa", "qp-"), listOf("AKASA"), value = "Akasa Air"),
        )

    private val BUS_MATCHERS =
        listOf(
            ProviderMatcher(listOf("redbus"), listOf("REDBUS"), value = "redBus"),
            ProviderMatcher(listOf("abhibus"), listOf("ABHIBS"), value = "AbhiBus"),
            ProviderMatcher(listOf("ksrtc"), listOf("KSRTC"), value = "KSRTC"),
            ProviderMatcher(listOf("msrtc"), listOf("MSRTC"), value = "MSRTC"),
            ProviderMatcher(listOf("vrl"), value = "VRL Travels"),
            ProviderMatcher(listOf("intrcity"), value = "IntrCity"),
        )

    private val HOTEL_MATCHERS =
        listOf(
            ProviderMatcher(listOf("makemytrip"), listOf("MMT"), value = "MakeMyTrip"),
            ProviderMatcher(listOf("goibibo"), listOf("GOIBIB"), value = "Goibibo"),
            ProviderMatcher(listOf("oyo"), listOf("OYO"), value = "OYO"),
            ProviderMatcher(listOf("agoda"), value = "Agoda"),
            ProviderMatcher(listOf("booking.com"), value = "Booking.com"),
        )

    private val MOVIE_MATCHERS =
        listOf(
            ProviderMatcher(listOf("bookmyshow"), listOf("BMSHOW"), value = "BookMyShow"),
            ProviderMatcher(listOf("pvr", "inox"), listOf("PVR"), value = "PVR INOX"),
            ProviderMatcher(listOf("cinepolis"), value = "Cinepolis"),
            ProviderMatcher(listOf("district"), value = "District"),
        )

    private val APPOINTMENT_MATCHERS =
        listOf(
            ProviderMatcher(listOf("apollo"), listOf("APOLLO"), value = "Apollo"),
            ProviderMatcher(listOf("manipal"), value = "Manipal Hospital"),
            ProviderMatcher(listOf("practo"), listOf("PRACTO"), value = "Practo"),
            ProviderMatcher(listOf("1mg", "tata 1mg"), value = "Tata 1mg"),
            ProviderMatcher(listOf("lal pathlabs"), value = "Dr Lal PathLabs"),
            ProviderMatcher(listOf("fortis"), value = "Fortis"),
        )

    internal val DELIVERY_MATCHERS =
        listOf(
            ProviderMatcher(listOf("amazon"), listOf("AMAZON"), value = "Amazon"),
            ProviderMatcher(listOf("flipkart"), listOf("FLPKRT"), value = "Flipkart"),
            ProviderMatcher(listOf("myntra"), listOf("MYNTRA"), value = "Myntra"),
            ProviderMatcher(listOf("blue dart", "bluedart"), listOf("BLUDRT"), value = "Blue Dart"),
            ProviderMatcher(listOf("delhivery"), listOf("DLHVRY"), value = "Delhivery"),
            ProviderMatcher(listOf("dtdc"), value = "DTDC"),
            ProviderMatcher(listOf("ekart"), value = "Ekart"),
        )
}

private val SHIPMENT_PROVIDER_NON_ALPHANUM_REGEX = Regex("[^a-z0-9]")
private val SHIPMENT_TRACKING_NON_ALPHANUM_REGEX = Regex("[^A-Z0-9]")
private val STANDALONE_AWB_TOKEN_REGEX = Regex("(?i)\\b(AWB-?[A-Z0-9]{5,18})\\b")
private val GENERIC_COURIER_KEYS = setOf("courier", "delivery", "parcel", "package", "shipment", "unknown")

internal fun extractDeliveryTrackingRef(body: String): String? {
    ReferenceCodeExtractor.extractTrackingRef(body)?.let { return it }
    val match = STANDALONE_AWB_TOKEN_REGEX.find(body)?.groupValues?.getOrNull(1) ?: return null
    val trimmed = match.trim('-').uppercase(Locale.ROOT)
    return trimmed.takeIf { it.length in 6..22 && it.any { ch -> ch in '0'..'9' } }
}

internal fun normalizeDeliveryProviderKey(
    raw: String?,
    allowGeneric: Boolean = false,
): String? {
    if (raw.isNullOrBlank()) return null
    val normalized = SHIPMENT_PROVIDER_NON_ALPHANUM_REGEX.replace(raw.trim().lowercase(Locale.ROOT), "")
    if (normalized.isEmpty()) return null
    if (!allowGeneric && normalized in GENERIC_COURIER_KEYS) return null
    return normalized
}

internal fun normalizeDeliveryTrackingRef(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val stripped =
        raw
            .trim()
            .removePrefix("Track ")
            .removePrefix("track ")
            .trim()
    val normalized = SHIPMENT_TRACKING_NON_ALPHANUM_REGEX.replace(stripped.uppercase(Locale.ROOT), "")
    return normalized.takeIf { it.length >= 6 && it.any { ch -> ch in '0'..'9' } }
}

internal fun buildShipmentGroupingKey(
    providerName: String?,
    trackingRef: String?,
): String? {
    val normalizedTracking = normalizeDeliveryTrackingRef(trackingRef) ?: return null
    val normalizedProvider = normalizeDeliveryProviderKey(providerName, allowGeneric = true) ?: "courier"
    return "$normalizedProvider:$normalizedTracking"
}

private fun formatPackageDeliveryTitle(
    provider: String,
    lower: String,
): String =
    when {
        lower.contains("out for delivery") -> "$provider Package Delivery · Out for delivery"
        lower.contains("arriving today") -> "$provider Package Delivery · Arriving today"
        lower.contains("arriving tomorrow") -> "$provider Package Delivery · Arriving tomorrow"
        else -> "$provider Package Delivery"
    }

private fun hasCorroboratingRailSignal(
    lower: String,
    pnr: String?,
    trainNumber: String?,
    coach: String?,
    railSignalRegex: Regex,
): Boolean {
    if (pnr != null || trainNumber != null || coach != null) return true
    return railSignalRegex.containsMatchIn(lower)
}

private fun extractTrainName(
    body: String,
    trainNameRegex: Regex,
    whitespaceRegex: Regex,
    excludedBrands: Set<String>,
): String? =
    trainNameRegex
        .findAll(body)
        .map { it.value.trim() }
        .firstOrNull { candidate ->
            val normalized = whitespaceRegex.replace(candidate.lowercase(Locale.ROOT), " ")
            excludedBrands.none { brand -> normalized == brand || normalized.endsWith(" $brand") }
        }

private fun formatTrainTitle(
    trainName: String?,
    trainNumber: String?,
    route: String?,
): String {
    val base =
        when {
            trainName != null && trainNumber != null -> "$trainName $trainNumber"
            trainName != null -> trainName
            trainNumber != null -> "Train $trainNumber"
            else -> "IRCTC Train Journey"
        }
    return if (route != null) "$base · $route" else base
}

private fun formatTrainReference(
    pnr: String?,
    coach: String?,
    seat: String?,
): String? {
    val seatPart =
        when {
            coach != null && seat != null -> "Coach $coach Seat $seat"
            coach != null -> "Coach $coach"
            seat != null -> "Seat $seat"
            else -> null
        }
    return listOfNotNull(pnr?.let { "PNR $it" }, seatPart).joinToString(" · ").ifBlank { null }
}
