@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeAudienceScope
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private val AWAY_MODE_EXPIRY_DATE_TIME_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

private fun formatAwayModeExpiryTimestamp(
    expiresAtEpochMillis: Long,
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
        .ofEpochMilli(expiresAtEpochMillis)
        .atZone(zoneId)
        .format(formatter)
}

object AwayModeTestTags {
    const val CARD = "settings_away_mode_card"
    const val ENABLE_SWITCH = "settings_away_mode_enable_switch"
    const val COST_NOTICE = "settings_away_mode_cost_notice"
    const val COST_DIALOG = "settings_away_mode_cost_dialog"
    const val COST_DIALOG_CONFIRM = "settings_away_mode_cost_dialog_confirm"
    const val COST_DIALOG_CANCEL = "settings_away_mode_cost_dialog_cancel"
    const val MESSAGE_INPUT = "settings_away_mode_message_input"
    const val MESSAGE_SAVE_BUTTON = "settings_away_mode_message_save_button"
    const val MESSAGE_RESET_BUTTON = "settings_away_mode_message_reset_button"
    const val EXPIRY_MANUAL = "settings_away_mode_expiry_manual"
    const val EXPIRY_CUSTOM = "settings_away_mode_expiry_custom"
    const val EXPIRY_CLEAR_BUTTON = "settings_away_mode_expiry_clear_button"
    const val EXPIRY_CUSTOM_DIALOG = "settings_away_mode_expiry_custom_dialog"
    const val EXPIRY_CUSTOM_INPUT = "settings_away_mode_expiry_custom_input"
    const val EXPIRY_CUSTOM_CONFIRM = "settings_away_mode_expiry_custom_confirm"
    const val EXCLUSION_INPUT = "settings_away_mode_exclusion_input"
    const val EXCLUSION_ADD_BUTTON = "settings_away_mode_exclusion_add_button"
    const val ROAMING_SWITCH = "settings_away_mode_roaming_switch"
    const val SAFETY_SUMMARY = "settings_away_mode_safety_summary"

    fun presetOption(preset: AwayModePreset): String = "settings_away_mode_preset_${preset.storageKey}"

    fun expiryDurationOption(minutes: Int): String = "settings_away_mode_expiry_$minutes"

    fun audienceOption(scope: AwayModeAudienceScope): String = "settings_away_mode_audience_${scope.storageKey}"

    fun cooldownOption(minutes: Int): String = "settings_away_mode_cooldown_$minutes"

    fun exclusionRemoveButton(entry: String): String = "settings_away_mode_exclusion_remove_$entry"

    fun simToggle(subscriptionId: Int): String = "settings_away_mode_sim_toggle_$subscriptionId"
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
) {
    var showCarrierCostDialog by remember { mutableStateOf(false) }
    var showCustomExpiryDialog by remember { mutableStateOf(false) }
    val persistedMessage = settings.messageForPreset(settings.activePreset)
    var messageDraft by remember(settings.activePreset, persistedMessage) { mutableStateOf(persistedMessage) }
    var exclusionDraft by remember { mutableStateOf("") }

    SettingsCardSurface(
        modifier = modifier.testTag(AwayModeTestTags.CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val enableSwitchCd = stringResource(R.string.settings_auto_reply_enable_switch_cd)
            SettingsToggleRow(
                title = stringResource(R.string.settings_auto_reply_enable_title),
                subtitle = stringResource(R.string.settings_auto_reply_enable_subtitle),
                checked = settings.isEnabled,
                onCheckedChange = { desired ->
                    if (desired && !settings.carrierCostAcknowledged) {
                        showCarrierCostDialog = true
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

            HorizontalDivider()
            AwayModePresetSection(
                activePreset = settings.activePreset,
                messageDraft = messageDraft,
                persistedMessage = persistedMessage,
                onSelectPreset = onSelectPreset,
                onMessageDraftChange = { updated ->
                    messageDraft = updated.take(AwayModeSettings.MAX_REPLY_MESSAGE_LENGTH)
                },
                onSaveMessage = { onSavePresetMessage(settings.activePreset, messageDraft) },
                onResetDefault = {
                    val defaultText = settings.activePreset.defaultReplyText
                    messageDraft = defaultText
                    onSavePresetMessage(settings.activePreset, defaultText)
                },
            )

            HorizontalDivider()
            AwayModeExpirySection(
                expiresAtEpochMillis = settings.expiresAtEpochMillis,
                onSetExpiryDurationMinutes = onSetExpiryDurationMinutes,
                onOpenCustomExpiryDialog = { showCustomExpiryDialog = true },
            )

            HorizontalDivider()
            AwayModeAudienceAndExclusionsSection(
                audienceScope = settings.audienceScope,
                exclusions = settings.doNotReplyExclusions,
                exclusionDraft = exclusionDraft,
                onSelectAudienceScope = onSelectAudienceScope,
                onExclusionDraftChange = { exclusionDraft = it },
                onAddExclusion = {
                    val trimmed = exclusionDraft.trim()
                    if (trimmed.isNotEmpty()) {
                        onAddDoNotReplyExclusion(trimmed)
                        exclusionDraft = ""
                    }
                },
                onRemoveExclusion = onRemoveDoNotReplyExclusion,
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
            Text(
                text = stringResource(R.string.settings_auto_reply_safety_summary),
                modifier = Modifier.testTag(AwayModeTestTags.SAFETY_SUMMARY),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (showCarrierCostDialog) {
        AwayModeCarrierCostDialog(
            onConfirm = {
                showCarrierCostDialog = false
                onConfirmCarrierCostAndEnable()
            },
            onDismiss = { showCarrierCostDialog = false },
        )
    }

    if (showCustomExpiryDialog) {
        AwayModeCustomExpiryDialog(
            onConfirmMinutes = { minutes ->
                showCustomExpiryDialog = false
                onSetExpiryDurationMinutes(minutes)
            },
            onDismiss = { showCustomExpiryDialog = false },
        )
    }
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
        OutlinedTextField(
            value = messageDraft,
            onValueChange = onMessageDraftChange,
            label = { Text(stringResource(R.string.settings_auto_reply_message_label)) },
            placeholder = { Text(stringResource(R.string.settings_auto_reply_message_placeholder)) },
            minLines = 2,
            maxLines = 4,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(AwayModeTestTags.MESSAGE_INPUT),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onSaveMessage,
                enabled = messageDraft.trim() != persistedMessage.trim() && messageDraft.trim().isNotEmpty(),
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(AwayModeTestTags.MESSAGE_SAVE_BUTTON),
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Text(stringResource(R.string.settings_auto_reply_message_save_cta))
            }
            OutlinedButton(
                onClick = onResetDefault,
                enabled = persistedMessage != activePreset.defaultReplyText || messageDraft != activePreset.defaultReplyText,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(AwayModeTestTags.MESSAGE_RESET_BUTTON),
                shape = CircleShape,
            ) {
                Text(stringResource(R.string.settings_auto_reply_message_reset_cta))
            }
        }
    }
}

@Composable
private fun AwayModeExpirySection(
    expiresAtEpochMillis: Long?,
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
                selected = expiresAtEpochMillis == null,
                onClick = { onSetExpiryDurationMinutes(null) },
                modifier = Modifier.testTag(AwayModeTestTags.EXPIRY_MANUAL),
            )
            AwayModeSettings.EXPIRY_DURATION_PRESET_MINUTES.forEach { minutes ->
                SettingsSelectablePill(
                    label = expiryDurationLabel(minutes),
                    selected = false,
                    onClick = { onSetExpiryDurationMinutes(minutes) },
                    modifier = Modifier.testTag(AwayModeTestTags.expiryDurationOption(minutes)),
                )
            }
            SettingsSelectablePill(
                label = stringResource(R.string.settings_auto_reply_expiry_custom),
                selected = false,
                onClick = onOpenCustomExpiryDialog,
                modifier = Modifier.testTag(AwayModeTestTags.EXPIRY_CUSTOM),
            )
        }
        if (expiresAtEpochMillis != null) {
            val locale = LocalLocale.current.platformLocale
            val formattedTime =
                remember(expiresAtEpochMillis, locale) {
                    formatAwayModeExpiryTimestamp(expiresAtEpochMillis, locale)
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
                    modifier = Modifier.weight(1f),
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
    onSelectAudienceScope: (AwayModeAudienceScope) -> Unit,
    onExclusionDraftChange: (String) -> Unit,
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = exclusionDraft,
                onValueChange = onExclusionDraftChange,
                label = { Text(stringResource(R.string.settings_auto_reply_exclusions_input_label)) },
                placeholder = { Text(stringResource(R.string.settings_auto_reply_exclusions_input_placeholder)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(AwayModeTestTags.EXCLUSION_INPUT),
            )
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
        if (exclusions.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_auto_reply_exclusions_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(AwayModeTestTags.COST_DIALOG),
        title = { Text(stringResource(R.string.settings_auto_reply_cost_dialog_title)) },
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
    var rawMinutes by remember { mutableStateOf("60") }
    val parsedMinutes = rawMinutes.trim().toIntOrNull()
    val isValid = parsedMinutes != null && parsedMinutes in MIN_CUSTOM_EXPIRY_MINUTES..MAX_CUSTOM_EXPIRY_MINUTES

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(AwayModeTestTags.EXPIRY_CUSTOM_DIALOG),
        title = { Text(stringResource(R.string.settings_auto_reply_expiry_custom_dialog_title)) },
        text = {
            OutlinedTextField(
                value = rawMinutes,
                onValueChange = { rawMinutes = it.filter(Char::isDigit).take(5) },
                label = { Text(stringResource(R.string.settings_auto_reply_expiry_custom_minutes_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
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

@Composable
internal fun awayModePresetLabel(preset: AwayModePreset): String =
    when (preset) {
        AwayModePreset.DRIVING -> stringResource(R.string.settings_auto_reply_preset_driving)
        AwayModePreset.MEETING -> stringResource(R.string.settings_auto_reply_preset_meeting)
        AwayModePreset.VACATION -> stringResource(R.string.settings_auto_reply_preset_vacation)
    }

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
