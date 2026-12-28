package com.mysmsapp.privatesms.feature.reminders

import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.model.DeliveryStage
import com.mysmsapp.privatesms.core.model.DeliveryTitleNormalizer
import com.mysmsapp.privatesms.core.model.ReminderType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal object DeliveryReminderPresentationSupport {
    private val sameYearDateFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val differentYearDateFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()

    fun normalizeDisplayTitle(
        rawTitle: String,
        reminderType: ReminderType,
        userModifiedAtEpochMillis: Long?,
    ): String {
        if (reminderType != ReminderType.DELIVERY) return rawTitle
        return DeliveryTitleNormalizer.normalizeLegacyDeliveryTitle(
            title = rawTitle,
            userModifiedAtEpochMillis = userModifiedAtEpochMillis,
        )
    }

    fun resolveOpenPresentation(
        reminder: ReminderEntity,
        reminderType: ReminderType,
        nowEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Pair<String, DeliveryStatusDisplay?> =
        normalizeDisplayTitle(
            rawTitle = reminder.title,
            reminderType = reminderType,
            userModifiedAtEpochMillis = reminder.userModifiedAtEpochMillis,
        ) to
            resolveDeliveryStatusDisplay(
                reminderType = reminderType,
                isCompleted = false,
                storedDeliveryStage = reminder.deliveryStage,
                rawTitle = reminder.title,
                userModifiedAtEpochMillis = reminder.userModifiedAtEpochMillis,
                eventEpochMillis = reminder.eventEpochMillis,
                nowEpochMillis = nowEpochMillis,
                zoneId = zoneId,
            )

    @Suppress("LongParameterList", "ReturnCount")
    fun resolveDeliveryStatusDisplay(
        reminderType: ReminderType,
        isCompleted: Boolean,
        storedDeliveryStage: String?,
        rawTitle: String,
        userModifiedAtEpochMillis: Long?,
        eventEpochMillis: Long,
        nowEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): DeliveryStatusDisplay? {
        if (reminderType != ReminderType.DELIVERY) return null
        if (isCompleted) return DeliveryStatusDisplay.Delivered

        val parsedStage =
            storedDeliveryStage
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { raw -> runCatching { DeliveryStage.valueOf(raw) }.getOrNull() }
        val effectiveStage =
            parsedStage
                ?: DeliveryTitleNormalizer.inferLegacyDeliveryStage(rawTitle, userModifiedAtEpochMillis)
                ?: DeliveryStage.SCHEDULED

        val today = Instant.ofEpochMilli(nowEpochMillis).atZone(zoneId).toLocalDate()
        val expectedDate = Instant.ofEpochMilli(eventEpochMillis).atZone(zoneId).toLocalDate()
        return when {
            effectiveStage == DeliveryStage.OUT_FOR_DELIVERY && expectedDate == today ->
                DeliveryStatusDisplay.OutForDelivery
            expectedDate == today ->
                DeliveryStatusDisplay.ArrivingToday
            expectedDate == today.plusDays(1) ->
                DeliveryStatusDisplay.ArrivingTomorrow
            else ->
                DeliveryStatusDisplay.ExpectedDate(
                    formattedDate = formatExpectedDate(expectedDate, today, locale),
                )
        }
    }

    fun searchableStatusText(display: DeliveryStatusDisplay?): String? =
        when (display) {
            DeliveryStatusDisplay.OutForDelivery -> "Out for delivery"
            DeliveryStatusDisplay.ArrivingToday -> "Arriving today"
            DeliveryStatusDisplay.ArrivingTomorrow -> "Arriving tomorrow"
            is DeliveryStatusDisplay.ExpectedDate -> "Expected ${display.formattedDate}"
            DeliveryStatusDisplay.Delivered -> "Delivered"
            null -> null
        }

    private fun formatExpectedDate(
        expectedDate: LocalDate,
        today: LocalDate,
        locale: Locale,
    ): String {
        val formatter =
            if (expectedDate.year == today.year) {
                sameYearDateFormatters.computeIfAbsent(locale) {
                    DateTimeFormatter.ofPattern("d MMM", it)
                }
            } else {
                differentYearDateFormatters.computeIfAbsent(locale) {
                    DateTimeFormatter.ofPattern("d MMM yyyy", it)
                }
            }
        return expectedDate.format(formatter)
    }
}
