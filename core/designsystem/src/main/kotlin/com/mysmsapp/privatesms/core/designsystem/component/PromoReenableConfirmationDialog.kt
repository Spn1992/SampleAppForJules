package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.model.PromoOptOutMode

object PromoReenableDialogTestTags {
    const val DIALOG = "promo_reenable_confirm_dialog"
    const val BODY = "promo_reenable_confirm_body"
    const val CONFIRM_BUTTON = "promo_reenable_confirm_btn"
    const val CANCEL_BUTTON = "promo_reenable_cancel_btn"
}

/**
 * Shared confirmation dialog for re-enabling promotional alerts for an opted-out sender.
 *
 * - When [mode] is [PromoOptOutMode.STOP_SMS_SENT], explains that re-enabling alerts removes only
 *   the local mute and does not revoke the carrier STOP SMS already sent.
 * - When [mode] is [PromoOptOutMode.LOCAL_PROMO_MUTE], confirms restoring local promotional
 *   notifications for the sender.
 * - Inherits `FLAG_SECURE` from the host window via [MySmsModalDialog] and enforces >=48dp touch
 *   targets on all actions.
 */
@Suppress("LongParameterList")
@Composable
fun PromoReenableConfirmationDialog(
    senderAddress: String,
    mode: PromoOptOutMode,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    isBusy: Boolean = false,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
) {
    val colors = MaterialTheme.colorScheme
    val displaySender = senderAddress.trim().takeIf { it.isNotEmpty() }
    val bodyText =
        when {
            displaySender != null && mode == PromoOptOutMode.STOP_SMS_SENT ->
                stringResource(R.string.promo_reenable_dialog_body_stop_sent, displaySender)
            mode == PromoOptOutMode.STOP_SMS_SENT ->
                stringResource(R.string.promo_reenable_dialog_body_stop_sent_generic)
            displaySender != null ->
                stringResource(R.string.promo_reenable_dialog_body_local_mute, displaySender)
            else ->
                stringResource(R.string.promo_reenable_dialog_body_local_mute_generic)
        }

    MySmsModalDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        allowDismiss = !isBusy,
        testTag = PromoReenableDialogTestTags.DIALOG,
        securePolicy = securePolicy,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.promo_reenable_dialog_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )
            Text(
                text = bodyText,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.testTag(PromoReenableDialogTestTags.BODY),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !isBusy,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PromoReenableDialogTestTags.CANCEL_BUTTON),
                ) {
                    Text(text = stringResource(R.string.promo_reenable_dialog_cancel_cta))
                }
                Button(
                    onClick = onConfirm,
                    enabled = !isBusy,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PromoReenableDialogTestTags.CONFIRM_BUTTON),
                ) {
                    Text(text = stringResource(R.string.promo_reenable_dialog_confirm_cta))
                }
            }
        }
    }
}
