package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.Instant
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

    fun categoryChip(category: PassbookExpenseCategory): String = "passbook_cash_category_${category.name}"

    fun categoryChipByKey(categoryKey: PassbookCategoryKey): String = "passbook_cash_category_${categoryKey.rawKey}"
}

private val CASH_DATE_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

internal fun formatEpochMillisForCashDateDisplay(
    epochMillis: Long,
    locale: Locale = Locale.getDefault(),
): String = PassbookDateFormatters.formatCashDate(epochMillis, locale = locale, zoneId = CASH_DATE_ZONE)

internal fun toUtcCashDatePickerInitialMillis(epochMillis: Long): Long =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(CASH_DATE_ZONE)
        .toLocalDate()
        .atStartOfDay(ZoneOffset.UTC)
        .toInstant()
        .toEpochMilli()

internal fun fromUtcCashDatePickerSelectedMillis(utcMillis: Long): Long =
    Instant
        .ofEpochMilli(utcMillis)
        .atZone(ZoneOffset.UTC)
        .toLocalDate()
        .atTime(12, 0)
        .atZone(CASH_DATE_ZONE)
        .toInstant()
        .toEpochMilli()

@OptIn(ExperimentalMaterial3Api::class)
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
) {
    val isEditing = existingExpense != null
    val initialEpochMillis = existingExpense?.occurredAtEpochMillis ?: defaultEpochMillis
    val stateKey = existingExpense?.id to existingExpense?.updatedAtEpochMillis

    var isAmountRevealed by remember(stateKey, hideBalances) { mutableStateOf(false) }
    var hasUserEditedAmount by remember(stateKey, hideBalances) { mutableStateOf(false) }
    val isAmountMasked = isEditing && hideBalances && !isAmountRevealed

    val initialAmountText =
        remember(stateKey, hideBalances) {
            if (isEditing && hideBalances) {
                ""
            } else {
                existingExpense?.let { PassbookBudgetCalculator.formatPaiseForInput(it.amountPaise) }.orEmpty()
            }
        }
    var amountText by remember(stateKey, hideBalances) {
        mutableStateOf(initialAmountText)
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

    val amountDirty =
        if (isEditing && hideBalances) {
            hasUserEditedAmount &&
                amountText.trim() !=
                (
                    if (isAmountRevealed) {
                        PassbookBudgetCalculator.formatPaiseForInput(existingExpense!!.amountPaise)
                    } else {
                        ""
                    }
                )
        } else {
            amountText.trim() != initialAmountText.trim()
        }
    val hasUnsavedChanges =
        amountDirty ||
            merchantText.trim() != initialMerchantText.trim() ||
            selectedCategoryKey != initialCategoryKey ||
            selectedEpochMillis != initialEpochMillis ||
            noteText.trim() != initialNoteText.trim() ||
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
        testTag = PassbookManualCashTestTags.DIALOG_SHEET,
        containerColor = MaterialTheme.colorScheme.surface,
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
                        if (isEditing) R.string.passbook_cash_dialog_edit_title else R.string.passbook_cash_dialog_add_title,
                    ),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )

            PrivateSmsLabeledTextField(
                value = amountText,
                onValueChange = { next ->
                    amountText = next
                    hasUserEditedAmount = true
                    showAmountError = false
                },
                label = stringResource(R.string.passbook_cash_amount_label),
                placeholder = stringResource(R.string.passbook_cash_amount_placeholder),
                errorMessage =
                    if (showAmountError) {
                        stringResource(R.string.passbook_cash_amount_error)
                    } else {
                        null
                    },
                errorTestTag = PassbookManualCashTestTags.AMOUNT_ERROR,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookManualCashTestTags.AMOUNT_INPUT),
            )

            if (existingExpense != null && hideBalances) {
                val revealCd =
                    stringResource(
                        if (isAmountMasked) {
                            R.string.passbook_cash_privacy_reveal_cd
                        } else {
                            R.string.passbook_cash_privacy_hide_cd
                        },
                    )
                val revealStateDesc =
                    stringResource(
                        if (isAmountMasked) {
                            R.string.passbook_detail_privacy_state_hidden
                        } else {
                            R.string.passbook_detail_privacy_state_visible
                        },
                    )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isAmountMasked && !hasUserEditedAmount && amountText.isBlank()) {
                        Text(
                            text = stringResource(R.string.passbook_cash_privacy_preserved_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier =
                                Modifier
                                    .padding(end = 8.dp)
                                    .testTag(PassbookManualCashTestTags.AMOUNT_PRIVACY_HINT),
                        )
                    }
                    TextButton(
                        onClick = {
                            if (isAmountMasked) {
                                isAmountRevealed = true
                                if (!hasUserEditedAmount && amountText.isBlank()) {
                                    amountText = PassbookBudgetCalculator.formatPaiseForInput(existingExpense.amountPaise)
                                }
                            } else {
                                isAmountRevealed = false
                                if (!hasUserEditedAmount) {
                                    amountText = ""
                                }
                            }
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = revealCd
                                    stateDescription = revealStateDesc
                                }.testTag(PassbookManualCashTestTags.AMOUNT_REVEAL_BUTTON),
                    ) {
                        Icon(
                            imageVector =
                                if (isAmountMasked) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text =
                                stringResource(
                                    if (isAmountMasked) {
                                        R.string.passbook_cash_privacy_reveal
                                    } else {
                                        R.string.passbook_cash_privacy_hide
                                    },
                                ),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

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
                errorTestTag = PassbookManualCashTestTags.MERCHANT_ERROR,
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookManualCashTestTags.MERCHANT_INPUT),
            )

            SectionHeader(
                title = stringResource(R.string.passbook_cash_category_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PrivateSmsFilterChip(
                    selected = selectedCategoryKey == null,
                    onClick = { selectedCategoryKey = null },
                    label = { Text(stringResource(R.string.passbook_cash_category_auto)) },
                    role = Role.RadioButton,
                    modifier = Modifier.testTag(PassbookManualCashTestTags.CATEGORY_AUTO_CHIP),
                )
                PassbookExpenseCategory.entries.forEach { category ->
                    val builtInKey = PassbookCategoryKey.of(category)
                    PrivateSmsFilterChip(
                        selected = selectedCategoryKey == builtInKey,
                        onClick = { selectedCategoryKey = builtInKey },
                        label = { Text(stringResource(category.labelResId)) },
                        role = Role.RadioButton,
                        modifier = Modifier.testTag(PassbookManualCashTestTags.categoryChip(category)),
                    )
                }
                customCategories.forEach { custom ->
                    PrivateSmsFilterChip(
                        selected = selectedCategoryKey == custom.key,
                        onClick = { selectedCategoryKey = custom.key },
                        label = { Text(custom.label) },
                        role = Role.RadioButton,
                        modifier = Modifier.testTag(PassbookManualCashTestTags.categoryChipByKey(custom.key)),
                    )
                }
            }

            ManualCashDateSelectorField(
                selectedEpochMillis = selectedEpochMillis,
                onOpenDatePicker = { showDatePicker = true },
            )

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
                        .testTag(PassbookManualCashTestTags.NOTE_INPUT),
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
                        .testTag(PassbookManualCashTestTags.TAGS_INPUT),
            )

            if (isEditing && onDelete != null) {
                PrivateSmsOutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookManualCashTestTags.DELETE_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_cash_delete_button))
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = requestDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookManualCashTestTags.CANCEL_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_cancel))
                }
                Button(
                    onClick = {
                        val preserveHiddenAmount =
                            existingExpense != null &&
                                hideBalances &&
                                !hasUserEditedAmount &&
                                amountText.isBlank()
                        val paise =
                            if (preserveHiddenAmount) {
                                existingExpense.amountPaise
                            } else {
                                PassbookBudgetCalculator.parseRupeeInputToPaise(amountText)
                            }
                        val trimmedMerchant = merchantText.trim()
                        showAmountError = paise == null
                        showMerchantError = trimmedMerchant.isEmpty()
                        if (paise != null && trimmedMerchant.isNotEmpty()) {
                            val updated =
                                if (existingExpense != null) {
                                    existingExpense.copy(
                                        merchantName = trimmedMerchant,
                                        amountPaise = paise,
                                        category = selectedCategoryKey?.builtInOrNull,
                                        occurredAtEpochMillis = selectedEpochMillis,
                                        note = noteText.trim(),
                                        tags = parseTransactionTags(tagsText),
                                    )
                                } else {
                                    ManualCashExpense(
                                        merchantName = trimmedMerchant,
                                        amountPaise = paise,
                                        category = selectedCategoryKey?.builtInOrNull,
                                        occurredAtEpochMillis = selectedEpochMillis,
                                        note = noteText.trim(),
                                        tags = parseTransactionTags(tagsText),
                                    )
                                }
                            if (onSaveWithCategoryKey != null) {
                                onSaveWithCategoryKey(updated, selectedCategoryKey)
                            } else {
                                onSave(updated)
                            }
                            onDismiss()
                        }
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookManualCashTestTags.SAVE_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_cash_save_button))
                }
            }
        }
    }

    if (showDatePicker) {
        ManualCashDatePickerModal(
            initialEpochMillis = selectedEpochMillis,
            onDismiss = { showDatePicker = false },
            onConfirmEpochMillis = { pickedMillis ->
                selectedEpochMillis = pickedMillis
                showDatePicker = false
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
internal fun ManualCashDateSelectorField(
    selectedEpochMillis: Long,
    onOpenDatePicker: () -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val formattedDate =
        remember(selectedEpochMillis, locale) {
            formatEpochMillisForCashDateDisplay(selectedEpochMillis, locale = locale)
        }
    val dateButtonCd = stringResource(R.string.passbook_cash_date_button_cd, formattedDate)
    val buttonBorder = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionHeader(
            title = stringResource(R.string.passbook_cash_date_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = onOpenDatePicker,
            border = buttonBorder,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = dateButtonCd }
                    .testTag(PassbookManualCashTestTags.DATE_PICKER_BUTTON),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(end = 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CalendarToday,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formattedDate,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag(PassbookManualCashTestTags.DATE_INPUT),
                    )
                }
                Text(
                    text = stringResource(R.string.passbook_cash_pick_date_button),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManualCashDatePickerModal(
    initialEpochMillis: Long,
    onDismiss: () -> Unit,
    onConfirmEpochMillis: (Long) -> Unit,
) {
    val initialUtcMillis = remember(initialEpochMillis) { toUtcCashDatePickerInitialMillis(initialEpochMillis) }
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialUtcMillis)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    val selectedUtc = datePickerState.selectedDateMillis
                    if (selectedUtc != null) {
                        onConfirmEpochMillis(fromUtcCashDatePickerSelectedMillis(selectedUtc))
                    } else {
                        onDismiss()
                    }
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookManualCashTestTags.DATE_PICKER_CONFIRM),
            ) {
                Text(stringResource(R.string.passbook_cash_date_picker_ok))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookManualCashTestTags.DATE_PICKER_CANCEL),
            ) {
                Text(stringResource(R.string.passbook_cancel))
            }
        },
    ) {
        DatePicker(state = datePickerState)
    }
}

@Composable
internal fun ManualCashDeleteConfirmDialog(
    expense: ManualCashExpense,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit,
) {
    val formattedAmount = InrCurrencyFormatter.formatMaskedOrValue(expense.amountPaise, hideBalances)
    PrivateSmsAlertDialog(
        modifier = Modifier.testTag(PassbookManualCashTestTags.DELETE_CONFIRM_DIALOG),
        onDismissRequest = onDismiss,
        title = stringResource(R.string.passbook_cash_delete_confirm_title),
        text = {
            Text(
                text =
                    stringResource(
                        R.string.passbook_cash_delete_confirm_body,
                        expense.merchantName,
                        formattedAmount,
                    ),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirmDelete,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookManualCashTestTags.DELETE_CONFIRM_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.passbook_cash_delete_confirm_action),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookManualCashTestTags.DELETE_CANCEL_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_cancel))
            }
        },
    )
}
