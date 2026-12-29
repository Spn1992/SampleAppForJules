package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Unsubscribe
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.PromoUnsubscribeConfirmationDialog
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import java.util.Locale

internal const val CUSTOM_FOLDER_MAX_LENGTH = 40

private val RESERVED_CUSTOM_FOLDER_NAMES =
    setOf(
        "personal",
        "transactions",
        "promotions",
        "all messages",
        "all",
        "spam",
        "blocked",
        "starred",
        "archived",
        "trash",
        "vault",
        "custom folder",
    )

private val SPAM_OR_QUARANTINED_CATEGORIES =
    setOf(
        "spam",
        "blocked",
        "quarantined",
        "quarantine",
        "junk",
    )

enum class CustomFolderValidationError {
    BLANK,
    TOO_LONG,
    RESERVED_NAME,
}

internal fun validateCustomFolderName(rawInput: String): CustomFolderValidationError? {
    val trimmed = rawInput.trim()
    return when {
        trimmed.isEmpty() -> CustomFolderValidationError.BLANK
        trimmed.length > CUSTOM_FOLDER_MAX_LENGTH -> CustomFolderValidationError.TOO_LONG
        trimmed.lowercase(Locale.ROOT) in RESERVED_CUSTOM_FOLDER_NAMES -> CustomFolderValidationError.RESERVED_NAME
        else -> null
    }
}

internal fun isSpamOrQuarantinedCategory(category: String): Boolean =
    category.trim().lowercase(Locale.ROOT) in SPAM_OR_QUARANTINED_CATEGORIES

private fun isExcludedFromPromoOptOut(
    isSpamThread: Boolean,
    hasPhishingBanner: Boolean,
    isGroupMmsThread: Boolean,
    isVaultOwnedThread: Boolean,
): Boolean = isSpamThread || hasPhishingBanner || isGroupMmsThread || isVaultOwnedThread

@Suppress("LongParameterList", "ReturnCount")
internal fun isPromotionalOptOutEligibleThread(
    threadHeader: TraiHeaderInfo,
    messages: List<EvaluatedSmsMessage>,
    outboundMessageIds: Set<String> = emptySet(),
    isSpamThread: Boolean = false,
    hasPhishingBanner: Boolean = false,
    isGroupMmsThread: Boolean = false,
    isVaultOwnedThread: Boolean = false,
): Boolean {
    if (isExcludedFromPromoOptOut(isSpamThread, hasPhishingBanner, isGroupMmsThread, isVaultOwnedThread)) {
        return false
    }
    if (threadHeader.rawSender.isBlank()) {
        return false
    }
    if (threadHeader.suffix == TraiSuffix.P || threadHeader.senderKind == SenderKind.PROMO_NUMERIC_140) {
        return true
    }
    val inboundMessages =
        if (outboundMessageIds.isEmpty()) {
            messages
        } else {
            messages.filterNot { it.sms.messageId in outboundMessageIds }
        }
    if (inboundMessages.any { PromoOptOutClassifier.containsOptOutCue(it.sms.body) }) {
        return true
    }
    return inboundMessages.isNotEmpty() &&
        inboundMessages.all { it.decision.category == SmsCategory.PROMOTIONS }
}

@Composable
internal fun EmptySpamConfirmationDialog(
    spamCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    InboxConfirmationDialog(
        title = stringResource(R.string.inbox_empty_spam_dialog_title),
        body =
            pluralStringResource(
                R.plurals.inbox_empty_spam_dialog_body,
                spamCount,
                spamCount,
            ),
        confirmLabel = stringResource(R.string.inbox_empty_spam_confirm_cta),
        cancelLabel = stringResource(R.string.inbox_vault_lock_cancel_cta),
        dialogTestTag = "empty_spam_confirmation_dialog",
        cancelTestTag = "empty_spam_cancel_btn",
        confirmTestTag = "empty_spam_confirm_btn",
        isDestructive = true,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@Composable
internal fun SpamCleanupBanner(
    spamCount: Int,
    onRequestEmptySpam: () -> Unit,
    modifier: Modifier = Modifier,
    isBusy: Boolean = false,
) {
    val summaryText =
        pluralStringResource(
            R.plurals.inbox_spam_cleanup_banner,
            spamCount,
            spamCount,
        )
    AccessibleStatusBanner(
        message = summaryText,
        severity = AccessibleStatusBannerSeverity.Warning,
        leadingIcon = Icons.Outlined.DeleteSweep,
        leadingIconContentDescription = null,
        actionsContent = {
            TextButton(
                onClick = onRequestEmptySpam,
                enabled = !isBusy,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("spam_cleanup_empty_btn"),
            ) {
                Text(
                    text = stringResource(R.string.inbox_banner_empty_spam),
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        modifier = modifier.testTag("spam_cleanup_banner"),
    )
}

@Composable
internal fun PromotionalOptOutBanner(
    optOutRecord: PromoOptOutRecord?,
    onRequestUnsubscribe: () -> Unit,
    onUndoOptOut: () -> Unit,
    modifier: Modifier = Modifier,
    isBusy: Boolean = false,
) {
    if (optOutRecord == null) {
        AccessibleStatusBanner(
            message = stringResource(R.string.inbox_promo_opt_out_banner_message),
            severity = AccessibleStatusBannerSeverity.Info,
            leadingIcon = Icons.Outlined.Unsubscribe,
            leadingIconContentDescription = null,
            actionsContent = {
                TextButton(
                    onClick = onRequestUnsubscribe,
                    enabled = !isBusy,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("promo_opt_out_unsubscribe_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_promo_opt_out_banner_cta),
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            modifier = modifier.testTag("promo_opt_out_banner"),
        )
    } else {
        val statusMessage =
            when (optOutRecord.mode) {
                PromoOptOutMode.STOP_SMS_SENT ->
                    stringResource(R.string.inbox_promo_opted_out_stop_sent_message)
                PromoOptOutMode.LOCAL_PROMO_MUTE ->
                    stringResource(R.string.inbox_promo_opted_out_local_mute_message)
            }
        AccessibleStatusBanner(
            message = statusMessage,
            severity = AccessibleStatusBannerSeverity.Info,
            leadingIcon = Icons.Outlined.NotificationsOff,
            leadingIconContentDescription = null,
            actionsContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.testTag("promo_opted_out_badge"),
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_promo_opted_out_badge),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    TextButton(
                        onClick = onUndoOptOut,
                        enabled = !isBusy,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("promo_opt_out_undo_btn"),
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_promo_opt_out_undo_cta),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            },
            modifier = modifier.testTag("promo_opted_out_banner"),
        )
    }
}

internal class PromoOptOutUndoAction(
    val senderAddress: String,
    val mode: PromoOptOutMode?,
    private val action: () -> Unit,
) : () -> Unit {
    override fun invoke() = action()
}

internal object PromoReenableDialogTestTags {
    const val DIALOG = "promo_reenable_confirm_dialog"
    const val BODY = "promo_reenable_confirm_body"
    const val CONFIRM_BUTTON = "promo_reenable_confirm_btn"
    const val CANCEL_BUTTON = "promo_reenable_cancel_btn"
}

@Composable
internal fun PromoReenableConfirmationDialog(
    senderAddress: String?,
    mode: PromoOptOutMode?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
) {
    val colors = MaterialTheme.colorScheme
    val displaySender = senderAddress?.trim()?.takeIf { it.isNotEmpty() }
    val bodyText =
        when {
            displaySender != null && mode == PromoOptOutMode.STOP_SMS_SENT ->
                stringResource(R.string.inbox_promo_reenable_dialog_body_stop_sent, displaySender)
            displaySender != null && mode == PromoOptOutMode.LOCAL_PROMO_MUTE ->
                stringResource(R.string.inbox_promo_reenable_dialog_body_local_mute, displaySender)
            mode == PromoOptOutMode.STOP_SMS_SENT ->
                stringResource(R.string.inbox_promo_reenable_dialog_body_stop_sent_generic)
            else ->
                stringResource(R.string.inbox_promo_reenable_dialog_body_generic)
        }

    MySmsModalDialog(
        onDismissRequest = onDismiss,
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
                title = stringResource(R.string.inbox_promo_reenable_dialog_title),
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
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PromoReenableDialogTestTags.CANCEL_BUTTON),
                ) {
                    Text(text = stringResource(R.string.inbox_vault_lock_cancel_cta))
                }
                Button(
                    onClick = onConfirm,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PromoReenableDialogTestTags.CONFIRM_BUTTON),
                ) {
                    Text(text = stringResource(R.string.inbox_promo_reenable_dialog_confirm_cta))
                }
            }
        }
    }
}

internal data class ConversationPromoOptOutController(
    val showControls: Boolean,
    val effectiveOptOutRecord: PromoOptOutRecord?,
    val requestUnsubscribe: () -> Unit,
    val undoOptOut: () -> Unit,
)

private fun resolveActivePromoSimLabel(state: ConversationMoveUiState): String? =
    state.availableSims
        .firstOrNull { it.subscriptionId == state.selectedSubscriptionId }
        ?.chipLabel
        ?: state.availableSims.firstOrNull { it.isDefaultSms }?.chipLabel
        ?: state.availableSims.firstOrNull()?.chipLabel

@Composable
internal fun rememberConversationPromoOptOutController(
    state: ConversationMoveUiState,
    hasPhishingBanner: Boolean,
    reportActionFeedback: (String) -> Unit,
): ConversationPromoOptOutController {
    var showPromoUnsubscribeDialog by remember(state.threadHeader.rawSender) { mutableStateOf(false) }
    var localPromoOptOutRecord by remember(state.threadHeader.rawSender) {
        mutableStateOf<PromoOptOutRecord?>(null)
    }
    var hasLocalPromoOptOutOverride by remember(state.threadHeader.rawSender) { mutableStateOf(false) }

    val effectivePromoOptOutRecord =
        when {
            state.actionBridge?.onConfirmLocalPromoMute != null -> state.promoOptOutRecord
            hasLocalPromoOptOutOverride -> localPromoOptOutRecord
            else -> state.promoOptOutRecord
        }
    val excludedFromPromoOptOut =
        isExcludedFromPromoOptOut(
            isSpamThread = state.isSpamThread,
            hasPhishingBanner = hasPhishingBanner,
            isGroupMmsThread = state.isGroupMmsThread,
            isVaultOwnedThread = state.isVaultOwnedThread,
        )
    val isPromoOptOutEligible =
        isPromotionalOptOutEligibleThread(
            threadHeader = state.threadHeader,
            messages = state.messages,
            outboundMessageIds = state.outboundMetaByMessageId.keys,
            isSpamThread = state.isSpamThread,
            hasPhishingBanner = hasPhishingBanner,
            isGroupMmsThread = state.isGroupMmsThread,
            isVaultOwnedThread = state.isVaultOwnedThread,
        )
    val showPromoOptOutControls = isPromoOptOutEligible || (effectivePromoOptOutRecord != null && !excludedFromPromoOptOut)
    val promoStopSentFeedbackText = stringResource(R.string.inbox_feedback_promo_stop_sent)
    val promoMutedLocallyFeedbackText = stringResource(R.string.inbox_feedback_promo_muted_locally)
    val promoOptOutUndoneFeedbackText = stringResource(R.string.inbox_feedback_promo_opt_out_undone)
    val activePromoSimLabel = resolveActivePromoSimLabel(state)

    val handleConfirmSendPromoStop: () -> Unit = {
        showPromoUnsubscribeDialog = false
        val bridgeCallback = state.actionBridge?.onConfirmSendPromoStop
        if (bridgeCallback != null) {
            bridgeCallback()
        } else {
            hasLocalPromoOptOutOverride = true
            localPromoOptOutRecord =
                PromoOptOutRecord(
                    normalizedSenderKey = PromoOptOutClassifier.normalizeSenderKey(state.threadHeader.rawSender),
                    rawSender = state.threadHeader.rawSender,
                    mode = PromoOptOutMode.STOP_SMS_SENT,
                    optedOutAtEpochMillis = System.currentTimeMillis(),
                )
            reportActionFeedback(promoStopSentFeedbackText)
        }
    }
    val handleConfirmLocalPromoMute: () -> Unit = {
        showPromoUnsubscribeDialog = false
        val bridgeCallback = state.actionBridge?.onConfirmLocalPromoMute
        if (bridgeCallback != null) {
            bridgeCallback()
        } else {
            hasLocalPromoOptOutOverride = true
            localPromoOptOutRecord =
                PromoOptOutRecord(
                    normalizedSenderKey = PromoOptOutClassifier.normalizeSenderKey(state.threadHeader.rawSender),
                    rawSender = state.threadHeader.rawSender,
                    mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                    optedOutAtEpochMillis = System.currentTimeMillis(),
                )
            reportActionFeedback(promoMutedLocallyFeedbackText)
        }
    }
    val handleUndoPromoOptOut: () -> Unit = {
        val bridgeCallback = state.actionBridge?.onUndoPromoOptOut
        if (bridgeCallback != null) {
            bridgeCallback()
        } else {
            hasLocalPromoOptOutOverride = true
            localPromoOptOutRecord = null
            reportActionFeedback(promoOptOutUndoneFeedbackText)
        }
    }

    if (showPromoUnsubscribeDialog) {
        PromoUnsubscribeConfirmationDialog(
            senderAddress = state.threadHeader.rawSender,
            isSmsRoleHeld = state.isSmsRoleHeld,
            simSlotLabel = activePromoSimLabel,
            isBusy = state.isSendingReply,
            onConfirmSendStop = handleConfirmSendPromoStop,
            onConfirmLocalMute = handleConfirmLocalPromoMute,
            onDismiss = { showPromoUnsubscribeDialog = false },
        )
    }

    return ConversationPromoOptOutController(
        showControls = showPromoOptOutControls,
        effectiveOptOutRecord = effectivePromoOptOutRecord,
        requestUnsubscribe = { showPromoUnsubscribeDialog = true },
        undoOptOut =
            PromoOptOutUndoAction(
                senderAddress = state.threadHeader.rawSender,
                mode = effectivePromoOptOutRecord?.mode,
                action = handleUndoPromoOptOut,
            ),
    )
}
