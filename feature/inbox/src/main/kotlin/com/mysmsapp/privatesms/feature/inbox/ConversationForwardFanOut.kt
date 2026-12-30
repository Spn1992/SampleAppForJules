package com.mysmsapp.privatesms.feature.inbox

import android.telephony.SubscriptionManager
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadLookupDao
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
import kotlinx.coroutines.withContext

const val MAX_MULTI_FORWARD_CHATS = 10

data class ForwardChatTargetFailure(
    val chat: ForwardRecentChatItem,
    val reason: String = "",
)

data class ForwardFanOutResult(
    val totalCount: Int,
    val sentCount: Int,
    val failedCount: Int,
    val failedTargets: List<ForwardChatTargetFailure> = emptyList(),
    val blockedByVaultCount: Int = 0,
    val abortedErrorMessage: String? = null,
)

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
    ): ForwardFanOutResult {
        if (targets.isEmpty() || (body.isBlank() && attachmentUris.isEmpty())) {
            return ForwardFanOutResult(totalCount = 0, sentCount = 0, failedCount = 0)
        }
        val vaultSnapshot =
            loadVaultSnapshotFailClosed(
                isPrivateVaultLocked = isPrivateVaultLocked,
                vaultMembershipResolver = vaultMembershipResolver,
                vaultedThreadLookupDao = vaultedThreadLookupDao,
                appMetadataDao = appMetadataDao,
                ioDispatcher = ioDispatcher,
            )
                ?: return ForwardFanOutResult(
                    totalCount = targets.size,
                    sentCount = 0,
                    failedCount = targets.size,
                    failedTargets = targets.map { ForwardChatTargetFailure(it, "vault_locked") },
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
                failedTargets = targets.map { ForwardChatTargetFailure(it, "attachment_unreadable") },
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
            vaultSnapshot = vaultSnapshot,
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            mmsTransportCoordinator = mmsTransportCoordinator,
            isGroupMmsCarrierSupported = isGroupMmsCarrierSupported,
            ioDispatcher = ioDispatcher,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun dispatchAllTargets(
        targets: List<ForwardRecentChatItem>,
        body: String,
        resolvedAttachments: List<MmsAttachmentInput>,
        subId: Int,
        effectiveSubId: Int,
        vaultSnapshot: VaultMembershipSnapshot,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        mmsTransportCoordinator: MmsTransportCoordinator?,
        isGroupMmsCarrierSupported: suspend (Int) -> Boolean,
        ioDispatcher: CoroutineDispatcher,
    ): ForwardFanOutResult {
        var sentCount = 0
        var blockedByVaultCount = 0
        val failedTargets = mutableListOf<ForwardChatTargetFailure>()

        for (target in targets) {
            if (isTargetVaultBlocked(target, vaultSnapshot)) {
                blockedByVaultCount += 1
                failedTargets += ForwardChatTargetFailure(target, "vault_locked")
                continue
            }
            val failureReason =
                dispatchSingleTarget(
                    target = target,
                    body = body,
                    resolvedAttachments = resolvedAttachments,
                    subId = subId,
                    effectiveSubId = effectiveSubId,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    mmsTransportCoordinator = mmsTransportCoordinator,
                    isGroupMmsCarrierSupported = isGroupMmsCarrierSupported,
                    ioDispatcher = ioDispatcher,
                )
            if (failureReason == null) {
                sentCount += 1
            } else {
                failedTargets += ForwardChatTargetFailure(target, failureReason)
            }
        }

        return ForwardFanOutResult(
            totalCount = targets.size,
            sentCount = sentCount,
            failedCount = failedTargets.size,
            failedTargets = failedTargets,
            blockedByVaultCount = blockedByVaultCount,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun dispatchSingleTarget(
        target: ForwardRecentChatItem,
        body: String,
        resolvedAttachments: List<MmsAttachmentInput>,
        subId: Int,
        effectiveSubId: Int,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        mmsTransportCoordinator: MmsTransportCoordinator?,
        isGroupMmsCarrierSupported: suspend (Int) -> Boolean,
        ioDispatcher: CoroutineDispatcher,
    ): String? {
        val recipients =
            target.recipientAddresses
                .asSequence()
                .map(String::trim)
                .filter(String::isNotEmpty)
                .distinct()
                .toList()
        if (recipients.isEmpty()) return "empty_recipients"
        val useMms = target.isGroup || recipients.size > 1 || resolvedAttachments.isNotEmpty()
        return if (useMms) {
            dispatchSingleMmsTarget(
                recipients = recipients,
                body = body,
                attachments = resolvedAttachments,
                effectiveSubId = effectiveSubId,
                mmsTransportCoordinator = mmsTransportCoordinator,
                isGroupMmsCarrierSupported = isGroupMmsCarrierSupported,
                ioDispatcher = ioDispatcher,
            )
        } else {
            dispatchSingleSmsTarget(
                recipient = recipients.first(),
                body = body,
                subId = subId,
                outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                ioDispatcher = ioDispatcher,
            )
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

    @Suppress("LongParameterList", "TooGenericExceptionCaught", "ReturnCount")
    private suspend fun dispatchSingleMmsTarget(
        recipients: List<String>,
        body: String,
        attachments: List<MmsAttachmentInput>,
        effectiveSubId: Int,
        mmsTransportCoordinator: MmsTransportCoordinator?,
        isGroupMmsCarrierSupported: suspend (Int) -> Boolean,
        ioDispatcher: CoroutineDispatcher,
    ): String? {
        if (mmsTransportCoordinator == null) return "mms_unavailable"
        if (recipients.size > 1 && !isGroupMmsCarrierSupported(effectiveSubId)) {
            return "group_mms_unsupported"
        }
        return try {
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
        isPrivateVaultLocked: Boolean,
        vaultMembershipResolver: VaultMembershipResolver?,
        vaultedThreadLookupDao: VaultedThreadLookupDao?,
        appMetadataDao: AppMetadataDao?,
        ioDispatcher: CoroutineDispatcher,
    ): VaultMembershipSnapshot? {
        if (!isPrivateVaultLocked) return VaultMembershipSnapshot.EMPTY
        return try {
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
    }

    private fun isTargetVaultBlocked(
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
