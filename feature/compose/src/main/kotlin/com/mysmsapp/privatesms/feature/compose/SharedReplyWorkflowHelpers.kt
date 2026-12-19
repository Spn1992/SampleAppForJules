package com.mysmsapp.privatesms.feature.compose

import android.net.Uri
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.telephony.SmsEncoding
import com.mysmsapp.privatesms.core.telephony.SmsSegmentMetrics
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.estimateDraftMmsBudget
import org.json.JSONArray
import java.util.Locale

/**
 * Metadata key for persisting whether GSM-7 simple-characters conversion is enabled in composers.
 */
const val KEY_SIMPLE_CHARACTERS_ENABLED: String = "sms_simple_characters_enabled"

/**
 * Metadata key for user-customized quick reply templates saved by Settings (`CustomQuickRepliesStore`).
 */
const val KEY_CUSTOM_QUICK_REPLIES: String = "custom_quick_replies_v1"

/**
 * Decodes a JSON array of custom quick reply templates from [rawJson], falling back to
 * [QuickReplyDefaults.DEFAULT_TEMPLATES] when absent, blank, empty, or malformed.
 */
internal fun decodeCustomQuickRepliesOrDefault(rawJson: String?): List<String> {
    if (rawJson.isNullOrBlank()) return QuickReplyDefaults.DEFAULT_TEMPLATES
    return runCatching {
        val array = JSONArray(rawJson)
        val parsed = ArrayList<String>(array.length())
        for (index in 0 until array.length()) {
            val value = array.optString(index, "").trim()
            if (value.isNotEmpty()) {
                parsed.add(value)
            }
        }
        parsed.ifEmpty { QuickReplyDefaults.DEFAULT_TEMPLATES }
    }.getOrDefault(QuickReplyDefaults.DEFAULT_TEMPLATES)
}

/**
 * Merges persisted per-SIM signatures into [current] without overwriting any subscription ID
 * that was explicitly overridden in-memory ([overriddenSubscriptionIds]) or already present in [current].
 */
fun mergePersistedPerSimSignatures(
    current: Map<Int, String>,
    persisted: Map<Int, String>,
    overriddenSubscriptionIds: Set<Int>,
): Map<Int, String> {
    if (persisted.isEmpty()) return current
    val merged = current.toMutableMap()
    persisted.forEach { (subId, sig) ->
        if (subId !in overriddenSubscriptionIds && subId !in merged) {
            merged[subId] = sig
        }
    }
    return merged
}

/**
 * Validated schedule preset state shared between compose and conversation reply workflows.
 */
data class SchedulePresetValidationState(
    val selectedPreset: ScheduleSendPreset,
    val customScheduledEpochMillis: Long?,
    val validationError: String?,
)

/**
 * Shared schedule preset selection and custom timestamp adjustment validation for both
 * [ComposeViewModel] and conversation reply scheduling.
 */
object SharedSchedulePresetValidator {
    const val DEFAULT_FUTURE_TIME_ERROR: String = "Choose a future date and time"

    fun selectPreset(
        preset: ScheduleSendPreset,
        currentCustomEpochMillis: Long?,
        nowEpochMillis: Long,
        futureTimeErrorMessage: String = DEFAULT_FUTURE_TIME_ERROR,
    ): SchedulePresetValidationState {
        val customMillis =
            if (preset == ScheduleSendPreset.CUSTOM && currentCustomEpochMillis == null) {
                ScheduleSendTimeCalculator.computePresetEpochMillis(
                    preset = ScheduleSendPreset.CUSTOM,
                    nowEpochMillis = nowEpochMillis,
                )
            } else {
                currentCustomEpochMillis
            }
        val targetMillis =
            ScheduleSendTimeCalculator.computePresetEpochMillis(
                preset = preset,
                nowEpochMillis = nowEpochMillis,
                customEpochMillis = customMillis,
            )
        val error =
            if (ScheduleSendTimeCalculator.isFutureTimestamp(targetMillis, nowEpochMillis)) {
                null
            } else {
                futureTimeErrorMessage
            }
        return SchedulePresetValidationState(
            selectedPreset = preset,
            customScheduledEpochMillis = customMillis,
            validationError = error,
        )
    }

    fun adjustCustomSchedule(
        currentCustomEpochMillis: Long?,
        deltaDays: Long,
        deltaMinutes: Long,
        nowEpochMillis: Long,
        futureTimeErrorMessage: String = DEFAULT_FUTURE_TIME_ERROR,
    ): SchedulePresetValidationState {
        val baseMillis =
            currentCustomEpochMillis
                ?: ScheduleSendTimeCalculator.computePresetEpochMillis(
                    preset = ScheduleSendPreset.CUSTOM,
                    nowEpochMillis = nowEpochMillis,
                )
        val adjusted =
            ScheduleSendTimeCalculator.adjustCustomEpochMillis(
                baseEpochMillis = baseMillis,
                deltaDays = deltaDays,
                deltaMinutes = deltaMinutes,
            )
        val error =
            if (ScheduleSendTimeCalculator.isFutureTimestamp(adjusted, nowEpochMillis)) {
                null
            } else {
                futureTimeErrorMessage
            }
        return SchedulePresetValidationState(
            selectedPreset = ScheduleSendPreset.CUSTOM,
            customScheduledEpochMillis = adjusted,
            validationError = error,
        )
    }

    fun setCustomSchedule(
        epochMillis: Long,
        nowEpochMillis: Long,
        futureTimeErrorMessage: String = DEFAULT_FUTURE_TIME_ERROR,
    ): SchedulePresetValidationState {
        val error =
            if (ScheduleSendTimeCalculator.isFutureTimestamp(epochMillis, nowEpochMillis)) {
                null
            } else {
                futureTimeErrorMessage
            }
        return SchedulePresetValidationState(
            selectedPreset = ScheduleSendPreset.CUSTOM,
            customScheduledEpochMillis = epochMillis,
            validationError = error,
        )
    }
}

/**
 * Shared helper that estimates the MMS draft budget or returns `null` when there are no attachments.
 */
@Suppress("LongParameterList")
fun calculateDraftMmsBudgetOrNull(
    attachments: List<DraftMmsAttachment>,
    textBody: String,
    subscriptionId: Int,
    carrierConfigResolver: MmsCarrierConfigResolver?,
    attachmentUriLoader: MmsAttachmentUriLoader?,
    attachmentPreparer: MmsAttachmentPreparer,
): MmsDraftBudgetState? {
    if (attachments.isEmpty()) return null
    return estimateDraftMmsBudget(
        attachments = attachments,
        textBody = textBody,
        subscriptionId = subscriptionId,
        carrierConfigResolver = carrierConfigResolver,
        attachmentUriLoader = attachmentUriLoader,
        attachmentPreparer = attachmentPreparer,
    )
}

/**
 * Result of strictly loading all pending MMS attachments before dispatch.
 * Never silently drops an unreadable attachment when other attachments succeed.
 */
sealed interface StrictMmsAttachmentLoadResult {
    data class Loaded(
        val inputs: List<MmsAttachmentInput>,
    ) : StrictMmsAttachmentLoadResult

    data class Unreadable(
        val unreadableAttachments: List<DraftMmsAttachment>,
    ) : StrictMmsAttachmentLoadResult {
        fun formatErrorMessage(): String {
            val names =
                unreadableAttachments
                    .map { sanitizeAttachmentDisplayName(it.displayName) }
                    .distinct()
            return when (names.size) {
                0 -> "Could not read selected attachment. Please pick the file again."
                1 -> "Could not read attachment (${names.first()}). Remove or re-select it before sending."
                else ->
                    "Could not read ${names.size} attachments (${names.joinToString(", ")}). " +
                        "Remove or re-select them before sending."
            }
        }
    }
}

private fun sanitizeAttachmentDisplayName(rawName: String): String {
    val trimmed = rawName.trim()
    if (trimmed.isEmpty()) return "attachment"
    val lower = trimmed.lowercase(Locale.ROOT)
    if (lower.startsWith("content://") || lower.startsWith("file://")) {
        return "attachment"
    }
    return trimmed
}

/**
 * Strictly loads every attachment in [attachments] using [loader].
 * If any attachment cannot be parsed or read, returns [StrictMmsAttachmentLoadResult.Unreadable]
 * instead of silently dropping it and sending an incomplete MMS.
 */
fun loadMmsAttachmentsStrict(
    attachments: List<DraftMmsAttachment>,
    loader: MmsAttachmentUriLoader?,
): StrictMmsAttachmentLoadResult {
    if (attachments.isEmpty()) {
        return StrictMmsAttachmentLoadResult.Loaded(emptyList())
    }
    if (loader == null) {
        return StrictMmsAttachmentLoadResult.Unreadable(attachments)
    }
    val loaded = ArrayList<MmsAttachmentInput>(attachments.size)
    val unreadable = ArrayList<DraftMmsAttachment>()
    for (attachment in attachments) {
        val parsedUri = runCatching { Uri.parse(attachment.uri) }.getOrNull()
        val input = parsedUri?.let { uri -> runCatching { loader.readAttachmentInput(uri) }.getOrNull() }
        if (input != null) {
            loaded += input
        } else {
            unreadable += attachment
        }
    }
    return if (unreadable.isNotEmpty()) {
        StrictMmsAttachmentLoadResult.Unreadable(unreadable)
    } else {
        StrictMmsAttachmentLoadResult.Loaded(loaded)
    }
}

/**
 * Warning severity for displaying SMS segment counters.
 */
enum class SmsSegmentWarningLevel {
    NONE,
    MULTIPART,
    UCS2,
}

/**
 * Determines whether an SMS draft triggers a segment-count or encoding warning.
 */
fun resolveSmsSegmentWarningLevel(metrics: SmsSegmentMetrics): SmsSegmentWarningLevel =
    when {
        metrics.charCount <= 0 -> SmsSegmentWarningLevel.NONE
        metrics.encoding == SmsEncoding.UCS_2 -> SmsSegmentWarningLevel.UCS2
        metrics.segmentCount > 1 -> SmsSegmentWarningLevel.MULTIPART
        else -> SmsSegmentWarningLevel.NONE
    }
