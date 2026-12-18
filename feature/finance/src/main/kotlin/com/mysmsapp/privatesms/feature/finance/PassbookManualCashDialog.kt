package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object PassbookManualCashTestTags {
    const val ADD_CASH_BUTTON = "passbook_add_cash_btn"
    const val DIALOG_SHEET = "passbook_manual_cash_sheet"
    const val AMOUNT_INPUT = "passbook_cash_amount_input"
    const val AMOUNT_ERROR = "passbook_cash_amount_error"
    const val MERCHANT_INPUT = "passbook_cash_merchant_input"
    const val MERCHANT_ERROR = "passbook_cash_merchant_error"
    const val DATE_INPUT = "passbook_cash_date_input"
    const val DATE_ERROR = "passbook_cash_date_error"
    const val NOTE_INPUT = "passbook_cash_note_input"
    const val TAGS_INPUT = "passbook_cash_tags_input"
    const val SAVE_BUTTON = "passbook_cash_save_button"
    const val DELETE_BUTTON = "passbook_cash_delete_button"

    fun categoryChip(category: PassbookExpenseCategory): String = "passbook_cash_category_${category.name}"
}

private val CASH_DATE_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
private val CASH_DATE_INPUT_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ENGLISH)

internal fun formatEpochMillisForCashDateInput(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis).atZone(CASH_DATE_ZONE).format(CASH_DATE_INPUT_FMT)

internal fun parseCashDateInputToEpochMillis(
    rawInput: String,
    fallbackYear: Int,
): Long? = SmsDateFormatter.parseIndianDateToEpochMillis(rawInput, defaultYear = fallbackYear)

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun PassbookManualCashEditorSheet(
    existingExpense: ManualCashExpense?,
    defaultEpochMillis: Long,
    onDismiss: () -> Unit,
    onSave: (ManualCashExpense) -> Unit,
    onDelete: ((String) -> Unit)? = null,
) {
    val isEditing = existingExpense != null
    val initialEpochMillis = existingExpense?.occurredAtEpochMillis ?: defaultEpochMillis
    val fallbackYear = remember(initialEpochMillis) { SmsDateFormatter.yearMonthOf(initialEpochMillis).year }

    var amountText by remember(existingExpense?.id) {
        mutableStateOf(
            existingExpense?.let { PassbookBudgetCalculator.formatPaiseForInput(it.amountPaise) }.orEmpty(),
        )
    }
    var merchantText by remember(existingExpense?.id) {
        mutableStateOf(existingExpense?.merchantName.orEmpty())
    }
    var selectedCategory by remember(existingExpense?.id) {
        mutableStateOf(existingExpense?.category ?: PassbookExpenseCategory.FOOD_AND_DINING)
    }
    var dateText by remember(existingExpense?.id, initialEpochMillis) {
        mutableStateOf(formatEpochMillisForCashDateInput(initialEpochMillis))
    }
    var noteText by remember(existingExpense?.id) {
        mutableStateOf(existingExpense?.note.orEmpty())
    }
    var tagsText by remember(existingExpense?.id) {
        mutableStateOf(existingExpense?.let { formatTransactionTags(it.tags) }.orEmpty())
    }
    var showAmountError by remember(existingExpense?.id) { mutableStateOf(false) }
    var showMerchantError by remember(existingExpense?.id) { mutableStateOf(false) }
    var showDateError by remember(existingExpense?.id) { mutableStateOf(false) }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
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
                PassbookExpenseCategory.entries.forEach { category ->
                    PrivateSmsFilterChip(
                        selected = selectedCategory == category,
                        onClick = { selectedCategory = category },
                        label = { Text(stringResource(category.labelResId)) },
                        role = Role.RadioButton,
                        modifier = Modifier.testTag(PassbookManualCashTestTags.categoryChip(category)),
                    )
                }
            }

            PrivateSmsLabeledTextField(
                value = dateText,
                onValueChange = { next ->
                    dateText = next
                    showDateError = false
                },
                label = stringResource(R.string.passbook_cash_date_label),
                placeholder = stringResource(R.string.passbook_cash_date_placeholder),
                errorMessage =
                    if (showDateError) {
                        stringResource(R.string.passbook_cash_date_error)
                    } else {
                        null
                    },
                errorTestTag = PassbookManualCashTestTags.DATE_ERROR,
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookManualCashTestTags.DATE_INPUT),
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
                    onClick = {
                        onDelete(existingExpense.id)
                        onDismiss()
                    },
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
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.passbook_cancel))
                }
                Button(
                    onClick = {
                        val paise = PassbookBudgetCalculator.parseRupeeInputToPaise(amountText)
                        val trimmedMerchant = merchantText.trim()
                        val parsedEpoch = parseCashDateInputToEpochMillis(dateText, fallbackYear)
                        showAmountError = paise == null
                        showMerchantError = trimmedMerchant.isEmpty()
                        showDateError = parsedEpoch == null
                        if (paise != null && trimmedMerchant.isNotEmpty() && parsedEpoch != null) {
                            val updated =
                                if (existingExpense != null) {
                                    existingExpense.copy(
                                        merchantName = trimmedMerchant,
                                        amountPaise = paise,
                                        category = selectedCategory,
                                        occurredAtEpochMillis = parsedEpoch,
                                        note = noteText.trim(),
                                        tags = parseTransactionTags(tagsText),
                                    )
                                } else {
                                    ManualCashExpense(
                                        merchantName = trimmedMerchant,
                                        amountPaise = paise,
                                        category = selectedCategory,
                                        occurredAtEpochMillis = parsedEpoch,
                                        note = noteText.trim(),
                                        tags = parseTransactionTags(tagsText),
                                    )
                                }
                            onSave(updated)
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
}
