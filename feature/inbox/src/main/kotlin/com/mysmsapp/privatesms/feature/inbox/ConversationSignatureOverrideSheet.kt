package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.UnsavedChangesDiscardDialog
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Suppress("LongParameterList")
internal class ConversationSignatureOverrideController(
    val showSheet: Boolean,
    val effectiveOverride: ConversationSignatureOverride,
    val isSignatureHiddenForSession: Boolean,
    val effectiveActiveSignature: String?,
    val resolvedDefaultSignature: String?,
    val isVaultOwnedThread: Boolean,
    val openSheet: () -> Unit,
    val dismissSheet: () -> Unit,
    val selectOverride: (ConversationSignatureOverride) -> Unit,
)

private fun conversationSignatureOverrideSaver(isVaultOwnedThread: Boolean): Saver<ConversationSignatureOverride?, Any> =
    listSaver(
        save = { override ->
            when (override) {
                null -> emptyList()
                ConversationSignatureOverride.Inherit -> listOf("INHERIT")
                ConversationSignatureOverride.Disabled -> listOf("DISABLED")
                is ConversationSignatureOverride.Custom ->
                    if (isVaultOwnedThread) {
                        emptyList()
                    } else {
                        listOf("CUSTOM", override.text)
                    }
            }
        },
        restore = { saved ->
            when (saved.firstOrNull()) {
                "INHERIT" -> ConversationSignatureOverride.Inherit
                "DISABLED" -> ConversationSignatureOverride.Disabled
                "CUSTOM" ->
                    if (isVaultOwnedThread) {
                        null
                    } else {
                        saved.getOrNull(1)?.let { ConversationSignatureOverride.Custom(it) }
                    }
                else -> null
            }
        },
    )

@Composable
internal fun rememberConversationSignatureOverrideController(
    state: ConversationMoveUiState,
    reportActionFeedback: (String) -> Unit,
): ConversationSignatureOverrideController {
    val resources = LocalResources.current
    val threadKey = state.threadHeader.rawSender
    var showSheet by rememberSaveable(threadKey) { mutableStateOf(false) }
    var localOverride by rememberSaveable(
        threadKey,
        state.isVaultOwnedThread,
        stateSaver = conversationSignatureOverrideSaver(state.isVaultOwnedThread),
    ) {
        mutableStateOf<ConversationSignatureOverride?>(null)
    }
    var localHiddenForSession by rememberSaveable(threadKey, state.isSignatureHiddenForSession) {
        mutableStateOf<Boolean?>(null)
    }
    val bridgeHandler = state.actionBridge?.onSelectConversationSignatureOverride
    val effectiveOverride =
        if (bridgeHandler != null) {
            state.conversationSignatureOverride
        } else {
            localOverride ?: state.conversationSignatureOverride
        }
    val isSignatureHiddenForSession =
        if (bridgeHandler != null) {
            state.isSignatureHiddenForSession
        } else {
            localHiddenForSession ?: state.isSignatureHiddenForSession
        }
    val effectiveActiveSignature =
        SmsSignatureResolver.resolveActiveSignature(
            isSignatureEnabled = state.isSignatureEnabled,
            globalSignature = state.globalSignature,
            perSimSignatures = state.perSimSignatures,
            selectedSubscriptionId = state.selectedSubscriptionId,
            conversationOverride = effectiveOverride,
            isSignatureHiddenForSession = isSignatureHiddenForSession,
        )
    val resolvedDefaultSignature =
        SmsSignatureResolver.resolveActiveSignature(
            isSignatureEnabled = state.isSignatureEnabled,
            globalSignature = state.globalSignature,
            perSimSignatures = state.perSimSignatures,
            selectedSubscriptionId = state.selectedSubscriptionId,
            conversationOverride = ConversationSignatureOverride.Inherit,
            isSignatureHiddenForSession = false,
        )
    return ConversationSignatureOverrideController(
        showSheet = showSheet,
        effectiveOverride = effectiveOverride,
        isSignatureHiddenForSession = isSignatureHiddenForSession,
        effectiveActiveSignature = effectiveActiveSignature,
        resolvedDefaultSignature = resolvedDefaultSignature,
        isVaultOwnedThread = state.isVaultOwnedThread,
        openSheet = { showSheet = true },
        dismissSheet = { showSheet = false },
        selectOverride = { override ->
            val normalized = SmsSignatureResolver.normalizeConversationOverride(override)
            if (bridgeHandler != null) {
                bridgeHandler(normalized)
            } else {
                localOverride = normalized
                if (normalized is ConversationSignatureOverride.Inherit ||
                    normalized is ConversationSignatureOverride.Custom
                ) {
                    localHiddenForSession = false
                }
                val feedbackRes =
                    when (normalized) {
                        ConversationSignatureOverride.Inherit -> R.string.inbox_feedback_signature_inherit
                        ConversationSignatureOverride.Disabled -> R.string.inbox_feedback_signature_disabled
                        is ConversationSignatureOverride.Custom -> R.string.inbox_feedback_signature_custom
                    }
                reportActionFeedback(resources.getString(feedbackRes))
            }
        },
    )
}

@Composable
internal fun ConversationSignatureOverrideSheetHost(controller: ConversationSignatureOverrideController) {
    if (controller.showSheet) {
        ConversationSignatureOverrideSheet(
            selectedOverride = controller.effectiveOverride,
            resolvedDefaultSignature = controller.resolvedDefaultSignature,
            onSelectOverride = controller.selectOverride,
            onDismiss = controller.dismissSheet,
            isVaultOwnedThread = controller.isVaultOwnedThread,
        )
    }
}

private enum class SignatureOverrideChoice {
    INHERIT,
    DISABLED,
    CUSTOM,
}

private enum class PendingSignatureDiscardAction {
    DISMISS,
    SELECT_INHERIT,
    SELECT_DISABLED,
}

@Composable
internal fun formatConversationSignatureOverrideLabel(override: ConversationSignatureOverride): String =
    when (override) {
        ConversationSignatureOverride.Inherit -> stringResource(R.string.inbox_signature_override_short_inherit)
        ConversationSignatureOverride.Disabled -> stringResource(R.string.inbox_signature_override_short_disabled)
        is ConversationSignatureOverride.Custom -> stringResource(R.string.inbox_signature_override_short_custom)
    }

@Composable
internal fun ConversationSignatureOverrideSheet(
    selectedOverride: ConversationSignatureOverride,
    resolvedDefaultSignature: String? = null,
    onSelectOverride: (ConversationSignatureOverride) -> Unit,
    onDismiss: () -> Unit,
    isVaultOwnedThread: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val initialCustomText =
        remember(selectedOverride) {
            (selectedOverride as? ConversationSignatureOverride.Custom)?.text.orEmpty()
        }
    val initialChoice =
        remember(selectedOverride) {
            when (selectedOverride) {
                ConversationSignatureOverride.Inherit -> SignatureOverrideChoice.INHERIT
                ConversationSignatureOverride.Disabled -> SignatureOverrideChoice.DISABLED
                is ConversationSignatureOverride.Custom -> SignatureOverrideChoice.CUSTOM
            }
        }
    var selectedChoice by rememberSaveable(
        selectedOverride,
        stateSaver = enumNameSaver(SignatureOverrideChoice.entries, initialChoice),
    ) {
        mutableStateOf(initialChoice)
    }
    var customText by rememberSaveable(
        selectedOverride,
        isVaultOwnedThread,
        stateSaver =
            vaultRedactedStringSaver(
                isVaultOwnedThread = isVaultOwnedThread,
                fallback = initialCustomText,
            ),
    ) {
        mutableStateOf(initialCustomText)
    }
    var showBlankError by rememberSaveable(selectedOverride) { mutableStateOf(false) }
    var pendingDiscardAction by rememberSaveable(
        selectedOverride,
        stateSaver = nullableEnumNameSaver(PendingSignatureDiscardAction.entries),
    ) {
        mutableStateOf<PendingSignatureDiscardAction?>(null)
    }
    val hasUnsavedCustomText =
        selectedChoice == SignatureOverrideChoice.CUSTOM &&
            customText.trim() != initialCustomText.trim()
    val applyImmediateSelection: (SignatureOverrideChoice, ConversationSignatureOverride) -> Unit = { choice, override ->
        selectedChoice = choice
        showBlankError = false
        onSelectOverride(override)
        onDismiss()
    }
    val requestGuardedAction: (PendingSignatureDiscardAction, () -> Unit) -> Unit = { action, proceed ->
        if (hasUnsavedCustomText) {
            pendingDiscardAction = action
        } else {
            proceed()
        }
    }
    val requestDismiss: () -> Unit = {
        requestGuardedAction(PendingSignatureDiscardAction.DISMISS, onDismiss)
    }
    val inheritSubtitle = formatInheritDefaultSubtitle(resolvedDefaultSignature)

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        confirmDismiss = {
            if (hasUnsavedCustomText) {
                pendingDiscardAction = PendingSignatureDiscardAction.DISMISS
                false
            } else {
                true
            }
        },
        testTag = "conversation_signature_sheet",
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.inbox_signature_override_sheet_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.inbox_signature_override_sheet_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = extended.subtleText,
                )
            }
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
            ) {
                SignatureOverrideOptionRow(
                    title = stringResource(R.string.inbox_signature_override_option_inherit),
                    subtitle = inheritSubtitle,
                    selected = selectedChoice == SignatureOverrideChoice.INHERIT,
                    testTag = "signature_override_option_inherit",
                    onClick = {
                        requestGuardedAction(PendingSignatureDiscardAction.SELECT_INHERIT) {
                            applyImmediateSelection(
                                SignatureOverrideChoice.INHERIT,
                                ConversationSignatureOverride.Inherit,
                            )
                        }
                    },
                )
                SignatureOverrideOptionRow(
                    title = stringResource(R.string.inbox_signature_override_option_disabled),
                    subtitle = stringResource(R.string.inbox_signature_override_option_disabled_subtitle),
                    selected = selectedChoice == SignatureOverrideChoice.DISABLED,
                    testTag = "signature_override_option_disabled",
                    onClick = {
                        requestGuardedAction(PendingSignatureDiscardAction.SELECT_DISABLED) {
                            applyImmediateSelection(
                                SignatureOverrideChoice.DISABLED,
                                ConversationSignatureOverride.Disabled,
                            )
                        }
                    },
                )
                SignatureOverrideOptionRow(
                    title = stringResource(R.string.inbox_signature_override_option_custom),
                    subtitle = stringResource(R.string.inbox_signature_override_option_custom_subtitle),
                    selected = selectedChoice == SignatureOverrideChoice.CUSTOM,
                    testTag = "signature_override_option_custom",
                    onClick = {
                        selectedChoice = SignatureOverrideChoice.CUSTOM
                        showBlankError = false
                    },
                )
            }
            if (selectedChoice == SignatureOverrideChoice.CUSTOM) {
                ConversationSignatureCustomEditor(
                    customText = customText,
                    showBlankError = showBlankError,
                    onCustomTextChanged = { next ->
                        customText = next
                        if (showBlankError && next.isNotBlank()) {
                            showBlankError = false
                        }
                    },
                    onCancel = requestDismiss,
                    onSave = {
                        val cleaned = customText.trim()
                        if (cleaned.isEmpty()) {
                            showBlankError = true
                        } else {
                            onSelectOverride(ConversationSignatureOverride.Custom(cleaned))
                            onDismiss()
                        }
                    },
                )
            }
        }
    }

    SignatureOverrideDiscardDialogHost(
        pendingDiscardAction = pendingDiscardAction,
        hasUnsavedCustomText = hasUnsavedCustomText,
        onClearPendingAction = { pendingDiscardAction = null },
        onDismissSheet = onDismiss,
        onApplySelection = applyImmediateSelection,
    )
}

@Composable
private fun formatInheritDefaultSubtitle(resolvedDefaultSignature: String?): String =
    resolvedDefaultSignature
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { resolved ->
            stringResource(R.string.inbox_signature_override_option_inherit_preview, resolved)
        } ?: stringResource(R.string.inbox_signature_override_option_inherit_none)

@Composable
private fun SignatureOverrideDiscardDialogHost(
    pendingDiscardAction: PendingSignatureDiscardAction?,
    hasUnsavedCustomText: Boolean,
    onClearPendingAction: () -> Unit,
    onDismissSheet: () -> Unit,
    onApplySelection: (SignatureOverrideChoice, ConversationSignatureOverride) -> Unit,
) {
    if (pendingDiscardAction == null || !hasUnsavedCustomText) return
    UnsavedChangesDiscardDialog(
        onConfirmDiscard = {
            onClearPendingAction()
            when (pendingDiscardAction) {
                PendingSignatureDiscardAction.DISMISS -> onDismissSheet()
                PendingSignatureDiscardAction.SELECT_INHERIT ->
                    onApplySelection(
                        SignatureOverrideChoice.INHERIT,
                        ConversationSignatureOverride.Inherit,
                    )
                PendingSignatureDiscardAction.SELECT_DISABLED ->
                    onApplySelection(
                        SignatureOverrideChoice.DISABLED,
                        ConversationSignatureOverride.Disabled,
                    )
            }
        },
        onKeepEditing = onClearPendingAction,
    )
}

@Composable
private fun SignatureOverrideOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val spokenDescription = "$title. $subtitle"
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).semantics(mergeDescendants = true) {
                    contentDescription = spokenDescription
                }.padding(horizontal = 20.dp, vertical = 10.dp)
                .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = extended.subtleText,
            )
        }
    }
}

@Composable
private fun ConversationSignatureCustomEditor(
    customText: String,
    showBlankError: Boolean,
    onCustomTextChanged: (String) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    val blankError =
        if (showBlankError) {
            stringResource(R.string.inbox_signature_override_custom_blank_error)
        } else {
            null
        }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PrivateSmsLabeledTextField(
            value = customText,
            onValueChange = onCustomTextChanged,
            label = stringResource(R.string.inbox_signature_override_custom_label),
            placeholder = stringResource(R.string.inbox_signature_override_custom_placeholder),
            errorMessage = blankError,
            errorTestTag = "signature_override_custom_error",
            singleLine = false,
            maxLines = 3,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("signature_override_custom_input"),
        )
        AdaptiveActionRow {
            TextButton(
                onClick = onCancel,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("signature_override_cancel_button"),
            ) {
                Text(text = stringResource(R.string.inbox_auto_delete_cancel_cta))
            }
            Button(
                onClick = onSave,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("signature_override_save_button"),
            ) {
                Text(text = stringResource(R.string.inbox_signature_override_save_cta))
            }
        }
    }
}
