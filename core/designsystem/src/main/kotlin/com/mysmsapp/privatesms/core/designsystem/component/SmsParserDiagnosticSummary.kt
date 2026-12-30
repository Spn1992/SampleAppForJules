package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.model.ExtractionMatchSource
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import com.mysmsapp.privatesms.core.model.SmsExtractionRejectionReason

/**
 * Returns `true` when [reason] represents a non-overridable safety guard (TRAI `-P` promotional
 * header, phishing flag, or OTP challenge) that custom SMS parser rules cannot bypass.
 */
fun isNonOverridableSmsRejection(reason: SmsExtractionRejectionReason?): Boolean =
    reason == SmsExtractionRejectionReason.TRAI_PROMOTIONAL_SUFFIX ||
        reason == SmsExtractionRejectionReason.PHISHING_FLAGGED ||
        reason == SmsExtractionRejectionReason.OTP_CHALLENGE

/**
 * Resolves a localized, human-readable explanation for an [SmsExtractionRejectionReason].
 */
@Composable
fun formatSmsExtractionRejectionReason(reason: SmsExtractionRejectionReason?): String =
    when (reason) {
        SmsExtractionRejectionReason.TRAI_PROMOTIONAL_SUFFIX ->
            stringResource(R.string.sms_parser_diagnostic_reason_trai_promo)
        SmsExtractionRejectionReason.PHISHING_FLAGGED ->
            stringResource(R.string.sms_parser_diagnostic_reason_phishing)
        SmsExtractionRejectionReason.OTP_CHALLENGE ->
            stringResource(R.string.sms_parser_diagnostic_reason_otp)
        SmsExtractionRejectionReason.PROMOTIONAL_COPY ->
            stringResource(R.string.sms_parser_diagnostic_reason_promo_copy)
        SmsExtractionRejectionReason.FAILED_TRANSACTION_GUARD ->
            stringResource(R.string.sms_parser_diagnostic_reason_failed)
        SmsExtractionRejectionReason.MISSING_CURRENCY_TOKEN ->
            stringResource(R.string.sms_parser_diagnostic_reason_missing_currency)
        SmsExtractionRejectionReason.MISSING_DEBIT_OR_CREDIT_VERB ->
            stringResource(R.string.sms_parser_diagnostic_reason_missing_verb)
        SmsExtractionRejectionReason.MISSING_PRIMARY_AMOUNT ->
            stringResource(R.string.sms_parser_diagnostic_reason_missing_amount)
        SmsExtractionRejectionReason.SCORER_EXCLUDED_PROMO_OR_SPAM ->
            stringResource(R.string.sms_parser_diagnostic_reason_scorer_excluded)
        SmsExtractionRejectionReason.EMPTY_BODY, null ->
            stringResource(R.string.sms_parser_diagnostic_reason_empty)
    }

/**
 * Shared accessible parser diagnostic summary rendering the verdict, parsed transaction details
 * (or rejection reason), and optional non-overridable safety guard note inside a single
 * non-interactive merged [LiveRegionMode.Polite] container (WCAG 2.2 SC 4.1.3 & SC 1.3.1).
 *
 * Masked account numbers stay visually masked (`••••1234`) while exposing a spoken
 * `contentDescription` (`ending in 1234`) so TalkBack never reads literal bullet glyphs.
 * Interactive controls (such as numeric candidate chips or "Create custom rule" buttons) must
 * remain outside this composable.
 */
@Composable
fun SmsParserDiagnosticSummary(
    diagnostic: SmsExtractionDiagnostic,
    modifier: Modifier = Modifier,
    showGuardNote: Boolean = true,
) {
    val txn = diagnostic.transaction
    val verdictText =
        when (diagnostic.matchSource) {
            ExtractionMatchSource.BUILT_IN ->
                stringResource(R.string.sms_parser_diagnostic_verdict_built_in)
            ExtractionMatchSource.CUSTOM_RULE ->
                stringResource(R.string.sms_parser_diagnostic_verdict_custom)
            ExtractionMatchSource.NONE ->
                stringResource(R.string.sms_parser_diagnostic_verdict_rejected)
        }
    val nonOverridable = !diagnostic.isCaptured && isNonOverridableSmsRejection(diagnostic.rejectionReason)

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = verdictText,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color =
                if (txn != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            modifier = Modifier.semantics { contentDescription = verdictText },
        )
        if (txn != null) {
            val formattedAmount = InrCurrencyFormatter.formatAmount(txn.amountPaise, txn.currencyCode)
            val directionLabel = formatTransactionDirectionLabel(txn.direction)
            val stateLabel = formatTransactionStateLabel(txn.state)
            val visualAccountLabel =
                if (txn.last4.isNotBlank()) {
                    "${txn.institution} ••••${txn.last4}"
                } else {
                    txn.institution
                }
            val spokenAccountLabel =
                if (txn.last4.isNotBlank()) {
                    stringResource(
                        R.string.sms_parser_diagnostic_account_spoken_format,
                        txn.institution,
                        txn.last4,
                    )
                } else {
                    txn.institution
                }
            val spokenTransactionSummary = "$directionLabel, $formattedAmount, $spokenAccountLabel"
            Text(
                text = "$directionLabel • $formattedAmount • $visualAccountLabel",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.semantics { contentDescription = spokenTransactionSummary },
            )
            val merchantStateVisual =
                stringResource(
                    R.string.sms_parser_diagnostic_merchant_state_format,
                    txn.merchantDisplayName,
                    stateLabel,
                )
            val merchantStateSpoken =
                stringResource(
                    R.string.sms_parser_diagnostic_merchant_state_spoken_format,
                    txn.merchantDisplayName,
                    stateLabel,
                )
            Text(
                text = merchantStateVisual,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = merchantStateSpoken },
            )
        } else {
            val rejectionReasonText = formatSmsExtractionRejectionReason(diagnostic.rejectionReason)
            Text(
                text = rejectionReasonText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = rejectionReasonText },
            )
            if (showGuardNote && nonOverridable) {
                val guardNoteText = stringResource(R.string.sms_parser_diagnostic_guard_note)
                Text(
                    text = guardNoteText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { contentDescription = guardNoteText },
                )
            }
        }
    }
}
