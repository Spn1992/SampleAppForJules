package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.OperationApplicationException
import android.os.RemoteException
import android.provider.BlockedNumberContract
import android.provider.BlockedNumberContract.BlockedNumbers
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class SystemBlockedNumberEntry(
    val originalNumber: String,
    val e164Number: String? = null,
)

internal data class SystemBlockedNumberRow(
    val rowId: Long?,
    val entry: SystemBlockedNumberEntry,
)

enum class SystemBlocklistUnavailableReason {
    SMS_ROLE_NOT_HELD,
    USER_CANNOT_BLOCK,
    SECURITY_EXCEPTION,
    PROVIDER_ERROR,
}

sealed interface SystemBlocklistReadResult {
    data class Success(
        val entries: List<SystemBlockedNumberEntry>,
    ) : SystemBlocklistReadResult

    data class Unavailable(
        val reason: SystemBlocklistUnavailableReason,
    ) : SystemBlocklistReadResult
}

sealed interface SystemBlocklistWriteResult {
    data object Applied : SystemBlocklistWriteResult

    data class Unavailable(
        val reason: SystemBlocklistUnavailableReason,
    ) : SystemBlocklistWriteResult
}

data class SystemBlocklistBatchWriteResult(
    val appliedCount: Int,
    val failedCount: Int,
    val firstFailureReason: SystemBlocklistUnavailableReason? = null,
)

/**
 * Role-gated abstraction over Android's [BlockedNumberContract] system blocklist.
 *
 * Strictly offline and requires no additional manifest or runtime permissions because
 * Android grants default SMS apps (`ROLE_SMS`) read/write access directly on API 26+.
 */
interface SystemBlockedNumbersProvider {
    fun isAvailable(): Boolean

    fun unavailableReason(): SystemBlocklistUnavailableReason?

    suspend fun queryBlockedNumbers(): SystemBlocklistReadResult

    suspend fun blockNumber(number: String): SystemBlocklistWriteResult

    suspend fun unblockNumber(number: String): SystemBlocklistWriteResult

    suspend fun blockNumbers(
        numbers: List<String>,
        existingSnapshot: List<SystemBlockedNumberEntry>? = null,
    ): SystemBlocklistBatchWriteResult {
        var appliedCount = 0
        var failedCount = 0
        var firstFailure: SystemBlocklistUnavailableReason? = null
        for (number in numbers) {
            when (val result = blockNumber(number)) {
                SystemBlocklistWriteResult.Applied -> appliedCount++
                is SystemBlocklistWriteResult.Unavailable -> {
                    failedCount++
                    if (firstFailure == null) {
                        firstFailure = result.reason
                    }
                }
            }
        }
        return SystemBlocklistBatchWriteResult(
            appliedCount = appliedCount,
            failedCount = failedCount,
            firstFailureReason = firstFailure,
        )
    }

    suspend fun unblockNumbers(numbers: List<String>): SystemBlocklistBatchWriteResult {
        var appliedCount = 0
        var failedCount = 0
        var firstFailure: SystemBlocklistUnavailableReason? = null
        for (number in numbers) {
            when (val result = unblockNumber(number)) {
                SystemBlocklistWriteResult.Applied -> appliedCount++
                is SystemBlocklistWriteResult.Unavailable -> {
                    failedCount++
                    if (firstFailure == null) {
                        firstFailure = result.reason
                    }
                }
            }
        }
        return SystemBlocklistBatchWriteResult(
            appliedCount = appliedCount,
            failedCount = failedCount,
            firstFailureReason = firstFailure,
        )
    }
}

object UnavailableSystemBlockedNumbersProvider : SystemBlockedNumbersProvider {
    override fun isAvailable(): Boolean = false

    override fun unavailableReason(): SystemBlocklistUnavailableReason = SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD

    override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult =
        SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD)

    override suspend fun blockNumber(number: String): SystemBlocklistWriteResult =
        SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD)

    override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult =
        SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD)

    override suspend fun blockNumbers(
        numbers: List<String>,
        existingSnapshot: List<SystemBlockedNumberEntry>?,
    ): SystemBlocklistBatchWriteResult =
        if (numbers.isEmpty()) {
            SystemBlocklistBatchWriteResult(appliedCount = 0, failedCount = 0)
        } else {
            SystemBlocklistBatchWriteResult(
                appliedCount = 0,
                failedCount = numbers.size,
                firstFailureReason = SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD,
            )
        }

    override suspend fun unblockNumbers(numbers: List<String>): SystemBlocklistBatchWriteResult =
        if (numbers.isEmpty()) {
            SystemBlocklistBatchWriteResult(appliedCount = 0, failedCount = 0)
        } else {
            SystemBlocklistBatchWriteResult(
                appliedCount = 0,
                failedCount = numbers.size,
                firstFailureReason = SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD,
            )
        }
}

internal data class SystemBlockedNumbersProviderOps(
    val canCurrentUserBlock: (Context) -> Boolean = { ctx -> BlockedNumberContract.canCurrentUserBlockNumbers(ctx) },
    val queryEntries: (Context) -> List<SystemBlockedNumberEntry> = ::querySystemBlockedNumberEntries,
    val insertBlockedNumber: (Context, String) -> Unit = ::insertSystemBlockedNumber,
    val deleteBlockedNumber: (Context, String) -> Unit = ::deleteSystemBlockedNumber,
)

internal data class SystemBlockedNumbersProviderBatchOps(
    val queryRows: (Context) -> List<SystemBlockedNumberRow> = ::querySystemBlockedNumberRows,
    val bulkInsertBlockedNumbers: (Context, List<String>) -> Int = ::bulkInsertSystemBlockedNumbers,
    val batchDeleteBlockedRowIds: (Context, List<Long>) -> Unit = ::batchDeleteSystemBlockedRowIds,
    val batchChunkSize: Int = DEFAULT_SYSTEM_BLOCKLIST_BATCH_CHUNK_SIZE,
)

private enum class BatchChunkOutcome {
    APPLIED,
    FALLBACK_SINGLE_ROW,
    SECURITY_EXCEPTION,
    PROVIDER_ERROR,
}

@Singleton
@Suppress("TooManyFunctions")
class AndroidSystemBlockedNumbersProvider internal constructor(
    private val context: Context,
    private val smsRoleController: SmsRoleController,
    private val ops: SystemBlockedNumbersProviderOps,
    private val batchOps: SystemBlockedNumbersProviderBatchOps = SystemBlockedNumbersProviderBatchOps(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SystemBlockedNumbersProvider {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        smsRoleController: SmsRoleController,
    ) : this(
        context = context,
        smsRoleController = smsRoleController,
        ops = SystemBlockedNumbersProviderOps(),
        batchOps = SystemBlockedNumbersProviderBatchOps(),
        ioDispatcher = Dispatchers.IO,
    )

    @Suppress("LongParameterList")
    internal constructor(
        context: Context,
        smsRoleController: SmsRoleController,
        canCurrentUserBlock: (Context) -> Boolean,
        queryEntries: (Context) -> List<SystemBlockedNumberEntry>,
        insertBlockedNumber: (Context, String) -> Unit,
        deleteBlockedNumber: (Context, String) -> Unit,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        context = context,
        smsRoleController = smsRoleController,
        ops =
            SystemBlockedNumbersProviderOps(
                canCurrentUserBlock = canCurrentUserBlock,
                queryEntries = queryEntries,
                insertBlockedNumber = insertBlockedNumber,
                deleteBlockedNumber = deleteBlockedNumber,
            ),
        ioDispatcher = ioDispatcher,
    )

    override fun isAvailable(): Boolean = unavailableReason() == null

    override fun unavailableReason(): SystemBlocklistUnavailableReason? {
        if (!smsRoleController.isSmsRoleHeld()) {
            return SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD
        }
        return try {
            if (ops.canCurrentUserBlock(context)) {
                null
            } else {
                SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            SystemBlocklistUnavailableReason.SECURITY_EXCEPTION
        } catch (_: IllegalArgumentException) {
            SystemBlocklistUnavailableReason.PROVIDER_ERROR
        } catch (_: IllegalStateException) {
            SystemBlocklistUnavailableReason.PROVIDER_ERROR
        } catch (_: UnsupportedOperationException) {
            SystemBlocklistUnavailableReason.PROVIDER_ERROR
        }
    }

    override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult =
        withContext(ioDispatcher) {
            val unavailable = unavailableReason()
            if (unavailable != null) {
                SystemBlocklistReadResult.Unavailable(unavailable)
            } else {
                queryEntriesWithoutPrecheck()
            }
        }

    override suspend fun blockNumber(number: String): SystemBlocklistWriteResult {
        val cleaned = number.trim()
        if (cleaned.isEmpty()) return SystemBlocklistWriteResult.Applied
        return withContext(ioDispatcher) {
            val unavailable = unavailableReason()
            if (unavailable != null) {
                SystemBlocklistWriteResult.Unavailable(unavailable)
            } else {
                insertSingleNumberWithoutPrecheck(cleaned)
            }
        }
    }

    override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult {
        val cleaned = number.trim()
        if (cleaned.isEmpty()) return SystemBlocklistWriteResult.Applied
        return withContext(ioDispatcher) {
            val unavailable = unavailableReason()
            if (unavailable != null) {
                SystemBlocklistWriteResult.Unavailable(unavailable)
            } else {
                deleteSingleNumberWithoutPrecheck(cleaned)
            }
        }
    }

    override suspend fun blockNumbers(
        numbers: List<String>,
        existingSnapshot: List<SystemBlockedNumberEntry>?,
    ): SystemBlocklistBatchWriteResult {
        val cleaned = numbers.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return SystemBlocklistBatchWriteResult(appliedCount = 0, failedCount = 0)
        return withContext(ioDispatcher) {
            val unavailable = unavailableReason()
            if (unavailable != null) {
                SystemBlocklistBatchWriteResult(
                    appliedCount = 0,
                    failedCount = cleaned.size,
                    firstFailureReason = unavailable,
                )
            } else {
                val snapshot =
                    existingSnapshot
                        ?: when (val readResult = queryEntriesWithoutPrecheck()) {
                            is SystemBlocklistReadResult.Success -> readResult.entries
                            is SystemBlocklistReadResult.Unavailable ->
                                return@withContext SystemBlocklistBatchWriteResult(
                                    appliedCount = 0,
                                    failedCount = cleaned.size,
                                    firstFailureReason = readResult.reason,
                                )
                        }
                val (numbersToInsert, alreadyPresentCount) = filterMissingNumbersForBulkInsert(cleaned, snapshot)
                applyBulkInsertChunks(numbersToInsert, alreadyPresentCount)
            }
        }
    }

    override suspend fun unblockNumbers(numbers: List<String>): SystemBlocklistBatchWriteResult {
        val cleaned = numbers.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return SystemBlocklistBatchWriteResult(appliedCount = 0, failedCount = 0)
        return withContext(ioDispatcher) {
            val unavailable = unavailableReason()
            if (unavailable != null) {
                SystemBlocklistBatchWriteResult(
                    appliedCount = 0,
                    failedCount = cleaned.size,
                    firstFailureReason = unavailable,
                )
            } else {
                when (val rowQuery = queryRowsWithoutPrecheck()) {
                    is RowQueryOutcome.Success -> applyBatchDeleteFromRows(cleaned, rowQuery.rows)
                    RowQueryOutcome.FallbackSingleRow -> runSingleRowUnblockFallback(cleaned)
                    is RowQueryOutcome.Failure ->
                        SystemBlocklistBatchWriteResult(
                            appliedCount = 0,
                            failedCount = cleaned.size,
                            firstFailureReason = rowQuery.reason,
                        )
                }
            }
        }
    }

    private fun queryEntriesWithoutPrecheck(): SystemBlocklistReadResult =
        try {
            SystemBlocklistReadResult.Success(ops.queryEntries(context))
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.SECURITY_EXCEPTION)
        } catch (_: IllegalArgumentException) {
            SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
        } catch (_: IllegalStateException) {
            SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
        } catch (_: UnsupportedOperationException) {
            SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
        }

    private fun queryRowsWithoutPrecheck(): RowQueryOutcome =
        try {
            RowQueryOutcome.Success(batchOps.queryRows(context))
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            RowQueryOutcome.Failure(SystemBlocklistUnavailableReason.SECURITY_EXCEPTION)
        } catch (_: IllegalArgumentException) {
            RowQueryOutcome.FallbackSingleRow
        } catch (_: UnsupportedOperationException) {
            RowQueryOutcome.FallbackSingleRow
        } catch (_: IllegalStateException) {
            RowQueryOutcome.Failure(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
        }

    private fun insertSingleNumberWithoutPrecheck(number: String): SystemBlocklistWriteResult =
        try {
            ops.insertBlockedNumber(context, number)
            SystemBlocklistWriteResult.Applied
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SECURITY_EXCEPTION)
        } catch (_: IllegalArgumentException) {
            SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
        } catch (_: IllegalStateException) {
            SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
        } catch (_: UnsupportedOperationException) {
            SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
        }

    private fun deleteSingleNumberWithoutPrecheck(number: String): SystemBlocklistWriteResult =
        try {
            ops.deleteBlockedNumber(context, number)
            SystemBlocklistWriteResult.Applied
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SECURITY_EXCEPTION)
        } catch (_: IllegalArgumentException) {
            SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
        } catch (_: IllegalStateException) {
            SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
        } catch (_: UnsupportedOperationException) {
            SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
        }

    private fun applyBulkInsertChunks(
        numbersToInsert: List<String>,
        alreadyPresentCount: Int,
    ): SystemBlocklistBatchWriteResult {
        var appliedCount = alreadyPresentCount
        var failedCount = 0
        var firstFailure: SystemBlocklistUnavailableReason? = null
        val chunkSize = batchOps.batchChunkSize.coerceAtLeast(1)
        for (chunk in numbersToInsert.chunked(chunkSize)) {
            when (tryBulkInsertChunk(chunk)) {
                BatchChunkOutcome.APPLIED -> appliedCount += chunk.size
                BatchChunkOutcome.FALLBACK_SINGLE_ROW -> {
                    val fallback = runSingleRowBlockFallback(chunk)
                    appliedCount += fallback.appliedCount
                    failedCount += fallback.failedCount
                    if (firstFailure == null) firstFailure = fallback.firstFailureReason
                }

                BatchChunkOutcome.SECURITY_EXCEPTION -> {
                    failedCount += chunk.size
                    if (firstFailure == null) firstFailure = SystemBlocklistUnavailableReason.SECURITY_EXCEPTION
                }

                BatchChunkOutcome.PROVIDER_ERROR -> {
                    failedCount += chunk.size
                    if (firstFailure == null) firstFailure = SystemBlocklistUnavailableReason.PROVIDER_ERROR
                }
            }
        }
        return SystemBlocklistBatchWriteResult(
            appliedCount = appliedCount,
            failedCount = failedCount,
            firstFailureReason = firstFailure,
        )
    }

    private fun tryBulkInsertChunk(chunk: List<String>): BatchChunkOutcome =
        try {
            batchOps.bulkInsertBlockedNumbers(context, chunk)
            BatchChunkOutcome.APPLIED
        } catch (e: CancellationException) {
            throw e
        } catch (_: UnsupportedOperationException) {
            BatchChunkOutcome.FALLBACK_SINGLE_ROW
        } catch (_: OperationApplicationException) {
            BatchChunkOutcome.FALLBACK_SINGLE_ROW
        } catch (_: IllegalArgumentException) {
            BatchChunkOutcome.FALLBACK_SINGLE_ROW
        } catch (_: SecurityException) {
            BatchChunkOutcome.SECURITY_EXCEPTION
        } catch (_: IllegalStateException) {
            BatchChunkOutcome.PROVIDER_ERROR
        }

    private fun applyBatchDeleteFromRows(
        cleaned: List<String>,
        rows: List<SystemBlockedNumberRow>,
    ): SystemBlocklistBatchWriteResult {
        val matchPlan = matchUnblockTargets(cleaned, rows)
        var appliedCount = matchPlan.absentCount
        var failedCount = 0
        var firstFailure: SystemBlocklistUnavailableReason? = null
        val chunkSize = batchOps.batchChunkSize.coerceAtLeast(1)
        for (chunk in matchPlan.rowIdTargets.chunked(chunkSize)) {
            val chunkRowIds = chunk.map { it.first }
            val chunkNumbers = chunk.map { it.second }.distinct()
            when (tryBatchDeleteChunk(chunkRowIds)) {
                BatchChunkOutcome.APPLIED -> appliedCount += chunkNumbers.size
                BatchChunkOutcome.FALLBACK_SINGLE_ROW -> {
                    val fallback = runSingleRowUnblockFallback(chunkNumbers)
                    appliedCount += fallback.appliedCount
                    failedCount += fallback.failedCount
                    if (firstFailure == null) firstFailure = fallback.firstFailureReason
                }

                BatchChunkOutcome.SECURITY_EXCEPTION -> {
                    failedCount += chunkNumbers.size
                    if (firstFailure == null) firstFailure = SystemBlocklistUnavailableReason.SECURITY_EXCEPTION
                }

                BatchChunkOutcome.PROVIDER_ERROR -> {
                    failedCount += chunkNumbers.size
                    if (firstFailure == null) firstFailure = SystemBlocklistUnavailableReason.PROVIDER_ERROR
                }
            }
        }
        if (matchPlan.fallbackNumbersWithoutRowId.isNotEmpty()) {
            val fallback = runSingleRowUnblockFallback(matchPlan.fallbackNumbersWithoutRowId)
            appliedCount += fallback.appliedCount
            failedCount += fallback.failedCount
            if (firstFailure == null) firstFailure = fallback.firstFailureReason
        }
        return SystemBlocklistBatchWriteResult(
            appliedCount = appliedCount.coerceAtMost(cleaned.size),
            failedCount = failedCount,
            firstFailureReason = firstFailure,
        )
    }

    private fun tryBatchDeleteChunk(rowIds: List<Long>): BatchChunkOutcome =
        try {
            batchOps.batchDeleteBlockedRowIds(context, rowIds)
            BatchChunkOutcome.APPLIED
        } catch (e: CancellationException) {
            throw e
        } catch (_: UnsupportedOperationException) {
            BatchChunkOutcome.FALLBACK_SINGLE_ROW
        } catch (_: OperationApplicationException) {
            BatchChunkOutcome.FALLBACK_SINGLE_ROW
        } catch (_: IllegalArgumentException) {
            BatchChunkOutcome.FALLBACK_SINGLE_ROW
        } catch (_: SecurityException) {
            BatchChunkOutcome.SECURITY_EXCEPTION
        } catch (_: IllegalStateException) {
            BatchChunkOutcome.PROVIDER_ERROR
        } catch (_: RemoteException) {
            BatchChunkOutcome.PROVIDER_ERROR
        }

    private fun runSingleRowBlockFallback(numbers: List<String>): SystemBlocklistBatchWriteResult {
        var appliedCount = 0
        var failedCount = 0
        var firstFailure: SystemBlocklistUnavailableReason? = null
        for (number in numbers) {
            when (val result = insertSingleNumberWithoutPrecheck(number)) {
                SystemBlocklistWriteResult.Applied -> appliedCount++
                is SystemBlocklistWriteResult.Unavailable -> {
                    failedCount++
                    if (firstFailure == null) firstFailure = result.reason
                }
            }
        }
        return SystemBlocklistBatchWriteResult(
            appliedCount = appliedCount,
            failedCount = failedCount,
            firstFailureReason = firstFailure,
        )
    }

    private fun runSingleRowUnblockFallback(numbers: List<String>): SystemBlocklistBatchWriteResult {
        var appliedCount = 0
        var failedCount = 0
        var firstFailure: SystemBlocklistUnavailableReason? = null
        for (number in numbers) {
            when (val result = deleteSingleNumberWithoutPrecheck(number)) {
                SystemBlocklistWriteResult.Applied -> appliedCount++
                is SystemBlocklistWriteResult.Unavailable -> {
                    failedCount++
                    if (firstFailure == null) firstFailure = result.reason
                }
            }
        }
        return SystemBlocklistBatchWriteResult(
            appliedCount = appliedCount,
            failedCount = failedCount,
            firstFailureReason = firstFailure,
        )
    }

    private sealed interface RowQueryOutcome {
        data class Success(
            val rows: List<SystemBlockedNumberRow>,
        ) : RowQueryOutcome

        data object FallbackSingleRow : RowQueryOutcome

        data class Failure(
            val reason: SystemBlocklistUnavailableReason,
        ) : RowQueryOutcome
    }
}

private data class UnblockMatchPlan(
    val rowIdTargets: List<Pair<Long, String>>,
    val fallbackNumbersWithoutRowId: List<String>,
    val absentCount: Int,
)

private fun filterMissingNumbersForBulkInsert(
    cleanedNumbers: List<String>,
    snapshot: List<SystemBlockedNumberEntry>,
): Pair<List<String>, Int> {
    val coveredKeys = HashSet<String>(snapshot.size * 2 + cleanedNumbers.size * 2)
    for (entry in snapshot) {
        coveredKeys.addAll(SystemBlocklistSyncCoordinator.extractEntryDedupKeys(entry))
        val originalTrimmed = entry.originalNumber.trim()
        if (originalTrimmed.isNotEmpty()) coveredKeys.add(originalTrimmed)
        entry.e164Number
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { coveredKeys.add(it) }
    }
    val numbersToInsert = mutableListOf<String>()
    var alreadyPresentCount = 0
    for (number in cleanedNumbers) {
        val keys = SystemBlocklistSyncCoordinator.extractSenderDedupKeys(number)
        val isCovered = if (keys.isNotEmpty()) keys.any { it in coveredKeys } else number in coveredKeys
        if (isCovered) {
            alreadyPresentCount++
        } else {
            if (keys.isNotEmpty()) coveredKeys.addAll(keys) else coveredKeys.add(number)
            numbersToInsert.add(number)
        }
    }
    return numbersToInsert to alreadyPresentCount
}

private fun matchUnblockTargets(
    cleanedNumbers: List<String>,
    rows: List<SystemBlockedNumberRow>,
): UnblockMatchPlan {
    val rowsByKey = HashMap<String, MutableList<SystemBlockedNumberRow>>(rows.size * 2)
    for (row in rows) {
        val keys = LinkedHashSet<String>(4)
        keys.addAll(SystemBlocklistSyncCoordinator.extractEntryDedupKeys(row.entry))
        val originalTrimmed = row.entry.originalNumber.trim()
        if (originalTrimmed.isNotEmpty()) keys.add(originalTrimmed)
        row.entry.e164Number
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { keys.add(it) }
        for (key in keys) {
            rowsByKey.getOrPut(key) { mutableListOf() }.add(row)
        }
    }
    val rowIdToNumber = LinkedHashMap<Long, String>()
    val fallbackNumbers = LinkedHashSet<String>()
    var absentCount = 0
    for (number in cleanedNumbers) {
        val lookupKeys =
            LinkedHashSet<String>(4).apply {
                addAll(SystemBlocklistSyncCoordinator.extractSenderDedupKeys(number))
                add(number)
            }
        val matchedRows = LinkedHashSet<SystemBlockedNumberRow>()
        for (key in lookupKeys) {
            rowsByKey[key]?.let { matchedRows.addAll(it) }
        }
        if (matchedRows.isEmpty()) {
            absentCount++
            continue
        }
        for (row in matchedRows) {
            val rowId = row.rowId
            if (rowId != null) {
                rowIdToNumber.putIfAbsent(rowId, number)
            } else {
                fallbackNumbers.add(number)
            }
        }
    }
    return UnblockMatchPlan(
        rowIdTargets = rowIdToNumber.entries.map { it.key to it.value },
        fallbackNumbersWithoutRowId = fallbackNumbers.toList(),
        absentCount = absentCount,
    )
}

private fun querySystemBlockedNumberEntries(context: Context): List<SystemBlockedNumberEntry> {
    val projection =
        arrayOf(
            BlockedNumbers.COLUMN_ORIGINAL_NUMBER,
            BlockedNumbers.COLUMN_E164_NUMBER,
        )
    val results = mutableListOf<SystemBlockedNumberEntry>()
    context.contentResolver
        .query(
            BlockedNumbers.CONTENT_URI,
            projection,
            null,
            null,
            null,
        )?.use { cursor ->
            val originalIdx = cursor.getColumnIndex(BlockedNumbers.COLUMN_ORIGINAL_NUMBER)
            val e164Idx = cursor.getColumnIndex(BlockedNumbers.COLUMN_E164_NUMBER)
            while (cursor.moveToNext()) {
                val original = if (originalIdx >= 0) cursor.getString(originalIdx)?.trim().orEmpty() else ""
                val e164 = if (e164Idx >= 0) cursor.getString(e164Idx)?.trim()?.takeIf { it.isNotEmpty() } else null
                if (original.isNotEmpty() || e164 != null) {
                    results.add(
                        SystemBlockedNumberEntry(
                            originalNumber = original.ifEmpty { e164.orEmpty() },
                            e164Number = e164,
                        ),
                    )
                }
            }
        }
    return results
}

private fun querySystemBlockedNumberRows(context: Context): List<SystemBlockedNumberRow> {
    val projection =
        arrayOf(
            BlockedNumbers.COLUMN_ID,
            BlockedNumbers.COLUMN_ORIGINAL_NUMBER,
            BlockedNumbers.COLUMN_E164_NUMBER,
        )
    val results = mutableListOf<SystemBlockedNumberRow>()
    context.contentResolver
        .query(
            BlockedNumbers.CONTENT_URI,
            projection,
            null,
            null,
            null,
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(BlockedNumbers.COLUMN_ID)
            val originalIdx = cursor.getColumnIndex(BlockedNumbers.COLUMN_ORIGINAL_NUMBER)
            val e164Idx = cursor.getColumnIndex(BlockedNumbers.COLUMN_E164_NUMBER)
            while (cursor.moveToNext()) {
                val rowId = if (idIdx >= 0 && !cursor.isNull(idIdx)) cursor.getLong(idIdx) else null
                val original = if (originalIdx >= 0) cursor.getString(originalIdx)?.trim().orEmpty() else ""
                val e164 = if (e164Idx >= 0) cursor.getString(e164Idx)?.trim()?.takeIf { it.isNotEmpty() } else null
                if (original.isNotEmpty() || e164 != null) {
                    results.add(
                        SystemBlockedNumberRow(
                            rowId = rowId,
                            entry =
                                SystemBlockedNumberEntry(
                                    originalNumber = original.ifEmpty { e164.orEmpty() },
                                    e164Number = e164,
                                ),
                        ),
                    )
                }
            }
        }
    return results
}

private fun insertSystemBlockedNumber(
    context: Context,
    number: String,
) {
    if (BlockedNumberContract.isBlocked(context, number)) return
    val values =
        ContentValues().apply {
            put(BlockedNumbers.COLUMN_ORIGINAL_NUMBER, number)
        }
    context.contentResolver.insert(BlockedNumbers.CONTENT_URI, values)
}

private fun deleteSystemBlockedNumber(
    context: Context,
    number: String,
) {
    BlockedNumberContract.unblock(context, number)
}

private fun bulkInsertSystemBlockedNumbers(
    context: Context,
    numbers: List<String>,
): Int {
    if (numbers.isEmpty()) return 0
    val values =
        Array(numbers.size) { index ->
            ContentValues().apply {
                put(BlockedNumbers.COLUMN_ORIGINAL_NUMBER, numbers[index])
            }
        }
    return context.contentResolver.bulkInsert(BlockedNumbers.CONTENT_URI, values)
}

private fun batchDeleteSystemBlockedRowIds(
    context: Context,
    rowIds: List<Long>,
) {
    if (rowIds.isEmpty()) return
    val operations =
        ArrayList<ContentProviderOperation>(rowIds.size).apply {
            for (rowId in rowIds) {
                val uri = ContentUris.withAppendedId(BlockedNumbers.CONTENT_URI, rowId)
                add(ContentProviderOperation.newDelete(uri).build())
            }
        }
    context.contentResolver.applyBatch(BlockedNumberContract.AUTHORITY, operations)
}

internal const val DEFAULT_SYSTEM_BLOCKLIST_BATCH_CHUNK_SIZE = 100
