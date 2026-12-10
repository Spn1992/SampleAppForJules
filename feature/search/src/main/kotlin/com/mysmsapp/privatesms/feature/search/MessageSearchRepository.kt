package com.mysmsapp.privatesms.feature.search

import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageStorageState

/**
 * Offline FTS4 search repository (`SPEC.md` Section 4.10 & 5.3).
 *
 * Strictly returns `PROVIDER_BACKED` inbox results and never surfaces `VAULT_OWNED` or
 * `TRASH_OWNED` items. Search terms are never logged.
 */
class MessageSearchRepository(
    private val dao: VaultTrashDao,
) {
    suspend fun searchInboxMessages(rawQuery: String): List<MessageMetaRecord> {
        val tokens = rawQuery
            .trim()
            .split(Regex("\\s+"))
            .map { it.replace(Regex("[^\\p{L}\\p{N}_+-]"), "") }
            .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()

        val ftsMatchExpression = tokens.joinToString(" ") { "$it*" }
        return dao.searchProviderBackedMessages(ftsMatchExpression)
            .asSequence()
            .filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
            .map { it.toDomainModel() }
            .toList()
    }
}
