package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import kotlinx.coroutines.CancellationException

/**
 * Structured send completion payload emitted when Compose finishes an immediate SMS or MMS send.
 *
 * Single-recipient non-vaulted sends with a resolved [threadId] (`> 0L`) can route directly into
 * `AppRoutes.Conversation`, whereas multi-recipient sends, vaulted targets, or unresolved threads
 * safely fall back to popping Compose off the back stack.
 */
data class ComposeSendCompletion(
    val confirmationMessage: String,
    val recipientAddresses: List<String>,
    val threadId: Long? = null,
    val isTargetVaulted: Boolean = false,
) {
    val singleRecipientAddress: String?
        get() = recipientAddresses.singleOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    val canOpenConversationThread: Boolean
        get() = !isTargetVaulted && singleRecipientAddress != null && (threadId ?: -1L) > 0L
}

/**
 * Local non-vaulted, non-trashed conversation matched for a single selected/committed recipient in
 * Compose so the user can jump directly to the existing thread before sending.
 */
data class ComposeExistingConversationTarget(
    val threadId: Long,
    val senderAddress: String,
    val displayName: String? = null,
)

@Composable
internal fun ExistingConversationJumpBanner(
    target: ComposeExistingConversationTarget,
    onOpenConversation: (ComposeExistingConversationTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    val targetLabel = target.displayName?.takeIf { it.isNotBlank() } ?: target.senderAddress
    val ctaLabel = stringResource(R.string.compose_open_existing_conversation_cta)
    val subtitleLabel = stringResource(R.string.compose_open_existing_conversation_subtitle, targetLabel)
    val contentDesc = stringResource(R.string.compose_open_existing_conversation_cd, targetLabel)

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(ComposeTestTags.EXISTING_CONVERSATION_BANNER)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                },
    ) {
        Surface(
            onClick = { onOpenConversation(target) },
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.cardBorder),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(ComposeTestTags.OPEN_EXISTING_CONVERSATION_BUTTON)
                    .semantics {
                        contentDescription = contentDesc
                    },
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Forum,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = ctaLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = subtitleLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

internal class ComposeExistingConversationResolver(
    private val vaultMembershipResolver: VaultMembershipResolver?,
    private val appMetadataDao: AppMetadataDao?,
    private val boundedMessageQueryDao: BoundedMessageQueryDao?,
    private val inboxThreadSummaryDao: InboxThreadSummaryDao?,
    private val telephonyThreadRepository: TelephonyThreadRepository?,
) {
    @Suppress("TooGenericExceptionCaught")
    suspend fun loadVaultSnapshotOrNull(): VaultMembershipSnapshot? =
        try {
            when {
                vaultMembershipResolver != null -> vaultMembershipResolver.loadSnapshot()
                appMetadataDao != null -> {
                    val preRegistered =
                        VaultPreRegisteredContactsStore(appMetadataDao).getNormalizedAddressesStrict()
                    VaultMembershipSnapshot(vaultedNormalizedAddresses = preRegistered)
                }
                else -> VaultMembershipSnapshot.EMPTY
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Fail closed on database or JSON decode errors so Vault contacts are never exposed.
            null
        }

    suspend fun resolveExistingConversation(
        recipient: String,
        displayName: String? = null,
        preResolvedThreadId: Long? = null,
        hasPreResolvedThreadId: Boolean = false,
        cachedInboxSummaries: List<InboxThreadSummaryEntity>? = null,
    ): ComposeExistingConversationTarget? {
        val trimmedRecipient = recipient.trim()
        val normalizedRecipient = SenderAddressNormalizer.DEFAULT.normalize(trimmedRecipient)
        if (trimmedRecipient.isEmpty() || normalizedRecipient.isEmpty()) return null

        val vaultSnapshot = loadVaultSnapshotOrNull() ?: return null
        if (vaultSnapshot.isVaulted(threadId = null, address = trimmedRecipient)) {
            return null
        }

        val resolved =
            resolveFromBoundedDao(
                trimmedRecipient = trimmedRecipient,
                normalizedRecipient = normalizedRecipient,
                displayName = displayName,
                vaultSnapshot = vaultSnapshot,
            )
                ?: resolveFromInboxSummaryDao(
                    trimmedRecipient = trimmedRecipient,
                    normalizedRecipient = normalizedRecipient,
                    displayName = displayName,
                    vaultSnapshot = vaultSnapshot,
                    cachedInboxSummaries = cachedInboxSummaries,
                )
                ?: resolveFromTelephonyOnlyFallback(
                    trimmedRecipient = trimmedRecipient,
                    displayName = displayName,
                    vaultSnapshot = vaultSnapshot,
                    preResolvedThreadId = preResolvedThreadId,
                    hasPreResolvedThreadId = hasPreResolvedThreadId,
                )

        if (resolved == null || resolved.threadId <= 0L) return null
        if (vaultSnapshot.isVaulted(threadId = resolved.threadId, address = resolved.senderAddress)) {
            return null
        }
        return resolved
    }

    @Suppress("ReturnCount")
    suspend fun resolveSendCompletion(
        recipientList: List<String>,
        cachedExistingTarget: ComposeExistingConversationTarget?,
    ): ComposeSendCompletion {
        val trimmedRecipients = recipientList.map { it.trim() }.filter { it.isNotEmpty() }
        if (trimmedRecipients.size != 1) {
            return ComposeSendCompletion(
                confirmationMessage = "",
                recipientAddresses = trimmedRecipients,
                threadId = null,
                isTargetVaulted = false,
            )
        }
        val recipient = trimmedRecipients.single()
        val normalizedRecipient = SenderAddressNormalizer.DEFAULT.normalize(recipient)
        val vaultSnapshot = loadVaultSnapshotOrNull()
        if (vaultSnapshot == null || vaultSnapshot.isVaulted(threadId = null, address = recipient)) {
            return ComposeSendCompletion(
                confirmationMessage = "",
                recipientAddresses = trimmedRecipients,
                threadId = null,
                isTargetVaulted = true,
            )
        }

        val providerThreadId =
            runCatching { telephonyThreadRepository?.findExistingThreadId(recipient) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
                ?.takeIf { it > 0L }

        val cachedThreadId =
            cachedExistingTarget
                ?.takeIf {
                    it.threadId > 0L &&
                        normalizedRecipient.isNotEmpty() &&
                        SenderAddressNormalizer.DEFAULT.normalize(it.senderAddress) == normalizedRecipient
                }?.threadId

        val resolvedThreadId =
            providerThreadId
                ?: cachedThreadId
                ?: resolveExistingConversation(recipient = recipient)?.threadId

        if (resolvedThreadId != null &&
            vaultSnapshot.isVaulted(threadId = resolvedThreadId, address = recipient)
        ) {
            return ComposeSendCompletion(
                confirmationMessage = "",
                recipientAddresses = trimmedRecipients,
                threadId = null,
                isTargetVaulted = true,
            )
        }

        return ComposeSendCompletion(
            confirmationMessage = "",
            recipientAddresses = trimmedRecipients,
            threadId = resolvedThreadId?.takeIf { it > 0L },
            isTargetVaulted = false,
        )
    }

    private suspend fun resolveFromBoundedDao(
        trimmedRecipient: String,
        normalizedRecipient: String,
        displayName: String?,
        vaultSnapshot: VaultMembershipSnapshot,
    ): ComposeExistingConversationTarget? {
        val dao = boundedMessageQueryDao ?: return null
        val excludedVaultAddresses =
            vaultSnapshot.vaultedNormalizedAddresses
                .take(BoundedMessageQueryDao.MAX_SQL_EXCLUDED_VAULT_ADDRESSES)
        val hasExcluded = excludedVaultAddresses.isNotEmpty()

        val providerBackedMatch =
            runCatching {
                dao.getProviderBackedSendersByNormalizedAddresses(
                    normalizedAddresses = listOf(normalizedRecipient),
                    hasExcludedVaultAddresses = hasExcluded,
                    excludedVaultAddresses =
                        if (hasExcluded) {
                            excludedVaultAddresses
                        } else {
                            BoundedMessageQueryDao.EMPTY_VAULT_ADDRESS_SENTINEL
                        },
                    limit = EXISTING_THREAD_QUERY_LIMIT,
                )
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
                .firstOrNull { row ->
                    row.threadId > 0L &&
                        !vaultSnapshot.isVaulted(threadId = row.threadId, address = row.address)
                }

        if (providerBackedMatch != null) {
            val resolvedAddress = providerBackedMatch.address.trim().ifEmpty { trimmedRecipient }
            val resolvedDisplayName =
                displayName?.takeIf { it.isNotBlank() }
                    ?: providerBackedMatch.displayTitle.trim().takeIf {
                        it.isNotEmpty() && !it.equals(resolvedAddress, ignoreCase = true)
                    }
            return ComposeExistingConversationTarget(
                threadId = providerBackedMatch.threadId,
                senderAddress = resolvedAddress,
                displayName = resolvedDisplayName,
            )
        }

        return findMatchingInboxSummaryInBoundedPages(
            dao = dao,
            normalizedRecipient = normalizedRecipient,
            trimmedRecipient = trimmedRecipient,
            displayName = displayName,
            vaultSnapshot = vaultSnapshot,
        )
    }

    private suspend fun findMatchingInboxSummaryInBoundedPages(
        dao: BoundedMessageQueryDao,
        normalizedRecipient: String,
        trimmedRecipient: String,
        displayName: String?,
        vaultSnapshot: VaultMembershipSnapshot,
    ): ComposeExistingConversationTarget? {
        var cursorTimestamp: Long? = null
        var cursorThreadKey = ""
        repeat(EXISTING_THREAD_MAX_SUMMARY_PAGES) {
            val page =
                runCatching {
                    dao.getInboxThreadSummariesPage(
                        cursorTimestampEpochMs = cursorTimestamp,
                        cursorThreadKey = cursorThreadKey,
                        limit = EXISTING_THREAD_SUMMARY_PAGE_SIZE,
                    )
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
            if (page.isEmpty()) return null
            val match =
                findMatchingSummary(
                    summaries = page,
                    normalizedRecipient = normalizedRecipient,
                    trimmedRecipient = trimmedRecipient,
                    displayName = displayName,
                    vaultSnapshot = vaultSnapshot,
                )
            if (match != null) return match
            if (page.size < EXISTING_THREAD_SUMMARY_PAGE_SIZE) return null
            val last = page.last()
            cursorTimestamp = last.timestampEpochMs
            cursorThreadKey = last.threadKey
        }
        return null
    }

    private suspend fun resolveFromInboxSummaryDao(
        trimmedRecipient: String,
        normalizedRecipient: String,
        displayName: String?,
        vaultSnapshot: VaultMembershipSnapshot,
        cachedInboxSummaries: List<InboxThreadSummaryEntity>? = null,
    ): ComposeExistingConversationTarget? {
        val summaries =
            cachedInboxSummaries
                ?: run {
                    val dao = inboxThreadSummaryDao ?: return null
                    runCatching { dao.getAll() }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(emptyList())
                }
        return findMatchingSummary(
            summaries = summaries,
            normalizedRecipient = normalizedRecipient,
            trimmedRecipient = trimmedRecipient,
            displayName = displayName,
            vaultSnapshot = vaultSnapshot,
        )
    }

    private fun findMatchingSummary(
        summaries: List<InboxThreadSummaryEntity>,
        normalizedRecipient: String,
        trimmedRecipient: String,
        displayName: String?,
        vaultSnapshot: VaultMembershipSnapshot,
    ): ComposeExistingConversationTarget? {
        val match =
            summaries.firstOrNull { summary ->
                summary.threadId > 0L &&
                    SenderAddressNormalizer.DEFAULT.normalize(summary.senderAddress) == normalizedRecipient &&
                    !vaultSnapshot.isVaulted(threadId = summary.threadId, address = summary.senderAddress)
            } ?: return null
        return ComposeExistingConversationTarget(
            threadId = match.threadId,
            senderAddress = match.senderAddress.trim().ifEmpty { trimmedRecipient },
            displayName = displayName?.takeIf { it.isNotBlank() },
        )
    }

    private suspend fun resolveFromTelephonyOnlyFallback(
        trimmedRecipient: String,
        displayName: String?,
        vaultSnapshot: VaultMembershipSnapshot,
        preResolvedThreadId: Long? = null,
        hasPreResolvedThreadId: Boolean = false,
    ): ComposeExistingConversationTarget? {
        if (boundedMessageQueryDao != null || inboxThreadSummaryDao != null) {
            return null
        }
        val threadId =
            if (hasPreResolvedThreadId) {
                preResolvedThreadId?.takeIf { it > 0L }
            } else {
                runCatching { telephonyThreadRepository?.findExistingThreadId(trimmedRecipient) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                    ?.takeIf { it > 0L }
            } ?: return null
        if (vaultSnapshot.isVaulted(threadId = threadId, address = trimmedRecipient)) {
            return null
        }
        return ComposeExistingConversationTarget(
            threadId = threadId,
            senderAddress = trimmedRecipient,
            displayName = displayName?.takeIf { it.isNotBlank() },
        )
    }

    private companion object {
        const val EXISTING_THREAD_QUERY_LIMIT = 5
        const val EXISTING_THREAD_SUMMARY_PAGE_SIZE = 50
        const val EXISTING_THREAD_MAX_SUMMARY_PAGES = 10
    }
}
