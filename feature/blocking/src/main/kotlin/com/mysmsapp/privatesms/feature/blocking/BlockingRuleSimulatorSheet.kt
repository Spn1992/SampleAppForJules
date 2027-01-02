@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PoliteStatusAnnouncement
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.RecentSmsSelectorStrip
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode

internal object BlockingRuleSimulatorTestTags {
    const val SHEET = "blocking_rule_simulator_sheet"
    const val CLOSE_BUTTON = "blocking_rule_simulator_close_button"
    const val SENDER_INPUT = "blocking_rule_simulator_sender_input"
    const val BODY_INPUT = "blocking_rule_simulator_body_input"
    const val RUN_BUTTON = "blocking_rule_simulator_run_button"
    const val RUN_STATUS = "blocking_rule_simulator_run_status"
    const val RESULT_CARD = "blocking_rule_simulator_result_card"
    const val VERDICT_BANNER = "blocking_rule_simulator_verdict_banner"
    const val TRACE_TRUSTED = "blocking_rule_simulator_trace_trusted"
    const val TRACE_RULES = "blocking_rule_simulator_trace_rules"
    const val TRACE_UNKNOWN = "blocking_rule_simulator_trace_unknown"
    const val TRACE_AI_NOTE = "blocking_rule_simulator_trace_ai_note"
    const val ACTION_EDIT_RULE = "blocking_rule_simulator_edit_rule_button"
    const val ACTION_RESUME_PAUSED = "blocking_rule_simulator_resume_paused_button"
    const val ACTION_ADD_RULE = "blocking_rule_simulator_add_rule_button"
    const val ACTION_MANAGE_TRUSTED = "blocking_rule_simulator_open_trusted_button"

    fun recentSmsChip(smsId: String): String = "blocking_rule_simulator_recent_$smsId"
}

@Suppress("LongParameterList")
@Composable
internal fun BlockingRuleSimulatorSheetHost(
    activeOverlay: BlockingOverlayState,
    onSenderChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onSelectRecentMessage: (BlockingRuleSimulationSampleSms) -> Unit,
    onRunSimulation: () -> Unit,
    onEditRule: (BlockRuleItem) -> Unit,
    onResumePausedRule: (String) -> Unit,
    onAddRuleForSender: (String) -> Unit,
    onManageTrustedSenders: () -> Unit,
    onDismiss: () -> Unit,
) {
    val simulatorState = activeOverlay as? BlockingOverlayState.RuleSimulator ?: return
    BlockingRuleSimulatorSheet(
        state = simulatorState,
        onSenderChange = onSenderChange,
        onBodyChange = onBodyChange,
        onSelectRecentMessage = onSelectRecentMessage,
        onRunSimulation = onRunSimulation,
        onEditRule = onEditRule,
        onResumePausedRule = onResumePausedRule,
        onAddRuleForSender = onAddRuleForSender,
        onManageTrustedSenders = onManageTrustedSenders,
        onDismiss = onDismiss,
    )
}

@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun BlockingRuleSimulatorSheet(
    state: BlockingOverlayState.RuleSimulator,
    onSenderChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onSelectRecentMessage: (BlockingRuleSimulationSampleSms) -> Unit,
    onRunSimulation: () -> Unit,
    onEditRule: (BlockRuleItem) -> Unit,
    onResumePausedRule: (String) -> Unit,
    onAddRuleForSender: (String) -> Unit,
    onManageTrustedSenders: () -> Unit,
    onDismiss: () -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)

    val colors = MaterialTheme.colorScheme
    val recentRecords =
        remember(state.recentMessages) {
            state.recentMessages.map { sample ->
                PassbookSmsRecord(
                    smsId = sample.smsId,
                    senderAddress = sample.senderAddress,
                    body = sample.body,
                    timestampEpochMillis = sample.timestampEpochMillis,
                )
            }
        }
    val sampleById =
        remember(state.recentMessages) {
            state.recentMessages.associateBy { it.smsId }
        }
    val canRun = (state.senderInput.isNotBlank() || state.bodyInput.isNotBlank()) && !state.isSimulating

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        includeImeInsets = true,
        containerColor = colors.surfaceContainerLowest,
        testTag = BlockingRuleSimulatorTestTags.SHEET,
        scrollable = false,
    ) {
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                SimulatorSheetHeader(onDismiss = onDismiss)
            }

            if (recentRecords.isNotEmpty()) {
                item(key = "recent_sms") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.blocking_rule_simulator_recent_heading),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                        RecentSmsSelectorStrip(
                            messages = recentRecords,
                            isSelected = { record ->
                                state.selectedRecentSmsId == record.smsId &&
                                    state.senderInput == record.senderAddress &&
                                    state.bodyInput == record.body
                            },
                            onSelect = { record ->
                                sampleById[record.smsId]?.let(onSelectRecentMessage)
                            },
                            chipTestTag = { record -> BlockingRuleSimulatorTestTags.recentSmsChip(record.smsId) },
                        )
                    }
                }
            }

            item(key = "inputs") {
                SimulatorInputSection(
                    senderInput = state.senderInput,
                    bodyInput = state.bodyInput,
                    isSimulating = state.isSimulating,
                    canRun = canRun,
                    onSenderChange = onSenderChange,
                    onBodyChange = onBodyChange,
                    onRunSimulation = onRunSimulation,
                )
            }

            state.result?.let { result ->
                item(key = "result") {
                    SimulatorResultCard(
                        result = result,
                        onEditRule = onEditRule,
                        onResumePausedRule = onResumePausedRule,
                        onAddRuleForSender = onAddRuleForSender,
                        onManageTrustedSenders = onManageTrustedSenders,
                    )
                }
            }
        }
    }
}

@Composable
private fun SimulatorSheetHeader(onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.blocking_rule_simulator_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics { heading() },
            )
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BlockingRuleSimulatorTestTags.CLOSE_BUTTON),
            ) {
                Text(stringResource(R.string.blocking_rule_simulator_close))
            }
        }
        Text(
            text = stringResource(R.string.blocking_rule_simulator_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun SimulatorInputSection(
    senderInput: String,
    bodyInput: String,
    isSimulating: Boolean,
    canRun: Boolean,
    onSenderChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onRunSimulation: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PrivateSmsLabeledTextField(
            value = senderInput,
            onValueChange = onSenderChange,
            label = stringResource(R.string.blocking_rule_simulator_sender_label),
            placeholder = stringResource(R.string.blocking_rule_simulator_sender_placeholder),
            singleLine = true,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(BlockingRuleSimulatorTestTags.SENDER_INPUT),
        )
        PrivateSmsLabeledTextField(
            value = bodyInput,
            onValueChange = onBodyChange,
            label = stringResource(R.string.blocking_rule_simulator_body_label),
            placeholder = stringResource(R.string.blocking_rule_simulator_body_placeholder),
            singleLine = false,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(BlockingRuleSimulatorTestTags.BODY_INPUT),
        )
        Box(modifier = Modifier.fillMaxWidth()) {
            PoliteStatusAnnouncement(
                announcement =
                    if (isSimulating) {
                        stringResource(R.string.blocking_rule_simulator_running_status)
                    } else {
                        ""
                    },
                modifier = Modifier.testTag(BlockingRuleSimulatorTestTags.RUN_STATUS),
            )
            Button(
                onClick = onRunSimulation,
                enabled = canRun,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(BlockingRuleSimulatorTestTags.RUN_BUTTON),
            ) {
                Text(stringResource(R.string.blocking_rule_simulator_run_cta))
            }
        }
    }
}

@Composable
private fun SimulatorResultCard(
    result: BlockingRuleSimulationResult,
    onEditRule: (BlockRuleItem) -> Unit,
    onResumePausedRule: (String) -> Unit,
    onAddRuleForSender: (String) -> Unit,
    onManageTrustedSenders: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colors.outlineVariant),
        color = colors.surfaceContainerLow,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(BlockingRuleSimulatorTestTags.RESULT_CARD),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SimulatorVerdictBanner(result = result)

            Text(
                text = stringResource(R.string.blocking_rule_simulator_trace_heading),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )

            SimulatorTrustedLayerTrace(result = result)
            HorizontalDivider(color = colors.outlineVariant)
            SimulatorRulesLayerTrace(result = result)
            HorizontalDivider(color = colors.outlineVariant)
            SimulatorUnknownSenderLayerTrace(result = result)
            HorizontalDivider(color = colors.outlineVariant)
            SimulatorAiNoteLayerTrace(storedSmsCategory = result.storedSmsCategory)

            SimulatorContextualActions(
                result = result,
                onEditRule = onEditRule,
                onResumePausedRule = onResumePausedRule,
                onAddRuleForSender = onAddRuleForSender,
                onManageTrustedSenders = onManageTrustedSenders,
            )
        }
    }
}

@Composable
private fun SimulatorVerdictBanner(result: BlockingRuleSimulationResult) {
    val colors = MaterialTheme.colorScheme
    val verdictStyle =
        when (result.verdict) {
            BlockingRuleSimulationVerdict.ALLOWED -> {
                val detail =
                    if (result.isTrustedSender) {
                        stringResource(R.string.blocking_rule_simulator_verdict_allowed_trusted_detail)
                    } else {
                        stringResource(R.string.blocking_rule_simulator_verdict_allowed_default_detail)
                    }
                VerdictStyle(
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                    title = stringResource(R.string.blocking_rule_simulator_verdict_allowed),
                    detail = detail,
                )
            }

            BlockingRuleSimulationVerdict.BLOCKED_BY_RULE -> {
                val matched = result.primaryMatchedRule
                val detail =
                    if (matched != null) {
                        stringResource(
                            R.string.blocking_rule_simulator_verdict_blocked_detail_format,
                            stringResource(matched.kind.labelRes),
                            formatRulePatternDisplay(matched.kind, matched.pattern),
                        )
                    } else {
                        stringResource(R.string.blocking_rule_simulator_verdict_blocked)
                    }
                VerdictStyle(
                    containerColor = colors.errorContainer,
                    contentColor = colors.onErrorContainer,
                    title = stringResource(R.string.blocking_rule_simulator_verdict_blocked),
                    detail = detail,
                )
            }

            BlockingRuleSimulationVerdict.QUARANTINED_UNKNOWN_SENDER ->
                VerdictStyle(
                    containerColor = colors.secondaryContainer,
                    contentColor = colors.onSecondaryContainer,
                    title = stringResource(R.string.blocking_rule_simulator_verdict_quarantined),
                    detail = stringResource(R.string.blocking_rule_simulator_verdict_quarantined_detail),
                )
        }

    Surface(
        color = verdictStyle.containerColor,
        shape = RoundedCornerShape(10.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(BlockingRuleSimulatorTestTags.VERDICT_BANNER),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = verdictStyle.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = verdictStyle.contentColor,
            )
            Text(
                text = verdictStyle.detail,
                style = MaterialTheme.typography.bodySmall,
                color = verdictStyle.contentColor,
            )
        }
    }
}

private data class VerdictStyle(
    val containerColor: androidx.compose.ui.graphics.Color,
    val contentColor: androidx.compose.ui.graphics.Color,
    val title: String,
    val detail: String,
)

@Composable
private fun SimulatorTrustedLayerTrace(result: BlockingRuleSimulationResult) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(BlockingRuleSimulatorTestTags.TRACE_TRUSTED),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = stringResource(R.string.blocking_rule_simulator_layer_trusted_title),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
        )
        val detail =
            if (result.isTrustedSender) {
                stringResource(
                    R.string.blocking_rule_simulator_layer_trusted_matched_format,
                    result.matchedTrustedSenderEntry ?: result.senderAddress,
                )
            } else {
                stringResource(R.string.blocking_rule_simulator_layer_trusted_not_matched)
            }
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun SimulatorRulesLayerTrace(result: BlockingRuleSimulationResult) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(BlockingRuleSimulatorTestTags.TRACE_RULES),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.blocking_rule_simulator_layer_rules_title),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
        )
        val primary = result.primaryMatchedRule
        Text(
            text =
                if (primary != null) {
                    stringResource(
                        R.string.blocking_rule_simulator_layer_rules_primary_format,
                        stringResource(primary.kind.labelRes),
                        formatRulePatternDisplay(primary.kind, primary.pattern),
                    )
                } else {
                    stringResource(R.string.blocking_rule_simulator_layer_rules_none)
                },
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )

        bodyExemptionMessage(result.bodyExemptionReason)?.let { exemptionText ->
            Text(
                text = exemptionText,
                style = MaterialTheme.typography.bodySmall,
                color = colors.primary,
            )
        }

        if (result.additionalMatchedActiveRules.isNotEmpty()) {
            val formattedAdditional = formatRuleList(result.additionalMatchedActiveRules)
            Text(
                text =
                    stringResource(
                        R.string.blocking_rule_simulator_layer_rules_additional_format,
                        formattedAdditional,
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }

        if (result.matchingPausedRules.isNotEmpty()) {
            val formattedPaused = formatRuleList(result.matchingPausedRules)
            Text(
                text =
                    stringResource(
                        R.string.blocking_rule_simulator_layer_rules_paused_format,
                        formattedPaused,
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun bodyExemptionMessage(reason: BlockingRuleBodyExemptionReason): String? =
    when (reason) {
        BlockingRuleBodyExemptionReason.NONE -> null
        BlockingRuleBodyExemptionReason.SAVED_CONTACT ->
            stringResource(R.string.blocking_rule_simulator_exemption_saved_contact)

        BlockingRuleBodyExemptionReason.TRAI_TRANSACTIONAL ->
            stringResource(R.string.blocking_rule_simulator_exemption_trai_t)

        BlockingRuleBodyExemptionReason.TRAI_SERVICE ->
            stringResource(R.string.blocking_rule_simulator_exemption_trai_s)

        BlockingRuleBodyExemptionReason.TRAI_GOVERNMENT ->
            stringResource(R.string.blocking_rule_simulator_exemption_trai_g)

        BlockingRuleBodyExemptionReason.TRAI_160_SERVICE_SERIES ->
            stringResource(R.string.blocking_rule_simulator_exemption_trai_160)
    }

@Composable
private fun formatRuleList(rules: List<BlockRuleItem>): String =
    rules
        .map { rule ->
            stringResource(
                R.string.blocking_rule_simulator_layer_rules_item_format,
                stringResource(rule.kind.labelRes),
                formatRulePatternDisplay(rule.kind, rule.pattern),
            )
        }.joinToString(separator = ", ")

@Composable
private fun SimulatorUnknownSenderLayerTrace(result: BlockingRuleSimulationResult) {
    val colors = MaterialTheme.colorScheme
    val modeLabel =
        stringResource(
            when (result.unknownSenderMode) {
                UnknownSenderQuarantineMode.OFF -> R.string.blocking_quarantine_unknown_mode_off
                UnknownSenderQuarantineMode.LINKS_ONLY -> R.string.blocking_quarantine_unknown_mode_links_only
                UnknownSenderQuarantineMode.ALL -> R.string.blocking_quarantine_unknown_mode_all
            },
        )
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(BlockingRuleSimulatorTestTags.TRACE_UNKNOWN),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = stringResource(R.string.blocking_rule_simulator_layer_unknown_title),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
        )
        Text(
            text = stringResource(R.string.blocking_rule_simulator_unknown_mode_line_format, modeLabel),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Text(
            text =
                stringResource(
                    if (result.hasReadContactsPermission) {
                        R.string.blocking_rule_simulator_unknown_contacts_granted
                    } else {
                        R.string.blocking_rule_simulator_unknown_contacts_denied
                    },
                ),
            style = MaterialTheme.typography.bodySmall,
            color = if (result.hasReadContactsPermission) colors.onSurfaceVariant else colors.error,
        )
        Text(
            text =
                stringResource(
                    if (result.isPhoneLookupCandidate) {
                        R.string.blocking_rule_simulator_unknown_phone_candidate_yes
                    } else {
                        R.string.blocking_rule_simulator_unknown_phone_candidate_no
                    },
                ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Text(
            text =
                stringResource(
                    if (result.isSavedContact) {
                        R.string.blocking_rule_simulator_unknown_saved_contact_yes
                    } else {
                        R.string.blocking_rule_simulator_unknown_saved_contact_no
                    },
                ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Text(
            text =
                stringResource(
                    if (result.hasOutboundParticipation) {
                        R.string.blocking_rule_simulator_unknown_outbound_yes
                    } else {
                        R.string.blocking_rule_simulator_unknown_outbound_no
                    },
                ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Text(
            text =
                stringResource(
                    if (result.containsUrl) {
                        R.string.blocking_rule_simulator_unknown_url_yes
                    } else {
                        R.string.blocking_rule_simulator_unknown_url_no
                    },
                ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Text(
            text =
                stringResource(
                    if (result.wouldQuarantineAsUnknownSender) {
                        R.string.blocking_rule_simulator_unknown_outcome_quarantined
                    } else {
                        R.string.blocking_rule_simulator_unknown_outcome_not_quarantined
                    },
                ),
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = colors.onSurface,
        )
    }
}

@Composable
private fun SimulatorAiNoteLayerTrace(storedSmsCategory: String?) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(BlockingRuleSimulatorTestTags.TRACE_AI_NOTE),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = stringResource(R.string.blocking_rule_simulator_layer_ai_title),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
        )
        Text(
            text = stringResource(R.string.blocking_rule_simulator_layer_ai_note),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        if (!storedSmsCategory.isNullOrBlank()) {
            Text(
                text =
                    stringResource(
                        R.string.blocking_rule_simulator_layer_ai_stored_category_format,
                        storedSmsCategory,
                    ),
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = colors.primary,
            )
        }
    }
}

@Composable
private fun SimulatorContextualActions(
    result: BlockingRuleSimulationResult,
    onEditRule: (BlockRuleItem) -> Unit,
    onResumePausedRule: (String) -> Unit,
    onAddRuleForSender: (String) -> Unit,
    onManageTrustedSenders: () -> Unit,
) {
    val firstPaused = result.matchingPausedRules.firstOrNull()
    val hasAnyAction =
        result.primaryMatchedRule != null ||
            firstPaused != null ||
            result.isTrustedSender ||
            result.senderAddress.isNotBlank()
    if (!hasAnyAction) return

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        result.primaryMatchedRule?.let { matchedRule ->
            PrivateSmsOutlinedButton(
                onClick = { onEditRule(matchedRule) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BlockingRuleSimulatorTestTags.ACTION_EDIT_RULE),
            ) {
                Text(stringResource(R.string.blocking_rule_simulator_action_edit_rule))
            }
        }
        firstPaused?.let { pausedRule ->
            PrivateSmsOutlinedButton(
                onClick = { onResumePausedRule(pausedRule.ruleId) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BlockingRuleSimulatorTestTags.ACTION_RESUME_PAUSED),
            ) {
                Text(stringResource(R.string.blocking_rule_simulator_action_resume_paused))
            }
        }
        if (result.isTrustedSender) {
            PrivateSmsOutlinedButton(
                onClick = onManageTrustedSenders,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BlockingRuleSimulatorTestTags.ACTION_MANAGE_TRUSTED),
            ) {
                Text(stringResource(R.string.blocking_rule_simulator_action_manage_trusted))
            }
        }
        if (result.primaryMatchedRule == null && result.senderAddress.isNotBlank()) {
            PrivateSmsOutlinedButton(
                onClick = { onAddRuleForSender(result.senderAddress) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BlockingRuleSimulatorTestTags.ACTION_ADD_RULE),
            ) {
                Text(stringResource(R.string.blocking_rule_simulator_action_add_rule))
            }
        }
    }
}
