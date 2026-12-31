package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.util.Locale

/**
 * Snapshot of an open package delivery reminder evaluated during delivery confirmation reconciliation.
 */
data class OpenDeliveryReminderCandidate(
    val reminderId: String,
    val reminderType: ReminderType = ReminderType.DELIVERY,
    val status: ReminderStatus,
    val title: String,
    val providerName: String? = null,
    val referenceCode: String? = null,
    val eventEpochMillis: Long,
    val deliverySmsTimestampEpochMillis: Long,
    val userModifiedAtEpochMillis: Long? = null,
    val isVaultOrTrashOwned: Boolean = false,
)

/**
 * Incoming SMS record evaluated for package delivery completion signals.
 */
data class DeliverySmsCandidate(
    val smsId: String,
    val sender: String,
    val body: String,
    val timestampEpochMillis: Long,
    val parsedHeader: TraiHeaderInfo? = null,
    val isPhishingFlagged: Boolean = false,
)

enum class DeliveryReconciliationMatchReason {
    TRACKING_REFERENCE,
    SINGLE_OPEN_COURIER_FALLBACK,
}

data class DeliveryReminderReconciliationMatch(
    val reminderId: String,
    val matchReason: DeliveryReconciliationMatchReason,
)

/**
 * Normalized delivery confirmation extracted from an incoming SMS candidate for reuse during reconciliation.
 */
data class ParsedDeliveryConfirmation(
    val smsId: String,
    val timestampEpochMillis: Long,
    val normalizedProvider: String?,
    val normalizedTrackingRef: String?,
)

/**
 * Deterministic, strictly offline package delivery reminder reconciler matching open
 * [ReminderType.DELIVERY] reminders (`ACTIVE` and `SUGGESTED`) against incoming delivered
 * confirmation SMS messages.
 *
 * Guardrails:
 * - Excludes `VAULT_OWNED` and `TRASH_OWNED` candidates.
 * - Skips TRAI `-P` promotional headers, `140` telemarketers, personal numbers, and phishing SMS.
 * - Rejects pre-delivery (`out for delivery`, `will be delivered`) and failed/undelivered notices.
 * - Enforces bounded time window: delivered SMS timestamp >= open delivery SMS timestamp and
 *   within `[eventEpochMillis - preEventWindowMillis, eventEpochMillis + postEventGraceWindowMillis]`.
 * - Priority 1: matches by normalized tracking/order reference (rejecting cross-courier mismatches
 *   and ambiguous ties). Never falls back to a different tracked order when the delivered SMS
 *   carries an explicit non-matching tracking reference.
 * - Priority 2: single-open-courier fallback when strictly one open reminder exists for the
 *   normalized courier provider within the bounded time window.
 * - Honors manual user overrides by refusing to match any reminder whose `userModifiedAtEpochMillis`
 *   is newer than the delivered SMS timestamp.
 */
open class DeliveryReminderReconciler(
    private val preEventWindowMillis: Long = DEFAULT_PRE_EVENT_WINDOW_MILLIS,
    private val postEventGraceWindowMillis: Long = DEFAULT_POST_EVENT_GRACE_WINDOW_MILLIS,
) {
    /**
     * Lightweight pre-check to skip Room queries when a batch contains no delivered confirmation SMS.
     */
    open fun hasPotentialDeliveryConfirmation(messages: List<DeliverySmsCandidate>): Boolean =
        messages.any { parseDeliveredConfirmation(it) != null }

    /**
     * Parses all eligible delivery confirmations from [messages] in a single pass for reuse in [reconcileParsed].
     */
    open fun parseDeliveredConfirmations(messages: List<DeliverySmsCandidate>): List<ParsedDeliveryConfirmation> {
        if (messages.isEmpty()) return emptyList()
        return messages.mapNotNull(::parseDeliveredConfirmation)
    }

    open fun reconcile(
        openReminders: List<OpenDeliveryReminderCandidate>,
        messages: List<DeliverySmsCandidate>,
    ): List<DeliveryReminderReconciliationMatch> {
        if (openReminders.isEmpty() || messages.isEmpty()) return emptyList()
        if (openReminders.none(::isEligibleOpenDeliveryReminder)) return emptyList()

        val confirmations = parseDeliveredConfirmations(messages)
        if (confirmations.isEmpty()) return emptyList()

        return reconcileParsed(openReminders = openReminders, confirmations = confirmations)
    }

    open fun reconcileParsed(
        openReminders: List<OpenDeliveryReminderCandidate>,
        confirmations: List<ParsedDeliveryConfirmation>,
    ): List<DeliveryReminderReconciliationMatch> {
        if (openReminders.isEmpty() || confirmations.isEmpty()) return emptyList()

        val reminderIndex = prepareEligibleReminderIndex(openReminders) ?: return emptyList()

        val sortedConfirmations =
            confirmations.sortedWith(
                compareBy<ParsedDeliveryConfirmation> { it.timestampEpochMillis }.thenBy { it.smsId },
            )

        val matches = mutableListOf<DeliveryReminderReconciliationMatch>()
        val matchedReminderIds = HashSet<String>()

        for (confirmation in sortedConfirmations) {
            val (matchedReminder, reason) =
                findUniqueMatch(reminderIndex, confirmation, matchedReminderIds) ?: continue
            if (isBlockedByUserOverride(matchedReminder, confirmation.timestampEpochMillis)) {
                continue
            }
            matchedReminderIds.add(matchedReminder.reminderId)
            matches +=
                DeliveryReminderReconciliationMatch(
                    reminderId = matchedReminder.reminderId,
                    matchReason = reason,
                )
        }
        return matches
    }

    private fun prepareEligibleReminderIndex(openReminders: List<OpenDeliveryReminderCandidate>): PreparedDeliveryReminderIndex? {
        val remindersByTrackingRef = HashMap<String, MutableList<PreparedDeliveryReminder>>()
        val remindersByProvider = HashMap<String, MutableList<PreparedDeliveryReminder>>()
        val untrackedRemindersByProvider = HashMap<String, MutableList<PreparedDeliveryReminder>>()

        for (reminder in openReminders) {
            if (!isEligibleOpenDeliveryReminder(reminder)) continue
            val trackingRef = normalizeDeliveryTrackingRef(reminder.referenceCode)
            val provider = normalizeDeliveryProviderKey(reminder.providerName, allowGeneric = false)
            if (trackingRef == null && provider == null) continue

            val prepared =
                PreparedDeliveryReminder(
                    reminder = reminder,
                    normalizedTrackingRef = trackingRef,
                    normalizedProvider = provider,
                )
            if (trackingRef != null) {
                remindersByTrackingRef.getOrPut(trackingRef) { mutableListOf() }.add(prepared)
            }
            if (provider != null) {
                remindersByProvider.getOrPut(provider) { mutableListOf() }.add(prepared)
                if (trackingRef == null) {
                    untrackedRemindersByProvider.getOrPut(provider) { mutableListOf() }.add(prepared)
                }
            }
        }

        if (remindersByTrackingRef.isEmpty() && remindersByProvider.isEmpty()) return null
        return PreparedDeliveryReminderIndex(
            remindersByTrackingRef = remindersByTrackingRef,
            remindersByProvider = remindersByProvider,
            untrackedRemindersByProvider = untrackedRemindersByProvider,
        )
    }

    protected open fun parseDeliveredConfirmation(candidate: DeliverySmsCandidate): ParsedDeliveryConfirmation? {
        if (candidate.isPhishingFlagged) return null
        val body = candidate.body.trim()
        if (body.length < MIN_BODY_LENGTH) return null

        val header = candidate.parsedHeader ?: TraiHeaderParser.parse(candidate.sender)
        if (isSkippedDeliverySender(header.suffix, header.senderKind)) return null

        val lower = body.lowercase(Locale.ROOT)
        if (!isDeliveredConfirmationBody(lower)) return null

        val entityCode = header.principalEntityCode.orEmpty().uppercase(Locale.ROOT)
        val matchedCourier = SmartCardParsingSupport.matchProvider(TravelAndEventSmartCardRules.DELIVERY_MATCHERS, lower, entityCode)
        val normalizedProvider =
            normalizeDeliveryProviderKey(matchedCourier ?: entityCode, allowGeneric = false)
        val trackingRef = normalizeDeliveryTrackingRef(extractDeliveryTrackingRef(body))

        val hasDeliveryContext =
            matchedCourier != null ||
                trackingRef != null ||
                DELIVERY_CONTEXT_NOUNS.any { lower.contains(it) }
        if (!hasDeliveryContext) return null

        return ParsedDeliveryConfirmation(
            smsId = candidate.smsId,
            timestampEpochMillis = candidate.timestampEpochMillis,
            normalizedProvider = normalizedProvider,
            normalizedTrackingRef = trackingRef,
        )
    }

    private fun findUniqueMatch(
        reminderIndex: PreparedDeliveryReminderIndex,
        confirmation: ParsedDeliveryConfirmation,
        matchedReminderIds: Set<String>,
    ): Pair<OpenDeliveryReminderCandidate, DeliveryReconciliationMatchReason>? {
        if (confirmation.normalizedTrackingRef != null) {
            val trackingMatch =
                findUniqueTrackingMatch(
                    reminderIndex = reminderIndex,
                    confirmation = confirmation,
                    matchedReminderIds = matchedReminderIds,
                )
            if (trackingMatch != null) {
                return trackingMatch to DeliveryReconciliationMatchReason.TRACKING_REFERENCE
            }
        }

        val courierFallback =
            findUniqueCourierFallbackMatch(
                reminderIndex = reminderIndex,
                confirmation = confirmation,
                matchedReminderIds = matchedReminderIds,
            )
        return courierFallback?.let { it to DeliveryReconciliationMatchReason.SINGLE_OPEN_COURIER_FALLBACK }
    }

    private fun findUniqueTrackingMatch(
        reminderIndex: PreparedDeliveryReminderIndex,
        confirmation: ParsedDeliveryConfirmation,
        matchedReminderIds: Set<String>,
    ): OpenDeliveryReminderCandidate? {
        val smsTracking = confirmation.normalizedTrackingRef ?: return null
        val candidates = reminderIndex.remindersByTrackingRef[smsTracking] ?: return null
        var uniqueMatch: OpenDeliveryReminderCandidate? = null
        for (prepared in candidates) {
            val reminder = prepared.reminder
            if (reminder.reminderId in matchedReminderIds) continue
            if (!isWithinDeliveryWindow(reminder, confirmation.timestampEpochMillis)) continue
            if (
                confirmation.normalizedProvider != null &&
                prepared.normalizedProvider != null &&
                confirmation.normalizedProvider != prepared.normalizedProvider
            ) {
                continue
            }
            if (uniqueMatch != null) return null
            uniqueMatch = reminder
        }
        return uniqueMatch
    }

    private fun findUniqueCourierFallbackMatch(
        reminderIndex: PreparedDeliveryReminderIndex,
        confirmation: ParsedDeliveryConfirmation,
        matchedReminderIds: Set<String>,
    ): OpenDeliveryReminderCandidate? {
        val smsProvider = confirmation.normalizedProvider ?: return null
        val smsHasExplicitTracking = confirmation.normalizedTrackingRef != null
        val candidates =
            if (smsHasExplicitTracking) {
                reminderIndex.untrackedRemindersByProvider[smsProvider]
            } else {
                reminderIndex.remindersByProvider[smsProvider]
            } ?: return null
        var uniqueMatch: OpenDeliveryReminderCandidate? = null
        for (prepared in candidates) {
            val reminder = prepared.reminder
            if (reminder.reminderId in matchedReminderIds) continue
            if (!isWithinDeliveryWindow(reminder, confirmation.timestampEpochMillis)) continue
            if (uniqueMatch != null) return null
            uniqueMatch = reminder
        }
        return uniqueMatch
    }

    private fun isWithinDeliveryWindow(
        reminder: OpenDeliveryReminderCandidate,
        deliveredEpochMillis: Long,
    ): Boolean {
        if (deliveredEpochMillis < reminder.deliverySmsTimestampEpochMillis) return false
        val earliestAllowed = reminder.eventEpochMillis - preEventWindowMillis
        val latestAllowed = reminder.eventEpochMillis + postEventGraceWindowMillis
        return deliveredEpochMillis in earliestAllowed..latestAllowed
    }

    private class PreparedDeliveryReminder(
        val reminder: OpenDeliveryReminderCandidate,
        val normalizedTrackingRef: String?,
        val normalizedProvider: String?,
    )

    private class PreparedDeliveryReminderIndex(
        val remindersByTrackingRef: Map<String, List<PreparedDeliveryReminder>>,
        val remindersByProvider: Map<String, List<PreparedDeliveryReminder>>,
        val untrackedRemindersByProvider: Map<String, List<PreparedDeliveryReminder>>,
    )

    companion object {
        private const val MILLIS_PER_DAY: Long = 24L * 60L * 60L * 1000L
        private const val MIN_BODY_LENGTH = 12
        const val DEFAULT_PRE_EVENT_WINDOW_MILLIS: Long = 7L * MILLIS_PER_DAY
        const val DEFAULT_POST_EVENT_GRACE_WINDOW_MILLIS: Long = 14L * MILLIS_PER_DAY

        private val NON_DELIVERED_EXCLUSION_PHRASES =
            listOf(
                "out for delivery",
                "will be delivered",
                "to be delivered",
                "expected to be delivered",
                "scheduled to be delivered",
                "likely to be delivered",
                "not delivered",
                "could not be delivered",
                "couldn't be delivered",
                "unable to deliver",
                "delivery failed",
                "delivery attempt",
                "attempted delivery",
                "undelivered",
                "delivery rescheduled",
            )

        private val DELIVERED_CONFIRMATION_PHRASES =
            listOf(
                "has been delivered",
                "was delivered",
                "is delivered",
                "successfully delivered",
                "delivered successfully",
                "package delivered",
                "order delivered",
                "parcel delivered",
                "shipment delivered",
                "item delivered",
                "handed over",
                "left at doorstep",
                "left at your doorstep",
                "left at the doorstep",
                "left at front door",
                "left at door",
                "left with security",
                "left with guard",
                "left at reception",
            )

        private val DELIVERED_NOUN_REGEX =
            Regex(
                "\\b(?:package|order|parcel|shipment|item|consignment|delivery)\\b[^.!?;\\n]{0,48}" +
                    "(?<!\\bnot\\s)(?<!\\bbe\\s)(?<!\\bnever\\s)\\bdelivered\\b",
            )

        private val DELIVERED_QUALIFIER_REGEX =
            Regex(
                "(?<!\\bnot\\s)(?<!\\bbe\\s)(?<!\\bnever\\s)\\bdelivered\\b[^.!?;\\n]{0,24}" +
                    "\\b(?:today|on|at|to|successfully|safely)\\b",
            )

        private val DELIVERY_CONTEXT_NOUNS =
            listOf(
                "package",
                "order",
                "parcel",
                "shipment",
                "item",
                "consignment",
                "courier",
                "awb",
                "tracking",
                "doorstep",
                "front door",
                "handed over",
                "reception",
                "security",
                "guard",
            )

        internal fun isDeliveredConfirmationBody(lower: String): Boolean {
            if (NON_DELIVERED_EXCLUSION_PHRASES.any { lower.contains(it) }) return false
            return DELIVERED_CONFIRMATION_PHRASES.any { lower.contains(it) } ||
                DELIVERED_NOUN_REGEX.containsMatchIn(lower) ||
                DELIVERED_QUALIFIER_REGEX.containsMatchIn(lower)
        }
    }
}

private fun isEligibleOpenDeliveryReminder(reminder: OpenDeliveryReminderCandidate): Boolean {
    if (reminder.isVaultOrTrashOwned) return false
    if (reminder.reminderType != ReminderType.DELIVERY) return false
    return reminder.status == ReminderStatus.ACTIVE || reminder.status == ReminderStatus.SUGGESTED
}

private fun isBlockedByUserOverride(
    reminder: OpenDeliveryReminderCandidate,
    deliveredEpochMillis: Long,
): Boolean {
    val modifiedAt = reminder.userModifiedAtEpochMillis ?: return false
    return modifiedAt > deliveredEpochMillis
}

private fun isSkippedDeliverySender(
    suffix: TraiSuffix,
    senderKind: SenderKind,
): Boolean =
    suffix == TraiSuffix.P ||
        senderKind == SenderKind.PROMO_NUMERIC_140 ||
        senderKind == SenderKind.PERSONAL_NUMBER
