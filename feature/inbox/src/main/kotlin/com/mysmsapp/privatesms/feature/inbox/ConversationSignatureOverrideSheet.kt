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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

internal class ConversationSignatureOverrideController(
    val showSheet: Boolean,
    val effectiveOverride: ConversationSignatureOverride,
    val effectiveActiveSignature: String?,
    val openSheet: () -> Unit,
    val dismissSheet: () -> Unit,
    val selectOverride: (ConversationSignatureOverride) -> Unit,
)

@Composable
internal fun rememberConversationSignatureOverrideController(
    state: ConversationMoveUiState,
    reportActionFeedback: (String) -> Unit,
): ConversationSignatureOverrideController {
    val resources = LocalResources.current
    val threadKey = state.threadHeader.rawSender
    var showSheet by remember(threadKey) { mutableStateOf(false) }
    var localOverride by remember(threadKey) { mutableStateOf<ConversationSignatureOverride?>(null) }
    val bridgeHandler = state.actionBridge?.onSelectConversationSignatureOverride
    val effectiveOverride =
        if (bridgeHandler != null) {
            state.conversationSignatureOverride
        } else {
            localOverride ?: state.conversationSignatureOverride
        }
    val effectiveActiveSignature =
        SmsSignatureResolver.resolveActiveSignature(
            isSignatureEnabled = state.isSignatureEnabled,
            globalSignature = state.globalSignature,
            perSimSignatures = state.perSimSignatures,
            selectedSubscriptionId = state.selectedSubscriptionId,
            conversationOverride = effectiveOverride,
        )
    return ConversationSignatureOverrideController(
        showSheet = showSheet,
        effectiveOverride = effectiveOverride,
        effectiveActiveSignature = effectiveActiveSignature,
        openSheet = { showSheet = true },
        dismissSheet = { showSheet = false },
        selectOverride = { override ->
            val normalized = SmsSignatureResolver.normalizeConversationOverride(override)
            if (bridgeHandler != null) {
                bridgeHandler(normalized)
            } else {
                localOverride = normalized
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
            onSelectOverride = controller.selectOverride,
            onDismiss = controller.dismissSheet,
        )
    }
}

private enum class SignatureOverrideChoice {
    INHERIT,
    DISABLED,
    CUSTOM,
}

@Composable
internal fun formatConversationSignatureOverrideLabel(override: ConversationSignatureOverride): String =
    when (override) {
        ConversationSignatureOverride.Inherit -> stringResource(R.string.inbox_signature_override_short_inherit)
        ConversationSignatureOverride.Disabled -> stringResource(R.string.inbox_signature_override_short_disabled)
        is ConversationSignatureOverride.Custom -> stringResource(R.string.inbox_signature_override_short_custom)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConversationSignatureOverrideSheet(
    selectedOverride: ConversationSignatureOverride,
    onSelectOverride: (ConversationSignatureOverride) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    var selectedChoice by remember(selectedOverride) {
        mutableStateOf(
            when (selectedOverride) {
                ConversationSignatureOverride.Inherit -> SignatureOverrideChoice.INHERIT
                ConversationSignatureOverride.Disabled -> SignatureOverrideChoice.DISABLED
                is ConversationSignatureOverride.Custom -> SignatureOverrideChoice.CUSTOM
            },
        )
    }
    var customText by remember(selectedOverride) {
        mutableStateOf((selectedOverride as? ConversationSignatureOverride.Custom)?.text.orEmpty())
    }
    var showBlankError by remember(selectedOverride) { mutableStateOf(false) }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "conversation_signature_sheet",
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
                    subtitle = stringResource(R.string.inbox_signature_override_option_inherit_subtitle),
                    selected = selectedChoice == SignatureOverrideChoice.INHERIT,
                    testTag = "signature_override_option_inherit",
                    onClick = {
                        selectedChoice = SignatureOverrideChoice.INHERIT
                        showBlankError = false
                        onSelectOverride(ConversationSignatureOverride.Inherit)
                        onDismiss()
                    },
                )
                SignatureOverrideOptionRow(
                    title = stringResource(R.string.inbox_signature_override_option_disabled),
                    subtitle = stringResource(R.string.inbox_signature_override_option_disabled_subtitle),
                    selected = selectedChoice == SignatureOverrideChoice.DISABLED,
                    testTag = "signature_override_option_disabled",
                    onClick = {
                        selectedChoice = SignatureOverrideChoice.DISABLED
                        showBlankError = false
                        onSelectOverride(ConversationSignatureOverride.Disabled)
                        onDismiss()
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
                    onCancel = onDismiss,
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
