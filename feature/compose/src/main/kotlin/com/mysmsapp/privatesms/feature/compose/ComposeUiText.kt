package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode

/**
 * Locale-aware UI text model for `:feature:compose` so ViewModels and validators emit typed
 * string/plurals resources rather than hardcoded English strings.
 */
sealed interface ComposeUiText {
    data class Plain(
        val text: String,
    ) : ComposeUiText

    data class Resource(
        @StringRes val resId: Int,
        val args: List<Any> = emptyList(),
    ) : ComposeUiText

    data class PluralResource(
        @PluralsRes val resId: Int,
        val quantity: Int,
        val args: List<Any> = emptyList(),
    ) : ComposeUiText

    data class Combined(
        val parts: List<ComposeUiText>,
        val separator: String = " ",
    ) : ComposeUiText
}

@Composable
fun ComposeUiText.asString(): String =
    when (this) {
        is ComposeUiText.Plain -> text
        is ComposeUiText.Resource -> {
            if (args.isEmpty()) {
                stringResource(resId)
            } else {
                val resolvedArgs = args.map { arg -> if (arg is ComposeUiText) arg.asString() else arg }
                stringResource(resId, *resolvedArgs.toTypedArray())
            }
        }
        is ComposeUiText.PluralResource -> {
            if (args.isEmpty()) {
                pluralStringResource(resId, quantity)
            } else {
                val resolvedArgs = args.map { arg -> if (arg is ComposeUiText) arg.asString() else arg }
                pluralStringResource(resId, quantity, *resolvedArgs.toTypedArray())
            }
        }
        is ComposeUiText.Combined -> parts.map { it.asString() }.distinct().joinToString(separator)
    }

fun ComposeUiText.resolve(context: Context): String =
    when (this) {
        is ComposeUiText.Plain -> text
        is ComposeUiText.Resource -> {
            if (args.isEmpty()) {
                context.getString(resId)
            } else {
                val resolvedArgs = args.map { arg -> if (arg is ComposeUiText) arg.resolve(context) else arg }
                context.getString(resId, *resolvedArgs.toTypedArray())
            }
        }
        is ComposeUiText.PluralResource -> {
            if (args.isEmpty()) {
                context.resources.getQuantityString(resId, quantity)
            } else {
                val resolvedArgs = args.map { arg -> if (arg is ComposeUiText) arg.resolve(context) else arg }
                context.resources.getQuantityString(resId, quantity, *resolvedArgs.toTypedArray())
            }
        }
        is ComposeUiText.Combined -> parts.map { it.resolve(context) }.distinct().joinToString(separator)
    }

internal object ComposeMmsErrorMapper {
    fun toUiText(code: MmsErrorCode): ComposeUiText =
        ComposeUiText.Resource(
            when (code) {
                MmsErrorCode.DEFAULT_SMS_ROLE_REQUIRED -> R.string.compose_role_required_send_error
                MmsErrorCode.PAYLOAD_TOO_LARGE -> R.string.compose_mms_error_too_large
                MmsErrorCode.RECIPIENT_LIMIT_EXCEEDED -> R.string.compose_mms_error_too_many_recipients
                MmsErrorCode.GROUP_MMS_UNSUPPORTED -> R.string.compose_mms_error_group_unsupported
                MmsErrorCode.NO_CELLULAR_DATA_ON_SIM,
                MmsErrorCode.MOBILE_DATA_DISABLED,
                -> R.string.compose_mms_error_mobile_data_needed
                MmsErrorCode.INVALID_OR_MISSING_APN -> R.string.compose_mms_error_settings_incomplete
                MmsErrorCode.UNABLE_TO_CONNECT_MMSC,
                MmsErrorCode.MMSC_HTTP_ERROR,
                -> R.string.compose_mms_error_connection_failed
                MmsErrorCode.SIM_SUBSCRIPTION_INACTIVE -> R.string.compose_mms_error_sim_unavailable
                MmsErrorCode.MMS_DISABLED_BY_CARRIER,
                MmsErrorCode.SERVICE_DENIED_BY_CARRIER,
                -> R.string.compose_mms_error_service_unavailable
                MmsErrorCode.TRANSIENT_IO_OR_RETRY -> R.string.compose_mms_error_temporary_retry
                MmsErrorCode.CORRUPT_PDU_PAYLOAD -> R.string.compose_mms_error_invalid_content
                MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND -> R.string.compose_mms_error_not_available
                MmsErrorCode.UNSPECIFIED_FAILURE -> R.string.compose_mms_error_generic
            },
        )
}
