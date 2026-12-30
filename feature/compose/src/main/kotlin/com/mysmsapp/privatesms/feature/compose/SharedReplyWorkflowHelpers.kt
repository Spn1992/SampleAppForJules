package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.database.CustomQuickRepliesStore
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.component.StagedPhotoTransform
import com.mysmsapp.privatesms.core.telephony.SmsEncoding
import com.mysmsapp.privatesms.core.telephony.SmsSegmentMetrics
import com.mysmsapp.privatesms.core.telephony.SystemCapabilitySnapshotCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsPhotoCropRect
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsPhotoEditRequest
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsPhotoEditor
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.estimateDraftMmsBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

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
 * Records [subscriptionId] in [overriddenSubscriptionIds] and returns [current] updated with
 * the trimmed [signature], removing the entry when the trimmed value is empty.
 */
fun applyPerSimSignatureOverride(
    current: Map<Int, String>,
    overriddenSubscriptionIds: MutableSet<Int>,
    subscriptionId: Int,
    signature: String,
): Map<Int, String> {
    overriddenSubscriptionIds += subscriptionId
    val cleaned = signature.trim()
    return if (cleaned.isEmpty()) {
        current - subscriptionId
    } else {
        current + (subscriptionId to cleaned)
    }
}

/**
 * Validated schedule preset state shared between compose and conversation reply workflows.
 */
data class SchedulePresetValidationState(
    val selectedPreset: ScheduleSendPreset,
    val customScheduledEpochMillis: Long?,
    val validationError: String?,
    @StringRes val validationErrorRes: Int? = null,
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
        val isValid = ScheduleSendTimeCalculator.isFutureTimestamp(targetMillis, nowEpochMillis)
        return SchedulePresetValidationState(
            selectedPreset = preset,
            customScheduledEpochMillis = customMillis,
            validationError = if (isValid) null else futureTimeErrorMessage,
            validationErrorRes = if (isValid) null else R.string.compose_schedule_future_time_error,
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
        val isValid = ScheduleSendTimeCalculator.isFutureTimestamp(adjusted, nowEpochMillis)
        return SchedulePresetValidationState(
            selectedPreset = ScheduleSendPreset.CUSTOM,
            customScheduledEpochMillis = adjusted,
            validationError = if (isValid) null else futureTimeErrorMessage,
            validationErrorRes = if (isValid) null else R.string.compose_schedule_future_time_error,
        )
    }

    fun setCustomSchedule(
        epochMillis: Long,
        nowEpochMillis: Long,
        futureTimeErrorMessage: String = DEFAULT_FUTURE_TIME_ERROR,
    ): SchedulePresetValidationState {
        val isValid = ScheduleSendTimeCalculator.isFutureTimestamp(epochMillis, nowEpochMillis)
        return SchedulePresetValidationState(
            selectedPreset = ScheduleSendPreset.CUSTOM,
            customScheduledEpochMillis = epochMillis,
            validationError = if (isValid) null else futureTimeErrorMessage,
            validationErrorRes = if (isValid) null else R.string.compose_schedule_future_time_error,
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
 * Shared helper that clears the MMS budget when [readPendingAttachments] is empty, or
 * recalculates it on [ioDispatcher] and applies the result only if the pending attachments
 * snapshot still matches.
 */
@Suppress("LongParameterList")
fun <T> recalculateDraftMmsBudget(
    scope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher,
    uiState: MutableStateFlow<T>,
    readPendingAttachments: (T) -> List<DraftMmsAttachment>,
    readTextBody: (T) -> String,
    readSubscriptionId: (T) -> Int,
    withMmsBudget: (T, MmsDraftBudgetState?) -> T,
    carrierConfigResolver: MmsCarrierConfigResolver?,
    attachmentUriLoader: MmsAttachmentUriLoader?,
    attachmentPreparer: MmsAttachmentPreparer,
): Job? {
    val snapshot = uiState.value
    val attachments = readPendingAttachments(snapshot)
    if (attachments.isEmpty()) {
        uiState.update { withMmsBudget(it, null) }
        return null
    }
    val textBody = readTextBody(snapshot)
    val subscriptionId = readSubscriptionId(snapshot)
    return scope.launch {
        val budget =
            withContext(ioDispatcher) {
                calculateDraftMmsBudgetOrNull(
                    attachments = attachments,
                    textBody = textBody,
                    subscriptionId = subscriptionId,
                    carrierConfigResolver = carrierConfigResolver,
                    attachmentUriLoader = attachmentUriLoader,
                    attachmentPreparer = attachmentPreparer,
                )
            }
        uiState.update { current ->
            if (readPendingAttachments(current) == attachments) {
                withMmsBudget(current, budget?.withTextBody(readTextBody(current)))
            } else {
                current
            }
        }
    }
}

/**
 * Launches a coroutine on [scope] to refresh exact-alarm capability via [capabilityCoordinator]
 * and updates [uiState] only when the capability value changed.
 */
fun <T> refreshExactAlarmCapabilityIntoState(
    scope: CoroutineScope,
    capabilityCoordinator: SystemCapabilitySnapshotCoordinator,
    uiState: MutableStateFlow<T>,
    readCanScheduleExactAlarms: (T) -> Boolean,
    withCanScheduleExactAlarms: (T, Boolean) -> T,
): Job =
    scope.launch {
        val refreshedCanExact = capabilityCoordinator.refreshExactAlarmCapability()
        uiState.update { current ->
            if (readCanScheduleExactAlarms(current) == refreshedCanExact) {
                current
            } else {
                withCanScheduleExactAlarms(current, refreshedCanExact)
            }
        }
    }

enum class QuickReplyMutationOperation {
    ADD,
    EDIT,
    DELETE,
    REORDER,
    RESET,
}

data class QuickReplyPersistenceError(
    val id: Long,
    val operation: QuickReplyMutationOperation,
)

@StringRes
fun quickReplyPersistenceErrorRes(operation: QuickReplyMutationOperation): Int =
    when (operation) {
        QuickReplyMutationOperation.ADD -> DesignSystemR.string.quick_reply_persistence_error_add
        QuickReplyMutationOperation.EDIT -> DesignSystemR.string.quick_reply_persistence_error_edit
        QuickReplyMutationOperation.DELETE -> DesignSystemR.string.quick_reply_persistence_error_delete
        QuickReplyMutationOperation.REORDER -> DesignSystemR.string.quick_reply_persistence_error_reorder
        QuickReplyMutationOperation.RESET -> DesignSystemR.string.quick_reply_persistence_error_reset
    }

/**
 * Reusable ViewModel delegate that observes and mutates custom quick reply templates in [uiState],
 * persisting changes via [store] on [ioDispatcher] or falling back to in-memory validation when
 * [store] is `null`.
 */
@Suppress("LongParameterList")
class QuickReplyTemplatesController<T>(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val store: CustomQuickRepliesStore?,
    private val uiState: MutableStateFlow<T>,
    private val readTemplates: (T) -> List<String>,
    private val withTemplates: (T, List<String>) -> T,
    private val canMutate: (T) -> Boolean = { true },
    private val onPersistenceError: ((QuickReplyPersistenceError) -> Unit)? = null,
    private val onMutationSucceeded: (() -> Unit)? = null,
) {
    private val nextErrorId = AtomicLong(1L)

    @Volatile
    private var lastFailedAction: (() -> Unit)? = null

    fun observe() {
        val activeStore = store ?: return
        scope.launch {
            activeStore
                .observeTemplates()
                .flowOn(ioDispatcher)
                .catch { emit(QuickReplyDefaults.DEFAULT_TEMPLATES) }
                .collect { templates ->
                    uiState.update { current ->
                        if (readTemplates(current) == templates) {
                            current
                        } else {
                            withTemplates(current, templates)
                        }
                    }
                }
        }
    }

    fun addTemplate(rawText: String) {
        launchPersistenceMutation(
            operation = QuickReplyMutationOperation.ADD,
            retryAction = { addTemplate(rawText) },
        ) {
            val result =
                store?.let { activeStore ->
                    withContext(ioDispatcher) { activeStore.addTemplate(rawText) }
                } ?: CustomQuickRepliesStore.validateAndAdd(readTemplates(uiState.value), rawText)
            if (result.isSuccess) result.templates else null
        }
    }

    fun editTemplate(
        index: Int,
        newText: String,
    ) {
        launchPersistenceMutation(
            operation = QuickReplyMutationOperation.EDIT,
            retryAction = { editTemplate(index = index, newText = newText) },
        ) {
            val result =
                store?.let { activeStore ->
                    withContext(ioDispatcher) { activeStore.updateTemplate(index = index, rawText = newText) }
                } ?: CustomQuickRepliesStore.validateAndUpdate(readTemplates(uiState.value), index, newText)
            if (result.isSuccess) result.templates else null
        }
    }

    fun deleteTemplate(index: Int) {
        launchPersistenceMutation(
            operation = QuickReplyMutationOperation.DELETE,
            retryAction = { deleteTemplate(index) },
        ) {
            store?.let { activeStore ->
                withContext(ioDispatcher) { activeStore.deleteTemplate(index) }
            } ?: readTemplates(uiState.value).filterIndexed { i, _ -> i != index }
        }
    }

    fun reorderTemplate(
        fromIndex: Int,
        toIndex: Int,
    ) {
        launchPersistenceMutation(
            operation = QuickReplyMutationOperation.REORDER,
            retryAction = { reorderTemplate(fromIndex = fromIndex, toIndex = toIndex) },
        ) {
            val result =
                store?.let { activeStore ->
                    withContext(ioDispatcher) {
                        activeStore.reorderTemplate(fromIndex = fromIndex, toIndex = toIndex)
                    }
                } ?: CustomQuickRepliesStore.validateAndReorder(
                    readTemplates(uiState.value),
                    fromIndex,
                    toIndex,
                )
            if (result.isSuccess) result.templates else null
        }
    }

    fun resetToDefaults() {
        launchPersistenceMutation(
            operation = QuickReplyMutationOperation.RESET,
            retryAction = { resetToDefaults() },
        ) {
            store?.let { activeStore ->
                withContext(ioDispatcher) { activeStore.resetToDefaults() }
            } ?: QuickReplyDefaults.DEFAULT_TEMPLATES
        }
    }

    fun retryLastFailedMutation() {
        val action = lastFailedAction ?: return
        action()
    }

    fun clearLastFailedMutation() {
        lastFailedAction = null
    }

    private fun launchPersistenceMutation(
        operation: QuickReplyMutationOperation,
        retryAction: () -> Unit,
        block: suspend () -> List<String>?,
    ) {
        if (!canMutate(uiState.value)) return
        scope.launch {
            runCatching {
                block()
            }.onSuccess { updatedTemplates ->
                lastFailedAction = null
                onMutationSucceeded?.invoke()
                if (updatedTemplates != null) {
                    uiState.update { withTemplates(it, updatedTemplates) }
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                lastFailedAction = retryAction
                onPersistenceError?.invoke(
                    QuickReplyPersistenceError(
                        id = nextErrorId.getAndIncrement(),
                        operation = operation,
                    ),
                )
            }
        }
    }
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
        fun toUiText(): ComposeUiText {
            val names =
                unreadableAttachments
                    .map { item ->
                        val sanitized = sanitizeAttachmentDisplayNameOrNull(item.displayName)
                        if (sanitized != null) {
                            ComposeUiText.Plain(sanitized)
                        } else {
                            ComposeUiText.Resource(R.string.compose_attachment_default_name)
                        }
                    }.distinct()
            return if (names.isEmpty()) {
                ComposeUiText.Resource(R.string.compose_attachment_unreadable_generic_error)
            } else {
                ComposeUiText.PluralResource(
                    resId = R.plurals.compose_attachment_unreadable_named_error,
                    quantity = names.size,
                    args = listOf(names.size, ComposeUiText.Combined(names, separator = ", ")),
                )
            }
        }

        fun formatErrorMessage(context: Context): String = toUiText().resolve(context)

        fun formatErrorMessage(resources: Resources): String {
            val names =
                unreadableAttachments
                    .map { item ->
                        sanitizeAttachmentDisplayNameOrNull(item.displayName)
                            ?: resources.getString(R.string.compose_attachment_default_name)
                    }.distinct()
            return if (names.isEmpty()) {
                resources.getString(R.string.compose_attachment_unreadable_generic_error)
            } else {
                resources.getQuantityString(
                    R.plurals.compose_attachment_unreadable_named_error,
                    names.size,
                    names.size,
                    names.joinToString(", "),
                )
            }
        }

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

        private fun sanitizeAttachmentDisplayNameOrNull(rawName: String): String? {
            val trimmed = rawName.trim()
            if (trimmed.isEmpty()) return null
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower.startsWith("content://") || lower.startsWith("file://")) {
                return null
            }
            return trimmed
        }

        private fun sanitizeAttachmentDisplayName(rawName: String): String = sanitizeAttachmentDisplayNameOrNull(rawName) ?: "attachment"
    }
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
        val parsedUri = runCatching { attachment.uri.toUri() }.getOrNull()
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
 * Backwards-compatible alias for [com.mysmsapp.privatesms.core.common.SmsSegmentWarningLevel].
 */
typealias SmsSegmentWarningLevel = com.mysmsapp.privatesms.core.common.SmsSegmentWarningLevel

/**
 * Determines whether an SMS draft triggers a segment-count or encoding warning.
 */
fun resolveSmsSegmentWarningLevel(metrics: SmsSegmentMetrics): SmsSegmentWarningLevel =
    com.mysmsapp.privatesms.core.common.resolveSmsSegmentWarningLevel(
        charCount = metrics.charCount,
        segmentCount = metrics.segmentCount,
        isUcs2 = metrics.encoding == SmsEncoding.UCS_2,
    )

/**
 * Converts a UI [StagedPhotoTransform] into a [DraftMmsPhotoEditRequest] and delegates
 * transformation and encrypted re-staging to [DraftMmsPhotoEditor.transformAndRestagePhoto].
 */
suspend fun transformAndRestageStagedPhoto(
    sourceUri: String,
    transform: StagedPhotoTransform,
    draftMmsAttachmentStore: DraftMmsAttachmentStore,
    attachmentUriLoader: MmsAttachmentUriLoader? = null,
): DraftMmsAttachment? {
    val request =
        DraftMmsPhotoEditRequest(
            rotationDegrees = transform.normalizedRotationDegrees,
            cropRect =
                DraftMmsPhotoCropRect(
                    left = transform.cropRect.left,
                    top = transform.cropRect.top,
                    right = transform.cropRect.right,
                    bottom = transform.cropRect.bottom,
                ),
        )
    return DraftMmsPhotoEditor.transformAndRestagePhoto(
        sourceUri = sourceUri,
        request = request,
        draftMmsAttachmentStore = draftMmsAttachmentStore,
        attachmentUriLoader = attachmentUriLoader,
    )
}
