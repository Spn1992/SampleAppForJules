package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.telephony.ThreadDraftTarget
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec

private const val REPLY_DRAFT_ATTACHMENTS_PREFIX = "reply_draft_attachments:"

internal data class InboxDraftDiscardResult(
    val discardedThreadCount: Int = 0,
    val clearedProviderDraftRows: Int = 0,
    val clearedMetadataKeys: Int = 0,
    val deletedStagedAttachments: Int = 0,
    val hasRemainingProviderDrafts: Boolean = false,
)

@Suppress("LongParameterList")
internal suspend fun discardInboxThreadDrafts(
    threads: List<InboxThreadSummary>,
    appMetadataDao: AppMetadataDao,
    draftMmsAttachmentStore: DraftMmsAttachmentStore?,
    appPackageName: String?,
    isSmsRoleHeld: Boolean,
    providerDraftThreadKeys: Set<String> = emptySet(),
    clearProviderDrafts: suspend (List<ThreadDraftTarget>) -> Int,
): InboxDraftDiscardResult {
    if (threads.isEmpty()) return InboxDraftDiscardResult()

    val clearedProviderDraftRows =
        clearProviderDraftRows(
            threads = threads,
            isSmsRoleHeld = isSmsRoleHeld,
            providerDraftThreadKeys = providerDraftThreadKeys,
            clearProviderDrafts = clearProviderDrafts,
        )
    val conversations = threads.map { thread -> thread.threadId.takeIf { it > 0L } to thread.senderAddress }
    val metadataKeys = buildReplyDraftMetadataKeys(conversations)
    val existingMetadataByKey =
        if (metadataKeys.isNotEmpty()) {
            getAppMetadataByKeysChunked(appMetadataDao, metadataKeys)
        } else {
            emptyMap()
        }

    val deletedStagedAttachments =
        deleteStagedDraftAttachments(
            existingMetadataByKey = existingMetadataByKey,
            draftMmsAttachmentStore = draftMmsAttachmentStore,
            appPackageName = appPackageName,
        )

    for (chunk in metadataKeys.chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
        appMetadataDao.deleteByKeys(chunk)
    }

    val hasRemainingProviderDrafts =
        hasUnremovableProviderDrafts(
            threads = threads,
            isSmsRoleHeld = isSmsRoleHeld,
            providerDraftThreadKeys = providerDraftThreadKeys,
            existingMetadataByKey = existingMetadataByKey,
        )

    return InboxDraftDiscardResult(
        discardedThreadCount = threads.size,
        clearedProviderDraftRows = clearedProviderDraftRows,
        clearedMetadataKeys = existingMetadataByKey.size,
        deletedStagedAttachments = deletedStagedAttachments,
        hasRemainingProviderDrafts = hasRemainingProviderDrafts,
    )
}

private suspend fun clearProviderDraftRows(
    threads: List<InboxThreadSummary>,
    isSmsRoleHeld: Boolean,
    providerDraftThreadKeys: Set<String>,
    clearProviderDrafts: suspend (List<ThreadDraftTarget>) -> Int,
): Int {
    if (!isSmsRoleHeld) return 0
    val candidateThreads =
        if (providerDraftThreadKeys.isNotEmpty()) {
            threads.filter { it.threadKey in providerDraftThreadKeys }
        } else {
            threads
        }
    val targets =
        candidateThreads.mapNotNull { thread ->
            val validThreadId = thread.threadId.takeIf { it > 0L }
            val trimmedSender = thread.senderAddress.trim().takeIf { it.isNotEmpty() }
            if (validThreadId == null && trimmedSender == null) {
                null
            } else {
                ThreadDraftTarget(
                    threadId = validThreadId ?: -1L,
                    fallbackAddress = trimmedSender,
                )
            }
        }
    if (targets.isEmpty()) return 0
    return runSuspendCatching {
        clearProviderDrafts(targets)
    }.getOrDefault(0)
}

private fun deleteStagedDraftAttachments(
    existingMetadataByKey: Map<String, AppMetadataEntity>,
    draftMmsAttachmentStore: DraftMmsAttachmentStore?,
    appPackageName: String?,
): Int {
    if (draftMmsAttachmentStore == null || existingMetadataByKey.isEmpty()) return 0
    val attachmentsToDelete =
        existingMetadataByKey.entries
            .asSequence()
            .filter { (key, _) -> key.startsWith(REPLY_DRAFT_ATTACHMENTS_PREFIX) }
            .flatMap { (_, entity) ->
                MmsDraftAttachmentCodec
                    .decodeAttachments(
                        serialized = entity.metadataValue,
                        appPackageName = appPackageName,
                    ).asSequence()
            }.toList()
    if (attachmentsToDelete.isEmpty()) return 0
    draftMmsAttachmentStore.deleteStagedAttachments(attachmentsToDelete)
    return attachmentsToDelete.size
}

private fun hasUnremovableProviderDrafts(
    threads: List<InboxThreadSummary>,
    isSmsRoleHeld: Boolean,
    providerDraftThreadKeys: Set<String>,
    existingMetadataByKey: Map<String, AppMetadataEntity>,
): Boolean {
    if (isSmsRoleHeld) return false
    return threads.any { thread ->
        thread.threadKey in providerDraftThreadKeys ||
            (
                thread.hasDraft &&
                    !threadHasExistingFallbackMetadata(
                        thread = thread,
                        existingMetadataByKey = existingMetadataByKey,
                    )
            )
    }
}

private fun threadHasExistingFallbackMetadata(
    thread: InboxThreadSummary,
    existingMetadataByKey: Map<String, AppMetadataEntity>,
): Boolean {
    if (existingMetadataByKey.isEmpty()) return false
    val threadKeys = buildReplyDraftMetadataKeys(listOf(thread.threadId.takeIf { it > 0L } to thread.senderAddress))
    return threadKeys.any { it in existingMetadataByKey }
}
