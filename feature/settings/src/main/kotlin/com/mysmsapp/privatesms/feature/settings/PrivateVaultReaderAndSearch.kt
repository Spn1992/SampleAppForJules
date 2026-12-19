package com.mysmsapp.privatesms.feature.settings

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import java.util.Date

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
private const val BYTES_PER_KB = 1024L
private const val BYTES_PER_MB = 1024L * 1024L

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
        dao.getArchivedSmsByIds(smsIds).forEach { sms ->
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
        val pdusById = dao.getArchivedMmsPdusByIds(mmsIds).associateBy { it.messageMetaId }
        val partsById = dao.getArchivedMmsPartsByIds(mmsIds).groupBy { it.messageMetaId }
        mmsIds.forEach { id ->
            val subject = pdusById[id]?.subject.orEmpty()
            val textParts =
                partsById[id]
                    .orEmpty()
                    .filter { it.contentType.equals("text/plain", ignoreCase = true) }
                    .mapNotNull { it.textContent }
                    .joinToString(" ")
            val combined = "$subject $textParts".trim()
            if (combined.isNotEmpty()) {
                result[id] = combined
            }
        }
    }
    return result
}

internal fun filterPrivateVaultMessages(
    messages: List<MessageMetaRecord>,
    archivedSearchableTextById: Map<Long, String>,
    query: String,
): List<MessageMetaRecord> {
    val tokens =
        query
            .trim()
            .split(VAULT_TOKEN_SPLIT)
            .filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return messages
    return messages.filter { item ->
        val archivedText = archivedSearchableTextById[item.messageMetaId].orEmpty()
        val haystack = "${item.displayTitle} ${item.address} ${item.previewSummary} $archivedText"
        tokens.all { token -> haystack.contains(token, ignoreCase = true) }
    }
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
    OutlinedTextField(
        value = searchQuery,
        onValueChange = onSearchQueryChange,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("private_vault_search_input"),
        singleLine = true,
        label = { Text(stringResource(R.string.private_vault_search_label)) },
        placeholder = { Text(stringResource(R.string.private_vault_search_placeholder)) },
        leadingIcon = {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
            )
        },
        trailingIcon =
            if (searchQuery.isNotEmpty()) {
                {
                    IconButton(
                        onClick = { onSearchQueryChange("") },
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("private_vault_search_clear_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.private_vault_search_clear_cd),
                        )
                    }
                }
            } else {
                null
            },
        shape = MaterialTheme.shapes.large,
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
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("private_vault_selection_bar"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.private_vault_selected_count,
                            selectedCount,
                            selectedCount,
                        ),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("private_vault_selected_count"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = onSelectAll,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("private_vault_select_all_btn"),
                    ) {
                        Text(text = stringResource(R.string.private_vault_select_all_cta))
                    }
                    TextButton(
                        onClick = onClearSelection,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("private_vault_clear_selection_btn"),
                    ) {
                        Text(text = stringResource(R.string.private_vault_clear_selection_cta))
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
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
    }
}

@Composable
internal fun PrivateVaultNoResultsCard(
    onClearSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("private_vault_no_results_state"),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.private_vault_no_results_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.private_vault_no_results_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
                    val formattedTime =
                        DateFormat.getMediumDateFormat(context).format(Date(timestampMillis)) +
                            " • " +
                            DateFormat.getTimeFormat(context).format(Date(timestampMillis))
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
                Text(
                    text = stringResource(R.string.private_vault_reader_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
