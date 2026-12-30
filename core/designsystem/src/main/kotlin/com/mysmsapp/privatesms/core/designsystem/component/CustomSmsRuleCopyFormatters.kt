package com.mysmsapp.privatesms.core.designsystem.component

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.TransactionDirection

/**
 * Resolves a localized, actionable message for every [CustomSmsParserRuleValidationError]
 * using an exhaustive `when` (no wildcard fallback).
 */
fun resolveCustomSmsRuleValidationError(
    resources: Resources,
    error: CustomSmsParserRuleValidationError,
): String =
    when (error) {
        CustomSmsParserRuleValidationError.EMPTY_SENDER_PATTERN ->
            resources.getString(R.string.custom_sms_rule_error_empty_sender)
        CustomSmsParserRuleValidationError.SENDER_PATTERN_TOO_LONG ->
            resources.getString(
                R.string.custom_sms_rule_error_sender_too_long,
                CustomSmsParserRule.MAX_SENDER_PATTERN_LENGTH,
            )
        CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS ->
            resources.getString(R.string.custom_sms_rule_error_invalid_sender_control_chars)
        CustomSmsParserRuleValidationError.WILDCARD_ONLY_PATTERN ->
            resources.getString(R.string.custom_sms_rule_error_wildcard_only)
        CustomSmsParserRuleValidationError.NO_DIRECTION_KEYWORDS ->
            resources.getString(R.string.custom_sms_rule_error_no_direction_keywords)
        CustomSmsParserRuleValidationError.TOO_MANY_KEYWORDS ->
            resources.getString(
                R.string.custom_sms_rule_error_too_many_keywords,
                CustomSmsParserRule.MAX_KEYWORDS_PER_DIRECTION,
            )
        CustomSmsParserRuleValidationError.KEYWORD_TOO_LONG ->
            resources.getString(
                R.string.custom_sms_rule_error_keyword_too_long,
                CustomSmsParserRule.MAX_KEYWORD_LENGTH,
            )
        CustomSmsParserRuleValidationError.TOO_MANY_CURRENCY_TOKENS ->
            resources.getString(
                R.string.custom_sms_rule_error_too_many_currency_tokens,
                CustomSmsParserRule.MAX_CURRENCY_TOKENS,
            )
        CustomSmsParserRuleValidationError.CURRENCY_TOKEN_TOO_LONG ->
            resources.getString(
                R.string.custom_sms_rule_error_currency_token_too_long,
                CustomSmsParserRule.MAX_CURRENCY_TOKEN_LENGTH,
            )
        CustomSmsParserRuleValidationError.INVALID_AMOUNT_TOKEN_INDEX ->
            resources.getString(
                R.string.custom_sms_rule_error_invalid_amount_index,
                CustomSmsParserRule.MAX_AMOUNT_TOKEN_INDEX + 1,
            )
    }

@Composable
fun formatCustomSmsRuleValidationError(error: CustomSmsParserRuleValidationError): String =
    when (error) {
        CustomSmsParserRuleValidationError.EMPTY_SENDER_PATTERN ->
            stringResource(R.string.custom_sms_rule_error_empty_sender)
        CustomSmsParserRuleValidationError.SENDER_PATTERN_TOO_LONG ->
            stringResource(
                R.string.custom_sms_rule_error_sender_too_long,
                CustomSmsParserRule.MAX_SENDER_PATTERN_LENGTH,
            )
        CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS ->
            stringResource(R.string.custom_sms_rule_error_invalid_sender_control_chars)
        CustomSmsParserRuleValidationError.WILDCARD_ONLY_PATTERN ->
            stringResource(R.string.custom_sms_rule_error_wildcard_only)
        CustomSmsParserRuleValidationError.NO_DIRECTION_KEYWORDS ->
            stringResource(R.string.custom_sms_rule_error_no_direction_keywords)
        CustomSmsParserRuleValidationError.TOO_MANY_KEYWORDS ->
            stringResource(
                R.string.custom_sms_rule_error_too_many_keywords,
                CustomSmsParserRule.MAX_KEYWORDS_PER_DIRECTION,
            )
        CustomSmsParserRuleValidationError.KEYWORD_TOO_LONG ->
            stringResource(
                R.string.custom_sms_rule_error_keyword_too_long,
                CustomSmsParserRule.MAX_KEYWORD_LENGTH,
            )
        CustomSmsParserRuleValidationError.TOO_MANY_CURRENCY_TOKENS ->
            stringResource(
                R.string.custom_sms_rule_error_too_many_currency_tokens,
                CustomSmsParserRule.MAX_CURRENCY_TOKENS,
            )
        CustomSmsParserRuleValidationError.CURRENCY_TOKEN_TOO_LONG ->
            stringResource(
                R.string.custom_sms_rule_error_currency_token_too_long,
                CustomSmsParserRule.MAX_CURRENCY_TOKEN_LENGTH,
            )
        CustomSmsParserRuleValidationError.INVALID_AMOUNT_TOKEN_INDEX ->
            stringResource(
                R.string.custom_sms_rule_error_invalid_amount_index,
                CustomSmsParserRule.MAX_AMOUNT_TOKEN_INDEX + 1,
            )
    }

/**
 * Resolves a human-readable localized label for [TransactionDirection].
 */
fun resolveTransactionDirectionLabel(
    resources: Resources,
    direction: TransactionDirection,
): String =
    when (direction) {
        TransactionDirection.DEBIT -> resources.getString(R.string.custom_sms_rule_direction_debit)
        TransactionDirection.CREDIT -> resources.getString(R.string.custom_sms_rule_direction_credit)
        TransactionDirection.NEUTRAL -> resources.getString(R.string.custom_sms_rule_direction_neutral)
        TransactionDirection.NOTICE -> resources.getString(R.string.custom_sms_rule_direction_notice)
    }

@Composable
fun formatTransactionDirectionLabel(direction: TransactionDirection): String =
    when (direction) {
        TransactionDirection.DEBIT -> stringResource(R.string.custom_sms_rule_direction_debit)
        TransactionDirection.CREDIT -> stringResource(R.string.custom_sms_rule_direction_credit)
        TransactionDirection.NEUTRAL -> stringResource(R.string.custom_sms_rule_direction_neutral)
        TransactionDirection.NOTICE -> stringResource(R.string.custom_sms_rule_direction_notice)
    }

/**
 * Resolves a human-readable localized label for [FinancialTransactionState].
 */
fun resolveTransactionStateLabel(
    resources: Resources,
    state: FinancialTransactionState,
): String =
    when (state) {
        FinancialTransactionState.POSTED_EXPENSE ->
            resources.getString(R.string.custom_sms_rule_state_posted_expense)
        FinancialTransactionState.UPCOMING_MANDATE ->
            resources.getString(R.string.custom_sms_rule_state_upcoming_mandate)
        FinancialTransactionState.MANDATE_REGISTRATION ->
            resources.getString(R.string.custom_sms_rule_state_mandate_registration)
        FinancialTransactionState.CREDIT_CARD_UPI_SPEND ->
            resources.getString(R.string.custom_sms_rule_state_credit_card_upi_spend)
        FinancialTransactionState.INTERNAL_TRANSFER ->
            resources.getString(R.string.custom_sms_rule_state_internal_transfer)
    }

@Composable
fun formatTransactionStateLabel(state: FinancialTransactionState): String =
    when (state) {
        FinancialTransactionState.POSTED_EXPENSE ->
            stringResource(R.string.custom_sms_rule_state_posted_expense)
        FinancialTransactionState.UPCOMING_MANDATE ->
            stringResource(R.string.custom_sms_rule_state_upcoming_mandate)
        FinancialTransactionState.MANDATE_REGISTRATION ->
            stringResource(R.string.custom_sms_rule_state_mandate_registration)
        FinancialTransactionState.CREDIT_CARD_UPI_SPEND ->
            stringResource(R.string.custom_sms_rule_state_credit_card_upi_spend)
        FinancialTransactionState.INTERNAL_TRANSFER ->
            stringResource(R.string.custom_sms_rule_state_internal_transfer)
    }
