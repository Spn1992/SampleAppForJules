package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Additive, encrypted local persistence for promotional SMS opt-out state backed by
 * [AppMetadataDao] inside SQLCipher (zero Room schema migrations).
 *
 * Legacy non-canonical `promo_opt_out:` rows (such as `promo_opt_out:VM-SWIGGY-P`) are
 * canonicalized in place once per database under a per-DAO [Mutex], persisted with
 * [CANONICALIZATION_MARKER_KEY], and cached in memory for O(1) steady-state lookups.
 */
@Singleton
class PromoOptOutStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        private val cacheEntry: DaoCacheEntry = cacheEntryFor(appMetadataDao)

        fun observeOptOut(senderAddress: String): Flow<PromoOptOutRecord?> {
            val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
            if (normalizedKey.isEmpty()) return flowOf(null)
            val canonicalMetadataKey = metadataKeyFor(normalizedKey)
            return flow {
                ensureHydratedAndCanonicalized()
                emitAll(
                    appMetadataDao
                        .observeByKey(canonicalMetadataKey)
                        .map { entity ->
                            entity?.let { decodeRecord(normalizedKey, it) }
                                ?: if (cacheEntry.rowsCanonicalizedInDb) null else cacheEntry.cache[normalizedKey]
                        },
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
            ensureHydratedAndCanonicalized()
            return cacheEntry.cache[normalizedKey]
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
            ensureHydratedAndCanonicalized()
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
            cacheEntry.cache[normalizedKey] = record
            return record
        }

        suspend fun clearOptOut(senderAddress: String) {
            val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
            if (normalizedKey.isEmpty()) return
            ensureHydratedAndCanonicalized()
            appMetadataDao.deleteByKey(metadataKeyFor(normalizedKey))
            cacheEntry.cache.remove(normalizedKey)
        }

        private suspend fun ensureHydratedAndCanonicalized() {
            val currentGeneration = globalCacheGeneration.get()
            if (cacheEntry.isHydrated && cacheEntry.observedGeneration == currentGeneration) return
            cacheEntry.canonicalizationMutex.withLock {
                val lockedGeneration = globalCacheGeneration.get()
                if (cacheEntry.isHydrated && cacheEntry.observedGeneration == lockedGeneration) return
                val rowsCanonicalized = hydrateAndCanonicalizeLocked()
                cacheEntry.observedGeneration = lockedGeneration
                cacheEntry.isHydrated = rowsCanonicalized
            }
        }

        private suspend fun hydrateAndCanonicalizeLocked(): Boolean {
            val markerPresent = appMetadataDao.getByKeys(listOf(CANONICALIZATION_MARKER_KEY)).isNotEmpty()
            val allEntities = appMetadataDao.getByKeyPrefix(KEY_PREFIX)
            val canonicalMap = buildCanonicalOptOutMap(allEntities)
            val rowsCanonicalized =
                persistCanonicalizationIfNeeded(
                    markerPresent = markerPresent,
                    allEntities = allEntities,
                    canonicalMap = canonicalMap,
                )
            cacheEntry.cache.clear()
            cacheEntry.cache.putAll(canonicalMap)
            cacheEntry.rowsCanonicalizedInDb = rowsCanonicalized
            return rowsCanonicalized
        }

        private suspend fun persistCanonicalizationIfNeeded(
            markerPresent: Boolean,
            allEntities: List<AppMetadataEntity>,
            canonicalMap: Map<String, PromoOptOutRecord>,
        ): Boolean {
            val existingKeys = allEntities.mapTo(HashSet(allEntities.size)) { it.metadataKey }
            val entitiesToUpsert =
                canonicalMap.mapNotNull { (canonicalKey, record) ->
                    val canonicalMetadataKey = metadataKeyFor(canonicalKey)
                    if (canonicalMetadataKey in existingKeys) {
                        null
                    } else {
                        AppMetadataEntity(
                            metadataKey = canonicalMetadataKey,
                            metadataValue = encodeRecord(record),
                            createdAtEpochMillis = record.optedOutAtEpochMillis,
                            updatedAtEpochMillis = record.optedOutAtEpochMillis,
                        )
                    }
                }
            val staleLegacyKeys =
                allEntities.mapNotNull { entity ->
                    val canonicalKey = canonicalSenderKeyForMetadataKey(entity.metadataKey)
                    entity.metadataKey.takeIf { key ->
                        canonicalKey.isNotEmpty() &&
                            canonicalKey in canonicalMap &&
                            key != metadataKeyFor(canonicalKey)
                    }
                }
            val persistedRows =
                if (entitiesToUpsert.isEmpty() && staleLegacyKeys.isEmpty()) {
                    true
                } else {
                    runBestEffortWrite {
                        if (entitiesToUpsert.isNotEmpty()) {
                            appMetadataDao.upsertAll(entitiesToUpsert)
                        }
                        if (staleLegacyKeys.isNotEmpty()) {
                            appMetadataDao.deleteByKeys(staleLegacyKeys)
                        }
                    }
                }
            if (!markerPresent && persistedRows) {
                val nowMillis = System.currentTimeMillis()
                runBestEffortWrite {
                    appMetadataDao.upsert(
                        AppMetadataEntity(
                            metadataKey = CANONICALIZATION_MARKER_KEY,
                            metadataValue = CANONICALIZATION_MARKER_VALUE,
                            createdAtEpochMillis = nowMillis,
                            updatedAtEpochMillis = nowMillis,
                        ),
                    )
                }
            }
            return persistedRows
        }

        private class DaoCacheEntry(
            initialGeneration: Long,
        ) {
            val canonicalizationMutex = Mutex()
            val cache = ConcurrentHashMap<String, PromoOptOutRecord>()

            @Volatile
            var isHydrated: Boolean = false

            @Volatile
            var rowsCanonicalizedInDb: Boolean = false

            @Volatile
            var observedGeneration: Long = initialGeneration
        }

        companion object {
            const val KEY_PREFIX = "promo_opt_out:"
            const val CANONICALIZATION_MARKER_KEY = "promo_opt_out_canonicalized_v1"

            private const val CANONICALIZATION_MARKER_VALUE = "1"
            private const val FIELD_RAW_SENDER = "rawSender"
            private const val FIELD_MODE = "mode"
            private const val FIELD_OPTED_OUT_AT = "optedOutAtEpochMillis"

            private val globalCacheGeneration = AtomicLong(0L)
            private val cacheByDaoLock = Any()
            private val cacheByDao = WeakHashMap<AppMetadataDao, DaoCacheEntry>()

            init {
                DatabaseDataErasureNotifier.registerListener {
                    invalidateAllCaches()
                }
            }

            fun metadataKeyFor(normalizedSenderKey: String): String = "$KEY_PREFIX$normalizedSenderKey"

            /**
             * Invalidates all in-memory [PromoOptOutStore] caches so the next access re-hydrates
             * from [AppMetadataDao] (for example after backup restore writes `promo_opt_out:` rows
             * or after full database erasure).
             */
            fun invalidateAllCaches() {
                globalCacheGeneration.incrementAndGet()
            }

            suspend fun isSenderOptedOut(
                appMetadataDao: AppMetadataDao?,
                senderAddress: String?,
            ): Boolean {
                if (appMetadataDao == null || senderAddress.isNullOrBlank()) return false
                val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
                if (normalizedKey.isEmpty()) return false
                val entry = cacheEntryFor(appMetadataDao)
                if (entry.isHydrated && entry.observedGeneration == globalCacheGeneration.get()) {
                    return entry.cache.containsKey(normalizedKey)
                }
                if (appMetadataDao.getByKey(CANONICALIZATION_MARKER_KEY) != null) {
                    return appMetadataDao.getByKey(metadataKeyFor(normalizedKey)) != null
                }
                return PromoOptOutStore(appMetadataDao).isOptedOut(senderAddress)
            }

            private suspend fun runBestEffortWrite(block: suspend () -> Unit): Boolean =
                runCatching { block() }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                    }.isSuccess

            private fun cacheEntryFor(appMetadataDao: AppMetadataDao): DaoCacheEntry =
                synchronized(cacheByDaoLock) {
                    cacheByDao.getOrPut(appMetadataDao) {
                        DaoCacheEntry(initialGeneration = globalCacheGeneration.get())
                    }
                }

            private fun canonicalSenderKeyForMetadataKey(metadataKey: String): String {
                if (!metadataKey.startsWith(KEY_PREFIX)) return ""
                val rawKey = metadataKey.removePrefix(KEY_PREFIX)
                return PromoOptOutClassifier.normalizeSenderKey(rawKey)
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
