package com.mysmsapp.privatesms.feature.compose

import android.net.Uri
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
import java.text.Normalizer
import java.util.Locale

/**
 * Metadata key for persisting whether GSM-7 simple-characters conversion is enabled in composers.
 */
const val KEY_SIMPLE_CHARACTERS_ENABLED: String = "sms_simple_characters_enabled"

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

/**
 * Converts common non-GSM-7 typographic punctuation and accented Latin characters into GSM-7
 * equivalents to avoid accidental 70-character UCS-2 SMS splits.
 */
object SimpleCharacterConverter {
    private const val GSM7_SPECIAL_CHARS = "£¥èéùìòÇØøÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ¤¡ÄÖÑÜ§¿äöñüà€^{}\\[~]|"

    private val directReplacements: Map<Char, String> =
        mapOf(
            '\u2018' to "'", // left single quotation mark
            '\u2019' to "'", // right single quotation mark
            '\u201A' to "'", // single low-9 quotation mark
            '\u201B' to "'", // single high-reversed-9 quotation mark
            '\u2032' to "'", // prime
            '\u0060' to "'", // grave accent (not in GSM-7)
            '\u00B4' to "'", // acute accent
            '\u201C' to "\"", // left double quotation mark
            '\u201D' to "\"", // right double quotation mark
            '\u201E' to "\"", // double low-9 quotation mark
            '\u201F' to "\"", // double high-reversed-9 quotation mark
            '\u2033' to "\"", // double prime
            '\u00AB' to "\"", // left guillemet
            '\u00BB' to "\"", // right guillemet
            '\u2010' to "-", // hyphen
            '\u2011' to "-", // non-breaking hyphen
            '\u2012' to "-", // figure dash
            '\u2013' to "-", // en dash
            '\u2014' to "-", // em dash
            '\u2015' to "-", // horizontal bar
            '\u2212' to "-", // minus sign
            '\u2026' to "...", // horizontal ellipsis
            '\u00A0' to " ", // non-breaking space
            '\u2007' to " ", // figure space
            '\u202F' to " ", // narrow no-break space
            '\u2022' to "*", // bullet
            '\u00B7' to ".", // middle dot
            '\u0152' to "OE", // Latin capital ligature OE
            '\u0153' to "oe", // Latin small ligature oe
            '\u0141' to "L", // Latin capital L with stroke
            '\u0142' to "l", // Latin small l with stroke
            '\u0110' to "D", // Latin capital D with stroke
            '\u0111' to "d", // Latin small d with stroke
            '\u00D7' to "x", // multiplication sign
            '\u00F7' to "/", // division sign
            '\u00A9' to "(c)", // copyright sign
            '\u00AE' to "(R)", // registered sign
            '\u2122' to "TM", // trade mark sign
        )

    private val combiningMarksRegex = Regex("\\p{InCombiningDiacriticalMarks}+")

    fun convert(input: String): String {
        if (input.isEmpty()) return input
        val normalized = Normalizer.normalize(input, Normalizer.Form.NFC)
        val builder = StringBuilder(normalized.length)
        for (ch in normalized) {
            if (isGsm7Char(ch)) {
                builder.append(ch)
                continue
            }
            val direct = directReplacements[ch]
            if (direct != null) {
                builder.append(direct)
                continue
            }
            val decomposed = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
            val stripped = combiningMarksRegex.replace(decomposed, "")
            if (stripped.isNotEmpty() && stripped.all(::isGsm7Char)) {
                builder.append(stripped)
            } else {
                builder.append(ch)
            }
        }
        return builder.toString()
    }

    fun hasConvertibleNonGsm7Chars(input: String): Boolean {
        if (input.isEmpty()) return false
        return convert(input) != input
    }

    private fun isGsm7Char(ch: Char): Boolean {
        val code = ch.code
        if (code in 0x20..0x7E && ch != '`') return true
        if (ch == '\n' || ch == '\r') return true
        return ch in GSM7_SPECIAL_CHARS
    }
}
