package com.mysmsapp.privatesms.feature.scheduler

import androidx.lifecycle.SavedStateHandle
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class ActionSheetMode {
    ACTIONS,
    EDIT,
    DUPLICATE,
}

enum class PendingEditDiscardTarget {
    BACK_TO_ACTIONS,
    DISMISS_SHEET,
}

enum class ReschedulePreset {
    KEEP_CURRENT,
    PLUS_15_MIN,
    PLUS_1_HOUR,
    TOMORROW_MORNING,
    CUSTOM,
}

enum class SchedulerPendingActionType {
    CANCEL,
    SEND_NOW,
    SKIP_NEXT,
}

@Serializable
data class SchedulerPendingActionConfirmation(
    val scheduleUuid: String,
    val actionType: SchedulerPendingActionType,
)

data class SchedulerSheetHostState(
    val activeSheetUuid: String? = null,
    val editingUuid: String? = null,
    val needsAttentionSheetUuid: String? = null,
    val pendingConfirmation: SchedulerPendingActionConfirmation? = null,
) {
    val pendingCancelUuid: String?
        get() =
            pendingConfirmation
                ?.takeIf { it.actionType == SchedulerPendingActionType.CANCEL }
                ?.scheduleUuid
}

@Serializable
data class SchedulerActionSheetDraftState(
    val scheduleUuid: String = "",
    val openedDirectlyInEditMode: Boolean = false,
    val mode: ActionSheetMode = ActionSheetMode.ACTIONS,
    val showCancelConfirmDialog: Boolean = false,
    val pendingActionConfirmation: SchedulerPendingActionType? = null,
    val showDatePicker: Boolean = false,
    val showTimePicker: Boolean = false,
    val draftBody: String = "",
    val bodyDirty: Boolean = false,
    val submitAttempted: Boolean = false,
    val initialFormPreset: ReschedulePreset = ReschedulePreset.KEEP_CURRENT,
    val selectedPreset: ReschedulePreset = ReschedulePreset.KEEP_CURRENT,
    val customEpochMillis: Long? = null,
    val selectedSubId: Int? = null,
    val simSelectionChanged: Boolean = false,
    val selectedRecurrenceRule: String? = null,
    val recurrenceSelectionChanged: Boolean = false,
    val selectedRecurrenceEndEpochMillis: Long? = null,
    val selectedRecurrenceMaxOccurrences: Int? = null,
    val recurrenceEndRulesChanged: Boolean = false,
    val askBeforeSending: Boolean = false,
    val askBeforeSendingChanged: Boolean = false,
    val showPastTimeError: Boolean = false,
    val pendingDiscardTarget: PendingEditDiscardTarget? = null,
    val isOptionsExpanded: Boolean? = null,
) {
    internal fun resetForForm(
        target: ScheduledMessageActionSheetTarget,
        defaultPreset: ReschedulePreset,
        nextMode: ActionSheetMode = mode,
    ): SchedulerActionSheetDraftState =
        copy(
            mode = nextMode,
            draftBody = target.bodyText,
            bodyDirty = false,
            submitAttempted = false,
            initialFormPreset = defaultPreset,
            selectedPreset = defaultPreset,
            customEpochMillis = null,
            selectedSubId = target.subId,
            simSelectionChanged = false,
            selectedRecurrenceRule = target.recurrenceRule,
            recurrenceSelectionChanged = false,
            selectedRecurrenceEndEpochMillis = target.recurrenceEndEpochMillis,
            selectedRecurrenceMaxOccurrences = target.recurrenceMaxOccurrences,
            recurrenceEndRulesChanged = false,
            askBeforeSending = target.askBeforeSending,
            askBeforeSendingChanged = false,
            showPastTimeError = false,
            pendingDiscardTarget = null,
            isOptionsExpanded = null,
        )

    companion object {
        internal fun fromTarget(
            target: ScheduledMessageActionSheetTarget,
            openDirectlyInEditMode: Boolean,
        ): SchedulerActionSheetDraftState =
            SchedulerActionSheetDraftState(
                scheduleUuid = target.scheduleUuid,
                openedDirectlyInEditMode = openDirectlyInEditMode,
                mode = if (openDirectlyInEditMode) ActionSheetMode.EDIT else ActionSheetMode.ACTIONS,
                draftBody = target.bodyText,
                selectedSubId = target.subId,
                selectedRecurrenceRule = target.recurrenceRule,
                selectedRecurrenceEndEpochMillis = target.recurrenceEndEpochMillis,
                selectedRecurrenceMaxOccurrences = target.recurrenceMaxOccurrences,
                askBeforeSending = target.askBeforeSending,
            )
    }
}

internal object SchedulerSheetSavedStateCodec {
    private const val KEY_ACTIVE_SHEET_UUID = "scheduler_active_sheet_uuid"
    private const val KEY_EDITING_UUID = "scheduler_editing_uuid"
    private const val KEY_NEEDS_ATTENTION_SHEET_UUID = "scheduler_needs_attention_sheet_uuid"
    private const val KEY_PENDING_CANCEL_UUID = "scheduler_pending_cancel_uuid"
    private const val KEY_PENDING_ACTION_UUID = "scheduler_pending_action_uuid"
    private const val KEY_PENDING_ACTION_TYPE = "scheduler_pending_action_type"
    private const val KEY_ACTION_SHEET_DRAFT_JSON = "scheduler_action_sheet_draft_json"

    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    fun restoreHostState(savedStateHandle: SavedStateHandle): SchedulerSheetHostState {
        val pendingActionUuid = savedStateHandle.get<String>(KEY_PENDING_ACTION_UUID)?.takeIf { it.isNotBlank() }
        val pendingActionType =
            savedStateHandle
                .get<String>(KEY_PENDING_ACTION_TYPE)
                ?.let { raw -> SchedulerPendingActionType.entries.firstOrNull { it.name == raw } }
        val legacyCancelUuid = savedStateHandle.get<String>(KEY_PENDING_CANCEL_UUID)?.takeIf { it.isNotBlank() }
        val pendingConfirmation =
            when {
                pendingActionUuid != null && pendingActionType != null ->
                    SchedulerPendingActionConfirmation(
                        scheduleUuid = pendingActionUuid,
                        actionType = pendingActionType,
                    )
                legacyCancelUuid != null ->
                    SchedulerPendingActionConfirmation(
                        scheduleUuid = legacyCancelUuid,
                        actionType = SchedulerPendingActionType.CANCEL,
                    )
                else -> null
            }
        return SchedulerSheetHostState(
            activeSheetUuid = savedStateHandle.get<String>(KEY_ACTIVE_SHEET_UUID)?.takeIf { it.isNotBlank() },
            editingUuid = savedStateHandle.get<String>(KEY_EDITING_UUID)?.takeIf { it.isNotBlank() },
            needsAttentionSheetUuid =
                savedStateHandle.get<String>(KEY_NEEDS_ATTENTION_SHEET_UUID)?.takeIf { it.isNotBlank() },
            pendingConfirmation = pendingConfirmation,
        )
    }

    fun saveHostState(
        savedStateHandle: SavedStateHandle,
        state: SchedulerSheetHostState,
    ) {
        putOrRemove(savedStateHandle, KEY_ACTIVE_SHEET_UUID, state.activeSheetUuid)
        putOrRemove(savedStateHandle, KEY_EDITING_UUID, state.editingUuid)
        putOrRemove(savedStateHandle, KEY_NEEDS_ATTENTION_SHEET_UUID, state.needsAttentionSheetUuid)
        putOrRemove(savedStateHandle, KEY_PENDING_ACTION_UUID, state.pendingConfirmation?.scheduleUuid)
        putOrRemove(savedStateHandle, KEY_PENDING_ACTION_TYPE, state.pendingConfirmation?.actionType?.name)
        savedStateHandle.remove<String>(KEY_PENDING_CANCEL_UUID)
    }

    fun restoreDraft(savedStateHandle: SavedStateHandle): SchedulerActionSheetDraftState? {
        val raw = savedStateHandle.get<String>(KEY_ACTION_SHEET_DRAFT_JSON) ?: return null
        val decoded = runCatching { json.decodeFromString<SchedulerActionSheetDraftState>(raw) }.getOrNull()
        if (decoded == null) {
            savedStateHandle.remove<String>(KEY_ACTION_SHEET_DRAFT_JSON)
        }
        return decoded
    }

    fun saveDraft(
        savedStateHandle: SavedStateHandle,
        draft: SchedulerActionSheetDraftState?,
    ) {
        if (draft == null) {
            savedStateHandle.remove<String>(KEY_ACTION_SHEET_DRAFT_JSON)
        } else {
            savedStateHandle[KEY_ACTION_SHEET_DRAFT_JSON] = json.encodeToString(draft)
        }
    }

    private fun putOrRemove(
        savedStateHandle: SavedStateHandle,
        key: String,
        value: String?,
    ) {
        if (value.isNullOrBlank()) {
            savedStateHandle.remove<String>(key)
        } else {
            savedStateHandle[key] = value
        }
    }
}

@Suppress("TooManyFunctions")
internal class SchedulerSheetStateController(
    private val savedStateHandle: SavedStateHandle,
) {
    private val hostStateInternal =
        kotlinx.coroutines.flow.MutableStateFlow(SchedulerSheetSavedStateCodec.restoreHostState(savedStateHandle))
    val hostState: kotlinx.coroutines.flow.StateFlow<SchedulerSheetHostState> = hostStateInternal
    private val draftStateInternal =
        kotlinx.coroutines.flow.MutableStateFlow(SchedulerSheetSavedStateCodec.restoreDraft(savedStateHandle))
    val draftState: kotlinx.coroutines.flow.StateFlow<SchedulerActionSheetDraftState?> = draftStateInternal

    fun onInitialSelectedScheduleUuid(scheduleUuid: String?) {
        val candidate = scheduleUuid?.takeIf { it.isNotBlank() } ?: return
        if (hostStateInternal.value.activeSheetUuid == candidate) return
        openActionSheet(candidate)
    }

    fun openActionSheet(scheduleUuid: String) {
        val currentDraft = draftStateInternal.value
        if (currentDraft != null && (currentDraft.scheduleUuid != scheduleUuid || currentDraft.openedDirectlyInEditMode)) {
            updateDraft(null)
        }
        hostStateInternal.value =
            hostStateInternal.value.copy(activeSheetUuid = scheduleUuid).also {
                SchedulerSheetSavedStateCodec.saveHostState(savedStateHandle, it)
            }
    }

    fun dismissActionSheet() {
        hostStateInternal.value =
            hostStateInternal.value.copy(activeSheetUuid = null).also {
                SchedulerSheetSavedStateCodec.saveHostState(savedStateHandle, it)
            }
        updateDraft(null)
    }

    fun openInlineEdit(scheduleUuid: String) {
        val currentDraft = draftStateInternal.value
        if (currentDraft != null && (currentDraft.scheduleUuid != scheduleUuid || !currentDraft.openedDirectlyInEditMode)) {
            updateDraft(null)
        }
        hostStateInternal.value =
            hostStateInternal.value.copy(editingUuid = scheduleUuid, needsAttentionSheetUuid = null).also {
                SchedulerSheetSavedStateCodec.saveHostState(savedStateHandle, it)
            }
    }

    fun dismissInlineEdit() {
        hostStateInternal.value =
            hostStateInternal.value.copy(editingUuid = null).also {
                SchedulerSheetSavedStateCodec.saveHostState(savedStateHandle, it)
            }
        updateDraft(null)
    }

    fun openNeedsAttentionSheet(scheduleUuid: String) {
        hostStateInternal.value =
            hostStateInternal.value.copy(needsAttentionSheetUuid = scheduleUuid).also {
                SchedulerSheetSavedStateCodec.saveHostState(savedStateHandle, it)
            }
    }

    fun dismissNeedsAttentionSheet() {
        hostStateInternal.value =
            hostStateInternal.value.copy(needsAttentionSheetUuid = null).also {
                SchedulerSheetSavedStateCodec.saveHostState(savedStateHandle, it)
            }
    }

    fun requestActionConfirmation(
        scheduleUuid: String,
        actionType: SchedulerPendingActionType,
    ) {
        val current = hostStateInternal.value
        hostStateInternal.value =
            current
                .copy(
                    pendingConfirmation =
                        SchedulerPendingActionConfirmation(
                            scheduleUuid = scheduleUuid,
                            actionType = actionType,
                        ),
                    needsAttentionSheetUuid =
                        if (current.needsAttentionSheetUuid == scheduleUuid) null else current.needsAttentionSheetUuid,
                ).also {
                    SchedulerSheetSavedStateCodec.saveHostState(savedStateHandle, it)
                }
    }

    fun dismissActionConfirmation() {
        hostStateInternal.value =
            hostStateInternal.value.copy(pendingConfirmation = null).also {
                SchedulerSheetSavedStateCodec.saveHostState(savedStateHandle, it)
            }
    }

    fun requestCancelConfirmation(scheduleUuid: String) = requestActionConfirmation(scheduleUuid, SchedulerPendingActionType.CANCEL)

    fun dismissCancelConfirmation() = dismissActionConfirmation()

    fun updateDraft(draft: SchedulerActionSheetDraftState?) {
        draftStateInternal.value = draft
        SchedulerSheetSavedStateCodec.saveDraft(savedStateHandle, draft)
    }

    fun clearAllSheets() {
        hostStateInternal.value =
            SchedulerSheetHostState().also {
                SchedulerSheetSavedStateCodec.saveHostState(savedStateHandle, it)
            }
        updateDraft(null)
    }
}
