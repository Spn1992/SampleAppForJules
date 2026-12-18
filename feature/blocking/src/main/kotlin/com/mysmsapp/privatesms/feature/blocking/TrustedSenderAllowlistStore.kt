package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure matching helper for Trusted Senders Allowlist.
 *
 * Trusted senders bypass block rules, spam classification, and unknown-sender quarantine.
 */
object TrustedSenderMatcher {
    fun normalizeForStorage(raw: String): String = raw.trim()

    fun normalizeComparisonKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val digitsOnly = trimmed.filter { it.isDigit() }
        val hasLetters = trimmed.any { it.isLetter() }
        if (!hasLetters && digitsOnly.isNotEmpty()) {
            return if (digitsOnly.length >= 10) {
                digitsOnly.takeLast(10)
            } else {
                digitsOnly
            }
        }
        return trimmed.replace(Regex("\\s+"), "").uppercase(Locale.ROOT)
    }

    fun isTrusted(
        senderAddress: String?,
        trustedSenders: Collection<String>,
    ): Boolean {
        if (senderAddress.isNullOrBlank() || trustedSenders.isEmpty()) return false
        val candidateKey = normalizeComparisonKey(senderAddress)
        if (candidateKey.isEmpty()) return false
        val candidateHeaderSuffix = extractHeaderSuffix(senderAddress)
        return trustedSenders.any { trusted ->
            val trustedKey = normalizeComparisonKey(trusted)
            if (trustedKey.isEmpty()) {
                false
            } else if (trustedKey == candidateKey) {
                true
            } else {
                candidateHeaderSuffix != null && trustedKey == candidateHeaderSuffix
            }
        }
    }

    private fun extractHeaderSuffix(senderAddress: String): String? {
        val dashIndex = senderAddress.indexOf('-')
        if (dashIndex < 0 || dashIndex >= senderAddress.lastIndex) return null
        val suffix = senderAddress.substring(dashIndex + 1).trim()
        return suffix.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
    }
}

/**
 * Persists user-managed trusted senders allowlist inside Room [TrustedSenderDao] (SQLCipher),
 * performing a one-time idempotent migration from legacy [AppMetadataDao] entries.
 */
@Singleton
class TrustedSenderAllowlistStore private constructor(
    private val appMetadataDao: AppMetadataDao?,
    private val trustedSenderDao: TrustedSenderDao?,
    @Suppress("UNUSED_PARAMETER")
    marker: Unit,
) {
    @Inject
    constructor(
        appMetadataDao: AppMetadataDao,
        trustedSenderDao: TrustedSenderDao,
    ) : this(
        appMetadataDao = appMetadataDao,
        trustedSenderDao = trustedSenderDao,
        marker = Unit,
    )

    constructor(
        appMetadataDao: AppMetadataDao,
    ) : this(
        appMetadataDao = appMetadataDao,
        trustedSenderDao = null,
        marker = Unit,
    )

    internal constructor() : this(
        appMetadataDao = null,
        trustedSenderDao = null,
        marker = Unit,
    )

    private val fallbackSenders = MutableStateFlow<List<String>>(emptyList())
    private val legacyMigrationCompleted = AtomicBoolean(false)
    private val migrationMutex = Mutex()

    fun observeTrustedSenders(): Flow<List<String>> {
        val dao = trustedSenderDao
        if (dao != null) {
            return dao
                .observeAll()
                .onStart { migrateLegacyMetadataIfNeeded(dao) }
                .map { entities ->
                    entities.map { it.displayAddress }.sortedBy { it.lowercase(Locale.ROOT) }
                }
        }
        return appMetadataDao
            ?.observeByKey(KEY_TRUSTED_SENDERS)
            ?.map { entity -> decodeList(entity?.metadataValue) }
            ?: fallbackSenders.asStateFlow()
    }

    suspend fun getTrustedSenders(): List<String> {
        val dao = trustedSenderDao
        if (dao != null) {
            migrateLegacyMetadataIfNeeded(dao)
            return dao.getAll().map { it.displayAddress }.sortedBy { it.lowercase(Locale.ROOT) }
        }
        return appMetadataDao
            ?.getByKey(KEY_TRUSTED_SENDERS)
            ?.let { decodeList(it.metadataValue) }
            ?: fallbackSenders.value
    }

    suspend fun addTrustedSender(
        rawSender: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val normalizedDisplay = TrustedSenderMatcher.normalizeForStorage(rawSender)
        val comparisonKey = TrustedSenderMatcher.normalizeComparisonKey(normalizedDisplay)
        if (normalizedDisplay.isEmpty() || comparisonKey.isEmpty()) return false

        val dao = trustedSenderDao
        if (dao != null) {
            migrateLegacyMetadataIfNeeded(dao)
            val normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress(normalizedDisplay)
            if (normalizedAddress.isEmpty()) return false
            val existing = dao.getAll()
            val alreadyExists =
                existing.any {
                    it.normalizedAddress == normalizedAddress ||
                        TrustedSenderMatcher.normalizeComparisonKey(it.displayAddress) == comparisonKey
                }
            if (alreadyExists) return false
            dao.upsert(
                TrustedSenderEntity(
                    trustedId = UUID.randomUUID().toString(),
                    displayAddress = normalizedDisplay,
                    normalizedAddress = normalizedAddress,
                    createdAtEpochMillis = nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                ),
            )
            return true
        }

        val current = getTrustedSenders()
        if (current.any { TrustedSenderMatcher.normalizeComparisonKey(it) == comparisonKey }) {
            return false
        }
        val updated = (current + normalizedDisplay).sortedBy { it.lowercase(Locale.ROOT) }
        persistLegacy(updated, nowEpochMillis)
        return true
    }

    suspend fun removeTrustedSender(
        rawSender: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val comparisonKey = TrustedSenderMatcher.normalizeComparisonKey(rawSender)
        val dao = trustedSenderDao
        if (dao != null) {
            migrateLegacyMetadataIfNeeded(dao)
            val normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress(rawSender)
            val matches =
                dao.getAll().filter { entity ->
                    entity.displayAddress == rawSender ||
                        (normalizedAddress.isNotEmpty() && entity.normalizedAddress == normalizedAddress) ||
                        (
                            comparisonKey.isNotEmpty() &&
                                TrustedSenderMatcher.normalizeComparisonKey(entity.displayAddress) == comparisonKey
                        )
                }
            if (matches.isEmpty()) return false
            matches.forEach { entity -> dao.deleteById(entity.trustedId) }
            return true
        }

        val current = getTrustedSenders()
        val updated =
            current.filterNot {
                it == rawSender || (comparisonKey.isNotEmpty() && TrustedSenderMatcher.normalizeComparisonKey(it) == comparisonKey)
            }
        if (updated.size == current.size) return false
        persistLegacy(updated, nowEpochMillis)
        return true
    }

    private suspend fun migrateLegacyMetadataIfNeeded(dao: TrustedSenderDao) {
        if (legacyMigrationCompleted.get()) return
        migrationMutex.withLock {
            if (legacyMigrationCompleted.get()) return
            val legacyEntity = appMetadataDao?.getByKey(KEY_TRUSTED_SENDERS)
            if (legacyEntity != null) {
                val legacySenders = decodeList(legacyEntity.metadataValue)
                val now = legacyEntity.updatedAtEpochMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
                val created = legacyEntity.createdAtEpochMillis.takeIf { it > 0L } ?: now
                legacySenders.forEach { display ->
                    val normalized = BlockRuleMatcher.normalizeTrustedSenderAddress(display)
                    if (normalized.isNotEmpty() && !dao.existsByNormalizedAddress(normalized)) {
                        dao.upsert(
                            TrustedSenderEntity(
                                trustedId = UUID.randomUUID().toString(),
                                displayAddress = display,
                                normalizedAddress = normalized,
                                createdAtEpochMillis = created,
                                updatedAtEpochMillis = now,
                            ),
                        )
                    }
                }
                appMetadataDao.deleteByKey(KEY_TRUSTED_SENDERS)
            }
            legacyMigrationCompleted.set(true)
        }
    }

    private suspend fun persistLegacy(
        senders: List<String>,
        nowEpochMillis: Long,
    ) {
        val encoded = encodeList(senders)
        val dao = appMetadataDao
        if (dao != null) {
            val existing = dao.getByKey(KEY_TRUSTED_SENDERS)
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = KEY_TRUSTED_SENDERS,
                    metadataValue = encoded,
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                ),
            )
        }
        fallbackSenders.value = senders
    }

    companion object {
        const val KEY_TRUSTED_SENDERS = "blocking_trusted_senders_allowlist"

        internal fun encodeList(senders: List<String>): String {
            val array = JSONArray()
            senders.forEach { array.put(it) }
            return array.toString()
        }

        internal fun decodeList(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                buildList {
                    for (index in 0 until array.length()) {
                        val item = array.optString(index).trim()
                        if (item.isNotEmpty()) {
                            add(item)
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
