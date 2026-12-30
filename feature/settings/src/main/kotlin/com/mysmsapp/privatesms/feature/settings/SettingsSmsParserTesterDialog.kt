@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.RecentSmsSelectorStrip
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.SmsParserDiagnosticSummary
import com.mysmsapp.privatesms.core.designsystem.component.SmsParserRuleValidationField
import com.mysmsapp.privatesms.core.designsystem.component.isNonOverridableSmsRejection
import com.mysmsapp.privatesms.core.designsystem.component.mapSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.UUID

object SettingsSmsParserTesterTestTags {
    const val OPEN_BUTTON = "settings_health_sms_parser_tester_button"
    const val SHEET = "settings_sms_parser_tester_sheet"
    const val LOCKED_NOTICE = "settings_sms_parser_tester_locked_notice"
    const val SENDER_INPUT = "settings_sms_parser_tester_sender_input"
    const val BODY_INPUT = "settings_sms_parser_tester_body_input"
    const val RUN_BUTTON = "settings_sms_parser_tester_run_button"
    const val RESULT_CARD = "settings_sms_parser_tester_result_card"
    const val CREATE_RULE_BUTTON = "settings_sms_parser_tester_create_rule_button"
    const val SAVE_RULE_BUTTON = "settings_sms_parser_tester_save_rule_button"
    const val RULE_ERROR = "settings_sms_parser_tester_rule_error"
    const val SAVED_FEEDBACK = "settings_sms_parser_tester_saved_feedback"
    const val CLOSE_BUTTON = "settings_sms_parser_tester_close_button"

    fun recentSmsChip(smsId: String): String = "settings_sms_parser_tester_recent_$smsId"
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun SettingsSmsParserTesterSheet(
    isFinanceLocked: Boolean,
    recentLocalSms: List<PassbookSmsRecord>,
    onLoadRecentLocalSms: () -> Unit,
    onDiagnoseSms: suspend (sender: String, body: String) -> SmsExtractionDiagnostic,
    onSaveCustomRule: (rule: CustomSmsParserRule, onResult: (CustomSmsParserRuleSaveResult) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)

    var sender by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var diagnostic by remember { mutableStateOf<SmsExtractionDiagnostic?>(null) }
    var showInlineRuleForm by remember { mutableStateOf(false) }
    var debitKeywords by remember { mutableStateOf("debited, paid, withdrawn, spent") }
    var creditKeywords by remember { mutableStateOf("credited, received, deposited") }
    var selectedAmountIndex by remember { mutableStateOf<Int?>(null) }
    var ruleError by remember { mutableStateOf<CustomSmsParserRuleValidationError?>(null) }
    var ruleSaved by remember { mutableStateOf(false) }
    var diagnosisJob by remember { mutableStateOf<Job?>(null) }
    var diagnosisRequestId by remember { mutableStateOf(0L) }
    val coroutineScope = rememberCoroutineScope()
    val currentOnDiagnoseSms by rememberUpdatedState(onDiagnoseSms)
    val mappedRuleError = mapSmsParserRuleValidationError(ruleError)
    val senderErrorMessage =
        mappedRuleError?.takeIf { it.field == SmsParserRuleValidationField.SENDER }?.message
    val keywordErrorMessage =
        mappedRuleError?.takeIf { it.field == SmsParserRuleValidationField.KEYWORDS }?.message
    val creditKeywordErrorMessage =
        mappedRuleError
            ?.takeIf { it.error == CustomSmsParserRuleValidationError.NO_DIRECTION_KEYWORDS }
            ?.message
    val fallbackErrorMessage =
        mappedRuleError
            ?.takeIf {
                it.field != SmsParserRuleValidationField.SENDER &&
                    it.field != SmsParserRuleValidationField.KEYWORDS
            }?.message

    fun runDiagnosis(
        targetSender: String,
        targetBody: String,
    ) {
        diagnosisJob?.cancel()
        val requestId = diagnosisRequestId + 1L
        diagnosisRequestId = requestId
        diagnosisJob =
            coroutineScope.launch {
                val result = currentOnDiagnoseSms(targetSender, targetBody)
                if (diagnosisRequestId == requestId) {
                    diagnostic = result
                }
            }
    }

    LaunchedEffect(isFinanceLocked) {
        if (isFinanceLocked) {
            diagnosisJob?.cancel()
            diagnosisJob = null
            diagnosisRequestId += 1L
            sender = ""
            body = ""
            diagnostic = null
            showInlineRuleForm = false
            selectedAmountIndex = null
            ruleError = null
            ruleSaved = false
        } else {
            onLoadRecentLocalSms()
        }
    }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = SettingsSmsParserTesterTestTags.SHEET,
        scrollable = false,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.settings_sms_parser_tester_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.settings_sms_parser_tester_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (isFinanceLocked) {
                item(key = "locked_notice") {
                    AccessibleStatusBanner(
                        message = stringResource(R.string.settings_sms_parser_tester_locked_message),
                        severity = AccessibleStatusBannerSeverity.Warning,
                        liveRegionMode = LiveRegionMode.Polite,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.testTag(SettingsSmsParserTesterTestTags.LOCKED_NOTICE),
                    )
                }
            } else {
                if (recentLocalSms.isNotEmpty()) {
                    item(key = "recent_sms") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = stringResource(R.string.settings_sms_parser_tester_pick_recent),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.semantics { heading() },
                            )
                            RecentSmsSelectorStrip(
                                messages = recentLocalSms,
                                isSelected = { sms -> sender == sms.senderAddress && body == sms.body },
                                onSelect = { sms ->
                                    sender = sms.senderAddress
                                    body = sms.body
                                    showInlineRuleForm = false
                                    ruleSaved = false
                                    ruleError = null
                                    runDiagnosis(sms.senderAddress, sms.body)
                                },
                                chipTestTag = { sms -> SettingsSmsParserTesterTestTags.recentSmsChip(sms.smsId) },
                            )
                        }
                    }
                }

                item(key = "inputs") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrivateSmsLabeledTextField(
                            value = sender,
                            onValueChange = {
                                sender = it
                                ruleSaved = false
                                ruleError = null
                            },
                            label = stringResource(R.string.settings_sms_parser_tester_sender_label),
                            placeholder = stringResource(R.string.settings_sms_parser_tester_sender_placeholder),
                            singleLine = true,
                            isError = senderErrorMessage != null,
                            errorSpokenMessage = senderErrorMessage,
                            errorContent = senderErrorMessage?.let { {} },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag(SettingsSmsParserTesterTestTags.SENDER_INPUT),
                        )
                        senderErrorMessage?.let { errorText ->
                            AccessibleInlineStatusText(
                                text = errorText,
                                tone = AccessibleInlineStatusTone.Error,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .testTag(SettingsSmsParserTesterTestTags.RULE_ERROR),
                            )
                        }
                        PrivateSmsLabeledTextField(
                            value = body,
                            onValueChange = {
                                body = it
                                ruleSaved = false
                            },
                            label = stringResource(R.string.settings_sms_parser_tester_body_label),
                            placeholder = stringResource(R.string.settings_sms_parser_tester_body_placeholder),
                            singleLine = false,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag(SettingsSmsParserTesterTestTags.BODY_INPUT),
                        )
                        Button(
                            onClick = {
                                showInlineRuleForm = false
                                ruleSaved = false
                                ruleError = null
                                runDiagnosis(sender, body)
                            },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag(SettingsSmsParserTesterTestTags.RUN_BUTTON),
                        ) {
                            Text(stringResource(R.string.settings_sms_parser_tester_run_action))
                        }
                    }
                }

                diagnostic?.let { result ->
                    item(key = "result") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag(SettingsSmsParserTesterTestTags.RESULT_CARD),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SmsParserDiagnosticSummary(diagnostic = result)

                                if (result.numericCandidates.isNotEmpty()) {
                                    Text(
                                        text = stringResource(R.string.settings_sms_parser_tester_candidates_label),
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.semantics { heading() },
                                    )
                                    PrivateSmsSingleSelectChipGroup(
                                        layout = SingleSelectChipLayout.FlowWrap,
                                        horizontalSpacing = 6.dp,
                                        verticalSpacing = 6.dp,
                                    ) {
                                        result.numericCandidates.take(6).forEach { candidate ->
                                            RadioChip(
                                                selected = selectedAmountIndex == candidate.index,
                                                onClick = {
                                                    selectedAmountIndex =
                                                        if (selectedAmountIndex == candidate.index) null else candidate.index
                                                    ruleError = null
                                                },
                                                label = { Text("#${candidate.index + 1}: ${candidate.rawText}") },
                                            )
                                        }
                                    }
                                }

                                val nonOverridable = isNonOverridableSmsRejection(result.rejectionReason)

                                val hasSmsInput = sender.isNotBlank() && body.isNotBlank()
                                val canCreateInlineRule = !nonOverridable && !result.isCaptured && hasSmsInput
                                if (canCreateInlineRule) {
                                    if (!showInlineRuleForm) {
                                        OutlinedButton(
                                            onClick = { showInlineRuleForm = true },
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(min = 48.dp)
                                                    .testTag(SettingsSmsParserTesterTestTags.CREATE_RULE_BUTTON),
                                        ) {
                                            Text(stringResource(R.string.settings_sms_parser_tester_create_rule_action))
                                        }
                                    } else {
                                        PrivateSmsLabeledTextField(
                                            value = debitKeywords,
                                            onValueChange = {
                                                debitKeywords = it
                                                ruleError = null
                                            },
                                            label = stringResource(R.string.settings_sms_parser_tester_debit_keywords_label),
                                            singleLine = true,
                                            isError = keywordErrorMessage != null,
                                            errorSpokenMessage = keywordErrorMessage,
                                            errorContent = keywordErrorMessage?.let { {} },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        keywordErrorMessage?.let { errorText ->
                                            AccessibleInlineStatusText(
                                                text = errorText,
                                                tone = AccessibleInlineStatusTone.Error,
                                                modifier =
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .testTag(SettingsSmsParserTesterTestTags.RULE_ERROR),
                                            )
                                        }
                                        PrivateSmsLabeledTextField(
                                            value = creditKeywords,
                                            onValueChange = {
                                                creditKeywords = it
                                                ruleError = null
                                            },
                                            label = stringResource(R.string.settings_sms_parser_tester_credit_keywords_label),
                                            singleLine = true,
                                            isError = creditKeywordErrorMessage != null,
                                            errorSpokenMessage = creditKeywordErrorMessage,
                                            errorContent = creditKeywordErrorMessage?.let { {} },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        fallbackErrorMessage?.let { errorText ->
                                            AccessibleInlineStatusText(
                                                text = errorText,
                                                tone = AccessibleInlineStatusTone.Error,
                                                modifier = Modifier.testTag(SettingsSmsParserTesterTestTags.RULE_ERROR),
                                            )
                                        }
                                        Button(
                                            onClick = {
                                                val now = System.currentTimeMillis()
                                                val rule =
                                                    CustomSmsParserRule(
                                                        ruleId = "custom_sms_rule_${UUID.randomUUID()}",
                                                        senderPattern = sender.trim(),
                                                        senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                                                        debitKeywords =
                                                            debitKeywords
                                                                .split(",")
                                                                .map { it.trim() }
                                                                .filter { it.isNotBlank() },
                                                        creditKeywords =
                                                            creditKeywords
                                                                .split(",")
                                                                .map { it.trim() }
                                                                .filter { it.isNotBlank() },
                                                        amountTokenIndex = selectedAmountIndex,
                                                        enabled = true,
                                                        createdAtEpochMillis = now,
                                                        updatedAtEpochMillis = now,
                                                    )
                                                onSaveCustomRule(rule) { saveResult ->
                                                    when (saveResult) {
                                                        is CustomSmsParserRuleSaveResult.Saved -> {
                                                            ruleError = null
                                                            showInlineRuleForm = false
                                                            ruleSaved = true
                                                            runDiagnosis(sender, body)
                                                        }
                                                        is CustomSmsParserRuleSaveResult.Invalid -> {
                                                            ruleError = saveResult.error
                                                        }
                                                    }
                                                }
                                            },
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(min = 48.dp)
                                                    .testTag(SettingsSmsParserTesterTestTags.SAVE_RULE_BUTTON),
                                        ) {
                                            Text(stringResource(R.string.settings_sms_parser_tester_save_rule_action))
                                        }
                                    }
                                }

                                if (ruleSaved) {
                                    AccessibleInlineStatusText(
                                        text = stringResource(R.string.settings_sms_parser_tester_rule_saved_feedback),
                                        tone = AccessibleInlineStatusTone.Neutral,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.testTag(SettingsSmsParserTesterTestTags.SAVED_FEEDBACK),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "close") {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(SettingsSmsParserTesterTestTags.CLOSE_BUTTON),
                ) {
                    Text(stringResource(R.string.settings_sms_parser_tester_close_action))
                }
            }
        }
    }
}
