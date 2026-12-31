package com.mysmsapp.privatesms.feature.inbox

import android.telephony.SubscriptionManager
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadLookupDao
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

const val MAX_MULTI_FORWARD_CHATS = 10
internal const val DEFAULT_MULTI_FORWARD_CONCURRENCY = 4

data class ForwardFanOutResult(
    val totalCount: Int,
    val sentCount: Int,
    val failedCount: Int,
    val blockedByVaultCount: Int = 0,
    val abortedErrorMessage: String? = null,
)

private sealed interface PreparedForwardTarget {
    data object VaultBlocked : PreparedForwardTarget

    data object EmptyRecipients : PreparedForwardTarget

    data class Sms(
        val recipient: String,
    ) : PreparedForwardTarget

    data class Mms(
        val recipients: List<String>,
    ) : PreparedForwardTarget

    data class VaultMms(
        val threadId: Long,
        val recipient: String,
        val displayTitle: String,
    ) : PreparedForwardTarget
}

private enum class TargetDispatchOutcome {
    SENT,
    FAILED,
    BLOCKED_BY_VAULT,
}

internal object ConversationForwardFanOutDispatcher {
    @Suppress("LongParameterList", "ReturnCount")
    suspend fun dispatch(
        targets: List<ForwardRecentChatItem>,
        body: String,
        attachmentUris: List<String>,
        subId: Int,
        isPrivateVaultLocked: Boolean,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        mmsTransportCoordinator: MmsTransportCoordinator? = null,
        mmsAttachmentUriLoader: MmsAttachmentUriLoader? = null,
        isGroupMmsCarrierSupported: suspend (Int) -> Boolean = { true },
        vaultMembershipResolver: VaultMembershipResolver? = null,
        vaultedThreadLookupDao: VaultedThreadLookupDao? = null,
        appMetadataDao: AppMetadataDao? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        maxConcurrentTargets: Int = DEFAULT_MULTI_FORWARD_CONCURRENCY,
    ): ForwardFanOutResult {
        if (targets.isEmpty() || (body.isBlank() && attachmentUris.isEmpty())) {
            return ForwardFanOutResult(totalCount = 0, sentCount = 0, failedCount = 0)
        }
        val vaultSnapshot =
            loadVaultSnapshotFailClosed(
                vaultMembershipResolver = vaultMembershipResolver,
                vaultedThreadLookupDao = vaultedThreadLookupDao,
                appMetadataDao = appMetadataDao,
                ioDispatcher = ioDispatcher,
            )
                ?: return ForwardFanOutResult(
                    totalCount = targets.size,
                    sentCount = 0,
                    failedCount = targets.size,
                    blockedByVaultCount = targets.size,
                )

        val attachmentInputs =
            loadForwardAttachmentsStrict(
                attachmentUris = attachmentUris,
                mmsAttachmentUriLoader = mmsAttachmentUriLoader,
                ioDispatcher = ioDispatcher,
            )
        if (attachmentUris.isNotEmpty() && attachmentInputs == null) {
            return ForwardFanOutResult(
                totalCount = targets.size,
                sentCount = 0,
                failedCount = targets.size,
                abortedErrorMessage = "Could not read forwarded attachment.",
            )
        }

        val resolvedAttachments = attachmentInputs.orEmpty()
        val effectiveSubId = if (subId >= 0) subId else SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
        return dispatchAllTargets(
            targets = targets,
            body = body,
            resolvedAttachments = resolvedAttachments,
            subId = subId,
            effectiveSubId = effectiveSubId,
            isPrivateVaultLocked = isPrivateVaultLocked,
            vaultSnapshot = vaultSnapshot,
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            mmsTransportCoordinator = mmsTransportCoordinator,
            isGroupMmsCarrierSupported = isGroupMmsCarrierSupported,
            ioDispatcher = ioDispatcher,
            maxConcurrentTargets = maxConcurrentTargets,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun dispatchAllTargets(
        targets: List<ForwardRecentChatItem>,
        body: String,
        resolvedAttachments: List<MmsAttachmentInput>,
        subId: Int,
        effectiveSubId: Int,
        isPrivateVaultLocked: Boolean,
        vaultSnapshot: VaultMembershipSnapshot,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        mmsTransportCoordinator: MmsTransportCoordinator?,
        isGroupMmsCarrierSupported: suspend (Int) -> Boolean,
        ioDispatcher: CoroutineDispatcher,
        maxConcurrentTargets: Int,
    ): ForwardFanOutResult {
        val preparedTargets =
            targets.map { target ->
                prepareTarget(
                    target = target,
                    resolvedAttachments = resolvedAttachments,
                    vaultSnapshot = vaultSnapshot,
                    isPrivateVaultLocked = isPrivateVaultLocked,
                )
            }
        val needsGroupMmsCheck =
            mmsTransportCoordinator != null &&
                preparedTargets.any { it is PreparedForwardTarget.Mms && it.recipients.size > 1 }
        val groupMmsSupported =
            if (needsGroupMmsCheck) {
                isGroupMmsCarrierSupported(effectiveSubId)
            } else {
                true
            }

        val semaphore = Semaphore(maxConcurrentTargets.coerceAtLeast(1))
        val outcomes =
            coroutineScope {
                preparedTargets
                    .map { prepared ->
                        async {
                            dispatchPreparedTarget(
                                prepared = prepared,
                                body = body,
                                resolvedAttachments = resolvedAttachments,
                                subId = subId,
                                effectiveSubId = effectiveSubId,
                                outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                                mmsTransportCoordinator = mmsTransportCoordinator,
                                groupMmsSupported = groupMmsSupported,
                                semaphore = semaphore,
                                ioDispatcher = ioDispatcher,
                            )
                        }
                    }.awaitAll()
            }

        val sentCount = outcomes.count { it == TargetDispatchOutcome.SENT }
        val blockedByVaultCount = outcomes.count { it == TargetDispatchOutcome.BLOCKED_BY_VAULT }
        val failedCount = outcomes.size - sentCount
        return ForwardFanOutResult(
            totalCount = targets.size,
            sentCount = sentCount,
            failedCount = failedCount,
            blockedByVaultCount = blockedByVaultCount,
        )
    }

    @Suppress("ReturnCount")
    private fun prepareTarget(
        target: ForwardRecentChatItem,
        resolvedAttachments: List<MmsAttachmentInput>,
        vaultSnapshot: VaultMembershipSnapshot,
        isPrivateVaultLocked: Boolean,
    ): PreparedForwardTarget {
        val isVaulted = isTargetVaulted(target, vaultSnapshot)
        if (isVaulted && isPrivateVaultLocked) {
            return PreparedForwardTarget.VaultBlocked
        }
        val recipients =
            target.recipientAddresses
                .asSequence()
                .map(String::trim)
                .filter(String::isNotEmpty)
                .distinct()
                .toList()
        if (recipients.isEmpty()) return PreparedForwardTarget.EmptyRecipients
        val isGroupOrMultiRecipient =
            target.isGroup || recipients.size > 1 || recipients.any(::isMultiRecipientAddress)
        if (isVaulted) {
            if (isGroupOrMultiRecipient) {
                return PreparedForwardTarget.VaultBlocked
            }
            val singleRecipient = recipients.first()
            return if (resolvedAttachments.isNotEmpty()) {
                val resolvedThreadId =
                    target.threadId.takeIf { it > 0L }
                        ?: resolveVaultedThreadId(singleRecipient, vaultSnapshot)
                        ?: 0L
                PreparedForwardTarget.VaultMms(
                    threadId = resolvedThreadId,
                    recipient = singleRecipient,
                    displayTitle = target.displayLabel.trim().ifEmpty { singleRecipient },
                )
            } else {
                PreparedForwardTarget.Sms(singleRecipient)
            }
        }
        val useMms = target.isGroup || recipients.size > 1 || resolvedAttachments.isNotEmpty()
        return if (useMms) {
            PreparedForwardTarget.Mms(recipients)
        } else {
            PreparedForwardTarget.Sms(recipients.first())
        }
    }

    @Suppress("LongParameterList")
    private suspend fun dispatchPreparedTarget(
        prepared: PreparedForwardTarget,
        body: String,
        resolvedAttachments: List<MmsAttachmentInput>,
        subId: Int,
        effectiveSubId: Int,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        mmsTransportCoordinator: MmsTransportCoordinator?,
        groupMmsSupported: Boolean,
        semaphore: Semaphore,
        ioDispatcher: CoroutineDispatcher,
    ): TargetDispatchOutcome =
        when (prepared) {
            PreparedForwardTarget.VaultBlocked -> TargetDispatchOutcome.BLOCKED_BY_VAULT
            PreparedForwardTarget.EmptyRecipients -> TargetDispatchOutcome.FAILED
            is PreparedForwardTarget.Sms -> {
                val failureReason =
                    semaphore.withPermit {
                        dispatchSingleSmsTarget(
                            recipient = prepared.recipient,
                            body = body,
                            subId = subId,
                            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                            ioDispatcher = ioDispatcher,
                        )
                    }
                if (failureReason == null) TargetDispatchOutcome.SENT else TargetDispatchOutcome.FAILED
            }
            is PreparedForwardTarget.VaultMms -> {
                val failureReason =
                    semaphore.withPermit {
                        dispatchSingleVaultMmsTarget(
                            threadId = prepared.threadId,
                            recipient = prepared.recipient,
                            displayTitle = prepared.displayTitle,
                            body = body,
                            attachments = resolvedAttachments,
                            subId = subId,
                            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                            ioDispatcher = ioDispatcher,
                        )
                    }
                if (failureReason == null) TargetDispatchOutcome.SENT else TargetDispatchOutcome.FAILED
            }
            is PreparedForwardTarget.Mms -> {
                if (mmsTransportCoordinator == null || (prepared.recipients.size > 1 && !groupMmsSupported)) {
                    TargetDispatchOutcome.FAILED
                } else {
                    val failureReason =
                        semaphore.withPermit {
                            dispatchSingleMmsTarget(
                                recipients = prepared.recipients,
                                body = body,
                                attachments = resolvedAttachments,
                                effectiveSubId = effectiveSubId,
                                mmsTransportCoordinator = mmsTransportCoordinator,
                                ioDispatcher = ioDispatcher,
                            )
                        }
                    if (failureReason == null) TargetDispatchOutcome.SENT else TargetDispatchOutcome.FAILED
                }
            }
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun dispatchSingleSmsTarget(
        recipient: String,
        body: String,
        subId: Int,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        ioDispatcher: CoroutineDispatcher,
    ): String? =
        try {
            val result =
                withContext(ioDispatcher) {
                    outboundSmsCustodyHandler.sendAndPersistSmsSuspend(
                        recipients = listOf(recipient),
                        body = body,
                        subId = subId,
                    )
                }
            when (result) {
                is OutboundSmsResult.Sent -> null
                is OutboundSmsResult.Failed -> result.reason.ifBlank { "sms_failed" }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SecurityException) {
            "permission"
        } catch (_: Throwable) {
            "sms_failed"
        }

    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    private suspend fun dispatchSingleVaultMmsTarget(
        threadId: Long,
        recipient: String,
        displayTitle: String,
        body: String,
        attachments: List<MmsAttachmentInput>,
        subId: Int,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        ioDispatcher: CoroutineDispatcher,
    ): String? =
        try {
            val result =
                withContext(ioDispatcher) {
                    outboundSmsCustodyHandler.sendVaultMmsSuspend(
                        threadId = threadId,
                        recipient = recipient,
                        displayTitle = displayTitle,
                        textBody = body.takeIf { it.isNotBlank() },
                        attachments = attachments,
                        subId = subId,
                    )
                }
            when (result) {
                is OutboundSmsResult.Sent -> null
                is OutboundSmsResult.Failed -> result.reason.ifBlank { "vault_mms_failed" }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SecurityException) {
            "permission"
        } catch (_: Throwable) {
            "vault_mms_failed"
        }

    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    private suspend fun dispatchSingleMmsTarget(
        recipients: List<String>,
        body: String,
        attachments: List<MmsAttachmentInput>,
        effectiveSubId: Int,
        mmsTransportCoordinator: MmsTransportCoordinator,
        ioDispatcher: CoroutineDispatcher,
    ): String? =
        try {
            val result =
                withContext(ioDispatcher) {
                    mmsTransportCoordinator.sendMultimediaMessageSuspend(
                        OutboundMmsRequest(
                            recipients = recipients,
                            textBody = body.takeIf { it.isNotBlank() },
                            attachments = attachments,
                            subject = null,
                            subscriptionId = effectiveSubId,
                        ),
                    )
                }
            when (result) {
                is MmsSubmissionResult.InFlight -> null
                is MmsSubmissionResult.Rejected -> "mms_rejected"
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            "mms_failed"
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun loadForwardAttachmentsStrict(
        attachmentUris: List<String>,
        mmsAttachmentUriLoader: MmsAttachmentUriLoader?,
        ioDispatcher: CoroutineDispatcher,
    ): List<MmsAttachmentInput>? {
        if (attachmentUris.isEmpty()) return emptyList()
        val loader = mmsAttachmentUriLoader ?: return null
        return try {
            withContext(ioDispatcher) {
                val loaded = ArrayList<MmsAttachmentInput>(attachmentUris.size)
                for (rawUri in attachmentUris) {
                    val uri = runCatching { rawUri.toUri() }.getOrNull() ?: return@withContext null
                    val input = loader.readAttachmentInput(uri) ?: return@withContext null
                    loaded += input
                }
                loaded
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun loadVaultSnapshotFailClosed(
        vaultMembershipResolver: VaultMembershipResolver?,
        vaultedThreadLookupDao: VaultedThreadLookupDao?,
        appMetadataDao: AppMetadataDao?,
        ioDispatcher: CoroutineDispatcher,
    ): VaultMembershipSnapshot? =
        try {
            withContext(ioDispatcher) {
                when {
                    vaultMembershipResolver != null -> vaultMembershipResolver.loadSnapshot()
                    vaultedThreadLookupDao != null -> {
                        val vaultedThreads = vaultedThreadLookupDao.getAllVaultedThreads()
                        val preRegistered =
                            appMetadataDao
                                ?.let { VaultPreRegisteredContactsStore(it).getNormalizedAddressesStrict() }
                                .orEmpty()
                        VaultMembershipResolver.buildSnapshot(
                            vaultedThreads = vaultedThreads,
                            preRegisteredAddresses = preRegistered,
                        )
                    }
                    else -> null
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

    private fun isTargetVaulted(
        target: ForwardRecentChatItem,
        vaultSnapshot: VaultMembershipSnapshot,
    ): Boolean {
        val threadId = target.threadId.takeIf { it > 0L }
        if (threadId != null && vaultSnapshot.isVaulted(threadId, "")) return true
        return target.recipientAddresses.any { address ->
            if (vaultSnapshot.isVaulted(threadId, address)) return@any true
            VaultMembershipResolver
                .extractNormalizedAddressTokens(address)
                .any { token -> vaultSnapshot.isVaulted(null, token) }
        }
    }
}

private fun isMultiRecipientAddress(address: String): Boolean =
    ',' in address || ';' in address || address.contains("Group MMS", ignoreCase = true)

private fun resolveVaultedThreadId(
    recipient: String,
    vaultSnapshot: VaultMembershipSnapshot,
): Long? {
    val normalized = SenderAddressNormalizer.DEFAULT.normalize(recipient)
    if (normalized.isEmpty()) return null
    return vaultSnapshot.vaultedThreads
        .firstOrNull { entry ->
            entry.threadId > 0L &&
                SenderAddressNormalizer.DEFAULT.normalize(entry.normalizedAddressKey) == normalized
        }?.threadId
}
