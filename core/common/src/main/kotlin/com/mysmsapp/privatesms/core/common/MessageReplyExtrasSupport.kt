package com.mysmsapp.privatesms.core.common

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.telephony.SubscriptionManager
import kotlinx.coroutines.CancellationException

data class SignatureSettings(
    val isEnabled: Boolean = true,
    val globalSignature: String = "",
    val perSimSignatures: Map<Int, String> = emptyMap(),
)

sealed interface ConversationSignatureOverride {
    data object Inherit : ConversationSignatureOverride

    data object Disabled : ConversationSignatureOverride

    data class Custom(
        val text: String,
    ) : ConversationSignatureOverride
}

object SmsSignatureResolver {
    const val KEY_SIGNATURE_ENABLED = "sms_signature_enabled"
    const val KEY_GLOBAL_SIGNATURE = "sms_signature_global"
    const val KEY_SIM_SIGNATURE_PREFIX = "sms_signature_sim_"
    const val KEY_THREAD_SIGNATURE_PREFIX = "sms_signature_thread:"
    private const val OVERRIDE_VALUE_DISABLED = "disabled"
    private const val OVERRIDE_VALUE_CUSTOM_PREFIX = "custom:"

    fun simSignatureKey(subscriptionId: Int): String = "$KEY_SIM_SIGNATURE_PREFIX$subscriptionId"

    fun threadSignatureKey(threadKey: String): String = "$KEY_THREAD_SIGNATURE_PREFIX${threadKey.trim()}"

    fun normalizeConversationOverride(override: ConversationSignatureOverride): ConversationSignatureOverride =
        when (override) {
            ConversationSignatureOverride.Inherit -> ConversationSignatureOverride.Inherit
            ConversationSignatureOverride.Disabled -> ConversationSignatureOverride.Disabled
            is ConversationSignatureOverride.Custom -> {
                val cleaned = override.text.trim()
                if (cleaned.isEmpty()) {
                    ConversationSignatureOverride.Disabled
                } else {
                    ConversationSignatureOverride.Custom(cleaned)
                }
            }
        }

    fun serializeConversationOverride(override: ConversationSignatureOverride): String? =
        when (val normalized = normalizeConversationOverride(override)) {
            ConversationSignatureOverride.Inherit -> null
            ConversationSignatureOverride.Disabled -> OVERRIDE_VALUE_DISABLED
            is ConversationSignatureOverride.Custom -> "$OVERRIDE_VALUE_CUSTOM_PREFIX${normalized.text}"
        }

    fun parseConversationOverride(rawValue: String?): ConversationSignatureOverride {
        val trimmed = rawValue?.trim().orEmpty()
        if (trimmed.isEmpty()) return ConversationSignatureOverride.Inherit
        if (trimmed.equals(OVERRIDE_VALUE_DISABLED, ignoreCase = true)) {
            return ConversationSignatureOverride.Disabled
        }
        if (trimmed.startsWith(OVERRIDE_VALUE_CUSTOM_PREFIX)) {
            val customText = trimmed.removePrefix(OVERRIDE_VALUE_CUSTOM_PREFIX).trim()
            return if (customText.isEmpty()) {
                ConversationSignatureOverride.Disabled
            } else {
                ConversationSignatureOverride.Custom(customText)
            }
        }
        return ConversationSignatureOverride.Custom(trimmed)
    }

    @Suppress("LongParameterList")
    fun resolveActiveSignature(
        isSignatureEnabled: Boolean,
        globalSignature: String,
        perSimSignatures: Map<Int, String>,
        selectedSubscriptionId: Int,
        conversationOverride: ConversationSignatureOverride = ConversationSignatureOverride.Inherit,
        isSignatureHiddenForSession: Boolean = false,
    ): String? {
        if (isSignatureHiddenForSession) return null
        when (conversationOverride) {
            ConversationSignatureOverride.Disabled -> return null
            is ConversationSignatureOverride.Custom -> {
                return conversationOverride.text.trim().takeIf { it.isNotEmpty() }
            }
            ConversationSignatureOverride.Inherit -> Unit
        }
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

    suspend fun loadSignatureSettings(
        subscriptionIds: List<Int> = emptyList(),
        readMetadata: suspend (String) -> String?,
    ): SignatureSettings {
        val enabled =
            readMetadataOrNull(KEY_SIGNATURE_ENABLED, readMetadata)
                ?.trim()
                ?.let { !it.equals("false", ignoreCase = true) }
                ?: true
        val globalSignature =
            readMetadataOrNull(KEY_GLOBAL_SIGNATURE, readMetadata)
                ?.trim()
                .orEmpty()
        val perSimSignatures = loadPerSimSignatures(subscriptionIds, readMetadata)
        return SignatureSettings(
            isEnabled = enabled,
            globalSignature = globalSignature,
            perSimSignatures = perSimSignatures,
        )
    }

    suspend fun loadPerSimSignatures(
        subscriptionIds: List<Int>,
        readMetadata: suspend (String) -> String?,
    ): Map<Int, String> {
        if (subscriptionIds.isEmpty()) return emptyMap()
        return subscriptionIds
            .filter { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
            .distinct()
            .mapNotNull { subId ->
                val sig =
                    readMetadataOrNull(simSignatureKey(subId), readMetadata)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                sig?.let { subId to it }
            }.toMap()
    }

    private suspend fun readMetadataOrNull(
        key: String,
        readMetadata: suspend (String) -> String?,
    ): String? =
        runCatching {
            readMetadata(key)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrNull()
}

object QuickReplyDefaults {
    const val MAX_TEMPLATE_LENGTH: Int = 160
    const val MAX_TEMPLATES_COUNT: Int = 20

    val DEFAULT_TEMPLATES: List<String> =
        listOf(
            "On my way",
            "Call you back shortly",
            "Running a few minutes late",
            "Sounds good, thanks!",
            "Can't talk right now",
        )

    fun insertTemplate(
        currentText: String,
        template: String,
    ): String {
        val cleanTemplate = template.trim()
        if (cleanTemplate.isEmpty()) return currentText
        return when {
            currentText.isBlank() -> cleanTemplate
            currentText.endsWith(" ") || currentText.endsWith("\n") -> currentText + cleanTemplate
            else -> "$currentText $cleanTemplate"
        }
    }
}

object VoiceTypingSupport {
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
        currentText: String,
        spokenText: String,
    ): String = QuickReplyDefaults.insertTemplate(currentText, spokenText)
}
