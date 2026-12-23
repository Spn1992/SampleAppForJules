package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.custody.DirectBootGuard
import com.mysmsapp.privatesms.core.telephony.custody.runCatchingNonCancellation
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Outcome of running the one-time unknown-sender quarantine remediation pass.
 */
sealed interface UnknownSenderQuarantineRemediationResult {
    data object SkippedLocked : UnknownSenderQuarantineRemediationResult

    data object SkippedAlreadyCompleted : UnknownSenderQuarantineRemediationResult

    data object SkippedUnavailable : UnknownSenderQuarantineRemediationResult

    data class Completed(
        val remediatedThreadCount: Int,
    ) : UnknownSenderQuarantineRemediationResult

    data object Failed : UnknownSenderQuarantineRemediationResult
}

/**
 * One-time, idempotent remediation pass gated by an encrypted completion flag in [AppMetadataDao].
 *
 * Clears `isArchived` and `isMuted` in [ThreadTriageStateDao] strictly for threads that:
 * 1. Have BOTH `isArchived == true` AND `isMuted == true` (never altering manually archived-only
 *    or muted-only threads),
 * 2. Are ineligible for unknown-sender quarantine under [UnknownSenderQuarantinePolicy] (non-phone
 *    senders such as TRAI alphanumeric headers / short codes, or outbound-participated threads), and
 * 3. Have matching quarantine metadata in [PassbookDao] (`sms_message_meta`).
 *
 * Never mutates or deletes `TelephonyProvider` rows.
 */
@Singleton
class UnknownSenderQuarantineRemediator private constructor(
    private val appMetadataDaoProvider: (() -> AppMetadataDao?)?,
    private val threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)?,
    private val inboxThreadSummaryDaoProvider: (() -> InboxThreadSummaryDao?)?,
    private val passbookDaoProvider: (() -> PassbookDao?)?,
    private val isUserUnlocked: () -> Boolean,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        appMetadataDao: Lazy<AppMetadataDao>,
        threadTriageStateDao: Lazy<ThreadTriageStateDao>,
        inboxThreadSummaryDao: Lazy<InboxThreadSummaryDao>,
        passbookDao: Lazy<PassbookDao>,
    ) : this(
        appMetadataDaoProvider = { appMetadataDao.get() },
        threadTriageStateDaoProvider = { threadTriageStateDao.get() },
        inboxThreadSummaryDaoProvider = { inboxThreadSummaryDao.get() },
        passbookDaoProvider = { passbookDao.get() },
        isUserUnlocked = { DirectBootGuard.isUserUnlocked(context) },
    )

    constructor(
        appMetadataDao: AppMetadataDao?,
        threadTriageStateDao: ThreadTriageStateDao?,
        inboxThreadSummaryDao: InboxThreadSummaryDao?,
        passbookDao: PassbookDao?,
        isUserUnlocked: () -> Boolean = { true },
    ) : this(
        appMetadataDaoProvider = appMetadataDao?.let { dao -> { dao } },
        threadTriageStateDaoProvider = threadTriageStateDao?.let { dao -> { dao } },
        inboxThreadSummaryDaoProvider = inboxThreadSummaryDao?.let { dao -> { dao } },
        passbookDaoProvider = passbookDao?.let { dao -> { dao } },
        isUserUnlocked = isUserUnlocked,
    )

    private val completedInProcess = AtomicBoolean(false)

    @Suppress("ReturnCount")
    suspend fun remediateIfNeeded(nowEpochMillis: Long = System.currentTimeMillis()): UnknownSenderQuarantineRemediationResult {
        if (completedInProcess.get()) {
            return UnknownSenderQuarantineRemediationResult.SkippedAlreadyCompleted
        }
        if (!runCatchingNonCancellation { isUserUnlocked() }.getOrDefault(false)) {
            return UnknownSenderQuarantineRemediationResult.SkippedLocked
        }
        return runCatchingNonCancellation {
            val daos =
                resolveDaos()
                    ?: return@runCatchingNonCancellation UnknownSenderQuarantineRemediationResult.SkippedUnavailable

            val existingFlag = daos.metadataDao.getByKey(KEY_UNKNOWN_SENDER_QUARANTINE_REMEDIATION_V1_DONE)
            if (existingFlag?.metadataValue.equals(VALUE_COMPLETED, ignoreCase = true)) {
                completedInProcess.set(true)
                return@runCatchingNonCancellation UnknownSenderQuarantineRemediationResult.SkippedAlreadyCompleted
            }

            val quarantinedTriageRows =
                daos.triageDao
                    .getAll()
                    .filter { it.isArchived && it.isMuted }

            val remediatedCount =
                if (quarantinedTriageRows.isEmpty()) {
                    0
                } else {
                    val keysToClear =
                        findMisQuarantinedThreadKeys(
                            quarantinedTriageRows = quarantinedTriageRows,
                            summaries = daos.summaryDao.getAll(),
                            passbookMessages = daos.passbookDao.getAllMessagesSnapshot(),
                        )
                    if (keysToClear.isEmpty()) {
                        0
                    } else {
                        daos.triageDao.clearArchivedAndMutedForThreadKeys(
                            threadKeys = keysToClear,
                            updatedAtMillis = nowEpochMillis,
                        )
                    }
                }

            daos.metadataDao.upsertValue(
                key = KEY_UNKNOWN_SENDER_QUARANTINE_REMEDIATION_V1_DONE,
                value = VALUE_COMPLETED,
                nowMillis = nowEpochMillis,
            )
            completedInProcess.set(true)
            UnknownSenderQuarantineRemediationResult.Completed(remediatedThreadCount = remediatedCount)
        }.getOrElse {
            UnknownSenderQuarantineRemediationResult.Failed
        }
    }

    private fun resolveDaos(): RemediationDaos? {
        val metadataDao = appMetadataDaoProvider?.invoke() ?: return null
        val triageDao = threadTriageStateDaoProvider?.invoke() ?: return null
        val summaryDao = inboxThreadSummaryDaoProvider?.invoke() ?: return null
        val passbookDao = passbookDaoProvider?.invoke() ?: return null
        return RemediationDaos(
            metadataDao = metadataDao,
            triageDao = triageDao,
            summaryDao = summaryDao,
            passbookDao = passbookDao,
        )
    }

    private fun findMisQuarantinedThreadKeys(
        quarantinedTriageRows: List<ThreadTriageStateEntity>,
        summaries: List<InboxThreadSummaryEntity>,
        passbookMessages: List<SmsMessageMetaEntity>,
    ): List<String> {
        if (passbookMessages.isEmpty()) return emptyList()

        val summaryByThreadKey = summaries.associateBy { it.threadKey }
        val outboundNormalizedSenders =
            summaries
                .asSequence()
                .filter { it.hasOutboundMessage == true || it.latestMessageIsOutbound == true }
                .map { normalizeSenderKey(it.senderAddress) }
                .filter { it.isNotEmpty() }
                .toSet()
        val evidence = buildPassbookEvidence(passbookMessages)

        return quarantinedTriageRows
            .filter { triage ->
                isMisQuarantinedThread(
                    triage = triage,
                    summary = summaryByThreadKey[triage.threadKey],
                    outboundNormalizedSenders = outboundNormalizedSenders,
                    evidence = evidence,
                )
            }.map { it.threadKey }
    }

    private fun buildPassbookEvidence(passbookMessages: List<SmsMessageMetaEntity>): PassbookEvidence =
        PassbookEvidence(
            passbookIds = passbookMessages.mapTo(HashSet(passbookMessages.size)) { it.smsId },
            normalizedSenders =
                passbookMessages
                    .asSequence()
                    .map { normalizeSenderKey(it.senderAddress) }
                    .filter { it.isNotEmpty() }
                    .toSet(),
            trimmedLowerSenders =
                passbookMessages
                    .asSequence()
                    .map { it.senderAddress.trim().lowercase(Locale.ROOT) }
                    .filter { it.isNotEmpty() }
                    .toSet(),
        )

    @Suppress("ReturnCount")
    private fun isMisQuarantinedThread(
        triage: ThreadTriageStateEntity,
        summary: InboxThreadSummaryEntity?,
        outboundNormalizedSenders: Set<String>,
        evidence: PassbookEvidence,
    ): Boolean {
        if (!triage.isArchived || !triage.isMuted) return false
        val resolvedSender = resolveSenderAddress(triage, summary) ?: return false
        val normalizedSender = normalizeSenderKey(resolvedSender)
        val hasOutboundParticipation =
            hasOutboundParticipation(
                summary = summary,
                normalizedSender = normalizedSender,
                outboundNormalizedSenders = outboundNormalizedSenders,
            )

        val isEligibleForQuarantine =
            UnknownSenderQuarantinePolicy.shouldQuarantine(
                UnknownSenderQuarantineInput(
                    senderAddress = resolvedSender,
                    quarantineUnknownSendersEnabled = true,
                    hasReadContactsPermission = true,
                    hasOutboundParticipation = hasOutboundParticipation,
                ),
            )
        if (isEligibleForQuarantine) return false

        return hasMatchingPassbookMetadata(
            summary = summary,
            resolvedSender = resolvedSender,
            normalizedSender = normalizedSender,
            evidence = evidence,
        )
    }

    private fun resolveSenderAddress(
        triage: ThreadTriageStateEntity,
        summary: InboxThreadSummaryEntity?,
    ): String? =
        summary?.senderAddress
            ?: triage.threadKey
                .takeIf { it.startsWith(SENDER_KEY_PREFIX) }
                ?.removePrefix(SENDER_KEY_PREFIX)

    private fun hasOutboundParticipation(
        summary: InboxThreadSummaryEntity?,
        normalizedSender: String,
        outboundNormalizedSenders: Set<String>,
    ): Boolean =
        summary?.hasOutboundMessage == true ||
            summary?.latestMessageIsOutbound == true ||
            (normalizedSender.isNotEmpty() && normalizedSender in outboundNormalizedSenders)

    private fun hasMatchingPassbookMetadata(
        summary: InboxThreadSummaryEntity?,
        resolvedSender: String,
        normalizedSender: String,
        evidence: PassbookEvidence,
    ): Boolean {
        if (summary != null && summary.latestMessageRowId > 0L) {
            val prefix = if (summary.latestMessageIsMms) "mms" else "sms"
            if ("$prefix:${summary.latestMessageRowId}" in evidence.passbookIds) {
                return true
            }
        }
        if (normalizedSender.isNotEmpty() && normalizedSender in evidence.normalizedSenders) {
            return true
        }
        val trimmedLower = resolvedSender.trim().lowercase(Locale.ROOT)
        return trimmedLower.isNotEmpty() && trimmedLower in evidence.trimmedLowerSenders
    }

    private fun normalizeSenderKey(rawSender: String): String = SenderAddressNormalizer.DEFAULT.normalize(rawSender)

    private data class RemediationDaos(
        val metadataDao: AppMetadataDao,
        val triageDao: ThreadTriageStateDao,
        val summaryDao: InboxThreadSummaryDao,
        val passbookDao: PassbookDao,
    )

    private data class PassbookEvidence(
        val passbookIds: Set<String>,
        val normalizedSenders: Set<String>,
        val trimmedLowerSenders: Set<String>,
    )

    companion object {
        const val KEY_UNKNOWN_SENDER_QUARANTINE_REMEDIATION_V1_DONE: String =
            "unknown_sender_quarantine_remediation_v1_done"
        private const val VALUE_COMPLETED: String = "true"
        private const val SENDER_KEY_PREFIX: String = "sender:"
    }
}
