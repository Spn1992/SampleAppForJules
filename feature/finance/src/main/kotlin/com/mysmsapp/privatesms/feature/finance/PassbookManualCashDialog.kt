package com.mysmsapp.privatesms.feature.finance

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

object PassbookManualCashTestTags {
    const val ADD_CASH_BUTTON = "passbook_add_cash_btn"
    const val DIALOG_SHEET = "passbook_manual_cash_sheet"
    const val AMOUNT_INPUT = "passbook_cash_amount_input"
    const val AMOUNT_ERROR = "passbook_cash_amount_error"
    const val MERCHANT_INPUT = "passbook_cash_merchant_input"
    const val MERCHANT_ERROR = "passbook_cash_merchant_error"
    const val DATE_INPUT = "passbook_cash_date_input"
    const val DATE_PICKER_BUTTON = "passbook_cash_date_picker_button"
    const val DATE_PICKER_CONFIRM = "passbook_cash_date_picker_confirm"
    const val DATE_PICKER_CANCEL = "passbook_cash_date_picker_cancel"
    const val NOTE_INPUT = "passbook_cash_note_input"
    const val TAGS_INPUT = "passbook_cash_tags_input"
    const val SAVE_BUTTON = "passbook_cash_save_button"
    const val CANCEL_BUTTON = "passbook_cash_cancel_button"
    const val DELETE_BUTTON = "passbook_cash_delete_button"
    const val DELETE_CONFIRM_DIALOG = "passbook_cash_delete_confirm_dialog"
    const val DELETE_CONFIRM_BUTTON = "passbook_cash_delete_confirm_button"
    const val DELETE_CANCEL_BUTTON = "passbook_cash_delete_cancel_button"
    const val CATEGORY_AUTO_CHIP = "passbook_cash_category_AUTO"
    const val AMOUNT_REVEAL_BUTTON = "passbook_cash_amount_reveal_button"
    const val AMOUNT_PRIVACY_HINT = "passbook_cash_amount_privacy_hint"
    const val DIRECTION_EXPENSE_CHIP = "passbook_cash_direction_expense"
    const val DIRECTION_INCOME_CHIP = "passbook_cash_direction_income"

    fun categoryChip(category: PassbookExpenseCategory): String = "passbook_cash_category_${category.name}"

    fun categoryChipByKey(categoryKey: PassbookCategoryKey): String = "passbook_cash_category_${categoryKey.rawKey}"
}

private val CASH_DATE_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

internal fun formatEpochMillisForCashDateDisplay(
    epochMillis: Long,
    locale: Locale = Locale.getDefault(),
): String = PassbookDateFormatters.formatCashDate(epochMillis, locale = locale, zoneId = CASH_DATE_ZONE)

internal fun fromUtcCashDatePickerSelectedMillis(utcMillis: Long): Long =
    Instant
        .ofEpochMilli(utcMillis)
        .atZone(ZoneOffset.UTC)
        .toLocalDate()
        .atTime(12, 0)
        .atZone(CASH_DATE_ZONE)
        .toInstant()
        .toEpochMilli()

internal fun fromUtcCashDatePickerStartOfDayMillis(utcMillis: Long): Long =
    fromUtcDatePickerStartOfDayMillis(utcMillis = utcMillis, zoneId = CASH_DATE_ZONE)

internal fun toCashDateStartOfDayMillis(epochMillis: Long): Long =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(CASH_DATE_ZONE)
        .toLocalDate()
        .atStartOfDay(CASH_DATE_ZONE)
        .toInstant()
        .toEpochMilli()

@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
@Composable
internal fun PassbookManualCashEditorSheet(
    existingExpense: ManualCashExpense?,
    defaultEpochMillis: Long,
    hideBalances: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (ManualCashExpense) -> Unit,
    onDelete: ((String) -> Unit)? = null,
    customCategories: List<PassbookCustomCategory> = emptyList(),
    initialCategoryKey: PassbookCategoryKey? = existingExpense?.category?.let(PassbookCategoryKey::of),
    onSaveWithCategoryKey: ((ManualCashExpense, PassbookCategoryKey?) -> Unit)? = null,
    onSaveRecurringTemplate: ((ManualRecurringTemplate) -> Unit)? = null,
    allowRepeatToggle: Boolean = existingExpense == null && onSaveRecurringTemplate != null,
) {
    val isEditing = existingExpense != null
    val initialEpochMillis = existingExpense?.occurredAtEpochMillis ?: defaultEpochMillis
    val stateKey = existingExpense?.id to existingExpense?.updatedAtEpochMillis

    val amountState =
        rememberPassbookPrivacyAmountState(
            savedPaise = existingExpense?.amountPaise,
            hideBalances = hideBalances,
            stateKey,
        )
    val initialDirection =
        if (existingExpense?.direction == TransactionDirection.CREDIT) {
            TransactionDirection.CREDIT
        } else {
            TransactionDirection.DEBIT
        }
    var selectedDirection by remember(stateKey) {
        mutableStateOf(initialDirection)
    }
    val initialMerchantText = existingExpense?.merchantName.orEmpty()
    var merchantText by remember(stateKey) {
        mutableStateOf(initialMerchantText)
    }
    var selectedCategoryKey by remember(stateKey, initialCategoryKey) {
        mutableStateOf(initialCategoryKey)
    }
    var selectedEpochMillis by remember(stateKey, initialEpochMillis) {
        mutableStateOf(initialEpochMillis)
    }
    var showDatePicker by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    val initialNoteText = existingExpense?.note.orEmpty()
    var noteText by remember(stateKey) {
        mutableStateOf(initialNoteText)
    }
    val initialTags = remember(stateKey) { existingExpense?.tags.orEmpty() }
    var tagsText by remember(stateKey) {
        mutableStateOf(existingExpense?.let { formatTransactionTags(it.tags) }.orEmpty())
    }
    var showAmountError by remember(stateKey, hideBalances) { mutableStateOf(false) }
    var showMerchantError by remember(stateKey) { mutableStateOf(false) }
    var isRepeatEnabled by remember(stateKey, allowRepeatToggle) { mutableStateOf(false) }
    var selectedCadence by remember(stateKey) { mutableStateOf(PassbookRecurringCadence.MONTHLY) }
    var selectedPostingMode by remember(stateKey) {
        mutableStateOf(PassbookManualRecurringPostingMode.CONFIRM_ON_DUE)
    }
    var repeatEndDate by remember(stateKey) { mutableStateOf<LocalDate?>(null) }
    var showRepeatEndDatePicker by remember { mutableStateOf(false) }
    var remainingCountText by remember(stateKey) { mutableStateOf("") }
    var showRemainingCountError by remember(stateKey) { mutableStateOf(false) }

    val amountDirty = amountState.isDirty
    val hasUnsavedChanges =
        amountDirty ||
            selectedDirection != initialDirection ||
            merchantText.trim() != initialMerchantText.trim() ||
            selectedCategoryKey != initialCategoryKey ||
            selectedEpochMillis != initialEpochMillis ||
            noteText.trim() != initialNoteText.trim() ||
            parseTransactionTags(tagsText) != initialTags ||
            isRepeatEnabled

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
                if (isEditing) R.string.passbook_cash_dialog_edit_title else R.string.passbook_cash_dialog_add_title,
            ),
        sheetTestTag = PassbookManualCashTestTags.DIALOG_SHEET,
        onRequestDismiss = requestDismiss,
        onPrimaryActionClick = {
            val paise = amountState.resolveRequiredPaise()
            val trimmedMerchant = merchantText.trim()
            val (remainingValid, parsedRemaining) =
                if (isRepeatEnabled && allowRepeatToggle) {
                    parseOptionalRemainingCount(remainingCountText)
                } else {
                    true to null
                }
            showAmountError = paise == null
            showMerchantError = trimmedMerchant.isEmpty()
            showRemainingCountError = !remainingValid
            if (paise != null && trimmedMerchant.isNotEmpty() && remainingValid) {
                if (isRepeatEnabled && allowRepeatToggle && onSaveRecurringTemplate != null) {
                    val startDate = PassbookManualRecurringScheduleEngine.localDateOf(selectedEpochMillis)
                    val template =
                        buildActiveManualRecurringTemplate(
                            merchantName = trimmedMerchant,
                            amountPaise = paise,
                            direction = selectedDirection,
                            categoryKey = selectedCategoryKey,
                            note = noteText,
                            tagsText = tagsText,
                            cadence = selectedCadence,
                            startDate = startDate,
                            endDate = repeatEndDate,
                            remainingCount = parsedRemaining,
                            postingMode = selectedPostingMode,
                        )
                    onSaveRecurringTemplate(template)
                    onDismiss()
                } else {
                    val updated =
                        if (existingExpense != null) {
                            existingExpense.copy(
                                merchantName = trimmedMerchant,
                                amountPaise = paise,
                                category = selectedCategoryKey?.builtInOrNull,
                                occurredAtEpochMillis = selectedEpochMillis,
                                note = noteText.trim(),
                                tags = parseTransactionTags(tagsText),
                                direction = selectedDirection,
                            )
                        } else {
                            ManualCashExpense(
                                merchantName = trimmedMerchant,
                                amountPaise = paise,
                                category = selectedCategoryKey?.builtInOrNull,
                                occurredAtEpochMillis = selectedEpochMillis,
                                note = noteText.trim(),
                                tags = parseTransactionTags(tagsText),
                                direction = selectedDirection,
                            )
                        }
                    if (onSaveWithCategoryKey != null) {
                        onSaveWithCategoryKey(updated, selectedCategoryKey)
                    } else {
                        onSave(updated)
                    }
                    onDismiss()
                }
            }
        },
        cancelButtonTestTag = PassbookManualCashTestTags.CANCEL_BUTTON,
        primaryButtonTestTag = PassbookManualCashTestTags.SAVE_BUTTON,
        showDiscardConfirm = showDiscardConfirm,
        onKeepEditing = { showDiscardConfirm = false },
        onDiscardChanges = {
            showDiscardConfirm = false
            onDismiss()
        },
        showDeleteButton = isEditing && onDelete != null,
        deleteButtonLabel = stringResource(R.string.passbook_cash_delete_button),
        deleteButtonTestTag = PassbookManualCashTestTags.DELETE_BUTTON,
        onDeleteClick = { showDeleteConfirm = true },
    ) {
        PassbookManualDirectionSelector(
            selectedDirection = selectedDirection,
            onSelectDirection = { selectedDirection = it },
            expenseChipTestTag = PassbookManualCashTestTags.DIRECTION_EXPENSE_CHIP,
            incomeChipTestTag = PassbookManualCashTestTags.DIRECTION_INCOME_CHIP,
        )

        PassbookManualEntryAmountAndMerchantFields(
            amountState = amountState,
            showAmountError = showAmountError,
            onAmountUserValueChange = { showAmountError = false },
            amountInputTestTag = PassbookManualCashTestTags.AMOUNT_INPUT,
            amountErrorTestTag = PassbookManualCashTestTags.AMOUNT_ERROR,
            amountRevealButtonTestTag = PassbookManualCashTestTags.AMOUNT_REVEAL_BUTTON,
            amountHintTestTag = PassbookManualCashTestTags.AMOUNT_PRIVACY_HINT,
            merchantText = merchantText,
            onMerchantChange = { next ->
                merchantText = next
                showMerchantError = false
            },
            showMerchantError = showMerchantError,
            merchantInputTestTag = PassbookManualCashTestTags.MERCHANT_INPUT,
            merchantErrorTestTag = PassbookManualCashTestTags.MERCHANT_ERROR,
        )

        PassbookCategoryRadioSelector(
            sectionTitle = stringResource(R.string.passbook_cash_category_label),
            nullOptionLabel = stringResource(R.string.passbook_cash_category_auto),
            selectedCategoryKey = selectedCategoryKey,
            onSelectCategoryKey = { selectedCategoryKey = it },
            customCategories = customCategories,
            nullOptionTestTag = PassbookManualCashTestTags.CATEGORY_AUTO_CHIP,
            builtInCategoryTestTag = PassbookManualCashTestTags::categoryChip,
            customCategoryTestTag = PassbookManualCashTestTags::categoryChipByKey,
        )

        ManualCashDateSelectorField(
            selectedEpochMillis = selectedEpochMillis,
            onOpenDatePicker = { showDatePicker = true },
        )

        if (allowRepeatToggle && onSaveRecurringTemplate != null) {
            PrivateSmsFilterChip(
                selected = isRepeatEnabled,
                onClick = { isRepeatEnabled = !isRepeatEnabled },
                label = { Text(stringResource(R.string.passbook_manual_recurring_repeat_toggle)) },
                role = Role.Switch,
                modifier = Modifier.testTag(PassbookManualRecurringTestTags.REPEAT_TOGGLE_CHIP),
            )
            if (isRepeatEnabled) {
                ManualRecurringScheduleFields(
                    selectedCadence = selectedCadence,
                    onSelectCadence = { selectedCadence = it },
                    selectedPostingMode = selectedPostingMode,
                    onSelectPostingMode = { selectedPostingMode = it },
                    endDate = repeatEndDate,
                    onOpenEndDatePicker = { showRepeatEndDatePicker = true },
                    onClearEndDate = { repeatEndDate = null },
                    remainingCountText = remainingCountText,
                    onRemainingCountChange = { next ->
                        remainingCountText = next
                        showRemainingCountError = false
                    },
                    showRemainingError = showRemainingCountError,
                )
            }
        }

        PassbookManualEntryNoteAndTagsFields(
            noteText = noteText,
            onNoteChange = { noteText = it },
            noteInputTestTag = PassbookManualCashTestTags.NOTE_INPUT,
            tagsText = tagsText,
            onTagsChange = { tagsText = it },
            tagsInputTestTag = PassbookManualCashTestTags.TAGS_INPUT,
        )
    }

    if (showDatePicker) {
        CashDatePickerModal(
            initialEpochMillis = selectedEpochMillis,
            confirmButtonTestTag = PassbookManualCashTestTags.DATE_PICKER_CONFIRM,
            cancelButtonTestTag = PassbookManualCashTestTags.DATE_PICKER_CANCEL,
            mapSelectedUtcMillis = ::fromUtcCashDatePickerSelectedMillis,
            onDismiss = { showDatePicker = false },
            onConfirmEpochMillis = { pickedMillis ->
                selectedEpochMillis = pickedMillis
                showDatePicker = false
            },
        )
    }

    if (showRepeatEndDatePicker) {
        val initialEndMillis =
            repeatEndDate?.let(PassbookManualRecurringScheduleEngine::dueDateNoonEpochMillis) ?: selectedEpochMillis
        CashDatePickerModal(
            initialEpochMillis = initialEndMillis,
            confirmButtonTestTag = PassbookManualRecurringTestTags.DATE_PICKER_CONFIRM,
            cancelButtonTestTag = PassbookManualRecurringTestTags.DATE_PICKER_CANCEL,
            mapSelectedUtcMillis = ::fromUtcCashDatePickerSelectedMillis,
            onDismiss = { showRepeatEndDatePicker = false },
            onConfirmEpochMillis = { pickedMillis ->
                repeatEndDate = PassbookManualRecurringScheduleEngine.localDateOf(pickedMillis)
                showRepeatEndDatePicker = false
            },
        )
    }

    if (showDeleteConfirm && existingExpense != null && onDelete != null) {
        ManualCashDeleteConfirmDialog(
            expense = existingExpense,
            hideBalances = hideBalances,
            onDismiss = { showDeleteConfirm = false },
            onConfirmDelete = {
                showDeleteConfirm = false
                onDelete(existingExpense.id)
                onDismiss()
            },
        )
    }
}

@Composable
internal fun ManualCashDateSelectorField(
    selectedEpochMillis: Long,
    onOpenDatePicker: () -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val formattedDate =
        remember(selectedEpochMillis, locale) {
            formatEpochMillisForCashDateDisplay(selectedEpochMillis, locale = locale)
        }
    PassbookDateSelectorField(
        label = stringResource(R.string.passbook_cash_date_label),
        selectedEpochMillis = selectedEpochMillis,
        unsetPlaceholder = formattedDate,
        onOpenDatePicker = onOpenDatePicker,
        pickerButtonTestTag = PassbookManualCashTestTags.DATE_PICKER_BUTTON,
        valueTextTestTag = PassbookManualCashTestTags.DATE_INPUT,
        zoneId = CASH_DATE_ZONE,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CashDatePickerModal(
    initialEpochMillis: Long,
    confirmButtonTestTag: String,
    cancelButtonTestTag: String,
    mapSelectedUtcMillis: (Long) -> Long,
    onDismiss: () -> Unit,
    onConfirmEpochMillis: (Long) -> Unit,
) {
    PassbookDatePickerModal(
        initialEpochMillis = initialEpochMillis,
        confirmButtonTestTag = confirmButtonTestTag,
        cancelButtonTestTag = cancelButtonTestTag,
        mapSelectedUtcMillis = mapSelectedUtcMillis,
        onDismiss = onDismiss,
        onConfirmEpochMillis = onConfirmEpochMillis,
        zoneId = CASH_DATE_ZONE,
    )
}

@Composable
internal fun ManualCashDeleteConfirmDialog(
    expense: ManualCashExpense,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit,
) {
    val amountDisplay = passbookMaskedAmountDisplay(expense.amountPaise, hideBalances)
    val visualBody =
        stringResource(
            R.string.passbook_cash_delete_confirm_body,
            expense.merchantName,
            amountDisplay.visualText,
        )
    val spokenBody =
        stringResource(
            R.string.passbook_cash_delete_confirm_body,
            expense.merchantName,
            amountDisplay.spokenText,
        )
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.passbook_cash_delete_confirm_title),
        impactSummary = visualBody,
        impactSummaryContentDescription = if (hideBalances) spokenBody else null,
        confirmLabel = stringResource(R.string.passbook_cash_delete_confirm_action),
        cancelLabel = stringResource(R.string.passbook_cancel),
        onConfirm = onConfirmDelete,
        onDismiss = onDismiss,
        dialogTestTag = PassbookManualCashTestTags.DELETE_CONFIRM_DIALOG,
        confirmTestTag = PassbookManualCashTestTags.DELETE_CONFIRM_BUTTON,
        dismissTestTag = PassbookManualCashTestTags.DELETE_CANCEL_BUTTON,
    )
}
