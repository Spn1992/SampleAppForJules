@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.UnsavedChangesDiscardDialog
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeAudienceScope
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeReplyLogEntry
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeScheduleRule
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeStatus
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

private val AWAY_MODE_EXPIRY_DATE_TIME_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

internal fun formatAwayModeTimestamp(
    epochMillis: Long,
    locale: Locale = Locale.getDefault(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    val formatter =
        AWAY_MODE_EXPIRY_DATE_TIME_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter
                .ofLocalizedDateTime(FormatStyle.SHORT, FormatStyle.SHORT)
                .withLocale(targetLocale)
        }
    return Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .format(formatter)
}

object AwayModeTestTags {
    const val CARD = "settings_away_mode_card"
    const val ENABLE_SWITCH = "settings_away_mode_enable_switch"
    const val SCHEDULE_STATUS_BANNER = "settings_away_mode_schedule_status_banner"
    const val COST_NOTICE = "settings_away_mode_cost_notice"
    const val COST_DIALOG = "settings_away_mode_cost_dialog"
    const val COST_DIALOG_CONFIRM = "settings_away_mode_cost_dialog_confirm"
    const val COST_DIALOG_CANCEL = "settings_away_mode_cost_dialog_cancel"
    const val MESSAGE_INPUT = "settings_away_mode_message_input"
    const val MESSAGE_SAVE_BUTTON = "settings_away_mode_message_save_button"
    const val MESSAGE_RESET_BUTTON = "settings_away_mode_message_reset_button"
    const val EXPIRY_MANUAL = "settings_away_mode_expiry_manual"
    const val EXPIRY_CUSTOM = "settings_away_mode_expiry_custom"
    const val EXPIRY_ACTIVE_STATUS = "settings_away_mode_expiry_active_status"
    const val EXPIRY_CLEAR_BUTTON = "settings_away_mode_expiry_clear_button"
    const val EXPIRY_CUSTOM_DIALOG = "settings_away_mode_expiry_custom_dialog"
    const val EXPIRY_CUSTOM_INPUT = "settings_away_mode_expiry_custom_input"
    const val EXPIRY_CUSTOM_ERROR = "settings_away_mode_expiry_custom_error"
    const val EXPIRY_CUSTOM_CONFIRM = "settings_away_mode_expiry_custom_confirm"
    const val EXCLUSION_INPUT = "settings_away_mode_exclusion_input"
    const val EXCLUSION_ERROR = "settings_away_mode_exclusion_error"
    const val EXCLUSION_PICK_CONTACT_BUTTON = "settings_away_mode_exclusion_pick_contact_button"
    const val EXCLUSION_ADD_BUTTON = "settings_away_mode_exclusion_add_button"
    const val MULTI_NUMBER_PICKER_DIALOG = "settings_away_mode_multi_number_picker_dialog"
    const val MULTI_NUMBER_PICKER_OPTION_PREFIX = "settings_away_mode_multi_number_option"
    const val ROAMING_SWITCH = "settings_away_mode_roaming_switch"
    const val SAFETY_SUMMARY = "settings_away_mode_safety_summary"
    const val CONFIG_DISCLOSURE_TOGGLE = "settings_away_mode_config_disclosure_toggle"
    const val PRESET_DISCARD_DIALOG = "settings_away_mode_preset_discard_dialog"
    const val PRESET_DISCARD_CONFIRM_BUTTON = "settings_away_mode_preset_discard_confirm_button"
    const val PRESET_DISCARD_KEEP_BUTTON = "settings_away_mode_preset_discard_keep_button"
    const val BACK_DISCARD_DIALOG = "settings_away_mode_back_discard_dialog"
    const val BACK_DISCARD_CONFIRM_BUTTON = "settings_away_mode_back_discard_confirm_button"
    const val BACK_DISCARD_KEEP_BUTTON = "settings_away_mode_back_discard_keep_button"
    const val SCHEDULES_SECTION = "settings_away_mode_schedules_section"
    const val SCHEDULES_EMPTY = "settings_away_mode_schedules_empty"
    const val SCHEDULES_LIMIT_NOTICE = "settings_away_mode_schedules_limit_notice"
    const val SCHEDULE_ADD_BUTTON = "settings_away_mode_schedule_add_button"
    const val SCHEDULE_EDITOR_DIALOG = "settings_away_mode_schedule_editor_dialog"
    const val SCHEDULE_EDITOR_LABEL_INPUT = "settings_away_mode_schedule_editor_label_input"
    const val SCHEDULE_EDITOR_START_BUTTON = "settings_away_mode_schedule_editor_start_button"
    const val SCHEDULE_EDITOR_END_BUTTON = "settings_away_mode_schedule_editor_end_button"
    const val SCHEDULE_EDITOR_TIME_PANEL = "settings_away_mode_schedule_editor_time_panel"
    const val SCHEDULE_EDITOR_TIME_DONE_BUTTON = "settings_away_mode_schedule_editor_time_done_button"
    const val SCHEDULE_EDITOR_SAVE_BUTTON = "settings_away_mode_schedule_editor_save_button"
    const val SCHEDULE_EDITOR_CANCEL_BUTTON = "settings_away_mode_schedule_editor_cancel_button"
    const val SCHEDULE_EDITOR_DISCARD_DIALOG = "settings_away_mode_schedule_editor_discard_dialog"
    const val SCHEDULE_EDITOR_DISCARD_CONFIRM_BUTTON = "settings_away_mode_schedule_editor_discard_confirm_button"
    const val SCHEDULE_EDITOR_DISCARD_KEEP_BUTTON = "settings_away_mode_schedule_editor_discard_keep_button"
    const val SCHEDULE_EDITOR_MIN_DAY_HINT = "settings_away_mode_schedule_editor_min_day_hint"
    const val SCHEDULE_EDITOR_OVERNIGHT_HINT = "settings_away_mode_schedule_editor_overnight_hint"
    const val SCHEDULE_EDITOR_ALL_DAY_HINT = "settings_away_mode_schedule_editor_all_day_hint"
    const val REPLY_LOG_SECTION = "settings_away_mode_reply_log_section"
    const val REPLY_LOG_EMPTY = "settings_away_mode_reply_log_empty"
    const val REPLY_LOG_CLEAR_BUTTON = "settings_away_mode_reply_log_clear_button"

    fun presetOption(preset: AwayModePreset): String = "settings_away_mode_preset_${preset.storageKey}"

    fun expiryDurationOption(minutes: Int): String = "settings_away_mode_expiry_$minutes"

    fun audienceOption(scope: AwayModeAudienceScope): String = "settings_away_mode_audience_${scope.storageKey}"

    fun cooldownOption(minutes: Int): String = "settings_away_mode_cooldown_$minutes"

    fun exclusionRemoveButton(entry: String): String = "settings_away_mode_exclusion_remove_$entry"

    fun simToggle(subscriptionId: Int): String = "settings_away_mode_sim_toggle_$subscriptionId"

    fun scheduleRow(ruleId: String): String = "settings_away_mode_schedule_row_$ruleId"

    fun scheduleToggle(ruleId: String): String = "settings_away_mode_schedule_toggle_$ruleId"

    fun scheduleEditButton(ruleId: String): String = "settings_away_mode_schedule_edit_$ruleId"

    fun scheduleDeleteButton(ruleId: String): String = "settings_away_mode_schedule_delete_$ruleId"

    fun scheduleEditorPreset(preset: AwayModePreset): String = "settings_away_mode_schedule_editor_preset_${preset.storageKey}"

    fun scheduleEditorDay(day: DayOfWeek): String = "settings_away_mode_schedule_editor_day_${day.value}"

    fun replyLogEntry(index: Int): String = "settings_away_mode_reply_log_entry_$index"
}

@Composable
@Suppress("LongParameterList", "LongMethod")
internal fun SettingsAwayModeCard(
    settings: AwayModeSettings,
    activeSims: List<ActiveSimSlot>,
    onToggleEnabled: (Boolean) -> Unit,
    onConfirmCarrierCostAndEnable: () -> Unit,
    onSelectPreset: (AwayModePreset) -> Unit,
    onSavePresetMessage: (AwayModePreset, String) -> Unit,
    onSetExpiryDurationMinutes: (Int?) -> Unit,
    onSelectAudienceScope: (AwayModeAudienceScope) -> Unit,
    onAddDoNotReplyExclusion: (String) -> Unit,
    onRemoveDoNotReplyExclusion: (String) -> Unit,
    onSelectCooldownMinutes: (Int) -> Unit,
    onTogglePauseWhileRoaming: (Boolean) -> Unit,
    onToggleSimEnabled: (subscriptionId: Int, enabled: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    replyLog: List<AwayModeReplyLogEntry> = emptyList(),
    onUpsertScheduleRule: (AwayModeScheduleRule) -> Unit = {},
    onConfirmCarrierCostAndUpsertScheduleRule: (AwayModeScheduleRule) -> Unit = {},
    onToggleScheduleRuleEnabled: (ruleId: String, enabled: Boolean) -> Unit = { _, _ -> },
    onConfirmCarrierCostAndEnableScheduleRule: (ruleId: String) -> Unit = {},
    onDeleteScheduleRule: (ruleId: String) -> Unit = {},
    onClearReplyLog: () -> Unit = {},
    onUnsavedChangesChanged: (Boolean) -> Unit = {},
    pickedExclusionEvent: AwayModePickedExclusionEvent? = null,
    onPickExclusionContactClick: () -> Unit = {},
    onPickedExclusionEventConsumed: (Long) -> Unit = {},
    nowEpochMillis: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
) {
    FlagSecureScreenEffect(enabled = true)
    var pendingCarrierCostAction by rememberSaveable(stateSaver = PendingCarrierCostActionSaver) {
        mutableStateOf<PendingCarrierCostAction?>(null)
    }
    var showCustomExpiryDialog by rememberSaveable { mutableStateOf(false) }
    var showScheduleEditorDialog by rememberSaveable { mutableStateOf(false) }
    var editingScheduleRule by rememberSaveable(stateSaver = AwayModeScheduleRuleSaver) {
        mutableStateOf<AwayModeScheduleRule?>(null)
    }
    var pendingPresetSwitch by rememberSaveable(stateSaver = AwayModePresetSaver) {
        mutableStateOf<AwayModePreset?>(null)
    }
    val awayModeStatus = settings.resolveStatus(nowEpochMillis = nowEpochMillis, zoneId = zoneId)
    val shouldAutoExpandConfig = shouldAutoExpandAwayModeConfig(settings = settings, status = awayModeStatus)
    var isConfigurationExpanded by rememberSaveable { mutableStateOf(shouldAutoExpandConfig) }
    LaunchedEffect(shouldAutoExpandConfig) {
        if (shouldAutoExpandConfig) {
            isConfigurationExpanded = true
        }
    }
    val expiryChoiceState = rememberAwayModeExpiryChoiceState(settings.expiresAtEpochMillis)
    val activeExpiryChoice = expiryChoiceState.activeChoiceFor(settings.expiresAtEpochMillis)
    val persistedMessage = settings.messageForPreset(settings.activePreset)
    var messageDraft by rememberSaveable(settings.activePreset, persistedMessage) {
        mutableStateOf(persistedMessage)
    }
    var exclusionDraft by rememberSaveable { mutableStateOf("") }
    var exclusionErrorOutcome by rememberSaveable(stateSaver = AwayModeExclusionAddOutcomeSaver) {
        mutableStateOf<AwayModeExclusionAddOutcome?>(null)
    }
    val latestOnPickedExclusionEventConsumed by rememberUpdatedState(onPickedExclusionEventConsumed)
    LaunchedEffect(pickedExclusionEvent?.id) {
        val event = pickedExclusionEvent ?: return@LaunchedEffect
        latestOnPickedExclusionEventConsumed(event.id)
    }
    val isMessageDraftDirty = messageDraft.trim() != persistedMessage.trim()
    val hasUnsavedChanges = isMessageDraftDirty || exclusionDraft.trim().isNotEmpty()
    val latestOnUnsavedChangesChanged by rememberUpdatedState(onUnsavedChangesChanged)

    LaunchedEffect(hasUnsavedChanges) {
        latestOnUnsavedChangesChanged(hasUnsavedChanges)
    }
    DisposableEffect(Unit) {
        onDispose { latestOnUnsavedChangesChanged(false) }
    }

    SettingsCardSurface(
        modifier = modifier.testTag(AwayModeTestTags.CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AwayModeScheduleStatusBanner(
                status = awayModeStatus,
                zoneId = zoneId,
            )

            val enableSwitchCd = stringResource(R.string.settings_auto_reply_enable_switch_cd)
            SettingsToggleRow(
                title = stringResource(R.string.settings_auto_reply_enable_title),
                subtitle = stringResource(R.string.settings_auto_reply_enable_subtitle),
                checked = settings.isEnabled,
                onCheckedChange = { desired ->
                    if (desired && !settings.carrierCostAcknowledged) {
                        pendingCarrierCostAction = PendingCarrierCostAction.EnableManual
                    } else {
                        onToggleEnabled(desired)
                    }
                },
                modifier =
                    Modifier
                        .testTag(AwayModeTestTags.ENABLE_SWITCH)
                        .semantics { contentDescription = enableSwitchCd },
            )

            Surface(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(AwayModeTestTags.COST_NOTICE),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    text = stringResource(R.string.settings_auto_reply_cost_notice),
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }

            if (!shouldAutoExpandConfig) {
                AwayModeConfigDisclosureButton(
                    isExpanded = isConfigurationExpanded,
                    onToggle = { isConfigurationExpanded = !isConfigurationExpanded },
                )
            }

            if (shouldAutoExpandConfig || isConfigurationExpanded) {
                AwayModeConfigurationSections(
                    settings = settings,
                    activeSims = activeSims,
                    activeExpiryChoice = activeExpiryChoice,
                    persistedMessage = persistedMessage,
                    messageDraft = messageDraft,
                    exclusionDraft = exclusionDraft,
                    exclusionErrorMessage = awayModeExclusionErrorMessage(exclusionErrorOutcome),
                    onSelectPreset = { targetPreset ->
                        handlePresetSelection(
                            activePreset = settings.activePreset,
                            targetPreset = targetPreset,
                            isMessageDraftDirty = isMessageDraftDirty,
                            onSelectPreset = onSelectPreset,
                            onRequestDiscardConfirm = { pendingPresetSwitch = it },
                        )
                    },
                    onMessageDraftChange = { updated ->
                        messageDraft = updated.take(AwayModeSettings.MAX_REPLY_MESSAGE_LENGTH)
                    },
                    onSavePresetMessage = { onSavePresetMessage(settings.activePreset, messageDraft) },
                    onResetDefault = {
                        val defaultText = settings.activePreset.defaultReplyText
                        messageDraft = defaultText
                        onSavePresetMessage(settings.activePreset, defaultText)
                    },
                    onSetExpiryDurationMinutes = { minutes ->
                        expiryChoiceState.selectDuration(minutes)
                        onSetExpiryDurationMinutes(minutes)
                    },
                    onOpenCustomExpiryDialog = { showCustomExpiryDialog = true },
                    onSelectAudienceScope = onSelectAudienceScope,
                    onExclusionDraftChange = {
                        exclusionDraft = it
                        exclusionErrorOutcome = null
                    },
                    onPickExclusionContactClick = onPickExclusionContactClick,
                    onAddExclusion = {
                        submitExclusionDraft(
                            exclusionDraft = exclusionDraft,
                            existingExclusions = settings.doNotReplyExclusions,
                            onAddDoNotReplyExclusion = onAddDoNotReplyExclusion,
                            onDraftCleared = { exclusionDraft = "" },
                            onOutcomeChanged = { exclusionErrorOutcome = it },
                        )
                    },
                    onRemoveExclusion = onRemoveDoNotReplyExclusion,
                    onSelectCooldownMinutes = onSelectCooldownMinutes,
                    onTogglePauseWhileRoaming = onTogglePauseWhileRoaming,
                    onToggleSimEnabled = onToggleSimEnabled,
                    replyLog = replyLog,
                    onAddScheduleClick = {
                        editingScheduleRule = null
                        showScheduleEditorDialog = true
                    },
                    onEditScheduleClick = { rule ->
                        editingScheduleRule = rule
                        showScheduleEditorDialog = true
                    },
                    onToggleScheduleEnabled = { ruleId, enabled ->
                        if (enabled && !settings.carrierCostAcknowledged) {
                            pendingCarrierCostAction = PendingCarrierCostAction.EnableScheduleRule(ruleId)
                        } else {
                            onToggleScheduleRuleEnabled(ruleId, enabled)
                        }
                    },
                    onDeleteSchedule = onDeleteScheduleRule,
                    onClearReplyLog = onClearReplyLog,
                )
            }
        }
    }

    AwayModeDialogs(
        showCarrierCostDialog = pendingCarrierCostAction != null,
        showCustomExpiryDialog = showCustomExpiryDialog,
        showScheduleEditorDialog = showScheduleEditorDialog,
        editingScheduleRule = editingScheduleRule,
        pendingPresetSwitch = pendingPresetSwitch,
        onConfirmCarrierCost = {
            val action = pendingCarrierCostAction
            pendingCarrierCostAction = null
            dispatchCarrierCostAction(
                action = action,
                onConfirmCarrierCostAndEnable = onConfirmCarrierCostAndEnable,
                onConfirmCarrierCostAndUpsertScheduleRule = onConfirmCarrierCostAndUpsertScheduleRule,
                onConfirmCarrierCostAndEnableScheduleRule = onConfirmCarrierCostAndEnableScheduleRule,
            )
        },
        onDismissCarrierCost = { pendingCarrierCostAction = null },
        onConfirmCustomExpiryMinutes = { minutes ->
            showCustomExpiryDialog = false
            expiryChoiceState.selectCustom()
            onSetExpiryDurationMinutes(minutes)
        },
        onDismissCustomExpiry = { showCustomExpiryDialog = false },
        onSaveScheduleRule = { savedRule ->
            showScheduleEditorDialog = false
            editingScheduleRule = null
            if (savedRule.enabled && !settings.carrierCostAcknowledged) {
                pendingCarrierCostAction = PendingCarrierCostAction.UpsertScheduleRule(savedRule)
            } else {
                onUpsertScheduleRule(savedRule)
            }
        },
        onDismissScheduleEditor = {
            showScheduleEditorDialog = false
            editingScheduleRule = null
        },
        onConfirmPresetSwitch = { targetPreset ->
            pendingPresetSwitch = null
            onSelectPreset(targetPreset)
        },
        onKeepEditingPreset = { pendingPresetSwitch = null },
    )
}

private sealed interface PendingCarrierCostAction {
    data object EnableManual : PendingCarrierCostAction

    data class UpsertScheduleRule(
        val rule: AwayModeScheduleRule,
    ) : PendingCarrierCostAction

    data class EnableScheduleRule(
        val ruleId: String,
    ) : PendingCarrierCostAction
}

@Composable
private fun awayModeExclusionErrorMessage(outcome: AwayModeExclusionAddOutcome?): String? =
    when (outcome) {
        AwayModeExclusionAddOutcome.INVALID ->
            stringResource(R.string.settings_auto_reply_exclusions_error_invalid)
        AwayModeExclusionAddOutcome.DUPLICATE ->
            stringResource(R.string.settings_auto_reply_exclusions_error_duplicate)
        AwayModeExclusionAddOutcome.ADDED,
        null,
        -> null
    }

private fun submitExclusionDraft(
    exclusionDraft: String,
    existingExclusions: List<String>,
    onAddDoNotReplyExclusion: (String) -> Unit,
    onDraftCleared: () -> Unit,
    onOutcomeChanged: (AwayModeExclusionAddOutcome?) -> Unit,
) {
    val validation =
        validateAwayModeExclusionInput(
            rawAddress = exclusionDraft,
            existingExclusions = existingExclusions,
        )
    when (validation.outcome) {
        AwayModeExclusionAddOutcome.ADDED -> {
            onOutcomeChanged(null)
            onAddDoNotReplyExclusion(validation.normalizedEntry ?: exclusionDraft.trim())
            onDraftCleared()
        }
        AwayModeExclusionAddOutcome.DUPLICATE,
        AwayModeExclusionAddOutcome.INVALID,
        -> {
            onOutcomeChanged(validation.outcome)
        }
    }
}

private fun dispatchCarrierCostAction(
    action: PendingCarrierCostAction?,
    onConfirmCarrierCostAndEnable: () -> Unit,
    onConfirmCarrierCostAndUpsertScheduleRule: (AwayModeScheduleRule) -> Unit,
    onConfirmCarrierCostAndEnableScheduleRule: (ruleId: String) -> Unit,
) {
    when (action) {
        PendingCarrierCostAction.EnableManual -> onConfirmCarrierCostAndEnable()
        is PendingCarrierCostAction.UpsertScheduleRule ->
            onConfirmCarrierCostAndUpsertScheduleRule(action.rule)
        is PendingCarrierCostAction.EnableScheduleRule ->
            onConfirmCarrierCostAndEnableScheduleRule(action.ruleId)
        null -> Unit
    }
}

private fun handlePresetSelection(
    activePreset: AwayModePreset,
    targetPreset: AwayModePreset,
    isMessageDraftDirty: Boolean,
    onSelectPreset: (AwayModePreset) -> Unit,
    onRequestDiscardConfirm: (AwayModePreset) -> Unit,
) {
    when {
        targetPreset == activePreset -> Unit
        isMessageDraftDirty -> onRequestDiscardConfirm(targetPreset)
        else -> onSelectPreset(targetPreset)
    }
}

private class AwayModeExpiryChoiceState(
    initialChoice: AwayModeExpiryChoice,
) {
    var selectedChoice by mutableStateOf(initialChoice)
        private set

    fun syncWithPersisted(expiresAtEpochMillis: Long?) {
        if (expiresAtEpochMillis == null) {
            selectedChoice = AwayModeExpiryChoice.Manual
        } else if (selectedChoice is AwayModeExpiryChoice.Manual) {
            selectedChoice = AwayModeExpiryChoice.Custom
        }
    }

    fun activeChoiceFor(expiresAtEpochMillis: Long?): AwayModeExpiryChoice =
        when {
            expiresAtEpochMillis == null -> AwayModeExpiryChoice.Manual
            selectedChoice is AwayModeExpiryChoice.Manual -> AwayModeExpiryChoice.Custom
            else -> selectedChoice
        }

    fun selectDuration(minutes: Int?) {
        selectedChoice =
            if (minutes == null) {
                AwayModeExpiryChoice.Manual
            } else {
                AwayModeExpiryChoice.Preset(minutes)
            }
    }

    fun selectCustom() {
        selectedChoice = AwayModeExpiryChoice.Custom
    }
}

private val AwayModePresetSaver: Saver<AwayModePreset?, String> =
    Saver(
        save = { it?.name.orEmpty() },
        restore = { saved ->
            if (saved.isEmpty()) null else AwayModePreset.entries.firstOrNull { it.name == saved }
        },
    )

private val AwayModeExclusionAddOutcomeSaver: Saver<AwayModeExclusionAddOutcome?, String> =
    Saver(
        save = { it?.name.orEmpty() },
        restore = { saved ->
            if (saved.isEmpty()) null else AwayModeExclusionAddOutcome.entries.firstOrNull { it.name == saved }
        },
    )

private fun encodeScheduleRule(rule: AwayModeScheduleRule): List<Any> =
    listOf(
        rule.id,
        rule.label,
        rule.enabled,
        rule.activeDays.joinToString(",") { it.value.toString() },
        rule.startMinutesOfDay,
        rule.endMinutesOfDay,
        rule.preset.name,
    )

private fun decodeScheduleRule(
    values: List<Any?>,
    offset: Int = 0,
): AwayModeScheduleRule? {
    val id = values.getOrNull(offset) as? String ?: return null
    val label = values.getOrNull(offset + 1) as? String ?: ""
    val enabled = values.getOrNull(offset + 2) as? Boolean ?: true
    val daysRaw = values.getOrNull(offset + 3) as? String ?: ""
    val activeDays =
        daysRaw
            .split(",")
            .mapNotNull { token -> token.toIntOrNull()?.let { runCatching { DayOfWeek.of(it) }.getOrNull() } }
            .toSet()
            .ifEmpty { AwayModeScheduleRule.WEEKDAYS }
    val startMinutes = values.getOrNull(offset + 4) as? Int ?: AwayModeScheduleRule.DEFAULT_START_MINUTES
    val endMinutes = values.getOrNull(offset + 5) as? Int ?: AwayModeScheduleRule.DEFAULT_END_MINUTES
    val presetName = values.getOrNull(offset + 6) as? String
    val preset = AwayModePreset.entries.firstOrNull { it.name == presetName } ?: AwayModePreset.DRIVING
    return AwayModeScheduleRule(
        id = id,
        label = label,
        enabled = enabled,
        activeDays = activeDays,
        startMinutesOfDay = startMinutes,
        endMinutesOfDay = endMinutes,
        preset = preset,
    )
}

private val AwayModeScheduleRuleSaver: Saver<AwayModeScheduleRule?, Any> =
    listSaver(
        save = { rule -> if (rule == null) emptyList() else encodeScheduleRule(rule) },
        restore = { saved -> if (saved.isEmpty()) null else decodeScheduleRule(saved) },
    )

private val PendingCarrierCostActionSaver: Saver<PendingCarrierCostAction?, Any> =
    listSaver(
        save = { action ->
            when (action) {
                null -> emptyList()
                PendingCarrierCostAction.EnableManual -> listOf("MANUAL")
                is PendingCarrierCostAction.EnableScheduleRule -> listOf("ENABLE_RULE", action.ruleId)
                is PendingCarrierCostAction.UpsertScheduleRule ->
                    buildList<Any> {
                        add("UPSERT_RULE")
                        addAll(encodeScheduleRule(action.rule))
                    }
            }
        },
        restore = { saved ->
            when (saved.firstOrNull() as? String) {
                "MANUAL" -> PendingCarrierCostAction.EnableManual
                "ENABLE_RULE" -> (saved.getOrNull(1) as? String)?.let { PendingCarrierCostAction.EnableScheduleRule(it) }
                "UPSERT_RULE" -> decodeScheduleRule(saved, offset = 1)?.let { PendingCarrierCostAction.UpsertScheduleRule(it) }
                else -> null
            }
        },
    )

private val AwayModeExpiryChoiceStateSaver: Saver<AwayModeExpiryChoiceState, Any> =
    listSaver(
        save = { state ->
            when (val choice = state.selectedChoice) {
                AwayModeExpiryChoice.Manual -> listOf("MANUAL")
                AwayModeExpiryChoice.Custom -> listOf("CUSTOM")
                is AwayModeExpiryChoice.Preset -> listOf("PRESET", choice.minutes)
            }
        },
        restore = { saved ->
            val choice =
                when (saved.firstOrNull() as? String) {
                    "CUSTOM" -> AwayModeExpiryChoice.Custom
                    "PRESET" -> (saved.getOrNull(1) as? Int)?.let { AwayModeExpiryChoice.Preset(it) } ?: AwayModeExpiryChoice.Manual
                    else -> AwayModeExpiryChoice.Manual
                }
            AwayModeExpiryChoiceState(initialChoice = choice)
        },
    )

@Composable
private fun rememberAwayModeExpiryChoiceState(expiresAtEpochMillis: Long?): AwayModeExpiryChoiceState {
    val state =
        rememberSaveable(saver = AwayModeExpiryChoiceStateSaver) {
            AwayModeExpiryChoiceState(
                initialChoice =
                    if (expiresAtEpochMillis == null) {
                        AwayModeExpiryChoice.Manual
                    } else {
                        AwayModeExpiryChoice.Custom
                    },
            )
        }
    LaunchedEffect(expiresAtEpochMillis) {
        state.syncWithPersisted(expiresAtEpochMillis)
    }
    return state
}

private fun shouldAutoExpandAwayModeConfig(
    settings: AwayModeSettings,
    status: AwayModeStatus,
): Boolean =
    settings.isEnabled ||
        settings.scheduleRules.any { it.enabled } ||
        status is AwayModeStatus.ScheduledActive ||
        status is AwayModeStatus.SchedulePaused

@Composable
internal fun awayModeSummaryText(
    settings: AwayModeSettings,
    nowEpochMillis: Long,
    zoneId: ZoneId,
): String =
    awayModeSummaryText(
        settings = settings,
        nowEpochMillis = nowEpochMillis,
        zoneId = zoneId,
        resources = LocalResources.current,
        locale = LocalLocale.current.platformLocale,
    )

internal fun awayModeSummaryText(
    settings: AwayModeSettings,
    nowEpochMillis: Long,
    zoneId: ZoneId,
    resources: Resources,
    locale: java.util.Locale,
): String =
    when (val status = settings.resolveStatus(nowEpochMillis = nowEpochMillis, zoneId = zoneId)) {
        is AwayModeStatus.ManualActive ->
            resources.getString(
                R.string.settings_subscreen_auto_reply_summary_on_format,
                resources.getString(awayModePresetLabelRes(status.preset)),
            )
        is AwayModeStatus.ScheduledActive -> {
            val ruleLabel =
                status.rule.label
                    .trim()
                    .ifEmpty { resources.getString(awayModePresetLabelRes(status.rule.preset)) }
            resources.getString(
                R.string.settings_subscreen_auto_reply_summary_scheduled_format,
                ruleLabel,
            )
        }
        is AwayModeStatus.SchedulePaused -> {
            val formattedResumeTime = formatAwayModeTimestamp(status.pausedUntilEpochMillis, locale, zoneId)
            resources.getString(
                R.string.settings_subscreen_auto_reply_summary_paused_format,
                formattedResumeTime,
            )
        }
        is AwayModeStatus.SchedulesArmed ->
            resources.getQuantityString(
                R.plurals.settings_subscreen_auto_reply_summary_armed_count,
                status.enabledCount,
                status.enabledCount,
            )
        AwayModeStatus.Off -> resources.getString(R.string.settings_subscreen_auto_reply_summary_off)
    }

@Composable
private fun AwayModeScheduleStatusBanner(
    status: AwayModeStatus,
    zoneId: ZoneId,
) {
    val locale = LocalLocale.current.platformLocale
    val title: String
    val body: String
    val bannerCd: String
    val containerColor: androidx.compose.ui.graphics.Color
    val contentColor: androidx.compose.ui.graphics.Color

    when (status) {
        is AwayModeStatus.ScheduledActive -> {
            val ruleLabel =
                status.rule.label
                    .trim()
                    .ifEmpty { awayModePresetLabel(status.rule.preset) }
            val formattedEndTime =
                remember(status.windowEndsAtEpochMillis, locale, zoneId) {
                    formatAwayModeTimestamp(status.windowEndsAtEpochMillis, locale, zoneId)
                }
            title = stringResource(R.string.settings_auto_reply_schedule_banner_active_title)
            body =
                stringResource(
                    R.string.settings_auto_reply_schedule_banner_active_body_format,
                    ruleLabel,
                    formattedEndTime,
                )
            bannerCd =
                stringResource(
                    R.string.settings_auto_reply_schedule_banner_active_cd_format,
                    ruleLabel,
                    formattedEndTime,
                )
            containerColor = MaterialTheme.colorScheme.primaryContainer
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
        }
        is AwayModeStatus.SchedulePaused -> {
            val formattedResumeTime =
                remember(status.pausedUntilEpochMillis, locale, zoneId) {
                    formatAwayModeTimestamp(status.pausedUntilEpochMillis, locale, zoneId)
                }
            title = stringResource(R.string.settings_auto_reply_schedule_banner_paused_title)
            val rule = status.rule
            if (rule != null) {
                val ruleLabel = rule.label.trim().ifEmpty { awayModePresetLabel(rule.preset) }
                body =
                    stringResource(
                        R.string.settings_auto_reply_schedule_banner_paused_body_format,
                        ruleLabel,
                        formattedResumeTime,
                    )
                bannerCd =
                    stringResource(
                        R.string.settings_auto_reply_schedule_banner_paused_cd_format,
                        ruleLabel,
                        formattedResumeTime,
                    )
            } else {
                body =
                    stringResource(
                        R.string.settings_auto_reply_schedule_banner_paused_generic_body_format,
                        formattedResumeTime,
                    )
                bannerCd =
                    stringResource(
                        R.string.settings_auto_reply_schedule_banner_paused_generic_cd_format,
                        formattedResumeTime,
                    )
            }
            containerColor = MaterialTheme.colorScheme.tertiaryContainer
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
        }
        else -> return
    }

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AwayModeTestTags.SCHEDULE_STATUS_BANNER)
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = bannerCd
                },
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
            )
        }
    }
}

@Composable
private fun AwayModeConfigDisclosureButton(
    isExpanded: Boolean,
    onToggle: () -> Unit,
) {
    val disclosureStateDescription =
        stringResource(
            if (isExpanded) {
                DesignSystemR.string.unlock_state_expanded
            } else {
                DesignSystemR.string.unlock_state_collapsed
            },
        )
    PrivateSmsOutlinedButton(
        onClick = onToggle,
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { stateDescription = disclosureStateDescription }
                .testTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE),
    ) {
        Text(
            text =
                stringResource(
                    if (isExpanded) {
                        R.string.settings_auto_reply_config_collapse_cta
                    } else {
                        R.string.settings_auto_reply_config_expand_cta
                    },
                ),
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun AwayModeDialogs(
    showCarrierCostDialog: Boolean,
    showCustomExpiryDialog: Boolean,
    showScheduleEditorDialog: Boolean,
    editingScheduleRule: AwayModeScheduleRule?,
    pendingPresetSwitch: AwayModePreset?,
    onConfirmCarrierCost: () -> Unit,
    onDismissCarrierCost: () -> Unit,
    onConfirmCustomExpiryMinutes: (Int) -> Unit,
    onDismissCustomExpiry: () -> Unit,
    onSaveScheduleRule: (AwayModeScheduleRule) -> Unit,
    onDismissScheduleEditor: () -> Unit,
    onConfirmPresetSwitch: (AwayModePreset) -> Unit,
    onKeepEditingPreset: () -> Unit,
) {
    if (showCarrierCostDialog) {
        AwayModeCarrierCostDialog(
            onConfirm = onConfirmCarrierCost,
            onDismiss = onDismissCarrierCost,
        )
    }

    if (showCustomExpiryDialog) {
        AwayModeCustomExpiryDialog(
            onConfirmMinutes = onConfirmCustomExpiryMinutes,
            onDismiss = onDismissCustomExpiry,
        )
    }

    if (showScheduleEditorDialog) {
        AwayModeScheduleEditorDialog(
            initialRule = editingScheduleRule,
            onSave = onSaveScheduleRule,
            onDismiss = onDismissScheduleEditor,
        )
    }

    pendingPresetSwitch?.let { targetPreset ->
        AwayModePresetDiscardDialog(
            targetPreset = targetPreset,
            onConfirmDiscard = { onConfirmPresetSwitch(targetPreset) },
            onKeepEditing = onKeepEditingPreset,
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun AwayModeConfigurationSections(
    settings: AwayModeSettings,
    activeSims: List<ActiveSimSlot>,
    activeExpiryChoice: AwayModeExpiryChoice,
    persistedMessage: String,
    messageDraft: String,
    exclusionDraft: String,
    exclusionErrorMessage: String?,
    onSelectPreset: (AwayModePreset) -> Unit,
    onMessageDraftChange: (String) -> Unit,
    onSavePresetMessage: () -> Unit,
    onResetDefault: () -> Unit,
    onSetExpiryDurationMinutes: (Int?) -> Unit,
    onOpenCustomExpiryDialog: () -> Unit,
    onSelectAudienceScope: (AwayModeAudienceScope) -> Unit,
    onExclusionDraftChange: (String) -> Unit,
    onPickExclusionContactClick: () -> Unit,
    onAddExclusion: () -> Unit,
    onRemoveExclusion: (String) -> Unit,
    onSelectCooldownMinutes: (Int) -> Unit,
    onTogglePauseWhileRoaming: (Boolean) -> Unit,
    onToggleSimEnabled: (subscriptionId: Int, enabled: Boolean) -> Unit,
    replyLog: List<AwayModeReplyLogEntry>,
    onAddScheduleClick: () -> Unit,
    onEditScheduleClick: (AwayModeScheduleRule) -> Unit,
    onToggleScheduleEnabled: (ruleId: String, enabled: Boolean) -> Unit,
    onDeleteSchedule: (ruleId: String) -> Unit,
    onClearReplyLog: () -> Unit,
) {
    HorizontalDivider()
    AwayModePresetSection(
        activePreset = settings.activePreset,
        messageDraft = messageDraft,
        persistedMessage = persistedMessage,
        onSelectPreset = onSelectPreset,
        onMessageDraftChange = onMessageDraftChange,
        onSaveMessage = onSavePresetMessage,
        onResetDefault = onResetDefault,
    )

    HorizontalDivider()
    AwayModeExpirySection(
        expiresAtEpochMillis = settings.expiresAtEpochMillis,
        activeExpiryChoice = activeExpiryChoice,
        onSetExpiryDurationMinutes = onSetExpiryDurationMinutes,
        onOpenCustomExpiryDialog = onOpenCustomExpiryDialog,
    )

    HorizontalDivider()
    AwayModeRecurringSchedulesSection(
        scheduleRules = settings.scheduleRules,
        onAddScheduleClick = onAddScheduleClick,
        onEditScheduleClick = onEditScheduleClick,
        onToggleScheduleEnabled = onToggleScheduleEnabled,
        onDeleteSchedule = onDeleteSchedule,
    )

    HorizontalDivider()
    AwayModeAudienceAndExclusionsSection(
        audienceScope = settings.audienceScope,
        exclusions = settings.doNotReplyExclusions,
        exclusionDraft = exclusionDraft,
        exclusionErrorMessage = exclusionErrorMessage,
        onSelectAudienceScope = onSelectAudienceScope,
        onExclusionDraftChange = onExclusionDraftChange,
        onPickExclusionContactClick = onPickExclusionContactClick,
        onAddExclusion = onAddExclusion,
        onRemoveExclusion = onRemoveExclusion,
    )

    HorizontalDivider()
    AwayModeCooldownSection(
        cooldownMinutes = settings.cooldownMinutes,
        onSelectCooldownMinutes = onSelectCooldownMinutes,
    )

    HorizontalDivider()
    val roamingSwitchCd = stringResource(R.string.settings_auto_reply_roaming_switch_cd)
    SettingsToggleRow(
        title = stringResource(R.string.settings_auto_reply_roaming_title),
        subtitle = stringResource(R.string.settings_auto_reply_roaming_subtitle),
        checked = settings.pauseWhileRoaming,
        onCheckedChange = onTogglePauseWhileRoaming,
        modifier =
            Modifier
                .testTag(AwayModeTestTags.ROAMING_SWITCH)
                .semantics { contentDescription = roamingSwitchCd },
    )

    if (activeSims.size > 1) {
        HorizontalDivider()
        AwayModeDualSimSection(
            activeSims = activeSims,
            settings = settings,
            onToggleSimEnabled = onToggleSimEnabled,
        )
    }

    HorizontalDivider()
    AwayModeReplyLogSection(
        replyLog = replyLog,
        activeSims = activeSims,
        onClearReplyLog = onClearReplyLog,
    )

    HorizontalDivider()
    Text(
        text = stringResource(R.string.settings_auto_reply_safety_summary),
        modifier = Modifier.testTag(AwayModeTestTags.SAFETY_SUMMARY),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun AwayModePresetDiscardDialog(
    targetPreset: AwayModePreset,
    onConfirmDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
) {
    UnsavedChangesDiscardDialog(
        title = stringResource(R.string.settings_auto_reply_preset_discard_dialog_title),
        body =
            stringResource(
                R.string.settings_auto_reply_preset_discard_dialog_body,
                awayModePresetLabel(targetPreset),
            ),
        confirmLabel = stringResource(R.string.settings_discard_changes_confirm_cta),
        keepEditingLabel = stringResource(R.string.settings_discard_changes_keep_cta),
        dialogTestTag = AwayModeTestTags.PRESET_DISCARD_DIALOG,
        confirmTestTag = AwayModeTestTags.PRESET_DISCARD_CONFIRM_BUTTON,
        dismissTestTag = AwayModeTestTags.PRESET_DISCARD_KEEP_BUTTON,
        onConfirmDiscard = onConfirmDiscard,
        onKeepEditing = onKeepEditing,
    )
}

@Composable
private fun AwayModePresetSection(
    activePreset: AwayModePreset,
    messageDraft: String,
    persistedMessage: String,
    onSelectPreset: (AwayModePreset) -> Unit,
    onMessageDraftChange: (String) -> Unit,
    onSaveMessage: () -> Unit,
    onResetDefault: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.settings_auto_reply_preset_header),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AwayModePreset.entries.forEach { preset ->
                SettingsSelectablePill(
                    label = awayModePresetLabel(preset),
                    selected = preset == activePreset,
                    onClick = { onSelectPreset(preset) },
                    modifier = Modifier.testTag(AwayModeTestTags.presetOption(preset)),
                )
            }
        }
        PrivateSmsLabeledTextField(
            value = messageDraft,
            onValueChange = onMessageDraftChange,
            label = stringResource(R.string.settings_auto_reply_message_label),
            placeholder = stringResource(R.string.settings_auto_reply_message_placeholder),
            minLines = 2,
            maxLines = 4,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(AwayModeTestTags.MESSAGE_INPUT),
        )
        AdaptiveActionRow(
            primaryAction = { actionModifier ->
                PrivateSmsPrimaryButton(
                    onClick = onSaveMessage,
                    enabled = messageDraft.trim() != persistedMessage.trim() && messageDraft.trim().isNotEmpty(),
                    modifier =
                        actionModifier
                            .heightIn(min = 48.dp)
                            .testTag(AwayModeTestTags.MESSAGE_SAVE_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.settings_auto_reply_message_save_cta))
                }
            },
            secondaryAction = { actionModifier ->
                OutlinedButton(
                    onClick = onResetDefault,
                    enabled = persistedMessage != activePreset.defaultReplyText || messageDraft != activePreset.defaultReplyText,
                    modifier =
                        actionModifier
                            .heightIn(min = 48.dp)
                            .testTag(AwayModeTestTags.MESSAGE_RESET_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.settings_auto_reply_message_reset_cta))
                }
            },
        )
    }
}

@Composable
private fun AwayModeExpirySection(
    expiresAtEpochMillis: Long?,
    activeExpiryChoice: AwayModeExpiryChoice,
    onSetExpiryDurationMinutes: (Int?) -> Unit,
    onOpenCustomExpiryDialog: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.settings_auto_reply_expiry_header),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.settings_auto_reply_expiry_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingsSelectablePill(
                label = stringResource(R.string.settings_auto_reply_expiry_manual),
                selected = activeExpiryChoice == AwayModeExpiryChoice.Manual,
                onClick = { onSetExpiryDurationMinutes(null) },
                modifier = Modifier.testTag(AwayModeTestTags.EXPIRY_MANUAL),
            )
            AwayModeSettings.EXPIRY_DURATION_PRESET_MINUTES.forEach { minutes ->
                SettingsSelectablePill(
                    label = expiryDurationLabel(minutes),
                    selected = activeExpiryChoice == AwayModeExpiryChoice.Preset(minutes),
                    onClick = { onSetExpiryDurationMinutes(minutes) },
                    modifier = Modifier.testTag(AwayModeTestTags.expiryDurationOption(minutes)),
                )
            }
            SettingsSelectablePill(
                label = stringResource(R.string.settings_auto_reply_expiry_custom),
                selected = activeExpiryChoice == AwayModeExpiryChoice.Custom,
                onClick = onOpenCustomExpiryDialog,
                modifier = Modifier.testTag(AwayModeTestTags.EXPIRY_CUSTOM),
            )
        }
        if (expiresAtEpochMillis != null) {
            val locale = LocalLocale.current.platformLocale
            val formattedTime =
                remember(expiresAtEpochMillis, locale) {
                    formatAwayModeTimestamp(expiresAtEpochMillis, locale)
                }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.settings_auto_reply_expiry_active_format, formattedTime),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag(AwayModeTestTags.EXPIRY_ACTIVE_STATUS)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                )
                TextButton(
                    onClick = { onSetExpiryDurationMinutes(null) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(AwayModeTestTags.EXPIRY_CLEAR_BUTTON),
                ) {
                    Text(stringResource(R.string.settings_auto_reply_expiry_clear_cta))
                }
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun AwayModeAudienceAndExclusionsSection(
    audienceScope: AwayModeAudienceScope,
    exclusions: List<String>,
    exclusionDraft: String,
    exclusionErrorMessage: String?,
    onSelectAudienceScope: (AwayModeAudienceScope) -> Unit,
    onExclusionDraftChange: (String) -> Unit,
    onPickExclusionContactClick: () -> Unit,
    onAddExclusion: () -> Unit,
    onRemoveExclusion: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.settings_auto_reply_audience_header),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingsSelectablePill(
                label = stringResource(R.string.settings_auto_reply_audience_saved_contacts),
                selected = audienceScope == AwayModeAudienceScope.SAVED_CONTACTS_ONLY,
                onClick = { onSelectAudienceScope(AwayModeAudienceScope.SAVED_CONTACTS_ONLY) },
                modifier = Modifier.testTag(AwayModeTestTags.audienceOption(AwayModeAudienceScope.SAVED_CONTACTS_ONLY)),
            )
            SettingsSelectablePill(
                label = stringResource(R.string.settings_auto_reply_audience_all_personal),
                selected = audienceScope == AwayModeAudienceScope.ALL_PERSONAL_NUMBERS,
                onClick = { onSelectAudienceScope(AwayModeAudienceScope.ALL_PERSONAL_NUMBERS) },
                modifier = Modifier.testTag(AwayModeTestTags.audienceOption(AwayModeAudienceScope.ALL_PERSONAL_NUMBERS)),
            )
        }

        Text(
            text = stringResource(R.string.settings_auto_reply_exclusions_header),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.settings_auto_reply_exclusions_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        AdaptiveActionRow(
            primaryAction = { inputModifier ->
                PrivateSmsLabeledTextField(
                    value = exclusionDraft,
                    onValueChange = onExclusionDraftChange,
                    label = stringResource(R.string.settings_auto_reply_exclusions_input_label),
                    placeholder = stringResource(R.string.settings_auto_reply_exclusions_input_placeholder),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    errorMessage = exclusionErrorMessage,
                    errorTestTag = AwayModeTestTags.EXCLUSION_ERROR,
                    modifier = inputModifier.testTag(AwayModeTestTags.EXCLUSION_INPUT),
                )
            },
            secondaryAction = { actionsModifier ->
                FlowRow(
                    modifier = actionsModifier,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onPickExclusionContactClick,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag(AwayModeTestTags.EXCLUSION_PICK_CONTACT_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PersonAdd,
                            contentDescription =
                                stringResource(R.string.settings_auto_reply_exclusions_pick_contact_cd),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Button(
                        onClick = onAddExclusion,
                        enabled = exclusionDraft.trim().isNotEmpty(),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON),
                        shape = CircleShape,
                    ) {
                        Text(stringResource(R.string.settings_auto_reply_exclusions_add_cta))
                    }
                }
            },
        )
        if (exclusions.isEmpty()) {
            AccessibleInlineStatusText(
                text = stringResource(R.string.settings_auto_reply_exclusions_empty),
            )
        } else {
            exclusions.forEach { entry ->
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = entry,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = { onRemoveExclusion(entry) },
                        modifier = Modifier.testTag(AwayModeTestTags.exclusionRemoveButton(entry)),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.settings_auto_reply_exclusions_remove_cd, entry),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AwayModeCooldownSection(
    cooldownMinutes: Int,
    onSelectCooldownMinutes: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.settings_auto_reply_cooldown_header),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.settings_auto_reply_cooldown_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AwayModeSettings.COOLDOWN_PRESET_MINUTES.forEach { minutes ->
                SettingsSelectablePill(
                    label = cooldownDurationLabel(minutes),
                    selected = cooldownMinutes == minutes,
                    onClick = { onSelectCooldownMinutes(minutes) },
                    modifier = Modifier.testTag(AwayModeTestTags.cooldownOption(minutes)),
                )
            }
        }
    }
}

@Composable
private fun AwayModeDualSimSection(
    activeSims: List<ActiveSimSlot>,
    settings: AwayModeSettings,
    onToggleSimEnabled: (subscriptionId: Int, enabled: Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.settings_auto_reply_dual_sim_header),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.settings_auto_reply_dual_sim_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        activeSims.forEach { sim ->
            SettingsToggleRow(
                title = sim.chipLabel,
                subtitle = stringResource(R.string.settings_auto_reply_sim_toggle_subtitle),
                checked = settings.isSimEnabled(sim.subscriptionId),
                onCheckedChange = { enabled -> onToggleSimEnabled(sim.subscriptionId, enabled) },
                modifier = Modifier.testTag(AwayModeTestTags.simToggle(sim.subscriptionId)),
            )
        }
    }
}

@Composable
private fun AwayModeCarrierCostDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_auto_reply_cost_dialog_title),
        modifier = Modifier.testTag(AwayModeTestTags.COST_DIALOG),
        scrollableBody = true,
        text = { Text(stringResource(R.string.settings_auto_reply_cost_dialog_body)) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.testTag(AwayModeTestTags.COST_DIALOG_CONFIRM),
            ) {
                Text(stringResource(R.string.settings_auto_reply_cost_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(AwayModeTestTags.COST_DIALOG_CANCEL),
            ) {
                Text(stringResource(R.string.settings_auto_reply_cost_dialog_cancel))
            }
        },
    )
}

@Composable
private fun AwayModeCustomExpiryDialog(
    onConfirmMinutes: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var rawMinutes by rememberSaveable { mutableStateOf("60") }
    val parsedMinutes = rawMinutes.trim().toIntOrNull()
    val isValid = parsedMinutes != null && parsedMinutes in MIN_CUSTOM_EXPIRY_MINUTES..MAX_CUSTOM_EXPIRY_MINUTES
    val errorMessage =
        if (!isValid) {
            stringResource(
                R.string.settings_auto_reply_expiry_custom_minutes_error,
                MIN_CUSTOM_EXPIRY_MINUTES,
                MAX_CUSTOM_EXPIRY_MINUTES,
            )
        } else {
            null
        }

    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_auto_reply_expiry_custom_dialog_title),
        modifier =
            Modifier
                .padding(horizontal = 24.dp)
                .testTag(AwayModeTestTags.EXPIRY_CUSTOM_DIALOG),
        scrollableBody = true,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        text = {
            PrivateSmsLabeledTextField(
                value = rawMinutes,
                onValueChange = { rawMinutes = it.filter(Char::isDigit).take(5) },
                label = stringResource(R.string.settings_auto_reply_expiry_custom_minutes_label),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                errorMessage = errorMessage,
                errorTestTag = AwayModeTestTags.EXPIRY_CUSTOM_ERROR,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT),
            )
        },
        confirmButton = {
            Button(
                onClick = { parsedMinutes?.let(onConfirmMinutes) },
                enabled = isValid,
                modifier = Modifier.testTag(AwayModeTestTags.EXPIRY_CUSTOM_CONFIRM),
            ) {
                Text(stringResource(R.string.settings_auto_reply_expiry_custom_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.settings_auto_reply_cost_dialog_cancel))
            }
        },
    )
}

private sealed interface AwayModeExpiryChoice {
    data object Manual : AwayModeExpiryChoice

    data class Preset(
        val minutes: Int,
    ) : AwayModeExpiryChoice

    data object Custom : AwayModeExpiryChoice
}

@StringRes
internal fun awayModePresetLabelRes(preset: AwayModePreset): Int =
    when (preset) {
        AwayModePreset.DRIVING -> R.string.settings_auto_reply_preset_driving
        AwayModePreset.MEETING -> R.string.settings_auto_reply_preset_meeting
        AwayModePreset.VACATION -> R.string.settings_auto_reply_preset_vacation
    }

@Composable
internal fun awayModePresetLabel(preset: AwayModePreset): String = stringResource(awayModePresetLabelRes(preset))

@Composable
private fun expiryDurationLabel(minutes: Int): String =
    when (minutes) {
        30 -> stringResource(R.string.settings_auto_reply_expiry_30m)
        60 -> stringResource(R.string.settings_auto_reply_expiry_1h)
        120 -> stringResource(R.string.settings_auto_reply_expiry_2h)
        240 -> stringResource(R.string.settings_auto_reply_expiry_4h)
        480 -> stringResource(R.string.settings_auto_reply_expiry_8h)
        else -> stringResource(R.string.settings_auto_reply_expiry_24h)
    }

@Composable
private fun cooldownDurationLabel(minutes: Int): String =
    when (minutes) {
        15 -> stringResource(R.string.settings_auto_reply_cooldown_15m)
        30 -> stringResource(R.string.settings_auto_reply_cooldown_30m)
        60 -> stringResource(R.string.settings_auto_reply_cooldown_1h)
        180 -> stringResource(R.string.settings_auto_reply_cooldown_3h)
        360 -> stringResource(R.string.settings_auto_reply_cooldown_6h)
        720 -> stringResource(R.string.settings_auto_reply_cooldown_12h)
        else -> stringResource(R.string.settings_auto_reply_cooldown_24h)
    }

private const val MIN_CUSTOM_EXPIRY_MINUTES: Int = 5
private const val MAX_CUSTOM_EXPIRY_MINUTES: Int = 7 * 24 * 60
