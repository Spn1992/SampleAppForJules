package com.mysmsapp.privatesms.feature.compose

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.ThreadReplyDraftMetadataKeys
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun buildComposeExistingConversationClickHandler(
    coroutineScope: CoroutineScope,
    viewModel: ComposeViewModel,
    onOpenExistingConversation: ((ComposeExistingConversationTarget) -> Unit)?,
): ((ComposeExistingConversationTarget) -> Unit)? {
    val openConversation = onOpenExistingConversation ?: return null
    return { target ->
        coroutineScope.launch {
            val handedOff = viewModel.handoffDraftToExistingConversation(target)
            if (handedOff) {
                openConversation(target)
            }
        }
    }
}

internal data class MergedReplyDraftAttachments(
    val merged: List<DraftMmsAttachment>,
    val droppedCount: Int,
)

/**
 * Transfers unsent compose draft text, MMS subject, and staged attachments into a target
 * non-vaulted conversation thread before Compose is popped, merging safely with any existing
 * target thread draft and clearing compose-only metadata keys without deleting transferred files.
 */
internal class ComposeDraftHandoffCoordinator(
    private val appMetadataDao: AppMetadataDao?,
    private val telephonyThreadRepository: TelephonyThreadRepository?,
    private val draftStorage: ComposeDraftStorage,
    private val ioDispatcher: CoroutineDispatcher,
    private val nowEpochMillis: () -> Long = { System.currentTimeMillis() },
    private val maxAttachments: Int = ThreadReplyDraftMetadataKeys.MAX_THREAD_MMS_ATTACHMENTS,
) {
    suspend fun handoffToExistingThread(
        target: ComposeExistingConversationTarget,
        body: String,
        subject: String,
        attachments: List<DraftMmsAttachment>,
        roleHeld: Boolean,
    ) {
        val sanitizedSubject = sanitizeMmsSubjectInput(subject)
        val hasIncomingBody = body.isNotBlank()
        val hasIncomingSubject = sanitizedSubject.isNotBlank()
        val hasIncomingAttachments = attachments.isNotEmpty()
        withContext(ioDispatcher) {
            if (!hasIncomingBody && !hasIncomingSubject && !hasIncomingAttachments) {
                draftStorage.clearMetadataOnlyForHandoff(
                    retainedAttachmentUris = emptySet(),
                    inMemoryAttachments = emptyList(),
                )
                return@withContext
            }

            val now = nowEpochMillis()
            if (hasIncomingBody) {
                handoffBody(
                    target = target,
                    incomingBody = body,
                    roleHeld = roleHeld,
                    nowMillis = now,
                )
            }
            if (hasIncomingSubject) {
                handoffSubject(
                    target = target,
                    incomingSubject = sanitizedSubject,
                    nowMillis = now,
                )
            }
            val retainedAttachmentUris =
                if (hasIncomingAttachments) {
                    handoffAttachments(
                        target = target,
                        incomingAttachments = attachments,
                        nowMillis = now,
                    )
                } else {
                    emptySet()
                }
            draftStorage.clearMetadataOnlyForHandoff(
                retainedAttachmentUris = retainedAttachmentUris,
                inMemoryAttachments = attachments,
            )
        }
    }

    private suspend fun handoffBody(
        target: ComposeExistingConversationTarget,
        incomingBody: String,
        roleHeld: Boolean,
        nowMillis: Long,
    ) {
        val draftKey =
            ThreadReplyDraftMetadataKeys.replyDraftKey(
                threadId = target.threadId,
                address = target.senderAddress,
            )
        val existingBody =
            loadExistingBody(
                target = target,
                draftKey = draftKey,
                roleHeld = roleHeld,
            )
        val mergedBody =
            mergeReplyDraftBody(
                existingBody = existingBody,
                incomingBody = incomingBody,
            )
        persistMergedBody(
            target = target,
            draftKey = draftKey,
            mergedBody = mergedBody,
            roleHeld = roleHeld,
            nowMillis = nowMillis,
        )
    }

    private suspend fun loadExistingBody(
        target: ComposeExistingConversationTarget,
        draftKey: String?,
        roleHeld: Boolean,
    ): String? {
        val existingProviderDraft =
            if (roleHeld) {
                runCatching {
                    telephonyThreadRepository?.loadDraftForThread(
                        threadId = target.threadId,
                        fallbackAddress = target.senderAddress,
                    )
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
            } else {
                null
            }
        val mirroredBody = draftStorage.lastMirroredProviderDraft(target.senderAddress)
        val effectiveProviderDraft =
            existingProviderDraft?.takeIf { it.isNotBlank() && it != mirroredBody }
        if (effectiveProviderDraft != null) return effectiveProviderDraft
        return draftKey
            ?.let { key ->
                runCatching { appMetadataDao?.getByKey(key)?.metadataValue }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
            }?.takeIf { it.isNotBlank() }
    }

    private suspend fun persistMergedBody(
        target: ComposeExistingConversationTarget,
        draftKey: String?,
        mergedBody: String,
        roleHeld: Boolean,
        nowMillis: Long,
    ) {
        val repo = telephonyThreadRepository
        val savedToProvider =
            if (roleHeld && repo != null) {
                runCatching {
                    repo.saveDraft(
                        threadId = target.threadId,
                        address = target.senderAddress,
                        body = mergedBody,
                    )
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(false)
            } else {
                false
            }
        if (savedToProvider) {
            if (draftKey != null) {
                runCatching { appMetadataDao?.deleteByKey(draftKey) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        } else if (draftKey != null) {
            runCatching {
                appMetadataDao?.upsertValue(
                    key = draftKey,
                    value = mergedBody,
                    nowMillis = nowMillis,
                )
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    private suspend fun handoffSubject(
        target: ComposeExistingConversationTarget,
        incomingSubject: String,
        nowMillis: Long,
    ) {
        val dao = appMetadataDao ?: return
        val subjectKey =
            ThreadReplyDraftMetadataKeys.replySubjectDraftKey(
                threadId = target.threadId,
                address = target.senderAddress,
            ) ?: return
        val existingSubject =
            runCatching { dao.getByKey(subjectKey)?.metadataValue }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
                ?.let(::sanitizeMmsSubjectInput)
        if (!existingSubject.isNullOrBlank()) return
        runCatching {
            dao.upsertValue(
                key = subjectKey,
                value = incomingSubject,
                nowMillis = nowMillis,
            )
        }.onFailure { if (it is CancellationException) throw it }
    }

    private suspend fun handoffAttachments(
        target: ComposeExistingConversationTarget,
        incomingAttachments: List<DraftMmsAttachment>,
        nowMillis: Long,
    ): Set<String> {
        val dao = appMetadataDao ?: return emptySet()
        val attachmentsKey =
            ThreadReplyDraftMetadataKeys.replyAttachmentsDraftKey(
                threadId = target.threadId,
                address = target.senderAddress,
            ) ?: return emptySet()
        val existingRaw =
            runCatching { dao.getByKey(attachmentsKey)?.metadataValue }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
                .orEmpty()
        val existingAttachments = MmsDraftAttachmentCodec.decodeAttachments(existingRaw)
        val mergeResult =
            mergeReplyDraftAttachments(
                existing = existingAttachments,
                incoming = incomingAttachments,
                maxAttachments = maxAttachments,
            )
        if (mergeResult.merged.isNotEmpty()) {
            runCatching {
                dao.upsertValue(
                    key = attachmentsKey,
                    value = MmsDraftAttachmentCodec.encodeAttachments(mergeResult.merged),
                    nowMillis = nowMillis,
                )
            }.onFailure { if (it is CancellationException) throw it }
        }
        if (mergeResult.droppedCount > 0) {
            val noticeKey =
                ThreadReplyDraftMetadataKeys.replyDraftHandoffNoticeKey(
                    threadId = target.threadId,
                    address = target.senderAddress,
                )
            if (noticeKey != null) {
                val encodedNotice =
                    ThreadReplyDraftMetadataKeys.encodeAttachmentOverflowNotice(
                        droppedCount = mergeResult.droppedCount,
                        maxAttachments = maxAttachments,
                    )
                runCatching {
                    dao.upsertValue(
                        key = noticeKey,
                        value = encodedNotice,
                        nowMillis = nowMillis,
                    )
                }.onFailure { if (it is CancellationException) throw it }
            }
        }
        return mergeResult.merged.mapTo(HashSet(mergeResult.merged.size)) { it.uri }
    }

    companion object {
        internal fun mergeReplyDraftBody(
            existingBody: String?,
            incomingBody: String,
        ): String {
            if (existingBody.isNullOrBlank()) return incomingBody
            if (existingBody.trim() == incomingBody.trim()) return existingBody
            return "$existingBody\n$incomingBody"
        }

        internal fun mergeReplyDraftAttachments(
            existing: List<DraftMmsAttachment>,
            incoming: List<DraftMmsAttachment>,
            maxAttachments: Int = ThreadReplyDraftMetadataKeys.MAX_THREAD_MMS_ATTACHMENTS,
        ): MergedReplyDraftAttachments {
            val limit = maxAttachments.coerceAtLeast(1)
            val merged = ArrayList<DraftMmsAttachment>(minOf(existing.size + incoming.size, limit))
            val seenUris = HashSet<String>(existing.size + incoming.size)
            for (item in existing) {
                if (seenUris.add(item.uri)) {
                    merged += item
                }
            }
            var droppedCount = 0
            for (item in incoming) {
                if (!seenUris.add(item.uri)) continue
                if (merged.size < limit) {
                    merged += item
                } else {
                    droppedCount++
                }
            }
            return MergedReplyDraftAttachments(
                merged = merged,
                droppedCount = droppedCount,
            )
        }
    }
}
