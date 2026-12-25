package com.mysmsapp.privatesms.feature.settings

import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SignatureSettings
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists global, per-SIM, and per-conversation SMS signature settings inside encrypted
 * [AppMetadataDao] using the canonical keys read by [SmsSignatureResolver].
 */
@Singleton
class SmsSignaturePreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        suspend fun loadSettings(subscriptionIds: List<Int> = emptyList()): SignatureSettings {
            val keys =
                buildList {
                    add(SmsSignatureResolver.KEY_SIGNATURE_ENABLED)
                    add(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE)
                    subscriptionIds
                        .filter { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
                        .distinct()
                        .forEach { subId -> add(SmsSignatureResolver.simSignatureKey(subId)) }
                }
            val valuesByKey =
                runCatching {
                    appMetadataDao
                        .getByKeys(keys)
                        .associateBy({ it.metadataKey }, { it.metadataValue })
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrDefault(emptyMap())
            return SmsSignatureResolver.loadSignatureSettings(
                subscriptionIds = subscriptionIds,
                readMetadata = { key -> valuesByKey[key] },
            )
        }

        suspend fun setSignatureEnabled(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsertValue(
                key = SmsSignatureResolver.KEY_SIGNATURE_ENABLED,
                value = enabled.toString(),
                nowMillis = nowMillis,
            )
        }

        suspend fun setGlobalSignature(
            signature: String,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val cleaned = signature.trim()
            if (cleaned.isEmpty()) {
                appMetadataDao.deleteByKey(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE)
            } else {
                upsertValue(
                    key = SmsSignatureResolver.KEY_GLOBAL_SIGNATURE,
                    value = cleaned,
                    nowMillis = nowMillis,
                )
            }
        }

        suspend fun setPerSimSignature(
            subscriptionId: Int,
            signature: String,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            if (subscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) return
            val key = SmsSignatureResolver.simSignatureKey(subscriptionId)
            val cleaned = signature.trim()
            if (cleaned.isEmpty()) {
                appMetadataDao.deleteByKey(key)
            } else {
                upsertValue(
                    key = key,
                    value = cleaned,
                    nowMillis = nowMillis,
                )
            }
        }

        suspend fun loadConversationOverride(threadKey: String): ConversationSignatureOverride {
            val cleanedThreadKey = threadKey.trim()
            if (cleanedThreadKey.isEmpty()) return ConversationSignatureOverride.Inherit
            val key = SmsSignatureResolver.threadSignatureKey(cleanedThreadKey)
            val rawValue =
                runCatching {
                    appMetadataDao.getByKey(key)?.metadataValue
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrNull()
            return SmsSignatureResolver.parseConversationOverride(rawValue)
        }

        suspend fun setConversationOverride(
            threadKey: String,
            override: ConversationSignatureOverride,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val cleanedThreadKey = threadKey.trim()
            if (cleanedThreadKey.isEmpty()) return
            val key = SmsSignatureResolver.threadSignatureKey(cleanedThreadKey)
            val serialized = SmsSignatureResolver.serializeConversationOverride(override)
            if (serialized == null) {
                appMetadataDao.deleteByKey(key)
            } else {
                upsertValue(
                    key = key,
                    value = serialized,
                    nowMillis = nowMillis,
                )
            }
        }

        private suspend fun upsertValue(
            key: String,
            value: String,
            nowMillis: Long,
        ) {
            appMetadataDao.upsertValue(
                key = key,
                value = value,
                nowMillis = nowMillis,
            )
        }
    }
