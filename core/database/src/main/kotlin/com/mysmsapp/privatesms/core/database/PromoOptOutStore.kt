package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Additive, encrypted local persistence for promotional SMS opt-out state backed by
 * [AppMetadataDao] inside SQLCipher (zero Room schema migrations).
 */
@Singleton
class PromoOptOutStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observeOptOut(senderAddress: String): Flow<PromoOptOutRecord?> {
            val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
            if (normalizedKey.isEmpty()) return flowOf(null)
            return appMetadataDao
                .observeByKey(metadataKeyFor(normalizedKey))
                .map { entity -> entity?.let { decodeRecord(normalizedKey, it) } }
                .distinctUntilChanged()
        }

        fun observeAllOptOuts(): Flow<Map<String, PromoOptOutRecord>> =
            appMetadataDao
                .observeByKeyPrefixIndexed(KEY_PREFIX)
                .map { entities ->
                    buildMap {
                        for (entity in entities) {
                            val normalizedKey = entity.metadataKey.removePrefix(KEY_PREFIX)
                            if (normalizedKey.isNotEmpty()) {
                                val decoded = decodeRecord(normalizedKey, entity)
                                if (decoded != null) {
                                    put(normalizedKey, decoded)
                                }
                            }
                        }
                    }
                }.distinctUntilChanged()

        suspend fun getOptOut(senderAddress: String): PromoOptOutRecord? {
            val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
            if (normalizedKey.isEmpty()) return null
            val entity = appMetadataDao.getByKey(metadataKeyFor(normalizedKey)) ?: return null
            return decodeRecord(normalizedKey, entity)
        }

        suspend fun isOptedOut(senderAddress: String): Boolean = getOptOut(senderAddress) != null

        suspend fun recordOptOut(
            senderAddress: String,
            mode: PromoOptOutMode,
            nowMillis: Long = System.currentTimeMillis(),
        ): PromoOptOutRecord? {
            val trimmed = senderAddress.trim()
            val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(trimmed)
            if (normalizedKey.isEmpty()) return null
            val record =
                PromoOptOutRecord(
                    normalizedSenderKey = normalizedKey,
                    rawSender = trimmed,
                    mode = mode,
                    optedOutAtEpochMillis = nowMillis,
                )
            appMetadataDao.upsertValue(
                key = metadataKeyFor(normalizedKey),
                value = encodeRecord(record),
                nowMillis = nowMillis,
            )
            return record
        }

        suspend fun clearOptOut(senderAddress: String) {
            val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
            if (normalizedKey.isEmpty()) return
            appMetadataDao.deleteByKey(metadataKeyFor(normalizedKey))
        }

        companion object {
            const val KEY_PREFIX = "promo_opt_out:"

            private const val FIELD_RAW_SENDER = "rawSender"
            private const val FIELD_MODE = "mode"
            private const val FIELD_OPTED_OUT_AT = "optedOutAtEpochMillis"

            fun metadataKeyFor(normalizedSenderKey: String): String = "$KEY_PREFIX$normalizedSenderKey"

            suspend fun isSenderOptedOut(
                appMetadataDao: AppMetadataDao?,
                senderAddress: String?,
            ): Boolean {
                if (appMetadataDao == null || senderAddress.isNullOrBlank()) return false
                val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
                if (normalizedKey.isEmpty()) return false
                return appMetadataDao.getByKey(metadataKeyFor(normalizedKey)) != null
            }

            private fun encodeRecord(record: PromoOptOutRecord): String =
                JSONObject()
                    .put(FIELD_RAW_SENDER, record.rawSender)
                    .put(FIELD_MODE, record.mode.name)
                    .put(FIELD_OPTED_OUT_AT, record.optedOutAtEpochMillis)
                    .toString()

            private fun decodeRecord(
                normalizedKey: String,
                entity: AppMetadataEntity,
            ): PromoOptOutRecord? {
                val json = runCatching { JSONObject(entity.metadataValue) }.getOrNull() ?: return null
                val rawMode = json.optString(FIELD_MODE, "")
                val mode =
                    runCatching { PromoOptOutMode.valueOf(rawMode) }.getOrNull()
                        ?: PromoOptOutMode.LOCAL_PROMO_MUTE
                val rawSender = json.optString(FIELD_RAW_SENDER, "").ifBlank { normalizedKey }
                val optedOutAt = json.optLong(FIELD_OPTED_OUT_AT, entity.updatedAtEpochMillis)
                return PromoOptOutRecord(
                    normalizedSenderKey = normalizedKey,
                    rawSender = rawSender,
                    mode = mode,
                    optedOutAtEpochMillis = optedOutAt,
                )
            }
        }
    }
