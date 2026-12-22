package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.VoiceTypingSupport
import com.mysmsapp.privatesms.core.designsystem.component.AttachmentPickerMenu
import com.mysmsapp.privatesms.core.designsystem.component.AttachmentPickerMenuTestTags
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyTemplateStrip
import com.mysmsapp.privatesms.core.designsystem.component.SignaturePreviewRow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
                .semantics { toggleableState = ToggleableState(expanded) }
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
    contextualSmartReplies: List<String> = emptyList(),
    onSelectSmartReply: ((String) -> Unit)? = null,
    quotedReplyTarget: QuotedReplyTarget? = null,
    onDismissQuotedReply: (() -> Unit)? = null,
) {
    if (quotedReplyTarget != null && onDismissQuotedReply != null) {
        QuotedReplyPreviewBanner(
            target = quotedReplyTarget,
            onDismiss = onDismissQuotedReply,
        )
    }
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
    if (contextualSmartReplies.isNotEmpty() && onSelectSmartReply != null) {
        val smartRepliesCd = stringResource(R.string.inbox_smart_replies_cd)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .semantics { contentDescription = smartRepliesCd }
                    .testTag("conversation_smart_reply_strip"),
        ) {
            itemsIndexed(
                items = contextualSmartReplies.take(MAX_CONTEXTUAL_SMART_REPLIES),
                key = { index, reply -> "$index:$reply" },
            ) { index, reply ->
                SuggestionChip(
                    onClick = { onSelectSmartReply(reply) },
                    label = { Text(reply) },
                    border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("conversation_smart_reply_chip_$index"),
                )
            }
        }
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

private val ConversationAttachMenuTestTags =
    AttachmentPickerMenuTestTags(
        media = "conversation_attach_menu_media",
        contact = "conversation_attach_menu_contact",
        files = "conversation_attach_menu_files",
    )

@Composable
internal fun ConversationAttachPickerMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    onFallbackAttachClick: () -> Unit,
    onAttachVisualMediaClick: (() -> Unit)?,
    onAttachContactClick: (() -> Unit)?,
    onAttachDocumentClick: (() -> Unit)?,
) {
    AttachmentPickerMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        onFallbackAttachClick = onFallbackAttachClick,
        onAttachVisualMediaClick = onAttachVisualMediaClick,
        onAttachContactClick = onAttachContactClick,
        onAttachDocumentClick = onAttachDocumentClick,
        testTags = ConversationAttachMenuTestTags,
    )
}

internal suspend fun resolveInboxContactVCardUri(
    context: Context,
    contactUri: Uri,
): Uri? =
    withContext(Dispatchers.IO) {
        val lookupKey =
            runCatching {
                context.contentResolver
                    .query(
                        contactUri,
                        arrayOf(ContactsContract.Contacts.LOOKUP_KEY),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() }
                        } else {
                            null
                        }
                    }
            }.getOrNull() ?: return@withContext null
        Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_VCARD_URI, Uri.encode(lookupKey))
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
