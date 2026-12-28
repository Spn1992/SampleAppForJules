package com.mysmsapp.privatesms.core.telephony.custody

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.Trai1909CarrierAckMatcher
import com.mysmsapp.privatesms.core.database.Trai1909ReportDao
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationMediaAttachment
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.core.telephony.SyncReconciliationReport
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeAutoReplyEvaluator
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeInboundCandidate
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

internal inline fun <T> runCatchingNonCancellation(block: () -> T): Result<T> =
    runCatching(block).onFailure { throwable ->
        if (throwable is CancellationException) throw throwable
    }

internal fun resolveContactSafely(
    contactsResolver: ContactsResolver,
    address: String,
    isUserUnlocked: () -> Boolean,
): ContactSummary? {
    val trimmed = address.trim()
    if (trimmed.isEmpty()) return null
    val unlocked = runCatchingNonCancellation { isUserUnlocked() }.getOrDefault(false)
    if (!unlocked) return null
    val hasPermission =
        runCatchingNonCancellation { contactsResolver.hasReadContactsPermission() }
            .getOrDefault(false)
    if (!hasPermission) return null
    return runCatchingNonCancellation {
        contactsResolver.lookupByPhoneNumber(trimmed)
    }.getOrNull()
}

private fun resolvePrivacyFilterSafely(
    notificationPrivacyFilterProvider: (() -> MessageNotificationPrivacyFilter?)?,
    isUserUnlocked: () -> Boolean,
): MessageNotificationPrivacyFilter? {
    if (!runCatchingNonCancellation { isUserUnlocked() }.getOrDefault(false)) return null
    return notificationPrivacyFilterProvider?.let { provider ->
        runCatchingNonCancellation { provider.invoke() }.getOrNull()
    }
}

@Suppress("LongParameterList", "ReturnCount")
private suspend fun dispatchDiscreetVaultNotificationSuspend(
    request: InboundPostPersistenceRequest,
    checkPrivacyFilter: Boolean,
    notificationDispatcher: SmsNotificationDispatcher,
    notificationPrivacyFilterProvider: (() -> MessageNotificationPrivacyFilter?)?,
    isUserUnlocked: () -> Boolean,
    isFallbackMuted: suspend () -> Boolean,
) {
    val filter = resolvePrivacyFilterSafely(notificationPrivacyFilterProvider, isUserUnlocked)
    if (checkPrivacyFilter) {
        if (filter == null) return
        val permitted =
            runCatchingNonCancellation {
                filter.shouldPostDiscreetVaultNotification(
                    threadId = request.threadId,
                    senderAddress = request.senderAddress,
                    providerMessageUri = request.messageUri.toString(),
                    messageBody = request.previewText,
                )
            }.getOrDefault(false)
        if (!permitted) return
        if (!filter.checksTriageMuteState && isFallbackMuted()) return
    } else {
        val mutedByFilter =
            filter?.let {
                runCatchingNonCancellation {
                    it.isThreadOrSenderMuted(
                        threadId = request.threadId,
                        senderAddress = request.senderAddress,
                    )
                }.getOrDefault(false)
            } ?: false
        if (mutedByFilter) return
        if ((filter == null || !filter.checksTriageMuteState) && isFallbackMuted()) return
    }
    runCatchingNonCancellation {
        notificationDispatcher.notifyDiscreetVaultMessageSuspend(
            threadId = request.threadId,
            sender = request.senderAddress,
            messageUri = if (checkPrivacyFilter) request.messageUri else null,
            messageBody = request.previewText,
            routingOptions =
                IncomingNotificationRoutingOptions(
                    privacyFilterPreVerified = checkPrivacyFilter,
                ),
        )
    }
}

internal sealed interface InboundPostPersistenceRequest {
    val messageUri: Uri
    val quarantineIdPrefix: String
    val senderAddress: String?
    val previewText: String
    val subId: Int
    val threadId: Long?
    val receivedAtEpochMs: Long
}

internal data class InboundSmsPostPersistenceRequest(
    override val messageUri: Uri,
    val sender: String,
    val body: String,
    override val subId: Int,
    override val threadId: Long?,
    override val receivedAtEpochMs: Long,
) : InboundPostPersistenceRequest {
    override val quarantineIdPrefix: String = "sms"
    override val senderAddress: String = sender
    override val previewText: String = body
}

/**
 * Immutable input describing a persisted inbound MMS ready for post-persistence processing.
 */
internal data class InboundMmsPostPersistenceRequest(
    val mmsUri: Uri,
    override val senderAddress: String?,
    val subject: String?,
    override val previewText: String,
    val retryableDownloadPending: Boolean,
    override val subId: Int,
    override val threadId: Long?,
    override val receivedAtEpochMs: Long,
    val isGroupThread: Boolean = false,
) : InboundPostPersistenceRequest {
    override val messageUri: Uri
        get() = mmsUri
    override val quarantineIdPrefix: String = "mms"
}

/**
 * Single authoritative four-stage post-persistence pipeline shared by inbound SMS and MMS messages:
 * 1. Vault sync reconciliation
 * 2. Unknown-sender quarantine evaluation and routing
 * 3. Mute and privacy-filter gating
 * 4. Unified contact lookup, safety scoring, OTP metadata assembly, notification dispatch, and
 *    debounced inbox refresh
 */
@Singleton
@Suppress("LongParameterList")
internal class InboundMessagePostPersistenceCoordinator private constructor(
    private val context: Context?,
    private val notificationDispatcher: SmsNotificationDispatcher,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val notificationPrivacyFilterProvider: (() -> MessageNotificationPrivacyFilter?)?,
    private val notificationAllowPredicate: (suspend (threadId: Long?, senderAddress: String?, providerMessageUri: String?) -> Boolean)?,
    private val telephonySyncReconcilerProvider: (() -> TelephonySyncReconciler?)?,
    private val contactsResolver: ContactsResolver,
    private val smsScorer: JointSmsScorer,
    private val scamDetector: ScamSignalBoundary,
    private val preferenceReader: TelephonyMetadataPreferenceReader,
    private val passbookDaoProvider: (() -> PassbookDao?)?,
    private val threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)?,
    private val scopedMoveRuleDaoProvider: (() -> ScopedMoveRuleDao?)?,
    private val keywordSortingRuleDaoProvider: (() -> KeywordSortingRuleDao?)?,
    private val singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)?,
    private val trustedSenderDaoProvider: (() -> TrustedSenderDao?)?,
    private val vaultTrashDaoProvider: (() -> VaultTrashDao?)?,
    private val vaultMembershipResolverProvider: (() -> VaultMembershipResolver?)? = null,
    private val inboxThreadSummaryDaoProvider: (() -> InboxThreadSummaryDao?)?,
    private val awayModeAutoReplyEvaluatorProvider: (() -> AwayModeAutoReplyEvaluator?)?,
    private val trai1909ReportDaoProvider: (() -> Trai1909ReportDao?)?,
    private val mmsPduStagingStoreProvider: (() -> MmsPduStagingStore?)?,
    private val mmsStagedFilePruneSchedulerProvider: (() -> MmsStagedFilePruneScheduler?)?,
    private val isUserUnlocked: () -> Boolean,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        notificationPrivacyFilter: Lazy<MessageNotificationPrivacyFilter>,
        telephonySyncReconciler: Lazy<TelephonySyncReconciler>,
        contactsResolver: ContactsResolver,
        scamDetector: DeterministicScamDetector,
        preferenceReader: TelephonyMetadataPreferenceReader,
        passbookDao: Lazy<PassbookDao>,
        threadTriageStateDao: Lazy<ThreadTriageStateDao>,
        scopedMoveRuleDao: Lazy<ScopedMoveRuleDao>,
        keywordSortingRuleDao: Lazy<KeywordSortingRuleDao>,
        singleMessageOverrideDao: Lazy<SingleMessageOverrideDao>,
        trustedSenderDao: Lazy<TrustedSenderDao>,
        vaultTrashDao: Lazy<VaultTrashDao>,
        vaultMembershipResolver: Lazy<VaultMembershipResolver>,
        inboxThreadSummaryDao: Lazy<InboxThreadSummaryDao>,
        awayModeAutoReplyEvaluator: Lazy<AwayModeAutoReplyEvaluator>,
        trai1909ReportDao: Lazy<Trai1909ReportDao>,
        mmsPduStagingStore: Lazy<MmsPduStagingStore>,
        mmsStagedFilePruneScheduler: Lazy<MmsStagedFilePruneScheduler>,
    ) : this(
        context = context,
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        notificationPrivacyFilterProvider = { notificationPrivacyFilter.get() },
        notificationAllowPredicate = null,
        telephonySyncReconcilerProvider = { telephonySyncReconciler.get() },
        contactsResolver = contactsResolver,
        smsScorer = JointSmsScorer(),
        scamDetector = scamDetector,
        preferenceReader = preferenceReader,
        passbookDaoProvider = { passbookDao.get() },
        threadTriageStateDaoProvider = { threadTriageStateDao.get() },
        scopedMoveRuleDaoProvider = { scopedMoveRuleDao.get() },
        keywordSortingRuleDaoProvider = { keywordSortingRuleDao.get() },
        singleMessageOverrideDaoProvider = { singleMessageOverrideDao.get() },
        trustedSenderDaoProvider = { trustedSenderDao.get() },
        vaultTrashDaoProvider = { vaultTrashDao.get() },
        vaultMembershipResolverProvider = { vaultMembershipResolver.get() },
        inboxThreadSummaryDaoProvider = { inboxThreadSummaryDao.get() },
        awayModeAutoReplyEvaluatorProvider = { awayModeAutoReplyEvaluator.get() },
        trai1909ReportDaoProvider = { trai1909ReportDao.get() },
        mmsPduStagingStoreProvider = { mmsPduStagingStore.get() },
        mmsStagedFilePruneSchedulerProvider = { mmsStagedFilePruneScheduler.get() },
        isUserUnlocked = { DirectBootGuard.isUserUnlocked(context) },
    )

    internal constructor(
        context: Context? = null,
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        notificationPrivacyFilter: MessageNotificationPrivacyFilter? = null,
        telephonySyncReconciler: TelephonySyncReconciler? = null,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        smsScorer: JointSmsScorer = JointSmsScorer(),
        notificationAllowPredicate: (suspend (threadId: Long?, senderAddress: String?, providerMessageUri: String?) -> Boolean)? = null,
        preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
        scamDetector: ScamSignalBoundary = DeterministicScamDetector(),
        passbookDao: PassbookDao? = null,
        threadTriageStateDao: ThreadTriageStateDao? = null,
        scopedMoveRuleDao: ScopedMoveRuleDao? = null,
        keywordSortingRuleDao: KeywordSortingRuleDao? = null,
        trustedSenderDao: TrustedSenderDao? = null,
        singleMessageOverrideDao: SingleMessageOverrideDao? = null,
        vaultTrashDao: VaultTrashDao? = null,
        vaultMembershipResolver: VaultMembershipResolver? = null,
        inboxThreadSummaryDao: InboxThreadSummaryDao? = null,
        awayModeAutoReplyEvaluator: AwayModeAutoReplyEvaluator? = null,
        trai1909ReportDao: Trai1909ReportDao? = null,
        mmsPduStagingStore: MmsPduStagingStore? = null,
        mmsStagedFilePruneScheduler: MmsStagedFilePruneScheduler? = null,
        isUserUnlocked: () -> Boolean = { DirectBootGuard.isUserUnlocked(context) },
    ) : this(
        context = context,
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        notificationPrivacyFilterProvider = notificationPrivacyFilter?.let { filter -> { filter } },
        notificationAllowPredicate = notificationAllowPredicate,
        telephonySyncReconcilerProvider = telephonySyncReconciler?.let { reconciler -> { reconciler } },
        contactsResolver = contactsResolver,
        smsScorer = smsScorer,
        scamDetector = scamDetector,
        preferenceReader = preferenceReader,
        passbookDaoProvider = passbookDao?.let { dao -> { dao } },
        threadTriageStateDaoProvider = threadTriageStateDao?.let { dao -> { dao } },
        scopedMoveRuleDaoProvider = scopedMoveRuleDao?.let { dao -> { dao } },
        keywordSortingRuleDaoProvider = keywordSortingRuleDao?.let { dao -> { dao } },
        singleMessageOverrideDaoProvider = singleMessageOverrideDao?.let { dao -> { dao } },
        trustedSenderDaoProvider = trustedSenderDao?.let { dao -> { dao } },
        vaultTrashDaoProvider = vaultTrashDao?.let { dao -> { dao } },
        vaultMembershipResolverProvider = vaultMembershipResolver?.let { resolver -> { resolver } },
        inboxThreadSummaryDaoProvider = inboxThreadSummaryDao?.let { dao -> { dao } },
        awayModeAutoReplyEvaluatorProvider = awayModeAutoReplyEvaluator?.let { evaluator -> { evaluator } },
        trai1909ReportDaoProvider = trai1909ReportDao?.let { dao -> { dao } },
        mmsPduStagingStoreProvider = mmsPduStagingStore?.let { store -> { store } },
        mmsStagedFilePruneSchedulerProvider = mmsStagedFilePruneScheduler?.let { scheduler -> { scheduler } },
        isUserUnlocked = isUserUnlocked,
    )

    suspend fun processInboundSms(request: InboundSmsPostPersistenceRequest) {
        process(request)
    }

    suspend fun processInboundMms(request: InboundMmsPostPersistenceRequest) {
        process(request)
    }

    internal suspend fun reconcileTerminalMmsVaultIfNeeded(mmsUri: Uri) {
        val report = reconcileVaultSafelySuspend(telephonySyncReconcilerProvider, mmsUri)
        if ((report?.autoVaultedIncomingMessages ?: 0) > 0) {
            backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
        }
    }

    suspend fun process(request: InboundPostPersistenceRequest) {
        val reconciliationReport =
            reconcileVaultSafelySuspend(telephonySyncReconcilerProvider, request.messageUri, context, request)
        val isTombstoneSuppressed =
            reconciliationReport != null && reconciliationReport.suppressedTombstoneMatches > 0
        val isNewlyAutoVaulted =
            reconciliationReport != null &&
                reconciliationReport.autoVaultedIncomingMessages > 0 &&
                !isTombstoneSuppressed
        val suppressedByVault = isTombstoneSuppressed || isNewlyAutoVaulted
        val isFallbackMuted: suspend () -> Boolean = {
            isThreadOrSenderMutedSuspend(threadTriageStateDaoProvider, request.threadId, request.senderAddress, isUserUnlocked)
        }
        if (isNewlyAutoVaulted) {
            dispatchDiscreetVaultNotificationSuspend(
                request = request,
                checkPrivacyFilter = false,
                notificationDispatcher = notificationDispatcher,
                notificationPrivacyFilterProvider = notificationPrivacyFilterProvider,
                isUserUnlocked = isUserUnlocked,
                isFallbackMuted = isFallbackMuted,
            )
        } else if (!suppressedByVault) {
            if (request is InboundSmsPostPersistenceRequest) {
                matchTrai1909CarrierAckSafelySuspend(request)
            }
            val isQuarantined = quarantineUnknownSenderIfNeededSuspend(request)
            val notificationGate =
                if (isQuarantined) {
                    InboundNotificationGateResult(allowNotification = false)
                } else {
                    shouldPostInboundNotificationSuspend(request)
                }
            if (notificationGate.allowNotification) {
                val dispatchResult = dispatchInboundNotificationSuspend(request)
                if (request is InboundSmsPostPersistenceRequest) {
                    evaluateAwayModeAutoReplySuspend(
                        request = request,
                        isSavedContact = dispatchResult.isSavedContact,
                        evaluation = dispatchResult.evaluation,
                        vaultPreVerified = notificationGate.vaultPreVerified,
                        blocklistPreVerified = notificationGate.blocklistPreVerified,
                    )
                }
            } else if (!isQuarantined) {
                dispatchDiscreetVaultNotificationSuspend(
                    request = request,
                    checkPrivacyFilter = true,
                    notificationDispatcher = notificationDispatcher,
                    notificationPrivacyFilterProvider = notificationPrivacyFilterProvider,
                    isUserUnlocked = isUserUnlocked,
                    isFallbackMuted = isFallbackMuted,
                )
            }
        }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
    }

    private suspend fun matchTrai1909CarrierAckSafelySuspend(request: InboundSmsPostPersistenceRequest) {
        val dao =
            trai1909ReportDaoProvider?.let { provider ->
                runCatchingNonCancellation { provider.invoke() }.getOrNull()
            } ?: return
        runCatchingNonCancellation {
            Trai1909CarrierAckMatcher.matchAndAcknowledge(
                dao = dao,
                senderAddress = request.sender,
                body = request.body,
                receivedAtEpochMillis = request.receivedAtEpochMs,
            )
        }
    }

    private suspend fun quarantineUnknownSenderIfNeededSuspend(request: InboundPostPersistenceRequest): Boolean {
        val messageMetaId =
            resolveQuarantineSmsId(
                prefix = request.quarantineIdPrefix,
                uri = request.messageUri,
                fallbackEpochMs = request.receivedAtEpochMs,
            )
        val isQuarantined =
            shouldQuarantineUnknownSenderSuspend(
                context = context,
                preferenceReader = preferenceReader,
                contactsResolver = contactsResolver,
                senderAddress = request.senderAddress,
                trustedSenderDaoProvider = trustedSenderDaoProvider,
                vaultTrashDaoProvider = vaultTrashDaoProvider,
                vaultMembershipResolverProvider = vaultMembershipResolverProvider,
                inboxThreadSummaryDaoProvider = inboxThreadSummaryDaoProvider,
                singleMessageOverrideDaoProvider = singleMessageOverrideDaoProvider,
                quarantineMessageId = messageMetaId,
                threadId = request.threadId,
                messageUri = request.messageUri,
                messageBody = request.previewText,
                isUserUnlocked = isUserUnlocked,
            )
        if (!isQuarantined) return false
        val evaluation =
            evaluateInboundSmsSafetySuspend(
                scorer = smsScorer,
                scamDetector = scamDetector,
                sms =
                    IncomingSms(
                        messageId = messageMetaId,
                        sender = request.senderAddress.orEmpty(),
                        body = request.previewText,
                        timestampEpochMs = request.receivedAtEpochMs,
                        isSavedContact = false,
                    ),
                scopedMoveRuleDaoProvider = scopedMoveRuleDaoProvider,
                keywordSortingRuleDaoProvider = keywordSortingRuleDaoProvider,
                singleMessageOverrideDaoProvider = singleMessageOverrideDaoProvider,
                isUserUnlocked = isUserUnlocked,
            )
        routeUnknownSenderMessageToQuarantineSuspend(
            passbookDaoProvider = passbookDaoProvider,
            threadTriageStateDaoProvider = threadTriageStateDaoProvider,
            smsId = messageMetaId,
            sender = request.senderAddress.orEmpty(),
            previewBody = request.previewText,
            threadId = request.threadId,
            receivedAtEpochMs = request.receivedAtEpochMs,
            category = evaluation.category ?: SmsCategory.GENERAL,
        )
        return true
    }

    private data class InboundNotificationGateResult(
        val allowNotification: Boolean,
        val vaultPreVerified: Boolean = false,
        val blocklistPreVerified: Boolean = false,
    )

    @Suppress("ReturnCount")
    private suspend fun shouldPostInboundNotificationSuspend(request: InboundPostPersistenceRequest): InboundNotificationGateResult {
        val threadId = request.threadId
        val senderAddress = request.senderAddress
        val messageUri = request.messageUri
        val messageBody = request.previewText
        notificationAllowPredicate?.let { predicate ->
            if (isThreadOrSenderMutedSuspend(threadTriageStateDaoProvider, threadId, senderAddress, isUserUnlocked)) {
                return InboundNotificationGateResult(allowNotification = false)
            }
            val permitted =
                runCatchingNonCancellation {
                    predicate(threadId, senderAddress, messageUri.toString())
                }.getOrDefault(false)
            return InboundNotificationGateResult(
                allowNotification = permitted,
                vaultPreVerified = false,
                blocklistPreVerified = false,
            )
        }
        val filter =
            resolvePrivacyFilterSafely(notificationPrivacyFilterProvider, isUserUnlocked)
                ?: return InboundNotificationGateResult(allowNotification = false)
        val permitted =
            runCatchingNonCancellation {
                filter.shouldPostIncomingNotification(
                    threadId = threadId,
                    senderAddress = senderAddress,
                    providerMessageUri = messageUri.toString(),
                    messageBody = messageBody,
                )
            }.getOrDefault(false)
        if (!permitted) return InboundNotificationGateResult(allowNotification = false)
        val mutePermitted =
            filter.checksTriageMuteState ||
                !isThreadOrSenderMutedSuspend(threadTriageStateDaoProvider, threadId, senderAddress, isUserUnlocked)
        if (!mutePermitted) return InboundNotificationGateResult(allowNotification = false)
        return InboundNotificationGateResult(
            allowNotification = true,
            vaultPreVerified = true,
            blocklistPreVerified = filter.checksBlockRules,
        )
    }

    private data class NotificationDispatchContext(
        val isSavedContact: Boolean,
        val evaluation: InboundSmsSafetyEvaluation,
    )

    private suspend fun dispatchInboundNotificationSuspend(request: InboundPostPersistenceRequest): NotificationDispatchContext {
        val resolvedContact =
            request.senderAddress?.let { address ->
                resolveContactSafely(
                    contactsResolver = contactsResolver,
                    address = address,
                    isUserUnlocked = isUserUnlocked,
                )
            }
        val senderDisplayName = resolvedContact?.displayName?.trim()?.takeIf { it.isNotEmpty() }
        val evaluation =
            evaluateInboundSmsSafetySuspend(
                scorer = smsScorer,
                scamDetector = scamDetector,
                sms =
                    IncomingSms(
                        messageId = request.messageUri.toString(),
                        sender = request.senderAddress.orEmpty(),
                        body = request.previewText,
                        timestampEpochMs = request.receivedAtEpochMs,
                        isSavedContact = resolvedContact != null,
                    ),
                scopedMoveRuleDaoProvider = scopedMoveRuleDaoProvider,
                keywordSortingRuleDaoProvider = keywordSortingRuleDaoProvider,
                singleMessageOverrideDaoProvider = singleMessageOverrideDaoProvider,
                isUserUnlocked = isUserUnlocked,
            )
        runCatchingNonCancellation {
            val otpMetadata =
                OtpNotificationMetadata(
                    clipboardAutoClearSeconds = preferenceReader.getOtpClipboardAutoClearSecondsSuspend(),
                    receivedAtEpochMs = request.receivedAtEpochMs,
                )
            val routingOptions =
                IncomingNotificationRoutingOptions(
                    categoryOverride = evaluation.categoryOverride,
                    phishingBanner = evaluation.phishingBanner,
                    privacyFilterPreVerified = true,
                    isGroupThread = (request as? InboundMmsPostPersistenceRequest)?.isGroupThread == true,
                )
            dispatchChannelNotificationSuspend(
                request = request,
                senderDisplayName = senderDisplayName,
                evaluation = evaluation,
                otpMetadata = otpMetadata,
                routingOptions = routingOptions,
            )
        }
        return NotificationDispatchContext(
            isSavedContact = resolvedContact != null,
            evaluation = evaluation,
        )
    }

    private suspend fun evaluateAwayModeAutoReplySuspend(
        request: InboundSmsPostPersistenceRequest,
        isSavedContact: Boolean,
        evaluation: InboundSmsSafetyEvaluation,
        vaultPreVerified: Boolean,
        blocklistPreVerified: Boolean,
    ) {
        val evaluator =
            awayModeAutoReplyEvaluatorProvider
                ?.let { runCatchingNonCancellation { it.invoke() }.getOrNull() }
                ?: return
        runCatchingNonCancellation {
            evaluator.evaluateAndReplyIfEligible(
                AwayModeInboundCandidate(
                    senderAddress = request.sender,
                    body = request.body,
                    subId = request.subId,
                    threadId = request.threadId,
                    receivedAtEpochMs = request.receivedAtEpochMs,
                    isOneToOneSms = true,
                    isSavedContact = isSavedContact,
                    isVaulted = false,
                    isQuarantined = false,
                    isMuted = false,
                    category = evaluation.category,
                    isScamFlagged = evaluation.isScamFlagged,
                    vaultPreVerified = vaultPreVerified,
                    blocklistPreVerified = blocklistPreVerified,
                ),
            )
        }
    }

    private suspend fun dispatchChannelNotificationSuspend(
        request: InboundPostPersistenceRequest,
        senderDisplayName: String?,
        evaluation: InboundSmsSafetyEvaluation,
        otpMetadata: OtpNotificationMetadata,
        routingOptions: IncomingNotificationRoutingOptions,
    ) {
        when (request) {
            is InboundSmsPostPersistenceRequest ->
                notificationDispatcher.notifyIncomingSmsSuspend(
                    messageUri = request.messageUri,
                    sender = request.sender,
                    body = request.body,
                    subId = request.subId,
                    threadId = request.threadId,
                    senderDisplayName = senderDisplayName,
                    category = evaluation.category,
                    otpMetadata = otpMetadata,
                    smartRepliesEnabled = !evaluation.isScamFlagged,
                    isScamFlagged = evaluation.isScamFlagged,
                    routingOptions = routingOptions,
                )

            is InboundMmsPostPersistenceRequest -> {
                val effectiveSender = if (request.isGroupThread) null else request.senderAddress
                val effectiveDisplayName =
                    if (request.isGroupThread) {
                        senderDisplayName ?: request.senderAddress?.trim()?.takeIf { it.isNotEmpty() }
                    } else {
                        senderDisplayName
                    }
                val mediaAttachmentProvider: (suspend () -> NotificationMediaAttachment?)? =
                    if (!request.retryableDownloadPending && !evaluation.isScamFlagged) {
                        {
                            stageNotificationThumbnailForMms(
                                context = context,
                                mmsUri = request.mmsUri,
                                mmsPduStagingStoreProvider = mmsPduStagingStoreProvider,
                                mmsStagedFilePruneSchedulerProvider = mmsStagedFilePruneSchedulerProvider,
                            )
                        }
                    } else {
                        null
                    }
                notificationDispatcher.notifyIncomingMmsSuspend(
                    mmsUri = request.mmsUri,
                    sender = effectiveSender,
                    subject = request.subject,
                    retryableDownloadPending = request.retryableDownloadPending,
                    subId = request.subId,
                    threadId = request.threadId,
                    senderDisplayName = effectiveDisplayName,
                    category = evaluation.category,
                    otpMetadata = otpMetadata,
                    isScamFlagged = evaluation.isScamFlagged,
                    routingOptions = routingOptions,
                    mediaAttachmentProvider = mediaAttachmentProvider,
                )
            }
        }
    }
}

private suspend fun reconcileVaultSafelySuspend(
    reconcilerProvider: (() -> TelephonySyncReconciler?)?,
    messageUri: Uri,
    context: Context? = null,
    request: InboundPostPersistenceRequest? = null,
): SyncReconciliationReport? =
    if (request != null && shouldSkipVaultReconciliation(context, request)) {
        null
    } else {
        reconcilerProvider?.let { provider ->
            runCatchingNonCancellation {
                provider.invoke()?.let { reconciler ->
                    reconciler.reconcileWithProvider(
                        triggeredUri = messageUri.toString(),
                        includeHiddenCounts = false,
                    )
                }
            }.getOrNull()
        }
    }

private fun shouldSkipVaultReconciliation(
    context: Context?,
    request: InboundPostPersistenceRequest,
): Boolean {
    if (request !is InboundMmsPostPersistenceRequest) return false
    if (request.retryableDownloadPending) return true
    val nowMillis = request.receivedAtEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis()
    return isActiveUndownloadedNotificationIndMms(context, request.mmsUri, nowMillis)
}

private fun isActiveUndownloadedNotificationIndMms(
    context: Context?,
    mmsUri: Uri,
    nowMillis: Long,
): Boolean {
    val appContext = context ?: return false
    return runCatchingNonCancellation {
        appContext.contentResolver
            .query(
                mmsUri,
                arrayOf(
                    Telephony.Mms.MESSAGE_TYPE,
                    Telephony.Mms.STATUS,
                    Telephony.Mms.EXPIRY,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use false
                val typeIdx = cursor.getColumnIndex(Telephony.Mms.MESSAGE_TYPE)
                if (typeIdx < 0 || cursor.isNull(typeIdx)) return@use false
                val messageType = cursor.getInt(typeIdx)
                val statusIdx = cursor.getColumnIndex(Telephony.Mms.STATUS)
                val status = if (statusIdx >= 0 && !cursor.isNull(statusIdx)) cursor.getInt(statusIdx) else null
                val expiryIdx = cursor.getColumnIndex(Telephony.Mms.EXPIRY)
                val expiry = if (expiryIdx >= 0 && !cursor.isNull(expiryIdx)) cursor.getLong(expiryIdx) else null
                com.mysmsapp.privatesms.core.telephony.MmsNotificationIndVaultPolicy.isActiveUndownloadedNotificationInd(
                    pduMessageType = messageType,
                    status = status,
                    expirySeconds = expiry,
                    nowMillis = nowMillis,
                )
            } ?: false
    }.getOrDefault(false)
}

private const val MAX_NOTIFICATION_THUMBNAIL_CANDIDATE_PARTS = 5

@Suppress("ReturnCount")
private fun stageNotificationThumbnailForMms(
    context: Context?,
    mmsUri: Uri,
    mmsPduStagingStoreProvider: (() -> MmsPduStagingStore?)?,
    mmsStagedFilePruneSchedulerProvider: (() -> MmsStagedFilePruneScheduler?)?,
): NotificationMediaAttachment? {
    val appContext = context ?: return null
    val candidates = resolveDownloadedRasterImageParts(appContext, mmsUri)
    if (candidates.isEmpty()) return null
    val store =
        mmsPduStagingStoreProvider
            ?.let { provider -> runCatchingNonCancellation { provider.invoke() }.getOrNull() }
            ?: MmsPduStagingStore(appContext)
    for (imagePart in candidates) {
        val staged =
            runCatchingNonCancellation {
                store.stageNotificationThumbnail(
                    sourceUri = imagePart.partUri,
                    mimeType = imagePart.mimeType,
                )
            }.getOrNull()
        if (staged != null) {
            mmsStagedFilePruneSchedulerProvider?.let { schedulerProvider ->
                runCatchingNonCancellation { schedulerProvider.invoke()?.scheduleOrphanPrune() }
            }
            return NotificationMediaAttachment(
                mimeType = staged.mimeType,
                contentUri = staged.contentUri,
            )
        }
    }
    return null
}

private data class ResolvedMmsImagePart(
    val partUri: Uri,
    val mimeType: String,
)

@Suppress("ReturnCount")
private fun resolveDownloadedRasterImageParts(
    context: Context,
    mmsUri: Uri,
    maxCandidates: Int = MAX_NOTIFICATION_THUMBNAIL_CANDIDATE_PARTS,
): List<ResolvedMmsImagePart> {
    if (maxCandidates <= 0) return emptyList()
    val mmsId = runCatchingNonCancellation { ContentUris.parseId(mmsUri) }.getOrNull() ?: return emptyList()
    if (mmsId <= 0L) return emptyList()
    val partCollectionUri = MmsUris.partUriForMessage(mmsId)
    val projection =
        arrayOf(
            Telephony.Mms.Part._ID,
            Telephony.Mms.Part.CONTENT_TYPE,
            Telephony.Mms.Part._DATA,
        )
    return runCatchingNonCancellation {
        context.contentResolver
            .query(
                partCollectionUri,
                projection,
                null,
                null,
                "${Telephony.Mms.Part.SEQ} ASC, ${Telephony.Mms.Part._ID} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Telephony.Mms.Part._ID)
                val ctIdx = cursor.getColumnIndex(Telephony.Mms.Part.CONTENT_TYPE)
                val dataIdx = cursor.getColumnIndex(Telephony.Mms.Part._DATA)
                if (idIdx < 0 || ctIdx < 0 || dataIdx < 0) return@use emptyList()
                val candidates = ArrayList<ResolvedMmsImagePart>(maxCandidates)
                while (cursor.moveToNext() && candidates.size < maxCandidates) {
                    readCandidateRasterImagePart(cursor, idIdx, ctIdx, dataIdx)?.let(candidates::add)
                }
                candidates
            } ?: emptyList()
    }.getOrDefault(emptyList())
}

@Suppress("ReturnCount")
private fun readCandidateRasterImagePart(
    cursor: android.database.Cursor,
    idIdx: Int,
    ctIdx: Int,
    dataIdx: Int,
): ResolvedMmsImagePart? {
    val partId = cursor.getLong(idIdx)
    if (partId <= 0L) return null
    val dataPath = if (cursor.isNull(dataIdx)) null else cursor.getString(dataIdx)?.trim()
    if (dataPath.isNullOrEmpty()) return null
    val rawMime = if (cursor.isNull(ctIdx)) "" else cursor.getString(ctIdx).orEmpty()
    val normalizedMime = MmsPduStagingStore.normalizeBaseMimeType(rawMime)
    if (normalizedMime !in MmsPduStagingStore.SUPPORTED_NOTIFICATION_THUMBNAIL_MIME_TYPES) return null
    return ResolvedMmsImagePart(
        partUri = MmsUris.singlePartUri(partId),
        mimeType = normalizedMime,
    )
}
