package com.mysmsapp.privatesms.feature.settings

import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.common.SignatureSettings
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists global and per-SIM SMS signature settings inside encrypted [AppMetadataDao]
 * using the canonical keys read by [SmsSignatureResolver] in Compose and Conversation screens.
 */
@Singleton
class SmsSignaturePreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        suspend fun loadSettings(subscriptionIds: List<Int> = emptyList()): SignatureSettings =
            SmsSignatureResolver.loadSignatureSettings(
                subscriptionIds = subscriptionIds,
                readMetadata = { key -> appMetadataDao.getByKey(key)?.metadataValue },
            )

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

        private suspend fun upsertValue(
            key: String,
            value: String,
            nowMillis: Long,
        ) {
            val existing = appMetadataDao.getByKey(key)
            appMetadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = key,
                    metadataValue = value,
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
        }
    }
