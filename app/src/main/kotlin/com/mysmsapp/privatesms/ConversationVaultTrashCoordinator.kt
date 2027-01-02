package com.mysmsapp.privatesms

import android.content.Context
import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadReplyDraftMetadataKeys
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadDraftTarget
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import dagger.Lazy
import kotlinx.coroutines.Deferred
import java.util.Locale

/**
 * Shared internal coordinator for vault-lock, trash, batch-trash, and undo-restore transitions
 * used by both [MainActivity] and [BubbleConversationActivity].
 *
 * Ensures every [VaultTrashStateMachine] transition, Room DAO lookup, provider reconciliation, and
 * inbox refresh uses [runSuspendCatching], clears active notifications, Bubbles, and launcher
 * shortcuts immediately after successful vault-lock or full-thread trash transitions, and refreshes
 * the inbox in a consistent order.
 */
@Suppress("LongParameterList")
internal class ConversationVaultTrashCoordinator(
    private val context: Context,
    private val privateSmsDatabase: Lazy<PrivateSmsDatabase>,
    private val vaultTrashStateMachine: Lazy<VaultTrashStateMachine>,
    private val telephonySyncReconciler: Lazy<TelephonySyncReconciler>,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val smsNotificationDispatcher: Lazy<SmsNotificationDispatcher>? = null,
    private val telephonyThreadRepository: Lazy<TelephonyThreadRepository>? = null,
    private val draftMmsAttachmentStore: Lazy<DraftMmsAttachmentStore>? = null,
) {
    suspend fun transitionThreadsInVaultTrash(
        threads: List<InboxThreadSummary>,
        moveToTrash: Boolean,
    ): List<Long> {
        if (threads.isEmpty()) return emptyList()
        val matchingIds =
            runSuspendCatching {
                resolveThreadsMetaIdsBounded(
                    boundedMessageQueryDao = privateSmsDatabase.get().boundedMessageQueryDao(),
                    threads = threads,
                    reconcileFull = { telephonySyncReconciler.get().reconcileWithProvider() },
                )
            }.getOrDefault(emptyList())
        val transitioned = executeVaultTrashTransition(matchingIds, moveToTrash)
        if (transitioned.isNotEmpty()) {
            runSuspendCatching {
                cleanupPrivacySurfacesForThreads(threads, clearAutoDeleteTimers = moveToTrash)
            }
        }
        runSuspendCatching { backgroundInboxSorter.refreshInboxIfAuthorized() }
        return transitioned
    }

    suspend fun transitionSenderInVaultTrash(
        senderAddress: String,
        threadId: Long = -1L,
        moveToTrash: Boolean,
    ): List<Long> {
        val normalized = senderAddress.trim()
        if (threadId <= 0L && normalized.isEmpty()) return emptyList()
        val matchingIds =
            runSuspendCatching {
                resolveConversationMetaIdsBounded(
                    boundedMessageQueryDao = privateSmsDatabase.get().boundedMessageQueryDao(),
                    senderAddress = normalized,
                    threadId = threadId,
                    reconcileFull = { telephonySyncReconciler.get().reconcileWithProvider() },
                )
            }.getOrDefault(emptyList())
        val transitioned = executeVaultTrashTransition(matchingIds, moveToTrash)
        if (transitioned.isNotEmpty()) {
            runSuspendCatching {
                cleanupPrivacySurfacesForConversation(
                    threadId = threadId.takeIf { it > 0L },
                    senderAddress = normalized.takeIf { it.isNotEmpty() },
                    clearAutoDeleteTimer = moveToTrash,
                )
            }
        }
        runSuspendCatching { backgroundInboxSorter.refreshInboxIfAuthorized() }
        return transitioned
    }

    suspend fun moveSingleMessageToTrash(messageId: String): List<Long> = moveMessagesToTrashBatch(listOf(messageId))[messageId].orEmpty()

    suspend fun moveMessagesToTrashBatch(messageIds: List<String>): Map<String, List<Long>> {
        if (messageIds.isEmpty()) return emptyMap()
        val resolvedByMessageId =
            runSuspendCatching {
                resolveBatchMessageMetaIdsForTrash(
                    messageIds = messageIds,
                    vaultTrashDao = privateSmsDatabase.get().vaultTrashDao(),
                    reconcileSingleUri = { uri ->
                        telephonySyncReconciler.get().reconcileWithProvider(triggeredUri = uri)
                    },
                )
            }.getOrDefault(emptyMap())
        val allMetaIds = resolvedByMessageId.values.distinct()
        if (allMetaIds.isEmpty()) return emptyMap()
        val moved =
            runSuspendCatching {
                vaultTrashStateMachine.get().moveToTrash(allMetaIds)
                true
            }.getOrDefault(false)
        runSuspendCatching { backgroundInboxSorter.refreshInboxIfAuthorized() }
        return if (moved) {
            resolvedByMessageId.mapValues { (_, metaId) -> listOf(metaId) }
        } else {
            emptyMap()
        }
    }

    suspend fun restoreTrashedMessages(
        messageIds: List<String>,
        trashedMetaIdsByMessageId: MutableMap<String, Deferred<List<Long>>>,
    ): List<Long> {
        val inFlightDeferreds =
            buildMap {
                for (messageId in messageIds) {
                    trashedMetaIdsByMessageId.remove(messageId)?.let { put(messageId, it) }
                }
            }
        val allIdsToRestore =
            runSuspendCatching {
                val vaultTrashDao = privateSmsDatabase.get().vaultTrashDao()
                resolveBatchTrashedMetaIdsForUndo(
                    messageIds = messageIds,
                    inFlightTrashDeferreds = inFlightDeferreds,
                    vaultTrashDao = vaultTrashDao,
                )
            }.getOrDefault(emptyList())
        if (allIdsToRestore.isEmpty()) return emptyList()
        val restored = restoreTrashedMetaIds(allIdsToRestore)
        return if (restored) allIdsToRestore else emptyList()
    }

    suspend fun restoreTrashedMetaIds(metaIds: List<Long>): Boolean {
        if (metaIds.isEmpty()) return false
        val restoreResult =
            runSuspendCatching {
                vaultTrashStateMachine.get().restoreFromTrash(metaIds)
            }
        runSuspendCatching { backgroundInboxSorter.refreshInboxIfAuthorized() }
        return restoreResult.isSuccess
    }

    private suspend fun executeVaultTrashTransition(
        matchingIds: List<Long>,
        moveToTrash: Boolean,
    ): List<Long> {
        if (matchingIds.isEmpty()) return emptyList()
        return runSuspendCatching {
            if (moveToTrash) {
                vaultTrashStateMachine.get().moveToTrash(matchingIds)
            } else {
                vaultTrashStateMachine.get().lockToVault(matchingIds)
            }
            matchingIds
        }.getOrDefault(emptyList())
    }

    private suspend fun cleanupPrivacySurfacesForThreads(
        threads: List<InboxThreadSummary>,
        clearAutoDeleteTimers: Boolean = false,
    ) {
        val threadIds = LinkedHashSet<Long>()
        val senderAddresses = LinkedHashSet<String>()
        val autoDeleteCandidateKeys = LinkedHashSet<String>()
        val conversationsToCancel = ArrayList<Pair<Long?, String?>>(threads.size)
        for (thread in threads) {
            val validThreadId = thread.threadId.takeIf { it > 0L }
            val trimmedSender = thread.senderAddress.trim().takeIf { it.isNotEmpty() }
            if (validThreadId != null) threadIds.add(validThreadId)
            if (trimmedSender != null) senderAddresses.add(trimmedSender)
            if (validThreadId != null || trimmedSender != null) {
                conversationsToCancel.add(validThreadId to trimmedSender)
            }
            if (clearAutoDeleteTimers) {
                autoDeleteCandidateKeys.addAll(
                    SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                        threadId = validThreadId ?: -1L,
                        senderAddress = trimmedSender.orEmpty(),
                        includeSenderKeysWithThreadId = true,
                        includeLowercaseRawSender = true,
                    ),
                )
            }
        }
        if (conversationsToCancel.isNotEmpty()) {
            runSuspendCatching {
                smsNotificationDispatcher
                    ?.get()
                    ?.cancelConversationNotifications(conversationsToCancel)
            }
        }
        clearPersistedDraftsForConversations(
            privateSmsDatabase = privateSmsDatabase,
            telephonyThreadRepository = telephonyThreadRepository,
            draftMmsAttachmentStore = draftMmsAttachmentStore,
            appPackageName = context.packageName,
            conversations = conversationsToCancel,
        )
        clearPinnedMessagesForThreads(threadIds)
        if (clearAutoDeleteTimers) {
            clearThreadAutoDeleteTimers(privateSmsDatabase, autoDeleteCandidateKeys)
        }
        ConversationShortcutManager.revokeConversationShortcuts(
            context = context,
            threadIds = threadIds,
            senderAddresses = senderAddresses,
        )
    }

    private suspend fun cleanupPrivacySurfacesForConversation(
        threadId: Long?,
        senderAddress: String?,
        clearAutoDeleteTimer: Boolean = false,
    ) {
        runSuspendCatching {
            smsNotificationDispatcher
                ?.get()
                ?.cancelConversationNotification(threadId = threadId, sender = senderAddress)
        }
        clearPersistedDraftsForConversations(
            privateSmsDatabase = privateSmsDatabase,
            telephonyThreadRepository = telephonyThreadRepository,
            draftMmsAttachmentStore = draftMmsAttachmentStore,
            appPackageName = context.packageName,
            conversations = listOf(threadId to senderAddress),
        )
        clearPinnedMessagesForThreads(listOfNotNull(threadId))
        if (clearAutoDeleteTimer) {
            clearThreadAutoDeleteTimers(
                privateSmsDatabase,
                SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                    threadId = threadId ?: -1L,
                    senderAddress = senderAddress.orEmpty(),
                    includeSenderKeysWithThreadId = true,
                    includeLowercaseRawSender = true,
                ),
            )
        }
        ConversationShortcutManager.revokeConversationShortcuts(
            context = context,
            threadIds = listOfNotNull(threadId),
            senderAddresses = listOfNotNull(senderAddress),
        )
    }

    private suspend fun clearPinnedMessagesForThreads(threadIds: Collection<Long>) {
        val validThreadIds = threadIds.filter { it > 0L }
        if (validThreadIds.isEmpty()) return
        runSuspendCatching {
            privateSmsDatabase.get().pinnedMessageDao().unpinThreads(validThreadIds)
        }
    }
}

private suspend fun clearThreadAutoDeleteTimers(
    privateSmsDatabase: Lazy<PrivateSmsDatabase>,
    candidateKeys: Collection<String>,
) {
    if (candidateKeys.isEmpty()) return
    runSuspendCatching {
        privateSmsDatabase.get().threadAutoDeleteDao().deleteByThreadKeys(candidateKeys.toList())
    }
}

@Suppress("LongParameterList")
private suspend fun clearPersistedDraftsForConversations(
    privateSmsDatabase: Lazy<PrivateSmsDatabase>,
    telephonyThreadRepository: Lazy<TelephonyThreadRepository>?,
    draftMmsAttachmentStore: Lazy<DraftMmsAttachmentStore>?,
    appPackageName: String?,
    conversations: Collection<Pair<Long?, String?>>,
) {
    if (conversations.isEmpty()) return
    val threadRepository =
        telephonyThreadRepository?.let { lazyRepo ->
            runSuspendCatching { lazyRepo.get() }.getOrNull()
        }
    if (threadRepository != null) {
        val draftTargets =
            conversations.mapNotNull { (threadId, senderAddress) ->
                val validThreadId = threadId?.takeIf { it > 0L }
                val trimmedSender = senderAddress?.trim()?.takeIf { it.isNotEmpty() }
                if (validThreadId == null && trimmedSender == null) {
                    null
                } else {
                    ThreadDraftTarget(
                        threadId = validThreadId ?: -1L,
                        fallbackAddress = trimmedSender,
                    )
                }
            }
        if (draftTargets.isNotEmpty()) {
            runSuspendCatching {
                threadRepository.clearDrafts(draftTargets)
            }
        }
    }
    val metadataDraftKeys = buildReplyDraftMetadataKeys(conversations)
    if (metadataDraftKeys.isNotEmpty()) {
        deleteStagedDraftFilesForMetadataKeys(
            privateSmsDatabase = privateSmsDatabase,
            draftMmsAttachmentStore = draftMmsAttachmentStore,
            appPackageName = appPackageName,
            metadataDraftKeys = metadataDraftKeys,
        )
        runSuspendCatching {
            val appMetadataDao = privateSmsDatabase.get().appMetadataDao()
            for (chunk in metadataDraftKeys.chunked(DRAFT_METADATA_KEY_CHUNK_SIZE)) {
                appMetadataDao.deleteByKeys(chunk)
            }
        }
    }
}

private const val DRAFT_METADATA_KEY_CHUNK_SIZE = 200
private const val REPLY_DRAFT_ATTACHMENTS_KEY_PREFIX = "reply_draft_attachments:"

private suspend fun deleteStagedDraftFilesForMetadataKeys(
    privateSmsDatabase: Lazy<PrivateSmsDatabase>,
    draftMmsAttachmentStore: Lazy<DraftMmsAttachmentStore>?,
    appPackageName: String?,
    metadataDraftKeys: List<String>,
) {
    val attachmentStore =
        draftMmsAttachmentStore?.let { lazyStore ->
            runSuspendCatching { lazyStore.get() }.getOrNull()
        } ?: return
    val attachmentKeys = metadataDraftKeys.filter { it.startsWith(REPLY_DRAFT_ATTACHMENTS_KEY_PREFIX) }
    if (attachmentKeys.isEmpty()) return
    runSuspendCatching {
        val appMetadataDao = privateSmsDatabase.get().appMetadataDao()
        val seenUris = HashSet<String>()
        val uniqueAttachments = ArrayList<com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment>()
        for (chunk in attachmentKeys.chunked(DRAFT_METADATA_KEY_CHUNK_SIZE)) {
            for (entity in appMetadataDao.getByKeys(chunk)) {
                val decoded =
                    MmsDraftAttachmentCodec.decodeAttachments(
                        serialized = entity.metadataValue,
                        appPackageName = appPackageName,
                    )
                for (attachment in decoded) {
                    if (seenUris.add(attachment.uri)) {
                        uniqueAttachments += attachment
                    }
                }
            }
        }
        if (uniqueAttachments.isNotEmpty()) {
            attachmentStore.deleteStagedAttachments(uniqueAttachments)
        }
    }
}

private val REPLY_DRAFT_METADATA_PREFIXES = ThreadReplyDraftMetadataKeys.ALL_REPLY_DRAFT_KEY_PREFIXES

internal fun buildReplyDraftMetadataKeys(conversations: Collection<Pair<Long?, String?>>): List<String> {
    val keys = LinkedHashSet<String>()
    for ((threadId, senderAddress) in conversations) {
        val validThreadId = threadId?.takeIf { it > 0L }
        if (validThreadId != null) {
            for (prefix in REPLY_DRAFT_METADATA_PREFIXES) {
                keys.add("${prefix}thread:$validThreadId")
            }
        }
        val trimmedSender = senderAddress?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val rawLower = trimmedSender.lowercase(Locale.ROOT)
        for (prefix in REPLY_DRAFT_METADATA_PREFIXES) {
            keys.add("${prefix}addr:$rawLower")
        }
        val normalizedLower = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender).lowercase(Locale.ROOT)
        if (normalizedLower.isNotEmpty() && normalizedLower != rawLower) {
            for (prefix in REPLY_DRAFT_METADATA_PREFIXES) {
                keys.add("${prefix}addr:$normalizedLower")
            }
        }
    }
    return keys.toList()
}

/**
 * Shared internal factory for lazily constructing [ConversationVaultTrashCoordinator] across
 * activity hosts ([MainActivity] and [BubbleConversationActivity]), preserving wiring and safely
 * guarding against uninitialized `lateinit` fields.
 */
@Suppress("LongParameterList")
internal fun Context.lazyConversationVaultTrashCoordinator(
    privateSmsDatabase: () -> Lazy<PrivateSmsDatabase>,
    vaultTrashStateMachine: () -> Lazy<VaultTrashStateMachine>,
    telephonySyncReconciler: () -> Lazy<TelephonySyncReconciler>,
    backgroundInboxSorter: () -> BackgroundInboxSorter,
    smsNotificationDispatcher: () -> Lazy<SmsNotificationDispatcher>?,
    telephonyThreadRepository: () -> Lazy<TelephonyThreadRepository>? = { null },
    draftMmsAttachmentStore: () -> Lazy<DraftMmsAttachmentStore>? = { null },
): kotlin.Lazy<ConversationVaultTrashCoordinator> =
    lazy {
        val resolvedDispatcher =
            try {
                smsNotificationDispatcher()
            } catch (_: UninitializedPropertyAccessException) {
                null
            }
        val resolvedThreadRepository =
            try {
                telephonyThreadRepository()
            } catch (_: UninitializedPropertyAccessException) {
                null
            }
        val resolvedDraftAttachmentStore =
            try {
                draftMmsAttachmentStore()
            } catch (_: UninitializedPropertyAccessException) {
                null
            }
        ConversationVaultTrashCoordinator(
            context = this,
            privateSmsDatabase = privateSmsDatabase(),
            vaultTrashStateMachine = vaultTrashStateMachine(),
            telephonySyncReconciler = telephonySyncReconciler(),
            backgroundInboxSorter = backgroundInboxSorter(),
            smsNotificationDispatcher = resolvedDispatcher,
            telephonyThreadRepository = resolvedThreadRepository,
            draftMmsAttachmentStore = resolvedDraftAttachmentStore,
        )
    }
