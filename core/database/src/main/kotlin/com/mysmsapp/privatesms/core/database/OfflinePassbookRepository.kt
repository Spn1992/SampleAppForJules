package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.YearMonth
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

data class PruneTelephonyResult(
    val prunedMessageCount: Int,
    val prunedFinancialCount: Int,
    val prunedIds: Set<String> = emptySet(),
    val nextAfterSmsId: String = "",
    val reachedEnd: Boolean = true,
)

data class PassbookDeltaCandidateMessage(
    val record: PassbookSmsRecord,
    val isBuiltInEligible: Boolean,
)

data class PassbookRebuildInputs(
    val messages: List<PassbookSmsRecord>,
    val alreadyGated: Boolean,
    val alreadyGatedSmsIds: Set<String>,
)

/**
 * Offline repository persisting derived multi-state Passbook rows, source SMS links,
 * Smart Reminders, and local user overrides in the SQLCipher-backed Room database.
 */
@Singleton
@Suppress("TooManyFunctions", "LargeClass")
class OfflinePassbookRepository {
    internal val dao: PassbookDao
    private val logger: AppLogger
    private val receiptAttachmentDao: PassbookReceiptAttachmentDao?
    private val receiptVaultCrypto: PassbookReceiptVaultCrypto?
    private val vaultMembershipResolver: VaultMembershipResolver?

    @Inject
    constructor(
        dao: PassbookDao,
        logger: AppLogger,
        receiptAttachmentDao: PassbookReceiptAttachmentDao,
        receiptVaultCrypto: PassbookReceiptVaultCrypto,
        vaultMembershipResolver: VaultMembershipResolver,
    ) {
        this.dao = dao
        this.logger = logger
        this.receiptAttachmentDao = receiptAttachmentDao
        this.receiptVaultCrypto = receiptVaultCrypto
        this.vaultMembershipResolver = vaultMembershipResolver
    }

    constructor(
        dao: PassbookDao,
        logger: AppLogger,
        receiptAttachmentDao: PassbookReceiptAttachmentDao,
        receiptVaultCrypto: PassbookReceiptVaultCrypto,
    ) {
        this.dao = dao
        this.logger = logger
        this.receiptAttachmentDao = receiptAttachmentDao
        this.receiptVaultCrypto = receiptVaultCrypto
        this.vaultMembershipResolver = null
    }

    constructor(
        dao: PassbookDao,
        logger: AppLogger,
        vaultMembershipResolver: VaultMembershipResolver? = null,
    ) {
        this.dao = dao
        this.logger = logger
        this.receiptAttachmentDao = null
        this.receiptVaultCrypto = null
        this.vaultMembershipResolver = vaultMembershipResolver
    }

    constructor(
        dao: PassbookDao,
        vaultMembershipResolver: VaultMembershipResolver?,
    ) : this(dao, PrivacySafeLogger(), vaultMembershipResolver)

    constructor(dao: PassbookDao) : this(dao, PrivacySafeLogger(), null)

    fun observeAllMessages(): Flow<List<PassbookSmsRecord>> =
        combine(dao.observeAllMessages(), observeVaultSnapshotOrFailClosed()) { entities, vaultSnapshot ->
            if (vaultSnapshot == null) {
                emptyList()
            } else {
                filterVaultedEntities(entities, vaultSnapshot).map { it.toDomain() }
            }
        }

    fun observeAccounts(): Flow<List<FinancialAccountRef>> =
        dao.observeAccounts().distinctUntilChanged().map { list -> list.map { it.toDomain() } }

    fun observeTransactions(): Flow<List<FinancialTransaction>> = dao.observeTransactions().map { list -> list.map { it.toDomain() } }

    fun observeTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<FinancialTransaction>> =
        dao
            .observeTransactionsInWindow(
                startInclusiveMillis = startInclusiveMillis,
                endExclusiveMillis = endExclusiveMillis,
            ).distinctUntilChanged()
            .map { list -> list.map { it.toDomain() } }

    fun observeCreditCardCycleTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<FinancialTransaction>> =
        dao
            .observeCreditCardCycleTransactionsInWindow(
                startInclusiveMillis = startInclusiveMillis,
                endExclusiveMillis = endExclusiveMillis,
            ).distinctUntilChanged()
            .map { list -> list.map { it.toDomain() } }

    fun observeRecurringCadenceHistoryInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<RecurringCadenceDebitProjection>> =
        dao
            .observeRecurringCadenceHistoryInWindow(
                startInclusiveMillis = startInclusiveMillis,
                endExclusiveMillis = endExclusiveMillis,
            ).distinctUntilChanged()

    fun observeActiveMandates(): Flow<List<FinancialTransaction>> =
        dao.observeActiveMandates().distinctUntilChanged().map { list -> list.map { it.toDomain() } }

    fun observeTransactionTimeBounds(): Flow<Pair<Long?, Long?>> =
        dao
            .observeTransactionTimeBounds()
            .map { bounds -> bounds.minTimestampMillis to bounds.maxTimestampMillis }
            .distinctUntilChanged()

    fun observeDistinctTransactionYearMonths(): Flow<List<YearMonth>> =
        dao
            .observeDistinctTransactionYearMonths()
            .map { rawMonths ->
                rawMonths.mapNotNull { value ->
                    try {
                        YearMonth.parse(value)
                    } catch (_: DateTimeParseException) {
                        null
                    }
                }
            }.distinctUntilChanged()

    suspend fun getTransactionById(transactionId: String): FinancialTransaction? = dao.getTransactionById(transactionId)?.toDomain()

    fun observeReminders(): Flow<List<SmartReminderItem>> =
        dao.observeReminders().distinctUntilChanged().map { list -> list.map { it.toDomain() } }

    suspend fun getSmsById(smsId: String): PassbookSmsRecord? {
        val vaultSnapshot = loadVaultSnapshotOrFailClosed() ?: return null
        return dao
            .getSmsById(smsId)
            ?.takeUnless { entity ->
                vaultSnapshot.isVaulted(threadId = null, address = entity.senderAddress)
            }?.toDomain()
    }

    suspend fun getSmsByIds(smsIds: Collection<String>): List<PassbookSmsRecord> {
        val distinctIds = smsIds.filter { it.isNotBlank() }.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        val vaultSnapshot = loadVaultSnapshotOrFailClosed() ?: return emptyList()
        return filterVaultedEntities(dao.getSmsByIds(distinctIds), vaultSnapshot).map { it.toDomain() }
    }

    fun observeSmsById(smsId: String): Flow<PassbookSmsRecord?> =
        combine(dao.observeSmsById(smsId), observeVaultSnapshotOrFailClosed()) { entity, vaultSnapshot ->
            if (vaultSnapshot == null || entity == null) {
                null
            } else if (vaultSnapshot.isVaulted(threadId = null, address = entity.senderAddress)) {
                null
            } else {
                entity.toDomain()
            }
        }

    fun searchMessages(query: String): Flow<List<PassbookSmsRecord>> = searchMessages(query, PassbookDao.DEFAULT_SEARCH_LIMIT)

    fun searchMessages(
        query: String,
        limit: Int,
    ): Flow<List<PassbookSmsRecord>> {
        val effectiveLimit = limit.coerceAtLeast(1)
        val trimmed = query.trim()
        val source =
            if (trimmed.isEmpty()) {
                dao.observeRecentMessages(effectiveLimit)
            } else {
                dao.searchMessages(trimmed, effectiveLimit)
            }
        return combine(source, observeVaultSnapshotOrFailClosed()) { entities, vaultSnapshot ->
            if (vaultSnapshot == null) {
                emptyList()
            } else {
                filterVaultedEntities(entities, vaultSnapshot).map { it.toDomain() }
            }
        }
    }

    fun observeMessagesBySender(senderAddress: String): Flow<List<PassbookSmsRecord>> =
        combine(dao.observeMessagesBySender(senderAddress), observeVaultSnapshotOrFailClosed()) { entities, vaultSnapshot ->
            if (vaultSnapshot == null || vaultSnapshot.isVaulted(threadId = null, address = senderAddress)) {
                emptyList()
            } else {
                filterVaultedEntities(entities, vaultSnapshot).map { it.toDomain() }
            }
        }

    suspend fun getAllMessagesSnapshot(): List<PassbookSmsRecord> {
        val vaultSnapshot = loadVaultSnapshotOrFailClosed() ?: return emptyList()
        return filterVaultedEntities(dao.getAllMessagesSnapshot(), vaultSnapshot).map { it.toDomain() }
    }

    suspend fun getRecentMessagesSnapshot(limit: Int): List<PassbookSmsRecord> {
        val effectiveLimit = limit.coerceAtLeast(1)
        val vaultSnapshot = loadVaultSnapshotOrFailClosed() ?: return emptyList()
        return filterVaultedEntities(dao.getRecentMessagesSnapshot(effectiveLimit), vaultSnapshot).map { it.toDomain() }
    }

    suspend fun getDistinctSenderAddresses(): List<String> {
        val vaultSnapshot = loadVaultSnapshotOrFailClosed() ?: return emptyList()
        val senders = dao.getDistinctSenderAddresses()
        if (vaultSnapshot.isEmpty) return senders
        return senders.filterNot { sender ->
            vaultSnapshot.isVaulted(threadId = null, address = sender)
        }
    }

    suspend fun getMessagesBySenders(senders: Collection<String>): List<PassbookSmsRecord> {
        val distinctSenders = senders.filter { it.isNotBlank() }.distinct()
        if (distinctSenders.isEmpty()) return emptyList()
        val vaultSnapshot = loadVaultSnapshotOrFailClosed() ?: return emptyList()
        val allowedSenders =
            if (vaultSnapshot.isEmpty) {
                distinctSenders
            } else {
                distinctSenders.filterNot { sender ->
                    vaultSnapshot.isVaulted(threadId = null, address = sender)
                }
            }
        if (allowedSenders.isEmpty()) return emptyList()
        val entities =
            if (allowedSenders.size <= DEFAULT_QUERY_CHUNK_SIZE) {
                dao.getMessagesBySenders(allowedSenders)
            } else {
                allowedSenders
                    .chunked(DEFAULT_QUERY_CHUNK_SIZE)
                    .flatMap { chunk -> dao.getMessagesBySenders(chunk) }
                    .sortedByDescending { it.timestampEpochMillis }
            }
        return filterVaultedEntities(entities, vaultSnapshot).map { it.toDomain() }
    }

    suspend fun getFinancialEligibleMessagesSnapshot(): List<PassbookSmsRecord> {
        val vaultSnapshot = loadVaultSnapshotOrFailClosed() ?: return emptyList()
        return filterVaultedEntities(dao.getFinancialEligibleMessagesSnapshot(), vaultSnapshot).map { it.toDomain() }
    }

    private fun observeVaultSnapshotOrFailClosed(): Flow<VaultMembershipSnapshot?> {
        val resolver = vaultMembershipResolver ?: return flowOf(VaultMembershipSnapshot.EMPTY)
        return resolver
            .observeSnapshot()
            .map<VaultMembershipSnapshot, VaultMembershipSnapshot?> { it }
            .catch { throwable ->
                if (throwable is CancellationException) throw throwable
                logger.warn("OfflinePassbookRepository", "passbook_vault_membership_observe_failed fail_closed=true")
                emit(null)
            }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun loadVaultSnapshotOrFailClosed(): VaultMembershipSnapshot? {
        val resolver = vaultMembershipResolver ?: return VaultMembershipSnapshot.EMPTY
        return try {
            resolver.loadSnapshot()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            logger.warn("OfflinePassbookRepository", "passbook_vault_membership_load_failed fail_closed=true")
            null
        }
    }

    private fun filterVaultedEntities(
        entities: List<SmsMessageMetaEntity>,
        vaultSnapshot: VaultMembershipSnapshot,
    ): List<SmsMessageMetaEntity> {
        if (vaultSnapshot.isEmpty || entities.isEmpty()) return entities
        return entities.filterNot { entity ->
            vaultSnapshot.isVaulted(threadId = null, address = entity.senderAddress)
        }
    }

    suspend fun getFinancialEligibleMessagesByIds(smsIds: Collection<String>): List<PassbookSmsRecord> {
        val distinctIds = smsIds.filter { it.isNotBlank() }.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        val vaultSnapshot = loadVaultSnapshotOrFailClosed() ?: return emptyList()
        val entities =
            distinctIds
                .chunked(DEFAULT_QUERY_CHUNK_SIZE)
                .flatMap { chunk -> dao.getFinancialEligibleMessagesByIds(chunk) }
        return filterVaultedEntities(entities, vaultSnapshot)
            .sortedByDescending { it.timestampEpochMillis }
            .map { it.toDomain() }
    }

    suspend fun getPassbookDeltaCandidateMessagesByIds(smsIds: Collection<String>): List<PassbookDeltaCandidateMessage> {
        val distinctIds = smsIds.filter { it.isNotBlank() }.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        val vaultSnapshot = loadVaultSnapshotOrFailClosed() ?: return emptyList()
        val projections =
            distinctIds
                .chunked(DEFAULT_QUERY_CHUNK_SIZE)
                .flatMap { chunk -> dao.getPassbookDeltaCandidateMessagesByIds(chunk) }
        val filtered =
            if (vaultSnapshot.isEmpty || projections.isEmpty()) {
                projections
            } else {
                projections.filterNot { projection ->
                    vaultSnapshot.isVaulted(threadId = null, address = projection.message.senderAddress)
                }
            }
        return filtered
            .sortedByDescending { it.message.timestampEpochMillis }
            .map { projection ->
                PassbookDeltaCandidateMessage(
                    record = projection.message.toDomain(),
                    isBuiltInEligible = projection.passbookEligible != 0,
                )
            }
    }

    suspend fun loadPassbookRebuildInputs(
        hasActiveCustomSmsRules: Boolean,
        matchesCustomSmsRuleSender: (String) -> Boolean,
    ): PassbookRebuildInputs {
        val vaultSnapshot =
            loadVaultSnapshotOrFailClosed()
                ?: return PassbookRebuildInputs(
                    messages = emptyList(),
                    alreadyGated = true,
                    alreadyGatedSmsIds = emptySet(),
                )
        val financialMessages =
            filterVaultedEntities(dao.getFinancialEligibleMessagesSnapshot(), vaultSnapshot)
                .map { it.toDomain() }
        if (!hasActiveCustomSmsRules) {
            return PassbookRebuildInputs(
                messages = financialMessages,
                alreadyGated = true,
                alreadyGatedSmsIds = emptySet(),
            )
        }
        val byId = LinkedHashMap<String, PassbookSmsRecord>(financialMessages.size)
        val gatedIds = HashSet<String>(financialMessages.size)
        for (msg in financialMessages) {
            byId[msg.smsId] = msg
            gatedIds.add(msg.smsId)
        }
        appendCustomRuleRebuildCandidates(
            byId = byId,
            vaultSnapshot = vaultSnapshot,
            matchesCustomSmsRuleSender = matchesCustomSmsRuleSender,
        )
        return PassbookRebuildInputs(
            messages = byId.values.toList(),
            alreadyGated = false,
            alreadyGatedSmsIds = gatedIds,
        )
    }

    private suspend fun appendCustomRuleRebuildCandidates(
        byId: LinkedHashMap<String, PassbookSmsRecord>,
        vaultSnapshot: VaultMembershipSnapshot,
        matchesCustomSmsRuleSender: (String) -> Boolean,
    ) {
        val matchedSenders =
            dao
                .getDistinctSenderAddresses()
                .filter { sender ->
                    (vaultSnapshot.isEmpty || !vaultSnapshot.isVaulted(threadId = null, address = sender)) &&
                        matchesCustomSmsRuleSender(sender)
                }
        if (matchedSenders.isEmpty()) return
        val entities =
            if (matchedSenders.size <= DEFAULT_QUERY_CHUNK_SIZE) {
                dao.getMessagesBySenders(matchedSenders)
            } else {
                matchedSenders
                    .chunked(DEFAULT_QUERY_CHUNK_SIZE)
                    .flatMap { chunk -> dao.getMessagesBySenders(chunk) }
                    .sortedByDescending { it.timestampEpochMillis }
            }
        for (entity in filterVaultedEntities(entities, vaultSnapshot)) {
            val msg = entity.toDomain()
            if (msg.smsId !in byId && matchesCustomSmsRuleSender(msg.senderAddress)) {
                byId[msg.smsId] = msg
            }
        }
    }

    suspend fun findPreviouslyFinancialSmsIds(
        smsIds: Collection<String>,
        financialCategory: String = FINANCIAL_CATEGORY_NAME,
    ): Set<String> {
        val distinctIds = smsIds.filter { it.isNotBlank() }.distinct()
        if (distinctIds.isEmpty()) return emptySet()
        val requestedIdSet = distinctIds.toHashSet()
        val matched = HashSet<String>()
        for (chunk in distinctIds.chunked(DEFAULT_QUERY_CHUNK_SIZE)) {
            for (pair in dao.getTransactionSourceSmsIdPairsBySmsIds(chunk)) {
                if (pair.sourceSmsId in requestedIdSet) {
                    matched.add(pair.sourceSmsId)
                }
                val pairedId = pair.pairedSourceSmsId
                if (pairedId != null && pairedId in requestedIdSet) {
                    matched.add(pairedId)
                }
            }
            matched.addAll(dao.getReminderSourceSmsIdsBySmsIds(chunk))
            val remainingInChunk = chunk.filter { it !in matched }
            if (remainingInChunk.isNotEmpty()) {
                matched.addAll(dao.getSmsIdsByIdsAndCategory(remainingInChunk, financialCategory))
            }
        }
        return matched
    }

    suspend fun getTransactionsByRrns(rrns: Collection<String>): List<FinancialTransaction> {
        val distinctRrns = rrns.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct()
        if (distinctRrns.isEmpty()) return emptyList()
        return distinctRrns
            .chunked(DEFAULT_QUERY_CHUNK_SIZE)
            .flatMap { chunk -> dao.getTransactionsByRrns(chunk) }
            .sortedBy { it.occurredAtEpochMillis }
            .map { it.toDomain() }
    }

    suspend fun getInternalTransferBankTransactionsInWindow(
        minTimestampMillis: Long,
        maxTimestampMillis: Long,
    ): List<FinancialTransaction> {
        if (minTimestampMillis > maxTimestampMillis) return emptyList()
        return dao
            .getInternalTransferBankTransactionsInWindow(
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
            ).map { it.toDomain() }
    }

    suspend fun getInternalTransferBankTransactionsByCounterpartyLast4(
        counterpartyLast4Values: Collection<String>,
    ): List<FinancialTransaction> {
        val distinctLast4 = counterpartyLast4Values.filter { it.isNotBlank() }.distinct()
        if (distinctLast4.isEmpty()) return emptyList()
        return distinctLast4
            .chunked(DEFAULT_QUERY_CHUNK_SIZE)
            .flatMap { chunk -> dao.getInternalTransferBankTransactionsByCounterpartyLast4(chunk) }
            .sortedBy { it.occurredAtEpochMillis }
            .map { it.toDomain() }
    }

    suspend fun getInternalTransferBankCandidates(
        deltaTimestampsMillis: Collection<Long>,
        counterpartyLast4Values: Collection<String> = emptyList(),
        windowMillis: Long = FORTY_EIGHT_HOURS_MS,
    ): List<FinancialTransaction> {
        val byId = LinkedHashMap<String, FinancialTransaction>()
        for ((minTs, maxTs) in mergeTimeWindows(deltaTimestampsMillis, windowMillis)) {
            for (txn in getInternalTransferBankTransactionsInWindow(minTs, maxTs)) {
                byId[txn.id] = txn
            }
        }
        for (txn in getInternalTransferBankTransactionsByCounterpartyLast4(counterpartyLast4Values)) {
            byId[txn.id] = txn
        }
        return byId.values.sortedBy { it.occurredAtEpochMillis }
    }

    suspend fun getOpenUpcomingMandates(): List<FinancialTransaction> = dao.getOpenUpcomingMandates().map { it.toDomain() }

    suspend fun getReconcilableUpcomingMandates(): List<FinancialTransaction> = dao.getReconcilableUpcomingMandates().map { it.toDomain() }

    suspend fun getMaxPersistedTransactionTimestampMillis(excludeSourceSmsIds: Collection<String> = emptyList()): Long {
        val distinctExcluded = excludeSourceSmsIds.filter { it.isNotBlank() }.distinct()
        return if (distinctExcluded.isEmpty() || distinctExcluded.size > DEFAULT_QUERY_CHUNK_SIZE) {
            dao.getMaxTransactionTimestampMillis()
        } else {
            dao.getMaxTransactionTimestampExcludingSourceSmsIds(distinctExcluded)
        }
    }

    suspend fun getTransactionsByAccountIds(accountIds: Collection<String>): List<FinancialTransaction> {
        val distinctAccountIds = accountIds.filter { it.isNotBlank() }.distinct()
        if (distinctAccountIds.isEmpty()) return emptyList()
        return distinctAccountIds
            .chunked(DEFAULT_QUERY_CHUNK_SIZE)
            .flatMap { chunk -> dao.getTransactionsByAccountIds(chunk) }
            .sortedBy { it.occurredAtEpochMillis }
            .map { it.toDomain() }
    }

    suspend fun getAccountsByIds(accountIds: Collection<String>): List<FinancialAccountRef> {
        val distinctAccountIds = accountIds.filter { it.isNotBlank() }.distinct()
        if (distinctAccountIds.isEmpty()) return emptyList()
        return distinctAccountIds
            .chunked(DEFAULT_QUERY_CHUNK_SIZE)
            .flatMap { chunk -> dao.getAccountsByIds(chunk) }
            .map { it.toDomain() }
    }

    suspend fun getUserOverridesSnapshot(): Map<String, UserTransactionOverride> =
        dao.getOverridesSnapshot().associate { entity -> entity.transactionId to entity.toDomain() }

    suspend fun getUserOverridesByTransactionIds(transactionIds: Collection<String>): Map<String, UserTransactionOverride> {
        val distinctIds = transactionIds.filter { it.isNotBlank() }.distinct()
        if (distinctIds.isEmpty()) return emptyMap()
        return dao.getOverridesByTransactionIds(distinctIds).associate { entity ->
            entity.transactionId to entity.toDomain()
        }
    }

    suspend fun deleteMessagesByIds(smsIds: List<String>): Int {
        cleanupReceiptsForSourceSmsIds(smsIds)
        return dao.deleteMessagesAndDerivedByIds(smsIds)
    }

    suspend fun getSuppressedPassbookSmsIds(): Set<String> = dao.getAllSuppressedPassbookSmsIds().toSet()

    suspend fun pruneHiddenSuppressedMessages(): Int {
        if (receiptAttachmentDao != null) {
            val hiddenIds = dao.getHiddenSuppressedSmsIds()
            cleanupReceiptsForSourceSmsIds(hiddenIds)
        }
        return dao.pruneHiddenSuppressedMessages()
    }

    /**
     * Scans stored Telephony-backed IDs (`sms:*` and `mms:*`) in keyset-paged chunks starting
     * after [afterSmsId] up to [maxPages] pages, compares each chunk against live provider IDs
     * returned by [findPresentIds], and deletes any missing rows along with their derived
     * `financial_transactions`, `smart_reminders`, and orphaned `financial_accounts`.
     *
     * Resets `nextAfterSmsId` to `""` when the last page is reached or when [findPresentIds]
     * returns `null` (probe failure) before advancing the cursor.
     */
    @Suppress("CyclomaticComplexMethod")
    suspend fun pruneMissingTelephonyIds(
        pageSize: Int = DEFAULT_RECONCILE_PAGE_SIZE,
        financialCategory: String = FINANCIAL_CATEGORY_NAME,
        afterSmsId: String = "",
        maxPages: Int = Int.MAX_VALUE,
        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
    ): PruneTelephonyResult {
        val effectivePageSize = pageSize.coerceAtLeast(1)
        val effectiveMaxPages = maxPages.coerceAtLeast(1)
        var cursor = afterSmsId
        var pagesScanned = 0
        var reachedEnd = false
        var probeFailed = false
        var totalPruned = 0
        var financialPruned = 0
        val prunedIds = LinkedHashSet<String>()

        while (pagesScanned < effectiveMaxPages) {
            val pageIds = dao.getSmsIdsPage(afterSmsId = cursor, limit = effectivePageSize)
            if (pageIds.isEmpty()) {
                reachedEnd = true
                break
            }
            val pageLastId = pageIds.last()

            val telephonyIds =
                pageIds.filter { id ->
                    id.startsWith(SMS_ID_PREFIX) || id.startsWith(MMS_ID_PREFIX)
                }
            if (telephonyIds.isNotEmpty()) {
                val presentIds = findPresentIds(telephonyIds)
                if (presentIds == null) {
                    probeFailed = true
                    break
                }
                val missingIds = telephonyIds.filter { it !in presentIds }
                if (missingIds.isNotEmpty()) {
                    financialPruned += dao.countMessagesByIdsAndCategory(missingIds, financialCategory)
                    cleanupReceiptsForSourceSmsIds(missingIds)
                    totalPruned += dao.deleteMessagesAndDerivedWithoutOrphanCleanup(missingIds)
                    prunedIds.addAll(missingIds)
                }
            }

            cursor = pageLastId
            pagesScanned += 1
            if (pageIds.size < effectivePageSize) {
                reachedEnd = true
                break
            }
        }

        if (totalPruned > 0) {
            dao.deleteOrphanedAccounts()
            logger.info(
                "passbook_telephony_pruned",
                mapOf("prunedCount" to totalPruned.toString()),
            )
        }
        val nextCursor = if (reachedEnd || probeFailed) "" else cursor
        return PruneTelephonyResult(
            prunedMessageCount = totalPruned,
            prunedFinancialCount = financialPruned,
            prunedIds = prunedIds,
            nextAfterSmsId = nextCursor,
            reachedEnd = reachedEnd,
        )
    }

    suspend fun upsertSmsMessages(
        messages: List<PassbookSmsRecord>,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (messages.isEmpty()) return
        val smsEntities =
            messages.map { sms ->
                SmsMessageMetaEntity(
                    smsId = sms.smsId,
                    senderAddress = sms.senderAddress,
                    previewBody = sms.body,
                    timestampEpochMillis = sms.timestampEpochMillis,
                    simSlot = sms.simSlot,
                    category = sms.category,
                    createdAt = nowMillis,
                    updatedAt = nowMillis,
                )
            }
        dao.upsertSmsMessages(smsEntities)
    }

    fun observeUserOverrides(): Flow<Map<String, UserTransactionOverride>> =
        dao
            .observeUserOverrides()
            .distinctUntilChanged()
            .map { list ->
                list.associate { entity -> entity.transactionId to entity.toDomain() }
            }

    suspend fun getAccountsSnapshot(): List<FinancialAccountRef> = dao.getAccountsSnapshot().map { it.toDomain() }

    suspend fun getTransactionsSnapshot(): List<FinancialTransaction> = dao.getTransactionsSnapshot().map { it.toDomain() }

    suspend fun getTransactionsInWindowSnapshot(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): List<FinancialTransaction> {
        if (startInclusiveMillis >= endExclusiveMillis) return emptyList()
        return dao
            .getTransactionsInWindowSnapshot(
                startInclusiveMillis = startInclusiveMillis,
                endExclusiveMillis = endExclusiveMillis,
            ).map { it.toDomain() }
    }

    suspend fun getRecurringCadenceHistoryInWindowSnapshot(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): List<RecurringCadenceDebitProjection> {
        if (startInclusiveMillis >= endExclusiveMillis) return emptyList()
        return dao.getRecurringCadenceHistoryInWindowSnapshot(
            startInclusiveMillis = startInclusiveMillis,
            endExclusiveMillis = endExclusiveMillis,
        )
    }

    suspend fun getActiveMandatesSnapshot(): List<FinancialTransaction> = dao.getActiveMandatesSnapshot().map { it.toDomain() }

    suspend fun deleteTransactionsBySourceSmsId(sourceSmsId: String) {
        cleanupReceiptsForSourceSmsId(sourceSmsId)
        dao.deleteTransactionsBySourceSmsId(sourceSmsId)
    }

    suspend fun deleteTransactionsBySourceSmsIds(sourceSmsIds: List<String>) {
        if (sourceSmsIds.isEmpty()) return
        for (chunk in sourceSmsIds.distinct().chunked(DEFAULT_DELETE_CHUNK_SIZE)) {
            cleanupReceiptsForSourceSmsIdChunk(chunk)
            dao.deleteTransactionsBySourceSmsIds(chunk)
        }
    }

    suspend fun deleteTransactionsByPrimarySourceSmsIds(sourceSmsIds: List<String>) {
        if (sourceSmsIds.isEmpty()) return
        for (chunk in sourceSmsIds.distinct().chunked(DEFAULT_DELETE_CHUNK_SIZE)) {
            cleanupReceiptsForSourceSmsIdChunk(chunk)
            dao.deleteTransactionsByPrimarySourceSmsIds(chunk)
        }
    }

    suspend fun pruneNonTransactionDerivedRowsByPrimarySourceSmsIds(sourceSmsIds: List<String>): List<String> {
        if (sourceSmsIds.isEmpty()) return emptyList()
        cleanupReceiptsForSourceSmsIds(sourceSmsIds)
        return dao.pruneNonTransactionDerivedRowsByPrimarySourceSmsIds(sourceSmsIds)
    }

    private suspend fun cleanupReceiptsForSourceSmsId(sourceSmsId: String) {
        if (receiptAttachmentDao == null || sourceSmsId.isBlank()) return
        val transactionIds = dao.getTransactionIdsBySourceSmsId(sourceSmsId)
        cleanupReceiptsForTransactionIds(transactionIds)
    }

    private suspend fun cleanupReceiptsForSourceSmsIds(sourceSmsIds: Collection<String>) {
        if (receiptAttachmentDao == null || sourceSmsIds.isEmpty()) return
        val distinctIds = sourceSmsIds.filter { it.isNotBlank() }.distinct()
        if (distinctIds.isEmpty()) return
        for (chunk in distinctIds.chunked(DEFAULT_DELETE_CHUNK_SIZE)) {
            cleanupReceiptsForSourceSmsIdChunk(chunk)
        }
    }

    private suspend fun cleanupReceiptsForSourceSmsIdChunk(sourceSmsIdChunk: List<String>) {
        if (receiptAttachmentDao == null || sourceSmsIdChunk.isEmpty()) return
        val transactionIds = dao.getTransactionIdsBySourceSmsIds(sourceSmsIdChunk)
        cleanupReceiptsForTransactionIds(transactionIds)
    }

    internal suspend fun cleanupReceiptsForTransactionIds(transactionIds: Collection<String>) {
        val receiptDao = receiptAttachmentDao ?: return
        if (transactionIds.isEmpty()) return
        val distinctTransactionIds = transactionIds.filter { it.isNotBlank() }.distinct()
        if (distinctTransactionIds.isEmpty()) return
        for (chunk in distinctTransactionIds.chunked(DEFAULT_DELETE_CHUNK_SIZE)) {
            val attachments = receiptDao.getByTransactionIds(chunk)
            if (attachments.isEmpty()) continue
            for (attachment in attachments) {
                receiptVaultCrypto?.deleteReceiptFile(attachment.relativeFilePath)
            }
            receiptDao.deleteByTransactionIds(chunk)
        }
    }

    suspend fun persistDerivedLedgerOnly(
        summary: MonthlyPassbookSummary,
        nowMillis: Long = System.currentTimeMillis(),
        clearExistingDerived: Boolean = true,
        pruneHiddenSuppressed: Boolean = true,
    ) {
        val (accountEntities, txnEntities, reminderEntities) = mapDerivedEntities(summary, nowMillis)
        dao.syncDerivedSnapshot(
            messages = emptyList(),
            accounts = accountEntities,
            transactions = txnEntities,
            reminders = reminderEntities,
            clearExistingDerived = clearExistingDerived,
            pruneHiddenSuppressed = pruneHiddenSuppressed,
        )
        logger.info("passbook_snapshot_persisted", mapOf("status" to "ok"))
    }

    @Suppress("LongParameterList")
    suspend fun persistDerivedLedgerDelta(
        accounts: List<FinancialAccountRef> = emptyList(),
        transactions: List<FinancialTransaction> = emptyList(),
        reminders: List<SmartReminderItem> = emptyList(),
        deletedTransactionIds: Collection<String> = emptyList(),
        deletedAccountIds: Collection<String> = emptyList(),
        deletedReminderIds: Collection<String> = emptyList(),
        obsoleteReminderLinkedTransactionIds: Collection<String> = emptyList(),
        nowMillis: Long = System.currentTimeMillis(),
        pruneHiddenSuppressed: Boolean = true,
    ) {
        dao.syncDerivedDelta(
            accounts = accounts.map { it.toEntity(nowMillis) },
            transactions = transactions.map { it.toEntity(nowMillis) },
            reminders = reminders.map { it.toEntity(nowMillis) },
            deletedTransactionIds = deletedTransactionIds.filter { it.isNotBlank() }.distinct(),
            deletedAccountIds = deletedAccountIds.filter { it.isNotBlank() }.distinct(),
            deletedReminderIds = deletedReminderIds.filter { it.isNotBlank() }.distinct(),
            obsoleteReminderLinkedTransactionIds =
                obsoleteReminderLinkedTransactionIds.filter { it.isNotBlank() }.distinct(),
            pruneHiddenSuppressed = pruneHiddenSuppressed,
        )
        logger.info("passbook_delta_persisted", mapOf("status" to "ok"))
    }

    @Suppress("LongParameterList")
    suspend fun persistComputedLedger(
        messages: List<PassbookSmsRecord>,
        summary: MonthlyPassbookSummary,
        nowMillis: Long = System.currentTimeMillis(),
        clearExistingDerived: Boolean = false,
        suppressedSmsIds: Set<String>? = null,
        pruneHiddenSuppressed: Boolean = true,
    ) {
        val smsEntities =
            messages.map { sms ->
                SmsMessageMetaEntity(
                    smsId = sms.smsId,
                    senderAddress = sms.senderAddress,
                    previewBody = sms.body,
                    timestampEpochMillis = sms.timestampEpochMillis,
                    simSlot = sms.simSlot,
                    category = sms.category,
                    createdAt = nowMillis,
                    updatedAt = nowMillis,
                )
            }

        val (accountEntities, txnEntities, reminderEntities) = mapDerivedEntities(summary, nowMillis)

        if (suppressedSmsIds == null && pruneHiddenSuppressed) {
            dao.replaceDerivedSnapshot(
                messages = smsEntities,
                accounts = accountEntities,
                transactions = txnEntities,
                reminders = reminderEntities,
                clearExistingDerived = clearExistingDerived,
            )
        } else {
            dao.replaceDerivedSnapshot(
                messages = smsEntities,
                accounts = accountEntities,
                transactions = txnEntities,
                reminders = reminderEntities,
                clearExistingDerived = clearExistingDerived,
                precomputedSuppressedIds = suppressedSmsIds,
                pruneHiddenSuppressed = pruneHiddenSuppressed,
            )
        }
        logger.info("passbook_snapshot_persisted", mapOf("status" to "ok"))
    }

    @Suppress("LongMethod")
    private fun mapDerivedEntities(
        summary: MonthlyPassbookSummary,
        nowMillis: Long,
    ): Triple<List<FinancialAccountEntity>, List<FinancialTransactionEntity>, List<SmartReminderEntity>> =
        Triple(
            summary.accounts.map { it.toEntity(nowMillis) },
            summary.allTransactions.map { it.toEntity(nowMillis) },
            summary.syncedReminders.map { it.toEntity(nowMillis) },
        )

    private fun FinancialAccountRef.toEntity(nowMillis: Long): FinancialAccountEntity =
        FinancialAccountEntity(
            accountId = accountId,
            institution = institution,
            displayName = displayName,
            accountKind = accountKind,
            last4 = last4,
            reportedBalancePaise = reportedBalancePaise,
            availableCreditLimitPaise = availableCreditLimitPaise,
            cycleUpiSpendPaise = cycleUpiSpendPaise,
            lastSmsTimestampMillis = lastSmsTimestampMillis,
            lastSmsId = lastSmsId,
            createdAt = nowMillis,
            updatedAt = nowMillis,
            totalCreditLimitPaise = totalCreditLimitPaise,
            cycleTotalSpendPaise = cycleTotalSpendPaise,
            billingCycleDay = billingCycleDay,
        )

    private fun FinancialTransaction.toEntity(nowMillis: Long): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = id,
            sourceSmsId = sourceSmsId,
            pairedSourceSmsId = pairedSourceSmsId,
            accountId = accountId,
            counterpartyAccountId = counterpartyAccountId,
            institution = institution,
            accountKind = accountKind,
            last4 = last4,
            counterpartyLast4 = counterpartyLast4,
            state = state,
            mandateStatus = mandateStatus,
            supersededByTransactionId = supersededByTransactionId,
            matchedMandateId = matchedMandateId,
            umnOrMandateRef = umnOrMandateRef,
            rrn = rrn,
            merchantRaw = merchantRaw,
            merchantNormalized = merchantNormalized,
            merchantDisplayName = merchantDisplayName,
            amountPaise = amountPaise,
            maxMandateCapPaise = maxMandateCapPaise,
            scheduledDebitEpochMillis = scheduledDebitEpochMillis,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = paymentRail,
            direction = direction,
            reportedBalanceAfterPaise = reportedBalanceAfterPaise,
            availableLimitAfterPaise = availableLimitAfterPaise,
            confidence = confidence,
            userOverridden = userOverridden,
            createdAt = nowMillis,
            updatedAt = nowMillis,
            currencyCode = currencyCode,
            parsedAmountPaise = parsedAmountPaise,
        )

    private fun SmartReminderItem.toEntity(nowMillis: Long): SmartReminderEntity =
        SmartReminderEntity(
            reminderId = reminderId,
            sourceSmsId = sourceSmsId,
            linkedTransactionId = linkedTransactionId,
            title = title,
            provider = provider,
            amountPaise = amountPaise,
            dueAtEpochMillis = dueAtEpochMillis,
            umnOrMandateRef = umnOrMandateRef,
            accountLast4 = accountLast4,
            state = state,
            createdAt = nowMillis,
            updatedAt = nowMillis,
        )

    suspend fun updateAccountCreditCardConfig(
        accountId: String,
        totalCreditLimitPaise: Long?,
        billingCycleDay: Int?,
        nowMillis: Long = System.currentTimeMillis(),
    ): Int {
        val normalizedLimit = totalCreditLimitPaise?.takeIf { it > 0L }
        val normalizedCycleDay =
            billingCycleDay?.takeIf {
                it in FinancialAccountRef.MIN_BILLING_CYCLE_DAY..FinancialAccountRef.MAX_BILLING_CYCLE_DAY
            }
        return dao.updateAccountCreditCardConfig(
            accountId = accountId,
            totalCreditLimitPaise = normalizedLimit,
            billingCycleDay = normalizedCycleDay,
            updatedAt = nowMillis,
        )
    }

    suspend fun saveUserOverride(
        transactionId: String,
        newState: FinancialTransactionState?,
        newMerchantName: String?,
        nowMillis: Long = System.currentTimeMillis(),
        overriddenAmountPaise: Long? = null,
    ) {
        dao.upsertUserOverride(
            UserTransactionOverrideEntity(
                transactionId = transactionId,
                overriddenState = newState,
                overriddenMerchantName = newMerchantName?.trim()?.takeIf { it.isNotEmpty() },
                updatedAtEpochMillis = nowMillis,
                overriddenAmountPaise = overriddenAmountPaise?.takeIf { it > 0L },
            ),
        )
        logger.info("passbook_override_saved", mapOf("overridden" to "true"))
    }

    companion object {
        const val DEFAULT_RECONCILE_PAGE_SIZE = 250
        const val DEFAULT_DELETE_CHUNK_SIZE = 200
        const val DEFAULT_QUERY_CHUNK_SIZE = 250
        const val FORTY_EIGHT_HOURS_MS: Long = 48L * 60L * 60L * 1000L
        const val FINANCIAL_CATEGORY_NAME = "TRANSACTIONS"
        private const val SMS_ID_PREFIX = "sms:"
        private const val MMS_ID_PREFIX = "mms:"

        internal fun mergeTimeWindows(
            timestampsMillis: Collection<Long>,
            windowMillis: Long,
        ): List<Pair<Long, Long>> {
            if (timestampsMillis.isEmpty()) return emptyList()
            val effectiveWindow = windowMillis.coerceAtLeast(0L)
            val sorted = timestampsMillis.sorted()
            val merged = ArrayList<Pair<Long, Long>>()
            for (ts in sorted) {
                val start = if (ts > Long.MIN_VALUE + effectiveWindow) ts - effectiveWindow else Long.MIN_VALUE
                val end = if (ts < Long.MAX_VALUE - effectiveWindow) ts + effectiveWindow else Long.MAX_VALUE
                if (merged.isEmpty() || start > merged.last().second) {
                    merged.add(start to end)
                } else {
                    val last = merged.removeAt(merged.lastIndex)
                    merged.add(last.first to maxOf(last.second, end))
                }
            }
            return merged
        }
    }
}
