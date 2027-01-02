package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState

internal object PassbookManualAccountsTestTags {
    const val SECTION = "passbook_manual_accounts_section"
    const val ADD_BUTTON = "passbook_manual_accounts_add_button"
    const val SIDE_ASSET_CHIP = "passbook_manual_accounts_side_asset"
    const val SIDE_LIABILITY_CHIP = "passbook_manual_accounts_side_liability"
    const val NAME_INPUT = "passbook_manual_accounts_name_input"
    const val BALANCE_INPUT = "passbook_manual_accounts_balance_input"
    const val BALANCE_REVEAL_BUTTON = "passbook_manual_accounts_balance_reveal"
    const val BALANCE_PRIVACY_HINT = "passbook_manual_accounts_balance_privacy_hint"
    const val BALANCE_ERROR = "passbook_manual_accounts_balance_error"
    const val APR_INPUT = "passbook_manual_accounts_apr_input"
    const val APR_ERROR = "passbook_manual_accounts_apr_error"
    const val MIN_PAYMENT_INPUT = "passbook_manual_accounts_min_payment_input"
    const val MIN_PAYMENT_REVEAL_BUTTON = "passbook_manual_accounts_min_payment_reveal"
    const val MIN_PAYMENT_ERROR = "passbook_manual_accounts_min_payment_error"
    const val NOTE_INPUT = "passbook_manual_accounts_note_input"
    const val SAVE_BUTTON = "passbook_manual_accounts_save_button"
    const val CANCEL_BUTTON = "passbook_manual_accounts_cancel_button"

    fun categoryChip(category: PassbookManualAccountCategory): String = "passbook_manual_accounts_category_${category.storageValue}"

    fun accountRow(accountId: String): String = "passbook_manual_account_row_$accountId"

    fun optionsButton(accountId: String): String = "passbook_manual_account_options_$accountId"

    fun editButton(accountId: String): String = "passbook_manual_account_edit_$accountId"

    fun hideToggleButton(accountId: String): String = "passbook_manual_account_hide_toggle_$accountId"

    fun deleteButton(accountId: String): String = "passbook_manual_account_delete_$accountId"
}

internal data class ManualAccountEditorDraft(
    val editingAccountId: String? = null,
    val side: PassbookManualAccountSide = PassbookManualAccountSide.ASSET,
    val category: PassbookManualAccountCategory = PassbookManualAccountCategory.FIXED_DEPOSIT,
    val name: String = "",
    val note: String = "",
    val savedBalancePaise: Long? = null,
    val aprInput: String = "",
    val savedMinMonthlyPaymentPaise: Long? = null,
    val nameInvalid: Boolean = false,
    val balanceInvalid: Boolean = false,
    val aprInvalid: Boolean = false,
    val minPaymentInvalid: Boolean = false,
)

@Suppress("LongParameterList")
@Composable
internal fun PassbookManualAccountsSection(
    manualAccounts: List<PassbookManualAccount>,
    hideBalances: Boolean,
    isEditorOpen: Boolean,
    draft: ManualAccountEditorDraft,
    balanceState: PassbookPrivacyAmountState,
    onOpenCreateEditor: () -> Unit,
    onOpenEditEditor: (PassbookManualAccount) -> Unit,
    onDraftChange: (ManualAccountEditorDraft) -> Unit,
    onSaveDraft: () -> Unit,
    onCancelEditor: () -> Unit,
    onToggleHidden: (String, Boolean) -> Unit,
    onRequestDelete: (PassbookManualAccount) -> Unit,
    modifier: Modifier = Modifier,
    minPaymentState: PassbookPrivacyAmountState? = null,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookManualAccountsTestTags.SECTION),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_manual_accounts_section_title),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.passbook_manual_accounts_section_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (!isEditorOpen) {
            OutlinedButton(
                onClick = onOpenCreateEditor,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(PassbookManualAccountsTestTags.ADD_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_manual_accounts_add_cta))
            }
        } else {
            ManualAccountEditorForm(
                draft = draft,
                balanceState = balanceState,
                minPaymentState = minPaymentState,
                onDraftChange = onDraftChange,
                onSave = onSaveDraft,
                onCancel = onCancelEditor,
            )
        }

        if (manualAccounts.isEmpty()) {
            Text(
                text = stringResource(R.string.passbook_manual_accounts_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            manualAccounts.forEachIndexed { index, account ->
                if (index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                ManualAccountListRow(
                    account = account,
                    hideBalances = hideBalances,
                    onEdit = { onOpenEditEditor(account) },
                    onToggleHidden = { onToggleHidden(account.accountId, !account.isHidden) },
                    onDelete = { onRequestDelete(account) },
                )
            }
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun ManualAccountEditorForm(
    draft: ManualAccountEditorDraft,
    balanceState: PassbookPrivacyAmountState,
    minPaymentState: PassbookPrivacyAmountState?,
    onDraftChange: (ManualAccountEditorDraft) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    val categoriesForSide =
        remember(draft.side) {
            PassbookManualAccountCategory.forSide(draft.side)
        }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
                modifier = Modifier.fillMaxWidth(),
            ) {
                RadioChip(
                    selected = draft.side == PassbookManualAccountSide.ASSET,
                    onClick = {
                        val nextCategory =
                            if (draft.category.side == PassbookManualAccountSide.ASSET) {
                                draft.category
                            } else {
                                PassbookManualAccountCategory.defaultFor(PassbookManualAccountSide.ASSET)
                            }
                        onDraftChange(
                            draft.copy(
                                side = PassbookManualAccountSide.ASSET,
                                category = nextCategory,
                                aprInput = "",
                                savedMinMonthlyPaymentPaise = null,
                                aprInvalid = false,
                                minPaymentInvalid = false,
                            ),
                        )
                    },
                    label = { Text(text = stringResource(R.string.passbook_manual_accounts_side_asset)) },
                    modifier = Modifier.testTag(PassbookManualAccountsTestTags.SIDE_ASSET_CHIP),
                )
                RadioChip(
                    selected = draft.side == PassbookManualAccountSide.LIABILITY,
                    onClick = {
                        val nextCategory =
                            if (draft.category.side == PassbookManualAccountSide.LIABILITY) {
                                draft.category
                            } else {
                                PassbookManualAccountCategory.defaultFor(PassbookManualAccountSide.LIABILITY)
                            }
                        onDraftChange(draft.copy(side = PassbookManualAccountSide.LIABILITY, category = nextCategory))
                    },
                    label = { Text(text = stringResource(R.string.passbook_manual_accounts_side_liability)) },
                    modifier = Modifier.testTag(PassbookManualAccountsTestTags.SIDE_LIABILITY_CHIP),
                )
            }

            Text(
                text = stringResource(R.string.passbook_manual_accounts_category_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
            )
            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
                modifier = Modifier.fillMaxWidth(),
            ) {
                categoriesForSide.forEach { category ->
                    RadioChip(
                        selected = draft.category == category,
                        onClick = { onDraftChange(draft.copy(category = category)) },
                        label = { Text(text = category.defaultLabel) },
                        modifier = Modifier.testTag(PassbookManualAccountsTestTags.categoryChip(category)),
                    )
                }
            }

            PrivateSmsLabeledTextField(
                value = draft.name,
                onValueChange = { onDraftChange(draft.copy(name = it, nameInvalid = false)) },
                label = stringResource(R.string.passbook_manual_accounts_name_label),
                placeholder = stringResource(R.string.passbook_manual_accounts_name_placeholder),
                isError = draft.nameInvalid,
                supportingText =
                    if (draft.nameInvalid) {
                        stringResource(R.string.passbook_manual_accounts_name_error)
                    } else {
                        null
                    },
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookManualAccountsTestTags.NAME_INPUT),
            )

            PassbookPrivacyAmountField(
                state = balanceState,
                label = stringResource(R.string.passbook_manual_accounts_balance_label),
                placeholder = stringResource(R.string.passbook_manual_accounts_balance_placeholder),
                privacyHint = stringResource(R.string.passbook_manual_accounts_balance_privacy_hint),
                revealContentDescription = stringResource(R.string.passbook_manual_accounts_balance_privacy_reveal_cd),
                hideContentDescription = stringResource(R.string.passbook_manual_accounts_balance_privacy_hide_cd),
                errorMessage =
                    if (draft.balanceInvalid) {
                        stringResource(R.string.passbook_manual_accounts_balance_error)
                    } else {
                        null
                    },
                onUserValueChange = { onDraftChange(draft.copy(balanceInvalid = false)) },
                inputTestTag = PassbookManualAccountsTestTags.BALANCE_INPUT,
                errorTestTag = PassbookManualAccountsTestTags.BALANCE_ERROR,
                revealButtonTestTag = PassbookManualAccountsTestTags.BALANCE_REVEAL_BUTTON,
                hintTestTag = PassbookManualAccountsTestTags.BALANCE_PRIVACY_HINT,
            )

            if (draft.side == PassbookManualAccountSide.LIABILITY) {
                ManualAccountLiabilityTermsFields(
                    draft = draft,
                    minPaymentState = minPaymentState,
                    onDraftChange = onDraftChange,
                )
            }

            PrivateSmsLabeledTextField(
                value = draft.note,
                onValueChange = { onDraftChange(draft.copy(note = it)) },
                label = stringResource(R.string.passbook_manual_accounts_note_label),
                placeholder = stringResource(R.string.passbook_manual_accounts_note_placeholder),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookManualAccountsTestTags.NOTE_INPUT),
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onSave,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookManualAccountsTestTags.SAVE_BUTTON),
                ) {
                    Text(text = stringResource(R.string.passbook_manual_accounts_save_cta))
                }
                TextButton(
                    onClick = onCancel,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookManualAccountsTestTags.CANCEL_BUTTON),
                ) {
                    Text(text = stringResource(R.string.passbook_manual_accounts_cancel_cta))
                }
            }
        }
    }
}

@Composable
private fun ManualAccountLiabilityTermsFields(
    draft: ManualAccountEditorDraft,
    minPaymentState: PassbookPrivacyAmountState?,
    onDraftChange: (ManualAccountEditorDraft) -> Unit,
) {
    PrivateSmsLabeledTextField(
        value = draft.aprInput,
        onValueChange = { onDraftChange(draft.copy(aprInput = it, aprInvalid = false)) },
        label = stringResource(R.string.passbook_manual_accounts_apr_label),
        placeholder = stringResource(R.string.passbook_manual_accounts_apr_placeholder),
        errorMessage =
            if (draft.aprInvalid) {
                stringResource(R.string.passbook_manual_accounts_apr_error)
            } else {
                null
            },
        errorTestTag = PassbookManualAccountsTestTags.APR_ERROR,
        singleLine = true,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookManualAccountsTestTags.APR_INPUT),
    )

    if (minPaymentState != null) {
        PassbookPrivacyAmountField(
            state = minPaymentState,
            label = stringResource(R.string.passbook_manual_accounts_min_payment_label),
            placeholder = stringResource(R.string.passbook_manual_accounts_min_payment_placeholder),
            privacyHint = stringResource(R.string.passbook_manual_accounts_balance_privacy_hint),
            revealContentDescription = stringResource(R.string.passbook_manual_accounts_balance_privacy_reveal_cd),
            hideContentDescription = stringResource(R.string.passbook_manual_accounts_balance_privacy_hide_cd),
            errorMessage =
                if (draft.minPaymentInvalid) {
                    stringResource(R.string.passbook_manual_accounts_min_payment_error)
                } else {
                    null
                },
            onUserValueChange = { onDraftChange(draft.copy(minPaymentInvalid = false)) },
            inputTestTag = PassbookManualAccountsTestTags.MIN_PAYMENT_INPUT,
            errorTestTag = PassbookManualAccountsTestTags.MIN_PAYMENT_ERROR,
            revealButtonTestTag = PassbookManualAccountsTestTags.MIN_PAYMENT_REVEAL_BUTTON,
        )
    }
}

@Composable
private fun ManualAccountListRow(
    account: PassbookManualAccount,
    hideBalances: Boolean,
    onEdit: () -> Unit,
    onToggleHidden: () -> Unit,
    onDelete: () -> Unit,
) {
    val sideLabel =
        if (account.side == PassbookManualAccountSide.ASSET) {
            stringResource(R.string.passbook_manual_accounts_side_asset)
        } else {
            stringResource(R.string.passbook_manual_accounts_side_liability)
        }
    val balanceColor =
        when {
            hideBalances || account.isHidden -> MaterialTheme.colorScheme.onSurfaceVariant
            account.side == PassbookManualAccountSide.LIABILITY -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.primary
        }

    var menuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .testTag(PassbookManualAccountsTestTags.accountRow(account.accountId)),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = account.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color =
                            if (account.isHidden) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                    )
                    val meta =
                        buildString {
                            append(sideLabel)
                            append(" · ")
                            append(account.category.defaultLabel)
                            if (account.isHidden) {
                                append(" · ")
                                append(stringResource(R.string.passbook_manual_accounts_hidden_badge))
                            }
                        }
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (account.side == PassbookManualAccountSide.LIABILITY) {
                        ManualAccountLiabilityTermsSummary(
                            account = account,
                            hideBalances = hideBalances,
                        )
                    }
                }
                PassbookMaskedAmountText(
                    paise = account.currentBalancePaise,
                    hideBalances = hideBalances,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = balanceColor,
                )
            }
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier =
                        Modifier
                            .size(48.dp)
                            .disclosureState(menuExpanded)
                            .testTag(PassbookManualAccountsTestTags.optionsButton(account.accountId)),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = stringResource(R.string.passbook_manual_accounts_options_cd, account.name),
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    val editCd = stringResource(R.string.passbook_manual_accounts_edit_action_cd, account.name)
                    DropdownMenuItem(
                        text = { Text(text = stringResource(R.string.passbook_manual_accounts_edit_cta)) },
                        onClick = {
                            menuExpanded = false
                            onEdit()
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = editCd
                                }.testTag(PassbookManualAccountsTestTags.editButton(account.accountId)),
                    )
                    val toggleHiddenCd =
                        stringResource(
                            if (account.isHidden) {
                                R.string.passbook_manual_accounts_restore_action_cd
                            } else {
                                R.string.passbook_manual_accounts_hide_action_cd
                            },
                            account.name,
                        )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text =
                                    if (account.isHidden) {
                                        stringResource(R.string.passbook_manual_accounts_restore_cta)
                                    } else {
                                        stringResource(R.string.passbook_manual_accounts_hide_cta)
                                    },
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onToggleHidden()
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = toggleHiddenCd
                                }.testTag(PassbookManualAccountsTestTags.hideToggleButton(account.accountId)),
                    )
                    val deleteCd = stringResource(R.string.passbook_manual_accounts_delete_action_cd, account.name)
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.passbook_manual_accounts_delete_cta),
                                color = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = deleteCd
                                }.testTag(PassbookManualAccountsTestTags.deleteButton(account.accountId)),
                    )
                }
            }
        }
        account.note?.takeIf { it.isNotBlank() }?.let { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ManualAccountLiabilityTermsSummary(
    account: PassbookManualAccount,
    hideBalances: Boolean,
) {
    val aprText = account.aprBps?.let(::formatAprPercentFromBps)
    val minPayDisplay =
        account.minimumMonthlyPaymentPaise?.let { minPaise ->
            passbookMaskedAmountDisplay(
                paise = minPaise,
                hideBalances = hideBalances,
                currencyCode = account.currencyCode,
            )
        }
    val visualText = formatLiabilityTermsLabel(aprText, minPayDisplay?.visualText) ?: return
    val spokenText = formatLiabilityTermsLabel(aprText, minPayDisplay?.spokenText) ?: return
    PassbookMaskedText(
        visualText = visualText,
        spokenText = spokenText,
        isMasked = hideBalances && minPayDisplay != null,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun formatLiabilityTermsLabel(
    aprText: String?,
    minPayText: String?,
): String? =
    when {
        aprText != null && minPayText != null ->
            stringResource(R.string.passbook_manual_accounts_liability_terms_meta, aprText, minPayText)
        aprText != null ->
            stringResource(R.string.passbook_manual_accounts_liability_apr_only_meta, aprText)
        minPayText != null ->
            stringResource(R.string.passbook_manual_accounts_liability_min_only_meta, minPayText)
        else -> null
    }

@Composable
internal fun DeleteManualAccountConfirmDialog(
    account: PassbookManualAccount,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit,
) {
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.passbook_manual_accounts_delete_confirm_title),
        impactSummary = stringResource(R.string.passbook_manual_accounts_delete_confirm_message, account.name),
        confirmLabel = stringResource(R.string.passbook_manual_accounts_delete_cta),
        cancelLabel = stringResource(R.string.passbook_cancel),
        onConfirm = onConfirmDelete,
        onDismiss = onDismiss,
        dialogTestTag = "passbook_manual_account_delete_confirm_dialog",
        confirmTestTag = "passbook_manual_account_delete_confirm_button",
        dismissTestTag = "passbook_manual_account_delete_dismiss_button",
    )
}
