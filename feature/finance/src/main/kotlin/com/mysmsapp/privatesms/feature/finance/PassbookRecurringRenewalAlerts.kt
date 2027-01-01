package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Metadata keys, opt-out helpers, lead-time presets, and deduplication keys for offline
 * Passbook recurring renewal reminder alerts stored in SQLCipher `AppMetadataDao`.
 */
object PassbookRecurringRenewalAlertKeys {
    const val NOTIFICATIONS_ENABLED: String = "passbook_recurring_renewal_alerts_enabled"
    const val DEFAULT_LEAD_DAYS: String = "passbook_recurring_renewal_default_lead_days"
    const val NOTIFIED_OCCURRENCE_PREFIX: String = "passbook_recurring_renewal_notified:"

    const val DEFAULT_REMINDER_LEAD_DAYS: Int = 3
    const val MIN_REMINDER_LEAD_DAYS: Int = 0
    const val MAX_REMINDER_LEAD_DAYS: Int = 30
    const val RECURRING_CADENCE_LOOKBACK_MONTHS: Long = 25L

    /**
     * Supported lead-time selector chip presets: same day (0), 1 day, 3 days, 7 days.
     */
    val REMINDER_LEAD_DAYS_PRESETS: List<Int> = listOf(0, 1, 3, 7)

    /**
     * Opt-out toggle matching [PassbookBudgetAlertKeys.isNotificationsEnabled]: enabled by default
     * unless explicitly persisted as `"false"`.
     */
    fun isNotificationsEnabled(persistedRaw: String?): Boolean = !persistedRaw?.trim().equals("false", ignoreCase = true)

    fun sanitizeLeadDays(raw: Int?): Int? = raw?.takeIf { it in MIN_REMINDER_LEAD_DAYS..MAX_REMINDER_LEAD_DAYS }

    fun parseDefaultLeadDays(persistedRaw: String?): Int =
        sanitizeLeadDays(persistedRaw?.trim()?.toIntOrNull()) ?: DEFAULT_REMINDER_LEAD_DAYS

    fun resolveEffectiveLeadDays(
        itemLeadDays: Int?,
        globalDefaultLeadDays: Int = DEFAULT_REMINDER_LEAD_DAYS,
    ): Int =
        sanitizeLeadDays(itemLeadDays)
            ?: sanitizeLeadDays(globalDefaultLeadDays)
            ?: DEFAULT_REMINDER_LEAD_DAYS

    fun commitmentKeyForDetected(merchantKey: String): String = "detected:${merchantKey.trim().lowercase(Locale.ROOT)}"

    fun commitmentKeyForManual(templateId: String): String = "manual:${templateId.trim()}"

    fun notifiedOccurrenceKey(
        commitmentKey: String,
        dueLocalDate: LocalDate,
    ): String = "$NOTIFIED_OCCURRENCE_PREFIX${commitmentKey.trim()}:$dueLocalDate"
}

/**
 * Upcoming recurring renewal candidate selected for local notification delivery.
 */
data class PassbookRecurringRenewalAlertCandidate(
    val commitmentKey: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val dueLocalDate: LocalDate,
    val daysUntilDue: Int,
    val cadence: PassbookRecurringCadence,
    val isManual: Boolean,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
)

/**
 * Result of evaluating all detected and manual recurring commitments against their reminder
 * lead-time windows.
 *
 * @property alertsToNotify Active commitments due within `[today, today + leadDays]` that have
 *   not yet been posted/skipped.
 * @property inactiveCommitmentKeys Commitments that are paused, cancelled, paid off,
 *   reminder-disabled, or already processed whose active notifications (if any) must be cancelled.
 */
data class PassbookRecurringRenewalEvaluationResult(
    val alertsToNotify: List<PassbookRecurringRenewalAlertCandidate> = emptyList(),
    val inactiveCommitmentKeys: Set<String> = emptySet(),
)

/**
 * Pure, deterministic offline evaluator selecting active detected and manual recurring
 * commitments inside their configured lead-time window and identifying inactive commitments
 * whose notifications should be cancelled.
 */
object PassbookRecurringRenewalAlertEvaluator {
    @Suppress("LongParameterList")
    fun evaluate(
        detectedItems: List<PassbookRecurringBillItem>,
        commitmentOverrides: Map<String, PassbookRecurringCommitmentOverride>,
        manualTemplates: List<ManualRecurringTemplate>,
        processedOccurrenceKeys: Set<String>,
        nowEpochMillis: Long,
        globalEnabled: Boolean = true,
        globalDefaultLeadDays: Int = PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS,
        zoneId: ZoneId = PassbookManualRecurringScheduleEngine.INDIA_ZONE,
        hiddenAccountIds: Set<String> = emptySet(),
    ): PassbookRecurringRenewalEvaluationResult {
        val today = Instant.ofEpochMilli(nowEpochMillis).atZone(zoneId).toLocalDate()
        val alerts = ArrayList<PassbookRecurringRenewalAlertCandidate>()
        val inactiveKeys = LinkedHashSet<String>()

        if (!globalEnabled) {
            detectedItems
                .asSequence()
                .filter { it.manualTemplateId == null && it.merchantKey.isNotBlank() }
                .forEach { inactiveKeys += PassbookRecurringRenewalAlertKeys.commitmentKeyForDetected(it.merchantKey) }
            manualTemplates
                .asSequence()
                .filter { it.id.isNotBlank() }
                .forEach { inactiveKeys += PassbookRecurringRenewalAlertKeys.commitmentKeyForManual(it.id) }
            return PassbookRecurringRenewalEvaluationResult(
                alertsToNotify = emptyList(),
                inactiveCommitmentKeys = inactiveKeys,
            )
        }

        val resolvedDefaultLeadDays =
            PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(globalDefaultLeadDays)
                ?: PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS

        evaluateDetectedCommitments(
            detectedItems = detectedItems,
            commitmentOverrides = commitmentOverrides,
            today = today,
            globalDefaultLeadDays = resolvedDefaultLeadDays,
            zoneId = zoneId,
            alerts = alerts,
            inactiveKeys = inactiveKeys,
        )

        evaluateManualTemplates(
            manualTemplates = manualTemplates,
            processedOccurrenceKeys = processedOccurrenceKeys,
            today = today,
            globalDefaultLeadDays = resolvedDefaultLeadDays,
            hiddenAccountIds = hiddenAccountIds,
            alerts = alerts,
            inactiveKeys = inactiveKeys,
        )

        val sortedAlerts =
            alerts.sortedWith(
                compareBy<PassbookRecurringRenewalAlertCandidate> { it.dueLocalDate }
                    .thenBy { it.merchantDisplayName.lowercase(Locale.ROOT) }
                    .thenBy { it.commitmentKey },
            )
        return PassbookRecurringRenewalEvaluationResult(
            alertsToNotify = sortedAlerts,
            inactiveCommitmentKeys = inactiveKeys,
        )
    }

    @Suppress("LongParameterList")
    private fun evaluateDetectedCommitments(
        detectedItems: List<PassbookRecurringBillItem>,
        commitmentOverrides: Map<String, PassbookRecurringCommitmentOverride>,
        today: LocalDate,
        globalDefaultLeadDays: Int,
        zoneId: ZoneId,
        alerts: MutableList<PassbookRecurringRenewalAlertCandidate>,
        inactiveKeys: MutableSet<String>,
    ) {
        for (item in detectedItems) {
            evaluateSingleDetectedCommitment(
                item = item,
                commitmentOverrides = commitmentOverrides,
                today = today,
                globalDefaultLeadDays = globalDefaultLeadDays,
                zoneId = zoneId,
                alerts = alerts,
                inactiveKeys = inactiveKeys,
            )
        }
        collectInactiveOverrideKeys(commitmentOverrides, inactiveKeys)
    }

    @Suppress("LongParameterList")
    private fun evaluateSingleDetectedCommitment(
        item: PassbookRecurringBillItem,
        commitmentOverrides: Map<String, PassbookRecurringCommitmentOverride>,
        today: LocalDate,
        globalDefaultLeadDays: Int,
        zoneId: ZoneId,
        alerts: MutableList<PassbookRecurringRenewalAlertCandidate>,
        inactiveKeys: MutableSet<String>,
    ) {
        if (item.manualTemplateId != null) return
        val rawMerchantKey = item.merchantKey.trim()
        if (rawMerchantKey.isEmpty()) return
        val commitmentKey = PassbookRecurringRenewalAlertKeys.commitmentKeyForDetected(rawMerchantKey)
        val override = commitmentOverrides[rawMerchantKey] ?: commitmentOverrides[rawMerchantKey.lowercase(Locale.ROOT)]
        val reminderEnabled = override?.reminderEnabled ?: item.reminderEnabled
        if (!item.isActiveCommitment || !reminderEnabled || item.amountPaise <= 0L) {
            inactiveKeys += commitmentKey
            return
        }
        val projectedMillis = item.projectedNextDebitEpochMillis ?: return
        val dueLocalDate = Instant.ofEpochMilli(projectedMillis).atZone(zoneId).toLocalDate()
        val leadDays =
            PassbookRecurringRenewalAlertKeys.resolveEffectiveLeadDays(
                itemLeadDays = override?.reminderLeadDays ?: item.reminderLeadDays,
                globalDefaultLeadDays = globalDefaultLeadDays,
            )
        val daysUntilDue = ChronoUnit.DAYS.between(today, dueLocalDate).toInt()
        if (daysUntilDue in 0..leadDays) {
            alerts +=
                PassbookRecurringRenewalAlertCandidate(
                    commitmentKey = commitmentKey,
                    merchantDisplayName = item.merchantDisplayName.trim().ifEmpty { rawMerchantKey },
                    amountPaise = item.amountPaise,
                    dueLocalDate = dueLocalDate,
                    daysUntilDue = daysUntilDue,
                    cadence = item.cadence,
                    isManual = false,
                    currencyCode = InrCurrencyFormatter.normalizeCurrencyCode(item.currencyCode),
                )
        }
    }

    private fun collectInactiveOverrideKeys(
        commitmentOverrides: Map<String, PassbookRecurringCommitmentOverride>,
        inactiveKeys: MutableSet<String>,
    ) {
        // Ensure paused, cancelled, paid-off, or reminder-disabled overrides always cancel any
        // previously posted notification even when the engine omits them from current-cycle items.
        for (override in commitmentOverrides.values) {
            val rawMerchantKey = override.merchantKey.trim()
            if (rawMerchantKey.isEmpty()) continue
            val isPaidOff = override.remainingInstallments != null && override.remainingInstallments <= 0
            val isInactive =
                override.lifecycleState != PassbookCommitmentLifecycleState.ACTIVE ||
                    isPaidOff ||
                    !override.reminderEnabled
            if (isInactive) {
                inactiveKeys += PassbookRecurringRenewalAlertKeys.commitmentKeyForDetected(rawMerchantKey)
            }
        }
    }

    private fun isTemplateEligibleForRenewalAlert(template: ManualRecurringTemplate): Boolean =
        template.isDebit && template.isActive && template.reminderEnabled && template.amountPaise > 0L

    @Suppress("LongParameterList")
    private fun evaluateManualTemplates(
        manualTemplates: List<ManualRecurringTemplate>,
        processedOccurrenceKeys: Set<String>,
        today: LocalDate,
        globalDefaultLeadDays: Int,
        hiddenAccountIds: Set<String>,
        alerts: MutableList<PassbookRecurringRenewalAlertCandidate>,
        inactiveKeys: MutableSet<String>,
    ) {
        if (MANUAL_CASH_ACCOUNT_ID in hiddenAccountIds) {
            manualTemplates
                .asSequence()
                .filter { it.id.isNotBlank() }
                .forEach { inactiveKeys += PassbookRecurringRenewalAlertKeys.commitmentKeyForManual(it.id) }
            return
        }
        for (template in manualTemplates) {
            if (template.id.isBlank()) continue
            val commitmentKey = PassbookRecurringRenewalAlertKeys.commitmentKeyForManual(template.id)
            if (!isTemplateEligibleForRenewalAlert(template)) {
                inactiveKeys += commitmentKey
                continue
            }
            val leadDays =
                PassbookRecurringRenewalAlertKeys.resolveEffectiveLeadDays(
                    itemLeadDays = template.reminderLeadDays,
                    globalDefaultLeadDays = globalDefaultLeadDays,
                )
            val rangeEnd = today.plusDays(leadDays.toLong())
            val upcomingDates =
                PassbookManualRecurringScheduleEngine.projectUpcomingDatesInRange(
                    template = template,
                    processedKeys = processedOccurrenceKeys,
                    rangeStart = today,
                    rangeEnd = rangeEnd,
                    maxOccurrences = 1,
                )
            val nextDue = upcomingDates.firstOrNull()
            if (nextDue != null) {
                val daysUntilDue = ChronoUnit.DAYS.between(today, nextDue).toInt()
                alerts +=
                    PassbookRecurringRenewalAlertCandidate(
                        commitmentKey = commitmentKey,
                        merchantDisplayName = template.merchantName.trim(),
                        amountPaise = template.amountPaise,
                        dueLocalDate = nextDue,
                        daysUntilDue = daysUntilDue,
                        cadence = template.cadence,
                        isManual = true,
                        currencyCode = InrCurrencyFormatter.normalizeCurrencyCode(template.currencyCode),
                    )
            } else {
                // If an occurrence in the reminder window was already posted/skipped, mark inactive
                // so any prior notification for this commitment is cleared.
                val hasProcessedInWindow =
                    (0L..leadDays.toLong()).any { offset ->
                        val date = today.plusDays(offset)
                        PassbookManualRecurringScheduleEngine.occurrenceKey(template.id, date) in processedOccurrenceKeys
                    }
                if (hasProcessedInWindow) {
                    inactiveKeys += commitmentKey
                }
            }
        }
    }
}
