@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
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
    const val SAVE_AND_ADD_ANOTHER_BUTTON = "passbook_cash_save_and_add_another_button"
    const val BATCH_SAVED_STATUS = "passbook_cash_batch_saved_status"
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
    const val DIRECTION_TRANSFER_CHIP = "passbook_cash_direction_transfer"
    const val ACCOUNT_PICKER_BUTTON = "passbook_cash_account_picker_button"
    const val SOURCE_ACCOUNT_PICKER_BUTTON = "passbook_cash_source_account_picker_button"
    const val DESTINATION_ACCOUNT_PICKER_BUTTON = "passbook_cash_destination_account_picker_button"
    const val ACCOUNT_PICKER_SHEET = "passbook_cash_account_picker_sheet"
    const val SAME_ACCOUNT_ERROR = "passbook_cash_same_account_error"
    const val ADJUST_NET_WORTH_BALANCE_TOGGLE = "passbook_cash_adjust_net_worth_balance_toggle"

    fun categoryChip(category: PassbookExpenseCategory): String = "passbook_cash_category_${category.name}"

    fun categoryChipByKey(categoryKey: PassbookCategoryKey): String = "passbook_cash_category_${categoryKey.rawKey}"

    fun accountPickerOption(accountId: String): String = "passbook_cash_account_option_$accountId"

    fun merchantSuggestionChip(merchantName: String): String = "passbook_cash_merchant_suggestion_$merchantName"
}

enum class ManualEntryAccountSource {
    CASH_WALLET,
    SMS_ACCOUNT,
    MANUAL_NET_WORTH,
}

data class ManualEntryAccountOption(
    val accountId: String,
    val displayLabel: String,
    val institution: String,
    val accountKind: AccountKind,
    val last4: String,
    val source: ManualEntryAccountSource,
    val manualAccountSide: PassbookManualAccountSide? = null,
)

private enum class ManualEntryAccountPickerTarget {
    SINGLE_ACCOUNT,
    TRANSFER_SOURCE,
    TRANSFER_DESTINATION,
}

internal fun defaultCashWalletAccountOption(): ManualEntryAccountOption =
    ManualEntryAccountOption(
        accountId = MANUAL_CASH_ACCOUNT_ID,
        displayLabel = MANUAL_CASH_DISPLAY_NAME,
        institution = MANUAL_CASH_INSTITUTION,
        accountKind = AccountKind.WALLET,
        last4 = MANUAL_CASH_LAST4,
        source = ManualEntryAccountSource.CASH_WALLET,
    )

fun buildManualEntryAccountOptions(
    smsAccounts: List<FinancialAccountRef>,
    manualAccounts: List<PassbookManualAccount>,
    accountNicknames: Map<String, String> = emptyMap(),
): List<ManualEntryAccountOption> {
    val result = ArrayList<ManualEntryAccountOption>(1 + smsAccounts.size + manualAccounts.size)
    val seenIds = HashSet<String>()
    val cashOption = defaultCashWalletAccountOption()
    result.add(cashOption)
    seenIds.add(cashOption.accountId)

    for (account in smsAccounts) {
        val id = account.accountId.trim()
        if (id.isEmpty() || !seenIds.add(id)) continue
        result.add(
            ManualEntryAccountOption(
                accountId = id,
                displayLabel = resolveAccountDisplayName(account, accountNicknames),
                institution = account.institution.trim().ifEmpty { account.displayName },
                accountKind = account.accountKind,
                last4 = PassbookLocalMetadataJsonCodec.normalizeMaskedLast4(account.last4),
                source = ManualEntryAccountSource.SMS_ACCOUNT,
            ),
        )
    }

    for (manualAccount in manualAccounts) {
        if (manualAccount.isHidden) continue
        val id = manualAccount.accountId.trim()
        if (id.isEmpty() || !seenIds.add(id)) continue
        val label = manualAccount.name.trim().ifEmpty { manualAccount.category.defaultLabel }
        result.add(
            ManualEntryAccountOption(
                accountId = id,
                displayLabel = label,
                institution = label,
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = MANUAL_CASH_LAST4,
                source = ManualEntryAccountSource.MANUAL_NET_WORTH,
                manualAccountSide = manualAccount.side,
            ),
        )
    }

    return result
}

fun isTransferAccountSelectionValid(
    sourceAccountId: String,
    destinationAccountId: String?,
): Boolean {
    val normalizedSource = sourceAccountId.trim()
    val normalizedDest = destinationAccountId?.trim().orEmpty()
    return normalizedSource.isNotEmpty() && normalizedDest.isNotEmpty() && normalizedSource != normalizedDest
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
    availableAccounts: List<FinancialAccountRef> = emptyList(),
    manualAccounts: List<PassbookManualAccount> = emptyList(),
    accountNicknames: Map<String, String> = emptyMap(),
    prefillDraft: ManualCashExpense? = null,
    allowSaveAndAddAnother: Boolean = existingExpense == null,
    knownMerchantNames: List<String> = emptyList(),
) {
    val isEditing = existingExpense != null
    val seedExpense = existingExpense ?: prefillDraft
    val effectiveInitialCategoryKey =
        initialCategoryKey ?: seedExpense?.category?.let(PassbookCategoryKey::of)
    val initialEpochMillis = existingExpense?.occurredAtEpochMillis ?: defaultEpochMillis
    val stateKey = Triple(existingExpense?.id, existingExpense?.updatedAtEpochMillis, prefillDraft)
    var batchResetNonce by remember(stateKey) { mutableIntStateOf(0) }
    var batchSavedCount by remember(stateKey) { mutableIntStateOf(0) }

    val accountOptions =
        remember(availableAccounts, manualAccounts, accountNicknames) {
            buildManualEntryAccountOptions(
                smsAccounts = availableAccounts,
                manualAccounts = manualAccounts,
                accountNicknames = accountNicknames,
            )
        }
    val accountOptionsById = remember(accountOptions) { accountOptions.associateBy { it.accountId } }

    val amountState =
        rememberPassbookPrivacyAmountState(
            savedPaise = if (batchResetNonce == 0) seedExpense?.amountPaise else null,
            hideBalances = hideBalances,
            stateKey,
            batchResetNonce,
        )
    val initialDirection =
        when (seedExpense?.direction) {
            TransactionDirection.CREDIT -> TransactionDirection.CREDIT
            TransactionDirection.NEUTRAL -> TransactionDirection.NEUTRAL
            else -> TransactionDirection.DEBIT
        }
    var selectedDirection by remember(stateKey) {
        mutableStateOf(initialDirection)
    }
    val initialAccountId =
        seedExpense?.accountId?.trim()?.takeIf { it.isNotEmpty() } ?: MANUAL_CASH_ACCOUNT_ID
    var selectedAccountId by remember(stateKey) {
        mutableStateOf(initialAccountId)
    }
    val initialDestinationAccountId = seedExpense?.counterpartyAccountId?.trim()?.takeIf { it.isNotEmpty() }
    var selectedDestinationAccountId by remember(stateKey) {
        mutableStateOf(initialDestinationAccountId)
    }
    val initialAdjustNetWorthBalance = seedExpense?.adjustsManualNetWorthBalance ?: true
    var adjustNetWorthBalance by remember(stateKey) { mutableStateOf(initialAdjustNetWorthBalance) }
    var showSameAccountError by remember(stateKey) { mutableStateOf(false) }
    var activePickerTarget by remember { mutableStateOf<ManualEntryAccountPickerTarget?>(null) }

    val initialMerchantText = if (batchResetNonce == 0) seedExpense?.merchantName.orEmpty() else ""
    var merchantText by remember(stateKey) {
        mutableStateOf(seedExpense?.merchantName.orEmpty())
    }
    val baselineCategoryKey = if (batchResetNonce == 0) effectiveInitialCategoryKey else null
    var selectedCategoryKey by remember(stateKey, effectiveInitialCategoryKey) {
        mutableStateOf(effectiveInitialCategoryKey)
    }
    var selectedEpochMillis by remember(stateKey, initialEpochMillis) {
        mutableLongStateOf(initialEpochMillis)
    }
    var showDatePicker by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    val initialNoteText = if (batchResetNonce == 0) seedExpense?.note.orEmpty() else ""
    var noteText by remember(stateKey) {
        mutableStateOf(seedExpense?.note.orEmpty())
    }
    val initialTags =
        remember(stateKey, batchResetNonce) {
            if (batchResetNonce == 0) seedExpense?.tags.orEmpty() else emptyList()
        }
    var tagsText by remember(stateKey) {
        mutableStateOf(seedExpense?.let { formatTransactionTags(it.tags) }.orEmpty())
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
    var repeatReminderEnabled by remember(stateKey) { mutableStateOf(true) }
    var repeatReminderLeadDays by remember(stateKey) { mutableStateOf<Int?>(null) }

    val isTransfer = selectedDirection == TransactionDirection.NEUTRAL
    val repeatStartDate = PassbookManualRecurringScheduleEngine.localDateOf(selectedEpochMillis)
    val showRepeatEndDateError = repeatEndDate?.isBefore(repeatStartDate) == true
    val selectedSourceOption =
        resolveSelectedAccountOption(
            accountId = selectedAccountId,
            optionsById = accountOptionsById,
            existingExpense = seedExpense,
        )
    val manualAccountIds = remember(manualAccounts) { manualAccounts.mapTo(HashSet()) { it.accountId } }
    val selectedDestinationOption = selectedDestinationAccountId?.let(accountOptionsById::get)
    val involvesManualNetWorthAccount =
        selectedSourceOption.source == ManualEntryAccountSource.MANUAL_NET_WORTH ||
            selectedAccountId in manualAccountIds ||
            (
                isTransfer &&
                    (
                        selectedDestinationOption?.source == ManualEntryAccountSource.MANUAL_NET_WORTH ||
                            selectedDestinationAccountId in manualAccountIds
                    )
            )

    val amountDirty = amountState.isDirty
    val hasUnsavedChanges =
        amountDirty ||
            (batchResetNonce == 0 && selectedDirection != initialDirection) ||
            (batchResetNonce == 0 && selectedAccountId != initialAccountId) ||
            (batchResetNonce == 0 && selectedDestinationAccountId != initialDestinationAccountId) ||
            (batchResetNonce == 0 && involvesManualNetWorthAccount && adjustNetWorthBalance != initialAdjustNetWorthBalance) ||
            merchantText.trim() != initialMerchantText.trim() ||
            selectedCategoryKey != baselineCategoryKey ||
            (batchResetNonce == 0 && selectedEpochMillis != initialEpochMillis) ||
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

    val attemptSave: (Boolean) -> Unit = { keepOpenForAnother ->
        val paise = amountState.resolveRequiredPaise()
        val transferAccountsValid =
            !isTransfer || isTransferAccountSelectionValid(selectedAccountId, selectedDestinationAccountId)
        val trimmedMerchant =
            if (isTransfer && merchantText.trim().isEmpty() && selectedDestinationOption != null) {
                "Transfer: ${selectedSourceOption.displayLabel} -> ${selectedDestinationOption.displayLabel}"
            } else {
                merchantText.trim()
            }
        val (remainingValid, parsedRemaining) =
            if (!isTransfer && isRepeatEnabled && allowRepeatToggle) {
                parseOptionalRemainingCount(remainingCountText)
            } else {
                true to null
            }
        showAmountError = paise == null
        showMerchantError = !isTransfer && trimmedMerchant.isEmpty()
        showSameAccountError = !transferAccountsValid
        showRemainingCountError = !remainingValid
        val saveAsRecurring = !isTransfer && isRepeatEnabled && allowRepeatToggle
        val repeatEndDateValid = !saveAsRecurring || !showRepeatEndDateError
        val canSaveEntry = paise != null && trimmedMerchant.isNotEmpty()
        val canSaveTransferAndRecurrence = transferAccountsValid && remainingValid && repeatEndDateValid
        if (canSaveEntry && canSaveTransferAndRecurrence) {
            if (saveAsRecurring && onSaveRecurringTemplate != null) {
                val template =
                    buildActiveManualRecurringTemplate(
                        merchantName = trimmedMerchant,
                        amountPaise = paise,
                        direction = selectedDirection,
                        categoryKey = selectedCategoryKey,
                        note = noteText,
                        tagsText = tagsText,
                        cadence = selectedCadence,
                        startDate = repeatStartDate,
                        endDate = repeatEndDate,
                        remainingCount = parsedRemaining,
                        postingMode = selectedPostingMode,
                        reminderEnabled = repeatReminderEnabled,
                        reminderLeadDays = repeatReminderLeadDays,
                    )
                onSaveRecurringTemplate(template)
            } else {
                val resolvedState =
                    if (isTransfer) {
                        FinancialTransactionState.INTERNAL_TRANSFER
                    } else {
                        existingExpense
                            ?.state
                            ?.takeUnless { it == FinancialTransactionState.INTERNAL_TRANSFER }
                            ?: FinancialTransactionState.POSTED_EXPENSE
                    }
                val resolvedCategoryKey = if (isTransfer) null else selectedCategoryKey
                val updated =
                    buildSavedManualEntry(
                        existingExpense = existingExpense,
                        merchantName = trimmedMerchant,
                        amountPaise = paise,
                        categoryKey = resolvedCategoryKey,
                        occurredAtEpochMillis = selectedEpochMillis,
                        note = noteText.trim(),
                        tags = parseTransactionTags(tagsText),
                        state = resolvedState,
                        direction = selectedDirection,
                        sourceOption = selectedSourceOption,
                        counterpartyAccountId = if (isTransfer) selectedDestinationAccountId else null,
                        adjustsManualNetWorthBalance = involvesManualNetWorthAccount && adjustNetWorthBalance,
                    )
                if (onSaveWithCategoryKey != null) {
                    onSaveWithCategoryKey(updated, resolvedCategoryKey)
                } else {
                    onSave(updated)
                }
            }
            if (keepOpenForAnother) {
                batchResetNonce += 1
                batchSavedCount += 1
                merchantText = ""
                noteText = ""
                tagsText = ""
                selectedCategoryKey = null
                showAmountError = false
                showMerchantError = false
                showSameAccountError = false
                showRemainingCountError = false
                isRepeatEnabled = false
                repeatEndDate = null
                remainingCountText = ""
            } else {
                onDismiss()
            }
        }
    }

    val showSaveAndAddAnother = !isEditing && allowSaveAndAddAnother
    PassbookManualEntryFormShell(
        title =
            stringResource(
                if (isEditing) R.string.passbook_cash_dialog_edit_title else R.string.passbook_cash_dialog_add_title,
            ),
        sheetTestTag = PassbookManualCashTestTags.DIALOG_SHEET,
        onRequestDismiss = requestDismiss,
        onPrimaryActionClick = { attemptSave(false) },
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
        secondaryActionLabel =
            if (showSaveAndAddAnother) {
                stringResource(R.string.passbook_cash_save_and_add_another_button)
            } else {
                null
            },
        secondaryActionTestTag =
            if (showSaveAndAddAnother) {
                PassbookManualCashTestTags.SAVE_AND_ADD_ANOTHER_BUTTON
            } else {
                null
            },
        onSecondaryActionClick =
            if (showSaveAndAddAnother) {
                { attemptSave(true) }
            } else {
                null
            },
    ) {
        if (batchSavedCount > 0) {
            AccessibleInlineStatusText(
                text = stringResource(R.string.passbook_cash_batch_saved_status, batchSavedCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag(PassbookManualCashTestTags.BATCH_SAVED_STATUS),
            )
        }
        PassbookManualDirectionSelector(
            selectedDirection = selectedDirection,
            onSelectDirection = { next ->
                selectedDirection = next
                showSameAccountError = false
                if (next == TransactionDirection.NEUTRAL) {
                    isRepeatEnabled = false
                    if (selectedDestinationAccountId == null || selectedDestinationAccountId == selectedAccountId) {
                        selectedDestinationAccountId =
                            accountOptions.firstOrNull { it.accountId != selectedAccountId }?.accountId
                    }
                }
            },
            expenseChipTestTag = PassbookManualCashTestTags.DIRECTION_EXPENSE_CHIP,
            incomeChipTestTag = PassbookManualCashTestTags.DIRECTION_INCOME_CHIP,
            transferChipTestTag = PassbookManualCashTestTags.DIRECTION_TRANSFER_CHIP,
        )

        if (isTransfer) {
            ManualEntryAccountSelectorRow(
                label = stringResource(R.string.passbook_cash_source_account_label),
                selectedLabel = selectedSourceOption.displayLabel,
                buttonTestTag = PassbookManualCashTestTags.SOURCE_ACCOUNT_PICKER_BUTTON,
                onClick = { activePickerTarget = ManualEntryAccountPickerTarget.TRANSFER_SOURCE },
            )
            ManualEntryAccountSelectorRow(
                label = stringResource(R.string.passbook_cash_destination_account_label),
                selectedLabel =
                    selectedDestinationOption?.displayLabel
                        ?: stringResource(R.string.passbook_cash_select_account_placeholder),
                buttonTestTag = PassbookManualCashTestTags.DESTINATION_ACCOUNT_PICKER_BUTTON,
                onClick = { activePickerTarget = ManualEntryAccountPickerTarget.TRANSFER_DESTINATION },
            )
            if (showSameAccountError) {
                AccessibleInlineStatusText(
                    text = stringResource(R.string.passbook_cash_same_account_error),
                    style = MaterialTheme.typography.bodySmall,
                    tone = AccessibleInlineStatusTone.Error,
                    modifier = Modifier.testTag(PassbookManualCashTestTags.SAME_ACCOUNT_ERROR),
                )
            }
        } else if (accountOptions.size > 1 || selectedAccountId != MANUAL_CASH_ACCOUNT_ID) {
            ManualEntryAccountSelectorRow(
                label = stringResource(R.string.passbook_cash_account_label),
                selectedLabel = selectedSourceOption.displayLabel,
                buttonTestTag = PassbookManualCashTestTags.ACCOUNT_PICKER_BUTTON,
                onClick = { activePickerTarget = ManualEntryAccountPickerTarget.SINGLE_ACCOUNT },
            )
        }

        if (involvesManualNetWorthAccount) {
            PrivateSmsFilterChip(
                selected = adjustNetWorthBalance,
                onClick = { adjustNetWorthBalance = !adjustNetWorthBalance },
                label = { Text(stringResource(R.string.passbook_cash_adjust_net_worth_toggle)) },
                role = Role.Switch,
                modifier = Modifier.testTag(PassbookManualCashTestTags.ADJUST_NET_WORTH_BALANCE_TOGGLE),
            )
        }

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
            knownMerchantNames = if (isTransfer) emptyList() else knownMerchantNames,
            merchantSuggestionChipTestTag = PassbookManualCashTestTags::merchantSuggestionChip,
        )

        if (!isTransfer) {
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
        }

        ManualCashDateSelectorField(
            selectedEpochMillis = selectedEpochMillis,
            onOpenDatePicker = { showDatePicker = true },
        )

        if (!isTransfer && allowRepeatToggle && onSaveRecurringTemplate != null) {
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
                    showEndDateError = showRepeatEndDateError,
                    reminderEnabled = repeatReminderEnabled,
                    onToggleReminderEnabled = { repeatReminderEnabled = it },
                    selectedReminderLeadDays = repeatReminderLeadDays,
                    onSelectReminderLeadDays = { repeatReminderLeadDays = it },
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

    activePickerTarget?.let { target ->
        val pickerTitle =
            when (target) {
                ManualEntryAccountPickerTarget.SINGLE_ACCOUNT ->
                    stringResource(R.string.passbook_cash_account_picker_title)
                ManualEntryAccountPickerTarget.TRANSFER_SOURCE ->
                    stringResource(R.string.passbook_cash_source_account_picker_title)
                ManualEntryAccountPickerTarget.TRANSFER_DESTINATION ->
                    stringResource(R.string.passbook_cash_destination_account_picker_title)
            }
        val currentSelectionId =
            when (target) {
                ManualEntryAccountPickerTarget.SINGLE_ACCOUNT,
                ManualEntryAccountPickerTarget.TRANSFER_SOURCE,
                -> selectedAccountId
                ManualEntryAccountPickerTarget.TRANSFER_DESTINATION -> selectedDestinationAccountId
            }
        ManualEntryAccountPickerSheet(
            title = pickerTitle,
            options = accountOptions,
            selectedAccountId = currentSelectionId,
            onDismiss = { activePickerTarget = null },
            onSelectOption = { option ->
                when (target) {
                    ManualEntryAccountPickerTarget.SINGLE_ACCOUNT -> {
                        selectedAccountId = option.accountId
                    }
                    ManualEntryAccountPickerTarget.TRANSFER_SOURCE -> {
                        selectedAccountId = option.accountId
                        showSameAccountError =
                            selectedDestinationAccountId != null &&
                            selectedDestinationAccountId == option.accountId
                    }
                    ManualEntryAccountPickerTarget.TRANSFER_DESTINATION -> {
                        selectedDestinationAccountId = option.accountId
                        showSameAccountError = selectedAccountId == option.accountId
                    }
                }
                activePickerTarget = null
            },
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
private fun ManualEntryAccountSelectorRow(
    label: String,
    selectedLabel: String,
    buttonTestTag: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SectionHeader(
            title = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsOutlinedButton(
            onClick = onClick,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = "$label: $selectedLabel" }
                    .testTag(buttonTestTag),
        ) {
            Text(selectedLabel)
        }
    }
}

@Composable
private fun ManualEntryAccountPickerSheet(
    title: String,
    options: List<ManualEntryAccountOption>,
    selectedAccountId: String?,
    onDismiss: () -> Unit,
    onSelectOption: (ManualEntryAccountOption) -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = PassbookManualCashTestTags.ACCOUNT_PICKER_SHEET,
        containerColor = MaterialTheme.colorScheme.surface,
        securePolicy = SecureFlagPolicy.SecureOn,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            options.forEach { option ->
                val isSelected = option.accountId == selectedAccountId
                val sourceLabel =
                    when (option.source) {
                        ManualEntryAccountSource.CASH_WALLET ->
                            stringResource(R.string.passbook_cash_account_source_cash)
                        ManualEntryAccountSource.SMS_ACCOUNT ->
                            stringResource(R.string.passbook_cash_account_source_sms)
                        ManualEntryAccountSource.MANUAL_NET_WORTH ->
                            if (option.manualAccountSide == PassbookManualAccountSide.LIABILITY) {
                                stringResource(R.string.passbook_cash_account_source_manual_liability)
                            } else {
                                stringResource(R.string.passbook_cash_account_source_manual_asset)
                            }
                    }
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(
                                selected = isSelected,
                                onClick = { onSelectOption(option) },
                                role = Role.RadioButton,
                            ).padding(vertical = 6.dp)
                            .testTag(PassbookManualCashTestTags.accountPickerOption(option.accountId)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(
                        selected = isSelected,
                        onClick = null,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = option.displayLabel,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = sourceLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun resolveSelectedAccountOption(
    accountId: String,
    optionsById: Map<String, ManualEntryAccountOption>,
    existingExpense: ManualCashExpense?,
): ManualEntryAccountOption =
    optionsById[accountId]
        ?: existingExpense
            ?.takeIf { it.accountId == accountId }
            ?.let { existing ->
                ManualEntryAccountOption(
                    accountId = existing.accountId,
                    displayLabel = existing.institution,
                    institution = existing.institution,
                    accountKind = existing.accountKind,
                    last4 = existing.last4,
                    source =
                        if (existing.accountId == MANUAL_CASH_ACCOUNT_ID) {
                            ManualEntryAccountSource.CASH_WALLET
                        } else {
                            ManualEntryAccountSource.SMS_ACCOUNT
                        },
                )
            }
        ?: defaultCashWalletAccountOption()

@Suppress("LongParameterList")
internal fun buildDuplicateManualCashDraft(
    transaction: com.mysmsapp.privatesms.core.model.FinancialTransaction,
    manualCashExpense: ManualCashExpense?,
    merchantName: String,
    categoryKey: PassbookCategoryKey?,
    note: String,
    tags: List<String>,
    state: FinancialTransactionState,
    referenceTimeMillis: Long,
): ManualCashExpense {
    val resolvedDirection = manualCashExpense?.direction ?: transaction.direction
    val isTransfer = resolvedDirection == TransactionDirection.NEUTRAL
    val resolvedState = resolveDuplicateManualCashState(isTransfer = isTransfer, state = state)
    return ManualCashExpense(
        merchantName = firstNonBlank(merchantName, manualCashExpense?.merchantName, transaction.merchantDisplayName),
        amountPaise = manualCashExpense?.amountPaise ?: transaction.amountPaise,
        category = if (isTransfer) null else categoryKey?.builtInOrNull,
        occurredAtEpochMillis = referenceTimeMillis,
        note = note.trim(),
        tags = tags,
        updatedAtEpochMillis = referenceTimeMillis,
        state = resolvedState,
        direction = resolvedDirection,
        accountId = firstNonBlank(manualCashExpense?.accountId, transaction.accountId, MANUAL_CASH_ACCOUNT_ID),
        institution = firstNonBlank(manualCashExpense?.institution, transaction.institution, MANUAL_CASH_INSTITUTION),
        accountKind = manualCashExpense?.accountKind ?: transaction.accountKind,
        last4 = manualCashExpense?.last4 ?: transaction.last4,
        counterpartyAccountId = if (isTransfer) manualCashExpense?.counterpartyAccountId else null,
        adjustsManualNetWorthBalance = manualCashExpense?.adjustsManualNetWorthBalance ?: false,
    )
}

private fun resolveDuplicateManualCashState(
    isTransfer: Boolean,
    state: FinancialTransactionState,
): FinancialTransactionState =
    if (isTransfer) {
        FinancialTransactionState.INTERNAL_TRANSFER
    } else {
        state.takeUnless { it == FinancialTransactionState.INTERNAL_TRANSFER }
            ?: FinancialTransactionState.POSTED_EXPENSE
    }

private fun firstNonBlank(vararg candidates: String?): String =
    candidates.firstNotNullOfOrNull { it?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()

@Suppress("LongParameterList")
private fun buildSavedManualEntry(
    existingExpense: ManualCashExpense?,
    merchantName: String,
    amountPaise: Long,
    categoryKey: PassbookCategoryKey?,
    occurredAtEpochMillis: Long,
    note: String,
    tags: List<String>,
    state: FinancialTransactionState,
    direction: TransactionDirection,
    sourceOption: ManualEntryAccountOption,
    counterpartyAccountId: String?,
    adjustsManualNetWorthBalance: Boolean,
): ManualCashExpense =
    if (existingExpense != null) {
        existingExpense.copy(
            merchantName = merchantName,
            amountPaise = amountPaise,
            category = categoryKey?.builtInOrNull,
            occurredAtEpochMillis = occurredAtEpochMillis,
            note = note,
            tags = tags,
            state = state,
            direction = direction,
            accountId = sourceOption.accountId,
            institution = sourceOption.institution,
            accountKind = sourceOption.accountKind,
            last4 = sourceOption.last4,
            counterpartyAccountId = counterpartyAccountId,
            adjustsManualNetWorthBalance = adjustsManualNetWorthBalance,
        )
    } else {
        ManualCashExpense(
            merchantName = merchantName,
            amountPaise = amountPaise,
            category = categoryKey?.builtInOrNull,
            occurredAtEpochMillis = occurredAtEpochMillis,
            note = note,
            tags = tags,
            state = state,
            direction = direction,
            accountId = sourceOption.accountId,
            institution = sourceOption.institution,
            accountKind = sourceOption.accountKind,
            last4 = sourceOption.last4,
            counterpartyAccountId = counterpartyAccountId,
            adjustsManualNetWorthBalance = adjustsManualNetWorthBalance,
        )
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
