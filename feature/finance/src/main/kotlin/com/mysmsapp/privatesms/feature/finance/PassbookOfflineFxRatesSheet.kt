package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import java.util.Locale

internal object PassbookOfflineFxTestTags {
    const val SHEET = "offline_fx_rates_sheet"
    const val CURRENCY_INPUT = "offline_fx_currency_input"
    const val RATE_INPUT = "offline_fx_rate_input"
    const val SAVE_BUTTON = "offline_fx_save_button"
    const val DONE_BUTTON = "offline_fx_done_button"
    const val PREVIEW_TEXT = "offline_fx_preview_text"
    const val ERROR_TEXT = "offline_fx_error_text"
    const val MANAGE_ENTRY_BUTTON = "passbook_manage_offline_fx_rates_button"
    const val STRIP_MANAGE_BUTTON = "foreign_currency_manage_rates_button"
    const val DETAIL_CARD = "detail_foreign_inr_card"
    const val DETAIL_OVERRIDE_INPUT = "detail_billed_inr_override_input"
    const val DETAIL_OVERRIDE_CLEAR = "detail_billed_inr_override_clear_button"
    const val DETAIL_SET_RATE_BUTTON = "detail_set_fx_rate_button"

    fun rateRow(currencyCode: String): String = "offline_fx_rate_row_$currencyCode"

    fun editRateButton(currencyCode: String): String = "offline_fx_edit_button_$currencyCode"

    fun removeRateButton(currencyCode: String): String = "offline_fx_remove_button_$currencyCode"

    fun detectedCurrencyChip(currencyCode: String): String = "offline_fx_detected_chip_$currencyCode"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PassbookOfflineFxRatesSheet(
    offlineFxRates: Map<String, OfflineFxRate>,
    detectedForeignCurrencies: List<String>,
    initialCurrencyCode: String? = null,
    onSaveRate: (String, Long) -> Unit,
    onRemoveRate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialNormalized = remember(initialCurrencyCode) { PassbookOfflineFxResolver.normalizeCurrencyCode(initialCurrencyCode) }
    var currencyInput by remember(initialNormalized) { mutableStateOf(initialNormalized.orEmpty()) }
    var rateInput by remember(initialNormalized) {
        mutableStateOf(
            initialNormalized
                ?.let { offlineFxRates[it] }
                ?.let { PassbookOfflineFxResolver.formatRateFromMicroInr(it.rateMicroInrPerUnit) }
                .orEmpty(),
        )
    }
    var validationErrorRes by remember { mutableStateOf<Int?>(null) }

    val unconfiguredDetected =
        remember(detectedForeignCurrencies, offlineFxRates) {
            detectedForeignCurrencies
                .mapNotNull(PassbookOfflineFxResolver::normalizeCurrencyCode)
                .distinct()
                .filterNot { it in offlineFxRates }
                .sorted()
        }
    val sortedSavedRates =
        remember(offlineFxRates) {
            offlineFxRates.values.sortedBy { it.currencyCode }
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = PassbookOfflineFxTestTags.SHEET,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_offline_fx_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.passbook_offline_fx_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (unconfiguredDetected.isNotEmpty()) {
                OfflineFxDetectedCurrenciesSection(
                    currencies = unconfiguredDetected,
                    selectedCode = PassbookOfflineFxResolver.normalizeCurrencyCode(currencyInput),
                    onSelectCode = { code ->
                        currencyInput = code
                        rateInput =
                            offlineFxRates[code]
                                ?.let { PassbookOfflineFxResolver.formatRateFromMicroInr(it.rateMicroInrPerUnit) }
                                .orEmpty()
                        validationErrorRes = null
                    },
                )
            }

            OfflineFxRateEditorForm(
                currencyInput = currencyInput,
                rateInput = rateInput,
                validationErrorRes = validationErrorRes,
                onCurrencyChange = { raw ->
                    currencyInput = raw.uppercase(Locale.ROOT).filter { it.isLetter() }.take(3)
                    validationErrorRes = null
                },
                onRateChange = { raw ->
                    rateInput = raw.filter { it.isDigit() || it == '.' || it == ',' }
                    validationErrorRes = null
                },
                onSaveClick = {
                    val normalizedCode = PassbookOfflineFxResolver.normalizeCurrencyCode(currencyInput)
                    val parsedMicro = PassbookOfflineFxResolver.parseRateToMicroInrPerUnit(rateInput)
                    when {
                        normalizedCode == null -> validationErrorRes = R.string.passbook_offline_fx_error_currency
                        parsedMicro == null -> validationErrorRes = R.string.passbook_offline_fx_error_rate
                        else -> {
                            onSaveRate(normalizedCode, parsedMicro)
                            currencyInput = ""
                            rateInput = ""
                            validationErrorRes = null
                        }
                    }
                },
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            OfflineFxSavedRatesSection(
                rates = sortedSavedRates,
                onEditRate = { rate ->
                    currencyInput = rate.currencyCode
                    rateInput = PassbookOfflineFxResolver.formatRateFromMicroInr(rate.rateMicroInrPerUnit)
                    validationErrorRes = null
                },
                onRemoveRate = onRemoveRate,
            )

            Button(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(PassbookOfflineFxTestTags.DONE_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_accounts_done))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfflineFxDetectedCurrenciesSection(
    currencies: List<String>,
    selectedCode: String?,
    onSelectCode: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.passbook_offline_fx_detected_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            modifier = Modifier.fillMaxWidth(),
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp,
        ) {
            currencies.forEach { code ->
                RadioChip(
                    selected = selectedCode == code,
                    onClick = { onSelectCode(code) },
                    label = { Text(code) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookOfflineFxTestTags.detectedCurrencyChip(code)),
                )
            }
        }
    }
}

@Composable
private fun OfflineFxRateEditorForm(
    currencyInput: String,
    rateInput: String,
    validationErrorRes: Int?,
    onCurrencyChange: (String) -> Unit,
    onRateChange: (String) -> Unit,
    onSaveClick: () -> Unit,
) {
    val normalizedCode = PassbookOfflineFxResolver.normalizeCurrencyCode(currencyInput)
    val parsedMicro = PassbookOfflineFxResolver.parseRateToMicroInrPerUnit(rateInput)
    val rateLabel =
        if (normalizedCode != null) {
            stringResource(R.string.passbook_offline_fx_rate_label, normalizedCode)
        } else {
            stringResource(R.string.passbook_offline_fx_rate_label_generic)
        }

    val currencyError =
        if (validationErrorRes == R.string.passbook_offline_fx_error_currency) {
            stringResource(R.string.passbook_offline_fx_error_currency)
        } else {
            null
        }
    val rateError =
        if (validationErrorRes == R.string.passbook_offline_fx_error_rate) {
            stringResource(R.string.passbook_offline_fx_error_rate)
        } else {
            null
        }
    val fontScale = LocalDensity.current.fontScale

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackInputs =
                shouldReflowAdaptiveLayout(
                    maxWidth = maxWidth,
                    fontScale = fontScale,
                )
            if (stackInputs) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OfflineFxCurrencyInputField(
                        currencyInput = currencyInput,
                        errorMessage = currencyError,
                        onCurrencyChange = onCurrencyChange,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OfflineFxRateInputField(
                        rateInput = rateInput,
                        rateLabel = rateLabel,
                        errorMessage = rateError,
                        onRateChange = onRateChange,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OfflineFxCurrencyInputField(
                        currencyInput = currencyInput,
                        errorMessage = currencyError,
                        onCurrencyChange = onCurrencyChange,
                        modifier = Modifier.weight(0.42f),
                    )
                    OfflineFxRateInputField(
                        rateInput = rateInput,
                        rateLabel = rateLabel,
                        errorMessage = rateError,
                        onRateChange = onRateChange,
                        modifier = Modifier.weight(0.58f),
                    )
                }
            }
        }

        if (normalizedCode != null && parsedMicro != null) {
            val sampleMinorUnits = offlineFxPreviewSampleMinorUnits(normalizedCode)
            val sampleForeign = InrCurrencyFormatter.formatAmount(sampleMinorUnits, normalizedCode)
            val sampleInrPaise =
                PassbookOfflineFxResolver.convertMinorUnitsToInrPaise(
                    amountMinorUnits = sampleMinorUnits,
                    currencyCode = normalizedCode,
                    rateMicroInrPerUnit = parsedMicro,
                )
            val sampleInr = InrCurrencyFormatter.formatRupeesFromPaise(sampleInrPaise)
            Text(
                text = stringResource(R.string.passbook_offline_fx_preview, sampleForeign, sampleInr),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(PassbookOfflineFxTestTags.PREVIEW_TEXT),
            )
        }

        Button(
            onClick = onSaveClick,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(PassbookOfflineFxTestTags.SAVE_BUTTON),
        ) {
            Text(text = stringResource(R.string.passbook_offline_fx_save_rate))
        }
    }
}

@Composable
private fun OfflineFxCurrencyInputField(
    currencyInput: String,
    errorMessage: String?,
    onCurrencyChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    PrivateSmsLabeledTextField(
        value = currencyInput,
        onValueChange = onCurrencyChange,
        label = stringResource(R.string.passbook_offline_fx_currency_label),
        placeholder = "USD",
        errorMessage = errorMessage,
        errorTestTag = PassbookOfflineFxTestTags.ERROR_TEXT,
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
            ),
        modifier = modifier.testTag(PassbookOfflineFxTestTags.CURRENCY_INPUT),
    )
}

@Composable
private fun OfflineFxRateInputField(
    rateInput: String,
    rateLabel: String,
    errorMessage: String?,
    onRateChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    PrivateSmsLabeledTextField(
        value = rateInput,
        onValueChange = onRateChange,
        label = rateLabel,
        placeholder = stringResource(R.string.passbook_offline_fx_rate_placeholder),
        errorMessage = errorMessage,
        errorTestTag = PassbookOfflineFxTestTags.ERROR_TEXT,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier.testTag(PassbookOfflineFxTestTags.RATE_INPUT),
    )
}

@Composable
private fun OfflineFxSavedRatesSection(
    rates: List<OfflineFxRate>,
    onEditRate: (OfflineFxRate) -> Unit,
    onRemoveRate: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.passbook_offline_fx_saved_section_title),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        if (rates.isEmpty()) {
            Text(
                text = stringResource(R.string.passbook_offline_fx_empty_list),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            rates.forEach { rate ->
                OfflineFxSavedRateRow(
                    rate = rate,
                    onEdit = { onEditRate(rate) },
                    onRemove = { onRemoveRate(rate.currencyCode) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfflineFxSavedRateRow(
    rate: OfflineFxRate,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    val formattedRate = PassbookOfflineFxResolver.formatRateFromMicroInr(rate.rateMicroInrPerUnit)
    val editCd = stringResource(R.string.passbook_offline_fx_edit_action_cd, rate.currencyCode)
    val removeCd = stringResource(R.string.passbook_offline_fx_remove_action_cd, rate.currencyCode)
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookOfflineFxTestTags.rateRow(rate.currencyCode)),
    ) {
        AdaptiveHeaderRow(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalSpacing = 8.dp,
            verticalSpacing = 4.dp,
            titleContent = { titleModifier ->
                Column(modifier = titleModifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.passbook_offline_fx_row_rate, rate.currencyCode, formattedRate),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (rate.updatedAtEpochMillis > 0L) {
                        Text(
                            text =
                                stringResource(
                                    R.string.passbook_offline_fx_row_updated,
                                    PassbookDateFormatters.formatCashDate(rate.updatedAtEpochMillis),
                                ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            trailingContent = {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onEdit,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = editCd }
                                .testTag(PassbookOfflineFxTestTags.editRateButton(rate.currencyCode)),
                    ) {
                        Text(text = stringResource(R.string.passbook_offline_fx_edit_action))
                    }
                    TextButton(
                        onClick = onRemove,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = removeCd }
                                .testTag(PassbookOfflineFxTestTags.removeRateButton(rate.currencyCode)),
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_offline_fx_remove_action),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
        )
    }
}

internal fun offlineFxPreviewSampleMinorUnits(currencyCode: String): Long =
    if (InrCurrencyFormatter.isZeroDecimalCurrency(currencyCode)) 1L else 100L

@Suppress("LongParameterList")
@Composable
internal fun TransactionDetailForeignInrCard(
    transaction: FinancialTransaction,
    offlineFxRates: Map<String, OfflineFxRate>,
    billedInrOverrideState: PassbookPrivacyAmountState,
    parsedBilledInrOverridePaise: Long?,
    billedInrOverrideError: String?,
    isEffectivelyMasked: Boolean,
    onClearOverride: () -> Unit,
    onOpenOfflineFxRates: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currencyCode = InrCurrencyFormatter.normalizeCurrencyCode(transaction.currencyCode)
    val previewAnnotation =
        TransactionAnnotation(
            transactionId = transaction.id,
            billedInrOverridePaise = parsedBilledInrOverridePaise,
        )
    val resolvedDetail =
        PassbookOfflineFxResolver.resolveInrDetail(
            transaction = transaction,
            annotation = previewAnnotation,
            offlineFxRates = offlineFxRates,
        )
    val (statusVisualText, statusSpokenText) =
        when (resolvedDetail?.source) {
            OfflineInrResolutionSource.TRANSACTION_OVERRIDE -> {
                val amountDisplay =
                    passbookMaskedAmountDisplay(
                        paise = resolvedDetail.amountPaise,
                        hideBalances = isEffectivelyMasked,
                    )
                stringResource(R.string.passbook_detail_foreign_inr_status_override, amountDisplay.visualText) to
                    stringResource(R.string.passbook_detail_foreign_inr_status_override, amountDisplay.spokenText)
            }
            OfflineInrResolutionSource.CURRENCY_TABLE_RATE -> {
                val rate = resolvedDetail.appliedRate
                val rateFormatted =
                    rate?.let { PassbookOfflineFxResolver.formatRateFromMicroInr(it.rateMicroInrPerUnit) }.orEmpty()
                val amountDisplay =
                    passbookMaskedAmountDisplay(
                        paise = resolvedDetail.amountPaise,
                        hideBalances = isEffectivelyMasked,
                    )
                stringResource(
                    R.string.passbook_detail_foreign_inr_status_rate,
                    currencyCode,
                    rateFormatted,
                    amountDisplay.visualText,
                ) to
                    stringResource(
                        R.string.passbook_detail_foreign_inr_status_rate,
                        currencyCode,
                        rateFormatted,
                        amountDisplay.spokenText,
                    )
            }
            else -> {
                val unconverted = stringResource(R.string.passbook_detail_foreign_inr_status_unconverted, currencyCode)
                unconverted to unconverted
            }
        }
    val hasOverride = parsedBilledInrOverridePaise != null || billedInrOverrideState.text.isNotEmpty()

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookOfflineFxTestTags.DETAIL_CARD),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_detail_foreign_inr_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            PassbookMaskedText(
                visualText = statusVisualText,
                spokenText = statusSpokenText,
                isMasked = isEffectivelyMasked,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PassbookPrivacyAmountField(
                state = billedInrOverrideState,
                label = stringResource(R.string.passbook_detail_billed_inr_override_label),
                placeholder = stringResource(R.string.passbook_detail_billed_inr_override_placeholder),
                privacyHint = stringResource(R.string.passbook_detail_amount_privacy_preserved_hint),
                revealContentDescription = stringResource(R.string.passbook_detail_amount_privacy_reveal_cd),
                hideContentDescription = stringResource(R.string.passbook_detail_amount_privacy_hide_cd),
                errorMessage = billedInrOverrideError,
                inputTestTag = PassbookOfflineFxTestTags.DETAIL_OVERRIDE_INPUT,
            )
            if (hasOverride) {
                AdaptiveActionRow(
                    leadingContent = {
                        TextButton(
                            onClick = onClearOverride,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookOfflineFxTestTags.DETAIL_OVERRIDE_CLEAR),
                        ) {
                            Text(text = stringResource(R.string.passbook_detail_billed_inr_override_clear))
                        }
                    },
                    trailingContent = {
                        TextButton(
                            onClick = { onOpenOfflineFxRates(currencyCode) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookOfflineFxTestTags.DETAIL_SET_RATE_BUTTON),
                        ) {
                            Text(text = stringResource(R.string.passbook_detail_set_fx_rate_action, currencyCode))
                        }
                    },
                )
            } else {
                AdaptiveActionRow {
                    TextButton(
                        onClick = { onOpenOfflineFxRates(currencyCode) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookOfflineFxTestTags.DETAIL_SET_RATE_BUTTON),
                    ) {
                        Text(text = stringResource(R.string.passbook_detail_set_fx_rate_action, currencyCode))
                    }
                }
            }
        }
    }
}
