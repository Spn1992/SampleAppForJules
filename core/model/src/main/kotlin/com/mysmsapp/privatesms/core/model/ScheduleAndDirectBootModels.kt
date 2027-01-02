package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/**
 * Privacy-safe item classification stored inside the Tink-encrypted Direct Boot trigger index.
 * Maps directly to [com.mysmsapp.privatesms.core.notifications.NotificationChannelsContract]
 * channels without storing any sender, recipient, message body, PNR, or currency amount.
 */
@Serializable
enum class DirectBootItemType {
    TRAVEL_REMINDER,
    BILL_REMINDER,
    CUSTOM_REMINDER,
    SCHEDULED_SMS,
}

/**
 * Minimal Direct Boot trigger record persisted inside `createDeviceProtectedStorageContext().noBackupFilesDir`.
 *
 * Security guardrail (`SECURITY.md:L64`):
 * - [scheduleUuid] MUST parse as a canonical RFC 4122 [UUID]; arbitrary text (phone numbers, PNRs,
 *   sender headers, amounts, or SMS bodies) is structurally rejected at construction and deserialization.
 * - Contains ONLY the schedule UUID, trigger epoch-millisecond timestamp, item type enum, and
 *   whether a redacted pre-unlock alert has already rung during Direct Boot.
 */
@Serializable
data class DirectBootTriggerEntry(
    val scheduleUuid: String,
    val triggerEpochMillis: Long,
    val itemType: DirectBootItemType,
    val firedWhileLocked: Boolean = false,
) {
    init {
        val parsed = runCatching { UUID.fromString(scheduleUuid) }.getOrNull()
        require(parsed != null && parsed.toString().equals(scheduleUuid, ignoreCase = true)) {
            "DirectBootTriggerEntry.scheduleUuid must be a canonical RFC 4122 UUID to prevent PII storage."
        }
        require(triggerEpochMillis >= 0L) {
            "DirectBootTriggerEntry.triggerEpochMillis must be non-negative."
        }
    }
}

@Serializable
data class DirectBootTriggerIndexSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val updatedAtEpochMillis: Long,
    val entries: List<DirectBootTriggerEntry>,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

@Serializable
enum class ReminderType {
    TRAVEL,
    BILL,
    DELIVERY,
    EVENT,
    APPOINTMENT,
    CUSTOM,
    ;

    fun toDirectBootItemType(): DirectBootItemType =
        when (this) {
            TRAVEL -> DirectBootItemType.TRAVEL_REMINDER
            BILL -> DirectBootItemType.BILL_REMINDER
            DELIVERY, EVENT, APPOINTMENT, CUSTOM -> DirectBootItemType.CUSTOM_REMINDER
        }
}

@Serializable
enum class ReminderStatus {
    SUGGESTED,
    ACTIVE,
    COMPLETED,
    DISMISSED,
}

@Serializable
enum class DeliveryStage {
    SCHEDULED,
    OUT_FOR_DELIVERY,
    DELIVERED,
}

object DeliveryTitleNormalizer {
    private val LEGACY_DELIVERY_SUFFIXES =
        listOf(
            " · Out for delivery",
            " · Arriving today",
            " · Arriving tomorrow",
        )

    fun normalizeLegacyDeliveryTitle(
        title: String,
        userModifiedAtEpochMillis: Long?,
    ): String {
        if (userModifiedAtEpochMillis != null) return title
        val trimmed = title.trim()
        for (suffix in LEGACY_DELIVERY_SUFFIXES) {
            if (trimmed.endsWith(suffix, ignoreCase = true)) {
                val base = trimmed.dropLast(suffix.length).trim()
                if (base.isNotEmpty()) return base
            }
        }
        return title
    }

    fun inferLegacyDeliveryStage(
        title: String,
        userModifiedAtEpochMillis: Long?,
    ): DeliveryStage? {
        if (userModifiedAtEpochMillis != null) return null
        return if (title.trim().endsWith(" · Out for delivery", ignoreCase = true)) {
            DeliveryStage.OUT_FOR_DELIVERY
        } else {
            null
        }
    }
}

/**
 * Whole-message aggregate lifecycle states (`SPEC.md` Section 4.8 & `docs/DATABASE_SCHEMA.md`).
 */
@Serializable
enum class ScheduledMessageState {
    SCHEDULED,
    PAUSED,
    AWAITING_CONFIRMATION,
    SENDING,
    SENT,
    FAILED,
    NEEDS_ATTENTION,
}

/**
 * Per-segment radio ledger states (`scheduled_message_parts` table).
 */
@Serializable
enum class ScheduledMessagePartState {
    QUEUED,
    DISPATCHED_TO_RADIO,
    SENT,
    FAILED,
}

@Serializable
enum class ExactAlarmDeliveryMode {
    EXACT,
    INEXACT_FALLBACK,
}

/**
 * Deterministic positive 31-bit [android.app.PendingIntent] request-code derivation so OS alarm
 * and `SmsManager` radio callbacks resolve accurately even after background process death.
 */
object PendingIntentRequestCodes {
    fun forSmsSegment(
        scheduleUuid: String,
        partIndex: Int,
    ): Int {
        require(partIndex >= 0) { "partIndex must be non-negative: $partIndex" }
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        return positive31BitHash("privatesms:sms-segment:v1:$canonicalUuid:$partIndex")
    }

    fun forAlarmTrigger(
        itemType: DirectBootItemType,
        scheduleUuid: String,
    ): Int {
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        return positive31BitHash("privatesms:alarm-trigger:v1:${itemType.name}:$canonicalUuid")
    }

    fun forNotification(
        itemType: DirectBootItemType,
        scheduleUuid: String,
    ): Int {
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        return positive31BitHash("privatesms:notification:v1:${itemType.name}:$canonicalUuid")
    }

    private fun positive31BitHash(domainInput: String): Int {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(domainInput.toByteArray(Charsets.UTF_8))
        val raw = ByteBuffer.wrap(digest, 0, Int.SIZE_BYTES).int and Int.MAX_VALUE
        return if (raw == 0) 1 else raw
    }
}
