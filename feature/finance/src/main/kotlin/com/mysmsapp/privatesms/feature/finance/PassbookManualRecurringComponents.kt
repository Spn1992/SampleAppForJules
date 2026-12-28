package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.time.LocalDate

object PassbookManualRecurringTestTags {
    const val ADD_BUTTON = "passbook_manual_recurring_add_btn"
    const val SHEET = "passbook_manual_recurring_sheet"
    const val DIRECTION_EXPENSE_CHIP = "passbook_manual_recurring_direction_expense"
    const val DIRECTION_INCOME_CHIP = "passbook_manual_recurring_direction_income"
    const val AMOUNT_INPUT = "passbook_manual_recurring_amount_input"
    const val AMOUNT_ERROR = "passbook_manual_recurring_amount_error"
    const val AMOUNT_REVEAL_BUTTON = "passbook_manual_recurring_amount_reveal_button"
    const val AMOUNT_PRIVACY_HINT = "passbook_manual_recurring_amount_privacy_hint"
    const val MERCHANT_INPUT = "passbook_manual_recurring_merchant_input"
    const val MERCHANT_ERROR = "passbook_manual_recurring_merchant_error"
    const val CATEGORY_AUTO_CHIP = "passbook_manual_recurring_category_AUTO"
    const val START_DATE_BUTTON = "passbook_manual_recurring_start_date_btn"
    const val START_DATE_VALUE = "passbook_manual_recurring_start_date_val"
    const val END_DATE_BUTTON = "passbook_manual_recurring_end_date_btn"
    const val END_DATE_VALUE = "passbook_manual_recurring_end_date_val"
    const val END_DATE_CLEAR_BUTTON = "passbook_manual_recurring_end_date_clear_btn"
    const val DATE_PICKER_CONFIRM = "passbook_manual_recurring_date_picker_confirm"
    const val DATE_PICKER_CANCEL = "passbook_manual_recurring_date_picker_cancel"
    const val REMAINING_COUNT_INPUT = "passbook_manual_recurring_remaining_input"
    const val REMAINING_COUNT_ERROR = "passbook_manual_recurring_remaining_error"
    const val NOTE_INPUT = "passbook_manual_recurring_note_input"
    const val TAGS_INPUT = "passbook_manual_recurring_tags_input"
    const val SAVE_BUTTON = "passbook_manual_recurring_save_btn"
    const val CANCEL_BUTTON = "passbook_manual_recurring_cancel_btn"
    const val DELETE_BUTTON = "passbook_manual_recurring_delete_btn"
    const val DELETE_CONFIRM_DIALOG = "passbook_manual_recurring_delete_dialog"
    const val DELETE_CONFIRM_BUTTON = "passbook_manual_recurring_delete_confirm_btn"
    const val DELETE_CANCEL_BUTTON = "passbook_manual_recurring_delete_cancel_btn"
    const val REPEAT_TOGGLE_CHIP = "passbook_manual_cash_repeat_toggle"
    const val DUE_PROMPT_CARD = "passbook_manual_recurring_due_card"
    const val INCOME_SECTION = "passbook_manual_recurring_income_section"

    fun cadenceChip(cadence: PassbookRecurringCadence): String = "passbook_manual_recurring_cadence_${cadence.name}"

    fun postingModeChip(mode: PassbookManualRecurringPostingMode): String = "passbook_manual_recurring_mode_${mode.name}"

    fun lifecycleChip(state: PassbookCommitmentLifecycleState): String = "passbook_manual_recurring_lifecycle_${state.name}"

    fun categoryChip(category: PassbookExpenseCategory): String = "passbook_manual_recurring_category_${category.name}"

    fun categoryChipByKey(categoryKey: PassbookCategoryKey): String = "passbook_manual_recurring_category_${categoryKey.rawKey}"

    fun dueConfirmButton(occurrenceKey: String): String = "passbook_manual_recurring_due_confirm_$occurrenceKey"

    fun dueEditButton(occurrenceKey: String): String = "passbook_manual_recurring_due_edit_$occurrenceKey"

    fun dueSkipButton(occurrenceKey: String): String = "passbook_manual_recurring_due_skip_$occurrenceKey"

    fun incomeManageButton(templateId: String): String = "passbook_manual_recurring_income_manage_$templateId"
}

private const val MAX_REMAINING_OCCURRENCES = 600

internal fun parseOptionalRemainingCount(rawText: String): Pair<Boolean, Int?> {
    val trimmed = rawText.trim()
    if (trimmed.isEmpty()) return true to null
    val parsed = trimmed.toIntOrNull()
    return if (parsed != null && parsed in 0..MAX_REMAINING_OCCURRENCES) {
        true to parsed
    } else {
        false to null
    }
}

@Composable
internal fun PassbookDueRecurringPromptCard(
    dueOccurrences: List<DueManualRecurringOccurrence>,
    hideBalances: Boolean,
    onConfirm: (DueManualRecurringOccurrence) -> Unit,
    onEditAndLog: (DueManualRecurringOccurrence) -> Unit,
    onSkip: (DueManualRecurringOccurrence) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (dueOccurrences.isEmpty()) return
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookManualRecurringTestTags.DUE_PROMPT_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_manual_recurring_due_card_title, dueOccurrences.size),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            dueOccurrences.forEachIndexed { index, due ->
                if (index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                DueRecurringOccurrenceRow(
                    due = due,
                    hideBalances = hideBalances,
                    onConfirm = { onConfirm(due) },
                    onEditAndLog = { onEditAndLog(due) },
                    onSkip = { onSkip(due) },
                )
            }
        }
    }
}

@Composable
private fun DueRecurringOccurrenceRow(
    due: DueManualRecurringOccurrence,
    hideBalances: Boolean,
    onConfirm: () -> Unit,
    onEditAndLog: () -> Unit,
    onSkip: () -> Unit,
) {
    val template = due.template
    val amountDisplay = passbookMaskedAmountDisplay(template.amountPaise, hideBalances)
    val dueDateEpoch = PassbookManualRecurringScheduleEngine.dueDateNoonEpochMillis(due.dueDate)
    val dueDateLabel = PassbookDateFormatters.formatDayMonth(dueDateEpoch)
    val directionLabel =
        stringResource(
            if (template.isCredit) {
                R.string.passbook_cash_direction_income
            } else {
                R.string.passbook_cash_direction_expense
            },
        )
    val subtitle = stringResource(R.string.passbook_manual_recurring_due_subtitle, dueDateLabel, directionLabel)
    val rowCd =
        stringResource(
            R.string.passbook_manual_recurring_due_row_cd,
            template.merchantName,
            amountDisplay.spokenText,
            dueDateLabel,
        )
    val confirmLabel = stringResource(R.string.passbook_manual_recurring_due_confirm)
    val editLogLabel = stringResource(R.string.passbook_manual_recurring_due_edit_log)
    val skipLabel = stringResource(R.string.passbook_manual_recurring_due_skip)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clearAndSetSemantics { contentDescription = rowCd },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = template.merchantName,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            PassbookMaskedText(
                visualText = amountDisplay.visualText,
                spokenText = amountDisplay.spokenText,
                isMasked = hideBalances,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color =
                    if (template.isCredit) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PrivateSmsPrimaryButton(
                onClick = onConfirm,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .accessibleLabelWithContext(
                            visibleLabel = confirmLabel,
                            supplementalContext = template.merchantName,
                        ).testTag(PassbookManualRecurringTestTags.dueConfirmButton(due.occurrenceKey)),
            ) {
                Text(confirmLabel)
            }
            PrivateSmsOutlinedButton(
                onClick = onEditAndLog,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .accessibleLabelWithContext(
                            visibleLabel = editLogLabel,
                            supplementalContext = template.merchantName,
                        ).testTag(PassbookManualRecurringTestTags.dueEditButton(due.occurrenceKey)),
            ) {
                Text(editLogLabel)
            }
            TextButton(
                onClick = onSkip,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .accessibleLabelWithContext(
                            visibleLabel = skipLabel,
                            supplementalContext = template.merchantName,
                        ).testTag(PassbookManualRecurringTestTags.dueSkipButton(due.occurrenceKey)),
            ) {
                Text(skipLabel)
            }
        }
    }
}

@Composable
internal fun ManualRecurringScheduleFields(
    selectedCadence: PassbookRecurringCadence,
    onSelectCadence: (PassbookRecurringCadence) -> Unit,
    selectedPostingMode: PassbookManualRecurringPostingMode,
    onSelectPostingMode: (PassbookManualRecurringPostingMode) -> Unit,
    endDate: LocalDate?,
    onOpenEndDatePicker: () -> Unit,
    onClearEndDate: () -> Unit,
    remainingCountText: String,
    onRemainingCountChange: (String) -> Unit,
    showRemainingError: Boolean,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ManualRecurringCadenceSelector(
            selectedCadence = selectedCadence,
            onSelectCadence = onSelectCadence,
        )
        ManualRecurringPostingModeSelector(
            selectedPostingMode = selectedPostingMode,
            onSelectPostingMode = onSelectPostingMode,
        )
        val endDateEpoch = endDate?.let(PassbookManualRecurringScheduleEngine::dueDateNoonEpochMillis)
        val unsetPlaceholder = stringResource(R.string.passbook_manual_recurring_end_date_none)
        PassbookDateSelectorField(
            label = stringResource(R.string.passbook_manual_recurring_end_date_label),
            selectedEpochMillis = endDateEpoch,
            unsetPlaceholder = unsetPlaceholder,
            onOpenDatePicker = onOpenEndDatePicker,
            pickerButtonTestTag = PassbookManualRecurringTestTags.END_DATE_BUTTON,
            valueTextTestTag = PassbookManualRecurringTestTags.END_DATE_VALUE,
            zoneId = PassbookManualRecurringScheduleEngine.INDIA_ZONE,
        )
        if (endDate != null) {
            TextButton(
                onClick = onClearEndDate,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookManualRecurringTestTags.END_DATE_CLEAR_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_manual_recurring_end_date_clear))
            }
        }
        PrivateSmsLabeledTextField(
            value = remainingCountText,
            onValueChange = onRemainingCountChange,
            label = stringResource(R.string.passbook_manual_recurring_remaining_label),
            placeholder = stringResource(R.string.passbook_manual_recurring_remaining_placeholder),
            errorMessage =
                if (showRemainingError) {
                    stringResource(R.string.passbook_manual_recurring_remaining_error)
                } else {
                    null
                },
            errorTestTag = PassbookManualRecurringTestTags.REMAINING_COUNT_ERROR,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(PassbookManualRecurringTestTags.REMAINING_COUNT_INPUT),
        )
    }
}

@Composable
private fun ManualRecurringCadenceSelector(
    selectedCadence: PassbookRecurringCadence,
    onSelectCadence: (PassbookRecurringCadence) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionHeader(
            title = stringResource(R.string.passbook_manual_recurring_cadence_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PassbookRecurringCadence.manualEntries.forEach { cadence ->
                PrivateSmsFilterChip(
                    selected = selectedCadence == cadence,
                    onClick = { onSelectCadence(cadence) },
                    label = { Text(stringResource(cadence.labelResId)) },
                    role = Role.RadioButton,
                    modifier = Modifier.testTag(PassbookManualRecurringTestTags.cadenceChip(cadence)),
                )
            }
        }
    }
}

@Composable
private fun ManualRecurringPostingModeSelector(
    selectedPostingMode: PassbookManualRecurringPostingMode,
    onSelectPostingMode: (PassbookManualRecurringPostingMode) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionHeader(
            title = stringResource(R.string.passbook_manual_recurring_posting_mode_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PrivateSmsFilterChip(
                selected = selectedPostingMode == PassbookManualRecurringPostingMode.CONFIRM_ON_DUE,
                onClick = { onSelectPostingMode(PassbookManualRecurringPostingMode.CONFIRM_ON_DUE) },
                label = { Text(stringResource(R.string.passbook_manual_recurring_mode_confirm)) },
                role = Role.RadioButton,
                modifier =
                    Modifier.testTag(
                        PassbookManualRecurringTestTags.postingModeChip(
                            PassbookManualRecurringPostingMode.CONFIRM_ON_DUE,
                        ),
                    ),
            )
            PrivateSmsFilterChip(
                selected = selectedPostingMode == PassbookManualRecurringPostingMode.AUTO_POST,
                onClick = { onSelectPostingMode(PassbookManualRecurringPostingMode.AUTO_POST) },
                label = { Text(stringResource(R.string.passbook_manual_recurring_mode_auto)) },
                role = Role.RadioButton,
                modifier =
                    Modifier.testTag(
                        PassbookManualRecurringTestTags.postingModeChip(
                            PassbookManualRecurringPostingMode.AUTO_POST,
                        ),
                    ),
            )
        }
    }
}

@Composable
private fun ManualRecurringLifecycleSelector(
    selectedState: PassbookCommitmentLifecycleState,
    onSelectState: (PassbookCommitmentLifecycleState) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionHeader(
            title = stringResource(R.string.passbook_recurring_sheet_status_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PassbookCommitmentLifecycleState.entries.forEach { state ->
                val labelRes =
                    when (state) {
                        PassbookCommitmentLifecycleState.ACTIVE -> R.string.passbook_recurring_lifecycle_active
                        PassbookCommitmentLifecycleState.PAUSED -> R.string.passbook_recurring_lifecycle_paused
                        PassbookCommitmentLifecycleState.CANCELLED -> R.string.passbook_recurring_lifecycle_cancelled
                    }
                PrivateSmsFilterChip(
                    selected = selectedState == state,
                    onClick = { onSelectState(state) },
                    label = { Text(stringResource(labelRes)) },
                    role = Role.RadioButton,
                    modifier = Modifier.testTag(PassbookManualRecurringTestTags.lifecycleChip(state)),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
@Composable
internal fun PassbookManualRecurringTemplateSheet(
    existingTemplate: ManualRecurringTemplate?,
    defaultEpochMillis: Long,
    hideBalances: Boolean,
    customCategories: List<PassbookCustomCategory> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (ManualRecurringTemplate) -> Unit,
    onDelete: ((String) -> Unit)? = null,
) {
    val isEditing = existingTemplate != null
    val stateKey = existingTemplate?.id to existingTemplate?.updatedAtEpochMillis
    val defaultStartDate =
        remember(existingTemplate, defaultEpochMillis) {
            existingTemplate?.startDate ?: PassbookManualRecurringScheduleEngine.localDateOf(defaultEpochMillis)
        }

    val amountState =
        rememberPassbookPrivacyAmountState(
            savedPaise = existingTemplate?.amountPaise,
            hideBalances = hideBalances,
            stateKey,
        )
    val initialDirection =
        if (existingTemplate?.direction == TransactionDirection.CREDIT) {
            TransactionDirection.CREDIT
        } else {
            TransactionDirection.DEBIT
        }
    var selectedDirection by remember(stateKey) { mutableStateOf(initialDirection) }
    val initialMerchant = existingTemplate?.merchantName.orEmpty()
    var merchantText by remember(stateKey) { mutableStateOf(initialMerchant) }
    val initialCategoryKey = existingTemplate?.categoryKey
    var selectedCategoryKey by remember(stateKey) { mutableStateOf(initialCategoryKey) }
    val initialCadence = existingTemplate?.cadence ?: PassbookRecurringCadence.MONTHLY
    var selectedCadence by remember(stateKey) { mutableStateOf(initialCadence) }
    var startDate by remember(stateKey, defaultStartDate) { mutableStateOf(defaultStartDate) }
    var endDate by remember(stateKey) { mutableStateOf(existingTemplate?.endDate) }
    val initialRemainingText = existingTemplate?.remainingCount?.toString().orEmpty()
    var remainingCountText by remember(stateKey) { mutableStateOf(initialRemainingText) }
    val initialPostingMode =
        existingTemplate?.postingMode ?: PassbookManualRecurringPostingMode.CONFIRM_ON_DUE
    var selectedPostingMode by remember(stateKey) { mutableStateOf(initialPostingMode) }
    val initialLifecycle = existingTemplate?.lifecycleState ?: PassbookCommitmentLifecycleState.ACTIVE
    var selectedLifecycle by remember(stateKey) { mutableStateOf(initialLifecycle) }
    val initialNote = existingTemplate?.note.orEmpty()
    var noteText by remember(stateKey) { mutableStateOf(initialNote) }
    val initialTags = remember(stateKey) { existingTemplate?.tags.orEmpty() }
    var tagsText by remember(stateKey) {
        mutableStateOf(existingTemplate?.let { formatTransactionTags(it.tags) }.orEmpty())
    }

    var showStartDatePicker by remember { mutableStateOf(false) }
    var showEndDatePicker by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var showAmountError by remember(stateKey, hideBalances) { mutableStateOf(false) }
    var showMerchantError by remember(stateKey) { mutableStateOf(false) }
    var showRemainingError by remember(stateKey) { mutableStateOf(false) }

    val hasUnsavedChanges =
        amountState.isDirty ||
            selectedDirection != initialDirection ||
            merchantText.trim() != initialMerchant.trim() ||
            selectedCategoryKey != initialCategoryKey ||
            selectedCadence != initialCadence ||
            startDate != defaultStartDate ||
            endDate != existingTemplate?.endDate ||
            remainingCountText.trim() != initialRemainingText.trim() ||
            selectedPostingMode != initialPostingMode ||
            selectedLifecycle != initialLifecycle ||
            noteText.trim() != initialNote.trim() ||
            parseTransactionTags(tagsText) != initialTags

    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        testTag = PassbookManualRecurringTestTags.SHEET,
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text =
                    stringResource(
                        if (isEditing) {
                            R.string.passbook_manual_recurring_sheet_edit_title
                        } else {
                            R.string.passbook_manual_recurring_sheet_add_title
                        },
                    ),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )

            ManualRecurringDirectionSelector(
                selectedDirection = selectedDirection,
                onSelectDirection = { selectedDirection = it },
            )

            PassbookPrivacyAmountField(
                state = amountState,
                label = stringResource(R.string.passbook_cash_amount_label),
                placeholder = stringResource(R.string.passbook_cash_amount_placeholder),
                privacyHint = stringResource(R.string.passbook_cash_privacy_preserved_hint),
                revealContentDescription = stringResource(R.string.passbook_cash_privacy_reveal_cd),
                hideContentDescription = stringResource(R.string.passbook_cash_privacy_hide_cd),
                errorMessage =
                    if (showAmountError) {
                        stringResource(R.string.passbook_cash_amount_error)
                    } else {
                        null
                    },
                onUserValueChange = { showAmountError = false },
                inputTestTag = PassbookManualRecurringTestTags.AMOUNT_INPUT,
                errorTestTag = PassbookManualRecurringTestTags.AMOUNT_ERROR,
                revealButtonTestTag = PassbookManualRecurringTestTags.AMOUNT_REVEAL_BUTTON,
                hintTestTag = PassbookManualRecurringTestTags.AMOUNT_PRIVACY_HINT,
                modifier = Modifier.fillMaxWidth(),
            )

            PrivateSmsLabeledTextField(
                value = merchantText,
                onValueChange = { next ->
                    merchantText = next
                    showMerchantError = false
                },
                label = stringResource(R.string.passbook_cash_merchant_label),
                placeholder = stringResource(R.string.passbook_cash_merchant_placeholder),
                errorMessage =
                    if (showMerchantError) {
                        stringResource(R.string.passbook_cash_merchant_error)
                    } else {
                        null
                    },
                errorTestTag = PassbookManualRecurringTestTags.MERCHANT_ERROR,
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookManualRecurringTestTags.MERCHANT_INPUT),
            )

            PassbookCategoryRadioSelector(
                sectionTitle = stringResource(R.string.passbook_cash_category_label),
                nullOptionLabel = stringResource(R.string.passbook_cash_category_auto),
                selectedCategoryKey = selectedCategoryKey,
                onSelectCategoryKey = { selectedCategoryKey = it },
                customCategories = customCategories,
                nullOptionTestTag = PassbookManualRecurringTestTags.CATEGORY_AUTO_CHIP,
                builtInCategoryTestTag = PassbookManualRecurringTestTags::categoryChip,
                customCategoryTestTag = PassbookManualRecurringTestTags::categoryChipByKey,
            )

            val startDateEpoch = PassbookManualRecurringScheduleEngine.dueDateNoonEpochMillis(startDate)
            val formattedStartDate = formatEpochMillisForCashDateDisplay(startDateEpoch)
            PassbookDateSelectorField(
                label = stringResource(R.string.passbook_manual_recurring_start_date_label),
                selectedEpochMillis = startDateEpoch,
                unsetPlaceholder = formattedStartDate,
                onOpenDatePicker = { showStartDatePicker = true },
                pickerButtonTestTag = PassbookManualRecurringTestTags.START_DATE_BUTTON,
                valueTextTestTag = PassbookManualRecurringTestTags.START_DATE_VALUE,
                zoneId = PassbookManualRecurringScheduleEngine.INDIA_ZONE,
            )

            ManualRecurringScheduleFields(
                selectedCadence = selectedCadence,
                onSelectCadence = { selectedCadence = it },
                selectedPostingMode = selectedPostingMode,
                onSelectPostingMode = { selectedPostingMode = it },
                endDate = endDate,
                onOpenEndDatePicker = { showEndDatePicker = true },
                onClearEndDate = { endDate = null },
                remainingCountText = remainingCountText,
                onRemainingCountChange = { next ->
                    remainingCountText = next
                    showRemainingError = false
                },
                showRemainingError = showRemainingError,
            )

            if (isEditing) {
                ManualRecurringLifecycleSelector(
                    selectedState = selectedLifecycle,
                    onSelectState = { selectedLifecycle = it },
                )
            }

            PrivateSmsLabeledTextField(
                value = noteText,
                onValueChange = { noteText = it },
                label = stringResource(R.string.passbook_detail_note_label),
                placeholder = stringResource(R.string.passbook_detail_note_placeholder),
                singleLine = false,
                maxLines = 3,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookManualRecurringTestTags.NOTE_INPUT),
            )

            PrivateSmsLabeledTextField(
                value = tagsText,
                onValueChange = { tagsText = it },
                label = stringResource(R.string.passbook_detail_tags_label),
                placeholder = stringResource(R.string.passbook_detail_tags_placeholder),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookManualRecurringTestTags.TAGS_INPUT),
            )

            if (isEditing && onDelete != null) {
                PrivateSmsOutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookManualRecurringTestTags.DELETE_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_manual_recurring_delete_button))
                }
            }

            PassbookSheetActionFooter(
                primaryLabel = stringResource(R.string.passbook_cash_save_button),
                onDismiss = requestDismiss,
                onPrimaryClick = {
                    val paise = amountState.resolveRequiredPaise()
                    val trimmedMerchant = merchantText.trim()
                    val (remainingValid, parsedRemaining) = parseOptionalRemainingCount(remainingCountText)
                    showAmountError = paise == null
                    showMerchantError = trimmedMerchant.isEmpty()
                    showRemainingError = !remainingValid
                    if (paise != null && trimmedMerchant.isNotEmpty() && remainingValid) {
                        val effectiveEndDate = endDate?.takeIf { !it.isBefore(startDate) }
                        val template =
                            if (existingTemplate != null) {
                                existingTemplate.copy(
                                    merchantName = trimmedMerchant,
                                    amountPaise = paise,
                                    direction = selectedDirection,
                                    categoryKey = selectedCategoryKey,
                                    note = noteText.trim(),
                                    tags = parseTransactionTags(tagsText),
                                    cadence = selectedCadence,
                                    startDate = startDate,
                                    endDate = effectiveEndDate,
                                    remainingCount = parsedRemaining,
                                    postingMode = selectedPostingMode,
                                    lifecycleState = selectedLifecycle,
                                )
                            } else {
                                ManualRecurringTemplate(
                                    merchantName = trimmedMerchant,
                                    amountPaise = paise,
                                    direction = selectedDirection,
                                    categoryKey = selectedCategoryKey,
                                    note = noteText.trim(),
                                    tags = parseTransactionTags(tagsText),
                                    cadence = selectedCadence,
                                    startDate = startDate,
                                    endDate = effectiveEndDate,
                                    remainingCount = parsedRemaining,
                                    postingMode = selectedPostingMode,
                                    lifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
                                )
                            }
                        onSave(template)
                        onDismiss()
                    }
                },
                cancelButtonTestTag = PassbookManualRecurringTestTags.CANCEL_BUTTON,
                primaryButtonTestTag = PassbookManualRecurringTestTags.SAVE_BUTTON,
            )
        }
    }

    if (showStartDatePicker) {
        CashDatePickerModal(
            initialEpochMillis = PassbookManualRecurringScheduleEngine.dueDateNoonEpochMillis(startDate),
            confirmButtonTestTag = PassbookManualRecurringTestTags.DATE_PICKER_CONFIRM,
            cancelButtonTestTag = PassbookManualRecurringTestTags.DATE_PICKER_CANCEL,
            mapSelectedUtcMillis = ::fromUtcCashDatePickerSelectedMillis,
            onDismiss = { showStartDatePicker = false },
            onConfirmEpochMillis = { pickedMillis ->
                startDate = PassbookManualRecurringScheduleEngine.localDateOf(pickedMillis)
                showStartDatePicker = false
            },
        )
    }

    if (showEndDatePicker) {
        val initialEndMillis =
            PassbookManualRecurringScheduleEngine.dueDateNoonEpochMillis(endDate ?: startDate)
        CashDatePickerModal(
            initialEpochMillis = initialEndMillis,
            confirmButtonTestTag = PassbookManualRecurringTestTags.DATE_PICKER_CONFIRM,
            cancelButtonTestTag = PassbookManualRecurringTestTags.DATE_PICKER_CANCEL,
            mapSelectedUtcMillis = ::fromUtcCashDatePickerSelectedMillis,
            onDismiss = { showEndDatePicker = false },
            onConfirmEpochMillis = { pickedMillis ->
                endDate = PassbookManualRecurringScheduleEngine.localDateOf(pickedMillis)
                showEndDatePicker = false
            },
        )
    }

    if (showDeleteConfirm && existingTemplate != null && onDelete != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_manual_recurring_delete_confirm_title),
            impactSummary =
                stringResource(
                    R.string.passbook_manual_recurring_delete_confirm_body,
                    existingTemplate.merchantName,
                ),
            confirmLabel = stringResource(R.string.passbook_manual_recurring_delete_confirm_action),
            cancelLabel = stringResource(R.string.passbook_cancel),
            onConfirm = {
                showDeleteConfirm = false
                onDelete(existingTemplate.id)
                onDismiss()
            },
            onDismiss = { showDeleteConfirm = false },
            dialogTestTag = PassbookManualRecurringTestTags.DELETE_CONFIRM_DIALOG,
            confirmTestTag = PassbookManualRecurringTestTags.DELETE_CONFIRM_BUTTON,
            dismissTestTag = PassbookManualRecurringTestTags.DELETE_CANCEL_BUTTON,
        )
    }

    if (showDiscardConfirm) {
        PassbookDiscardChangesDialog(
            onKeepEditing = { showDiscardConfirm = false },
            onDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
        )
    }
}

@Composable
private fun ManualRecurringDirectionSelector(
    selectedDirection: TransactionDirection,
    onSelectDirection: (TransactionDirection) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_cash_direction_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PrivateSmsFilterChip(
                selected = selectedDirection == TransactionDirection.DEBIT,
                onClick = { onSelectDirection(TransactionDirection.DEBIT) },
                label = { Text(stringResource(R.string.passbook_cash_direction_expense)) },
                role = Role.RadioButton,
                modifier = Modifier.testTag(PassbookManualRecurringTestTags.DIRECTION_EXPENSE_CHIP),
            )
            PrivateSmsFilterChip(
                selected = selectedDirection == TransactionDirection.CREDIT,
                onClick = { onSelectDirection(TransactionDirection.CREDIT) },
                label = { Text(stringResource(R.string.passbook_cash_direction_income)) },
                role = Role.RadioButton,
                modifier = Modifier.testTag(PassbookManualRecurringTestTags.DIRECTION_INCOME_CHIP),
            )
        }
    }
}

@Composable
internal fun RecurringManualIncomeSection(
    incomeTemplates: List<ManualRecurringTemplate>,
    hideBalances: Boolean,
    onManageTemplate: ((ManualRecurringTemplate) -> Unit)?,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookManualRecurringTestTags.INCOME_SECTION),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_manual_recurring_income_section_title, incomeTemplates.size),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        incomeTemplates.forEach { template ->
            val amountDisplay = passbookMaskedAmountDisplay(template.amountPaise, hideBalances)
            val cadenceLabel = stringResource(template.cadence.labelResId)
            val statusLabel =
                when (template.lifecycleState) {
                    PassbookCommitmentLifecycleState.ACTIVE ->
                        stringResource(R.string.passbook_recurring_lifecycle_active)
                    PassbookCommitmentLifecycleState.PAUSED ->
                        stringResource(R.string.passbook_recurring_lifecycle_paused)
                    PassbookCommitmentLifecycleState.CANCELLED ->
                        stringResource(R.string.passbook_recurring_lifecycle_cancelled)
                }
            val manageLabel = stringResource(R.string.passbook_recurring_manage_action)
            AdaptiveKeyValueRow(
                modifier = Modifier.padding(vertical = 4.dp),
                horizontalSpacing = 8.dp,
                verticalSpacing = 4.dp,
                labelContent = { labelModifier ->
                    Column(modifier = labelModifier) {
                        Text(
                            text = template.merchantName,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text =
                                stringResource(
                                    R.string.passbook_manual_recurring_income_row_detail,
                                    cadenceLabel,
                                    statusLabel,
                                ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                valueContent = {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        PassbookMaskedText(
                            visualText = amountDisplay.visualText,
                            spokenText = amountDisplay.spokenText,
                            isMasked = hideBalances,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (onManageTemplate != null) {
                            TextButton(
                                onClick = { onManageTemplate(template) },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .accessibleLabelWithContext(
                                            visibleLabel = manageLabel,
                                            supplementalContext = template.merchantName,
                                        ).testTag(PassbookManualRecurringTestTags.incomeManageButton(template.id)),
                            ) {
                                Text(
                                    text = manageLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                },
            )
        }
    }
}
