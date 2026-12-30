package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsSearchTextProjection
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.buildSqlLikeContainsPattern
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleSearchEmptyStateCard
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsBulkSelectionBar
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.SensitiveSelectionContainer
import com.mysmsapp.privatesms.core.designsystem.localizedAttachmentMediaLabel
import com.mysmsapp.privatesms.core.designsystem.localizedAttachmentSize
import com.mysmsapp.privatesms.core.designsystem.localizedLabel
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Immutable
data class VaultAttachmentMetadata(
    val displayName: String?,
    val mimeType: String,
    val byteSize: Long?,
    val encryptedAttachment: EncryptedAttachmentMetadata? = null,
) {
    val isImageAttachment: Boolean
        get() = mimeType.trim().lowercase(Locale.ROOT).startsWith("image/")

    val isVideoAttachment: Boolean
        get() = mimeType.trim().lowercase(Locale.ROOT).startsWith("video/")

    val isPreviewableImage: Boolean
        get() = isImageAttachment && encryptedAttachment != null
}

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
internal const val VAULT_CLIPBOARD_AUTO_CLEAR_SECONDS = 60
internal const val VAULT_COPY_FEEDBACK_DURATION_MS = 3_000L
private const val ASCII_UPPER_BOUND = 128
private const val TIME_SKELETON_24H = "Hm"
private const val TIME_SKELETON_12H = "hm"

private data class VaultTimeFormatterKey(
    val locale: Locale,
    val is24Hour: Boolean,
)

private val VAULT_MEDIUM_DATE_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()
private val VAULT_TIME_FORMATTERS = ConcurrentHashMap<VaultTimeFormatterKey, DateTimeFormatter>()

internal fun formatVaultReaderTimestamp(
    context: Context,
    timestampMillis: Long,
    is24Hour: Boolean = DateFormat.is24HourFormat(context),
    locale: Locale = Locale.getDefault(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    val zonedDateTime = Instant.ofEpochMilli(timestampMillis).atZone(zoneId)
    val dateFormatter =
        VAULT_MEDIUM_DATE_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(targetLocale)
        }
    val timeFormatter =
        VAULT_TIME_FORMATTERS.computeIfAbsent(VaultTimeFormatterKey(locale, is24Hour)) { key ->
            val skeleton = if (key.is24Hour) TIME_SKELETON_24H else TIME_SKELETON_12H
            runCatching {
                val pattern = DateFormat.getBestDateTimePattern(key.locale, skeleton)
                DateTimeFormatter.ofPattern(pattern, key.locale)
            }.getOrElse {
                DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(key.locale)
            }
        }
    return context.getString(
        R.string.private_vault_reader_date_time_format,
        zonedDateTime.format(dateFormatter),
        zonedDateTime.format(timeFormatter),
    )
}

/**
 * Loads full archived SMS or MMS content directly from SQLCipher via [VaultTrashDao]
 * without decrypting binary blobs to disk or writing to `TelephonyProvider`.
 */
internal suspend fun loadArchivedVaultMessageContent(
    dao: VaultTrashDao,
    item: MessageMetaRecord,
): VaultArchivedMessageContent = PrivateVaultContentLoader.loadMessageContent(dao = dao, item = item)

/**
 * Batch-loads full archived SMS and MMS content for a thread via chunked [VaultTrashDao] queries
 * without decrypting binary blobs to disk or writing to `TelephonyProvider`.
 *
 * Callers that already observe SMS envelopes via [VaultTrashDao.observeArchivedSmsForVaultThread]
 * should pass only MMS records so zero SMS queries are executed.
 */
internal suspend fun loadArchivedVaultThreadContent(
    dao: VaultTrashDao,
    items: List<MessageMetaRecord>,
): Map<Long, VaultArchivedMessageContent> = PrivateVaultContentLoader.loadThreadContent(dao = dao, items = items)

private object PrivateVaultContentLoader {
    suspend fun loadMessageContent(
        dao: VaultTrashDao,
        item: MessageMetaRecord,
    ): VaultArchivedMessageContent =
        when (item.protocol) {
            MessageProtocol.SMS -> {
                mapArchivedSmsContent(
                    item = item,
                    archived = dao.getArchivedSms(item.messageMetaId),
                )
            }

            MessageProtocol.MMS -> {
                mapArchivedMmsContent(
                    item = item,
                    pdu = dao.getArchivedMmsPdu(item.messageMetaId),
                    addrs = dao.getArchivedMmsAddrs(item.messageMetaId),
                    parts = dao.getArchivedMmsParts(item.messageMetaId),
                )
            }
        }

    suspend fun loadThreadContent(
        dao: VaultTrashDao,
        items: List<MessageMetaRecord>,
    ): Map<Long, VaultArchivedMessageContent> {
        if (items.isEmpty()) return emptyMap()
        val smsItems = mutableListOf<MessageMetaRecord>()
        val mmsItems = mutableListOf<MessageMetaRecord>()
        for (item in items) {
            when (item.protocol) {
                MessageProtocol.SMS -> smsItems.add(item)
                MessageProtocol.MMS -> mmsItems.add(item)
            }
        }

        val smsById =
            if (smsItems.isEmpty()) {
                emptyMap()
            } else {
                dao.getArchivedSmsByIds(smsItems.map { it.messageMetaId }).associateBy { it.messageMetaId }
            }

        val pdusById: Map<Long, ArchivedMmsPduEntity>
        val addrsById: Map<Long, List<ArchivedMmsAddrEntity>>
        val partsById: Map<Long, List<ArchivedMmsPartEntity>>
        if (mmsItems.isEmpty()) {
            pdusById = emptyMap()
            addrsById = emptyMap()
            partsById = emptyMap()
        } else {
            val mmsIds = mmsItems.map { it.messageMetaId }
            pdusById = dao.getArchivedMmsPdusByIds(mmsIds).associateBy { it.messageMetaId }
            addrsById = dao.getArchivedMmsAddrsByIds(mmsIds).groupBy { it.messageMetaId }
            partsById = dao.getArchivedMmsPartsByIds(mmsIds).groupBy { it.messageMetaId }
        }

        val resolved = LinkedHashMap<Long, VaultArchivedMessageContent>(items.size)
        for (item in items) {
            resolved[item.messageMetaId] =
                when (item.protocol) {
                    MessageProtocol.SMS ->
                        mapArchivedSmsContent(
                            item = item,
                            archived = smsById[item.messageMetaId],
                        )

                    MessageProtocol.MMS ->
                        mapArchivedMmsContent(
                            item = item,
                            pdu = pdusById[item.messageMetaId],
                            addrs = addrsById[item.messageMetaId].orEmpty(),
                            parts = partsById[item.messageMetaId].orEmpty(),
                        )
                }
        }
        return resolved
    }

    private fun mapArchivedSmsContent(
        item: MessageMetaRecord,
        archived: ArchivedSmsEnvelopeEntity?,
    ): VaultArchivedMessageContent =
        VaultArchivedMessageContent(
            meta = item,
            senderAddress = archived?.address?.ifBlank { item.address } ?: item.address,
            timestampMillis = archived?.dateMillis ?: item.timestampMillis,
            subject = archived?.subject?.takeIf { it.isNotBlank() },
            bodyText = archived?.body ?: item.previewSummary,
            attachments = emptyList(),
        )

    private fun mapArchivedMmsContent(
        item: MessageMetaRecord,
        pdu: ArchivedMmsPduEntity?,
        addrs: List<ArchivedMmsAddrEntity>,
        parts: List<ArchivedMmsPartEntity>,
    ): VaultArchivedMessageContent {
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
                }.map { part -> part.toVaultAttachmentMetadata() }
        val timestampMillis =
            pdu?.dateSeconds?.takeIf { it > 0L }?.let { it * 1000L } ?: item.timestampMillis
        return VaultArchivedMessageContent(
            meta = item,
            senderAddress = sender,
            timestampMillis = timestampMillis,
            subject = pdu?.subject?.takeIf { it.isNotBlank() },
            bodyText = textBody,
            attachments = attachments,
        )
    }

    private fun ArchivedMmsPartEntity.toVaultAttachmentMetadata(): VaultAttachmentMetadata {
        val isTextPart = contentType.trim().startsWith("text/", ignoreCase = true)
        return VaultAttachmentMetadata(
            displayName =
                fileName?.takeIf { it.isNotBlank() }
                    ?: name?.takeIf { it.isNotBlank() }
                    ?: contentLocation?.takeIf { it.isNotBlank() },
            mimeType = contentType,
            byteSize = plaintextByteSize,
            encryptedAttachment = if (isTextPart) null else toDomainPart().encryptedAttachment,
        )
    }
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

internal object PrivateVaultReaderCopyFeedbackHelper {
    fun resolveAutoDismissMillis(
        severity: AccessibleStatusBannerSeverity,
        accessibilityManager: AccessibilityManager?,
    ): Long? {
        if (severity != AccessibleStatusBannerSeverity.Info) return null
        val recommendedTimeoutMillis =
            accessibilityManager?.calculateRecommendedTimeoutMillis(
                originalTimeoutMillis = VAULT_COPY_FEEDBACK_DURATION_MS,
                containsIcons = false,
                containsText = true,
                containsControls = true,
            )
        return if (recommendedTimeoutMillis != null && recommendedTimeoutMillis > VAULT_COPY_FEEDBACK_DURATION_MS) {
            null
        } else {
            VAULT_COPY_FEEDBACK_DURATION_MS
        }
    }

    @Composable
    fun Banner(
        feedback: Pair<String, AccessibleStatusBannerSeverity>?,
        onDismiss: () -> Unit,
    ) {
        val (message, severity) = feedback ?: return
        val dismissContentColor =
            if (severity == AccessibleStatusBannerSeverity.Error) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            }
        AccessibleStatusBanner(
            message = message,
            severity = severity,
            statusTextTestTag = "vault_reader_copy_feedback",
            modifier = Modifier.testTag("vault_reader_copy_feedback_banner"),
            actionsContent = {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("vault_reader_copy_feedback_dismiss_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.private_vault_reader_copy_feedback_dismiss),
                        style = MaterialTheme.typography.labelLarge,
                        color = dismissContentColor,
                    )
                }
            },
        )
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
    onUserInteraction: () -> Unit = {},
    onCopyText: ((String) -> ClipboardCopyResult)? = null,
    onOpenPhotoPreview: ((List<VaultAttachmentMetadata>, Int) -> Unit)? = null,
    onLoadVaultThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)? = null,
) {
    FlagSecureScreenEffect(enabled = true)
    val context = LocalContext.current
    val accessibilityManager = LocalAccessibilityManager.current
    val copyClipLabel = stringResource(R.string.private_vault_reader_copy_clip_label)
    val copySuccessMessage =
        stringResource(R.string.private_vault_reader_copy_success, VAULT_CLIPBOARD_AUTO_CLEAR_SECONDS)
    val copyFailedMessage = stringResource(R.string.private_vault_reader_copy_failed)
    var copyFeedback by remember(item.messageMetaId) { mutableStateOf<Pair<String, AccessibleStatusBannerSeverity>?>(null) }

    LaunchedEffect(copyFeedback, accessibilityManager) {
        val autoDismissMillis =
            copyFeedback?.let { (_, severity) ->
                PrivateVaultReaderCopyFeedbackHelper.resolveAutoDismissMillis(
                    severity = severity,
                    accessibilityManager = accessibilityManager,
                )
            } ?: return@LaunchedEffect
        delay(autoDismissMillis)
        copyFeedback = null
    }

    val subject = content?.subject?.takeIf { it.isNotBlank() }
    val body = content?.bodyText?.ifBlank { null } ?: item.previewSummary.ifBlank { null }
    val copyableText =
        remember(subject, body) {
            listOfNotNull(subject, body).joinToString(separator = "\n\n")
        }
    val updateCopyFeedback: (ClipboardCopyResult) -> Unit = { result ->
        copyFeedback =
            if (result.isSuccess) {
                copySuccessMessage to AccessibleStatusBannerSeverity.Info
            } else {
                copyFailedMessage to AccessibleStatusBannerSeverity.Error
            }
    }
    val copySensitiveText: (String) -> Unit = { text ->
        onUserInteraction()
        val result =
            if (onCopyText != null) {
                onCopyText(text)
            } else {
                SensitiveClipboardCopier.copyTextWithResult(
                    context = context,
                    label = copyClipLabel,
                    text = text,
                    isSensitive = true,
                    autoClearDelaySeconds = VAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                )
            }
        updateCopyFeedback(result)
    }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "private_vault_reader_sheet",
        securePolicy = SecureFlagPolicy.SecureOn,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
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
                            context = context,
                            timestampMillis = timestampMillis,
                            is24Hour = DateFormat.is24HourFormat(context),
                            locale = locale,
                        )
                    val protocolLabel = item.protocol.localizedLabel()
                    Text(
                        text =
                            stringResource(
                                R.string.private_vault_reader_metadata_format,
                                protocolLabel,
                                senderAddress,
                                formattedTime,
                            ),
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

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .testTag("vault_reader_scroll_content"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (isLoading) {
                    AccessibleStatusBanner(
                        message = stringResource(R.string.private_vault_reader_loading),
                        severity = AccessibleStatusBannerSeverity.Progress,
                        modifier = Modifier.testTag("vault_reader_loading"),
                    )
                } else {
                    SensitiveSelectionContainer(
                        isSensitive = true,
                        autoClearDelaySeconds = VAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                        clipLabel = copyClipLabel,
                        onCopyText = onCopyText,
                        onSensitiveCopy = { result ->
                            onUserInteraction()
                            updateCopyFeedback(result)
                        },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("vault_reader_selection_container"),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (subject != null) {
                                Text(
                                    text = stringResource(R.string.private_vault_reader_subject_format, subject),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.testTag("vault_reader_subject"),
                                )
                            }
                            Text(
                                text = body ?: stringResource(R.string.private_vault_reader_no_text),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("vault_reader_body"),
                            )
                        }
                    }

                    val attachments = content?.attachments.orEmpty()
                    if (attachments.isNotEmpty()) {
                        PrivateVaultReaderAttachmentsSection(
                            attachments = attachments,
                            onUserInteraction = onUserInteraction,
                            onOpenPhotoPreview = onOpenPhotoPreview,
                            onLoadVaultThumbnail = onLoadVaultThumbnail,
                        )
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
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("vault_reader_footer"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateVaultReaderCopyFeedbackHelper.Banner(
                    feedback = copyFeedback,
                    onDismiss = {
                        onUserInteraction()
                        copyFeedback = null
                    },
                )

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { copySensitiveText(copyableText) },
                        enabled = !isLoading && copyableText.isNotBlank(),
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("vault_reader_copy_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = stringResource(R.string.private_vault_reader_copy_cta))
                    }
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
}

@Suppress("LongMethod")
@Composable
private fun PrivateVaultReaderAttachmentsSection(
    attachments: List<VaultAttachmentMetadata>,
    onUserInteraction: () -> Unit,
    onOpenPhotoPreview: ((List<VaultAttachmentMetadata>, Int) -> Unit)?,
    onLoadVaultThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)?,
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text(
        text = stringResource(R.string.private_vault_reader_attachments_header),
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { heading() },
    )
    val previewableImages =
        remember(attachments) {
            attachments.filter { it.isPreviewableImage }
        }
    attachments.forEachIndexed { index, attachment ->
        val name =
            attachment.displayName
                ?: stringResource(R.string.private_vault_reader_attachment_unnamed)
        val mediaLabel = localizedAttachmentMediaLabel(attachment.mimeType)
        val sizeText =
            localizedAttachmentSize(attachment.byteSize)
                ?: stringResource(R.string.private_vault_reader_attachment_size_unknown)
        val summaryText =
            stringResource(
                R.string.private_vault_reader_attachment_item_format,
                name,
                mediaLabel,
                sizeText,
            )
        if (attachment.isPreviewableImage && onOpenPhotoPreview != null) {
            val previewIndex = previewableImages.indexOf(attachment).coerceAtLeast(0)
            val previewActionLabel =
                stringResource(R.string.private_vault_reader_attachment_preview_cd, name)
            val thumbnailState =
                rememberVaultThumbnailState(
                    metadata = attachment.encryptedAttachment,
                    onLoadVaultThumbnail = onLoadVaultThumbnail,
                )
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = previewActionLabel,
                        ) {
                            onUserInteraction()
                            onOpenPhotoPreview(previewableImages, previewIndex)
                        }.testTag("vault_reader_attachment_$index"),
            ) {
                if (thumbnailState !is VaultThumbnailLoadState.Failed) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VaultInlinePhotoThumbnailBox(
                            state = thumbnailState,
                            imageContentDescription = null,
                            loadingContentDescription = null,
                            showExpandBadge = true,
                            imageTestTag = "vault_reader_attachment_thumbnail_$index",
                            loadingTestTag = "vault_reader_attachment_loading_$index",
                        )
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = summaryText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.private_vault_reader_attachment_preview_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                } else {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = summaryText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.private_vault_reader_attachment_preview_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vault_reader_attachment_$index"),
                )
                Text(
                    text = stringResource(R.string.private_vault_reader_attachment_in_vault_only_notice),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vault_reader_attachment_notice_$index"),
                )
            }
        }
    }
}
