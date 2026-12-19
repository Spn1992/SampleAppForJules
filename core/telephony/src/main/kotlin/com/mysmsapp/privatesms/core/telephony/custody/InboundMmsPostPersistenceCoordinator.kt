package com.mysmsapp.privatesms.core.telephony.custody

import android.content.Context
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MMS-typed facade over [InboundMessagePostPersistenceCoordinator] so existing MMS callers and
 * tests reuse the single unified inbound post-persistence pipeline without code duplication.
 */
@Singleton
@Suppress("LongParameterList")
internal class InboundMmsPostPersistenceCoordinator
    @Inject
    constructor(
        private val delegate: InboundMessagePostPersistenceCoordinator,
    ) {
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
            delegate =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = notificationDispatcher,
                    backgroundInboxSorter = backgroundInboxSorter,
                    notificationPrivacyFilter = notificationPrivacyFilter,
                    telephonySyncReconciler = telephonySyncReconciler,
                    contactsResolver = contactsResolver,
                    smsScorer = smsScorer,
                    notificationAllowPredicate = notificationAllowPredicate,
                    preferenceReader = preferenceReader,
                    scamDetector = scamDetector,
                    passbookDao = passbookDao,
                    threadTriageStateDao = threadTriageStateDao,
                    scopedMoveRuleDao = scopedMoveRuleDao,
                    keywordSortingRuleDao = keywordSortingRuleDao,
                    trustedSenderDao = trustedSenderDao,
                    singleMessageOverrideDao = singleMessageOverrideDao,
                    isUserUnlocked = isUserUnlocked,
                ),
        )

        suspend fun processInboundMms(request: InboundMmsPostPersistenceRequest) {
            delegate.processInboundMms(request)
        }
    }
