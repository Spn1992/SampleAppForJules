package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.ImportedFinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedStatementBatchEntity
import com.mysmsapp.privatesms.core.database.PassbookCsvImportDao
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID
import javax.inject.Singleton

/**
 * Store managing offline CSV-imported transactions and statement batch history.
 *
 * Persisted in SQLCipher-backed Room tables (`imported_statement_batches` and
 * `imported_financial_transactions`) completely isolated from SMS-derived tables.
 */
@Suppress("TooManyFunctions")
interface PassbookCsvImportStore {
    val recentBatches: StateFlow<List<CsvImportBatchSummary>>

    fun observeTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<ImportedCsvTransactionRecord>>

    fun observeAllTransactions(): Flow<List<ImportedCsvTransactionRecord>>

    fun observeTransactionTimeBounds(): Flow<Pair<Long?, Long?>>

    fun observeDistinctTransactionYearMonths(): Flow<List<YearMonth>>

    suspend fun getAllTransactionsSnapshot(): List<ImportedCsvTransactionRecord>

    suspend fun getTransactionsInWindowSnapshot(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): List<ImportedCsvTransactionRecord>

    suspend fun getTransactionsByRrns(rrns: Collection<String>): List<ImportedCsvTransactionRecord>

    suspend fun getTransactionsByAccountId(accountId: String): List<ImportedCsvTransactionRecord>

    suspend fun getTransactionsByBatchId(batchId: String): List<ImportedCsvTransactionRecord>

    @Suppress("LongParameterList")
    suspend fun commitImportBatch(
        fileName: String,
        sourcePreset: CsvImportSourcePreset,
        totalRows: Int,
        duplicateSkippedCount: Int,
        errorCount: Int,
        candidates: List<CsvParsedRowCandidate>,
        importedAtEpochMillis: Long = System.currentTimeMillis(),
    ): CsvImportCommitResult

    suspend fun undoImportBatch(batchId: String): Int
}

@Suppress("TooManyFunctions")
class InMemoryPassbookCsvImportStore(
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) : PassbookCsvImportStore {
    private val lock = Any()
    private val _recentBatches = MutableStateFlow<List<CsvImportBatchSummary>>(emptyList())
    override val recentBatches: StateFlow<List<CsvImportBatchSummary>> = _recentBatches.asStateFlow()

    private val allRecordsState = MutableStateFlow<List<ImportedCsvTransactionRecord>>(emptyList())

    override fun observeTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<ImportedCsvTransactionRecord>> =
        allRecordsState
            .map { records ->
                records
                    .filter { it.transaction.occurredAtEpochMillis in startInclusiveMillis until endExclusiveMillis }
                    .sortedByDescending { it.transaction.occurredAtEpochMillis }
            }.distinctUntilChanged()

    override fun observeAllTransactions(): Flow<List<ImportedCsvTransactionRecord>> = allRecordsState.asStateFlow()

    override fun observeTransactionTimeBounds(): Flow<Pair<Long?, Long?>> =
        allRecordsState
            .map { records ->
                val minTs = records.minOfOrNull { it.transaction.occurredAtEpochMillis }
                val maxTs = records.maxOfOrNull { it.transaction.occurredAtEpochMillis }
                minTs to maxTs
            }.distinctUntilChanged()

    override fun observeDistinctTransactionYearMonths(): Flow<List<YearMonth>> =
        allRecordsState
            .map { records ->
                records
                    .map { record ->
                        YearMonth.from(Instant.ofEpochMilli(record.transaction.occurredAtEpochMillis).atZone(zoneId))
                    }.distinct()
                    .sorted()
            }.distinctUntilChanged()

    override suspend fun getAllTransactionsSnapshot(): List<ImportedCsvTransactionRecord> = allRecordsState.value

    override suspend fun getTransactionsInWindowSnapshot(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): List<ImportedCsvTransactionRecord> =
        if (startInclusiveMillis >= endExclusiveMillis) {
            emptyList()
        } else {
            allRecordsState.value
                .filter { it.transaction.occurredAtEpochMillis in startInclusiveMillis until endExclusiveMillis }
                .sortedWith(
                    compareByDescending<ImportedCsvTransactionRecord> { it.transaction.occurredAtEpochMillis }
                        .thenByDescending { it.transaction.id },
                )
        }

    override suspend fun getTransactionsByRrns(rrns: Collection<String>): List<ImportedCsvTransactionRecord> {
        val targets = rrns.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toSet()
        if (targets.isEmpty()) return emptyList()
        return allRecordsState.value
            .filter { it.transaction.rrn?.trim() in targets }
            .sortedWith(
                compareByDescending<ImportedCsvTransactionRecord> { it.transaction.occurredAtEpochMillis }
                    .thenByDescending { it.transaction.id },
            )
    }

    override suspend fun getTransactionsByAccountId(accountId: String): List<ImportedCsvTransactionRecord> =
        if (accountId.isBlank()) {
            emptyList()
        } else {
            allRecordsState.value
                .filter { it.transaction.accountId == accountId }
                .sortedWith(
                    compareByDescending<ImportedCsvTransactionRecord> { it.transaction.occurredAtEpochMillis }
                        .thenByDescending { it.transaction.id },
                )
        }

    override suspend fun getTransactionsByBatchId(batchId: String): List<ImportedCsvTransactionRecord> =
        allRecordsState.value.filter { it.batchId == batchId }

    override suspend fun commitImportBatch(
        fileName: String,
        sourcePreset: CsvImportSourcePreset,
        totalRows: Int,
        duplicateSkippedCount: Int,
        errorCount: Int,
        candidates: List<CsvParsedRowCandidate>,
        importedAtEpochMillis: Long,
    ): CsvImportCommitResult {
        val batchId = UUID.randomUUID().toString()
        val safeFileName = AccountMaskValidator.redactAccountRuns(fileName.trim().ifEmpty { "statement.csv" })
        val records =
            candidates.map { candidate ->
                candidate.toImportedRecord(batchId = batchId)
            }
        val batch =
            CsvImportBatchSummary(
                batchId = batchId,
                fileName = safeFileName,
                sourcePreset = sourcePreset,
                totalRows = totalRows,
                importedCount = records.size,
                duplicateSkippedCount = duplicateSkippedCount,
                errorCount = errorCount,
                importedAtEpochMillis = importedAtEpochMillis,
            )
        synchronized(lock) {
            _recentBatches.value = (listOf(batch) + _recentBatches.value).take(PassbookCsvImportDao.DEFAULT_RECENT_BATCH_LIMIT)
            allRecordsState.value = (allRecordsState.value + records).sortedByDescending { it.transaction.occurredAtEpochMillis }
        }
        return CsvImportCommitResult(batch = batch, importedTransactions = records)
    }

    override suspend fun undoImportBatch(batchId: String): Int =
        synchronized(lock) {
            val before = allRecordsState.value.size
            allRecordsState.value = allRecordsState.value.filterNot { it.batchId == batchId }
            _recentBatches.value = _recentBatches.value.filterNot { it.batchId == batchId }
            before - allRecordsState.value.size
        }

    internal fun clearAllInMemory() {
        synchronized(lock) {
            _recentBatches.value = emptyList()
            allRecordsState.value = emptyList()
        }
    }
}

@Suppress("TooManyFunctions")
class RoomPassbookCsvImportStore(
    private val dao: PassbookCsvImportDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PassbookCsvImportStore {
    private val _recentBatches = MutableStateFlow<List<CsvImportBatchSummary>>(emptyList())
    override val recentBatches: StateFlow<List<CsvImportBatchSummary>> = _recentBatches.asStateFlow()

    private val coordinator =
        PassbookRoomStoreCoordinator(
            ioDispatcher = ioDispatcher,
            onEraseLocked = {
                _recentBatches.value = emptyList()
            },
        )

    init {
        coordinator.observeStream(
            flow = dao.observeRecentBatches(),
            fetchSnapshot = { dao.getRecentBatchesSnapshot() },
            map = { entities -> entities.map { it.toSummary() } },
            applyLocked = { summaries -> _recentBatches.value = summaries },
        )
    }

    override fun observeTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<ImportedCsvTransactionRecord>> =
        dao
            .observeTransactionsInWindow(
                startInclusiveMillis = startInclusiveMillis,
                endExclusiveMillis = endExclusiveMillis,
            ).distinctUntilChanged()
            .map { list -> list.map { it.toRecord() } }

    override fun observeAllTransactions(): Flow<List<ImportedCsvTransactionRecord>> =
        dao
            .observeAllTransactions()
            .distinctUntilChanged()
            .map { list -> list.map { it.toRecord() } }

    override fun observeTransactionTimeBounds(): Flow<Pair<Long?, Long?>> =
        dao
            .observeTransactionTimeBounds()
            .map { bounds -> bounds.minTimestampMillis to bounds.maxTimestampMillis }
            .distinctUntilChanged()

    override fun observeDistinctTransactionYearMonths(): Flow<List<YearMonth>> =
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

    override suspend fun getAllTransactionsSnapshot(): List<ImportedCsvTransactionRecord> =
        withContext(ioDispatcher) {
            dao.getAllTransactionsSnapshot().map { it.toRecord() }
        }

    override suspend fun getTransactionsInWindowSnapshot(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): List<ImportedCsvTransactionRecord> =
        if (startInclusiveMillis >= endExclusiveMillis) {
            emptyList()
        } else {
            withContext(ioDispatcher) {
                dao
                    .getTransactionsInWindowSnapshot(
                        startInclusiveMillis = startInclusiveMillis,
                        endExclusiveMillis = endExclusiveMillis,
                    ).map { it.toRecord() }
            }
        }

    override suspend fun getTransactionsByRrns(rrns: Collection<String>): List<ImportedCsvTransactionRecord> {
        val distinctRrns = rrns.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct()
        if (distinctRrns.isEmpty()) return emptyList()
        return withContext(ioDispatcher) {
            dao.getTransactionsByRrns(distinctRrns).map { it.toRecord() }
        }
    }

    override suspend fun getTransactionsByAccountId(accountId: String): List<ImportedCsvTransactionRecord> =
        if (accountId.isBlank()) {
            emptyList()
        } else {
            withContext(ioDispatcher) {
                dao.getTransactionsByAccountId(accountId).map { it.toRecord() }
            }
        }

    override suspend fun getTransactionsByBatchId(batchId: String): List<ImportedCsvTransactionRecord> =
        withContext(ioDispatcher) {
            dao.getTransactionsByBatchId(batchId).map { it.toRecord() }
        }

    override suspend fun commitImportBatch(
        fileName: String,
        sourcePreset: CsvImportSourcePreset,
        totalRows: Int,
        duplicateSkippedCount: Int,
        errorCount: Int,
        candidates: List<CsvParsedRowCandidate>,
        importedAtEpochMillis: Long,
    ): CsvImportCommitResult =
        coordinator.withPersistLock {
            val batchId = UUID.randomUUID().toString()
            val safeFileName = AccountMaskValidator.redactAccountRuns(fileName.trim().ifEmpty { "statement.csv" })
            val batchEntity =
                ImportedStatementBatchEntity(
                    batchId = batchId,
                    fileName = safeFileName,
                    sourcePreset = sourcePreset.name,
                    totalRows = totalRows,
                    importedCount = candidates.size,
                    duplicateSkippedCount = duplicateSkippedCount,
                    errorCount = errorCount,
                    importedAtEpochMillis = importedAtEpochMillis,
                )
            val txnEntities =
                candidates.map { candidate ->
                    candidate.toEntity(batchId = batchId, nowMillis = importedAtEpochMillis)
                }
            dao.commitBatch(batch = batchEntity, transactions = txnEntities)
            val refreshedBatches = dao.getRecentBatchesSnapshot().map { it.toSummary() }
            coordinator.withLock {
                _recentBatches.value = refreshedBatches
            }
            CsvImportCommitResult(
                batch = batchEntity.toSummary(),
                importedTransactions = txnEntities.map { it.toRecord() },
            )
        }

    override suspend fun undoImportBatch(batchId: String): Int =
        coordinator.withPersistLock {
            val deletedCount = dao.undoBatch(batchId)
            val refreshedBatches = dao.getRecentBatchesSnapshot().map { it.toSummary() }
            coordinator.withLock {
                _recentBatches.value = refreshedBatches
            }
            deletedCount
        }
}

private fun CsvParsedRowCandidate.toImportedRecord(batchId: String): ImportedCsvTransactionRecord {
    val safeLast4 = AccountMaskValidator.requireMaskedLast4(last4)
    val safeInstitution = AccountMaskValidator.redactAccountRuns(institution)
    val safeMerchantRaw = AccountMaskValidator.redactAccountRuns(merchantRaw)
    val safeMerchantDisplay = AccountMaskValidator.redactAccountRuns(merchantDisplayName)
    val safeNote = note?.let(AccountMaskValidator::redactAccountRuns)
    val safeTags = tags.map(AccountMaskValidator::redactAccountRuns).filter { it.isNotEmpty() }
    val txnId = "$IMPORTED_CSV_ID_PREFIX$batchId:$lineNumber"
    return ImportedCsvTransactionRecord(
        transaction =
            FinancialTransaction(
                id = txnId,
                sourceSmsId = txnId,
                accountId = accountId,
                institution = safeInstitution,
                accountKind = accountKind,
                last4 = safeLast4,
                state = state,
                mandateStatus = MandateLifecycleStatus.NONE,
                rrn = rrn,
                merchantRaw = safeMerchantRaw,
                merchantNormalized = merchantNormalized,
                merchantDisplayName = safeMerchantDisplay,
                amountPaise = amountPaise,
                occurredAtEpochMillis = occurredAtEpochMillis,
                paymentRail = paymentRail,
                direction = direction,
                confidence = 1.0f,
                userOverridden = false,
                currencyCode = currencyCode,
            ),
        batchId = batchId,
        rowNumber = lineNumber,
        categoryName = categoryName,
        tags = safeTags,
        note = safeNote,
    )
}

private fun CsvParsedRowCandidate.toEntity(
    batchId: String,
    nowMillis: Long,
): ImportedFinancialTransactionEntity {
    val safeLast4 = AccountMaskValidator.requireMaskedLast4(last4)
    val safeInstitution = AccountMaskValidator.redactAccountRuns(institution)
    val safeMerchantRaw = AccountMaskValidator.redactAccountRuns(merchantRaw)
    val safeMerchantDisplay = AccountMaskValidator.redactAccountRuns(merchantDisplayName)
    val safeNote = note?.let(AccountMaskValidator::redactAccountRuns)
    val safeTags = tags.map(AccountMaskValidator::redactAccountRuns).filter { it.isNotEmpty() }
    return ImportedFinancialTransactionEntity(
        id = "$IMPORTED_CSV_ID_PREFIX$batchId:$lineNumber",
        batchId = batchId,
        rowNumber = lineNumber,
        accountId = accountId,
        institution = safeInstitution,
        accountKind = accountKind,
        last4 = safeLast4,
        state = state,
        rrn = rrn,
        merchantRaw = safeMerchantRaw,
        merchantNormalized = merchantNormalized,
        merchantDisplayName = safeMerchantDisplay,
        amountPaise = amountPaise,
        occurredAtEpochMillis = occurredAtEpochMillis,
        paymentRail = paymentRail,
        direction = direction,
        currencyCode = currencyCode,
        categoryName = categoryName,
        tagsSerialized = safeTags.takeIf { it.isNotEmpty() }?.joinToString("|"),
        note = safeNote,
        createdAtEpochMillis = nowMillis,
        updatedAtEpochMillis = nowMillis,
    )
}

private fun ImportedStatementBatchEntity.toSummary(): CsvImportBatchSummary =
    CsvImportBatchSummary(
        batchId = batchId,
        fileName = fileName,
        sourcePreset = CsvImportSourcePreset.fromPersistedNameOrDefault(sourcePreset),
        totalRows = totalRows,
        importedCount = importedCount,
        duplicateSkippedCount = duplicateSkippedCount,
        errorCount = errorCount,
        importedAtEpochMillis = importedAtEpochMillis,
    )

private fun ImportedFinancialTransactionEntity.toRecord(): ImportedCsvTransactionRecord =
    ImportedCsvTransactionRecord(
        transaction = toDomain(),
        batchId = batchId,
        rowNumber = rowNumber,
        categoryName = categoryName,
        tags = tagsSerialized?.split('|')?.filter { it.isNotBlank() }.orEmpty(),
        note = note,
    )

internal object PassbookCsvImportStoreRegistry :
    PassbookStoreRegistry<PassbookCsvImportStore>(
        createFallback = { InMemoryPassbookCsvImportStore() },
        onEraseFallback = { store -> (store as? InMemoryPassbookCsvImportStore)?.clearAllInMemory() },
    )

@Module
@InstallIn(SingletonComponent::class)
object PassbookCsvImportStoreModule {
    @Provides
    @Singleton
    fun providePassbookCsvImportStore(
        @ApplicationContext context: Context,
        dao: PassbookCsvImportDao,
    ): PassbookCsvImportStore =
        RoomPassbookCsvImportStore(dao = dao).also { store ->
            PassbookCsvImportStoreRegistry.register(context, store)
        }
}
