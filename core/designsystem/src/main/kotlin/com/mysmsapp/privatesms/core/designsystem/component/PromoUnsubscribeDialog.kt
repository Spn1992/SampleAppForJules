package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoSenderReplyCapability

object PromoUnsubscribeDialogTestTags {
    const val DIALOG = "promo_unsubscribe_confirm_dialog"
    const val STOP_PREVIEW = "promo_unsubscribe_stop_preview"
    const val SIM_SLOT_ROW = "promo_unsubscribe_sim_slot"
    const val LIMITATION_BANNER = "promo_unsubscribe_limitation_banner"
    const val CONFIRM_SEND_STOP_BUTTON = "promo_unsubscribe_confirm_send_stop_btn"
    const val CONFIRM_LOCAL_MUTE_BUTTON = "promo_unsubscribe_confirm_local_mute_btn"
    const val CANCEL_BUTTON = "promo_unsubscribe_cancel_btn"
}

/**
 * Explicit confirmation dialog for promotional SMS opt-out.
 *
 * - For reply-capable numeric/short-code senders when the app holds the default SMS role, displays
 *   the exact `"STOP"` message text and active SIM slot before dispatching an outbound SMS.
 * - For one-way alphanumeric senders (such as TRAI `-P` headers) or when the app is not the
 *   default SMS app, explains the limitation and offers one-tap local promotional muting without
 *   attempting an invalid SMS send.
 * - Inherits `FLAG_SECURE` from the host window via [MySmsModalDialog].
 */
@Suppress("LongParameterList", "LongMethod")
@Composable
fun PromoUnsubscribeConfirmationDialog(
    senderAddress: String,
    isSmsRoleHeld: Boolean,
    simSlotLabel: String? = null,
    isBusy: Boolean = false,
    onConfirmSendStop: () -> Unit,
    onConfirmLocalMute: () -> Unit,
    onDismiss: () -> Unit,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val capability = PromoOptOutClassifier.classifySenderReplyCapability(senderAddress)
    val canSendStopSms = capability.canSendStopReply && isSmsRoleHeld
    val resolvedSimLabel =
        simSlotLabel?.trim()?.takeIf { it.isNotEmpty() }
            ?: stringResource(R.string.promo_unsubscribe_default_sim_label)

    MySmsModalDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        testTag = PromoUnsubscribeDialogTestTags.DIALOG,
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
                title = stringResource(R.string.promo_unsubscribe_dialog_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )

            if (canSendStopSms) {
                Text(
                    text = stringResource(R.string.promo_unsubscribe_send_stop_body, senderAddress),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(1.dp, extended.cardBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier =
                                Modifier
                                    .semantics(mergeDescendants = true) {}
                                    .testTag(PromoUnsubscribeDialogTestTags.STOP_PREVIEW),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Sms,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.promo_unsubscribe_sms_preview_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                            Text(
                                text = PromoOptOutClassifier.STOP_SMS_TEXT,
                                style =
                                    MaterialTheme.typography.titleSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                color = colors.onSurface,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier =
                                Modifier
                                    .semantics(mergeDescendants = true) {}
                                    .testTag(PromoUnsubscribeDialogTestTags.SIM_SLOT_ROW),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.SimCard,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.promo_unsubscribe_sim_slot_format, resolvedSimLabel),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.promo_unsubscribe_carrier_and_safety_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = extended.subtleText,
                )
            } else {
                val limitationMessage =
                    when {
                        !isSmsRoleHeld && capability.canSendStopReply ->
                            stringResource(R.string.promo_unsubscribe_not_default_sms_body, senderAddress)
                        capability == PromoSenderReplyCapability.ONE_WAY_ALPHANUMERIC ->
                            stringResource(R.string.promo_unsubscribe_one_way_alphanumeric_body, senderAddress)
                        else ->
                            stringResource(R.string.promo_unsubscribe_non_replyable_body, senderAddress)
                    }

                AccessibleStatusBanner(
                    message = limitationMessage,
                    severity = AccessibleStatusBannerSeverity.Info,
                    leadingIcon = Icons.Outlined.NotificationsOff,
                    leadingIconContentDescription = null,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PromoUnsubscribeDialogTestTags.LIMITATION_BANNER),
                )

                Text(
                    text = stringResource(R.string.promo_unsubscribe_local_mute_safety_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = extended.subtleText,
                )
            }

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
                            .testTag(PromoUnsubscribeDialogTestTags.CANCEL_BUTTON),
                ) {
                    Text(text = stringResource(R.string.destructive_dialog_cancel_default))
                }

                if (canSendStopSms) {
                    OutlinedButton(
                        onClick = onConfirmLocalMute,
                        enabled = !isBusy,
                        border = BorderStroke(1.dp, extended.controlBorder),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PromoUnsubscribeDialogTestTags.CONFIRM_LOCAL_MUTE_BUTTON),
                    ) {
                        Text(text = stringResource(R.string.promo_unsubscribe_mute_locally_instead_cta))
                    }

                    Button(
                        onClick = onConfirmSendStop,
                        enabled = !isBusy,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PromoUnsubscribeDialogTestTags.CONFIRM_SEND_STOP_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Sms,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = stringResource(R.string.promo_unsubscribe_send_stop_cta))
                    }
                } else {
                    Button(
                        onClick = onConfirmLocalMute,
                        enabled = !isBusy,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PromoUnsubscribeDialogTestTags.CONFIRM_LOCAL_MUTE_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.NotificationsOff,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = stringResource(R.string.promo_unsubscribe_mute_locally_cta))
                    }
                }
            }
        }
    }
}
