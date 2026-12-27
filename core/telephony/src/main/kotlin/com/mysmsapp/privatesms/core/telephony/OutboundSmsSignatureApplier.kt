package com.mysmsapp.privatesms.core.telephony

import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import kotlinx.coroutines.CancellationException

/**
 * Shared internal helper for resolving configured global, per-SIM, and per-conversation SMS
 * signatures across background outbound entry points ([NotificationActionReceiver] and
 * [HeadlessSmsSendService]).
 */
internal object OutboundSmsSignatureApplier {
    suspend fun resolveEffectiveThreadId(
        recipient: String,
        threadRepo: TelephonyThreadRepository?,
        intentThreadId: Long = -1L,
    ): Long? {
        if (intentThreadId > 0L) return intentThreadId
        return runCatching { threadRepo?.findExistingThreadId(recipient) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
            ?.takeIf { it > 0L }
    }

    @Suppress("LongParameterList")
    suspend fun applyConfiguredSignature(
        body: String,
        recipient: String,
        threadId: Long?,
        requestedSubId: Int,
        activeSimProvider: ActiveSimProvider?,
        metadataDao: AppMetadataDao?,
    ): String {
        if (metadataDao == null || body.isBlank()) return body
        val resolvedSubId = resolveEffectiveSignatureSubId(requestedSubId, activeSimProvider)
        val overrideKeys =
            PerThreadNotificationChannelManager
                .candidateThreadKeys(threadId = threadId, sender = recipient)
                .map(SmsSignatureResolver::threadSignatureKey)
        val allKeys =
            buildList {
                add(SmsSignatureResolver.KEY_SIGNATURE_ENABLED)
                add(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE)
                if (isConcreteSubscriptionId(resolvedSubId)) {
                    add(SmsSignatureResolver.simSignatureKey(resolvedSubId))
                }
                addAll(overrideKeys)
            }.distinct()
        val valuesByKey =
            runCatching {
                metadataDao.getByKeys(allKeys).associateBy({ it.metadataKey }, { it.metadataValue })
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyMap())
        val isSignatureEnabled =
            valuesByKey[SmsSignatureResolver.KEY_SIGNATURE_ENABLED]
                ?.trim()
                ?.let { !it.equals("false", ignoreCase = true) }
                ?: true
        val perSimSignatures =
            if (isConcreteSubscriptionId(resolvedSubId)) {
                valuesByKey[SmsSignatureResolver.simSignatureKey(resolvedSubId)]
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { mapOf(resolvedSubId to it) }
                    .orEmpty()
            } else {
                emptyMap()
            }
        val conversationOverride =
            overrideKeys
                .firstNotNullOfOrNull { key -> valuesByKey[key]?.takeIf { it.isNotBlank() } }
                ?.let(SmsSignatureResolver::parseConversationOverride)
                ?: ConversationSignatureOverride.Inherit
        val activeSignature =
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = isSignatureEnabled,
                globalSignature = valuesByKey[SmsSignatureResolver.KEY_GLOBAL_SIGNATURE]?.trim().orEmpty(),
                perSimSignatures = perSimSignatures,
                selectedSubscriptionId = resolvedSubId,
                conversationOverride = conversationOverride,
            )
        return SmsSignatureResolver.applySignatureToBody(body = body, activeSignature = activeSignature)
    }

    private fun resolveEffectiveSignatureSubId(
        requestedSubId: Int,
        activeSimProvider: ActiveSimProvider?,
    ): Int {
        if (activeSimProvider == null) {
            return requestedSubId.takeIf(::isConcreteSubscriptionId)
                ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }
        val resolution = runCatching { OutboundSimResolver.resolve(requestedSubId, activeSimProvider) }.getOrNull()
        val resolvedSubId = (resolution as? OutboundSimResolution.Active)?.subscriptionId
        if (resolvedSubId != null && isConcreteSubscriptionId(resolvedSubId)) {
            return resolvedSubId
        }
        if (resolution is OutboundSimResolution.Inactive) {
            return SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }
        val defaultSubId =
            runCatching { activeSimProvider.getDefaultSmsSubscriptionId() }
                .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        return defaultSubId.takeIf(::isConcreteSubscriptionId)
            ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
    }

    private fun isConcreteSubscriptionId(subId: Int): Boolean =
        subId >= 0 &&
            subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID &&
            subId != SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
}
