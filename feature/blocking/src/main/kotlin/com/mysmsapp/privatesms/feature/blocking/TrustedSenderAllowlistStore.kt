package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Typed outcome for mutating the Trusted Senders Allowlist.
 */
sealed interface TrustedSenderMutationResult {
    data object Success : TrustedSenderMutationResult

    data object Duplicate : TrustedSenderMutationResult

    data object Invalid : TrustedSenderMutationResult

    data object NotFound : TrustedSenderMutationResult

    data class StorageError(
        val cause: Throwable? = null,
    ) : TrustedSenderMutationResult
}

/**
 * Immutable pre-normalized index of trusted sender comparison keys for O(1) lookup.
 */
class CompiledTrustedSenders internal constructor(
    internal val normalizedKeys: Set<String>,
) {
    val isEmpty: Boolean
        get() = normalizedKeys.isEmpty()

    val size: Int
        get() = normalizedKeys.size

    fun isTrusted(senderAddress: String?): Boolean {
        if (normalizedKeys.isEmpty() || senderAddress.isNullOrBlank()) return false
        val candidateKey = TrustedSenderMatcher.normalizeComparisonKey(senderAddress)
        if (candidateKey.isEmpty()) return false
        if (candidateKey in normalizedKeys) return true
        val candidateHeaderSuffix = TrustedSenderMatcher.extractHeaderSuffix(senderAddress)
        return candidateHeaderSuffix != null && candidateHeaderSuffix in normalizedKeys
    }

    companion object {
        val EMPTY = CompiledTrustedSenders(emptySet())
    }
}

/**
 * Pure matching helper for Trusted Senders Allowlist.
 *
 * Trusted senders bypass block rules, spam classification, and unknown-sender quarantine.
 */
object TrustedSenderMatcher {
    private data class CachedSnapshot(
        val source: List<String>,
        val compiled: CompiledTrustedSenders,
    )

    private val cachedSnapshot = AtomicReference<CachedSnapshot?>(null)

    fun normalizeForStorage(raw: String): String = raw.trim()

    fun normalizeComparisonKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        var hasLetters = false
        val digits = StringBuilder(trimmed.length)
        for (index in trimmed.indices) {
            val ch = trimmed[index]
            if (ch.isLetter()) {
                hasLetters = true
                break
            }
            if (ch.isDigit()) {
                digits.append(ch)
            }
        }
        if (!hasLetters && digits.isNotEmpty()) {
            val digitsOnly = digits.toString()
            return if (digitsOnly.length >= 10) {
                digitsOnly.takeLast(10)
            } else {
                digitsOnly
            }
        }
        val compact = StringBuilder(trimmed.length)
        for (index in trimmed.indices) {
            val ch = trimmed[index]
            if (!ch.isWhitespace()) {
                compact.append(ch)
            }
        }
        return compact.toString().uppercase(Locale.ROOT)
    }

    fun compile(trustedSenders: Collection<String>): CompiledTrustedSenders {
        if (trustedSenders.isEmpty()) return CompiledTrustedSenders.EMPTY
        val keys = HashSet<String>(trustedSenders.size)
        for (trusted in trustedSenders) {
            val key = normalizeComparisonKey(trusted)
            if (key.isNotEmpty()) {
                keys.add(key)
            }
        }
        return if (keys.isEmpty()) CompiledTrustedSenders.EMPTY else CompiledTrustedSenders(keys)
    }

    fun isTrusted(
        senderAddress: String?,
        trustedSenders: Collection<String>,
    ): Boolean {
        if (senderAddress.isNullOrBlank() || trustedSenders.isEmpty()) return false
        return getOrCompile(trustedSenders).isTrusted(senderAddress)
    }

    private fun getOrCompile(trustedSenders: Collection<String>): CompiledTrustedSenders {
        val cached = cachedSnapshot.get()
        if (cached != null && matchesSnapshot(cached.source, trustedSenders)) {
            return cached.compiled
        }
        val snapshot = trustedSenders.toList()
        val compiled = compile(snapshot)
        cachedSnapshot.set(CachedSnapshot(source = snapshot, compiled = compiled))
        return compiled
    }

    private fun matchesSnapshot(
        cachedSource: List<String>,
        candidate: Collection<String>,
    ): Boolean {
        if (cachedSource.size != candidate.size) return false
        if (candidate is List<String>) {
            return cachedSource == candidate
        }
        var index = 0
        for (item in candidate) {
            if (cachedSource[index] != item) return false
            index++
        }
        return true
    }

    internal fun extractHeaderSuffix(senderAddress: String): String? {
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
@Suppress("TooManyFunctions")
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
                }.distinctUntilChanged()
        }
        return appMetadataDao
            ?.observeByKey(KEY_TRUSTED_SENDERS)
            ?.map { entity -> decodeList(entity?.metadataValue) }
            ?.distinctUntilChanged()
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
    ): TrustedSenderMutationResult {
        val normalizedDisplay = TrustedSenderMatcher.normalizeForStorage(rawSender)
        val comparisonKey = TrustedSenderMatcher.normalizeComparisonKey(normalizedDisplay)
        if (normalizedDisplay.isEmpty() || comparisonKey.isEmpty()) {
            return TrustedSenderMutationResult.Invalid
        }
        return runCatching {
            val dao = trustedSenderDao
            if (dao != null) {
                addTrustedSenderWithDao(dao, normalizedDisplay, comparisonKey, nowEpochMillis)
            } else {
                addTrustedSenderLegacy(normalizedDisplay, comparisonKey, nowEpochMillis)
            }
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            TrustedSenderMutationResult.StorageError(error)
        }
    }

    private suspend fun addTrustedSenderWithDao(
        dao: TrustedSenderDao,
        normalizedDisplay: String,
        comparisonKey: String,
        nowEpochMillis: Long,
    ): TrustedSenderMutationResult {
        migrateLegacyMetadataIfNeeded(dao)
        val normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress(normalizedDisplay)
        if (normalizedAddress.isEmpty()) return TrustedSenderMutationResult.Invalid
        val existing = dao.getAll()
        val alreadyExists =
            existing.any {
                it.normalizedAddress == normalizedAddress ||
                    TrustedSenderMatcher.normalizeComparisonKey(it.displayAddress) == comparisonKey
            }
        if (alreadyExists) return TrustedSenderMutationResult.Duplicate
        dao.upsert(
            TrustedSenderEntity(
                trustedId = UUID.randomUUID().toString(),
                displayAddress = normalizedDisplay,
                normalizedAddress = normalizedAddress,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            ),
        )
        return TrustedSenderMutationResult.Success
    }

    private suspend fun addTrustedSenderLegacy(
        normalizedDisplay: String,
        comparisonKey: String,
        nowEpochMillis: Long,
    ): TrustedSenderMutationResult {
        val current = getTrustedSenders()
        if (current.any { TrustedSenderMatcher.normalizeComparisonKey(it) == comparisonKey }) {
            return TrustedSenderMutationResult.Duplicate
        }
        val updated = (current + normalizedDisplay).sortedBy { it.lowercase(Locale.ROOT) }
        persistLegacy(updated, nowEpochMillis)
        return TrustedSenderMutationResult.Success
    }

    suspend fun removeTrustedSender(
        rawSender: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): TrustedSenderMutationResult {
        val comparisonKey = TrustedSenderMatcher.normalizeComparisonKey(rawSender)
        return runCatching {
            val dao = trustedSenderDao
            if (dao != null) {
                removeTrustedSenderWithDao(dao, rawSender, comparisonKey)
            } else {
                removeTrustedSenderLegacy(rawSender, comparisonKey, nowEpochMillis)
            }
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            TrustedSenderMutationResult.StorageError(error)
        }
    }

    private suspend fun removeTrustedSenderWithDao(
        dao: TrustedSenderDao,
        rawSender: String,
        comparisonKey: String,
    ): TrustedSenderMutationResult {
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
        if (matches.isEmpty()) return TrustedSenderMutationResult.NotFound
        dao.deleteByIds(matches.map { it.trustedId })
        return TrustedSenderMutationResult.Success
    }

    private suspend fun removeTrustedSenderLegacy(
        rawSender: String,
        comparisonKey: String,
        nowEpochMillis: Long,
    ): TrustedSenderMutationResult {
        val current = getTrustedSenders()
        val updated =
            current.filterNot {
                it == rawSender ||
                    (comparisonKey.isNotEmpty() && TrustedSenderMatcher.normalizeComparisonKey(it) == comparisonKey)
            }
        if (updated.size == current.size) return TrustedSenderMutationResult.NotFound
        persistLegacy(updated, nowEpochMillis)
        return TrustedSenderMutationResult.Success
    }

    internal suspend fun removeTrustedSendersMatchingKeys(
        candidateKeys: Set<String>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): List<String> {
        if (candidateKeys.isEmpty()) return emptyList()
        val dao = trustedSenderDao
        if (dao != null) {
            return removeTrustedSendersMatchingKeysWithDao(dao, candidateKeys)
        }
        return removeTrustedSendersMatchingKeysLegacy(candidateKeys, nowEpochMillis)
    }

    private suspend fun removeTrustedSendersMatchingKeysWithDao(
        dao: TrustedSenderDao,
        candidateKeys: Set<String>,
    ): List<String> {
        migrateLegacyMetadataIfNeeded(dao)
        val existing = dao.getAll()
        if (existing.isEmpty()) return emptyList()
        val matches =
            existing.filter { entity ->
                val trustedKey = TrustedSenderMatcher.normalizeComparisonKey(entity.displayAddress)
                trustedKey.isNotEmpty() && trustedKey in candidateKeys
            }
        if (matches.isEmpty()) return emptyList()
        dao.deleteByIds(matches.map { it.trustedId })
        return matches.map { it.displayAddress }.sortedBy { it.lowercase(Locale.ROOT) }
    }

    private suspend fun removeTrustedSendersMatchingKeysLegacy(
        candidateKeys: Set<String>,
        nowEpochMillis: Long,
    ): List<String> {
        val current = getTrustedSenders()
        if (current.isEmpty()) return emptyList()
        val removed = mutableListOf<String>()
        val remaining = ArrayList<String>(current.size)
        for (entry in current) {
            val trustedKey = TrustedSenderMatcher.normalizeComparisonKey(entry)
            if (trustedKey.isNotEmpty() && trustedKey in candidateKeys) {
                removed.add(entry)
            } else {
                remaining.add(entry)
            }
        }
        if (removed.isEmpty()) return emptyList()
        persistLegacy(remaining, nowEpochMillis)
        return removed
    }

    internal suspend fun mergeTrustedSenders(
        senders: List<String>,
        nowEpochMillis: Long = System.currentTimeMillis(),
        existingEntityFilter: ((TrustedSenderEntity) -> Boolean)? = null,
        existingLegacyFilter: ((String) -> Boolean)? = null,
    ): Int {
        if (senders.isEmpty()) return 0
        val dao = trustedSenderDao
        if (dao != null) {
            return mergeTrustedSendersWithDao(dao, senders, nowEpochMillis, existingEntityFilter)
        }
        val current = getTrustedSenders()
        val visibleExisting = existingLegacyFilter?.let { filter -> current.filter(filter) } ?: current
        val existingComparison =
            visibleExisting.mapTo(HashSet(visibleExisting.size)) { TrustedSenderMatcher.normalizeComparisonKey(it) }
        val additions = mutableListOf<String>()
        for (raw in senders) {
            val candidate = BlocklistTransferCodec.normalizeTrustedSender(raw) ?: continue
            if (existingComparison.add(candidate.comparisonKey)) {
                additions.add(candidate.displayAddress)
            }
        }
        if (additions.isNotEmpty()) {
            val updated = (current + additions).sortedBy { it.lowercase(Locale.ROOT) }
            persistLegacy(updated, nowEpochMillis)
        }
        return additions.size
    }

    private suspend fun mergeTrustedSendersWithDao(
        dao: TrustedSenderDao,
        senders: List<String>,
        nowEpochMillis: Long,
        existingEntityFilter: ((TrustedSenderEntity) -> Boolean)?,
    ): Int {
        migrateLegacyMetadataIfNeeded(dao)
        val allExisting = dao.getAll()
        val existing = existingEntityFilter?.let { filter -> allExisting.filter(filter) } ?: allExisting
        val existingNormalized = existing.mapTo(HashSet(existing.size)) { it.normalizedAddress }
        val existingComparison =
            existing.mapTo(HashSet(existing.size)) {
                TrustedSenderMatcher.normalizeComparisonKey(it.displayAddress)
            }
        val hiddenNormalized =
            if (existingEntityFilter != null) {
                allExisting.filterNot(existingEntityFilter).mapTo(HashSet()) { it.normalizedAddress }
            } else {
                emptySet()
            }
        val newEntities = mutableListOf<TrustedSenderEntity>()
        for (raw in senders) {
            val candidate = BlocklistTransferCodec.normalizeTrustedSender(raw) ?: continue
            if (candidate.normalizedAddress in existingNormalized ||
                candidate.comparisonKey in existingComparison ||
                candidate.normalizedAddress in hiddenNormalized
            ) {
                continue
            }
            existingNormalized.add(candidate.normalizedAddress)
            existingComparison.add(candidate.comparisonKey)
            newEntities.add(
                TrustedSenderEntity(
                    trustedId = UUID.randomUUID().toString(),
                    displayAddress = candidate.displayAddress,
                    normalizedAddress = candidate.normalizedAddress,
                    createdAtEpochMillis = nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                ),
            )
        }
        if (newEntities.isNotEmpty()) {
            dao.upsertAll(newEntities)
        }
        return newEntities.size
    }

    internal suspend fun replaceTrustedSenders(
        senders: List<String>,
        nowEpochMillis: Long = System.currentTimeMillis(),
        preserveExistingEntity: ((TrustedSenderEntity) -> Boolean)? = null,
        preserveExistingLegacyDisplay: ((String) -> Boolean)? = null,
    ): Int {
        val deduped = deduplicateIncomingTrustedSenders(senders)
        val dao = trustedSenderDao
        if (dao != null) {
            return replaceTrustedSendersWithDao(
                dao = dao,
                deduped = deduped,
                nowEpochMillis = nowEpochMillis,
                preserveExistingEntity = preserveExistingEntity,
            )
        }
        val preservedLegacy =
            preserveExistingLegacyDisplay
                ?.let { predicate ->
                    getTrustedSenders().filter(predicate)
                }.orEmpty()
        val preservedKeys =
            preservedLegacy.mapTo(HashSet(preservedLegacy.size)) { TrustedSenderMatcher.normalizeComparisonKey(it) }
        val appliedDisplays =
            deduped
                .filterNot { it.comparisonKey in preservedKeys }
                .map { it.displayAddress }
        val combined = (preservedLegacy + appliedDisplays).sortedBy { it.lowercase(Locale.ROOT) }
        persistLegacy(combined, nowEpochMillis)
        return appliedDisplays.size
    }

    private fun deduplicateIncomingTrustedSenders(senders: List<String>): List<ImportedTrustedSenderCandidate> {
        val deduped = mutableListOf<ImportedTrustedSenderCandidate>()
        val seenNormalized = HashSet<String>(senders.size)
        val seenComparison = HashSet<String>(senders.size)
        for (raw in senders) {
            val candidate = BlocklistTransferCodec.normalizeTrustedSender(raw) ?: continue
            if (candidate.normalizedAddress !in seenNormalized && candidate.comparisonKey !in seenComparison) {
                seenNormalized.add(candidate.normalizedAddress)
                seenComparison.add(candidate.comparisonKey)
                deduped.add(candidate)
            }
        }
        return deduped
    }

    private suspend fun replaceTrustedSendersWithDao(
        dao: TrustedSenderDao,
        deduped: List<ImportedTrustedSenderCandidate>,
        nowEpochMillis: Long,
        preserveExistingEntity: ((TrustedSenderEntity) -> Boolean)?,
    ): Int {
        migrateLegacyMetadataIfNeeded(dao)
        if (preserveExistingEntity == null) {
            val entities = deduped.map { candidate -> candidate.toEntity(nowEpochMillis) }
            dao.replaceAll(entities)
            return entities.size
        }
        val existing = dao.getAll()
        val (preserved, deletable) = existing.partition(preserveExistingEntity)
        val preservedNormalized = preserved.mapTo(HashSet(preserved.size)) { it.normalizedAddress }
        val preservedComparison =
            preserved.mapTo(HashSet(preserved.size)) {
                TrustedSenderMatcher.normalizeComparisonKey(it.displayAddress)
            }
        val entities =
            deduped
                .filterNot { candidate ->
                    candidate.normalizedAddress in preservedNormalized ||
                        candidate.comparisonKey in preservedComparison
                }.map { candidate -> candidate.toEntity(nowEpochMillis) }
        val deletableIds = deletable.map { it.trustedId }
        if (deletableIds.isNotEmpty()) {
            dao.deleteByIds(deletableIds)
        }
        if (entities.isNotEmpty()) {
            dao.upsertAll(entities)
        }
        return entities.size
    }

    private fun ImportedTrustedSenderCandidate.toEntity(nowEpochMillis: Long): TrustedSenderEntity =
        TrustedSenderEntity(
            trustedId = UUID.randomUUID().toString(),
            displayAddress = displayAddress,
            normalizedAddress = normalizedAddress,
            createdAtEpochMillis = nowEpochMillis,
            updatedAtEpochMillis = nowEpochMillis,
        )

    private suspend fun migrateLegacyMetadataIfNeeded(dao: TrustedSenderDao) {
        if (legacyMigrationCompleted.get()) return
        migrationMutex.withLock {
            if (legacyMigrationCompleted.get()) return
            val legacyEntity = appMetadataDao?.getByKey(KEY_TRUSTED_SENDERS)
            if (legacyEntity != null) {
                val legacySenders = decodeList(legacyEntity.metadataValue)
                if (legacySenders.isNotEmpty()) {
                    val now = legacyEntity.updatedAtEpochMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
                    val created = legacyEntity.createdAtEpochMillis.takeIf { it > 0L } ?: now
                    val existingNormalized = dao.getAll().mapTo(HashSet()) { it.normalizedAddress }
                    val entitiesToInsert = mutableListOf<TrustedSenderEntity>()
                    legacySenders.forEach { display ->
                        val normalized = BlockRuleMatcher.normalizeTrustedSenderAddress(display)
                        if (normalized.isNotEmpty() && existingNormalized.add(normalized)) {
                            entitiesToInsert.add(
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
                    if (entitiesToInsert.isNotEmpty()) {
                        dao.upsertAll(entitiesToInsert)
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
            dao.upsertValue(
                key = KEY_TRUSTED_SENDERS,
                value = encoded,
                nowMillis = nowEpochMillis,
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
