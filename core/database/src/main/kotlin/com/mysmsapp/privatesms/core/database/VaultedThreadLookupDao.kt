package com.mysmsapp.privatesms.core.database

import androidx.room.Query

interface VaultedThreadLookupDao {
    @Query("SELECT * FROM vaulted_thread_rule")
    suspend fun getAllVaultedThreads(): List<VaultedThreadEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM vaulted_thread_rule WHERE thread_id = :threadId)")
    suspend fun existsVaultedThreadById(threadId: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM vaulted_thread_rule WHERE normalized_address_key = :normalizedAddressKey)")
    suspend fun existsVaultedThreadByNormalizedAddress(normalizedAddressKey: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM vaulted_thread_rule WHERE normalized_address_key IN (:normalizedAddressKeys))")
    suspend fun existsVaultedThreadByNormalizedAddressesChunk(normalizedAddressKeys: List<String>): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM vaulted_thread_rule WHERE thread_id = :threadId
            UNION ALL
            SELECT 1 FROM vaulted_thread_rule WHERE normalized_address_key = :normalizedAddressKey
        )
        """,
    )
    suspend fun existsVaultedThreadByIdOrNormalizedAddress(
        threadId: Long,
        normalizedAddressKey: String,
    ): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM vaulted_thread_rule WHERE thread_id = :threadId
            UNION ALL
            SELECT 1 FROM vaulted_thread_rule WHERE normalized_address_key IN (:normalizedAddressKeys)
        )
        """,
    )
    suspend fun existsVaultedThreadByIdOrNormalizedAddressesChunk(
        threadId: Long,
        normalizedAddressKeys: List<String>,
    ): Boolean

    @Suppress("ReturnCount")
    suspend fun isThreadOrNormalizedAddressesVaulted(
        threadId: Long?,
        normalizedAddressKeys: Collection<String>,
    ): Boolean {
        val validThreadId = threadId?.takeIf { it > 0L }
        val distinctKeys =
            normalizedAddressKeys
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
        if (validThreadId == null && distinctKeys.isEmpty()) return false
        if (distinctKeys.isEmpty()) return existsVaultedThreadById(validThreadId!!)
        if (distinctKeys.size == 1) {
            return if (validThreadId != null) {
                existsVaultedThreadByIdOrNormalizedAddress(validThreadId, distinctKeys[0])
            } else {
                existsVaultedThreadByNormalizedAddress(distinctKeys[0])
            }
        }
        if (distinctKeys.size <= SQLITE_IN_CLAUSE_CHUNK_SIZE) {
            return if (validThreadId != null) {
                existsVaultedThreadByIdOrNormalizedAddressesChunk(validThreadId, distinctKeys)
            } else {
                existsVaultedThreadByNormalizedAddressesChunk(distinctKeys)
            }
        }
        if (validThreadId != null && existsVaultedThreadById(validThreadId)) {
            return true
        }
        return distinctKeys.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE).any { chunk ->
            existsVaultedThreadByNormalizedAddressesChunk(chunk)
        }
    }

    companion object {
        private const val SQLITE_IN_CLAUSE_CHUNK_SIZE = 500
    }
}
