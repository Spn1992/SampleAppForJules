package com.mysmsapp.privatesms.feature.inbox

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.VoiceTypingSupport
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyTemplateStrip
import com.mysmsapp.privatesms.core.designsystem.component.SignaturePreviewRow

@Composable
internal fun ConversationQuickReplyToggleButton(
    visible: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    if (!visible) return
    val colors = MaterialTheme.colorScheme
    IconButton(
        onClick = onClick,
        modifier =
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("conversation_quick_reply_toggle_button"),
    ) {
        Icon(
            imageVector = Icons.Outlined.Bolt,
            contentDescription = stringResource(R.string.inbox_templates_toggle_cd),
            tint = if (expanded) colors.primary else colors.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ConversationReplyExtrasSection(
    activeSignature: String?,
    onDisableSignatureClick: (() -> Unit)?,
    showQuickReplyStrip: Boolean,
    quickReplyTemplates: List<String>,
    onSelectTemplate: (String) -> Unit,
) {
    if (activeSignature != null) {
        SignaturePreviewRow(
            previewText = stringResource(R.string.inbox_signature_preview_format, activeSignature),
            disableActionLabel = stringResource(R.string.inbox_signature_hide_cta),
            previewTestTag = "conversation_signature_preview",
            disableButtonTestTag = "conversation_signature_hide_button",
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            onDisableSignatureClick = onDisableSignatureClick,
        )
    }
    if (showQuickReplyStrip && quickReplyTemplates.isNotEmpty()) {
        QuickReplyTemplateStrip(
            templates = quickReplyTemplates,
            onSelectTemplate = onSelectTemplate,
            stripTestTag = "conversation_quick_reply_strip",
            chipTestTag = { index -> "conversation_quick_reply_chip_$index" },
        )
    }
}

@Composable
internal fun rememberReplyBarVoiceTypingClick(
    draft: String,
    updateLocalDraft: (String) -> Unit,
    onDraftChanged: (String) -> Unit,
    onVoiceTypingClick: (() -> Unit)?,
    onVoiceTypingResult: ((String) -> Unit)?,
    onVoiceTypingUnavailable: (String) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val voiceTypingPrompt = stringResource(R.string.inbox_voice_typing_prompt)
    val voiceTypingUnavailableHint = stringResource(R.string.inbox_voice_typing_unavailable_hint)
    val latestDraft by rememberUpdatedState(draft)
    val latestOnVoiceTypingResult by rememberUpdatedState(onVoiceTypingResult)
    val latestOnDraftChanged by rememberUpdatedState(onDraftChanged)
    val latestUpdateLocalDraft by rememberUpdatedState(updateLocalDraft)
    val voiceTypingLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            VoiceTypingSupport.extractSpokenText(result.resultCode, result.data)?.let { spoken ->
                val resultCallback = latestOnVoiceTypingResult
                if (resultCallback != null) {
                    resultCallback(spoken)
                } else {
                    val next = VoiceTypingSupport.appendSpokenText(latestDraft, spoken)
                    latestUpdateLocalDraft(next)
                    latestOnDraftChanged(next)
                }
            }
        }
    return {
        if (onVoiceTypingClick != null) {
            onVoiceTypingClick()
        } else {
            VoiceTypingSupport.launchVoiceTyping(
                context = context,
                prompt = voiceTypingPrompt,
                launchIntent = { speechIntent -> voiceTypingLauncher.launch(speechIntent) },
                onUnavailable = { onVoiceTypingUnavailable(voiceTypingUnavailableHint) },
            )
        }
    }
}
