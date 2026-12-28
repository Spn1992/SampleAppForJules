package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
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
            val canonicalMetadataKey = metadataKeyFor(normalizedKey)
            return combine(
                appMetadataDao.observeByKey(canonicalMetadataKey),
                appMetadataDao.observeByKeyPrefixIndexed(KEY_PREFIX),
            ) { canonicalEntity, allEntities ->
                resolveBestRecordForKey(
                    canonicalKey = normalizedKey,
                    canonicalEntity = canonicalEntity,
                    allEntities = allEntities,
                )
            }.distinctUntilChanged()
        }

        fun observeAllOptOuts(): Flow<Map<String, PromoOptOutRecord>> =
            appMetadataDao
                .observeByKeyPrefixIndexed(KEY_PREFIX)
                .map { entities -> buildCanonicalOptOutMap(entities) }
                .distinctUntilChanged()

        suspend fun getOptOut(senderAddress: String): PromoOptOutRecord? {
            val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
            if (normalizedKey.isEmpty()) return null
            val canonicalEntity = appMetadataDao.getByKey(metadataKeyFor(normalizedKey))
            val canonicalRecord = canonicalEntity?.let { decodeRecord(normalizedKey, it) }
            if (canonicalRecord != null) return canonicalRecord
            return resolveBestLegacyRecord(
                canonicalKey = normalizedKey,
                allEntities = appMetadataDao.getByKeyPrefix(KEY_PREFIX),
            )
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
            val canonicalMetadataKey = metadataKeyFor(normalizedKey)
            val record =
                PromoOptOutRecord(
                    normalizedSenderKey = normalizedKey,
                    rawSender = trimmed,
                    mode = mode,
                    optedOutAtEpochMillis = nowMillis,
                )
            appMetadataDao.upsertValue(
                key = canonicalMetadataKey,
                value = encodeRecord(record),
                nowMillis = nowMillis,
            )
            val staleLegacyKeys =
                findMatchingLegacyMetadataKeys(
                    canonicalKey = normalizedKey,
                    canonicalMetadataKey = canonicalMetadataKey,
                    allEntities = appMetadataDao.getByKeyPrefix(KEY_PREFIX),
                )
            if (staleLegacyKeys.isNotEmpty()) {
                appMetadataDao.deleteByKeys(staleLegacyKeys)
            }
            return record
        }

        suspend fun clearOptOut(senderAddress: String) {
            val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
            if (normalizedKey.isEmpty()) return
            val canonicalMetadataKey = metadataKeyFor(normalizedKey)
            val matchingLegacyKeys =
                findMatchingLegacyMetadataKeys(
                    canonicalKey = normalizedKey,
                    canonicalMetadataKey = canonicalMetadataKey,
                    allEntities = appMetadataDao.getByKeyPrefix(KEY_PREFIX),
                )
            val keysToDelete =
                buildList(1 + matchingLegacyKeys.size) {
                    add(canonicalMetadataKey)
                    addAll(matchingLegacyKeys)
                }
            appMetadataDao.deleteByKeys(keysToDelete)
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
                if (appMetadataDao.getByKey(metadataKeyFor(normalizedKey)) != null) return true
                return appMetadataDao.getByKeyPrefix(KEY_PREFIX).any { entity ->
                    canonicalSenderKeyForMetadataKey(entity.metadataKey) == normalizedKey
                }
            }

            private fun canonicalSenderKeyForMetadataKey(metadataKey: String): String {
                if (!metadataKey.startsWith(KEY_PREFIX)) return ""
                val rawKey = metadataKey.removePrefix(KEY_PREFIX)
                return PromoOptOutClassifier.normalizeSenderKey(rawKey)
            }

            private fun findMatchingLegacyMetadataKeys(
                canonicalKey: String,
                canonicalMetadataKey: String,
                allEntities: List<AppMetadataEntity>,
            ): List<String> =
                allEntities.mapNotNull { entity ->
                    entity.metadataKey.takeIf { key ->
                        key != canonicalMetadataKey && canonicalSenderKeyForMetadataKey(key) == canonicalKey
                    }
                }

            private fun resolveBestRecordForKey(
                canonicalKey: String,
                canonicalEntity: AppMetadataEntity?,
                allEntities: List<AppMetadataEntity>,
            ): PromoOptOutRecord? {
                val decodedCanonical = canonicalEntity?.let { decodeRecord(canonicalKey, it) }
                if (decodedCanonical != null) return decodedCanonical
                return resolveBestLegacyRecord(canonicalKey = canonicalKey, allEntities = allEntities)
            }

            private fun resolveBestLegacyRecord(
                canonicalKey: String,
                allEntities: List<AppMetadataEntity>,
            ): PromoOptOutRecord? {
                var bestRecord: PromoOptOutRecord? = null
                for (entity in allEntities) {
                    if (canonicalSenderKeyForMetadataKey(entity.metadataKey) != canonicalKey) continue
                    val decoded = decodeRecord(canonicalKey, entity) ?: continue
                    val currentBest = bestRecord
                    if (currentBest == null || decoded.optedOutAtEpochMillis > currentBest.optedOutAtEpochMillis) {
                        bestRecord = decoded
                    }
                }
                return bestRecord
            }

            private fun buildCanonicalOptOutMap(entities: List<AppMetadataEntity>): Map<String, PromoOptOutRecord> {
                val records = LinkedHashMap<String, PromoOptOutRecord>()
                val isCanonicalByKey = HashMap<String, Boolean>()
                for (entity in entities) {
                    val canonicalKey = canonicalSenderKeyForMetadataKey(entity.metadataKey)
                    if (canonicalKey.isEmpty()) continue
                    val decoded = decodeRecord(canonicalKey, entity) ?: continue
                    val isExactCanonical = entity.metadataKey == metadataKeyFor(canonicalKey)
                    val existing = records[canonicalKey]
                    val existingIsCanonical = isCanonicalByKey[canonicalKey] == true
                    val shouldReplace =
                        existing == null ||
                            (isExactCanonical && !existingIsCanonical) ||
                            (
                                isExactCanonical == existingIsCanonical &&
                                    decoded.optedOutAtEpochMillis > existing.optedOutAtEpochMillis
                            )
                    if (shouldReplace) {
                        records[canonicalKey] = decoded
                        isCanonicalByKey[canonicalKey] = isExactCanonical
                    }
                }
                return records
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
