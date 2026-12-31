package com.mysmsapp.privatesms.feature.inbox

import android.telephony.SubscriptionManager
import androidx.compose.runtime.Immutable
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
import java.util.concurrent.atomic.AtomicInteger

const val MAX_MULTI_FORWARD_CHATS = 10
internal const val DEFAULT_MULTI_FORWARD_CONCURRENCY = 4

enum class ForwardFanOutFailureReason {
    ATTACHMENT_UNREADABLE,
    VAULT_LOCKED_OR_BLOCKED,
    VAULT_STATE_UNAVAILABLE,
    EMPTY_RECIPIENTS,
    MMS_UNAVAILABLE,
    GROUP_MMS_UNSUPPORTED,
    PERMISSION_DENIED,
    SMS_SEND_FAILED,
    MMS_REJECTED,
    MMS_SEND_FAILED,
    VAULT_MMS_FAILED,
}

@Immutable
data class ForwardFanOutTargetFailure(
    val target: ForwardRecentChatItem,
    val reason: ForwardFanOutFailureReason,
) {
    val threadKey: String
        get() = target.threadKey

    val displayLabel: String
        get() = target.displayLabel

    val recipientAddresses: List<String>
        get() = target.recipientAddresses
}

@Immutable
data class ForwardFanOutProgress(
    val completedCount: Int,
    val totalCount: Int,
    val sentCount: Int = 0,
    val failedCount: Int = 0,
)

data class ForwardFanOutResult(
    val totalCount: Int,
    val sentCount: Int,
    val failedCount: Int,
    val blockedByVaultCount: Int = 0,
    val abortedFailureReason: ForwardFanOutFailureReason? = null,
    val failedTargets: List<ForwardFanOutTargetFailure> = emptyList(),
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

private sealed interface TargetDispatchOutcome {
    data object Sent : TargetDispatchOutcome

    data class Failed(
        val reason: ForwardFanOutFailureReason,
    ) : TargetDispatchOutcome

    data object BlockedByVault : TargetDispatchOutcome
}

private fun abortedResult(
    targets: List<ForwardRecentChatItem>,
    reason: ForwardFanOutFailureReason,
    blockedByVaultCount: Int,
    onProgress: ((ForwardFanOutProgress) -> Unit)?,
): ForwardFanOutResult {
    val result =
        ForwardFanOutResult(
            totalCount = targets.size,
            sentCount = 0,
            failedCount = targets.size,
            blockedByVaultCount = blockedByVaultCount,
            abortedFailureReason = reason,
            failedTargets = targets.map { target -> ForwardFanOutTargetFailure(target = target, reason = reason) },
        )
    onProgress?.invoke(
        ForwardFanOutProgress(
            completedCount = targets.size,
            totalCount = targets.size,
            sentCount = 0,
            failedCount = targets.size,
        ),
    )
    return result
}

private fun buildFanOutResult(
    totalCount: Int,
    outcomes: List<Pair<ForwardRecentChatItem, TargetDispatchOutcome>>,
): ForwardFanOutResult {
    val sentCount = outcomes.count { (_, outcome) -> outcome is TargetDispatchOutcome.Sent }
    val blockedByVaultCount = outcomes.count { (_, outcome) -> outcome is TargetDispatchOutcome.BlockedByVault }
    val failedTargets =
        outcomes.mapNotNull { (target, outcome) ->
            when (outcome) {
                TargetDispatchOutcome.Sent -> null
                TargetDispatchOutcome.BlockedByVault ->
                    ForwardFanOutTargetFailure(
                        target = target,
                        reason = ForwardFanOutFailureReason.VAULT_LOCKED_OR_BLOCKED,
                    )
                is TargetDispatchOutcome.Failed ->
                    ForwardFanOutTargetFailure(target = target, reason = outcome.reason)
            }
        }
    return ForwardFanOutResult(
        totalCount = totalCount,
        sentCount = sentCount,
        failedCount = failedTargets.size,
        blockedByVaultCount = blockedByVaultCount,
        failedTargets = failedTargets,
    )
}

private fun outcomeFromFailureReason(reason: ForwardFanOutFailureReason?): TargetDispatchOutcome =
    if (reason == null) TargetDispatchOutcome.Sent else TargetDispatchOutcome.Failed(reason)

@Suppress("LongParameterList")
private suspend fun dispatchMmsPreparedTarget(
    prepared: PreparedForwardTarget.Mms,
    body: String,
    resolvedAttachments: List<MmsAttachmentInput>,
    effectiveSubId: Int,
    mmsTransportCoordinator: MmsTransportCoordinator?,
    groupMmsSupported: Boolean,
    semaphore: Semaphore,
    ioDispatcher: CoroutineDispatcher,
    sendMms: suspend (
        List<String>,
        String,
        List<MmsAttachmentInput>,
        Int,
        MmsTransportCoordinator,
        CoroutineDispatcher,
    ) -> ForwardFanOutFailureReason?,
): TargetDispatchOutcome =
    when {
        mmsTransportCoordinator == null ->
            TargetDispatchOutcome.Failed(ForwardFanOutFailureReason.MMS_UNAVAILABLE)
        prepared.recipients.size > 1 && !groupMmsSupported ->
            TargetDispatchOutcome.Failed(ForwardFanOutFailureReason.GROUP_MMS_UNSUPPORTED)
        else ->
            outcomeFromFailureReason(
                semaphore.withPermit {
                    sendMms(
                        prepared.recipients,
                        body,
                        resolvedAttachments,
                        effectiveSubId,
                        mmsTransportCoordinator,
                        ioDispatcher,
                    )
                },
            )
    }

private class ForwardProgressTracker(
    private val totalCount: Int,
    private val onProgress: ((ForwardFanOutProgress) -> Unit)?,
) {
    private val completedCounter = AtomicInteger(0)
    private val sentCounter = AtomicInteger(0)
    private val failedCounter = AtomicInteger(0)

    fun record(outcome: TargetDispatchOutcome) {
        val sentNow = if (outcome is TargetDispatchOutcome.Sent) sentCounter.incrementAndGet() else sentCounter.get()
        val failedNow =
            if (outcome !is TargetDispatchOutcome.Sent) failedCounter.incrementAndGet() else failedCounter.get()
        val completedNow = completedCounter.incrementAndGet()
        onProgress?.invoke(
            ForwardFanOutProgress(
                completedCount = completedNow,
                totalCount = totalCount,
                sentCount = sentNow,
                failedCount = failedNow,
            ),
        )
    }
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
        onProgress: ((ForwardFanOutProgress) -> Unit)? = null,
    ): ForwardFanOutResult {
        if (targets.isEmpty() || (body.isBlank() && attachmentUris.isEmpty())) {
            return ForwardFanOutResult(totalCount = 0, sentCount = 0, failedCount = 0)
        }
        onProgress?.invoke(
            ForwardFanOutProgress(
                completedCount = 0,
                totalCount = targets.size,
                sentCount = 0,
                failedCount = 0,
            ),
        )
        val vaultSnapshot =
            loadVaultSnapshotFailClosed(
                vaultMembershipResolver = vaultMembershipResolver,
                vaultedThreadLookupDao = vaultedThreadLookupDao,
                appMetadataDao = appMetadataDao,
                ioDispatcher = ioDispatcher,
            )
                ?: return abortedResult(
                    targets = targets,
                    reason = ForwardFanOutFailureReason.VAULT_STATE_UNAVAILABLE,
                    blockedByVaultCount = targets.size,
                    onProgress = onProgress,
                )

        val attachmentInputs =
            loadForwardAttachmentsStrict(
                attachmentUris = attachmentUris,
                mmsAttachmentUriLoader = mmsAttachmentUriLoader,
                ioDispatcher = ioDispatcher,
            )
        if (attachmentUris.isNotEmpty() && attachmentInputs == null) {
            return abortedResult(
                targets = targets,
                reason = ForwardFanOutFailureReason.ATTACHMENT_UNREADABLE,
                blockedByVaultCount = 0,
                onProgress = onProgress,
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
            onProgress = onProgress,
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
        onProgress: ((ForwardFanOutProgress) -> Unit)?,
    ): ForwardFanOutResult {
        val preparedTargets =
            targets.map { target ->
                target to
                    prepareTarget(
                        target = target,
                        resolvedAttachments = resolvedAttachments,
                        vaultSnapshot = vaultSnapshot,
                        isPrivateVaultLocked = isPrivateVaultLocked,
                    )
            }
        val needsGroupMmsCheck =
            mmsTransportCoordinator != null &&
                preparedTargets.any { (_, prepared) -> prepared is PreparedForwardTarget.Mms && prepared.recipients.size > 1 }
        val groupMmsSupported =
            if (needsGroupMmsCheck) {
                isGroupMmsCarrierSupported(effectiveSubId)
            } else {
                true
            }

        val semaphore = Semaphore(maxConcurrentTargets.coerceAtLeast(1))
        val progressTracker = ForwardProgressTracker(totalCount = targets.size, onProgress = onProgress)
        val outcomes =
            coroutineScope {
                preparedTargets
                    .map { (target, prepared) ->
                        async {
                            val outcome =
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
                            progressTracker.record(outcome)
                            target to outcome
                        }
                    }.awaitAll()
            }

        return buildFanOutResult(totalCount = targets.size, outcomes = outcomes)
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
            PreparedForwardTarget.VaultBlocked -> TargetDispatchOutcome.BlockedByVault
            PreparedForwardTarget.EmptyRecipients ->
                TargetDispatchOutcome.Failed(ForwardFanOutFailureReason.EMPTY_RECIPIENTS)
            is PreparedForwardTarget.Sms ->
                outcomeFromFailureReason(
                    semaphore.withPermit {
                        dispatchSingleSmsTarget(
                            recipient = prepared.recipient,
                            body = body,
                            subId = subId,
                            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                            ioDispatcher = ioDispatcher,
                        )
                    },
                )
            is PreparedForwardTarget.VaultMms ->
                outcomeFromFailureReason(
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
                    },
                )
            is PreparedForwardTarget.Mms ->
                dispatchMmsPreparedTarget(
                    prepared = prepared,
                    body = body,
                    resolvedAttachments = resolvedAttachments,
                    effectiveSubId = effectiveSubId,
                    mmsTransportCoordinator = mmsTransportCoordinator,
                    groupMmsSupported = groupMmsSupported,
                    semaphore = semaphore,
                    ioDispatcher = ioDispatcher,
                    sendMms = ::dispatchSingleMmsTarget,
                )
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun dispatchSingleSmsTarget(
        recipient: String,
        body: String,
        subId: Int,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        ioDispatcher: CoroutineDispatcher,
    ): ForwardFanOutFailureReason? =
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
                is OutboundSmsResult.Failed -> ForwardFanOutFailureReason.SMS_SEND_FAILED
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SecurityException) {
            ForwardFanOutFailureReason.PERMISSION_DENIED
        } catch (_: Throwable) {
            ForwardFanOutFailureReason.SMS_SEND_FAILED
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
    ): ForwardFanOutFailureReason? =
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
                is OutboundSmsResult.Failed -> ForwardFanOutFailureReason.VAULT_MMS_FAILED
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SecurityException) {
            ForwardFanOutFailureReason.PERMISSION_DENIED
        } catch (_: Throwable) {
            ForwardFanOutFailureReason.VAULT_MMS_FAILED
        }

    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    private suspend fun dispatchSingleMmsTarget(
        recipients: List<String>,
        body: String,
        attachments: List<MmsAttachmentInput>,
        effectiveSubId: Int,
        mmsTransportCoordinator: MmsTransportCoordinator,
        ioDispatcher: CoroutineDispatcher,
    ): ForwardFanOutFailureReason? =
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
                is MmsSubmissionResult.Rejected -> ForwardFanOutFailureReason.MMS_REJECTED
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ForwardFanOutFailureReason.MMS_SEND_FAILED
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
