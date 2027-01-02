package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Immutable point-in-time union of `vaulted_thread_rule` rows and pre-registered Private Vault
 * contact addresses from [VaultPreRegisteredContactsStore].
 *
 * [vaultedThreadsById] and [vaultedThreadIds] include only real provider threads (`threadId > 0L`)
 * so legacy `thread_id <= 0` sentinel rows can never collide across unrelated direct-chat contacts,
 * while their normalized addresses are still preserved in [vaultedNormalizedAddresses].
 */
data class VaultMembershipSnapshot(
    val vaultedThreads: List<VaultedThreadEntity> = emptyList(),
    val vaultedThreadsById: Map<Long, VaultedThreadEntity> = emptyMap(),
    val vaultedThreadIds: Set<Long> = emptySet(),
    val vaultedNormalizedAddresses: Set<String> = emptySet(),
) {
    val isEmpty: Boolean
        get() = vaultedThreadIds.isEmpty() && vaultedNormalizedAddresses.isEmpty()

    fun isVaulted(
        threadId: Long?,
        address: String?,
    ): Boolean {
        if (threadId != null && threadId > 0L && threadId in vaultedThreadIds) {
            return true
        }
        val normalized = SenderAddressNormalizer.DEFAULT.normalize(address)
        return normalized.isNotEmpty() && normalized in vaultedNormalizedAddresses
    }

    fun isVaulted(
        threadId: Long?,
        normalizedSenderKey: String?,
        senderAddress: String?,
    ): Boolean {
        if (isEmpty) return false
        return isVaulted(threadId = threadId, address = normalizedSenderKey) ||
            isVaulted(threadId = null, address = senderAddress)
    }

    companion object {
        val EMPTY = VaultMembershipSnapshot()
    }
}

/**
 * Shared Private Vault membership resolver that unions `vaulted_thread_rule` ([VaultTrashDao])
 * with pre-registered direct-chat contacts ([VaultPreRegisteredContactsStore]) without requiring
 * any Room schema migration.
 */
@Singleton
@Suppress("TooManyFunctions")
class VaultMembershipResolver private constructor(
    private val vaultTrashDao: VaultTrashDao,
    private val preRegisteredContactsStore: VaultPreRegisteredContactsStore?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Int,
) {
    @Inject
    constructor(
        vaultTrashDao: VaultTrashDao,
        preRegisteredContactsStore: VaultPreRegisteredContactsStore,
    ) : this(
        vaultTrashDao = vaultTrashDao,
        preRegisteredContactsStore = preRegisteredContactsStore,
        internalMarker = 0,
    )

    constructor(
        vaultTrashDao: VaultTrashDao,
        appMetadataDao: AppMetadataDao?,
    ) : this(
        vaultTrashDao = vaultTrashDao,
        preRegisteredContactsStore = appMetadataDao?.let(::VaultPreRegisteredContactsStore),
        internalMarker = 0,
    )

    /**
     * Point lookup checking whether [threadId] (`> 0L`) or [address] belongs to Private Vault
     * via either `vaulted_thread_rule` or [VaultPreRegisteredContactsStore].
     *
     * When [failClosed] is `true`, database or JSON decode failures return `true` so callers
     * suppress public notifications, quarantine, and auto-replies safely.
     * [CancellationException] is always rethrown.
     */
    @Suppress("TooGenericExceptionCaught")
    suspend fun isThreadOrAddressVaulted(
        threadId: Long?,
        address: String?,
        failClosed: Boolean = true,
    ): Boolean =
        try {
            isThreadOrAddressVaultedStrict(threadId = threadId, address = address)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (failClosed) true else throw t
        }

    /**
     * Strict point lookup that throws on database or JSON decode errors so callers such as
     * outbound custody can distinguish lookup failures from confirmed vaulted/public states.
     */
    @Suppress("ReturnCount")
    suspend fun isThreadOrAddressVaultedStrict(
        threadId: Long?,
        address: String?,
    ): Boolean {
        val validThreadId = threadId?.takeIf { it > 0L }
        val candidateKeys = buildVaultedAddressCandidateKeys(address)
        if (validThreadId == null && candidateKeys.isEmpty()) return false
        if (
            vaultTrashDao.isThreadOrNormalizedAddressesVaulted(
                threadId = validThreadId,
                normalizedAddressKeys = candidateKeys,
            )
        ) {
            return true
        }
        val normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(address)
        if (normalizedAddress.isEmpty() || preRegisteredContactsStore == null) {
            return false
        }
        return normalizedAddress in preRegisteredContactsStore.getNormalizedAddressesStrict()
    }

    /**
     * Multi-recipient point lookup (supporting comma- or semicolon-delimited MMS recipient
     * summaries) checking both `vaulted_thread_rule` and [VaultPreRegisteredContactsStore].
     */
    @Suppress("TooGenericExceptionCaught")
    suspend fun isThreadOrAddressesVaulted(
        threadId: Long?,
        recipientAddress: String?,
        failClosed: Boolean = true,
    ): Boolean =
        try {
            isThreadOrAddressesVaultedStrict(threadId = threadId, recipientAddress = recipientAddress)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (failClosed) true else throw t
        }

    @Suppress("ReturnCount")
    suspend fun isThreadOrAddressesVaultedStrict(
        threadId: Long?,
        recipientAddress: String?,
    ): Boolean {
        val validThreadId = threadId?.takeIf { it > 0L }
        val candidateKeys = buildMultiRecipientVaultedAddressCandidateKeys(recipientAddress)
        if (validThreadId == null && candidateKeys.isEmpty()) return false
        if (
            vaultTrashDao.isThreadOrNormalizedAddressesVaulted(
                threadId = validThreadId,
                normalizedAddressKeys = candidateKeys,
            )
        ) {
            return true
        }
        if (recipientAddress.isNullOrBlank() || preRegisteredContactsStore == null) {
            return false
        }
        val normalizedTokens = extractNormalizedAddressTokens(recipientAddress)
        if (normalizedTokens.isEmpty()) return false
        val preRegistered = preRegisteredContactsStore.getNormalizedAddressesStrict()
        return normalizedTokens.any { it in preRegistered }
    }

    /**
     * Checks whether [address] matches a pre-registered Private Vault contact using an
     * already-fetched `app_metadata` raw JSON string, avoiding duplicate `app_metadata` reads.
     * Throws on malformed non-blank JSON so callers can fail closed.
     */
    fun isAddressPreRegisteredStrict(
        address: String?,
        preloadedRawJson: String?,
    ): Boolean {
        val normalized = SenderAddressNormalizer.DEFAULT.normalize(address)
        if (normalized.isEmpty()) return false
        val preRegistered = VaultPreRegisteredContactsStore.decodeNormalizedAddressesStrict(preloadedRawJson)
        return normalized in preRegistered
    }

    @Suppress("ReturnCount")
    suspend fun isThreadOrNormalizedAddressesVaultedStrict(
        threadId: Long?,
        normalizedAddressKeys: Collection<String>,
    ): Boolean {
        val validThreadId = threadId?.takeIf { it > 0L }
        val candidateKeys = LinkedHashSet<String>(normalizedAddressKeys.size * 2)
        val canonicalNormalized = LinkedHashSet<String>(normalizedAddressKeys.size)
        for (rawKey in normalizedAddressKeys) {
            val normalized = SenderAddressNormalizer.DEFAULT.normalize(rawKey)
            if (normalized.isNotEmpty()) {
                canonicalNormalized += normalized
                candidateKeys += normalized
            }
            val trimmed = rawKey.trim()
            if (trimmed.isNotEmpty()) {
                candidateKeys += trimmed
            }
        }
        if (validThreadId == null && candidateKeys.isEmpty()) return false
        if (
            vaultTrashDao.isThreadOrNormalizedAddressesVaulted(
                threadId = validThreadId,
                normalizedAddressKeys = candidateKeys.toList(),
            )
        ) {
            return true
        }
        if (canonicalNormalized.isEmpty() || preRegisteredContactsStore == null) {
            return false
        }
        val preRegistered = preRegisteredContactsStore.getNormalizedAddressesStrict()
        return canonicalNormalized.any { it in preRegistered }
    }

    /**
     * Observes `vaulted_thread_rule` from [vaultTrashDao] and strict pre-registered Private Vault
     * contacts into a reactive [VaultMembershipSnapshot] stream.
     */
    fun observeSnapshot(): Flow<VaultMembershipSnapshot> = observeSnapshot(vaultTrashDao.observeAllVaultedThreads())

    /**
     * Combines an upstream `vaulted_thread_rule` flow with strict pre-registered Private Vault
     * contact observations into a reactive [VaultMembershipSnapshot] stream.
     */
    fun observeSnapshot(vaultedThreadsFlow: Flow<List<VaultedThreadEntity>>): Flow<VaultMembershipSnapshot> =
        combine(
            vaultedThreadsFlow,
            preRegisteredContactsStore?.observeNormalizedAddressesStrict() ?: flowOf(emptySet()),
        ) { vaultedThreads, preRegisteredAddresses ->
            buildSnapshot(
                vaultedThreads = vaultedThreads,
                preRegisteredAddresses = preRegisteredAddresses,
            )
        }.distinctUntilChanged()

    /**
     * Loads both `vaulted_thread_rule` and [VaultPreRegisteredContactsStore] once for a batch
     * evaluation pass. Throws on database or JSON decode errors so callers can fail closed.
     */
    suspend fun loadSnapshot(): VaultMembershipSnapshot {
        val vaultedThreads = vaultTrashDao.getAllVaultedThreads()
        val preRegisteredAddresses =
            preRegisteredContactsStore?.getNormalizedAddressesStrict().orEmpty()
        return buildSnapshot(
            vaultedThreads = vaultedThreads,
            preRegisteredAddresses = preRegisteredAddresses,
        )
    }

    /**
     * Loads `vaulted_thread_rule` once and unions it with pre-registered Private Vault contact
     * addresses decoded strictly from an already-fetched `app_metadata` JSON string, avoiding
     * duplicate `app_metadata` queries during batched privacy evaluation.
     * Throws on database or JSON decode errors so callers can fail closed.
     */
    suspend fun loadSnapshotWithPreloadedPreRegisteredJson(preloadedRawJson: String?): VaultMembershipSnapshot {
        val vaultedThreads = vaultTrashDao.getAllVaultedThreads()
        val preRegisteredAddresses =
            VaultPreRegisteredContactsStore.decodeNormalizedAddressesStrict(preloadedRawJson)
        return buildSnapshot(
            vaultedThreads = vaultedThreads,
            preRegisteredAddresses = preRegisteredAddresses,
        )
    }

    /**
     * Cleans up any legacy `thread_id <= 0` sentinel rows in `vaulted_thread_rule` by first
     * migrating each non-blank valid address into [VaultPreRegisteredContactsStore] and then
     * deleting the sentinel rows so the contact's Vault isolation is never lost.
     */
    suspend fun cleanupLegacyZeroThreadSentinelRules(
        nowMillis: Long = System.currentTimeMillis(),
        existingVaultedThreads: List<VaultedThreadEntity>? = null,
    ): Int {
        val vaultedThreads = existingVaultedThreads ?: vaultTrashDao.getAllVaultedThreads()
        val sentinelRows = vaultedThreads.filter { it.threadId <= 0L }
        if (sentinelRows.isEmpty()) return 0

        val store = preRegisteredContactsStore
        val removableThreadIds = ArrayList<Long>(sentinelRows.size)
        for (row in sentinelRows) {
            val rawAddress = row.normalizedAddressKey.trim()
            if (rawAddress.isEmpty()) {
                removableThreadIds += row.threadId
                continue
            }
            if (store == null) {
                // Cannot safely delete sentinel without a store to preserve its address.
                continue
            }
            val saved =
                store.registerContact(
                    rawAddress = rawAddress,
                    displayName = null,
                    nowMillis = row.lockedAtMillis.takeIf { it > 0L } ?: nowMillis,
                )
            if (saved.isSuccess) {
                removableThreadIds += row.threadId
            }
        }
        if (removableThreadIds.isNotEmpty()) {
            vaultTrashDao.deleteVaultedThreadsByIds(removableThreadIds.distinct())
        }
        return removableThreadIds.size
    }

    companion object {
        fun create(
            vaultTrashDao: VaultTrashDao,
            preRegisteredContactsStore: VaultPreRegisteredContactsStore?,
        ): VaultMembershipResolver =
            VaultMembershipResolver(
                vaultTrashDao = vaultTrashDao,
                preRegisteredContactsStore = preRegisteredContactsStore,
                internalMarker = 0,
            )

        fun buildSnapshot(
            vaultedThreads: List<VaultedThreadEntity>,
            preRegisteredAddresses: Collection<String>,
        ): VaultMembershipSnapshot {
            val threadsById = LinkedHashMap<Long, VaultedThreadEntity>(vaultedThreads.size)
            val threadIds = HashSet<Long>(vaultedThreads.size)
            val addresses = HashSet<String>(vaultedThreads.size + preRegisteredAddresses.size)
            for (rule in vaultedThreads) {
                if (rule.threadId > 0L) {
                    threadsById[rule.threadId] = rule
                    threadIds += rule.threadId
                }
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(rule.normalizedAddressKey)
                if (normalized.isNotEmpty()) {
                    addresses += normalized
                }
            }
            for (raw in preRegisteredAddresses) {
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(raw)
                if (normalized.isNotEmpty()) {
                    addresses += normalized
                }
            }
            return VaultMembershipSnapshot(
                vaultedThreads = vaultedThreads,
                vaultedThreadsById = threadsById,
                vaultedThreadIds = threadIds,
                vaultedNormalizedAddresses = addresses,
            )
        }

        fun buildVaultedAddressCandidateKeys(address: String?): List<String> {
            val normalized = SenderAddressNormalizer.DEFAULT.normalize(address)
            if (normalized.isEmpty()) return emptyList()
            val trimmed = address.orEmpty().trim()
            return if (trimmed.isNotEmpty() && trimmed != normalized) {
                listOf(normalized, trimmed)
            } else {
                listOf(normalized)
            }
        }

        fun buildMultiRecipientVaultedAddressCandidateKeys(recipientAddress: String?): List<String> {
            if (recipientAddress.isNullOrBlank()) return emptyList()
            val keys = LinkedHashSet<String>()
            keys.addAll(buildVaultedAddressCandidateKeys(recipientAddress))
            for (token in recipientAddress.split(',', ';')) {
                if (token.isNotBlank()) {
                    keys.addAll(buildVaultedAddressCandidateKeys(token))
                }
            }
            return keys.toList()
        }

        fun extractNormalizedAddressTokens(recipientAddress: String?): List<String> {
            if (recipientAddress.isNullOrBlank()) return emptyList()
            val tokens = LinkedHashSet<String>()
            SenderAddressNormalizer.DEFAULT
                .normalize(recipientAddress)
                .takeIf { it.isNotEmpty() }
                ?.let(tokens::add)
            for (part in recipientAddress.split(',', ';')) {
                if (part.isNotBlank()) {
                    SenderAddressNormalizer.DEFAULT
                        .normalize(part)
                        .takeIf { it.isNotEmpty() }
                        ?.let(tokens::add)
                }
            }
            return tokens.toList()
        }
    }
}
