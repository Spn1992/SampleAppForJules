package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineEmptyState
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PoliteStatusAnnouncement
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.mergedSemanticGroup
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.coroutines.coroutineContext

object PassbookDebtPayoffPlannerTestTags {
    const val SHEET = "passbook_debt_payoff_planner_sheet"
    const val CURRENCY_SELECTOR = "passbook_debt_planner_currency_selector"
    const val STRATEGY_SNOWBALL = "passbook_debt_planner_strategy_snowball"
    const val STRATEGY_AVALANCHE = "passbook_debt_planner_strategy_avalanche"
    const val EXTRA_PAYMENT_INPUT = "passbook_debt_planner_extra_payment_input"
    const val EXTRA_PAYMENT_ERROR = "passbook_debt_planner_extra_payment_error"
    const val EXTRA_PAYMENT_REVEAL = "passbook_debt_planner_extra_payment_reveal"
    const val INCLUDE_CARDS_SWITCH = "passbook_debt_planner_include_cards_switch"
    const val CARD_APR_INPUT = "passbook_debt_planner_card_apr_input"
    const val CARD_APR_ERROR = "passbook_debt_planner_card_apr_error"
    const val SUMMARY_CARD = "passbook_debt_planner_summary_card"
    const val PROJECTION_STATUS_ANNOUNCEMENT = "passbook_debt_planner_projection_status_announcement"
    const val DEBT_FREE_VALUE = "passbook_debt_planner_debt_free_value"
    const val TOTAL_INTEREST_VALUE = "passbook_debt_planner_total_interest_value"
    const val INTEREST_SAVED_VALUE = "passbook_debt_planner_interest_saved_value"
    const val COMPARISON_NOTE = "passbook_debt_planner_comparison_note"
    const val NEGATIVE_AMORTIZATION_WARNING = "passbook_debt_planner_neg_amort_warning"
    const val EMPTY_STATE = "passbook_debt_planner_empty_state"
    const val ADD_LIABILITY_BUTTON = "passbook_debt_planner_add_liability_button"
    const val CLOSE_BUTTON = "passbook_debt_planner_close_button"

    fun currencyChip(currencyCode: String): String = "passbook_debt_planner_currency_$currencyCode"

    fun payoffRow(debtId: String): String = "passbook_debt_planner_row_$debtId"

    fun incompleteEditButton(accountId: String): String = "passbook_debt_planner_incomplete_edit_$accountId"
}

internal data class PassbookDebtPlannerDraftState(
    val selectedStrategy: DebtPayoffStrategy = DebtPayoffStrategy.AVALANCHE,
    val selectedCurrencyCode: String? = null,
    val extraPaymentInput: String = "",
    val includeCardDues: Boolean = false,
    val cardAprInput: String = "36",
)

private const val DEBT_PLANNER_INPUT_DEBOUNCE_MILLIS = 150L

private data class DebtPlannerBaselineKey(
    val manualAccounts: List<PassbookManualAccount>,
    val cardBillDues: Map<String, CardBillDueSummary>,
    val includeCardBills: Boolean,
    val cardAprBps: Int,
    val currencyCode: String,
    val referenceTimeMillis: Long,
) {
    fun compare(
        extraMonthlyPaymentPaise: Long,
        zeroExtraBaselines: DebtPayoffZeroExtraBaselines? = null,
    ): DebtPayoffComparison =
        PassbookDebtPayoffEngine.compareStrategies(
            manualAccounts = manualAccounts,
            extraMonthlyPaymentPaise = extraMonthlyPaymentPaise,
            referenceTimeMillis = referenceTimeMillis,
            includeCardBills = includeCardBills,
            cardBillDues = cardBillDues,
            cardBillSimulationAprBps = cardAprBps,
            currencyCode = currencyCode,
            zeroExtraBaselines = zeroExtraBaselines,
        )
}

private data class DebtPlannerSimulationRequest(
    val baselineKey: DebtPlannerBaselineKey,
    val extraPaymentPaise: Long,
) {
    suspend fun computeWithBaselines(
        cachedBaselines: DebtPayoffZeroExtraBaselines?,
    ): Pair<DebtPayoffComparison, DebtPayoffZeroExtraBaselines> {
        if (cachedBaselines != null) {
            return baselineKey.compare(extraPaymentPaise, cachedBaselines) to cachedBaselines
        }
        val zeroExtraComparison = baselineKey.compare(extraMonthlyPaymentPaise = 0L)
        val baselines =
            DebtPayoffZeroExtraBaselines(
                snowball = zeroExtraComparison.snowball,
                avalanche = zeroExtraComparison.avalanche,
            )
        if (extraPaymentPaise == 0L) {
            return zeroExtraComparison to baselines
        }
        coroutineContext.ensureActive()
        return baselineKey.compare(extraPaymentPaise, baselines) to baselines
    }
}

private data class CachedDebtPlannerBaselines(
    val key: DebtPlannerBaselineKey,
    val baselines: DebtPayoffZeroExtraBaselines,
)

private object DebtPlannerAsyncSimulator {
    @Suppress("LongParameterList")
    @Composable
    fun rememberComparison(
        manualAccounts: List<PassbookManualAccount>,
        cardBillDues: Map<String, CardBillDueSummary>,
        includeCardBills: Boolean,
        activeCurrencyCode: String,
        referenceTimeMillis: Long,
        extraPaymentPaise: Long,
        cardAprBps: Int,
        simulationDispatcher: CoroutineDispatcher,
        debounceMillis: Long,
    ): DebtPayoffComparison? {
        var debouncedExtraPaymentPaise by remember(activeCurrencyCode) { mutableStateOf(extraPaymentPaise) }
        var debouncedCardAprBps by remember { mutableStateOf(cardAprBps) }

        LaunchedEffect(activeCurrencyCode, extraPaymentPaise, debounceMillis) {
            if (debouncedExtraPaymentPaise != extraPaymentPaise) {
                if (debounceMillis > 0L) {
                    delay(debounceMillis)
                }
                debouncedExtraPaymentPaise = extraPaymentPaise
            }
        }
        LaunchedEffect(cardAprBps, debounceMillis) {
            if (debouncedCardAprBps != cardAprBps) {
                if (debounceMillis > 0L) {
                    delay(debounceMillis)
                }
                debouncedCardAprBps = cardAprBps
            }
        }

        val baselineKey =
            DebtPlannerBaselineKey(
                manualAccounts = manualAccounts,
                cardBillDues = cardBillDues,
                includeCardBills = includeCardBills,
                cardAprBps = debouncedCardAprBps,
                currencyCode = activeCurrencyCode,
                referenceTimeMillis = referenceTimeMillis,
            )
        val simulationRequest =
            DebtPlannerSimulationRequest(
                baselineKey = baselineKey,
                extraPaymentPaise = debouncedExtraPaymentPaise,
            )

        var cachedBaselines by remember { mutableStateOf<CachedDebtPlannerBaselines?>(null) }
        var comparison by remember { mutableStateOf<DebtPayoffComparison?>(null) }

        LaunchedEffect(simulationRequest, simulationDispatcher) {
            val reusableBaselines = cachedBaselines?.takeIf { it.key == simulationRequest.baselineKey }?.baselines
            val (nextComparison, nextBaselines) =
                withContext(simulationDispatcher) {
                    simulationRequest.computeWithBaselines(reusableBaselines)
                }
            cachedBaselines = CachedDebtPlannerBaselines(simulationRequest.baselineKey, nextBaselines)
            comparison = nextComparison
        }

        return comparison
    }
}

@Composable
private fun resolveDebtPlannerDraftHolder(
    draftState: PassbookDebtPlannerDraftState?,
    onDraftStateChange: ((PassbookDebtPlannerDraftState) -> Unit)?,
): Pair<PassbookDebtPlannerDraftState, (PassbookDebtPlannerDraftState) -> Unit> {
    var localDraftState by remember { mutableStateOf(draftState ?: PassbookDebtPlannerDraftState()) }
    val currentDraftState = draftState ?: localDraftState
    val updateDraftState: (PassbookDebtPlannerDraftState) -> Unit = { updated ->
        if (onDraftStateChange != null) {
            onDraftStateChange(updated)
        } else {
            localDraftState = updated
        }
    }
    return currentDraftState to updateDraftState
}

@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun PassbookDebtPayoffPlannerSheet(
    manualAccounts: List<PassbookManualAccount>,
    cardBillDues: Map<String, CardBillDueSummary>,
    hideBalances: Boolean,
    referenceTimeMillis: Long,
    onDismiss: () -> Unit,
    onAddLiabilityClick: () -> Unit,
    onEditLiabilityClick: (PassbookManualAccount) -> Unit,
    draftState: PassbookDebtPlannerDraftState? = null,
    onDraftStateChange: ((PassbookDebtPlannerDraftState) -> Unit)? = null,
    simulationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    debounceMillis: Long = DEBT_PLANNER_INPUT_DEBOUNCE_MILLIS,
) {
    val availableCurrencyCodes =
        remember(manualAccounts, cardBillDues) {
            PassbookDebtPayoffEngine.availableCurrencyCodes(
                manualAccounts = manualAccounts,
                cardBillDues = cardBillDues,
            )
        }
    val (currentDraftState, updateDraftState) =
        resolveDebtPlannerDraftHolder(
            draftState = draftState,
            onDraftStateChange = onDraftStateChange,
        )
    val selectedStrategy = currentDraftState.selectedStrategy
    val includeCardDues = currentDraftState.includeCardDues
    val cardAprInput = currentDraftState.cardAprInput
    val defaultCurrencyCode =
        remember(manualAccounts, includeCardDues, cardBillDues) {
            PassbookDebtPayoffEngine.defaultCurrencyCode(
                manualAccounts = manualAccounts,
                includeCardBills = includeCardDues,
                cardBillDues = cardBillDues,
            )
        }
    val activeCurrencyCode =
        rememberDebtPlannerCurrencySelection(
            availableCurrencyCodes = availableCurrencyCodes,
            defaultCurrencyCode = defaultCurrencyCode,
            selectedCurrencyCode = currentDraftState.selectedCurrencyCode,
            onClearInvalidSelection = {
                updateDraftState(currentDraftState.copy(selectedCurrencyCode = null))
            },
        )
    val extraPaymentState =
        rememberPassbookPrivacyAmountState(
            savedPaise = null,
            hideBalances = hideBalances,
            allowZero = true,
            currencyCode = activeCurrencyCode,
            initialTextOverride = currentDraftState.extraPaymentInput,
        )
    LaunchedEffect(extraPaymentState, currentDraftState.extraPaymentInput) {
        if (extraPaymentState.text != currentDraftState.extraPaymentInput) {
            extraPaymentState.onValueChange(currentDraftState.extraPaymentInput)
        }
    }

    val extraPaymentResolution = extraPaymentState.resolveOptionalPaise()
    val extraPaymentHasError = extraPaymentResolution is PassbookOptionalAmountResolution.Invalid
    val extraPaymentPaise =
        (extraPaymentResolution as? PassbookOptionalAmountResolution.Valid)
            ?.paise
            ?.coerceAtLeast(0L)
            ?: 0L
    val cardAprParseResult = remember(cardAprInput) { parseOptionalAprPercentToBps(cardAprInput) }
    val cardAprHasError = cardAprParseResult is OptionalAprParseResult.Invalid
    val cardAprBps =
        (cardAprParseResult as? OptionalAprParseResult.Valid)
            ?.aprBps
            ?: PassbookDebtPayoffEngine.DEFAULT_CARD_BILL_APR_BPS
    val startMonth =
        remember(referenceTimeMillis) {
            YearMonth.from(Instant.ofEpochMilli(referenceTimeMillis).atZone(ZoneId.systemDefault()))
        }
    val activeCardDuesCount =
        remember(cardBillDues) {
            cardBillDues.values.count { ((it.remainingDuePaise ?: it.totalDuePaise) ?: 0L) > 0L }
        }
    val showCardDuesToggle =
        activeCardDuesCount > 0 && activeCurrencyCode == InrCurrencyFormatter.DEFAULT_CURRENCY_CODE

    val comparison =
        DebtPlannerAsyncSimulator.rememberComparison(
            manualAccounts = manualAccounts,
            cardBillDues = cardBillDues,
            includeCardBills = includeCardDues && showCardDuesToggle,
            activeCurrencyCode = activeCurrencyCode,
            referenceTimeMillis = referenceTimeMillis,
            extraPaymentPaise = extraPaymentPaise,
            cardAprBps = cardAprBps,
            simulationDispatcher = simulationDispatcher,
            debounceMillis = debounceMillis,
        )

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = PassbookDebtPayoffPlannerTestTags.SHEET,
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_debt_planner_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.passbook_debt_planner_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            DebtPlannerControlsSection(
                availableCurrencyCodes = availableCurrencyCodes,
                selectedCurrencyCode = activeCurrencyCode,
                onSelectCurrencyCode = { code ->
                    updateDraftState(currentDraftState.copy(selectedCurrencyCode = code))
                },
                selectedStrategy = selectedStrategy,
                onSelectStrategy = { strategy ->
                    updateDraftState(currentDraftState.copy(selectedStrategy = strategy))
                },
                extraPaymentState = extraPaymentState,
                extraPaymentHasError = extraPaymentHasError,
                onExtraPaymentUserValueChange = {
                    updateDraftState(currentDraftState.copy(extraPaymentInput = extraPaymentState.text))
                },
                showCardDuesToggle = showCardDuesToggle,
                activeCardDuesCount = activeCardDuesCount,
                includeCardDues = includeCardDues,
                onIncludeCardDuesChange = { include ->
                    updateDraftState(currentDraftState.copy(includeCardDues = include))
                },
                cardAprInput = cardAprInput,
                cardAprHasError = cardAprHasError,
                onCardAprInputChange = { apr ->
                    updateDraftState(currentDraftState.copy(cardAprInput = apr))
                },
            )

            comparison?.let { resolvedComparison ->
                val activeSchedule =
                    when (selectedStrategy) {
                        DebtPayoffStrategy.SNOWBALL -> resolvedComparison.snowball
                        DebtPayoffStrategy.AVALANCHE -> resolvedComparison.avalanche
                    }
                if (resolvedComparison.simulatedAccounts.isEmpty()) {
                    AccessibleInlineEmptyState(
                        title = stringResource(R.string.passbook_debt_planner_empty_title),
                        message = stringResource(R.string.passbook_debt_planner_empty_body),
                        modifier = Modifier.testTag(PassbookDebtPayoffPlannerTestTags.EMPTY_STATE),
                        actionContent = {
                            PrivateSmsOutlinedButton(
                                onClick = onAddLiabilityClick,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag(PassbookDebtPayoffPlannerTestTags.ADD_LIABILITY_BUTTON),
                            ) {
                                Text(text = stringResource(R.string.passbook_debt_planner_add_liability_cta))
                            }
                        },
                    )
                } else {
                    DebtPlannerProjectionSummaryCard(
                        schedule = activeSchedule,
                        comparison = resolvedComparison,
                        hideBalances = hideBalances,
                    )

                    DebtPlannerPayoffOrderSection(
                        schedule = activeSchedule,
                        startMonth = startMonth,
                        hideBalances = hideBalances,
                    )
                }

                if (resolvedComparison.incompleteLiabilities.isNotEmpty()) {
                    HorizontalDivider()
                    DebtPlannerIncompleteLiabilitiesSection(
                        incompleteLiabilities = resolvedComparison.incompleteLiabilities,
                        hideBalances = hideBalances,
                        onEditLiabilityClick = onEditLiabilityClick,
                    )
                }
            }

            Button(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(PassbookDebtPayoffPlannerTestTags.CLOSE_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_debt_planner_close_cta))
            }
        }
    }
}

@Composable
private fun rememberDebtPlannerCurrencySelection(
    availableCurrencyCodes: List<String>,
    defaultCurrencyCode: String,
    selectedCurrencyCode: String?,
    onClearInvalidSelection: () -> Unit,
): String {
    val normalizedSelection =
        selectedCurrencyCode
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(InrCurrencyFormatter::normalizeCurrencyCode)
    val hasValidManualSelection =
        normalizedSelection != null && normalizedSelection in availableCurrencyCodes
    val activeCurrencyCode =
        when {
            hasValidManualSelection -> normalizedSelection
            availableCurrencyCodes.isEmpty() -> InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
            defaultCurrencyCode in availableCurrencyCodes -> defaultCurrencyCode
            else -> availableCurrencyCodes.first()
        }
    LaunchedEffect(selectedCurrencyCode, hasValidManualSelection) {
        if (selectedCurrencyCode != null && !hasValidManualSelection) {
            onClearInvalidSelection()
        }
    }
    return activeCurrencyCode
}

@Suppress("LongParameterList")
@Composable
private fun DebtPlannerControlsSection(
    availableCurrencyCodes: List<String>,
    selectedCurrencyCode: String,
    onSelectCurrencyCode: (String) -> Unit,
    selectedStrategy: DebtPayoffStrategy,
    onSelectStrategy: (DebtPayoffStrategy) -> Unit,
    extraPaymentState: PassbookPrivacyAmountState,
    extraPaymentHasError: Boolean,
    onExtraPaymentUserValueChange: () -> Unit,
    showCardDuesToggle: Boolean,
    activeCardDuesCount: Int,
    includeCardDues: Boolean,
    onIncludeCardDuesChange: (Boolean) -> Unit,
    cardAprInput: String,
    cardAprHasError: Boolean,
    onCardAprInputChange: (String) -> Unit,
) {
    if (availableCurrencyCodes.size > 1) {
        DebtPlannerCurrencySelector(
            currencyCodes = availableCurrencyCodes,
            selectedCurrencyCode = selectedCurrencyCode,
            onSelectCurrencyCode = onSelectCurrencyCode,
        )
    }

    Text(
        text = stringResource(R.string.passbook_debt_planner_strategy_label),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        horizontalSpacing = 8.dp,
        verticalSpacing = 4.dp,
    ) {
        RadioChip(
            selected = selectedStrategy == DebtPayoffStrategy.AVALANCHE,
            onClick = { onSelectStrategy(DebtPayoffStrategy.AVALANCHE) },
            label = { Text(stringResource(R.string.passbook_debt_planner_strategy_avalanche)) },
            modifier = Modifier.testTag(PassbookDebtPayoffPlannerTestTags.STRATEGY_AVALANCHE),
        )
        RadioChip(
            selected = selectedStrategy == DebtPayoffStrategy.SNOWBALL,
            onClick = { onSelectStrategy(DebtPayoffStrategy.SNOWBALL) },
            label = { Text(stringResource(R.string.passbook_debt_planner_strategy_snowball)) },
            modifier = Modifier.testTag(PassbookDebtPayoffPlannerTestTags.STRATEGY_SNOWBALL),
        )
    }

    PassbookPrivacyAmountField(
        state = extraPaymentState,
        label = stringResource(R.string.passbook_debt_planner_extra_payment_label),
        placeholder = stringResource(R.string.passbook_debt_planner_extra_payment_placeholder),
        privacyHint = stringResource(R.string.passbook_debt_planner_extra_payment_privacy_hint),
        revealContentDescription = stringResource(R.string.passbook_debt_planner_extra_payment_reveal_cd),
        hideContentDescription = stringResource(R.string.passbook_debt_planner_extra_payment_hide_cd),
        errorMessage =
            if (extraPaymentHasError) {
                stringResource(R.string.passbook_debt_planner_extra_payment_error)
            } else {
                null
            },
        onUserValueChange = onExtraPaymentUserValueChange,
        inputTestTag = PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_INPUT,
        errorTestTag = PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_ERROR,
        revealButtonTestTag = PassbookDebtPayoffPlannerTestTags.EXTRA_PAYMENT_REVEAL,
        modifier = Modifier.fillMaxWidth(),
    )

    if (showCardDuesToggle) {
        PrivateSmsToggleRow(
            title = stringResource(R.string.passbook_debt_planner_include_cards_label),
            subtitle = stringResource(R.string.passbook_debt_planner_include_cards_subtitle, activeCardDuesCount),
            checked = includeCardDues,
            onCheckedChange = onIncludeCardDuesChange,
            modifier = Modifier.testTag(PassbookDebtPayoffPlannerTestTags.INCLUDE_CARDS_SWITCH),
        )
        if (includeCardDues) {
            PrivateSmsLabeledTextField(
                value = cardAprInput,
                onValueChange = onCardAprInputChange,
                label = stringResource(R.string.passbook_debt_planner_card_apr_label),
                placeholder = stringResource(R.string.passbook_debt_planner_card_apr_placeholder),
                errorMessage =
                    if (cardAprHasError) {
                        stringResource(R.string.passbook_manual_accounts_apr_error)
                    } else {
                        null
                    },
                errorTestTag = PassbookDebtPayoffPlannerTestTags.CARD_APR_ERROR,
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookDebtPayoffPlannerTestTags.CARD_APR_INPUT),
            )
        }
    }
}

@Composable
private fun DebtPlannerCurrencySelector(
    currencyCodes: List<String>,
    selectedCurrencyCode: String,
    onSelectCurrencyCode: (String) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookDebtPayoffPlannerTestTags.CURRENCY_SELECTOR),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.passbook_debt_planner_currency_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
        ) {
            currencyCodes.forEach { code ->
                val isSelected = selectedCurrencyCode.equals(code, ignoreCase = true)
                val chipCd = stringResource(R.string.passbook_debt_planner_currency_option_cd, code)
                RadioChip(
                    selected = isSelected,
                    onClick = { onSelectCurrencyCode(code) },
                    label = { Text(code) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = chipCd
                            }.testTag(PassbookDebtPayoffPlannerTestTags.currencyChip(code)),
                )
            }
        }
    }
}

@Composable
private fun resolveDebtPlannerDebtFreeText(
    schedule: DebtPayoffPlanResult,
    isUnpayableNegativeAmortization: Boolean,
): String {
    val locale = LocalLocale.current.platformLocale
    val formattedMonth =
        schedule.debtFreeMonthKey?.let { key ->
            runCatching {
                YearMonth.parse(key).format(PassbookDateFormatters.monthYearFormatter(locale))
            }.getOrDefault(key)
        }
    return when {
        isUnpayableNegativeAmortization ->
            stringResource(R.string.passbook_debt_planner_debt_free_negative_amortization)
        schedule.hitMaxMonthsCap || schedule.monthsToDebtFree == null || formattedMonth == null ->
            stringResource(R.string.passbook_debt_planner_debt_free_capped)
        else ->
            stringResource(
                R.string.passbook_debt_planner_debt_free_months,
                schedule.monthsToDebtFree,
                formattedMonth,
            )
    }
}

@Suppress("LongMethod")
@Composable
private fun DebtPlannerProjectionSummaryCard(
    schedule: DebtPayoffPlanResult,
    comparison: DebtPayoffComparison,
    hideBalances: Boolean,
) {
    val isUnpayableNegativeAmortization =
        schedule.hasNegativeAmortization && schedule.monthsToDebtFree == null && !schedule.hitMaxMonthsCap
    val debtFreeText = resolveDebtPlannerDebtFreeText(schedule, isUnpayableNegativeAmortization)
    val totalInterestDisplay =
        passbookMaskedAmountDisplay(
            paise = schedule.totalInterestPaidPaise,
            hideBalances = hideBalances,
            currencyCode = schedule.currencyCode,
        )
    val interestSavedDisplay =
        passbookMaskedAmountDisplay(
            paise = schedule.interestSavedVsMinimumPaise,
            hideBalances = hideBalances,
            currencyCode = schedule.currencyCode,
        )
    val liveProjectionSummary =
        if (isUnpayableNegativeAmortization) {
            stringResource(R.string.passbook_debt_planner_projection_announcement_negative_amortization)
        } else {
            stringResource(
                R.string.passbook_debt_planner_projection_announcement,
                debtFreeText,
                totalInterestDisplay.spokenText,
                interestSavedDisplay.spokenText,
            )
        }
    val initialProjectionSummary = remember { liveProjectionSummary }
    var announcedProjectionSummary by remember { mutableStateOf("") }
    LaunchedEffect(liveProjectionSummary) {
        if (liveProjectionSummary != initialProjectionSummary || announcedProjectionSummary.isNotEmpty()) {
            announcedProjectionSummary = liveProjectionSummary
        }
    }

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookDebtPayoffPlannerTestTags.SUMMARY_CARD),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PoliteStatusAnnouncement(
                announcement = announcedProjectionSummary,
                modifier = Modifier.testTag(PassbookDebtPayoffPlannerTestTags.PROJECTION_STATUS_ANNOUNCEMENT),
            )
            Text(
                text = stringResource(R.string.passbook_debt_planner_summary_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )

            if (schedule.hasNegativeAmortization) {
                val affectedNames =
                    schedule.accountSchedules
                        .filter { it.accountId in schedule.negativeAmortizationAccountIds }
                        .joinToString(", ") { it.name }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookDebtPayoffPlannerTestTags.NEGATIVE_AMORTIZATION_WARNING),
                ) {
                    AccessibleInlineStatusText(
                        text = stringResource(R.string.passbook_debt_planner_negative_amortization_warning, affectedNames),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        tone = AccessibleInlineStatusTone.Error,
                        liveRegionMode = LiveRegionMode.Polite,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.mergedSemanticGroup(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_debt_planner_debt_free_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = debtFreeText,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag(PassbookDebtPayoffPlannerTestTags.DEBT_FREE_VALUE),
                    )
                }

                Column(
                    modifier = Modifier.mergedSemanticGroup(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_debt_planner_total_interest_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isUnpayableNegativeAmortization) {
                        Text(
                            text = stringResource(R.string.passbook_debt_planner_total_interest_negative_amortization),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag(PassbookDebtPayoffPlannerTestTags.TOTAL_INTEREST_VALUE),
                        )
                    } else {
                        PassbookMaskedAmountText(
                            paise = schedule.totalInterestPaidPaise,
                            hideBalances = hideBalances,
                            currencyCode = schedule.currencyCode,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color =
                                if (hideBalances) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag(PassbookDebtPayoffPlannerTestTags.TOTAL_INTEREST_VALUE),
                        )
                    }
                }

                Column(
                    modifier = Modifier.mergedSemanticGroup(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_debt_planner_interest_saved_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    PassbookMaskedAmountText(
                        paise = schedule.interestSavedVsMinimumPaise,
                        hideBalances = hideBalances,
                        currencyCode = schedule.currencyCode,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color =
                            if (hideBalances) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag(PassbookDebtPayoffPlannerTestTags.INTEREST_SAVED_VALUE),
                    )
                }
            }

            DebtPlannerStrategyComparisonNote(
                comparison = comparison,
                hideBalances = hideBalances,
            )
        }
    }
}

@Composable
private fun DebtPlannerStrategyComparisonNote(
    comparison: DebtPayoffComparison,
    hideBalances: Boolean,
) {
    val diff = comparison.avalancheInterestSavingsOverSnowballPaise
    val comparisonDisplay =
        passbookMaskedAmountDisplay(
            paise = kotlin.math.abs(diff),
            hideBalances = hideBalances,
            currencyCode = comparison.currencyCode,
        )
    val comparisonVisual =
        when {
            diff > 0L ->
                stringResource(
                    R.string.passbook_debt_planner_avalanche_vs_snowball_note,
                    comparisonDisplay.visualText,
                )
            diff < 0L ->
                stringResource(
                    R.string.passbook_debt_planner_snowball_vs_avalanche_note,
                    comparisonDisplay.visualText,
                )
            else -> stringResource(R.string.passbook_debt_planner_equal_interest_note)
        }
    val comparisonSpoken =
        when {
            diff > 0L ->
                stringResource(
                    R.string.passbook_debt_planner_avalanche_vs_snowball_note,
                    comparisonDisplay.spokenText,
                )
            diff < 0L ->
                stringResource(
                    R.string.passbook_debt_planner_snowball_vs_avalanche_note,
                    comparisonDisplay.spokenText,
                )
            else -> stringResource(R.string.passbook_debt_planner_equal_interest_note)
        }
    PassbookMaskedText(
        visualText = comparisonVisual,
        spokenText = comparisonSpoken,
        isMasked = hideBalances,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag(PassbookDebtPayoffPlannerTestTags.COMPARISON_NOTE),
    )
}

@Composable
private fun DebtPlannerPayoffOrderSection(
    schedule: DebtPayoffPlanResult,
    startMonth: YearMonth,
    hideBalances: Boolean,
) {
    val locale = LocalLocale.current.platformLocale
    val orderedSchedules =
        remember(schedule.accountSchedules) {
            schedule.accountSchedules.sortedWith(
                compareBy<DebtPayoffAccountSchedule> { it.payoffOrder ?: Int.MAX_VALUE }
                    .thenBy { it.name.lowercase(Locale.ROOT) },
            )
        }
    Text(
        text = stringResource(R.string.passbook_debt_planner_payoff_order_heading, orderedSchedules.size),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.semantics { heading() },
    )
    orderedSchedules.forEachIndexed { index, item ->
        if (index > 0) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        val aprText = formatAprPercentFromBps(item.aprBps)
        val isRowNegativeAmortization =
            item.accountId in schedule.negativeAmortizationAccountIds && item.payoffMonthIndex == null
        val metaText =
            when {
                item.payoffMonthIndex != null -> {
                    val payoffMonthLabel =
                        startMonth
                            .plusMonths(item.payoffMonthIndex.toLong())
                            .format(PassbookDateFormatters.monthYearFormatter(locale))
                    stringResource(
                        R.string.passbook_debt_planner_debt_row_meta,
                        item.payoffMonthIndex,
                        payoffMonthLabel,
                        aprText,
                    )
                }
                isRowNegativeAmortization ->
                    stringResource(R.string.passbook_debt_planner_debt_row_negative_amortization, aprText)
                else ->
                    stringResource(R.string.passbook_debt_planner_debt_row_capped, aprText)
            }
        val interestDisplay =
            passbookMaskedAmountDisplay(
                paise = item.totalInterestPaidPaise,
                hideBalances = hideBalances,
                currencyCode = item.currencyCode,
            )

        AdaptiveKeyValueRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .testTag(PassbookDebtPayoffPlannerTestTags.payoffRow(item.accountId)),
            labelContent = { labelModifier ->
                Column(modifier = labelModifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "${index + 1}. ${item.name}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = metaText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isRowNegativeAmortization) {
                        Text(
                            text = stringResource(R.string.passbook_debt_planner_debt_row_interest_negative_amortization),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        PassbookMaskedText(
                            visualText =
                                stringResource(
                                    R.string.passbook_debt_planner_debt_row_interest,
                                    interestDisplay.visualText,
                                ),
                            spokenText =
                                stringResource(
                                    R.string.passbook_debt_planner_debt_row_interest,
                                    interestDisplay.spokenText,
                                ),
                            isMasked = hideBalances,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            valueContent = {
                PassbookMaskedAmountText(
                    paise = item.startingBalancePaise,
                    hideBalances = hideBalances,
                    currencyCode = item.currencyCode,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            },
        )
    }
}

@Composable
private fun DebtPlannerIncompleteLiabilitiesSection(
    incompleteLiabilities: List<PassbookManualAccount>,
    hideBalances: Boolean,
    onEditLiabilityClick: (PassbookManualAccount) -> Unit,
) {
    Text(
        text = stringResource(R.string.passbook_debt_planner_incomplete_heading, incompleteLiabilities.size),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.semantics { heading() },
    )
    Text(
        text = stringResource(R.string.passbook_debt_planner_incomplete_body),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    incompleteLiabilities.forEach { account ->
        AdaptiveKeyValueRow(
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
            labelContent = { labelModifier ->
                Column(modifier = labelModifier) {
                    Text(
                        text = account.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    PassbookMaskedAmountText(
                        paise = account.currentBalancePaise,
                        hideBalances = hideBalances,
                        currencyCode = account.currencyCode,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            valueContent = {
                val editLabel = stringResource(R.string.passbook_debt_planner_incomplete_edit_cta)
                TextButton(
                    onClick = { onEditLiabilityClick(account) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .accessibleLabelWithContext(
                                visibleLabel = editLabel,
                                supplementalContext = account.name,
                            ).testTag(PassbookDebtPayoffPlannerTestTags.incompleteEditButton(account.accountId)),
                ) {
                    Text(text = editLabel)
                }
            },
        )
    }
}
