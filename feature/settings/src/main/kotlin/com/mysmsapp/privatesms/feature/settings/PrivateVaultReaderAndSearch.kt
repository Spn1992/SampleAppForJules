package com.mysmsapp.privatesms.feature.settings

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.database.ArchivedSmsSearchTextProjection
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.buildSqlLikeContainsPattern
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleSearchEmptyStateCard
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsBulkSelectionBar
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class VaultAttachmentMetadata(
    val displayName: String?,
    val mimeType: String,
    val byteSize: Long?,
)

data class VaultArchivedMessageContent(
    val meta: MessageMetaRecord,
    val senderAddress: String,
    val timestampMillis: Long,
    val subject: String?,
    val bodyText: String,
    val attachments: List<VaultAttachmentMetadata>,
)

private val VAULT_TOKEN_SPLIT = Regex("\\s+")
internal const val VAULT_SEARCH_DEBOUNCE_MS = 200L
internal const val VAULT_SEARCH_STREAM_CHUNK_SIZE = 200
private const val ASCII_UPPER_BOUND = 128
private const val BYTES_PER_KB = 1024L
private const val BYTES_PER_MB = 1024L * 1024L
private val VAULT_MEDIUM_DATE_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()
private val VAULT_TIME_24H_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()
private val VAULT_TIME_12H_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

private fun formatVaultReaderTimestamp(
    timestampMillis: Long,
    is24Hour: Boolean,
    locale: Locale = Locale.getDefault(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    val zonedDateTime = Instant.ofEpochMilli(timestampMillis).atZone(zoneId)
    val dateFormatter =
        VAULT_MEDIUM_DATE_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(targetLocale)
        }
    val timeFormatter =
        if (is24Hour) {
            VAULT_TIME_24H_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
                DateTimeFormatter.ofPattern("HH:mm", targetLocale)
            }
        } else {
            VAULT_TIME_12H_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
                DateTimeFormatter.ofPattern("h:mm a", targetLocale)
            }
        }
    return "${zonedDateTime.format(dateFormatter)} • ${zonedDateTime.format(timeFormatter)}"
}

/**
 * Loads full archived SMS or MMS content directly from SQLCipher via [VaultTrashDao]
 * without decrypting binary blobs to disk or writing to `TelephonyProvider`.
 */
internal suspend fun loadArchivedVaultMessageContent(
    dao: VaultTrashDao,
    item: MessageMetaRecord,
): VaultArchivedMessageContent =
    when (item.protocol) {
        MessageProtocol.SMS -> {
            val archived = dao.getArchivedSms(item.messageMetaId)
            VaultArchivedMessageContent(
                meta = item,
                senderAddress = archived?.address?.ifBlank { item.address } ?: item.address,
                timestampMillis = archived?.dateMillis ?: item.timestampMillis,
                subject = archived?.subject?.takeIf { it.isNotBlank() },
                bodyText = archived?.body ?: item.previewSummary,
                attachments = emptyList(),
            )
        }

        MessageProtocol.MMS -> {
            val pdu = dao.getArchivedMmsPdu(item.messageMetaId)
            val addrs = dao.getArchivedMmsAddrs(item.messageMetaId)
            val parts = dao.getArchivedMmsParts(item.messageMetaId)
            val sender =
                addrs
                    .firstOrNull { it.address.isNotBlank() }
                    ?.address
                    ?: item.address
            val textBody =
                parts
                    .filter { it.contentType.equals("text/plain", ignoreCase = true) }
                    .mapNotNull { it.textContent?.takeIf { text -> text.isNotBlank() } }
                    .joinToString(separator = "\n\n")
                    .ifBlank { item.previewSummary }
            val attachments =
                parts
                    .filterNot {
                        it.contentType.equals("application/smil", ignoreCase = true) ||
                            (it.contentType.equals("text/plain", ignoreCase = true) && it.encryptedFileRelativePath == null)
                    }.map { part ->
                        VaultAttachmentMetadata(
                            displayName =
                                part.fileName?.takeIf { it.isNotBlank() }
                                    ?: part.name?.takeIf { it.isNotBlank() }
                                    ?: part.contentLocation?.takeIf { it.isNotBlank() },
                            mimeType = part.contentType,
                            byteSize = part.plaintextByteSize,
                        )
                    }
            val timestampMillis =
                pdu?.dateSeconds?.takeIf { it > 0L }?.let { it * 1000L } ?: item.timestampMillis
            VaultArchivedMessageContent(
                meta = item,
                senderAddress = sender,
                timestampMillis = timestampMillis,
                subject = pdu?.subject?.takeIf { it.isNotBlank() },
                bodyText = textBody,
                attachments = attachments,
            )
        }
    }

/**
 * Batch-loads full archived SMS bodies and MMS subjects/text parts from SQLCipher
 * for in-memory search while Private Vault is unlocked. Never persists or logs queries.
 */
internal suspend fun loadArchivedVaultSearchableText(
    dao: VaultTrashDao,
    items: List<MessageMetaRecord>,
): Map<Long, String> {
    if (items.isEmpty()) return emptyMap()
    val smsIds = items.filter { it.protocol == MessageProtocol.SMS }.map { it.messageMetaId }
    val mmsIds = items.filter { it.protocol == MessageProtocol.MMS }.map { it.messageMetaId }
    val result = HashMap<Long, String>(items.size)

    if (smsIds.isNotEmpty()) {
        dao.getArchivedSmsSearchTextByIds(smsIds).forEach { sms ->
            result[sms.messageMetaId] =
                buildString {
                    append(sms.address)
                    sms.subject?.let {
                        append(' ')
                        append(it)
                    }
                    append(' ')
                    append(sms.body)
                }
        }
    }
    if (mmsIds.isNotEmpty()) {
        val subjectsById =
            dao.getArchivedMmsSubjectsByIds(mmsIds).associateBy(
                keySelector = { it.messageMetaId },
                valueTransform = { it.subject },
            )
        val textPartsById =
            dao.getArchivedMmsTextPartsByIds(mmsIds).groupBy(
                keySelector = { it.messageMetaId },
                valueTransform = { it.textContent },
            )
        mmsIds.forEach { id ->
            val subject = subjectsById[id].orEmpty()
            val textParts = textPartsById[id].orEmpty().joinToString(" ")
            val combined = "$subject $textParts".trim()
            if (combined.isNotEmpty()) {
                result[id] = combined
            }
        }
    }
    return result
}

/**
 * Query-scoped Private Vault search that avoids hydrating all vaulted bodies into memory.
 *
 * 1. Matches in-memory [MessageMetaRecord] fields first.
 * 2. Narrows remaining SMS and MMS candidates in SQLite using escaped `LIKE` predicates for
 *    pure-ASCII tokens (never indexing vaulted rows in `message_search_fts`).
 * 3. Streams surviving archived projections in bounded chunks, evaluating all remaining tokens
 *    with Kotlin `contains(token, ignoreCase = true)` for full Unicode case-folding parity and
 *    discarding each chunk immediately after evaluation.
 */
internal suspend fun searchVaultedMessageIds(
    dao: VaultTrashDao,
    items: List<MessageMetaRecord>,
    query: String,
    chunkSize: Int = VAULT_SEARCH_STREAM_CHUNK_SIZE,
): Set<Long> = PrivateVaultSearchEngine.searchVaultedMessageIds(dao, items, query, chunkSize)

internal fun filterPrivateVaultMessages(
    messages: List<MessageMetaRecord>,
    archivedSearchableTextById: Map<Long, String>,
    query: String,
): List<MessageMetaRecord> {
    val tokens = PrivateVaultSearchEngine.tokenize(query)
    if (tokens.isEmpty()) return messages
    return messages.filter { item ->
        val archivedText = archivedSearchableTextById[item.messageMetaId]
        tokens.all { token ->
            PrivateVaultSearchEngine.metaContainsToken(item, token) ||
                (archivedText != null && archivedText.contains(token, ignoreCase = true))
        }
    }
}

private object PrivateVaultSearchEngine {
    private data class PendingCandidate(
        val messageMetaId: Long,
        val unmatchedTokens: List<String>,
    )

    fun tokenize(query: String): List<String> =
        query
            .trim()
            .split(VAULT_TOKEN_SPLIT)
            .filter { it.isNotEmpty() }

    fun metaContainsToken(
        item: MessageMetaRecord,
        token: String,
    ): Boolean =
        item.displayTitle.contains(token, ignoreCase = true) ||
            item.address.contains(token, ignoreCase = true) ||
            item.previewSummary.contains(token, ignoreCase = true)

    suspend fun searchVaultedMessageIds(
        dao: VaultTrashDao,
        items: List<MessageMetaRecord>,
        query: String,
        chunkSize: Int,
    ): Set<Long> {
        if (items.isEmpty()) return emptySet()
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return items.mapTo(HashSet(items.size)) { it.messageMetaId }

        val effectiveChunkSize = chunkSize.coerceAtLeast(1)
        val matchedIds = HashSet<Long>()
        val pendingSms = mutableListOf<PendingCandidate>()
        val pendingMms = mutableListOf<PendingCandidate>()

        for (item in items) {
            val unmatched = tokens.filterNot { token -> metaContainsToken(item, token) }
            if (unmatched.isEmpty()) {
                matchedIds.add(item.messageMetaId)
            } else if (item.protocol == MessageProtocol.SMS) {
                pendingSms.add(PendingCandidate(item.messageMetaId, unmatched))
            } else {
                pendingMms.add(PendingCandidate(item.messageMetaId, unmatched))
            }
        }

        val pureAsciiTokens = tokens.filter { isPureAscii(it) }
        val narrowedSms = narrowSmsCandidates(dao, pendingSms, pureAsciiTokens)
        val narrowedMms = narrowMmsCandidates(dao, pendingMms, pureAsciiTokens)

        streamVerifySmsCandidates(dao, narrowedSms, effectiveChunkSize, matchedIds)
        streamVerifyMmsCandidates(dao, narrowedMms, effectiveChunkSize, matchedIds)
        return matchedIds
    }

    private fun isPureAscii(token: String): Boolean = token.all { it.code < ASCII_UPPER_BOUND }

    private suspend fun narrowSmsCandidates(
        dao: VaultTrashDao,
        candidates: List<PendingCandidate>,
        pureAsciiTokens: List<String>,
    ): List<PendingCandidate> {
        var remaining = candidates
        for (token in pureAsciiTokens) {
            if (remaining.isEmpty()) break
            currentCoroutineContext().ensureActive()
            val needingToken = remaining.filter { token in it.unmatchedTokens }
            if (needingToken.isEmpty()) continue
            val pattern = buildSqlLikeContainsPattern(token)
            val matchedInSql =
                dao
                    .findArchivedSmsIdsMatchingLike(
                        messageMetaIds = needingToken.map { it.messageMetaId },
                        likePattern = pattern,
                    ).toHashSet()
            remaining =
                remaining.filter { candidate ->
                    token !in candidate.unmatchedTokens || candidate.messageMetaId in matchedInSql
                }
        }
        return remaining
    }

    private suspend fun narrowMmsCandidates(
        dao: VaultTrashDao,
        candidates: List<PendingCandidate>,
        pureAsciiTokens: List<String>,
    ): List<PendingCandidate> {
        var remaining = candidates
        for (token in pureAsciiTokens) {
            if (remaining.isEmpty()) break
            currentCoroutineContext().ensureActive()
            val needingToken = remaining.filter { token in it.unmatchedTokens }
            if (needingToken.isEmpty()) continue
            val pattern = buildSqlLikeContainsPattern(token)
            val candidateIds = needingToken.map { it.messageMetaId }
            val subjectMatches = dao.findArchivedMmsIdsMatchingSubjectLike(candidateIds, pattern).toHashSet()
            val remainingForParts = candidateIds.filterNot { it in subjectMatches }
            val partMatches =
                if (remainingForParts.isNotEmpty()) {
                    dao.findArchivedMmsIdsMatchingTextPartLike(remainingForParts, pattern)
                } else {
                    emptyList()
                }
            val matchedInSql = HashSet<Long>(subjectMatches.size + partMatches.size)
            matchedInSql.addAll(subjectMatches)
            matchedInSql.addAll(partMatches)
            remaining =
                remaining.filter { candidate ->
                    token !in candidate.unmatchedTokens || candidate.messageMetaId in matchedInSql
                }
        }
        return remaining
    }

    private suspend fun streamVerifySmsCandidates(
        dao: VaultTrashDao,
        candidates: List<PendingCandidate>,
        chunkSize: Int,
        matchedIds: MutableSet<Long>,
    ) {
        if (candidates.isEmpty()) return
        for (chunk in candidates.chunked(chunkSize)) {
            currentCoroutineContext().ensureActive()
            val projectionsById =
                dao.getArchivedSmsSearchTextByIds(chunk.map { it.messageMetaId }).associateBy { it.messageMetaId }
            for (candidate in chunk) {
                val sms = projectionsById[candidate.messageMetaId] ?: continue
                if (candidate.unmatchedTokens.all { token -> smsContainsToken(sms, token) }) {
                    matchedIds.add(candidate.messageMetaId)
                }
            }
        }
    }

    private suspend fun streamVerifyMmsCandidates(
        dao: VaultTrashDao,
        candidates: List<PendingCandidate>,
        chunkSize: Int,
        matchedIds: MutableSet<Long>,
    ) {
        if (candidates.isEmpty()) return
        for (chunk in candidates.chunked(chunkSize)) {
            currentCoroutineContext().ensureActive()
            val ids = chunk.map { it.messageMetaId }
            val subjectsById =
                dao.getArchivedMmsSubjectsByIds(ids).associateBy(
                    keySelector = { it.messageMetaId },
                    valueTransform = { it.subject },
                )
            val textPartsById =
                dao.getArchivedMmsTextPartsByIds(ids).groupBy(
                    keySelector = { it.messageMetaId },
                    valueTransform = { it.textContent },
                )
            for (candidate in chunk) {
                val subject = subjectsById[candidate.messageMetaId]
                val parts = textPartsById[candidate.messageMetaId].orEmpty()
                val matchesAll =
                    candidate.unmatchedTokens.all { token ->
                        (subject != null && subject.contains(token, ignoreCase = true)) ||
                            parts.any { part -> part.contains(token, ignoreCase = true) }
                    }
                if (matchesAll) {
                    matchedIds.add(candidate.messageMetaId)
                }
            }
        }
    }

    private fun smsContainsToken(
        sms: ArchivedSmsSearchTextProjection,
        token: String,
    ): Boolean =
        sms.address.contains(token, ignoreCase = true) ||
            sms.subject?.contains(token, ignoreCase = true) == true ||
            sms.body.contains(token, ignoreCase = true)
}

internal fun formatVaultAttachmentSize(byteSize: Long?): String? {
    if (byteSize == null || byteSize < 0L) return null
    return when {
        byteSize < BYTES_PER_KB -> "$byteSize B"
        byteSize < BYTES_PER_MB -> "${byteSize / BYTES_PER_KB} KB"
        else -> String.format(java.util.Locale.US, "%.1f MB", byteSize.toDouble() / BYTES_PER_MB)
    }
}

@Composable
internal fun PrivateVaultSearchBar(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    PrivateSmsSearchField(
        value = searchQuery,
        onValueChange = onSearchQueryChange,
        label = stringResource(R.string.private_vault_search_label),
        placeholder = stringResource(R.string.private_vault_search_placeholder),
        clearButtonContentDescription = stringResource(R.string.private_vault_search_clear_cd),
        clearButtonTestTag = "private_vault_search_clear_btn",
        shape = MaterialTheme.shapes.large,
        colors = OutlinedTextFieldDefaults.colors(),
        leadingIcon = Icons.Filled.Search,
        clearIcon = Icons.Filled.Close,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("private_vault_search_input"),
    )
}

@Composable
internal fun PrivateVaultSelectionBar(
    selectedCount: Int,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onUnvaultSelected: () -> Unit,
    onMoveSelectedToTrash: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PrivateSmsBulkSelectionBar(
        selectedCountText =
            pluralStringResource(
                R.plurals.private_vault_selected_count,
                selectedCount,
                selectedCount,
            ),
        selectAllLabel = stringResource(R.string.private_vault_select_all_cta),
        clearSelectionLabel = stringResource(R.string.private_vault_clear_selection_cta),
        onSelectAll = onSelectAll,
        onClearSelection = onClearSelection,
        modifier = modifier,
        barTestTag = "private_vault_selection_bar",
        selectedCountTestTag = "private_vault_selected_count",
        selectAllTestTag = "private_vault_select_all_btn",
        clearSelectionTestTag = "private_vault_clear_selection_btn",
    ) {
        Button(
            onClick = onUnvaultSelected,
            enabled = selectedCount > 0,
            shape = CircleShape,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("private_vault_bulk_unvault_btn"),
        ) {
            Text(text = stringResource(R.string.vault_detail_unvault_cta))
        }
        OutlinedButton(
            onClick = onMoveSelectedToTrash,
            enabled = selectedCount > 0,
            shape = CircleShape,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("private_vault_bulk_trash_btn"),
        ) {
            Text(text = stringResource(R.string.vault_detail_trash_cta))
        }
    }
}

@Composable
internal fun PrivateVaultNoResultsCard(
    onClearSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AccessibleSearchEmptyStateCard(
        title = stringResource(R.string.private_vault_no_results_title),
        message = stringResource(R.string.private_vault_no_results_body),
        modifier = modifier.testTag("private_vault_no_results_state"),
    ) {
        OutlinedButton(
            onClick = onClearSearch,
            shape = CircleShape,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("private_vault_clear_search_btn"),
        ) {
            Text(text = stringResource(R.string.private_vault_clear_search_cta))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PrivateVaultMessageReaderSheet(
    item: MessageMetaRecord,
    content: VaultArchivedMessageContent?,
    isLoading: Boolean,
    onDismiss: () -> Unit,
    onUnvault: () -> Unit,
    onMoveToTrash: () -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    val context = LocalContext.current
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "private_vault_reader_sheet",
        securePolicy = SecureFlagPolicy.SecureOn,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.displayTitle,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    val senderAddress = content?.senderAddress ?: item.address
                    val timestampMillis = content?.timestampMillis ?: item.timestampMillis
                    val locale = LocalLocale.current.platformLocale
                    val formattedTime =
                        formatVaultReaderTimestamp(
                            timestampMillis = timestampMillis,
                            is24Hour = DateFormat.is24HourFormat(context),
                            locale = locale,
                        )
                    Text(
                        text = "${item.protocol.name} • $senderAddress • $formattedTime",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("vault_reader_metadata"),
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("vault_reader_close_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.private_vault_reader_close_cd),
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            if (isLoading) {
                AccessibleStatusBanner(
                    message = stringResource(R.string.private_vault_reader_loading),
                    severity = AccessibleStatusBannerSeverity.Progress,
                    modifier = Modifier.testTag("vault_reader_loading"),
                )
            } else {
                val subject = content?.subject
                if (!subject.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.private_vault_reader_subject_format, subject),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("vault_reader_subject"),
                    )
                }
                val body = content?.bodyText?.ifBlank { null } ?: item.previewSummary.ifBlank { null }
                Text(
                    text = body ?: stringResource(R.string.private_vault_reader_no_text),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("vault_reader_body"),
                )

                val attachments = content?.attachments.orEmpty()
                if (attachments.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        text = stringResource(R.string.private_vault_reader_attachments_header),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    attachments.forEachIndexed { index, attachment ->
                        val name =
                            attachment.displayName
                                ?: stringResource(R.string.private_vault_reader_attachment_unnamed)
                        val sizeText =
                            formatVaultAttachmentSize(attachment.byteSize)
                                ?: stringResource(R.string.private_vault_reader_attachment_size_unknown)
                        Text(
                            text =
                                stringResource(
                                    R.string.private_vault_reader_attachment_item_format,
                                    name,
                                    attachment.mimeType,
                                    sizeText,
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("vault_reader_attachment_$index"),
                        )
                    }
                }
            }

            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.private_vault_reader_secure_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onUnvault,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("vault_reader_unvault_btn"),
                ) {
                    Text(text = stringResource(R.string.vault_detail_unvault_cta))
                }
                OutlinedButton(
                    onClick = onMoveToTrash,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("vault_reader_trash_btn"),
                ) {
                    Text(text = stringResource(R.string.vault_detail_trash_cta))
                }
            }
        }
    }
}
