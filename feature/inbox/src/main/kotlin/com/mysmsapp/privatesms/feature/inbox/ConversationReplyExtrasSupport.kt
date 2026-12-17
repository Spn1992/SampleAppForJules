package com.mysmsapp.privatesms.feature.inbox

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.telephony.SubscriptionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

object InboxSignatureResolver {
    const val KEY_SIGNATURE_ENABLED = "sms_signature_enabled"
    const val KEY_GLOBAL_SIGNATURE = "sms_signature_global"
    const val KEY_SIM_SIGNATURE_PREFIX = "sms_signature_sim_"

    fun simSignatureKey(subscriptionId: Int): String = "$KEY_SIM_SIGNATURE_PREFIX$subscriptionId"

    fun resolveActiveSignature(
        isSignatureEnabled: Boolean,
        globalSignature: String,
        perSimSignatures: Map<Int, String>,
        selectedSubscriptionId: Int,
    ): String? {
        if (!isSignatureEnabled) return null
        val simSpecific =
            if (selectedSubscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                perSimSignatures[selectedSubscriptionId]?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        return simSpecific ?: globalSignature.trim().takeIf { it.isNotEmpty() }
    }

    fun applySignatureToBody(
        body: String,
        activeSignature: String?,
    ): String {
        val cleanSig = activeSignature?.trim().orEmpty()
        if (body.isBlank() || cleanSig.isEmpty()) return body
        val trimmedEnd = body.trimEnd()
        if (trimmedEnd == cleanSig || trimmedEnd.endsWith("\n$cleanSig")) {
            return body
        }
        return "$body\n$cleanSig"
    }
}

object InboxQuickReplyDefaults {
    val DEFAULT_TEMPLATES: List<String> =
        listOf(
            "On my way",
            "Call you back shortly",
            "Running a few minutes late",
            "Sounds good, thanks!",
            "Can't talk right now",
        )

    fun insertTemplate(
        currentDraft: String,
        template: String,
    ): String {
        val cleanTemplate = template.trim()
        if (cleanTemplate.isEmpty()) return currentDraft
        return when {
            currentDraft.isBlank() -> cleanTemplate
            currentDraft.endsWith(" ") || currentDraft.endsWith("\n") -> currentDraft + cleanTemplate
            else -> "$currentDraft $cleanTemplate"
        }
    }
}

object InboxVoiceTypingSupport {
    fun buildRecognizeSpeechIntent(prompt: String): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        }

    fun isRecognizerAvailable(
        context: Context,
        intent: Intent = buildRecognizeSpeechIntent(""),
    ): Boolean =
        runCatching {
            intent.resolveActivity(context.packageManager) != null
        }.getOrDefault(false)

    fun launchVoiceTyping(
        context: Context,
        prompt: String,
        launchIntent: (Intent) -> Unit,
        onUnavailable: () -> Unit,
    ) {
        val speechIntent = buildRecognizeSpeechIntent(prompt)
        if (!isRecognizerAvailable(context, speechIntent)) {
            onUnavailable()
            return
        }
        try {
            launchIntent(speechIntent)
        } catch (_: ActivityNotFoundException) {
            onUnavailable()
        } catch (_: SecurityException) {
            onUnavailable()
        }
    }

    fun extractSpokenText(
        resultCode: Int,
        data: Intent?,
    ): String? {
        if (resultCode != Activity.RESULT_OK || data == null) return null
        return data
            .getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    fun appendSpokenText(
        currentDraft: String,
        spokenText: String,
    ): String = InboxQuickReplyDefaults.insertTemplate(currentDraft, spokenText)
}

@Composable
internal fun ConversationSignaturePreviewRow(
    activeSignature: String,
    onDisableSignatureClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("conversation_signature_preview"),
        shape = RoundedCornerShape(10.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Draw,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.inbox_signature_preview_format, activeSignature),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (onDisableSignatureClick != null) {
                TextButton(
                    onClick = onDisableSignatureClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("conversation_signature_hide_button"),
                ) {
                    Text(stringResource(R.string.inbox_signature_hide_cta))
                }
            }
        }
    }
}

@Composable
internal fun ConversationQuickReplyTemplateStrip(
    templates: List<String>,
    onSelectTemplate: (String) -> Unit,
) {
    if (templates.isEmpty()) return
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .testTag("conversation_quick_reply_strip"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        templates.forEachIndexed { index, template ->
            AssistChip(
                onClick = { onSelectTemplate(template) },
                label = {
                    Text(
                        text = template,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("conversation_quick_reply_chip_$index"),
            )
        }
    }
}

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
        ConversationSignaturePreviewRow(
            activeSignature = activeSignature,
            onDisableSignatureClick = onDisableSignatureClick,
        )
    }
    if (showQuickReplyStrip && quickReplyTemplates.isNotEmpty()) {
        ConversationQuickReplyTemplateStrip(
            templates = quickReplyTemplates,
            onSelectTemplate = onSelectTemplate,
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
            InboxVoiceTypingSupport.extractSpokenText(result.resultCode, result.data)?.let { spoken ->
                val resultCallback = latestOnVoiceTypingResult
                if (resultCallback != null) {
                    resultCallback(spoken)
                } else {
                    val next = InboxVoiceTypingSupport.appendSpokenText(latestDraft, spoken)
                    latestUpdateLocalDraft(next)
                    latestOnDraftChanged(next)
                }
            }
        }
    return {
        if (onVoiceTypingClick != null) {
            onVoiceTypingClick()
        } else {
            InboxVoiceTypingSupport.launchVoiceTyping(
                context = context,
                prompt = voiceTypingPrompt,
                launchIntent = { speechIntent -> voiceTypingLauncher.launch(speechIntent) },
                onUnavailable = { onVoiceTypingUnavailable(voiceTypingUnavailableHint) },
            )
        }
    }
}
