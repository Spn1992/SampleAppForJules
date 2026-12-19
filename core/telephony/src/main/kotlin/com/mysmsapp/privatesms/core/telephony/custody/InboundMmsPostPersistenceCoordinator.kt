package com.mysmsapp.privatesms.core.telephony.custody

import android.content.Context
import android.net.Uri
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Immutable input describing a persisted inbound MMS ready for post-persistence processing.
 */
internal data class InboundMmsPostPersistenceRequest(
    val mmsUri: Uri,
    val senderAddress: String?,
    val subject: String?,
    val previewText: String,
    val retryableDownloadPending: Boolean,
    val subId: Int,
    val threadId: Long?,
    val receivedAtEpochMs: Long,
    val isGroupThread: Boolean = false,
)

/**
 * Single authoritative four-stage post-persistence pipeline for inbound MMS messages:
 * 1. Vault sync reconciliation
 * 2. Unknown-sender quarantine evaluation and routing
 * 3. Mute and privacy-filter gating
 * 4. Unified contact lookup, safety scoring, OTP metadata assembly, notification dispatch, and
 *    debounced inbox refresh
 */
@Singleton
@Suppress("LongParameterList")
internal class InboundMmsPostPersistenceCoordinator private constructor(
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
        isUserUnlocked = isUserUnlocked,
    )

    suspend fun processInboundMms(request: InboundMmsPostPersistenceRequest) {
        reconcileVaultSafelySuspend(request.mmsUri)
        val isQuarantined = quarantineUnknownSenderIfNeededSuspend(request)
        val allowNotification =
            !isQuarantined &&
                shouldPostInboundNotificationSuspend(
                    threadId = request.threadId,
                    senderAddress = request.senderAddress,
                    mmsUri = request.mmsUri,
                    messageBody = request.previewText,
                )
        if (allowNotification) {
            dispatchInboundMmsNotificationSuspend(request)
        }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
    }

    private suspend fun reconcileVaultSafelySuspend(mmsUri: Uri) {
        telephonySyncReconcilerProvider?.let { provider ->
            runCatching {
                provider.invoke()?.let { reconciler ->
                    reconciler.reconcileWithProvider(
                        triggeredUri = mmsUri.toString(),
                        includeHiddenCounts = false,
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }
        }
    }

    private suspend fun quarantineUnknownSenderIfNeededSuspend(request: InboundMmsPostPersistenceRequest): Boolean {
        val isQuarantined =
            shouldQuarantineUnknownSenderSuspend(
                context = context,
                preferenceReader = preferenceReader,
                contactsResolver = contactsResolver,
                senderAddress = request.senderAddress,
                trustedSenderDaoProvider = trustedSenderDaoProvider,
            )
        if (!isQuarantined) return false
        val mmsMetaId =
            resolveQuarantineSmsId(
                prefix = "mms",
                uri = request.mmsUri,
                fallbackEpochMs = request.receivedAtEpochMs,
            )
        val evaluation =
            evaluateInboundSmsSafetySuspend(
                scorer = smsScorer,
                scamDetector = scamDetector,
                sms =
                    IncomingSms(
                        messageId = mmsMetaId,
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
            smsId = mmsMetaId,
            sender = request.senderAddress.orEmpty(),
            previewBody = request.previewText,
            threadId = request.threadId,
            receivedAtEpochMs = request.receivedAtEpochMs,
            category = evaluation.category ?: SmsCategory.GENERAL,
        )
        return true
    }

    private suspend fun shouldPostInboundNotificationSuspend(
        threadId: Long?,
        senderAddress: String?,
        mmsUri: Uri,
        messageBody: String?,
    ): Boolean {
        if (isThreadOrSenderMutedSuspend(threadTriageStateDaoProvider, threadId, senderAddress, isUserUnlocked)) {
            return false
        }
        return notificationAllowPredicate?.let { predicate ->
            runCatching {
                predicate(threadId, senderAddress, mmsUri.toString())
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrDefault(false)
        } ?: notificationPrivacyFilterProvider?.let { provider ->
            runCatching {
                provider.invoke()?.let { filter ->
                    filter.shouldPostIncomingNotification(
                        threadId = threadId,
                        senderAddress = senderAddress,
                        providerMessageUri = mmsUri.toString(),
                        messageBody = messageBody,
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrNull()
        } ?: false
    }

    private suspend fun dispatchInboundMmsNotificationSuspend(request: InboundMmsPostPersistenceRequest) {
        val resolvedContact = request.senderAddress?.let { resolveContactSafely(it) }
        val senderDisplayName = resolvedContact?.displayName?.trim()?.takeIf { it.isNotEmpty() }
        val evaluation =
            evaluateInboundSmsSafetySuspend(
                scorer = smsScorer,
                scamDetector = scamDetector,
                sms =
                    IncomingSms(
                        messageId = request.mmsUri.toString(),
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
        runCatching {
            val otpMetadata =
                OtpNotificationMetadata(
                    clipboardAutoClearSeconds = preferenceReader.getOtpClipboardAutoClearSecondsSuspend(),
                    receivedAtEpochMs = request.receivedAtEpochMs,
                )
            val effectiveSender = if (request.isGroupThread) null else request.senderAddress
            val effectiveDisplayName =
                if (request.isGroupThread) {
                    senderDisplayName ?: request.senderAddress?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    senderDisplayName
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
                routingOptions =
                    IncomingNotificationRoutingOptions(
                        categoryOverride = evaluation.categoryOverride,
                        phishingBanner = evaluation.phishingBanner,
                        privacyFilterPreVerified = true,
                    ),
            )
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
    }

    private fun resolveContactSafely(address: String): ContactSummary? {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) return null
        val unlocked =
            runCatching { isUserUnlocked() }
                .onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrDefault(false)
        if (!unlocked) return null
        val hasPermission =
            runCatching { contactsResolver.hasReadContactsPermission() }
                .onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrDefault(false)
        if (!hasPermission) return null
        return runCatching {
            contactsResolver.lookupByPhoneNumber(trimmed)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrNull()
    }
}
