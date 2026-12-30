package com.mysmsapp.privatesms.core.designsystem.component

import android.content.res.Resources
import androidx.compose.runtime.Composable
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError

/**
 * Target form field associated with a [CustomSmsParserRuleValidationError] so failing
 * [PrivateSmsLabeledTextField] inputs receive `errorMessage`, `isError`, and
 * `semantics { error(...) }` directly (WCAG 2.2 SC 3.3.1 & SC 4.1.2).
 */
enum class SmsParserRuleValidationField {
    SENDER,
    KEYWORDS,
    CURRENCY_TOKENS,
    AMOUNT_INDEX,
}

/**
 * Resolved localized validation message paired with its target [SmsParserRuleValidationField].
 */
data class SmsParserRuleValidationMapping(
    val error: CustomSmsParserRuleValidationError,
    val field: SmsParserRuleValidationField,
    val message: String,
)

/**
 * Maps every [CustomSmsParserRuleValidationError] exhaustively to its target field key and
 * localized message (delegating copy resolution to [resolveCustomSmsRuleValidationError]).
 */
object SmsParserRuleValidationMapper {
    fun targetField(error: CustomSmsParserRuleValidationError): SmsParserRuleValidationField =
        when (error) {
            CustomSmsParserRuleValidationError.EMPTY_SENDER_PATTERN,
            CustomSmsParserRuleValidationError.SENDER_PATTERN_TOO_LONG,
            CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS,
            CustomSmsParserRuleValidationError.WILDCARD_ONLY_PATTERN,
            -> SmsParserRuleValidationField.SENDER

            CustomSmsParserRuleValidationError.NO_DIRECTION_KEYWORDS,
            CustomSmsParserRuleValidationError.TOO_MANY_KEYWORDS,
            CustomSmsParserRuleValidationError.KEYWORD_TOO_LONG,
            -> SmsParserRuleValidationField.KEYWORDS

            CustomSmsParserRuleValidationError.TOO_MANY_CURRENCY_TOKENS,
            CustomSmsParserRuleValidationError.CURRENCY_TOKEN_TOO_LONG,
            -> SmsParserRuleValidationField.CURRENCY_TOKENS

            CustomSmsParserRuleValidationError.INVALID_AMOUNT_TOKEN_INDEX,
            -> SmsParserRuleValidationField.AMOUNT_INDEX
        }

    fun map(
        resources: Resources,
        error: CustomSmsParserRuleValidationError,
    ): SmsParserRuleValidationMapping =
        SmsParserRuleValidationMapping(
            error = error,
            field = targetField(error),
            message = resolveCustomSmsRuleValidationError(resources, error),
        )
}

/**
 * Composable helper mapping an optional [CustomSmsParserRuleValidationError] to its localized
 * message and target [SmsParserRuleValidationField].
 */
@Composable
fun mapSmsParserRuleValidationError(error: CustomSmsParserRuleValidationError?): SmsParserRuleValidationMapping? =
    error?.let {
        SmsParserRuleValidationMapping(
            error = it,
            field = SmsParserRuleValidationMapper.targetField(it),
            message = formatCustomSmsRuleValidationError(it),
        )
    }
