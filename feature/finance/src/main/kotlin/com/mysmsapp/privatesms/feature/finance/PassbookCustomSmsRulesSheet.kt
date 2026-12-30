@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.decorativeSemantics
import com.mysmsapp.privatesms.core.designsystem.component.formatCustomSmsRuleValidationError
import com.mysmsapp.privatesms.core.designsystem.component.formatTransactionDirectionLabel
import com.mysmsapp.privatesms.core.designsystem.component.formatTransactionStateLabel
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.DetectedNumericCandidate
import com.mysmsapp.privatesms.core.model.ExtractionMatchSource
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import com.mysmsapp.privatesms.core.model.SmsExtractionRejectionReason
import com.mysmsapp.privatesms.core.model.UncapturedSenderGroup
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.intelligence.extractors.CustomSmsSenderMatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/**
 * Bundled callbacks for Wave N1054 custom SMS parser rules, uncaptured senders review,
 * and offline parser tester inside Passbook.
 */
data class PassbookCustomSmsRulesCallbacks(
    val onRefreshDiagnostics: () -> Unit,
    val onDiagnoseSms: suspend (senderAddress: String, body: String, overrideRules: List<CustomSmsParserRule>?) -> SmsExtractionDiagnostic,
    val onSaveRule: (CustomSmsParserRule, (CustomSmsParserRuleSaveResult) -> Unit) -> Unit,
    val onToggleRule: (String, Boolean) -> Unit,
    val onDeleteRule: (String) -> Unit,
)

val LocalPassbookCustomSmsRulesCallbacks =
    staticCompositionLocalOf<PassbookCustomSmsRulesCallbacks?> { null }

internal fun resolveActiveCustomSmsRulesCallbacks(
    showSheet: Boolean,
    isFinanceLocked: Boolean,
    callbacks: PassbookCustomSmsRulesCallbacks?,
): PassbookCustomSmsRulesCallbacks? = if (showSheet && !isFinanceLocked) callbacks else null

@Composable
internal fun PassbookCustomSmsRulesSheetHost(
    state: PassbookUiState,
    callbacks: PassbookCustomSmsRulesCallbacks,
    onDismiss: () -> Unit,
) {
    PassbookCustomSmsRulesSheet(
        rules = state.customSmsParserRules,
        uncapturedSenders = state.uncapturedSenderGroups,
        recentLocalSms = state.recentLocalSmsForTester,
        onDiagnoseSms = callbacks.onDiagnoseSms,
        onSaveRule = callbacks.onSaveRule,
        onToggleRule = callbacks.onToggleRule,
        onDeleteRule = callbacks.onDeleteRule,
        onRefreshDiagnostics = callbacks.onRefreshDiagnostics,
        onDismiss = onDismiss,
        isLoadingDiagnostics = state.isLoadingCustomSmsDiagnostics,
    )
}

internal object PassbookCustomSmsRulesTestTags {
    const val OPEN_FROM_MERCHANT_RULES_BUTTON = "passbook_open_custom_sms_rules_button"
    const val SHEET = "passbook_custom_sms_rules_sheet"
    const val TAB_UNCAPTURED = "custom_sms_rules_tab_uncaptured"
    const val TAB_RULES = "custom_sms_rules_tab_rules"
    const val TAB_TESTER = "custom_sms_rules_tab_tester"
    const val UNCAPTURED_EMPTY = "custom_sms_rules_uncaptured_empty"
    const val NEW_RULE_BUTTON = "custom_sms_rules_new_rule_button"
    const val BUILDER_CARD = "custom_sms_rules_builder_card"
    const val SENDER_INPUT = "custom_sms_rules_sender_input"
    const val DEBIT_KEYWORDS_INPUT = "custom_sms_rules_debit_keywords_input"
    const val CREDIT_KEYWORDS_INPUT = "custom_sms_rules_credit_keywords_input"
    const val CURRENCY_TOKENS_INPUT = "custom_sms_rules_currency_tokens_input"
    const val SAMPLE_BODY_INPUT = "custom_sms_rules_sample_body_input"
    const val BUILDER_ERROR = "custom_sms_rules_builder_error"
    const val LIVE_PREVIEW_CARD = "custom_sms_rules_live_preview_card"
    const val SAVE_RULE_BUTTON = "custom_sms_rules_save_button"
    const val SAVE_FEEDBACK = "custom_sms_rules_save_feedback"
    const val DIAGNOSTICS_LOADING = "custom_sms_rules_diagnostics_loading"
    const val CANCEL_BUILDER_BUTTON = "custom_sms_rules_cancel_button"
    const val SAVED_EMPTY = "custom_sms_rules_saved_empty"
    const val TESTER_SENDER_INPUT = "custom_sms_rules_tester_sender_input"
    const val TESTER_BODY_INPUT = "custom_sms_rules_tester_body_input"
    const val TESTER_RUN_BUTTON = "custom_sms_rules_tester_run_button"
    const val TESTER_RESULT_CARD = "custom_sms_rules_tester_result_card"
    const val TESTER_CREATE_RULE_BUTTON = "custom_sms_rules_tester_create_rule_button"
    const val DONE_BUTTON = "custom_sms_rules_done_button"
    const val DELETE_CONFIRM_DIALOG = "custom_sms_rules_delete_dialog"
    const val DELETE_CONFIRM_BUTTON = "custom_sms_rules_delete_confirm_button"

    fun matchModeChip(mode: CustomSmsSenderMatchMode): String = "custom_sms_rules_mode_${mode.name.lowercase(Locale.ROOT)}"

    fun amountPositionChip(index: Int?): String =
        if (index == null) "custom_sms_rules_amount_pos_auto" else "custom_sms_rules_amount_pos_$index"

    fun uncapturedRow(sender: String): String = "custom_sms_rules_uncaptured_row_$sender"

    fun uncapturedAddButton(sender: String): String = "custom_sms_rules_uncaptured_add_$sender"

    fun savedRuleRow(ruleId: String): String = "custom_sms_rules_saved_row_$ruleId"

    fun savedRuleToggle(ruleId: String): String = "custom_sms_rules_saved_toggle_$ruleId"

    fun savedRuleEdit(ruleId: String): String = "custom_sms_rules_saved_edit_$ruleId"

    fun savedRuleDelete(ruleId: String): String = "custom_sms_rules_saved_delete_$ruleId"

    fun recentSmsChip(smsId: String): String = "custom_sms_rules_recent_sms_$smsId"

    fun builderSampleSmsChip(smsId: String): String = "custom_sms_rules_builder_sample_$smsId"
}

internal enum class CustomSmsRulesSheetTab {
    UNCAPTURED,
    RULES,
    TESTER,
}

internal const val DEFAULT_CUSTOM_SMS_DEBIT_KEYWORDS = "debited, paid, withdrawn, spent"
internal const val DEFAULT_CUSTOM_SMS_CREDIT_KEYWORDS = "credited, received, deposited"
private const val LIVE_DRAFT_PREVIEW_DEBOUNCE_MS = 150L

internal data class CustomSmsRuleDraftState(
    val senderPattern: String = "",
    val matchMode: CustomSmsSenderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
    val debitKeywords: String = DEFAULT_CUSTOM_SMS_DEBIT_KEYWORDS,
    val creditKeywords: String = DEFAULT_CUSTOM_SMS_CREDIT_KEYWORDS,
    val currencyTokens: String = "",
    val amountTokenIndex: Int? = null,
    val accountKind: AccountKind? = null,
    val sampleSender: String = "",
    val sampleBody: String = "",
)

private fun CustomSmsRuleDraftState.normalizedForComparison(): CustomSmsRuleDraftState =
    copy(
        senderPattern = senderPattern.trim(),
        debitKeywords = debitKeywords.trim(),
        creditKeywords = creditKeywords.trim(),
        currencyTokens = currencyTokens.trim(),
        sampleSender = sampleSender.trim(),
        sampleBody = sampleBody.trim(),
    )

internal fun hasUnsavedCustomSmsRuleChanges(
    isBuilderOpen: Boolean,
    draft: CustomSmsRuleDraftState,
    existingRule: CustomSmsParserRule?,
    initialSampleSender: String = existingRule?.senderPattern.orEmpty(),
    initialSampleBody: String = "",
): Boolean {
    if (!isBuilderOpen) return false
    val baseline =
        if (existingRule == null) {
            CustomSmsRuleDraftState()
        } else {
            CustomSmsRuleDraftState(
                senderPattern = existingRule.senderPattern,
                matchMode = existingRule.senderMatchMode,
                debitKeywords = existingRule.debitKeywords.joinToString(", "),
                creditKeywords = existingRule.creditKeywords.joinToString(", "),
                currencyTokens = existingRule.customCurrencyTokens.joinToString(", "),
                amountTokenIndex = existingRule.amountTokenIndex,
                accountKind = existingRule.accountKind,
                sampleSender = initialSampleSender,
                sampleBody = initialSampleBody,
            )
        }
    return draft.normalizedForComparison() != baseline.normalizedForComparison()
}

internal fun findMatchingSampleSmsCandidates(
    senderPattern: String,
    matchMode: CustomSmsSenderMatchMode,
    recentLocalSms: List<PassbookSmsRecord>,
    uncapturedSenders: List<UncapturedSenderGroup>,
    limit: Int = 5,
): List<PassbookSmsRecord> {
    val cleanedPattern = senderPattern.trim()
    if (cleanedPattern.isEmpty()) return emptyList()
    val combined =
        buildList {
            addAll(recentLocalSms)
            uncapturedSenders.forEach { add(it.sampleSms) }
        }
    val seenKeys = LinkedHashSet<String>()
    val matches = mutableListOf<PassbookSmsRecord>()
    for (sms in combined) {
        if (sms.body.isBlank()) continue
        val principalCode = extractTraiPrincipalCode(sms.senderAddress)
        val senderMatches =
            CustomSmsSenderMatcher.matches(
                pattern = cleanedPattern,
                mode = matchMode,
                rawSender = sms.senderAddress,
                principalCode = principalCode,
            )
        if (senderMatches && seenKeys.add("${sms.senderAddress}\u0000${sms.body.trim()}")) {
            matches.add(sms)
            if (matches.size >= limit) break
        }
    }
    return matches
}

private fun extractTraiPrincipalCode(rawSender: String): String {
    val cleaned = rawSender.trim().uppercase(Locale.ENGLISH)
    val len = cleaned.length
    val hasPrefix = len >= 6 && cleaned[0] in 'A'..'Z' && cleaned[1] in 'A'..'Z' && cleaned[2] == '-'
    if (!hasPrefix) return cleaned
    val last = cleaned[len - 1]
    val hasSuffix = len >= 8 && cleaned[len - 2] == '-' && (last == 'P' || last == 'S' || last == 'T' || last == 'G')
    val principalEnd = if (hasSuffix) len - 2 else len
    if (principalEnd - 3 !in 3..10) return cleaned
    val principal = cleaned.substring(3, principalEnd)
    return if (principal.all { it in 'A'..'Z' || it in '0'..'9' }) principal else cleaned
}

private sealed interface CustomSmsRulePendingDiscardAction {
    data object DismissSheet : CustomSmsRulePendingDiscardAction

    data object CancelBuilder : CustomSmsRulePendingDiscardAction

    data class EditRule(
        val rule: CustomSmsParserRule,
    ) : CustomSmsRulePendingDiscardAction

    data class OpenSample(
        val sender: String,
        val body: String,
    ) : CustomSmsRulePendingDiscardAction
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun PassbookCustomSmsRulesSheet(
    rules: List<CustomSmsParserRule>,
    uncapturedSenders: List<UncapturedSenderGroup>,
    recentLocalSms: List<PassbookSmsRecord>,
    onDiagnoseSms: suspend (sender: String, body: String, overrideRules: List<CustomSmsParserRule>?) -> SmsExtractionDiagnostic,
    onSaveRule: (rule: CustomSmsParserRule, onResult: (CustomSmsParserRuleSaveResult) -> Unit) -> Unit,
    onToggleRule: (ruleId: String, enabled: Boolean) -> Unit,
    onDeleteRule: (ruleId: String) -> Unit,
    onRefreshDiagnostics: () -> Unit,
    onDismiss: () -> Unit,
    initialTab: CustomSmsRulesSheetTab = CustomSmsRulesSheetTab.UNCAPTURED,
    isLoadingDiagnostics: Boolean = false,
) {
    FlagSecureScreenEffect(enabled = true)

    LaunchedEffect(Unit) {
        onRefreshDiagnostics()
    }

    var activeTab by remember(initialTab) { mutableStateOf(initialTab) }
    var isBuilderOpen by remember { mutableStateOf(false) }
    var editingRuleId by remember { mutableStateOf<String?>(null) }
    var draftSenderPattern by remember { mutableStateOf("") }
    var draftMatchMode by remember { mutableStateOf(CustomSmsSenderMatchMode.PRINCIPAL_CODE) }
    var draftDebitKeywords by remember { mutableStateOf(DEFAULT_CUSTOM_SMS_DEBIT_KEYWORDS) }
    var draftCreditKeywords by remember { mutableStateOf(DEFAULT_CUSTOM_SMS_CREDIT_KEYWORDS) }
    var draftCurrencyTokens by remember { mutableStateOf("") }
    var draftAmountTokenIndex by remember { mutableStateOf<Int?>(null) }
    var draftAccountKind by remember { mutableStateOf<AccountKind?>(null) }
    var draftSampleSender by remember { mutableStateOf("") }
    var draftSampleBody by remember { mutableStateOf("") }
    var initialEditSampleSender by remember { mutableStateOf("") }
    var initialEditSampleBody by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<CustomSmsParserRuleValidationError?>(null) }
    var saveFeedbackMessage by remember { mutableStateOf<String?>(null) }
    var pendingDeleteRule by remember { mutableStateOf<CustomSmsParserRule?>(null) }
    var pendingDiscardAction by remember { mutableStateOf<CustomSmsRulePendingDiscardAction?>(null) }
    val savedFeedbackText = stringResource(R.string.passbook_custom_sms_rules_saved_feedback)

    var testerSender by remember { mutableStateOf("") }
    var testerBody by remember { mutableStateOf("") }
    var testerDiagnostic by remember { mutableStateOf<SmsExtractionDiagnostic?>(null) }
    var liveDraftPreview by remember { mutableStateOf<SmsExtractionDiagnostic?>(null) }
    var testerDiagnosisJob by remember { mutableStateOf<Job?>(null) }
    var testerDiagnosisRequestId by remember { mutableStateOf(0L) }
    val coroutineScope = rememberCoroutineScope()
    val currentOnDiagnoseSms by rememberUpdatedState(onDiagnoseSms)

    fun runTesterDiagnosis(
        sender: String,
        body: String,
    ) {
        testerDiagnosisJob?.cancel()
        val requestId = testerDiagnosisRequestId + 1L
        testerDiagnosisRequestId = requestId
        testerDiagnosisJob =
            coroutineScope.launch {
                val result = currentOnDiagnoseSms(sender, body, null)
                if (testerDiagnosisRequestId == requestId) {
                    testerDiagnostic = result
                }
            }
    }

    val existingEditingRule = editingRuleId?.let { id -> rules.firstOrNull { it.ruleId == id } }
    val hasUnsavedChanges =
        hasUnsavedCustomSmsRuleChanges(
            isBuilderOpen = isBuilderOpen,
            draft =
                CustomSmsRuleDraftState(
                    senderPattern = draftSenderPattern,
                    matchMode = draftMatchMode,
                    debitKeywords = draftDebitKeywords,
                    creditKeywords = draftCreditKeywords,
                    currencyTokens = draftCurrencyTokens,
                    amountTokenIndex = draftAmountTokenIndex,
                    accountKind = draftAccountKind,
                    sampleSender = draftSampleSender,
                    sampleBody = draftSampleBody,
                ),
            existingRule = existingEditingRule,
            initialSampleSender = initialEditSampleSender,
            initialSampleBody = initialEditSampleBody,
        )

    val matchingBuilderSampleSms =
        remember(draftSenderPattern, draftMatchMode, recentLocalSms, uncapturedSenders) {
            findMatchingSampleSmsCandidates(
                senderPattern = draftSenderPattern,
                matchMode = draftMatchMode,
                recentLocalSms = recentLocalSms,
                uncapturedSenders = uncapturedSenders,
            )
        }

    fun resetBuilderDraftToDefaults() {
        editingRuleId = null
        draftSenderPattern = ""
        draftMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE
        draftDebitKeywords = DEFAULT_CUSTOM_SMS_DEBIT_KEYWORDS
        draftCreditKeywords = DEFAULT_CUSTOM_SMS_CREDIT_KEYWORDS
        draftCurrencyTokens = ""
        draftAmountTokenIndex = null
        draftAccountKind = null
        draftSampleSender = ""
        draftSampleBody = ""
        initialEditSampleSender = ""
        initialEditSampleBody = ""
        validationError = null
    }

    fun applyGuidedBuilderFromSample(
        sender: String,
        body: String,
    ) {
        editingRuleId = null
        draftSenderPattern = sender.trim()
        draftMatchMode = CustomSmsSenderMatchMode.EXACT
        draftDebitKeywords = DEFAULT_CUSTOM_SMS_DEBIT_KEYWORDS
        draftCreditKeywords = DEFAULT_CUSTOM_SMS_CREDIT_KEYWORDS
        draftCurrencyTokens = ""
        draftAmountTokenIndex = null
        draftAccountKind = null
        draftSampleSender = sender.trim()
        draftSampleBody = body.trim()
        initialEditSampleSender = ""
        initialEditSampleBody = ""
        validationError = null
        saveFeedbackMessage = null
        isBuilderOpen = true
        activeTab = CustomSmsRulesSheetTab.RULES
    }

    fun executeDiscardAction(action: CustomSmsRulePendingDiscardAction) {
        when (action) {
            CustomSmsRulePendingDiscardAction.DismissSheet -> onDismiss()
            CustomSmsRulePendingDiscardAction.CancelBuilder -> {
                resetBuilderDraftToDefaults()
                isBuilderOpen = false
            }
            is CustomSmsRulePendingDiscardAction.EditRule -> {
                val rule = action.rule
                val matchedSample =
                    findMatchingSampleSmsCandidates(
                        senderPattern = rule.senderPattern,
                        matchMode = rule.senderMatchMode,
                        recentLocalSms = recentLocalSms,
                        uncapturedSenders = uncapturedSenders,
                        limit = 1,
                    ).firstOrNull()
                val prefilledSampleSender =
                    matchedSample?.senderAddress?.trim()?.ifEmpty { rule.senderPattern } ?: rule.senderPattern
                val prefilledSampleBody = matchedSample?.body?.trim().orEmpty()
                editingRuleId = rule.ruleId
                draftSenderPattern = rule.senderPattern
                draftMatchMode = rule.senderMatchMode
                draftDebitKeywords = rule.debitKeywords.joinToString(", ")
                draftCreditKeywords = rule.creditKeywords.joinToString(", ")
                draftCurrencyTokens = rule.customCurrencyTokens.joinToString(", ")
                draftAmountTokenIndex = rule.amountTokenIndex
                draftAccountKind = rule.accountKind
                draftSampleSender = prefilledSampleSender
                draftSampleBody = prefilledSampleBody
                initialEditSampleSender = prefilledSampleSender
                initialEditSampleBody = prefilledSampleBody
                validationError = null
                saveFeedbackMessage = null
                isBuilderOpen = true
            }
            is CustomSmsRulePendingDiscardAction.OpenSample -> {
                applyGuidedBuilderFromSample(sender = action.sender, body = action.body)
            }
        }
    }

    fun requestGuardedAction(action: CustomSmsRulePendingDiscardAction) {
        if (hasUnsavedChanges) {
            pendingDiscardAction = action
        } else {
            executeDiscardAction(action)
        }
    }

    fun openGuidedBuilderFromSample(
        sender: String,
        body: String,
    ) {
        requestGuardedAction(
            CustomSmsRulePendingDiscardAction.OpenSample(
                sender = sender,
                body = body,
            ),
        )
    }

    BackHandler(enabled = hasUnsavedChanges) {
        requestGuardedAction(CustomSmsRulePendingDiscardAction.DismissSheet)
    }

    fun buildDraftRule(): CustomSmsParserRule {
        val now = System.currentTimeMillis()
        val existing = editingRuleId?.let { id -> rules.firstOrNull { it.ruleId == id } }
        return CustomSmsParserRule(
            ruleId = existing?.ruleId ?: "custom_sms_rule_${UUID.randomUUID()}",
            senderPattern = draftSenderPattern.trim(),
            senderMatchMode = draftMatchMode,
            debitKeywords = parseCommaSeparatedTokens(draftDebitKeywords),
            creditKeywords = parseCommaSeparatedTokens(draftCreditKeywords),
            customCurrencyTokens = parseCommaSeparatedTokens(draftCurrencyTokens),
            amountTokenIndex = draftAmountTokenIndex,
            accountKind = draftAccountKind,
            enabled = existing?.enabled ?: true,
            createdAtEpochMillis = existing?.createdAtEpochMillis ?: now,
            updatedAtEpochMillis = now,
        )
    }

    LaunchedEffect(
        isBuilderOpen,
        draftSampleSender,
        draftSampleBody,
        draftSenderPattern,
        draftMatchMode,
        draftDebitKeywords,
        draftCreditKeywords,
        draftCurrencyTokens,
        draftAmountTokenIndex,
        draftAccountKind,
    ) {
        if (!isBuilderOpen || draftSampleBody.isBlank()) {
            liveDraftPreview = null
            return@LaunchedEffect
        }
        val effectiveSender = draftSampleSender.ifBlank { draftSenderPattern }
        val draftRule = buildDraftRule()
        delay(LIVE_DRAFT_PREVIEW_DEBOUNCE_MS)
        liveDraftPreview = currentOnDiagnoseSms(effectiveSender, draftSampleBody, listOf(draftRule))
    }

    MySmsModalBottomSheet(
        onDismissRequest = { requestGuardedAction(CustomSmsRulePendingDiscardAction.DismissSheet) },
        testTag = PassbookCustomSmsRulesTestTags.SHEET,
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
                        text = stringResource(R.string.passbook_custom_sms_rules_sheet_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.passbook_custom_sms_rules_sheet_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item(key = "tabs") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrivateSmsFilterChip(
                        selected = activeTab == CustomSmsRulesSheetTab.UNCAPTURED,
                        onClick = { activeTab = CustomSmsRulesSheetTab.UNCAPTURED },
                        label = {
                            Text(
                                stringResource(
                                    R.string.passbook_custom_sms_rules_tab_uncaptured,
                                    uncapturedSenders.size,
                                ),
                            )
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookCustomSmsRulesTestTags.TAB_UNCAPTURED),
                    )
                    PrivateSmsFilterChip(
                        selected = activeTab == CustomSmsRulesSheetTab.RULES,
                        onClick = { activeTab = CustomSmsRulesSheetTab.RULES },
                        label = {
                            Text(
                                stringResource(
                                    R.string.passbook_custom_sms_rules_tab_rules,
                                    rules.size,
                                ),
                            )
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookCustomSmsRulesTestTags.TAB_RULES),
                    )
                    PrivateSmsFilterChip(
                        selected = activeTab == CustomSmsRulesSheetTab.TESTER,
                        onClick = { activeTab = CustomSmsRulesSheetTab.TESTER },
                        label = {
                            Text(stringResource(R.string.passbook_custom_sms_rules_tab_tester))
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookCustomSmsRulesTestTags.TAB_TESTER),
                    )
                }
            }

            item(key = "divider") {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }

            if (isLoadingDiagnostics) {
                item(key = "diagnostics_loading") {
                    DiagnosticsLoadingStatusRow()
                }
            }

            saveFeedbackMessage?.let { feedback ->
                item(key = "save_feedback") {
                    AccessibleInlineStatusText(
                        text = feedback,
                        tone = AccessibleInlineStatusTone.Neutral,
                        color = MaterialTheme.colorScheme.primary,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(PassbookCustomSmsRulesTestTags.SAVE_FEEDBACK),
                    )
                }
            }

            when (activeTab) {
                CustomSmsRulesSheetTab.UNCAPTURED -> {
                    item(key = "uncaptured_intro") {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.passbook_custom_sms_rules_uncaptured_header),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                text = stringResource(R.string.passbook_custom_sms_rules_uncaptured_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (uncapturedSenders.isEmpty()) {
                        item(key = "uncaptured_empty") {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .testTag(PassbookCustomSmsRulesTestTags.UNCAPTURED_EMPTY),
                            ) {
                                Text(
                                    text = stringResource(R.string.passbook_custom_sms_rules_uncaptured_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                    } else {
                        items(
                            items = uncapturedSenders,
                            key = { group -> group.senderKey },
                        ) { group ->
                            UncapturedSenderCard(
                                group = group,
                                onAddRule = {
                                    openGuidedBuilderFromSample(
                                        sender = group.displaySender,
                                        body = group.sampleSms.body,
                                    )
                                },
                            )
                        }
                    }
                }

                CustomSmsRulesSheetTab.RULES -> {
                    if (!isBuilderOpen) {
                        item(key = "new_rule_button") {
                            Button(
                                onClick = {
                                    resetBuilderDraftToDefaults()
                                    saveFeedbackMessage = null
                                    isBuilderOpen = true
                                },
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag(PassbookCustomSmsRulesTestTags.NEW_RULE_BUTTON),
                            ) {
                                Text(stringResource(R.string.passbook_custom_sms_rules_new_rule_action))
                            }
                        }
                    } else {
                        item(key = "builder_card") {
                            GuidedCustomRuleBuilderCard(
                                isEditing = editingRuleId != null,
                                senderPattern = draftSenderPattern,
                                matchMode = draftMatchMode,
                                debitKeywords = draftDebitKeywords,
                                creditKeywords = draftCreditKeywords,
                                currencyTokens = draftCurrencyTokens,
                                amountTokenIndex = draftAmountTokenIndex,
                                accountKind = draftAccountKind,
                                sampleBody = draftSampleBody,
                                matchingSampleSms = matchingBuilderSampleSms,
                                sampleCandidates = liveDraftPreview?.numericCandidates.orEmpty(),
                                livePreview = liveDraftPreview,
                                validationError = validationError,
                                onSenderPatternChange = {
                                    draftSenderPattern = it
                                    validationError = null
                                },
                                onMatchModeChange = {
                                    draftMatchMode = it
                                    validationError = null
                                },
                                onDebitKeywordsChange = {
                                    draftDebitKeywords = it
                                    validationError = null
                                },
                                onCreditKeywordsChange = {
                                    draftCreditKeywords = it
                                    validationError = null
                                },
                                onCurrencyTokensChange = {
                                    draftCurrencyTokens = it
                                    validationError = null
                                },
                                onSampleBodyChange = {
                                    draftSampleBody = it
                                },
                                onSelectSampleSms = { sms ->
                                    draftSampleSender = sms.senderAddress.trim()
                                    draftSampleBody = sms.body.trim()
                                },
                                onAmountTokenIndexChange = {
                                    draftAmountTokenIndex = it
                                    validationError = null
                                },
                                onAccountKindChange = { draftAccountKind = it },
                                onSave = {
                                    val candidateRule = buildDraftRule()
                                    onSaveRule(candidateRule) { result ->
                                        when (result) {
                                            is CustomSmsParserRuleSaveResult.Saved -> {
                                                resetBuilderDraftToDefaults()
                                                isBuilderOpen = false
                                                pendingDiscardAction = null
                                                saveFeedbackMessage = savedFeedbackText
                                            }
                                            is CustomSmsParserRuleSaveResult.Invalid -> {
                                                validationError = result.error
                                            }
                                        }
                                    }
                                },
                                onCancel = {
                                    requestGuardedAction(CustomSmsRulePendingDiscardAction.CancelBuilder)
                                },
                            )
                        }
                    }

                    if (rules.isEmpty()) {
                        item(key = "saved_empty") {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .testTag(PassbookCustomSmsRulesTestTags.SAVED_EMPTY),
                            ) {
                                Text(
                                    text = stringResource(R.string.passbook_custom_sms_rules_saved_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                    } else {
                        items(
                            items = rules,
                            key = { rule -> rule.ruleId },
                        ) { rule ->
                            SavedCustomSmsRuleCard(
                                rule = rule,
                                onToggleEnabled = { enabled -> onToggleRule(rule.ruleId, enabled) },
                                onEdit = {
                                    requestGuardedAction(CustomSmsRulePendingDiscardAction.EditRule(rule))
                                },
                                onDelete = { pendingDeleteRule = rule },
                            )
                        }
                    }
                }

                CustomSmsRulesSheetTab.TESTER -> {
                    item(key = "tester_section") {
                        OfflineSmsParserTesterSection(
                            recentLocalSms = recentLocalSms,
                            sender = testerSender,
                            body = testerBody,
                            diagnostic = testerDiagnostic,
                            onSenderChange = { testerSender = it },
                            onBodyChange = { testerBody = it },
                            onSelectRecentSms = { sms ->
                                testerSender = sms.senderAddress
                                testerBody = sms.body
                                runTesterDiagnosis(sms.senderAddress, sms.body)
                            },
                            onRunTest = {
                                runTesterDiagnosis(testerSender, testerBody)
                            },
                            onCreateRuleFromTestedSms = {
                                openGuidedBuilderFromSample(
                                    sender = testerSender,
                                    body = testerBody,
                                )
                            },
                        )
                    }
                }
            }

            item(key = "done_button") {
                OutlinedButton(
                    onClick = { requestGuardedAction(CustomSmsRulePendingDiscardAction.DismissSheet) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PassbookCustomSmsRulesTestTags.DONE_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_custom_sms_rules_done_action))
                }
            }
        }
    }

    pendingDiscardAction?.let { action ->
        PassbookDiscardChangesDialog(
            onKeepEditing = { pendingDiscardAction = null },
            onDiscard = {
                pendingDiscardAction = null
                executeDiscardAction(action)
            },
        )
    }

    pendingDeleteRule?.let { targetRule ->
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_custom_sms_rules_delete_title),
            impactSummary =
                stringResource(
                    R.string.passbook_custom_sms_rules_delete_body,
                    targetRule.senderPattern,
                ),
            confirmLabel = stringResource(R.string.passbook_custom_sms_rules_delete_confirm),
            cancelLabel = stringResource(R.string.passbook_custom_sms_rules_cancel_action),
            onConfirm = {
                onDeleteRule(targetRule.ruleId)
                pendingDeleteRule = null
            },
            onDismiss = { pendingDeleteRule = null },
            dialogTestTag = PassbookCustomSmsRulesTestTags.DELETE_CONFIRM_DIALOG,
            confirmTestTag = PassbookCustomSmsRulesTestTags.DELETE_CONFIRM_BUTTON,
        )
    }
}

@Composable
private fun DiagnosticsLoadingStatusRow() {
    val loadingText = stringResource(R.string.passbook_custom_sms_rules_diagnostics_loading)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                }.testTag(PassbookCustomSmsRulesTestTags.DIAGNOSTICS_LOADING),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccessibleProgressIndicator(
            contentDescription = loadingText,
            variant = AccessibleProgressIndicatorVariant.Circular,
            modifier =
                Modifier
                    .size(16.dp)
                    .decorativeSemantics(),
            strokeWidth = 2.dp,
        )
        Text(
            text = loadingText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun UncapturedSenderCard(
    group: UncapturedSenderGroup,
    onAddRule: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookCustomSmsRulesTestTags.uncapturedRow(group.displaySender)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.displaySender,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.passbook_custom_sms_rules_uncaptured_count,
                                group.messageCount,
                            ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = onAddRule,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookCustomSmsRulesTestTags.uncapturedAddButton(group.displaySender)),
                ) {
                    Text(stringResource(R.string.passbook_custom_sms_rules_add_rule_action))
                }
            }
            Text(
                text = formatRejectionReason(group.sampleDiagnostic.rejectionReason),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
            )
            Text(
                text = group.sampleSms.body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun GuidedCustomRuleBuilderCard(
    isEditing: Boolean,
    senderPattern: String,
    matchMode: CustomSmsSenderMatchMode,
    debitKeywords: String,
    creditKeywords: String,
    currencyTokens: String,
    amountTokenIndex: Int?,
    accountKind: AccountKind?,
    sampleBody: String,
    matchingSampleSms: List<PassbookSmsRecord>,
    sampleCandidates: List<DetectedNumericCandidate>,
    livePreview: SmsExtractionDiagnostic?,
    validationError: CustomSmsParserRuleValidationError?,
    onSenderPatternChange: (String) -> Unit,
    onMatchModeChange: (CustomSmsSenderMatchMode) -> Unit,
    onDebitKeywordsChange: (String) -> Unit,
    onCreditKeywordsChange: (String) -> Unit,
    onCurrencyTokensChange: (String) -> Unit,
    onSampleBodyChange: (String) -> Unit,
    onSelectSampleSms: (PassbookSmsRecord) -> Unit,
    onAmountTokenIndexChange: (Int?) -> Unit,
    onAccountKindChange: (AccountKind?) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookCustomSmsRulesTestTags.BUILDER_CARD),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text =
                    stringResource(
                        if (isEditing) {
                            R.string.passbook_custom_sms_rules_builder_edit_title
                        } else {
                            R.string.passbook_custom_sms_rules_builder_create_title
                        },
                    ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )

            PrivateSmsLabeledTextField(
                value = senderPattern,
                onValueChange = onSenderPatternChange,
                label = stringResource(R.string.passbook_custom_sms_rules_sender_label),
                placeholder = stringResource(R.string.passbook_custom_sms_rules_sender_placeholder),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT),
            )

            Text(
                text = stringResource(R.string.passbook_custom_sms_rules_match_mode_label),
                style = MaterialTheme.typography.labelMedium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CustomSmsSenderMatchMode.entries.forEach { mode ->
                    PrivateSmsFilterChip(
                        selected = matchMode == mode,
                        onClick = { onMatchModeChange(mode) },
                        label = { Text(formatMatchModeLabel(mode)) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookCustomSmsRulesTestTags.matchModeChip(mode)),
                    )
                }
            }

            PrivateSmsLabeledTextField(
                value = debitKeywords,
                onValueChange = onDebitKeywordsChange,
                label = stringResource(R.string.passbook_custom_sms_rules_debit_keywords_label),
                placeholder = stringResource(R.string.passbook_custom_sms_rules_debit_keywords_placeholder),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookCustomSmsRulesTestTags.DEBIT_KEYWORDS_INPUT),
            )

            PrivateSmsLabeledTextField(
                value = creditKeywords,
                onValueChange = onCreditKeywordsChange,
                label = stringResource(R.string.passbook_custom_sms_rules_credit_keywords_label),
                placeholder = stringResource(R.string.passbook_custom_sms_rules_credit_keywords_placeholder),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookCustomSmsRulesTestTags.CREDIT_KEYWORDS_INPUT),
            )

            PrivateSmsLabeledTextField(
                value = currencyTokens,
                onValueChange = onCurrencyTokensChange,
                label = stringResource(R.string.passbook_custom_sms_rules_currency_tokens_label),
                placeholder = stringResource(R.string.passbook_custom_sms_rules_currency_tokens_placeholder),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookCustomSmsRulesTestTags.CURRENCY_TOKENS_INPUT),
            )

            if (matchingSampleSms.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.passbook_custom_sms_rules_builder_sample_pick_recent),
                    style = MaterialTheme.typography.labelMedium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    matchingSampleSms.forEach { sms ->
                        PrivateSmsFilterChip(
                            selected = sampleBody.trim() == sms.body.trim(),
                            onClick = { onSelectSampleSms(sms) },
                            label = {
                                Text(
                                    text = sms.senderAddress,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookCustomSmsRulesTestTags.builderSampleSmsChip(sms.smsId)),
                        )
                    }
                }
            }

            PrivateSmsLabeledTextField(
                value = sampleBody,
                onValueChange = onSampleBodyChange,
                label = stringResource(R.string.passbook_custom_sms_rules_builder_sample_label),
                placeholder = stringResource(R.string.passbook_custom_sms_rules_builder_sample_placeholder),
                singleLine = false,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookCustomSmsRulesTestTags.SAMPLE_BODY_INPUT),
            )

            Text(
                text = stringResource(R.string.passbook_custom_sms_rules_amount_position_label),
                style = MaterialTheme.typography.labelMedium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PrivateSmsFilterChip(
                    selected = amountTokenIndex == null,
                    onClick = { onAmountTokenIndexChange(null) },
                    label = { Text(stringResource(R.string.passbook_custom_sms_rules_amount_position_auto)) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookCustomSmsRulesTestTags.amountPositionChip(null)),
                )
                if (sampleCandidates.isNotEmpty()) {
                    sampleCandidates.take(6).forEach { candidate ->
                        PrivateSmsFilterChip(
                            selected = amountTokenIndex == candidate.index,
                            onClick = { onAmountTokenIndexChange(candidate.index) },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.passbook_custom_sms_rules_amount_position_candidate,
                                        candidate.index + 1,
                                        candidate.rawText,
                                    ),
                                )
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookCustomSmsRulesTestTags.amountPositionChip(candidate.index)),
                        )
                    }
                } else {
                    for (idx in 0..3) {
                        PrivateSmsFilterChip(
                            selected = amountTokenIndex == idx,
                            onClick = { onAmountTokenIndexChange(idx) },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.passbook_custom_sms_rules_amount_position_nth,
                                        idx + 1,
                                    ),
                                )
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookCustomSmsRulesTestTags.amountPositionChip(idx)),
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.passbook_custom_sms_rules_account_kind_label),
                style = MaterialTheme.typography.labelMedium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PrivateSmsFilterChip(
                    selected = accountKind == null,
                    onClick = { onAccountKindChange(null) },
                    label = { Text(stringResource(R.string.passbook_custom_sms_rules_account_kind_auto)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                val selectableKinds =
                    listOf(
                        AccountKind.BANK_ACCOUNT to R.string.passbook_custom_sms_rules_account_kind_bank,
                        AccountKind.CREDIT_CARD to R.string.passbook_custom_sms_rules_account_kind_card,
                        AccountKind.RUPAY_CREDIT_CARD to R.string.passbook_custom_sms_rules_account_kind_upi,
                        AccountKind.WALLET to R.string.passbook_custom_sms_rules_account_kind_wallet,
                    )
                selectableKinds.forEach { (kind, labelRes) ->
                    PrivateSmsFilterChip(
                        selected = accountKind == kind,
                        onClick = { onAccountKindChange(kind) },
                        label = { Text(stringResource(labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }

            livePreview?.let { preview ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookCustomSmsRulesTestTags.LIVE_PREVIEW_CARD),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_custom_sms_rules_live_preview_title),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        DiagnosticVerdictSummary(diagnostic = preview)
                    }
                }
            }

            validationError?.let { error ->
                AccessibleInlineStatusText(
                    text = formatCustomSmsRuleValidationError(error),
                    tone = AccessibleInlineStatusTone.Error,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookCustomSmsRulesTestTags.BUILDER_ERROR),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(PassbookCustomSmsRulesTestTags.CANCEL_BUILDER_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_custom_sms_rules_cancel_action))
                }
                Button(
                    onClick = onSave,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_custom_sms_rules_save_action))
                }
            }
        }
    }
}

@Composable
private fun SavedCustomSmsRuleCard(
    rule: CustomSmsParserRule,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookCustomSmsRulesTestTags.savedRuleRow(rule.ruleId)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = rule.senderPattern,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = formatMatchModeLabel(rule.senderMatchMode),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = rule.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag(PassbookCustomSmsRulesTestTags.savedRuleToggle(rule.ruleId)),
                )
            }
            val keywordSummary =
                buildString {
                    if (rule.debitKeywords.isNotEmpty()) {
                        append("Debit: ${rule.debitKeywords.joinToString(", ")}")
                    }
                    if (rule.creditKeywords.isNotEmpty()) {
                        if (isNotEmpty()) append(" • ")
                        append("Credit: ${rule.creditKeywords.joinToString(", ")}")
                    }
                    val amountIdx = rule.amountTokenIndex
                    if (amountIdx != null) {
                        if (isNotEmpty()) append(" • ")
                        append("Amount #${amountIdx + 1}")
                    }
                }
            if (keywordSummary.isNotBlank()) {
                Text(
                    text = keywordSummary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onEdit,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookCustomSmsRulesTestTags.savedRuleEdit(rule.ruleId)),
                ) {
                    Text(stringResource(R.string.passbook_merchant_rules_edit_action))
                }
                TextButton(
                    onClick = onDelete,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookCustomSmsRulesTestTags.savedRuleDelete(rule.ruleId)),
                ) {
                    Text(stringResource(R.string.passbook_merchant_rules_delete_action))
                }
            }
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun OfflineSmsParserTesterSection(
    recentLocalSms: List<PassbookSmsRecord>,
    sender: String,
    body: String,
    diagnostic: SmsExtractionDiagnostic?,
    onSenderChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onSelectRecentSms: (PassbookSmsRecord) -> Unit,
    onRunTest: () -> Unit,
    onCreateRuleFromTestedSms: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.passbook_custom_sms_rules_tester_header),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.passbook_custom_sms_rules_tester_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (recentLocalSms.isNotEmpty()) {
            Text(
                text = stringResource(R.string.passbook_custom_sms_rules_tester_pick_recent),
                style = MaterialTheme.typography.labelMedium,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(
                    items = recentLocalSms.take(15),
                    key = { sms -> sms.smsId },
                ) { sms ->
                    PrivateSmsFilterChip(
                        selected = sender == sms.senderAddress && body == sms.body,
                        onClick = { onSelectRecentSms(sms) },
                        label = {
                            Text(
                                text = sms.senderAddress,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookCustomSmsRulesTestTags.recentSmsChip(sms.smsId)),
                    )
                }
            }
        }

        PrivateSmsLabeledTextField(
            value = sender,
            onValueChange = onSenderChange,
            label = stringResource(R.string.passbook_custom_sms_rules_tester_sender_label),
            placeholder = stringResource(R.string.passbook_custom_sms_rules_tester_sender_placeholder),
            singleLine = true,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(PassbookCustomSmsRulesTestTags.TESTER_SENDER_INPUT),
        )

        PrivateSmsLabeledTextField(
            value = body,
            onValueChange = onBodyChange,
            label = stringResource(R.string.passbook_custom_sms_rules_tester_body_label),
            placeholder = stringResource(R.string.passbook_custom_sms_rules_tester_body_placeholder),
            singleLine = false,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(PassbookCustomSmsRulesTestTags.TESTER_BODY_INPUT),
        )

        Button(
            onClick = onRunTest,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(PassbookCustomSmsRulesTestTags.TESTER_RUN_BUTTON),
        ) {
            Text(stringResource(R.string.passbook_custom_sms_rules_tester_run_action))
        }

        diagnostic?.let { result ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookCustomSmsRulesTestTags.TESTER_RESULT_CARD),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DiagnosticVerdictSummary(diagnostic = result)

                    if (result.numericCandidates.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.passbook_custom_sms_rules_tester_candidates_label),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            result.numericCandidates.take(6).forEach { candidate ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                ) {
                                    Text(
                                        text = "#${candidate.index + 1}: ${candidate.rawText}",
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }

                    val nonOverridable =
                        result.rejectionReason == SmsExtractionRejectionReason.TRAI_PROMOTIONAL_SUFFIX ||
                            result.rejectionReason == SmsExtractionRejectionReason.PHISHING_FLAGGED ||
                            result.rejectionReason == SmsExtractionRejectionReason.OTP_CHALLENGE

                    if (nonOverridable) {
                        Text(
                            text = stringResource(R.string.passbook_custom_sms_rules_tester_guard_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (!result.isCaptured && sender.isNotBlank() && body.isNotBlank()) {
                        OutlinedButton(
                            onClick = onCreateRuleFromTestedSms,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookCustomSmsRulesTestTags.TESTER_CREATE_RULE_BUTTON),
                        ) {
                            Text(stringResource(R.string.passbook_custom_sms_rules_tester_create_rule_action))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticVerdictSummary(diagnostic: SmsExtractionDiagnostic) {
    val txn = diagnostic.transaction
    val verdictText =
        when (diagnostic.matchSource) {
            ExtractionMatchSource.BUILT_IN ->
                stringResource(R.string.passbook_custom_sms_rules_tester_verdict_built_in)
            ExtractionMatchSource.CUSTOM_RULE ->
                stringResource(R.string.passbook_custom_sms_rules_tester_verdict_custom)
            ExtractionMatchSource.NONE ->
                stringResource(R.string.passbook_custom_sms_rules_tester_verdict_rejected)
        }
    Text(
        text = verdictText,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color =
            if (txn != null) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.error
            },
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    if (txn != null) {
        val formattedAmount = InrCurrencyFormatter.formatAmount(txn.amountPaise, txn.currencyCode)
        val accountLabel = "${txn.institution} ••••${txn.last4}"
        val directionLabel = formatTransactionDirectionLabel(txn.direction)
        val stateLabel = formatTransactionStateLabel(txn.state)
        Text(
            text = "$directionLabel • $formattedAmount • $accountLabel",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = "Merchant: ${txn.merchantDisplayName} • State: $stateLabel",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Text(
            text = formatRejectionReason(diagnostic.rejectionReason),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun formatMatchModeLabel(mode: CustomSmsSenderMatchMode): String =
    when (mode) {
        CustomSmsSenderMatchMode.EXACT -> stringResource(R.string.passbook_custom_sms_rules_mode_exact)
        CustomSmsSenderMatchMode.PRINCIPAL_CODE -> stringResource(R.string.passbook_custom_sms_rules_mode_principal)
        CustomSmsSenderMatchMode.SUBSTRING -> stringResource(R.string.passbook_custom_sms_rules_mode_contains)
        CustomSmsSenderMatchMode.WILDCARD_GLOB -> stringResource(R.string.passbook_custom_sms_rules_mode_wildcard)
    }

@Composable
private fun formatRejectionReason(reason: SmsExtractionRejectionReason?): String =
    when (reason) {
        SmsExtractionRejectionReason.TRAI_PROMOTIONAL_SUFFIX ->
            stringResource(R.string.passbook_custom_sms_rules_reason_trai_promo)
        SmsExtractionRejectionReason.PHISHING_FLAGGED ->
            stringResource(R.string.passbook_custom_sms_rules_reason_phishing)
        SmsExtractionRejectionReason.OTP_CHALLENGE ->
            stringResource(R.string.passbook_custom_sms_rules_reason_otp)
        SmsExtractionRejectionReason.PROMOTIONAL_COPY ->
            stringResource(R.string.passbook_custom_sms_rules_reason_promo_copy)
        SmsExtractionRejectionReason.FAILED_TRANSACTION_GUARD ->
            stringResource(R.string.passbook_custom_sms_rules_reason_failed)
        SmsExtractionRejectionReason.MISSING_CURRENCY_TOKEN ->
            stringResource(R.string.passbook_custom_sms_rules_reason_missing_currency)
        SmsExtractionRejectionReason.MISSING_DEBIT_OR_CREDIT_VERB ->
            stringResource(R.string.passbook_custom_sms_rules_reason_missing_verb)
        SmsExtractionRejectionReason.MISSING_PRIMARY_AMOUNT ->
            stringResource(R.string.passbook_custom_sms_rules_reason_missing_amount)
        SmsExtractionRejectionReason.SCORER_EXCLUDED_PROMO_OR_SPAM ->
            stringResource(R.string.passbook_custom_sms_rules_reason_scorer_excluded)
        SmsExtractionRejectionReason.EMPTY_BODY, null ->
            stringResource(R.string.passbook_custom_sms_rules_reason_empty)
    }

private fun parseCommaSeparatedTokens(raw: String): List<String> =
    raw
        .split(",")
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
