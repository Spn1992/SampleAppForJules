package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.time.LocalDate

@Suppress("TooManyFunctions")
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
    const val END_DATE_ERROR = "passbook_manual_recurring_end_date_error"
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
    const val REMINDER_TOGGLE_CHIP = "passbook_manual_recurring_reminder_toggle"
    const val DUE_PROMPT_CARD = "passbook_manual_recurring_due_card"
    const val INCOME_SECTION = "passbook_manual_recurring_income_section"

    fun reminderLeadDaysChip(days: Int): String = "passbook_manual_recurring_reminder_lead_$days"

    fun cadenceChip(cadence: PassbookRecurringCadence): String = "passbook_manual_recurring_cadence_${cadence.name}"

    fun postingModeChip(mode: PassbookManualRecurringPostingMode): String = "passbook_manual_recurring_mode_${mode.name}"

    fun lifecycleChip(state: PassbookCommitmentLifecycleState): String = "passbook_manual_recurring_lifecycle_${state.name}"

    fun categoryChip(category: PassbookExpenseCategory): String = "passbook_manual_recurring_category_${category.name}"

    fun categoryChipByKey(categoryKey: PassbookCategoryKey): String = "passbook_manual_recurring_category_${categoryKey.rawKey}"

    fun dueConfirmButton(occurrenceKey: String): String = "passbook_manual_recurring_due_confirm_$occurrenceKey"

    fun dueEditButton(occurrenceKey: String): String = "passbook_manual_recurring_due_edit_$occurrenceKey"

    fun dueSkipButton(occurrenceKey: String): String = "passbook_manual_recurring_due_skip_$occurrenceKey"

    fun incomeManageButton(templateId: String): String = "passbook_manual_recurring_income_manage_$templateId"

    fun merchantSuggestionChip(merchantName: String): String = "passbook_manual_recurring_merchant_suggestion_$merchantName"
}

private const val MAX_REMAINING_OCCURRENCES = 600

internal data class PendingManualRecurringSkipFeedback(
    val id: Long,
    val occurrence: DueManualRecurringOccurrence,
)

@Composable
internal fun rememberPassbookManualRecurringSkipHandler(
    isFinanceLocked: Boolean,
    snackbarHostState: SnackbarHostState,
    onSkipOccurrence: (DueManualRecurringOccurrence) -> Unit,
    onUndoSkipOccurrence: (DueManualRecurringOccurrence) -> Unit,
): (DueManualRecurringOccurrence) -> Unit {
    val resources = LocalResources.current
    val accessibilityManager = LocalAccessibilityManager.current
    var nextFeedbackId by remember { mutableLongStateOf(0L) }
    var pendingFeedback by remember { mutableStateOf<PendingManualRecurringSkipFeedback?>(null) }
    val latestIsFinanceLocked by rememberUpdatedState(isFinanceLocked)
    val latestOnSkip by rememberUpdatedState(onSkipOccurrence)
    val latestOnUndo by rememberUpdatedState(onUndoSkipOccurrence)

    LaunchedEffect(pendingFeedback?.id) {
        val feedback = pendingFeedback ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val message =
            resources.getString(
                R.string.passbook_manual_recurring_skipped_snackbar,
                feedback.occurrence.template.merchantName,
            )
        val undoLabel = resources.getString(R.string.passbook_bulk_undo_action)
        val result =
            showAccessibleActionSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = message,
                actionLabel = undoLabel,
            )
        if (result == SnackbarResult.ActionPerformed && !latestIsFinanceLocked) {
            latestOnUndo(feedback.occurrence)
        }
        if (pendingFeedback?.id == feedback.id) {
            pendingFeedback = null
        }
    }

    LaunchedEffect(isFinanceLocked) {
        if (isFinanceLocked) {
            pendingFeedback = null
            snackbarHostState.currentSnackbarData?.dismiss()
        }
    }

    return remember {
        { due ->
            if (!latestIsFinanceLocked) {
                latestOnSkip(due)
                nextFeedbackId += 1L
                pendingFeedback = PendingManualRecurringSkipFeedback(id = nextFeedbackId, occurrence = due)
            }
        }
    }
}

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

@Suppress("LongParameterList")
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
    showEndDateError: Boolean = false,
    reminderEnabled: Boolean = true,
    onToggleReminderEnabled: ((Boolean) -> Unit)? = null,
    selectedReminderLeadDays: Int? = null,
    onSelectReminderLeadDays: ((Int) -> Unit)? = null,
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
        if (onToggleReminderEnabled != null && onSelectReminderLeadDays != null) {
            PassbookRenewalReminderControls(
                reminderEnabled = reminderEnabled,
                onToggleReminderEnabled = onToggleReminderEnabled,
                selectedLeadDays = selectedReminderLeadDays,
                onSelectLeadDays = onSelectReminderLeadDays,
                toggleTestTag = PassbookManualRecurringTestTags.REMINDER_TOGGLE_CHIP,
                leadDaysChipTestTag = PassbookManualRecurringTestTags::reminderLeadDaysChip,
            )
        }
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
        if (showEndDateError) {
            AccessibleInlineStatusText(
                text = stringResource(R.string.passbook_manual_recurring_end_date_error),
                style = MaterialTheme.typography.bodySmall,
                tone = AccessibleInlineStatusTone.Error,
                modifier = Modifier.testTag(PassbookManualRecurringTestTags.END_DATE_ERROR),
            )
        }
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

private val LocalDateEpochDaySaver =
    Saver<LocalDate, Long>(
        save = { it.toEpochDay() },
        restore = { LocalDate.ofEpochDay(it) },
    )

private val NullableLocalDateEpochDaySaver =
    Saver<LocalDate?, Long>(
        save = { it?.toEpochDay() ?: Long.MIN_VALUE },
        restore = { if (it == Long.MIN_VALUE) null else LocalDate.ofEpochDay(it) },
    )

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
    knownMerchantNames: List<String> = emptyList(),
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
    var selectedDirection by rememberSaveable(stateKey) { mutableStateOf(initialDirection) }
    val initialMerchant = existingTemplate?.merchantName.orEmpty()
    var merchantText by rememberSaveable(stateKey) { mutableStateOf(initialMerchant) }
    val initialCategoryKey = existingTemplate?.categoryKey
    var selectedCategoryKey by rememberSaveable(stateKey) { mutableStateOf(initialCategoryKey) }
    val initialCadence = existingTemplate?.cadence ?: PassbookRecurringCadence.MONTHLY
    var selectedCadence by rememberSaveable(stateKey) { mutableStateOf(initialCadence) }
    var startDate by rememberSaveable(stateKey, defaultStartDate, stateSaver = LocalDateEpochDaySaver) {
        mutableStateOf(defaultStartDate)
    }
    var endDate by rememberSaveable(stateKey, stateSaver = NullableLocalDateEpochDaySaver) {
        mutableStateOf(existingTemplate?.endDate)
    }
    val initialRemainingText = existingTemplate?.remainingCount?.toString().orEmpty()
    var remainingCountText by rememberSaveable(stateKey) { mutableStateOf(initialRemainingText) }
    val initialPostingMode =
        existingTemplate?.postingMode ?: PassbookManualRecurringPostingMode.CONFIRM_ON_DUE
    var selectedPostingMode by rememberSaveable(stateKey) { mutableStateOf(initialPostingMode) }
    val initialReminderEnabled = existingTemplate?.reminderEnabled ?: true
    var reminderEnabled by rememberSaveable(stateKey) { mutableStateOf(initialReminderEnabled) }
    val initialReminderLeadDays = existingTemplate?.reminderLeadDays
    var selectedReminderLeadDays by rememberSaveable(stateKey) { mutableStateOf(initialReminderLeadDays) }
    val initialLifecycle = existingTemplate?.lifecycleState ?: PassbookCommitmentLifecycleState.ACTIVE
    var selectedLifecycle by rememberSaveable(stateKey) { mutableStateOf(initialLifecycle) }
    val initialNote = existingTemplate?.note.orEmpty()
    var noteText by rememberSaveable(stateKey) { mutableStateOf(initialNote) }
    val initialTags = remember(stateKey) { existingTemplate?.tags.orEmpty() }
    var tagsText by rememberSaveable(stateKey) {
        mutableStateOf(existingTemplate?.let { formatTransactionTags(it.tags) }.orEmpty())
    }

    var showStartDatePicker by rememberSaveable(stateKey) { mutableStateOf(false) }
    var showEndDatePicker by rememberSaveable(stateKey) { mutableStateOf(false) }
    var showDeleteConfirm by rememberSaveable(stateKey) { mutableStateOf(false) }
    var showDiscardConfirm by rememberSaveable(stateKey) { mutableStateOf(false) }
    var showAmountError by rememberSaveable(stateKey, hideBalances) { mutableStateOf(false) }
    var showMerchantError by rememberSaveable(stateKey) { mutableStateOf(false) }
    var showRemainingError by rememberSaveable(stateKey) { mutableStateOf(false) }
    val showEndDateError = endDate?.isBefore(startDate) == true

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
            reminderEnabled != initialReminderEnabled ||
            selectedReminderLeadDays != initialReminderLeadDays ||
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

    PassbookManualEntryFormShell(
        title =
            stringResource(
                if (isEditing) {
                    R.string.passbook_manual_recurring_sheet_edit_title
                } else {
                    R.string.passbook_manual_recurring_sheet_add_title
                },
            ),
        sheetTestTag = PassbookManualRecurringTestTags.SHEET,
        onRequestDismiss = requestDismiss,
        onPrimaryActionClick = {
            val paise = amountState.resolveRequiredPaise()
            val trimmedMerchant = merchantText.trim()
            val (remainingValid, parsedRemaining) = parseOptionalRemainingCount(remainingCountText)
            showAmountError = paise == null
            showMerchantError = trimmedMerchant.isEmpty()
            showRemainingError = !remainingValid
            val scheduleValid = remainingValid && !showEndDateError
            if (paise != null && trimmedMerchant.isNotEmpty() && scheduleValid) {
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
                            endDate = endDate,
                            remainingCount = parsedRemaining,
                            postingMode = selectedPostingMode,
                            lifecycleState = selectedLifecycle,
                            reminderEnabled = reminderEnabled,
                            reminderLeadDays = selectedReminderLeadDays,
                        )
                    } else {
                        buildActiveManualRecurringTemplate(
                            merchantName = trimmedMerchant,
                            amountPaise = paise,
                            direction = selectedDirection,
                            categoryKey = selectedCategoryKey,
                            note = noteText,
                            tagsText = tagsText,
                            cadence = selectedCadence,
                            startDate = startDate,
                            endDate = endDate,
                            remainingCount = parsedRemaining,
                            postingMode = selectedPostingMode,
                            reminderEnabled = reminderEnabled,
                            reminderLeadDays = selectedReminderLeadDays,
                        )
                    }
                onSave(template)
                onDismiss()
            }
        },
        cancelButtonTestTag = PassbookManualRecurringTestTags.CANCEL_BUTTON,
        primaryButtonTestTag = PassbookManualRecurringTestTags.SAVE_BUTTON,
        showDiscardConfirm = showDiscardConfirm,
        onKeepEditing = { showDiscardConfirm = false },
        onDiscardChanges = {
            showDiscardConfirm = false
            onDismiss()
        },
        showDeleteButton = isEditing && onDelete != null,
        deleteButtonLabel = stringResource(R.string.passbook_manual_recurring_delete_button),
        deleteButtonTestTag = PassbookManualRecurringTestTags.DELETE_BUTTON,
        onDeleteClick = { showDeleteConfirm = true },
    ) {
        PassbookManualDirectionSelector(
            selectedDirection = selectedDirection,
            onSelectDirection = { selectedDirection = it },
            expenseChipTestTag = PassbookManualRecurringTestTags.DIRECTION_EXPENSE_CHIP,
            incomeChipTestTag = PassbookManualRecurringTestTags.DIRECTION_INCOME_CHIP,
        )

        PassbookManualEntryAmountAndMerchantFields(
            amountState = amountState,
            showAmountError = showAmountError,
            onAmountUserValueChange = { showAmountError = false },
            amountInputTestTag = PassbookManualRecurringTestTags.AMOUNT_INPUT,
            amountErrorTestTag = PassbookManualRecurringTestTags.AMOUNT_ERROR,
            amountRevealButtonTestTag = PassbookManualRecurringTestTags.AMOUNT_REVEAL_BUTTON,
            amountHintTestTag = PassbookManualRecurringTestTags.AMOUNT_PRIVACY_HINT,
            merchantText = merchantText,
            onMerchantChange = { next ->
                merchantText = next
                showMerchantError = false
            },
            showMerchantError = showMerchantError,
            merchantInputTestTag = PassbookManualRecurringTestTags.MERCHANT_INPUT,
            merchantErrorTestTag = PassbookManualRecurringTestTags.MERCHANT_ERROR,
            knownMerchantNames = knownMerchantNames,
            merchantSuggestionChipTestTag = PassbookManualRecurringTestTags::merchantSuggestionChip,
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
        val locale = LocalLocale.current.platformLocale
        val formattedStartDate = formatEpochMillisForCashDateDisplay(startDateEpoch, locale = locale)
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
            showEndDateError = showEndDateError,
            reminderEnabled = reminderEnabled,
            onToggleReminderEnabled = { reminderEnabled = it },
            selectedReminderLeadDays = selectedReminderLeadDays,
            onSelectReminderLeadDays = { selectedReminderLeadDays = it },
        )

        if (isEditing) {
            ManualRecurringLifecycleSelector(
                selectedState = selectedLifecycle,
                onSelectState = { selectedLifecycle = it },
            )
        }

        PassbookManualEntryNoteAndTagsFields(
            noteText = noteText,
            onNoteChange = { noteText = it },
            noteInputTestTag = PassbookManualRecurringTestTags.NOTE_INPUT,
            tagsText = tagsText,
            onTagsChange = { tagsText = it },
            tagsInputTestTag = PassbookManualRecurringTestTags.TAGS_INPUT,
        )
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
